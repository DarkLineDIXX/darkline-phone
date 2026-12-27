package com.darkline.phone.media
import org.junit.Assert.*
import org.junit.Test

class AnnouncementPrivacyTest {
    @Test fun headsetNeverIdentifiesEvenWithRoute() {
        assertFalse(AnnouncementPrivacy.permitIdentity("headset"))
        assertTrue(AnnouncementPrivacy.permitted("headset",false,false,true,true))
        assertFalse(AnnouncementPrivacy.permitted("headset",false,false,true,false))
    }

    @Test fun lockRequiresExplicitOptIn() {
        assertFalse(AnnouncementPrivacy.permitted("always",true,false,true,false))
        assertTrue(AnnouncementPrivacy.permitted("always",true,true,true,false))
        assertTrue(AnnouncementPrivacy.permitIdentity("always"))
    }

    @Test fun silentAndOffFailClosed() {
        assertFalse(AnnouncementPrivacy.permitted("always",false,true,false,true))
        assertFalse(AnnouncementPrivacy.permitted("headset",true,false,true,true))
        assertFalse(AnnouncementPrivacy.permitted("off",false,true,true,true))
        assertFalse(AnnouncementPrivacy.permitted("invalid",false,true,true,true))
    }
}
