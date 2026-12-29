package com.darkline.phone.screening

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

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
    ): ScreeningDecision = evaluateDetailed(number, hidden, contact, previousCalls, at, zone, rules,
        protected = protected).decision

    fun evaluateDetailed(
        number: String?,
        hidden: Boolean,
        contact: ContactStatus,
        previousCalls: Int,
        at: Instant,
        zone: ZoneId,
        rules: List<ScreeningRule>,
        protected: Boolean = false,
        accountKey: String? = null,
        paused: Boolean = false,
    ): ScreeningEvaluation {
        require(previousCalls in 0..99)
        val caller = number.takeUnless { hidden }
        val facts = CallFacts(number = caller, hidden = hidden,
            contact = if (hidden) ContactStatus.UNAVAILABLE else contact,
            accountKey = accountKey, receivedAt = at, emergency = protected && !hidden)
        // All previous calls are deliberately within the last minute, inside every
        // supported frequency window. No historical or private user data is consulted.
        val history = if (caller == null) emptyList() else (1..previousCalls).map {
            ScreeningEvent(at.minusMillis(it.toLong()), caller, ScreeningDecision())
        }
        val result = RuleEngine.evaluateWithTrace(facts, rules, history, zone)
        return if (paused && result.decision.reason != ScreeningReason.EMERGENCY)
            ScreeningEvaluation(ScreeningDecision(reason = ScreeningReason.PAUSED),
                result.trace.map { it.copy(selected = false) })
        else result
    }
}

/** A gap or overlap during daylight-saving transition is not an unambiguous test time. */
internal fun parseRulePreviewTime(raw: String, rawZone: String): Pair<Instant, ZoneId>? = runCatching {
    val formatter = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm").withResolverStyle(ResolverStyle.STRICT)
    val local = LocalDateTime.parse(raw.trim(), formatter)
    val zone = ZoneId.of(rawZone.trim())
    val offset = zone.rules.getValidOffsets(local).single()
    local.toInstant(offset) to zone
}.getOrNull()
