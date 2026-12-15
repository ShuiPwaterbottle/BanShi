package com.clipvault.app.ui.state

import com.clipvault.app.data.download.DownloadProgress
import com.clipvault.app.data.gif.GifConversionProgress
import com.clipvault.app.data.gif.LocalVideoMetadata
import com.clipvault.app.data.update.UpdateCheckState
import com.clipvault.app.domain.model.AppSettings
import com.clipvault.app.domain.model.DownloadRecord
import com.clipvault.app.domain.model.ExtractedLink
import com.clipvault.app.domain.model.Platform
import com.clipvault.app.domain.model.VideoInfo

data class GifConverterUiState(
    val selectedVideo: LocalVideoMetadata? = null,
    val isInspecting: Boolean = false,
    val inspectError: String? = null,
    val startSec: Float = 0f,
    val endSec: Float = 10f,
    val fps: Int = 12,
    val targetWidth: Int = 480,
    val progress: GifConversionProgress = GifConversionProgress.Idle
) {
    val isBusy: Boolean
        get() = progress is GifConversionProgress.Preparing || progress is GifConversionProgress.Converting
}

data class MainUiState(
    val selectedTabIndex: Int = 0,
    val inputText: String = "",
    val detectedLink: ExtractedLink? = null,
    val isParsing: Boolean = false,
    val parseError: String? = null,
    val resolvedVideo: VideoInfo? = null,
    val selectedVariantId: String? = null,
    val downloadProgress: DownloadProgress = DownloadProgress.Idle,
    val remoteGifProgress: GifConversionProgress = GifConversionProgress.Idle,
    val gifConverter: GifConverterUiState = GifConverterUiState(),
    val historyRecords: List<DownloadRecord> = emptyList(),
    val historyFilter: Platform? = null,
    val settings: AppSettings = AppSettings(),
    val isTestingCustomApi: Boolean = false,
    val customApiTestMessage: String? = null,
    val updateState: UpdateCheckState = UpdateCheckState.Idle,
    val showUpdateDialog: Boolean = false,
    val snackbarMessage: String? = null
) {
    val selectedVariant
        get() = resolvedVideo?.variants?.firstOrNull { it.id == selectedVariantId }
            ?: resolvedVideo?.variants?.firstOrNull()

    val isRemoteBusy: Boolean
        get() = downloadProgress is DownloadProgress.Downloading ||
            remoteGifProgress is GifConversionProgress.Preparing ||
            remoteGifProgress is GifConversionProgress.Converting

    val filteredHistory: List<DownloadRecord>
        get() = if (historyFilter == null) {
            historyRecords
        } else {
            historyRecords.filter { it.platform == historyFilter }
        }
}
