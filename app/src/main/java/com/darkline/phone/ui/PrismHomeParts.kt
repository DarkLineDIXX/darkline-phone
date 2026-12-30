// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.content.Context
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.darkline.phone.R
import com.darkline.phone.media.MediaPreferences
import com.darkline.phone.telecom.tr

/** Edge highlights on clipped surfaces; actual dock backdrop uses a separate local graphics layer. */
internal fun Modifier.prismShell():Modifier=composed {
    val c=LocalContext.current
    val p=remember(c){MediaPreferences(c)}
    val pm=remember(c){c.getSystemService(PowerManager::class.java)}
    val am=remember(c){c.getSystemService(AccessibilityManager::class.java)}
    val minimalDevice = remember(c) { c.getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice != false }
    val motionAllowed = android.animation.ValueAnimator.areAnimatorsEnabled()
    var mode by remember(p){ mutableStateOf(p.glassMode) }
    var saver by remember(pm){mutableStateOf(pm?.isPowerSaveMode!=false)}
    var accessible by remember(am){mutableStateOf(am?.isTouchExplorationEnabled==true)}
    DisposableEffect(p,pm,am) {
        val listener=android.content.SharedPreferences.OnSharedPreferenceChangeListener{_,k->if(k=="glass_mode" || k==null)mode=p.glassMode}
        val access=AccessibilityManager.TouchExplorationStateChangeListener { accessible=it }
        val receiver=object:android.content.BroadcastReceiver(){override fun onReceive(context:Context?,intent:android.content.Intent?){saver=pm?.isPowerSaveMode!=false}}
        p.prefs.registerOnSharedPreferenceChangeListener(listener)
        val registered=runCatching{ContextCompat.registerReceiver(c,receiver,android.content.IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),ContextCompat.RECEIVER_NOT_EXPORTED);true}.getOrDefault(false)
        am?.addTouchExplorationStateChangeListener(access)
        onDispose {p.prefs.unregisterOnSharedPreferenceChangeListener(listener);if(registered)runCatching{c.unregisterReceiver(receiver)};am?.removeTouchExplorationStateChangeListener(access)}
    }
    if(mode!="auto" || saver || accessible || minimalDevice || !motionAllowed) this else {
        val colors=MaterialTheme.colorScheme
        val bright=colors.surface.luminance()>.5f
        val tint=colors.primary
        drawWithCache {
            // Tinted material, not a painted horizontal stripe. Top-left
            // specular rolloff and thin edge highlight echo the call surfaces.
            val sheen=Brush.verticalGradient(0f to Color.White.copy(alpha=if(bright).34f else .19f),
                .09f to tint.copy(alpha=if(bright).04f else .11f),.35f to Color.Transparent,
                .83f to Color.Transparent,1f to Color.White.copy(alpha=if(bright).10f else .045f))
            val lateral=Brush.radialGradient(listOf(Color.White.copy(alpha=if(bright).13f else .07f),Color.Transparent),
                center=Offset(size.width*.17f,0f),radius=maxOf(size.width*.4f,size.height*.75f).coerceAtLeast(1f))
            onDrawWithContent { drawRect(sheen);drawRect(lateral);drawContent() }
        }
    }
}

/** Dedicated glass face for the dock's in-process local backdrop. Fallback
 * is opaque and shares the exact same dimensions and accessibility targets. */
@Composable internal fun prismDockRim(optical:Boolean):BorderStroke {
    val colors=MaterialTheme.colorScheme
    if(!optical)return BorderStroke(1.dp,colors.outlineVariant)
    val bright=colors.surface.luminance()>.5f
    return BorderStroke(1.dp,Brush.verticalGradient(0f to Color.White.copy(alpha=if(bright).65f else .47f),
        .25f to colors.primary.copy(alpha=.35f),.62f to colors.outlineVariant.copy(alpha=.8f),
        1f to colors.primary.copy(alpha=if(bright).4f else .55f)))
}
@Composable internal fun Modifier.prismDockFace(optical:Boolean):Modifier {
    val colors=MaterialTheme.colorScheme
    if(!optical)return background(colors.surfaceContainerHigh)
    val bright=colors.surface.luminance()>.5f
    val base=colors.primary.copy(alpha=if(bright).04f else .11f).compositeOver(colors.surfaceContainerHigh)
    return drawWithCache {
        val face=Brush.verticalGradient(0f to base.copy(alpha=.65f),.2f to base.copy(alpha=.54f),
            .76f to base.copy(alpha=.52f),1f to base.copy(alpha=.72f))
        val specular=Brush.verticalGradient(0f to Color.White.copy(alpha=if(bright).36f else .21f),
            .15f to Color.White.copy(alpha=if(bright).09f else .05f),.45f to Color.Transparent,
            .8f to Color.Transparent,1f to colors.primary.copy(alpha=.08f))
        val left=Brush.radialGradient(listOf(Color.White.copy(alpha=if(bright).14f else .07f),Color.Transparent),
            center=Offset(size.width*.17f,0f),radius=maxOf(size.width*.42f,size.height*.8f).coerceAtLeast(1f))
        onDrawWithContent{drawRect(face);drawRect(specular);drawRect(left);drawContent()}
    }
}

