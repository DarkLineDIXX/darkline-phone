// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.app.NotificationManager
import android.telecom.Call
import android.telecom.DisconnectCause
import android.telecom.TelecomManager
import org.junit.Assert.*
import org.junit.Test

class CallRuntimePolicyTest {
    @Test fun orphanNoticeCleanupRequiresConfirmedIdleAndNoBoundService() {
        val p = CallRuntimePolicy
        assertTrue(p.orphanNoticeMayBeCleared(false, false))
        assertFalse(p.orphanNoticeMayBeCleared(false, true))
        assertFalse(p.orphanNoticeMayBeCleared(false, null))
        assertFalse(p.orphanNoticeMayBeCleared(true, false))
        assertFalse(p.orphanNoticeMayBeCleared(true, true))
        assertFalse(p.orphanNoticeMayBeCleared(true, null))
    }

    @Test fun confirmationAndStaleCommandsAreStateBound() {
        val p = CallRuntimePolicy
        assertTrue(p.permitted(CallCommand.Answer, Call.STATE_RINGING))
        assertFalse(p.permitted(CallCommand.Answer, Call.STATE_ACTIVE))
        assertFalse(p.permitted(CallCommand.AnswerVideo, Call.STATE_RINGING, video = false))
        assertTrue(p.permitted(CallCommand.AnswerVideo, Call.STATE_RINGING, video = true))
        assertFalse(p.permitted(CallCommand.End, Call.STATE_RINGING))
        assertFalse(p.permitted(CallCommand.End, Call.STATE_DISCONNECTING))
        assertFalse(p.permitted(CallCommand.End, -1))
        assertTrue(p.permitted(CallCommand.End, Call.STATE_CONNECTING))
        assertTrue(p.permitted(CallCommand.Hold, Call.STATE_ACTIVE, hold = true))
        assertFalse(p.permitted(CallCommand.Hold, Call.STATE_ACTIVE, hold = false))
        assertFalse(p.permitted(CallCommand.Hold, Call.STATE_HOLDING, hold = true))
        assertTrue(p.permitted(CallCommand.Resume, Call.STATE_HOLDING, hold = true))
        assertFalse(p.permitted(CallCommand.Mute, Call.STATE_RINGING, mute = true))
        assertFalse(p.permitted(CallCommand.ContinueDtmf, Call.STATE_DIALING, waiting = true))
        assertTrue(p.permitted(CallCommand.ContinueDtmf, Call.STATE_ACTIVE, waiting = true))
        assertFalse(p.permitted(CallCommand.SelectLine, Call.STATE_ACTIVE))
        assertNull(p.parseAction("select-line"))
        assertNull(p.parseAction("answer:other"))
        assertNull(p.parseAction("merge:"))
        assertEquals(ParsedCallCommand(CallCommand.Merge, "synthetic-two"), p.parseAction("merge:synthetic-two"))
    }

    @Test fun pendingCompletionUsesObservedStateAndTopologyOnly() {
        val p = CallRuntimePolicy
        val topology = listOf("fixture-a:active", "fixture-b:held")
        assertFalse(p.pendingFinished(CallCommand.Answer, Call.STATE_RINGING, Call.STATE_RINGING,
            topology, topology, null, false))
        assertTrue(p.pendingFinished(CallCommand.Answer, Call.STATE_RINGING, Call.STATE_ACTIVE,
            topology, topology, null, false))
        assertTrue(p.pendingFinished(CallCommand.End, Call.STATE_ACTIVE, null,
            topology, topology, null, false))
        assertFalse(p.pendingFinished(CallCommand.Mute, Call.STATE_ACTIVE, Call.STATE_ACTIVE,
            topology, topology, true, false))
        assertTrue(p.pendingFinished(CallCommand.Mute, Call.STATE_ACTIVE, Call.STATE_ACTIVE,
            topology, topology, true, true))
        assertFalse(p.pendingFinished(CallCommand.Merge, Call.STATE_ACTIVE, Call.STATE_ACTIVE,
            topology, topology, null, false))
        assertTrue(p.pendingFinished(CallCommand.Merge, Call.STATE_ACTIVE, Call.STATE_ACTIVE,
            topology, listOf("fixture-conference:active"), null, false))
    }

    @Test fun conferenceTargetCannotFallThroughToTheWrongCall() {
        val p = CallRuntimePolicy
        assertNull(p.mergeTarget(null, listOf("a", "b")))
        assertNull(p.mergeTarget("stale", listOf("a", "b")))
        assertEquals("b", p.mergeTarget("b", listOf("a", "b")))
        assertEquals("a", p.mergeTarget(null, listOf("a", "a")))
    }

