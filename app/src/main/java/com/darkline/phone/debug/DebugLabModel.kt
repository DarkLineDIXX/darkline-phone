// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.debug

import android.content.Context
import android.telecom.Call
import android.telecom.VideoProfile
import com.darkline.phone.telecom.AudioPort
import com.darkline.phone.telecom.CallerPresentation
import com.darkline.phone.telecom.ConferenceParticipant
import com.darkline.phone.telecom.LiveCall
import com.darkline.phone.telecom.LiveSnapshot

/** Exact raw keypad token only: no trimming, prefix, wildcard or normalized telephone match. */
internal object DebugLabCode {
    const val VALUE = "123456789"
    fun matches(raw: String): Boolean = raw == VALUE
    // Preserve the previously advertised code for existing and fresh installations. Users can
    // explicitly disable this shortcut in settings while the lab remains accessible via About.
    fun enabled(context: Context): Boolean = context.applicationContext
        .getSharedPreferences("darkline_debug", Context.MODE_PRIVATE).getBoolean("keypad_shortcut", true)
    fun setEnabled(context: Context, value: Boolean) {
        context.applicationContext.getSharedPreferences("darkline_debug", Context.MODE_PRIVATE)
            .edit().putBoolean("keypad_shortcut", value).apply()
    }
    fun active(context: Context, raw: String): Boolean = matches(raw) && enabled(context)
}

/** All data is fictional and held in memory. Never pass these fields to Telecom, providers or logs. */
internal data class DebugContact(
    val name: String = "Alex Example",
    val number: String = "+1 202 555 0100",
    val company: String = "Example Studio",
    val label: String = "Test fixture",
    val country: String = "Test region",
    val initials: String = "AE",
    val account: String = "SIM 1",
    val secondaryName: String = "Sam Example",
    val secondaryNumber: String = "+1 202 555 0101",
    val secondaryAccount: String = "SIM 2",
) {
    fun bounded(): DebugContact = copy(
        name = clean(name, 80), number = clean(number, 64), company = clean(company, 64),
        label = clean(label, 64), country = clean(country, 48), initials = clean(initials, 4),
        account = clean(account, 32), secondaryName = clean(secondaryName, 80),
        secondaryNumber = clean(secondaryNumber, 64), secondaryAccount = clean(secondaryAccount, 32),
    )
    private fun clean(value: String, max: Int) = value.filterNot(Char::isISOControl).take(max).trim()
}

internal enum class DebugScenario {
    INCOMING, UNKNOWN, HIDDEN, VIDEO_INCOMING, LOCKED_INCOMING, OUTGOING, CONNECTING,
    CHOOSE_SIM, ACTIVE, HELD, CALL_WAITING, TWO_CALLS, CONFERENCE, DTMF_WAIT, ROUTE_ERROR,
    MISSED, REJECTED, BUSY, NO_SIM, NO_ROLE, ENDED,
    ACTIVE_VIDEO, ACTIVE_NO_HOLD, ACTIVE_NO_AUDIO_ROUTE, ACTIVE_NO_ADD, TWO_CALLS_NO_MERGE,
    DISCONNECTING, ACTIVE_UNKNOWN_LINE, WAITING_LOCKED
}

internal enum class DebugEvent {
    STARTED, CONNECTED, REJECTED, ENDED, SILENCED, MUTED, UNMUTED, HELD, RESUMED,
    MERGED, SWAPPED, DTMF, DTMF_CONTINUED, DTMF_CANCELLED, ROUTE, ROUTE_ERROR, REMOTE_ENDED,
    LINE_SELECTED, ADDED_CALL, WAITING, MISSED, BUSY, NO_SIM, NO_ROLE, BLOCKED, SMS_REPLY_TESTED, PROXIMITY_NEAR, PROXIMITY_FAR
}

