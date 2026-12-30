// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.telecom.TelecomManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import com.darkline.phone.telecom.DialerTelecom
import com.darkline.phone.telecom.DialResult
import com.darkline.phone.integrations.CallProvider
import com.darkline.phone.integrations.ProviderCalls
import com.darkline.phone.integrations.ProviderCallKind
import kotlinx.coroutines.runBlocking
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.R
import com.darkline.phone.debug.DebugLabCode
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Disposable emulator only; attempts the exact reserved string against real UI and fail-closed routing. No ordinary numbers, outgoing calls, provider handoffs or contact/log writes. */
@RunWith(AndroidJUnit4::class)
class PrismHomeEntryAndroidTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun externalPrefillAndSuffixCannotUnlockOrDialReservedCode() {
        assertTrue("Disposable emulator only", Build.HARDWARE in setOf("ranchu", "goldfish"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val c = instrumentation.targetContext
        val tg = c.getSystemService(TelecomManager::class.java)
        assertFalse("No live call", tg?.isInCall == true)
        val code = "123456789"
        val callLogCount={c.contentResolver.query(android.provider.CallLog.Calls.CONTENT_URI,arrayOf(android.provider.CallLog.Calls._ID),null,null,null)!!.use{it.count}}
        val prior=callLogCount()
        fun clearDraft() {
            var erase: AccessibilityNodeInfo? = null
            ui.waitUntil(timeoutMillis=8_000L) {
                val root = instrumentation.uiAutomation.rootInActiveWindow ?: return@waitUntil false
                val todo = java.util.ArrayDeque<AccessibilityNodeInfo>()
                todo.add(root)
                while(todo.isNotEmpty()) {
                    val node=todo.removeFirst()
                    if(node.packageName?.toString()==c.packageName && node.isVisibleToUser && node.isEnabled &&
                        node.isLongClickable && node.contentDescription?.toString()==c.getString(R.string.ui_delete_digit)) {
                        erase=node; break
                    }
                    for(i in 0 until node.childCount) node.getChild(i)?.let(todo::addLast)
                }
                erase != null
            }
            assertTrue("The actual clear-number native action must work",
                requireNotNull(erase).performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK))
            ui.onNodeWithText(c.getString(R.string.ui_number_hint)).assertIsDisplayed()
        }
        fun typeCode() { for(ch in code) ui.onNodeWithTag("dialpad_digit_"+ch).assertIsDisplayed().performClick() }
        fun verifyBlockedUi() {
            ui.onNodeWithTag("dialpad_digit_1").assertIsDisplayed()
            ui.onNodeWithText(code).assertIsDisplayed()
            ui.onNodeWithText(c.getString(R.string.lab_title)).assertDoesNotExist()
            // Only the exact reserved token is tapped. The production lower
            // layer separately rejects it before checking role or Telecom.
            ui.onNodeWithTag("dialpad_sim_0",useUnmergedTree=true).assertIsDisplayed().performTouchInput{click(center)}
            ui.waitUntil(8_000L){runCatching{ui.onNodeWithText(c.getString(R.string.ui_reserved_number_unavailable)).assertIsDisplayed();true}.getOrDefault(false)}
            assertFalse("No carrier call from explicit reserved-token action",tg?.isInCall==true)
            assertEquals(prior,callLogCount())
        }
        assertTrue(DebugLabCode.matches(code))
        assertEquals(DialResult.InvalidNumber,DialerTelecom.placeCall(c,code))
        runBlocking{
            for(provider in listOf(CallProvider.Telegram,CallProvider.WhatsApp,CallProvider.Meet)){
                val plan=ProviderCalls.prepare(c,provider,code,"US")
                assertEquals(ProviderCallKind.Unavailable,plan.kind)
                assertNull(plan.target)
                assertFalse(ProviderCalls.launch(c,plan))
            }
        }
        fun external(value:String)=Intent(c,MainActivity::class.java).setAction(Intent.ACTION_DIAL).setData(Uri.fromParts("tel",value,null))
        ActivityScenario.launch<MainActivity>(external(code)).use{
            verifyBlockedUi()
        }
        ActivityScenario.launch<MainActivity>(external(code.dropLast(1))).use{
            ui.onNodeWithText(code.dropLast(1)).assertIsDisplayed()
            ui.onNodeWithTag("dialpad_digit_9").assertIsDisplayed().performClick()
            verifyBlockedUi()
            clearDraft()
            typeCode()
            ui.waitUntil(8_000L){runCatching{ui.onNodeWithText(c.getString(R.string.lab_title)).assertIsDisplayed();true}.getOrDefault(false)}
            ui.onNodeWithTag("dialpad_digit_1").assertDoesNotExist()
        }
        assertFalse("No real call initiated in hidden-route proof",tg?.isInCall==true)
        assertEquals(prior,callLogCount())
    }
}
