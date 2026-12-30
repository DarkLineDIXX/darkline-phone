// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.media

import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.Executors

/** Actual ringing-call backdrop. Caller matching stays in the real call path. */
@Composable
fun IncomingVideoBackdrop(number: String?, modifier: Modifier = Modifier) {
    StoredVideoBackdrop(number, globalOnly = false, skipInPowerSaver = true, modifier = modifier)
}

@Composable
internal fun IncomingVideoBackdrop(number: String?, modifier: Modifier, onState: (VideoPreviewState) -> Unit) {
    StoredVideoBackdrop(number, globalOnly = false, skipInPowerSaver = true, modifier = modifier, onState = onState)
}

/** Explicit diagnostic preview only: never uses a caller number, contacts or Telecom. */
@Composable
fun IncomingVideoPreviewBackdrop(modifier: Modifier = Modifier) {
    Box(modifier) {
        IncomingPhotoBackdrop(null, Modifier.fillMaxSize(), globalOnly = true)
        StoredVideoBackdrop(null, globalOnly = true, skipInPowerSaver = false, modifier = Modifier.fillMaxSize())
    }
}

@Composable
private fun StoredVideoBackdrop(number: String?, globalOnly: Boolean, skipInPowerSaver: Boolean,
                                modifier: Modifier, onState: (VideoPreviewState) -> Unit = {}) {
    val context = LocalContext.current
    val prefs = remember(context) { MediaPreferences(context) }
    fun selected() = if (globalOnly) prefs.globalVideoUri else prefs.videoUriFor(number)
    var uri by remember(number, globalOnly) { mutableStateOf<Uri?>(null) }
    var revision by remember(number, globalOnly) { mutableIntStateOf(0) }
    var crop by remember { mutableStateOf(prefs.cropVideo) }
    val power = remember(context) { context.getSystemService(PowerManager::class.java) }
    var saving by remember(power) { mutableStateOf(power?.isPowerSaveMode == true) }
    DisposableEffect(prefs, number, globalOnly) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, changed ->
            if (changed == null || changed.startsWith("video_") || changed.startsWith("photo_") || changed == "crop_video") {
                revision++
                crop = prefs.cropVideo
            }
        }
        prefs.prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    DisposableEffect(context, power) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == PowerManager.ACTION_POWER_SAVE_MODE_CHANGED) {
                    saving = power?.isPowerSaveMode == true
                }
            }
        }
        val registered = runCatching {
            ContextCompat.registerReceiver(context, receiver,
                IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
            true
        }.getOrDefault(false)
        onDispose { if (registered) runCatching { context.unregisterReceiver(receiver) } }
    }
    LaunchedEffect(number, globalOnly, revision) { uri = withContext(Dispatchers.IO) { selected() } }
    val chosen = uri
    val motionAllowed = !skipInPowerSaver || ValueAnimator.areAnimatorsEnabled()
    val report by rememberUpdatedState(onState)
    val show = chosen != null && (!skipInPowerSaver || !saving) && motionAllowed
    LaunchedEffect(show, chosen) { if (!show) report(VideoPreviewState.FAILED) }
    if (show && chosen != null) {
        SilentVideo(chosen, crop, modifier) { state ->
            report(state)
            if (state == VideoPreviewState.FAILED && uri == chosen) {
                // A broken number override must never keep the call waiting or obscure its
                // controls. Try the distinct global URI once, then the ordinary backdrop.
                val global = prefs.globalVideoUri
                uri = if (!globalOnly && prefs.videoOverride(number) == chosen && global != chosen) global else null
            }
        }
    }
}

@Composable
internal fun SilentVideo(uri: Uri, crop: Boolean, modifier: Modifier = Modifier,
                         onState: (VideoPreviewState) -> Unit = {}) {
    val context = LocalContext.current
    val callback = rememberUpdatedState(onState)
    val lifecycle = remember(context) { context.videoLifecycle() }
    key(uri) {
        val view = remember {
            SilentVideoView(context, uri, crop,
                lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) ?: true) {
                callback.value(it)
            }
        }
        AndroidView(factory = { view }, update = { it.updateCrop(crop) }, modifier = modifier)
        DisposableEffect(view, lifecycle) {
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> view.setForeground(true)
                    Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> view.setForeground(false)
                    Lifecycle.Event.ON_DESTROY -> view.release()
                    else -> Unit
                }
            }
            lifecycle?.addObserver(observer)
            view.setForeground(lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) ?: true)
            onDispose { lifecycle?.removeObserver(observer); view.release() }
        }
    }
}

private fun Context.videoLifecycle(): Lifecycle? {
    var next: Context = this
    while (next is ContextWrapper) {
        if (next is LifecycleOwner) return next.lifecycle
        val base = next.baseContext
        if (base === next) break
        next = base
    }
    return (next as? LifecycleOwner)?.lifecycle
}

/**
 * TextureView uses an opaque-by-default surface; make gaps transparent for the normal
 * dialer fallback, and never leave a failed/unsupported video covering the call controls.
 * Provider I/O is dispatched off the UI thread and every stale result closes its descriptor.
 */
