package com.darkline.phone.screening

import android.Manifest
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.telecom.PhoneAccount
import android.telecom.TelecomManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.darkline.phone.R
import com.darkline.phone.telecom.DialerTelecom
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Date
import java.util.Locale
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScreeningSettings(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val roleManager = remember(context) { context.getSystemService(RoleManager::class.java) }
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }
    var active by remember { mutableStateOf(false) }
    var contactsGranted by remember { mutableStateOf(false) }
    var snapshot by remember { mutableStateOf<ScreeningStore.Snapshot?>(null) }
    var loading by remember { mutableStateOf(true) }
    var mutating by remember { mutableStateOf(false) }
    val busy = loading || mutating
    var error by remember { mutableStateOf<Int?>(null) }
    var editing by remember { mutableStateOf<ScreeningRule?>(null) }
    var pendingDelete by remember { mutableStateOf<ScreeningRule?>(null) }
    var clearHistory by remember { mutableStateOf(false) }
    var auditVisible by remember { mutableStateOf(false) }
    var auditAction by remember { mutableStateOf<ScreeningAction?>(null) }
    var auditPeriod by remember { mutableStateOf(0) }
    var auditRule by remember { mutableStateOf(AuditRuleOption(null, true)) }
    var pendingAllow by remember { mutableStateOf<String?>(null) }
    var paused by remember { mutableStateOf(false) }
    var advancedLookups by remember { mutableStateOf(false) }
    var onlineLookup by remember { mutableStateOf(false) }
    var previewVisible by remember { mutableStateOf(false) }
    var labelsVisible by remember { mutableStateOf(false) }
    var labelEditor by remember { mutableStateOf<Pair<String, String>?>(null) }
    var pendingLabelDelete by remember { mutableStateOf<String?>(null) }
    val screensCalls = remember(roleManager) {
        runCatching { roleManager?.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING) == true }.getOrDefault(false)
    }
    val roleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { reload++ }
    val contactsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { reload++ }

    val lifecycle = (context as? LifecycleOwner)?.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) reload++ }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }

    LaunchedEffect(reload) {
        loading = true
        active = runCatching { roleManager?.isRoleHeld(RoleManager.ROLE_CALL_SCREENING) == true }.getOrDefault(false)
        contactsGranted = context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        val updated = withContext(Dispatchers.IO) {
            runCatching { ScreeningStore.snapshot(app).let { it to ScreeningStore.isPaused(app, it.pause) } }
        }
        val value = updated.getOrNull()
        if (value != null) {
            snapshot = value.first
            paused = value.second
        } else {
            snapshot = null
            paused = false
            error = R.string.screening_storage_error
        }
        loading = false
    }
    LaunchedEffect(paused, reload) {
        if (paused) {
            // A foreground-only refresh while the pause is visible. No background task.
            delay(15_000)
            reload++
        }
    }

    val mutate: (suspend () -> Boolean) -> Unit = { operation ->
        if (!loading && !mutating) {
            mutating = true
            error = null
            scope.launch {
                try {
                    val ok = withContext(Dispatchers.IO) { runCatching { operation() }.getOrDefault(false) }
                    if (!ok) error = R.string.screening_storage_error
                    loading = true
                    reload++
                } finally { mutating = false }
            }
        }
    }

    BackHandler(enabled = onlineLookup || previewVisible || editing != null) {
        if (onlineLookup) onlineLookup = false
        else if (previewVisible) previewVisible = false
        else editing = null
    }
    if (onlineLookup) { TwilioLookupScreen { onlineLookup = false }; return }
    if (previewVisible) {
        RulesPreviewScreen(snapshot?.rules.orEmpty()) { previewVisible = false }
        return
    }

    val editor = editing
    if (editor != null) {
        RuleEditor(editor, confirm = { rule ->
            val update = snapshot?.rules.orEmpty().any { it.id == rule.id }
            mutate { if (update) ScreeningStore.updateRule(app, rule) else ScreeningStore.addRule(app, rule) }
            editing = null
        }, close = { editing = null })
        return
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.screening_title)) },
            navigationIcon = { TextButton(onClick = onBack) { Text(stringResource(R.string.screening_back)) } },
        )
    }) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(if (active) R.string.screening_on else R.string.screening_off),
                            style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.screening_role_limit))
                        if (screensCalls && !active) {
                            Button(onClick = {
                                runCatching { roleLauncher.launch(requireNotNull(roleManager).createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING)) }
                                    .onFailure { error = R.string.screening_settings_error }
                            }) { Text(stringResource(R.string.screening_enable)) }
                        }
                        OutlinedButton(onClick = {
                            runCatching { roleLauncher.launch(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) }
                                .onFailure { error = R.string.screening_settings_error }
                        }) { Text(stringResource(R.string.screening_external)) }
                        Text(stringResource(R.string.screening12_pause_title), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.screening12_pause_note), style = MaterialTheme.typography.bodySmall)
                        if (paused) {
                            snapshot?.pause?.let {
                                Text(stringResource(R.string.screening12_paused_until,
                                    DateFormat.getDateTimeInstance().format(Date(it.expiresWallMs))))
                            }
                            OutlinedButton(enabled = !busy && snapshot != null,
                                onClick = { mutate { ScreeningStore.resume(app) } }) {
                                Text(stringResource(R.string.screening12_pause_resume))
                            }
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(enabled = active && !busy && snapshot != null,
                                    onClick = { mutate { ScreeningStore.pause(app, 15) } }) {
                                    Text(stringResource(R.string.screening12_pause_15))
                                }
                                OutlinedButton(enabled = active && !busy && snapshot != null,
                                    onClick = { mutate { ScreeningStore.pause(app, 60) } }) {
                                    Text(stringResource(R.string.screening12_pause_60))
                                }
                            }
                        }
                        TextButton(onClick = { advancedLookups = !advancedLookups }) {
                            Text(stringResource(R.string.screening12_advanced_lookup))
                        }
                        if (advancedLookups) {
                            Text(stringResource(R.string.screening_provider_note), style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { onlineLookup = true }) {
                                Text(stringResource(R.string.screening_twilio_title))
                            }
                        }
                        if (!contactsGranted) {
                            Text(stringResource(R.string.screening_contacts_note), style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { contactsLauncher.launch(Manifest.permission.READ_CONTACTS) }) {
                                Text(stringResource(R.string.screening_contacts_permission))
                            }
                        }
                    }
                }
            }
            error?.let { errorId ->
                item { Text(stringResource(errorId), color = MaterialTheme.colorScheme.error) }
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.screening_rules), style = MaterialTheme.typography.titleLarge)
                    Button(enabled = !busy && snapshot != null && snapshot?.rules.orEmpty().size < RuleEngine.MAX_RULES,
                        onClick = {
                            editing = ScreeningRule(UUID.randomUUID().toString(), "", ScreeningAction.SILENCE, ScreeningTarget.EXACT)
                        }) { Text(stringResource(R.string.screening_add)) }
                }
                Text(stringResource(R.string.screening_priority), style = MaterialTheme.typography.bodySmall)
                OutlinedButton(enabled = !busy && snapshot != null, onClick = { previewVisible = true }) {
                    Text(stringResource(R.string.screening_preview_rules))
                }
            }
            val rules = snapshot?.rules.orEmpty()
            if (rules.isEmpty() && snapshot != null) item { Text(stringResource(R.string.screening_no_rules)) }
            itemsIndexed(rules, key = { _, r -> r.id }) { index, rule ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                            Column(Modifier.weight(1f)) {
                                Text(rule.label, style = MaterialTheme.typography.titleMedium)
                                val details = listOfNotNull(
                                    stringResource(actionText(rule.action)), stringResource(targetText(rule.target)),
                                    rule.pattern.ifEmpty { null }, rule.schedule?.let { "${it.start}–${it.end}" },
                                    rule.frequency?.let { stringResource(R.string.screening_frequency_summary, it.count, it.windowMinutes) },
                                    if (rule.accountKey != null) stringResource(R.string.screening_one_sim) else null,
                                )
                                Text(details.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                            }
                            Switch(checked = rule.enabled, enabled = !busy,
                                onCheckedChange = { enabled -> mutate { ScreeningStore.updateRule(app, rule.copy(enabled = enabled)) } })
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(enabled = !busy, onClick = { editing = rule }) { Text(stringResource(R.string.screening_edit)) }
                            TextButton(enabled = !busy, onClick = { pendingDelete = rule }) { Text(stringResource(R.string.screening_delete)) }
                        }
                        if (rules.size > 1) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(enabled = !busy && index > 0, onClick = { mutate { ScreeningStore.moveRule(app, rule.id, -1) } }) {
                                Text(stringResource(R.string.screening_up))
                            }
                            TextButton(enabled = !busy && index < rules.lastIndex, onClick = { mutate { ScreeningStore.moveRule(app, rule.id, 1) } }) {
                                Text(stringResource(R.string.screening_down))
                            }
                        }
                    }
                }
            }
            item {
                HorizontalDivider()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.screening_local_labels), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = { labelsVisible = !labelsVisible }) {
                        Text(stringResource(if (labelsVisible) R.string.screening_hide else R.string.screening_show))
                    }
                }
                Text(stringResource(R.string.screening_label_note), style = MaterialTheme.typography.bodySmall)
            }
            if (labelsVisible) {
                val labels = snapshot?.labels.orEmpty().entries.sortedBy { it.key }
                item {
                    TextButton(enabled = !busy && snapshot != null && labels.size < ScreeningStore.MAX_LABELS,
                        onClick = { labelEditor = "" to "" }) { Text(stringResource(R.string.screening_add)) }
                }
                itemsIndexed(labels, key = { _, entry -> entry.key }) { _, entry ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(entry.value, style = MaterialTheme.typography.titleSmall)
                            Text(entry.key, style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(enabled = !busy, onClick = { labelEditor = entry.key to entry.value }) {
                            Text(stringResource(R.string.screening_edit))
                        }
                        TextButton(enabled = !busy, onClick = { pendingLabelDelete = entry.key }) {
                            Text(stringResource(R.string.screening_delete))
                        }
                    }
                }
            }
            item {
                HorizontalDivider()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.screening_history), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = { auditVisible = !auditVisible; if (auditVisible) reload++ }) {
                        Text(stringResource(if (auditVisible) R.string.screening_hide else R.string.screening_show))
                    }
                }
                Text(stringResource(R.string.screening_audit_note), style = MaterialTheme.typography.bodySmall)
            }
            if (auditVisible) {
                val allEvents = snapshot?.events.orEmpty().asReversed()
                val historicalRules = allEvents.mapNotNull {
                    val id = it.decision.ruleId ?: return@mapNotNull null
                    id to it.decision.ruleLabel
                }.distinctBy { it.first }
                val zone = ZoneId.systemDefault()
                val cutoff = if (auditPeriod == 0) null else LocalDate.now(zone)
                    .minusDays((auditPeriod - 1).toLong()).atStartOfDay(zone).toInstant()
                val events = allEvents.filter { entry ->
                    (auditAction == null || auditAction == entry.decision.action) &&
                        (auditRule.all || auditRule.id == entry.decision.ruleId) &&
                        (cutoff == null || !entry.at.isBefore(cutoff))
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(enabled = !busy, onClick = { reload++ }) { Text(stringResource(R.string.screening_refresh)) }
                        TextButton(enabled = allEvents.isNotEmpty() && !busy, onClick = { clearHistory = true }) {
                            Text(stringResource(R.string.screening_clear))
                        }
                    }
                    Picker(stringResource(R.string.screening12_audit_filter), auditAction,
                        listOf<ScreeningAction?>(null) + ScreeningAction.entries, { auditAction = it }) {
                        if (it == null) stringResource(R.string.screening12_audit_all) else stringResource(actionText(it))
                    }
                    Picker(stringResource(R.string.screening12_audit_period), auditPeriod,
                        listOf(0, 1, 7, 30), { auditPeriod = it }) {
                        stringResource(when (it) {
                            1 -> R.string.screening12_audit_period_today
                            7 -> R.string.screening12_audit_period_week
                            30 -> R.string.screening12_audit_period_month
                            else -> R.string.screening12_audit_period_all
                        })
                    }
                    val ruleOptions = listOf(AuditRuleOption(null, true), AuditRuleOption(null)) +
                        (historicalRules.map { AuditRuleOption(it.first) } +
                            listOfNotNull(auditRule.takeIf { !it.all && it.id != null })).distinct()
                    Picker(stringResource(R.string.screening12_audit_rule), auditRule, ruleOptions,
                        { auditRule = it }) { option ->
                        when {
                            option.all -> stringResource(R.string.screening12_audit_rule_all)
                            option.id == null -> stringResource(R.string.screening12_audit_rule_no_rule)
                            else -> historicalRules.firstOrNull { it.first == option.id }?.second
                                ?: stringResource(R.string.screening12_audit_rule_historical)
                        }
                    }
                }
                itemsIndexed(events) { _, entry ->
                    val formatted = remember(entry.at) { DateFormat.getDateTimeInstance().format(Date.from(entry.at)) }
                    val currentRule = rules.firstOrNull { it.id == entry.decision.ruleId }
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(entry.number ?: stringResource(R.string.screening_no_number), style = MaterialTheme.typography.titleSmall)
                            Text(listOf(formatted, stringResource(actionText(entry.decision.action)),
                                stringResource(reasonText(entry.decision.reason))).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall)
                            entry.decision.ruleLabel?.let {
                                Text(it, style = MaterialTheme.typography.titleSmall)
                                if (currentRule == null) Text(stringResource(R.string.screening12_audit_rule_removed),
                                    style = MaterialTheme.typography.bodySmall)
                                else if (currentRule.label != it || currentRule.action != entry.decision.action)
                                    Text(stringResource(R.string.screening12_audit_rule_changed), style = MaterialTheme.typography.bodySmall)
                            }
                            Text(stringResource(when (entry.response) {
                                ScreeningResponse.SUBMITTED -> R.string.screening12_audit_status_sent
                                ScreeningResponse.FAILED -> R.string.screening12_audit_status_failed
                                null -> R.string.screening12_audit_status_unknown
                            }), style = MaterialTheme.typography.bodySmall)
                            entry.accountKnown?.let { Text(stringResource(if (it) R.string.screening12_audit_account_known
                                else R.string.screening12_audit_account_unknown), style = MaterialTheme.typography.bodySmall) }
                            entry.contactStatus?.let { Text(stringResource(when (it) {
                                ContactStatus.KNOWN -> R.string.screening12_audit_contact_known
                                ContactStatus.ABSENT -> R.string.screening12_audit_contact_absent
                                ContactStatus.UNAVAILABLE -> R.string.screening12_audit_contact_unknown
                            }), style = MaterialTheme.typography.bodySmall) }
                            entry.priorObserved?.let { Text(stringResource(R.string.screening12_audit_number_observed, it),
                                style = MaterialTheme.typography.bodySmall) }
                            if (currentRule != null) TextButton(enabled = !busy, onClick = { editing = currentRule }) {
                                Text(stringResource(R.string.screening_edit))
                            }
                            val visibleNumber = entry.number
                            if (entry.decision.action != ScreeningAction.ALLOW && visibleNumber != null &&
                                RuleEngine.normalizePattern(ScreeningTarget.EXACT, visibleNumber) != null) {
                                TextButton(enabled = !busy, onClick = { pendingAllow = visibleNumber }) {
                                    Text(stringResource(R.string.screening12_allow_exact))
                                }
                            }
                        }
                    }
                }
                if (events.isEmpty()) item { Text(stringResource(R.string.screening_empty_audit)) }
            }
        }
    }
    labelEditor?.let { (existingNumber, existingText) ->
        var number by remember(existingNumber, existingText) { mutableStateOf(existingNumber) }
        var label by remember(existingNumber, existingText) { mutableStateOf(existingText) }
        val canonical = remember(number, context) {
            CallerLabelPolicy.canonicalKey(number) { ScreeningPlatform.normalize(context, it) }
        }
        val used = existingNumber.isEmpty() && canonical != null && canonical in snapshot?.labels.orEmpty()
        val atLimit = existingNumber.isEmpty() && snapshot?.labels.orEmpty().size >= ScreeningStore.MAX_LABELS
        val labelValid = CallerLabelPolicy.validLabel(label)
        val maskInput = number.any { it == '*' || it == '?' }
        AlertDialog(
            onDismissRequest = { labelEditor = null },
            title = { Text(stringResource(R.string.screening_local_labels)) },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(number, { number = it.take(64) }, enabled = existingNumber.isEmpty(),
                        singleLine = true, label = { Text(stringResource(R.string.screening_pattern)) },
                        isError = used || (canonical == null && number.isNotBlank()), supportingText = {
                            Text(stringResource(when {
                                used -> R.string.screening_label_pattern_exists
                                canonical == null && maskInput -> R.string.screening_label_mask_error
                                canonical == null && number.isNotBlank() -> R.string.screening_label_exact_error
                                else -> R.string.screening_label_pattern_hint
                            }))
                        })
                    OutlinedTextField(label, { label = it.take(80) }, singleLine = true,
                        label = { Text(stringResource(R.string.screening_name)) },
                        isError = !labelValid, supportingText = {
                            if (!labelValid) Text(stringResource(R.string.screening_error_name))
                        })
                    if (atLimit) Text(stringResource(R.string.screening_label_limit), color = MaterialTheme.colorScheme.error)
                    Text(stringResource(R.string.screening_label_precedence), style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.screening_label_note), style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(enabled = !busy && canonical != null && labelValid && !used && !atLimit,
                    onClick = {
                        val key = requireNotNull(canonical)
                        mutate { ScreeningStore.setLabel(app, key, label) }
                        labelEditor = null
                    }) { Text(stringResource(R.string.screening_save)) }
            },
            dismissButton = { TextButton(onClick = { labelEditor = null }) { Text(stringResource(R.string.screening_cancel)) } },
        )
    }
    pendingLabelDelete?.let { key ->
        AlertDialog(
            onDismissRequest = { pendingLabelDelete = null },
            title = { Text(stringResource(R.string.screening_delete_label)) },
            text = { Text(key) },
            confirmButton = { TextButton(onClick = { mutate { ScreeningStore.removeLabel(app, key) }; pendingLabelDelete = null }) { Text(stringResource(R.string.screening_delete)) } },
            dismissButton = { TextButton(onClick = { pendingLabelDelete = null }) { Text(stringResource(R.string.screening_cancel)) } },
        )
    }
    pendingDelete?.let { rule ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.screening_delete_rule)) },
            text = { Text(rule.label) },
            confirmButton = { TextButton(onClick = { mutate { ScreeningStore.deleteRule(app, rule.id) }; pendingDelete = null }) { Text(stringResource(R.string.screening_delete)) } },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text(stringResource(R.string.screening_cancel)) } },
        )
    }
    pendingAllow?.let { number ->
        val label = stringResource(R.string.screening12_allow_label)
        AlertDialog(
            onDismissRequest = { pendingAllow = null },
            title = { Text(stringResource(R.string.screening12_allow_exact)) },
            text = { Text(stringResource(R.string.screening12_allow_note, number)) },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    mutate { ScreeningStore.allowExact(app, number, label) }
                    pendingAllow = null
                }) { Text(stringResource(R.string.screening_save)) }
            },
            dismissButton = { TextButton(onClick = { pendingAllow = null }) { Text(stringResource(R.string.screening_cancel)) } },
        )
    }
    if (clearHistory) {
        AlertDialog(
            onDismissRequest = { clearHistory = false },
            title = { Text(stringResource(R.string.screening_clear)) },
            text = { Text(stringResource(R.string.screening_clear_note)) },
            confirmButton = { TextButton(onClick = { mutate { ScreeningStore.clearEvents(app) }; clearHistory = false }) { Text(stringResource(R.string.screening_clear)) } },
            dismissButton = { TextButton(onClick = { clearHistory = false }) { Text(stringResource(R.string.screening_cancel)) } },
        )
    }
}

