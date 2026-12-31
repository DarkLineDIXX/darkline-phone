// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.telecom.Call
import android.telecom.VideoProfile
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.R
import com.darkline.phone.media.DarkLinePhoneTheme
import com.darkline.phone.ui.MainActivity
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/** No external call/SMS: real dial-pad entry for lab geometry, synthetic renderer for
 * adversarial capability transitions. Runner sets actual viewport/font/theme. */
@RunWith(AndroidJUnit4::class)
class PrismCallGeometryAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val density get() = context.resources.displayMetrics.density
    private fun disposableOnly() = assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
    private fun dial() = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_DIAL)
        
    private fun node(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)
    private fun bounds(tag: String): Rect = node(tag).fetchSemanticsNode().boundsInRoot
    private fun present(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun equalCenter(before: Rect, tag: String) {
        val after = bounds(tag)
        assertTrue("$tag moved dx="+(after.center.x-before.center.x)/density+" dy="+(after.center.y-before.center.y)/density,
            abs(after.center.x-before.center.x) <= density+0.5f && abs(after.center.y-before.center.y) <= density+0.5f)
    }
    private fun fallback(incoming: Boolean) {
        node("prism_name").assertIsDisplayed()
        val cfg = context.resources.configuration
        if (cfg.screenWidthDp in 390..396 && cfg.screenHeightDp in 822..890 && cfg.fontScale <= 1.05f) {
            node("prism_avatar").assertIsDisplayed()
            val center = bounds("prism_avatar").center.y / density
            val expected = if (incoming) 267f else 200f
            assertTrue("avatar center=$center dp not within 12dp of $expected", abs(center-expected) <= 12f)
        }
        if (present("prism_avatar")) {
            val gap = (bounds("prism_name").top-bounds("prism_avatar").bottom)/density
            assertTrue("fallback gap=$gap dp, required 12", gap >= 12f-0.25f)
            if (cfg.screenWidthDp >= 375 && cfg.screenHeightDp >= 800 && cfg.fontScale <= 1.3f)
                assertTrue("fallback detached from identity: $gap dp", gap <= 32f + .25f)
        }
    }
    private fun primary(tag: String) {
        node(tag).assertIsDisplayed()
        val r = bounds(tag)
        assertTrue("$tag below 48dp", r.width/density >= 48f && r.height/density >= 48f)
    }

    @Test fun actualLabGeometryAndSingleEndedReturn() {
        disposableOnly()
        val before = Session.stream.value.calls
        assertTrue(before.isEmpty())
        val cfg = context.resources.configuration
        val full = cfg.screenWidthDp >= 375 && cfg.screenHeightDp >= 800 && cfg.fontScale <= 1.3f
        ActivityScenario.launch<MainActivity>(dial()).use {
            compose.waitUntil(10_000L) { present("dialpad_digit_2") }
            for (n in '1'..'9') compose.onNodeWithTag("dialpad_digit_$n").performClick()
            compose.waitUntil(10_000L) { present("debug_lab_root") }
            compose.onNodeWithText(context.getString(R.string.lab_seconds_short, 3)).performScrollTo().performClick()
            compose.onNodeWithTag("debug_lab_start").assertIsDisplayed().performClick()
            compose.waitUntil(12_000L) { present("call_answer") }
            fallback(incoming = true)
            primary("call_decline")
            primary("call_answer")
            primary("debug_lab_commands")
            compose.onNodeWithTag("call_answer").performClick()
            compose.waitUntil(5_000L) { present("call_end") && present("call_hold") }
            fallback(incoming = false)
            primary("call_end")
            val end = bounds("call_end")
            val name = bounds("prism_name")
            val common = listOf("call_audio","call_hold","call_add","call_keypad","call_mute")
            val controls = if (full) common.associateWith { bounds(it) } else emptyMap()
            compose.onNodeWithTag("call_audio").performScrollTo().performClick()
            compose.waitUntil(5_000L) { present("call_sheet_close") }
            equalCenter(end,"call_end")
            if (full) equalCenter(name,"prism_name")
            compose.onNodeWithTag("call_sheet_close").assertIsDisplayed().performClick()
            compose.onNodeWithTag("call_keypad").performScrollTo().performClick()
            compose.waitUntil(5_000L) { present("call_sheet_close") }
            equalCenter(end,"call_end")
            compose.onNodeWithTag("call_sheet_close").assertIsDisplayed().performClick()
            compose.onNodeWithTag("call_hold").performScrollTo().performClick()
            compose.waitUntil(5_000L) { present("call_keypad") }
            compose.onNodeWithTag("call_keypad").assertIsNotEnabled()
            equalCenter(end,"call_end")
            if (full) controls.forEach { (tag, rect) -> equalCenter(rect,tag) }
            compose.onNodeWithTag("call_hold").performScrollTo().performClick()
            compose.onNodeWithTag("call_keypad").assertIsEnabled()
            if (full) controls.forEach { (tag, rect) -> equalCenter(rect,tag) }
            compose.onNodeWithTag("call_end").performClick()
            compose.waitUntil(5_000L) { present("debug_lab_outcome") }
            primary("debug_lab_reset")
            primary("debug_lab_repeat")
            assertEquals(1, compose.onAllNodesWithTag("debug_lab_reset").fetchSemanticsNodes().size)
            assertEquals(before, Session.stream.value.calls)
        }
    }

    /** Actual hidden laboratory entry, same outgoing renderer as the real call surface. */
    @Test fun actualLabOutgoingCompactsCapabilitiesAndKeepsIdentityCentered() {
        disposableOnly()
        val before=Session.stream.value.calls
        assertTrue(before.isEmpty())
        ActivityScenario.launch<MainActivity>(dial()).use {
            compose.waitUntil(10_000L){present("dialpad_digit_2")}
            for(n in '1'..'9')compose.onNodeWithTag("dialpad_digit_$n").performClick()
            compose.waitUntil(10_000L){present("debug_lab_root")}
            compose.onNodeWithText(context.getString(R.string.lab_scenario_incoming)).performScrollTo().performClick()
            compose.onNodeWithText(context.getString(R.string.lab_scenario_outgoing)).performScrollTo().performClick()
            compose.onNodeWithText(context.getString(R.string.lab_seconds_short, 0)).performScrollTo().performClick()
            compose.onNodeWithTag("debug_lab_sound").performScrollTo().performClick()
            compose.onNodeWithTag("debug_lab_vibration").performScrollTo().performClick()
            compose.onNodeWithTag("debug_lab_start").assertIsDisplayed().performClick()
            compose.waitUntil(10_000L){present("call_end")}
            fallback(incoming=false)
            primary("call_end")
            if(present("prism_avatar"))assertTrue("Avatar and name must share a center",
                abs(bounds("prism_avatar").center.x-bounds("prism_name").center.x)<=density+0.5f)
            compose.onNodeWithTag("call_keypad").performScrollTo().assertIsNotEnabled()
            compose.onNodeWithTag("call_keypad_subtitle").assertDoesNotExist()
            compose.onNodeWithTag("call_hold").assertDoesNotExist()
            compose.onNodeWithTag("call_add").assertDoesNotExist()
            val end=bounds("call_end")
            val cfg=context.resources.configuration
            if(cfg.screenWidthDp>=375&&cfg.screenHeightDp>=800&&cfg.fontScale<=1.3f) {
                assertEquals("Three actual lab tools must be one packed row",bounds("call_mute").center.y,bounds("call_keypad").center.y,density)
                assertEquals(bounds("call_keypad").center.y,bounds("call_audio").center.y,density)
                assertTrue("Sparse outgoing panel must not occupy nearly half the screen",
                    bounds("prism_console").height < bounds("prism_safe_area").height*.40f)
            }
            compose.onNodeWithTag("call_audio").performScrollTo().performClick()
            compose.waitUntil(5_000L){present("call_sheet_close")}
            equalCenter(end,"call_end")
            compose.onNodeWithTag("call_sheet_close").performClick()
            equalCenter(end,"call_end")
            compose.onNodeWithTag("call_end").performClick()
            compose.waitUntil(5_000L){present("debug_lab_outcome")}
            assertEquals(before,Session.stream.value.calls)
        }
    }

    private fun fixture(id: String, state: Int = Call.STATE_ACTIVE, targets: List<String> = emptyList(),
                        direct: Boolean = false) = LiveCall(id, state, null, "Example", "SIM 1",
        hold = true, merge = direct, swap = false, mute = true, conference = false, since = 0,
        postDialWait = false, videoState = VideoProfile.STATE_AUDIO_ONLY, videoSession = false,
        connectedElapsed = SystemClock.elapsedRealtime()-9_000L, presentation = CallerPresentation.Allowed,
        knownContactName = "Example", mergeTargets = targets)

    @Test fun conferenceTargetsDisappearAndUnknownDurationStaysUnknown() {
        disposableOnly()
        val first = fixture("a",targets=listOf("b","c"))
        val second = fixture("b",Call.STATE_HOLDING)
        val third = fixture("c",Call.STATE_HOLDING)
        var snap by mutableStateOf(LiveSnapshot(calls=listOf(first,second,third),canAdd=true))
        var ended by mutableStateOf<EndedCall?>(null)
        var showEnded by mutableStateOf(false)
        var locked by mutableStateOf(false)
        val operations = mutableListOf<Pair<String,String>>()
        ActivityScenario.launch<MainActivity>(dial()).use { scenario ->
            scenario.onActivity { activity -> activity.setContent {
                DarkLinePhoneTheme {
                    if (showEnded) PrismEndedScreen(ended,false,{})
                    else CallScreen(snap,false,locked,{},CallScreenBindings(
                        action = { id, verb -> operations.add(id to verb) },
                        digit = { _,_ -> }, route = {}, addCall = {}, callerCard = {}, carrierVideo = {},
                        incomingBackdrop = {}, chooseLine = {}, simulated = true,
                        canActNow = { id -> snap.calls.any { it.id == id } }))
                }
            } }
            compose.waitUntil(10_000L) { present("call_merge") }
            compose.onNodeWithTag("call_merge").performScrollTo().performClick()
            compose.waitUntil(5_000L) { present("call_merge_target_0") }
            compose.runOnIdle { snap = snap.copy(calls=listOf(first.copy(mergeTargets=emptyList()), second)) }
            compose.onNodeWithTag("call_merge_target_0").assertDoesNotExist()
            compose.runOnIdle { assertTrue(operations.isEmpty()) }
            compose.onNodeWithTag("call_sheet_close").assertIsDisplayed().performClick()
            compose.onNodeWithTag("call_merge").assertDoesNotExist()
            compose.runOnIdle { snap = snap.copy(calls=listOf(first.copy(mergeTargets=listOf("b")),second)) }
            compose.onNodeWithTag("call_merge").performScrollTo().performClick()
            compose.runOnIdle { assertEquals(listOf("a" to "merge:b"), operations.toList()) }
            compose.runOnIdle { snap = snap.copy(calls=listOf(first.copy(mergeTargets=emptyList(),merge=true)),pendingActions=setOf("a:merge")) }
            compose.onNodeWithTag("call_merge").assertIsNotEnabled()
            compose.runOnIdle { snap = snap.copy(pendingActions=emptySet(), operationError=CallOperationError.Rejected) }
            compose.onNodeWithTag("call_merge").performScrollTo().performClick()
            compose.runOnIdle { assertEquals("a" to "merge",operations.last()) }
            compose.runOnIdle { snap = snap.copy(calls=listOf(first.copy(mergeTargets=emptyList(),merge=false,
                conference=true, participants=listOf(ConferenceParticipant("Fixture One",Call.STATE_ACTIVE),
                    ConferenceParticipant("Fixture Two",Call.STATE_HOLDING))))) }
            compose.onNodeWithTag("call_more").performScrollTo().performClick()
            compose.onNodeWithTag("call_participant_count").performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("call_participant_0").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Fixture Two").performScrollTo().assertIsDisplayed()
            compose.runOnIdle { snap = snap.copy(calls=listOf(snap.calls.single().copy(
                participants=listOf(ConferenceParticipant("Fixture One",Call.STATE_ACTIVE))))) }
            compose.onNodeWithText("Fixture Two").assertDoesNotExist()
            compose.runOnIdle { locked = true }
            compose.onNodeWithTag("call_more").performScrollTo().performClick()
            compose.onNodeWithTag("call_participant_count").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Fixture One").assertDoesNotExist()
            compose.onNodeWithTag("call_participant_0").assertDoesNotExist()
            compose.runOnIdle { locked = false; showEnded = true; ended = EndedCall(EndReason.Ended, SystemClock.elapsedRealtime()) }
            compose.onNodeWithTag("prism_ended_duration").assertDoesNotExist()
            compose.runOnIdle { ended = EndedCall(EndReason.Ended,SystemClock.elapsedRealtime(),12) }
            compose.onNodeWithTag("prism_ended_duration").assertIsDisplayed()
            compose.runOnIdle { showEnded = false; snap = LiveSnapshot(calls=listOf(fixture("new"))) }
            compose.onNodeWithTag("prism_ended_duration").assertDoesNotExist()
            compose.onNodeWithTag("call_end").assertIsDisplayed()
        }
    }
}
