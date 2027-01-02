// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.diagnostics

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.media.audiofx.NoiseSuppressor
import android.os.PowerManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.telecom.TelecomManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.AtomicFile
import com.darkline.phone.BuildConfig
import com.darkline.phone.R
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.sqrt
import kotlin.concurrent.withLock

internal class DiagnosticPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("darkline_diagnostics", Context.MODE_PRIVATE)
    var shakeEnabled: Boolean
        get() = runCatching { prefs.getBoolean("shake", false) }.getOrDefault(false)
        set(value) { prefs.edit().putBoolean("shake", value).apply() }
    var crashEnabled: Boolean
        get() = runCatching { prefs.getBoolean("crash_prompt", false) }.getOrDefault(false)
        set(value) { prefs.edit().putBoolean("crash_prompt", value).apply(); DiagnosticRuntime.journalEnabled(value) }
    var supportEmail: String
        get() = runCatching { DiagnosticPrivacy.effectiveSupportRecipient(prefs.getString("support_email", null)) }
            .getOrDefault("")
        set(value) {
            val normalized = if (value.isBlank()) "" else requireNotNull(DiagnosticPrivacy.supportAddress(value))
            prefs.edit().putString("support_email", normalized).apply()
        }
}

internal fun boundedRead(input: InputStream, limit: Int): ByteArray {
    val buffer = ByteArray(8192)
    val out = java.io.ByteArrayOutputStream(minOf(limit, buffer.size))
    var total = 0
    while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        if (n == 0) { val byte = input.read(); if (byte < 0) break; if (++total > limit) error("Too large"); out.write(byte); continue }
        total += n
        if (total > limit) error("Too large")
        out.write(buffer, 0, n)
    }
    return out.toByteArray()
}

/** Single private atomic marker only; no raw Throwable or automatic log files. */
internal object DiagnosticCrashStore {
    private const val RETENTION_MS = 7L * 24 * 60 * 60 * 1000
    private val lock = java.util.concurrent.locks.ReentrantLock()
    private fun file(context: Context) = AtomicFile(File(context.filesDir, "diagnostic-crash-v1.json"))

    // Never wait on an already-held diagnostic lock on the fatal path.
    fun write(context: Context, crash: CrashRecord) {
        if (!lock.tryLock()) return
        try {
            val data = DiagnosticPrivacy.crashJson(crash).toString().toByteArray(Charsets.UTF_8)
            require(data.size <= DiagnosticPrivacy.MAX_TEXT_BYTES)
            val f = file(context)
            val stream = f.startWrite()
            try { stream.write(data); f.finishWrite(stream) }
            catch (error: Throwable) { runCatching { f.failWrite(stream) }; throw error }
        } finally { lock.unlock() }
    }

    fun read(context: Context): CrashRecord? = lock.withLock {
        val f = file(context)
        val record = runCatching {
            f.openRead().use { DiagnosticPrivacy.parseCrash(boundedRead(it, DiagnosticPrivacy.MAX_TEXT_BYTES).toString(Charsets.UTF_8)) }
        }.getOrNull()
        val age = record?.let { System.currentTimeMillis() - it.time }
        if (record == null || age == null || age !in 0L..RETENTION_MS) {
            runCatching { f.delete() }
            null
        } else record
    }

    /** An older report must never delete a newer crash marker. */
    fun discard(context: Context, id: String? = null): Boolean = lock.withLock {
        if (id != null && read(context)?.id != id) return@withLock true
        runCatching {
            val f = file(context)
            f.delete()
            !f.baseFile.exists()
        }.getOrDefault(false)
    }
}

/**
 * A short process-local operation. It contains no caller/contact/account identifier.
 * Elapsed time is relative to the operation's monotonic start, never device uptime.
 */
