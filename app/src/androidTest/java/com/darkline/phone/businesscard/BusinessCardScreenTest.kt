// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.businesscard

import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.R
import com.darkline.phone.ui.MainActivity
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BusinessCardScreenTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun clickableNode(label: String): AccessibilityNodeInfo? {
        val root = InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow ?: return null
        fun scan(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (node.isClickable && node.isEnabled && node.isVisibleToUser &&
                (node.contentDescription?.toString() == label || node.text?.toString() == label)) return node
            for (index in 0 until node.childCount) {
                val found = node.getChild(index)?.let(::scan)
                if (found != null) return found
            }
            return null
        }
        return scan(root)
    }

    @Test fun previewContainsSelectedFieldsOnly() {
        // No contacts, network, sharing or NFC action. Keep synthetic edit state unsaved.
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        assertFalse("Disposable emulator must have no saved card", context.getSharedPreferences("personal_business_card", 0)
            .contains("fields_encrypted"))
        val later = context.getString(R.string.legal_later)
        val contacts = context.getString(R.string.ui_contacts)
        rule.waitUntil(10_000) {
            rule.onAllNodesWithText(later).fetchSemanticsNodes().isNotEmpty() || clickableNode(contacts) != null
        }
        if (rule.onAllNodesWithText(later).fetchSemanticsNodes().isNotEmpty()) {
            rule.onNodeWithText(later).performClick()
        }
        // The bottom dock uses an Android View accessibility button, not Compose text semantics.
        val limit = SystemClock.elapsedRealtime() + 10_000
        var tab = clickableNode(contacts)
        while (tab == null && SystemClock.elapsedRealtime() < limit) {
            SystemClock.sleep(100)
            tab = clickableNode(contacts)
        }
        assertNotNull("Contacts navigation entry", tab)
        assertTrue(tab!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        rule.waitUntil(10_000) {
            rule.onAllNodesWithText(context.getString(R.string.business_card_title)).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText(context.getString(R.string.business_card_title)).performClick()
        rule.waitUntil(10_000) {
            runCatching { rule.onNodeWithTag("business_card_field_NAME").assertIsEnabled() }.isSuccess
        }
        rule.onNodeWithTag("business_card_field_NAME").performScrollTo().performClick().performTextInput("Example Person")
        rule.onNodeWithTag("business_card_field_COMPANY").performScrollTo().performClick().performTextInput("Excluded Company")
        rule.onNodeWithTag("business_card_select_NAME").performScrollTo().performClick()
        rule.onNodeWithTag("business_card_open_preview").performScrollTo().performClick()
        rule.onNodeWithTag("business_card_preview").assertIsDisplayed()
        rule.onNodeWithText("Example Person").assertIsDisplayed()
        rule.onNodeWithText("Excluded Company").assertDoesNotExist()
        // QR renders locally, sharing remains explicit and untouched.
        rule.waitUntil(10_000) { runCatching { rule.onNodeWithTag("business_card_qr").fetchSemanticsNode() }.isSuccess }
        assertFalse(context.getSharedPreferences("personal_business_card", 0).contains("fields_encrypted"))
    }
}
