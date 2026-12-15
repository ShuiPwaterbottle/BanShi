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
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Policy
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
import androidx.compose.ui.unit.dp
import com.clipvault.app.domain.model.QualityPreference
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
    onTestCustomResolver: () -> Unit,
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
                    text = "支持兼容 Cobalt JSON API 或自定义 yt-dlp 后端地址（如 http://192.168.0.101:9000/）。配置后可显著提升 Instagram 公开视频及多平台解析成功率。",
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

                SettingSwitchRow(
                    title = "所有平台优先使用自定义解析",
                    subtitle = "关闭时：Instagram 优先使用自定义服务，X 与 B站优先使用内置公开接口",
                    checked = settings.preferCustomResolver,
                    onCheckedChange = onPreferCustomResolverChange
                )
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
