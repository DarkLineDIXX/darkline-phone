package com.darkline.phone.screening

import java.time.Instant
import java.time.ZoneId

/** A read-only policy simulation; synthetic history is never written to call or audit storage. */
internal object RulePreview {
    fun evaluate(
        number: String?,
        hidden: Boolean,
        contact: ContactStatus,
        previousCalls: Int,
        at: Instant,
        zone: ZoneId,
        rules: List<ScreeningRule>,
        protected: Boolean = false,
    ): ScreeningDecision {
        require(previousCalls in 0..99)
        val caller = number.takeUnless { hidden }
        val facts = CallFacts(number = caller, hidden = hidden,
            contact = if (hidden) ContactStatus.UNAVAILABLE else contact,
            receivedAt = at, emergency = protected && !hidden)
        // All previous calls are deliberately within the last minute, inside every
        // supported frequency window. No historical or private user data is consulted.
        val history = if (caller == null) emptyList() else (1..previousCalls).map {
            ScreeningEvent(at.minusMillis(it.toLong()), caller, ScreeningDecision())
        }
        return RuleEngine.evaluate(facts, rules, history, zone)
    }
}
