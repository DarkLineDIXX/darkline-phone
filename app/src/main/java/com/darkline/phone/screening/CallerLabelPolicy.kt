// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.screening

/** User-authored local labels only. This policy never identifies an organization. */
internal object CallerLabelPolicy {
    /** Exactly the canonical numeric key format already accepted by 1.0. */
    fun isExactKey(key: String): Boolean =
        RuleEngine.compactNumber(key) == key && key.count(Char::isDigit) >= 7

    /**
     * Masks are international, exact-width and deliberately limited: at least the
     * first three positions and seven positions overall must be literal digits.
     * Each * or ? represents one digit only, never an arbitrary suffix.
     */
    fun normalizeMask(raw: String): String? = RuleEngine.normalizePattern(ScreeningTarget.MASK, raw)?.takeIf {
        it.startsWith("+") && it.length > 3 && it[1] in '1'..'9' &&
            it.substring(1, 4).all { c -> c in '0'..'9' } && it.count(Char::isDigit) >= 7
    }

    fun isMaskKey(key: String): Boolean = '*' in key && normalizeMask(key) == key
    fun validKey(key: String): Boolean = isExactKey(key) || isMaskKey(key)
    fun validLabel(label: String): Boolean = label.isNotBlank() && label.length <= 80

    /** Leave existing exact-number platform normalization unchanged. Never infer a country for masks. */
    fun canonicalKey(raw: String, normalizeExact: (String) -> String?): String? =
        if (raw.any { it == '*' || it == '?' }) normalizeMask(raw)
        else normalizeExact(raw)?.takeIf(::isExactKey)
}

/**
 * Immutable local lookup index. Exact numbers always win. Overlapping masks
 * are sorted by literal digit count descending, then canonical key ascending
 * (independent of map/backup insertion order). Hidden/noncanonical numbers
 * never match; contact-name precedence is kept in the existing callers.
 */
internal class CallerLabelIndex(labels: Map<String, String>) {
    private val exact = labels.filter { (key, value) ->
        CallerLabelPolicy.isExactKey(key) && CallerLabelPolicy.validLabel(value)
    }
    private val masksByLength = labels.entries.asSequence()
        .filter { CallerLabelPolicy.isMaskKey(it.key) && CallerLabelPolicy.validLabel(it.value) }
        .map { it.key to it.value }
        .sortedWith(compareByDescending<Pair<String, String>> { it.first.count(Char::isDigit) }.thenBy { it.first })
        .groupBy { it.first.length }

    fun lookup(number: String?): String? {
        if (number == null || !CallerLabelPolicy.isExactKey(number)) return null
        exact[number]?.let { return it }
        return masksByLength[number.length]?.firstOrNull { (mask, _) ->
            mask.indices.all { i -> mask[i] == number[i] || mask[i] == '*' && number[i] in '0'..'9' }
        }?.second
    }
}
