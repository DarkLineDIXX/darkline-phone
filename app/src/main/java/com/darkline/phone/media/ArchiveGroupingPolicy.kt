// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.media

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Local archive ordering and filters. No mutation, I/O, or fabricated call history. */
internal object ArchiveGroupingPolicy {
    internal data class Day(val date: LocalDate, val entries: List<RecordingEntry>)
    fun filtered(entries: List<RecordingEntry>, query: String, favoritesOnly: Boolean,
                 unreadOnly: Boolean, newestFirst: Boolean): List<RecordingEntry> {
        val matches = entries.filter { it.displayName.contains(query, ignoreCase = true) &&
            (!favoritesOnly || it.favorite) && (!unreadOnly || !it.listened) }
        return if (newestFirst) matches.sortedWith(compareByDescending<RecordingEntry> { it.recordedAt }.thenBy { it.id })
            else matches.sortedWith(compareBy<RecordingEntry> { it.recordedAt }.thenBy { it.id })
    }
    fun grouped(ordered: List<RecordingEntry>, zone: ZoneId): List<Day> =
        ordered.groupBy { Instant.ofEpochMilli(it.recordedAt).atZone(zone).toLocalDate() }
            .map { (day, entries) -> Day(day, entries) }
}
