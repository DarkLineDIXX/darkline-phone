// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.debug.DebugLabCode
import com.darkline.phone.media.MediaPreferences
import com.darkline.phone.ui.MainActivity
import com.darkline.phone.R
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Actual DebugLab entry, commands and shared renderer. No fixture calls reach Telecom.
 * Stepped screen captures use a controlled animation clock, native pointer events and
 * real committed pixels. A separate no-ComposeRule test supplies real-time video. */
@RunWith(AndroidJUnit4::class)
class PrismCallMotionAndroidTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val inst get()=InstrumentationRegistry.getInstrumentation()
    private val context get()=inst.targetContext
    private fun tag(id:String)=ui.onNodeWithTag(id,useUnmergedTree=true)
    private fun has(id:String)=ui.onAllNodesWithTag(id,useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()
    private fun ready(id:String){ui.waitUntil(10_000L){has(id)};tag(id).assertIsDisplayed()}
    private fun screenshot(s:ActivityScenario<MainActivity>,file:File):Bitmap{
        val done=CountDownLatch(1)
        s.onActivity{a->
            check(a.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0)
            val root=a.window.decorView
            if(Build.VERSION.SDK_INT>=29&&root.isHardwareAccelerated){
                root.viewTreeObserver.registerFrameCommitCallback{done.countDown()};root.invalidate()
            }else root.postOnAnimation{root.postOnAnimation{done.countDown()}}
        }
        assertTrue("Actual frame not committed",done.await(7,TimeUnit.SECONDS))
        SystemClock.sleep(120)
        return requireNotNull(inst.uiAutomation.takeScreenshot()).also{image->
            file.outputStream().use{assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,it))}
        }
    }
    private fun screenBounds(s:ActivityScenario<MainActivity>,id:String):Rect{
        val b=tag(id).fetchSemanticsNode().boundsInWindow
        val xy=IntArray(2);s.onActivity{it.window.decorView.getLocationOnScreen(xy)}
        return Rect(b.left+xy[0],b.top+xy[1],b.right+xy[0],b.bottom+xy[1])
    }
    /** A Dialog has its own native window origin. Never translate a dialog's
     * local Compose coordinates using the Activity decor's origin. */
    private fun dialogBounds(label:String):Rect{
        val root=requireNotNull(inst.uiAutomation.rootInActiveWindow)
        assertEquals(context.packageName,root.packageName?.toString())
        val queue=ArrayDeque<AccessibilityNodeInfo>();queue.add(root)
        while(queue.isNotEmpty()){
            val item=queue.removeFirst()
            if(item.isVisibleToUser&&item.isEnabled&&listOfNotNull(item.text?.toString(),item.contentDescription?.toString()).any{it.trim()==label}){
                val rect=android.graphics.Rect().also(item::getBoundsInScreen)
                assertTrue("Actual dialog target has no onscreen area",!rect.isEmpty)
                return Rect(rect.left.toFloat(),rect.top.toFloat(),rect.right.toFloat(),rect.bottom.toFloat())
            }
            for(i in 0 until item.childCount)item.getChild(i)?.let(queue::addLast)
        }
        error("Synthetic dialog action has no native screen bounds")
    }
    private fun difference(a:Bitmap,b:Bitmap,r:Rect,excluded:List<Rect> = emptyList()):Double{
        var sum=0.0;var n=0
        fun luminance(p:Int)=.2126*Color.red(p)+.7152*Color.green(p)+.0722*Color.blue(p)
        val l=r.left.toInt().coerceIn(0,a.width-1);val rr=r.right.toInt().coerceIn(l+1,a.width)
        val t=r.top.toInt().coerceIn(0,a.height-1);val bb=r.bottom.toInt().coerceIn(t+1,a.height)
        for(y in t until bb step 4) for(x in l until rr step 4){
            if(excluded.any{x.toFloat()>=it.left&&x.toFloat()<it.right&&y.toFloat()>=it.top&&y.toFloat()<it.bottom})continue
            sum+=abs(luminance(a.getPixel(x,y))-luminance(b.getPixel(x,y)));n++
        }
        return sum/n.coerceAtLeast(1)
    }
    @Test fun nativeActionsRevealEverySceneWithoutMovingControls() {
        assumeTrue(Build.HARDWARE in setOf("ranchu","goldfish"))
        assertTrue(Session.stream.value.calls.isEmpty())
        val prefs=MediaPreferences(context);val oldGlass=prefs.glassMode
        val oldCode=DebugLabCode.enabled(context)
        val mode=InstrumentationRegistry.getArguments().getString("prism_motion_mode")?: "auto"
        val requireMotion=InstrumentationRegistry.getArguments().getString("prism_motion_expect_enabled")?.toBooleanStrictOrNull()?: (mode=="auto")
        val input=InstrumentationRegistry.getArguments().getString("prism_motion_input")?: "pointer"
        require(input in setOf("pointer","semantic"))
        val dir=File(context.cacheDir,"prism-scene-motion").apply{mkdirs()}
        val proof=JSONObject().put("mode",mode).put("motion_expected",requireMotion)
            .put("actual_native_pointer",input=="pointer").put("input",input)
            .put("system_animator_duration_scale",android.provider.Settings.Global.getFloat(context.contentResolver,android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,1f).toDouble())
            .put("system_animators_enabled",android.animation.ValueAnimator.areAnimatorsEnabled())
            .put("effective_system_motion_allowed",android.animation.ValueAnimator.areAnimatorsEnabled() &&
                android.provider.Settings.Global.getFloat(context.contentResolver,android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,1f)>0f)
            .put("controlled_animation_clock",true).put("synthetic_only",true)
        val rows=JSONArray();proof.put("transitions",rows)
        try{
            prefs.glassMode=mode;DebugLabCode.setEnabled(context,true)
            ActivityScenario.launch<MainActivity>(Intent(context,MainActivity::class.java)
                .setAction(Intent.ACTION_DIAL).setData(Uri.fromParts("tel","1",null))).use{s->
                ready("dialpad_digit_2")
                for(d in '2'..'9')tag("dialpad_digit_$d").performClick()
                ready("debug_lab_root")
                tag("debug_lab_sound").performScrollTo().assertIsOn().performClick()
                tag("debug_lab_vibration").performScrollTo().assertIsOn().performClick()
                tag("debug_lab_start").performScrollTo().performClick()
                ready("call_answer");ui.waitForIdle()
                File(dir,"video.ready").writeText("synthetic stepped compositor evidence\n")
                SystemClock.sleep(700)
                fun transition(name:String, action:String, expected:String, pinned:Boolean=false, forbidden:String?=null,
                    expectedLabel:Pair<String,String>?=null, ended:Boolean=false, dialogLabel:String?=null){
                    ui.mainClock.autoAdvance=true
                    ui.waitForIdle()
                    val beforeEnd=if(pinned)tag("call_end").fetchSemanticsNode().boundsInRoot.center else null
                    val beforeApp=if(has("prism_safe_area"))screenBounds(s,"prism_safe_area") else null
                    tag(action).assertIsDisplayed().assertIsEnabled()
                    val actionBounds=if(dialogLabel!=null)dialogBounds(dialogLabel) else screenBounds(s,action)
                    val point=actionBounds.center
                    screenshot(s,File(dir,"$name-before.png")).recycle()
                    val frames=mutableListOf<Pair<Long,Bitmap>>()
                    val times=JSONArray()
                    val record=JSONObject().put("state",name).put("frame_times",times)
                        .put("target_coordinates",if(dialogLabel!=null)"dialog_accessibility_screen" else "activity_window_screen")
                    rows.put(record)
                    try{
                        ui.mainClock.autoAdvance=false
                        val down=SystemClock.uptimeMillis()
                        fun event(action:Int){
                            val motion=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,point.x,point.y,0)
                            try{motion.source=InputDevice.SOURCE_TOUCHSCREEN
                                assertTrue(inst.uiAutomation.injectInputEvent(motion,true))
                            }finally{motion.recycle()}
                        }
                        if(input=="pointer"){event(MotionEvent.ACTION_DOWN);event(MotionEvent.ACTION_UP)}
                        else tag(action).performClick()
                        var elapsed=0L
                        for(step in listOf(32L,48L,64L,80L)){
                            ui.mainClock.advanceTimeBy(step);elapsed+=step
                            val file=File(dir,"$name-$elapsed.png")
                            frames+=elapsed to screenshot(s,file)
                            times.put(JSONObject().put("controlled_ms",elapsed)
                                .put("elapsed_realtime_ms",SystemClock.uptimeMillis()-down))
                            if(elapsed==32L){
                                record.put("new_state_present_at_32ms",has(expected))
                                assertTrue("New current state delayed: $name",has(expected))
                                tag(expected).assertIsDisplayed()
                                expectedLabel?.let{(id,label)->tag(id).assertTextEquals(label)}
                                if(forbidden!=null)assertFalse("Old state action retained: $name",has(forbidden))
                            }
                        }
                    }finally{ui.mainClock.autoAdvance=true}
                    ready(expected);ui.waitForIdle()
                    expectedLabel?.let{(id,label)->tag(id).assertTextEquals(label)}
                    val settled=screenshot(s,File(dir,"$name-settled.png"))
                    try{
                        val region=screenBounds(s,if(ended)"prism_ended_icon" else "prism_console")
                        // Exclude external pixels and timer/header; compare present state
                        // optical face and body only, never an unrelated caller frame.
                        val roi=if(ended)region else Rect(region.left+region.width*.08f,region.top+region.height*.16f,
                            region.right-region.width*.08f,region.bottom-region.height*.20f)
                        val values=frames.map{(ms,bitmap)->ms to difference(bitmap,settled,roi)}
                        record.put("intermediate_delta",JSONArray(values.map{(ms,delta)->
                            JSONObject().put("controlled_ms",ms).put("luma_delta_to_settled",delta)}))
                        if(requireMotion){
                            assertTrue("No current-state motion captured: $name",values.any{it.first<200L&&it.second>.15})
                            assertTrue("No convergence: $name",values.last().second<values.maxOf{it.second})
                        }else{
                            // Both physical and semantic activation of Material may
                            // produce the same standard focus/press indication on the
                            // clicked target (actual R2 captures prove identical bounds).
                            // Verify the WHOLE current app scene outside that exact rect;
                            // when OS animator scale is zero, include the target as well.
                            val whole=if(has("prism_safe_area"))screenBounds(s,"prism_safe_area")
                                else beforeApp?:Rect(0f,0f,settled.width.toFloat(),settled.height.toFloat())
                            val timerMask=listOf("call_timer","call_secondary_0_timer","call_line_sheet_0_timer",
                                "call_line_sheet_1_timer").filter(::has).map{screenBounds(s,it)}
                            val systemReduced=proof.getDouble("system_animator_duration_scale")==0.0
                            val exclude=timerMask+if(systemReduced)emptyList() else listOf(actionBounds)
                            record.put("standard_feedback_target_excluded",!systemReduced)
                                .put("system_reduced_full_scene",systemReduced)
                            val snap=frames.map{(ms,bitmap)->
                                val scene=difference(bitmap,settled,whole,exclude)
                                // A former Close target can overlap the NEW live timer after the panel closes.
                                // The same exact current timer glyph exclusion applies to both metrics.
                                val target=difference(bitmap,settled,actionBounds,timerMask)
                                JSONObject().put("controlled_ms",ms).put("scene_delta_outside_native_target",scene)
                                    .put("clicked_target_delta",target)
                            }
                            record.put("reduced_motion_measurements",JSONArray(snap))
                            assertTrue("Reduced motion did not snap throughout current scene: $name",
                                snap.all{it.getDouble("scene_delta_outside_native_target")<.15 &&
                                    (!systemReduced || it.getDouble("clicked_target_delta")<.15)})
                        }
                        val afterEnd=if(pinned)tag("call_end").fetchSemanticsNode().boundsInRoot.center else null
                        val density=context.resources.displayMetrics.density
                        if(beforeEnd!=null&&afterEnd!=null){
                            record.put("end_dx_dp",(afterEnd.x-beforeEnd.x)/density)
                                .put("end_dy_dp",(afterEnd.y-beforeEnd.y)/density)
                            assertTrue("Pinned command moved: $name",abs(afterEnd.x-beforeEnd.x)<=density&&abs(afterEnd.y-beforeEnd.y)<=density)
                        }
                        if(forbidden!=null)assertFalse("Outgoing action still present: $name",has(forbidden))
                        record.put("passed",true)
                    }finally{frames.forEach{it.second.recycle()};settled.recycle()}
                }
                val ru=context.resources.configuration.locales[0].language=="ru"
                fun tr(en:String,russian:String)=if(ru)russian else en
                transition("incoming-active","call_answer","call_end",forbidden="call_answer")
                transition("hold","call_hold","call_hold",pinned=true,expectedLabel="call_hold_label" to tr("Resume","Возобновить"))
                transition("resume","call_hold","call_hold",pinned=true,expectedLabel="call_hold_label" to tr("Hold","Удержать"))
                transition("audio-open","call_audio","call_port_0",pinned=true,forbidden="call_audio")
                transition("audio-close","call_sheet_close","call_audio",pinned=true,forbidden="call_port_0")
                transition("dtmf-open","call_keypad","call_sheet_close",pinned=true,forbidden="call_audio")
                ui.onNodeWithText("2",useUnmergedTree=true).assertIsDisplayed().performClick()
                transition("dtmf-close","call_sheet_close","call_audio",pinned=true)
                tag("debug_lab_commands").performClick()
                tag("debug_lab_second").performScrollTo()
                transition("second-incoming","debug_lab_second","call_answer",forbidden="call_end",
                    dialogLabel=context.getString(R.string.lab_second_incoming))
                transition("second-active","call_answer","call_merge",forbidden="call_answer")
                transition("merge-conference","call_merge","call_more",pinned=true,forbidden="call_merge")
                transition("conference-end","call_end","debug_lab_outcome",forbidden="call_end",ended=true)
                assertTrue(Session.stream.value.calls.isEmpty())
                proof.put("passed",true)
                SystemClock.sleep(500)
            }
        }finally{
            prefs.glassMode=oldGlass;DebugLabCode.setEnabled(context,oldCode)
            File(dir,"video.finished").writeText("finished\n")
            File(dir,"proof.json").writeText(proof.toString(2))
        }
    }
}
