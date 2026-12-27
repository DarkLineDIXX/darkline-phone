package com.darkline.phone.media

/** Fail closed when audio state is unknown. A headset route can change without app-controlled timing. */
internal object AnnouncementPrivacy {
    fun permitted(mode: String, lockedOrScreenOff: Boolean, allowOnLock: Boolean,
                  normalRinger: Boolean, headsetAvailable: Boolean): Boolean =
        normalRinger && (!lockedOrScreenOff || allowOnLock) &&
            (mode == "always" || (mode == "headset" && headsetAvailable))

    // A private headset's route can change during playback; never synthesize caller identity for this mode.
    fun permitIdentity(mode: String) = mode == "always"
}
