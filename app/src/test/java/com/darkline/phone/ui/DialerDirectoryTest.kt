// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DialerDirectoryTest {
    @Test fun onlySafeTelephoneCharactersReachTheKeypad() {
        assertEquals("+12025550100", dialString("+1 (202) 555-0100"))
        assertEquals("2025550100", dialString("٢٠٢٥٥٥٠١٠٠"))
        assertEquals("*123#", dialString("*123#"))
        assertNull(dialString("tel:+1-202-555-0100"))
        assertNull(dialString("+12025550100,12"))
        assertNull(dialString("12+3"))
        assertNull(dialString("#"))
        assertNull(dialString("1".repeat(65)))
    }

    @Test fun canonicalKeepsServiceCodesAndGroupsUsLocalForms() {
        assertEquals("*123#", canonicalNumber("*123#", "US"))
        assertEquals("112", canonicalNumber("112", "US"))
        assertEquals("+12025550100", canonicalNumber("(202) 555-0100", "US"))
        assertEquals("+12025550100", canonicalNumber("+1 202 555 0100", null))
    }

    @Test fun t9WorksInBothLanguagesAndNormalizesAccents() {
        assertEquals("25423", t9Digits("Alice"))
        assertEquals("52649", t9Digits("Мария"))
        assertEquals("563", t9Digits("Joë"))
        val row = ContactNumber(1, 1, null, "Jane Doe", "2025550101", null, false)
        assertTrue(contactMatches(row, "363"))
        assertTrue(contactMatches(row, "DOE"))
        assertTrue(contactMatches(row, "555-0101"))
        assertFalse(contactMatches(row, "alice"))
    }

    @Test fun filtersBeforeGroupingAndKeepsHiddenEventsSeparate() {
        val rows = listOf(
            event(5, "2025550100", CallKind.Missed),
            event(4, null, CallKind.Missed),
            event(3, "+1 202 555 0100", CallKind.Incoming),
            event(2, null, CallKind.Missed),
        )
        assertEquals(listOf(listOf(5L, 3L), listOf(4L), listOf(2L)),
            groupHistory(rows, "", null, "US", emptyMap()).map { group -> group.entries.map { it.id } })
        assertEquals(listOf(5L), groupHistory(rows, "0100", CallKind.Missed, "US", emptyMap()).flatMap { g -> g.entries.map { it.id } })
    }

    @Test fun safeCsvQuotesAndNeutralizesSpreadsheetFormulaCells() {
        assertEquals("\"' +12025550100\"", csvField(" +12025550100"))
        assertEquals("\"line \"\"A\"\"\"", csvField("line \"A\""))
        assertEquals("\"missed\"", csvField("missed"))
    }

    private fun event(id: Long, number: String?, kind: CallKind) =
        HistoryEvent(id, number, null, null, id, 0, kind, null, "US", false)
}
