package com.darkline.phone.media

import android.content.Context
import android.net.Uri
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

    var paletteMode: String
        get() = prefs.getString("palette_mode", "system")?.takeIf { it in setOf("system", "prism") } ?: "system"
        set(value) { if (value in setOf("system", "prism")) prefs.edit().putString("palette_mode", value).apply() }
    var glassMode: String
        get() = prefs.getString("glass_mode", "auto")?.takeIf { it in setOf("auto", "reduced", "off") } ?: "auto"
        set(value) { if (value in setOf("auto", "reduced", "off")) prefs.edit().putString("glass_mode", value).apply() }

    // Legacy stored fields only, retained for encrypted backup/rollback compatibility.
    // No recording, answering or SIP transport is implemented in this release.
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
        set(value) {
            if (value == null || value.scheme == "content") synchronized(videoAssignmentLock) {
                if (value == null) putUri("video_uri", null)
                else secrets.putMany(mapOf("video_uri" to value.toString(), "photo_uri" to null))
            }
        }
    var globalPhotoUri: Uri?
        get() = uri("photo_uri")
        set(value) {
            if (value == null || value.scheme == "content") synchronized(videoAssignmentLock) {
                if (value == null) putUri("photo_uri", null)
                else secrets.putMany(mapOf("photo_uri" to value.toString(), "video_uri" to null))
            }
        }
    var cropVideo: Boolean
        get() = prefs.getBoolean("crop_video", true)
        set(value) { prefs.edit().putBoolean("crop_video", value).apply() }

    fun videoUriFor(number: String?): Uri? = if (photoOverride(number) != null) null else videoOverride(number) ?: globalVideoUri
    fun photoUriFor(number: String?): Uri? = if (videoOverride(number) != null) null else photoOverride(number) ?: globalPhotoUri
    fun photoOverride(number: String?): Uri? = photoKey(number)?.let(::uri)
    fun photoOverrideNumbers(): List<String> = synchronized(videoAssignmentLock) { readPhotoIndex().sorted() }
    private fun photoKey(number: String?): String? = videoKey(number)?.replaceFirst("video_number_", "photo_number_")
    fun videoOverride(number: String?): Uri? = videoKey(number)?.let(::uri)
    /**
     * Encrypted index for assignments created/edited in 1.2. Old hashed keys remain valid
     * and can still be reached by entering the number; their identity is not reconstructible.
     */
    fun videoOverrideNumbers(): List<String> = synchronized(videoAssignmentLock) {
        readVideoIndex().sorted()
    }

    fun legacyVideoAssignmentCount(): Int = synchronized(videoAssignmentLock) {
        val indexed = readVideoIndex().mapNotNull(::videoKey).toSet()
        prefs.all.keys.count { it.startsWith("video_number_") && it !in indexed }
    }

    fun setVideoOverride(number: String, value: Uri?) = synchronized(videoAssignmentLock) {
        val normalized = normalizeMediaMatch(number) ?: return@synchronized
        val key = videoKey(normalized) ?: return@synchronized
        require(value == null || value.scheme == "content")
        val existing = readVideoIndex()
        val phone = videoBackgroundNumber(normalized)
        val updated = if (phone != null && value != null) existing + phone
            else if (phone != null) existing - phone else existing
        require(updated.size <= 500) { "Too many video assignments" }
        // Both the protected URI and its optional discoverable number index are committed
        // together. Never replace an unreadable encrypted index with an empty value.
        val changes = mutableMapOf<String,String?>(key to value?.toString(),
            "video_override_index_v1" to updated.sorted().joinToString("\n").takeIf(String::isNotEmpty))
        if (value != null) {
            photoKey(normalized)?.let { changes[it] = null }
            if (phone != null) changes["photo_override_index_v1"] = (readPhotoIndex() - phone).sorted().joinToString("\n").takeIf(String::isNotEmpty)
        }
        secrets.putMany(changes)
    }

    fun setPhotoOverride(number: String, value: Uri?) = synchronized(videoAssignmentLock) {
        val normalized = normalizeMediaMatch(number) ?: return@synchronized
        val key = photoKey(normalized) ?: return@synchronized
        require(value == null || value.scheme == "content")
        val phone = videoBackgroundNumber(normalized)
        val existing = readPhotoIndex()
        val updated = if (phone != null && value != null) existing + phone
            else if (phone != null) existing - phone else existing
        require(updated.size <= 500) { "Too many photo assignments" }
        val changes = mutableMapOf<String,String?>(key to value?.toString(),
            "photo_override_index_v1" to updated.sorted().joinToString("\n").takeIf(String::isNotEmpty))
        // The selected local image replaces video for this exact number, atomically.
        if (value != null) {
            videoKey(normalized)?.let { changes[it] = null }
            if (phone != null) changes["video_override_index_v1"] = (readVideoIndex() - phone).sorted().joinToString("\n").takeIf(String::isNotEmpty)
        }
        secrets.putMany(changes)
    }

    private fun readPhotoIndex(): Set<String> {
        val raw = secrets.get("photo_override_index_v1") ?: return emptySet()
        val lines = raw.split('\n')
        require(lines.size <= 500 && lines.all { it.isNotBlank() && videoBackgroundNumber(it) == it })
        return lines.toSet()
    }

    private fun readVideoIndex(): Set<String> {
        val raw = secrets.get("video_override_index_v1") ?: return emptySet()
        val lines = raw.split('\n')
        require(lines.size <= 500 && lines.all { it.isNotBlank() && videoBackgroundNumber(it) == it })
        return lines.toSet()
    }
    /** A failed picker save may release only a new grant known not to be used by any
     * stored media reference. Corrupt/unreadable protected settings fail closed.
     */
    internal fun referencesMediaUri(value: Uri): Boolean = runCatching {
        prefs.all.keys.any { key ->
            (key == "video_uri" || key == "photo_uri" || key == "greeting_uri" || key.startsWith("video_number_") || key.startsWith("photo_number_")) &&
                secrets.get(key) == value.toString()
        }
    }.getOrDefault(true)

    private fun videoKey(number: String?): String? {
        val match = normalizeMediaMatch(number) ?: return null
        val hash = MessageDigest.getInstance("SHA-256").digest(match.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
        return "video_number_$hash"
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
        private val videoAssignmentLock = Any()
        private val portableNumberSetKeys = setOf("record_numbers", "answering_exceptions", "answering_immediate")
        private val signalFrequencies = setOf(650, 850, 1100)
        private val announcementModes = setOf("off", "headset", "always")
        private val themes = setOf("system", "light", "dark", "amoled")
        private val defaultDays = (1..7).map(Int::toString).toSet()
    }
}

