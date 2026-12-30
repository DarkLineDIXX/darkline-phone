// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.contactdetail

import android.content.ContentUris
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.LinearGradient
import android.graphics.RadialGradient
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import androidx.activity.compose.setContent
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.media.DarkLinePhoneTheme
import com.darkline.phone.media.MediaPreferences
import com.darkline.phone.ui.ContactNumber
import com.darkline.phone.ui.MainActivity
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.pow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Disposable provider-backed luminance fixtures. No external images, calls or user data. */
@RunWith(AndroidJUnit4::class)
class ContactPortraitThemeAndroidTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val ctx get()=InstrumentationRegistry.getInstrumentation().targetContext
    private fun channel(value:Int):Double {
        val n=value/255.0
        return if(n<=.04045)n/12.92 else ((n+.055)/1.055).pow(2.4)
    }
    private fun lum(pixel:Int)=.2126*channel(Color.red(pixel))+.7152*channel(Color.green(pixel))+.0722*channel(Color.blue(pixel))
    private fun ratio(a:Int,b:Int):Double{val x=lum(a);val y=lum(b);return (maxOf(x,y)+.05)/(minOf(x,y)+.05)}
    private fun pixels(tag:String):IntArray {
        val node=ui.onNodeWithTag(tag,useUnmergedTree=true).assertIsDisplayed()
        val copy=requireNotNull(node.captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888,false))
        return try{IntArray(copy.width*copy.height).also{copy.getPixels(it,0,copy.width,0,0,copy.width,copy.height)}}
        finally{copy.recycle()}
    }
    private fun mode(pixels:IntArray)=pixels.asSequence().groupingBy{it}.eachCount().maxBy{it.value}.key
    private fun jpeg(tone:Int):ByteArray {
        val bitmap=Bitmap.createBitmap(384,384,Bitmap.Config.ARGB_8888)
        try{bitmap.eraseColor(Color.rgb(tone,tone,tone))
            return ByteArrayOutputStream().use{out->assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG,95,out));out.toByteArray()}
        }finally{bitmap.recycle()}
    }
    @Test fun brightAndDarkPhotoRetainFaceAndReadableIdentityInThreeThemes(){
        assertTrue(Build.HARDWARE in setOf("ranchu","goldfish"))
        val resolver=ctx.contentResolver;val repo=ContactRepository(ctx)
        val prefs=MediaPreferences(ctx);val original=prefs.themeMode
        val output=File(ctx.cacheDir,"prism-contact-photo-proof").apply{mkdirs()}
        val proof=JSONArray();val failures=mutableListOf<String>()
        try{
            for((fixture,tone) in listOf("bright" to 238,"dark" to 31)){
                val number=if(fixture=="bright")"+12025550193" else "+12025550194"
                val label="Майя Примерова"
                assertEquals(0,resolver.query(Phone.CONTENT_URI,arrayOf(Phone._ID),Phone.NUMBER+"=?",arrayOf(number),null)!!.use{it.count})
                val draft=ContactDraft(listOf(ContactDraftField.fresh(ContactFieldKind.NAME,mapOf(Data.DATA1 to label)),
                    ContactDraftField.fresh(ContactFieldKind.PHONE,mapOf(Data.DATA1 to number,Data.DATA2 to Phone.TYPE_MOBILE.toString()))),
                    photo=ContactPhotoChange.Replace(jpeg(tone)))
                val raw=(repo.create(repo.localSource(),draft) as ContactSave.Stored).rawId
                try{
                    val contact=resolver.query(Phone.CONTENT_URI,arrayOf(Phone._ID,Phone.CONTACT_ID,Phone.LOOKUP_KEY),
                        Phone.RAW_CONTACT_ID+"=?",arrayOf(raw.toString()),null)!!.use{cur->
                        assertTrue(cur.moveToFirst());ContactNumber(cur.getLong(0),cur.getLong(1),cur.getString(2),label,number,null,false)
                    }
                    for(theme in listOf("light","dark","amoled")){
                        assertTrue(prefs.prefs.edit().putString("theme_mode",theme).commit())
                        ActivityScenario.launch<MainActivity>(Intent(ctx,MainActivity::class.java).setAction(Intent.ACTION_DIAL)).use{frame->
                            frame.onActivity{a->a.setContent{DarkLinePhoneTheme{
                                InternalContactDetail(a,contact,listOf(contact),onDial={fail("No carrier call")},onCopy={},onProvider={_,_->},onEdit={},onBack={})
                            }}}
                            ui.waitUntil(15000){ui.onAllNodesWithTag("portrait_photo_clear_zone",useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty() &&
                                ui.onAllNodesWithTag("portrait_identity_ready",useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()}
                            ui.onNodeWithTag("contact_edit").assertIsDisplayed().assertHasClickAction()
                            val central=Color.red(mode(pixels("portrait_photo_clear_zone")))
                            val zoneOk=abs(central-tone)<=5
                            val elements=JSONArray()
                            var bandOk=true
                            for(tag in listOf("portrait_identity_name","portrait_identity_status")){
                                val px=pixels(tag);val background=mode(px)
                                val ratios=px.asSequence().distinct().associateWith{ratio(background,it)}
                                val high=px.count{(ratios[it]?:0.0)>=4.5}
                                val readable=high>=maxOf(8,minOf(64,px.size/500))
                                val bandColor=Color.red(background)
                                // No needless darkening on dark photos; a bright band must retain
                                // at least the lightness needed by text rather than turn black.
                                val adaptiveOk=if(fixture=="dark")abs(bandColor-tone)<=5 else bandColor in 96..114
                                bandOk=bandOk&&adaptiveOk&&readable
                                elements.put(JSONObject().put("tag",tag).put("background_srgb",bandColor)
                                    .put("max_contrast",ratios.values.maxOrNull()?:1.0).put("ink_pixels_4_5",high)
                                    .put("passes",readable).put("adaptive_pass",adaptiveOk))
                            }
                            if(!zoneOk||!bandOk)failures.add("$fixture:$theme")
                            proof.put(JSONObject().put("fixture",fixture).put("theme",theme).put("original_srgb",tone)
                                .put("center_srgb",central).put("center_unchanged",zoneOk).put("identity_pass",bandOk).put("elements",elements))
                            val image=ui.onRoot().captureToImage().asAndroidBitmap()
                            File(output,"$fixture-$theme-portrait.png").outputStream().use{assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,it))}
                        }
                    }
                }finally{resolver.delete(ContentUris.withAppendedId(RawContacts.CONTENT_URI,raw),null,null)}
            }
        }finally{
            assertTrue(prefs.prefs.edit().putString("theme_mode",original).commit())
            File(output,"proof.json").writeText(JSONObject().put("sampled_actual_pixels",true).put("minimum_text_contrast",4.5)
                .put("cases",proof).put("failures",JSONArray(failures)).toString(2))
        }
        assertTrue("Photo brightness or identity contrast failed: "+failures.joinToString(),failures.isEmpty())
    }

    /** Same illustrated face, lighting/exposure changed only in fixture generation.
     * Broad gradients and a recognizable face exercise real crop and local scrim,
     * not just the independent flat-color luminance test above. */
    private fun illustratedJpeg(bright:Boolean):ByteArray {
        val bitmap=Bitmap.createBitmap(384,384,Bitmap.Config.ARGB_8888)
        try{
            val canvas=Canvas(bitmap);val paint=Paint(Paint.ANTI_ALIAS_FLAG)
            fun color(r:Int,g:Int,b:Int)=if(bright)Color.rgb(r,g,b) else Color.rgb((r*.33).toInt(),(g*.33).toInt(),(b*.33).toInt())
            fun fill(r:Int,g:Int,b:Int){paint.shader=null;paint.color=color(r,g,b)}
            paint.shader=LinearGradient(0f,0f,384f,384f,color(231,239,248),color(125,171,195),Shader.TileMode.CLAMP)
            canvas.drawRect(0f,0f,384f,384f,paint)
            fill(202,218,230);canvas.drawCircle(334f,66f,60f,paint)
            fill(187,207,221);canvas.drawRect(20f,34f,63f,278f,paint)
            fill(56,85,112);canvas.drawOval(36f,230f,348f,465f,paint)
            fill(69,53,52);canvas.drawOval(95f,24f,291f,289f,paint)
            fill(182,126,106);canvas.drawRoundRect(166f,198f,218f,281f,24f,24f,paint)
            fill(207,152,129);canvas.drawOval(111f,139f,150f,192f,paint);canvas.drawOval(234f,139f,273f,192f,paint)
            paint.shader=RadialGradient(194f,145f,120f,intArrayOf(color(246,209,180),color(218,163,140),color(182,126,111)),floatArrayOf(0f,.67f,1f),Shader.TileMode.CLAMP)
            canvas.drawOval(129f,66f,255f,251f,paint)
            fill(71,48,45);canvas.drawArc(116f,34f,266f,154f,174f,192f,true,paint)
            canvas.drawOval(117f,73f,145f,180f,paint);canvas.drawOval(241f,71f,267f,174f,paint)
            fill(124,74,61);paint.strokeWidth=3.5f;paint.strokeCap=Paint.Cap.ROUND
            canvas.drawLine(145f,133f,173f,128f,paint);canvas.drawLine(213f,128f,239f,133f,paint)
            fill(245,237,225);canvas.drawOval(145f,143f,173f,155f,paint);canvas.drawOval(211f,143f,239f,155f,paint)
            fill(78,111,105);canvas.drawCircle(160f,149f,5.3f,paint);canvas.drawCircle(224f,149f,5.3f,paint)
            fill(37,39,38);canvas.drawCircle(160f,149f,2.5f,paint);canvas.drawCircle(224f,149f,2.5f,paint)
            fill(202,144,124);canvas.drawOval(187f,157f,197f,190f,paint)
            fill(165,91,92);canvas.drawOval(174f,204f,211f,214f,paint)
            fill(228,165,158);canvas.drawOval(181f,205f,204f,209f,paint)
            fill(242,222,207);canvas.drawCircle(133f,191f,4f,paint);canvas.drawCircle(252f,191f,4f,paint)
            fill(84,115,142);canvas.drawLine(105f,276f,154f,360f,paint);canvas.drawLine(279f,276f,230f,360f,paint)
            fill(42,67,94);canvas.drawRect(36f,353f,348f,384f,paint)
            return ByteArrayOutputStream().use{out->assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG,95,out));out.toByteArray()}
        }finally{bitmap.recycle()}
    }
    private fun diff(a:Int,b:Int):Int=maxOf(abs(Color.red(a)-Color.red(b)),abs(Color.green(a)-Color.green(b)),abs(Color.blue(a)-Color.blue(b)))

    /** Compare displayed central face pixels with the exact locally decoded provider photo.
     * Use the same center-crop mapping as ContentScale.Crop. Skip sharp-edge samples
     * where interpolation introduces harmless subpixel differences; require actual
     * face-area samples as well as the full untouched central zone. */
    private fun clearZoneEvidence(reference:Bitmap):JSONObject {
        val imageNode=ui.onNodeWithTag("portrait_contact_photo",useUnmergedTree=true).fetchSemanticsNode().boundsInRoot
        val zoneNode=ui.onNodeWithTag("portrait_photo_clear_zone",useUnmergedTree=true)
        val zone=zoneNode.fetchSemanticsNode().boundsInRoot
        val shown=requireNotNull(zoneNode.captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888,false))
        try{
            val scale=maxOf(imageNode.width/reference.width,imageNode.height/reference.height)
            val left=imageNode.left+(imageNode.width-reference.width*scale)/2
            val top=imageNode.top+(imageNode.height-reference.height*scale)/2
            var stable=0;var matched=0;var faceStable=0;var faceMatched=0
            for(iy in 1..12)for(ix in 1..18){
                val px=(ix*shown.width/19).coerceIn(0,shown.width-1)
                val py=(iy*shown.height/13).coerceIn(0,shown.height-1)
                val sx=((zone.left+(px+.5f)*zone.width/shown.width-left)/scale).toInt()
                val sy=((zone.top+(py+.5f)*zone.height/shown.height-top)/scale).toInt()
                if(sx !in 2 until reference.width-2||sy !in 2 until reference.height-2)continue
                val expected=reference.getPixel(sx,sy)
                if((-2..2).any{dx->(-2..2).any{dy->diff(reference.getPixel(sx+dx,sy+dy),expected)>9}})continue
                val actual=shown.getPixel(px,py)
                val match=diff(actual,expected)<=10
                stable++;if(match)matched++
                // Inside the cheeks, away from the eyes/hair and controls.
                val face=sx/reference.width.toFloat() in .42f..0.59f && sy/reference.height.toFloat() in .43f..0.59f
                if(face){faceStable++;if(match)faceMatched++}
            }
            val pass=stable>=40 && faceStable>=4 && matched>=stable*.95 && faceMatched==faceStable
            return JSONObject().put("stable_center_samples",stable).put("matched_center_samples",matched)
                .put("stable_face_samples",faceStable).put("matched_face_samples",faceMatched).put("passes",pass)
        }finally{shown.recycle()}
    }

    @Test fun illustratedPhotoRetainsFaceAndReadableIdentityInThreeThemes(){
        assertTrue(Build.HARDWARE in setOf("ranchu","goldfish"))
        val resolver=ctx.contentResolver;val repo=ContactRepository(ctx)
        val prefs=MediaPreferences(ctx);val original=prefs.themeMode
        val output=File(ctx.cacheDir,"prism-contact-photo-proof-illustrated").apply{mkdirs()}
        val proof=JSONArray();val failures=mutableListOf<String>()
        val targeted=InstrumentationRegistry.getArguments().getString("prism_illustrated_scope")
        require(targeted==null || targeted=="missing_dark_modes")
        val exposures=if(targeted=="missing_dark_modes")listOf(false) else listOf(true,false)
        val themes=if(targeted=="missing_dark_modes")listOf("dark","amoled") else listOf("light","dark","amoled")
        try{
            for(bright in exposures){
                val fixture=if(bright)"bright" else "dark"
                val number=if(bright)"+12025550196" else "+12025550197"
                val label="Майя Примерова"
                assertEquals(0,resolver.query(Phone.CONTENT_URI,arrayOf(Phone._ID),Phone.NUMBER+"=?",arrayOf(number),null)!!.use{it.count})
                val draft=ContactDraft(listOf(ContactDraftField.fresh(ContactFieldKind.NAME,mapOf(Data.DATA1 to label)),
                    ContactDraftField.fresh(ContactFieldKind.PHONE,mapOf(Data.DATA1 to number,Data.DATA2 to Phone.TYPE_MOBILE.toString()))),
                    photo=ContactPhotoChange.Replace(illustratedJpeg(bright)))
                val raw=(repo.create(repo.localSource(),draft) as ContactSave.Stored).rawId
                try{
                    val contact=resolver.query(Phone.CONTENT_URI,arrayOf(Phone._ID,Phone.CONTACT_ID,Phone.LOOKUP_KEY),
                        Phone.RAW_CONTACT_ID+"=?",arrayOf(raw.toString()),null)!!.use{cur->
                        assertTrue(cur.moveToFirst());ContactNumber(cur.getLong(0),cur.getLong(1),cur.getString(2),label,number,null,false)
                    }
                    val snapshot=(repo.load(contact) as ContactRead.Ready).value
                    val decoded=requireNotNull(decodeContactImage(ctx,Uri.parse(requireNotNull(snapshot.photo)),640))
                    try{
                        for(theme in themes){
                            assertTrue(prefs.prefs.edit().putString("theme_mode",theme).commit())
                            ActivityScenario.launch<MainActivity>(Intent(ctx,MainActivity::class.java).setAction(Intent.ACTION_DIAL)).use{frame->
                                frame.onActivity{a->a.setContent{DarkLinePhoneTheme{
                                    InternalContactDetail(a,contact,listOf(contact),onDial={fail("No carrier call")},onCopy={},onProvider={_,_->},onEdit={},onBack={})
                                }}}
                                // The fallback avatar legitimately exposes clear-zone and identity-ready
                                // before the provider image resolves. Require the actual photo too.
                                ui.waitUntil(20000){
                                    ui.onAllNodesWithTag("portrait_contact_photo",useUnmergedTree=true).fetchSemanticsNodes().size==1 &&
                                    ui.onAllNodesWithTag("portrait_photo_clear_zone",useUnmergedTree=true).fetchSemanticsNodes().size==1 &&
                                    ui.onAllNodesWithTag("portrait_identity_ready",useUnmergedTree=true).fetchSemanticsNodes().size==1
                                }
                                ui.onNodeWithTag("contact_edit").assertIsDisplayed().assertHasClickAction()
                                val zone=clearZoneEvidence(decoded)
                                val elements=JSONArray();var contrastOk=true
                                for(tag in listOf("portrait_identity_name","portrait_identity_status")){
                                    val px=pixels(tag);val bg=mode(px)
                                    val ratios=px.asSequence().distinct().associateWith{ratio(bg,it)}
                                    val high=px.count{(ratios[it]?:0.0)>=4.5}
                                    val readable=high>=maxOf(8,minOf(64,px.size/500))
                                    contrastOk=contrastOk&&readable
                                    elements.put(JSONObject().put("tag",tag).put("max_contrast",ratios.values.maxOrNull()?:1.0)
                                        .put("ink_pixels_4_5",high).put("passes",readable))
                                }
                                if(!zone.getBoolean("passes")||!contrastOk)failures.add("$fixture:$theme")
                                proof.put(JSONObject().put("fixture",fixture).put("theme",theme).put("face_and_center",zone)
                                    .put("identity_pass",contrastOk).put("elements",elements))
                                val image=ui.onRoot().captureToImage().asAndroidBitmap()
                                File(output,"$fixture-$theme-portrait.png").outputStream().use{assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,it))}
                            }
                        }
                    }finally{decoded.recycle()}
                }finally{resolver.delete(ContentUris.withAppendedId(RawContacts.CONTENT_URI,raw),null,null)}
            }
        }finally{
            assertTrue(prefs.prefs.edit().putString("theme_mode",original).commit())
            File(output,"proof.json").writeText(JSONObject().put("sampled_actual_pixels",true).put("minimum_text_contrast",4.5)
                .put("fixture_description","Same deterministic illustration with bright and dark exposure; no personal photos")
                .put("scope",targeted?:"all").put("cases",proof).put("failures",JSONArray(failures)).toString(2))
        }
        assertTrue("Illustrated portrait face or text regression: "+failures.joinToString(),failures.isEmpty())
    }
}
