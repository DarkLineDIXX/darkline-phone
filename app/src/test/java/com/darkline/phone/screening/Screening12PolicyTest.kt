// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.screening

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class Screening12PolicyTest {
    private val at = Instant.parse("2026-12-29T08:00:00Z")
    private val zone = ZoneId.of("UTC")
    private val number = "+12025550123"
    private val block = ScreeningRule("block", "Block", ScreeningAction.REJECT, ScreeningTarget.PREFIX, "+1202")
    private val allowOnSim = ScreeningRule("permit", "Permit", ScreeningAction.ALLOW,
        ScreeningTarget.EXACT, number, accountKey = "confirmed-line")

    @Test fun missingHigherPriorityProtectionFailsOpenWithoutChangingKnownRuleOrder() {
        val rules = listOf(allowOnSim, block)
        val unknown = CallFacts(number, receivedAt = at)
        assertEquals(ScreeningReason.FACT_UNAVAILABLE, RuleEngine.evaluate(unknown, rules, emptyList(), zone).reason)
        assertEquals(ScreeningAction.ALLOW, RuleEngine.evaluate(
            unknown.copy(accountKey = "confirmed-line"), rules, emptyList(), zone).action)
        assertEquals(ScreeningAction.REJECT, RuleEngine.evaluate(
            unknown.copy(accountKey = "different-line"), rules, emptyList(), zone).action)
        assertEquals(ScreeningAction.REJECT, RuleEngine.evaluate(unknown, listOf(block), emptyList(), zone).action)
    }

    @Test fun previewUsesSelectedTimeLineAndSameEngineWithTrace() {
        val facts = CallFacts(number, receivedAt = at, accountKey = "confirmed-line")
        val details = RulePreview.evaluateDetailed(number, false, ContactStatus.UNAVAILABLE, 0,
            at, zone, listOf(allowOnSim, block), accountKey = "confirmed-line")
        assertEquals(RuleEngine.evaluate(facts, listOf(allowOnSim, block), emptyList(), zone), details.decision)
        assertEquals("permit", details.trace.single { it.selected }.rule.id)
        val paused = RulePreview.evaluateDetailed(number, false, ContactStatus.ABSENT, 0,
            at, zone, listOf(block), paused = true)
        assertEquals(ScreeningReason.PAUSED, paused.decision.reason)
        assertTrue(paused.trace.none { it.selected })
        val emergency = RulePreview.evaluateDetailed(number, false, ContactStatus.ABSENT, 0,
            at, zone, listOf(block), protected = true, paused = true)
        assertEquals(ScreeningReason.EMERGENCY, emergency.decision.reason)
    }

    @Test fun pauseIsBoundedOnBothClocksAndReboot() {
        val wall = 2_000_000L
        val elapsed = 1_000L
        val pause = ScreeningPause.start(15, wall, elapsed, 4)
        assertTrue(pause.isActive(wall + 1, elapsed + 1, 4))
        assertFalse(pause.isActive(wall + 900_000, elapsed + 1, 4))
        assertFalse(pause.isActive(wall + 1, elapsed + 900_000, 4))
        assertFalse(pause.isActive(wall - 1, elapsed + 1, 4))
        assertTrue(pause.isActive(wall + 100, 0, 5)) // known new boot, wall expiry retained
        assertFalse(pause.isActive(wall + 100, 0, null)) // cannot attest new boot or monotonic continuity
    }

    @Test fun previewDateZoneRejectsNonexistentAndAmbiguousLocalTimes() {
        assertNotNull(parseRulePreviewTime("2026-12-29 08:00", "Asia/Tashkent"))
        assertNull(parseRulePreviewTime("2026-02-30 08:00", "UTC"))
        assertNull(parseRulePreviewTime("2026-03-29 02:30", "Europe/Berlin"))
        assertNull(parseRulePreviewTime("2026-10-25 02:30", "Europe/Berlin"))
        assertNull(parseRulePreviewTime("2026-12-29 00:00", "Not/A/Zone"))
    }

    @Test fun onlyUniqueSubmittedRejectionCanExplainSystemBlockedRow() {
        val event = ScreeningEvent(at, number, ScreeningDecision(ScreeningAction.REJECT, ScreeningReason.RULE,
            "block", "Block"), response = ScreeningResponse.SUBMITTED)
        assertEquals(event, uniqueSubmittedBlock(listOf(event), number, at.plusSeconds(1)))
        assertNull(uniqueSubmittedBlock(listOf(event, event.copy(at = at.plusSeconds(2))), number, at))
        assertNull(uniqueSubmittedBlock(listOf(event.copy(response = ScreeningResponse.FAILED)), number, at))
        assertNull(uniqueSubmittedBlock(listOf(event.copy(response = null)), number, at))
        assertNull(uniqueSubmittedBlock(listOf(event), null, at))
        assertNull(uniqueSubmittedBlock(listOf(event), number, at.plusSeconds(31)))
    }
}
