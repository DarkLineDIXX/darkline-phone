// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.diagnostics

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.zip.ZipInputStream

class DiagnosticPrivacyTest {
    @Test fun rawExceptionsAndUnknownStackIdentifiersNeverExport() {
        val privateText = "person@example.test +12025550100 password=secret-stub"
        val exception = IllegalStateException(privateText).apply {
            stackTrace = arrayOf(
                StackTraceElement("com.darkline.phone.ui.PhoneHomeKt", "onCreate", privateText, 55),
                StackTraceElement("com.darkline.phone.ui.CustomPrivateUser", "customSecret", privateText, 22),
                StackTraceElement("thirdparty." + privateText, privateText, privateText, 10),
            )
        }
        val crash = CrashRecord(UUID.randomUUID().toString(), 1L, true,
            DiagnosticPrivacy.failureChain(exception), listOf(Breadcrumb(DiagnosticEvent.HOME, 1L)))
        val raw = DiagnosticPrivacy.crashJson(crash).toString()
        for (secret in listOf("person@example.test", "12025550100", "secret-stub", "CustomPrivateUser", "customSecret", "thirdparty"))
            assertFalse(raw.contains(secret))
        assertTrue(raw.contains("com.darkline.phone.ui.PhoneHome"))
        assertTrue(raw.contains("IllegalStateException"))
        assertTrue(raw.contains("onCreate"))
        assertTrue(raw.contains("55"))
        val parsed = DiagnosticPrivacy.parseCrash(raw)!!
        assertEquals(crash.id, parsed.id)
        assertEquals(crash.failures, parsed.failures)
    }

    @Test fun verifierCauseAndHandledFrameAreSafeAndSpecific() {
        val hidden = "synthetic name +12025550100 fixture@example.test"
        val error = VerifyError(hidden).apply {
            stackTrace = arrayOf(StackTraceElement("com.darkline.phone.ui.MainActivity", "onCreate", hidden, 91))
            initCause(NoClassDefFoundError(hidden))
        }
        val chain = DiagnosticPrivacy.failureChain(error)
        assertEquals(listOf("VerifyError", "NoClassDefFoundError"), chain.map { it.kind })
        assertEquals("com.darkline.phone.ui.MainActivity", chain.first().frames.first().component)
        val event = Breadcrumb(DiagnosticEvent.CONTACT_SAVE, 2L, failure = DiagnosticPrivacy.compactFailure(error))
        val events = DiagnosticPrivacy.eventArray(listOf(event))
        assertEquals(event, DiagnosticPrivacy.parseEvents(events).single())
        val raw = events.toString()
        assertTrue(raw.contains("VerifyError")); assertTrue(raw.contains("91"))
        assertFalse(raw.contains(hidden)); assertFalse(raw.contains("12025550100")); assertFalse(raw.contains("fixture@example.test"))
    }

    @Test fun enhancedTraceStillFitsReviewedExportBudget() {
        val frame = SafeFrame("com.darkline.phone.contactdetail.InternalContactEditor", "appendCreatedPhoto", 100_000)
        val failure = SafeFailure("OperationApplicationException", listOf(frame))
        val events = (1..DiagnosticPrivacy.MAX_EVENTS).map { i ->
            Breadcrumb(DiagnosticEvent.CONTACT_OPTIONAL_GROUP, 1798454557594L, i, Int.MAX_VALUE,
                599_999L, DiagnosticStage.RESULT, DiagnosticOutcome.FAILED, DiagnosticReason.INTEGRITY_FAILED,
                DiagnosticRoute.BLUETOOTH, DiagnosticVolume.NONZERO, DiagnosticSource.REFERENCE_RU,
                DiagnosticPrivacy.MAX_EVENT_COUNT, true, failure)
        }
        val cause = SafeFailure("VerifyError", List(DiagnosticPrivacy.MAX_FRAMES) { frame })
        val crash = CrashRecord(UUID.randomUUID().toString(), 1798454557594L, true,
            List(DiagnosticPrivacy.MAX_FAILURES) { cause }, events)
        val raw = DiagnosticPrivacy.boundedReport(JSONObject().put("events", DiagnosticPrivacy.eventArray(events))
            .put("crash", DiagnosticPrivacy.crashJson(crash)))
        assertEquals(DiagnosticPrivacy.MAX_EVENTS, raw.getJSONArray("events").let { it.getJSONObject(it.length()-1).getInt("sequence") })
        assertEquals(DiagnosticPrivacy.MAX_FAILURES, raw.getJSONObject("crash").getJSONArray("failures").length())
        raw.put("user_description", "测".repeat(2000))
        DiagnosticZip.write(ByteArrayOutputStream(), raw.toString(2), null)
    }

