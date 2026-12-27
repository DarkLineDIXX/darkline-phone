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
    @Test fun invalidOrDisabledRetentionCannotComputeDestructiveCutoff() {
        val now = 20L * 86_400_000L
        assertNull(retentionCutoff(now, 0))
        assertNull(retentionCutoff(now, -1))
        assertNull(retentionCutoff(now, 3651))
        assertNull(retentionCutoff(0, 7))
        assertEquals(13L * 86_400_000L, retentionCutoff(now, 7))
    }
    @Test fun retentionPreservesFavoritesAndConfiguredGreeting() {
        assertTrue(retentionEligible("sip",false,99,100))
        assertFalse(retentionEligible("sip",true,99,100))
        assertFalse(retentionEligible("greeting",false,99,100))
        assertFalse(retentionEligible("sip",false,100,100))
    }
}
