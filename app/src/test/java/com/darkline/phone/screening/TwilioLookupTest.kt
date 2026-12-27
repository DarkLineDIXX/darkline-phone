package com.darkline.phone.screening

import com.google.i18n.phonenumbers.PhoneNumberUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TwilioLookupTest {
    private val fakeSid = "SK" + "0".repeat(32)
    private val fakeSecret = "local-test-value-only"
    private val phoneNumbers = PhoneNumberUtil.getInstance()
    private fun example(country: String): String = phoneNumbers.format(
        phoneNumbers.getExampleNumber(country),
        PhoneNumberUtil.PhoneNumberFormat.E164,
    )

    @Test fun usCarriersOnlyInsteadOfAllNanpNumbers() {
        val us = example("US")
        assertEquals(us, TwilioLookup.canonicalUsNumber(us))
        assertNull(TwilioLookup.canonicalUsNumber(example("CA")))
        assertNull(TwilioLookup.canonicalUsNumber(example("UZ")))
        assertNull(TwilioLookup.canonicalUsNumber("5550123"))
    }

    @Test fun malformedQueriesNeverOpenANetworkConnection() {
        assertTrue(TwilioLookup.credentialsValid(fakeSid, fakeSecret))
        assertFalse(TwilioLookup.credentialsValid("AC" + "0".repeat(32), fakeSecret))
        assertFalse(TwilioLookup.credentialsValid(fakeSid, "bad\r\nInjected-Header"))
        assertEquals(TwilioLookup.Result.UnsupportedNumber, TwilioLookup.query(example("UZ"), fakeSid, fakeSecret))
        assertEquals(TwilioLookup.Result.CredentialsRejected, TwilioLookup.query(example("US"), "not-a-key", fakeSecret))
    }
    @Test fun callerNameIsTreatedAsAReportedLabelWithoutControlCharacters() {
        val us = example("US")
        val json = org.json.JSONObject().put("phone_number", us).put("country_code", "US")
            .put("valid", true).put("caller_name", org.json.JSONObject()
                .put("caller_name", "Example\u202e Business").put("caller_type", "BUSINESS"))
        assertEquals(TwilioLookup.Result.Found("Example Business", TwilioLookup.Kind.BUSINESS),
            TwilioLookup.parseResult(us, json.toString()))
        val differentNumber = us.dropLast(1) + if (us.last() == '0') '1' else '0'
        assertEquals(TwilioLookup.Result.Unavailable,
            TwilioLookup.parseResult(differentNumber, json.toString()))
        json.put("country_code", "CA")
        assertEquals(TwilioLookup.Result.UnsupportedNumber, TwilioLookup.parseResult(us, json.toString()))
    }

    @Test fun distinguishesMissingNameAndProviderFailure() {
        val us = example("US")
        val json = org.json.JSONObject().put("phone_number", us).put("country_code", "US")
            .put("valid", true).put("caller_name", org.json.JSONObject.NULL)
        assertEquals(TwilioLookup.Result.NoResult, TwilioLookup.parseResult(us, json.toString()))
        json.put("caller_name", org.json.JSONObject().put("caller_name", "Example").put("error_code", 60300))
        assertEquals(TwilioLookup.Result.Unavailable, TwilioLookup.parseResult(us, json.toString()))
    }
}
