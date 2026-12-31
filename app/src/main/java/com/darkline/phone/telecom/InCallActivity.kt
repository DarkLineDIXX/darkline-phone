// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.telecom.Call
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.darkline.phone.media.DarkLinePhoneTheme
import com.darkline.phone.media.IncomingVideoBackdrop
import com.darkline.phone.media.IncomingPhotoBackdrop
import com.darkline.phone.quickreply.QuickReplyStore
import com.darkline.phone.quickreply.ReplyChoice
import com.darkline.phone.ui.MainActivity
import com.darkline.phone.diagnostics.DiagnosticEvent as DE
import com.darkline.phone.diagnostics.DiagnosticStage as DS
import com.darkline.phone.diagnostics.DiagnosticOutcome as DO
import com.darkline.phone.diagnostics.DiagnosticReason as DR
import com.darkline.phone.diagnostics.DiagnosticRuntime
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

class InCallActivity : ComponentActivity() {
    private var keypad by mutableStateOf(false)
    private var locked by mutableStateOf(true)
    private var observedLock: Boolean? = null
    private var requestedCallId by mutableStateOf<String?>(null)
    private var quickReplyRequest by mutableStateOf<String?>(null)
    private val surfaceToken = Any()
    private var resumed = false
    private var registered = false
    private val touchGate = ProximityTouchGate()
    private var lastAcceptedTouch: MotionEvent? = null
    private val lockEvents = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            refreshWindowPrivacy(intent.action == Intent.ACTION_SCREEN_OFF)
            syncCallWindow(Session.stream.value)
            if (intent.action != Intent.ACTION_SCREEN_OFF) Session.refreshIfBound(this@InCallActivity)
        }
    }

    private fun secureScreen(): Boolean = runCatching {
        val keyguard = getSystemService(KeyguardManager::class.java) ?: return@runCatching true
        keyguard.isKeyguardLocked || keyguard.isDeviceLocked ||
            getSystemService(PowerManager::class.java)?.isInteractive != true
    }.getOrDefault(true)

    private fun refreshWindowPrivacy(forceLocked: Boolean = false) {
        val privateScreen = forceLocked || secureScreen()
        if (privateScreen || !CallPrivacy.allowUnlockedCallScreenshots(this))
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (privateScreen && !locked) cancelTouchStream()
        locked = privateScreen
        if (observedLock != privateScreen) {
            observedLock = privateScreen
            DiagnosticRuntime.operation(DE.CARRIER_CALL_UI).mark(DS.SNAPSHOT, DO.OK,
                reason = if (privateScreen) DR.LOCKED else null, capability = !privateScreen)
        }
    }

    /** Keep framework window state synchronized even while Compose is paused by sleep/keyguard.
     * Stale or recovering intents cannot claim a different live call. Active calls may occlude
     * keyguard but never force wake or dismiss it. */
    private fun syncCallWindow(snapshot: LiveSnapshot) {
        val show = CallSurfacePolicy.mayShow(snapshot,requestedCallId)
        setShowWhenLocked(show)
        setTurnScreenOn(show && snapshot.calls.any { it.state == Call.STATE_RINGING })
        if (resumed && show && runCatching {
                getSystemService(PowerManager::class.java)?.isInteractive == true
            }.getOrDefault(false)) {
            Session.surfaceRestore.foreground(surfaceToken,snapshot.calls.map { it.id }.toSet())
        }
        if (snapshot.availability == CallAvailability.Ready && quickReplyRequest != null &&
            CallSurfacePolicy.requestedReply(snapshot,quickReplyRequest) == null) quickReplyRequest = null
    }

    private fun clearTouch() { lastAcceptedTouch?.recycle(); lastAcceptedTouch = null }

    private fun cancelTouchStream() {
        if (touchGate.invalidate()) dispatchCancel()
        clearTouch()
    }

    private fun dispatchCancel() {
        val previous = lastAcceptedTouch ?: return
        val cancel = MotionEvent.obtain(previous)
        try { cancel.action = MotionEvent.ACTION_CANCEL; super.dispatchTouchEvent(cancel) }
        finally { cancel.recycle() }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val blocked = Session.proximityProtected.value ||
            (event.flags and (MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED)) != 0
        val down = event.actionMasked == MotionEvent.ACTION_DOWN
        val terminal = event.actionMasked in setOf(MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL)
        val decision = touchGate.event(down, terminal, blocked)
        if (decision == ProximityTouchGate.Result.CancelAndConsume) dispatchCancel()
        if (decision != ProximityTouchGate.Result.Forward) { clearTouch(); return true }
        clearTouch()
        // Retain only the last event during the accepted gesture, in memory, for ACTION_CANCEL.
        if (!terminal) lastAcceptedTouch = MotionEvent.obtain(event)
        return super.dispatchTouchEvent(event)
    }

    override fun onStart() {
        super.onStart()
        refreshWindowPrivacy()
        syncCallWindow(Session.stream.value)
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        registered = runCatching {
            ContextCompat.registerReceiver(this, lockEvents, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            true
        }.getOrDefault(false)
    }

    override fun onResume() {
        super.onResume()
        DiagnosticRuntime.operation(DE.CARRIER_CALL_UI).mark(DS.RESUME, DO.OK)
        resumed = true
        refreshWindowPrivacy()
        Session.refreshIfBound(this)
        syncCallWindow(Session.stream.value)
    }
    override fun onUserLeaveHint() {
        // A subsequent snapshot during the onPause race must not re-arm the minimized surface.
        resumed = false
        Session.surfaceRestore.leave(surfaceToken)
        super.onUserLeaveHint()
    }
    override fun onPause() {
        resumed = false
        if (isFinishing) Session.surfaceRestore.leave(surfaceToken)
        else Session.surfaceRestore.paused(surfaceToken,SystemClock.elapsedRealtime())
        cancelTouchStream()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        Session.stream.value.calls.forEach { Session.service?.endToneFor(it.id) }
        DiagnosticRuntime.operation(DE.CARRIER_CALL_UI).mark(DS.PAUSE, DO.OK, reason = DR.BACKGROUND)
        super.onPause()
    }
    override fun onStop() {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (isFinishing) Session.surfaceRestore.leave(surfaceToken)
        if (registered) { unregisterReceiver(lockEvents); registered = false }
        locked = true
        observedLock = null
        super.onStop()
    }

    private fun updateLaunch(intent: Intent) {
        requestedCallId = intent.getStringExtra("expectedCallId")
        quickReplyRequest = requestedCallId?.takeIf { intent.getBooleanExtra("openQuickReply",false) }
        // One-shot request only for the exact call ID; recreation/relaunch cannot implicitly retry.
        intent.removeExtra("openQuickReply")
        keypad = intent.getBooleanExtra("keypad", false)
        val snapshot = Session.stream.value
        val valid = requestedCallId == null || snapshot.calls.any { it.id == requestedCallId }
        DiagnosticRuntime.operation(DE.CARRIER_CALL_UI).mark(DS.SAFETY, if (valid) DO.OK else DO.BLOCKED,
            reason = if (valid) null else DR.STALE_TARGET, capability = valid)
        syncCallWindow(snapshot)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // No user input can actuate a hidden or unrelated call while a stale launch reconciles.
        updateLaunch(intent)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        lifecycleScope.launch {
            Session.stream.collect { syncCallWindow(it) }
        }
        lifecycleScope.launch {
            Session.proximityProtected.collect { near ->
                if (near) {
                    cancelTouchStream()
                    Session.stream.value.calls.forEach { Session.service?.endToneFor(it.id) }
                }
            }
        }
        setContent {
            DarkLinePhoneTheme {
                val session by Session.stream.collectAsState()
                val protection by Session.proximityProtected.collectAsState()
                val expected = requestedCallId
                val matched = expected == null || session.calls.any { it.id == expected }
                val show = CallSurfacePolicy.mayShow(session,expected)
                LaunchedEffect(show, locked) {
                    if (show) DiagnosticRuntime.operation(DE.CARRIER_CALL_UI).mark(DS.SNAPSHOT, DO.OK,
                        reason = if (locked) DR.LOCKED else null, capability = true)
                }
                LaunchedEffect(expected, session.availability, matched, session.calls.isEmpty()) {
                    if (expected != null) {
                        if (session.availability == CallAvailability.Ready) {
                            if (matched) requestedCallId = null else finish()
                        }
                    }
                }
                val ended = session.lastEnded
                LaunchedEffect(session.availability, session.calls.isEmpty(), ended, expected) {
                    if (expected == null && session.availability == CallAvailability.Ready && session.calls.isEmpty()) {
                        delay(if (ended == null) 650L else 4_000L)
                        val now = Session.stream.value
                        if (requestedCallId == null && now.availability == CallAvailability.Ready &&
                            now.calls.isEmpty() && now.lastEnded == ended) finish()
                    }
                }
                Surface(Modifier.fillMaxSize()) {
                    if (show) LiveCallScreen(session, keypad, locked, protection, { keypad = it },
                        validTarget = { id ->
                            val now = Session.stream.value
                            val request = requestedCallId
                            !Session.proximityProtected.value && (request == null || request == id) &&
                                now.availability == CallAvailability.Ready && now.calls.any { it.id == id }
                        }, unlockedNow = { !secureScreen() },
                        minimize = { Session.surfaceRestore.leave(surfaceToken); finish() },
                        initialReplyCallId = CallSurfacePolicy.requestedReply(session,quickReplyRequest),
                        onInitialReplyConsumed = { id -> if (quickReplyRequest == id) quickReplyRequest = null })
                    else PrismEndedScreen(if (matched) ended else null,
                        recovering = !matched || session.availability != CallAvailability.Ready,
                        onClose = { finish() })
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        cancelTouchStream()
        setIntent(intent)
        updateLaunch(intent)
        refreshWindowPrivacy()
        Session.refreshIfBound(this)
        syncCallWindow(Session.stream.value)
    }

    override fun onWindowFocusChanged(hasFocus:Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            refreshWindowPrivacy()
            syncCallWindow(Session.stream.value)
        }
    }

    companion object {
        fun intent(context: Context, keypad: Boolean) = Intent(context, InCallActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("keypad", keypad)
    }
}

/** All private lookups and operations have explicit bindings. The debug lab never inherits live callbacks. */
internal class CallScreenBindings(
    val action: (String, String) -> Unit,
    val digit: (String, Char) -> Unit,
    val route: (String) -> Unit,
    val addCall: () -> Unit,
    val callerCard: @Composable (LiveCall) -> Unit,
    val carrierVideo: @Composable (LiveCall) -> Unit,
    val incomingBackdrop: @Composable (LiveCall) -> Unit,
    val chooseLine: @Composable (LiveCall) -> Unit,
    val endTone: (String) -> Unit = {},
    val portrait: @Composable (LiveCall) -> Unit = {},
    val lockedName: (LiveCall) -> String? = { null },
    val quickReplies: (suspend (Boolean) -> List<ReplyChoice>)? = null,
    val reply: ((String, String, String) -> Unit)? = null,
    val minimize: (() -> Unit)? = null,
    val canActNow: (String) -> Boolean = { true },
    val unlockedNow: () -> Boolean = { true },
    val simulated: Boolean = false,
    val mediaPresent: (LiveCall) -> Boolean = { false },
    val initialsOverride: (LiveCall) -> String? = { null },
)

@Composable
private fun LiveCallScreen(snapshot: LiveSnapshot, keypad: Boolean, locked: Boolean, protected: Boolean,
                           showKeypad: (Boolean) -> Unit, validTarget: (String) -> Boolean,
                           unlockedNow: () -> Boolean, minimize: () -> Unit,
                           initialReplyCallId: String? = null, onInitialReplyConsumed: (String)->Unit = {}) {
    val c = LocalContext.current
    var portraitReady by remember { mutableStateOf<String?>(null) }
    var backdropReady by remember { mutableStateOf<String?>(null) }
    var videoReady by remember { mutableStateOf<String?>(null) }
    val bindings = CallScreenBindings(
        action = { id, action -> if (validTarget(id)) Session.service?.apply(id, action) },
        digit = { id, digit -> if (validTarget(id) && unlockedNow()) Session.service?.digit(id, digit) },
        route = { key -> if (!Session.proximityProtected.value) Session.service?.route(key) },
        addCall = {
            val diagnostic = TelecomDiagnostics.start(DE.CALL_ADD)
            if (!Session.proximityProtected.value && unlockedNow()) {
                c.startActivity(Intent(c, MainActivity::class.java).setAction(Intent.ACTION_DIAL))
                diagnostic.mark(DS.DISPATCH, DO.OK)
            } else diagnostic.mark(DS.SAFETY, DO.BLOCKED, reason = DR.DENIED)
        },
        callerCard = { call -> CallerCard(call.number, call.knownContactName ?: call.name, color = androidx.compose.material3.LocalContentColor.current) },
        portrait = { call -> CallPortrait(call.number, Modifier.fillMaxSize()) { ready ->
            portraitReady = call.id.takeIf { ready }
        } },
        mediaPresent = { call -> portraitReady == call.id || (call.state == Call.STATE_RINGING && (backdropReady == call.id || videoReady == call.id)) },
        endTone = { id -> Session.service?.endToneFor(id) },
        lockedName = { call -> call.knownContactName?.takeIf {
            call.presentation == CallerPresentation.Allowed && CallPrivacy.showKnownContactOnLock(c)
        } },
        carrierVideo = { call -> if (!protected && !locked) CarrierVideo(call) },
        incomingBackdrop = { call -> Box(Modifier.fillMaxSize()) {
            IncomingPhotoBackdrop(call.number, Modifier.fillMaxSize()) { state ->
                backdropReady = call.id.takeIf { state == com.darkline.phone.media.VideoPreviewState.READY }
            }
            IncomingVideoBackdrop(call.number, Modifier.fillMaxSize()) { state ->
                videoReady = call.id.takeIf { state == com.darkline.phone.media.VideoPreviewState.READY }
            }
        } },
        chooseLine = { call ->
            DialerTelecom.accounts(c).forEach { a ->
                androidx.compose.material3.OutlinedButton(
                    onClick = { if (validTarget(call.id)) Session.service?.selectLine(call.id, a.handle) },
                    enabled = !protected,
                ) { androidx.compose.material3.Text(a.label) }
            }
        },
        quickReplies = { isLocked -> QuickReplyStore.choices(c, isLocked) },
        reply = { id, templateId, text ->
            // The service recomputes exact current choice and device lock/opt-in at dispatch.
            if (validTarget(id)) Session.service?.rejectWithText(id, templateId, text)
        },
        minimize = minimize,
        canActNow = validTarget,
        unlockedNow = unlockedNow,
    )
    CallScreen(snapshot, keypad, locked, showKeypad, bindings, proximityProtected = protected,
        initialReplyCallId = initialReplyCallId, onInitialReplyConsumed = onInitialReplyConsumed)
}
