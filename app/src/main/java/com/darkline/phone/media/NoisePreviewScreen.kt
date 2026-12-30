// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.media

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import android.os.PowerManager
import android.os.SystemClock
import android.telecom.TelecomManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.darkline.phone.telecom.Session
import com.darkline.phone.diagnostics.DiagnosticEvent
import com.darkline.phone.diagnostics.DiagnosticOperation
import com.darkline.phone.diagnostics.DiagnosticOutcome
import com.darkline.phone.diagnostics.DiagnosticReason
import com.darkline.phone.diagnostics.DiagnosticRoute
import com.darkline.phone.diagnostics.DiagnosticRuntime
import com.darkline.phone.diagnostics.DiagnosticSource
import com.darkline.phone.diagnostics.DiagnosticStage
import com.darkline.phone.diagnostics.DiagnosticVolume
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
private fun previewSafetyReason(context: Context, foreground: AtomicBoolean,
                                requireMicrophone: Boolean = true): DiagnosticReason? = runCatching {
    when {
        !foreground.get() -> return@runCatching DiagnosticReason.BACKGROUND
        requireMicrophone && ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
            return@runCatching DiagnosticReason.PERMISSION
    }
    val power = context.getSystemService(PowerManager::class.java) ?: return@runCatching DiagnosticReason.NOT_AVAILABLE
    val keyguard = context.getSystemService(KeyguardManager::class.java) ?: return@runCatching DiagnosticReason.NOT_AVAILABLE
    if (!power.isInteractive || keyguard.isDeviceLocked || keyguard.isKeyguardLocked)
        return@runCatching DiagnosticReason.LOCKED
    if (Session.stream.value.calls.isNotEmpty()) return@runCatching DiagnosticReason.REAL_CALL
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED)
        return@runCatching DiagnosticReason.PERMISSION
    val telecom = context.getSystemService(TelecomManager::class.java) ?: return@runCatching DiagnosticReason.NOT_AVAILABLE
    if (telecom.isInCall) return@runCatching DiagnosticReason.REAL_CALL
    val audio = context.getSystemService(AudioManager::class.java) ?: return@runCatching DiagnosticReason.NOT_AVAILABLE
    if (audio.mode != AudioManager.MODE_NORMAL) DiagnosticReason.COMMUNICATION_MODE else null
}.getOrElse { if (it is SecurityException) DiagnosticReason.PERMISSION else DiagnosticReason.NOT_AVAILABLE }

private fun previewSafe(context: Context, foreground: AtomicBoolean, requireMicrophone: Boolean = true): Boolean =
    previewSafetyReason(context, foreground, requireMicrophone) == null

