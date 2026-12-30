// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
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
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import com.darkline.phone.BuildConfig
import androidx.annotation.RequiresApi
import androidx.compose.runtime.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlin.math.ceil

/** One observable render policy per themed composition, never per list row.
 * No wallpaper/other-window pixels, bitmap screenshots or system overlays. */
@Immutable
internal data class PrismRenderPolicy(
    val mode: String = "off",
    val apiLevel: Int = 29,
    val powerSave: Boolean = true,
    val lowRam: Boolean = true,
    val touchExploration: Boolean = true,
    val systemAnimators: Boolean = false,
) {
    val motionEnabled: Boolean
        get()=mode=="auto" && !powerSave && !lowRam && !touchExploration && systemAnimators
    val opticsEnabled: Boolean get()=motionEnabled && apiLevel>=31
    val sheenEnabled: Boolean get()=opticsEnabled
}

internal val LocalPrismRenderPolicy = staticCompositionLocalOf { PrismRenderPolicy() }

/** The theme owns the only preferences observer and supplies the validated mode.
 * Device state is observed once at this root. Unknown services or failed
 * observer registration choose the same geometry, opaque material, and no motion. */
@Composable
internal fun ProvidePrismRenderPolicy(mode:String,content:@Composable ()->Unit) {
    val c=LocalContext.current.applicationContext
    val pm=remember(c){c.getSystemService(PowerManager::class.java)}
    val am=remember(c){c.getSystemService(AccessibilityManager::class.java)}
    val lowRam=remember(c){c.getSystemService(ActivityManager::class.java)?.isLowRamDevice!=false}
    var saver by remember(pm){mutableStateOf(pm?.isPowerSaveMode!=false)}
    var access by remember(am){mutableStateOf(am?.isTouchExplorationEnabled!=false)}
    fun systemAllowsMotion():Boolean=runCatching{
        Settings.Global.getFloat(c.contentResolver,Settings.Global.ANIMATOR_DURATION_SCALE,1f)>0f &&
            ValueAnimator.areAnimatorsEnabled()
    }.getOrDefault(false)
    var animators by remember{ mutableStateOf(systemAllowsMotion()) }
    DisposableEffect(c,pm,am){
        val receiver=object:BroadcastReceiver(){
            override fun onReceive(context:Context?,intent:Intent?){saver=pm?.isPowerSaveMode!=false}
        }
        val powerRegistered=runCatching{
            ContextCompat.registerReceiver(c,receiver,IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED);true
        }.getOrDefault(false)
        if(!powerRegistered)saver=true
        val listener=AccessibilityManager.TouchExplorationStateChangeListener{access=it}
        val accessRegistered=runCatching{am?.addTouchExplorationStateChangeListener(listener)==true}.getOrDefault(false)
        if(!accessRegistered)access=true
        val observer=object:ContentObserver(Handler(Looper.getMainLooper())){
            override fun onChange(selfChange:Boolean){animators=systemAllowsMotion()}
        }
        val animatorRegistered=runCatching{
            c.contentResolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),false,observer);true
        }.getOrDefault(false)
        if(!animatorRegistered)animators=false
        onDispose{
            if(powerRegistered)runCatching{c.unregisterReceiver(receiver)}
            if(accessRegistered)runCatching{am?.removeTouchExplorationStateChangeListener(listener)}
            if(animatorRegistered)runCatching{c.contentResolver.unregisterContentObserver(observer)}
        }
    }
    val policy=PrismRenderPolicy(mode=mode,apiLevel=Build.VERSION.SDK_INT,powerSave=saver,lowRam=lowRam,
        touchExploration=access,systemAnimators=animators)
    CompositionLocalProvider(LocalPrismRenderPolicy provides policy,content=content)
}

/** Home browse materials are optically eligible only in a resumed, unlocked,
 * interactive window. This is a home-specific gate; the call screen separately
 * handles anonymized lock-screen material and its own media eligibility. */
