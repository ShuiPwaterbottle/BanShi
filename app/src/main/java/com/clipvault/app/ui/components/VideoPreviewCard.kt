package com.clipvault.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.clipvault.app.data.download.DownloadProgress
import com.clipvault.app.data.network.HttpClientProvider
import com.clipvault.app.data.resolver.BilibiliVideoResolver
import com.clipvault.app.domain.model.DownloadRecord
import com.clipvault.app.domain.model.Platform
import com.clipvault.app.domain.model.VideoInfo
import com.clipvault.app.domain.model.VideoVariant

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VideoPreviewCard(
    video: VideoInfo,
    selectedVariant: VideoVariant?,
    downloadProgress: DownloadProgress,
    onSelectVariant: (String) -> Unit,
    onSelectBilibiliPage: (Int) -> Unit,
    onStartDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onOpenDownloaded: (DownloadRecord) -> Unit,
    onShareDownloaded: (DownloadRecord) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    ElevatedCard(
        shape = RoundedCornerShape(20.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Thumbnail with overlay badges
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                if (!video.thumbnailUrl.isNullOrBlank()) {
                    val imageRequest = ImageRequest.Builder(context)
                        .data(video.thumbnailUrl)
                        .crossfade(true)
                        .apply {
                            if (video.platform == Platform.BILIBILI) {
                                addHeader("Referer", BilibiliVideoResolver.BILIBILI_REFERER)
                                addHeader("User-Agent", HttpClientProvider.DESKTOP_USER_AGENT)
                            }
                        }
                        .build()
                    AsyncImage(
                        model = imageRequest,
                        contentDescription = video.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.VideoLibrary,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(48.dp)
                    )
                }

                PlatformBadge(
                    platform = video.platform,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp)
                )

                FormatUtils.formatDuration(video.durationSeconds)?.let { duration ->
                    Text(
                        text = duration,
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(10.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.Black.copy(alpha = 0.72f))
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = video.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val authorLabel = buildString {
                        append(video.author)
                        if (!video.authorHandle.isNullOrBlank()) {
                            append(" · ")
                            append(video.authorHandle)
                        }
                    }
                    Text(
                        text = authorLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (video.resolverSource.isNotBlank()) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = video.resolverSource,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                // Multi-part selector for Bilibili multi-P videos
                if (video.platform == Platform.BILIBILI && video.pages.size > 1) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "选择分P（共 ${video.pages.size} 集）",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(video.pages, key = { it.page }) { pageItem ->
                                FilterChip(
                                    selected = pageItem.page == video.currentPage,
                                    onClick = {
                                        if (pageItem.page != video.currentPage) {
                                            onSelectBilibiliPage(pageItem.page)
                                        }
                                    },
                                    label = {
                                        Text(
                                            text = "P${pageItem.page} ${pageItem.title.take(12)}",
                                            maxLines = 1
                                        )
                                    }
                                )
                            }
                        }
                    }
                }

                // Quality / variant selector
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "选择清晰度 / 视频流",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        video.variants.forEach { variant ->
                            val sizeSuffix = variant.fileSizeBytes?.takeIf { it > 0 }?.let {
                                " (${FormatUtils.formatBytes(it)})"
                            }.orEmpty()
                            FilterChip(
                                selected = variant.id == selectedVariant?.id,
                                onClick = { onSelectVariant(variant.id) },
                                enabled = downloadProgress !is DownloadProgress.Downloading,
                                label = { Text("${variant.label}$sizeSuffix") }
                            )
                        }
                    }
                }

                HorizontalDivider()

                // Action / Progress area
                when (downloadProgress) {
                    is DownloadProgress.Downloading -> {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "正在保存到本地相册...",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                val progressText = if (downloadProgress.totalBytes > 0L) {
                                    val pct = ((downloadProgress.progressFraction ?: 0f) * 100).toInt()
                                    "${FormatUtils.formatBytes(downloadProgress.bytesRead)} / ${FormatUtils.formatBytes(downloadProgress.totalBytes)} ($pct%)"
                                } else {
                                    FormatUtils.formatBytes(downloadProgress.bytesRead)
                                }
                                Text(
                                    text = progressText,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }

                            if (downloadProgress.progressFraction != null) {
                                LinearProgressIndicator(
                                    progress = { downloadProgress.progressFraction },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(8.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                )
                            } else {
                                LinearProgressIndicator(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(8.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                )
                            }

                            OutlinedButton(
                                onClick = onCancelDownload,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Cancel,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("取消下载")
                            }
                        }
                    }

                    is DownloadProgress.Completed -> {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "已保存：${downloadProgress.record.fileName} (${FormatUtils.formatBytes(downloadProgress.record.fileSizeBytes)})",
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Button(
                                    onClick = { onOpenDownloaded(downloadProgress.record) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.PlayArrow,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("立即播放")
                                }
                                FilledTonalButton(
                                    onClick = { onShareDownloaded(downloadProgress.record) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Share,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("分享文件")
                                }
                            }
                        }
                    }

                    else -> {
                        if (downloadProgress is DownloadProgress.Failed) {
                            Text(
                                text = "下载出错：${downloadProgress.message}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        Button(
                            onClick = onStartDownload,
                            enabled = selectedVariant != null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Download,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "下载到本地相册 (${selectedVariant?.label ?: "MP4"})",
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }
}
