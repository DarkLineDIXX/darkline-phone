// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.contactdetail

import android.content.ContentUris
import android.content.Intent
import android.os.Build
import android.provider.ContactsContract.RawContacts
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.Organization
import android.provider.ContactsContract.CommonDataKinds.Website
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.media.DarkLinePhoneTheme
import com.darkline.phone.ui.MainActivity
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ContactEditorAndroidTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver get()=context.contentResolver
    private fun matchingRaws(number:String):Set<Long> = resolver.query(Data.CONTENT_URI,arrayOf(Data.RAW_CONTACT_ID),
        Data.MIMETYPE+"=? AND "+Data.DATA1+"=?",arrayOf(Phone.CONTENT_ITEM_TYPE,number),null)!!.use{c->
        buildSet{while(c.moveToNext())add(c.getLong(0))}
    }
    /** Exercise the real dismissal used by the owner on compact screens before pressing
     * the visible Save button; do not bypass the editor or its save action. */
    private fun dismissIme(frame:ActivityScenario<MainActivity>){
        frame.onActivity{a->WindowCompat.getInsetsController(a.window,a.window.decorView).hide(WindowInsetsCompat.Type.ime())}
        ui.waitForIdle()
    }
    private fun clickSave(frame:ActivityScenario<MainActivity>){
        dismissIme(frame)
        ui.waitUntil(10000L){runCatching{ui.onNodeWithTag("contact_save").assertIsDisplayed();true}.getOrDefault(false)}
        ui.onNodeWithTag("contact_save").assertIsDisplayed().assertHasClickAction().performTouchInput{click()}
    }
    @Test fun nativeEditorCreatesLocalContact(){
        assertTrue(Build.HARDWARE in setOf("ranchu","goldfish"))
        val repo=ContactRepository(context)
        assertTrue(repo.canRead()&&repo.canWrite())
        val number="+12025550127"
        assertTrue("Synthetic number absent before test",matchingRaws(number).isEmpty())
        val saved=AtomicBoolean(false)
        try{
            ActivityScenario.launch<MainActivity>(Intent(context,MainActivity::class.java).setAction(Intent.ACTION_DIAL)).use{frame->
                frame.onActivity{a->a.setContent{DarkLinePhoneTheme{InternalContactEditor(a,null,null,{},{saved.set(true)})}}}
                ui.waitUntil(10_000L){ui.onAllNodesWithTag("contact_first_name").fetchSemanticsNodes().isNotEmpty()}
                ui.onNodeWithTag("contact_first_name").performScrollTo().performTextInput("DarkLineSynthetic121Editor")
                ui.onNodeWithTag("contact_phone_field").performScrollTo().performTextInput(number)
                clickSave(frame)
                ui.waitUntil(15_000L){saved.get()}
                assertEquals(1,matchingRaws(number).size)
            }
        }finally{
            // Only the exact new synthetic number, verified absent before the test.
            matchingRaws(number).forEach{raw->resolver.delete(ContentUris.withAppendedId(RawContacts.CONTENT_URI,raw),null,null)}
        }
    }
    @Test fun nativeEditorSavesDepartmentAndNormalizedSocialLink(){
        assertTrue(Build.HARDWARE in setOf("ranchu","goldfish"))
        val number="+12025550174";assertTrue(matchingRaws(number).isEmpty())
        val saved=AtomicBoolean(false);val ru=context.resources.configuration.locales[0].language=="ru"
        try{
            ActivityScenario.launch<MainActivity>(Intent(context,MainActivity::class.java).setAction(Intent.ACTION_DIAL)).use{frame->
                frame.onActivity{a->a.setContent{DarkLinePhoneTheme{InternalContactEditor(a,null,null,{},{saved.set(true)})}}}
                ui.waitUntil(10000L){ui.onAllNodesWithTag("contact_first_name").fetchSemanticsNodes().isNotEmpty()}
                ui.onNodeWithTag("contact_first_name").performScrollTo().performTextInput("Synthetic department/social")
                ui.onNodeWithTag("contact_phone_field").performScrollTo().performTextInput(number)
                dismissIme(frame)
                ui.onNodeWithTag("contact_add_field").performScrollTo().assertIsDisplayed().performTouchInput{click()}
                ui.onNodeWithText(if(ru) "Организация" else "Organization").performClick()
                ui.onNodeWithTag("contact_department_field").performScrollTo().performTextInput("Synthetic department")
                dismissIme(frame)
                ui.onNodeWithTag("contact_add_field").performScrollTo().assertIsDisplayed().performTouchInput{click()}
                ui.onNodeWithText(if(ru) "Сайт / соцсеть" else "Website / social profile").performClick()
                ui.onNodeWithTag("contact_website_service_picker").performScrollTo().assertIsDisplayed().performTouchInput{click()}
                ui.waitUntil(10000L){ui.onAllNodesWithTag("contact_website_service_TELEGRAM").fetchSemanticsNodes().isNotEmpty()}
                ui.onNodeWithTag("contact_website_service_TELEGRAM").assertIsDisplayed().performTouchInput{click()}
                ui.onNodeWithTag("contact_website_field").performScrollTo().performTextInput("@synthetic_fixture")
                clickSave(frame)
                ui.waitUntil(20000L){saved.get()}
                val raw=matchingRaws(number).single()
                val stored=resolver.query(Data.CONTENT_URI,arrayOf(Data.MIMETYPE,Data.DATA1,Data.DATA3,Data.DATA5),
                    Data.RAW_CONTACT_ID+"=?",arrayOf(raw.toString()),null)!!.use{c->buildList{while(c.moveToNext())add(List(4){c.getString(it)})}}
                assertTrue(stored.any{it[0]==Organization.CONTENT_ITEM_TYPE&&it[3]=="Synthetic department"})
                assertTrue(stored.any{it[0]==Website.CONTENT_ITEM_TYPE&&it[1]=="https://t.me/synthetic_fixture"&&it[2]=="Telegram"})
            }
        }finally{matchingRaws(number).forEach{resolver.delete(ContentUris.withAppendedId(RawContacts.CONTENT_URI,it),null,null)}}
    }
    @Test fun compactPhoneTypePickerWritesSelectedType(){
        assertTrue(Build.HARDWARE in setOf("ranchu","goldfish"))
        val number="+12025550195"
        assertTrue(matchingRaws(number).isEmpty())
        val saved=AtomicBoolean(false)
        try{
            ActivityScenario.launch<MainActivity>(Intent(context,MainActivity::class.java).setAction(Intent.ACTION_DIAL)).use{frame->
                frame.onActivity{a->a.setContent{DarkLinePhoneTheme{InternalContactEditor(a,null,null,{},{saved.set(true)})}}}
                ui.waitUntil(10000L){ui.onAllNodesWithTag("contact_first_name").fetchSemanticsNodes().isNotEmpty()}
                ui.onNodeWithTag("contact_first_name").performScrollTo().performTextInput("Synthetic typed contact")
                ui.onNodeWithTag("contact_phone_field").performScrollTo().performTextInput(number)
                val picker=ui.onNodeWithTag("contact_editor_type_picker",useUnmergedTree=true)
                picker.performScrollTo().assertIsDisplayed().assertHasClickAction().performTouchInput{click()}
                val label=if(context.resources.configuration.locales[0].language=="ru")"Рабочий" else "Work"
                ui.onNodeWithText(label).assertIsDisplayed().performClick()
                clickSave(frame)
                ui.waitUntil(15000L){saved.get()}
                val types=resolver.query(Data.CONTENT_URI,arrayOf(Data.DATA2),Data.MIMETYPE+"=? AND "+Data.DATA1+"=?",
                    arrayOf(Phone.CONTENT_ITEM_TYPE,number),null)!!.use{cursor->buildList{while(cursor.moveToNext())add(cursor.getInt(0))}}
                assertEquals(listOf(Phone.TYPE_WORK),types)
            }
        }finally{matchingRaws(number).forEach{resolver.delete(ContentUris.withAppendedId(RawContacts.CONTENT_URI,it),null,null)}}
    }
}
