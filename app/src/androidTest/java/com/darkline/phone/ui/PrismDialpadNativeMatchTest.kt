// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.Manifest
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.R
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Native app evidence from a disposable emulator and fictional reserved subscriber numbers only. */
@RunWith(AndroidJUnit4::class)
class PrismDialpadNativeMatchTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val instrument get() = InstrumentationRegistry.getInstrumentation()
    private val c get() = instrument.targetContext
    private val automation get() = instrument.uiAutomation
    private fun count(uri: Uri, id: String): Int = c.contentResolver.query(uri, arrayOf(id), null, null, null)?.use { it.count }
        ?: error("Provider cursor unavailable")

    private fun fixture(i: Int): Uri {
        val ops = arrayListOf(
            ContentProviderOperation.newInsert(RawContacts.CONTENT_URI).withValue(RawContacts.ACCOUNT_NAME,null)
                .withValue(RawContacts.ACCOUNT_TYPE,null).build(),
            ContentProviderOperation.newInsert(Data.CONTENT_URI).withValueBackReference(Data.RAW_CONTACT_ID,0)
                .withValue(Data.MIMETYPE,StructuredName.CONTENT_ITEM_TYPE)
                .withValue(StructuredName.DISPLAY_NAME,"Dialpad Fixture " + i.toString().padStart(2,'0')).build(),
            ContentProviderOperation.newInsert(Data.CONTENT_URI).withValueBackReference(Data.RAW_CONTACT_ID,0)
                .withValue(Data.MIMETYPE,Phone.CONTENT_ITEM_TYPE)
                .withValue(Phone.NUMBER,"+1202555010$i").withValue(Phone.TYPE,Phone.TYPE_MOBILE).build(),
        )
        return c.contentResolver.applyBatch(ContactsContract.AUTHORITY,ops).first().uri ?: error("Fixture not inserted")
    }

    private fun <T> writeFixtures(block: () -> T): T {
        automation.adoptShellPermissionIdentity(Manifest.permission.WRITE_CONTACTS)
        try { return block() } finally { automation.dropShellPermissionIdentity() }
    }

    private fun nativeClick(label: String) {
        var selected: AccessibilityNodeInfo?=null
        ui.waitUntil(10_000L) {
            val root = automation.rootInActiveWindow ?: return@waitUntil false
            val nodes=ArrayDeque<AccessibilityNodeInfo>(); nodes.add(root)
            selected=null
            while(nodes.isNotEmpty()) {
                val node=nodes.removeFirst()
                if(node.packageName?.toString()==c.packageName && node.isVisibleToUser && node.isEnabled &&
                    node.isClickable && node.contentDescription?.toString()==label) {
                    selected=node
                    break
                }
                for(i in 0 until node.childCount) node.getChild(i)?.let(nodes::add)
            }
            selected!=null
        }
        assertTrue("Native action $label",requireNotNull(selected).performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    private fun capture(scenario: ActivityScenario<MainActivity>, name: String) {
        ui.waitForIdle()
        val done=CountDownLatch(1); var status=PixelCopy.ERROR_UNKNOWN; lateinit var bitmap: Bitmap
        scenario.onActivity { activity ->
            val decor=activity.window.decorView
            bitmap=Bitmap.createBitmap(decor.width,decor.height,Bitmap.Config.ARGB_8888)
            PixelCopy.request(activity.window,bitmap,{status=it;done.countDown()},Handler(Looper.getMainLooper()))
        }
        assertTrue(done.await(10,TimeUnit.SECONDS)); assertEquals(PixelCopy.SUCCESS,status)
        val dir=File(c.cacheDir,"prism-ux-evidence")
        assertTrue(dir.isDirectory || dir.mkdirs())
        File(dir,"U05-native-$name.png").outputStream().use{assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}
        bitmap.recycle()
    }

    private fun bounds(tag: String): Rect = ui.onNodeWithTag(tag,useUnmergedTree=true).fetchSemanticsNode().boundsInRoot
    private fun present(tag: String) = ui.onAllNodesWithTag(tag,useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty()
    private fun snapshot(): Map<String,Rect> =
        (listOf("1","2","3","4","5","6","7","8","9","*","0","#").map{"dialpad_digit_$it"} +
            listOf("dialpad_number_bar","dialpad_suggestions","dialpad_lines","dialpad_sim_0") +
            (if (present("dialpad_sim_1")) listOf("dialpad_sim_1") else emptyList())).associateWith(::bounds)

    private fun assertStable(before: Map<String,Rect>) {
        val density = c.resources.displayMetrics.density
        val after=snapshot()
        assertEquals(before.keys,after.keys)
        after.forEach { (tag,rect) ->
            val original=requireNotNull(before[tag])
            assertTrue("$tag horizontal drift >1dp",kotlin.math.abs(rect.center.x-original.center.x)<=density+.01f)
            assertTrue("$tag vertical drift >1dp",kotlin.math.abs(rect.center.y-original.center.y)<=density+.01f)
        }
        val grid=bounds("dialpad_grid")
        val topGap=(grid.top-after.getValue("dialpad_number_bar").bottom)/density
        val bottomGap=(after.getValue("dialpad_lines").top-grid.bottom)/density
        assertTrue("Number-to-grid $topGap dp",topGap in -1f..12f)
        assertTrue("Grid-to-SIM $bottomGap dp",bottomGap in -1f..32f)
    }

    private fun awaitMatches(expected: Int) {
        ui.waitUntil(12_000L) {
            runCatching{ ui.onNodeWithTag("dialpad_match_count",useUnmergedTree=true).assertTextEquals(expected.toString()); true }.getOrDefault(false)
        }
    }

    @Test fun nativeTenMatchesStayInPlaceWithoutCalling() {
        assertTrue("Disposable emulator only",Build.HARDWARE in setOf("ranchu","goldfish"))
        assertTrue(c.getSystemService(RoleManager::class.java)!!.isRoleHeld(RoleManager.ROLE_DIALER))
        assertEquals(PackageManager.PERMISSION_GRANTED,c.checkSelfPermission(Manifest.permission.READ_CONTACTS))
        assertEquals(PackageManager.PERMISSION_GRANTED,c.checkSelfPermission(Manifest.permission.READ_CALL_LOG))
        assertEquals("Refuse pre-existing contact data",0,count(ContactsContract.Contacts.CONTENT_URI,ContactsContract.Contacts._ID))
        assertEquals("Refuse pre-existing call log",0,count(CallLog.Calls.CONTENT_URI,CallLog.Calls._ID))
        val telecom=c.getSystemService(TelecomManager::class.java)!!
        assertFalse(telecom.isInCall)

        val prefs=c.getSharedPreferences(LegalAcknowledgement.PREFS,Context.MODE_PRIVATE)
        val had=prefs.contains(LegalAcknowledgement.KEY)
        val previous=LegalAcknowledgement.currentRevision(c)
        val raws=mutableListOf<Uri>()
        try {
            assertTrue(LegalAcknowledgement.acknowledge(c))
            writeFixtures { for(i in 0..9) raws+=fixture(i) }
            ui.waitUntil(10_000L){count(ContactsContract.Contacts.CONTENT_URI,ContactsContract.Contacts._ID)==10}
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                nativeClick(c.getString(R.string.ui_keypad))
                ui.onNodeWithTag("prism_dialpad_sheet").assertIsDisplayed()
                awaitMatches(0)
                val empty=snapshot()
                assertStable(empty)
                capture(scenario,"empty")

                for (digit in "2025550101") ui.onNodeWithTag("dialpad_digit_$digit").assertIsDisplayed().performClick()
                awaitMatches(1)
                assertStable(empty)
                capture(scenario,"one")

                nativeClick(c.getString(R.string.ui_delete_digit))
                awaitMatches(10)
                assertStable(empty)
                capture(scenario,"ten")

                // Select a match in the actual scrolling result viewport; no outgoing call.
                ui.onNodeWithTag("dialpad_match_list").performScrollToNode(hasText("Dialpad Fixture 09"))
                ui.onNodeWithText("Dialpad Fixture 09").performClick()
                awaitMatches(1)
                val entered=ui.onNodeWithTag("dialpad_number").fetchSemanticsNode().config
                val display=entered[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString(""){it.text}
                assertTrue("Selection filled only the number",display.endsWith("2025550109"))
                assertStable(empty)
                capture(scenario,"selected")
            }
            assertFalse("No carrier call from matching or selection",telecom.isInCall)
            assertEquals(0,count(CallLog.Calls.CONTENT_URI,CallLog.Calls._ID))
        } finally {
            try { writeFixtures {
                for(uri in raws) c.contentResolver.delete(uri,null,null)
            } } finally {
                val edit=prefs.edit();if(had) edit.putInt(LegalAcknowledgement.KEY,previous) else edit.remove(LegalAcknowledgement.KEY)
                assertTrue(edit.commit())
            }
        }
    }
}
