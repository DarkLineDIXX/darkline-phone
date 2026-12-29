// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.quickreply

import com.darkline.phone.businesscard.BusinessCard
import com.darkline.phone.businesscard.CardField
import com.darkline.phone.businesscard.PersonalCardProfile
import com.darkline.phone.businesscard.SocialLinkCatalog
import com.darkline.phone.businesscard.SocialProfile
import com.darkline.phone.businesscard.SocialPublicLink
import com.darkline.phone.businesscard.SocialService
import com.darkline.phone.businesscard.TelegramPublicLink
import org.junit.Assert.*
import org.junit.Test

class QuickReplyPolicyTest {
    @Test fun validPublicLinksAndStrictRejection() {
        assertEquals("https://t.me/Sample_User", TelegramPublicLink.explicit("@Sample_User"))
        assertEquals("https://t.me/Sample_User", TelegramPublicLink.link("https://t.me/Sample_User/"))
        for (raw in listOf("https://t.me/+SecretCode", "https://t.me/joinchat", "https://t.me/Sample_User?start=hidden",
            "https://t.me.evil.invalid/Sample_User", "tg://resolve?domain=Sample_User", "https://t.me/12125550142",
            "https://t.me/Sample_User/1", "@ab", "@_sample", "@12345")) assertNull(raw, TelegramPublicLink.explicit(raw))
        assertNull(TelegramPublicLink.link("@Sample_User"))
    }

    @Test fun explicitCardLinkWinsAndAmbiguityIsOmitted() {
        assertEquals("https://t.me/Sample_User", TelegramPublicLink.fromCard("@Sample_User", listOf("https://t.me/OtherUser")))
        assertEquals("https://t.me/Sample_User", TelegramPublicLink.fromCard("", listOf("https://example.invalid", "t.me/Sample_User")))
        assertEquals("https://t.me/Sample_User", TelegramPublicLink.fromCard("", listOf("t.me/Sample_User", "https://t.me/sample_user")))
        assertNull(TelegramPublicLink.fromCard("", listOf("https://t.me/Sample_User", "https://t.me/OtherUser")))
        assertNull(TelegramPublicLink.fromCard("malformed input", listOf("https://t.me/OtherUser")))
    }

    @Test fun templatesAreBoundedAndExact() {
        val contacts = listOf(ReplyContact("telegram", "Telegram", "https://t.me/Sample_User"))
        val item = ReplyTemplate("sample", "Sorry, message me:", setOf("telegram"))
        assertEquals("Sorry, message me:\nTelegram (https://t.me/Sample_User)", QuickReplyPolicy.resolve(item, contacts))
        assertNull(QuickReplyPolicy.resolve(item, emptyList()))
        assertNull(QuickReplyPolicy.normalize("Line\u0000break"))
        assertNull(QuickReplyPolicy.normalize("Text\u202Ehidden"))
        assertNull(QuickReplyPolicy.normalize("x".repeat(241)))
        assertNull(QuickReplyPolicy.normalizeAll(listOf(ReplyTemplate("a","same"), ReplyTemplate("b"," same "))))
        assertNull(QuickReplyPolicy.normalizeAll(listOf(ReplyTemplate("a","one"), ReplyTemplate("a","two"))))
        assertNull(QuickReplyPolicy.normalizeAll(List(9) { ReplyTemplate("id$it","$it") }))
        assertEquals(emptyList<ReplyTemplate>(), QuickReplyPolicy.normalizeAll(emptyList()))
        assertEquals("First\nSecond", QuickReplyPolicy.normalize("First\r\nSecond"))
        assertEquals(ReplyTemplate("old", "Contact me:", setOf("telegram")), QuickReplyPolicy.legacy("old", "Contact me: {telegram}"))
    }

    @Test fun lockedOnlyGenericEnabledDefaults() {
        val generic = ReplyTemplate("default-busy","Call later")
        val templates = listOf(generic, ReplyTemplate("private","Private account @Sample_User"), ReplyTemplate("custom","Use Telegram", setOf("telegram")))
        val contacts = listOf(ReplyContact("telegram", "Telegram", "https://t.me/Sample_User"))
        assertEquals(listOf(ReplyChoice(generic.id, generic.body)),
            QuickReplyPolicy.choices(templates, listOf(generic), contacts, false))
        assertEquals(listOf("Call later", "Private account @Sample_User", "Use Telegram\nTelegram (https://t.me/Sample_User)"),
            QuickReplyPolicy.choices(templates, listOf(generic), contacts, true).map { it.text })
        assertTrue(QuickReplyPolicy.choices(listOf(ReplyTemplate("default-busy","Changed private content")), listOf(generic), contacts, false).isEmpty())
        assertTrue(QuickReplyPolicy.choices(emptyList(), listOf(generic), contacts, false).isEmpty())
    }

