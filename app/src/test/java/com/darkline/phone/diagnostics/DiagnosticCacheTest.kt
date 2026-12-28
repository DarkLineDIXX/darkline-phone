// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.diagnostics

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.UUID

class DiagnosticCacheTest {
    @get:Rule val temporary = TemporaryFolder()
    private val now = 1_800_000_000_000L
    private fun cache() = temporary.newFolder()
    private fun share(cache: File) = File(cache, "darkline-diagnostics/share")
    private fun staging(cache: File) = File(cache, "darkline-diagnostics/staging")
    private fun report(cache: File, modified: Long = now, bytes: Long = 20): File {
        val dir = share(cache)
        assertTrue(dir.isDirectory || dir.mkdirs())
        val file = File(dir, "diag-" + UUID.randomUUID().toString() + ".zip")
        RandomAccessFile(file, "rw").use { it.setLength(bytes) }
        assertTrue(file.setLastModified(modified))
        return file
    }
    private fun stage(cache: File, name: String = "pending.zip", oldLocation: Boolean = false): File {
        val dir = if (oldLocation) share(cache) else staging(cache)
        assertTrue(dir.isDirectory || dir.mkdirs())
        return File(dir, name).also { it.writeText("synthetic incomplete") }
    }

    @Test fun orphanStagesAreRemovedBeforeFirstNewArchiveAndNotProviderVisible() {
        val cache = cache()
        val orphan = stage(cache)
        val legacyOrphan = stage(cache, "temp-123456789.zip", oldLocation = true)
        val created = DiagnosticCache.create(cache, now) { output ->
            assertFalse(legacyOrphan.exists())
            // There is only one active stage, outside the share/provider folder.
            assertTrue(orphan.exists())
            assertEquals(0L, orphan.length())
            assertEquals(0, share(cache).listFiles()!!.size)
            assertEquals(1, staging(cache).listFiles()!!.size)
            output.write(byteArrayOf(1, 2, 3))
        }
        assertEquals(3L, created.length())
        assertEquals(share(cache).canonicalFile, created.parentFile)
        assertTrue(staging(cache).listFiles()!!.isEmpty())
        assertEquals(created, DiagnosticCache.validateReport(cache, created))
    }

    @Test fun fifthSlotIsReservedBeforeWritingAndOldestReportRemoved() {
        val cache = cache()
        val existing = (0 until DiagnosticCache.MAX_REPORTS).map { report(cache, now - 9000 + it * 1000L) }
        val created = DiagnosticCache.create(cache, now) { output ->
            assertEquals(DiagnosticCache.MAX_REPORTS - 1, share(cache).listFiles()!!.size)
            assertEquals(1, staging(cache).listFiles()!!.size)
            output.write(7)
        }
        assertFalse(existing.first().exists())
        assertTrue(existing.drop(1).all { it.exists() })
        assertTrue(created.exists())
        assertEquals(DiagnosticCache.MAX_REPORTS, share(cache).listFiles()!!.size)
        assertTrue(staging(cache).listFiles()!!.isEmpty())
    }

    @Test fun failedOrphanDeletionRefusesExportEvenWhenNoFinalReports() {
        val cache = cache()
        val stage = stage(cache)
        var wrote = false
        assertThrows(IOException::class.java) {
            DiagnosticCache.create(cache, now, delete = { false }) { wrote = true }
        }
        assertFalse(wrote)
        assertTrue(stage.isFile)
        assertFalse(share(cache).exists())
    }

    @Test fun failedOldestDeletionRefusesExportAndDoesNotExceedCount() {
        val cache = cache()
        val finals = (0 until DiagnosticCache.MAX_REPORTS).map { report(cache, now - 1000 + it * 100L) }
        var wrote = false
        // Even a deleter that falsely claims success must be checked.
        assertThrows(IOException::class.java) {
            DiagnosticCache.create(cache, now, delete = { true }) { wrote = true }
        }
        assertFalse(wrote)
        assertEquals(DiagnosticCache.MAX_REPORTS, share(cache).listFiles()!!.size)
        assertTrue(finals.all { it.isFile })
        assertFalse(staging(cache).exists())
    }

