package com.darkline.phone.media

import android.content.Context
import com.darkline.phone.data.PhoneBackup
import com.darkline.phone.data.PortableBackupRecovery
import android.app.Activity
import android.app.KeyguardManager
import android.os.PowerManager
import android.os.Looper
import android.media.MediaDataSource
import java.security.MessageDigest
import java.security.DigestInputStream
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Private bounded local archive. Uses Android Keystore AES/GCM. Plaintext is opened only into
 * app-private temporary files for a library that requires a path, then removed on close.
 * All disk methods are blocking; run them on a worker dispatcher.
 */
class RecordingArchive(context: Context) {
    private val app = context.applicationContext
    private val archive = File(app.noBackupFilesDir, "voice-archive")
    private val work = File(app.cacheDir, "voice-archive-work")

    fun newTemporaryFile(extension: String = "wav"): File {
        ensureDirectory(work)
        val suffix = extension.lowercase().filter(Char::isLetterOrDigit).take(10).ifBlank { "wav" }
        return File.createTempFile("audio-", ".$suffix", work)
    }

    fun importDocument(uri: Uri, asMessage: Boolean = false): RecordingEntry {
        require(uri.scheme == "content")
        val resolver = app.contentResolver
        val display = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
        val name = display?.takeIf { it.isNotBlank() } ?: "Audio"
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        require(mime.startsWith("audio/") || mime == "application/octet-stream") { "Not an audio document" }
        val file = newTemporaryFile(name.substringAfterLast('.', "audio"))
        try {
            resolver.openInputStream(uri)?.use { input -> file.outputStream().buffered().use { copyBounded(input, it) } }
                ?: throw IOException("Audio document is no longer available")
            val duration = duration(file)
            require(duration > 0) { "Unreadable audio document" }
            return commitTemporary(file, name, durationMs = duration, source = if (asMessage) "answering" else "import", mimeType = mime)
        } finally {
            file.delete()
        }
    }

    fun commitTemporary(
        file: File,
        displayName: String,
        recordedAt: Long = System.currentTimeMillis(),
        durationMs: Long = 0L,
        source: String = "import",
        mimeType: String = "audio/wav"
    ): RecordingEntry {
        val committed = synchronized(lock) {
            require(file.canonicalFile.parentFile == work.canonicalFile && file.isFile) { "Not an archive temporary file" }
            require(file.length() in 1..MAX_AUDIO_BYTES) { "Empty or oversized recording" }
            val decodedDuration = duration(file)
            require(decodedDuration > 0) { "Unreadable recording" }
            ensureDirectory(archive)
            val id = UUID.randomUUID().toString()
            val entry = RecordingEntry(
                id, displayName.trim().filterNot { it.isISOControl() }.take(200).ifBlank { "Audio" },
                recordedAt, durationMs.takeIf { it > 0 } ?: decodedDuration,
                source.takeIf { it in SOURCES } ?: "import",
                mimeType.takeIf { it.startsWith("audio/") && it.length < 100 } ?: "application/octet-stream",
                file.length()
            )
            try {
                val key = archiveKey(true)
                atomicWrite(dataFile(id)) { output -> file.inputStream().buffered().use {
                    writeEncrypted(it, output, entry.sizeBytes, key, "audio:$id")
                } }
                writeEntry(entry, key)
                archiveRevision++
            } catch (e: Exception) {
                dataFile(id).delete()
                metaFile(id).delete()
                throw e
            }
            file.delete()
            entry
        }
        // Never take the backup monitor while holding the archive lock: export/restore
        // take them in the opposite order. Cleanup cannot change a successful commit.
        runCatching { prune() }
        return committed
    }

    fun listEntries(): List<RecordingEntry> = listEntriesChecked(strict = false)

    private fun listEntriesChecked(strict: Boolean, guard: () -> Unit = {}): List<RecordingEntry> = synchronized(lock) {
        guard()
        val candidates = archive.listFiles { f -> f.name.endsWith(".meta") }?.toList()
            ?: if (archive.exists() && strict) throw IOException("Unable to enumerate recording archive") else emptyList()
        if (candidates.isEmpty()) return@synchronized emptyList()
        val key = archiveKey(false)
        val entries = candidates.mapNotNull { file ->
            guard()
            val id = file.name.removeSuffix(".meta")
            if (!validId(id) || !file.isFile || !dataFile(id).isFile) {
                if (strict) throw IOException("Corrupt archive: recording metadata without audio")
                return@mapNotNull null
            }
            // Do not conceal corrupt committed data in a portable backup.
            readEntry(id, key)
        }
        guard()
        entries.sortedByDescending { it.recordedAt }
    }

