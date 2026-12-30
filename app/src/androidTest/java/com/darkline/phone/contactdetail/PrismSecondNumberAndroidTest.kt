// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.contactdetail

import android.content.ContentUris
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.ui.graphics.asAndroidBitmap
import java.io.File
import java.io.ByteArrayOutputStream
import android.os.Build
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.media.DarkLinePhoneTheme
import com.darkline.phone.ui.ContactNumber
import com.darkline.phone.ui.MainActivity
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the actual interactive portrait and SIM/call callbacks without placing a SIM call. */
@RunWith(AndroidJUnit4::class)
class PrismSecondNumberAndroidTest {
    @get:Rule val ui=createEmptyComposeRule()
    @Test fun workRowCarriesExactNumberIntoCallSimAndEditor(){
        val c=InstrumentationRegistry.getInstrumentation().targetContext
        val resolver=c.contentResolver
        assertTrue(Build.HARDWARE in setOf("ranchu","goldfish"))
        val mobile="+12025550188";val work="+12025550189";val label="Алексей Примеров"
        val before=resolver.query(Phone.CONTENT_URI,arrayOf(Phone._ID),Phone.NUMBER+" IN (?,?)",arrayOf(mobile,work),null)!!.use{it.count}
        assertEquals(0,before)
        val repo=ContactRepository(c);val draft=ContactDraft(listOf(
            ContactDraftField.fresh(ContactFieldKind.NAME,mapOf(Data.DATA1 to label)),
            ContactDraftField.fresh(ContactFieldKind.PHONE,mapOf(Data.DATA1 to mobile,Data.DATA2 to Phone.TYPE_MOBILE.toString())),
            ContactDraftField.fresh(ContactFieldKind.PHONE,mapOf(Data.DATA1 to work,Data.DATA2 to Phone.TYPE_WORK.toString()))))
        val raw=(repo.create(repo.localSource(),draft) as ContactSave.Stored).rawId
        try{
            val cols=arrayOf(Phone._ID,Phone.CONTACT_ID,Phone.LOOKUP_KEY,Phone.NUMBER)
            val numbers=resolver.query(Phone.CONTENT_URI,cols,Phone.RAW_CONTACT_ID+"=?",arrayOf(raw.toString()),null)!!.use{cur->
                buildList{while(cur.moveToNext())add(ContactNumber(cur.getLong(0),cur.getLong(1),cur.getString(2),label,cur.getString(3),null,false))}
            }
            val first=numbers.single{it.number==mobile};val second=numbers.single{it.number==work}
            val called=AtomicReference<ContactNumber>();val sim=AtomicReference<ContactNumber>();val edited=AtomicReference<ContactNumber>()
            val isRu=c.resources.configuration.locales[0].language=="ru"
            ActivityScenario.launch<MainActivity>(Intent(c,MainActivity::class.java).setAction(Intent.ACTION_DIAL)).use{frame->
                frame.onActivity{activity->activity.setContent{DarkLinePhoneTheme{
                    InternalContactDetail(activity,first,numbers,onDial={fail("Untyped dial callback")},onCopy={},onProvider={_,_->},
                        onSim=sim::set,onEdit={fail("Untyped edit callback")},onDialContact=called::set,onEditContact=edited::set)
                }}}
                ui.waitUntil(10000){ui.onAllNodesWithTag("contact_portrait").fetchSemanticsNodes().isNotEmpty()}
                val portrait=ui.onNodeWithTag("contact_portrait")
                val workTag="portrait_number_"+second.id
                portrait.performScrollToNode(hasTestTag(workTag));ui.onNodeWithTag(workTag).performClick()
                ui.onNodeWithText(if(isRu)"Позвонить на этот номер" else "Call this number").performClick()
                assertEquals(second,called.get())
                portrait.performScrollToNode(hasTestTag("portrait_selected_sim"));ui.onNodeWithTag("portrait_selected_sim").performClick()
                assertEquals(second,sim.get())
                portrait.performScrollToIndex(0)
                // The actionable (merged) node itself owns the stable tag and accessibility label.
                ui.onNodeWithTag("contact_edit").assertIsDisplayed().assertHasClickAction()
                    .assertContentDescriptionEquals(if(isRu)"Изменить контакт" else "Edit contact").performClick()
                assertEquals(second,edited.get())
            }
        }finally{resolver.delete(ContentUris.withAppendedId(RawContacts.CONTENT_URI,raw),null,null)}
    }

