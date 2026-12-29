// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.businesscard

import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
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
import com.darkline.phone.ui.LegalAcknowledgement
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BusinessCardScreenTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val automation get() = instrumentation.uiAutomation

    // Match the proven DialerSurfaceAcceptanceTest native dock traversal:
    // breadth-first, visible app-package nodes, refreshed framework state.
    private fun visibleNodes(): List<AccessibilityNodeInfo> {
        val root = automation.rootInActiveWindow ?: return emptyList()
        val nodes = arrayListOf<AccessibilityNodeInfo>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addLast(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.packageName?.toString() == context.packageName && node.isVisibleToUser) nodes += node
            repeat(node.childCount) { index -> node.getChild(index)?.let(queue::addLast) }
        }
        return nodes
    }

    private fun nodeText(node: AccessibilityNodeInfo): String = buildString {
        node.text?.let { append(it); append(' ') }
        node.contentDescription?.let { append(it); append(' ') }
        repeat(node.childCount) { index -> node.getChild(index)?.let { append(nodeText(it)) } }
    }

    private fun navNode(id: Int, selected: Boolean): AccessibilityNodeInfo? = try {
        readNativeNavSnapshot(id, selected)
    } catch (_: ArrayIndexOutOfBoundsException) {
        // An accessibility child array can become stale when the native provider
        // recomposes while this test walks it. Discard the entire read-only sample;
        // awaitNav performs the same assertions on a fresh snapshot, within its deadline.
        // Never catch an action, Compose assertion, text edit, or app exception here.
        null
    }

    private fun readNativeNavSnapshot(id: Int, selected: Boolean): AccessibilityNodeInfo? {
        val label = context.getString(id)
        val nodes = visibleNodes()
        fun current(node: AccessibilityNodeInfo): Boolean =
            node.refresh() && node.isVisibleToUser && node.isEnabled &&
                node.className?.toString() == "android.widget.Button" &&
                node.isSelected == selected &&
                if (selected) !node.isClickable && node.actionList.none { it.id == AccessibilityNodeInfo.ACTION_CLICK }
                else node.isClickable && node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }
        // Prefer the native control's exact label; if the platform places the label
        // on a child, match only its real native button parent and actual action.
        return nodes.firstOrNull { it.contentDescription?.toString() == label && current(it) }
            ?: nodes.firstOrNull { current(it) && nodeText(it).contains(label) }
    }

    private fun awaitNav(id: Int, selected: Boolean): AccessibilityNodeInfo {
        // External UiAutomation actions schedule Compose recomposition. The test
        // rule's bounded wait advances its main clock; raw sleeping cannot.
        var observed: AccessibilityNodeInfo? = null
        rule.waitUntil(18_000) {
            observed = navNode(id, selected)
            observed != null
        }
        return requireNotNull(observed) {
            "Missing production native navigation: ${context.getString(id)}, selected=$selected"
        }
    }

    private fun clickNav(id: Int) {
        val target = awaitNav(id, selected = false)
        assertTrue("Native navigation click", target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        rule.waitForIdle()
        awaitNav(id, selected = true)
    }

    @Test fun previewContainsSelectedFieldsOnly() {
        // No contacts, network, sharing or NFC action. Keep synthetic edit state unsaved.
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        assertFalse("Disposable emulator must have no saved card", context.getSharedPreferences("personal_business_card", 0)
            .contains("fields_encrypted"))
        // The independent legal acceptance test exercises the actual welcome.
        // For this disposable emulator card test only, snapshot and install the
        // current local information acknowledgement before launching the real app.
        // This is not diagnostic consent and must leave no persisted change.
        val legalPrefs = context.getSharedPreferences(LegalAcknowledgement.PREFS, 0)
        val hadRevision = legalPrefs.contains(LegalAcknowledgement.KEY)
        val previousRevision = legalPrefs.getInt(LegalAcknowledgement.KEY, 0)
        try {
            assertTrue("Install synthetic legal acknowledgement", LegalAcknowledgement.acknowledge(context))
            assertEquals(LegalAcknowledgement.REVISION, LegalAcknowledgement.currentRevision(context))
            ActivityScenario.launch(MainActivity::class.java).use {
                // Ensure the actual Contacts route is exercised, even if Android restored
                // a previously selected Contacts tab. The same native button checks as
                // DialerSurfaceAcceptanceTest apply before and after navigation.
                var contactsSelected: Boolean? = null
                rule.waitUntil(18_000) {
                    contactsSelected = when {
                        navNode(R.string.ui_contacts, selected = true) != null -> true
                        navNode(R.string.ui_contacts, selected = false) != null -> false
                        else -> null // stale or temporarily absent; require current native state
                    }
                    contactsSelected != null
                }
                if (contactsSelected == true) {
                    clickNav(R.string.ui_recent)
                }
                clickNav(R.string.ui_contacts)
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
        } finally {
            val restore = legalPrefs.edit()
            if (hadRevision) restore.putInt(LegalAcknowledgement.KEY, previousRevision)
            else restore.remove(LegalAcknowledgement.KEY)
            assertTrue("Restore original local acknowledgement", restore.commit())
            assertEquals(hadRevision, legalPrefs.contains(LegalAcknowledgement.KEY))
            if (hadRevision) assertEquals(previousRevision, legalPrefs.getInt(LegalAcknowledgement.KEY, 0))
        }
    }
}
