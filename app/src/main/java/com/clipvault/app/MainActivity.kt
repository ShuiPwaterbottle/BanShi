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

    private val legacyStoragePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.startDownload()
        } else {
            viewModel.showMessage("需要存储权限以将视频保存到公共相册目录")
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
                    onRequestDownload = ::requestDownloadWithPermissionCheck,
                    onOpenVideo = ::openLocalVideo,
                    onShareVideo = ::shareLocalVideo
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

    private fun requestDownloadWithPermissionCheck() {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                legacyStoragePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                return
            }
        }
        viewModel.startDownload()
    }

    private fun openLocalVideo(record: DownloadRecord) {
        val uri = Uri.parse(record.contentUri)
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "video/mp4")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            startActivity(Intent.createChooser(viewIntent, "选择视频播放器"))
        }.onFailure {
            viewModel.showMessage("无法打开视频，文件可能已被移动或删除")
        }
    }

    private fun shareLocalVideo(record: DownloadRecord) {
        val uri = Uri.parse(record.contentUri)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            startActivity(Intent.createChooser(shareIntent, "分享视频文件"))
        }.onFailure {
            viewModel.showMessage("无法分享视频，请检查文件是否存在")
        }
    }
}
