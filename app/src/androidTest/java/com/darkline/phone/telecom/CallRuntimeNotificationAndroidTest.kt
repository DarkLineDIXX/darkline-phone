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
            CallAlertCapabilities.INCOMING_CHANNEL, fullScreenAllowed = true, mode = IncomingDisplayMode.FULL_SCREEN, locked = true, contactsGranted = true)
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
            CallAlertCapabilities.ACTIVE_CHANNEL, fullScreenAllowed = true, mode = IncomingDisplayMode.FULL_SCREEN, locked = true, contactsGranted = true)
        val second = notice.buildNotification(fixture("synthetic-runtime-c", Call.STATE_ACTIVE),
            CallAlertCapabilities.ACTIVE_CHANNEL, fullScreenAllowed = true, mode = IncomingDisplayMode.FULL_SCREEN, locked = true, contactsGranted = true)
        val denied = notice.buildNotification(fixture("synthetic-runtime-d", Call.STATE_RINGING),
            CallAlertCapabilities.INCOMING_CHANNEL, fullScreenAllowed = false, mode = IncomingDisplayMode.FULL_SCREEN, locked = true, contactsGranted = true)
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
            CallAlertCapabilities.INCOMING_CHANNEL, fullScreenAllowed = true, mode = IncomingDisplayMode.FULL_SCREEN, locked = true, contactsGranted = true)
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

    @Test fun compactActivePreferenceDoesNotGrantOrAttachFullScreenAndRetainsScopedActions() {
        val notice = CallNotices(context)
        val call = fixture("synthetic-compact", Call.STATE_RINGING).copy(canRespondViaText = true)
        val compact = notice.buildNotification(call, CallAlertCapabilities.INCOMING_CHANNEL,
            fullScreenAllowed = true, mode = IncomingDisplayMode.COMPACT, locked = false, contactsGranted = true)
        assertNull(compact.fullScreenIntent)
        assertNotNull(compact.contentIntent)
        assertTrue(compact.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals(Notification.CATEGORY_CALL, compact.category)
        assertEquals(Notification.VISIBILITY_PRIVATE, compact.visibility)
        assertEquals("Synthetic Private Caller", compact.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertTrue(compact.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("+12025550100"))
        assertNoFixtureIdentity(requireNotNull(compact.publicVersion))
        assertFalse(compact.extras.getCharSequence(Notification.EXTRA_TITLE).toString().contains("Synthetic Private SIM"))
        val actions = compact.actions.orEmpty().associateBy { it.title.toString() }
        val quiet = requireNotNull(actions[context.tr("Silence", "Без звука")]).actionIntent
        val answer = requireNotNull(actions[context.tr("Answer", "Ответить")]).actionIntent
        val reject = requireNotNull(actions[context.tr("Decline", "Отклонить")]).actionIntent
        val reply = requireNotNull(actions[context.tr("Reply with message", "Ответить сообщением")]).actionIntent
        // Four scoped intents are attached to the ordinary notification object. The OS may
        // display fewer buttons; this does not establish actual heads-up delivery or layout.
        assertEquals(4, setOf(quiet, answer, reject, reply).size)
        assertTrue((setOf(quiet, answer, reject, reply) + requireNotNull(compact.contentIntent)).all { it.creatorPackage == context.packageName })
        assertNotEquals(compact.contentIntent, reply)
        if (Build.VERSION.SDK_INT >= 31) assertTrue(listOf(quiet, answer, reject, reply).all { it.isImmutable })
        // Quick-reply is absent without Telecom's actual capability.
        val noReply = notice.buildNotification(call.copy(id = "synthetic-compact-no-reply", canRespondViaText = false),
            CallAlertCapabilities.INCOMING_CHANNEL, fullScreenAllowed = true, mode = IncomingDisplayMode.COMPACT, locked = false)
        assertFalse(noReply.actions.orEmpty().any { it.title.toString() == context.tr("Reply with message", "Ответить сообщением") })
        assertTrue(noReply.actions.orEmpty().any { it.title.toString() == context.tr("Silence", "Без звука") })
        assertTrue(noReply.actions.orEmpty().none { it.actionIntent in setOf(quiet, answer, reject, reply) })
        listOf(compact, noReply).forEach { n ->
            n.contentIntent?.cancel(); n.actions.orEmpty().forEach { it.actionIntent.cancel() }
            n.publicVersion?.actions.orEmpty().forEach { it.actionIntent.cancel() }
        }
    }

    @Test fun unlockedPresentationAllowedUsesNumberFallbackAndRedactedPublicVersion() {
        val notice = CallNotices(context)
        val base = fixture("synthetic-unlocked", Call.STATE_RINGING)
        val unknown = notice.buildNotification(base.copy(name = null, knownContactName = null),
            CallAlertCapabilities.INCOMING_CHANNEL, fullScreenAllowed = true, mode = IncomingDisplayMode.COMPACT,
            locked = false, contactsGranted = false)
        assertEquals("+12025550100", unknown.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertNoFixtureIdentity(requireNotNull(unknown.publicVersion))
        val revoked = notice.buildNotification(base.copy(id = "synthetic-revoked"),
            CallAlertCapabilities.INCOMING_CHANNEL, fullScreenAllowed = true, mode = IncomingDisplayMode.COMPACT,
            locked = false, contactsGranted = false)
        assertEquals("+12025550100", revoked.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        for (presentation in listOf(CallerPresentation.Restricted, CallerPresentation.Unknown)) {
            val hidden = notice.buildNotification(base.copy(id = "synthetic-hidden-${presentation.name}", presentation = presentation),
                CallAlertCapabilities.INCOMING_CHANNEL, fullScreenAllowed = true, mode = IncomingDisplayMode.COMPACT,
                locked = false, contactsGranted = true)
            assertNoFixtureIdentity(hidden)
            assertEquals(if (presentation == CallerPresentation.Restricted) context.tr("Hidden number", "Номер скрыт")
                else context.tr("Unknown caller", "Неизвестный абонент"),
                hidden.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            hidden.contentIntent?.cancel()
            hidden.actions.orEmpty().forEach { it.actionIntent.cancel() }
        }
        listOf(unknown, revoked).forEach { n -> n.contentIntent?.cancel(); n.actions.orEmpty().forEach { it.actionIntent.cancel() } }
    }

    @Test fun normalIncomingRetainsCallStyleAndFullScreen() {
        val notice = CallNotices(context)
        val ringing = notice.buildNotification(fixture("synthetic-dnd-false", Call.STATE_RINGING).copy(dndSuppressed = false),
            CallAlertCapabilities.INCOMING_CHANNEL, fullScreenAllowed = true, mode = IncomingDisplayMode.FULL_SCREEN, locked = true, contactsGranted = true)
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
