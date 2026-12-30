// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.media

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.CancellationSignal
import androidx.compose.foundation.Image
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object PhotoDecodePolicy {
    // Limit the decoded raster to at most ~2 MP, never decode huge source dimensions.
    fun target(width: Int, height: Int): Pair<Int, Int>? {
        if (width <= 0 || height <= 0 || width.toLong() * height > 64_000_000L) return null
        val factor = minOf(1.0, 1440.0 / maxOf(width, height))
        return (width * factor).toInt().coerceAtLeast(1) to (height * factor).toInt().coerceAtLeast(1)
    }
}

private data class DecodedPhoto(val bitmap: Bitmap, val info: VideoDocumentInfo)

/** Only the explicitly chosen content document; bounded first image, no network or camera. */
private fun decodeLocalPhoto(context: Context, uri: Uri, signal: CancellationSignal? = null): DecodedPhoto? = runCatching {
    if (!videoDocumentReferenceAllowed(uri.scheme, uri.authority)) return@runCatching null
    signal?.throwIfCanceled()
    var original: VideoDocumentInfo? = null
    val source = ImageDecoder.createSource(context.contentResolver, uri)
    val bitmap = ImageDecoder.decodeBitmap(source) { decoder, image, _ ->
        val size = image.size
        val target = requireNotNull(PhotoDecodePolicy.target(size.width, size.height)) { "Photo exceeds limits" }
        original = VideoDocumentInfo(size.width, size.height)
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetSize(target.first, target.second)
        decoder.setOnPartialImageListener { false }
    }
    try {
        signal?.throwIfCanceled()
        DecodedPhoto(bitmap, requireNotNull(original))
    } catch (error: Exception) {
        bitmap.recycle()
        throw error
    }
}.getOrNull()

internal fun inspectPhotoDocument(context: Context, uri: Uri, signal: CancellationSignal? = null): VideoDocumentInfo? =
    decodeLocalPhoto(context, uri, signal)?.let { photo -> try { photo.info } finally { photo.bitmap.recycle() } }

internal fun savePhotoSelection(context: Context, prefs: MediaPreferences, uri: Uri,
                                targetNumber: String?, signal: CancellationSignal? = null): VideoSelectionResult {
    val target = targetNumber?.let(::videoBackgroundNumber)
    if (targetNumber != null && target == null) return VideoSelectionResult.INVALID_TARGET
    if (inspectPhotoDocument(context, uri, signal) == null) return VideoSelectionResult.UNSUPPORTED
    val resolver = context.contentResolver
    val hadGrant = runCatching { resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission } }
        .getOrNull() ?: return VideoSelectionResult.ACCESS_FAILED
    return try {
        signal?.throwIfCanceled()
        if (!hadGrant) resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        check(resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission })
        signal?.throwIfCanceled()
        if (target == null) prefs.globalPhotoUri = uri else prefs.setPhotoOverride(target, uri)
        check((if (target == null) prefs.globalPhotoUri else prefs.photoOverride(target)) == uri)
        VideoSelectionResult.SAVED
    } catch (_: Exception) {
        if (!hadGrant && !prefs.referencesMediaUri(uri))
            runCatching { resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        VideoSelectionResult.ACCESS_FAILED
    }
}

@Composable
internal fun PhotoDocumentImage(uri: Uri, crop: Boolean, modifier: Modifier = Modifier,
                                onState: (VideoPreviewState) -> Unit = {}) {
    val context = LocalContext.current
    val report by rememberUpdatedState(onState)
    key(uri) {
        val photo by produceState<Bitmap?>(null, uri) {
            report(VideoPreviewState.LOADING)
            val decoded = withContext(Dispatchers.IO) { decodeLocalPhoto(context.applicationContext, uri) }
            value = decoded?.bitmap
            report(if (decoded != null) VideoPreviewState.READY else VideoPreviewState.FAILED)
        }
        // The image is bounded and scoped to this composition; no global cache or retained caller image.
        val image = remember(photo) { photo?.asImageBitmap() }
        if (image != null) Image(image, contentDescription = null, modifier = modifier,
            contentScale = if (crop) ContentScale.Crop else ContentScale.Fit)
    }
}

@Composable
internal fun IncomingPhotoBackdrop(number: String?, modifier: Modifier = Modifier, globalOnly: Boolean = false,
                                   onState: (VideoPreviewState) -> Unit = {}) {
    val context = LocalContext.current
    val prefs = remember(context) { MediaPreferences(context) }
    fun selected() = if (globalOnly) prefs.globalPhotoUri else prefs.photoUriFor(number)
    var uri by remember(number, globalOnly) { mutableStateOf<Uri?>(null) }
    var revision by remember(number, globalOnly) { mutableIntStateOf(0) }
    var crop by remember { mutableStateOf(prefs.cropVideo) }
    DisposableEffect(prefs, number, globalOnly) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, changed ->
            if (changed == null || changed.startsWith("photo_") || changed.startsWith("video_") || changed == "crop_video") {
                revision++
                crop = prefs.cropVideo
            }
        }
        prefs.prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    LaunchedEffect(number, globalOnly, revision) {
        uri = withContext(Dispatchers.IO) { selected() }
    }
    val report by rememberUpdatedState(onState)
    LaunchedEffect(uri) { if (uri == null) report(VideoPreviewState.FAILED) }
    uri?.let { PhotoDocumentImage(it, crop, modifier, onState = report) }
}
