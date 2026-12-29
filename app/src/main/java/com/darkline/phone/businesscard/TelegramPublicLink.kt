// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.businesscard

import java.util.Locale

/** Only exact public user paths, no invites, phone links, deep links or network lookup. */
internal object TelegramPublicLink {
    private val handle = Regex("[A-Za-z][A-Za-z0-9_]{3,30}[A-Za-z0-9]")
    private val publicLink = Regex("(?i)(?:https?://)?t\\.me/([A-Za-z][A-Za-z0-9_]{3,30}[A-Za-z0-9])/?")
    private val reserved = setOf(
        "joinchat", "addstickers", "addemoji", "addtheme", "addlist", "setlanguage", "login",
        "confirmphone", "proxy", "socks", "share", "invoice", "boost", "giftcode",
        "resolve", "contact", "nft", "passport", "premium", "stories", "business",
    )

    private fun canonical(rawHandle: String): String? =
        rawHandle.takeIf { handle.matches(it) && it.lowercase(Locale.ROOT) !in reserved }
            ?.let { "https://t.me/$it" }

    /** Generic card link fields must contain the exact Telegram URL, never a bare name. */
    fun link(raw: String): String? =
        publicLink.matchEntire(raw.trim())?.groupValues?.get(1)?.let(::canonical)

    /** A Telegram-labeled field may also contain a bare public handle (optionally @-prefixed). */
    fun explicit(raw: String): String? = link(raw) ?: canonical(raw.trim().removePrefix("@"))

    fun fromCard(explicitField: String, links: List<String>): String? {
        if (explicitField.isNotBlank()) return explicit(explicitField)
        // Ambiguous card links are not a reliable choice of personal contact.
        return links.mapNotNull(::link).distinctBy { it.lowercase(Locale.ROOT) }.singleOrNull()
    }
}