    /**
     * Return an authenticated random-access decoder source for this entry. Audio plaintext is
     * bounded to the reader's in-memory chunk and the framework decoder; no temp audio file.
     */
    internal fun openPlaybackSource(entry: RecordingEntry, guard: () -> Unit): MediaDataSource = synchronized(lock) {
        guard()
        require(validId(entry.id))
        val key = archiveKey(false)
        val stored = readEntry(entry.id, key)
        require(stored.sizeBytes == entry.sizeBytes) { "Recording changed" }
        encryptedDataSource(dataFile(stored.id), stored.sizeBytes, key, "audio:${stored.id}", guard)
    }

    /** Verify every authenticated chunk before opening the user-selected plaintext export destination. */
    internal fun exportVerified(entry: RecordingEntry, guard: () -> Unit, openOutput: () -> OutputStream) = synchronized(lock) {
        guard()
        require(validId(entry.id))
        val stored = readEntry(entry.id, archiveKey(false))
        require(stored.sizeBytes == entry.sizeBytes)
        val discard = object : OutputStream() {
            override fun write(b: Int) = Unit
            override fun write(b: ByteArray, off: Int, len: Int) = Unit
        }
        exportPortableEntry(stored, discard, guard)
        guard()
        openOutput().use { exportPortableEntry(stored, it, guard) }
    }

    fun export(id: String, output: OutputStream) = synchronized(lock) {
        require(validId(id))
        val key = archiveKey(false)
        val entry = readEntry(id, key)
        dataFile(id).inputStream().buffered().use {
            readEncrypted(it, output, key, "audio:$id", entry.sizeBytes, MAX_AUDIO_BYTES)
        }
    }

    /**
     * Called only from the explicit successful device-credential result in a resumed backup UI.
     * The returned capability becomes invalid on pause, lock, or close.
     */
    internal fun beginPortableSession(activity: Activity, deviceCredentialConfirmed: Boolean): PortableArchiveSession {
        check(Looper.myLooper() == Looper.getMainLooper()) { "Begin backup session on the main thread" }
        require(deviceCredentialConfirmed && activity.applicationContext === app) { "Device authentication required" }
        val dedup = PortableDedupCache()
        return PortableArchiveSession(
            activity,
            list = { guard -> synchronized(lock) {
                guard()
                listEntriesChecked(strict = true, guard = guard).filterNot { it.source == "greeting" }.also { entries ->
                    require(entries.all(::isPortableRecording)) { "An archive entry cannot be safely exported" }
                }
            } },
            export = { id, output, guard -> synchronized(lock) {
                guard()
                require(validId(id))
                val entry = readEntry(id, archiveKey(false))
                require(isPortableRecording(entry)) { "Greeting excluded from portable recording backups" }
                exportPortableEntry(entry, output, guard)
            } },
            restore = { entry, input, guard, beforePublish -> restorePortable(entry, input, guard, dedup, beforePublish) },
            deleteCreated = ::delete
        )
    }

    private fun exportPortableEntry(entry: RecordingEntry, output: OutputStream, guard: () -> Unit) {
        guard()
        val key = archiveKey(false)
        dataFile(entry.id).inputStream().buffered().use {
            readEncrypted(it, output, key, "audio:${entry.id}", entry.sizeBytes, MAX_AUDIO_BYTES, guard)
        }
        guard()
    }

