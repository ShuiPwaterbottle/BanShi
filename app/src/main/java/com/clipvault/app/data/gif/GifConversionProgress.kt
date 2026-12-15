package com.clipvault.app.data.gif

import com.clipvault.app.domain.model.DownloadRecord

data class GifConversionOptions(
    val startMs: Long = 0L,
    val endMs: Long = 12_000L,
    val fps: Int = 12,
    val targetWidth: Int = 480
)

data class LocalVideoMetadata(
    val uri: String,
    val displayName: String,
    val durationMs: Long,
    val width: Int,
    val height: Int
)

sealed interface GifConversionProgress {
    data object Idle : GifConversionProgress

    data class Preparing(val message: String) : GifConversionProgress

    data class Converting(
        val currentFrame: Int,
        val totalFrames: Int,
        val progressFraction: Float
    ) : GifConversionProgress

    data class Completed(val record: DownloadRecord) : GifConversionProgress

    data object Cancelled : GifConversionProgress

    data class Failed(val message: String) : GifConversionProgress
}
