// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.diagnostics

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.core.content.FileProvider
import com.darkline.phone.R
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.roundToInt
import org.json.JSONObject
import java.util.zip.ZipInputStream

/** Separate private provider: the update APK provider is unchanged. */
class DiagnosticsFileProvider : FileProvider()

internal data class UserImage(val preview: Bitmap, val png: ByteArray)

internal object DiagnosticImages {
    private const val MAX_SOURCE = 16 * 1024 * 1024
    private const val MAX_EDGE = 1280
    fun load(context: Context, uri: Uri): UserImage {
        require(uri.scheme == "content")
        val bytes = context.contentResolver.openInputStream(uri)?.use { boundedRead(it, MAX_SOURCE) }
            ?: throw IOException("Cannot open image")
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            require(!info.isAnimated && w in 1..16384 && h in 1..16384 && w.toLong() * h <= 100_000_000L)
            val scale = minOf(1.0, MAX_EDGE.toDouble() / maxOf(w, h))
            decoder.setTargetSize((w * scale).roundToInt().coerceAtLeast(1), (h * scale).roundToInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        // Re-encoding the decoded pixels drops original EXIF, filenames and provider metadata.
        val png = ByteArrayOutputStream().use { out ->
            require(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
            out.toByteArray()
        }
        require(png.size in 1..DiagnosticPrivacy.MAX_SCREENSHOT_BYTES)
        return UserImage(bitmap, png)
    }
}

internal data class ExportPayload(val reportId: String, val exactPreview: String, val screenshotPng: ByteArray?)
/** Match all reviewed bytes, not just the presence of an attachment or the report identifier. */
internal fun sameExportPayload(a: ExportPayload?, b: ExportPayload?): Boolean {
    if (a == null || b == null || a.reportId != b.reportId || a.exactPreview != b.exactPreview) return false
    val left = a.screenshotPng
    val right = b.screenshotPng
    return if (left == null || right == null) left == null && right == null else left.contentEquals(right)
}

internal data class MailTarget(val label: String, val component: ComponentName)

internal object DiagnosticExports {
    @Synchronized fun clean(context: Context) = DiagnosticCache.clean(context.cacheDir)

    @Synchronized fun create(context: Context, payload: ExportPayload): File {
        require(DiagnosticPrivacy.safeId(payload.reportId) != null)
        val report = JSONObject(payload.exactPreview)
        require(report.optString("schema") == "darkline-diagnostics-v1" &&
            report.optString("report_id") == payload.reportId &&
            report.getBoolean("screenshot_attached") == (payload.screenshotPng != null))
        return DiagnosticCache.create(context.cacheDir) { stream ->
            DiagnosticZip.write(stream, payload.exactPreview, payload.screenshotPng)
        }
    }

    fun uri(context: Context, file: File): Uri {
        val validated = DiagnosticCache.validateReport(context.cacheDir, file)
        return FileProvider.getUriForFile(context, context.packageName + ".diagnostics", validated)
    }

    @Synchronized fun copyToDocument(context: Context, source: File, destination: Uri) {
        require(destination.scheme == "content")
        val validated = DiagnosticCache.validateReport(context.cacheDir, source)
        context.contentResolver.openOutputStream(destination, "wt")?.use { output ->
            validated.inputStream().use { it.copyTo(output) }
        } ?: throw IOException("Cannot open destination")
    }

    /** Limit choices to apps that advertise both mailto and ZIP attachment handling. */
    @Suppress("DEPRECATION")
    fun mailTargets(context: Context): List<MailTarget> {
        val pm = context.packageManager
        val canMail = pm.queryIntentActivities(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")),
            PackageManager.MATCH_DEFAULT_ONLY).map { it.activityInfo.packageName }.toSet()
        if (canMail.isEmpty()) return emptyList()
        return pm.queryIntentActivities(Intent(Intent.ACTION_SEND).setType("application/zip"),
            PackageManager.MATCH_DEFAULT_ONLY)
            .filter { it.activityInfo.exported && it.activityInfo.packageName in canMail &&
                it.activityInfo.packageName != context.packageName }
            .map {
                MailTarget(it.loadLabel(pm).toString().take(150),
                    ComponentName(it.activityInfo.packageName, it.activityInfo.name))
            }.distinctBy { it.component }.sortedBy { it.label.lowercase() }.take(32)
    }

    internal fun fileMatchesPayload(file: File, payload: ExportPayload): Boolean = runCatching {
        ZipInputStream(file.inputStream().buffered()).use { zip ->
            if (zip.nextEntry?.name != "report.json") return@runCatching false
            if (!boundedRead(zip, DiagnosticPrivacy.MAX_TEXT_BYTES).contentEquals(payload.exactPreview.toByteArray(Charsets.UTF_8)))
                return@runCatching false
            val image = payload.screenshotPng
            if (image != null) {
                if (zip.nextEntry?.name != "screenshot.png") return@runCatching false
                if (!boundedRead(zip, DiagnosticPrivacy.MAX_SCREENSHOT_BYTES).contentEquals(image)) return@runCatching false
            }
            zip.nextEntry == null
        }
    }.getOrDefault(false)

    /** User has already reviewed the exact payload and chosen this explicit client.
     * The client, not DarkLine, controls sending and offline delivery. */
    fun mailIntent(context: Context, target: MailTarget, file: File, rawRecipient: String,
                   payload: ExportPayload, consent: DiagnosticConsentReceipt): Intent {
        val recipient = requireNotNull(DiagnosticPrivacy.supportAddress(rawRecipient))
        require(DiagnosticConsent.mailAllowed(recipient) && consent.matches(payload, recipient))
        val reportId = payload.reportId
        require(mailTargets(context).any { it.component == target.component })
        // Check the actual private ZIP, not merely a request bearing the same report ID.
        // Read bounded entries, require exact order and bytes, reject extra members.
        val verified = DiagnosticCache.validateReport(context.cacheDir, file)
        require(fileMatchesPayload(verified, payload))
        val uri = uri(context, verified)
        return Intent(Intent.ACTION_SEND).setType("application/zip").setComponent(target.component)
            .putExtra(Intent.EXTRA_EMAIL, arrayOf(recipient))
            .putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.diagnostics_email_subject, reportId))
            .putExtra(Intent.EXTRA_TEXT, context.getString(R.string.diagnostics_email_body) + "\n\n" +
                context.getString(R.string.diagnostics_test_data_check) + "\n" +
                context.getString(R.string.diagnostics_consent_check) + "\n" + consent.evidence())
            .putExtra(Intent.EXTRA_STREAM, uri)
            .apply {
                clipData = ClipData.newUri(context.contentResolver, "diagnostic.zip", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
    }
}