private class SilentVideoView(
    context: Context, private val uri: Uri, private var crop: Boolean,
    private var foreground: Boolean, private val report: (VideoPreviewState) -> Unit,
) : TextureView(context), TextureView.SurfaceTextureListener {
    private val main = Handler(Looper.getMainLooper())
    private val loader = Executors.newSingleThreadExecutor()
    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var openSignal: CancellationSignal? = null
    private var timeout: Runnable? = null
    private var generation = 0L
    private var disposed = false
    private var prepared = false
    private var rendered = false
    private var failed = false

    init {
        isOpaque = false
        surfaceTextureListener = this
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        open(texture)
    }

    private fun open(texture: SurfaceTexture) {
        if (disposed || failed || !foreground || player != null || openSignal != null) return
        if (!videoDocumentReferenceAllowed(uri.scheme, uri.authority)) { fail(); return }
        val current = ++generation
        val signal = CancellationSignal()
        openSignal = signal
        alpha = 1f
        report(VideoPreviewState.LOADING)
        // Unsupported/blocked providers or decoders must not leave an endless black loading screen.
        val watchdog = Runnable {
            if (!disposed && current == generation && !rendered && foreground) fail()
        }
        timeout = watchdog
        main.postDelayed(watchdog, 20_000L)
        try {
            loader.execute {
                val descriptor = runCatching {
                    openVideoDocument(context.applicationContext, uri, signal)
                }.getOrNull()
                val posted = main.post {
                    if (disposed || current != generation || !foreground ||
                        !isAvailable || surfaceTexture !== texture) {
                        runCatching { descriptor?.close() }
                        return@post
                    }
                    openSignal = null
                    if (descriptor == null) { fail(); return@post }
                    try {
                        descriptor.use { source ->
                            val output = Surface(texture)
                            surface = output
                            val p = MediaPlayer()
                            player = p
                            p.setSurface(output)
                            if (source.declaredLength >= 0) {
                                p.setDataSource(source.fileDescriptor, source.startOffset, source.declaredLength)
                            } else {
                                require(source.startOffset == 0L)
                                p.setDataSource(source.fileDescriptor)
                            }
                            p.setVolume(0f, 0f)
                            p.isLooping = true
                            p.setOnPreparedListener { mp ->
                                if (!currentPlayer(mp)) return@setOnPreparedListener
                                prepared = true
                                // Some decoders publish dimensions only on the subsequent size callback.
                                resize(mp)
                                syncPlayback()
                            }
                            p.setOnVideoSizeChangedListener { mp, _, _ ->
                                if (currentPlayer(mp) && prepared) resize(mp)
                            }
                            p.setOnInfoListener { mp, what, _ ->
                                if (currentPlayer(mp) && what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) markRendered()
                                false
                            }
                            p.setOnErrorListener { mp, _, _ -> if (currentPlayer(mp)) fail(); true }
                            p.prepareAsync()
                        }
                    } catch (_: Exception) { fail() }
                }
                if (!posted) runCatching { descriptor?.close() }
            }
        } catch (_: Exception) { fail() }
    }

    private fun currentPlayer(candidate: MediaPlayer) = !disposed && player === candidate

    fun updateCrop(value: Boolean) {
        if (crop == value) return
        crop = value
        if (prepared) player?.let(::resize)
    }

    fun setForeground(value: Boolean) {
        if (disposed || foreground == value) return
        foreground = value
        if (!value) {
            closePlayer()
            if (!failed) report(VideoPreviewState.LOADING)
        } else if (isAvailable && !failed) surfaceTexture?.let(::open)
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); if (isAvailable) surfaceTexture?.let(::open) }
    override fun onDetachedFromWindow() { closePlayer(); super.onDetachedFromWindow() }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        syncPlayback()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        syncPlayback()
    }

    private fun syncPlayback() {
        val p = player ?: return
        if (!prepared || disposed) return
        runCatching {
            if (foreground && isAttachedToWindow && isShown && windowVisibility == VISIBLE) {
                p.setVolume(0f, 0f)
                if (!p.isPlaying) p.start()
            } else if (p.isPlaying) p.pause()
        }.onFailure { if (currentPlayer(p)) fail() }
    }

    private fun resize(mp: MediaPlayer) {
        val scale = videoBackdropScale(width, height, mp.videoWidth, mp.videoHeight, crop) ?: return
        setTransform(Matrix().apply { setScale(scale.x, scale.y, width / 2f, height / 2f) })
    }

    private fun markRendered() {
        if (disposed || failed || !prepared || rendered) return
        rendered = true
        timeout?.let(main::removeCallbacks)
        timeout = null
        report(VideoPreviewState.READY)
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        if (prepared) player?.let(::resize)
    }
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) { markRendered() }
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean { closePlayer(); return true }

    private fun fail() {
        if (disposed || failed) return
        failed = true
        closePlayer()
        alpha = 0f
        report(VideoPreviewState.FAILED)
    }

    private fun closePlayer() {
        generation++
        timeout?.let(main::removeCallbacks)
        timeout = null
        runCatching { openSignal?.cancel() }
        openSignal = null
        val previous = player
        player = null // invalidate asynchronous callbacks before release
        prepared = false
        rendered = false
        runCatching { previous?.release() }
        runCatching { surface?.release() }
        surface = null
    }

    fun release() {
        if (disposed) return
        disposed = true
        surfaceTextureListener = null
        closePlayer()
        // Let any started task close its own descriptor when the stale result reaches main.
        loader.shutdownNow()
    }
}
