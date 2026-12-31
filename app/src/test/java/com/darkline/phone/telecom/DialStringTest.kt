package com.darkline.phone.telecom

import org.junit.Assert.*
import org.junit.Test

class DialStringTest {
    @Test fun formattedNumbersAndShortCodes() {
        assertEquals("+998901234567", DialString.normalize("+998 (90) 123-45-67"))
        for (n in listOf("103","112","911","*100#","#31#123","123,45;90"))
            assertEquals(n,DialString.normalize(n))
    }
    @Test fun disallowsNavigableUrisControlsAndOverflow() {
        listOf("","+","tel:112","sip:user@example.org","http://host","123/45","123\n456","1".repeat(81),",123","++998")
            .forEach { assertNull(it,DialString.normalize(it)) }
    }
    @Test fun hiddenHandleNeverAppears() {
        assertNull(CallerText.number("1234",false))
        assertNull(CallerText.number(null,true))
        assertNull(CallerText.number(";1234",true))
    }
    @Test fun allowedNumberNeverDependsOnContactNameAndPresentationNeverUnmasks() {
        assertEquals(CallerIdentity("12025550100",null,null),
            CallerText.identity(CallerPresentation.Allowed,"12025550100",null,null,false))
        assertEquals(CallerIdentity("12025550100","Network",null),
            CallerText.identity(CallerPresentation.Allowed,"12025550100","", "Network",true))
        assertEquals(CallerIdentity("12025550100","Local","Local"),
            CallerText.identity(CallerPresentation.Allowed,"12025550100","Local","Network",true))
        assertEquals(CallerIdentity("12025550100",null,null),
            CallerText.identity(CallerPresentation.Allowed,"12025550100",null,"Secret",false))
        for (privatePresentation in listOf(CallerPresentation.Unknown,CallerPresentation.Restricted))
            assertEquals(CallerIdentity(null,null,null),CallerText.identity(privatePresentation,
                "12025550100","Saved","Network",true))
        assertEquals("12025550100",CallerText.lookupAddress("12025550100","tel"))
        assertNull(CallerText.lookupAddress("12025550100","sip"))
        assertNull(CallerText.lookupAddress("*100#","tel"))
    }
    @Test fun numbersAreNotSecretsOrControlSequences() {
        assertEquals("12025550100", CallerText.number("12025550100;1234",true))
        assertEquals("12025550100", CallerText.number("12025550100,1234",true))
        assertEquals("Test",CallerText.clean("Te\u202est\r\n",80))
        assertEquals(80,CallerText.clean("x".repeat(100),80)?.length)
    }
}
