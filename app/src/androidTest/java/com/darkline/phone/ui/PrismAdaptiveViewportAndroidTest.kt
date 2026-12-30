// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.app.role.RoleManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.CallLog
import android.provider.ContactsContract
import android.telecom.TelecomManager
import android.view.PixelCopy
import android.view.WindowManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.R
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Real landscape/tablet entry with no personal provider data, calls or SMS.
 * Never substitutes a composed test-only host for the production screen. */
@RunWith(AndroidJUnit4::class)
class PrismAdaptiveViewportAndroidTest {
    @get:Rule val ui=createEmptyComposeRule()
    private val instr get()=InstrumentationRegistry.getInstrumentation()
    private val c get()=instr.targetContext
    private fun capture(scenario:ActivityScenario<MainActivity>,file:File){
        ui.waitForIdle()
        val done=CountDownLatch(1);var result=PixelCopy.ERROR_UNKNOWN;lateinit var b:Bitmap
        scenario.onActivity{a->
            assertEquals("Ordinary home/dialpad must be captureable, never record secure content",0,a.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
            val view=a.window.decorView;b=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
            PixelCopy.request(a.window,b,{result=it;done.countDown()},Handler(Looper.getMainLooper()))
        }
        assertTrue(done.await(10,TimeUnit.SECONDS));assertEquals(PixelCopy.SUCCESS,result)
        try{file.outputStream().use{assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,it))}}finally{b.recycle()}
    }
    @Test fun realAdaptiveHomeAndDialpadReachable(){
        assertTrue("Disposable emulator only",Build.HARDWARE in setOf("ranchu","goldfish"))
        val r=c.contentResolver
        assertEquals(0,r.query(ContactsContract.Contacts.CONTENT_URI,arrayOf(ContactsContract.Contacts._ID),null,null,null)!!.use{it.count})
        assertEquals(0,r.query(CallLog.Calls.CONTENT_URI,arrayOf(CallLog.Calls._ID),null,null,null)!!.use{it.count})
        assertTrue(c.getSystemService(RoleManager::class.java)!!.isRoleHeld(RoleManager.ROLE_DIALER))
        assertFalse(c.getSystemService(TelecomManager::class.java)!!.isInCall)
        val dir=File(c.cacheDir,"prism-ux-evidence").apply{mkdirs()}
        val notes=mutableListOf<String>()
        try{
            ActivityScenario.launch(MainActivity::class.java).use{scenario->
                scenario.onActivity{a->
                    val cfg=a.resources.configuration
                    notes+="viewport_dp=${cfg.screenWidthDp}x${cfg.screenHeightDp};fontScale=${cfg.fontScale};locale=${cfg.locales[0]}"
                }
                ui.onNodeWithTag("prism_history_list").assertIsDisplayed()
                val before=ui.onNodeWithTag("prism_history_list",useUnmergedTree=true).fetchSemanticsNode().config[PrismBrowseMetricsKey]
                notes+="browse_metrics_before=$before"
                capture(scenario,File(dir,"V01-adaptive-home.png"))
                val button=hasContentDescription(c.getString(R.string.ui_keypad)) and hasClickAction()
                ui.onNode(button).assertIsDisplayed().performClick()
                ui.onNodeWithTag("prism_dialpad_sheet").assertIsDisplayed()
                ui.onNodeWithTag("prism_dialpad_opaque_face",useUnmergedTree=true).assertExists()
                ui.onNodeWithTag("prism_dialpad_optical_backing",useUnmergedTree=true).assertDoesNotExist()
                notes+="full_sheet_opaque=true"
                val during=ui.onNodeWithTag("prism_dialpad_sheet",useUnmergedTree=true).fetchSemanticsNode().config[PrismBrowseMetricsKey]
                notes+="browse_metrics_during=$during"
                assertEquals("Full-root sheet retains actual browse metrics",before,during)
                capture(scenario,File(dir,"V01-adaptive-dialpad.png"))
                val density=c.resources.displayMetrics.density
                for(key in "123456789*0#"){
                    val digit=ui.onNodeWithTag("dialpad_digit_"+key,useUnmergedTree=true).assertIsDisplayed()
                    val b=digit.fetchSemanticsNode().boundsInRoot
                    notes+="digit.$key=${b.left/density},${b.top/density},${b.right/density},${b.bottom/density}"
                    assertTrue("Digit $key target must remain nonempty",b.width/density>=47.5f&&b.height/density>=47.5f)
                }
                scenario.onActivity{it.onBackPressedDispatcher.onBackPressed()}
                ui.onNodeWithTag("prism_dialpad_sheet").assertDoesNotExist()
                ui.onNodeWithTag("prism_history_list").assertIsDisplayed()
                val after=ui.onNodeWithTag("prism_history_list",useUnmergedTree=true).fetchSemanticsNode().config[PrismBrowseMetricsKey]
                notes+="browse_metrics_after=$after"
                assertEquals("Returned actual browse metrics",before,after)
            }
            assertFalse(c.getSystemService(TelecomManager::class.java)!!.isInCall)
            assertEquals(0,r.query(CallLog.Calls.CONTENT_URI,arrayOf(CallLog.Calls._ID),null,null,null)!!.use{it.count})
        }finally{File(dir,"V01-adaptive-geometry.txt").writeText(notes.joinToString("\n"))}
    }
}