internal class DiagnosticOperation internal constructor(
    private val event: DiagnosticEvent, private val id: Int,
    private val source: DiagnosticSource?, private val started: Long,
) {
    fun mark(stage: DiagnosticStage, outcome: DiagnosticOutcome,
             reason: DiagnosticReason? = null, route: DiagnosticRoute? = null,
             volume: DiagnosticVolume? = null, count: Int? = null,
             capability: Boolean? = null, sourceOverride: DiagnosticSource? = null, failure: Throwable? = null) {
        DiagnosticRuntime.record(Breadcrumb(event, System.currentTimeMillis(), operation = id,
            elapsedMs = (SystemClock.elapsedRealtime() - started)
                .coerceIn(0L, DiagnosticPrivacy.MAX_OPERATION_MS),
            stage = stage, outcome = outcome, reason = reason, route = route, volume = volume,
            source = sourceOverride ?: source, count = count?.takeIf { it in 0..DiagnosticPrivacy.MAX_EVENT_COUNT },
            capability = capability, failure = failure?.let(DiagnosticPrivacy::compactFailure)))
    }
}

/**
 * Memory-only bounded breadcrumb history. Immutable, atomically published snapshots
 * let reports and UI tests read without taking a writer lock or losing concurrent
 * audio/telecom events. CAS assigns the sequence with the event itself, so ordering
 * cannot diverge from the visible history. This never waits on another thread or
 * acquires an audio-thread mutex; only the last MAX_EVENTS remain in memory.
 */
internal class DiagnosticBreadcrumbRing {
    private val state = AtomicReference<List<Breadcrumb>>(emptyList())

    fun record(event: Breadcrumb) {
        while (true) {
            val current = state.get()
            val last = current.lastOrNull()?.sequence ?: 0
            val next = if (last == Int.MAX_VALUE) 1 else last + 1
            val retained = ArrayList<Breadcrumb>(minOf(current.size + 1, DiagnosticPrivacy.MAX_EVENTS))
            val first = if (current.size >= DiagnosticPrivacy.MAX_EVENTS) 1 else 0
            for (i in first until current.size) retained.add(current[i])
            retained.add(event.copy(sequence = next))
            // The returned List is unmodifiable even from Java or a mutable cast.
            val updated = java.util.Collections.unmodifiableList(retained)
            if (state.compareAndSet(current, updated)) return
        }
    }

    fun snapshot(): List<Breadcrumb> = state.get()
}

/** Bounded typed ring, optionally checkpointed locally by the journal worker. */
internal object DiagnosticRuntime {
    private val installed = AtomicBoolean(false)
    private val recordingCrash = AtomicBoolean(false)
    private val recent = DiagnosticBreadcrumbRing()
    private val operationCounter = AtomicInteger()
    @Volatile private var journal: DiagnosticJournal? = null
    fun journalEnabled(enabled: Boolean) { journal?.setEnabled(enabled) }
    fun previousEvents(): List<Breadcrumb> = journal?.previousEvents().orEmpty()
    fun stage(event: DiagnosticEvent, stage: DiagnosticStage, outcome: DiagnosticOutcome,
              reason: DiagnosticReason? = null, capability: Boolean? = null) =
        record(Breadcrumb(event, System.currentTimeMillis(), stage = stage, outcome = outcome,
            reason = reason, capability = capability))
    fun handledUiFailure(resource: Int, step: DiagnosticStage = DiagnosticStage.RESULT) {
        val event = when(resource) {
            R.string.ui_export_error -> DiagnosticEvent.UI_EXPORT_FAILURE
            R.string.ui_quick_error -> DiagnosticEvent.UI_QUICK_FAILURE
            R.string.ui_call_unavailable -> DiagnosticEvent.UI_CALL_UNAVAILABLE
            else -> return
        }
        stage(event, step, DiagnosticOutcome.FAILED)
    }
    fun event(event: DiagnosticEvent) = record(Breadcrumb(event, System.currentTimeMillis()))
    fun operation(event: DiagnosticEvent, source: DiagnosticSource? = null): DiagnosticOperation =
        DiagnosticOperation(event, operationCounter.updateAndGet { if (it == Int.MAX_VALUE) 1 else it + 1 },
            source, SystemClock.elapsedRealtime())
    internal fun record(event: Breadcrumb) {
        recent.record(event)
        runCatching { journal?.changed() }
    }
    fun breadcrumbs(): List<Breadcrumb> = recent.snapshot()

