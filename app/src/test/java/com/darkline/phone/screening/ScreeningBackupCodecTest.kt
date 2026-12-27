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

    @Test fun malformedOptionalRestrictionsCannotWidenImportedRules() {
        for (field in listOf(
            """"schedule":null""",
            """"schedule":false""",
            """"schedule":{"start":"22:00","end":"07:00","days":["1"]}""",
            """"frequency":null""",
            "\"frequency\":\"3 calls\"",
            """"frequency":{"count":2.5,"minutes":15}""",
            """"account":null""",
            "\"account\":\"\"",
            "\"enabled\":\"false\"",
            """"enabled":null""",
        )) assertFalse(field, ScreeningStore.validateRules("[${filteredNumber.dropLast(1)},$field}]"))
        assertTrue(ScreeningStore.validateRules(
            "[${filteredNumber.dropLast(1)},\"enabled\":false,\"frequency\":{\"count\":3,\"minutes\":5}}]"
        ))
    }
}
