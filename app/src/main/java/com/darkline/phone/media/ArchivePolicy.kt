package com.darkline.phone.media

internal fun archiveCanReveal(authenticated: Boolean, foreground: Boolean, screenUsable: Boolean): Boolean =
    authenticated && foreground && screenUsable

internal fun retentionEligible(source: String, favorite: Boolean, recordedAt: Long, cutoff: Long): Boolean =
    !favorite && source != "greeting" && recordedAt < cutoff

/** Serializes preference changes and each final retention unlink, never metadata scanning. */
internal val retentionPolicyLock = Any()

internal fun retentionCutoff(now: Long, days: Int): Long? =
    if (now > 0 && days in 1..3650) now - days.toLong() * 86_400_000L else null
