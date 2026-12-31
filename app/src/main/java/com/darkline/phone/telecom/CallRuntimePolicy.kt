// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.app.NotificationManager
import android.telecom.Call
import android.telecom.DisconnectCause
import android.telecom.TelecomManager

/** A lack of callbacks is not proof that no call is in progress. */
internal enum class CallAvailability { Unknown, Recovering, Ready }
internal enum class CallerPresentation { Allowed, Restricted, Unknown }
internal enum class EndReason { Ended, Busy, Missed, Rejected, Canceled, Error, Restricted, Unknown }
internal data class EndedCall(val reason: EndReason, val atElapsed: Long, val durationSeconds: Long? = null)
internal enum class CallOperationError { Unavailable, Rejected, Timeout }
internal enum class IncomingNoticeStatus { NotAttempted, Submitted, Blocked, Failed }
internal data class IncomingObservation(
    val atElapsed: Long,
    val silentRingingRequested: Boolean?,
    val notification: IncomingNoticeStatus,
    val dndSuppressed: Boolean? = null,
)

internal enum class CallCommand(val wire: String) {
    Answer("answer"), AnswerVideo("answer-video"), Reject("reject"), End("end"), Hold("hold"),
    Resume("resume"), Merge("merge"), Swap("swap"), Mute("mute"), Quiet("quiet"), Reply("reply"),
    ContinueDtmf("continue-dtmf"), CancelDtmf("cancel-dtmf"), SelectLine("select-line");
}
internal data class ParsedCallCommand(val command: CallCommand, val targetId: String? = null)

/** Closed command vocabulary. Explicit merge targets are matched to current Telecom call IDs later. */
internal object CallRuntimePolicy {
    /** Cold restart/rebind: do not clear an orphan notification from an unknown or live call. */
    fun orphanNoticeMayBeCleared(serviceBound: Boolean, telecomInCall: Boolean?): Boolean =
        !serviceBound && telecomInCall == false

    fun parseAction(action: String): ParsedCallCommand? {
        if (action.startsWith("merge:")) {
            val target = action.substringAfter(':')
            return target.takeIf { it.isNotBlank() && it.length <= 80 && it.none(Char::isISOControl) && ':' !in it }
                ?.let { ParsedCallCommand(CallCommand.Merge, it) }
        }
        return CallCommand.entries.firstOrNull { it.wire == action && it !in setOf(CallCommand.SelectLine, CallCommand.Reply) }
            ?.let { ParsedCallCommand(it) }
    }

    fun permitted(command: CallCommand, state: Int, hold: Boolean = false, merge: Boolean = false,
                  swap: Boolean = false, mute: Boolean = false, video: Boolean = false, waiting: Boolean = false): Boolean =
        when(command) {
            CallCommand.Answer, CallCommand.Reject, CallCommand.Quiet, CallCommand.Reply -> state == Call.STATE_RINGING
            CallCommand.AnswerVideo -> state == Call.STATE_RINGING && video
            CallCommand.End -> state in setOf(Call.STATE_NEW, Call.STATE_SELECT_PHONE_ACCOUNT, Call.STATE_DIALING,
                Call.STATE_CONNECTING, Call.STATE_ACTIVE, Call.STATE_HOLDING, Call.STATE_PULLING_CALL)
            CallCommand.Hold -> state == Call.STATE_ACTIVE && hold
            CallCommand.Resume -> state == Call.STATE_HOLDING && hold
            CallCommand.Merge -> merge && state in setOf(Call.STATE_ACTIVE, Call.STATE_HOLDING)
            CallCommand.Swap -> swap && state in setOf(Call.STATE_ACTIVE, Call.STATE_HOLDING)
            CallCommand.Mute -> mute && state in setOf(Call.STATE_ACTIVE, Call.STATE_HOLDING, Call.STATE_DIALING, Call.STATE_CONNECTING)
            CallCommand.ContinueDtmf, CallCommand.CancelDtmf -> waiting && state == Call.STATE_ACTIVE
            CallCommand.SelectLine -> state == Call.STATE_SELECT_PHONE_ACCOUNT
        }

    /** Only a current state/topology/mute callback can retire the pending UI operation. A timeout
     * is handled separately, and is not an inferred successful command. */
    fun pendingFinished(command: CallCommand, beforeState: Int, nowState: Int?, beforeTopology: List<String>,
                        nowTopology: List<String>, desiredMute: Boolean?, currentMute: Boolean): Boolean =
        if (nowState == null || nowState == Call.STATE_DISCONNECTED) true else when (command) {
            CallCommand.Mute -> desiredMute == currentMute || beforeState != nowState
            CallCommand.Merge, CallCommand.Swap -> beforeTopology != nowTopology
            else -> beforeState != nowState
        }

