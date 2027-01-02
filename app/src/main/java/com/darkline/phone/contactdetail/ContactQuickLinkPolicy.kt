// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.contactdetail

import android.provider.ContactsContract.Data
import android.provider.ContactsContract.CommonDataKinds.Website
import com.darkline.phone.businesscard.SocialLinkCatalog
import com.darkline.phone.businesscard.SocialService
import java.net.IDN
import java.net.URI
import java.util.Locale

/** Only stored website/email rows; never infer identities from telephone or account storage. */
internal enum class ContactQuickChannel(val service: SocialService?) {
    TELEGRAM(SocialService.TELEGRAM), WHATSAPP(SocialService.WHATSAPP),
    INSTAGRAM(SocialService.INSTAGRAM), FACEBOOK(SocialService.FACEBOOK),
    X(SocialService.X), LINKEDIN(SocialService.LINKEDIN), TIKTOK(SocialService.TIKTOK),
    YOUTUBE(SocialService.YOUTUBE), GITHUB(SocialService.GITHUB),
    CUSTOM(SocialService.CUSTOM), EMAIL(null);
}
internal data class ContactQuickTarget(
    val channel: ContactQuickChannel,
    val value: String,
    val customLabel: String? = null,
)
internal data class ContactQuickGroup(val channel: ContactQuickChannel, val customLabel: String?, val targets: List<ContactQuickTarget>)

internal object ContactQuickLinkPolicy {
    private val standard = ContactQuickChannel.entries.filter { it !in setOf(ContactQuickChannel.CUSTOM, ContactQuickChannel.EMAIL) }
    private val hosts = mapOf(
        "t.me" to ContactQuickChannel.TELEGRAM, "wa.me" to ContactQuickChannel.WHATSAPP,
        "instagram.com" to ContactQuickChannel.INSTAGRAM, "www.instagram.com" to ContactQuickChannel.INSTAGRAM,
        "facebook.com" to ContactQuickChannel.FACEBOOK, "www.facebook.com" to ContactQuickChannel.FACEBOOK,
        "m.facebook.com" to ContactQuickChannel.FACEBOOK, "x.com" to ContactQuickChannel.X,
        "twitter.com" to ContactQuickChannel.X, "linkedin.com" to ContactQuickChannel.LINKEDIN,
        "www.linkedin.com" to ContactQuickChannel.LINKEDIN, "tiktok.com" to ContactQuickChannel.TIKTOK,
        "www.tiktok.com" to ContactQuickChannel.TIKTOK, "youtube.com" to ContactQuickChannel.YOUTUBE,
        "www.youtube.com" to ContactQuickChannel.YOUTUBE, "github.com" to ContactQuickChannel.GITHUB,
    )
    private fun safeLabel(raw: String): String? = raw.trim().takeIf { label ->
        label.length in 1..40 && label.lowercase(Locale.ROOT) !in setOf("email","e-mail","почта","электронная почта") && label.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
    }
    fun email(raw: String): String? = runCatching {
        val value = requireNotNull(ContactDraftPolicy.safeEmail(raw))
        val local = value.substringBefore('@')
        // No encoded addresses, header syntax, lists or control characters. Preserve the
        // original case of a legitimate local part; normalize the DNS domain only.
        require(local.length in 1..64 && local.matches(Regex("[A-Za-z0-9._+!$'*/=^{}|~-]+"))
            && !local.startsWith('.') && !local.endsWith('.') && ".." !in local)
        val domain = IDN.toASCII(value.substringAfter('@'), IDN.USE_STD3_ASCII_RULES).lowercase(Locale.ROOT)
        require(domain.length in 3..253 && '.' in domain && !domain.endsWith('.') &&
            domain.split('.').all { it.matches(Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")) } &&
            domain.substringAfterLast('.').any { it.isLetter() })
        "$local@$domain".takeIf { it.length <= 254 }
    }.getOrNull()

    private fun social(raw: String, label: String, custom: Boolean): ContactQuickTarget? {
        val explicitlyNamed = standard.firstOrNull { it.service?.display.equals(label.trim(), true) }
        if (explicitlyNamed != null) {
            val canonical = SocialLinkCatalog.normalize(requireNotNull(explicitlyNamed.service), raw) ?: return null
            return ContactQuickTarget(explicitlyNamed, canonical)
        }
        val explicitWeb = ContactDraftPolicy.safeWebLink(raw)
        val known = explicitWeb?.let { runCatching { hosts[URI(it).host.lowercase(Locale.ROOT)] }.getOrNull() }
        if (known != null) {
            val canonical = SocialLinkCatalog.normalize(requireNotNull(known.service), raw) ?: return null
            return ContactQuickTarget(known, canonical)
        }
        // Only an explicitly named custom platform from the editor is eligible, not
        // an ordinary generic website. Use the existing conservative HTTPS validator.
        val name = if (custom) safeLabel(label) else null
        val canonical = name?.let { SocialLinkCatalog.normalize(SocialService.CUSTOM, raw) }
        return if (canonical != null) ContactQuickTarget(ContactQuickChannel.CUSTOM, canonical, name) else null
    }
    fun groups(rows: List<ContactRow>): List<ContactQuickGroup> {
        val targets = rows.mapNotNull { row ->
            when (row.kind) {
                ContactFieldKind.EMAIL -> email(row.value())?.let { ContactQuickTarget(ContactQuickChannel.EMAIL, it) }
                ContactFieldKind.WEBSITE -> social(row.value(), row.value(Data.DATA3),
                    row.value(Data.DATA2).toIntOrNull() == Website.TYPE_CUSTOM)
                else -> null
            }
        }.distinctBy { target ->
            // Profile handle aliases are normalized; a custom URL path remains case-sensitive.
            val key = if (target.channel == ContactQuickChannel.CUSTOM || target.channel == ContactQuickChannel.EMAIL)
                target.value else target.value.lowercase(Locale.ROOT)
            target.channel to key
        }
        return targets.groupBy { it.channel to it.customLabel?.lowercase(Locale.ROOT) }
            .values.map { group -> ContactQuickGroup(group.first().channel, group.first().customLabel, group) }
            .sortedWith(compareBy({ it.channel.ordinal }, { it.customLabel?.lowercase(Locale.ROOT).orEmpty() }))
    }

    /** Revalidate the exact selected target at dispatch, never a caller-supplied scheme. */
    fun valid(target: ContactQuickTarget): Boolean = when(target.channel) {
        ContactQuickChannel.EMAIL -> email(target.value) == target.value && target.customLabel == null
        ContactQuickChannel.CUSTOM -> safeLabel(target.customLabel.orEmpty()) == target.customLabel &&
            target.customLabel != null && SocialLinkCatalog.normalize(SocialService.CUSTOM, target.value) == target.value
        else -> target.customLabel == null &&
            SocialLinkCatalog.normalize(requireNotNull(target.channel.service), target.value) == target.value
    }
}
