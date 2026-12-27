package com.darkline.phone.sip

/** Structural guard for queued callbacks crossing a hangup/new-call or process restart. */
internal object SipActionGuard {
    private val sessionActions=setOf("sip.start","sip.stop","sip.dial")
    private val callActions=setOf("sip.end","sip.accept","sip.mute","sip.hold","sip.record","sip.route","sip.dtmf")
    fun permits(action:String?,active:String?,command:String?):Boolean =
        action in sessionActions || (action in callActions && !active.isNullOrEmpty() && active==command)
}
