// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.telecom.Call
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.media.DarkLinePhoneTheme
import com.darkline.phone.quickreply.ReplyChoice
import com.darkline.phone.ui.MainActivity
import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Optional screenshot-only comparison for the unmodified e9b396 renderer.
 * This adds no production code, provider data, real SMS or Telecom commands.
 */
@RunWith(AndroidJUnit4::class)
class PrismQuickReplyBaselineCaptureAndroidTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val exactMessage = "ТЕСТ: сейчас не могу ответить.\nTelegram (https://t.me/example_fixture)\nEmail (maya@example.com)"
    private val choices = List(7) { i -> ReplyChoice("fixture-$i", "TEST message " + (i + 1) +
        ". A longer synthetic text for wrapping on the compact phone.") } + ReplyChoice("last", exactMessage)

    @Test fun captureReference393x886() = captureBaseline(393, 886, 1f)
    @Test fun captureCompact320x640Font2() = captureBaseline(320, 640, 2f)

    private fun captureBaseline(w: Int, h: Int, scale: Float) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("darkline_prism_visual") == "1")
        assertTrue("Disposable emulator only", Build.HARDWARE in setOf("ranchu", "goldfish"))
        assertTrue("No real call", Session.stream.value.calls.isEmpty())
        val actions = mutableListOf<String>()
        val replies = mutableListOf<Pair<String, String>>()
        val call = LiveCall(id = "synthetic", state = Call.STATE_RINGING, number = "+1 202 555 0100",
            name = "Example Person", account = "SIM 1", hold = false, merge = false, swap = false,
            mute = true, conference = false, since = 0, postDialWait = false, videoState = 0,
            videoSession = false, presentation = CallerPresentation.Allowed, canRespondViaText = true)
        ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_DIAL)).use { frame ->
            frame.onActivity { activity ->
                WindowCompat.getInsetsController(activity.window, activity.window.decorView).hide(WindowInsetsCompat.Type.systemBars())
                activity.setContent { DarkLinePhoneTheme {
                    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        val real = LocalDensity.current.density
                        val fit = minOf(maxWidth.value * real / w, maxHeight.value * real / h)
                        CompositionLocalProvider(LocalDensity provides Density(fit, scale)) {
                            Box(Modifier.size(w.dp, h.dp).testTag("reply_fixture")) {
                                CallScreen(LiveSnapshot(calls = listOf(call)), false, false, {},
                                    CallScreenBindings(action = { _, op -> actions += op }, digit = { _, _ -> },
                                        route = {}, addCall = {}, callerCard = {}, carrierVideo = {},
                                        incomingBackdrop = {}, chooseLine = {}, quickReplies = { choices },
                                        reply = { _, id, text -> replies += id to text }, simulated = true))
                            }
                        }
                    }
                } }
            }
            val geometry = "${w}x${h}-font${scale.toInt()}"
            ui.onNodeWithTag("call_quick_reply").performScrollTo().performClick()
            ui.waitUntil(5_000L) { ui.onAllNodesWithTag("call_reply_template_0").fetchSemanticsNodes().isNotEmpty() }
            // Save observed baseline even if the cramped list cannot scroll to its option.
            capture("selector-$geometry")
            ui.onNodeWithTag("call_reply_template_0").performScrollTo()
            capture("selector-$geometry")
            ui.onNodeWithTag("call_reply_template_7").performScrollTo().performClick()
            ui.onNodeWithTag("call_reply_exact_preview").assertTextEquals(exactMessage)
            capture("preview-$geometry")
            ui.onNodeWithTag("call_reply_exact_preview").performScrollTo()
            capture("preview-$geometry")
            ui.runOnIdle { assertTrue(replies.isEmpty()); assertTrue(actions.isEmpty()) }
        }
    }

    private fun capture(label: String) {
        val folder = File(context.cacheDir, "prism-ux-evidence").apply { if (!exists()) assertTrue(mkdir()) }
        val screenshot = ui.onNodeWithTag("reply_fixture").captureToImage().asAndroidBitmap()
        File(folder, "reply-before-$label.png").outputStream().use {
            assertTrue(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
}
