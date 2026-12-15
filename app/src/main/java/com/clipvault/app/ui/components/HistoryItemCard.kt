package com.clipvault.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Gif
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.clipvault.app.data.network.HttpClientProvider
import com.clipvault.app.data.resolver.BilibiliVideoResolver
import com.clipvault.app.domain.model.DownloadRecord
import com.clipvault.app.domain.model.MediaKind
import com.clipvault.app.domain.model.Platform

@Composable
fun HistoryItemCard(
    record: DownloadRecord,
    onPlay: () -> Unit,
    onShare: () -> Unit,
    onConvertToGif: (() -> Unit)?,
    onCopySourceUrl: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 104.dp, height = 68.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    val imageData = record.thumbnailUrl?.takeIf { it.isNotBlank() }
                        ?: if (record.isGif) record.contentUri else null

                    if (imageData != null) {
                        val imageRequest = ImageRequest.Builder(context)
                            .data(imageData)
                            .crossfade(true)
                            .apply {
                                if (record.platform == Platform.BILIBILI && record.thumbnailUrl != null) {
                                    addHeader("Referer", BilibiliVideoResolver.BILIBILI_REFERER)
                                    addHeader("User-Agent", HttpClientProvider.DESKTOP_USER_AGENT)
                                }
                            }
                            .build()
                        AsyncImage(
                            model = imageRequest,
                            contentDescription = record.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.matchParentSize()
                        )
                    } else {
                        Icon(
                            imageVector = if (record.isGif) Icons.Rounded.Gif else Icons.Rounded.VideoFile,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(32.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        PlatformBadge(platform = record.platform, compact = true)
                        if (record.isGif) {
                            MediaKindBadge(mediaKind = MediaKind.GIF)
                        }
                        Text(
                            text = record.qualityLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = record.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "${record.author} · ${FormatUtils.formatBytes(record.fileSizeBytes)} · ${FormatUtils.formatTimestamp(record.downloadedAtMillis)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onPlay) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = if (record.isGif) "查看 GIF" else "播放视频",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
                if (!record.isGif && onConvertToGif != null) {
                    IconButton(onClick = onConvertToGif) {
                        Icon(
                            imageVector = Icons.Rounded.Gif,
                            contentDescription = "转为 GIF",
                            tint = MaterialTheme.colorScheme.secondary
                        )
                    }
                }
                IconButton(onClick = onShare) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = "分享文件"
                    )
                }
                if (record.platform != Platform.LOCAL) {
                    IconButton(onClick = onCopySourceUrl) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = "复制原链接"
                        )
                    }
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "删除记录",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}
