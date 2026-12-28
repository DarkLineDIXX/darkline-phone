// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.debug

import android.telecom.Call
import android.telecom.VideoProfile
import com.darkline.phone.telecom.AudioPort
import com.darkline.phone.telecom.LiveCall
import com.darkline.phone.telecom.LiveSnapshot

/** Exact raw keypad token only: no trimming, prefix, wildcard or normalized telephone match. */
internal object DebugLabCode {
    const val VALUE = "123456789"
    fun matches(raw: String): Boolean = raw == VALUE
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
    MISSED, REJECTED, BUSY, NO_SIM, NO_ROLE, ENDED
}

internal enum class DebugEvent {
    STARTED, CONNECTED, REJECTED, ENDED, SILENCED, MUTED, UNMUTED, HELD, RESUMED,
    MERGED, SWAPPED, DTMF, DTMF_CONTINUED, DTMF_CANCELLED, ROUTE, ROUTE_ERROR,
    LINE_SELECTED, ADDED_CALL, WAITING, MISSED, BUSY, NO_SIM, NO_ROLE
}

internal data class DebugLabState(
    val snapshot: LiveSnapshot,
    val locked: Boolean = false,
    val events: List<DebugEvent> = listOf(DebugEvent.STARTED),
) {
    val latest: DebugEvent get() = events.last()
    fun event(value: DebugEvent, snapshot: LiveSnapshot = this.snapshot, locked: Boolean = this.locked) =
        copy(snapshot = snapshot, locked = locked, events = (events + value).takeLast(16))
}

/** Pure simulated transitions. This class never reads or mutates the live Session. */
internal object DebugLabEngine {
    private const val MAIN = "debug-primary"
    private const val SECOND = "debug-secondary"
    private const val CONFERENCE = "debug-conference"

    fun start(scenario: DebugScenario, input: DebugContact, now: Long,
              ports: List<AudioPort>): DebugLabState {
        val contact = input.bounded()
        val main = person(contact, MAIN, Call.STATE_RINGING, now)
        val secondary = person(contact, SECOND, Call.STATE_HOLDING, now, secondary = true)
        val base = LiveSnapshot(listOf(main), ports = ports, selectedPort = ports.firstOrNull()?.key, canAdd = true)
        return when (scenario) {
            DebugScenario.INCOMING -> DebugLabState(base)
            DebugScenario.UNKNOWN -> DebugLabState(base.copy(calls = listOf(main.copy(name = null))))
            DebugScenario.HIDDEN -> DebugLabState(base.copy(calls = listOf(main.copy(number = null, name = null))))
            DebugScenario.VIDEO_INCOMING -> DebugLabState(base.copy(calls = listOf(main.copy(videoSession = true, videoState = VideoProfile.STATE_BIDIRECTIONAL))))
            DebugScenario.LOCKED_INCOMING -> DebugLabState(base, locked = true)
            DebugScenario.OUTGOING -> state(base, main.copy(state = Call.STATE_DIALING))
            DebugScenario.CONNECTING -> state(base, main.copy(state = Call.STATE_CONNECTING))
            DebugScenario.CHOOSE_SIM -> state(base, main.copy(state = Call.STATE_SELECT_PHONE_ACCOUNT, account = null))
            DebugScenario.ACTIVE -> state(base, main.copy(state = Call.STATE_ACTIVE, since = now))
            DebugScenario.HELD -> state(base, main.copy(state = Call.STATE_HOLDING))
            DebugScenario.CALL_WAITING -> DebugLabState(base.copy(calls = listOf(main.copy(state = Call.STATE_ACTIVE, since = now), secondary.copy(state = Call.STATE_RINGING)), canAdd = false))
            DebugScenario.TWO_CALLS -> DebugLabState(base.copy(calls = listOf(main.copy(state = Call.STATE_ACTIVE, since = now, swap = true, merge = true), secondary.copy(swap = true, merge = true)), canAdd = false))
            DebugScenario.CONFERENCE -> state(base, conference(now))
            DebugScenario.DTMF_WAIT -> state(base, main.copy(state = Call.STATE_ACTIVE, since = now, postDialWait = true))
            DebugScenario.ROUTE_ERROR -> DebugLabState(base.copy(calls = listOf(main.copy(state = Call.STATE_ACTIVE, since = now)), routeError = true))
            DebugScenario.MISSED -> DebugLabState(base.copy(calls = emptyList()), events = listOf(DebugEvent.MISSED))
            DebugScenario.REJECTED -> DebugLabState(base.copy(calls = emptyList()), events = listOf(DebugEvent.REJECTED))
            DebugScenario.BUSY -> DebugLabState(base.copy(calls = emptyList()), events = listOf(DebugEvent.BUSY))
            DebugScenario.NO_SIM -> DebugLabState(base.copy(calls = emptyList()), events = listOf(DebugEvent.NO_SIM))
            DebugScenario.NO_ROLE -> DebugLabState(base.copy(calls = emptyList()), events = listOf(DebugEvent.NO_ROLE))
            DebugScenario.ENDED -> DebugLabState(base.copy(calls = emptyList()), events = listOf(DebugEvent.ENDED))
        }
    }

    private fun state(base: LiveSnapshot, call: LiveCall) = DebugLabState(base.copy(calls = listOf(call)))