    @Test fun elapsedClockAndPresentationNeverInventIdentityOrDuration() {
        val p = CallRuntimePolicy
        val anchor = p.elapsedAnchor(10_000L, 11_000L, 8_000L)
        assertEquals(7_000L, anchor ?: -1L)
        assertEquals(3L, p.trueDurationSeconds(anchor, 10_000L) ?: -1L)
        // UI continues using this elapsed anchor after any wall-clock shift.
        assertEquals(5L, p.trueDurationSeconds(anchor, 12_000L) ?: -1L)
        assertNull(p.elapsedAnchor(12_000L, 11_000L, 8_000L))
        assertNull(p.elapsedAnchor(1_000L, 11_000L, 8_000L))
        assertNull(p.trueDurationSeconds(null, 8_000L))
        assertEquals(CallerPresentation.Allowed, p.presentation(TelecomManager.PRESENTATION_ALLOWED))
        assertEquals(CallerPresentation.Restricted, p.presentation(TelecomManager.PRESENTATION_RESTRICTED))
        assertEquals(CallerPresentation.Unknown, p.presentation(TelecomManager.PRESENTATION_UNKNOWN))
        assertEquals(EndReason.Missed, p.endReason(DisconnectCause.MISSED))
        assertEquals(EndReason.Busy, p.endReason(DisconnectCause.BUSY))
        assertEquals(EndReason.Unknown, p.endReason(-1234))
    }

    @Test fun blockedOrLowChannelDoesNotPretendToBeFullScreen() {
        val high = NotificationManager.IMPORTANCE_HIGH
        val low = NotificationManager.IMPORTANCE_LOW
        val none = NotificationManager.IMPORTANCE_NONE
        val allowed = CallAlertCapabilities(true, high, low, true)
        assertTrue(allowed.incomingFullScreen)
        assertTrue(allowed.requestFullScreen(IncomingDisplayMode.FULL_SCREEN, ringing = true, passive = false))
        assertFalse(allowed.requestFullScreen(IncomingDisplayMode.COMPACT, ringing = true, passive = false))
        assertFalse(allowed.requestFullScreen(IncomingDisplayMode.FULL_SCREEN, ringing = false, passive = false))
        assertFalse(allowed.requestFullScreen(IncomingDisplayMode.FULL_SCREEN, ringing = true, passive = true))
        assertTrue(allowed.activeUsable)
        assertFalse(CallAlertCapabilities(false, high, low, true).incomingUsable)
        assertFalse(CallAlertCapabilities(true, none, low, true).incomingCanInterrupt)
        assertFalse(CallAlertCapabilities(true, null, low, true).incomingFullScreen)
        val lowGate = CallAlertCapabilities(true, low, none, true)
        assertTrue(lowGate.incomingUsable)
        assertFalse(lowGate.incomingCanInterrupt)
        assertFalse(lowGate.activeUsable)
        assertFalse(CallAlertCapabilities(true, high, low, false).incomingFullScreen)
        assertFalse(CallAlertCapabilities(true, high, low, false).requestFullScreen(IncomingDisplayMode.FULL_SCREEN, ringing = true, passive = false))
    }

    @Test fun retryCacheRecordsOnlyTheSubmissionAndIsBoundedByObservedGate() {
        val tracker = NoticeSubmissionTracker<String>()
        assertTrue(tracker.observe("ringing/gate=blocked"))
        tracker.blocked()
        assertFalse(tracker.maySubmit())
        assertFalse(tracker.observe("ringing/gate=blocked"))
        assertFalse(tracker.begin())
        assertTrue(tracker.observe("ringing/gate=authorized"))
        assertTrue(tracker.begin())
        tracker.completed(false)
        assertTrue(tracker.maySubmit())
        assertTrue(tracker.begin())
        tracker.completed(false)
        assertFalse(tracker.begin())
        assertTrue(tracker.observe("active/gate=authorized"))
        assertTrue(tracker.begin())
        tracker.completed(true)
        assertFalse(tracker.maySubmit())
        assertFalse(tracker.observe("active/gate=authorized"))
        tracker.reset()
        assertTrue(tracker.observe("ringing/gate=authorized"))
        assertTrue(tracker.maySubmit())
    }

    @Test fun sameCarrierLinesAreDistinctWithoutFalseSlotMapping() {
        val p = CallRuntimePolicy
        val actual = p.lineLabels(listOf(2, 1), listOf("Ucell", "Ucell"), russian = true)
        assertEquals(listOf("SIM 2 · Ucell" to 2, "SIM 1 · Ucell" to 1), actual)
        val fallback = p.lineLabels(listOf(null, null), listOf("Ucell", "Ucell"), russian = true)
        assertEquals(listOf("Линия A · Ucell" to null, "Линия B · Ucell" to null), fallback)
        val ambiguous = p.lineLabels(listOf(1, 1), listOf("Ucell", "Ucell"), russian = false)
        assertEquals(listOf("Line A · Ucell" to null, "Line B · Ucell" to null), ambiguous)
    }
}
