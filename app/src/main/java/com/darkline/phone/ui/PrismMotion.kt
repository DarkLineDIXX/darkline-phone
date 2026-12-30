// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

internal val LocalPrismSceneProgress = staticCompositionLocalOf { 1f }

/**
 * Reveal only the current scene. No retained outgoing identity/actions, delayed
 * dispatch, layout interpolation or touch-area movement. Policy false snaps to
 * the fully legible resting state immediately, including mid-animation.
 */
@Composable
internal fun rememberPrismSceneMotion(key: Any?, enabled: Boolean): State<Float> {
    val animation = remember { Animatable(if (enabled) 0f else 1f) }
    LaunchedEffect(key, enabled) {
        if (!enabled) animation.snapTo(1f)
        else {
            animation.snapTo(0f)
            animation.animateTo(1f, tween(210, easing = FastOutSlowInEasing))
        }
    }
    // Do not wait for a coroutine to finish when accessibility/lock/proximity
    // disables motion. The visual result must be immediately final.
    val final = remember { androidx.compose.runtime.mutableFloatStateOf(1f) }
    return if (enabled) animation.asState() else final
}

/** Transition light lives behind the new controls and their readable labels. */
internal fun Modifier.prismSceneLight(progress: Float, tint: Color, bright: Boolean): Modifier = drawWithCache {
    val intensity = (1f-progress).coerceIn(0f,1f)
    val brush = Brush.verticalGradient(0f to Color.White.copy(alpha = intensity*(if(bright).19f else .24f)),
        .25f to tint.copy(alpha = intensity*.18f), .65f to Color.Transparent, 1f to Color.Transparent)
    val radius = 32.dp.toPx()
    onDrawWithContent {
        if (intensity > 0f) drawRoundRect(brush, cornerRadius = CornerRadius(radius))
        drawContent()
    }
}
