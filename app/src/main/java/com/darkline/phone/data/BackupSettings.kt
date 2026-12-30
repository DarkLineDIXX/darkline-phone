// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.data

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.PowerManager
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import com.darkline.phone.screening.ScreeningStore
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.darkline.phone.media.RecordingArchive
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface BackupTransfer {
    val audio: Boolean
    data class Export(val uri: Uri, val password: CharArray, override val audio: Boolean, val shortcuts: Boolean) : BackupTransfer
    data class Restore(val preview: PhoneBackup.Preview, override val audio: Boolean, val options: PhoneBackup.RestoreOptions) : BackupTransfer
}

@Composable
fun BackupSettings(onBack: () -> Unit) {
    val visibleContext = LocalContext.current
    val context = visibleContext.applicationContext
    val activity = remember(visibleContext) { visibleContext.backupActivity() }
    val lifecycle = (activity as? LifecycleOwner)?.lifecycle
    val keyguard = remember(context) { context.getSystemService(KeyguardManager::class.java) }
    val power = remember(context) { context.getSystemService(PowerManager::class.java) }
    val ru = LocalConfiguration.current.locales[0].language == "ru"
    fun tr(russian: String, english: String) = if (ru) russian else english
    val scope = rememberCoroutineScope()
    var notice by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf(false) }
    var retryRecovery by remember { mutableStateOf(0) }
    var exporting by remember { mutableStateOf(false) }
    var includeRecordings by remember { mutableStateOf(false) }
    var restoreRecordings by remember { mutableStateOf(false) }
    var includeShortcuts by remember { mutableStateOf(false) }
    var restoreShortcuts by remember { mutableStateOf(false) }
    var ruleMode by remember { mutableStateOf(ScreeningStore.RestoreMode.MERGE_DORMANT) }
    var replaceAcknowledged by remember { mutableStateOf(false) }
    var importFile by remember { mutableStateOf<Uri?>(null) }
    var preview by remember { mutableStateOf<PhoneBackup.Preview?>(null) }
    var password by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<BackupTransfer?>(null) }
    var credentialResult by remember { mutableStateOf(false) }
    var foreground by remember { mutableStateOf(lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true) }
    val foregroundFlag = remember { AtomicBoolean(foreground) }
    val exportSecret = remember { arrayOfNulls<CharArray>(1) }
    val exportAudio = remember { AtomicBoolean(false) }
    val exportSpeed = remember { AtomicBoolean(false) }

    fun cancelPending() {
        (pending as? BackupTransfer.Export)?.password?.fill('\u0000')
        pending = null
        credentialResult = false
        busy = false
    }

    fun discardPreview() {
        preview?.close()
        preview = null
        restoreRecordings = false
        restoreShortcuts = false
        ruleMode = ScreeningStore.RestoreMode.MERGE_DORMANT
        replaceAcknowledged = false
    }

    DisposableEffect(activity, lifecycle) {
        val window = activity?.window
        val wasSecure = window?.attributes?.flags?.and(WindowManager.LayoutParams.FLAG_SECURE) != 0
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> {
                    foregroundFlag.set(false)
                    foreground = false
                    if (credentialResult && pending?.audio == true) {
                        cancelPending()
                        notice = tr("Подтверждение истекло. Начните заново.", "Authorization expired. Start again.")
                    }
                }
                Lifecycle.Event.ON_RESUME -> { foregroundFlag.set(true); foreground = true }
                else -> Unit
            }
        }
        lifecycle?.addObserver(observer)
        onDispose {
            lifecycle?.removeObserver(observer)
            foregroundFlag.set(false)
            exportSecret[0]?.fill('\u0000')
            exportSecret[0] = null
            (pending as? BackupTransfer.Export)?.password?.fill('\u0000')
            preview?.close()
            if (!wasSecure) window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    fun error(e: Exception): String = if (PortableBackupRecovery.hasPending(context)) tr(
        "Восстановление не завершено. Перезапустите приложение или повторите восстановление предыдущего состояния.",
        "An interrupted restore must be recovered. Restart the app or retry recovery.",
    ) else when ((e as? BackupCipher.InvalidBackup)?.kind) {
        BackupCipher.InvalidBackup.Kind.INTEGRITY -> tr(
            "Неверный пароль или файл повреждён.", "Incorrect password or damaged file.",
        )
        BackupCipher.InvalidBackup.Kind.VERSION -> tr(
            "Эта версия резервной копии пока не поддерживается.", "This backup version is not supported.",
        )
        else -> tr(
            "Не удалось обработать копию. Проверьте файл, свободное место, лимит 512 МБ и доступ к архиву.",
            "The backup could not be processed. Check the file, storage, 512 MB limit and archive access.",
        )
    }

    LaunchedEffect(retryRecovery) {
        ready = false
        busy = true
        try {
            ready = withContext(Dispatchers.IO) { PhoneBackup.reconcileInterruptedRestore(context) }
            if (!ready) notice = tr("Не удалось завершить восстановление прежнего состояния. Повторите попытку.",
                "Could not recover the previous state. Retry recovery.")
        } finally { busy = false }
    }

    val auth = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && pending?.audio == true) {
            credentialResult = true
        } else if (pending?.audio == true) {
            cancelPending()
            notice = tr("Операция с архивом отменена.", "Archive operation canceled.")
        }
    }

    fun queue(request: BackupTransfer) {
        pending = request
        busy = true
        if (!request.audio) {
            credentialResult = true
            return
        }
        credentialResult = false
        @Suppress("DEPRECATION")
        val intent = if (keyguard?.isDeviceSecure == true && activity != null)
            keyguard.createConfirmDeviceCredentialIntent(
                tr("Защищённый архив", "Protected archive"),
                tr("Подтвердите PIN или пароль устройства для передачи записей.",
                    "Confirm your device PIN or password to transfer recordings."),
            ) else null
        if (intent == null) {
            cancelPending()
            notice = tr("Для переноса записей настройте блокировку устройства.", "Set up a device screen lock to transfer recordings.")
        } else {
            try { auth.launch(intent) }
            catch (_: Exception) {
                cancelPending()
                notice = tr("Не удалось подтвердить доступ к архиву.", "Unable to confirm archive access.")
            }
        }
    }

    LaunchedEffect(pending, credentialResult, foreground) {
        val request = pending ?: return@LaunchedEffect
        if (!credentialResult || !foreground) return@LaunchedEffect
        // Open the foreground-gated session only after the verified credential result and ON_RESUME.
        val archive = if (request.audio) try {
            RecordingArchive(context).beginPortableSession(
                activity ?: throw IllegalStateException("No activity"), deviceCredentialConfirmed = true,
            )
        } catch (e: Exception) {
            cancelPending()
            notice = error(e)
            return@LaunchedEffect
        } else null

        // Move ownership from the pending state into the worker before the effect restarts.
        pending = null
        credentialResult = false
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val job = coroutineContext
                    val requireTransferActive = {
                        job.ensureActive()
                        if (request.audio) {
                            check(foregroundFlag.get() && keyguard?.isDeviceSecure == true &&
                                !keyguard.isDeviceLocked && !keyguard.isKeyguardLocked &&
                                power?.isInteractive == true) { "Archive authorization expired" }
                        }
                    }
                    when (request) {
                        is BackupTransfer.Export -> {
                            PhoneBackup.exportWithOptions(context, request.uri, request.password, archive, request.shortcuts, requireTransferActive)
                            null
                        }
                        is BackupTransfer.Restore -> PhoneBackup.restoreWithOptions(context, request.preview, archive, request.options, requireTransferActive)
                    }
                }
                if (request is BackupTransfer.Restore) {
                    discardPreview()
                    notice = tr(
                        "Копия восстановлена. Добавлено записей: ${result?.imported ?: 0}; уже существовали: ${result?.duplicates ?: 0}.",
                        "Backup restored. Recordings added: ${result?.imported ?: 0}; already present: ${result?.duplicates ?: 0}.",
                    )
                    if (PortableBackupRecovery.hasPending(context)) {
                        ready = false
                        notice += tr(" Повторите восстановление после сбоя для завершения очистки журнала.",
                            " Retry recovery to finish clearing the restore journal.")
                    }
                } else notice = tr("Зашифрованная копия сохранена.", "Encrypted backup saved.")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                notice = error(e)
                if (PortableBackupRecovery.hasPending(context)) ready = false
            }
            finally {
                archive?.close()
                (request as? BackupTransfer.Export)?.password?.fill('\u0000')
                busy = false
            }
        }
    }

    val createFile = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val secret = exportSecret[0]
        exportSecret[0] = null
        if (secret == null) {
            busy = false
        } else if (uri == null) {
            secret.fill('\u0000')
            busy = false
        } else queue(BackupTransfer.Export(uri, secret, exportAudio.getAndSet(false), exportSpeed.getAndSet(false)))
    }
    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        importFile = uri
        password = ""
        repeat = ""
        discardPreview()
        notice = ""
    }

    val deviceSecure = foreground && keyguard?.isDeviceSecure == true
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        com.darkline.phone.ui.PrismSettingsHeader(tr("Резервная копия", "Backup"), onBack = onBack, enabled = !busy)
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
        Text(tr(
            "Локальная зашифрованная копия правил, меток и настроек. Записи можно добавить отдельно. " +
                "История, контакты, избранное, SIM-привязки, визитка, данные старых SIP-аккаунтов, выбранные видео/приветствия и разрешения доступа к файлам не переносятся. Автоответ и автозапись больше недоступны; старые настройки не активируют их. Очистка архива и его блокировка не меняются.",
            "Local encrypted backup of rules, labels and preferences. Recordings are optional. " +
                "Call history, contacts, favorites, SIM routing, business card, legacy SIP account data, selected videos/greetings and file access grants are not transferred. Automatic answering and recording are no longer available; legacy settings cannot enable them. Archive retention and lock are unchanged.",
        ))
        if (!ready && !busy) {
            OutlinedButton(onClick = { notice = ""; retryRecovery++ }) {
                Text(tr("Повторить восстановление после сбоя", "Retry recovery"))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(enabled = !busy && ready, onClick = {
                exporting = true; importFile = null; discardPreview()
                password = ""; repeat = ""; includeRecordings = false; includeShortcuts = false; notice = ""
            }) { Text(tr("Создать", "Create")) }
            OutlinedButton(enabled = !busy && ready, onClick = {
                exporting = false; importFile = null; discardPreview()
                password = ""; repeat = ""; notice = ""
                openFile.launch(arrayOf("*/*"))
            }) { Text(tr("Открыть копию", "Open backup")) }
        }
        if (exporting || importFile != null) {
            Text(if (exporting) tr(
                "Придумайте длинный пароль. Без него восстановить данные нельзя.",
                "Choose a long password. It cannot be recovered.",
            ) else tr("Введите пароль резервной копии.", "Enter the backup password."))
            OutlinedTextField(
                value = password, onValueChange = { if (it.length <= 256) password = it },
                label = { Text(tr("Пароль", "Password")) }, enabled = !busy,
                singleLine = true, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            if (exporting) {
                OutlinedTextField(
                    value = repeat, onValueChange = { if (it.length <= 256) repeat = it },
                    label = { Text(tr("Повторите пароль", "Confirm password")) },
                    enabled = !busy, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = includeRecordings, enabled = !busy && deviceSecure,
                        onCheckedChange = { includeRecordings = it })
                    Text(tr("Добавить записи и сообщения автоответчика (до 512 МБ)", "Include recordings and answering messages (up to 512 MB)"))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = includeShortcuts, enabled = !busy, onCheckedChange = { includeShortcuts = it })
                    Text(tr("Добавить номера быстрого набора (слоты 2–9)", "Include speed dial numbers (slots 2–9)"))
                }
                Text(tr(
                    "Перенос записей требует блокировки экрана и подтверждения PIN/паролем.",
                    "Recording transfer requires a secure screen lock and device credential confirmation.",
                ))
                Button(enabled = !busy && ready && password.length >= 10 && password == repeat && (!includeRecordings || deviceSecure), onClick = {
                    exportSecret[0] = password.toCharArray()
                    exportAudio.set(includeRecordings)
                    exportSpeed.set(includeShortcuts)
                    password = ""; repeat = ""; exporting = false; busy = true
                    createFile.launch("DarkLinePhone.dlpb")
                }) { Text(tr("Выбрать файл для сохранения", "Choose where to save")) }
            } else {
                Button(enabled = !busy && ready && password.isNotEmpty(), onClick = {
                    val uri = importFile ?: return@Button
                    val secret = password.toCharArray()
                    password = ""; busy = true; notice = ""
                    scope.launch {
                        // Own the closeable returned in IO even during prompt cancellation when
                        // withContext would otherwise discard the staged encrypted file and key.
                        val handoff = AtomicReference<PhoneBackup.Preview?>(null)
                        try {
                            discardPreview()
                            val verified = withContext(Dispatchers.IO) {
                                val job = coroutineContext
                                PhoneBackup.preview(context, uri, secret) { job.ensureActive() }.also(handoff::set)
                            }
                            preview = verified
                            handoff.set(null)
                            importFile = null
                            restoreRecordings = false
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { notice = error(e) }
                        finally { handoff.getAndSet(null)?.close(); secret.fill('\u0000'); busy = false }
                    }
                }) { Text(tr("Посмотреть содержимое", "Preview contents")) }
            }
        }
        preview?.let { details ->
            Text(tr("Предпросмотр восстановления", "Restore preview"), style = MaterialTheme.typography.titleMedium)
            val audioMiB = (details.recordingBytes + 1_048_575) / 1_048_576
            Text(tr(
                "В файле: настроек — ${details.settingsCount}, правил — ${details.ruleCount}, меток — ${details.labelCount}, записей — ${details.recordingCount} ($audioMiB МБ). " +
                    "Указанные параметры будут заменены. Списки номеров будут объединены. Выберите режим импорта правил ниже. Журнал звонков и журнал решений не изменятся.",
                "In the file: ${details.settingsCount} preferences, ${details.ruleCount} rules, ${details.labelCount} labels and ${details.recordingCount} recordings ($audioMiB MB). " +
                    "These preferences will be replaced. Number lists are merged. Choose rule import mode below. Call history and decision audit remain unchanged.",
            ))
            details.screeningDiff?.let { diff ->
                Text(tr(
                    "Новых правил: ${diff.newRules}; совпадающих ID: ${diff.matchingRuleIds} (отличаются ${diff.changedRuleIds}); новых меток: ${diff.newLabels}.",
                    "New rules: ${diff.newRules}; matching IDs: ${diff.matchingRuleIds} (${diff.changedRuleIds} changed); new labels: ${diff.newLabels}.",
                ))
                if (!diff.mergeFits) Text(tr("Объединение превысит предел. Выберите другой режим.", "Merge exceeds the storage limit. Choose another mode."))
            }
            ScreeningStore.RestoreMode.entries.forEach { mode ->
                val title = when (mode) {
                    ScreeningStore.RestoreMode.KEEP_CURRENT -> tr("Оставить свои правила и метки", "Keep current rules and labels")
                    ScreeningStore.RestoreMode.MERGE_DORMANT -> tr("Добавить новые выключенными; совпадения оставить", "Add new rules disabled; preserve matching entries")
                    ScreeningStore.RestoreMode.REPLACE_DORMANT -> tr("Заменить правила и метки; все правила выключить", "Replace rules and labels; disable all imported rules")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = ruleMode == mode, enabled = !busy, onClick = {
                        ruleMode = mode; replaceAcknowledged = false
                    })
                    Text(title)
                }
            }
            if (ruleMode == ScreeningStore.RestoreMode.REPLACE_DORMANT) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = replaceAcknowledged, enabled = !busy, onCheckedChange = { replaceAcknowledged = it })
                    Text(tr("Понимаю: текущие правила и метки будут заменены.", "I understand that existing rules and labels will be replaced."))
                }
            }
            if (details.shortcutCount > 0) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = restoreShortcuts, enabled = !busy, onCheckedChange = { restoreShortcuts = it })
                    Text(tr("Добавить быстрый набор (${details.shortcutCount}), только в пустые слоты", "Add speed dial (${details.shortcutCount}) to empty slots only"))
                }
            }
            if (details.recordingCount > 0) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = restoreRecordings, enabled = !busy && deviceSecure,
                        onCheckedChange = { restoreRecordings = it })
                    Text(tr("Восстановить записи без замены существующих", "Restore recordings without replacing existing ones"))
                }
                if (!deviceSecure) Text(tr("Чтобы перенести записи, настройте блокировку устройства.",
                    "To transfer recordings, configure a screen lock."))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(enabled = !busy && ready && (!restoreRecordings || deviceSecure) &&
                    (ruleMode != ScreeningStore.RestoreMode.REPLACE_DORMANT || replaceAcknowledged) &&
                    (ruleMode != ScreeningStore.RestoreMode.MERGE_DORMANT || details.screeningDiff?.mergeFits != false), onClick = {
                    notice = ""; queue(BackupTransfer.Restore(details, restoreRecordings,
                        PhoneBackup.RestoreOptions(ruleMode, restoreShortcuts)))
                }) { Text(tr("Восстановить", "Restore")) }
                TextButton(enabled = !busy, onClick = { discardPreview() }) { Text(tr("Отмена", "Cancel")) }
            }
        }
        if (busy) CircularProgressIndicator()
        if (notice.isNotEmpty()) Text(notice, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

private fun Context.backupActivity(): Activity? {
    var next: Context = this
    while (next is ContextWrapper) {
        if (next is Activity) return next
        val base = next.baseContext
        if (base === next) break
        next = base
    }
    return next as? Activity
}
