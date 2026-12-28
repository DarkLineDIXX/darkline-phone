package com.darkline.phone.media

import org.junit.Assert.*
import org.junit.Test

class PortableDedupCacheTest {
    private val sample = RecordingEntry("base", "SIP", 1, 1, "sip", "audio/wav", 1)

    @Test fun hundredsOfSameMetadataItemsHashExactlyOnce() {
        val cache = PortableDedupCache()
        val originals = (0 until 512).map { sample.copy(id = "o$it") }.toMutableList()
        var reads = 0
        var snapshots = 0
        var revision = 1L
        fun snapshot(): List<RecordingEntry> { snapshots++; return originals.toList() }
        fun digest(entry: RecordingEntry): String { reads++; return entry.id }
        repeat(512) { index ->
            assertEquals("o$index", cache.find(revision, sample, "o$index", ::snapshot, ::digest)?.id)
        }
        repeat(512) { index ->
            val inserted = sample.copy(id = "n$index")
            assertNull(cache.find(revision, sample, inserted.id, ::snapshot, ::digest))
            originals += inserted
            cache.recordCreated(revision, revision + 1, inserted, inserted.id)
            revision++
            assertEquals(inserted, cache.find(revision, sample, inserted.id, ::snapshot, ::digest))
        }
        assertEquals(1, snapshots)
        assertEquals(512, reads)
    }

    @Test fun changedArchiveGenerationInvalidatesVerifiedDigestAndRemovedEntries() {
        val cache = PortableDedupCache()
        var stored = listOf(sample)
        var reads = 0
        fun digest(entry: RecordingEntry): String { reads++; return entry.id }
        assertEquals(sample, cache.find(1, sample, "base", { stored }, ::digest))
        stored = emptyList()
        assertNull(cache.find(2, sample, "base", { stored }, ::digest))
        val other = sample.copy(id = "new-content")
        stored = listOf(other)
        assertEquals(other, cache.find(3, sample, "new-content", { stored }, ::digest))
        assertEquals(2, reads)
    }

    @Test fun listenedStateDoesNotCreateASecondCopyOrOverwriteAnExistingOne() {
        val cache = PortableDedupCache()
        val read = sample.copy(source = "answering", listened = true)
        val unread = read.copy(id = "from-backup", listened = false)
        assertEquals(read, cache.find(1, unread, "same-audio", { listOf(read) }, { "same-audio" }))
    }

    @Test fun partialFailedHashGroupNeverBecomesTrusted() {
        val cache = PortableDedupCache()
        var reads = 0
        val values = listOf(sample.copy(id = "first"), sample.copy(id = "second"))
        try {
            cache.find(1, sample, "first", { values }) {
                reads++
                if (it.id == "second") error("Corrupt entry")
                it.id
            }
            fail("Corrupt entry should fail")
        } catch (_: IllegalStateException) { }
        assertEquals("first", cache.find(1, sample, "first", { values }) { reads++; it.id }?.id)
        assertEquals(4, reads)
    }
}
