// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput

/**
 * Purely visual pointer feedback for Prism material. Never consumes a pointer
 * event, recognizes a click or calls an action. The actual Material clickable
 * retains its accessibility, focus, slop, timeout and dispatch behavior.
 * Null cancels the visual response, including on scroll consumption, exit,
 * disable, loss of the composable (e.g. proximity protection) or cancellation.
 */
@Composable
internal fun Modifier.prismPointerVisualFeedback(
    enabled: Boolean,
    onPosition: (Float?) -> Unit,
): Modifier {
    val report by rememberUpdatedState(onPosition)
    return if (!enabled) this else this.pointerInput(Unit) {
        awaitEachGesture {
            val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val position = first.position.x
            val fraction = if (position.isFinite()) (position / size.width.coerceAtLeast(1)).coerceIn(.05f,.95f) else .20f
            report(fraction)
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Final)
                    val primary = event.changes.firstOrNull { it.id == first.id } ?: break
                    val p = primary.position
                    // Do not react to the clickable consuming DOWN itself. A
                    // consumed position change means another gesture (scroll) won.
                    if (!primary.pressed || event.changes.count { it.pressed } != 1 ||
                        (primary.isConsumed && p != primary.previousPosition) ||
                        p.x < 0f || p.y < 0f || p.x > size.width || p.y > size.height) break
                }
            } finally {
                report(null)
            }
        }
    }
}
