// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.media

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Shared on-disk format for independently authenticated, fixed-size audio file chunks. */
internal object RecordingChunkFormat {
    const val MAGIC = 0x444C5631
    const val CHUNK = 64 * 1024
    const val IV_LENGTH = 12
    const val TAG_BYTES = 16
    const val HEADER = 12L

    fun encryptedSize(length: Long): Long {
        require(length in 1L..(128L * 1024 * 1024))
        val chunks = (length - 1) / CHUNK + 1
        return HEADER + length + chunks * (IV_LENGTH + TAG_BYTES)
    }

    fun offset(index: Int): Long = HEADER + index.toLong() * (CHUNK + IV_LENGTH + TAG_BYTES)

    fun aad(context: String, length: Long, index: Int): ByteArray =
        ByteBuffer.allocate(12 + context.toByteArray(Charsets.UTF_8).size)
            .putLong(length).putInt(index).put(context.toByteArray(Charsets.UTF_8)).array()
}

/**
 * Bounded random-access decryption for a recording player. No plaintext file is created.
 * The caller provides a live permission guard, which is checked even on a cached chunk.
 */
internal class EncryptedRecordingReader(
    file: File,
    val length: Long,
    private val key: SecretKey,
    private val context: String,
    private val guard: () -> Unit
) : AutoCloseable {
    private val reader = RandomAccessFile(file, "r")
    private var cachedIndex = -1
    private var cached = ByteArray(0)
    private var closed = false

    init {
        try {
            guard()
            if (reader.readInt() != RecordingChunkFormat.MAGIC || reader.readLong() != length ||
                reader.length() != RecordingChunkFormat.encryptedSize(length)) throw IOException("Corrupt encrypted recording")
        } catch (e: Exception) {
            runCatching { reader.close() }
            throw e
        }
    }

    private fun chunk(index: Int): ByteArray {
        guard()
        if (cachedIndex == index) return cached
        val position = index.toLong() * RecordingChunkFormat.CHUNK
        require(position in 0 until length)
        val count = minOf(RecordingChunkFormat.CHUNK.toLong(), length-position).toInt()
        reader.seek(RecordingChunkFormat.offset(index))
        val iv = ByteArray(RecordingChunkFormat.IV_LENGTH).also(reader::readFully)
        val ciphertext = ByteArray(count + RecordingChunkFormat.TAG_BYTES).also(reader::readFully)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        cipher.updateAAD(RecordingChunkFormat.aad(context,length,index))
        val decoded = cipher.doFinal(ciphertext)
        cached.fill(0)
        cached = decoded
        cachedIndex = index
        return cached
    }

    @Synchronized fun readAt(position: Long, destination: ByteArray, offset: Int, size: Int): Int {
        check(!closed) { "Recording playback closed" }
        guard()
        require(position >= 0 && size >= 0 && offset >= 0 && offset <= destination.size-size)
        if (size == 0) return 0
        if (position >= length) return -1
        val count = minOf(size.toLong(),length-position).toInt()
        var copied = 0
        try {
            while (copied < count) {
                val absolute = position+copied
                val data = chunk((absolute / RecordingChunkFormat.CHUNK).toInt())
                val from = (absolute % RecordingChunkFormat.CHUNK).toInt()
                val take = minOf(data.size-from,count-copied)
                data.copyInto(destination,offset+copied,from,from+take)
                copied += take
            }
            guard()
            return copied
        } catch (e: Exception) {
            // Do not leave part of a failed authenticated read in the caller's output buffer.
            destination.fill(0,offset,offset+copied)
            cached.fill(0)
            cached = ByteArray(0)
            cachedIndex = -1
            throw e
        }
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        cached.fill(0)
        cached = ByteArray(0)
        runCatching { reader.close() }
    }
}
