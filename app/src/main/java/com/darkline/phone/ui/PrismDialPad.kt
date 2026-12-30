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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.compositeOver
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


// Dialpad cells share the material family whether the sheet is eligible for
// local optics or must use the opaque fallback. They are
// deliberately opaque (no nested capture, blur, or extra layer animation).
// Only the shared policy permits a restrained specular sheen.
private fun Modifier.dialMaterial(base: Color, tint: Color, bright: Boolean,
                                  cornerDp: Float, sheen: Float, selected: Boolean = false): Modifier =
    prismMaterialFace(base, tint, optical = false, cornerDp = cornerDp,
        bright = bright, selected = selected)
        .then(if (sheen > 0f) Modifier.prismMaterialSheen(tint, bright, strength = sheen) else Modifier)

/** Conservative contrast over both gradient ends and the strongest combined
 * highlight. Use the theme's preferred text whenever it reaches 4.5:1. */
internal fun dialMaterialForeground(preferred: Color, base: Color, tint: Color,
                                    bright: Boolean, sheen: Float): Color {
    val top = lerp(base, tint, if (bright) .04f else .11f)
    val end = lerp(base, tint, .05f)
    val strength = sheen.coerceIn(0f, 1f)
    val specular = Color.White.copy(alpha = (if (bright) .30f else .22f) * strength)
    val inner = Color.White.copy(alpha = (if (bright) .14f else .08f) * strength)
    val samples = listOf(base, top, end,
        inner.compositeOver(specular.compositeOver(top)),
        inner.compositeOver(tint.copy(alpha = .12f * strength).compositeOver(top)))
    fun worst(candidate: Color): Double = samples.minOf { bg ->
        val a = candidate.compositeOver(bg).luminance().toDouble()
        val b = bg.luminance().toDouble()
        (maxOf(a, b) + .05) / (minOf(a, b) + .05)
    }
    return if (worst(preferred) >= 4.5) preferred
        else if (worst(Color.Black) >= worst(Color.White)) Color.Black else Color.White
}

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
            val gap = if (scale > 1.3f || maxHeight < 520.dp) PrismTokens.space4 else 6.dp
            val side = if (landscape || maxWidth < 360.dp) PrismTokens.space8 else PrismTokens.space16
            val actionHeight = if (scale >= 1.5f) 60.dp else 58.dp
            val numberHeight = if (scale >= 1.5f) 58.dp else 56.dp
            val expandedNumberHeight = numberHeight + 48.dp
            val fullSuggestions = 84.dp
            val fullProviders = 58.dp
            val minGrid = (if (scale > 1.3f) 62.dp else 52.dp) * 4 + gap * 3
            val fullHeightNeeded = fullSuggestions + fullProviders + expandedNumberHeight + actionHeight + minGrid + gap * 4 + 12.dp
            val compact = landscape || maxWidth < 350.dp || maxHeight < fullHeightNeeded + 2.dp || scale > 1.3f
            if (landscape) {
                val minimumGridHeight = 48.dp * 4 + gap * 3
                val gridHeight = ((maxHeight - 8.dp - gap * 3) / 4).coerceIn(48.dp, 70.dp)
                // A split-screen window can be physically too short for four 48dp keys.
                // Keep the targets rather than clip the bottom row; it must remain reachable.
                val scrollGrid = maxHeight < minimumGridHeight + 8.dp
                val scrollActions = maxHeight < 48.dp + numberHeight + actionHeight + gap * 3 + 8.dp
                val wideTall = maxWidth >= 680.dp && maxHeight >= 360.dp && scale <= 1.3f
                if (wideTall) {
                    // Tablet: two coherent, equally high columns, instead of three unrelated
                    // groups separated by hundreds of dp. Results remain a fixed scroll viewport
                    // and provider status cannot reflow the number or the 70dp keypad.
                    val groupHeight = 70.dp * 4 + gap * 3
                    val resultHeight = groupHeight - fullProviders - numberHeight - actionHeight - gap * 3 - 2.dp
                    Box(Modifier.fillMaxSize().padding(horizontal = side), contentAlignment = Alignment.Center) {
                        Row(Modifier.widthIn(max = 820.dp).fillMaxWidth().height(groupHeight),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).fillMaxHeight(),
                                verticalArrangement = Arrangement.spacedBy(gap)) {
                                DialPadSuggestions(number, suggestions, region, resultHeight, chooseSuggestion)
                                DialPadProviders(valid, providerKinds, fullProviders, chooseProvider) { auxiliary = "providers" }
                                DialPadNumber(number, valid, numberHeight, true, onErase, onClear, onPaste, onCopyNumber, onContact,
                                    onAlphabet = { auxiliary = "alphabet" })
                                DialPadLines(accounts, lineLabel, valid, actionHeight, onDial)
                            }
                            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                                DialPadGrid(number, ru, 70.dp, gap, onKey, onDigitHold)
                            }
                        }
                    }
                } else Row(Modifier.fillMaxSize().padding(horizontal = side, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f).fillMaxHeight()
                        .then(if (scrollActions) Modifier.verticalScroll(rememberScrollState()) else Modifier),
                        verticalArrangement = Arrangement.spacedBy(gap)) {
                        DialPadAuxiliary(suggestions.size, valid,
                            onMatches = { auxiliary = "matches" }, onProviders = { auxiliary = "providers" },
                            shortLabels = true)
                        if (!scrollActions) Spacer(Modifier.weight(1f))
                        DialPadNumber(number, valid, numberHeight, true, onErase, onClear, onPaste, onCopyNumber, onContact,
                            onAlphabet = { auxiliary = "alphabet" })
                        DialPadLines(accounts, lineLabel, valid, actionHeight, onDial)
                    }
                    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                        if (scrollGrid) Column(Modifier.fillMaxWidth().fillMaxHeight()
                            .verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                            DialPadGrid(number, ru, gridHeight, gap, onKey, onDigitHold)
                        } else DialPadGrid(number, ru, gridHeight, gap, onKey, onDigitHold)
                    }
                }
            } else {
                // All allocation is determined once by the measured window and typography.
                // Fill the available height with useful scrollable results and keys, never
                // center the grid in a leftover weighted box (which created two ~100 dp holes).
                val tall = !compact && maxHeight >= fullHeightNeeded + 74.dp
                val compactInline = compact && maxHeight >= 610.dp
                val providerHeight = fullProviders + (if (tall) 18.dp else 0.dp)
                val hintsHeight = if (tall) 18.dp + 20.dp else 0.dp
                val currentNumberHeight = if (compact) numberHeight else expandedNumberHeight
                val outerSpacing = gap * (when { compactInline -> 4; compact -> 3; tall -> 6; else -> 4 })
                // 2 dp safety budget absorbs density rounding across fixed-height siblings.
                val available = maxHeight - 14.dp - currentNumberHeight - actionHeight - hintsHeight - outerSpacing
                val gridBudget = available - (if (compact)
                    48.dp + (if (compactInline) 100.dp else 0.dp) else providerHeight + fullSuggestions)
                val gridHeight = if (compact) {
                    val natural = ((gridBudget - gap * 3) / 4).coerceAtLeast(48.dp)
                    if (compactInline) natural.coerceAtMost(86.dp) else natural
                } else {
                    // A growing viewport gives 55% of its extension to the grid; all remaining
                    // extension goes into the fixed result viewport (never the result count).
                    val extra = (gridBudget - minGrid).coerceAtLeast(0.dp)
                    (52.dp + extra * .55f / 4).coerceIn(52.dp, 86.dp)
                }
                val resultHeight = (available - providerHeight - gridHeight * 4 - gap * 3).coerceAtLeast(fullSuggestions)
                val compactResultHeight = (available - 48.dp - gridHeight * 4 - gap * 3).coerceAtLeast(100.dp)
                Column(Modifier.fillMaxSize().padding(horizontal = side, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(gap)) {
                    if (compact) {
                        if (compactInline) DialPadSuggestions(number, suggestions, region, compactResultHeight, chooseSuggestion)
                        DialPadAuxiliary(suggestions.size, valid,
                            onMatches = { auxiliary = "matches" }, onProviders = { auxiliary = "providers" },
                            matchesInline = compactInline)
                    } else {
                        DialPadSuggestions(number, suggestions, region, resultHeight, chooseSuggestion)
                        Column(Modifier.fillMaxWidth().height(providerHeight)) {
                            if (tall) Text(c.tr("CALLS THROUGH APPS", "ВЫЗОВЫ ЧЕРЕЗ ПРИЛОЖЕНИЯ"),
                                modifier = Modifier.fillMaxWidth().height(18.dp).padding(start = 3.dp),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold,
                                    letterSpacing = 0.sp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            DialPadProviders(valid, providerKinds, fullProviders, chooseProvider) { auxiliary = "providers" }
                        }
                    }
                    DialPadNumber(number, valid, numberHeight, compact, onErase, onClear, onPaste, onCopyNumber, onContact,
                        onAlphabet = { auxiliary = "alphabet" })
                    DialPadGrid(number, ru, gridHeight, gap, onKey, onDigitHold)
                    if (tall) Box(Modifier.fillMaxWidth().height(18.dp), contentAlignment = Alignment.Center) {
                        Text(c.tr("Hold 0 at the start: +", "Удержание 0 в начале: +"),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center, maxLines = 1)
                    }
                    DialPadLines(accounts, lineLabel, valid, actionHeight, onDial)
                    if (tall) Box(Modifier.fillMaxWidth().height(20.dp), contentAlignment = Alignment.Center) {
                        Text(if (valid) c.tr("Choose how to call", "Выберите способ звонка")
                            else c.tr("Enter a number or choose a contact", "Введите номер или выберите контакт"),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center, maxLines = 1)
                    }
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
                        val colors = MaterialTheme.colorScheme
                        val base = if (actionable) colors.secondaryContainer else colors.surfaceContainerHigh
                        val tint = if (actionable) colors.primary else colors.primaryContainer
                        val bright = colors.surface.luminance() > .5f
                        val sheen = if (LocalPrismRenderPolicy.current.sheenEnabled) (if (actionable) .38f else .20f) else 0f
                        val foreground = dialMaterialForeground(if (actionable) colors.onSecondaryContainer else colors.onSurfaceVariant,
                            base, tint, bright, sheen)
                        Surface(onClick = { chooseProvider(provider) }, enabled = actionable,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("dialpad_provider_$provider"),
                            shape = RoundedCornerShape(14.dp), color = base) {
                            Column(Modifier.fillMaxWidth().dialMaterial(base, tint, bright, 14f, sheen, selected = actionable)
                                .padding(horizontal = 12.dp, vertical = 8.dp)) {
                                Text(label, style = MaterialTheme.typography.titleMedium, color = foreground)
                                Text(providerStatus(provider, valid, kind), color = foreground)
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
            style = if (LocalDensity.current.fontScale >= 1.5f) MaterialTheme.typography.titleMedium
                else MaterialTheme.typography.titleMedium.copy(fontSize = 20.sp, lineHeight = 24.sp,
                    fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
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
            val closeLabel = c.tr("Close dialpad", "Свернуть клавиатуру")
            Surface(onClick = it, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 6.dp)
                .size(PrismTokens.minTarget).testTag("dialpad_close").semantics { contentDescription = closeLabel },
                shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Box(contentAlignment = Alignment.Center) { Glyph(PhoneGlyph.Close, Modifier.size(20.dp)) }
            }
        }
    }
}

@Composable
private fun DialPadAuxiliary(count: Int, valid: Boolean, onMatches: () -> Unit, onProviders: () -> Unit,
                             matchesInline: Boolean = false, shortLabels: Boolean = false) {
    val c = LocalContext.current
    val largeFont = LocalDensity.current.fontScale >= 1.5f
    val compactText = largeFont || shortLabels
    val colors = MaterialTheme.colorScheme
    val base = colors.surfaceContainerHigh
    val tint = colors.primaryContainer
    val bright = colors.surface.luminance() > .5f
    val sheen = if (LocalPrismRenderPolicy.current.sheenEnabled) .25f else 0f
    Row(Modifier.fillMaxWidth().height(48.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (!matchesInline) Surface(onClick = onMatches, modifier = Modifier.weight(1f).fillMaxHeight().testTag("dialpad_matches_action"),
            shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Box(Modifier.fillMaxSize().dialMaterial(base, tint, bright, 14f, sheen), contentAlignment = Alignment.Center) {
                Text((if (compactText) c.tr("Contacts", "Контакты") else c.tr("Matches", "Совпадения")) + " · $count", Modifier.padding(horizontal = 4.dp),
                    style = if (compactText) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 1,
                    color = dialMaterialForeground(colors.onSurface, base, tint, bright, sheen))
            }
        }
        Surface(onClick = onProviders, modifier = Modifier.weight(1f).fillMaxHeight().testTag("dialpad_provider_menu"),
            shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Box(Modifier.fillMaxSize().dialMaterial(base, tint, bright, 14f, sheen), contentAlignment = Alignment.Center) {
                Text(if (compactText) c.tr("Apps", "Приложения") else c.tr("Through an app", "Через приложение"), Modifier.padding(horizontal = 4.dp),
                    style = if (compactText) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 1,
                    color = dialMaterialForeground(if (valid) colors.onSurface else colors.onSurfaceVariant, base, tint, bright, sheen))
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
                Text(if (number.isBlank()) c.tr("CONTACT SEARCH", "ПОИСК ПО КОНТАКТАМ")
                    else c.tr("CONTACT MATCHES", "СОВПАДЕНИЯ КОНТАКТОВ"), Modifier.weight(1f),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
                    color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Box(Modifier.widthIn(min = 32.dp).clip(RoundedCornerShape(12.dp))
                    .background(colors.secondaryContainer).padding(horizontal = PrismTokens.space8, vertical = 2.dp),
                    contentAlignment = Alignment.Center) {
                    Text(suggestions.size.toString(), style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp),
                        color = colors.onSecondaryContainer, modifier = Modifier.testTag("dialpad_match_count"))
                }
            }
            if (suggestions.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Glyph(PhoneGlyph.Search, Modifier.size(18.dp), tint = colors.primary)
                        Text(if (number.isBlank()) c.tr("Start entering digits", "Начните вводить цифры") else c.tr("No matching contacts", "Нет совпадений"),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
                            color = colors.onSurface, textAlign = TextAlign.Center)
                        if (number.isBlank() && height >= 84.dp && LocalDensity.current.fontScale <= 1.3f) {
                            Text(c.tr("Matches will appear here", "Совпадения появятся в этой области."),
                                style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp),
                                color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
                        }
                    }
                }
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("dialpad_match_list"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    items(suggestions, key = { it.id }) { row ->
                        val exactMatch = dialString(number) != null && dialString(row.number) == dialString(number)
                        val rowColor = if (exactMatch) colors.secondaryContainer else colors.surfaceContainerHigh
                        Row(Modifier.fillMaxWidth().heightIn(min = PrismTokens.minTarget).clip(RoundedCornerShape(12.dp))
                            .background(rowColor).border(1.dp, colors.outlineVariant, RoundedCornerShape(12.dp))
                            .clickable(role = Role.Button) { onSuggested(row) }.padding(horizontal = 6.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ContactAvatar(row.name, 30, row.photoUri)
                            Column(Modifier.weight(1f)) {
                                Text(row.name, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
                                    color = if (exactMatch) colors.onSecondaryContainer else colors.onSurface, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                                Text(displayNumber(row.number, region), style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp),
                                    color = if (exactMatch) colors.onSecondaryContainer else colors.onSurfaceVariant,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (exactMatch) {
                                Box(Modifier.size(24.dp).clip(CircleShape).background(colors.primaryContainer)
                                    .clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                                    Text("✓", color = colors.onPrimaryContainer, style = MaterialTheme.typography.labelLarge)
                                }
                            } else Glyph(PhoneGlyph.Chevron, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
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
    val bright = colors.surface.luminance() > .5f
    val allowSheen = LocalPrismRenderPolicy.current.sheenEnabled
    val statusVariants = listOf(c.tr("No contact", "Нет контакта"), c.tr("Checking…", "Проверка…"),
        c.tr("Unavailable", "Недоступно"), c.tr("Call", "Вызов"), c.tr("Chat", "Чат"), c.tr("Video", "Видео"))
    val measure = rememberTextMeasurer()
    val density = LocalDensity.current
    val titleStyle = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp)
    val statusStyle = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp)
    BoxWithConstraints(Modifier.fillMaxWidth().height(height).testTag("dialpad_providers")) {
        // Measure the longest possible status, not the current asynchronous result.
        val cellWidth = with(density) { ((maxWidth - 8.dp) / 3 - 8.dp).roundToPx().coerceAtLeast(1) }
        fun fitLabels(width: Int) = labels.all { !measure.measure(AnnotatedString(it.second), titleStyle,
            softWrap = false, maxLines = 1, constraints = Constraints(maxWidth = width)).hasVisualOverflow } &&
            statusVariants.all { !measure.measure(AnnotatedString(it), statusStyle, softWrap = false,
                maxLines = 1, constraints = Constraints(maxWidth = width)).hasVisualOverflow }
        val fits = fitLabels(cellWidth)
        // Icons are useful only when the full provider name and longest state still fit.
        // The decision remains invariant through checking/native/chat/unavailable transitions.
        val iconWidth = with(density) { 20.dp.roundToPx() }
        val withIcons = fits && cellWidth > iconWidth && fitLabels(cellWidth - iconWidth)
        if (fits) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(PrismTokens.space4)) {
                labels.forEach { (provider, label) ->
                    val kind = kinds[provider]
                    val actionable = valid && kind.isDialAction()
                    val background = if (actionable) colors.secondaryContainer else colors.surfaceContainerHigh
                    val tint = if (actionable) colors.primary else colors.primaryContainer
                    val sheen = if (allowSheen) (if (actionable) .38f else .20f) else 0f
                    val foreground = dialMaterialForeground(if (actionable) colors.onSecondaryContainer else colors.onSurfaceVariant,
                        background, tint, bright, sheen)
                    val icon = when {
                        kind == ProviderCallKind.OpenChat && actionable -> PhoneGlyph.Link
                        provider == CallProvider.Meet -> PhoneGlyph.Video
                        else -> PhoneGlyph.Call
                    }
                    Surface(onClick = { if (actionable) onProvider(provider) }, enabled = actionable,
                        modifier = Modifier.weight(1f).fillMaxHeight().testTag("dialpad_provider_$provider"),
                        shape = RoundedCornerShape(14.dp), color = background,
                        border = BorderStroke(1.dp, if (actionable) colors.primary.copy(alpha = .65f)
                            else colors.outlineVariant)) {
                        Row(Modifier.fillMaxSize().dialMaterial(background, tint, bright, 14f, sheen, selected = actionable)
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center) {
                            if (withIcons) {
                                Glyph(icon, Modifier.size(16.dp).clearAndSetSemantics {}, tint = foreground)
                                Spacer(Modifier.width(4.dp))
                            }
                            Column(if (withIcons) Modifier.weight(1f) else Modifier,
                                horizontalAlignment = if (withIcons) Alignment.Start else Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center) {
                                Text(label, style = titleStyle, maxLines = 1, color = foreground)
                                Text(providerStatus(provider, valid, kind), style = statusStyle,
                                    maxLines = 1, color = foreground)
                            }
                        }
                    }
                }
            }
        } else {
            Surface(onClick = onShowMenu, modifier = Modifier.fillMaxSize().testTag("dialpad_provider_menu"),
                shape = RoundedCornerShape(14.dp), color = colors.surfaceContainerHigh) {
                val base = colors.surfaceContainerHigh
                val tint = colors.primaryContainer
                val sheen = if (allowSheen) .25f else 0f
                Box(Modifier.fillMaxSize().dialMaterial(base, tint, bright, 14f, sheen), contentAlignment = Alignment.Center) {
                    Text(c.tr("Through an app", "Через приложение"),
                        color = dialMaterialForeground(colors.onSurface, base, tint, bright, sheen))
                }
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
                    val preferred = if (number.isBlank()) 18 else if (compact) 24 else 28
                    val candidates = (if (number.isBlank()) listOf(18, 16, 14, 12)
                        else listOf(preferred, 24, 20, 16, 14, 12).filter { it <= preferred }).distinct().map {
                        base.copy(fontSize = it.sp, lineHeight = (it + 4).sp,
                            fontWeight = if (number.isBlank()) FontWeight.Normal else FontWeight.SemiBold, letterSpacing = 0.sp)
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
    val keyShape = RoundedCornerShape(22.dp)
    val bright = colors.surface.luminance() > .5f
    val keyBase = colors.surfaceContainerHigh
    val keyTint = colors.primaryContainer
    val keySheen = if (LocalPrismRenderPolicy.current.sheenEnabled) .40f else 0f
    val digitColor = dialMaterialForeground(colors.onSurface, keyBase, keyTint, bright, keySheen)
    val lettersColor = dialMaterialForeground(colors.onSurfaceVariant, keyBase, keyTint, bright, keySheen)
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
            fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp)
        fun lettersStyle(size: Int) = baseLetters.copy(fontSize = size.sp, lineHeight = (size + if (size >= 11) 3 else 1).sp,
            fontWeight = FontWeight.Normal, letterSpacing = 0.sp)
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
                            border = BorderStroke(1.dp, colors.outlineVariant)) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                                modifier = Modifier.dialMaterial(keyBase, keyTint, bright, 22f, keySheen)) {
                                Text(digit, style = ds, maxLines = 1, color = digitColor)
                                Text(sub.ifBlank { " " }, style = ls, color = lettersColor, maxLines = 1,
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
    val background = if (enabled) colors.primaryContainer else colors.surfaceContainerHigh
    val bright = colors.surface.luminance() > .5f
    val tint = if (enabled) colors.primary else colors.primaryContainer
    val sheen = if (LocalPrismRenderPolicy.current.sheenEnabled) (if (enabled) .48f else .22f) else 0f
    val foreground = dialMaterialForeground(if (enabled) colors.onPrimaryContainer else colors.onSurfaceVariant,
        background, tint, bright, sheen)
    Box(Modifier.weight(1f).height(height).clip(shape).testTag(tag)
        .dialMaterial(background, tint, bright, 16f, sheen, selected = enabled)
        .border(1.dp, if (enabled) colors.primary.copy(alpha = .65f) else colors.outlineVariant, shape),
        contentAlignment = Alignment.Center) {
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

