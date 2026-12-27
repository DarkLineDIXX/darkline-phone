package com.darkline.phone.media

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.sin

/** Brief synthetic user-interface tone, matching the selected answering signal. */
internal suspend fun previewAnswerSignal(freq: Int) = withContext(Dispatchers.IO) {
    val rate = 8_000
    val samples = ShortArray(1_200) { i ->
        (4_500.0 * sin(2.0 * PI * freq.coerceIn(650,1100) * i / rate)).toInt().toShort()
    }
    val player = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
        .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(samples.size * 2).build()
    try {
        check(player.write(samples, 0, samples.size) == samples.size) { "Could not load preview signal" }
        player.play()
        delay(180)
    } finally {
        runCatching { player.stop() }
        player.release()
    }
}
