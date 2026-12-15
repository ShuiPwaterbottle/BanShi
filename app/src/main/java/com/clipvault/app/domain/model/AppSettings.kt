package com.clipvault.app.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class QualityPreference(val label: String, val maxHeight: Int) {
    HIGHEST(label = "最高画质", maxHeight = 2160),
    BALANCED_720P(label = "720p 均衡", maxHeight = 720),
    COMPACT_480P(label = "480p 省流", maxHeight = 480)
}

@Serializable
data class AppSettings(
    val autoParseSharedLink: Boolean = true,
    val autoReadClipboardOnStart: Boolean = false,
    val preferredQuality: QualityPreference = QualityPreference.HIGHEST,
    val customResolverUrl: String = "",
    val preferCustomResolver: Boolean = false,
    val preferCloudGif: Boolean = true,
    val autoCheckUpdates: Boolean = true
)
