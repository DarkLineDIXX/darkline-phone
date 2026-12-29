// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.screening

/** A local override that only permits calls, never adds a blocking rule.
 * Both clocks constrain its life while the same boot is known. After reboot only
 * the bounded wall interval remains meaningful. A rollback before its start expires it. */
data class ScreeningPause(
    val startedWallMs: Long,
    val expiresWallMs: Long,
    val startedElapsedMs: Long,
    val expiresElapsedMs: Long,
    val bootCount: Int?,
) {
    init {
        require(startedWallMs >= 0L && startedElapsedMs >= 0L)
        require(expiresWallMs >= startedWallMs && expiresElapsedMs >= startedElapsedMs)
        val duration = expiresWallMs - startedWallMs
        require(duration in ALLOWED_MS && expiresElapsedMs - startedElapsedMs == duration)
        require(bootCount == null || bootCount >= 0)
    }

    fun isActive(wallMs: Long, elapsedMs: Long, currentBoot: Int?): Boolean {
        if (wallMs < startedWallMs || wallMs >= expiresWallMs) return false
        val rebooted = bootCount != null && currentBoot != null && bootCount != currentBoot
        if (rebooted) return true
        // If boot identity is unavailable and elapsed moved backwards, fail safely
        // by expiring the pause rather than letting it silently extend.
        return elapsedMs >= startedElapsedMs && elapsedMs < expiresElapsedMs
    }

    companion object {
        private val ALLOWED_MS = setOf(15 * 60_000L, 60 * 60_000L)
        fun start(minutes: Int, wallMs: Long, elapsedMs: Long, bootCount: Int?): ScreeningPause {
            require(minutes == 15 || minutes == 60)
            val duration = minutes * 60_000L
            return ScreeningPause(wallMs, Math.addExact(wallMs, duration), elapsedMs,
                Math.addExact(elapsedMs, duration), bootCount)
        }
    }
}
