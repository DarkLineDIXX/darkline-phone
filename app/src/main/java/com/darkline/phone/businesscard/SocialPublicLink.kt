// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.businesscard

import java.util.Locale

/** Conservative, offline validation of explicit public-profile input. Never verifies ownership or opens a URL. */
internal object SocialPublicLink {
    val fields = setOf(CardField.TELEGRAM, CardField.WHATSAPP, CardField.INSTAGRAM, CardField.FACEBOOK)

    private val whatsappDigits = Regex("[1-9][0-9]{6,14}")
    private val whatsappUrl = Regex("(?i)(?:https?://)?wa\\.me/([1-9][0-9]{6,14})/?")
    private val whatsappInput = Regex("\\+?[0-9][0-9 ()-]{5,28}")
    private val instaName = Regex("[A-Za-z0-9_][A-Za-z0-9_.]{0,29}")
    private val instaUrl = Regex("(?i)(?:https?://)?(?:www\\.)?instagram\\.com/([A-Za-z0-9_.]{1,30})/?")
    private val instaReserved = setOf("p", "reel", "reels", "stories", "accounts", "direct", "explore", "about", "legal", "developer", "challenge", "oauth", "graphql", "api", "web", "tv")
    private val facebookName = Regex("[A-Za-z0-9][A-Za-z0-9.]{3,48}[A-Za-z0-9]")
    private val facebookUrl = Regex("(?i)(?:https?://)?(?:(?:www|m)\\.)?facebook\\.com/([A-Za-z0-9.]{5,50})/?")
    private val facebookIdUrl = Regex("(?i)(?:https?://)?(?:(?:www|m)\\.)?facebook\\.com/profile\\.php\\?id=([1-9][0-9]{4,19})")
    private val facebookReserved = setOf("login", "logout", "watch", "marketplace", "gaming", "groups", "events", "pages", "share", "sharer", "friends", "help", "settings", "reel", "stories", "photo", "photos", "videos", "permalink", "profile.php", "search", "privacy", "public", "checkpoint", "recover", "dialog", "plugins")

    fun normalize(field: CardField, raw: String): String? = when(field) {
        CardField.TELEGRAM -> TelegramPublicLink.explicit(raw)
        CardField.WHATSAPP -> whatsapp(raw)
        CardField.INSTAGRAM -> instagram(raw)
        CardField.FACEBOOK -> facebook(raw)
        else -> raw
    }

    fun normalizedFields(values: Map<CardField, String>): Map<CardField, String>? =
        values.mapValues { (field, value) ->
            if (field in fields && value.isNotBlank()) normalize(field, value) ?: return null
            else value
        }

    private fun whatsapp(raw: String): String? {
        val input = raw.trim()
        val digits = whatsappUrl.matchEntire(input)?.groupValues?.get(1)
            ?: input.takeIf(whatsappInput::matches)?.filter { it in '0'..'9' }
            ?: return null
        return digits.takeIf(whatsappDigits::matches)?.let { "https://wa.me/$it" }
    }

    private fun instagram(raw: String): String? {
        val input = raw.trim()
        val name = instaUrl.matchEntire(input)?.groupValues?.get(1) ?: input.removePrefix("@")
        return name.takeIf { instaName.matches(it) && !it.endsWith(".") && ".." !in it &&
            it.lowercase(Locale.ROOT) !in instaReserved }?.let { "https://www.instagram.com/$it/" }
    }

    private fun facebook(raw: String): String? {
        val input = raw.trim()
        facebookIdUrl.matchEntire(input)?.groupValues?.get(1)?.let { return "https://www.facebook.com/profile.php?id=$it" }
        val name = facebookUrl.matchEntire(input)?.groupValues?.get(1) ?: input.removePrefix("@")
        return name.takeIf { facebookName.matches(it) && ".." !in it &&
            it.lowercase(Locale.ROOT) !in facebookReserved }?.let { "https://www.facebook.com/$it" }
    }
}