@Composable internal fun PrismRail(active:String,keypad:Boolean,onTab:(Int)->Unit,onPad:()->Unit) {
    val tabs=listOf(Triple("Recent",PhoneGlyph.History,R.string.ui_recent),Triple("Contacts",PhoneGlyph.Person,R.string.ui_contacts),
        Triple("ArchivedMessages",PhoneGlyph.AnswerMachine,R.string.ui11_answer_tab))
    NavigationRail(containerColor=MaterialTheme.colorScheme.surfaceContainerLow) {
        Spacer(Modifier.height(12.dp))
        val padLabel=stringResource(R.string.ui_keypad)
        SmallFloatingActionButton(onClick=onPad,modifier=Modifier.semantics{contentDescription=padLabel},containerColor=if(keypad)MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest) {
            androidx.compose.runtime.CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                Glyph(PhoneGlyph.Keypad,Modifier.size(24.dp))
            }
        }
        Spacer(Modifier.height(16.dp))
        tabs.forEachIndexed { i,(key,icon,text) -> NavigationRailItem(selected=active==key,onClick={onTab(i)},
            icon={Glyph(icon)},label={Text(stringResource(text))}) }
    }
}

@Composable private fun PrismSearchFacet(label:String,index:Int,chosen:Boolean,modifier:Modifier,wrapWhole:Boolean,onClick:()->Unit) {
    val colors=MaterialTheme.colorScheme
    Surface(onClick=onClick,shape=CircleShape,color=if(chosen)colors.primaryContainer else colors.surfaceContainerLow,
        contentColor=if(chosen)colors.onPrimaryContainer else colors.onSurfaceVariant,
        border=BorderStroke(1.dp,(if(chosen)colors.primary else colors.outlineVariant).copy(alpha=.72f)),
        modifier=modifier.heightIn(min=48.dp).testTag("prism_search_facet_$index").semantics{selected=chosen}) {
        Box(Modifier.padding(horizontal=if(wrapWhole)12.dp else 6.dp,vertical=6.dp),contentAlignment=Alignment.Center){
            Text(label,maxLines=1,softWrap=false,overflow=TextOverflow.Ellipsis,textAlign=TextAlign.Center,
                style=MaterialTheme.typography.labelLarge.copy(fontWeight=FontWeight.Medium))
        }
    }
}