    fun install(app: Application) {
        if (!installed.compareAndSet(false, true)) return
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        // Never replace Android's termination path with a handler that could swallow a fatal error.
        if (previous != null) Thread.setDefaultUncaughtExceptionHandler { thread, failure ->
            try {
                if (recordingCrash.compareAndSet(false, true)) {
                    runCatching {
                        if (DiagnosticPreferences(app).crashEnabled) {
                            event(DiagnosticEvent.CRASH)
                            val record = CrashRecord(UUID.randomUUID().toString(), System.currentTimeMillis(),
                                thread === Looper.getMainLooper().thread,
                                DiagnosticPrivacy.failureChain(failure), breadcrumbs())
                            DiagnosticCrashStore.write(app, record)
                        }
                    }
                }
            } finally {
                previous.uncaughtException(thread, failure)
            }
        }
        event(DiagnosticEvent.APP_START)
        journal = DiagnosticJournal(app, ::breadcrumbs).also { it.initialize() }
        app.registerActivityLifecycleCallbacks(ForegroundDiagnostics(app))
        Thread({
            runCatching { DiagnosticExports.clean(app) }
            runCatching {
                if (DiagnosticPreferences(app).crashEnabled) DiagnosticCrashStore.read(app)
                else DiagnosticCrashStore.discard(app)
            }
        }, "darkline-diagnostic-cleanup").apply { isDaemon = true }.start()
    }
}

