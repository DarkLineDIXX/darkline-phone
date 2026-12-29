// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.media

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class ArchiveGroupingPolicyTest {
    private fun item(id: String, time: String, listened: Boolean = false, favorite: Boolean = false) =
        RecordingEntry(id, "Sample $id", Instant.parse(time).toEpochMilli(), 3700, "answering", "audio/wav", 30, favorite, listened)

    @Test fun groupsRetainDateOrderAndFilter() {
        val rows = listOf(item("old", "2026-12-28T20:00:00Z", listened = true),
            item("new", "2026-12-29T10:00:00Z", favorite = true),
            item("middle", "2026-12-29T06:00:00Z"))
        val ordered = ArchiveGroupingPolicy.filtered(rows, "", false, false, true)
        assertEquals(listOf("new","middle","old"), ordered.map { it.id })
        val days = ArchiveGroupingPolicy.grouped(ordered, ZoneId.of("UTC"))
        assertEquals(listOf("2026-12-29","2026-12-28"), days.map { it.date.toString() })
        assertEquals(listOf("new","middle"), days.first().entries.map { it.id })
        assertEquals(listOf("new","middle"), ArchiveGroupingPolicy.filtered(rows,"",false,true,true).map { it.id })
        assertEquals(listOf("new"), ArchiveGroupingPolicy.filtered(rows,"sample",true,false,true).map { it.id })
        assertEquals(listOf("old","middle","new"), ArchiveGroupingPolicy.filtered(rows,"",false,false,false).map { it.id })
        assertEquals(3, rows.size)
    }
}
