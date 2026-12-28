// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import java.text.Collator
import java.util.Locale

/** Presentation only: neither contact provider nor raw-contact data is modified. */
internal data class ContactPresentation(
    val contacts: List<ContactNumber>,
    val hiddenIds: Set<Long>,
)

internal fun contactSection(name: String, locale: Locale): String =
    name.trim().firstOrNull()?.takeIf(Char::isLetter)?.uppercase(locale) ?: "#"

internal fun contactPresentation(
    rows: List<ContactNumber>,
    region: String?,
    locale: Locale,
): ContactPresentation {
    val groups = rows.groupBy { it.contactId }
    val representatives = groups.values.map { row -> row.firstOrNull { it.starred } ?: row.first() }
    // Hide only exact, independently identified duplicate *complete* phone sets
    // with the same display name. Never group by name alone or a shared number.
    // Unknown/invalid numbers fail open and remain visible.
    data class Fingerprint(val name: String, val numbers: Set<String>)
    val seen = mutableMapOf<Fingerprint, Long>()
    val hidden = mutableSetOf<Long>()
    for (representative in representatives.sortedWith(compareByDescending<ContactNumber> { it.starred }.thenBy { it.contactId })) {
        val group = groups.getValue(representative.contactId)
        val canonical = group.map { canonicalNumber(it.suggestedDialString(), region) }
        if (canonical.any { it.isNullOrBlank() }) continue
        val name = representative.name.trim().lowercase(locale)
        if (name.isBlank()) continue
        val fingerprint = Fingerprint(name, canonical.filterNotNull().toSet())
        if (seen.putIfAbsent(fingerprint, representative.contactId) != null) hidden += representative.contactId
    }
    val collator = Collator.getInstance(locale)
    val sorted = representatives.sortedWith { left, right ->
        val a = contactSection(left.name, locale)
        val b = contactSection(right.name, locale)
        val sectionOrder = when {
            a == b -> 0
            a == "#" -> 1
            b == "#" -> -1
            else -> collator.compare(a, b)
        }
        if (sectionOrder != 0) sectionOrder
        else collator.compare(left.name, right.name).takeIf { it != 0 } ?: left.contactId.compareTo(right.contactId)
    }
    return ContactPresentation(sorted, hidden)
}
