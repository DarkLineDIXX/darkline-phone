// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.media

import kotlin.math.sqrt
import kotlin.math.sin
import kotlin.math.PI
import kotlin.math.log10

/** Bounded, preview-only amplitude gate. It is not a modem or AI noise canceller. */
internal object NoisePreviewPolicy {
    const val sampleRate = 16_000
    const val seconds = 3
    const val maxSamples = sampleRate * seconds
    private const val frame = 320 // 20 ms

    fun rms(samples: ShortArray, offset: Int = 0, length: Int = samples.size): Double {
        if (length <= 0 || offset < 0 || offset + length > samples.size) return 0.0
        var sum = 0.0
        for (i in offset until offset + length) {
            val value = samples[i].toDouble() / 32768.0
            sum += value * value
        }
        return sqrt(sum / length)
    }

    fun filter(input: ShortArray, strength: Int): ShortArray {
        require(input.size <= maxSamples)
        val amount = strength.coerceIn(0, 100) / 100.0
        if (input.isEmpty() || amount == 0.0) return input.copyOf()
        val energy = (input.indices step frame).map { start ->
            rms(input, start, minOf(frame, input.size - start))
        }
        // Estimate the quietest quarter of this local sample. Soft-frame attenuation
        // is intentionally conservative and cannot increase signal magnitude.
        val sorted = energy.sorted()
        val floor = sorted[(sorted.size - 1) / 4].coerceIn(0.001, 0.06)
        val threshold = floor * 2.0
        var gain = 1.0
        return ShortArray(input.size) { index ->
            val level = energy[index / frame]
            val quiet = (1.0 - level / threshold).coerceIn(0.0, 1.0)
            val target = 1.0 - 0.9 * amount * quiet
            // Smooth between frames to avoid sharp clicks.
            gain += (target - gain) * 0.015
            (input[index] * gain).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    /** Deterministic non-musical noise added to either the validated public-domain human voice
     * fixture or, only if unavailable, original speech-like bursts. Known noise-only gaps are
     * exclusively for local amplitude-gate comparison. The caller owns and clears voice. */
    internal enum class Scene { Broadband, Street, Office }

    internal fun reference(voice: ShortArray? = null, scene: Scene = Scene.Broadband, noiseLevel: Int = 50): ShortArray {
        require(voice == null || voice.size == maxSamples)
        var seed = 0x54BD3A19
        var phase = 0.0
        var rumble = 0.0
        val noiseScale = noiseLevel.coerceIn(0, 100) / 50.0
        return ShortArray(maxSamples) { i ->
            // Signed overflow of an Int is intentional for the deterministic generator.
            seed = 1664525 * seed + 1013904223
            val broadband = ((seed ushr 16) / 32768.0 - 1.0) * 1200.0
            val t = i.toDouble() / sampleRate
            // Authored deterministic non-musical textures, not claims of measured street/office audio.
            rumble += .032 * (broadband - rumble)
            val noise = when (scene) {
                Scene.Broadband -> broadband
                Scene.Street -> broadband * .62 + rumble * (3.2 + 1.1 * sin(t * 3.4)) +
                    320.0 * sin(2 * PI * 47.0 * t)
                Scene.Office -> {
                    val tick = if (i % 5213 < 150) (1.0 - (i % 5213) / 150.0) * broadband * 2.4 else 0.0
                    broadband * .38 + rumble * 1.7 + 300.0 * sin(2 * PI * 60.0 * t) + tick
                }
            } * noiseScale
            val start = when {
                t >= 0.40 && t < 1.10 -> 0.40
                t >= 1.50 && t < 2.20 -> 1.50
                else -> -1.0
            }
            phase += 2.0 * PI * (113.0 + 11.0 * sin(t * 8.0)) / sampleRate
            val voiced = if (voice != null) voice[i].toDouble() else if (start >= 0.0) {
                val x = t - start
                val envelope = (x / 0.035).coerceIn(0.0, 1.0) * ((0.70 - x) / 0.045).coerceIn(0.0, 1.0)
                // Rough speech-like timbre, intentionally no words, melody, external samples or TTS.
                envelope * (sin(phase) * 6200.0 + sin(phase * 2.0) * 2000.0 + sin(phase * 3.0) * 900.0)
            } else 0.0
            (noise + voiced).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    internal data class ReferenceComparison(val quietBeforeDbfs: Double, val quietAfterDbfs: Double) {
        val quietReductionDb: Double get() = quietBeforeDbfs - quietAfterDbfs
    }

    /** Measure exactly the same known noise-only intervals before/after the local gate, not
     * perceived speech quality or SIM-call SNR. Skip attack/release edges. */
    internal fun compareReference(strength: Int, voice: ShortArray? = null, scene: Scene = Scene.Broadband,
                                  noiseLevel: Int = 50): ReferenceComparison {
        val before = reference(voice, scene, noiseLevel)
        val after = filter(before, strength)
        fun quietDbfs(data: ShortArray): Double {
            val intervals = if (voice != null) listOf(0.07 to 0.22, 2.85 to 2.97)
            else listOf(0.10 to 0.35, 1.22 to 1.44, 2.34 to 2.94)
            var sum = 0.0
            var count = 0
            for ((start, end) in intervals) {
                val a = (start * sampleRate).toInt()
                val b = (end * sampleRate).toInt()
                val e = rms(data, a, b - a)
                sum += e * e * (b - a)
                count += b - a
            }
            return 20.0 * log10(sqrt(sum / count).coerceAtLeast(1e-9))
        }
        return try { ReferenceComparison(quietDbfs(before), quietDbfs(after)) }
        finally { before.fill(0); after.fill(0) }
    }

}
