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
class VisualArchiveRealCallAndroidTest {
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
    private fun capture(label:String) {
        android.os.SystemClock.sleep(420)
        val raw=instrumentation.uiAutomation.takeScreenshot()?:return
        val image=raw.copy(android.graphics.Bitmap.Config.ARGB_8888,false)
        if(image!==raw)raw.recycle()
        try {
            val colors=mutableSetOf<Int>()
            for(y in image.height/7 until image.height*6/7 step maxOf(1,image.height/35))
                for(x in image.width/12 until image.width*11/12 step maxOf(1,image.width/32))colors+=image.getPixel(x,y)
            val dir=java.io.File(context.cacheDir,"visual-telecom").apply{mkdirs()}
            if(colors.size>7)java.io.File(dir,label+".png").outputStream().use{image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
            else java.io.File(dir,"limitations.txt").appendText(label+": protected or blank Android frame; not retained\n")
        }finally{image.recycle()}
    }
    @SuppressLint("MissingPermission")
    @Test fun syntheticIncomingAnswerSleepWakeAndEnd() {
        assertTrue("Disposable emulator required",Build.HARDWARE in setOf("ranchu","goldfish"))
        val tm=requireNotNull(context.getSystemService(TelecomManager::class.java))
        val nm=requireNotNull(context.getSystemService(NotificationManager::class.java))
        assertEquals(context.packageName,tm.defaultDialerPackage)
        val marker=context.cacheDir.resolve("verify124-active-wake.txt")
        marker.delete()
        val oldPrivacy=CallPrivacy.allowUnlockedCallScreenshots(context)
        CallPrivacy.setAllowUnlockedCallScreenshots(context,true) // only own disposable fictional call; never change real phone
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
                ui.onNodeWithTag("call_answer").assertIsDisplayed()
                capture("01-actual-emulator-incoming")
                runCatching{ui.onNodeWithTag("call_quiet").performClick();capture("02-actual-incoming-silenced")}
                ui.onNodeWithTag("call_answer").assertIsDisplayed().assertHasClickAction().performClick()
                assertTrue("Telecom must observe active state",await(10_000){
                    Session.stream.value.calls.singleOrNull()?.let { it.id==id&&it.state==Call.STATE_ACTIVE }==true
                })
                ui.onNodeWithTag("call_end").assertIsDisplayed()
                capture("03-actual-emulator-active")
                runCatching{ui.onNodeWithTag("call_mute").performClick();capture("04-actual-microphone-muted");ui.onNodeWithTag("call_mute").performClick()}
                runCatching{ui.onNodeWithTag("call_audio").performClick();capture("05-actual-audio-control")}
                runCatching{ui.onNodeWithTag("call_keypad").performClick();capture("06-actual-dtmf-open");ui.onNodeWithTag("call_keypad").performClick()}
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
                capture("07-actual-emulator-active-wake-locked")
                ui.onNodeWithTag("call_end").assertIsDisplayed().assertHasClickAction().performClick()
                assertTrue("Telecom must independently confirm end",await(20_000){
                    !tm.isInCall && Session.stream.value.calls.none { it.id==id }
                })
                assertTrue("Ongoing notification must clear",await(10_000){nm.activeNotifications.none{it.id==1909}})
                marker.writeText("active-wake-and-end-confirmed\n")
            }
        } finally { marker.delete();CallPrivacy.setAllowUnlockedCallScreenshots(context,oldPrivacy) }
    }
}
