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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
            locked=intent.action==Intent.ACTION_SCREEN_OFF || secureScreen()
        }
    }
    private fun secureScreen()=getSystemService(KeyguardManager::class.java)?.isKeyguardLocked!=false
    override fun onStart() {
        super.onStart(); locked=secureScreen()
        val filter=IntentFilter().apply {addAction(Intent.ACTION_SCREEN_OFF);addAction(Intent.ACTION_SCREEN_ON);addAction(Intent.ACTION_USER_PRESENT)}
        // Protected broadcasts originate from Android, not other applications.
        registerReceiver(lockEvents,filter);registered=true
    }
    override fun onResume(){super.onResume();locked=secureScreen()}
    override fun onStop(){if(registered){unregisterReceiver(lockEvents);registered=false};locked=true;super.onStop()}
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        keypad=intent.getBooleanExtra("keypad",false)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContent { DarkLinePhoneTheme {
            val session by Session.stream.collectAsState()
            LaunchedEffect(session.calls.isEmpty()) {
                if(session.calls.isEmpty()) { delay(650); if(Session.stream.value.calls.isEmpty()) finish() }
            }
            Surface(modifier=Modifier.fillMaxSize()) {
                if(session.calls.isNotEmpty()) LiveCallScreen(session,keypad,locked,{keypad=it}) else Box(contentAlignment=Alignment.Center){
                    Text(tr("No active call","Нет активного вызова"))
                }
            }
        } }
    }
    override fun onNewIntent(intent:Intent) {
        super.onNewIntent(intent); setIntent(intent); keypad=intent.getBooleanExtra("keypad",false)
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
    val digit: (String, String) -> Unit,
    val route: (String) -> Unit,
    val addCall: () -> Unit,
    val callerCard: @Composable (LiveCall) -> Unit,
    val carrierVideo: @Composable (LiveCall) -> Unit,
    val incomingBackdrop: @Composable (LiveCall) -> Unit,
    val chooseLine: @Composable (LiveCall) -> Unit,
)

