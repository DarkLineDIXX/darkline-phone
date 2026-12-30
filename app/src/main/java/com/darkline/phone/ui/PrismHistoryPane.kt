// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.darkline.phone.R
import com.darkline.phone.screening.CallerLabelIndex
import com.darkline.phone.telecom.tr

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
    blockedCount: Int? = null,
    missedCount: Int? = null,
    includeBlocked: Boolean = false,
    onIncludeBlocked: (Boolean)->Unit = {},
    canRestoreHiddenEntries: Boolean = false,
    onRestoreHiddenEntries: ()->Unit = {},
    hiddenBlocked: Set<String> = emptySet(),
    onToggleBlockedNumber: ((String)->Unit)? = null,
    onRemoveBlocked: ((HistoryEvent)->Unit)? = null,
    filterInHeader:Boolean=false,
    listState: androidx.compose.foundation.lazy.LazyListState = rememberLazyListState(),
) {
    val c=LocalContext.current
    val tight=LocalConfiguration.current.screenWidthDp<360 || LocalDensity.current.fontScale>=1.3f
    val state=listState
    val ready=canRead && !loading && !failed
    val unavailableState=rememberLazyListState()
    val displayedState=if(ready)state else unavailableState
    val localLabelIndex = remember(localLabels) { CallerLabelIndex(localLabels) }
    // Never measure a transient loading/error/permission list against the
    // retained real Journal anchor. The unavailable state has no personal rows.
    key(ready){LazyColumn(
        modifier = modifier.testTag("prism_history_list").prismBrowseMetrics(state.takeIf{ready}), state=displayedState,
        contentPadding = PaddingValues(start = PrismTokens.space16,end=PrismTokens.space16,top=PrismTokens.space8,bottom=bottomInset),
        verticalArrangement = Arrangement.spacedBy(PrismTokens.space4),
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
                    Column(verticalArrangement=Arrangement.spacedBy(PrismTokens.space8)){
                        if(!filterInHeader) HistoryFilterMenu(filter,onFilter,onFacets,onStats,Modifier.fillMaxWidth())
                        if(tight) {
                            // Large-font/narrow windows must never break a short
                            // status label inside a half-width chip.
                            JournalCountCard(c.tr("Missed","Пропущено"),if(loading||failed)null else missedCount,
                                PhoneGlyph.Missed,filter==CallKind.Missed,
                                Modifier.fillMaxWidth().testTag("prism_history_missed"),{onFilter(if(filter==CallKind.Missed)null else CallKind.Missed)})
                            JournalCountCard(c.tr("Blocked","Блокировки"),if(loading||failed)null else blockedCount,
                                PhoneGlyph.Block,false,Modifier.fillMaxWidth().testTag("prism_history_blocked"),{onFilter(CallKind.Blocked)})
                        } else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(PrismTokens.space8)){
                            JournalCountCard(c.tr("Missed","Пропущено"),if(loading||failed)null else missedCount,
                                PhoneGlyph.Missed,filter==CallKind.Missed,
                                Modifier.weight(1f).testTag("prism_history_missed"),{onFilter(if(filter==CallKind.Missed)null else CallKind.Missed)})
                            JournalCountCard(c.tr("Blocked","Блокировки"),if(loading||failed)null else blockedCount,
                                PhoneGlyph.Block,false,Modifier.weight(1f).testTag("prism_history_blocked"),{onFilter(CallKind.Blocked)})
                        }
                    }
                }
                if(facetsActive) TextButton(onClearFacets){Text(c.tr("Clear period and line filters","Сбросить фильтры периода и линии"))}
                // The selected filter is named by the filter control itself. "All calls"
                // resets it; a second redundant chip would make the header taller.
            }
        }
        when {
            !canRead -> Unit
            failed -> item { StateContent(PhoneGlyph.History, R.string.ui_history_error, button = R.string.ui_retry, onClick = onRetry) }
            loading -> item { Box(Modifier.fillMaxWidth().padding(PrismTokens.space32),contentAlignment=Alignment.Center){CircularProgressIndicator(Modifier.size(26.dp))} }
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
                    Row(Modifier.fillMaxWidth().padding(start=4.dp,top=7.dp,bottom=3.dp),verticalAlignment=Alignment.CenterVertically,
                        horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        Text(prismSectionDayLabel(section.day,section.groups.first().latest.timestamp),style=MaterialTheme.typography.labelLarge,
                            color=MaterialTheme.colorScheme.onSurfaceVariant)
                        HorizontalDivider(Modifier.weight(1f),thickness=.5.dp,color=MaterialTheme.colorScheme.outlineVariant)
                    }
                }
                itemsIndexed(section.groups, key = { _, group -> "${section.day}:${group.key}:${group.latest.kind == CallKind.Blocked}" }) { index, group ->
                    val event = group.latest
                    val number = event.number
                    val display = event.formatted ?: number?.let { displayNumber(it, region) }
                    val localLabel = localLabelIndex.lookup(canonicalNumber(number,event.regionIso ?: region) ?: group.key)
                    val label = contacts[group.key]?.name ?: localLabel ?: event.cachedName ?: display ?: stringResource(R.string.ui_hidden_caller)
                    val direction=prismCompactDirection(c,event.kind)
                    val actualLine=event.accountId?.let(accounts::get)
                    var metadata = direction + " · " + (actualLine ?: c.tr("Unknown line","Линия неизвестна"))
                    if (localLabel != null && contacts[group.key] == null) metadata += " · " + stringResource(R.string.ui_local_label)
                    var expanded by rememberSaveable { mutableStateOf(false) }
                    var menu by remember { mutableStateOf(false) }
                    val repeated = group.entries.size > 1
                    val shape = RoundedCornerShape(18.dp)
                    val expansionDescription = stringResource(if (expanded) R.string.ui12_expanded else R.string.ui12_collapsed)
                    val longLabel = stringResource(R.string.ui12_history_actions)
                    Box {
                        Surface(
                            modifier = Modifier.fillMaxWidth().clip(shape).testTag("prism_history_group").combinedClickable(
                                role = Role.Button,
                                onClick = { onOpen(group) },
                                onLongClick = { menu = true }, onLongClickLabel = longLabel,
                            ),
                            shape = shape,
                            color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha=.9f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .58f)),
                        ) {
                            Column(if(expanded)Modifier.prismShell() else Modifier) {
                                Row(Modifier.fillMaxWidth().heightIn(min=54.dp).padding(start=9.dp,end=3.dp,top=3.dp,bottom=3.dp),verticalAlignment=Alignment.CenterVertically) {
                                    if(contacts[group.key]!=null && event.kind!=CallKind.Blocked) ContactAvatar(label,34,contacts[group.key]?.photoUri) else CallIcon(event.kind, event.video)
                                    Column(Modifier.weight(1f).padding(horizontal = 7.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                        Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.titleSmall.copy(fontSize=15.sp,lineHeight=19.sp,fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
                                            color = if (event.kind == CallKind.Missed) prismContrast(MaterialTheme.colorScheme.error,
                                                MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha=.9f).compositeOver(MaterialTheme.colorScheme.surface),
                                                MaterialTheme.colorScheme.onSurface,4.5) else MaterialTheme.colorScheme.onSurface)
                                        Text(metadata, maxLines = if(tight)3 else if(repeated || localLabel!=null || event.kind==CallKind.Blocked)2 else 1, overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.bodySmall.copy(letterSpacing = 0.sp),
                                            color = if(event.kind==CallKind.Missed)prismContrast(MaterialTheme.colorScheme.error,
                                                MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha=.9f).compositeOver(MaterialTheme.colorScheme.surface),
                                                MaterialTheme.colorScheme.onSurfaceVariant,4.5) else MaterialTheme.colorScheme.onSurfaceVariant)
                                        if(tight || event.kind==CallKind.Blocked) Text(timeLabel(event.timestamp),style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
                                        if (event.kind == CallKind.Blocked && number != null && blockedNumberKey(event,region) in hiddenBlocked)
                                            Text(c.tr("Hidden in journal","Скрыт из журнала"),style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)

                                    }
                                    if (!tight && event.kind==CallKind.Blocked && onToggleBlockedNumber!=null && blockedNumberKey(event,region)!=null){
                                        val hash=blockedNumberKey(event,region)!!
                                        Surface(shape=RoundedCornerShape(13.dp),color=if(hash in hiddenBlocked)MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                                            border=BorderStroke(1.dp,MaterialTheme.colorScheme.outlineVariant.copy(alpha=.65f))) {
                                            TextButton({onToggleBlockedNumber(hash)},contentPadding=PaddingValues(horizontal=8.dp,vertical=0.dp)){
                                                Text(if(hash in hiddenBlocked)c.tr("Restore","Вернуть") else c.tr("Hide","Скрыть"),maxLines=1,style=MaterialTheme.typography.labelMedium)
                                            }
                                        }
                                        GlyphButton(PhoneGlyph.More,c.tr("More","Действия"),{menu=true})
                                    } else if(!tight && event.kind!=CallKind.Blocked) {
                                    Text(timeLabel(event.timestamp),style=MaterialTheme.typography.labelMedium,
                                        color=if(event.kind==CallKind.Missed)prismContrast(MaterialTheme.colorScheme.error,MaterialTheme.colorScheme.surfaceContainerLow,MaterialTheme.colorScheme.onSurfaceVariant,4.5) else MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1)
                                    }
                                    if (repeated) {
                                        val summary=stringResource(if(expanded)R.string.ui12_history_collapse else R.string.ui12_history_expand,group.entries.size)
                                        Box(Modifier.sizeIn(minWidth=PrismTokens.minTarget,minHeight=PrismTokens.minTarget)
                                            .clip(CircleShape).clickable{expanded=!expanded}.testTag("prism_history_expand")
                                            .semantics{contentDescription=summary},contentAlignment=Alignment.Center) {
                                            val mixedMissed=group.entries.any {it.kind==CallKind.Missed} && event.kind!=CallKind.Missed
                                            val accent=if(mixedMissed)prismContrast(MaterialTheme.colorScheme.error,MaterialTheme.colorScheme.surfaceContainerLow,MaterialTheme.colorScheme.onSurface,4.5)else MaterialTheme.colorScheme.primary
                                            Row(Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh,CircleShape).padding(horizontal=5.dp,vertical=3.dp),verticalAlignment=Alignment.CenterVertically) {
                                                if(mixedMissed)Glyph(PhoneGlyph.Missed,Modifier.size(12.dp).semantics{
                                                    contentDescription=c.tr("Includes missed calls","Есть пропущенные вызовы")
                                                },accent)
                                                Text("×"+group.entries.size,style=MaterialTheme.typography.labelSmall,color=accent)
                                                Glyph(PhoneGlyph.Chevron,Modifier.size(12.dp).rotate(if(expanded)90f else 0f),accent)
                                            }
                                        }
                                    }
                                    if (number != null && event.kind!=CallKind.Blocked) Surface(shape=CircleShape,
                                        color=if(expanded)MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh){
                                        GlyphButton(PhoneGlyph.Call, stringResource(R.string.ui_call), { onDial(number) })
                                    }
                                    else if (!repeated && event.kind!=CallKind.Blocked) Glyph(PhoneGlyph.Chevron, Modifier.padding(end = 10.dp).size(20.dp))
                                }
                                if(tight && event.kind==CallKind.Blocked && blockedNumberKey(event,region)!=null && onToggleBlockedNumber!=null) {
                                    val hash=blockedNumberKey(event,region)!!
                                    Row(Modifier.fillMaxWidth().padding(horizontal=10.dp),verticalAlignment=Alignment.CenterVertically) {
                                        TextButton({onToggleBlockedNumber(hash)},modifier=Modifier.weight(1f)){
                                            Text(if(hash in hiddenBlocked)c.tr("Restore","Вернуть") else c.tr("Hide","Скрыть"))
                                        }
                                        GlyphButton(PhoneGlyph.More,c.tr("More","Действия"),{menu=true})
                                    }
                                }
                                if (repeated && expanded) group.entries.take(30).forEach { entry ->
                                    HorizontalDivider(Modifier.padding(horizontal = 14.dp), thickness = .5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) {
                                        onOpen(HistoryGroup(group.key, listOf(entry)))
                                    }.padding(horizontal = 12.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                                        CallIcon(entry.kind, entry.video)
                                        Column(Modifier.weight(1f)) {
                                            Text(prismCompactDirection(c,entry.kind),style=MaterialTheme.typography.titleSmall)
                                            Text((entry.accountId?.let(accounts::get)?:c.tr("Unknown line","Линия неизвестна"))+" · "+durationLabel(entry.durationSeconds),
                                                style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=2,overflow=TextOverflow.Ellipsis)
                                        }
                                        Text(exactTimeLabel(entry.timestamp),style=MaterialTheme.typography.labelMedium,
                                            color=if(entry.kind==CallKind.Missed)prismContrast(MaterialTheme.colorScheme.error,MaterialTheme.colorScheme.surfaceContainerLow,MaterialTheme.colorScheme.onSurface,4.5)
                                            else MaterialTheme.colorScheme.onSurfaceVariant,maxLines=1)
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
        if(filter==CallKind.Blocked && canRead && !loading && !failed) item("blocked-rule-note") {
            Surface(shape=RoundedCornerShape(14.dp),color=MaterialTheme.colorScheme.surfaceContainerLow,
                border=BorderStroke(1.dp,MaterialTheme.colorScheme.outlineVariant.copy(alpha=.7f)),
                modifier=Modifier.fillMaxWidth().padding(top=8.dp)) {
                Text(c.tr("Deleting an entry does not remove its blocking rule.","Удаление записи не снимает блокировку."),
                    style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier=Modifier.padding(horizontal=12.dp,vertical=10.dp))
            }
        }
    }}
}

