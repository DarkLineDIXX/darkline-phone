// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.telecom

import android.content.Intent
import android.graphics.Bitmap
import java.io.File
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Alignment
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import android.os.Build
import android.telecom.Call
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.media.DarkLinePhoneTheme
import com.darkline.phone.quickreply.ReplyChoice
import com.darkline.phone.media.MediaPreferences
import com.darkline.phone.ui.MainActivity
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the production renderer via fake bindings only; no contacts, calls or permissions. */
@RunWith(AndroidJUnit4::class)
class PrismCallUiAndroidTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun scenario() = ActivityScenario.launch<MainActivity>(Intent(context,MainActivity::class.java).setAction(Intent.ACTION_DIAL))
    private fun call(state:Int) = LiveCall(id="synthetic",state=state,number="+1 202 555 0100",name="Example Person",
        account="SIM 1",hold=false,merge=false,swap=false,mute=true,conference=false,since=0,postDialWait=false,
        videoState=0,videoSession=false,presentation=CallerPresentation.Allowed)

    private fun show(a:MainActivity,state:Int,locked:Boolean=false,large:Boolean=false,actions:MutableList<String>) {
        val fact=call(state)
        a.setContent { DarkLinePhoneTheme {
            val density=LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density,if(large)2f else 1f)) {
                var keypad by remember { mutableStateOf(false) }
                Surface(Modifier.width(320.dp).height(460.dp)) {
                    CallScreen(LiveSnapshot(calls=listOf(fact)),keypad,locked,{keypad=it},
                        CallScreenBindings(action={_,op->actions+=op},digit={_,digit->actions+="tone:"+digit},route={},addCall={},
                            callerCard={Text("Synthetic private metadata")},carrierVideo={},incomingBackdrop={},chooseLine={}))
                }
            }
        } }
    }

    @Test fun incomingActionsStayVisibleOnSmallDisplay() {
        val actions=mutableListOf<String>()
        scenario().use { frame ->
            frame.onActivity { show(it,Call.STATE_RINGING,large=true,actions=actions) }
            val decline=ui.onNodeWithTag("call_decline").assertIsDisplayed()
            val answer=ui.onNodeWithTag("call_answer").assertIsDisplayed()
            val left=decline.fetchSemanticsNode().boundsInRoot; val right=answer.fetchSemanticsNode().boundsInRoot
            assertTrue(left.right <= right.left+1f)
            assertEquals(left.top,right.top,2f)
            answer.performClick(); decline.performClick()
            ui.runOnIdle { assertEquals(listOf("answer","reject"),actions) }
        }
    }

    @Test fun privateLockHasNoCallerMetadata() {
        scenario().use { frame ->
            frame.onActivity { show(it,Call.STATE_RINGING,locked=true,actions=mutableListOf()) }
            for(privateText in listOf("Example Person","+1 202 555 0100","SIM 1","Synthetic private metadata","EP"))
                ui.onNodeWithText(privateText,useUnmergedTree=true).assertDoesNotExist()
            ui.onNodeWithTag("call_answer").assertIsDisplayed()
            ui.onNodeWithTag("call_decline").assertIsDisplayed()
        }
    }

    @Test fun activeShowsOnlyCapabilitiesAndCanEnd() {
        val actions=mutableListOf<String>()
        scenario().use { frame ->
            frame.onActivity { show(it,Call.STATE_ACTIVE,actions=actions) }
            ui.onNodeWithText(context.tr("Mute","Выкл. микрофон")).assertExists()
            ui.onNodeWithText(context.tr("Hold","Удержать")).assertDoesNotExist()
            ui.onNodeWithText(context.tr("Add call","Добавить вызов")).assertDoesNotExist()
            ui.onNodeWithTag("call_end").assertIsDisplayed().performClick()
            ui.runOnIdle { assertEquals(listOf("end"),actions) }
        }
    }

    @Test fun selectingToneDoesNotExposeDigits() {
        val actions=mutableListOf<String>()
        scenario().use { frame ->
            frame.onActivity { show(it,Call.STATE_ACTIVE,actions=actions) }
            ui.onNodeWithText(context.tr("Keypad","Клавиши")).performClick()
            for(k in listOf("6","2","4")) ui.onNodeWithText(k).performScrollTo().performClick()
            ui.runOnIdle { assertEquals(listOf("tone:6","tone:2","tone:4"),actions) }
            ui.onNodeWithText("624",substring=true,useUnmergedTree=true).assertDoesNotExist()
            ui.onNodeWithTag("call_end").assertIsDisplayed()
        }
    }

    private val exactMessage = "ТЕСТ: сейчас не могу ответить.\nTelegram (https://t.me/example_fixture)\nEmail (maya@example.com)"
    private fun interactive(frame: MainActivity, incoming: State<LiveCall>, locked: State<Boolean>,
                            protected: State<Boolean>, replies: MutableList<Pair<String,String>>,
                            actions: MutableList<String>, routes: MutableList<String> = mutableListOf(),
                            ports: List<AudioPort> = emptyList()) {
        frame.setContent { DarkLinePhoneTheme {
            var keypad by remember { mutableStateOf(false) }
            val fixture = incoming.value
            CallScreen(LiveSnapshot(calls = listOf(fixture), ports = ports,
                selectedPort = ports.firstOrNull()?.key), keypad, locked.value, { keypad = it },
                CallScreenBindings(action = { _, a -> actions += a }, digit = { _, d -> actions += "tone:" + d },
                    route = { routes += it }, addCall = {}, callerCard = {}, carrierVideo = {},
                    incomingBackdrop = {}, chooseLine = {},
                    quickReplies = { isLocked -> if (isLocked) listOf(ReplyChoice("generic", "TEST generic"))
                        else listOf(ReplyChoice("test-links", exactMessage)) },
                    reply = { _, id, text -> replies += id to text },
                    unlockedNow = { !locked.value }, simulated = true),
                proximityProtected = protected.value)
        } }
    }

    private fun awaitReplyTemplate() {
        ui.waitUntil(5_000L) {
            ui.onAllNodesWithTag("call_reply_template_0").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun quickReplyShowsExactTextAndOnlySendsOnConfirmedTap() {
        val fixture = mutableStateOf(call(Call.STATE_RINGING).copy(canRespondViaText = true))
        val sent = mutableListOf<Pair<String,String>>()
        val actions = mutableListOf<String>()
        scenario().use { frame ->
            frame.onActivity { interactive(it, fixture, mutableStateOf(false), mutableStateOf(false), sent, actions) }
            ui.onNodeWithTag("call_quick_reply").performScrollTo().performClick()
            awaitReplyTemplate()
            ui.runOnIdle { assertTrue(sent.isEmpty()); assertTrue(actions.isEmpty()) }
            ui.onNodeWithTag("call_reply_confirm").assertIsNotEnabled()
            ui.onNodeWithTag("call_reply_template_0").performScrollTo().performClick()
            ui.onNodeWithTag("call_reply_exact_preview").assertTextEquals(exactMessage)
            ui.runOnIdle { assertTrue(sent.isEmpty()); assertTrue(actions.isEmpty()) }
            ui.onNodeWithTag("call_reply_confirm").performScrollTo().performClick()
            ui.runOnIdle { assertEquals(listOf("test-links" to exactMessage), sent); assertTrue(actions.isEmpty()) }
        }
    }

    @Test fun quickReplyUnavailableWhenUnsupported() {
        scenario().use { frame ->
            frame.onActivity {
                interactive(it, mutableStateOf(call(Call.STATE_RINGING).copy(canRespondViaText = false)),
                    mutableStateOf(false), mutableStateOf(false), mutableListOf(), mutableListOf())
            }
            ui.onNodeWithTag("call_quick_reply").assertDoesNotExist()
            ui.onNodeWithTag("call_answer").assertIsDisplayed()
        }
    }

    @Test fun quickReplyInvalidatesWhenCallChangesOrLocks() {
        val fixture = mutableStateOf(call(Call.STATE_RINGING).copy(canRespondViaText = true))
        val locked = mutableStateOf(false)
        val sent = mutableListOf<Pair<String,String>>()
        scenario().use { frame ->
            frame.onActivity { interactive(it, fixture, locked, mutableStateOf(false), sent, mutableListOf()) }
            ui.onNodeWithTag("call_quick_reply").performScrollTo().performClick()
            awaitReplyTemplate()
            ui.onNodeWithTag("call_reply_template_0").performScrollTo().performClick()
            ui.onNodeWithText(exactMessage, useUnmergedTree = true).assertExists()
            ui.runOnIdle { locked.value = true }
            ui.onNodeWithText(exactMessage, useUnmergedTree = true).assertDoesNotExist()
            ui.onNodeWithTag("call_reply_exact_preview").assertDoesNotExist()
            // Provider can expose generic responses on lock, not the previous personal preview.
            ui.onNodeWithTag("call_quick_reply").performScrollTo().performClick()
            awaitReplyTemplate()
            ui.onNodeWithTag("call_reply_template_0").performScrollTo().performClick()
            ui.onNodeWithTag("call_reply_exact_preview").assertTextEquals("TEST generic")
            ui.runOnIdle { fixture.value = fixture.value.copy(id = "another-synthetic") }
            ui.onNodeWithTag("call_reply_exact_preview").assertDoesNotExist()
            ui.runOnIdle { assertTrue(sent.isEmpty()) }
        }
    }

    @Test fun protectedCallControlsRejectTouches() {
        val fixture = mutableStateOf(call(Call.STATE_RINGING))
        val protected = mutableStateOf(true)
        val actions = mutableListOf<String>()
        scenario().use { frame ->
            frame.onActivity { interactive(it, fixture, mutableStateOf(false), protected, mutableListOf(), actions) }
            ui.onNodeWithTag("call_answer").assertIsNotEnabled().performTouchInput { click(center) }
            ui.onNodeWithTag("call_decline").assertIsNotEnabled().performTouchInput { click(center) }
            ui.runOnIdle { assertTrue(actions.isEmpty()); protected.value = false }
            ui.onNodeWithTag("call_answer").assertIsEnabled().performClick()
            ui.runOnIdle { assertEquals(listOf("answer"), actions) }
        }
    }

    @Test fun audioChooserUsesActualPort() {
        val routes = mutableListOf<String>()
        scenario().use { frame ->
            frame.onActivity { interactive(it, mutableStateOf(call(Call.STATE_ACTIVE)), mutableStateOf(false),
                mutableStateOf(false), mutableListOf(), mutableListOf(), routes,
                listOf(AudioPort("local", "Test earpiece"), AudioPort("bt-id", "Test headset"))) }
            ui.onNodeWithTag("call_audio").performScrollTo().performClick()
            ui.onNodeWithTag("call_port_1").performScrollTo().performClick()
            ui.runOnIdle { assertEquals(listOf("bt-id"), routes) }
        }
    }

    /**
     * Optional visual gate. Only the synthetic, tagged Compose node is captured, never the
     * notification shade, another app, a live call, lockscreen, contacts or system providers.
     * Requested dimensions are Compose logical dp; the real emulator viewport is fitted with
     * an explicit density. This is rendering coverage, not evidence of a physical carrier call.
     */
    @Test fun syntheticRendererVisualEvidence() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("darkline_prism_visual")=="1")
        assertTrue("Requires disposable emulator",Build.HARDWARE in setOf("ranchu","goldfish"))
        assertTrue("No existing call",Session.stream.value.calls.isEmpty())
        val cases=listOf(
            Triple("incoming-393",393 to 886,1f),
            Triple("incoming-320-enlarged",320 to 568,2f),
            Triple("active-393",393 to 886,1f),
            Triple("locked-amoled-393",393 to 886,1f)
        )
        val prefs=MediaPreferences(context);val oldTheme=prefs.themeMode;val oldPalette=prefs.paletteMode
        val folder=File(context.cacheDir,"prism-ux-evidence").apply{if(!exists())assertTrue(mkdir())}
        try {scenario().use { frame -> for((label,dimensions,scale) in cases) {
            val locked=label.startsWith("locked");val active=label.startsWith("active")
            frame.onActivity { activity ->
                WindowCompat.getInsetsController(activity.window,activity.window.decorView).hide(WindowInsetsCompat.Type.systemBars())
                prefs.themeMode=if(locked)"amoled" else "dark";prefs.paletteMode="system"
                activity.setContent {DarkLinePhoneTheme {
                    BoxWithConstraints(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) {
                        val real=LocalDensity.current.density; val (w,h)=dimensions
                        val fit=minOf(maxWidth.value*real/w,maxHeight.value*real/h)
                        CompositionLocalProvider(LocalDensity provides Density(fit,scale)) {
                            Box(Modifier.size(w.dp,h.dp).testTag("evidence-"+label)){
                                val incoming=call(if(active)Call.STATE_ACTIVE else Call.STATE_RINGING).copy(hold=active,mute=true)
                                CallScreen(LiveSnapshot(calls=listOf(incoming),canAdd=active,
                                    ports=if(active)listOf(AudioPort("local","Test speaker")) else emptyList(),selectedPort=if(active)"local" else null),
                                    keypad=false,locked=locked,showKeypad={},
                                    bindings=CallScreenBindings(action={_,_->},digit={_,_->},route={},addCall={},callerCard={},
                                        carrierVideo={},incomingBackdrop={},chooseLine={}),
                                    banner={Text("TEST",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.primary)})
                            }
                        }
                    }
                } }
            }
            ui.onNodeWithTag(if(active)"call_end" else "call_answer").assertIsDisplayed()
            if(locked)ui.onNodeWithText("Example Person").assertDoesNotExist()
            else ui.onNodeWithText("Example Person",useUnmergedTree=true).assertIsDisplayed()
            if(!active)ui.onNodeWithTag("call_decline").assertIsDisplayed()
            val capture=ui.onNodeWithTag("evidence-"+label).captureToImage().asAndroidBitmap()
            val bitmap=if(capture.config==Bitmap.Config.HARDWARE)
                requireNotNull(capture.copy(Bitmap.Config.ARGB_8888,false)) else capture
            assertTrue(bitmap.width>=280 && bitmap.height>=450)
            val samples=mutableSetOf<Int>()
            for(x in 0 until bitmap.width step maxOf(1,bitmap.width/24))
                for(y in 0 until bitmap.height step maxOf(1,bitmap.height/40))samples+=bitmap.getPixel(x,y)
            assertTrue("Expected actual rendered surfaces, not a blank capture",samples.size>5)
            File(folder,label+".png").outputStream().use{assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}
        } }}finally{prefs.themeMode=oldTheme;prefs.paletteMode=oldPalette}
    }

    @Test fun dynamicPaletteAndAmoledAreIndependent() {
        val prefs=MediaPreferences(context)
        val original=prefs.themeMode; val originalPalette=prefs.paletteMode
        try {
            prefs.themeMode="amoled"; prefs.paletteMode="system"
            scenario().use { frame ->
                var surface=Color.Unspecified; var primary=Color.Unspecified
                frame.onActivity { a -> a.setContent { DarkLinePhoneTheme {
                    val colors=MaterialTheme.colorScheme
                    SideEffect { surface=colors.surface; primary=colors.primary }
                    Surface(Modifier.fillMaxSize()){}
                } } }
                ui.runOnIdle { assertEquals(Color.Black,surface); if(Build.VERSION.SDK_INT>=31)
                    assertEquals(dynamicDarkColorScheme(context).primary,primary) }
                frame.onActivity { prefs.paletteMode="prism" }
                ui.runOnIdle { assertEquals(Color.Black,surface); assertEquals(Color(0xFFC4AEFF),primary) }
            }
        } finally {prefs.themeMode=original;prefs.paletteMode=originalPalette}
    }
}
