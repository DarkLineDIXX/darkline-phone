// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.media

/** Automatic actions must be derived from one stable, journal-free settings generation. */
internal inline fun evaluateStableAutomaticPolicy(epoch: () -> Long, pending: () -> Boolean,
                                                  predicate: () -> Boolean): Boolean = runCatching {
    val generation = epoch()
    if (generation % 2L != 0L || pending()) return@runCatching false
    predicate() && !pending() && epoch() == generation
}.getOrDefault(false)
