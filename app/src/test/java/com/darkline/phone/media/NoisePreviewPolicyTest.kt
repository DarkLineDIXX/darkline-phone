package com.darkline.phone.media

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class NoisePreviewPolicyTest {
    @Test fun zeroStrengthPreservesExactSamplesAndInput() {
        val pcm = shortArrayOf(0, -32768, 32767, 17, -16)
        val result = NoisePreviewPolicy.filter(pcm, 0)
        assertArrayEquals(pcm, result)
        assertNotSame(pcm, result)
    }

    @Test fun strengthAttenuatesQuietFramesWithoutAmplifyingOrMutatingInput() {
        val pcm = ShortArray(6400) { index ->
            val level = if (index in 3200..4799) 9000 else 180
            (if (index % 2 == 0) level else -level).toShort()
        }
        val original = pcm.copyOf()
        val medium = NoisePreviewPolicy.filter(pcm, 50)
        val strong = NoisePreviewPolicy.filter(pcm, 100)
        assertArrayEquals(original, pcm)
        for (index in pcm.indices) assertTrue(abs(strong[index].toInt()) <= abs(pcm[index].toInt()))
        assertTrue(NoisePreviewPolicy.rms(strong, 1000, 1600) < NoisePreviewPolicy.rms(medium, 1000, 1600))
        assertTrue(NoisePreviewPolicy.rms(medium, 1000, 1600) < NoisePreviewPolicy.rms(pcm, 1000, 1600))
        assertTrue(NoisePreviewPolicy.rms(strong, 3700, 800) > NoisePreviewPolicy.rms(pcm, 3700, 800) * 0.95)
    }

    @Test fun boundedSampleSizeAndStrength() {
        assertArrayEquals(shortArrayOf(0), NoisePreviewPolicy.filter(shortArrayOf(0), 200))
        assertThrows(IllegalArgumentException::class.java) {
            NoisePreviewPolicy.filter(ShortArray(NoisePreviewPolicy.maxSamples + 1), 25)
        }
    }
}
