// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.screening

import org.junit.Assert.*
import org.junit.Test

class CallerLabelPolicyTest {
    // Reserved fictional NANP examples only.
    private val number = "+12025550100"
    private val other = "+12025550101"
    private val broad = "+1202555****"

    @Test fun oldExactKeysRemainAndWildcardCanonicalizationNeverInfersRegion() {
        assertTrue(CallerLabelPolicy.isExactKey(number))
        assertTrue(CallerLabelPolicy.validKey("2025550100"))
        assertEquals(number, CallerLabelPolicy.canonicalKey("202 555 0100") { number })
        assertEquals(broad, CallerLabelPolicy.canonicalKey("+1 (202) 555-????") { error("mask must not use platform country inference") })
        assertTrue(CallerLabelPolicy.validKey(broad))
        // Imported map keys must already be canonical: never silently widen/normalize them.
        assertFalse(CallerLabelPolicy.validKey("+1202555????"))
        assertFalse(CallerLabelPolicy.validKey("+1 202 555 0100"))
    }

    @Test fun unsafeOrAmbiguousMasksAreRejected() {
        for (raw in listOf("2025550****", "+120255****", "+1*0255501**",
            "+0202555****", "+1202555*********", "+1202***", "**********", "+12025550100")) {
            assertNull(raw, CallerLabelPolicy.normalizeMask(raw))
        }
        assertFalse(CallerLabelPolicy.validLabel(" "))
        assertFalse(CallerLabelPolicy.validLabel("a".repeat(81)))
    }

    @Test fun masksMatchExactWidthOnlyAndNeverHiddenOrUnnormalizedAliases() {
        val index = CallerLabelIndex(mapOf(broad to "Local synthetic label"))
        assertEquals("Local synthetic label", index.lookup(number))
        assertEquals("Local synthetic label", index.lookup(other))
        assertNull(index.lookup(number + "0"))
        assertNull(index.lookup(number.dropLast(1)))
        assertNull(index.lookup(number.removePrefix("+")))
        assertNull(index.lookup("+12125550100"))
        assertNull(index.lookup("hidden:1"))
        assertNull(index.lookup(null))
    }

    @Test fun exactBeatsMaskAndMostLiteralDigitsWin() {
        val labels = linkedMapOf(broad to "Broad pattern", "+1202555010*" to "More specific", number to "Exact")
        val index = CallerLabelIndex(labels)
        assertEquals("Exact", index.lookup(number))
        assertEquals("More specific", index.lookup(other))
        assertEquals("Broad pattern", index.lookup("+12025550199"))
    }

    @Test fun equalSpecificityHasStableCanonicalKeyOrder() {
        val first = "+1202555*100"
        val second = "+12025550*00"
        assertEquals(first.count(Char::isDigit), second.count(Char::isDigit))
        assertEquals("First", CallerLabelIndex(linkedMapOf(second to "Second", first to "First")).lookup(number))
        assertEquals("First", CallerLabelIndex(linkedMapOf(first to "First", second to "Second")).lookup(number))
    }
}
