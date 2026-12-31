// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.app.Notification
import android.app.Person
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.telecom.Call
import android.telecom.VideoProfile
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@Suppress("DEPRECATION")
class CallNoticePrivacyAndroidTest {
    @Test fun publicAndLockedNotificationsNeverCarrySyntheticCallerIdentifiers() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val notices = CallNotices(context)
        val number = "+12025550199"
        val name = "PRIVATE_CONTACT_CANARY"
        val account = "PRIVATE_ACCOUNT_CANARY"
        val markers = listOf(number, name, account)
        val generic = context.tr("Phone call", "Телефонный вызов")
        fun inspect(value: Any?) {
            when (value) {
                is CharSequence -> markers.forEach { assertFalse("Caller identifier in notification", value.contains(it)) }
                is Person -> {
                    inspect(value.name); inspect(value.uri); inspect(value.key)
                }
                is Bundle -> value.keySet().forEach { inspect(value.get(it)) }
                is Array<*> -> value.forEach(::inspect)
                is Iterable<*> -> value.forEach(::inspect)
            }
        }

        for (state in listOf(Call.STATE_RINGING, Call.STATE_ACTIVE)) {
            val incoming = state == Call.STATE_RINGING
            val call = LiveCall(
                id = UUID.randomUUID().toString(), state = state, number = number,
                name = name, account = account, hold = true, merge = false, swap = false,
                mute = true, conference = false, since = System.currentTimeMillis(),
                postDialWait = false, videoState = VideoProfile.STATE_AUDIO_ONLY, videoSession = false,
                presentation = CallerPresentation.Allowed, knownContactName = name,
            )
            // The in-call UI still receives the real local identity; only notifications are neutral.
            assertEquals(name, call.title(context))
            val notification = notices.buildNotification(call,
                if (incoming) CallAlertCapabilities.INCOMING_CHANNEL else CallAlertCapabilities.ACTIVE_CHANNEL,
                fullScreenAllowed = true, mode = IncomingDisplayMode.FULL_SCREEN, locked = true, contactsGranted = true)
            assertEquals(Notification.CATEGORY_CALL, notification.category)
            assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
            assertEquals(generic, notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            assertEquals(callState(context, state), notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            inspect(notification.extras)
            inspect(requireNotNull(notification.publicVersion).extras)
            if (Build.VERSION.SDK_INT >= 31 && incoming) {
                val person = notification.extras.getParcelable<Person>(Notification.EXTRA_CALL_PERSON)
                assertNotNull(person)
                assertEquals(generic, person?.name.toString())
                assertNull(person?.uri)
                assertNull(person?.key)
            }
            val actions = requireNotNull(notification.actions)
            assertTrue(actions.size >= if (incoming) 2 else 1)
            actions.forEach { action ->
                assertFalse(action.title.isNullOrBlank())
                assertNotNull(action.actionIntent)
                inspect(action.title)
                inspect(action.extras)
            }
            assertNotNull(notification.contentIntent)
            if (incoming) assertNotNull(notification.fullScreenIntent)
            else assertNull(notification.fullScreenIntent)
            val compact = notices.buildNotification(call,
                if (incoming) CallAlertCapabilities.INCOMING_CHANNEL else CallAlertCapabilities.ACTIVE_CHANNEL,
                fullScreenAllowed = true, mode = IncomingDisplayMode.COMPACT, locked = true, contactsGranted = true)
            assertEquals(generic, compact.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            inspect(compact.extras)
            inspect(requireNotNull(compact.publicVersion).extras)
            assertNull(compact.fullScreenIntent)
            listOf(notification, compact).forEach { n ->
                n.contentIntent?.cancel(); n.fullScreenIntent?.cancel()
                n.actions.orEmpty().forEach { it.actionIntent.cancel() }
                n.publicVersion?.actions.orEmpty().forEach { it.actionIntent.cancel() }
            }
        }
    }
}
