// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.media

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Verifies the bundled human voice fixture and exact repeatable mix, without audio playback,
 * microphone access, file storage or any real call. */
@RunWith(AndroidJUnit4::class)
class VoiceReferenceAndroidTest {
    @Test fun exactPublicDomainVoiceResourceDecodesAndMeasuresRepeatably() {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        for (language in listOf("ru", "en")) {
        val voice = requireNotNull(VoiceReference.load(c, language)) { "Bundled human voice integrity check failed" }
        try {
            assertEquals(NoisePreviewPolicy.maxSamples, voice.size)
            assertTrue(voice.take(4000).all { it == 0.toShort() })
            assertTrue(voice.takeLast(4000).all { it == 0.toShort() })
            assertTrue(voice.drop(4000).dropLast(4000).any { kotlin.math.abs(it.toInt()) > 100 })
            val first = NoisePreviewPolicy.reference(voice)
            val second = NoisePreviewPolicy.reference(voice)
            try {
                assertArrayEquals(first, second)
                assertEquals(0.0, NoisePreviewPolicy.compareReference(0, voice).quietReductionDb, 0.000001)
                val mid = NoisePreviewPolicy.compareReference(50, voice)
                val max = NoisePreviewPolicy.compareReference(100, voice)
                assertTrue(mid.quietReductionDb > 0.0)
                assertTrue(max.quietReductionDb > mid.quietReductionDb)
            } finally { first.fill(0); second.fill(0) }
        } finally { voice.fill(0) }
        }
    }
}
