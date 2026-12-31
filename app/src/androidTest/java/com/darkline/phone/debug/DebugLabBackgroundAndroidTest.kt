// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.debug

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.view.Display
import android.app.KeyguardManager
import android.telecom.TelecomManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.R
import com.darkline.phone.telecom.Session
import com.darkline.phone.ui.MainActivity
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Actual app timer and actual notification metadata on a disposable emulator. No Telecom actions,
 * no writes to Session/CallLog/Contacts, no sending and no real network call. The runner must grant
 * only the normal app phone-state and notification permissions before instrumentation.
 */
@RunWith(AndroidJUnit4::class)
class DebugLabBackgroundAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val manager get() = requireNotNull(context.getSystemService(NotificationManager::class.java))
    private fun notices() = manager.activeNotifications.filter { it.id == DebugLabBackground.NOTIFICATION_ID }

    private fun disposableOnly() {
        assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE))
        if (Build.VERSION.SDK_INT >= 33) assertEquals(PackageManager.PERMISSION_GRANTED,
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS))
        assertTrue(manager.areNotificationsEnabled())
        assertTrue(Session.stream.value.calls.isEmpty())
        instrumentation.runOnMainSync { DebugLabBackground.cancel() }
    }

    private fun labIntent() = Intent(context, MainActivity::class.java)
        .setAction(Intent.ACTION_DIAL)

    private fun openLab() {
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("dialpad_digit_2").fetchSemanticsNodes().isNotEmpty() }
        for (digit in '1'..'9') compose.onNodeWithTag("dialpad_digit_$digit").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("debug_lab_root").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun arm(delaySeconds: Int = 3) {
        compose.onNodeWithText(context.getString(R.string.lab_seconds_short, delaySeconds)).performScrollTo().performClick()
        compose.onNodeWithTag("debug_lab_background_switch").performScrollTo().performClick()
        compose.onNodeWithTag("debug_lab_start").assertIsDisplayed().performClick()
        compose.onNodeWithTag("debug_lab_background_countdown").assertIsDisplayed()
    }

    // Keep the historical exact selector used by earlier engineering workflows; current
    // behavior intentionally requests ordinary high-importance test notification delivery.
    @Test fun backgroundTimeoutProducesSilentTestNotificationAndOneTimeSyntheticOpen() {
        disposableOnly()
        val before = Session.stream.value.calls
        try {
            ActivityScenario.launch<MainActivity>(labIntent()).use { scenario ->
                openLab(); arm()
                scenario.moveToState(Lifecycle.State.CREATED) // actual Activity ON_STOP
                assertTrue("Test must survive Activity stop in the same process",
                    DebugLabBackground.status.value is BackgroundLabStatus.Counting ||
                        DebugLabBackground.status.value is BackgroundLabStatus.Ready)
                val deadline = SystemClock.elapsedRealtime() + 12_000L
                while (notices().isEmpty() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(100)
                val notification = notices().single().notification
                assertEquals(DebugLabBackground.CHANNEL_ID, notification.channelId)
                assertEquals(Notification.CATEGORY_STATUS, notification.category)
                assertNull(notification.fullScreenIntent)
                assertTrue(notification.actions.isNullOrEmpty())
                assertEquals(context.getString(R.string.lab_test_notification_title),
                    notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
                assertEquals(context.getString(R.string.lab_test_notification_text),
                    notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
                assertTrue(notification.timeoutAfter in 1L..60_000L)
                assertNotNull(notification.contentIntent)
                assertEquals(context.packageName, requireNotNull(notification.contentIntent).creatorPackage)
                assertEquals(NotificationManager.IMPORTANCE_HIGH,
                    requireNotNull(manager.getNotificationChannel(DebugLabBackground.CHANNEL_ID)).importance)
                assertEquals(before, Session.stream.value.calls)

                // The existing Lab may consume the same one-time test directly on return,
                // without manufacturing a real incoming notification or calling anybody.
                scenario.moveToState(Lifecycle.State.RESUMED)
                compose.waitUntil(10_000) { compose.onAllNodesWithTag("debug_lab_background_open").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("debug_lab_background_open").performClick()
                compose.onNodeWithTag("debug_lab_preview").assertIsDisplayed()
                compose.onNodeWithTag("call_answer").performClick()
                compose.onNodeWithTag("call_end").performClick()
                compose.onNodeWithTag("debug_lab_outcome").assertIsDisplayed()
                instrumentation.runOnMainSync {
                    assertNull(DebugLabBackground.takeReady())
                    assertNull(DebugLabBackground.takeIntent(Intent()))
                }
                assertEquals(before, Session.stream.value.calls)
            }
        } finally { instrumentation.runOnMainSync { DebugLabBackground.cancel() } }
        assertEquals(before, Session.stream.value.calls)
    }

    private fun shell(command: String) {
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use {
            it.readBytes()
        }
    }

    /** Tap visible synthetic notification text only inside the real SystemUI window.
     * Never choose a generic notification row, a fixed coordinate, or a PendingIntent. */
    private fun tapTestNotification(title: String, body: String) {
        val automation = instrumentation.uiAutomation
        val info = automation.serviceInfo
        val originalFlags = info.flags
        info.flags = originalFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
            AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
        automation.serviceInfo = info
        try {
            val opened = automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
            if (!opened) shell("cmd statusbar expand-notifications")
            @Suppress("DEPRECATION")
            val display = android.util.DisplayMetrics().also {
                requireNotNull(requireNotNull(context.getSystemService(DisplayManager::class.java))
                    .getDisplay(Display.DEFAULT_DISPLAY)).getRealMetrics(it)
            }
            val screen = Rect(0, 0, display.widthPixels, display.heightPixels)
            val deadline = SystemClock.elapsedRealtime() + 16_000L
            var maximumWindows = 0
            var maximumSystemUiRoots = 0
            var maximumVisited = 0
            var maximumMatches = 0
            var retriedOpen = false
            val start = SystemClock.elapsedRealtime()
            while (SystemClock.elapsedRealtime() < deadline) {
                val roots = (automation.windows.mapNotNull { it.root } +
                    listOfNotNull(automation.rootInActiveWindow)).distinctBy { it.windowId }
                maximumWindows = maxOf(maximumWindows, roots.size)
                val systemRoots = roots.filter { it.packageName?.toString() == "com.android.systemui" }
                maximumSystemUiRoots = maxOf(maximumSystemUiRoots, systemRoots.size)
                val queue = java.util.ArrayDeque<AccessibilityNodeInfo>()
                systemRoots.forEach { queue.add(it) }
                val targets = mutableListOf<Pair<Int, Rect>>()
                var visited = 0
                while (queue.isNotEmpty() && visited < 700) {
                    val node = queue.removeFirst()
                    visited++
                    // A title or body may be merged into a content description on either OS.
                    // Exact full synthetic strings are required, not generic app labels.
                    val text = node.text?.toString().orEmpty()
                    val description = node.contentDescription?.toString().orEmpty()
                    val rank = when {
                        text == title -> 0
                        text == body -> 1
                        description.contains(title) && description.contains(body) -> 2
                        description.contains(title) || description.contains(body) ||
                            text.contains(title) || text.contains(body) -> 3
                        else -> -1
                    }
                    if (rank >= 0 && node.isVisibleToUser) {
                        val bounds = Rect().also(node::getBoundsInScreen)
                        if (bounds.intersect(screen) && bounds.width() > 0 && bounds.height() > 0 &&
                            bounds.height() <= screen.height() / 2) targets += rank to bounds
                    }
                    for (index in 0 until node.childCount) node.getChild(index)?.let { queue.add(it) }
                }
                maximumVisited = maxOf(maximumVisited, visited)
                maximumMatches = maxOf(maximumMatches, targets.size)
                val target = targets.minWithOrNull(compareBy<Pair<Int, Rect>> { it.first }
                    .thenBy { it.second.width().toLong() * it.second.height() })
                if (target != null) {
                    val bounds = target.second
                    // Real touch against the observed text bounds, not an ACTION_CLICK on an
                    // arbitrary parent that may not expose a clickable accessibility action.
                    shell("input tap ${bounds.centerX()} ${bounds.centerY()}")
                    android.util.Log.i("DarkLineLabTest", "Tapped exact TEST identity in SystemUI (rank=${target.first})")
                    return
                }
                // One explicit shade-reopen if the initial accessibility request showed no
                // target. Do not repeatedly tap/scroll random SystemUI controls.
                if (!retriedOpen && SystemClock.elapsedRealtime() - start >= 4_000L) {
                    retriedOpen = true
                    shell("cmd statusbar expand-notifications")
                    if (systemRoots.none { root -> Rect().also(root::getBoundsInScreen).height() > screen.height() / 2 })
                        shell("input swipe ${screen.centerX()} 1 ${screen.centerX()} ${screen.height() * 3 / 4} 450")
                }
                Thread.sleep(200L)
            }
            fail("No visible exact TEST identity in SystemUI; globalOpen=$opened, windows=$maximumWindows, " +
                "systemRoots=$maximumSystemUiRoots, visited=$maximumVisited, matches=$maximumMatches")
        } finally {
            info.flags = originalFlags
            automation.serviceInfo = info
        }
    }

    /** Real Home, real notification shade, explicit SystemUI click. No pending-intent
     * direct-send shortcut, Telecom ingress, fake Session, or hardware visibility claim. */
    @android.annotation.SuppressLint("MissingPermission") // disposableOnly verifies READ_PHONE_STATE.
    @Test fun backgroundHomePostsHighPriorityTestNotificationAndTapOpensSyntheticScreen() {
        disposableOnly()
        assertFalse(requireNotNull(context.getSystemService(KeyguardManager::class.java)).isKeyguardLocked)
        assertFalse(requireNotNull(context.getSystemService(TelecomManager::class.java)).isInCall)
        val title = context.getString(R.string.lab_test_notification_title)
        val before = Session.stream.value.calls
        try {
            ActivityScenario.launch<MainActivity>(labIntent()).use { scenario ->
                openLab(); arm(delaySeconds = 10)
                shell("input keyevent KEYCODE_HOME")
                val homeDeadline = SystemClock.elapsedRealtime() + 12_000L
                while (scenario.state == Lifecycle.State.RESUMED && SystemClock.elapsedRealtime() < homeDeadline)
                    Thread.sleep(100L)
                assertNotEquals("Real Home must leave the app", Lifecycle.State.RESUMED, scenario.state)
                val postDeadline = SystemClock.elapsedRealtime() + 12_000L
                while (notices().isEmpty() && SystemClock.elapsedRealtime() < postDeadline) Thread.sleep(100L)
                val notification = notices().single().notification
                assertEquals(title, notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
                assertEquals(Notification.CATEGORY_STATUS, notification.category)
                assertNull(notification.fullScreenIntent)
                val channel = requireNotNull(manager.getNotificationChannel(notification.channelId))
                assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.importance)
                assertNotNull(channel.sound)
                assertTrue(channel.shouldVibrate())
                assertFalse(channel.canBypassDnd())
                assertEquals(DebugLabBackground.CHANNEL_ID, notification.channelId)
                assertTrue("Expected TEST notification request readiness only",
                    (DebugLabBackground.status.value as? BackgroundLabStatus.Ready)?.posted == true)
                assertEquals(before, Session.stream.value.calls)
                assertFalse(requireNotNull(context.getSystemService(TelecomManager::class.java)).isInCall)

                tapTestNotification(title, context.getString(R.string.lab_test_notification_text))
                compose.waitUntil(12_000L) { compose.onAllNodesWithTag("call_answer").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("debug_lab_preview").assertIsDisplayed()
                compose.onNodeWithTag("call_answer").assertIsDisplayed().performClick()
                compose.onNodeWithTag("call_end").assertIsDisplayed().performClick()
                compose.onNodeWithTag("debug_lab_outcome").assertIsDisplayed()
                assertEquals(before, Session.stream.value.calls)
                assertFalse(requireNotNull(context.getSystemService(TelecomManager::class.java)).isInCall)
                instrumentation.runOnMainSync { assertNull(DebugLabBackground.takeReady()) }
            }
        } finally {
            shell("cmd statusbar collapse")
            shell("input keyevent KEYCODE_HOME") // notification Activity finishes on stop
            instrumentation.runOnMainSync { DebugLabBackground.cancel() }
        }
    }

    @Test fun cancelledBackgroundTimerNeverPostsNotification() {
        disposableOnly()
        val before = Session.stream.value.calls
        try {
            ActivityScenario.launch<MainActivity>(labIntent()).use {
                openLab(); arm()
                compose.onNodeWithTag("debug_lab_background_cancel").performClick()
                compose.waitUntil(5_000) { DebugLabBackground.status.value == null }
                Thread.sleep(3_400)
                assertTrue(notices().isEmpty())
                assertNull(DebugLabBackground.status.value)
                assertEquals(before, Session.stream.value.calls)
            }
        } finally { instrumentation.runOnMainSync { DebugLabBackground.cancel() } }
    }

    @Test fun armedWhileForegroundStartsAutomaticallyWithoutActualCall() {
        disposableOnly()
        val before = Session.stream.value.calls
        try {
            ActivityScenario.launch<MainActivity>(labIntent()).use {
                openLab()
                compose.onNodeWithTag("debug_lab_sound").performScrollTo().performClick()
                compose.onNodeWithTag("debug_lab_vibration").performScrollTo().performClick()
                arm()
                compose.waitUntil(12_000) { compose.onAllNodesWithTag("call_answer").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithTag("call_answer").assertIsDisplayed()
                assertTrue(notices().isEmpty())
                assertNull(DebugLabBackground.status.value)
                compose.onNodeWithTag("call_decline").performClick()
                compose.onNodeWithTag("debug_lab_outcome").assertIsDisplayed()
                assertEquals(before, Session.stream.value.calls)
            }
        } finally { instrumentation.runOnMainSync { DebugLabBackground.cancel() } }
    }
}
