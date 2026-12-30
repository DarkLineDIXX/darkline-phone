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
import androidx.compose.runtime.SideEffect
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
import androidx.compose.ui.semantics.hideFromAccessibility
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
    coveredByDialpad: Boolean = false,
    onDialContact: ((ContactNumber) -> Unit)? = null,
    listState: androidx.compose.foundation.lazy.LazyListState = rememberLazyListState(),
    onBrowseReady: ((Boolean)->Unit)? = null,
) {
    val c = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0] ?: Locale.ROOT
    val localName=remember(c){if(android.os.Build.VERSION.SDK_INT>=30)runCatching{android.provider.ContactsContract.RawContacts.getLocalAccountName(c)}.getOrNull()else null}
    val localType=remember(c){if(android.os.Build.VERSION.SDK_INT>=30)runCatching{android.provider.ContactsContract.RawContacts.getLocalAccountType(c)}.getOrNull()else null}
    fun matches(row:ContactNumber,filter:String?)=matchesDirectoryAccount(row,filter,localName,localType)
    val visibleRows = remember(rows, accountFilter) { rows.filter { matches(it, accountFilter) } }
    val sourceRows = remember(allRows, accountFilter) {
        val ids = allRows.filter { matches(it, accountFilter) }.mapTo(hashSetOf()) { it.contactId }
        // Compare complete aggregates for duplicate detection, never a subset of their numbers.
        if (accountFilter == null) allRows else allRows.filter { it.contactId in ids }
    }
    val directory by key(sourceRows, visibleRows, region, locale, hideDuplicates, search, favoritesOnly, ascending) {
        produceState<PrismDirectory?>(null) {
            value = withContext(Dispatchers.Default) { prismContactDirectory(sourceRows, visibleRows, region, locale,
                hideDuplicates, search.isNotBlank(), favoritesOnly, ascending) }
        }
    }
    val data = directory
    val ready = allowed && !loading && !failed && data != null
    SideEffect{onBrowseReady?.invoke(ready)}
    val entries = data?.sections.orEmpty()
    val fav = data?.favorites.orEmpty()
    val pinnedHere = if (search.isBlank() && ready) pinned.filter { matches(it, accountFilter) } else emptyList()
    val choices = remember(allRows) { allRows.filterNot{matches(it,LOCAL_DIRECTORY_ACCOUNT)}.mapNotNull { it.accountName }.distinct().sorted() }
    val hasLocal = remember(allRows) { allRows.any { matches(it,LOCAL_DIRECTORY_ACCOUNT) } }
    val scope = rememberCoroutineScope()
    val state = listState
    // Loading, revoked permission and errors are separate non-sensitive
    // list states. Measuring a three-row placeholder against the real hoisted
    // state clamps its anchor to zero before identical provider data returns.
    val unavailableState=rememberLazyListState()
    val displayedState=if(ready)state else unavailableState
    var jumpJob by remember { mutableStateOf<Job?>(null) }
    var menu by remember { mutableStateOf(false) }
    var duplicates by rememberSaveable { mutableStateOf(false) }
    fun call(row: ContactNumber) { if (onDialContact != null) onDialContact(row) else onDial(row.suggestedDialString() ?: row.number) }
    val hasRail = ready && search.isBlank() && entries.isNotEmpty()
    val showRail = hasRail // retain exactly the same alphabet rail geometry under a keypad
    val beforeLetters = (if(search.isBlank()) 2 else 1) + (if(pinnedHere.isNotEmpty()) 1 else 0) +
        (if(fav.isNotEmpty()) 1 else 0) + 1 // alphabetical heading precedes section letters
    val targets = remember(entries, beforeLetters) {
        var i = beforeLetters
        entries.map { (letter, group) -> (letter to i).also { i += 1 + group.size } }
    }
    BoxWithConstraints(Modifier.fillMaxSize().testTag("contact_directory")) {
        val density = LocalDensity.current
        val railSpace = if (hasRail) 50.dp else 0.dp
        val railTop by remember(state, beforeLetters, density) {
            androidx.compose.runtime.derivedStateOf {
                val info = state.layoutInfo
                if (state.firstVisibleItemIndex >= beforeLetters) 0.dp
                else info.visibleItemsInfo.firstOrNull { it.index == beforeLetters }?.let { with(density) { it.offset.coerceAtLeast(0).toDp() } }
            }
        }
        key(ready){LazyColumn(state = displayedState, modifier = Modifier.fillMaxSize().testTag("prism_contacts_list")
            .prismBrowseMetrics(state.takeIf{ready}),
            contentPadding = PaddingValues(start=16.dp,end=16.dp,top=4.dp,bottom=bottomInset),
            verticalArrangement = Arrangement.spacedBy(3.dp)) {
            if (search.isBlank()) {
                item(key="accounts") {
                    if(allowed)Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                        Box(Modifier.weight(1f)) {
                            OutlinedButton(onClick={menu=true},modifier=Modifier.heightIn(min=48.dp),shape=RoundedCornerShape(24.dp)) {
                                Glyph(PhoneGlyph.Person,Modifier.size(18.dp));Spacer(Modifier.width(6.dp))
                                Text(when(accountFilter){null->c.tr("All accounts","Все аккаунты"); LOCAL_DIRECTORY_ACCOUNT->c.tr("On device","На устройстве");else->accountFilter},
                                    Modifier.weight(1f, fill=false),maxLines=1,overflow=TextOverflow.Ellipsis)
                                Spacer(Modifier.width(6.dp));Text("⌄")
                            }
                            DropdownMenu(menu,{menu=false}) {
                                DropdownMenuItem(text={Text(c.tr("All accounts","Все аккаунты"))},onClick={menu=false;onAccountFilter(null)})
                                if(hasLocal)DropdownMenuItem(text={Text(c.tr("On device","На устройстве"))},onClick={menu=false;onAccountFilter(LOCAL_DIRECTORY_ACCOUNT)})
                                choices.forEach { account -> DropdownMenuItem(text={Text(account)},onClick={menu=false;onAccountFilter(account)}) }
                            }
                        }
                        if(ready)Text(stringResource(R.string.ui11_contact_count,requireNotNull(data).count),
                            style=MaterialTheme.typography.labelMedium,color=cs.onSurfaceVariant)
                    }
                }
                item(key="directory-tools") {
                    val hasDups = ready && (data?.duplicateCount ?: 0)>0
                    val card: @Composable (Modifier)->Unit = { mod -> DirectoryTile(mod,PhoneGlyph.Person,stringResource(R.string.business_card_title),
                        if(nfcReady)c.tr("NFC ready · QR","NFC готов · QR") else c.tr("Edit · QR","Изменить · QR"),onBusinessCard) }
                    val dup: @Composable (Modifier)->Unit = { mod -> DirectoryTile(mod,PhoneGlyph.Copy,
                        stringResource(R.string.ui11_duplicates_title,data?.duplicateCount?:0),
                        if(hideDuplicates)c.tr("Hidden · Show","Скрыты · Показать") else c.tr("Hide without deleting","Скрыть без удаления"),{duplicates=true}) }
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        if(hasDups && maxWidth.value / LocalDensity.current.fontScale < 280f) {
                            Column(verticalArrangement=Arrangement.spacedBy(4.dp)){card(Modifier.fillMaxWidth());dup(Modifier.fillMaxWidth())}
                        } else Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){card(Modifier.weight(1f));if(hasDups)dup(Modifier.weight(1f))}
                    }
                }
            } else item(key="search-count") { if(ready)Text(stringResource(R.string.ui11_contact_count,requireNotNull(data).count),style=MaterialTheme.typography.labelMedium) }
            when {
                !allowed -> item { PermissionCard(R.string.ui_permission_title,R.string.ui_permission_body,R.string.ui_permission_contacts,onPermission,onAppSettings) }
                failed -> item { StateContent(PhoneGlyph.Person,R.string.ui_contact_error,button=R.string.ui_retry,onClick=onRetry) }
                !ready -> item { LoadingIndicator() }
                else -> {
                    if(pinnedHere.isNotEmpty())item(key="pinned") {
                        Column{SectionLabel(c.tr("Pinned in DarkLine","Закреплено в DarkLine"))
                            LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) { items(pinnedHere,key={it.id}){row ->
                                Column(Modifier.width(108.dp),horizontalAlignment=Alignment.CenterHorizontally){
                                    DirectoryFavorite(row){onContact(row)}
                                    GlyphButton(PhoneGlyph.Call,stringResource(R.string.ui_call),{call(row)})
                                }
                            } }
                        }
                    }
                    if(requireNotNull(data).count==0)item{StateContent(if(search.isBlank())PhoneGlyph.Person else PhoneGlyph.Search,
                        if(search.isBlank())R.string.ui_contact_empty else R.string.ui_no_results,
                        if(search.isBlank())R.string.ui_contact_empty_note else R.string.ui_no_results_note)}
                    if(fav.isNotEmpty())item(key="favorites"){Column {
                        SectionLabel(stringResource(R.string.ui_contact_favorites),Modifier.padding(top=7.dp))
                        LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) { items(fav,key={it.contactId}){ row -> DirectoryFavorite(row){onContact(row)} } }
                    }}
                    if(entries.isNotEmpty())item(key="alphabet-label") { SectionLabel(c.tr("Alphabetical","По алфавиту"),Modifier.padding(top=6.dp)) }
                    entries.forEach { (letter, contacts) ->
                        item(key="section-$letter") { Row(Modifier.fillMaxWidth().padding(end=railSpace),verticalAlignment=Alignment.CenterVertically,
                            horizontalArrangement=Arrangement.spacedBy(8.dp)){ Text(letter,style=MaterialTheme.typography.labelMedium,color=cs.primary)
                            HorizontalDivider(Modifier.weight(1f),color=cs.outlineVariant) } }
                        items(contacts,key={"contact-"+it.contactId}){ row -> Box(Modifier.padding(end=railSpace)) {
                            ContactRow(row,{onContact(row)},{call(row)},RoundedCornerShape(15.dp)) } }
                    }
                }
            }
        }}
        val top = railTop
        if(showRail && top!=null && maxHeight-top-bottomInset>=48.dp) {
            Box(Modifier.align(Alignment.TopEnd).padding(top=top,end=8.dp,bottom=bottomInset).fillMaxHeight()) {
                ContactIndexRail(targets,enabled=!coveredByDialpad) { i -> jumpJob?.cancel();jumpJob=scope.launch{if(!coveredByDialpad && i in 0 until state.layoutInfo.totalItemsCount)state.scrollToItem(i)} }
            }
        }
    }
    if(duplicates && ready)AlertDialog(onDismissRequest={duplicates=false},
        title={Text(stringResource(R.string.ui11_duplicates_title,data?.duplicateCount?:0))},text={Text(stringResource(R.string.ui11_duplicates_note))},
        confirmButton={TextButton({setHideDuplicates(!hideDuplicates);duplicates=false}){Text(stringResource(if(hideDuplicates)R.string.ui11_show_duplicates else R.string.ui11_hide_duplicates))}},
        dismissButton={TextButton({duplicates=false}){Text(c.tr("Close","Закрыть"))}})
}

