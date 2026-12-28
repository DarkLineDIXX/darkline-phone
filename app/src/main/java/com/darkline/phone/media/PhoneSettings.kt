package com.darkline.phone.media

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.MediaDataSource
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import com.darkline.phone.data.BackupSettings
import com.darkline.phone.update.UpdateSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

private fun t(ru: Boolean, en: String, russian: String) = if (ru) russian else en

@Composable
fun PhoneSettings(onBack: () -> Unit) {
    val russian = ru()
    val context = LocalContext.current
    var page by remember { mutableStateOf("main") }
    val back = { page = "main" }
    when (page) {
        "recordings" -> RecordingOptions(back)
        "answer" -> AutoAnswerScreen(back)
        "video" -> VideoSettings(back)
        "alerts" -> AlertSettings(back)
        "backup" -> BackupSettings {
            if (com.darkline.phone.data.PortableBackupRecovery.hasPending(context)) onBack() else back()
        }
        "updates" -> UpdateSettings(back)
        "about" -> AboutPhone(back)
        else -> SettingsLayout(t(russian, "Settings", "Настройки"), onBack) {
            PhoneSettingsGroup {
                LinkRow(t(russian, "Call recording", "Запись звонков"),
                    t(russian, "SIP rules and protected local archive", "Правила SIP и защищённый локальный архив")) { page = "recordings" }
                SettingsRule()
                LinkRow(t(russian, "Answering machine", "Автоответчик"),
                    t(russian, "Greeting, schedule and messages", "Приветствие, расписание и сообщения")) { page = "answer" }
            }
            PhoneSettingsGroup {
                LinkRow(t(russian, "Incoming video", "Видеозаставка"),
                    t(russian, "Import and preview a local video", "Импорт и просмотр локального видео")) { page = "video" }
                SettingsRule()
                LinkRow(t(russian, "Sound, vibration and appearance", "Звук, вибрация и оформление"),
                    t(russian, "Call announcements, noise handling and theme", "Оповещения, шумоподавление и тема")) { page = "alerts" }
            }
            PhoneSettingsGroup {
                LinkRow(t(russian, "Backups", "Резервные копии")) { page = "backup" }
                SettingsRule()
                LinkRow(t(russian, "Updates", "Обновления")) { page = "updates" }
                SettingsRule()
                LinkRow(t(russian, "About and licenses", "О приложении и лицензиях")) { page = "about" }
            }
        }
    }
}

@Composable
private fun RecordingOptions(onBack: () -> Unit) {
    val russian = ru()
    val context = LocalContext.current
    val prefs = remember(context) { MediaPreferences(context) }
    var showArchive by remember { mutableStateOf(false) }
    if (showArchive) {
        ArchiveScreen(false) { showArchive = false }
        return
    }
    var automatic by remember { mutableStateOf(prefs.autoRecordSip) }
    var all by remember { mutableStateOf(prefs.recordAll) }
    var unknown by remember { mutableStateOf(prefs.recordUnknown) }
    var hidden by remember { mutableStateOf(prefs.recordHidden) }
    var numbers by remember { mutableStateOf(prefs.recordNumbers) }
    var retention by remember { mutableIntStateOf(prefs.retentionDays) }
    var retentionScheduleError by remember { mutableStateOf(false) }
    var locked by remember { mutableStateOf(prefs.archiveLock) }
    var consent by remember { mutableStateOf(false) }
    var settingsError by remember { mutableStateOf(false) }
    val unlockToDisable = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            locked = false
            prefs.archiveLock = false
        }
    }
    SettingsLayout(t(russian, "Call recording", "Запись звонков"), onBack) {
        Info(t(russian, "SIM audio is not available through standard Android APIs. You can import recordings you already have.",
            "Стандартные API Android не дают доступа к аудио SIM-звонка. Можно импортировать уже имеющиеся записи."))
        Toggle(t(russian, "Automatic recording · SIP", "Автозапись · SIP"), automatic) {
            if (it) consent = true else { automatic = false; prefs.autoRecordSip = false }
        }
        Toggle(t(russian, "Record all SIP calls", "Записывать все SIP-звонки"), all) { all = it; prefs.recordAll = it }
        if (!all) {
            NumberList(t(russian, "Specific numbers / SIP addresses", "Выбранные номера / SIP-адреса"), numbers) {
                settingsError = runCatching { prefs.recordNumbers = it; numbers = it }.isFailure
            }
            Toggle(t(russian, "Callers not in contacts", "Нет в контактах"), unknown) {
                unknown = it; prefs.recordUnknown = it
            }
            Toggle(t(russian, "Hidden numbers", "Скрытые номера"), hidden) { hidden = it; prefs.recordHidden = it }
        }
        ChoiceRows(t(russian, "Retention", "Срок хранения"), listOf(
            0 to t(russian, "No expiry", "Бессрочно"), 7 to t(russian, "7 days", "7 дней"),
            30 to t(russian, "30 days", "30 дней"), 90 to t(russian, "90 days", "90 дней")
        ), retention) {
            retention = it; prefs.retentionDays = it
            retentionScheduleError = !ArchiveRetentionScheduler.refresh(context, immediate = true)
        }
        Info(t(russian, "Expired recordings are removed in the background when Android permits. Starred recordings and greetings are kept.",
            "Просроченные записи удаляются в фоне, когда Android это позволяет. Избранные записи и приветствия сохраняются."))
        if (retentionScheduleError) Info(t(russian, "Background cleanup could not be scheduled. Reopen the app to retry.",
            "Не удалось запланировать фоновую очистку. Откройте приложение снова для повтора."))
        val deviceSecure = context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true
        Toggle(t(russian, "Protect archive with device screen lock", "Защита архива блокировкой устройства"),
            locked, enabled = deviceSecure) { requested ->
            if (requested) {
                locked = true
                prefs.archiveLock = true
            } else {
                @Suppress("DEPRECATION")
                val request = context.getSystemService(KeyguardManager::class.java)
                    ?.createConfirmDeviceCredentialIntent(t(russian, "Disable archive lock", "Отключить защиту архива"), null)
                if (request != null) unlockToDisable.launch(request)
            }
        }
        if (!deviceSecure) Info(t(russian, "Set a screen lock on the device first.",
            "Сначала настройте блокировку экрана на устройстве."))
        if (settingsError) Info(t(russian, "Could not save the protected rule.", "Не удалось сохранить защищённое правило."))
        LinkRow(t(russian, "Recording archive", "Архив записей")) { showArchive = true }
    }
    if (consent) AlertDialog(
        onDismissRequest = { consent = false },
        title = { Text(t(russian, "Enable automatic recording?", "Включить автозапись?")) },
        text = { Text(t(russian, "Record only where permitted. Inform participants or obtain consent when required. Recordings stay on this device.",
            "Записывайте только там, где это разрешено. При необходимости предупредите собеседников или получите их согласие. Записи остаются на устройстве.")) },
        confirmButton = { TextButton(onClick = { automatic = true; prefs.autoRecordSip = true; consent = false }) {
            Text(t(russian, "Enable", "Включить"))
        } },
        dismissButton = { TextButton(onClick = { consent = false }) { Text(t(russian, "Cancel", "Отмена")) } }
    )
}

