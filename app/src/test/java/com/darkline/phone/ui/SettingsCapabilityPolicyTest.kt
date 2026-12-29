// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import org.junit.Assert.*
import org.junit.Test

class SettingsCapabilityPolicyTest {
    @Test fun unknownAndMissingChannelsNeverReportReady() {
        assertEquals(CapabilityState.UNCHECKED, SettingsCapabilityPolicy.channel(null, 4))
        assertEquals(CapabilityState.UNCHECKED, SettingsCapabilityPolicy.channel(-1000, 4))
        assertEquals(CapabilityState.ACTION, SettingsCapabilityPolicy.channel(0, 4))
        assertEquals(CapabilityState.ACTION, SettingsCapabilityPolicy.channel(3, 4))
        assertEquals(CapabilityState.READY, SettingsCapabilityPolicy.channel(4, 4))
        assertEquals(CapabilityState.ACTION, SettingsCapabilityPolicy.channel(1, 2))
        assertEquals(CapabilityState.READY, SettingsCapabilityPolicy.channel(2, 2))
    }

    @Test fun unsupportedFeatureIsNotPermissionDenial() {
        assertEquals(CapabilityState.UNCHECKED, SettingsCapabilityPolicy.feature(null))
        assertEquals(CapabilityState.UNSUPPORTED, SettingsCapabilityPolicy.feature(false))
        assertEquals(CapabilityState.ACTION, SettingsCapabilityPolicy.gate(false))
        assertEquals(CapabilityState.READY, SettingsCapabilityPolicy.gate(true))
    }

    @Test fun searchIsLocaleStableAndRequiresAllWords() {
        assertTrue(SettingsCapabilityPolicy.matches("  МИКРОФОН  СИМ ", "Сим и микрофон"))
        assertTrue(SettingsCapabilityPolicy.matches("отчет", "Отчёт"))
        assertTrue(SettingsCapabilityPolicy.matches("sim preferences", "SIM preferences"))
        assertFalse(SettingsCapabilityPolicy.matches("sim update", "SIM preferences"))
        assertTrue(SettingsCapabilityPolicy.matches("", "anything"))
    }
}
