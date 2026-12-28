package com.darkline.phone.media

internal data class PortableRestoreResult(val entry: RecordingEntry, val created: Boolean)
internal const val PORTABLE_MAX_AUDIO_SIZE = 128L * 1024 * 1024

internal fun isPortableRecording(entry: RecordingEntry): Boolean =
    entry.source in setOf("sip", "sim", "import", "answering") &&
        entry.displayName.isNotBlank() && entry.displayName.length <= 200 && entry.displayName.none(Char::isISOControl) &&
        entry.recordedAt in 1L..253402300799999L &&
        entry.durationMs in 1L..(7L * 24 * 60 * 60 * 1000) &&
        entry.sizeBytes in 1L..PORTABLE_MAX_AUDIO_SIZE &&
        entry.mimeType.length in 1..99 && entry.mimeType.none(Char::isISOControl) &&
        (entry.mimeType.startsWith("audio/") || entry.mimeType == "application/octet-stream")

/** Deduplicate retransmission of the same audio and metadata; preserve variants as distinct entries. */
internal fun samePortableMetadata(a: RecordingEntry, b: RecordingEntry): Boolean =
    portableIdentity(a) == portableIdentity(b)

/** Listening is local status, not a distinct audio or metadata identity. */
internal fun portableIdentity(entry: RecordingEntry): RecordingEntry = entry.copy(id = "", listened = false)
