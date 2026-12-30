// SPDX-License-Identifier: GPL-3.0-only
@file:Suppress("DEPRECATION")
package com.darkline.phone.debug

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.telecom.TelecomManager
import com.darkline.phone.telecom.CallAvailability
import com.darkline.phone.telecom.Session

/** The test signal is deliberately distinct from Telecom's ringtone; no call, DND override,
 * audio-mode, route, volume, notification policy, or focus mutation is performed here. */
internal enum class DebugAlertStatus {
    Idle, Quiet, Disabled, DeviceSilent, DoNotDisturb, Unavailable,
    SoundRequested, VibrationRequested, BothRequested, SoundFailed, VibrationFailed, Failed
}

internal data class DebugAlertGate(
    val sound: Boolean, val vibration: Boolean, val blocked: DebugAlertStatus = DebugAlertStatus.Unavailable,
)

/** Pure policy makes absence of hardware, permissions, or any unknown state fail closed. */
internal object DebugAlertPolicy {
    fun gate(enabledSound: Boolean, enabledVibration: Boolean, foregroundUnlocked: Boolean,
             realIdle: Boolean, dndAll: Boolean, ringerMode: Int?, mediaAudible: Boolean,
             vibrationAvailable: Boolean): DebugAlertGate {
        if (!enabledSound && !enabledVibration) return DebugAlertGate(false, false, DebugAlertStatus.Disabled)
        if (!foregroundUnlocked || !realIdle) return DebugAlertGate(false, false)
        if (!dndAll) return DebugAlertGate(false, false, DebugAlertStatus.DoNotDisturb)
        if (ringerMode != AudioManager.RINGER_MODE_NORMAL && ringerMode != AudioManager.RINGER_MODE_VIBRATE)
            return DebugAlertGate(false, false,
                if (ringerMode == AudioManager.RINGER_MODE_SILENT) DebugAlertStatus.DeviceSilent else DebugAlertStatus.Unavailable)
        val sound = enabledSound && ringerMode == AudioManager.RINGER_MODE_NORMAL && mediaAudible
        val vibration = enabledVibration && vibrationAvailable
        return DebugAlertGate(sound, vibration,
            if (!sound && ringerMode == AudioManager.RINGER_MODE_VIBRATE) DebugAlertStatus.DeviceSilent else DebugAlertStatus.Unavailable)
    }

    fun foregroundUnlocked(context: Context): Boolean = runCatching {
        val lock = requireNotNull(context.getSystemService(KeyguardManager::class.java))
        !lock.isKeyguardLocked && !lock.isDeviceLocked &&
            context.getSystemService(PowerManager::class.java)?.isInteractive == true
    }.getOrDefault(false)

    @SuppressLint("MissingPermission")
    fun realIdle(context: Context): Boolean {
        val snapshot = Session.stream.value
        if (snapshot.availability != CallAvailability.Ready || snapshot.calls.isNotEmpty() ||
            context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return false
        return runCatching { context.getSystemService(TelecomManager::class.java)?.isInCall == false }.getOrDefault(false)
    }

    fun inspect(context: Context, sound: Boolean, vibration: Boolean, foreground: Boolean): DebugAlertGate {
        val audio = context.getSystemService(AudioManager::class.java)
        val nm = context.getSystemService(NotificationManager::class.java)
        val vibrator = context.getSystemService(Vibrator::class.java)
        return gate(sound, vibration, foreground && foregroundUnlocked(context), realIdle(context),
            runCatching { nm?.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL }.getOrDefault(false),
            runCatching { audio?.ringerMode }.getOrNull(),
            runCatching { audio != null && !audio.isStreamMute(AudioManager.STREAM_MUSIC) &&
                audio.getStreamVolume(AudioManager.STREAM_MUSIC) > 0 }.getOrDefault(false),
            runCatching { context.checkSelfPermission(Manifest.permission.VIBRATE) == PackageManager.PERMISSION_GRANTED &&
                vibrator?.hasVibrator() == true }.getOrDefault(false))
    }
}

internal interface DebugAlertOutput {
    fun sound(): Boolean
    fun vibration(): Boolean
    fun stopSound()
    fun stopVibration()
    fun release()
}

/** Main-thread, bounded pulse controller. A successful request is not proof of physical audibility
 * or vibration; the status uses "requested" rather than "played" for exactly that reason. */
internal class DebugAlertController(private val output: DebugAlertOutput) {
    fun pulse(gate: DebugAlertGate): DebugAlertStatus {
        if (!gate.sound) output.stopSound()
        if (!gate.vibration) output.stopVibration()
        if (!gate.sound && !gate.vibration) return gate.blocked
        val sound = !gate.sound || runCatching(output::sound).getOrDefault(false)
        val vibration = !gate.vibration || runCatching(output::vibration).getOrDefault(false)
        return when {
            !sound && !vibration -> DebugAlertStatus.Failed
            !sound -> DebugAlertStatus.SoundFailed
            !vibration -> DebugAlertStatus.VibrationFailed
            gate.sound && gate.vibration -> DebugAlertStatus.BothRequested
            gate.sound -> DebugAlertStatus.SoundRequested
            else -> DebugAlertStatus.VibrationRequested
        }
    }
    fun stop() {
        output.stopSound()
        output.stopVibration()
        output.release()
    }
}

internal class AndroidDebugAlertOutput(private val context: Context) : DebugAlertOutput {
    private var tone: ToneGenerator? = null
    private var vibrationUntil = 0L
    private val vibrator get() = context.getSystemService(Vibrator::class.java)

    override fun sound(): Boolean = runCatching {
        // Media volume and DND are checked first. This short distinct signal does not use the
        // real call stream or the user's ringtone; repeating is controlled by the visible lab.
        val player = tone ?: ToneGenerator(AudioManager.STREAM_MUSIC, 55).also { tone = it }
        player.startTone(ToneGenerator.TONE_PROP_BEEP2, SOUND_MS)
    }.getOrDefault(false)

    @SuppressLint("MissingPermission") // explicit normal permission check; not a call vibration.
    override fun vibration(): Boolean = runCatching {
        if (context.checkSelfPermission(Manifest.permission.VIBRATE) != PackageManager.PERMISSION_GRANTED) return false
        val output = vibrator ?: return false
        if (!output.hasVibrator()) return false
        output.vibrate(VibrationEffect.createOneShot(VIBRATION_MS, VibrationEffect.DEFAULT_AMPLITUDE),
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT).build())
        vibrationUntil = SystemClock.elapsedRealtime() + VIBRATION_MS
        true
    }.getOrDefault(false)

    override fun stopSound() { runCatching { tone?.stopTone() } }
    @SuppressLint("MissingPermission")
    override fun stopVibration() {
        // Only cancel a still-active test pulse, never a later real-call vibration from this app.
        if (vibrationUntil > SystemClock.elapsedRealtime() &&
            context.checkSelfPermission(Manifest.permission.VIBRATE) == PackageManager.PERMISSION_GRANTED)
            runCatching { vibrator?.cancel() }
        vibrationUntil = 0L
    }
    override fun release() {
        val old = tone
        tone = null
        runCatching { old?.release() }
    }
    private companion object {
        const val SOUND_MS = 240
        const val VIBRATION_MS = 120L
    }
}