internal data class DebugLabState(
    val snapshot: LiveSnapshot,
    val locked: Boolean = false,
    val events: List<DebugEvent> = listOf(DebugEvent.STARTED),
    val mergeAllowed: Boolean = true,
    val addAllowed: Boolean = true,
    val generation: Int = 0,
    val nextOrdinal: Int = 2,
    val quietRingingIds: Set<String> = emptySet(),
    val ringingDeadlines: Map<String, Long> = emptyMap(),
    val endedDurationSeconds: Long? = null,
) {
    val latest: DebugEvent get() = events.last()
    fun event(value: DebugEvent, snapshot: LiveSnapshot = this.snapshot, locked: Boolean = this.locked): DebugLabState {
        val ringing = snapshot.calls.filter { it.state == Call.STATE_RINGING }.mapTo(mutableSetOf()) { it.id }
        return copy(snapshot = snapshot, locked = locked, events = (events + value).takeLast(16),
            quietRingingIds = quietRingingIds.intersect(ringing),
            ringingDeadlines = ringingDeadlines.filterKeys { it in ringing })
    }
}

/** Pure simulated transitions. This class never reads or mutates the live Session. */
internal object DebugLabEngine {
    private const val MAIN = "debug-primary"
    private const val SECOND = "debug-secondary"
    private const val CONFERENCE = "debug-conference"
    const val RING_LIMIT_MS = 30_000L
    private fun fixtureId(prefix: String, generation: Int, ordinal: Int) = "$prefix-$generation-$ordinal"
    private fun deadline(elapsedNow: Long?): Long? =
        elapsedNow?.takeIf { it in 0L..(Long.MAX_VALUE - RING_LIMIT_MS) }?.plus(RING_LIMIT_MS)

