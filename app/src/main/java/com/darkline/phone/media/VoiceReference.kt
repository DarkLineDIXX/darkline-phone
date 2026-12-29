// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.media

import android.content.Context
import android.util.Base64
import com.darkline.phone.R
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale

/**
 * Public-domain human Russian or English reading, 3 seconds mono signed 16-bit little-endian PCM at
 * 16 kHz. Exact source and excerpt attribution in docs/VOICE-REFERENCE.md. Nothing is
 * downloaded; integrity is checked before decoding. Caller owns and clears the sample.
 */
internal object VoiceReference {
    const val SHA256_RU = "8303a801867ba7a48a3facdf33247815bc643d05c656e808a79ffd3909769235"
    const val SHA256_EN = "d5f0c5ecc4c92f3c90fb1fdfe8bd88ad9686e5ea09806ef02371b6abc869ac56"
    private const val BYTES = NoisePreviewPolicy.maxSamples * 2
    private const val TEXT_BYTES = BYTES / 3 * 4

    fun load(context: Context, language: String = if (context.resources.configuration.locales[0].language == "ru") "ru" else "en"): ShortArray? {
        val isRussian = language == "ru"
        val resource = if (isRussian) R.raw.voice_ru_reference else R.raw.voice_en_reference
        val expected = if (isRussian) SHA256_RU else SHA256_EN
        val encoded = ByteArray(TEXT_BYTES)
        var pcm: ByteArray? = null
        return try {
            DataInputStream(context.resources.openRawResource(resource)).use {
                it.readFully(encoded)
                val trailing = it.read()
                require(trailing == -1 || (trailing == 10 && it.read() == -1)) { "Unexpected reference length" }
            }
            val bytes = Base64.decode(encoded, Base64.NO_WRAP).also { pcm = it }
            require(bytes.size == BYTES) { "Unexpected decoded reference length" }
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
            require(digest == expected) { "Reference integrity failed" }
            ShortArray(NoisePreviewPolicy.maxSamples).also {
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it)
            }
        } catch (_: Exception) { null }
        finally { encoded.fill(0); pcm?.fill(0) }
    }
}
