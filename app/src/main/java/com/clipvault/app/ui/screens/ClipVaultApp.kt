package com.clipvault.app.ui.screens

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Settings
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.clipvault.app.domain.model.DownloadRecord
import com.clipvault.app.ui.viewmodel.MainViewModel

private enum class AppTab(val label: String, val icon: ImageVector) {
    DOWNLOAD("解析下载", Icons.Rounded.Download),
    HISTORY("下载记录", Icons.Rounded.History),
    SETTINGS("设置", Icons.Rounded.Settings)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClipVaultApp(
    viewModel: MainViewModel,
    onRequestDownload: () -> Unit,
    onOpenVideo: (DownloadRecord) -> Unit,
    onShareVideo: (DownloadRecord) -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val clipboardManager = LocalClipboardManager.current
    var selectedTabIndex by rememberSaveable { mutableIntStateOf(0) }

    LaunchedEffect(uiState.snackbarMessage) {
        uiState.snackbarMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearSnackbar()
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = "ClipVault",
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
                        selected = selectedTabIndex == index,
                        onClick = { selectedTabIndex = index },
                        icon = { Icon(imageVector = tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label) }
                    )
                }
            }
        }
    ) { innerPadding ->
        when (AppTab.entries[selectedTabIndex]) {
            AppTab.DOWNLOAD -> {
                DownloadScreen(
                    uiState = uiState,
                    onInputChanged = viewModel::onInputChanged,
                    onClearInput = viewModel::clearInput,
                    onParseClick = { viewModel.parseCurrentLink() },
                    onSelectVariant = viewModel::selectVariant,
                    onSelectBilibiliPage = { page -> viewModel.parseCurrentLink(overridePage = page) },
                    onStartDownload = onRequestDownload,
                    onCancelDownload = viewModel::cancelDownload,
                    onOpenDownloaded = onOpenVideo,
                    onShareDownloaded = onShareVideo,
                    onShowMessage = viewModel::showMessage,
                    modifier = Modifier.padding(innerPadding)
                )
            }

            AppTab.HISTORY -> {
                HistoryScreen(
                    uiState = uiState,
                    onSelectFilter = viewModel::setHistoryFilter,
                    onPlayRecord = onOpenVideo,
                    onShareRecord = onShareVideo,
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
                    onTestCustomResolver = viewModel::testCustomResolverConnection,
                    modifier = Modifier.padding(innerPadding)
                )
            }
        }
    }
}
