// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.media

import org.junit.Assert.*
import org.junit.Test

class NoiseScenePolicyTest {
    @Test fun deterministicScenesDifferAndZeroNoisePreservesVoice() {
        val voice = ShortArray(NoisePreviewPolicy.maxSamples) { (it % 201 - 100).toShort() }
        val a = NoisePreviewPolicy.reference(voice, NoisePreviewPolicy.Scene.Street, 65)
        val b = NoisePreviewPolicy.reference(voice, NoisePreviewPolicy.Scene.Street, 65)
        val office = NoisePreviewPolicy.reference(voice, NoisePreviewPolicy.Scene.Office, 65)
        assertArrayEquals(a, b)
        assertFalse(a.contentEquals(office))
        assertArrayEquals(voice, NoisePreviewPolicy.reference(voice, NoisePreviewPolicy.Scene.Office, 0))
        assertArrayEquals(a, NoisePreviewPolicy.filter(a, 0))
    }

    @Test fun sceneComparisonsAreFinite() {
        NoisePreviewPolicy.Scene.entries.forEach { scene ->
            val result = NoisePreviewPolicy.compareReference(75, null, scene, 60)
            assertTrue(result.quietBeforeDbfs.isFinite())
            assertTrue(result.quietAfterDbfs.isFinite())
            assertTrue(result.quietReductionDb >= -0.001)
        }
    }
}
