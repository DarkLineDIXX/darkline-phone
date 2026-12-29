// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class Directory12PolicyTest {
    private val zone = ZoneId.of("Asia/Tashkent")
    private val number = "+12025550123"
    private val alternate = "+12025550124"

    private fun contact(id: Long, person: Long, key: String?, number: String, name: String = "Synthetic",
        starred: Boolean = false) = ContactNumber(id, person, key, name, number, null, starred)

    private fun event(id: Long, number: String?, time: String, kind: CallKind,
        account: String? = null, seconds: Long = 0, region: String? = "UZ") =
        HistoryEvent(id, number, null, null, LocalDateTime.parse(time).atZone(zone).toInstant().toEpochMilli(),
            seconds, kind, account, region, false)

    @Test fun exactSharedNumbersNeverSelectArbitraryPersonOrFavorite() {
        val rows = listOf(contact(1, 1, "one", number), contact(2, 2, "two", number),
            contact(3, 1, "one", alternate))
        val index = buildContactDirectoryIndex(rows, "US")
        assertNull(index.contactByNumber[number])
        assertNull(index.uniqueLookupKey(number, "US"))
        assertNull(index.resolveFavorite(FavoriteContact("one", number)))
        assertEquals("one", index.uniqueLookupKey(alternate, "US"))
        assertEquals(3L, index.resolveFavorite(FavoriteContact("one", alternate))?.id)
        assertNull(index.resolveFavorite(FavoriteContact("old-key", alternate)))
        assertNull(index.uniqueLookupKey("*123#", "US"))
    }

    @Test fun exactAndPrefixRankAheadOfTextAndT9ButKeepDifferentPeople() {
        val rows = listOf(
            contact(1, 1, "one", number, "Alice", starred = true),
            contact(2, 2, "two", number, "Bob"),
            contact(3, 1, "one", "(202) 555-0123", "Alice"),
            contact(4, 3, "three", alternate, "Алиса"),
        )
        val index = ContactSearchIndex(rows, "US")
        assertEquals(listOf(1L, 2L), index.search(number).map { it.id })
        assertEquals(listOf(1L, 2L, 4L), index.search("+1202555012").map { it.id })
        assertEquals(listOf(1L), index.search(number, limit = 1).map { it.id })
        assertTrue(index.search("Алиса").any { it.id == 4L })
        assertTrue(index.search(t9Digits("Alice")).any { it.id == 1L })
    }

    @Test fun groupsShowMissedAndOtherLineEvenWhenLatestIsOutgoing() {
        val rows = listOf(
            event(1, number, "2026-12-29T10:00:00", CallKind.Missed, "opaque-line-a"),
            event(2, number, "2026-12-29T10:10:00", CallKind.Outgoing, "opaque-line-b", 15),
            event(3, number, "2026-12-29T10:20:00", CallKind.Outgoing, "opaque-line-b", 20),
        )
        val group = groupHistoryByDay(rows, "", null, "US", emptyMap(), zone = zone).single().groups.single()
        assertEquals(CallKind.Outgoing, group.latest.kind)
        assertTrue(group.breakdown.contains(HistoryBreakdown(CallKind.Missed, "opaque-line-a", 1)))
        assertTrue(group.breakdown.contains(HistoryBreakdown(CallKind.Outgoing, "opaque-line-b", 2)))
    }

    @Test fun localDateRangeUnknownLineAndConnectedStatsAreExplicit() {
        val rows = listOf(
            event(1, number, "2026-12-28T23:59:59", CallKind.Outgoing, null, 100),
            event(2, number, "2026-12-29T00:00:00", CallKind.Incoming, null, 60),
            event(3, number, "2026-12-29T12:00:00", CallKind.Missed, null, 90),
            event(4, number, "2026-12-29T23:59:59", CallKind.Outgoing, "a", 10),
            event(5, number, "2026-12-30T00:00:00", CallKind.Outgoing, null, 30),
        )
        val day = LocalDate.parse("2026-12-29")
        val filtered = filterHistory(rows, HistoryFilter(accountIds = setOf(null),
            fromDay = day, throughDay = day), zone)
        assertEquals(listOf(2L, 3L), filtered.map { it.id })
        val stats = historyStats(filtered)
        assertEquals(2, stats.count)
        assertEquals(1, stats.countsByKind[CallKind.Missed])
        assertEquals(2, stats.countsByLine[null])
        assertEquals(1, stats.positiveDurationCalls)
        assertEquals(60L, stats.totalConnectedSeconds)
        assertEquals(60.0, requireNotNull(stats.averageConnectedSeconds), 0.001)
    }

    @Test fun ambiguousRegionalRawAndHiddenCallsDoNotMerge() {
        val raw = listOf(
            event(1, "123", "2026-12-29T10:00:00", CallKind.Incoming, region = "US"),
            event(2, "123", "2026-12-29T10:01:00", CallKind.Incoming, region = "UZ"),
            event(3, null, "2026-12-29T10:02:00", CallKind.Blocked),
            event(4, null, "2026-12-29T10:03:00", CallKind.Blocked),
        )
        val groups = groupHistoryByDay(raw, "", null, "US", emptyMap(), zone = zone).single().groups
        assertEquals(4, groups.size)
        assertTrue(groups.any { it.key == "hidden:3" })
    }

    @Test fun exportUsesOnlySelectedFieldsAndNeverEmitsHiddenRegionOrOpaqueLine() {
        val hidden = event(5, null, "2026-12-29T10:00:00", CallKind.Blocked, "opaque-secret", region = "UZ")
        val preview = historyExportPreview(listOf(hidden), setOf(HistoryExportField.DIRECTION, HistoryExportField.NUMBER))
        assertEquals(1, preview.rowCount)
        assertEquals(listOf(HistoryExportField.NUMBER, HistoryExportField.DIRECTION), preview.fields)
        assertNull(HistoryExportField.NUMBER.value(hidden, emptyMap()))
        assertNull(HistoryExportField.REGION.value(hidden, emptyMap()))
        assertNull(HistoryExportField.LINE.value(hidden, emptyMap()))
        assertTrue(csvField("=1+1").startsWith("\"'"))
    }
}
