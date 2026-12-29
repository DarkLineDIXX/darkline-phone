// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.data

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import com.darkline.phone.media.MediaPreferences
import com.darkline.phone.media.PortableArchiveSession
import com.darkline.phone.media.RecordingArchive
import com.darkline.phone.media.RecordingEntry
import com.darkline.phone.media.isPortableRecording
import com.darkline.phone.media.normalizeMediaMatch
import com.darkline.phone.screening.ScreeningStore
import com.darkline.phone.ui.SpeedDialStore
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal object PhoneBackup {
    private const val mediaPrefs = "darkline_media"
    private const val currentSchema = 2 // authenticated stream format/header, also legacy v2 manifest
    private const val shortcutsManifestSchema = 3 // same stream cipher, explicit additional data category
    private const val legacySchema = 1
    private const val maxRecordings = 512
    private const val maxAudioBytes = 512L * 1024 * 1024
    private val numberSetKeys = setOf("record_numbers", "answering_exceptions", "answering_immediate")
    private val pausedKeys = setOf("sip_auto_record", "answering_enabled")
    private val mediaBools = setOf(
        "vibrate_on_connect", "vibrate_on_disconnect", "announce_on_lock",
        "sip_noise_suppression", "answering_signal", "crop_video", "flip_to_silence",
        "record_all", "record_unknown", "record_hidden",
    )
    private val mediaInts = mapOf(
        "answering_delay_s" to 3..60,
        "answering_start_hour" to 0..23,
        "answering_end_hour" to 0..23,
    )
    private val mediaEnums = mapOf(
        "announce_mode" to setOf("off", "headset", "always"),
        "theme_mode" to setOf("system", "light", "dark", "amoled"),
        "palette_mode" to setOf("system", "prism"),
        "glass_mode" to setOf("auto", "reduced", "off"),
    )

    internal class EncryptedStage(
        val file: File,
        val secret: BackupStreamCipher.KeyHeader,
        val manifestHash: ByteArray,
    ) : AutoCloseable {
        override fun close() { secret.close(); file.delete() }
    }

    data class Preview(
        val media: Map<String, Any>,
        val numberSets: Map<String, Set<String>>?,
        val rules: String,
        val ruleCount: Int,
        val labelCount: Int,
        val recordings: List<RecordingEntry>,
        internal val stage: EncryptedStage?,
        val shortcuts: Map<String, String>? = null,
        val screeningDiff: ScreeningStore.RestoreDiff? = null,
    ) : AutoCloseable {
        val settingsCount: Int get() = media.size + (numberSets?.size ?: 0)
        val recordingCount: Int get() = recordings.size
        val shortcutCount: Int get() = shortcuts?.size ?: 0
        val recordingBytes: Long get() = recordings.sumOf { it.sizeBytes }
        override fun close() { stage?.close() }
    }

    data class RestoreResult(val imported: Int, val duplicates: Int)

    data class RestoreOptions(
        val ruleMode: ScreeningStore.RestoreMode = ScreeningStore.RestoreMode.MERGE_DORMANT,
        val importShortcuts: Boolean = false,
    )

    fun export(
        context: Context, uri: Uri, password: CharArray, archive: PortableArchiveSession? = null,
        checkActive: () -> Unit = {},
    ) = exportWithOptions(context, uri, password, archive, includeShortcuts = false, checkActive = checkActive)

    @Synchronized
    fun exportWithOptions(
        context: Context, uri: Uri, password: CharArray, archive: PortableArchiveSession? = null,
        includeShortcuts: Boolean = false, checkActive: () -> Unit = {},
    ) {
        if (PortableBackupRecovery.hasPending(context)) throw IOException("Restore recovery pending")
        val prefs = context.getSharedPreferences(mediaPrefs, Context.MODE_PRIVATE)
        checkActive()
        val media = validSettings(prefs.all.filterValues { it != null }.mapValues { it.value!! })
        val numbers = MediaPreferences(context).exportPortableNumberSets()
        val shortcuts = if (includeShortcuts) SpeedDialStore(context).exportPortable() else null
        val recordings = archive?.listEntries().orEmpty()
        require(recordings.size <= maxRecordings && recordings.sumOf { it.sizeBytes } <= maxAudioBytes)
        require(recordings.all(::isPortableRecording) && recordings.map { it.id }.distinct().size == recordings.size)
        val configObject = JSONObject().apply {
            media.forEach { (key, value) -> put(key, if (value is Set<*>) JSONArray(value.toList()) else value) }
        }
        val numberObject = JSONObject().apply { numbers.forEach { (key, values) -> put(key, JSONArray(values.sorted())) } }
        val data = JSONObject().put("schema", if (shortcuts != null) shortcutsManifestSchema else currentSchema)
            .put("media", configObject).put("numberSets", numberObject)
            .put("rules", ScreeningStore.exportRules(context))
            .put("recordings", JSONArray(recordings.map(::entryJson)))
        shortcuts?.let { data.put("shortcuts", JSONObject(it)) }
        val manifest = data.toString().toByteArray(Charsets.UTF_8)
        try {
            require(manifest.size in 1..BackupCipher.maxPayload)
            BackupStreamCipher.create(password).use { secret ->
                checkActive()
                context.contentResolver.openOutputStream(uri, "wt")?.use { raw ->
                    BackupStreamCipher.writer(raw.buffered(), secret).use { encrypted ->
                        val out = DataOutputStream(encrypted)
                        out.writeInt(manifest.size); out.write(manifest)
                        for (recording in recordings) {
                            checkActive()
                            val exact = ExactOutput(out, recording.sizeBytes, checkActive)
                            archive?.export(recording.id, exact) ?: throw IOException("Archive authorization unavailable")
                            if (exact.remaining != 0L) throw IOException("Recording changed during export")
                        }
                        checkActive()
                        encrypted.finish()
                    }
                } ?: throw IOException("Cannot open export")
            }
        } finally { manifest.fill(0) }
    }

    /** Copies only encrypted bytes to cache, verifies every frame and EOF before showing a preview. */
    fun preview(context: Context, uri: Uri, password: CharArray, checkActive: () -> Unit = {}): Preview {
        val staged = stageCiphertext(context, uri, checkActive)
        var secret: BackupStreamCipher.KeyHeader? = null
        var retained = false
        try {
            val version = staged.inputStream().buffered().use { input ->
                val signature = ByteArray(5)
                DataInputStream(input).readFully(signature)
                if (!signature.copyOf(4).contentEquals(byteArrayOf(0x44, 0x4c, 0x50, 0x42)))
                    throw BackupCipher.InvalidBackup(BackupCipher.InvalidBackup.Kind.FORMAT)
                signature[4].toInt()
            }
            if (version == legacySchema) {
                val container = staged.inputStream().use { readBounded(it, BackupCipher.maxContainer) }
                val plaintext = BackupCipher.decrypt(container, password)
                return try {
                    parseManifest(plaintext, legacySchema).let {
                        it.copy(screeningDiff = ScreeningStore.previewRestore(context, it.rules))
                    }
                } finally { plaintext.fill(0) }
            }
            if (version != currentSchema) throw BackupCipher.InvalidBackup(BackupCipher.InvalidBackup.Kind.VERSION)
            val opened = staged.inputStream().buffered().use { BackupStreamCipher.open(it, password) }
            secret = opened
            val result = staged.inputStream().buffered().use { source ->
                BackupStreamCipher.reader(source, opened).use { decrypted ->
                    val input = DataInputStream(decrypted)
                    val manifest = readManifest(input)
                    try {
                        val config = parseManifest(manifest, currentSchema)
                        for (recording in config.recordings) skipExactly(input, recording.sizeBytes, checkActive)
                        if (input.read() != -1) throw BackupCipher.InvalidBackup(BackupCipher.InvalidBackup.Kind.FORMAT)
                        config.copy(stage = EncryptedStage(staged, opened, digest(manifest)),
                            screeningDiff = ScreeningStore.previewRestore(context, config.rules))
                    } finally { manifest.fill(0) }
                }
            }
            checkActive()
            retained = true
            return result
        } finally {
            if (!retained) { secret?.close(); staged.delete() }
        }
    }

    /**
     * Complete restore reopens the same immutable private encrypted staging copy. Only newly
     * imported recordings can be rolled back; existing audio and call logs are never changed.
     */
    fun restore(
        context: Context, preview: Preview, archive: PortableArchiveSession? = null,
        checkActive: () -> Unit = {},
    ): RestoreResult = restoreWithOptions(context, preview, archive, RestoreOptions(), checkActive)

    @Synchronized
    fun restoreWithOptions(
        context: Context, preview: Preview, archive: PortableArchiveSession? = null,
        options: RestoreOptions = RestoreOptions(), checkActive: () -> Unit = {},
    ): RestoreResult {
        require(!options.importShortcuts || preview.shortcuts != null)
        if (!reconcileInterruptedRestore(context)) throw IOException("Restore recovery pending")
        val journal = PortableBackupRecovery.begin(context)
        val created = mutableListOf<String>()
        var duplicates = 0
        try {
            val stage = preview.stage
            if (stage != null) stage.file.inputStream().buffered().use { source ->
                BackupStreamCipher.reader(source, stage.secret).use { decrypted ->
                    val input = DataInputStream(decrypted)
                    val manifest = readManifest(input)
                    try {
                        if (!MessageDigest.isEqual(digest(manifest), stage.manifestHash))
                            throw BackupCipher.InvalidBackup(BackupCipher.InvalidBackup.Kind.INTEGRITY)
                    } finally { manifest.fill(0) }
                    for (recording in preview.recordings) {
                        checkActive()
                        if (archive == null) {
                            skipExactly(input, recording.sizeBytes, checkActive)
                        } else {
                            val exact = ExactInput(input, recording.sizeBytes, checkActive)
                            val result = archive.restorePortable(recording, exact, beforePublish = journal::beforePublish)
                            if (result.created) created.add(result.entry.id) else duplicates++
                            if (exact.remaining != 0L) throw IOException("Recording import incomplete")
                        }
                    }
                    if (input.read() != -1) throw BackupCipher.InvalidBackup(BackupCipher.InvalidBackup.Kind.FORMAT)
                }
            }
            checkActive()
            restoreConfiguration(context, preview, journal, options)
            checkActive()
            journal.commit()
            return RestoreResult(created.size, duplicates)
        } catch (failure: Exception) {
            if (!PortableBackupRecovery.reconcile(context))
                throw IOException("Restore recovery pending; restart the app to retry", failure)
            throw failure
        }
    }

    /** Startup/backup-screen gate; never expose partially restored rules to telephony. */
    @Synchronized
    fun reconcileInterruptedRestore(context: Context): Boolean {
        val recovered = PortableBackupRecovery.reconcile(context)
        if (recovered) {
            runCatching { RecordingArchive(context).cleanupStaleTemporaryFiles() }
            cleanStaleStages(File(context.cacheDir, "darkline-backup-stage"))
        }
        return recovered
    }

    private fun restoreConfiguration(
        context: Context, preview: Preview, journal: PortableBackupRecovery.Journal, options: RestoreOptions,
    ) {
        val prefs = context.getSharedPreferences(mediaPrefs, Context.MODE_PRIVATE)
        val keys = preview.media.keys + pausedKeys
        val old = prefs.all.filterKeys { it in keys }.filterValues { it != null }.mapValues { it.value!! }
        val numberPrefs = MediaPreferences(context)
        val oldSets = if (preview.numberSets != null) numberPrefs.exportPortableNumberSets() else null
        val mergedSets = oldSets?.mapValues { (key, values) ->
            (values + preview.numberSets.orEmpty()[key].orEmpty()).also { require(it.size <= 500) }
        }
        // Shortcut rollback is recorded before any write. On merge, occupied slots
        // keep the current destination; a restored slot never initiates a call.
        val oldShortcuts = if (options.importShortcuts) SpeedDialStore(context).exportPortable() else null
        val mergedShortcuts = oldShortcuts?.let { requireNotNull(preview.shortcuts) + it }
        journal.beforeConfig(PortableBackupRecovery.Configuration(
            keys, old, oldSets, ScreeningStore.exportRules(context), oldShortcuts,
        ))
        val changes = prefs.edit()
        preview.media.forEach { (key, value) -> changes.write(key, value) }
        // Never reactivate recording/auto-answer on imported contact rules.
        pausedKeys.forEach { changes.putBoolean(it, false) }
        if (!changes.commit()) {
            rollbackMedia(prefs, keys, old)
            throw IOException("Cannot restore preferences")
        }
        var numbersAttempted = false
        try {
            if (mergedSets != null) {
                numbersAttempted = true
                numberPrefs.restorePortableNumberSets(mergedSets)
            }
            if (!ScreeningStore.restoreRulesSafely(context, preview.rules, options.ruleMode))
                throw IOException("Cannot apply selected rule restore policy")
            if (mergedShortcuts != null && !SpeedDialStore(context).restorePortableSnapshot(mergedShortcuts))
                throw IOException("Cannot merge shortcuts")
        } catch (failure: Exception) {
            if (numbersAttempted && oldSets != null) runCatching { numberPrefs.restorePortableNumberSets(oldSets) }
                .exceptionOrNull()?.let(failure::addSuppressed)
            if (!rollbackMedia(prefs, keys, old))
                failure.addSuppressed(IOException("Cannot restore previous preferences"))
            throw failure
        }
    }

    private fun parseManifest(plaintext: ByteArray, expectedSchema: Int): Preview {
        val root = JSONObject(plaintext.toString(Charsets.UTF_8))
        val actualSchema = root.getInt("schema")
        if (actualSchema != expectedSchema && !(expectedSchema == currentSchema && actualSchema == shortcutsManifestSchema))
            throw BackupCipher.InvalidBackup(BackupCipher.InvalidBackup.Kind.VERSION)
        if (actualSchema == shortcutsManifestSchema) {
            require(root.keys().asSequence().toSet() ==
                setOf("schema", "media", "numberSets", "rules", "recordings", "shortcuts"))
        } else require(!root.has("shortcuts"))
        val media = root.getJSONObject("media")
        val rules = root.getString("rules")
        if (!ScreeningStore.validateRules(rules))
            throw BackupCipher.InvalidBackup(BackupCipher.InvalidBackup.Kind.FORMAT)
        val settings = buildMap<String, Any> {
            media.keys().forEach { key ->
                val raw = media.get(key)
                put(key, if (raw is JSONArray) stringSet(raw, 7) else raw)
            }
        }
        val numbers = root.optJSONObject("numberSets")?.let { json ->
            val keys = json.keys().asSequence().toSet()
            require(keys == numberSetKeys)
            keys.associateWith { key ->
                stringSet(json.getJSONArray(key), 500).also { values ->
                    require(values.all { it.length <= 160 && normalizeMediaMatch(it) == it })
                }
            }
        }
        val entries = root.optJSONArray("recordings")
        require(actualSchema != legacySchema || (entries == null && numbers == null))
        val shortcuts = if (actualSchema == shortcutsManifestSchema) {
            val json = root.getJSONObject("shortcuts")
            require(json.length() <= 8)
            json.keys().asSequence().associateWith { key ->
                json.get(key) as? String ?: error("Invalid shortcut")
            }.also { require(SpeedDialStore.validPortable(it)) }
        } else null
        val recordings = entries?.let { array ->
            require(array.length() <= maxRecordings)
            (0 until array.length()).map { parseEntry(array.getJSONObject(it)) }
        }.orEmpty()
        require(recordings.sumOf { it.sizeBytes } <= maxAudioBytes)
        require(recordings.map { it.id }.distinct().size == recordings.size)
        val contents = if (rules.trimStart().startsWith("[")) null else JSONObject(rules)
        val rulesCount = contents?.getJSONArray("rules")?.length() ?: JSONArray(rules).length()
        return Preview(validSettings(settings), numbers, rules, rulesCount,
            contents?.optJSONObject("labels")?.length() ?: 0, recordings, null, shortcuts)
    }

    private fun entryJson(entry: RecordingEntry) = JSONObject().put("id", entry.id)
        .put("displayName", entry.displayName).put("recordedAt", entry.recordedAt)
        .put("durationMs", entry.durationMs).put("source", entry.source)
        .put("mimeType", entry.mimeType).put("sizeBytes", entry.sizeBytes).put("favorite", entry.favorite)
        .put("listened", entry.source == "answering" && entry.listened)

    private fun parseEntry(json: JSONObject): RecordingEntry {
        val id = json.getString("id")
        require(UUID.fromString(id).toString() == id)
        return RecordingEntry(id, json.getString("displayName"), json.getLong("recordedAt"),
            json.getLong("durationMs"), json.getString("source"), json.getString("mimeType"),
            json.getLong("sizeBytes"), json.getBoolean("favorite"),
            json.getString("source") == "answering" && json.optBoolean("listened", false)).also { require(isPortableRecording(it)) }
    }

    private fun stringSet(array: JSONArray, max: Int): Set<String> {
        require(array.length() <= max)
        return (0 until array.length()).map { i -> array.get(i) as? String ?: error("Invalid set value") }.toSet()
    }

    private fun rollbackMedia(prefs: SharedPreferences, keys: Set<String>, old: Map<String, *>): Boolean {
        val rollback = prefs.edit()
        keys.forEach { key -> old[key]?.let { rollback.write(key, it) } ?: rollback.remove(key) }
        return rollback.commit()
    }

    private fun SharedPreferences.Editor.write(key: String, value: Any) {
        when (value) {
            is Boolean -> putBoolean(key, value)
            is Int -> putInt(key, value)
            is String -> putString(key, value)
            is Float -> putFloat(key, value)
            is Long -> putLong(key, value)
            is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
        }
    }

    private fun validSettings(values: Map<String, Any>): Map<String, Any> = values.filter { (name, value) ->
        (name in mediaBools && value is Boolean) ||
            (value is Int && mediaInts[name]?.contains(value) == true) ||
            (name == "answering_signal_hz" && value is Int && value in setOf(650, 850, 1100)) ||
            (value is String && mediaEnums[name]?.contains(value) == true) ||
            (name == "answering_days" && value is Set<*> && value.all { it in (1..7).map(Int::toString) })
    }

    /** Cache stores the selected original ciphertext only. Decrypted archive bytes never touch disk. */
    private fun stageCiphertext(context: Context, uri: Uri, checkActive: () -> Unit): File {
        require(uri.scheme == "content")
        val dir = File(context.cacheDir, "darkline-backup-stage")
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Backup cache unavailable")
        cleanStaleStages(dir)
        val staged = File.createTempFile("encrypted-", ".dlpb", dir)
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                staged.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    val prefix = ByteArray(5)
                    DataInputStream(input).readFully(prefix)
                    if (!prefix.copyOf(4).contentEquals(byteArrayOf(0x44, 0x4c, 0x50, 0x42)))
                        throw BackupCipher.InvalidBackup(BackupCipher.InvalidBackup.Kind.FORMAT)
                    val limit = when (prefix[4].toInt()) {
                        legacySchema -> BackupCipher.maxContainer.toLong()
                        currentSchema -> BackupStreamCipher.maxContainerBytes
                        else -> throw BackupCipher.InvalidBackup(BackupCipher.InvalidBackup.Kind.VERSION)
                    }
                    output.write(prefix)
                    var received = prefix.size.toLong()
                    while (true) {
                        checkActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        received += count
                        if (received > limit) throw BackupCipher.InvalidBackup(BackupCipher.InvalidBackup.Kind.FORMAT)
                        output.write(buffer, 0, count)
                    }
                }
            } ?: throw IOException("Cannot open backup")
            return staged
        } catch (failure: Exception) { staged.delete(); throw failure }
    }

    private fun cleanStaleStages(dir: File) {
        dir.listFiles()?.filter {
            it.isFile && it.name.startsWith("encrypted-") && System.currentTimeMillis() - it.lastModified() > 86_400_000L
        }?.forEach(File::delete)
    }

    private fun readManifest(input: DataInputStream): ByteArray {
        val size = input.readInt()
        if (size !in 1..BackupCipher.maxPayload) throw BackupCipher.InvalidBackup(BackupCipher.InvalidBackup.Kind.FORMAT)
        return ByteArray(size).also(input::readFully)
    }

    private fun readBounded(input: InputStream, max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        while (true) {
            val n = input.read(chunk)
            if (n < 0) break
            if (out.size() + n > max) throw BackupCipher.InvalidBackup(BackupCipher.InvalidBackup.Kind.FORMAT)
            out.write(chunk, 0, n)
        }
        return out.toByteArray()
    }

    private fun skipExactly(input: InputStream, count: Long, checkActive: () -> Unit) {
        val buffer = ByteArray(64 * 1024)
        try {
            var remaining = count
            while (remaining > 0) {
                checkActive()
                val read = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                if (read <= 0) throw BackupCipher.InvalidBackup(BackupCipher.InvalidBackup.Kind.INTEGRITY)
                remaining -= read
            }
        } finally { buffer.fill(0) }
    }

    private fun digest(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    private class ExactInput(private val source: InputStream, count: Long, private val checkActive: () -> Unit) : InputStream() {
        var remaining = count; private set
        override fun read(): Int {
            checkActive()
            if (remaining == 0L) return -1
            val value = source.read()
            if (value < 0) throw IOException("Truncated recording")
            remaining--
            return value
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            checkActive()
            if (len == 0) return 0
            if (remaining == 0L) return -1
            val result = source.read(b, off, minOf(len.toLong(), remaining).toInt())
            if (result < 0) throw IOException("Truncated recording")
            remaining -= result
            return result
        }
        override fun close() = Unit
    }

    private class ExactOutput(private val target: OutputStream, count: Long, private val checkActive: () -> Unit) : OutputStream() {
        var remaining = count; private set
        override fun write(value: Int) {
            checkActive()
            if (remaining == 0L) throw IOException("Recording changed")
            target.write(value); remaining--
        }
        override fun write(b: ByteArray, off: Int, len: Int) {
            checkActive()
            if (len > remaining) throw IOException("Recording changed")
            target.write(b, off, len); remaining -= len
        }
        override fun close() = Unit
    }
}