private class ForegroundDiagnostics(private val app: Application) :
    Application.ActivityLifecycleCallbacks, SensorEventListener {
    private val handler = Handler(Looper.getMainLooper())
    private val sensors = app.getSystemService(SensorManager::class.java)
    private val detector = ShakeDetector()
    private var home: Activity? = null
    private var registered = false
    private var promptShown = false
    private var prompt: AlertDialog? = null

    private val capabilityWorker = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
        Thread(task, "darkline-diagnostic-capabilities").apply { isDaemon = true }
    }
    private var previousCapabilities = emptyMap<DiagnosticEvent, Boolean>()
    private fun capabilitySnapshot() {
        capabilityWorker.execute {
            runCatching {
                val roles = app.getSystemService(RoleManager::class.java)
                val notices = app.getSystemService(NotificationManager::class.java)
                val values = mutableMapOf<DiagnosticEvent, Boolean>()
                fun value(event: DiagnosticEvent, test: () -> Boolean?) {
                    runCatching(test).getOrNull()?.let { values[event] = it }
                }
                value(DiagnosticEvent.ROLE_DIALER) { roles?.isRoleHeld(RoleManager.ROLE_DIALER) }
                value(DiagnosticEvent.ROLE_SCREENING) { roles?.isRoleHeld(RoleManager.ROLE_CALL_SCREENING) }
                value(DiagnosticEvent.PERMISSION_NOTIFICATION) { notices?.areNotificationsEnabled() }
                if (Build.VERSION.SDK_INT >= 34) value(DiagnosticEvent.PERMISSION_FULL_SCREEN) { notices?.canUseFullScreenIntent() }
                for ((event, permission) in listOf(
                    DiagnosticEvent.PERMISSION_CALL_PHONE to Manifest.permission.CALL_PHONE,
                    DiagnosticEvent.PERMISSION_PHONE_STATE to Manifest.permission.READ_PHONE_STATE,
                    DiagnosticEvent.PERMISSION_CALL_LOG to Manifest.permission.READ_CALL_LOG,
                    DiagnosticEvent.PERMISSION_READ_CONTACTS to Manifest.permission.READ_CONTACTS,
                    DiagnosticEvent.PERMISSION_WRITE_CONTACTS to Manifest.permission.WRITE_CONTACTS,
                    DiagnosticEvent.PERMISSION_MICROPHONE to Manifest.permission.RECORD_AUDIO,
                    DiagnosticEvent.PERMISSION_CAMERA to Manifest.permission.CAMERA
                )) value(event) { app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED }
                for ((event, allowed) in values) if (previousCapabilities[event] != allowed) {
                    DiagnosticRuntime.stage(event, DiagnosticStage.SNAPSHOT, DiagnosticOutcome.OK, capability = allowed)
                }
                previousCapabilities = previousCapabilities + values
            }
        }
    }
    private fun lifecycle(activity: Activity, stage: DiagnosticStage) {
        val event = when (activity.javaClass.name) {
            "com.darkline.phone.ui.MainActivity" -> DiagnosticEvent.HOME_LIFECYCLE
            "com.darkline.phone.telecom.InCallActivity" -> DiagnosticEvent.CALL_UI_LIFECYCLE
            "com.darkline.phone.update.UpdateActivity" -> DiagnosticEvent.UPDATE_UI_LIFECYCLE
            "com.darkline.phone.diagnostics.DiagnosticsActivity" -> DiagnosticEvent.REPORT_LIFECYCLE
            else -> return
        }
        DiagnosticRuntime.stage(event, stage, DiagnosticOutcome.OK)
    }
    override fun onActivityResumed(activity: Activity) {
        lifecycle(activity, DiagnosticStage.RESUME)
        capabilitySnapshot()
        val kind = when (activity.javaClass.name) {
            "com.darkline.phone.ui.MainActivity" -> DiagnosticEvent.HOME
            "com.darkline.phone.telecom.InCallActivity" -> DiagnosticEvent.CARRIER_CALL_UI
            "com.darkline.phone.update.UpdateActivity" -> DiagnosticEvent.UPDATE_UI
            else -> null
        }
        kind?.let { DiagnosticRuntime.event(it) }
        if (kind != DiagnosticEvent.HOME) return
        home = activity
        detector.reset()
        if (DiagnosticPreferences(app).shakeEnabled) {
            registered = runCatching {
                val sensor = sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return@runCatching false
                sensors?.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI) == true
            }.getOrDefault(false)
        }
        if (!promptShown && DiagnosticPreferences(app).crashEnabled) {
            Thread({
                val crash = runCatching { DiagnosticCrashStore.read(app) }.getOrNull() ?: return@Thread
                // UI callbacks only when MainActivity is genuinely visible and unlocked.
                val check = object : Runnable {
                    var attempts = 0
                    override fun run() {
                        if (home !== activity || promptShown || !DiagnosticPreferences(app).crashEnabled) return
                        if (!safeToInterrupt(activity)) {
                            if (++attempts < 5) handler.postDelayed(this, 400)
                            return
                        }
                        showCrashPrompt(activity, crash)
                    }
                }
                handler.postDelayed(check, 350)
            }, "darkline-crash-prompt").apply { isDaemon = true }.start()
        }
    }

    private fun showCrashPrompt(activity: Activity, crash: CrashRecord) {
        runCatching {
            prompt = AlertDialog.Builder(activity)
                .setTitle(R.string.diagnostics_crash_title)
                .setMessage(R.string.diagnostics_crash_message)
                .setPositiveButton(R.string.diagnostics_review) { _, _ ->
                    DiagnosticsActivity.open(activity, ReportOrigin.CRASH)
                }
                .setNegativeButton(R.string.diagnostics_discard) { _, _ -> discardOffMain(crash.id) }
                .setOnCancelListener { discardOffMain(crash.id) }
                .show()
            promptShown = true
            detector.reset()
        }
    }

    private fun discardOffMain(id: String) {
        Thread({ runCatching { DiagnosticCrashStore.discard(app, id) } },
            "darkline-diagnostic-discard").apply { isDaemon = true }.start()
    }

    /** No interruption during calls, lock screen, dialogs, or background activity. */
    @SuppressLint("MissingPermission")
    private fun safeToInterrupt(activity: Activity): Boolean {
        if (home !== activity || activity.isDestroyed || activity.isFinishing || !activity.hasWindowFocus()) return false
        if (prompt?.isShowing == true) return false
        if (com.darkline.phone.telecom.Session.stream.value.calls.any { it.state != android.telecom.Call.STATE_DISCONNECTED }) return false
        if (runCatching { app.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != false }.getOrDefault(true)) return false
        if (!app.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) return true
        if (app.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return false
        return runCatching { app.getSystemService(TelecomManager::class.java)?.isInCall == false }.getOrDefault(false)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val activity = home ?: return
        if (!registered || event.sensor.type != Sensor.TYPE_ACCELEROMETER || event.values.size < 3 ||
            activity.isFinishing || !activity.hasWindowFocus() || prompt?.isShowing == true) {
            detector.reset()
            return
        }
        val (x, y, z) = event.values
        val g = sqrt(x * x + y * y + z * z) / SensorManager.GRAVITY_EARTH
        if (detector.accept(g, SystemClock.elapsedRealtime()) && DiagnosticPreferences(app).shakeEnabled &&
            safeToInterrupt(activity)) DiagnosticsActivity.open(activity, ReportOrigin.SHAKE)
    }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    override fun onActivityPaused(activity: Activity) {
        lifecycle(activity, DiagnosticStage.PAUSE)
        if (home !== activity) return
        home = null
        detector.reset()
        if (registered) runCatching { sensors?.unregisterListener(this) }
        registered = false
        runCatching { prompt?.dismiss() }
        prompt = null
    }
    override fun onActivityDestroyed(activity: Activity) { lifecycle(activity, DiagnosticStage.DESTROY); if (home === activity) onActivityPaused(activity) }
    override fun onActivityCreated(activity: Activity, state: Bundle?) = lifecycle(activity, DiagnosticStage.CREATE)
    override fun onActivityStarted(activity: Activity) = lifecycle(activity, DiagnosticStage.START)
    override fun onActivityStopped(activity: Activity) = lifecycle(activity, DiagnosticStage.STOP)
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
}

