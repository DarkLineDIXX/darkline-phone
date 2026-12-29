// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import com.darkline.phone.screening.CallerLabelIndex

import com.google.i18n.phonenumbers.PhoneNumberUtil
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

internal enum class CallKind { Incoming, Outgoing, Missed, Rejected, Blocked, Voicemail, Other }

internal data class HistoryEvent(
    val id: Long,
    val number: String?,
    val formatted: String?,
    val cachedName: String?,
    val timestamp: Long,
    val durationSeconds: Long,
    val kind: CallKind,
    val accountId: String?,
    val regionIso: String?,
    val video: Boolean,
)

internal data class HistoryBreakdown(
    val kind: CallKind,
    val accountId: String?,
    val count: Int,
)

internal data class HistoryGroup(
    val key: String,
    val entries: List<HistoryEvent>,
) {
    val latest: HistoryEvent get() = entries.first()
    /** The latest direction must not silently hide missed or blocked calls in a collapsed group. */
    val breakdown: List<HistoryBreakdown> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        entries.groupingBy { it.kind to it.accountId }.eachCount().map { (pair, count) ->
            HistoryBreakdown(pair.first, pair.second, count)
        }
    }
}

internal data class ContactNumber(
    val id: Long,
    val contactId: Long,
    val lookupKey: String?,
    val name: String,
    val number: String,
    val normalized: String?,
    val starred: Boolean,
    val type: Int? = null,
    val label: String? = null,
    val photoUri: String? = null,
    val accountName: String? = null,
    val accountType: String? = null,
)

/** Accept formatted telephone digits and USSD symbols, not URLs or post-dial instructions. */
internal fun dialString(value: String): String? {
    val out = StringBuilder()
    for (c in value.trim()) {
        val digit = Character.digit(c, 10)
        when {
            digit >= 0 -> out.append(digit)
            c == '*' || c == '#' || (c == '+' && out.isEmpty()) -> out.append(c)
            c.isWhitespace() || c in "()-." || c == '\u200e' || c == '\u200f' ||
                c in '\u2066'..'\u2069' -> Unit
            else -> return null
        }
        if (out.length > 64) return null
    }
    return out.toString().takeIf { s ->
        s.any(Char::isDigit) && (!s.startsWith('+') || s.drop(1).all(Char::isDigit))
    }
}

internal fun compactDigits(text: String): String =
    text.mapNotNull { Character.digit(it, 10).takeIf { d -> d >= 0 } }.joinToString("")

private val phoneUtil by lazy { PhoneNumberUtil.getInstance() }
private val combiningMarks = Regex("\\p{M}+")
private val nameWhitespace = Regex("\\s+")

/** Durable identity is allowed only for a fully qualified, validated E.164 destination.
 * Raw regional/service strings can be dialed but must never bind a saved SIM preference. */
internal fun strictCanonicalNumber(value: String?, region: String?): String? {
    val clean = value?.let(::dialString) ?: return null
    if (clean.any { it == '*' || it == '#' } || (!clean.startsWith('+') && region.isNullOrBlank())) return null
    return runCatching {
        val parsed = phoneUtil.parse(clean, region ?: "ZZ")
        if (phoneUtil.isValidNumber(parsed)) phoneUtil.format(parsed, PhoneNumberUtil.PhoneNumberFormat.E164) else null
    }.getOrNull()
}

internal fun canonicalNumber(value: String?, region: String?): String? {
    val clean = value?.let(::dialString) ?: return null
    return formatDialString(clean, region, PhoneNumberUtil.PhoneNumberFormat.E164)
}

internal fun displayNumber(value: String, region: String?): String {
    val clean = dialString(value) ?: return value
    return formatDialString(
        clean, region,
        if (clean.startsWith('+')) PhoneNumberUtil.PhoneNumberFormat.INTERNATIONAL else PhoneNumberUtil.PhoneNumberFormat.NATIONAL,
    )
}

private fun formatDialString(clean: String, region: String?, format: PhoneNumberUtil.PhoneNumberFormat): String {
    if (('*' in clean) || ('#' in clean) || (!clean.startsWith('+') && region.isNullOrBlank())) return clean
    return runCatching {
        val parsed = phoneUtil.parse(clean, region ?: "ZZ")
        if (phoneUtil.isPossibleNumber(parsed)) phoneUtil.format(parsed, format) else clean
    }.getOrDefault(clean)
}

internal fun foldSearch(text: String): String = Normalizer
    .normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
    .replace(combiningMarks, "")
    .trim()

private val t9Alpha = listOf("abcабвг", "defдежз", "ghiийкл", "jklмноп", "mnoрсту", "pqrsфхцч", "tuvшщъы", "wxyzьэюя")

