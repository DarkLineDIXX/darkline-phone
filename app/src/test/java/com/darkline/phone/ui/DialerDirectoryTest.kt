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

    @Test fun keypadPrioritizesRealNumbersAndKeepsDifferentCallTargets() {
        val named = contact(1, 1, "Alice", "2025550100", starred = true)
        val exact = contact(2, 2, "Number", "25423")
        val prefix = contact(3, 3, "Prefix", "2542301")
        val fragment = contact(4, 4, "Fragment", "202542301")
        val index = ContactSearchIndex(listOf(named, fragment, prefix, exact), "US")
        assertEquals(listOf(2L, 3L, 1L), index.search("25423", limit = 3, suggestionsOnly = true).map { it.id })
        assertEquals(emptyList<ContactNumber>(), index.search("", suggestionsOnly = true))
        val duplicateTargets = ContactSearchIndex(listOf(
            contact(1, 7, "Jane", "202-555-0100", "+12025550100"),
            contact(2, 7, "Jane", "+1 202 555 0100"),
            contact(3, 7, "Jane", "2025550101"),
            contact(4, 8, "Other Jane", "2025550100"),
        ), "US")
        assertEquals(listOf(1L, 3L, 4L), duplicateTargets.search("202", suggestionsOnly = true).map { it.id })
    }

    @Test fun internationalSearchAndServiceCodesAreNotLooseSubstringMatches() {
        val normal = contact(1, 1, "National", "2025550100", "+12025550100")
        val service = contact(2, 2, "Service", "*123#", "123")
        val broken = contact(3, 3, "Malformed", "**")
        val badNormalized = contact(4, 4, "Fallback", "2025550102", "not a number")
        val index = ContactSearchIndex(listOf(normal, service, broken, badNormalized), "US")
        assertEquals(listOf(1L), index.search("+1 202 555 0100").map { it.id })
        assertEquals(listOf(1L, 4L), index.search("+1202").map { it.id })
        assertTrue(index.search("+555").isEmpty())
        assertEquals(listOf(2L), index.search("*12").map { it.id })
        assertTrue(index.search("*202").isEmpty())
        assertTrue(index.search("++").isEmpty())
        assertTrue(index.search("Malformed", suggestionsOnly = true).isEmpty())
        assertEquals("2025550102", badNormalized.suggestedDialString())
        assertEquals("+12025550100", normal.suggestedDialString())
        assertEquals("*123#", service.suggestedDialString())
        assertEquals("2025550100", normal.copy(normalized = "*123#").suggestedDialString())
    }

    @Test fun historySearchRespectsInternationalAndServicePrefixes() {
        val rows = listOf(event(1, "2025550100", CallKind.Incoming), event(2, "*123#", CallKind.Outgoing))
        assertEquals(listOf(1L), groupHistory(rows, "+1202", null, "US", emptyMap()).map { it.latest.id })
        assertTrue(groupHistory(rows, "+555", null, "US", emptyMap()).isEmpty())
        assertEquals(listOf(2L), groupHistory(rows, "*12", null, "US", emptyMap()).map { it.latest.id })
        assertTrue(groupHistory(rows, "*202", null, "US", emptyMap()).isEmpty())
    }

    private fun contact(id: Long, contactId: Long, name: String, number: String, normalized: String? = null, starred: Boolean = false) =
        ContactNumber(id, contactId, null, name, number, normalized, starred)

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

    @Test fun historySearchUsesLocalMaskButPreservesExactAndContactPrecedence() {
        val rows = listOf(
            event(4, "2025550100", CallKind.Incoming),
            event(3, "2025550101", CallKind.Incoming),
            event(2, "+12125550100", CallKind.Incoming),
            event(1, null, CallKind.Missed),
        )
        val labels = mapOf("+1202555****" to "Synthetic range", "+12025550100" to "Exact desk")
        assertEquals(listOf(3L), groupHistory(rows, "range", null, "US", emptyMap(), labels).map { it.latest.id })
        assertEquals(listOf(4L), groupHistory(rows, "desk", null, "US", emptyMap(), labels).map { it.latest.id })
        val contacts = mapOf("+12025550101" to contact(8, 8, "Known", "2025550101"))
        assertTrue(groupHistory(rows, "range", null, "US", contacts, labels).isEmpty())
        assertEquals(listOf(3L), groupHistory(rows, "Known", null, "US", contacts, labels).map { it.latest.id })
    }

    @Test fun safeCsvQuotesAndNeutralizesSpreadsheetFormulaCells() {
        assertEquals("\"' +12025550100\"", csvField(" +12025550100"))
        assertEquals("\"line \"\"A\"\"\"", csvField("line \"A\""))
        assertEquals("\"missed\"", csvField("missed"))
    }

    private fun event(id: Long, number: String?, kind: CallKind) =
        HistoryEvent(id, number, null, null, id, 0, kind, null, "US", false)
}
