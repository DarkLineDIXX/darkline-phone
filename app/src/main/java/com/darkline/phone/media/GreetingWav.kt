package com.darkline.phone.media

import java.io.File
import java.io.RandomAccessFile

/** Validate the historical PCM greeting format without decoding or contacting any service. */
internal fun validGreetingWav(file: File): Boolean = runCatching {
    RandomAccessFile(file, "r").use { wav ->
        fun tag() = ByteArray(4).also(wav::readFully).toString(Charsets.US_ASCII)
        fun u16() = java.lang.Short.reverseBytes(wav.readShort()).toInt() and 0xffff
        fun u32() = Integer.toUnsignedLong(Integer.reverseBytes(wav.readInt()))
        if (wav.length() !in 45L..(16L * 1024 * 1024) || tag() != "RIFF") return@use false
        val riffEnd = u32() + 8L
        if (riffEnd != wav.length() || tag() != "WAVE") return@use false
        var byteRate = 0L
        var bytesPerFrame = 0
        while (wav.filePointer + 8 <= riffEnd) {
            val type = tag()
            val size = u32()
            val payload = wav.filePointer
            val end = payload + size + (size % 2L)
            if (end > riffEnd) return@use false
            if (type == "fmt " && size >= 16) {
                val encoding = u16()
                val channels = u16()
                val rate = u32()
                val declaredBytes = u32()
                val alignment = u16()
                val bits = u16()
                if (encoding != 1 || channels !in 1..2 || rate !in 8_000L..48_000L || bits != 16 ||
                    alignment != channels * 2 || declaredBytes != rate * alignment) return@use false
                byteRate = declaredBytes
                bytesPerFrame = alignment
            } else if (type == "data") {
                return@use byteRate > 0 && size > 0 && size % bytesPerFrame == 0L && size <= byteRate * 30
            }
            wav.seek(end)
        }
        false
    }
}.getOrDefault(false)