@Composable
fun AutoAnswerScreen(onBack: () -> Unit) {
    val russian = ru()
    val context = LocalContext.current
    val prefs = remember(context) { MediaPreferences(context) }
    val archive = remember(context) { RecordingArchive(context) }
    val scope = rememberCoroutineScope()
    var messages by remember { mutableStateOf(false) }
    var enabled by remember { mutableStateOf(prefs.answeringEnabled) }
    var hasGreeting by remember { mutableStateOf(prefs.hasGreeting) }
    var seconds by remember { mutableIntStateOf(prefs.answeringDelaySeconds) }
    var signal by remember { mutableStateOf(prefs.playAnsweringSignal) }
    var signalHz by remember { mutableIntStateOf(prefs.answeringSignalHz) }
    var testingTone by remember { mutableStateOf(false) }
    var days by remember { mutableStateOf(prefs.answeringDays) }
    var start by remember { mutableIntStateOf(prefs.answeringStartHour) }
    var end by remember { mutableIntStateOf(prefs.answeringEndHour) }
    var exceptions by remember { mutableStateOf(prefs.answeringExceptions) }
    var priority by remember { mutableStateOf(prefs.answeringImmediate) }
    var status by remember { mutableStateOf<String?>(null) }
    var previewFile by remember { mutableStateOf<File?>(null) }
    var recorder by remember { mutableStateOf<GreetingRecorder?>(null) }
    val activeRecorder by rememberUpdatedState(recorder)
    val activityLifecycle = (context as? androidx.lifecycle.LifecycleOwner)?.lifecycle
    DisposableEffect(activityLifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                activeRecorder?.stop()
                previewFile = null
            }
        }
        activityLifecycle?.addObserver(observer)
        onDispose {
            activityLifecycle?.removeObserver(observer)
            activeRecorder?.stop()
        }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val valid = withContext(Dispatchers.IO) {
                runCatching { prefs.prepareImportedGreeting(uri)?.let { it.delete(); true } ?: false }.getOrDefault(false)
            }
            if (valid && persistRead(context.applicationContext, uri) && runCatching { prefs.greetingUri = uri }.isSuccess) {
                val previous = prefs.recordedGreetingId
                prefs.recordedGreetingId = null
                hasGreeting = true; status = null
                if (previous != null) withContext(Dispatchers.IO) { runCatching { archive.delete(previous) } }
            } else status = t(russian, "Choose a readable PCM WAV file (16-bit, up to 30 seconds).",
                "Выберите доступный PCM WAV-файл (16 бит, до 30 секунд).")
        }
    }
    val startRecording: () -> Unit = start@{
        if (recorder != null) return@start
        val instance = GreetingRecorder(context.applicationContext)
        recorder = instance
        scope.launch {
            var file: File? = null
            try {
                val target = withContext(Dispatchers.IO) { archive.newTemporaryFile() }
                file = target
                val duration = instance.record(target)
                val previous = prefs.recordedGreetingId
                val entry = withContext(Dispatchers.IO) {
                    archive.commitTemporary(target, t(russian, "Greeting", "Приветствие"),
                        durationMs = duration, source = "greeting")
                }
                prefs.recordedGreetingId = entry.id
                prefs.greetingUri = null
                hasGreeting = true; status = null
                if (previous != null) withContext(Dispatchers.IO) { runCatching { archive.delete(previous) } }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { status = t(russian, "Could not record a greeting.", "Не удалось записать приветствие.") }
            finally { file?.delete(); recorder = null }
        }
    }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startRecording() else status = t(russian, "Microphone permission was not granted.",
            "Доступ к микрофону не предоставлен.")
    }
    if (messages) {
        ArchiveScreen(true) { messages = false }
        return
    }
    SettingsLayout(t(russian, "Answering machine", "Автоответчик"), onBack) {
        Info(t(russian, "For compatible SIP calls. SIM greeting and message capture are unavailable through standard Android APIs.",
            "Для поддерживаемых SIP-звонков. У SIM-вызовов стандартный Android API не позволяет передать приветствие и записать сообщение."))
        Toggle(t(russian, "Enable SIP answering machine", "Включить SIP-автоответчик"), enabled, enabled = hasGreeting || enabled) {
            enabled = it; prefs.answeringEnabled = it
        }
        OutlinedButton(
            onClick = { if (recorder != null) recorder?.stop()
                else if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startRecording()
                else mic.launch(Manifest.permission.RECORD_AUDIO) },
            modifier = Modifier.fillMaxWidth()
        ) { Text(if (recorder != null) t(russian, "Stop recording", "Остановить запись") else t(russian, "Record a greeting", "Записать приветствие")) }
        OutlinedButton(onClick = { launcher.launch(arrayOf("audio/*")) }, enabled = recorder == null,
            modifier = Modifier.fillMaxWidth()) {
            Text(t(russian, "Choose WAV greeting", "Выбрать WAV-приветствие"))
        }
        if (hasGreeting) {
            OutlinedButton(onClick = {
                scope.launch {
                    val file = withContext(Dispatchers.IO) { prefs.prepareGreetingFileOrNull() }
                    if (file == null) status = t(russian, "Greeting file unavailable.", "Файл приветствия недоступен.")
                    else { previewFile?.delete(); previewFile = file }
                }
            }, modifier = Modifier.fillMaxWidth()) { Text(t(russian, "Preview greeting", "Прослушать приветствие")) }
            TextButton(onClick = {
                val old = prefs.recordedGreetingId
                prefs.greetingUri = null; prefs.recordedGreetingId = null; prefs.answeringEnabled = false
                enabled = false; hasGreeting = false; previewFile?.delete(); previewFile = null
                if (old != null) scope.launch(Dispatchers.IO) { runCatching { archive.delete(old) } }
            }) { Text(t(russian, "Remove greeting", "Убрать приветствие")) }
        }
        previewFile?.let { path ->
            AudioPlayer(path, onFailure = { status = t(russian, "Could not play greeting.", "Не удалось воспроизвести приветствие.") })
            TextButton(onClick = { previewFile = null }) { Text(t(russian, "Close preview", "Закрыть прослушивание")) }
        }
        status?.let { Info(it) }
        Toggle(t(russian, "Signal before recording", "Сигнал перед записью"), signal) {
            signal = it; prefs.playAnsweringSignal = it
        }
        if (signal) {
            ChoiceRows(t(russian, "Recording signal", "Сигнал записи"), listOf(
                650 to t(russian, "Low", "Низкий"), 850 to t(russian, "Standard", "Стандартный"),
                1100 to t(russian, "High", "Высокий")
            ), signalHz) { signalHz = it; prefs.answeringSignalHz = it }
            OutlinedButton(enabled = !testingTone, onClick = {
                testingTone = true
                scope.launch {
                    try { previewAnswerSignal(signalHz) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { status = t(russian, "Unable to play the signal.", "Не удалось воспроизвести сигнал.") }
                    finally { testingTone = false }
                }
            }) { Text(t(russian, "Play signal", "Прослушать сигнал")) }
        }
        Text(t(russian, "Answer after: $seconds s", "Ответить через $seconds с"))
        Slider(value = seconds.toFloat(), onValueChange = { seconds = it.roundToInt() },
            onValueChangeFinished = { prefs.answeringDelaySeconds = seconds }, valueRange = 3f..60f, steps = 56)
        Text(t(russian, "Active days and hours", "Активные дни и часы"), style = MaterialTheme.typography.titleMedium)
        val dayNames = if (russian) listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс") else listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
        dayNames.forEachIndexed { index, label ->
            val id = (index + 1).toString()
            Toggle(label, id in days) { days = if (it) days + id else days - id; prefs.answeringDays = days }
        }
        Text(t(russian, "From: $start:00", "С: $start:00"))
        Slider(value = start.toFloat(), onValueChange = { start = it.roundToInt() },
            onValueChangeFinished = { prefs.answeringStartHour = start }, valueRange = 0f..23f, steps = 22)
        Text(t(russian, "Until: $end:00", "До: $end:00"))
        Slider(value = end.toFloat(), onValueChange = { end = it.roundToInt() },
            onValueChangeFinished = { prefs.answeringEndHour = end }, valueRange = 0f..23f, steps = 22)
        Info(t(russian, "Matching hours mean all day. Overnight schedules continue into the next day.",
            "Одинаковые часы означают весь день. Ночное расписание продолжается на следующий день."))
        NumberList(t(russian, "Always route immediately", "Переводить сразу"), priority) {
            status = if (runCatching { prefs.answeringImmediate = it; priority = it }.isSuccess) null
                else t(russian, "Could not save the protected rule.", "Не удалось сохранить защищённое правило.")
        }
        NumberList(t(russian, "Never answer these numbers", "Не отвечать этим номерам"), exceptions) {
            status = if (runCatching { prefs.answeringExceptions = it; exceptions = it }.isSuccess) null
                else t(russian, "Could not save the protected rule.", "Не удалось сохранить защищённое правило.")
        }
        if (recorder == null) LinkRow(t(russian, "Messages", "Сообщения")) {
            previewFile = null
            messages = true
        }
    }
}

