// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.debug

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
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
import com.darkline.phone.telecom.Session
import com.darkline.phone.ui.MainActivity
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DebugLabAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun disposableOnly() = assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
    private fun text(id: Int) = context.getString(id)
    // Explicit ACTION_DIAL only pre-fills the keypad and does not place a call. It also correctly
    // bypasses the non-gating startup information prompt without altering legal preferences.
    private fun dialIntent(digits: String) = Intent(context, MainActivity::class.java)
        .setAction(Intent.ACTION_DIAL).setData(Uri.fromParts("tel", digits, null))

    @Test fun exactCodeOpensLabAndNeverCalls() {
        disposableOnly()
        val before = Session.stream.value.calls
        assertTrue("Disposable test must start without a call", before.isEmpty())
        // A cold external ACTION_DIAL with the reserved value must only prefill the keypad.
        ActivityScenario.launch<MainActivity>(dialIntent(DebugLabCode.VALUE)).use {
            compose.waitUntil(10_000L) { compose.onAllNodesWithTag("dialpad_digit_2").fetchSemanticsNodes().isNotEmpty() }
            assertTrue(compose.onAllNodesWithTag("debug_lab_root").fetchSemanticsNodes().isEmpty())
            assertEquals(before, Session.stream.value.calls)
        }
        ActivityScenario.launch<MainActivity>(dialIntent("1")).use {
            compose.waitUntil(10_000L) { compose.onAllNodesWithTag("dialpad_digit_2").fetchSemanticsNodes().isNotEmpty() }
            for (digit in '2'..'9') {
                compose.onNodeWithTag("dialpad_digit_$digit").performClick()
            }
            compose.onNodeWithTag("debug_lab_root").assertIsDisplayed()
            compose.onNodeWithText(text(R.string.lab_title)).assertIsDisplayed()
            compose.onNodeWithText(text(R.string.lab_simulation_badge)).assertIsDisplayed()
            assertEquals(before, Session.stream.value.calls)
        }
        assertEquals(before, Session.stream.value.calls)
    }

    @Test fun countdownCanCancelAndSyntheticCallActionsStayLocal() {
        disposableOnly()
        val before = Session.stream.value.calls
        assertTrue("Disposable test must start without a call", before.isEmpty())
        ActivityScenario.launch<MainActivity>(dialIntent("1")).use {
            compose.waitUntil(10_000L) { compose.onAllNodesWithTag("dialpad_digit_2").fetchSemanticsNodes().isNotEmpty() }
            for (digit in '2'..'9') {
                compose.onNodeWithTag("dialpad_digit_$digit").performClick()
            }
            compose.waitUntil(10_000L) { compose.onAllNodesWithTag("debug_lab_root").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(context.getString(R.string.lab_seconds_short, 30)).performScrollTo().performClick()
            compose.onNodeWithTag("debug_lab_start").performScrollTo().performClick()
            compose.onNodeWithTag("debug_lab_countdown").assertIsDisplayed()
            compose.onNodeWithTag("debug_lab_cancel").performClick()
            compose.onNodeWithTag("debug_lab_countdown").assertDoesNotExist()
            compose.onNodeWithTag("debug_lab_preview").assertDoesNotExist()
            // The restored configuration is scrollable; the action must be available,
            // including on shorter displays or with larger runtime font scales.
            compose.onNodeWithTag("debug_lab_start").performScrollTo().assertIsDisplayed().assertIsEnabled()
            compose.onNodeWithText(context.getString(R.string.lab_seconds_short, 3)).performScrollTo().performClick()
            compose.onNodeWithTag("debug_lab_start").performScrollTo().performClick()
            compose.waitUntil(12_000L) { compose.onAllNodesWithTag("debug_lab_preview").fetchSemanticsNodes().isNotEmpty() }
            val russian = context.resources.configuration.locales[0].language == "ru"
            compose.onNodeWithText(if (russian) "Входящий вызов" else "Incoming call").assertIsDisplayed()
            compose.onNodeWithTag("call_answer").performClick()
            compose.onNodeWithText(if (russian) "Разговор" else "Connected").assertIsDisplayed()
            assertEquals(before, Session.stream.value.calls)
            compose.onNodeWithTag("call_end").performClick()
            compose.onNodeWithTag("debug_lab_outcome").assertIsDisplayed()
            assertEquals(before, Session.stream.value.calls)
        }
        assertEquals(before, Session.stream.value.calls)
    }
    @Test fun syntheticQuickReplyAndProtectionAreLocal() {
        disposableOnly()
        val before = Session.stream.value.calls
        assertTrue("Disposable test must start without a call", before.isEmpty())
        ActivityScenario.launch<MainActivity>(dialIntent("1")).use {
            compose.waitUntil(10_000L) { compose.onAllNodesWithTag("dialpad_digit_2").fetchSemanticsNodes().isNotEmpty() }
            for (digit in '2'..'9') compose.onNodeWithTag("dialpad_digit_$digit").performClick()
            compose.waitUntil(10_000L) { compose.onAllNodesWithTag("debug_lab_root").fetchSemanticsNodes().isNotEmpty() }
            fun start() {
                compose.onNodeWithTag("debug_lab_start").performScrollTo().performClick()
                compose.waitUntil(12_000L) { compose.onAllNodesWithTag("debug_lab_preview").fetchSemanticsNodes().isNotEmpty() }
            }
            start()
            compose.onNodeWithTag("call_quick_reply").performScrollTo().performClick()
            compose.waitUntil(8_000L) { compose.onAllNodesWithTag("call_reply_template_0").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("call_reply_template_0").performScrollTo().performClick()
            compose.onNodeWithTag("call_reply_confirm").performScrollTo().performClick()
            compose.onNodeWithTag("debug_lab_outcome").assertIsDisplayed()
            compose.onNodeWithText(text(R.string.lab_event_sms_reply)).assertIsDisplayed()
            assertEquals(before, Session.stream.value.calls)
            compose.onNodeWithTag("debug_lab_reset").performClick()
            start()
            compose.onNodeWithTag("call_answer").performClick()
            compose.onNodeWithTag("debug_lab_commands").performClick()
            compose.onNodeWithTag("debug_lab_proximity").performScrollTo().performClick()
            compose.onNodeWithTag("call_end").assertIsNotEnabled()
            compose.onNodeWithTag("debug_lab_commands").performClick()
            compose.onNodeWithTag("debug_lab_proximity").performScrollTo().performClick()
            compose.onNodeWithTag("call_end").assertIsEnabled().performClick()
            compose.onNodeWithTag("debug_lab_outcome").assertIsDisplayed()
            assertEquals(before, Session.stream.value.calls)
        }
    }


    @Test fun quietRemoteOutcomeAndRepeatUseTheSharedCallSurface() {
        disposableOnly()
        val before = Session.stream.value.calls
        assertTrue("Disposable test must start without a call", before.isEmpty())
        ActivityScenario.launch<MainActivity>(dialIntent("1")).use {
            compose.waitUntil(10_000L) { compose.onAllNodesWithTag("dialpad_digit_2").fetchSemanticsNodes().isNotEmpty() }
            for (digit in '2'..'9') compose.onNodeWithTag("dialpad_digit_$digit").performClick()
            compose.waitUntil(10_000L) { compose.onAllNodesWithTag("debug_lab_root").fetchSemanticsNodes().isNotEmpty() }
            // Disable local outputs on the emulator; pure controller tests independently exercise
            // every gate and output failure, physical audibility remains device acceptance.
            compose.onNodeWithTag("debug_lab_sound").performScrollTo().performClick()
            compose.onNodeWithTag("debug_lab_vibration").performScrollTo().performClick()
            compose.onNodeWithText(context.getString(R.string.lab_seconds_short, 0)).performScrollTo().performClick()
            compose.onNodeWithTag("debug_lab_start").performScrollTo().performClick()
            compose.waitUntil(8_000L) { compose.onAllNodesWithTag("call_answer").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(text(R.string.lab_title), useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithTag("debug_lab_commands").assertIsDisplayed().performClick()
            compose.onNodeWithTag("debug_lab_signal_status").assertIsDisplayed()
            compose.onNodeWithText(text(R.string.lab_alert_disabled)).assertIsDisplayed()
            compose.onNodeWithText(text(R.string.lab_close)).performClick()
            compose.onNodeWithTag("call_quiet").performClick()
            compose.onNodeWithTag("call_answer").assertIsDisplayed()
            compose.onNodeWithTag("debug_lab_commands").performClick()
            compose.onNodeWithText(text(R.string.lab_alert_quiet)).assertIsDisplayed()
            compose.onNodeWithText(text(R.string.lab_close)).performClick()
            compose.onNodeWithTag("call_answer").performClick()
            compose.onNodeWithTag("debug_lab_commands").performClick()
            compose.onNodeWithTag("debug_lab_remote_end_0").performScrollTo().performClick()
            compose.onNodeWithTag("debug_lab_outcome").assertIsDisplayed()
            compose.onNodeWithText(text(R.string.lab_event_remote_ended)).assertIsDisplayed()
            compose.onNodeWithTag("debug_lab_reset").assertIsDisplayed()
            compose.onNodeWithText(text(R.string.lab_title), useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithTag("debug_lab_repeat").assertIsDisplayed().performClick()
            compose.onNodeWithTag("call_answer").assertIsDisplayed()
            compose.onNodeWithTag("debug_lab_commands").performClick()
            compose.onNodeWithTag("debug_lab_missed").performScrollTo().performClick()
            compose.onNodeWithTag("debug_lab_outcome").assertIsDisplayed()
            compose.onNodeWithText(text(R.string.lab_event_missed)).assertIsDisplayed()
            compose.onNodeWithTag("debug_lab_reset").performClick()
            compose.onNodeWithTag("debug_lab_start").performScrollTo().assertIsDisplayed()
            assertEquals(before, Session.stream.value.calls)
        }
        assertEquals(before, Session.stream.value.calls)
    }
}
