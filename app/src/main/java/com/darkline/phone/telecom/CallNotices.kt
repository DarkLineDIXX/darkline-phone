// SPDX-License-Identifier: GPL-3.0-only
@file:Suppress("DEPRECATION")
package com.darkline.phone.telecom

import android.annotation.SuppressLint
import android.app.*
import android.content.*
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.telecom.Call
import com.darkline.phone.diagnostics.DiagnosticEvent as DE
import com.darkline.phone.diagnostics.DiagnosticStage as DS
import com.darkline.phone.diagnostics.DiagnosticOutcome as DO
import com.darkline.phone.diagnostics.DiagnosticReason as DR
import com.darkline.phone.diagnostics.DiagnosticRuntime

/** The notification contains no private call information, including the CallStyle person. */
internal class CallNotices(
    private val c: Context,
    private val onIncomingStatus: (String, IncomingNoticeStatus) -> Unit = { _, _ -> },
) {
    private data class RenderKey(
        val callId: String, val state: Int, val count: Int, val connectedElapsed: Long?,
        val channel: String, val usable: Boolean, val fsi: Boolean,
        val channelImportance: Int?, val fsiPermission: Boolean, val dndSuppressed: Boolean,
    )
    private val nm = c.getSystemService(NotificationManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var desired: Pair<LiveCall, Int>? = null
    private val tracker = NoticeSubmissionTracker<RenderKey>()
    private var lastChannel: String? = null
    private var submittedCallId: String? = null
    private var submittedIntents: Set<PendingIntent> = emptySet()
    private var retry: Runnable? = null
    // Never claim delivery: a successful notify() only submits to Android.
    private fun report(call: LiveCall, status: IncomingNoticeStatus) {
        if (call.state == Call.STATE_RINGING) runCatching { onIncomingStatus(call.id, status) }
    }

    @SuppressLint("MissingPermission")
    fun render(call: LiveCall?, count: Int = if (call == null) 0 else 1) {
        if (call == null || call.state == Call.STATE_DISCONNECTED) {
            val hadNotice = desired != null || submittedCallId != null
            desired = null
            cancelRetry()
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
        desired = call to count.coerceAtLeast(1)
        CallAlertCapabilities.ensureChannels(c)
        val gate = CallAlertCapabilities.inspect(c)
        val ringing = call.state == Call.STATE_RINGING
        // The official Telecom suppression extra explicitly means do not interrupt. Retain
        // only a passive shade entry, never move around a user's blocked incoming channel.
        val passive = ringing && call.dndSuppressed == true
        val channel = if (ringing && !passive) CallAlertCapabilities.INCOMING_CHANNEL else CallAlertCapabilities.ACTIVE_CHANNEL
        val usable = if (ringing) gate.incomingUsable && (!passive || gate.activeUsable) else gate.activeUsable
        val fsi = ringing && !passive && gate.incomingFullScreen
        val key = RenderKey(call.id, call.state, count.coerceAtLeast(1), call.connectedElapsed, channel, usable, fsi,
            if (ringing && !passive) gate.incomingImportance else gate.activeImportance, gate.fullScreenAllowed, passive)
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
            if (fsi) DO.OK else DO.BLOCKED, capability = fsi,
            reason = when {
                passive -> DR.DND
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
        val posted = runCatching {
            val notification = buildNotification(call, channel, count, fsi)
            prepared = notification
            manager.notify(NOTIFICATION_ID, notification)
            submittedToSystem = true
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
            lastChannel = channel
            report(call, IncomingNoticeStatus.Submitted)
            cancelRetry()
        } else {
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
    }

    private fun cancelRetry() { retry?.let { handler.removeCallbacks(it) }; retry = null }

    private fun openIntent(call: LiveCall, fullscreen: Boolean): Intent =
        InCallActivity.intent(c, false)
            .setData(Uri.Builder().scheme("darkline-local").authority("call-screen").appendPath(call.id).build())
            .putExtra("expectedCallId", call.id)
            .apply { if (fullscreen) addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION or Intent.FLAG_ACTIVITY_NEW_TASK) }

    /**
     * Notification taps remain ordinary content intents. For the actual, authorized ringing
     * FullScreenIntent on target Android 15+, explicitly grant only this private Activity intent
     * creator's applicable background launch privileges. Android NotificationManager still
     * decides whether it may show a heads-up notification or launch the Activity on a dark screen.
     * No broad overlay, exported activity, synthetic call, or background start service.
     */
    private fun openPending(call: LiveCall, fullscreen: Boolean): PendingIntent {
        val intent = openIntent(call, fullscreen)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return if (fullscreen && Build.VERSION.SDK_INT >= 35) {
            val opts = ActivityOptions.makeBasic().apply {
                setPendingIntentCreatorBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            }
            PendingIntent.getActivity(c, FULLSCREEN_REQUEST, intent, flags, opts.toBundle())
        } else PendingIntent.getActivity(c, if (fullscreen) FULLSCREEN_REQUEST else CONTENT_REQUEST, intent, flags)
    }

    internal fun buildNotification(
        call: LiveCall,
        channel: String,
        count: Int = 1,
        fullScreenAllowed: Boolean = CallAlertCapabilities.inspect(c).incomingFullScreen,
    ): Notification {
        val ringing = call.state == Call.STATE_RINGING
        val passive = ringing && call.dndSuppressed == true
        val genericIdentity = c.tr("Phone call", "Телефонный вызов")
        val open = openPending(call, fullscreen = false)
        val state = callState(c, call.state)
        val status = if (count > 1) "$state · ${c.tr("Calls", "Вызовов")}: $count" else state
        val useFullScreen = ringing && !passive && channel == CallAlertCapabilities.INCOMING_CHANNEL && fullScreenAllowed
        val allowEnd = CallRuntimePolicy.permitted(CallCommand.End, call.state)
        val end = if (ringing || allowEnd) action(call.id, if (ringing) "reject" else "end") else null
        val answer = if (ringing) action(call.id, "answer") else null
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
        val publicVersion = publicBuilder.build()
        val builder = Notification.Builder(c, channel)
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setContentTitle(genericIdentity).setContentText(status)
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
                val who = Person.Builder().setName(genericIdentity).build()
                builder.setStyle(Notification.CallStyle.forIncomingCall(who, end, answer))
            } else {
                if (answer != null) builder.addAction(Notification.Action.Builder(null, c.tr("Answer","Ответить"), answer).build())
                builder.addAction(Notification.Action.Builder(null,
                    if (ringing) c.tr("Decline","Отклонить") else c.tr("End","Завершить"), end).build())
            }
        }
        if (useFullScreen) builder.setFullScreenIntent(openPending(call, fullscreen = true), true)
        // The elapsed time is derived once by the live runtime. NotificationManager maintains
        // chronometer display from its reference time; never use caller address/name for metadata.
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
    }
}

class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val verb = intent.action ?: return
        if (verb !in setOf("answer", "reject", "end")) return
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
