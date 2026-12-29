// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.darkline.phone.BuildConfig
import com.darkline.phone.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A local acknowledgement of the information screen, never consent to data transfer. */
internal object LegalAcknowledgement {
    internal const val PREFS = "darkline_legal_information"
    internal const val KEY = "information_revision"
    internal const val REVISION = 4

    internal fun needsAcknowledgement(stored: Int, fromDialIntent: Boolean): Boolean =
        !fromDialIntent && stored != REVISION

    internal fun currentRevision(context: Context): Int =
        runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY, 0) }.getOrDefault(0)

    internal fun acknowledge(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY, REVISION).commit()
}

/** Stable online documents. Never download, render, or send anything on app launch. */
internal enum class LegalDocument(val title: Int, val detail: Int, val glyph: PhoneGlyph, val url: String) {
    Terms(R.string.legal_terms, R.string.legal_terms_detail, PhoneGlyph.Shield,
        "https://github.com/DarkLineDIXX/darkline-phone/blob/main/docs/legal/terms.md"),
    Privacy(R.string.legal_privacy, R.string.legal_privacy_detail, PhoneGlyph.Person,
        "https://github.com/DarkLineDIXX/darkline-phone/blob/main/docs/legal/privacy.md"),
    Changes(R.string.legal121_changes, R.string.legal121_changes_detail, PhoneGlyph.Shield,
        "https://github.com/DarkLineDIXX/darkline-phone/blob/main/docs/legal/changes-1.2.1.md"),
    Diagnostics(R.string.legal_diagnostics, R.string.legal_diagnostics_detail, PhoneGlyph.Tune,
        "https://github.com/DarkLineDIXX/darkline-phone/blob/main/docs/legal/diagnostics-consent.md"),
    License(R.string.legal_license, R.string.legal_license_detail, PhoneGlyph.Shield,
        "https://github.com/DarkLineDIXX/darkline-phone/blob/main/LICENSE"),
    Source(R.string.legal_source, R.string.legal_source_detail, PhoneGlyph.Link,
        "https://github.com/DarkLineDIXX/darkline-phone");

    fun intent(): Intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
}

