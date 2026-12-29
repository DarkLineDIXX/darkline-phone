// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.screening

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.Build
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Android runtime acceptance using real SharedPreferences, AndroidKeyStore and Telecom builders.
 * All numbers are reserved NANP fictional numbers. Never starts a call or queries a provider.
 */
@RunWith(AndroidJUnit4::class)
class ScreeningAndroidTest {
    private val base get() = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var sandbox: ContextWrapper
    private lateinit var directory: File
    private lateinit var prefName: String
    private val storeName = "darkline_screening_secure"
    private val number = "+12025550123"
    private val other = "+12025550124"
    private val zone = ZoneId.of("UTC")

    @Before fun createIsolatedSettings() {
        assumeTrue(Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish")
        val app = base
        val id = UUID.randomUUID().toString()
        prefName = "screening_acceptance_$id"
        directory = File(app.cacheDir, prefName).apply { check(mkdirs()) }
        sandbox = object : ContextWrapper(app) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                check(name == storeName)
                return app.getSharedPreferences(prefName, mode)
            }
            override fun getNoBackupFilesDir(): File = directory
        }
    }

    @After fun removeOnlyTestSettings() {
        if (::prefName.isInitialized) base.deleteSharedPreferences(prefName)
        if (::directory.isInitialized) directory.deleteRecursively()
    }

    private fun testRule(id: String, action: ScreeningAction, target: ScreeningTarget, pattern: String) =
        ScreeningRule(id, "Synthetic $id", action, target, pattern)

    private fun decide(raw: String, previous: Int = 0): ScreeningDecision {
        val canonical = requireNotNull(ScreeningPlatform.normalize(sandbox, raw))
        return RulePreview.evaluate(canonical, false, ContactStatus.ABSENT, previous,
            Instant.now(), zone, ScreeningStore.snapshot(sandbox).rules)
    }

    @Test fun encryptedRulesRoundTripAndReorderingChangesTelecomPolicy() {
        val mask = testRule("mask", ScreeningAction.REJECT, ScreeningTarget.MASK, "+1 (202) 555-01??")
        val silence = testRule("silence", ScreeningAction.SILENCE, ScreeningTarget.PREFIX, "+1 202 555")
        val allow = testRule("allow", ScreeningAction.ALLOW, ScreeningTarget.EXACT, number)
        assertTrue(ScreeningStore.addRule(sandbox, mask))
        assertTrue(ScreeningStore.addRule(sandbox, silence))
        assertTrue(ScreeningStore.addRule(sandbox, allow))
        val raw = requireNotNull(sandbox.getSharedPreferences(storeName, Context.MODE_PRIVATE).getString("rules_v1", null))
        assertFalse(raw.contains("Synthetic"))
        assertFalse(raw.contains(number))
        val persisted = ScreeningStore.snapshot(sandbox).rules
        assertEquals("+120255501**", persisted[0].pattern)
        assertEquals("+1202555", persisted[1].pattern)
        assertEquals(ScreeningReason.ALLOWLIST, decide(number).reason)
        assertEquals(ScreeningAction.REJECT, decide(other).action)
        assertTrue(ScreeningStore.moveRule(sandbox, silence.id, -1))
        assertEquals(ScreeningAction.SILENCE, decide(other).action)
        assertTrue(ScreeningStore.updateRule(sandbox, silence.copy(enabled = false)))
        assertEquals(ScreeningAction.REJECT, decide(other).action)
        assertTrue(ScreeningStore.deleteRule(sandbox, mask.id))
        assertEquals(ScreeningAction.ALLOW, decide(other).action)
    }

    @Test fun realTelecomResponseKeepsBlockedCallLogAndDistinguishesSilence() {
        for (action in ScreeningAction.entries) {
            val response = ScreeningDecision(action).toPlatformResponse()
            assertEquals(action == ScreeningAction.REJECT, response.disallowCall)
            assertEquals(action == ScreeningAction.REJECT, response.rejectCall)
            assertEquals(action == ScreeningAction.SILENCE, response.silenceCall)
            assertFalse(response.skipCallLog)
            assertEquals(action == ScreeningAction.REJECT, response.skipNotification)
        }
    }

    @Test fun auditCountsRepeatedCallsAndPortableRestorePreservesIt() {
        val rule = testRule("repeat", ScreeningAction.REJECT, ScreeningTarget.EXACT, number)
            .copy(frequency = FrequencyLimit(3, 15))
        assertTrue(ScreeningStore.addRule(sandbox, rule))
        val now = Instant.ofEpochMilli(System.currentTimeMillis())
        val first = ScreeningEvent(now.minusSeconds(30), number, ScreeningDecision())
        val second = ScreeningEvent(now.minusSeconds(10), number, ScreeningDecision(ScreeningAction.SILENCE))
        assertTrue(ScreeningStore.append(sandbox, first))
        assertTrue(ScreeningStore.append(sandbox, second))
        assertTrue(ScreeningStore.setLabel(sandbox, number, "Synthetic label"))
        // A legacy exact-only backup remains valid and keeps the exact key.
        val legacyExactBackup = ScreeningStore.exportRules(sandbox)
        assertTrue(ScreeningStore.validateRules(legacyExactBackup))
        assertTrue(ScreeningStore.restoreRules(sandbox, legacyExactBackup))
        assertEquals("Synthetic label", ScreeningStore.lookupLabel(sandbox, number))
        val maskLabel = "+1202555****"
        assertTrue(ScreeningStore.setLabel(sandbox, maskLabel, "Synthetic range label"))
        assertFalse(ScreeningStore.setLabel(sandbox, "+120255****", "Too broad"))
        assertEquals("Synthetic label", ScreeningStore.lookupLabel(sandbox, number))
        assertEquals("Synthetic range label", ScreeningStore.lookupLabel(sandbox, other))
        assertNull(ScreeningStore.lookupLabel(sandbox, other + "0"))
        val snapshot = ScreeningStore.snapshot(sandbox)
        assertEquals(listOf(first, second), snapshot.events)
        val decision = RuleEngine.evaluate(CallFacts(number, receivedAt = now), snapshot.rules, snapshot.events, zone)
        assertEquals(ScreeningAction.REJECT, decision.action)
        assertTrue(ScreeningStore.append(sandbox, ScreeningEvent(now, number, decision)))
        val audit = ScreeningStore.snapshot(sandbox).events
        assertEquals(ScreeningAction.REJECT, audit.last().decision.action)
        val backup = ScreeningStore.exportRules(sandbox)
        assertFalse(backup.contains("\"events\""))
        assertFalse(backup.contains(now.toEpochMilli().toString()))
        assertTrue(ScreeningStore.validateRules(backup))
        assertTrue(org.json.JSONObject(backup).getJSONObject("labels").has(maskLabel))
        val malformedLabels = org.json.JSONObject(backup).apply {
            getJSONObject("labels").put("+120255****", "Invalid wide mask")
        }.toString()
        assertFalse(ScreeningStore.validateRules(malformedLabels))
        assertTrue(ScreeningStore.removeLabel(sandbox, maskLabel))
        assertNull(ScreeningStore.lookupLabel(sandbox, other))
        assertTrue(ScreeningStore.restoreRules(sandbox, backup))
        assertTrue(ScreeningStore.restoreRules(sandbox, backup))
        assertEquals(1, ScreeningStore.snapshot(sandbox).rules.size)
        assertEquals(audit, ScreeningStore.snapshot(sandbox).events)
        assertEquals("Synthetic label", ScreeningStore.lookupLabel(sandbox, number))
        assertEquals("Synthetic range label", ScreeningStore.lookupLabel(sandbox, other))
        assertNull(ScreeningStore.lookupLabel(sandbox, other + "0"))
        assertTrue(ScreeningStore.clearEvents(sandbox))
        assertTrue(ScreeningStore.snapshot(sandbox).events.isEmpty())
    }

    @Test fun malformedImportedRestrictionAndAuthenticatedCiphertextCannotWidenRules() {
        val rule = testRule("safe", ScreeningAction.REJECT, ScreeningTarget.EXACT, number)
            .copy(frequency = FrequencyLimit(3, 15))
        assertTrue(ScreeningStore.addRule(sandbox, rule))
        val backup = ScreeningStore.exportRules(sandbox)
        val malformed = """[{"id":"safe","label":"Unsafe","action":"REJECT","target":"EXACT","pattern":"$number","frequency":false}]"""
        assertFalse(ScreeningStore.validateRules(malformed))
        assertTrue(runCatching { ScreeningStore.restoreRules(sandbox, malformed) }.isFailure)
        assertEquals(backup, ScreeningStore.exportRules(sandbox))
        val prefs = sandbox.getSharedPreferences(storeName, Context.MODE_PRIVATE)
        val ciphertext = Base64.decode(requireNotNull(prefs.getString("rules_v1", null)), Base64.NO_WRAP)
        ciphertext[ciphertext.lastIndex] = (ciphertext.last().toInt() xor 1).toByte()
        val tampered = Base64.encodeToString(ciphertext, Base64.NO_WRAP)
        assertTrue(prefs.edit().putString("rules_v1", tampered).commit())
        val guard = ScreeningRecoveryGuard({ 0L }, { false })
        assertNull(readScreeningSnapshot(sandbox, guard, 0L))
        assertTrue(runCatching { ScreeningStore.snapshot(sandbox) }.isFailure)
        assertEquals(tampered, prefs.getString("rules_v1", null))
    }
}