    fun start(scenario: DebugScenario, input: DebugContact, now: Long,
              ports: List<AudioPort>, elapsedNow: Long? = null, generation: Int = 0): DebugLabState {
        val contact = input.bounded()
        val main = person(contact, fixtureId(MAIN, generation, 0), Call.STATE_RINGING, now)
        val secondary = person(contact, fixtureId(SECOND, generation, 1), Call.STATE_HOLDING, now, secondary = true)
            .copy(since = now, connectedElapsed = elapsedNow)
        val base = LiveSnapshot(listOf(main), ports = ports, selectedPort = ports.firstOrNull()?.key, canAdd = true)
        val created = when (scenario) {
            DebugScenario.INCOMING -> DebugLabState(base)
            DebugScenario.UNKNOWN -> DebugLabState(base.copy(calls = listOf(main.copy(name = null, knownContactName = null))))
            DebugScenario.HIDDEN -> DebugLabState(base.copy(calls = listOf(main.copy(number = null, name = null, presentation = CallerPresentation.Restricted, knownContactName = null, canRespondViaText = false))))
            DebugScenario.VIDEO_INCOMING -> DebugLabState(base.copy(calls = listOf(main.copy(videoSession = true, videoState = VideoProfile.STATE_BIDIRECTIONAL))))
            DebugScenario.LOCKED_INCOMING -> DebugLabState(base, locked = true)
            DebugScenario.OUTGOING -> state(base, main.copy(state = Call.STATE_DIALING))
            DebugScenario.CONNECTING -> state(base, main.copy(state = Call.STATE_CONNECTING))
            DebugScenario.CHOOSE_SIM -> state(base, main.copy(state = Call.STATE_SELECT_PHONE_ACCOUNT, account = null))
            DebugScenario.ACTIVE -> state(base, main.copy(state = Call.STATE_ACTIVE, since = now, connectedElapsed = elapsedNow))
            DebugScenario.HELD -> state(base, main.copy(state = Call.STATE_HOLDING, since = now, connectedElapsed = elapsedNow))
            DebugScenario.CALL_WAITING -> DebugLabState(base.copy(calls = listOf(main.copy(state = Call.STATE_ACTIVE, since = now, connectedElapsed = elapsedNow), secondary.copy(state = Call.STATE_RINGING, since = 0L, connectedElapsed = null)), canAdd = false))
            DebugScenario.TWO_CALLS -> DebugLabState(base.copy(calls = listOf(main.copy(state = Call.STATE_ACTIVE, since = now, connectedElapsed = elapsedNow, swap = true, merge = true), secondary.copy(swap = true, merge = true)), canAdd = false))
            DebugScenario.CONFERENCE -> state(base, conference(fixtureId(CONFERENCE, generation, 0), now, elapsedNow, listOf(main, secondary)))
            DebugScenario.DTMF_WAIT -> state(base, main.copy(state = Call.STATE_ACTIVE, since = now, connectedElapsed = elapsedNow, postDialWait = true))
            DebugScenario.ROUTE_ERROR -> DebugLabState(base.copy(calls = listOf(main.copy(state = Call.STATE_ACTIVE, since = now, connectedElapsed = elapsedNow)), routeError = true))
            DebugScenario.MISSED -> DebugLabState(base.copy(calls = emptyList()), events = listOf(DebugEvent.MISSED))
            DebugScenario.REJECTED -> DebugLabState(base.copy(calls = emptyList()), events = listOf(DebugEvent.REJECTED))
            DebugScenario.BUSY -> DebugLabState(base.copy(calls = emptyList()), events = listOf(DebugEvent.BUSY))
            DebugScenario.NO_SIM -> DebugLabState(base.copy(calls = emptyList()), events = listOf(DebugEvent.NO_SIM))
            DebugScenario.NO_ROLE -> DebugLabState(base.copy(calls = emptyList()), events = listOf(DebugEvent.NO_ROLE))
            DebugScenario.ENDED -> DebugLabState(base.copy(calls = emptyList()), events = listOf(DebugEvent.ENDED))
            DebugScenario.ACTIVE_VIDEO -> state(base, main.copy(state = Call.STATE_ACTIVE, since = now,
                connectedElapsed = elapsedNow, videoSession = true, videoState = VideoProfile.STATE_BIDIRECTIONAL))
            DebugScenario.ACTIVE_NO_HOLD -> state(base, main.copy(state = Call.STATE_ACTIVE, since = now, connectedElapsed = elapsedNow, hold = false))
            DebugScenario.ACTIVE_NO_AUDIO_ROUTE -> DebugLabState(base.copy(calls = listOf(main.copy(state = Call.STATE_ACTIVE,
                since = now, connectedElapsed = elapsedNow)), ports = emptyList(), selectedPort = null, routeError = true))
            DebugScenario.ACTIVE_NO_ADD -> DebugLabState(base.copy(calls = listOf(main.copy(state = Call.STATE_ACTIVE,
                since = now, connectedElapsed = elapsedNow)), canAdd = false), addAllowed = false)
            DebugScenario.TWO_CALLS_NO_MERGE -> DebugLabState(base.copy(calls = listOf(main.copy(state = Call.STATE_ACTIVE,
                since = now, connectedElapsed = elapsedNow, merge = false, swap = true), secondary.copy(merge = false, swap = true)), canAdd = false), mergeAllowed = false)
            DebugScenario.DISCONNECTING -> state(base, main.copy(state = Call.STATE_DISCONNECTING))
            DebugScenario.ACTIVE_UNKNOWN_LINE -> state(base, main.copy(state = Call.STATE_ACTIVE, since = now,
                connectedElapsed = elapsedNow, account = null))
            DebugScenario.WAITING_LOCKED -> DebugLabState(base.copy(calls = listOf(main.copy(state = Call.STATE_ACTIVE,
                since = now, connectedElapsed = elapsedNow), secondary.copy(state = Call.STATE_RINGING, since = 0L, connectedElapsed = null)), canAdd = false), locked = true)
        }
        val starts = created.snapshot.calls.filter { it.state == Call.STATE_RINGING }
        return created.copy(generation = generation,
            snapshot = created.snapshot.copy(calls = capabilities(created.snapshot.calls, created.mergeAllowed)),
            ringingDeadlines = deadline(elapsedNow)?.let { due -> starts.associate { it.id to due } }.orEmpty())
    }

    private fun state(base: LiveSnapshot, call: LiveCall) = DebugLabState(base.copy(calls = listOf(call)))