@android.annotation.SuppressLint("MissingPermission")
private suspend fun capturePreview(
    context: Context, foreground: AtomicBoolean, requestPlatform: Boolean,
    inFlight: AtomicReference<ShortArray?>, operation: DiagnosticOperation,
): PreviewCapture = withContext(Dispatchers.IO) {
    var stage = DiagnosticStage.SAFETY
    var releaseRecorder: AudioRecord? = null
    var effect: NoiseSuppressor? = null
    val temporary = ShortArray(320)
    fun ensureSafe() { previewSafetyReason(context, foreground)?.let { throw LocalPlaybackFailure(it) } }
    try {
        ensureSafe()
        operation.mark(stage, DiagnosticOutcome.OK)
        stage = DiagnosticStage.OPEN
        val rate = NoisePreviewPolicy.sampleRate
        val minBytes = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBytes <= 0) throw LocalPlaybackFailure(DiagnosticReason.INIT_FAILED)
        val recorder = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(maxOf(minBytes, 4096)).build()
        releaseRecorder = recorder
        if (recorder.state != AudioRecord.STATE_INITIALIZED) throw LocalPlaybackFailure(DiagnosticReason.INIT_FAILED)
        val captured = ShortArray(NoisePreviewPolicy.maxSamples)
        inFlight.set(captured)
        operation.mark(stage, DiagnosticOutcome.OK)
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
        ensureSafe()
        stage = DiagnosticStage.START
        recorder.startRecording()
        if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw LocalPlaybackFailure(DiagnosticReason.START_FAILED)
        operation.mark(stage, DiagnosticOutcome.OK)
        // The device may change effect state at capture start; report only what the
        // Android effect actually reports for the running session.
        effect?.let { ns ->
            platform = runCatching {
                if (!ns.hasControl() || ns.enabled != requestPlatform) PlatformNoiseResult.NotControlled
                else if (ns.enabled) PlatformNoiseResult.Enabled else PlatformNoiseResult.Disabled
            }.getOrDefault(PlatformNoiseResult.NotControlled)
        }
        operation.mark(DiagnosticStage.SNAPSHOT,
            if (platform == PlatformNoiseResult.NotControlled) DiagnosticOutcome.FAILED else DiagnosticOutcome.OK,
            reason = when (platform) {
                PlatformNoiseResult.Unsupported -> DiagnosticReason.UNSUPPORTED
                PlatformNoiseResult.NotControlled -> DiagnosticReason.DENIED
                else -> null
            }, capability = platform == PlatformNoiseResult.Enabled)
        stage = DiagnosticStage.PROGRESS
        val deadline = SystemClock.elapsedRealtime() + 4_000L
        var written = 0
        while (written < captured.size && SystemClock.elapsedRealtime() < deadline) {
            currentCoroutineContext().ensureActive()
            ensureSafe()
            val count = recorder.read(temporary, 0, minOf(temporary.size, captured.size - written), AudioRecord.READ_NON_BLOCKING)
            if (count < 0) throw LocalPlaybackFailure(DiagnosticReason.IO_FAILED)
            if (count > 0) {
                temporary.copyInto(captured, written, 0, count)
                written += count
            } else delay(10)
        }
        ensureSafe()
        if (written < rate) throw LocalPlaybackFailure(DiagnosticReason.TIMEOUT)
        val result = if (written == captured.size) captured else captured.copyOf(written).also {
            captured.fill(0)
            inFlight.set(it)
        }
        operation.mark(DiagnosticStage.COMPLETE, DiagnosticOutcome.OK, capability = true)
        PreviewCapture(result, platform)
    } catch (cancelled: CancellationException) {
        operation.mark(DiagnosticStage.CANCEL, DiagnosticOutcome.CANCELLED, DiagnosticReason.USER_CANCELLED)
        throw cancelled
    } catch (failure: LocalPlaybackFailure) {
        operation.mark(stage, if (stage == DiagnosticStage.SAFETY) DiagnosticOutcome.BLOCKED else DiagnosticOutcome.FAILED, failure.reason)
        throw failure
    } catch (failure: Exception) {
        val reason = if (failure is SecurityException) DiagnosticReason.PERMISSION else when (stage) {
            DiagnosticStage.OPEN -> DiagnosticReason.INIT_FAILED
            DiagnosticStage.START -> DiagnosticReason.START_FAILED
            else -> DiagnosticReason.IO_FAILED
        }
        operation.mark(stage, DiagnosticOutcome.FAILED, reason)
        throw LocalPlaybackFailure(reason)
    } finally {
        temporary.fill(0)
        runCatching { releaseRecorder?.stop() }
        val effectReleased = runCatching { effect?.release() }.isSuccess
        val recorderReleased = runCatching { releaseRecorder?.release() }.isSuccess
        operation.mark(DiagnosticStage.RELEASE,
            if (effectReleased && recorderReleased) DiagnosticOutcome.OK else DiagnosticOutcome.FAILED,
            if (effectReleased && recorderReleased) null else DiagnosticReason.IO_FAILED)
    }
}

private suspend fun replayPreview(context: Context, foreground: AtomicBoolean, samples: ShortArray, strength: Int,
                                  operation: DiagnosticOperation, requireMicrophone: Boolean = true): LocalPlaybackResult =
    withContext(Dispatchers.IO) {
        val data = NoisePreviewPolicy.filter(samples, strength)
        try { LocalPreviewPlayback.play(context, data, operation) { previewSafetyReason(context, foreground, requireMicrophone) } }
        finally { data.fill(0) }
    }

