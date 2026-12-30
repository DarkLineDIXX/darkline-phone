package com.darkline.phone.media

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Bundle
import java.io.File
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.WindowCompat
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.util.Locale

@Composable
fun DarkLinePhoneTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val preferences = remember(context) { MediaPreferences(context) }
    var mode by remember(preferences) { mutableStateOf(preferences.themeMode) }
    var palette by remember(preferences) { mutableStateOf(preferences.paletteMode) }
    var glass by remember(preferences) { mutableStateOf(preferences.glassMode) }
    DisposableEffect(preferences) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, k ->
            if (k == "theme_mode" || k == null) mode = preferences.themeMode
            if (k == "palette_mode" || k == null) palette = preferences.paletteMode
            if (k == "glass_mode" || k == null) glass = preferences.glassMode
        }
        preferences.prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val dark = when (mode) { "light" -> false; "dark", "amoled" -> true; else -> isSystemInDarkTheme() }
    // A deliberate high-contrast dialer palette. User-controlled theme modes
    // remain independent of the OS default, and AMOLED keeps true black.
    val fallback = if (dark) darkColorScheme(
        primary = Color(0xFFC4AEFF),
        onPrimary = Color(0xFF21104F),
        primaryContainer = Color(0xFF3E2B68),
        onPrimaryContainer = Color(0xFFE9DFFF),
        secondary = Color(0xFFC8BDD7),
        onSecondary = Color(0xFF30243B),
        secondaryContainer = Color(0xFF2B2635),
        onSecondaryContainer = Color(0xFFEEE6F6),
        tertiary = Color(0xFFC2AFFF),
        tertiaryContainer = Color(0xFF33314C),
        onTertiaryContainer = Color(0xFFE0DFFF),
        background = if (mode == "amoled") Color.Black else Color(0xFF101016),
        surface = if (mode == "amoled") Color.Black else Color(0xFF101016),
        onBackground = Color(0xFFF5F5F7),
        onSurface = Color(0xFFF5F5F7),
        onSurfaceVariant = Color(0xFFB7B2C2),
        surfaceVariant = Color(0xFF24222D),
        surfaceContainerLowest = Color(0xFF0A090F),
        surfaceContainerLow = Color(0xFF1B1923),
        surfaceContainer = Color(0xFF201E29),
        surfaceContainerHigh = Color(0xFF24222D),
        surfaceContainerHighest = Color(0xFF363140),
        outline = Color(0xFF91899E),
        outlineVariant = Color(0xFF443851),
        error = Color(0xFFFF777D),
    ) else lightColorScheme(
        primary = Color(0xFF6747B4),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFE9DDFF),
        onPrimaryContainer = Color(0xFF21104F),
        secondary = Color(0xFF695B7D),
        secondaryContainer = Color(0xFFEAE4F4),
        tertiary = Color(0xFF6654A1),
        tertiaryContainer = Color(0xFFE8E0F8),
        onTertiaryContainer = Color(0xFF33265C),
        onSecondaryContainer = Color(0xFF30243B),
        background = Color(0xFFF8F6FB),
        surface = Color(0xFFF8F6FB),
        onBackground = Color(0xFF211D2C),
        onSurface = Color(0xFF211D2C),
        onSurfaceVariant = Color(0xFF585064),
        surfaceVariant = Color(0xFFEAE5F0),
        surfaceContainerLow = Color(0xFFFFFFFF),
        surfaceContainer = Color(0xFFF1EDF7),
        surfaceContainerHigh = Color(0xFFE8E3F0),
        surfaceContainerHighest = Color(0xFFDED7EA),
        outlineVariant = Color(0xFFD6CBE5),
        error = Color(0xFFB32632),
    )
    // Read the system palette, never the wallpaper/image. A configuration change (including
    // an overlay/color change) invalidates the scheme without resetting navigation.
    val configuration = LocalConfiguration.current
    val system = remember(context, configuration, dark, palette) {
        if (palette == "system" && Build.VERSION.SDK_INT >= 31) runCatching {
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }.getOrNull() else null
    }
    val chosen = system ?: fallback
    val colors = if (mode == "amoled") chosen.copy(
        background = Color.Black, surface = Color.Black, surfaceContainerLowest = Color.Black,
    ) else chosen
    DisposableEffect(context, colors.surface, dark) {
        (context as? android.app.Activity)?.let { applyPhoneSystemBars(it, colors.surface.toArgb(), !dark) }
        onDispose { }
    }
    // One shared material policy. Only explicitly eligible local RenderNodes
    // refract/blur; every other surface remains opaque with the same geometry.
    MaterialTheme(colorScheme = colors, typography = com.darkline.phone.ui.prismTypography(), shapes = Shapes(
        extraSmall = RoundedCornerShape(10.dp), small = RoundedCornerShape(16.dp),
        medium = RoundedCornerShape(20.dp), large = RoundedCornerShape(26.dp),
        extraLarge = RoundedCornerShape(32.dp),
    )) {
        com.darkline.phone.ui.ProvidePrismRenderPolicy(glass,content)
    }
}

