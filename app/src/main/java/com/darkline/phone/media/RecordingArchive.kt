package com.darkline.phone.media

import android.content.Context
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
import java.nio.ByteBuffer
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class RecordingEntry(
    val id: String,
    val displayName: String,
    val recordedAt: Long,
    val durationMs: Long,
    val source: String,
    val mimeType: String,
    val sizeBytes: Long,
    val favorite: Boolean = false
)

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

    fun importDocument(uri: Uri): RecordingEntry {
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
            return commitTemporary(file, name, durationMs = duration, source = "import", mimeType = mime)
        } finally {
            file.delete()
        }
    }

    fun commitTemporary(
        file: File,
        displayName: String,
        recordedAt: Long = System.currentTimeMillis(),
        durationMs: Long = 0L,
        source: String = "sip",
        mimeType: String = "audio/wav"
    ): RecordingEntry = synchronized(lock) {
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
        } catch (e: Exception) {
            dataFile(id).delete()
            metaFile(id).delete()
            throw e
        }
        file.delete()
        // Retention also runs when new recordings arrive, even if the archive is never opened.
        // A cleanup failure must not misreport the already committed audio as unsuccessful.
        runCatching { prune(retentionDays = MediaPreferences(app).retentionDays) }
        entry
    }

    fun listEntries(): List<RecordingEntry> = synchronized(lock) {
        val candidates = archive.listFiles { f -> f.name.endsWith(".meta") }?.toList().orEmpty()
        if (candidates.isEmpty()) return@synchronized emptyList()
        val key = archiveKey(false)
        val entries = candidates.mapNotNull { file ->
            val id = file.name.removeSuffix(".meta")
            if (!validId(id) || !dataFile(id).isFile) return@mapNotNull null
            // Do not hide a corrupt entry as a successful empty archive.
            readEntry(id, key)
        }
        entries.sortedByDescending { it.recordedAt }
    }

    fun openForPlayback(entry: RecordingEntry): File {
        val out = newTemporaryFile("audio")
        return try {
            out.outputStream().buffered().use { export(entry.id, it) }
            out
        } catch (e: Exception) {
            out.delete()
            throw e
        }
    }

    fun export(id: String, output: OutputStream) = synchronized(lock) {
        require(validId(id))
        val key = archiveKey(false)
        val entry = readEntry(id, key)
        dataFile(id).inputStream().buffered().use {
            readEncrypted(it, output, key, "audio:$id", entry.sizeBytes, MAX_AUDIO_BYTES)
        }
    }

    fun setFavorite(id: String, favorite: Boolean) = synchronized(lock) {
        require(validId(id))
        val key = archiveKey(false)
        val entry = readEntry(id, key)
        writeEntry(entry.copy(favorite = favorite), key)
    }

    fun delete(id: String): Boolean = synchronized(lock) {
        require(validId(id))
        // Leave the metadata for a retry if deleting the audio failed.
        val data = dataFile(id)
        val meta = metaFile(id)
        (!data.exists() || data.delete()) && (!meta.exists() || meta.delete())
    }

    fun prune(now: Long = System.currentTimeMillis(), retentionDays: Int) = synchronized(lock) {
        if (retentionDays <= 0) return@synchronized
        val cutoff = now - retentionDays.toLong() * 86_400_000L
        listEntries().filter { !it.favorite && it.source != "greeting" && it.recordedAt < cutoff }.forEach { delete(it.id) }
    }

    /** Remove abandoned temporary copies after an interrupted app process. */
    fun cleanupStaleTemporaryFiles(now: Long = System.currentTimeMillis()) {
        work.listFiles()?.filter { it.isFile && it.name.startsWith("audio-") && it.lastModified() < now - 86_400_000L }
            ?.forEach { it.delete() }
    }

    private fun writeEntry(entry: RecordingEntry, key: SecretKey) {
        val meta = JSONObject().put("displayName", entry.displayName).put("recordedAt", entry.recordedAt)
            .put("durationMs", entry.durationMs).put("source", entry.source).put("mimeType", entry.mimeType)
            .put("sizeBytes", entry.sizeBytes).put("favorite", entry.favorite).toString().toByteArray(Charsets.UTF_8)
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
            json.getLong("sizeBytes"), json.optBoolean("favorite"))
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
        private const val KEY_ALIAS = "darkline.voice.archive.v1"
        private const val MAGIC = 0x444C5631
        private const val CHUNK = 64 * 1024
        private const val IV_LENGTH = 12
        private const val TAG_BYTES = 16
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
            ByteBuffer.allocate(12 + context.toByteArray(Charsets.UTF_8).size)
                .putLong(size).putInt(index).put(context.toByteArray(Charsets.UTF_8)).array()

        private fun writeEncrypted(input: InputStream, output: OutputStream, length: Long,
                                   key: SecretKey, context: String) {
            val src = DataInputStream(input)
            val dst = DataOutputStream(output)
            dst.writeInt(MAGIC)
            dst.writeLong(length)
            val temp = ByteArray(CHUNK)
            var remaining = length
            var index = 0
            while (remaining > 0) {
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
            if (src.read() != -1) throw IOException("Source length changed")
        }

        private fun readEncrypted(input: InputStream, out: OutputStream, key: SecretKey,
                                  context: String, expectedLength: Long?, maxLength: Long) {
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
                val count = minOf(remaining, CHUNK.toLong()).toInt()
                src.readFully(iv)
                src.readFully(encrypted, 0, count + TAG_BYTES)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
                cipher.updateAAD(aad(context, length, index++))
                out.write(cipher.doFinal(encrypted, 0, count + TAG_BYTES))
                remaining -= count
            }
            if (src.read() != -1) throw IOException("Trailing content in audio archive")
        }
    }
}
