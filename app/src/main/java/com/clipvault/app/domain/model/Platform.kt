package com.clipvault.app.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class Platform(
    val displayName: String,
    val shortLabel: String
) {
    X(displayName = "X (Twitter)", shortLabel = "X"),
    INSTAGRAM(displayName = "Instagram", shortLabel = "IG"),
    BILIBILI(displayName = "哔哩哔哩", shortLabel = "B站"),
    LOCAL(displayName = "本地转换", shortLabel = "本地")
}
