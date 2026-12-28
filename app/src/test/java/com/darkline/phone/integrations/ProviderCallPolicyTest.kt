package com.darkline.phone.integrations

import org.junit.Assert.*
import org.junit.Test

class ProviderCallPolicyTest {
    @Test fun onlyValidFullNumbersCanSelectRecipient() {
        assertEquals("+998901234567", ProviderCallPolicy.canonical("90 123 45 67", "UZ"))
        assertEquals("+998901234567", ProviderCallPolicy.canonical("+998 (90) 123-45-67", ""))
        assertNull(ProviderCallPolicy.canonical("901234567", ""))
        assertNull(ProviderCallPolicy.canonical("*#06#", "UZ"))
        assertNull(ProviderCallPolicy.canonical("+998901234567;123", "UZ"))
        assertNull(ProviderCallPolicy.canonical("112", "UZ"))
    }

    @Test fun providerMimeAndActualMeaningNotGenericProfile() {
        assertTrue(ProviderCallPolicy.hasCallMeaning(CallProvider.Telegram, ProviderCallPolicy.telegramVoice, ""))
        assertFalse(ProviderCallPolicy.hasCallMeaning(CallProvider.Telegram, "vnd.android.cursor.item/vnd.org.telegram.messenger.android.profile", "Voice call"))
        assertTrue(ProviderCallPolicy.hasCallMeaning(CallProvider.WhatsApp, ProviderCallPolicy.whatsappVoice, ""))
        assertFalse(ProviderCallPolicy.hasCallMeaning(CallProvider.Meet, ProviderCallPolicy.meetPhone, "Profile"))
        assertTrue(ProviderCallPolicy.hasCallMeaning(CallProvider.Meet, ProviderCallPolicy.meetPhone, "Video call"))
        assertTrue(ProviderCallPolicy.hasCallMeaning(CallProvider.Meet, ProviderCallPolicy.meetPhone, "Видеозвонок"))
    }

    @Test fun rawNumberAndActionAmbiguityFailClosed() {
        val target = "+998901234567"
        assertTrue(ProviderCallPolicy.exactRawNumber(target, listOf(target, target)))
        assertFalse(ProviderCallPolicy.exactRawNumber(target, listOf(target, "+998901234568")))
        assertFalse(ProviderCallPolicy.exactRawNumber(target, listOf("+998991234567")))
        assertFalse(ProviderCallPolicy.exactRawNumber(target, listOf(target, null)))
        assertEquals(target, ProviderCallPolicy.explicitRowNumber(CallProvider.WhatsApp, "998901234567@s.whatsapp.net", "UZ"))
        assertNull(ProviderCallPolicy.explicitRowNumber(CallProvider.Telegram, "998901234567", "UZ"))
        assertNull(ProviderCallPolicy.explicitRowNumber(CallProvider.WhatsApp, "998901234567@g.us", "UZ"))
        assertNull(ProviderCallPolicy.uniqueAction(listOf("row-a", "row-b")))
        assertEquals("row-a", ProviderCallPolicy.uniqueAction(listOf("row-a", "row-a")))
    }
}