    /** Never silently select the first member of an ambiguous conferenceable group. */
    fun mergeTarget(explicit: String?, candidates: List<String>): String? =
        if (explicit == null) candidates.distinct().singleOrNull()
        else explicit.takeIf { it in candidates }

    fun presentation(value: Int): CallerPresentation = when(value) {
        TelecomManager.PRESENTATION_ALLOWED -> CallerPresentation.Allowed
        TelecomManager.PRESENTATION_RESTRICTED -> CallerPresentation.Restricted
        else -> CallerPresentation.Unknown
    }

    /** Only stable public Android categories; no operator-supplied reason/description is exposed. */
    fun endReason(code: Int): EndReason = when(code) {
        DisconnectCause.LOCAL, DisconnectCause.REMOTE -> EndReason.Ended
        DisconnectCause.BUSY -> EndReason.Busy
        DisconnectCause.MISSED -> EndReason.Missed
        DisconnectCause.REJECTED -> EndReason.Rejected
        DisconnectCause.CANCELED -> EndReason.Canceled
        DisconnectCause.ERROR -> EndReason.Error
        DisconnectCause.RESTRICTED -> EndReason.Restricted
        else -> EndReason.Unknown
    }

    /** Map a confirmed wall-clock connect time into elapsedRealtime exactly once. A clock change
     * before the first observed callback makes a negative/out-of-boot interval unknown, not zero. */
    fun elapsedAnchor(connectWallMillis: Long, nowWallMillis: Long, nowElapsedMillis: Long): Long? {
        if (connectWallMillis <= 0L || nowElapsedMillis < 0L || connectWallMillis > nowWallMillis) return null
        val delta = nowWallMillis - connectWallMillis
        return if (delta >= 0L && delta <= nowElapsedMillis) nowElapsedMillis - delta else null
    }

    /** Keep two same-operator lines distinguishable without implying that list order is a SIM slot. */
    fun lineLabels(slots: List<Int?>, carriers: List<String?>, russian: Boolean): List<Pair<String, Int?>> {
        require(slots.size == carriers.size)
        val valid = slots.map { it?.takeIf { n -> n > 0 } }
        val counts = valid.filterNotNull().groupingBy { it }.eachCount()
        return valid.mapIndexed { index, possible ->
            val slot = possible?.takeIf { counts[it] == 1 }
            val suffix = if (index in 0..25) ('A' + index).toString() else (index + 1).toString()
            val prefix = if (slot != null) "SIM $slot" else if (russian) "Линия $suffix" else "Line $suffix"
            val label = carriers[index]?.takeIf { it.isNotBlank() && !it.equals(prefix, ignoreCase = true) }
            (if (label == null) prefix else "$prefix · $label") to slot
        }
    }

    fun trueDurationSeconds(anchor: Long?, nowElapsed: Long): Long? =
        anchor?.takeIf { it >= 0L && it <= nowElapsed }?.let { (nowElapsed - it) / 1_000L }
}

