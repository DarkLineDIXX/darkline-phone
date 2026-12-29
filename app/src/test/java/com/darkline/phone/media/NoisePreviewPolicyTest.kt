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
    @Test fun referenceIsDeterministicAndQuietWindowMeasurementRespondsToIntensity() {
        val first = NoisePreviewPolicy.reference()
        val second = NoisePreviewPolicy.reference()
        try {
            assertEquals(NoisePreviewPolicy.maxSamples, first.size)
            assertArrayEquals(first, second)
            assertArrayEquals(first, NoisePreviewPolicy.filter(first, 0))
            val zero = NoisePreviewPolicy.compareReference(0)
            val medium = NoisePreviewPolicy.compareReference(50)
            val strong = NoisePreviewPolicy.compareReference(100)
            assertEquals(0.0, zero.quietReductionDb, 0.000001)
            assertTrue(medium.quietReductionDb > 0.0)
            assertTrue(strong.quietReductionDb > medium.quietReductionDb)
            assertEquals(strong, NoisePreviewPolicy.compareReference(100))
        } finally { first.fill(0); second.fill(0) }
    }

    @Test fun suppliedVoiceIsNotModifiedAndUsesKnownNoiseOnlyGaps() {
        val voice = ShortArray(NoisePreviewPolicy.maxSamples) { i ->
            if (i in 4000 until 44000) (if (i % 2 == 0) 8000 else -8000).toShort() else 0
        }
        val snapshot = voice.copyOf()
        try {
            val mix = NoisePreviewPolicy.reference(voice)
            assertNotSame(voice, mix)
            assertArrayEquals(snapshot, voice)
            assertArrayEquals(mix, NoisePreviewPolicy.reference(voice))
            assertEquals(0.0, NoisePreviewPolicy.compareReference(0, voice).quietReductionDb, 0.000001)
            assertTrue(NoisePreviewPolicy.compareReference(100, voice).quietReductionDb > 0.0)
        } finally { voice.fill(0); snapshot.fill(0) }
    }

}
