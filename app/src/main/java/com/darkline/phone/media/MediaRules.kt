package com.darkline.phone.media

import java.util.Locale

internal fun normalizeMediaMatch(value: String?): String? {
    val v = value?.trim()?.removePrefix("sip:")?.removePrefix("sips:")?.removePrefix("tel:") ?: return null
    if (v.length > 160 || v.isBlank()) return null
    if (v.contains('@')) return v.lowercase(Locale.ROOT).takeIf { !it.any(Char::isWhitespace) }
    return buildString {
        v.forEachIndexed { i, char ->
            when {
                char == '+' && i == 0 -> append('+')
                char.isDigit() -> Character.digit(char, 10).takeIf { it >= 0 }?.let { digit -> append(digit) }
                char in " ()-." -> Unit
                else -> return null
            }
        }
    }.takeIf { it.any(Char::isDigit) }
}

internal data class RecordingScope(val all: Boolean, val numbers: Set<String>, val unknown: Boolean, val hidden: Boolean) {
    fun matches(number: String?, isKnownContact: Boolean, isHidden: Boolean): Boolean {
        if (all) return true
        if (isHidden || number.isNullOrBlank()) return hidden
        return normalizeMediaMatch(number)?.let(numbers::contains) == true || (!isKnownContact && unknown)
    }
}

internal fun withinAnsweringHours(day: Int, hour: Int, days: Set<Int>, start: Int, end: Int): Boolean =
    when {
        start == end -> day in days
        start < end -> day in days && hour in start until end
        else -> (day in days && hour >= start) || (if (day == 1) 7 else day - 1) in days && hour < end
    }