    @Test fun expiredFutureEmptyOversizeAndExcessArePruned() {
        val cache = cache()
        val expired = report(cache, now - DiagnosticCache.TTL_MS - 1)
        val future = report(cache, now + 1)
        val empty = report(cache, bytes = 0)
        val big = report(cache, bytes = DiagnosticCache.MAX_ARCHIVE_BYTES.toLong() + 1)
        val valid = report(cache)
        DiagnosticCache.clean(cache, now)
        for (file in listOf(expired, future, empty, big)) assertFalse(file.exists())
        assertTrue(valid.exists())
        assertEquals(1, share(cache).listFiles()!!.size)
    }

    @Test fun overflowDuringWritingLeavesNoShareableOrOrphanFile() {
        val cache = cache()
        assertThrows(IOException::class.java) {
            DiagnosticCache.create(cache, now) { output ->
                val block = ByteArray(8192)
                repeat(DiagnosticCache.MAX_ARCHIVE_BYTES / block.size + 2) { output.write(block) }
            }
        }
        assertTrue(share(cache).listFiles()!!.isEmpty())
        assertTrue(staging(cache).listFiles()!!.isEmpty())
    }

    @Test fun unknownNamesAndSymlinksAreNeverTraversedOrDeleted() {
        val cache = cache()
        val outside = File(temporary.newFolder(), "outside.zip").apply { writeText("do not touch") }
        val share = share(cache)
        assertTrue(share.mkdirs())
        val link = File(share, "diag-" + UUID.randomUUID().toString() + ".zip")
        Files.createSymbolicLink(link.toPath(), outside.toPath())
        assertThrows(IOException::class.java) { DiagnosticCache.create(cache, now) { it.write(1) } }
        assertEquals("do not touch", outside.readText())
        assertTrue(Files.isSymbolicLink(link.toPath()))
        assertTrue(link.delete())
        val unexpected = File(share, "unrelated.zip").apply { writeText("not a report") }
        assertThrows(IOException::class.java) { DiagnosticCache.create(cache, now) { it.write(1) } }
        assertEquals("not a report", unexpected.readText())
        assertThrows(IOException::class.java) { DiagnosticCache.validateReport(cache, outside) }
    }

    @Test fun symlinkedShareDirectoryIsRejectedWithoutTouchingOutside() {
        val cache = cache()
        val outside = temporary.newFolder()
        val unrelated = File(outside, "preserve.txt").apply { writeText("safe") }
        val share = share(cache)
        assertTrue(share.parentFile!!.mkdirs())
        Files.createSymbolicLink(share.toPath(), outside.toPath())
        assertThrows(IOException::class.java) { DiagnosticCache.create(cache, now) { it.write(1) } }
        assertEquals("safe", unrelated.readText())
        assertEquals(1, outside.listFiles()!!.size)
        assertTrue(share.delete())
    }
    @Test fun stageDeleteFailureBlocksNextExportUntilCleanupSucceeds() {
        val cache = cache()
        assertThrows(IOException::class.java) {
            DiagnosticCache.create(cache, now, delete = { false }) { output ->
                output.write(42)
                throw IOException("synthetic interruption")
            }
        }
        val abandoned = File(staging(cache), "pending.zip")
        assertTrue(abandoned.exists())
        var wrote = false
        assertThrows(IOException::class.java) {
            DiagnosticCache.create(cache, now, delete = { false }) { wrote = true }
        }
        assertFalse(wrote)
        assertTrue(abandoned.exists())
        assertTrue(share(cache).listFiles()!!.isEmpty())
        DiagnosticCache.clean(cache, now)
        assertFalse(abandoned.exists())
        assertTrue(DiagnosticCache.create(cache, now) { it.write(7) }.exists())
    }

    @Test fun aggregateBytesCannotExceedFinalCountTimesPerArchiveBound() {
        val cache = cache()
        repeat(DiagnosticCache.MAX_REPORTS) { index ->
            report(cache, now - 1000 + index * 10L, DiagnosticCache.MAX_ARCHIVE_BYTES.toLong())
        }
        val created = DiagnosticCache.create(cache, now) { output ->
            assertEquals((DiagnosticCache.MAX_REPORTS - 1).toLong() * DiagnosticCache.MAX_ARCHIVE_BYTES,
                share(cache).listFiles()!!.sumOf { it.length() })
            output.write(1)
        }
        assertTrue(created.exists())
        assertTrue(share(cache).listFiles()!!.sumOf { it.length() } <=
            DiagnosticCache.MAX_REPORTS.toLong() * DiagnosticCache.MAX_ARCHIVE_BYTES)
    }

}
