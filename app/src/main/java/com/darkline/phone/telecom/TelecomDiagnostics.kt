// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.telecom.Call
import com.darkline.phone.diagnostics.DiagnosticEvent as DE
import com.darkline.phone.diagnostics.DiagnosticOutcome as DO
import com.darkline.phone.diagnostics.DiagnosticReason as DR
import com.darkline.phone.diagnostics.DiagnosticStage as DS
import com.darkline.phone.diagnostics.DiagnosticOperation
import com.darkline.phone.diagnostics.DiagnosticRuntime

/** The boundary accepts enum values and public counts only, never command payloads or identities. */
internal object TelecomDiagnostics {
    fun start(event: DE): DiagnosticOperation = DiagnosticRuntime.operation(event).also {
        it.mark(DS.REQUEST, DO.BEGIN)
    }

    fun eventFor(command: CallCommand): DE = when (command) {
        CallCommand.Answer, CallCommand.AnswerVideo -> DE.CALL_ANSWER
        CallCommand.Reject -> DE.CALL_REJECT
        CallCommand.End -> DE.CALL_END
        CallCommand.Hold -> DE.CALL_HOLD
        CallCommand.Resume -> DE.CALL_RESUME
        CallCommand.Merge -> DE.CALL_MERGE
        CallCommand.Swap, CallCommand.SelectLine -> DE.CALL_SWITCH
        CallCommand.Mute -> DE.CALL_MUTE
        CallCommand.Quiet -> DE.CALL_SILENCE
        CallCommand.Reply -> DE.CALL_QUICK_REPLY
        CallCommand.ContinueDtmf, CallCommand.CancelDtmf -> DE.CALL_DTMF
    }

    /** Retiring a pending command does not necessarily mean it succeeded. A disconnect,
     * missing target, or competing topology change can also retire the pending UI. */
    fun observed(command: CallCommand, nowState: Int?, muteConfirmed: Boolean,
                 conferenceConfirmed: Boolean): DO = when {
        command == CallCommand.Merge && conferenceConfirmed -> DO.OK
        command == CallCommand.Mute && muteConfirmed && nowState != null &&
            nowState != Call.STATE_DISCONNECTED -> DO.OK
        command in setOf(CallCommand.Answer, CallCommand.AnswerVideo, CallCommand.Resume) &&
            nowState == Call.STATE_ACTIVE -> DO.OK
        command == CallCommand.Hold && nowState == Call.STATE_HOLDING -> DO.OK
        command == CallCommand.SelectLine && nowState in setOf(Call.STATE_CONNECTING, Call.STATE_DIALING, Call.STATE_ACTIVE) -> DO.OK
        // A rejected, missed or remotely disconnected call alone cannot establish who ended
        // it, and never establishes SMS delivery. Likewise a topology change is not a merge.
        else -> DO.UNKNOWN
    }

    fun terminal(reason: EndReason) {
        DiagnosticRuntime.operation(DE.CALL_ENDED).mark(DS.COMPLETE,
            when (reason) {
                EndReason.Unknown -> DO.UNKNOWN
                EndReason.Error -> DO.FAILED
                EndReason.Canceled, EndReason.Missed -> DO.CANCELLED
                EndReason.Restricted, EndReason.Rejected -> DO.BLOCKED
                else -> DO.OK
            },
            reason = when (reason) {
                EndReason.Unknown -> DR.UNKNOWN
                EndReason.Error -> DR.UNKNOWN
                EndReason.Busy -> DR.BUSY
                EndReason.Restricted, EndReason.Rejected -> DR.DENIED
                EndReason.Canceled -> DR.CANCELLED_BY_SYSTEM
                else -> null
            })
    }
}