@Suppress("DEPRECATION")
private fun applyPhoneSystemBars(activity: android.app.Activity, surface: Int, light: Boolean) {
    val window = activity.window
    window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(surface))
    val controller = WindowCompat.getInsetsController(window, window.decorView)
    controller.isAppearanceLightStatusBars = light
    controller.isAppearanceLightNavigationBars = light
    // Android 15+ owns the transparent system-bar background; our root surface
    // under the safe insets provides its color. Older systems need explicit colors.
    if (Build.VERSION.SDK_INT < 35) {
        window.statusBarColor = surface
        window.navigationBarColor = surface
    }
}

/**
 * Offline caller announcements. Speech is synthesized into an app-private temporary file, then
 * playback is rechecked against current lock/ringer/route policy. Headset mode never includes PII:
 * Android can change the audio route without an application-controlled atomic handoff.
 */
class CallAnnouncer(context: Context) : AutoCloseable {
    private val app = context.applicationContext
    private val preferences = MediaPreferences(app)
    private val handler = Handler(Looper.getMainLooper())
    private val audio = app.getSystemService(AudioManager::class.java)
    private var engine: TextToSpeech? = null
    private var player: MediaPlayer? = null
    private var speech: File? = null
    private var closed = false
    private var mode = "off"
    private var preferredId: Int? = null
    private var deadline = 0L
    private var routeDeadline = 0L
    private var routeConfirmed = false
    private var text: String? = null
    private var identityIncluded = false
    private val utteranceId = java.util.UUID.randomUUID().toString()
    private var stateReceiverRegistered = false
    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            // Lock/ringer changes invalidate pending synthesis and currently playing audio immediately.
            if (intent?.action == Intent.ACTION_SCREEN_OFF && (identityIncluded || !preferences.announceOnLock)) close()
            else if (!guard()) close()
        }
    }
    private val guardian = object : Runnable {
        override fun run() {
            if (closed) return
            if (!guard() || SystemClock.elapsedRealtime() > deadline) { close(); return }
            val p = player
            if (mode == "headset" && p != null && routeDeadline > 0) {
                val routed = runCatching { p.routedDevice }.getOrNull()
                if (routed != null && routed.id == preferredId && isPrivateHeadset(routed)) {
                    if (!routeConfirmed) {
                        routeConfirmed = true
                        runCatching { p.setVolume(1f, 1f) }.onFailure { close() }
                    }
                } else if (routeConfirmed || SystemClock.elapsedRealtime() > routeDeadline) {
                    // Never fall back to a speaker.
                    close(); return
                }
            }
            if (!closed) handler.postDelayed(this, 40)
        }
    }

    fun announce(number: String?, displayName: String?) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { announce(number, displayName) }
            return
        }
        if (closed || engine != null) return
        mode = preferences.announceMode
        if (mode == "headset") preferredId = availableHeadsets().firstOrNull()?.id
        if (!guard()) return

        val locale = app.resources.configuration.locales[0] ?: Locale.getDefault()
        val caller = if (!screenPrivate() && AnnouncementPrivacy.permitIdentity(mode)) {
            displayName?.filterNot(Char::isISOControl)?.take(80)?.takeIf { it.isNotBlank() }
                ?: number?.filter { it.isDigit() || it == '+' }?.take(20)?.toList()?.joinToString(" ")?.takeIf { it.isNotBlank() }
        } else null
        identityIncluded = caller != null
        text = if (locale.language == "ru") {
            if (caller == null) "Входящий звонок" else "Звонит $caller"
        } else { if (caller == null) "Incoming call" else "Call from $caller" }
        deadline = SystemClock.elapsedRealtime() + 8_000
        stateReceiverRegistered = runCatching {
            ContextCompat.registerReceiver(app, stateReceiver, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            }, ContextCompat.RECEIVER_NOT_EXPORTED)
            true
        }.getOrDefault(false)
        handler.post(guardian)
        try {
            engine = TextToSpeech(app) { status ->
                handler.post {
                    if (closed || status != TextToSpeech.SUCCESS || !guard()) { close(); return@post }
                    val tts = engine ?: run { close(); return@post }
                    val voice = runCatching { tts.voices }.getOrNull()?.firstOrNull {
                        !it.isNetworkConnectionRequired && it.locale.language == locale.language
                    }
                    if (voice == null || tts.setVoice(voice) != TextToSpeech.SUCCESS) { close(); return@post }
                    val target = runCatching { File.createTempFile("call-announcement-", ".wav", app.cacheDir) }.getOrNull()
                        ?: run { close(); return@post }
                    speech = target
                    tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String?) = Unit
                        override fun onDone(id: String?) {
                            if (id == utteranceId) handler.post { if (!closed) playSpeech() }
                        }
                        @Deprecated("Deprecated in Java")
                        override fun onError(id: String?) { handler.post { close() } }
                    })
                    val phrase = text ?: run { close(); return@post }
                    text = null
                    // No direct speak(): the engine's output route cannot be verified.
                    if (!guard() || tts.synthesizeToFile(phrase, Bundle(), target, utteranceId) != TextToSpeech.SUCCESS) close()
                }
            }
        } catch (_: Exception) { close() }
    }

    private fun playSpeech() {
        if (!guard()) { close(); return }
        val file = speech?.takeIf { it.length() in 45L..(4L * 1024 * 1024) } ?: run { close(); return }
        try {
            val p = MediaPlayer()
            player = p
            p.setAudioAttributes(AudioAttributes.Builder()
                .setUsage(if (mode == "headset") AudioAttributes.USAGE_MEDIA else AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            if (mode == "headset") {
                val device = availableHeadsets().firstOrNull { it.id == preferredId } ?: run { close(); return }
                if (!p.setPreferredDevice(device)) { close(); return }
                p.setVolume(0f, 0f)
            }
            p.setDataSource(file.absolutePath)
            p.setOnPreparedListener { mp ->
                if (closed || player !== mp || !guard()) { close(); return@setOnPreparedListener }
                if (mode == "headset") routeDeadline = SystemClock.elapsedRealtime() + 250
                runCatching { mp.start() }.onFailure { close() }
            }
            p.setOnCompletionListener { close() }
            p.setOnErrorListener { _, _, _ -> close(); true }
            p.prepareAsync()
        } catch (_: Exception) { close() }
    }

    private fun screenPrivate(): Boolean = runCatching {
        val keyguard = app.getSystemService(KeyguardManager::class.java) ?: return@runCatching true
        val power = app.getSystemService(PowerManager::class.java) ?: return@runCatching true
        keyguard.isDeviceLocked || keyguard.isKeyguardLocked || !power.isInteractive
    }.getOrDefault(true)

    private fun guard(): Boolean = runCatching {
        if (closed || preferences.announceMode != mode) return@runCatching false
        // Optional TTS must never become a separate DND bypass (especially media/headset usage).
        // Telecom retains ringtone authority, including any system-starred exceptions.
        if (app.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter !=
            NotificationManager.INTERRUPTION_FILTER_ALL) return@runCatching false
        val keyguard = app.getSystemService(KeyguardManager::class.java) ?: return@runCatching false
        val power = app.getSystemService(PowerManager::class.java) ?: return@runCatching false
        val locked = keyguard.isDeviceLocked || keyguard.isKeyguardLocked || !power.isInteractive
        if (locked && identityIncluded) return@runCatching false
        val normal = audio?.ringerMode == AudioManager.RINGER_MODE_NORMAL
        val headset = mode != "headset" || availableHeadsets().any { it.id == preferredId }
        AnnouncementPrivacy.permitted(mode, locked, preferences.announceOnLock, normal, headset)
    }.getOrDefault(false)

    private fun availableHeadsets(): List<AudioDeviceInfo> = runCatching {
        audio?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.filter(::isPrivateHeadset).orEmpty()
    }.getOrDefault(emptyList())

    private fun isPrivateHeadset(device: AudioDeviceInfo): Boolean =
        device.type in headsets || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && device.type == AudioDeviceInfo.TYPE_BLE_HEADSET)

    override fun close() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { close() }; return
        }
        closed = true
        if (stateReceiverRegistered) {
            stateReceiverRegistered = false
            runCatching { app.unregisterReceiver(stateReceiver) }
        }
        handler.removeCallbacksAndMessages(null)
        text = null
        runCatching { player?.setVolume(0f, 0f) }
        runCatching { player?.release() }
        player = null
        runCatching { engine?.stop() }
        runCatching { engine?.shutdown() }
        engine = null
        speech?.delete()
        speech = null
    }

    companion object {
        val headsets = setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_USB_HEADSET)
    }
}

@Composable
internal fun ru(): Boolean = LocalConfiguration.current.locales[0]?.language == "ru"