    private fun person(contact: DebugContact, id: String, state: Int, now: Long, secondary: Boolean = false) = LiveCall(
        id = id, state = state, number = (if (secondary) contact.secondaryNumber else contact.number).ifBlank { null },
        name = (if (secondary) contact.secondaryName else contact.name).ifBlank { null },
        account = (if (secondary) contact.secondaryAccount else contact.account).ifBlank { null },
        hold = true, merge = false, swap = false, mute = true, conference = false,
        since = if (state == Call.STATE_ACTIVE) now else 0L, postDialWait = false,
        videoState = VideoProfile.STATE_AUDIO_ONLY, videoSession = false,
        presentation = CallerPresentation.Allowed, knownContactName = (if (secondary) contact.secondaryName else contact.name).ifBlank { null },
        canRespondViaText = (if (secondary) contact.secondaryNumber else contact.number).isNotBlank(),
    )

    private fun conference(id: String, now: Long, elapsedNow: Long?, members: List<LiveCall>) = LiveCall(
        id = id, state = Call.STATE_ACTIVE, number = null, name = null, account = null,
        hold = true, merge = false, swap = false, mute = true, conference = true, since = now,
        postDialWait = false, videoState = VideoProfile.STATE_AUDIO_ONLY, videoSession = false, connectedElapsed = elapsedNow,
        participants = members.map { member -> ConferenceParticipant(
            if (member.presentation == CallerPresentation.Allowed) member.knownContactName ?: member.name else null,
            Call.STATE_ACTIVE) },
    )

    private fun capabilities(calls: List<LiveCall>, mergeAllowed: Boolean): List<LiveCall> {
        val pair = calls.size == 2 && calls.any { it.state == Call.STATE_ACTIVE } && calls.any { it.state == Call.STATE_HOLDING }
        return calls.map { call ->
            call.copy(merge = pair && mergeAllowed, swap = pair,
                mergeTargets = if (pair && mergeAllowed) calls.filter { it.id != call.id }.map { it.id } else emptyList())
        }
    }

    private fun terminate(current: DebugLabState, call: LiveCall, result: DebugEvent, elapsedNow: Long?): DebugLabState {
        val remaining = current.snapshot.calls.filterNot { it.id == call.id }
        val duration = if (remaining.isEmpty()) call.connectedElapsed?.let { start ->
            elapsedNow?.takeIf { start >= 0L && it >= start }?.let { (it - start) / 1_000L }
        } else null
        return current.event(result, current.snapshot.copy(
            calls = capabilities(remaining, current.mergeAllowed), canAdd = current.addAllowed && remaining.size == 1))
            .copy(endedDurationSeconds = duration)
    }

    /** Distinct ringing calls have fixed elapsed-time deadlines; quieting never extends a deadline. */
    fun expireRinging(current: DebugLabState, elapsedNow: Long): DebugLabState {
        val due = current.snapshot.calls.firstOrNull {
            it.state == Call.STATE_RINGING && current.ringingDeadlines[it.id]?.let { deadline -> elapsedNow >= deadline } == true
        } ?: return current
        return terminate(current, due, DebugEvent.MISSED, elapsedNow)
    }

    /** Synthetic signal eligibility; no live audio route, contact, or carrier capability access. */
    fun signalRingingId(current: DebugLabState): String? =
        current.snapshot.calls.firstOrNull { it.state == Call.STATE_RINGING && it.id !in current.quietRingingIds }?.id

