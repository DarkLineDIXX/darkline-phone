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
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.darkline.phone.media.DarkLinePhoneTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class UpdateActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            DarkLinePhoneTheme {
                UpdateScreen(onBack = ::finish, checkImmediately = true)
            }
        }
    }
}

@Composable
fun UpdateSettings(onBack: () -> Unit) = UpdateScreen(onBack, checkImmediately = false)

private enum class UpdatePhase { Idle, Checking, Available, Current, NoStable, Downloading, Verified, Installing, CheckError, DownloadError, InstallError }

@Composable
private fun UpdateScreen(onBack: () -> Unit, checkImmediately: Boolean) {
    val context = LocalContext.current
    val application = context.applicationContext
    val ru = LocalConfiguration.current.locales[0].language == "ru"
    fun tr(russian: String, english: String) = if (ru) russian else english
    val scope = rememberCoroutineScope()
    val handler = remember { Handler(Looper.getMainLooper()) }
    var notice by remember { mutableStateOf("") }
    var phase by remember { mutableStateOf(UpdatePhase.Idle) }
    val installedName = remember(application) {
        @Suppress("DEPRECATION")
        runCatching { application.packageManager.getPackageInfo(application.packageName, 0).versionName.orEmpty() }.getOrDefault("")
    }
    BackHandler(onBack = onBack)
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
        if (busy) return
        busy = true; phase = UpdatePhase.Checking; release = null; downloaded = null; notice = ""; downloadPercent = -1
        try {
            val result = withContext(Dispatchers.IO) { UpdateClient.latestRelease() }
            val current = UpdateClient.installedVersion(application)
            val candidate = result?.let { ReleaseVersion.parse(it.tag) }
            when {
                result == null -> { phase = UpdatePhase.NoStable; notice = tr("На GitHub пока нет стабильного релиза.", "No stable release has been published yet.") }
                current == null || candidate == null -> { phase = UpdatePhase.CheckError; notice = tr(
                    "Не удалось сравнить версии. Проверьте релизы на GitHub.",
                    "The versions could not be compared. Review the releases on GitHub.",
                ) }
                candidate <= current -> { phase = UpdatePhase.Current; notice = tr("Установлена актуальная версия.", "You have the latest version.") }
                else -> { phase = UpdatePhase.Available; release = result }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { phase = UpdatePhase.CheckError; notice = error(e) }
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
        phase = UpdatePhase.Installing
        scope.launch {
            try {
                val intent = withContext(Dispatchers.IO) { UpdateClient.installerIntent(application, result) }
                context.startActivity(intent)
                phase = UpdatePhase.Verified
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { phase = UpdatePhase.InstallError; notice = error(e) }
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
    val colors = MaterialTheme.colorScheme
    val phaseLabel = when (phase) {
        UpdatePhase.Idle -> tr("Готово к проверке", "Ready to check")
        UpdatePhase.Checking -> tr("Проверяем GitHub…", "Checking GitHub…")
        UpdatePhase.Available -> tr("Доступно обновление", "Update available")
        UpdatePhase.Current -> tr("Последняя версия", "Up to date")
        UpdatePhase.NoStable -> tr("Стабильных релизов пока нет", "No stable release")
        UpdatePhase.Downloading -> tr("Скачивание и проверка…", "Downloading and verifying…")
        UpdatePhase.Verified -> tr("APK проверен", "APK verified")
        UpdatePhase.Installing -> tr("Открываем системную установку…", "Opening Android installer…")
        UpdatePhase.CheckError, UpdatePhase.DownloadError, UpdatePhase.InstallError -> tr("Не удалось выполнить действие", "Action could not be completed")
    }
    val failed = phase in setOf(UpdatePhase.CheckError, UpdatePhase.DownloadError, UpdatePhase.InstallError)
    // Own a themed surface even when opened directly from a notification. The
    // previous bare Column inherited black content on some explicit dark themes.
    Surface(Modifier.fillMaxSize(), color = colors.surface, contentColor = colors.onSurface) {
        Column(
            Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(colors.surface, colors.surfaceContainerLowest, colors.surface)))
                .systemBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TextButton(onClick = onBack) { Text(tr("Назад", "Back")) }
            Text(tr("Обновления", "Updates"), style = MaterialTheme.typography.headlineMedium, color = colors.onSurface)
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(26.dp),
                color = colors.surfaceContainerHigh, border = BorderStroke(1.dp, colors.outlineVariant)) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(tr("Установленная версия", "Installed version"), style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                    Text(installedName.ifBlank { tr("Неизвестна", "Unknown") }, style = MaterialTheme.typography.headlineLarge, color = colors.onSurface)
                    Text(phaseLabel, style = MaterialTheme.typography.titleMedium, color = if (failed) colors.error else colors.primary)
                    if (busy) {
                        if (phase == UpdatePhase.Downloading && downloadPercent >= 0) {
                            LinearProgressIndicator(progress = { (downloadPercent.coerceIn(0, 100) / 100f) }, modifier = Modifier.fillMaxWidth())
                            Text("${downloadPercent.coerceIn(0, 100)}%", color = colors.onSurface)
                        } else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    if (notice.isNotEmpty()) Text(notice, color = if (failed) colors.error else colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium)
                    Button(enabled = !busy, onClick = { scope.launch { check() } }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (phase == UpdatePhase.CheckError) tr("Повторить проверку", "Retry check")
                            else tr("Проверить обновления", "Check for updates"))
                    }
                }
            }
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), color = colors.surfaceContainerLow,
                border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .65f))) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(tr("Проверять автоматически", "Check automatically"), color = colors.onSurface)
                            Text(tr("Уведомление, если есть новая версия", "Notify when a new version is available"),
                                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        }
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
                }
            }
            release?.let { found ->
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = colors.surfaceContainerLow,
                    border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .72f))) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(tr("Доступна версия ${found.tag}", "Version ${found.tag} is available"),
                            style = MaterialTheme.typography.titleLarge, color = colors.onSurface)
                        if (found.notes.isNotBlank()) Text(found.notes.take(6000), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                        if (found.apk == null) Text(tr(
                            "В релизе нет подходящего APK.", "No supported APK is attached to this release.",
                        ), color = colors.onSurfaceVariant)
                        else if (downloaded == null) {
                            Text(tr("Подходящий APK из релиза", "Compatible release APK"), color = colors.onSurfaceVariant)
                            OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
                                busy = true; phase = UpdatePhase.Downloading; downloadPercent = 0; notice = ""
                                scope.launch {
                                    try {
                                        val result = withContext(Dispatchers.IO) {
                                            val job = coroutineContext
                                            UpdateClient.downloadAndVerify(
                                                application, found, { percentage ->
                                                    if (job[kotlinx.coroutines.Job]?.isActive == true)
                                                        handler.post { if (phase == UpdatePhase.Downloading) downloadPercent = percentage }
                                                }, { job.ensureActive() },
                                            )
                                        }
                                        downloaded = result
                                        phase = UpdatePhase.Verified
                                        notice = tr("Подпись и контрольная сумма проверены.",
                                            "Signing certificate and checksum verified.")
                                    } catch (e: CancellationException) { throw e }
                                    catch (e: Exception) { phase = UpdatePhase.DownloadError; notice = error(e) }
                                    finally { downloadPercent = -1; busy = false }
                                }
                            }) { Text(if (phase == UpdatePhase.DownloadError) tr("Повторить скачивание", "Retry download")
                                else tr("Скачать подписанный APK", "Download signed APK")) }
                        }
                        if (downloaded != null) {
                            Button(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = ::launchInstaller) {
                                Text(if (phase == UpdatePhase.InstallError) tr("Повторить установку", "Retry installer")
                                    else tr("Открыть установку Android", "Open Android installer"))
                            }
                        }
                    }
                }
            }
            Text(tr(
                "Обновления публикуются только в GitHub Releases. Скачивание и установка требуют вашего подтверждения.",
                "Updates are published only through GitHub Releases. Download and installation require your confirmation.",
            ), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            OutlinedButton(onClick = {
                try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(UpdateClient.releasesPage))) }
                catch (_: Exception) { notice = tr("Не удалось открыть браузер.", "No browser is available.") }
            }, modifier = Modifier.fillMaxWidth()) { Text("GitHub Releases") }
            Spacer(Modifier.height(8.dp))
        }
    }
}
