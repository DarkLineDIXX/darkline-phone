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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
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
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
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

/** Memory-only snapshot of the already visible browse position before covering
 * it with the keypad. Identity is an immutable in-process list snapshot, never
 * logged, serialized, or exported. */
private data class BrowsePadAnchor(
    val panel:Panel,val index:Int,val offset:Int,val totalItems:Int,
    val viewportHeight:Int,val identity:List<Any?>
)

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
        if (reportable) com.darkline.phone.diagnostics.DiagnosticRuntime.handledUiFailure(id)
        task.launch {
            val result = snack.showSnackbar(
                message = activity.getString(id),
                actionLabel = if (reportable) activity.getString(R.string.diagnostics_report_action) else null,
                withDismissAction = reportable,
                duration = if (reportable) SnackbarDuration.Long else SnackbarDuration.Short,
            )
            if (reportable && result == SnackbarResult.ActionPerformed) DiagnosticsActivity.openAfterError(activity,id)
        }
    }
    var panel by rememberSaveable { mutableStateOf(Panel.Recent) }
    var legalAcknowledged by remember { mutableStateOf(!LegalAcknowledgement.needsAcknowledgement(
        LegalAcknowledgement.currentRevision(activity), fromDialIntent = false)) }
    var legalDeferred by rememberSaveable { mutableStateOf(false) }
    // The keypad is a sheet over Recents, never a separate content destination.
    var dialpadVisible by rememberSaveable { mutableStateOf(false) }
    val phoneStateHolder = rememberSaveableStateHolder()
    // These two actual native LazyList states live at the home route so the
    // keypad action can capture their index/offset before any layout changes.
    val contactsBrowseState=rememberLazyListState()
    val journalBrowseState=rememberLazyListState()
    var contactsPaneReady by remember { mutableStateOf(false) }
    var coveredBrowseAnchor by remember { mutableStateOf<BrowsePadAnchor?>(null) }
    var restoreBrowseAnchor by remember { mutableStateOf<BrowsePadAnchor?>(null) }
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
    val homeTabs = listOf(Panel.Recent, Panel.Contacts, Panel.ArchivedMessages)
    fun clearSearch() {
        searchOpen = false; search = ""
        phoneStateHolder.removeState("phone-search")
    }
    fun recordSearch(){val value=search.trim();if(value.isNotEmpty())recentSearches=(listOf(value)+recentSearches.filterNot{it==value}).take(6)}
    var number by rememberSaveable { mutableStateOf("") }
    // A fresh, contiguous sequence of nine actual keypad digit taps from an
    // empty field is the only hidden-lab authorization. Neither the sequence
    // nor the lab authorization is persisted across activity recreation.
    var labTypedCount by remember { mutableIntStateOf(if(number.isEmpty())0 else -1) }
    var labAuthorized by remember { mutableStateOf(false) }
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
    // Blank directory browsing does not depend on the asynchronous T9/search
    // index. Rebuilding that index must never temporarily replace a complete
    // directory with an empty list or clamp its native LazyList scroll anchor.
    val visibleContactsResult:List<ContactNumber>? = when {
        panel!=Panel.Contacts && !searchOpen -> null
        search.isBlank() -> contactSnapshot?.let{contactRows}
        else -> key(SnapshotIdentity(currentIndex),search,panel,searchOpen,canReadContacts) {
            val result by produceState<List<ContactNumber>?>(null) {
                if(currentIndex!=null && canReadContacts)value=withContext(Dispatchers.Default){currentIndex?.search(search).orEmpty()}
            }
            result
        }
    }
    val visibleContacts=visibleContactsResult.orEmpty()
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

    fun browseState(which:Panel):LazyListState?=when(which){
        Panel.Contacts->contactsBrowseState
        Panel.Recent->journalBrowseState
        else->null
    }
    fun browseListReady(which:Panel):Boolean=when(which){
        Panel.Contacts->contactsPaneReady && canReadContacts && contactSnapshot!=null &&
            contactSnapshot?.contactsError!=true && visibleContactsResult!=null
        Panel.Recent->canReadHistory && historySnapshot!=null && historySnapshot?.historyError!=true &&
            historySelection!=null && groupedResult!=null
        else->false
    }
    fun browseIdentity(which:Panel):List<Any?>?{
        // Structural equality of the immutable in-process snapshots also
        // handles a harmless provider refresh with identical data. Never
        // restore a stale numeric index into a different filtered account,
        // duplicate set, contact ordering, period, or journal selection.
        if(searchOpen || openContact!=null || openHistory!=null)return null
        return when(which){
            Panel.Contacts->if(!canReadContacts || contactSnapshot==null || contactSnapshot?.contactsError==true || visibleContactsResult==null)null
                else listOf(visibleContactsResult,contactRows,pinnedRows,accountFilter,hideContactDuplicates,
                    contactFavoritesOnly,ascendingContacts,region,search)
            Panel.Recent->if(!canReadHistory || historySnapshot==null || historySnapshot?.historyError==true || groupedResult==null)null
                else listOf(groupedResult,contactMap,filter,period,lineFilter,includeBlocked,hiddenBlocked,removedBlocked,
                    historicalLineNames,localLabels,search)
            else->null
        }
    }
    val currentBrowseIdentity by rememberUpdatedState(browseIdentity(panel))
    fun takeBrowsePadAnchor():BrowsePadAnchor? {
        if(!browseListReady(panel))return null
        val list=browseState(panel)?:return null
        val identity=browseIdentity(panel)?:return null
        val info=list.layoutInfo
        if(info.totalItemsCount<=0 || info.viewportSize.height<=0)return null
        return BrowsePadAnchor(panel,list.firstVisibleItemIndex,list.firstVisibleItemScrollOffset,
            info.totalItemsCount,info.viewportSize.height,identity)
    }
    fun unchanged(anchor:BrowsePadAnchor,list:LazyListState,identity:List<Any?>?):Boolean =
        identity==anchor.identity && list.layoutInfo.totalItemsCount==anchor.totalItems

    // One non-animated verification after the closing layout. The synchronous
    // request at close normally applies on that layout; only correct a residual
    // LazyColumn clamp if the same list and viewport return and the user is not scrolling.
    LaunchedEffect(restoreBrowseAnchor,dialpadVisible,panel,currentBrowseIdentity,browseListReady(panel)){
        val anchor=restoreBrowseAnchor?:return@LaunchedEffect
        if(dialpadVisible || panel!=anchor.panel)return@LaunchedEffect
        val identity=currentBrowseIdentity
        // A provider refresh can briefly present its loading row. Do not let
        // that clamp the saved position; resume only when a matching complete
        // snapshot returns. Navigation, a new pad opening, denied permission
        // or a failed source abandons the pending restoration.
        if(identity==null){
            if((panel==Panel.Contacts && (!canReadContacts || contactSnapshot?.contactsError==true)) ||
                (panel==Panel.Recent && (!canReadHistory || historySnapshot?.historyError==true)))
                restoreBrowseAnchor=null
            return@LaunchedEffect
        }
        if(identity!=anchor.identity){restoreBrowseAnchor=null;return@LaunchedEffect}
        if(!browseListReady(anchor.panel))return@LaunchedEffect
        repeat(2){withFrameNanos { }}
        val list=browseState(anchor.panel)
        if(list!=null && unchanged(anchor,list,currentBrowseIdentity) &&
            list.layoutInfo.viewportSize.height==anchor.viewportHeight && !list.isScrollInProgress &&
            (list.firstVisibleItemIndex!=anchor.index || list.firstVisibleItemScrollOffset!=anchor.offset)){
            list.scrollToItem(anchor.index,anchor.offset)
        }
        if(restoreBrowseAnchor===anchor)restoreBrowseAnchor=null
    }

    fun navigate(next: Panel) {
        if(next!=Panel.DebugLab)labAuthorized=false
        // The keypad is an overlay, not a new Recents navigation. Keep the
        // mounted tab (or its SaveableStateProvider state for a full screen sheet).
        val allowed = activity.settingsRecoveryGate() == SettingsRecoveryGate.Open
        if (next == Panel.Keypad) {
            if (!dialpadVisible) {
                restoreBrowseAnchor=null
                coveredBrowseAnchor=takeBrowsePadAnchor()
                if (panel in homeTabs) dialpadParent = panel
                else if (panel != Panel.DebugLab || dialpadParent !in homeTabs) dialpadParent = Panel.Recent
                if (dialpadParent == Panel.ArchivedMessages && !allowed) dialpadParent = Panel.Recent
                dialRequest++; dialing=false; pendingCall=null; simEditor=false; simContact=null
                providerRequest++; providerBusy=false; providerPlan=null; speedSlot=null
                labTypedCount=if(number.isEmpty())0 else -1
                panel = dialpadParent
                dialpadVisible = true
            }
            return
        }
        coveredBrowseAnchor=null;restoreBrowseAnchor=null
        if (next == Panel.Settings && panel in homeTabs) settingsParent = panel
        if (next == Panel.DebugLab) labParent = Panel.Keypad
        if (next == Panel.ContactSettings) contactSettingsParent = if(panel == Panel.Settings) Panel.Settings else Panel.Contacts
        padExpanded=false
        if (next == Panel.BusinessCard) businessCardParent = if (panel == Panel.Contacts) Panel.Contacts else Panel.Settings
        dialRequest++; dialing=false; simEditor=false; simContact=null
        providerRequest++
        providerBusy = false
        providerPlan = null
        dialpadVisible = false
        labTypedCount = -1
        panel = when {
            next in recoveryGatedPanels && !allowed -> Panel.Settings
            else -> next
        }
        admittedPhoneSettings = panel == Panel.PhoneSettings && allowed
        openHistory = null
        openContact = null
        clearSearch()
    }
    fun closeDialpad() {
        val anchor=coveredBrowseAnchor
        coveredBrowseAnchor=null
        val list=anchor?.let{browseState(it.panel)}
        val identity=browseIdentity(panel)
        if(anchor!=null && list!=null && panel==anchor.panel && (identity==null || identity==anchor.identity)){
            if(browseListReady(anchor.panel) && unchanged(anchor,list,identity) && (list.firstVisibleItemIndex!=anchor.index ||
                list.firstVisibleItemScrollOffset!=anchor.offset)){
                // Both values are captured before showing the keypad. Request
                // on the next remeasure, not against transient full-sheet geometry.
                list.requestScrollToItem(anchor.index,anchor.offset)
            }
            restoreBrowseAnchor=anchor
        } else restoreBrowseAnchor=null
        dialRequest++; dialing=false; pendingCall=null; simEditor=false; simContact=null
        providerRequest++; providerBusy=false; providerPlan=null; speedSlot=null
        dialpadVisible=false; padExpanded=false; labTypedCount=-1
    }
    fun openDebugLab() {
        if(!dialpadVisible || panel !in homeTabs ||
            !DebugLabCode.canOpen(number,labTypedCount==DebugLabCode.VALUE.length))return
        labAuthorized=true
        number=""
        labTypedCount=-1
        pendingCall=null;speedSlot=null
        navigate(Panel.DebugLab)
    }
    fun editDigit(part:String){
        if(number.length>=64 || (part=="+" && number.isNotEmpty()))return
        val prior=number
        val prefix=if(prior.isEmpty())0 else labTypedCount
        val exactPrefix=prefix in 0 until DebugLabCode.VALUE.length &&
            prior==DebugLabCode.VALUE.take(prefix) && part==DebugLabCode.VALUE[prefix].toString()
        labTypedCount=if(exactPrefix)prefix+1 else -1
        number=prior+part
        // Directly from this actual local tap; a restored or programmatically
        // updated number never enters this path.
        if(DebugLabCode.canOpen(number,labTypedCount==DebugLabCode.VALUE.length))openDebugLab()
    }
    fun dial(raw: String, account: DialAccount? = null, lookupOverride:String?=null) {
        val valid = dialString(raw)
        if (valid == null) {
            notify(R.string.ui_call_invalid)
            return
        }
        if(DebugLabCode.matches(valid)){notify(R.string.ui_reserved_number_unavailable);return}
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
        val lookup=lookupOverride?.takeIf { key -> canReadContacts && contactRows.any { row ->
            row.lookupKey==key && canonicalNumber(row.number,region)==canonicalNumber(valid,region) && canonicalNumber(valid,region)!=null
        } } ?: directoryIndex?.uniqueLookupKey(valid,region)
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
        if(DebugLabCode.matches(dialString(raw).orEmpty())){notify(R.string.ui_reserved_number_unavailable);return}
        if (providerBusy) return
        val request = ++providerRequest
        val fromKeypad = dialpadVisible && panel in homeTabs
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
        if(dialpadVisible) closeDialpad()
        editorContact=null; editorNumber=raw; editingContact=true
    }
    fun openSpeed(slot: String) {
        labTypedCount=-1
        task.launch {
            val saved = withContext(Dispatchers.IO) { speed.get(slot) }
            if (!dialpadVisible || panel !in homeTabs) return@launch
            if (saved != null) {
                labTypedCount = -1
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
            labTypedCount = -1
            number = initial
        }
    }
    LaunchedEffect(canReadContacts, canReadHistory) {
        if (!canReadContacts) openContact = null
        if (!canReadHistory) openHistory = null
        if (!canReadContacts || !canReadHistory) recentSearches = emptyList()
    }
    LaunchedEffect(contactRev,canReadContacts) { if(!canReadContacts){simContact=null;simEditor=false} }
    fun back() {
        when {
            editingContact -> editingContact=false
            dialpadVisible -> closeDialpad()
            openHistory != null -> openHistory = null
            openContact != null -> openContact = null
            searchOpen -> clearSearch()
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

    if (panel == Panel.Sip || panel == Panel.AutoAnswer || panel==Panel.Noise) {
        LaunchedEffect(panel) { navigate(Panel.Settings) }
        return
    }
    when (panel) {
        Panel.PhoneSettings -> { PhoneSettings(initialPage = phoneSettingsPage) { navigate(Panel.Settings) }; return }
        Panel.Screening -> { ScreeningSettings { navigate(Panel.Settings) }; return }
        Panel.DebugLab -> {
            if(!labAuthorized){LaunchedEffect(Unit){navigate(Panel.Recent)};return}
            DebugLabScreen(onBack = { navigate(labParent) },
                videoPreview = { modifier -> IncomingVideoPreviewBackdrop(modifier) },
                noisePreview = { back -> NoisePreviewScreen(onBack = back) })
            return
        }
        Panel.BusinessCard -> { BusinessCardScreen(onBack = { navigate(businessCardParent) }); return }
        else -> Unit
    }

    if(editingContact){
        HomeContactEditor(activity,editorContact,editorNumber,accounts,accountLabels,region,
            onClose={editingContact=false},onRefresh={saved->
                editingContact=false;openContact=null;loadRetry++
                if(saved)simRevision++
            })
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
    val historyFilterInline = screen.screenWidthDp>=360 && screen.fontScale<1.3f
    // A full keypad overlays the browsing header too. Otherwise a short
    // landscape viewport loses >100dp before the keypad even starts.
    val viewportDialpadFull=dialpadVisible && (padExpanded || panel==Panel.ArchivedMessages || detail || searchOpen ||
        screen.screenHeightDp<780 || screen.screenWidthDp>screen.screenHeightDp || screen.fontScale>=1.5f)
    // Keep the measured browse layout independent of the keypad route.
    // Full-height keypad is a root sibling, not a smaller Scaffold topBar.
    val homeNavBottom=WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    var lastBrowseAvailableHeight by remember(screen.screenWidthDp,screen.screenHeightDp,screen.fontScale){
        mutableStateOf<androidx.compose.ui.unit.Dp?>(null)
    }
    var dockMeasuredPx by remember(screen.screenWidthDp,screen.fontScale){mutableIntStateOf(0)}
    var dockSize by remember(screen.screenWidthDp,screen.fontScale){mutableStateOf(IntSize.Zero)}
    val fullOverlay=dialpadVisible && (viewportDialpadFull || lastBrowseAvailableHeight?.let{it<690.dp}==true)
    val homeLocalOpticsPermit=rememberHomeLocalOpticsAllowed(activity)
    val homeLocalOptics=homeLocalOpticsPermit.canSample()
    LaunchedEffect(dialpadVisible) { if(dialpadVisible) keyboard?.hide() }
    LaunchedEffect(searchOpen, detail, panel, dialpadVisible) {
        if (searchOpen && !dialpadVisible && !detail && panel in homeTabs) {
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

    val callReturnBanner: @Composable () -> Unit = {
        session.calls.firstOrNull()?.let { current ->
            Surface(onClick={activity.startActivity(InCallActivity.intent(activity,false))},modifier=Modifier.fillMaxWidth().statusBarsPadding(),
                color=MaterialTheme.colorScheme.primaryContainer,contentColor=MaterialTheme.colorScheme.onPrimaryContainer) {
                Row(Modifier.heightIn(min=48.dp).padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    Glyph(PhoneGlyph.Call,Modifier.size(20.dp))
                    Text(activity.tr("Return to call","Вернуться к звонку")+" · "+callState(activity,current.state),style=MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
    val keypadContent: @Composable ColumnScope.() -> Unit = {
                DialPad(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            number = number,
            suggestions = keypadSuggestions,
            region = region,
            accounts = accounts,
            lineLabel = ::lineLabel,
            onKey = ::editDigit,
            onDigitHold = { digit -> if (digit == "0") { if(number.isEmpty()){labTypedCount=-1;number="+"} } else openSpeed(digit) },
            onErase = { if(number.isNotEmpty()){number=number.dropLast(1);labTypedCount=if(number.isEmpty())0 else -1} },
            onClear = { number="";labTypedCount=0 },
            onPaste = {
                val pasted = activity.numberFromClipboard()
                if (pasted != null) { labTypedCount = -1; number = pasted } else notify(R.string.ui_paste_invalid)
            },
            onCopyNumber = { if (number.isNotEmpty()) onCopy(number) },
            onSuggested = { it.suggestedDialString()?.let { target -> labTypedCount = -1; number = target } },
            onDial = { account -> dial(number, account) },
            providerKinds=providerKinds,
            onProvider = { provider -> openProvider(provider, number) },
            onContact = { dialString(number)?.let { onCreateContact(it) } },
            onClose = ::closeDialpad,
            expanded = padExpanded,
            onResize = { expand -> if(!expand && !padExpanded) closeDialpad() else padExpanded=expand },
        )
    }

    androidx.compose.runtime.CompositionLocalProvider(LocalCallCalendar provides clock) {
      Box(Modifier.fillMaxSize()) {
       Scaffold(
        modifier=Modifier.fillMaxSize().then(if(fullOverlay)Modifier.clearAndSetSemantics{hideFromAccessibility()} else Modifier),
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets=WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal+WindowInsetsSides.Top),
        topBar = {
            // Large, quiet title and separate utility capsule on browsing pages.
            // A compact header when dialing leaves the full 3×4 keypad reachable.
            Column(Modifier.fillMaxWidth().animateContentSize(tween(160))) {
                callReturnBanner()
                if (panel==Panel.Settings && canEditProtected) { /* SettingsCenter owns the header. */ }
                else if(openContact!=null){Spacer(Modifier.statusBarsPadding())} else if (footerPanel != null && !searchOpen) {
                    val colors=MaterialTheme.colorScheme
                    Column(Modifier.fillMaxWidth().statusBarsPadding().padding(start=16.dp,end=16.dp,top=5.dp,bottom=4.dp),verticalArrangement=Arrangement.spacedBy(9.dp)) {
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            val searchLabel=if(panel==Panel.Contacts)activity.tr("Search contacts","Поиск контактов") else activity.tr("Search call history","Поиск по журналу")
                            Surface(onClick={searchOpen=true},enabled=!dialpadVisible,modifier=Modifier.weight(1f).heightIn(min=48.dp),shape=CircleShape,
                                color=colors.surfaceContainerHigh.copy(alpha=.72f),border=BorderStroke(1.dp,colors.outlineVariant)) {
                                Row(Modifier.prismShell().padding(horizontal=14.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)){
                                    Glyph(PhoneGlyph.Search,Modifier.size(22.dp),colors.primary);Text(searchLabel,style=MaterialTheme.typography.bodyMedium,color=colors.onSurfaceVariant,maxLines=1)
                                }
                            }
                            Surface(shape=CircleShape,color=colors.surfaceContainerHigh.copy(alpha=.72f),border=BorderStroke(1.dp,colors.outlineVariant)) {
                                Box { GlyphButton(PhoneGlyph.Settings,stringResource(R.string.ui_settings),{navigate(Panel.Settings)},enabled=!dialpadVisible);if(nfcReady)Box(Modifier.align(Alignment.TopEnd).size(12.dp).background(colors.primary,CircleShape).semantics{contentDescription=activity.tr("NFC business card ready","Визитка NFC готова")}) }
                            }
                        }
                        val blockedHeader=panel==Panel.Recent && filter==CallKind.Blocked
                        val blockedHeaderCount=if(blockedHeader) {
                            val count=if(canReadHistory && historySnapshot!=null && historySnapshot?.historyError!=true && groupedResult!=null)
                                remember(SnapshotIdentity(shownEventRows)){shownEventRows.count{it.kind==CallKind.Blocked}}.toString() else "—"
                            activity.tr("Calls: ","Вызовов: ")+count
                        } else null
                        Row(Modifier.fillMaxWidth().heightIn(min=46.dp),verticalAlignment=Alignment.CenterVertically){
                            if(blockedHeader)GlyphButton(PhoneGlyph.Back,stringResource(R.string.ui_back),{filter=null},enabled=!dialpadVisible)
                            Text(if(panel==Panel.Recent)if(blockedHeader)activity.tr("Blocked","Блокировки") else activity.tr("Call history","Журнал") else stringResource(title),
                                Modifier.weight(1f),style=MaterialTheme.typography.headlineMedium.copy(fontWeight=FontWeight.SemiBold,letterSpacing=(-.5).sp),
                                maxLines=if(historyFilterInline)1 else 2,overflow=TextOverflow.Ellipsis)
                            if(panel==Panel.Contacts){ Surface(shape=CircleShape,color=colors.primaryContainer) {GlyphButton(PhoneGlyph.Add,stringResource(R.string.ui_contact_add),{onCreateContact()},enabled=!dialpadVisible)} }
                            if(blockedHeader && historyFilterInline && blockedHeaderCount!=null) {
                                PrismBlockedCountBadge(blockedHeaderCount)
                            } else if(!blockedHeader && panel==Panel.Recent && canReadHistory && historyFilterInline) {
                                HistoryFilterMenu(filter,{filter=it},{showFacets=true},{showStats=true},enabled=!dialpadVisible)
                            }
                        }
                        if(blockedHeader && !historyFilterInline && blockedHeaderCount!=null){
                            // The heading and count must both remain legible,
                            // never trade the title's letters for the count pill.
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){
                                PrismBlockedCountBadge(blockedHeaderCount)
                            }
                        }
                    }
                } else if(searchOpen && !detail && panel in homeTabs) {
                    val colors=MaterialTheme.colorScheme
                    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start=16.dp,end=16.dp,top=5.dp,bottom=4.dp),
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        Surface(shape=CircleShape,color=colors.surfaceContainerHigh,border=BorderStroke(1.dp,colors.outlineVariant.copy(alpha=.8f))){
                            GlyphButton(PhoneGlyph.Back,stringResource(R.string.ui_back),::back)
                        }
                        Surface(shape=CircleShape,color=colors.surfaceContainerLow,
                            border=BorderStroke(1.dp,colors.outlineVariant.copy(alpha=.85f)),modifier=Modifier.weight(1f)){
                            TextField(
                                value=search,onValueChange={search=it.take(100)},
                                modifier=Modifier.fillMaxWidth().prismShell().focusRequester(searchFocus).testTag("prism_search_field"),
                                singleLine=true,shape=CircleShape,
                                textStyle=MaterialTheme.typography.bodyLarge,
                                colors=TextFieldDefaults.colors(focusedContainerColor=Color.Transparent,
                                    unfocusedContainerColor=Color.Transparent,focusedIndicatorColor=Color.Transparent,unfocusedIndicatorColor=Color.Transparent),
                                leadingIcon={Glyph(PhoneGlyph.Search,Modifier.size(20.dp),colors.primary)},
                                trailingIcon={GlyphButton(PhoneGlyph.Close,stringResource(R.string.ui_clear_search),{search="";searchFocus.requestFocus();keyboard?.show()})},
                                placeholder={Text(activity.tr("Contacts and calls","Контакты и звонки"),maxLines=1,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.bodyMedium)},
                                keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),keyboardActions=KeyboardActions(onSearch={recordSearch();keyboard?.hide()}),
                            )
                        }
                    }
                } else TopAppBar(
                title = {
                    Text(stringResource(title),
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
        snackbarHost = { if(!fullOverlay) SnackbarHost(snack) },
    ) { padding ->
        val colors = MaterialTheme.colorScheme
        val bodyBrush = remember(colors.surface,colors.primary) {
            // Respect AMOLED true black. Other themes get a restrained local
            // palette tint at the top, rather than a static unrelated color.
            val top=if(colors.surface==Color.Black)Color.Black else colors.primary.copy(alpha=if(colors.surface.luminance()>.5f).025f else .055f).compositeOver(colors.surface)
            Brush.verticalGradient(listOf(top,colors.surface,colors.surface))
        }
        val browseHasDock=footerPanel!=null && !rail && !searchOpen
        val dockVisible=browseHasDock && !dialpadVisible
        val navBottom=homeNavBottom
        val density=LocalDensity.current
        val dockHeight=if(dockMeasuredPx>0) with(density){dockMeasuredPx.toDp()} else 62.dp
        // The dock footprint never changes when covered. The measured height is
        // owned by the outer home composition, not Scaffold's subcomposition.
        val dockInset=if(browseHasDock)dockHeight+9.dp+navBottom+12.dp else 12.dp
        val opticalEligible=rememberPrismBlurEnabled() && homeLocalOptics &&
            panel in listOf(Panel.Recent,Panel.Contacts) && !detail && !searchOpen
        val dockRequested=opticalEligible && dockVisible
        // A refreshed, unavailable browse source must not be represented as a
        // ready optical backing or report stale saved LazyList metrics.
        val sheetRequested=opticalEligible && dialpadVisible && !fullOverlay && browseListReady(panel)
        // Allocate/retain a local layer only for an eligible visible optical
        // surface. Off, lock, background, archive, and full overlay dispose it.
        val backdrop=if(dockRequested || sheetRequested)rememberGraphicsLayer() else null
        val dockLight=colors.surface.luminance()>.5f
        val dockLens=remember(dockRequested,dockSize,density.density,colors.surfaceContainerHigh,dockLight){
            if(!dockRequested || dockSize.width<=4 || dockSize.height<=4 || android.os.Build.VERSION.SDK_INT<31)null else
                PrismLocalLens.create(Rect(0f,0f,dockSize.width.toFloat(),dockSize.height.toFloat()),
                    density.density,colors.surfaceContainerHigh,dockLight,cornerDp=1000f)?.asComposeRenderEffect()
        }
        val dockOptical=dockRequested && backdrop!=null && dockLens!=null
        var sourceOrigin by remember { mutableStateOf(Offset.Zero) }
        var dockOrigin by remember { mutableStateOf(Offset.Zero) }
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).background(bodyBrush)) {
        Row(Modifier.fillMaxSize().padding(bottom=if(browseHasDock)0.dp else navBottom).then(if(searchOpen && !dialpadVisible)Modifier.imePadding() else Modifier)) {
        if(rail && rootPanel!=null) PrismRail(rootPanel.name,dialpadVisible,{index->navigate(listOf(Panel.Recent,Panel.Contacts,Panel.ArchivedMessages)[index])},{
            if(dialpadVisible) closeDialpad() else navigate(Panel.Keypad)
        })
        if(split && detail && !searchOpen && rootPanel in listOf(Panel.Recent,Panel.Contacts)) {
            Box(Modifier.width(300.dp).fillMaxHeight().background(colors.surfaceContainerLow)) {
                PrismSearchResults(activity,if(panel==Panel.Contacts)contactRows else emptyList(),if(panel==Panel.Recent)grouped else emptyList(),
                    contactMap, onContact={openContact=it;openHistory=null}, onHistory={openHistory=it;openContact=null},showPrompt=false,accounts=historicalLineNames)
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
            val sheetNavPadding=if(browseHasDock)navBottom else 0.dp
            val availableHeight=(maxHeight-sheetNavPadding).coerceAtLeast(0.dp)
            SideEffect{lastBrowseAvailableHeight=availableHeight}
            val sheetHeight=(availableHeight*.97f).coerceIn(
                626.dp.coerceAtMost(availableHeight),760.dp.coerceAtMost(availableHeight))
            var sheetSize by remember(screen.screenWidthDp,screen.fontScale){mutableStateOf(IntSize.Zero)}
            var sheetOrigin by remember {mutableStateOf(Offset.Zero)}
            val sheetLens=remember(sheetRequested,sheetSize,density.density,colors.surfaceContainer,dockLight){
                if(!sheetRequested || sheetSize.width<=4 || sheetSize.height<=4 || android.os.Build.VERSION.SDK_INT<31)null else
                    PrismLocalLens.create(Rect(0f,0f,sheetSize.width.toFloat(),sheetSize.height.toFloat()),density.density,
                        colors.surfaceContainer,dockLight,cornerDp=28f)?.asComposeRenderEffect()
            }
            val sheetOptical=sheetRequested && backdrop!=null && sheetLens!=null
            // Only this actual browse subtree is the texture input. The keypad
            // and dock are siblings, so no feedback, screenshot, or self-sampling.
            if (!(dialpadVisible && panel==Panel.ArchivedMessages)) Box(Modifier.fillMaxSize()
                .onGloballyPositioned{sourceOrigin=it.positionInRoot()}
                .then(if(backdrop!=null)Modifier.drawWithContent{
                    if(homeLocalOpticsPermit.record{backdrop.record{this@drawWithContent.drawContent()}}){
                        if(!homeLocalOpticsPermit.draw{drawLayer(backdrop)})drawContent()
                    }else drawContent()
                } else Modifier)
                .then(if(dialpadVisible) Modifier.clearAndSetSemantics { hideFromAccessibility() } else Modifier)){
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
                    onEditContact={ row -> editorContact=row;editorNumber=null;editingContact=true },
                    onDialContact={ row -> dial(row.number,lookupOverride=row.lookupKey) },
                    lineNames=accounts.associate{it.handle to lineLabel(it)},simRevision=simRevision,
                    history=if(canReadHistory) eventRows else emptyList(),region=region,
                    onHistory={group->openContact=null;openHistory=group},
                    onDial = { dial(it) },
                    onCopy = ::onCopy,
                    onProvider = ::openProvider,
                )
                searchOpen && rootPanel != null -> phoneStateHolder.SaveableStateProvider("phone-search") { PrismSearchResults(activity,visibleContacts,grouped,contactMap,
                    onContact={recordSearch();openContact=it;keyboard?.hide()},onHistory={recordSearch();openHistory=it;keyboard?.hide()},showPrompt=search.isBlank(),
                    onDial={recordSearch();dial(it)},pinned=pinnedRows,recentSearches=recentSearches,onRecentSearch={search=it},onRemoveRecent={q->recentSearches=recentSearches.filterNot{it==q}},onClearRecent={recentSearches=emptyList()},
                    contactsReady=contactSnapshot!=null && (!canReadContacts || (currentIndex!=null && visibleContactsResult!=null)),historyReady=historySnapshot!=null && groupedResult!=null,
                    canReadContacts=canReadContacts,canReadHistory=canReadHistory,
                    contactsFailed=contactSnapshot?.contactsError==true,historyFailed=historySnapshot?.historyError==true,
                    query=search,onRetry={loadRetry++},accounts=historicalLineNames,
                    onDialContact={row->recordSearch();dial(row.number,lookupOverride=row.lookupKey)}) }
                panel == Panel.Settings && !canEditProtected -> SettingsRecoveryNotice(recoveryGate, activity::retrySettingsRecovery)
                panel == Panel.Settings -> phoneStateHolder.SaveableStateProvider("main-settings") { SettingsCenter(
                    activity = activity,
                    onBack = ::back,
                    simRevision = simRevision,
                    onPhone = { phoneSettingsPage=it; navigate(Panel.PhoneSettings) },
                    onContacts = { navigate(Panel.ContactSettings) },
                    onSim = {simContact=null;simEditor=true},
                    onScreening = { navigate(Panel.Screening) },
                    onSpeed = { navigate(Panel.Speed) },
                    onExportHistory = { exportMenu = true },
                    onDiagnostics = { DiagnosticsActivity.open(activity) },
                    onLegal = { navigate(Panel.Legal) },
                    onBusinessCard = { navigate(Panel.BusinessCard) },
                    onAbout = { navigate(Panel.About) },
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
                panel == Panel.ArchivedMessages -> phoneStateHolder.SaveableStateProvider("home-archive") { ArchiveHub(embedded = true,contentBottomPadding=dockInset) { navigate(Panel.Recent) } }
                panel == Panel.Contacts -> phoneStateHolder.SaveableStateProvider("home-contacts") { ContactsPane(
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
                    loading = contactSnapshot == null || visibleContactsResult == null || (search.isNotBlank() && currentIndex == null),
                    failed = contactSnapshot?.contactsError == true,
                    region = region,
                    onContact = { openContact = it; keyboard?.hide() },
                    onDial = { dial(it) },
                    onDialContact={row->dial(row.number,lookupOverride=row.lookupKey)},
                    onAdd = { onCreateContact() },
                    onBusinessCard = { navigate(Panel.BusinessCard) },
                    onPermission = activity::requestContacts,
                    onAppSettings = { activity.appSettings() },
                    onRetry = { loadRetry++ },
                    coveredByDialpad=dialpadVisible,listState=contactsBrowseState,
                    onBrowseReady={contactsPaneReady=it},
                ) }
                else -> phoneStateHolder.SaveableStateProvider("home-history") {
                    HistoryPane(
                    modifier = Modifier.fillMaxSize(),
                    compactOverlay = false, // retained data/layout behind the keypad, never remove empty/header rows
                    filterInHeader=historyFilterInline,listState=journalBrowseState,
                    bottomInset=dockInset,
                    blockedCount=if(canReadHistory && historySnapshot!=null && historySnapshot?.historyError!=true && groupedResult!=null) remember(SnapshotIdentity(shownEventRows)){shownEventRows.count{it.kind==CallKind.Blocked}} else null,
                    missedCount=if(canReadHistory && historySnapshot!=null && historySnapshot?.historyError!=true && groupedResult!=null) remember(SnapshotIdentity(shownEventRows)){shownEventRows.count{it.kind==CallKind.Missed}} else null,hiddenBlocked=hiddenBlocked,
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
                    onFillDialer = { raw -> navigate(Panel.Keypad); labTypedCount = -1; number = dialString(raw).orEmpty() },
                    onAddContact = ::onCreateContact,
                    onRetry = { loadRetry++ },
                )
                }
            }
            }
            if(dialpadVisible && !fullOverlay) {
                // Actual partial overlay, with the same fixed keypad geometry.
                Box(Modifier.matchParentSize().background(colors.scrim.copy(alpha=.18f))
                    .clickable(interactionSource=remember { MutableInteractionSource() }, indication=null,onClick=::closeDialpad)
                    .clearAndSetSemantics{hideFromAccessibility()})
                val sheetShape=RoundedCornerShape(28.dp)
                Box(Modifier.align(Alignment.BottomCenter).padding(bottom=sheetNavPadding).height(sheetHeight).fillMaxWidth()
                    .clip(sheetShape).onGloballyPositioned{sheetOrigin=it.positionInRoot()}.onSizeChanged{sheetSize=it}
                    .testTag("prism_dialpad_sheet").prismBrowseMetrics(browseState(panel)?.takeIf{browseListReady(panel)})
                    .pointerInput(Unit){awaitPointerEventScope{while(true)awaitPointerEvent()}}){
                    if(sheetOptical && backdrop!=null)Canvas(Modifier.matchParentSize().testTag("prism_dialpad_optical_backing")
                        .graphicsLayer{renderEffect=sheetLens}){
                        if(!homeLocalOpticsPermit.draw{
                            drawRect(colors.surface)
                            val delta=sourceOrigin-sheetOrigin
                            translate(delta.x,delta.y){drawLayer(backdrop)}
                        })drawRect(colors.surfaceContainer)
                    }
                    Surface(modifier=Modifier.fillMaxSize().testTag(if(sheetOptical)"prism_dialpad_optical_face" else "prism_dialpad_opaque_face"),
                        shape=sheetShape,color=if(sheetOptical)Color.Transparent else colors.surfaceContainer,contentColor=colors.onSurface,
                        border=if(sheetOptical)null else BorderStroke(1.dp,colors.outlineVariant.copy(alpha=.65f))){
                        val face=if(sheetOptical)Modifier.prismMaterialFace(colors.surfaceContainer,colors.primary,true,cornerDp=28f,bright=dockLight)
                            else Modifier.prismShell()
                        Column(Modifier.fillMaxSize().then(face),content=keypadContent)
                    }
                }
            }
        } }
        if(browseHasDock && footerPanel!=null){
            Box(Modifier.align(Alignment.BottomCenter).padding(start=14.dp,end=14.dp,top=9.dp,bottom=9.dp+navBottom).widthIn(max=520.dp).fillMaxWidth().clip(CircleShape)
                .onGloballyPositioned{dockOrigin=it.positionInRoot()}.onSizeChanged{dockMeasuredPx=it.height;dockSize=it}.testTag("prism_navigation_dock")
                .then(if(dialpadVisible)Modifier.clearAndSetSemantics{hideFromAccessibility()}else Modifier)) {
              if(dialpadVisible) {
                // Keep the exact measured footprint, but mount no covered native
                // tab controls (an AndroidView can otherwise outlive virtual semantics).
                Spacer(Modifier.fillMaxWidth().height(dockHeight))
              } else {
                if(dockOptical && backdrop!=null) Canvas(Modifier.matchParentSize().testTag("prism_dock_optical_backing")
                    .graphicsLayer{renderEffect=dockLens}) {
                    // Only our existing local browse layer. The archive never
                    // records into it; no screenshot, wallpaper or other window.
                    if(!homeLocalOpticsPermit.draw{
                        drawRect(colors.surface)
                        val delta=sourceOrigin-dockOrigin
                        translate(delta.x,delta.y){drawLayer(backdrop)}
                    })drawRect(colors.surfaceContainerHigh)
                }
                Surface(modifier=Modifier.testTag(if(dockOptical)"prism_dock_optical_face" else "prism_dock_opaque_face"),
                    shape=CircleShape,color=if(dockOptical)Color.Transparent else colors.surfaceContainerHigh,border=prismDockRim(dockOptical)) {
                    Row(Modifier.fillMaxWidth().prismDockFace(dockOptical).padding(4.dp)) {
                        DialerNavTab(PhoneGlyph.History,R.string.ui_recent,footerPanel==Panel.Recent){navigate(Panel.Recent)}
                        DialerNavTab(PhoneGlyph.Person,R.string.ui_contacts,footerPanel==Panel.Contacts){navigate(Panel.Contacts)}
                        DialerNavTab(PhoneGlyph.AnswerMachine,R.string.ui11_answer_tab,footerPanel==Panel.ArchivedMessages,visibleTitle=R.string.ui11_answer_tab_short){navigate(Panel.ArchivedMessages)}
                        DialerNavTab(PhoneGlyph.Keypad,R.string.ui_keypad,false,actionable=true){navigate(Panel.Keypad)}
                    }
                }
              }
            }
        }
        }
       }

       // The full-height keypad is a real covering root sibling. The Scaffold,
       // browse header, list rows, rail footprint and content padding retain
       // their original measurement throughout the transition.
       if(fullOverlay){
           val colors=MaterialTheme.colorScheme
           Column(Modifier.fillMaxSize().background(colors.surface)
               .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
               .pointerInput(Unit){awaitPointerEventScope{while(true)awaitPointerEvent()}}){
               if(session.calls.isEmpty())Spacer(Modifier.statusBarsPadding()) else callReturnBanner()
               Row(Modifier.weight(1f).fillMaxWidth().padding(bottom=homeNavBottom)){
                   if(rail && rootPanel!=null)PrismRail(rootPanel.name,true,{index->
                       navigate(listOf(Panel.Recent,Panel.Contacts,Panel.ArchivedMessages)[index])
                   },::closeDialpad)
                   Surface(modifier=Modifier.weight(1f).fillMaxHeight().testTag("prism_dialpad_sheet")
                       .prismBrowseMetrics(browseState(panel)?.takeIf{browseListReady(panel)}),
                       shape=RoundedCornerShape(0.dp),color=colors.surfaceContainer,contentColor=colors.onSurface){
                       Column(Modifier.fillMaxSize().testTag("prism_dialpad_opaque_face").prismShell(),content=keypadContent)
                   }
               }
           }
           // The covering full-height sheet is outside Scaffold. Keep the
           // same snackbar host in the foreground so ordinary failure notices
           // remain visible without moving any dialpad or browse target.
           SnackbarHost(snack,Modifier.align(Alignment.BottomCenter).padding(bottom=homeNavBottom))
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

/**
 * Keep contact editor adapter and its independent callbacks out of the large
 * PhoneHome composable. On an unconfirmed write refresh the directory but
 * do not claim a save or advance the SIM revision.
 */
@Composable
private fun HomeContactEditor(
    activity: MainActivity,
    contact: ContactNumber?,
    number: String?,
    accounts: List<DialAccount>,
    accountLabels: Map<String, String>,
    region: String?,
    onClose: () -> Unit,
    onRefresh: (Boolean) -> Unit,
) {
    val lineNames = accounts.associate { account ->
        account.handle to accountLabels[account.handle.id].orEmpty()
            .ifBlank { activity.getString(R.string.ui_default_line) }
    }
    InternalContactEditor(activity, contact, number, onClose=onClose,
        onSaved={onRefresh(true)}, lineNames=lineNames, region=region,
        onCheckContacts={onRefresh(false)})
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
    val fontScale=LocalDensity.current.fontScale
    val labelLines=if(fontScale>1.15f && fontScale<1.5f)2 else 1
    // A concise visible word at accessibility-size text; native semantics
    // remains the complete original Contacts label and action.
    val compactVisibleLabel=if(fontScale>=1.5f && title==R.string.ui_contacts)
        LocalContext.current.tr("People","Люди") else stringResource(visibleTitle)
    val tabHeight=maxOf(54.dp,(38f+16f*fontScale*labelLines).dp)
    val dockBase=colors.primary.copy(alpha=if(colors.surface.luminance()>.5f).04f else .11f).compositeOver(colors.surfaceContainerHigh)
    val targetBase=if(isSelected)colors.primary.copy(alpha=.26f).compositeOver(dockBase) else dockBase
    val iconTint = prismContrast(if (isSelected) colors.primary else colors.onSurfaceVariant,targetBase,colors.onSurface,3.0)
    val labelTint = prismContrast(if (isSelected) colors.onSurface else colors.onSurfaceVariant,targetBase,colors.onSurface,4.5)
    val selectionColor by animateColorAsState(
        if (isSelected) colors.primary.copy(alpha = .26f) else androidx.compose.ui.graphics.Color.Transparent,
        animationSpec = tween(180), label = "navigation selection",
    )
    Box(
        modifier = Modifier.weight(1f).height(tabHeight)
            .clip(CircleShape)
            .background(selectionColor)
            .then(if(isSelected)Modifier.border(BorderStroke(1.dp,colors.primary.copy(alpha=.44f)),CircleShape) else Modifier),
    ) {
        // Preserve the Compose artwork and Material theme. This sibling is
        // purely decorative: it must not compete with the real native control.
        Column(
            modifier = Modifier.fillMaxWidth().fillMaxHeight()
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
                compactVisibleLabel,
                style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp, fontWeight = FontWeight.Medium),
                color = labelTint,
                maxLines = labelLines,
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

@Composable private fun PrismBlockedCountBadge(label:String){
    val colors=MaterialTheme.colorScheme
    Surface(shape=CircleShape,color=colors.primaryContainer){
        Text(label,modifier=Modifier.padding(horizontal=10.dp,vertical=7.dp),
            style=MaterialTheme.typography.labelMedium,color=colors.onPrimaryContainer)
    }
}
