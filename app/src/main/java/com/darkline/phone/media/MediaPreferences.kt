package com.darkline.phone.media

import android.content.Context
import android.net.Uri
import java.io.File
import java.security.MessageDigest
import java.util.Locale

/** Device-local preferences. Media is opened only through independently granted document URIs. */
class MediaPreferences(context: Context) {
    private val app = context.applicationContext
    internal val prefs = app.getSharedPreferences("darkline_media", Context.MODE_PRIVATE)
    private val secrets = MediaSecretStore(prefs)

    var vibrateOnConnect: Boolean
        get() = prefs.getBoolean("vibrate_on_connect", false)
        set(value) { prefs.edit().putBoolean("vibrate_on_connect", value).apply() }
    var vibrateOnDisconnect: Boolean
        get() = prefs.getBoolean("vibrate_on_disconnect", false)
        set(value) { prefs.edit().putBoolean("vibrate_on_disconnect", value).apply() }
    var flipToSilence: Boolean
        get() = prefs.getBoolean("flip_to_silence", false)
        set(value) { prefs.edit().putBoolean("flip_to_silence", value).apply() }
    var raiseToAnswer: Boolean
        get() = prefs.getBoolean("raise_to_answer", false)
        set(value) { prefs.edit().putBoolean("raise_to_answer", value).apply() }
    var announceOnLock: Boolean
        get() = prefs.getBoolean("announce_on_lock", false)
        set(value) { prefs.edit().putBoolean("announce_on_lock", value).apply() }
    var announceMode: String
        get() = prefs.getString("announce_mode", "off")?.takeIf { it in announcementModes } ?: "off"
        set(value) { if (value in announcementModes) prefs.edit().putString("announce_mode", value).apply() }

    var themeMode: String
        get() = prefs.getString("theme_mode", "system")?.takeIf { it in themes } ?: "system"
        set(value) { if (value in themes) prefs.edit().putString("theme_mode", value).apply() }

    var autoRecordSip: Boolean
        get() = prefs.getBoolean("sip_auto_record", false)
        set(value) { prefs.edit().putBoolean("sip_auto_record", value).apply() }
    var sipNoiseSuppression: Boolean
        get() = prefs.getBoolean("sip_noise_suppression", false)
        set(value) { prefs.edit().putBoolean("sip_noise_suppression", value).apply() }
    var recordAll: Boolean
        get() = prefs.getBoolean("record_all", true)
        set(value) { prefs.edit().putBoolean("record_all", value).apply() }
    var recordUnknown: Boolean
        get() = prefs.getBoolean("record_unknown", false)
        set(value) { prefs.edit().putBoolean("record_unknown", value).apply() }
    var recordHidden: Boolean
        get() = prefs.getBoolean("record_hidden", false)
        set(value) { prefs.edit().putBoolean("record_hidden", value).apply() }
    var recordNumbers: Set<String>
        get() = readSet("record_numbers")
        set(value) { writeSet("record_numbers", value) }

    var retentionDays: Int
        get() = retentionDaysOrNull() ?: 0
        set(value) {
            require(value in 0..3650)
            synchronized(retentionPolicyLock) {
                prefs.edit().putInt("retention_days", value).apply()
            }
        }

    // Do not interpret corrupt, unreadable, or out-of-range policy as permission to erase.
    internal fun retentionDaysOrNull(): Int? = runCatching {
        prefs.getInt("retention_days", 0).takeIf { it in 0..3650 }
    }.getOrNull()

    var archiveLock: Boolean
        get() = prefs.getBoolean("archive_lock", false)
        set(value) { prefs.edit().putBoolean("archive_lock", value).apply() }

