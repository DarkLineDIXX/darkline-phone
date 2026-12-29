// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.quickreply

internal data class ReplyTemplate(val id: String, val body: String, val channels: Set<String> = emptySet())
internal data class ReplyContact(val id: String, val label: String, val address: String?)
internal data class ReplyChoice(val id: String, val text: String)

internal object QuickReplyPolicy {
    const val MAX_COUNT = 8
    const val MAX_LENGTH = 240
    const val MAX_SMS_LENGTH = 600
    const val MAX_CHANNELS = 12
    private val validId = Regex("[A-Za-z0-9_-]{1,80}")
    private val forbidden = setOf('\u061c', '\u200e', '\u200f', '\u202a', '\u202b', '\u202c', '\u202d', '\u202e', '\u2066', '\u2067', '\u2068', '\u2069')
    private fun safeText(value: String): Boolean =
        value.none { (it.isISOControl() && it != '\n') || it in forbidden }

    fun normalize(raw: String): String? {
        val body = raw.replace("\r\n", "\n").replace('\r', '\n').trim()
        return body.takeIf { it.isNotBlank() && it.length <= MAX_LENGTH && safeText(it) }
    }
    fun normalize(template: ReplyTemplate): ReplyTemplate? {
        if (!validId.matches(template.id) || template.channels.size > MAX_CHANNELS ||
            template.channels.any { !validId.matches(it) }) return null
        return normalize(template.body)?.let { ReplyTemplate(template.id, it, template.channels.toSet()) }
    }
    fun normalizeAll(values: List<ReplyTemplate>): List<ReplyTemplate>? {
        if (values.size > MAX_COUNT) return null
        val result = values.map { normalize(it) ?: return null }
        return result.takeIf { it.map { t -> t.id }.distinct().size == it.size &&
            it.map { t -> t.body to t.channels }.distinct().size == it.size }
    }
    fun legacy(id: String, raw: String): ReplyTemplate? = if ("{telegram}" in raw) {
        normalize(ReplyTemplate(id, raw.replace("{telegram}", "").trim(), setOf("telegram")))
    } else normalize(ReplyTemplate(id, raw))

    /** Exact plain SMS preview. Missing selected values make the template unavailable,
     * never silently remove a contact the user chose. */
    fun resolve(template: ReplyTemplate, contacts: List<ReplyContact>): String? {
        val safe = normalize(template) ?: return null
        val byId = contacts.associateBy { it.id }
        val appended = linkedSetOf<String>()
        val lines = mutableListOf(safe.body)
        for (id in safe.channels) {
            val item = byId[id] ?: return null
            val address = item.address?.takeIf { it.isNotBlank() &&
                it.none { char -> char.isWhitespace() || char.isISOControl() } && safeText(it) } ?: return null
            if (item.label.isBlank() || '\n' in item.label || !safeText(item.label)) return null
            if (appended.add(address.lowercase(java.util.Locale.ROOT))) lines += "${item.label} ($address)"
        }
        return lines.joinToString("\n").takeIf { it.length <= MAX_SMS_LENGTH }
    }

    /** Locked: unchanged generic built-in choices only, unless explicitly opted in. */
    fun choices(templates: List<ReplyTemplate>, genericDefaults: List<ReplyTemplate>,
                contacts: List<ReplyContact>, allowPersonalized: Boolean): List<ReplyChoice> {
        val safe = normalizeAll(templates) ?: return emptyList()
        return if (allowPersonalized) safe.mapNotNull {
            resolve(it, contacts)?.let { text -> ReplyChoice(it.id, text) }
        }.distinctBy { it.text }
        else safe.filter { it in genericDefaults && it.channels.isEmpty() }.map { ReplyChoice(it.id, it.body) }
    }
}
