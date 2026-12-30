// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Synthetic local assets only: generated illustrated portrait PNG and procedural
 * 3-second H264 aurora, 144×240, 12fps, no audio track; ordinary seekable fast-start MP4. Never open contacts, place a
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

    private fun photo(file: File, exposure: String = "contrast") {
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
        // Three original local synthetic scenes; preserve edges while genuinely
        // changing background luminance. The same decoded URI is used for on/off.
        p.shader=null
        when (exposure) {
            "bright" -> { p.color=AColor.argb(145,255,248,235);canvas.drawRect(0f,0f,480f,800f,p) }
            "dark" -> { p.color=AColor.argb(150,5,8,17);canvas.drawRect(0f,0f,480f,800f,p) }
        }
        file.outputStream().use { assertTrue(bm.compress(Bitmap.CompressFormat.PNG,100,it)) }
        bm.recycle()
    }

    /** Compose semantics READY means decode completed, not that SurfaceFlinger
     * has presented that frame. Request and await a real committed window frame
     * before reading the synthetic scene. Never substitute a fabricated bitmap. */
    private fun committedFrame(scenario: ActivityScenario<MainActivity>): Bitmap {
        val committed = CountDownLatch(1)
        scenario.onActivity { activity ->
            val root = activity.window.decorView
            if (Build.VERSION.SDK_INT >= 29 && root.isHardwareAccelerated) {
                root.viewTreeObserver.registerFrameCommitCallback { committed.countDown() }
                root.invalidate()
            } else root.postOnAnimation { root.postOnAnimation { committed.countDown() } }
        }
        assertTrue("No compositor frame committed", committed.await(7, TimeUnit.SECONDS))
        SystemClock.sleep(200) // allow the submitted buffer to be latched for screen capture
        return requireNotNull(inst.uiAutomation.takeScreenshot())
    }
    private fun save(dir: File,name: String,image: Bitmap) {
        File(dir,name).outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,it)) }
    }
    private fun capture(scenario: ActivityScenario<MainActivity>, dir: File,name: String): Bitmap =
        committedFrame(scenario).also { save(dir,name,it) }

    private fun loadedPlain(scenario: ActivityScenario<MainActivity>, dir: File, proof: JSONObject):Bitmap {
        var previous: Bitmap? = null
        var last: Bitmap? = null
        try {
            repeat(8) { attempt ->
                val current = committedFrame(scenario)
                last?.recycle()
                last = current
                val detail = energy(current,.12f,.58f,.25f,.82f)
                val stripe = energy(current,.12f,.82f,.25f,.90f)
                val outside = energy(current,.12f,.12f,.25f,.30f)
                // The baseline is only valid when the actual decoded, patterned
                // photo has reached the compositor in two consecutive frames.
                if (detail > .8 && stripe > .8 && outside > .8) {
                    val prior = previous
                    if (prior != null && delta(prior,current,.12f,.12f,.25f,.30f)<2.0 &&
                        delta(prior,current,.12f,.58f,.25f,.90f)<2.0) {
                        save(dir,"01-edge-plain.png",current)
                        proof.put("plain_committed_attempts",attempt+1).put("plain_source_stable",true)
                        last = null
                        return current
                    }
                    previous?.recycle()
                    previous=current.copy(Bitmap.Config.ARGB_8888,false)
                }
            }
            last?.let { save(dir,"01-edge-plain.png",it) }
            proof.put("plain_source_stable",false)
            throw AssertionError("Decoded reference photo did not reach a stable plain compositor frame")
        } finally {
            previous?.recycle()
            last?.recycle()
        }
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
    /** Estimate local horizontal pattern displacement between the same raw
     * source and the inner refracted rim. Removing broad luma variation keeps
     * the measurement about curvature, not the adaptive tint. */
    private fun phaseShift(raw:Bitmap,optical:Bitmap,left:Float,right:Float):JSONObject {
        val width=raw.width
        val top=(raw.height*.926f).toInt();val bottom=(raw.height*.934f).toInt().coerceAtLeast(top+1)
        fun signal(bitmap:Bitmap):DoubleArray {
            val p=DoubleArray(width){x->
                var sum=0.0
                for(y in top until bottom)sum+=luma(bitmap.getPixel(x,y))
                sum/(bottom-top)
            }
            val radius=(context.resources.displayMetrics.density*6f).toInt().coerceAtLeast(1)
            return DoubleArray(width){x->
                val l=(x-radius).coerceAtLeast(0);val r=(x+radius).coerceAtMost(width-1)
                var avg=0.0;for(i in l..r)avg+=p[i]
                p[x]-avg/(r-l+1)
            }
        }
        val a=signal(raw);val b=signal(optical)
        val max=(context.resources.displayMetrics.density*10f).toInt().coerceAtLeast(2)
        val l=(width*left).toInt().coerceAtLeast(max+1)
        val r=(width*right).toInt().coerceAtMost(width-max-1)
        var best=-1.0;var shift=0
        for(k in -max..max){
            var ar=0.0;var br=0.0
            for(x in l until r){ar+=a[x+k];br+=b[x]}
            val n=(r-l).coerceAtLeast(1)
            ar/=n;br/=n
            var cross=0.0;var aa=0.0;var bb=0.0
            for(x in l until r){
                val u=a[x+k]-ar;val v=b[x]-br
                cross+=u*v;aa+=u*u;bb+=v*v
            }
            val q=if(aa>0&&bb>0)cross/sqrt(aa*bb) else -1.0
            if(q>best){best=q;shift=k}
        }
        return JSONObject().put("shift_px",shift).put("max_shift_px",max).put("correlation",best)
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
                val plain=loadedPlain(scenario,output,proof)
                compose.runOnIdle { directOptical=true }
                val policyInitial = policy
                proof.put("policy_eligible", policyInitial)
                if(policyInitial) {
                    waitTag("prism_call_optical_backdrop")
                    // First commit the new optical layer, then capture a further committed frame.
                    committedFrame(scenario).recycle()
                    val optic=capture(scenario,output,"02-edge-optical.png")
                    val plainInside=energy(plain,.12f,.58f,.25f,.82f)
                    val opticInside=energy(optic,.12f,.58f,.25f,.82f)
                    val beforeStripe=energy(plain,.12f,.82f,.25f,.90f)
                    val afterStripe=energy(optic,.12f,.82f,.25f,.90f)
                    val outsideDelta=delta(plain,optic,.12f,.12f,.25f,.30f)
                    // Same vertical pattern under core and INNER bottom rim.
                    // A curved edge should preserve slightly more local detail
                    // than the Gaussian core, while still below the raw source.
                    val coreEnergy=energy(optic,.26f,.845f,.74f,.880f)
                    val rimEnergy=energy(optic,.26f,.924f,.74f,.936f)
                    val rawRim=energy(plain,.26f,.924f,.74f,.936f)
                    proof.put("local_edge_energy_before",plainInside).put("local_edge_energy_after",opticInside)
                        .put("stripe_energy_before",beforeStripe).put("stripe_energy_after",afterStripe)
                        .put("outside_pixel_delta",outsideDelta)
                        .put("inner_rim_energy",rimEnergy).put("core_pattern_energy",coreEnergy)
                        .put("raw_rim_pattern_energy",rawRim)
                        .put("rim_core_ratio",rimEnergy/coreEnergy.coerceAtLeast(.001))
                    assertTrue("Reference source has no detail",plainInside>.8)
                    assertTrue("No measured attenuation inside actual optical panel",opticInside<plainInside*.85)
                    assertTrue("Patterned stripe source has no detail",beforeStripe>.8)
                    assertTrue("No measured attenuation of actual stripes",afterStripe<beforeStripe*.85)
                    assertTrue("Optical effect escaped panel",outsideDelta<4.0)
                    // Only the modern AGSL branch implements optical edge
                    // curvature; API31–32 remains honest Gaussian-only fallback.
                    if(Build.VERSION.SDK_INT>=33){
                        assertTrue("Curved inner rim has no distinct optical depth",
                            rimEnergy>coreEnergy*1.15&&rimEnergy>.10)
                        assertTrue("Inner rim is raw/unblurred rather than glass",rimEnergy<rawRim*.95)
                        val leftPhase=phaseShift(plain,optic,.18f,.38f)
                        val rightPhase=phaseShift(plain,optic,.62f,.82f)
                        proof.put("rim_left_phase",leftPhase).put("rim_right_phase",rightPhase)
                        // Two sides should bend in opposite directions. Keep
                        // the actual measured correlation and exclude an edge
                        // search alias rather than claiming curvature from blur.
                        val ls=leftPhase.getInt("shift_px");val rs=rightPhase.getInt("shift_px")
                        assertTrue("No measured mirrored rim displacement",
                            ls*rs<0&&abs(ls)>1&&abs(rs)>1&&
                            abs(ls)<leftPhase.getInt("max_shift_px")&&abs(rs)<rightPhase.getInt("max_shift_px")&&
                            leftPhase.getDouble("correlation")>.28&&rightPhase.getDouble("correlation")>.28)
                    }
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
                capture(scenario,output,"03-photo-auto.png").recycle()
                compose.runOnIdle { prefs.glassMode="off" }
                waitTag("prism_call_plain_backdrop")
                capture(scenario,output,"04-photo-off.png").recycle()
                compose.runOnIdle { prefs.glassMode="auto";mediaVideo=true }
                waitTag("prism_fixture_ready",25_000)
                compose.waitUntil(10_000) { present("call_answer") && !present("prism_avatar") }
                if(policyInitial) waitTag("prism_call_optical_backdrop")
                tag("call_answer").assertIsDisplayed();tag("call_decline").assertIsDisplayed()
                proof.put("video_decoded_first_frame",true)
                File(output,"video.ready").writeText("ready\n")
                capture(scenario,output,"05-video-auto.png").recycle()
                SystemClock.sleep(4500)
                capture(scenario,output,"05b-video-auto.png").recycle()
                File(output,"video.finished").writeText("finished\n")
                compose.runOnIdle { prefs.glassMode="off" }
                waitTag("prism_call_plain_backdrop")
                capture(scenario,output,"06-video-off.png").recycle()
            }
            proof.put("complete",true)
        } finally {
            prefs.glassMode=previous
            prefs.themeMode=previousTheme
            png.delete();mp4.delete()
            File(output,"proof.json").writeText(proof.toString(2))
        }
    }

    private fun renderedLabelContrast(id:String):JSONObject = renderedLabelContrast(id,tag(id))
    private fun renderedLabelContrast(id:String,target:androidx.compose.ui.test.SemanticsNodeInteraction):JSONObject {
        val bitmap=requireNotNull(target.assertIsDisplayed().captureToImage().asAndroidBitmap()
            .copy(Bitmap.Config.ARGB_8888,false))
        try {
            fun ch(v:Int):Double{val n=v/255.0;return if(n<=.04045)n/12.92 else ((n+.055)/1.055).pow(2.4)}
            fun lum(v:Int)=.2126*ch(AColor.red(v))+.7152*ch(AColor.green(v))+.0722*ch(AColor.blue(v))
            val pixels=IntArray(bitmap.width*bitmap.height)
            bitmap.getPixels(pixels,0,bitmap.width,0,0,bitmap.width,bitmap.height)
            val bg=pixels.asSequence().groupingBy{it}.eachCount().maxBy{it.value}.key
            val base=lum(bg)
            val ratios=pixels.asSequence().distinct().associateWith{
                val c=lum(it);(maxOf(c,base)+.05)/(minOf(c,base)+.05)
            }
            val ink=pixels.count{(ratios[it]?:1.0)>=4.5}
            val minInk=maxOf(8,minOf(64,pixels.size/500))
            return JSONObject().put("label",id).put("max_contrast",ratios.values.maxOrNull()?:1.0)
                .put("qualifying_ink",ink).put("passes",ink>=minInk)
        }finally{bitmap.recycle()}
    }

    /** Measure the caption-to-console boundary in the real source margins,
     * outside the lens. Synthetic vertical detail is unchanged across rows:
     * any large sudden luma step is a scrim cutoff, not glass refraction. */
    private fun captionBoundaryJump(scenario:ActivityScenario<MainActivity>,bitmap:Bitmap):Double{
        val hero=tag("prism_hero").fetchSemanticsNode().boundsInWindow
        val origin=IntArray(2)
        scenario.onActivity{it.window.decorView.getLocationOnScreen(origin)}
        val density=context.resources.displayMetrics.density
        val y=(hero.bottom+origin[1]).toInt()
        val step=(density*1.5f).toInt().coerceAtLeast(1)
        val margin=(density*9f).toInt().coerceAtLeast(3)
        assertTrue(y-step>=0&&y+step<bitmap.height&&margin<bitmap.width/2)
        var sum=0.0;var count=0
        for(x in 2 until margin){
            for(px in listOf(x,bitmap.width-1-x)){
                sum+=abs(luma(bitmap.getPixel(px,y-step))-luma(bitmap.getPixel(px,y+step)))
                count++
            }
        }
        return sum/count.coerceAtLeast(1)
    }

    private fun sampleMaterialPatch(bitmap:Bitmap):JSONObject {
        // Actual blank incoming face area, away from quiet/answer labels and rim.
        // Same normalized ROI used on the prior 5d15 evidence for all exposures.
        var ySum=0.0;var chroma=0.0;var count=0
        for(y in (bitmap.height*.742f).toInt() until (bitmap.height*.81f).toInt() step 4)
            for(x in (bitmap.width*.13f).toInt() until (bitmap.width*.29f).toInt() step 4){
                val p=bitmap.getPixel(x,y)
                val rgb=listOf(AColor.red(p),AColor.green(p),AColor.blue(p))
                ySum+=luma(p);chroma+=rgb.maxOrNull()!!-rgb.minOrNull()!!;count++
            }
        return JSONObject().put("luma",ySum/count.coerceAtLeast(1)).put("chroma",chroma/count.coerceAtLeast(1))
    }

    private fun meanSource(file:File):Double {
        val bmp=requireNotNull(BitmapFactory.decodeFile(file.path))
        try {
            var sum=0.0;var count=0
            for(y in 0 until bmp.height step 8)for(x in 0 until bmp.width step 8){sum+=luma(bmp.getPixel(x,y));count++}
            return sum/count
        } finally {bmp.recycle()}
    }

    /** User audit: compare exactly the same local synthetic source in each on/off
     * pair. Video phase-matching uses the unchanged region above the lens, not
     * fabricated stills or a restarted decoder. Press captures come from actual
     * renderer interaction; all bindings remain synthetic. */
    @Test fun threePhotoMaterialsAndVideoInteraction() {
        assumeTrue(Build.HARDWARE in setOf("ranchu","goldfish"))
        val assets=File(context.cacheDir,"darkline-updates").apply{mkdirs()}
        val output=File(context.cacheDir,"prism-media-extended").apply{mkdirs()}
        val modes=listOf("contrast","bright","dark")
        val photos=modes.associateWith{File(assets,"prism-audit-"+it+".png")}
        val mp4=File(assets,"prism-audit-moving.mp4")
        val prefs=MediaPreferences(context)
        val oldGlass=prefs.glassMode;val oldTheme=prefs.themeMode
        val theme=InstrumentationRegistry.getArguments().getString("prism_media_theme")
            ?.takeIf{it in setOf("light","dark","amoled")}
        if(theme!=null)prefs.themeMode=theme
        listOf("video.ready","video.finished","interaction.ready","interaction.finished").forEach{
            File(output,it).delete()
        }
        val proof=JSONObject().put("theme",theme?:oldTheme).put("same_source_pairs",true)
            .put("synthetic_only",true).put("audio_tracks",0)
        val rows=JSONArray();proof.put("photos",rows)
        fun signature(frame:Bitmap):FloatArray = FloatArray(32*16){i->
            val x=(frame.width*(.18f+(i%32)/31f*.64f)).toInt().coerceIn(0,frame.width-1)
            val y=(frame.height*(.22f+(i/32)/15f*.23f)).toInt().coerceIn(0,frame.height-1)
            luma(frame.getPixel(x,y))
        }
        fun signatureDelta(a:FloatArray,b:FloatArray):Double = a.indices.sumOf{abs(a[it]-b[it]).toDouble()}/a.size
        try {
            photos.forEach{(name,file)->photo(file,name)}
            val means=photos.mapValues{meanSource(it.value)}
            proof.put("source_luminance",JSONObject(means))
            assertTrue("Bright fixture is not bright",means.getValue("bright")>means.getValue("contrast")+40)
            assertTrue("Dark fixture is not dark",means.getValue("dark")<means.getValue("contrast")-25)
            mp4.writeBytes(Base64.decode(VIDEO,Base64.NO_WRAP))
            val info=requireNotNull(inspectVideoDocument(context,uri(mp4)))
            assertTrue((info.durationMs?:0L)>0L)
            val sources=photos.mapValues{uri(it.value)}
            val moving=uri(mp4)
            val decoded=mutableMapOf<String,Int>()
            var media by mutableStateOf("contrast")
            var active by mutableStateOf(false)
            var muted by mutableStateOf(false)
            var muteActions by mutableIntStateOf(0)
            var anchor by mutableLongStateOf(0L)
            var policy by mutableStateOf(false)
            var lightPalette by mutableStateOf(false)
            var keypad by mutableStateOf(false)
            prefs.glassMode="auto"
            val entry=Intent(context,MainActivity::class.java).setAction(Intent.ACTION_DIAL)
                .setData(Uri.fromParts("tel","1",null))
            ActivityScenario.launch<MainActivity>(entry).use{scenario->
                scenario.onActivity{activity->activity.setContent{
                    DarkLinePhoneTheme {
                        val eligible=rememberPrismBlurEnabled()
                        val isLight=MaterialTheme.colorScheme.surface.luminance()>.5f
                        SideEffect {policy=eligible;lightPalette=isLight}
                        key(media) {
                            var loaded by remember{mutableStateOf(false)}
                            val current=fixture().copy(state=if(active)Call.STATE_ACTIVE else Call.STATE_RINGING,
                                connectedElapsed=anchor.takeIf{active&&it>0})
                            fun readiness(state:VideoPreviewState) {
                                if(state==VideoPreviewState.READY&&!loaded)
                                    decoded[media]=(decoded[media]?:0)+1
                                loaded=state==VideoPreviewState.READY
                            }
                            val bindings=CallScreenBindings(action={_,action->
                                if(action=="mute"){muteActions++;muted=!muted}
                            },digit={_,_->},route={},addCall={},carrierVideo={},chooseLine={},simulated=true,
                                callerCard={},portrait={
                                    if(media!="video")PhotoDocumentImage(sources.getValue(media),true,Modifier.fillMaxSize(),::readiness)
                                },incomingBackdrop={
                                    if(media=="video")SilentVideo(moving,true,Modifier.fillMaxSize(),::readiness)
                                },mediaPresent={loaded})
                            Box(Modifier.fillMaxSize().testTag(if(loaded)"prism_fixture_ready" else "prism_fixture_loading")){
                                CallScreen(LiveSnapshot(calls=listOf(current),muted=muted,
                                    ports=listOf(AudioPort("speaker","Speaker"),AudioPort("phone","Phone")),
                                    selectedPort="speaker",canAdd=true),keypad,false,{keypad=it},bindings)
                            }
                        }
                    }
                }}
                waitTag("prism_fixture_ready")
                val expectedOptics=policy
                proof.put("policy_eligible",expectedOptics).put("actual_light_palette",lightPalette)
                if(InstrumentationRegistry.getArguments().getString("prism_require_optics")=="true")
                    assertTrue("Requested optics unavailable under actual device/effect policy",expectedOptics)

                fun ready() {
                    waitTag("prism_fixture_ready",25_000)
                    compose.waitUntil(10_000L){!present("prism_avatar")&&present("prism_name")}
                    committedFrame(scenario).recycle()
                }
                val textLabels=listOf("prism_status_label","prism_sim_label","prism_name","prism_number",
                    "call_quiet_label","call_answer_label","call_decline_label")
                val activeLabels=listOf("prism_status_label","prism_sim_label","prism_name","prism_number",
                    "call_timer","call_mute_label","call_keypad_label","call_audio_label","call_audio_subtitle",
                    "call_hold_label","call_add_label","call_end_label")
                val incomingSamples=mutableMapOf<String,JSONObject>()
                fun routeProof(name:String,mode:String):List<JSONObject>{
                    tag("call_audio").assertIsDisplayed().performClick()
                    waitTag("call_port_0")
                    capture(scenario,output,"photo-$name-route-$mode.png").recycle()
                    val optionNodes=compose.onAllNodesWithTag("prism_option_label",useUnmergedTree=true)
                    val count=optionNodes.fetchSemanticsNodes().size
                    assertEquals("Both local audio ports accessible",2,count)
                    val measured=(0 until count).map{index->
                        renderedLabelContrast("route_option_$index",optionNodes[index])
                    }
                    tag("call_sheet_close").performClick();waitTag("call_audio")
                    return measured
                }
                for(name in modes){
                    compose.runOnIdle{media=name;active=false;prefs.glassMode="off"}
                    ready();waitTag("prism_call_plain_backdrop")
                    val off=capture(scenario,output,"photo-$name-off.png")
                    val offContrast=textLabels.map{renderedLabelContrast(it)}
                    val offPatch=sampleMaterialPatch(off)
                    val offBoundary=captionBoundaryJump(scenario,off)
                    val decodeBefore=compose.runOnIdle{decoded[name]?:0}
                    compose.runOnIdle{prefs.glassMode="auto"}
                    if(expectedOptics)waitTag("prism_call_optical_backdrop")else waitTag("prism_call_plain_backdrop")
                    committedFrame(scenario).recycle()
                    val on=capture(scenario,output,"photo-$name-auto.png")
                    val unchanged=delta(off,on,.12f,.18f,.25f,.34f)
                    val faceDifference=delta(off,on,.15f,.75f,.85f,.86f)
                    val onPatch=sampleMaterialPatch(on);incomingSamples[name]=onPatch
                    val onBoundary=captionBoundaryJump(scenario,on)
                    off.recycle();on.recycle()
                    val onContrast=textLabels.map{renderedLabelContrast(it)}
                    val decodeAfter=compose.runOnIdle{decoded[name]?:0}
                    val row=JSONObject().put("source",name).put("outside_delta",unchanged)
                        .put("panel_delta",faceDifference).put("decoded_ready_before",decodeBefore)
                        .put("decoded_ready_after",decodeAfter).put("off_text_contrast",JSONArray(offContrast))
                        .put("on_text_contrast",JSONArray(onContrast))
                        .put("incoming_face_off",offPatch).put("incoming_face_auto",onPatch)
                        .put("incoming_caption_boundary_off",offBoundary).put("incoming_caption_boundary_auto",onBoundary)
                    rows.put(row)
                    assertEquals("Toggle must not decode a different photo",decodeBefore,decodeAfter)
                    assertTrue("Rendered text contrast below 4.5:1 over $name",
                        (offContrast+onContrast).all{it.getBoolean("passes")})
                    assertTrue("Photo outside panel changed between same-source pair",unchanged<4.0)
                    if(expectedOptics)assertTrue("No measurable material change for $name",faceDifference>1.0)
                    tag("call_answer").assertIsDisplayed();tag("call_decline").assertIsDisplayed()

                    // The active console is materially different and carries
                    // more critical text/icons than incoming. Verify same source
                    // and every visible active/route label over all exposures.
                    compose.runOnIdle{active=true;anchor=SystemClock.elapsedRealtime();prefs.glassMode="off"}
                    ready();waitTag("call_end");waitTag("prism_call_plain_backdrop")
                    val activeOff=capture(scenario,output,"photo-$name-active-off.png")
                    val activeOffBoundary=captionBoundaryJump(scenario,activeOff)
                    val activeOffText=activeLabels.map{renderedLabelContrast(it)}+routeProof(name,"off")
                    compose.runOnIdle{prefs.glassMode="auto"}
                    if(expectedOptics)waitTag("prism_call_optical_backdrop")else waitTag("prism_call_plain_backdrop")
                    compose.waitForIdle();committedFrame(scenario).recycle()
                    val activeOn=capture(scenario,output,"photo-$name-active-auto.png")
                    val activeOutside=delta(activeOff,activeOn,.12f,.18f,.25f,.34f)
                    val activePanel=delta(activeOff,activeOn,.13f,.62f,.32f,.70f)
                    val activeOnBoundary=captionBoundaryJump(scenario,activeOn)
                    activeOff.recycle();activeOn.recycle()
                    val activeOnText=activeLabels.map{renderedLabelContrast(it)}+routeProof(name,"auto")
                    row.put("active_outside_delta",activeOutside).put("active_panel_delta",activePanel)
                        .put("active_off_text_contrast",JSONArray(activeOffText))
                        .put("active_on_text_contrast",JSONArray(activeOnText))
                        .put("active_caption_boundary_off",activeOffBoundary).put("active_caption_boundary_auto",activeOnBoundary)
                    assertTrue("Active/route text contrast below 4.5:1 over $name",
                        (activeOffText+activeOnText).all{it.getBoolean("passes")})
                    assertTrue("Active photo effect changed outside region",activeOutside<.05)
                    assertEquals("Active scene must keep same decoded source",decodeBefore,compose.runOnIdle{decoded[name]?:0})
                    if(expectedOptics)assertTrue("Active console has no actual material difference",activePanel>1.0)
                    // Prior actual bright edge jumped 108–126 luma units across
                    // only 6px. A proper fade removes that discontinuity while
                    // all caller labels still pass their actual 4.5:1 samples.
                    val boundaryLimit=when(name){"bright"->25.0;"contrast"->15.0;else->8.0}
                    assertTrue("Caption scrim still cuts across the local source: $name",
                        listOf(offBoundary,onBoundary,activeOffBoundary,activeOnBoundary).all{it<boundaryLimit})
                }
                val spread=incomingSamples.getValue("bright").getDouble("luma")-incomingSamples.getValue("dark").getDouble("luma")
                proof.put("incoming_face_bright_dark_response_luma",spread)
                val color=incomingSamples.getValue("contrast").getDouble("chroma")
                val colorResponse=color-incomingSamples.getValue("bright").getDouble("chroma")
                proof.put("incoming_face_contrast_chroma",color)
                    .put("incoming_face_contrast_bright_chroma_response",colorResponse)
                if(expectedOptics&&Build.VERSION.SDK_INT>=33){
                    // Prior verified material varied only 4.57 in LIGHT and
                    // 30.5 in DARK. Light must transmit substantially more real
                    // exposure difference, not a uniform matte light-grey fill.
                    assertTrue("Glass face lost real exposure variation",spread >= (if(lightPalette)10.0 else 25.0))
                    // Same actual source and blank optical patch: prior premium
                    // material had chroma 7.09 light/6.45 dark, response 3.26/3.39.
                    // Require meaningful recovery of source color, not merely
                    // higher brightness or a uniform colored overlay.
                    assertTrue("Glass still washes source chroma into neutral plastic",
                        color>(if(lightPalette)7.09 else 6.45)*1.20 &&
                        colorResponse>(if(lightPalette)3.26 else 3.39)*1.12)
                }

                compose.runOnIdle{media="video";active=false;prefs.glassMode="auto"}
                ready();if(expectedOptics)waitTag("prism_call_optical_backdrop")
                File(output,"video.ready").writeText("ready\n")
                val autoFrames=(0..7).map{
                    capture(scenario,output,"video-auto-$it.png").let{bitmap->
                        try{signature(bitmap)}finally{bitmap.recycle()}
                    }
                }
                compose.runOnIdle{prefs.glassMode="off"};waitTag("prism_call_plain_backdrop")
                val offFrames=(0..7).map{
                    capture(scenario,output,"video-off-$it.png").let{bitmap->
                        try{signature(bitmap)}finally{bitmap.recycle()}
                    }
                }
                File(output,"video.finished").writeText("finished\n")
                var best=Double.MAX_VALUE;var ai=-1;var oi=-1
                for(a in autoFrames.indices)for(o in offFrames.indices){
                    val d=signatureDelta(autoFrames[a],offFrames[o])
                    if(d<best){best=d;ai=a;oi=o}
                }
                proof.put("video_match",JSONObject().put("auto_frame",ai).put("off_frame",oi)
                    .put("unchanged_region_delta",best).put("policy_eligible",expectedOptics))
                assertTrue("No comparable moving-video phase captured",best<5.0&&ai>=0&&oi>=0)
                File(output,"video-auto-$ai.png").copyTo(File(output,"video-matched-auto.png"),overwrite=true)
                File(output,"video-off-$oi.png").copyTo(File(output,"video-matched-off.png"),overwrite=true)

                compose.runOnIdle{media="contrast";prefs.glassMode="auto";active=true;anchor=SystemClock.elapsedRealtime()}
                ready();waitTag("call_mute")
                val control=tag("call_mute").performScrollTo().assertIsDisplayed()
                val beforeBounds=control.fetchSemanticsNode().boundsInRoot
                val endBefore=tag("call_end").fetchSemanticsNode().boundsInRoot.center
                val windowBounds=control.fetchSemanticsNode().boundsInWindow
                val origin=IntArray(2)
                scenario.onActivity{it.window.decorView.getLocationOnScreen(origin)}
                val screenBounds=Rect(windowBounds.left+origin[0],windowBounds.top+origin[1],
                    windowBounds.right+origin[0],windowBounds.bottom+origin[1])
                val point=screenBounds.center
                val baselineActions=compose.runOnIdle{muteActions}
                val interactionProof=JSONObject().put("gesture","native UiAutomation MotionEvent")
                    .put("capture","actual committed compositor; stepped frames use Compose clock explicitly")
                proof.put("interaction",interactionProof)
                val samples=JSONArray();interactionProof.put("frames",samples)
                File(output,"interaction.ready").writeText("ready\n")
                SystemClock.sleep(900)
                val before=capture(scenario,output,"interaction-before.png")
                fun roiDelta(a:Bitmap,b:Bitmap)=delta(a,b,(screenBounds.left/a.width).coerceIn(.0f,.99f),
                    (screenBounds.top/a.height).coerceIn(.0f,.99f),(screenBounds.right/a.width).coerceIn(.01f,1f),
                    (screenBounds.bottom/a.height).coerceIn(.01f,1f))
                fun change(bitmap:Bitmap)=roiDelta(before,bitmap)
                fun frame(name:String,downAt:Long,controlledMs:Long?=null):Double {
                    val bitmap=capture(scenario,output,name)
                    return try {
                        val d=change(bitmap)
                        samples.put(JSONObject().put("file",name).put("elapsed_monotonic_ms",SystemClock.uptimeMillis()-downAt)
                            .put("controlled_compose_ms",controlledMs).put("pixel_delta",d))
                        d
                    }finally{bitmap.recycle()}
                }
                fun inject(at:Long,action:Int) {
                    val motion=MotionEvent.obtain(at,SystemClock.uptimeMillis(),action,point.x,point.y,0)
                    try {
                        motion.source=InputDevice.SOURCE_TOUCHSCREEN
                        assertTrue("Native gesture event not delivered",inst.uiAutomation.injectInputEvent(motion,true))
                    }finally{motion.recycle()}
                }
                var downAt=0L;var pointerDown=false
                var pressChange=0.0
                val stepped=mutableListOf<Double>()
                try {
                    // Native touch is delivered to the production pointer dispatcher.
                    // Independent test clock steps freeze the renderer only for
                    // intermediate committed frames, not command timing.
                    compose.mainClock.autoAdvance=false
                    downAt=SystemClock.uptimeMillis();inject(downAt,MotionEvent.ACTION_DOWN);pointerDown=true
                    var elapsed=0L
                    for(step in listOf(32L,48L,64L,64L)) {
                        compose.mainClock.advanceTimeBy(step);elapsed+=step
                        stepped+=frame("interaction-step-${elapsed}.png",downAt,elapsed)
                        assertEquals("Action dispatched before native release",baselineActions,compose.runOnIdle{muteActions})
                    }
                    compose.mainClock.autoAdvance=true
                    compose.waitForIdle()
                    pressChange=frame("interaction-pressed.png",downAt)
                    interactionProof.put("press_pixel_delta",pressChange)
                    interactionProof.put("pre_release_action_count",compose.runOnIdle{muteActions}-baselineActions)
                    assertEquals("Native press must not dispatch before release",baselineActions,compose.runOnIdle{muteActions})
                    assertFalse("Mute changed before release",compose.runOnIdle{muted})
                    inject(downAt,MotionEvent.ACTION_UP);pointerDown=false
                    compose.waitUntil(5_000L){muted&&muteActions==baselineActions+1}
                    compose.waitForIdle()
                    val selected=capture(scenario,output,"interaction-after.png")
                    try {
                        interactionProof.put("release_action_count",compose.runOnIdle{muteActions}-baselineActions)
                        interactionProof.put("synthetic_mute_applied",compose.runOnIdle{muted})
                        assertEquals("Mute dispatched more than once",baselineActions+1,compose.runOnIdle{muteActions})
                        // Separate real-time native hold with autoAdvance=true,
                        // no explicit test-clock steps. Its cancellation must
                        // return the actual material and never invoke a click.
                        downAt=SystemClock.uptimeMillis();inject(downAt,MotionEvent.ACTION_DOWN);pointerDown=true
                        SystemClock.sleep(180);compose.waitForIdle()
                        val nativeHeld=capture(scenario,output,"interaction-native-held.png")
                        val nativeDelta=try{roiDelta(selected,nativeHeld)}finally{nativeHeld.recycle()}
                        interactionProof.put("native_held_pixel_delta",nativeDelta)
                            .put("native_hold_elapsed_ms",SystemClock.uptimeMillis()-downAt)
                        assertEquals("Real-time hold invoked action",baselineActions+1,compose.runOnIdle{muteActions})
                        inject(downAt,MotionEvent.ACTION_CANCEL);pointerDown=false
                        compose.waitForIdle()
                        val cancelled=capture(scenario,output,"interaction-cancelled.png")
                        val cancelDelta=try{roiDelta(selected,cancelled)}finally{cancelled.recycle()}
                        interactionProof.put("cancel_return_pixel_delta",cancelDelta)
                        interactionProof.put("cancel_action_count",compose.runOnIdle{muteActions}-baselineActions-1)
                        assertEquals("Cancelled native touch invoked action",baselineActions+1,compose.runOnIdle{muteActions})
                        if(expectedOptics){
                            assertTrue("Real-time native held material did not respond",nativeDelta>.15)
                            assertTrue("Cancelled visual press did not return",cancelDelta<.15)
                        }
                    }finally{selected.recycle()}
                }finally{
                    if(pointerDown)runCatching{inject(downAt,MotionEvent.ACTION_CANCEL)}
                    compose.mainClock.autoAdvance=true
                    before.recycle()
                    File(output,"interaction.finished").writeText("finished\n")
                }
                val bounds=control.fetchSemanticsNode().boundsInRoot
                val endAfter=tag("call_end").fetchSemanticsNode().boundsInRoot.center
                val density=context.resources.displayMetrics.density
                assertTrue("Control shifted on interaction",abs(bounds.center.x-beforeBounds.center.x)<=density&&
                    abs(bounds.center.y-beforeBounds.center.y)<=density)
                assertTrue("Hangup shifted on interaction",abs(endAfter.x-endBefore.x)<=density&&abs(endAfter.y-endBefore.y)<=density)
                if(expectedOptics) {
                    assertTrue("No measurable pressed material response",pressChange>.15)
                    assertTrue("No actual rendered intermediate press state",stepped.any{it>.05&&it<pressChange-.05})
                }
            }
            proof.put("complete",true)
        } finally {
            prefs.glassMode=oldGlass;prefs.themeMode=oldTheme
            photos.values.forEach{it.delete()};mp4.delete()
            File(output,"proof.json").writeText(proof.toString(2))
        }
    }

    /** Independent compact/large-font native touch gate. No call, SMS, media or
     * private content. Exercise cancellation and proximity without intercepting
     * the actual Material action, then prove one valid touch still works. */
    @Test fun nativeCallControlCancellationAtCurrentFont() {
        assumeTrue(Build.HARDWARE in setOf("ranchu","goldfish"))
        val prefs=MediaPreferences(context)
        val previous=prefs.glassMode
        val output=File(context.cacheDir,"prism-press-geometry").apply{mkdirs()}
        val proof=JSONObject().put("font_scale",context.resources.configuration.fontScale)
            .put("viewport_width_dp",context.resources.configuration.screenWidthDp)
            .put("viewport_height_dp",context.resources.configuration.screenHeightDp)
        var count by mutableIntStateOf(0)
        var muted by mutableStateOf(false)
        var near by mutableStateOf(false)
        var keypad by mutableStateOf(false)
        val current=fixture().copy(state=Call.STATE_ACTIVE,connectedElapsed=SystemClock.elapsedRealtime())
        try {
            prefs.glassMode="auto"
            ActivityScenario.launch<MainActivity>(Intent(context,MainActivity::class.java)).use{scenario->
                scenario.onActivity{it.setContent{DarkLinePhoneTheme{
                    CallScreen(LiveSnapshot(calls=listOf(current),muted=muted,
                        ports=listOf(AudioPort("phone","Phone")),selectedPort="phone",canAdd=true),
                        keypad,false,{keypad=it},CallScreenBindings(action={_,action->
                            if(action=="mute"){count++;muted=!muted}
                        },digit={_,_->},route={},addCall={},carrierVideo={},chooseLine={},simulated=true,
                            callerCard={},portrait={},incomingBackdrop={},mediaPresent={false}),proximityProtected=near)
                }}}
                waitTag("call_end")
                val end=tag("call_end").fetchSemanticsNode().boundsInRoot.center
                fun location():androidx.compose.ui.geometry.Offset {
                    val tile=tag("call_mute").performScrollTo().assertIsDisplayed().fetchSemanticsNode().boundsInWindow
                    val origin=IntArray(2)
                    scenario.onActivity{it.window.decorView.getLocationOnScreen(origin)}
                    return androidx.compose.ui.geometry.Offset(tile.center.x+origin[0],tile.center.y+origin[1])
                }
                fun event(at:Long,action:Int,point:androidx.compose.ui.geometry.Offset){
                    val motion=MotionEvent.obtain(at,SystemClock.uptimeMillis(),action,point.x,point.y,0)
                    try{motion.source=InputDevice.SOURCE_TOUCHSCREEN
                        assertTrue(inst.uiAutomation.injectInputEvent(motion,true))
                    }finally{motion.recycle()}
                }
                fun down(point:androidx.compose.ui.geometry.Offset):Long =
                    SystemClock.uptimeMillis().also{event(it,MotionEvent.ACTION_DOWN,point)}
                var point=location();var time=down(point)
                try{
                    compose.waitForIdle();assertEquals(0,compose.runOnIdle{count})
                    event(time,MotionEvent.ACTION_CANCEL,point);compose.waitForIdle()
                    assertEquals("Cancelled touch dispatched command",0,compose.runOnIdle{count})
                }finally{runCatching{event(time,MotionEvent.ACTION_CANCEL,point)}}
                // Moving beyond the tile's slop/visible bounds is a scroll or
                // cancellation, not a tap on a different action.
                point=location();time=down(point)
                val density=context.resources.displayMetrics.density
                val remote=point.copy(y=(point.y-80f*density).coerceAtLeast(1f))
                try {
                    event(time,MotionEvent.ACTION_MOVE,remote);compose.waitForIdle()
                    event(time,MotionEvent.ACTION_UP,remote);compose.waitForIdle()
                    assertEquals("Moved/scroll touch dispatched command",0,compose.runOnIdle{count})
                }finally{runCatching{event(time,MotionEvent.ACTION_CANCEL,remote)}}
                // Enter real production protection while a physical touch is held.
                point=location();time=down(point)
                try {
                    compose.runOnIdle{near=true};compose.waitForIdle()
                    event(time,MotionEvent.ACTION_UP,point);compose.waitForIdle()
                    assertEquals("Proximity transition dispatched held touch",0,compose.runOnIdle{count})
                }finally{
                    runCatching{event(time,MotionEvent.ACTION_CANCEL,point)}
                    compose.runOnIdle{near=false}
                }
                point=location();time=down(point)
                try{
                    SystemClock.sleep(120);compose.waitForIdle()
                    assertEquals("Valid touch dispatched before release",0,compose.runOnIdle{count})
                    event(time,MotionEvent.ACTION_UP,point)
                    compose.waitUntil(5_000L){count==1&&muted}
                    assertEquals(1,compose.runOnIdle{count})
                }finally{runCatching{event(time,MotionEvent.ACTION_CANCEL,point)}}
                val after=tag("call_end").fetchSemanticsNode().boundsInRoot.center
                assertTrue("Pinned hangup moved",abs(after.x-end.x)<=density&&abs(after.y-end.y)<=density)
                proof.put("cancelled_dispatches",0).put("valid_dispatches",compose.runOnIdle{count})
                    .put("end_dx_dp",(after.x-end.x)/density).put("end_dy_dp",(after.y-end.y)/density)
                    .put("passed",true)
                capture(scenario,output,"settled.png").recycle()
            }
        }finally{
            prefs.glassMode=previous
            File(output,"proof.json").writeText(proof.toString(2))
        }
    }

    private companion object { const val VIDEO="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" }
}