/** Capability checks derived from the current system state, not from a successful notify call. */
internal data class CallAlertCapabilities(
    val notificationsEnabled: Boolean,
    val incomingImportance: Int?,
    val activeImportance: Int?,
    val fullScreenAllowed: Boolean,
) {
    val incomingUsable get() = notificationsEnabled && incomingImportance?.let { it > NotificationManager.IMPORTANCE_NONE } == true
    val activeUsable get() = notificationsEnabled && activeImportance?.let { it > NotificationManager.IMPORTANCE_NONE } == true
    val incomingCanInterrupt get() = incomingUsable && incomingImportance?.let { it >= NotificationManager.IMPORTANCE_HIGH } == true
    /** A FullScreenIntent may be attached only if the channel and the Android permission permit it. */
    val incomingFullScreen get() = incomingCanInterrupt && fullScreenAllowed

    /** Compact mode never attaches a full-screen request. Android always controls actual rendering;
     * even the full-screen preference may appear as heads-up on an unlocked device. */
    fun requestFullScreen(mode: IncomingDisplayMode, ringing: Boolean, passive: Boolean): Boolean =
        mode == IncomingDisplayMode.FULL_SCREEN && ringing && !passive && incomingFullScreen

    companion object {
        const val INCOMING_CHANNEL = "incoming-calls-v1"
        const val ACTIVE_CHANNEL = "active-calls-v1"

        /** Idempotent channel creation; Android preserves the user's channel configuration. */
        fun ensureChannels(context: android.content.Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            listOf(
                Triple(INCOMING_CHANNEL, context.tr("Incoming calls", "Входящие вызовы"), NotificationManager.IMPORTANCE_HIGH),
                Triple(ACTIVE_CHANNEL, context.tr("Active calls", "Активные вызовы"), NotificationManager.IMPORTANCE_DEFAULT),
            ).forEach { (id, name, importance) ->
                runCatching {
                    if (nm.getNotificationChannel(id) == null) nm.createNotificationChannel(
                        android.app.NotificationChannel(id, name, importance).apply {
                            // Telecom rings; this dialer has not opted into IN_CALL_SERVICE_RINGING.
                            setSound(null, null)
                            enableVibration(false)
                            lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
                        }
                    )
                }
            }
        }

        fun inspect(context: android.content.Context): CallAlertCapabilities {
            val nm = context.getSystemService(NotificationManager::class.java)
                ?: return CallAlertCapabilities(false, null, null, false)
            val enabled = runCatching { nm.areNotificationsEnabled() &&
                (android.os.Build.VERSION.SDK_INT < 33 ||
                    context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED)
            }.getOrDefault(false)
            val incoming = runCatching { nm.getNotificationChannel(INCOMING_CHANNEL)?.importance }.getOrNull()
            val active = runCatching { nm.getNotificationChannel(ACTIVE_CHANNEL)?.importance }.getOrNull()
            val fsi = if (android.os.Build.VERSION.SDK_INT >= 34)
                runCatching { nm.canUseFullScreenIntent() }.getOrDefault(false)
            else context.checkSelfPermission(android.Manifest.permission.USE_FULL_SCREEN_INTENT) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            return CallAlertCapabilities(enabled, incoming, active, fsi)
        }
    }
}

/** Explicit user choice; no channel rewrites, extra runtime permission or background activity launch. */
internal enum class IncomingDisplayMode { FULL_SCREEN, COMPACT }

internal object IncomingDisplayPreferences {
    private const val PREFS = "call_display_v1"
    private const val MODE = "incoming_mode"

    fun mode(context: android.content.Context): IncomingDisplayMode = runCatching {
        val value = context.applicationContext.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            .getString(MODE, null)
        IncomingDisplayMode.entries.firstOrNull { it.name == value } ?: IncomingDisplayMode.FULL_SCREEN
    }.getOrDefault(IncomingDisplayMode.FULL_SCREEN)

    fun setMode(context: android.content.Context, mode: IncomingDisplayMode) {
        context.applicationContext.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            .edit().putString(MODE, mode.name).apply()
        Session.refreshIfBound(context)
    }
}

internal object CallPrivacy {
    fun showKnownContactOnLock(context: android.content.Context): Boolean = runCatching {
        context.applicationContext.getSharedPreferences("call_privacy_v1", android.content.Context.MODE_PRIVATE)
            .getBoolean("show_known_contact_on_lock", false)
    }.getOrDefault(false)

    /** Screenshots may be explicitly enabled for an unlocked foreground call only. */
    fun allowUnlockedCallScreenshots(context: android.content.Context): Boolean = runCatching {
        context.applicationContext.getSharedPreferences("call_privacy_v1", android.content.Context.MODE_PRIVATE)
            .getBoolean("allow_unlocked_call_screenshots", false)
    }.getOrDefault(false)

    fun setAllowUnlockedCallScreenshots(context: android.content.Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences("call_privacy_v1", android.content.Context.MODE_PRIVATE)
            .edit().putBoolean("allow_unlocked_call_screenshots", enabled).apply()
    }

    fun setShowKnownContactOnLock(context: android.content.Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences("call_privacy_v1", android.content.Context.MODE_PRIVATE)
            .edit().putBoolean("show_known_contact_on_lock", enabled).apply()
        Session.refreshIfBound(context)
    }
}

/** Pure bounded submission tracker: notification delivery must never be inferred from an attempt. */
internal class NoticeSubmissionTracker<K> {
    private var current: K? = null
    private var attempts = 0
    private var submitted = false
    fun observe(key: K): Boolean {
        if (current == key) return false
        current = key; attempts = 0; submitted = false
        return true
    }
    fun maySubmit(): Boolean = !submitted && attempts < 2
    fun begin(): Boolean {
        if (!maySubmit()) return false
        attempts++
        return true
    }
    fun completed(success: Boolean) { submitted = success }
    fun blocked() { submitted = false; attempts = 2 }
    fun reset() { current = null; attempts = 0; submitted = false }
}