@Composable private fun PrismSearchEventTime(event:HistoryEvent) {
    val colors=MaterialTheme.colorScheme
    Text(exactTimeLabel(event.timestamp),style=MaterialTheme.typography.labelSmall,color=if(event.kind==CallKind.Missed)
        prismContrast(colors.error,colors.surfaceContainerLow,colors.onSurfaceVariant,4.5) else colors.onSurfaceVariant,maxLines=1)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun PrismSearchResults(c:Context,contacts:List<ContactNumber>,days:List<HistoryDay>,
    byNumber:Map<String,ContactNumber>,onContact:(ContactNumber)->Unit,onHistory:(HistoryGroup)->Unit,showPrompt:Boolean,
    contactsReady:Boolean=true,historyReady:Boolean=true,canReadContacts:Boolean=true,canReadHistory:Boolean=true,
    onDial:((String)->Unit)?=null,pinned:List<ContactNumber> = emptyList(),recentSearches:List<String> = emptyList(),onRecentSearch:((String)->Unit)?=null,onRemoveRecent:((String)->Unit)?=null,onClearRecent:(()->Unit)?=null,
    contactsFailed:Boolean=false,historyFailed:Boolean=false,query:String="",onRetry:(()->Unit)?=null,
    accounts:Map<String,String> = emptyMap(),onDialContact:((ContactNumber)->Unit)?=null) {
    val colors=MaterialTheme.colorScheme
    val searchConfig=androidx.compose.ui.platform.LocalConfiguration.current
    val tight=searchConfig.screenWidthDp<360 || searchConfig.fontScale>=1.3f
    var facet by rememberSaveable { mutableIntStateOf(0) }
    val listState=rememberLazyListState()
    var lastQuery by remember { mutableStateOf(query) }
    LaunchedEffect(query) {
        if(lastQuery!=query){lastQuery=query;listState.scrollToItem(0)}
    }
    val contactsUsable=canReadContacts && contactsReady && !contactsFailed
    val historyUsable=canReadHistory && historyReady && !historyFailed
    val rows=if(!contactsUsable)emptyList() else if(showPrompt)(pinned+contacts.filter{it.starred}).distinctBy{it.contactId}.take(12) else contacts
    val shown=if(!historyUsable)emptyList() else if(showPrompt)days.take(2).map{it.copy(groups=it.groups.take(4))} else days
    val shownCalls=shown.map { day->day to day.groups.flatMap{group->group.entries.map{entry->group.key to entry}}
        .sortedByDescending{it.second.timestamp}.let{events->if(showPrompt)events.take(4) else events} }
    val visibleCallCount=shownCalls.sumOf{it.second.size}
    LazyColumn(Modifier.fillMaxSize().testTag("prism_search_results"),state=listState,
        contentPadding=PaddingValues(horizontal=PrismTokens.space16,vertical=PrismTokens.space8),
        verticalArrangement=Arrangement.spacedBy(PrismTokens.space4)) {
        item("facets") {
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(c.tr("Search","Поиск"),style=MaterialTheme.typography.headlineMedium.copy(fontWeight=FontWeight.SemiBold))
                val labels=listOf(c.tr("All","Все"),c.tr("Contacts","Контакты"),c.tr("Calls","Звонки"))
                if(tight){
                    // Wrap complete chips, not the label within a third of a
                    // narrow screen. Each selected state and target survives.
                    FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp),
                        verticalArrangement=Arrangement.spacedBy(6.dp)){
                        labels.forEachIndexed{index,label->PrismSearchFacet(label,index,facet==index,
                            Modifier.widthIn(min=76.dp),true){facet=index}}
                    }
                } else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    labels.forEachIndexed{index,label->PrismSearchFacet(label,index,facet==index,Modifier.weight(1f),false){facet=index}}
                }
            }
        }
        if(showPrompt && recentSearches.isNotEmpty() && onRecentSearch!=null){
            item("recent-search-label"){Row(verticalAlignment=Alignment.CenterVertically){Text(c.tr("Recent searches","Недавние запросы"),Modifier.weight(1f),style=MaterialTheme.typography.titleSmall);if(onClearRecent!=null)TextButton(onClearRecent){Text(c.tr("Clear","Очистить"))}}}
            items(recentSearches){query -> Surface(shape=MaterialTheme.shapes.medium,color=colors.surfaceContainerLow){Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){TextButton({onRecentSearch(query)},Modifier.weight(1f)){Glyph(PhoneGlyph.History,Modifier.size(18.dp));Spacer(Modifier.width(10.dp));Text(query,Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis)};if(onRemoveRecent!=null)GlyphButton(PhoneGlyph.Close,c.tr("Remove query","Убрать запрос"),{onRemoveRecent(query)})}}}
        }
        if(facet!=2){
            // The presentation layer independently rejects denied/failed/stale
            // provider data. A loading result is not an empty result or a count.
            item("contacts-label"){
                val label=if(showPrompt)c.tr("Favorites","Избранные") else c.tr("Contacts","Контакты")
                SectionLabel(label,Modifier.padding(top=10.dp,bottom=4.dp)){
                    if(contactsUsable) PrismSearchCount(rows.size,Modifier.testTag("prism_search_contact_count"))
                }
            }
            if(!contactsUsable || rows.isEmpty())item("contacts-status"){
                Column {
                    Text(when{
                        !canReadContacts->c.tr("Contacts permission not granted","Нет доступа к контактам")
                        contactsFailed->c.tr("Could not read contacts","Не удалось прочитать контакты")
                        !contactsReady->c.tr("Searching…","Идёт поиск…")
                        showPrompt->c.tr("Type a name or number","Введите имя или номер")
                        else->c.tr("No matching contacts","Совпадений в контактах нет")
                    },color=if(contactsFailed)colors.error else colors.onSurfaceVariant,style=MaterialTheme.typography.bodyMedium)
                    if(contactsFailed && onRetry!=null)TextButton(onRetry){Text(stringResource(R.string.ui_retry))}
                }
            }
            items(rows,key={"c-"+it.id}){row->
                Surface(onClick={onContact(row)},modifier=Modifier.fillMaxWidth().testTag("prism_search_contact_result"),shape=RoundedCornerShape(18.dp),color=colors.surfaceContainerLow,
                    border=BorderStroke(1.dp,colors.outlineVariant.copy(alpha=.62f))){
                    Column(Modifier.prismShell().padding(horizontal=10.dp,vertical=5.dp)){
                        Row(Modifier.heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)){
                            ContactAvatar(row.name,40,row.photoUri)
                            Column(Modifier.weight(1f)){
                                Text(row.name,maxLines=1,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.titleSmall.copy(fontWeight=FontWeight.SemiBold))
                                Text(row.number,style=MaterialTheme.typography.bodySmall,color=colors.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis)
                            }
                            if(onDialContact!=null || onDial!=null)Surface(shape=CircleShape,color=colors.primaryContainer){
                                GlyphButton(PhoneGlyph.Call,stringResource(R.string.ui_call),{
                                    if(onDialContact!=null)onDialContact(row) else onDial?.invoke(row.number)
                                })
                            }
                        }
                        HorizontalDivider(Modifier.padding(vertical=4.dp),thickness=.5.dp,color=colors.outlineVariant)
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
                            val source=when(row.accountType){"com.google"->"Google";null->c.tr("On device","На устройстве");else->c.tr("Account","Аккаунт")}
                            Text((if(row.starred)c.tr("Favorite","Избранное")+" · " else "")+source,modifier=Modifier.weight(1f),
                                style=MaterialTheme.typography.labelSmall,color=colors.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis)
                            Text(c.tr("Open contact","Открыть контакт"),style=MaterialTheme.typography.labelMedium,color=colors.primary)
                        }
                    }
                }
            }
        }
        if(facet!=1){
            item("calls-label"){
                SectionLabel(c.tr("Calls","Звонки"),Modifier.padding(top=10.dp,bottom=4.dp)){
                    if(historyUsable)PrismSearchCount(visibleCallCount,Modifier.testTag("prism_search_call_count"))
                }
            }
            if(!historyUsable || shown.isEmpty())item("calls-status"){
                Column {
                    Text(when{
                        !canReadHistory->c.tr("Call history permission not granted","Нет доступа к журналу")
                        historyFailed->c.tr("Could not read call history","Не удалось прочитать журнал")
                        !historyReady->c.tr("Searching…","Идёт поиск…")
                        else->c.tr("No matching calls","Совпадений в звонках нет")
                    },color=if(historyFailed)colors.error else colors.onSurfaceVariant,style=MaterialTheme.typography.bodyMedium)
                    if(historyFailed && onRetry!=null)TextButton(onRetry){Text(stringResource(R.string.ui_retry))}
                }
            }
            shownCalls.forEach{(day,events)->
                if(events.isNotEmpty())item("search-day-"+day.day){
                    Row(Modifier.fillMaxWidth().padding(top=5.dp,bottom=2.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        Text(prismSectionDayLabel(day.day,events.first().second.timestamp),style=MaterialTheme.typography.labelMedium,color=colors.onSurfaceVariant)
                        HorizontalDivider(Modifier.weight(1f),thickness=.5.dp,color=colors.outlineVariant)
                    }
                }
                items(events,key={"search-call-"+it.second.id}){(key,event)->
                    // Count and rows both represent individual real journal
                    // events. Tapping opens the exact event, never a different
                    // sibling in an aggregate used to render the main journal.
                    Surface(onClick={onHistory(HistoryGroup(key,listOf(event)))},modifier=Modifier.fillMaxWidth().testTag("prism_search_event_"+event.id),shape=RoundedCornerShape(16.dp),color=colors.surfaceContainerLow,
                        border=BorderStroke(1.dp,colors.outlineVariant.copy(alpha=.62f))){
                        Row(Modifier.heightIn(min=54.dp).padding(horizontal=8.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                            CallIcon(event.kind,event.video)
                            Column(Modifier.weight(1f)){
                                Text((if(contactsUsable)byNumber[key]?.name else null)?:event.cachedName?:event.formatted?:event.number?:stringResource(R.string.ui_hidden_caller),
                                    maxLines=if(tight)2 else 1,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.titleSmall)
                                Text(prismCompactDirection(c,event.kind)+" · "+(event.accountId?.let(accounts::get)?:c.tr("Unknown line","Линия неизвестна")),
                                    color=colors.onSurfaceVariant,style=MaterialTheme.typography.bodySmall,maxLines=if(tight)4 else 2,overflow=TextOverflow.Ellipsis)
                                if(tight)PrismSearchEventTime(event)
                            }
                            if(!tight)PrismSearchEventTime(event)
                            if(onDial!=null && event.number!=null)Surface(shape=CircleShape,color=colors.surfaceContainerHigh){
                                GlyphButton(PhoneGlyph.Call,stringResource(R.string.ui_call),{onDial(event.number)})
                            }
                        }
                    }
                }
            }
        }
        item("local-note"){Surface(shape=MaterialTheme.shapes.large,color=colors.surfaceContainerHigh,modifier=Modifier.fillMaxWidth().padding(top=12.dp)){
            Row(Modifier.prismShell().padding(16.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                Glyph(PhoneGlyph.Shield,Modifier.size(24.dp),colors.primary)
                Column {
                    val summaries=buildList{
                        if(facet!=2 && contactsUsable)add(c.tr("Contacts: ","Контакты: ")+rows.size)
                        if(facet!=1 && historyUsable)add(c.tr("Call entries: ","Записи журнала: ")+visibleCallCount)
                    }
                    Text(if(summaries.isNotEmpty())c.tr("Found on this phone","Найдено на телефоне") else c.tr("Local search","Локальный поиск"),style=MaterialTheme.typography.titleSmall)
                    if(summaries.isNotEmpty())Text(summaries.joinToString(" · "),style=MaterialTheme.typography.bodySmall,color=colors.onSurfaceVariant)
                    Text(c.tr("Search data is not sent.","Данные поиска не отправляются."),style=MaterialTheme.typography.bodySmall,color=colors.onSurfaceVariant)
                }
            }
        }}

    }
}

@Composable private fun PrismSearchCount(count:Int,modifier:Modifier=Modifier){
    val colors=MaterialTheme.colorScheme
    Box(Modifier.background(colors.primary.copy(alpha=.14f),CircleShape).padding(horizontal=10.dp,vertical=5.dp),
        contentAlignment=Alignment.Center){
        Text(count.toString(),modifier=modifier,style=MaterialTheme.typography.labelLarge,color=colors.onSurface)
    }
}

@Composable internal fun HistoryFacetsDialog(period:Int,selectedLine:String?,lineLabels:Map<String,String>,unknownSeen:Boolean,
    onApply:(Int,String?)->Unit,onClose:()->Unit){
    val c=LocalContext.current
    var days by remember {mutableIntStateOf(period)}; var line by remember {mutableStateOf(selectedLine)}
    AlertDialog(onDismissRequest=onClose,title={Text(c.tr("Call filters","Фильтры вызовов"))},text={
        Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)){
            Text(c.tr("Period","Период"),style=MaterialTheme.typography.titleSmall)
            listOf(0 to c.tr("All time","За всё время"),1 to c.tr("Today","Сегодня"),7 to c.tr("Last 7 days","Последние 7 дней"),30 to c.tr("Last 30 days","Последние 30 дней")).forEach{(id,label)->
                FacetChoice(label,days==id){days=id}
            }
            HorizontalDivider()
            Text(c.tr("Line in call history","Линия в журнале"),style=MaterialTheme.typography.titleSmall)
            FacetChoice(c.tr("All lines","Все линии"),line==null){line=null}
            lineLabels.forEach{(id,label)->FacetChoice(label,line==id){line=id}}
            if(unknownSeen) FacetChoice(c.tr("Unknown line","Неизвестная линия"),line==""){line=""}
        }
    },confirmButton={TextButton({onApply(days,line)}){Text(c.tr("Apply","Применить"))}},
        dismissButton={TextButton(onClose){Text(c.tr("Cancel","Отмена"))}})
}

