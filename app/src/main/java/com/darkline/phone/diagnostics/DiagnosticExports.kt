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
import java.util.UUID
import kotlin.math.roundToInt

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
internal data class MailTarget(val label: String, val component: ComponentName)

internal object DiagnosticExports {
    private const val TTL_MS = 24 * 60 * 60 * 1000L
    private const val MAX_REPORTS = 5
    private val reportName = Regex("""diag-[0-9a-f-]{36}\.zip""")
    private fun directory(context: Context) = File(context.cacheDir, "darkline-diagnostics/share")

    @Synchronized fun clean(context: Context, reserveOne: Boolean = false) {
        val folder = directory(context)
        val now = System.currentTimeMillis()
        val known = folder.listFiles()?.filter { it.isFile && reportName.matches(it.name) }.orEmpty()
        known.filter { now - it.lastModified() !in 0L..TTL_MS }.forEach { it.delete() }
        known.filter { it.exists() }.sortedByDescending { it.lastModified() }
            .drop(if (reserveOne) MAX_REPORTS - 1 else MAX_REPORTS).forEach { it.delete() }
        folder.listFiles()?.filter { it.isFile && it.name.startsWith("temp-") &&
            now - it.lastModified() !in 0L..TTL_MS }?.forEach { it.delete() }
    }

    @Synchronized fun create(context: Context, payload: ExportPayload): File {
        require(DiagnosticPrivacy.safeId(payload.reportId) != null)
        clean(context, reserveOne = true)
        val folder = directory(context)
        require(folder.isDirectory || folder.mkdirs())
        val stage = File.createTempFile("temp-", ".zip", folder)
        // Every separately confirmed export gets its own URI; no older shared artifact is overwritten.
        val result = File(folder, "diag-" + UUID.randomUUID().toString() + ".zip")
        try {
            stage.outputStream().buffered().use { stream ->
                DiagnosticZip.write(stream, payload.exactPreview, payload.screenshotPng)
            }
            if (!stage.renameTo(result)) throw IOException("Cannot finalize report")
            return result
        } finally { stage.delete() }
    }

    fun uri(context: Context, file: File): Uri {
        require(file.parentFile?.canonicalFile == directory(context).canonicalFile &&
            reportName.matches(file.name) && file.isFile)
        return FileProvider.getUriForFile(context, context.packageName + ".diagnostics", file)
    }

    fun copyToDocument(context: Context, source: File, destination: Uri) {
        require(destination.scheme == "content")
        require(source.parentFile?.canonicalFile == directory(context).canonicalFile &&
            reportName.matches(source.name) && source.isFile)
        context.contentResolver.openOutputStream(destination, "wt")?.use { output ->
            source.inputStream().use { it.copyTo(output) }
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

    /** User has already reviewed the exact payload and chosen this explicit client.
     * The client, not DarkLine, controls sending and offline delivery. */
    fun mailIntent(context: Context, target: MailTarget, file: File, rawRecipient: String, reportId: String): Intent {
        require(DiagnosticPrivacy.safeId(reportId) != null)
        val recipient = requireNotNull(DiagnosticPrivacy.supportAddress(rawRecipient))
        require(mailTargets(context).any { it.component == target.component })
        val uri = uri(context, file)
        return Intent(Intent.ACTION_SEND).setType("application/zip").setComponent(target.component)
            .putExtra(Intent.EXTRA_EMAIL, arrayOf(recipient))
            .putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.diagnostics_email_subject, reportId))
            .putExtra(Intent.EXTRA_TEXT, context.getString(R.string.diagnostics_email_body))
            .putExtra(Intent.EXTRA_STREAM, uri)
            .apply {
                clipData = ClipData.newUri(context.contentResolver, "diagnostic.zip", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
    }
}