@Composable
private fun LegalCards(compact: Boolean = false, onOpen: (LegalDocument) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        val documents = if (compact) listOf(LegalDocument.Terms, LegalDocument.Privacy, LegalDocument.Changes, LegalDocument.License)
            else LegalDocument.entries
        documents.forEach { document ->
            Surface(onClick = { onOpen(document) }, modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                color = colors.surfaceContainerHigh.copy(alpha = .92f),
                border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .78f))) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                    Box(Modifier.size(42.dp).clip(RoundedCornerShape(15.dp))
                        .background(Brush.linearGradient(listOf(colors.primaryContainer, colors.surfaceContainerHighest))),
                        contentAlignment = Alignment.Center) {
                        Glyph(document.glyph, Modifier.size(23.dp).clearAndSetSemantics { }, tint = colors.primary)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(stringResource(document.title), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
                        Text(stringResource(document.detail), style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant)
                        Text(stringResource(R.string.legal_external_link), style = MaterialTheme.typography.labelMedium,
                            color = colors.primary)
                    }
                    Glyph(PhoneGlyph.Chevron, Modifier.size(18.dp).clearAndSetSemantics { }, tint = colors.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
internal fun LegalInformationPane(activity: MainActivity) {
    var openFailed by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.legal_settings_intro), style = MaterialTheme.typography.bodyLarge,
            color = colors.onSurfaceVariant)
        Text(stringResource(R.string.sc_privacy_revision, LegalAcknowledgement.REVISION, BuildConfig.VERSION_NAME),
            style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        LegalCards { document -> openFailed = !activity.launch(document.intent()) }
        TextButton(onClick = {
            openFailed = !activity.launch(Intent(Intent.ACTION_VIEW, Uri.parse(
                "https://github.com/DarkLineDIXX/darkline-phone/tree/v${BuildConfig.VERSION_NAME}/docs/legal"))
                .addCategory(Intent.CATEGORY_BROWSABLE))
        }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.sc_release_docs)) }
        Text(stringResource(R.string.sc_release_docs_hint), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        if (BuildConfig.VERSION_NAME == "1.2.0") {
            TextButton(onClick = {
                openFailed = !activity.launch(Intent(Intent.ACTION_VIEW, Uri.parse(
                    "https://github.com/DarkLineDIXX/darkline-phone/tree/verify/1.2.0-candidate/docs/legal"))
                    .addCategory(Intent.CATEGORY_BROWSABLE))
            }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.sc_candidate_docs)) }
            Text(stringResource(R.string.sc_candidate_docs_hint), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        if (openFailed) Text(stringResource(R.string.legal_external_unavailable), color = colors.error)
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
            color = colors.surfaceContainerLow.copy(alpha = .9f),
            border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .60f))) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.legal_ack_title), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.legal_ack_explanation), style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun LegalWelcomeDialog(activity: MainActivity, onAcknowledged: () -> Unit, onLater: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    var openFailed by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = { if (!saving) onLater() },
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = true, dismissOnClickOutside = false)) {
        BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 16.dp),
            contentAlignment = Alignment.Center) {
            val availableHeight = maxHeight
            Surface(Modifier.widthIn(max = 520.dp).fillMaxWidth().heightIn(max = availableHeight),
                shape = RoundedCornerShape(30.dp), color = colors.surfaceContainer,
                border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .9f))) {
                Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(
                    listOf(colors.surfaceContainerHigh, colors.surfaceContainerLow, colors.surfaceContainer))),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Keep the acknowledgement controls visible; larger fonts can scroll all information cards.
                    Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())
                        .padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(Modifier.size(48.dp).clip(CircleShape)
                                .background(Brush.radialGradient(listOf(colors.primaryContainer, colors.surfaceContainerHighest))),
                                contentAlignment = Alignment.Center) {
                                Glyph(PhoneGlyph.Shield, Modifier.size(28.dp).clearAndSetSemantics { }, tint = colors.primary)
                            }
                            Column(Modifier.weight(1f)) {
                                Text("DarkLine Phone", style = MaterialTheme.typography.labelLarge, color = colors.primary)
                                Text(stringResource(R.string.legal_welcome_title), style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold))
                            }
                        }
                        Text(stringResource(R.string.legal_welcome_intro), style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant)
                        Text(stringResource(R.string.sc_privacy_revision, LegalAcknowledgement.REVISION, BuildConfig.VERSION_NAME),
                            style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                        LegalCards(compact = true) { document -> openFailed = !activity.launch(document.intent()) }
                        Text(stringResource(R.string.legal_diagnostics_detail), style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant)
                        if (BuildConfig.VERSION_NAME == "1.2.0") {
                            TextButton(onClick = {
                                openFailed = !activity.launch(Intent(Intent.ACTION_VIEW, Uri.parse(
                                    "https://github.com/DarkLineDIXX/darkline-phone/tree/verify/1.2.0-candidate/docs/legal"))
                                    .addCategory(Intent.CATEGORY_BROWSABLE))
                            }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.sc_candidate_docs)) }
                            Text(stringResource(R.string.sc_candidate_docs_hint), style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant)
                        }
                        if (openFailed) Text(stringResource(R.string.legal_external_unavailable), color = colors.error)
                        Text(stringResource(R.string.legal_ack_explanation), style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant)
                    }
                    HorizontalDivider(color = colors.outlineVariant.copy(alpha = .65f))
                    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (saveFailed) Text(stringResource(R.string.legal_ack_failed), color = colors.error,
                            style = MaterialTheme.typography.bodySmall)
                        Button(onClick = {
                            saving = true
                            saveFailed = false
                            scope.launch {
                                val done = withContext(Dispatchers.IO) {
                                    runCatching { LegalAcknowledgement.acknowledge(activity.applicationContext) }.getOrDefault(false)
                                }
                                saving = false
                                if (done) onAcknowledged() else saveFailed = true
                            }
                        }, enabled = !saving, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                            Text(stringResource(R.string.legal_ack_continue))
                        }
                        TextButton(onClick = onLater, enabled = !saving, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.legal_later))
                        }
                    }
                }
            }
        }
    }
}
