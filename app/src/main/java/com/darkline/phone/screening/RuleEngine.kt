package com.darkline.phone.screening

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

enum class ScreeningAction { ALLOW, SILENCE, REJECT }
enum class ScreeningTarget { EXACT, PREFIX, MASK, CONTACT, NOT_CONTACT, HIDDEN, CATEGORY, ANY }
enum class ContactStatus { KNOWN, ABSENT, UNAVAILABLE }
enum class ScreeningReason { RULE, ALLOWLIST, DEFAULT, EMERGENCY, INVALID_NUMBER, TIMEOUT, ERROR, PLATFORM }
enum class CallerCategory { BUSINESS, SUSPECTED_SPAM, SUSPECTED_FRAUD }

data class CallSchedule(
    val days: Set<DayOfWeek> = DayOfWeek.entries.toSet(),
    val start: LocalTime,
    val end: LocalTime,
) {
    fun contains(time: Instant, zone: ZoneId): Boolean {
        val local = time.atZone(zone)
        val clock = local.toLocalTime()
        return when {
            start == end -> local.dayOfWeek in days
            start < end -> local.dayOfWeek in days && clock >= start && clock < end
            clock >= start -> local.dayOfWeek in days
            clock < end -> local.minusDays(1).dayOfWeek in days
            else -> false
        }
    }
}

/** Match the Nth or subsequent call from the same number within the window. */
data class FrequencyLimit(val count: Int, val windowMinutes: Int) {
    init {
        require(count in 2..100)
        require(windowMinutes in 1..(7 * 24 * 60))
    }
}

data class ScreeningRule(
    val id: String,
    val label: String,
    val action: ScreeningAction,
    val target: ScreeningTarget,
    val pattern: String = "",
    val enabled: Boolean = true,
    val schedule: CallSchedule? = null,
    val accountKey: String? = null,
    val frequency: FrequencyLimit? = null,
) {
    /** Only a numeric allow entry with no additional conditions is an unconditional allowlist. */
    val isAllowlist: Boolean
        get() = action == ScreeningAction.ALLOW && target in setOf(ScreeningTarget.EXACT, ScreeningTarget.PREFIX, ScreeningTarget.MASK) &&
            schedule == null && accountKey == null && frequency == null
}

data class CallFacts(
    val number: String?,
    val hidden: Boolean = false,
    val contact: ContactStatus = ContactStatus.UNAVAILABLE,
    val accountKey: String? = null,
    val category: CallerCategory? = null,
    val emergency: Boolean = false,
    val receivedAt: Instant,
)

data class ScreeningDecision(
    val action: ScreeningAction = ScreeningAction.ALLOW,
    val reason: ScreeningReason = ScreeningReason.DEFAULT,
    val ruleId: String? = null,
    val ruleLabel: String? = null,
)

/** Store only inbound events observed by this service, not outgoing or unrelated call log data. */
data class ScreeningEvent(
    val at: Instant,
    val number: String?,
    val decision: ScreeningDecision,
)

object RuleEngine {
    const val MAX_RULES = 100
    const val MAX_EVENTS = 1_000

    /**
     * Normalize display formatting only. No country inference, no suffix comparisons.
     * The service and editor may first call the same platform E.164 parser.
     */
    fun compactNumber(raw: String): String? = compact(raw, allowWildcards = false)
        ?.takeIf { it.removePrefix("+").length in 1..15 }

    private fun compact(input: String, allowWildcards: Boolean): String? {
        if (input.length > 64) return null
        val compact = StringBuilder()
        for (c in input) {
            when {
                c.isWhitespace() || c == '-' || c == '(' || c == ')' || c == '.' -> Unit
                c == '+' && compact.isEmpty() -> compact.append('+')
                allowWildcards && (c == '*' || c == '?') -> compact.append('*')
                c.isDigit() -> {
                    val digit = c.digitToIntOrNull() ?: return null
                    compact.append(digit)
                }
                else -> return null
            }
        }
        return compact.toString().takeIf { it.isNotEmpty() }
    }

    /** A mask wildcard represents exactly one digit. No regex or match-all prefixes. */
    fun normalizePattern(target: ScreeningTarget, input: String): String? = when (target) {
        ScreeningTarget.EXACT -> compactNumber(input)?.takeIf { it.count(Char::isDigit) >= 3 }
        ScreeningTarget.PREFIX -> compactNumber(input)?.takeIf { it.count(Char::isDigit) in 3..14 }
        ScreeningTarget.MASK -> compact(input, allowWildcards = true)?.takeIf {
            it.removePrefix("+").length in 4..15 && it.count(Char::isDigit) >= 3 && '*' in it
        }
        ScreeningTarget.CATEGORY -> CallerCategory.entries.firstOrNull { it.name == input }?.name
        else -> ""
    }

    fun matchesNumber(target: ScreeningTarget, pattern: String, number: String): Boolean {
        val p = normalizePattern(target, pattern) ?: return false
        return when (target) {
            ScreeningTarget.EXACT -> p == number
            ScreeningTarget.PREFIX -> number.startsWith(p)
            ScreeningTarget.MASK -> p.length == number.length && p.indices.all { i ->
                p[i] == number[i] || p[i] == '*' && number[i] in '0'..'9'
            }
            else -> false
        }
    }

    fun evaluate(
        call: CallFacts,
        rules: List<ScreeningRule>,
        history: List<ScreeningEvent>,
        zone: ZoneId,
    ): ScreeningDecision {
        if (call.emergency) return ScreeningDecision(reason = ScreeningReason.EMERGENCY)
        if (call.number == null && !call.hidden) return ScreeningDecision(reason = ScreeningReason.INVALID_NUMBER)
        val allow = rules.firstOrNull { it.isAllowlist && matches(it, call, history, zone) }
        if (allow != null) return ScreeningDecision(allow.action, ScreeningReason.ALLOWLIST, allow.id, allow.label)
        val first = rules.firstOrNull { matches(it, call, history, zone) }
        return first?.let { ScreeningDecision(it.action, ScreeningReason.RULE, it.id, it.label) }
            ?: ScreeningDecision()
    }

    private fun matches(
        rule: ScreeningRule,
        call: CallFacts,
        history: List<ScreeningEvent>,
        zone: ZoneId,
    ): Boolean {
        if (!rule.enabled) return false
        if (rule.accountKey != null && rule.accountKey != call.accountKey) return false
        if (rule.schedule?.contains(call.receivedAt, zone) == false) return false
        val targetMatches = when (rule.target) {
            ScreeningTarget.EXACT, ScreeningTarget.PREFIX, ScreeningTarget.MASK ->
                call.number?.let { matchesNumber(rule.target, rule.pattern, it) } == true
            ScreeningTarget.CONTACT -> call.contact == ContactStatus.KNOWN
            ScreeningTarget.NOT_CONTACT -> call.contact == ContactStatus.ABSENT
            ScreeningTarget.HIDDEN -> call.hidden
            ScreeningTarget.CATEGORY -> call.category?.name == rule.pattern
            ScreeningTarget.ANY -> true
        }
        if (!targetMatches) return false
        val limit = rule.frequency ?: return true
        val number = call.number ?: return false
        val earliest = call.receivedAt.minusSeconds(limit.windowMinutes * 60L)
        val n = history.asSequence().filter {
            it.number == number && it.at >= earliest && it.at <= call.receivedAt
        }.take(limit.count - 1).count()
        return n >= limit.count - 1
    }
}
