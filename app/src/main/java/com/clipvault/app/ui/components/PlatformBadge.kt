package com.clipvault.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.clipvault.app.domain.model.MediaKind
import com.clipvault.app.domain.model.Platform
import com.clipvault.app.ui.theme.GifBadgeColor
import com.clipvault.app.ui.theme.PlatformBilibiliColor
import com.clipvault.app.ui.theme.PlatformInstagramColor
import com.clipvault.app.ui.theme.PlatformLocalColor
import com.clipvault.app.ui.theme.PlatformXColor
import com.clipvault.app.ui.theme.PlatformXDarkColor

@Composable
fun PlatformBadge(
    platform: Platform,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    val isDark = isSystemInDarkTheme()
    val containerColor = when (platform) {
        Platform.X -> if (isDark) PlatformXDarkColor else PlatformXColor
        Platform.INSTAGRAM -> PlatformInstagramColor
        Platform.BILIBILI -> PlatformBilibiliColor
        Platform.LOCAL -> PlatformLocalColor
    }

    Text(
        text = if (compact) platform.shortLabel else platform.displayName,
        color = Color.White,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(containerColor)
            .padding(horizontal = 8.dp, vertical = 3.dp)
    )
}

@Composable
fun MediaKindBadge(
    mediaKind: MediaKind,
    modifier: Modifier = Modifier
) {
    val bgColor = when (mediaKind) {
        MediaKind.GIF -> GifBadgeColor
        MediaKind.VIDEO -> Color(0xFF0369A1)
    }

    Text(
        text = mediaKind.displayLabel,
        color = Color.White,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bgColor)
            .padding(horizontal = 8.dp, vertical = 3.dp)
    )
}
