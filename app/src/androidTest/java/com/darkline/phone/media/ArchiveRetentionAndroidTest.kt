// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.media

import android.app.job.JobScheduler
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.darkline.phone.data.PhoneBackup
import com.darkline.phone.data.PortableBackupRecovery
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ArchiveRetentionAndroidTest {
    private fun verifyRealScheduler(target: Context) {
        val jobs = requireNotNull(target.getSystemService(JobScheduler::class.java))
        val fixtureName = "dl.retention.scheduler.fixture.${UUID.randomUUID()}"
        val context = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                target.getSharedPreferences("$fixtureName.$name", mode)
        }
        // The service is the real app component. Never run a deletion under a pre-existing
        // enabled real policy, nor replace pre-existing job state. The emulator fixture starts
        // with no expiry; the actual service reads that unchanged policy, not our isolated one.
        synchronized(retentionPolicyLock) {
            assertEquals("Real application retention must be disabled in this disposable fixture",
                0, MediaPreferences(target).retentionDaysOrNull())
            assertNull("Do not replace an existing periodic retention job",
                jobs.getPendingJob(ArchiveRetentionScheduler.periodicJobId))
            assertNull("Do not replace an existing immediate retention job",
                jobs.getPendingJob(ArchiveRetentionScheduler.immediateJobId))
            val prefs = MediaPreferences(context)
            try {
                prefs.retentionDays = 7
                assertTrue(ArchiveRetentionScheduler.refresh(context, immediate = false))
                val periodic = requireNotNull(jobs.getPendingJob(ArchiveRetentionScheduler.periodicJobId))
                assertTrue(periodic.isPeriodic)
                assertTrue(periodic.isPersisted)
                assertEquals(TimeUnit.HOURS.toMillis(6), periodic.intervalMillis)
                assertEquals(ArchiveRetentionJob::class.java.name, periodic.service.className)
                assertEquals(target.packageName, periodic.service.packageName)
                // No one-shot job requested; no timing-sensitive execution assertion.
                assertNull(jobs.getPendingJob(ArchiveRetentionScheduler.immediateJobId))
                prefs.retentionDays = 0
                assertTrue(ArchiveRetentionScheduler.refresh(context, immediate = false))
                assertNull(jobs.getPendingJob(ArchiveRetentionScheduler.periodicJobId))
                assertNull(jobs.getPendingJob(ArchiveRetentionScheduler.immediateJobId))
            } finally {
                // The two IDs were confirmed absent before any mutation. Cancel only our fixture
                // jobs even on assertion failure, and remove only the isolated preference file.
                jobs.cancel(ArchiveRetentionScheduler.periodicJobId)
                jobs.cancel(ArchiveRetentionScheduler.immediateJobId)
                target.deleteSharedPreferences("$fixtureName.darkline_media")
            }
        }
    }

    @Test fun workerExpiresOnlyAuthorizedEntriesWithoutArchiveScreenOrNewCommit() = synchronized(PhoneBackup) {
        assumeTrue("Disposable emulator only", Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish")
        val target = ApplicationProvider.getApplicationContext<Context>()
        verifyRealScheduler(target)
        val id = UUID.randomUUID().toString()
        val shared = "dl.retention.fixture.$id"
        val root = File(target.cacheDir, shared).apply { check(mkdirs()) }
        val privateFiles = File(root, "private").apply { check(mkdirs()) }
        val cache = File(root, "cache").apply { check(mkdirs()) }
        val context = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = privateFiles
            override fun getCacheDir(): File = cache
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                target.getSharedPreferences("$shared.$name", mode)
        }
        val archive = RecordingArchive(context)
        val prefs = MediaPreferences(context)
        val now = System.currentTimeMillis()
        val day = 86_400_000L
        fun create(source: String, age: Long): RecordingEntry {
            val f = archive.newTemporaryFile("wav")
            // A short synthetic PCM test tone, no call, person, imported recording, or music.
            val pcm = ByteBuffer.allocate(44 + 3200).order(ByteOrder.LITTLE_ENDIAN)
            fun tag(value: String) { pcm.put(value.toByteArray(Charsets.US_ASCII)) }
            tag("RIFF"); pcm.putInt(36 + 3200); tag("WAVE"); tag("fmt ")
            pcm.putInt(16); pcm.putShort(1); pcm.putShort(1); pcm.putInt(8000)
            pcm.putInt(16000); pcm.putShort(2); pcm.putShort(16); tag("data"); pcm.putInt(3200)
            repeat(1600) { pcm.putShort((if (it % 20 < 10) 2000 else -2000).toShort()) }
            f.writeBytes(pcm.array())
            return archive.commitTemporary(f, "Fixture", now - age, source = source)
        }
        fun ids() = archive.listEntries().map { it.id }.toSet()
        try {
            // No automatic removal while constructing the isolated recording fixtures.
            prefs.retentionDays = 0
            val expired = create("sip", 8 * day)
            val favorite = create("sip", 9 * day)
            archive.setFavorite(favorite.id, true)
            val greeting = create("greeting", 20 * day)
            val boundary = create("answering", 7 * day)
            val fresh = create("import", day)
            val all = setOf(expired.id, favorite.id, greeting.id, boundary.id, fresh.id)
            assertEquals(all, ids())
            assertTrue(ArchiveRetentionScheduler.runPass(context, now))
            assertEquals(all, ids())
            // Unreadable storage must never be interpreted as consent to erase.
            prefs.prefs.edit().putString("retention_days", "invalid").commit()
            assertFalse(ArchiveRetentionScheduler.runPass(context, now))
            assertEquals(all, ids())
            prefs.retentionDays = 7
            assertFalse(ArchiveRetentionScheduler.runPass(context, now, active = { false }))
            assertEquals(all, ids())
            // Exact isolated durable journal also blocks cleanup after a process restart.
            val journal = File(privateFiles, "darkline-portable-restore.journal")
            assertTrue(journal.createNewFile())
            assertTrue(PortableBackupRecovery.hasPending(context))
            assertFalse(ArchiveRetentionScheduler.runPass(context, now))
            assertEquals(all, ids())
            assertTrue(journal.delete())
            assertTrue(ArchiveRetentionScheduler.runPass(context, now))
            assertEquals(all - expired.id, ids())
            // A policy subsequently relaxed to indefinite storage must preserve all remaining items.
            prefs.retentionDays = 0
            assertTrue(ArchiveRetentionScheduler.runPass(context, now + 40 * day))
            assertEquals(all - expired.id, ids())
        } finally {
            target.deleteSharedPreferences("$shared.darkline_media")
            root.deleteRecursively()
        }
    }
}