    @Test fun cardSharesTelegramOnlyBySelection() {
        val fields = mapOf(CardField.NAME to "Synthetic", CardField.TELEGRAM to "@Sample_User", CardField.WHATSAPP to "+1 202 555 0142")
        val selectedExtra = SocialProfile("s_00000000-0000-0000-0000-000000000001", SocialService.CUSTOM, "Example", "https://example.invalid/me")
        val excluded = SocialProfile("s_00000000-0000-0000-0000-000000000002", SocialService.CUSTOM, "Private", "https://private.invalid/me")
        val profile = PersonalCardProfile(fields, listOf(selectedExtra, excluded), setOf(CardField.TELEGRAM), setOf(selectedExtra.id), true, true)
        val sharedCard = requireNotNull(profile.vcard())
        assertTrue(sharedCard.contains("URL:https://t.me/Sample_User\r\n"))
        assertTrue(sharedCard.contains("URL:https://example.invalid/me\r\n"))
        assertFalse(sharedCard.contains("private.invalid"))
        assertFalse(sharedCard.contains("wa.me"))
        assertFalse(sharedCard.contains("Synthetic"))
        assertTrue(BusinessCard.validReceived(sharedCard))
        assertNull(profile.copy(shareConfigured = false).vcard())
    }

    @Test fun socialProfilesNormalizeWithoutOpeningOrGuessing() {
        assertEquals("https://wa.me/12025550142", SocialPublicLink.normalize(CardField.WHATSAPP, "+1 (202) 555-0142"))
        assertNull(SocialPublicLink.normalize(CardField.WHATSAPP, "0012025550142"))
        assertNull(SocialPublicLink.normalize(CardField.WHATSAPP, "https://wa.me/12025550142?text=unexpected"))
        assertEquals("https://www.instagram.com/sample.name/", SocialLinkCatalog.normalize(SocialService.INSTAGRAM, "@sample.name"))
        assertNull(SocialLinkCatalog.normalize(SocialService.INSTAGRAM, "https://www.instagram.com/p/postID"))
        assertEquals("https://www.facebook.com/sample.name", SocialLinkCatalog.normalize(SocialService.FACEBOOK, "sample.name"))
        assertEquals("https://www.facebook.com/profile.php?id=123456789012", SocialLinkCatalog.normalize(SocialService.FACEBOOK, "https://m.facebook.com/profile.php?id=123456789012"))
        assertNull(SocialLinkCatalog.normalize(SocialService.FACEBOOK, "https://facebook.com/profile.php?id=123456789012&next=evil"))
        assertEquals("https://x.com/SampleName", SocialLinkCatalog.normalize(SocialService.X, "https://twitter.com/SampleName"))
        assertEquals("https://www.linkedin.com/in/sample-name", SocialLinkCatalog.normalize(SocialService.LINKEDIN, "@sample-name"))
        assertEquals("https://www.tiktok.com/@sample.name", SocialLinkCatalog.normalize(SocialService.TIKTOK, "@sample.name"))
        assertEquals("https://www.youtube.com/@SampleName", SocialLinkCatalog.normalize(SocialService.YOUTUBE, "https://youtube.com/@SampleName"))
        assertEquals("https://github.com/SampleName", SocialLinkCatalog.normalize(SocialService.GITHUB, "@SampleName"))
        assertEquals("https://example.invalid/me?q=1", SocialLinkCatalog.normalize(SocialService.CUSTOM, "https://example.invalid/me?q=1"))
        for (raw in listOf("javascript:alert(1)", "https://user@example.invalid/me","https://localhost/me","https://127.0.0.1/me","http://example.invalid/me")) {
            assertNull(raw, SocialLinkCatalog.normalize(SocialService.CUSTOM, raw))
        }
    }

    @Test fun multiChannelPlainTextAndMissingLinks() {
        val contacts = listOf(ReplyContact("telegram","Telegram","https://t.me/Sample_User"),
            ReplyContact("instagram","Instagram","https://www.instagram.com/sample.name/"),
            ReplyContact("email","Email","synthetic@example.invalid"),
            ReplyContact("duplicate","Duplicate","https://t.me/Sample_User"))
        val template = ReplyTemplate("multi","Contact me:", linkedSetOf("telegram","instagram","email","duplicate"))
        assertEquals("Contact me:\nTelegram (https://t.me/Sample_User)\nInstagram (https://www.instagram.com/sample.name/)\nEmail (synthetic@example.invalid)",
            QuickReplyPolicy.resolve(template,contacts))
        assertNull(QuickReplyPolicy.resolve(template,contacts.dropLast(1)))
        val literal = ReplyTemplate("literal","My link https://example.invalid/me")
        assertEquals(literal.body,QuickReplyPolicy.resolve(literal,emptyList()))
        assertNull(QuickReplyPolicy.resolve(ReplyTemplate("long","x".repeat(240), setOf("long")),listOf(ReplyContact("long","Link","https://example.invalid/"+ "x".repeat(400)))))
    }
}
