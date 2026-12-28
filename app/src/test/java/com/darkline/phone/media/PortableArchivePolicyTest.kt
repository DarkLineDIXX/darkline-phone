package com.darkline.phone.media

import org.junit.Assert.*
import org.junit.Test

class PortableArchivePolicyTest {
    private val valid = RecordingEntry("source-id", "SIP call", 1000, 2000, "sip", "audio/wav", 32000, true)

    @Test fun rejectsMetadataThatWouldExceedBoundsOrIncludeGreeting() {
        assertTrue(isPortableRecording(valid))
        assertFalse(isPortableRecording(valid.copy(source = "greeting")))
        assertFalse(isPortableRecording(valid.copy(sizeBytes = 0)))
        assertFalse(isPortableRecording(valid.copy(sizeBytes = PORTABLE_MAX_AUDIO_SIZE + 1)))
        assertFalse(isPortableRecording(valid.copy(durationMs = 0)))
        assertFalse(isPortableRecording(valid.copy(displayName = "bad\nname")))
        assertFalse(isPortableRecording(valid.copy(mimeType = "video/mp4")))
    }

    @Test fun duplicateIdentityIgnoresDeviceIdButPreservesTimestampAndFavorite() {
        assertTrue(samePortableMetadata(valid, valid.copy(id = "restored-id")))
        assertFalse(samePortableMetadata(valid, valid.copy(recordedAt = 1001)))
        assertFalse(samePortableMetadata(valid, valid.copy(favorite = false)))
        assertFalse(samePortableMetadata(valid, valid.copy(sizeBytes = 32001)))
        val message = valid.copy(source = "answering")
        assertTrue(samePortableMetadata(message, message.copy(listened = true)))
    }
}