internal fun t9Digits(name: String): String = buildString {
    for (c in foldSearch(name)) {
        val group = t9Alpha.indexOfFirst { c in it }
        val digit = Character.digit(c, 10)
        when {
            group >= 0 -> append(group + 2)
            digit >= 0 -> append(digit)
        }
    }
}

/** Search actual dial destinations, preserving +, * and # instead of discarding them.
 * An international prefix matches international numbers, never an unrelated local suffix. */
private fun phoneMatchRank(forms: List<String>, digits: String?): Int? {
    if (digits == null) return null
    val explicit = digits.startsWith('+') || '*' in digits || '#' in digits
    val eligible = if (explicit) forms.filter { f ->
        if (digits.startsWith('+')) f.startsWith('+') else '*' in f || '#' in f
    } else forms.filter { '*' !in it && '#' !in it }
    return when {
        digits in eligible -> 0
        eligible.any { it.startsWith(digits) } -> 1
        !explicit && eligible.any { it.contains(digits) } -> 3
        else -> null
    }
}

/** A malformed provider-normalized value must not turn a valid phone row into an empty target. */
internal fun ContactNumber.suggestedDialString(): String? {
    val raw = dialString(number)
    // Do not let a ContactsProvider normalization strip service-code signs or silently
    // add them to a normal phone number. The visible service string is authoritative.
    if (raw != null && ('*' in raw || '#' in raw)) return raw
    val normalizedDial = normalized?.let(::dialString)?.takeUnless { '*' in it || '#' in it }
    return normalizedDial ?: raw
}

/** Build once per contact-provider refresh; keypad keystrokes only scan precomputed fields.
 * Rank exact/prefix phone hits before T9 and substrings. Deduplicate equivalent rows of the
 * same contact without hiding valid alternatives belonging to that contact. */
internal class ContactSearchIndex(rows: List<ContactNumber>, region: String?) {
    private data class Entry(
        val row: ContactNumber,
        val destination: String?,
        val canonical: String?,
        val numberForms: List<String>,
        val foldedName: String,
        val t9Name: String,
        val t9Words: List<String>,
    ) {
        fun rank(query: String, digits: String?): Int? {
            if (query.isEmpty()) return 0
            val explicit = query.any { it == '+' || it == '*' || it == '#' }
            val byNumber = phoneMatchRank(numberForms, digits)
            if (explicit) return byNumber
            if (foldedName == query) return minOf(byNumber ?: 2, 2)
            if (foldedName.startsWith(query)) return minOf(byNumber ?: 2, 2)
            if (foldedName.contains(query)) return minOf(byNumber ?: 3, 3)
            val t9 = digits?.takeIf { it.all(Char::isDigit) }?.let { input ->
                if (t9Name.startsWith(input) || t9Words.any { it.startsWith(input) }) 2 else null
            }
            return listOfNotNull(byNumber, t9).minOrNull()
        }
    }
    private val entries = rows.map { row ->
        val target = row.suggestedDialString()
        val canonical = canonicalNumber(target, region)
        // A provider can return both a national-format raw number and its E.164 form.
        val forms = listOfNotNull(dialString(row.number), target, canonical).distinct()
        Entry(row, target, canonical, forms, foldSearch(row.name), t9Digits(row.name),
            row.name.split(nameWhitespace).map(::t9Digits))
    }

    fun search(query: String, limit: Int = Int.MAX_VALUE, suggestionsOnly: Boolean = false): List<ContactNumber> {
        if (limit <= 0 || (suggestionsOnly && query.isBlank())) return emptyList()
        val folded = foldSearch(query)
        val normalizedQuery = dialString(folded)
        val eligible = entries.asSequence().filter { !suggestionsOnly || it.destination != null }
        // Every rank is in 0..3. Stable buckets avoid sorting all 10k matches on each
        // keystroke. Within each rank keep the provider's order, favorites first.
        val ranked = if (folded.isEmpty()) eligible else {
            val buckets = Array(8) { ArrayList<Entry>() }
            for (entry in eligible) {
                val rank = entry.rank(folded, normalizedQuery) ?: continue
                buckets[rank * 2 + if (entry.row.starred) 0 else 1].add(entry)
            }
            buckets.asSequence().flatMap { it.asSequence() }
        }
        return ranked
            .distinctBy { it.row.contactId to (it.canonical ?: it.destination ?: "row:${it.row.id}") }
            .take(limit)
            .map { it.row }
            .toList()
    }
}

