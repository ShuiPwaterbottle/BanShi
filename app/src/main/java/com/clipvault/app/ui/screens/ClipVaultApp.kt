package com.clipvault.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Gif
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.clipvault.app.BuildConfig
import com.clipvault.app.data.update.UpdateCheckState
import com.clipvault.app.domain.model.DownloadRecord
import com.clipvault.app.ui.components.FormatUtils
import com.clipvault.app.ui.viewmodel.MainViewModel

private enum class AppTab(val label: String, val icon: ImageVector) {
    DOWNLOAD("解析下载", Icons.Rounded.Download),
    CONVERTER("MP4转GIF", Icons.Rounded.Gif),
    HISTORY("下载记录", Icons.Rounded.History),
    SETTINGS("设置", Icons.Rounded.Settings)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClipVaultApp(
    viewModel: MainViewModel,
    onRequestDownloadMp4: () -> Unit,
    onRequestSaveRemoteGif: () -> Unit,
    onPickLocalVideo: () -> Unit,
    onRequestLocalGifConvert: () -> Unit,
    onOpenMedia: (DownloadRecord) -> Unit,
    onShareMedia: (DownloadRecord) -> Unit,
    onOpenUrl: (String) -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val clipboardManager = LocalClipboardManager.current
    val hasUpdate = uiState.updateState is UpdateCheckState.UpdateAvailable

    LaunchedEffect(uiState.snackbarMessage) {
        uiState.snackbarMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearSnackbar()
        }
    }

    if (uiState.showUpdateDialog) {
        val available = uiState.updateState as? UpdateCheckState.UpdateAvailable
        if (available != null) {
            val release = available.release
            val sizeSuffix = release.apkSizeBytes?.takeIf { it > 0 }?.let {
                " (${FormatUtils.formatBytes(it)})"
            }.orEmpty()
            AlertDialog(
                onDismissRequest = viewModel::dismissUpdateDialog,
                title = { Text("发现新版本 ${release.tagName}") },
                text = {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        Text(
                            text = "当前版本 v${BuildConfig.VERSION_NAME} → 最新版本 ${release.tagName}$sizeSuffix",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                        if (release.changelog.isNotBlank()) {
                            Text(
                                text = release.changelog,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = "下载完成后直接点击安装包即可无缝覆盖升级，历史记录与设置完整保留。",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            viewModel.dismissUpdateDialog()
                            onOpenUrl(release.apkDownloadUrl ?: release.htmlUrl)
                        }
                    ) {
                        Text("立即下载 APK")
                    }
                },
                dismissButton = {
                    TextButton(onClick = viewModel::dismissUpdateDialog) {
                        Text("稍后再说")
                    }
                }
            )
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = "BanShi",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            NavigationBar {
                AppTab.entries.forEachIndexed { index, tab ->
                    NavigationBarItem(
                        selected = uiState.selectedTabIndex == index,
                        onClick = { viewModel.selectTab(index) },
                        icon = {
                            if (tab == AppTab.SETTINGS && hasUpdate) {
                                BadgedBox(badge = { Badge() }) {
                                    Icon(imageVector = tab.icon, contentDescription = tab.label)
                                }
                            } else {
                                Icon(imageVector = tab.icon, contentDescription = tab.label)
                            }
                        },
                        label = { Text(tab.label) }
                    )
                }
            }
        }
    ) { innerPadding ->
        val safeIndex = uiState.selectedTabIndex.coerceIn(0, AppTab.entries.lastIndex)
        when (AppTab.entries[safeIndex]) {
            AppTab.DOWNLOAD -> {
                DownloadScreen(
                    uiState = uiState,
                    onInputChanged = viewModel::onInputChanged,
                    onClearInput = viewModel::clearInput,
                    onParseClick = { viewModel.parseCurrentLink() },
                    onSelectVariant = viewModel::selectVariant,
                    onSelectBilibiliPage = { page -> viewModel.parseCurrentLink(overridePage = page) },
                    onStartDownloadMp4 = onRequestDownloadMp4,
                    onCancelDownloadMp4 = viewModel::cancelDownload,
                    onStartSaveGif = onRequestSaveRemoteGif,
                    onCancelSaveGif = viewModel::cancelRemoteGifSave,
                    onOpenDownloaded = onOpenMedia,
                    onShareDownloaded = onShareMedia,
                    onShowMessage = viewModel::showMessage,
                    modifier = Modifier.padding(innerPadding)
                )
            }

            AppTab.CONVERTER -> {
                GifConverterScreen(
                    state = uiState.gifConverter,
                    onPickLocalVideo = onPickLocalVideo,
                    onRangeChange = viewModel::updateGifRange,
                    onFpsChange = viewModel::updateGifFps,
                    onWidthChange = viewModel::updateGifTargetWidth,
                    onStartConvert = onRequestLocalGifConvert,
                    onCancelConvert = viewModel::cancelLocalGifConversion,
                    onOpenGif = onOpenMedia,
                    onShareGif = onShareMedia,
                    modifier = Modifier.padding(innerPadding)
                )
            }

            AppTab.HISTORY -> {
                HistoryScreen(
                    uiState = uiState,
                    onSelectFilter = viewModel::setHistoryFilter,
                    onPlayRecord = onOpenMedia,
                    onShareRecord = onShareMedia,
                    onConvertRecordToGif = viewModel::openRecordInGifConverter,
                    onCopySourceUrl = { record ->
                        clipboardManager.setText(AnnotatedString(record.sourceUrl))
                        viewModel.showMessage("已复制原视频链接")
                    },
                    onDeleteRecord = viewModel::deleteHistoryRecord,
                    onClearAll = viewModel::clearAllHistory,
                    modifier = Modifier.padding(innerPadding)
                )
            }

            AppTab.SETTINGS -> {
                SettingsScreen(
                    uiState = uiState,
                    onAutoParseSharedChange = viewModel::updateAutoParseSharedLink,
                    onAutoReadClipboardChange = viewModel::updateAutoReadClipboard,
                    onPreferredQualityChange = viewModel::updatePreferredQuality,
                    onSaveCustomResolverUrl = { url ->
                        viewModel.updateCustomResolverUrl(url)
                        viewModel.showMessage("已保存自定义解析地址")
                    },
                    onPreferCustomResolverChange = viewModel::updatePreferCustomResolver,
                    onPreferCloudGifChange = viewModel::updatePreferCloudGif,
                    onTestCustomResolver = viewModel::testCustomResolverConnection,
                    onAutoCheckUpdatesChange = viewModel::updateAutoCheckUpdates,
                    onCheckUpdatesClick = { viewModel.checkForUpdates(userInitiated = true) },
                    onOpenUrl = onOpenUrl,
                    modifier = Modifier.padding(innerPadding)
                )
            }
        }
    }
}
