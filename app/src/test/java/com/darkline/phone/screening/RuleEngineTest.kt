package com.darkline.phone.screening

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

class RuleEngineTest {
    private val zone = ZoneId.of("UTC")
    private val at = Instant.parse("2026-12-21T22:30:00Z") // Monday
    private val caller = "+12025550123" // reserved fictional example
    private val facts = CallFacts(number = caller, receivedAt = at)

    private fun rule(
        id: String = "one",
        target: ScreeningTarget = ScreeningTarget.EXACT,
        action: ScreeningAction = ScreeningAction.REJECT,
        pattern: String = caller,
        enabled: Boolean = true,
        schedule: CallSchedule? = null,
        account: String? = null,
        frequency: FrequencyLimit? = null,
    ) = ScreeningRule(id, id, action, target, pattern, enabled, schedule, account, frequency)

    @Test
    fun formattingAndMaskAreDeterministic() {
        assertEquals(caller, RuleEngine.compactNumber("+1 (202) 555-0123"))
        assertEquals(caller, RuleEngine.compactNumber("+١ ٢٠٢ ٥٥٥ ٠١٢٣"))
        assertNull(RuleEngine.compactNumber("+1-202-555-0123;123"))
        assertNull(RuleEngine.compactNumber("00+12025550123"))
        assertNull(RuleEngine.normalizePattern(ScreeningTarget.PREFIX, "+1"))
        assertNull(RuleEngine.normalizePattern(ScreeningTarget.MASK, "+***********"))
        assertTrue(RuleEngine.matchesNumber(ScreeningTarget.MASK, "+1 202 555 01**", caller))
        assertFalse(RuleEngine.matchesNumber(ScreeningTarget.MASK, "+1 202 555 01*", caller))
        assertFalse(RuleEngine.matchesNumber(ScreeningTarget.PREFIX, "+1202", "+112025550123"))
        assertFalse(RuleEngine.matchesNumber(ScreeningTarget.EXACT, "2025550123", caller))
    }

    @Test
    fun whitelistTakesPriorityAndDisabledRuleDoesNotMatch() {
        val reject = rule(target = ScreeningTarget.PREFIX, pattern = "+1202")
        val allowed = rule(id = "allow", action = ScreeningAction.ALLOW)
        val result = RuleEngine.evaluate(facts, listOf(reject, allowed), emptyList(), zone)
        assertEquals(ScreeningAction.ALLOW, result.action)
        assertEquals(ScreeningReason.ALLOWLIST, result.reason)
        assertEquals("allow", result.ruleId)
        assertEquals(ScreeningAction.REJECT,
            RuleEngine.evaluate(facts, listOf(reject, allowed.copy(enabled = false)), emptyList(), zone).action)
        val disabledReject = reject.copy(enabled = false)
        assertEquals(ScreeningReason.DEFAULT, RuleEngine.evaluate(facts, listOf(disabledReject), emptyList(), zone).reason)
    }

    @Test
    fun firstMatchingRuleWinsAfterAllowlist() {
        val reject = rule(target = ScreeningTarget.PREFIX, pattern = "+1202")
        val silence = rule(id = "silence", action = ScreeningAction.SILENCE)
        assertEquals(ScreeningAction.REJECT, RuleEngine.evaluate(facts, listOf(reject, silence), emptyList(), zone).action)
        assertEquals(ScreeningAction.SILENCE, RuleEngine.evaluate(facts, listOf(silence, reject), emptyList(), zone).action)
    }

    @Test
    fun protectedCallsAndMissingCallerFailOpen() {
        val rules = listOf(rule(target = ScreeningTarget.ANY))
        assertEquals(ScreeningReason.EMERGENCY, RuleEngine.evaluate(facts.copy(emergency = true), rules, emptyList(), zone).reason)
        assertEquals(ScreeningReason.INVALID_NUMBER,
            RuleEngine.evaluate(facts.copy(number = null), rules, emptyList(), zone).reason)
    }

