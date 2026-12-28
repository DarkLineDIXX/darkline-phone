// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.integrations

import com.google.i18n.phonenumbers.PhoneNumberUtil
import java.util.Locale

internal enum class CallProvider { WhatsApp, Telegram, Meet }
internal enum class ProviderCallKind { NativeCall, OpenChat, OpenApp, Unavailable }

internal object ProviderCallPolicy {
    private val phone = PhoneNumberUtil.getInstance()
    private val phoneText = Regex("[+0-9 ()\\-]+")
    private val e164 = Regex("\\+[1-9][0-9]{5,14}")
    fun canonical(raw: String?, region: String): String? {
        val value = raw?.trim()?.takeIf { it.length in 3..40 && phoneText.matches(it) } ?: return null
        if (!value.startsWith("+") && region.isBlank()) return null
        return runCatching {
            val parsed = phone.parse(value, region.uppercase(Locale.ROOT).ifBlank { "ZZ" })
            if (parsed.hasExtension() || !phone.isValidNumber(parsed)) null
            else phone.format(parsed, PhoneNumberUtil.PhoneNumberFormat.E164).takeIf(e164::matches)
        }.getOrNull()
    }

    // Contacts Provider rows are selected by their actual registered MIME. No private activity,
    // no hidden API, no generated row or provider identifier. Telegram's public Android source
    // establishes its two call MIME types. The other providers are capability checked at runtime.
    const val telegramVoice = "vnd.android.cursor.item/vnd.org.telegram.messenger.android.call"
    const val telegramVideo = "vnd.android.cursor.item/vnd.org.telegram.messenger.android.call.video"
    const val whatsappVoice = "vnd.android.cursor.item/vnd.com.whatsapp.voip.call"
    const val whatsappBusinessVoice = "vnd.android.cursor.item/vnd.com.whatsapp.w4b.voip.call"
    const val meetPhone = "vnd.android.cursor.item/com.google.android.apps.tachyon.phone"
    const val meetVendorPhone = "vnd.android.cursor.item/vnd.com.google.android.apps.tachyon.phone"
    const val meetVideo = "vnd.android.cursor.item/com.google.android.apps.tachyon.phone.video"

    fun packageNames(provider: CallProvider): List<String> = when (provider) {
        CallProvider.WhatsApp -> listOf("com.whatsapp", "com.whatsapp.w4b")
        CallProvider.Telegram -> listOf("org.telegram.messenger", "org.telegram.messenger.web")
        CallProvider.Meet -> listOf("com.google.android.apps.tachyon", "com.google.android.apps.meetings")
    }
    fun accountTypes(provider: CallProvider): Set<String> = when (provider) {
        CallProvider.WhatsApp -> setOf("com.whatsapp", "com.whatsapp.w4b")
        CallProvider.Telegram -> setOf("org.telegram.messenger")
        CallProvider.Meet -> setOf("com.google.android.apps.tachyon", "com.google.android.apps.meetings")
    }
    fun mimes(provider: CallProvider): Set<String> = when (provider) {
        CallProvider.Telegram -> setOf(telegramVoice)
        CallProvider.WhatsApp -> setOf(whatsappVoice, whatsappBusinessVoice)
        CallProvider.Meet -> setOf(meetPhone, meetVendorPhone, meetVideo)
    }

    /** The historical Meet phone MIME is accepted only when the installed contact data
     * explicitly presents a video-call action in a known localization. Otherwise do not
     * invent an interpretation of the row. No remote lookup of labels. */
    fun hasCallMeaning(provider: CallProvider, mime: String, actionLabel: String): Boolean {
        if (mime !in mimes(provider)) return false
        if (provider != CallProvider.Meet || mime == meetVideo) return true
        val label = actionLabel.lowercase(Locale.ROOT)
        return listOf("video call", "video-call", "видеозвонок", "видеовызов", "видеозвон").any(label::contains)
    }

    /** A provider raw contact must identify the exact full selected number. Aggregate
     * contact names, suffix matches, or a different phone from the same person are insufficient. */
    fun exactRawNumber(target: String, linkedNumbers: Collection<String?>): Boolean =
        linkedNumbers.isNotEmpty() && linkedNumbers.all { it == target }

    /**
     * The Android Contacts action row itself can expose a full international phone
     * identifier in DATA1. Do not derive or construct provider IDs; accept only the
     * exact existing display/contact identity, no suffix or fuzzy comparison.
     */
    fun explicitRowNumber(provider: CallProvider, data: String?, region: String): String? {
        val value = data?.trim() ?: return null
        if (value.startsWith("+")) return canonical(value, region)
        if (provider == CallProvider.WhatsApp && Regex("[1-9][0-9]{5,14}@s\\.whatsapp\\.net").matches(value)) {
            return canonical("+" + value.substringBefore('@'), region)
        }
        return null
    }

    fun <T> uniqueAction(rows: Collection<T>): T? = rows.distinct().singleOrNull()
}
