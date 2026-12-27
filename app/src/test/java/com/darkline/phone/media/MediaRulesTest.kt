package com.darkline.phone.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaRulesTest {
    @Test fun normalizesTelephoneFormatting() {
        assertEquals("+12025550123", normalizeMediaMatch("tel:+1 (202) 555-0123"))
        assertEquals("+12025550123", normalizeMediaMatch("+١٢٠٢٥٥٥٠١٢٣"))
    }

    @Test fun matchesSipAddressAndRejectsUnsupportedInput() {
        assertEquals("demo@example.invalid", normalizeMediaMatch("sips:Demo@EXAMPLE.invalid"))
        assertNull(normalizeMediaMatch("sample identifier"))
        assertNull(normalizeMediaMatch("sip:with spaces@example.invalid"))
        assertNull(normalizeMediaMatch("+"))
    }

    @Test fun customCaptureNeverConfusesProvidedAndHiddenNumbers() {
        val scope = RecordingScope(false, setOf("+12025550123"), unknown = false, hidden = true)
        assertTrue(scope.matches("+1 (202) 555-0123", true, false))
        assertFalse(scope.matches("+12025550124", false, false))
        assertTrue(scope.matches(null, false, true))
    }

    @Test fun overnightUsesPreviousDaysStart() {
        assertTrue(withinAnsweringHours(2, 2, setOf(1), 22, 5))
        assertFalse(withinAnsweringHours(3, 2, setOf(1), 22, 5))
        assertTrue(withinAnsweringHours(1, 23, setOf(1), 22, 5))
        assertFalse(withinAnsweringHours(2, 5, setOf(1), 22, 5))
    }

    @Test fun wrapsWeekAndTreatsEqualHoursAsFullDay() {
        assertTrue(withinAnsweringHours(1, 2, setOf(7), 22, 5))
        assertTrue(withinAnsweringHours(1, 15, setOf(1), 0, 0))
        assertFalse(withinAnsweringHours(2, 15, setOf(1), 0, 0))
    }
}
