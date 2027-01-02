// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.diagnostics

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.net.Uri
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.darkline.phone.R
import com.darkline.phone.media.DarkLinePhoneTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

class DiagnosticsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // An explicitly selected screenshot or description may contain sensitive content.
        // Keep the review surface out of Recents screenshots and screen capture.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val origin = ReportOrigin.entries.firstOrNull { it.name == intent.getStringExtra("origin") } ?: ReportOrigin.MANUAL
        val model = ViewModelProvider(this)[DiagnosticViewModel::class.java]
        val structuredOnly = intent.getBooleanExtra("structured_only", false)
        setContent { DarkLinePhoneTheme { DiagnosticsScreen(this, model, origin, structuredOnly) } }
    }

    companion object {
        @JvmStatic fun open(context: Context) { open(context, ReportOrigin.MANUAL) }
        @JvmStatic fun openAfterError(context: Context, resource: Int) {
            DiagnosticRuntime.handledUiFailure(resource, DiagnosticStage.DISPATCH)
            DiagnosticRuntime.stage(DiagnosticEvent.HANDLED_ERROR, DiagnosticStage.DISPATCH, DiagnosticOutcome.FAILED)
            open(context, ReportOrigin.HANDLED_ERROR)
        }
        /** Explicit contact failure action; no editor data, description, image or crash is passed. */
        @JvmStatic fun openContactSaveError(context: Context) {
            DiagnosticRuntime.stage(DiagnosticEvent.HANDLED_ERROR, DiagnosticStage.RESULT, DiagnosticOutcome.FAILED)
            DiagnosticRuntime.stage(DiagnosticEvent.CONTACT_SAVE, DiagnosticStage.RESULT, DiagnosticOutcome.UNKNOWN)
            open(context, ReportOrigin.HANDLED_ERROR, structuredOnly = true)
        }
        /** Explicit failed contact handoff, no recipient/profile value enters the report. */
        @JvmStatic fun openContactChannelError(context: Context, email: Boolean) {
            DiagnosticRuntime.stage(
                if(email) DiagnosticEvent.CONTACT_EMAIL_OPEN else DiagnosticEvent.CONTACT_SOCIAL_OPEN,
                DiagnosticStage.DISPATCH, DiagnosticOutcome.FAILED)
            DiagnosticRuntime.stage(DiagnosticEvent.HANDLED_ERROR, DiagnosticStage.DISPATCH, DiagnosticOutcome.FAILED)
            open(context, ReportOrigin.HANDLED_ERROR, structuredOnly = true)
        }
        internal fun open(context: Context, origin: ReportOrigin, structuredOnly:Boolean=false): Boolean = runCatching {
            context.startActivity(Intent(context, DiagnosticsActivity::class.java).putExtra("origin", origin.name)
                .putExtra("structured_only",structuredOnly).apply {
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            true
        }.getOrDefault(false)
    }
}

/** Retained only in memory across rotation; no descriptions/images/recipient are saved in state bundles. */
internal class DiagnosticViewModel : ViewModel() {
    var base by mutableStateOf<JSONObject?>(null)
    var crashId by mutableStateOf<String?>(null)
    var includeCrash by mutableStateOf(false)
    var description by mutableStateOf("")
    var screenshot by mutableStateOf<UserImage?>(null)
    var includeScreenshot by mutableStateOf(false)
    var shakeEnabled by mutableStateOf(false)
    var crashEnabled by mutableStateOf(false)
    var support by mutableStateOf("")
    var savedSupport by mutableStateOf("")
    var initialized by mutableStateOf(false)
    var collectAttempt by mutableStateOf(0)
    var busy by mutableStateOf(false)
    var message by mutableStateOf<Int?>(null)
    var pendingSave: File? = null
}

private enum class ExportAction { MAIL, SAVE }
private data class MailRequest(val payload: ExportPayload, val recipient: String, val consent: DiagnosticConsentReceipt, val targets: List<MailTarget>)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DiagnosticsScreen(activity: DiagnosticsActivity, model: DiagnosticViewModel, origin: ReportOrigin, structuredOnly:Boolean) {
    val scope = rememberCoroutineScope()
    val prefs = remember { DiagnosticPreferences(activity) }
    val hasAccelerometer = remember { DiagnosticsCollector.hasAccelerometer(activity) }
    var confirm by remember { mutableStateOf<ExportAction?>(null) }
    var mailRequest by remember { mutableStateOf<MailRequest?>(null) }
    var discardCrash by remember { mutableStateOf(false) }
    var previewVisible by remember { mutableStateOf(false) }
    // The review must bind the exact JSON and the chosen image bytes. Recreated UI
    // never restores this acknowledgement or a previous consent decision.
    var reviewedPayload by remember { mutableStateOf<ExportPayload?>(null) }
    var consentChecked by remember { mutableStateOf(false) }
    var ownDataChecked by remember { mutableStateOf(false) }

    LaunchedEffect(model, model.collectAttempt) {
        if (!model.initialized) {
            model.shakeEnabled = prefs.shakeEnabled
            model.crashEnabled = prefs.crashEnabled
            model.savedSupport = prefs.supportEmail
            model.support = model.savedSupport
            DiagnosticRuntime.event(DiagnosticEvent.REPORT_OPEN)
            try {
                val result = withContext(Dispatchers.IO) {
                    runCatching { DiagnosticExports.clean(activity.applicationContext) }
                    val crash = if (prefs.crashEnabled && !structuredOnly) runCatching { DiagnosticCrashStore.read(activity.applicationContext) }.getOrNull() else null
                    val data = collectDiagnosticWithFallback(
                        { DiagnosticsCollector.collect(activity.applicationContext, origin, crash) },
                        { DiagnosticsCollector.minimal(origin, crash) })
                    data to crash?.id
                }
                model.base = result.first
                model.crashId = result.second
                model.includeCrash = result.second != null
                model.message = if (result.first.has("collection_error")) R.string.diagnostics_collect_failed else null
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                model.base = null
                model.message = R.string.diagnostics_collect_total_failed
            }
            model.initialized = true
        }
    }
    val screenshotAttached = !structuredOnly && model.includeScreenshot && model.screenshot != null
    val sanitized = remember(model.description,structuredOnly) { if(structuredOnly)"" else DiagnosticPrivacy.redactDescription(model.description) }
    val preview = remember(model.base, model.includeCrash, sanitized, screenshotAttached) {
        model.base?.let { base ->
            JSONObject(base.toString()).apply {
                if (structuredOnly || !model.includeCrash) remove("crash")
                if (sanitized.isNotEmpty()) put("user_description", sanitized)
                put("screenshot_attached", screenshotAttached)
            }.toString(2)
        }
    }

    // Build from the live model, not an older composition captured by an asynchronous
    // composer launch. The construction and field order mirror the visible JSON exactly.
    fun payload(): ExportPayload? {
        val base = model.base ?: return null
        val id = DiagnosticPrivacy.safeId(base.optString("report_id")) ?: return null
        val image = model.screenshot?.png?.takeIf { model.includeScreenshot && !structuredOnly }
        val description = if(structuredOnly)"" else DiagnosticPrivacy.redactDescription(model.description)
        val exact = JSONObject(base.toString()).apply {
            if (structuredOnly || !model.includeCrash) remove("crash")
            if (description.isNotEmpty()) put("user_description", description)
            put("screenshot_attached", image != null)
        }.toString(2)
        return ExportPayload(id, exact, image)
    }

    fun currentReviewMatches(request: ExportPayload): Boolean =
        previewVisible && sameExportPayload(reviewedPayload, payload()) && sameExportPayload(request, payload())

    fun currentMailMatches(request: ExportPayload, recipient: String, consent: DiagnosticConsentReceipt): Boolean =
        currentReviewMatches(request) && model.support.trim() == model.savedSupport &&
            model.savedSupport == recipient && DiagnosticConsent.mailAllowed(recipient) && consent.matches(request, recipient)

    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            model.busy = true
            scope.launch {
                try {
                    model.screenshot = withContext(Dispatchers.IO) { DiagnosticImages.load(activity.applicationContext, uri) }
                    model.includeScreenshot = false
                    previewVisible = false
                    model.message = null
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    model.message = R.string.diagnostics_image_failed
                } finally { model.busy = false }
            }
        }
    }
    val saveDocument = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val pending = model.pendingSave
        model.pendingSave = null
        if (uri != null) {
            if (pending == null) {
                model.message = R.string.diagnostics_export_failed
            } else {
                model.busy = true
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { DiagnosticExports.copyToDocument(activity.applicationContext, pending, uri) }
                        model.message = R.string.diagnostics_saved
                    } catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { model.message = R.string.diagnostics_export_failed }
                    finally { model.busy = false }
                }
            }
        }
    }

    fun prepareSave(request: ExportPayload) {
        if (!currentReviewMatches(request)) return
        model.busy = true
        scope.launch {
            try {
                model.pendingSave = withContext(Dispatchers.IO) { DiagnosticExports.create(activity.applicationContext, request) }
                saveDocument.launch("DarkLine-Phone-diagnostic-" + request.reportId + ".zip")
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) {
                model.pendingSave = null
                model.message = R.string.diagnostics_export_failed
            } finally { model.busy = false }
        }
    }

    fun chooseMail(request: ExportPayload, recipient: String, consent: DiagnosticConsentReceipt) {
        if (!currentMailMatches(request, recipient, consent)) return
        model.busy = true
        scope.launch {
            try {
                val targets = withContext(Dispatchers.IO) { DiagnosticExports.mailTargets(activity.applicationContext) }
                if (!currentMailMatches(request, recipient, consent)) {
                    model.message = R.string.diagnostics_review_changed
                } else if (targets.isEmpty()) model.message = R.string.diagnostics_no_mail
                else mailRequest = MailRequest(request, recipient, consent, targets)
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { model.message = R.string.diagnostics_no_mail }
            finally { model.busy = false }
        }
    }

    fun launchMail(request: MailRequest, target: MailTarget) {
        if (!currentMailMatches(request.payload, request.recipient, request.consent)) {
            model.message = R.string.diagnostics_review_changed
            return
        }
        model.busy = true
        scope.launch {
            try {
                val outgoing = withContext(Dispatchers.IO) {
                    val file = DiagnosticExports.create(activity.applicationContext, request.payload)
                    DiagnosticExports.mailIntent(activity.applicationContext, target, file, request.recipient, request.payload, request.consent)
                }
                // Recheck after the background ZIP work; a stale chooser must never hand off.
                if (!currentMailMatches(request.payload, request.recipient, request.consent)) {
                    model.message = R.string.diagnostics_review_changed
                    return@launch
                }
                activity.startActivity(outgoing)
                // A launched composer is not evidence of a sent message.
                model.message = R.string.diagnostics_draft_opened
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { model.message = R.string.diagnostics_no_mail }
            finally { model.busy = false }
        }
    }

    fun removeCrash() {
        val id = model.crashId
        if (id == null && model.crashEnabled) return
        model.includeCrash = false
        scope.launch {
            val deleted = withContext(NonCancellable + Dispatchers.IO) {
                runCatching {
                    if (id == null && prefs.crashEnabled) true
                    else DiagnosticCrashStore.discard(activity.applicationContext, id)
                }.getOrDefault(false)
            }
            if (deleted) model.crashId = null else model.message = R.string.diagnostics_delete_failed
        }
    }
    val supportValid = model.support.isBlank() || DiagnosticPrivacy.supportAddress(model.support) != null
    // Export only the exact text visible in the expanded preview, including explicit text redactions.
    val currentPreviewPayload = preview?.let { exact ->
        model.base?.optString("report_id")?.let(DiagnosticPrivacy::safeId)?.let { id ->
            ExportPayload(id, exact, model.screenshot?.png?.takeIf { screenshotAttached })
        }
    }
    val reviewMatches = previewVisible && sameExportPayload(reviewedPayload, currentPreviewPayload)
    val canExport = !model.busy && model.pendingSave == null && reviewMatches
    val unsavedRecipient = model.support.trim() != model.savedSupport
    val mailAllowed = !unsavedRecipient && DiagnosticConsent.mailAllowed(model.savedSupport)
    // Consent never persists across recreation; any change to the exact report or recipient
    // invalidates a pending confirmation. The receipt also binds the full payload digest.
    LaunchedEffect(preview, model.screenshot, screenshotAttached, model.savedSupport, model.support, previewVisible) {
        consentChecked = false
        ownDataChecked = false
        confirm = null
        if (mailRequest != null) mailRequest = null
        // Do not retain a removed screenshot's previous review copy in memory.
        // If the live report changed while displayed, require opening a fresh exact review.
        if (!previewVisible || !sameExportPayload(reviewedPayload, payload())) {
            reviewedPayload = null
            previewVisible = false
        }
    }

    Scaffold(topBar = {
        TopAppBar(title = { Text(stringResource(R.string.diagnostics_title)) }, navigationIcon = {
            TextButton(onClick = { activity.finish() }) { Text(stringResource(R.string.diagnostics_back)) }
        })
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.diagnostics_privacy), style = MaterialTheme.typography.bodyLarge)
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(stringResource(R.string.diagnostics_options), style = MaterialTheme.typography.titleMedium)
                    val shakeLabel = stringResource(R.string.diagnostics_shake)
                    ListItem(headlineContent = { Text(shakeLabel) },
                        supportingContent = { Text(stringResource(if (hasAccelerometer) R.string.diagnostics_shake_help else R.string.diagnostics_no_accelerometer)) },
                        trailingContent = {
                            Switch(checked = model.shakeEnabled && hasAccelerometer, enabled = hasAccelerometer && !model.busy && model.initialized,
                                modifier = Modifier.semantics { contentDescription = shakeLabel },
                                onCheckedChange = { value -> model.shakeEnabled = value; prefs.shakeEnabled = value })
                        })
                    HorizontalDivider()
                    val crashLabel = stringResource(R.string.diagnostics_crash_toggle)
                    ListItem(headlineContent = { Text(crashLabel) },
                        supportingContent = { Text(stringResource(R.string.diagnostics_crash_help)) },
                        trailingContent = {
                            Switch(checked = model.crashEnabled, enabled = !model.busy && model.initialized,
                                modifier = Modifier.semantics { contentDescription = crashLabel }, onCheckedChange = { value ->
                                model.crashEnabled = value
                                prefs.crashEnabled = value
                                if (!value) {
                                    model.base = model.base?.let { JSONObject(it.toString()).apply { remove("previous_session_events") } }
                                    removeCrash(); previewVisible = false
                                }
                            })
                        })
                    OutlinedTextField(value = model.support, onValueChange = { model.support = it.take(254) },
                        label = { Text(stringResource(R.string.diagnostics_support_address)) },
                        supportingText = { Text(stringResource(R.string.diagnostics_support_help)) },
                        singleLine = true, isError = !supportValid, enabled = !model.busy,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), modifier = Modifier.fillMaxWidth())
                    OutlinedButton(enabled = supportValid && !model.busy && model.support.trim() != model.savedSupport,
                        onClick = {
                            prefs.supportEmail = model.support.trim()
                            model.savedSupport = prefs.supportEmail
                            model.support = model.savedSupport
                            model.message = R.string.diagnostics_recipient_saved
                        }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.diagnostics_save_address)) }
                }
            }
            Text(stringResource(R.string.diagnostics_report_title), style = MaterialTheme.typography.titleLarge)
            model.base?.let { report ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.diagnostics_report_summary), style = MaterialTheme.typography.titleMedium)
                        val reportId = DiagnosticPrivacy.safeId(report.optString("report_id"))
                        if (reportId != null) Text(stringResource(R.string.diagnostics_report_identifier, reportId),
                            style = MaterialTheme.typography.bodySmall)
                        report.optJSONObject("app")?.optString("version_name")?.takeIf { it.isNotBlank() }?.let {
                            Text(stringResource(R.string.diagnostics_summary_version, it), style = MaterialTheme.typography.bodyMedium)
                        }
                        report.optJSONObject("device")?.optString("android_release")?.takeIf { it.isNotBlank() }?.let {
                            Text(stringResource(R.string.diagnostics_summary_android, it), style = MaterialTheme.typography.bodyMedium)
                        }
                        Text(stringResource(R.string.diagnostics_consent_scope,
                            stringResource(if (model.includeCrash && model.crashId != null) R.string.diagnostics_scope_yes else R.string.diagnostics_scope_no),
                            stringResource(if (sanitized.isNotEmpty()) R.string.diagnostics_scope_yes else R.string.diagnostics_scope_no),
                            stringResource(if (screenshotAttached) R.string.diagnostics_scope_yes else R.string.diagnostics_scope_no)),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (!structuredOnly && model.crashId != null) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val label = stringResource(R.string.diagnostics_include_crash)
                            Checkbox(checked = model.includeCrash, enabled = !model.busy,
                                modifier = Modifier.semantics { contentDescription = label }, onCheckedChange = {
                                model.includeCrash = it
                                previewVisible = false
                            })
                            Text(label)
                        }
                        TextButton(enabled = !model.busy, onClick = { discardCrash = true }) {
                            Text(stringResource(R.string.diagnostics_delete_crash))
                        }
                    }
                }
            }
            if (!structuredOnly) {
            OutlinedTextField(value = model.description, onValueChange = {
                model.description = it.take(2000); previewVisible = false
            }, label = { Text(stringResource(R.string.diagnostics_description)) },
                supportingText = { Text(stringResource(R.string.diagnostics_description_help)) },
                minLines = 3, enabled = !model.busy, modifier = Modifier.fillMaxWidth())
            if (model.description.isNotBlank()) {
                Text(stringResource(R.string.diagnostics_redacted_preview), style = MaterialTheme.typography.labelLarge)
                SelectionContainer { Text(sanitized.ifEmpty { stringResource(R.string.diagnostics_empty_description) }) }
            }
            OutlinedButton(enabled = !model.busy, onClick = {
                runCatching { pickImage.launch("image/*") }.onFailure { model.message = R.string.diagnostics_image_failed }
            }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.diagnostics_add_image)) }
            model.screenshot?.let { image ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.diagnostics_image_warning))
                        Image(bitmap = image.preview.asImageBitmap(), contentDescription = stringResource(R.string.diagnostics_image_preview),
                            modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val label = stringResource(R.string.diagnostics_attach_image)
                            Checkbox(checked = screenshotAttached, enabled = !model.busy,
                                modifier = Modifier.semantics { contentDescription = label }, onCheckedChange = {
                                model.includeScreenshot = it; previewVisible = false
                            })
                            Text(label)
                        }
                        TextButton(enabled = !model.busy, onClick = {
                            model.screenshot = null; model.includeScreenshot = false; previewVisible = false
                        }) { Text(stringResource(R.string.diagnostics_remove_image)) }
                    }
                }
            }
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.diagnostics_step_review), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.diagnostics_review_help), style = MaterialTheme.typography.bodyMedium)
            if (preview != null) {
                OutlinedButton(enabled = !model.busy, onClick = {
                    if (previewVisible) {
                        previewVisible = false
                        reviewedPayload = null
                    } else {
                        // Snapshot before displaying; no edited content can silently inherit review.
                        val exact = payload()
                        reviewedPayload = exact?.copy(screenshotPng = exact.screenshotPng?.copyOf())
                        previewVisible = exact != null
                    }
                },
                    modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(if (previewVisible) R.string.diagnostics_hide_preview else R.string.diagnostics_show_preview))
                }
                if (previewVisible) {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                            SelectionContainer {
                                Text(preview, modifier = Modifier.padding(12.dp).testTag("diagnostics_exact_preview"), fontFamily = FontFamily.Monospace,
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            } else if (!model.initialized) {
                Text(stringResource(R.string.diagnostics_loading))
            } else {
                Text(stringResource(R.string.diagnostics_collect_total_failed), color = MaterialTheme.colorScheme.error)
                OutlinedButton(enabled = !model.busy, onClick = {
                    model.initialized = false
                    model.message = null
                    previewVisible = false
                    model.collectAttempt++
                }) { Text(stringResource(R.string.diagnostics_collect_retry)) }
            }
                }
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.diagnostics_step_export), style = MaterialTheme.typography.titleMedium)
                    val exportHint = when {
                        model.busy || model.pendingSave != null -> R.string.diagnostics_export_busy
                        preview == null && !model.initialized -> R.string.diagnostics_loading
                        preview == null -> R.string.diagnostics_collect_total_failed
                        !reviewMatches -> R.string.diagnostics_export_review_required
                        else -> R.string.diagnostics_export_review_ready
                    }
                    Text(stringResource(exportHint), style = MaterialTheme.typography.bodyMedium)
                    if (!mailAllowed) Text(stringResource(
                        if (unsavedRecipient) R.string.diagnostics_save_recipient_first
                        else if (model.savedSupport.isBlank()) R.string.diagnostics_no_recipient
                        else if (!DiagnosticConsent.EXTERNAL_MAIL_AVAILABLE) R.string.diagnostics_mail_policy_pending
                        else R.string.diagnostics_mail_recipient_unapproved
                    ), style = MaterialTheme.typography.bodySmall)
                    Button(enabled = canExport && mailAllowed,
                        modifier = Modifier.fillMaxWidth(), onClick = {
                            consentChecked = false
                            ownDataChecked = false
                            confirm = ExportAction.MAIL
                        }) { Text(stringResource(R.string.diagnostics_compose_mail)) }
                    OutlinedButton(enabled = canExport, modifier = Modifier.fillMaxWidth(),
                        onClick = { confirm = ExportAction.SAVE }) { Text(stringResource(R.string.diagnostics_save_zip)) }
                    Text(stringResource(R.string.diagnostics_retention), style = MaterialTheme.typography.bodySmall)
                }
            }
            model.message?.takeUnless { it == R.string.diagnostics_collect_total_failed }?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.onSurface) }
        }
    }
    confirm?.let { action ->
        val isMail = action == ExportAction.MAIL
        val request = payload()
        val recipient = model.savedSupport
        var linkFailed by remember(action) { mutableStateOf(false) }
        val dismiss = { consentChecked = false; ownDataChecked = false; confirm = null }
        AlertDialog(onDismissRequest = dismiss,
            title = { Text(stringResource(if (isMail) R.string.diagnostics_consent_title else R.string.diagnostics_confirm_title)) },
            text = {
                Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (isMail) {
                        Text(stringResource(R.string.diagnostics_confirm_mail, recipient))
                        Text(stringResource(R.string.diagnostics_consent_scope,
                            stringResource(if (model.includeCrash && model.crashId != null) R.string.diagnostics_scope_yes else R.string.diagnostics_scope_no),
                            stringResource(if (sanitized.isNotEmpty()) R.string.diagnostics_scope_yes else R.string.diagnostics_scope_no),
                            stringResource(if (screenshotAttached) R.string.diagnostics_scope_yes else R.string.diagnostics_scope_no)),
                            style = MaterialTheme.typography.bodyMedium)
                        Text(stringResource(R.string.diagnostics_consent_warning), style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = {
                            runCatching {
                                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(DiagnosticConsent.DOCUMENT_URL)))
                            }.onFailure { linkFailed = true }
                        }) { Text(stringResource(R.string.diagnostics_consent_link)) }
                        if (linkFailed) Text(stringResource(R.string.diagnostics_consent_link_failed),
                            color = MaterialTheme.colorScheme.error)
                        val ownDataLabel = stringResource(R.string.diagnostics_test_data_check)
                        Row(Modifier.fillMaxWidth().toggleable(value = ownDataChecked, role = Role.Checkbox,
                            onValueChange = { ownDataChecked = it }),
                            verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = ownDataChecked, onCheckedChange = null)
                            Text(ownDataLabel, Modifier.padding(start = 8.dp))
                        }
                        val label = stringResource(R.string.diagnostics_consent_check)
                        Row(Modifier.fillMaxWidth().toggleable(value = consentChecked, role = Role.Checkbox,
                            onValueChange = { consentChecked = it }),
                            verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = consentChecked, onCheckedChange = null)
                            Text(label, Modifier.padding(start = 8.dp))
                        }
                    } else {
                        Text(stringResource(R.string.diagnostics_confirm_save))
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = canExport && request != null &&
                    (!isMail || (mailAllowed && ownDataChecked && consentChecked && !linkFailed)), onClick = {
                    val exact = payload() ?: return@TextButton
                    if (!canExport || !currentReviewMatches(exact) || !model.savedSupport.equals(recipient)) return@TextButton
                    if (isMail && unsavedRecipient) return@TextButton
                    if (isMail) {
                        val snapshot = exact.copy(screenshotPng = exact.screenshotPng?.copyOf())
                        val receipt = DiagnosticConsent.accept(snapshot, recipient, consentChecked, ownDataChecked)
                            ?: return@TextButton
                        dismiss()
                        chooseMail(snapshot, recipient, receipt)
                    } else {
                        dismiss()
                        prepareSave(exact)
                    }
                }) { Text(stringResource(R.string.diagnostics_continue)) }
            },
            dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.diagnostics_cancel)) } })
    }
    mailRequest?.let { request ->
        AlertDialog(onDismissRequest = { mailRequest = null },
            title = { Text(stringResource(R.string.diagnostics_choose_client)) },
            text = {
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    request.targets.forEach { target ->
                        TextButton(modifier = Modifier.fillMaxWidth(), onClick = {
                            mailRequest = null
                            launchMail(request, target)
                        }) { Text(target.label) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { mailRequest = null }) { Text(stringResource(R.string.diagnostics_cancel)) } })
    }
    if (discardCrash) {
        AlertDialog(onDismissRequest = { discardCrash = false },
            title = { Text(stringResource(R.string.diagnostics_delete_crash)) },
            text = { Text(stringResource(R.string.diagnostics_delete_crash_help)) },
            confirmButton = {
                TextButton(onClick = { discardCrash = false; removeCrash(); previewVisible = false }) {
                    Text(stringResource(R.string.diagnostics_discard))
                }
            }, dismissButton = { TextButton(onClick = { discardCrash = false }) { Text(stringResource(R.string.diagnostics_cancel)) } })
    }
}
