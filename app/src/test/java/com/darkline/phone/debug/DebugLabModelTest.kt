// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.debug

import android.telecom.Call
import com.darkline.phone.telecom.AudioPort
import org.junit.Assert.*
import org.junit.Test

class DebugLabModelTest {
    private val contact = DebugContact()
    private val ports = listOf(AudioPort("ear", "Phone"), AudioPort("speaker", "Speaker"))
    private val now = 1000L
    private fun start(scenario: DebugScenario) = DebugLabEngine.start(scenario, contact, now, ports)

    @Test fun secretCodeIsExactAndDoesNotNormalize() {
        assertTrue(DebugLabCode.matches("123456789"))
        for (raw in listOf("", "12345678", "1234567890", "+123456789", " 123456789", "123456789 ",
            "123 456 789", "123456789#", "123456789,1", "１２３４５６７８９")) assertFalse(DebugLabCode.matches(raw))
    }

    @Test fun allScenariosUseOnlySyntheticCallsAndCorrectPrivacy() {
        for (scenario in DebugScenario.entries) {
            val state = start(scenario)
            assertTrue(state.snapshot.calls.all { it.id.startsWith("debug-") })
            assertTrue(state.snapshot.calls.size <= 2)
            assertTrue(state.snapshot.ports.all { it in ports })
            assertTrue(state.events.isNotEmpty())
        }
        assertEquals(Call.STATE_RINGING, start(DebugScenario.INCOMING).snapshot.calls.single().state)
        assertNull(start(DebugScenario.UNKNOWN).snapshot.calls.single().name)
        val hidden = start(DebugScenario.HIDDEN).snapshot.calls.single()
        assertNull(hidden.name); assertNull(hidden.number)
        assertTrue(start(DebugScenario.LOCKED_INCOMING).locked)
        assertTrue(start(DebugScenario.VIDEO_INCOMING).snapshot.calls.single().videoSession)
        assertTrue(start(DebugScenario.CONFERENCE).snapshot.calls.single().conference)
        assertTrue(start(DebugScenario.DTMF_WAIT).snapshot.calls.single().postDialWait)
        assertTrue(start(DebugScenario.ROUTE_ERROR).snapshot.routeError)
        for (scenario in listOf(DebugScenario.MISSED, DebugScenario.REJECTED, DebugScenario.BUSY,
            DebugScenario.NO_SIM, DebugScenario.NO_ROLE, DebugScenario.ENDED)) assertTrue(start(scenario).snapshot.calls.isEmpty())
    }

    @Test fun incomingAnswerHoldMuteResumeAndEndAreIsolated() {
        val original = start(DebugScenario.INCOMING)
        val id = original.snapshot.calls.single().id
        var state = DebugLabEngine.action(original, id, "answer", now)
        assertEquals(Call.STATE_RINGING, original.snapshot.calls.single().state)
        assertEquals(Call.STATE_ACTIVE, state.snapshot.calls.single().state)
        assertEquals(now, state.snapshot.calls.single().since)
        state = DebugLabEngine.action(state, id, "mute", now)
        assertTrue(state.snapshot.muted)
        state = DebugLabEngine.action(state, id, "hold", now)
        assertEquals(Call.STATE_HOLDING, state.snapshot.calls.single().state)
        state = DebugLabEngine.action(state, id, "resume", now)
        assertEquals(Call.STATE_ACTIVE, state.snapshot.calls.single().state)
        state = DebugLabEngine.action(state, id, "end", now)
        assertTrue(state.snapshot.calls.isEmpty())
        assertEquals(DebugEvent.ENDED, state.latest)
        assertEquals(original, DebugLabEngine.action(original, "real-id", "answer", now))
        assertEquals(DebugEvent.SILENCED, DebugLabEngine.action(original, id, "quiet", now).latest)
        assertEquals(DebugEvent.REJECTED, DebugLabEngine.action(original, id, "reject", now).latest)
    }

    @Test fun waitingSwapConferenceAndSecondCallAreBounded() {
        var state = start(DebugScenario.CALL_WAITING)
        val ringing = state.snapshot.calls.single { it.state == Call.STATE_RINGING }
        state = DebugLabEngine.action(state, ringing.id, "answer", now)
        assertEquals(1, state.snapshot.calls.count { it.state == Call.STATE_ACTIVE })
        assertEquals(1, state.snapshot.calls.count { it.state == Call.STATE_HOLDING })
        val active = state.snapshot.calls.single { it.state == Call.STATE_ACTIVE }
        assertTrue(active.merge); assertTrue(active.swap)
        state = DebugLabEngine.action(state, active.id, "swap", now)
        assertEquals(Call.STATE_HOLDING, state.snapshot.calls.single { it.id == active.id }.state)
        state = DebugLabEngine.action(state, active.id, "merge", now)
        assertTrue(state.snapshot.calls.single().conference)
        val extra = DebugLabEngine.add(start(DebugScenario.ACTIVE), contact, false, now)
        assertEquals(2, extra.snapshot.calls.size)
        assertEquals(extra, DebugLabEngine.add(extra, contact, true, now))
        val connected = DebugLabEngine.connect(extra, now)
        assertEquals(1, connected.snapshot.calls.count { it.state == Call.STATE_ACTIVE })
    }

