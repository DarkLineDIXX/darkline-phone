// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.debug

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.graphics.Rect
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.R
import com.darkline.phone.telecom.Session
import com.darkline.phone.ui.MainActivity
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Actual MainActivity -> keypad -> debug lab using Android accessibility, without a
 * ComposeTestRule, virtual MainTestClock, manual frame advancement, or replacement renderer.
 * Every sample uses device elapsedRealtime. No real calls, contacts, SMS, or captured system UI.
 * CI may screenrecord only between the two private markers created by this scenario.
 */
@RunWith(AndroidJUnit4::class)
class PrismNativeTimerAndroidTest {
    private val instrument get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrument.targetContext
    private val automation get() = instrument.uiAutomation
    private val folder get() = File(context.cacheDir, "prism-native-timer-evidence").apply {
        if (!exists()) assertTrue(mkdir())
    }
    private val samples = JSONArray()
    private var connectedLower = 0L
    private var connectedUpper = 0L
    private var russian = false
    private var startLabel = ""
    private var endReasonLabel = ""
    private var ready = false
    private fun tr(en: String, ru: String) = if (russian) ru else en
    private fun now() = SystemClock.elapsedRealtime()
    private fun sleepUntil(target: Long) {
        while (now() < target) SystemClock.sleep((target - now()).coerceIn(1L, 100L))
    }