@Composable
private fun VideoSettings(onBack: () -> Unit) {
    val russian = ru()
    val context = LocalContext.current
    val prefs = remember(context) { MediaPreferences(context) }
    var number by remember { mutableStateOf("") }
    var useNumber by remember { mutableStateOf(false) }
    var selectedNumber by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    val uri = remember(refresh, useNumber, number) {
        if (useNumber) prefs.videoOverride(number) else prefs.globalVideoUri
    }
    var crop by remember { mutableStateOf(prefs.cropVideo) }
    var message by remember { mutableStateOf<String?>(null) }
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { picked ->
        if (picked != null) {
            if (persistRead(context.applicationContext, picked) && runCatching {
                selectedNumber?.let { prefs.setVideoOverride(it, picked) } ?: run { prefs.globalVideoUri = picked }
            }.isSuccess) {
                refresh++; message = null
            } else message = t(russian, "Could not keep access to the file.", "Не удалось сохранить доступ к файлу.")
        }
    }
    SettingsLayout(t(russian, "Incoming video", "Видеозаставка"), onBack) {
        Toggle(t(russian, "Set for a specific number", "Назначить определённому номеру"), useNumber) { useNumber = it }
        if (useNumber) OutlinedTextField(number, { if (it.length <= 160) number = it },
            label = { Text(t(russian, "Phone number or SIP address", "Номер телефона или SIP-адрес")) },
            singleLine = true, modifier = Modifier.fillMaxWidth())
        Toggle(t(russian, "Fill screen (crop)", "Заполнить экран (обрезка)"), crop) {
            crop = it; prefs.cropVideo = it
        }
        OutlinedButton(
            enabled = !useNumber || normalizeMediaMatch(number) != null,
            onClick = { selectedNumber = if (useNumber) number else null; choose.launch(arrayOf("video/*")) },
            modifier = Modifier.fillMaxWidth()
        ) { Text(t(russian, "Choose a video", "Выбрать видео")) }
        if (uri != null) {
            Box(Modifier.fillMaxWidth().aspectRatio(0.72f).background(Color.Black)) {
                SilentVideo(uri, crop, Modifier.fillMaxSize()) {
                    message = t(russian, "This video is unavailable or unsupported.", "Видео недоступно или не поддерживается.")
                }
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xAA000000), Color.Transparent, Color(0xAA000000)))))
                Column(Modifier.fillMaxSize().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(t(russian, "Incoming call", "Входящий звонок"), color = Color.White)
                        Text(t(russian, "Video preview", "Предпросмотр видео"), color = Color.White,
                            style = MaterialTheme.typography.headlineMedium)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        Surface(color = Color(0xFFB3261E), shape = MaterialTheme.shapes.large) {
                            Text(t(russian, "Decline", "Отклонить"), Modifier.padding(10.dp), color = Color.White)
                        }
                        Surface(color = Color(0xFF247A41), shape = MaterialTheme.shapes.large) {
                            Text(t(russian, "Answer", "Ответить"), Modifier.padding(10.dp), color = Color.White)
                        }
                    }
                }
            }
            TextButton(onClick = {
                if (useNumber) prefs.setVideoOverride(number, null) else prefs.globalVideoUri = null
                refresh++; message = null
            }) { Text(t(russian, "Remove video", "Снять видео")) }
        }
        message?.let { Info(it) }
        Info(t(russian, "Video has no sound and is skipped in battery saver. A missing file falls back to the normal call screen.",
            "Видео без звука и не воспроизводится в режиме экономии. При отсутствии файла откроется обычный экран звонка."))
    }
}

