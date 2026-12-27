package com.darkline.phone.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GreetingWavTest {
    @Test fun acceptsCompletePcmGreeting() = fixture { file ->
        file.writeBytes(wav())
        assertTrue(validGreetingWav(file))
    }

    @Test fun rejectsTruncatedAndNonPcmInput() = fixture { file ->
        val complete = wav()
        file.writeBytes(complete.copyOf(complete.size - 1))
        assertFalse(validGreetingWav(file))
        file.writeBytes(wav(encoding = 3))
        assertFalse(validGreetingWav(file))
    }

    @Test fun boundsGreetingLength() = fixture { file ->
        file.writeBytes(wav(samples = 16000 * 31))
        assertFalse(validGreetingWav(file))
    }

    private fun fixture(body: (File) -> Unit) {
        val file = File.createTempFile("greeting-test", ".wav")
        try { body(file) } finally { file.delete() }
    }

    private fun wav(encoding: Int = 1, samples: Int = 2000): ByteArray {
        val dataSize = samples * 2
        val buf = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        fun tag(v: String) { buf.put(v.toByteArray(Charsets.US_ASCII)) }
        tag("RIFF")
        buf.putInt(dataSize + 36)
        tag("WAVE"); tag("fmt "); buf.putInt(16); buf.putShort(encoding.toShort())
        buf.putShort(1); buf.putInt(16000); buf.putInt(32000); buf.putShort(2); buf.putShort(16)
        tag("data"); buf.putInt(dataSize)
        return buf.array()
    }
}