    /**
     * No plaintext file: source bytes are validated, hashed and reencrypted directly from the
     * authenticated backup stream. The encrypted staging file is inspected via random-access
     * MediaDataSource before metadata becomes visible.
     */
    private fun restorePortable(original: RecordingEntry, input: InputStream, guard: () -> Unit,
                                cache: PortableDedupCache, beforePublish: (String) -> Unit): PortableRestoreResult =
        synchronized(lock) {
            guard()
            require(isPortableRecording(original)) { "Invalid portable recording metadata" }
            ensureDirectory(archive)
            val id = generateSequence { UUID.randomUUID().toString() }.first { !dataFile(it).exists() && !metaFile(it).exists() }
            val restored = original.copy(id = id)
            val hash = MessageDigest.getInstance("SHA-256")
            val key = archiveKey(true)
            try {
                atomicWrite(dataFile(id)) { output ->
                    writeEncrypted(DigestInputStream(input, hash), output, restored.sizeBytes, key,
                        "audio:$id", verifyEnd = false, guard = guard)
                }
                guard()
                val actualDigest = hash.digest().toHexKey()
                val revision = archiveRevision
                // A session-local hash index avoids quadratic re-decryption of same-metadata items.
                val duplicate = cache.find(revision, original, actualDigest,
                    snapshot = { listEntriesChecked(strict = true, guard = guard) },
                    digestOf = { candidate ->
                        val digest = MessageDigest.getInstance("SHA-256")
                        val sink = object : OutputStream() {
                            override fun write(b: Int) { digest.update(b.toByte()) }
                            override fun write(b: ByteArray, off: Int, len: Int) { digest.update(b, off, len) }
                        }
                        exportPortableEntry(candidate, sink, guard)
                        digest.digest().toHexKey()
                    })
                guard()
                if (duplicate != null) {
                    if (!dataFile(id).delete()) throw IOException("Could not clear duplicate staging file")
                    return@synchronized PortableRestoreResult(duplicate, false)
                }
                // Validate that the reencrypted bytes are actual audio, without a cleartext file.
                val actualDuration = encryptedDuration(dataFile(id), restored.sizeBytes, key, "audio:$id", guard)
                require(actualDuration > 0) { "Unreadable portable audio" }
                guard()
                // Caller records this new ID in the durable restore journal before it is visible.
                beforePublish(id)
                guard()
                writeEntry(restored, key)
                guard()
                archiveRevision++
                cache.recordCreated(revision, archiveRevision, restored, actualDigest)
                PortableRestoreResult(restored, true)
            } catch (e: Exception) {
                dataFile(id).delete()
                metaFile(id).delete()
                throw e
            }
        }

    private fun encryptedDataSource(file: File, length: Long, key: SecretKey,
                                    context: String, guard: () -> Unit): MediaDataSource {
        val reader = EncryptedRecordingReader(file,length,key,context,guard)
        return object : MediaDataSource() {
            override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int =
                reader.readAt(position,buffer,offset,size)
            override fun getSize(): Long = reader.length
            override fun close() = reader.close()
        }
    }

    private fun encryptedDuration(file: File, length: Long, key: SecretKey, context: String, guard: () -> Unit): Long {
        val retriever = MediaMetadataRetriever()
        val source = encryptedDataSource(file,length,key,context,guard)
        return try {
            retriever.setDataSource(source)
            val hasAudio = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
            if (!hasAudio) 0L else retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } finally {
            runCatching { retriever.release() }
            runCatching { source.close() }
        }
    }

    fun setFavorite(id: String, favorite: Boolean) = synchronized(lock) {
        require(validId(id))
        val key = archiveKey(false)
        val entry = readEntry(id, key)
        if (entry.favorite != favorite) {
            writeEntry(entry.copy(favorite = favorite), key)
            archiveRevision++
        }
    }

    /** Only a real saved message can be marked. The foreground authorization guard
     * also prevents queued player callbacks from changing state after screen lock. */
    internal fun setMessageListened(id: String, listened: Boolean, guard: () -> Unit): Boolean = synchronized(lock) {
        guard()
        require(validId(id))
        if (!dataFile(id).isFile || !metaFile(id).isFile) return@synchronized false
        val key = archiveKey(false)
        val entry = readEntry(id, key)
        if (entry.source != "answering") return@synchronized false
        guard()
        if (entry.listened != listened) {
            writeEntry(entry.copy(listened = listened), key)
            archiveRevision++
        }
        true
    }

    fun delete(id: String): Boolean = synchronized(lock) {
        require(validId(id))
        // Leave the metadata for a retry if deleting the audio failed.
        val data = dataFile(id)
        val meta = metaFile(id)
        val existed = data.exists() || meta.exists()
        val removed = (!data.exists() || data.delete()) && (!meta.exists() || meta.delete())
        if (existed) archiveRevision++
        removed
    }

