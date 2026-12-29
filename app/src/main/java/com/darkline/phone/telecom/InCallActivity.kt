package com.darkline.phone.telecom

import android.app.KeyguardManager
import android.telecom.VideoProfile
import com.darkline.phone.ui.MainActivity
import com.darkline.phone.media.DarkLinePhoneTheme
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.telecom.Call
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import android.os.SystemClock
import com.darkline.phone.ui.Glyph
import com.darkline.phone.ui.PhoneGlyph
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.darkline.phone.media.IncomingVideoBackdrop
import kotlinx.coroutines.delay
import java.util.Locale

class InCallActivity: ComponentActivity() {
    private var keypad by mutableStateOf(false)
    private var locked by mutableStateOf(true)
    private var registered=false
    private val lockEvents=object:BroadcastReceiver() {
        override fun onReceive(context:Context,intent:Intent){
            refreshWindowPrivacy(intent.action==Intent.ACTION_SCREEN_OFF)
        }
    }
    private fun secureScreen()=getSystemService(KeyguardManager::class.java)?.isKeyguardLocked!=false ||
        getSystemService(android.os.PowerManager::class.java)?.isInteractive!=true
    private fun refreshWindowPrivacy(forceLocked:Boolean=false) {
        val privateScreen=forceLocked || secureScreen()
        // Never allow capture on the lock screen or while device interactivity is unknown.
        // Keep the secure window as the default and only clear it for an explicit local opt-in.
        if (privateScreen || !CallPrivacy.allowUnlockedCallScreenshots(this))
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        locked=privateScreen
    }
    override fun onStart() {
        super.onStart(); refreshWindowPrivacy()
        val filter=IntentFilter().apply {addAction(Intent.ACTION_SCREEN_OFF);addAction(Intent.ACTION_SCREEN_ON);addAction(Intent.ACTION_USER_PRESENT)}
        // Protected broadcasts originate from Android, not other applications.
        registerReceiver(lockEvents,filter);registered=true
    }
    override fun onResume(){super.onResume();refreshWindowPrivacy();Session.refreshIfBound(this)}
    override fun onPause(){ window.addFlags(WindowManager.LayoutParams.FLAG_SECURE); Session.stream.value.calls.forEach { Session.service?.endToneFor(it.id) }; super.onPause() }
    override fun onStop(){window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);if(registered){unregisterReceiver(lockEvents);registered=false};locked=true;super.onStop()}
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        keypad=intent.getBooleanExtra("keypad",false)
        val initialCalls=Session.stream.value.calls
        setShowWhenLocked(initialCalls.isNotEmpty())
        setTurnScreenOn(initialCalls.any{it.state==Call.STATE_RINGING})
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContent { DarkLinePhoneTheme {
            val session by Session.stream.collectAsState()
            val canShow=session.calls.isNotEmpty()
            val mayWake=session.calls.any{it.state==Call.STATE_RINGING}
            SideEffect { setShowWhenLocked(canShow);setTurnScreenOn(mayWake) }
            val ended = session.lastEnded
            LaunchedEffect(session.availability, session.calls.isEmpty(), ended) {
                if (session.availability == CallAvailability.Ready && session.calls.isEmpty()) {
                    delay(if (ended == null) 650L else 4_000L)
                    val now = Session.stream.value
                    if (now.availability == CallAvailability.Ready && now.calls.isEmpty() && now.lastEnded == ended) finish()
                }
            }
            Surface(modifier = Modifier.fillMaxSize()) {
                if (session.calls.isNotEmpty()) LiveCallScreen(session,keypad,locked,{keypad=it})
                else Column(Modifier.fillMaxSize().systemBarsPadding().padding(24.dp),
                    verticalArrangement=Arrangement.Center,horizontalAlignment=Alignment.CenterHorizontally) {
                    Text(when {
                        ended != null -> when(ended.reason) {
                            EndReason.Busy -> tr("Line busy","Линия занята")
                            EndReason.Missed -> tr("Missed call","Пропущенный вызов")
                            EndReason.Rejected -> tr("Call declined","Вызов отклонён")
                            EndReason.Canceled -> tr("Call canceled","Вызов отменён")
                            EndReason.Error -> tr("Call failed","Не удалось выполнить вызов")
                            EndReason.Restricted -> tr("Call restricted","Вызов ограничен")
                            else -> tr("Call ended","Вызов завершён")
                        }
                        session.availability != CallAvailability.Ready -> tr("Connecting to phone service…","Подключение к службе телефона…")
                        else -> tr("No active call","Нет активного вызова")
                    }, style=MaterialTheme.typography.headlineSmall)
                    Spacer(Modifier.height(16.dp))
                    TextButton(onClick={finish()}) { Text(tr("Close","Закрыть")) }
                }
            }
        } }
    }
    override fun onNewIntent(intent:Intent) {
        super.onNewIntent(intent); setIntent(intent); refreshWindowPrivacy(); keypad=intent.getBooleanExtra("keypad",false)
    }
    companion object {
        fun intent(context:Context, keypad:Boolean) = Intent(context,InCallActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("keypad",keypad)
    }
}