@Composable
internal fun rememberHomeLocalOpticsAllowed(activity:MainActivity):PrismHomeOpticsPermit{
    val keyguard=remember(activity){activity.getSystemService(KeyguardManager::class.java)}
    val power=remember(activity){activity.getSystemService(PowerManager::class.java)}
    fun unlocked():Boolean=runCatching{
        power?.isInteractive==true && keyguard?.isDeviceLocked==false && keyguard?.isKeyguardLocked==false
    }.getOrDefault(false)
    fun eligible():Boolean=activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)&&unlocked()
    val permit=remember(activity){PrismHomeOpticsPermit(activity,eligible())}
    DisposableEffect(activity,keyguard,power){
        val observer=LifecycleEventObserver{_,event->
            permit.update(when(event){
                Lifecycle.Event.ON_RESUME->unlocked()
                Lifecycle.Event.ON_PAUSE,Lifecycle.Event.ON_STOP,Lifecycle.Event.ON_DESTROY->false
                else->eligible()
            })
        }
        val receiver=object:BroadcastReceiver(){
            override fun onReceive(context:Context?,intent:Intent?){
                permit.update(if(intent?.action==Intent.ACTION_SCREEN_OFF)false else eligible())
            }
        }
        val filter=IntentFilter().apply{addAction(Intent.ACTION_SCREEN_OFF);addAction(Intent.ACTION_SCREEN_ON);addAction(Intent.ACTION_USER_PRESENT)}
        val registered=runCatching{
            ContextCompat.registerReceiver(activity,receiver,filter,ContextCompat.RECEIVER_NOT_EXPORTED);true
        }.getOrDefault(false)
        activity.homeOpticalPermit=permit
        if(registered){activity.lifecycle.addObserver(observer);permit.update(eligible())}else permit.update(false)
        onDispose{
            permit.update(false)
            if(activity.homeOpticalPermit===permit)activity.homeOpticalPermit=null
            if(registered){
                activity.lifecycle.removeObserver(observer)
                runCatching{activity.unregisterReceiver(receiver)}
            }
        }
    }
    return permit
}

/** The actual draw-time permission gate, not a saved/user-visible diagnostic.
 * Lifecycle denial is synchronous even if Compose has not recomposed yet.
 * Debug-only counters contain no source pixels/text, and are never persisted or
 * exported: disposable instrumentation verifies that these exact branches do
 * not execute while paused, screen-off/locked, or on the secure archive. */
@Stable
internal class PrismHomeOpticsPermit(private val activity:MainActivity,initial:Boolean){
    private var allowed by mutableStateOf(initial)
    var debugRecords:Long=0;private set
    var debugDraws:Long=0;private set
    fun update(value:Boolean){allowed=value}
    fun canSample():Boolean=allowed && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    fun record(block:()->Unit):Boolean{
        if(!canSample())return false
        block()
        if(BuildConfig.DEBUG)debugRecords++
        return true
    }
    fun draw(block:()->Unit):Boolean{
        if(!canSample())return false
        block()
        if(BuildConfig.DEBUG)debugDraws++
        return true
    }
}

/** Numeric layout-only introspection used to verify the physical browse viewport
 * while a sheet covers it. Custom semantics is not spoken, contains no row data,
 * IDs, text, account information or numbers, and is never exported by the app. */
internal val PrismBrowseMetricsKey=SemanticsPropertyKey<String>("PrismBrowseMetrics")
internal fun Modifier.prismBrowseMetrics(state:LazyListState?):Modifier =
    if(state==null)this else semantics {
        val layout=state.layoutInfo
        this[PrismBrowseMetricsKey]="${state.firstVisibleItemIndex},${state.firstVisibleItemScrollOffset},"+
            "${layout.totalItemsCount},${layout.viewportSize.width},${layout.viewportSize.height}"
    }

/** The input is a caller-owned local RenderNode. No capture, readback, or image
 * export. This returns null for unsupported/invalid geometry, preserving opaque fallback.
 * The call-rim default stays the same as the independently verified 32dp lens. */
internal object PrismLocalLens {
    @RequiresApi(31)
    fun create(rect:Rect,density:Float,material:Color,light:Boolean,cornerDp:Float=32f,depth:Boolean=false):PlatformEffect? =
        if(rect.width<=4f || rect.height<=4f || density<=0f || cornerDp<0f) null else runCatching {
            when {
                Build.VERSION.SDK_INT>=33 -> PrismLens33.create(rect,density,material,light,cornerDp,depth)
                Build.VERSION.SDK_INT>=31 -> PrismLens31.create(rect,density,cornerDp)
                else -> null
            }
        }.getOrNull()
}

