// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class HistoryDayGroupingTest {
    private val zone = ZoneId.of("Asia/Tashkent")
    private fun event(id: Long, number: String?, at: String, kind: CallKind = CallKind.Incoming) =
        HistoryEvent(id, number, null, null, LocalDateTime.parse(at).atZone(zone).toInstant().toEpochMilli(),
            0, kind, null, "UZ", false)

    @Test fun midnightSeparatesSameNumberAndSortsExactEvents() {
        val number = "+12025550190"
        val older = event(1, number, "2026-12-31T23:59:59")
        val first = event(2, number, "2027-01-01T00:00:01")
        val second = event(3, number, "2027-01-01T00:05:00")
        val result = groupHistoryByDay(listOf(first, older, second), "", null, "UZ", emptyMap(), zone = zone)
        assertEquals(listOf(LocalDate.parse("2027-01-01"), LocalDate.parse("2026-12-31")), result.map { it.day })
        assertEquals(listOf(3L, 2L), result[0].groups.single().entries.map { it.id })
        assertEquals(1L, result[1].groups.single().latest.id)
    }

    @Test fun hiddenCallsRemainSeparateAndEmptyFilteredDaysAreOmitted() {
        val rows = listOf(
            event(1, null, "2026-12-28T10:00:00", CallKind.Missed),
            event(2, null, "2026-12-28T10:01:00", CallKind.Missed),
            event(3, "+12025550190", "2026-12-27T20:00:00", CallKind.Outgoing),
        )
        val missed = groupHistoryByDay(rows, "", CallKind.Missed, "UZ", emptyMap(), zone = zone)
        assertEquals(1, missed.size)
        assertEquals(listOf("hidden:2", "hidden:1"), missed.single().groups.map { it.key })
        val found = groupHistoryByDay(rows, "2025550190", null, "US", emptyMap(), zone = zone)
        assertEquals(1, found.size)
        assertEquals(3L, found.single().groups.single().latest.id)
    }
}
