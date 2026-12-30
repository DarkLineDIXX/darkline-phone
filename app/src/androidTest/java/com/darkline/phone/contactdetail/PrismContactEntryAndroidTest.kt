// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.contactdetail

import android.content.ContentUris
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.R
import com.darkline.phone.ui.MainActivity
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Production entry, isolated AVD only. No ACTION_CALL/SENDTO. Plain synthetic data; no accounts/network.
 * Artifacts are in app-private files/prism-u03. Never capture an owner's address book.
 */
@RunWith(AndroidJUnit4::class)
class PrismContactEntryAndroidTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val instr get()=InstrumentationRegistry.getInstrumentation()
    private val c get()=instr.targetContext
    private val r get()=c.contentResolver
    private val created=mutableListOf<Long>()
    private val name="Алексей Примеров"
    private val mobile="+12025550183"
    private val work="+12025550184"
    private fun rawIds()=r.query(RawContacts.CONTENT_URI,arrayOf(RawContacts._ID),RawContacts.DELETED+"=0",null,null)!!.use{cursor->
        buildSet{while(cursor.moveToNext())add(cursor.getLong(0))}
    }
    private fun seed(n:String,first:String,second:String?=null):Long{
        val repo=ContactRepository(c)
        val fields=mutableListOf(ContactDraftField.fresh(ContactFieldKind.NAME,mapOf(Data.DATA1 to n)),
            ContactDraftField.fresh(ContactFieldKind.PHONE,mapOf(Data.DATA1 to first,Data.DATA2 to Phone.TYPE_MOBILE.toString())))
        if(second!=null)fields+=ContactDraftField.fresh(ContactFieldKind.PHONE,mapOf(Data.DATA1 to second,Data.DATA2 to Phone.TYPE_WORK.toString()))
        return (repo.create(repo.localSource(),ContactDraft(fields)) as ContactSave.Stored).rawId.also{created+=it}
    }
    private fun picture(tag:String){
        assertEquals("Only test fixture raws allowed in a screenshot",created.toSet(),rawIds())
        ui.waitForIdle()
        val roots=ui.onAllNodes(isRoot(),useUnmergedTree=true).fetchSemanticsNodes()
        assertEquals("No system overlay in fixture",1,roots.size)
        val bitmap=ui.onRoot().captureToImage().asAndroidBitmap()
        val dir=File(c.filesDir,"prism-u03").apply{mkdirs()}
        File(dir,tag+".png").outputStream().use{assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}
    }
    private fun nativeTab() {
        val label=c.getString(R.string.ui_contacts)
        var button:AccessibilityNodeInfo?=null
        ui.waitUntil(10000){
            val root=instr.uiAutomation.rootInActiveWindow?:return@waitUntil false
            val stack=java.util.ArrayDeque<AccessibilityNodeInfo>();stack.add(root)
            while(stack.isNotEmpty()){
                val n=stack.removeFirst()
                if(n.packageName?.toString()==c.packageName && n.isVisibleToUser && n.isClickable && n.contentDescription?.toString()==label){button=n;break}
                for(i in 0 until n.childCount)n.getChild(i)?.let(stack::addLast)
            };button!=null
        }
        assertTrue(requireNotNull(button).performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }
    @Test fun directoryPortraitPanelCancelAndExactWorkRoute(){
        assertTrue("Disposable emulator only",Build.HARDWARE in setOf("ranchu","goldfish"))
        assertTrue("Fresh AVD required, refusing to inspect populated books",rawIds().isEmpty())
        assertTrue(ContactRepository(c).canRead()&&ContactRepository(c).canWrite())
        val repo=ContactRepository(c)
        try{
            val raw=seed(name,mobile,work);seed("Вера Примерова","+12025550185")
            val favorite=seed("Борис Примеров","+12025550186")
            r.update(ContentUris.withAppendedId(RawContacts.CONTENT_URI,favorite),android.content.ContentValues().apply{put(RawContacts.STARRED,1)},null,null)
            val rowId=r.query(Data.CONTENT_URI,arrayOf(Data._ID),Data.RAW_CONTACT_ID+"=? AND "+Data.MIMETYPE+"=? AND "+Data.DATA1+"=?",
                arrayOf(raw.toString(),Phone.CONTENT_ITEM_TYPE,work),null)!!.use{assertTrue(it.moveToFirst());it.getLong(0)}
            ActivityScenario.launch<MainActivity>(Intent(c,MainActivity::class.java).setAction(Intent.ACTION_MAIN)).use{
                nativeTab()
                ui.waitUntil(12000){ui.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty()}
                picture("01-directory")
                ui.onNodeWithText(name).performClick()
                ui.waitUntil(12000){ui.onAllNodesWithTag("contact_portrait").fetchSemanticsNodes().isNotEmpty()}
                picture("02-portrait")
                val baseline=InstrumentationRegistry.getArguments().getString("prismBaseline")=="true"
                if(!baseline){
                    ui.onNodeWithTag("contact_portrait").performScrollToNode(hasTestTag("portrait_number_"+rowId))
                    ui.onNodeWithTag("portrait_number_"+rowId).assertIsDisplayed().assertHasClickAction().performTouchInput{click()}
                    val dialogTag="portrait_number_dialog_"+rowId
                    try {
                        ui.waitUntil(10000){ui.onAllNodesWithTag(dialogTag,useUnmergedTree=true).fetchSemanticsNodes().size==1}
                        ui.onNodeWithTag(dialogTag,useUnmergedTree=true).assertIsDisplayed()
                        // The title belongs to the actual work-number dialog. Do not bind a duplicate
                        // text node in the base portrait window hidden by Android's dialog window.
                        ui.onNodeWithTag("portrait_number_dialog_target",useUnmergedTree=true).assertIsDisplayed().assertTextEquals(work)
                        assertEquals("Only fixture contacts allowed",created.toSet(),rawIds())
                        val frame=ui.onNodeWithTag(dialogTag,useUnmergedTree=true).captureToImage().asAndroidBitmap()
                        File(c.filesDir,"prism-u03/04-work-number-dialog.png").outputStream().use{assertTrue(frame.compress(Bitmap.CompressFormat.PNG,100,it))}
                    } catch(failure:Throwable) {
                        // Only synthetic app-root UI may be captured. Rethrow; never substitute a
                        // hidden row or callback for an actual dialog.
                        runCatching{picture("03-chooser-failure-state")}
                        throw failure
                    }
                    // Dismiss the actual chooser and wait for Android's dialog root to disappear.
                    ui.onNodeWithTag("portrait_number_dialog_done").assertIsDisplayed().assertHasClickAction().performTouchInput{click()}
                    ui.waitUntil(10000){ui.onAllNodesWithTag(dialogTag,useUnmergedTree=true).fetchSemanticsNodes().isEmpty()}
                    ui.waitForIdle()
                    ui.onNodeWithTag("contact_portrait").performScrollToIndex(0)
                    ui.waitForIdle()
                }
                val editLabel=if(c.resources.configuration.locales[0].language=="ru")"Изменить контакт" else "Edit contact"
                val editTag=ui.onNodeWithTag("contact_edit",useUnmergedTree=true)
                if(!runCatching{editTag.assertIsDisplayed();true}.getOrDefault(false)){
                    ui.onNodeWithTag("contact_portrait").performScrollToIndex(0)
                }
                ui.waitUntil(10000){
                    ui.onAllNodesWithTag("contact_edit",useUnmergedTree=true).fetchSemanticsNodes().size==1 ||
                        ui.onAllNodesWithContentDescription(editLabel).fetchSemanticsNodes().size==1
                }
                if(!baseline){
                    // Use genuine touch through production semantics, not an injected callback.
                    ui.onNodeWithTag("contact_edit").assertIsDisplayed().assertHasClickAction()
                        .assertContentDescriptionEquals(editLabel).performTouchInput{click()}
                }else if(ui.onAllNodesWithContentDescription(editLabel).fetchSemanticsNodes().size==1 &&
                    ui.onAllNodes(hasContentDescription(editLabel) and hasClickAction()).fetchSemanticsNodes().size==1)
                    ui.onNodeWithContentDescription(editLabel).assertIsDisplayed().performClick()
                else editTag.assertIsDisplayed().performTouchInput{click()}
                try {
                    ui.waitUntil(10000){ui.onAllNodesWithTag("internal_contact_editor",useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()}
                }catch(failure:androidx.compose.ui.test.ComposeTimeoutException){
                    // Keep the failing state available in clean-fixture CI rather than hide a
                    // genuine route regression by retrying the editor action.
                    runCatching{picture("03-editor-failure-state")}
                    throw failure
                }
                ui.waitUntil(10000){ui.onAllNodesWithTag("contact_phone_field",useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()}
                picture("03-editor")
                ui.onAllNodesWithTag("contact_phone_field")[0].performScrollTo().performTextReplacement("+12025550187")
                instr.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                // Back may dismiss the IME first. Click visible Cancel, not an ambiguous translated discard label.
                val cancel=if(c.resources.configuration.locales[0].language=="ru")"Отмена" else "Cancel"
                val discard=if(c.resources.configuration.locales[0].language=="ru")"Отменить" else "Discard"
                if(ui.onAllNodesWithText(discard).fetchSemanticsNodes().isEmpty())ui.onNodeWithText(cancel).performClick()
                ui.onNodeWithText(discard).performClick()
                ui.waitUntil(10_000){ui.onAllNodesWithTag("contact_portrait").fetchSemanticsNodes().isNotEmpty()}
                val numbers=r.query(Phone.CONTENT_URI,arrayOf(Phone.NUMBER),Phone.RAW_CONTACT_ID+"=?",arrayOf(raw.toString()),null)!!.use{cur->
                    buildSet{while(cur.moveToNext())add(cur.getString(0))}
                }
                assertEquals(setOf(mobile,work),numbers)
                val actual=r.query(ContentUris.withAppendedId(RawContacts.CONTENT_URI,raw),arrayOf(RawContacts.ACCOUNT_NAME,RawContacts.ACCOUNT_TYPE,RawContacts.DATA_SET),null,null,null)!!.use{cur->
                    assertTrue(cur.moveToFirst());ContactSource(cur.getString(0),cur.getString(1),cur.getString(2))}
                assertEquals(repo.localSource(),actual)
            }
        }finally{created.asReversed().forEach{r.delete(ContentUris.withAppendedId(RawContacts.CONTENT_URI,it),null,null)}}
    }
}