    @Test
    fun unavailableContactInformationIsNotAConfirmedNonContact() {
        val rules = listOf(rule(target = ScreeningTarget.NOT_CONTACT))
        assertEquals(ScreeningAction.ALLOW, RuleEngine.evaluate(facts, rules, emptyList(), zone).action)
        assertEquals(ScreeningAction.REJECT, RuleEngine.evaluate(facts.copy(contact = ContactStatus.ABSENT), rules, emptyList(), zone).action)
        assertEquals(ScreeningAction.ALLOW, RuleEngine.evaluate(facts.copy(contact = ContactStatus.KNOWN), rules, emptyList(), zone).action)
    }

    @Test
    fun onlyExplicitHiddenPresentationMatches() {
        val rules = listOf(rule(target = ScreeningTarget.HIDDEN))
        assertEquals(ScreeningAction.ALLOW, RuleEngine.evaluate(facts.copy(number = null), rules, emptyList(), zone).action)
        assertEquals(ScreeningAction.REJECT,
            RuleEngine.evaluate(facts.copy(number = null, hidden = true), rules, emptyList(), zone).action)
    }

    @Test
    fun missingOrWrongSimNeverMatchesSimRule() {
        val rules = listOf(rule(account = "test-sim-2"))
        assertEquals(ScreeningAction.ALLOW, RuleEngine.evaluate(facts, rules, emptyList(), zone).action)
        assertEquals(ScreeningAction.ALLOW,
            RuleEngine.evaluate(facts.copy(accountKey = "test-sim-1"), rules, emptyList(), zone).action)
        assertEquals(ScreeningAction.REJECT,
            RuleEngine.evaluate(facts.copy(accountKey = "test-sim-2"), rules, emptyList(), zone).action)
    }

    @Test
    fun overnightWindowUsesTheStartDayAndExcludesEndBoundary() {
        val time = CallSchedule(setOf(DayOfWeek.MONDAY), LocalTime.of(22, 0), LocalTime.of(7, 0))
        val rules = listOf(rule(schedule = time))
        assertEquals(ScreeningAction.REJECT, RuleEngine.evaluate(facts, rules, emptyList(), zone).action)
        assertEquals(ScreeningAction.REJECT, RuleEngine.evaluate(
            facts.copy(receivedAt = Instant.parse("2026-12-22T06:59:00Z")), rules, emptyList(), zone
        ).action)
        assertEquals(ScreeningAction.ALLOW, RuleEngine.evaluate(
            facts.copy(receivedAt = Instant.parse("2026-12-22T07:00:00Z")), rules, emptyList(), zone
        ).action)
        assertEquals(ScreeningAction.ALLOW, RuleEngine.evaluate(
            facts.copy(receivedAt = Instant.parse("2026-12-22T22:30:00Z")), rules, emptyList(), zone
        ).action)
    }

    @Test
    fun frequencyCountsThisCallAndPriorMatchingEventsOnly() {
        val rules = listOf(rule(frequency = FrequencyLimit(3, 15)))
        fun event(secondsAfter: Long, number: String = caller) = ScreeningEvent(at.plusSeconds(secondsAfter), number, ScreeningDecision())
        val history = listOf(event(-901), event(-900), event(-30, "+12025550124"), event(30))
        assertEquals(ScreeningAction.ALLOW, RuleEngine.evaluate(facts, rules, history, zone).action)
        assertEquals(ScreeningAction.REJECT, RuleEngine.evaluate(facts, rules, history + event(-5), zone).action)
    }

    @Test
    fun providerCategoryRequiresActualEvidence() {
        val rules = listOf(rule(target = ScreeningTarget.CATEGORY, pattern = CallerCategory.SUSPECTED_SPAM.name))
        assertEquals(ScreeningAction.ALLOW, RuleEngine.evaluate(facts, rules, emptyList(), zone).action)
        assertEquals(ScreeningAction.REJECT, RuleEngine.evaluate(
            facts.copy(category = CallerCategory.SUSPECTED_SPAM), rules, emptyList(), zone,
        ).action)
    }
}
