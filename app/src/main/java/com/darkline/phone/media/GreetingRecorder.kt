package com.darkline.phone.media

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean

internal class GreetingRecorder(private val context: Context) {
    private val stopRequested = AtomicBoolean(false)
    fun stop() { stopRequested.set(true) }

    suspend fun record(destination: File): Long = withContext(Dispatchers.IO) {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) throw SecurityException("Microphone permission unavailable")
        val rate = 16_000
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) throw IOException("Microphone format unavailable")
        val record = AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.MIC)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
            .setBufferSizeInBytes(maxOf(min, 4096)).build()
        var bytes = 0
        try {
            check(record.state == AudioRecord.STATE_INITIALIZED)
            RandomAccessFile(destination, "rw").use { out ->
                out.setLength(0)
                out.write(ByteArray(44))
                record.startRecording()
                check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                val buffer = ShortArray(1024)
                val block = ByteArray(buffer.size * 2)
                val maxSamples = rate * 30
                while (!stopRequested.get() && bytes / 2 < maxSamples) {
                    currentCoroutineContext().ensureActive()
                    val count = record.read(buffer, 0, minOf(buffer.size, maxSamples - bytes / 2), AudioRecord.READ_BLOCKING)
                    if (count <= 0) throw IOException("Unable to record greeting")
                    for (i in 0 until count) {
                        val sample = buffer[i].toInt()
                        block[i*2] = sample.toByte()
                        block[i*2+1] = (sample ushr 8).toByte()
                    }
                    out.write(block, 0, count * 2)
                    bytes += count * 2
                }
                if (bytes < rate / 2) throw IOException("Greeting is too short")
                out.seek(0)
                out.writeBytes("RIFF"); out.writeInt(Integer.reverseBytes(36 + bytes)); out.writeBytes("WAVE")
                out.writeBytes("fmt "); out.writeInt(Integer.reverseBytes(16)); out.writeShort(java.lang.Short.reverseBytes(1).toInt())
                out.writeShort(java.lang.Short.reverseBytes(1).toInt()); out.writeInt(Integer.reverseBytes(rate))
                out.writeInt(Integer.reverseBytes(rate * 2)); out.writeShort(java.lang.Short.reverseBytes(2).toInt())
                out.writeShort(java.lang.Short.reverseBytes(16).toInt()); out.writeBytes("data"); out.writeInt(Integer.reverseBytes(bytes))
            }
        } finally {
            runCatching { record.stop() }
            record.release()
        }
        bytes * 1000L / (rate * 2)
    }
}
