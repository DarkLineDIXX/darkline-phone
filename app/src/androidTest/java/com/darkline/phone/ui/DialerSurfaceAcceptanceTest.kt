// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.role.RoleManager
import android.content.ContentProviderOperation
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.CallLog
import android.provider.ContactsContract
import android.telecom.TelecomManager
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.R
import com.darkline.phone.media.DarkLinePhoneTheme
import com.darkline.phone.media.MediaPreferences
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Real accessibility actions against the production Activity and ContactsProvider.
 * Requires a disposable emulator pre-granted the dialer role. Never places a call.
 * Explicitly excluded from normal instrumentation unless the host script opts in.
 */
@RunWith(AndroidJUnit4::class)
class DialerSurfaceAcceptanceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val automation get() = instrumentation.uiAutomation
    private val pkg get() = context.packageName
    private val syntheticName = "DarkLine Synthetic Contact"
    private val otherName = "DarkLine Unrelated Fixture"
    // NANP fictional reserved subscriber numbers; no dial action is performed.
    private val firstNumber = "+12025550100"
    private val secondNumber = "+12025550101"
    private val otherNumber = "+12025550140"

    @Test fun syntheticDialerSurfaces() {
        val variant = InstrumentationRegistry.getArguments().getString("darkline_ui_variant").orEmpty()
        assumeTrue(variant in setOf("day", "night", "amoled", "compact"))
        assertTrue("Only a disposable emulator may run this test", Build.HARDWARE in setOf("ranchu", "goldfish"))
        assertTrue("Dialer role must already be granted", context.getSystemService(RoleManager::class.java)!!.isRoleHeld(RoleManager.ROLE_DIALER))
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.READ_CONTACTS))
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.READ_CALL_LOG))
        // Do not inspect or capture another person's records. Refuse nonempty providers.
        assertEquals("Contact provider must be empty before fixtures", 0, rowCount(ContactsContract.Contacts.CONTENT_URI, ContactsContract.Contacts._ID))
        assertEquals("Call history must be empty before fixtures", 0, rowCount(CallLog.Calls.CONTENT_URI, CallLog.Calls._ID))
        assertFalse("No active telephone session", context.getSystemService(TelecomManager::class.java)!!.isInCall)
        val token = InstrumentationRegistry.getArguments().getString("darkline_ui_token").orEmpty()
        assertTrue("Unique synthetic run token required", token.matches(Regex("[0-9]{10,24}")))
        val output = File(context.cacheDir, "darkline-ui-$variant-$token")
        assertTrue("Fresh report directory required", output.mkdir())
        val evidence = mutableListOf<String>()
        val rawContacts = mutableListOf<Uri>()
        val themePreferences = MediaPreferences(context)
        val originalTheme = themePreferences.themeMode
        val legalPrefs = context.getSharedPreferences(LegalAcknowledgement.PREFS, android.content.Context.MODE_PRIVATE)
        val originalLegalRevision = LegalAcknowledgement.currentRevision(context)
        val hadLegalRevision = legalPrefs.contains(LegalAcknowledgement.KEY)
        val requestedTheme = when (variant) { "night" -> "dark"; "amoled" -> "amoled"; else -> "light" }
        try {
            // Use the same real product preference as Settings > Appearance.
            // No system UI mode change or privileged setting is required.
            themePreferences.themeMode = requestedTheme
            assertEquals("Product appearance preference installed", requestedTheme, themePreferences.themeMode)
            // Shell identity is scoped to fixture writes; actual application reads use its own permission.
            withContactWritePermission {
                rawContacts += addContact(syntheticName, listOf(firstNumber, secondNumber))
                rawContacts += addContact(otherName, listOf(otherNumber))
                rawContacts += addContact("Alex Demo", listOf("+12025550171"), favorite = true)
                rawContacts += addContact("Zoe Demo", listOf("+12025550172"))
                rawContacts += addContact("Анна — тест", listOf("+12025550173"))
                rawContacts += addContact("Мира — тест", listOf("+12025550174"))
            }
            awaitContactCount(6)

            exerciseLegalWelcome(legalPrefs, evidence)

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                assertLegalReopen(evidence)
                scenario.onActivity { activity ->
                    val cfg = activity.resources.configuration
                    val dark = cfg.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
                    assertEquals("Product appearance preference still active", requestedTheme, themePreferences.themeMode)
                    if (variant == "compact") assertTrue("Compact viewport was not applied", cfg.screenWidthDp in 300..400)
                    // System mode is recorded for transparency, not altered to
                    // force a product-level theme. PixelCopy verifies palette below.
                    evidence += "viewport_dp=${cfg.screenWidthDp}x${cfg.screenHeightDp}; system_night=$dark; app_theme=$requestedTheme"
                }
                awaitText(R.string.ui_recent)
                awaitText(R.string.ui_history_empty)
                val tabs = listOf(R.string.ui_recent, R.string.ui_contacts, R.string.ui11_answer_tab, R.string.ui_keypad)
                    .associateWith { title -> awaitNavState(title, selected = title == R.string.ui_recent) }
                val tabBounds = tabs.values.map { node -> Rect().apply { node.getBoundsInScreen(this) } }
                assertEquals("Three destinations and independent floating keypad touch target", 4, tabBounds.distinct().size)
                assertTrue(tabBounds.all { !it.isEmpty && it.width() > 0 && it.height() > 0 })
                evidence += "all_navigation_tabs_labeled=true"
                evidence += capture(scenario, output, "recents")
                val messagesTab = awaitNavState(R.string.ui11_answer_tab, selected = false, actionable = true)
                evidence += "archive_messages_navigation_labeled=true"
                assertTrue("Voicemail tab opens the protected archive", messagesTab.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                awaitNavState(R.string.ui11_answer_tab, selected = true)
                awaitNode("Voicemail title") {
                    !it.isClickable && it.text?.toString() == context.getString(R.string.ui11_answer_tab)
                }
                awaitNode("Manual message import or protected archive unlock") {
                    it.isClickable && listOf("Import voice message", "Импортировать голосовое сообщение", "Unlock", "Открыть").any { label -> nodeContains(it, label) }
                }
                awaitAbsent("no dialpad action on protected voicemail tab") { it.contentDescription?.toString() == context.getString(R.string.ui_keypad) }
                assertTrue(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                awaitText(R.string.ui_history_empty)
                awaitNavState(R.string.ui_recent, selected = true)
                evidence += "archive_messages_navigation_route=true"
                val settings = awaitNode("Settings entry") {
                    it.isClickable && it.contentDescription?.toString() == context.getString(R.string.ui_settings)
                }
                assertTrue(settings.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                awaitNode("Export history is inside Settings") {
                    it.isClickable && nodeContains(it, context.getString(R.string.ui_export_history))
                }
                evidence += capture(scenario, output, "settings")
                exerciseLegalSettings(scenario, output, evidence)
                val preferences = awaitNode("Phone preferences in Settings") {
                    it.isClickable && nodeContains(it, context.getString(R.string.ui_preferences))
                }
                assertTrue(preferences.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                val backups = awaitNode("Backup settings entry") {
                    it.isClickable && (nodeContains(it, "Backups") || nodeContains(it, "Резервные копии"))
                }
                assertTrue(backups.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                awaitNode("Backup page heading") {
                    !it.isClickable && it.text?.toString() in setOf("Backup", "Резервная копия")
                }
                evidence += "backup_settings_only_route=true"
                assertTrue(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                awaitNode("Preferences after backup") {
                    it.isClickable && (nodeContains(it, "Backups") || nodeContains(it, "Резервные копии"))
                }
                instrumentation.waitForIdleSync()
                automation.waitForIdle(300, 5000)
                assertTrue(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                awaitNode("Root settings after preferences") {
                    it.isClickable && nodeContains(it, context.getString(R.string.ui_preferences))
                }
                instrumentation.waitForIdleSync()
                automation.waitForIdle(300, 5000)
                assertTrue(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                awaitText(R.string.ui_history_empty)
                val settingsAgain = awaitNode("Settings entry re-open") {
                    it.isClickable && it.contentDescription?.toString() == context.getString(R.string.ui_settings)
                }
                assertTrue(settingsAgain.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                val settingsBack = awaitNode("Visible settings Back control") {
                    it.isClickable && it.contentDescription?.toString() == context.getString(R.string.ui_back)
                }
                assertTrue(settingsBack.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                awaitText(R.string.ui_history_empty)
                evidence += "settings_visible_back=true"
                // Footer navigation is a genuine clickable accessible node, not a screenshot assertion.
                clickText(R.string.ui_keypad)
                awaitText(R.string.ui_number_hint)
                evidence += "recents_to_keypad=true"
                awaitNavState(R.string.ui_keypad, selected = true, actionable = true)
                val recentsTab = awaitNavState(R.string.ui_recent, selected = true, actionable = true)
                evidence += "keypad_selected_recents_actionable=true"
                assertTrue("Return to Recents via labelled navigation", recentsTab.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                awaitText(R.string.ui_history_empty)
                awaitNavState(R.string.ui_recent, selected = true)
                awaitNavState(R.string.ui_keypad, selected = false)
                evidence += "recents_selected_keypad_actionable=true"
                clickText(R.string.ui_keypad)
                awaitText(R.string.ui_number_hint)
                instrumentation.waitForIdleSync()
                automation.waitForIdle(300, 5000)
                assertTrue("System Back closes keypad sheet without leaving phone",
                    automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                awaitText(R.string.ui_history_empty)
                awaitNavState(R.string.ui_recent, selected = true)
                awaitNavState(R.string.ui_keypad, selected = false)
                evidence += "keypad_system_back=true"

                // Exercise actual native pointer and keyboard input, not merely
                // the accessibility click path. Targets are exact named tabs.
                tapNativeNav(R.string.ui_contacts)
                awaitNavState(R.string.ui_contacts, selected = true)
                awaitNavState(R.string.ui_recent, selected = false)
                awaitNode("native touch opens contact directory") {
                    it.isClickable && nodeContains(it, "Alex Demo")
                }
                evidence += "native_tab_pointer_route=true"
                instrumentation.setInTouchMode(false)
                try {
                    val target = awaitNavState(R.string.ui_recent, selected = false)
                    assertTrue("Native tab supports keyboard focus", target.isFocusable)
                    assertTrue("Input focus moves to inactive tab",
                        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS))
                    awaitNode("native tab input focus") { node ->
                        node.contentDescription?.toString() == context.getString(R.string.ui_recent) &&
                            node.refresh() && node.isFocused
                    }
                    instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER)
                    awaitText(R.string.ui_history_empty)
                    awaitNavState(R.string.ui_recent, selected = true)
                    awaitNavState(R.string.ui_contacts, selected = false)
                    evidence += "native_tab_keyboard_route=true"
                } finally {
                    instrumentation.setInTouchMode(true)
                }
            }

            val dial = Intent(Intent.ACTION_DIAL, Uri.parse("tel:2025550100"), context, MainActivity::class.java)
            ActivityScenario.launch<MainActivity>(dial).use { scenario ->
                awaitExact("2025550100")
                val suggested = awaitNode("accessible synthetic suggestion") { node ->
                    node.isClickable && node.actionList.any {
                        it.id == AccessibilityNodeInfo.ACTION_CLICK && it.label?.toString() == context.getString(R.string.ui_suggestion_insert)
                    } && nodeContains(node, syntheticName) && compactDigits(nodeText(node)).contains("12025550100")
                }
                // Verify call targets, including last keypad row, fit the actual viewport.
                // Never perform the call action: only inspect its accessible enabled state.
                val callTitle = context.getString(R.string.ui_call)
                val callAction = awaitCallState(callTitle, enabled = true)
                val lastKey = awaitNode("fully visible last keypad row") {
                    it.isVisibleToUser && it.isClickable && nodeText(it).trim() == "#"
                }
                // The independent keypad control remains actionable while open so it can close the sheet.
                val nav = awaitNavState(R.string.ui_keypad, selected = true, actionable = true)
                val callBounds = Rect().apply { callAction.getBoundsInScreen(this) }
                val lastBounds = Rect().apply { lastKey.getBoundsInScreen(this) }
                val navBounds = Rect().apply { nav.getBoundsInScreen(this) }
                var minTargetPx = 0
                scenario.onActivity { activity -> minTargetPx = (48f * activity.resources.displayMetrics.density).toInt() }
                assertTrue("Call action minimum touch height", callBounds.height() >= minTargetPx)
                assertTrue("Last digit minimum touch height", lastBounds.height() >= minTargetPx)
                assertTrue("Call action above bottom navigation", callBounds.bottom <= navBounds.top)
                assertTrue("Last digit not hidden by pinned call row", lastBounds.bottom <= callBounds.top)
                evidence += "call_action_visible_enabled=true"
                evidence += "keypad_last_row_visible=true"
                if (variant == "compact") evidence += "compact_keypad_visible=true"
                evidence += capture(scenario, output, "keypad")
                assertTrue("Suggestion click must succeed", suggested.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                awaitExact(firstNumber)
                evidence += "action_dial_and_suggestion_fill=true"

                // Actual on-screen erase and clear actions, explicitly not telephone actions.
                val erase = awaitNativeErase()
                val eraseBounds = Rect().apply { erase.getBoundsInScreen(this) }
                assertTrue("Erase target at least 48dp", eraseBounds.height() >= minTargetPx && eraseBounds.width() >= minTargetPx)
                assertTrue("Single native erase action", erase.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                awaitExact(firstNumber.dropLast(1))
                // Resolve a freshly refreshed real node after the first state transition,
                // then require another single action (no re-click or recovery path).
                val eraseAgain = awaitNativeErase()
                assertTrue("Second single native erase action", eraseAgain.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                awaitExact(firstNumber.dropLast(2))
                val clear = awaitNativeErase()
                assertTrue("One named native long-click clears the number", clear.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK))
                awaitText(R.string.ui_number_hint)
                awaitAbsent("erase removed after clear") { it.contentDescription?.toString() == context.getString(R.string.ui_delete_digit) }
                evidence += "erase_and_clear=true"

                awaitCallState(callTitle, enabled = false)
                evidence += "empty_call_action_disabled=true"
                // Long-press 0 inserts only "+", not a complete dial string.
                // Never click Call, even when its native button is enabled.
                val prefix = awaitNode("insert only international prefix") { node ->
                    node.isClickable && node.actionList.any {
                        it.id == AccessibilityNodeInfo.ACTION_LONG_CLICK &&
                            it.label?.toString() == context.getString(R.string.ui_insert_plus)
                    }
                }
                assertTrue(prefix.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK))
                awaitAbsent("empty number hint after inserting prefix") {
                    it.text?.toString() == context.getString(R.string.ui_number_hint)
                }
                awaitCallState(callTitle, enabled = false)
                evidence += "invalid_prefix_call_action_disabled=true"
                awaitExact("+")
                val clearPrefix = awaitNativeErase()
                tapNativeTarget(clearPrefix)
                awaitText(R.string.ui_number_hint)
                awaitAbsent("erase removed after pointer click") { it.contentDescription?.toString() == context.getString(R.string.ui_delete_digit) }
                val one = awaitNode("digit one") { it.isClickable && nodeText(it).trim() == "1" }
                assertTrue(one.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                awaitExact("1")
                awaitCallState(callTitle, enabled = true)
                evidence += "keypad_digit=true"
                evidence += "digit_reenables_call_action=true"

                clickText(R.string.ui_contacts)
                awaitNavState(R.string.ui_contacts, selected = true)
                awaitNavState(R.string.ui_contact_add, selected = false)
                awaitAbsent("keypad action replaced by add contact") { it.contentDescription?.toString() == context.getString(R.string.ui_keypad) }
                evidence += "contacts_selected_add_actionable=true"
                val favoriteContact = awaitNode("visible favorite synthetic contact") { nodeContains(it, "Alex Demo") && it.isClickable }
                assertTrue(favoriteContact.isVisibleToUser)
                evidence += capture(scenario, output, "contacts")
                val jumpLabel = context.getString(R.string.ui11_jump_letter, "D")
                val indexAction = awaitNode("native accessible contact letter jump") {
                    it.contentDescription?.toString() == jumpLabel && it.refresh() && it.isVisibleToUser &&
                        it.className?.toString() == "android.widget.Button" && it.isEnabled && it.isClickable &&
                        it.actionList.any { action -> action.id == AccessibilityNodeInfo.ACTION_CLICK }
                }
                val indexBounds = Rect().apply { indexAction.getBoundsInScreen(this) }
                assertTrue("Contact index has a real visible touch target", !indexBounds.isEmpty)
                assertTrue("Native contact letter jump action must succeed",
                    indexAction.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                val firstContact = awaitNode("visible synthetic contact after letter jump") { nodeContains(it, syntheticName) && it.isClickable }
                assertTrue(firstContact.isVisibleToUser)
                evidence += "contact_index_jump=true"
                val search = awaitNode("accessible contact search") {
                    it.isClickable && it.contentDescription?.toString() == context.getString(R.string.ui_search)
                }
                assertTrue(search.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                val editable = awaitNode("contact search editor") { it.isEditable }
                val replacement = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Synthetic")
                }
                assertTrue(editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, replacement))
                awaitNode("filtered synthetic result") { it.isClickable && nodeContains(it, syntheticName) }
                awaitAbsent("unrelated contact after filter") { nodeContains(it, otherName) }
                evidence += capture(scenario, output, "search")
                evidence += "contacts_search_accessibility=true"
                val clearSearch = awaitNode("Close contact search") {
                    it.isClickable && it.contentDescription?.toString() == context.getString(R.string.ui_clear_search)
                }
                assertTrue(clearSearch.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                val contactSettings = awaitNode("Open contact settings") {
                    it.isClickable && it.contentDescription?.toString() == context.getString(R.string.ui_settings)
                }
                assertTrue(contactSettings.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                awaitText(R.string.ui11_contact_settings)
                evidence += capture(scenario, output, "contact-settings")
                evidence += "contact_settings_route=true"
                assertFalse("UI must never start a telephone session", context.getSystemService(TelecomManager::class.java)!!.isInCall)
            }
            if (variant == "day") {
                // Numeric T9 prefix for "Fixture"; never a real telephone destination.
                val t9 = Intent(Intent.ACTION_DIAL, Uri.parse("tel:3498"), context, MainActivity::class.java)
                ActivityScenario.launch<MainActivity>(t9).use { scenario ->
                    awaitExact("3498")
                    val result = awaitNode("T9 resolves name and its actual number") { node ->
                        node.isClickable && node.actionList.any {
                            it.id == AccessibilityNodeInfo.ACTION_CLICK && it.label?.toString() == context.getString(R.string.ui_suggestion_insert)
                        } && nodeContains(node, otherName) && compactDigits(nodeText(node)).contains("12025550140")
                    }
                    assertTrue(result.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                    awaitExact(otherNumber)
                    evidence += capture(scenario, output, "t9")
                    evidence += "t9_name_to_dial_target=true"
                }
            }
            assertEquals("No call log entries created", 0, rowCount(CallLog.Calls.CONTENT_URI, CallLog.Calls._ID))
            evidence += "no_call_session_or_log=true"
            File(output, "evidence.txt").writeText(evidence.joinToString("\n", postfix = "\n"))
        } finally {
            try {
                withContactWritePermission {
                    // Delete only exact raw-contact IDs created by this test.
                    rawContacts.asReversed().forEach { created ->
                        context.contentResolver.delete(created, null, null)
                    }
                }
            } finally {
                themePreferences.themeMode = originalTheme
                assertEquals("Original product appearance restored", originalTheme, themePreferences.themeMode)
                val restoreLegal = legalPrefs.edit()
                if (hadLegalRevision) restoreLegal.putInt(LegalAcknowledgement.KEY, originalLegalRevision)
                else restoreLegal.remove(LegalAcknowledgement.KEY)
                assertTrue("Restore synthetic legal acknowledgement fixture", restoreLegal.commit())
            }
        }
        awaitContactCount(0)
    }

    /** Targeted 1.1.2 daily history, compact keypad/index and themed updater acceptance. */
    @Test fun ux112TargetedAcceptance() {
        val variant = InstrumentationRegistry.getArguments().getString("darkline_ux112_variant").orEmpty()
        assumeTrue(variant in setOf("day", "night", "amoled", "compact"))
        assertTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        assertTrue(context.getSystemService(RoleManager::class.java)!!.isRoleHeld(RoleManager.ROLE_DIALER))
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.READ_CONTACTS))
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.READ_CALL_LOG))
        assertEquals(0, rowCount(ContactsContract.Contacts.CONTENT_URI, ContactsContract.Contacts._ID))
        assertEquals(0, rowCount(CallLog.Calls.CONTENT_URI, CallLog.Calls._ID))
        assertFalse(context.getSystemService(TelecomManager::class.java)!!.isInCall)
        val token = InstrumentationRegistry.getArguments().getString("darkline_ui_token").orEmpty()
        assertTrue(token.matches(Regex("[0-9]{10,24}")))
        val output = File(context.cacheDir, "darkline-ux112-$variant-$token")
        assertTrue(output.mkdir())
        val evidence = mutableListOf<String>()
        val rawContacts = mutableListOf<Uri>()
        val theme = MediaPreferences(context)
        val previousTheme = theme.themeMode
        val requested = when (variant) { "night" -> "dark"; "amoled" -> "amoled"; else -> "light" }
        val legalPrefs = context.getSharedPreferences(LegalAcknowledgement.PREFS, android.content.Context.MODE_PRIVATE)
        val hadLegal = legalPrefs.contains(LegalAcknowledgement.KEY)
        val legalRevision = LegalAcknowledgement.currentRevision(context)
        val zone = java.time.ZoneId.systemDefault()
        val todayStart = java.time.LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli()
        val now = System.currentTimeMillis()
        val prior = maxOf(todayStart, now - 60_000)
        val yesterday = java.time.LocalDate.now(zone).minusDays(1).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val fixtureNumber = "+12025550190"
        try {
            theme.themeMode = requested
            withContactWritePermission {
                ('A'..'Z').forEachIndexed { index, letter ->
                    rawContacts += addContact("$letter Index fixture", listOf("+120255501" + index.toString().padStart(2, '0')))
                }
            }
            awaitContactCount(26)
            // Platform providers restrict call-log writes independently of shell permission.
            // Exercise the actual production renderer with a test-only in-memory history snapshot;
            // the second ActivityScenario below uses normal application content and providers.
            val fixtures = listOf(
                HistoryEvent(1L, fixtureNumber, null, null, now, 13, CallKind.Incoming, null, null, false),
                HistoryEvent(2L, fixtureNumber, null, null, prior, 27, CallKind.Outgoing, null, null, false),
                HistoryEvent(3L, fixtureNumber, null, null, yesterday, 0, CallKind.Missed, null, null, false),
            )
            val groups = groupHistoryByDay(fixtures, "", null, "US", emptyMap(), zone = zone)
            assertEquals(2, groups.size)
            assertEquals(2, groups.first().groups.single().entries.size)
            assertEquals(0, rowCount(CallLog.Calls.CONTENT_URI, CallLog.Calls._ID))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        DarkLinePhoneTheme {
                            Surface(Modifier.fillMaxSize().systemBarsPadding()) {
                                HistoryPane(
                                    groups = groups, filter = null, onFilter = {},
                                    contacts = emptyMap(), region = "US", accounts = emptyMap(),
                                    isDialer = true, canRead = true, alertGate = NotificationGate.None,
                                    localLabels = emptyMap(), loading = false, failed = false, filtered = false,
                                    onDefault = {}, onRoleHelp = {}, onPermission = {}, onAlerts = {},
                                    onAppSettings = {}, onOpen = {}, onDial = { error("Unexpected dial callback in renderer fixture") },
                                    onCopy = {}, onFillDialer = {}, onAddContact = {}, onRetry = {},
                                )
                            }
                        }
                    }
                }
                awaitText(R.string.ui_today)
                awaitText(R.string.ui_yesterday)
                evidence += "ux112_recents_day_groups=true"
                val group = awaitNode("Repeated calls in one calendar day") {
                    it.refresh() && it.isClickable && nodeContains(it, context.getString(R.string.ui12_history_expand, 2))
                }
                assertTrue(group.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                awaitNode("Expanded same-day calls") {
                    it.isClickable && nodeContains(it, context.getString(R.string.ui12_history_collapse, 2))
                }
                awaitExact(exactTimeLabel(now) + " • " + durationLabel(13))
                awaitExact(exactTimeLabel(prior) + " • " + durationLabel(27))
                evidence += "ux112_recents_expand_exact_time=true"
                evidence += capture(scenario, output, "recents112")
                val more = awaitNode("Named long-press call actions") {
                    it.refresh() && it.isClickable && nodeContains(it, context.getString(R.string.ui12_history_collapse, 2)) &&
                        it.actionList.any { action -> action.id == AccessibilityNodeInfo.ACTION_LONG_CLICK &&
                            action.label?.toString() == context.getString(R.string.ui12_history_actions) }
                }
                assertTrue(more.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK))
                awaitNode("Copy number in real context menu") { it.isClickable && nodeContains(it, context.getString(R.string.ui_copy_number)) }
                awaitNode("Open in keypad in real context menu") { it.isClickable && nodeContains(it, context.getString(R.string.ui12_open_keypad)) }
                assertTrue(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                awaitAbsent("Context menu dismissed") { it.text?.toString() == context.getString(R.string.ui12_open_keypad) }
                evidence += "ux112_recents_context_menu=true"
                evidence += "recents112_fixture=production_composable_synthetic_events"
            }
            assertEquals(0, rowCount(CallLog.Calls.CONTENT_URI, CallLog.Calls._ID))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                if (LegalAcknowledgement.needsAcknowledgement(legalRevision, fromDialIntent = false)) {
                    awaitText(R.string.legal_welcome_title)
                    assertTrue(legalButton(R.string.legal_later).performAction(AccessibilityNodeInfo.ACTION_CLICK))
                }
                awaitText(R.string.ui_recent)
                scenario.onActivity { activity ->
                    val cfg = activity.resources.configuration
                    val dark = cfg.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
                    if (variant == "compact" || variant == "amoled") assertTrue("Actual compact viewport", cfg.screenWidthDp in 300..400)
                    assertEquals(requested, theme.themeMode)
                    evidence += "viewport_dp=${cfg.screenWidthDp}x${cfg.screenHeightDp}; system_night=$dark; app_theme=$requested"
                }

                clickText(R.string.ui_keypad)
                awaitText(R.string.ui_number_hint)
                val call = awaitCallState(context.getString(R.string.ui_call), enabled = false)
                val last = awaitNode("Last keypad digit is visible") { it.isClickable && nodeText(it).trim() == "#" }
                val callBounds = Rect().apply { call.getBoundsInScreen(this) }
                val lastBounds = Rect().apply { last.getBoundsInScreen(this) }
                var maximumGap = 0
                scenario.onActivity { maximumGap = (160 * it.resources.displayMetrics.density).toInt() }
                assertTrue("No giant gap below keypad digits", callBounds.top - lastBounds.bottom in 0..maximumGap)
                evidence += "ux112_keypad_low_layout=true"
                evidence += capture(scenario, output, "keypad112")
                assertTrue(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
                awaitNavState(R.string.ui_recent, selected = true)
                clickText(R.string.ui_contacts)
                awaitNavState(R.string.ui_contacts, selected = true)
                val rail = awaitNode("Dense contact index actual native control") {
                    it.refresh() && it.isVisibleToUser && it.contentDescription?.toString() == context.getString(R.string.ui12_alphabet_index) &&
                        it.className?.toString() == "android.widget.SeekBar"
                }
                val zAction = rail.actionList.single { it.label?.toString() == context.getString(R.string.ui11_jump_letter, "Z") }
                assertTrue(rail.performAction(zAction.id))
                awaitNode("Jumped to the actual Z section") { it.isClickable && nodeContains(it, "Z Index fixture") }
                evidence += "ux112_contacts_dense_index_jump=true"
                val freshRail = awaitNode("Fresh dense contact rail") {
                    it.refresh() && it.isVisibleToUser && it.contentDescription?.toString() == context.getString(R.string.ui12_alphabet_index)
                }
                swipeIndexToStart(freshRail)
                awaitNode("Swiped to the actual A section") { it.isClickable && nodeContains(it, "A Index fixture") }
                evidence += "ux112_contacts_dense_index_swipe=true"
                evidence += capture(scenario, output, "contacts112")

                clickText(R.string.ui_recent)
                awaitNavState(R.string.ui_recent, selected = true)
                val settings = awaitNode("Settings entry") {
                    it.isClickable && it.contentDescription?.toString() == context.getString(R.string.ui_settings)
                }
                assertTrue(settings.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                val preferences = awaitNode("Phone preferences") { it.isClickable && nodeContains(it, context.getString(R.string.ui_preferences)) }
                assertTrue(preferences.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                val updates = awaitNode("Updates entry") {
                    it.isClickable && listOf("Updates", "Обновления").any { label -> nodeContains(it, label) }
                }
                assertTrue(updates.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                val versionLabel = awaitNode("Actual installed version label") { it.text?.toString() in setOf("Installed version", "Установленная версия") }
                @Suppress("DEPRECATION")
                val installedVersion = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
                assertTrue(installedVersion.isNotEmpty())
                awaitExact(installedVersion)
                awaitNode("Ready update status") { it.text?.toString() in setOf("Ready to check", "Готово к проверке") }
                awaitNode("Explicit update check action (not clicked)") {
                    it.isClickable && listOf("Check for updates", "Проверить обновления").any { label -> nodeContains(it, label) }
                }
                evidence += "ux112_updater_visible_version=true"
                val receipt = capture(scenario, output, "updater112")
                evidence += receipt
                val luminance = receipt.substringAfter("luminance=").toInt()
                if (requested == "dark" || requested == "amoled") assertTrue("Dark updater rendered with dark surface", luminance <= 100)
                assertTrue("Actual updater label has contrast", screenshotContrast(File(output, "updater112.png"), versionLabel) >= 55)
                evidence += "ux112_updater_text_contrast=true"
            }
            assertFalse("No real telephone call", context.getSystemService(TelecomManager::class.java)!!.isInCall)
            assertEquals("No call history was written", 0, rowCount(CallLog.Calls.CONTENT_URI, CallLog.Calls._ID))
        } finally {
            try {
                if (rawContacts.isNotEmpty()) withContactWritePermission {
                    rawContacts.asReversed().forEach { uri -> context.contentResolver.delete(uri, null, null) }
                }
            } finally {
                theme.themeMode = previousTheme
                val restore = legalPrefs.edit()
                if (hadLegal) restore.putInt(LegalAcknowledgement.KEY, legalRevision) else restore.remove(LegalAcknowledgement.KEY)
                assertTrue(restore.commit())
            }
            // The driver may continue independent methods after a failed UX assertion only
            // if the disposable fixture has actually been fully restored.
            assertEquals("System call history remains empty", 0, rowCount(CallLog.Calls.CONTENT_URI, CallLog.Calls._ID))
            awaitContactCount(0)
            assertFalse("No active telephone call", context.getSystemService(TelecomManager::class.java)!!.isInCall)
            assertTrue("No real session", com.darkline.phone.telecom.Session.stream.value.calls.isEmpty())
            File(output, "fixture-clean.txt").writeText("synthetic_contacts_removed=true\nreal_call_log_empty=true\nreal_session_empty=true\n")
        }
        evidence += "no_call_session_or_log=true"
        File(output, "evidence.txt").writeText(evidence.joinToString("\n", postfix = "\n"))
    }

    private fun swipeIndexToStart(target: AccessibilityNodeInfo) {
        assertTrue(target.refresh())
        val bounds = Rect().apply { target.getBoundsInScreen(this) }
        assertTrue(bounds.height() >= 100 && bounds.width() > 0)
        val time = SystemClock.uptimeMillis()
        val x = bounds.exactCenterX()
        val events = listOf(
            MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, x, bounds.bottom - 1f, 0),
            MotionEvent.obtain(time, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, x, bounds.top + 1f, 0),
            MotionEvent.obtain(time, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, bounds.top + 1f, 0),
        )
        try {
            events.forEach { event ->
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                assertTrue("Native index swipe event", automation.injectInputEvent(event, true))
            }
        } finally { events.forEach { it.recycle() } }
    }

    private fun screenshotContrast(file: File, target: AccessibilityNodeInfo): Int {
        assertTrue(target.refresh())
        val image = BitmapFactory.decodeFile(file.absolutePath) ?: throw AssertionError("Rendered updater screenshot")
        try {
            val bounds = Rect().apply { target.getBoundsInScreen(this) }
            assertTrue(bounds.intersect(0, 0, image.width, image.height))
            var low = 255
            var high = 0
            for (y in bounds.top until bounds.bottom) for (x in bounds.left until bounds.right) {
                val pixel = image.getPixel(x, y)
                val light = (Color.red(pixel) * 299 + Color.green(pixel) * 587 + Color.blue(pixel) * 114) / 1000
                low = minOf(low, light)
                high = maxOf(high, light)
            }
            return high - low
        } finally { image.recycle() }
    }

    /** Targeted patch acceptance: only legal disclosure, acknowledgement and link UI. */
    @Test fun legalSurfaceAcceptance() {
        val variant = InstrumentationRegistry.getArguments().getString("darkline_legal_variant").orEmpty()
        assumeTrue(variant in setOf("day", "night", "amoled", "compact"))
        assertTrue("Only a disposable emulator", Build.HARDWARE in setOf("ranchu", "goldfish"))
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.READ_CONTACTS))
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.READ_CALL_LOG))
        assertEquals("No private contacts in the synthetic fixture", 0, rowCount(ContactsContract.Contacts.CONTENT_URI, ContactsContract.Contacts._ID))
        assertEquals("No private call history in the synthetic fixture", 0, rowCount(CallLog.Calls.CONTENT_URI, CallLog.Calls._ID))
        assertFalse("No active telephone session", context.getSystemService(TelecomManager::class.java)!!.isInCall)
        val token = InstrumentationRegistry.getArguments().getString("darkline_ui_token").orEmpty()
        assertTrue(token.matches(Regex("[0-9]{10,24}")))
        val output = File(context.cacheDir, "darkline-legal-$variant-$token")
        assertTrue(output.mkdir())
        val evidence = mutableListOf<String>()
        val theme = MediaPreferences(context)
        val originalTheme = theme.themeMode
        val requested = when (variant) { "night" -> "dark"; "amoled" -> "amoled"; else -> "light" }
        val prefs = context.getSharedPreferences(LegalAcknowledgement.PREFS, android.content.Context.MODE_PRIVATE)
        val had = prefs.contains(LegalAcknowledgement.KEY)
        val original = LegalAcknowledgement.currentRevision(context)
        try {
            theme.themeMode = requested
            assertEquals(requested, theme.themeMode)
            exerciseLegalWelcome(prefs, evidence)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                assertLegalReopen(evidence)
                scenario.onActivity { activity ->
                    val cfg = activity.resources.configuration
                    val dark = cfg.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
                    assertEquals(requested, theme.themeMode)
                    if (variant == "compact") assertTrue("Compact viewport", cfg.screenWidthDp in 300..400)
                    evidence += "viewport_dp=${cfg.screenWidthDp}x${cfg.screenHeightDp}; system_night=$dark; app_theme=$requested"
                }
                val settings = awaitNode("Settings entry") {
                    it.isClickable && it.contentDescription?.toString() == context.getString(R.string.ui_settings)
                }
                assertTrue(settings.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                exerciseLegalSettings(scenario, output, evidence)
            }
            assertFalse("No call was started", context.getSystemService(TelecomManager::class.java)!!.isInCall)
            assertEquals("No call log created", 0, rowCount(CallLog.Calls.CONTENT_URI, CallLog.Calls._ID))
            evidence += "no_call_session_or_log=true"
            File(output, "evidence.txt").writeText(evidence.joinToString("\n", postfix = "\n"))
        } finally {
            theme.themeMode = originalTheme
            assertEquals(originalTheme, theme.themeMode)
            val restore = prefs.edit()
            if (had) restore.putInt(LegalAcknowledgement.KEY, original) else restore.remove(LegalAcknowledgement.KEY)
            assertTrue(restore.commit())
        }
    }

    private fun exerciseLegalWelcome(legalPrefs: android.content.SharedPreferences, evidence: MutableList<String>) {
        // Only the isolated synthetic preference is reset; actual product UI performs
        // acknowledgement. No live URL, diagnostic report, consent or call is opened.
        assertTrue(legalPrefs.edit().remove(LegalAcknowledgement.KEY).commit())
        ActivityScenario.launch(MainActivity::class.java).use {
            awaitText(R.string.legal_welcome_title)
            assertTrue(legalButton(R.string.legal_later).performAction(AccessibilityNodeInfo.ACTION_CLICK))
            awaitText(R.string.ui_recent)
            assertEquals("Later does not record acknowledgement", 0, LegalAcknowledgement.currentRevision(context))
            evidence += "legal_later_no_ack=true"
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            awaitText(R.string.legal_welcome_title)
            assertTrue(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
            awaitText(R.string.ui_recent)
            assertEquals("Back does not record acknowledgement", 0, LegalAcknowledgement.currentRevision(context))
            evidence += "legal_back_no_ack=true"
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            awaitText(R.string.legal_welcome_title)
            // AndroidX ActivityScenario matches lifecycle events against the original
            // launch Intent. MainActivity correctly changes that Intent on a warm
            // ACTION_DIAL, so close() would otherwise miss DESTROYED and time out.
            // Restore only the test harness launch metadata AFTER the actual assertions.
            var launchIntent: Intent? = null
            scenario.onActivity { activity ->
                launchIntent = Intent(activity.intent)
                assertNotEquals("Warm test starts without a dial intent", Intent.ACTION_DIAL, activity.intent.action)
                assertNull("Warm test starts without dial data", activity.intent.data)
            }
            val warmUri = Uri.parse("tel:2025550100")
            try {
                scenario.onActivity { activity ->
                    activity.startActivity(Intent(Intent.ACTION_DIAL, warmUri, activity, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
                }
                awaitExact("2025550100")
                awaitAbsent("warm ACTION_DIAL dismisses informational modal") { nodeContains(it, context.getString(R.string.legal_welcome_title)) }
                scenario.onActivity { activity ->
                    assertEquals("Actual warm ACTION_DIAL received by MainActivity", Intent.ACTION_DIAL, activity.intent.action)
                    assertEquals("Actual warm intent data retained", warmUri, activity.intent.data)
                    assertEquals("Actual parsed warm dial number", "2025550100", activity.dialIntent?.second)
                }
                assertEquals("Warm dial intent never records acknowledgement", 0, LegalAcknowledgement.currentRevision(context))
                evidence += "legal_warm_dial_intent_without_ack=true"
            } finally {
                // Cleanup is test-only and runs even after an assertion failure.
                // Do not change the production onNewIntent contract or the observed dial state.
                scenario.onActivity { activity -> activity.setIntent(requireNotNull(launchIntent)) }
            }
        }
        val directDial = Intent(Intent.ACTION_DIAL, Uri.parse("tel:2025550100"), context, MainActivity::class.java)
        ActivityScenario.launch<MainActivity>(directDial).use {
            awaitExact("2025550100")
            awaitAbsent("legal welcome must not cover ACTION_DIAL") { nodeContains(it, context.getString(R.string.legal_welcome_title)) }
            assertEquals("A dial intent never records acknowledgement", 0, LegalAcknowledgement.currentRevision(context))
            evidence += "legal_dial_intent_without_ack=true"
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            awaitText(R.string.legal_welcome_title)
            assertTrue(legalButton(R.string.legal_ack_continue).performAction(AccessibilityNodeInfo.ACTION_CLICK))
            awaitText(R.string.ui_recent)
            assertEquals("Acknowledgement persisted", LegalAcknowledgement.REVISION, LegalAcknowledgement.currentRevision(context))
        }
        assertTrue(LegalAcknowledgement.needsAcknowledgement(LegalAcknowledgement.REVISION - 1, fromDialIntent = false))
        assertFalse(LegalAcknowledgement.needsAcknowledgement(LegalAcknowledgement.REVISION, fromDialIntent = false))
        assertFalse(LegalAcknowledgement.needsAcknowledgement(0, fromDialIntent = true))
        val expectedLegalLinks = setOf(
            "https://github.com/DarkLineDIXX/darkline-phone/blob/main/docs/legal/terms.md",
            "https://github.com/DarkLineDIXX/darkline-phone/blob/main/docs/legal/privacy.md",
            "https://github.com/DarkLineDIXX/darkline-phone/blob/main/docs/legal/diagnostics-consent.md",
            "https://github.com/DarkLineDIXX/darkline-phone/blob/main/LICENSE",
            "https://github.com/DarkLineDIXX/darkline-phone",
        )
        assertEquals(expectedLegalLinks, LegalDocument.entries.map { it.url }.toSet())
        assertTrue(LegalDocument.entries.all { doc -> doc.intent().action == Intent.ACTION_VIEW &&
            doc.intent().data?.toString() == doc.url && doc.intent().hasCategory(Intent.CATEGORY_BROWSABLE) })
        evidence += "legal_fixed_https_links=true"

    }

    private fun assertLegalReopen(evidence: MutableList<String>) {
        awaitText(R.string.ui_recent)
        awaitAbsent("acknowledged user is not interrupted on later launch") {
            it.text?.toString() == context.getString(R.string.legal_welcome_title)
        }
        evidence += "legal_ack_persisted=true"
    }

    private fun exerciseLegalSettings(scenario: ActivityScenario<MainActivity>, output: File, evidence: MutableList<String>) {
        awaitText(R.string.sc_search)
        val field = awaitNode("Settings search input") { it.isEditable && it.isEnabled &&
            it.actionList.any { action -> action.id == AccessibilityNodeInfo.ACTION_SET_TEXT } }
        val legalQuery = context.getString(R.string.legal_title)
        assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, android.os.Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, legalQuery)
        }))
        val legal = awaitNode("Legal information search result inside Settings") {
            !it.isEditable && it.isClickable && it.isEnabled && nodeContains(it, legalQuery) &&
                !nodeContains(it, context.getString(R.string.sc_search))
        }
        assertTrue(legal.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        awaitText(R.string.legal_title)
        awaitNode("Terms external link card") {
            it.isClickable && nodeContains(it, context.getString(R.string.legal_terms)) &&
                nodeContains(it, context.getString(R.string.legal_external_link))
        }
        awaitNode("Privacy external link card") {
            it.isClickable && nodeContains(it, context.getString(R.string.legal_privacy))
        }
        evidence += capture(scenario, output, "legal")
        evidence += "legal_settings_route=true"
        assertTrue(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
        awaitText(R.string.sc_search)
        awaitNode("Preserved legal search on return to Settings") { it.isEditable && nodeContains(it, legalQuery) }
    }

    /** Real user font scale on the disposable emulator, independent of keypad geometry. */
    @Test fun legalLargeFontAcceptance() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("darkline_legal_font_scale") == "1")
        assertTrue("Only a disposable emulator", Build.HARDWARE in setOf("ranchu", "goldfish"))
        assertEquals("Synthetic call history must be empty", 0, rowCount(CallLog.Calls.CONTENT_URI, CallLog.Calls._ID))
        val token = InstrumentationRegistry.getArguments().getString("darkline_ui_token").orEmpty()
        assertTrue(token.matches(Regex("[0-9]{10,24}")))
        val output = File(context.cacheDir, "darkline-ui-legal-font-$token")
        assertTrue(output.mkdir())
        val prefs = context.getSharedPreferences(LegalAcknowledgement.PREFS, android.content.Context.MODE_PRIVATE)
        val had = prefs.contains(LegalAcknowledgement.KEY)
        val original = LegalAcknowledgement.currentRevision(context)
        var observedScale = 0f
        try {
            assertTrue(prefs.edit().remove(LegalAcknowledgement.KEY).commit())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    observedScale = activity.resources.configuration.fontScale
                    assertTrue("Actual system font scale must be enlarged", observedScale >= 1.25f)
                }
                awaitText(R.string.legal_welcome_title)
                assertTrue(legalButton(R.string.legal_later).performAction(AccessibilityNodeInfo.ACTION_CLICK))
                awaitText(R.string.ui_recent)
                assertEquals(0, LegalAcknowledgement.currentRevision(context))
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                awaitText(R.string.legal_welcome_title)
                assertTrue(legalButton(R.string.legal_ack_continue).performAction(AccessibilityNodeInfo.ACTION_CLICK))
                awaitText(R.string.ui_recent)
                assertEquals(LegalAcknowledgement.REVISION, LegalAcknowledgement.currentRevision(context))
            }
            assertTrue("No call or report was started", !context.getSystemService(TelecomManager::class.java)!!.isInCall)
            File(output, "evidence.txt").writeText("font_scale=$observedScale\nlegal_controls_reachable=true\nlegal_large_font_ack=true\n")
        } finally {
            val restore = prefs.edit()
            if (had) restore.putInt(LegalAcknowledgement.KEY, original) else restore.remove(LegalAcknowledgement.KEY)
            assertTrue(restore.commit())
        }
    }

    private fun legalButton(id: Int): AccessibilityNodeInfo = awaitNode("legal acknowledgement button") {
        it.refresh() && it.isVisibleToUser && it.isEnabled && it.isClickable && nodeContains(it, context.getString(id)) &&
            it.actionList.any { action -> action.id == AccessibilityNodeInfo.ACTION_CLICK }
    }

    private fun rowCount(uri: Uri, id: String): Int =
        context.contentResolver.query(uri, arrayOf(id), null, null, null)?.use { it.count }
            ?: throw AssertionError("Provider did not return a cursor")

    private fun awaitContactCount(expected: Int) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        do {
            if (rowCount(ContactsContract.Contacts.CONTENT_URI, ContactsContract.Contacts._ID) == expected) return
            Thread.sleep(100)
        } while (System.nanoTime() < deadline)
        assertEquals("Synthetic contact count", expected, rowCount(ContactsContract.Contacts.CONTENT_URI, ContactsContract.Contacts._ID))
    }

    private fun withContactWritePermission(block: () -> Unit) {
        automation.adoptShellPermissionIdentity(Manifest.permission.WRITE_CONTACTS)
        try { block() } finally { automation.dropShellPermissionIdentity() }
    }

    private fun addContact(name: String, numbers: List<String>, favorite: Boolean = false): Uri {
        val ops = arrayListOf(
            ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                .withValue(ContactsContract.RawContacts.STARRED, if (favorite) 1 else 0).build(),
            ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name).build(),
        )
        for (number in numbers) ops += ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
            .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
            .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
            .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, number)
            .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE).build()
        return context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops).first().uri
            ?: throw AssertionError("Fixture insertion returned no raw-contact ID")
    }

    private fun visibleNodes(): List<AccessibilityNodeInfo> {
        val root = automation.rootInActiveWindow ?: return emptyList()
        val nodes = arrayListOf<AccessibilityNodeInfo>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addLast(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            if (n.packageName?.toString() == pkg && n.isVisibleToUser) nodes += n
            repeat(n.childCount) { i -> n.getChild(i)?.let(queue::addLast) }
        }
        return nodes
    }

    private fun nodeText(node: AccessibilityNodeInfo): String = buildString {
        node.text?.let { append(it); append(' ') }
        node.contentDescription?.let { append(it); append(' ') }
        repeat(node.childCount) { i -> node.getChild(i)?.let { append(nodeText(it)) } }
    }

    private fun nodeContains(node: AccessibilityNodeInfo, value: String): Boolean =
        nodeText(node).contains(value)

    private fun awaitNode(description: String, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(18)
        do {
            visibleNodes().firstOrNull(predicate)?.let { return it }
            Thread.sleep(200)
        } while (System.nanoTime() < deadline)
        // This test is emulator-only and refuses any pre-existing contacts/call
        // history. The visible app-only node summary therefore describes the
        // synthetic fixture and can identify real platform semantics mismatches.
        val summary = visibleNodes().take(80).joinToString("\n") { node ->
            val bounds = Rect().apply { node.getBoundsInScreen(this) }
            "class=${node.className}; enabled=${node.isEnabled}; click=${node.isClickable}; " +
                "selected=${node.isSelected}; id=${node.viewIdResourceName}; bounds=$bounds; " +
                "actions=${node.actionList.map { "${it.id}:${it.label}" }}; " +
                "text=${node.text?.toString()?.take(100)}; description=${node.contentDescription?.toString()?.take(100)}"
        }
        throw AssertionError("Missing production accessibility node: $description\nVisible synthetic controls:\n$summary")
    }

    private fun awaitAbsent(description: String, predicate: (AccessibilityNodeInfo) -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(18)
        do {
            if (visibleNodes().none(predicate)) return
            Thread.sleep(200)
        } while (System.nanoTime() < deadline)
        throw AssertionError("Unexpected production accessibility node: $description")
    }

    private fun awaitExact(text: String) = awaitNode("expected visible string") { node ->
        node.text?.toString() == text || node.contentDescription?.toString() == text
    }

    private fun awaitText(id: Int) = awaitExact(context.getString(id))

    private fun awaitCallState(callTitle: String, enabled: Boolean): AccessibilityNodeInfo {
        fun isCall(node: AccessibilityNodeInfo): Boolean {
            val label = node.contentDescription?.toString() ?: return false
            return label == callTitle || label.startsWith("$callTitle • ")
        }
        fun correct(node: AccessibilityNodeInfo): Boolean =
            node.refresh() && node.isVisibleToUser && isCall(node) &&
                node.className?.toString() == "android.widget.Button" &&
                node.isEnabled == enabled && node.isClickable == enabled &&
                node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK } == enabled
        val target = awaitNode("native call action enabled=$enabled") { isCall(it) && correct(it) }
        val controls = visibleNodes().filter(::isCall)
        assertTrue("One or two distinct native primary call actions", controls.size in 1..2)
        assertTrue("Every primary call action has the correct native enabled/action state",
            controls.all(::correct))
        val bounds = controls.map { Rect().apply { it.getBoundsInScreen(this) } }
        assertEquals("Distinct call targets", controls.size, bounds.distinct().size)
        return target
    }

    private fun awaitNavState(id: Int, selected: Boolean, actionable: Boolean = !selected): AccessibilityNodeInfo {
        val label = context.getString(id)
        val target = awaitNode("native navigation $label selected=$selected") { node ->
            node.contentDescription?.toString() == label &&
                node.refresh() && node.isVisibleToUser && node.isEnabled &&
                node.className?.toString() == "android.widget.Button" &&
                node.contentDescription?.toString() == label && node.isSelected == selected &&
                if (!actionable) !node.isClickable &&
                    node.actionList.none { it.id == AccessibilityNodeInfo.ACTION_CLICK }
                else node.isClickable &&
                    node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }
        }
        val count = visibleNodes().count { node ->
            node.contentDescription?.toString() == label &&
                node.refresh() && node.isVisibleToUser && node.contentDescription?.toString() == label
        }
        assertEquals("Exactly one accessibility node for native tab $label", 1, count)
        return target
    }

    private fun awaitNativeErase(): AccessibilityNodeInfo {
        val label = context.getString(R.string.ui_delete_digit)
        val clearLabel = context.getString(R.string.ui_clear_number)
        val target = awaitNode("fresh native erase/clear control") { node ->
            node.contentDescription?.toString() == label && node.refresh() &&
                node.isVisibleToUser && node.isEnabled && node.isClickable && node.isLongClickable &&
                node.className?.toString() == "android.widget.Button" &&
                node.contentDescription?.toString() == label &&
                node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK } &&
                node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_LONG_CLICK && it.label?.toString() == clearLabel }
        }
        val matching = visibleNodes().count { node ->
            node.contentDescription?.toString() == label && node.refresh() &&
                node.isVisibleToUser && node.contentDescription?.toString() == label
        }
        assertEquals("Exactly one native actionable erase control", 1, matching)
        assertTrue("Erase control remains current", target.refresh())
        return target
    }

    private fun tapNativeNav(id: Int) = tapNativeTarget(awaitNavState(id, selected = false))

    private fun tapNativeTarget(target: AccessibilityNodeInfo) {
        val bounds = Rect().apply { target.getBoundsInScreen(this) }
        assertFalse("Native control must have a nonempty touch target", bounds.isEmpty)
        val time = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN,
            bounds.exactCenterX(), bounds.exactCenterY(), 0)
        val up = MotionEvent.obtain(time, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP,
            bounds.exactCenterX(), bounds.exactCenterY(), 0)
        try {
            down.source = InputDevice.SOURCE_TOUCHSCREEN
            up.source = InputDevice.SOURCE_TOUCHSCREEN
            assertTrue("Touch native control down", automation.injectInputEvent(down, true))
            assertTrue("Touch native control up", automation.injectInputEvent(up, true))
        } finally {
            down.recycle()
            up.recycle()
        }
    }

    private fun clickText(id: Int) {
        // This helper is exclusively for unselected footer navigation, never a call.
        val target = awaitNavState(id, selected = false)
        assertTrue(target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    private fun capture(scenario: ActivityScenario<MainActivity>, output: File, screen: String): String {
        instrumentation.waitForIdleSync()
        val ready = CountDownLatch(1)
        var status = PixelCopy.ERROR_UNKNOWN
        lateinit var image: Bitmap
        scenario.onActivity { activity ->
            val decor = activity.window.decorView
            assertTrue(decor.width > 0 && decor.height > 0)
            image = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
            // Copy this activity's own window, never the full device screen or notification shade.
            PixelCopy.request(activity.window, image, { result -> status = result; ready.countDown() }, Handler(Looper.getMainLooper()))
        }
        assertTrue("PixelCopy timed out", ready.await(10, TimeUnit.SECONDS))
        assertEquals("PixelCopy failed", PixelCopy.SUCCESS, status)
        val samples = ArrayList<Double>()
        for (y in 0 until image.height step (image.height / 20).coerceAtLeast(1)) {
            for (x in 0 until image.width step (image.width / 20).coerceAtLeast(1)) {
                val p = image.getPixel(x, y)
                samples += 0.2126 * Color.red(p) + 0.7152 * Color.green(p) + 0.0722 * Color.blue(p)
            }
        }
        assertTrue("Screenshot has no visible UI contrast", samples.maxOrNull()!! - samples.minOrNull()!! > 25)
        val averageLuminance = samples.average()
        if (screen == "keypad") {
            val requested = when (InstrumentationRegistry.getArguments().getString("darkline_ui_variant")) {
                "night" -> "dark"; "amoled" -> "amoled"; else -> "light"
            }
            assertEquals("Actual keypad captured under product appearance", requested, MediaPreferences(context).themeMode)
            assertTrue("Actual rendered keypad luminance $averageLuminance for $requested theme",
                if (requested != "light") averageLuminance <= 100.0 else averageLuminance >= 150.0)
        }
        val width = image.width
        val height = image.height
        File(output, "$screen.png").outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        image.recycle()
        return "$screen=${width}x$height; luminance=${averageLuminance.toInt()}"
    }
}
