// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.telecom.CallEndpoint
import org.junit.Assert.*
import org.junit.Test

class AudioPortPolicyTest {
    private val phone = AudioPort("p", "OEM headset name", AudioPortKind.EARPIECE)
    private val speaker = AudioPort("s", "OEM generic", AudioPortKind.SPEAKER)
    private val ports = listOf(phone, speaker)

    @Test fun endpointTypeNeverDependsOnName() {
        assertEquals(AudioPortKind.EARPIECE, AudioPortKind.fromEndpointType(CallEndpoint.TYPE_EARPIECE))
        assertEquals(AudioPortKind.SPEAKER, AudioPortKind.fromEndpointType(CallEndpoint.TYPE_SPEAKER))
        assertEquals(AudioPortKind.WIRED, AudioPortKind.fromEndpointType(CallEndpoint.TYPE_WIRED_HEADSET))
        assertEquals(AudioPortKind.BLUETOOTH, AudioPortKind.fromEndpointType(CallEndpoint.TYPE_BLUETOOTH))
        assertEquals(AudioPortKind.STREAMING, AudioPortKind.fromEndpointType(CallEndpoint.TYPE_STREAMING))
        assertEquals(AudioPortKind.UNKNOWN, AudioPortKind.fromEndpointType(99999))
        assertEquals("Телефон", AudioPortPolicy.label(phone.kind, true, phone.label))
        assertEquals("Phone", AudioPortPolicy.label(phone.kind, false, phone.label))
        assertEquals("Громкая связь", AudioPortPolicy.label(speaker.kind, true, speaker.label))
        assertEquals("Гарнитура", AudioPortPolicy.label(AudioPortKind.WIRED, true, "Speaker"))
        assertEquals("Другой выход звука", AudioPortPolicy.label(AudioPortKind.UNKNOWN, true, "Headset"))
        assertEquals("Bluetooth · Test buds", AudioPortPolicy.bluetoothLabel("Test buds"))
        assertEquals("Bluetooth", AudioPortPolicy.bluetoothLabel("Bluetooth"))
        assertEquals("Bluetooth", AudioPortPolicy.bluetoothLabel(null))
    }

    @Test fun onlyConfirmedPairMayToggle() {
        val snapshot = LiveSnapshot(ports = ports, selectedPort = "p")
        assertEquals("s", AudioPortPolicy.toggleTarget(snapshot))
        assertEquals("p", AudioPortPolicy.toggleTarget(snapshot.copy(selectedPort = "s")))
        assertNull(AudioPortPolicy.toggleTarget(snapshot.copy(selectedPort = null)))
        assertNull(AudioPortPolicy.toggleTarget(snapshot.copy(selectedPort = "stale")))
        assertNull(AudioPortPolicy.toggleTarget(snapshot.copy(routePending = "s")))
        assertNull(AudioPortPolicy.toggleTarget(snapshot.copy(availability = CallAvailability.Recovering)))
        assertNull(AudioPortPolicy.toggleTarget(snapshot.copy(ports = listOf(phone))))
        for (kind in listOf(AudioPortKind.WIRED, AudioPortKind.BLUETOOTH, AudioPortKind.STREAMING, AudioPortKind.UNKNOWN)) {
            val other = AudioPort("x", "other", kind)
            assertNull(AudioPortPolicy.toggleTarget(snapshot.copy(ports = ports + other)))
            assertNull(AudioPortPolicy.toggleTarget(snapshot.copy(ports = listOf(phone, other))))
        }
    }
}