@RequiresApi(33)
private object PrismLens33 {
    // Distort only the rounded rim. The platform's actual Gaussian kernel then
    // blurs this once-rendered local scene; no sparse repeated texture taps that
    // turn regular detail into striped ghost images.
    private const val REFRACTION = """
        uniform shader scene;
        uniform float4 panel;
        uniform float dp;
        uniform float cornerDp;
        half4 main(float2 p) {
            float2 center=(panel.xy+panel.zw)*0.5;
            float2 ext=(panel.zw-panel.xy)*0.5;
            float rad=min(cornerDp*dp,min(ext.x,ext.y));
            float2 q=abs(p-center)-ext+rad;
            float sd=length(max(q,float2(0)))+min(max(q.x,q.y),0.0)-rad;
            if(sd>=0.0)return scene.eval(p);
            float edgeBand=min(30.0*dp,min(ext.x,ext.y)*0.9);
            float bend=smoothstep(-edgeBand,-2.0*dp,sd);
            float2 radial=(p-center)/max(ext,float2(1));
            float bendDistance=min(13.0*dp,min(ext.x,ext.y)*0.5);
            return scene.eval(p+radial*bend*bendDistance);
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
        uniform float cornerDp;
        half4 main(float2 p) {
            float2 center=(panel.xy+panel.zw)*0.5;
            float2 ext=(panel.zw-panel.xy)*0.5;
            float rad=min(cornerDp*dp,min(ext.x,ext.y));
            float2 q=abs(p-center)-ext+rad;
            float sd=length(max(q,float2(0)))+min(max(q.x,q.y),0.0)-rad;
            half a=half(1.0-smoothstep(-1.5*dp,0.0,sd));
            return half4(a,a,a,a);
        }
    """
    private fun roundedShader(source: String, rect: Rect, density: Float, cornerDp: Float): RuntimeShader =
        RuntimeShader(source).apply {
            setFloatUniform("panel",rect.left,rect.top,rect.right,rect.bottom)
            setFloatUniform("dp",density)
            setFloatUniform("cornerDp",cornerDp)
        }


    // The optical core is blurred once, while the thin annulus samples a
    // separately softened local scene after refraction. This preserves curved
    // edge detail rather than smearing it through the core's Gaussian kernel.
    // All branch input is the same private local render node; no readback.
    private const val DEPTH_EDGE = """
        uniform shader scene;
        uniform float4 panel;
        uniform float dp;
        uniform float cornerDp;
        half4 main(float2 p) {
            float2 center=(panel.xy+panel.zw)*0.5;
            float2 ext=(panel.zw-panel.xy)*0.5;
            float rad=min(cornerDp*dp,min(ext.x,ext.y));
            float2 q=abs(p-center)-ext+rad;
            float sd=length(max(q,float2(0)))+min(max(q.x,q.y),0.0)-rad;
            float2 outward=(p-center)/max(ext,float2(1));
            float bend=smoothstep(-18.0*dp,-3.0*dp,sd);
            float disp=min(12.0*dp,min(ext.x,ext.y)*0.26);
            return scene.eval(p+outward*bend*disp);
        }
    """
    private const val DEPTH_ANNULUS = """
        uniform float4 panel;
        uniform float dp;
        uniform float cornerDp;
        half4 main(float2 p) {
            float2 center=(panel.xy+panel.zw)*0.5;
            float2 ext=(panel.zw-panel.xy)*0.5;
            float rad=min(cornerDp*dp,min(ext.x,ext.y));
            float2 q=abs(p-center)-ext+rad;
            float sd=length(max(q,float2(0)))+min(max(q.x,q.y),0.0)-rad;
            float band=min(18.0*dp,min(ext.x,ext.y)*0.45);
            half a=half(smoothstep(-band,-5.0*dp,sd)*(1.0-smoothstep(-1.5*dp,0.0,sd)));
            return half4(a,a,a,a);
        }
    """
    // Bound output lightness before the foreground face. Preserve the source's
    // color differences and local lightness rather than converging all pixels
    // to a single palette tone. Conservative luma limits protect the semantic
    // content at either brightness; foreground text never enters this shader.
    private const val DEPTH_TONE = """
        uniform shader scene;
        uniform float4 tone;
        uniform float bright;
        half4 main(float2 p) {
            half4 c=scene.eval(p);
            float3 src=float3(c.rgb);
            float y=dot(src,float3(0.2126,0.7152,0.0722));
            float target=mix(min(0.46,0.10+0.42*y),0.56+0.37*y,bright);
            float3 chroma=src-float3(y);
            float3 tinted=float3(target)+mix(0.52,0.34,bright)*chroma;
            float3 rgb=mix(tinted,tone.rgb,0.09);
            return half4(half3(clamp(rgb,0.0,1.0)),c.a);
        }
    """
    private fun depthEffect(rect:Rect,density:Float,material:Color,light:Boolean,cornerDp:Float):PlatformEffect {
        val core=PlatformEffect.createBlurEffect(10.5f*density,10.5f*density,Shader.TileMode.CLAMP)
        val softEdge=PlatformEffect.createBlurEffect(3.4f*density,3.4f*density,Shader.TileMode.CLAMP)
        val edge=PlatformEffect.createChainEffect(
            PlatformEffect.createRuntimeShaderEffect(roundedShader(DEPTH_EDGE,rect,density,cornerDp),"scene"),softEdge)
        val annulus=PlatformEffect.createShaderEffect(roundedShader(DEPTH_ANNULUS,rect,density,cornerDp))
        val maskedEdge=PlatformEffect.createBlendModeEffect(annulus,edge,BlendMode.SRC_IN)
        val combined=PlatformEffect.createBlendModeEffect(core,maskedEdge,BlendMode.SRC_OVER)
        val adaptive=RuntimeShader(DEPTH_TONE).apply {
            setFloatUniform("tone",material.red,material.green,material.blue,1f)
            setFloatUniform("bright",if(light)1f else 0f)
        }
        val mapped=PlatformEffect.createChainEffect(PlatformEffect.createRuntimeShaderEffect(adaptive,"scene"),combined)
        val mask=PlatformEffect.createShaderEffect(roundedShader(ROUND_MASK,rect,density,cornerDp))
        return prismLocalLensBlend(mask,mapped)
    }

