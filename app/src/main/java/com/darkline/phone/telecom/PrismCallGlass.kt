// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.graphics.BlendMode
import android.graphics.LinearGradient
import android.graphics.PorterDuff
import android.graphics.ComposeShader
import android.graphics.RenderEffect as PlatformEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/** One actual media layer behind a floating console; no screen readback, wallpaper
 * capture, secondary decoder, screenshots or sampled external app pixels. */
internal val LocalCallGlass = staticCompositionLocalOf { false }

@Composable
internal fun PrismCallBackdrop(modifier: Modifier, panelInRoot: Rect?, call: LiveCall,
    incoming: Boolean, privateIdentity: Boolean, bindings: CallScreenBindings) {
    val colors = MaterialTheme.colorScheme
    val amoled = colors.surface == Color.Black
    val deep = if (amoled) Color.Black else Color(0xFF151721)
    val glow = if (amoled) Color.Black else lerp(deep, colors.primary, .22f)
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
    val effect = remember(optical, rect, scale) {
        if (!optical || rect == null) null else runCatching {
            when {
                Build.VERSION.SDK_INT >= 33 -> CallLens33.create(rect, scale)
                Build.VERSION.SDK_INT >= 31 -> CallLens31.create(rect, scale)
                else -> null
            }?.asComposeRenderEffect()
        }.getOrNull()
    }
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

@RequiresApi(33)
private object CallLens33 {
    private const val AGSL = """
        uniform shader scene;
        uniform float4 panel;
        uniform float dp;
        half4 main(float2 p) {
            float2 center = (panel.xy + panel.zw) * 0.5;
            float2 ext = (panel.zw - panel.xy) * 0.5;
            float rad = min(32.0 * dp, min(ext.x, ext.y));
            float2 q = abs(p - center) - ext + rad;
            float sd = length(max(q,float2(0))) + min(max(q.x,q.y),0.0) - rad;
            if (sd >= 0.0) return scene.eval(p);
            // Edge curvature begins only near the actual measured panel boundary;
            // the center samples a soft 13-tap local blur of the original scene.
            float bend = smoothstep(-28.0*dp,-1.5*dp,sd);
            float2 radial = (p-center)/max(ext,float2(1));
            float2 at = p + radial*bend*10.0*dp;
            float r = 9.0*dp;
            half4 b = scene.eval(at)*0.20;
            b += scene.eval(at+float2(r,0))*0.09;
            b += scene.eval(at-float2(r,0))*0.09;
            b += scene.eval(at+float2(0,r))*0.09;
            b += scene.eval(at-float2(0,r))*0.09;
            b += scene.eval(at+float2(r,r)*0.72)*0.07;
            b += scene.eval(at+float2(r,-r)*0.72)*0.07;
            b += scene.eval(at+float2(-r,r)*0.72)*0.07;
            b += scene.eval(at+float2(-r,-r)*0.72)*0.07;
            b += scene.eval(at+float2(r*1.9,0))*0.04;
            b += scene.eval(at-float2(r*1.9,0))*0.04;
            b += scene.eval(at+float2(0,r*1.9))*0.04;
            b += scene.eval(at-float2(0,r*1.9))*0.04;
            // Blend across a 1.5 dp internal edge; the visible rim is drawn above
            // in Compose. No effect outside the glass or on live controls/text.
            half t = half(1.0-smoothstep(-1.5*dp,0.0,sd));
            return mix(scene.eval(p),b,t);
        }
    """
    fun create(rect: Rect, density: Float): PlatformEffect {
        val shader = RuntimeShader(AGSL).apply {
            setFloatUniform("panel", rect.left, rect.top, rect.right, rect.bottom)
            setFloatUniform("dp", density)
        }
        return PlatformEffect.createRuntimeShaderEffect(shader,"scene")
    }
}

/** Android 12 supports GPU local blur but not AGSL curvature. Composite a
 * geometric mask over the original layer, leaving the rest sharp. */
@RequiresApi(31)
private object CallLens31 {
    fun create(rect: Rect, density: Float): PlatformEffect {
        val transparent = android.graphics.Color.TRANSPARENT
        val white = android.graphics.Color.WHITE
        val edge = (2f*density).coerceAtLeast(1f)
        val fx = (edge/rect.width).coerceIn(.001f,.25f)
        val fy = (edge/rect.height).coerceIn(.001f,.25f)
        val xs = LinearGradient(rect.left,0f,rect.right,0f,
            intArrayOf(transparent,white,white,transparent), floatArrayOf(0f,fx,1f-fx,1f), Shader.TileMode.CLAMP)
        val ys = LinearGradient(0f,rect.top,0f,rect.bottom,
            intArrayOf(transparent,white,white,transparent), floatArrayOf(0f,fy,1f-fy,1f), Shader.TileMode.CLAMP)
        val mask = PlatformEffect.createShaderEffect(ComposeShader(xs,ys,PorterDuff.Mode.DST_IN))
        val blur = PlatformEffect.createBlurEffect(12f*density,12f*density,Shader.TileMode.CLAMP)
        val localBlur = PlatformEffect.createBlendModeEffect(mask,blur,BlendMode.SRC_IN)
        return PlatformEffect.createBlendModeEffect(PlatformEffect.createOffsetEffect(0f,0f),localBlur,BlendMode.SRC_OVER)
    }
}

/** Glass face, inside light and specular rim separate from the actual optical
 * backdrop. Foreground text/controls are never included in this draw layer. */
internal fun Modifier.prismCallMaterial(base: Color, tint: Color, optical: Boolean,
    cornerDp: Float = 32f, bright: Boolean): Modifier = drawWithCache {
    val radius = cornerDp.dp.toPx()
    val tintMix = lerp(base,tint, if (bright) .04f else .11f)
    val face = Brush.verticalGradient(0f to tintMix.copy(alpha = if (optical) .79f else 1f),
        .42f to base.copy(alpha = if (optical) .76f else 1f),
        1f to lerp(base,tint,.05f).copy(alpha = if (optical) .85f else 1f))
    val topLight = Brush.verticalGradient(
        0f to Color.White.copy(alpha = if (bright) .36f else .21f),
        .11f to tint.copy(alpha = .10f), .35f to Color.Transparent, 1f to Color.Transparent)
    val innerLight = Brush.radialGradient(
        colors = listOf(Color.White.copy(alpha=if(bright) .14f else .07f),Color.Transparent),
        center = Offset(size.width*.20f,size.height*.04f), radius = size.width*.72f)
    val rim = Brush.verticalGradient(0f to Color.White.copy(alpha=if(bright) .65f else .47f),
        .30f to Color.White.copy(alpha=.12f),.76f to tint.copy(alpha=.22f),1f to Color.White.copy(alpha=.22f))
    val edge = 1.dp.toPx()
    val half = edge*.5f
    onDrawWithContent {
        drawRoundRect(face, cornerRadius=CornerRadius(radius))
        if (optical) {
            drawRoundRect(topLight, cornerRadius=CornerRadius(radius))
            drawRoundRect(innerLight, cornerRadius=CornerRadius(radius))
            if (size.width>edge && size.height>edge) {
                drawRoundRect(rim, topLeft=Offset(half,half),size=Size(size.width-edge,size.height-edge),
                    cornerRadius=CornerRadius((radius-half).coerceAtLeast(0f)),style=Stroke(edge))
            }
        }
        drawContent()
    }
}
