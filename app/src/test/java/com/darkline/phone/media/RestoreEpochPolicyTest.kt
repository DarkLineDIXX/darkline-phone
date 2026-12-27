// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.media

import org.junit.Assert.*
import org.junit.Test

class RestoreEpochPolicyTest {
    @Test fun requiresStableEvenGenerationAndNoJournal() {
        assertTrue(evaluateStableAutomaticPolicy({0L},{false}) {true})
        assertFalse(evaluateStableAutomaticPolicy({1L},{false}) {true})
        assertFalse(evaluateStableAutomaticPolicy({2L},{true}) {true})
    }
    @Test fun restoreThatStartsAndFinishesDuringPredicateStillFailsClosed() {
        var generation = 0L
        assertFalse(evaluateStableAutomaticPolicy({generation},{false}) {
            generation += 2L
            true
        })
    }
    @Test fun journalOrReadErrorDuringPredicateFailsClosed() {
        var pending = false
        assertFalse(evaluateStableAutomaticPolicy({2L},{pending}) { pending = true; true })
        assertFalse(evaluateStableAutomaticPolicy({2L},{false}) { error("Invalid rules") })
    }
}
