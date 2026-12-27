// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.data

import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Versioned outer envelope. Header bytes are authenticated as AES-GCM AAD. */
internal object BackupCipher {
    private val magic = byteArrayOf(0x44, 0x4c, 0x50, 0x42)
    private const val version: Byte = 1
    private const val saltBytes = 16
    private const val nonceBytes = 12
    private const val headerBytes = 4 + 1 + saltBytes + nonceBytes
    private const val tagBytes = 16
    private const val rounds = 600_000
    const val maxPayload = 2 * 1024 * 1024
    const val maxContainer = maxPayload + headerBytes + tagBytes

    data class InvalidBackup(val kind: Kind) : Exception(kind.name) {
        enum class Kind { FORMAT, VERSION, INTEGRITY }
    }

    fun encrypt(payload: ByteArray, password: CharArray): ByteArray {
        require(payload.isNotEmpty() && payload.size <= maxPayload)
        require(password.size in 10..256)
        val random = SecureRandom()
        val salt = ByteArray(saltBytes).also(random::nextBytes)
        val nonce = ByteArray(nonceBytes).also(random::nextBytes)
        val header = ByteBuffer.allocate(headerBytes).put(magic).put(version)
            .put(salt).put(nonce).array()
        return header + transform(Cipher.ENCRYPT_MODE, payload, password, salt, nonce, header)
    }

    fun decrypt(container: ByteArray, password: CharArray): ByteArray {
        if (container.size !in (headerBytes + tagBytes + 1)..maxContainer ||
            !container.copyOfRange(0, 4).contentEquals(magic)
        ) throw InvalidBackup(InvalidBackup.Kind.FORMAT)
        if (container[4] != version) throw InvalidBackup(InvalidBackup.Kind.VERSION)
        if (password.isEmpty() || password.size > 256) throw InvalidBackup(InvalidBackup.Kind.INTEGRITY)
        val header = container.copyOfRange(0, headerBytes)
        val salt = header.copyOfRange(5, 5 + saltBytes)
        val nonce = header.copyOfRange(5 + saltBytes, headerBytes)
        return try {
            transform(Cipher.DECRYPT_MODE, container.copyOfRange(headerBytes, container.size),
                password, salt, nonce, header)
        } catch (_: AEADBadTagException) {
            throw InvalidBackup(InvalidBackup.Kind.INTEGRITY)
        }
    }

    private fun transform(
        mode: Int, bytes: ByteArray, password: CharArray, salt: ByteArray,
        nonce: ByteArray, header: ByteArray,
    ): ByteArray {
        val kdf = PBEKeySpec(password, salt, rounds, 256)
        val key = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(kdf).encoded
        } finally { kdf.clearPassword() }
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").run {
                init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(tagBytes * 8, nonce))
                updateAAD(header)
                doFinal(bytes)
            }
        } finally { key.fill(0) }
    }
}
