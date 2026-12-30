// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.media

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.view.WindowManager
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.captureToImage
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
import com.darkline.phone.debug.DebugLabCode
import com.darkline.phone.telecom.Session
import com.darkline.phone.ui.MainActivity
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.pow

/** Real lab navigation and real rendered pixels. No microphone, user data, file
 * import, call or audio playback; playback itself has its separate U07 test. */
@RunWith(AndroidJUnit4::class)
class NoisePreviewThemeAndroidTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = inst.targetContext
    private fun present(tag: String) = ui.onAllNodesWithTag(tag, useUnmergedTree = true)
        .fetchSemanticsNodes().isNotEmpty()

    private fun channel(value: Int): Double {
        val n = value / 255.0
        return if (n <= .04045) n / 12.92 else ((n + .055) / 1.055).pow(2.4)
    }
    private fun luminance(pixel: Int) = .2126*channel(Color.red(pixel)) +
        .7152*channel(Color.green(pixel)) + .0722*channel(Color.blue(pixel))
    private fun ratio(a: Int,b: Int): Double {
        val x=luminance(a);val y=luminance(b)
        return (maxOf(x,y)+.05)/(minOf(x,y)+.05)
    }

    /** The dominant color is the actual local card/background, not a presumed
     * theme token. Require a meaningful population of high-contrast text pixels,
     * so one antialiased speck or neighboring control cannot pass the test. */
    private fun evidence(tag: String): JSONObject {
        val node=ui.onNodeWithTag(tag,useUnmergedTree=true).performScrollTo().assertIsDisplayed()
        val image=node.captureToImage().asAndroidBitmap()
        val copy=requireNotNull(image.copy(Bitmap.Config.ARGB_8888,false))
        try {
            val pixels=IntArray(copy.width*copy.height)
            copy.getPixels(pixels,0,copy.width,0,0,copy.width,copy.height)
            require(pixels.isNotEmpty())
            val background=pixels.asSequence().groupingBy{it}.eachCount().maxBy{it.value}.key
            val colors=pixels.asSequence().distinct().associateWith{ratio(background,it)}
            val high=pixels.count{(colors[it]?:0.0)>=4.5}
            val required=maxOf(8,minOf(64,pixels.size/500))
            val peak=colors.values.maxOrNull()?:1.0
            return JSONObject().put("tag",tag).put("width",copy.width).put("height",copy.height)
                .put("max_contrast",peak).put("ink_pixels_4_5",high)
                .put("required_pixels",required).put("passes",high>=required)
        } finally { copy.recycle() }
    }
    private fun capture(output: File,name: String) {
        val bitmap=requireNotNull(inst.uiAutomation.takeScreenshot())
        try { File(output,name).outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) } }
        finally { bitmap.recycle() }
    }

    @Test fun noiseTextContrastThroughActualLabInAllThemes() {
        assertTrue("Disposable emulator only",Build.HARDWARE in setOf("ranchu","goldfish"))
        assertTrue(Session.stream.value.calls.isEmpty())
        val prefs=MediaPreferences(ctx)
        val previousTheme=prefs.themeMode
        val previousLab=DebugLabCode.enabled(ctx)
        val output=File(ctx.cacheDir,"prism-noise-theme-proof").apply{mkdirs()}
        val proof=JSONObject().put("sampled_actual_pixels",true).put("minimum_text_contrast",4.5)
        val themeEvidence=JSONArray()
        val failures=mutableListOf<String>()
        val tags=listOf("noise_privacy_scope","noise_privacy_local","noise_reference_title",
            "noise_reference_help","noise_source_credit","noise_environment_title","noise_intensity_label",
            "noise_same_reference","noise_filter_strength_label","noise_filter_scope","noise_measurement_source",
            "noise_reference_measurements","noise_measurement_scope","noise_mic_title","noise_mic_help",
            "noise_android_effect_title","noise_android_effect_detail")
        try {
            DebugLabCode.setEnabled(ctx,true)
            for(theme in listOf("light","dark","amoled")) {
                prefs.themeMode=theme
                val intent=Intent(ctx,MainActivity::class.java).setAction(Intent.ACTION_DIAL)
                    .setData(Uri.fromParts("tel","1",null))
                val result=JSONObject().put("theme",theme)
                val values=JSONArray()
                result.put("elements",values);themeEvidence.put(result)
                ActivityScenario.launch<MainActivity>(intent).use { scenario ->
                    ui.waitUntil(10_000L){present("dialpad_digit_2")}
                    for(digit in '2'..'9')ui.onNodeWithTag("dialpad_digit_$digit").performClick()
                    ui.onNodeWithText(ctx.getString(R.string.lab_noise_preview)).performScrollTo().performClick()
                    ui.waitUntil(10_000L){present("noise_preview_root")}
                    scenario.onActivity {
                        assertEquals("Ordinary synthetic noise screen permits evidence while unlocked",0,
                            it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
                    }
                    for(tag in tags) {
                        ui.waitUntil(15_000L){present(tag)}
                        val row=evidence(tag)
                        values.put(row)
                        if(!row.getBoolean("passes")) failures.add("$theme:$tag")
                        if(tag=="noise_privacy_scope")capture(output,"$theme-privacy.png")
                        if(tag=="noise_intensity_label")capture(output,"$theme-reference.png")
                        if(tag=="noise_reference_measurements")capture(output,"$theme-measurements.png")
                        if(tag=="noise_mic_help")capture(output,"$theme-microphone.png")
                    }
                    // Critical operations remain real, reachable and enabled; do not
                    // actually invoke microphone or playback during a contrast audit.
                    for(tag in listOf("noise_play_reference","noise_play_filtered","noise_mic_start"))
                        ui.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertIsEnabled()
                    assertTrue(Session.stream.value.calls.isEmpty())
                }
            }
        } finally {
            prefs.themeMode=previousTheme
            DebugLabCode.setEnabled(ctx,previousLab)
            proof.put("themes",themeEvidence).put("failures",JSONArray(failures))
            File(output,"proof.json").writeText(proof.toString(2))
        }
        assertTrue("Unreadable rendered elements: "+failures.joinToString(),failures.isEmpty())
    }
}
