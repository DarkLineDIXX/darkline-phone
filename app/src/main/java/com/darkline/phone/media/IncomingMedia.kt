package com.darkline.phone.media

import android.app.KeyguardManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.view.TextureView
import android.view.Surface
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import java.util.Locale

@Composable
fun DarkLinePhoneTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val preferences = remember(context) { MediaPreferences(context) }
    var mode by remember { mutableStateOf(preferences.themeMode) }
    DisposableEffect(preferences) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, k ->
            if (k == "theme_mode" || k == null) mode = preferences.themeMode
        }
        preferences.prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val dark = when (mode) { "light" -> false; "dark", "amoled" -> true; else -> isSystemInDarkTheme() }
    val base = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && dark -> dynamicDarkColorScheme(context)
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    val colors = if (mode == "amoled") base.copy(background = Color.Black, surface = Color.Black) else base
    MaterialTheme(colorScheme = colors, content = content)
}

@Composable
fun IncomingVideoBackdrop(number: String?, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val prefs = remember(context) { MediaPreferences(context) }
    var uri by remember(number) { mutableStateOf(prefs.videoUriFor(number)) }
    var crop by remember { mutableStateOf(prefs.cropVideo) }
    DisposableEffect(prefs, number) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, changed ->
            if (changed == null || changed.startsWith("video_") || changed == "crop_video") {
                uri = prefs.videoUriFor(number); crop = prefs.cropVideo
            }
        }
        prefs.prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val power = context.getSystemService(PowerManager::class.java)
    if (uri != null && power?.isPowerSaveMode != true) SilentVideo(uri!!, crop, modifier)
}

@Composable
internal fun SilentVideo(uri: Uri, crop: Boolean, modifier: Modifier = Modifier, onError: () -> Unit = {}) {
    val context = LocalContext.current
    key(uri, crop) {
        val view = remember { SilentVideoView(context, uri, crop, onError) }
        AndroidView(factory = { view }, modifier = modifier.background(Color.Black))
        DisposableEffect(view) { onDispose { view.release() } }
    }
}

private class SilentVideoView(
    context: Context, private val uri: Uri, private val crop: Boolean, private val showError: () -> Unit
) : TextureView(context), TextureView.SurfaceTextureListener {
    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var disposed = false
    init { surfaceTextureListener = this }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        if (disposed) return
        try {
            val s = Surface(texture)
            surface = s
            val p = MediaPlayer()
            player = p
            p.setSurface(s)
            p.setDataSource(context, uri)
            p.setVolume(0f, 0f)
            p.isLooping = true
            p.setOnPreparedListener { mp ->
                if (player !== mp || disposed) return@setOnPreparedListener
                resize(mp)
                if (windowVisibility == VISIBLE) runCatching { mp.start() }.onFailure { fail() }
            }
            p.setOnVideoSizeChangedListener { mp, _, _ -> resize(mp) }
            p.setOnErrorListener { _, _, _ -> fail(); true }
            p.prepareAsync()
        } catch (_: Exception) { fail() }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        val active = player ?: return
        if (visibility == VISIBLE && active.videoWidth > 0) runCatching { active.start() }
        else if (visibility != VISIBLE) runCatching { active.pause() }
    }

    private fun resize(mp: MediaPlayer) {
        if (mp.videoWidth <= 0 || mp.videoHeight <= 0 || width <= 0 || height <= 0) return
        val scaleX = width.toFloat() / mp.videoWidth
        val scaleY = height.toFloat() / mp.videoHeight
        val scale = if (crop) maxOf(scaleX, scaleY) else minOf(scaleX, scaleY)
        setTransform(Matrix().apply { setScale(scale / scaleX, scale / scaleY, width / 2f, height / 2f) })
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) { player?.let(::resize) }
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean { closePlayer(); return true }
    private fun fail() { closePlayer(); showError() }
    private fun closePlayer() {
        runCatching { player?.release() }
        player = null
        surface?.release()
        surface = null
    }
    fun release() { disposed = true; surfaceTextureListener = null; closePlayer() }
}

/** Creates only local system speech; caller is responsible for stopping it when ringing ends. */
class CallAnnouncer(context: Context) : AutoCloseable {
    private val app = context.applicationContext
    private val preferences = MediaPreferences(app)
    private var ready = false
    private var closed = false
    private var pending: String? = null
    private var engine: TextToSpeech? = null

    fun announce(number: String?, displayName: String?) {
        if (closed || preferences.announceMode == "off") return
        if (!preferences.announceOnLock && app.getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true) return
        val audio = app.getSystemService(AudioManager::class.java) ?: return
        if (audio.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        if (preferences.announceMode == "headset" &&
            audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).none { it.type in headsets }) return
        val locale = app.resources.configuration.locales[0] ?: Locale.getDefault()
        val caller = displayName?.filterNot(Char::isISOControl)?.take(80)?.takeIf { it.isNotBlank() }
            ?: number?.filter { it.isDigit() || it == '+' }?.take(20)?.toList()?.joinToString(" ")?.takeIf { it.isNotBlank() }
        pending = if (locale.language == "ru") {
            if (caller == null) "Входящий звонок" else "Звонит $caller"
        } else { if (caller == null) "Incoming call" else "Call from $caller" }
        if (engine == null) {
            engine = TextToSpeech(app) { status ->
                if (status == TextToSpeech.SUCCESS && !closed) {
                    val tts = engine ?: return@TextToSpeech
                    tts.setAudioAttributes(AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    // A network-only TTS voice could send caller data off-device.
                    val voice = runCatching { tts.voices }.getOrNull()?.firstOrNull {
                        !it.isNetworkConnectionRequired && it.locale.language == locale.language
                    }
                    ready = voice != null && tts.setVoice(voice) == TextToSpeech.SUCCESS
                    if (ready) speak()
                }
            }
        } else if (ready) speak()
    }

    private fun speak() {
        val text = pending ?: return
        pending = null
        engine?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "darkline-incoming")
    }

    override fun close() {
        closed = true
        pending = null
        engine?.stop()
        engine?.shutdown()
        engine = null
    }

    companion object {
        private val headsets = setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLE_HEADSET)
    }
}

@Composable
internal fun ru(): Boolean = LocalConfiguration.current.locales[0]?.language == "ru"
