package com.darkline.phone.sip

import android.app.KeyguardManager
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import android.view.WindowManager
import android.content.ContextWrapper
import android.app.Activity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Isolated above-keyguard surface. Never render peer identifiers, previously entered destinations
 * or account settings, even for a single frame during lock/unlock transitions. */
class SipCallActivity:ComponentActivity(){
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val targetToken=intent.getStringExtra("call_token")
        setContent{
            val state by SipActions.state.collectAsState()
            val incoming=state.phase in setOf("IncomingReceived","IncomingEarlyMedia")
            val forThisCall=targetToken!=null && state.callToken==targetToken
            LaunchedEffect(state.callToken,state.running){
                if(!state.running || targetToken!=null && !forThisCall)finish()
            }
            MaterialTheme{Surface(Modifier.fillMaxSize()){
                Column(Modifier.padding(24.dp),verticalArrangement=Arrangement.Center){
                    Text(if(incoming && forThisCall) sipText("Incoming SIP call","Входящий SIP-звонок") else "DarkLine • SIP",
                        style=MaterialTheme.typography.headlineMedium)
                    if(forThisCall && state.phase.isNotEmpty()){
                        if(incoming)Button(onClick={SipActions.send(this@SipCallActivity,SipActions.ACCEPT,callToken=targetToken)}){Text(sipText("Answer","Ответить"))}
                        OutlinedButton(onClick={SipActions.send(this@SipCallActivity,SipActions.END,callToken=targetToken)}){Text(sipText("End call","Завершить"))}
                    }else Text(sipText("Open the app to manage your SIP account.","Чтобы управлять SIP-аккаунтом, откройте приложение."))
                    TextButton(onClick={finish()}){Text(sipText("Close","Закрыть"))}
                }
            }}
        }
    }
}

