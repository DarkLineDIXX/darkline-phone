// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.businesscard

internal data class PersonalCardProfile(
    val fields: Map<CardField, String> = emptyMap(),
    val socials: List<SocialProfile> = emptyList(),
    val selectedFields: Set<CardField> = emptySet(),
    val selectedSocialIds: Set<String> = emptySet(),
    val shareConfigured: Boolean = false,
    val autoNfcEnabled: Boolean = false,
) {
    fun sharedFields() = BusinessCard.selected(fields, selectedFields)
    fun sharedSocials() = socials.filter { it.id in selectedSocialIds }.mapNotNull(SocialLinkCatalog::normalize)
    fun vcard(): String? = if (shareConfigured) runCatching { BusinessCard.vcard(sharedFields(), sharedSocials()) }.getOrNull() else null
}
