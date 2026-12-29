// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.media

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.darkline.phone.debug.DebugContact
import com.darkline.phone.debug.DebugLabEngine
import com.darkline.phone.debug.DebugScenario
import com.darkline.phone.telecom.CallScreen
import com.darkline.phone.telecom.CallScreenBindings
import com.darkline.phone.telecom.Session
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun videoText(ru: Boolean, en: String, russian: String) = if (ru) russian else en

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun IncomingVideoSettings(onBack: () -> Unit, preferences: MediaPreferences? = null) {
    val russian = ru()
    val context = LocalContext.current
    val prefs = remember(context, preferences) { preferences ?: MediaPreferences(context) }
    val scope = rememberCoroutineScope()
    var useNumber by rememberSaveable { mutableStateOf(false) }
    var number by rememberSaveable { mutableStateOf("") }
    // null = no outstanding picker, empty = default background, otherwise normalized number.
    var pendingTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var assignments by remember { mutableStateOf<List<String>?>(null) }
    var assignmentError by remember { mutableStateOf(false) }
    var legacyCount by remember { mutableIntStateOf(0) }
    var assignmentPage by rememberSaveable { mutableIntStateOf(0) }
    var details by remember { mutableStateOf<VideoDocumentInfo?>(null) }
    var detailsLoaded by remember { mutableStateOf(false) }
    var crop by rememberSaveable { mutableStateOf(prefs.cropVideo) }
    var busy by remember { mutableStateOf(false) }
    var validationSignal by remember { mutableStateOf<CancellationSignal?>(null) }
    DisposableEffect(Unit) { onDispose { validationSignal?.cancel() } }
    var showPreview by rememberSaveable { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val targetNumber = if (useNumber) videoBackgroundNumber(number) else null
    val targetValid = !useNumber || targetNumber != null
    val selectedVideo = remember(refresh, targetNumber, useNumber) {
        if (useNumber) targetNumber?.let(prefs::videoOverride) else prefs.globalVideoUri
    }
    val selectedPhoto = remember(refresh, targetNumber, useNumber) {
        if (useNumber) targetNumber?.let(prefs::photoOverride) else prefs.globalPhotoUri
    }
    val selected = selectedPhoto ?: selectedVideo
    val defaultVideo = remember(refresh) { prefs.globalVideoUri }
    val defaultPhoto = remember(refresh) { prefs.globalPhotoUri }
    val effective = selected ?: if (useNumber && targetValid) (defaultPhoto ?: defaultVideo) else null
    val isPhoto = selectedPhoto != null || (selected == null && useNumber && targetValid && defaultPhoto != null)
    LaunchedEffect(refresh, prefs) {
        val result = withContext(Dispatchers.IO) { runCatching { (prefs.videoOverrideNumbers() + prefs.photoOverrideNumbers()).distinct().sorted() to prefs.legacyVideoAssignmentCount() } }
        result.onSuccess { (numbers, old) -> assignments = numbers; legacyCount = old; assignmentError = false }
            .onFailure { assignments = null; assignmentError = true }
    }
    val metadataSignal = remember(effective, isPhoto, refresh) { CancellationSignal() }
    DisposableEffect(metadataSignal) { onDispose { metadataSignal.cancel() } }
    LaunchedEffect(effective, isPhoto, refresh) {
        details = null; detailsLoaded = false
        val uri = effective
        if (uri != null) details = withContext(Dispatchers.IO) {
            if (isPhoto) inspectPhotoDocument(context.applicationContext, uri, metadataSignal)
            else inspectVideoDocument(context.applicationContext, uri, metadataSignal)
        }
        detailsLoaded = true
    }
    val chooseContact = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data?.takeIf { result.resultCode == Activity.RESULT_OK && it.scheme == "content" &&
            it.authority == ContactsContract.AUTHORITY }
        if (uri != null) {
            busy = true
            scope.launch {
                try {
                    val raw = withContext(Dispatchers.IO) { runCatching {
                        context.contentResolver.query(uri, arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null)
                            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                    }.getOrNull() }
                    val normalized = raw?.let(::videoBackgroundNumber)
                    if (normalized == null) message = videoText(russian, "The selected contact number is unavailable.", "Выбранный номер контакта недоступен.")
                    else { useNumber = true; number = normalized; message = null }
                } finally { busy = false }
            }
        }
    }

    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { picked ->
        val target = pendingTarget
        pendingTarget = null
        if (picked != null && target != null) {
            busy = true
            val signal = CancellationSignal()
            validationSignal = signal
            scope.launch {
                try {
                    val result = withContext(Dispatchers.IO) {
                        saveVideoSelection(context.applicationContext, prefs, picked, target.takeIf { it.isNotEmpty() }, signal)
                    }
                    message = when (result) {
                        VideoSelectionResult.SAVED -> {
                            refresh++
                            videoText(russian, "Video saved. Open the preview to test it.", "Видео сохранено. Откройте предпросмотр, чтобы проверить его.")
                        }
                        VideoSelectionResult.UNSUPPORTED -> videoText(russian,
                            "This file is unavailable or does not contain supported video. The previous background was kept.",
                            "Файл недоступен или не содержит поддерживаемого видео. Предыдущая заставка сохранена.")
                        VideoSelectionResult.ACCESS_FAILED -> videoText(russian,
                            "Android could not retain read access or save the selection.", "Android не смог сохранить доступ на чтение или выбранный файл.")
                        VideoSelectionResult.INVALID_TARGET -> videoText(russian, "Enter a valid phone number.", "Введите действительный номер телефона.")
                    }
                } finally {
                    if (validationSignal === signal) validationSignal = null
                    busy = false
                }
            }
        }
    }

    val choosePhoto = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { picked ->
        val target = pendingTarget
        pendingTarget = null
        if (picked != null && target != null) {
            busy = true
            val signal = CancellationSignal()
            validationSignal = signal
            scope.launch {
                try {
                    val result = withContext(Dispatchers.IO) {
                        savePhotoSelection(context.applicationContext, prefs, picked, target.takeIf { it.isNotEmpty() }, signal)
                    }
                    message = when (result) {
                        VideoSelectionResult.SAVED -> {
                            refresh++
                            videoText(russian, "Photo saved. Open the preview.", "Фото сохранено. Откройте предпросмотр.")
                        }
                        VideoSelectionResult.UNSUPPORTED -> videoText(russian, "Unsupported or unavailable photo. Previous background kept.", "Фото не поддерживается или недоступно. Предыдущий фон сохранён.")
                        VideoSelectionResult.ACCESS_FAILED -> videoText(russian, "Android could not retain document access.", "Android не смог сохранить доступ к документу.")
                        VideoSelectionResult.INVALID_TARGET -> videoText(russian, "Enter a valid phone number.", "Введите действительный номер телефона.")
                    }
                } finally {
                    if (validationSignal === signal) validationSignal = null
                    busy = false
                }
            }
        }
    }

    BackHandler(enabled = !showPreview, onBack = onBack)
    Scaffold(topBar = {
        TopAppBar(title = { Text(videoText(russian, "Call photo & video", "Фото и видео вызова")) },
            navigationIcon = { TextButton(onClick = onBack) { Text(videoText(russian, "Back", "Назад")) } })
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(videoText(russian, "Your call background", "Ваш фон вызова"),
                style = MaterialTheme.typography.headlineMedium)
            Text(videoText(russian,
                "Choose a local photo or video for everyone or for one contact, then preview the real call layout without making a call.",
                "Выберите локальное фото или видео для всех либо для одного контакта и проверьте экран вызова без настоящего звонка."),
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer,
                shape = MaterialTheme.shapes.large) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(videoText(russian, "Only for a specific number", "Только для определённого номера"),
                            Modifier.weight(1f).padding(end = 12.dp))
                        Switch(checked = useNumber, enabled = !busy, onCheckedChange = {
                            useNumber = it; message = null
                        })
                    }
                    if (useNumber) {
                        OutlinedTextField(value = number, onValueChange = {
                            if (!busy && it.length <= 160) { number = it; message = null }
                        }, label = { Text(videoText(russian, "Phone number", "Номер телефона")) },
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Phone),
                            singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth(),
                            isError = number.isNotBlank() && !targetValid)
                        OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
                            try { chooseContact.launch(Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)) }
                            catch (_: Exception) { message = videoText(russian, "No supported contact picker; enter a number manually.", "Выбор контакта недоступен; введите номер вручную.") }
                        }) { Text(videoText(russian, "Choose a contact number", "Выбрать номер контакта")) }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(videoText(russian, "Fill screen", "На весь экран"))
                            Text(videoText(russian, "Crop edges when enabled; fit the photo or video without cropping when disabled.",
                                "Включено: обрезка краёв. Выключено: фото или видео целиком."),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = crop, enabled = !busy, onCheckedChange = { crop = it; prefs.cropVideo = it })
                    }
                }
            }

            Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = MaterialTheme.shapes.large) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(videoText(russian, "Background source", "Источник фона"), style = MaterialTheme.typography.titleLarge)
                    Text(when {
                        !targetValid -> videoText(russian, "Enter a valid phone number.", "Введите действительный номер телефона.")
                        selected != null -> if (isPhoto) videoText(russian, "Photo selected", "Фото выбрано") else videoText(russian, "Video selected", "Видео выбрано")
                        effective != null -> videoText(russian, "Using the default background", "Используется общая заставка")
                        else -> videoText(russian, "No media selected", "Фото или видео не выбрано")
                    }, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (effective != null && !detailsLoaded) Text(videoText(russian, "Checking media metadata…", "Проверка метаданных…"),
                        style = MaterialTheme.typography.bodySmall)
                    details?.let { info ->
                        Text("${info.width} × ${info.height}" + (info.durationMs?.let { ms ->
                            " · " + String.format(java.util.Locale.ROOT, "%.1f", ms / 1000.0) + videoText(russian, " s", " с")
                        } ?: ""), style = MaterialTheme.typography.labelLarge)
                    }
                    if (effective != null && detailsLoaded && details == null)
                        Text(videoText(russian, "The selected media is unavailable; the ordinary call background will be used.",
                            "Файл недоступен; будет использован обычный фон вызова."), color = MaterialTheme.colorScheme.error)
                    OutlinedButton(enabled = targetValid && !busy, modifier = Modifier.fillMaxWidth(), onClick = {
                        pendingTarget = if (useNumber) requireNotNull(targetNumber) else ""
                        try { choosePhoto.launch(arrayOf("image/*")) }
                        catch (_: Exception) { pendingTarget = null; message = videoText(russian, "No document picker is available.", "Выбор файла недоступен.") }
                    }) { Text(videoText(russian, "Choose a photo", "Выбрать фото")) }
                    OutlinedButton(enabled = targetValid && !busy, modifier = Modifier.fillMaxWidth(), onClick = {
                        pendingTarget = if (useNumber) requireNotNull(targetNumber) else ""
                        try { choose.launch(arrayOf("video/*")) }
                        catch (_: Exception) {
                            pendingTarget = null
                            message = videoText(russian, "No document picker is available.", "Выбор файла недоступен.")
                        }
                    }) { Text(videoText(russian, "Choose a video", "Выбрать видео")) }
                    Button(enabled = targetValid && !busy, modifier = Modifier.fillMaxWidth().testTag("video-settings-preview"),
                        onClick = { showPreview = true }) {
                        Text(videoText(russian, "Preview incoming call", "Предпросмотр вызова"))
                    }
                    if (selected != null) TextButton(enabled = !busy, modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            val target = if (useNumber) targetNumber else null
                            busy = true
                            scope.launch {
                                try {
                                    val removed = withContext(Dispatchers.IO) { runCatching {
                                        if (isPhoto) {
                                            if (target != null) prefs.setPhotoOverride(target, null) else prefs.globalPhotoUri = null
                                        } else if (target != null) prefs.setVideoOverride(target, null) else prefs.globalVideoUri = null
                                    }.isSuccess }
                                    if (removed) refresh++
                                    message = if (removed) videoText(russian, "Selection removed.", "Заставка убрана.")
                                        else videoText(russian, "Could not remove the selection.", "Не удалось убрать заставку.")
                                } finally { busy = false }
                            }
                        }) { Text(if (isPhoto) videoText(russian, "Remove photo", "Снять фото") else videoText(russian, "Remove video", "Снять видео")) }
                }
            }
            Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = MaterialTheme.shapes.large) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(videoText(russian, "Assignments by number", "Назначения по номерам"), style = MaterialTheme.typography.titleLarge)
                    if (assignmentError) Text(videoText(russian, "Could not read protected assignment list.",
                        "Не удалось прочитать защищённый список назначений."), color = MaterialTheme.colorScheme.error)
                    else assignments?.let { numbers ->
                        if (numbers.isEmpty()) Text(videoText(russian, "No indexed number-specific backgrounds.", "Нет назначений по номерам в списке."))
                        val last = (numbers.size - 1).coerceAtLeast(0) / 15
                        val page = assignmentPage.coerceIn(0, last)
                        numbers.drop(page * 15).take(15).forEach { assigned ->
                            TextButton(onClick = { useNumber = true; number = assigned; message = null },
                                enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                                Text(assigned)
                            }
                        }
                        if (last > 0) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            TextButton(enabled = page > 0, onClick = { assignmentPage = page - 1 }) {
                                Text(videoText(russian, "Previous", "Назад"))
                            }
                            Text("${page + 1} / ${last + 1}")
                            TextButton(enabled = page < last, onClick = { assignmentPage = page + 1 }) {
                                Text(videoText(russian, "Next", "Дальше"))
                            }
                        }
                    }
                    if (legacyCount > 0) Text(videoText(russian,
                        "Earlier protected assignments still work. Enter their exact number to view or update; the old version did not preserve a discoverable number list.",
                        "Старые защищённые назначения продолжают работать. Введите точный номер для просмотра или изменения: прежняя версия не сохраняла список номеров."),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            if (busy) Text(videoText(russian, "Checking the selected file…", "Проверка выбранного файла…"),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            message?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Text(videoText(russian,
                "Preview is silent and never places a call. The system ringtone is unchanged. Video is skipped in battery saver; unavailable media falls back to the ordinary screen.",
                "Предпросмотр без звука, звонок не совершается. Системная мелодия не меняется. Видео пропускается в режиме экономии; недоступный файл заменяется обычным экраном."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (showPreview) IncomingBackdropPreviewDialog(effective, crop, isPhoto) { showPreview = false }
}

/** Full-screen local simulation with the production call renderer and fake local bindings only. */
@Composable
internal fun IncomingVideoPreviewDialog(uri: Uri?, crop: Boolean, onClose: () -> Unit) =
    IncomingBackdropPreviewDialog(uri, crop, false, onClose)

@Composable
internal fun IncomingBackdropPreviewDialog(uri: Uri?, crop: Boolean, photo: Boolean, onClose: () -> Unit) {
    val russian = ru()
    var result by rememberSaveable { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var playback by remember(uri, photo, attempt) { mutableStateOf(VideoPreviewState.LOADING) }
    var silenced by remember { mutableStateOf(false) }
    val realCall by remember { Session.stream.map { it.calls.isNotEmpty() }.distinctUntilChanged() }.collectAsState(false)
    LaunchedEffect(realCall) { if (realCall) onClose() }
    if (realCall) return
    val fixture = remember(attempt, russian) {
        DebugLabEngine.start(DebugScenario.INCOMING,
            DebugContact(name = videoText(russian, "Test caller", "Тестовый абонент"), number = "+1 202 555 0100",
                company = "", label = "", country = "", initials = ""),
            System.currentTimeMillis(), emptyList(), SystemClock.elapsedRealtime()).snapshot
    }
    Dialog(onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
            securePolicy = SecureFlagPolicy.SecureOn)) {
        if (result == null) {
            val bindings = CallScreenBindings(
                action = { _, action ->
                    when (action) {
                        "answer" -> result = "answered"
                        "reject", "end" -> result = "declined"
                        "quiet" -> silenced = true
                    }
                },
                digit = { _, _ -> }, route = { _ -> }, addCall = {},
                callerCard = { _ -> }, carrierVideo = { _ -> }, chooseLine = { _ -> },
                incomingBackdrop = { _ ->
                    Box(Modifier.fillMaxSize().background(
                        Brush.verticalGradient(listOf(Color(0xFF101B2A), Color(0xFF2C2841), Color(0xFF0C1420))))) {
                        if (uri != null && playback != VideoPreviewState.FAILED) {
                            key(attempt, photo) {
                                if (photo) PhotoDocumentImage(uri, crop, Modifier.fillMaxSize()) { playback = it }
                                else SilentVideo(uri, crop, Modifier.fillMaxSize()) { playback = it }
                            }
                        }
                    }
                },
            )
            Surface(Modifier.fillMaxSize()) {
                CallScreen(fixture, false, false, {}, bindings, banner = {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(videoText(russian, "TEST · NO REAL CALL", "ТЕСТ · БЕЗ ЗВОНКА"),
                                Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                            TextButton(onClick = onClose, modifier = Modifier.testTag("video-preview-close")) {
                                Text(videoText(russian, "Close", "Закрыть"))
                            }
                        }
                        if (uri == null) Text(if (photo) videoText(russian, "No photo selected", "Фото не выбрано") else videoText(russian, "No video selected", "Видео не выбрано"),
                            Modifier.testTag("video-preview-no-video"), style = MaterialTheme.typography.bodySmall)
                        else when (playback) {
                            VideoPreviewState.LOADING -> Text(if (photo) videoText(russian, "Loading photo…", "Загрузка фото…") else videoText(russian, "Loading video…", "Загрузка видео…"),
                                Modifier.testTag("video-preview-loading"), style = MaterialTheme.typography.bodySmall)
                            VideoPreviewState.READY -> Text(if (photo) videoText(russian, "Photo preview", "Предпросмотр фото") else videoText(russian, "Video playing · muted", "Видео воспроизводится · без звука"),
                                Modifier.testTag("video-preview-ready"), style = MaterialTheme.typography.bodySmall)
                            VideoPreviewState.FAILED -> {
                                Text(if (photo) videoText(russian, "Photo unavailable. Ordinary background shown.", "Фото недоступно. Показан обычный фон.") else videoText(russian, "Video unavailable. Ordinary background shown.",
                                    "Видео недоступно. Показан обычный фон."), Modifier.testTag("video-preview-failed"),
                                    style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = { attempt++ }) { Text(videoText(russian, "Try again", "Повторить")) }
                            }
                        }
                        if (silenced) Text(videoText(russian, "Silenced (simulation)", "Тишина (имитация)"),
                            style = MaterialTheme.typography.bodySmall)
                    }
                })
            }
        } else {
            Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).safeDrawingPadding().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text(videoText(russian, "TEST · NO REAL CALL", "ТЕСТ · БЕЗ ЗВОНКА"),
                    style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(16.dp))
                Text(if (result == "answered") videoText(russian, "Simulated answer. No call was made.",
                    "Имитация ответа. Звонок не совершён.") else videoText(russian, "Simulated rejection. No call was made.",
                    "Имитация отклонения. Звонок не совершён."), Modifier.testTag("video-preview-result"),
                    style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                Spacer(Modifier.height(16.dp))
                Button(onClick = { result = null; silenced = false; attempt++ }, modifier = Modifier.fillMaxWidth()) {
                    Text(videoText(russian, "Replay preview", "Повторить предпросмотр"))
                }
                TextButton(onClick = onClose, modifier = Modifier.testTag("video-preview-close")) {
                    Text(videoText(russian, "Close", "Закрыть"))
                }
            }
        }
    }
}