private data class AuditRuleOption(val id: String?, val all: Boolean = false)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RuleEditor(initial: ScreeningRule, confirm: (ScreeningRule) -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    var label by remember(initial.id) { mutableStateOf(initial.label) }
    var action by remember(initial.id) { mutableStateOf(initial.action) }
    var target by remember(initial.id) { mutableStateOf(initial.target) }
    var pattern by remember(initial.id) { mutableStateOf(initial.pattern) }
    var account by remember(initial.id) { mutableStateOf(initial.accountKey) }
    var scheduleOn by remember(initial.id) { mutableStateOf(initial.schedule != null) }
    var start by remember(initial.id) { mutableStateOf(initial.schedule?.start?.toString() ?: "22:00") }
    var end by remember(initial.id) { mutableStateOf(initial.schedule?.end?.toString() ?: "07:00") }
    var days by remember(initial.id) { mutableStateOf(initial.schedule?.days ?: DayOfWeek.entries.toSet()) }
    var freqOn by remember(initial.id) { mutableStateOf(initial.frequency != null) }
    var count by remember(initial.id) { mutableStateOf(initial.frequency?.count?.toString() ?: "3") }
    var minutes by remember(initial.id) { mutableStateOf(initial.frequency?.windowMinutes?.toString() ?: "60") }
    var sample by remember(initial.id) { mutableStateOf("") }
    var pendingBroad by remember(initial.id) { mutableStateOf<ScreeningRule?>(null) }
    // SIM-specific screening is optional. Do not prompt for additional permissions
    // just to enumerate SIMs; continue with unrestricted rules or the saved selector.
    val accountAccess = context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
    val accounts by produceState<List<Pair<String, String>>>(emptyList(), context, accountAccess) {
        value = withContext(Dispatchers.IO) {
            if (!accountAccess) emptyList()
            else DialerTelecom.accounts(context).map { ScreeningPlatform.accountKey(it.handle) to it.label }
        }
    }

    val numericTarget = target in setOf(ScreeningTarget.EXACT, ScreeningTarget.PREFIX, ScreeningTarget.MASK)
    val normalized = remember(target, pattern) {
        val cleaned = if (target == ScreeningTarget.EXACT) ScreeningPlatform.normalize(context, pattern) ?: pattern else pattern
        RuleEngine.normalizePattern(target, cleaned)
    }
    val validation = remember(label, action, target, normalized, account, scheduleOn, start, end, days,
        freqOn, count, minutes, initial.schedule) {
        RuleEditorValidation.validate(label, action, target, normalized, account, scheduleOn,
            start, end, days, freqOn, count, minutes, initial.schedule)
    }
    val issues = validation.issues
    fun hasIssue(issue: RuleEditorIssue) = issue in issues
    val patternHint = when (target) {
        ScreeningTarget.MASK -> R.string.screening_mask_hint
        ScreeningTarget.PREFIX -> R.string.screening_prefix_hint
        else -> R.string.screening_exact_hint
    }
    Scaffold(topBar = {
        TopAppBar(title = { Text(stringResource(R.string.screening_rule_editor)) },
            navigationIcon = { TextButton(onClick = close) { Text(stringResource(R.string.screening_back)) } })
    }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(label, { label = it.take(80) }, label = { Text(stringResource(R.string.screening_name)) },
                modifier = Modifier.fillMaxWidth(), singleLine = true, isError = hasIssue(RuleEditorIssue.NAME),
                supportingText = { if (hasIssue(RuleEditorIssue.NAME))
                    Text(stringResource(R.string.screening_error_name)) })
            Picker(stringResource(R.string.screening_action), action, ScreeningAction.entries.toList(), { action = it }) {
                stringResource(actionText(it))
            }
            val targets = remember(initial.target) {
                ScreeningTarget.entries.filter { it != ScreeningTarget.CATEGORY || it == initial.target }
            }
            Picker(stringResource(R.string.screening_match), target, targets, { target = it; pattern = "" }) {
                stringResource(targetText(it))
            }
            if (numericTarget) {
                OutlinedTextField(pattern, { pattern = it.take(64) }, label = { Text(stringResource(R.string.screening_pattern)) },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, isError = hasIssue(RuleEditorIssue.PATTERN),
                    supportingText = { Text(stringResource(if (hasIssue(RuleEditorIssue.PATTERN))
                        rulePatternError(target) else patternHint)) })
                if ((target == ScreeningTarget.PREFIX || target == ScreeningTarget.MASK) &&
                    normalized != null && !normalized.startsWith("+")) {
                    Text(stringResource(R.string.screening_national_pattern_warning),
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(sample, { sample = it.take(64) }, label = { Text(stringResource(R.string.screening_preview)) },
                    modifier = Modifier.fillMaxWidth(), singleLine = true)
                if (sample.isNotBlank() && normalized != null) {
                    val n = remember(sample) { ScreeningPlatform.normalize(context, sample) }
                    val matches = n?.let { RuleEngine.matchesNumber(target, normalized, it) } == true
                    Text(stringResource(if (matches) R.string.screening_match_yes else R.string.screening_match_no),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            if (target == ScreeningTarget.HIDDEN) {
                Text(stringResource(R.string.screening_hidden_limit), style = MaterialTheme.typography.bodySmall)
            }
            if (target == ScreeningTarget.CONTACT || target == ScreeningTarget.NOT_CONTACT) {
                Text(stringResource(R.string.screening_contacts_note), style = MaterialTheme.typography.bodySmall)
            }
            if (accounts.isNotEmpty() || account != null) {
                val choices = listOf<String?>(null) + (accounts.map { it.first } + listOfNotNull(account)).distinct()
                Picker(stringResource(R.string.screening_sim), account, choices, { account = it }) { key ->
                    when {
                        key == null -> stringResource(R.string.screening_any_sim)
                        else -> accounts.firstOrNull { it.first == key }?.second?.ifBlank { null }
                            ?: stringResource(R.string.screening_unavailable_sim)
                    }
                }
                Text(stringResource(R.string.screening_sim_limit), style = MaterialTheme.typography.bodySmall)
            }
            SwitchLine(stringResource(R.string.screening_schedule), scheduleOn) { scheduleOn = it }
            if (scheduleOn) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(start, { start = it.take(16) }, singleLine = true,
                        modifier = Modifier.weight(1f).onFocusChanged { focus ->
                            if (!focus.isFocused) RuleEditorValidation.parseTime(start, initial.schedule?.start)?.let {
                                val normalizedTime = it.toString()
                                if (start != normalizedTime) start = normalizedTime
                            }
                        },
                        label = { Text(stringResource(R.string.screening_start)) },
                        isError = hasIssue(RuleEditorIssue.START_TIME),
                        supportingText = { Text(stringResource(if (hasIssue(RuleEditorIssue.START_TIME))
                            R.string.screening_error_time else R.string.screening_time_hint)) })
                    OutlinedTextField(end, { end = it.take(16) }, singleLine = true,
                        modifier = Modifier.weight(1f).onFocusChanged { focus ->
                            if (!focus.isFocused) RuleEditorValidation.parseTime(end, initial.schedule?.end)?.let {
                                val normalizedTime = it.toString()
                                if (end != normalizedTime) end = normalizedTime
                            }
                        },
                        label = { Text(stringResource(R.string.screening_end)) },
                        isError = hasIssue(RuleEditorIssue.END_TIME),
                        supportingText = { Text(stringResource(if (hasIssue(RuleEditorIssue.END_TIME))
                            R.string.screening_error_time else R.string.screening_time_hint)) })
                }
                val locale = LocalConfiguration.current.locales[0] ?: Locale.ENGLISH
                DayOfWeek.entries.chunked(4).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { day ->
                            FilterChip(selected = day in days, onClick = { days = if (day in days) days - day else days + day },
                                label = { Text(day.getDisplayName(TextStyle.SHORT, locale)) })
                        }
                    }
                }
                if (hasIssue(RuleEditorIssue.DAYS)) {
                    Text(stringResource(R.string.screening_error_days), color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall)
                }
                Text(stringResource(R.string.screening_schedule_hint), style = MaterialTheme.typography.bodySmall)
            }
            SwitchLine(stringResource(R.string.screening_frequency), freqOn) { freqOn = it }
            if (freqOn) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(count, { count = it.take(8) }, modifier = Modifier.weight(1f), singleLine = true,
                        label = { Text(stringResource(R.string.screening_count)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        isError = hasIssue(RuleEditorIssue.FREQUENCY_COUNT),
                        supportingText = { if (hasIssue(RuleEditorIssue.FREQUENCY_COUNT))
                            Text(stringResource(R.string.screening_error_count)) })
                    OutlinedTextField(minutes, { minutes = it.take(8) }, modifier = Modifier.weight(1f), singleLine = true,
                        label = { Text(stringResource(R.string.screening_minutes)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        isError = hasIssue(RuleEditorIssue.FREQUENCY_WINDOW),
                        supportingText = { if (hasIssue(RuleEditorIssue.FREQUENCY_WINDOW))
                            Text(stringResource(R.string.screening_error_window)) })
                }
                Text(stringResource(R.string.screening_frequency_hint), style = MaterialTheme.typography.bodySmall)
            }
            if (issues.isNotEmpty()) {
                Column(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.screening_error_summary), color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.labelLarge)
                    for (issue in issues) {
                        val (field, reason) = ruleEditorIssueText(issue, target)
                        Text(stringResource(R.string.screening_error_field_line, stringResource(field), stringResource(reason)),
                            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            Button(
                enabled = validation.ready,
                onClick = {
                    if (validation.ready) {
                        val proposed = initial.copy(label = label.trim(), action = action, target = target,
                            pattern = requireNotNull(normalized), schedule = validation.schedule,
                            frequency = validation.frequency, accountKey = account)
                        if (proposed.action == ScreeningAction.REJECT && proposed.target != ScreeningTarget.EXACT &&
                            proposed != initial) pendingBroad = proposed else confirm(proposed)
                    }
                },
                modifier = Modifier.align(Alignment.End),
            ) { Text(stringResource(R.string.screening_save)) }
        }
    }
    pendingBroad?.let { proposed ->
        AlertDialog(
            onDismissRequest = { pendingBroad = null },
            title = { Text(stringResource(R.string.screening12_broad_reject_title)) },
            text = { Text(stringResource(R.string.screening12_broad_reject_note)) },
            confirmButton = { TextButton(onClick = { pendingBroad = null; confirm(proposed) }) { Text(stringResource(R.string.screening_save)) } },
            dismissButton = { TextButton(onClick = { pendingBroad = null }) { Text(stringResource(R.string.screening_cancel)) } },
        )
    }
}

private fun rulePatternError(target: ScreeningTarget): Int = when (target) {
    ScreeningTarget.EXACT -> R.string.screening_error_exact
    ScreeningTarget.PREFIX -> R.string.screening_error_prefix
    ScreeningTarget.MASK -> R.string.screening_error_mask
    ScreeningTarget.CATEGORY -> R.string.screening_error_category
    else -> R.string.screening_error_pattern
}

private fun ruleEditorIssueText(issue: RuleEditorIssue, target: ScreeningTarget): Pair<Int, Int> = when (issue) {
    RuleEditorIssue.NAME -> R.string.screening_name to R.string.screening_error_name
    RuleEditorIssue.PATTERN -> R.string.screening_pattern to rulePatternError(target)
    RuleEditorIssue.START_TIME -> R.string.screening_start to R.string.screening_error_time
    RuleEditorIssue.END_TIME -> R.string.screening_end to R.string.screening_error_time
    RuleEditorIssue.DAYS -> R.string.screening_schedule to R.string.screening_error_days
    RuleEditorIssue.FREQUENCY_COUNT -> R.string.screening_count to R.string.screening_error_count
    RuleEditorIssue.FREQUENCY_WINDOW -> R.string.screening_minutes to R.string.screening_error_window
    RuleEditorIssue.BROAD_BLOCK -> R.string.screening_match to R.string.screening_broad
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RulesPreviewScreen(rules: List<ScreeningRule>, onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val currentRules by rememberUpdatedState(rules)
    var input by remember { mutableStateOf("") }
    var hidden by remember { mutableStateOf(false) }
    var contact by remember { mutableStateOf(ContactStatus.ABSENT) }
    var count by remember { mutableStateOf("0") }
    var account by remember { mutableStateOf<String?>(null) }
    var dateText by remember { mutableStateOf(LocalDateTime.now()
        .format(DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm"))) }
    var zoneText by remember { mutableStateOf(ZoneId.systemDefault().id) }
    var paused by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<String?, ScreeningEvaluation>?>(null) }
    var busy by remember { mutableStateOf(false) }
    val accountAccess = context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
    val accounts by produceState<List<Pair<String, String>>>(emptyList(), context, accountAccess) {
        value = withContext(Dispatchers.IO) {
            if (!accountAccess) emptyList() else DialerTelecom.accounts(context)
                .map { ScreeningPlatform.accountKey(it.handle) to it.label }
        }
    }
    LaunchedEffect(rules) { result = null }
    val prior = count.toIntOrNull()
    val parsedTime = remember(dateText, zoneText) { parseRulePreviewTime(dateText, zoneText) }
    val valid = (hidden || RuleEngine.compactNumber(input) != null) && parsedTime != null
    Scaffold(topBar = {
        TopAppBar(title = { Text(stringResource(R.string.screening_preview_rules)) },
            navigationIcon = { TextButton(onClick = onBack) { Text(stringResource(R.string.screening_back)) } })
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.screening_preview_rules_note))
            SwitchLine(stringResource(R.string.screening_hidden), hidden) { hidden = it; result = null }
            if (!hidden) {
                OutlinedTextField(input, { input = it.take(64); result = null },
                    label = { Text(stringResource(R.string.screening_pattern)) },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !busy)
                Picker(stringResource(R.string.screening_preview_contact), contact, ContactStatus.entries,
                    { contact = it; result = null }) {
                    stringResource(when (it) {
                        ContactStatus.KNOWN -> R.string.screening_known
                        ContactStatus.ABSENT -> R.string.screening_unknown
                        ContactStatus.UNAVAILABLE -> R.string.screening_preview_contact_unavailable
                    })
                }
                OutlinedTextField(count, { count = it.filter(Char::isDigit).take(2); result = null },
                    label = { Text(stringResource(R.string.screening_preview_prior)) },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                Text(stringResource(R.string.screening12_preview_observed_note), style = MaterialTheme.typography.bodySmall)
            }
            val accountOptions = listOf<String?>(null) + (accounts.map { it.first } +
                rules.mapNotNull { it.accountKey } + listOfNotNull(account)).distinct()
            Picker(stringResource(R.string.screening12_preview_account), account, accountOptions,
                { account = it; result = null }) { key ->
                if (key == null) stringResource(R.string.screening12_preview_account_unknown)
                else accounts.firstOrNull { it.first == key }?.second ?: stringResource(R.string.screening_unavailable_sim)
            }
            OutlinedTextField(dateText, { dateText = it.take(16); result = null },
                label = { Text(stringResource(R.string.screening12_preview_date)) },
                singleLine = true, modifier = Modifier.fillMaxWidth(), isError = parsedTime == null, enabled = !busy)
            OutlinedTextField(zoneText, { zoneText = it.take(50); result = null },
                label = { Text(stringResource(R.string.screening12_preview_zone)) },
                singleLine = true, modifier = Modifier.fillMaxWidth(), isError = parsedTime == null, enabled = !busy)
            if (parsedTime == null) Text(stringResource(R.string.screening12_preview_invalid_time),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            SwitchLine(stringResource(R.string.screening12_preview_pause), paused) { paused = it; result = null }
            Button(enabled = !busy && valid && (hidden || prior != null && prior in 0..99), onClick = {
                val sample = input
                val simulatedHidden = hidden
                val simulatedContact = contact
                val simulatedPrior = if (hidden) 0 else requireNotNull(prior)
                val simulatedAccount = account
                val sampleDate = dateText
                val sampleZone = zoneText
                val simulatedPause = paused
                val (at, zone) = requireNotNull(parsedTime)
                val capturedRules = rules.toList()
                busy = true
                result = null
                scope.launch {
                    try {
                        val evaluated = withContext(Dispatchers.IO) {
                            runCatching {
                                val normalized = if (simulatedHidden) null else ScreeningPlatform.normalize(context, sample)
                                normalized to RulePreview.evaluateDetailed(normalized, simulatedHidden, simulatedContact,
                                    simulatedPrior, at, zone, capturedRules,
                                    protected = !simulatedHidden && ScreeningPlatform.protectNumber(context, RuleEngine.compactNumber(sample)),
                                    accountKey = simulatedAccount, paused = simulatedPause)
                            }.getOrElse { null to ScreeningEvaluation(ScreeningDecision(reason = ScreeningReason.ERROR), emptyList()) }
                        }
                        if (input == sample && hidden == simulatedHidden && contact == simulatedContact &&
                            account == simulatedAccount && dateText == sampleDate && zoneText == sampleZone &&
                            paused == simulatedPause && currentRules == capturedRules &&
                            (simulatedHidden || count.toIntOrNull() == simulatedPrior)) result = evaluated
                    } finally { busy = false }
                }
            }) { Text(stringResource(R.string.screening_preview_run)) }
            if (busy) Text(stringResource(R.string.screening_preview_busy))
            result?.let { (number, evaluation) ->
                val decision = evaluation.decision
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(actionText(decision.action)), style = MaterialTheme.typography.headlineSmall)
                        number?.let { Text(stringResource(R.string.screening_preview_canonical, it)) }
                        decision.ruleLabel?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
                        Text(stringResource(reasonText(decision.reason)), style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (evaluation.trace.isNotEmpty()) {
                    Text(stringResource(R.string.screening12_preview_trace), style = MaterialTheme.typography.titleMedium)
                    for (trace in evaluation.trace) {
                        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            Text(trace.rule.label, style = MaterialTheme.typography.titleSmall)
                            Text(listOf(stringResource(actionText(trace.rule.action)),
                                stringResource(if (trace.selected) R.string.screening12_trace_selected else traceText(trace.status))).joinToString(" · "),
                                color = if (trace.selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}

private fun traceText(status: RuleMatchStatus): Int = when (status) {
    RuleMatchStatus.DISABLED -> R.string.screening12_trace_disabled
    RuleMatchStatus.ACCOUNT_MISMATCH -> R.string.screening12_trace_account
    RuleMatchStatus.SCHEDULE_MISMATCH -> R.string.screening12_trace_schedule
    RuleMatchStatus.TARGET_MISMATCH -> R.string.screening12_trace_target
    RuleMatchStatus.FREQUENCY_NOT_MET -> R.string.screening12_trace_frequency
    RuleMatchStatus.FACT_UNAVAILABLE -> R.string.screening12_trace_unknown
    RuleMatchStatus.MATCH -> R.string.screening12_trace_match
}

@Composable
private fun SwitchLine(title: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(title, modifier = Modifier.weight(1f)); Switch(checked = checked, onCheckedChange = change)
    }
}

@Composable
private fun <T> Picker(title: String, selected: T, options: List<T>, change: (T) -> Unit, render: @Composable (T) -> String) {
    var open by remember { mutableStateOf(false) }
    Column {
        Text(title, style = MaterialTheme.typography.labelLarge)
        Box {
            OutlinedButton(onClick = { open = true }) { Text(render(selected)) }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                options.forEach { value ->
                    DropdownMenuItem(text = { Text(render(value)) }, onClick = { change(value); open = false })
                }
            }
        }
    }
}

private fun actionText(value: ScreeningAction): Int = when (value) {
    ScreeningAction.ALLOW -> R.string.screening_allow
    ScreeningAction.SILENCE -> R.string.screening_silence
    ScreeningAction.REJECT -> R.string.screening_reject
}

private fun targetText(target: ScreeningTarget): Int = when (target) {
    ScreeningTarget.EXACT -> R.string.screening_exact
    ScreeningTarget.PREFIX -> R.string.screening_prefix
    ScreeningTarget.MASK -> R.string.screening_mask
    ScreeningTarget.CONTACT -> R.string.screening_known
    ScreeningTarget.NOT_CONTACT -> R.string.screening_unknown
    ScreeningTarget.HIDDEN -> R.string.screening_hidden
    ScreeningTarget.CATEGORY -> R.string.screening_category
    ScreeningTarget.ANY -> R.string.screening_any
}

private fun reasonText(reason: ScreeningReason): Int = when (reason) {
    ScreeningReason.RULE -> R.string.screening_rules
    ScreeningReason.ALLOWLIST -> R.string.screening_white_list
    ScreeningReason.DEFAULT -> R.string.screening_default
    ScreeningReason.EMERGENCY -> R.string.screening_protected
    ScreeningReason.INVALID_NUMBER -> R.string.screening_no_number
    ScreeningReason.TIMEOUT -> R.string.screening_timeout
    ScreeningReason.ERROR -> R.string.screening_error
    ScreeningReason.PLATFORM -> R.string.screening_platform
    ScreeningReason.FACT_UNAVAILABLE -> R.string.screening12_reason_unknown
    ScreeningReason.PAUSED -> R.string.screening12_reason_paused
}
