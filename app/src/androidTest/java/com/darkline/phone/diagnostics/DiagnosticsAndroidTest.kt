// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.diagnostics

import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Build
import android.view.WindowManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.R
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.Rule
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.zip.ZipInputStream

@RunWith(AndroidJUnit4::class)
class DiagnosticsAndroidTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private fun disposableOnly() = assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))

    @Test fun productionActivityOpensAndProtectsPreview() {
        disposableOnly()
        ActivityScenario.launch(DiagnosticsActivity::class.java).use { scenario ->
            scenario.onActivity {
                assertTrue(it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            }
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            // UiAutomation's active accessibility window is not guaranteed to expose
            // FLAG_SECURE content. Inspect the actual onscreen production Compose tree,
            // without disabling secure capture or providing a test-only screen.
            compose.onNodeWithText(context.getString(R.string.diagnostics_title)).assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.diagnostics_privacy)).assertIsDisplayed()
            val review = context.getString(R.string.diagnostics_show_preview)
            val zip = context.getString(R.string.diagnostics_save_zip)
            val email = context.getString(R.string.diagnostics_compose_mail)
            compose.waitUntil(10_000L) { compose.onAllNodes(androidx.compose.ui.test.hasText(review)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(zip).performScrollTo().assertIsNotEnabled()
            compose.onNodeWithText(email).assertIsNotEnabled()
            compose.onNodeWithText(review).performScrollTo().performClick()
            compose.onNodeWithText(zip).performScrollTo().assertIsEnabled()
            assertTrue("Approved test-report destination must be available",
                DiagnosticConsent.mailAllowed(DiagnosticPreferences(context).supportEmail))
            run {
                val continueText = context.getString(R.string.diagnostics_continue)
                val consentText = context.getString(R.string.diagnostics_consent_check)
                val ownDataText = context.getString(R.string.diagnostics_test_data_check)
                repeat(2) {
                    compose.onNodeWithText(email).performScrollTo().assertIsEnabled().performClick()
                    compose.onNodeWithText(context.getString(R.string.diagnostics_consent_title)).assertIsDisplayed()
                    compose.onNodeWithText(continueText).assertIsNotEnabled()
                    compose.onNodeWithText(consentText).performScrollTo().performClick()
                    compose.onNodeWithText(continueText).assertIsNotEnabled()
                    compose.onNodeWithText(ownDataText).performScrollTo().performClick()
                    compose.onNodeWithText(continueText).assertIsEnabled()
                    compose.onNodeWithText(consentText).performScrollTo().performClick()
                    compose.onNodeWithText(continueText).assertIsNotEnabled()
                    // Never click through to another mail application in acceptance tests.
                    compose.onNodeWithText(context.getString(R.string.diagnostics_cancel)).performClick()
                }
            }
            compose.onNodeWithText(context.getString(R.string.diagnostics_hide_preview)).performScrollTo().performClick()
            compose.onNodeWithText(zip).performScrollTo().assertIsNotEnabled()
            scenario.onActivity {
                assertTrue("Secure preview remains protected",
                    it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            }
        }
    }

    @Test fun actualPrivateProviderCarriesOnlyReviewedZip() {
        disposableOnly()
        val json = DiagnosticsCollector.collect(context, ReportOrigin.MANUAL, null).put("screenshot_attached", false)
        val id = json.getString("report_id")
        val report = json.toString(2)
        val reviewed = ExportPayload(id, report, null)
        val file = DiagnosticExports.create(context, reviewed)
        val outside = File(context.filesDir, "synthetic-diagnostic-outside-" + id)
        try {
            val uri = DiagnosticExports.uri(context, file)
            assertEquals(context.packageName + ".diagnostics", uri.authority)
            assertEquals("content", uri.scheme)
            @Suppress("DEPRECATION")
            val info = context.packageManager.resolveContentProvider(uri.authority!!, PackageManager.GET_META_DATA)!!
            assertFalse(info.exported)
            assertTrue(info.grantUriPermissions)
            val members = mutableListOf<String>()
            context.contentResolver.openInputStream(uri)!!.use { input ->
                ZipInputStream(input).use { zip ->
                    assertEquals("report.json", zip.nextEntry.name)
                    members += zip.readBytes().toString(Charsets.UTF_8)
                    assertNull(zip.nextEntry)
                }
            }
            assertEquals(listOf(report), members)
            assertTrue(DiagnosticExports.fileMatchesPayload(file, reviewed))
            assertFalse(DiagnosticExports.fileMatchesPayload(file, reviewed.copy(exactPreview = report + " ")))
            assertThrows(IllegalArgumentException::class.java) {
                DiagnosticExports.create(context, reviewed.copy(reportId = UUID.randomUUID().toString()))
            }
            outside.writeText("synthetic")
            assertThrows(IllegalArgumentException::class.java) {
                FileProvider.getUriForFile(context, uri.authority!!, outside)
            }
            val actual = org.json.JSONObject(report).put("screenshot_attached", false)
            val payload = ExportPayload(actual.getString("report_id"), actual.toString(), null)
            val recipient = DiagnosticPrivacy.DEFAULT_SUPPORT_EMAIL
            val receipt = requireNotNull(DiagnosticConsent.accept(payload, recipient, true, true, System.currentTimeMillis()))
            assertThrows(IllegalArgumentException::class.java) {
                DiagnosticExports.mailIntent(context, MailTarget("synthetic invalid client",
                    ComponentName("example.invalid", "example.invalid.Client")), file,
                    recipient, payload, receipt)
            }
            assertThrows(IllegalArgumentException::class.java) {
                DiagnosticExports.mailIntent(context, MailTarget("synthetic invalid client",
                    ComponentName("example.invalid", "example.invalid.Client")), file,
                    "support@example.test", payload, receipt)
            }
        } finally { file.delete(); outside.delete() }
    }

    @Test fun crashMarkerRoundTripAndExplicitDiscard() {
        disposableOnly()
        // Do not overwrite any prior diagnostic report, even on an emulator.
        assumeTrue(DiagnosticCrashStore.read(context) == null)
        val id = UUID.randomUUID().toString()
        val crash = CrashRecord(id, System.currentTimeMillis(), true,
            listOf(SafeFailure("NullPointerException",
                listOf(SafeFrame("com.darkline.phone.ui.MainActivity", "onCreate", 42)))),
            listOf(Breadcrumb(DiagnosticEvent.HOME, System.currentTimeMillis())))
        try {
            DiagnosticCrashStore.write(context, crash)
            assertEquals(id, DiagnosticCrashStore.read(context)?.id)
            DiagnosticCrashStore.discard(context, UUID.randomUUID().toString())
            assertEquals(id, DiagnosticCrashStore.read(context)?.id)
            DiagnosticCrashStore.discard(context, id)
            assertNull(DiagnosticCrashStore.read(context))
        } finally { DiagnosticCrashStore.discard(context, id) }
    }

    @Test fun durableJournalRoundTripRotationExpiryAndCorruption() {
        disposableOnly()
        val path = File(context.noBackupFilesDir, "diagnostic-test-" + UUID.randomUUID())
        val store = DiagnosticJournalStore(path)
        val now = System.currentTimeMillis()
        val events = (1..DiagnosticPrivacy.MAX_EVENTS + 15).map { i ->
            Breadcrumb(DiagnosticEvent.CONTACT_SAVE, now, sequence = i,
                stage = DiagnosticStage.RESULT, outcome = DiagnosticOutcome.FAILED,
                failure = DiagnosticPrivacy.compactFailure(IllegalArgumentException("private@example.test")))
        }
        try {
            store.write(JournalSnapshot(now, events))
            val restored = requireNotNull(DiagnosticJournalStore(path).read(now))
            assertEquals(events.takeLast(DiagnosticPrivacy.MAX_EVENTS), restored.events)
            assertFalse(path.readText().contains("private@example.test"))
            store.write(JournalSnapshot(now, listOf(events.last())))
            assertEquals(listOf(events.last()), store.read(now)?.events)
            assertNull(store.read(now + DiagnosticJournalStore.RETENTION_MS + 1))
            assertFalse(path.exists())
            path.writeText("not-a-journal")
            assertNull(store.read(now))
            assertFalse(path.exists())
        } finally { store.clear() }
    }

    @Test fun handledFailureRecordsSelectedActionAndSafeProviderError() {
        disposableOnly()
        val previous = DiagnosticRuntime.breadcrumbs().lastOrNull()?.sequence ?: 0
        DiagnosticRuntime.handledUiFailure(R.string.ui_call_unavailable)
        DiagnosticRuntime.handledUiFailure(R.string.ui_call_unavailable, DiagnosticStage.DISPATCH)
        val cause = IllegalArgumentException("fixture@example.test 12025550100")
        val trace = DiagnosticRuntime.operation(DiagnosticEvent.CONTACT_SAVE)
        trace.mark(DiagnosticStage.WRITE, DiagnosticOutcome.FAILED, DiagnosticReason.INCOMPATIBLE, failure = cause)
        val recent = DiagnosticRuntime.breadcrumbs().filter { (it.sequence ?: 0) > previous }
        val ui = recent.filter { it.event == DiagnosticEvent.UI_CALL_UNAVAILABLE }
        assertEquals(listOf(DiagnosticStage.RESULT, DiagnosticStage.DISPATCH), ui.map { it.stage })
        assertEquals("IllegalArgumentException", recent.last { it.event == DiagnosticEvent.CONTACT_SAVE }.failure?.kind)
        val exported = DiagnosticsCollector.collect(context, ReportOrigin.HANDLED_ERROR, null).toString(2)
        assertTrue(exported.contains("UI_CALL_UNAVAILABLE")); assertTrue(exported.contains("IllegalArgumentException"))
        assertFalse(exported.contains("fixture@example.test")); assertFalse(exported.contains("12025550100"))
    }

    @Test fun collectorDoesNotExposeSensitiveIdentifiers() {
        disposableOnly()
        // Exercise actual Android regex compilation/masking, not only the host JVM.
        // A full-description fail-closed fallback alone must not satisfy this gate.
        val description = DiagnosticPrivacy.redactDescription("Synthetic keypad froze. " +
            "password is fixture-secret; пароль это synthetic-russian; " +
            "test@example.test; +12025550100; https://example.test/private")
        assertTrue(description.contains("Synthetic keypad froze"))
        assertTrue(description.contains("[redacted]"))
        for (secret in listOf("fixture-secret", "synthetic-russian", "test@example.test",
            "12025550100", "example.test/private")) assertFalse(description.contains(secret))
        assertEquals(DiagnosticPrivacy.DEFAULT_SUPPORT_EMAIL,
            DiagnosticPrivacy.supportAddress(DiagnosticPrivacy.DEFAULT_SUPPORT_EMAIL))
        val info = DiagnosticsCollector.collect(context, ReportOrigin.MANUAL, null)
        assertEquals("darkline-diagnostics-v1", info.getString("schema"))
        assertTrue(info.has("report_id"))
        assertFalse(info.has("crash"))
        assertEquals(setOf("hardware", "active_subscriptions_count", "modem_count", "dialer_role", "screening_role"),
            info.getJSONObject("telephony").keys().asSequence().toSet())
        assertFalse(info.getJSONObject("device").has("serial"))
        assertFalse(info.getJSONObject("device").has("android_id"))
    }
}
