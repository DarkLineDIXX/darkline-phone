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

internal sealed interface BackgroundLabStatus {
    data class Counting(val dueElapsed: Long) : BackgroundLabStatus
    data object Ready : BackgroundLabStatus
    data object Unavailable : BackgroundLabStatus
}

/**
 * One explicit, bounded test in the current app process. An ordinary notification is only a
 * launcher for a synthetic screen. No AlarmManager, wake locks, service, Telecom command,
 * fullscreen alert, ringing audio, external intents, persistent fixture or phone data.
 *
 * Handler timing is best-effort during deep sleep; a callback delivered outside its fixed
 * elapsed-time open window is discarded rather than arriving much later as a surprise.
 * Every operation is on the main thread; a real call always closes and invalidates the offer.
 */
internal object DebugLabBackground {
    internal const val CHANNEL_ID = "darkline_debug_test_v1"
    internal const val NOTIFICATION_ID = 1954
    private const val ACTION_OPEN = "com.darkline.phone.debug.OPEN_TEST"
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableStatus = MutableStateFlow<BackgroundLabStatus?>(null)
    val status = mutableStatus.asStateFlow()

    private data class Request(
        val context: Context, val token: String, val fixture: BackgroundLabFixture,
        val window: BackgroundLabWindow,
    )
    private var active: Request? = null
    private var due: Runnable? = null
    private var expire: Runnable? = null
    private var watcher: Job? = null

    fun available(context: Context): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        nm.areNotificationsEnabled() &&
            nm.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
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
        val window = BackgroundLabWindow.create(SystemClock.elapsedRealtime(), delaySeconds) ?: return false
        if (realCallOrUnknown(app) || !available(app)) {
            mutableStatus.value = BackgroundLabStatus.Unavailable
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
                if ((current.calls.isNotEmpty() || current.availability != CallAvailability.Ready) && active === req) cancel()
            }
        }
        if (active !== req) { watcher?.cancel(); watcher = null; return false }
        due = Runnable { makeReady(req) }.also { handler.postDelayed(it, delaySeconds * 1_000L) }
        trace.mark(DiagnosticStage.START, DiagnosticOutcome.OK)
        return true
    }

    @SuppressLint("MissingPermission") // available() validates the runtime notification grant
    private fun makeReady(req: Request) {
        if (active !== req) return
        Session.refreshIfBound(req.context)
        if (active !== req) return
        val now = SystemClock.elapsedRealtime()
        if (req.window.expired(now) || realCallOrUnknown(req.context)) { cancel(); return }
        if (!req.window.ready(now)) {
            due = Runnable { makeReady(req) }.also { handler.postDelayed(it, (req.window.due - now).coerceAtLeast(1L)) }
            return
        }
        if (!available(req.context)) { cancel(); mutableStatus.value = BackgroundLabStatus.Unavailable; return }
        val posted = runCatching {
            val c = req.context
            val nm = requireNotNull(c.getSystemService(NotificationManager::class.java))
            val channel = NotificationChannel(CHANNEL_ID, c.getString(R.string.lab_test_channel),
                NotificationManager.IMPORTANCE_LOW).apply {
                description = c.getString(R.string.lab_test_channel_description)
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
            if (!available(c)) false else {
                val uri = Uri.Builder().scheme("darkline-local").authority("debug-test").appendPath(req.token).build()
                val open = PendingIntent.getActivity(c, 0,
                    Intent(c, DebugLabNotificationActivity::class.java).setAction(ACTION_OPEN).setData(uri),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
                val notice = Notification.Builder(c, CHANNEL_ID)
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
                true
            }
        }.getOrDefault(false)
        DiagnosticRuntime.operation(DiagnosticEvent.DEBUG_TIMER).mark(DiagnosticStage.POST,
            if (posted) DiagnosticOutcome.OK else DiagnosticOutcome.FAILED, if (posted) null else DiagnosticReason.START_FAILED)
        if (!posted) { cancel(); mutableStatus.value = BackgroundLabStatus.Unavailable; return }
        mutableStatus.value = BackgroundLabStatus.Ready
        expire = Runnable { if (active === req) cancel() }.also {
            handler.postDelayed(it, (req.window.expires - SystemClock.elapsedRealtime()).coerceAtLeast(1L))
        }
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
        if (token != req.token || mutableStatus.value != BackgroundLabStatus.Ready) return null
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
