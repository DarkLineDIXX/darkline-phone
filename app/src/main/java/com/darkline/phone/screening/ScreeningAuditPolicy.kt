// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.screening

import java.time.Instant

/** Match only one submitted REJECT decision to the system's blocked event.
 * If two incoming attempts are near each other, their origin is ambiguous.
 * Never claim an old log (without a recorded submission) proves a particular rule. */
internal fun uniqueSubmittedBlock(events: List<ScreeningEvent>, number: String?, at: Instant): ScreeningEvent? {
    if (number == null || !number.startsWith('+') || RuleEngine.compactNumber(number) != number) return null
    val betweenStart = runCatching { at.minusSeconds(30) }.getOrNull() ?: return null
    val betweenEnd = runCatching { at.plusSeconds(30) }.getOrNull() ?: return null
    // Consider all attempts to that number in the window, not just the rejected one.
    val event = events.asSequence().filter {
        it.number == number && it.at >= betweenStart && it.at <= betweenEnd
    }.take(2).toList().singleOrNull() ?: return null
    return event.takeIf { it.response == ScreeningResponse.SUBMITTED && it.decision.action == ScreeningAction.REJECT }
}
