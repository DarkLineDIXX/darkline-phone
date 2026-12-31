// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.telecom.Call

/** A call activity may reappear after a user wakes the screen only when it was
 * the foreground surface for that same active call before sleep. In particular,
 * no incoming call or unrelated task may trigger an Activity launch here. */
internal class CallSurfaceRestore {
    private var owner: Any? = null
    private var presented: Set<String> = emptySet()
    private var foreground = false
    private var pausedAt: Long? = null
    private var armed: String? = null
    private var wakeAttempted = false
    private var unlockAttempted = false

    fun foreground(owner: Any, ids: Set<String>) {
        this.owner = owner
        presented = ids
        foreground = true
        pausedAt = null
        armed = null
    }

    fun paused(owner: Any, elapsed: Long) {
        if (this.owner !== owner || !foreground) return
        foreground = false
        pausedAt = elapsed
    }

    /** Explicit Home/back/minimize or service loss: no wake restoration. */
    fun leave(owner: Any) { if (this.owner === owner) clear() }

    fun clear() {
        owner = null; presented = emptySet(); foreground = false
        pausedAt = null; armed = null; wakeAttempted = false; unlockAttempted = false
    }

    fun screenOff(activeIds: List<String>, elapsed: Long, proximityProtected: Boolean) {
        // The pause and SCREEN_OFF broadcasts can occur in either order. onUserLeaveHint
        // explicitly clears Home/recents navigation; this short window covers sleep races.
        val eligible = foreground || pausedAt?.let { elapsed >= it && elapsed-it <= 1_000L } == true
        armed = if (eligible && !proximityProtected) activeIds.firstOrNull { it in presented } else null
        wakeAttempted = false
        unlockAttempted = false
    }

    fun target(activeIds: Set<String>, interactive: Boolean, proximityProtected: Boolean,
               roleAndBindingReady: Boolean, userPresent: Boolean): String? {
        val id = armed ?: return null
        if (!roleAndBindingReady || id !in activeIds) { clear(); return null }
        if (!interactive || proximityProtected || foreground) return null
        if (userPresent) {
            if (unlockAttempted) return null
            unlockAttempted = true
        } else {
            if (wakeAttempted) return null
            wakeAttempted = true
        }
        return id
    }
}
internal object CallSurfacePolicy {
    fun activeIds(snapshot: LiveSnapshot): List<String> =
        if (snapshot.availability != CallAvailability.Ready) emptyList() else snapshot.calls
            .filter { it.state == Call.STATE_ACTIVE || it.state == Call.STATE_HOLDING }.map { it.id }

    fun mayShow(snapshot: LiveSnapshot, expected: String?): Boolean =
        snapshot.availability == CallAvailability.Ready && snapshot.calls.any {
            it.state != Call.STATE_DISCONNECTED && (expected == null || it.id == expected)
        }

    fun requestedReply(snapshot: LiveSnapshot, expected: String?): String? =
        expected?.takeIf { id -> snapshot.availability == CallAvailability.Ready &&
            snapshot.calls.any { it.id == id && it.state == Call.STATE_RINGING &&
                it.presentation == CallerPresentation.Allowed && it.canRespondViaText } }
}
