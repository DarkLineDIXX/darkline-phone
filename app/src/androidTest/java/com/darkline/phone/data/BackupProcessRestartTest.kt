// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.data

import android.content.Context
import android.os.Build
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.screening.ScreeningStore
import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Opt-in, two-invocation process-death acceptance. scripts/backup-test/run.sh verifies
 * a durable pending journal exists, force-stops the disposable emulator app, and
 * verifies startup recovery from another instrumented process.
 *
 * These stages are explicitly skipped during the normal single-process suite.
 * Never select them on a personal or non-disposable device.
 */
@RunWith(AndroidJUnit4::class)
class BackupProcessRestartTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val stage get() = InstrumentationRegistry.getArguments().getString("darkline_backup_process_stage")
    private val marker get() = File(context.noBackupFilesDir, "backup-restart-synthetic-fixture")
    private val prefs get() = context.getSharedPreferences("darkline_media", Context.MODE_PRIVATE)

    private fun requireStage(expected: String) {
        assumeTrue("Explicit opt-in backup process restart stage: $expected", stage == expected)
        assertTrue("Process restart test requires a disposable emulator",
            Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish")
    }

    @Test fun seedInterruptedRestore() {
        requireStage("seed")
        // Wait for the Application's one-shot startup worker to finish, not just for an
        // initial IDLE state. The external harness independently checks the journal is
        // still present immediately before force-stop.
        val limit = System.nanoTime() + 10_000_000_000L
        while (Thread.getAllStackTraces().keys.any { it.isAlive && it.name == "darkline-backup-recovery" } &&
            System.nanoTime() < limit) Thread.sleep(50)
        assertFalse(Thread.getAllStackTraces().keys.any { it.isAlive && it.name == "darkline-backup-recovery" })
        synchronized(PhoneBackup) {
            assertFalse("Refuse to touch an existing restore", PortableBackupRecovery.hasPending(context))
            assertFalse("Use fresh emulator app settings", prefs.contains(TEST_KEY))
            assertFalse("Refuse to overwrite marker", marker.exists())
            val oldRules = ScreeningStore.exportRules(context)
            val rules = JSONObject(oldRules)
            assertEquals("Use a clean synthetic rules store", 0, rules.getJSONArray("rules").length())
            assertEquals("Use a clean synthetic labels store", 0, rules.getJSONObject("labels").length())
            assertTrue(marker.createNewFile())
            var seeded = false
            try {
                marker.writeText("darkline-backup-restart-fixture-v1:${Process.myPid()}")
                val journal = PortableBackupRecovery.begin(context)
                journal.beforeConfig(PortableBackupRecovery.Configuration(setOf(TEST_KEY),
                    emptyMap(), null, oldRules))
                assertTrue(prefs.edit().putInt(TEST_KEY, TEST_VALUE).commit())
                assertEquals(TEST_VALUE, prefs.getInt(TEST_KEY, -1))
                assertTrue(PortableBackupRecovery.hasPending(context))
                assertEquals(1L, PortableBackupRecovery.epoch() % 2L)
                seeded = true
                // Deliberately leave our synthetic transaction uncommitted. External
                // force-stop happens only after this instrumentation invocation passes.
            } finally {
                if (!seeded) {
                    PhoneBackup.reconcileInterruptedRestore(context)
                    marker.delete()
                }
            }
        }
    }

    @Test fun recoverAfterRealRestart() {
        requireStage("recover")
        assertTrue("Seed fixture missing", marker.isFile)
        val text = marker.readText()
        assertTrue(text.startsWith("darkline-backup-restart-fixture-v1:"))
        val oldPid = text.substringAfter(':').toInt()
        assertTrue("Expected a different Android process", Process.myPid() != oldPid)

        // No explicit call to reconcile here: only the production Application worker
        // may recover this transaction. Verify the durable state, not just UI status.
        val deadline = System.nanoTime() + 15_000_000_000L
        while ((PortableBackupRecovery.hasPending(context) ||
                PortableBackupRecovery.status.value == PortableBackupRecovery.RecoveryStatus.RECOVERING ||
                PortableBackupRecovery.epoch() % 2L != 0L) && System.nanoTime() < deadline) Thread.sleep(50)
        assertFalse("Startup recovery did not clear the journal", PortableBackupRecovery.hasPending(context))
        assertEquals(PortableBackupRecovery.RecoveryStatus.IDLE, PortableBackupRecovery.status.value)
        assertEquals(0L, PortableBackupRecovery.epoch() % 2L)
        assertFalse("Original absence of preference must be restored", prefs.contains(TEST_KEY))
        val restored = JSONObject(ScreeningStore.exportRules(context))
        assertEquals(0, restored.getJSONArray("rules").length())
        assertEquals(0, restored.getJSONObject("labels").length())
        assertTrue(marker.delete())
    }

    companion object {
        private const val TEST_KEY = "answering_delay_s"
        private const val TEST_VALUE = 53
    }
}
