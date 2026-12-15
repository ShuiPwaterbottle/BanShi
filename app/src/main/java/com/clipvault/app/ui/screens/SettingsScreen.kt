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
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Policy
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.clipvault.app.BuildConfig
import com.clipvault.app.data.update.UpdateCheckState
import com.clipvault.app.domain.model.QualityPreference
import com.clipvault.app.ui.components.FormatUtils
import com.clipvault.app.ui.state.MainUiState

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    uiState: MainUiState,
    onAutoParseSharedChange: (Boolean) -> Unit,
    onAutoReadClipboardChange: (Boolean) -> Unit,
    onPreferredQualityChange: (QualityPreference) -> Unit,
    onSaveCustomResolverUrl: (String) -> Unit,
    onPreferCustomResolverChange: (Boolean) -> Unit,
    onPreferCloudGifChange: (Boolean) -> Unit,
    onTestCustomResolver: () -> Unit,
    onAutoCheckUpdatesChange: (Boolean) -> Unit,
    onCheckUpdatesClick: () -> Unit,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val settings = uiState.settings
    var customUrlDraft by remember(settings.customResolverUrl) {
        mutableStateOf(settings.customResolverUrl)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "应用设置",
            style = MaterialTheme.typography.headlineSmall
        )

        // General preferences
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
                Text(
                    text = "解析与下载偏好",
                    style = MaterialTheme.typography.titleMedium
                )

                SettingSwitchRow(
                    title = "系统分享自动解析",
                    subtitle = "从 X、Instagram、B站 分享链接到 VidGif 时立即开始解析",
                    checked = settings.autoParseSharedLink,
                    onCheckedChange = onAutoParseSharedChange
                )

                HorizontalDivider()

                SettingSwitchRow(
                    title = "启动时读取剪贴板",
                    subtitle = "打开应用时自动检测剪贴板中的视频链接并填入",
                    checked = settings.autoReadClipboardOnStart,
                    onCheckedChange = onAutoReadClipboardChange
                )

                HorizontalDivider()

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "默认清晰度偏好",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        QualityPreference.entries.forEach { pref ->
                            FilterChip(
                                selected = settings.preferredQuality == pref,
                                onClick = { onPreferredQualityChange(pref) },
                                label = { Text(pref.label) }
                            )
                        }
                    }
                }
            }
        }

        // Custom self-hosted resolver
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
                Text(
                    text = "自托管解析服务（可选）",
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = "支持 VidGif 自托管云端服务及 Cobalt 兼容后端。搭配 VidGif 服务端可解锁完整元数据、X 动图联动、B站 1080P+ 音视频合并与云端 FFmpeg 高画质转 GIF。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = customUrlDraft,
                    onValueChange = { customUrlDraft = it },
                    label = { Text("解析服务接口 URL") },
                    placeholder = { Text("https://your-resolver.example.com/") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FilledTonalButton(
                        onClick = { onSaveCustomResolverUrl(customUrlDraft) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircleOutline,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("保存地址")
                    }

                    OutlinedButton(
                        onClick = {
                            onSaveCustomResolverUrl(customUrlDraft)
                            onTestCustomResolver()
                        },
                        enabled = !uiState.isTestingCustomApi,
                        modifier = Modifier.weight(1f)
                    ) {
                        if (uiState.isTestingCustomApi) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("测试中...")
                        } else {
                            Text("测试连接")
                        }
                    }
                }

                uiState.customApiTestMessage?.let { status ->
                    Text(
                        text = status,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                HorizontalDivider()

                SettingSwitchRow(
                    title = "所有平台优先使用云端解析",
                    subtitle = "开启后：X、Instagram、B站全部优先走自托管（支持 B站 1080P 合并与完整元数据）；关闭时仅 Instagram 优先走云端",
                    checked = settings.preferCustomResolver,
                    onCheckedChange = onPreferCustomResolverChange
                )

                HorizontalDivider()

                SettingSwitchRow(
                    title = "优先使用云端 FFmpeg 转 GIF",
                    subtitle = "已配置自托管服务时，远程视频与 X 动图优先调用云端双遍调色板生成更细腻、更小体积的 GIF，不可用时自动回退本机转码",
                    checked = settings.preferCloudGif,
                    onCheckedChange = onPreferCloudGifChange
                )
            }
        }

        // App Updates (GitHub Releases)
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SystemUpdate,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "应用版本与更新",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                    Text(
                        text = "v${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                SettingSwitchRow(
                    title = "启动时自动检查更新",
                    subtitle = "打开 VidGif 时自动检查 GitHub Releases 新版本，支持一键下载覆盖安装",
                    checked = settings.autoCheckUpdates,
                    onCheckedChange = onAutoCheckUpdatesChange
                )

                when (val update = uiState.updateState) {
                    is UpdateCheckState.UpdateAvailable -> {
                        val release = update.release
                        val sizeText = release.apkSizeBytes?.takeIf { it > 0 }?.let {
                            " · ${FormatUtils.formatBytes(it)}"
                        }.orEmpty()
                        Card(
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "发现新版本 ${release.tagName}$sizeText",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    fontWeight = FontWeight.SemiBold
                                )
                                if (release.changelog.isNotBlank()) {
                                    Text(
                                        text = release.changelog.take(220) +
                                            if (release.changelog.length > 220) "..." else "",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Button(
                                        onClick = {
                                            onOpenUrl(release.apkDownloadUrl ?: release.htmlUrl)
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Download,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("下载 APK")
                                    }
                                    OutlinedButton(
                                        onClick = { onOpenUrl(release.htmlUrl) },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.OpenInNew,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("查看更新说明")
                                    }
                                }
                            }
                        }
                    }

                    is UpdateCheckState.UpToDate -> {
                        Text(
                            text = "当前已是最新版本 (v${update.currentVersion})",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    is UpdateCheckState.Error -> {
                        Text(
                            text = update.message,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    else -> Unit
                }

                OutlinedButton(
                    onClick = onCheckUpdatesClick,
                    enabled = uiState.updateState !is UpdateCheckState.Checking,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (uiState.updateState is UpdateCheckState.Checking) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("正在检查更新...")
                    } else {
                        Text("立即检查更新")
                    }
                }
            }
        }

        // Storage & Compliance Info
        Card(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Folder,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "保存目录：视频 Movies/VidGif · 动图 Pictures/VidGif",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Policy,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "合规与版权声明：VidGif 仅用于个人合法离线保存公开可访问的视频/动图内容，不绕过任何付费墙、私密账号或 DRM 保护。请尊重创作者版权并遵守各平台服务条款。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
