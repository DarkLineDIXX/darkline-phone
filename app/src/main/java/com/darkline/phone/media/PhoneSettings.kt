package com.darkline.phone.media

import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.platform.testTag
import com.darkline.phone.ui.Glyph
import com.darkline.phone.ui.PhoneGlyph
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import com.darkline.phone.data.BackupSettings
import com.darkline.phone.data.LegacySipCredentials
import com.darkline.phone.update.UpdateSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import com.darkline.phone.diagnostics.DiagnosticEvent
import com.darkline.phone.diagnostics.DiagnosticOperation
import com.darkline.phone.diagnostics.DiagnosticOutcome
import com.darkline.phone.diagnostics.DiagnosticReason
import com.darkline.phone.diagnostics.DiagnosticRuntime
import com.darkline.phone.diagnostics.DiagnosticSource
import com.darkline.phone.diagnostics.DiagnosticStage
import com.darkline.phone.diagnostics.DiagnosticVolume
import kotlinx.coroutines.flow.collect

private fun t(ru: Boolean, en: String, russian: String) = if (ru) russian else en

@Composable
fun PhoneSettings(initialPage: String = "main", onBack: () -> Unit) {
    val russian = ru()
    val context = LocalContext.current
    val entry = initialPage.takeIf { it in setOf("main", "recordings", "video", "alerts", "sound", "appearance", "backup", "updates", "legacy") } ?: "main"
    var page by rememberSaveable(entry) { mutableStateOf(entry) }
    val back = { if (entry == "main") page = "main" else onBack() }
    when (page) {
        "recordings" -> RecordingOptions(back)
        "video" -> IncomingVideoSettings(back)
        "alerts", "sound", "appearance" -> AlertSettings(back, page)
        "backup" -> BackupSettings {
            if (com.darkline.phone.data.PortableBackupRecovery.hasPending(context)) onBack() else back()
        }
        "updates" -> UpdateSettings(back)
        "legacy" -> SettingsLayout(t(russian, "Earlier SIP account", "Старая SIP-учётная запись"), back) { LegacyAccountCleanup(showEmpty = true) }
        else -> SettingsLayout(t(russian, "Settings", "Настройки"), onBack) {
            PhoneSettingsGroup {
                LinkRow(t(russian, "Local audio archive", "Локальный архив аудио"),
                    t(russian, "Import and protected local archive", "Импорт и защищённый локальный архив")) { page = "recordings" }
            }
            PhoneSettingsGroup {
                LinkRow(t(russian, "Call photo & video", "Фото и видео вызова"),
                    t(russian, "Local background and live-layout preview", "Локальный фон и предпросмотр экрана вызова")) { page = "video" }
                SettingsRule()
                LinkRow(t(russian, "Sound, vibration and appearance", "Звук, вибрация и оформление"),
                    t(russian, "Call announcements, noise handling and theme", "Оповещения, шумоподавление и тема")) { page = "alerts" }
            }
            PhoneSettingsGroup {
                LinkRow(t(russian, "Backups", "Резервные копии")) { page = "backup" }
                SettingsRule()
                LinkRow(t(russian, "Updates", "Обновления")) { page = "updates" }
                LegacyAccountCleanup()
            }
        }
    }
}

@Composable
private fun LegacyAccountCleanup(showEmpty: Boolean = false) {
    val context = LocalContext.current
    val russian = ru()
    val scope = rememberCoroutineScope()
    var exists by remember(context) { mutableStateOf(false) }
    var checked by remember(context) { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf(false) }
    LaunchedEffect(context) {
        val previous = withContext(Dispatchers.IO) { runCatching { LegacySipCredentials.hasSavedProfile(context) } }
        exists = previous.getOrDefault(false)
        failure = previous.isFailure
        checked = true
    }
    if (showEmpty && !exists && !failure) Info(if (checked) t(russian, "No earlier account saved on this device.", "На устройстве не сохранена старая учётная запись.")
        else t(russian, "Checking local account…", "Проверяем локальную учётную запись…"))
    if (exists || failure) {
        SettingsRule()
        LinkRow(t(russian, "Forget old SIP account", "Удалить данные старого SIP-аккаунта"),
            t(russian, "Only the previously saved account; recordings remain", "Только ранее сохранённая учётная запись; записи останутся")) {
            if (!busy) confirm = true
        }
        if (failure) Info(t(russian, "Could not verify account removal. Please retry.",
            "Не удалось подтвердить удаление учётной записи. Повторите попытку."))
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(t(russian, "Forget old account?", "Удалить данные старой учётной записи?")) },
        text = { Text(t(russian, "This deletes the encrypted account credentials from this device. Existing recordings, messages and other settings are not removed.",
            "Зашифрованные данные учётной записи будут удалены с устройства. Существующие записи, сообщения и другие настройки сохранятся.")) },
        confirmButton = { TextButton(onClick = {
            confirm = false
            busy = true
            scope.launch {
                try {
                    val removed = withContext(Dispatchers.IO) {
                        runCatching { LegacySipCredentials.forget(context) }.getOrDefault(false)
                    }
                    failure = !removed
                    exists = if (removed) false else withContext(Dispatchers.IO) {
                        runCatching { LegacySipCredentials.hasSavedProfile(context) }.getOrDefault(true)
                    }
                } finally {
                    busy = false
                }
            }
        }) { Text(t(russian, "Delete account data", "Удалить данные")) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(t(russian, "Cancel", "Отмена")) } },
    )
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
    var retention by remember { mutableIntStateOf(prefs.retentionDays) }
    var retentionScheduleError by remember { mutableStateOf(false) }
    var locked by remember { mutableStateOf(prefs.archiveLock) }
    val unlockToDisable = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            locked = false
            prefs.archiveLock = false
        }
    }
    SettingsLayout(t(russian, "Local audio archive", "Локальный архив аудио"), onBack) {
        Info(t(russian, "Automatic SIM call recording and answering with an audio greeting are unavailable through standard Android APIs. You can import recordings you already have.",
            "Стандартные API Android не позволяют автоматически записывать SIM-звонки и передавать голосовое приветствие автоответчика. Можно импортировать уже имеющиеся записи."))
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
        LinkRow(t(russian, "Recording archive", "Архив записей")) { showArchive = true }
    }
}

