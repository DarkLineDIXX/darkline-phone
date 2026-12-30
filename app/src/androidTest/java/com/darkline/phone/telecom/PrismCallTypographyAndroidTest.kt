// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.view.WindowManager
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.R
import com.darkline.phone.debug.DebugLabCode
import com.darkline.phone.media.MediaPreferences
import com.darkline.phone.ui.MainActivity
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs
import kotlin.math.pow

/** Real lab entry, actual drawn labels, fixed synthetic caller only. No call/SMS,
 * microphone, app permissions or physical readability claim. */
@RunWith(AndroidJUnit4::class)
class PrismCallTypographyAndroidTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val inst get()=InstrumentationRegistry.getInstrumentation()
    private val context get()=inst.targetContext
    private fun node(tag:String)=ui.onNodeWithTag(tag,useUnmergedTree=true)
    private fun has(tag:String)=ui.onAllNodesWithTag(tag,useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()
    private fun ratio(a:Int,b:Int):Double {
        fun c(v:Int):Double {val x=v/255.0;return if(x<=.04045)x/12.92 else ((x+.055)/1.055).pow(2.4)}
        fun l(v:Int)=.2126*c(Color.red(v))+.7152*c(Color.green(v))+.0722*c(Color.blue(v))
        val x=l(a);val y=l(b);return(maxOf(x,y)+.05)/(minOf(x,y)+.05)
    }
    private fun contrast(name:String,target:SemanticsNodeInteraction):JSONObject {
        target.assertIsDisplayed()
        val image=requireNotNull(target.captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888,false))
        try {
            val data=IntArray(image.width*image.height);image.getPixels(data,0,image.width,0,0,image.width,image.height)
            val background=data.asSequence().groupingBy{it}.eachCount().maxBy{it.value}.key
            val counts=data.asSequence().distinct().associateWith{ratio(background,it)}
            val high=data.count{(counts[it]?:1.0)>=4.5}
            val minInk=maxOf(8,minOf(64,data.size/500))
            return JSONObject().put("label",name).put("maximum_contrast",counts.values.maxOrNull()?:1.0)
                .put("ink_pixels_4_5",high).put("required_pixels",minInk).put("passes",high>=minInk)
        } finally {image.recycle()}
    }
    private fun shot(dir:File,name:String) {
        val frame=requireNotNull(inst.uiAutomation.takeScreenshot())
        try { File(dir,name).outputStream().use{assertTrue(frame.compress(Bitmap.CompressFormat.PNG,100,it))} }
        finally{frame.recycle()}
    }
    @Test fun actualCallLabelsRemainReadableAcrossThemes() {
        assertTrue(Build.HARDWARE in setOf("ranchu","goldfish"))
        assertTrue(Session.stream.value.calls.isEmpty())
        val c=context.resources.configuration
        // Reference viewport only here; the separate geometry suite covers all sizes/font scales.
        org.junit.Assume.assumeTrue(c.screenWidthDp in 375..425 && c.screenHeightDp>=800 && c.fontScale<=1.1f)
        val prefs=MediaPreferences(context);val previous=prefs.themeMode
        val oldLab=DebugLabCode.enabled(context)
        val dir=File(context.cacheDir,"prism-call-type-proof").apply{mkdirs()}
        val proof=JSONObject().put("emulator_only",true).put("physical_distance_unverified",true)
        val all=JSONArray();val failures=mutableListOf<String>()
        try {
            DebugLabCode.setEnabled(context,true)
            for(theme in listOf("light","dark","amoled")) {
                prefs.themeMode=theme
                val labels=JSONArray();all.put(JSONObject().put("theme",theme).put("labels",labels))
                val intent=Intent(context,MainActivity::class.java).setAction(Intent.ACTION_DIAL)
                    .setData(Uri.fromParts("tel","1",null))
                ActivityScenario.launch<MainActivity>(intent).use { scenario ->
                    ui.waitUntil(10_000L){has("dialpad_digit_2")}
                    for(digit in '2'..'9')ui.onNodeWithTag("dialpad_digit_$digit").performClick()
                    ui.onNodeWithText(context.getString(R.string.lab_seconds_short,3)).performScrollTo().performClick()
                    ui.onNodeWithTag("debug_lab_start").assertIsDisplayed().performClick()
                    ui.waitUntil(12_000L){has("call_answer")}
                    scenario.onActivity{assertEquals(0,it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)}
                    fun label(tag:String,target:SemanticsNodeInteraction=node(tag)){
                        val value=contrast(tag,target);labels.put(value)
                        if(!value.getBoolean("passes"))failures.add("$theme/$tag")
                    }
                    for(tag in listOf("prism_status_label","prism_sim_label","prism_number","prism_caller_detail"))label(tag)
                    shot(dir,"$theme-incoming.png")
                    ui.onNodeWithTag("call_answer").performClick()
                    ui.waitUntil(6_000L){has("call_timer")&&has("call_end")}
                    for(tag in listOf("call_timer","prism_status_label","prism_sim_label","prism_caller_detail",
                        "call_mute_label","call_keypad_label","call_audio_label","call_audio_subtitle","call_hold_label","call_add_label"))label(tag)
                    for(tag in listOf("call_mute","call_keypad","call_audio","call_hold","call_add","call_end")) {
                        val bounds=node(tag).fetchSemanticsNode().boundsInRoot
                        val density=context.resources.displayMetrics.density
                        assertTrue("$tag click area below 48dp",bounds.width/density>=48 && bounds.height/density>=48)
                    }
                    val end=node("call_end").fetchSemanticsNode().boundsInRoot.center
                    shot(dir,"$theme-active.png")
                    ui.onNodeWithTag("call_audio").performClick()
                    ui.waitUntil(5_000L){has("call_port_0")}
                    val routeLabels=ui.onAllNodesWithTag("prism_option_label",useUnmergedTree=true)
                    assertTrue(routeLabels.fetchSemanticsNodes().isNotEmpty())
                    for(i in routeLabels.fetchSemanticsNodes().indices)label("route_$i",routeLabels[i].performScrollTo())
                    shot(dir,"$theme-routes.png")
                    ui.onNodeWithTag("call_sheet_close").performClick()
                    val after=node("call_end").fetchSemanticsNode().boundsInRoot.center
                    val density=context.resources.displayMetrics.density
                    assertTrue("Hangup moved",abs(end.x-after.x)<=density+.5f && abs(end.y-after.y)<=density+.5f)
                    ui.onNodeWithTag("call_end").performClick()
                    ui.waitUntil(5_000L){has("debug_lab_outcome")}
                    assertTrue(Session.stream.value.calls.isEmpty())
                }
            }
        } finally {
            prefs.themeMode=previous;DebugLabCode.setEnabled(context,oldLab)
            proof.put("themes",all).put("failures",JSONArray(failures))
            File(dir,"proof.json").writeText(proof.toString(2))
        }
        assertTrue("Rendered labels below 4.5:1: "+failures.joinToString(),failures.isEmpty())
    }
}
