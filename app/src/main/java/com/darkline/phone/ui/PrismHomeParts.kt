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

/** Only highlights the clipped shell. No wallpaper read, screen sampling, shader or blur passes. */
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
            val sheen=Brush.linearGradient(listOf(tint.copy(alpha=.10f),Color.Transparent,Color.Transparent,tint.copy(alpha=.04f)))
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
    contactsReady:Boolean=true,historyReady:Boolean=true,canReadContacts:Boolean=true,canReadHistory:Boolean=true) {
    val colors=MaterialTheme.colorScheme
    if(showPrompt) { Box(Modifier.fillMaxSize().padding(24.dp),contentAlignment=Alignment.Center) {
        Text(c.tr("Enter a name or a number to search this phone.","Введите имя или номер для поиска на этом телефоне."),color=colors.onSurfaceVariant)
    };return }
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(horizontal=16.dp,vertical=6.dp),verticalArrangement=Arrangement.spacedBy(2.dp)) {
        item("contacts-label"){SectionLabel(c.tr("Contacts","Контакты"),Modifier.padding(vertical=8.dp))}
        if(!contactsReady || !canReadContacts || contacts.isEmpty())item("contacts-status"){Text(
            when{!canReadContacts->c.tr("Contacts unavailable","Контакты недоступны");!contactsReady->c.tr("Searching…","Идёт поиск…");else->c.tr("No matching contacts","Совпадений в контактах нет")},
            color=colors.onSurfaceVariant,style=MaterialTheme.typography.bodySmall)}
        items(contacts,key={"c-"+it.id}){row->
            Surface(onClick={onContact(row)},modifier=Modifier.fillMaxWidth(),shape=MaterialTheme.shapes.small,color=colors.surfaceContainerLow){
                Row(Modifier.heightIn(min=54.dp).padding(horizontal=12.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                    Glyph(PhoneGlyph.Person,Modifier.size(22.dp),colors.onSurfaceVariant)
                    Column(Modifier.weight(1f)){Text(row.name,maxLines=1,overflow=TextOverflow.Ellipsis);Text(row.number,style=MaterialTheme.typography.labelMedium,color=colors.onSurfaceVariant)}
                }
            }
        }
        item("calls-label"){SectionLabel(c.tr("Calls","Звонки"),Modifier.padding(vertical=8.dp))}
        if(!historyReady || !canReadHistory || days.isEmpty())item("calls-status"){Text(
            when{!canReadHistory->c.tr("Call history unavailable","Журнал недоступен");!historyReady->c.tr("Searching…","Идёт поиск…");else->c.tr("No matching calls","Совпадений в звонках нет")},
            color=colors.onSurfaceVariant,style=MaterialTheme.typography.bodySmall)}
        days.forEach{d->items(d.groups,key={"g-"+d.day+":"+it.key}){group->
            val last=group.latest
            Surface(onClick={onHistory(group)},modifier=Modifier.fillMaxWidth(),shape=MaterialTheme.shapes.small,color=colors.surfaceContainerLow){
                Row(Modifier.heightIn(min=54.dp).padding(horizontal=12.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                    CallIcon(last.kind,last.video)
                    Column(Modifier.weight(1f)){
                        Text(byNumber[group.key]?.name?:last.cachedName?:last.formatted?:last.number?:stringResource(R.string.ui_hidden_caller),maxLines=1,overflow=TextOverflow.Ellipsis)
                        Text(eventDate(last.timestamp)+" · "+timeLabel(last.timestamp)+" · "+stringResource(last.kind.title),
                            color=colors.onSurfaceVariant,style=MaterialTheme.typography.labelMedium)
                    }
                }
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
