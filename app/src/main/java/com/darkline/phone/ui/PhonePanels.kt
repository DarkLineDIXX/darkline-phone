// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.view.MotionEvent
import android.view.KeyEvent
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.darkline.phone.contactdetail.rememberContactPhoto
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.key
import androidx.compose.ui.platform.LocalContext
import com.darkline.phone.telecom.tr
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.darkline.phone.integrations.ProviderCallKind
import androidx.compose.ui.unit.sp
import com.darkline.phone.R
import com.darkline.phone.integrations.CallProvider
import com.darkline.phone.screening.CallerLabelIndex
import com.darkline.phone.telecom.DialAccount
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HistoryPane(
    groups: List<HistoryDay>,
    filter: CallKind?,
    onFilter: (CallKind?) -> Unit,
    contacts: Map<String, ContactNumber>,
    region: String?,
    accounts: Map<String, String>,
    isDialer: Boolean,
    canRead: Boolean,
    alertGate: NotificationGate,
    localLabels: Map<String, String>,
    loading: Boolean,
    failed: Boolean,
    filtered: Boolean,
    onDefault: () -> Unit,
    onRoleHelp: () -> Unit,
    onPermission: () -> Unit,
    onAlerts: () -> Unit,
    onAppSettings: () -> Unit,
    onOpen: (HistoryGroup) -> Unit,
    onDial: (String) -> Unit,
    onCopy: (String) -> Unit,
    onFillDialer: (String) -> Unit,
    onAddContact: (String) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier.fillMaxSize(),
    compactOverlay: Boolean = false,
    onSelectLine: ((String)->Unit)?=null,onOpenRelated:((ContactNumber)->Unit)?=null,onLocalLabel:((String)->Unit)?=null,
    onFacets: (() -> Unit)?=null, onStats: (() -> Unit)?=null,
    facetsActive:Boolean=false, onClearFacets:()->Unit={},
    bottomInset: Dp = 12.dp,
    blockedCount: Int = 0,
    missedCount: Int = 0,
    includeBlocked: Boolean = false,
    onIncludeBlocked: (Boolean)->Unit = {},
    canRestoreHiddenEntries: Boolean = false,
    onRestoreHiddenEntries: ()->Unit = {},
    hiddenBlocked: Set<String> = emptySet(),
    onToggleBlockedNumber: ((String)->Unit)? = null,
    onRemoveBlocked: ((HistoryEvent)->Unit)? = null,
) {
    val c=LocalContext.current
    val localLabelIndex = remember(localLabels) { CallerLabelIndex(localLabels) }
    val options = listOf(
        null to R.string.ui_kind_all,
        CallKind.Missed to R.string.ui_kind_missed,
        CallKind.Incoming to R.string.ui_kind_in,
        CallKind.Outgoing to R.string.ui_kind_out,
        CallKind.Blocked to R.string.ui_kind_blocked,
        CallKind.Rejected to R.string.ui_kind_rejected,
        CallKind.Voicemail to R.string.ui_kind_voicemail,
        CallKind.Other to R.string.ui_kind_other,
    )
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(start = 16.dp,end=16.dp,top=8.dp,bottom=bottomInset),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (!isDialer) item {
            PermissionCard(R.string.ui_dialer_role_title, R.string.ui_dialer_role_body, R.string.ui_dialer_role_action, onDefault)
            TextButton(onClick = onRoleHelp, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.ui11_role_help_action), textAlign = TextAlign.Center)
            }
        } else if (!canRead) item {
            PermissionCard(R.string.ui_permission_title, R.string.ui_permission_body, R.string.ui_permission_call_log, onPermission, onAppSettings)
        }
        if (isDialer && alertGate != NotificationGate.None) item {
            val full = alertGate == NotificationGate.FullScreen
            val (title,note)=when(alertGate) {
                NotificationGate.FullScreen -> R.string.ui_fullscreen_title to R.string.ui_fullscreen_body
                NotificationGate.IncomingChannel -> R.string.prism_incoming_channel_title to R.string.prism_incoming_channel_note
                NotificationGate.ActiveChannel -> R.string.prism_active_channel_title to R.string.prism_active_channel_note
                else -> R.string.ui_notifications_title to R.string.ui_notifications_body
            }
            PermissionCard(title,note,
                R.string.ui_alerts_action,
                onAlerts,
                if (full) null else onAppSettings,
            )
        }
        if (canRead) {
            item {
                var more by remember { mutableStateOf(false) }
                if(filter==CallKind.Blocked){
                    Surface(shape=RoundedCornerShape(20.dp),color=MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha=.8f),
                        border=BorderStroke(1.dp,MaterialTheme.colorScheme.outlineVariant)) {
                        Column(Modifier.prismShell().padding(12.dp)){
                            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                                Text(c.tr("Hide from general history","Скрывать в общем журнале"),Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
                                Switch(checked=!includeBlocked,onCheckedChange={onIncludeBlocked(!it)})
                            }
                            HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant)
                            Text(c.tr("Individually hidden numbers remain hidden if this switch is off.","Отдельно скрытые номера останутся скрыты, даже если общий фильтр выключить."),style=MaterialTheme.typography.bodySmall,modifier=Modifier.padding(top=8.dp),color=MaterialTheme.colorScheme.onSurfaceVariant)
                            if(canRestoreHiddenEntries) TextButton(onRestoreHiddenEntries){Text(c.tr("Restore hidden entries","Вернуть скрытые записи"))}
                        }
                    }
                } else {
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)){
                            FilterChip(selected=filter==null,onClick={more=true},label={Text(stringResource(options.firstOrNull{it.first==filter}?.second ?: R.string.ui_kind_all),maxLines=1)},leadingIcon={Glyph(PhoneGlyph.Tune,Modifier.size(18.dp))},modifier=Modifier.fillMaxWidth())
                            DropdownMenu(more,{more=false}){
                                options.filterNot{it.first==CallKind.Blocked}.forEach{(kind,label)->DropdownMenuItem(text={Text(stringResource(label))},onClick={more=false;onFilter(kind)})}
                                if(onFacets!=null)DropdownMenuItem(text={Text(c.tr("Period and line","Период и линия"))},onClick={more=false;onFacets()})
                                if(onStats!=null)DropdownMenuItem(text={Text(c.tr("Statistics","Статистика"))},onClick={more=false;onStats()})
                            }
                        }
                        FilterChip(selected=filter==CallKind.Missed,onClick={onFilter(if(filter==CallKind.Missed)null else CallKind.Missed)},
                            label={Text(c.tr("Missed","Пропущено")+" · "+missedCount,maxLines=1)},leadingIcon={Glyph(PhoneGlyph.Missed,Modifier.size(18.dp))})
                    }
                    Surface(onClick={onFilter(CallKind.Blocked)},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).padding(bottom=3.dp),shape=CircleShape,
                        color=MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha=.75f),border=BorderStroke(1.dp,MaterialTheme.colorScheme.outlineVariant)){
                        Row(Modifier.prismShell().padding(horizontal=14.dp,vertical=7.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)){
                            Glyph(PhoneGlyph.Block,Modifier.size(20.dp),MaterialTheme.colorScheme.error)
                            Text(c.tr("Blocked","Блокировки"),Modifier.weight(1f),style=MaterialTheme.typography.labelLarge)
                            Text(blockedCount.toString(),style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.primary)
                            Glyph(PhoneGlyph.Chevron,Modifier.size(17.dp))
                        }
                    }
                }
                if(facetsActive) TextButton(onClearFacets){Text(c.tr("Clear period and line filters","Сбросить фильтры периода и линии"))}
                if (filter != null && filter != CallKind.Missed && filter != CallKind.Blocked) {
                    FilterChip(selected = true, onClick = { onFilter(null) },
                        label = { Text(stringResource(options.first { it.first == filter }.second)) },
                        trailingIcon = { Glyph(PhoneGlyph.Close, Modifier.size(16.dp)) })
                }
            }
        }
        when {
            loading -> item { LoadingIndicator() }
            failed -> item { StateContent(PhoneGlyph.History, R.string.ui_history_error, button = R.string.ui_retry, onClick = onRetry) }
            canRead && groups.isEmpty() -> {
                if (!compactOverlay) item {
                    StateContent(
                        if (filtered) PhoneGlyph.Search else PhoneGlyph.History,
                        if (filtered) R.string.ui_no_results else R.string.ui_history_empty,
                        if (filtered) R.string.ui_no_results_note else R.string.ui_history_empty_note,
                    )
                }
            }
            else -> groups.forEach { section ->
                item(key = "day-${section.day}") {
                    SectionLabel(eventDate(section.groups.first().latest.timestamp),
                        Modifier.padding(start = 4.dp, top = 10.dp, bottom = 6.dp))
                }
                itemsIndexed(section.groups, key = { _, group -> "${section.day}:${group.key}:${group.latest.kind == CallKind.Blocked}" }) { index, group ->
                    val event = group.latest
                    val number = event.number
                    val display = event.formatted ?: number?.let { displayNumber(it, region) }
                    val localLabel = localLabelIndex.lookup(canonicalNumber(number,event.regionIso ?: region) ?: group.key)
                    val label = contacts[group.key]?.name ?: localLabel ?: event.cachedName ?: display ?: stringResource(R.string.ui_hidden_caller)
                    var metadata = stringResource(event.kind.title)
                    event.accountId?.let(accounts::get)?.let { metadata += " • $it" }
                    if (localLabel != null && contacts[group.key] == null) metadata += " • " + stringResource(R.string.ui_local_label)
                    var expanded by rememberSaveable { mutableStateOf(false) }
                    var menu by remember { mutableStateOf(false) }
                    val repeated = group.entries.size > 1
                    val shape = RoundedCornerShape(18.dp)
                    val expansionDescription = stringResource(if (expanded) R.string.ui12_expanded else R.string.ui12_collapsed)
                    val longLabel = stringResource(R.string.ui12_history_actions)
                    Box {
                        Surface(
                            modifier = Modifier.fillMaxWidth().clip(shape).combinedClickable(
                                role = Role.Button,
                                onClick = { onOpen(group) },
                                onLongClick = { menu = true }, onLongClickLabel = longLabel,
                            ),
                            shape = shape,
                            color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha=.9f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .58f)),
                        ) {
                            Column {
                                Row(Modifier.padding(start = 9.dp, end = 2.dp, top = 3.dp, bottom = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                                    if(contacts[group.key]!=null && event.kind!=CallKind.Blocked) ContactAvatar(label,36,contacts[group.key]?.photoUri) else CallIcon(event.kind, event.video)
                                    Column(Modifier.weight(1f).padding(horizontal = 9.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium, letterSpacing = (-0.1).sp),
                                            color = if (event.kind == CallKind.Missed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                                        Text(metadata, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.bodySmall.copy(letterSpacing = 0.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        if (event.kind == CallKind.Blocked && number != null && blockedNumberKey(event,region) in hiddenBlocked)
                                            Text(c.tr("Hidden in journal","Скрыт из журнала"),style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                                        else if (group.entries.any { it.kind==CallKind.Missed } && event.kind != CallKind.Missed)
                                            Text(c.tr("Includes missed calls","Есть пропущенные"),style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.error)
                                    }
                                    if (event.kind==CallKind.Blocked && onToggleBlockedNumber!=null && blockedNumberKey(event,region)!=null){
                                        val hash=blockedNumberKey(event,region)!!
                                        TextButton({onToggleBlockedNumber(hash)},contentPadding=PaddingValues(horizontal=5.dp,vertical=0.dp)){Text(if(hash in hiddenBlocked)c.tr("Restore","Вернуть") else c.tr("Hide","Скрыть"),maxLines=1)}
                                        GlyphButton(PhoneGlyph.More,c.tr("More","Действия"),{menu=true})
                                    } else {
                                    Text(timeLabel(event.timestamp),style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1)
                                    }
                                    if (repeated) { val label=stringResource(if(expanded)R.string.ui12_history_collapse else R.string.ui12_history_expand,group.entries.size);Box(Modifier.sizeIn(minWidth=48.dp,minHeight=48.dp).clip(CircleShape).clickable{expanded=!expanded}.semantics{contentDescription=label},contentAlignment=Alignment.Center) { Text("×"+group.entries.size,style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.primary) } }
                                    if (number != null && event.kind!=CallKind.Blocked) GlyphButton(PhoneGlyph.Call, stringResource(R.string.ui_call), { onDial(number) })
                                    else if (!repeated && event.kind!=CallKind.Blocked) Glyph(PhoneGlyph.Chevron, Modifier.padding(end = 10.dp).size(20.dp))
                                }
                                if (event.kind==CallKind.Blocked) Text(timeLabel(event.timestamp),Modifier.padding(start=54.dp,bottom=4.dp),style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                                if (repeated && expanded) group.entries.take(30).forEach { entry ->
                                    HorizontalDivider(Modifier.padding(horizontal = 14.dp), thickness = .5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) {
                                        onOpen(HistoryGroup(group.key, listOf(entry)))
                                    }.padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                        CallIcon(entry.kind, entry.video)
                                        Column(Modifier.weight(1f)) {
                                            Text(stringResource(entry.kind.title), style = MaterialTheme.typography.bodyMedium)
                                            Text(exactTimeLabel(entry.timestamp) + " • " + durationLabel(entry.durationSeconds),
                                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        entry.accountId?.let(accounts::get)?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                                        if(entry.kind==CallKind.Blocked && onRemoveBlocked!=null) GlyphButton(PhoneGlyph.Delete,c.tr("Remove this blocked entry","Убрать эту запись блокировки"),{onRemoveBlocked(entry)})
                                    }
                                }
                                if (repeated && expanded && group.entries.size > 30) TextButton(onClick = { onOpen(group) }, modifier = Modifier.fillMaxWidth()) {
                                    Text(stringResource(R.string.ui12_history_all, group.entries.size))
                                }
                            }
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.ui_call_details)) }, onClick = { menu = false; onOpen(group) })
                            if(event.kind==CallKind.Blocked){
                                val hideKey=blockedNumberKey(event,region)
                                if(hideKey!=null && onToggleBlockedNumber!=null)DropdownMenuItem(text={Text(if(hideKey in hiddenBlocked)c.tr("Restore number","Вернуть номер") else c.tr("Hide blocked number","Скрыть заблокированный номер"))},onClick={menu=false;onToggleBlockedNumber(hideKey)})
                                if(onRemoveBlocked!=null && group.entries.size==1)DropdownMenuItem(text={Text(c.tr("Remove this blocked entry","Убрать эту запись блокировки"))},onClick={menu=false;onRemoveBlocked(event)})
                            }
                            if (number != null) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.ui_copy_number)) }, onClick = { menu = false; onCopy(number) })
                                DropdownMenuItem(text = { Text(stringResource(R.string.ui12_open_keypad)) }, onClick = { menu = false; onFillDialer(number) })
                                val related=contacts[group.key]
                                if(related==null)DropdownMenuItem(text={Text(stringResource(R.string.ui_add_contact))},onClick={menu=false;onAddContact(number)})
                                else if(onOpenRelated!=null)DropdownMenuItem(text={Text(stringResource(R.string.ui_contact_view))},onClick={menu=false;onOpenRelated(related)})
                                if(onSelectLine!=null)DropdownMenuItem(text={Text(stringResource(R.string.ui_choose_sim))},onClick={menu=false;onSelectLine(number)})
                                if(onLocalLabel!=null && canonicalNumber(number,event.regionIso ?: region)!=null)DropdownMenuItem(text={Text(c.tr("My local label","Моя локальная метка"))},onClick={menu=false;onLocalLabel(number)})
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ContactsPane(
    rows: List<ContactNumber>,
    allRows: List<ContactNumber> = rows,
    search: String,
    hideDuplicates: Boolean = false,
    setHideDuplicates: (Boolean) -> Unit = {},
    favoritesOnly: Boolean = false,
    ascending: Boolean = true,
    allowed: Boolean,
    loading: Boolean,
    failed: Boolean,
    onContact: (ContactNumber) -> Unit,
    onDial: (String) -> Unit,
    onAdd: () -> Unit,
    onBusinessCard: () -> Unit,
    onPermission: () -> Unit,
    onAppSettings: () -> Unit,
    onRetry: () -> Unit,
    region: String?,
    pinned:List<ContactNumber> = emptyList(), onPin:((ContactNumber,String)->Unit)?=null,
    bottomInset: Dp = 12.dp,
    accountFilter: String? = null,
    onAccountFilter: (String?)->Unit = {},
    nfcReady: Boolean = false,
) {
    val c=LocalContext.current
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0] ?: Locale.ROOT
    val presentation by produceState<Triple<List<ContactNumber>, Pair<String?, Locale>, ContactPresentation>?>(null, allRows, region, locale) {
        value = withContext(Dispatchers.Default) { Triple(allRows, region to locale, contactPresentation(allRows, region, locale)) }
    }
    val currentPresentation = presentation?.takeIf { it.first == allRows && it.second == (region to locale) }?.third
    val allGroups = currentPresentation ?: ContactPresentation(emptyList(), emptySet())
    val directoryLoading = loading || currentPresentation == null
    val presented by key(rows,allGroups,hideDuplicates,search,favoritesOnly,ascending,locale,accountFilter) {
        produceState<Triple<List<ContactNumber>,List<ContactNumber>,Map<String,List<ContactNumber>>>?>(null) {
            value=withContext(Dispatchers.Default) {
                val visibleIds=rows.filter { accountFilter==null || it.accountName==accountFilter }.mapTo(hashSetOf()){it.contactId}
                val filtered=allGroups.contacts.filter { it.contactId in visibleIds && (!favoritesOnly || it.starred) &&
                    (!hideDuplicates || search.isNotBlank() || it.contactId !in allGroups.hiddenIds) }
                val sorted=if(ascending)filtered else filtered.filter{contactSection(it.name,locale)!="#"}.asReversed()+filtered.filter{contactSection(it.name,locale)=="#"}.asReversed()
                val fav=if(search.isBlank())sorted.filter{it.starred} else emptyList()
                val ids=fav.mapTo(hashSetOf()){it.contactId}
                Triple(sorted,fav,sorted.filter{it.contactId !in ids}.groupBy{contactSection(it.name,locale)})
            }
        }
    }
    val grouped=presented?.first.orEmpty();val favorites=presented?.second.orEmpty();val sections=presented?.third.orEmpty()
    val localRows=if(search.isBlank() && allowed && !directoryLoading) pinned.filter{accountFilter==null || it.accountName==accountFilter} else emptyList()
    val state = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val hasDuplicates = allGroups.hiddenIds.isNotEmpty()
    val headerCount = 1 + (if(localRows.isNotEmpty())1 else 0) + (if (search.isBlank()) 2 else 0) + (if (hasDuplicates && search.isBlank()) 1 else 0) + (if (favorites.isNotEmpty()) 1 else 0)
    Row(Modifier.fillMaxSize()) {
        LazyColumn(
            state = state,
            modifier = Modifier.weight(1f).fillMaxHeight(),
            contentPadding = PaddingValues(start = 16.dp, end = 4.dp, top = 5.dp, bottom = bottomInset),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (search.isBlank()) item(key = "my-business-card") {
                Surface(onClick = onBusinessCard, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .7f))) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                            Glyph(PhoneGlyph.Person, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                        Column(Modifier.weight(1f)){Text(stringResource(R.string.business_card_title), style = MaterialTheme.typography.titleMedium);Text(if(nfcReady)c.tr("NFC ready · QR","NFC готов · QR") else c.tr("Edit · QR","Изменить · QR"),style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.primary)}
                        Glyph(PhoneGlyph.Chevron, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if(search.isBlank()) item(key="accounts") {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    var accountMenu by remember { mutableStateOf(false) }
                    Box(Modifier.weight(1f)) {
                        TextButton({accountMenu=true}) { Text(accountFilter ?: c.tr("All accounts","Все аккаунты"),maxLines=1,overflow=TextOverflow.Ellipsis) }
                        DropdownMenu(accountMenu,{accountMenu=false}) {
                            DropdownMenuItem(text={Text(c.tr("All accounts","Все аккаунты"))},onClick={accountMenu=false;onAccountFilter(null)})
                            allRows.mapNotNull{it.accountName}.distinct().sorted().forEach{ account -> DropdownMenuItem(text={Text(account)},onClick={accountMenu=false;onAccountFilter(account)}) }
                        }
                    }
                    Text(stringResource(R.string.ui11_contact_count,grouped.size),style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (!allowed) item {
                PermissionCard(R.string.ui_permission_title, R.string.ui_permission_body, R.string.ui_permission_contacts, onPermission, onAppSettings)
            } else {
                item { if(search.isNotBlank())Text(stringResource(R.string.ui11_contact_count,grouped.size),style=MaterialTheme.typography.labelMedium) }
                if(localRows.isNotEmpty()) item {
                    Column {
                        SectionLabel(c.tr("Pinned in DarkLine","Закреплено в DarkLine"))
                        LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            items(localRows,key={it.id}) { row ->
                                Column(Modifier.width(106.dp).clickable { onContact(row) }.padding(4.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                                    ContactAvatar(row.name,42,row.photoUri)
                                    Text(row.name,maxLines=1,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.labelMedium)
                                    GlyphButton(PhoneGlyph.Call,stringResource(R.string.ui_call),{onDial(row.number)})
                                }
                            }
                        }
                    }
                }
                if (hasDuplicates && search.isBlank()) item {
                    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Column(Modifier.padding(horizontal=12.dp,vertical=4.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(stringResource(R.string.ui11_duplicates_title, allGroups.hiddenIds.size),
                                style = MaterialTheme.typography.titleMedium)
                            var details by rememberSaveable {mutableStateOf(false)}
                            if(details) Text(stringResource(R.string.ui11_duplicates_note),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                TextButton({details=!details}){Text(c.tr("Details","Подробнее"))}
                            
                            TextButton(onClick = { setHideDuplicates(!hideDuplicates) }) {
                                Text(stringResource(if (hideDuplicates) R.string.ui11_show_duplicates else R.string.ui11_hide_duplicates))
                            } }
                        }
                    }
                }
                when {
                    directoryLoading || presented==null -> item { LoadingIndicator() }
                    failed -> item { StateContent(PhoneGlyph.Person, R.string.ui_contact_error, button = R.string.ui_retry, onClick = onRetry) }
                    grouped.isEmpty() -> item {
                        StateContent(
                            if (search.isBlank()) PhoneGlyph.Person else PhoneGlyph.Search,
                            if (search.isBlank()) R.string.ui_contact_empty else R.string.ui_no_results,
                            if (search.isBlank()) R.string.ui_contact_empty_note else R.string.ui_no_results_note,
                        )
                    }
                    else -> {
                        if (favorites.isNotEmpty()) {
                            item { Column {
                                SectionLabel(stringResource(R.string.ui_contact_favorites), Modifier.padding(start = 4.dp, top = 8.dp))
                                LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) { items(favorites,key={it.contactId}) { row ->
                                    Surface(onClick={onContact(row)},modifier=Modifier.width(124.dp).heightIn(min=54.dp),shape=CircleShape,color=MaterialTheme.colorScheme.surfaceContainerHigh,border=BorderStroke(1.dp,MaterialTheme.colorScheme.outlineVariant)){
                                        Row(Modifier.padding(7.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
                                            ContactAvatar(row.name,34,row.photoUri)
                                            Text(row.name,Modifier.weight(1f),maxLines=2,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.labelMedium)
                                        }
                                    }
                                } }
                            } }
                        }
                        sections.forEach { (letter, contacts) ->
                            item(key = "section-$letter") {
                                Row(Modifier.fillMaxWidth().padding(start=8.dp,top=8.dp,bottom=3.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){Text(letter,style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.primary);HorizontalDivider(Modifier.weight(1f),color=MaterialTheme.colorScheme.outlineVariant)}
                            }
                            itemsIndexed(contacts, key = { _, row -> "contact-${row.contactId}" }) { index, row ->
                                ContactRow(row, { onContact(row) }, { onDial(row.suggestedDialString() ?: row.number) }, RoundedCornerShape(18.dp))
                            }
                        }
                    }
                }
            }
        }
        // Existing sparse native buttons retain 48dp targets. A dense directory uses
        // one full-height swipe/keyboard/accessibility rail rather than tiny tap targets.
        if (allowed && !directoryLoading && !failed && search.isBlank() && sections.isNotEmpty()) {
            val targets = remember(sections, headerCount) {
                var index = headerCount
                sections.map { (letter, contacts) ->
                    (letter to index).also { index += contacts.size + 1 }
                }
            }
            var jumpJob by remember { mutableStateOf<Job?>(null) }
            fun jump(target: Int) {
                jumpJob?.cancel()
                jumpJob = scope.launch { if (target in 0 until state.layoutInfo.totalItemsCount) state.scrollToItem(target) }
            }
            Box(Modifier.padding(bottom=bottomInset)) { ContactIndexRail(targets, ::jump) }
        }
    }
}

@Composable
private fun ContactIndexRail(targets: List<Pair<String, Int>>, onJump: (Int) -> Unit) {
    BoxWithConstraints(Modifier.width(48.dp).fillMaxHeight().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
        val available = maxHeight
        val colors = MaterialTheme.colorScheme
        if (available >= (targets.size * 48).dp && targets.size <= 8) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(colors.surfaceContainerLow).padding(vertical=4.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                targets.forEach { (letter, target) ->
                    val jumpLabel = stringResource(R.string.ui11_jump_letter, letter)
                    val ripple = colors.primary.copy(alpha = .16f).toArgb()
                    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(CircleShape), contentAlignment = Alignment.Center) {
                        Text(letter, Modifier.clearAndSetSemantics { }, color = colors.primary,
                            style = MaterialTheme.typography.labelLarge)
                        AndroidView(
                            factory = { NativeDialerActionControl(it) },
                            modifier = Modifier.matchParentSize(),
                            update = { view -> view.bind(jumpLabel, true, ripple) { onJump(target) } },
                        )
                    }
                }
            }
        } else {
            val labels = targets.map { it.first }
            val actionLabels = labels.map { stringResource(R.string.ui11_jump_letter, it) }
            var selected by remember(labels) { mutableIntStateOf(-1) }
            val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
            val letterSize = (available.value / labels.size / scale * .78f).coerceIn(7f, 12f).sp
            val railName = stringResource(R.string.ui12_alphabet_index)
            Box(Modifier.fillMaxSize().clip(RoundedCornerShape(22.dp))) {
                Column(Modifier.fillMaxSize().padding(horizontal = 5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    labels.forEachIndexed { index, letter ->
                        Box(Modifier.weight(1f).fillMaxWidth()
                            .background(if (selected == index) colors.primaryContainer else Color.Transparent, CircleShape),
                            contentAlignment = Alignment.Center) {
                            Text(letter, Modifier.clearAndSetSemantics { }, color = colors.primary,
                                fontSize = letterSize, maxLines = 1, lineHeight = letterSize)
                        }
                    }
                }
                AndroidView(
                    factory = { NativeAlphabetRail(it) },
                    modifier = Modifier.matchParentSize(),
                    update = { view ->
                        view.bind(railName, actionLabels) { index ->
                            selected = index
                            targets.getOrNull(index)?.let { onJump(it.second) }
                        }
                    },
                )
            }
        }
    }
}

/** A single large accessible control maps a swipe to real displayed letter sections. */
private class NativeAlphabetRail(context: Context) : View(context) {
    private var labels: List<String> = emptyList()
    private var selectedIndex = 0
    private var onJump: (Int) -> Unit = {}
    private val actionBase = 0x01050000

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        isFocusable = true
        isClickable = true
    }

    fun bind(name: String, actions: List<String>, callback: (Int) -> Unit) {
        val changed = contentDescription?.toString() != name || labels != actions
        contentDescription = name
        labels = actions
        selectedIndex = selectedIndex.coerceIn(0, (labels.size - 1).coerceAtLeast(0))
        onJump = callback
        if (changed && isAttachedToWindow) sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    }

    private fun select(index: Int, force: Boolean = false): Boolean {
        if (labels.isEmpty()) return false
        val next = index.coerceIn(labels.indices)
        if (next != selectedIndex || force) {
            selectedIndex = next
            onJump(next)
            if (isAttachedToWindow) sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SELECTED)
        }
        return true
    }

    private fun at(y: Float): Int = (y / height.coerceAtLeast(1) * labels.size).toInt()
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (labels.isEmpty()) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { parent?.requestDisallowInterceptTouchEvent(true); return select(at(event.y), true) }
            MotionEvent.ACTION_MOVE -> return select(at(event.y))
            MotionEvent.ACTION_UP -> { select(at(event.y)); super.performClick(); parent?.requestDisallowInterceptTouchEvent(false); return true }
            MotionEvent.ACTION_CANCEL -> { parent?.requestDisallowInterceptTouchEvent(false); return true }
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return select(selectedIndex, true) }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_UP -> select(selectedIndex - 1)
        KeyEvent.KEYCODE_DPAD_DOWN -> select(selectedIndex + 1)
        else -> super.onKeyDown(keyCode, event)
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.SeekBar"

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (labels.isEmpty()) return
        info.text = labels[selectedIndex]
        info.isScrollable = labels.size > 1
        info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(
            AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, 0f, (labels.size - 1).toFloat(), selectedIndex.toFloat(),
        )
        if (selectedIndex > 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        if (selectedIndex < labels.lastIndex) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
        labels.forEachIndexed { index, label -> info.addAction(AccessibilityNodeInfo.AccessibilityAction(actionBase + index, label)) }
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean = when {
        action in actionBase until (actionBase + labels.size) -> select(action - actionBase, true)
        action == AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id && arguments?.containsKey(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE) == true ->
            select((arguments?.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE) ?: 0f).toInt(), true)
        action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD && selectedIndex < labels.lastIndex -> select(selectedIndex + 1)
        action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD && selectedIndex > 0 -> select(selectedIndex - 1)
        else -> super.performAccessibilityAction(action, arguments)
    }
}

private fun groupedShape(index: Int, last: Int) = RoundedCornerShape(
    topStart = if (index == 0) 22.dp else 5.dp,
    topEnd = if (index == 0) 22.dp else 5.dp,
    bottomStart = if (index == last) 22.dp else 5.dp,
    bottomEnd = if (index == last) 22.dp else 5.dp,
)

@Composable
private fun ContactRow(contact: ContactNumber, onOpen: () -> Unit, onDial: () -> Unit,
    shape: androidx.compose.ui.graphics.Shape, favorite: Boolean = false)  {
    Surface(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        color = if (favorite) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = if (favorite) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (favorite) .95f else .48f)),
    ) {
        Row(Modifier.padding(start = 9.dp, end = 0.dp, top = 5.dp, bottom = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            ContactAvatar(contact.name, 40,contact.photoUri)
            Column(Modifier.weight(1f).padding(start = 10.dp, end = 3.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(contact.name, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium, letterSpacing = (-0.15).sp),
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(contact.number, style = MaterialTheme.typography.bodySmall.copy(letterSpacing = 0.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            GlyphButton(PhoneGlyph.Call, stringResource(R.string.ui_call), onDial)
        }
    }
}

@Composable
internal fun ContactAvatar(name: String, diameter: Int, photoUri:String?=null) {
    val photo=rememberContactPhoto(photoUri,maxEdge=96)
    val letters = name.split(Regex("\\s+")).filter { it.firstOrNull()?.isLetter() == true }
        .take(2).mapNotNull { it.firstOrNull()?.uppercase() }.joinToString("")
    val colors = MaterialTheme.colorScheme
    val tones = listOf(colors.tertiaryContainer to colors.onTertiaryContainer,
        colors.primaryContainer to colors.onPrimaryContainer, colors.secondaryContainer to colors.onSecondaryContainer)
    val tone = tones[Math.floorMod(name.hashCode(), tones.size)]
    Box(
        Modifier.size(diameter.dp).background(tone.first, CircleShape)
            .border(BorderStroke(1.dp, tone.second.copy(alpha = .07f)), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if(photo!=null) Image(photo.asImageBitmap(),contentDescription=null,modifier=Modifier.fillMaxSize().clip(CircleShape),contentScale=ContentScale.Crop)
        else if (letters.isBlank()) Glyph(PhoneGlyph.Person, Modifier.size(21.dp), tint = tone.second)
        else Text(letters, style = if (diameter > 50) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.labelLarge,
            color = tone.second, fontWeight = FontWeight.Medium)
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun DialPad(
    number: String,
    suggestions: List<ContactNumber>,
    region: String?,
    accounts: List<DialAccount>,
    lineLabel: (DialAccount) -> String,
    onKey: (String) -> Unit,
    onDigitHold: (String) -> Unit,
    onErase: () -> Unit,
    onClear: () -> Unit,
    onPaste: () -> Unit,
    onCopyNumber: () -> Unit,
    onSuggested: (ContactNumber) -> Unit,
    onDial: (DialAccount?) -> Unit,
    onProvider: (CallProvider) -> Unit,
    onContact: () -> Unit,
    modifier: Modifier = Modifier.fillMaxSize(),
    providerKinds: Map<CallProvider,ProviderCallKind> = emptyMap(),
) {
    val c=LocalContext.current
    val valid = dialString(number) != null
    val basic = accounts.take(2)
    val ru = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]?.language == "ru"
    val letters = if (ru) listOf("", "ABC · АБВГ", "DEF · ДЕЖЗ", "GHI · ИЙКЛ", "JKL · МНОП", "MNO · РСТУ", "PQRS · ФХЦЧ", "TUV · ШЩЪЫ", "WXYZ · ЬЭЮЯ")
    else listOf("", "ABC", "DEF", "GHI", "JKL", "MNO", "PQRS", "TUV", "WXYZ")
    BoxWithConstraints(modifier) {
        // Keep conventional keypad dimensions on larger screens; at phone-sized
        // viewports use a compact density but retain >=48dp touch targets.
        val compact = maxHeight < 540.dp || maxWidth < 400.dp
        val sidePadding = if (compact) 14.dp else 22.dp
        val spacing = if (compact) 4.dp else 7.dp
        val landscape=maxWidth>maxHeight && maxWidth>=450.dp
        val tight=maxHeight<380.dp
        val keyHeight=if(tight)48.dp else if(compact)50.dp else 60.dp
        val numberBar:@Composable ()->Unit={
                Column(Modifier.widthIn(max=500.dp).fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth().height(48.dp),verticalAlignment=Alignment.CenterVertically){
                        Text(c.tr("NUMBER","НОМЕР"),Modifier.weight(1f),style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClear,enabled=number.isNotEmpty(),contentPadding=PaddingValues(0.dp),modifier=Modifier.height(48.dp)){Text(c.tr("Clear","Очистить"),style=MaterialTheme.typography.labelMedium)}
                    }
                    Surface(
                        Modifier.widthIn(max = 500.dp).fillMaxWidth(),
                        shape = RoundedCornerShape(26.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .82f)),
                    ) {
                        Column(Modifier.padding(start = if (compact) 8.dp else 10.dp, end = 6.dp,
                            top = if (compact) 4.dp else 14.dp, bottom = if (compact) 4.dp else 8.dp)) {

                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(
                                    number.ifBlank { stringResource(R.string.ui_number_hint) },
                                    Modifier.weight(1f),
                                    style = when {
                                        number.length > 18 -> MaterialTheme.typography.titleMedium
                                        compact -> MaterialTheme.typography.titleLarge.copy(fontSize = 24.sp, lineHeight = 28.sp, fontWeight = FontWeight.Normal, letterSpacing = (-0.5).sp)
                                        else -> MaterialTheme.typography.headlineMedium.copy(fontSize = 34.sp, lineHeight = 38.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.6).sp)
                                    },
                                    color = if (number.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                var more by remember {mutableStateOf(false)}
                                Box {
                                    GlyphButton(PhoneGlyph.More,c.tr("More dialpad actions","Другие действия набора"),{more=true})
                                    DropdownMenu(more,{more=false}) {
                                        if(number.isNotEmpty())DropdownMenuItem(text={Text(stringResource(R.string.ui_copy_number))},onClick={more=false;onCopyNumber()})
                                        if(valid)DropdownMenuItem(text={Text(stringResource(R.string.ui_add_contact))},onClick={more=false;onContact()})

                                    }
                                }
                                val eraseLabel = stringResource(R.string.ui_delete_digit)
                                val clearLabel = stringResource(R.string.ui_clear_number)
                                Box(
                                    Modifier.size(48.dp).clip(CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    // One real Android target for pointer, keyboard and accessibility.
                                    // Do not leave a second Compose virtual combined-click node.
                                    Glyph(PhoneGlyph.Delete, Modifier.size(24.dp).clearAndSetSemantics { },tint=MaterialTheme.colorScheme.onSurface.copy(alpha=if(number.isNotEmpty())1f else .32f))
                                    val ripple = MaterialTheme.colorScheme.onSurface.copy(alpha = .16f).toArgb()
                                    AndroidView(
                                        factory = { NativeDialerActionControl(it) },
                                        modifier = Modifier.matchParentSize(),
                                        update = { view ->
                                            view.bind(eraseLabel, number.isNotEmpty(), ripple, clearLabel, onClear, onErase)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
        }
        val suggestionsBar:@Composable ()->Unit={
            Box(Modifier.widthIn(max=500.dp).fillMaxWidth().height(if(tight)52.dp else 94.dp).clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow).border(1.dp,MaterialTheme.colorScheme.outlineVariant,RoundedCornerShape(20.dp)).padding(5.dp)) {
                if(suggestions.isEmpty()) Text(if(number.isBlank())c.tr("Search contacts by number or name","Поиск контактов по номеру или имени") else c.tr("No matching contacts","Нет совпадений"),Modifier.align(Alignment.CenterStart).padding(horizontal=8.dp),style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                else LazyColumn(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                    items(suggestions,key={it.id}) { row ->
                        Row(Modifier.fillMaxWidth().heightIn(min=44.dp).clip(RoundedCornerShape(12.dp)).clickable {onSuggested(row)}.padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                            ContactAvatar(row.name,32,row.photoUri)
                            Column(Modifier.weight(1f)) {
                                Text(row.name,style=MaterialTheme.typography.labelLarge,maxLines=1,overflow=TextOverflow.Ellipsis)
                                Text(displayNumber(row.number,region),style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1)
                            }
                            Glyph(PhoneGlyph.Chevron,Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
        val providers:@Composable ()->Unit={
            Row(Modifier.fillMaxWidth().widthIn(max=500.dp),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                listOf(CallProvider.Telegram to R.string.ui_telegram,CallProvider.WhatsApp to R.string.ui_whatsapp,CallProvider.Meet to R.string.ui11_meet).forEach{(provider,label)->
                    val kind=providerKinds[provider]
                    val actionable=valid && (kind==ProviderCallKind.NativeCall || kind==ProviderCallKind.OpenChat)
                    Surface(onClick={onProvider(provider)},enabled=actionable,modifier=Modifier.weight(1f).heightIn(min=48.dp),shape=RoundedCornerShape(15.dp),color=MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Column(Modifier.padding(horizontal=4.dp,vertical=4.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                            Text(stringResource(label),style=MaterialTheme.typography.labelMedium,maxLines=1,overflow=TextOverflow.Ellipsis,color=if(actionable)MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(when(kind){ProviderCallKind.NativeCall->if(provider==CallProvider.Meet)c.tr("Video","Видео") else c.tr("Call","Вызов");ProviderCallKind.OpenChat->c.tr("Chat","Чат");else->if(!valid)c.tr("No contact","Нет контакта") else if(kind==null)c.tr("Checking…","Проверка…") else c.tr("Unavailable","Недоступно")},style=MaterialTheme.typography.labelSmall,maxLines=1,color=if(actionable)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        val digitGrid:@Composable ()->Unit={
                    Column(Modifier.widthIn(max = 388.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(spacing)) {
                        val all = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "*", "0", "#")
                        all.chunked(3).forEach { trio ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                for (digit in trio) {
                                    val sub = if (digit == "0") "+" else digit.toIntOrNull()?.takeIf { it in 1..9 }?.let { letters[it - 1] }.orEmpty()
                                    val holdLabel = when {
                                        digit == "0" && number.isEmpty() -> stringResource(R.string.ui_insert_plus)
                                        digit in "23456789" -> stringResource(R.string.ui_speed_slot, digit)
                                        else -> null
                                    }
                                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                    val colors = MaterialTheme.colorScheme
                                    Surface(
                                        Modifier.fillMaxWidth().height(keyHeight).clip(RoundedCornerShape(18.dp))
                                            .testTag("dialpad_digit_$digit")
                                            .combinedClickable(
                                                role = Role.Button,
                                                onClick = { onKey(digit) },
                                                onLongClick = if (holdLabel != null) { { onDigitHold(digit) } } else null,
                                                onLongClickLabel = holdLabel,
                                            ),
                                        shape = RoundedCornerShape(22.dp),
                                        color = colors.surfaceContainerHigh,
                                        border=BorderStroke(1.dp,colors.outlineVariant.copy(alpha=.65f)),
                                    ) {
                                        Column(Modifier.padding(vertical = if (compact) 3.dp else 6.dp), horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.Center) {
                                            Text(digit, style = MaterialTheme.typography.headlineSmall.copy(
                                                fontSize = if (compact) 26.sp else 30.sp,
                                                lineHeight = if (compact) 29.sp else 34.sp,
                                                fontWeight = FontWeight.Normal, letterSpacing = (-0.3).sp))
                                            if (!tight || LocalDensity.current.fontScale<1.5f) Text(sub.ifEmpty { " " }, style = MaterialTheme.typography.labelSmall.copy(
                                                fontSize = if(ru)9.sp else 11.sp, lineHeight = 12.sp, letterSpacing = 0.sp, fontWeight = FontWeight.Medium),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                    }
                                }
                            }
                        }
                    }
        }
        val actionsBar:@Composable ()->Unit={
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Row(
                        modifier = Modifier.widthIn(max = 444.dp).fillMaxWidth()
                            .padding(horizontal = sidePadding, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val callLabel = stringResource(R.string.ui_call)
                        if (basic.size == 2) {
                            basic.forEach { account ->
                                val label = lineLabel(account)
                                val shape = RoundedCornerShape(24.dp)
                                PinnedCallAction(label, "$callLabel • $label", valid, shape) { onDial(account) }
                            }
                        } else {
                            val known=basic.singleOrNull()?.let(lineLabel)
                            PinnedCallAction(known ?: callLabel,if(known==null)callLabel else callLabel+" • "+known,valid){onDial(null)}
                        }
                        if (accounts.size > 2) {
                            PinnedSimChooser(valid) { onDial(null) }
                        }
                    }
                }
            }
        }
        if(landscape) {
            Row(Modifier.fillMaxSize().padding(horizontal=10.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f).fillMaxHeight(),horizontalAlignment=Alignment.CenterHorizontally) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                        suggestionsBar();providers();numberBar()
                    }
                    actionsBar()
                }
                Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                    verticalArrangement=Arrangement.Center,horizontalAlignment=Alignment.CenterHorizontally){digitGrid()}
            }
        } else Column(Modifier.fillMaxSize(),horizontalAlignment=Alignment.CenterHorizontally){
            // Phone-sized portrait keeps the number and 3×4 grid contiguous. Only genuinely
            // undersized/multi-window or enlarged-font layouts need to scroll; call stays fixed.
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=sidePadding,vertical=spacing),
                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(spacing)) {
                suggestionsBar();providers();numberBar();digitGrid()
            }
            actionsBar()
        }
    }
}

/** Both a pointer tap and accessibility ACTION_CLICK reach the same checked
 * dial callback, and neither path is available for invalid or empty numbers. */
@Composable
private fun RowScope.PinnedCallAction(
    label: String,
    accessibleLabel: String,
    enabled: Boolean,
    shape: androidx.compose.ui.graphics.Shape = CircleShape,
    onCall: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val background = if (enabled) colors.primary else colors.onSurface.copy(alpha = 0.12f)
    val foreground = if (enabled) colors.onPrimary else colors.onSurface.copy(alpha = 0.38f)
    Box(
        modifier = Modifier.weight(1f).heightIn(min = 54.dp).clip(shape)
            .background(Brush.verticalGradient(listOf(if (enabled) colors.primary else background, if (enabled) colors.primary.copy(alpha = .84f) else background)))
            .border(BorderStroke(1.dp, if (enabled) colors.onPrimary.copy(alpha = .13f) else colors.outlineVariant.copy(alpha = .55f)), shape),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)
                .clearAndSetSemantics { }
                .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glyph(PhoneGlyph.Call, Modifier.size(20.dp), tint = foreground)
            Spacer(Modifier.width(5.dp))
            Text(label, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp), color = foreground,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        // The native view is the single actionable accessibility target.
        // Its real enabled state and click listener change with dial validity.
        val ripple = foreground.copy(alpha = 0.16f).toArgb()
        AndroidView(
            factory = { context -> NativeDialerActionControl(context) },
            modifier = Modifier.matchParentSize(),
            update = { view -> view.bind(accessibleLabel, enabled, ripple, onCall) },
        )
    }
}

@Composable
private fun PinnedSimChooser(enabled: Boolean, onChoose: () -> Unit) {
    val label = stringResource(R.string.ui_choose_sim)
    val colors = MaterialTheme.colorScheme
    val tint = if (enabled) colors.onSurfaceVariant else colors.onSurface.copy(alpha = 0.38f)
    Box(Modifier.size(48.dp).clip(CircleShape), contentAlignment = Alignment.Center) {
        Glyph(PhoneGlyph.More, Modifier.size(24.dp).clearAndSetSemantics { }, tint = tint)
        AndroidView(
            factory = { context -> NativeDialerActionControl(context) },
            modifier = Modifier.matchParentSize(),
            update = { view -> view.bind(label, enabled, tint.copy(alpha = 0.16f).toArgb(), onChoose) },
        )
    }
}

// A real disabled View has no click action, including if Android briefly
// retains an older accessibility node. The app's dial callback separately
// revalidates the current number before ever invoking Telecom.
private class NativeDialerActionControl(context: Context) : View(context) {
    private var longActionLabel: String? = null

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        isEnabled = false
        val mask = GradientDrawable().apply {
            setColor(android.graphics.Color.WHITE)
            cornerRadius = 10000f
        }
        background = RippleDrawable(ColorStateList.valueOf(android.graphics.Color.TRANSPARENT), null, mask)
    }

    fun bind(label: String, available: Boolean, rippleColor: Int, onCall: () -> Unit) =
        bind(label, available, rippleColor, null, null, onCall)

    fun bind(label: String, available: Boolean, rippleColor: Int,
        clearLabel: String?, onClear: (() -> Unit)?, onCall: () -> Unit) {
        val longEnabled = available && clearLabel != null && onClear != null
        val changed = contentDescription?.toString() != label ||
            isEnabled != available || isClickable != available ||
            isLongClickable != longEnabled || longActionLabel != clearLabel
        contentDescription = label
        longActionLabel = if (longEnabled) clearLabel else null
        // All listeners are replaced with the current Compose callbacks at binding.
        // Disable before replacing the listener, so all input routes fail closed.
        isEnabled = available
        if (available) setOnClickListener { if (isEnabled && isClickable) onCall() }
        else setOnClickListener(null)
        isClickable = available
        if (longEnabled && onClear != null) setOnLongClickListener {
            if (isEnabled && isLongClickable) { onClear(); true } else false
        } else setOnLongClickListener(null)
        isLongClickable = longEnabled
        isFocusable = available
        (background as RippleDrawable).setColor(ColorStateList.valueOf(rippleColor))
        if (changed && isAttachedToWindow) sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"

    override fun performClick(): Boolean =
        if (isEnabled && isClickable) super.performClick() else false

    override fun performLongClick(): Boolean =
        if (isEnabled && isLongClickable) super.performLongClick() else false

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isEnabled = isEnabled
        info.isClickable = isEnabled && isClickable
        if (!info.isClickable) info.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
        info.isLongClickable = isEnabled && isLongClickable
        info.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK)
        if (info.isLongClickable) info.addAction(
            AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, longActionLabel),
        )
    }
}

@Composable
internal fun HistoryDetail(
    group: HistoryGroup,
    contacts: Map<String, ContactNumber>,
    region: String?,
    accounts: Map<String, String>,
    onDial: (String) -> Unit,
    onCopy: (String) -> Unit,
    onContact: (String) -> Unit,
    onProvider: (CallProvider, String) -> Unit,
    quickBlock: QuickBlock?,
    label: String?,
    onBlock: (QuickBlock) -> Unit,
) {
    val recent = group.latest
    val c=LocalContext.current
    val matched by key(recent.id,recent.number,recent.timestamp) { produceState<String?>(null) {
        if(recent.kind==CallKind.Blocked && recent.number!=null) value=withContext(Dispatchers.IO) {
            runCatching{com.darkline.phone.screening.ScreeningStore.explanationForBlocked(c,recent.number,recent.timestamp)?.decision?.ruleLabel}.getOrNull()
        }
    }}
    val raw = recent.number
    val formatted = recent.formatted ?: raw?.let { displayNumber(it, region) }
    val name = contacts[group.key]?.name ?: label ?: recent.cachedName ?: formatted ?: stringResource(R.string.ui_hidden_caller)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        item {
            DetailHeader(name, formatted?.takeUnless { it == name })
            if (label != null && contacts[group.key] == null) {
                Text(stringResource(R.string.ui_local_label), Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
            }
            if (raw != null) {
                NumberActions(raw, onDial, onCopy, onProvider)
                TextButton(onClick = { onContact(raw) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ui_add_contact)) }
            }
            if(recent.kind==CallKind.Blocked) {
                val rule=matched
                Text(if(rule!=null)c.tr("Android marked this call blocked. Matching local decision: ","Android отметил вызов заблокированным. Совпадающее локальное решение: ")+rule
                    else c.tr("Android marked this call blocked; the exact rule is unknown.","Android отметил вызов заблокированным; точное правило неизвестно."),
                    style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (quickBlock != null) {
                TextButton(onClick = { onBlock(quickBlock) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(if (quickBlock.exists) R.string.ui_quick_unblock else R.string.ui_quick_block))
                }
            }
        }
        item { SectionLabel(stringResource(R.string.ui_section_events), Modifier.padding(top = 4.dp, start = 4.dp)) }
        items(group.entries, key = { it.id }) { event ->
            Surface(shape = RoundedCornerShape(19.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Row(Modifier.fillMaxWidth().padding(11.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CallIcon(event.kind, event.video)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(event.kind.title), style = MaterialTheme.typography.titleMedium)
                        var meta = stringResource(R.string.ui_label_time, eventDate(event.timestamp), timeLabel(event.timestamp))
                        event.accountId?.let(accounts::get)?.let { meta += " • $it" }
                        if (event.durationSeconds > 0) meta += " • " + durationLabel(event.durationSeconds)
                        Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        event.regionIso?.uppercase(Locale.ROOT)?.let { iso ->
                            val country = Locale("", iso).displayCountry
                            if (country.isNotBlank()) Text(stringResource(R.string.ui_label_region, country), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ContactDetail(
    contact: ContactNumber,
    related: List<ContactNumber>,
    onDial: (String) -> Unit,
    onCopy: (String) -> Unit,
    onContact: () -> Unit,
    onProvider: (CallProvider, String) -> Unit,
    onSim: ((ContactNumber)->Unit)?=null,
    pinned:List<ContactNumber> = emptyList(), onPin:((ContactNumber,String)->Unit)?=null,
    onEdit:(()->Unit)?=null,history:List<HistoryEvent> = emptyList(),region:String?=null,onHistory:((HistoryGroup)->Unit)?=null,
) {
    val c=LocalContext.current
    val matching by key(related,contact,history,region){produceState<List<HistoryEvent>>(emptyList()){
        value=withContext(Dispatchers.Default){
            val keys=related.ifEmpty{listOf(contact)}.mapNotNull{canonicalNumber(it.number,region)}.toSet()
            history.filter{ e->e.number!=null && canonicalNumber(e.number,e.regionIso ?: region) in keys }.sortedByDescending{it.timestamp}.take(40)
        }
    }}
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            DetailHeader(contact.name, null)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.Center) {
                TextButton(onContact) { Text(stringResource(R.string.ui_contact_view)) }
                if(onEdit!=null)TextButton(onEdit){Text(c.tr("Edit","Изменить"))}
            }
        }
        item { SectionLabel(stringResource(R.string.ui_contact_numbers), Modifier.padding(start = 4.dp)) }
        items(related.ifEmpty { listOf(contact) }.distinctBy { it.normalized ?: it.number }, key = { it.id }) { row ->
            Surface(shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Text(row.number, style = MaterialTheme.typography.titleMedium)
                    row.type?.let { kind ->
                        val label=android.provider.ContactsContract.CommonDataKinds.Phone.getTypeLabel(c.resources,kind,row.label).toString()
                        if(label.isNotBlank()) Text(label,style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    NumberActions(row.suggestedDialString() ?: row.number, onDial, onCopy, onProvider)
                    if(onPin!=null && !row.lookupKey.isNullOrBlank()){
                        val isPinned=pinned.any{it.lookupKey==row.lookupKey && it.number==row.number}
                        TextButton({onPin(row,if(isPinned)"unpin" else "pin")}){Text(if(isPinned)c.tr("Unpin in DarkLine","Открепить в DarkLine") else c.tr("Pin in DarkLine","Закрепить в DarkLine"))}
                    }
                    if(onSim!=null && !row.lookupKey.isNullOrBlank()) TextButton(onClick={onSim(row)}) { Text(c.tr("Preferred SIM for this number","Предпочитаемая SIM для номера")) }
                }
            }
        }
        if(matching.isNotEmpty() && onHistory!=null) {
            item{SectionLabel(c.tr("Calls to these numbers","Вызовы по этим номерам"))}
            items(matching,key={"event-"+it.id}){event->
                TextButton({onHistory(HistoryGroup(canonicalNumber(event.number,event.regionIso?:region) ?: "hidden:"+event.id,listOf(event)))},Modifier.fillMaxWidth()){
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        CallIcon(event.kind,event.video);Text(eventDate(event.timestamp)+" · "+timeLabel(event.timestamp)+" · "+stringResource(event.kind.title))
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailHeader(name: String, subtitle: String?) {
    Column(Modifier.fillMaxWidth().padding(vertical = 13.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        ContactAvatar(name, 72)
        Text(name, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        subtitle?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NumberActions(raw: String, onDial: (String) -> Unit, onCopy: (String) -> Unit, onProvider: (CallProvider, String) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { onDial(raw) }, modifier = Modifier.weight(1f)) {
            Glyph(PhoneGlyph.Call, Modifier.size(18.dp))
            Spacer(Modifier.width(7.dp))
            Text(stringResource(R.string.ui_call))
        }
        GlyphButton(PhoneGlyph.Copy, stringResource(R.string.ui_copy_number), { onCopy(raw) })
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AssistChip(onClick = { onProvider(CallProvider.Meet, raw) }, label = { Text(stringResource(R.string.ui11_meet)) },
            leadingIcon = { Glyph(PhoneGlyph.Video, Modifier.size(16.dp)) })
        AssistChip({ onProvider(CallProvider.Telegram, raw) }, { Text(stringResource(R.string.ui_telegram)) })
        AssistChip({ onProvider(CallProvider.WhatsApp, raw) }, { Text(stringResource(R.string.ui_whatsapp)) })
    }
}

@Composable
internal fun SettingsHub(
    onPhone: () -> Unit, onScreening: () -> Unit, onSpeed: () -> Unit,
    onExportHistory: () -> Unit, onSource: () -> Unit,
    onLegal: () -> Unit,
    onBusinessCard: () -> Unit,
    onAbout: () -> Unit,
    onNoise: () -> Unit,
    onDiagnostics: (() -> Unit)? = null,
) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            SettingsGroup {
                PreferencesRow(PhoneGlyph.Tune, R.string.ui_preferences, R.string.ui_preferences_note, onPhone)
                SettingsDivider()
                PreferencesRow(PhoneGlyph.History, R.string.ui_export_history, R.string.ui11_export_history_note, onExportHistory)
            }
        }
        item {
            SettingsGroup {
                PreferencesRow(PhoneGlyph.Shield, R.string.ui_screening, R.string.ui_screening_note, onScreening)
                SettingsDivider()
                PreferencesRow(PhoneGlyph.Keypad, R.string.ui_speed_setup, R.string.ui_speed_details, onSpeed)
            }
        }
        item {
            SettingsGroup {
                PreferencesRow(PhoneGlyph.Shield, R.string.legal_title, R.string.legal_settings_row_detail, onLegal)
                SettingsDivider()
                PreferencesRow(PhoneGlyph.Tune, R.string.about_title, null, onAbout)
                SettingsDivider()
                PreferencesRow(PhoneGlyph.Link, R.string.ui_app_source, null, onSource)
                if (onDiagnostics != null) {
                    SettingsDivider()
                    PreferencesRow(PhoneGlyph.Tune, R.string.ui11_diagnostics, null, onDiagnostics)
                }
            }
        }
        item {
            SettingsGroup {
                PreferencesRow(PhoneGlyph.Person, R.string.business_card_title, null, onBusinessCard)
                SettingsDivider()
                PreferencesRow(PhoneGlyph.Tune, R.string.ui12_noise_preview, R.string.ui12_noise_preview_note, onNoise)
            }
        }
    }
}

@Composable
internal fun ContactSettingsPane(
    ascending: Boolean, favoritesOnly: Boolean, hideDuplicates: Boolean, canExport: Boolean,
    setAscending: (Boolean) -> Unit, setFavorites: (Boolean) -> Unit, setDuplicates: (Boolean) -> Unit,
    onAccounts: () -> Unit, onManage: () -> Unit, onImport: () -> Unit, onExport: () -> Unit,
) {
    var confirmExport by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            SettingsGroup {
                PreferencesRow(PhoneGlyph.Person, R.string.ui11_accounts, R.string.ui11_accounts_note, onAccounts)
                SettingsDivider()
                PreferencesRow(PhoneGlyph.Person, R.string.ui11_manage_contacts, R.string.ui11_manage_contacts_note, onManage)
            }
        }
        item {
            SettingsGroup {
                ContactPreferenceToggle(R.string.ui11_favorites_only, favoritesOnly, setFavorites)
                SettingsDivider(inset = 16.dp)
                ContactPreferenceToggle(R.string.ui11_hide_duplicates, hideDuplicates, setDuplicates)
                SettingsDivider(inset = 16.dp)
                ContactPreferenceToggle(R.string.ui11_sort_ascending, ascending, setAscending)
            }
        }
        item {
            SettingsGroup {
                PreferencesRow(PhoneGlyph.Add, R.string.ui11_import_contacts, R.string.ui11_import_note, onImport)
                SettingsDivider()
                if (canExport) PreferencesRow(PhoneGlyph.Copy, R.string.ui11_export_contacts, R.string.ui11_export_note) { confirmExport = true }
                else Text(stringResource(R.string.ui11_export_unavailable), Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (confirmExport) AlertDialog(
        onDismissRequest = { confirmExport = false },
        title = { Text(stringResource(R.string.ui11_export_contacts)) },
        text = { Text(stringResource(R.string.ui11_export_confirm)) },
        confirmButton = {
            TextButton(onClick = { confirmExport = false; if (canExport) onExport() }) {
                Text(stringResource(R.string.ui11_export_contacts))
            }
        },
        dismissButton = { TextButton(onClick = { confirmExport = false }) { Text(stringResource(R.string.ui_cancel)) } },
    )
}

@Composable
private fun ContactPreferenceToggle(title: Int, enabled: Boolean, onToggle: (Boolean) -> Unit) {
    val label = stringResource(title)
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium, letterSpacing = (-0.1).sp))
        Switch(checked = enabled, onCheckedChange = onToggle, modifier = Modifier.semantics { contentDescription = label })
    }
}

@Composable
private fun SettingsGroup(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = .92f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .80f))) {
        Column(Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
private fun SettingsDivider(inset: androidx.compose.ui.unit.Dp = 60.dp) {
    HorizontalDivider(Modifier.padding(start = inset, end = 14.dp), thickness = .5.dp, color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun PreferencesRow(glyph: PhoneGlyph, title: Int, subtitle: Int?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 58.dp).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(32.dp).background(MaterialTheme.colorScheme.primary.copy(alpha = .09f), RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center) {
            Glyph(glyph, Modifier.size(19.dp), tint = MaterialTheme.colorScheme.primary)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium, letterSpacing = (-0.15).sp))
            subtitle?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall.copy(letterSpacing = 0.sp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Glyph(PhoneGlyph.Chevron, Modifier.size(17.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .7f))
    }
}

@Composable
internal fun SpeedList(values: Map<String, String>, onClick: (String) -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Text(stringResource(R.string.ui_speed_details), Modifier.padding(bottom = 9.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(('2'..'9').map { it.toString() }) { digit ->
            Surface(onClick = { onClick(digit) }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(17.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.ui_speed_slot, digit)) },
                    supportingContent = values[digit]?.let { n -> { Text(n) } },
                    trailingContent = { Glyph(PhoneGlyph.Chevron, Modifier.size(21.dp)) },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                )
            }
        }
    }
}

@Composable
private fun LoadingIndicator() {
    Box(Modifier.fillMaxWidth().padding(36.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.size(26.dp))
    }
}
