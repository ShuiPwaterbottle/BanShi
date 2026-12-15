package com.clipvault.app.domain.model

import kotlinx.serialization.Serializable

@Serializable
data class DownloadRecord(
    val id: String,
    val platform: Platform,
    val title: String,
    val author: String,
    val sourceUrl: String,
    val thumbnailUrl: String? = null,
    val qualityLabel: String,
    val fileName: String,
    val contentUri: String,
    val fileSizeBytes: Long,
    val downloadedAtMillis: Long,
    val mimeType: String = "video/mp4"
) {
    val isGif: Boolean
        get() = mimeType.equals("image/gif", ignoreCase = true) ||
            fileName.endsWith(".gif", ignoreCase = true)
}
