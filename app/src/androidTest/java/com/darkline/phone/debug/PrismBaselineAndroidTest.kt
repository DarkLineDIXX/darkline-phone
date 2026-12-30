// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.debug

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.R
import com.darkline.phone.media.MediaPreferences
import com.darkline.phone.telecom.Session
import com.darkline.phone.ui.MainActivity
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Baseline observation, intentionally does NOT assert the defects are fixed.
 * Uses production MainActivity -> dialpad -> DebugLab, no replacement renderer,
 * no real call, no data providers populated, no SMS and no screen of another app.
 */
@RunWith(AndroidJUnit4::class)
class PrismBaselineAndroidTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder get() = File(ctx.cacheDir, "prism-baseline-evidence").apply { if (!exists()) assertTrue(mkdir()) }
    private val controls = listOf("call_answer", "call_decline", "call_mute", "call_keypad", "call_audio",
        "call_hold", "call_add", "call_more", "call_end", "call_sheet_close",
        "call_port_0", "call_port_1", "call_port_2", "call_port_3",
        "debug_lab_outcome", "debug_lab_reset", "debug_lab_commands")
    private fun rect(r: Rect, scale: Float) = JSONArray(listOf(r.left/scale,r.top/scale,r.right/scale,r.bottom/scale))
    private fun waitTag(tag: String) {
        ui.waitUntil(12_000L) { ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun evidence(frame: ActivityScenario<MainActivity>, theme:String, state:String, expectedName:String,
                         outcomeText:String, backText:String, labTitle:String): JSONObject {
        val out = JSONObject()
        var density = 1f
        frame.onActivity { a ->
            density = a.resources.displayMetrics.density
            val win = a.windowManager.currentWindowMetrics.bounds
            val i = ViewCompat.getRootWindowInsets(a.window.decorView)
            val s = i?.getInsets(WindowInsetsCompat.Type.statusBars())
            val n = i?.getInsets(WindowInsetsCompat.Type.navigationBars())
            out.put("window_px",JSONArray(listOf(win.width(),win.height())))
            out.put("density",density.toDouble())
            out.put("window_dp",JSONArray(listOf(win.width()/density,win.height()/density)))
            out.put("status_insets_dp",JSONArray(listOf((s?.left?:0)/density,(s?.top?:0)/density,(s?.right?:0)/density,(s?.bottom?:0)/density)))
            out.put("navigation_insets_dp",JSONArray(listOf((n?.left?:0)/density,(n?.top?:0)/density,(n?.right?:0)/density,(n?.bottom?:0)/density)))
            out.put("font_scale",a.resources.configuration.fontScale.toDouble())
            out.put("locale",a.resources.configuration.locales[0].toLanguageTag())
        }
        val root = ui.onNodeWithTag("debug_lab_root")
        root.assertIsDisplayed()
        val rootSem = root.fetchSemanticsNode()
        out.put("root_bounds_dp",rect(rootSem.boundsInRoot,density))
        out.put("root_window_dp",rect(rootSem.boundsInWindow,density))
        val tags = JSONObject()
        for (tag in controls) {
            val nodes = ui.onAllNodesWithTag(tag,useUnmergedTree=true).fetchSemanticsNodes()
            tags.put(tag,JSONArray(nodes.map { rect(it.boundsInRoot,density) }))
        }
        out.put("tags_dp",tags)
        val txt=JSONObject()
        val names=mapOf("name" to expectedName,"initials" to "АП","lab_header" to labTitle,
            "back_label" to backText,"end_label" to outcomeText)
        for ((key,value) in names) {
            if (value.isEmpty()) continue
            val nodes = ui.onAllNodesWithText(value,useUnmergedTree=true).fetchSemanticsNodes()
            txt.put(key,JSONArray(nodes.map{ rect(it.boundsInRoot,density) }))
        }
        out.put("text_bounds_dp",txt)
        // The existing Surface is not tagged. Its actual label is centered by production Box;
        // record that label independently, and the known base-circle size for a projected bound.
        val initials = ui.onAllNodesWithText("АП",useUnmergedTree=true).fetchSemanticsNodes().firstOrNull()
        val name = ui.onAllNodesWithText(expectedName,useUnmergedTree=true).fetchSemanticsNodes().firstOrNull()
        if (initials != null && name != null && state != "C05") {
            val radius = if(state=="C01")56f else 48f
            val center=initials.boundsInRoot.center
            out.put("avatar_circle_projected_dp",JSONArray(listOf(center.x/density-radius,center.y/density-radius,
                center.x/density+radius,center.y/density+radius)))
            out.put("avatar_projected_bottom_to_name_top_dp",(name.boundsInRoot.top/density-center.y/density-radius).toDouble())
        }
        out.put("theme_requested",theme)
        out.put("state",state)
        val capture=root.captureToImage().asAndroidBitmap()
        val bitmap=if(capture.config==Bitmap.Config.HARDWARE)requireNotNull(capture.copy(Bitmap.Config.ARGB_8888,false)) else capture
        assertTrue("Actual synthetic Compose surface",bitmap.width>=280 && bitmap.height>=450)
        val samples=mutableSetOf<Int>()
        for (x in 0 until bitmap.width step maxOf(1,bitmap.width/24))
            for (y in 0 until bitmap.height step maxOf(1,bitmap.height/40)) samples+=bitmap.getPixel(x,y)
        out.put("sampled_distinct_colors",samples.size)
        out.put("capture_px",JSONArray(listOf(bitmap.width,bitmap.height)))
        File(folder,"${theme}-${state}.png").outputStream().use{assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}
        return out
    }

    @Test fun actualDebugLabFiveStates() {
        assertTrue("Disposable emulator only", Build.HARDWARE in setOf("ranchu","goldfish"))
        assertTrue("No pre-existing call",Session.stream.value.calls.isEmpty())
        val prefs=MediaPreferences(ctx)
        val oldTheme=prefs.themeMode; val oldPalette=prefs.paletteMode
        val report = JSONObject().put("schema","darkline-prism-baseline-v1")
            .put("api",Build.VERSION.SDK_INT).put("emulator",true).put("physical_verified",false)
            .put("synthetic_only",true).put("actual_telecom_calls",false)
            .put("font_note","Emulator default font; proprietary Infinix/XOS user font unavailable")
        val all=JSONArray()
        val fixtureName="Алексей Примеров"
        try {
            for(theme in listOf("dark","amoled")) {
                prefs.themeMode=theme; prefs.paletteMode="system"
                val intent=Intent(ctx,MainActivity::class.java).setAction(Intent.ACTION_DIAL)
                    .setData(Uri.fromParts("tel","1",null))
                ActivityScenario.launch<MainActivity>(intent).use { frame ->
                    waitTag("dialpad_digit_2")
                    for(digit in '2'..'9')ui.onNodeWithTag("dialpad_digit_$digit").performClick()
                    waitTag("debug_lab_root")
                    var name=""; var title=""; var back=""; var outcome=""
                    frame.onActivity { a ->
                        name=a.getString(R.string.lab_default_name)
                        title=a.getString(R.string.lab_title)
                        back=a.getString(R.string.lab_back_to_config)
                    }
                    if(name!=fixtureName){
                        ui.onNode(hasText(name) and hasSetTextAction()).performScrollTo().performTextReplacement(fixtureName)
                    }
                    ui.onNodeWithTag("debug_lab_start").performScrollTo().assertIsEnabled().performClick()
                    waitTag("debug_lab_preview")
                    ui.onNodeWithTag("call_answer").assertIsDisplayed()
                    ui.onNodeWithTag("call_decline").assertIsDisplayed()
                    ui.onNodeWithText(fixtureName,useUnmergedTree=true).assertIsDisplayed()
                    all.put(evidence(frame,theme,"C01",fixtureName,outcome,back,title))
                    ui.onNodeWithTag("call_answer").performClick()
                    ui.onNodeWithTag("call_audio").assertIsDisplayed()
                    all.put(evidence(frame,theme,"C02",fixtureName,outcome,back,title))
                    ui.onNodeWithTag("call_audio").performClick()
                    waitTag("call_port_0")
                    all.put(evidence(frame,theme,"C03",fixtureName,outcome,back,title))
                    ui.onNodeWithTag("call_sheet_close").performClick()
                    ui.onNodeWithTag("call_hold").performClick()
                    ui.onNodeWithTag("call_end").assertIsDisplayed()
                    all.put(evidence(frame,theme,"C04",fixtureName,outcome,back,title))
                    ui.onNodeWithTag("call_end").performClick()
                    waitTag("debug_lab_outcome")
                    all.put(evidence(frame,theme,"C05",fixtureName,outcome,back,title))
                    assertTrue("Simulation never produced Telecom call",Session.stream.value.calls.isEmpty())
                }
            }
            report.put("states",all)
            File(folder,"bounds.json").writeText(report.toString(2))
        }finally{
            prefs.themeMode=oldTheme; prefs.paletteMode=oldPalette
            // Preserve only completed synthetic captures even if the observation failed mid-run.
            if(!File(folder,"bounds.json").exists()){
                report.put("states",all).put("incomplete",true)
                File(folder,"bounds.json").writeText(report.toString(2))
            }
        }
    }
}