@Composable private fun FacetChoice(label:String,chosen:Boolean,click:()->Unit) {
    Surface(onClick=click,modifier=Modifier.fillMaxWidth(),shape=MaterialTheme.shapes.small,
        color=if(chosen)MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow){
        Row(Modifier.heightIn(min=48.dp).padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
            RadioButton(selected=chosen,onClick=null);Text(label)
        }
    }
}

@Composable internal fun HistoryStatsDialog(stats:HistoryStats?,onKind:(CallKind)->Unit,onClose:()->Unit) {
    val c=LocalContext.current
    AlertDialog(onDismissRequest=onClose,title={Text(c.tr("Call statistics","Статистика вызовов"))},text={
        Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Text(c.tr("For the selected period and lines. Available history may be incomplete.","За выбранный период и по выбранным линиям. Доступный журнал может быть неполным."),style=MaterialTheme.typography.bodySmall)
            if(stats==null) CircularProgressIndicator(Modifier.size(28.dp)) else {
                Text(c.tr("Total","Всего")+": "+stats.count,style=MaterialTheme.typography.titleMedium)
                stats.countsByKind.forEach{(kind,qty)->TextButton({onKind(kind)},Modifier.fillMaxWidth()){
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text(stringResource(kind.title));Text(qty.toString())}
                }}
                HorizontalDivider()
                Text(c.tr("Connected calls with duration","Разговоров с известной длительностью")+": "+stats.positiveDurationCalls)
                Text(c.tr("Talk time","Время разговора")+": "+durationLabel(stats.totalConnectedSeconds))
                Text(c.tr("Average duration","Средняя длительность")+": "+(stats.averageConnectedSeconds?.let{durationLabel(it.toLong())} ?: "—"))
            }
        }
    },confirmButton={TextButton(onClose){Text(c.tr("Close","Закрыть"))}})
}

