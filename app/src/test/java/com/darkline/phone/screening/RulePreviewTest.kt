package com.darkline.phone.screening

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class RulePreviewTest {
    private val at = Instant.parse("2026-12-21T22:30:00Z")
    private val number = "+12025550123"
    private val utc = ZoneId.of("UTC")
    private val repeat = ScreeningRule("repeat", "Repeat", ScreeningAction.REJECT, ScreeningTarget.EXACT,
        number, frequency = FrequencyLimit(3, 1))

    @Test fun simulatedHistoryCrossesThresholdWithoutUsingRealAudit() {
        assertEquals(ScreeningAction.ALLOW, RulePreview.evaluate(number, false, ContactStatus.ABSENT, 1,
            at, utc, listOf(repeat)).action)
        assertEquals(ScreeningAction.REJECT, RulePreview.evaluate(number, false, ContactStatus.ABSENT, 2,
            at, utc, listOf(repeat)).action)
    }

    @Test fun previewHonorsAllowlistAndProtectedCalls() {
        val allow = repeat.copy(id = "allow", action = ScreeningAction.ALLOW, frequency = null)
        assertEquals(ScreeningReason.ALLOWLIST, RulePreview.evaluate(number, false, ContactStatus.ABSENT, 2,
            at, utc, listOf(repeat, allow)).reason)
        assertEquals(ScreeningReason.EMERGENCY, RulePreview.evaluate(number, false, ContactStatus.ABSENT, 2,
            at, utc, listOf(repeat), protected = true).reason)
    }

    @Test fun unavailablePlatformEvidenceAndHiddenNumberStayUnavailable() {
        val unknown = repeat.copy(id = "unknown", target = ScreeningTarget.NOT_CONTACT, frequency = null)
        val hidden = repeat.copy(id = "hidden", target = ScreeningTarget.HIDDEN, frequency = null)
        val sim = repeat.copy(id = "sim", accountKey = "unavailable", frequency = null)
        assertEquals(ScreeningReason.DEFAULT, RulePreview.evaluate(number, false, ContactStatus.UNAVAILABLE, 99,
            at, utc, listOf(unknown, hidden, sim)).reason)
        assertEquals("hidden", RulePreview.evaluate(number, true, ContactStatus.ABSENT, 99,
            at, utc, listOf(repeat, unknown, hidden)).ruleId)
    }
}
