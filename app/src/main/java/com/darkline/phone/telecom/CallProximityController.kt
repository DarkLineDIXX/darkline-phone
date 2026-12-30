// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import com.darkline.phone.diagnostics.DiagnosticEvent as DE
import com.darkline.phone.diagnostics.DiagnosticStage as DS
import com.darkline.phone.diagnostics.DiagnosticOutcome as DO
import com.darkline.phone.diagnostics.DiagnosticReason as DR
import com.darkline.phone.diagnostics.DiagnosticOperation
import com.darkline.phone.diagnostics.DiagnosticRuntime

internal interface CallProximityHardware {
    fun startSensor(reading: (Float, Float) -> Unit): Boolean
    fun stopSensor()
    fun acquireScreenOff(): Boolean
    fun releaseScreenOff()
}

/** Native proximity screen-off wake lock is not a CPU wake lock or overlay; release immediately
 * when Telecom leaves the earpiece audio state. Sensor readout is only a second UI-touch defense. */
internal class AndroidCallProximityHardware(context: Context) : CallProximityHardware {
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private var listener: SensorEventListener? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun startSensor(reading: (Float, Float) -> Unit): Boolean {
        stopSensor()
        val manager = sensors ?: return false
        val proximity = manager.getDefaultSensor(Sensor.TYPE_PROXIMITY) ?: return false
        val candidate = object : SensorEventListener {
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            override fun onSensorChanged(event: SensorEvent) {
                if (listener === this && event.sensor.type == Sensor.TYPE_PROXIMITY)
                    event.values.firstOrNull()?.let { reading(it, event.sensor.maximumRange) }
            }
        }
        listener = candidate
        val registered = runCatching {
            manager.registerListener(candidate, proximity, SensorManager.SENSOR_DELAY_UI, Handler(Looper.getMainLooper()))
        }.getOrDefault(false)
        if (!registered) stopSensor()
        return registered
    }

    override fun stopSensor() {
        val previous = listener
        listener = null
        if (previous != null) runCatching { sensors?.unregisterListener(previous) }
    }

    @SuppressLint("WakelockTimeout", "MissingPermission")
    override fun acquireScreenOff(): Boolean {
        val manager = power ?: return false
        if (!manager.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) return false
        return runCatching {
            val lock = wakeLock ?: manager.newWakeLock(
                PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "DarkLinePhone:InCallProximity"
            ).apply { setReferenceCounted(false) }.also { wakeLock = it }
            // Held only by the bound real InCallService while a live earpiece call is confirmed;
            // the controller releases on every ineligible transition and teardown, independent of Activity.
            if (!lock.isHeld) lock.acquire()
            lock.isHeld
        }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    override fun releaseScreenOff() {
        val lock = wakeLock
        wakeLock = null
        if (lock != null) runCatching { if (lock.isHeld) lock.release() }
    }
}

/** Main-thread state machine. Guard near immediately; require a stable far sample before
 * unguarding. Epoch rejects queued readings from a previous audio route or call session. */
internal class CallProximityController(
    private val hardware: CallProximityHardware,
    private val publishProtected: (Boolean) -> Unit,
    private val main: Handler = Handler(Looper.getMainLooper()),
) : AutoCloseable {
    private var enabled = false
    private var epoch = 0L
    private var touchBlocked = false
    private var farJob: Runnable? = null
    private var diagnostic: DiagnosticOperation? = null

    fun update(shouldProtect: Boolean) {
        if (!shouldProtect) {
            if (enabled) close()
            return
        }
        if (enabled) return
        enabled = true
        val generation = ++epoch
        val operation = TelecomDiagnostics.start(DE.CALL_PROXIMITY)
        diagnostic = operation
        val sensor = runCatching {
            hardware.startSensor { distance, maximum ->
                if (enabled && generation == epoch) sample(distance, maximum, generation)
            }
        }.getOrDefault(false)
        operation.mark(DS.SOURCE, if (sensor) DO.OK else DO.BLOCKED, capability = sensor,
            reason = if (sensor) null else DR.NOT_AVAILABLE)
        // A level-supported native lock is useful even if an OEM sensor listener cannot register.
        // Conversely sensor callbacks still prevent cheek taps if only the wake lock is unavailable.
        val screenOff = runCatching { hardware.acquireScreenOff() }.getOrDefault(false)
        operation.mark(DS.START, if (screenOff) DO.OK else DO.BLOCKED, capability = screenOff,
            reason = if (screenOff) null else DR.NOT_AVAILABLE)
    }

    private fun sample(distance: Float, maximum: Float, generation: Long) {
        val near = CallProximityPolicy.sampleNear(distance, maximum)
        if (near == null || near) {
            // Invalid sample never completes a far debounce; consecutive near blocks immediately.
            farJob?.let { main.removeCallbacks(it) }
            farJob = null
            if (near == true) setProtected(true)
        } else if (touchBlocked && farJob == null) {
            // Repeated legitimate far readings do not postpone release indefinitely.
            farJob = Runnable {
                farJob = null
                if (enabled && generation == epoch) setProtected(false)
            }.also { main.postDelayed(it, FAR_STABLE_MS) }
        }
    }

    private fun setProtected(next: Boolean) {
        if (touchBlocked == next) return
        touchBlocked = next
        diagnostic?.mark(DS.TRANSITION, DO.OK, capability = next)
        publishProtected(next)
    }

    override fun close() {
        val wasEnabled = enabled
        enabled = false
        epoch++
        farJob?.let { main.removeCallbacks(it) }
        farJob = null
        val stopped = runCatching { hardware.stopSensor() }.isSuccess
        val released = runCatching { hardware.releaseScreenOff() }.isSuccess
        setProtected(false)
        if (wasEnabled) diagnostic?.mark(DS.RELEASE, if (stopped && released) DO.UNKNOWN else DO.FAILED)
        diagnostic = null
    }

    private companion object { const val FAR_STABLE_MS = 150L }
}
