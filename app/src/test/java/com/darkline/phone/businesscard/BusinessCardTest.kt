// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.businesscard

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.*
import org.junit.Test

class BusinessCardTest {
    private val values = mapOf(
        CardField.NAME to "Анна Тест",
        CardField.COMPANY to "Synthetic; Company, \\Test",
        CardField.PHONE to "+12025550123",
        CardField.NOTE to "first\r\nTEL:9999999999",
        CardField.EMAIL to "private@example.invalid"
    )

    @Test fun vcardEscapesAndFiltersFields() {
        val picked = BusinessCard.selected(values, setOf(CardField.NAME, CardField.COMPANY, CardField.NOTE))
        val vcard = BusinessCard.vcard(picked)
        assertTrue(vcard.contains("FN:Анна Тест\r\n"))
        assertTrue(vcard.contains("ORG:Synthetic\\; Company\\, \\\\Test\r\n"))
        assertTrue(vcard.contains("NOTE:first\\nTEL:9999999999\r\n"))
        assertFalse(vcard.contains("\r\nTEL:"))
        assertFalse(vcard.contains("private@example.invalid"))
        assertFalse(vcard.contains("+12025550123"))
        val noName = BusinessCard.vcard(BusinessCard.selected(values, setOf(CardField.PHONE)))
        assertTrue(noName.contains("FN:DarkLine contact"))
        assertFalse(noName.contains(values.getValue(CardField.NAME)))
        assertTrue(BusinessCard.validReceived(noName))
        val utf = BusinessCard.vcard(mapOf(CardField.NAME to "Ж".repeat(100)))
        assertTrue(utf.contains("\r\n "))
        assertTrue(utf.split("\r\n").all { it.toByteArray(Charsets.UTF_8).size <= 75 })
        assertTrue(utf.replace("\r\n ", "").contains("Ж".repeat(100)))
    }

    @Test fun qrRoundTripUsesOnlySelectedFields() {
        val vcard = BusinessCard.vcard(BusinessCard.selected(values, setOf(CardField.NAME, CardField.PHONE)))
        val matrix = BusinessCard.qr(vcard)
        val pixels = IntArray(matrix.width * matrix.height) { i ->
            if (matrix[i % matrix.width, i / matrix.width]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
        val decoded = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(matrix.width, matrix.height, pixels))))
        assertEquals(vcard, decoded.text)
        assertFalse(decoded.text.contains("private@example.invalid"))
    }

    @Test fun nfcReadIsBoundedAndReadOnly() {
        val data = byteArrayOf(1, 2, 3, 4)
        val protocol = NdefTagProtocol(data)
        assertArrayEquals(NdefTagProtocol.DENIED, protocol.response(NdefTagProtocol.readCommand(0, 2)))
        assertArrayEquals(NdefTagProtocol.OK, protocol.response(NdefTagProtocol.SELECT_AID))
        assertArrayEquals(NdefTagProtocol.OK, protocol.response(NdefTagProtocol.SELECT_CC))
        val cc = protocol.response(NdefTagProtocol.readCommand(0, 15))
        assertEquals(17, cc.size)
        assertEquals(0xFF, cc[14].toInt() and 255) // Write access denied.
        assertArrayEquals(NdefTagProtocol.OK, protocol.response(NdefTagProtocol.SELECT_NDEF))
        assertArrayEquals(byteArrayOf(0, 4) + NdefTagProtocol.OK, protocol.response(NdefTagProtocol.readCommand(0, 2)))
        assertArrayEquals(data + NdefTagProtocol.OK, protocol.response(NdefTagProtocol.readCommand(2, 4)))
        assertFalse(protocol.response(NdefTagProtocol.readCommand(5, 2)).contentEquals(NdefTagProtocol.OK))
        assertFalse(protocol.response(byteArrayOf(0, 0xD6.toByte(), 0, 0, 1, 1)).contentEquals(NdefTagProtocol.OK))
        assertFalse(protocol.response(NdefTagProtocol.readCommand(0, 0)).contentEquals(NdefTagProtocol.OK))
        assertArrayEquals(data + NdefTagProtocol.OK, protocol.response(NdefTagProtocol.readCommand(2, 4)))
    }

    @Test fun rejectOversizeAndEmptySelection() {
        assertTrue(runCatching { BusinessCard.vcard(emptyMap()) }.isFailure)
        val huge = CardField.entries.associateWith { "界".repeat(it.maxLength) }
        assertTrue(runCatching { BusinessCard.vcard(huge) }.isFailure)
        assertFalse(BusinessCard.validReceived("BEGIN:VCARD\nEND:VCARD"))
    }
}
