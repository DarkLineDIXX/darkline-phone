// SPDX-License-Identifier: GPL-3.0-only
@file:Suppress("DEPRECATION")
package com.darkline.phone.telecom

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.telecom.Call
import androidx.core.content.ContextCompat
import com.darkline.phone.diagnostics.DiagnosticEvent as DE
import com.darkline.phone.diagnostics.DiagnosticStage as DS
import com.darkline.phone.diagnostics.DiagnosticOutcome as DO
import com.darkline.phone.diagnostics.DiagnosticReason as DR
import com.darkline.phone.diagnostics.DiagnosticRuntime

/** The private notification may identify a presentation-allowed caller only on an unlocked,
 * interactive device. The redacted public variant and locked rendering are always generic.
 * No identity belongs in pending intents, diagnostics or another device's notification. */
internal class CallNotices(
    private val c: Context,
    private val onIncomingStatus: (String, IncomingNoticeStatus) -> Unit = { _, _ -> },
) {
    private data class RenderKey(
        val callId: String, val state: Int, val count: Int, val connectedElapsed: Long?,
        val channel: String, val usable: Boolean, val fsi: Boolean,
        val channelImportance: Int?, val fsiPermission: Boolean, val dndSuppressed: Boolean,
        val identity: NoticeIdentity, val replyAvailable: Boolean,
    )
    private val nm = c.getSystemService(NotificationManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var desired: Pair<LiveCall, Int>? = null
    private val tracker = NoticeSubmissionTracker<RenderKey>()
    private var lastChannel: String? = null
    private var submittedCallId: String? = null
    private var submittedIntents: Set<PendingIntent> = emptySet()
    private var retry: Runnable? = null
    private var observingLock = false
    private var forcedLocked = false
    private var submittedIdentified = false
    private var submittedCallState: Int? = null
    private var preservedNotice = false
    private val lockEvents = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> forcedLocked = true
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> forcedLocked = false
                else -> return
            }
            desired?.let { (call, count) -> render(call, count) }
        }
    }

    private fun observeLock() {
        if (observingLock) return
        observingLock = runCatching {
            ContextCompat.registerReceiver(c, lockEvents, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }, ContextCompat.RECEIVER_NOT_EXPORTED)
            true
        }.getOrDefault(false)
    }

    private fun stopObservingLock() {
        if (observingLock) runCatching { c.unregisterReceiver(lockEvents) }
        observingLock = false
        forcedLocked = false
    }

    /** Failure to inspect the device must not reveal identity. */
    private fun secureScreen(): Boolean = forcedLocked || runCatching {
        val keyguard = c.getSystemService(KeyguardManager::class.java) ?: return@runCatching true
        keyguard.isKeyguardLocked || keyguard.isDeviceLocked ||
            c.getSystemService(PowerManager::class.java)?.isInteractive != true
    }.getOrDefault(true)

    private fun hasContactsPermission(): Boolean =
        c.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    private data class NoticeIdentity(val title: String, val secondary: String? = null, val identified: Boolean = false)

    private fun identityFor(call: LiveCall, locked: Boolean, contactsGranted: Boolean): NoticeIdentity {
        val generic = NoticeIdentity(c.tr("Phone call", "Телефонный вызов"))
        if (locked) return generic
        if (call.conference) return NoticeIdentity(c.tr("Conference", "Конференция"))
        if (call.presentation == CallerPresentation.Restricted)
            return NoticeIdentity(c.tr("Hidden number", "Номер скрыт"))
        if (call.presentation != CallerPresentation.Allowed)
            return NoticeIdentity(c.tr("Unknown caller", "Неизвестный абонент"))
        // Telecom's name can have been derived from a contact before the current permission
        // check. Suppress that stale name when contact access is revoked.
        val name = CallerText.clean(call.knownContactName?.takeIf { contactsGranted } ?:
            call.name?.takeIf { contactsGranted || call.knownContactName == null || it != call.knownContactName }, 100)
        val number = CallerText.number(call.number, allowed = true)
        val title = name ?: number ?: return NoticeIdentity(c.tr("Unknown caller", "Неизвестный абонент"))
        return NoticeIdentity(title, number?.takeUnless { it == title }, identified = true)
    }

    /** On service unbind, a still-live active notice may remain as a generic system affordance.
     * Never keep an identified notification when we cannot observe subsequent lock events. */
    fun close(preserveNotice: Boolean = false) {
        val current = desired
        if (current == null && preserveNotice && preservedNotice) return
        if (preserveNotice && current != null && submittedCallId == current.first.id &&
            current.first.state in setOf(Call.STATE_ACTIVE, Call.STATE_HOLDING) &&
            submittedCallState in setOf(Call.STATE_ACTIVE, Call.STATE_HOLDING)) {
            if (submittedIdentified) {
                forcedLocked = true
                render(current.first, current.second)
                if (submittedIdentified || submittedCallId != current.first.id) {
                    render(null)
                    return
                }
            }
            cancelRetry()
            stopObservingLock()
            desired = null
            tracker.reset()
            // Keep the generic notice and its immutable intents for an explicit reopen. Until
            // rebound, service dispatch still rejects stale ephemeral IDs. Retain submitted
            // state for proper cancellation if this same service is later cleaned or reused.
            preservedNotice = true
        } else render(null)
    }
    // Never claim delivery: a successful notify() only submits to Android.
    private fun report(call: LiveCall, status: IncomingNoticeStatus) {
        if (call.state == Call.STATE_RINGING) runCatching { onIncomingStatus(call.id, status) }
    }

    @SuppressLint("MissingPermission")
    fun render(call: LiveCall?, count: Int = if (call == null) 0 else 1) {
        if (call == null || call.state == Call.STATE_DISCONNECTED) {
            preservedNotice = false
            val hadNotice = desired != null || submittedCallId != null
            desired = null
            cancelRetry()
            stopObservingLock()
            val cleared = nm?.let { manager -> runCatching { manager.cancel(NOTIFICATION_ID) }.isSuccess }
            if (hadNotice) DiagnosticRuntime.operation(DE.NOTIFICATION_CANCEL).mark(DS.CLEAR,
                if (cleared == true) DO.OK else if (cleared == false) DO.FAILED else DO.UNKNOWN)
            clearSubmittedIntents()
            tracker.reset(); lastChannel = null
            return
        }
        val manager = nm ?: run {
            DiagnosticRuntime.operation(DE.NOTIFICATION_POST).mark(DS.SAFETY, DO.BLOCKED, reason = DR.NOT_AVAILABLE)
            report(call, IncomingNoticeStatus.Failed); return
        }
        preservedNotice = false
        desired = call to count.coerceAtLeast(1)
        observeLock()
        CallAlertCapabilities.ensureChannels(c)
        val gate = CallAlertCapabilities.inspect(c)
        val ringing = call.state == Call.STATE_RINGING
        // The official Telecom suppression extra explicitly means do not interrupt. Retain
        // only a passive shade entry, never move around a user's blocked incoming channel.
        val passive = ringing && call.dndSuppressed == true
        val channel = if (ringing && !passive) CallAlertCapabilities.INCOMING_CHANNEL else CallAlertCapabilities.ACTIVE_CHANNEL
        val usable = if (ringing) gate.incomingUsable && (!passive || gate.activeUsable) else gate.activeUsable
        val mode = IncomingDisplayPreferences.mode(c)
        val fsi = gate.requestFullScreen(mode, ringing, passive)
        // If the lock observer could not be registered, keep the notice generic.
        val locked = !observingLock || secureScreen()
        val contactsGranted = hasContactsPermission()
        val identity = identityFor(call, locked, contactsGranted)
        val key = RenderKey(call.id, call.state, count.coerceAtLeast(1), call.connectedElapsed, channel, usable, fsi,
            if (ringing && !passive) gate.incomingImportance else gate.activeImportance, gate.fullScreenAllowed, passive,
            identity, call.canRespondViaText && ringing)
        if (tracker.observe(key)) cancelRetry()
        if ((lastChannel != null && channel != lastChannel) || (submittedCallId != null && submittedCallId != call.id)) {
            // An ongoing notification may not be moved to a new channel. Remove stale ringing actions.
            runCatching { manager.cancel(NOTIFICATION_ID) }
            clearSubmittedIntents()
            lastChannel = null
        }
        if (!tracker.maySubmit()) return

        val diagnostic = TelecomDiagnostics.start(DE.NOTIFICATION_POST)
        diagnostic.mark(DS.CHECK, if (usable) DO.OK else DO.BLOCKED, count = count.coerceAtLeast(1),
            capability = usable, reason = if (usable) null else if (!gate.notificationsEnabled) DR.NOTIFICATION_PERMISSION else DR.CHANNEL_DISABLED)
        if (ringing) DiagnosticRuntime.operation(DE.FULL_SCREEN_REQUEST).mark(DS.CHECK,
            if (fsi) DO.OK else if (mode == IncomingDisplayMode.COMPACT && !passive) DO.CANCELLED else DO.BLOCKED, capability = fsi,
            reason = when {
                passive -> DR.DND
                mode == IncomingDisplayMode.COMPACT -> DR.USER_CANCELLED
                !gate.notificationsEnabled -> DR.NOTIFICATION_PERMISSION
                !gate.fullScreenAllowed -> DR.FSI_DISABLED
                !gate.incomingCanInterrupt -> DR.CHANNEL_DISABLED
                else -> null
            })

        if (!usable) {
            // A blocked notification cannot be counted as a successful post. Recheck only on a
            // real call/capability event (or one retry after a transient submit failure), never poll.
            tracker.blocked()
            runCatching { manager.cancel(NOTIFICATION_ID) }
            clearSubmittedIntents()
            lastChannel = null
            report(call, IncomingNoticeStatus.Blocked)
            // No background Activity fallback around Android's explicit notification/FSI denial.
            return
        }

        if (!tracker.begin()) return
        var prepared: Notification? = null
        var submittedToSystem = false
        var preparedIdentified = false
        val posted = runCatching {
            // Recheck the screen immediately before submitting. The receiver will redact
            // a previously posted private variant on later screen-off/lock transitions.
            val finalLocked = locked || secureScreen()
            val granted = contactsGranted && hasContactsPermission()
            val notification = buildNotification(call, channel, count, fsi, mode, finalLocked, granted)
            preparedIdentified = identityFor(call, finalLocked, granted).identified
            prepared = notification
            manager.notify(NOTIFICATION_ID, notification)
            submittedToSystem = true
            // Even if a capability changed after notify(), an identified notification may
            // now exist in Android. Retain that conservative fact until redacted or cleared.
            if (preparedIdentified) submittedIdentified = true
            // Capability may have changed between building and submitting. Do not cache success
            // under a stale gate; a future resume/state change will retry the current gate safely.
            val fresh = CallAlertCapabilities.inspect(c)
            (if (ringing) fresh.incomingUsable && (!passive || fresh.activeUsable) else fresh.activeUsable) &&
                (!fsi || fresh.incomingFullScreen)
        }.getOrDefault(false)
        diagnostic.mark(DS.DISPATCH, if (submittedToSystem) DO.OK else DO.FAILED)
        diagnostic.mark(DS.RESULT, DO.UNKNOWN,
            reason = if (posted) null else if (submittedToSystem) DR.NOT_AVAILABLE else DR.DENIED)
        // Neither successful submission nor the attached intent establishes alert delivery or UI display.
        if (fsi && submittedToSystem) DiagnosticRuntime.operation(DE.FULL_SCREEN_REQUEST).mark(DS.DISPATCH, DO.OK)
        tracker.completed(posted)
        if (posted) {
            val current = prepared?.let(::intentsOf).orEmpty()
            submittedIntents.filterNot { it in current }.forEach { runCatching { it.cancel() } }
            submittedIntents = current
            submittedCallId = call.id
            submittedCallState = call.state
            submittedIdentified = preparedIdentified
            lastChannel = channel
            report(call, IncomingNoticeStatus.Submitted)
            cancelRetry()
        } else {
            // A failed redaction must not leave an identified notification on a locked screen.
            // A bounded retry can repost the generic call affordance if the failure was transient.
            if ((locked || secureScreen()) && submittedIdentified) {
                runCatching { manager.cancel(NOTIFICATION_ID) }
                clearSubmittedIntents()
                lastChannel = null
            }
            prepared?.let(::intentsOf).orEmpty().filterNot { it in submittedIntents }
                .forEach { runCatching { it.cancel() } }
            report(call, IncomingNoticeStatus.Failed)
            if (tracker.maySubmit()) {
                cancelRetry()
                retry = Runnable {
                    retry = null
                    val current = desired
                    if (current != null && current.first.id == call.id && current.first.state == call.state)
                        render(current.first, current.second)
                }.also { handler.postDelayed(it, 700L) }
            }
        }
    }

    private fun intentsOf(n: Notification): Set<PendingIntent> = buildSet {
        n.contentIntent?.let(::add)
        n.fullScreenIntent?.let(::add)
        n.actions.orEmpty().forEach { action -> action.actionIntent?.let(::add) }
        n.publicVersion?.let { public -> public.actions.orEmpty().forEach { action -> action.actionIntent?.let(::add) } }
        // CallStyle stores system call-action intents in its specific extras as well as actions.
        if (Build.VERSION.SDK_INT >= 31) {
            listOf(Notification.EXTRA_ANSWER_INTENT, Notification.EXTRA_DECLINE_INTENT, Notification.EXTRA_HANG_UP_INTENT)
                .forEach { key -> runCatching { n.extras.getParcelable<PendingIntent>(key) }.getOrNull()?.let(::add) }
        }
    }

    private fun clearSubmittedIntents() {
        submittedIntents.forEach { runCatching { it.cancel() } }
        submittedIntents = emptySet()
        submittedCallId = null
        submittedCallState = null
        submittedIdentified = false
    }

    private fun cancelRetry() { retry?.let { handler.removeCallbacks(it) }; retry = null }

    private fun openIntent(call: LiveCall, fullscreen: Boolean, reply: Boolean = false): Intent =
        InCallActivity.intent(c, false)
            .setData(Uri.Builder().scheme("darkline-local").authority("call-screen").appendPath(call.id).build())
            .putExtra("expectedCallId", call.id)
            .apply {
                if (fullscreen) addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION or Intent.FLAG_ACTIVITY_NEW_TASK)
                if (reply) putExtra("openQuickReply", true)
            }

    /**
     * Notification taps remain ordinary content intents. For the actual, authorized ringing
     * FullScreenIntent on target Android 15+, explicitly grant only this private Activity intent
     * creator's applicable background launch privileges. Android NotificationManager still
     * decides whether it may show a heads-up notification or launch the Activity on a dark screen.
     * No broad overlay, exported activity, synthetic call, or background start service.
     */
    private fun openPending(call: LiveCall, fullscreen: Boolean, reply: Boolean = false): PendingIntent {
        require(!fullscreen || !reply)
        val intent = openIntent(call, fullscreen, reply)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return if (fullscreen && Build.VERSION.SDK_INT >= 35) {
            val opts = ActivityOptions.makeBasic().apply {
                setPendingIntentCreatorBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            }
            PendingIntent.getActivity(c, FULLSCREEN_REQUEST, intent, flags, opts.toBundle())
        } else PendingIntent.getActivity(c, if (fullscreen) FULLSCREEN_REQUEST else if (reply) REPLY_REQUEST else CONTENT_REQUEST, intent, flags)
    }

    internal fun buildNotification(
        call: LiveCall,
        channel: String,
        count: Int = 1,
        fullScreenAllowed: Boolean = CallAlertCapabilities.inspect(c).incomingFullScreen,
        mode: IncomingDisplayMode = IncomingDisplayPreferences.mode(c),
        locked: Boolean = secureScreen(),
        contactsGranted: Boolean = hasContactsPermission(),
    ): Notification {
        val ringing = call.state == Call.STATE_RINGING
        val passive = ringing && call.dndSuppressed == true
        val genericIdentity = c.tr("Phone call", "Телефонный вызов")
        val open = openPending(call, fullscreen = false)
        val state = callState(c, call.state)
        val status = if (count > 1) "$state · ${c.tr("Calls", "Вызовов")}: $count" else state
        val useFullScreen = mode == IncomingDisplayMode.FULL_SCREEN && ringing && !passive &&
            channel == CallAlertCapabilities.INCOMING_CHANNEL && fullScreenAllowed
        val identity = identityFor(call, locked, contactsGranted)
        val privateStatus = identity.secondary?.let { "$status · $it" } ?: status
        val allowEnd = CallRuntimePolicy.permitted(CallCommand.End, call.state)
        val end = if (ringing || allowEnd) action(call.id, if (ringing) "reject" else "end") else null
        val answer = if (ringing) action(call.id, "answer") else null
        val quiet = if (ringing) action(call.id, "quiet") else null
        // A direct private Activity PendingIntent opens the existing template selector. It does
        // not launch via a notification trampoline, reject a call, or send a message by itself.
        val reply = if (ringing && call.canRespondViaText) openPending(call, fullscreen = false, reply = true) else null
        // A public variant contains only generic labels and the same call-scoped actions.
        // System visibility preferences still decide whether any lock-screen notification is shown.
        val publicBuilder = Notification.Builder(c, channel)
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setContentTitle(genericIdentity)
            .setContentText(status)
            .setCategory(Notification.CATEGORY_CALL)
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setLocalOnly(true)
        if (answer != null) publicBuilder.addAction(Notification.Action.Builder(null, c.tr("Answer","Ответить"), answer).build())
        if (end != null) publicBuilder.addAction(Notification.Action.Builder(null,
            if (ringing) c.tr("Decline","Отклонить") else c.tr("End","Завершить"), end).build())
        if (quiet != null) publicBuilder.addAction(Notification.Action.Builder(null, c.tr("Silence","Без звука"), quiet).build())
        if (reply != null) publicBuilder.addAction(Notification.Action.Builder(null, c.tr("Reply with message","Ответить сообщением"), reply).build())
        val publicVersion = publicBuilder.build()
        val builder = Notification.Builder(c, channel)
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setContentTitle(identity.title).setContentText(privateStatus)
            .setCategory(Notification.CATEGORY_CALL)
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setLocalOnly(true)
            .setPriority(if (ringing && !passive) Notification.PRIORITY_HIGH else Notification.PRIORITY_DEFAULT)
        if (passive) {
            // Child with summary-only alert behaviour suppresses peeking/sound even on a
            // user-customized channel. The passive CallStyle remains actionable in shade.
            builder.setGroup("darkline-passive-call").setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
        }
        if (end != null) {
            // Android rejects CallStyle outside an authorized FSI or a real foreground-service/
            // user-initiated-job notification. InCallService is bound, not a foreground service.
            // Never attach an FSI merely to qualify for CallStyle when the user denied access:
            // use a normal, private CATEGORY_CALL notification with explicit scoped actions.
            if (Build.VERSION.SDK_INT >= 31 && useFullScreen && answer != null) {
                val who = Person.Builder().setName(identity.title).build()
                builder.setStyle(Notification.CallStyle.forIncomingCall(who, end, answer))
            } else {
                if (answer != null) builder.addAction(Notification.Action.Builder(null, c.tr("Answer","Ответить"), answer).build())
                builder.addAction(Notification.Action.Builder(null,
                    if (ringing) c.tr("Decline","Отклонить") else c.tr("End","Завершить"), end).build())
            }
        }
        // The OS chooses how many action buttons are visible in each compact/expanded
        // presentation. Answer/decline remain first in the ordinary compact fallback and
        // the full in-call screen always offers its available response/silence controls.
        if (quiet != null) builder.addAction(Notification.Action.Builder(null, c.tr("Silence","Без звука"), quiet).build())
        if (reply != null) builder.addAction(Notification.Action.Builder(null, c.tr("Reply with message","Ответить сообщением"), reply).build())
        if (useFullScreen) builder.setFullScreenIntent(openPending(call, fullscreen = true), true)
        // The elapsed time is derived once by the live runtime. NotificationManager maintains
        // chronometer display from its reference time independently of caller identity.
        if (call.state == Call.STATE_ACTIVE) {
            val elapsed = SystemClock.elapsedRealtime()
            val anchor = call.connectedElapsed?.takeIf { it in 0L..elapsed }
            if (anchor != null) builder.setWhen(System.currentTimeMillis() - (elapsed - anchor))
                .setUsesChronometer(true).setShowWhen(true)
        }
        return builder.build()
    }

    private fun action(id: String, verb: String): PendingIntent {
        val intent = Intent(c, CallActionReceiver::class.java).setAction(verb)
            .setData(Uri.Builder().scheme("darkline-local").authority("call").appendPath(id).build())
        return PendingIntent.getBroadcast(c, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    companion object {
        private const val NOTIFICATION_ID = 1909
        /** Called from the main-thread Session only after Telecom confirms no call and no bound service. */
        internal fun cancelOrphan(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            val cleared = manager?.let { runCatching { it.cancel(NOTIFICATION_ID) }.isSuccess }
            DiagnosticRuntime.operation(DE.NOTIFICATION_CANCEL).mark(DS.CLEAR,
                if (cleared == true) DO.OK else if (cleared == false) DO.FAILED else DO.UNKNOWN)
        }
        private const val CONTENT_REQUEST = 1909
        private const val FULLSCREEN_REQUEST = 1910
        private const val REPLY_REQUEST = 1911
    }
}

class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val verb = intent.action ?: return
        if (verb !in setOf("answer", "reject", "end", "quiet")) return
        val path = intent.data?.takeIf {
            it.scheme == "darkline-local" && it.authority == "call" && it.pathSegments.size == 1 &&
                it.query == null && it.fragment == null
        } ?: return
        val id = path.lastPathSegment ?: return
        // The actual service revalidates the current ephemeral call ID, state and role before
        // dispatch. A cold/old notification cannot create or target a new call.
        val service = Session.service
        if (service != null) service.apply(id, verb)
        else DiagnosticRuntime.operation(DE.CALL_COMMAND).mark(DS.SAFETY, DO.BLOCKED, reason = DR.NOT_AVAILABLE)
    }
}
