// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.media

import kotlin.math.sqrt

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
}
