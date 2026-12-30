// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.graphics.Rect
import android.graphics.Bitmap
import android.view.WindowManager
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.R
import com.darkline.phone.debug.DebugLabCode
import com.darkline.phone.media.MediaPreferences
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
class PrismNativeCallMotionAndroidTest {
    private val instrument get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrument.targetContext
    private val automation get() = instrument.uiAutomation
    private val folder get() = File(context.cacheDir, "prism-scene-motion-native").apply {
        if (!exists()) assertTrue(mkdir())
    }
    private var russian = false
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

    private fun click(label: String, mayScroll: Boolean = false): String {
        val deadline = now() + if (mayScroll) 22_000L else 10_000L
        var attempt = 0
        while (now() < deadline) {
            val candidates = nodes().filter { it.isVisibleToUser && matches(it, label) }
                .sortedBy { bounds(it).let { a -> a.width().toLong() * a.height() } }
            for (candidate in candidates) {
                val target = clickable(candidate)
                // Same proven native accessibility path as the successful
                // 64-second real-time fixture. Touch fallback only if needed.
                if (target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return "accessibility_action"
                if (tap(candidate)) return "native_touch"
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
        error("Native action unavailable")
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

    private fun awaitLabel(label:String,timeout:Long=8_000L):AccessibilityNodeInfo{
        val end=now()+timeout
        while(now()<end){
            visible{matches(it,label)}?.let{return it}
            SystemClock.sleep(40)
        }
        error("Expected synthetic state not displayed")
    }
    private fun frame(s:ActivityScenario<MainActivity>,name:String):Long{
        assertTrue("No actual carrier call",Session.stream.value.calls.isEmpty())
        s.onActivity{assertEquals(0,it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)}
        val root=automation.rootInActiveWindow
        assertEquals(context.packageName,root?.packageName?.toString())
        val at=now()
        val bitmap=requireNotNull(automation.takeScreenshot())
        try{File(folder,name).outputStream().use{assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}}
        finally{bitmap.recycle()}
        return at
    }
    @Test fun actualRealTimeCallSceneLifecycle() {
        assertTrue("Disposable emulator",Build.HARDWARE in setOf("ranchu","goldfish"))
        assertTrue(Session.stream.value.calls.isEmpty())
        val prefs=MediaPreferences(context);val oldGlass=prefs.glassMode
        val oldCode=DebugLabCode.enabled(context)
        val transitions=JSONArray()
        val proof=JSONObject().put("virtual_compose_clock",false).put("synthetic_only",true)
            .put("transitions",transitions)
            .put("system_animators_enabled",android.animation.ValueAnimator.areAnimatorsEnabled())
            .put("system_animator_duration_scale",android.provider.Settings.Global.getFloat(context.contentResolver,android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,1f).toDouble())
        var started=false
        try{
            prefs.glassMode=InstrumentationRegistry.getArguments().getString("prism_motion_mode")?:"auto"
            DebugLabCode.setEnabled(context,true)
            ActivityScenario.launch<MainActivity>(Intent(context,MainActivity::class.java)
                .setAction(Intent.ACTION_DIAL).setData(Uri.fromParts("tel","1",null))).use{s->
                s.onActivity{russian=it.resources.configuration.locales[0].language=="ru"}
                proof.put("setup_stage","dialpad")
                for(d in '2'..'9')clickDigit(d)
                awaitLabel(context.getString(R.string.lab_title))
                proof.put("setup_stage","lab_title")
                val startMethod=click(context.getString(R.string.lab_start),mayScroll=true)
                proof.put("setup_start_method",startMethod).put("setup_stage","start_dispatched")
                awaitLabel(tr("Answer","Ответить"),12_000L)
                proof.put("setup_stage","incoming_action")
                awaitLabel(context.getString(R.string.lab_test_badge))
                proof.put("setup_stage","synthetic_incoming_verified")
                val ready=now();started=true
                File(folder,"video.ready").writeText(JSONObject().put("elapsed_realtime_ms",ready).put("synthetic_only",true).toString())
                SystemClock.sleep(1_000)
                fun step(name:String,action:String,expected:String,mayScroll:Boolean=false){
                    val details=JSONObject().put("name",name);transitions.put(details)
                    frame(s,"$name-before.png")
                    val begin=now()
                    val method=click(action,mayScroll)
                    val release=now();details.put("dispatch_completed_elapsed_ms",release-begin)
                        .put("dispatch_method",method)
                    val timestamps=JSONArray();details.put("frame_ms_after_dispatch",timestamps)
                    var observed:Long?=null
                    for(t in listOf(0L,70L,150L,300L)){
                        sleepUntil(release+t)
                        val stamp=frame(s,"$name-${t}ms.png")
                        val visibleNow=visible{matches(it,expected)}!=null
                        if(visibleNow&&observed==null)observed=now()-release
                        timestamps.put(JSONObject().put("captured_elapsed_ms",stamp-release)
                            .put("current_state_visible_when_sampled",visibleNow))
                    }
                    awaitLabel(expected)
                    details.put("current_visible_elapsed_ms",observed?:now()-release).put("passed",true)
                    SystemClock.sleep(280)
                }
                step("incoming-active",tr("Answer","Ответить"),tr("Connected","Разговор"))
                step("hold",tr("Hold","Удержать"),tr("On hold","На удержании"))
                step("resume",tr("Resume","Возобновить"),tr("Connected","Разговор"))
                step("audio-open",tr("Audio","Звук"),tr("Audio output","Выход звука"))
                step("audio-close",tr("Close","Закрыть"),tr("Audio","Звук"))
                step("dtmf-open",tr("Keypad","Клавиши"),tr("Touch tones","Тональный набор"))
                click("2")
                step("dtmf-close",tr("Close","Закрыть"),tr("Audio","Звук"))
                click(context.getString(R.string.lab_test_badge))
                step("second-incoming",context.getString(R.string.lab_second_incoming),tr("Answer","Ответить"),mayScroll=true)
                step("second-active",tr("Answer","Ответить"),tr("Merge","Объединить"))
                step("merge-conference",tr("Merge","Объединить"),tr("Conference","Конференция"))
                step("conference-end",tr("End conference","Завершить конференцию"),context.getString(R.string.lab_event_ended))
                assertTrue(Session.stream.value.calls.isEmpty())
                proof.put("passed",true);SystemClock.sleep(800)
            }
        }finally{
            if(started)File(folder,"video.finished").writeText(JSONObject().put("elapsed_realtime_ms",now()).put("synthetic_only",true).toString())
            prefs.glassMode=oldGlass;DebugLabCode.setEnabled(context,oldCode)
            File(folder,"proof.json").writeText(proof.toString(2))
        }
    }
}
