// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.media

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import android.os.PowerManager
import android.os.SystemClock
import android.telecom.TelecomManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.darkline.phone.telecom.Session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

private enum class PlatformNoiseResult { Unsupported, Enabled, Disabled, NotControlled }
private data class PreviewCapture(val samples: ShortArray, val platform: PlatformNoiseResult)

private fun Context.activityOrNull(): Activity? {
    var current = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        val next = current.baseContext
        if (next === current) return null
        current = next
    }
    return null
}

/** Only the application's own foreground local AudioRecord; no Telecom audio access,
 * no screen-off recording, no file/network I/O, no microphone foreground service. */
private fun previewSafe(context: Context, foreground: AtomicBoolean): Boolean = runCatching {
    if (!foreground.get()) return@runCatching false
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return@runCatching false
    val power = context.getSystemService(PowerManager::class.java) ?: return@runCatching false
    val keyguard = context.getSystemService(KeyguardManager::class.java) ?: return@runCatching false
    if (!power.isInteractive || keyguard.isDeviceLocked) return@runCatching false
    if (Session.stream.value.calls.isNotEmpty()) return@runCatching false
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return@runCatching false
    val telecom = context.getSystemService(TelecomManager::class.java) ?: return@runCatching false
    if (telecom.isInCall) return@runCatching false
    val audio = context.getSystemService(AudioManager::class.java) ?: return@runCatching false
    // Also refuse normal app preview while any active communication/ringing mode is visible.
    audio.mode == AudioManager.MODE_NORMAL
}.getOrDefault(false)

@android.annotation.SuppressLint("MissingPermission")
private suspend fun capturePreview(
    context: Context, foreground: AtomicBoolean, requestPlatform: Boolean,
    inFlight: AtomicReference<ShortArray?>,
): PreviewCapture = withContext(Dispatchers.IO) {
    check(previewSafe(context, foreground))
    val rate = NoisePreviewPolicy.sampleRate
    val minBytes = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    check(minBytes > 0)
    val recorder = AudioRecord.Builder()
        .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
        .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
        .setBufferSizeInBytes(maxOf(minBytes, 4096)).build()
    var effect: NoiseSuppressor? = null
    val captured = ShortArray(NoisePreviewPolicy.maxSamples)
    inFlight.set(captured)
    val temporary = ShortArray(320)
    try {
        check(recorder.state == AudioRecord.STATE_INITIALIZED)
        var platform = PlatformNoiseResult.Unsupported
        if (NoiseSuppressor.isAvailable()) {
            val suppressor = runCatching { NoiseSuppressor.create(recorder.audioSessionId) }.getOrNull()
            effect = suppressor
            platform = if (suppressor == null) PlatformNoiseResult.NotControlled else runCatching {
                val result = suppressor.setEnabled(requestPlatform)
                if (result != AudioEffect.SUCCESS || suppressor.enabled != requestPlatform) PlatformNoiseResult.NotControlled
                else if (suppressor.enabled) PlatformNoiseResult.Enabled else PlatformNoiseResult.Disabled
            }.getOrDefault(PlatformNoiseResult.NotControlled)
        }
        check(previewSafe(context, foreground))
        recorder.startRecording()
        check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
        // The device may change effect state at capture start; report only what the
        // Android effect actually reports for the running session.
        effect?.let { ns ->
            platform = runCatching {
                if (!ns.hasControl() || ns.enabled != requestPlatform) PlatformNoiseResult.NotControlled
                else if (ns.enabled) PlatformNoiseResult.Enabled else PlatformNoiseResult.Disabled
            }.getOrDefault(PlatformNoiseResult.NotControlled)
        }
        val deadline = SystemClock.elapsedRealtime() + 4_000L
        var written = 0
        while (written < captured.size && SystemClock.elapsedRealtime() < deadline) {
            currentCoroutineContext().ensureActive()
            check(previewSafe(context, foreground))
            val count = recorder.read(temporary, 0, minOf(temporary.size, captured.size - written), AudioRecord.READ_NON_BLOCKING)
            check(count >= 0)
            if (count > 0) {
                temporary.copyInto(captured, written, 0, count)
                written += count
            } else delay(10)
        }
        check(written >= rate && previewSafe(context, foreground))
        val result = if (written == captured.size) captured else captured.copyOf(written).also {
            captured.fill(0)
            inFlight.set(it)
        }
        PreviewCapture(result, platform)
    } finally {
        temporary.fill(0)
        runCatching { recorder.stop() }
        runCatching { effect?.release() }
        recorder.release()
    }
}

