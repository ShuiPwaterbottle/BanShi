package com.clipvault.app.ui.state

import com.clipvault.app.data.download.DownloadProgress
import com.clipvault.app.domain.model.AppSettings
import com.clipvault.app.domain.model.DownloadRecord
import com.clipvault.app.domain.model.ExtractedLink
import com.clipvault.app.domain.model.Platform
import com.clipvault.app.domain.model.VideoInfo

data class MainUiState(
    val inputText: String = "",
    val detectedLink: ExtractedLink? = null,
    val isParsing: Boolean = false,
    val parseError: String? = null,
    val resolvedVideo: VideoInfo? = null,
    val selectedVariantId: String? = null,
    val downloadProgress: DownloadProgress = DownloadProgress.Idle,
    val historyRecords: List<DownloadRecord> = emptyList(),
    val historyFilter: Platform? = null,
    val settings: AppSettings = AppSettings(),
    val isTestingCustomApi: Boolean = false,
    val customApiTestMessage: String? = null,
    val snackbarMessage: String? = null
) {
    val selectedVariant
        get() = resolvedVideo?.variants?.firstOrNull { it.id == selectedVariantId }
            ?: resolvedVideo?.variants?.firstOrNull()

    val filteredHistory: List<DownloadRecord>
        get() = if (historyFilter == null) {
            historyRecords
        } else {
            historyRecords.filter { it.platform == historyFilter }
        }
}
