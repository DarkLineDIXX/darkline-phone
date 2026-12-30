// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.contactdetail

import android.content.ContentUris
import android.content.Intent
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
                portrait.performScrollToIndex(0);ui.onNodeWithTag("contact_edit").performClick();assertEquals(second,edited.get())
            }
        }finally{resolver.delete(ContentUris.withAppendedId(RawContacts.CONTENT_URI,raw),null,null)}
    }
}