    var answeringEnabled: Boolean
        get() = prefs.getBoolean("answering_enabled", false)
        set(value) { prefs.edit().putBoolean("answering_enabled", value).apply() }
    var answeringDelaySeconds: Int
        get() = prefs.getInt("answering_delay_s", 10).coerceIn(3, 60)
        set(value) { prefs.edit().putInt("answering_delay_s", value.coerceIn(3, 60)).apply() }
    var playAnsweringSignal: Boolean
        get() = prefs.getBoolean("answering_signal", true)
        set(value) { prefs.edit().putBoolean("answering_signal", value).apply() }
    var answeringSignalHz: Int
        get() = prefs.getInt("answering_signal_hz", 850).takeIf { it in signalFrequencies } ?: 850
        set(value) { if (value in signalFrequencies) prefs.edit().putInt("answering_signal_hz", value).apply() }
    var answeringExceptions: Set<String>
        get() = readSet("answering_exceptions")
        set(value) { writeSet("answering_exceptions", value) }
    var answeringImmediate: Set<String>
        get() = readSet("answering_immediate")
        set(value) { writeSet("answering_immediate", value) }
    /** Days are ISO weekday numbers, Monday = 1. Equal start/end means full-day. */
    var answeringDays: Set<String>
        get() = prefs.getStringSet("answering_days", defaultDays)?.toSet().orEmpty()
        set(value) { prefs.edit().putStringSet("answering_days", value.intersect(defaultDays)).apply() }
    var answeringStartHour: Int
        get() = prefs.getInt("answering_start_hour", 0).coerceIn(0, 23)
        set(value) { prefs.edit().putInt("answering_start_hour", value.coerceIn(0,23)).apply() }
    var answeringEndHour: Int
        get() = prefs.getInt("answering_end_hour", 0).coerceIn(0, 23)
        set(value) { prefs.edit().putInt("answering_end_hour", value.coerceIn(0,23)).apply() }

    var greetingUri: Uri?
        get() = uri("greeting_uri")
        set(value) { putUri("greeting_uri", value) }
    var recordedGreetingId: String?
        get() = prefs.getString("recorded_greeting_id", null)
        set(value) { prefs.edit().putString("recorded_greeting_id", value).apply() }
    val hasGreeting: Boolean get() = recordedGreetingId != null || greetingUri != null
    var globalVideoUri: Uri?
        get() = uri("video_uri")
        set(value) { putUri("video_uri", value) }
    var cropVideo: Boolean
        get() = prefs.getBoolean("crop_video", true)
        set(value) { prefs.edit().putBoolean("crop_video", value).apply() }