/** Every operation or potentially private data lookup is explicitly supplied by the caller.
 * The debug lab supplies only in-memory callbacks; there are no live defaults. */
internal class CallScreenBindings(
    val action: (String, String) -> Unit,
    val digit: (String, Char) -> Unit,
    val route: (String) -> Unit,
    val addCall: () -> Unit,
    val callerCard: @Composable (LiveCall) -> Unit,
    val carrierVideo: @Composable (LiveCall) -> Unit,
    val incomingBackdrop: @Composable (LiveCall) -> Unit,
    val chooseLine: @Composable (LiveCall) -> Unit,
    val endTone: (String) -> Unit = {},
    val portrait: @Composable (LiveCall) -> Unit = {},
    val lockedName: (LiveCall) -> String? = { null },
)

@Composable
private fun LiveCallScreen(snapshot: LiveSnapshot, keypad:Boolean, locked:Boolean, showKeypad:(Boolean)->Unit) {
    val c = LocalContext.current
    val bindings = CallScreenBindings(
        action = { id, action -> Session.service?.apply(id, action) },
        digit = { id, digit -> Session.service?.digit(id, digit) },
        route = { key -> Session.service?.route(key) },
        addCall = { c.startActivity(Intent(c, MainActivity::class.java).setAction(Intent.ACTION_DIAL)) },
        callerCard = { call -> CallerCard(call.number, call.knownContactName ?: call.name) },
        portrait = { call -> CallPortrait(call.number) },
        endTone = { id -> Session.service?.endToneFor(id) },
        lockedName = { call -> call.knownContactName?.takeIf { call.presentation == CallerPresentation.Allowed && CallPrivacy.showKnownContactOnLock(c) } },
        carrierVideo = { call -> CarrierVideo(call) },
        incomingBackdrop = { call -> IncomingVideoBackdrop(call.number, Modifier.fillMaxSize()) },
        chooseLine = { call ->
            DialerTelecom.accounts(c).forEach { a ->
                OutlinedButton({ Session.service?.selectLine(call.id, a.handle) }) { Text(a.label) }
            }
        },
    )
    CallScreen(snapshot, keypad, locked, showKeypad, bindings)
}