    fun action(current: DebugLabState, id: String, action: String, now: Long, elapsedNow: Long? = null): DebugLabState {
        val snap = current.snapshot
        val call = snap.calls.find { it.id == id } ?: return current
        fun replace(new: LiveCall, event: DebugEvent, holdOthers: Boolean = false): DebugLabState {
            val changed = snap.calls.map { other ->
                if (other.id == id) new
                else if (holdOthers && other.state == Call.STATE_ACTIVE) other.copy(state = Call.STATE_HOLDING)
                else other
            }
            return current.event(event, snap.copy(calls = capabilities(changed, current.mergeAllowed), canAdd = current.addAllowed && changed.size == 1))
        }
        if (action == "merge" || action.startsWith("merge:")) {
            val target = action.substringAfter(':', "")
            val eligible = call.mergeTargets
            val matches = if (action == "merge") eligible.size == 1 else target in eligible
            if (!call.merge || !matches || snap.calls.size != 2 ||
                call.state !in setOf(Call.STATE_ACTIVE, Call.STATE_HOLDING)) return current
            return current.event(DebugEvent.MERGED, snap.copy(calls = listOf(
                conference(fixtureId(CONFERENCE, current.generation, current.nextOrdinal), now, elapsedNow, snap.calls)),
                canAdd = current.addAllowed)).copy(nextOrdinal = current.nextOrdinal + 1)
        }
        return when (action) {
            "answer", "answer-video" -> if (call.state == Call.STATE_RINGING && (action != "answer-video" || call.videoSession)) {
                val video = action == "answer-video" && call.videoSession
                replace(call.copy(state = Call.STATE_ACTIVE, since = now, connectedElapsed = elapsedNow, videoSession = video,
                    videoState = if (video) VideoProfile.STATE_BIDIRECTIONAL else VideoProfile.STATE_AUDIO_ONLY), DebugEvent.CONNECTED, true)
            } else current
            "quiet" -> if (call.state == Call.STATE_RINGING && id !in current.quietRingingIds)
                current.event(DebugEvent.SILENCED).copy(quietRingingIds = current.quietRingingIds + id) else current
            "block-fixture", "miss-fixture", "reply-fixture" -> {
                if (call.state != Call.STATE_RINGING || (action == "reply-fixture" && !call.canRespondViaText)) return current
                val event = when(action) {
                    "block-fixture" -> DebugEvent.BLOCKED
                    "miss-fixture" -> DebugEvent.MISSED
                    else -> DebugEvent.SMS_REPLY_TESTED
                }
                terminate(current, call, event, elapsedNow)
            }
            "reject", "end", "remote-end" -> {
                if (action == "reject" && call.state != Call.STATE_RINGING) return current
                if (action == "end" && call.state !in setOf(Call.STATE_SELECT_PHONE_ACCOUNT, Call.STATE_DIALING,
                        Call.STATE_CONNECTING, Call.STATE_ACTIVE, Call.STATE_HOLDING)) return current
                val result = when {
                    action == "reject" -> DebugEvent.REJECTED
                    action == "remote-end" && call.state == Call.STATE_RINGING -> DebugEvent.MISSED
                    action == "remote-end" -> DebugEvent.REMOTE_ENDED
                    else -> DebugEvent.ENDED
                }
                terminate(current, call, result, elapsedNow)
            }
            "mute" -> if (call.mute && call.state in setOf(Call.STATE_ACTIVE, Call.STATE_HOLDING,
                Call.STATE_DIALING, Call.STATE_CONNECTING)) current.event(if (snap.muted) DebugEvent.UNMUTED else DebugEvent.MUTED, snap.copy(muted = !snap.muted)) else current
            "hold" -> if (call.hold && call.state == Call.STATE_ACTIVE)
                replace(call.copy(state = Call.STATE_HOLDING, participants = call.participants.map { it.copy(state = Call.STATE_HOLDING) }), DebugEvent.HELD) else current
            "resume" -> if (call.hold && call.state == Call.STATE_HOLDING)
                replace(call.copy(state = Call.STATE_ACTIVE, since = call.since.takeIf { it > 0L } ?: now,
                    connectedElapsed = call.connectedElapsed ?: elapsedNow, participants = call.participants.map { it.copy(state = Call.STATE_ACTIVE) }), DebugEvent.RESUMED, true) else current
            "swap" -> if (call.swap && snap.calls.size == 2) {
                current.event(DebugEvent.SWAPPED, snap.copy(calls = capabilities(snap.calls.map {
                    when (it.state) {
                        Call.STATE_ACTIVE -> it.copy(state = Call.STATE_HOLDING)
                        Call.STATE_HOLDING -> it.copy(state = Call.STATE_ACTIVE, since = it.since.takeIf { time -> time > 0 } ?: now, connectedElapsed = it.connectedElapsed ?: elapsedNow)
                        else -> it
                    }
                }, current.mergeAllowed)))
            } else current
            "continue-dtmf", "cancel-dtmf" -> if (call.postDialWait && call.state == Call.STATE_ACTIVE)
                replace(call.copy(postDialWait = false), if (action == "continue-dtmf") DebugEvent.DTMF_CONTINUED else DebugEvent.DTMF_CANCELLED) else current
            else -> current
        }
    }

