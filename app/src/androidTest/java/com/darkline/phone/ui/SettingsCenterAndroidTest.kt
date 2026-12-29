// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.content.Context
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.R
import com.darkline.phone.update.UpdateCoordinator
import com.darkline.phone.update.UpdatePhase
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsCenterAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun searchCapabilityAndOpenUpdaterWithoutNetwork() {
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val prefs = context.getSharedPreferences(LegalAcknowledgement.PREFS, Context.MODE_PRIVATE)
        val had = prefs.contains(LegalAcknowledgement.KEY)
        val previous = LegalAcknowledgement.currentRevision(context)
        try {
            // Isolate this settings test; legal Later/ack itself is covered separately.
            assertTrue(LegalAcknowledgement.acknowledge(context))
            ActivityScenario.launch(MainActivity::class.java).use {
                compose.onNodeWithContentDescription(context.getString(R.string.ui_settings)).performClick()
                compose.onNodeWithText(context.getString(R.string.sc_search)).assertIsDisplayed()
                val incoming = context.getString(R.string.sc_incoming_channel)
                compose.onNode(hasSetTextAction()).performTextReplacement(incoming)
                compose.waitUntil(10_000L) {
                    compose.onAllNodes(hasText(context.getString(R.string.sc_checked_local))).fetchSemanticsNodes().isNotEmpty()
                }
                // The production LazyColumn can place status rows below the full explanation.
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(incoming))
                compose.onNodeWithText(incoming).assertIsDisplayed()
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(context.getString(R.string.sc_search)))
                compose.onNode(hasSetTextAction()).performTextReplacement(context.getString(R.string.sc_updates_title))
                // Editable search text and destination title are intentionally the same.
                // Select the actual clickable destination, never the search field.
                val updateRow = hasTestTag("settings_destination_update") and hasText(context.getString(R.string.sc_updates_title)) and hasClickAction()
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(updateRow)
                compose.onNode(updateRow).assertIsDisplayed().performClick()
                compose.onNodeWithText(context.getString(R.string.up_installed)).assertIsDisplayed()
                compose.waitUntil(10_000L) { UpdateCoordinator.state.value.phase != UpdatePhase.Restoring }
                assertFalse(UpdateCoordinator.state.value.phase in setOf(UpdatePhase.Checking, UpdatePhase.Downloading, UpdatePhase.Verifying))
                // No check/download/installation or real call is requested by this test.
            }
        } finally {
            val restore = prefs.edit()
            if (had) restore.putInt(LegalAcknowledgement.KEY, previous) else restore.remove(LegalAcknowledgement.KEY)
            assertTrue(restore.commit())
        }
    }
}
