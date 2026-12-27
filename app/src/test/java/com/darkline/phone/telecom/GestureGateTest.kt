package com.darkline.phone.telecom

import org.junit.Assert.*
import org.junit.Test

class GestureGateTest {
    private fun arm(g:GestureGate) {
        g.proximity(0,false)
        assertNull(g.motion(0,0f,0f,9.8f))
        assertNull(g.motion(500,0f,0f,9.8f))
    }
    @Test fun steadyFaceupFlipSilencesOnlyOnce() {
        val g=GestureGate(true,false); arm(g)
        assertNull(g.motion(700,0f,8f,2f))
        assertNull(g.motion(900,0f,0f,-9.8f))
        assertEquals(GestureGate.Result.SILENCE,g.motion(1400,0f,0f,-9.8f))
        assertNull(g.motion(2000,0f,0f,-9.8f))
    }
    @Test fun steadyFaceupRaiseNearAnswersAfterDwell() {
        val g=GestureGate(false,true); arm(g)
        assertNull(g.motion(800,0f,9f,1f))
        g.proximity(900,true)
        assertNull(g.motion(1100,0f,9f,1f))
        assertEquals(GestureGate.Result.ANSWER,g.motion(1500,0f,9f,1f))
    }
    @Test fun pocketAndNearFirstAndLiftTimeoutNeverAnswer() {
        val p=GestureGate(true,true);p.proximity(0,true)
        assertNull(p.motion(1000,0f,0f,9.8f));assertNull(p.motion(2000,0f,9f,1f))
        val n=GestureGate(false,true);arm(n);n.proximity(600,true)
        assertNull(n.motion(800,0f,9f,1f));assertNull(n.motion(1600,0f,9f,1f))
        val slow=GestureGate(false,true);arm(slow);slow.motion(700,0f,9f,1f);slow.proximity(800,true)
        assertNull(slow.motion(5000,0f,9f,1f))
    }
    @Test fun disabledMeansNoActions() {
        val g=GestureGate(false,false);arm(g)
        assertNull(g.motion(700,0f,9f,1f));g.proximity(900,true);assertNull(g.motion(1500,0f,9f,1f))
        assertNull(g.motion(1600,0f,0f,-9.8f));assertNull(g.motion(2300,0f,0f,-9.8f))
    }
}