internal val LocalCallCalendar=compositionLocalOf {
    val z=java.time.ZoneId.systemDefault(); z to java.time.LocalDate.now(z)
}
@Composable internal fun rememberPhoneCalendar():Pair<java.time.ZoneId,java.time.LocalDate> {
    val c=LocalContext.current
    fun current():Pair<java.time.ZoneId,java.time.LocalDate>{val z=java.time.ZoneId.systemDefault();return z to java.time.LocalDate.now(z)}
    var now by remember(c){mutableStateOf(current())}
    DisposableEffect(c) {
        val receiver=object:android.content.BroadcastReceiver(){override fun onReceive(context:Context?,intent:android.content.Intent?){now=current()}}
        val filter=android.content.IntentFilter().apply{
            addAction(android.content.Intent.ACTION_DATE_CHANGED);addAction(android.content.Intent.ACTION_TIMEZONE_CHANGED)
            addAction(android.content.Intent.ACTION_TIME_CHANGED);addAction(android.content.Intent.ACTION_TIME_TICK)
        }
        val registered=runCatching{ContextCompat.registerReceiver(c,receiver,filter,ContextCompat.RECEIVER_NOT_EXPORTED);true}.getOrDefault(false)
        onDispose{if(registered)runCatching{c.unregisterReceiver(receiver)}}
    }
    return now
}