@Composable
private fun AlertSettings(onBack: () -> Unit) {
    val russian = ru()
    val context = LocalContext.current
    val prefs = remember(context) { MediaPreferences(context) }
    var announcement by remember { mutableStateOf(prefs.announceMode) }
    var locked by remember { mutableStateOf(prefs.announceOnLock) }
    var onConnect by remember { mutableStateOf(prefs.vibrateOnConnect) }
    var onDisconnect by remember { mutableStateOf(prefs.vibrateOnDisconnect) }
    var sipNoise by remember { mutableStateOf(prefs.sipNoiseSuppression) }
    var flip by remember { mutableStateOf(prefs.flipToSilence) }
    var raise by remember { mutableStateOf(prefs.raiseToAnswer) }
    var raiseConfirm by remember { mutableStateOf(false) }
    val sensors = context.getSystemService(android.hardware.SensorManager::class.java)
    val accelerometer = sensors?.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER) != null
    val proximity = sensors?.getDefaultSensor(android.hardware.Sensor.TYPE_PROXIMITY) != null
    var theme by remember { mutableStateOf(prefs.themeMode) }
    var failed by remember { mutableStateOf(false) }
    fun open(action: String) { failed = runCatching { context.startActivity(Intent(action)) }.isFailure }
    SettingsLayout(t(russian, "Sounds and appearance", "Звуки и внешний вид"), onBack) {
        ChoiceRows(t(russian, "Theme", "Тема"), listOf(
            "system" to t(russian, "System", "Системная"), "light" to t(russian, "Light", "Светлая"),
            "dark" to t(russian, "Dark", "Тёмная"), "amoled" to "AMOLED"), theme) { theme = it; prefs.themeMode = it }
        ChoiceRows(t(russian, "Announce incoming callers", "Озвучивание звонящего"), listOf(
            "off" to t(russian, "Off", "Выкл."), "headset" to t(russian, "Headset only (generic alert)", "Только гарнитура (без имени)"),
            "always" to t(russian, "Always", "Всегда")), announcement) { announcement = it; prefs.announceMode = it }
        Info(t(russian, "Private headset mode uses a generic alert only; no name or number is spoken because Android may reroute audio.",
            "В режиме гарнитуры произносится только общее оповещение: имя и номер не озвучиваются, поскольку Android может изменить аудиомаршрут."))
        Toggle(t(russian, "Announce when screen is locked", "Озвучивать при заблокированном экране"), locked) {
            locked = it; prefs.announceOnLock = it
        }
        Toggle(t(russian, "Vibrate on connection", "Вибрация при соединении"), onConnect) {
            onConnect = it; prefs.vibrateOnConnect = it
        }
        Toggle(t(russian, "Vibrate on disconnection", "Вибрация при завершении"), onDisconnect) {
            onDisconnect = it; prefs.vibrateOnDisconnect = it
        }
        Toggle(t(russian, "Flip to silence incoming call", "Перевернуть, чтобы заглушить звонок"), flip, enabled = accelerometer) {
            flip = it; prefs.flipToSilence = it
        }
        Toggle(t(russian, "Lift to ear to answer", "Поднести к уху для ответа"), raise, enabled = accelerometer && proximity) {
            if (!it) { raise = false; prefs.raiseToAnswer = false } else raiseConfirm = true
        }
        if (!accelerometer || !proximity) Info(t(russian, "Some gestures require sensors this device does not expose.",
            "Для некоторых жестов требуются датчики, которых нет на этом устройстве."))
        Toggle(t(russian, "SIP noise suppression", "Шумоподавление SIP"), sipNoise) {
            sipNoise = it; prefs.sipNoiseSuppression = it
        }
        Info(t(russian, "SIM noise reduction is managed by the device firmware.", "Шумоподавление SIM управляется прошивкой устройства."))
        LinkRow(t(russian, "System sound settings", "Системные настройки звука")) { open(Settings.ACTION_SOUND_SETTINGS) }
        LinkRow(t(russian, "SIM and network", "SIM и сеть")) { open(Settings.ACTION_WIRELESS_SETTINGS) }
        LinkRow(t(russian, "Accessibility", "Специальные возможности")) { open(Settings.ACTION_ACCESSIBILITY_SETTINGS) }
        if (failed) Info(t(russian, "Settings screen not available.", "Настройка недоступна на устройстве."))
    }
    if (raiseConfirm) AlertDialog(
        onDismissRequest = { raiseConfirm = false },
        title = { Text(t(russian, "Enable lift to answer?", "Включить ответ при поднесении?")) },
        text = { Text(t(russian, "While the phone is unlocked with the screen on, lifting it from a face-up surface toward your ear can answer a ringing SIM call.",
            "Когда телефон разблокирован и экран включён, поднесение к уху из положения экраном вверх может принять входящий SIM-звонок.")) },
        confirmButton = { TextButton(onClick = { raise = true; prefs.raiseToAnswer = true; raiseConfirm = false }) {
            Text(t(russian, "Enable", "Включить"))
        } },
        dismissButton = { TextButton(onClick = { raiseConfirm = false }) { Text(t(russian, "Cancel", "Отмена")) } }
    )
}

