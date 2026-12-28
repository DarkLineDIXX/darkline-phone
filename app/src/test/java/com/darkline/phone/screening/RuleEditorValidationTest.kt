// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.screening

import org.junit.Assert.*
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalTime

class RuleEditorValidationTest {
    // Reserved fictional NANP numbers; no call or provider access.
    private val syntheticMask = "+1202555****"
    private val exact = "+12025550100"
    private val allDays = DayOfWeek.entries.toSet()

    private fun check(
        name: String = "Synthetic",
        action: ScreeningAction = ScreeningAction.REJECT,
        target: ScreeningTarget = ScreeningTarget.MASK,
        pattern: String = syntheticMask,
        start: String = "8:00",
        end: String = "20:00",
        days: Set<DayOfWeek> = allDays,
        schedule: Boolean = true,
        repeat: Boolean = false,
        count: String = "3",
        minutes: String = "60",
        account: String? = null,
        original: CallSchedule? = null,
    ) = RuleEditorValidation.validate(name, action, target, RuleEngine.normalizePattern(target, pattern),
        account, schedule, start, end, days, repeat, count, minutes, original)

    @Test fun singleDigitHourMakesFourWildcardRuleReadyAndCanonical() {
        val short = check(start = "8:00")
        val long = check(start = "08:00")
        assertTrue(short.ready)
        assertEquals(short, long)
        assertEquals("08:00", short.schedule?.start.toString())
        assertEquals("20:00", short.schedule?.end.toString())
        assertEquals(allDays, short.schedule?.days)
        assertNull(short.frequency)
        assertEquals(syntheticMask, RuleEngine.normalizePattern(ScreeningTarget.MASK, syntheticMask))
        assertTrue(RuleEngine.matchesNumber(ScreeningTarget.MASK, syntheticMask, exact))
        assertFalse(RuleEngine.matchesNumber(ScreeningTarget.MASK, syntheticMask, exact + "0"))
        assertFalse(RuleEngine.matchesNumber(ScreeningTarget.MASK, syntheticMask, exact.dropLast(1)))
    }

    @Test fun timeRejectsOutOfRangeAndMalformedInputWithoutRollover() {
        for (value in listOf("24:00", "8:60", "08:99", "-1:00", "00:60", "8:0", "08:000",
            "8:", ":00", "008:00", "20:00:30", "invalid", "")) {
            assertNull(value, RuleEditorValidation.parseTime(value))
        }
        for ((text, expected) in listOf("0:00" to "00:00", "00:00" to "00:00",
            "9:59" to "09:59", "23:59" to "23:59", " 8:00 " to "08:00")) {
            assertEquals(text, expected, RuleEditorValidation.parseTime(text).toString())
        }
        val invalid = check(start = "24:00", end = "10:90")
        assertEquals(setOf(RuleEditorIssue.START_TIME, RuleEditorIssue.END_TIME), invalid.issues)
        assertFalse(invalid.ready)
    }

    @Test fun missingNameMaskDaysAndRepeatExposeIndependentErrors() {
        val result = check(name = " ", pattern = "+12**", days = emptySet(), repeat = true,
            count = "1", minutes = "10081", end = "bad")
        assertEquals(setOf(RuleEditorIssue.NAME, RuleEditorIssue.PATTERN, RuleEditorIssue.DAYS,
            RuleEditorIssue.FREQUENCY_COUNT, RuleEditorIssue.FREQUENCY_WINDOW, RuleEditorIssue.END_TIME),
            result.issues)
        assertFalse(result.ready)
        assertFalse(check(repeat = true, count = "2a", minutes = "60").ready)
        assertTrue(check(repeat = true, count = "100", minutes = "10080").ready)
        assertTrue(check(schedule = false, repeat = false, start = "bad", count = "bad").ready)
    }

    @Test fun unrestrictedBlockProhibitionAndAllowlistConditionsRemainIntact() {
        val broad = check(target = ScreeningTarget.ANY, pattern = "", schedule = false)
        assertEquals(setOf(RuleEditorIssue.BROAD_BLOCK), broad.issues)
        assertFalse(broad.ready)
        assertTrue(check(target = ScreeningTarget.ANY, pattern = "", action = ScreeningAction.ALLOW,
            schedule = false).ready)
        assertTrue(check(target = ScreeningTarget.ANY, pattern = "", schedule = false,
            repeat = true, count = "2").ready)
        assertTrue(check(target = ScreeningTarget.ANY, pattern = "", schedule = false,
            account = "synthetic-account").ready)
        assertFalse(check(target = ScreeningTarget.ANY, pattern = "", start = "24:00").ready)

        val scheduledAllow = check(action = ScreeningAction.ALLOW)
        val rule = ScreeningRule("synthetic", "Synthetic", ScreeningAction.ALLOW, ScreeningTarget.MASK,
            pattern = syntheticMask, schedule = scheduledAllow.schedule)
        assertFalse(rule.isAllowlist)
        assertTrue(rule.copy(schedule = null).isAllowlist)
    }

    @Test fun untouchedImportedSecondsArePreservedButEditsRequireMinutes() {
        val original = CallSchedule(allDays, LocalTime.of(8, 0, 15, 123_456_789), LocalTime.of(20, 0, 30))
        val preserved = check(start = original.start.toString(), end = original.end.toString(), original = original)
        assertTrue(preserved.ready)
        assertEquals(original, preserved.schedule)
        assertNull(RuleEditorValidation.parseTime("08:00:31", original.start))
        assertEquals(LocalTime.of(8, 0), RuleEditorValidation.parseTime("8:00", original.start))
    }
}
