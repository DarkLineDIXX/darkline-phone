// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithTag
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
import com.darkline.phone.BuildConfig
import java.io.File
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

    private fun openCatalog() {
        compose.onNodeWithContentDescription(context.getString(R.string.ui_settings)).performClick()
        compose.onNodeWithText(context.getString(R.string.sc_search)).assertIsDisplayed()
    }

    private fun openCategory(title: Int) {
        val target = hasText(context.getString(title)) and hasClickAction()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(target)
        compose.onNode(target).performClick()
        compose.waitForIdle()
    }

    private fun singleHeader(title: Int) {
        compose.onNodeWithTag("settings_title").assertIsDisplayed()
        val backLabel = context.getString(R.string.ui_back)
        assertEquals("One accessible back in this level", 1,
            compose.onAllNodes(hasTestTag("settings_back")).fetchSemanticsNodes().size)
        assertEquals("No duplicate parent back target", 1,
            compose.onAllNodes(hasContentDescription(backLabel) and hasClickAction()).fetchSemanticsNodes().size)
        val titleNode = compose.onNode(hasTestTag("settings_title") and hasText(context.getString(title))).assertIsDisplayed()
        val bounds = compose.onNodeWithTag("settings_back").fetchSemanticsNode().boundsInRoot
        val density = context.resources.displayMetrics.density
        assertTrue("Back target must be at least 48dp", bounds.width / density >= 47.5f && bounds.height / density >= 47.5f)
        assertTrue("Title must not overlap back", titleNode.fetchSemanticsNode().boundsInRoot.left >= bounds.right)
    }

    @Test fun singleHeaderAndDirectSingletonDestinations() {
        assumeTrue("Disposable emulator only", Build.HARDWARE in setOf("ranchu", "goldfish"))
        val prefs = context.getSharedPreferences(LegalAcknowledgement.PREFS, Context.MODE_PRIVATE)
        val had = prefs.contains(LegalAcknowledgement.KEY)
        val previous = LegalAcknowledgement.currentRevision(context)
        try {
            assertTrue(LegalAcknowledgement.acknowledge(context))
            ActivityScenario.launch(MainActivity::class.java).use {
                openCatalog()
                singleHeader(R.string.ui_settings)
                // All eight categories are present, even when the last row is below the fold.
                val keys = listOf("calls", "privacy", "screening", "appearance", "contacts", "sound", "updates", "about")
                keys.forEach { key ->
                    val matcher = hasTestTag("settings_category_" + key)
                    compose.onNode(hasScrollToIndexAction()).performScrollToNode(matcher)
                    compose.onNode(matcher).assertIsDisplayed()
                }
                openCategory(R.string.sc_calls_group)
                singleHeader(R.string.sc_calls_group)
                // The prior category bug hid this toggle from the actual Calls & SIM route.
                val labCode = hasTestTag("settings_lab_code")
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(labCode)
                compose.onNode(labCode).assertIsDisplayed()
                compose.onNodeWithTag("settings_back").performClick()
                singleHeader(R.string.ui_settings)
                openCategory(R.string.sc121_updates)
                // No intermediate "Updates" category is shown. This opens the actual updater.
                singleHeader(R.string.up_title)
                compose.onNode(hasTestTag("settings_update_version") and
                    hasText(context.getString(R.string.up_build, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE))).assertIsDisplayed()
                compose.waitUntil(10_000L) { UpdateCoordinator.state.value.phase != UpdatePhase.Restoring }
                assertFalse("Opening settings must not request network/download",
                    UpdateCoordinator.state.value.phase in setOf(UpdatePhase.Checking, UpdatePhase.Downloading, UpdatePhase.Verifying))
                assertEquals(1, compose.onAllNodes(hasTestTag("settings_update_last_check")).fetchSemanticsNodes().size)
                assertEquals(1, compose.onAllNodes(hasTestTag("settings_update_status")).fetchSemanticsNodes().size)
                compose.onNodeWithTag("settings_back").performClick()
                singleHeader(R.string.ui_settings)
                // Appearance opens its genuine page directly. It must not duplicate Sound.
                openCategory(R.string.sc121_appearance)
                compose.onNodeWithTag("settings_back").assertIsDisplayed()
                val russian = context.resources.configuration.locales[0].language == "ru"
                compose.onNodeWithText(if (russian) "Тема" else "Theme").assertIsDisplayed()
                compose.onNodeWithText(if (russian) "Озвучивание звонящего" else "Announce incoming callers").assertDoesNotExist()
                compose.onNodeWithTag("settings_back").performClick()
                singleHeader(R.string.ui_settings)
            }
        } finally {
            val restore = prefs.edit()
            if (had) restore.putInt(LegalAcknowledgement.KEY, previous) else restore.remove(LegalAcknowledgement.KEY)
            assertTrue(restore.commit())
        }
    }

    /**
     * Observation-only fixture can be copied unchanged into the baseline source tree:
     * it uses the old route labels and records the old intermediate update page,
     * then captures the same real screens in the candidate (no personal data).
     */
    @Test fun captureSharedSettingsStatesBeforeOrAfter() {
        assumeTrue("Disposable emulator only", Build.HARDWARE in setOf("ranchu", "goldfish"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val prefs = context.getSharedPreferences(LegalAcknowledgement.PREFS, Context.MODE_PRIVATE)
        val had = prefs.contains(LegalAcknowledgement.KEY)
        val previous = LegalAcknowledgement.currentRevision(context)
        val folder = File(context.cacheDir, "prism-u06-evidence").apply { if (!exists()) assertTrue(mkdir()) }
        fun capture(name: String) {
            compose.waitForIdle()
            val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
            try {
                File(folder, "$name.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { bitmap.recycle() }
        }
        try {
            assertTrue(LegalAcknowledgement.acknowledge(context))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                openCatalog()
                capture("settings_catalog")
                openCategory(R.string.sc_calls_group)
                capture("settings_calls")
                val lab = hasTestTag("settings_destination_lab")
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(lab)
                capture("settings_calls_lab")
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(context.getString(R.string.sc_search)))
                openCategory(R.string.sc121_updates)
                val intermediate = hasTestTag("settings_destination_update")
                if (compose.onAllNodes(intermediate).fetchSemanticsNodes().isNotEmpty()) {
                    capture("settings_updates_intermediate")
                    compose.onNode(intermediate).performClick()
                }
                compose.onNodeWithText(context.getString(R.string.up_installed)).assertIsDisplayed()
                compose.waitUntil(10_000L) { UpdateCoordinator.state.value.phase != UpdatePhase.Restoring }
                assertFalse(UpdateCoordinator.state.value.phase in setOf(UpdatePhase.Checking, UpdatePhase.Downloading, UpdatePhase.Verifying))
                capture("settings_updates")
            }
        } finally {
            val restore = prefs.edit()
            if (had) restore.putInt(LegalAcknowledgement.KEY, previous) else restore.remove(LegalAcknowledgement.KEY)
            assertTrue(restore.commit())
        }
    }
    @Test fun captureVerifiedCatalogOnly() {
        assumeTrue("Disposable emulator only",Build.HARDWARE in setOf("ranchu","goldfish"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val folder=File(context.cacheDir,"prism-u06-evidence").apply{if(!exists())assertTrue(mkdir())}
        val search=context.getString(R.string.sc_search)
        val overview=context.getString(R.string.sc_capabilities)
        assertTrue(LegalAcknowledgement.acknowledge(context))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openCatalog()
            compose.onNodeWithText(search).assertIsDisplayed()
            compose.onNodeWithText(overview).assertIsDisplayed()
            compose.waitForIdle()
            android.os.SystemClock.sleep(700L)
            instrumentation.waitForIdleSync()
            // Verify actual native accessibility window is the app and catalog, not the old journal.
            fun nativeCatalog():Boolean {
                val root=instrumentation.uiAutomation.rootInActiveWindow?:return false
                if(root.packageName?.toString()!=context.packageName)return false
                val nodes=java.util.ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>();nodes.add(root)
                var searchSeen=false;var overviewSeen=false
                while(nodes.isNotEmpty()){
                    val n=nodes.removeFirst()
                    if(n.isVisibleToUser){
                        val labels=listOf(n.text?.toString().orEmpty(),n.contentDescription?.toString().orEmpty(),n.hintText?.toString().orEmpty())
                        searchSeen=searchSeen||labels.any{it.contains(search)}
                        overviewSeen=overviewSeen||labels.any{it.contains(overview)}
                    }
                    for(i in 0 until n.childCount)n.getChild(i)?.let(nodes::add)
                }
                return searchSeen&&overviewSeen
            }
            compose.waitUntil(10_000L){nativeCatalog()}
            // Same full-window native capture convention as updated candidate.
            compose.waitForIdle()
            instrumentation.waitForIdleSync()
            Thread.sleep(350L)
            val bitmap=requireNotNull(instrumentation.uiAutomation.takeScreenshot())
            assertTrue(nativeCatalog())
            File(folder,"settings_catalog.png").outputStream().use{assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}
            File(folder,"settings_catalog_verified.json").writeText(org.json.JSONObject()
                .put("synthetic_only",true).put("actual_native_catalog_search_and_overview",true)
                .put("capture","UiAutomation_full_window_after_native_catalog_confirmed").put("width_px",bitmap.width).put("height_px",bitmap.height).toString(2))
            bitmap.recycle()
        }
    }

}
