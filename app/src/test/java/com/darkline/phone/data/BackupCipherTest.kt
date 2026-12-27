// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class BackupCipherTest {
    private val password = "synthetic test passphrase".toCharArray()
    private val message = """{"schema":1,"rules":[]}""".toByteArray()

    @Test fun roundTripAndRandomizedEnvelope() {
        val first = BackupCipher.encrypt(message, password)
        val second = BackupCipher.encrypt(message, password)
        assertArrayEquals(message, BackupCipher.decrypt(first, password))
        assertFalse(first.contentEquals(second))
    }

    @Test fun wrongPasswordAndTamperedCiphertextRejected() {
        val encrypted = BackupCipher.encrypt(message, password)
        val wrong = assertThrows(BackupCipher.InvalidBackup::class.java) {
            BackupCipher.decrypt(encrypted, "different password".toCharArray())
        }
        assertEquals(BackupCipher.InvalidBackup.Kind.INTEGRITY, wrong.kind)
        encrypted[encrypted.lastIndex] = (encrypted.last().toInt() xor 1).toByte()
        val tampered = assertThrows(BackupCipher.InvalidBackup::class.java) {
            BackupCipher.decrypt(encrypted, password)
        }
        assertEquals(BackupCipher.InvalidBackup.Kind.INTEGRITY, tampered.kind)
    }

    @Test fun unknownVersionAndTruncatedHeaderRejected() {
        val encrypted = BackupCipher.encrypt(message, password)
        encrypted[4] = 99
        val unsupported = assertThrows(BackupCipher.InvalidBackup::class.java) {
            BackupCipher.decrypt(encrypted, password)
        }
        assertEquals(BackupCipher.InvalidBackup.Kind.VERSION, unsupported.kind)
        val truncated = assertThrows(BackupCipher.InvalidBackup::class.java) {
            BackupCipher.decrypt(encrypted.copyOf(4), password)
        }
        assertEquals(BackupCipher.InvalidBackup.Kind.FORMAT, truncated.kind)
    }
}
