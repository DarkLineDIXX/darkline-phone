// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.businesscard

import com.darkline.phone.R
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

internal enum class CardField(val label: Int, val property: String, val maxLength: Int = 160) {
    NAME(R.string.business_card_name, "FN"),
    COMPANY(R.string.business_card_company, "ORG"),
    TITLE(R.string.business_card_job, "TITLE"),
    PHONE(R.string.business_card_phone, "TEL;TYPE=CELL", 64),
    PHONE2(R.string.business_card_phone2, "TEL;TYPE=WORK", 64),
    EMAIL(R.string.business_card_email, "EMAIL;TYPE=INTERNET"),
    EMAIL2(R.string.business_card_email2, "EMAIL;TYPE=WORK,INTERNET"),
    LINK(R.string.business_card_link, "URL", 300),
    LINK2(R.string.business_card_link2, "URL", 300),
    ADDRESS(R.string.business_card_address, "ADR", 300),
    NOTE(R.string.business_card_note, "NOTE", 400)
}

internal object BusinessCard {
    const val MAX_BYTES = 2048
    fun selected(values: Map<CardField, String>, fields: Set<CardField>): Map<CardField, String> =
        CardField.entries.mapNotNull { field ->
            values[field]?.take(field.maxLength)?.replace("\r\n", "\n")?.replace('\r', '\n')
                ?.filter { it == '\n' || !it.isISOControl() }?.trim()?.takeIf { field in fields && it.isNotBlank() }?.let { field to it }
        }.toMap()

    fun vcard(values: Map<CardField, String>): String {
        require(values.isNotEmpty())
        val safe = values.mapValues { (field, value) -> value.take(field.maxLength) }
        val name = safe[CardField.NAME]?.takeIf { it.isNotBlank() } ?: "DarkLine contact"
        val lines = mutableListOf("BEGIN:VCARD", "VERSION:3.0", "FN:${escape(name)}", "N:${escape(name)};;;;")
        CardField.entries.filter { it != CardField.NAME }.forEach { field ->
            safe[field]?.takeIf { it.isNotBlank() }?.let { value ->
                val escaped = escape(value)
                lines += if (field == CardField.ADDRESS) "ADR:;;$escaped;;;;" else "${field.property}:$escaped"
            }
        }
        lines += "END:VCARD"
        return lines.joinToString("\r\n", postfix = "\r\n") { fold(it) }
            .also { require(it.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) }
    }

    private fun escape(value: String): String = value.replace("\r\n", "\n").replace('\r', '\n')
        .filter { it == '\n' || !it.isISOControl() }
        .replace("\\", "\\\\").replace("\n", "\\n").replace(";", "\\;").replace(",", "\\,")

    // Fold at UTF-8 octet boundaries, not UTF-16 units; continuation space counts.
    private fun fold(line: String): String = buildString {
        var index = 0
        var bytes = 0
        while (index < line.length) {
            val cp = line.codePointAt(index)
            val part = String(Character.toChars(cp))
            val count = part.toByteArray(Charsets.UTF_8).size
            if (bytes + count > 75) {
                append("\r\n ")
                bytes = 1
            }
            append(part)
            bytes += count
            index += Character.charCount(cp)
        }
    }

    fun qr(vcard: String) = QRCodeWriter().encode(
        vcard, BarcodeFormat.QR_CODE, 640, 640, mapOf(EncodeHintType.CHARACTER_SET to "UTF-8", EncodeHintType.MARGIN to 4)
    )

    fun validReceived(value: String): Boolean {
        if (value.toByteArray(Charsets.UTF_8).size > MAX_BYTES ||
            !value.startsWith("BEGIN:VCARD\r\nVERSION:3.0\r\n") ||
            !value.endsWith("\r\nEND:VCARD\r\n") ||
            value.count { it == '\n' } > 100 ||
            value.any { it.isISOControl() && it != '\r' && it != '\n' }) return false
        val lines = value.replace("\r\n ", "").removeSuffix("\r\n").split("\r\n")
        if (lines.any { '\n' in it || '\r' in it }) return false
        val allowed = CardField.entries.map { it.property }.toSet() + "N"
        val properties = lines.drop(2).dropLast(1)
        if (properties.any { ':' !in it || it.substringBefore(':') !in allowed }) return false
        return properties.count { it.startsWith("FN:") } == 1 && properties.count { it.startsWith("N:") } == 1
    }
}