@Composable private fun DirectoryTile(mod:Modifier,icon:PhoneGlyph,title:String,detail:String,onClick:()->Unit) {
    val cs=MaterialTheme.colorScheme
    Surface(onClick=onClick,modifier=mod.heightIn(min=54.dp),shape=RoundedCornerShape(18.dp),color=cs.surfaceContainerHigh,
        border=BorderStroke(1.dp,cs.outlineVariant)) {
        Row(Modifier.prismShell().padding(horizontal=9.dp,vertical=7.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
            Glyph(icon,Modifier.size(18.dp),cs.primary)
            Column(Modifier.weight(1f)){Text(title,style=MaterialTheme.typography.labelLarge,maxLines=2,overflow=TextOverflow.Ellipsis)
                Text(detail,style=MaterialTheme.typography.labelSmall,color=cs.onSurfaceVariant,maxLines=2,overflow=TextOverflow.Ellipsis)}
        }
    }
}

@Composable private fun DirectoryFavorite(row:ContactNumber,onOpen:()->Unit) {
    val cs=MaterialTheme.colorScheme
    Surface(onClick=onOpen,shape=RoundedCornerShape(20.dp),modifier=Modifier.width(118.dp).heightIn(min=50.dp),
        color=cs.secondaryContainer,contentColor=cs.onSecondaryContainer) {
        Row(Modifier.padding(horizontal=7.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
            ContactAvatar(row.name,32,row.photoUri)
            Text(row.name,Modifier.weight(1f),style=MaterialTheme.typography.labelMedium,maxLines=2,overflow=TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ContactIndexRail(targets: List<Pair<String, Int>>, enabled:Boolean=true, onJump: (Int) -> Unit) {
    BoxWithConstraints(Modifier.width(48.dp).fillMaxHeight().padding(vertical = 8.dp)
        .then(if(!enabled)Modifier.clearAndSetSemantics{hideFromAccessibility()}else Modifier), contentAlignment = Alignment.TopCenter) {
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
                            update = { view ->
                                view.bind(jumpLabel,enabled,ripple){if(enabled)onJump(target)}
                                view.importantForAccessibility=if(enabled)View.IMPORTANT_FOR_ACCESSIBILITY_YES else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                            },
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
                            if(enabled){selected = index;targets.getOrNull(index)?.let { onJump(it.second) }}
                        }
                        view.isEnabled=enabled
                        view.importantForAccessibility=if(enabled)View.IMPORTANT_FOR_ACCESSIBILITY_YES else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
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
            ContactAvatar(contact.name, 36,contact.photoUri)
            Column(Modifier.weight(1f).padding(start = 10.dp, end = 3.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(contact.name, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium, letterSpacing = (-0.15).sp),
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(contact.number, style = MaterialTheme.typography.bodySmall.copy(letterSpacing = 0.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Box(Modifier.size(48.dp),contentAlignment=Alignment.Center){
                Box(Modifier.size(36.dp).background(MaterialTheme.colorScheme.secondaryContainer,CircleShape))
                GlyphButton(PhoneGlyph.Call, stringResource(R.string.ui_call)+": "+contact.name, onDial)
            }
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
                        var meta = stringResource(R.string.ui_label_time, eventDate(event.timestamp), exactTimeLabel(event.timestamp))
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
