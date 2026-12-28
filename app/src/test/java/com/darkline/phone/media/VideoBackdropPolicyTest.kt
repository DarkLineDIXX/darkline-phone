// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.media

import org.junit.Assert.*
import org.junit.Test

class VideoBackdropPolicyTest {
    @Test fun portraitVideoCanFitOrFillLandscapeWithoutStretching() {
        val fit = requireNotNull(videoBackdropScale(1920, 1080, 720, 1280, false))
        val crop = requireNotNull(videoBackdropScale(1920, 1080, 720, 1280, true))
        assertTrue(fit.x < 1f)
        assertEquals(1f, fit.y, .0001f)
        assertEquals(1f, crop.x, .0001f)
        assertTrue(crop.y > 1f)
        // Screen-to-video scale remains uniform, including letterbox or crop.
        assertEquals(fit.x * 1920f / 720f, fit.y * 1080f / 1280f, .0001f)
        assertEquals(crop.x * 1920f / 720f, crop.y * 1080f / 1280f, .0001f)
    }

    @Test fun landscapeVideoFitsOrFillsPortraitWithNoDistortion() {
        val fit = requireNotNull(videoBackdropScale(1080, 1920, 1920, 1080, false))
        val crop = requireNotNull(videoBackdropScale(1080, 1920, 1920, 1080, true))
        assertEquals(1f, fit.x, .0001f)
        assertTrue(fit.y < 1f)
        assertTrue(crop.x > 1f)
        assertEquals(1f, crop.y, .0001f)
        assertEquals(fit.x * 1080f / 1920f, fit.y * 1920f / 1080f, .0001f)
        assertEquals(crop.x * 1080f / 1920f, crop.y * 1920f / 1080f, .0001f)
        assertEquals(VideoBackdropScale(1f, 1f), videoBackdropScale(400, 800, 200, 400, false))
        assertNull(videoBackdropScale(0, 800, 200, 400, false))
        assertNull(videoBackdropScale(400, 800, -1, 400, true))
    }

    @Test fun exactTelephoneTargetRejectsInvalidCharactersAndMasks() {
        assertEquals("+12025550100", videoBackgroundNumber("+1 (202) 555-0100"))
        assertEquals("12025550100", videoBackgroundNumber("1 202 555.0100"))
        for (invalid in listOf("", "++123", "*123", "1202?55", "sip:test@example.test", "no number", "123".repeat(55)))
            assertNull(invalid, videoBackgroundNumber(invalid))
    }

    @Test fun onlyContentDocumentsAreAllowed() {
        assertTrue(videoDocumentReferenceAllowed("content", "example.documents"))
        for (scheme in listOf(null, "file", "http", "https", "android.resource", "data"))
            assertFalse(videoDocumentReferenceAllowed(scheme, "example.test"))
        assertFalse(videoDocumentReferenceAllowed("content", null))
    }
}
