@file:Suppress("DEPRECATION")
package com.darkline.phone.telecom

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.OutcomeReceiver
import android.os.VibrationEffect
import android.os.Vibrator
import android.telecom.*
import android.annotation.SuppressLint
import android.app.role.RoleManager
import android.widget.Toast
import androidx.annotation.RequiresApi
import com.darkline.phone.media.CallAnnouncer
import com.darkline.phone.media.MediaPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

internal fun Context.tr(en: String, ru: String) = if (resources.configuration.locales[0].language == "ru") ru else en
internal data class LiveCall(val id: String, val state: Int, val number: String?, val name: String?, val account: String?,
    val hold: Boolean, val merge: Boolean, val swap: Boolean, val mute: Boolean, val conference: Boolean, val since: Long, val postDialWait:Boolean, val videoState:Int, val videoSession:Boolean)
internal data class AudioPort(val key: String, val label: String)
internal data class LiveSnapshot(val calls: List<LiveCall> = emptyList(), val muted: Boolean = false,
    val ports: List<AudioPort> = emptyList(), val selectedPort: String? = null, val routeError: Boolean = false, val canAdd: Boolean = false)
internal object Session {
    var service: DarkLineInCallService? = null
    val stream = MutableStateFlow(LiveSnapshot())
}
internal fun LiveCall.title(c: Context): String = when {
    conference -> c.tr("Conference","Конференция")
    !name.isNullOrBlank() -> name
    !number.isNullOrBlank() -> number
    else -> c.tr("Unknown caller","Неизвестный абонент")
}
internal fun callState(c: Context, s: Int) = when(s) {
    Call.STATE_RINGING -> c.tr("Incoming call","Входящий вызов")
    Call.STATE_DIALING, Call.STATE_CONNECTING -> c.tr("Calling…","Вызов…")
    Call.STATE_SELECT_PHONE_ACCOUNT -> c.tr("Choose a line","Выберите линию")
    Call.STATE_ACTIVE -> c.tr("Connected","Разговор")
    Call.STATE_HOLDING -> c.tr("On hold","На удержании")
    Call.STATE_DISCONNECTING, Call.STATE_DISCONNECTED -> c.tr("Call ended","Вызов завершён")
    else -> c.tr("Call","Вызов")
}
class DarkLineInCallService : InCallService() {
    private data class Entry(val id: String, val callback: Call.Callback, var previous: Int, var postDialWait:Boolean=false)
    private val main = Handler(Looper.getMainLooper())
    private val entries = linkedMapOf<Call, Entry>()
    private val notices by lazy { CallNotices(this) }
    private var announcer: CallAnnouncer? = null
    private var announcedId: String? = null
    private var gestures:IncomingGestures?=null
    private var gesturesFor:String?=null
    private var ports: List<AudioPort> = emptyList()
    private var currentPort: String? = null
    private var muted = false
    private var routeError = false
    private var delayedDtmf: Runnable? = null
    private var dtmfCall: Call? = null
    override fun onCreate() { super.onCreate(); Session.service = this }
    override fun onCallAdded(call: Call) {
        super.onCallAdded(call); Session.service = this
        if (entries.containsKey(call)) return
        val cb = object : Call.Callback() {
            override fun onStateChanged(call: Call, state: Int) { refresh() }
            override fun onDetailsChanged(call: Call, details: Call.Details) { refresh() }
            override fun onParentChanged(call: Call, parent: Call?) { refresh() }
            override fun onChildrenChanged(call: Call, children: List<Call>) { refresh() }
            override fun onConferenceableCallsChanged(call: Call, conferenceableCalls: List<Call>) { refresh() }
            override fun onVideoCallChanged(call: Call, videoCall:InCallService.VideoCall?) { refresh() }
            override fun onPostDialWait(call: Call, remainingPostDialSequence:String) {
                entries[call]?.postDialWait = true; refresh()
            }
            override fun onCallDestroyed(call: Call) { forget(call) }
        }
        entries[call] = Entry(UUID.randomUUID().toString(), cb, call.state)
        call.registerCallback(cb, main)
        if (Build.VERSION.SDK_INT < 34) callAudioState?.let { legacyAudio(it) }
        refresh()
        if (call.state in setOf(Call.STATE_DIALING,Call.STATE_CONNECTING,Call.STATE_SELECT_PHONE_ACCOUNT))
            openUi(false)
    }
    override fun onCallRemoved(call: Call) { forget(call); super.onCallRemoved(call) }
    private fun forget(call: Call) {
        val entry = entries.remove(call) ?: return
        call.unregisterCallback(entry.callback)
        if (dtmfCall == call) endTone()
        if (entry.previous == Call.STATE_ACTIVE || entry.previous == Call.STATE_HOLDING) vibrate(false)
        refresh()
    }
    private fun vibrate(connected: Boolean) {
        runCatching {
            val p = MediaPreferences(this)
            if (if(connected) p.vibrateOnConnect else p.vibrateOnDisconnect)
                getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createOneShot(45, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }
    private fun refresh() {
        val tm = getSystemService(TelecomManager::class.java)
        val list = entries.mapNotNull { (call, entry) ->
            val d = call.details; val state = call.state
            if (entry.previous != state) {
                if (state == Call.STATE_ACTIVE && entry.previous in setOf(Call.STATE_RINGING, Call.STATE_DIALING, Call.STATE_CONNECTING)) vibrate(true)
                if (state == Call.STATE_DISCONNECTED && entry.previous in setOf(Call.STATE_ACTIVE,Call.STATE_HOLDING)) vibrate(false)
                entry.previous = state
            }
            if (state == Call.STATE_DISCONNECTED || call.parent?.let { it in entries } == true) return@mapNotNull null
            val allowed = d.handlePresentation == TelecomManager.PRESENTATION_ALLOWED
            val number = CallerText.number(d.handle?.schemeSpecificPart, allowed)
            val contact = if (allowed && Build.VERSION.SDK_INT >= 30) d.contactDisplayName else null
            val name = CallerText.clean(contact ?: d.callerDisplayName?.takeIf { allowed && d.callerDisplayNamePresentation == TelecomManager.PRESENTATION_ALLOWED }, 120)
            val account = d.accountHandle?.let { runCatching { tm?.getPhoneAccount(it)?.label?.toString() }.getOrNull() }
            LiveCall(entry.id, state, number, name, account, d.can(Call.Details.CAPABILITY_HOLD),
                d.can(Call.Details.CAPABILITY_MERGE_CONFERENCE) || call.conferenceableCalls.isNotEmpty(),
                d.can(Call.Details.CAPABILITY_SWAP_CONFERENCE), d.can(Call.Details.CAPABILITY_MUTE),
                d.hasProperty(Call.Details.PROPERTY_CONFERENCE), d.connectTimeMillis,entry.postDialWait,d.videoState,call.videoCall!=null)
        }.sortedBy { when(it.state) {Call.STATE_RINGING -> 0; Call.STATE_ACTIVE -> 1; Call.STATE_HOLDING -> 3; else -> 2} }
        val ringing = list.firstOrNull { it.state == Call.STATE_RINGING }
        val gestureTarget=ringing?.takeIf { list.size==1 && !it.number.isNullOrBlank() }
        if(gesturesFor != gestureTarget?.id) {
            gestures?.close(); gestures=null;gesturesFor=gestureTarget?.id
            if(gestureTarget!=null) {
                val source=entries.entries.find { it.value.id==gestureTarget.id }?.key
                val normal=source!=null && !source.details.hasProperty(Call.Details.PROPERTY_EMERGENCY_CALLBACK_MODE) &&
                    runCatching { getSystemService(android.telephony.TelephonyManager::class.java)?.isEmergencyNumber(gestureTarget.number.orEmpty())==false }.getOrDefault(false)
                if(normal) gestures=IncomingGestures(this) { result ->
                    val lone=Session.stream.value.calls.singleOrNull()
                    if(lone?.id==gestureTarget.id && lone.state==Call.STATE_RINGING)
                        apply(lone.id,if(result==GestureGate.Result.ANSWER)"answer" else "quiet")
                }.also { it.start() }
            }
        }
        if (announcedId != ringing?.id) {
            announcer?.close(); announcer = null; announcedId = ringing?.id
            if (ringing != null) runCatching { announcer = CallAnnouncer(this).also { it.announce(ringing.number,ringing.name) } }
        }
        Session.stream.value = LiveSnapshot(list,muted,ports,currentPort,routeError,canAddCall())
        notices.render(list.firstOrNull())
    }
    override fun onCanAddCallChanged(canAddCall:Boolean) { refresh() }
    override fun onBringToForeground(showDialpad: Boolean) { openUi(showDialpad) }
    private fun openUi(keypad: Boolean) {
        runCatching { startActivity(InCallActivity.intent(this, keypad).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
    override fun onCallAudioStateChanged(state: CallAudioState) {
        if (Build.VERSION.SDK_INT < 34) { legacyAudio(state); refresh() }
    }
    private fun legacyAudio(a: CallAudioState) {
        muted = a.isMuted; currentPort = a.route.toString()
        ports = listOf(CallAudioState.ROUTE_EARPIECE to tr("Phone","Телефон"),CallAudioState.ROUTE_SPEAKER to tr("Speaker","Динамик"),
            CallAudioState.ROUTE_WIRED_HEADSET to tr("Headset","Гарнитура"),CallAudioState.ROUTE_BLUETOOTH to "Bluetooth")
            .filter { (route,_) -> (a.supportedRouteMask and route) != 0 }.map { AudioPort(it.first.toString(),it.second) }
    }
    @RequiresApi(34)
    override fun onAvailableCallEndpointsChanged(availableEndpoints: List<CallEndpoint>) {
        ports = availableEndpoints.map { AudioPort(it.identifier.toString(), it.endpointName.toString()) }
        modernRoute = { key -> availableEndpoints.find { it.identifier.toString()==key }?.let { endpoint ->
            requestCallEndpointChange(endpoint,mainExecutor,object: OutcomeReceiver<Void, CallEndpointException> {
                override fun onResult(result: Void?) { routeError=false; refresh() }
                override fun onError(error: CallEndpointException) { routeError=true; refresh() }
            })
        }; Unit }
        refresh()
    }
    @RequiresApi(34) override fun onCallEndpointChanged(callEndpoint: CallEndpoint) {
        currentPort=callEndpoint.identifier.toString(); routeError=false; refresh()
    }
    @RequiresApi(34) override fun onMuteStateChanged(isMuted: Boolean) { muted=isMuted; refresh() }
    private var modernRoute: ((String)->Unit)? = null
    internal fun route(key: String) {
        if (ports.none { it.key==key }) return
        runCatching { if(Build.VERSION.SDK_INT>=34) modernRoute?.invoke(key) else key.toIntOrNull()?.let { setAudioRoute(it) } }
            .onFailure { routeError=true; refresh() }
    }
    override fun onSilenceRinger() {
        // Also respect Android's own hardware-volume silencing action for spoken caller announcements.
        announcer?.close()
        announcer = null
    }

    /**
     * Public Android Telecom API explicitly permits the current default dialer as an alternative
     * to the signature-only permission which lint models:
     * https://developer.android.com/reference/android/telecom/TelecomManager#silenceRinger()
     * Guard the documented role at runtime; Telecom remains authoritative.
     */
    @SuppressLint("MissingPermission")
    private fun silenceIncomingRinger() {
        val tm = getSystemService(TelecomManager::class.java)
        val success = try {
            if (tm != null && getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_DIALER) == true &&
                tm.defaultDialerPackage == packageName && entries.keys.any { it.state == Call.STATE_RINGING }) {
                tm.silenceRinger()
                onSilenceRinger()
                true
            } else false
        } catch (_: SecurityException) { false }
          catch (_: RuntimeException) { false }
        if (!success) Toast.makeText(this, tr("Use a volume button to silence the ringtone", "Чтобы заглушить мелодию, нажмите кнопку громкости"), Toast.LENGTH_SHORT).show()
    }
    internal fun apply(id: String, action: String) {
        val c = entries.entries.firstOrNull { it.value.id==id }?.key ?: return
        val d=c.details
        when(action) {
            "continue-dtmf", "cancel-dtmf" -> if (entries[c]?.postDialWait==true && c.state==Call.STATE_ACTIVE) {
                entries[c]?.postDialWait=false; c.postDialContinue(action=="continue-dtmf"); refresh()
            }
            "quiet" -> if(c.state==Call.STATE_RINGING) silenceIncomingRinger()
            "answer-video" -> if(c.state==Call.STATE_RINGING && c.videoCall != null && VideoProfile.isVideo(c.details.videoState)) c.answer(c.details.videoState)
            "answer" -> if(c.state==Call.STATE_RINGING) c.answer(VideoProfile.STATE_AUDIO_ONLY)
            "reject" -> if(c.state==Call.STATE_RINGING) c.reject(false,null)
            "end" -> if(c.state !in setOf(Call.STATE_RINGING,Call.STATE_DISCONNECTED,Call.STATE_DISCONNECTING)) c.disconnect()
            "hold" -> if(c.state==Call.STATE_ACTIVE && d.can(Call.Details.CAPABILITY_HOLD)) c.hold()
            "resume" -> if(c.state==Call.STATE_HOLDING && d.can(Call.Details.CAPABILITY_HOLD)) c.unhold()
            "merge" -> if(d.can(Call.Details.CAPABILITY_MERGE_CONFERENCE)) c.mergeConference() else c.conferenceableCalls.firstOrNull()?.let { c.conference(it) }
            "swap" -> if(d.can(Call.Details.CAPABILITY_SWAP_CONFERENCE)) c.swapConference()
            "mute" -> if(d.can(Call.Details.CAPABILITY_MUTE)) setMuted(!muted)
        }
    }
    internal fun videoProvider(id:String): VideoCall? = entries.entries.find { it.value.id==id }?.key?.videoCall
    internal fun selectLine(id:String,handle:PhoneAccountHandle) {
        val c=entries.entries.find { it.value.id==id }?.key ?: return
        if(c.state==Call.STATE_SELECT_PHONE_ACCOUNT && DialerTelecom.accounts(this).any { it.handle==handle }) c.phoneAccountSelected(handle,false)
    }
    internal fun digit(id:String,tone:Char) {
        if(tone !in "0123456789*#") return
        val c=entries.entries.find { it.value.id==id }?.key ?: return
        if(c.state!=Call.STATE_ACTIVE) return
        endTone(); c.playDtmfTone(tone); dtmfCall=c
        delayedDtmf=Runnable { endTone() }.also { main.postDelayed(it,160) }
    }
    private fun endTone() {
        delayedDtmf?.let { main.removeCallbacks(it) }; delayedDtmf=null
        dtmfCall?.stopDtmfTone(); dtmfCall=null
    }
    override fun onDestroy() {
        entries.forEach { (c,e) -> c.unregisterCallback(e.callback) }; entries.clear(); endTone()
        announcer?.close(); announcer=null; gestures?.close(); gestures=null; modernRoute=null
        if (Session.service === this) { Session.service=null; Session.stream.value=LiveSnapshot(); notices.render(null) }
        super.onDestroy()
    }
}