    private fun nodes(): List<AccessibilityNodeInfo> {
        val root = automation.rootInActiveWindow ?: return emptyList()
        if (root.packageName?.toString() != context.packageName) return emptyList()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        val result = mutableListOf<AccessibilityNodeInfo>()
        queue.addLast(root)
        while (queue.isNotEmpty() && result.size < 600) {
            val node = queue.removeFirst()
            result.add(node)
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::addLast)
        }
        return result
    }

    private fun labels(node: AccessibilityNodeInfo): List<String> =
        listOfNotNull(node.text?.toString(), node.contentDescription?.toString()).flatMap {
            it.lines().map(String::trim)
        }.filter(String::isNotBlank)

    private fun visible(predicate: (AccessibilityNodeInfo) -> Boolean) =
        nodes().firstOrNull { it.isVisibleToUser && predicate(it) }

    private fun clickable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        repeat(8) {
            if (current?.isClickable == true && current?.isEnabled == true) return current
            if (current?.isEnabled == true && current?.actionList?.any { it.id == AccessibilityNodeInfo.ACTION_CLICK } == true)
                return current
            current = current?.parent
        }
        return null
    }

    private fun normalized(value: String) = value.trim().replace(Regex("\\s+"), " ").lowercase()
    private fun matches(node: AccessibilityNodeInfo, label: String): Boolean {
        val expected = normalized(label)
        return labels(node).any { raw ->
            val actual = normalized(raw)
            actual == expected || actual.startsWith(expected + ",") || actual.startsWith(expected + " ·") ||
                actual.startsWith(expected + " ") || actual.endsWith(", " + expected)
        }
    }
    private fun bounds(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen)

    private fun motion(down: Long, time: Long, action: Int, x: Float, y: Float): Boolean {
        val event = MotionEvent.obtain(down, time, action, x, y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        return try { automation.injectInputEvent(event, true) } finally { event.recycle() }
    }

    /** Real touchscreen scroll, not ComposeTestRule, virtual clock or privileged product entry.
     * Some Compose scrolling containers omit the accessibility scroll action entirely. */
    private fun swipe(forward: Boolean): Boolean {
        val root = automation.rootInActiveWindow ?: return false
        if (root.packageName?.toString() != context.packageName) return false
        val window = bounds(root)
        if (window.width() < 80 || window.height() < 220) return false
        val container = nodes().filter { it.isVisibleToUser && it.isScrollable }
            .map(::bounds).filter { it.width() >= window.width() / 2 && it.height() >= window.height() / 3 }
            .maxByOrNull { it.width().toLong() * it.height() } ?: window
        val x = container.left + container.width() * 0.52f
        val top = container.top + container.height() * 0.27f
        val bottom = container.top + container.height() * 0.82f
        val start = if (forward) bottom else top
        val finish = if (forward) top else bottom
        val down = SystemClock.uptimeMillis()
        if (!motion(down, down, MotionEvent.ACTION_DOWN, x, start)) return false
        for (i in 1..12) {
            SystemClock.sleep(25L)
            if (!motion(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, x, start + (finish-start)*i/12f)) {
                motion(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, x, start)
                return false
            }
        }
        return motion(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, finish)
    }

    private fun tap(node: AccessibilityNodeInfo): Boolean {
        if (!node.isVisibleToUser || !node.isEnabled) return false
        val area = bounds(node)
        val root = automation.rootInActiveWindow ?: return false
        if (root.packageName?.toString() != context.packageName || !area.intersect(bounds(root)) || area.isEmpty) return false
        val x = area.exactCenterX()
        val y = area.exactCenterY()
        val down = SystemClock.uptimeMillis()
        if (!motion(down, down, MotionEvent.ACTION_DOWN, x, y)) return false
        SystemClock.sleep(60L)
        return motion(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y)
    }

    private fun scroll(forward: Boolean): Boolean {
        // Prefer touch on the actual scrollable UI; no assumed package resource IDs.
        return swipe(forward)
    }

    private fun click(label: String, mayScroll: Boolean = false) {
        val deadline = now() + if (mayScroll) 22_000L else 10_000L
        var attempt = 0
        while (now() < deadline) {
            val candidates = nodes().filter { it.isVisibleToUser && matches(it, label) }
                .sortedBy { bounds(it).let { a -> a.width().toLong() * a.height() } }
            for (candidate in candidates) {
                val target = clickable(candidate)
                if (target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true || tap(candidate)) return
            }
            if (mayScroll) {
                // Search from current position through the whole form in both directions.
                scroll(forward = attempt % 16 < 8)
                attempt++
            }
            SystemClock.sleep(220L)
        }
        val visibleMatches = nodes().count { it.isVisibleToUser && matches(it, label) }
        val offscreenMatches = nodes().count { !it.isVisibleToUser && matches(it, label) }
        fail("Native action not accessible: " + label.take(40) + "; visible matches=" + visibleMatches +
            "; offscreen matches=" + offscreenMatches + "; real swipes=" + attempt)
    }

    private fun clickDigit(digit: Char) {
        val deadline = now() + 8_000L
        while (now() < deadline) {
            val node = visible { n -> labels(n).any { it == digit.toString() || it.startsWith("$digit ") || it.startsWith("$digit,") } &&
                clickable(n) != null }
            if (node != null && clickable(node)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) {
                SystemClock.sleep(120L); return
            }
            SystemClock.sleep(100L)
        }
        fail("Native keypad key unavailable")
    }

    private fun readTimer(): Long? {
        val pattern = Regex("^[0-9]+:[0-9]{2}(?::[0-9]{2})?$")
        val values = nodes().filter { it.isVisibleToUser }.flatMap(::labels)
            .filter { pattern.matches(it) }.mapNotNull { label ->
                val segments = label.split(':').mapNotNull(String::toLongOrNull)
                if (segments.size !in 2..3) null else segments.fold(0L) { total, next -> total * 60 + next }
            }.distinct()
        return values.singleOrNull()
    }

    private fun timerWithin(timeout: Long = 3_500L): Pair<Long, Long> {
        val deadline = now() + timeout
        while (now() < deadline) {
            val value = readTimer()
            if (value != null) return now() to value
            SystemClock.sleep(80L)
        }
        error("Native accessibility did not provide a unique timer")
    }

    private fun observe(stage: String, count: Int): Long {
        val start = now()
        var previous = Long.MIN_VALUE
        var first = 0L
        repeat(count) { index ->
            // Take actual wall-time endpoints approximately one second apart.
            sleepUntil(start + index * 1_050L)
            val (at, value) = timerWithin()
            val lower = ((at - connectedUpper).coerceAtLeast(0L) / 1_000L - 1L).coerceAtLeast(0L)
            val upper = (at - connectedLower).coerceAtLeast(0L) / 1_000L + 1L
            samples.put(JSONObject().put("stage", stage).put("at_ms_from_answer", at - connectedLower)
                .put("displayed_seconds", value).put("expected_min_seconds", lower).put("expected_max_seconds", upper))
            if (index == 0) first = value
            assertTrue("$stage timer differs from monotonic interval", value in lower..upper)
            if (index > 0) assertTrue("$stage timer regressed", value >= previous)
            previous = value
        }
        // A one-second boundary can land on either side of a sample; require substantial
        // progression across the full observed window, not an occasional catch-up.
        assertTrue("$stage displayed timer stagnated", previous - first >= (count - 2).coerceAtLeast(1))
        return previous
    }

    @Test fun realClockProgressesAcrossAudioHoldResumeAndEnded() {
        assertTrue("Disposable emulator only", Build.HARDWARE in setOf("ranchu", "goldfish"))
        assertTrue("No real call before test", Session.stream.value.calls.isEmpty())
        val report = JSONObject().put("schema", "darkline-prism-native-timer-v1").put("synthetic_only", true)
            .put("virtual_compose_clock", false).put("api", Build.VERSION.SDK_INT)
        var failure: Throwable? = null
        try {
            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)
                .setAction(Intent.ACTION_DIAL).setData(Uri.fromParts("tel", "1", null))).use { frame ->
                frame.onActivity { a ->
                    russian = a.resources.configuration.locales[0].language == "ru"
                    startLabel = a.getString(R.string.lab_start)
                    endReasonLabel = a.getString(R.string.lab_event_ended)
                }
                try {
                    for (digit in '2'..'9') clickDigit(digit)
                    // Isolated synthetic signal path is already gated and the emulator capture is silent.
                    // Do not alter UI scroll position via optional switches before reaching Start.
                    click(startLabel, mayScroll = true)
                    // Wait at the actual ringing surface before authorizing synthetic recording.
                    val ringDeadline = now() + 12_000L
                    while (now() < ringDeadline && visible { matches(it, tr("Answer", "Ответить")) } == null)
                        SystemClock.sleep(100L)
                    assertNotNull("Synthetic incoming call is visible", visible { tr("Answer", "Ответить") in labels(it) })
                    File(folder, "video.ready").writeText("synthetic native lab only")
                    ready = true
                    SystemClock.sleep(1_800L)
                    connectedLower = now()
                    click(tr("Answer", "Ответить"))
                    connectedUpper = timerWithin().first
                    var last = observe("connected", 6)
                    click(tr("Audio", "Звук"))
                    val audio = observe("audio", 4)
                    assertTrue(audio >= last); last = audio
                    click(tr("Close", "Закрыть"))
                    click(tr("Keypad", "Клавиши"))
                    val keypad = observe("keypad", 4)
                    assertTrue(keypad >= last); last = keypad
                    click(tr("Close", "Закрыть"))
                    click(tr("Hold", "Удержать"))
                    val held = observe("held", 4)
                    assertTrue(held >= last); last = held
                    click(tr("Resume", "Возобновить"))
                    val resumed = observe("resumed", 4)
                    assertTrue(resumed >= last); last = resumed

                    val endLower = now()
                    click(tr("End call", "Завершить"))
                    // Ended screen must show an explicit confirmed duration, not the still-visible
                    // running timer between frames. The result reason is itself synthetic.
                    val deadline = now() + 6_000L
                    while (now() < deadline && visible { matches(it, endReasonLabel) } == null)
                        SystemClock.sleep(100L)
                    assertNotNull("Explicit simulated result reason", visible { endReasonLabel in labels(it) })
                    val result = timerWithin()
                    val expectedMin = ((endLower - connectedUpper).coerceAtLeast(0L) / 1_000L - 1L).coerceAtLeast(0L)
                    val expectedMax = (result.first - connectedLower).coerceAtLeast(0L) / 1_000L + 1L
                    report.put("ended_seconds", result.second).put("ended_expected_min", expectedMin)
                        .put("ended_expected_max", expectedMax)
                    assertTrue("End duration regressed", result.second >= last)
                    assertTrue("End duration outside monotonic interval", result.second in expectedMin..expectedMax)
                    assertTrue("Fixture never creates an actual call", Session.stream.value.calls.isEmpty())
                } finally {
                    if (ready) {
                        File(folder, "video.finished").writeText("native timer complete")
                        SystemClock.sleep(1_300L) // recorder exits before ActivityScenario closes
                    }
                }
            }
        } catch (ex: Throwable) {
            failure = ex
            throw ex
        } finally {
            report.put("connected_confirmed_window_ms", (connectedUpper - connectedLower).coerceAtLeast(0L))
                .put("samples", samples).put("passed", failure == null)
            failure?.let { report.put("failure_type", it.javaClass.simpleName) }
            File(folder, "timer.json").writeText(report.toString(2))
        }
    }
}
