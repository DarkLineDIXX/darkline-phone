// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.media

import android.net.Uri
import android.os.CancellationSignal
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
    var crop by rememberSaveable { mutableStateOf(prefs.cropVideo) }
    var busy by remember { mutableStateOf(false) }
    var validationSignal by remember { mutableStateOf<CancellationSignal?>(null) }
    DisposableEffect(Unit) { onDispose { validationSignal?.cancel() } }
    var showPreview by rememberSaveable { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val targetNumber = if (useNumber) videoBackgroundNumber(number) else null
    val targetValid = !useNumber || targetNumber != null
    val selected = remember(refresh, targetNumber, useNumber) {
        if (useNumber) targetNumber?.let(prefs::videoOverride) else prefs.globalVideoUri
    }
    val defaultVideo = remember(refresh) { prefs.globalVideoUri }
    val effective = selected ?: if (useNumber && targetValid) defaultVideo else null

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

    BackHandler(enabled = !showPreview, onBack = onBack)
    Scaffold(topBar = {
        TopAppBar(title = { Text(videoText(russian, "Incoming video", "Видеозаставка")) },
            navigationIcon = { TextButton(onClick = onBack) { Text(videoText(russian, "Back", "Назад")) } })
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(videoText(russian, "Your call background", "Ваш фон вызова"),
                style = MaterialTheme.typography.headlineMedium)
            Text(videoText(russian,
                "Choose a local video, then see it on a full-screen simulated incoming call.",
                "Выберите локальное видео и проверьте его на полноэкранной имитации входящего звонка."),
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
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(videoText(russian, "Fill screen", "На весь экран"))
                            Text(videoText(russian, "Crop edges when enabled; fit without cropping when disabled.",
                                "Включено: обрезка краёв. Выключено: видео целиком."),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = crop, enabled = !busy, onCheckedChange = { crop = it; prefs.cropVideo = it })
                    }
                }
            }

            Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = MaterialTheme.shapes.large) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(videoText(russian, "Video source", "Источник видео"), style = MaterialTheme.typography.titleLarge)
                    Text(when {
                        !targetValid -> videoText(russian, "Enter a valid phone number.", "Введите действительный номер телефона.")
                        selected != null -> videoText(russian, "Video selected", "Видео выбрано")
                        effective != null -> videoText(russian, "Using the default background", "Используется общая заставка")
                        else -> videoText(russian, "No video selected", "Видео не выбрано")
                    }, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                            message = if (runCatching {
                                    if (useNumber) prefs.setVideoOverride(requireNotNull(targetNumber), null)
                                    else prefs.globalVideoUri = null
                                }.isSuccess) {
                                refresh++
                                videoText(russian, "Selection removed.", "Заставка убрана.")
                            } else videoText(russian, "Could not remove the selection.", "Не удалось убрать заставку.")
                        }) { Text(videoText(russian, "Remove video", "Снять видео")) }
                }
            }
            if (busy) Text(videoText(russian, "Checking the selected file…", "Проверка выбранного файла…"),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            message?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Text(videoText(russian,
                "Preview is silent and never places a call. Real incoming calls skip video when battery saver is on; deleted or unsupported videos fall back to the ordinary screen.",
                "Предпросмотр без звука и не совершает звонков. При реальном вызове видео не воспроизводится в режиме экономии; удалённый или неподдерживаемый файл заменяется обычным экраном."),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (showPreview) IncomingVideoPreviewDialog(effective, crop) { showPreview = false }
}

/** Full-screen local simulation. Its buttons mutate only the preview, with no call or camera actions. */
@Composable
internal fun IncomingVideoPreviewDialog(uri: Uri?, crop: Boolean, onClose: () -> Unit) {
    val russian = ru()
    var result by rememberSaveable { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var playback by remember(uri, attempt) { mutableStateOf(VideoPreviewState.LOADING) }
    val white = Color(0xFFF9FAFC)
    Dialog(onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        BoxWithConstraints(Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(Color(0xFF101B2A), Color(0xFF2C2841), Color(0xFF0C1420))))) {
            val bodyHeight = (maxHeight - 72.dp).coerceAtLeast(0.dp)
            if (uri != null && result == null && playback != VideoPreviewState.FAILED) {
                key(attempt) { SilentVideo(uri, crop, Modifier.fillMaxSize()) { playback = it } }
            }
            Box(Modifier.fillMaxSize().background(
                Brush.verticalGradient(listOf(Color(0xAA000000), Color(0x18000000), Color(0xCB000000)))))
            Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState())
                .heightIn(min = bodyHeight).padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween) {
                Column(horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(videoText(russian, "CALL PREVIEW · NO REAL CALL", "ПРЕДПРОСМОТР · БЕЗ ЗВОНКА"),
                            Modifier.weight(1f), color = white, style = MaterialTheme.typography.labelMedium)
                        TextButton(onClick = onClose, colors = ButtonDefaults.textButtonColors(contentColor = white),
                            modifier = Modifier.testTag("video-preview-close")) {
                            Text(videoText(russian, "Close", "Закрыть"))
                        }
                    }
                    if (uri == null) Text(videoText(russian, "No video selected", "Видео не выбрано"),
                        Modifier.testTag("video-preview-no-video"), color = white, textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodySmall)
                    else if (result == null) when (playback) {
                        VideoPreviewState.LOADING -> Text(videoText(russian, "Loading video…", "Загрузка видео…"),
                            Modifier.testTag("video-preview-loading"), color = white)
                        VideoPreviewState.READY -> Text(videoText(russian, "Video playing · muted", "Видео воспроизводится · без звука"),
                            Modifier.testTag("video-preview-ready"), color = white)
                        VideoPreviewState.FAILED -> {
                            Text(videoText(russian, "Video unavailable. Ordinary background shown.",
                                "Видео недоступно. Показан обычный фон."), Modifier.testTag("video-preview-failed"),
                                color = white, textAlign = TextAlign.Center)
                            TextButton(onClick = { attempt++ },
                                colors = ButtonDefaults.textButtonColors(contentColor = white)) {
                                Text(videoText(russian, "Try again", "Повторить"))
                            }
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Surface(Modifier.size(88.dp), shape = CircleShape, color = Color(0xDD222B40)) {
                        Box(contentAlignment = Alignment.Center) {
                            Text("D", color = white, style = MaterialTheme.typography.displaySmall,
                                fontWeight = FontWeight.Medium)
                        }
                    }
                    Surface(shape = MaterialTheme.shapes.large, color = Color(0xB0151720)) {
                        Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(videoText(russian, "Incoming call", "Входящий звонок"), color = white.copy(alpha = .8f),
                                style = MaterialTheme.typography.labelLarge)
                            Text(videoText(russian, "Test caller", "Тестовый абонент"), color = white,
                                style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                            Text(videoText(russian, "Simulated number", "Вымышленный номер"),
                                color = white.copy(alpha = .85f), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (result == null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Button(onClick = { result = "declined" }, modifier = Modifier.weight(1f).heightIn(min = 56.dp)
                            .testTag("video-preview-decline"),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFAC2932), contentColor = Color.White)) {
                            Text(videoText(russian, "Decline", "Отклонить"), textAlign = TextAlign.Center)
                        }
                        Button(onClick = { result = "answered" }, modifier = Modifier.weight(1f).heightIn(min = 56.dp)
                            .testTag("video-preview-answer"),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF197748), contentColor = Color.White)) {
                            Text(videoText(russian, "Answer", "Ответить"), textAlign = TextAlign.Center)
                        }
                    } else {
                        Text(if (result == "answered") videoText(russian, "Simulated answer. No call was made.",
                            "Имитация ответа. Звонок не совершён.") else videoText(russian,
                            "Simulated rejection. No call was made.", "Имитация отклонения. Звонок не совершён."),
                            Modifier.testTag("video-preview-result"), color = white, textAlign = TextAlign.Center)
                        Button(onClick = { result = null; attempt++ }, modifier = Modifier.fillMaxWidth()) {
                            Text(videoText(russian, "Replay preview", "Повторить предпросмотр"))
                        }
                    }
                    Text(videoText(russian, "Only a visual preview", "Только визуальный предпросмотр"),
                        color = white.copy(alpha = .8f), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
