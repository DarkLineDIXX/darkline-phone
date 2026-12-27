// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.media

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.DataOutputStream
import java.io.RandomAccessFile
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

class EncryptedRecordingReaderTest {
    private val key: SecretKey = SecretKeySpec(ByteArray(32) { 7 }, "AES")
    private val plaintext = ByteArray(RecordingChunkFormat.CHUNK * 2 + 31) { (it % 233).toByte() }

    @Test fun readsAcrossAuthenticatedChunkBoundariesAndSeeksBack() = fixture { file ->
        EncryptedRecordingReader(file, plaintext.size.toLong(), key, "audio:test", {}).use { reader ->
            val position = RecordingChunkFormat.CHUNK - 11
            val output = ByteArray(64)
            assertEquals(64, reader.readAt(position.toLong(), output, 0, output.size))
            assertArrayEquals(plaintext.copyOfRange(position, position+64), output)
            assertEquals(31, reader.readAt((plaintext.size-31).toLong(), output, 0, output.size))
            assertArrayEquals(plaintext.takeLast(31).toByteArray(), output.copyOfRange(0,31))
            assertEquals(8, reader.readAt(5,output,1,8))
            assertArrayEquals(plaintext.copyOfRange(5,13),output.copyOfRange(1,9))
            assertEquals(-1, reader.readAt(plaintext.size.toLong(),output,0,1))
        }
    }

    @Test fun rechecksPermissionForCachedChunkAndClosedSource() = fixture { file ->
        var allowed = true
        val reader = EncryptedRecordingReader(file, plaintext.size.toLong(), key, "audio:test") {
            check(allowed) { "Access revoked" }
        }
        val output = ByteArray(16)
        reader.readAt(0,output,0,8)
        allowed = false
        try { reader.readAt(1,output,0,5); fail("Cached data must not bypass guard") }
        catch (_: IllegalStateException) { }
        allowed = true
        reader.close()
        try { reader.readAt(0,output,0,2); fail("Closed data source must not reopen") }
        catch (_: IllegalStateException) { }
    }

    @Test fun tamperedSecondChunkRejectsWholeCrossingReadAndClearsPartialBytes() = fixture { file ->
        RandomAccessFile(file,"rw").use { output ->
            val tamper = RecordingChunkFormat.offset(1) + RecordingChunkFormat.IV_LENGTH + 5
            output.seek(tamper)
            val byte = output.read()
            output.seek(tamper)
            output.write(byte xor 1)
        }
        EncryptedRecordingReader(file, plaintext.size.toLong(), key, "audio:test", {}).use { reader ->
            val output = ByteArray(20)
            try {
                reader.readAt((RecordingChunkFormat.CHUNK-5).toLong(),output,0,20)
                fail("Corrupt audio accepted")
            } catch (_: javax.crypto.AEADBadTagException) { }
            assertArrayEquals(ByteArray(20),output)
        }
    }

    @Test fun rejectsTruncatedContainerBeforePlayback() = fixture { file ->
        RandomAccessFile(file,"rw").use { it.setLength(file.length()-1) }
        try {
            EncryptedRecordingReader(file,plaintext.size.toLong(),key,"audio:test",{}).close()
            fail("Truncated container accepted")
        } catch (_: java.io.IOException) { }
    }

    private fun fixture(block: (File) -> Unit) {
        val file = File.createTempFile("recording-fixture", ".encrypted")
        try {
            DataOutputStream(file.outputStream()).use { out ->
                out.writeInt(RecordingChunkFormat.MAGIC)
                out.writeLong(plaintext.size.toLong())
                var index = 0
                var position = 0
                while (position < plaintext.size) {
                    val count = minOf(RecordingChunkFormat.CHUNK,plaintext.size-position)
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(Cipher.ENCRYPT_MODE,key)
                    cipher.updateAAD(RecordingChunkFormat.aad("audio:test",plaintext.size.toLong(),index++))
                    out.write(cipher.iv)
                    out.write(cipher.doFinal(plaintext,position,count))
                    position += count
                }
            }
            block(file)
        } finally { file.delete() }
    }
}
