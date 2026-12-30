// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import java.util.Locale

/**
 * Native vector glyphs in a single 24x24 coordinate system, with a shared optical
 * weight and rounded joins. The parent row carries its accessible localized label;
 * decorative art is not an extra spoken action. No SVG assets/network dependencies.
 */
internal enum class SettingsMark(val data: String) {
    CALL("M6 3H9L10.5 7.5L8.4 9.7C9.8 12.3 11.7 14.2 14.3 15.6L16.5 13.5L21 15V18C21 19.7 19.7 21 18 21C10 20.1 3.9 14 3 6C3 4.3 4.3 3 6 3Z"),
    PRIVACY("M12 2.7L20 6V11.2C20 16.1 17.2 19.4 12 21.3C6.8 19.4 4 16.1 4 11.2V6Z M9 11V9.5A3 3 0 0 1 15 9.5V11 M8 11H16V15.8H8Z"),
    BLOCK("M12 2.8A9.2 9.2 0 1 1 11.99 2.8Z M5.5 5.5L18.5 18.5"),
    APPEARANCE("M15.8 18.8A8.8 8.8 0 1 1 10.2 3.1A7.6 7.6 0 0 0 20.9 15.5A8.8 8.8 0 0 1 15.8 18.8Z M18.7 3.3V9.3 M15.7 6.3H21.7"),
    CONTACTS("M12 3A3.6 3.6 0 1 1 11.99 3Z M4 20V18C4 14.5 7.6 12.7 12 12.7S20 14.5 20 18V20"),
    SOUND("M3 9H7L12 5V19L7 15H3Z M15 9C17.4 10.7 17.4 13.3 15 15 M17.8 5.7C22.4 9 22.4 15 17.8 18.3"),
    UPDATES("M5 7A8 8 0 0 1 18.7 6.1L21 9 M21 4V9H16 M19 17A8 8 0 0 1 5.3 17.9L3 15 M3 20V15H8"),
    ABOUT("M12 2.7A9.3 9.3 0 1 1 11.99 2.7Z M12 11V16.8 M12 7.3V7.5"),
    SIM("M5 2.8H14L19 7.8V21.2H5Z M8.3 11H15.7V17.5H8.3Z M12 11V17.5 M8.3 14.3H12"),
    KEYPAD("M5 5H5.2 M12 5H12.2 M19 5H19.2 M5 12H5.2 M12 12H12.2 M19 12H19.2 M5 19H5.2 M12 19H12.2 M19 19H19.2"),
    LAB("M9 3H15 M10 3V9L5.1 17.2A2.3 2.3 0 0 0 7.1 20.7H16.9A2.3 2.3 0 0 0 18.9 17.2L14 9V3 M8 13H16"),
    CARD("M3 5H21V19H3Z M8 9A2 2 0 1 1 7.99 9Z M5.7 15.5C5.7 13 10.3 13 10.3 15.5 M13 10H18 M13 14H18"),
    MESSAGE("M3.5 4H20.5V16H10L5.2 20V16H3.5Z M7 8.4H17 M7 12H14"),
    VIDEO("M3 5.5H15V18.5H3Z M15 10L21 6.5V17.5L15 14"),
    WAVE("M3 12H5L7 7L10 17L13 4L16 20L19 9L21 12"),
    ARCHIVE("M4 7H20V21H4Z M3 3H21V7H3Z M9 11H15"),
    DOCUMENT("M6 3H14L19 8V21H6Z M14 3V8H19 M9 12H16 M9 16H16"),
    LINK("M10 7L13 4A4.2 4.2 0 0 1 19 10L16 13 M14 17L11 20A4.2 4.2 0 0 1 5 14L8 11 M8.5 15.5L15.5 8.5"),
    EXPORT("M12 4V15 M8 8L12 4L16 8 M4 15V21H20V15"),
    BACKUP("M12 3V15 M8 11L12 15L16 11 M3 16V21H21V16"),
    DIAGNOSTICS("M4 4H20V20H4Z M7 14L10 10L13 15L16 8L18 11"),
    LEGACY("M4 12A8 8 0 1 1 6.5 17.8 M4 5V12H11 M12 7V12L15 14"),
    FULLSCREEN("M4 9V4H9 M15 4H20V9 M20 15V20H15 M9 20H4V15"),
    DND("M18.8 18.3A8.8 8.8 0 1 1 10 3.1A7.7 7.7 0 0 0 20.8 14.1A8.8 8.8 0 0 1 18.8 18.3Z"),
    PROXIMITY("M3.5 7L7.5 3L11.5 7L7.5 11Z M4 21V17C4 14.8 5.7 13 8 13H12 M16 4A7 7 0 0 1 16 14 M19.2 2A10 10 0 0 1 19.2 16"),
    NOTIFY("M6 9A6 6 0 0 1 18 9V13L20 16H4L6 13Z M10 19A2 2 0 0 0 14 19"),
    BATTERY("M3 7H19V17H3Z M21 10V14 M7 12H15"),
    NFC("M4 20V4H8L16 16V4H20V20H16L8 8V20Z"),
    MIC("M9 4A3 3 0 0 1 15 4V12A3 3 0 0 1 9 12Z M5.5 11A6.5 6.5 0 0 0 18.5 11 M12 17.5V21 M8 21H16"),
    READY("M12 2.7L20 6V11.2C20 16.1 17.2 19.4 12 21.3C6.8 19.4 4 16.1 4 11.2V6Z M8 11.8L10.7 14.5L16 9.5"),
    CHECK("M5.5 12.5L10 17L18.5 7.5"),
    ALERT("M12 3L21.3 20.5H2.7Z M12 8.5V13.2 M12 16.6V16.8"),
    UNKNOWN("M8.5 7.5A3.7 3.7 0 1 1 13 12C12.2 12.5 12 13.2 12 14 M12 18V18.2"),
    MINUS("M5 12H19")
}

private fun contrast(a: Color, b: Color): Float {
    val x = a.luminance(); val y = b.luminance()
    return (maxOf(x, y) + .05f) / (minOf(x, y) + .05f)
}

/** The tint comes from the active system/Prism palette, with contrast fallback. */
internal fun settingsMarkInk(preferred: Color, surface: Color, fallback: Color): Color =
    when {
        contrast(preferred, surface) >= 4.5f -> preferred
        contrast(fallback, surface) >= 4.5f -> fallback
        contrast(Color.White, surface) >= contrast(Color.Black, surface) -> Color.White
        else -> Color.Black
    }

@Composable
internal fun SettingsMarkArt(mark: SettingsMark, tint: Color, modifier: Modifier = Modifier) {
    val path = remember(mark) { PathParser().parsePathString(mark.data).toPath() }
    Canvas(modifier) {
        scale(size.width / 24f, size.height / 24f, pivot = Offset.Zero) {
            drawPath(path, tint, style = Stroke(width = if (mark == SettingsMark.KEYPAD) 3f else 1.85f,
                cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable
internal fun SettingsCenterGlyph(mark: SettingsMark) {
    val colors = MaterialTheme.colorScheme
    val background = lerp(colors.surfaceContainerHigh, colors.primaryContainer, .32f)
    val ink = settingsMarkInk(colors.primary, background, colors.onSurface)
    Surface(modifier = Modifier.testTag("settings_icon_" + mark.name.lowercase(Locale.ROOT)),
        shape = CircleShape, color = background, contentColor = ink,
        border = BorderStroke(.75.dp, colors.outlineVariant)) {
        Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
            SettingsMarkArt(mark, ink, Modifier.size(22.dp))
        }
    }
}
