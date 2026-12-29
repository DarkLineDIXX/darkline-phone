// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

/**
 * An Android touch stream must begin with a fresh DOWN while protection is clear.
 * If proximity or an obscured window invalidates it, cancel the accepted stream
 * once and discard all remaining events, even if the sensor goes FAR before UP.
 * Accessibility actions still use the real-call callback guard.
 */
internal class ProximityTouchGate {
    private var accepted = false
    enum class Result { Forward, Consume, CancelAndConsume }
    fun invalidate(): Boolean = accepted.also { accepted = false }
    fun event(down: Boolean, terminal: Boolean, blocked: Boolean): Result {
        if (down) {
            val cancel = invalidate()
            if (blocked) return if (cancel) Result.CancelAndConsume else Result.Consume
            accepted = true
            return Result.Forward
        }
        if (!accepted) return Result.Consume
        if (blocked) {
            invalidate()
            return Result.CancelAndConsume
        }
        if (terminal) accepted = false
        return Result.Forward
    }
}
