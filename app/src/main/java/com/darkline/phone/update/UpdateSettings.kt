// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.update

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateFormat
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.darkline.phone.BuildConfig
import com.darkline.phone.R
import com.darkline.phone.media.DarkLinePhoneTheme
import kotlinx.coroutines.launch
import java.util.Date

class UpdateActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            DarkLinePhoneTheme {
                UpdateScreen(onBack = ::finish, checkImmediately = savedInstanceState == null)
            }
        }
    }
}

@Composable
fun UpdateSettings(onBack: () -> Unit) = UpdateScreen(onBack, checkImmediately = false)

private fun Context.componentActivity(): ComponentActivity? {
    var current: Context = this
    while (current is ContextWrapper) {
        if (current is ComponentActivity) return current
        val base = current.baseContext
        if (base === current) return null
        current = base
    }
    return current as? ComponentActivity
}

private fun updateNotificationsEnabled(context: Context): Boolean = runCatching {
    val manager = context.getSystemService(NotificationManager::class.java)
    manager?.areNotificationsEnabled() == true &&
        (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
        manager.getNotificationChannel("darkline_updates")?.importance != NotificationManager.IMPORTANCE_NONE
}.getOrDefault(false)

private fun phaseLabel(phase: UpdatePhase): Int = when (phase) {
    UpdatePhase.Restoring -> R.string.up_restoring
    UpdatePhase.Idle -> R.string.up_idle
    UpdatePhase.Checking -> R.string.up_checking
    UpdatePhase.Available -> R.string.up_available
    UpdatePhase.Current -> R.string.up_current
    UpdatePhase.NoStable -> R.string.up_no_stable
    UpdatePhase.Downloading -> R.string.up_downloading
    UpdatePhase.Verifying -> R.string.up_verifying
    UpdatePhase.Verified -> R.string.up_verified
    UpdatePhase.Cancelling -> R.string.up_cancelling
    UpdatePhase.Removing -> R.string.up_removing
    UpdatePhase.Permission -> R.string.up_permission
    UpdatePhase.PreparingInstaller -> R.string.up_preparing_installer
    UpdatePhase.InstallerHandoff -> R.string.up_handoff
    UpdatePhase.CheckError, UpdatePhase.DownloadError, UpdatePhase.InstallError -> R.string.up_failed
}

private fun failureLabel(kind: UpdateClient.FailureKind?): Int = when (kind) {
    UpdateClient.FailureKind.NO_CHECKSUM -> R.string.up_no_checksum
    UpdateClient.FailureKind.HASH -> R.string.up_error_hash
    UpdateClient.FailureKind.PACKAGE, UpdateClient.FailureKind.SIGNER -> R.string.up_error_package
    UpdateClient.FailureKind.ABI -> R.string.up_error_abi
    UpdateClient.FailureKind.VERSION -> R.string.up_error_version
    UpdateClient.FailureKind.STORAGE -> R.string.up_error_storage
    UpdateClient.FailureKind.RATE_LIMIT -> R.string.up_error_rate
    UpdateClient.FailureKind.NETWORK -> R.string.up_error_network
    UpdateClient.FailureKind.NOT_READY -> R.string.up_no_apk
    null -> R.string.up_error_generic
}

private fun noticeLabel(notice: UpdateNotice): Int? = when (notice) {
    UpdateNotice.NONE -> null
    UpdateNotice.CANCELLED -> R.string.up_cancel_notice
    UpdateNotice.CACHE_INVALID -> R.string.up_cache_invalid
    UpdateNotice.CACHE_NOT_SAVED -> R.string.up_cache_not_saved
    UpdateNotice.VERIFIED -> R.string.up_verify_notice
    UpdateNotice.INSTALL_PERMISSION -> R.string.up_install_permission_notice
    UpdateNotice.INSTALLER_HANDOFF -> R.string.up_handoff_notice
    UpdateNotice.REMOVE_FAILED -> R.string.up_remove_failure
}

@Composable
private fun UpdateScreen(onBack: () -> Unit, checkImmediately: Boolean) {
    val context = LocalContext.current
    val activity = remember(context) { context.componentActivity() }
    val application = context.applicationContext
    val scope = rememberCoroutineScope()
    val state by UpdateCoordinator.state.collectAsState()
    var automatic by remember { mutableStateOf(UpdateScheduler.enabled(application)) }
    var canNotify by remember { mutableStateOf(updateNotificationsEnabled(application)) }
    var installAllowed by remember { mutableStateOf(runCatching { application.packageManager.canRequestPackageInstalls() }.getOrDefault(false)) }
    var localNotice by remember { mutableStateOf<Int?>(null) }
    BackHandler(onBack = onBack)
    LaunchedEffect(application, checkImmediately) { UpdateCoordinator.prepare(application, checkImmediately) }
    DisposableEffect(activity) {
        val lifecycle = activity?.lifecycle
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                automatic = UpdateScheduler.enabled(application)
                canNotify = updateNotificationsEnabled(application)
                installAllowed = runCatching { application.packageManager.canRequestPackageInstalls() }.getOrDefault(false)
                UpdateCoordinator.observeInstallPermission(installAllowed)
                UpdateCoordinator.readHistory(application)
            }
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }

    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        canNotify = updateNotificationsEnabled(application)
        if (!granted) localNotice = R.string.up_notifications_denied
        UpdateScheduler.ensureScheduled(application)
    }

    fun install() {
        localNotice = null
        installAllowed = runCatching { application.packageManager.canRequestPackageInstalls() }.getOrDefault(false)
        if (!installAllowed) {
            UpdateCoordinator.markPermissionRequired()
            try {
                context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", application.packageName, null)))
            } catch (_: Exception) { localNotice = R.string.up_no_handler }
            return
        }
        scope.launch {
            try {
                val prepared = UpdateCoordinator.prepareInstaller(application) ?: return@launch
                // A disposed/paused settings screen must not unexpectedly open the installer.
                if (activity == null || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
                try {
                    context.startActivity(prepared)
                    UpdateCoordinator.installerHandoff(true)
                } catch (_: Exception) {
                    UpdateCoordinator.installerHandoff(false)
                    localNotice = R.string.up_no_handler
                }
            } finally {
                UpdateCoordinator.abandonPreparedInstaller()
            }
        }
    }

    val colors = MaterialTheme.colorScheme
    val failed = state.phase in setOf(UpdatePhase.CheckError, UpdatePhase.DownloadError, UpdatePhase.InstallError)
    val verified = state.verified
    val release = state.release
    val notes = release?.notes.orEmpty()
    var expandedNotes by rememberSaveable(release?.tag) { mutableStateOf(false) }
    Surface(Modifier.fillMaxSize(), color = colors.surface, contentColor = colors.onSurface) {
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            com.darkline.phone.ui.PrismSettingsHeader(stringResource(R.string.up_title), onBack = onBack)
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
            UpdateCard {
                Text(stringResource(R.string.up_installed), style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                Text(stringResource(R.string.up_build, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                    modifier = Modifier.testTag("settings_update_version"), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                val last = state.lastCheck
                if (last == null) Text(stringResource(R.string.up_no_check),
                    modifier = Modifier.testTag("settings_update_last_check"), color = colors.onSurfaceVariant)
                else {
                    val date = Date(last.time)
                    val time = DateFormat.getDateFormat(context).format(date) + " " + DateFormat.getTimeFormat(context).format(date)
                    val result = stringResource(when(last.outcome) {
                        CheckOutcome.AVAILABLE -> R.string.up_check_available
                        CheckOutcome.CURRENT -> R.string.up_check_current
                        CheckOutcome.NO_STABLE -> R.string.up_check_empty
                        CheckOutcome.ERROR -> R.string.up_check_error
                    })
                    Text(stringResource(R.string.up_last_check, time, result),
                        modifier = Modifier.testTag("settings_update_last_check"),
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                Text(stringResource(phaseLabel(state.phase)), modifier = Modifier.testTag("settings_update_status"),
                    color = if (failed) colors.error else colors.primary, style = MaterialTheme.typography.titleMedium)
                if (state.busy) {
                    if (state.phase == UpdatePhase.Downloading && state.progress >= 0) {
                        LinearProgressIndicator(progress = { state.progress.coerceIn(0, 100) / 100f }, modifier = Modifier.fillMaxWidth())
                        Text(stringResource(R.string.up_progress, state.progress.coerceIn(0, 100)))
                    } else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                if (failed) Text(stringResource(failureLabel(state.failure)), color = colors.error)
                noticeLabel(state.notice)?.let { Text(stringResource(it), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant) }
                localNotice?.let { Text(stringResource(it), color = colors.error, style = MaterialTheme.typography.bodyMedium) }
                Button(enabled = !state.busy && verified == null, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    onClick = { localNotice = null; UpdateCoordinator.check(application) }) {
                    Text(stringResource(if (state.phase == UpdatePhase.CheckError) R.string.up_retry_check else R.string.up_check))
                }
                if (verified != null) Text(stringResource(R.string.up_keep_verified), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                if (state.cancellable) OutlinedButton(onClick = UpdateCoordinator::cancel, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.up_cancel))
                }
            }

            UpdateCard {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val label = stringResource(R.string.up_auto)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                        Text(stringResource(R.string.up_auto_detail), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = automatic, onCheckedChange = { enabled ->
                        UpdateScheduler.setEnabled(application, enabled)
                        automatic = UpdateScheduler.enabled(application)
                        if (enabled && Build.VERSION.SDK_INT >= 33 &&
                            application.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }, modifier = Modifier.semantics { contentDescription = label })
                }
                if (automatic && !canNotify) Text(stringResource(R.string.up_notifications_denied),
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }

            val tag = verified?.tag ?: release?.tag
            if (tag != null) UpdateCard {
                Text(stringResource(R.string.up_release, tag), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                val bytes = release?.apk?.size ?: verified?.file?.length()?.takeIf { it > 0L }
                val size = bytes?.let { Formatter.formatFileSize(context, it) }
                if (size != null) Text(stringResource(R.string.up_size, size), color = colors.onSurfaceVariant)
                if (notes.isNotBlank()) {
                    Text(stringResource(R.string.up_notes), style = MaterialTheme.typography.labelLarge)
                    Text(if (expandedNotes) notes else notes.take(900), style = MaterialTheme.typography.bodyMedium)
                    if (notes.length > 900) TextButton(onClick = { expandedNotes = !expandedNotes }) {
                        Text(stringResource(if (expandedNotes) R.string.up_notes_hide else R.string.up_notes_expand))
                    }
                }
                if (verified == null) {
                    val asset = release?.apk
                    when {
                        asset == null -> Text(stringResource(R.string.up_no_apk), color = colors.error)
                        asset.digest == null && release?.checksumAsset == null -> Text(stringResource(R.string.up_no_checksum), color = colors.error)
                        else -> {
                            val displaySize = Formatter.formatFileSize(context, asset.size)
                            Button(enabled = !state.busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                onClick = { localNotice = null; UpdateCoordinator.download(application) }) {
                                Text(stringResource(if (state.phase == UpdatePhase.DownloadError || state.phase == UpdatePhase.InstallError)
                                    R.string.up_retry_download else R.string.up_download, displaySize))
                            }
                        }
                    }
                    if (!state.busy) TextButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.up_not_now)) }
                } else {
                    Button(enabled = !state.busy, onClick = ::install, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(stringResource(if (!installAllowed) R.string.up_allow_install
                            else if (state.phase == UpdatePhase.InstallerHandoff || state.phase == UpdatePhase.InstallError) R.string.up_install_again
                            else R.string.up_install))
                    }
                    OutlinedButton(enabled = !state.busy, onClick = { localNotice = null; UpdateCoordinator.discard(application) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.up_discard)) }
                }
            }
            Text(stringResource(R.string.up_policy), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            Text(stringResource(R.string.up_background), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            OutlinedButton(onClick = {
                try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(UpdateClient.releasesPage))) }
                catch (_: Exception) { localNotice = R.string.up_no_browser }
            }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.up_release_page)) }
            }
        }
    }
}

@Composable
private fun UpdateCard(content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = colors.surfaceContainerLow,
        contentColor = colors.onSurface, border = BorderStroke(1.dp, colors.outlineVariant)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}
