package com.clipvault.app.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class MediaKind(val displayLabel: String) {
    VIDEO("视频"),
    GIF("GIF 动图")
}

data class ExtractedLink(
    val platform: Platform,
    val originalUrl: String,
    val normalizedUrl: String,
    val contentId: String? = null,
    val pageIndex: Int = 1
)

data class VideoVariant(
    val id: String,
    val label: String,
    val downloadUrl: String,
    val backupUrls: List<String> = emptyList(),
    val mimeType: String = "video/mp4",
    val width: Int? = null,
    val height: Int? = null,
    val bitrate: Long? = null,
    val fileSizeBytes: Long? = null,
    val requestHeaders: Map<String, String> = emptyMap(),
    val mediaIndex: Int = 0,
    val isGif: Boolean = false
)

data class VideoPage(
    val page: Int,
    val cid: Long,
    val title: String,
    val durationSeconds: Int
)

data class VideoInfo(
    val platform: Platform,
    val sourceUrl: String,
    val title: String,
    val author: String,
    val authorHandle: String? = null,
    val thumbnailUrl: String? = null,
    val durationSeconds: Int? = null,
    val variants: List<VideoVariant>,
    val pages: List<VideoPage> = emptyList(),
    val currentPage: Int = 1,
    val resolverSource: String = "",
    val mediaKind: MediaKind = MediaKind.VIDEO
)
