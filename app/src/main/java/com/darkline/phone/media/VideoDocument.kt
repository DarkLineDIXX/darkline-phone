// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.media

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.CancellationSignal
import android.content.res.AssetFileDescriptor

internal data class VideoDocumentInfo(val width: Int, val height: Int, val durationMs: Long? = null)

/** Open only the document returned by Android's document picker, never network/file schemes. */
internal fun openVideoDocument(context: Context, uri: Uri, signal: CancellationSignal? = null): AssetFileDescriptor? {
    if (!videoDocumentReferenceAllowed(uri.scheme, uri.authority)) return null
    return context.contentResolver.openAssetFileDescriptor(uri, "r", signal)
}

/** Off-main-thread caller only. No frame is copied or stored, and no audio is played. */
internal fun inspectVideoDocument(context: Context, uri: Uri, signal: CancellationSignal? = null): VideoDocumentInfo? = runCatching {
    if (!videoDocumentReferenceAllowed(uri.scheme, uri.authority)) return@runCatching null
    // Metadata, not provider-supplied MIME alone, establishes that this is video.
    openVideoDocument(context, uri, signal)?.use { descriptor ->
        val retriever = MediaMetadataRetriever()
        try {
            if (descriptor.declaredLength >= 0) {
                retriever.setDataSource(descriptor.fileDescriptor, descriptor.startOffset, descriptor.declaredLength)
            } else {
                require(descriptor.startOffset == 0L)
                retriever.setDataSource(descriptor.fileDescriptor)
            }
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0 }
            if (width != null && height != null && width > 0 && height > 0)
                VideoDocumentInfo(width, height, duration) else null
        } finally { retriever.release() }
    }
}.getOrNull()

internal enum class VideoSelectionResult { SAVED, UNSUPPORTED, ACCESS_FAILED, INVALID_TARGET }

/** Save only after confirming the selected local document contains video and can be reopened later.
 * The previously selected URI remains unchanged on validation or grant failure.
 */
internal fun saveVideoSelection(context: Context, prefs: MediaPreferences, uri: Uri,
                               targetNumber: String?, signal: CancellationSignal? = null): VideoSelectionResult {
    val target = targetNumber?.let(::videoBackgroundNumber)
    if (targetNumber != null && target == null) return VideoSelectionResult.INVALID_TARGET
    if (inspectVideoDocument(context, uri, signal) == null) return VideoSelectionResult.UNSUPPORTED
    val resolver = context.contentResolver
    val hadGrant = runCatching { resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission } }
        .getOrNull() ?: return VideoSelectionResult.ACCESS_FAILED
    return try {
        signal?.throwIfCanceled()
        if (!hadGrant) resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        check(resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission })
        signal?.throwIfCanceled()
        if (target == null) prefs.globalVideoUri = uri else prefs.setVideoOverride(target, uri)
        check((if (target == null) prefs.globalVideoUri else prefs.videoOverride(target)) == uri)
        VideoSelectionResult.SAVED
    } catch (_: Exception) {
        // Never revoke a previously retained grant: another profile or feature may use it.
        // A new grant from a failed selection can be discarded once no preference points to it.
        if (!hadGrant && !prefs.referencesMediaUri(uri)) {
            runCatching { resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        VideoSelectionResult.ACCESS_FAILED
    }
}
