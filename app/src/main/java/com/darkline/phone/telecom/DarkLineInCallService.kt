// SPDX-License-Identifier: GPL-3.0-only
@file:Suppress("DEPRECATION")
package com.darkline.phone.telecom

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.OutcomeReceiver
import android.os.PowerManager
import android.os.SystemClock
import android.os.UserManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.telecom.*
import android.telephony.SubscriptionManager
import android.provider.ContactsContract.PhoneLookup
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.darkline.phone.media.CallAnnouncer
import com.darkline.phone.media.MediaPreferences
import com.darkline.phone.quickreply.QuickReplyStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import com.darkline.phone.diagnostics.DiagnosticEvent as DE
import com.darkline.phone.diagnostics.DiagnosticStage as DS
import com.darkline.phone.diagnostics.DiagnosticOutcome as DO
import com.darkline.phone.diagnostics.DiagnosticReason as DR
import com.darkline.phone.diagnostics.DiagnosticOperation
import com.darkline.phone.diagnostics.DiagnosticRuntime
import com.darkline.phone.diagnostics.DiagnosticRoute

internal fun Context.tr(en: String, ru: String) = if (resources.configuration.locales[0].language == "ru") ru else en

internal data class ConferenceParticipant(val name: String?, val state: Int?)

internal data class LiveCall(
    val id: String, val state: Int, val number: String?, val name: String?, val account: String?,
    val hold: Boolean, val merge: Boolean, val swap: Boolean, val mute: Boolean, val conference: Boolean,
    val since: Long, val postDialWait: Boolean, val videoState: Int, val videoSession: Boolean,
    val connectedElapsed: Long? = null,
    val presentation: CallerPresentation = CallerPresentation.Unknown,
    val knownContactName: String? = null,
    val mergeTargets: List<String> = emptyList(),
    val screeningSilenced: Boolean? = null,
    val dndSuppressed: Boolean? = null,
    val canRespondViaText: Boolean = false,
    val participants: List<ConferenceParticipant> = emptyList(),
)
internal data class AudioPort(val key: String, val label: String, val kind: AudioPortKind = AudioPortKind.UNKNOWN)
internal data class LiveSnapshot(
    val calls: List<LiveCall> = emptyList(), val muted: Boolean = false,
    val ports: List<AudioPort> = emptyList(), val selectedPort: String? = null,
    val routeError: Boolean = false, val canAdd: Boolean = false,
    val availability: CallAvailability = CallAvailability.Ready,
    val pendingActions: Set<String> = emptySet(),
    val routePending: String? = null,
    val operationError: CallOperationError? = null,
    val lastEnded: EndedCall? = null,
)

internal object Session {
    @Volatile var service: DarkLineInCallService? = null
    // Only the runtime starts unknown; isolated fixtures use LiveSnapshot's Ready default.
    val stream = MutableStateFlow(LiveSnapshot(availability = CallAvailability.Unknown))
    val surfaceRestore = CallSurfaceRestore()
    private val proximityState = MutableStateFlow(false)
    val proximityProtected = proximityState.asStateFlow()
    internal fun updateProximity(owner: DarkLineInCallService, blocked: Boolean) {
        if (service === owner) proximityState.value = blocked
    }
    // Process-local diagnostic only: no address, name, account, persistent log, or network.
    // Null means not observed in this process, not evidence that Telecom did not receive a call.
    val latestIncoming = MutableStateFlow<IncomingObservation?>(null)
    private var observedIncomingId: String? = null

    fun observeIncoming(id: String, silent: Boolean?, dndSuppressed: Boolean? = null) {
        if (observedIncomingId != id) {
            observedIncomingId = id
            latestIncoming.value = IncomingObservation(SystemClock.elapsedRealtime(), silent, IncomingNoticeStatus.NotAttempted, dndSuppressed)
        } else latestIncoming.value?.let { previous ->
            if (previous.silentRingingRequested != silent || previous.dndSuppressed != dndSuppressed)
                latestIncoming.value = previous.copy(silentRingingRequested = silent, dndSuppressed = dndSuppressed)
        }
    }

    fun observeNotice(id: String, status: IncomingNoticeStatus) {
        if (observedIncomingId == id)
            latestIncoming.value?.let { latestIncoming.value = it.copy(notification = status) }
    }

    /**
     * The system alone binds InCallService. An activity returning to the foreground may request
     * reconciliation of an existing binding; it never starts or binds an artificial phone service.
     */
    @SuppressLint("MissingPermission")
    fun refreshIfBound(context: Context? = null) {
        val bound = service
        if (bound != null) { bound.requestRefresh(); return }
        val app = context?.applicationContext ?: return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { refreshIfBound(app) }
            return
        }
        if (app.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return
        val inCall = runCatching { app.getSystemService(TelecomManager::class.java)?.isInCall }.getOrNull()
        if (service != null) { service?.requestRefresh(); return }
        val previous = stream.value
        if (CallRuntimePolicy.orphanNoticeMayBeCleared(service != null, inCall)) {
            // A process killed without onDestroy may leave its ongoing notification behind.
            // Only the permission-checked Telecom idle observation allows cold cleanup; the
            // newly bound runtime will post its own notification for any later incoming call.
            CallNotices.cancelOrphan(app)
            stream.value = LiveSnapshot(
                availability = CallAvailability.Ready,
                lastEnded = previous.lastEnded?.takeIf { SystemClock.elapsedRealtime() - it.atElapsed < 2_000L },
            )
        } else if (inCall == true) stream.value = LiveSnapshot(availability = CallAvailability.Recovering)
    }
}

internal fun LiveCall.title(c: Context): String = when {
    conference -> c.tr("Conference","Конференция")
    presentation == CallerPresentation.Restricted -> c.tr("Hidden number","Номер скрыт")
    presentation == CallerPresentation.Allowed -> CallerText.identity(
        presentation, number, knownContactName, name, true).let { identity ->
        identity.name ?: identity.number ?: c.tr("Unknown caller","Неизвестный абонент")
    }
    else -> c.tr("Unknown caller","Неизвестный абонент")
}
internal fun callState(c: Context, s: Int) = when(s) {
    Call.STATE_RINGING -> c.tr("Incoming call","Входящий вызов")
    Call.STATE_DIALING -> c.tr("Calling…","Вызов…")
    Call.STATE_CONNECTING -> c.tr("Connecting…","Соединение…")
    Call.STATE_SELECT_PHONE_ACCOUNT -> c.tr("Choose a line","Выберите линию")
    Call.STATE_ACTIVE -> c.tr("Connected","Разговор")
    Call.STATE_HOLDING -> c.tr("On hold","На удержании")
    Call.STATE_DISCONNECTING -> c.tr("Ending call…","Завершение вызова…")
    Call.STATE_DISCONNECTED -> c.tr("Call ended","Вызов завершён")
    else -> c.tr("Call","Вызов")
}