/** The same filter menu can live beside the title on phones, or remain in the
 * scrolling list at larger fonts/narrow widths; only one instance is shown. */
@Composable
internal fun HistoryFilterMenu(filter:CallKind?,onFilter:(CallKind?)->Unit,onFacets:(()->Unit)?,onStats:(()->Unit)?,
    modifier:Modifier=Modifier,enabled:Boolean=true) {
    val c=LocalContext.current
    val colors=MaterialTheme.colorScheme
    var open by remember{mutableStateOf(false)}
    val options=listOf(
        null to R.string.ui_kind_all,
        CallKind.Missed to R.string.ui_kind_missed,
        CallKind.Incoming to R.string.ui_kind_in,
        CallKind.Outgoing to R.string.ui_kind_out,
        CallKind.Blocked to R.string.ui_kind_blocked,
        CallKind.Rejected to R.string.ui_kind_rejected,
        CallKind.Voicemail to R.string.ui_kind_voicemail,
        CallKind.Other to R.string.ui_kind_other,
    )
    Box(modifier){
        Surface(onClick={open=true},enabled=enabled,shape=CircleShape,
            color=if(filter!=null)colors.primaryContainer else colors.surfaceContainerLow,
            border=BorderStroke(1.dp,colors.outlineVariant.copy(alpha=.75f)),
            modifier=Modifier.heightIn(min=PrismTokens.minTarget).testTag("prism_history_filter")) {
            Row(Modifier.padding(horizontal=11.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(7.dp)){
                Glyph(PhoneGlyph.Tune,Modifier.size(18.dp),colors.primary)
                Text(if(filter==null)c.tr("All calls","Все вызовы") else stringResource(options.first{it.first==filter}.second),
                    style=MaterialTheme.typography.labelLarge,maxLines=2,overflow=TextOverflow.Ellipsis,modifier=Modifier.widthIn(max=109.dp))
            }
        }
        DropdownMenu(open,{open=false}){
            options.filterNot{it.first==CallKind.Blocked}.forEach{(kind,label)->DropdownMenuItem(text={Text(stringResource(label))},onClick={open=false;onFilter(kind)})}
            if(onFacets!=null)DropdownMenuItem(text={Text(c.tr("Period and line","Период и линия"))},onClick={open=false;onFacets()})
            if(onStats!=null)DropdownMenuItem(text={Text(c.tr("Statistics","Статистика"))},onClick={open=false;onStats()})
        }
    }
}

@Composable internal fun prismSectionDayLabel(day:java.time.LocalDate,timestamp:Long):String {
    val today=LocalCallCalendar.current.second
    val relative=eventDate(timestamp)
    val locale=LocalConfiguration.current.locales[0]?:java.util.Locale.ROOT
    return if(day==today || day==today.minusDays(1))relative+", "+day.format(java.time.format.DateTimeFormatter.ofPattern("d MMMM",locale)) else relative
}

internal fun prismCompactDirection(c:android.content.Context,kind:CallKind):String=when(kind){
    CallKind.Incoming -> c.tr("Incoming","Входящий")
    CallKind.Outgoing -> c.tr("Outgoing","Исходящий")
    CallKind.Missed -> c.tr("Missed","Пропущенный")
    CallKind.Blocked -> c.tr("Blocked","Заблокирован")
    else -> c.getString(kind.title)
}

@Composable
private fun JournalCountCard(title:String,count:Int?,glyph:PhoneGlyph,selected:Boolean,modifier:Modifier,onClick:()->Unit) {
    val colors=MaterialTheme.colorScheme
    val tight=LocalConfiguration.current.screenWidthDp<360 || LocalDensity.current.fontScale>=1.3f
    Surface(onClick=onClick,modifier=modifier.heightIn(min=48.dp).semantics{this.selected=selected},shape=CircleShape,
        color=if(selected)colors.primaryContainer else colors.surfaceContainerHigh,
        contentColor=if(selected)colors.onPrimaryContainer else colors.onSurface,
        border=BorderStroke(1.dp,colors.outlineVariant.copy(alpha=.75f))) {
        Row(Modifier.prismShell().padding(horizontal=10.dp,vertical=6.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            Glyph(glyph,Modifier.size(18.dp),if(selected)colors.onPrimaryContainer else prismContrast(colors.error,colors.surfaceContainerHigh,colors.onSurface,3.0))
            Text(title,modifier=Modifier.weight(1f),style=MaterialTheme.typography.labelLarge.copy(letterSpacing=0.sp),maxLines=if(tight)2 else 1,overflow=TextOverflow.Ellipsis)
            Box(Modifier.background(colors.primary.copy(alpha=.15f),CircleShape).padding(horizontal=7.dp,vertical=4.dp),contentAlignment=Alignment.Center){
                Text(count?.toString() ?: "—",style=MaterialTheme.typography.labelLarge,fontWeight=FontWeight.SemiBold)
            }
        }
    }
}
