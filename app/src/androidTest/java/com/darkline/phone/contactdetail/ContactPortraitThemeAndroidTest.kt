// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.contactdetail

import android.content.ContentUris
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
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
}
