// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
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
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.R
import com.darkline.phone.BuildConfig
import com.darkline.phone.telecom.IncomingDisplayMode
import com.darkline.phone.telecom.IncomingDisplayPreferences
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
                val incoming = context.getString(R.string.sc_public_incoming)
                compose.onNode(hasSetTextAction()).performTextReplacement(incoming)
                compose.waitUntil(10_000L) {
                    compose.onAllNodes(hasText(context.getString(R.string.sc_public_readiness_checked))).fetchSemanticsNodes().isNotEmpty()
                }
                // Match the genuine capability row, not its identical editable search text.
                // A specific result should be directly visible without scrolling through a checklist.
                val result = hasTestTag("settings_cap_result_" + R.string.sc_incoming_channel) and hasText(incoming)
                compose.onNode(result).assertIsDisplayed()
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

    @Test fun incomingDisplayModeCanBeSelectedAndPersistsAcrossReopen() {
        assumeTrue("Disposable emulator only", Build.HARDWARE in setOf("ranchu", "goldfish"))
        val legal = context.getSharedPreferences(LegalAcknowledgement.PREFS, Context.MODE_PRIVATE)
        val hadLegal = legal.contains(LegalAcknowledgement.KEY)
        val oldLegal = LegalAcknowledgement.currentRevision(context)
        val prefs = context.getSharedPreferences("call_display_v1", Context.MODE_PRIVATE)
        val oldMode = prefs.getString("incoming_mode", null)
        fun select(tag: String) = compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag(tag))
        try {
            assertTrue(LegalAcknowledgement.acknowledge(context))
            assertTrue(prefs.edit().remove("incoming_mode").commit())
            assertEquals(IncomingDisplayMode.FULL_SCREEN, IncomingDisplayPreferences.mode(context))
            ActivityScenario.launch(MainActivity::class.java).use {
                openCatalog(); openCategory(R.string.sc_calls_group)
                select("settings_incoming_mode_full")
                compose.onNodeWithTag("settings_incoming_mode_full").assertIsSelected()
                select("settings_incoming_mode_compact")
                compose.onNodeWithTag("settings_incoming_mode_compact").assertIsDisplayed().performClick()
                compose.waitForIdle()
                assertEquals(IncomingDisplayMode.COMPACT, IncomingDisplayPreferences.mode(context))
                compose.onNodeWithTag("settings_incoming_mode_compact").assertIsSelected()
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                openCatalog(); openCategory(R.string.sc_calls_group)
                select("settings_incoming_mode_compact")
                compose.onNodeWithTag("settings_incoming_mode_compact").assertIsSelected()
                select("settings_incoming_mode_full")
                compose.onNodeWithTag("settings_incoming_mode_full").performClick()
                compose.waitForIdle()
                assertEquals(IncomingDisplayMode.FULL_SCREEN, IncomingDisplayPreferences.mode(context))
                compose.onNodeWithTag("settings_incoming_mode_full").assertIsSelected()
            }
        } finally {
            assertTrue(prefs.edit().apply { if (oldMode == null) remove("incoming_mode") else putString("incoming_mode", oldMode) }.commit())
            assertTrue(legal.edit().apply { if (hadLegal) putInt(LegalAcknowledgement.KEY, oldLegal) else remove(LegalAcknowledgement.KEY) }.commit())
        }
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
                // User-facing Calls & SIM remains functional; hidden tools must
                // have no ordinary route or reserved-code toggle.
                val speed = hasTestTag("settings_destination_speed")
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(speed)
                compose.onNode(speed).assertIsDisplayed()
                compose.onNodeWithTag("settings_destination_lab").assertDoesNotExist()
                compose.onNodeWithTag("settings_lab_code").assertDoesNotExist()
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
     * Verifies the eight real category glyphs, including their rendered silhouettes
     * and minimum visible ink contrast against each badge's actual background.
     * Runs in disposable emulators with the explicit local theme persisted before launch.
     * No capability settings, network, download, phone, or account changes are made.
     */
    @OptIn(ExperimentalTestApi::class)
    @Test fun prismSettingsCategoryBadgesAndContrast() {
        assumeTrue("Disposable emulator only", Build.HARDWARE in setOf("ranchu", "goldfish"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val legal = context.getSharedPreferences(LegalAcknowledgement.PREFS, Context.MODE_PRIVATE)
        val hadLegal = legal.contains(LegalAcknowledgement.KEY)
        val previousLegal = LegalAcknowledgement.currentRevision(context)
        val media = context.getSharedPreferences("darkline_media", Context.MODE_PRIVATE)
        val keys = listOf("theme_mode", "palette_mode", "glass_mode")
        val previous = keys.associateWith { media.getString(it, null) }
        val folder = File(context.cacheDir, "prism-u06-evidence").apply { if (!exists()) assertTrue(mkdir()) }
        val categoryMarks = linkedMapOf(
            "calls" to "call", "privacy" to "privacy", "screening" to "block",
            "appearance" to "appearance", "contacts" to "contacts", "sound" to "sound",
            "updates" to "updates", "about" to "about",
        )
        fun ratio(a: Color, b: Color): Float {
            val x = a.luminance(); val y = b.luminance()
            return (maxOf(x, y) + .05f) / (minOf(x, y) + .05f)
        }
        fun capture(theme: String, screen: String) {
            compose.waitForIdle()
            instrumentation.waitForIdleSync()
            Thread.sleep(350L)
            val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
            try {
                File(folder, "settings_${screen}_${theme}.png").outputStream().use {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { bitmap.recycle() }
        }
        try {
            assertTrue(LegalAcknowledgement.acknowledge(context))
            for (theme in listOf("dark", "light", "amoled")) {
                assertTrue(media.edit().putString("theme_mode", theme).putString("palette_mode", "prism")
                    .putString("glass_mode", "auto").commit())
                ActivityScenario.launch(MainActivity::class.java).use {
                    openCatalog()
                    singleHeader(R.string.ui_settings)
                    capture(theme, "catalog")
                    val silhouettes = mutableSetOf<String>()
                    categoryMarks.forEach { (category, mark) ->
                        val categoryMatcher = hasTestTag("settings_category_" + category)
                        compose.onNode(hasScrollToIndexAction()).performScrollToNode(categoryMatcher)
                        val icon = compose.onNode(hasTestTag("settings_icon_" + mark) and hasAnyAncestor(categoryMatcher),
                            useUnmergedTree = true).assertIsDisplayed()
                        val bitmap = icon.captureToImage()
                        val pixels = bitmap.toPixelMap()
                        val x0 = (bitmap.width * .20f).toInt()
                        val y0 = (bitmap.height * .20f).toInt()
                        val x1 = (bitmap.width * .80f).toInt()
                        val y1 = (bitmap.height * .80f).toInt()
                        val colors = mutableMapOf<Int, Int>()
                        for (y in y0 until y1) for (x in x0 until x1) {
                            val argb = pixels[x, y].toArgb()
                            colors[argb] = (colors[argb] ?: 0) + 1
                        }
                        val background = Color(requireNotNull(colors.maxByOrNull { it.value }).key)
                        // Ignore antialiased edge colors. There must be real full-strength ink
                        // pixels, and the eight actual rendered silhouettes must differ.
                        val mask = buildString {
                            for (y in y0 until y1) for (x in x0 until x1) {
                                append(if (ratio(pixels[x, y], background) >= 4.0f) '1' else '0')
                            }
                        }
                        assertTrue("$theme $category must have visible contrasting ink", mask.count { bit -> bit == '1' } >= 12)
                        assertTrue("$theme $category glyph must be visually distinct", silhouettes.add(mask))
                    }
                    assertEquals(8, silhouettes.size)
                    openCategory(R.string.sc_calls_group)
                    singleHeader(R.string.sc_calls_group)
                    capture(theme, "calls")
                    compose.onNodeWithTag("settings_back").performClick()
                    singleHeader(R.string.ui_settings)
                    openCategory(R.string.sc121_updates)
                    singleHeader(R.string.up_title)
                    compose.onNodeWithTag("settings_update_version").assertIsDisplayed()
                    capture(theme, "updates")
                    assertFalse(UpdateCoordinator.state.value.phase in setOf(UpdatePhase.Checking, UpdatePhase.Downloading, UpdatePhase.Verifying))
                }
            }
        } finally {
            val restoreMedia = media.edit()
            previous.forEach { (key, value) -> if (value == null) restoreMedia.remove(key) else restoreMedia.putString(key, value) }
            assertTrue(restoreMedia.commit())
            val restoreLegal = legal.edit()
            if (hadLegal) restoreLegal.putInt(LegalAcknowledgement.KEY, previousLegal) else restoreLegal.remove(LegalAcknowledgement.KEY)
            assertTrue(restoreLegal.commit())
        }
    }


    /** Actual Appearance page labels, system and Prism palette, including true black. */
    @OptIn(ExperimentalTestApi::class)
    @Test fun appearanceChoiceLabelsHaveRenderedContrastInAllThemes() {
        assumeTrue("Disposable emulator only", Build.HARDWARE in setOf("ranchu", "goldfish"))
        val legal = context.getSharedPreferences(LegalAcknowledgement.PREFS, Context.MODE_PRIVATE)
        val hadLegal = legal.contains(LegalAcknowledgement.KEY)
        val previousLegal = LegalAcknowledgement.currentRevision(context)
        val media = context.getSharedPreferences("darkline_media", Context.MODE_PRIVATE)
        val keys = listOf("theme_mode", "palette_mode", "glass_mode")
        val previous = keys.associateWith { media.getString(it, null) }
        val ru = context.resources.configuration.locales[0].language == "ru"
        val labels = if (ru) listOf("Тема", "Системная", "Светлая", "Тёмная", "AMOLED", "Цветовая палитра", "Цвета системы (Android 12+)", "DarkLine Prism", "Эффекты стекла", "Адаптивные", "Упрощённые", "Выкл.") else listOf("Theme", "System", "Light", "Dark", "AMOLED", "Color palette", "System colors (Android 12+)", "DarkLine Prism", "Glass effects", "Adaptive", "Reduced", "Off")
        try {
            assertTrue(LegalAcknowledgement.acknowledge(context))
            for (theme in listOf("light", "dark", "amoled")) for (palette in listOf("system", "prism")) {
                assertTrue(media.edit().putString("theme_mode",theme).putString("palette_mode",palette).putString("glass_mode","auto").commit())
                ActivityScenario.launch(MainActivity::class.java).use {
                    openCatalog(); openCategory(R.string.sc121_appearance)
                    for (label in labels) {
                        val node = compose.onNodeWithText(label, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
                        val bitmap = node.captureToImage(); val pixels = bitmap.toPixelMap()
                        val counts = mutableMapOf<Int,Int>()
                        for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
                            val argb = pixels[x,y].toArgb(); counts[argb] = (counts[argb] ?: 0) + 1
                        }
                        val bg = Color(requireNotNull(counts.maxByOrNull { it.value }).key).luminance()
                        val ink = counts.entries.filter { (argb, _) ->
                            val fg = Color(argb).luminance(); (maxOf(fg,bg)+.05f)/(minOf(fg,bg)+.05f) >= 4.5f
                        }.sumOf { it.value }
                        assertTrue("$theme/$palette/$label must have actually rendered 4.5:1 text ink",ink >= maxOf(8,minOf(64,bitmap.width*bitmap.height/500)))
                    }
                }
            }
        } finally {
            val restore = media.edit(); previous.forEach { (k,v) -> if(v==null)restore.remove(k)else restore.putString(k,v) }; assertTrue(restore.commit())
            val restoreLegal = legal.edit(); if(hadLegal)restoreLegal.putInt(LegalAcknowledgement.KEY,previousLegal)else restoreLegal.remove(LegalAcknowledgement.KEY); assertTrue(restoreLegal.commit())
        }
    }

    @Test fun ordinarySettingsDoNotExposeDebugInformation() {
        assumeTrue("Disposable emulator only", Build.HARDWARE in setOf("ranchu", "goldfish"))
        val prefs = context.getSharedPreferences(LegalAcknowledgement.PREFS, Context.MODE_PRIVATE)
        val had = prefs.contains(LegalAcknowledgement.KEY)
        val previous = LegalAcknowledgement.currentRevision(context)
        try {
            assertTrue(LegalAcknowledgement.acknowledge(context))
            ActivityScenario.launch(MainActivity::class.java).use {
                openCatalog()
                compose.onNodeWithTag("settings_readiness_expand").performClick()
                compose.onNodeWithText(context.getString(R.string.sc_public_readiness_detail)).assertIsDisplayed()
                compose.onNodeWithText(context.getString(R.string.sc_incoming_observation)).assertDoesNotExist()
                compose.onNodeWithText(context.getString(R.string.sc_real_call_checklist)).assertDoesNotExist()
                // Search the actual former entry names, technical status name and
                // reserved digits; the editable query itself is not a result.
                val search = hasSetTextAction()
                for (query in listOf(context.getString(R.string.sc_lab_title), "123456789",
                    context.getString(R.string.sc_incoming_observation), context.getString(R.string.sc_ns),
                    context.getString(R.string.ui12_noise_preview))) {
                    compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag("settings_search"))
                    compose.onNode(search).performTextReplacement(query)
                    compose.waitForIdle()
                    for (tag in listOf("settings_destination_lab", "settings_lab_code", "settings_destination_noise",
                        "debug_device_capabilities", "settings_cap_result_" + R.string.sc_ns,
                        "settings_cap_result_" + R.string.sc_ring_volume,
                        "settings_cap_result_" + R.string.sc_media_volume)) {
                        compose.onNodeWithTag(tag).assertDoesNotExist()
                    }
                }
                // Public support remains discoverable; its report-specific review
                // and consent flow is tested separately, not auto-opened here.
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag("settings_search"))
                compose.onNode(search).performTextReplacement(context.getString(R.string.sc_public_report))
                val report = hasTestTag("settings_destination_diagnostics") and hasText(context.getString(R.string.sc_public_report)) and hasClickAction()
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(report)
                compose.onNode(report).assertIsDisplayed()
            }
        } finally {
            val restore = prefs.edit()
            if (had) restore.putInt(LegalAcknowledgement.KEY, previous) else restore.remove(LegalAcknowledgement.KEY)
            assertTrue(restore.commit())
        }
    }

    /**
     * Observation-only fixture of the current public settings routes. The hidden
     * lab is intentionally not captured as part of ordinary settings evidence.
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
            // Compose semantics may be present before emulator SurfaceFlinger has actually
            // presented the new frame. Capture the displayed UI, not the previous panel.
            instrumentation.waitForIdleSync()
            Thread.sleep(350L)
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
                val speed = hasTestTag("settings_destination_speed")
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(speed)
                compose.onNode(speed).assertIsDisplayed()
                compose.onNodeWithTag("settings_destination_lab").assertDoesNotExist()
                compose.onNodeWithTag("settings_lab_code").assertDoesNotExist()
                capture("settings_calls_bottom")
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
}
