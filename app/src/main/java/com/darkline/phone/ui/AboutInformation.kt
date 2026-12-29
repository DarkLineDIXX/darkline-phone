// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.darkline.phone.BuildConfig
import com.darkline.phone.R
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The installed package's signing certificate, computed locally, not a device identifier. */
@Suppress("DEPRECATION")
private fun installedCertificate(context: Context): String? = runCatching {
    val info = context.packageManager.getPackageInfo(
        context.packageName, PackageManager.GET_SIGNING_CERTIFICATES
    ).signingInfo ?: return@runCatching null
    val cert = info.apkContentsSigners.singleOrNull() ?: return@runCatching null
    MessageDigest.getInstance("SHA-256").digest(cert.toByteArray())
        .joinToString("") { b -> "%02x".format(b.toInt() and 0xff) }
}.getOrNull()

@Composable
internal fun AboutInformationPane(activity: MainActivity) {
    val colors = MaterialTheme.colorScheme
    var certificate by remember { mutableStateOf<String?>(null) }
    var certificateLoaded by remember { mutableStateOf(false) }
    var launchFailed by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(activity) {
        certificate = withContext(Dispatchers.IO) { installedCertificate(activity.applicationContext) }
        certificateLoaded = true
    }
    val currentCertificate = certificate
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Surface(shape = RoundedCornerShape(28.dp),
            color = colors.surfaceContainerHigh,
            border = BorderStroke(1.dp, colors.outlineVariant)) {
            Column(
                Modifier.fillMaxWidth().background(Brush.verticalGradient(
                    listOf(colors.primaryContainer, colors.surfaceContainerHigh)
                )).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(56.dp).clip(CircleShape).background(colors.surfaceContainerHighest),
                        contentAlignment = Alignment.Center) {
                        Glyph(PhoneGlyph.Shield, Modifier.size(30.dp), tint = colors.primary)
                    }
                    Column(Modifier.weight(1f)) {
                        Text("DarkLine", style = MaterialTheme.typography.labelLarge, color = colors.onPrimaryContainer)
                        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall,
                            color = colors.onPrimaryContainer, fontWeight = FontWeight.Bold)
                        Text(stringResource(R.string.about_version_format, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                            style = MaterialTheme.typography.bodyMedium, color = colors.onPrimaryContainer)
                    }
                }
                Text(stringResource(R.string.about_local_first), color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
        AboutCard(stringResource(R.string.about_developer_title)) {
            AboutValue(stringResource(R.string.about_publisher), "DarkLine")
            AboutValue(stringResource(R.string.about_author), stringResource(R.string.about_author_name))
            AboutValue(stringResource(R.string.about_author_role), stringResource(R.string.about_author_role_value))
            AboutValue(stringResource(R.string.about_license), "GNU GPLv3")
            Text(stringResource(R.string.about_legal_note), color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall)
        }
        AboutCard(stringResource(R.string.about_build_title)) {
            AboutValue(stringResource(R.string.about_package), activity.packageName)
            AboutValue(stringResource(R.string.about_build), BuildConfig.VERSION_CODE.toString())
            AboutValue(stringResource(R.string.about_min_android), "Android 10 · API 29")
            AboutValue(stringResource(R.string.about_target_api), activity.applicationInfo.targetSdkVersion.toString())
            AboutValue(stringResource(R.string.about_device_android), "${Build.VERSION.RELEASE} · API ${Build.VERSION.SDK_INT}")
            AboutValue(stringResource(R.string.about_certificate), currentCertificate ?: stringResource(
                if (certificateLoaded) R.string.about_unavailable else R.string.about_loading))
            if (currentCertificate != null) {
                OutlinedButton(onClick = {
                    val manager = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    if (manager != null) {
                        manager.setPrimaryClip(ClipData.newPlainText("SHA-256", currentCertificate))
                        copied = true
                    }
                }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(if (copied) R.string.about_copied else R.string.about_copy_certificate))
                }
            }
        }
        AboutCard(stringResource(R.string.about_links_title)) {
            AboutValue(stringResource(R.string.about_support_email), "report_darklinedixx@outlook.com")
            TextButton(onClick = {
                launchFailed = !activity.launch(Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://github.com/DarkLineDIXX/darkline-phone")))
            }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.about_open_github)) }
            TextButton(onClick = {
                launchFailed = !activity.launch(Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://github.com/DarkLineDIXX/darkline-phone/issues")))
            }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.sc_issues)) }
            TextButton(onClick = {
                launchFailed = !activity.launch(Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://github.com/DarkLineDIXX/darkline-phone/releases")))
            }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.sc_releases)) }
            TextButton(onClick = {
                launchFailed = !activity.launch(Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://github.com/DarkLineDIXX/darkline-phone/tree/main/docs/legal")))
            }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.about_open_legal)) }
            Text(stringResource(R.string.sc_email_notice), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = {
                launchFailed = !activity.launch(Intent(Intent.ACTION_SENDTO,
                    Uri.parse("mailto:report_darklinedixx@outlook.com")))
            }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.about_open_email)) }
            if (launchFailed) Text(stringResource(R.string.about_open_failed), color = colors.error)
        }
    }
}

@Composable
private fun AboutCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp),
        color = colors.surfaceContainer,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .75f))) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = colors.primary,
                fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
private fun AboutValue(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelMedium)
        Text(value, color = MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.bodyLarge)
    }
}
