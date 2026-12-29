// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import org.junit.Assert.*
import org.junit.Test

class ProximityTouchGateTest {
    @Test fun nearMidGestureCancelsAndFarNeedsNewDown() {
        val gate = ProximityTouchGate()
        assertEquals(ProximityTouchGate.Result.Forward, gate.event(true, false, false))
        assertEquals(ProximityTouchGate.Result.CancelAndConsume, gate.event(false, false, true))
        assertEquals(ProximityTouchGate.Result.Consume, gate.event(false, true, false))
        assertEquals(ProximityTouchGate.Result.Forward, gate.event(true, false, false))
        assertEquals(ProximityTouchGate.Result.Forward, gate.event(false, true, false))
    }
    @Test fun initialNearAndMultitouchConsumed() {
        val gate = ProximityTouchGate()
        assertEquals(ProximityTouchGate.Result.Consume, gate.event(true, false, true))
        repeat(3) { assertEquals(ProximityTouchGate.Result.Consume, gate.event(false, false, false)) }
        assertEquals(ProximityTouchGate.Result.Consume, gate.event(false, true, false))
    }
    @Test fun freshGestureAfterFarAllowed() {
        val gate = ProximityTouchGate()
        assertEquals(ProximityTouchGate.Result.Forward, gate.event(true, false, false))
        assertTrue(gate.invalidate())
        assertFalse(gate.invalidate())
        assertEquals(ProximityTouchGate.Result.Consume, gate.event(false, true, false))
        assertEquals(ProximityTouchGate.Result.Forward, gate.event(true, false, false))
        assertEquals(ProximityTouchGate.Result.Forward, gate.event(false, true, false))
    }
}
