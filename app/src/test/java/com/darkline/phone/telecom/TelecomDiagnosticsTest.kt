// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.telecom.Call
import com.darkline.phone.diagnostics.DiagnosticEvent as DE
import com.darkline.phone.diagnostics.DiagnosticOutcome as DO
import org.junit.Assert.assertEquals
import org.junit.Test

class TelecomDiagnosticsTest {
    @Test fun observedResultNeverEquatesTopologyOrRemovalWithSuccess() {
        assertEquals(DO.UNKNOWN, TelecomDiagnostics.observed(CallCommand.Merge, Call.STATE_ACTIVE, false, false))
        assertEquals(DO.OK, TelecomDiagnostics.observed(CallCommand.Merge, Call.STATE_ACTIVE, false, true))
        assertEquals(DO.UNKNOWN, TelecomDiagnostics.observed(CallCommand.Merge, null, false, false))
        assertEquals(DO.UNKNOWN, TelecomDiagnostics.observed(CallCommand.Reply, Call.STATE_DISCONNECTED, false, false))
        assertEquals(DO.UNKNOWN, TelecomDiagnostics.observed(CallCommand.Answer, Call.STATE_DISCONNECTED, false, false))
        assertEquals(DO.OK, TelecomDiagnostics.observed(CallCommand.Answer, Call.STATE_ACTIVE, false, false))
        assertEquals(DO.OK, TelecomDiagnostics.observed(CallCommand.Hold, Call.STATE_HOLDING, false, false))
        assertEquals(DO.UNKNOWN, TelecomDiagnostics.observed(CallCommand.Hold, Call.STATE_DISCONNECTED, false, false))
        assertEquals(DO.OK, TelecomDiagnostics.observed(CallCommand.Mute, Call.STATE_ACTIVE, true, false))
        assertEquals(DO.UNKNOWN, TelecomDiagnostics.observed(CallCommand.Mute, null, true, false))
    }
    @Test fun commandToSafeCategoryNeverReceivesActionPayload() {
        assertEquals(DE.CALL_MERGE, TelecomDiagnostics.eventFor(CallCommand.Merge))
        assertEquals(DE.CALL_QUICK_REPLY, TelecomDiagnostics.eventFor(CallCommand.Reply))
        assertEquals(DE.CALL_DTMF, TelecomDiagnostics.eventFor(CallCommand.ContinueDtmf))
        assertEquals(DE.CALL_DTMF, TelecomDiagnostics.eventFor(CallCommand.CancelDtmf))
    }
}