@Composable
private fun LiveCallScreen(snapshot: LiveSnapshot, keypad:Boolean, locked:Boolean, showKeypad:(Boolean)->Unit) {
    val c = LocalContext.current
    val bindings = CallScreenBindings(
        action = { id, action -> Session.service?.apply(id, action) },
        digit = { id, digit -> Session.service?.digit(id, digit) },
        route = { key -> Session.service?.route(key) },
        addCall = { c.startActivity(Intent(c, MainActivity::class.java).setAction(Intent.ACTION_DIAL)) },
        callerCard = { call -> CallerCard(call.number, call.name) },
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

@Composable
internal fun CallScreen(snapshot: LiveSnapshot, keypad:Boolean, locked:Boolean, showKeypad:(Boolean)->Unit,
                        bindings: CallScreenBindings, banner: (@Composable () -> Unit)? = null) {
    val c=LocalContext.current
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val ringing=snapshot.calls.firstOrNull { it.state==Call.STATE_RINGING }
    val call=ringing ?: snapshot.calls.find { it.id==selected } ?: snapshot.calls.first()
    val title=if(locked) c.tr("Phone call","Вызов") else call.title(c)
    var chooseRoute by remember(call.id) { mutableStateOf(false) }
    val act: (String)->Unit = { bindings.action(call.id, it) }
    Box(Modifier.fillMaxSize()) {
        if(ringing!=null && !locked) {
            bindings.incomingBackdrop(call)
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha=.65f)))
        }
        // Incoming screens have a dark scrim even in the light theme; keep caller text legible.
        val foreground = if (ringing != null && !locked) Color.White else LocalContentColor.current
        CompositionLocalProvider(LocalContentColor provides foreground) {
        Column(Modifier.fillMaxSize().systemBarsPadding().verticalScroll(rememberScrollState())
            .padding(horizontal=24.dp,vertical=26.dp),verticalArrangement=Arrangement.spacedBy(12.dp),
            horizontalAlignment=Alignment.CenterHorizontally) {
            banner?.invoke()
            Text("DarkLine Phone",style=MaterialTheme.typography.labelLarge,color=if(ringing != null && !locked) Color.White else MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(8.dp))
            Text(callState(c,call.state),style=MaterialTheme.typography.titleMedium)
            Text(title,style=MaterialTheme.typography.headlineMedium)
            if(!locked) bindings.callerCard(call)
            if(!locked && call.account!=null) Text(call.account,style=MaterialTheme.typography.bodySmall)
            if(call.state==Call.STATE_ACTIVE && call.since>0) {
                var seconds by remember(call.id,call.since) { mutableLongStateOf(0L) }
                LaunchedEffect(call.id,call.since) { while(true){ seconds=((System.currentTimeMillis()-call.since)/1000).coerceAtLeast(0); delay(1000) } }
                Text(String.format(Locale.ROOT,"%d:%02d",seconds/60,seconds%60),style=MaterialTheme.typography.titleLarge)
            }
            if(ringing!=null) {
                Spacer(Modifier.height(30.dp))
                if(call.videoSession && VideoProfile.isVideo(call.videoState)) Button({act("answer-video")}){Text(c.tr("Answer video","Принять видеозвонок"))}
                OutlinedButton({act("quiet")}){Text(c.tr("Silence ringer","Заглушить звонок"))}
                Button({act("answer")},modifier=Modifier.fillMaxWidth()) { Text(c.tr("Answer","Ответить")) }
                EndButton(c.tr("Decline","Отклонить")){act("reject")}
            } else {
                if(!locked && call.videoSession && VideoProfile.isVideo(call.videoState) && call.state==Call.STATE_ACTIVE) {
                    bindings.carrierVideo(call)
                }
                if(snapshot.canAdd && call.state in setOf(Call.STATE_ACTIVE,Call.STATE_HOLDING) && !locked) {
                    OutlinedButton(bindings.addCall) { Text(c.tr("Add call","Добавить вызов")) }
                }
                if(snapshot.calls.size>1) {
                    snapshot.calls.filter { it.id!=call.id }.forEach { other ->
                        OutlinedButton({selected=other.id;showKeypad(false)}) {
                            Text((if(locked)c.tr("Other call","Другой вызов") else other.title(c))+" · "+callState(c,other.state))
                        }
                    }
                }
                if(call.state==Call.STATE_SELECT_PHONE_ACCOUNT) {
                    bindings.chooseLine(call)
                }
                if(call.state in setOf(Call.STATE_ACTIVE,Call.STATE_HOLDING,Call.STATE_DIALING,Call.STATE_CONNECTING)) {
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        if(call.mute) OutlinedButton({act("mute")}) {
                            Text(if(snapshot.muted)c.tr("Unmute","Вкл. микрофон") else c.tr("Mute","Выкл. микрофон"))
                        }
                        if(snapshot.ports.isNotEmpty()) OutlinedButton({chooseRoute=true}) { Text(c.tr("Audio","Звук")) }
                    }
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        if(call.hold && call.state==Call.STATE_ACTIVE) OutlinedButton({act("hold")}) {Text(c.tr("Hold","Удержать"))}
                        if(call.hold && call.state==Call.STATE_HOLDING) Button({act("resume")}) {Text(c.tr("Resume","Возобновить"))}
                        if(call.state==Call.STATE_ACTIVE) OutlinedButton({showKeypad(!keypad)}) {Text(c.tr("Keypad","Клавиши"))}
                    }
                    if(call.merge) OutlinedButton({act("merge")}){ Text(c.tr("Merge calls","Объединить")) }
                    if(call.swap) OutlinedButton({act("swap")}){ Text(c.tr("Swap","Переключить")) }
                }
                if(call.postDialWait && call.state==Call.STATE_ACTIVE) {
                    Text(c.tr("Send the remaining dial tones?","Передать оставшиеся тональные сигналы?"))
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        Button({act("continue-dtmf")}){Text(c.tr("Send","Передать"))}
                        OutlinedButton({act("cancel-dtmf")}){Text(c.tr("Cancel","Отмена"))}
                    }
                }
                if(keypad && call.state==Call.STATE_ACTIVE) {
                    // Don't display/save digits: DTMF may contain a bank PIN or verification code.
                    listOf("123","456","789","*0#").forEach { row ->
                        Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) { row.forEach { k ->
                            FilledTonalButton({bindings.digit(call.id,k)},modifier=Modifier.sizeIn(minWidth=62.dp,minHeight=48.dp)){Text(k.toString())}
                        } }
                    }
                }
                EndButton(c.tr("End call","Завершить")){act("end")}
            }
            if(snapshot.routeError) Text(c.tr("Couldn't switch audio output","Не удалось переключить звук"),color=MaterialTheme.colorScheme.error)
        }
        }
    }
    if(chooseRoute) AlertDialog(onDismissRequest={chooseRoute=false},title={Text(c.tr("Audio output","Выход звука"))},
        text={Column { snapshot.ports.forEach { p->
            TextButton({bindings.route(p.key);chooseRoute=false}) { Text((if(snapshot.selectedPort==p.key)"✓ " else "")+p.label) }
        } }},confirmButton={TextButton({chooseRoute=false}){Text(c.tr("Close","Закрыть"))}})
}
@Composable private fun EndButton(label:String, onClick:()->Unit) {
    Button(onClick,Modifier.fillMaxWidth(),colors=ButtonDefaults.buttonColors(containerColor=MaterialTheme.colorScheme.errorContainer,contentColor=MaterialTheme.colorScheme.onErrorContainer)) { Text(label) }
}
