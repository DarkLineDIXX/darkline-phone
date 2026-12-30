// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.role.RoleManager
import android.content.ContentProviderOperation
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.CallLog
import android.provider.ContactsContract
import android.provider.ContactsContract.RawContacts
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.telecom.TelecomManager
import android.view.PixelCopy
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.R
import com.darkline.phone.telecom.tr
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Production Activity entry; no actual dialing and no personal providers. */
@RunWith(AndroidJUnit4::class)
class PrismHomeFlowAndroidTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val instrument get()=InstrumentationRegistry.getInstrumentation()
    private val c get()=instrument.targetContext
    private val automation get()=instrument.uiAutomation
    private fun count(uri:Uri,id:String):Int=c.contentResolver.query(uri,arrayOf(id),null,null,null)?.use{it.count}
        ?: error("Provider cursor unavailable")

    private fun fixture(name:String,number:String):Uri {
        val ops=arrayListOf(
            ContentProviderOperation.newInsert(RawContacts.CONTENT_URI).withValue(RawContacts.ACCOUNT_NAME,null).withValue(RawContacts.ACCOUNT_TYPE,null).build(),
            ContentProviderOperation.newInsert(Data.CONTENT_URI).withValueBackReference(Data.RAW_CONTACT_ID,0)
                .withValue(Data.MIMETYPE,StructuredName.CONTENT_ITEM_TYPE).withValue(StructuredName.DISPLAY_NAME,name).build(),
            ContentProviderOperation.newInsert(Data.CONTENT_URI).withValueBackReference(Data.RAW_CONTACT_ID,0)
                .withValue(Data.MIMETYPE,Phone.CONTENT_ITEM_TYPE).withValue(Phone.NUMBER,number).withValue(Phone.TYPE,Phone.TYPE_MOBILE).build(),
        )
        return c.contentResolver.applyBatch(ContactsContract.AUTHORITY,ops).first().uri ?: error("Fixture not inserted")
    }

    private fun <T> writeFixtures(block:()->T):T {
        automation.adoptShellPermissionIdentity(Manifest.permission.WRITE_CONTACTS)
        try{return block()}finally{automation.dropShellPermissionIdentity()}
    }
    private fun nativeTab(title:Int):AccessibilityNodeInfo? {
        val root=automation.rootInActiveWindow ?: return null
        val nodes=ArrayDeque<AccessibilityNodeInfo>();nodes.add(root)
        while(nodes.isNotEmpty()){
            val node=nodes.removeFirst()
            if(node.isVisibleToUser && node.contentDescription?.toString()==c.getString(title) &&
                node.className?.toString()=="android.widget.Button")return node
            for(i in 0 until node.childCount)node.getChild(i)?.let(nodes::add)
        }
        return null
    }
    private fun tapTab(title:Int){
        ui.waitUntil(10_000L){nativeTab(title)?.isClickable==true}
        assertTrue(nativeTab(title)!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }
    private fun waitTab(title:Int){ui.waitUntil(10_000L){nativeTab(title)?.isSelected==true}}

    private fun capture(scenario:ActivityScenario<MainActivity>,name:String) {
        ui.waitForIdle()
        val done=CountDownLatch(1);var status=PixelCopy.ERROR_UNKNOWN;lateinit var image:Bitmap
        scenario.onActivity{activity->
            val d=activity.window.decorView
            assertTrue(d.width>0&&d.height>0)
            image=Bitmap.createBitmap(d.width,d.height,Bitmap.Config.ARGB_8888)
            PixelCopy.request(activity.window,image,{status=it;done.countDown()},Handler(Looper.getMainLooper()))
        }
        assertTrue(done.await(10,TimeUnit.SECONDS));assertEquals(PixelCopy.SUCCESS,status)
        val dir=File(c.cacheDir,"prism-ux-evidence")
        assertTrue(dir.isDirectory || dir.mkdirs())
        File(dir,name).outputStream().use{assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,it))}
        image.recycle()
    }

    @Test fun nativeDockKeypadReturnAndSearchContext() {
        assertTrue("Disposable emulator only",Build.HARDWARE in setOf("ranchu","goldfish"))
        assertTrue(c.getSystemService(RoleManager::class.java)!!.isRoleHeld(RoleManager.ROLE_DIALER))
        assertEquals(PackageManager.PERMISSION_GRANTED,c.checkSelfPermission(Manifest.permission.READ_CONTACTS))
        assertEquals(PackageManager.PERMISSION_GRANTED,c.checkSelfPermission(Manifest.permission.READ_CALL_LOG))
        assertEquals("Refuse any pre-existing contact data",0,count(ContactsContract.Contacts.CONTENT_URI,ContactsContract.Contacts._ID))
        assertEquals("Refuse any pre-existing call log",0,count(CallLog.Calls.CONTENT_URI,CallLog.Calls._ID))
        assertFalse(c.getSystemService(TelecomManager::class.java)!!.isInCall)
        val prefs=c.getSharedPreferences(LegalAcknowledgement.PREFS,Context.MODE_PRIVATE)
        val had=prefs.contains(LegalAcknowledgement.KEY)
        val previous=LegalAcknowledgement.currentRevision(c)
        val raws=mutableListOf<Uri>()
        val last="Prism Fixture 24"
        try {
            assertTrue(LegalAcknowledgement.acknowledge(c))
            writeFixtures {
                for(i in 1..24)raws+=fixture("Prism Fixture "+i.toString().padStart(2,'0'),"+120255501"+i.toString().padStart(2,'0'))
            }
            ui.waitUntil(10_000L){count(ContactsContract.Contacts.CONTENT_URI,ContactsContract.Contacts._ID)==24}
            ActivityScenario.launch(MainActivity::class.java).use{scenario->
                waitTab(R.string.ui_recent)
                capture(scenario,"U01-native-history.png")
                tapTab(R.string.ui_contacts);waitTab(R.string.ui_contacts)
                ui.waitUntil(10_000L){ui.onAllNodes(hasTestTag("prism_contacts_list")).fetchSemanticsNodes().isNotEmpty()}
                ui.waitUntil(10_000L){runCatching {
                    ui.onNodeWithTag("prism_contacts_list").performScrollToNode(hasText(last));true
                }.getOrDefault(false)}
                val lastRow=ui.onNodeWithText(last)
                lastRow.assertIsDisplayed()
                val old=lastRow.fetchSemanticsNode().boundsInRoot
                val dock=ui.onNodeWithTag("prism_navigation_dock").fetchSemanticsNode().boundsInRoot
                assertTrue("Last contact fully above dock",old.bottom<=dock.top)
                capture(scenario,"U02-native-contacts-before-pad.png")
                tapTab(R.string.ui_keypad)
                ui.onNodeWithTag("prism_dialpad_sheet").assertIsDisplayed()
                capture(scenario,"U02-native-dialpad.png")
                assertTrue(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                waitTab(R.string.ui_contacts)
                lastRow.assertIsDisplayed()
                val after=lastRow.fetchSemanticsNode().boundsInRoot
                val dp=c.resources.displayMetrics.density
                assertTrue("Restored contact scroll (pixel difference <= 1dp)",kotlin.math.abs(old.top-after.top)<=dp)
                val dockAfter=ui.onNodeWithTag("prism_navigation_dock").fetchSemanticsNode().boundsInRoot
                assertTrue(after.bottom<=dockAfter.top)
                capture(scenario,"U02-native-contacts-after-pad.png")

                // Actual app search, not a fixture-only query component. Return from
                // contact detail to the same query and three-facet result surface.
                ui.onNode(hasText(c.tr("Search contacts","Поиск контактов")) and hasClickAction()).performClick()
                ui.onNodeWithTag("prism_search_field").performTextReplacement(last)
                val result=hasText(last,substring=false) and hasClickAction() and !hasSetTextAction()
                ui.waitUntil(10_000L){ui.onAllNodes(result).fetchSemanticsNodes().isNotEmpty()}
                ui.onNodeWithTag("prism_search_facet_1").performClick()
                capture(scenario,"U04-native-search.png")
                ui.onNode(result).performClick()
                ui.waitUntil(10_000L){ui.onAllNodes(hasTestTag("contact_portrait")).fetchSemanticsNodes().isNotEmpty()}
                assertTrue(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                ui.onNodeWithTag("prism_search_field").assertTextContains(last)
                ui.onNodeWithTag("prism_search_facet_1").assertIsSelected()

                // The archive retains category, but the covered secure screen is
                // unmounted; never request a screenshot or retain authentication.
                ui.onNodeWithContentDescription(c.getString(R.string.ui_back)).performClick()
                waitTab(R.string.ui_contacts)
                tapTab(R.string.ui11_answer_tab);waitTab(R.string.ui11_answer_tab)
                val messages=c.tr("Messages","Сообщения")
                ui.onNodeWithText(messages).performClick()
                ui.onNodeWithText(messages).assertIsSelected()
                tapTab(R.string.ui_keypad)
                ui.onNodeWithTag("prism_dialpad_sheet").assertIsDisplayed()
                assertTrue(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                waitTab(R.string.ui11_answer_tab)
                ui.onNodeWithText(messages).assertIsSelected()
            }
            assertFalse(c.getSystemService(TelecomManager::class.java)!!.isInCall)
            assertEquals(0,count(CallLog.Calls.CONTENT_URI,CallLog.Calls._ID))
        }finally{
            try{
                writeFixtures{
                    val failures=mutableListOf<Throwable>()
                    raws.forEach{runCatching{c.contentResolver.delete(it,null,null)}.exceptionOrNull()?.let(failures::add)}
                    if(failures.isNotEmpty())throw AssertionError("Synthetic fixture cleanup failed").apply{failures.forEach(::addSuppressed)}
                }
            }finally{
                val edit=prefs.edit();if(had)edit.putInt(LegalAcknowledgement.KEY,previous)else edit.remove(LegalAcknowledgement.KEY)
                assertTrue(edit.commit())
            }
        }
    }
}
