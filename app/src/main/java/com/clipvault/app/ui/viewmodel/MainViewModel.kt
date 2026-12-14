package com.clipvault.app.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.clipvault.app.data.download.DownloadProgress
import com.clipvault.app.data.download.VideoDownloader
import com.clipvault.app.data.resolver.CustomApiResolver
import com.clipvault.app.data.resolver.VideoResolver
import com.clipvault.app.data.storage.DownloadHistoryRepository
import com.clipvault.app.data.storage.SettingsRepository
import com.clipvault.app.di.AppContainer
import com.clipvault.app.domain.model.Platform
import com.clipvault.app.domain.model.QualityPreference
import com.clipvault.app.domain.model.VideoVariant
import com.clipvault.app.domain.parser.UrlExtractor
import com.clipvault.app.ui.state.MainUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class MainViewModel(
    private val videoResolver: VideoResolver,
    private val customApiResolver: CustomApiResolver,
    private val videoDownloader: VideoDownloader,
    private val historyRepository: DownloadHistoryRepository,
    private val settingsRepository: SettingsRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private var parseJob: Job? = null
    private var downloadJob: Job? = null

    init {
        viewModelScope.launch {
            historyRepository.records.collect { records ->
                _uiState.update { it.copy(historyRecords = records) }
            }
        }
        viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                _uiState.update { it.copy(settings = settings) }
            }
        }
    }

    fun onInputChanged(newText: String) {
        val detected = UrlExtractor.extract(newText)
        _uiState.update {
            it.copy(
                inputText = newText,
                detectedLink = detected,
                parseError = null
            )
        }
    }

    fun onSharedTextReceived(rawText: String) {
        if (rawText.isBlank()) return
        val detected = UrlExtractor.extract(rawText)
        _uiState.update {
            it.copy(
                inputText = rawText.trim(),
                detectedLink = detected,
                parseError = null
            )
        }
        if (detected != null && _uiState.value.settings.autoParseSharedLink) {
            parseCurrentLink()
        }
    }

    fun clearInput() {
        parseJob?.cancel()
        _uiState.update {
            it.copy(
                inputText = "",
                detectedLink = null,
                isParsing = false,
                parseError = null,
                resolvedVideo = null,
                selectedVariantId = null,
                downloadProgress = if (it.downloadProgress is DownloadProgress.Downloading) {
                    it.downloadProgress
                } else {
                    DownloadProgress.Idle
                }
            )
        }
    }

    fun parseCurrentLink(overridePage: Int? = null) {
        val raw = _uiState.value.inputText.trim()
        val extracted = UrlExtractor.extract(raw)
        if (extracted == null) {
            _uiState.update {
                it.copy(
                    parseError = "未识别到支持的链接。请粘贴 X (Twitter)、Instagram 或 Bilibili 的视频链接。"
                )
            }
            return
        }

        val targetLink = if (overridePage != null) {
            extracted.copy(pageIndex = overridePage)
        } else {
            extracted
        }

        parseJob?.cancel()
        parseJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    detectedLink = targetLink,
                    isParsing = true,
                    parseError = null,
                    downloadProgress = if (it.downloadProgress is DownloadProgress.Downloading) {
                        it.downloadProgress
                    } else {
                        DownloadProgress.Idle
                    }
                )
            }

            val settings = _uiState.value.settings
            val result = videoResolver.resolve(targetLink, settings)
            result.fold(
                onSuccess = { videoInfo ->
                    val defaultVariant = pickPreferredVariant(videoInfo.variants, settings.preferredQuality)
                    _uiState.update {
                        it.copy(
                            isParsing = false,
                            parseError = null,
                            resolvedVideo = videoInfo,
                            selectedVariantId = defaultVariant?.id
                        )
                    }
                },
                onFailure = { error ->
                    if (error is CancellationException) throw error
                    _uiState.update {
                        it.copy(
                            isParsing = false,
                            parseError = error.message ?: "视频解析失败，请检查网络或确认链接是否为公开视频"
                        )
                    }
                }
            )
        }
    }

    fun selectVariant(variantId: String) {
        _uiState.update {
            it.copy(
                selectedVariantId = variantId,
                downloadProgress = if (it.downloadProgress is DownloadProgress.Downloading) {
                    it.downloadProgress
                } else {
                    DownloadProgress.Idle
                }
            )
        }
    }

    fun startDownload() {
        val video = _uiState.value.resolvedVideo ?: return
        val variant = _uiState.value.selectedVariant ?: return
        if (_uiState.value.downloadProgress is DownloadProgress.Downloading) return

        downloadJob?.cancel()
        downloadJob = viewModelScope.launch {
            try {
                videoDownloader.download(video, variant).collect { progress ->
                    _uiState.update { it.copy(downloadProgress = progress) }
                    when (progress) {
                        is DownloadProgress.Completed -> {
                            historyRepository.addRecord(progress.record)
                            _uiState.update {
                                it.copy(snackbarMessage = "视频已保存至相册 Movies/ClipVault")
                            }
                        }
                        is DownloadProgress.Failed -> {
                            _uiState.update {
                                it.copy(snackbarMessage = "下载失败：${progress.message}")
                            }
                        }
                        else -> Unit
                    }
                }
            } catch (_: CancellationException) {
                _uiState.update {
                    it.copy(
                        downloadProgress = DownloadProgress.Cancelled,
                        snackbarMessage = "已取消下载"
                    )
                }
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
    }

    fun setHistoryFilter(platform: Platform?) {
        _uiState.update { it.copy(historyFilter = platform) }
    }

    fun deleteHistoryRecord(id: String) {
        viewModelScope.launch {
            historyRepository.removeRecord(id)
            _uiState.update { it.copy(snackbarMessage = "已移除下载记录") }
        }
    }

    fun clearAllHistory() {
        viewModelScope.launch {
            historyRepository.clearAll()
            _uiState.update { it.copy(snackbarMessage = "已清空全部下载记录") }
        }
    }

    fun updateAutoParseSharedLink(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(autoParseSharedLink = enabled) }
        }
    }

    fun updateAutoReadClipboard(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(autoReadClipboardOnStart = enabled) }
        }
    }

    fun updatePreferredQuality(quality: QualityPreference) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(preferredQuality = quality) }
        }
    }

    fun updateCustomResolverUrl(url: String) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(customResolverUrl = url.trim()) }
            _uiState.update { it.copy(customApiTestMessage = null) }
        }
    }

    fun updatePreferCustomResolver(prefer: Boolean) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(preferCustomResolver = prefer) }
        }
    }

    fun testCustomResolverConnection() {
        val url = _uiState.value.settings.customResolverUrl
        if (url.isBlank()) {
            _uiState.update { it.copy(customApiTestMessage = "请先填写解析服务地址") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isTestingCustomApi = true, customApiTestMessage = null) }
            val result = customApiResolver.testConnection(url)
            _uiState.update {
                it.copy(
                    isTestingCustomApi = false,
                    customApiTestMessage = result.fold(
                        onSuccess = { msg -> "测试成功：$msg" },
                        onFailure = { err -> "连接失败：${err.message ?: "请检查地址与网络"}" }
                    )
                )
            }
        }
    }

    fun showMessage(message: String) {
        _uiState.update { it.copy(snackbarMessage = message) }
    }

    fun clearSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    private fun pickPreferredVariant(
        variants: List<VideoVariant>,
        preference: QualityPreference
    ): VideoVariant? {
        if (variants.isEmpty()) return null
        if (preference == QualityPreference.HIGHEST) return variants.first()

        val firstMediaVariants = variants.filter { it.mediaIndex == 0 }.ifEmpty { variants }
        val matching = firstMediaVariants.firstOrNull { variant ->
            val h = variant.height ?: return@firstOrNull false
            h <= preference.maxHeight
        }
        return matching ?: firstMediaVariants.lastOrNull() ?: variants.first()
    }

    class Factory(private val container: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return MainViewModel(
                videoResolver = container.videoResolver,
                customApiResolver = container.customApiResolver,
                videoDownloader = container.videoDownloader,
                historyRepository = container.historyRepository,
                settingsRepository = container.settingsRepository
            ) as T
        }
    }
}
