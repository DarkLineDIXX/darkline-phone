// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.debug

import android.media.AudioManager
import org.junit.Assert.*
import org.junit.Test

class DebugAlertPolicyTest {
    private fun gate(sound: Boolean = true, vibration: Boolean = true, foreground: Boolean = true,
                     idle: Boolean = true, dnd: Boolean = true, mode: Int? = AudioManager.RINGER_MODE_NORMAL,
                     mediaAudible: Boolean = true, vibrationAvailable: Boolean = true) =
        DebugAlertPolicy.gate(sound, vibration, foreground, idle, dnd, mode, mediaAudible, vibrationAvailable)

    @Test fun dndUnknownAndRealCallFailClosed() {
        for (value in listOf(gate(foreground = false), gate(idle = false), gate(dnd = false), gate(mode = null),
            gate(mode = AudioManager.RINGER_MODE_SILENT), gate(sound = false, vibration = false))) {
            assertFalse(value.sound); assertFalse(value.vibration)
        }
        assertEquals(DebugAlertStatus.DoNotDisturb, gate(dnd = false).blocked)
        assertEquals(DebugAlertStatus.DeviceSilent, gate(mode = AudioManager.RINGER_MODE_SILENT).blocked)
        assertEquals(DebugAlertStatus.Disabled, gate(sound = false, vibration = false).blocked)
    }

    @Test fun deviceRingerVolumeAndEachSwitchControlRequestedOutputs() {
        assertTrue(gate().sound); assertTrue(gate().vibration)
        assertFalse(gate(mode = AudioManager.RINGER_MODE_VIBRATE).sound)
        assertTrue(gate(mode = AudioManager.RINGER_MODE_VIBRATE).vibration)
        assertFalse(gate(mediaAudible = false).sound)
        assertTrue(gate(mediaAudible = false).vibration)
        assertTrue(gate(vibrationAvailable = false).sound)
        assertFalse(gate(vibrationAvailable = false).vibration)
        assertFalse(gate(sound = false).sound)
        assertFalse(gate(vibration = false).vibration)
    }

    private class Output : DebugAlertOutput {
        var soundRequests = 0
        var vibrationRequests = 0
        var soundStopped = 0
        var vibrationStopped = 0
        var released = 0
        var soundResult = true
        var vibrationResult = true
        override fun sound(): Boolean { soundRequests++; return soundResult }
        override fun vibration(): Boolean { vibrationRequests++; return vibrationResult }
        override fun stopSound() { soundStopped++ }
        override fun stopVibration() { vibrationStopped++ }
        override fun release() { released++ }
    }

    @Test fun controllerRequestsOnlyPermittedOutputAndCancelsBoth() {
        val output = Output()
        val controller = DebugAlertController(output)
        assertEquals(DebugAlertStatus.BothRequested, controller.pulse(gate()))
        assertEquals(1, output.soundRequests)
        assertEquals(1, output.vibrationRequests)
        assertEquals(DebugAlertStatus.VibrationRequested, controller.pulse(gate(mode = AudioManager.RINGER_MODE_VIBRATE)))
        assertEquals(1, output.soundRequests)
        assertEquals(2, output.vibrationRequests)
        assertTrue(output.soundStopped >= 1)
        assertEquals(DebugAlertStatus.DoNotDisturb, controller.pulse(gate(dnd = false)))
        assertEquals(1, output.soundRequests)
        assertEquals(2, output.vibrationRequests)
        controller.stop()
        assertTrue(output.soundStopped >= 2)
        assertTrue(output.vibrationStopped >= 2)
        assertEquals(1, output.released)
    }

    @Test fun localOutputFailureIsNotReportedAsAudibility() {
        val output = Output().apply { soundResult = false }
        val controller = DebugAlertController(output)
        assertEquals(DebugAlertStatus.SoundFailed, controller.pulse(gate()))
        output.vibrationResult = false
        assertEquals(DebugAlertStatus.Failed, controller.pulse(gate()))
        controller.stop()
        assertEquals(1, output.released)
    }
}
