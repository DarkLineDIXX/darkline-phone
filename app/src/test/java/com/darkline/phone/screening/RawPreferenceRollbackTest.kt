package com.darkline.phone.screening

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RawPreferenceRollbackTest {
    private val newState = mapOf("rules" to "new-encrypted-rules", "labels" to "new-encrypted-labels")

    private class FakePreferences(initial: Map<String, String>) {
        val memory = initial.toMutableMap()
        val disk = initial.toMutableMap()
        val writes = mutableListOf<Map<String, String?>>()
        fun read(key: String): String? = memory[key]
        fun commit(values: Map<String, String?>, persist: Boolean): Boolean {
            writes += values.toMap()
            apply(memory, values)
            // Android writes the full current in-memory map, not just this edit.
            if (persist) { disk.clear(); disk.putAll(memory) }
            return persist
        }
        private fun apply(target: MutableMap<String, String>, values: Map<String, String?>) {
            values.forEach { (key, value) ->
                if (value == null) target.remove(key) else target[key] = value
            }
        }
    }

    @Test fun successfulRestoreCommitsBothKeysWithoutTouchingAudit() {
        val raw = FakePreferences(mapOf("rules" to "old-rules", "audit" to "existing-audit"))
        val tx = RawPreferenceRollback()
        assertTrue(tx.replace(newState, raw::read) { raw.commit(it, true) })
        assertEquals(newState + ("audit" to "existing-audit"), raw.memory)
        assertEquals(raw.memory, raw.disk)
        assertEquals(1, raw.writes.size)
        assertEquals("new-encrypted-rules", tx.read("rules", raw::read))
    }

    @Test fun falseCommitStillMutatesMemoryButRollbackRestoresRawValuesAndAbsence() {
        val original = mapOf("rules" to "old-rules", "audit" to "existing-audit")
        val raw = FakePreferences(original)
        val tx = RawPreferenceRollback()
        assertFalse(tx.replace(newState, raw::read) { raw.commit(it, raw.writes.isNotEmpty()) })
        assertEquals(listOf(newState, mapOf("rules" to "old-rules", "labels" to null)), raw.writes)
        assertEquals(original, raw.memory)
        assertEquals(original, raw.disk)
        assertNull(tx.read("labels", raw::read))
    }

    @Test fun failedRollbackCannotLeaveImportedRulesEffectiveEvenWhenMemoryRemainsChanged() {
        val original = mapOf("rules" to "old-rules", "labels" to "old-labels")
        val raw = FakePreferences(original)
        val tx = RawPreferenceRollback()
        var attempt = 0
        assertFalse(tx.replace(newState, raw::read) {
            if (++attempt == 1) raw.commit(it, false)
            else throw IllegalStateException("forced rollback failure")
        })
        assertEquals(newState, raw.memory)
        assertEquals("old-rules", tx.read("rules", raw::read))
        assertEquals("old-labels", tx.read("labels", raw::read))
        assertEquals(original, raw.disk)

        // A new valid rule edit commits alongside any unresolved rollback values;
        // it cannot accidentally persist the refused import's labels.
        assertTrue(tx.replace(mapOf("rules" to "later-valid-rules"), raw::read) {
            raw.commit(it, true)
        })
        assertEquals("later-valid-rules", tx.read("rules", raw::read))
        assertEquals("old-labels", tx.read("labels", raw::read))
        assertEquals(mapOf("rules" to "later-valid-rules", "labels" to "old-labels"), raw.disk)
    }

    @Test fun exceptionAfterPublishingIsAlsoRolledBack() {
        val original = mapOf("rules" to "old-rules", "labels" to "old-labels")
        val raw = FakePreferences(original)
        val tx = RawPreferenceRollback()
        assertFalse(tx.replace(newState, raw::read) {
            if (raw.writes.isEmpty()) {
                raw.commit(it, false)
                throw IllegalStateException("forced exception")
            }
            raw.commit(it, true)
        })
        assertEquals(original, raw.memory)
        assertEquals(original, raw.disk)
    }
}