/** Only safe device facts and booleans. No subscriber info, account handles, or IDs. */
internal object DiagnosticsCollector {
    private val permissionMap = mapOf(
        "call_phone" to Manifest.permission.CALL_PHONE,
        "phone_state" to Manifest.permission.READ_PHONE_STATE,
        "call_log" to Manifest.permission.READ_CALL_LOG,
        "contacts" to Manifest.permission.READ_CONTACTS,
        "camera" to Manifest.permission.CAMERA,
        "record_audio" to Manifest.permission.RECORD_AUDIO,
    )
    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun collect(context: Context, origin: ReportOrigin, crash: CrashRecord?): JSONObject {
        fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        fun availableRole(role: String): Any = runCatching {
            context.getSystemService(RoleManager::class.java)?.isRoleHeld(role)
        }.getOrNull() ?: JSONObject.NULL
        val permissions = JSONObject().also { obj -> permissionMap.forEach { (key, permission) -> obj.put(key, granted(permission)) } }
        if (Build.VERSION.SDK_INT >= 33) permissions.put("post_notifications", granted(Manifest.permission.POST_NOTIFICATIONS))
        val phoneState = granted(Manifest.permission.READ_PHONE_STATE)
        val simCount = if (phoneState) runCatching {
            context.getSystemService(SubscriptionManager::class.java)?.activeSubscriptionInfoCount?.coerceIn(0, 16)
        }.getOrNull() else null
        val modemCount = if (phoneState) runCatching {
            context.getSystemService(TelephonyManager::class.java)?.let {
                if (Build.VERSION.SDK_INT >= 30) it.activeModemCount else it.phoneCount
            }?.coerceIn(0, 16)
        }.getOrNull() else null
        val configuration = context.resources.configuration
        val hardware = JSONObject()
            .put("manufacturer", DiagnosticPrivacy.hardware(Build.MANUFACTURER))
            .put("model", DiagnosticPrivacy.hardware(Build.MODEL))
            .put("android_release", DiagnosticPrivacy.hardware(Build.VERSION.RELEASE))
            .put("sdk_int", Build.VERSION.SDK_INT)
            .put("supported_abis", JSONArray(Build.SUPPORTED_ABIS.filter { it in DiagnosticPrivacy.abis }.distinct()))
            .put("screen_width_dp", configuration.screenWidthDp.coerceIn(0, 12000))
             .put("screen_height_dp", configuration.screenHeightDp.coerceIn(0, 12000))
            .put("font_scale_percent", (configuration.fontScale * 100).toInt().coerceIn(50, 500))
            .put("accelerometer", hasAccelerometer(context))
        val telephony = JSONObject()
            .put("hardware", context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY))
            .put("active_subscriptions_count", simCount ?: JSONObject.NULL)
            .put("modem_count", modemCount ?: JSONObject.NULL)
            .put("dialer_role", availableRole(RoleManager.ROLE_DIALER))
            .put("screening_role", availableRole(RoleManager.ROLE_CALL_SCREENING))
        val notices = context.getSystemService(NotificationManager::class.java)
        val notifications = JSONObject().put("enabled", notices?.areNotificationsEnabled() ?: JSONObject.NULL)
        if (Build.VERSION.SDK_INT >= 34) notifications.put("full_screen_allowed", notices?.canUseFullScreenIntent() ?: JSONObject.NULL)
        return DiagnosticPrivacy.boundedReport(JSONObject().put("schema", "darkline-diagnostics-v1")
            .put("report_id", UUID.randomUUID().toString())
            .put("time_unix_ms", System.currentTimeMillis())
            .put("origin", origin.name)
            .put("app", JSONObject().put("version_name", DiagnosticPrivacy.hardware(BuildConfig.VERSION_NAME))
                .put("version_code", BuildConfig.VERSION_CODE))
            .put("device", hardware).put("permissions", permissions).put("telephony", telephony)
            .put("notifications", notifications)
            .put("capabilities", capabilities(context))
            .put("events", DiagnosticPrivacy.eventArray(DiagnosticRuntime.breadcrumbs()))
            .apply {
                if (crash != null) put("crash", DiagnosticPrivacy.crashJson(crash))
                else if (DiagnosticPreferences(context).crashEnabled) {
                    val previous = DiagnosticRuntime.previousEvents()
                    if (previous.isNotEmpty()) put("previous_session_events", DiagnosticPrivacy.eventArray(previous, DiagnosticPrivacy.MAX_CRASH_EVENTS))
                }
            })
    }

    fun minimal(origin: ReportOrigin, crash: CrashRecord?): JSONObject = DiagnosticPrivacy.boundedReport(JSONObject()
        .put("schema", "darkline-diagnostics-v1")
        .put("report_id", UUID.randomUUID().toString())
        .put("time_unix_ms", System.currentTimeMillis())
        .put("origin", origin.name)
        .put("collection_error", "device_facts_unavailable")
        .put("app", JSONObject().put("version_name", DiagnosticPrivacy.hardware(BuildConfig.VERSION_NAME))
            .put("version_code", BuildConfig.VERSION_CODE))
        .put("device", JSONObject().put("sdk_int", Build.VERSION.SDK_INT))
        .put("events", DiagnosticPrivacy.eventArray(DiagnosticRuntime.breadcrumbs()))
        .apply {
            if (crash != null) put("crash", DiagnosticPrivacy.crashJson(crash))
            else DiagnosticRuntime.previousEvents().takeIf { it.isNotEmpty() }?.let {
                put("previous_session_events", DiagnosticPrivacy.eventArray(it, DiagnosticPrivacy.MAX_CRASH_EVENTS))
            }
        })

    /** Coarse capability and mode snapshot; never device names, addresses, session ids
     * or media/contacts. Null means the OS couldn't provide a value. */
    private fun capabilities(context: Context): JSONObject {
        fun <T> safe(block: () -> T?): Any = runCatching(block).getOrNull() ?: JSONObject.NULL
        return JSONObject()
            .put("microphone", context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE))
            .put("noise_suppressor", safe { NoiseSuppressor.isAvailable() })
            .put("proximity", safe { context.getSystemService(SensorManager::class.java)
                ?.getDefaultSensor(Sensor.TYPE_PROXIMITY) != null })
            .put("screen_interactive", safe { context.getSystemService(PowerManager::class.java)?.isInteractive })
            .put("device_locked", safe { context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked })
            .put("media_volume", safe {
                context.getSystemService(AudioManager::class.java)?.let {
                    if (it.isStreamMute(AudioManager.STREAM_MUSIC) ||
                        it.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) "MUTED" else "NONZERO"
                }
            })
            .put("audio_mode", safe {
                when (context.getSystemService(AudioManager::class.java)?.mode) {
                    AudioManager.MODE_NORMAL -> "NORMAL"
                    AudioManager.MODE_RINGTONE -> "RINGING"
                    AudioManager.MODE_IN_CALL -> "CALL"
                    AudioManager.MODE_IN_COMMUNICATION -> "COMMUNICATION"
                    null -> null
                    else -> "OTHER"
                }
            })
            .put("interruption_filter", safe {
                when (context.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter) {
                    NotificationManager.INTERRUPTION_FILTER_ALL -> "ALL"
                    NotificationManager.INTERRUPTION_FILTER_NONE -> "NONE"
                    NotificationManager.INTERRUPTION_FILTER_PRIORITY -> "PRIORITY"
                    NotificationManager.INTERRUPTION_FILTER_ALARMS -> "ALARMS"
                    null -> null
                    else -> "UNKNOWN"
                }
            })
    }

    fun hasAccelerometer(context: Context) = runCatching {
        context.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null
    }.getOrDefault(false)
}
