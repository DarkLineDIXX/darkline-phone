// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.debug

import com.darkline.phone.diagnostics.DiagnosticRuntime
import com.darkline.phone.diagnostics.DiagnosticEvent
import com.darkline.phone.diagnostics.DiagnosticStage
import com.darkline.phone.diagnostics.DiagnosticOutcome
import com.darkline.phone.diagnostics.DiagnosticReason

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.telecom.TelecomManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.darkline.phone.R
import com.darkline.phone.media.DarkLinePhoneTheme
import com.darkline.phone.media.IncomingVideoPreviewBackdrop
import com.darkline.phone.telecom.Session
import com.darkline.phone.telecom.CallAvailability
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import java.util.UUID

/** A test fixture is not persistent, not part of the notification payload, and never submitted to Telecom. */
internal data class BackgroundLabFixture(
    val scenario: DebugScenario,
    val contact: DebugContact,
    val useVideo: Boolean,
    val soundEnabled: Boolean = true,
    val vibrationEnabled: Boolean = true,
)

internal data class BackgroundLabWindow(val due: Long, val expires: Long) {
    fun ready(now: Long): Boolean = now >= due && now < expires
    fun expired(now: Long): Boolean = now >= expires
    companion object {
        const val OPEN_WINDOW_MS = 60_000L
        fun create(now: Long, delaySeconds: Int): BackgroundLabWindow? {
            if (delaySeconds !in 0..300 || now < 0 || now > Long.MAX_VALUE - 360_000L) return null
            val due = now + delaySeconds * 1_000L
            return BackgroundLabWindow(due, due + OPEN_WINDOW_MS)
        }
    }
}

internal enum class BackgroundLabFailure {
    PHONE_UNAVAILABLE, NOTIFICATIONS_DISABLED, POST_FAILED, EXPIRED, INVALID_DELAY
}
internal sealed interface BackgroundLabStatus {
    data class Counting(val dueElapsed: Long) : BackgroundLabStatus
    data class Ready(val posted: Boolean, val highImportance: Boolean = false, val dndActive: Boolean? = null) : BackgroundLabStatus
    data class Unavailable(val reason: BackgroundLabFailure) : BackgroundLabStatus
}

/** Immutable Android channel settings require separate test-only channels for each alert choice. */
internal object BackgroundLabChannelPolicy {
    fun id(sound: Boolean, vibration: Boolean): String = when {
        sound && vibration -> "darkline_debug_test_v2_sound_vibration"
        sound -> "darkline_debug_test_v2_sound"
        vibration -> "darkline_debug_test_v2_vibration"
        else -> "darkline_debug_test_v2_silent"
    }
}

/**
 * One explicit, bounded test in the current app process. An ordinary notification is only a
 * launcher for a synthetic screen. No AlarmManager, wake locks, service, Telecom command,
 * fullscreen alert, call-style ringtone, external intents, persistent fixture or phone data.
 * Android's ordinary notification channel may play a short notification sound/vibration;
 * the app does not bypass DND or manufacture a real call.
 *
 * Handler timing is best-effort during deep sleep; a callback delivered outside its fixed
 * elapsed-time open window is discarded rather than arriving much later as a surprise.
 * Every operation is on the main thread; a real call always closes and invalidates the offer.
 */
internal object DebugLabBackground {
    internal val CHANNEL_ID = BackgroundLabChannelPolicy.id(sound = true, vibration = true)
    internal const val NOTIFICATION_ID = 1954
    private const val ACTION_OPEN = "com.darkline.phone.debug.OPEN_TEST"
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableStatus = MutableStateFlow<BackgroundLabStatus?>(null)
    val status = mutableStatus.asStateFlow()

    private data class Request(
        val context: Context, val token: String, val fixture: BackgroundLabFixture,
        val window: BackgroundLabWindow,
        var leftForeground: Boolean = false,
    )
    private var active: Request? = null
    private var due: Runnable? = null
    private var expire: Runnable? = null
    private var watcher: Job? = null

