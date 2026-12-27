// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.darkline.phone.data.PhoneBackup
import com.darkline.phone.data.PortableBackupRecovery
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RestoreGateSmokeTest {
    @Test fun interruptedRestoreGatesEditorsButNotDialInput() {
        // This synthetic-state test may only mutate a disposable emulator sandbox.
        assumeTrue(Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish")
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val fixture = File(context.noBackupFilesDir, "darkline-portable-restore.journal")
        val limit = System.nanoTime() + 10_000_000_000L
        while (PortableBackupRecovery.status.value == PortableBackupRecovery.RecoveryStatus.RECOVERING &&
            System.nanoTime() < limit
        ) Thread.sleep(100)
        assumeFalse(PortableBackupRecovery.hasPending(context))
        assertEquals(PortableBackupRecovery.RecoveryStatus.IDLE, PortableBackupRecovery.status.value)

        var ownsFixture = false
        try {
            // Invalid journal deliberately contains no personal settings or metadata.
            ownsFixture = fixture.createNewFile()
            assumeTrue(ownsFixture)
            fixture.writeBytes(byteArrayOf(0x42, 0x43))
            val dial = Intent(Intent.ACTION_DIAL, Uri.parse("tel:2025550100"), context, MainActivity::class.java)
            ActivityScenario.launch<MainActivity>(dial).use { scenario ->
                scenario.onActivity { activity ->
                    assertFalse(activity.isFinishing)
                    assertEquals(SettingsRecoveryGate.Blocked, activity.settingsRecoveryGate())
                    // ACTION_DIAL is still accepted while all recovery-dependent edit paths are locked.
                    assertEquals("2025550100", activity.dialIntent?.second)
                    activity.retrySettingsRecovery()
                }
                val retryLimit = System.nanoTime() + 10_000_000_000L
                var failedClosed = false
                while (!failedClosed && System.nanoTime() < retryLimit) {
                    scenario.onActivity { activity ->
                        failedClosed = !activity.recoveryRetry &&
                            activity.settingsRecoveryGate() == SettingsRecoveryGate.Blocked &&
                            PortableBackupRecovery.status.value == PortableBackupRecovery.RecoveryStatus.FAILED
                    }
                    if (!failedClosed) Thread.sleep(100)
                }
                assertTrue(failedClosed)
                assertTrue(fixture.exists()) // Preserve unresolved journal; never silently delete it.
                assertTrue(fixture.delete())
                scenario.onActivity { activity -> activity.retrySettingsRecovery() }
                val openLimit = System.nanoTime() + 10_000_000_000L
                var recovered = false
                while (!recovered && System.nanoTime() < openLimit) {
                    scenario.onActivity { activity ->
                        recovered = activity.settingsRecoveryGate() == SettingsRecoveryGate.Open
                        assertEquals("2025550100", activity.dialIntent?.second)
                    }
                    if (!recovered) Thread.sleep(100)
                }
                assertTrue(recovered)
            }
        } finally {
            // Remove only the fixture created by this test, and clear its process status.
            if (ownsFixture) {
                fixture.delete()
                PhoneBackup.reconcileInterruptedRestore(context)
            }
        }
    }
}
