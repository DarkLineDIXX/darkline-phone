// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.update

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class UpdateActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                UpdateScreen(onBack = ::finish, checkImmediately = true)
            }
        }
    }
}

@Composable
fun UpdateSettings(onBack: () -> Unit) = UpdateScreen(onBack, checkImmediately = false)

@Composable
private fun UpdateScreen(onBack: () -> Unit, checkImmediately: Boolean) {
    val context = LocalContext.current
    val application = context.applicationContext
    val ru = LocalConfiguration.current.locales[0].language == "ru"
    fun tr(russian: String, english: String) = if (ru) russian else english
    val scope = rememberCoroutineScope()
    val handler = remember { Handler(Looper.getMainLooper()) }
    var notice by remember { mutableStateOf("") }
    var release by remember { mutableStateOf<UpdateClient.Release?>(null) }
    var downloaded by remember { mutableStateOf<UpdateClient.VerifiedApk?>(null) }
    var busy by remember { mutableStateOf(false) }
    var downloadPercent by remember { mutableIntStateOf(-1) }
    var automatic by remember { mutableStateOf(UpdateScheduler.enabled(context)) }

    fun error(err: Exception): String = when ((err as? UpdateClient.Failure)?.kind) {
        UpdateClient.FailureKind.NO_CHECKSUM -> tr(
            "У релиза нет опубликованной контрольной суммы APK. Установка не предложена.",
            "This APK has no published checksum. Installation is unavailable.",
        )
        UpdateClient.FailureKind.HASH -> tr(
            "Целостность APK не подтверждена. Файл удалён.", "APK integrity verification failed. The file was removed.",
        )
        UpdateClient.FailureKind.PACKAGE, UpdateClient.FailureKind.SIGNER -> tr(
            "APK не совпадает с установленным приложением или его подписью.",
            "The APK does not match the installed app or its signing certificate.",
        )
        UpdateClient.FailureKind.ABI -> tr(
            "APK не подходит архитектуре вашего устройства. Установка не предложена.",
            "APK architecture does not match your device. Installation is unavailable.",
        )
        UpdateClient.FailureKind.VERSION -> tr(
            "Версия APK не совпадает с релизом или не новее установленной.", "The APK does not match the release version or is not newer than the installed version.",
        )
        else -> tr(
            "Не удалось проверить или загрузить обновление. Телефон продолжит работать.",
            "Could not check or download the update. Calling is unaffected.",
        )
    }

    suspend fun check() {
        busy = true; release = null; downloaded = null; notice = ""; downloadPercent = -1
        try {
            val result = withContext(Dispatchers.IO) { UpdateClient.latestRelease() }
            val current = UpdateClient.installedVersion(application)
            val candidate = result?.let { ReleaseVersion.parse(it.tag) }
            when {
                result == null -> notice = tr("На GitHub пока нет стабильного релиза.", "No stable release has been published yet.")
                current == null || candidate == null -> notice = tr(
                    "Не удалось сравнить версии. Проверьте релизы на GitHub.",
                    "The versions could not be compared. Review the releases on GitHub.",
                )
                candidate <= current -> notice = tr("Установлена актуальная версия.", "You have the latest version.")
                else -> release = result
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { notice = error(e) }
        finally { busy = false }
    }
    LaunchedEffect(checkImmediately) { if (checkImmediately) check() }

    fun launchInstaller() {
        val result = downloaded ?: return
        if (!context.packageManager.canRequestPackageInstalls()) {
            val settings = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            try { context.startActivity(settings) }
            catch (_: Exception) {
                notice = tr("Разрешите установку из этого источника в настройках Android.",
                    "Allow installation from this source in Android settings.")
            }
            return
        }
        busy = true
        scope.launch {
            try {
                val intent = withContext(Dispatchers.IO) { UpdateClient.installerIntent(application, result) }
                context.startActivity(intent)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { notice = error(e) }
            finally { busy = false }
        }
    }

    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) notice = tr(
            "Уведомления выключены Android. Проверка вручную по-прежнему доступна.",
            "Notifications are disabled in Android. Manual checks are still available.",
        )
        UpdateScheduler.ensureScheduled(application)
    }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        TextButton(onClick = onBack) { Text(tr("Назад", "Back")) }
        Text(tr("Обновления", "Updates"), style = MaterialTheme.typography.headlineSmall)
        Text(tr(
            "Обновления публикуются только в GitHub Releases. Скачивание и установка требуют вашего подтверждения.",
            "Updates are published only through GitHub Releases. Download and installation require your confirmation.",
        ))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Text(tr("Проверять автоматически", "Check automatically"))
            Switch(checked = automatic, onCheckedChange = { enabled ->
                UpdateScheduler.setEnabled(application, enabled)
                automatic = enabled
                if (enabled && Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(
                        Manifest.permission.POST_NOTIFICATIONS,
                    ) != PackageManager.PERMISSION_GRANTED) {
                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            })
        }
        Button(enabled = !busy, onClick = { scope.launch { check() } }) {
            Text(tr("Проверить обновления", "Check for updates"))
        }
        release?.let { found ->
            Text(tr("Доступна версия ${found.tag}", "Version ${found.tag} is available"),
                style = MaterialTheme.typography.titleMedium)
            if (found.notes.isNotBlank()) Text(found.notes)
            if (found.apk == null) Text(tr(
                "В релизе нет подходящего APK.", "No supported APK is attached to this release.",
            ))
            else if (downloaded == null) {
                val abi = UpdatePolicy.abiForApkName(found.apk.name).orEmpty()
                Text(tr("Архитектура: $abi", "Architecture: $abi"))
                OutlinedButton(enabled = !busy, onClick = {
                    busy = true; downloadPercent = 0; notice = ""
                    scope.launch {
                        try {
                            val result = withContext(Dispatchers.IO) {
                                val job = coroutineContext
                                UpdateClient.downloadAndVerify(
                                    application, found, { percentage ->
                                        if (job[kotlinx.coroutines.Job]?.isActive == true)
                                            handler.post { if (busy) downloadPercent = percentage }
                                    }, { job.ensureActive() },
                                )
                            }
                            downloaded = result
                            notice = tr("Подпись и контрольная сумма проверены.",
                                "Signing certificate and checksum verified.")
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { notice = error(e) }
                        finally { downloadPercent = -1; busy = false }
                    }
                }) { Text(tr("Скачать подписанный APK", "Download signed APK")) }
            }
        }
        if (downloaded != null) {
            Button(enabled = !busy, onClick = ::launchInstaller) { Text(tr("Открыть установку Android", "Open Android installer")) }
        }
        if (busy) {
            CircularProgressIndicator()
            if (downloadPercent >= 0) Text("${downloadPercent}%")
        }
        if (notice.isNotEmpty()) Text(notice)
        TextButton(onClick = {
            try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(UpdateClient.releasesPage))) }
            catch (_: Exception) { notice = tr("Не удалось открыть браузер.", "No browser is available.") }
        }) { Text("GitHub Releases") }
    }
}
