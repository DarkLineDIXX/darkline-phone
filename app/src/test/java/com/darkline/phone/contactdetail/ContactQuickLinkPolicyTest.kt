// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.contactdetail

import android.provider.ContactsContract.Data
import android.provider.ContactsContract.CommonDataKinds.Website
import org.junit.Assert.*
import org.junit.Test

class ContactQuickLinkPolicyTest {
    private fun row(id:Long, kind:ContactFieldKind, value:String, label:String?=null, custom:Boolean=false) =
        ContactRow(id,100,1,kind,false,mapOf(Data.DATA1 to value,Data.DATA3 to label,
            Data.DATA2 to if(custom) Website.TYPE_CUSTOM.toString() else Website.TYPE_HOMEPAGE.toString()))

    @Test fun phoneNameNoteAndGenericSiteNeverInventChannels() {
        assertTrue(ContactQuickLinkPolicy.groups(emptyList()).isEmpty())
        assertTrue(ContactQuickLinkPolicy.groups(listOf(
            row(1,ContactFieldKind.PHONE,"+12025550100"),
            row(2,ContactFieldKind.NAME,"Synthetic Telegram user"),
            row(3,ContactFieldKind.NOTE,"https://t.me/synthetic_fixture"),
            row(4,ContactFieldKind.WEBSITE,"https://example.test/")
        )).isEmpty())
    }

    @Test fun namedProfilesAndExactRecognizedUrlsBecomeSafeCanonicalActions() {
        val groups=ContactQuickLinkPolicy.groups(listOf(
            row(1,ContactFieldKind.WEBSITE,"@fixture_handle","Telegram",true),
            row(2,ContactFieldKind.WEBSITE,"https://wa.me/12025550100"),
            row(3,ContactFieldKind.WEBSITE,"https://x.com/fixture_name"),
            row(4,ContactFieldKind.WEBSITE,"https://example.test/profile","My platform",true),
            row(5,ContactFieldKind.EMAIL,"Fixture+tag@EXAMPLE.TEST")
        ))
        assertEquals(listOf(ContactQuickChannel.TELEGRAM,ContactQuickChannel.WHATSAPP,ContactQuickChannel.X,
            ContactQuickChannel.CUSTOM,ContactQuickChannel.EMAIL),groups.map{it.channel})
        assertEquals(listOf("https://t.me/fixture_handle","https://wa.me/12025550100","https://x.com/fixture_name",
            "https://example.test/profile","Fixture+tag@example.test"),groups.map{it.targets.single().value})
        assertEquals("My platform",groups[3].customLabel)
        assertTrue(groups.flatMap{it.targets}.all(ContactQuickLinkPolicy::valid))
    }

    @Test fun groupMultipleDistinctExplicitRecipientsAndCollapseDuplicates() {
        val groups=ContactQuickLinkPolicy.groups(listOf(
            row(1,ContactFieldKind.WEBSITE,"https://t.me/Fixture_Handle","Telegram",true),
            row(2,ContactFieldKind.WEBSITE,"https://t.me/fixture_handle"),
            row(3,ContactFieldKind.WEBSITE,"@fixture_second","Telegram",true),
            row(4,ContactFieldKind.EMAIL,"one@Example.Test"),
            row(5,ContactFieldKind.EMAIL,"one@example.test"),
            row(6,ContactFieldKind.EMAIL,"two@example.test"),
            row(7,ContactFieldKind.WEBSITE,"https://example.test/profile","Custom A",true),
            row(8,ContactFieldKind.WEBSITE,"https://example.test/profile","Custom B",true)
        ))
        assertEquals(3,groups.size)
        assertEquals(listOf("https://t.me/Fixture_Handle","https://t.me/fixture_second"),
            groups.first{it.channel==ContactQuickChannel.TELEGRAM}.targets.map{it.value})
        assertEquals(listOf("one@example.test","two@example.test"),groups.first{it.channel==ContactQuickChannel.EMAIL}.targets.map{it.value})
        assertEquals(1,groups.first{it.channel==ContactQuickChannel.CUSTOM}.targets.size)
    }

    @Test fun unsafeImpostorDeepLinkReservedPathAndInjectedMailNeverBecomeActions() {
        val bad=listOf(
            row(1,ContactFieldKind.WEBSITE,"https://t.me.evil.example/fixture_handle"),
            row(2,ContactFieldKind.WEBSITE,"https://user@t.me/fixture_handle","Telegram",true),
            row(3,ContactFieldKind.WEBSITE,"https://t.me/joinchat","Telegram",true),
            row(4,ContactFieldKind.WEBSITE,"intent://unsafe","Telegram",true),
            row(5,ContactFieldKind.WEBSITE,"https://www.instagram.com/fixture_user/","Telegram",true),
            row(6,ContactFieldKind.WEBSITE,"http://example.test/","Custom",true),
            row(7,ContactFieldKind.WEBSITE,"https://example.test/","Email",true),
            row(8,ContactFieldKind.EMAIL,"fixture@example.test?bcc=other@example.test"),
            row(9,ContactFieldKind.EMAIL,"fixture%0D%0A@example.test"),
            row(10,ContactFieldKind.EMAIL,"fixture@example.test\nBCC:foo@example.test"),
            row(11,ContactFieldKind.EMAIL,"fixture@-invalid.test")
        )
        assertTrue(ContactQuickLinkPolicy.groups(bad).isEmpty())
        assertFalse(ContactQuickLinkPolicy.valid(ContactQuickTarget(ContactQuickChannel.TELEGRAM,"https://example.test/fixture")))
        assertFalse(ContactQuickLinkPolicy.valid(ContactQuickTarget(ContactQuickChannel.EMAIL,"tel:123")))
    }
}
