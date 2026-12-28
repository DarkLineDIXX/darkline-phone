// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.diagnostics

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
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
        setContent { DarkLinePhoneTheme { DiagnosticsScreen(this, model, origin) } }
    }

    companion object {
        @JvmStatic fun open(context: Context) { open(context, ReportOrigin.MANUAL) }
        @JvmStatic fun openAfterError(context: Context) {
            DiagnosticRuntime.event(DiagnosticEvent.HANDLED_ERROR)
            open(context, ReportOrigin.HANDLED_ERROR)
        }
        internal fun open(context: Context, origin: ReportOrigin): Boolean = runCatching {
            context.startActivity(Intent(context, DiagnosticsActivity::class.java).putExtra("origin", origin.name).apply {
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
    var crashEnabled by mutableStateOf(true)
    var support by mutableStateOf("")
    var savedSupport by mutableStateOf("")
    var initialized by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var message by mutableStateOf<Int?>(null)
    var pendingSave: File? = null
}

private enum class ExportAction { MAIL, SAVE }
private data class MailRequest(val payload: ExportPayload, val recipient: String, val targets: List<MailTarget>)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DiagnosticsScreen(activity: DiagnosticsActivity, model: DiagnosticViewModel, origin: ReportOrigin) {
    val scope = rememberCoroutineScope()
    val prefs = remember { DiagnosticPreferences(activity) }
    val hasAccelerometer = remember { DiagnosticsCollector.hasAccelerometer(activity) }
    var confirm by remember { mutableStateOf<ExportAction?>(null) }
    var mailRequest by remember { mutableStateOf<MailRequest?>(null) }
    var discardCrash by remember { mutableStateOf(false) }
    var previewVisible by remember { mutableStateOf(false) }

    LaunchedEffect(model) {
        if (!model.initialized) {
            model.shakeEnabled = prefs.shakeEnabled
            model.crashEnabled = prefs.crashEnabled
            model.savedSupport = prefs.supportEmail
            model.support = model.savedSupport
            DiagnosticRuntime.event(DiagnosticEvent.REPORT_OPEN)
            try {
                val result = withContext(Dispatchers.IO) {
                    runCatching { DiagnosticExports.clean(activity.applicationContext) }
                    val crash = if (prefs.crashEnabled) runCatching { DiagnosticCrashStore.read(activity.applicationContext) }.getOrNull() else null
                    val data = runCatching { DiagnosticsCollector.collect(activity.applicationContext, origin, crash) }
                        .getOrElse { DiagnosticsCollector.minimal(origin, crash) }
                    data to crash?.id
                }
                model.base = result.first
                model.crashId = result.second
                model.includeCrash = result.second != null
                if (result.first.has("collection_error")) model.message = R.string.diagnostics_collect_failed
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                model.message = R.string.diagnostics_collect_failed
            }
            model.initialized = true
        }
    }
    val screenshotAttached = model.includeScreenshot && model.screenshot != null
    val sanitized = remember(model.description) { DiagnosticPrivacy.redactDescription(model.description) }
    val preview = remember(model.base, model.includeCrash, sanitized, screenshotAttached) {
        model.base?.let { base ->
            JSONObject(base.toString()).apply {
                if (!model.includeCrash) remove("crash")
                if (sanitized.isNotEmpty()) put("user_description", sanitized)
                put("screenshot_attached", screenshotAttached)
            }.toString(2)
        }
    }

    fun payload(): ExportPayload? {
        val exact = preview ?: return null
        val id = model.base?.optString("report_id")?.let(DiagnosticPrivacy::safeId) ?: return null
        return ExportPayload(id, exact, model.screenshot?.png?.takeIf { screenshotAttached })
    }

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

    fun chooseMail(request: ExportPayload, recipient: String) {
        model.busy = true
        scope.launch {
            try {
                val targets = withContext(Dispatchers.IO) { DiagnosticExports.mailTargets(activity.applicationContext) }
                if (targets.isEmpty()) model.message = R.string.diagnostics_no_mail
                else mailRequest = MailRequest(request, recipient, targets)
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { model.message = R.string.diagnostics_no_mail }
            finally { model.busy = false }
        }
    }

    fun launchMail(request: MailRequest, target: MailTarget) {
        model.busy = true
        scope.launch {
            try {
                val outgoing = withContext(Dispatchers.IO) {
                    val file = DiagnosticExports.create(activity.applicationContext, request.payload)
                    DiagnosticExports.mailIntent(activity.applicationContext, target, file, request.recipient, request.payload.reportId)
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
    val canExport = !model.busy && model.pendingSave == null && preview != null && previewVisible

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
                                if (!value) { removeCrash(); previewVisible = false }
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
            if (model.crashId != null) {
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
            if (preview != null) {
                OutlinedButton(enabled = !model.busy, onClick = { previewVisible = !previewVisible },
                    modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(if (previewVisible) R.string.diagnostics_hide_preview else R.string.diagnostics_show_preview))
                }
                if (previewVisible) {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                            SelectionContainer {
                                Text(preview, modifier = Modifier.padding(12.dp), fontFamily = FontFamily.Monospace,
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            } else if (!model.initialized) {
                Text(stringResource(R.string.diagnostics_loading))
            }
            Text(stringResource(R.string.diagnostics_retention), style = MaterialTheme.typography.bodySmall)
            if (model.savedSupport.isBlank()) Text(stringResource(R.string.diagnostics_no_recipient),
                style = MaterialTheme.typography.bodySmall)
            model.message?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.onSurface) }
            Button(enabled = canExport && model.savedSupport.isNotBlank(),
                modifier = Modifier.fillMaxWidth(), onClick = { confirm = ExportAction.MAIL }) {
                Text(stringResource(R.string.diagnostics_compose_mail))
            }
            OutlinedButton(enabled = canExport, modifier = Modifier.fillMaxWidth(),
                onClick = { confirm = ExportAction.SAVE }) { Text(stringResource(R.string.diagnostics_save_zip)) }
        }
    }
    confirm?.let { action ->
        AlertDialog(onDismissRequest = { confirm = null },
            title = { Text(stringResource(R.string.diagnostics_confirm_title)) },
            text = {
                Text(if (action == ExportAction.MAIL)
                    stringResource(R.string.diagnostics_confirm_mail, model.savedSupport)
                else stringResource(R.string.diagnostics_confirm_save))
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    val request = payload() ?: return@TextButton
                    if (action == ExportAction.MAIL) chooseMail(request, model.savedSupport) else prepareSave(request)
                }) { Text(stringResource(R.string.diagnostics_continue)) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.diagnostics_cancel)) } })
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
