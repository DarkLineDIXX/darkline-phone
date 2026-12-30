// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.debug

import org.junit.Assert.*
import org.junit.Test

class HiddenDebugCodeTest {
    @Test fun exactLocalSequenceOnly() {
        assertTrue(DebugLabCode.canOpen(DebugLabCode.VALUE,true))
        assertFalse(DebugLabCode.canOpen(DebugLabCode.VALUE,false))
        for (raw in listOf("", "12345678", "1234567890", "+123456789", " 123456789", "123456789 ", "123-456-789")) {
            assertFalse(DebugLabCode.matches(raw))
            assertFalse(DebugLabCode.canOpen(raw,true))
        }
    }
}
