// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.telecom.Call
import org.junit.Assert.*
import org.junit.Test

class CallSurfacePolicyTest {
    private fun call(id:String,state:Int,reply:Boolean=false) = LiveCall(id,state,
        "12025550100",null,null, false,false,false,false,false,0L,false,0,false,
        presentation=CallerPresentation.Allowed,canRespondViaText=reply)
    @Test fun wakeCanRestoreOnlyTheSamePreviouslyVisibleActiveCall() {
        val tracker=CallSurfaceRestore()
        val token=Any()
        tracker.foreground(token,setOf("active"))
        tracker.paused(token,100L)
        tracker.screenOff(listOf("active","other"),200L,false)
        assertNull(tracker.target(setOf("active"),false,false,true,false))
        assertEquals("active",tracker.target(setOf("active"),true,false,true,false))
        assertNull(tracker.target(setOf("active"),true,false,true,false))
        // Android may deny the wake transition; one separate unlock event is allowed.
        assertEquals("active",tracker.target(setOf("active"),true,false,true,true))
        assertNull(tracker.target(setOf("active"),true,false,true,true))
        tracker.foreground(token,setOf("active"))
        assertNull(tracker.target(setOf("active"),true,false,true,true))
    }
    @Test fun explicitMinimizeStaleCallRoleLossAndProximityNeverReopen() {
        val tracker=CallSurfaceRestore();val token=Any()
        tracker.foreground(token,setOf("a"));tracker.leave(token);tracker.paused(token,100L)
        tracker.screenOff(listOf("a"),101L,false)
        assertNull(tracker.target(setOf("a"),true,false,true,false))
        tracker.foreground(token,setOf("a"));tracker.paused(token,100L)
        tracker.screenOff(listOf("a"),5000L,false) // Was already backgrounded.
        assertNull(tracker.target(setOf("a"),true,false,true,false))
        tracker.foreground(token,setOf("a"));tracker.screenOff(listOf("a"),100L,true)
        tracker.paused(token,101L)
        assertNull(tracker.target(setOf("a"),true,false,true,false))
        tracker.foreground(token,setOf("a"));tracker.screenOff(listOf("a"),100L,false);tracker.paused(token,101L)
        assertNull(tracker.target(setOf("a"),true,true,true,false))
        assertNull(tracker.target(setOf("unrelated"),true,false,true,false))
        tracker.foreground(token,setOf("a"));tracker.screenOff(listOf("a"),100L,false);tracker.paused(token,101L)
        assertNull(tracker.target(setOf("a"),true,false,false,false))
    }

    @Test fun recoveringOrStaleSurfaceNeverBecomesVisibleAndReplyRequiresExactRingingId() {
        val ringing=call("r",Call.STATE_RINGING,true)
        val active=call("a",Call.STATE_ACTIVE)
        val current=LiveSnapshot(listOf(ringing,active))
        assertEquals(listOf("a"),CallSurfacePolicy.activeIds(current))
        assertTrue(CallSurfacePolicy.mayShow(current,"a"))
        assertFalse(CallSurfacePolicy.mayShow(current,"missing"))
        assertEquals("r",CallSurfacePolicy.requestedReply(current,"r"))
        assertNull(CallSurfacePolicy.requestedReply(current,"a"))
        assertNull(CallSurfacePolicy.requestedReply(current,null))
        assertNull(CallSurfacePolicy.requestedReply(current.copy(calls=listOf(ringing.copy(presentation=CallerPresentation.Restricted))),"r"))
        val recovering=current.copy(availability=CallAvailability.Recovering)
        assertFalse(CallSurfacePolicy.mayShow(recovering,null))
        assertTrue(CallSurfacePolicy.activeIds(recovering).isEmpty())
        assertNull(CallSurfacePolicy.requestedReply(recovering,"r"))
    }
}
