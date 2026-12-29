// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.os.SystemClock
import android.telecom.Call
import android.telecom.TelecomManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** CI runner creates and cancels a framework modem call via adb emu gsm. This is actual
 * emulator Telecom binding + notification lifecycle, not real carrier/OEM/FSI/sensor proof.
 * It never answers, rejects, or sends an SMS. */
@RunWith(AndroidJUnit4::class)
class CallRuntimeRealEmulatorTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun await(timeout: Long, check: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeout
        while (SystemClock.elapsedRealtime() < deadline) {
            if (runCatching(check).getOrDefault(false)) return true
            SystemClock.sleep(150)
        }
        return false
    }

    @SuppressLint("MissingPermission")
    @Test fun emulatorIncomingBindsAndRemoteCancelClearsNotification() {
        val marker = context.cacheDir.resolve("verify121-gsm-ringing.txt")
        marker.delete()
        val nm = requireNotNull(context.getSystemService(NotificationManager::class.java))
        val tm = requireNotNull(context.getSystemService(TelecomManager::class.java))
        try {
            assertEquals("Runner must install the test dialer as default", context.packageName, tm.defaultDialerPackage)
            assertTrue("Runner must grant notifications", nm.areNotificationsEnabled())
            assertTrue("Framework call must bind actual service and present synthetic caller",
                await(30_000) {
                    Session.service != null && Session.stream.value.availability == CallAvailability.Ready &&
                        Session.stream.value.calls.any {
                            it.state == Call.STATE_RINGING && it.number?.filter(Char::isDigit)?.endsWith("2025550100") == true
                        }
                })
            assertTrue("Ringing must post actual owned call notification",
                await(10_000) {
                    nm.activeNotifications.any { it.id == 1909 && it.notification.category == Notification.CATEGORY_CALL &&
                        it.notification.contentIntent != null && it.notification.actions.orEmpty().size >= 2 }
                })
            assertNotNull(Session.latestIncoming.value)
            marker.writeText("ringing-and-notification-present\n")
            // External runner cancels the modem call only after seeing the marker. No manual
            // activity refresh may hide a stale notification; wait for runtime cleanup first.
            assertTrue("Remote cancel must clear real ringing and owned notification",
                await(35_000) {
                    !tm.isInCall && Session.stream.value.calls.none { it.state == Call.STATE_RINGING } &&
                        nm.activeNotifications.none { it.id == 1909 }
                })
            Session.refreshIfBound(context)
            assertTrue("Idle state should reconcile after confirmed system idle",
                await(5_000) {
                    Session.stream.value.availability == CallAvailability.Ready && Session.stream.value.calls.isEmpty()
                })
        } finally {
            marker.delete()
        }
    }
}