    fun available(context: Context, sound: Boolean = true, vibration: Boolean = true): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        nm.areNotificationsEnabled() &&
            nm.getNotificationChannel(BackgroundLabChannelPolicy.id(sound, vibration))?.importance != NotificationManager.IMPORTANCE_NONE
    }.getOrDefault(false)

    /** Never assume a call is absent on a device that cannot confirm phone state. */
    @SuppressLint("MissingPermission") // the exact runtime grant is checked before reading Telecom state
    private fun realCallOrUnknown(context: Context): Boolean {
        if (Session.stream.value.calls.isNotEmpty() || Session.stream.value.availability != CallAvailability.Ready) return true
        if (context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return true
        return runCatching { context.getSystemService(TelecomManager::class.java)?.isInCall != false }
            .getOrDefault(true)
    }

    fun start(context: Context, fixture: BackgroundLabFixture, delaySeconds: Int): Boolean {
        check(Looper.myLooper() === Looper.getMainLooper())
        cancel()
        val app = context.applicationContext
        runCatching { app.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
        Session.refreshIfBound(app)
        val trace = DiagnosticRuntime.operation(DiagnosticEvent.DEBUG_TIMER)
        trace.mark(DiagnosticStage.REQUEST, DiagnosticOutcome.BEGIN)
        val window = BackgroundLabWindow.create(SystemClock.elapsedRealtime(), delaySeconds)
        if (window == null) { fail(BackgroundLabFailure.INVALID_DELAY); return false }
        val phoneUnavailable = realCallOrUnknown(app)
        if (phoneUnavailable || !available(app, fixture.soundEnabled, fixture.vibrationEnabled)) {
            fail(if (phoneUnavailable) BackgroundLabFailure.PHONE_UNAVAILABLE else BackgroundLabFailure.NOTIFICATIONS_DISABLED)
            trace.mark(DiagnosticStage.START, DiagnosticOutcome.BLOCKED, DiagnosticReason.NOT_AVAILABLE)
            return false
        }
        val req = Request(app, UUID.randomUUID().toString(), fixture.copy(contact = fixture.contact.bounded()), window)
        active = req
        mutableStatus.value = BackgroundLabStatus.Counting(window.due)
        // Use a process-scoped collector only while a test is pending. It reads a boolean signal,
        // never a caller identifier, and it is cancelled when the notification expires/opens.
        watcher = scope.launch {
            Session.stream.collect { current ->
                if ((current.calls.isNotEmpty() || current.availability != CallAvailability.Ready) && active === req)
                    fail(BackgroundLabFailure.PHONE_UNAVAILABLE)
            }
        }
        if (active !== req) { watcher?.cancel(); watcher = null; return false }
        due = Runnable { makeReady(req) }.also { handler.postDelayed(it, delaySeconds * 1_000L) }
        trace.mark(DiagnosticStage.START, DiagnosticOutcome.OK)
        return true
    }

    /** Called by the original lab's pause before it leaves the foreground. */
    fun markBackgrounded() {
        check(Looper.myLooper() === Looper.getMainLooper())
        val req = active ?: return
        req.leftForeground = true
        val ready = mutableStatus.value as? BackgroundLabStatus.Ready
        if (ready != null && !ready.posted) makeReady(req)
    }

    @SuppressLint("MissingPermission") // available() validates the runtime notification grant
    private fun makeReady(req: Request) {
        if (active !== req) return
        Session.refreshIfBound(req.context)
        if (active !== req) return
        val now = SystemClock.elapsedRealtime()
        if (req.window.expired(now)) { fail(BackgroundLabFailure.EXPIRED); return }
        if (realCallOrUnknown(req.context)) { fail(BackgroundLabFailure.PHONE_UNAVAILABLE); return }
        if (!req.window.ready(now)) {
            due = Runnable { makeReady(req) }.also { handler.postDelayed(it, (req.window.due - now).coerceAtLeast(1L)) }
            return
        }
        // Foreground already has the real synthetic view and its own bounded alert; do not
        // double-ring a foreground test. If it leaves before consumption, markBackgrounded posts.
        if (!req.leftForeground) {
            mutableStatus.value = BackgroundLabStatus.Ready(posted = false)
            scheduleExpiry(req)
            return
        }
        if (mutableStatus.value.let { it is BackgroundLabStatus.Ready && it.posted }) return
        val sound = req.fixture.soundEnabled
        val vibration = req.fixture.vibrationEnabled
        if (!available(req.context, sound, vibration)) { fail(BackgroundLabFailure.NOTIFICATIONS_DISABLED); return }
        val posted = runCatching {
            val c = req.context
            val nm = requireNotNull(c.getSystemService(NotificationManager::class.java))
            val channelId = BackgroundLabChannelPolicy.id(sound, vibration)
            val suffix = c.getString(when {
                sound && vibration -> R.string.lab_test_channel_sound_vibration
                sound -> R.string.lab_test_channel_sound
                vibration -> R.string.lab_test_channel_vibration
                else -> R.string.lab_test_channel_silent
            })
            val channel = NotificationChannel(channelId, c.getString(R.string.lab_test_channel) + " · " + suffix,
                NotificationManager.IMPORTANCE_HIGH).apply {
                description = c.getString(R.string.lab_test_channel_description)
                setSound(if (sound) RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION) else null,
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build())
                enableVibration(vibration)
                enableLights(false)
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
            if (!available(c, sound, vibration)) null else {
                val actualChannel = requireNotNull(nm.getNotificationChannel(channelId))
                val uri = Uri.Builder().scheme("darkline-local").authority("debug-test").appendPath(req.token).build()
                val open = PendingIntent.getActivity(c, 0,
                    Intent(c, DebugLabNotificationActivity::class.java).setAction(ACTION_OPEN).setData(uri),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
                val notice = Notification.Builder(c, channelId)
                    .setSmallIcon(android.R.drawable.ic_menu_info_details)
                    .setContentTitle(c.getString(R.string.lab_test_notification_title))
                    .setContentText(c.getString(R.string.lab_test_notification_text))
                    .setCategory(Notification.CATEGORY_STATUS)
                    .setContentIntent(open)
                    .setLocalOnly(true)
                    .setAutoCancel(true)
                    .setOnlyAlertOnce(true)
                    .setVisibility(Notification.VISIBILITY_PRIVATE)
                    .setTimeoutAfter((req.window.expires - now).coerceAtLeast(1L))
                    .build()
                nm.notify(NOTIFICATION_ID, notice)
                BackgroundLabStatus.Ready(posted = true,
                    highImportance = actualChannel.importance >= NotificationManager.IMPORTANCE_HIGH,
                    dndActive = runCatching { nm.currentInterruptionFilter }
                        .getOrNull()?.takeUnless { it == NotificationManager.INTERRUPTION_FILTER_UNKNOWN }
                        ?.let { it != NotificationManager.INTERRUPTION_FILTER_ALL })
            }
        }.getOrNull()
        DiagnosticRuntime.operation(DiagnosticEvent.DEBUG_TIMER).mark(DiagnosticStage.POST,
            if (posted != null) DiagnosticOutcome.OK else DiagnosticOutcome.FAILED, if (posted != null) null else DiagnosticReason.START_FAILED)
        if (posted == null) {
            fail(if (available(req.context, sound, vibration)) BackgroundLabFailure.POST_FAILED
                else BackgroundLabFailure.NOTIFICATIONS_DISABLED)
            return
        }
        mutableStatus.value = posted
        scheduleExpiry(req)
    }

    private fun scheduleExpiry(req: Request) {
        expire?.let(handler::removeCallbacks)
        expire = Runnable { if (active === req) fail(BackgroundLabFailure.EXPIRED) }.also {
            handler.postDelayed(it, (req.window.expires - SystemClock.elapsedRealtime()).coerceAtLeast(1L))
        }
    }

    private fun fail(reason: BackgroundLabFailure) {
        cancel()
        mutableStatus.value = BackgroundLabStatus.Unavailable(reason)
    }

    /** Explicit local open button. */
    fun takeReady(): BackgroundLabFixture? = take(active?.token)

    /** The immutable intent grants only one memory-backed test launch; no external or stale launch. */
    fun takeIntent(intent: Intent): BackgroundLabFixture? {
        if (intent.action != ACTION_OPEN) return null
        val uri = intent.data?.takeIf { it.scheme == "darkline-local" && it.authority == "debug-test" &&
            it.pathSegments.size == 1 } ?: return null
        return take(uri.lastPathSegment)
    }

    private fun take(token: String?): BackgroundLabFixture? {
        check(Looper.myLooper() === Looper.getMainLooper())
        val req = active ?: return null
        if (token != req.token || mutableStatus.value !is BackgroundLabStatus.Ready) return null
        Session.refreshIfBound(req.context)
        if (active !== req) return null
        if (!req.window.ready(SystemClock.elapsedRealtime()) || realCallOrUnknown(req.context)) {
            cancel(); return null
        }
        val fixture = req.fixture
        cancel()
        return fixture
    }

    fun cancel() {
        check(Looper.myLooper() === Looper.getMainLooper())
        val req = active
        active = null
        due?.let(handler::removeCallbacks); due = null
        expire?.let(handler::removeCallbacks); expire = null
        watcher?.cancel(); watcher = null
        runCatching { req?.context?.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
        mutableStatus.value = null
    }
}

/**
 * Explicit notification tap opens a normal, non-exported app Activity, never an in-call or
 * locked-screen surface. Android may require unlock. The one-time fixture vanishes on process
 * death, rotation or leave; a real call invalidates it independently of navigation.
 */
class DebugLabNotificationActivity : ComponentActivity() {
    private fun isLocked() = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != false
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val fixture = if (savedInstanceState == null && !isLocked()) DebugLabBackground.takeIntent(intent) else null
        if (fixture == null) { finish(); return }
        setContent { DarkLinePhoneTheme {
            DebugLabScreen(onBack = { finish() }, initialFixture = fixture,
                videoPreview = { modifier -> IncomingVideoPreviewBackdrop(modifier) })
        } }
    }
    override fun onResume() {
        super.onResume()
        if (isLocked() || Session.stream.value.calls.isNotEmpty()) finish()
    }
    override fun onStop() { super.onStop(); finish() }
}
