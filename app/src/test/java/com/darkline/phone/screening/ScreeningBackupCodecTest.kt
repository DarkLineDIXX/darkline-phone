package com.darkline.phone.screening

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreeningBackupCodecTest {
    private val filteredNumber = """{"id":"example","label":"Example rule","action":"REJECT","target":"EXACT","pattern":"+12025550123"}"""

    @Test fun acceptsCurrentAndLegacyBackups() {
        assertTrue(ScreeningStore.validateRules("[$filteredNumber]"))
        assertTrue(ScreeningStore.validateRules("""{"version":1,"rules":[$filteredNumber],"labels":{"+12025550123":"Example label"}}"""))
    }

    @Test fun rejectsDuplicateIdsInvalidLabelsAndUnboundedMassReject() {
        assertFalse(ScreeningStore.validateRules("[$filteredNumber,$filteredNumber]"))
        assertFalse(ScreeningStore.validateRules("""{"version":1,"rules":[],"labels":{"not a number":"Example label"}}"""))
        assertFalse(ScreeningStore.validateRules("""[{"id":"example","label":"Example rule","action":"REJECT","target":"ANY"}]"""))
        assertFalse(ScreeningStore.validateRules("""{"version":2,"rules":[],"labels":{}}"""))
    }
}
