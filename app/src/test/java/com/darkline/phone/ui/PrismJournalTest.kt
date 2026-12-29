// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.ui

import org.junit.Assert.*
import org.junit.Test

class PrismJournalTest {
    private fun call(id:Long,kind:CallKind,number:String?="+12025550100")=
        HistoryEvent(id,number,null,null,1700000000000L+id,0L,kind,null,"US",false)

    @Test fun blockedAndMissedNeverMerge(){
        val rows=listOf(call(4,CallKind.Missed),call(3,CallKind.Blocked),call(2,CallKind.Blocked),call(1,CallKind.Incoming))
        val groups=groupHistoryByDay(rows,"",null,"US",emptyMap()).single().groups
        assertEquals(2,groups.size)
        assertEquals(2,groups.single{it.latest.kind==CallKind.Blocked}.entries.size)
        assertTrue(groups.single{it.latest.kind!=CallKind.Blocked}.entries.none{it.kind==CallKind.Blocked})
    }
    @Test fun onlyBlockedNumbersCanBeHidden(){
        val blocked=call(1,CallKind.Blocked)
        assertNotNull(blockedNumberKey(blocked,"US"))
        assertNull(blockedNumberKey(call(2,CallKind.Missed),"US"))
        assertNull(blockedNumberKey(call(3,CallKind.Blocked,null),"US"))
        assertEquals(blockedNumberKey(blocked,"US"),blockedNumberKey(call(5,CallKind.Blocked),"US"))
        assertNotEquals(blockedEntryKey(blocked),blockedEntryKey(call(5,CallKind.Blocked)))
    }
    @Test fun slotLabelDoesNotDuplicateSim(){
        assertEquals("SIM 1 · Ucell",cleanDialAccountLabel(1,"SIM 1 · Ucell"))
        assertEquals("SIM 2 · Ucell",cleanDialAccountLabel(2,"Ucell"))
        assertEquals("Ucell",cleanDialAccountLabel(null,"Ucell"))
    }
}
