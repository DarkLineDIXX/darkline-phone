// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import com.darkline.phone.ui.PrismLocalLens

/** One actual media layer behind a floating console; no screen readback, wallpaper
 * capture, secondary decoder, screenshots or sampled external app pixels. */
internal val LocalCallGlass = staticCompositionLocalOf { false }
internal val LocalCallOpticsReady = staticCompositionLocalOf { false }

@Composable
internal fun PrismCallBackdrop(modifier: Modifier, panelInRoot: Rect?, call: LiveCall,
    incoming: Boolean, privateIdentity: Boolean, bindings: CallScreenBindings,
    onEffectReady: (Boolean) -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    val amoled = colors.surface == Color.Black
    val plainLight = colors.surface.luminance() > .5f && (privateIdentity || !bindings.mediaPresent(call))
    val deep = if (plainLight || amoled) colors.surface else Color(0xFF151721)
    val glow = if (amoled) Color.Black else lerp(deep, colors.primary, if(plainLight) .07f else .22f)
    var layerBounds by remember { mutableStateOf<Rect?>(null) }
    val scale = LocalDensity.current.density
    val optical = LocalCallGlass.current
    val rect = remember(panelInRoot, layerBounds) {
        val panel = panelInRoot
        val layer = layerBounds
        if (panel == null || layer == null) null else {
            val local = Rect(panel.left-layer.left, panel.top-layer.top, panel.right-layer.left, panel.bottom-layer.top)
            local.takeIf { it.width > 4f && it.height > 4f }
        }
    }
    val material = colors.surfaceContainerHigh
    val light = colors.surface.luminance() > .5f
    val effect = remember(optical, rect, scale, material, light) {
        if (!optical || rect == null) null else runCatching {
            if (Build.VERSION.SDK_INT >= 31)
                PrismLocalLens.create(rect, scale, material, light, cornerDp = 32f, depth = true)?.asComposeRenderEffect()
            else null
        }.getOrNull()
    }
    SideEffect { onEffectReady(effect != null) }
    Box(modifier.onGloballyPositioned { layerBounds = it.boundsInRoot() }
        .testTag(if (effect != null) "prism_call_optical_backdrop" else "prism_call_plain_backdrop")
        .then(if (effect != null) Modifier.graphicsLayer { renderEffect = effect } else Modifier)
        .background(Brush.verticalGradient(listOf(glow, deep)))) {
        // Eligibility is checked before the composable is mounted; locking the device
        // removes the entire private-media subtree, including any GPU effect input.
        if (!privateIdentity) {
            Box(Modifier.fillMaxSize()) {
                bindings.portrait(call)
                if (incoming) bindings.incomingBackdrop(call)
            }
        }
    }
}

/** Keep red/green semantic controls legible while their material responds to press. */
internal fun Modifier.prismActionSheen(interaction: Float): Modifier = drawWithCache {
    val center=Offset(size.width*.30f,size.height*.08f)
    val sheen=Brush.radialGradient(colors=listOf(Color.White.copy(alpha=.15f+.14f*interaction),Color.Transparent),
        center=center,radius=size.width*.42f)
    val rim=Brush.verticalGradient(0f to Color.White.copy(alpha=.52f+.18f*interaction),
        .32f to Color.White.copy(alpha=.10f),.68f to Color.Transparent,1f to Color.Black.copy(alpha=.18f))
    val stroke=1.dp.toPx()
    val radius=(minOf(size.width,size.height)-stroke).coerceAtLeast(0f)*.5f
    onDrawWithContent {
        drawCircle(sheen)
        if(radius>0f)drawCircle(rim,radius=radius,style=Stroke(stroke))
        drawContent()
    }
}
