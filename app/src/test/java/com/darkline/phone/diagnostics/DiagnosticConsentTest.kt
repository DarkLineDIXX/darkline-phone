// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.diagnostics

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class DiagnosticConsentTest {
    private val id = "c0a80100-0000-4000-8000-000000000001"
    private val recipient = DiagnosticPrivacy.DEFAULT_SUPPORT_EMAIL
    private val timestamp = 1798459200000L
    private fun payload(image: ByteArray? = null, description: Boolean = false, crash: Boolean = false): ExportPayload {
        val json = JSONObject().put("schema", "darkline-diagnostics-v1").put("report_id", id)
            .put("screenshot_attached", image != null)
        if (description) json.put("user_description", "synthetic description")
        if (crash) json.put("crash", JSONObject().put("synthetic", true))
        return ExportPayload(id, json.toString(), image)
    }

    @Test fun policyAndUncheckedConsentFailClosed() {
        assertFalse(DiagnosticConsent.mailAllowed(recipient, approved = false))
        assertTrue(DiagnosticConsent.mailAllowed(recipient, approved = true))
        assertTrue(DiagnosticConsent.mailAllowed(recipient))
        assertNotNull(DiagnosticConsent.accept(payload(), recipient, true, true, timestamp))
        assertFalse(DiagnosticConsent.mailAllowed("support@example.test", approved = true))
        assertFalse(DiagnosticConsent.mailAllowed("", approved = true))
        assertNull(DiagnosticConsentReceipt.issue(payload(), recipient, false, true, timestamp))
        assertNull(DiagnosticConsentReceipt.issue(payload(), recipient, true, false, timestamp))
        assertNull(DiagnosticConsent.accept(payload(), recipient, true, false, timestamp))
        assertNull(DiagnosticConsentReceipt.issue(payload(), "support@example.test", true, true, timestamp))
        assertNull(DiagnosticConsent.accept(payload(), recipient, false, true, timestamp))
    }

    @Test fun receiptBindsTextImageRecipientAndReport() {
        val image = byteArrayOf(1, 2, 3)
        val original = payload(image, description = true, crash = true)
        val receipt = requireNotNull(DiagnosticConsentReceipt.issue(original, recipient, true, true, timestamp))
        assertTrue(receipt.matches(original, recipient))
        assertTrue(receipt.matches(original.copy(screenshotPng = image.copyOf()), recipient))
        assertFalse(receipt.matches(original.copy(exactPreview = original.exactPreview + " "), recipient))
        assertFalse(receipt.matches(original.copy(screenshotPng = byteArrayOf(1, 2, 4)), recipient))
        assertFalse(receipt.matches(original.copy(screenshotPng = null), recipient))
        assertFalse(receipt.matches(original, "support@example.test"))
        assertFalse(receipt.matches(original.copy(reportId = "bad"), recipient))
        image[0] = 9
        assertFalse(receipt.matches(original, recipient))
    }

    @Test fun evidenceContainsOnlyScopeAndStableDecisionMetadata() {
        val receipt = requireNotNull(DiagnosticConsentReceipt.issue(payload(byteArrayOf(1), true, true),
            recipient, true, true, timestamp))
        assertTrue(receipt.evidence().contains("DP-DIAG-6; revision: 6; revision date: 2026-12-28"))
        assertTrue(receipt.evidence().contains(id))
        assertTrue(receipt.evidence().contains(receipt.acceptedAtUtc))
        assertTrue(receipt.evidence().contains(DiagnosticConsent.DOCUMENT_URL))
        assertTrue(receipt.evidence().contains(DiagnosticConsent.DOCUMENT_SHA256))
        assertTrue(DiagnosticConsent.DOCUMENT_URL.matches(Regex("https://github\\.com/DarkLineDIXX/darkline-phone/blob/[a-f0-9]{40}/docs/legal/diagnostics-consent-v6\\.md")))
        assertTrue(DiagnosticConsent.DOCUMENT_SHA256.matches(Regex("[a-f0-9]{64}")))
        assertTrue(receipt.evidence().contains("crash=true; description=true; screenshot=true"))
        assertFalse(receipt.evidence().contains("synthetic description"))
        val base = requireNotNull(DiagnosticConsentReceipt.issue(payload(), recipient, true, true, timestamp))
        assertTrue(base.evidence().contains("crash=false; description=false; screenshot=false"))
    }

    @Test fun invalidPayloadNeverProducesReceipt() {
        val valid = payload()
        assertNull(DiagnosticConsentReceipt.issue(valid, recipient, true, true, 0))
        assertNull(DiagnosticConsentReceipt.issue(valid, recipient, true, true, Long.MAX_VALUE))
        assertNull(DiagnosticConsentReceipt.issue(valid.copy(reportId = "bad"), recipient, true, true, timestamp))
        assertNull(DiagnosticConsentReceipt.issue(valid.copy(screenshotPng = byteArrayOf(1)), recipient, true, true, timestamp))
        assertNull(DiagnosticConsentReceipt.issue(valid.copy(exactPreview = "not JSON"), recipient, true, true, timestamp))
        assertNull(DiagnosticConsentReceipt.issue(valid.copy(exactPreview = "{}"), recipient, true, true, timestamp))
    }

    @Test fun collectorFallbackCanRetryAndCancellationEscapes() {
        assertEquals("full", collectDiagnosticWithFallback({ "full" }, { error("unused") }))
        assertEquals("limited", collectDiagnosticWithFallback({ error("failed") }, { "limited" }))
        assertThrows(IllegalStateException::class.java) {
            collectDiagnosticWithFallback({ error("failed") }, { error("fallback failed") })
        }
        assertEquals("retried", collectDiagnosticWithFallback({ "retried" }, { error("unused") }))
        assertThrows(CancellationException::class.java) {
            collectDiagnosticWithFallback({ throw CancellationException() }, { error("not permitted") })
        }
    }
    @Test fun reviewBindingIncludesActualScreenshotBytesAndReportIdentifier() {
        val original = payload(byteArrayOf(1, 2, 3), description = true)
        assertTrue(sameExportPayload(original, original.copy(screenshotPng = byteArrayOf(1, 2, 3))))
        assertFalse(sameExportPayload(original, original.copy(screenshotPng = byteArrayOf(1, 2, 4))))
        assertFalse(sameExportPayload(original, original.copy(screenshotPng = null)))
        assertFalse(sameExportPayload(original, original.copy(exactPreview = original.exactPreview + " ")))
        assertFalse(sameExportPayload(original, original.copy(reportId = "another")))
        assertFalse(sameExportPayload(null, original))
    }
}
