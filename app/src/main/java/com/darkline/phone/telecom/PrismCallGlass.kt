// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.graphics.BlendMode
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlin.math.ceil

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
    val material = colors.surfaceContainerHigh
    val light = colors.surface.luminance() > .5f
    val effect = remember(optical, rect, scale, material, light) {
        if (!optical || rect == null) null else runCatching {
            when {
                Build.VERSION.SDK_INT >= 33 -> CallLens33.create(rect, scale, material, light)
                Build.VERSION.SDK_INT >= 31 -> CallLens31.create(rect, scale)
                else -> null
            }?.asComposeRenderEffect()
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

@RequiresApi(33)
private object CallLens33 {
    // Distort only the rounded rim. The platform's actual Gaussian kernel then
    // blurs this once-rendered local scene; no sparse repeated texture taps that
    // turn regular detail into striped ghost images.
    private const val REFRACTION = """
        uniform shader scene;
        uniform float4 panel;
        uniform float dp;
        half4 main(float2 p) {
            float2 center=(panel.xy+panel.zw)*0.5;
            float2 ext=(panel.zw-panel.xy)*0.5;
            float rad=min(32.0*dp,min(ext.x,ext.y));
            float2 q=abs(p-center)-ext+rad;
            float sd=length(max(q,float2(0)))+min(max(q.x,q.y),0.0)-rad;
            if(sd>=0.0)return scene.eval(p);
            float bend=smoothstep(-30.0*dp,-2.0*dp,sd);
            float2 radial=(p-center)/max(ext,float2(1));
            return scene.eval(p+radial*bend*13.0*dp);
        }
    """
    // Adaptive tint reacts to the blurred LOCAL source: bright backgrounds
    // are dimmed more under dark glass, dark backgrounds lifted under light glass.
    private const val ADAPT = """
        uniform shader scene;
        uniform float4 tone;
        uniform float bright;
        half4 main(float2 p) {
            half4 c=scene.eval(p);
            float y=dot(float3(c.rgb),float3(0.2126,0.7152,0.0722));
            float contrastDemand=mix(smoothstep(0.22,0.92,y),
                smoothstep(0.12,0.85,1.0-y),bright);
            float opacity=0.10+0.60*contrastDemand;
            half3 rgb=half3(mix(float3(c.rgb),tone.rgb,opacity));
            return half4(rgb,c.a);
        }
    """
    private const val ROUND_MASK = """
        uniform float4 panel;
        uniform float dp;
        half4 main(float2 p) {
            float2 center=(panel.xy+panel.zw)*0.5;
            float2 ext=(panel.zw-panel.xy)*0.5;
            float rad=min(32.0*dp,min(ext.x,ext.y));
            float2 q=abs(p-center)-ext+rad;
            float sd=length(max(q,float2(0)))+min(max(q.x,q.y),0.0)-rad;
            half a=half(1.0-smoothstep(-1.5*dp,0.0,sd));
            return half4(a,a,a,a);
        }
    """
    private fun roundedShader(source: String, rect: Rect, density: Float): RuntimeShader =
        RuntimeShader(source).apply {
            setFloatUniform("panel",rect.left,rect.top,rect.right,rect.bottom)
            setFloatUniform("dp",density)
        }

    fun create(rect: Rect, density: Float, material: Color, light: Boolean): PlatformEffect {
        val refracted = PlatformEffect.createRuntimeShaderEffect(roundedShader(REFRACTION,rect,density),"scene")
        // Android GPU Gaussian blur is separable and optimized. Input is the
        // local RenderNode itself, with one real photo/video decoder in composition.
        val blurred = PlatformEffect.createBlurEffect(13f*density,13f*density,refracted,Shader.TileMode.CLAMP)
        val adaptive = RuntimeShader(ADAPT).apply {
            setFloatUniform("tone",material.red,material.green,material.blue,1f)
            setFloatUniform("bright",if(light)1f else 0f)
        }
        val adapted = PlatformEffect.createChainEffect(
            PlatformEffect.createRuntimeShaderEffect(adaptive,"scene"),blurred)
        val mask = PlatformEffect.createShaderEffect(roundedShader(ROUND_MASK,rect,density))
        return localLens(mask,adapted)
    }
}

/** Android 12 supports GPU Gaussian blur but not AGSL curvature. Use an alpha-only
 * geometry mask drawn once per stable panel bounds, never an image/screenshot. */
@RequiresApi(31)
private object CallLens31 {
    fun create(rect: Rect, density: Float): PlatformEffect {
        val width=ceil(rect.width).toInt().coerceIn(1,1024)
        val height=ceil(rect.height).toInt().coerceIn(1,1024)
        val sx=rect.width/width;val sy=rect.height/height
        val maskBitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
        val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{color=android.graphics.Color.WHITE}
        Canvas(maskBitmap).drawRoundRect(0f,0f,width.toFloat(),height.toFloat(),
            (32f*density/sx).coerceAtMost(width/2f),(32f*density/sy).coerceAtMost(height/2f),paint)
        val maskShader=BitmapShader(maskBitmap,Shader.TileMode.DECAL,Shader.TileMode.DECAL).apply{
            setLocalMatrix(Matrix().apply{setScale(sx,sy);postTranslate(rect.left,rect.top)})
        }
        val mask=PlatformEffect.createShaderEffect(maskShader)
        val blur=PlatformEffect.createBlurEffect(13f*density,13f*density,Shader.TileMode.CLAMP)
        return localLens(mask,blur)
    }
}

@RequiresApi(31)
private fun localLens(mask: PlatformEffect, optical: PlatformEffect): PlatformEffect {
    val inside=PlatformEffect.createBlendModeEffect(mask,optical,BlendMode.SRC_IN)
    // Same RenderNode input branches; outside retains original pixels exactly.
    return PlatformEffect.createBlendModeEffect(PlatformEffect.createOffsetEffect(0f,0f),inside,BlendMode.SRC_OVER)
}

/** Glass face, inside light and specular rim separate from the actual optical
 * backdrop. Foreground text/controls are never included in this draw layer. */
internal fun Modifier.prismCallMaterial(base: Color, tint: Color, optical: Boolean,
    cornerDp: Float = 32f, bright: Boolean, interaction: Float = 0f,
    lightX: Float = .20f, selected: Boolean = false, reveal: Float = 1f): Modifier = drawWithCache {
    val radius = cornerDp.dp.toPx()
    val tintMix = lerp(base,tint, if (bright) .04f else .11f)
    val adaptive = optical && Build.VERSION.SDK_INT >= 33
    // On AGSL devices the actual backdrop already adapts to local luminance.
    // Expose that optical depth instead of hiding it under opaque plastic.
    val topOpacity = when { !optical -> 1f; selected -> .90f; adaptive -> .55f; else -> .76f }
    val middleOpacity = when { !optical -> 1f; selected -> .84f; adaptive -> .47f; else -> .72f }
    val bottomOpacity = when { !optical -> 1f; selected -> .92f; adaptive -> .68f; else -> .83f }
    fun opacity(target:Float)=1f+(target-1f)*reveal.coerceIn(0f,1f)
    val face = Brush.verticalGradient(0f to tintMix.copy(alpha=opacity(topOpacity)),
        .42f to base.copy(alpha=opacity(middleOpacity)),
        1f to lerp(base,tint,.05f).copy(alpha=opacity(bottomOpacity)))
    val topLight = Brush.verticalGradient(
        0f to Color.White.copy(alpha = (if (bright) .30f else .22f)+.17f*interaction),
        .13f to tint.copy(alpha = .12f+.10f*interaction), .35f to Color.Transparent, 1f to Color.Transparent)
    val innerLight = Brush.radialGradient(
        colors = listOf(Color.White.copy(alpha=(if(bright) .14f else .08f)+.20f*interaction),Color.Transparent),
        center = Offset(size.width*lightX.coerceIn(.05f,.95f),size.height*.04f), radius = size.width*.72f)
    val rim = Brush.verticalGradient(0f to Color.White.copy(alpha=(if(bright) .56f else .48f)+.22f*interaction),
        .30f to Color.White.copy(alpha=.12f+.16f*interaction),.76f to tint.copy(alpha=.24f),1f to Color.White.copy(alpha=.24f))
    val edge = 1.dp.toPx()
    val half = edge*.5f
    onDrawWithContent {
        drawRoundRect(face, cornerRadius=CornerRadius(radius))
        if (optical) {
            drawRoundRect(topLight, cornerRadius=CornerRadius(radius),alpha=reveal.coerceIn(0f,1f))
            drawRoundRect(innerLight, cornerRadius=CornerRadius(radius),alpha=reveal.coerceIn(0f,1f))
            if (size.width>edge && size.height>edge) {
                drawRoundRect(rim, topLeft=Offset(half,half),size=Size(size.width-edge,size.height-edge),
                    cornerRadius=CornerRadius((radius-half).coerceAtLeast(0f)),style=Stroke(edge),alpha=reveal.coerceIn(0f,1f))
            }
        }
        drawContent()
    }
}

/** Keep red/green semantic controls legible while their material responds to press. */
internal fun Modifier.prismActionSheen(interaction: Float): Modifier = drawWithCache {
    val sheen=Brush.radialGradient(colors=listOf(Color.White.copy(alpha=.12f+.14f*interaction),Color.Transparent),
        center=Offset(size.width*.32f,size.height*.08f),radius=size.width*.78f)
    onDrawWithContent { drawCircle(sheen);drawContent() }
}