    /**
     * A worker-only pass. The same monitor as portable export/restore serializes
     * retention against those transactions; the durable journal is a restart gate.
     * Re-read the explicit local policy before each unlink, under its setter lock.
     */
    internal fun prune(
        now: Long = System.currentTimeMillis(),
        active: () -> Boolean = { true },
    ): Boolean = synchronized(PhoneBackup) backup@{
        fun stable(): Boolean = active() &&
            PortableBackupRecovery.epoch() % 2L == 0L &&
            !PortableBackupRecovery.hasPending(app)
        if (!stable()) return@backup false
        synchronized(lock) archivePass@{
            val prefs = MediaPreferences(app)
            val days = synchronized(retentionPolicyLock) { prefs.retentionDaysOrNull() }
                ?: return@archivePass false
            if (days == 0) return@archivePass true
            val cutoff = retentionCutoff(now, days) ?: return@archivePass false
            if (!stable()) return@archivePass false
            val entries = listEntriesChecked(strict = true) {
                if (!stable()) throw IOException("Retention interrupted")
            }
            for (entry in entries) {
                if (!retentionEligible(entry.source, entry.favorite, entry.recordedAt, cutoff)) continue
                val removed = synchronized(retentionPolicyLock) {
                    if (!stable() || prefs.retentionDaysOrNull() != days) false
                    else delete(entry.id)
                }
                if (!removed) return@archivePass false
            }
            true
        }
    }

    /** Remove abandoned temporary copies after an interrupted app process. */
    fun cleanupStaleTemporaryFiles(now: Long = System.currentTimeMillis()) = synchronized(lock) {
        val cutoff = now - 86_400_000L
        work.listFiles()?.filter { it.isFile && it.name.startsWith("audio-") && it.lastModified() < cutoff }
            ?.forEach { it.delete() }
        archive.listFiles()?.filter { file ->
            if (!file.isFile || file.lastModified() >= cutoff) false
            else if (file.name.startsWith(".archive-") && file.name.endsWith(".part")) true
            else file.name.endsWith(".audio") && validId(file.name.removeSuffix(".audio")) &&
                !metaFile(file.name.removeSuffix(".audio")).exists()
        }?.forEach { it.delete() }
        // Missing .audio for committed .meta is corruption and must not be removed silently.
    }

    private fun writeEntry(entry: RecordingEntry, key: SecretKey) {
        val meta = JSONObject().put("displayName", entry.displayName).put("recordedAt", entry.recordedAt)
            .put("durationMs", entry.durationMs).put("source", entry.source).put("mimeType", entry.mimeType)
            .put("sizeBytes", entry.sizeBytes).put("favorite", entry.favorite)
            .put("listened", entry.source == "answering" && entry.listened).toString().toByteArray(Charsets.UTF_8)
        require(meta.size <= MAX_META_BYTES)
        atomicWrite(metaFile(entry.id)) { out ->
            writeEncrypted(meta.inputStream(), out, meta.size.toLong(), key, "meta:${entry.id}")
        }
    }

    private fun readEntry(id: String, key: SecretKey): RecordingEntry {
        val buffer = java.io.ByteArrayOutputStream()
        metaFile(id).inputStream().buffered().use {
            readEncrypted(it, buffer, key, "meta:$id", null, MAX_META_BYTES.toLong())
        }
        val json = JSONObject(buffer.toString("UTF-8"))
        return RecordingEntry(id, json.getString("displayName"), json.getLong("recordedAt"),
            json.getLong("durationMs"), json.getString("source"), json.getString("mimeType"),
            json.getLong("sizeBytes"), json.optBoolean("favorite"),
            json.getString("source") == "answering" && json.optBoolean("listened", false))
    }

    private fun dataFile(id: String) = File(archive, "$id.audio")
    private fun metaFile(id: String) = File(archive, "$id.meta")

