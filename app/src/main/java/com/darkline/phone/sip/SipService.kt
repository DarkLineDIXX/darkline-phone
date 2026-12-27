package com.darkline.phone.sip

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.*
import android.provider.ContactsContract
import android.telephony.TelephonyManager
import android.content.res.Configuration
import com.darkline.phone.media.MediaPreferences
import com.darkline.phone.media.RecordingArchive
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.linphone.core.*
import java.io.File
import java.util.Locale

internal fun Context.sipText(en:String,ru:String)=if(resources.configuration.locales[0].language=="ru") ru else en
internal data class SipUiState(val running:Boolean=false,val registered:Boolean=false,val registration:String="",val peer:String="",val phase:String="",val muted:Boolean=false,val recording:Boolean=false,val error:String="",val encrypted:Boolean=false,val recordedSegment:Boolean=false,val routes:List<Pair<String,String>> = emptyList(), val selectedRoute:String?=null,val voicemail:Boolean=false,val callToken:String?=null)
internal object SipActions {
    const val START="sip.start";const val STOP="sip.stop";const val DIAL="sip.dial";const val ACCEPT="sip.accept";const val END="sip.end"
    const val RECORD="sip.record";const val ROUTE="sip.route";const val HOLD="sip.hold";const val MUTE="sip.mute";const val DTMF="sip.dtmf"
    internal val changes=MutableStateFlow(SipUiState());val state=changes.asStateFlow()
    fun send(ctx:Context,action:String,number:String?=null,callToken:String?=null){
        val intent=Intent(ctx,SipService::class.java).setAction(action)
        number?.let{intent.putExtra("dial",it)};callToken?.let{intent.putExtra("call_token",it)}
        if(action==START) ctx.startForegroundService(intent) else ctx.startService(intent)
    }
}
class SipService : Service() {
    private val handler=Handler(Looper.getMainLooper())
    private val tasks=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val archiveWriter=java.util.concurrent.Executors.newSingleThreadExecutor()
    private val prefs by lazy {MediaPreferences(this)}
    private var core:Core?=null
    private var profile:SipProfile?=null
    private var current:Call?=null
    private var callToken:String?=null
    private var nextFile:File?=null
    private var startedAt=0L
    private var captured=false
    private var recordingEndedAt=0L
    private var machine=false
    private var machineStarted=false
    private var sequence=0L
    private var greeting:File?=null
    private var indication:File?=null
    private var greetingPlayer:Player?=null
    private var playerListener:PlayerListenerStub?=null
    private var job:Job?=null
    private var muted=false
    private fun localPermissionGranted():Boolean = Build.VERSION.SDK_INT<37 || checkSelfPermission(SipAddress.LOCAL_NETWORK_PERMISSION)==PackageManager.PERMISSION_GRANTED
    private fun canCheckCellular():Boolean = checkSelfPermission(Manifest.permission.READ_PHONE_STATE)==PackageManager.PERMISSION_GRANTED
    private fun cellularBusy():Boolean {
        if(com.darkline.phone.telecom.Session.stream.value.calls.any { it.state!=android.telecom.Call.STATE_DISCONNECTED }) return true
        // Never assume the telephone is idle if Android cannot confirm it: that could seize audio during another call.
        if(checkSelfPermission(Manifest.permission.READ_PHONE_STATE)!=PackageManager.PERMISSION_GRANTED) return true
        return try { getSystemService(android.telecom.TelecomManager::class.java)?.isInCall ?: true }
        catch(_:SecurityException){true}
        catch(_:RuntimeException){true}
    }
    private fun ports(){val c=core?:return
        val outputs=c.extendedAudioDevices.filter{it.hasCapability(AudioDevice.Capabilities.CapabilityPlay)}
        view{it.copy(routes=outputs.map { d->d.id to (d.deviceName+" ("+d.type+")") },selectedRoute=current?.outputAudioDevice?.id)}
    }
    private fun tr(en:String,ru:String)=sipText(en,ru)
    private fun view(f:(SipUiState)->SipUiState) {SipActions.changes.value=f(SipActions.changes.value)}
    private fun error(en:String,ru:String) {view{it.copy(error=tr(en,ru))}}
    private val nc get()=getSystemService(NotificationManager::class.java)
    override fun onBind(intent:Intent?):IBinder?=null
    override fun onCreate(){
        super.onCreate()
        nc.createNotificationChannel(NotificationChannel("sip_registered","SIP",NotificationManager.IMPORTANCE_LOW))
        nc.createNotificationChannel(NotificationChannel("sip_incoming_v1",tr("Incoming SIP calls","Входящие SIP-звонки"),NotificationManager.IMPORTANCE_HIGH).apply{lockscreenVisibility=Notification.VISIBILITY_PRIVATE})
    }
    private fun notification(incoming:Boolean):Notification {
        val token=callToken
        val open=Intent(this,SipCallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .setData(Uri.Builder().scheme("darkline-local").authority("sip").appendPath(token ?: "registration").build()).putExtra("call_token",token)
        val pi=PendingIntent.getActivity(this,805,open,PendingIntent.FLAG_IMMUTABLE)
        val channel=if(incoming)"sip_incoming_v1" else "sip_registered"
        val b=Notification.Builder(this,channel).setSmallIcon(android.R.drawable.sym_action_call).setContentIntent(pi)
            .setContentTitle(if(incoming)tr("Incoming SIP call","Входящий SIP-звонок") else "DarkLine • SIP")
            .setContentText(if(incoming)tr("Open to answer or reject","Откройте, чтобы ответить или отклонить") else tr("SIP is running","SIP включён"))
            .setVisibility(Notification.VISIBILITY_PRIVATE).setOnlyAlertOnce(true).setOngoing(true)
        if(incoming) b.setCategory(Notification.CATEGORY_CALL).setFullScreenIntent(pi,true)
        return b.build()
    }
    private fun notifyIfAllowed(id:Int,n:Notification){
        if(Build.VERSION.SDK_INT<33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED) nc.notify(id,n)
    }
    override fun onStartCommand(intent:Intent?,flags:Int,id:Int):Int {
        val act=intent?.action
        if(!SipActionGuard.permits(act,callToken,intent?.getStringExtra("call_token"))){
            if(core==null)stopSelf()
            return START_NOT_STICKY
        }
        if(act==SipActions.START){
            if(core!=null) return START_NOT_STICKY
            if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED) {error("Microphone permission is required","Нет доступа к микрофону");stopSelf();return START_NOT_STICKY}
            if(!canCheckCellular()){error("Phone permission is required to avoid interfering with cellular calls.","Нужен доступ к телефону, чтобы не мешать звонкам через SIM.");stopSelf();return START_NOT_STICKY}
            try {
                val n=notification(false)
                if(Build.VERSION.SDK_INT>=34) startForeground(804,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                else startForeground(804,n)
                start()
            } catch(e:Exception){error("Cannot start SIP. Check account, microphone and foreground-service permission.","Не удалось запустить SIP. Проверьте аккаунт и разрешения.");stopSelf()}
              catch(e:LinkageError){error("SIP library unavailable for this device","SIP недоступен для этой архитектуры");stopSelf()}
        } else if(act==SipActions.STOP) { if(current==null && (core?.callsNb ?: 0)==0) stopSelf() }
        else if(core!=null) runCatching<Unit> {
            when(act){
                SipActions.DIAL -> dial(intent?.getStringExtra("dial").orEmpty())
                SipActions.ACCEPT -> current?.takeIf {it.state==Call.State.IncomingReceived || it.state==Call.State.IncomingEarlyMedia}?.let {job?.cancel();machine=false;accept(it)}
                SipActions.END -> current?.let { if(it.state==Call.State.IncomingReceived || it.state==Call.State.IncomingEarlyMedia) it.decline(Reason.Declined) else { runCatching { closeRecording(it) }; it.terminate() } }
                SipActions.MUTE -> current?.let{if(!machine){muted=!it.microphoneMuted;it.microphoneMuted=muted;view {s->s.copy(muted=muted)}};Unit}
                SipActions.HOLD -> current?.let{if(it.state==Call.State.Paused && !cellularBusy())it.resume() else if(it.state==Call.State.StreamsRunning) it.pause();Unit}
                SipActions.RECORD -> current?.let {call->
                    if(!machine && call.state==Call.State.StreamsRunning){
                        if(call.isRecording){closeRecording(call);view{it.copy(recording=false,recordedSegment=true)}}
                        else if(!captured) beginRecord(call)
                    }; Unit
                }
                SipActions.ROUTE -> current?.let {call->
                    core?.extendedAudioDevices?.find{it.id==intent?.getStringExtra("dial") && it.hasCapability(AudioDevice.Capabilities.CapabilityPlay)}?.let {call.outputAudioDevice=it;ports()}
                }
                SipActions.DTMF -> intent?.getStringExtra("dial")?.singleOrNull()?.takeIf {it in "0123456789*#"}?.let { current?.sendDtmf(it) }
                else -> Unit
            }
        }.onFailure{error("Call action failed","Не удалось выполнить действие")}
        else stopSelf()
        return START_NOT_STICKY
    }
    private fun start(){
        val p=SipVault(this).read()?:throw IllegalArgumentException()
        if(!localPermissionGranted() && listOf(p.registrar,p.stun).any(SipAddress::localHost)) {
            error("Grant local network access for this private SIP server in SIP settings.","Разрешите доступ к локальной сети для этого SIP-сервера в настройках SIP.")
            stopSelf();return
        }
        profile=p
        val factory=Factory.instance()
        factory.enableLogcatLogs(false);factory.enableLogCollection(LogCollectionState.Disabled)
        // In-memory SDK config: account and digest secrets are never written into a plain linphonerc.
        val cfg=factory.createConfigFromString("[sip]\nstore_auth_info=0\n[storage]\nuri=null\n")
        val c=factory.createCoreWithConfig(cfg,applicationContext);core=c
        c.setAutoIterateEnabled(true);c.setNativeRingingEnabled(false);c.setRing(null);c.setRingback(null)
        c.setVideoCaptureEnabled(false);c.setVideoDisplayEnabled(false);c.setMaxCalls(1)
        c.setDatabaseEnabled(false);c.setDisableRecordOnMute(false)
        c.setPushNotificationEnabled(false);c.setFriendListSubscriptionEnabled(false);c.setMaxCallLogs(0);c.disableChat(Reason.NotAcceptable)
        c.verifyServerCertificates(true);c.verifyServerCn(true)
        c.setNoiseSuppressionEnabled(prefs.sipNoiseSuppression)
        val enc=if(p.srtp) MediaEncryption.SRTP else MediaEncryption.None
        check(!p.srtp || c.isMediaEncryptionSupported(enc));check(c.setMediaEncryption(enc)==0);c.setMediaEncryptionMandatory(p.srtp)
        val t=when(p.transport){"TLS"->TransportType.Tls;"TCP"->TransportType.Tcp;else->TransportType.Udp}
        val listeners=factory.createTransports().apply {
            udpPort=if(t==TransportType.Udp)-1 else 0;tcpPort=if(t==TransportType.Tcp)-1 else 0
            tlsPort=if(t==TransportType.Tls)-1 else 0;dtlsPort=0
        }
        check(c.setTransports(listeners)==0)
        val server=requireNotNull(factory.createAddress("sip:"+p.registrar)).also {check(it.setTransport(t)==0)}
        val identity=requireNotNull(factory.createAddress("sip:"+p.user+"@"+p.domain))
        val nat=c.createNatPolicy().apply {setIceEnabled(true);setStunEnabled(false);setTurnEnabled(false);if(p.stun.isNotBlank()){stunServer=p.stun;setStunEnabled(true)}}
        c.natPolicy=nat
        val a=c.createAccountParams().apply {natPolicy=nat;setPushNotificationAllowed(false);setRemotePushNotificationAllowed(false);setQualityReportingEnabled(false)}
        check(a.setIdentityAddress(identity)==0);check(a.setServerAddress(server)==0);a.setTransport(t);a.setOutboundProxyEnabled(true);a.setRegisterEnabled(true)
        val auth=factory.createAuthInfo(p.user,p.authUser.ifBlank{null},p.password,null,null,identity.domain)
        c.addListener(listener)
        view{SipUiState(running=true,registration="Progress")}
        check(c.start()==0);c.addAuthInfo(auth)
        val acc=c.createAccount(a);check(c.addAccount(acc)==0);c.defaultAccount=acc
        tasks.launch {
            com.darkline.phone.telecom.Session.stream.collect {sim->
                if(sim.calls.any{it.state!=android.telecom.Call.STATE_DISCONNECTED}) current?.let { call->
                    job?.cancel()
                    when(call.state){
                        Call.State.StreamsRunning-> if(machine || call.pause()!=0)call.terminate() else Unit
                        Call.State.Paused,Call.State.Pausing,Call.State.End,Call.State.Released->Unit
                        else->call.terminate()
                    }
                }
            }
        }
    }
    private fun peer(call:Call):String=call.remoteAddress.asStringUriOnly().take(180)
    private fun matchAddress(call:Call):String?{
        val addr=call.remoteAddress
        val user=addr.username
        if(user.isNullOrBlank() || user.equals("anonymous",true)) return null
        return if(user.matches(Regex("[+0-9(). -]+"))) user else addr.asStringUriOnly().substringBefore(';').substringBefore('?')
    }
    private fun emergency(id:String):Boolean {
        val name=id.removePrefix("sip:").substringBefore('@')
        if(!name.matches(Regex("[+0-9]{2,15}"))) return false
        return name in setOf("112","911","999","101","102","103","104") ||
            runCatching { getSystemService(TelephonyManager::class.java).isEmergencyNumber(name) }.getOrDefault(false)
    }
    private fun dial(raw:String){
        val c=core?:return;val p=profile?:return
        if(!canCheckCellular()){error("Phone permission is required to avoid interfering with cellular calls.","Нужен доступ к телефону, чтобы не мешать звонкам через SIM.");return}
        if(cellularBusy()){error("The cellular line is busy or its state is unavailable. Try again when the line is idle.","Линия SIM занята или её состояние недоступно. Повторите, когда линия освободится.");return}
        check(SipActions.state.value.registered && c.callsNb==0)
        val dest=SipAddress.target(raw,p.domain)
        if(dest==null || emergency(dest)) {error("Invalid SIP address or emergency number. Use the system phone for emergencies.","Неверный SIP-адрес или экстренный номер. Используйте системный телефон.");return}
        if(!localPermissionGranted() && SipAddress.localHost(dest.substringAfter('@'))){error("Grant local network access for this SIP destination.","Разрешите доступ к локальной сети для этого SIP-адреса.");return}
        val remote=c.createAddress(dest)?:return
        check(remote.setTransport(when(p.transport){"TLS"->TransportType.Tls;"TCP"->TransportType.Tcp;else->TransportType.Udp})==0)
        val a=callParams(c,null,false)?:return
        val call=c.inviteAddressWithParams(remote,a)
        if(call==null){discardFile();error("SIP invitation failed","Не удалось начать SIP-вызов")}
    }
    private fun callParams(c:Core,call:Call?,silent:Boolean):CallParams? {
        val a=c.createCallParams(call) ?: return null
        a.account=c.defaultAccount
        a.setVideoEnabled(false);a.setAudioEnabled(true);a.setMicEnabled(!silent)
        a.mediaEncryption=if(profile?.srtp==true) MediaEncryption.SRTP else MediaEncryption.None
        c.setNoiseSuppressionEnabled(prefs.sipNoiseSuppression)
        runCatching {
            val f=RecordingArchive(this).newTemporaryFile("wav");check(f.delete());nextFile=f
            a.recordFile=f.absolutePath
        }.onFailure{error("Recording storage unavailable","Хранилище для записи недоступно")}
        return a
    }
    private fun accept(call:Call) {
        val c=core?:return
        if(cellularBusy()){call.decline(Reason.Busy);return}
        val params=callParams(c,call,machine)?:return
        if(machine)call.microphoneMuted=true
        if(call.acceptWithParams(params)!=0) {discardFile();error("SIP answer failed","Не удалось ответить")}
    }
    private fun known(number:String?):Boolean? {
        if(number.isNullOrBlank() || checkSelfPermission(Manifest.permission.READ_CONTACTS)!=PackageManager.PERMISSION_GRANTED) return null
        return runCatching {
            val uri=Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI,Uri.encode(number))
            contentResolver.query(uri,arrayOf(ContactsContract.PhoneLookup._ID),null,null,null)?.use{it.moveToFirst()}
        }.getOrNull()
    }
    private fun valid(call:Call,token:Long)=current?.nativePointer==call.nativePointer && token==sequence
    private fun beginRecord(call:Call) {
        if(nextFile==null || captured)return
        call.startRecording()
        if(call.isRecording){
            captured=true;startedAt=System.currentTimeMillis();view{it.copy(recording=true)}
        } else error("SIP recording could not start","Не удалось начать запись SIP")
    }
    private fun afterStreams(call:Call,token:Long){
        if(machine){
            if(machineStarted)return
            machineStarted=true;call.microphoneMuted=true;view{it.copy(muted=true,voicemail=true)}
            job=tasks.launch {
                val file=greeting
                if(!valid(call,token))return@launch
                fun recordMessage(){
                    if(!valid(call,token))return
                    beginRecord(call)
                    if(!captured){call.terminate();return}
                    handler.postDelayed({ if(valid(call,token)) call.terminate() },120000)
                }
                fun signal(){
                    if(!valid(call,token))return
                    if(!prefs.playAnsweringSignal){recordMessage();return}
                    val tone=withContextTone().also { indication=it }
                    playToCaller(call,token,tone,{tone.delete();recordMessage()},{tone.delete();recordMessage()})
                }
                if(file!=null)playToCaller(call,token,file,{signal()},{call.terminate()}) else { error("Greeting unavailable","Приветствие недоступно");call.terminate() }
            }
        }else if(prefs.autoRecordSip && !captured){
            val number=matchAddress(call)
            tasks.launch {
                val isKnown=withContext(Dispatchers.IO){known(number)}
                if(valid(call,token) && prefs.shouldAutoRecordSip(number,isKnown ?: true,number.isNullOrBlank() || number.equals("anonymous",true))) beginRecord(call)
            }
        }
    }
    // 150 ms single-purpose indication tone, not a ringtone or music.
    private fun withContextTone():File {
        val n=1200;val rate=8000;val hz=prefs.answeringSignalHz.coerceIn(200,1600);val arr=java.nio.ByteBuffer.allocate(44+n*2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        fun tag(t:String){arr.put(t.toByteArray(Charsets.US_ASCII))}
        tag("RIFF");arr.putInt(36+n*2);tag("WAVE");tag("fmt ");arr.putInt(16);arr.putShort(1);arr.putShort(1)
        arr.putInt(rate);arr.putInt(rate*2);arr.putShort(2);arr.putShort(16);tag("data");arr.putInt(2*n)
        repeat(n){i->arr.putShort((4500*kotlin.math.sin(2*Math.PI*hz*i/rate)).toInt().toShort())}
        return File.createTempFile("sip-tone-", ".wav",cacheDir).apply{writeBytes(arr.array())}
    }
    private fun playToCaller(call:Call,token:Long,file:File,done:()->Unit,failed:()->Unit){
        val player=call.player
        if(player==null){failed();return}
        var complete=false
        fun finish(ok:Boolean){
            if(complete || greetingPlayer!==player || !valid(call,token))return
            complete=true;clearPlayer()
            if(valid(call,token)){if(ok)done() else failed()}
        }
        val pl=object:PlayerListenerStub(){override fun onEofReached(p:Player){handler.post{finish(true)}}}
        greetingPlayer=player;playerListener=pl;player.addListener(pl)
        if(player.open(file.absolutePath)!=0 || player.start()!=0){finish(false);return}
        handler.postDelayed({if(valid(call,token))finish(false)},65000)
    }
    private fun clearPlayer(){val p=greetingPlayer;playerListener?.let{p?.removeListener(it)};p?.close();playerListener=null;greetingPlayer=null}
    private fun discardFile(){nextFile?.delete();nextFile=null}
    private fun closeRecording(call:Call){
        // Close the mixed recorder while the stream is still alive, so the SDK finalizes its WAV header.
        if(call.isRecording){call.stopRecording();recordingEndedAt=System.currentTimeMillis()}
    }
    private fun debugRecording(status:String,bytes:Long){
        if(applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
            android.util.Log.d("DarkLineSipArchive","status=$status bytes=$bytes")
    }
    private fun end(call:Call){
        job?.cancel();clearPlayer();greeting?.delete();greeting=null;indication?.delete();indication=null
        runCatching { closeRecording(call) }
        // Storage continues independently for this completed call. A late result must never
        // overwrite the interface of a replacement call or a newly launched service.
        val completedSequence=sequence+1L
        fun reportFailure(en:String,ru:String){handler.post{if(sequence==completedSequence && current==null && SipActions.state.value.running)error(en,ru)}}
        val f=nextFile; val had=captured;val start=startedAt;val source=if(machine)"answering" else "sip"
        val peer=call.remoteAddress.username.orEmpty().take(80);val elapsed=((if(recordingEndedAt>0)recordingEndedAt else System.currentTimeMillis())-start).coerceAtLeast(0)
        if(f!=null && had) archiveWriter.execute{
            try {
                // A remote BYE may finish the stream/recorder after the SDK's state callback.
                // Retry bounded transient header states on the archive worker, never on the UI thread.
                var inspection=SipPcm.inspect(f)
                repeat(10){if(inspection in setOf(SipPcm.Result.MISSING,SipPcm.Result.EMPTY,SipPcm.Result.TRUNCATED,SipPcm.Result.IO_ERROR)) {Thread.sleep(100);inspection=SipPcm.inspect(f)}}
                if(applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
                    android.util.Log.d("DarkLineSipArchive","before=${inspection.name} bytes=${f.length()} ${SipPcm.nativeDiagnostics(f)}")
                // Normalize a precisely identified MSFileRec header bug on our private native file only.
                // Ordinary malformed/truncated WAVs still fail; actual PCM must independently pass inspection.
                if(SipPcm.normalizeNativeHeader(f)){
                    inspection=SipPcm.inspect(f)
                    debugRecording("NATIVE_HEADER_NORMALIZED_"+inspection.name,f.length())
                }
                debugRecording(inspection.name,f.length())
                if(inspection!=SipPcm.Result.AUDIBLE){
                    reportFailure("No valid audible SIP recording (${inspection.name})","Доступная запись SIP не содержит звука или повреждена (${inspection.name})")
                }else{
                    RecordingArchive(this).commitTemporary(f,peer.ifBlank{"SIP"},start,elapsed,source,"audio/wav")
                    debugRecording("COMMITTED",0)
                }
            }catch(ex:Exception){
                debugRecording("ARCHIVE_"+ex.javaClass.simpleName,f.length())
                reportFailure("Could not save SIP recording to protected archive","Не удалось сохранить запись SIP в защищённый архив")
            }finally {f.delete()}
        } else f?.delete()
        nextFile=null;captured=false;recordingEndedAt=0;machine=false;machineStarted=false;muted=false;startedAt=0;current=null;callToken=null;sequence++
        nc.cancel(806);notifyIfAllowed(804,notification(false));view{it.copy(peer="",phase="",muted=false,recording=false,encrypted=false,recordedSegment=false,voicemail=false,routes= emptyList(),selectedRoute=null,callToken=null)}
    }
    private val listener=object:CoreListenerStub(){
        override fun onAudioDeviceChanged(c:Core,d:AudioDevice){ports()}
        override fun onAudioDevicesListUpdated(c:Core){ports()}
        override fun onNetworkReachable(c:Core,reachable:Boolean){
            if(!reachable)view{it.copy(registered=false,registration="Offline")}
        }
        override fun onAccountRegistrationStateChanged(c:Core,a:Account,state:RegistrationState,message:String){
            view{it.copy(registered=state==RegistrationState.Ok || (state==RegistrationState.Refreshing && it.registered),registration=state.toString())}
        }
        override fun onCallStateChanged(c:Core,call:Call,state:Call.State,message:String){
            if(state==Call.State.Released){if(current?.nativePointer==call.nativePointer)end(call);return}
            val existing=current
            if(existing!=null && existing.nativePointer!=call.nativePointer){if(state==Call.State.IncomingReceived)call.decline(Reason.Busy);return}
            if(existing==null){callToken=java.util.UUID.randomUUID().toString();sequence++}
            current=call
            if(state==Call.State.End || state==Call.State.Error){if(state==Call.State.Error)error("SIP call failed: ${call.reason}","Ошибка SIP-вызова: ${call.reason}");end(call);return}
            val token=sequence
            view{it.copy(callToken=callToken,peer=peer(call),phase=state.toString(),muted=call.microphoneMuted,encrypted=state==Call.State.StreamsRunning && call.currentParams.mediaEncryption!=MediaEncryption.None)}
            when(state){
                Call.State.IncomingReceived -> {
                    if(cellularBusy()){call.decline(Reason.Busy);return}
                    notifyIfAllowed(806,notification(true))
                    val num=matchAddress(call)
                    if(prefs.shouldAnswerSip(num))job=tasks.launch{
                        delay(if(prefs.routesToAnsweringImmediately(num)) 0L else prefs.answeringDelaySeconds.coerceIn(1,120)*1000L)
                        if(valid(call,token) && call.state==Call.State.IncomingReceived && prefs.shouldAnswerSip(num)){
                            var prepared:File?=null
                            try {
                                withContext(Dispatchers.IO){
                                    prepared=prefs.prepareGreetingFileOrNull()
                                    val f=prepared ?: throw java.io.IOException()
                                    val probe=android.media.MediaMetadataRetriever()
                                    try{probe.setDataSource(f.absolutePath);check((probe.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) in 1..60000)}finally{probe.release()}
                                }
                                if(valid(call,token) && call.state==Call.State.IncomingReceived && prefs.shouldAnswerSip(num)){
                                    greeting=prepared;prepared=null;machine=true;accept(call)
                                }
                            }catch(ex:kotlinx.coroutines.CancellationException){throw ex}
                             catch(_:Exception){error("Greeting unavailable; answer this call manually","Приветствие недоступно: ответьте вручную")}
                            finally{prepared?.delete()}
                        }
                    }
                }
                Call.State.StreamsRunning -> {nc.cancel(806);notifyIfAllowed(804,notification(false));ports();afterStreams(call,token)}
                Call.State.Connected -> nc.cancel(806)
                else->Unit
            }
        }
    }
    override fun onDestroy(){
        tasks.cancel();job?.cancel();handler.removeCallbacksAndMessages(null)
        current?.let {runCatching {it.terminate()};if(current!=null)runCatching {end(it)}}
        core?.let {runCatching{it.removeListener(listener);it.stop()}};core=null;profile=null;archiveWriter.shutdown()
        nc.cancel(806);stopForeground(STOP_FOREGROUND_REMOVE);view{SipUiState(error=it.error)};super.onDestroy()
    }
}
