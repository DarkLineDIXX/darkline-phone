// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

class PrismDialMaterialContrastTest {
    private data class Face(val base: Color, val tint: Color, val text: Color, val bright: Boolean)
    private val faces = listOf(
        Face(Color(0xff272333), Color(0xff45405a), Color(0xffd0cbdc), false),
        Face(Color(0xff42306c), Color(0xffc4b4fb), Color(0xffefe7ff), false),
        Face(Color(0xff161616), Color(0xff293e5e), Color(0xffa9b6c5), false),
        Face(Color(0xff163a52), Color(0xff85d7f1), Color(0xffd3f2ff), false),
        Face(Color(0xffe9e4f0), Color(0xffd7c4f0), Color(0xff494454), true),
        Face(Color(0xffd6e4ff), Color(0xff315c96), Color(0xff102747), true),
        Face(Color(0xffe6eadf), Color(0xff537547), Color(0xff36402f), true),
    )

    @Test fun readableTextAcrossStaticAndOpticalDialFaces() {
        for (face in faces) for (strength in listOf(0f, .20f, .25f, .38f, .40f, .48f)) {
            val foreground = dialMaterialForeground(face.text, face.base, face.tint, face.bright, strength)
            val start = lerp(face.base, face.tint, if (face.bright) .04f else .11f)
            val end = lerp(face.base, face.tint, .05f)
            val peak = Color.White.copy(alpha = (if (face.bright) .30f else .22f) * strength)
            val inner = Color.White.copy(alpha = (if (face.bright) .14f else .08f) * strength)
            // Sample the surface gradient and each layer's strongest possible light.
            for (step in 0..20) {
                val background = if (step <= 10) lerp(start, face.base, step / 10f) else lerp(face.base, end, (step - 10) / 10f)
                val samples = listOf(background, inner.compositeOver(peak.compositeOver(background)),
                    inner.compositeOver(face.tint.copy(alpha = .12f * strength).compositeOver(background)))
                for (sample in samples) {
                    val a = foreground.compositeOver(sample).luminance().toDouble()
                    val b = sample.luminance().toDouble()
                    val contrast = (maxOf(a, b) + .05) / (minOf(a, b) + .05)
                    assertTrue("contrast $contrast (sheen $strength)", contrast >= 4.5)
                }
            }
        }
    }
}
