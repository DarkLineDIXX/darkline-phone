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
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import com.darkline.phone.telecom.Session
import com.darkline.phone.telecom.InCallActivity
import com.darkline.phone.telecom.callState
import com.darkline.phone.telecom.tr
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.Color
import com.darkline.phone.contactdetail.InternalContactEditor
import com.darkline.phone.contactdetail.InternalContactDetail
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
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
import com.darkline.phone.businesscard.PersonalCardForeground
import com.darkline.phone.debug.DebugLabCode
import com.darkline.phone.debug.DebugLabScreen
import com.darkline.phone.integrations.CallProvider
import com.darkline.phone.integrations.ProviderCallKind
import com.darkline.phone.integrations.ProviderCallPlan
import com.darkline.phone.integrations.ProviderCalls
import com.darkline.phone.media.IncomingVideoPreviewBackdrop
import com.darkline.phone.media.NoisePreviewScreen
import com.darkline.phone.diagnostics.DiagnosticsActivity
import com.darkline.phone.media.ArchiveHub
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
/** Provider snapshots are immutable. Keep composition identity O(1), not List.hashCode over thousands of rows on every key press. */
private class SnapshotIdentity(private val source:Any?) {
    override fun hashCode():Int = System.identityHashCode(source)
    override fun equals(other:Any?):Boolean = other is SnapshotIdentity && source === other.source
}
private data class PendingCall(val number: String)
private data class ExportRequest(val format: ExportFormat,val rows:List<HistoryEvent>,val fields:Set<HistoryExportField>)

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
    val phoneStateHolder = rememberSaveableStateHolder()
    var phoneSettingsPage by rememberSaveable { mutableStateOf("main") }
    var labParent by rememberSaveable { mutableStateOf(Panel.Keypad) }
    var dialpadParent by rememberSaveable {mutableStateOf(Panel.Recent)}
    var contactSettingsParent by rememberSaveable { mutableStateOf(Panel.Contacts) }
    var padExpanded by rememberSaveable { mutableStateOf(false) }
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
    var recentSearches by remember { mutableStateOf<List<String>>(emptyList()) }
    fun recordSearch(){val value=search.trim();if(value.isNotEmpty())recentSearches=(listOf(value)+recentSearches.filterNot{it==value}).take(6)}
    var number by rememberSaveable { mutableStateOf("") }
    // Only locally typed keypad edits may open the private test lab.
    // External ACTION_DIAL and provider/contact prefill never do so automatically.
    var localDialEdit by rememberSaveable { mutableStateOf(false) }
    var period by rememberSaveable {mutableIntStateOf(0)}
    var lineFilter by remember {mutableStateOf<String?>(null)}
    var showFacets by remember {mutableStateOf(false)}
    var showStats by remember {mutableStateOf(false)}
    var filter by rememberSaveable { mutableStateOf<CallKind?>(null) }
    var accountFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var editingContact by remember { mutableStateOf(false) }
    var editorContact by remember { mutableStateOf<ContactNumber?>(null) }
    var editorNumber by remember { mutableStateOf<String?>(null) }
    val blockedPrefs=remember(activity){activity.getSharedPreferences("darkline_blocked_display",Context.MODE_PRIVATE)}
    var includeBlocked by rememberSaveable { mutableStateOf(blockedPrefs.getBoolean("include_blocked",false)) }
    var hiddenBlocked by remember { mutableStateOf(blockedPrefs.getStringSet("numbers",emptySet()).orEmpty().toSet()) }
    var removedBlocked by remember { mutableStateOf(blockedPrefs.getStringSet("entries",emptySet()).orEmpty().toSet()) }
    var blockedDelete by remember { mutableStateOf<HistoryEvent?>(null) }
    var hideInstead by remember { mutableStateOf<HistoryEvent?>(null) }
    var deleteAfterGrant by remember { mutableStateOf<HistoryEvent?>(null) }
    val simStore=remember(activity){SimPreferenceStore(activity)}
    var simEditor by remember { mutableStateOf(false) }
    var simContact by remember { mutableStateOf<ContactNumber?>(null) }
    var simRevision by remember {mutableIntStateOf(0)}
    var dialing by remember {mutableStateOf(false)}
    var dialRequest by remember {mutableIntStateOf(0)}
    var openHistory by remember { mutableStateOf<HistoryGroup?>(null) }
    var openContact by remember { mutableStateOf<ContactNumber?>(null) }
    var pendingCall by remember { mutableStateOf<PendingCall?>(null) }
    var providerPlan by remember { mutableStateOf<Pair<CallProvider, ProviderCallPlan>?>(null) }
    var providerBusy by remember { mutableStateOf(false) }
    var providerRequest by remember { mutableIntStateOf(0) }
    var exportFields by remember {mutableStateOf(HistoryExportField.values().toSet())}
    var labelFor by remember {mutableStateOf<String?>(null)}
    var labelRevision by remember {mutableIntStateOf(0)}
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

    // Each independent provider has its own immutable request key. key() discards the
    // previous result immediately on revocation/provider invalidation (not just on IO completion).
    val contactRev=activity.contactsRevision
    val historyRev=activity.historyRevision
    val contactSnapshot by key(changes,contactRev,loadRetry,canReadContacts) { produceState<DirectorySnapshot?>(null) {
        value=if(canReadContacts) activity.fetchContactsSnapshot() else DirectorySnapshot()
    } }
    val historySnapshot by key(changes,historyRev,loadRetry,canReadHistory) { produceState<DirectorySnapshot?>(null) {
        value=if(canReadHistory) activity.fetchHistorySnapshot() else DirectorySnapshot()
    } }
    val accounts by key(changes,loadRetry) { produceState(emptyList<DialAccount>()) {
        value = withContext(Dispatchers.IO) { DialerTelecom.accounts(activity) }
    } }
    val eventRows = if(canReadHistory) historySnapshot?.events.orEmpty() else emptyList()
    val shownEventRows=remember(SnapshotIdentity(eventRows),removedBlocked){eventRows.filterNot{it.kind==CallKind.Blocked && blockedEntryKey(it) in removedBlocked}}
    fun deleteBlocked(event:HistoryEvent){
        if(event.kind!=CallKind.Blocked)return
        task.launch {
            val removed=withContext(Dispatchers.IO){removeExactBlockedCall(activity,event)}
            if(removed){loadRetry++;if(openHistory?.entries?.any{it.id==event.id && it.timestamp==event.timestamp}==true)openHistory=null;snack.showSnackbar(activity.tr("Entry removed","Запись удалена"))}
            else hideInstead=event
        }
    }
    val writeCallPermission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){granted ->
        val pending=deleteAfterGrant;deleteAfterGrant=null
        if(pending!=null){if(granted)deleteBlocked(pending) else hideInstead=pending}
    }
    val contactRows = if(canReadContacts) contactSnapshot?.contacts.orEmpty() else emptyList()
    val region = remember(changes) { activity.regionForDialing() }
    val directoryIndex by key(changes,contactRev,loadRetry,region,SnapshotIdentity(contactSnapshot)) {
        produceState<ContactDirectoryIndex?>(null) {
            if(contactSnapshot!=null && canReadContacts) value=withContext(Dispatchers.Default){ buildContactDirectoryIndex(contactRows,region) }
        }
    }
    val favoritesStore=remember(activity){ContactFavoritesStore(activity)}
    var favoritesRevision by remember{mutableIntStateOf(0)}
    val pinnedRows by key(SnapshotIdentity(directoryIndex),canEditProtected,favoritesRevision,canReadContacts){produceState<List<ContactNumber>>(emptyList()){
        val index=directoryIndex ?: return@produceState
        if(canEditProtected && canReadContacts)value=withContext(Dispatchers.IO){
            runCatching{favoritesStore.entries().mapNotNull{index.resolveFavorite(it)}}.getOrDefault(emptyList())
        }
    }}
    fun changePin(row:ContactNumber,mode:String){
        if(!canReadContacts || !canEditProtected || row.lookupKey.isNullOrBlank())return
        val safe=directoryIndex?.uniqueLookupKey(row.number,region)==row.lookupKey
        if(!safe) return
        task.launch{
            val ok=withContext(Dispatchers.IO){runCatching{when(mode){
                "pin"->favoritesStore.setPinned(row.lookupKey,row.number,region,true)
                "unpin"->favoritesStore.setPinned(row.lookupKey,row.number,region,false)
                else->favoritesStore.move(row.lookupKey,row.number,region,if(mode=="up")-1 else 1)
            }}.getOrDefault(false)}
            if(ok)favoritesRevision++ else notify(R.string.ui_quick_error)
        }
    }
    val providerKinds by key(number,dialpadVisible,contactRev,changes) { produceState<Map<CallProvider,ProviderCallKind>>(emptyMap()){
        if(!dialpadVisible || dialString(number)==null)return@produceState
        kotlinx.coroutines.delay(250)
        value=listOf(CallProvider.Telegram,CallProvider.WhatsApp,CallProvider.Meet).associateWith { provider ->
            try { ProviderCalls.prepare(activity,provider,number,activity.regionForDialing().orEmpty()).kind }
            catch(e:CancellationException){throw e}catch(_:Exception){ProviderCallKind.Unavailable}
        }
    } }
    val currentIndex=directoryIndex?.searchIndex
    val contactMap=directoryIndex?.contactByNumber.orEmpty()
    val keypadSuggestions by key(SnapshotIdentity(currentIndex), number,dialpadVisible){ produceState<List<ContactNumber>>(emptyList()) {
        if(dialpadVisible && currentIndex!=null && number.isNotBlank()) value=withContext(Dispatchers.Default){ currentIndex.search(number,limit=20,suggestionsOnly=true) }
    } }
    val visibleContacts by key(SnapshotIdentity(contactRows),SnapshotIdentity(currentIndex),search,panel,searchOpen){ produceState<List<ContactNumber>>(emptyList()) {
        if(panel==Panel.Contacts || searchOpen) value=if(search.isBlank())contactRows else withContext(Dispatchers.Default){currentIndex?.search(search).orEmpty()}
    } }
    val loadedLabels by produceState<Map<String, String>>(emptyMap(), changes, panel, canEditProtected,labelRevision) {
        if (!canEditProtected) value = emptyMap()
        else if (panel == Panel.Recent || searchOpen) value = withContext(Dispatchers.IO) { CallerLabels.all(activity) }
    }
    val localLabels = if (canEditProtected) loadedLabels else emptyMap()
    val localLabelIndex = remember(localLabels) { CallerLabelIndex(localLabels) }
    val clock=rememberPhoneCalendar()
    val zone=clock.first
    val today=clock.second
    val lineOptions by key(SnapshotIdentity(eventRows)) {produceState<List<String?>?>(null){
        value=withContext(Dispatchers.Default){eventRows.map{it.accountId}.distinct()}
    }}
    val historySelection by key(SnapshotIdentity(shownEventRows),period,lineFilter,today,zone) {produceState<List<HistoryEvent>?>(null){
        value=withContext(Dispatchers.Default){
            filterHistory(shownEventRows,HistoryFilter(
                accountIds=if(lineFilter==null) null else setOf(lineFilter?.takeIf{it.isNotEmpty()}),
                fromDay=if(period>0)today.minusDays((period-1).toLong()) else null,
                throughDay=if(period>0)today else null),zone)
        }
    }}
    val statData by key(showStats,SnapshotIdentity(historySelection)){produceState<HistoryStats?>(null){
        if(showStats)historySelection?.let{ rows->value=withContext(Dispatchers.Default){historyStats(rows)} }
    }}
    val groupedResult by key(SnapshotIdentity(shownEventRows),SnapshotIdentity(historySelection),search,filter,SnapshotIdentity(contactMap),region,panel,SnapshotIdentity(localLabels),zone,searchOpen,hiddenBlocked,includeBlocked) { produceState<List<HistoryDay>?>(null) {
        value=withContext(Dispatchers.Default) { groupHistoryByDay((if(searchOpen)shownEventRows else historySelection.orEmpty()).filter{event ->
            if(event.kind!=CallKind.Blocked)true else if(searchOpen)blockedNumberKey(event,region) !in hiddenBlocked else filter==CallKind.Blocked || (includeBlocked && filter==null && blockedNumberKey(event,region) !in hiddenBlocked)},if(panel==Panel.Recent || searchOpen) search else "",if(searchOpen)null else filter,region,contactMap,localLabels,zone) }
    } }
    val grouped=groupedResult.orEmpty()
    val aliasNames by key(accounts,simRevision){produceState<Map<String,String>>(emptyMap()){
        value=withContext(Dispatchers.IO){accounts.mapNotNull{a->runCatching { simStore.alias(a.handle)?.label }.getOrNull()?.let{a.handle.id to it}}.toMap()}
    }}
    val accountLabels = remember(accounts,aliasNames) {
        accounts.mapIndexed { index, a ->
            a.handle.id to (aliasNames[a.handle.id]?.let{cleanDialAccountLabel(a.slot,it)} ?: a.label)
        }.toMap()
    }
    val historicalLineNames=remember(lineOptions,accountLabels,accounts){ lineOptions.orEmpty().filterNotNull().mapNotNull{id->accountLabels[id]?.takeIf { accounts.count{a->a.handle.id==id}==1 }?.let{id to it}}.toMap() }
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
            val done = withContext(Dispatchers.IO) { activity.writeHistory(uri, selection.format, selection.rows,historicalLineNames,selection.fields) }
            notify(if (done) R.string.ui_export_complete else R.string.ui_export_error)
        }
    }
    val launcherJson = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val selection = exportRequest
        exportRequest = null
        if (uri != null && selection != null) task.launch {
            val done = withContext(Dispatchers.IO) { activity.writeHistory(uri, selection.format, selection.rows,historicalLineNames,selection.fields) }
            notify(if (done) R.string.ui_export_complete else R.string.ui_export_error)
        }
    }

    fun navigate(next: Panel) {
        // Recheck durable journal at entry; a restore can start between UI recompositions.
        val allowed = activity.settingsRecoveryGate() == SettingsRecoveryGate.Open
        if (next == Panel.Settings && panel in listOf(Panel.Recent, Panel.Contacts, Panel.ArchivedMessages)) settingsParent = panel
        if(next==Panel.Keypad && panel in listOf(Panel.Recent,Panel.ArchivedMessages,Panel.Contacts) && !dialpadVisible) dialpadParent=panel
        if (next == Panel.DebugLab) labParent = if (panel == Panel.Settings) Panel.Settings else Panel.Keypad
        if (next == Panel.ContactSettings) contactSettingsParent = if(panel == Panel.Settings) Panel.Settings else Panel.Contacts
        if (next != Panel.Keypad) padExpanded=false
        if (next == Panel.BusinessCard) businessCardParent = if (panel == Panel.Contacts) Panel.Contacts else Panel.Settings
        dialRequest++; dialing=false; simEditor=false; simContact=null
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
        if(!localDialEdit || !dialpadVisible || panel!=Panel.Recent || raw!=number || !DebugLabCode.active(activity,raw)) return false
        openDebugLab()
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
        // Never make callers wait for preference IO or a SIM picker for an emergency.
        // If emergency status cannot be determined, Telecom decides with no routing hint.
        val emergency=runCatching { activity.getSystemService(android.telephony.TelephonyManager::class.java)?.isEmergencyNumber(valid) }.getOrNull()
        if(emergency!=false || !isDialer) { notify(activity.call(valid));return }
        if(account!=null) {notify(activity.call(valid,account.handle));return}
        if(dialing) return
        val request=++dialRequest; dialing=true
        val lookup=directoryIndex?.uniqueLookupKey(valid,region)
        task.launch {
            try {
                val choice=withContext(Dispatchers.IO){
                    runCatching { simStore.resolve(lookup,valid,region,accounts.map{it.handle}) }.getOrDefault(SimRouting.Ask)
                }
                if(request!=dialRequest || !activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@launch
                when(choice) {
                    SimRouting.Ask -> if(accounts.isEmpty()) notify(activity.call(valid)) else pendingCall=PendingCall(valid)
                    SimRouting.SystemDefault -> notify(activity.call(valid))
                    is SimRouting.Specific -> {
                        if(accounts.any{it.handle==choice.handle}) notify(activity.call(valid,choice.handle)) else pendingCall=PendingCall(valid)
                    }
                }
            } finally { if(request==dialRequest) dialing=false }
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
                if (plan.kind == ProviderCallKind.Unavailable || plan.kind==ProviderCallKind.OpenApp) notify(R.string.ui12_provider_unavailable)
                else if(fromKeypad && providerKinds[provider]==plan.kind){
                    if(!ProviderCalls.launch(activity,plan))notify(R.string.ui12_provider_unavailable)
                } else providerPlan = provider to plan
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (request == providerRequest) notify(R.string.ui12_provider_unavailable) }
            finally { if (request == providerRequest) providerBusy = false }
        }
    }
    fun shareExport(rows: List<HistoryEvent>, format: ExportFormat) {
        if(rows.isEmpty() || exportFields.isEmpty() || !activity.hasGrant(Manifest.permission.READ_CALL_LOG)) return
        exportRequest = ExportRequest(format, rows.toList(),exportFields.toSet())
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
        dialpadVisible=false; editorContact=null; editorNumber=raw; editingContact=true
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
        if (localDialEdit && dialpadVisible && DebugLabCode.matches(number) && DebugLabCode.active(activity,number)) openDebugLab()
    }
    LaunchedEffect(canReadContacts, canReadHistory) {
        if (!canReadContacts) openContact = null
        if (!canReadHistory) openHistory = null
    }
    LaunchedEffect(contactRev,canReadContacts) { if(!canReadContacts){simContact=null;simEditor=false} }
    fun back() {
        when {
            editingContact -> editingContact=false
            openHistory != null -> openHistory = null
            openContact != null -> openContact = null
            dialpadVisible -> { dialpadVisible = false; if(dialpadParent!=Panel.Recent) navigate(dialpadParent) }
            searchOpen -> { searchOpen = false; search = "" }
            panel == Panel.DebugLab -> navigate(labParent)
            panel == Panel.BusinessCard -> navigate(businessCardParent)
            panel in listOf(Panel.PhoneSettings, Panel.Screening, Panel.Speed, Panel.Legal, Panel.About, Panel.Noise) -> navigate(Panel.Settings)
            panel == Panel.ContactSettings -> navigate(contactSettingsParent)
            panel == Panel.Settings -> navigate(settingsParent)
            else -> navigate(Panel.Recent)
        }
    }
    BackHandler(editingContact || panel != Panel.Recent || dialpadVisible || openHistory != null || openContact != null || searchOpen, onBack = ::back)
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
        Panel.PhoneSettings -> { PhoneSettings(initialPage = phoneSettingsPage) { navigate(Panel.Settings) }; return }
        Panel.Screening -> { ScreeningSettings { navigate(Panel.Settings) }; return }
        Panel.DebugLab -> {
            DebugLabScreen(onBack = { navigate(labParent) },
                videoPreview = { modifier -> IncomingVideoPreviewBackdrop(modifier) },
                noisePreview = { back -> NoisePreviewScreen(onBack = back) })
            return
        }
        Panel.BusinessCard -> { BusinessCardScreen(onBack = { navigate(businessCardParent) }); return }
        Panel.Noise -> { NoisePreviewScreen(onBack = { navigate(Panel.Settings) }); return }
        else -> Unit
    }

    if(editingContact){
        InternalContactEditor(activity,editorContact,editorNumber,onClose={editingContact=false},onSaved={editingContact=false;openContact=null;loadRetry++})
        return
    }
    val detail = openHistory != null || openContact != null
    // Capture the actual screen in this parent composition. Scaffold's footer
    // slot receives a new immutable value on every route change, rather than
    // consulting a previously captured delegated state in its subcomposition.
    val screen=LocalConfiguration.current
    val rail=screen.screenWidthDp>=600
    val split=rail && screen.screenWidthDp>=840 && screen.screenHeightDp>=480
    val rootPanel=panel.takeIf { it in listOf(Panel.Recent,Panel.Contacts,Panel.ArchivedMessages) }
    val session by Session.stream.collectAsState()
    val nfcReady by PersonalCardForeground.ready.collectAsState()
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
    val historyToExport=remember(canReadHistory,openHistory,historySelection,filter,includeBlocked,hiddenBlocked){if(!canReadHistory)emptyList() else openHistory?.entries ?: historySelection.orEmpty().filter{event->if(filter!=null)event.kind==filter else event.kind!=CallKind.Blocked || (includeBlocked && blockedNumberKey(event,region) !in hiddenBlocked)}}
    val keyboard = LocalSoftwareKeyboardController.current
    val searchFocus = remember { FocusRequester() }
    LaunchedEffect(searchOpen, detail, panel) {
        if (searchOpen && !detail && panel in listOf(Panel.Contacts, Panel.Recent, Panel.ArchivedMessages)) {
            searchFocus.requestFocus()
            keyboard?.show()
        }
    }

    val headerActions: @Composable RowScope.() -> Unit = {

                    if (!detail && panel == Panel.Contacts && !searchOpen) {
                        var more by remember { mutableStateOf(false) }
                        Box {
                            GlyphButton(PhoneGlyph.More,stringResource(R.string.ui11_contact_settings),{ more=true })
                            DropdownMenu(more,{more=false}) {
                                DropdownMenuItem(text={Text(stringResource(R.string.ui_contact_add))},onClick={more=false;onCreateContact()})
                                DropdownMenuItem(text={Text(stringResource(R.string.ui11_contact_settings))},onClick={more=false;navigate(Panel.ContactSettings)})
                            }
                        }
                    }
                    if (!detail && panel in listOf(Panel.Recent, Panel.Contacts, Panel.ArchivedMessages)) {
                        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = .92f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .8f))) {
                            Row(Modifier.prismShell(),verticalAlignment = Alignment.CenterVertically) {
                                GlyphButton(
                                    if (searchOpen) PhoneGlyph.Close else PhoneGlyph.Search,
                                    stringResource(if (searchOpen) R.string.ui_clear_search else R.string.ui_search),
                                    { if (searchOpen) { search = ""; searchFocus.requestFocus();keyboard?.show() } else { dialpadVisible = false; searchOpen = true } },
                                )
                                if (!searchOpen) GlyphButton(PhoneGlyph.Settings, stringResource(R.string.ui_settings), {
                                    navigate(Panel.Settings)
                                })
                            }
                        }
                    }

                    if (openHistory != null && historyToExport.isNotEmpty()) {
                        GlyphButton(PhoneGlyph.More, stringResource(R.string.ui_export_history), { exportMenu = true })
                    }
    }

    androidx.compose.runtime.CompositionLocalProvider(LocalCallCalendar provides clock) { Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets=WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal+WindowInsetsSides.Top),
        topBar = {
            // Large, quiet title and separate utility capsule on browsing pages.
            // A compact header when dialing leaves the full 3×4 keypad reachable.
            Column(Modifier.fillMaxWidth().animateContentSize(tween(160))) {
                session.calls.firstOrNull()?.let { current ->
                    Surface(onClick={activity.startActivity(InCallActivity.intent(activity,false))},modifier=Modifier.fillMaxWidth().statusBarsPadding(),
                        color=MaterialTheme.colorScheme.primaryContainer,contentColor=MaterialTheme.colorScheme.onPrimaryContainer) {
                        Row(Modifier.heightIn(min=48.dp).padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                            Glyph(PhoneGlyph.Call,Modifier.size(20.dp))
                            Text(activity.tr("Return to call","Вернуться к звонку")+" · "+callState(activity,current.state),style=MaterialTheme.typography.labelLarge)
                        }
                    }
                }
                if(openContact!=null){Spacer(Modifier.statusBarsPadding())} else if(dialpadVisible){Spacer(Modifier.statusBarsPadding())} else if (footerPanel != null && !searchOpen) {
                    val colors=MaterialTheme.colorScheme
                    Column(Modifier.fillMaxWidth().statusBarsPadding().padding(start=16.dp,end=16.dp,top=5.dp,bottom=4.dp),verticalArrangement=Arrangement.spacedBy(9.dp)) {
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            val searchLabel=if(panel==Panel.Contacts)activity.tr("Search contacts","Поиск контактов") else activity.tr("Search call history","Поиск по журналу")
                            Surface(onClick={dialpadVisible=false;searchOpen=true},modifier=Modifier.weight(1f).heightIn(min=48.dp),shape=CircleShape,
                                color=colors.surfaceContainerHigh.copy(alpha=.72f),border=BorderStroke(1.dp,colors.outlineVariant)) {
                                Row(Modifier.prismShell().padding(horizontal=14.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)){
                                    Glyph(PhoneGlyph.Search,Modifier.size(22.dp),colors.primary);Text(searchLabel,style=MaterialTheme.typography.bodyMedium,color=colors.onSurfaceVariant,maxLines=1)
                                }
                            }
                            Surface(shape=CircleShape,color=colors.surfaceContainerHigh.copy(alpha=.72f),border=BorderStroke(1.dp,colors.outlineVariant)) {
                                Box { GlyphButton(PhoneGlyph.Settings,stringResource(R.string.ui_settings),{navigate(Panel.Settings)});if(nfcReady)Box(Modifier.align(Alignment.TopEnd).size(12.dp).background(colors.primary,CircleShape).semantics{contentDescription=activity.tr("NFC business card ready","Визитка NFC готова")}) }
                            }
                        }
                        Row(Modifier.fillMaxWidth().heightIn(min=46.dp),verticalAlignment=Alignment.CenterVertically){
                            if(panel==Panel.Recent && filter==CallKind.Blocked)GlyphButton(PhoneGlyph.Back,stringResource(R.string.ui_back),{filter=null})
                            Text(if(panel==Panel.Recent)if(filter==CallKind.Blocked)activity.tr("Blocked","Блокировки") else activity.tr("Call history","Журнал") else stringResource(title),
                                Modifier.weight(1f),style=MaterialTheme.typography.headlineMedium.copy(fontWeight=FontWeight.SemiBold,letterSpacing=(-.5).sp),maxLines=1,overflow=TextOverflow.Ellipsis)
                            if(panel==Panel.Contacts){ Surface(shape=CircleShape,color=colors.primaryContainer) {GlyphButton(PhoneGlyph.Add,stringResource(R.string.ui_contact_add),{onCreateContact()})} }
                            if(panel==Panel.Recent && filter==CallKind.Blocked) Text(activity.tr("Calls: ","Вызовов: ")+remember(SnapshotIdentity(shownEventRows)){shownEventRows.count{it.kind==CallKind.Blocked}},style=MaterialTheme.typography.labelMedium,color=colors.primary)
                        }
                    }
                } else TopAppBar(
                title = {
                    if (searchOpen && !detail && panel in listOf(Panel.Contacts,Panel.Recent,Panel.ArchivedMessages)) {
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
                                    activity.tr("Contacts and calls","Контакты и звонки"),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { recordSearch();keyboard?.hide() }),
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
        snackbarHost = { SnackbarHost(snack) },
    ) { padding ->
        val colors = MaterialTheme.colorScheme
        val bodyBrush = remember(colors.surface, colors.surfaceContainerLowest) {
            Brush.verticalGradient(listOf(colors.surface, colors.surfaceContainerLowest.copy(alpha = .42f), colors.surface))
        }
        val dockVisible=footerPanel!=null && !rail && !dialpadVisible && !searchOpen
        val navBottom=WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val dockInset=if(dockVisible)86.dp+navBottom else 12.dp
        val glassEnabled=rememberPrismBlurEnabled() && dockVisible
        val backdrop=rememberGraphicsLayer()
        var sourceOrigin by remember { mutableStateOf(Offset.Zero) }
        var dockOrigin by remember { mutableStateOf(Offset.Zero) }
        Box(Modifier.fillMaxSize().padding(padding).background(bodyBrush)) {
        Row(Modifier.fillMaxSize().padding(bottom=if(dockVisible)0.dp else navBottom).then(if(searchOpen)Modifier.imePadding() else Modifier).onGloballyPositioned{sourceOrigin=it.positionInRoot()}.then(if(glassEnabled) Modifier.drawWithContent { backdrop.record { this@drawWithContent.drawContent() }; drawLayer(backdrop) } else Modifier)) {
        if(rail && rootPanel!=null) PrismRail(rootPanel.name,dialpadVisible,{index->navigate(listOf(Panel.Recent,Panel.Contacts,Panel.ArchivedMessages)[index])},{
            if(dialpadVisible) back() else navigate(Panel.Keypad)
        })
        if(split && detail && !searchOpen && rootPanel in listOf(Panel.Recent,Panel.Contacts)) {
            Box(Modifier.width(300.dp).fillMaxHeight().background(colors.surfaceContainerLow)) {
                PrismSearchResults(activity,if(panel==Panel.Contacts)contactRows else emptyList(),if(panel==Panel.Recent)grouped else emptyList(),
                    contactMap, onContact={openContact=it;openHistory=null}, onHistory={openHistory=it;openContact=null},showPrompt=false)
            }
        }
        Box(Modifier.weight(1f).fillMaxHeight()) {
            val history = if(canReadHistory) openHistory?.let { chosen ->
                val ids=remember(chosen) { chosen.entries.mapTo(hashSetOf()){it.id} }
                val current=remember(chosen,eventRows){eventRows.filter{it.id in ids}}
                if(current.isEmpty()) null else chosen.copy(entries=current)
            } else null
            val contact = if(canReadContacts) openContact?.let{r->contactRows.firstOrNull{it.id==r.id && it.contactId==r.contactId && it.lookupKey==r.lookupKey && it.number==r.number}} else null
            when {
                history != null -> HistoryDetail(
                    group = history,
                    contacts = contactMap,
                    region = region,
                    accounts = historicalLineNames,
                    onDial = { dial(it) },
                    onCopy = ::onCopy,
                    onContact = ::onCreateContact,
                    onProvider = ::openProvider,
                    quickBlock = quickBlock?.takeIf { canEditProtected && it.first == history.latest.id }?.second,
                    label = localLabelIndex.lookup(canonicalNumber(history.latest.number,history.latest.regionIso ?: region) ?: history.key),
                    onBlock = { blockConfirm = it },
                )
                contact != null -> InternalContactDetail(
                    activity=activity,
                    contact = contact,
                    onBack={openContact=null},
                    related = contactRows.filter { it.contactId == contact.contactId },
                    onSim = { row -> simContact=row; simEditor=true },
                    pinned=pinnedRows,onPin=::changePin,
                    onEdit={
                        editorContact=contact;editorNumber=null;editingContact=true
                    },
                    history=if(canReadHistory) eventRows else emptyList(),region=region,
                    onHistory={group->openContact=null;openHistory=group},
                    onDial = { dial(it) },
                    onCopy = ::onCopy,
                    onProvider = ::openProvider,
                )
                searchOpen && rootPanel != null -> PrismSearchResults(activity,visibleContacts,grouped,contactMap,
                    onContact={recordSearch();openContact=it;keyboard?.hide()},onHistory={recordSearch();openHistory=it;keyboard?.hide()},showPrompt=search.isBlank(),
                    onDial={recordSearch();dial(it)},pinned=pinnedRows,recentSearches=recentSearches,onRecentSearch={search=it},onRemoveRecent={q->recentSearches=recentSearches.filterNot{it==q}},onClearRecent={recentSearches=emptyList()},
                    contactsReady=contactSnapshot!=null && (!canReadContacts || currentIndex!=null),historyReady=historySnapshot!=null && groupedResult!=null,
                    canReadContacts=canReadContacts && contactSnapshot?.contactsError!=true,canReadHistory=canReadHistory && historySnapshot?.historyError!=true)
                panel == Panel.Settings && !canEditProtected -> SettingsRecoveryNotice(recoveryGate, activity::retrySettingsRecovery)
                panel == Panel.Settings -> phoneStateHolder.SaveableStateProvider("main-settings") { SettingsCenter(
                    activity = activity,
                    onPhone = { phoneSettingsPage=it; navigate(Panel.PhoneSettings) },
                    onContacts = { navigate(Panel.ContactSettings) },
                    onLab = ::openDebugLab,
                    onSim = {simContact=null;simEditor=true},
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
                ) }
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
                    onManage = { navigate(Panel.Contacts) },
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
                panel == Panel.ArchivedMessages -> ArchiveHub(embedded = true,contentBottomPadding=dockInset) { navigate(Panel.Recent) }
                panel == Panel.Contacts -> ContactsPane(
                    rows = visibleContacts,
                    allRows = contactRows,
                    bottomInset=dockInset,accountFilter=accountFilter,onAccountFilter={accountFilter=it},nfcReady=nfcReady,
                    pinned=pinnedRows, onPin=::changePin,
                    search = search,
                    hideDuplicates = hideContactDuplicates,
                    setHideDuplicates = ::updateDuplicateDisplay,
                    favoritesOnly = contactFavoritesOnly,
                    ascending = ascendingContacts,
                    allowed = canReadContacts,
                    loading = contactSnapshot == null || (search.isNotBlank() && currentIndex == null),
                    failed = contactSnapshot?.contactsError == true,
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
                    val showSheetHandle = dialpadVisible
                    // Keep the sheet close to its content height on taller phones;
                    // use the remaining area for real Recents rather than an empty gap.
                    val preferredSheet = if(padExpanded || maxHeight<570.dp || LocalDensity.current.fontScale>=1.5f || maxWidth>maxHeight) maxHeight else 626.dp.coerceAtMost(maxHeight)
                    val remainingHistory = (maxHeight - preferredSheet).coerceAtLeast(0.dp)
                    val historyHeight = if (!dialpadVisible) maxHeight else if (remainingHistory >= 64.dp) remainingHistory else 0.dp
                    Column(Modifier.fillMaxSize()) {
                        if (historyHeight > 0.dp) Box(Modifier.fillMaxWidth().height(historyHeight)) {
                            HistoryPane(
                    modifier = Modifier.fillMaxSize(),
                    compactOverlay = dialpadVisible,
                    bottomInset=if(dialpadVisible)12.dp else dockInset,
                    blockedCount=remember(SnapshotIdentity(shownEventRows)){shownEventRows.count{it.kind==CallKind.Blocked}},missedCount=remember(SnapshotIdentity(shownEventRows)){shownEventRows.count{it.kind==CallKind.Missed}},hiddenBlocked=hiddenBlocked,
                    includeBlocked=includeBlocked,onIncludeBlocked={includeBlocked=it;blockedPrefs.edit().putBoolean("include_blocked",it).apply()},
                    canRestoreHiddenEntries=removedBlocked.isNotEmpty(),onRestoreHiddenEntries={removedBlocked=emptySet();blockedPrefs.edit().remove("entries").apply()},
                    onToggleBlockedNumber={key->hiddenBlocked=if(key in hiddenBlocked)hiddenBlocked-key else hiddenBlocked+key;blockedPrefs.edit().putStringSet("numbers",hiddenBlocked).apply()},
                    onRemoveBlocked={blockedDelete=it},
                    groups = grouped,
                    onSelectLine={raw->pendingCall=PendingCall(raw)},
                    onOpenRelated={row->openContact=row;openHistory=null},
                    onLocalLabel=if(canEditProtected) {raw->labelFor=raw} else null,
                    onFacets = { showFacets=true }, onStats={showStats=true},
                    facetsActive=period!=0 || lineFilter!=null, onClearFacets={period=0;lineFilter=null;filter=null},
                    filter = filter,
                    onFilter = { filter = it },
                    contacts = contactMap,
                    region = region,
                    accounts = historicalLineNames,
                    isDialer = isDialer,
                    canRead = canReadHistory,
                    alertGate = alertGate,
                    localLabels = localLabels,
                    loading = historySnapshot == null || (canReadHistory && (historySelection==null || groupedResult==null)),
                    failed = historySnapshot?.historyError == true,
                    filtered = search.isNotBlank() || filter != null || lineFilter!=null || period!=0,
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
                            Column(Modifier.fillMaxSize().prismShell()) {
                                if (showSheetHandle) {
                                    val threshold=with(LocalDensity.current){24.dp.toPx()}
                                    val collapse:()->Unit={if(padExpanded)padExpanded=false else back()}
                                    Box(Modifier.fillMaxWidth().height(56.dp)) {
                                    Text(activity.tr("Dial number","Набор номера"),Modifier.align(Alignment.BottomStart).padding(start=18.dp,bottom=3.dp),style=MaterialTheme.typography.titleLarge)
                                    Box(Modifier.fillMaxWidth(.68f).align(Alignment.TopCenter).height(22.dp).pointerInput(padExpanded,threshold){
                                        var dy=0f
                                        detectVerticalDragGestures(onDragStart={dy=0f},onDragEnd={
                                            if(dy < -threshold)padExpanded=true else if(dy>threshold)collapse()
                                        }){ change,delta -> change.consume();dy+=delta }
                                    }.semantics {
                                        contentDescription=activity.tr("Dialpad size","Размер клавиатуры")
                                        onClick(label=activity.tr("Change size","Изменить размер")){padExpanded=!padExpanded;true}
                                    },contentAlignment=Alignment.Center) {
                                        Box(Modifier.width(38.dp).height(4.dp).clip(CircleShape).background(MaterialTheme.colorScheme.outline))
                                    }
                                    Box(Modifier.align(Alignment.CenterEnd)){GlyphButton(PhoneGlyph.Close,activity.tr("Close dialpad","Свернуть клавиатуру"),::back)}
                                    }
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
                        if (pasted != null) { localDialEdit = false; number = pasted } else notify(R.string.ui_paste_invalid)
                    },
                    onCopyNumber = { if (number.isNotEmpty()) onCopy(number) },
                    onSuggested = { it.suggestedDialString()?.let { target -> localDialEdit = false; number = target } },
                    onDial = { account -> dial(number, account) },
                    providerKinds=providerKinds,
                    onProvider = { provider -> openProvider(provider, number) },
                    onContact = { dialString(number)?.let { onCreateContact(it) } },
                )

                            }
                        }
                    }
                }
            }
        } }
        if(dockVisible && footerPanel!=null){
            Box(Modifier.align(Alignment.BottomCenter).padding(start=14.dp,end=14.dp,top=9.dp,bottom=9.dp+navBottom).widthIn(max=520.dp).fillMaxWidth().clip(CircleShape)
                .onGloballyPositioned{dockOrigin=it.positionInRoot()}) {
                if(glassEnabled) Canvas(Modifier.matchParentSize().blur(16.dp)) {
                    val delta=sourceOrigin-dockOrigin
                    translate(delta.x,delta.y){drawLayer(backdrop)}
                }
                Surface(shape=CircleShape,color=colors.surfaceContainerHigh.copy(alpha=if(glassEnabled).68f else .96f),border=BorderStroke(1.dp,colors.outlineVariant.copy(alpha=.8f))) {
                    Row(Modifier.fillMaxWidth().prismShell().padding(4.dp)) {
                        DialerNavTab(PhoneGlyph.History,R.string.ui_recent,footerPanel==Panel.Recent){navigate(Panel.Recent)}
                        DialerNavTab(PhoneGlyph.Person,R.string.ui_contacts,footerPanel==Panel.Contacts){navigate(Panel.Contacts)}
                        DialerNavTab(PhoneGlyph.AnswerMachine,R.string.ui11_answer_tab,footerPanel==Panel.ArchivedMessages,visibleTitle=R.string.ui11_answer_tab_short){navigate(Panel.ArchivedMessages)}
                        DialerNavTab(PhoneGlyph.Keypad,R.string.ui_keypad,false,actionable=true){navigate(Panel.Keypad)}
                    }
                }
            }
        }
        }
    } }

    // Informational only: never gate Telecom, InCallActivity, or an ACTION_DIAL
    // launch (including a dial intent delivered while this dialog is open).
    // Back/Later permit use of the phone without storing an acknowledgement.
    if (!legalAcknowledged && !legalDeferred && activity.intent?.action != Intent.ACTION_DIAL &&
        activity.dialIntent == null && panel == Panel.Recent && !dialpadVisible && !detail && !searchOpen) {
        LegalWelcomeDialog(activity, onAcknowledged = { legalAcknowledged = true }, onLater = { legalDeferred = true })
    }

    blockedDelete?.let{entry->AlertDialog(onDismissRequest={blockedDelete=null},title={Text(activity.tr("Delete this blocked entry?","Удалить эту запись блокировки?"))},text={Text(activity.tr("Only this call at ","Только этот вызов в ")+exactTimeLabel(entry.timestamp)+activity.tr(". The blocking rule and other calls remain unchanged.",". Правило блокировки и остальные вызовы не изменятся."))},confirmButton={TextButton({blockedDelete=null;if(activity.hasGrant(Manifest.permission.WRITE_CALL_LOG))deleteBlocked(entry) else if(isDialer){deleteAfterGrant=entry;writeCallPermission.launch(Manifest.permission.WRITE_CALL_LOG)}else hideInstead=entry}){Text(activity.tr("Delete","Удалить"))}},dismissButton={TextButton({blockedDelete=null}){Text(stringResource(R.string.ui_cancel))}})}
    hideInstead?.let{entry->AlertDialog(onDismissRequest={hideInstead=null},title={Text(activity.tr("Cannot delete from Android","Не удалось удалить из Android"))},text={Text(activity.tr("You can hide only this blocked entry in DarkLine. The Android call log is unchanged.","Можно скрыть только эту запись блокировки в DarkLine. Системный журнал Android не изменится."))},confirmButton={TextButton({removedBlocked=removedBlocked+blockedEntryKey(entry);blockedPrefs.edit().putStringSet("entries",removedBlocked).apply();hideInstead=null;openHistory=null}){Text(activity.tr("Hide","Скрыть"))}},dismissButton={TextButton({hideInstead=null}){Text(stringResource(R.string.ui_cancel))}})}
    if(showFacets) HistoryFacetsDialog(period,lineFilter,historicalLineNames,lineOptions.orEmpty().any{it==null},
        onApply={d,line->period=d;lineFilter=line;showFacets=false},onClose={showFacets=false})
    if(showStats) HistoryStatsDialog(statData,onKind={kind->filter=kind;showStats=false},onClose={showStats=false})
    if(simEditor) SimRoutingSheet(accounts=accounts,lookupKey=simContact?.lookupKey, number=simContact?.number,region=region,
        onChanged={simRevision++},onDismiss={simEditor=false;simContact=null})
    labelFor?.takeIf{canEditProtected && canReadHistory}?.let{raw->
        var draft by remember(raw){mutableStateOf("")}
        var busy by remember {mutableStateOf(false)}
        var ready by remember(raw){mutableStateOf(false)}
        LaunchedEffect(raw){draft=withContext(Dispatchers.IO){runCatching{CallerLabels.lookup(activity,raw)}.getOrNull()}.orEmpty();ready=true}
        AlertDialog(onDismissRequest={if(!busy)labelFor=null},title={Text(activity.tr("My local label","Моя локальная метка"))},text={
            Column { Text(raw,style=MaterialTheme.typography.labelLarge)
                OutlinedTextField(draft,{draft=it.filterNot(Char::isISOControl).take(80)},enabled=ready && !busy,singleLine=true)
                Text(activity.tr("Visible only on this phone. Clear the text to remove.","Видна только на этом телефоне. Очистите текст для удаления."),style=MaterialTheme.typography.bodySmall)
            }
        },confirmButton={TextButton(onClick={
            busy=true
            task.launch{
                val ok=withContext(Dispatchers.IO){runCatching{
                    if(activity.settingsRecoveryGate()!=SettingsRecoveryGate.Open)false
                    else if(draft.isBlank())com.darkline.phone.screening.ScreeningStore.removeLabel(activity,raw)
                    else com.darkline.phone.screening.ScreeningStore.setLabel(activity,raw,draft.trim())
                }.getOrDefault(false)}
                busy=false;if(ok){labelRevision++;labelFor=null}else notify(R.string.ui_quick_error)
            }
        },enabled=ready && !busy){Text(activity.tr("Save","Сохранить"))}},dismissButton={TextButton({if(!busy)labelFor=null}){Text(stringResource(R.string.ui_cancel))}})
    }
    if (exportMenu) {
        AlertDialog(
            onDismissRequest = { exportMenu = false },
            title = { Text(stringResource(R.string.ui_export_history)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(activity.tr("Selected calls: ","Выбрано вызовов: ")+historyToExport.size)
                    Text(activity.tr("Choose fields. Hidden numbers are not exported.","Выберите поля. Скрытые номера не экспортируются."),style=MaterialTheme.typography.bodySmall)
                    HistoryExportField.values().forEach { f ->
                        val title=when(f){
                            HistoryExportField.ID -> activity.tr("Local event ID","Местный ID события")
                            HistoryExportField.NUMBER -> activity.tr("Number","Номер")
                            HistoryExportField.TIMESTAMP -> activity.tr("Time","Время")
                            HistoryExportField.DIRECTION -> activity.tr("Call type","Тип вызова")
                            HistoryExportField.DURATION -> activity.tr("Duration","Длительность")
                            HistoryExportField.LINE -> activity.tr("Line","Линия")
                            HistoryExportField.REGION -> activity.tr("Region","Регион")
                        }
                        Row(verticalAlignment=Alignment.CenterVertically){
                            Checkbox(f in exportFields,{on->exportFields=if(on)exportFields+f else exportFields-f});Text(title)
                        }
                    }
                    if (historyToExport.isEmpty()) Text(stringResource(R.string.ui_history_empty))
                    else {
                        OutlinedButton(onClick = { shareExport(historyToExport, ExportFormat.CSV) },enabled=exportFields.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.ui_export_csv))
                        }
                        OutlinedButton(onClick = { shareExport(historyToExport, ExportFormat.JSON) },enabled=exportFields.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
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
                    task.launch {
                        val removed=withContext(Dispatchers.IO){runCatching{speed.remove(slot)}.getOrDefault(false)}
                        if(removed) speedValues=speedValues-slot else notify(R.string.ui_quick_error)
                    }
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
