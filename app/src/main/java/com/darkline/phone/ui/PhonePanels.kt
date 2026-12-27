// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.darkline.phone.R
import com.darkline.phone.telecom.DialAccount
import java.util.Locale

@Composable
internal fun HistoryPane(
    groups: List<HistoryGroup>,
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
    onPermission: () -> Unit,
    onAlerts: () -> Unit,
    onAppSettings: () -> Unit,
    onOpen: (HistoryGroup) -> Unit,
    onDial: (String) -> Unit,
    onRetry: () -> Unit,
) {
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
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!isDialer) item {
            PermissionCard(R.string.ui_dialer_role_title, R.string.ui_dialer_role_body, R.string.ui_dialer_role_action, onDefault)
        } else if (!canRead) item {
            PermissionCard(R.string.ui_permission_title, R.string.ui_permission_body, R.string.ui_permission_call_log, onPermission, onAppSettings)
        }
        if (isDialer && alertGate != NotificationGate.None) item {
            val full = alertGate == NotificationGate.FullScreen
            PermissionCard(
                if (full) R.string.ui_fullscreen_title else R.string.ui_notifications_title,
                if (full) R.string.ui_fullscreen_body else R.string.ui_notifications_body,
                R.string.ui_alerts_action,
                onAlerts,
                if (full) null else onAppSettings,
            )
        }
        if (canRead) {
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(options) { (kind, label) ->
                        FilterChip(selected = filter == kind, onClick = { onFilter(kind) }, label = { Text(stringResource(label)) })
                    }
                }
            }
            item {
                SectionLabel(stringResource(R.string.ui_status_history), Modifier.padding(start = 4.dp, top = 6.dp, bottom = 1.dp))
            }
        }
        when {
            loading -> item { LoadingIndicator() }
            failed -> item { StateContent(PhoneGlyph.History, R.string.ui_history_error, button = R.string.ui_retry, onClick = onRetry) }
            canRead && groups.isEmpty() -> item {
                StateContent(
                    if (filtered) PhoneGlyph.Search else PhoneGlyph.History,
                    if (filtered) R.string.ui_no_results else R.string.ui_history_empty,
                    if (filtered) R.string.ui_no_results_note else R.string.ui_history_empty_note,
                )
            }
            else -> items(groups, key = { it.key }) { group ->
                val event = group.latest
                val number = event.number
                val display = event.formatted ?: number?.let { displayNumber(it, region) }
                val localLabel = localLabels[group.key]
                val label = contacts[group.key]?.name ?: localLabel ?: event.cachedName ?: display ?: stringResource(R.string.ui_hidden_caller)
                val matchingDate = stringResource(R.string.ui_label_time, eventDate(event.timestamp), timeLabel(event.timestamp))
                var metadata = stringResource(event.kind.title) + " • " + matchingDate
                event.accountId?.let(accounts::get)?.let { metadata += " • $it" }
                if (group.entries.size > 1) metadata += " • " + stringResource(R.string.ui_count_calls, group.entries.size)
                if (localLabel != null && contacts[group.key] == null) metadata += " • " + stringResource(R.string.ui_local_label)

                Surface(
                    onClick = { onOpen(group) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(21.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Row(Modifier.padding(start = 12.dp, end = 6.dp, top = 9.dp, bottom = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                        CallIcon(event.kind, event.video)
                        Column(Modifier.weight(1f).padding(horizontal = 11.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                            Text(metadata, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (number != null) {
                            GlyphButton(PhoneGlyph.Call, stringResource(R.string.ui_call), { onDial(number) })
                        } else Glyph(PhoneGlyph.Chevron, Modifier.padding(end = 10.dp).size(20.dp))
                    }
                }
            }
        }
    }
}

@Composable
internal fun ContactsPane(
    rows: List<ContactNumber>,
    search: String,
    allowed: Boolean,
    loading: Boolean,
    failed: Boolean,
    onContact: (ContactNumber) -> Unit,
    onDial: (String) -> Unit,
    onAdd: () -> Unit,
    onPermission: () -> Unit,
    onAppSettings: () -> Unit,
    onRetry: () -> Unit,
) {
    val grouped = remember(rows) { rows.distinctBy { it.contactId } }
    val favorites = remember(grouped, search) { if (search.isBlank()) grouped.filter { it.starred } else emptyList() }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!allowed) item { PermissionCard(R.string.ui_permission_title, R.string.ui_permission_body, R.string.ui_permission_contacts, onPermission, onAppSettings) }
        else {
            item {
                SectionLabel(stringResource(R.string.ui_status_contacts), Modifier.padding(start = 4.dp)) {
                    TextButton(onClick = onAdd) { Glyph(PhoneGlyph.Add, Modifier.size(18.dp)); Spacer(Modifier.width(5.dp)); Text(stringResource(R.string.ui_contact_add)) }
                }
            }
            when {
                loading -> item { LoadingIndicator() }
                failed -> item { StateContent(PhoneGlyph.Person, R.string.ui_contact_error, button = R.string.ui_retry, onClick = onRetry) }
                grouped.isEmpty() -> item {
                    StateContent(
                        if (search.isBlank()) PhoneGlyph.Person else PhoneGlyph.Search,
                        if (search.isBlank()) R.string.ui_contact_empty else R.string.ui_no_results,
                        if (search.isBlank()) R.string.ui_contact_empty_note else R.string.ui_no_results_note,
                    )
                }
                else -> {
                    if (favorites.isNotEmpty()) item {
                        SectionLabel(stringResource(R.string.ui_contact_favorites), Modifier.padding(start = 4.dp, bottom = 6.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(favorites, key = { it.contactId }) { row ->
                                FilledTonalButton({ onContact(row) }, modifier = Modifier.widthIn(max = 200.dp)) {
                                    Text(row.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                    items(grouped, key = { it.contactId }) { row ->
                        ContactRow(row, onOpen = { onContact(row) }, onDial = { onDial(row.suggestedDialString() ?: row.number) })
                    }
                }
            }
        }
    }
}

@Composable
private fun ContactRow(contact: ContactNumber, onOpen: () -> Unit, onDial: () -> Unit) {
    Surface(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(Modifier.padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            ContactAvatar(contact.name, 42)
            Column(Modifier.weight(1f).padding(horizontal = 11.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(contact.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(contact.number, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            GlyphButton(PhoneGlyph.Call, stringResource(R.string.ui_call), onDial)
        }
    }
}

@Composable
private fun ContactAvatar(name: String, diameter: Int) {
    val letters = name.split(Regex("\\s+")).filter { it.firstOrNull()?.isLetter() == true }
        .take(2).mapNotNull { it.firstOrNull()?.uppercase() }.joinToString("")
    Box(
        Modifier.size(diameter.dp).background(MaterialTheme.colorScheme.tertiaryContainer, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (letters.isBlank()) Glyph(PhoneGlyph.Person, tint = MaterialTheme.colorScheme.onTertiaryContainer)
        else Text(letters, style = if (diameter > 50) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onTertiaryContainer, fontWeight = FontWeight.SemiBold)
    }
}

@OptIn(ExperimentalFoundationApi::class)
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
    onSuggested: (ContactNumber) -> Unit,
    onDial: (DialAccount?, Boolean) -> Unit,
    onChat: (Boolean) -> Unit,
    onContact: () -> Unit,
    onSip: () -> Unit,
) {
    val valid = dialString(number) != null
    val basic = accounts.take(2)
    val video = accounts.filter { it.supportsVideo }
    val ru = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]?.language == "ru"
    val letters = if (ru) listOf("", "АБВГ", "ДЕЖЗ", "ИЙКЛ", "МНОП", "РСТУ", "ФХЦЧ", "ШЩЪЫ", "ЬЭЮЯ")
    else listOf("", "ABC", "DEF", "GHI", "JKL", "MNO", "PQRS", "TUV", "WXYZ")
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Keep conventional keypad dimensions on larger screens; at phone-sized
        // viewports use a compact density but retain >=48dp touch targets.
        val compact = maxHeight < 540.dp || maxWidth < 400.dp
        val sidePadding = if (compact) 12.dp else 18.dp
        val spacing = if (compact) 5.dp else 8.dp
        val keyHeight = if (compact) 52.dp else 65.dp
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                contentPadding = PaddingValues(horizontal = sidePadding, vertical = spacing),
                verticalArrangement = Arrangement.spacedBy(spacing),
            ) {
                item {
                    Surface(
                        Modifier.widthIn(max = 500.dp).fillMaxWidth(),
                        shape = RoundedCornerShape(26.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Column(Modifier.padding(start = if (compact) 10.dp else 14.dp, end = 6.dp,
                            top = if (compact) 4.dp else 14.dp, bottom = if (compact) 4.dp else 8.dp)) {
                            if (!compact) SectionLabel(stringResource(R.string.ui_status_keypad)) {
                                TextButton(onClick = onPaste) { Text(stringResource(R.string.ui_paste_number)) }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(
                                    number.ifBlank { stringResource(R.string.ui_number_hint) },
                                    Modifier.weight(1f),
                                    style = when {
                                        number.length > 18 -> MaterialTheme.typography.titleMedium
                                        compact -> MaterialTheme.typography.titleLarge
                                        else -> MaterialTheme.typography.headlineMedium
                                    },
                                    color = if (number.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 2,
                                )
                                if (compact) GlyphButton(PhoneGlyph.Paste, stringResource(R.string.ui_paste_number), onPaste)
                                val eraseLabel = stringResource(R.string.ui_delete_digit)
                                val clearLabel = stringResource(R.string.ui_clear_number)
                                if (number.isNotEmpty()) Box(
                                    Modifier.size(48.dp).clip(CircleShape).combinedClickable(
                                        onClick = onErase, onLongClick = onClear, role = Role.Button, onLongClickLabel = clearLabel,
                                    ).semantics { contentDescription = eraseLabel },
                                    contentAlignment = Alignment.Center,
                                ) { Glyph(PhoneGlyph.Delete) }
                            }
                        }
                    }
                }
                if (suggestions.isNotEmpty()) item {
                    LazyRow(Modifier.widthIn(max = 500.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        items(suggestions, key = { it.id }) { c ->
                            val target = c.suggestedDialString() ?: return@items
                            val insertLabel = stringResource(R.string.ui_suggestion_insert)
                            Surface(
                                modifier = Modifier.widthIn(min = 140.dp, max = 210.dp).heightIn(min = if (compact) 48.dp else 56.dp)
                                    .clip(RoundedCornerShape(18.dp)).combinedClickable(
                                        role = Role.Button, onClickLabel = insertLabel, onClick = { onSuggested(c) },
                                    ),
                                shape = RoundedCornerShape(18.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                            ) {
                                Column(Modifier.padding(horizontal = 13.dp, vertical = if (compact) 5.dp else 8.dp), verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 4.dp)) {
                                    Text(c.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(displayNumber(target, region), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
                item {
                    Column(Modifier.widthIn(max = 408.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(spacing)) {
                        val all = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "*", "0", "#")
                        all.chunked(3).forEach { trio ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                for (digit in trio) {
                                    val sub = if (digit == "0") "+" else digit.toIntOrNull()?.takeIf { it in 1..9 }?.let { letters[it - 1] }.orEmpty()
                                    val holdLabel = when {
                                        digit == "0" && number.isEmpty() -> stringResource(R.string.ui_insert_plus)
                                        digit in "23456789" -> stringResource(R.string.ui_speed_slot, digit)
                                        else -> null
                                    }
                                    Surface(
                                        Modifier.weight(1f).heightIn(min = keyHeight).clip(RoundedCornerShape(22.dp))
                                            .combinedClickable(
                                                role = Role.Button,
                                                onClick = { onKey(digit) },
                                                onLongClick = if (holdLabel != null) { { onDigitHold(digit) } } else null,
                                                onLongClickLabel = holdLabel,
                                            ),
                                        shape = RoundedCornerShape(22.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainer,
                                    ) {
                                        Column(Modifier.padding(vertical = if (compact) 3.dp else 6.dp), horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.Center) {
                                            Text(digit, style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Medium)
                                            if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                item {
                    LazyRow(Modifier.widthIn(max = 500.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        if (video.isNotEmpty()) item {
                            AssistChip(
                                onClick = { onDial(video.singleOrNull(), true) }, enabled = valid,
                                label = { Text(stringResource(R.string.ui_video_call)) },
                                leadingIcon = { Glyph(PhoneGlyph.Video, Modifier.size(16.dp)) },
                            )
                        }
                        item { AssistChip(onClick = { onChat(false) }, enabled = valid, label = { Text(stringResource(R.string.ui_telegram)) }) }
                        item { AssistChip(onClick = { onChat(true) }, enabled = valid, label = { Text(stringResource(R.string.ui_whatsapp)) }) }
                        item { AssistChip(onClick = onSip, label = { Text("SIP") }) }
                        item {
                            AssistChip(
                                onClick = onContact, enabled = valid,
                                label = { Text(stringResource(R.string.ui_add_contact)) },
                                leadingIcon = { Glyph(PhoneGlyph.Add, Modifier.size(16.dp)) },
                            )
                        }
                    }
                }
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface,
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
                                PinnedCallAction(label, "$callLabel • $label", valid) { onDial(account, false) }
                            }
                        } else {
                            PinnedCallAction(callLabel, callLabel, valid) { onDial(basic.singleOrNull(), false) }
                        }
                        if (accounts.size > 2) {
                            PinnedSimChooser(valid) { onDial(null, false) }
                        }
                    }
                }
            }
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
    onCall: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val background = if (enabled) colors.primary else colors.onSurface.copy(alpha = 0.12f)
    val foreground = if (enabled) colors.onPrimary else colors.onSurface.copy(alpha = 0.38f)
    Box(
        modifier = Modifier.weight(1f).heightIn(min = 52.dp).clip(CircleShape)
            .background(background),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                .clearAndSetSemantics { }
                .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glyph(PhoneGlyph.Call, Modifier.size(20.dp), tint = foreground)
            Spacer(Modifier.width(5.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, color = foreground,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        // The native view is the single actionable accessibility target.
        // Its real enabled state and click listener change with dial validity.
        val ripple = foreground.copy(alpha = 0.16f).toArgb()
        AndroidView(
            factory = { context -> PinnedCallControl(context) },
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
            factory = { context -> PinnedCallControl(context) },
            modifier = Modifier.matchParentSize(),
            update = { view -> view.bind(label, enabled, tint.copy(alpha = 0.16f).toArgb(), onChoose) },
        )
    }
}

// A real disabled View has no click action, including if Android briefly
// retains an older accessibility node. The app's dial callback separately
// revalidates the current number before ever invoking Telecom.
private class PinnedCallControl(context: Context) : View(context) {
    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        isEnabled = false
        val mask = GradientDrawable().apply {
            setColor(android.graphics.Color.WHITE)
            cornerRadius = 10000f
        }
        background = RippleDrawable(ColorStateList.valueOf(android.graphics.Color.TRANSPARENT), null, mask)
    }

    fun bind(label: String, available: Boolean, rippleColor: Int, onCall: () -> Unit) {
        val changed = contentDescription?.toString() != label ||
            isEnabled != available || isClickable != available
        contentDescription = label
        // Disable before replacing the listener, so all input routes fail closed.
        isEnabled = available
        if (available) setOnClickListener { if (isEnabled && isClickable) onCall() }
        else setOnClickListener(null)
        isClickable = available
        isFocusable = available
        (background as RippleDrawable).setColor(ColorStateList.valueOf(rippleColor))
        if (changed && isAttachedToWindow) sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.Button"

    override fun performClick(): Boolean =
        if (isEnabled && isClickable) super.performClick() else false

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isEnabled = isEnabled
        info.isClickable = isEnabled && isClickable
        if (!info.isClickable) info.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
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
    onChat: (String, Boolean) -> Unit,
    quickBlock: QuickBlock?,
    label: String?,
    onBlock: (QuickBlock) -> Unit,
) {
    val recent = group.latest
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
                NumberActions(raw, onDial, onCopy, onChat)
                TextButton(onClick = { onContact(raw) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ui_add_contact)) }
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
    onChat: (String, Boolean) -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            DetailHeader(contact.name, null)
            TextButton(onContact, Modifier.fillMaxWidth()) { Text(stringResource(R.string.ui_contact_view)) }
        }
        item { SectionLabel(stringResource(R.string.ui_contact_numbers), Modifier.padding(start = 4.dp)) }
        items(related.ifEmpty { listOf(contact) }.distinctBy { it.normalized ?: it.number }, key = { it.id }) { row ->
            Surface(shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Text(row.number, style = MaterialTheme.typography.titleMedium)
                    NumberActions(row.suggestedDialString() ?: row.number, onDial, onCopy, onChat)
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

@Composable
private fun NumberActions(raw: String, onDial: (String) -> Unit, onCopy: (String) -> Unit, onChat: (String, Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { onDial(raw) }, modifier = Modifier.weight(1f)) {
            Glyph(PhoneGlyph.Call, Modifier.size(18.dp))
            Spacer(Modifier.width(7.dp))
            Text(stringResource(R.string.ui_call))
        }
        GlyphButton(PhoneGlyph.Copy, stringResource(R.string.ui_copy_number), { onCopy(raw) })
    }
    LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item { AssistChip({ onChat(raw, false) }, { Text(stringResource(R.string.ui_telegram)) }) }
        item { AssistChip({ onChat(raw, true) }, { Text(stringResource(R.string.ui_whatsapp)) }) }
    }
}

@Composable
internal fun SettingsHub(onPhone: () -> Unit, onScreening: () -> Unit, onSip: () -> Unit, onSpeed: () -> Unit, onSource: () -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { PreferencesRow(PhoneGlyph.Tune, R.string.ui_preferences, R.string.ui_preferences_note, onPhone) }
        item { PreferencesRow(PhoneGlyph.Shield, R.string.ui_screening, R.string.ui_screening_note, onScreening) }
        item { PreferencesRow(PhoneGlyph.Link, R.string.ui_sip, R.string.ui_sip_note, onSip) }
        item { PreferencesRow(PhoneGlyph.Keypad, R.string.ui_speed_setup, R.string.ui_speed_details, onSpeed) }
        item { PreferencesRow(PhoneGlyph.Link, R.string.ui_app_source, null, onSource) }
    }
}

@Composable
private fun PreferencesRow(glyph: PhoneGlyph, title: Int, subtitle: Int?, onClick: () -> Unit) {
    Surface(onClick, Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        ListItem(
            headlineContent = { Text(stringResource(title)) },
            supportingContent = subtitle?.let { id -> { Text(stringResource(id)) } },
            leadingContent = { Glyph(glyph, tint = MaterialTheme.colorScheme.primary) },
            trailingContent = { Glyph(PhoneGlyph.Chevron, Modifier.size(20.dp)) },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        )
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
