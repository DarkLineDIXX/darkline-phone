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
import java.io.File
import kotlin.math.pow
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual rendered editor with a disposable provider fixture; no contact edits or calls. */
@RunWith(AndroidJUnit4::class)
class ContactEditorThemeAndroidTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val ctx get()=InstrumentationRegistry.getInstrumentation().targetContext
    private fun channel(value:Int):Double {
        val n=value/255.0
        return if(n<=.04045)n/12.92 else ((n+.055)/1.055).pow(2.4)
    }
    private fun lum(p:Int)=.2126*channel(Color.red(p))+.7152*channel(Color.green(p))+.0722*channel(Color.blue(p))
    private fun ratio(a:Int,b:Int):Double {val x=lum(a);val y=lum(b);return (maxOf(x,y)+.05)/(minOf(x,y)+.05)}
    private fun evidence(tag:String):JSONObject {
        val node=ui.onNodeWithTag(tag,useUnmergedTree=true).assertIsDisplayed()
        val copy=requireNotNull(node.captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888,false))
        try{
            val pixels=IntArray(copy.width*copy.height)
            copy.getPixels(pixels,0,copy.width,0,0,copy.width,copy.height)
            val bg=pixels.asSequence().groupingBy{it}.eachCount().maxBy{it.value}.key
            val ratios=pixels.asSequence().distinct().associateWith{ratio(bg,it)}
            val qualifying=pixels.count{(ratios[it]?:0.0)>=4.5}
            val required=maxOf(8,minOf(64,pixels.size/500))
            return JSONObject().put("tag",tag).put("peak_contrast",ratios.values.maxOrNull()?:1.0)
                .put("ink_pixels_4_5",qualifying).put("required_pixels",required).put("passes",qualifying>=required)
        }finally{copy.recycle()}
    }
    @Test fun editorLabelsAreReadableInLightDarkAndAmoled(){
        assertTrue(Build.HARDWARE in setOf("ranchu","goldfish"))
        val resolver=ctx.contentResolver
        val number="+12025550191";val label="Алексей Примеров"
        assertEquals(0,resolver.query(Phone.CONTENT_URI,arrayOf(Phone._ID),Phone.NUMBER+"=?",arrayOf(number),null)!!.use{it.count})
        val prefs=MediaPreferences(ctx)
        val previous=prefs.themeMode
        val output=File(ctx.cacheDir,"prism-contact-theme-proof").apply{mkdirs()}
        val results=JSONArray();val failures=mutableListOf<String>()
        val repo=ContactRepository(ctx)
        val raw=(repo.create(repo.localSource(),ContactDraft(listOf(
            ContactDraftField.fresh(ContactFieldKind.NAME,mapOf(Data.DATA1 to label)),
            ContactDraftField.fresh(ContactFieldKind.PHONE,mapOf(Data.DATA1 to number,Data.DATA2 to Phone.TYPE_MOBILE.toString()))))) as ContactSave.Stored).rawId
        try{
            val contact=resolver.query(Phone.CONTENT_URI,arrayOf(Phone._ID,Phone.CONTACT_ID,Phone.LOOKUP_KEY),
                Phone.RAW_CONTACT_ID+"=?",arrayOf(raw.toString()),null)!!.use{cur->
                assertTrue(cur.moveToFirst());ContactNumber(cur.getLong(0),cur.getLong(1),cur.getString(2),label,number,null,false)
            }
            for(theme in listOf("light","dark","amoled")){
                // Commit synchronously so Activity startup observes the tested theme.
                assertTrue(prefs.prefs.edit().putString("theme_mode",theme).commit())
                ActivityScenario.launch<MainActivity>(Intent(ctx,MainActivity::class.java).setAction(Intent.ACTION_DIAL)).use{frame->
                    frame.onActivity{a->a.setContent{DarkLinePhoneTheme{InternalContactEditor(a,contact,null,{},{fail("Not saved in a contrast audit")})}}}
                    ui.waitUntil(15000){ui.onAllNodesWithTag("contact_phone_field").fetchSemanticsNodes().isNotEmpty()}
                    ui.onNodeWithTag("contact_save").assertIsEnabled()
                    val values=JSONArray()
                    val row=JSONObject().put("theme",theme).put("elements",values);results.put(row)
                    for(tag in listOf("contact_editor_title","contact_editor_cancel","contact_editor_save_label",
                        "contact_editor_storage_label","contact_editor_storage_value","contact_editor_phones_title")){
                        val measured=evidence(tag)
                        values.put(measured);if(!measured.getBoolean("passes"))failures.add("$theme:$tag")
                    }
                    val image=ui.onRoot().captureToImage().asAndroidBitmap()
                    File(output,"$theme-editor.png").outputStream().use{assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,it))}
                }
            }
        }finally{
            assertTrue(prefs.prefs.edit().putString("theme_mode",previous).commit())
            resolver.delete(ContentUris.withAppendedId(RawContacts.CONTENT_URI,raw),null,null)
            File(output,"proof.json").writeText(JSONObject().put("sampled_actual_pixels",true)
                .put("minimum_text_contrast",4.5).put("themes",results).put("failures",JSONArray(failures)).toString(2))
        }
        assertTrue("Unreadable actual editor label: "+failures.joinToString(),failures.isEmpty())
    }
}
