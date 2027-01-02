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
class VisualArchiveCallVariantsAndroidTest {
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
                            ports: List<AudioPort> = emptyList(),
                            dimensions: Pair<Int, Int>? = null, fontScale: Float = 1f,
                            unlockedTemplates: List<ReplyChoice> = listOf(ReplyChoice("test-links", exactMessage)),
                            initialReply: State<String?>? = null, consumeReply: (String) -> Unit = {},
                            audioSelection: State<String?>? = null, audioPending: State<String?>? = null) {
        frame.setContent { DarkLinePhoneTheme {
            val screen: @Composable () -> Unit = {
                var keypad by remember { mutableStateOf(false) }
                val fixture = incoming.value
                CallScreen(LiveSnapshot(calls = listOf(fixture), ports = ports,
                    selectedPort = if (audioSelection != null) audioSelection.value else ports.firstOrNull()?.key,
                    routePending = audioPending?.value), keypad, locked.value, { keypad = it },
                    CallScreenBindings(action = { _, a -> actions += a }, digit = { _, d -> actions += "tone:" + d },
                        route = { routes += it }, addCall = {}, callerCard = {}, carrierVideo = {},
                        incomingBackdrop = {}, chooseLine = {},
                        quickReplies = { isLocked -> if (isLocked) listOf(ReplyChoice("generic", "TEST generic"))
                            else unlockedTemplates },
                        reply = { _, id, text -> replies += id to text },
                        unlockedNow = { !locked.value }, simulated = true),
                    proximityProtected = protected.value, initialReplyCallId = initialReply?.value,
                    onInitialReplyConsumed = consumeReply)
            }
            if (dimensions == null) screen() else BoxWithConstraints(Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center) {
                val real = LocalDensity.current.density
                val (w, h) = dimensions
                val fit = minOf(maxWidth.value * real / w, maxHeight.value * real / h)
                CompositionLocalProvider(LocalDensity provides Density(fit, fontScale)) {
                    Box(Modifier.size(w.dp, h.dp).testTag("reply_fixture")) { screen() }
                }
            }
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
            ui.onNodeWithTag("call_reply_confirm").assertIsDisplayed().performClick()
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

    @Test fun quickReplySheetIsWideAndConfirmationPinnedAtReferenceAndLargeFont() {
        val choices = List(7) { i -> ReplyChoice("fixture-$i", "TEST message " + (i + 1) +
            ". A longer synthetic text for wrapping on the compact phone.") } + ReplyChoice("last", exactMessage)
        val cases = listOf(Triple(393, 886, 1f), Triple(320, 640, 2f))
        for ((w, h, scale) in cases) {
            val incoming = mutableStateOf(call(Call.STATE_RINGING).copy(canRespondViaText = true))
            val sent = mutableListOf<Pair<String, String>>()
            val actions = mutableListOf<String>()
            scenario().use { frame ->
                frame.onActivity {
                    WindowCompat.getInsetsController(it.window, it.window.decorView).hide(WindowInsetsCompat.Type.systemBars())
                    interactive(it, incoming, mutableStateOf(false), mutableStateOf(false), sent, actions,
                        dimensions = w to h, fontScale = scale, unlockedTemplates = choices)
                }
                ui.onNodeWithTag("call_quick_reply").performScrollTo().performClick()
                awaitReplyTemplate()
                val sheet = ui.onNodeWithTag("call_reply_sheet").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                val safe = ui.onNodeWithTag("prism_safe_area").fetchSemanticsNode().boundsInRoot
                val confirm = ui.onNodeWithTag("call_reply_confirm").assertIsDisplayed().assertIsNotEnabled()
                val confirmBefore = confirm.fetchSemanticsNode().boundsInRoot
                val scroll = ui.onNodeWithTag("call_reply_scroll").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                val firstOption = ui.onNodeWithTag("call_reply_template_0").performScrollTo().assertIsDisplayed()
                    .fetchSemanticsNode().boundsInRoot
                assertTrue("Sheet spans safe width ($w dp)", sheet.width >= safe.width * .94f)
                assertTrue("Template uses sheet width ($w dp)", firstOption.width >= sheet.width * .90f)
                assertTrue("Template touch target ($w dp)", firstOption.height >= safe.width / w * 48f - 2f)
                assertTrue("Scroll area separate from fixed confirmation", scroll.bottom <= confirmBefore.top + 1f)
                assertTrue("Confirmation and cancellation in safe area", confirmBefore.bottom <= safe.bottom + 1f)
                ui.onNodeWithTag("call_reply_cancel").assertIsDisplayed()
                ui.onNodeWithTag("call_answer").assertDoesNotExist()
                captureReplyIfRequested("selector-${w}x${h}-font${scale.toInt()}")

                ui.onNodeWithTag("call_reply_template_7").performScrollTo().assertIsDisplayed().performClick()
                ui.onNodeWithTag("call_reply_exact_preview").performScrollTo().assertTextEquals(exactMessage)
                val confirmAfter = ui.onNodeWithTag("call_reply_confirm").assertIsDisplayed().assertIsEnabled()
                    .fetchSemanticsNode().boundsInRoot
                assertEquals(confirmBefore.top, confirmAfter.top, 2f)
                assertEquals(confirmBefore.bottom, confirmAfter.bottom, 2f)
                captureReplyIfRequested("preview-${w}x${h}-font${scale.toInt()}")
                ui.runOnIdle { assertTrue(sent.isEmpty()); assertTrue(actions.isEmpty()) }
                ui.onNodeWithTag("call_reply_choose_another").performScrollTo().assertIsDisplayed().performClick()
                awaitReplyTemplate()
                ui.onNodeWithTag("call_reply_confirm").assertIsDisplayed().assertIsNotEnabled()
                ui.onNodeWithTag("call_reply_template_7").performScrollTo().performClick()
                ui.onNodeWithTag("call_reply_cancel").assertIsDisplayed().performClick()
                ui.onNodeWithTag("call_reply_sheet").assertDoesNotExist()
                ui.onNodeWithTag("call_answer").assertIsDisplayed()
                ui.runOnIdle { assertTrue(sent.isEmpty()); assertTrue(actions.isEmpty()) }

                ui.onNodeWithTag("call_quick_reply").performScrollTo().performClick()
                awaitReplyTemplate()
                ui.onNodeWithTag("call_reply_confirm").assertIsDisplayed().assertIsNotEnabled()
                ui.onNodeWithTag("call_reply_template_7").performScrollTo().performClick()
                ui.onNodeWithTag("call_reply_confirm").assertIsDisplayed().performClick()
                ui.onNodeWithTag("call_reply_sheet").assertDoesNotExist()
                ui.runOnIdle { assertEquals(listOf("last" to exactMessage), sent); assertTrue(actions.isEmpty()) }
            }
        }
    }

    private fun captureReplyIfRequested(label: String) {
        if (InstrumentationRegistry.getArguments().getString("darkline_prism_visual") != "1") return
        assertTrue("Disposable emulator required", Build.HARDWARE in setOf("ranchu", "goldfish"))
        assertTrue("No real call", Session.stream.value.calls.isEmpty())
        val folder = File(context.cacheDir, "prism-ux-evidence").apply { if (!exists()) assertTrue(mkdir()) }
        val bmp = ui.onNodeWithTag("reply_fixture").captureToImage().asAndroidBitmap()
        File(folder, "reply-$label.png").outputStream().use {
            assertTrue(bmp.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun notificationReplyRequestOnlyOpensMatchingReadyRingingCallAndNeverSubmits() {
        val fixture = mutableStateOf(call(Call.STATE_RINGING).copy(canRespondViaText = false))
        val request = mutableStateOf<String?>("another-synthetic")
        val consumed = mutableListOf<String>()
        val sent = mutableListOf<Pair<String, String>>()
        val actions = mutableListOf<String>()
        scenario().use { frame ->
            frame.onActivity {
                interactive(it, fixture, mutableStateOf(false), mutableStateOf(false), sent, actions,
                    initialReply = request, consumeReply = { id -> consumed += id; request.value = null })
            }
            ui.onNodeWithTag("call_reply_sheet").assertDoesNotExist()
            ui.runOnIdle { request.value = fixture.value.id }
            ui.onNodeWithTag("call_reply_sheet").assertDoesNotExist()
            ui.runOnIdle {
                assertTrue(consumed.isEmpty())
                fixture.value = fixture.value.copy(canRespondViaText = true)
            }
            awaitReplyTemplate()
            ui.onNodeWithTag("call_reply_confirm").assertIsDisplayed().assertIsNotEnabled()
            ui.runOnIdle { assertEquals(listOf("synthetic"), consumed); assertTrue(sent.isEmpty()); assertTrue(actions.isEmpty()) }
            ui.onNodeWithTag("call_reply_close").performClick()
            ui.onNodeWithTag("call_reply_sheet").assertDoesNotExist()
            ui.onNodeWithTag("call_answer").assertIsDisplayed()
            ui.runOnIdle { assertTrue(sent.isEmpty()); assertTrue(actions.isEmpty()) }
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
                listOf(AudioPort("local", "Test earpiece", AudioPortKind.EARPIECE),
                    AudioPort("speaker-id", "Test speaker", AudioPortKind.SPEAKER),
                    AudioPort("bt-id", "Test Bluetooth", AudioPortKind.BLUETOOTH))) }
            ui.onNodeWithTag("call_audio").performScrollTo().performClick()
            ui.onNodeWithTag("call_port_0").performScrollTo().assertIsSelected()
            ui.onNodeWithTag("call_port_2").performScrollTo().assertIsNotSelected().performClick()
            ui.runOnIdle { assertEquals(listOf("bt-id"), routes) }
        }
    }

    @Test fun audioTwoConfirmedLocalPortsToggleBothDirectionsOnlyAfterConfirmation() {
        val selection = mutableStateOf<String?>("phone-id")
        val pending = mutableStateOf<String?>(null)
        val routes = mutableListOf<String>()
        val protected = mutableStateOf(false)
        scenario().use { frame ->
            frame.onActivity { interactive(it, mutableStateOf(call(Call.STATE_ACTIVE)), mutableStateOf(false),
                protected, mutableListOf(), mutableListOf(), routes,
                listOf(AudioPort("phone-id", "Phone", AudioPortKind.EARPIECE),
                    AudioPort("speaker-id", "Speakerphone", AudioPortKind.SPEAKER)),
                audioSelection = selection, audioPending = pending) }
            ui.onNodeWithTag("call_audio").performScrollTo().performClick()
            ui.onNodeWithTag("call_port_0").assertDoesNotExist()
            ui.runOnIdle {
                assertEquals(listOf("speaker-id"), routes)
                pending.value = "speaker-id"
            }
            ui.onNodeWithTag("call_audio").assertIsNotEnabled().performTouchInput { click(center) }
            ui.runOnIdle {
                assertEquals(listOf("speaker-id"), routes)
                selection.value = "speaker-id"; pending.value = null
            }
            ui.onNodeWithTag("call_audio").assertIsEnabled().performClick()
            ui.onNodeWithTag("call_port_0").assertDoesNotExist()
            ui.runOnIdle {
                assertEquals(listOf("speaker-id", "phone-id"), routes)
                protected.value = true
            }
            ui.onNodeWithTag("call_audio").assertIsNotEnabled().performTouchInput { click(center) }
            ui.runOnIdle { assertEquals(listOf("speaker-id", "phone-id"), routes) }
        }
    }

    @Test fun audioUnconfirmedLocalPortOpensChooserWithoutImplicitDispatch() {
        val selection = mutableStateOf<String?>(null)
        val routes = mutableListOf<String>()
        scenario().use { frame ->
            frame.onActivity { interactive(it, mutableStateOf(call(Call.STATE_ACTIVE)), mutableStateOf(false),
                mutableStateOf(false), mutableListOf(), mutableListOf(), routes,
                listOf(AudioPort("phone-id", "Phone", AudioPortKind.EARPIECE),
                    AudioPort("speaker-id", "Speakerphone", AudioPortKind.SPEAKER)), audioSelection = selection) }
            ui.onNodeWithTag("call_audio").performScrollTo().performClick()
            ui.onNodeWithTag("call_port_0").performScrollTo().assertIsNotSelected()
            ui.onNodeWithTag("call_port_1").performScrollTo().assertIsNotSelected()
            ui.runOnIdle { assertTrue(routes.isEmpty()) }
        }
    }

    @Test fun fourActualOutgoingToolsPackAsTwoBalancedRows() {
        val calls=mutableStateOf(call(Call.STATE_DIALING))
        val ports=listOf(AudioPort("phone","Phone",AudioPortKind.EARPIECE),AudioPort("speaker","Speakerphone",AudioPortKind.SPEAKER))
        val actions=mutableListOf<String>()
        scenario().use { frame ->
            frame.onActivity { activity ->
                activity.setContent { DarkLinePhoneTheme {
                    BoxWithConstraints(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) {
                        val real=LocalDensity.current.density
                        val fit=minOf(maxWidth.value*real/393f,maxHeight.value*real/886f)
                        CompositionLocalProvider(LocalDensity provides Density(fit,1f)) {
                            Box(Modifier.size(393.dp,886.dp)) {
                                CallScreen(LiveSnapshot(listOf(calls.value),ports=ports,selectedPort="phone"),
                                    false,false,{},CallScreenBindings(action={_,verb->actions+=verb},digit={_,_->},
                                        route={}, addCall={}, callerCard={},carrierVideo={},incomingBackdrop={},
                                        chooseLine={},minimize={actions+="minimize"}))
                            }
                        }
                    }
                } }
            }
            fun bounds(tag:String)=ui.onNodeWithTag(tag,useUnmergedTree=true).fetchSemanticsNode().boundsInRoot
            ui.onNodeWithTag("call_keypad").assertIsNotEnabled()
            ui.onNodeWithTag("call_keypad_subtitle").assertDoesNotExist()
            val mute=bounds("call_mute");val keys=bounds("call_keypad")
            val audio=bounds("call_audio");val minimize=bounds("call_more")
            assertEquals(mute.center.y,keys.center.y,1f)
            assertEquals(audio.center.y,minimize.center.y,1f)
            assertTrue(audio.center.y>mute.center.y)
            assertEquals(mute.center.x,audio.center.x,1f)
            assertEquals(keys.center.x,minimize.center.x,1f)
            assertEquals(bounds("prism_avatar").center.x,bounds("prism_name").center.x,1f)
            val end=bounds("call_end")
            assertTrue("Outgoing console must be compact",bounds("prism_console").height < bounds("prism_safe_area").height*.43f)
            ui.onNodeWithTag("call_more").assertIsDisplayed().performClick()
            ui.runOnIdle { assertEquals(listOf("minimize"),actions) }
            ui.onNodeWithTag("call_end").assertIsDisplayed().performClick()
            ui.runOnIdle { assertEquals(listOf("minimize","end"),actions) }
            assertEquals(end.center.y,bounds("call_end").center.y,1f)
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
            Triple("locked-amoled-393",393 to 886,1f),
            Triple("outgoing-amoled-393",393 to 886,1f),
            Triple("outgoing-light-393",393 to 886,1f),
            Triple("outgoing-unknown-393",393 to 886,1f),
            Triple("outgoing-320-enlarged",320 to 640,2f),
            Triple("incoming-unknown-393",393 to 886,1f),
            Triple("active-unknown-393",393 to 886,1f),
            Triple("active-320-enlarged",320 to 640,2f)
        )
        val prefs=MediaPreferences(context);val oldTheme=prefs.themeMode;val oldPalette=prefs.paletteMode
        val folder=File(context.cacheDir,"prism-ux-evidence").apply{if(!exists())assertTrue(mkdir())}
        try {scenario().use { frame -> for((label,dimensions,scale) in cases) {
            val locked=label.startsWith("locked");val active=label.startsWith("active")
            val outgoing=label.startsWith("outgoing");val connectedOrOutgoing=active||outgoing
            val unknown=label.contains("unknown")
            frame.onActivity { activity ->
                WindowCompat.getInsetsController(activity.window,activity.window.decorView).hide(WindowInsetsCompat.Type.systemBars())
                prefs.themeMode=when{locked||label.contains("amoled")->"amoled";label.contains("light")->"light";else->"dark"}
                prefs.paletteMode="system"
                activity.setContent {DarkLinePhoneTheme {
                    BoxWithConstraints(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) {
                        val real=LocalDensity.current.density; val (w,h)=dimensions
                        val fit=minOf(maxWidth.value*real/w,maxHeight.value*real/h)
                        CompositionLocalProvider(LocalDensity provides Density(fit,scale)) {
                            Box(Modifier.size(w.dp,h.dp).testTag("evidence-"+label)){
                                val incoming=call(when{active->Call.STATE_ACTIVE;outgoing->Call.STATE_DIALING;else->Call.STATE_RINGING})
                                    .copy(hold=active,mute=true,name=if(unknown)null else "Example Person")
                                CallScreen(LiveSnapshot(calls=listOf(incoming),canAdd=active,
                                    ports=if(connectedOrOutgoing)listOf(AudioPort("local",context.tr("Phone","Телефон"),AudioPortKind.EARPIECE),
                                        AudioPort("speaker",context.tr("Speakerphone","Громкая связь"),AudioPortKind.SPEAKER)) else emptyList(),
                                    selectedPort=if(connectedOrOutgoing)"local" else null),
                                    keypad=false,locked=locked,showKeypad={},
                                    bindings=CallScreenBindings(action={_,_->},digit={_,_->},route={},addCall={},callerCard={},
                                        carrierVideo={},incomingBackdrop={},chooseLine={},minimize=if(connectedOrOutgoing)({}) else null),
                                    banner={Text("TEST",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.primary)})
                            }
                        }
                    }
                } }
            }
            ui.onNodeWithTag(if(connectedOrOutgoing)"call_end" else "call_answer").assertIsDisplayed()
            if(locked||unknown)ui.onNodeWithText("Example Person").assertDoesNotExist()
            else ui.onNodeWithText("Example Person",useUnmergedTree=true).assertIsDisplayed()
            if(!connectedOrOutgoing)ui.onNodeWithTag("call_decline").assertIsDisplayed()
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

    @Test fun actualRendererInteractionArchive() {
        assertTrue(Build.HARDWARE in setOf("ranchu","goldfish"))
        assertTrue(Session.stream.value.calls.isEmpty())
        val folder=File(context.cacheDir,"visual-call-variants").apply{mkdirs()}
        val errors=File(folder,"notes.txt")
        val fixture=mutableStateOf(call(Call.STATE_ACTIVE).copy(hold=true))
        val locked=mutableStateOf(false);val protected=mutableStateOf(false)
        val selection=mutableStateOf<String?>("ear")
        val routes=mutableListOf<String>();val actions=mutableListOf<String>();val replies=mutableListOf<Pair<String,String>>()
        val ports=listOf(AudioPort("ear",context.tr("Phone","Телефон"),AudioPortKind.EARPIECE),
            AudioPort("speaker",context.tr("Speakerphone","Громкая связь"),AudioPortKind.SPEAKER),
            AudioPort("bt",context.tr("Example Bluetooth","Тестовая Bluetooth-гарнитура"),AudioPortKind.BLUETOOTH))
        fun shot(label:String) {
            ui.waitForIdle()
            val bmp=ui.onNodeWithTag("reply_fixture").captureToImage().asAndroidBitmap()
            File(folder,label+".png").outputStream().use{assertTrue(bmp.compress(Bitmap.CompressFormat.PNG,100,it))}
            bmp.recycle()
        }
        fun step(label:String,block:()->Unit){try{block()}catch(t:Throwable){errors.appendText(label+": "+t.javaClass.simpleName+"\n")}}
        scenario().use{frame->
            frame.onActivity {
                WindowCompat.getInsetsController(it.window,it.window.decorView).hide(WindowInsetsCompat.Type.systemBars())
                interactive(it,fixture,locked,protected,replies,actions,routes,ports,
                    dimensions=393 to 886,fontScale=1.15f,audioSelection=selection)
            }
            ui.onNodeWithTag("call_end").assertIsDisplayed();shot("01-active")
            step("keypad"){
                ui.onNodeWithTag("call_keypad").performClick();shot("02-dtmf-keypad")
                ui.onNodeWithText("6").performScrollTo().performClick();shot("03-dtmf-digit-pressed")
                ui.onNodeWithTag("call_keypad").performClick()
            }
            step("audio"){
                ui.onNodeWithTag("call_audio").performClick();ui.onNodeWithTag("call_port_2").assertIsDisplayed();shot("04-audio-route-chooser")
                ui.onNodeWithTag("call_port_2").performScrollTo().performClick()
                ui.runOnIdle{selection.value="bt"};shot("05-audio-bluetooth-selected")
            }
            step("hold"){
                ui.onNodeWithTag("call_hold").performClick();ui.runOnIdle{fixture.value=fixture.value.copy(state=Call.STATE_HOLDING)}
                shot("06-held-simulated-state")
                ui.onNodeWithTag("call_hold").performClick();ui.runOnIdle{fixture.value=fixture.value.copy(state=Call.STATE_ACTIVE)}
                shot("07-resumed-simulated-state")
            }
            step("proximity"){ui.runOnIdle{protected.value=true};shot("08-proximity-touch-protected");ui.runOnIdle{protected.value=false}}
            step("lock"){ui.runOnIdle{locked.value=true};shot("09-active-locked-renderer");ui.runOnIdle{locked.value=false}}
            step("ringing"){
                ui.runOnIdle{fixture.value=fixture.value.copy(state=Call.STATE_RINGING,canRespondViaText=true)}
                shot("10-ringing-known")
                ui.onNodeWithTag("call_quick_reply").performScrollTo().performClick();awaitReplyTemplate();shot("11-reply-selector")
                ui.onNodeWithTag("call_reply_template_0").performScrollTo().performClick();shot("12-reply-preview")
                ui.onNodeWithTag("call_reply_cancel").performClick()
                ui.runOnIdle{locked.value=true};shot("13-ringing-private")
            }
            ui.runOnIdle{assertTrue(replies.isEmpty())}
        }
        assertTrue(Session.stream.value.calls.isEmpty())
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
