// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.debug

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.telecom.Call
import android.telecom.TelecomManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.R
import com.darkline.phone.telecom.CallAvailability
import com.darkline.phone.telecom.Session
import com.darkline.phone.ui.MainActivity
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Dedicated orchestration: a CI controller must wait for the private lab-running marker,
 * use the disposable emulator's synthetic modem ingress, then cancel after real-arrival.
 * No carrier call is placed or answered by this test. Physical audio/proximity not established. */
@RunWith(AndroidJUnit4::class)
class DebugLabRealPriorityAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @SuppressLint("MissingPermission")
    @Test fun actualEmulatorIngressInvalidatesSyntheticRun() {
        assertTrue("Disposable emulator only", Build.HARDWARE in setOf("ranchu", "goldfish"))
        val tm = requireNotNull(context.getSystemService(TelecomManager::class.java))
        assertEquals(context.packageName, tm.defaultDialerPackage)
        assertTrue(Session.stream.value.calls.isEmpty())
        val marker = context.cacheDir.resolve("prism-lab-real-priority.txt")
        marker.delete()
        try {
            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)
                .setAction(Intent.ACTION_DIAL).setData(Uri.fromParts("tel", "1", null))).use {
                compose.waitUntil(10_000L) { compose.onAllNodesWithTag("dialpad_digit_2").fetchSemanticsNodes().isNotEmpty() }
                for (digit in '2'..'9') compose.onNodeWithTag("dialpad_digit_$digit").performClick()
                compose.waitUntil(10_000L) { compose.onAllNodesWithTag("debug_lab_root").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("debug_lab_sound").performScrollTo().performClick()
                compose.onNodeWithTag("debug_lab_vibration").performScrollTo().performClick()
                compose.onNodeWithText(context.getString(R.string.lab_seconds_short, 0)).performScrollTo().performClick()
                compose.onNodeWithTag("debug_lab_start").assertIsDisplayed().performClick()
                compose.waitUntil(10_000L) { compose.onAllNodesWithTag("call_answer").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("debug_lab_commands").assertIsDisplayed()
                marker.writeText("lab-running\n")
                compose.waitUntil(20_000L) {
                    Session.stream.value.availability == CallAvailability.Ready &&
                        Session.stream.value.calls.any { it.state == Call.STATE_RINGING }
                }
                assertTrue("Actual Telecom ringing", tm.isInCall)
                // The observed actual call eclipses the synthetic UI. Any separate real Activity
                // has no TEST badge, even if the OS permits only a notification initially.
                compose.waitUntil(8_000L) { compose.onAllNodesWithTag("debug_lab_commands").fetchSemanticsNodes().isEmpty() }
                marker.writeText("real-arrival\n")
                compose.waitUntil(30_000L) {
                    !tm.isInCall && Session.stream.value.calls.none { it.state == Call.STATE_RINGING }
                }
                assertNull(DebugLabBackground.status.value)
                compose.onNodeWithTag("debug_lab_preview").assertDoesNotExist()
            }
        } finally { marker.delete() }
    }
}
