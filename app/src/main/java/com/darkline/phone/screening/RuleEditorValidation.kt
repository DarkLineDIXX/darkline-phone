// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.screening

import java.time.DayOfWeek
import java.time.LocalTime

/** Editor-only validation: rule matching, storage, precedence and schedule semantics are unchanged. */
internal enum class RuleEditorIssue {
    NAME, PATTERN, START_TIME, END_TIME, DAYS, FREQUENCY_COUNT, FREQUENCY_WINDOW, BROAD_BLOCK,
}

internal data class ValidatedRuleEditor(
    val schedule: CallSchedule?,
    val frequency: FrequencyLimit?,
    val issues: Set<RuleEditorIssue>,
) {
    val ready: Boolean get() = issues.isEmpty()
}

internal object RuleEditorValidation {
    private val timePattern = Regex("""([0-9]{1,2}):([0-9]{2})""")

    /**
     * Accept H:mm or HH:mm, not lenient rollovers (24:00, 08:60, etc.).
     * Preserve an unchanged pre-existing time with seconds/nanos from an imported rule;
     * newly edited time fields still require minute precision.
     */
    fun parseTime(raw: String, original: LocalTime? = null): LocalTime? {
        if (original != null && raw == original.toString()) return original
        val match = timePattern.matchEntire(raw.trim()) ?: return null
        val hours = match.groupValues[1].toIntOrNull()?.takeIf { it in 0..23 } ?: return null
        val minutes = match.groupValues[2].toIntOrNull()?.takeIf { it in 0..59 } ?: return null
        return LocalTime.of(hours, minutes)
    }

    private fun digitsInRange(text: String, range: IntRange): Int? =
        text.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
            ?.toIntOrNull()?.takeIf { it in range }

    fun validate(
        label: String,
        action: ScreeningAction,
        target: ScreeningTarget,
        normalizedPattern: String?,
        accountKey: String?,
        scheduleEnabled: Boolean,
        startText: String,
        endText: String,
        days: Set<DayOfWeek>,
        frequencyEnabled: Boolean,
        countText: String,
        minutesText: String,
        originalSchedule: CallSchedule? = null,
    ): ValidatedRuleEditor {
        val issues = linkedSetOf<RuleEditorIssue>()
        if (label.isBlank() || label.trim().length > 80) issues += RuleEditorIssue.NAME
        if (normalizedPattern == null) issues += RuleEditorIssue.PATTERN
        val schedule = if (scheduleEnabled) {
            val start = parseTime(startText, originalSchedule?.start)
            val end = parseTime(endText, originalSchedule?.end)
            if (start == null) issues += RuleEditorIssue.START_TIME
            if (end == null) issues += RuleEditorIssue.END_TIME
            if (days.isEmpty()) issues += RuleEditorIssue.DAYS
            if (start != null && end != null && days.isNotEmpty()) CallSchedule(days, start, end) else null
        } else null
        val frequency = if (frequencyEnabled) {
            val count = digitsInRange(countText, 2..100)
            val minutes = digitsInRange(minutesText, 1..(7 * 24 * 60))
            if (count == null) issues += RuleEditorIssue.FREQUENCY_COUNT
            if (minutes == null) issues += RuleEditorIssue.FREQUENCY_WINDOW
            if (count != null && minutes != null) FrequencyLimit(count, minutes) else null
        } else null
        // Retain the original broad-block restriction. Invalid enabled conditions
        // already prevent saving, so explain their individual errors instead of
        // implying the user deliberately chose an unrestricted block.
        if (target == ScreeningTarget.ANY && action != ScreeningAction.ALLOW &&
            accountKey == null && !scheduleEnabled && !frequencyEnabled) {
            issues += RuleEditorIssue.BROAD_BLOCK
        }
        return ValidatedRuleEditor(schedule, frequency, issues)
    }
}
