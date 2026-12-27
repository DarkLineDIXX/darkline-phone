// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.data

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Portable backup v2. Bounded AES-GCM frames; the format header, sequence number
 * and length are authenticated. An authenticated empty frame is the mandatory
 * end marker: truncation, reordering, appended bytes and bad tags fail.
 * A fresh password-derived key and 64-bit random nonce prefix per container
 * make frame nonces unique. No compression or unbounded buffering.
 */
internal object BackupStreamCipher {
    private val magic = byteArrayOf(0x44, 0x4c, 0x50, 0x42, 0x02)
    private const val saltSize = 16
    private const val prefixSize = 8
    private const val tagSize = 16
    private const val frameSize = 64 * 1024
    private const val headerSize = 5 + saltSize + prefixSize
    private const val iterations = 600_000
    const val maxPlainBytes = 512L * 1024 * 1024 + 2L * 1024 * 1024 + 4
    const val maxContainerBytes = maxPlainBytes + ((maxPlainBytes / frameSize) + 2) * 20 + 64

    class KeyHeader internal constructor(internal val header: ByteArray, internal val key: ByteArray) : AutoCloseable {
        override fun close() { key.fill(0) }
    }

    fun create(password: CharArray): KeyHeader {
        require(password.size in 10..256)
        val random = SecureRandom()
        val salt = ByteArray(saltSize).also(random::nextBytes)
        val prefix = ByteArray(prefixSize).also(random::nextBytes)
        return KeyHeader(magic + salt + prefix, derive(password, salt))
    }

    /** Read the header only. The derived key is not authenticated until a frame is read. */
    fun open(source: InputStream, password: CharArray): KeyHeader {
        if (password.isEmpty() || password.size > 256) fail(BackupCipher.InvalidBackup.Kind.INTEGRITY)
        val header = readHeader(source)
        return KeyHeader(header, derive(password, header.copyOfRange(magic.size, magic.size + saltSize)))
    }

    fun writer(destination: OutputStream, secret: KeyHeader): Writer {
        destination.write(secret.header)
        return Writer(destination, secret)
    }

    /** Open a new read stream over the encrypted staged file, validating its header. */
    fun reader(source: InputStream, secret: KeyHeader): Reader {
        if (!readHeader(source).contentEquals(secret.header)) fail(BackupCipher.InvalidBackup.Kind.INTEGRITY)
        return Reader(source, secret)
    }

    private fun readHeader(source: InputStream): ByteArray {
        val header = ByteArray(headerSize)
        try { DataInputStream(source).readFully(header) }
        catch (_: EOFException) { fail(BackupCipher.InvalidBackup.Kind.FORMAT) }
        if (!header.copyOfRange(0, magic.size - 1).contentEquals(magic.copyOf(magic.size - 1)))
            fail(BackupCipher.InvalidBackup.Kind.FORMAT)
        if (header[magic.size - 1] != magic.last()) fail(BackupCipher.InvalidBackup.Kind.VERSION)
        return header
    }

    private fun derive(password: CharArray, salt: ByteArray): ByteArray {
        val keySpec = PBEKeySpec(password, salt, iterations, 256)
        return try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(keySpec).encoded }
        finally { keySpec.clearPassword() }
    }

    private fun transform(mode: Int, source: ByteArray, length: Int, index: Int, secret: KeyHeader): ByteArray {
        val nonce = ByteBuffer.allocate(12).put(secret.header, headerSize - prefixSize, prefixSize).putInt(index).array()
        val aad = ByteBuffer.allocate(headerSize + 8).put(secret.header).putInt(index).putInt(length).array()
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").run {
                init(mode, SecretKeySpec(secret.key, "AES"), GCMParameterSpec(tagSize * 8, nonce))
                updateAAD(aad)
                doFinal(source)
            }
        } catch (_: AEADBadTagException) {
            fail(BackupCipher.InvalidBackup.Kind.INTEGRITY)
        }
    }

    private fun fail(kind: BackupCipher.InvalidBackup.Kind): Nothing = throw BackupCipher.InvalidBackup(kind)

    class Writer internal constructor(destination: OutputStream, private val secret: KeyHeader) : OutputStream() {
        private val out = DataOutputStream(destination)
        private val buffer = ByteArray(frameSize)
        private var used = 0
        private var index = 0
        private var total = 0L
        private var finished = false

        override fun write(value: Int) { write(byteArrayOf(value.toByte()), 0, 1) }
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            check(!finished)
            require(offset >= 0 && length >= 0 && offset <= bytes.size - length)
            if (total + length > maxPlainBytes) throw IOException("Backup size limit")
            total += length
            var pos = offset
            var remaining = length
            while (remaining > 0) {
                val count = minOf(frameSize - used, remaining)
                bytes.copyInto(buffer, used, pos, pos + count)
                used += count
                pos += count
                remaining -= count
                if (used == frameSize) emit()
            }
        }

        /** Only the caller's success path writes the authenticated end marker. */
        fun finish() {
            check(!finished)
            if (used != 0) emit()
            emit() // zero-sized final frame (tag only)
            finished = true
            out.flush()
        }

        private fun emit() {
            val plaintext = buffer.copyOf(used)
            val encrypted = try { transform(Cipher.ENCRYPT_MODE, plaintext, used, index++, secret) }
                finally { plaintext.fill(0) }
            out.writeInt(used)
            out.write(encrypted)
            buffer.fill(0)
            used = 0
        }

        override fun flush() { out.flush() }
        override fun close() { buffer.fill(0); finished = true }
    }

    class Reader internal constructor(source: InputStream, private val secret: KeyHeader) : InputStream() {
        private val input = DataInputStream(source)
        private var plaintext = ByteArray(0)
        private var offset = 0
        private var index = 0
        private var total = 0L
        private var shortFrame = false
        private var done = false

        override fun read(): Int {
            if (!hasBytes()) return -1
            return plaintext[offset++].toInt() and 0xff
        }
        override fun read(bytes: ByteArray, start: Int, length: Int): Int {
            require(start >= 0 && length >= 0 && start <= bytes.size - length)
            if (length == 0) return 0
            if (!hasBytes()) return -1
            val count = minOf(length, plaintext.size - offset)
            plaintext.copyInto(bytes, start, offset, offset + count)
            offset += count
            return count
        }

        private fun hasBytes(): Boolean {
            if (offset < plaintext.size) return true
            plaintext.fill(0)
            if (done) return false
            val size = try { input.readInt() } catch (_: EOFException) {
                fail(BackupCipher.InvalidBackup.Kind.INTEGRITY)
            }
            if (size !in 0..frameSize || total + size > maxPlainBytes || (shortFrame && size != 0))
                fail(BackupCipher.InvalidBackup.Kind.FORMAT)
            val ciphertext = ByteArray(size + tagSize)
            try { input.readFully(ciphertext) } catch (_: EOFException) {
                fail(BackupCipher.InvalidBackup.Kind.INTEGRITY)
            }
            plaintext = transform(Cipher.DECRYPT_MODE, ciphertext, size, index++, secret)
            if (plaintext.size != size) fail(BackupCipher.InvalidBackup.Kind.INTEGRITY)
            offset = 0
            total += size
            if (size == 0) {
                if (input.read() != -1) fail(BackupCipher.InvalidBackup.Kind.INTEGRITY)
                done = true
                return false
            }
            shortFrame = size != frameSize
            return true
        }

        override fun close() { plaintext.fill(0); done = true; input.close() }
    }
}