    private fun archiveKey(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        check(create && archive.listFiles { f -> f.name.endsWith(".meta") }.isNullOrEmpty()) {
            "Voice archive key unavailable"
        }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
            generateKey()
        }
    }

    private fun duration(file: File): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Exception) { 0L } finally { runCatching { retriever.release() } }
    }

    private fun atomicWrite(target: File, writer: (OutputStream) -> Unit) {
        val tmp = File.createTempFile(".archive-", ".part", target.parentFile)
        try {
            tmp.outputStream().use { fd ->
                val out = BufferedOutputStream(fd)
                writer(out)
                out.flush()
                fd.fd.sync()
            }
            if (!tmp.renameTo(target)) throw IOException("Archive write failed")
        } finally { tmp.delete() }
    }

    private fun copyBounded(input: InputStream, out: OutputStream) {
        val buffer = ByteArray(CHUNK)
        var sum = 0L
        while (true) {
            val count = input.read(buffer)
            if (count == -1) break
            sum += count
            if (sum > MAX_AUDIO_BYTES) throw IOException("Recording exceeds size limit")
            if (count > 0) out.write(buffer, 0, count)
        }
    }

    companion object {
        private val lock = Any()
        // All archive mutation and revision reads are under lock, in the app's single process.
        private var archiveRevision = 0L
        private fun ByteArray.toHexKey(): String = joinToString("") {
            "%02x".format(java.util.Locale.ROOT, it.toInt() and 255)
        }
        private const val KEY_ALIAS = "darkline.voice.archive.v1"
        private const val MAGIC = RecordingChunkFormat.MAGIC
        private const val CHUNK = RecordingChunkFormat.CHUNK
        private const val IV_LENGTH = RecordingChunkFormat.IV_LENGTH
        private const val TAG_BYTES = RecordingChunkFormat.TAG_BYTES
        private const val MAX_META_BYTES = 16 * 1024
        const val MAX_AUDIO_BYTES = 128L * 1024 * 1024
        private val SOURCES = setOf("sip", "sim", "import", "answering", "greeting")

        private fun ensureDirectory(file: File) {
            if (!file.isDirectory && !file.mkdirs() && !file.isDirectory) throw IOException("Storage unavailable")
        }
        private fun validId(id: String) = runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)

        // Bounded AEAD chunks avoid the provider buffering an entire long recording on decrypt.
        // Authenticate stream identity, total plaintext size and chunk index as associated data.
        private fun aad(context: String, size: Long, index: Int): ByteArray =
            RecordingChunkFormat.aad(context,size,index)

        private fun writeEncrypted(input: InputStream, output: OutputStream, length: Long,
                                   key: SecretKey, context: String, verifyEnd: Boolean = true,
                                   guard: () -> Unit = {}) {
            val src = DataInputStream(input)
            val dst = DataOutputStream(output)
            dst.writeInt(MAGIC)
            dst.writeLong(length)
            val temp = ByteArray(CHUNK)
            var remaining = length
            var index = 0
            while (remaining > 0) {
                guard()
                val count = minOf(remaining, CHUNK.toLong()).toInt()
                src.readFully(temp, 0, count)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key) // provider supplies independent random nonces
                require(cipher.iv.size == IV_LENGTH)
                cipher.updateAAD(aad(context, length, index++))
                dst.write(cipher.iv)
                dst.write(cipher.doFinal(temp, 0, count))
                remaining -= count
            }
            guard()
            if (verifyEnd && src.read() != -1) throw IOException("Source length changed")
        }

        private fun readEncrypted(input: InputStream, out: OutputStream, key: SecretKey,
                                  context: String, expectedLength: Long?, maxLength: Long, guard: () -> Unit = {}) {
            val src = DataInputStream(BufferedInputStream(input))
            if (src.readInt() != MAGIC) throw IOException("Invalid audio archive format")
            val length = src.readLong()
            if (length !in 1..maxLength || (expectedLength != null && length != expectedLength))
                throw IOException("Invalid stored length")
            var remaining = length
            var index = 0
            val iv = ByteArray(IV_LENGTH)
            val encrypted = ByteArray(CHUNK + TAG_BYTES)
            while (remaining > 0) {
                guard()
                val count = minOf(remaining, CHUNK.toLong()).toInt()
                src.readFully(iv)
                src.readFully(encrypted, 0, count + TAG_BYTES)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
                cipher.updateAAD(aad(context, length, index++))
                out.write(cipher.doFinal(encrypted, 0, count + TAG_BYTES))
                remaining -= count
            }
            guard()
            if (src.read() != -1) throw IOException("Trailing content in audio archive")
        }
    }
}
