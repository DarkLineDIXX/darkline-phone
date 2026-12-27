// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.data

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun BackupSettings(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val ru = LocalConfiguration.current.locales[0].language == "ru"
    fun tr(russian: String, english: String) = if (ru) russian else english
    val scope = rememberCoroutineScope()
    var notice by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var importFile by remember { mutableStateOf<Uri?>(null) }
    var preview by remember { mutableStateOf<PhoneBackup.Preview?>(null) }
    var password by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    val exportSecret = remember { arrayOfNulls<CharArray>(1) }
    DisposableEffect(Unit) { onDispose { exportSecret[0]?.fill('\u0000'); exportSecret[0] = null } }

    fun error(e: Exception): String = when ((e as? BackupCipher.InvalidBackup)?.kind) {
        BackupCipher.InvalidBackup.Kind.INTEGRITY -> tr(
            "Неверный пароль или файл повреждён.", "Incorrect password or damaged file.",
        )
        BackupCipher.InvalidBackup.Kind.VERSION -> tr(
            "Эта версия резервной копии пока не поддерживается.", "This backup version is not supported.",
        )
        else -> tr("Не удалось обработать резервную копию.", "The backup could not be processed.")
    }
    val createFile = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        val secret = exportSecret[0]
        exportSecret[0] = null
        if (secret == null) {
            if (uri != null) notice = tr("Экспорт отменён. Начните заново.", "Export canceled. Start again.")
            busy = false
        } else if (uri == null) {
            secret.fill('\u0000')
            busy = false
        } else scope.launch {
            try {
                withContext(Dispatchers.IO) { PhoneBackup.export(context, uri, secret) }
                notice = tr("Зашифрованная копия сохранена.", "Encrypted backup saved.")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { notice = error(e) }
            finally { secret.fill('\u0000'); busy = false }
        }
    }
    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        importFile = uri
        password = ""
        repeat = ""
        preview = null
        notice = ""
    }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        TextButton(onClick = onBack) { Text(tr("Назад", "Back")) }
        Text(tr("Резервная копия", "Backup"), style = MaterialTheme.typography.headlineSmall)
        Text(tr(
            "Локальный зашифрованный файл с правилами блокировки, метками номеров и частью настроек приложения. " +
                "Контакты, история звонков, записи, пароли SIP и выбранные медиафайлы в него не входят. Автозапись, автоответ и очистка архива при восстановлении не включаются.",
            "A local encrypted file containing blocking rules, caller labels and selected app preferences. " +
                "Contacts, call history, recordings, SIP passwords and selected media files are not included. Restore never enables auto-recording, auto-answering or archive cleanup.",
        ))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(enabled = !busy, onClick = {
                exporting = true; importFile = null; preview = null
                password = ""; repeat = ""; notice = ""
            }) { Text(tr("Создать", "Create")) }
            OutlinedButton(enabled = !busy, onClick = {
                exporting = false; importFile = null; preview = null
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
                Button(enabled = !busy && password.length >= 10 && password == repeat, onClick = {
                    exportSecret[0] = password.toCharArray()
                    password = ""; repeat = ""; exporting = false; busy = true
                    createFile.launch("DarkLinePhone.dlpb")
                }) { Text(tr("Выбрать файл для сохранения", "Choose where to save")) }
            } else {
                Button(enabled = !busy && password.isNotEmpty(), onClick = {
                    val uri = importFile ?: return@Button
                    val secret = password.toCharArray()
                    password = ""; busy = true; notice = ""
                    scope.launch {
                        try {
                            preview = withContext(Dispatchers.IO) { PhoneBackup.preview(context, uri, secret) }
                            importFile = null
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { notice = error(e) }
                        finally { secret.fill('\u0000'); busy = false }
                    }
                }) { Text(tr("Посмотреть содержимое", "Preview contents")) }
            }
        }
        preview?.let { details ->
            Text(tr("Предпросмотр восстановления", "Restore preview"),
                style = MaterialTheme.typography.titleMedium)
            Text(tr(
                "В файле: настроек — ${details.settingsCount}, правил — ${details.ruleCount}, меток — ${details.labelCount}. Указанные настройки будут заменены. " +
                    "Правила из файла будут объединены с текущими; правило с тем же ID будет заменено. " +
                    "Журнал звонков не изменится.",
                "In the file: ${details.settingsCount} preferences, ${details.ruleCount} rules and ${details.labelCount} labels. These preferences will be replaced. " +
                    "Rules will be merged; a rule with the same ID will be replaced. The call log is unchanged.",
            ))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(enabled = !busy, onClick = {
                    busy = true; notice = ""
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { PhoneBackup.restore(context, details) }
                            preview = null
                            notice = tr("Резервная копия восстановлена.", "Backup restored.")
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { notice = error(e) }
                        finally { busy = false }
                    }
                }) { Text(tr("Восстановить", "Restore")) }
                TextButton(enabled = !busy, onClick = { preview = null }) { Text(tr("Отмена", "Cancel")) }
            }
        }
        if (busy) CircularProgressIndicator()
        if (notice.isNotEmpty()) Text(notice, style = MaterialTheme.typography.bodyMedium)
    }
}
