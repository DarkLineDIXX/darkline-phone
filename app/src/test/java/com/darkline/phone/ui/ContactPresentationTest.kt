// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class ContactPresentationTest {
    private fun row(id: Long, contact: Long, name: String, number: String, favorite: Boolean = false) =
        ContactNumber(id, contact, null, name, number, null, favorite)

    @Test fun duplicateHidingOnlyMatchesAllNumbersAndName() {
        val rows = listOf(
            row(1, 1, "Alex", "+12025550100"),
            row(2, 1, "Alex", "+12025550101"),
            row(3, 2, "Alex", "(202) 555-0100", true),
            row(4, 2, "Alex", "+1 202 555 0101"),
            row(5, 3, "Alex", "+12025550100"),
            row(6, 4, "Alex", "+12025550102"),
            row(7, 5, "Other", "+12025550100"),
            row(8, 6, "Other", "unknown"),
            row(9, 7, "Other", "unknown"),
        )
        val result = contactPresentation(rows, "US", Locale.ENGLISH)
        assertEquals(setOf(1L), result.hiddenIds)
        assertEquals(7, result.contacts.size)
        assertTrue(result.contacts.any { it.contactId == 2L && it.starred })
        assertEquals(9, rows.size)
    }

    @Test fun sectionSupportsCyrillicLatinAndNonAlphabeticNames() {
        assertEquals("А", contactSection(" анна", Locale("ru")))
        assertEquals("A", contactSection("alice", Locale.ENGLISH))
        assertEquals("#", contactSection("♥", Locale.ENGLISH))
        val result = contactPresentation(listOf(
            row(1, 1, "Boris", "+12025550100"),
            row(2, 2, "Anna", "+12025550101"),
            row(3, 3, "<3", "+12025550102")), "US", Locale.ENGLISH)
        assertEquals(listOf(2L, 1L, 3L), result.contacts.map { it.contactId })
    }
    @Test fun phoneVcardEscapesNamesAndPreservesDistinctNumbers() {
        val rows = listOf(row(1, 1, "Имя;\\,\nEMAIL:injected", "+12025550100"),
            row(2, 1, "Имя", "+12025550101"), row(3, 1, "Имя", "+12025550100"))
        val output = java.io.StringWriter()
        assertEquals(1, writePhoneVcards(rows, output))
        val text = output.toString()
        assertTrue(text.contains("FN:Имя\\;\\\\\\,\\nEMAIL:injected\r\n"))
        assertFalse(text.contains("\r\nEMAIL:"))
        assertEquals(2, text.lineSequence().count { it.startsWith("TEL;") })
        assertTrue(text.contains("END:VCARD\r\n"))
    }
}
