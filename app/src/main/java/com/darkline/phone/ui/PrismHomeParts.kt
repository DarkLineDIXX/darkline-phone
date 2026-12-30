// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.content.Context
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.background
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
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
        val tint=MaterialTheme.colorScheme.primary
        drawWithCache {
            val sheen=Brush.verticalGradient(0f to Color.White.copy(alpha=.26f),.10f to tint.copy(alpha=.14f),.35f to Color.Transparent,.75f to Color.Transparent,1f to Color.White.copy(alpha=.09f))
            onDrawWithContent { drawRect(sheen);drawContent() }
        }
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

@Composable internal fun PrismSearchResults(c:Context,contacts:List<ContactNumber>,days:List<HistoryDay>,
    byNumber:Map<String,ContactNumber>,onContact:(ContactNumber)->Unit,onHistory:(HistoryGroup)->Unit,showPrompt:Boolean,
    contactsReady:Boolean=true,historyReady:Boolean=true,canReadContacts:Boolean=true,canReadHistory:Boolean=true,
    onDial:((String)->Unit)?=null,pinned:List<ContactNumber> = emptyList(),recentSearches:List<String> = emptyList(),onRecentSearch:((String)->Unit)?=null,onRemoveRecent:((String)->Unit)?=null,onClearRecent:(()->Unit)?=null,
    contactsFailed:Boolean=false,historyFailed:Boolean=false,query:String="",onRetry:(()->Unit)?=null) {
    val colors=MaterialTheme.colorScheme
    var facet by rememberSaveable { mutableIntStateOf(0) }
    val listState=rememberLazyListState()
    var lastQuery by remember { mutableStateOf(query) }
    LaunchedEffect(query) {
        if(lastQuery!=query){lastQuery=query;listState.scrollToItem(0)}
    }
    val contactsUsable=canReadContacts && contactsReady && !contactsFailed
    val historyUsable=canReadHistory && historyReady && !historyFailed
    LazyColumn(Modifier.fillMaxSize().testTag("prism_search_results"),state=listState,
        contentPadding=PaddingValues(horizontal=PrismTokens.space16,vertical=PrismTokens.space8),
        verticalArrangement=Arrangement.spacedBy(PrismTokens.space4)) {
        item("facets") {
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(c.tr("Search","Поиск"),style=MaterialTheme.typography.headlineMedium)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                    listOf(c.tr("All","Все"),c.tr("Contacts","Контакты"),c.tr("Calls","Звонки")).forEachIndexed{index,label->
                        FilterChip(selected=facet==index,onClick={facet=index},label={Text(label,maxLines=2)},
                            modifier=Modifier.weight(1f).heightIn(min=48.dp).testTag("prism_search_facet_$index"))
                    }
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
            val rows=if(!contactsUsable)emptyList() else if(showPrompt)(pinned+contacts.filter{it.starred}).distinctBy{it.contactId}.take(12) else contacts
            item("contacts-label"){
                val label=if(showPrompt)c.tr("Favorites","Избранные") else c.tr("Contacts","Контакты")
                SectionLabel(label,Modifier.padding(top=10.dp,bottom=4.dp)){
                    if(contactsUsable) Text(rows.size.toString(),Modifier.testTag("prism_search_contact_count"),
                        style=MaterialTheme.typography.labelLarge,color=colors.onSurfaceVariant)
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
                Surface(onClick={onContact(row)},modifier=Modifier.fillMaxWidth(),shape=MaterialTheme.shapes.medium,color=colors.surfaceContainerLow){
                    Row(Modifier.heightIn(min=54.dp).padding(horizontal=10.dp,vertical=2.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                        ContactAvatar(row.name,40,row.photoUri)
                        Column(Modifier.weight(1f)){Text(row.name,maxLines=1,overflow=TextOverflow.Ellipsis);Text(row.number,style=MaterialTheme.typography.labelMedium,color=colors.onSurfaceVariant)}
                        if(onDial!=null)GlyphButton(PhoneGlyph.Call,stringResource(R.string.ui_call),{onDial(row.number)})
                    }
                }
            }
        }
        if(facet!=1){
            val shown=if(!historyUsable)emptyList() else if(showPrompt)days.take(2).map{it.copy(groups=it.groups.take(4))} else days
            item("calls-label"){
                SectionLabel(c.tr("Calls","Звонки"),Modifier.padding(top=10.dp,bottom=4.dp)){
                    if(historyUsable)Text(shown.sumOf{day->day.groups.sumOf{it.entries.size}}.toString(),
                        Modifier.testTag("prism_search_call_count"),style=MaterialTheme.typography.labelLarge,color=colors.onSurfaceVariant)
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
            shown.forEach{d->items(d.groups,key={"g-"+d.day+":"+it.key+":"+(it.latest.kind==CallKind.Blocked)}){group->
                val last=group.latest
                Surface(onClick={onHistory(group)},modifier=Modifier.fillMaxWidth(),shape=MaterialTheme.shapes.medium,color=colors.surfaceContainerLow){
                    Row(Modifier.heightIn(min=54.dp).padding(horizontal=10.dp,vertical=2.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                        CallIcon(last.kind,last.video)
                        Column(Modifier.weight(1f)){
                            Text((if(contactsUsable)byNumber[group.key]?.name else null)?:last.cachedName?:last.formatted?:last.number?:stringResource(R.string.ui_hidden_caller),maxLines=2,overflow=TextOverflow.Ellipsis)
                            Text(eventDate(last.timestamp)+" · "+timeLabel(last.timestamp)+" · "+stringResource(last.kind.title),
                                color=colors.onSurfaceVariant,style=MaterialTheme.typography.labelMedium,maxLines=1,overflow=TextOverflow.Ellipsis)
                        }
                        if(onDial!=null && last.number!=null)GlyphButton(PhoneGlyph.Call,stringResource(R.string.ui_call),{onDial(last.number)})
                    }
                }
            }}
        }
        item("local-note"){Surface(shape=MaterialTheme.shapes.large,color=colors.surfaceContainerHigh,modifier=Modifier.fillMaxWidth().padding(top=12.dp)){
            Row(Modifier.prismShell().padding(16.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                Glyph(PhoneGlyph.Shield,Modifier.size(24.dp),colors.primary)
                Column {Text(c.tr("Local search","Локальный поиск"),style=MaterialTheme.typography.titleSmall);Text(c.tr("Search runs on this phone; no search data is sent.","Поиск выполняется на телефоне. Данные поиска не отправляются."),style=MaterialTheme.typography.bodySmall,color=colors.onSurfaceVariant)}
            }
        }}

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