@Composable
private fun AlertSettings(onBack: () -> Unit, section: String = "alerts") {
    val russian = ru()
    val context = LocalContext.current
    val prefs = remember(context) { MediaPreferences(context) }
    var announcement by remember { mutableStateOf(prefs.announceMode) }
    var locked by remember { mutableStateOf(prefs.announceOnLock) }
    var onConnect by remember { mutableStateOf(prefs.vibrateOnConnect) }
    var onDisconnect by remember { mutableStateOf(prefs.vibrateOnDisconnect) }
    var flip by remember { mutableStateOf(prefs.flipToSilence) }
    var raise by remember { mutableStateOf(prefs.raiseToAnswer) }
    var raiseConfirm by remember { mutableStateOf(false) }
    val sensors = context.getSystemService(android.hardware.SensorManager::class.java)
    val accelerometer = sensors?.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER) != null
    val proximity = sensors?.getDefaultSensor(android.hardware.Sensor.TYPE_PROXIMITY) != null
    var theme by remember { mutableStateOf(prefs.themeMode) }
    var palette by remember { mutableStateOf(prefs.paletteMode) }
    var glass by remember { mutableStateOf(prefs.glassMode) }
    var failed by remember { mutableStateOf(false) }
    fun open(action: String) { failed = runCatching { context.startActivity(Intent(action)) }.isFailure }
    val title = when (section) {
        "sound" -> t(russian, "Sound and vibration", "Звук и вибрация")
        "appearance" -> t(russian, "Appearance", "Внешний вид")
        else -> t(russian, "Sounds and appearance", "Звуки и внешний вид")
    }
    SettingsLayout(title, onBack) {
        if (section != "sound") {
            ChoiceRows(t(russian, "Theme", "Тема"), listOf(
                "system" to t(russian, "System", "Системная"), "light" to t(russian, "Light", "Светлая"),
                "dark" to t(russian, "Dark", "Тёмная"), "amoled" to "AMOLED"), theme) {
                theme = it; prefs.themeMode = it
            }
            ChoiceRows(t(russian, "Color palette", "Цветовая палитра"), listOf(
                "system" to t(russian, "System colors (Android 12+)", "Цвета системы (Android 12+)"),
                "prism" to "DarkLine Prism"), palette) { palette = it; prefs.paletteMode = it }
            ChoiceRows(t(russian, "Glass effects", "Эффекты стекла"), listOf(
                "auto" to t(russian, "Adaptive", "Адаптивные"), "reduced" to t(russian, "Reduced", "Упрощённые"),
                "off" to t(russian, "Off", "Выкл.")), glass) { glass = it; prefs.glassMode = it }
            SettingsExplanation(t(russian, "System colors follow Android’s palette where available. AMOLED keeps a black background. Effects fall back to clear surfaces when needed.",
                "Цвета следуют системной палитре Android, если она доступна. AMOLED сохраняет чёрный фон. Эффекты отключаются, когда это необходимо для читаемости."))
        }
        if (section != "appearance") {
            ChoiceRows(t(russian, "Announce incoming callers", "Озвучивание звонящего"), listOf(
                "off" to t(russian, "Off", "Выкл."), "headset" to t(russian, "Headset only (generic alert)", "Только гарнитура (без имени)"),
                "always" to t(russian, "Always", "Всегда")), announcement) { announcement = it; prefs.announceMode = it }
            SettingsExplanation(t(russian, "Private headset mode uses a generic alert only; no name or number is spoken because Android may reroute audio.",
                "В режиме гарнитуры произносится только общее оповещение: имя и номер не озвучиваются, поскольку Android может изменить аудиомаршрут."))
            PhoneSettingsGroup {
                Toggle(t(russian, "Announce when screen is locked", "Озвучивать при заблокированном экране"), locked) {
                    locked = it; prefs.announceOnLock = it
                }
                SettingsRule()
                Toggle(t(russian, "Vibrate on connection", "Вибрация при соединении"), onConnect) {
                    onConnect = it; prefs.vibrateOnConnect = it
                }
                SettingsRule()
                Toggle(t(russian, "Vibrate on disconnection", "Вибрация при завершении"), onDisconnect) {
                    onDisconnect = it; prefs.vibrateOnDisconnect = it
                }
                SettingsRule()
                Toggle(t(russian, "Flip to silence incoming call", "Перевернуть, чтобы заглушить звонок"), flip, enabled = accelerometer) {
                    flip = it; prefs.flipToSilence = it
                }
                SettingsRule()
                Toggle(t(russian, "Lift to ear to answer", "Поднести к уху для ответа"), raise, enabled = accelerometer && proximity) {
                    if (!it) { raise = false; prefs.raiseToAnswer = false } else raiseConfirm = true
                }
            }
            if (!accelerometer || !proximity) Info(t(russian, "Some gestures require sensors this device does not expose.",
                "Для некоторых жестов требуются датчики, которых нет на этом устройстве."))
            // Keep firmware limitations explicit; unlike explanatory details, this
            // prevents a misleading hardware claim.
            Info(t(russian, "SIM noise reduction is managed by the device firmware.", "Шумоподавление SIM управляется прошивкой устройства."))
            PhoneSettingsGroup {
                LinkRow(t(russian, "System sound settings", "Системные настройки звука")) { open(Settings.ACTION_SOUND_SETTINGS) }
                SettingsRule()
                LinkRow(t(russian, "SIM and network", "SIM и сеть")) { open(Settings.ACTION_WIRELESS_SETTINGS) }
                SettingsRule()
                LinkRow(t(russian, "Accessibility", "Специальные возможности")) { open(Settings.ACTION_ACCESSIBILITY_SETTINGS) }
            }
            if (failed) Info(t(russian, "Settings screen not available.", "Настройка недоступна на устройстве."))
        }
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

/** A single honest archive: recordings and imported voice messages, never an answering service. */
@Composable
internal fun ArchiveHub(embedded: Boolean = false, contentBottomPadding: Dp = 0.dp, onBack: () -> Unit) {
    val russian = ru()
    var messages by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        if (!embedded) Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text(t(russian, "Back", "Назад")) }
            Text(t(russian, "Local archive", "Локальный архив"), style = MaterialTheme.typography.titleLarge)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !messages, onClick = { messages = false },
                label = { Text(t(russian, "Recordings", "Записи")) }, modifier = Modifier.weight(1f))
            FilterChip(selected = messages, onClick = { messages = true },
                label = { Text(t(russian, "Messages", "Сообщения")) }, modifier = Modifier.weight(1f))
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            // Remount on category changes so credentials, playback and private query state cannot
            // bleed from one archive category into another.
            androidx.compose.runtime.key(messages) { ArchiveScreen(messagesOnly = messages, embedded = true, contentBottomPadding = contentBottomPadding, onBack = onBack) }
        }
    }
}