@Composable
private fun AboutPhone(onBack: () -> Unit) {
    val russian = ru()
    val context = LocalContext.current
    val version = remember(context) {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }
    SettingsLayout(t(russian, "About DarkLine Phone", "О DarkLine Phone"), onBack) {
        Text("DarkLine Phone", style = MaterialTheme.typography.headlineMedium)
        Text(t(russian, "Version $version", "Версия $version"))
        Info(t(russian, "Distributed under GPLv3. Dependency notices are maintained in the repository.",
            "Лицензия GPLv3. Уведомления о лицензиях зависимостей доступны в репозитории."))
        var failed by remember { mutableStateOf(false) }
        LinkRow(t(russian, "Source code and notices", "Исходный код и лицензии")) {
            failed = runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/DarkLineDIXX/darkline-phone")))
            }.isFailure
        }
        if (failed) Info("https://github.com/DarkLineDIXX/darkline-phone")
    }
}

@Composable
internal fun ArchiveScreen(messagesOnly: Boolean, onBack: () -> Unit) {
    val russian = ru()
    val context = LocalContext.current
    val prefs = remember(context) { MediaPreferences(context) }
    val archive = remember(context) { RecordingArchive(context) }
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf<String?>(null) }
    var authenticated by remember { mutableStateOf(!prefs.archiveLock) }
    var entries by remember { mutableStateOf<List<RecordingEntry>?>(null) }
    var query by remember { mutableStateOf("") }
    var page by remember { mutableIntStateOf(0) }
    var playback by remember { mutableStateOf<Pair<RecordingEntry, MediaDataSource>?>(null) }
    val playbackAccess = remember { AtomicBoolean(false) }
    var deleteCandidate by remember { mutableStateOf<RecordingEntry?>(null) }
    var exportCandidate by remember { mutableStateOf<RecordingEntry?>(null) }
    var busy by remember { mutableStateOf(false) }
    var pendingImport by remember { mutableStateOf<Uri?>(null) }
    var pendingExport by remember { mutableStateOf<Pair<RecordingEntry, Uri>?>(null) }
    val activity = context.mediaActivity()
    val lifecycle = (activity as? androidx.lifecycle.LifecycleOwner)?.lifecycle
    fun screenUsable(): Boolean = context.isArchiveScreenUsable()
    var foreground by remember { mutableStateOf(lifecycle?.currentState?.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) == true) }
    fun requirePlaybackAccess() {
        check(playbackAccess.get() && screenUsable()) { "Archive playback authorization expired" }
    }
    fun invalidate() {
        playbackAccess.set(false)
        authenticated = false
        entries = null
        query = ""
        runCatching { playback?.second?.close() }
        playback = null
        deleteCandidate = null
    }
    DisposableEffect(activity, lifecycle) {
        val window = activity?.window
        val wasSecure = window?.attributes?.flags?.and(android.view.WindowManager.LayoutParams.FLAG_SECURE) != 0
        window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE,
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> { foreground = false; invalidate() }
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> {
                    foreground = true
                    if (!prefs.archiveLock && screenUsable()) authenticated = true
                }
                else -> Unit
            }
        }
        lifecycle?.addObserver(observer)
        onDispose {
            lifecycle?.removeObserver(observer)
            playbackAccess.set(false)
            runCatching { playback?.second?.close() }
            if (!wasSecure) window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
    LaunchedEffect(authenticated, foreground) {
        playbackAccess.set(archiveCanReveal(authenticated, foreground, screenUsable()))
        while (authenticated && foreground) {
            if (!screenUsable()) { invalidate(); break }
            delay(100)
        }
    }
    val authLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        authenticated = result.resultCode == Activity.RESULT_OK && screenUsable()
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) pendingImport = uri
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val item = exportCandidate
        exportCandidate = null
        if (item != null && uri != null) pendingExport = item to uri
    }
    // File picker pauses the activity; hold its result without decrypting/exporting until the user
    // returns and reauthenticates the archive. Activity-result URI grants remain in effect.
    LaunchedEffect(authenticated, foreground, pendingImport, pendingExport) {
        if (!archiveCanReveal(authenticated, foreground, screenUsable()) || busy) return@LaunchedEffect
        pendingImport?.let { uri ->
            busy = true
            try {
                withContext(Dispatchers.IO) { archive.importDocument(uri) }
                version++; status = null
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                status = t(russian, "Unable to import. Choose a valid audio file under 128 MB.",
                    "Импорт не удался. Выберите исправный аудиофайл до 128 МБ.")
            } finally { busy = false; pendingImport = null }
        }
        pendingExport?.let { (item, uri) ->
            if (!authenticated || !foreground) return@let
            busy = true
            try {
                withContext(Dispatchers.IO) {
                    archive.exportVerified(item, ::requirePlaybackAccess) {
                        context.contentResolver.openOutputStream(uri, "w") ?: throw IOException("Export destination unavailable")
                    }
                }
                status = t(russian, "Recording exported.", "Запись экспортирована.")
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { status = t(russian, "Unable to save the recording.", "Не удалось сохранить запись.") }
            finally { busy = false; pendingExport = null }
        }
    }
    LaunchedEffect(authenticated, foreground, version) {
        if (!archiveCanReveal(authenticated, foreground, screenUsable())) return@LaunchedEffect
        try {
            entries = withContext(Dispatchers.IO) {
                archive.cleanupStaleTemporaryFiles()
                archive.prune()
                archive.listEntries().filter { it.source != "greeting" && (it.source == "answering") == messagesOnly }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { status = t(russian, "The protected archive could not be read.", "Не удалось прочитать защищённый архив.") }
    }

    SettingsLayout(
        if (messagesOnly) t(russian, "Answering messages", "Сообщения автоответчика") else t(russian, "Recordings", "Записи"),
        onBack
    ) {
        if (!archiveCanReveal(authenticated, foreground, screenUsable())) {
            Info(t(russian, "Unlock the archive with your device screen lock.", "Откройте архив с помощью блокировки устройства."))
            Button(onClick = {
                @Suppress("DEPRECATION")
                val intent = context.getSystemService(KeyguardManager::class.java)
                    ?.createConfirmDeviceCredentialIntent(t(russian, "Voice archive", "Архив записей"), null)
                if (intent != null) authLauncher.launch(intent)
                else status = t(russian, "Device authentication is not available.", "Проверка подлинности устройства недоступна.")
            }) { Text(t(russian, "Unlock", "Открыть")) }
        } else {
            if (!messagesOnly) OutlinedButton(onClick = { open.launch(arrayOf("audio/*")) }, enabled = !busy) {
                Text(t(russian, "Import audio", "Импортировать аудио"))
            }
            OutlinedTextField(query, { if (it.length <= 160) { query = it; page = 0 } }, singleLine = true,
                label = { Text(t(russian, "Search", "Поиск")) }, modifier = Modifier.fillMaxWidth())
            playback?.let { (entry, source) ->
                Text(entry.displayName, style = MaterialTheme.typography.titleMedium)
                ArchiveAudioPlayer(source, onFailure = { status = t(russian, "Audio playback failed.", "Не удалось воспроизвести аудио.") })
                TextButton(onClick = { playback = null }) { Text(t(russian, "Close player", "Закрыть плеер")) }
                HorizontalDivider()
            }
            val found = entries?.filter { it.displayName.contains(query, ignoreCase = true) }.orEmpty()
            if (entries?.isEmpty() == true) Info(t(russian, "No saved audio.", "Нет сохранённого аудио."))
            else if (entries == null && status == null) Info(t(russian, "Reading archive…", "Читаем архив…"))
            else if (entries != null && found.isEmpty()) Info(t(russian, "No matches.", "Совпадений нет."))
            val lastPage = if (found.isEmpty()) 0 else (found.size - 1) / 30
            val displayPage = page.coerceIn(0, lastPage)
            found.drop(displayPage * 30).take(30).forEach { entry ->
                Text(entry.displayName, style = MaterialTheme.typography.titleMedium)
                val source = when (entry.source) {
                    "import" -> t(russian, "Imported", "Импортировано")
                    "answering" -> t(russian, "SIP message", "SIP-сообщение")
                    "sim" -> "SIM"
                    else -> "SIP"
                }
                Text("$source • ${DateFormat.getDateTimeInstance().format(Date(entry.recordedAt))} • ${timeText(entry.durationMs)}",
                    style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(enabled = !busy, onClick = {
                        scope.launch {
                            busy = true
                            val unopened = AtomicReference<MediaDataSource?>(null)
                            try {
                                val source = withContext(Dispatchers.IO) {
                                    archive.openPlaybackSource(entry, ::requirePlaybackAccess).also(unopened::set)
                                }
                                if (archiveCanReveal(authenticated, foreground, screenUsable())) {
                                    playback = entry to source
                                    unopened.set(null)
                                    status = null
                                }
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { status = t(russian, "Audio unavailable.", "Аудио недоступно.") }
                            finally {
                                runCatching { unopened.getAndSet(null)?.close() }
                                busy = false
                            }
                        }
                    }) { Text(t(russian, "Player", "Плеер")) }
                    TextButton(enabled = !busy, onClick = {
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { archive.setFavorite(entry.id, !entry.favorite) }
                                version++
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { status = t(russian, "Unable to update entry.", "Не удалось изменить запись.") }
                        }
                    }) { Text(if (entry.favorite) "★" else "☆") }
                    TextButton(enabled = !busy, onClick = {
                        val extension = when (entry.mimeType) {
                            "audio/mpeg" -> "mp3"
                            "audio/mp4", "audio/x-m4a" -> "m4a"
                            "audio/aac" -> "aac"
                            "audio/ogg", "audio/opus" -> "ogg"
                            "audio/wav", "audio/x-wav" -> "wav"
                            else -> "audio"
                        }
                        exportCandidate = entry
                        save.launch("darkline-${entry.id.take(8)}.$extension")
                    }) { Text(t(russian, "Export", "Экспорт")) }
                    TextButton(enabled = !busy, onClick = { deleteCandidate = entry }) { Text(t(russian, "Delete", "Удалить")) }
                }
                HorizontalDivider()
            }
            if (lastPage > 0) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(enabled = displayPage > 0, onClick = { page = displayPage - 1 }) {
                    Text(t(russian, "Previous", "Назад"))
                }
                Text("${displayPage + 1} / ${lastPage + 1}")
                TextButton(enabled = displayPage < lastPage, onClick = { page = displayPage + 1 }) {
                    Text(t(russian, "Next", "Дальше"))
                }
            }
        }
        status?.let { Info(it) }
    }
    deleteCandidate?.takeIf { authenticated && foreground }?.let { entry ->
        AlertDialog(onDismissRequest = { deleteCandidate = null },
            title = { Text(t(russian, "Delete this recording?", "Удалить эту запись?")) },
            confirmButton = {
                TextButton(onClick = {
                    deleteCandidate = null
                    if (playback?.first?.id == entry.id) playback = null
                    scope.launch {
                        try {
                            if (!withContext(Dispatchers.IO) { archive.delete(entry.id) }) throw IOException()
                            version++; status = null
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { status = t(russian, "Unable to delete the recording.", "Не удалось удалить запись.") }
                    }
                }) { Text(t(russian, "Delete", "Удалить")) }
            },
            dismissButton = { TextButton(onClick = { deleteCandidate = null }) {
                Text(t(russian, "Cancel", "Отмена"))
            } })
    }
}

@Composable
private fun AudioPlayer(file: File, onFailure: () -> Unit) =
    AudioPlayerCore(file, setup = { it.setDataSource(file.absolutePath) }, releaseSource = { file.delete(); Unit }, onFailure = onFailure)

@Composable
private fun ArchiveAudioPlayer(source: MediaDataSource, onFailure: () -> Unit) =
    AudioPlayerCore(source, setup = { it.setDataSource(source) }, releaseSource = { source.close() }, onFailure = onFailure)

@Composable
private fun AudioPlayerCore(sourceKey: Any, setup: (MediaPlayer) -> Unit,
                            releaseSource: () -> Unit, onFailure: () -> Unit) {
    val russian = ru()
    val player = remember(sourceKey) { MediaPlayer() }
    var ready by remember(sourceKey) { mutableStateOf(false) }
    var playing by remember(sourceKey) { mutableStateOf(false) }
    var at by remember(sourceKey) { mutableIntStateOf(0) }
    var duration by remember(sourceKey) { mutableIntStateOf(0) }
    val context = LocalContext.current
    val lifecycle = (context.mediaActivity() as? androidx.lifecycle.LifecycleOwner)?.lifecycle
    DisposableEffect(player, lifecycle) {
        var released = false
        fun release() {
            if (released) return
            released = true
            ready = false
            playing = false
            runCatching { player.setVolume(0f, 0f) }
            runCatching { player.release() }
            runCatching { releaseSource() }
        }
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE || event == androidx.lifecycle.Lifecycle.Event.ON_STOP) release()
        }
        lifecycle?.addObserver(observer)
        try {
            setup(player)
            player.setAudioAttributes(android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
            player.setOnPreparedListener { p ->
                if (!released && context.isArchiveScreenUsable()) {
                    duration = p.duration.coerceAtLeast(0); ready = true
                } else release()
            }
            player.setOnCompletionListener { if (!released) { playing = false; at = 0; runCatching { player.seekTo(0) } } }
            player.setOnErrorListener { _, _, _ -> if (!released) { release(); onFailure() }; true }
            player.prepareAsync()
        } catch (_: Exception) { release(); onFailure() }
        onDispose { lifecycle?.removeObserver(observer); release() }
    }
    LaunchedEffect(player, playing) {
        while (playing) {
            if (!context.isArchiveScreenUsable()) {
                runCatching { player.setVolume(0f, 0f); player.pause() }
                playing = false
                break
            }
            at = runCatching { player.currentPosition }.getOrDefault(at)
            delay(200)
        }
    }
    if (ready) {
        Slider(value = at.toFloat().coerceIn(0f, duration.coerceAtLeast(1).toFloat()),
            onValueChange = { at = it.roundToInt(); runCatching { player.seekTo(at) } },
            valueRange = 0f..duration.coerceAtLeast(1).toFloat())
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("${timeText(at.toLong())} / ${timeText(duration.toLong())}")
            OutlinedButton(onClick = {
                runCatching { if (playing) player.pause() else player.start() }
                    .onSuccess { playing = !playing }.onFailure { onFailure() }
            }) { Text(if (playing) t(russian, "Pause", "Пауза") else t(russian, "Play", "Слушать")) }
        }
    }
}

