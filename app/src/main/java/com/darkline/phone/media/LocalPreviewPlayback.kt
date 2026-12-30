// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.media

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.darkline.phone.diagnostics.DiagnosticOperation
import com.darkline.phone.diagnostics.DiagnosticOutcome
import com.darkline.phone.diagnostics.DiagnosticReason
import com.darkline.phone.diagnostics.DiagnosticRoute
import com.darkline.phone.diagnostics.DiagnosticStage
import com.darkline.phone.diagnostics.DiagnosticVolume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/** The local preview never changes system audio mode, routes or volume. */
internal val previewAudioAttributes: AudioAttributes = AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_MEDIA)
    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
    .build()

internal fun localMediaVolume(context: Context): DiagnosticVolume = runCatching {
    val audio = context.getSystemService(AudioManager::class.java)
        ?: return@runCatching DiagnosticVolume.UNKNOWN
    if (audio.isStreamMute(AudioManager.STREAM_MUSIC) ||
        audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) DiagnosticVolume.MUTED
    else DiagnosticVolume.NONZERO
}.getOrDefault(DiagnosticVolume.UNKNOWN)

@android.annotation.SuppressLint("InlinedApi")
internal fun localRoute(device: AudioDeviceInfo?): DiagnosticRoute = when (device?.type) {
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> DiagnosticRoute.SPEAKER
    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> DiagnosticRoute.EARPIECE
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL -> DiagnosticRoute.WIRED
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    AudioDeviceInfo.TYPE_HEARING_AID, AudioDeviceInfo.TYPE_BLE_HEADSET,
    AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_BROADCAST -> DiagnosticRoute.BLUETOOTH
    AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY,
    AudioDeviceInfo.TYPE_USB_HEADSET -> DiagnosticRoute.USB
    null, AudioDeviceInfo.TYPE_UNKNOWN -> DiagnosticRoute.UNKNOWN
    else -> DiagnosticRoute.OTHER
}

/** The callback marks focus loss; a local audio operation never auto-resumes or ducks
 * itself around another call. Abandon only a focus request that was actually granted. */
internal class PreviewAudioFocus(context: Context, onLoss: () -> Unit = {}) : AutoCloseable {
    private val manager: AudioManager? = context.getSystemService(AudioManager::class.java)
    private val lost = AtomicBoolean(false)
    private val granted = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(previewAudioAttributes)
        .setAcceptsDelayedFocusGain(false)
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener({ change ->
            if (change < 0 && !closed.get() && lost.compareAndSet(false, true)) onLoss()
        }, Handler(Looper.getMainLooper()))
        .build()

    fun acquire(): Boolean {
        if (closed.get()) return false
        val accepted = runCatching {
            manager?.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }.getOrDefault(false)
        if (accepted) granted.set(true)
        return accepted && !lost.get()
    }

    fun hasLostFocus(): Boolean = lost.get()

    override fun close() {
        if (closed.compareAndSet(false, true) && granted.getAndSet(false)) {
            runCatching { manager?.abandonAudioFocusRequest(request) }
        }
    }
}

internal class LocalPlaybackFailure(val reason: DiagnosticReason) : Exception()
internal data class LocalPlaybackResult(val frames: Int, val route: DiagnosticRoute, val volume: DiagnosticVolume)

/**
 * Play a bounded in-memory PCM source through the real Android static AudioTrack.
 * A successfully created static track has no data until write(); only thereafter
 * is STATE_INITIALIZED required. A timeout/partial transfer is a failure, not a
 * silent success. Audio head completion is not physical audibility.
 */
