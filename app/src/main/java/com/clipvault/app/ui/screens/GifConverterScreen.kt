package com.clipvault.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Gif
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.clipvault.app.data.gif.GifConversionProgress
import com.clipvault.app.domain.model.DownloadRecord
import com.clipvault.app.ui.components.FormatUtils
import com.clipvault.app.ui.state.GifConverterUiState
import java.util.Locale
import kotlin.math.max

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GifConverterScreen(
    state: GifConverterUiState,
    onPickLocalVideo: () -> Unit,
    onRangeChange: (Float, Float) -> Unit,
    onFpsChange: (Int) -> Unit,
    onWidthChange: (Int) -> Unit,
    onStartConvert: () -> Unit,
    onCancelConvert: () -> Unit,
    onOpenGif: (DownloadRecord) -> Unit,
    onShareGif: (DownloadRecord) -> Unit,
    modifier: Modifier = Modifier
) {
    val scrollState = rememberScrollState()

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "MP4 转 GIF 动图",
                style = MaterialTheme.typography.headlineSmall
            )
            Text(
                text = "选择本地 MP4 视频（或在「下载记录」中点 GIF 图标一键导入），自定义截取片段、帧率与尺寸，离线导出高清动图至相册 Pictures/BanShi。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Video picker card
        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Button(
                    onClick = onPickLocalVideo,
                    enabled = !state.isBusy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FolderOpen,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (state.selectedVideo == null) "从手机相册选择 MP4 视频" else "更换其他本地视频",
                        fontWeight = FontWeight.SemiBold
                    )
                }

                if (state.isInspecting) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp)
                        )
                        Text("正在读取视频信息...", style = MaterialTheme.typography.bodyMedium)
                    }
                }

                state.inspectError?.let { err ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error
                        )
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }

                state.selectedVideo?.let { meta ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Movie,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = meta.displayName,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val durStr = FormatUtils.formatDuration((meta.durationMs / 1000L).toInt())
                                ?: String.format(Locale.US, "%.1fs", meta.durationMs / 1000f)
                            Text(
                                text = "${meta.width}×${meta.height} · 总时长 $durStr",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // Conversion settings & action card
        state.selectedVideo?.let { meta ->
            val totalSec = (meta.durationMs / 1000f).coerceAtLeast(0.5f)
            val clipSec = max(0.5f, state.endSec - state.startSec)
            val estFrames = (clipSec * state.fps).toInt().coerceAtLeast(1)

            ElevatedCard(
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    // Clip time range
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "截取片段（单次最长 20 秒）",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = String.format(
                                    Locale.US,
                                    "%.1fs ~ %.1fs (共 %.1fs)",
                                    state.startSec,
                                    state.endSec,
                                    clipSec
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        if (totalSec > 0.6f) {
                            RangeSlider(
                                value = state.startSec..state.endSec,
                                onValueChange = { range ->
                                    onRangeChange(range.start, range.endInclusive)
                                },
                                valueRange = 0f..totalSec,
                                enabled = !state.isBusy
                            )
                        }
                        Text(
                            text = "预计输出约 $estFrames 帧（帧数越多体积越大、编码时间越长）",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    // FPS selector
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "帧率 (FPS)",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(
                                8 to "8 fps · 省体积",
                                12 to "12 fps · 推荐均衡",
                                15 to "15 fps · 流畅"
                            ).forEach { (fpsVal, label) ->
                                FilterChip(
                                    selected = state.fps == fpsVal,
                                    onClick = { onFpsChange(fpsVal) },
                                    enabled = !state.isBusy,
                                    label = { Text(label) }
                                )
                            }
                        }
                    }

                    // Width selector
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "输出宽度",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(
                                320 to "320px · 表情包",
                                480 to "480px · 清晰推荐",
                                640 to "640px · 高清"
                            ).forEach { (wVal, label) ->
                                FilterChip(
                                    selected = state.targetWidth == wVal,
                                    onClick = { onWidthChange(wVal) },
                                    enabled = !state.isBusy,
                                    label = { Text(label) }
                                )
                            }
                        }
                    }

                    HorizontalDivider()

                    // Progress or Convert button
                    when (val prog = state.progress) {
                        is GifConversionProgress.Preparing -> {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(prog.message, style = MaterialTheme.typography.bodyMedium)
                                LinearProgressIndicator(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(8.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                )
                                OutlinedButton(
                                    onClick = onCancelConvert,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Rounded.Cancel, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("取消转换")
                                }
                            }
                        }

                        is GifConversionProgress.Converting -> {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "正在抽帧编码 GIF...",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium
                                    )
                                    val pct = (prog.progressFraction * 100).toInt()
                                    Text(
                                        text = "${prog.currentFrame}/${prog.totalFrames} 帧 ($pct%)",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                LinearProgressIndicator(
                                    progress = { prog.progressFraction },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(8.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                )
                                OutlinedButton(
                                    onClick = onCancelConvert,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Icon(Icons.Rounded.Cancel, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("取消转换")
                                }
                            }
                        }

                        is GifConversionProgress.Completed -> {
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
                                        text = "已保存：${prog.record.fileName} (${FormatUtils.formatBytes(prog.record.fileSizeBytes)})",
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
                                        onClick = { onOpenGif(prog.record) },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("查看 GIF")
                                    }
                                    FilledTonalButton(
                                        onClick = { onShareGif(prog.record) },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("分享动图")
                                    }
                                }
                                OutlinedButton(
                                    onClick = onStartConvert,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("按当前参数重新生成")
                                }
                            }
                        }

                        else -> {
                            if (prog is GifConversionProgress.Failed) {
                                Text(
                                    text = "转换出错：${prog.message}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                            Button(
                                onClick = onStartConvert,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Gif,
                                    contentDescription = null,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("开始转换为 GIF 动图", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
    }
}
