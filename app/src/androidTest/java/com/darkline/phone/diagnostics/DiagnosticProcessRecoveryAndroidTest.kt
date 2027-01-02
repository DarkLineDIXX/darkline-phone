// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.diagnostics

import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.darkline.phone.R
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** These two methods form an explicitly separated disposable-process fixture. */
@RunWith(AndroidJUnit4::class)
class DiagnosticProcessRecoveryAndroidTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val path get() = File(context.noBackupFilesDir, "diagnostic-journal-v1.json")
    private fun disposable() { assertTrue(Build.HARDWARE in setOf("ranchu", "goldfish")) }
    private fun waitFor(label: String, check: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 7000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (check()) return
            SystemClock.sleep(50)
        }
        assertTrue("Timed out: "+label, check())
    }

    @Test fun armJournalAndWaitForAtomicCheckpoint() {
        disposable()
        assertFalse("fixture must start with opt-in off", DiagnosticPreferences(context).crashEnabled)
        DiagnosticPreferences(context).crashEnabled = true
        DiagnosticRuntime.handledUiFailure(R.string.ui_quick_error)
        val synthetic = VerifyError("private-fixture@example.test +12025550100")
        DiagnosticRuntime.operation(DiagnosticEvent.CONTACT_SAVE).mark(
            DiagnosticStage.WRITE, DiagnosticOutcome.FAILED, DiagnosticReason.INCOMPATIBLE, failure = synthetic)
        // An explicit synthetic test may inspect only this fixture preference to
        // ensure asynchronous SharedPreferences.apply has reached disk before kill.
        waitFor("opt-in preference committed") {
            val pref = File(context.applicationInfo.dataDir, "shared_prefs/darkline_diagnostics.xml")
            runCatching { pref.readText().contains("name=\"crash_prompt\" value=\"true\"") }.getOrDefault(false)
        }
        waitFor("checkpoint contains both synthetic events") {
            runCatching {
                val events = DiagnosticPrivacy.parseEvents(JSONObject(path.readText()).getJSONArray("events"))
                events.any { it.event == DiagnosticEvent.UI_QUICK_FAILURE } &&
                    events.any { it.event == DiagnosticEvent.CONTACT_SAVE && it.failure?.kind == "VerifyError" }
            }.getOrDefault(false)
        }
        val raw = path.readText()
        assertFalse(raw.contains("private-fixture@example.test")); assertFalse(raw.contains("12025550100"))
    }

    @Test fun recoverPriorProcessAndDisable() {
        disposable()
        assertTrue("opt-in persisted across emulator process restart", DiagnosticPreferences(context).crashEnabled)
        waitFor("recovered prior process UI_QUICK_FAILURE") { DiagnosticRuntime.previousEvents().any { it.event == DiagnosticEvent.UI_QUICK_FAILURE } }
        val previous = DiagnosticRuntime.previousEvents()
        assertTrue("prior provider failure kind", previous.any { it.event == DiagnosticEvent.CONTACT_SAVE && it.failure?.kind == "VerifyError" })
        val report = DiagnosticsCollector.collect(context, ReportOrigin.MANUAL, null)
        val recovered = DiagnosticPrivacy.parseEvents(report.getJSONArray("previous_session_events"))
        assertTrue("report includes prior action", recovered.any { it.event == DiagnosticEvent.UI_QUICK_FAILURE })
        assertFalse(report.toString().contains("private-fixture@example.test"))
        // Test opt-out through the actual preferences setter and asynchronous production worker.
        DiagnosticPreferences(context).crashEnabled = false
        waitFor("opt-out cleared checkpoint") { !path.exists() }
        assertTrue(DiagnosticRuntime.previousEvents().isEmpty())
        assertFalse(DiagnosticsCollector.collect(context, ReportOrigin.MANUAL, null).has("previous_session_events"))
    }

    @Test fun armFatalCapture() {
        disposable()
        DiagnosticPreferences(context).crashEnabled = true
        DiagnosticCrashStore.discard(context)
        DiagnosticRuntime.stage(DiagnosticEvent.UI_EXPORT_FAILURE, DiagnosticStage.RESULT, DiagnosticOutcome.FAILED)
        waitFor("fatal capture opt-in committed to disk") {
            val pref = File(context.applicationInfo.dataDir, "shared_prefs/darkline_diagnostics.xml")
            runCatching { pref.readText().contains("name=\"crash_prompt\" value=\"true\"") }.getOrDefault(false)
        }
        waitFor("fatal capture checkpoint exists") {
            runCatching {
                DiagnosticPrivacy.parseEvents(JSONObject(path.readText()).getJSONArray("events"))
                    .any { it.event == DiagnosticEvent.UI_EXPORT_FAILURE }
            }.getOrDefault(false)
        }
    }

    @Test fun recoverFatalMarkerAndInspectExport() {
        disposable()
        try {
            val crash = requireNotNull(DiagnosticCrashStore.read(context))
            assertTrue(crash.failures.isNotEmpty())
            assertTrue(crash.events.any { it.event == DiagnosticEvent.CRASH })
            val report = DiagnosticsCollector.collect(context, ReportOrigin.CRASH, crash).put("screenshot_attached", false)
            val payload = ExportPayload(report.getString("report_id"), report.toString(2), null)
            val file = DiagnosticExports.create(context,payload)
            try {
                assertTrue(DiagnosticExports.fileMatchesPayload(file,payload))
                assertFalse(file.length() <= 0)
            } finally { file.delete() }
        } finally {
            DiagnosticCrashStore.discard(context)
            DiagnosticPreferences(context).crashEnabled = false
            waitFor("opt-out cleared checkpoint") { !path.exists() }
        }
    }
}
