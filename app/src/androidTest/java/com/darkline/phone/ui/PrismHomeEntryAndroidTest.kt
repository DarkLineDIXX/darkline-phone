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
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.R
import com.darkline.phone.debug.DebugLabCode
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real production activity & controls; never touches a call/send action or writes contacts/logs. */
@RunWith(AndroidJUnit4::class)
class PrismHomeEntryAndroidTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun externalPrefillStaysInKeypadAndTypedCodeOpensOnlyWhenEnabled() {
        assertTrue("Disposable emulator only", Build.HARDWARE in setOf("ranchu", "goldfish"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val c = instrumentation.targetContext
        val tg = c.getSystemService(TelecomManager::class.java)
        assertFalse("No live call", tg?.isInCall == true)
        val code = "123456789"
        val original = DebugLabCode.enabled(c)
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
        try {
            DebugLabCode.setEnabled(c,true)
            val external=Intent(c,MainActivity::class.java).setAction(Intent.ACTION_DIAL).setData(Uri.fromParts("tel",code,null))
            ActivityScenario.launch<MainActivity>(external).use {
                ui.onNodeWithTag("dialpad_digit_1").assertIsDisplayed()
                ui.onNodeWithText(code).assertIsDisplayed()
                ui.onNodeWithText(c.getString(R.string.lab_title)).assertDoesNotExist()
                clearDraft()
                DebugLabCode.setEnabled(c,false)
                typeCode()
                ui.onNodeWithText(code).assertIsDisplayed()
                ui.onNodeWithText(c.getString(R.string.lab_title)).assertDoesNotExist()
                clearDraft()
                DebugLabCode.setEnabled(c,true)
                typeCode()
                ui.onNodeWithText(c.getString(R.string.lab_title)).assertIsDisplayed()
                ui.onNodeWithTag("dialpad_digit_1").assertDoesNotExist()
            }
            assertFalse("Neither path starts a carrier call", tg?.isInCall == true)
        } finally { DebugLabCode.setEnabled(c,original) }
    }
}