    fun digit(current: DebugLabState, id: String, digit: String): DebugLabState =
        if (digit.length == 1 && digit[0] in "0123456789*#" &&
            current.snapshot.calls.any { it.id == id && it.state == Call.STATE_ACTIVE })
            current.event(DebugEvent.DTMF) else current

    /** Simulated proximity only; never obtains a platform sensor or wake lock. */
    fun proximityProtected(current: DebugLabState, near: Boolean): Boolean = near &&
        current.snapshot.selectedPort == "debug-earpiece" && current.snapshot.calls.any {
            !it.videoSession && it.state in setOf(Call.STATE_ACTIVE, Call.STATE_DIALING, Call.STATE_CONNECTING)
        }

    fun route(current: DebugLabState, key: String): DebugLabState =
        if (current.snapshot.ports.any { it.key == key })
            current.event(DebugEvent.ROUTE, current.snapshot.copy(selectedPort = key, routeError = false))
        else current.event(DebugEvent.ROUTE_ERROR, current.snapshot.copy(routeError = true))

    fun line(current: DebugLabState, id: String, account: String): DebugLabState {
        val call = current.snapshot.calls.find { it.id == id && it.state == Call.STATE_SELECT_PHONE_ACCOUNT } ?: return current
        return current.event(DebugEvent.LINE_SELECTED, current.snapshot.copy(calls = current.snapshot.calls.map {
            if (it.id == call.id) it.copy(account = account.take(32), state = Call.STATE_DIALING) else it
        }))
    }

    fun connect(current: DebugLabState, now: Long, elapsedNow: Long? = null): DebugLabState {
        val call = current.snapshot.calls.find { it.state in setOf(Call.STATE_DIALING, Call.STATE_CONNECTING) } ?: return current
        return current.event(DebugEvent.CONNECTED, current.snapshot.copy(calls = capabilities(current.snapshot.calls.map {
            when {
                it.id == call.id -> it.copy(state = Call.STATE_ACTIVE, since = now, connectedElapsed = elapsedNow)
                it.state == Call.STATE_ACTIVE -> it.copy(state = Call.STATE_HOLDING)
                else -> it
            }
        }, current.mergeAllowed)))
    }

    fun add(current: DebugLabState, contact: DebugContact, incoming: Boolean, now: Long,
            elapsedNow: Long? = null): DebugLabState {
        val snapshot = current.snapshot
        if ((!incoming && !snapshot.canAdd) || snapshot.calls.size != 1 || snapshot.calls.single().state !in setOf(Call.STATE_ACTIVE, Call.STATE_HOLDING)) return current
        val first = snapshot.calls.single()
        val secondary = !first.id.startsWith(SECOND)
        val id = fixtureId(if (secondary) SECOND else MAIN, current.generation, current.nextOrdinal)
        val add = person(contact.bounded(), id, if (incoming) Call.STATE_RINGING else Call.STATE_DIALING, now, secondary = secondary)
        val held = if (incoming) first else first.copy(state = Call.STATE_HOLDING)
        val result = current.event(if (incoming) DebugEvent.WAITING else DebugEvent.ADDED_CALL,
            snapshot.copy(calls = listOf(held, add), canAdd = false))
        val due = if (incoming) deadline(elapsedNow) else null
        return result.copy(nextOrdinal = current.nextOrdinal + 1,
            ringingDeadlines = if (due != null) result.ringingDeadlines + (id to due) else result.ringingDeadlines)
    }
}
