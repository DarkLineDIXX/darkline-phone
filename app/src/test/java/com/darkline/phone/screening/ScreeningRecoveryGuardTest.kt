package com.darkline.phone.screening

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class ScreeningRecoveryGuardTest {
    private val event = ScreeningEvent(Instant.EPOCH, "+12025550123",
        ScreeningDecision(ScreeningAction.REJECT, ScreeningReason.RULE, "imported-rule", "imported label"))

    @Test fun unchangedStableEpochKeepsDecision() {
        val guard = ScreeningRecoveryGuard({ 0L }, { false })
        assertEquals(0L, guard.capture())
        assertEquals(event, guard.finalEvent(event, guard.capture()))
    }

    @Test fun recoveryEndsBeforeResponseButImportedDecisionStillFailsOpen() {
        var epoch = 0L
        var pending = false
        val guard = ScreeningRecoveryGuard({ epoch }, { pending })
        val captured = guard.capture()
        epoch = 1
        pending = true
        assertFalse(guard.isCurrent(captured!!))
        // The incoming call retained a stale snapshot even though rollback removed the journal.
        pending = false
        epoch = 2
        val actual = guard.finalEvent(event, captured)
        assertEquals(ScreeningAction.ALLOW, actual.decision.action)
        assertEquals(ScreeningReason.ERROR, actual.decision.reason)
        assertNull(actual.number)
        assertNull(actual.decision.ruleId)
    }

    @Test fun activeEpochWithoutMarkerNeverCaptures() {
        val guard = ScreeningRecoveryGuard({ 3L }, { false })
        assertNull(guard.capture())
        assertEquals(ScreeningAction.ALLOW, guard.finalEvent(event, null).decision.action)
    }

    @Test fun markerBlocksFreshProcessAndEpochChangeDuringMarkerCheckFailsOpen() {
        assertNull(ScreeningRecoveryGuard({ 0L }, { true }).capture())
        var epoch = 0L
        val guard = ScreeningRecoveryGuard({ epoch }, {
            epoch += 2
            false
        })
        assertNull(guard.capture())
        assertFalse(guard.isCurrent(epoch))
    }

    @Test fun recoveryGuardExceptionsFailOpenAndOrdinaryEmergencyStillAllowed() {
        val guard = ScreeningRecoveryGuard({ 0L }, { throw IllegalStateException("unavailable") })
        assertNull(guard.capture())
        assertEquals(ScreeningAction.ALLOW, guard.finalEvent(event, 0L).decision.action)
        val emergency = ScreeningEvent(Instant.EPOCH, null, ScreeningDecision(reason = ScreeningReason.EMERGENCY))
        assertEquals(emergency, guard.finalEvent(emergency, null))
    }

    @Test fun staleSilenceAndAllowMetadataAreDiscarded() {
        val guard = ScreeningRecoveryGuard({ 2L }, { false })
        for (action in listOf(ScreeningAction.SILENCE, ScreeningAction.ALLOW)) {
            val stale = event.copy(decision = event.decision.copy(action = action))
            assertEquals(
                ScreeningEvent(Instant.EPOCH, null, ScreeningDecision(reason = ScreeningReason.ERROR)),
                guard.finalEvent(stale, 0L),
            )
        }
    }
}
