// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.telecom.Call
import android.telecom.VideoProfile
import org.junit.Assert.*
import org.junit.Test

class CallProximityAndReplyPolicyTest {
    private val audio = VideoProfile.STATE_AUDIO_ONLY
    private val video = VideoProfile.STATE_BIDIRECTIONAL

    @Test fun proximityRequiresRealOffHookEarpieceAudioAndReleasesForEveryOtherState() {
        val p = CallProximityPolicy
        assertTrue(p.mayProtect(true, true, listOf(Call.STATE_DIALING to audio)))
        assertTrue(p.mayProtect(true, true, listOf(Call.STATE_CONNECTING to audio)))
        assertTrue(p.mayProtect(true, true, listOf(Call.STATE_ACTIVE to audio)))
        assertTrue(p.mayProtect(true, true, listOf(Call.STATE_RINGING to audio, Call.STATE_ACTIVE to audio)))
        assertFalse(p.mayProtect(false, true, listOf(Call.STATE_ACTIVE to audio)))
        assertFalse(p.mayProtect(true, false, listOf(Call.STATE_ACTIVE to audio)))
        assertFalse(p.mayProtect(true, true, emptyList()))
        for (s in listOf(Call.STATE_RINGING, Call.STATE_HOLDING, Call.STATE_DISCONNECTING,
            Call.STATE_DISCONNECTED, Call.STATE_SELECT_PHONE_ACCOUNT, Call.STATE_NEW))
            assertFalse(p.mayProtect(true, true, listOf(s to audio)))
        assertFalse(p.mayProtect(true, true, listOf(Call.STATE_ACTIVE to video)))
        assertFalse(p.mayProtect(true, true, listOf(Call.STATE_ACTIVE to audio, Call.STATE_CONNECTING to video)))
    }

    @Test fun invalidSensorSamplesDoNotInventFarOrNear() {
        val p = CallProximityPolicy
        assertEquals(true, p.sampleNear(0f, 5f))
        assertEquals(false, p.sampleNear(5f, 5f))
        assertEquals(true, p.sampleNear(0f, 1f))
        assertEquals(false, p.sampleNear(1f, 1f))
        assertNull(p.sampleNear(Float.NaN, 5f))
        assertNull(p.sampleNear(0f, 0f))
        assertNull(p.sampleNear(-1f, 5f))
        assertNull(p.sampleNear(0f, Float.POSITIVE_INFINITY))
    }

    @Test fun quickReplyRequiresExactRingingCapabilityAndPermittedTelephoneNumber() {
        val p = CallQuickReplyPolicy
        fun available(state: Int = Call.STATE_RINGING, supports: Boolean = true,
                      presentation: CallerPresentation = CallerPresentation.Allowed,
                      scheme: String? = "tel", number: String? = "+12025550100",
                      emergency: Boolean = false, conference: Boolean = false) =
            p.available(state, supports, presentation, scheme, number, emergency, conference)
        assertTrue(available())
        assertTrue(available(number = "202-555-0100"))
        assertFalse(available(state = Call.STATE_ACTIVE))
        assertFalse(available(state = Call.STATE_DISCONNECTING))
        assertFalse(available(supports = false))
        assertFalse(available(presentation = CallerPresentation.Restricted))
        assertFalse(available(presentation = CallerPresentation.Unknown))
        assertFalse(available(scheme = "sip"))
        assertFalse(available(number = null))
        assertFalse(available(number = "112"))
        assertFalse(available(number = "*100#"))
        assertFalse(available(number = "+1%2025550100"))
        assertFalse(available(emergency = true))
        assertFalse(available(conference = true))
    }

    @Test fun quickReplyGateRejectsUnauthorizedStalePendingDuplicateAndInvalidText() {
        val p = CallQuickReplyPolicy
        val text = "Перезвоню позже. Telegram: @example"
        assertTrue(p.maySubmit(true, true, true, true, false, false, text))
        assertFalse(p.maySubmit(false, true, true, true, false, false, text))
        assertFalse(p.maySubmit(true, false, true, true, false, false, text))
        assertFalse(p.maySubmit(true, true, false, true, false, false, text))
        assertFalse(p.maySubmit(true, true, true, false, false, false, text))
        assertFalse(p.maySubmit(true, true, true, true, true, false, text))
        assertFalse(p.maySubmit(true, true, true, true, false, true, text))
        assertTrue(p.validText("I'll call back.\nMessage me."))
        assertFalse(p.validText("  "))
        assertFalse(p.validText("hello\u0000"))
        assertFalse(p.validText("hello\u202e"))
        assertTrue(p.validText("x".repeat(p.MAX_TEXT_LENGTH)))
        assertFalse(p.validText("x".repeat(p.MAX_TEXT_LENGTH + 1)))
        assertNull(CallRuntimePolicy.parseAction("reply"))
        assertTrue(CallRuntimePolicy.permitted(CallCommand.Reply, Call.STATE_RINGING))
        assertFalse(CallRuntimePolicy.permitted(CallCommand.Reply, Call.STATE_ACTIVE))
        // Ringing state unchanged is not successful; the runtime keeps the attempted bit even
        // after timeout so it cannot blindly send another message.
        assertFalse(CallRuntimePolicy.pendingFinished(CallCommand.Reply, Call.STATE_RINGING,
            Call.STATE_RINGING, emptyList(), emptyList(), null, false))
    }
}