    /** Provider-backed synthetic photo; a deterministic illustration, not an owner's photo. */
    @Test fun portraitLoadsSyntheticPhotoAndKeepsEditAccessible(){
        val c=InstrumentationRegistry.getInstrumentation().targetContext
        val resolver=c.contentResolver
        assertTrue(Build.HARDWARE in setOf("ranchu","goldfish"))
        val number="+12025550192";val label="Майя Примерова"
        assertEquals(0,resolver.query(Phone.CONTENT_URI,arrayOf(Phone._ID),Phone.NUMBER+"=?",arrayOf(number),null)!!.use{it.count})
        val image=Bitmap.createBitmap(384,384,Bitmap.Config.ARGB_8888)
        val jpeg=try{
            val canvas=Canvas(image);val paint=Paint(Paint.ANTI_ALIAS_FLAG)
            canvas.drawColor(0xFF334E68.toInt())
            paint.color=0xFF739BA9.toInt();canvas.drawCircle(192f,180f,166f,paint)
            paint.color=0xFF453626.toInt();canvas.drawCircle(192f,142f,75f,paint)
            paint.color=0xFFD3A58B.toInt();canvas.drawOval(138f,94f,246f,220f,paint)
            paint.color=0xFF253A4A.toInt();canvas.drawOval(72f,195f,312f,420f,paint)
            paint.color=0xFF433529.toInt();canvas.drawOval(155f,145f,167f,151f,paint);canvas.drawOval(215f,145f,227f,151f,paint)
            ByteArrayOutputStream().use{out->assertTrue(image.compress(Bitmap.CompressFormat.JPEG,90,out));out.toByteArray()}
        }finally{image.recycle()}
        val repo=ContactRepository(c)
        val draft=ContactDraft(listOf(ContactDraftField.fresh(ContactFieldKind.NAME,mapOf(Data.DATA1 to label)),
            ContactDraftField.fresh(ContactFieldKind.PHONE,mapOf(Data.DATA1 to number,Data.DATA2 to Phone.TYPE_MOBILE.toString()))),
            photo=ContactPhotoChange.Replace(jpeg))
        val raw=(repo.create(repo.localSource(),draft) as ContactSave.Stored).rawId
        try{
            val row=resolver.query(Phone.CONTENT_URI,arrayOf(Phone._ID,Phone.CONTACT_ID,Phone.LOOKUP_KEY),Phone.RAW_CONTACT_ID+"=?",arrayOf(raw.toString()),null)!!.use{cur->
                assertTrue(cur.moveToFirst());ContactNumber(cur.getLong(0),cur.getLong(1),cur.getString(2),label,number,null,false)
            }
            ActivityScenario.launch<MainActivity>(Intent(c,MainActivity::class.java).setAction(Intent.ACTION_DIAL)).use{frame->
                frame.onActivity{activity->activity.setContent{DarkLinePhoneTheme{
                    InternalContactDetail(activity,row,listOf(row),onDial={fail("No real call permitted")},onCopy={},onProvider={_,_->},onEdit={})
                }}}
                ui.waitUntil(15_000){ui.onAllNodesWithTag("portrait_contact_photo",useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()}
                ui.onNodeWithTag("contact_edit").assertIsDisplayed().assertHasClickAction()
                val imageFrame=ui.onRoot().captureToImage().asAndroidBitmap()
                val dir=File(c.filesDir,"prism-u03").apply{mkdirs()}
                File(dir,"04-synthetic-photo.png").outputStream().use{assertTrue(imageFrame.compress(Bitmap.CompressFormat.PNG,100,it))}
            }
        }finally{resolver.delete(ContentUris.withAppendedId(RawContacts.CONTENT_URI,raw),null,null)}
    }
}