@OptIn(ExperimentalLayoutApi::class)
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
    var referenceStatus by remember { mutableStateOf<String?>(null) }
    var activeOperation by remember { mutableStateOf<DiagnosticOperation?>(null) }

    fun reasonText(reason: DiagnosticReason) = when (reason) {
        DiagnosticReason.PERMISSION -> tr("Required access was not granted.", "Не предоставлено необходимое разрешение.")
        DiagnosticReason.BACKGROUND, DiagnosticReason.LOCKED -> tr("Keep the test visible and unlocked.", "Оставьте тест открытым на разблокированном экране.")
        DiagnosticReason.REAL_CALL, DiagnosticReason.COMMUNICATION_MODE -> tr("A call or communication session interrupted the test.", "Звонок или другой сеанс связи прервал тест.")
        DiagnosticReason.AUDIO_FOCUS_DENIED, DiagnosticReason.AUDIO_FOCUS_LOST -> tr("Audio focus unavailable. Stop other audio and retry.", "Звуковой фокус недоступен. Остановите другое воспроизведение и повторите.")
        DiagnosticReason.INIT_FAILED -> tr("Audio hardware could not be initialized. Retry.", "Не удалось открыть звуковое устройство. Повторите тест.")
        DiagnosticReason.WRITE_FAILED -> tr("The audio buffer was not accepted in full. Retry.", "Звуковой буфер принят не полностью. Повторите тест.")
        DiagnosticReason.START_FAILED -> tr("The audio device did not start. Retry.", "Звуковое устройство не запустилось. Повторите тест.")
        DiagnosticReason.TIMEOUT -> tr("Playback or recording did not complete in time. Retry.", "Воспроизведение или запись не завершились вовремя. Повторите тест.")
        DiagnosticReason.MUTED_VOLUME -> tr("Media volume is muted. Adjust volume and retry.", "Мультимедиа без звука. Отрегулируйте громкость и повторите.")
        else -> tr("Local audio unavailable. Retry.", "Локальный звук недоступен. Повторите тест.")
    }
    fun playbackText(result: LocalPlaybackResult): String {
        val route = when (result.route) {
            DiagnosticRoute.SPEAKER -> tr("speaker", "динамик")
            DiagnosticRoute.EARPIECE -> tr("earpiece", "разговорный динамик")
            DiagnosticRoute.BLUETOOTH -> "Bluetooth"
            DiagnosticRoute.WIRED -> tr("wired headset", "проводная гарнитура")
            DiagnosticRoute.USB -> "USB"
            DiagnosticRoute.OTHER -> tr("other output", "другой выход")
            DiagnosticRoute.UNKNOWN -> tr("not reported", "не определён")
        }
        return if (result.volume == DiagnosticVolume.MUTED) reasonText(DiagnosticReason.MUTED_VOLUME)
        else tr("Signal played to completion · output: $route. Confirm that it was audible.",
            "Сигнал воспроизведён до конца · выход: $route. Подтвердите, что звук был слышен.")
    }

    fun clear(reason: DiagnosticReason = DiagnosticReason.USER_CANCELLED) {
        if (work != null) activeOperation?.mark(DiagnosticStage.CANCEL, DiagnosticOutcome.CANCELLED, reason)
        activeOperation = null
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
                clear(DiagnosticReason.BACKGROUND)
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
            val reason = previewSafetyReason(context, foreground, requireMicrophone = !referencePlaying)
            if ((sample != null && !previewSafe(context, foreground)) || (work != null && reason != null))
                clear(reason ?: DiagnosticReason.NOT_AVAILABLE)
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
        val operation = DiagnosticRuntime.operation(DiagnosticEvent.NOISE_MIC_CAPTURE, DiagnosticSource.MICROPHONE)
        operation.mark(DiagnosticStage.REQUEST, DiagnosticOutcome.BEGIN)
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            operation.mark(DiagnosticStage.SAFETY, DiagnosticOutcome.BLOCKED, DiagnosticReason.PERMISSION)
            permission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        previewSafetyReason(context, foreground)?.let { reason ->
            operation.mark(DiagnosticStage.SAFETY, DiagnosticOutcome.BLOCKED, reason)
            status = reasonText(reason)
            return
        }
        clear()
        val requested = requestPlatform
        val transfer = AtomicReference<PreviewCapture?>(null)
        activeOperation = operation
        recording = true
        captureStarted = SystemClock.elapsedRealtime()
        captureRemaining = 3
        status = null
        work = scope.launch {
            try {
                val result = capturePreview(context, foreground, requested, inFlight, operation)
                transfer.set(result)
                currentCoroutineContext().ensureActive()
                if (previewSafe(context, foreground)) {
                    sample = result
                    inFlight.compareAndSet(result.samples, null)
                    transfer.set(null)
                }
            } catch (e: CancellationException) { throw e }
            catch (failure: LocalPlaybackFailure) { status = reasonText(failure.reason) }
            catch (_: Exception) { status = reasonText(DiagnosticReason.IO_FAILED) }
            finally {
                transfer.getAndSet(null)?.samples?.fill(0)
                inFlight.getAndSet(null)?.fill(0)
                recording = false
                activeOperation = null
                work = null
            }
        }
    }

    fun replay(adjusted: Boolean) {
        val captured = sample ?: return
        if (work != null) return
        val operation = DiagnosticRuntime.operation(DiagnosticEvent.NOISE_CAPTURE_PLAYBACK, DiagnosticSource.MICROPHONE)
        operation.mark(DiagnosticStage.REQUEST, DiagnosticOutcome.BEGIN, capability = adjusted)
        previewSafetyReason(context, foreground)?.let { reason ->
            operation.mark(DiagnosticStage.SAFETY, DiagnosticOutcome.BLOCKED, reason)
            status = reasonText(reason)
            return
        }
        val amount = if (adjusted) strength else 0
        activeOperation = operation
        playing = true
        status = null
        work = scope.launch {
            val local = captured.samples.copyOf()
            try { status = playbackText(replayPreview(context, foreground, local, amount, operation)) }
            catch (e: CancellationException) {
                status = tr("Local playback stopped.", "Локальное воспроизведение остановлено.")
                throw e
            }
            catch (failure: LocalPlaybackFailure) { status = reasonText(failure.reason) }
            catch (_: Exception) { status = reasonText(DiagnosticReason.IO_FAILED) }
            finally { local.fill(0); activeOperation = null; playing = false; work = null }
        }
    }

    fun replayReference(filtered: Boolean) {
        if (work != null) return
        val language = referenceLanguage
        val operation = DiagnosticRuntime.operation(DiagnosticEvent.NOISE_REFERENCE_PLAYBACK,
            if (language == "ru") DiagnosticSource.REFERENCE_RU else DiagnosticSource.REFERENCE_EN)
        operation.mark(DiagnosticStage.REQUEST, DiagnosticOutcome.BEGIN, capability = filtered)
        previewSafetyReason(context, foreground, requireMicrophone = false)?.let { reason ->
            operation.mark(DiagnosticStage.SAFETY, DiagnosticOutcome.BLOCKED, reason)
            referenceStatus = reasonText(reason)
            return
        }
        val amount = if (filtered) strength else 0
        val scene = referenceScene
        val noise = referenceNoise
        activeOperation = operation
        referencePlaying = true
        playing = true
        referenceStatus = null
        work = scope.launch {
            try {
                val (result, human) = withContext(Dispatchers.IO) {
                    val voice = VoiceReference.load(context.applicationContext, language)
                    try {
                        operation.mark(DiagnosticStage.SOURCE, if (voice == null) DiagnosticOutcome.FAILED else DiagnosticOutcome.OK,
                            reason = if (voice == null) DiagnosticReason.NOT_AVAILABLE else null,
                            sourceOverride = if (voice == null) DiagnosticSource.SYNTHETIC else null)
                        val local = NoisePreviewPolicy.reference(voice, scene, noise)
                        try { replayPreview(context, foreground, local, amount, operation, requireMicrophone = false) to (voice != null) }
                        finally { local.fill(0) }
                    } finally { voice?.fill(0) }
                }
                referenceStatus = (if (human) "" else tr("Synthetic fallback. ", "Синтетический запасной сигнал. ")) + playbackText(result)
            } catch (e: CancellationException) {
                referenceStatus = tr("Reference playback stopped.", "Воспроизведение эталона остановлено.")
                throw e
            }
            catch (failure: LocalPlaybackFailure) { referenceStatus = reasonText(failure.reason) }
            catch (_: Exception) { referenceStatus = reasonText(DiagnosticReason.IO_FAILED) }
            finally { activeOperation = null; referencePlaying = false; playing = false; work = null }
        }
    }

    BackHandler { clear(); onBack() }
    val colors = MaterialTheme.colorScheme
    // This route is entered outside the ordinary settings Surface. Establish the
    // correct background *and* LocalContentColor rather than relying on ambient black.
    Surface(Modifier.fillMaxSize().testTag("noise_preview_root"), color = colors.surface,
        contentColor = colors.onSurface) {
        Column(Modifier.fillMaxSize()) {
            com.darkline.phone.ui.PrismSettingsHeader(tr("Local microphone test", "Локальный тест микрофона"),
                onBack = { clear(); onBack() })
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                NoisePanel {
                    NoiseText(tr("Local and private", "Локально и приватно"),
                        style = MaterialTheme.typography.titleMedium)
                    NoiseText(tr("Local microphone preview only. Android does not let a normal dialer control SIM-call audio, or audio inside other calling apps.",
                        "Только локальный тест микрофона. Android не позволяет обычной звонилке управлять звуком SIM-разговора и других приложений."),
                        Modifier.testTag("noise_privacy_scope"))
                    NoiseText(tr("No files, no upload, no background recording. Speak for up to 3 seconds; temporary sound stays in memory and is cleared on leaving, locking or a call.",
                        "Без файлов, отправки и фоновой записи. Говорите до 3 секунд: звук остаётся только в памяти и удаляется при выходе, блокировке или звонке."),
                        Modifier.testTag("noise_privacy_local"), secondary = true)
                }
                NoisePanel {
                    NoiseText(tr("Repeatable reference (no microphone)", "Эталон для сравнения (без микрофона)"),
                        Modifier.testTag("noise_reference_title"), style = MaterialTheme.typography.titleLarge)
                    NoiseText(tr("A real 3-second human reading in Russian or English from a public-domain LibriVox recording, with synthetic selectable noise textures and known quiet gaps. Compare exactly the same source at each filter level. If the bundled recording fails validation, the fallback is a clearly labeled synthetic test.",
                        "Трёхсекундная запись человеческой речи на русском или английском языке из общественного достояния LibriVox с воспроизводимыми синтетическими шумами и известными тихими участками. Сравнивайте один и тот же звук при разных уровнях фильтра. При недоступности записи используется явно обозначенный синтетический тест."),
                        Modifier.testTag("noise_reference_help"), secondary = true)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        FilterChip(selected = referenceLanguage == "ru", onClick = { referenceLanguage = "ru" },
                            enabled = work == null, label = { Text("Русский") })
                        FilterChip(selected = referenceLanguage == "en", onClick = { referenceLanguage = "en" },
                            enabled = work == null, label = { Text("English") })
                    }
                    NoiseText(if (referenceLanguage == "ru") tr("Voice: Anastasiia Solokha, Alexander Blok, Night, Street, Lamp, Drugstore, LibriVox (public domain).",
                        "Голос: Анастасия Солоха, Александр Блок, «Ночь, улица, фонарь, аптека», LibriVox (общественное достояние).") else tr("Voice: Deborah Stafford, William Wordsworth, I Wandered Lonely as a Cloud, LibriVox (public domain).",
                        "Голос: Дебора Стаффорд, Уильям Вордсворт, «I Wandered Lonely as a Cloud», LibriVox (общественное достояние)."),
                        Modifier.testTag("noise_source_credit"), style = MaterialTheme.typography.bodySmall, secondary = true)
                    HorizontalDivider(color = colors.outlineVariant)
                    NoiseText(tr("Noise environment (synthetic)", "Шумовая обстановка (синтетическая)"),
                        Modifier.testTag("noise_environment_title"), style = MaterialTheme.typography.titleMedium)
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
                    NoiseText(tr("Added noise: $referenceNoise%", "Интенсивность добавленного шума: $referenceNoise%"),
                        Modifier.testTag("noise_intensity_label"), style = MaterialTheme.typography.titleSmall)
                    Slider(value = referenceNoise.toFloat(), onValueChange = { referenceNoise = it.toInt().coerceIn(0, 100) },
                        valueRange = 0f..100f, enabled = work == null)
                    NoiseText(tr("A/B uses the same voice and deterministic noise; only the software filter differs.",
                        "А/Б использует один и тот же голос и воспроизводимый шум; меняется только программный фильтр."),
                        Modifier.testTag("noise_same_reference"), style = MaterialTheme.typography.bodySmall, secondary = true)
                    OutlinedButton(onClick = { replayReference(false) }, enabled = work == null,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("noise_play_reference")) {
                        Text(tr("Play original reference", "Прослушать исходный эталон"))
                    }
                    NoiseText(tr("Software preview filter: $strength%", "Сила фильтра для теста: $strength%"),
                        Modifier.testTag("noise_filter_strength_label"), style = MaterialTheme.typography.titleSmall)
                    Slider(value = strength.toFloat(), onValueChange = { strength = it.toInt().coerceIn(0, 100) },
                        valueRange = 0f..100f, enabled = work == null)
                    NoiseText(tr("Soft amplitude gate for the saved-in-memory sample only; not a system noise-control intensity.",
                        "Мягкий фильтр громкости только для тестового звука в памяти; не системная регулировка шумоподавления."),
                        Modifier.testTag("noise_filter_scope"), style = MaterialTheme.typography.bodySmall, secondary = true)
                    OutlinedButton(onClick = { replayReference(true) }, enabled = work == null,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("noise_play_filtered")) {
                        Text(tr("Play filtered reference", "Прослушать эталон с фильтром"))
                    }
                    comparison?.takeIf { it.language == referenceLanguage && it.strength == strength && it.scene == referenceScene && it.noiseLevel == referenceNoise }?.let { result ->
                        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
                            color = colors.surfaceContainerHighest, contentColor = colors.onSurface) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                NoiseText(if (result.human) tr("Source: validated human recording", "Источник: проверенная запись голоса")
                                    else tr("Source: synthetic fallback (not a real voice)", "Источник: синтетический запасной сигнал (не реальный голос)"),
                                    Modifier.testTag("noise_measurement_source"), style = MaterialTheme.typography.labelMedium)
                                val measured = result.value
                                val before = String.format(Locale.ROOT, "%.1f", measured.quietBeforeDbfs)
                                val after = String.format(Locale.ROOT, "%.1f", measured.quietAfterDbfs)
                                val reduction = String.format(Locale.ROOT, "%.1f", measured.quietReductionDb)
                                NoiseText(tr("Noise-only intervals: $before → $after dBFS; attenuation $reduction dB.",
                                    "Тихие шумовые участки: $before → $after дБFS; ослабление $reduction дБ."),
                                    Modifier.testTag("noise_reference_measurements"), style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                    NoiseText(tr("These are measurements of the known reference with added noise, not speech quality or actual call SNR.",
                        "Это измерения известного эталона с добавленным шумом, а не качество речи или SNR звонка."),
                        Modifier.testTag("noise_measurement_scope"), style = MaterialTheme.typography.bodySmall, secondary = true)
                    if (referencePlaying) {
                        NoiseText(tr("Playing reference…", "Воспроизводится эталон…"))
                        OutlinedButton(onClick = { work?.cancel() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text(tr("Stop reference", "Остановить эталон"))
                        }
                    }
                    referenceStatus?.let {
                        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
                            color = colors.surfaceContainerHighest, contentColor = colors.onSurface) {
                            NoiseText(it, Modifier.padding(12.dp).testTag("noise_reference_status"))
                        }
                    }
                }
                NoisePanel {
                    NoiseText(tr("Physical microphone comparison", "Сравнение физического микрофона"),
                        Modifier.testTag("noise_mic_title"), style = MaterialTheme.typography.titleLarge)
                    NoiseText(tr("For a repeatable hardware check, play the original reference on a consenting second device at a fixed volume/distance. Capture once with the Android effect off and once on, explicitly tapping Start each time. Hardware suppression is binary; the slider below is only our local software gate.",
                        "Для повторяемого аппаратного теста запустите исходный эталон на втором устройстве с одинаковой громкостью и расстоянием. Один раз запишите с системным эффектом выключенным, затем включённым — каждый раз явно нажмите «Начать». Системное подавление только вкл./выкл.; ползунок регулирует лишь локальный программный фильтр."),
                        Modifier.testTag("noise_mic_help"), secondary = true)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            NoiseText(tr("Android noise suppressor", "Системное шумоподавление"),
                                Modifier.testTag("noise_android_effect_title"), style = MaterialTheme.typography.titleSmall)
                            NoiseText(if (platformAvailable) tr("On/off for the next test only", "Вкл./выкл. только для следующего теста")
                                else tr("Unavailable on this device", "Устройство не поддерживает"),
                                Modifier.testTag("noise_android_effect_detail"), style = MaterialTheme.typography.bodySmall, secondary = true)
                        }
                        Switch(checked = requestPlatform, onCheckedChange = { requestPlatform = it },
                            enabled = platformAvailable && work == null)
                    }
                    if (recording) {
                        Text(tr("● Recording microphone · $captureRemaining s", "● Запись микрофона · $captureRemaining с"),
                            color = colors.error, fontWeight = FontWeight.SemiBold)
                        OutlinedButton(onClick = { clear() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text(tr("Stop and discard", "Остановить и удалить"))
                        }
                    } else Button(onClick = ::startTest, enabled = work == null,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("noise_mic_start")) {
                        Text(tr("Start 3-second test", "Начать тест на 3 секунды"))
                    }
                    sample?.let { captured ->
                        val length = String.format(Locale.ROOT, "%.2f", captured.samples.size.toDouble() / NoisePreviewPolicy.sampleRate)
                        NoiseText(tr("Sample length: $length s", "Длина образца: $length с"), style = MaterialTheme.typography.bodySmall)
                        NoiseText(when (captured.platform) {
                            PlatformNoiseResult.Unsupported -> tr("System effect: unsupported", "Системный эффект: недоступен")
                            PlatformNoiseResult.Enabled -> tr("System effect enabled on this sample", "Системный эффект включён для этого теста")
                            PlatformNoiseResult.Disabled -> tr("System effect disabled on this sample", "Системный эффект выключен для этого теста")
                            PlatformNoiseResult.NotControlled -> tr("System effect could not be controlled", "Не удалось управлять системным эффектом")
                        })
                        OutlinedButton(onClick = { replay(false) }, enabled = work == null,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(tr("Play captured sound", "Прослушать исходный тест")) }
                        OutlinedButton(onClick = { replay(true) }, enabled = work == null,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(tr("Play software-filtered sound", "Прослушать с фильтром")) }
                        if (playing) NoiseText(tr("Playing local sample…", "Воспроизводится локальный тест…"))
                        TextButton(onClick = { clear() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text(tr("Discard sound", "Удалить тестовый звук"))
                        }
                    }
                    status?.let { NoiseText(it, secondary = true) }
                }
            }
        }
    }
}

@Composable
private fun NoisePanel(content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp),
        color = colors.surfaceContainerLow, contentColor = colors.onSurface,
        border = BorderStroke(1.dp, colors.outlineVariant)) {
        Column(Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

/** Explicit semantic contrast tokens: ordinary body text never inherits the
 * ambient content color of a parent route outside Material Surface. */
@Composable
private fun NoiseText(text: String, modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyMedium, secondary: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Text(text, modifier = modifier, style = style,
        color = if (secondary) colors.onSurfaceVariant else colors.onSurface)
}
