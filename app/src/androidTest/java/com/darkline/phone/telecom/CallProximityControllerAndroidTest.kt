// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Actual controller lifecycle with injected no-hardware or fake sensor/lease; this does NOT
 * establish physical display blanking, sensor calibration, or OEM audio routing. */
@RunWith(AndroidJUnit4::class)
class CallProximityControllerAndroidTest {
    private val instrument get() = InstrumentationRegistry.getInstrumentation()

    private class Fixture(private val available: Boolean = true) : CallProximityHardware {
        var reading: ((Float, Float) -> Unit)? = null
        var starts = 0
        var stops = 0
        var acquisitions = 0
        var releases = 0
        override fun startSensor(reading: (Float, Float) -> Unit): Boolean {
            starts++
            this.reading = if (available) reading else null
            return available
        }
        override fun stopSensor() { reading = null; stops++ }
        override fun acquireScreenOff(): Boolean { acquisitions++; return available }
        override fun releaseScreenOff() { releases++ }
    }

    @Test fun unavailableSensorDoesNotCreatePersistentProtection() {
        val hw = Fixture(false)
        val states = mutableListOf<Boolean>()
        instrument.runOnMainSync {
            val controller = CallProximityController(hw, publishProtected = { states += it })
            controller.update(true)
            controller.update(true)
            assertEquals(1, hw.starts)
            assertEquals(1, hw.acquisitions)
            assertNull(hw.reading)
            controller.update(false)
            assertEquals(1, hw.stops)
            assertEquals(1, hw.releases)
            assertTrue(states.isEmpty())
        }
    }

    @Test fun controllerReleasesAndCancelsPendingFarCallback() {
        val hw = Fixture()
        val states = mutableListOf<Boolean>()
        lateinit var controller: CallProximityController
        instrument.runOnMainSync {
            controller = CallProximityController(hw, publishProtected = { states += it })
            controller.update(true)
            val old = requireNotNull(hw.reading)
            old(0f, 5f)
            assertEquals(listOf(true), states)
            old(5f, 5f) // schedule far debounce
            controller.update(false) // route changed while near
            assertEquals(listOf(true, false), states)
            assertEquals(1, hw.releases)
            controller.update(true) // fresh call/earpiece
            old(0f, 5f) // queued old sensor callback must not block new call
            assertEquals(listOf(true, false), states)
            requireNotNull(hw.reading)(0f, 5f)
            assertEquals(listOf(true, false, true), states)
        }
        SystemClock.sleep(220)
        instrument.runOnMainSync {
            // Old far runnable was canceled; now release only on a current stable far reading.
            assertEquals(listOf(true, false, true), states)
            requireNotNull(hw.reading)(5f, 5f)
            requireNotNull(hw.reading)(0f, 5f)
        }
        SystemClock.sleep(220)
        instrument.runOnMainSync {
            assertEquals(listOf(true, false, true), states)
            requireNotNull(hw.reading)(5f, 5f)
        }
        SystemClock.sleep(220)
        instrument.runOnMainSync {
            assertEquals(listOf(true, false, true, false), states)
            controller.close()
            assertEquals(2, hw.stops)
            assertEquals(2, hw.releases)
            assertEquals(2, hw.acquisitions)
        }
    }
}
