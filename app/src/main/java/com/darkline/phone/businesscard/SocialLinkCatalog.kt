// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.businesscard

import java.net.URI
import java.util.Locale
import java.util.UUID

internal enum class SocialService(val display: String) {
    TELEGRAM("Telegram"), WHATSAPP("WhatsApp"), INSTAGRAM("Instagram"), FACEBOOK("Facebook"),
    X("X"), LINKEDIN("LinkedIn"), TIKTOK("TikTok"), YOUTUBE("YouTube"), GITHUB("GitHub"), CUSTOM("HTTPS")
}
internal data class SocialProfile(val id: String, val service: SocialService, val name: String, val url: String)

internal object SocialLinkCatalog {
    const val MAX_ENTRIES = 12
    private val identifier = Regex("s_[a-f0-9-]{36}")
    private val controls = setOf('\u061c', '\u200e', '\u200f', '\u202a', '\u202b', '\u202c', '\u202d', '\u202e', '\u2066', '\u2067', '\u2068', '\u2069')
    fun newId(): String = "s_" + UUID.randomUUID().toString()
    private fun plain(value: String) = value.none { it.isISOControl() || it in controls }

    fun normalize(service: SocialService, raw: String): String? = when(service) {
        SocialService.TELEGRAM -> TelegramPublicLink.explicit(raw)
        SocialService.WHATSAPP -> SocialPublicLink.normalize(CardField.WHATSAPP, raw)
        SocialService.INSTAGRAM -> SocialPublicLink.normalize(CardField.INSTAGRAM, raw)
        SocialService.FACEBOOK -> SocialPublicLink.normalize(CardField.FACEBOOK, raw)
        SocialService.X -> named(raw, "(?:x|twitter)\\.com/", "[A-Za-z0-9_]{1,15}", "https://x.com/", setOf("home","intent","search","settings","share","explore","login","i"))
        SocialService.LINKEDIN -> named(raw, "(?:www\\.)?linkedin\\.com/in/", "[A-Za-z0-9][A-Za-z0-9-]{2,99}", "https://www.linkedin.com/in/")
        SocialService.TIKTOK -> named(raw, "(?:www\\.)?tiktok\\.com/@", "[A-Za-z0-9_][A-Za-z0-9_.]{1,23}", "https://www.tiktok.com/@", setOf("explore","discover","login"), trimDot = true)
        SocialService.YOUTUBE -> named(raw, "(?:www\\.)?youtube\\.com/@", "[A-Za-z0-9_][A-Za-z0-9_.-]{2,29}", "https://www.youtube.com/@", trimDot = true)
        SocialService.GITHUB -> named(raw, "github\\.com/", "[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?", "https://github.com/", setOf("settings","login","join","explore","topics","marketplace","features"))
        SocialService.CUSTOM -> https(raw)
    }

    private fun named(raw: String, prefix: String, shape: String, canonicalPrefix: String,
                      reserved: Set<String> = emptySet(), trimDot: Boolean = false): String? {
        val input = raw.trim()
        val name = Regex("(?i)(?:https?://)?$prefix($shape)/?").matchEntire(input)?.groupValues?.get(1)
            ?: input.removePrefix("@")
        return name.takeIf { Regex(shape).matches(it) && it.lowercase(Locale.ROOT) !in reserved &&
            (!trimDot || !it.endsWith(".")) && ".." !in it }?.let { canonicalPrefix + it }
    }

    private fun https(raw: String): String? = runCatching {
        val text = raw.trim()
        require(text.length in 10..300 && plain(text) && text.none { it.isWhitespace() } && '\\' !in text)
        val uri = URI(text)
        val host = requireNotNull(uri.host)
        require(uri.scheme.equals("https", true) && !uri.isOpaque && uri.rawUserInfo == null &&
            uri.port in setOf(-1,443) && host.contains('.') && host.length <= 253 &&
            host.split('.').all { Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?").matches(it) } &&
            host.substringAfterLast('.').any { it.isLetter() })
        uri.toASCIIString()
    }.getOrNull()

    fun normalize(profile: SocialProfile): SocialProfile? {
        val name = profile.name.trim()
        val url = normalize(profile.service, profile.url) ?: return null
        if (!identifier.matches(profile.id) || name.length !in 1..40 || !plain(name) ||
            name.contains('\n') || url.length > 300) return null
        return profile.copy(name = name, url = url)
    }

    fun normalizeAll(values: List<SocialProfile>): List<SocialProfile>? {
        if (values.size > MAX_ENTRIES) return null
        val list = values.map { normalize(it) ?: return null }
        return list.takeIf { it.map { p -> p.id }.distinct().size == it.size && it.map { p -> p.url }.distinct().size == it.size }
    }
}
