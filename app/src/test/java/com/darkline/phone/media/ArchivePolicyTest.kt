package com.darkline.phone.media

import org.junit.Assert.*
import org.junit.Test

class ArchivePolicyTest {
    @Test fun authenticationAloneCannotRevealBackgroundOrLockedArchive() {
        assertFalse(archiveCanReveal(true,false,true))
        assertFalse(archiveCanReveal(true,true,false))
        assertFalse(archiveCanReveal(false,true,true))
        assertTrue(archiveCanReveal(true,true,true))
    }
    @Test fun retentionPreservesFavoritesAndConfiguredGreeting() {
        assertTrue(retentionEligible("sip",false,99,100))
        assertFalse(retentionEligible("sip",true,99,100))
        assertFalse(retentionEligible("greeting",false,99,100))
        assertFalse(retentionEligible("sip",false,100,100))
    }
}