/** Local graphics blur is supported by Android 12+. No screen or wallpaper capture.
 * Keep fallback when RAM, power, visual accessibility or user setting requests it. */
@Composable internal fun rememberPrismBlurEnabled():Boolean {
    val c=LocalContext.current
    val p=remember(c){MediaPreferences(c)}
    val pm=remember(c){c.getSystemService(PowerManager::class.java)}
    val am=remember(c){c.getSystemService(AccessibilityManager::class.java)}
    val lowRam=remember(c){c.getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice!=false}
    var mode by remember(p){mutableStateOf(p.glassMode)}
    var saver by remember(pm){mutableStateOf(pm?.isPowerSaveMode!=false)}
    var accessible by remember(am){mutableStateOf(am?.isTouchExplorationEnabled==true)}
    DisposableEffect(p,pm,am){
        val listener=android.content.SharedPreferences.OnSharedPreferenceChangeListener{_,k->if(k=="glass_mode" || k==null)mode=p.glassMode}
        val access=AccessibilityManager.TouchExplorationStateChangeListener{accessible=it}
        val receiver=object:android.content.BroadcastReceiver(){override fun onReceive(context:Context?,intent:android.content.Intent?){saver=pm?.isPowerSaveMode!=false}}
        p.prefs.registerOnSharedPreferenceChangeListener(listener)
        val registered=runCatching{ContextCompat.registerReceiver(c,receiver,android.content.IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),ContextCompat.RECEIVER_NOT_EXPORTED);true}.getOrDefault(false)
        am?.addTouchExplorationStateChangeListener(access)
        onDispose{p.prefs.unregisterOnSharedPreferenceChangeListener(listener);if(registered)runCatching{c.unregisterReceiver(receiver)};am?.removeTouchExplorationStateChangeListener(access)}
    }
    return android.os.Build.VERSION.SDK_INT>=31 && mode=="auto" && !saver && !lowRam && !accessible && android.animation.ValueAnimator.areAnimatorsEnabled()
}