    private fun person(contact: DebugContact, id: String, state: Int, now: Long, secondary: Boolean = false) = LiveCall(
        id = id, state = state, number = (if (secondary) contact.secondaryNumber else contact.number).ifBlank { null },
        name = (if (secondary) contact.secondaryName else contact.name).ifBlank { null },
        account = (if (secondary) contact.secondaryAccount else contact.account).ifBlank { null },
        hold = true, merge = false, swap = false, mute = true, conference = false,
        since = if (state == Call.STATE_ACTIVE) now else 0L, postDialWait = false,
        videoState = VideoProfile.STATE_AUDIO_ONLY, videoSession = false,
    )

    private fun conference(now: Long) = LiveCall(
        id = CONFERENCE, state = Call.STATE_ACTIVE, number = null, name = null, account = null,
        hold = true, merge = false, swap = false, mute = true, conference = true, since = now,
        postDialWait = false, videoState = VideoProfile.STATE_AUDIO_ONLY, videoSession = false,
    )

    private fun capabilities(calls: List<LiveCall>): List<LiveCall> {
        val pair = calls.size == 2 && calls.any { it.state == Call.STATE_ACTIVE } && calls.any { it.state == Call.STATE_HOLDING }
        return calls.map { it.copy(merge = pair, swap = pair) }
    }

    fun action(current: DebugLabState, id: String, action: String, now: Long): DebugLabState {
        val snap = current.snapshot
        val call = snap.calls.find { it.id == id } ?: return current
        fun replace(new: LiveCall, event: DebugEvent, holdOthers: Boolean = false): DebugLabState {
            val changed = snap.calls.map { other ->
                if (other.id == id) new
                else if (holdOthers && other.state == Call.STATE_ACTIVE) other.copy(state = Call.STATE_HOLDING)
                else other
            }
            return current.event(event, snap.copy(calls = capabilities(changed), canAdd = changed.size == 1))
        }
        return when (action) {
            "answer", "answer-video" -> if (call.state == Call.STATE_RINGING) {
                val video = action == "answer-video" && call.videoSession
                replace(call.copy(state = Call.STATE_ACTIVE, since = now, videoSession = video,
                    videoState = if (video) VideoProfile.STATE_BIDIRECTIONAL else VideoProfile.STATE_AUDIO_ONLY), DebugEvent.CONNECTED, true)
            } else current
            "quiet" -> if (call.state == Call.STATE_RINGING) current.event(DebugEvent.SILENCED) else current
            "reject", "end" -> {
                if (action == "reject" && call.state != Call.STATE_RINGING) return current
                val remaining = snap.calls.filterNot { it.id == id }
                current.event(if (action == "reject") DebugEvent.REJECTED else DebugEvent.ENDED,
                    snap.copy(calls = capabilities(remaining), canAdd = remaining.size == 1))
            }
            "mute" -> if (call.mute) current.event(if (snap.muted) DebugEvent.UNMUTED else DebugEvent.MUTED, snap.copy(muted = !snap.muted)) else current
            "hold" -> if (call.hold && call.state == Call.STATE_ACTIVE)
                replace(call.copy(state = Call.STATE_HOLDING), DebugEvent.HELD) else current
            "resume" -> if (call.hold && call.state == Call.STATE_HOLDING)
                replace(call.copy(state = Call.STATE_ACTIVE, since = call.since.takeIf { it > 0L } ?: now), DebugEvent.RESUMED, true) else current
            "merge" -> if (call.merge && snap.calls.size == 2)
                current.event(DebugEvent.MERGED, snap.copy(calls = listOf(conference(now)), canAdd = true)) else current
            "swap" -> if (call.swap && snap.calls.size == 2) {
                current.event(DebugEvent.SWAPPED, snap.copy(calls = capabilities(snap.calls.map {
                    when (it.state) {
                        Call.STATE_ACTIVE -> it.copy(state = Call.STATE_HOLDING)
                        Call.STATE_HOLDING -> it.copy(state = Call.STATE_ACTIVE, since = it.since.takeIf { time -> time > 0 } ?: now)
                        else -> it
                    }
                })))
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

    fun connect(current: DebugLabState, now: Long): DebugLabState {
        val call = current.snapshot.calls.find { it.state in setOf(Call.STATE_DIALING, Call.STATE_CONNECTING) } ?: return current
        return current.event(DebugEvent.CONNECTED, current.snapshot.copy(calls = capabilities(current.snapshot.calls.map {
            when {
                it.id == call.id -> it.copy(state = Call.STATE_ACTIVE, since = now)
                it.state == Call.STATE_ACTIVE -> it.copy(state = Call.STATE_HOLDING)
                else -> it
            }
        })))
    }

    fun add(current: DebugLabState, contact: DebugContact, incoming: Boolean, now: Long): DebugLabState {
        val snapshot = current.snapshot
        if (snapshot.calls.size != 1 || snapshot.calls.single().state !in setOf(Call.STATE_ACTIVE, Call.STATE_HOLDING)) return current
        val first = snapshot.calls.single()
        val id = if (first.id == SECOND) MAIN else SECOND
        val add = person(contact.bounded(), id, if (incoming) Call.STATE_RINGING else Call.STATE_DIALING, now, secondary = id == SECOND)
        val held = if (incoming) first else first.copy(state = Call.STATE_HOLDING)
        return current.event(if (incoming) DebugEvent.WAITING else DebugEvent.ADDED_CALL,
            snapshot.copy(calls = listOf(held, add), canAdd = false))
    }
}
