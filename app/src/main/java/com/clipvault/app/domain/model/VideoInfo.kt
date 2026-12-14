package com.clipvault.app.domain.model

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
    val mediaIndex: Int = 0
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
    val resolverSource: String = ""
)