internal object LocalPreviewPlayback {
    suspend fun play(context: Context, samples: ShortArray, operation: DiagnosticOperation,
                     safetyReason: () -> DiagnosticReason?): LocalPlaybackResult =
        withContext(Dispatchers.IO) {
            require(samples.isNotEmpty() && samples.size <= NoisePreviewPolicy.maxSamples)
            var track: AudioTrack? = null
            var focus: PreviewAudioFocus? = null
            var stage = DiagnosticStage.SAFETY
            fun ensureSafe() {
                safetyReason()?.let { throw LocalPlaybackFailure(it) }
                if (focus?.hasLostFocus() == true) throw LocalPlaybackFailure(DiagnosticReason.AUDIO_FOCUS_LOST)
            }
            fun failure(reason: DiagnosticReason): Nothing = throw LocalPlaybackFailure(reason)
            try {
                ensureSafe()
                operation.mark(stage, DiagnosticOutcome.OK)
                focus = PreviewAudioFocus(context)
                if (focus?.acquire() != true) failure(DiagnosticReason.AUDIO_FOCUS_DENIED)
                stage = DiagnosticStage.OPEN
                val player = AudioTrack.Builder().setAudioAttributes(previewAudioAttributes)
                    .setAudioFormat(AudioFormat.Builder()
                        .setSampleRate(NoisePreviewPolicy.sampleRate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(samples.size * 2).build()
                track = player
                if (player.state != AudioTrack.STATE_NO_STATIC_DATA && player.state != AudioTrack.STATE_INITIALIZED)
                    failure(DiagnosticReason.INIT_FAILED)
                operation.mark(stage, DiagnosticOutcome.OK)
                stage = DiagnosticStage.WRITE
                // MODE_STATIC writes always start at offset zero in the native buffer.
                // Never retry a short transfer as if this were streaming mode.
                val written = player.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
                if (written != samples.size || player.state != AudioTrack.STATE_INITIALIZED)
                    failure(DiagnosticReason.WRITE_FAILED)
                operation.mark(stage, DiagnosticOutcome.OK)
                ensureSafe()
                stage = DiagnosticStage.START
                player.play()
                if (player.playState != AudioTrack.PLAYSTATE_PLAYING) failure(DiagnosticReason.START_FAILED)
                operation.mark(stage, DiagnosticOutcome.OK)
                stage = DiagnosticStage.PROGRESS
                val expectedMs = (samples.size * 1000L) / NoisePreviewPolicy.sampleRate
                val deadline = SystemClock.elapsedRealtime() + expectedMs + 2_000L
                var frames = 0
                var progressSeen = false
                var route = DiagnosticRoute.UNKNOWN
                var volume = localMediaVolume(context)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    ensureSafe()
                    frames = player.playbackHeadPosition
                    val observedRoute = localRoute(runCatching { player.routedDevice }.getOrNull())
                    val nowRoute = if (observedRoute == DiagnosticRoute.UNKNOWN) route else observedRoute
                    val nowVolume = localMediaVolume(context)
                    if (nowRoute != route || nowVolume != volume || (!progressSeen && frames > 0)) {
                        route = nowRoute
                        volume = nowVolume
                        operation.mark(DiagnosticStage.ROUTE, DiagnosticOutcome.OK,
                            reason = if (volume == DiagnosticVolume.MUTED) DiagnosticReason.MUTED_VOLUME else null,
                            route = route, volume = volume)
                    }
                    if (!progressSeen && frames > 0) {
                        progressSeen = true
                        operation.mark(stage, DiagnosticOutcome.OK, capability = true)
                    }
                    if (frames >= samples.size) break
                    if (SystemClock.elapsedRealtime() >= deadline) failure(DiagnosticReason.TIMEOUT)
                    delay(15)
                }
                ensureSafe()
                operation.mark(DiagnosticStage.COMPLETE, DiagnosticOutcome.OK,
                    reason = if (volume == DiagnosticVolume.MUTED) DiagnosticReason.MUTED_VOLUME else null,
                    route = route, volume = volume, capability = progressSeen)
                LocalPlaybackResult(frames, route, volume)
            } catch (cancelled: CancellationException) {
                operation.mark(DiagnosticStage.CANCEL, DiagnosticOutcome.CANCELLED, DiagnosticReason.USER_CANCELLED)
                throw cancelled
            } catch (failure: LocalPlaybackFailure) {
                operation.mark(stage, if (stage == DiagnosticStage.SAFETY) DiagnosticOutcome.BLOCKED else DiagnosticOutcome.FAILED,
                    failure.reason)
                throw failure
            } catch (failure: Exception) {
                val reason = if (failure is SecurityException) DiagnosticReason.PERMISSION else when (stage) {
                    DiagnosticStage.OPEN -> DiagnosticReason.INIT_FAILED
                    DiagnosticStage.WRITE -> DiagnosticReason.WRITE_FAILED
                    DiagnosticStage.START -> DiagnosticReason.START_FAILED
                    else -> DiagnosticReason.IO_FAILED
                }
                operation.mark(stage, DiagnosticOutcome.FAILED, reason)
                throw LocalPlaybackFailure(reason)
            } finally {
                runCatching { track?.stop() }
                val released = runCatching { track?.release() }.isSuccess
                focus?.close()
                operation.mark(DiagnosticStage.RELEASE, if (released) DiagnosticOutcome.OK else DiagnosticOutcome.FAILED,
                    if (released) null else DiagnosticReason.IO_FAILED)
            }
        }
}
