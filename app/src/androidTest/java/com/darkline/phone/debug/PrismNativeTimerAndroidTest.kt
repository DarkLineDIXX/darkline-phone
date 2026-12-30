// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.debug

import android.content.Intent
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
            actual == expected || actual.startsWith(expected + ":") || actual.startsWith(expected + ",") || actual.startsWith(expected + " ·") ||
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
    private fun swipe(forward: Boolean, xFraction: Float = 0.52f): Boolean {
        val root = automation.rootInActiveWindow ?: return false
        if (root.packageName?.toString() != context.packageName) return false
        val window = bounds(root)
        if (window.width() < 80 || window.height() < 220) return false
        val container = nodes().filter { it.isVisibleToUser && it.isScrollable }
            .map(::bounds).filter { it.width() >= window.width() / 2 && it.height() >= window.height() / 3 }
            .maxByOrNull { it.width().toLong() * it.height() } ?: window
        val x = container.left + container.width() * xFraction.coerceIn(.03f,.97f)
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
                .setAction(Intent.ACTION_DIAL)).use { frame ->
                frame.onActivity { a ->
                    russian = a.resources.configuration.locales[0].language == "ru"
                    startLabel = a.getString(R.string.lab_start)
                    endReasonLabel = a.getString(R.string.lab_event_ended)
                }
                try {
                    for (digit in '1'..'9') clickDigit(digit)
                    // Isolated synthetic signal path is already gated and the emulator capture is silent.
                    // Do not alter UI scroll position via optional switches before reaching Start.
                    click(startLabel, mayScroll = true)
                    // Wait at the actual ringing surface before authorizing synthetic recording.
                    val ringDeadline = now() + 12_000L
                    while (now() < ringDeadline && visible { matches(it, tr("Answer", "Ответить")) } == null)
                        SystemClock.sleep(100L)
                    assertNotNull("Synthetic incoming call is visible", visible { matches(it, tr("Answer", "Ответить")) })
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
                    assertNotNull("Explicit simulated result reason", visible { matches(it, endReasonLabel) })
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

    private data class Anchor(val lower: Long, val upper: Long)
    private fun allTimerValues(): List<Long> {
        // Read the real accessibility text. The emulator status bar is outside this
        // app package. Merged content may separate text using comma/space.
        val pattern = Regex("(?<![0-9:])[0-9]+:[0-9]{2}(?::[0-9]{2})?(?![0-9:])")
        return nodes().filter { it.isVisibleToUser }.flatMap(::labels)
            .flatMap { label -> pattern.findAll(label).map { it.value }.toList() }
            .mapNotNull { text ->
                val parts = text.split(':').mapNotNull(String::toLongOrNull)
                if (parts.size in 2..3) parts.fold(0L) { total, part -> total*60+part } else null
            }.distinct().sortedDescending()
    }
    private fun valueRange(anchor: Anchor, at: Long): LongRange =
        ((at-anchor.upper).coerceAtLeast(0L)/1_000L-1L).coerceAtLeast(0L)..
            ((at-anchor.lower).coerceAtLeast(0L)/1_000L+1L)

    private fun safeSyntheticFailureScreenshot(title: String, badge: String): Boolean {
        // Never record a different app or the ordinary dialer/contact UI. Confirmation
        // of a synthetic-only lab screen is required before capturing its app bounds.
        val root = automation.rootInActiveWindow ?: return false
        if (root.packageName?.toString() != context.packageName || Session.stream.value.calls.isNotEmpty()) return false
        if (listOf(title,badge).filter(String::isNotBlank).none { label -> visible { matches(it,label) } != null })
            return false
        val screenshot = automation.takeScreenshot() ?: return false
        return try {
            val area = bounds(root)
            if (!area.intersect(0,0,screenshot.width,screenshot.height) || area.isEmpty) return false
            val cropped = android.graphics.Bitmap.createBitmap(screenshot,area.left,area.top,area.width(),area.height())
            try {
                File(folder,"synthetic-failure.png").outputStream().use {
                    cropped.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
                }
            } finally { if (cropped !== screenshot) cropped.recycle() }
        } finally { screenshot.recycle() }
    }

    private fun awaitLabel(label: String, timeout: Long = 8_000L): AccessibilityNodeInfo {
        val deadline = now() + timeout
        while (now() < deadline) {
            visible { matches(it, label) }?.let { return it }
            SystemClock.sleep(90L)
        }
        error("Expected native lab label absent: " + label.take(40))
    }
    private fun awaitTimers(count: Int): Pair<Long,List<Long>> {
        val deadline = now() + 4_000L
        while (now() < deadline) {
            val values = allTimerValues()
            if (values.size == count) return now() to values
            SystemClock.sleep(80L)
        }
        error("Native lab timer count mismatch, expected=$count observed=" + allTimerValues().size)
    }
    private fun observeLines(stage: String, anchors: List<Anchor>, count: Int, marker: Long): List<Long> {
        val start = now()
        var previous: List<Long>? = null
        var first: List<Long>? = null
        repeat(count) { index ->
            sleepUntil(start + index * 1_050L)
            val (at, values) = awaitTimers(anchors.size)
            // Older and newer are necessarily distinct in this sequence; anchors
            // provided in oldest-to-newest order, which maps to descending durations.
            val row = JSONArray()
            values.forEachIndexed { line, value ->
                val expected = valueRange(anchors[line], at)
                assertTrue("$stage line ${line+1} differs from independent monotonic anchor: $value not in $expected", value in expected)
                previous?.let { assertTrue("$stage line ${line+1} regressed", value >= it[line]) }
                row.put(JSONObject().put("line",line+1).put("seconds",value)
                    .put("min_seconds",expected.first).put("max_seconds",expected.last))
            }
            samples.put(JSONObject().put("stage",stage).put("elapsed_realtime_ms",at)
                .put("elapsed_from_ready_ms",at-marker).put("lines",row))
            if (first == null) first = values
            previous = values
        }
        val prior = first ?: error("No native timer samples")
        val after = previous ?: error("No native timer samples")
        for (i in anchors.indices)
            assertTrue("$stage line ${i+1} stagnated", after[i]-prior[i] >= (count-2).coerceAtLeast(1))
        return after
    }

    @Test fun sixtySecondNativeCallLifecycleWithTwoIndependentClocks() {
        assertTrue("Disposable emulator only", Build.HARDWARE in setOf("ranchu", "goldfish"))
        assertTrue("No real call before test", Session.stream.value.calls.isEmpty())
        val events = JSONArray()
        val report = JSONObject().put("schema","darkline-prism-native-timer-extended-v2")
            .put("synthetic_only",true).put("virtual_compose_clock",false).put("api",Build.VERSION.SDK_INT)
        var failure: Throwable? = null
        var marker = 0L
        var startLabelLocal = ""
        var title = ""
        var testBadge = ""
        var closeDialog = ""
        var firstName = ""
        var secondName = ""
        var secondIncoming = ""
        var speaker = ""
        var dtmfEvent = ""
        var resultReason = ""
        fun mark(event: String) {
            events.put(JSONObject().put("event",event).put("elapsed_realtime_ms",now())
                .put("elapsed_from_ready_ms",if (marker > 0L) now()-marker else JSONObject.NULL))
        }
        try {
            ActivityScenario.launch<MainActivity>(Intent(context,MainActivity::class.java)
                .setAction(Intent.ACTION_DIAL)).use { frame ->
                frame.onActivity { a ->
                    russian = a.resources.configuration.locales[0].language == "ru"
                    title = a.getString(R.string.lab_title)
                    startLabelLocal = a.getString(R.string.lab_start)
                    testBadge = a.getString(R.string.lab_test_badge)
                    closeDialog = a.getString(R.string.lab_close)
                    firstName = a.getString(R.string.lab_default_name)
                    secondName = a.getString(R.string.lab_default_secondary)
                    secondIncoming = a.getString(R.string.lab_second_incoming)
                    speaker = a.getString(R.string.lab_port_speaker)
                    dtmfEvent = a.getString(R.string.lab_event_dtmf)
                    resultReason = a.getString(R.string.lab_event_ended)
                }
                try {
                    for (n in '1'..'9') clickDigit(n)
                    awaitLabel(title)
                    mark("native_lab_title_verified")
                    click(startLabelLocal,mayScroll=true)
                    mark("native_start_clicked")
                    awaitLabel(tr("Answer","Ответить"),12_000L)
                    mark("native_answer_control_visible")
                    awaitLabel(firstName)
                    mark("native_first_fixture_visible")
                    marker = now()
                    File(folder,"video.ready").writeText(JSONObject().put("synthetic_only",true)
                        .put("elapsed_realtime_ms",marker).toString())
                    ready = true
                    mark("first_ringing")
                    SystemClock.sleep(2_400L) // wait for external recorder, no virtual clock
                    val aLower = now()
                    click(tr("Answer","Ответить"))
                    val a = Anchor(aLower,awaitTimers(1).first)
                    mark("first_answer")
                    observeLines("first_connected",listOf(a),12,marker)
                    click(tr("Audio","Звук"))
                    mark("audio_menu_open")
                    observeLines("audio_menu",listOf(a),6,marker)
                    click(speaker,mayScroll=true)
                    awaitLabel(speaker)
                    mark("synthetic_speaker_route_confirmed")
                    observeLines("speaker_selected",listOf(a),8,marker)
                    click(tr("Keypad","Клавиши"))
                    mark("dtmf_open")
                    click("2"); click("5"); click("#")
                    mark("synthetic_dtmf_digits_accepted")
                    observeLines("dtmf_keypad",listOf(a),7,marker)
                    click(tr("Close","Закрыть"))
                    // The simulation's own event list, not a microphone/call route or logcat.
                    click(testBadge)
                    val expectedDtmf = normalized(dtmfEvent)
                    val dl = now()+5_000L
                    while (now()<dl && visible { node -> labels(node).any { normalized(it).contains(expectedDtmf) } }==null)
                        SystemClock.sleep(90L)
                    assertNotNull("DTMF fixture confirmed",visible { node -> labels(node).any { normalized(it).contains(expectedDtmf) } })
                    mark("synthetic_dtmf_event_confirmed")
                    click(closeDialog)
                    click(tr("Hold","Удержать"))
                    awaitLabel(tr("On hold","На удержании"))
                    mark("first_held")
                    observeLines("first_held",listOf(a),8,marker)
                    click(tr("Resume","Возобновить"))
                    awaitLabel(tr("Connected","Разговор"))
                    mark("first_resumed")
                    observeLines("first_resumed",listOf(a),8,marker)
                    click(testBadge)
                    click(secondIncoming,mayScroll=true)
                    awaitLabel(secondName)
                    awaitLabel(tr("Answer","Ответить"))
                    mark("second_ringing")
                    observeLines("first_during_second_ring",listOf(a),4,marker)
                    val bLower = now()
                    click(tr("Answer","Ответить"))
                    val b = Anchor(bLower,awaitTimers(2).first)
                    mark("second_answer_first_held")
                    awaitLabel(tr("On hold","На удержании"))
                    awaitLabel("SIM 1")
                    awaitLabel("SIM 2")
                    observeLines("two_independent_lines",listOf(a,b),10,marker)
                    // At this point ≥60s of continuous native observation is expected.
                    // Guard actual duration, not number of test commands.
                    if (now()-marker < 64_000L) observeLines("two_independent_lines_tail",listOf(a,b),
                        (((64_000L-(now()-marker))/1_050L)+2L).toInt().coerceAtLeast(3),marker)
                    assertTrue("Native continuous trace at least 64 seconds", now()-marker>=64_000L)
                    click(tr("End active call","Завершить активный"))
                    awaitLabel(firstName)
                    mark("second_ended_first_remains")
                    val last = observeLines("first_remaining",listOf(a),4,marker).single()
                    val eLower = now()
                    click(tr("End call","Завершить"))
                    awaitLabel(resultReason)
                    val ended = awaitTimers(1)
                    val expected = valueRange(a,ended.first)
                    assertTrue("Result must belong to first line",ended.second.single() >= last &&
                        ended.second.single() in expected &&
                        ended.second.single() >= ((eLower-a.upper).coerceAtLeast(0L)/1_000L-1).coerceAtLeast(0L))
                    report.put("ended_seconds",ended.second.single()).put("ended_expected_min",expected.first)
                        .put("ended_expected_max",expected.last)
                    mark("first_ended_confirmed")
                    assertTrue("No real call created",Session.stream.value.calls.isEmpty())
                    assertTrue("Two independent connection anchors", b.lower > a.upper)
                    report.put("first_anchor_lower_elapsed_ms",a.lower).put("first_anchor_upper_elapsed_ms",a.upper)
                        .put("second_anchor_lower_elapsed_ms",b.lower).put("second_anchor_upper_elapsed_ms",b.upper)
                    SystemClock.sleep(2_000L)
                } catch (problem: Throwable) {
                    // Allowlisted selector statistics distinguish merged semantics,
                    // disabled start, and missing call. No arbitrary UI dump.
                    val allowed = listOf("lab_title" to title,"lab_start" to startLabelLocal,
                        "test_badge" to testBadge,"incoming_answer" to tr("Answer","Ответить"),
                        "first_fixture" to firstName,"second_fixture" to secondName)
                    val counts = JSONObject()
                    for ((key,label) in allowed) if (label.isNotBlank()) {
                        val matching = nodes().filter { matches(it,label) }
                        counts.put(key,JSONObject().put("visible",matching.count { it.isVisibleToUser })
                            .put("enabled_clickable",matching.count { it.isVisibleToUser && clickable(it)!=null }))
                    }
                    report.put("failure_selector_counts",counts)
                    report.put("synthetic_failure_screenshot",runCatching { safeSyntheticFailureScreenshot(title,testBadge) }.getOrDefault(false))
                    mark("native_failure")
                    throw problem
                } finally {
                    if (ready) {
                        val end = now()
                        report.put("continuous_marker_interval_ms",end-marker)
                        File(folder,"video.finished").writeText(JSONObject().put("elapsed_realtime_ms",end)
                            .put("synthetic_only",true).toString())
                        SystemClock.sleep(1_300L)
                    }
                }
            }
        } catch(ex: Throwable) {
            failure=ex
            throw ex
        } finally {
            report.put("samples",samples).put("events",events).put("passed",failure==null)
            failure?.let { report.put("failure_type",it.javaClass.simpleName) }
            File(folder,"timer.json").writeText(report.toString(2))
        }
    }

    @Test fun nativePrismElevenStateMotionWithConference() {
        assertTrue("Disposable emulator only", Build.HARDWARE in setOf("ranchu", "goldfish"))
        assertTrue("No real call before test", Session.stream.value.calls.isEmpty())
        val events = JSONArray()
        val transitions = JSONArray()
        val motionFolder = File(context.cacheDir,"prism-scene-motion-native").apply { if (!exists()) assertTrue(mkdir()) }
        val report = JSONObject().put("schema","darkline-prism-native-motion-eleven-state-v1")
            .put("synthetic_only",true).put("virtual_compose_clock",false).put("api",Build.VERSION.SDK_INT)
        var failure: Throwable? = null
        var marker = 0L
        var startLabelLocal = ""
        var title = ""
        var testBadge = ""
        var closeDialog = ""
        var firstName = ""
        var secondName = ""
        var secondIncoming = ""
        var speaker = ""
        var dtmfEvent = ""
        var resultReason = ""
        var commandTitle = ""
        var countdownLabel = ""
        var unknownLabel = ""
        fun mark(event: String) {
            events.put(JSONObject().put("event",event).put("elapsed_realtime_ms",now())
                .put("elapsed_from_ready_ms",if (marker > 0L) now()-marker else JSONObject.NULL))
        }
        fun startNativeFixture(imeVisible: () -> Boolean) {
            fun exact(node: AccessibilityNodeInfo,label: String) =
                labels(node).any { normalized(it)==normalized(label) }
            fun actionClick(node: AccessibilityNodeInfo): Boolean =
                node.isEnabled && node.isVisibleToUser && !node.isEditable &&
                    node.actionList.any { it.id==AccessibilityNodeInfo.ACTION_CLICK }
            fun exactAncestorOnly(node: AccessibilityNodeInfo): Boolean {
                // A merged Compose button may expose a text leaf with clipped bounds.
                // Validate the ancestor's exact action and subtree, not containment of
                // platform clipping rectangles (which need not nest).
                if (!actionClick(node)) return false
                var exactSeen=false
                val queue=ArrayDeque<AccessibilityNodeInfo>()
                queue.add(node)
                var seen=0
                while(queue.isNotEmpty() && seen<24) {
                    val child=queue.removeFirst()
                    seen++
                    if(child.isEditable || child.className.toString().contains("EditText",ignoreCase=true))
                        return false
                    if(labels(child).any { normalized(it)!=normalized(startLabelLocal) }) return false
                    if(exact(child,startLabelLocal)) exactSeen=true
                    for(i in 0 until child.childCount) child.getChild(i)?.let(queue::addLast)
                }
                return queue.isEmpty() && exactSeen
            }
            fun exactEnabledButton(): Pair<AccessibilityNodeInfo, String>? {
                val root=automation.rootInActiveWindow ?: return null
                val window=bounds(root)
                val present=nodes().filter { it.isVisibleToUser && matches(it,startLabelLocal) }
                val exactNodes=present.filter { exact(it,startLabelLocal) }
                report.put("native_start_candidate_diagnostics",JSONArray().apply {
                    present.take(5).forEach { n ->
                        val r=bounds(n)
                        put(JSONObject().put("exact_label",exact(n,startLabelLocal)).put("class",n.className?.toString())
                            .put("enabled",n.isEnabled).put("direct_click_action",actionClick(n))
                            .put("left",r.left).put("top",r.top).put("right",r.right).put("bottom",r.bottom))
                    }
                })
                fun overlap(node: AccessibilityNodeInfo): Boolean {
                    val area=bounds(node)
                    return area.intersect(window) && !area.isEmpty
                }
                // Prefer directly actionable literal button. No broad ancestor fallback.
                exactNodes.firstOrNull { actionClick(it) && overlap(it) }?.let {
                    return it to "exact_direct_action"
                }
                for (leaf in exactNodes) {
                    var parent=leaf.parent
                    repeat(5) {
                        val candidate=parent
                        if(candidate!=null && exactAncestorOnly(candidate) && overlap(candidate))
                            return candidate to "exact_label_only_ancestor"
                        parent=candidate?.parent
                    }
                }
                return null
            }
            fun nativeScroll(forward: Boolean): Boolean {
                val root=automation.rootInActiveWindow ?: return false
                val rect=bounds(root)
                val action=if(forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                val scrolling=nodes().filter { it.isVisibleToUser && it.isScrollable &&
                    it.actionList.any { a -> a.id==action } }.filter { node ->
                    val r=bounds(node)
                    r.width()>=rect.width()/2 && r.height()>=rect.height()/3
                }.maxByOrNull { bounds(it).let { r -> r.width().toLong()*r.height() } }
                if (scrolling?.performAction(action)==true) return true
                // Measured edge path falls outside the form's text/slider input area.
                // Center swipes were observed focusing «Метка» and opening an IME.
                return swipe(forward,xFraction=.10f)
            }
            val pinnedDeadline=now()+4_000L
            while(now()<pinnedDeadline && visible { exact(it,startLabelLocal) }==null) SystemClock.sleep(100L)
            assertNotNull("Pinned Start must be immediately visible without form scrolling",visible { exact(it,startLabelLocal) })
            report.put("pinned_start_initially_visible",true)
            val deadline=now()+35_000L
            var attempts=0
            var taps=0
            while(now()<deadline) {
                if (imeVisible()) {
                    mark("config_ime_visible")
                    // Back only while actual Android IME insets confirm the keyboard is shown.
                    assertTrue("Dismiss confirmed IME",automation.performGlobalAction(
                        android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK))
                    val hiddenDeadline=now()+3_000L
                    while(now()<hiddenDeadline && imeVisible()) SystemClock.sleep(90L)
                    assertFalse("IME still visible after dismissal",imeVisible())
                    awaitLabel(title)
                    mark("config_ime_dismissed")
                }
                if (visible { matches(it,tr("Answer","Ответить")) }!=null) return
                if (visible { matches(it,countdownLabel) }!=null) {
                    mark("native_countdown_observed")
                    return
                }
                val matched=exactEnabledButton()
                if(matched!=null) {
                    val (button,targetKind)=matched
                    val box=bounds(button)
                    val visibleBox=Rect(box)
                    val root=automation.rootInActiveWindow ?: error("Lost native app window before Start")
                    assertTrue("Exact Start has visible intersection",visibleBox.intersect(bounds(root)) && !visibleBox.isEmpty)
                    assertTrue("Pinned Start native touch area at least 48dp",visibleBox.height()>=context.resources.displayMetrics.density*48f-1f)
                    report.put("pinned_start_no_form_scroll",attempts==0)
                    assertEquals("Pinned primary action must not require scrolling",0,attempts)
                    report.put("native_start_last_target",JSONObject().put("left",box.left).put("top",box.top)
                        .put("right",box.right).put("bottom",box.bottom).put("enabled",button.isEnabled)
                        .put("visible_left",visibleBox.left).put("visible_top",visibleBox.top)
                        .put("visible_right",visibleBox.right).put("visible_bottom",visibleBox.bottom)
                        .put("target_kind",targetKind).put("class",button.className?.toString())
                        .put("ime_visible",imeVisible()).put("session_availability",Session.stream.value.availability.name))
                    assertTrue("No real call at exact Start",Session.stream.value.calls.isEmpty())
                    mark("native_start_exact_action_requested")
                    val accepted=button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    report.put("native_start_accessibility_action_accepted",accepted)
                    if(accepted) mark("native_start_exact_accessibility_clicked")
                    else {
                        // Keep a real screenshot of the verified target bounds before
                        // falling back to the actual visible center, never a text-leaf tap.
                        report.put("native_start_target_before_fallback",runCatching {
                            if(safeSyntheticFailureScreenshot(title,testBadge)) {
                                File(folder,"synthetic-failure.png").copyTo(
                                    File(motionFolder,"native-start-target-before-fallback.png"),overwrite=true)
                                true
                            } else false
                        }.getOrDefault(false))
                        // An 8px sliver at the viewport edge was observed in the prior run.
                        // If accessibility action is declined, expose enough actual target area
                        // before any physical injection (never tap the offscreen full rect).
                        if(visibleBox.height()<context.resources.displayMetrics.density*24f) {
                            mark("native_start_declined_while_clipped_scroll")
                            nativeScroll(forward=true)
                            attempts++
                            SystemClock.sleep(250L)
                            continue
                        }
                        assertTrue("Exact Start visible native button center tap",tap(button))
                        mark("native_start_exact_visible_center_tapped")
                    }
                    taps++
                    val stateDeadline=now()+6_000L
                    while(now()<stateDeadline) {
                        if (visible { matches(it,tr("Answer","Ответить")) }!=null) return
                        if (visible { matches(it,countdownLabel) }!=null) {
                            mark("native_countdown_observed")
                            return
                        }
                        if(imeVisible()) break
                        SystemClock.sleep(90L)
                    }
                    if (visible { matches(it,unknownLabel) }!=null) {
                        error("Actual lab start blocked by phone state, availability="+Session.stream.value.availability.name)
                    }
                    // Never tap again after countdown/ringing; bounded retry only on configuration.
                    awaitLabel(title)
                    if(taps>=2) error("Exact enabled Start tapped twice but neither countdown nor incoming was observed")
                } else {
                    // A visible footer may be waiting for phone availability. Wait for
                    // its actual enabled ACTION_CLICK, do not scroll the form or force it.
                    if (visible { exact(it,startLabelLocal) }==null) error("Pinned Start disappeared from configuration")
                    SystemClock.sleep(250L)
                }
            }
            report.put("native_start_scroll_attempts",attempts).put("native_start_taps",taps)
                .put("native_start_ime_visible",imeVisible())
            error("Exact enabled Start not reached on native lab configuration")
        }
        fun captureMotionFrame(name: String, suffix: String, anchor: Long, requestedOffset: Long?): JSONObject {
            val known = listOf(title,testBadge,firstName,secondName,commandTitle,resultReason,
                tr("Conference","Конференция")).filter(String::isNotBlank)
            val deadline=now()+6_000L
            var rootWaits=0
            fun ownedSyntheticRoot(): AccessibilityNodeInfo? {
                if(!Session.stream.value.calls.isEmpty())return null
                val root=automation.rootInActiveWindow ?: return null
                if(root.packageName?.toString()!=context.packageName)return null
                if(!known.any { expected -> visible { matches(it,expected) }!=null })return null
                return root
            }
            // Dialog-to-call transitions may briefly detach the active Android window.
            // Wait only for the actual owned synthetic UI; never inject an action,
            // fake a frame, or call it a requested-time capture if delayed.
            while(now()<deadline) {
                val root=ownedSyntheticRoot()
                if(root==null){rootWaits++;SystemClock.sleep(40L);continue}
                val begin=now()
                val screenshot=automation.takeScreenshot()
                val end=now()
                if(screenshot==null){rootWaits++;SystemClock.sleep(40L);continue}
                try {
                    val after=ownedSyntheticRoot()
                    if(after==null){rootWaits++;SystemClock.sleep(40L);continue}
                    val area=bounds(root)
                    assertTrue("Synthetic window screenshot bounds",area.intersect(0,0,screenshot.width,screenshot.height) && !area.isEmpty)
                    val cropped=android.graphics.Bitmap.createBitmap(screenshot,area.left,area.top,area.width(),area.height())
                    try {
                        File(motionFolder,"$name-$suffix.png").outputStream().use {
                            assertTrue("Native frame write",cropped.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))
                        }
                    } finally { if (cropped!==screenshot) cropped.recycle() }
                    return JSONObject().put("file","$name-$suffix.png")
                        .put("requested_offset_ms",requestedOffset ?: JSONObject.NULL)
                        .put("capture_root_wait_rechecks",rootWaits)
                        .put("capture_started_elapsed_ms",begin).put("capture_finished_elapsed_ms",end)
                        .put("capture_started_offset_ms",begin-anchor).put("capture_finished_offset_ms",end-anchor)
                } finally { screenshot.recycle() }
            }
            report.put("capture_root_timeout_frame","$name-$suffix.png")
                .put("capture_root_timeout_rechecks",rootWaits)
            error("No verified owned synthetic window before bounded native capture deadline")
        }
        fun transition(name: String, action: () -> Unit) {
            // Actual Android frames and timestamps only. Requested offsets are targets
            // relative to completed accessibility dispatch, not claims of precise timing.
            val frames=JSONArray()
            frames.put(captureMotionFrame(name,"before",now(),null))
            val requested=now()
            action()
            val returned=now()
            for (offset in listOf(0L,70L,150L,300L)) {
                sleepUntil(returned+offset)
                frames.put(captureMotionFrame(name,"${offset}ms",returned,offset))
            }
            transitions.put(JSONObject().put("name",name).put("state",name)
                .put("action_requested_elapsed_ms",requested).put("action_returned_elapsed_ms",returned)
                .put("elapsed_from_ready_ms",requested-marker).put("frames",frames))
        }
        try {
            ActivityScenario.launch<MainActivity>(Intent(context,MainActivity::class.java)
                .setAction(Intent.ACTION_DIAL)).use { frame ->
                frame.onActivity { a ->
                    russian = a.resources.configuration.locales[0].language == "ru"
                    title = a.getString(R.string.lab_title)
                    startLabelLocal = a.getString(R.string.lab_start)
                    testBadge = a.getString(R.string.lab_test_badge)
                    closeDialog = a.getString(R.string.lab_close)
                    firstName = a.getString(R.string.lab_default_name)
                    secondName = a.getString(R.string.lab_default_secondary)
                    secondIncoming = a.getString(R.string.lab_second_incoming)
                    speaker = a.getString(R.string.lab_port_speaker)
                    dtmfEvent = a.getString(R.string.lab_event_dtmf)
                    resultReason = a.getString(R.string.lab_event_ended)
                    commandTitle = a.getString(R.string.lab_commands)
                    countdownLabel = a.getString(R.string.lab_countdown)
                    unknownLabel = a.getString(R.string.lab_phone_state_unknown)
                }
                try {
                    for (n in '1'..'9') clickDigit(n)
                    awaitLabel(title)
                    mark("native_lab_title_verified")
                    startNativeFixture {
                        var shown=false
                        frame.onActivity { a ->
                            if (Build.VERSION.SDK_INT >= 30) shown=a.window.decorView.rootWindowInsets
                                ?.isVisible(android.view.WindowInsets.Type.ime())==true
                            else shown=automation.windows.any { it.type==android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD }
                        }
                        shown
                    }
                    mark("native_start_state_observed")
                    awaitLabel(tr("Answer","Ответить"),12_000L)
                    mark("native_answer_control_visible")
                    awaitLabel(firstName)
                    mark("native_first_fixture_visible")
                    marker = now()
                    File(motionFolder,"video.ready").writeText(JSONObject().put("synthetic_only",true)
                        .put("elapsed_realtime_ms",marker).toString())
                    ready = true
                    mark("first_ringing")
                    SystemClock.sleep(2_400L) // wait for external recorder, no virtual clock
                    val aLower = now()
                    mark("first_answer_requested")
                    transition("incoming-active") { click(tr("Answer","Ответить")) }
                    val a = Anchor(aLower,awaitTimers(1).first)
                    mark("first_answer")
                    observeLines("first_connected",listOf(a),12,marker)
                    mark("audio_menu_open_requested")
                    transition("audio-open") { click(tr("Audio","Звук")) }
                    mark("audio_menu_open")
                    observeLines("audio_menu",listOf(a),6,marker)
                    mark("audio_route_select_requested")
                    transition("audio-close") { click(speaker,mayScroll=true) }
                    awaitLabel(speaker)
                    mark("synthetic_speaker_route_confirmed")
                    mark("audio_menu_closed_after_route")
                    observeLines("speaker_selected",listOf(a),8,marker)
                    mark("dtmf_open_requested")
                    transition("dtmf-open") { click(tr("Keypad","Клавиши")) }
                    mark("dtmf_open")
                    click("2"); click("5"); click("#")
                    mark("synthetic_dtmf_digits_accepted")
                    observeLines("dtmf_keypad",listOf(a),7,marker)
                    mark("dtmf_close_requested")
                    transition("dtmf-close") { click(tr("Close","Закрыть")) }
                    mark("dtmf_closed")
                    // The simulation's own event list, not a microphone/call route or logcat.
                    mark("test_commands_open_requested")
                    click(testBadge)
                    mark("test_commands_open")
                    val expectedDtmf = normalized(dtmfEvent)
                    val dl = now()+5_000L
                    while (now()<dl && visible { node -> labels(node).any { normalized(it).contains(expectedDtmf) } }==null)
                        SystemClock.sleep(90L)
                    assertNotNull("DTMF fixture confirmed",visible { node -> labels(node).any { normalized(it).contains(expectedDtmf) } })
                    mark("synthetic_dtmf_event_confirmed")
                    mark("test_commands_close_requested")
                    click(closeDialog)
                    mark("test_commands_closed")
                    mark("hold_requested")
                    transition("hold") { click(tr("Hold","Удержать")) }
                    awaitLabel(tr("On hold","На удержании"))
                    mark("first_held")
                    observeLines("first_held",listOf(a),8,marker)
                    val resumeLabel=tr("Resume","Возобновить")
                    fun exactResume(node: AccessibilityNodeInfo) =
                        labels(node).any { normalized(it)==normalized(resumeLabel) }
                    fun enabledClick(node: AccessibilityNodeInfo) =
                        node.isVisibleToUser && node.isEnabled && !node.isEditable &&
                            node.packageName?.toString()==context.packageName &&
                            (node.isClickable || node.actionList.any { action -> action.id==AccessibilityNodeInfo.ACTION_CLICK })
                    data class ResumeTarget(val action: AccessibilityNodeInfo,val label: AccessibilityNodeInfo,val path:String,val depth:Int)
                    fun validOwnerForLeaf(owner: AccessibilityNodeInfo,leaf:AccessibilityNodeInfo):Boolean {
                        if(!enabledClick(owner))return false
                        val appRoot=automation.rootInActiveWindow ?: return false
                        if(appRoot.packageName?.toString()!=context.packageName)return false
                        val ownerBox=bounds(owner);val leafBox=bounds(leaf);val appBox=bounds(appRoot)
                        if(ownerBox.isEmpty||leafBox.isEmpty||appBox.isEmpty)return false
                        val ownerArea=ownerBox.width().toLong()*ownerBox.height().toLong()
                        val appArea=appBox.width().toLong()*appBox.height().toLong()
                        // Nearest actual Android clickable owner of the unique exact
                        // label; reject oversized ancestor/container and clipped/other target.
                        return ownerBox.contains(leafBox.centerX(),leafBox.centerY()) &&
                            appBox.contains(ownerBox.centerX(),ownerBox.centerY()) &&
                            ownerArea>0L && ownerArea*3L<appArea
                    }
                    fun resumeTargets(): List<ResumeTarget> {
                        val matches=nodes().filter { it.isVisibleToUser && exactResume(it) }
                        return matches.mapNotNull { leaf ->
                            var current:AccessibilityNodeInfo?=leaf
                            for(depth in 0..7){
                                val candidate=current ?: break
                                if(enabledClick(candidate)){
                                    // The same first actionable ancestor as the proven
                                    // native helper. Do not walk past a rejected owner.
                                    return@mapNotNull if(validOwnerForLeaf(candidate,leaf))
                                        ResumeTarget(candidate,leaf,if(depth==0)"exact_direct_action" else "exact_nearest_click_ancestor",depth)
                                    else null
                                }
                                current=candidate.parent
                            }
                            null
                        }.distinctBy { target -> bounds(target.action).flattenToString()+":"+
                            target.action.className.toString() }
                    }
                    // Bounded diagnostic: only the unique exact localized label and its
                    // own ancestor chain; no arbitrary accessibility tree or foreign text.
                    val resumeChain=JSONArray()
                    for(leaf in nodes().filter{it.isVisibleToUser && exactResume(it)}.take(2)){
                        var current:AccessibilityNodeInfo?=leaf
                        for(depth in 0..7){
                            val candidate=current?:break
                            val box=bounds(candidate)
                            resumeChain.put(JSONObject().put("depth",depth).put("class",candidate.className?.toString())
                                .put("own_package",candidate.packageName?.toString()==context.packageName)
                                .put("visible",candidate.isVisibleToUser).put("enabled",candidate.isEnabled)
                                .put("clickable",candidate.isClickable)
                                .put("action_click_listed",candidate.actionList.any{it.id==AccessibilityNodeInfo.ACTION_CLICK})
                                .put("exact_title",exactResume(candidate)).put("editable",candidate.isEditable)
                                .put("bounds",JSONArray(listOf(box.left,box.top,box.right,box.bottom))))
                            if(enabledClick(candidate))break
                            current=candidate.parent
                        }
                    }
                    report.put("resume_exact_owner_chain",resumeChain)
                    val selectedResume=resumeTargets()
                    val visibleTitleNodes=nodes().count { node -> node.isVisibleToUser && exactResume(node) }
                    report.put("resume_actionable_nodes",selectedResume.size)
                        .put("resume_visible_title_nodes",visibleTitleNodes)
                    assertEquals("Selected Resume must be one actual accessible action",1,selectedResume.size)
                    assertEquals("No redundant visible Android Resume title",1,visibleTitleNodes)
                    val resume=selectedResume.single()
                    val resumeNode=resume.action
                    val resumeBounds=bounds(resumeNode)
                    val leaf=resume.label
                    val actualText=leaf.text?.toString()?.takeIf { normalized(it)==normalized(resumeLabel) }
                    val actualDescription=leaf.contentDescription?.toString()?.takeIf { normalized(it)==normalized(resumeLabel) }
                    report.put("resume_exact_label_text",actualText?:JSONObject.NULL)
                        .put("resume_exact_label_content_description",actualDescription?:JSONObject.NULL)
                        .put("resume_action_path",resume.path).put("resume_owner_depth",resume.depth).put("resume_label_class",leaf.className?.toString())
                        .put("resume_owner_enabled",resumeNode.isEnabled).put("resume_owner_clickable",resumeNode.isClickable)
                        .put("resume_action_click_listed",resumeNode.actionList.any{it.id==AccessibilityNodeInfo.ACTION_CLICK})
                        .put("resume_owner_contains_exact_label",validOwnerForLeaf(resumeNode,leaf))
                        .put("resume_class",resumeNode.className?.toString())
                        .put("resume_state_description",if(Build.VERSION.SDK_INT>=30) resumeNode.stateDescription?.toString() else JSONObject.NULL)
                        .put("resume_bounds",JSONObject().put("left",resumeBounds.left).put("top",resumeBounds.top)
                            .put("right",resumeBounds.right).put("bottom",resumeBounds.bottom))
                    mark("resume_requested")
                    transition("resume") {
                        val exact=resumeTargets()
                        assertEquals("Resume action remains unique at dispatch",1,exact.size)
                        val accepted=exact.single().action.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        report.put("resume_accessibility_action_accepted",accepted)
                        assertTrue("Actual selected Resume accessibility action accepted",accepted)
                    }
                    awaitLabel(tr("Connected","Разговор"))
                    mark("first_resumed")
                    observeLines("first_resumed",listOf(a),8,marker)
                    mark("test_commands_second_open_requested")
                    click(testBadge)
                    mark("second_incoming_requested")
                    transition("second-incoming") { click(secondIncoming,mayScroll=true) }
                    awaitLabel(secondName)
                    awaitLabel(tr("Answer","Ответить"))
                    mark("second_ringing")
                    observeLines("first_during_second_ring",listOf(a),4,marker)
                    val bLower = now()
                    mark("second_answer_requested")
                    transition("second-active") { click(tr("Answer","Ответить")) }
                    val b = Anchor(bLower,awaitTimers(2).first)
                    mark("second_answer_first_held")
                    awaitLabel(tr("On hold","На удержании"))
                    awaitLabel("SIM 1")
                    awaitLabel("SIM 2")
                    observeLines("two_independent_lines",listOf(a,b),10,marker)
                    // At this point ≥60s of continuous native observation is expected.
                    // Guard actual duration, not number of test commands.
                    if (now()-marker < 64_000L) observeLines("two_independent_lines_tail",listOf(a,b),
                        (((64_000L-(now()-marker))/1_050L)+2L).toInt().coerceAtLeast(3),marker)
                    assertTrue("Native continuous trace at least 64 seconds", now()-marker>=64_000L)
                    // The same actual DebugLab pair now follows a confirmed merge instead of
                    // ending each line separately. No fake conference renderer or Telecom action.
                    val mergeLower = now()
                    mark("merge_requested")
                    transition("merge-conference") { click(tr("Merge","Объединить")) }
                    awaitLabel(tr("Conference","Конференция"))
                    val joined = Anchor(mergeLower,awaitTimers(1).first)
                    mark("conference_confirmed")
                    observeLines("conference_connected",listOf(joined),5,marker)
                    mark("participants_open_requested")
                    val participantTitle=tr("Participants","Участники")
                    val exactParticipantLabels=nodes().filter { node -> node.isVisibleToUser &&
                        labels(node).any { normalized(it)==normalized(participantTitle) } }
                    val staleMerge=nodes().count { node ->node.isVisibleToUser &&
                        matches(node,tr("Merge","Объединить")) }
                    report.put("participant_exact_visible_titles",exactParticipantLabels.size)
                        .put("participant_stale_merge_titles",staleMerge)
                    assertEquals("Exactly one current participant title",1,exactParticipantLabels.size)
                    assertEquals("Old Merge command must not remain in Android accessibility",0,staleMerge)
                    val participantLeaf=exactParticipantLabels.single()
                    val participantOwner=clickable(participantLeaf)
                    assertNotNull("Actual participant clickable owner",participantOwner)
                    val actualParticipantOwner=requireNotNull(participantOwner)
                    assertTrue("Participant owner is enabled, app-owned and geometrically contains visible exact label",
                        validOwnerForLeaf(actualParticipantOwner,participantLeaf))
                    val participantBounds=bounds(actualParticipantOwner)
                    report.put("participant_action_owner_bounds",JSONObject().put("left",participantBounds.left)
                        .put("top",participantBounds.top).put("right",participantBounds.right).put("bottom",participantBounds.bottom))
                        .put("participant_action_owner_class",actualParticipantOwner.className?.toString())
                        .put("participant_action_enabled",actualParticipantOwner.isEnabled)
                        .put("participant_action_clickable",actualParticipantOwner.isClickable)
                    val participantAccepted=actualParticipantOwner.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    report.put("participant_action_accepted",participantAccepted)
                    assertTrue("Native participant ACTION_CLICK accepted",participantAccepted)
                    awaitLabel(tr("Participants: 2","Участников: 2"))
                    awaitLabel(firstName)
                    awaitLabel(secondName)
                    mark("participants_panel_confirmed")
                    observeLines("conference_participants",listOf(joined),4,marker)
                    mark("participants_close_requested")
                    click(tr("Close","Закрыть"))
                    mark("participants_closed")
                    val last = observeLines("conference_after_close",listOf(joined),3,marker).single()
                    val eLower = now()
                    mark("conference_end_requested")
                    transition("conference-end") { click(tr("End conference","Завершить конференцию")) }
                    awaitLabel(resultReason)
                    val ended = awaitTimers(1)
                    val expected = valueRange(joined,ended.first)
                    assertTrue("Result must belong to confirmed simulated conference",ended.second.single() >= last &&
                        ended.second.single() in expected &&
                        ended.second.single() >= ((eLower-joined.upper).coerceAtLeast(0L)/1_000L-1).coerceAtLeast(0L))
                    report.put("ended_seconds",ended.second.single()).put("ended_expected_min",expected.first)
                        .put("ended_expected_max",expected.last)
                        .put("conference_anchor_lower_elapsed_ms",joined.lower)
                        .put("conference_anchor_upper_elapsed_ms",joined.upper)
                        .put("confirmed_participants",2)
                    mark("conference_ended_confirmed")
                    assertTrue("Exactly eleven actual motion transitions",transitions.length()==11)
                    assertTrue("No real call created",Session.stream.value.calls.isEmpty())
                    assertTrue("Two independent connection anchors", b.lower > a.upper)
                    report.put("first_anchor_lower_elapsed_ms",a.lower).put("first_anchor_upper_elapsed_ms",a.upper)
                        .put("second_anchor_lower_elapsed_ms",b.lower).put("second_anchor_upper_elapsed_ms",b.upper)
                    SystemClock.sleep(2_000L)
                } catch (problem: Throwable) {
                    // Allowlisted selector statistics distinguish merged semantics,
                    // disabled start, and missing call. No arbitrary UI dump.
                    val allowed = listOf("lab_title" to title,"lab_start" to startLabelLocal,
                        "test_badge" to testBadge,"incoming_answer" to tr("Answer","Ответить"),
                        "countdown" to countdownLabel,"phone_state_unknown" to unknownLabel,
                        "first_fixture" to firstName,"second_fixture" to secondName,
                        "resume" to tr("Resume","Возобновить"),"held" to tr("On hold","На удержании"),
                        "merge" to tr("Merge","Объединить"),"conference" to tr("Conference","Конференция"),
                        "participants" to tr("Participants","Участники"))
                    val counts = JSONObject()
                    for ((key,label) in allowed) if (label.isNotBlank()) {
                        val matching = nodes().filter { matches(it,label) }
                        counts.put(key,JSONObject().put("visible",matching.count { it.isVisibleToUser })
                            .put("enabled_clickable",matching.count { it.isVisibleToUser && clickable(it)!=null }))
                    }
                    report.put("failure_selector_counts",counts)
                    report.put("synthetic_failure_screenshot",runCatching {
                        captureMotionFrame("synthetic-failure","current",now(),null); true
                    }.getOrDefault(false))
                    mark("native_failure")
                    throw problem
                } finally {
                    if (ready) {
                        val end = now()
                        report.put("continuous_marker_interval_ms",end-marker)
                        File(motionFolder,"video.finished").writeText(JSONObject().put("elapsed_realtime_ms",end)
                            .put("synthetic_only",true).toString())
                        SystemClock.sleep(1_300L)
                    }
                }
            }
        } catch(ex: Throwable) {
            failure=ex
            throw ex
        } finally {
            report.put("samples",samples).put("events",events).put("transitions",transitions).put("passed",failure==null)
            failure?.let { report.put("failure_type",it.javaClass.simpleName) }
            File(motionFolder,"proof.json").writeText(report.toString(2))
        }
    }
}
