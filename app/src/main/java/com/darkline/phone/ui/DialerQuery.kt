// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import com.google.i18n.phonenumbers.PhoneNumberUtil
import java.text.Normalizer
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

internal data class HistoryGroup(
    val key: String,
    val entries: List<HistoryEvent>,
) {
    val latest: HistoryEvent get() = entries.first()
}

internal data class ContactNumber(
    val id: Long,
    val contactId: Long,
    val lookupKey: String?,
    val name: String,
    val number: String,
    val normalized: String?,
    val starred: Boolean,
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
    .replace(Regex("\\p{M}+"), "")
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

internal fun contactMatches(row: ContactNumber, query: String): Boolean {
    val search = foldSearch(query)
    if (search.isEmpty()) return true
    if (foldSearch(row.name).contains(search)) return true
    val digits = compactDigits(search)
    if (digits.isEmpty() || search.any(Char::isLetter)) return false
    return compactDigits(row.number).contains(digits) ||
        t9Digits(row.name).startsWith(digits) ||
        row.name.split(Regex("\\s+")).any { t9Digits(it).startsWith(digits) }
}

internal fun groupHistory(
    events: List<HistoryEvent>,
    search: String,
    filter: CallKind?,
    region: String?,
    contactByNumber: Map<String, ContactNumber>,
    localLabels: Map<String, String> = emptyMap(),
): List<HistoryGroup> {
    val searchFolded = foldSearch(search)
    val searchDigits = compactDigits(search)
    val allowDigits = searchDigits.isNotEmpty() && search.none(Char::isLetter)
    val groups = linkedMapOf<String, MutableList<HistoryEvent>>()
    for (event in events) {
        if (filter != null && event.kind != filter) continue
        val normalized = canonicalNumber(event.number, event.regionIso?.uppercase(Locale.ROOT) ?: region)
        val name = normalized?.let(contactByNumber::get)?.name ?: normalized?.let(localLabels::get) ?: event.cachedName.orEmpty()
        if (searchFolded.isNotEmpty() &&
            !foldSearch(name).contains(searchFolded) &&
            !(allowDigits && compactDigits(event.number.orEmpty()).contains(searchDigits))
        ) continue
        // Hidden/unknown callers cannot be identified as one single caller.
        val key = normalized ?: "hidden:${event.id}"
        groups.getOrPut(key) { mutableListOf() }.add(event)
    }
    return groups.map { (key, rows) -> HistoryGroup(key, rows) }
}

internal fun csvField(value: String): String {
    // A text cell must not turn untrusted provider text into a spreadsheet formula.
    val safe = if (value.dropWhile(Char::isWhitespace).firstOrNull() in setOf('=', '+', '-', '@')) "'$value" else value
    return "\"" + safe.replace("\"", "\"\"") + "\""
}
