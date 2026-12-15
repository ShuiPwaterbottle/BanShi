package com.clipvault.app

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import com.clipvault.app.domain.model.DownloadRecord
import com.clipvault.app.domain.parser.UrlExtractor
import com.clipvault.app.ui.screens.ClipVaultApp
import com.clipvault.app.ui.theme.ClipVaultTheme
import com.clipvault.app.ui.viewmodel.MainViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels {
        MainViewModel.Factory((application as ClipVaultApplication).container)
    }

    private var pendingStorageAction: (() -> Unit)? = null

    private val legacyStoragePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val action = pendingStorageAction
        pendingStorageAction = null
        if (granted) {
            action?.invoke()
        } else {
            viewModel.showMessage("需要存储权限以将视频或 GIF 保存到公共相册目录")
        }
    }

    private val pickLocalVideoLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            viewModel.selectLocalVideoForGif(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        handleShareIntent(intent)

        setContent {
            ClipVaultTheme {
                ClipVaultApp(
                    viewModel = viewModel,
                    onRequestDownloadMp4 = {
                        runWithStoragePermission { viewModel.startDownload() }
                    },
                    onRequestSaveRemoteGif = {
                        runWithStoragePermission { viewModel.startRemoteGifSave() }
                    },
                    onPickLocalVideo = {
                        pickLocalVideoLauncher.launch("video/*")
                    },
                    onRequestLocalGifConvert = {
                        runWithStoragePermission { viewModel.startLocalGifConversion() }
                    },
                    onOpenMedia = ::openLocalMedia,
                    onShareMedia = ::shareLocalMedia,
                    onOpenUrl = ::openExternalUrl
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus &&
            viewModel.uiState.value.settings.autoReadClipboardOnStart &&
            viewModel.uiState.value.inputText.isBlank()
        ) {
            tryFillFromClipboard()
        }
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            if (sharedText.isNotBlank()) {
                viewModel.onSharedTextReceived(sharedText)
            }
        }
    }

    private fun tryFillFromClipboard() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val clipText = clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        if (clipText.isNotBlank() && UrlExtractor.extract(clipText) != null) {
            viewModel.onInputChanged(clipText)
        }
    }

    private fun runWithStoragePermission(action: () -> Unit) {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                pendingStorageAction = action
                legacyStoragePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                return
            }
        }
        action()
    }

    private fun openLocalMedia(record: DownloadRecord) {
        val uri = Uri.parse(record.contentUri)
        val mime = record.mimeType.ifBlank { if (record.isGif) "image/gif" else "video/mp4" }
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            val chooserTitle = if (record.isGif) "选择查看 GIF 的应用" else "选择视频播放器"
            startActivity(Intent.createChooser(viewIntent, chooserTitle))
        }.onFailure {
            viewModel.showMessage("无法打开文件，可能已被移动或删除")
        }
    }

    private fun shareLocalMedia(record: DownloadRecord) {
        val uri = Uri.parse(record.contentUri)
        val mime = record.mimeType.ifBlank { if (record.isGif) "image/gif" else "video/mp4" }
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            val chooserTitle = if (record.isGif) "分享 GIF 动图" else "分享视频文件"
            startActivity(Intent.createChooser(shareIntent, chooserTitle))
        }.onFailure {
            viewModel.showMessage("无法分享文件，请检查文件是否存在")
        }
    }

    private fun openExternalUrl(url: String) {
        val trimmed = url.trim()
        if (trimmed.isBlank()) return
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(trimmed))
        runCatching {
            startActivity(intent)
        }.onFailure {
            viewModel.showMessage("无法打开下载链接，请确认设备已安装浏览器")
        }
    }
}