private suspend fun replayPreview(context: Context, foreground: AtomicBoolean, samples: ShortArray, strength: Int) =
    withContext(Dispatchers.IO) {
        check(previewSafe(context, foreground))
        val data = NoisePreviewPolicy.filter(samples, strength)
        var track: AudioTrack? = null
        try {
            val player = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(NoisePreviewPolicy.sampleRate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(data.size * 2).build()
            track = player
            check(player.state == AudioTrack.STATE_INITIALIZED)
            check(player.write(data, 0, data.size) == data.size)
            check(previewSafe(context, foreground))
            player.play()
            val deadline = SystemClock.elapsedRealtime() + 4_000L
            while (player.playbackHeadPosition < data.size && SystemClock.elapsedRealtime() < deadline) {
                currentCoroutineContext().ensureActive()
                check(previewSafe(context, foreground))
                delay(15)
            }
        } finally {
            runCatching { track?.stop() }
            runCatching { track?.release() }
            data.fill(0)
        }
    }

@Composable
internal fun NoisePreviewScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val activity = context.activityOrNull()
    val lifecycle = (activity as? LifecycleOwner)?.lifecycle
    val ru = LocalConfiguration.current.locales[0].language == "ru"
    fun tr(en: String, russian: String) = if (ru) russian else en
    val scope = rememberCoroutineScope()
    val foreground = remember(lifecycle) { AtomicBoolean(lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true) }
    val inFlight = remember { AtomicReference<ShortArray?>(null) }
    val platformAvailable = remember { runCatching { NoiseSuppressor.isAvailable() }.getOrDefault(false) }
    var requestPlatform by remember { mutableStateOf(platformAvailable) }
    var strength by remember { mutableIntStateOf(50) }
    var sample by remember { mutableStateOf<PreviewCapture?>(null) }
    var recording by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var work by remember { mutableStateOf<Job?>(null) }
    var status by remember { mutableStateOf<String?>(null) }

    fun clear() {
        // Keep the job occupied until its worker has actually released AudioRecord/
        // AudioTrack in finally; a new tap cannot race the old sample's cleanup.
        work?.cancel()
        sample?.samples?.fill(0)
        sample = null
        recording = false
        playing = false
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) foreground.set(true)
            else if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_DESTROY) {
                foreground.set(false)
                clear()
            }
        }
        lifecycle?.addObserver(observer)
        onDispose {
            foreground.set(false)
            lifecycle?.removeObserver(observer)
            clear()
        }
    }

    // Don't retain a sample when real calls/ringing, another communication audio mode,
    // screen lock or permission loss starts, even if this screen remains visible.
    LaunchedEffect(context, foreground) {
        while (true) {
            if ((sample != null || work != null) && !previewSafe(context, foreground)) clear()
            delay(100)
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        status = if (granted) tr("Permission granted. Tap Start test to begin.", "Разрешение выдано. Нажмите «Начать тест».")
            else tr("Microphone permission was not granted.", "Доступ к микрофону не предоставлен.")
    }

    fun startTest() {
        if (work != null) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        if (!previewSafe(context, foreground)) {
            status = tr("Microphone test is unavailable during a call, screen lock or without phone-state access.",
                "Тест недоступен во время звонка, блокировки экрана или без доступа к состоянию телефона.")
            return
        }
        clear()
        val requested = requestPlatform
        val transfer = AtomicReference<PreviewCapture?>(null)
        recording = true
        status = null
        work = scope.launch {
            try {
                val result = capturePreview(context, foreground, requested, inFlight)
                transfer.set(result)
                currentCoroutineContext().ensureActive()
                if (previewSafe(context, foreground)) {
                    sample = result
                    inFlight.compareAndSet(result.samples, null)
                    transfer.set(null)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                status = tr("Local microphone test failed. No recording was saved.", "Тест микрофона не удался. Запись не сохранена.")
            } finally {
                transfer.getAndSet(null)?.samples?.fill(0)
                inFlight.getAndSet(null)?.fill(0)
                recording = false
                work = null
            }
        }
    }

    fun replay(adjusted: Boolean) {
        val captured = sample ?: return
        if (work != null || !previewSafe(context, foreground)) return
        val amount = if (adjusted) strength else 0
        playing = true
        work = scope.launch {
            val local = captured.samples.copyOf()
            try { replayPreview(context, foreground, local, amount) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { status = tr("Local playback unavailable.", "Локальное воспроизведение недоступно.") }
            finally { local.fill(0); playing = false; work = null }
        }
    }

    BackHandler { clear(); onBack() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        TextButton(onClick = { clear(); onBack() }) { Text(tr("Back", "Назад")) }
        Text(tr("Noise suppression", "Шумоподавление"), style = MaterialTheme.typography.headlineMedium)
        Text(tr("Local microphone preview only. Android does not let a normal dialer control SIM-call audio, or audio inside other calling apps.",
            "Только локальный тест микрофона. Android не позволяет обычной звонилке управлять звуком SIM-разговора и других приложений."))
        Text(tr("No files, no upload, no background recording. Speak for up to 3 seconds; temporary sound stays in memory and is cleared on leaving, locking or a call.",
            "Без файлов, отправки и фоновой записи. Говорите до 3 секунд: звук остаётся только в памяти и удаляется при выходе, блокировке или звонке."))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(tr("Android noise suppressor", "Системное шумоподавление"))
                Text(if (platformAvailable) tr("On/off for the next test only", "Вкл./выкл. только для следующего теста")
                    else tr("Unavailable on this device", "Устройство не поддерживает"), style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = requestPlatform, onCheckedChange = { requestPlatform = it },
                enabled = platformAvailable && work == null)
        }
        Text(tr("Software preview filter: $strength%", "Сила фильтра для теста: $strength%"))
        Slider(value = strength.toFloat(), onValueChange = { strength = it.toInt().coerceIn(0, 100) },
            valueRange = 0f..100f, enabled = work == null)
        Text(tr("Soft amplitude gate for the saved-in-memory sample only; not a system noise-control intensity.",
            "Мягкий фильтр громкости только для тестового звука в памяти; не системная регулировка шумоподавления."),
            style = MaterialTheme.typography.bodySmall)
        if (recording) {
            Text(tr("● Recording microphone", "● Запись микрофона"), color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = { clear() }) { Text(tr("Stop and discard", "Остановить и удалить")) }
        } else Button(onClick = ::startTest, enabled = work == null) {
            Text(tr("Start 3-second test", "Начать тест на 3 секунды"))
        }
        sample?.let { captured ->
            Text(when (captured.platform) {
                PlatformNoiseResult.Unsupported -> tr("System effect: unsupported", "Системный эффект: недоступен")
                PlatformNoiseResult.Enabled -> tr("System effect enabled on this sample", "Системный эффект включён для этого теста")
                PlatformNoiseResult.Disabled -> tr("System effect disabled on this sample", "Системный эффект выключен для этого теста")
                PlatformNoiseResult.NotControlled -> tr("System effect could not be controlled", "Не удалось управлять системным эффектом")
            })
            OutlinedButton(onClick = { replay(false) }, enabled = work == null) { Text(tr("Play captured sound", "Прослушать исходный тест")) }
            OutlinedButton(onClick = { replay(true) }, enabled = work == null) { Text(tr("Play software-filtered sound", "Прослушать с фильтром")) }
            if (playing) Text(tr("Playing local sample…", "Воспроизводится локальный тест…"))
            TextButton(onClick = { clear() }) { Text(tr("Discard sound", "Удалить тестовый звук")) }
        }
        status?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}
