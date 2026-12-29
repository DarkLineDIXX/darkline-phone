// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.screening

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class Screening12AndroidTest {
    @Test fun persistedPauseExpiresAndAuditRemainsHonest() {
        // No real call, service callback, CallLog or Contacts write. Redirect all
        // preference files to a synthetic namespace on the disposable test app.
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val prefix = "dl12_screening_fixture_${UUID.randomUUID()}_"
        val ctx = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
                base.getSharedPreferences(prefix + name, mode)
        }
        val number = "+12025550123"
        val at = Instant.now()
        val epoch = ScreeningStore.snapshot(ctx).policyEpoch
        try {
            assertTrue(ScreeningStore.addRule(ctx,
                ScreeningRule("fixture-rule", "Synthetic rule", ScreeningAction.REJECT, ScreeningTarget.EXACT, number)))
            assertFalse(ScreeningStore.isPolicyCurrent(epoch))
            assertTrue(ScreeningStore.pause(ctx, 15))
            val first = ScreeningStore.snapshot(ctx)
            val pause = requireNotNull(first.pause)
            assertTrue(ScreeningStore.isPaused(ctx, pause))
            assertFalse(pause.isActive(pause.expiresWallMs, SystemClock.elapsedRealtime(), ScreeningStore.bootCount(ctx)))
            assertTrue(ScreeningStore.resume(ctx))
            assertNull(ScreeningStore.snapshot(ctx).pause)
            assertTrue(ScreeningStore.allowExact(ctx, number, "Synthetic exception"))
            val snapshot = ScreeningStore.snapshot(ctx)
            assertEquals(2, snapshot.rules.size)
            assertEquals(ScreeningAction.ALLOW, RuleEngine.evaluate(CallFacts(number, receivedAt = at),
                snapshot.rules, snapshot.events, ZoneId.of("UTC")).action)
            val decision = ScreeningDecision(ScreeningAction.REJECT, ScreeningReason.RULE, "fixture-rule", "Synthetic rule")
            val event = ScreeningEvent(at, number, decision, decisionId = UUID.randomUUID().toString(),
                policyRevision = snapshot.policyRevision, contactStatus = ContactStatus.UNAVAILABLE,
                accountKnown = false, priorObserved = 0, response = ScreeningResponse.SUBMITTED,
                latency = ScreeningLatency.FAST)
            ScreeningStore.append(ctx, event)
            val restored = ScreeningStore.snapshot(ctx).events.single()
            assertEquals(event.copy(at = Instant.ofEpochMilli(at.toEpochMilli())), restored)
            assertEquals(event.decision, ScreeningStore.explanationForBlocked(ctx, number, at.toEpochMilli())?.decision)
            ScreeningStore.append(ctx, event.copy(at = at.plusMillis(1), decisionId = UUID.randomUUID().toString(),
                response = ScreeningResponse.FAILED))
            assertNull(ScreeningStore.explanationForBlocked(ctx, number, at.toEpochMilli()))
            val raw = base.getSharedPreferences(prefix + "darkline_screening_secure", Context.MODE_PRIVATE).all
            assertTrue(raw.isNotEmpty())
            assertTrue(raw.values.none { it.toString().contains(number) || it.toString().contains("Synthetic rule") })
        } finally {
            base.deleteSharedPreferences(prefix + "darkline_screening_secure")
        }
    }
}
