// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.Manifest
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.border
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import com.darkline.phone.R
import com.darkline.phone.data.PortableBackupRecovery
import com.darkline.phone.businesscard.BusinessCardScreen
import com.darkline.phone.debug.DebugLabCode
import com.darkline.phone.debug.DebugLabScreen
import com.darkline.phone.integrations.CallProvider
import com.darkline.phone.integrations.ProviderCallKind
import com.darkline.phone.integrations.ProviderCallPlan
import com.darkline.phone.integrations.ProviderCalls
import com.darkline.phone.media.IncomingVideoPreviewBackdrop
import com.darkline.phone.media.NoisePreviewScreen
import com.darkline.phone.diagnostics.DiagnosticsActivity
import com.darkline.phone.media.ArchiveScreen
import com.darkline.phone.media.PhoneSettings
import com.darkline.phone.screening.CallerLabelIndex
import com.darkline.phone.screening.CallerLabels
import com.darkline.phone.screening.ScreeningSettings
import com.darkline.phone.telecom.DialAccount
import com.darkline.phone.telecom.DialerTelecom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Keep old serialized enum values only so Android can restore an activity after an upgrade.
// No visible route launches an old SIP/answer configuration screen.
private enum class Panel { Recent, Contacts, ContactSettings, ArchivedMessages, Keypad, Settings, PhoneSettings, Screening, Speed, Sip, AutoAnswer, Legal, DebugLab, BusinessCard, About, Noise }
private val recoveryGatedPanels = setOf(Panel.PhoneSettings, Panel.Screening, Panel.ArchivedMessages)
private data class PendingCall(val number: String)
private data class ExportRequest(val format: ExportFormat, val rows: List<HistoryEvent>)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PhoneHome(activity: MainActivity) {
    val snack = remember { SnackbarHostState() }
    val task = rememberCoroutineScope()
    fun notify(id: Int?) {
        if (id == null) return
        // Offer a reviewed local report only for handled operational errors.
        // No number, message detail, caller identity or raw status is passed.
        val reportable = id == R.string.ui_export_error ||
            id == R.string.ui_quick_error ||
            id == R.string.ui_call_unavailable
        task.launch {
            val result = snack.showSnackbar(
                message = activity.getString(id),
                actionLabel = if (reportable) activity.getString(R.string.diagnostics_report_action) else null,
                withDismissAction = reportable,
                duration = if (reportable) SnackbarDuration.Long else SnackbarDuration.Short,
            )
            if (reportable && result == SnackbarResult.ActionPerformed) DiagnosticsActivity.openAfterError(activity)
        }
    }
    var panel by rememberSaveable { mutableStateOf(Panel.Recent) }
    var legalAcknowledged by remember { mutableStateOf(!LegalAcknowledgement.needsAcknowledgement(
        LegalAcknowledgement.currentRevision(activity), fromDialIntent = false)) }
    var legalDeferred by rememberSaveable { mutableStateOf(false) }
    // The keypad is a sheet over Recents, never a separate content destination.
    var dialpadVisible by rememberSaveable { mutableStateOf(false) }
    var settingsParent by rememberSaveable { mutableStateOf(Panel.Recent) }
    var businessCardParent by rememberSaveable { mutableStateOf(Panel.Settings) }
    val contactPrefs = remember(activity) { activity.getSharedPreferences("darkline_contact_display", Context.MODE_PRIVATE) }
    var hideContactDuplicates by rememberSaveable { mutableStateOf(contactPrefs.getBoolean("hide_duplicates", false)) }
    var contactFavoritesOnly by rememberSaveable { mutableStateOf(contactPrefs.getBoolean("favorites_only", false)) }
    var ascendingContacts by rememberSaveable { mutableStateOf(contactPrefs.getBoolean("ascending", true)) }
    fun updateDuplicateDisplay(value: Boolean) {
        hideContactDuplicates = value
        contactPrefs.edit().putBoolean("hide_duplicates", value).apply()
    }
    fun updateFavoritesDisplay(value: Boolean) {
        contactFavoritesOnly = value
        contactPrefs.edit().putBoolean("favorites_only", value).apply()
    }
    fun updateContactSort(value: Boolean) {
        ascendingContacts = value
        contactPrefs.edit().putBoolean("ascending", value).apply()
    }
    val recoveryStatus by PortableBackupRecovery.status.collectAsState()
    val recoveryGate = remember(recoveryStatus, activity.recoveryRetry, activity.changes, panel) {
        activity.settingsRecoveryGate()
    }
    val canEditProtected = recoveryGate == SettingsRecoveryGate.Open
    // Only a configuration screen admitted during a clean state may keep its in-progress
    // backup operation alive. Never restore permission to edit on process recreation.
    var admittedPhoneSettings by remember { mutableStateOf(false) }
    SideEffect {
        if (panel == Panel.PhoneSettings && canEditProtected) admittedPhoneSettings = true
        else if (panel != Panel.PhoneSettings || recoveryGate == SettingsRecoveryGate.Blocked) admittedPhoneSettings = false
    }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }
    var number by rememberSaveable { mutableStateOf("") }
    // Only locally typed/pasted edits may open the private test lab.
    // External ACTION_DIAL and provider/contact prefill never do so automatically.
    var localDialEdit by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf<CallKind?>(null) }
    var openHistory by remember { mutableStateOf<HistoryGroup?>(null) }
    var openContact by remember { mutableStateOf<ContactNumber?>(null) }
    var pendingCall by remember { mutableStateOf<PendingCall?>(null) }
    var providerPlan by remember { mutableStateOf<Pair<CallProvider, ProviderCallPlan>?>(null) }
    var providerBusy by remember { mutableStateOf(false) }
    var providerRequest by remember { mutableIntStateOf(0) }
    var exportMenu by remember { mutableStateOf(false) }
    var exportRequest by remember { mutableStateOf<ExportRequest?>(null) }
    var speedSlot by remember { mutableStateOf<String?>(null) }
    var blockConfirm by remember { mutableStateOf<QuickBlock?>(null) }
    var blockRevision by remember { mutableIntStateOf(0) }
    val quickBlock by produceState<Pair<Long, QuickBlock>?>(null, openHistory?.latest?.id, blockRevision, activity.changes, canEditProtected) {
        if (!canEditProtected) { value = null; return@produceState }
        val event = openHistory?.latest
        val raw = event?.number
        value = if (event != null && raw != null) withContext(Dispatchers.IO) {
            activity.readQuickBlock(raw)?.let { event.id to it }
        } else null
    }
    var speedValues by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var loadRetry by remember { mutableIntStateOf(0) }
    val speed = remember(activity) { SpeedDialStore(activity) }
    val changes = activity.changes
    val isDialer = remember(changes) { activity.isDefaultDialer() }
    val alertGate = remember(changes, isDialer) { if (isDialer) activity.notificationGate() else NotificationGate.None }
    val canCall = remember(changes) { activity.hasGrant(Manifest.permission.CALL_PHONE) }
    val canReadHistory = remember(changes) { activity.hasGrant(Manifest.permission.READ_CALL_LOG) }
    val canReadContacts = remember(changes) { activity.hasGrant(Manifest.permission.READ_CONTACTS) }

    val directoryResult by produceState<Triple<Int, Int, DirectorySnapshot>?>(null, changes, loadRetry) {
        val revision = changes
        val retry = loadRetry
        value = Triple(revision, retry, withContext(Dispatchers.IO) { activity.readDirectory() })
    }
    // Never render a stale provider snapshot after permission or provider changes.
    val snapshot = directoryResult?.takeIf { it.first == changes && it.second == loadRetry }?.third
    val accounts by produceState(emptyList<DialAccount>(), changes, loadRetry) {
        value = withContext(Dispatchers.IO) { DialerTelecom.accounts(activity) }
    }
    val eventRows = if (canReadHistory) snapshot?.events.orEmpty() else emptyList()
    val contactRows = if (canReadContacts) snapshot?.contacts.orEmpty() else emptyList()
    val region = remember(changes) { activity.regionForDialing() }
    // Build the number/T9 index off the UI thread; never expose a previous contact list
    // after permission revocation or a provider refresh.
    val contactIndex by produceState<Triple<List<ContactNumber>, String?, ContactSearchIndex>?>(null, contactRows, region) {
        value = withContext(Dispatchers.IO) {
            Triple(contactRows, region, ContactSearchIndex(contactRows, region))
        }
    }
    val currentIndex = contactIndex?.takeIf { it.first == contactRows && it.second == region }?.third
    val keypadSuggestions = remember(currentIndex, number, dialpadVisible) {
        if (dialpadVisible) currentIndex?.search(number, limit = 3, suggestionsOnly = true).orEmpty()
        else emptyList()
    }
    val visibleContacts = remember(contactRows, currentIndex, search, panel) {
        if (panel != Panel.Contacts) emptyList() else if (search.isBlank()) contactRows else currentIndex?.search(search).orEmpty()
    }
    val contactMap = remember(contactRows, region) {
        buildMap {
            for (contact in contactRows) {
                canonicalNumber(contact.suggestedDialString(), region)?.let { key -> putIfAbsent(key, contact) }
            }
        }
    }
    val loadedLabels by produceState<Map<String, String>>(emptyMap(), changes, panel, canEditProtected) {
        if (!canEditProtected) value = emptyMap()
        else if (panel == Panel.Recent) value = withContext(Dispatchers.IO) { CallerLabels.all(activity) }
    }
    val localLabels = if (canEditProtected) loadedLabels else emptyMap()
    val localLabelIndex = remember(localLabels) { CallerLabelIndex(localLabels) }
    val zone = java.time.ZoneId.systemDefault()
    val grouped = remember(eventRows, search, filter, contactMap, region, panel, localLabels, zone) {
        groupHistoryByDay(eventRows, if (panel == Panel.Recent) search else "", filter, region, contactMap, localLabels, zone)
    }
    val accountLabels = remember(accounts) {
        accounts.mapIndexed { index, a ->
            a.handle.id to a.label.trim().takeIf { it.isNotEmpty() && it != "null" }.orEmpty().ifBlank { "SIM ${index + 1}" }
        }.toMap()
    }
    fun lineLabel(account: DialAccount) = accountLabels[account.handle.id].orEmpty().ifBlank { activity.getString(R.string.ui_default_line) }

    var contactExportRequested by rememberSaveable { mutableStateOf(false) }
    val importContacts = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "text/x-vcard").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (!activity.launch(view)) notify(R.string.ui_app_unavailable)
        }
    }
    val exportContacts = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/x-vcard")) { uri ->
        val requested = contactExportRequested
        contactExportRequested = false
        if (uri != null && requested && activity.hasGrant(Manifest.permission.READ_CONTACTS)) task.launch {
            val done = withContext(Dispatchers.IO) {
                runCatching {
                    check(activity.hasGrant(Manifest.permission.READ_CONTACTS))
                    val rows = activity.queryPhoneContacts()
                    val temp = java.io.File.createTempFile("darkline-contacts-", ".vcf", activity.cacheDir)
                    try {
                        val count = temp.writer(Charsets.UTF_8).use { writePhoneVcards(rows, it) }
                        check(count > 0 && activity.hasGrant(Manifest.permission.READ_CONTACTS))
                        val output = activity.contentResolver.openOutputStream(uri, "wt") ?: error("Document not writable")
                        output.use { stream -> temp.inputStream().use { it.copyTo(stream) } }
                    } finally {
                        temp.delete()
                    }
                }.isSuccess
            }
            notify(if (done) R.string.ui_export_complete else R.string.ui_export_error)
        }
    }
    val launcherCsv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val selection = exportRequest
        exportRequest = null
        if (uri != null && selection != null) task.launch {
            val done = withContext(Dispatchers.IO) { activity.writeHistory(uri, selection.format, selection.rows, accountLabels) }
            notify(if (done) R.string.ui_export_complete else R.string.ui_export_error)
        }
    }
    val launcherJson = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val selection = exportRequest
        exportRequest = null
        if (uri != null && selection != null) task.launch {
            val done = withContext(Dispatchers.IO) { activity.writeHistory(uri, selection.format, selection.rows, accountLabels) }
            notify(if (done) R.string.ui_export_complete else R.string.ui_export_error)
        }
    }

    fun navigate(next: Panel) {
        // Recheck durable journal at entry; a restore can start between UI recompositions.
        val allowed = activity.settingsRecoveryGate() == SettingsRecoveryGate.Open
        if (next == Panel.Settings && panel in listOf(Panel.Recent, Panel.Contacts, Panel.ArchivedMessages)) settingsParent = panel
        if (next == Panel.BusinessCard) businessCardParent = if (panel == Panel.Contacts) Panel.Contacts else Panel.Settings
        providerRequest++
        providerBusy = false
        providerPlan = null
        dialpadVisible = next == Panel.Keypad
        if (next != Panel.Keypad) localDialEdit = false
        panel = when {
            next == Panel.Keypad -> Panel.Recent
            next in recoveryGatedPanels && !allowed -> Panel.Settings
            else -> next
        }
        admittedPhoneSettings = panel == Panel.PhoneSettings && allowed
        openHistory = null
        openContact = null
        searchOpen = false
        search = ""
    }
    fun openDebugLab() {
        number = ""
        localDialEdit = false
        pendingCall = null
        speedSlot = null
        navigate(Panel.DebugLab)
    }
    fun interceptDebug(raw: String): Boolean {
        if (!DebugLabCode.matches(dialString(raw).orEmpty())) return false
        if (localDialEdit && dialpadVisible && panel == Panel.Recent && raw == number) openDebugLab()
        else notify(R.string.ui_call_invalid)
        return true
    }
    fun dial(raw: String, account: DialAccount? = null) {
        if (interceptDebug(raw)) return
        val valid = dialString(raw)
        if (valid == null) {
            notify(R.string.ui_call_invalid)
            return
        }
        if (isDialer && !canCall) {
            activity.requestPhonePermissions()
            return
        }
        if (account == null && isDialer && accounts.size > 1) {
            pendingCall = PendingCall(valid)
        } else {
            notify(activity.call(valid, (account ?: accounts.singleOrNull())?.handle))
        }
    }
    fun openProvider(provider: CallProvider, raw: String) {
        if (interceptDebug(raw) || providerBusy) return
        val request = ++providerRequest
        val fromKeypad = dialpadVisible && panel == Panel.Recent
        providerBusy = true
        task.launch {
            try {
                val plan = ProviderCalls.prepare(activity, provider, raw, region.orEmpty())
                if (request != providerRequest || (fromKeypad && raw != number)) return@launch
                if (plan.kind == ProviderCallKind.Unavailable) notify(R.string.ui12_provider_unavailable)
                else providerPlan = provider to plan
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (request == providerRequest) notify(R.string.ui12_provider_unavailable) }
            finally { if (request == providerRequest) providerBusy = false }
        }
    }
    fun shareExport(rows: List<HistoryEvent>, format: ExportFormat) {
        if (rows.isEmpty()) return
        exportRequest = ExportRequest(format, rows.toList())
        try {
            if (format == ExportFormat.CSV) launcherCsv.launch("darkline-calls.csv")
            else launcherJson.launch("darkline-calls.json")
        } catch (_: RuntimeException) {
            exportRequest = null
            notify(R.string.ui_export_error)
        }
        exportMenu = false
    }
    fun onCopy(raw: String) {
        activity.numberToClipboard(raw)
        notify(R.string.ui_copied)
    }
    fun onCreateContact(raw: String? = null) {
        if (raw != null && interceptDebug(raw)) return
        if (!activity.createContact(raw)) notify(R.string.ui_app_unavailable)
    }
    fun openSpeed(slot: String) {
        task.launch {
            val saved = withContext(Dispatchers.IO) { speed.get(slot) }
            if (!dialpadVisible || panel != Panel.Recent) return@launch
            if (saved != null) {
                localDialEdit = false
                number = saved
                notify(R.string.ui_speed_filled)
            } else speedSlot = slot
        }
    }

    LaunchedEffect(speed, panel) {
        if (panel == Panel.Speed) speedValues = withContext(Dispatchers.IO) {
            ('2'..'9').mapNotNull { digit -> speed.get(digit.toString())?.let { digit.toString() to it } }.toMap()
        }
    }
    LaunchedEffect(activity.dialIntent?.first) {
        activity.dialIntent?.let { (_, initial) ->
            navigate(Panel.Keypad)
            localDialEdit = false
            number = initial
        }
    }
    LaunchedEffect(number, dialpadVisible, localDialEdit) {
        if (localDialEdit && dialpadVisible && DebugLabCode.matches(number)) openDebugLab()
    }
    LaunchedEffect(canReadContacts, canReadHistory) {
        if (!canReadContacts) openContact = null
        if (!canReadHistory) openHistory = null
    }
    fun back() {
        when {
            openHistory != null -> openHistory = null
            openContact != null -> openContact = null
            dialpadVisible -> { dialpadVisible = false }
            searchOpen -> { searchOpen = false; search = "" }
            panel == Panel.DebugLab -> navigate(Panel.Keypad)
            panel == Panel.BusinessCard -> navigate(businessCardParent)
            panel in listOf(Panel.PhoneSettings, Panel.Screening, Panel.Speed, Panel.Legal, Panel.About, Panel.Noise) -> navigate(Panel.Settings)
            panel == Panel.ContactSettings -> navigate(Panel.Contacts)
            panel == Panel.Settings -> navigate(settingsParent)
            else -> navigate(Panel.Recent)
        }
    }
    BackHandler(panel != Panel.Recent || dialpadVisible || openHistory != null || openContact != null || searchOpen, onBack = ::back)
    LaunchedEffect(canEditProtected) {
        if (!canEditProtected) blockConfirm = null
    }
    // A persisted protected page cannot mount before recovery. The only temporary exception
    // is an already open PhoneSettings hosting the active backup/restore screen; that screen
    // independently guards its own back navigation while a journal is present.
    if (panel in recoveryGatedPanels && !canEditProtected &&
        !(panel == Panel.PhoneSettings && admittedPhoneSettings && recoveryGate == SettingsRecoveryGate.Active)
    ) {
        Scaffold(topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.ui_settings)) },
                navigationIcon = { GlyphButton(PhoneGlyph.Back, stringResource(R.string.ui_back), { navigate(Panel.Recent) }) },
            )
        }) { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                SettingsRecoveryNotice(recoveryGate, activity::retrySettingsRecovery)
            }
        }
        return
    }

    if (panel == Panel.Sip || panel == Panel.AutoAnswer) {
        LaunchedEffect(panel) { navigate(Panel.Settings) }
        return
    }
    when (panel) {
        Panel.PhoneSettings -> { PhoneSettings { navigate(Panel.Settings) }; return }
        Panel.Screening -> { ScreeningSettings { navigate(Panel.Settings) }; return }
        Panel.DebugLab -> {
            DebugLabScreen(onBack = { navigate(Panel.Keypad) },
                videoPreview = { modifier -> IncomingVideoPreviewBackdrop(modifier) },
                noisePreview = { back -> NoisePreviewScreen(onBack = back) })
            return
        }
        Panel.BusinessCard -> { BusinessCardScreen(onBack = { navigate(businessCardParent) }); return }
        Panel.Noise -> { NoisePreviewScreen(onBack = { navigate(Panel.Settings) }); return }
        else -> Unit
    }

    val detail = openHistory != null || openContact != null
    // Capture the actual screen in this parent composition. Scaffold's footer
    // slot receives a new immutable value on every route change, rather than
    // consulting a previously captured delegated state in its subcomposition.
    val footerPanel = panel.takeIf { !detail && it in listOf(Panel.Recent, Panel.Contacts, Panel.ArchivedMessages) }
    val title = when {
        openHistory != null -> R.string.ui_call_details
        openContact != null -> R.string.ui_contact_details
        panel == Panel.ContactSettings -> R.string.ui11_contact_settings
        panel == Panel.Settings -> R.string.ui_settings
        panel == Panel.Legal -> R.string.legal_title
        panel == Panel.About -> R.string.about_title
        panel == Panel.Speed -> R.string.ui_speed_setup
        panel == Panel.Contacts -> R.string.ui_contacts
        panel == Panel.ArchivedMessages -> R.string.ui11_answer_tab
        else -> R.string.ui_recent
    }
    val historyToExport = openHistory?.entries ?: eventRows.sortedByDescending { it.timestamp }
    val keyboard = LocalSoftwareKeyboardController.current
    val searchFocus = remember { FocusRequester() }
    LaunchedEffect(searchOpen, detail, panel) {
        if (searchOpen && !detail && panel in listOf(Panel.Contacts, Panel.Recent)) {
            searchFocus.requestFocus()
            keyboard?.show()
        }
    }

    val headerActions: @Composable RowScope.() -> Unit = {

                    if (!detail && panel in listOf(Panel.Recent, Panel.Contacts, Panel.ArchivedMessages)) {
                        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = .92f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .8f))) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (panel != Panel.ArchivedMessages) GlyphButton(
                                    if (searchOpen) PhoneGlyph.Close else PhoneGlyph.Search,
                                    stringResource(if (searchOpen) R.string.ui_clear_search else R.string.ui_search),
                                    { if (searchOpen) { search = ""; searchOpen = false; keyboard?.hide() } else { dialpadVisible = false; searchOpen = true } },
                                )
                                if (!searchOpen) GlyphButton(PhoneGlyph.Settings, stringResource(R.string.ui_settings), {
                                    navigate(if (panel == Panel.Contacts) Panel.ContactSettings else Panel.Settings)
                                })
                            }
                        }
                    }

                    if (openHistory != null && historyToExport.isNotEmpty()) {
                        GlyphButton(PhoneGlyph.More, stringResource(R.string.ui_export_history), { exportMenu = true })
                    }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            // Large, quiet title and separate utility capsule on browsing pages.
            // A compact header when dialing leaves the full 3×4 keypad reachable.
            Column(Modifier.fillMaxWidth().animateContentSize(tween(160))) {
                if (footerPanel != null && !searchOpen && !dialpadVisible) {
                    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).statusBarsPadding()
                        .padding(start = 20.dp, end = 16.dp, top = 3.dp, bottom = 12.dp)) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically, content = headerActions)
                        Text(
                            stringResource(title),
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            style = MaterialTheme.typography.headlineLarge.copy(fontSize = 34.sp, lineHeight = 39.sp,
                                fontWeight = FontWeight.SemiBold, letterSpacing = (-0.7).sp),
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else TopAppBar(
                title = {
                    if (searchOpen && !detail && (panel == Panel.Contacts || panel == Panel.Recent)) {
                        TextField(
                            value = search,
                            onValueChange = { search = it.take(100) },
                            modifier = Modifier.fillMaxWidth().focusRequester(searchFocus),
                            singleLine = true,
                            shape = RoundedCornerShape(18.dp),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                                unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                            ),
                            placeholder = {
                                Text(
                                    stringResource(if (panel == Panel.Contacts) R.string.ui_search_contacts else R.string.ui_search_history),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                        )
                    } else Text(stringResource(title),
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.35).sp),
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                },
                navigationIcon = {
                    if (detail || panel == Panel.Settings || panel == Panel.ContactSettings || panel == Panel.Speed || panel == Panel.Legal || panel == Panel.About || searchOpen) {
                        GlyphButton(PhoneGlyph.Back, stringResource(R.string.ui_back), ::back)
                    }
                },
                actions = headerActions,
            )
            }
        },
        bottomBar = {
            footerPanel?.let { active ->
                Row(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 18.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Surface(Modifier.weight(1f), shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = .94f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .75f))) {
                        Row(Modifier.padding(3.dp)) {
                            DialerNavTab(PhoneGlyph.History, R.string.ui_recent, active == Panel.Recent,
                                actionable = active != Panel.Recent || dialpadVisible) { navigate(Panel.Recent) }
                            DialerNavTab(PhoneGlyph.Person, R.string.ui_contacts, active == Panel.Contacts) { navigate(Panel.Contacts) }
                            DialerNavTab(PhoneGlyph.AnswerMachine, R.string.ui11_answer_tab, active == Panel.ArchivedMessages,
                                visibleTitle = R.string.ui11_answer_tab_short) { navigate(Panel.ArchivedMessages) }
                        }
                    }
                    if (active == Panel.Contacts) {
                        DockAction(PhoneGlyph.Add, R.string.ui_contact_add, false) { onCreateContact() }
                    } else if (active == Panel.Recent) {
                        DockAction(PhoneGlyph.Keypad, R.string.ui_keypad, dialpadVisible) {
                            if (dialpadVisible) dialpadVisible = false else navigate(Panel.Keypad)
                        }
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snack) },
    ) { padding ->
        val colors = MaterialTheme.colorScheme
        val bodyBrush = remember(colors.surface, colors.surfaceContainerLowest) {
            Brush.verticalGradient(listOf(colors.surface, colors.surfaceContainerLowest.copy(alpha = .42f), colors.surface))
        }
        Box(Modifier.fillMaxSize().padding(padding).background(bodyBrush)) {
            val history = openHistory
            val contact = openContact
            when {
                history != null -> HistoryDetail(
                    group = history,
                    contacts = contactMap,
                    region = region,
                    accounts = accountLabels,
                    onDial = { dial(it) },
                    onCopy = ::onCopy,
                    onContact = ::onCreateContact,
                    onProvider = ::openProvider,
                    quickBlock = quickBlock?.takeIf { canEditProtected && it.first == history.latest.id }?.second,
                    label = localLabelIndex.lookup(history.key),
                    onBlock = { blockConfirm = it },
                )
                contact != null -> ContactDetail(
                    contact = contact,
                    related = contactRows.filter { it.contactId == contact.contactId },
                    onDial = { dial(it) },
                    onCopy = ::onCopy,
                    onContact = { if (!activity.contactCard(contact)) notify(R.string.ui_app_unavailable) },
                    onProvider = ::openProvider,
                )
                panel == Panel.Settings && !canEditProtected -> SettingsRecoveryNotice(recoveryGate, activity::retrySettingsRecovery)
                panel == Panel.Settings -> SettingsHub(
                    onPhone = { navigate(Panel.PhoneSettings) },
                    onScreening = { navigate(Panel.Screening) },
                    onSpeed = { navigate(Panel.Speed) },
                    onExportHistory = { exportMenu = true },
                    onDiagnostics = { DiagnosticsActivity.open(activity) },
                    onLegal = { navigate(Panel.Legal) },
                    onBusinessCard = { navigate(Panel.BusinessCard) },
                    onAbout = { navigate(Panel.About) },
                    onNoise = { navigate(Panel.Noise) },
                    onSource = {
                        if (!activity.launch(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/DarkLineDIXX/darkline-phone"))))
                            notify(R.string.ui_app_unavailable)
                    },
                )
                panel == Panel.Legal -> LegalInformationPane(activity)
                panel == Panel.About -> AboutInformationPane(activity)
                panel == Panel.Speed -> SpeedList(speedValues) { speedSlot = it }
                panel == Panel.ContactSettings -> ContactSettingsPane(
                    ascending = ascendingContacts,
                    favoritesOnly = contactFavoritesOnly,
                    hideDuplicates = hideContactDuplicates,
                    canExport = canReadContacts && contactRows.isNotEmpty(),
                    setAscending = ::updateContactSort,
                    setFavorites = ::updateFavoritesDisplay,
                    setDuplicates = ::updateDuplicateDisplay,
                    onAccounts = {
                        if (!activity.launch(Intent(android.provider.Settings.ACTION_SYNC_SETTINGS))) notify(R.string.ui_app_unavailable)
                    },
                    onManage = {
                        if (!activity.launch(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CONTACTS)) &&
                            !activity.launch(Intent(Intent.ACTION_VIEW, android.provider.ContactsContract.Contacts.CONTENT_URI))) notify(R.string.ui_app_unavailable)
                    },
                    onImport = {
                        runCatching { importContacts.launch(arrayOf("text/x-vcard", "text/vcard", "application/vcard")) }
                            .onFailure { notify(R.string.ui_app_unavailable) }
                    },
                    onExport = {
                        if (activity.hasGrant(Manifest.permission.READ_CONTACTS)) {
                            contactExportRequested = true
                            runCatching { exportContacts.launch("darkline-phone-contacts.vcf") }.onFailure {
                                contactExportRequested = false
                                notify(R.string.ui_export_error)
                            }
                        }
                    },
                )
                panel == Panel.ArchivedMessages -> ArchiveScreen(messagesOnly = true, embedded = true) { navigate(Panel.Recent) }
                panel == Panel.Contacts -> ContactsPane(
                    rows = visibleContacts,
                    allRows = contactRows,
                    search = search,
                    hideDuplicates = hideContactDuplicates,
                    setHideDuplicates = ::updateDuplicateDisplay,
                    favoritesOnly = contactFavoritesOnly,
                    ascending = ascendingContacts,
                    allowed = canReadContacts,
                    loading = snapshot == null || (search.isNotBlank() && currentIndex == null),
                    failed = snapshot?.contactsError == true,
                    region = region,
                    onContact = { openContact = it; keyboard?.hide() },
                    onDial = { dial(it) },
                    onAdd = { onCreateContact() },
                    onBusinessCard = { navigate(Panel.BusinessCard) },
                    onPermission = activity::requestContacts,
                    onAppSettings = { activity.appSettings() },
                    onRetry = { loadRetry++ },
                )
                else -> BoxWithConstraints(Modifier.fillMaxSize()) {
                    val showSheetHandle = maxHeight >= 660.dp
                    // Keep the sheet close to its content height on taller phones;
                    // use the remaining area for real Recents rather than an empty gap.
                    val preferredSheet = (if (maxWidth < 400.dp) 460.dp else 560.dp) +
                        (if (keypadSuggestions.isNotEmpty()) 54.dp else 0.dp)
                    val remainingHistory = (maxHeight - preferredSheet).coerceAtLeast(0.dp)
                    val historyHeight = if (!dialpadVisible) maxHeight else if (remainingHistory >= 64.dp) remainingHistory else 0.dp
                    Column(Modifier.fillMaxSize()) {
                        if (historyHeight > 0.dp) Box(Modifier.fillMaxWidth().height(historyHeight)) {
                            HistoryPane(
                    modifier = Modifier.fillMaxSize(),
                    compactOverlay = dialpadVisible,
                    groups = grouped,
                    filter = filter,
                    onFilter = { filter = it },
                    contacts = contactMap,
                    region = region,
                    accounts = accountLabels,
                    isDialer = isDialer,
                    canRead = canReadHistory,
                    alertGate = alertGate,
                    localLabels = localLabels,
                    loading = snapshot == null,
                    failed = snapshot?.historyError == true,
                    filtered = search.isNotBlank() || filter != null,
                    onDefault = { notify(activity.requestDialerRole()) },
                    onRoleHelp = activity::showRoleHelp,
                    onPermission = activity::requestPhonePermissions,
                    onAlerts = { if (!activity.openAlertSettings(alertGate)) notify(R.string.ui_app_unavailable) },
                    onAppSettings = { activity.appSettings() },
                    onOpen = { dialpadVisible = false; openHistory = it; keyboard?.hide() },
                    onDial = { dial(it) },
                    onCopy = ::onCopy,
                    onFillDialer = { raw -> navigate(Panel.Keypad); localDialEdit = false; number = dialString(raw).orEmpty() },
                    onAddContact = ::onCreateContact,
                    onRetry = { loadRetry++ },
                )
                        }
                        if (dialpadVisible) Surface(
                            Modifier.weight(1f).fillMaxWidth(),
                            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .65f)),
                        ) {
                            Column(Modifier.fillMaxSize()) {
                                if (showSheetHandle) Box(Modifier.fillMaxWidth().padding(top = 5.dp), contentAlignment = Alignment.Center) {
                                    Box(Modifier.width(36.dp).height(4.dp).clip(CircleShape).background(MaterialTheme.colorScheme.outline))
                                }
                        DialPad(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    number = number,
                    suggestions = keypadSuggestions,
                    region = region,
                    accounts = accounts,
                    lineLabel = ::lineLabel,
                    onKey = { part -> if (number.length < 64 && (part != "+" || number.isEmpty())) { localDialEdit = true; number += part } },
                    onDigitHold = { digit -> if (digit == "0") { if (number.isEmpty()) { localDialEdit = true; number = "+" } } else openSpeed(digit) },
                    onErase = { if (number.isNotEmpty()) { localDialEdit = true; number = number.dropLast(1) } },
                    onClear = { localDialEdit = true; number = "" },
                    onPaste = {
                        val pasted = activity.numberFromClipboard()
                        if (pasted != null) { localDialEdit = true; number = pasted } else notify(R.string.ui_paste_invalid)
                    },
                    onCopyNumber = { if (number.isNotEmpty()) onCopy(number) },
                    onSuggested = { it.suggestedDialString()?.let { target -> localDialEdit = false; number = target } },
                    onDial = { account -> dial(number, account) },
                    onProvider = { provider -> openProvider(provider, number) },
                    onContact = { dialString(number)?.let { onCreateContact(it) } },
                )

                            }
                        }
                    }
                }
            }
        }
    }

    // Informational only: never gate Telecom, InCallActivity, or an ACTION_DIAL
    // launch (including a dial intent delivered while this dialog is open).
    // Back/Later permit use of the phone without storing an acknowledgement.
    if (!legalAcknowledged && !legalDeferred && activity.intent?.action != Intent.ACTION_DIAL &&
        activity.dialIntent == null && panel == Panel.Recent && !dialpadVisible && !detail && !searchOpen) {
        LegalWelcomeDialog(activity, onAcknowledged = { legalAcknowledged = true }, onLater = { legalDeferred = true })
    }

    if (exportMenu) {
        AlertDialog(
            onDismissRequest = { exportMenu = false },
            title = { Text(stringResource(R.string.ui_export_history)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (historyToExport.isEmpty()) Text(stringResource(R.string.ui_history_empty))
                    else {
                        OutlinedButton(onClick = { shareExport(historyToExport, ExportFormat.CSV) }, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.ui_export_csv))
                        }
                        OutlinedButton(onClick = { shareExport(historyToExport, ExportFormat.JSON) }, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.ui_export_json))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { exportMenu = false }) { Text(stringResource(R.string.ui_cancel)) } },
        )
    }

    // User-controlled recovery: never grant settings or retry the Android role silently.
    if (activity.roleHelpRequested && !isDialer) {
        var appInfoUnavailable by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = activity::dismissRoleHelp,
            title = { Text(stringResource(R.string.ui11_role_help_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.ui11_role_help_body))
                    if (android.os.Build.VERSION.SDK_INT >= 33) {
                        Text(stringResource(R.string.ui11_role_help_restricted))
                    }
                    Text(stringResource(R.string.ui11_role_help_manual))
                    OutlinedButton(onClick = {
                        appInfoUnavailable = !activity.appSettings()
                    }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ui11_role_help_app_info)) }
                    if (appInfoUnavailable) Text(stringResource(R.string.ui_app_unavailable), color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = { TextButton(onClick = { notify(activity.requestDialerRole()) }) { Text(stringResource(R.string.ui_retry)) } },
            dismissButton = { TextButton(onClick = activity::dismissRoleHelp) { Text(stringResource(android.R.string.cancel)) } },
        )
    }

    providerPlan?.let { (provider, plan) ->
        val providerName = stringResource(when (provider) {
            CallProvider.WhatsApp -> R.string.ui_whatsapp
            CallProvider.Telegram -> R.string.ui_telegram
            CallProvider.Meet -> R.string.ui11_meet
        })
        val (description, action) = when (plan.kind) {
            ProviderCallKind.NativeCall -> R.string.ui12_provider_native_note to R.string.ui12_provider_open_call
            ProviderCallKind.OpenChat -> R.string.ui12_provider_chat_note to R.string.ui12_provider_open_chat
            ProviderCallKind.OpenApp -> R.string.ui12_provider_app_note to R.string.ui12_provider_open_app
            ProviderCallKind.Unavailable -> R.string.ui12_provider_unavailable to R.string.ui_cancel
        }
        AlertDialog(
            onDismissRequest = { providerPlan = null },
            title = { Text(providerName) },
            text = { Text(stringResource(description)) },
            confirmButton = { TextButton(onClick = {
                providerPlan = null
                task.launch {
                    try { if (!ProviderCalls.launch(activity, plan)) notify(R.string.ui12_provider_unavailable) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { notify(R.string.ui12_provider_unavailable) }
                }
            }) { Text(stringResource(action)) } },
            dismissButton = { TextButton(onClick = { providerPlan = null }) { Text(stringResource(R.string.ui_cancel)) } },
        )
    }

    pendingCall?.let { request ->
        val choices = accounts
        AlertDialog(
            onDismissRequest = { pendingCall = null },
            title = { Text(stringResource(R.string.ui_choose_sim)) },
            text = {
                Column {
                    choices.forEach { account ->
                        TextButton(onClick = {
                            pendingCall = null
                            notify(activity.call(request.number, account.handle))
                        }, modifier = Modifier.fillMaxWidth()) {
                            Text(lineLabel(account), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    TextButton(onClick = {
                        pendingCall = null
                        notify(activity.call(request.number))
                    }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ui_default_line)) }
                }
            },
            confirmButton = { TextButton(onClick = { pendingCall = null }) { Text(stringResource(R.string.ui_cancel)) } },
        )
    }

    blockConfirm?.takeIf { canEditProtected }?.let { block ->
        AlertDialog(
            onDismissRequest = { blockConfirm = null },
            title = { Text(stringResource(if (block.exists) R.string.ui_quick_unblock else R.string.ui_quick_block)) },
            text = {
                val status = if (block.isActive) "" else "\n\n" + stringResource(R.string.ui_quick_inactive)
                Text(stringResource(if (block.exists) R.string.ui_quick_unblock_note else R.string.ui_quick_block_note, block.normalized) + status)
            },
            confirmButton = {
                TextButton(onClick = {
                    blockConfirm = null
                    task.launch {
                        val label = activity.getString(R.string.ui_quick_rule_label)
                        val saved = withContext(Dispatchers.IO) {
                            if (PortableBackupRecovery.status.value != PortableBackupRecovery.RecoveryStatus.IDLE ||
                                runCatching { PortableBackupRecovery.hasPending(activity) }.getOrDefault(true)
                            ) false else activity.applyQuickBlock(block, label)
                        }
                        blockRevision++
                        notify(if (saved) R.string.ui_quick_saved else R.string.ui_quick_error)
                    }
                }) { Text(stringResource(if (block.exists) R.string.ui_quick_unblock else R.string.ui_quick_block)) }
            },
            dismissButton = { TextButton(onClick = { blockConfirm = null }) { Text(stringResource(R.string.ui_cancel)) } },
        )
    }
    speedSlot?.let { slot ->
        var shortcut by remember(slot) { mutableStateOf("") }
        LaunchedEffect(slot) { shortcut = withContext(Dispatchers.IO) { speed.get(slot).orEmpty() } }
        AlertDialog(
            onDismissRequest = { speedSlot = null },
            title = { Text(stringResource(R.string.ui_speed_slot, slot)) },
            text = {
                OutlinedTextField(
                    shortcut,
                    { input -> shortcut = input.take(64) },
                    label = { Text(stringResource(R.string.ui_number_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Phone),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(enabled = dialString(shortcut) != null, onClick = {
                    val valid = dialString(shortcut) ?: return@TextButton
                    task.launch {
                        if (withContext(Dispatchers.IO) { speed.put(slot, valid) }) {
                            speedValues = speedValues + (slot to valid)
                            snack.showSnackbar(activity.getString(R.string.ui_speed_enabled, slot))
                        } else notify(R.string.ui_export_error)
                    }
                    speedSlot = null
                }) { Text(stringResource(R.string.ui_speed_setup)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    task.launch { withContext(Dispatchers.IO) { speed.remove(slot) }; speedValues = speedValues - slot }
                    speedSlot = null
                }) { Text(stringResource(R.string.ui_speed_clear)) }
            },
        )
    }
}

@Composable
private fun SettingsRecoveryNotice(gate: SettingsRecoveryGate, onRetry: () -> Unit) {
    if (gate == SettingsRecoveryGate.Active) {
        Column(Modifier.fillMaxWidth().padding(top = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(Modifier.size(26.dp))
            StateContent(PhoneGlyph.Shield, R.string.ui_recovery_title, R.string.ui_recovery_busy)
        }
    } else StateContent(
        PhoneGlyph.Shield,
        R.string.ui_recovery_title,
        R.string.ui_recovery_pending,
        R.string.ui_retry,
        onRetry,
    )
}


@Composable
private fun RowScope.DialerNavTab(
    glyph: PhoneGlyph,
    title: Int,
    isSelected: Boolean,
    visibleTitle: Int = title,
    actionable: Boolean = !isSelected,
    onNavigate: () -> Unit,
) {
    val accessibleName = stringResource(title)
    val colors = MaterialTheme.colorScheme
    val iconTint = if (isSelected) colors.primary else colors.onSurfaceVariant
    val labelTint = if (isSelected) colors.onSurface else colors.onSurfaceVariant
    val selectionColor by animateColorAsState(
        if (isSelected) colors.primary.copy(alpha = .18f) else androidx.compose.ui.graphics.Color.Transparent,
        animationSpec = tween(140), label = "navigation selection",
    )
    Box(
        modifier = Modifier.weight(1f).heightIn(min = 54.dp)
            .clip(CircleShape)
            .background(selectionColor),
    ) {
        // Preserve the Compose artwork and Material theme. This sibling is
        // purely decorative: it must not compete with the real native control.
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)
                .clearAndSetSemantics { }
                .padding(horizontal = 2.dp, vertical = 5.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier.widthIn(max = 64.dp).fillMaxWidth().height(26.dp),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(glyph, Modifier.size(23.dp), tint = iconTint)
            }
            Spacer(Modifier.height(2.dp))
            Text(
                stringResource(visibleTitle),
                style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp, fontWeight = FontWeight.Medium),
                color = labelTint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
        // A real Android View covers the entire touch target. Native click,
        // focus/keyboard, ripple and accessibility share a single control.
        // We never create a second virtual Compose click action.
        val ripple = colors.onSurface.copy(alpha = 0.16f).toArgb()
        AndroidView(
            factory = { context -> DialerTabControl(context) },
            modifier = Modifier.matchParentSize(),
            update = { view -> view.bind(accessibleName, isSelected, ripple, onNavigate, actionable) },
        )
    }
}


// Native Android accessibility state avoids stale virtual Compose tab nodes
// observed on API 29 and current Android. The framework announces selection
// and exposes ACTION_CLICK only while this tab can actually change screens.
private class DialerTabControl(context: Context) : View(context) {
    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        isFocusable = true
        val mask = GradientDrawable().apply {
            setColor(android.graphics.Color.WHITE)
            cornerRadius = 12f * resources.displayMetrics.density
        }
        background = RippleDrawable(ColorStateList.valueOf(android.graphics.Color.TRANSPARENT), null, mask)
    }

    fun bind(label: String, active: Boolean, rippleColor: Int, onNavigate: () -> Unit, actionable: Boolean = !active) {
        val changed = contentDescription?.toString() != label || isSelected != active || isClickable != actionable
        contentDescription = label
        isSelected = active
        if (actionable) setOnClickListener { onNavigate() } else setOnClickListener(null)
        isClickable = actionable
        isFocusable = true
        (background as RippleDrawable).setColor(ColorStateList.valueOf(rippleColor))
        if (changed && isAttachedToWindow) sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isSelected = isSelected
        info.isClickable = isClickable
        if (!isClickable) info.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
    }
}

@Composable
private fun DockAction(glyph: PhoneGlyph, title: Int, active: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val label = stringResource(title)
    Box(
        Modifier.size(58.dp).clip(CircleShape)
            .background(if (active) colors.primary.copy(alpha = .12f) else colors.surfaceContainerHigh.copy(alpha = .94f))
            .border(BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .75f)), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(glyph, Modifier.size(26.dp).clearAndSetSemantics { }, tint = if (active) colors.primary else colors.onSurface)
        AndroidView(
            factory = { DialerTabControl(it) },
            modifier = Modifier.matchParentSize(),
            update = { it.bind(label, active, colors.onSurface.copy(alpha = 0.16f).toArgb(), onClick, actionable = true) },
        )
    }
}
