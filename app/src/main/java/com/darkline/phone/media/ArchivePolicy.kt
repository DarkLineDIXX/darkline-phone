package com.darkline.phone.media

internal fun archiveCanReveal(authenticated: Boolean, foreground: Boolean, screenUsable: Boolean): Boolean =
    authenticated && foreground && screenUsable

internal fun retentionEligible(source: String, favorite: Boolean, recordedAt: Long, cutoff: Long): Boolean =
    !favorite && source != "greeting" && recordedAt < cutoff