    fun videoUriFor(number: String?): Uri? = videoOverride(number) ?: globalVideoUri
    fun videoOverride(number: String?): Uri? = videoKey(number)?.let(::uri)
    fun setVideoOverride(number: String, value: Uri?) {
        videoKey(number)?.let { putUri(it, value) }
    }
    private fun videoKey(number: String?): String? {
        val match = normalizeMediaMatch(number) ?: return null
        val hash = MessageDigest.getInstance("SHA-256").digest(match.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
        return "video_number_$hash"
    }

    private inline fun stableAutomaticPolicy(predicate: () -> Boolean): Boolean =
        evaluateStableAutomaticPolicy(
            epoch = { com.darkline.phone.data.PortableBackupRecovery.epoch() },
            pending = ::backupRestorePending,
            predicate = predicate
        )

    fun shouldAutoRecordSip(number: String?, isKnownContact: Boolean, isHidden: Boolean): Boolean =
        stableAutomaticPolicy {
            autoRecordSip && RecordingScope(recordAll, readSetStrict("record_numbers"), recordUnknown, recordHidden)
                .matches(number, isKnownContact, isHidden)
        }

    private fun answerPolicy(number: String?): Boolean {
        if (!answeringEnabled || !hasGreeting) return false
        val exceptions = readSetStrict("answering_exceptions")
        if (normalizeMediaMatch(number)?.let(exceptions::contains) == true) return false
        val now = java.time.ZonedDateTime.now()
        return withinAnsweringHours(
            now.dayOfWeek.value, now.hour, answeringDays.mapNotNull { it.toIntOrNull() }.toSet(),
            answeringStartHour, answeringEndHour
        )
    }
    fun shouldAnswerSip(number: String?): Boolean = stableAutomaticPolicy { answerPolicy(number) }
    fun routesToAnsweringImmediately(number: String?): Boolean = stableAutomaticPolicy {
        answerPolicy(number) && normalizeMediaMatch(number)?.let(readSetStrict("answering_immediate")::contains) == true
    }

    /** A caller-owned, size-limited local file for a SIP media engine that takes file paths. */
    fun prepareGreetingFileOrNull(): File? {
        recordedGreetingId?.let { id ->
            val file = File.createTempFile("sip-greeting-", ".wav", app.cacheDir)
            try {
                file.outputStream().use { RecordingArchive(app).export(id, it) }
                return file.takeIf(::validGreetingWav) ?: run { file.delete(); null }
            } catch (_: Exception) {
                file.delete()
                return null
            }
        }
        return prepareImportedGreeting(greetingUri ?: return null)
    }

    internal fun prepareImportedGreeting(source: Uri): File? {
        if (source.scheme != "content") return null
        val resolver = app.contentResolver
        val result = File.createTempFile("sip-greeting-", ".wav", app.cacheDir)
        return try {
            resolver.openInputStream(source)?.use { input ->
                result.outputStream().use { out ->
                    val buffer = ByteArray(16 * 1024); var total = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > 16 * 1024 * 1024) throw java.io.IOException("Greeting too large")
                        out.write(buffer, 0, n)
                    }
                }
            } ?: throw java.io.IOException("Greeting unavailable")
            result.takeIf(::validGreetingWav) ?: run { result.delete(); null }
        } catch (_: Exception) {
            result.delete()
            null
        }
    }

    /** Only explicit caller rules; device-bound URIs, greetings and enable flags are excluded. */
    internal fun exportPortableNumberSets(): Map<String, Set<String>> =
        portableNumberSetKeys.associateWith(::readSetStrict)

    /** Validates normalized values and seals all three sets before one persistent commit. */
    internal fun restorePortableNumberSets(new: Map<String, Set<String>>) {
        require(new.keys == portableNumberSetKeys)
        require(new.values.all { values ->
            values.size <= 500 && values.all { normalizeMediaMatch(it) == it && it.length <= 160 }
        })
        secrets.putMany(new.mapValues { (_, values) -> values.sorted().joinToString("\n").takeIf(String::isNotEmpty) })
    }

    private fun backupRestorePending(): Boolean =
        runCatching { com.darkline.phone.data.PortableBackupRecovery.hasPending(app) }.getOrDefault(true)

    private fun readSetStrict(key: String): Set<String> =
        secrets.get(key)?.lineSequence()?.mapNotNull(::normalizeMediaMatch)?.toSet().orEmpty()
    private fun readSet(key: String): Set<String> = runCatching { readSetStrict(key) }.getOrDefault(emptySet())
    private fun writeSet(key: String, value: Set<String>) {
        val clean = value.mapNotNull(::normalizeMediaMatch).take(500).distinct().joinToString("\n")
        secrets.put(key, clean.takeIf { it.isNotEmpty() })
    }
    private fun uri(key: String): Uri? =
        runCatching { secrets.get(key)?.let(Uri::parse)?.takeIf { it.scheme == "content" } }.getOrNull()
    private fun putUri(key: String, value: Uri?) {
        if (value == null || value.scheme == "content") secrets.put(key, value?.toString())
    }

    companion object {
        private val portableNumberSetKeys = setOf("record_numbers", "answering_exceptions", "answering_immediate")
        private val signalFrequencies = setOf(650, 850, 1100)
        private val announcementModes = setOf("off", "headset", "always")
        private val themes = setOf("system", "light", "dark", "amoled")
        private val defaultDays = (1..7).map(Int::toString).toSet()
    }
}