@Composable
fun SipSettings(onBack:()->Unit,initialDestination:String=""){
    val ctx=LocalContext.current
    fun tr(en:String,ru:String)=ctx.sipText(en,ru)
    val state by SipActions.state.collectAsState()
    val vault=remember(ctx){SipVault(ctx)}
    val scope=rememberCoroutineScope()
    var busy by remember{mutableStateOf(false)}
    var exists by remember{mutableStateOf(false)}
    var editing by remember{mutableStateOf(false)}
    var notice by remember{mutableStateOf("")}
    var forget by remember{mutableStateOf(false)}
    var user by remember{mutableStateOf("")}
    var domain by remember{mutableStateOf("")}
    var registrar by remember{mutableStateOf("")}
    var authName by remember{mutableStateOf("")}
    var stun by remember{mutableStateOf("")}
    var consentFor by remember{mutableStateOf<String?>(null)}
    var secret by remember{mutableStateOf("")} // deliberately NOT saved in Activity state
    var transport by remember{mutableStateOf("TLS")}
    var requireSrtp by remember{mutableStateOf(true)}
    var insecureOK by remember{mutableStateOf(false)}
    var dest by rememberSaveable(initialDestination){mutableStateOf(initialDestination)}
    var tone by remember{mutableStateOf("")}
    DisposableEffect(editing,ctx) {
        val activity=generateSequence(ctx as android.content.Context?){(it as? ContextWrapper)?.baseContext}.filterIsInstance<Activity>().firstOrNull()
        val flag=WindowManager.LayoutParams.FLAG_SECURE
        val added=editing && activity!=null && (activity.window.attributes.flags and flag)==0
        if(added)activity?.window?.addFlags(flag)
        onDispose{if(added)activity?.window?.clearFlags(flag)}
    }
    var loaded by remember{mutableStateOf(false)}
    fun populate(p:SipProfile?){exists=p!=null;user=p?.user.orEmpty();registrar=p?.registrar.orEmpty();domain=p?.domain.orEmpty();authName=p?.authUser.orEmpty();transport=p?.transport?:"TLS";stun=p?.stun.orEmpty();requireSrtp=p?.srtp?:true;secret="";insecureOK=false}
    LaunchedEffect(vault){try{val p=withContext(Dispatchers.IO){vault.read()};populate(p);editing=p==null}catch(_:Exception){notice=tr("Stored account cannot be unlocked. Remove and enter it again.","Не удалось открыть сохранённый аккаунт. Удалите его и введите снова.");exists=true} finally{loaded=true}}
    val renderedCallToken=state.callToken
    fun send(action:String,arg:String?=null){
        runCatching{SipActions.send(ctx,action,arg,renderedCallToken)}.onFailure{notice=tr("Android did not allow this action","Android не разрешил это действие")}
    }
    fun lanGranted() = Build.VERSION.SDK_INT<37 || ctx.checkSelfPermission(SipAddress.LOCAL_NETWORK_PERMISSION)==PackageManager.PERMISSION_GRANTED
    var connectAfterLan by rememberSaveable{mutableStateOf(false)}
    val lanPerm=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){allowed->
        val connectNow=connectAfterLan;connectAfterLan=false
        if(allowed){
            notice=tr("Local network access allowed. If registration previously failed, disconnect and reconnect.","Доступ к локальной сети разрешён. Если регистрация не удалась, отключите и подключите аккаунт снова.")
            if(connectNow){notice="";send(SipActions.START)}
        }else notice=tr("Local network access denied. Private SIP servers will not work; a public SIP account can work without it.","Доступ к локальной сети запрещён. Внутренние SIP-серверы недоступны, публичный SIP может работать без него.")
    }
    fun beginAfterPermissions(){
        if(!lanGranted() && listOf(registrar,stun).any(SipAddress::localHost)){
            connectAfterLan=true;lanPerm.launch(SipAddress.LOCAL_NETWORK_PERMISSION)
        }else send(SipActions.START)
    }
    val perm=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){
        if(ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED &&
            ctx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE)==PackageManager.PERMISSION_GRANTED &&
            (Build.VERSION.SDK_INT<33 || ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED)) beginAfterPermissions()
        else notice=tr("Enable microphone, phone and call notifications permissions to receive SIP calls without interfering with cellular calls.","Разрешите микрофон, доступ к телефону и уведомления для SIP, чтобы не мешать звонкам через SIM.")
    }
    fun connect(){
        val req=mutableListOf(Manifest.permission.RECORD_AUDIO,Manifest.permission.READ_PHONE_STATE)
        if(Build.VERSION.SDK_INT>=33)req.add(Manifest.permission.POST_NOTIFICATIONS)
        if(req.all{ctx.checkSelfPermission(it)==PackageManager.PERMISSION_GRANTED})beginAfterPermissions() else perm.launch(req.toTypedArray())
    }
    fun phase(name:String)=when(name){
        "IncomingReceived","IncomingEarlyMedia"->tr("Incoming call","Входящий звонок");"OutgoingRinging"->tr("Ringing","Идёт вызов")
        "OutgoingInit","OutgoingProgress","OutgoingEarlyMedia"->tr("Calling","Набор");"Connected","StreamsRunning"->tr("Connected","Разговор")
        "Paused","Pausing","PausedByRemote"->tr("On hold","Удержание");"Resuming"->tr("Resuming","Возобновление");else->name
    }
    val incoming=state.phase=="IncomingReceived" || state.phase=="IncomingEarlyMedia"
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        TextButton(onClick=onBack){Text(tr("← Back","← Назад"))}
        Text(tr("SIP voice","SIP-телефония"),style=MaterialTheme.typography.headlineMedium)
        Text(when{!state.running->tr("Offline","Отключено");state.registered->tr("Registered","Зарегистрирован");state.registration=="Failed"->tr("Registration failed. Check address and credentials.","Не удалось зарегистрироваться. Проверьте адрес и пароль.");else->tr("Registering…","Регистрация…")})
        val warning=notice.ifEmpty{state.error}
        if(warning.isNotEmpty())Text(warning,color=MaterialTheme.colorScheme.error)
        if(!loaded)LinearProgressIndicator()
        if(Build.VERSION.SDK_INT>=37 && !lanGranted() && state.phase.isEmpty()){
            TextButton(onClick={connectAfterLan=false;lanPerm.launch(SipAddress.LOCAL_NETWORK_PERMISSION)}){Text(tr("Allow SIP on the local network","Разрешить SIP в локальной сети"))}
            Text(tr("Only needed for a private PBX or a hostname resolving to a local address. Public SIP accounts do not require it.","Только для локальной АТС или домена, ведущего на частный адрес. Для публичного SIP необязательно."),style=MaterialTheme.typography.bodySmall)
        }
        if(state.phase.isNotEmpty()){
            Text(phase(state.phase)+" • "+state.peer,style=MaterialTheme.typography.titleMedium)
            if(state.encrypted)Text(tr("Encrypted media: SRTP","Звук защищён: SRTP"))
            if(state.recording)Text(tr("Recording this call","Идёт запись разговора"),color=MaterialTheme.colorScheme.error)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                if(incoming)Button(onClick={send(SipActions.ACCEPT)}){Text(tr("Answer","Ответить"))}
                Button(onClick={send(SipActions.END)}){Text(if(incoming)tr("Reject","Отклонить") else tr("End call","Завершить"))}
            }
            if(state.phase in setOf("StreamsRunning","Paused","PausedByRemote")){
                Row{
                    TextButton(enabled=!state.voicemail,onClick={send(SipActions.MUTE)}){Text(if(state.muted)tr("Unmute","Вкл. микрофон") else tr("Mute","Выкл. микрофон"))}
                    TextButton(enabled=state.phase!="PausedByRemote",onClick={send(SipActions.HOLD)}){Text(if(state.phase=="Paused")tr("Resume","Продолжить") else tr("Hold","Удержать"))}
                }
                if(state.phase=="StreamsRunning" && !state.voicemail){
                    TextButton(enabled=!state.recordedSegment,onClick={if(state.recording)send(SipActions.RECORD) else consentFor=renderedCallToken}){Text(if(state.recording)tr("Stop recording","Остановить запись") else if(state.recordedSegment)tr("Recording stopped","Запись остановлена") else tr("Record this call","Записать разговор"))}
                }
                if(state.routes.size>1){
                    Text(tr("Audio output","Вывод звука"))
                    state.routes.forEach{(id,label)->TextButton(onClick={send(SipActions.ROUTE,id)},enabled=state.selectedRoute!=id){Text(label)}}
                }
                OutlinedTextField(value=tone,onValueChange={s->if(s.all{it in "0123456789*#"} && s.length<=64){if(s.startsWith(tone))s.drop(tone.length).forEach{send(SipActions.DTMF,it.toString())};tone=s}},singleLine=true,label={Text("DTMF")})
            }
        }else if(state.registered){
            OutlinedTextField(dest,{dest=it},Modifier.fillMaxWidth(),singleLine=true,label={Text(tr("Extension or SIP address","Добавочный номер или SIP-адрес"))})
            Button(enabled=dest.isNotBlank(),onClick={send(SipActions.DIAL,dest)}){Text(tr("Call via SIP","Позвонить через SIP"))}
        }
        if(state.running){
            if(state.phase.isEmpty())OutlinedButton(onClick={send(SipActions.STOP)}){Text(tr("Disconnect account","Отключить аккаунт"))}
        }else if(loaded){
            if(!editing && exists){
                if(user.isNotBlank())Text(user+"@"+domain)
                Button(onClick={notice="";connect()}){Text(tr("Connect account","Подключить аккаунт"))}
                TextButton(onClick={editing=true}){Text(tr("Edit account","Изменить аккаунт"))}
                TextButton(onClick={forget=true}){Text(tr("Remove saved account","Удалить сохранённый аккаунт"))}
            }
            if(editing){
                Text(tr("Your SIP account","Ваш SIP-аккаунт"),style=MaterialTheme.typography.titleMedium)
                Text(tr("Use the account supplied by your SIP provider; no DarkLine account is needed.","Введите реквизиты от SIP-провайдера. Аккаунт DarkLine не требуется."))
                OutlinedTextField(user,{user=it.trim()},Modifier.fillMaxWidth(),singleLine=true,label={Text(tr("Extension / username","Номер / имя пользователя"))})
                OutlinedTextField(registrar,{registrar=it.trim()},Modifier.fillMaxWidth(),singleLine=true,label={Text(tr("Registrar (host[:port])","Регистратор (сервер[:порт])"))})
                OutlinedTextField(domain,{domain=it.trim()},Modifier.fillMaxWidth(),singleLine=true,label={Text(tr("SIP domain (if different)","SIP-домен (если отличается)"))})
                OutlinedTextField(stun,{stun=it.trim()},Modifier.fillMaxWidth(),singleLine=true,label={Text(tr("Provider STUN server (optional)","STUN-сервер провайдера (необязательно)"))})
                OutlinedTextField(authName,{authName=it},Modifier.fillMaxWidth(),singleLine=true,label={Text(tr("Authentication ID (optional)","Логин авторизации (необязательно)"))})
                OutlinedTextField(secret,{secret=it},Modifier.fillMaxWidth(),singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),visualTransformation=PasswordVisualTransformation(),label={Text(if(exists)tr("Password (blank: keep saved)","Пароль (пусто: оставить прежний)") else tr("Password","Пароль"))})
                Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    listOf("TLS","TCP","UDP").forEach { type-> FilterChip(transport==type,{transport=type;insecureOK=false;requireSrtp=type=="TLS"},{Text(type)}) }
                }
                if(transport=="TLS")Row{
                    Checkbox(requireSrtp,{requireSrtp=it;insecureOK=false});Text(tr("Require encrypted audio (SRTP)","Требовать шифрование звука (SRTP)"))
                }
                if(!requireSrtp || transport!="TLS")Row{
                    Checkbox(insecureOK,{insecureOK=it});Text(tr("Allow unencrypted audio for this provider","Разрешить незашифрованный звук для этого провайдера"))
                }
                Button(enabled=!busy && (requireSrtp && transport=="TLS" || insecureOK),onClick={
                    busy=true;notice=""
                    scope.launch {
                        try{
                            val p=withContext(Dispatchers.IO){
                                val pwd=secret.ifEmpty{vault.read()?.password.orEmpty()}
                                SipProfile(user,registrar,domain.ifBlank{registrar},authName,pwd,transport,requireSrtp,stun).also { require(it.valid());vault.save(it) }
                            };populate(p);editing=false
                        }catch(_:Exception){notice=tr("Could not save. Check account fields and your device lock.","Не удалось сохранить. Проверьте реквизиты и блокировку устройства.")}
                        finally{busy=false}
                    }
                }){Text(tr("Save account","Сохранить аккаунт"))}
                if(exists)TextButton(enabled=!busy,onClick={editing=false;secret=""}){Text(tr("Cancel","Отмена"))}
            }
        }
        Text(tr("For emergency calls use the system phone, not SIP. An ongoing notification keeps your account available while connected.","Экстренные службы вызывайте через системный телефон, не через SIP. Пока аккаунт подключён, отображается постоянное уведомление."),style=MaterialTheme.typography.bodySmall)
    }
    if(consentFor!=null && consentFor==renderedCallToken) AlertDialog(onDismissRequest={consentFor=null},title={Text(tr("Record this SIP call?","Записать этот SIP-разговор?"))},text={Text(tr("Inform the other party before recording. Audio is kept on this device.","Перед записью предупредите собеседника. Аудио сохраняется на устройстве."))},confirmButton={TextButton(onClick={consentFor=null;send(SipActions.RECORD)}){Text(tr("Record","Записать"))}},dismissButton={TextButton(onClick={consentFor=null}){Text(tr("Cancel","Отмена"))}})
    if(forget) AlertDialog(onDismissRequest={forget=false},title={Text(tr("Remove SIP account?","Удалить SIP-аккаунт?"))},text={Text(tr("Saved credentials on this device will be deleted.","Сохранённые на устройстве реквизиты будут удалены."))},confirmButton={TextButton(onClick={
        forget=false;scope.launch {
            try{withContext(Dispatchers.IO){vault.forget()};populate(null);editing=true;notice=""}
            catch(_:Exception){notice=tr("Could not remove account","Не удалось удалить аккаунт")}
        }
    }){Text(tr("Remove","Удалить"))}},dismissButton={TextButton(onClick={forget=false}){Text(tr("Cancel","Отмена"))}})
}