// A single layout serves both Telecom and the isolated lab. Call identity, controls and
// decoration occupy separate slots: the destructive/answer controls never scroll away.
@Composable
internal fun CallScreen(snapshot: LiveSnapshot, keypad:Boolean, locked:Boolean, showKeypad:(Boolean)->Unit,
                        bindings: CallScreenBindings, banner: (@Composable () -> Unit)? = null) {
    val c = LocalContext.current
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val ringing = snapshot.calls.firstOrNull { it.state == Call.STATE_RINGING }
    val call = ringing ?: snapshot.calls.find { it.id == selected } ?: snapshot.calls.firstOrNull() ?: return
    val live = call.state == Call.STATE_ACTIVE
    val held = call.state == Call.STATE_HOLDING
    val restricted = call.presentation == CallerPresentation.Restricted
    val privateIdentity = locked || restricted || call.presentation==CallerPresentation.Unknown
    val title = if (locked) bindings.lockedName(call) ?: c.tr("Phone call","Вызов")
        else if (restricted) c.tr("Private number","Номер скрыт")
        else if (call.presentation==CallerPresentation.Unknown) c.tr("Unknown caller","Неизвестный абонент")
        else call.knownContactName?.takeIf { it.isNotBlank() } ?: call.title(c)
    val subtitle = if (privateIdentity) null else call.number?.takeIf { it.isNotBlank() && it != title }
    val account = if (privateIdentity) null else call.account?.takeUnless { it.isBlank() }
    val palette = MaterialTheme.colorScheme
    val locale = LocalConfiguration.current.locales[0] ?: Locale.ROOT
    var menu by remember(call.id, locked, call.state) { mutableStateOf<String?>(null) }
    val pending = snapshot.pendingActions.any { it.startsWith(call.id + ":") }
    val act: (String)->Unit = { verb -> if(!pending) bindings.action(call.id, verb) }
    val latestBindings by rememberUpdatedState(bindings)
    DisposableEffect(call.id, keypad, live) { onDispose { latestBindings.endTone(call.id) } }
    // Don't transmit queued digits to a newly selected/held/removed call.
    LaunchedEffect(call.id, live, locked) { if (!live || locked) showKeypad(false) }
    BackHandler(enabled=keypad && live) { showKeypad(false) }
    val media = ringing != null && !privateIdentity
    val elapsed = if ((live || held) && call.connectedElapsed != null) {
        val anchor = call.connectedElapsed
        var running by remember(call.id, anchor) { mutableLongStateOf((SystemClock.elapsedRealtime()-anchor).coerceAtLeast(0L)/1000L) }
        LaunchedEffect(call.id, anchor) { while (true) {
            val ms = (SystemClock.elapsedRealtime()-anchor).coerceAtLeast(0L)
            running = ms / 1000L; delay(1000L-ms%1000L)
        } }
        String.format(Locale.ROOT,"%d:%02d",running/60,running%60)
    } else null
    val identity: @Composable ()->Unit = {
        Column(Modifier.fillMaxWidth(), verticalArrangement=Arrangement.spacedBy(3.dp)) {
            banner?.invoke()
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(callState(c,call.state), Modifier.weight(1f,fill=false), color=palette.primary,
                    style=MaterialTheme.typography.labelLarge, maxLines=1,overflow=TextOverflow.Ellipsis)
                if (account != null) Surface(shape=CircleShape,color=palette.secondaryContainer) {
                    Text(account,Modifier.padding(horizontal=8.dp,vertical=3.dp),color=palette.onSecondaryContainer,
                        style=MaterialTheme.typography.labelMedium,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                if(elapsed != null) Text(elapsed,color=palette.onSurfaceVariant,style=MaterialTheme.typography.labelLarge)
            }
            Text(title, style=MaterialTheme.typography.headlineMedium.copy(fontWeight=FontWeight.SemiBold),
                maxLines=2, overflow=TextOverflow.Ellipsis, color=palette.onSurface)
            if (subtitle!=null) Text(subtitle,style=MaterialTheme.typography.bodyLarge,color=palette.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis)
            if(!privateIdentity) bindings.callerCard(call)
        }
    }
    val focus: @Composable (Modifier)->Unit = { modifier ->
        Box(modifier,contentAlignment=Alignment.Center) {
            // A prepared video paints over the fallback, never under a giant avatar or prose.
            val baseColor = palette.surface
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(baseColor,palette.surfaceContainerLow,baseColor))))
            Surface(Modifier.size(76.dp),shape=CircleShape,color=palette.secondaryContainer,contentColor=palette.onSecondaryContainer) {
                Box(contentAlignment=Alignment.Center) {
                    val initials = if(privateIdentity || title.firstOrNull()?.isLetter()!=true) "" else title.split(' ').filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1) }.uppercase(locale)
                    if (initials.isNotEmpty()) Text(initials,style=MaterialTheme.typography.headlineSmall)
                    else Glyph(if (privateIdentity) PhoneGlyph.Shield else PhoneGlyph.Person,Modifier.size(30.dp))
                }
            }
            if (!privateIdentity) bindings.portrait(call)
            if (media) bindings.incomingBackdrop(call)
        }
    }
    val activeTools: @Composable ()->Unit = {
        if (!locked && live && call.videoSession && VideoProfile.isVideo(call.videoState)) bindings.carrierVideo(call)
        if (snapshot.calls.size > 1) {
            snapshot.calls.filter { it.id!=call.id }.forEach { other ->
                OutlinedButton({ selected=other.id; showKeypad(false) }) {
                    Text((if(locked || other.presentation!=CallerPresentation.Allowed) c.tr("Other call","Другой вызов") else other.title(c))+" · "+callState(c,other.state),
                        maxLines=2,overflow=TextOverflow.Ellipsis)
                }
            }
        }
        if (call.state == Call.STATE_SELECT_PHONE_ACCOUNT) bindings.chooseLine(call)
        if (!(keypad && live) && (live || held || call.state==Call.STATE_DIALING || call.state==Call.STATE_CONNECTING)) {
            val cells = buildList<CallTile> {
                if(call.mute) add(CallTile(PhoneGlyph.Microphone, if(snapshot.muted)c.tr("Unmute","Вкл. микрофон") else c.tr("Mute","Выкл. микрофон"),snapshot.muted,!pending){act("mute")})
                if(snapshot.ports.isNotEmpty()) add(CallTile(PhoneGlyph.Speaker,c.tr("Audio","Звук"),false,snapshot.routePending==null){menu="route"})
                if(live) add(CallTile(PhoneGlyph.Keypad,c.tr("Keypad","Клавиши"),keypad,true){showKeypad(!keypad)})
                if(call.hold && (live || held)) add(CallTile(if(held)PhoneGlyph.Play else PhoneGlyph.Hold,if(held)c.tr("Resume","Возобновить") else c.tr("Hold","Удержать"),held,!pending){act(if(held)"resume" else "hold")})
                if(snapshot.canAdd && (live || held) && !locked) add(CallTile(PhoneGlyph.Add,c.tr("Add call","Добавить вызов"),false,!pending,bindings.addCall))
                if(call.merge || call.mergeTargets.isNotEmpty()) add(CallTile(PhoneGlyph.Merge,c.tr("Merge calls","Объединить"),false,!pending){
                    when(call.mergeTargets.size){ 0 -> act("merge"); 1 -> act("merge:"+call.mergeTargets.single()); else -> menu="merge" }
                })
                if(call.swap) add(CallTile(PhoneGlyph.Swap,c.tr("Swap","Переключить"),false,!pending){act("swap")})
            }
            CallTools(cells)
        }
        if (call.postDialWait && live) {
            Text(c.tr("Send the remaining dial tones?","Передать оставшиеся тональные сигналы?"))
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Button({act("continue-dtmf")},enabled=!pending){Text(c.tr("Send","Передать"))}
                OutlinedButton({act("cancel-dtmf")},enabled=!pending){Text(c.tr("Cancel","Отмена"))}
            }
        }
        if(keypad && live) {
            // DTMF can contain PINs; never display a history, store digits or log input.
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                Text(c.tr("Touch tones","Тональный набор"),style=MaterialTheme.typography.titleMedium)
                TextButton({showKeypad(false)}){Text(c.tr("Close keypad","Скрыть клавиши"))}
            }
            listOf("123","456","789","*0#").forEach { row ->
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    row.forEach { k -> FilledTonalButton({bindings.digit(call.id,k)},Modifier.weight(1f).heightIn(min=48.dp)) {Text(k.toString())} }
                }
            }
        }
    }
    val actionDock: @Composable ()->Unit = {
        Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=8.dp),horizontalAlignment=Alignment.CenterHorizontally) {
            if(snapshot.operationError!=null || snapshot.routeError) {
                Text(if(snapshot.routeError)c.tr("Couldn't switch audio output","Не удалось переключить звук")
                    else when(snapshot.operationError) {
                        CallOperationError.Timeout -> c.tr("No confirmation from the phone network.","Телефонная сеть не подтвердила действие.")
                        CallOperationError.Rejected -> c.tr("This action was declined.","Действие отклонено.")
                        else -> c.tr("Action unavailable for this call.","Действие недоступно для этого вызова.")
                    },
                    Modifier.semantics { liveRegion=LiveRegionMode.Polite },color=palette.error,style=MaterialTheme.typography.labelMedium,maxLines=2,overflow=TextOverflow.Ellipsis)
            }
            if(pending) Text(c.tr("Awaiting phone service…","Ожидание ответа службы телефона…"),color=palette.onSurfaceVariant,style=MaterialTheme.typography.labelMedium,
                modifier=Modifier.semantics{liveRegion=LiveRegionMode.Polite})
            if(ringing!=null) {
                if(snapshot.calls.size>1) Text(c.tr("Answer or decline the incoming call: ","Принять или отклонить входящий вызов: ")+title,
                    style=MaterialTheme.typography.labelMedium,maxLines=1,overflow=TextOverflow.Ellipsis)
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically){
                    TextButton({act("quiet")},enabled=!pending) { Glyph(PhoneGlyph.Silent,Modifier.size(18.dp)); Spacer(Modifier.width(6.dp));Text(c.tr("Silence ringer","Заглушить звонок")) }
                    if(!locked && call.videoSession && VideoProfile.isVideo(call.videoState)) TextButton({act("answer-video")},enabled=!pending){Text(c.tr("Answer video","Принять видео"))}
                }
                Row(Modifier.widthIn(max=480.dp).fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    CallDecision(c.tr("Decline","Отклонить"), false, !pending, Modifier.weight(1f).testTag("call_decline")){act("reject")}
                    CallDecision(c.tr("Answer","Ответить"), true, !pending, Modifier.weight(1f).testTag("call_answer")){act("answer")}
                }
            } else if(call.state!=Call.STATE_DISCONNECTED && call.state!=Call.STATE_DISCONNECTING) {
                CallDecision(c.tr("End call","Завершить"),false,!pending,Modifier.widthIn(max=420.dp).fillMaxWidth().testTag("call_end")){act("end")}
            }
        }
    }
    Surface(Modifier.fillMaxSize(),color=palette.surface) {
        BoxWithConstraints(Modifier.fillMaxSize().systemBarsPadding()) {
            val landscape = maxWidth > maxHeight && maxWidth >= 480.dp
            val identityHeight = (maxHeight * .40f).coerceAtLeast(72.dp)
            if(landscape) {
                Row(Modifier.fillMaxSize()) {
                    Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        identity(); if(ringing==null) activeTools()
                    }
                    Column(Modifier.weight(1f).fillMaxHeight(),horizontalAlignment=Alignment.CenterHorizontally) {
                        if(ringing!=null) focus(Modifier.fillMaxWidth().weight(1f)) else Spacer(Modifier.weight(1f))
                        actionDock()
                    }
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    if(ringing!=null) {
                        Column(Modifier.fillMaxWidth().weight(1f)) {
                            Column(Modifier.fillMaxWidth().heightIn(max=identityHeight).verticalScroll(rememberScrollState()).padding(horizontal=20.dp,vertical=12.dp)) { identity() }
                            focus(Modifier.fillMaxWidth().weight(1f))
                        }
                    } else {
                        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal=20.dp,vertical=12.dp),
                            verticalArrangement=Arrangement.spacedBy(12.dp)) { identity(); activeTools() }
                    }
                    actionDock()
                }
            }
        }
    }
    if(menu != null) AlertDialog(onDismissRequest={menu=null},title={Text(if(menu=="route")c.tr("Audio output","Выход звука") else c.tr("Merge with","Объединить с"))},
        text={Column(Modifier.verticalScroll(rememberScrollState())) {
            if(menu=="route") snapshot.ports.forEach { p ->
                TextButton({bindings.route(p.key);menu=null}){Text((if(snapshot.selectedPort==p.key)"✓ " else "")+p.label)}
            } else snapshot.calls.filter { it.id in call.mergeTargets }.forEachIndexed { idx, other ->
                TextButton({act("merge:"+other.id);menu=null}) {Text(if(locked || other.presentation!=CallerPresentation.Allowed) c.tr("Call","Вызов")+" "+(idx+1) else other.title(c))}
            }
        }},confirmButton={TextButton({menu=null}){Text(c.tr("Close","Закрыть"))}})
}

