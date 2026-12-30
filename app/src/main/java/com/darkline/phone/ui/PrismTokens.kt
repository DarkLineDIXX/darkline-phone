// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import androidx.compose.material3.Typography
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Shared Prism measures. Values are dp/sp, not hard pixel constraints: the
 * actual Android density and the owner's font scale remain authoritative. */
internal object PrismTokens {
    val space4=4.dp
    val space8=8.dp
    val space12=12.dp
    val space16=16.dp
    val space24=24.dp
    val space32=32.dp
    val minTarget=48.dp
    const val pressMillis=100
    const val transitionMillis=180
}

/** Ordinary rows and supporting copy across Prism share a typographic rhythm.
 * Keep the platform's compact metadata/label roles, and never force FontFamily
 * or replace the actual Android font scale. */
internal fun prismTypography(): Typography {
    val platform=Typography()
    return platform.copy(
        bodyLarge=platform.bodyLarge.copy(fontSize=17.sp,lineHeight=22.sp),
        bodyMedium=platform.bodyMedium.copy(fontSize=14.sp,lineHeight=20.sp),
        titleMedium=platform.titleMedium.copy(fontSize=17.sp,lineHeight=22.sp),
    )
}

/** Work against the composed opaque color. Material's semantic color stays
 * preferred; a neutral high-contrast role is used only if the palette's
 * blended surface does not meet its target. */
internal fun prismContrast(preferred:Color,background:Color,fallback:Color,minRatio:Double):Color {
    fun ratio(fg:Color):Double {
        val a=fg.compositeOver(background).luminance().toDouble()
        val b=background.luminance().toDouble()
        return (maxOf(a,b)+.05)/(minOf(a,b)+.05)
    }
    return when {
        ratio(preferred)>=minRatio->preferred
        ratio(fallback)>=minRatio->fallback
        ratio(Color.White)>=ratio(Color.Black)->Color.White
        else->Color.Black
    }
}