private fun timeText(milliseconds: Long): String {
    val sec = milliseconds.coerceAtLeast(0) / 1000
    return "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}"
}

private fun persistRead(context: android.content.Context, uri: Uri): Boolean = runCatching {
    context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    true
}.getOrDefault(false)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsLayout(title: String, onBack: () -> Unit, body: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    val russian = ru()
    BackHandler(onBack = onBack)
    Scaffold(topBar = {
        TopAppBar(title = { Text(title) }, navigationIcon = {
            TextButton(onClick = onBack) { Text(t(russian, "Back", "Назад")) }
        })
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            body()
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun PhoneSettingsGroup(body: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .60f))) {
        Column(Modifier.fillMaxWidth(), content = body)
    }
}

@Composable
private fun SettingsRule() {
    HorizontalDivider(Modifier.padding(horizontal = 14.dp), thickness = .5.dp, color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun LinkRow(label: String, description: String? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium, letterSpacing = (-0.15).sp))
            if (description != null) Text(description, style = MaterialTheme.typography.bodySmall.copy(letterSpacing = 0.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text("›", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Normal), color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha=.7f))
    }
}

@Composable
private fun Toggle(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f).padding(end = 16.dp))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun Info(label: String) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth()) {
        Text(label, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun <T> ChoiceRows(title: String, choices: List<Pair<T,String>>, value: T, choose: (T) -> Unit) {
    Text(title, style = MaterialTheme.typography.titleMedium)
    Column {
        choices.forEach { (key, label) ->
            Row(Modifier.fillMaxWidth().clickable { choose(key) }.padding(vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.RadioButton(selected = value == key, onClick = null, modifier = Modifier.padding(end = 12.dp))
                Text(label, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

@Composable
private fun NumberList(title: String, numbers: Set<String>, change: (Set<String>) -> Unit) {
    val russian = ru()
    var input by remember(title) { mutableStateOf("") }
    Text(title, style = MaterialTheme.typography.titleMedium)
    OutlinedTextField(value = input, onValueChange = { if (it.length <= 160) input = it },
        label = { Text(t(russian, "Number / SIP address", "Номер / SIP-адрес")) },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedButton(enabled = normalizeMediaMatch(input) != null && numbers.size < 500, onClick = {
        normalizeMediaMatch(input)?.let { change(numbers + it) }; input = ""
    }) { Text(t(russian, "Add", "Добавить")) }
    numbers.sorted().forEach { n ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(n, Modifier.weight(1f))
            TextButton(onClick = { change(numbers - n) }) { Text(t(russian, "Remove", "Убрать")) }
        }
    }
}

private fun android.content.Context.mediaActivity(): Activity? {
    var next: android.content.Context = this
    while (next is android.content.ContextWrapper) {
        if (next is Activity) return next
        val base = next.baseContext
        if (base === next) break
        next = base
    }
    return next as? Activity
}
private fun android.content.Context.isArchiveScreenUsable(): Boolean = runCatching {
    val lock = getSystemService(KeyguardManager::class.java) ?: return@runCatching false
    val power = getSystemService(android.os.PowerManager::class.java) ?: return@runCatching false
    power.isInteractive && !lock.isDeviceLocked && !lock.isKeyguardLocked
}.getOrDefault(false)
