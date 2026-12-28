// SPDX-License-Identifier: GPL-3.0-only
package com.darkline.phone.media

/** The TextureView starts with a stretched surface; these multipliers restore the aspect ratio. */
internal data class VideoBackdropScale(val x: Float, val y: Float)

internal fun videoBackdropScale(viewWidth: Int, viewHeight: Int, videoWidth: Int, videoHeight: Int,
                               crop: Boolean): VideoBackdropScale? {
    if (viewWidth <= 0 || viewHeight <= 0 || videoWidth <= 0 || videoHeight <= 0) return null
    val x = viewWidth.toFloat() / videoWidth.toFloat()
    val y = viewHeight.toFloat() / videoHeight.toFloat()
    val uniform = if (crop) maxOf(x, y) else minOf(x, y)
    return VideoBackdropScale(uniform / x, uniform / y)
}

/** This settings feature assigns backgrounds to telephone numbers, not SIP addresses or masks. */
internal fun videoBackgroundNumber(value: String): String? {
    if (value.length > 160 || value.any { !it.isDigit() && it !in "+ ()-." }) return null
    return normalizeMediaMatch(value)?.takeIf { it.any(Char::isDigit) }
}

internal fun videoDocumentReferenceAllowed(scheme: String?, authority: String?): Boolean =
    scheme == "content" && !authority.isNullOrBlank()

internal enum class VideoPreviewState { LOADING, READY, FAILED }
