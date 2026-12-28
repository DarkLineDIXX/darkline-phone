// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.diagnostics

import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.CancellationException

/** A cancelled collection must not become a partial report. Genuine failures may retry. */
internal fun <T> collectDiagnosticWithFallback(collect: () -> T, minimal: () -> T): T =
    try { collect() }
    catch (cancel: CancellationException) { throw cancel }
    catch (_: Exception) { minimal() }

internal object DiagnosticConsent {
    const val DOCUMENT_ID = "DP-DIAG-6"
    const val REVISION = 6
    const val REVISION_DATE = "2026-12-28"
    // The immutable document bytes are pinned for the limited voluntary test-only route.
    // A new revision requires a new consent identifier and review.
    const val DOCUMENT_URL = "https://github.com/DarkLineDIXX/darkline-phone/blob/54e03568967d4842d0fb9cfe157359589201daeb/docs/legal/diagnostics-consent-v6.md"
    const val DOCUMENT_SHA256 = "0672860de983a004b351ec758dbf97bc00ea63c99fb7ba23d0931feb4cac0568"
    // Owner authorized Outlook for declared voluntary test reports only; this is not legal clearance.
    // No build flag, preference or startup acknowledgement can change this policy.
    const val EXTERNAL_MAIL_AVAILABLE = true

    fun mailAllowed(recipient: String, approved: Boolean = EXTERNAL_MAIL_AVAILABLE): Boolean =
        approved && DiagnosticPrivacy.supportAddress(recipient) == DiagnosticPrivacy.DEFAULT_SUPPORT_EMAIL

    fun accept(payload: ExportPayload, recipient: String, checked: Boolean, ownDataOnly: Boolean,
               now: Long = System.currentTimeMillis()): DiagnosticConsentReceipt? =
        if (!mailAllowed(recipient)) null else DiagnosticConsentReceipt.issue(payload, recipient, checked, ownDataOnly, now)
}

/** In-memory evidence for the exact payload, destination and decision, not an electronic signature.
 * The digest is only used locally to prevent stale consent; it is not added to the email or ZIP. */
internal class DiagnosticConsentReceipt private constructor(
    val reportId: String,
    val recipient: String,
    val acceptedAtUtc: String,
    val includesCrash: Boolean,
    val includesDescription: Boolean,
    val includesScreenshot: Boolean,
    private val fingerprint: ByteArray,
) {
    fun matches(payload: ExportPayload, recipient: String): Boolean =
        reportId == payload.reportId && this.recipient == recipient &&
            MessageDigest.isEqual(fingerprint, digest(payload))

    /** Only stable, allowlisted metadata, never report content or account/device identifiers. */
    fun evidence(): String = buildString {
        appendLine("Consent: ${DiagnosticConsent.DOCUMENT_ID}; revision: ${DiagnosticConsent.REVISION}; revision date: ${DiagnosticConsent.REVISION_DATE}")
        appendLine("Document: ${DiagnosticConsent.DOCUMENT_URL}")
        appendLine("Document SHA-256: ${DiagnosticConsent.DOCUMENT_SHA256}")
        appendLine("Accepted (device time, UTC): $acceptedAtUtc")
        appendLine("Report ID: $reportId")
        appendLine("Destination: $recipient")
        appendLine("Voluntary test report; sender affirmed synthetic test examples, own minimal data/technical information only, no third-party personal data.")
        append("Scope: device/app diagnostics; crash=$includesCrash; description=$includesDescription; screenshot=$includesScreenshot")
    }

    companion object {
        internal fun issue(payload: ExportPayload, recipient: String, checked: Boolean, ownDataOnly: Boolean,
                           now: Long): DiagnosticConsentReceipt? {
            if (!checked || !ownDataOnly || now <= 0L || now != DiagnosticPrivacy.time(now) ||
                DiagnosticPrivacy.safeId(payload.reportId) == null ||
                DiagnosticPrivacy.supportAddress(recipient) != recipient ||
                recipient != DiagnosticPrivacy.DEFAULT_SUPPORT_EMAIL) return null
            if (payload.exactPreview.toByteArray(Charsets.UTF_8).size !in 1..DiagnosticPrivacy.MAX_TEXT_BYTES ||
                payload.screenshotPng?.size?.let { it !in 1..DiagnosticPrivacy.MAX_SCREENSHOT_BYTES } == true) return null
            return runCatching {
                val report = JSONObject(payload.exactPreview)
                require(report.optString("schema") == "darkline-diagnostics-v1")
                require(report.optString("report_id") == payload.reportId)
                require(report.getBoolean("screenshot_attached") == (payload.screenshotPng != null))
                DiagnosticConsentReceipt(payload.reportId, recipient, Instant.ofEpochMilli(now).toString(),
                    report.has("crash"), report.has("user_description"), payload.screenshotPng != null, digest(payload))
            }.getOrNull()
        }

        private fun digest(payload: ExportPayload): ByteArray = MessageDigest.getInstance("SHA-256").run {
            update(payload.exactPreview.toByteArray(Charsets.UTF_8))
            update(0.toByte())
            payload.screenshotPng?.let { update(it) }
            digest()
        }
    }
}