    fun create(rect: Rect, density: Float, material: Color, light: Boolean, cornerDp: Float, depth:Boolean): PlatformEffect {
        if(depth) return depthEffect(rect,density,material,light,cornerDp)
        val refracted = PlatformEffect.createRuntimeShaderEffect(roundedShader(REFRACTION,rect,density,cornerDp),"scene")
        // Android GPU Gaussian blur is separable and optimized. Input is the
        // local RenderNode itself, with one real photo/video decoder in composition.
        val blurred = PlatformEffect.createBlurEffect(13f*density,13f*density,refracted,Shader.TileMode.CLAMP)
        val adaptive = RuntimeShader(ADAPT).apply {
            setFloatUniform("tone",material.red,material.green,material.blue,1f)
            setFloatUniform("bright",if(light)1f else 0f)
        }
        val adapted = PlatformEffect.createChainEffect(
            PlatformEffect.createRuntimeShaderEffect(adaptive,"scene"),blurred)
        val mask = PlatformEffect.createShaderEffect(roundedShader(ROUND_MASK,rect,density,cornerDp))
        return prismLocalLensBlend(mask,adapted)
    }
}

/** Android 12 supports GPU Gaussian blur but not AGSL curvature. Use an alpha-only
 * geometry mask drawn once per stable panel bounds, never an image/screenshot. */
@RequiresApi(31)
private object PrismLens31 {
    fun create(rect: Rect, density: Float, cornerDp: Float): PlatformEffect {
        val width=ceil(rect.width).toInt().coerceIn(1,1024)
        val height=ceil(rect.height).toInt().coerceIn(1,1024)
        val sx=rect.width/width;val sy=rect.height/height
        val maskBitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
        val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{color=android.graphics.Color.WHITE}
        Canvas(maskBitmap).drawRoundRect(0f,0f,width.toFloat(),height.toFloat(),
            (cornerDp*density/sx).coerceAtMost(width/2f),(cornerDp*density/sy).coerceAtMost(height/2f),paint)
        val maskShader=BitmapShader(maskBitmap,Shader.TileMode.DECAL,Shader.TileMode.DECAL).apply{
            setLocalMatrix(Matrix().apply{setScale(sx,sy);postTranslate(rect.left,rect.top)})
        }
        val mask=PlatformEffect.createShaderEffect(maskShader)
        val blur=PlatformEffect.createBlurEffect(13f*density,13f*density,Shader.TileMode.CLAMP)
        return prismLocalLensBlend(mask,blur)
    }
}

@RequiresApi(31)
private fun prismLocalLensBlend(mask: PlatformEffect, optical: PlatformEffect): PlatformEffect {
    val inside=PlatformEffect.createBlendModeEffect(mask,optical,BlendMode.SRC_IN)
    // Same RenderNode input branches; outside retains original pixels exactly.
    return PlatformEffect.createBlendModeEffect(PlatformEffect.createOffsetEffect(0f,0f),inside,BlendMode.SRC_OVER)
}

/** Glass face, inside light and specular rim separate from the actual optical
 * backdrop. Foreground text/controls are never included in this draw layer. */
