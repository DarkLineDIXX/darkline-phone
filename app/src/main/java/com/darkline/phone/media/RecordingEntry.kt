package com.darkline.phone.media

data class RecordingEntry(
    val id: String,
    val displayName: String,
    val recordedAt: Long,
    val durationMs: Long,
    val source: String,
    val mimeType: String,
    val sizeBytes: Long,
    val favorite: Boolean = false,
    val listened: Boolean = false
)

