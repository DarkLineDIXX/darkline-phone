// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.data

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class BackupStreamCipherTest {
    private val password = "synthetic archive test passphrase".toCharArray()
    private val payload = ByteArray(150_000) { (it * 13).toByte() }

    private fun encode(data: ByteArray, finish: Boolean = true): ByteArray {
        val target = ByteArrayOutputStream()
        BackupStreamCipher.create(password).use { secret ->
            BackupStreamCipher.writer(target, secret).use { writer ->
                for (offset in data.indices step 29_000) writer.write(data, offset, minOf(29_000, data.size - offset))
                if (finish) writer.finish()
            }
        }
        return target.toByteArray()
    }

    private fun decode(container: ByteArray, key: CharArray = password): ByteArray =
        BackupStreamCipher.open(ByteArrayInputStream(container), key).use { secret ->
            BackupStreamCipher.reader(ByteArrayInputStream(container), secret).use { it.readBytes() }
        }

    @Test fun authenticatedMultipleFramesAndRandomization() {
        val encoded = encode(payload)
        assertArrayEquals(payload, decode(encoded))
        assertFalse(encoded.contentEquals(encode(payload)))
        assertArrayEquals(ByteArray(0), decode(encode(ByteArray(0))))
    }

    @Test fun wrongPasswordAndCorruptedFrameFailClosed() {
        val original = encode(payload)
        assertThrows(BackupCipher.InvalidBackup::class.java) {
            decode(original, "different passphrase".toCharArray())
        }
        original[65] = (original[65].toInt() xor 1).toByte()
        assertThrows(BackupCipher.InvalidBackup::class.java) { decode(original) }
    }

    @Test fun cannotTruncateFinalTagOrAppendBytes() {
        val encoded = encode(payload)
        assertThrows(BackupCipher.InvalidBackup::class.java) { decode(encoded.copyOf(encoded.size - 1)) }
        assertThrows(BackupCipher.InvalidBackup::class.java) { decode(encoded + byteArrayOf(42)) }
        assertThrows(BackupCipher.InvalidBackup::class.java) { decode(encode(payload, finish = false)) }
    }

    @Test fun reorderingFramesAndOversizedLengthFailClosed() {
        val encoded = encode(payload)
        val header = 29
        val size = 4 + 64 * 1024 + 16
        val swapped = encoded.copyOf()
        encoded.copyInto(swapped, header, header + size, header + 2 * size)
        encoded.copyInto(swapped, header + size, header, header + size)
        assertThrows(BackupCipher.InvalidBackup::class.java) { decode(swapped) }
        val huge = encoded.copyOf()
        ByteBuffer.wrap(huge, header, 4).putInt(Int.MAX_VALUE)
        assertThrows(BackupCipher.InvalidBackup::class.java) { decode(huge) }
    }
}
