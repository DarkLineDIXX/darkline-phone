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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.mutableLongStateOf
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
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

private enum class PlatformNoiseResult { Unsupported, Enabled, Disabled, NotControlled }
private data class UiComparison(val language: String, val strength: Int, val scene: NoisePreviewPolicy.Scene,
                                val noiseLevel: Int, val human: Boolean, val value: NoisePreviewPolicy.ReferenceComparison)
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
private fun previewSafe(context: Context, foreground: AtomicBoolean, requireMicrophone: Boolean = true): Boolean = runCatching {
    if (!foreground.get()) return@runCatching false
    if (requireMicrophone && ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return@runCatching false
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

private suspend fun replayPreview(context: Context, foreground: AtomicBoolean, samples: ShortArray, strength: Int,
                                  requireMicrophone: Boolean = true) =
    withContext(Dispatchers.IO) {
        check(previewSafe(context, foreground, requireMicrophone))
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
            check(previewSafe(context, foreground, requireMicrophone))
            player.play()
            val deadline = SystemClock.elapsedRealtime() + 4_000L
            while (player.playbackHeadPosition < data.size && SystemClock.elapsedRealtime() < deadline) {
                currentCoroutineContext().ensureActive()
                check(previewSafe(context, foreground, requireMicrophone))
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
    var referencePlaying by remember { mutableStateOf(false) }
    var captureStarted by remember { mutableLongStateOf(0L) }
    var captureRemaining by remember { mutableIntStateOf(3) }
    var referenceLanguage by remember(ru) { mutableStateOf(if (ru) "ru" else "en") }
    var referenceScene by remember { mutableStateOf(NoisePreviewPolicy.Scene.Street) }
    var referenceNoise by remember { mutableIntStateOf(50) }
    var comparison by remember { mutableStateOf<UiComparison?>(null) }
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
        referencePlaying = false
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
            if ((sample != null && !previewSafe(context, foreground)) ||
                (work != null && !previewSafe(context, foreground, requireMicrophone = !referencePlaying))) clear()
            delay(100)
        }
    }

    // Recompute only the small numerical result off the UI thread; the generated reference
    // is wiped inside compareReference and is never kept as a media file.
    LaunchedEffect(strength, referenceLanguage, referenceScene, referenceNoise) {
        delay(100)
        val amount = strength
        val language = referenceLanguage
        val scene = referenceScene
        val noise = referenceNoise
        val value = withContext(Dispatchers.IO) {
            val voice = VoiceReference.load(context.applicationContext, language)
            try { UiComparison(language, amount, scene, noise, voice != null, NoisePreviewPolicy.compareReference(amount, voice, scene, noise)) }
            finally { voice?.fill(0) }
        }
        comparison = value
    }
    LaunchedEffect(recording, captureStarted) {
        while (recording) {
            captureRemaining = (((captureStarted + 3_000L - SystemClock.elapsedRealtime()).coerceAtLeast(0L) + 999L) / 1_000L).toInt()
            if (captureRemaining == 0) break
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
        captureStarted = SystemClock.elapsedRealtime()
        captureRemaining = 3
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

    fun replayReference(filtered: Boolean) {
        if (work != null) return
        if (!previewSafe(context, foreground, requireMicrophone = false)) {
            status = tr("Reference playback needs an unlocked foreground screen and confirmed idle phone state.",
                "Для воспроизведения эталона откройте приложение, разблокируйте экран и завершите разговор.")
            return
        }
        val amount = if (filtered) strength else 0
        val language = referenceLanguage
        val scene = referenceScene
        val noise = referenceNoise
        referencePlaying = true
        playing = true
        status = null
        work = scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val voice = VoiceReference.load(context.applicationContext, language)
                    try {
                        if (voice == null) withContext(Dispatchers.Main.immediate) {
                            status = tr("Human reference unavailable; playing labeled synthetic fallback.",
                                "Запись человеческой речи недоступна; воспроизводится синтетический запасной сигнал.")
                        }
                        val local = NoisePreviewPolicy.reference(voice, scene, noise)
                        try { replayPreview(context, foreground, local, amount, requireMicrophone = false) }
                        finally { local.fill(0) }
                    } finally { voice?.fill(0) }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { status = tr("Reference playback unavailable.", "Воспроизведение эталона недоступно.") }
            finally { referencePlaying = false; playing = false; work = null }
        }
    }

    BackHandler { clear(); onBack() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        TextButton(onClick = { clear(); onBack() }) { Text(tr("Back", "Назад")) }
        Text(tr("Local microphone test", "Локальный тест микрофона"), style = MaterialTheme.typography.headlineMedium)
        Text(tr("Local microphone preview only. Android does not let a normal dialer control SIM-call audio, or audio inside other calling apps.",
            "Только локальный тест микрофона. Android не позволяет обычной звонилке управлять звуком SIM-разговора и других приложений."))
        Text(tr("No files, no upload, no background recording. Speak for up to 3 seconds; temporary sound stays in memory and is cleared on leaving, locking or a call.",
            "Без файлов, отправки и фоновой записи. Говорите до 3 секунд: звук остаётся только в памяти и удаляется при выходе, блокировке или звонке."))
        Text(tr("Repeatable reference (no microphone)", "Эталон для сравнения (без микрофона)"), style = MaterialTheme.typography.titleLarge)
        Text(tr("A real 3-second human reading in Russian or English from a public-domain LibriVox recording, with synthetic selectable noise textures and known quiet gaps. Compare exactly the same source at each filter level. If the bundled recording fails validation, the fallback is a clearly labeled synthetic test.",
            "Трёхсекундная запись человеческой речи на русском или английском языке из общественного достояния LibriVox с воспроизводимыми синтетическими шумами и известными тихими участками. Сравнивайте один и тот же звук при разных уровнях фильтра. При недоступности записи используется явно обозначенный синтетический тест."),
            style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = referenceLanguage == "ru", onClick = { referenceLanguage = "ru" }, enabled = work == null, label = { Text("Русский") })
            FilterChip(selected = referenceLanguage == "en", onClick = { referenceLanguage = "en" }, enabled = work == null, label = { Text("English") })
        }
        Text(if (referenceLanguage == "ru") tr("Voice: Anastasiia Solokha, Alexander Blok, Night, Street, Lamp, Drugstore, LibriVox (public domain).",
            "Голос: Анастасия Солоха, Александр Блок, «Ночь, улица, фонарь, аптека», LibriVox (общественное достояние).") else tr("Voice: Deborah Stafford, William Wordsworth, I Wandered Lonely as a Cloud, LibriVox (public domain).",
            "Голос: Дебора Стаффорд, Уильям Вордсворт, «I Wandered Lonely as a Cloud», LibriVox (общественное достояние)."),
            style = MaterialTheme.typography.bodySmall)
        Text(tr("Noise environment (synthetic)", "Шумовая обстановка (синтетическая)"),
            style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = referenceScene == NoisePreviewPolicy.Scene.Street,
                onClick = { referenceScene = NoisePreviewPolicy.Scene.Street }, enabled = work == null,
                label = { Text(tr("Street", "Улица")) })
            FilterChip(selected = referenceScene == NoisePreviewPolicy.Scene.Office,
                onClick = { referenceScene = NoisePreviewPolicy.Scene.Office }, enabled = work == null,
                label = { Text(tr("Office", "Офис")) })
            FilterChip(selected = referenceScene == NoisePreviewPolicy.Scene.Broadband,
                onClick = { referenceScene = NoisePreviewPolicy.Scene.Broadband }, enabled = work == null,
                label = { Text(tr("Even", "Ровный")) })
        }
        Text(tr("Added noise: $referenceNoise%", "Интенсивность добавленного шума: $referenceNoise%"))
        Slider(value = referenceNoise.toFloat(), onValueChange = { referenceNoise = it.toInt().coerceIn(0, 100) },
            valueRange = 0f..100f, enabled = work == null)
        Text(tr("A/B uses the same voice and deterministic noise; only the software filter differs.",
            "А/Б использует один и тот же голос и воспроизводимый шум; меняется только программный фильтр."),
            style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = { replayReference(false) }, enabled = work == null, modifier = Modifier.fillMaxWidth()) {
            Text(tr("Play original reference", "Прослушать исходный эталон"))
        }
        Text(tr("Software preview filter: $strength%", "Сила фильтра для теста: $strength%"))
        Slider(value = strength.toFloat(), onValueChange = { strength = it.toInt().coerceIn(0, 100) },
            valueRange = 0f..100f, enabled = work == null)
        Text(tr("Soft amplitude gate for the saved-in-memory sample only; not a system noise-control intensity.",
            "Мягкий фильтр громкости только для тестового звука в памяти; не системная регулировка шумоподавления."),
            style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = { replayReference(true) }, enabled = work == null, modifier = Modifier.fillMaxWidth()) {
            Text(tr("Play filtered reference", "Прослушать эталон с фильтром"))
        }
        comparison?.takeIf { it.language == referenceLanguage && it.strength == strength && it.scene == referenceScene && it.noiseLevel == referenceNoise }?.let { result ->
            Text(if (result.human) tr("Source: validated human recording", "Источник: проверенная запись голоса")
                else tr("Source: synthetic fallback (not a real voice)", "Источник: синтетический запасной сигнал (не реальный голос)"), style = MaterialTheme.typography.labelMedium)
            val measured = result.value
            val before = String.format(Locale.ROOT, "%.1f", measured.quietBeforeDbfs)
            val after = String.format(Locale.ROOT, "%.1f", measured.quietAfterDbfs)
            val reduction = String.format(Locale.ROOT, "%.1f", measured.quietReductionDb)
            Text(tr("Noise-only intervals: $before → $after dBFS; attenuation $reduction dB.",
                "Тихие шумовые участки: $before → $after дБFS; ослабление $reduction дБ."), style = MaterialTheme.typography.labelLarge)
        }
        Text(tr("These are measurements of the known reference with added noise, not speech quality or actual call SNR.",
            "Это измерения известного эталона с добавленным шумом, а не качество речи или SNR звонка."),
            style = MaterialTheme.typography.bodySmall)
        if (referencePlaying) OutlinedButton(onClick = { work?.cancel() }) { Text(tr("Stop reference", "Остановить эталон")) }
        HorizontalDivider()
        Text(tr("Physical microphone comparison", "Сравнение физического микрофона"), style = MaterialTheme.typography.titleLarge)
        Text(tr("For a repeatable hardware check, play the original reference on a consenting second device at a fixed volume/distance. Capture once with the Android effect off and once on, explicitly tapping Start each time. Hardware suppression is binary; the slider below is only our local software gate.",
            "Для повторяемого аппаратного теста запустите исходный эталон на втором устройстве с одинаковой громкостью и расстоянием. Один раз запишите с системным эффектом выключенным, затем включённым — каждый раз явно нажмите «Начать». Системное подавление только вкл./выкл.; ползунок регулирует лишь локальный программный фильтр."),
            style = MaterialTheme.typography.bodyMedium)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(tr("Android noise suppressor", "Системное шумоподавление"))
                Text(if (platformAvailable) tr("On/off for the next test only", "Вкл./выкл. только для следующего теста")
                    else tr("Unavailable on this device", "Устройство не поддерживает"), style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = requestPlatform, onCheckedChange = { requestPlatform = it },
                enabled = platformAvailable && work == null)
        }
        if (recording) {
            Text(tr("● Recording microphone · $captureRemaining s", "● Запись микрофона · $captureRemaining с"), color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = { clear() }) { Text(tr("Stop and discard", "Остановить и удалить")) }
        } else Button(onClick = ::startTest, enabled = work == null) {
            Text(tr("Start 3-second test", "Начать тест на 3 секунды"))
        }
        sample?.let { captured ->
            val length = String.format(Locale.ROOT, "%.2f", captured.samples.size.toDouble() / NoisePreviewPolicy.sampleRate)
            Text(tr("Sample length: $length s", "Длина образца: $length с"), style = MaterialTheme.typography.bodySmall)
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
