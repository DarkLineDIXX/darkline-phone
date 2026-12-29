// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.telecom.Call
import android.telecom.VideoProfile

/** No inferred route from its label, selected UI chip, or a requested endpoint. */
internal object CallProximityPolicy {
    fun mayProtect(ready: Boolean, earpieceConfirmed: Boolean, calls: List<Pair<Int, Int>>): Boolean {
        if (!ready || !earpieceConfirmed) return false
        val offHook = calls.filter { (state, _) ->
            state == Call.STATE_DIALING || state == Call.STATE_CONNECTING || state == Call.STATE_ACTIVE
        }
        return offHook.isNotEmpty() && offHook.all { (_, videoState) -> videoState == VideoProfile.STATE_AUDIO_ONLY }
    }

    /** Many devices report exactly 0 for near and maximumRange for far. Invalid samples do not
     * unlock a currently guarded gesture. */
    fun sampleNear(distance: Float, maximumRange: Float): Boolean? =
        if (!distance.isFinite() || !maximumRange.isFinite() || distance < 0f || maximumRange <= 0f) null
        else distance < minOf(5f, maximumRange)
}

internal object CallQuickReplyPolicy {
    const val MAX_TEXT_LENGTH = 1200
    private val phoneAddress = Regex("\\+?[0-9][0-9 ()-]{3,40}")
    /** Reply only through Telecom's capability for an identified, actual telephone call;
     * exclude service codes, SIP/URI, restricted identity, malformed or short addresses. */
    fun available(state: Int, supportsReply: Boolean, presentation: CallerPresentation,
                  scheme: String?, number: String?, emergency: Boolean, conference: Boolean): Boolean =
        state == Call.STATE_RINGING && supportsReply && presentation == CallerPresentation.Allowed &&
            scheme == "tel" && !emergency && !conference &&
            number != null && phoneAddress.matches(number) && number.count { it in '0'..'9' } in 5..15

    /** The exact text displayed and selected by the user is passed once, without rewriting it. */
    fun validText(text: String): Boolean =
        text.length in 1..MAX_TEXT_LENGTH && text.isNotBlank() &&
            text.none { (it.isISOControl() && it != '\n') || it == '\u202e' || it == '\u202d' }

    fun maySubmit(available: Boolean, roleHeld: Boolean, interactiveAndAuthorized: Boolean,
                  smsAllowed: Boolean, operationPending: Boolean, attempted: Boolean, text: String): Boolean =
        available && roleHeld && interactiveAndAuthorized && smsAllowed && !operationPending && !attempted && validText(text)
}