/** Immutable derived snapshot; build once on a worker thread. An ambiguous shared number
 * must not choose a random person's display name or saved line. */
internal class ContactDirectoryIndex internal constructor(
    val searchIndex: ContactSearchIndex,
    val contactByNumber: Map<String, ContactNumber>,
    private val stableLookupByNumber: Map<String, String>,
) {
    fun uniqueLookupKey(raw: String, region: String?): String? =
        strictCanonicalNumber(raw, region)?.let(stableLookupByNumber::get)

    fun resolveFavorite(ref: FavoriteContact): ContactNumber? =
        contactByNumber[ref.canonical]?.takeIf { stableLookupByNumber[ref.canonical] == ref.lookupKey &&
            it.lookupKey == ref.lookupKey }
}

internal fun buildContactDirectoryIndex(rows: List<ContactNumber>, region: String?): ContactDirectoryIndex {
    val candidates = linkedMapOf<String, ContactNumber>()
    val stable = linkedMapOf<String, Pair<Long, String>>()
    val ambiguous = hashSetOf<String>()
    val unstable = hashSetOf<String>()
    for (row in rows) {
        val target = row.suggestedDialString()
        val displayKey = canonicalNumber(target, region)
        if (displayKey != null && displayKey !in ambiguous) {
            val prior = candidates[displayKey]
            if (prior == null) candidates[displayKey] = row
            else if (prior.contactId != row.contactId) {
                ambiguous.add(displayKey)
                candidates.remove(displayKey)
            }
        }
        val durable = strictCanonicalNumber(target, region) ?: continue
        val lookup = row.lookupKey?.takeIf { it.isNotBlank() && it.length <= 512 }
        if (lookup == null) {
            unstable.add(durable)
            stable.remove(durable)
        } else if (durable !in unstable) {
            val prior = stable[durable]
            if (prior == null) stable[durable] = row.contactId to lookup
            else if (prior != (row.contactId to lookup)) {
                unstable.add(durable)
                stable.remove(durable)
            }
        }
    }
    // Remove canonical ambiguity even if two provider rows have the same lookup key.
    for (key in ambiguous) stable.remove(key)
    return ContactDirectoryIndex(ContactSearchIndex(rows, region), candidates.toMap(), stable.mapValues { it.value.second })
}

internal fun contactMatches(row: ContactNumber, query: String): Boolean =
    ContactSearchIndex(listOf(row), null).search(query).isNotEmpty()

internal fun groupHistory(
    events: List<HistoryEvent>,
    search: String,
    filter: CallKind?,
    region: String?,
    contactByNumber: Map<String, ContactNumber>,
    localLabels: Map<String, String> = emptyMap(),
): List<HistoryGroup> {
    val searchFolded = foldSearch(search)
    val searchNumber = dialString(searchFolded)
    val explicitNumber = searchFolded.any { it == '+' || it == '*' || it == '#' }
    val labelIndex = CallerLabelIndex(localLabels)
    val groups = linkedMapOf<Pair<String, Boolean>, MutableList<HistoryEvent>>()
    for (event in events) {
        if (filter != null && event.kind != filter) continue
        val normalized = canonicalNumber(event.number, event.regionIso?.uppercase(Locale.ROOT) ?: region)
        val name = normalized?.let(contactByNumber::get)?.name ?: labelIndex.lookup(normalized) ?: event.cachedName.orEmpty()
        if (searchFolded.isNotEmpty() &&
            (explicitNumber || !foldSearch(name).contains(searchFolded)) &&
            phoneMatchRank(listOfNotNull(event.number?.let(::dialString), normalized), searchNumber) == null
        ) continue
        // Hidden/unknown callers cannot be identified as one single caller.
        val key = when {
            normalized == null -> "hidden:${event.id}"
            strictCanonicalNumber(event.number, event.regionIso?.uppercase(Locale.ROOT) ?: region) != null -> normalized
            // Avoid merging an ambiguous unqualified number from different regions.
            else -> {
                val knownRegion = event.regionIso?.uppercase(Locale.ROOT) ?: region?.uppercase(Locale.ROOT)
                if (knownRegion == null) "raw:${event.id}" else "raw:$knownRegion:$normalized"
            }
        }
        groups.getOrPut(key to (event.kind == CallKind.Blocked)) { mutableListOf() }.add(event)
    }
    return groups.map { (key, rows) -> HistoryGroup(key.first, rows) }
}

/** Calendar-day sections preserve chronological order and never merge calls across midnight. */
internal data class HistoryDay(val day: LocalDate, val groups: List<HistoryGroup>)

