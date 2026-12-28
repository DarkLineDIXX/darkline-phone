// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import java.io.Writer

/** vCard 3.0 phone-only export; caller must explicitly obtain an output document.
 * Names are escaped to prevent line/property injection; no account, email, or
 * address data is requested from the provider. */
internal fun writePhoneVcards(rows: List<ContactNumber>, output: Writer): Int {
    fun safeValue(text: String) = buildString {
        for (ch in text) when (ch) {
            '\\' -> append("\\\\")
            ';' -> append("\\;")
            ',' -> append("\\,")
            '\n' -> append("\\n")
            '\r' -> Unit
            else -> if (!ch.isISOControl()) append(ch)
        }
    }
    fun line(content: String) {
        var offset = 0
        var bytes = 0
        while (offset < content.length) {
            val cp = content.codePointAt(offset)
            val chars = String(Character.toChars(cp))
            val size = chars.toByteArray(Charsets.UTF_8).size
            if (bytes + size > 75) {
                output.write("\r\n ")
                bytes = 1
            }
            output.write(chars)
            offset += Character.charCount(cp)
            bytes += size
        }
        output.write("\r\n")
    }
    var count = 0
    for (sameContact in rows.groupBy { it.contactId }.values) {
        val numbers = sameContact.mapNotNull { dialString(it.number) }.distinct()
        if (numbers.isEmpty()) continue
        val name = safeValue(sameContact.first().name)
        line("BEGIN:VCARD")
        line("VERSION:3.0")
        line("FN:$name")
        // Only the provider's display name is known. Do not invent a surname.
        line("N:;$name;;;")
        numbers.forEach { line("TEL;TYPE=VOICE:$it") }
        line("END:VCARD")
        count++
    }
    return count
}
