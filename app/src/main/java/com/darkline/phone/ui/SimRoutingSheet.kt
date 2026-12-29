// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.telecom.PhoneAccountHandle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.darkline.phone.R
import com.darkline.phone.telecom.DialAccount
import com.darkline.phone.telecom.DialerTelecom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** User-defined global/default or exact-contact route and local aliases.
 * Opening the sheet reads local settings only; no permission request or call occurs. */
@Composable
internal fun SimRoutingSheet(
    accounts: List<DialAccount>,
    lookupKey: String? = null,
    number: String? = null,
    region: String? = null,
    onChanged: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val store = remember(app) { SimPreferenceStore(app) }
    val contactMode = number != null
    val validContact = lookupKey != null && lookupKey.isNotBlank() && lookupKey.length <= 512 &&
        lookupKey.none { it.isISOControl() } && number?.let { strictCanonicalNumber(it, region) } != null
    val handles = accounts.map { it.handle }
    var loaded by remember(lookupKey, number, region) { mutableStateOf(false) }
    var readable by remember(lookupKey, number, region) { mutableStateOf(true) }
    var selected by remember(lookupKey, number, region) { mutableStateOf<SimPreference?>(null) }
    var aliases by remember { mutableStateOf<Map<PhoneAccountHandle, SimAlias>>(emptyMap()) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var reload by remember { mutableStateOf(0) }
    var editAlias by remember { mutableStateOf<PhoneAccountHandle?>(null) }

    LaunchedEffect(lookupKey, number, region, handles, reload) {
        val result = withContext(Dispatchers.IO) {
            val ok = store.isReadable()
            val current = if (contactMode) store.contact(lookupKey, number.orEmpty(), region) else store.global()
            val display = handles.mapNotNull { h -> store.alias(h)?.let { h to it } }.toMap()
            Triple(ok, current, display)
        }
        readable = result.first
        selected = result.second
        aliases = result.third
        loaded = true
    }

    fun commit() {
        if (!loaded || !readable || busy || (contactMode && !validContact)) return
        val choice = selected
        val selectedHandle = if (choice?.mode == SimPreferenceMode.SPECIFIC)
            accounts.map { it.handle }.filter {
                runCatching { simAccountFingerprint(it) == choice.fingerprint }.getOrDefault(false)
            }.distinct().singleOrNull() else null
        if (choice?.mode == SimPreferenceMode.SPECIFIC && selectedHandle == null) { failed = true; return }
        busy = true
        failed = false
        scope.launch {
            try {
                val ok = withContext(Dispatchers.IO) {
                    // The phone account list can change while the sheet is open.
                    if (selectedHandle != null && DialerTelecom.accounts(app).none { it.handle == selectedHandle })
                        return@withContext false
                    if (contactMode) {
                        if (choice == null) store.clearContact(lookupKey, number.orEmpty(), region)
                        else store.setContact(lookupKey, number.orEmpty(), region, choice.mode, selectedHandle)
                    } else if (choice != null) store.setGlobal(choice.mode, selectedHandle) else false
                }
                if (ok) { onChanged(); onDismiss() } else failed = true
            } finally { busy = false }
        }
    }

    val activeChoice = selected
    val unavailableChoice = activeChoice?.mode == SimPreferenceMode.SPECIFIC &&
        accounts.none { simAccountFingerprint(it.handle) == activeChoice?.fingerprint }
    val editing = editAlias
    if (editing != null) {
        val line = accounts.firstOrNull { it.handle == editing }
        var label by remember(editing) { mutableStateOf(aliases[editing]?.label.orEmpty()) }
        var color by remember(editing) { mutableStateOf(aliases[editing]?.colorIndex ?: 0) }
        val labelValid = label.trim().isNotBlank() && label.trim().length <= 40 && label.none { it.isISOControl() }
        fun saveAlias(remove: Boolean) {
            if (busy || line == null) return
            busy = true
            failed = false
            scope.launch {
                try {
                    val ok = withContext(Dispatchers.IO) {
                        DialerTelecom.accounts(app).any { it.handle == editing } &&
                            if (remove) store.clearAlias(editing) else store.setAlias(editing, label, color)
                    }
                    if (ok) { editAlias = null; reload++; onChanged() } else failed = true
                } finally { busy = false }
            }
        }
        AlertDialog(
            onDismissRequest = { if (!busy) { editAlias = null; failed = false } },
            title = { Text(stringResource(R.string.data12_alias_title)) },
            text = {
                Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(line?.label ?: stringResource(R.string.data12_line_unavailable))
                    OutlinedTextField(label, { label = it.take(40) }, singleLine = true,
                        label = { Text(stringResource(R.string.data12_alias_name)) },
                        enabled = !busy && line != null, modifier = Modifier.fillMaxWidth())
                    Text(stringResource(R.string.data12_alias_color))
                    for (index in 0..7) SimChoice(stringResource(R.string.data12_alias_accent, index + 1),
                        color == index, !busy && line != null) { color = index }
                    if (editing in aliases) TextButton(enabled = !busy && line != null,
                        onClick = { saveAlias(remove = true) }) { Text(stringResource(R.string.data12_alias_reset)) }
                    if (busy) CircularProgressIndicator()
                    if (failed) Text(stringResource(R.string.data12_sim_failed), color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = { Button(enabled = !busy && line != null && labelValid, onClick = { saveAlias(false) }) {
                Text(stringResource(R.string.data12_save))
            } },
            dismissButton = { TextButton(enabled = !busy, onClick = { editAlias = null; failed = false }) {
                Text(stringResource(R.string.data12_cancel))
            } },
        )
        return
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(if (contactMode) R.string.data12_sim_contact_title else R.string.data12_sim_global_title)) },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.data12_sim_note), style = MaterialTheme.typography.bodySmall)
                if (!loaded) CircularProgressIndicator()
                else if (!readable) Text(stringResource(R.string.data12_sim_unreadable), color = MaterialTheme.colorScheme.error)
                else if (contactMode && !validContact) Text(stringResource(R.string.data12_sim_contact_unavailable))
                else {
                    if (contactMode) {
                        Text(number.orEmpty(), style = MaterialTheme.typography.titleMedium)
                        SimChoice(stringResource(R.string.data12_sim_inherit), activeChoice == null, !busy) { selected = null }
                    }
                    SimChoice(stringResource(R.string.data12_sim_ask), activeChoice?.mode == SimPreferenceMode.ASK,
                        !busy) { selected = SimPreference(SimPreferenceMode.ASK) }
                    SimChoice(stringResource(R.string.data12_sim_system), activeChoice?.mode == SimPreferenceMode.SYSTEM,
                        !busy) { selected = SimPreference(SimPreferenceMode.SYSTEM) }
                    for (account in accounts) {
                        val fingerprint = simAccountFingerprint(account.handle)
                        val alias = aliases[account.handle]
                        val display = if (alias == null) account.label else "${alias.label} · ${account.label}"
                        SimChoice(display, activeChoice?.fingerprint == fingerprint, !busy) {
                            selected = SimPreference(SimPreferenceMode.SPECIFIC, fingerprint)
                        }
                        if (!contactMode) TextButton(enabled = !busy,
                            onClick = { failed = false; editAlias = account.handle }) {
                            Text(stringResource(R.string.data12_alias_edit, account.label))
                        }
                    }
                    if (accounts.isEmpty()) Text(stringResource(R.string.data12_sim_no_lines))
                    if (unavailableChoice) Text(stringResource(R.string.data12_sim_missing_saved),
                        color = MaterialTheme.colorScheme.error)
                }
                if (busy) CircularProgressIndicator()
                if (failed) Text(stringResource(R.string.data12_sim_failed), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            Button(enabled = loaded && readable && !busy && (!contactMode || validContact) &&
                !unavailableChoice && (contactMode || activeChoice != null), onClick = ::commit) {
                Text(stringResource(R.string.data12_save))
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) {
            Text(stringResource(R.string.data12_cancel))
        } },
    )
}

@Composable
private fun SimChoice(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
        .padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, enabled = enabled, onClick = null)
        Text(label, modifier = Modifier.weight(1f).padding(start = 8.dp))
    }
}