internal fun groupHistoryByDay(
    events: List<HistoryEvent>,
    search: String,
    filter: CallKind?,
    region: String?,
    contactByNumber: Map<String, ContactNumber>,
    localLabels: Map<String, String> = emptyMap(),
    zone: ZoneId = ZoneId.systemDefault(),
): List<HistoryDay> = events
    .sortedWith(compareByDescending<HistoryEvent> { it.timestamp }.thenByDescending { it.id })
    .groupBy { Instant.ofEpochMilli(it.timestamp).atZone(zone).toLocalDate() }
    .mapNotNull { (day, rows) ->
        val groups = groupHistory(rows, search, filter, region, contactByNumber, localLabels)
        groups.takeIf { it.isNotEmpty() }?.let { HistoryDay(day, it) }
    }

/** Date bounds are inclusive in the selected local zone. Null account filter means all;
 * an explicit set containing null selects rows whose line was not reported by Telecom. */
internal data class HistoryFilter(
    val kinds: Set<CallKind>? = null,
    val accountIds: Set<String?>? = null,
    val fromDay: LocalDate? = null,
    val throughDay: LocalDate? = null,
) {
    init { require(fromDay == null || throughDay == null || !throughDay.isBefore(fromDay)) }
}

internal fun filterHistory(events: List<HistoryEvent>, filter: HistoryFilter,
    zone: ZoneId = ZoneId.systemDefault()): List<HistoryEvent> {
    val from = filter.fromDay?.atStartOfDay(zone)?.toInstant()?.toEpochMilli()
    val end = filter.throughDay?.plusDays(1)?.atStartOfDay(zone)?.toInstant()?.toEpochMilli()
    return events.filter { row ->
        (filter.kinds == null || row.kind in filter.kinds) &&
            (filter.accountIds == null || row.accountId in filter.accountIds) &&
            (from == null || row.timestamp >= from) &&
            (end == null || row.timestamp < end)
    }
}

/** Local CallLog only: not a claim the provider reports every call, and no audit double-count. */
internal data class HistoryStats(
    val count: Int,
    val countsByKind: Map<CallKind, Int>,
    val countsByLine: Map<String?, Int>,
    val positiveDurationCalls: Int,
    val totalConnectedSeconds: Long,
    val averageConnectedSeconds: Double?,
)

internal fun historyStats(events: List<HistoryEvent>): HistoryStats {
    var count = 0
    var seconds = 0L
    for (row in events) {
        if (row.kind in setOf(CallKind.Incoming, CallKind.Outgoing) && row.durationSeconds > 0) {
            count++
            // A corrupt provider row must not wrap the total into negative duration.
            seconds = if (Long.MAX_VALUE - seconds < row.durationSeconds) Long.MAX_VALUE
                else seconds + row.durationSeconds
        }
    }
    return HistoryStats(events.size, events.groupingBy { it.kind }.eachCount(),
        events.groupingBy { it.accountId }.eachCount(), count, seconds,
        if (count == 0) null else seconds.toDouble() / count)
}

internal fun csvField(value: String): String {
    // A text cell must not turn untrusted provider text into a spreadsheet formula.
    val safe = if (value.dropWhile(Char::isWhitespace).firstOrNull() in setOf('=', '+', '-', '@')) "'$value" else value
    return "\"" + safe.replace("\"", "\"\"") + "\""
}

/** A local presentation key only; never stores a raw number or affects actual screening. */
internal fun blockedNumberKey(event:HistoryEvent,region:String?):String? = if(event.kind!=CallKind.Blocked)null else
    run {
        val activeRegion=event.regionIso?.uppercase(Locale.ROOT) ?: region?.uppercase(Locale.ROOT)
        val number=strictCanonicalNumber(event.number,activeRegion)
            ?: canonicalNumber(event.number,activeRegion)?.takeIf { activeRegion!=null }?.let { "$activeRegion:$it" }
        number?.let { localHistoryDigest("blocked-number:"+it) }
    }
internal fun blockedEntryKey(event:HistoryEvent):String =
    localHistoryDigest("blocked-entry:"+event.id+":"+event.timestamp+":"+event.number.orEmpty())
private fun localHistoryDigest(value:String):String =
    java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString(""){ "%02x".format(it) }

internal fun cleanDialAccountLabel(slot:Int?, supplied:String):String {
    val clean=supplied.trim()
    if(slot==null)return clean
    val prefix="SIM "+slot
    val remainder=clean.replace(Regex("^SIM\\s*"+slot+"\\s*[·•:–-]?\\s*",RegexOption.IGNORE_CASE),"").trim()
    return if(remainder.isBlank() || remainder.equals("null",true))prefix else "$prefix · $remainder"
}
