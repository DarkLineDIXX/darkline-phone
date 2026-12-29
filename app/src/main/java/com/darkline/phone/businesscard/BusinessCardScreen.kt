// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.businesscard

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Card
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.darkline.phone.R
import com.darkline.phone.telecom.Session
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private data class CardPreview(val fields: Map<CardField, String>, val socials: List<SocialProfile>, val vcard: String)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BusinessCardScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val nfc = remember(activity) { activity?.let(::CardNfc) }
    val scope = rememberCoroutineScope()
    var values by remember { mutableStateOf(emptyMap<CardField, String>()) }
    var saved by remember { mutableStateOf(emptyMap<CardField, String>()) }
    var savedProfile by remember { mutableStateOf(PersonalCardProfile()) }
    var socials by remember { mutableStateOf(emptyList<SocialProfile>()) }
    var selectedSocials by remember { mutableStateOf(emptySet<String>()) }
    var autoNfc by remember { mutableStateOf(false) }
    var confirmSetup by remember { mutableStateOf(false) }
    var socialDraft by remember { mutableStateOf<SocialProfile?>(null) }
    var section by remember { mutableIntStateOf(0) } // edit, choose/share, receive
    var confirmLeave by remember { mutableStateOf(false) }
    fun nonBlank(fields: Map<CardField, String>) = fields.filterValues { it.isNotBlank() }
    var selected by remember { mutableStateOf(emptySet<CardField>()) }
    var ready by remember { mutableStateOf(false) }
    val dirty = ready && (nonBlank(values) != nonBlank(saved) || socials != savedProfile.socials ||
        selected != savedProfile.selectedFields || selectedSocials != savedProfile.selectedSocialIds || autoNfc != savedProfile.autoNfcEnabled)
    val validSocials = SocialLinkCatalog.normalizeAll(socials)
    val normalizedFields = SocialPublicLink.normalizedFields(values)
    val socialValid = normalizedFields != null
    var busy by remember { mutableStateOf(false) }
    var storageError by remember { mutableStateOf(false) }
    var status by remember { mutableIntStateOf(0) }
    var preview by remember { mutableStateOf<CardPreview?>(null) }
    var received by remember { mutableStateOf<String?>(null) }
    var qr by remember { mutableStateOf<Bitmap?>(null) }
    var qrError by remember { mutableStateOf(false) }
    var mode by remember { mutableIntStateOf(0) } // 0 idle, 1 send, 2 read
    var seconds by remember { mutableIntStateOf(0) }
    var expiry by remember { mutableStateOf(0L) }
    val realCall by remember { Session.stream.map { it.calls.isNotEmpty() }.distinctUntilChanged() }.collectAsState(false)
    var refresh by remember { mutableIntStateOf(0) }
    var confirmDelete by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()

    fun stopNfc() {
        nfc?.stop()
        mode = 0
        seconds = 0
        expiry = 0L
    }
    fun back() {
        stopNfc()
        status = 0
        when {
            received != null -> received = null
            preview != null -> preview = null
            busy -> Unit
            dirty -> confirmLeave = true
            else -> onBack()
        }
    }

    fun saveCard(exitAfter: Boolean = false, setupAcknowledged: Boolean = false) {
        if (!ready || busy || storageError || mode != 0 || !socialValid) return
        val saveValues = normalizedFields ?: return
        val socialValues = validSocials ?: return
        val hasSelection = BusinessCard.selected(saveValues, selected).isNotEmpty() || socialValues.any { it.id in selectedSocials }
        if (!savedProfile.shareConfigured && hasSelection && !setupAcknowledged) {
            confirmSetup = true
            return
        }
        val setup = !savedProfile.shareConfigured && hasSelection && setupAcknowledged
        val toSave = PersonalCardProfile(saveValues, socialValues, selected, selectedSocials,
            savedProfile.shareConfigured || setup, (if (setup) true else autoNfc) && hasSelection)
        busy = true
        scope.launch {
            try {
                val success = withContext(Dispatchers.IO) { runCatching { CardStorage.saveProfile(context, toSave) }.getOrDefault(false) }
                if (success) { values = saveValues; saved = saveValues; socials = socialValues; savedProfile = toSave; autoNfc = toSave.autoNfcEnabled }
                status = if (success) R.string.business_card_saved else R.string.business_card_save_failed
                if (success && exitAfter) onBack()
            } finally { busy = false }
        }
    }

    LaunchedEffect(Unit) {
        val stored = withContext(Dispatchers.IO) {
            runCatching { CardStorage.cleanup(context) }
            runCatching { CardStorage.loadProfile(context) }
        }
        stored.onSuccess { profile -> values = profile.fields; saved = profile.fields; savedProfile = profile; socials = profile.socials;
            selected = profile.selectedFields; selectedSocials = profile.selectedSocialIds; autoNfc = profile.autoNfcEnabled }.onFailure {
            storageError = true
            status = R.string.business_card_save_failed
        }
        ready = true
    }
    DisposableEffect(activity, nfc) {
        PersonalCardForeground.suspendAutomatic(activity, true)
        val owner = activity as? LifecycleOwner
        val window = activity?.window
        val wasSecure = window?.attributes?.flags?.and(WindowManager.LayoutParams.FLAG_SECURE) != 0
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    stopNfc()
                    // Do not retain a share-ready snapshot when leaving foreground.
                    preview = null
                    received = null
                }
                Lifecycle.Event.ON_RESUME -> refresh++
                else -> Unit
            }
        }
        owner?.lifecycle?.addObserver(observer)
        onDispose {
            nfc?.stop()
            PersonalCardForeground.suspendAutomatic(activity, false)
            owner?.lifecycle?.removeObserver(observer)
            if (!wasSecure) window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
    LaunchedEffect(realCall) {
        if (realCall) {
            stopNfc(); received = null; preview = null
            status = R.string.business_card_nfc_interrupted
        }
    }
    LaunchedEffect(mode, expiry) {
        if (mode != 0) {
            while (mode != 0) {
                seconds = ((expiry - SystemClock.elapsedRealtime()).coerceAtLeast(0L) + 999L).div(1000L).toInt()
                if (seconds == 0 || (mode == 1 && CardNfcSession.active() == null)) break
                delay(200)
            }
            if (mode != 0) { stopNfc(); status = R.string.business_card_nfc_expired }
        }
    }
    LaunchedEffect(preview) {
        qr = null
        qrError = false
        preview?.let { snapshot ->
            val bitmap = withContext(Dispatchers.Default) {
                runCatching {
                    val matrix = BusinessCard.qr(snapshot.vcard)
                    val pixels = IntArray(matrix.width * matrix.height) { idx ->
                        if (matrix[idx % matrix.width, idx / matrix.width]) android.graphics.Color.BLACK
                        else android.graphics.Color.WHITE
                    }
                    Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
                }.getOrNull()
            }
            qr = bitmap
            qrError = bitmap == null
        }
    }
    LaunchedEffect(preview != null, received != null, section) { scroll.scrollTo(0) }
    BackHandler { back() }

    val usableNfc = remember(refresh, mode, realCall) { nfc?.available == true && !realCall }
    val sendNfc = remember(refresh, mode, realCall) { nfc?.canSend == true && !realCall }
    val selectedValues = BusinessCard.selected(values, selected)
    val selectedLinks = socials.filter { it.id in selectedSocials }.mapNotNull(SocialLinkCatalog::normalize)

    fun openSocial(field: CardField, raw: String) {
        if (realCall || busy || field !in SocialPublicLink.fields) return
        val canonical = SocialPublicLink.normalize(field, raw) ?: return
        stopNfc()
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(canonical)).addCategory(Intent.CATEGORY_BROWSABLE)) }
            .onFailure { status = R.string.business_card_social_open_failed }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(scroll).padding(16.dp).testTag("business_card_screen"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        TextButton(onClick = { back() }) { Text(stringResource(R.string.business_card_back)) }
        Text(stringResource(R.string.business_card_title), style = MaterialTheme.typography.headlineMedium)
        if (status != 0) Text(stringResource(status), color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (preview == null && received == null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(R.string.business_card_mode_edit, R.string.business_card_mode_share, R.string.business_card_mode_receive).forEachIndexed { index, label ->
                    FilterChip(selected = section == index, onClick = { stopNfc(); section = index; status = 0 },
                        enabled = !busy, label = { Text(stringResource(label)) }, modifier = Modifier.weight(1f))
                }
            }
            if (dirty) Text(stringResource(R.string.business_card_unsaved_notice), color = MaterialTheme.colorScheme.primary)
        }

        val incoming = received.takeUnless { realCall }
        val snapshot = preview.takeUnless { realCall }
        when {
            incoming != null -> {
                Text(stringResource(R.string.business_card_received), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.business_card_received_help))
                SelectionContainer { Text(incoming) }
                Button(onClick = {
                    runCatching { CardStorage.shareVcard(context, incoming) }
                        .onFailure { status = R.string.business_card_share_failed }
                }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.business_card_share_vcard)) }
                OutlinedButton(onClick = { received = null; status = 0 }) { Text(stringResource(R.string.business_card_discard)) }
            }
            snapshot != null -> {
                Text(stringResource(R.string.business_card_preview_title), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.business_card_preview_help))
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.testTag("business_card_preview")) {
                        snapshot.socials.forEach { social -> Text(social.name, style = MaterialTheme.typography.labelMedium); Text(social.url, style = MaterialTheme.typography.bodyLarge) }
                        snapshot.fields.forEach { (field, value) ->
                            Text(stringResource(field.label), style = MaterialTheme.typography.labelMedium)
                            Text(value, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
                snapshot.fields.filterKeys { it in SocialPublicLink.fields }.forEach { (field, value) ->
                    TextButton(onClick = { openSocial(field, value) }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.business_card_social_open, stringResource(field.label)))
                    }
                }
                if (CardField.NAME !in snapshot.fields) Text(stringResource(R.string.business_card_generic_name))
                qr?.let { bitmap ->
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Image(bitmap.asImageBitmap(), stringResource(R.string.business_card_qr), Modifier.size(280.dp).testTag("business_card_qr"))
                    }
                    OutlinedButton(onClick = {
                        stopNfc()
                        runCatching { CardStorage.shareQr(context, bitmap) }
                            .onFailure { status = R.string.business_card_share_failed }
                    }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.business_card_share_qr)) }
                }
                if (qrError) Text(stringResource(R.string.business_card_qr_failed))
                Button(onClick = {
                    stopNfc()
                    runCatching { CardStorage.shareVcard(context, snapshot.vcard) }
                        .onFailure { status = R.string.business_card_share_failed }
                }, modifier = Modifier.fillMaxWidth().testTag("business_card_share_vcard")) { Text(stringResource(R.string.business_card_share_vcard)) }
                if (mode == 1) {
                    Text(stringResource(R.string.business_card_nfc_send_active, seconds))
                    OutlinedButton(onClick = { stopNfc() }) { Text(stringResource(R.string.business_card_stop_nfc)) }
                } else {
                    OutlinedButton(enabled = sendNfc, onClick = {
                        if (nfc?.startSend(snapshot.vcard) == true) {
                            expiry = SystemClock.elapsedRealtime() + 60_000L
                            mode = 1
                            status = 0
                        } else status = R.string.business_card_nfc_failed
                    }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.business_card_send_nfc)) }
                }
                if (!sendNfc) Text(stringResource(R.string.business_card_nfc_unavailable))
                Text(stringResource(R.string.business_card_nfc_send_help), style = MaterialTheme.typography.bodySmall)
            }
            else -> {
                if (section == 2) {
                    Text(stringResource(R.string.business_card_received_help))
                if (mode == 2) {
                    Text(stringResource(R.string.business_card_nfc_read_active, seconds))
                    OutlinedButton(onClick = { stopNfc() }) { Text(stringResource(R.string.business_card_stop_nfc)) }
                } else {
                    OutlinedButton(enabled = usableNfc, onClick = {
                        if (nfc?.startRead { card ->
                            mode = 0
                            seconds = 0
                            expiry = 0L
                            if (card == null) status = R.string.business_card_nfc_failed
                            else { received = card; status = 0 }
                        } == true) {
                            expiry = SystemClock.elapsedRealtime() + 60_000L
                            mode = 2
                            status = 0
                        } else status = R.string.business_card_nfc_failed
                    }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.business_card_receive_nfc)) }
                    if (!usableNfc) Text(stringResource(R.string.business_card_nfc_unavailable))
                }
                Text(stringResource(R.string.business_card_nfc_send_help), style = MaterialTheme.typography.bodySmall)
                } else {
                Text(stringResource(R.string.business_card_local_help))
                Text(stringResource(R.string.business_card_select_help), color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (selected.isNotEmpty() || selectedSocials.isNotEmpty()) TextButton(onClick = { selected = emptySet(); selectedSocials = emptySet() }) { Text(stringResource(R.string.business_card_clear_selection)) }
                Button(enabled = ready && !storageError && (selectedValues.isNotEmpty() || selectedLinks.isNotEmpty()) && !busy && mode == 0 && !realCall,
                    onClick = {
                        runCatching { CardPreview(selectedValues, selectedLinks, BusinessCard.vcard(selectedValues, selectedLinks)) }
                            .onSuccess { preview = it; status = 0 }
                            .onFailure { status = R.string.business_card_too_large }
                    }, modifier = Modifier.fillMaxWidth().testTag("business_card_open_preview")) {
                    Text(stringResource(R.string.business_card_open_preview))
                }

                CardField.entries.forEach { field ->
                    val value = values[field].orEmpty()
                    val social = field in SocialPublicLink.fields
                    val canonical = if (social) SocialPublicLink.normalize(field, value) else null
                    val invalid = social && value.isNotBlank() && canonical == null
                    if (section == 1 && value.isBlank()) return@forEach
                    val includeLabel = stringResource(R.string.business_card_include_field, stringResource(field.label))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = field in selected,
                            onCheckedChange = { checked -> selected = if (checked) selected + field else selected - field },
                            enabled = ready && value.isNotBlank() && !invalid && !busy && mode == 0,
                            modifier = Modifier.testTag("business_card_select_${field.name}").semantics { contentDescription = includeLabel }
                        )
                        if (section == 1) Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                            Text(stringResource(field.label), style = MaterialTheme.typography.labelMedium)
                            Text(canonical ?: value, style = MaterialTheme.typography.bodyLarge)
                            if (canonical != null) TextButton(onClick = { openSocial(field, value) }, enabled = !busy && !realCall) {
                                Text(stringResource(R.string.business_card_social_open, stringResource(field.label)))
                            }
                            if (invalid) Text(stringResource(R.string.business_card_social_invalid), color = MaterialTheme.colorScheme.error)
                        } else OutlinedTextField(
                            value = value,
                            onValueChange = { changed ->
                                values = values + (field to changed.take(field.maxLength))
                                if (changed.isBlank() || (social && SocialPublicLink.normalize(field, changed) == null)) selected = selected - field
                            },
                            label = { Text(stringResource(field.label)) },
                            isError = invalid,
                            supportingText = if (social) { {
                                Text(if (invalid) stringResource(R.string.business_card_social_invalid) else canonical ?: stringResource(when(field) {
                                    CardField.TELEGRAM -> R.string.business_card_telegram_help
                                    CardField.WHATSAPP -> R.string.business_card_whatsapp_help
                                    CardField.INSTAGRAM -> R.string.business_card_instagram_help
                                    CardField.FACEBOOK -> R.string.business_card_facebook_help
                                    else -> R.string.business_card_social_invalid
                                }))
                            } } else null,
                            enabled = ready && !busy && !storageError && mode == 0,
                            singleLine = field != CardField.NOTE && field != CardField.ADDRESS,
                            maxLines = if (field == CardField.NOTE || field == CardField.ADDRESS) 3 else 1,
                            modifier = Modifier.weight(1f).testTag("business_card_field_${field.name}")
                        )
                    }
                }
                Text(stringResource(R.string.business_card_social_catalog_title), style = MaterialTheme.typography.titleLarge)
                socials.forEachIndexed { index, social ->
                    val valid = SocialLinkCatalog.normalize(social)
                    Card(Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = social.id in selectedSocials, onCheckedChange = { checked ->
                                selectedSocials = if (checked) selectedSocials + social.id else selectedSocials - social.id
                            }, enabled = !busy && valid != null && mode == 0,
                                modifier = Modifier.testTag("business_card_select_social_$index"))
                            Column(Modifier.weight(1f)) {
                                Text(social.name, style = MaterialTheme.typography.titleMedium)
                                Text(valid?.url ?: social.url, style = MaterialTheme.typography.bodySmall)
                                if (section == 0) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    TextButton(onClick = { socialDraft = social }, enabled = !busy) { Text(stringResource(R.string.business_card_social_edit)) }
                                    TextButton(onClick = { socials = socials.filterNot { it.id == social.id }; selectedSocials = selectedSocials - social.id }, enabled = !busy) {
                                        Text(stringResource(R.string.business_card_social_remove))
                                    }
                                }
                                if (section == 1 && valid != null) TextButton(onClick = {
                                    stopNfc()
                                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(valid.url)).addCategory(Intent.CATEGORY_BROWSABLE)) }
                                        .onFailure { status = R.string.business_card_social_open_failed }
                                }, enabled = !realCall && !busy) { Text(stringResource(R.string.business_card_social_open, social.name)) }
                            }
                        }
                    }
                }
                if (section == 1) Button(enabled = ready && !busy && !storageError && socialValid && validSocials != null && mode == 0,
                    onClick = { saveCard() }, modifier = Modifier.fillMaxWidth().testTag("business_card_save_selection")) {
                    Text(stringResource(R.string.business_card_save))
                }
                if (section == 0) {
                    OutlinedButton(enabled = !busy && socials.size < SocialLinkCatalog.MAX_ENTRIES,
                        onClick = { socialDraft = SocialProfile(SocialLinkCatalog.newId(), SocialService.CUSTOM, "", "") },
                        modifier = Modifier.fillMaxWidth().testTag("business_card_add_social")) {
                        Text(stringResource(R.string.business_card_social_add))
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.business_card_auto_nfc), style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(R.string.business_card_auto_nfc_detail), style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = autoNfc, enabled = ready && !busy && savedProfile.shareConfigured,
                            onCheckedChange = { autoNfc = it }, modifier = Modifier.testTag("business_card_auto_nfc"))
                    }
                    Button(enabled = ready && !busy && !storageError && mode == 0 && socialValid && validSocials != null, onClick = { saveCard() },
                        modifier = Modifier.fillMaxWidth().testTag("business_card_save")) {
                        Text(stringResource(R.string.business_card_save))
                    }
                    OutlinedButton(enabled = ready && !busy && mode == 0, onClick = { confirmDelete = true }) {
                        Text(stringResource(R.string.business_card_delete))
                    }
                }
                }
            }
        }
    }
    if (confirmLeave) AlertDialog(
        onDismissRequest = { confirmLeave = false },
        title = { Text(stringResource(R.string.business_card_unsaved_title)) },
        text = { Text(stringResource(R.string.business_card_unsaved_help)) },
        confirmButton = { TextButton(enabled = socialValid && validSocials != null, onClick = { confirmLeave = false; saveCard(exitAfter = true) }) {
            Text(stringResource(R.string.business_card_save))
        } }, dismissButton = {
            Row {
                TextButton(onClick = { confirmLeave = false }) { Text(stringResource(R.string.business_card_cancel)) }
                TextButton(onClick = { confirmLeave = false; values = saved; selected = savedProfile.selectedFields; selectedSocials = savedProfile.selectedSocialIds; onBack() }) {
                    Text(stringResource(R.string.business_card_discard_changes))
                }
            }
        },
    )
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text(stringResource(R.string.business_card_delete)) },
        text = { Text(stringResource(R.string.business_card_delete_help)) },
        confirmButton = {
            TextButton(onClick = {
                confirmDelete = false
                busy = true
                scope.launch {
                    val success = withContext(Dispatchers.IO) { runCatching { CardStorage.save(context, emptyMap()) }.getOrDefault(false) }
                    if (success) {
                        values = emptyMap(); saved = emptyMap(); selected = emptySet(); socials = emptyList(); selectedSocials = emptySet(); autoNfc = false; savedProfile = PersonalCardProfile(); storageError = false
                    }
                    status = if (success) R.string.business_card_deleted else R.string.business_card_save_failed
                    busy = false
                }
            }) { Text(stringResource(R.string.business_card_delete)) }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.business_card_cancel)) } }
    )
    if (confirmSetup) AlertDialog(onDismissRequest = { confirmSetup = false },
        title = { Text(stringResource(R.string.business_card_share_setup)) },
        text = { Text(stringResource(R.string.business_card_share_setup_detail)) },
        confirmButton = { TextButton(onClick = { confirmSetup = false; saveCard(setupAcknowledged = true) }) { Text(stringResource(R.string.business_card_share_setup_enable)) } },
        dismissButton = { TextButton(onClick = { confirmSetup = false }) { Text(stringResource(R.string.business_card_cancel)) } })
    socialDraft?.let { draft ->
        val normalized = SocialLinkCatalog.normalize(draft)
        val existing = socials.indexOfFirst { it.id == draft.id }
        val proposed = socials.toMutableList().apply { if (existing >= 0) this[existing] = draft else add(draft) }
        AlertDialog(onDismissRequest = { socialDraft = null },
            title = { Text(stringResource(R.string.business_card_social_catalog_title)) },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SocialService.entries.forEach { service ->
                        FilterChip(selected = service == draft.service, onClick = {
                            socialDraft = draft.copy(service = service, name = if (service == SocialService.CUSTOM) "" else service.display, url = "")
                        }, label = { Text(if (service == SocialService.CUSTOM) stringResource(R.string.business_card_social_custom) else service.display) })
                    }
                }
                OutlinedTextField(value = draft.name, onValueChange = { socialDraft = draft.copy(name = it.take(40)) },
                    label = { Text(stringResource(R.string.business_card_social_label)) }, singleLine = true)
                OutlinedTextField(value = draft.url, onValueChange = { socialDraft = draft.copy(url = it.take(300)) },
                    label = { Text(stringResource(R.string.business_card_social_url)) }, modifier = Modifier.fillMaxWidth())
                Text(normalized?.url ?: stringResource(R.string.business_card_social_invalid), style = MaterialTheme.typography.bodySmall)
            } },
            confirmButton = { TextButton(enabled = normalized != null && SocialLinkCatalog.normalizeAll(proposed) != null, onClick = {
                socials = requireNotNull(SocialLinkCatalog.normalizeAll(proposed))
                socialDraft = null
            }) { Text(stringResource(R.string.business_card_save)) } },
            dismissButton = { TextButton(onClick = { socialDraft = null }) { Text(stringResource(R.string.business_card_cancel)) } })
    }

}
