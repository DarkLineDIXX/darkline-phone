// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.debug

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.util.DisplayMetrics
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.R
import com.darkline.phone.media.MediaPreferences
import com.darkline.phone.telecom.Session
import com.darkline.phone.ui.MainActivity
import java.io.File
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Test-only harness. Actual MainActivity -> dialpad -> DebugLab. No replacement renderer. */
@RunWith(AndroidJUnit4::class)
class PrismPostGeometryAndroidTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val ctx get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val args get()=InstrumentationRegistry.getArguments()
    private val dir get()=File(ctx.cacheDir,"prism-post-evidence").apply{if(!exists())assertTrue(mkdir())}
    private val fixtureName="Алексей Примеров"
    private val controls=listOf("call_answer","call_decline","call_quiet","call_mute","call_keypad","call_audio",
        "call_hold","call_add","call_more","call_end","call_sheet_close","call_port_0","call_port_1",
        "call_port_2","call_port_3","call_lines","call_merge","call_merge_target_0","debug_lab_outcome",
        "debug_lab_reset","debug_lab_repeat","debug_lab_commands","prism_avatar","prism_name","prism_number",
        "prism_safe_area","prism_hero","prism_console","call_status","call_timer")
    private val violations=mutableListOf<String>()
    private var density=1f
    private var regular=false
    private var video=false
    private var theme="dark"
    private var caseName="unknown"
    private var captureMode="none"
    private val states=JSONArray()
    private val entryStages=JSONArray()
    private val rawRects=linkedMapOf<String,Map<String,Rect>>()
    private var backText=""
    private var labTitle=""
    private var locale=""
    private fun check(ok:Boolean,reason:String){if(!ok)violations+=reason}
    private fun rect(r:Rect)=JSONArray(listOf(r.left/density,r.top/density,r.right/density,r.bottom/density))
    private fun nodeList(tag:String)=ui.onAllNodesWithTag(tag,useUnmergedTree=true).fetchSemanticsNodes()
    private fun present(tag:String)=runCatching{nodeList(tag).isNotEmpty()}.getOrDefault(false)
    private fun waitTag(tag:String)=ui.waitUntil(12_000L){present(tag)}
    private fun shown(tag:String)=runCatching{ui.onNodeWithTag(tag,useUnmergedTree=true).assertIsDisplayed();true}.getOrDefault(false)
    private fun click(tag:String,scroll:Boolean=false){
        waitTag(tag)
        val node=ui.onNodeWithTag(tag)
        if(scroll&&!shown(tag))node.performScrollTo()
        node.assertIsDisplayed().performClick()
        if(video)Thread.sleep(350L)
    }
    private fun capture(state:String):Boolean=when(captureMode){
        "five"->state in listOf("C01","C02","C03","C04","C05")
        "pair"->state in listOf("C01","C02")
        else->false
    }
    private fun photo(tag:String,file:File){
        val cap=ui.onNodeWithTag(tag,useUnmergedTree=true).captureToImage().asAndroidBitmap()
        val bmp=if(cap.config==Bitmap.Config.HARDWARE)requireNotNull(cap.copy(Bitmap.Config.ARGB_8888,false)) else cap
        check(bmp.width>0&&bmp.height>0,"nonempty capture")
        file.outputStream().use{assertTrue(bmp.compress(Bitmap.CompressFormat.PNG,100,it))}
    }
    private fun overlap(a:Rect,b:Rect):Boolean=
        minOf(a.right,b.right)-maxOf(a.left,b.left)>density &&
            minOf(a.bottom,b.bottom)-maxOf(a.top,b.top)>density
    private fun centered(a:Rect,b:Rect)=abs(a.center.x-b.center.x)<=density+0.5f&&abs(a.center.y-b.center.y)<=density+0.5f
    private fun frameData(frame:ActivityScenario<MainActivity>):JSONObject{
        val out=JSONObject()
        frame.onActivity{ a->
            density=a.resources.displayMetrics.density
            val w:Int;val h:Int
            if(Build.VERSION.SDK_INT>=30){
                val bounds=a.windowManager.currentWindowMetrics.bounds;w=bounds.width();h=bounds.height()
            }else{
                @Suppress("DEPRECATION") val metrics=DisplayMetrics().also{a.windowManager.defaultDisplay.getRealMetrics(it)}
                w=metrics.widthPixels;h=metrics.heightPixels
            }
            val ins=ViewCompat.getRootWindowInsets(a.window.decorView)
            val sb=ins?.getInsets(WindowInsetsCompat.Type.statusBars())
            val nb=ins?.getInsets(WindowInsetsCompat.Type.navigationBars())
            locale=a.resources.configuration.locales[0].toLanguageTag()
            out.put("window_px",JSONArray(listOf(w,h)))
            out.put("window_dp",JSONArray(listOf(w/density,h/density)))
            out.put("density",density.toDouble())
            out.put("font_scale",a.resources.configuration.fontScale.toDouble())
            out.put("locale",locale)
            out.put("status_insets_dp",JSONArray(listOf((sb?.left?:0)/density,(sb?.top?:0)/density,(sb?.right?:0)/density,(sb?.bottom?:0)/density)))
            out.put("navigation_insets_dp",JSONArray(listOf((nb?.left?:0)/density,(nb?.top?:0)/density,(nb?.right?:0)/density,(nb?.bottom?:0)/density)))
            regular=w/density>=393f&&h/density>=800f&&a.resources.configuration.fontScale<=1.01f
            val targetWidth=args.getString("prism_width")?.toFloatOrNull()?:0f
            val targetHeight=args.getString("prism_height")?.toFloatOrNull()?:0f
            val targetFont=args.getString("prism_font")?.toFloatOrNull()?:0f
            check(abs(w/density-targetWidth)<=1f&&abs(h/density-targetHeight)<=1f,
                "actual window differs from requested dp")
            check(abs(a.resources.configuration.fontScale-targetFont)<=0.02f,"actual font scale differs from request")
        }
        return out
    }
    private fun observe(frame:ActivityScenario<MainActivity>,state:String,snapshot:Boolean=true){
        val info=frameData(frame)
        val root=ui.onNodeWithTag("debug_lab_root",useUnmergedTree=true).fetchSemanticsNode()
        info.put("root_bounds_dp",rect(root.boundsInRoot))
        info.put("root_window_dp",rect(root.boundsInWindow))
        info.put("theme",theme).put("case",caseName).put("state",state)
        val actual=linkedMapOf<String,Rect>()
        val tags=JSONObject()
        val visible=JSONObject()
        for(tag in controls){
            val ns=nodeList(tag)
            tags.put(tag,JSONArray(ns.map{rect(it.boundsInRoot)}))
            visible.put(tag,shown(tag))
            if(ns.size==1&&shown(tag))actual[tag]=ns.single().boundsInRoot
        }
        rawRects[state]=actual
        info.put("tags_dp",tags).put("displayed",visible)
        info.put("back_label_count",ui.onAllNodesWithText(backText,useUnmergedTree=true).fetchSemanticsNodes().size)
        info.put("wide_lab_header_count",ui.onAllNodesWithText(labTitle,useUnmergedTree=true).fetchSemanticsNodes().size)
        val mainTags=when(state){"C01"->listOf("call_answer","call_decline");"C05"->listOf("debug_lab_outcome","debug_lab_reset","debug_lab_repeat");else->listOf("call_end")}
        if(state in listOf("C01","C02","C03","C04","C05","KEYPAD","RESUME")){
            mainTags.forEach{tag->
                val r=actual[tag]
                check(r!=null,"$state $tag absent/clipped")
                if(r!=null&&tag!="debug_lab_outcome"){
                    check(r.width/density>=47.75f&&r.height/density>=47.75f,"$state $tag touch bounds <48dp")
                    val bottom=info.getJSONArray("navigation_insets_dp").getDouble(3).toFloat()*density
                    val status=info.getJSONArray("status_insets_dp").getDouble(1).toFloat()*density
                    val windowY=root.boundsInWindow.top+r.top-root.boundsInRoot.top
                    check(windowY>=status-0.5f,"$state $tag overlaps status bar")
                    check(windowY+r.height<=root.boundsInWindow.bottom-bottom+0.5f,"$state $tag overlaps navigation")
                }
            }
        }
        if(state!="C05"){
            check(info.getInt("wide_lab_header_count")==0,"$state wide lab header remains during run")
            val lab=actual["debug_lab_commands"]
            check(lab!=null,"$state TEST command absent")
            if(lab!=null){
                val status=info.getJSONArray("status_insets_dp").getDouble(1).toFloat()*density
                val absTop=root.boundsInWindow.top+lab.top-root.boundsInRoot.top
                check(absTop>=status-0.5f,"$state TEST command overlaps status bar")
                check(lab.height/density>=47.75f&&lab.width/density>=47.75f,"$state TEST touch bounds <48dp")
            }
            val a=actual["prism_avatar"];val n=actual["prism_name"];val num=actual["prism_number"]
            if(a!=null){
                val center=(root.boundsInWindow.top+a.center.y-root.boundsInRoot.top)/density
                info.put("avatar_center_y_window_dp",center.toDouble())
                if(Build.VERSION.SDK_INT>=30 && regular &&
                    args.getString("prism_width")=="393" && args.getString("prism_height")=="886"){
                    val target=if(state=="C01")267f else 200f
                    info.put("avatar_target_center_y_dp",target.toDouble())
                    check(abs(center-target)<=12.01f,"$state avatar window center $center dp outside $target ±12dp")
                }
            }

            if(state in listOf("C01","C02","C03","C04","RESUME")){
                check(n!=null,"$state name absent")
                if(regular)check(a!=null,"$state standard size missing avatar")
                if(a!=null&&n!=null){
                    val gap=(n.top-a.bottom)/density
                    info.put("avatar_bottom_to_name_top_dp",gap.toDouble())
                    check(gap>=11.75f,"$state avatar gap $gap dp")
                    if(regular)check(gap<=32.25f,"$state standard avatar gap exceeds 32dp: $gap")
                }
                if(n!=null&&num!=null)check(!overlap(n,num),"$state name overlaps number")
                if(n!=null&&regular){
                    val layout=mutableListOf<TextLayoutResult>()
                    val got=runCatching{
                       ui.onNodeWithTag("prism_name",useUnmergedTree=true).performSemanticsAction(SemanticsActions.GetTextLayoutResult){action->action(layout)}
                    }.isSuccess&&layout.isNotEmpty()
                    info.put("name_layout_measured",got)
                    if(got){
                        val ellipsized=layout.any{r->(0 until r.lineCount).any{r.isLineEllipsized(it)}}
                        val exactVisible=layout.all{r->r.lineCount in 1..2 &&
                            r.layoutInput.text.text==fixtureName &&
                            r.getLineEnd(r.lineCount-1,visibleEnd=true)==fixtureName.length}
                        info.put("name_visual_overflow_raw",layout.any{it.hasVisualOverflow})
                        info.put("name_ellipsized",ellipsized)
                        info.put("name_exact_visible_line_end",exactVisible)
                        check(!ellipsized&&exactVisible,"$state standard exact identity truncated")
                    }else check(false,"$state standard name layout unavailable")
                }
            }
        }else{
            check(info.getInt("back_label_count")==1,"C05 duplicate or missing back label")
            check(info.getInt("wide_lab_header_count")==0,"C05 wide header remains")
        }
        val name=actual["prism_name"]
        if(name!=null)mainTags.mapNotNull(actual::get).forEach{check(!overlap(name,it),"$state name overlaps primary control")}
        if(state=="C01"&&actual["call_answer"]!=null&&actual["call_decline"]!=null)
            check(!overlap(actual.getValue("call_answer"),actual.getValue("call_decline")),"C01 answer/decline intersect")
        states.put(info)
        if(snapshot&&capture(state))photo("debug_lab_root",File(dir,"$state.png"))
    }

    private fun entryEvidence(frame:ActivityScenario<MainActivity>,stage:String){
        val x=JSONObject().put("stage",stage).put("preview",present("debug_lab_preview"))
            .put("answer",present("call_answer")).put("start",present("debug_lab_start"))
            .put("availability",Session.stream.value.availability.toString())
            .put("call_count",Session.stream.value.calls.size)
            .put("unavailable_label",runCatching{
                ui.onAllNodesWithText(ctx.getString(R.string.lab_phone_state_unknown)).fetchSemanticsNodes().isNotEmpty()
            }.getOrDefault(false))
        runCatching{frame.onActivity{a->
            x.put("activity_focused",a.hasWindowFocus())
            x.put("ime_visible",ViewCompat.getRootWindowInsets(a.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime())==true)
            x.put("phone_idle",DebugAlertPolicy.realIdle(a))
            x.put("activity_lifecycle",a.lifecycle.currentState.name)
            x.put("locale",a.resources.configuration.locales[0].toLanguageTag())
        }}
        entryStages.put(x)
    }
    private fun startLab(frame:ActivityScenario<MainActivity>){
        entryEvidence(frame,"dialer_open")
        waitTag("dialpad_digit_2")
        for(digit in '2'..'9')ui.onNodeWithTag("dialpad_digit_$digit").performClick()
        waitTag("debug_lab_root")
        var initialName=""
        frame.onActivity{a->
            initialName=a.getString(R.string.lab_default_name)
            labTitle=a.getString(R.string.lab_title)
            backText=if(a.resources.configuration.locales[0].language=="ru")a.getString(R.string.lab_back_to_config) else "Back to setup"
        }
        try{
            if(initialName!=fixtureName)ui.onNode(hasText(initialName) and hasSetTextAction()).performScrollTo().performTextReplacement(fixtureName)
            // User-facing exact 3s delay, not a renderer shortcut. Preserve it; explicitly verify
            // actual input after editing synthetic identity and before clicking Start.
            val delay=ui.onNodeWithTag("debug_lab_delay_exact",useUnmergedTree=true)
            delay.performScrollTo()
            val actual=delay.fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text
            if(actual!="3")delay.performTextReplacement("3")
            assertEquals("Exact foreground three-second timer","3",delay.fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text)
            var ime=false
            frame.onActivity{a->ime=ViewCompat.getRootWindowInsets(a.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime())==true}
            if(ime)InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            for(switch in listOf("debug_lab_sound","debug_lab_vibration")){
                waitTag(switch);ui.onNodeWithTag(switch).performScrollTo().performClick()
            }
            val start=ui.onNodeWithTag("debug_lab_start")
            start.performScrollTo().assertIsEnabled().assertIsDisplayed()
            ui.waitForIdle()
            entryEvidence(frame,"before_start")
            start.performTouchInput{click()}
            ui.waitForIdle()
            entryEvidence(frame,"after_start")
            waitTag("debug_lab_preview");entryEvidence(frame,"preview_observed")
            waitTag("call_answer");entryEvidence(frame,"answer_observed")
        }catch(e:Throwable){
            entryEvidence(frame,"entry_failed")
            runCatching{photo("debug_lab_root",File(dir,"entry-failure.png"))}
            throw e
        }
    }
    private fun launchFixture()=ActivityScenario.launch<MainActivity>(
        Intent(ctx,MainActivity::class.java).setAction(Intent.ACTION_DIAL).setData(Uri.fromParts("tel","1",null)))
    private fun verifyAnchors(){
        val active=rawRects["C02"]?:return
        for(state in listOf("C03","KEYPAD","C04","RESUME")){
            val b=rawRects[state]?.get("call_end")
            val a=active["call_end"]
            if(a!=null&&b!=null)check(centered(a,b),"$state end center moved >1dp")
        }
        // Compact secondary panels may scroll; compare only fixed primary dock there.
        if(regular){
            active["prism_name"]?.let{a->rawRects["C03"]?.get("prism_name")?.let{b->check(centered(a,b),"C03 caller identity moved >1dp")}}
            for(state in listOf("C04","RESUME")){
                for(tag in listOf("call_mute","call_audio","call_hold","call_add","call_keypad")){
                    val a=active[tag];val b=rawRects[state]?.get(tag)
                    if(a!=null)check(b!=null&&centered(a,b),"$state $tag moved or disappeared")
                }
            }
        }
    }
    private fun closeSheet(){click("call_sheet_close",true)}
    private fun extended(frame:ActivityScenario<MainActivity>){
        fun shot(id:String)=photo("debug_lab_root",File(dir,"$id.png"))
        click("debug_lab_repeat")
        waitTag("call_answer");shot("X01-repeat-ring");click("call_answer");shot("X02-answer")
        click("call_audio",true);shot("X03-audio");closeSheet()
        click("call_keypad",true);shot("X04-keypad");closeSheet()
        click("call_hold",true);shot("X05-hold");click("call_hold",true);shot("X06-resume")
        click("debug_lab_commands")
        click("debug_lab_second",true)
        waitTag("call_answer");shot("X07-second-ring")
        click("call_answer");waitTag("call_end");shot("X08-two-lines")
        if(present("call_merge")){click("call_merge",true);if(present("call_merge_target_0"))click("call_merge_target_0",true);shot("X09-merge")}
        else if(present("call_lines")){click("call_lines",true);shot("X09-lines");closeSheet()}
        click("call_end",true)
        if(present("call_end"))click("call_end",true)
        waitTag("debug_lab_outcome");shot("X10-result")
        click("debug_lab_repeat");waitTag("call_answer");shot("X11-repeat")
    }

    @Test fun fiveStateGeometry(){
        assertTrue("Disposable emulator",Build.HARDWARE in setOf("ranchu","goldfish"))
        assertTrue(Session.stream.value.calls.isEmpty())
        theme=args.getString("prism_theme","dark");caseName=args.getString("prism_case","unknown")
        captureMode=args.getString("prism_capture","none")
        video=args.getString("prism_video")=="1"
        val prefs=MediaPreferences(ctx);val oldTheme=prefs.themeMode;val oldPalette=prefs.paletteMode
        val report=JSONObject().put("schema","darkline-prism-post-v1").put("case",caseName).put("theme",theme)
            .put("api",Build.VERSION.SDK_INT).put("synthetic_only",true).put("physical_verified",false)
            .put("actual_real_calls",false).put("font_note","emulator default font, XOS font unavailable")
        try{
            prefs.themeMode=theme;prefs.paletteMode=args.getString("prism_palette","system")
            launchFixture().use{frame->
                startLab(frame)
                if(video){File(dir,"video.ready").writeText("synthetic lab only");Thread.sleep(1800L)}
                observe(frame,"C01")
                click("call_answer")
                observe(frame,"C02")
                click("call_audio",true);waitTag("call_port_0")
                observe(frame,"C03")
                closeSheet()
                click("call_keypad",true)
                observe(frame,"KEYPAD",false)
                closeSheet()
                click("call_hold",true)
                observe(frame,"C04")
                ui.onNodeWithTag("call_keypad").assertIsNotEnabled()
                click("call_hold",true)
                ui.onNodeWithTag("call_keypad").assertIsEnabled()
                observe(frame,"RESUME",false)
                click("call_end",true);waitTag("debug_lab_outcome")
                observe(frame,"C05")
                verifyAnchors()
                if(video){extended(frame);File(dir,"video.finished").writeText("synthetic sequence complete");Thread.sleep(1800L)}
                check(Session.stream.value.calls.isEmpty(),"simulation must never create Telecom call")
            }
        }finally{
            report.put("states",states).put("violations",JSONArray(violations)).put("entry_stages",entryStages)
            File(dir,"bounds.json").writeText(report.toString(2))
            prefs.themeMode=oldTheme;prefs.paletteMode=oldPalette
        }
        assertTrue(violations.joinToString("; "),violations.isEmpty())
    }

}