@Composable
internal fun ArchiveScreen(messagesOnly: Boolean, embedded: Boolean = false, contentBottomPadding: Dp = 0.dp, onBack: () -> Unit) {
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
    // Only display preferences and scroll position survive navigation. Never save
    // the archive's query, selected recording, permission, decrypted data or playback.
    var favoritesOnly by rememberSaveable { mutableStateOf(false) }
    var unreadOnly by rememberSaveable { mutableStateOf(false) }
    var newestFirst by rememberSaveable { mutableStateOf(true) }
    var page by rememberSaveable { mutableIntStateOf(0) }
    var readyScrollOffset by rememberSaveable { mutableIntStateOf(0) }
    val archiveScroll = rememberScrollState()
    var playback by remember { mutableStateOf<Triple<RecordingEntry, MediaDataSource, DiagnosticOperation>?>(null) }
    var retryEntry by remember { mutableStateOf<RecordingEntry?>(null) }
    val playbackAccess = remember { AtomicBoolean(false) }
    var deleteCandidate by remember { mutableStateOf<RecordingEntry?>(null) }
    var exportCandidate by remember { mutableStateOf<RecordingEntry?>(null) }
    var exportWarning by remember { mutableStateOf<RecordingEntry?>(null) }
    var busy by remember { mutableStateOf(false) }
    var pendingImport by remember { mutableStateOf<Uri?>(null) }
    var pendingExport by remember { mutableStateOf<Pair<RecordingEntry, Uri>?>(null) }
    val activity = context.mediaActivity()
    val lifecycle = (activity as? androidx.lifecycle.LifecycleOwner)?.lifecycle
    fun screenUsable(): Boolean = context.isArchiveScreenUsable()
    var foreground by remember { mutableStateOf(lifecycle?.currentState?.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) == true) }
    fun requirePlaybackAccess() {
        check(playbackAccess.get() && screenUsable() && context.isArchiveAudioUsable()) { "Archive playback authorization expired" }
    }
    fun invalidate() {
        playbackAccess.set(false)
        authenticated = false
        entries = null
        query = ""
        readyScrollOffset = 0
        playback?.third?.mark(DiagnosticStage.CANCEL, DiagnosticOutcome.CANCELLED, DiagnosticReason.LOCKED)
        runCatching { playback?.second?.close() }
        playback = null
        retryEntry = null
        status = null
        deleteCandidate = null
        exportWarning = null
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
            if (playback != null && !context.isArchiveAudioUsable()) {
                playback?.let { (entry, _, operation) ->
                    operation.mark(DiagnosticStage.CANCEL, DiagnosticOutcome.CANCELLED, DiagnosticReason.REAL_CALL)
                    retryEntry = entry
                }
                playback = null
                status = archiveFailureText(russian, DiagnosticReason.REAL_CALL)
            }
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
                withContext(Dispatchers.IO) { archive.importDocument(uri, asMessage = messagesOnly) }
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
                archive.listEntries().filter { (it.source == "answering") == messagesOnly }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { status = t(russian, "The protected archive could not be read.", "Не удалось прочитать защищённый архив.") }
    }

    // ScrollState's saver alone may clamp to the short loading placeholder before
    // decrypted entries arrive. Restore the separately saved UI offset only after
    // the authorized list has been measured, never from a private search payload.
    LaunchedEffect(entries != null, authenticated, foreground) {
        if (entries == null || !archiveCanReveal(authenticated, foreground, screenUsable())) return@LaunchedEffect
        repeat(2) { withFrameNanos { } }
        archiveScroll.scrollTo(readyScrollOffset.coerceIn(0, archiveScroll.maxValue))
        snapshotFlow { archiveScroll.value }.collect { readyScrollOffset = it }
    }

    fun startPlayback(entry: RecordingEntry) {
        if (busy) return
        val operation = DiagnosticRuntime.operation(DiagnosticEvent.ARCHIVE_PLAYBACK, DiagnosticSource.LOCAL_ARCHIVE)
        operation.mark(DiagnosticStage.REQUEST, DiagnosticOutcome.BEGIN)
        if (!archiveCanReveal(authenticated, foreground, screenUsable())) {
            operation.mark(DiagnosticStage.SAFETY, DiagnosticOutcome.BLOCKED, DiagnosticReason.LOCKED)
            return
        }
        if (!context.isArchiveAudioUsable()) {
            operation.mark(DiagnosticStage.SAFETY, DiagnosticOutcome.BLOCKED, DiagnosticReason.REAL_CALL)
            retryEntry = entry
            status = archiveFailureText(russian, DiagnosticReason.REAL_CALL)
            return
        }
        playback?.third?.mark(DiagnosticStage.CANCEL, DiagnosticOutcome.CANCELLED, DiagnosticReason.USER_CANCELLED)
        playback = null
        retryEntry = null
        status = null
        busy = true
        scope.launch {
            val unopened = AtomicReference<MediaDataSource?>(null)
            try {
                val source = withContext(Dispatchers.IO) {
                    archive.openPlaybackSource(entry, ::requirePlaybackAccess).also(unopened::set)
                }
                if (archiveCanReveal(authenticated, foreground, screenUsable()) && context.isArchiveAudioUsable()) {
                    operation.mark(DiagnosticStage.OPEN, DiagnosticOutcome.OK)
                    playback = Triple(entry, source, operation)
                    unopened.set(null)
                } else {
                    operation.mark(DiagnosticStage.SAFETY, DiagnosticOutcome.BLOCKED, DiagnosticReason.NOT_AVAILABLE)
                }
            } catch (cancelled: CancellationException) {
                operation.mark(DiagnosticStage.CANCEL, DiagnosticOutcome.CANCELLED, DiagnosticReason.USER_CANCELLED)
                throw cancelled
            } catch (failure: Exception) {
                val reason = if (failure is SecurityException) DiagnosticReason.PERMISSION else DiagnosticReason.IO_FAILED
                operation.mark(DiagnosticStage.OPEN, DiagnosticOutcome.FAILED, reason)
                if (archiveCanReveal(authenticated, foreground, screenUsable())) {
                    retryEntry = entry
                    status = archiveFailureText(russian, reason)
                }
            } finally {
                runCatching { unopened.getAndSet(null)?.close() }
                busy = false
            }
        }
    }

    val body: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit = {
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
            // Put a recoverable media error above the long list; retry opens a fresh
            // encrypted source and rechecks the current call/authorization.
            retryEntry?.let { entry ->
                status?.let { Info(it) }
                OutlinedButton(onClick = { startPlayback(entry) },
                    enabled = !busy && context.isArchiveAudioUsable(), modifier = Modifier.fillMaxWidth().testTag("archive_audio_retry")) {
                    Text(t(russian, "Retry audio", "Повторить воспроизведение"))
                }
            }
            Text(if (messagesOnly) t(russian, "Local messages only. SIM answering is unavailable through standard Android APIs.", "Только локальные сообщения. Автоответ на SIM через стандартные API Android недоступен.")
                else t(russian, "Local audio only. SIM calls are not automatically recorded.", "Только локальное аудио. SIM-звонки автоматически не записываются."), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = { open.launch(arrayOf("audio/*")) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text(if (messagesOnly) t(russian, "Import voice message", "Импортировать голосовое сообщение") else t(russian, "Import audio", "Импортировать аудио"))
            }
            OutlinedTextField(query, { if (it.length <= 160) { query = it; page = 0 } }, singleLine = true,
                label = { Text(t(russian, "Search", "Поиск")) }, modifier = Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = favoritesOnly, onClick = { favoritesOnly = !favoritesOnly; page = 0 },
                    label = { Text(t(russian, "Favorites", "Избранное")) }, modifier = Modifier.weight(1f))
                if (messagesOnly) FilterChip(selected = unreadOnly, onClick = { unreadOnly = !unreadOnly; page = 0 },
                    label = { Text(t(russian, "Unread", "Не прослушано")) }, modifier = Modifier.weight(1f))
            }
            TextButton(onClick = { newestFirst = !newestFirst; page = 0 }) {
                Text(if (newestFirst) t(russian, "Date: newest first", "Дата: сначала новые") else t(russian, "Date: oldest first", "Дата: сначала старые"))
            }
            val found = remember(entries, query, favoritesOnly, unreadOnly, newestFirst, messagesOnly) {
                ArchiveGroupingPolicy.filtered(entries.orEmpty(), query, favoritesOnly, messagesOnly && unreadOnly, newestFirst)
            }
            if (entries?.isEmpty() == true) Info(if (messagesOnly) androidx.compose.ui.res.stringResource(com.darkline.phone.R.string.ui11_messages_empty) else t(russian, "No saved audio.", "Нет сохранённого аудио."))
            else if (entries == null && status == null) Info(t(russian, "Reading archive…", "Читаем архив…"))
            else if (entries != null && found.isEmpty()) Info(t(russian, "No matches. Clear filters or try a different name.", "Совпадений нет. Сбросьте фильтры или измените запрос."))
            val lastPage = if (found.isEmpty()) 0 else (found.size - 1) / 30
            val displayPage = page.coerceIn(0, lastPage)
            val zone = java.time.ZoneId.systemDefault()
            val today = java.time.LocalDate.now(zone)
            val groups = ArchiveGroupingPolicy.grouped(found.drop(displayPage * 30).take(30), zone)
            groups.forEach { group ->
                val label = when(group.date) {
                    today -> t(russian, "Today", "Сегодня")
                    today.minusDays(1) -> t(russian, "Yesterday", "Вчера")
                    else -> java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM)
                        .withLocale(LocalConfiguration.current.locales[0]).format(group.date)
                }
                Text(label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                group.entries.forEach { entry -> androidx.compose.runtime.key(entry.id) {
                    var more by remember { mutableStateOf(false) }
                    val sourceName = when (entry.source) {
                        "import" -> t(russian, "Imported", "Импортировано")
                        "answering" -> t(russian, "Local message", "Локальное сообщение")
                        "greeting" -> t(russian, "Prior greeting", "Ранее сохранённое приветствие")
                        "sim" -> t(russian, "Existing SIM recording", "Имеющаяся SIM-запись")
                        else -> t(russian, "Earlier recording", "Ранее сохранённая запись")
                    }
                    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                        Row(Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(entry.displayName, style = MaterialTheme.typography.titleSmall,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text("$sourceName · ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(entry.recordedAt))} · ${timeText(entry.durationMs)}",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (messagesOnly) Text(if (entry.listened) t(russian, "Listened", "Прослушано") else t(russian, "New", "Новое"),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (entry.listened) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
                            }
                            TextButton(enabled = !busy, modifier = Modifier.heightIn(min = 48.dp).testTag("archive_play_" + entry.id),
                                onClick = { startPlayback(entry) }) {
                                Glyph(PhoneGlyph.Play, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text(t(russian, "Play", "Слушать"))
                            }
                            Box {
                                TextButton(onClick = { more = true }, enabled = !busy,
                                    modifier = Modifier.heightIn(min = 48.dp)) { Text("⋯") }
                                DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                                    DropdownMenuItem(text = { Text(if (entry.favorite) t(russian, "Remove favorite", "Убрать из избранного") else t(russian, "Favorite", "В избранное")) },
                                        onClick = {
                                            more = false
                                            if (archiveCanReveal(authenticated, foreground, screenUsable())) scope.launch {
                                                try { withContext(Dispatchers.IO) { archive.setFavorite(entry.id, !entry.favorite) }; version++ }
                                                catch (e: CancellationException) { throw e }
                                                catch (_: Exception) { status = t(russian, "Unable to update entry.", "Не удалось изменить запись.") }
                                            }
                                        })
                                    if (messagesOnly && entry.listened) DropdownMenuItem(text = { Text(t(russian, "Mark unread", "Отметить непрослушанным")) },
                                        onClick = {
                                            more = false
                                            if (archiveCanReveal(authenticated, foreground, screenUsable())) scope.launch {
                                                val saved = withContext(Dispatchers.IO) { runCatching { archive.setMessageListened(entry.id, false, ::requirePlaybackAccess) }.getOrDefault(false) }
                                                if (saved) version++ else status = t(russian, "Could not update message.", "Не удалось изменить сообщение.")
                                            }
                                        })
                                    DropdownMenuItem(text = { Text(t(russian, "Export", "Экспорт")) }, onClick = { more = false; exportWarning = entry })
                                    DropdownMenuItem(text = { Text(t(russian, "Delete", "Удалить"), color = MaterialTheme.colorScheme.error) },
                                        onClick = { more = false; deleteCandidate = entry })
                                }
                            }
                        }
                    }
                } }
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
        if (retryEntry == null) status?.let { Info(it) }
    }
    BackHandler(enabled = !embedded, onBack = onBack)
    val content: @Composable () -> Unit = {
        val currentPlayer = playback?.takeIf { archiveCanReveal(authenticated, foreground, screenUsable()) }
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(archiveScroll)
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .padding(bottom = if (currentPlayer == null) contentBottomPadding else 0.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp), content = body)
            currentPlayer?.let { (entry, source, operation) ->
                Surface(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = contentBottomPadding),
                    shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(entry.displayName, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            TextButton(modifier = Modifier.testTag("archive_audio_close"), onClick = {
                                operation.mark(DiagnosticStage.CANCEL, DiagnosticOutcome.CANCELLED, DiagnosticReason.USER_CANCELLED)
                                playback = null
                            }) { Text(t(russian, "Close", "Закрыть")) }
                        }
                        ArchiveAudioPlayer(source, operation,
                            access = { playbackAccess.get() && screenUsable() && context.isArchiveAudioUsable() },
                            onFailure = { reason ->
                                // Do not retain private selection after lock/pause or replace
                                // a newer playback from a late callback.
                                if (playback?.third === operation) {
                                    playback = null
                                    if (archiveCanReveal(authenticated, foreground, screenUsable())) {
                                        retryEntry = entry
                                        status = archiveFailureText(russian, reason)
                                    }
                                }
                            },
                            onStarted = {
                                if (messagesOnly && archiveCanReveal(authenticated, foreground, screenUsable())) scope.launch {
                                    val saved = withContext(Dispatchers.IO) {
                                        runCatching { archive.setMessageListened(entry.id, true, ::requirePlaybackAccess) }.getOrDefault(false)
                                    }
                                    if (saved) version++ else status = t(russian, "Could not save listened status.", "Не удалось сохранить статус прослушивания.")
                                }
                            })
                    }
                }
            }
        }
    }
    if (embedded) content()
    else Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text(t(russian, "Back", "Назад")) }
            Text(if (messagesOnly) t(russian, "Messages", "Сообщения") else t(russian, "Recordings", "Записи"),
                style = MaterialTheme.typography.titleLarge)
        }
        Box(Modifier.weight(1f)) { content() }
    }
    exportWarning?.takeIf { archiveCanReveal(authenticated, foreground, screenUsable()) }?.let { entry ->
        AlertDialog(onDismissRequest = { exportWarning = null },
            title = { Text(t(russian, "Export unencrypted audio?", "Экспортировать незашифрованное аудио?")) },
            text = { Text(t(russian, "The selected destination receives a normal audio file without archive encryption. Choose a location you trust.",
                "В выбранном месте появится обычный аудиофайл без шифрования архива. Выберите доверенное место хранения.")) },
            confirmButton = { TextButton(onClick = {
                exportWarning = null
                if (archiveCanReveal(authenticated, foreground, screenUsable())) {
                    val extension = when (entry.mimeType) {
                        "audio/mpeg" -> "mp3"; "audio/mp4", "audio/x-m4a" -> "m4a"; "audio/aac" -> "aac"
                        "audio/ogg", "audio/opus" -> "ogg"; "audio/wav", "audio/x-wav" -> "wav"; else -> "audio"
                    }
                    exportCandidate = entry
                    runCatching { save.launch("darkline-${entry.id.take(8)}.$extension") }.onFailure {
                        exportCandidate = null; status = t(russian, "Save location unavailable.", "Место сохранения недоступно.")
                    }
                }
            }) { Text(t(russian, "Choose destination", "Выбрать место")) } },
            dismissButton = { TextButton(onClick = { exportWarning = null }) { Text(t(russian, "Cancel", "Отмена")) } })
    }
    deleteCandidate?.takeIf { archiveCanReveal(authenticated, foreground, screenUsable()) }?.let { entry ->
        AlertDialog(onDismissRequest = { deleteCandidate = null },
            title = { Text(t(russian, "Delete this recording?", "Удалить эту запись?")) },
            confirmButton = {
                TextButton(onClick = {
                    deleteCandidate = null
                    if (!archiveCanReveal(authenticated, foreground, screenUsable())) return@TextButton
                    if (playback?.first?.id == entry.id) playback = null
                    if (retryEntry?.id == entry.id) { retryEntry = null; status = null }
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

private fun archiveFailureText(russian: Boolean, reason: DiagnosticReason): String = when (reason) {
    DiagnosticReason.REAL_CALL, DiagnosticReason.COMMUNICATION_MODE -> t(russian,
        "Playback interrupted by a call. Retry after the call.", "Воспроизведение прервано звонком. Повторите после звонка.")
    DiagnosticReason.AUDIO_FOCUS_LOST, DiagnosticReason.AUDIO_FOCUS_DENIED -> t(russian,
        "Audio focus unavailable. Stop other audio and retry.", "Звуковой фокус недоступен. Остановите другое аудио и повторите.")
    DiagnosticReason.TIMEOUT -> t(russian, "Playback did not progress. Retry.", "Воспроизведение не продвигается. Повторите.")
    DiagnosticReason.PERMISSION, DiagnosticReason.LOCKED -> t(russian,
        "Audio access unavailable. Unlock the archive and retry.", "Нет доступа к аудио. Откройте архив и повторите.")
    DiagnosticReason.INIT_FAILED, DiagnosticReason.IO_FAILED -> t(russian,
        "Audio file could not be opened or decoded. Retry.", "Не удалось открыть или декодировать аудиофайл. Повторите.")
    else -> t(russian, "Audio playback unavailable. Retry.", "Воспроизведение аудио недоступно. Повторите.")
}

@Composable
internal fun ArchiveAudioPlayer(source: MediaDataSource, operation: DiagnosticOperation,
                                access: () -> Boolean, onFailure: (DiagnosticReason) -> Unit, onStarted: () -> Unit = {}) =
    AudioPlayerCore(source, setup = { it.setDataSource(source) }, releaseSource = { source.close() }, operation = operation,
        access = access, onFailure = onFailure, onStarted = onStarted)

@Composable
private fun AudioPlayerCore(sourceKey: Any, setup: (MediaPlayer) -> Unit,
                            releaseSource: () -> Unit, operation: DiagnosticOperation, access: () -> Boolean,
                            onFailure: (DiagnosticReason) -> Unit, onStarted: () -> Unit) {
    val russian = ru()
    val player = remember(sourceKey) { MediaPlayer() }
    var ready by remember(sourceKey) { mutableStateOf(false) }
    var playing by remember(sourceKey) { mutableStateOf(false) }
    var at by remember(sourceKey) { mutableIntStateOf(0) }
    var duration by remember(sourceKey) { mutableIntStateOf(0) }
    var completed by remember(sourceKey) { mutableStateOf(false) }
    var startedOnce by remember(sourceKey) { mutableStateOf(false) }
    var muted by remember(sourceKey) { mutableStateOf(false) }
    val released = remember(sourceKey) { AtomicBoolean(false) }
    val focus = remember(sourceKey) { AtomicReference<PreviewAudioFocus?>(null) }
    val context = LocalContext.current
    val lifecycle = (context.mediaActivity() as? androidx.lifecycle.LifecycleOwner)?.lifecycle

    fun abandonFocus() { focus.getAndSet(null)?.close() }
    fun release() {
        if (!released.compareAndSet(false, true)) return
        ready = false
        playing = false
        abandonFocus()
        runCatching { player.setVolume(0f, 0f) }
        val playerReleased = runCatching { player.release() }.isSuccess
        val sourceReleased = runCatching { releaseSource() }.isSuccess
        operation.mark(DiagnosticStage.RELEASE,
            if (playerReleased && sourceReleased) DiagnosticOutcome.OK else DiagnosticOutcome.FAILED,
            if (playerReleased && sourceReleased) null else DiagnosticReason.IO_FAILED)
    }
    fun fail(reason: DiagnosticReason, stage: DiagnosticStage = DiagnosticStage.RESULT) {
        if (released.get()) return
        operation.mark(stage,
            if (reason == DiagnosticReason.REAL_CALL || reason == DiagnosticReason.LOCKED) DiagnosticOutcome.CANCELLED
            else DiagnosticOutcome.FAILED, reason)
        release()
        onFailure(reason)
    }
    fun start() {
        if (released.get() || !ready) return
        if (!access() || !context.isArchiveScreenUsable()) {
            fail(DiagnosticReason.REAL_CALL, DiagnosticStage.SAFETY)
            return
        }
        abandonFocus()
        val requestedFocus = PreviewAudioFocus(context) {
            // The focus listener is dispatched on the main looper. Do not auto-resume.
            fail(DiagnosticReason.AUDIO_FOCUS_LOST, DiagnosticStage.PROGRESS)
        }
        focus.set(requestedFocus)
        if (!requestedFocus.acquire()) {
            fail(DiagnosticReason.AUDIO_FOCUS_DENIED, DiagnosticStage.START)
            return
        }
        if (released.get() || !access() || !context.isArchiveScreenUsable()) {
            if (!released.get()) fail(DiagnosticReason.REAL_CALL, DiagnosticStage.SAFETY)
            return
        }
        try {
            player.start()
            operation.mark(if (startedOnce) DiagnosticStage.RESUME else DiagnosticStage.START, DiagnosticOutcome.OK)
            playing = true
            startedOnce = true
            completed = false
            muted = localMediaVolume(context) == DiagnosticVolume.MUTED
            onStarted()
        } catch (_: Exception) { fail(DiagnosticReason.START_FAILED, DiagnosticStage.START) }
    }
    DisposableEffect(player, lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE || event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                if (!released.get()) operation.mark(DiagnosticStage.CANCEL, DiagnosticOutcome.CANCELLED, DiagnosticReason.BACKGROUND)
                release()
            }
        }
        lifecycle?.addObserver(observer)
        try {
            setup(player)
            player.setAudioAttributes(previewAudioAttributes)
            player.setOnPreparedListener { p ->
                if (!released.get() && access() && context.isArchiveScreenUsable()) {
                    duration = p.duration.coerceAtLeast(0)
                    if (duration <= 0) { fail(DiagnosticReason.IO_FAILED, DiagnosticStage.OPEN); return@setOnPreparedListener }
                    ready = true
                    operation.mark(DiagnosticStage.OPEN, DiagnosticOutcome.OK, capability = true)
                    // The user explicitly tapped Play on this entry.
                    start()
                } else if (!released.get()) fail(DiagnosticReason.REAL_CALL, DiagnosticStage.SAFETY)
            }
            player.setOnCompletionListener {
                if (!released.get()) {
                    playing = false
                    completed = true
                    muted = localMediaVolume(context) == DiagnosticVolume.MUTED
                    operation.mark(DiagnosticStage.COMPLETE, DiagnosticOutcome.OK,
                        reason = if (muted) DiagnosticReason.MUTED_VOLUME else null,
                        route = localRoute(runCatching { player.routedDevice }.getOrNull()),
                        volume = localMediaVolume(context))
                    at = 0
                    abandonFocus()
                    runCatching { player.seekTo(0) }.onFailure { fail(DiagnosticReason.IO_FAILED) }
                }
            }
            player.setOnErrorListener { _, _, _ -> fail(DiagnosticReason.IO_FAILED); true }
            player.prepareAsync()
        } catch (_: Exception) { fail(DiagnosticReason.INIT_FAILED, DiagnosticStage.OPEN) }
        onDispose { lifecycle?.removeObserver(observer); release() }
    }
    LaunchedEffect(player, playing) {
        var lastPosition = at
        var advancedAt = android.os.SystemClock.elapsedRealtime()
        var progress = false
        var route = com.darkline.phone.diagnostics.DiagnosticRoute.UNKNOWN
        var volume = DiagnosticVolume.UNKNOWN
        while (playing && !released.get()) {
            if (!access() || !context.isArchiveScreenUsable()) {
                fail(DiagnosticReason.REAL_CALL, DiagnosticStage.CANCEL)
                break
            }
            if (focus.get()?.hasLostFocus() == true) {
                fail(DiagnosticReason.AUDIO_FOCUS_LOST, DiagnosticStage.PROGRESS)
                break
            }
            val position = runCatching { player.currentPosition }.getOrElse {
                fail(DiagnosticReason.IO_FAILED, DiagnosticStage.PROGRESS)
                return@LaunchedEffect
            }
            if (position != lastPosition) {
                if (!progress && position > lastPosition)
                    operation.mark(DiagnosticStage.PROGRESS, DiagnosticOutcome.OK, capability = true)
                if (position > lastPosition) progress = true
                lastPosition = position
                advancedAt = android.os.SystemClock.elapsedRealtime()
            } else if (android.os.SystemClock.elapsedRealtime() - advancedAt > 3_000L) {
                fail(DiagnosticReason.TIMEOUT, DiagnosticStage.PROGRESS)
                break
            }
            at = position
            val nowRoute = localRoute(runCatching { player.routedDevice }.getOrNull())
            val nowVolume = localMediaVolume(context)
            if (nowRoute != route || nowVolume != volume) {
                route = nowRoute; volume = nowVolume
                muted = nowVolume == DiagnosticVolume.MUTED
                operation.mark(DiagnosticStage.ROUTE, DiagnosticOutcome.OK,
                    reason = if (muted) DiagnosticReason.MUTED_VOLUME else null, route = route, volume = volume)
            }
            delay(100)
        }
    }
    // Missing files and hung decoder setup must end in a recoverable state.
    LaunchedEffect(player, ready) {
        if (!ready && !released.get()) {
            delay(8_000)
            if (!ready && !released.get()) fail(DiagnosticReason.TIMEOUT, DiagnosticStage.OPEN)
        }
    }
    if (!ready && !released.get()) Text(t(russian, "Preparing audio…", "Подготовка аудио…"), style = MaterialTheme.typography.bodySmall)
    if (ready) {
        Slider(value = at.toFloat().coerceIn(0f, duration.coerceAtLeast(1).toFloat()),
            onValueChange = {
                if (!released.get() && access() && context.isArchiveScreenUsable()) {
                    at = it.roundToInt()
                    runCatching { player.seekTo(at) }.onFailure { fail(DiagnosticReason.IO_FAILED) }
                }
            }, valueRange = 0f..duration.coerceAtLeast(1).toFloat())
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("${timeText(at.toLong())} / ${timeText(duration.toLong())}")
            OutlinedButton(modifier = Modifier.testTag("archive_audio_control"), onClick = {
                if (released.get() || !access() || !context.isArchiveScreenUsable()) return@OutlinedButton
                if (playing) {
                    try {
                        player.pause(); playing = false; abandonFocus()
                        operation.mark(DiagnosticStage.PAUSE, DiagnosticOutcome.OK)
                    } catch (_: Exception) { fail(DiagnosticReason.IO_FAILED, DiagnosticStage.PAUSE) }
                } else start()
            }) { Text(if (playing) t(russian, "Pause", "Пауза")
                else if (completed) t(russian, "Replay", "Повторить") else t(russian, "Play", "Слушать")) }
        }
        if (muted) Text(t(russian, "Media volume is muted. Adjust volume to hear the audio.",
            "Мультимедиа без звука. Отрегулируйте громкость."), style = MaterialTheme.typography.bodySmall)
        else if (completed) Text(t(russian, "Playback complete. Confirm that it was audible.",
            "Воспроизведение завершено. Подтвердите, что звук был слышен."), style = MaterialTheme.typography.bodySmall)
    }
}

private fun timeText(milliseconds: Long): String {
    val sec = milliseconds.coerceAtLeast(0) / 1000
    return "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}"
}

@Composable
private fun SettingsLayout(title: String, onBack: () -> Unit, body: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    BackHandler(onBack = onBack)
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().background(colors.surface)
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))) {
        com.darkline.phone.ui.PrismSettingsHeader(title, onBack)
        Column(Modifier.weight(1f).fillMaxWidth()
            .background(Brush.verticalGradient(listOf(colors.surface, colors.surfaceContainerLowest.copy(alpha = .40f), colors.surface)))
            .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            body()
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun SettingsExplanation(detail: String) {
    val russian = ru()
    var expanded by rememberSaveable(detail) { mutableStateOf(false) }
    PhoneSettingsGroup {
        TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(if (expanded) t(russian, "Hide details", "Скрыть пояснение") else t(russian, "Details", "Подробнее"))
        }
        if (expanded) Text(detail, Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun PhoneSettingsGroup(body: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = .92f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .80f))) {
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
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun Info(label: String) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = .90f), shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .70f)), modifier = Modifier.fillMaxWidth()) {
        Text(label, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun <T> ChoiceRows(title: String, choices: List<Pair<T,String>>, value: T, choose: (T) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface)
        PhoneSettingsGroup {
            choices.forEachIndexed { index, (key, label) ->
                if (index > 0) SettingsRule()
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .selectable(selected = value == key, onClick = { choose(key) }, role = Role.RadioButton)
                    .padding(horizontal = 14.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.RadioButton(selected = value == key, onClick = null)
                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface)
                }
            }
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

private fun android.content.Context.isArchiveAudioUsable(): Boolean = runCatching {
    isArchiveScreenUsable() && com.darkline.phone.telecom.Session.stream.value.calls.isEmpty() &&
        getSystemService(android.media.AudioManager::class.java)?.mode == android.media.AudioManager.MODE_NORMAL
}.getOrDefault(false)
