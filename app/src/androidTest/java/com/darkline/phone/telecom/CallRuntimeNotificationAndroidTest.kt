// SPDX-License-Identifier: GPL-3.0-only
@file:Suppress("DEPRECATION")
package com.darkline.phone.telecom

import android.app.Notification
import android.app.NotificationManager
import android.app.Person
import android.os.Build
import android.telecom.Call
import android.telecom.VideoProfile
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Exercises the production notification builder with only synthetic, never posted notifications.
 * Does not establish network ringing, OEM Telecom binding, notification delivery or actual FSI launch.
 */
@RunWith(AndroidJUnit4::class)
class CallRuntimeNotificationAndroidTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun fixture(id: String, state: Int) = LiveCall(
        id, state, "+12025550100", "Synthetic Private Caller", "Synthetic Private SIM",
        hold = true, merge = false, swap = false, mute = true, conference = false,
        since = 0L, postDialWait = false, videoState = VideoProfile.STATE_AUDIO_ONLY, videoSession = false,
        presentation = CallerPresentation.Allowed, knownContactName = "Synthetic Private Caller",
    )

    private fun assertNoFixtureIdentity(notification: Notification) {
        for (key in notification.extras.keySet()) {
            val value = notification.extras.get(key)
            val rendered = when (value) {
                is Person -> value.name?.toString().orEmpty()
                is CharSequence -> value.toString()
                is Array<*> -> value.joinToString()
                is Collection<*> -> value.joinToString()
                else -> value?.toString().orEmpty()
            }
            assertFalse("caller number in notification extra $key", rendered.contains("+12025550100"))
            assertFalse("caller name in notification extra $key", rendered.contains("Synthetic Private Caller"))
            assertFalse("account label in notification extra $key", rendered.contains("Synthetic Private SIM"))
        }
        notification.publicVersion?.let(::assertNoFixtureIdentity)
    }

    @Test fun incomingIntentIsBoundToPrivateUiAndNoIdentityLeaks() {
        val notice = CallNotices(context)
        val ringing = notice.buildNotification(fixture("synthetic-runtime-a", Call.STATE_RINGING),
            CallAlertCapabilities.INCOMING_CHANNEL, fullScreenAllowed = true)
        assertEquals(Notification.CATEGORY_CALL, ringing.category)
        assertEquals(Notification.VISIBILITY_PRIVATE, ringing.visibility)
        assertNotNull(ringing.publicVersion)
        assertNoFixtureIdentity(ringing)
        assertNotNull(ringing.fullScreenIntent)
        assertNotNull(ringing.contentIntent)
        assertEquals(context.packageName, ringing.fullScreenIntent.creatorPackage)
        assertEquals(context.packageName, ringing.contentIntent.creatorPackage)
        assertNotEquals(ringing.fullScreenIntent, ringing.contentIntent)
        if (Build.VERSION.SDK_INT >= 31) {
            assertTrue(ringing.fullScreenIntent.isImmutable)
            assertTrue(ringing.contentIntent.isImmutable)
            val who = ringing.extras.getParcelable<Person>(Notification.EXTRA_CALL_PERSON)
            assertNotNull(who)
            assertFalse(who?.name.toString().contains("Synthetic Private"))
        }
        val actions = ringing.actions.orEmpty()
        assertTrue(actions.size >= 2)
        assertTrue(actions.all { it.actionIntent.creatorPackage == context.packageName })
        ringing.fullScreenIntent.cancel()
        ringing.contentIntent.cancel()
        actions.forEach { it.actionIntent.cancel() }
    }

    @Test fun activeCannotRequestFullScreenAndActionsAreScoped() {
        val notice = CallNotices(context)
        val first = notice.buildNotification(fixture("synthetic-runtime-b", Call.STATE_ACTIVE),
            CallAlertCapabilities.ACTIVE_CHANNEL, fullScreenAllowed = true)
        val second = notice.buildNotification(fixture("synthetic-runtime-c", Call.STATE_ACTIVE),
            CallAlertCapabilities.ACTIVE_CHANNEL, fullScreenAllowed = true)
        val denied = notice.buildNotification(fixture("synthetic-runtime-d", Call.STATE_RINGING),
            CallAlertCapabilities.INCOMING_CHANNEL, fullScreenAllowed = false)
        assertNull(first.fullScreenIntent)
        assertNull(second.fullScreenIntent)
        assertNull(denied.fullScreenIntent)
        // A bound dialer service has no FGS/UIJ eligibility: native CallStyle without FSI
        // is rejected by Android. Both ordinary fallback actions must remain usable.
        assertEquals(Notification.CATEGORY_CALL, denied.category)
        assertEquals(Notification.VISIBILITY_PRIVATE, denied.visibility)
        assertTrue(denied.actions.orEmpty().size >= 2)
        assertTrue(denied.publicVersion.actions.orEmpty().size >= 2)
        if (Build.VERSION.SDK_INT >= 31) {
            assertNull(denied.extras.getParcelable<Person>(Notification.EXTRA_CALL_PERSON))
            assertNull(first.extras.getParcelable<Person>(Notification.EXTRA_CALL_PERSON))
        }
        assertTrue(denied.actions.orEmpty().all { it.actionIntent.creatorPackage == context.packageName })
        assertNoFixtureIdentity(first); assertNoFixtureIdentity(second); assertNoFixtureIdentity(denied)
        val a = first.actions.orEmpty().map { it.actionIntent }
        val b = second.actions.orEmpty().map { it.actionIntent }
        assertTrue(a.isNotEmpty()); assertTrue(b.isNotEmpty())
        assertTrue(a.none { it in b })
        if (Build.VERSION.SDK_INT >= 31) assertTrue((a + b).all { it.isImmutable })
        (listOf(first, second, denied)).forEach { n ->
            n.contentIntent?.cancel(); n.actions.orEmpty().forEach { it.actionIntent.cancel() }
        }
    }

    @Test fun blockedChannelIsNotReportedAsInterrupting() {
        val denied = CallAlertCapabilities(false, NotificationManager.IMPORTANCE_HIGH,
            NotificationManager.IMPORTANCE_DEFAULT, true)
        assertFalse(denied.incomingCanInterrupt)
        assertFalse(denied.incomingFullScreen)
        val low = CallAlertCapabilities(true, NotificationManager.IMPORTANCE_LOW,
            NotificationManager.IMPORTANCE_DEFAULT, true)
        assertTrue(low.incomingUsable)
        assertFalse(low.incomingCanInterrupt)
        val blocked = CallAlertCapabilities(true, NotificationManager.IMPORTANCE_NONE,
            NotificationManager.IMPORTANCE_NONE, true)
        assertFalse(blocked.incomingUsable); assertFalse(blocked.activeUsable)
        val fsiDenied = CallAlertCapabilities(true, NotificationManager.IMPORTANCE_HIGH,
            NotificationManager.IMPORTANCE_DEFAULT, false)
        assertTrue(fsiDenied.incomingCanInterrupt)
        assertFalse(fsiDenied.incomingFullScreen)
    }

    @Test fun dndSuppressedIncomingNeverRequestsFullScreen() {
        val notice = CallNotices(context)
        val ringing = notice.buildNotification(fixture("synthetic-dnd-true", Call.STATE_RINGING).copy(dndSuppressed = true),
            CallAlertCapabilities.INCOMING_CHANNEL, fullScreenAllowed = true)
        assertNull(ringing.fullScreenIntent)
        assertEquals(Notification.GROUP_ALERT_SUMMARY, ringing.groupAlertBehavior)
        assertEquals(Notification.CATEGORY_CALL, ringing.category)
        assertEquals(Notification.VISIBILITY_PRIVATE, ringing.visibility)
        assertNotNull(ringing.contentIntent)
        assertTrue(ringing.actions.orEmpty().size >= 2)
        assertNoFixtureIdentity(ringing)
        ringing.contentIntent?.cancel()
        ringing.actions.orEmpty().forEach { it.actionIntent.cancel() }
    }

    @Test fun normalIncomingRetainsCallStyleAndFullScreen() {
        val notice = CallNotices(context)
        val ringing = notice.buildNotification(fixture("synthetic-dnd-false", Call.STATE_RINGING).copy(dndSuppressed = false),
            CallAlertCapabilities.INCOMING_CHANNEL, fullScreenAllowed = true)
        assertNotNull(ringing.fullScreenIntent)
        assertNull(ringing.group)
        assertEquals(Notification.CATEGORY_CALL, ringing.category)
        assertEquals(Notification.VISIBILITY_PRIVATE, ringing.visibility)
        if (Build.VERSION.SDK_INT >= 31)
            assertNotNull(ringing.extras.getParcelable<Person>(Notification.EXTRA_CALL_PERSON))
        assertNoFixtureIdentity(ringing)
        ringing.fullScreenIntent?.cancel()
        ringing.contentIntent?.cancel()
        ringing.actions.orEmpty().forEach { it.actionIntent.cancel() }
    }

}