internal fun Modifier.prismMaterialFace(base: Color, tint: Color, optical: Boolean,
    cornerDp: Float = 32f, bright: Boolean, interaction: Float = 0f,
    lightX: Float = .20f, selected: Boolean = false, reveal: Float = 1f, depth:Boolean=false): Modifier = drawWithCache {
    val radius = cornerDp.dp.toPx().coerceAtMost(minOf(size.width,size.height)*.5f).coerceAtLeast(0f)
    val tintMix = lerp(base,tint, if (bright) .04f else .11f)
    val adaptive = optical && Build.VERSION.SDK_INT >= 33
    val deep = depth && adaptive
    // On AGSL devices the actual backdrop already adapts to local luminance.
    // Expose that optical depth instead of hiding it under opaque plastic.
    val topOpacity = when { !optical -> 1f; selected -> .90f; deep -> .29f; adaptive -> .55f; else -> .76f }
    val middleOpacity = when { !optical -> 1f; selected -> .84f; deep -> .20f; adaptive -> .47f; else -> .72f }
    val bottomOpacity = when { !optical -> 1f; selected -> .92f; deep -> .36f; adaptive -> .68f; else -> .83f }
    fun opacity(target:Float)=1f+(target-1f)*reveal.coerceIn(0f,1f)
    val face = Brush.verticalGradient(0f to tintMix.copy(alpha=opacity(topOpacity)),
        .42f to base.copy(alpha=opacity(middleOpacity)),
        1f to lerp(base,tint,.05f).copy(alpha=opacity(bottomOpacity)))
    val specularStop = (10.dp.toPx()/size.height.coerceAtLeast(1f)).coerceIn(.02f,.28f)
    val topLight = if(deep) Brush.verticalGradient(
        0f to Color.White.copy(alpha=(if(bright).34f else .28f)+.18f*interaction),
        specularStop*.32f to Color.White.copy(alpha=.10f+.15f*interaction),
        specularStop to Color.Transparent,1f to Color.Transparent
    ) else Brush.verticalGradient(
        0f to Color.White.copy(alpha = (if (bright) .30f else .22f)+.17f*interaction),
        .13f to tint.copy(alpha = .12f+.10f*interaction), .35f to Color.Transparent, 1f to Color.Transparent)
    val innerLight = if(deep) Brush.radialGradient(
        listOf(Color.White.copy(alpha=(if(bright).07f else .05f)+.28f*interaction),Color.Transparent),
        center=Offset(size.width*lightX.coerceIn(.05f,.95f),size.height*.015f),
        radius=(size.width*(.38f+.14f*interaction)).coerceAtLeast(1f)
    ) else Brush.radialGradient(
        colors = listOf(Color.White.copy(alpha=(if(bright) .14f else .08f)+.20f*interaction),Color.Transparent),
        center = Offset(size.width*lightX.coerceIn(.05f,.95f),size.height*.04f), radius = (size.width*.72f).coerceAtLeast(1f))
    val rim = Brush.verticalGradient(0f to Color.White.copy(alpha=(if(bright) .56f else .48f)+.22f*interaction),
        .30f to Color.White.copy(alpha=.12f+.16f*interaction),.76f to tint.copy(alpha=.24f),1f to Color.White.copy(alpha=.24f))
    val insideRim = Brush.verticalGradient(0f to Color.White.copy(alpha=.24f+.12f*interaction),
        .14f to Color.White.copy(alpha=.04f),.76f to Color.Black.copy(alpha=.10f),1f to tint.copy(alpha=.26f))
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
                if(deep && size.width>edge*4f && size.height>edge*4f) {
                    val inset=edge*1.8f
                    drawRoundRect(insideRim,topLeft=Offset(inset,inset),
                        size=Size(size.width-inset*2f,size.height-inset*2f),
                        cornerRadius=CornerRadius((radius-inset).coerceAtLeast(0f)),
                        style=Stroke(edge*.7f),alpha=reveal.coerceIn(0f,1f))
                }
            }
        }
        drawContent()
    }
}


/** Opaque cards use the same hue, highlight and local lighting response as the
 * optical face, at restrained strength. This does NOT claim backdrop refraction.
 * The containing Surface owns its exact clipping and border geometry. */
internal fun Modifier.prismMaterialSheen(tint:Color,bright:Boolean,strength:Float=.70f):Modifier=drawWithCache {
    val k=strength.coerceIn(0f,1f)
    val top=Brush.verticalGradient(
        0f to Color.White.copy(alpha=(if(bright).30f else .22f)*k),
        .13f to tint.copy(alpha=.12f*k),.35f to Color.Transparent,1f to Color.Transparent)
    val inner=Brush.radialGradient(listOf(Color.White.copy(alpha=(if(bright).14f else .08f)*k),Color.Transparent),
        center=Offset(size.width*.20f,size.height*.04f),radius=(size.width*.72f).coerceAtLeast(1f))
    onDrawWithContent{drawRect(top);drawRect(inner);drawContent()}
}