    @Test fun dtmfNeverIncludesDigitsAndRouteFailureCanRecover() {
        var state = start(DebugScenario.DTMF_WAIT)
        val id = state.snapshot.calls.single().id
        state = DebugLabEngine.action(state, id, "continue-dtmf", now)
        assertFalse(state.snapshot.calls.single().postDialWait)
        repeat(50) { state = DebugLabEngine.digit(state, id, "9") }
        assertEquals(16, state.events.size)
        assertTrue(state.events.all { it == DebugEvent.DTMF })
        assertEquals(state, DebugLabEngine.digit(state, id, "999999"))
        state = DebugLabEngine.route(state, "nonexistent")
        assertTrue(state.snapshot.routeError)
        state = DebugLabEngine.route(state, "speaker")
        assertFalse(state.snapshot.routeError)
        assertEquals("speaker", state.snapshot.selectedPort)

        val choose = start(DebugScenario.CHOOSE_SIM)
        val selected = DebugLabEngine.line(choose, choose.snapshot.calls.single().id, "SIM 2")
        assertEquals(Call.STATE_DIALING, selected.snapshot.calls.single().state)
        assertEquals("SIM 2", selected.snapshot.calls.single().account)
        assertEquals(Call.STATE_ACTIVE, DebugLabEngine.connect(selected, now).snapshot.calls.single().state)
    }

    @Test fun editableFixtureIsBoundedAndControlCharactersRemoved() {
        val dirty = DebugContact(name = "x".repeat(300), number = "abc\n123", initials = "123456").bounded()
        assertEquals(80, dirty.name.length)
        assertEquals("abc123", dirty.number)
        assertEquals("1234", dirty.initials)
    }
    @Test fun boundedBackgroundWindowUsesElapsedTimeAndNeverExtendsExpiry() {
        assertNull(BackgroundLabWindow.create(0L, -1))
        assertNull(BackgroundLabWindow.create(0L, 301))
        assertNull(BackgroundLabWindow.create(Long.MAX_VALUE - 100L, 300))
        val window = requireNotNull(BackgroundLabWindow.create(10_000L, 300))
        assertEquals(310_000L, window.due)
        assertFalse(window.ready(window.due - 1))
        assertTrue(window.ready(window.due))
        assertTrue(window.ready(window.expires - 1))
        assertFalse(window.ready(window.expires))
        assertTrue(window.expired(window.expires + 100_000L))
        val instant = requireNotNull(BackgroundLabWindow.create(100L, 0))
        assertTrue(instant.ready(100L))
    }

    @Test fun expandedScenariosHonorUnavailableControlsAndMonotonicAnchor() {
        val noHold = DebugLabEngine.start(DebugScenario.ACTIVE_NO_HOLD, contact, now, ports, 123L)
        val active = noHold.snapshot.calls.single()
        assertEquals(123L, active.connectedElapsed)
        assertEquals(noHold, DebugLabEngine.action(noHold, active.id, "hold", now + 100L))
        val noRoute = start(DebugScenario.ACTIVE_NO_AUDIO_ROUTE)
        assertTrue(noRoute.snapshot.ports.isEmpty())
        assertNull(noRoute.snapshot.selectedPort)
        assertTrue(noRoute.snapshot.routeError)
        val noAdd = start(DebugScenario.ACTIVE_NO_ADD)
        assertEquals(noAdd, DebugLabEngine.add(noAdd, contact, false, now))
        val noMerge = start(DebugScenario.TWO_CALLS_NO_MERGE)
        val first = noMerge.snapshot.calls.first()
        assertEquals(noMerge, DebugLabEngine.action(noMerge, first.id, "merge", now))
        assertTrue(DebugLabEngine.action(noMerge, first.id, "swap", now).snapshot.calls.none { it.merge })
        assertTrue(start(DebugScenario.WAITING_LOCKED).locked)
        assertTrue(start(DebugScenario.ACTIVE_VIDEO).snapshot.calls.single().videoSession)
    }

}