class DarkLineInCallService : InCallService() {
    private data class Entry(
        val id: String, val callback: Call.Callback, var previous: Int,
        var postDialWait: Boolean = false, var connectedElapsed: Long? = null,
        var disconnectRecorded: Boolean = false, var wasVisible: Boolean = false,
        var callbackRegistered: Boolean = false, var registrationAttempts: Int = 0,
        var replyAttempted: Boolean = false,
        var reportedConference: Triple<Boolean, Int, Int>? = null,
        // In-memory, call-scoped ContactsProvider fallback only. Never retained or logged.
        var lookupAddress: String? = null, var lookupName: String? = null, var lookupJob: Job? = null,
    )
    private data class Pending(
        val command: CallCommand, val oldState: Int, val topology: List<String>,
        val desiredMute: Boolean?, val timeout: Runnable, val diagnostic: DiagnosticOperation?,
        val conferenceAlreadyConfirmed: Boolean, val mergeTargetId: String?,
    )
    private val main = Handler(Looper.getMainLooper())
    private val entries = linkedMapOf<Call, Entry>()
    private val pending = linkedMapOf<String, Pending>()
    private val notices by lazy { CallNotices(this, Session::observeNotice) }
    private val proximity by lazy {
        CallProximityController(AndroidCallProximityHardware(this),
            publishProtected = { blocked -> Session.updateProximity(this, blocked) })
    }
    private var earpieceConfirmed = false
    private var bindingEnded = false
    private var announcer: CallAnnouncer? = null
    private var announcedId: String? = null
    private var gestures: IncomingGestures? = null
    private var gesturesFor: String? = null
    private var ports: List<AudioPort> = emptyList()
    private var currentPort: String? = null
    private var muted = false
    private var routeError = false
    private var routePending: String? = null
    private var routeToken = 0L
    private var routeDiagnostic: DiagnosticOperation? = null
    private var actualRoute: DiagnosticRoute = DiagnosticRoute.UNKNOWN
    private var routeTimeout: Runnable? = null
    private var modernRoute: ((String, Long) -> Boolean)? = null
    private var delayedDtmf: Runnable? = null
    private var dtmfCall: Call? = null
    private var operationError: CallOperationError? = null
    private var lastEnded: EndedCall? = null
    private var receivedAuthoritativeState = false
    private var sideEffects: Runnable? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var accountLoading: Job? = null
    private var accountLabels: List<DialAccount> = emptyList()
    private var subscriptionListener: SubscriptionManager.OnSubscriptionsChangedListener? = null
    private var screenEventsRegistered = false
    private val screenEvents = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!ownsSession() || bindingEnded) return
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> Session.surfaceRestore.screenOff(
                    CallSurfacePolicy.activeIds(Session.stream.value), SystemClock.elapsedRealtime(),
                    Session.proximityProtected.value)
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    // Restore only a previously visible active/held surface after a real wake.
                    // This is never a substitute for incoming-call FSI or a denied notification.
                    requestRefresh()
                    val snapshot = Session.stream.value
                    val id = Session.surfaceRestore.target(CallSurfacePolicy.activeIds(snapshot).toSet(),
                        runCatching { getSystemService(PowerManager::class.java)?.isInteractive == true }.getOrDefault(false),
                        Session.proximityProtected.value, ownsSession() && !bindingEnded && roleHeld(),
                        userPresent = intent.action == Intent.ACTION_USER_PRESENT) ?: return
                    if (entries.any { (call, entry) -> entry.id == id &&
                            state(call) in setOf(Call.STATE_ACTIVE,Call.STATE_HOLDING) }) {
                        val diagnostic = DiagnosticRuntime.operation(DE.CARRIER_CALL_UI)
                        val submitted = runCatching {
                            startActivity(InCallActivity.intent(this@DarkLineInCallService, false)
                                .putExtra("expectedCallId",id)); true
                        }.getOrDefault(false)
                        diagnostic.mark(DS.DISPATCH, if (submitted) DO.OK else DO.FAILED,
                            reason = if (submitted) null else DR.DENIED)
                    }
                }
            }
        }
    }
    private fun startScreenEvents() {
        if (screenEventsRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        screenEventsRegistered = runCatching {
            ContextCompat.registerReceiver(this,screenEvents,filter,ContextCompat.RECEIVER_NOT_EXPORTED); true
        }.getOrDefault(false)
    }
    private fun stopScreenEvents() {
        if (screenEventsRegistered) runCatching { unregisterReceiver(screenEvents) }
        screenEventsRegistered = false
    }

    private fun ownsSession() = Session.service === this
    private fun state(call: Call): Int = runCatching { if (Build.VERSION.SDK_INT >= 31) call.details.state else call.state }
        .getOrElse { runCatching { call.state }.getOrDefault(-1) }
    private fun terminal(call: Call) = state(call) == Call.STATE_DISCONNECTED
    private fun onCallSignal(call: Call) {
        if (!ownsSession() || call !in entries) return
        receivedAuthoritativeState = true
        refresh()
    }
    private fun roleHeld(): Boolean = runCatching {
        getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_DIALER) == true &&
            getSystemService(TelecomManager::class.java)?.defaultDialerPackage == packageName
    }.getOrDefault(false)

    override fun onCreate() {
        super.onCreate()
        Session.service?.takeUnless { it === this }?.proximity?.close()
        Session.surfaceRestore.clear()
        Session.service = this
        startScreenEvents()
        Session.updateProximity(this, false)
        Session.stream.value = LiveSnapshot(availability = CallAvailability.Recovering)
        // Create channels before the first incoming callback; existing channel preferences are preserved.
        runCatching { CallAlertCapabilities.ensureChannels(this) }
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        if (!ownsSession()) return
        bindingEnded = false
        startScreenEvents()
        val isNew = attach(call)
        runCatching { calls.toList() }.getOrNull()?.forEach { if (it !in entries && !terminal(it)) attach(it) }
        receivedAuthoritativeState = true
        if (isNew && !terminal(call)) {
            val initial = state(call)
            val kind = when (initial) {
                Call.STATE_RINGING -> DE.CALL_INCOMING
                Call.STATE_DIALING, Call.STATE_CONNECTING, Call.STATE_SELECT_PHONE_ACCOUNT -> DE.CALL_OUTGOING
                Call.STATE_ACTIVE, Call.STATE_HOLDING -> DE.CALL_CONNECTED
                else -> DE.CALL_LIFECYCLE
            }
            DiagnosticRuntime.operation(kind).mark(DS.SNAPSHOT, DO.OK)
            lastEnded = null
            operationError = null
        }
        if (Build.VERSION.SDK_INT < 34) runCatching { callAudioState?.let(::legacyAudio) }
        refresh()
        if (isNew) loadAccountLabels()
        if (isNew && state(call) in setOf(Call.STATE_DIALING, Call.STATE_CONNECTING, Call.STATE_SELECT_PHONE_ACCOUNT))
            openUi(false)
    }

    private fun attach(call: Call): Boolean {
        if (entries.containsKey(call)) return false
        val cb = object : Call.Callback() {
            override fun onStateChanged(call: Call, state: Int) { onCallSignal(call) }
            override fun onDetailsChanged(call: Call, details: Call.Details) { onCallSignal(call) }
            override fun onParentChanged(call: Call, parent: Call?) { onCallSignal(call) }
            override fun onChildrenChanged(call: Call, children: List<Call>) { onCallSignal(call) }
            override fun onConferenceableCallsChanged(call: Call, conferenceableCalls: List<Call>) { onCallSignal(call) }
            override fun onVideoCallChanged(call: Call, videoCall: InCallService.VideoCall?) { onCallSignal(call) }
            override fun onPostDialWait(call: Call, remainingPostDialSequence: String) {
                if (!ownsSession()) return
                entries[call]?.let { it.postDialWait = true; onCallSignal(call) }
            }
            override fun onCallDestroyed(call: Call) { if (ownsSession() && call in entries) forget(call) }
        }
        val s = state(call)
        val entry = Entry(UUID.randomUUID().toString(), cb, s)
        entries[call] = entry
        // Keep the authoritative call even if an OEM callback registration fails; reconciliation on
        // the next system callback or activity resume can still present it. Do not create a fake call.
        registerCallbackIfNeeded(call, entry)
        return true
    }

    private fun registerCallbackIfNeeded(call: Call, entry: Entry) {
        if (entry.callbackRegistered || entry.registrationAttempts >= 2) return
        entry.registrationAttempts++
        entry.callbackRegistered = runCatching { call.registerCallback(entry.callback, main); true }.getOrDefault(false)
    }

    /** Invoked only by an already-bound runtime; this does not create a new service binding. */
    @SuppressLint("MissingPermission")
    internal fun requestRefresh() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { requestRefresh() }
            return
        }
        if (!ownsSession()) return
        val reported = runCatching { calls.toList() }.getOrNull()
        if (reported == null) {
            receivedAuthoritativeState = false
            proximity.close()
            endTone()
            Session.stream.value = LiveSnapshot(availability = CallAvailability.Recovering)
            return
        }
        // InCallService.getCalls() is Telecom's current managed-call list. Drop absent handles,
        // including old callback registrations; an old callback cannot regain dispatch authority.
        val absent = entries.keys.filter { it !in reported }
        val endedVisible = absent.mapNotNull { old ->
            entries[old]?.takeIf { it.wasVisible }?.let {
                if (terminal(old)) CallRuntimePolicy.endReason(
                    runCatching { old.details.disconnectCause?.code }.getOrNull() ?: DisconnectCause.UNKNOWN
                ) else EndReason.Unknown
            }
        }
        absent.forEach { detach(it) }
        reported.forEach {
            if (!terminal(it) && it !in entries) attach(it)
            else entries[it]?.let { entry -> registerCallbackIfNeeded(it, entry) }
        }
        // Empty before a first callback or a system rebind is ambiguous. A documented Telecom
        // false result, with permission, lets us conclude that no managed call remains.
        val noCall = if (reported.isEmpty() &&
            checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED)
            runCatching { getSystemService(TelecomManager::class.java)?.isInCall == false }.getOrDefault(false)
        else false
        receivedAuthoritativeState = reported.isNotEmpty() || noCall
        // Empty without confirmed idle can be a rebind in flight: leave existing notification untouched.
        if (noCall && endedVisible.isNotEmpty() && lastEnded == null)
            lastEnded = EndedCall(endedVisible.singleOrNull() ?: EndReason.Unknown, SystemClock.elapsedRealtime())
        if (Build.VERSION.SDK_INT < 34) runCatching { callAudioState?.let(::legacyAudio) }
        refresh()
        if (entries.isNotEmpty()) loadAccountLabels()
    }

    @SuppressLint("MissingPermission")
    private fun loadAccountLabels() {
        if (entries.isEmpty()) return
        if (subscriptionListener == null &&
            checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
            val manager = getSystemService(SubscriptionManager::class.java)
            if (manager != null) {
                val listener = object : SubscriptionManager.OnSubscriptionsChangedListener() {
                    override fun onSubscriptionsChanged() {
                        if (!ownsSession()) return
                        accountLabels = emptyList()
                        refresh()
                        loadAccountLabels()
                    }
                }
                subscriptionListener = listener
                runCatching {
                    if (Build.VERSION.SDK_INT >= 30) manager.addOnSubscriptionsChangedListener(mainExecutor, listener)
                    else manager.addOnSubscriptionsChangedListener(listener)
                }.onFailure { subscriptionListener = null }
            }
        }
        accountLoading?.cancel()
        accountLoading = scope.launch {
            // Don't query subscription/provider details on the critical incoming-call callback.
            val current = withContext(Dispatchers.IO) { DialerTelecom.accounts(applicationContext) }
            if (ownsSession()) { accountLabels = current; refresh() }
        }
    }

    override fun onCallRemoved(call: Call) {
        if (ownsSession()) {
            if (call in entries) forget(call)
            else { receivedAuthoritativeState = true; refresh() }
        }
        super.onCallRemoved(call)
    }

    private fun forget(call: Call) {
        val entry = entries[call] ?: return
        if (!entry.disconnectRecorded && entry.wasVisible &&
            entries.keys.none { it !== call && !terminal(it) && it.parent?.let { p -> p in entries } != true }) {
            val end = SystemClock.elapsedRealtime()
            val terminalState = terminal(call)
            lastEnded = EndedCall(
                if (terminalState) CallRuntimePolicy.endReason(call.details.disconnectCause?.code ?: DisconnectCause.UNKNOWN) else EndReason.Unknown,
                end,
                entry.connectedElapsed?.takeIf { terminalState && it <= end }?.let { (end - it) / 1_000L },
            )
            if (terminalState) lastEnded?.let { TelecomDiagnostics.terminal(it.reason) }
            else DiagnosticRuntime.operation(DE.CALL_LIFECYCLE).mark(DS.RELEASE, DO.UNKNOWN, reason = DR.UNKNOWN)
            if (entry.previous == Call.STATE_ACTIVE || entry.previous == Call.STATE_HOLDING) vibrate(false)
        }
        detach(call)
        receivedAuthoritativeState = true
        refresh()
    }

    private fun detach(call: Call) {
        val entry = entries.remove(call) ?: return
        entry.lookupJob?.cancel()
        entry.lookupName = null; entry.lookupAddress = null
        runCatching { call.unregisterCallback(entry.callback) }
        if (dtmfCall === call) endTone()
        clearPending(entry.id)
    }

    private fun vibrate(connected: Boolean) {
        // Vibration is optional, and never runs ahead of the authoritative notification/UI snapshot.
        main.post {
            if (!ownsSession() && (connected || Session.service != null)) return@post
            runCatching {
                val p = MediaPreferences(this)
                if (if (connected) p.vibrateOnConnect else p.vibrateOnDisconnect)
                    getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createOneShot(45, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        }
    }

    private fun topology(): List<String> = entries.map { (call, entry) ->
        val parent = runCatching { call.parent?.let { entries[it]?.id } }.getOrNull().orEmpty()
        val children = runCatching { call.children.mapNotNull { entries[it]?.id }.sorted() }.getOrDefault(emptyList())
        "${entry.id}:${state(call)}:$parent:${children.joinToString(",")}"
    }.sorted()

    private fun observePending() {
        val current = topology()
        val done = pending.mapNotNull { (id, p) ->
            val call = entries.entries.firstOrNull { it.value.id == id }?.key
            val changed = CallRuntimePolicy.pendingFinished(p.command, p.oldState,
                call?.let(::state), p.topology, current, p.desiredMute, muted)
            id.takeIf { changed }
        }
        done.forEach { id ->
            val p = pending[id]
            val call = entries.entries.firstOrNull { it.value.id == id }?.key
            val conferenceCall = if (p?.command == CallCommand.Merge && call != null) runCatching {
                if (call.details.hasProperty(Call.Details.PROPERTY_CONFERENCE)) call
                else call.parent?.takeIf { it.details.hasProperty(Call.Details.PROPERTY_CONFERENCE) }
            }.getOrNull() else null
            val explicitTarget = p?.mergeTargetId
            val pairConfirmed = if (conferenceCall == null) false else if (explicitTarget == null) true else {
                // Exact call identifiers are transient dispatch state only. Never log them.
                val target = entries.entries.firstOrNull { it.value.id == explicitTarget }?.key
                target != null && runCatching {
                    target == conferenceCall || target.parent == conferenceCall || target in conferenceCall.children
                }.getOrDefault(false)
            }
            if (p != null) clearPending(id, TelecomDiagnostics.observed(p.command, call?.let(::state),
                p.desiredMute == muted, pairConfirmed && !p.conferenceAlreadyConfirmed))
        }
    }

    private fun clearCallerLookup(entry: Entry) {
        entry.lookupJob?.cancel(); entry.lookupJob = null
        entry.lookupAddress = null; entry.lookupName = null
    }

    /** Android versions/OEMs may omit contactDisplayName. Query only the exact, explicitly
     * allowed telephone address, asynchronously after publishing the first snapshot. Ambiguous
     * provider results stay unresolved. No network, call-log, or saved-name guess. */
    private fun resolveCallerLookup(call: Call, entry: Entry, address: String?): String? {
        if (address == null) { clearCallerLookup(entry); return null }
        if (entry.lookupAddress == address) return entry.lookupName
        clearCallerLookup(entry)
        entry.lookupAddress = address
        entry.lookupJob = scope.launch {
            val name = withContext(Dispatchers.IO) {
                runCatching {
                    if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED)
                        return@runCatching null
                    val lookup = Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI,Uri.encode(address))
                    contentResolver.query(lookup,arrayOf(PhoneLookup.DISPLAY_NAME),null,null,null)?.use { cursor ->
                        val names = linkedSetOf<String>()
                        var rows = 0
                        while (cursor.moveToNext()) {
                            if (++rows > 16) return@use null
                            CallerText.clean(cursor.getString(0),120)?.let(names::add)
                            if (names.size > 1) return@use null
                        }
                        names.singleOrNull()
                    }
                }.getOrNull()
            }
            if (ownsSession() && entries[call] === entry && entry.lookupAddress == address) {
                entry.lookupJob = null
                entry.lookupName = name
                // refresh independently rechecks current presentation, address and permission.
                refresh()
            }
        }
        return null
    }

    private fun refresh() {
        if (!ownsSession()) return
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { refresh() }; return }
        // Build and publish real call state first. Optional TTS/sensors/media cannot prevent or
        // postpone posting the first real incoming notification.
        val list = try {
            val labels = if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) accountLabels else emptyList()
            val contactsGranted = checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
            val nowElapsed = SystemClock.elapsedRealtime()
            val nowWall = System.currentTimeMillis()
            val visible = entries.filter { (call, _) ->
                !terminal(call) && runCatching { call.parent?.let { it in entries } != true }.getOrDefault(true)
            }
            entries.mapNotNull { (call, entry) ->
                val details = runCatching { call.details }.getOrNull()
                val s = state(call)
                // No guessed state when both Telecom state getters fail. Keep the prior notice
                // until authoritative reconciliation rather than turning an unknown call into idle.
                check(s >= 0) { "Telecom state unavailable" }
                val old = entry.previous
                if (entry.connectedElapsed == null && s in setOf(Call.STATE_ACTIVE, Call.STATE_HOLDING)) {
                    entry.connectedElapsed = CallRuntimePolicy.elapsedAnchor(details?.connectTimeMillis ?: 0L, nowWall, nowElapsed)
                        ?: nowElapsed.takeIf { old != s && s == Call.STATE_ACTIVE &&
                            old in setOf(Call.STATE_RINGING, Call.STATE_DIALING, Call.STATE_CONNECTING) }
                }
                if (old != s) {
                    if (s == Call.STATE_ACTIVE && old !in setOf(Call.STATE_ACTIVE, Call.STATE_HOLDING))
                        DiagnosticRuntime.operation(DE.CALL_CONNECTED).mark(DS.TRANSITION, DO.OK)
                    if (s == Call.STATE_RINGING)
                        DiagnosticRuntime.operation(DE.CALL_INCOMING).mark(DS.TRANSITION, DO.OK)
                    if (s == Call.STATE_ACTIVE && old in setOf(Call.STATE_RINGING, Call.STATE_DIALING, Call.STATE_CONNECTING)) vibrate(true)
                    if (s == Call.STATE_DISCONNECTED && old in setOf(Call.STATE_ACTIVE, Call.STATE_HOLDING)) vibrate(false)
                }
                entry.previous = s
                if (s == Call.STATE_DISCONNECTED && !entry.disconnectRecorded) {
                    entry.disconnectRecorded = true
                    if (entry.wasVisible) TelecomDiagnostics.terminal(CallRuntimePolicy.endReason(details?.disconnectCause?.code ?: DisconnectCause.UNKNOWN))
                    if (entry.wasVisible && visible.isEmpty())
                        lastEnded = EndedCall(CallRuntimePolicy.endReason(details?.disconnectCause?.code ?: DisconnectCause.UNKNOWN), nowElapsed,
                            entry.connectedElapsed?.takeIf { it <= nowElapsed }?.let { (nowElapsed - it) / 1_000L })
                }
                if (s == Call.STATE_DISCONNECTED || (old == Call.STATE_ACTIVE && s != Call.STATE_ACTIVE)) entry.postDialWait = false
                if (call !in visible) return@mapNotNull null
                entry.wasVisible = true
                // A valid Telecom state is sufficient to post a generic real call notification.
                // Optional identity/capability enrichment cannot prevent that first notification.
                if (details == null) {
                    clearCallerLookup(entry)
                    return@mapNotNull LiveCall(
                    id = entry.id, state = s, number = null, name = null, account = null,
                    hold = false, merge = false, swap = false, mute = false, conference = false,
                    since = 0L, postDialWait = false, videoState = -1, videoSession = false,
                    connectedElapsed = entry.connectedElapsed,
                    )
                }
                val presentation = runCatching { CallRuntimePolicy.presentation(details.handlePresentation) }
                    .getOrDefault(CallerPresentation.Unknown)
                val allowed = presentation == CallerPresentation.Allowed
                val handle = if (allowed) runCatching { details.handle }.getOrNull() else null
                // Optional getters or READ_CONTACTS failure cannot remove an authorized number.
                val rawAddress = runCatching { handle?.schemeSpecificPart }.getOrNull()
                val telecomContact = if (allowed && contactsGranted && Build.VERSION.SDK_INT >= 30)
                    runCatching { CallerText.clean(details.contactDisplayName, 120) }.getOrNull() else null
                val lookup = if (allowed && contactsGranted && telecomContact == null)
                    CallerText.lookupAddress(CallerText.number(rawAddress,true),
                        runCatching { handle?.scheme }.getOrNull()) else null
                val localContact = resolveCallerLookup(call,entry,lookup)
                val identity = CallerText.identity(presentation, rawAddress, telecomContact ?: localContact,
                    if (allowed) runCatching { details.callerDisplayName }.getOrNull() else null,
                    allowed && runCatching {
                        details.callerDisplayNamePresentation == TelecomManager.PRESENTATION_ALLOWED
                    }.getOrDefault(false))
                val number = identity.number
                val name = identity.name
                val contact = identity.knownContactName
                val account = details.accountHandle?.let { handle ->
                    labels.find { it.handle == handle }?.label
                }
                val candidates = runCatching { call.conferenceableCalls.filterNot { it === call || terminal(it) }
                    .mapNotNull { entries[it]?.id }.distinct() }.getOrDefault(emptyList())
                val confirmedConference = details.hasProperty(Call.Details.PROPERTY_CONFERENCE)
                val participants = if (confirmedConference) runCatching {
                    call.children.filterNot { terminal(it) }.map { child ->
                        val childDetails = runCatching { child.details }.getOrNull()
                        val allowedChild = childDetails != null &&
                            CallRuntimePolicy.presentation(childDetails.handlePresentation) == CallerPresentation.Allowed
                        val childName = if (!allowedChild || childDetails == null) null else {
                            val known = if (contactsGranted && Build.VERSION.SDK_INT >= 30)
                                runCatching { childDetails.contactDisplayName }.getOrNull() else null
                            CallerText.clean(known ?: childDetails.callerDisplayName?.takeIf {
                                childDetails.callerDisplayNamePresentation == TelecomManager.PRESENTATION_ALLOWED
                            }, 120)
                        }
                        ConferenceParticipant(childName, state(child).takeIf { it >= 0 })
                    }
                }.getOrDefault(emptyList()) else emptyList()
                val summary = Triple(confirmedConference, participants.size, candidates.size)
                if ((confirmedConference || candidates.isNotEmpty() || entry.reportedConference != null) && entry.reportedConference != summary) {
                    // A pair of counts cannot reveal a call identity. Do not infer merge success from candidates.
                    entry.reportedConference = summary.takeIf { confirmedConference || candidates.isNotEmpty() }
                    DiagnosticRuntime.operation(DE.CALL_MERGE).apply {
                        mark(DS.EVALUATE, DO.OK, count = candidates.size,
                            capability = details.can(Call.Details.CAPABILITY_MERGE_CONFERENCE) || candidates.isNotEmpty())
                        mark(DS.SNAPSHOT, DO.OK, count = participants.size, capability = confirmedConference)
                    }
                }
                LiveCall(entry.id, s, number, name, account, details.can(Call.Details.CAPABILITY_HOLD),
                    details.can(Call.Details.CAPABILITY_MERGE_CONFERENCE) || candidates.isNotEmpty(),
                    details.can(Call.Details.CAPABILITY_SWAP_CONFERENCE), details.can(Call.Details.CAPABILITY_MUTE),
                    confirmedConference, details.connectTimeMillis,
                    entry.postDialWait, details.videoState, runCatching { call.videoCall != null }.getOrDefault(false),
                    connectedElapsed = entry.connectedElapsed, presentation = presentation,
                    knownContactName = contact, mergeTargets = candidates,
                    screeningSilenced = runCatching { details.extras?.takeIf {
                        it.containsKey(Call.EXTRA_SILENT_RINGING_REQUESTED)
                    }?.getBoolean(Call.EXTRA_SILENT_RINGING_REQUESTED) }.getOrNull(),
                    dndSuppressed = if (s == Call.STATE_RINGING && Build.VERSION.SDK_INT >= 34 && contactsGranted)
                        runCatching { details.extras?.takeIf {
                            it.containsKey(Call.EXTRA_IS_SUPPRESSED_BY_DO_NOT_DISTURB)
                        }?.getBoolean(Call.EXTRA_IS_SUPPRESSED_BY_DO_NOT_DISTURB) }.getOrNull() else null,
                    canRespondViaText = !entry.replyAttempted && runCatching { quickReplyAvailable(call, details, s) }.getOrDefault(false),
                    participants = participants)
            }.sortedBy { when (it.state) {
                Call.STATE_RINGING -> 0; Call.STATE_ACTIVE -> 1; Call.STATE_HOLDING -> 3; else -> 2
            } }
        } catch (_: RuntimeException) {
            DiagnosticRuntime.operation(DE.CALL_LIFECYCLE).mark(DS.SNAPSHOT, DO.FAILED, reason = DR.UNKNOWN)
            // No stale identities/actions on a failed snapshot. A later bound callback or resume may
            // recover. Preserve the existing notification until the system state can be reconciled.
            proximity.close()
            endTone()
            Session.stream.value = LiveSnapshot(availability = CallAvailability.Recovering)
            return
        }

        if (list.isNotEmpty()) lastEnded = null
        lastEnded = lastEnded?.takeIf { SystemClock.elapsedRealtime() - it.atElapsed < 2_000L }
        if (dtmfCall?.let { it !in entries || state(it) != Call.STATE_ACTIVE } == true) endTone()
        observePending()
        if (list.isEmpty()) {
            if (receivedAuthoritativeState) Session.surfaceRestore.clear()
            pending.keys.toList().forEach { clearPending(it) }
            clearRoutePending()
            operationError = null
        }
        val pendingKeys = pending.map { (id, p) -> "$id:${p.command.wire}" }.toMutableSet()
        if (pending.values.any { it.command == CallCommand.Mute }) list.forEach { pendingKeys += "${it.id}:mute" }
        Session.stream.value = LiveSnapshot(list, muted, ports, ports.firstOrNull { it.key == currentPort &&
            it.kind.diagnosticRoute == actualRoute }?.key, routeError,
            runCatching { canAddCall() }.getOrDefault(false),
            availability = if (receivedAuthoritativeState) CallAvailability.Ready else CallAvailability.Recovering,
            pendingActions = pendingKeys, routePending = routePending,
            operationError = operationError, lastEnded = lastEnded)
        if (receivedAuthoritativeState) {
            list.firstOrNull { it.state == Call.STATE_RINGING }?.let {
                Session.observeIncoming(it.id, it.screeningSilenced, it.dndSuppressed)
            }
            runCatching { notices.render(list.firstOrNull(), list.size) }
        }
        // Notification posting stays ahead of optional sensors. A real call/route loss always releases.
        proximity.update(CallProximityPolicy.mayProtect(
            !bindingEnded && receivedAuthoritativeState && runCatching { roleHeld() }.getOrDefault(false),
            earpieceConfirmed, list.map { it.state to it.videoState },
        ))
        scheduleOptionalIncomingEffects(list)
    }

    private fun scheduleOptionalIncomingEffects(list: List<LiveCall>) {
        val ringing = list.firstOrNull { it.state == Call.STATE_RINGING }
        val gestureTarget = ringing?.takeIf { list.size == 1 && !it.number.isNullOrBlank() && it.dndSuppressed != true }
        if (gesturesFor != gestureTarget?.id) { runCatching { gestures?.close() }; gestures = null; gesturesFor = null }
        if (announcedId != ringing?.id) { runCatching { announcer?.close() }; announcer = null; announcedId = null }
        if (ringing?.screeningSilenced == true || ringing?.dndSuppressed == true) {
            runCatching { announcer?.close() }; announcer = null; announcedId = ringing?.id
        }
        sideEffects?.let { main.removeCallbacks(it) }
        sideEffects = null
        if (ringing == null) return
        sideEffects = Runnable {
            sideEffects = null
            if (!ownsSession()) return@Runnable
            val current = Session.stream.value.calls
            val actual = current.firstOrNull { it.state == Call.STATE_RINGING && it.id == ringing.id } ?: return@Runnable
            if (gestureTarget != null && current.size == 1 && gesturesFor != actual.id) {
                gesturesFor = actual.id
                val source = entries.entries.find { it.value.id == actual.id }?.key
                val normal = runCatching { source != null &&
                    !source.details.hasProperty(Call.Details.PROPERTY_EMERGENCY_CALLBACK_MODE) &&
                    getSystemService(android.telephony.TelephonyManager::class.java)?.isEmergencyNumber(actual.number.orEmpty()) == false
                }.getOrDefault(false)
                if (normal) {
                    val candidate = IncomingGestures(this) { result ->
                        val lone = Session.stream.value.calls.singleOrNull()
                        if (lone?.id == actual.id && lone.state == Call.STATE_RINGING)
                            apply(lone.id, if (result == GestureGate.Result.ANSWER) "answer" else "quiet")
                    }
                    gestures = candidate
                    runCatching { candidate.start() }.onFailure { runCatching { candidate.close() }; gestures = null }
                }
            }
            if (announcedId != actual.id) {
                announcedId = actual.id
                if (actual.screeningSilenced == true || actual.dndSuppressed == true ||
                    runCatching { getSystemService(NotificationManager::class.java)?.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL }.getOrDefault(true))
                    return@Runnable
                val locked = runCatching {
                    getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != false ||
                        getSystemService(KeyguardManager::class.java)?.isDeviceLocked != false ||
                        getSystemService(PowerManager::class.java)?.isInteractive != true
                }.getOrDefault(true)
                runCatching {
                    CallAnnouncer(this).also { candidate ->
                        announcer = candidate
                        // Never synthesize caller identity if the screen is already hidden/locked.
                        candidate.announce(actual.number.takeUnless { locked }, actual.name.takeUnless { locked })
                    }
                }.onFailure { runCatching { announcer?.close() }; announcer = null }
            }
        }.also { main.post(it) }
    }

    override fun onCanAddCallChanged(canAddCall: Boolean) { if (ownsSession()) refresh() }
    override fun onBringToForeground(showDialpad: Boolean) {
        if (!ownsSession()) return
        requestRefresh()
        openUi(showDialpad)
    }

    private fun openUi(keypad: Boolean) {
        if (!ownsSession() || !roleHeld()) return
        runCatching { startActivity(InCallActivity.intent(this, keypad).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    override fun onCallAudioStateChanged(state: CallAudioState) {
        if (ownsSession() && Build.VERSION.SDK_INT < 34) { legacyAudio(state); refresh() }
    }
    @SuppressLint("MissingPermission") // Optional device name; do not request additional Bluetooth permissions.
    private fun legacyAudio(a: CallAudioState) {
        muted = a.isMuted
        currentPort = a.route.toString()
        actualRoute = when (a.route) {
            CallAudioState.ROUTE_EARPIECE -> DiagnosticRoute.EARPIECE
            CallAudioState.ROUTE_SPEAKER -> DiagnosticRoute.SPEAKER
            CallAudioState.ROUTE_WIRED_HEADSET -> DiagnosticRoute.WIRED
            CallAudioState.ROUTE_BLUETOOTH -> DiagnosticRoute.BLUETOOTH
            else -> DiagnosticRoute.UNKNOWN
        }
        earpieceConfirmed = a.route == CallAudioState.ROUTE_EARPIECE && (a.supportedRouteMask and CallAudioState.ROUTE_EARPIECE) != 0
        ports = listOf(
            CallAudioState.ROUTE_EARPIECE to AudioPortKind.EARPIECE,
            CallAudioState.ROUTE_SPEAKER to AudioPortKind.SPEAKER,
            CallAudioState.ROUTE_WIRED_HEADSET to AudioPortKind.WIRED,
            CallAudioState.ROUTE_BLUETOOTH to AudioPortKind.BLUETOOTH,
        ).filter { (route, _) -> (a.supportedRouteMask and route) != 0 }
            .map { (route, kind) ->
                val bluetoothName = if (kind == AudioPortKind.BLUETOOTH && a.route == route)
                    runCatching { a.activeBluetoothDevice?.name }.getOrNull() else null
                AudioPort(route.toString(), audioPortLabel(kind, bluetoothName), kind)
            }
        reconcileRoute()
    }

    @RequiresApi(34)
    override fun onAvailableCallEndpointsChanged(availableEndpoints: List<CallEndpoint>) {
        if (!ownsSession()) return
        ports = availableEndpoints.map { endpoint ->
            val kind = AudioPortKind.fromEndpointType(endpoint.endpointType)
            AudioPort(endpoint.identifier.toString(), audioPortLabel(kind, endpoint.endpointName?.toString()), kind)
        }.distinctBy { it.key }
        if (currentPort != null && ports.none { it.key == currentPort }) earpieceConfirmed = false
        modernRoute = { key, token ->
            val endpoint = availableEndpoints.firstOrNull { it.identifier.toString() == key }
            if (endpoint == null) false
            else {
                requestCallEndpointChange(endpoint, mainExecutor, object : OutcomeReceiver<Void, CallEndpointException> {
                    // A successful request is not evidence that the device actually switched.
                    override fun onResult(result: Void?) { if (ownsSession() && token == routeToken) refresh() }
                    override fun onError(error: CallEndpointException) {
                        if (ownsSession() && token == routeToken && routePending == key) failRoute()
                    }
                })
                true
            }
        }
        reconcileRoute()
        refresh()
    }
    private fun audioPortLabel(kind: AudioPortKind, endpointName: String? = null): String =
        AudioPortPolicy.label(kind, resources.configuration.locales[0].language == "ru", endpointName)

    @RequiresApi(34) override fun onCallEndpointChanged(callEndpoint: CallEndpoint) {
        if (!ownsSession()) return
        currentPort = callEndpoint.identifier.toString()
        actualRoute = when (callEndpoint.endpointType) {
            CallEndpoint.TYPE_EARPIECE -> DiagnosticRoute.EARPIECE
            CallEndpoint.TYPE_SPEAKER -> DiagnosticRoute.SPEAKER
            CallEndpoint.TYPE_WIRED_HEADSET -> DiagnosticRoute.WIRED
            CallEndpoint.TYPE_BLUETOOTH -> DiagnosticRoute.BLUETOOTH
            else -> DiagnosticRoute.UNKNOWN
        }
        earpieceConfirmed = callEndpoint.endpointType == CallEndpoint.TYPE_EARPIECE
        reconcileRoute()
        refresh()
    }
    @RequiresApi(34) override fun onMuteStateChanged(isMuted: Boolean) {
        if (ownsSession()) { muted = isMuted; refresh() }
    }

    private fun reconcileRoute() {
        val requested = routePending ?: return
        when {
            currentPort == requested -> { clearRoutePending(DO.OK); routeError = false }
            ports.none { it.key == requested } -> { clearRoutePending(DO.FAILED, DR.NOT_AVAILABLE); routeError = true }
        }
    }
    private fun clearRoutePending(result: DO = DO.CANCELLED, reason: DR? = null) {
        routeDiagnostic?.mark(DS.RESULT, result, reason = reason, route = actualRoute)
        routeDiagnostic = null
        routeTimeout?.let { main.removeCallbacks(it) }
        routeTimeout = null
        routePending = null
        routeToken++
    }
    private fun failRoute(reason: DR = DR.DENIED) { clearRoutePending(DO.FAILED, reason); routeError = true; refresh() }

    internal fun route(key: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { route(key) }; return }
        val diagnostic = TelecomDiagnostics.start(DE.CALL_AUDIO_ROUTE)
        if (!ownsSession()) { diagnostic.mark(DS.SAFETY, DO.BLOCKED, reason = DR.NOT_AVAILABLE); return }
        if (!roleHeld()) { diagnostic.mark(DS.SAFETY, DO.BLOCKED, reason = DR.ROLE_MISSING); return }
        if (Session.stream.value.availability != CallAvailability.Ready || Session.stream.value.calls.isEmpty()) {
            diagnostic.mark(DS.SAFETY, DO.BLOCKED, reason = DR.NOT_AVAILABLE); return
        }
        if (Session.proximityProtected.value || routePending != null) {
            diagnostic.mark(DS.SAFETY, DO.BLOCKED, reason = DR.BUSY); return
        }
        val target = ports.firstOrNull { it.key == key }
        if (target == null) { diagnostic.mark(DS.SAFETY, DO.BLOCKED, reason = DR.NOT_AVAILABLE); failRoute(); return }
        if (key == currentPort && target.kind.diagnosticRoute == actualRoute) {
            diagnostic.mark(DS.RESULT, DO.OK, route = actualRoute)
            clearRoutePending(); routeError = false; refresh(); return
        }
        clearRoutePending()
        routeDiagnostic = diagnostic
        diagnostic.mark(DS.SAFETY, DO.OK, capability = true, count = ports.size)
        routeError = false
        routePending = key
        val token = routeToken
        routeTimeout = Runnable {
            if (ownsSession() && token == routeToken && routePending == key) failRoute(DR.TIMEOUT)
        }.also { main.postDelayed(it, 4_000) }
        val dispatched = runCatching {
            if (Build.VERSION.SDK_INT >= 34) modernRoute?.invoke(key, token) == true
            else key.toIntOrNull()?.let { setAudioRoute(it); true } ?: false
        }.getOrDefault(false)
        diagnostic.mark(DS.DISPATCH, if (dispatched) DO.OK else DO.FAILED, reason = if (dispatched) null else DR.DENIED)
        if (!dispatched) failRoute() else refresh()
    }

    override fun onSilenceRinger() {
        runCatching { announcer?.close() }
        announcer = null
        Session.stream.value.calls.firstOrNull { it.state == Call.STATE_RINGING }?.let { announcedId = it.id }
    }
    /** Public Telecom API permits the default dialer. Never substitute app audio or bypass DND. */
    @SuppressLint("MissingPermission")
    private fun silenceIncomingRinger(): Boolean = runCatching {
        val tm = getSystemService(TelecomManager::class.java)
        if (tm != null && roleHeld() && entries.keys.any { state(it) == Call.STATE_RINGING }) {
            tm.silenceRinger(); onSilenceRinger(); true
        } else false
    }.getOrDefault(false)

    private fun clearPending(id: String, result: DO = DO.CANCELLED, reason: DR? = null) {
        pending.remove(id)?.let { p ->
            main.removeCallbacks(p.timeout)
            p.diagnostic?.mark(DS.RESULT, result, reason = reason)
        }
    }

    private fun beginPending(id: String, command: CallCommand, oldState: Int, desiredMute: Boolean? = null,
                             diagnostic: DiagnosticOperation? = null, conferenceAlreadyConfirmed: Boolean = false,
                             mergeTargetId: String? = null) {
        val timeout = Runnable {
            if (ownsSession() && pending[id]?.command == command) {
                clearPending(id, DO.FAILED, DR.TIMEOUT)
                operationError = CallOperationError.Timeout
                refresh()
            }
        }
        pending[id] = Pending(command, oldState, topology(), desiredMute, timeout, diagnostic, conferenceAlreadyConfirmed, mergeTargetId)
        main.postDelayed(timeout, 4_000)
    }

    private fun reportError(error: CallOperationError) { operationError = error; refresh() }

    internal fun apply(id: String, action: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { apply(id, action) }; return }
        val parsed = CallRuntimePolicy.parseAction(action) ?: return
        val command = parsed.command
        val diagnostic = TelecomDiagnostics.start(TelecomDiagnostics.eventFor(command))
        fun blocked(reason: DR) { diagnostic.mark(DS.SAFETY, DO.BLOCKED, reason = reason) }
        if (!ownsSession() || Session.stream.value.availability != CallAvailability.Ready) { blocked(DR.NOT_AVAILABLE); return }
        val call = entries.entries.firstOrNull { it.value.id == id }?.key ?: run { blocked(DR.STALE_TARGET); return }
        if (!roleHeld()) { blocked(DR.ROLE_MISSING); reportError(CallOperationError.Unavailable); return }
        if (pending[id] != null && command != CallCommand.Quiet) { blocked(DR.BUSY); return }
        if (command == CallCommand.Mute && pending.values.any { it.command == CallCommand.Mute }) { blocked(DR.BUSY); return }
        val d = runCatching { call.details }.getOrNull() ?: run { blocked(DR.NOT_AVAILABLE); reportError(CallOperationError.Unavailable); return }
        val s = state(call)
        val entry = entries[call] ?: return
        val conferenceable = runCatching { call.conferenceableCalls.toList() }.getOrDefault(emptyList())
        val mergeCandidates = conferenceable.filterNot { it === call || terminal(it) }
            .mapNotNull { entries[it]?.id }.distinct()
        if (command == CallCommand.Merge) diagnostic.mark(DS.EVALUATE, DO.OK, count = mergeCandidates.size,
            capability = d.can(Call.Details.CAPABILITY_MERGE_CONFERENCE) || mergeCandidates.isNotEmpty())
        if (!CallRuntimePolicy.permitted(command, s,
                hold = d.can(Call.Details.CAPABILITY_HOLD),
                merge = d.can(Call.Details.CAPABILITY_MERGE_CONFERENCE) || mergeCandidates.isNotEmpty(),
                swap = d.can(Call.Details.CAPABILITY_SWAP_CONFERENCE),
                mute = d.can(Call.Details.CAPABILITY_MUTE),
                video = call.videoCall != null && VideoProfile.isVideo(d.videoState),
                waiting = entry.postDialWait)) {
            blocked(DR.UNSUPPORTED); reportError(CallOperationError.Rejected); return
        }
        val directConference = command == CallCommand.Merge && parsed.targetId == null &&
            d.can(Call.Details.CAPABILITY_MERGE_CONFERENCE)
        val conferenceTarget = if (command == CallCommand.Merge && !directConference)
            CallRuntimePolicy.mergeTarget(parsed.targetId, mergeCandidates)?.let { target ->
                entries.entries.firstOrNull { it.value.id == target && it.key in conferenceable }?.key
            } else null
        if (command == CallCommand.Merge && !directConference && conferenceTarget == null) {
            blocked(DR.STALE_TARGET); reportError(CallOperationError.Rejected); return
        }
        operationError = null
        val immediate = command in setOf(CallCommand.Quiet, CallCommand.ContinueDtmf, CallCommand.CancelDtmf)
        val muteTarget = (!muted).takeIf { command == CallCommand.Mute }
        diagnostic.mark(DS.SAFETY, DO.OK, capability = true)
        if (!immediate) {
            val existingConference = command == CallCommand.Merge && runCatching {
                d.hasProperty(Call.Details.PROPERTY_CONFERENCE) ||
                    call.parent?.details?.hasProperty(Call.Details.PROPERTY_CONFERENCE) == true
            }.getOrDefault(false)
            beginPending(id, command, s, muteTarget, diagnostic, existingConference,
                mergeTargetId = conferenceTarget?.let { entries[it]?.id })
        }
        val accepted = runCatching {
            when(command) {
                CallCommand.ContinueDtmf, CallCommand.CancelDtmf -> {
                    call.postDialContinue(command == CallCommand.ContinueDtmf)
                    entry.postDialWait = false
                }
                CallCommand.Quiet -> if (!silenceIncomingRinger()) return@runCatching false
                CallCommand.AnswerVideo -> call.answer(d.videoState)
                CallCommand.Answer -> call.answer(VideoProfile.STATE_AUDIO_ONLY)
                CallCommand.Reject -> call.reject(false, null)
                CallCommand.End -> call.disconnect()
                CallCommand.Hold -> call.hold()
                CallCommand.Resume -> call.unhold()
                CallCommand.Merge -> if (directConference) call.mergeConference() else call.conference(requireNotNull(conferenceTarget))
                CallCommand.Swap -> call.swapConference()
                CallCommand.Mute -> setMuted(requireNotNull(muteTarget))
                CallCommand.SelectLine, CallCommand.Reply -> return@runCatching false
            }
            true
        }.getOrDefault(false)
        diagnostic.mark(DS.DISPATCH, if (accepted) DO.OK else DO.FAILED, reason = if (accepted) null else DR.DENIED)
        if (!accepted) { if (!immediate) clearPending(id, DO.FAILED, DR.DENIED); operationError = CallOperationError.Rejected }
        if (immediate && accepted) diagnostic.mark(DS.RESULT, DO.UNKNOWN)
        else if (immediate) diagnostic.mark(DS.RESULT, DO.FAILED, reason = DR.DENIED)
        refresh()
    }

    private fun quickReplyAvailable(call: Call, details: Call.Details, state: Int): Boolean =
        CallQuickReplyPolicy.available(
            state, details.can(Call.Details.CAPABILITY_RESPOND_VIA_TEXT),
            CallRuntimePolicy.presentation(details.handlePresentation),
            details.handle?.scheme, details.handle?.schemeSpecificPart,
            details.hasProperty(Call.Details.PROPERTY_EMERGENCY_CALLBACK_MODE),
            details.hasProperty(Call.Details.PROPERTY_CONFERENCE) || call.parent != null,
        )

    /** null means an inactive/unknown UI context, not permission to dispatch. Locked generic
     * choices and separately opted-in personal choices are authoritatively checked by the store. */
    private fun interactiveLockState(): Boolean? = runCatching {
        val kg = getSystemService(KeyguardManager::class.java) ?: return@runCatching null
        if (getSystemService(PowerManager::class.java)?.isInteractive != true) return@runCatching null
        kg.isKeyguardLocked || kg.isDeviceLocked
    }.getOrNull()

    private fun smsPolicyAllows(): Boolean = runCatching {
        getSystemService(UserManager::class.java)?.hasUserRestriction(UserManager.DISALLOW_SMS) == false
    }.getOrDefault(false)

    /** Explicit selection on the real UI only. Recompute the exact current persisted choice on
     * a worker, then revalidate the live call and lock context on the Telecom main thread.
     * No SEND_SMS, direct SmsManager, retained message text, delivery claim, or fallback reject. */
    internal fun rejectWithText(id: String, templateId: String, text: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { rejectWithText(id, templateId, text) }; return }
        val diagnostic = TelecomDiagnostics.start(DE.CALL_QUICK_REPLY)
        if (!ownsSession() || bindingEnded || Session.stream.value.availability != CallAvailability.Ready) {
            diagnostic.mark(DS.SAFETY, DO.BLOCKED, reason = DR.NOT_AVAILABLE); return
        }
        val matching = entries.entries.firstOrNull { it.value.id == id } ?: run {
            diagnostic.mark(DS.SAFETY, DO.BLOCKED, reason = DR.STALE_TARGET); return
        }
        val call = matching.key
        val entry = matching.value
        val d = runCatching { call.details }.getOrNull() ?: run {
            diagnostic.mark(DS.SAFETY, DO.BLOCKED, reason = DR.NOT_AVAILABLE)
            reportError(CallOperationError.Unavailable); return
        }
        val s = state(call)
        val locked = interactiveLockState()
        val available = runCatching { quickReplyAvailable(call, d, s) }.getOrDefault(false)
        if (locked == null || templateId.isBlank() || templateId.length > 96 || templateId.any(Char::isISOControl) ||
            !CallQuickReplyPolicy.maySubmit(available, roleHeld(), true, smsPolicyAllows(),
                pending.containsKey(id), entry.replyAttempted, text) ||
            Session.proximityProtected.value) {
            diagnostic.mark(DS.SAFETY, DO.BLOCKED, reason = DR.DENIED)
            if (!entry.replyAttempted && !pending.containsKey(id)) reportError(CallOperationError.Rejected)
            return
        }
        operationError = null
        diagnostic.mark(DS.SAFETY, DO.OK, capability = true)
        beginPending(id, CallCommand.Reply, s, diagnostic = diagnostic)
        val operation = pending[id] ?: return
        val revision = QuickReplyStore.revision
        refresh()
        scope.launch {
            val currentChoice = runCatching {
                withContext(Dispatchers.IO) {
                    QuickReplyStore.revision == revision &&
                        getSystemService(android.telephony.TelephonyManager::class.java)
                            ?.isEmergencyNumber(d.handle?.schemeSpecificPart.orEmpty()) == false &&
                        QuickReplyStore.isCurrentChoice(applicationContext, templateId, text, locked) &&
                        QuickReplyStore.revision == revision
                }
            }.getOrDefault(false)
            // Timeout, remote cancel, another binding, or a new call invalidates this operation.
            if (!ownsSession() || bindingEnded || pending[id] !== operation || entries[call] !== entry) return@launch
            val stillAvailable = currentChoice && QuickReplyStore.revision == revision &&
                interactiveLockState() == locked && smsPolicyAllows() && roleHeld() &&
                Session.stream.value.availability == CallAvailability.Ready && !Session.proximityProtected.value &&
                !entry.replyAttempted && runCatching {
                    val current = call.details
                    current.handle == d.handle && quickReplyAvailable(call, current, state(call))
                }.getOrDefault(false)
            if (!stillAvailable) {
                clearPending(id, DO.BLOCKED, DR.STALE_TARGET)
                reportError(CallOperationError.Rejected)
                return@launch
            }
            // Re-check the exact selection epoch and live state at the dispatch boundary. The
            // attempted bit survives a timeout: a void Telecom call is never evidence of delivery,
            // so repeat taps must not send another SMS for this same incoming call.
            if (QuickReplyStore.revision != revision || interactiveLockState() != locked ||
                state(call) != Call.STATE_RINGING || !roleHeld()) {
                clearPending(id, DO.BLOCKED, DR.STALE_TARGET)
                reportError(CallOperationError.Rejected)
                return@launch
            }
            entry.replyAttempted = true
            val submitted = runCatching { call.reject(true, text); true }.getOrDefault(false)
            diagnostic.mark(DS.DISPATCH, if (submitted) DO.OK else DO.FAILED)
            if (!submitted) {
                clearPending(id, DO.FAILED, DR.DENIED)
                operationError = CallOperationError.Rejected
            }
            refresh()
        }
    }

    internal fun videoProvider(id: String): VideoCall? = if (!ownsSession() || Session.stream.value.availability != CallAvailability.Ready) null else
        runCatching { entries.entries.firstOrNull { it.value.id == id && !terminal(it.key) }?.key?.videoCall }.getOrNull()

    internal fun selectLine(id: String, handle: PhoneAccountHandle) {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { selectLine(id, handle) }; return }
        val diagnostic = TelecomDiagnostics.start(DE.CALL_SWITCH)
        if (!ownsSession() || !roleHeld() || Session.stream.value.availability != CallAvailability.Ready || pending.containsKey(id)) {
            diagnostic.mark(DS.SAFETY, DO.BLOCKED, reason = DR.NOT_AVAILABLE); return
        }
        val call = entries.entries.firstOrNull { it.value.id == id }?.key ?: run {
            diagnostic.mark(DS.SAFETY, DO.BLOCKED, reason = DR.STALE_TARGET); return
        }
        val s = state(call)
        if (!CallRuntimePolicy.permitted(CallCommand.SelectLine, s) || !DialerTelecom.canUseAccount(this, handle)) {
            diagnostic.mark(DS.SAFETY, DO.BLOCKED, reason = DR.UNSUPPORTED)
            reportError(CallOperationError.Rejected); return
        }
        operationError = null
        diagnostic.mark(DS.SAFETY, DO.OK)
        beginPending(id, CallCommand.SelectLine, s, diagnostic = diagnostic)
        runCatching { call.phoneAccountSelected(handle, false) }.onSuccess {
            diagnostic.mark(DS.DISPATCH, DO.OK)
        }.onFailure {
            diagnostic.mark(DS.DISPATCH, DO.FAILED)
            clearPending(id, DO.FAILED, DR.DENIED); operationError = CallOperationError.Rejected
        }
        refresh()
    }

    internal fun digit(id: String, tone: Char) {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { digit(id, tone) }; return }
        if (!ownsSession() || !roleHeld() || Session.stream.value.availability != CallAvailability.Ready || tone !in "0123456789*#" || pending.containsKey(id)) return
        val call = entries.entries.firstOrNull { it.value.id == id }?.key ?: return
        if (state(call) != Call.STATE_ACTIVE) return
        endTone()
        dtmfCall = call
        runCatching { call.playDtmfTone(tone) }.onFailure {
            DiagnosticRuntime.operation(DE.CALL_DTMF).mark(DS.DISPATCH, DO.FAILED, reason = DR.DENIED)
            endTone(); reportError(CallOperationError.Rejected); return
        }
        delayedDtmf = Runnable { endTone() }.also { main.postDelayed(it, 160) }
    }
    internal fun endToneFor(id: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { endToneFor(id) }; return }
        val c = dtmfCall ?: return
        if (entries[c]?.id == id) endTone()
    }
    private fun endTone() {
        delayedDtmf?.let { main.removeCallbacks(it) }; delayedDtmf = null
        val c = dtmfCall
        dtmfCall = null
        runCatching { c?.stopDtmfTone() }
    }

    @SuppressLint("MissingPermission")
    private fun preserveActiveNotice(): Boolean =
        roleHeld() && Session.stream.value.calls.any { it.state in setOf(Call.STATE_ACTIVE,Call.STATE_HOLDING) } &&
            runCatching { getSystemService(TelecomManager::class.java)?.isInCall == true }.getOrDefault(false)

    override fun onUnbind(intent: Intent): Boolean {
        bindingEnded = true
        stopScreenEvents()
        earpieceConfirmed = false
        proximity.close()
        if (ownsSession()) {
            Session.surfaceRestore.clear()
            runCatching { notices.close(preserveActiveNotice()) }
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        bindingEnded = true
        stopScreenEvents()
        earpieceConfirmed = false
        proximity.close()
        val wasLive = entries.keys.any { runCatching { !terminal(it) }.getOrDefault(true) }
        sideEffects?.let { main.removeCallbacks(it) }; sideEffects = null
        subscriptionListener?.let { listener ->
            runCatching { getSystemService(SubscriptionManager::class.java)?.removeOnSubscriptionsChangedListener(listener) }
        }
        subscriptionListener = null
        accountLoading?.cancel(); accountLoading = null; scope.cancel(); accountLabels = emptyList()
        pending.keys.toList().forEach { clearPending(it) }
        clearRoutePending()
        entries.forEach { (c,e) -> clearCallerLookup(e); runCatching { c.unregisterCallback(e.callback) } }
        entries.clear(); endTone()
        runCatching { announcer?.close() }; announcer = null
        runCatching { gestures?.close() }; gestures = null
        modernRoute = null
        if (ownsSession()) {
            val preserve = preserveActiveNotice()
            Session.surfaceRestore.clear()
            Session.service = null
            Session.stream.value = LiveSnapshot(
                availability = if (wasLive || !receivedAuthoritativeState) CallAvailability.Recovering else CallAvailability.Ready,
                lastEnded = lastEnded?.takeUnless { wasLive },
            )
            runCatching { notices.close(preserve) }
        }
        super.onDestroy()
    }
}
