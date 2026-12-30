// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.quickreply

import android.app.Activity
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.darkline.phone.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QuickReplyEditor(activity: Activity, onBack: () -> Unit) {
    val context = activity.applicationContext
    val scope = rememberCoroutineScope()
    var values by remember { mutableStateOf(emptyList<ReplyTemplate>()) }
    var contacts by remember { mutableStateOf(emptyList<ReplyContact>()) }
    var draft by remember { mutableStateOf<ReplyTemplate?>(null) }
    var ready by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<Int?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    var confirmLock by remember { mutableStateOf(false) }
    var personalLock by remember { mutableStateOf(false) }
    fun leave() { if (!busy) { if (draft != null) draft = null else onBack() } }
    BackHandler { leave() }
    DisposableEffect(activity) {
        val window = activity.window
        val secure = (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { if (!secure) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
    LaunchedEffect(context) {
        val loaded = withContext(Dispatchers.IO) { runCatching { QuickReplyStore.load(context) } }
        contacts = withContext(Dispatchers.IO) { QuickReplyStore.contacts(context) }
        personalLock = QuickReplyStore.allowPersonalLinksOnLock(context)
        loaded.onSuccess { values = it }.onFailure { error = true }
        ready = true
    }
    fun persist(next: List<ReplyTemplate>, closeDraft: Boolean = false) {
        if (busy || error || QuickReplyPolicy.normalizeAll(next) == null) return
        busy = true
        scope.launch {
            try {
                val ok = withContext(Dispatchers.IO) { runCatching { QuickReplyStore.save(context, next) }.getOrDefault(false) }
                if (ok) { values = requireNotNull(QuickReplyPolicy.normalizeAll(next)); if (closeDraft) draft = null }
                status = if (ok) R.string.quick_reply_saved else R.string.quick_reply_save_error
            } finally { busy = false }
        }
    }
    fun setLock(value: Boolean) {
        busy = true
        scope.launch {
            try {
                val ok = withContext(Dispatchers.IO) { runCatching { QuickReplyStore.setAllowPersonalLinksOnLock(context, value) }.getOrDefault(false) }
                personalLock = QuickReplyStore.allowPersonalLinksOnLock(context)
                status = if (ok) R.string.quick_reply_saved else R.string.quick_reply_save_error
            } finally { busy = false }
        }
    }
    fun reset() {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val ok = withContext(Dispatchers.IO) { runCatching { QuickReplyStore.reset(context) }.getOrDefault(false) }
                if (ok) { values = QuickReplyStore.defaults(context); error = false; draft = null }
                status = if (ok) R.string.quick_reply_saved else R.string.quick_reply_save_error
            } finally { busy = false }
        }
    }
    fun move(index: Int, by: Int) {
        val target = index + by
        if (target !in values.indices) return
        persist(values.toMutableList().apply { add(target, removeAt(index)) })
    }

    Column(Modifier.fillMaxSize().systemBarsPadding().testTag("quick_reply_editor")) {
        com.darkline.phone.ui.PrismSettingsHeader(stringResource(R.string.quick_reply_title),
            onBack = ::leave, enabled = !busy)
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.quick_reply_explain), style = MaterialTheme.typography.bodyMedium)
        status?.let { Text(stringResource(it), color = if (it == R.string.quick_reply_saved) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.error, modifier = Modifier.testTag("quick_reply_status")) }
        when {
            !ready -> Text(stringResource(R.string.quick_reply_loading))
            error -> Text(stringResource(R.string.quick_reply_read_error), color = MaterialTheme.colorScheme.error)
            else -> {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.quick_reply_lock_title), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            Switch(checked = personalLock, enabled = !busy, onCheckedChange = {
                                if (it) confirmLock = true else setLock(false)
                            }, modifier = Modifier.testTag("quick_reply_lock_opt_in"))
                        }
                        Text(stringResource(R.string.quick_reply_lock_detail), style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (values.isEmpty()) Text(stringResource(R.string.quick_reply_empty))
                values.forEachIndexed { index, template ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(template.body, style = MaterialTheme.typography.bodyLarge)
                            if (template.channels.isNotEmpty()) {
                                val preview = QuickReplyPolicy.resolve(template, contacts)
                                Text(if (preview != null) template.channels.mapNotNull { id -> contacts.firstOrNull { it.id == id }?.label }.joinToString(" · ")
                                else stringResource(R.string.quick_reply_token_unavailable), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                TextButton(enabled = !busy, onClick = { draft = template; status = null }, modifier = Modifier.testTag("quick_reply_edit_$index")) {
                                    Text(stringResource(R.string.quick_reply_edit)) }
                                TextButton(enabled = !busy && index > 0, onClick = { move(index,-1) }) { Text(stringResource(R.string.quick_reply_up)) }
                                TextButton(enabled = !busy && index < values.lastIndex, onClick = { move(index,1) }) { Text(stringResource(R.string.quick_reply_down)) }
                                TextButton(enabled = !busy, onClick = { persist(values.filterIndexed { i,_ -> i != index }) }) { Text(stringResource(R.string.quick_reply_remove)) }
                            }
                        }
                    }
                }
                Button(enabled = !busy && values.size < QuickReplyPolicy.MAX_COUNT, onClick = {
                    draft = ReplyTemplate(QuickReplyStore.newId(), ""); status = null
                }, modifier = Modifier.fillMaxWidth().testTag("quick_reply_add")) { Text(stringResource(R.string.quick_reply_add)) }
            }
        }
        OutlinedButton(enabled = ready && !busy, onClick = { confirmReset = true }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.quick_reply_reset))
        }
        }
    }
    draft?.let { item ->
        val current = values.indexOfFirst { it.id == item.id }
        val normalized = QuickReplyPolicy.normalize(item)
        val next = values.toMutableList().apply { if (current >= 0) this[current] = item else add(item) }
        val valid = normalized != null && QuickReplyPolicy.normalizeAll(next) != null
        val preview = QuickReplyPolicy.resolve(item, contacts)
        AlertDialog(onDismissRequest = { if (!busy) draft = null },
            title = { Text(stringResource(R.string.quick_reply_edit)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(value = item.body, onValueChange = { draft = item.copy(body = it.take(QuickReplyPolicy.MAX_LENGTH)) },
                        label = { Text(stringResource(R.string.quick_reply_text_label)) }, minLines = 2, maxLines = 4,
                        modifier = Modifier.fillMaxWidth().testTag("quick_reply_text"), enabled = !busy)
                    Text(stringResource(R.string.quick_reply_channels_title), style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        contacts.forEach { contact ->
                            val selected = contact.id in item.channels
                            FilterChip(selected = selected, onClick = {
                                draft = item.copy(channels = if (selected) item.channels - contact.id else item.channels + contact.id)
                            }, enabled = !busy && (selected || item.channels.size < QuickReplyPolicy.MAX_CHANNELS),
                                label = { Text(contact.label + if (contact.address == null) " · " + stringResource(R.string.quick_reply_missing) else "") })
                        }
                        (item.channels - contacts.map { it.id }.toSet()).forEach { missing ->
                            FilterChip(selected = true, onClick = { draft = item.copy(channels = item.channels - missing) },
                                label = { Text(stringResource(R.string.quick_reply_missing)) }, enabled = !busy)
                        }
                    }
                    Text(stringResource(R.string.quick_reply_preview), style = MaterialTheme.typography.titleSmall)
                    Card(Modifier.fillMaxWidth()) {
                        Text(preview ?: stringResource(R.string.quick_reply_token_unavailable),
                            Modifier.padding(12.dp).testTag("quick_reply_preview"),
                            color = if (preview == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                    }
                    Text(stringResource(R.string.quick_reply_count, preview?.length ?: item.body.length, QuickReplyPolicy.MAX_SMS_LENGTH),
                        style = MaterialTheme.typography.labelSmall)
                    if (!valid) Text(stringResource(R.string.quick_reply_invalid), color = MaterialTheme.colorScheme.error)
                    Text(stringResource(R.string.quick_reply_token_help), style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(enabled = valid && !busy, onClick = { persist(next, true) }, modifier = Modifier.testTag("quick_reply_save")) {
                Text(stringResource(R.string.quick_reply_save)) } },
            dismissButton = { TextButton(enabled = !busy, onClick = { draft = null }) { Text(stringResource(R.string.quick_reply_cancel)) } })
    }
    if (confirmReset) AlertDialog(onDismissRequest = { confirmReset = false }, title = { Text(stringResource(R.string.quick_reply_reset)) },
        text = { Text(stringResource(R.string.quick_reply_reset_help)) },
        confirmButton = { TextButton(onClick = { confirmReset = false; reset() }) { Text(stringResource(R.string.quick_reply_reset)) } },
        dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(stringResource(R.string.quick_reply_cancel)) } })
    if (confirmLock) AlertDialog(onDismissRequest = { confirmLock = false }, title = { Text(stringResource(R.string.quick_reply_lock_title)) },
        text = { Text(stringResource(R.string.quick_reply_lock_confirm)) },
        confirmButton = { TextButton(onClick = { confirmLock = false; setLock(true) }) { Text(stringResource(R.string.quick_reply_enable)) } },
        dismissButton = { TextButton(onClick = { confirmLock = false }) { Text(stringResource(R.string.quick_reply_cancel)) } })
}
