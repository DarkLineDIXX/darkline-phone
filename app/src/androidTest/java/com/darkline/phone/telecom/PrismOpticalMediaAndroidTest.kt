// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AColor
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.telecom.Call
import android.telecom.VideoProfile
import android.util.Base64
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.media.DarkLinePhoneTheme
import com.darkline.phone.media.MediaPreferences
import com.darkline.phone.media.PhotoDocumentImage
import com.darkline.phone.media.SilentVideo
import com.darkline.phone.media.VideoPreviewState
import com.darkline.phone.media.inspectVideoDocument
import com.darkline.phone.ui.MainActivity
import com.darkline.phone.ui.rememberPrismBlurEnabled
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/**
 * Synthetic local assets only: generated illustrated portrait PNG and procedural
 * 3-second H264 aurora, 144×240, 12fps, no audio track. Never open contacts, place a
 * call or read user media. Screenshot capture is test evidence only; production
 * material never samples screenshots.
 */
@RunWith(AndroidJUnit4::class)
class PrismOpticalMediaAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val inst get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = inst.targetContext
    private fun tag(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)
    private fun present(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun uri(file: File) = FileProvider.getUriForFile(context, context.packageName+".updates",file)
    private fun fixture() = LiveCall("prism-media-fixture",Call.STATE_RINGING,"+12025550142",null,"SIM 1",
        hold=true,merge=false,swap=false,mute=true,conference=false,since=0,postDialWait=false,
        videoState=VideoProfile.STATE_AUDIO_ONLY,videoSession=false,presentation=CallerPresentation.Allowed,
        knownContactName="Майя Орлова")

    private fun photo(file: File) {
        val bm = Bitmap.createBitmap(480,800,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bm)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f,0f,480f,800f,intArrayOf(
            AColor.rgb(28,60,78),AColor.rgb(41,119,139),AColor.rgb(90,45,100)),null,Shader.TileMode.CLAMP)
        canvas.drawRect(0f,0f,480f,800f,p)
        p.shader = null
        // Controlled spatial detail extends beyond the portrait into the panel region.
        for (x in 0..479 step 12) {
            p.color = if ((x/12)%2==0) AColor.rgb(39,115,145) else AColor.rgb(12,31,52)
            canvas.drawRect(x.toFloat(),0f,(x+12).toFloat(),800f,p)
        }
        fun oval(l:Float,t:Float,r:Float,b:Float, color:Int) {
            p.shader=null;p.color=color;canvas.drawOval(RectF(l,t,r,b),p)
        }
        // An original synthetic human illustration, not an actual person's photograph.
        p.shader=RadialGradient(238f,680f,280f,intArrayOf(AColor.rgb(107,64,96),AColor.rgb(22,35,58)),null,Shader.TileMode.CLAMP)
        canvas.drawOval(RectF(42f,478f,438f,884f),p)
        oval(129f,126f,351f,526f,AColor.rgb(42,31,39))
        p.shader=RadialGradient(210f,275f,180f,intArrayOf(AColor.rgb(241,195,160),AColor.rgb(164,99,82)),null,Shader.TileMode.CLAMP)
        canvas.drawOval(RectF(156f,168f,324f,455f),p)
        oval(136f,132f,336f,238f,AColor.rgb(56,35,38))
        oval(184f,274f,211f,287f,AColor.rgb(52,43,47))
        oval(269f,274f,296f,287f,AColor.rgb(52,43,47))
        oval(219f,356f,266f,369f,AColor.rgb(148,75,81))
        p.shader=null;p.color=AColor.rgb(27,44,67)
        canvas.drawRect(205f,442f,275f,563f,p)
        // Stripes and controlled small highlights on the lower plane test blur visually.
        p.color=AColor.argb(120,218,158,196)
        for (i in 0..16) canvas.drawRect(64f+i*22,650f,68f+i*22,790f,p)
        file.outputStream().use { assertTrue(bm.compress(Bitmap.CompressFormat.PNG,100,it)) }
        bm.recycle()
    }

    private fun capture(dir:File,name:String):Bitmap {
        // Real compositor screenshot for synthetic test only; no production use.
        val image = requireNotNull(inst.uiAutomation.takeScreenshot())
        File(dir,name).outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,it)) }
        return image
    }
    private fun luma(pixel:Int):Float = .2126f*AColor.red(pixel)+.7152f*AColor.green(pixel)+.0722f*AColor.blue(pixel)
    private fun energy(image:Bitmap,x1:Float,y1:Float,x2:Float,y2:Float):Double {
        var sum=0.0;var count=0
        val left=(image.width*x1).toInt();val right=(image.width*x2).toInt()
        for (y in (image.height*y1).toInt() until (image.height*y2).toInt() step 4)
            for (x in left until right-3 step 2) {
                sum+=abs(luma(image.getPixel(x,y))-luma(image.getPixel(x+3,y)));count++
            }
        return sum/count.coerceAtLeast(1)
    }
    private fun delta(a:Bitmap,b:Bitmap,x1:Float,y1:Float,x2:Float,y2:Float):Double {
        assertEquals(a.width,b.width);assertEquals(a.height,b.height)
        var sum=0.0;var count=0
        for (y in (a.height*y1).toInt() until (a.height*y2).toInt() step 4)
            for (x in (a.width*x1).toInt() until (a.width*x2).toInt() step 4) {
                sum += abs(luma(a.getPixel(x,y))-luma(b.getPixel(x,y)));count++
            }
        return sum/count.coerceAtLeast(1)
    }
    private fun waitTag(id:String, timeout:Long=15_000) {
        compose.waitUntil(timeout) { present(id) };tag(id).assertIsDisplayed()
    }
    @Test fun localPhotoAndSilentVideoOptics() {
        assumeTrue(Build.HARDWARE in setOf("ranchu","goldfish"))
        val assets=File(context.cacheDir,"darkline-updates").apply{mkdirs()}
        val output=File(context.cacheDir,"prism-media-proof").apply{mkdirs()}
        val png=File(assets,"prism-fixture-portrait.png")
        val mp4=File(assets,"prism-fixture-aurora.mp4")
        val prefs=MediaPreferences(context)
        val previous=prefs.glassMode
        val previousTheme=prefs.themeMode
        val theme=InstrumentationRegistry.getArguments().getString("prism_media_theme")
            ?.takeIf { it in setOf("light","dark","amoled") }
        if (theme != null) prefs.themeMode=theme
        File(output,"video.ready").delete();File(output,"video.finished").delete()
        val proof=JSONObject().put("synthetic_assets_only",true).put("audio_tracks",0).put("api",Build.VERSION.SDK_INT)
            .put("theme",theme ?: previousTheme)
        try {
            photo(png);mp4.writeBytes(Base64.decode(VIDEO,Base64.NO_WRAP))
            val still=uri(png);val moving=uri(mp4)
            val info=requireNotNull(inspectVideoDocument(context,moving))
            assertEquals(144,info.width);assertEquals(240,info.height)
            assertTrue((info.durationMs?:0L)>0L)
            prefs.glassMode="auto"
            var direct by mutableStateOf(true)
            var directOptical by mutableStateOf(false)
            var mediaVideo by mutableStateOf(false)
            var policy by mutableStateOf(false)
            val call=fixture()
            val entry=Intent(context,MainActivity::class.java).setAction(Intent.ACTION_DIAL)
                .setData(Uri.fromParts("tel","1",null))
            ActivityScenario.launch<MainActivity>(entry).use { scenario ->
                scenario.onActivity { activity -> activity.setContent {
                    DarkLinePhoneTheme {
                        val eligible=rememberPrismBlurEnabled()
                        SideEffect { policy=eligible }
                        if (direct) {
                            var panel by remember { mutableStateOf<Rect?>(null) }
                            var loaded by remember { mutableStateOf(false) }
                            val bindings=CallScreenBindings(action={_,_->},digit={_,_->},route={},addCall={},
                                callerCard={},carrierVideo={},incomingBackdrop={},chooseLine={},simulated=true,
                                portrait={ PhotoDocumentImage(still,true,Modifier.fillMaxSize()) {
                                    loaded=it==VideoPreviewState.READY
                                } },mediaPresent={loaded})
                            Box(Modifier.fillMaxSize().onGloballyPositioned {
                                val b=it.boundsInRoot()
                                panel=Rect(b.left+b.width*.08f,b.top+b.height*.44f,
                                    b.right-b.width*.08f,b.bottom-b.height*.06f)
                            }.testTag(if(loaded)"prism_fixture_ready" else "prism_fixture_loading")) {
                                CompositionLocalProvider(LocalCallGlass provides (eligible&&directOptical)) {
                                    PrismCallBackdrop(Modifier.fillMaxSize(),panel,call,true,false,bindings)
                                }
                            }
                        } else key(mediaVideo) {
                            var loaded by remember { mutableStateOf(false) }
                            val bindings=CallScreenBindings(action={_,_->},digit={_,_->},route={},addCall={},
                                callerCard={},carrierVideo={},chooseLine={},simulated=true,
                                portrait={ if(!mediaVideo) PhotoDocumentImage(still,true,Modifier.fillMaxSize()){
                                    loaded=it==VideoPreviewState.READY
                                } },
                                incomingBackdrop={ if(mediaVideo) SilentVideo(moving,true,Modifier.fillMaxSize()){
                                    loaded=it==VideoPreviewState.READY
                                } },mediaPresent={loaded})
                            Box(Modifier.fillMaxSize().testTag(if(loaded)"prism_fixture_ready" else "prism_fixture_loading")) {
                                CallScreen(LiveSnapshot(calls=listOf(call)),false,false,{},bindings)
                            }
                        }
                    }
                } }
                waitTag("prism_fixture_ready")
                waitTag("prism_call_plain_backdrop")
                val plain=capture(output,"01-edge-plain.png")
                compose.runOnIdle { directOptical=true }
                val policyInitial = policy
                proof.put("policy_eligible", policyInitial)
                if(policyInitial) {
                    waitTag("prism_call_optical_backdrop")
                    SystemClock.sleep(350)
                    val optic=capture(output,"02-edge-optical.png")
                    val plainInside=energy(plain,.12f,.58f,.25f,.82f)
                    val opticInside=energy(optic,.12f,.58f,.25f,.82f)
                    val outsideDelta=delta(plain,optic,.12f,.12f,.25f,.30f)
                    proof.put("local_edge_energy_before",plainInside).put("local_edge_energy_after",opticInside)
                        .put("outside_pixel_delta",outsideDelta)
                    assertTrue("Reference source has no detail",plainInside>.8)
                    assertTrue("No measured attenuation inside actual optical panel",opticInside<plainInside*.85)
                    assertTrue("Optical effect escaped panel",outsideDelta<4.0)
                    optic.recycle()
                } else {
                    waitTag("prism_call_plain_backdrop")
                    proof.put("optical","policy_fallback")
                }
                plain.recycle()
                compose.runOnIdle { direct=false; directOptical=false }
                waitTag("prism_fixture_ready");tag("call_answer").assertIsDisplayed();tag("call_decline").assertIsDisplayed()
                if(policyInitial) waitTag("prism_call_optical_backdrop")
                else waitTag("prism_call_plain_backdrop")
                proof.put("photo_decoded",true)
                capture(output,"03-photo-auto.png").recycle()
                compose.runOnIdle { prefs.glassMode="off" }
                waitTag("prism_call_plain_backdrop")
                capture(output,"04-photo-off.png").recycle()
                compose.runOnIdle { prefs.glassMode="auto";mediaVideo=true }
                waitTag("prism_fixture_ready",25_000)
                compose.waitUntil(10_000) { present("call_answer") && !present("prism_avatar") }
                if(policyInitial) waitTag("prism_call_optical_backdrop")
                tag("call_answer").assertIsDisplayed();tag("call_decline").assertIsDisplayed()
                proof.put("video_decoded_first_frame",true)
                File(output,"video.ready").writeText("ready\n")
                capture(output,"05-video-auto.png").recycle()
                SystemClock.sleep(4500)
                capture(output,"05b-video-auto.png").recycle()
                File(output,"video.finished").writeText("finished\n")
                compose.runOnIdle { prefs.glassMode="off" }
                waitTag("prism_call_plain_backdrop")
                capture(output,"06-video-off.png").recycle()
            }
            proof.put("complete",true)
        } finally {
            prefs.glassMode=previous
            prefs.themeMode=previousTheme
            png.delete();mp4.delete()
            File(output,"proof.json").writeText(proof.toString(2))
        }
    }

    private companion object { const val VIDEO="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" }
}
