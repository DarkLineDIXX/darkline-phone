package com.darkline.phone.screening

/** A process-local recovery epoch is odd during mutation and even only once settled.
 * A durable journal also protects fresh processes after interruption.
 */
internal class ScreeningRecoveryGuard(
    private val epoch: () -> Long,
    private val hasPending: () -> Boolean,
) {
    fun capture(): Long? = runCatching {
        epoch().takeIf(::isCurrent)
    }.getOrNull()

    fun isCurrent(expected: Long): Boolean = runCatching {
        expected % 2L == 0L &&
            epoch() == expected &&
            !hasPending() &&
            epoch() == expected
    }.getOrDefault(false)

    /** Never expose potentially imported rule metadata or block a call from stale evidence. */
    fun finalEvent(event: ScreeningEvent, capturedEpoch: Long?): ScreeningEvent =
        if (capturedEpoch?.let(::isCurrent) == false ||
            (capturedEpoch == null && event.decision.action != ScreeningAction.ALLOW)
        ) {
            ScreeningEvent(event.at, null, ScreeningDecision(reason = ScreeningReason.ERROR))
        } else event
}
