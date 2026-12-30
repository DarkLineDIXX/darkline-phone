// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.darkline.phone.R
import com.darkline.phone.integrations.CallProvider
import com.darkline.phone.integrations.ProviderCallKind
import com.darkline.phone.telecom.DialAccount
import com.darkline.phone.telecom.tr

private val digitOrder = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "*", "0", "#")
private val latin = listOf("", "ABC", "DEF", "GHI", "JKL", "MNO", "PQRS", "TUV", "WXYZ")
private val cyrillic = listOf("", "АБВГ", "ДЕЖЗ", "ИЙКЛ", "МНОП", "РСТУ", "ФХЦЧ", "ШЩЪЫ", "ЬЭЮЯ")

/**
 * All content-dependent regions have fixed outer geometry. Suggestions may scroll internally;
 * choosing a match or resolving provider availability cannot remeasure the number, grid or SIMs.
 * Small, enlarged-font or landscape windows use a fixed auxiliary row with two explicit dialogs.
 */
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
    providerKinds: Map<CallProvider, ProviderCallKind> = emptyMap(),
    onClose: (() -> Unit)? = null,
    expanded: Boolean = false,
    onResize: ((Boolean) -> Unit)? = null,
) {
    val c = LocalContext.current
    val valid = dialString(number) != null
    val ru = LocalConfiguration.current.locales[0]?.language == "ru"
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    var auxiliary by remember { mutableStateOf<String?>(null) }
    val chooseSuggestion: (ContactNumber) -> Unit = { row -> auxiliary = null; onSuggested(row) }
    val chooseProvider: (CallProvider) -> Unit = { provider ->
        auxiliary = null
        if (valid && providerKinds[provider].isDialAction()) onProvider(provider)
    }
    Column(modifier.testTag("dialpad_surface")) {
        if (onClose != null || onResize != null) {
            DialPadHeader(onClose, expanded, onResize)
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val landscape = maxWidth > maxHeight && maxWidth >= 440.dp
            val gap = if (scale > 1.3f || maxHeight < 520.dp) 4.dp else 6.dp
            val side = if (landscape || maxWidth < 360.dp) 8.dp else 16.dp
            val actionHeight = if (scale >= 1.5f) 60.dp else 58.dp
            val numberHeight = if (scale >= 1.5f) 58.dp else 56.dp
            val expandedNumberHeight = numberHeight + 48.dp
            val fullSuggestions = 84.dp
            val fullProviders = 58.dp
            val minGrid = (if (scale > 1.3f) 62.dp else 52.dp) * 4 + gap * 3
            val fullHeightNeeded = fullSuggestions + fullProviders + expandedNumberHeight + actionHeight + minGrid + gap * 4 + 12.dp
            val compact = landscape || maxWidth < 350.dp || maxHeight < fullHeightNeeded || scale > 1.3f
            if (landscape) {
                val gridHeight = ((maxHeight - 8.dp - gap * 3) / 4).coerceIn(48.dp, 70.dp)
                Row(Modifier.fillMaxSize().padding(horizontal = side, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(gap)) {
                        DialPadAuxiliary(suggestions.size, valid,
                            onMatches = { auxiliary = "matches" }, onProviders = { auxiliary = "providers" })
                        Spacer(Modifier.weight(1f))
                        DialPadNumber(number, valid, numberHeight, true, onErase, onClear, onPaste, onCopyNumber, onContact,
                            onAlphabet = { auxiliary = "alphabet" })
                        DialPadLines(accounts, lineLabel, valid, actionHeight, onDial)
                    }
                    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                        DialPadGrid(number, ru, gridHeight, gap, onKey, onDigitHold)
                    }
                }
            } else {
                val auxiliaryHeight = if (compact) 48.dp else fullSuggestions + fullProviders + gap
                val currentNumberHeight = if (compact) numberHeight else expandedNumberHeight
                val availableGrid = maxHeight - auxiliaryHeight - currentNumberHeight - actionHeight - gap * 3 - 12.dp
                val gridHeight = ((availableGrid - gap * 3) / 4).coerceIn(48.dp, 70.dp)
                Column(Modifier.fillMaxSize().padding(horizontal = side, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(gap)) {
                    if (compact) {
                        DialPadAuxiliary(suggestions.size, valid,
                            onMatches = { auxiliary = "matches" }, onProviders = { auxiliary = "providers" })
                    } else {
                        DialPadSuggestions(number, suggestions, region, fullSuggestions, chooseSuggestion)
                        DialPadProviders(valid, providerKinds, fullProviders, chooseProvider) { auxiliary = "providers" }
                    }
                    DialPadNumber(number, valid, numberHeight, compact, onErase, onClear, onPaste, onCopyNumber, onContact,
                        onAlphabet = { auxiliary = "alphabet" })
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        DialPadGrid(number, ru, gridHeight, gap, onKey, onDigitHold)
                    }
                    DialPadLines(accounts, lineLabel, valid, actionHeight, onDial)
                }
            }
        }
    }
    when (auxiliary) {
        "matches" -> AlertDialog(onDismissRequest = { auxiliary = null },
            title = { Text(c.tr("Contact matches", "Совпадения контактов")) },
            text = { DialPadSuggestions(number, suggestions, region, 200.dp, chooseSuggestion) },
            confirmButton = { TextButton(onClick = { auxiliary = null }) { Text(c.tr("Close", "Закрыть")) } })
        "providers" -> AlertDialog(onDismissRequest = { auxiliary = null },
            title = { Text(c.tr("Through an app", "Через приложение")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    dialProviders().forEach { (provider, label) ->
                        val kind = providerKinds[provider]
                        val actionable = valid && kind.isDialAction()
                        Surface(onClick = { chooseProvider(provider) }, enabled = actionable,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("dialpad_provider_$provider"),
                            shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                Text(label, style = MaterialTheme.typography.titleMedium)
                                Text(providerStatus(provider, valid, kind), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { auxiliary = null }) { Text(c.tr("Close", "Закрыть")) } })
        "alphabet" -> AlertDialog(onDismissRequest = { auxiliary = null },
            title = { Text(c.tr("Keypad letters", "Буквы клавиатуры")) },
            text = {
                LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    items((2..9).toList()) { digit ->
                        Text("$digit   ${latin[digit - 1]}   ·   ${cyrillic[digit - 1]}",
                            Modifier.fillMaxWidth().padding(vertical = 6.dp))
                    }
                }
            },
            confirmButton = { TextButton(onClick = { auxiliary = null }) { Text(c.tr("Close", "Закрыть")) } })
    }
}

@Composable
private fun DialPadHeader(onClose: (() -> Unit)?, expanded: Boolean, onResize: ((Boolean) -> Unit)?) {
    val c = LocalContext.current
    val latestResize by rememberUpdatedState(onResize)
    val latestExpanded by rememberUpdatedState(expanded)
    val distance = with(LocalDensity.current) { 24.dp.toPx() }
    Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("dialpad_header")) {
        Text(c.tr("Dial number", "Набор номера"), Modifier.align(Alignment.CenterStart).padding(start = 16.dp, end = 64.dp, top = 12.dp),
            style = if (LocalDensity.current.fontScale >= 1.5f) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (onResize != null) {
            val resizeLabel = c.tr("Dialpad size", "Размер клавиатуры")
            val actionLabel = c.tr("Change size", "Изменить размер")
            Box(Modifier.align(Alignment.TopCenter).size(width = 72.dp, height = 48.dp)
                .pointerInput(distance) {
                    var dy = 0f
                    detectVerticalDragGestures(onDragStart = { dy = 0f }, onDragEnd = {
                        if (dy < -distance) latestResize?.invoke(true)
                        else if (dy > distance) latestResize?.invoke(false)
                    }, onVerticalDrag = { change, delta -> change.consume(); dy += delta })
                }.semantics {
                    contentDescription = resizeLabel
                    onClick(label = actionLabel) { latestResize?.invoke(!latestExpanded); true }
                }, contentAlignment = Alignment.TopCenter) {
                Box(Modifier.padding(top = 6.dp).width(38.dp).height(4.dp).clip(CircleShape).background(MaterialTheme.colorScheme.outline))
            }
        }
        onClose?.let {
            GlyphButton(PhoneGlyph.Close, c.tr("Close dialpad", "Свернуть клавиатуру"), it,
                Modifier.align(Alignment.CenterEnd).padding(end = 6.dp).testTag("dialpad_close"))
        }
    }
}

@Composable
private fun DialPadAuxiliary(count: Int, valid: Boolean, onMatches: () -> Unit, onProviders: () -> Unit) {
    val c = LocalContext.current
    val largeFont = LocalDensity.current.fontScale >= 1.5f
    Row(Modifier.fillMaxWidth().height(48.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Surface(onClick = onMatches, modifier = Modifier.weight(1f).fillMaxHeight().testTag("dialpad_matches_action"),
            shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Box(contentAlignment = Alignment.Center) {
                Text((if (largeFont) c.tr("Contacts", "Контакты") else c.tr("Matches", "Совпадения")) + " · $count", Modifier.padding(horizontal = 4.dp),
                    style = if (largeFont) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 1)
            }
        }
        Surface(onClick = onProviders, modifier = Modifier.weight(1f).fillMaxHeight().testTag("dialpad_provider_menu"),
            shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Box(contentAlignment = Alignment.Center) {
                Text(if (largeFont) c.tr("Apps", "Приложения") else c.tr("Through an app", "Через приложение"), Modifier.padding(horizontal = 4.dp),
                    style = if (largeFont) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 1,
                    color = if (valid) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun DialPadSuggestions(number: String, suggestions: List<ContactNumber>, region: String?, height: Dp,
                               onSuggested: (ContactNumber) -> Unit) {
    val c = LocalContext.current
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth().height(height).testTag("dialpad_suggestions"),
        shape = RoundedCornerShape(16.dp), color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.outlineVariant)) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 5.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(c.tr("CONTACT MATCHES", "СОВПАДЕНИЯ КОНТАКТОВ"), Modifier.weight(1f),
                    style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, maxLines = 1)
                Text(suggestions.size.toString(), style = MaterialTheme.typography.labelMedium, color = colors.primary,
                    modifier = Modifier.testTag("dialpad_match_count"))
            }
            if (suggestions.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Glyph(PhoneGlyph.Search, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                        Text(if (number.isBlank()) c.tr("Enter digits to match contacts", "Введите цифры для поиска") else c.tr("No matching contacts", "Нет совпадений"),
                            style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
                    }
                }
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    items(suggestions, key = { it.id }) { row ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.Button) { onSuggested(row) }.padding(horizontal = 6.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ContactAvatar(row.name, 30, row.photoUri)
                            Column(Modifier.weight(1f)) {
                                Text(row.name, style = MaterialTheme.typography.labelLarge, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                                Text(displayNumber(row.number, region), style = MaterialTheme.typography.labelSmall,
                                    color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Glyph(PhoneGlyph.Chevron, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

private fun ProviderCallKind?.isDialAction() = this == ProviderCallKind.NativeCall || this == ProviderCallKind.OpenChat
@Composable private fun dialProviders() = listOf(CallProvider.Telegram to stringResource(R.string.ui_telegram),
    CallProvider.WhatsApp to stringResource(R.string.ui_whatsapp), CallProvider.Meet to stringResource(R.string.ui11_meet))
@Composable private fun providerStatus(provider: CallProvider, valid: Boolean, kind: ProviderCallKind?): String {
    val c = LocalContext.current
    return if (!valid) c.tr("No contact", "Нет контакта") else when (kind) {
        ProviderCallKind.NativeCall -> if (provider == CallProvider.Meet) c.tr("Video", "Видео") else c.tr("Call", "Вызов")
        ProviderCallKind.OpenChat -> c.tr("Chat", "Чат")
        null -> c.tr("Checking…", "Проверка…")
        ProviderCallKind.OpenApp, ProviderCallKind.Unavailable -> c.tr("Unavailable", "Недоступно")
    }
}
@Composable
private fun DialPadProviders(valid: Boolean, kinds: Map<CallProvider, ProviderCallKind>, height: Dp,
                             onProvider: (CallProvider) -> Unit, onShowMenu: () -> Unit) {
    val c = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val labels = dialProviders()
    val statusVariants = listOf(c.tr("No contact", "Нет контакта"), c.tr("Checking…", "Проверка…"),
        c.tr("Unavailable", "Недоступно"), c.tr("Call", "Вызов"), c.tr("Chat", "Чат"), c.tr("Video", "Видео"))
    val measure = rememberTextMeasurer()
    val density = LocalDensity.current
    val titleStyle = MaterialTheme.typography.labelMedium
    val statusStyle = MaterialTheme.typography.labelSmall
    BoxWithConstraints(Modifier.fillMaxWidth().height(height).testTag("dialpad_providers")) {
        // Measure the longest possible status, not the current asynchronous result.
        val cellWidth = with(density) { ((maxWidth - 8.dp) / 3 - 8.dp).roundToPx().coerceAtLeast(1) }
        val fits = labels.all { !measure.measure(AnnotatedString(it.second), titleStyle, softWrap = false, maxLines = 1,
            constraints = Constraints(maxWidth = cellWidth)).hasVisualOverflow } &&
            statusVariants.all { !measure.measure(AnnotatedString(it), statusStyle, softWrap = false, maxLines = 1,
                constraints = Constraints(maxWidth = cellWidth)).hasVisualOverflow }
        if (fits) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                labels.forEach { (provider, label) ->
                    val kind = kinds[provider]
                    val actionable = valid && kind.isDialAction()
                    Surface(onClick = { if (actionable) onProvider(provider) }, enabled = actionable,
                        modifier = Modifier.weight(1f).fillMaxHeight().testTag("dialpad_provider_$provider"),
                        shape = RoundedCornerShape(14.dp), color = colors.surfaceContainerHigh,
                        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .75f))) {
                        Column(Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                            Text(label, style = titleStyle, maxLines = 1,
                                color = if (actionable) colors.onSurface else colors.onSurfaceVariant)
                            Text(providerStatus(provider, valid, kind), style = statusStyle, maxLines = 1,
                                color = if (actionable) colors.primary else colors.onSurfaceVariant)
                        }
                    }
                }
            }
        } else {
            Surface(onClick = onShowMenu, modifier = Modifier.fillMaxSize().testTag("dialpad_provider_menu"),
                shape = RoundedCornerShape(14.dp), color = colors.surfaceContainerHigh) {
                Box(contentAlignment = Alignment.Center) { Text(c.tr("Through an app", "Через приложение")) }
            }
        }
    }
}

@Composable
private fun DialPadNumber(number: String, valid: Boolean, height: Dp, compact: Boolean,
                          onErase: () -> Unit, onClear: () -> Unit, onPaste: () -> Unit,
                          onCopyNumber: () -> Unit, onContact: () -> Unit, onAlphabet: () -> Unit) {
    val c = LocalContext.current
    val colors = MaterialTheme.colorScheme
    var more by remember { mutableStateOf(false) }
    var review by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        if (!compact) {
            Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(c.tr("NUMBER", "НОМЕР"), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                TextButton(onClick = onClear, enabled = number.isNotEmpty(), contentPadding = PaddingValues(0.dp)) {
                    Text(c.tr("Clear", "Очистить"), style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        Surface(Modifier.fillMaxWidth().height(height).testTag("dialpad_number_bar"), shape = RoundedCornerShape(18.dp),
            color = colors.surfaceContainerLow, border = BorderStroke(1.dp, colors.outlineVariant)) {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.align(Alignment.CenterStart)) {
                    GlyphButton(PhoneGlyph.More, c.tr("More dialpad actions", "Другие действия набора"), { more = true })
                    DropdownMenu(more, { more = false }) {
                        DropdownMenuItem(text = { Text(c.tr("Paste number", "Вставить номер")) }, onClick = { more = false; onPaste() })
                        if (number.isNotEmpty()) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.ui_copy_number)) }, onClick = { more = false; onCopyNumber() })
                            DropdownMenuItem(text = { Text(stringResource(R.string.ui_clear_number)) }, onClick = { more = false; onClear() })
                        }
                        if (valid) DropdownMenuItem(text = { Text(stringResource(R.string.ui_add_contact)) }, onClick = { more = false; onContact() })
                        DropdownMenuItem(text = { Text(c.tr("Keypad letters", "Буквы клавиатуры")) }, onClick = { more = false; onAlphabet() })
                    }
                }
                // Equal side reservations keep the text centered even if the delete action is disabled.
                BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 48.dp), contentAlignment = Alignment.Center) {
                    val content = number.ifBlank { stringResource(R.string.ui_number_hint) }
                    val measure = rememberTextMeasurer()
                    val density = LocalDensity.current
                    val width = with(density) { maxWidth.roundToPx().coerceAtLeast(1) }
                    val heightPx = with(density) { maxHeight.roundToPx().coerceAtLeast(1) }
                    val base = MaterialTheme.typography.titleLarge
                    val preferred = if (compact) 24 else 30
                    val candidates = listOf(preferred, 24, 20, 16, 14, 12).distinct().map {
                        base.copy(fontSize = it.sp, lineHeight = (it + 4).sp, fontWeight = FontWeight.Medium)
                    }
                    val fit = candidates.firstOrNull { style ->
                        !measure.measure(AnnotatedString(content), style, softWrap = false, maxLines = 1,
                            constraints = Constraints(maxWidth = width, maxHeight = heightPx)).hasVisualOverflow
                    }
                    val display = Modifier.fillMaxWidth().testTag("dialpad_number")
                        .then(if (number.isNotEmpty()) Modifier.clickable(role = Role.Button) { review = true } else Modifier)
                    Text(if (number.isBlank() && fit == null) c.tr("Number", "Номер") else content, style = fit ?: candidates.last(), maxLines = 1,
                        overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                        color = if (number.isBlank()) colors.onSurfaceVariant else colors.onSurface,
                        modifier = if (number.isBlank() && fit == null) display.semantics { contentDescription = content } else display)
                }
                val eraseLabel = stringResource(R.string.ui_delete_digit)
                val clearLabel = stringResource(R.string.ui_clear_number)
                Box(Modifier.align(Alignment.CenterEnd).size(48.dp).clip(CircleShape), contentAlignment = Alignment.Center) {
                    Glyph(PhoneGlyph.Delete, Modifier.size(24.dp).clearAndSetSemantics {},
                        tint = colors.onSurface.copy(alpha = if (number.isNotEmpty()) 1f else .32f))
                    if (number.isNotEmpty()) AndroidView(factory = { NativeDialerActionControl(it) },
                        modifier = Modifier.matchParentSize(), update = {
                            it.bind(eraseLabel, true, colors.onSurface.copy(alpha = .16f).toArgb(), clearLabel, onClear, onErase)
                        })
                }
            }
        }
    }
    if (review && number.isNotEmpty()) {
        AlertDialog(onDismissRequest = { review = false },
            title = { Text(c.tr("Number", "Номер")) },
            text = { Text(number, style = MaterialTheme.typography.titleLarge) },
            confirmButton = { TextButton(onClick = { review = false }) { Text(c.tr("Close", "Закрыть")) } })
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DialPadGrid(number: String, ru: Boolean, height: Dp, gap: Dp,
                        onKey: (String) -> Unit, onDigitHold: (String) -> Unit) {
    val c = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val measure = rememberTextMeasurer()
    val keyShape = RoundedCornerShape(18.dp)
    BoxWithConstraints(Modifier.widthIn(max = 420.dp).fillMaxWidth().testTag("dialpad_grid")) {
        val keyWidth = (maxWidth - 12.dp) / 3
        val pixelWidth = with(density) { (keyWidth - 8.dp).roundToPx().coerceAtLeast(1) }
        val pixelHeight = with(density) { height.roundToPx().coerceAtLeast(1) }
        // Pick a typographic variant only from window geometry, never from the selected number/result.
        // On very constrained layouts, keep the current locale's full alphabet visible, with the
        // alternate full mapping available in the explicit letters dialog and accessibility label.
        val sizes = listOf(30 to 11, 26 to 11, 24 to 11, 20 to 11, 18 to 11, 16 to 10, 14 to 10, 12 to 9, 11 to 8)
        val baseDigit = MaterialTheme.typography.headlineSmall
        val baseLetters = MaterialTheme.typography.labelSmall
        fun digitStyle(size: Int) = baseDigit.copy(fontSize = size.sp, lineHeight = (size + if (size >= 24) 6 else 2).sp,
            fontWeight = FontWeight.Normal, letterSpacing = 0.sp)
        fun lettersStyle(size: Int) = baseLetters.copy(fontSize = size.sp, lineHeight = (size + if (size >= 11) 3 else 1).sp,
            fontWeight = FontWeight.Medium, letterSpacing = 0.sp)
        fun fullLetters(index: Int) = if (ru) latin[index] + " · " + cyrillic[index] else latin[index]
        fun localLetters(index: Int) = if (ru) cyrillic[index] else latin[index]
        fun measureText(value: String, style: TextStyle) =
            measure.measure(AnnotatedString(value), style, softWrap = false, maxLines = 1, constraints = Constraints(maxWidth = pixelWidth))
        fun pick(full: Boolean) = sizes.firstOrNull { (d, l) ->
            val digitLayout = measureText("8", digitStyle(d))
            val subLayouts = (1..8).map { measureText(if (full) fullLetters(it) else localLetters(it), lettersStyle(l)) }
            !digitLayout.hasVisualOverflow && subLayouts.none { it.hasVisualOverflow } &&
                digitLayout.size.height + subLayouts.maxOf { it.size.height } <= pixelHeight
        }
        val full = pick(true)
        val chosen = full ?: pick(false) ?: sizes.last()
        val ds = digitStyle(chosen.first)
        val ls = lettersStyle(chosen.second)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
            digitOrder.chunked(3).forEach { trio ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    trio.forEach { digit ->
                        val idx = digit.toIntOrNull()?.takeIf { it in 1..9 }?.minus(1)
                        val sub = when {
                            digit == "0" -> "+"
                            idx == null || idx == 0 -> ""
                            full != null -> fullLetters(idx)
                            else -> localLetters(idx)
                        }
                        val spoken = when {
                            idx != null && idx > 0 -> "$digit, ${latin[idx]}, ${cyrillic[idx]}"
                            digit == "0" -> "0, +"
                            else -> digit
                        }
                        val holdLabel = when {
                            digit == "0" && number.isEmpty() -> stringResource(R.string.ui_insert_plus)
                            digit in "23456789" -> stringResource(R.string.ui_speed_slot, digit)
                            else -> null
                        }
                        Surface(Modifier.weight(1f).height(height).clip(keyShape).testTag("dialpad_digit_$digit")
                            .combinedClickable(role = Role.Button, onClick = { onKey(digit) },
                                onLongClick = if (holdLabel != null) ({ onDigitHold(digit) }) else null,
                                onLongClickLabel = holdLabel).semantics { contentDescription = spoken },
                            shape = keyShape, color = colors.surfaceContainerHigh,
                            border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .8f))) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                                modifier = Modifier.background(Brush.verticalGradient(listOf(colors.surfaceContainerHighest, colors.surfaceContainerHigh)))) {
                                Text(digit, style = ds, maxLines = 1)
                                Text(sub.ifBlank { " " }, style = ls, color = colors.onSurfaceVariant, maxLines = 1,
                                    modifier = Modifier.testTag("dialpad_letters_$digit"))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DialPadLines(accounts: List<DialAccount>, lineLabel: (DialAccount) -> String, valid: Boolean,
                         height: Dp, onDial: (DialAccount?) -> Unit) {
    val c = LocalContext.current
    val basic = accounts.take(2)
    val callLabel = stringResource(R.string.ui_call)
    Row(Modifier.widthIn(max = 460.dp).fillMaxWidth().height(height).testTag("dialpad_lines"),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (basic.isNotEmpty()) {
            basic.forEachIndexed { index, account ->
                val labels = lineLabel(account)
                val prefix = account.slot?.let { "SIM $it" } ?: c.tr("Line", "Линия") + " " + ('A' + index)
                val secondary = labels.removePrefix(prefix).trim(' ', '·').takeUnless { it.isBlank() || it == prefix }
                    ?: account.carrierLabel?.takeIf { it != prefix }
                PinnedCallAction(prefix, secondary, "$callLabel • $prefix${secondary?.let { " · $it" }.orEmpty()}",
                    valid, height, "dialpad_sim_$index") { onDial(account) }
            }
        } else {
            PinnedCallAction(callLabel, null, callLabel, valid, height, "dialpad_sim_0") { onDial(null) }
        }
        if (accounts.size > 2) PinnedSimChooser(valid) { onDial(null) }
    }
}

@Composable
private fun RowScope.PinnedCallAction(label: String, secondary: String?, accessibleLabel: String,
                                     enabled: Boolean, height: Dp, tag: String, onCall: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val largeFont = LocalDensity.current.fontScale >= 1.5f
    val shape = RoundedCornerShape(16.dp)
    val background = if (enabled) colors.primary else colors.surfaceContainerHigh
    val foreground = if (enabled) colors.onPrimary else colors.onSurfaceVariant
    Box(Modifier.weight(1f).height(height).clip(shape).testTag(tag)
        .background(Brush.verticalGradient(listOf(background, if (enabled) colors.primary.copy(alpha = .86f) else background)))
        .border(1.dp, colors.outlineVariant, shape), contentAlignment = Alignment.Center) {
        Row(Modifier.fillMaxSize().clearAndSetSemantics {}.padding(horizontal = 6.dp),
            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Glyph(PhoneGlyph.Call, Modifier.size(20.dp), tint = foreground)
            Spacer(Modifier.width(5.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(label, color = foreground, maxLines = 1, style = if (largeFont) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold)
                secondary?.takeUnless { largeFont }?.let { Text(it, color = foreground, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall) }
            }
        }
        AndroidView(factory = { NativeDialerActionControl(it) }, modifier = Modifier.matchParentSize(),
            update = { it.bind(accessibleLabel, enabled, foreground.copy(alpha = .16f).toArgb(), onCall) })
    }
}

@Composable
private fun PinnedSimChooser(enabled: Boolean, onChoose: () -> Unit) {
    val label = stringResource(R.string.ui_choose_sim)
    val colors = MaterialTheme.colorScheme
    val tint = colors.onSurfaceVariant
    Box(Modifier.size(48.dp).clip(CircleShape), contentAlignment = Alignment.Center) {
        Glyph(PhoneGlyph.More, Modifier.size(24.dp).clearAndSetSemantics {}, tint = tint)
        AndroidView(factory = { NativeDialerActionControl(it) }, modifier = Modifier.matchParentSize(),
            update = { it.bind(label, enabled, tint.copy(alpha = .16f).toArgb(), onChoose) })
    }
}

// A real disabled View has no click action, including if Android briefly
// retains an older accessibility node. The app's dial callback separately
// revalidates the current number before ever invoking Telecom.
internal class NativeDialerActionControl(context: Context) : View(context) {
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