    @Test fun malformedCrashDoesNotPassThroughUnknownText() {
        val id = UUID.randomUUID().toString()
        val raw = JSONObject().put("crash_id", id).put("time_unix_ms", 5).put("main_thread", true)
            .put("failures", org.json.JSONArray().put(JSONObject().put("kind", "email@example.test")
                .put("frames", org.json.JSONArray().put(JSONObject()
                    .put("component", "com.darkline.phone.ui.NotARealClass")
                    .put("method", "password123").put("line", 99999999)))))
            .put("events", org.json.JSONArray().put(JSONObject().put("event", "name").put("time_unix_ms", 5)))
            .toString()
        val parsed = DiagnosticPrivacy.parseCrash(raw)!!
        val safe = DiagnosticPrivacy.crashJson(parsed).toString()
        assertFalse(safe.contains("email@example.test"))
        assertFalse(safe.contains("NotARealClass"))
        assertFalse(safe.contains("password123"))
        assertFalse(safe.contains("99999999"))
        assertTrue(parsed.events.isEmpty())
        assertNull(DiagnosticPrivacy.parseCrash("{}"))
    }

    @Test fun structuredBreadcrumbRoundTripAndBoundedReport() {
        val events = (1..(DiagnosticPrivacy.MAX_EVENTS + 8)).map { i ->
            Breadcrumb(DiagnosticEvent.NOISE_REFERENCE_PLAYBACK, 1798454557594L,
                sequence = i, operation = 1, elapsedMs = 599_999L,
                stage = DiagnosticStage.RESULT, outcome = DiagnosticOutcome.FAILED,
                reason = DiagnosticReason.AUDIO_FOCUS_DENIED, route = DiagnosticRoute.BLUETOOTH,
                volume = DiagnosticVolume.NONZERO, source = DiagnosticSource.REFERENCE_RU,
                count = DiagnosticPrivacy.MAX_EVENT_COUNT, capability = true)
        }
        val frames = List(DiagnosticPrivacy.MAX_FRAMES) {
            SafeFrame("com.darkline.phone.media.NoisePreviewScreen", "onCreate", 100_000)
        }
        val failures = List(DiagnosticPrivacy.MAX_FAILURES) { SafeFailure("IllegalStateException", frames) }
        val crash = CrashRecord(UUID.randomUUID().toString(), 1798454557594L, true, failures, events)
        val rawCrash = DiagnosticPrivacy.crashJson(crash)
        val parsed = requireNotNull(DiagnosticPrivacy.parseCrash(rawCrash.toString()))
        assertEquals(events.takeLast(DiagnosticPrivacy.MAX_CRASH_EVENTS), parsed.events)
        val formatted = DiagnosticPrivacy.boundedReport(JSONObject().put("schema", "darkline-diagnostics-v1")
            .put("events", DiagnosticPrivacy.eventArray(events)).put("crash", rawCrash))
            .put("user_description", "测".repeat(2000))
            // Allow extra space for device facts, permissions, consent metadata and ids.
            .put("synthetic_reserved_metadata", "x".repeat(3000)).toString(2)
        assertTrue(formatted.toByteArray(Charsets.UTF_8).size <= DiagnosticPrivacy.MAX_TEXT_BYTES)
        DiagnosticZip.write(ByteArrayOutputStream(), formatted, null)
    }

    @Test fun unknownTraceFieldsAndCoercibleStringsCannotEscapePersistedMarker() {
        val fixture = JSONObject().put("event", "NOISE_REFERENCE_PLAYBACK")
            .put("time_unix_ms", 4L).put("sequence", "123").put("operation", -1)
            .put("elapsed_ms", 9_000_000L).put("stage", "START").put("outcome", "FAILED")
            .put("reason", "alice@example.test").put("source", "private content")
            .put("route", "BLUETOOTH").put("volume", "NONZERO").put("count", 9000)
            .put("capability", "true").put("private_number", "+12025550100")
        val original = CrashRecord(UUID.randomUUID().toString(), 3L, false,
            listOf(SafeFailure("IllegalStateException", emptyList())), emptyList())
        val raw = DiagnosticPrivacy.crashJson(original)
            .put("events", org.json.JSONArray().put(fixture)).toString()
        val sanitized = requireNotNull(DiagnosticPrivacy.parseCrash(raw))
        val event = sanitized.events.single()
        assertEquals(DiagnosticStage.START, event.stage)
        assertEquals(DiagnosticOutcome.FAILED, event.outcome)
        assertEquals(DiagnosticRoute.BLUETOOTH, event.route)
        assertEquals(DiagnosticVolume.NONZERO, event.volume)
        assertNull(event.reason); assertNull(event.source); assertNull(event.sequence)
        assertNull(event.operation); assertNull(event.elapsedMs); assertNull(event.count); assertNull(event.capability)
        val safe = DiagnosticPrivacy.crashJson(sanitized).toString()
        assertFalse(safe.contains("alice@example.test")); assertFalse(safe.contains("private content"))
        assertFalse(safe.contains("12025550100")); assertFalse(safe.contains("private_number"))
    }

