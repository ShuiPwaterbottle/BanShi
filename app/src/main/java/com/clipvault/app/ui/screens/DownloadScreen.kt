package com.clipvault.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.clipvault.app.domain.model.DownloadRecord
import com.clipvault.app.domain.model.Platform
import com.clipvault.app.ui.components.PlatformBadge
import com.clipvault.app.ui.components.VideoPreviewCard
import com.clipvault.app.ui.state.MainUiState

@Composable
fun DownloadScreen(
    uiState: MainUiState,
    onInputChanged: (String) -> Unit,
    onClearInput: () -> Unit,
    onParseClick: () -> Unit,
    onSelectVariant: (String) -> Unit,
    onSelectBilibiliPage: (Int) -> Unit,
    onStartDownloadMp4: () -> Unit,
    onCancelDownloadMp4: () -> Unit,
    onStartSaveGif: () -> Unit,
    onCancelSaveGif: () -> Unit,
    onOpenDownloaded: (DownloadRecord) -> Unit,
    onShareDownloaded: (DownloadRecord) -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val clipboardManager = LocalClipboardManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val scrollState = rememberScrollState()

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Hero header
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "视频与 GIF 链接解析",
                style = MaterialTheme.typography.headlineSmall
            )
            Text(
                text = "粘贴链接或完整分享文案，自动识别平台与 X 动图/视频类型，支持保存 MP4 或直接导出 GIF。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PlatformBadge(platform = Platform.X)
                PlatformBadge(platform = Platform.INSTAGRAM)
                PlatformBadge(platform = Platform.BILIBILI)
            }
        }

        // Input Card
        Card(
            shape = RoundedCornerShape(20.dp),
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
                OutlinedTextField(
                    value = uiState.inputText,
                    onValueChange = onInputChanged,
                    label = { Text("粘贴 X / Instagram / Bilibili 链接") },
                    placeholder = { Text("例如 https://x.com/... 或 【标题】https://b23.tv/...") },
                    leadingIcon = {
                        Icon(imageVector = Icons.Rounded.Link, contentDescription = null)
                    },
                    trailingIcon = {
                        if (uiState.inputText.isNotEmpty()) {
                            IconButton(onClick = onClearInput) {
                                Icon(imageVector = Icons.Rounded.Clear, contentDescription = "清空")
                            }
                        }
                    },
                    minLines = 2,
                    maxLines = 4,
                    shape = RoundedCornerShape(14.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = {
                            keyboardController?.hide()
                            onParseClick()
                        }
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                AnimatedVisibility(visible = uiState.detectedLink != null) {
                    uiState.detectedLink?.let { link ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "已识别平台：",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            PlatformBadge(platform = link.platform, compact = false)
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FilledTonalButton(
                        onClick = {
                            val pasted = clipboardManager.getText()?.text.orEmpty().trim()
                            if (pasted.isBlank()) {
                                onShowMessage("剪贴板为空")
                            } else {
                                onInputChanged(pasted)
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentPaste,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("粘贴链接")
                    }

                    Button(
                        onClick = {
                            keyboardController?.hide()
                            onParseClick()
                        },
                        enabled = uiState.inputText.isNotBlank() && !uiState.isParsing,
                        modifier = Modifier
                            .weight(1.3f)
                            .height(48.dp)
                    ) {
                        if (uiState.isParsing) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("解析中...")
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("开始解析", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        // Parse error banner
        AnimatedVisibility(visible = uiState.parseError != null) {
            uiState.parseError?.let { errorMsg ->
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Text(
                            text = errorMsg,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }
        }

        // Parsed video/GIF preview card
        uiState.resolvedVideo?.let { video ->
            VideoPreviewCard(
                video = video,
                selectedVariant = uiState.selectedVariant,
                downloadProgress = uiState.downloadProgress,
                remoteGifProgress = uiState.remoteGifProgress,
                onSelectVariant = onSelectVariant,
                onSelectBilibiliPage = onSelectBilibiliPage,
                onStartDownloadMp4 = onStartDownloadMp4,
                onCancelDownloadMp4 = onCancelDownloadMp4,
                onStartSaveGif = onStartSaveGif,
                onCancelSaveGif = onCancelSaveGif,
                onOpenDownloaded = onOpenDownloaded,
                onShareDownloaded = onShareDownloaded
            )
        }

        // Helpful tips card when idle
        if (uiState.resolvedVideo == null && !uiState.isParsing) {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "快捷使用技巧",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "• 在 X、Instagram 或哔哩哔哩 App 中点击「分享」→ 选择「BanShi」，即可自动填入并解析。\n" +
                                "• 识别到 X 的 GIF 动图时会自动标注「GIF 动图」，并同时提供保存 .gif 与原 MP4。\n" +
                                "• 如需对长视频自定义起止时间转 GIF，请切换到下方「MP4转GIF」工具页。",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
    }
}