private data class CallTile(val icon:PhoneGlyph,val label:String,val selected:Boolean,val enabled:Boolean,val click:()->Unit)
@Composable private fun CallTools(cells:List<CallTile>) {
    val colors=MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns=if(maxWidth<305.dp || androidx.compose.ui.platform.LocalDensity.current.fontScale>=1.6f) 2 else 3
        Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
            cells.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    row.forEach { t ->
                        Surface(onClick=t.click,modifier=Modifier.weight(1f).heightIn(min=72.dp),enabled=t.enabled,
                            shape=RoundedCornerShape(18.dp),color=if(t.selected)colors.primaryContainer else colors.surfaceContainerLow,
                            contentColor=if(t.selected)colors.onPrimaryContainer else colors.onSurface) {
                            Column(Modifier.padding(6.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
                                Glyph(t.icon,Modifier.size(23.dp))
                                Spacer(Modifier.height(4.dp))
                                Text(t.label,style=MaterialTheme.typography.labelMedium,textAlign=TextAlign.Center,maxLines=3,overflow=TextOverflow.Ellipsis)
                            }
                        }
                    }
                    repeat(columns-row.size){Spacer(Modifier.weight(1f))}
                }
            }
        }
    }
}

@Composable private fun CallDecision(label:String,positive:Boolean,enabled:Boolean,modifier:Modifier=Modifier,onClick:()->Unit) {
    Button(onClick=onClick,enabled=enabled,modifier=modifier.heightIn(min=58.dp),shape=RoundedCornerShape(22.dp),
        colors=ButtonDefaults.buttonColors(containerColor=if(positive)Color(0xFF197145) else Color(0xFFAB3439),
            contentColor=Color.White),contentPadding=PaddingValues(horizontal=7.dp,vertical=7.dp)) {
        Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
            Glyph(PhoneGlyph.Call,Modifier.size(20.dp).rotate(if(positive)0f else 135f))
            Text(label,textAlign=TextAlign.Center,style=MaterialTheme.typography.labelLarge)
        }
    }
}