    @Test fun masksCommonIdentifiersFromExplicitDescription() {
        val safe = DiagnosticPrivacy.redactDescription("The keypad froze. " +
            "alice@example.test; +998 90 123 45 67; sip:user@example.test; https://example.test/private; " +
            "password=local-stub; API key: another-stub; password is phrase-stub; пароль это ru-stub; 192.168.1.23.")
        for (privateText in listOf("alice@example.test", "998 90 123", "user@example.test",
            "example.test/private", "local-stub", "another-stub", "phrase-stub", "ru-stub", "192.168.1.23"))
            assertFalse(privateText, safe.contains(privateText))
        assertTrue(safe.contains("keypad froze"))
        assertTrue(safe.contains("[redacted]"))
        assertTrue(DiagnosticPrivacy.redactDescription("a".repeat(3000)).length <= 2000)
        assertEquals("unknown", DiagnosticPrivacy.hardware("user@example.test"))
        assertEquals("unknown", DiagnosticPrivacy.hardware("998901234567"))
        assertEquals("Galaxy X 42", DiagnosticPrivacy.hardware("Galaxy X 42"))
    }

    @Test fun recipientIsSingleAddressWithoutInjection() {
        assertEquals("support@example.test", DiagnosticPrivacy.supportAddress(" support@example.test "))
        assertEquals("report_darklinedixx@outlook.com", DiagnosticPrivacy.DEFAULT_SUPPORT_EMAIL)
        assertEquals(DiagnosticPrivacy.DEFAULT_SUPPORT_EMAIL, DiagnosticPrivacy.supportAddress(DiagnosticPrivacy.DEFAULT_SUPPORT_EMAIL))
        assertEquals(DiagnosticPrivacy.DEFAULT_SUPPORT_EMAIL, DiagnosticPrivacy.effectiveSupportRecipient(null))
        assertEquals("alternate@example.test", DiagnosticPrivacy.effectiveSupportRecipient(" alternate@example.test "))
        assertEquals("", DiagnosticPrivacy.effectiveSupportRecipient(""))
        assertEquals("", DiagnosticPrivacy.effectiveSupportRecipient("invalid\nrecipient@example.test"))
        for (raw in listOf("support@example.test\nbcc:other@example.test", "a@test,b@test", "a@x", "", "x..y@example.test", "Other <support@example.test>"))
            assertNull(raw, DiagnosticPrivacy.supportAddress(raw))
    }

    @Test fun zipContainsOnlyExactReviewedPayloadAndOptionalPixels() {
        val reviewed = """{"report_id":"synthetic","description":"keypad froze"}"""
        fun unzip(image: ByteArray?): Map<String, ByteArray> {
            val out = ByteArrayOutputStream()
            DiagnosticZip.write(out, reviewed, image)
            val files = linkedMapOf<String, ByteArray>()
            ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    files[entry.name] = zip.readBytes()
                    zip.closeEntry()
                }
            }
            return files
        }
        val without = unzip(null)
        assertEquals(setOf("report.json"), without.keys)
        assertEquals(reviewed, without.getValue("report.json").toString(Charsets.UTF_8))
        val image = byteArrayOf(1, 2, 3)
        val with = unzip(image)
        assertEquals(setOf("report.json", "screenshot.png"), with.keys)
        assertArrayEquals(image, with.getValue("screenshot.png"))
    }

    @Test fun tooLargeZipRejected() {
        val out = ByteArrayOutputStream()
        assertThrows(IllegalArgumentException::class.java) {
            DiagnosticZip.write(out, "x".repeat(DiagnosticPrivacy.MAX_TEXT_BYTES + 1), null)
        }
        assertEquals(0, out.size())
    }

    @Test fun shakeNeedsThreeSeparatedPeaksAndCooldown() {
        val detector = ShakeDetector()
        assertFalse(detector.accept(3f, 0))
        for (n in 1..12) assertFalse(detector.accept(3f, n * 125L))
        detector.reset()
        assertFalse(detector.accept(2.5f, 2000))
        assertFalse(detector.accept(1f, 2020))
        assertFalse(detector.accept(2.3f, 2250))
        assertFalse(detector.accept(1f, 2300))
        assertTrue(detector.accept(2.8f, 2520))
        assertFalse(detector.accept(1f, 2580))
        assertFalse(detector.accept(3f, 3000))
        assertFalse(detector.accept(Float.NaN, 3001))
        assertFalse(detector.accept(3f, 8000))
    }

    @Test fun shakeResetAndSparsePeaksNeverTrigger() {
        val detector = ShakeDetector()
        assertFalse(detector.accept(3f, 1000))
        assertFalse(detector.accept(1f, 1200))
        assertFalse(detector.accept(3f, 5000))
        detector.reset()
        assertFalse(detector.accept(3f, 6000))
        assertFalse(detector.accept(1f, 6100))
        assertFalse(detector.accept(3f, 6200))
        detector.reset()
        assertFalse(detector.accept(3f, 6400))
    }
}
