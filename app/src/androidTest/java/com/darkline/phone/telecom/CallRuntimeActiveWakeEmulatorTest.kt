// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.telecom.Call
import android.telecom.TelecomManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual framework call lifecycle on a disposable emulator only. The external runner injects
 * one synthetic GSM ingress (+12025550199), never a carrier call. No contact/SMS fixture needed.
 * This exercises actual Answer, manual sleep/wake, then End on the live call UI. */
@RunWith(AndroidJUnit4::class)
class CallRuntimeActiveWakeEmulatorTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val instrumentation get()=InstrumentationRegistry.getInstrumentation()
    private val context get()=instrumentation.targetContext
    private fun await(ms:Long, condition:()->Boolean):Boolean {
        val deadline=SystemClock.elapsedRealtime()+ms
        do {
            if (runCatching(condition).getOrDefault(false)) return true
            SystemClock.sleep(200L)
        } while (SystemClock.elapsedRealtime()<deadline)
        return false
    }
    private fun interactive()=context.getSystemService(PowerManager::class.java)?.isInteractive==true
    private fun locked()=context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked==true
    private fun shellPower(key:Int) {
        require(key==223||key==224)
        android.os.ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand("input keyevent $key")).use { input ->
            val buffer=ByteArray(256); while(input.read(buffer)>=0) Unit
        }
    }
    @SuppressLint("MissingPermission")
    @Test fun syntheticIncomingAnswerSleepWakeAndEnd() {
        assertTrue("Disposable emulator required",Build.HARDWARE in setOf("ranchu","goldfish"))
        val tm=requireNotNull(context.getSystemService(TelecomManager::class.java))
        val nm=requireNotNull(context.getSystemService(NotificationManager::class.java))
        assertEquals(context.packageName,tm.defaultDialerPackage)
        val marker=context.cacheDir.resolve("verify124-active-wake.txt")
        marker.delete()
        try {
            assertTrue("No additional call may be answered",await(30_000){
                Session.service!=null && Session.stream.value.availability==CallAvailability.Ready &&
                    Session.stream.value.calls.singleOrNull()?.let {
                        it.state==Call.STATE_RINGING &&
                            it.presentation==CallerPresentation.Allowed &&
                            it.number?.filter(Char::isDigit)?.endsWith("2025550199")==true
                    }==true
            })
            val id=Session.stream.value.calls.single().id
            ActivityScenario.launch<InCallActivity>(InCallActivity.intent(context,false).putExtra("expectedCallId",id)).use {
                ui.onNodeWithTag("call_answer").assertIsDisplayed().assertHasClickAction().performClick()
                assertTrue("Telecom must observe active state",await(10_000){
                    Session.stream.value.calls.singleOrNull()?.let { it.id==id&&it.state==Call.STATE_ACTIVE }==true
                })
                ui.onNodeWithTag("call_end").assertIsDisplayed()
                marker.writeText("active-and-foreground\n")
                assertTrue("Actual ongoing notification retained",await(5_000){
                    nm.activeNotifications.any { n->n.id==1909 && n.notification.category==Notification.CATEGORY_CALL &&
                        n.notification.flags and Notification.FLAG_ONGOING_EVENT!=0 && n.notification.contentIntent!=null }
                })
                shellPower(223)
                assertTrue("Manual sleep observed",await(10_000){ !interactive() })
                assertTrue("Actual lock observed",await(10_000){ locked() })
                assertTrue("Call must still be active",Session.stream.value.calls.singleOrNull()?.let {
                    it.id==id && it.state==Call.STATE_ACTIVE
                }==true)
                shellPower(224)
                assertTrue("Wake observed",await(10_000){interactive()})
                // Do not unlock or open an Activity manually. Controls must be available after wake.
                ui.waitUntil(10_000){ runCatching { ui.onNodeWithTag("call_end").assertIsDisplayed(); true }.getOrDefault(false) }
                ui.onNodeWithTag("call_end").assertIsDisplayed().assertHasClickAction().performClick()
                assertTrue("Telecom must independently confirm end",await(20_000){
                    !tm.isInCall && Session.stream.value.calls.none { it.id==id }
                })
                assertTrue("Ongoing notification must clear",await(10_000){nm.activeNotifications.none{it.id==1909}})
                marker.writeText("active-wake-and-end-confirmed\n")
            }
        } finally { marker.delete() }
    }
}
