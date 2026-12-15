package com.clipvault.app.ui.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.clipvault.app.data.download.DownloadProgress
import com.clipvault.app.data.download.VideoDownloader
import com.clipvault.app.data.gif.GifConversionOptions
import com.clipvault.app.data.gif.GifConversionProgress
import com.clipvault.app.data.gif.Mp4ToGifConverter
import com.clipvault.app.data.resolver.CustomApiResolver
import com.clipvault.app.data.resolver.VideoResolver
import com.clipvault.app.data.storage.DownloadHistoryRepository
import com.clipvault.app.data.storage.SettingsRepository
import com.clipvault.app.data.update.AppUpdateChecker
import com.clipvault.app.data.update.UpdateCheckState
import com.clipvault.app.di.AppContainer
import com.clipvault.app.domain.model.DownloadRecord
import com.clipvault.app.domain.model.MediaKind
import com.clipvault.app.domain.model.Platform
import com.clipvault.app.domain.model.QualityPreference
import com.clipvault.app.domain.model.VideoVariant
import com.clipvault.app.domain.parser.UrlExtractor
import com.clipvault.app.ui.state.GifConverterUiState
import com.clipvault.app.ui.state.MainUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.min

class MainViewModel(
    private val videoResolver: VideoResolver,
    private val customApiResolver: CustomApiResolver,
    private val videoDownloader: VideoDownloader,
    private val mp4ToGifConverter: Mp4ToGifConverter,
    private val historyRepository: DownloadHistoryRepository,
    private val settingsRepository: SettingsRepository,
    private val appUpdateChecker: AppUpdateChecker
) : ViewModel() {

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private var parseJob: Job? = null
    private var downloadJob: Job? = null
    private var remoteGifJob: Job? = null
    private var localGifJob: Job? = null
    private var updateCheckJob: Job? = null
    private var hasAutoCheckedUpdates: Boolean = false

    init {
        viewModelScope.launch {
            historyRepository.records.collect { records ->
                _uiState.update { it.copy(historyRecords = records) }
            }
        }
        viewModelScope.launch {
            settingsRepository.settings.collect { settings ->
                _uiState.update { it.copy(settings = settings) }
                if (!hasAutoCheckedUpdates) {
                    hasAutoCheckedUpdates = true
                    if (settings.autoCheckUpdates) {
                        checkForUpdates(userInitiated = false)
                    }
                }
            }
        }
    }

    fun selectTab(index: Int) {
        _uiState.update { it.copy(selectedTabIndex = index) }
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
                selectedTabIndex = 0,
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
                },
                remoteGifProgress = if (
                    it.remoteGifProgress is GifConversionProgress.Preparing ||
                    it.remoteGifProgress is GifConversionProgress.Converting
                ) {
                    it.remoteGifProgress
                } else {
                    GifConversionProgress.Idle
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
                    parseError = "未识别到支持的链接。请粘贴 X (Twitter)、Instagram 或 Bilibili 的视频/动图链接。"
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
                    },
                    remoteGifProgress = if (
                        it.remoteGifProgress is GifConversionProgress.Preparing ||
                        it.remoteGifProgress is GifConversionProgress.Converting
                    ) {
                        it.remoteGifProgress
                    } else {
                        GifConversionProgress.Idle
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
                            parseError = error.message ?: "视频解析失败，请检查网络或确认链接是否为公开内容"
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
                },
                remoteGifProgress = if (
                    it.remoteGifProgress is GifConversionProgress.Preparing ||
                    it.remoteGifProgress is GifConversionProgress.Converting
                ) {
                    it.remoteGifProgress
                } else {
                    GifConversionProgress.Idle
                }
            )
        }
    }

    fun startDownload() {
        val video = _uiState.value.resolvedVideo ?: return
        val variant = _uiState.value.selectedVariant ?: return
        if (_uiState.value.isRemoteBusy) return

        downloadJob?.cancel()
        _uiState.update { it.copy(remoteGifProgress = GifConversionProgress.Idle) }
        downloadJob = viewModelScope.launch {
            try {
                videoDownloader.download(video, variant).collect { progress ->
                    _uiState.update { it.copy(downloadProgress = progress) }
                    when (progress) {
                        is DownloadProgress.Completed -> {
                            historyRepository.addRecord(progress.record)
                            _uiState.update {
                                it.copy(snackbarMessage = "视频已保存至相册 Movies/VidGif")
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

    fun startRemoteGifSave() {
        val video = _uiState.value.resolvedVideo ?: return
        val variant = _uiState.value.selectedVariant ?: return
        if (_uiState.value.isRemoteBusy) return

        val isNativeGif = video.mediaKind == MediaKind.GIF || variant.isGif
        val options = if (isNativeGif) {
            GifConversionOptions(
                startMs = 0L,
                endMs = Mp4ToGifConverter.MAX_GIF_DURATION_MS,
                fps = 15,
                targetWidth = 480
            )
        } else {
            GifConversionOptions(
                startMs = 0L,
                endMs = Mp4ToGifConverter.DEFAULT_REMOTE_VIDEO_GIF_CLIP_MS,
                fps = 12,
                targetWidth = 480
            )
        }

        val settings = _uiState.value.settings
        val cloudGifEndpoint = if (settings.preferCloudGif && settings.customResolverUrl.isNotBlank()) {
            CustomApiResolver.buildCloudGifEndpoint(settings.customResolverUrl)
        } else {
            null
        }

        remoteGifJob?.cancel()
        _uiState.update { it.copy(downloadProgress = DownloadProgress.Idle) }
        remoteGifJob = viewModelScope.launch {
            try {
                mp4ToGifConverter.downloadAndConvertRemoteToGif(
                    videoInfo = video,
                    variant = variant,
                    options = options,
                    cloudGifEndpoint = cloudGifEndpoint
                ).collect { progress ->
                    _uiState.update { it.copy(remoteGifProgress = progress) }
                    when (progress) {
                        is GifConversionProgress.Completed -> {
                            historyRepository.addRecord(progress.record)
                            _uiState.update {
                                it.copy(snackbarMessage = "GIF 动图已保存至相册 Pictures/VidGif")
                            }
                        }
                        is GifConversionProgress.Failed -> {
                            _uiState.update {
                                it.copy(snackbarMessage = "生成 GIF 失败：${progress.message}")
                            }
                        }
                        else -> Unit
                    }
                }
            } catch (_: CancellationException) {
                _uiState.update {
                    it.copy(
                        remoteGifProgress = GifConversionProgress.Cancelled,
                        snackbarMessage = "已取消生成 GIF"
                    )
                }
            }
        }
    }

    fun cancelRemoteGifSave() {
        remoteGifJob?.cancel()
        remoteGifJob = null
    }

    // --- Local MP4 -> GIF Converter ---

    fun selectLocalVideoForGif(uri: Uri, overrideTitle: String? = null) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    gifConverter = it.gifConverter.copy(
                        isInspecting = true,
                        inspectError = null,
                        progress = GifConversionProgress.Idle
                    )
                )
            }
            val result = mp4ToGifConverter.inspectLocalVideo(uri)
            result.fold(
                onSuccess = { meta ->
                    val resolvedMeta = if (!overrideTitle.isNullOrBlank()) {
                        meta.copy(displayName = overrideTitle)
                    } else {
                        meta
                    }
                    val totalSec = (resolvedMeta.durationMs / 1000f).coerceAtLeast(0.5f)
                    val defaultEnd = min(totalSec, 10f)
                    _uiState.update {
                        it.copy(
                            gifConverter = GifConverterUiState(
                                selectedVideo = resolvedMeta,
                                isInspecting = false,
                                startSec = 0f,
                                endSec = defaultEnd,
                                fps = it.gifConverter.fps,
                                targetWidth = it.gifConverter.targetWidth
                            )
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            gifConverter = it.gifConverter.copy(
                                isInspecting = false,
                                inspectError = err.message ?: "无法读取所选视频文件"
                            )
                        )
                    }
                }
            )
        }
    }

    fun openRecordInGifConverter(record: DownloadRecord) {
        selectTab(1)
        selectLocalVideoForGif(Uri.parse(record.contentUri), overrideTitle = record.title)
    }

    fun updateGifRange(startSec: Float, endSec: Float) {
        val meta = _uiState.value.gifConverter.selectedVideo ?: return
        val maxDuration = (meta.durationMs / 1000f).coerceAtLeast(0.5f)
        val clampedStart = startSec.coerceIn(0f, (maxDuration - 0.5f).coerceAtLeast(0f))
        val clampedEnd = endSec.coerceIn(
            (clampedStart + 0.5f).coerceAtMost(maxDuration),
            min(maxDuration, clampedStart + 20f)
        )
        _uiState.update {
            it.copy(
                gifConverter = it.gifConverter.copy(
                    startSec = clampedStart,
                    endSec = clampedEnd,
                    progress = if (it.gifConverter.isBusy) it.gifConverter.progress else GifConversionProgress.Idle
                )
            )
        }
    }

    fun updateGifFps(fps: Int) {
        _uiState.update {
            it.copy(
                gifConverter = it.gifConverter.copy(
                    fps = fps,
                    progress = if (it.gifConverter.isBusy) it.gifConverter.progress else GifConversionProgress.Idle
                )
            )
        }
    }

    fun updateGifTargetWidth(width: Int) {
        _uiState.update {
            it.copy(
                gifConverter = it.gifConverter.copy(
                    targetWidth = width,
                    progress = if (it.gifConverter.isBusy) it.gifConverter.progress else GifConversionProgress.Idle
                )
            )
        }
    }

    fun startLocalGifConversion() {
        val converterState = _uiState.value.gifConverter
        val meta = converterState.selectedVideo ?: return
        if (converterState.isBusy) return

        val options = GifConversionOptions(
            startMs = (converterState.startSec * 1000f).toLong(),
            endMs = (converterState.endSec * 1000f).toLong(),
            fps = converterState.fps,
            targetWidth = converterState.targetWidth
        )

        localGifJob?.cancel()
        localGifJob = viewModelScope.launch {
            try {
                mp4ToGifConverter.convertLocalVideo(
                    uri = Uri.parse(meta.uri),
                    title = meta.displayName,
                    options = options
                ).collect { progress ->
                    _uiState.update {
                        it.copy(gifConverter = it.gifConverter.copy(progress = progress))
                    }
                    when (progress) {
                        is GifConversionProgress.Completed -> {
                            historyRepository.addRecord(progress.record)
                            _uiState.update {
                                it.copy(snackbarMessage = "GIF 已保存至相册 Pictures/VidGif")
                            }
                        }
                        is GifConversionProgress.Failed -> {
                            _uiState.update {
                                it.copy(snackbarMessage = "转换失败：${progress.message}")
                            }
                        }
                        else -> Unit
                    }
                }
            } catch (_: CancellationException) {
                _uiState.update {
                    it.copy(
                        gifConverter = it.gifConverter.copy(progress = GifConversionProgress.Cancelled),
                        snackbarMessage = "已取消 GIF 转换"
                    )
                }
            }
        }
    }

    fun cancelLocalGifConversion() {
        localGifJob?.cancel()
        localGifJob = null
    }

    // --- History & Settings ---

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

    fun updatePreferCloudGif(prefer: Boolean) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(preferCloudGif = prefer) }
        }
    }

    fun updateAutoCheckUpdates(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.update { it.copy(autoCheckUpdates = enabled) }
        }
    }

    fun checkForUpdates(userInitiated: Boolean = true) {
        if (updateCheckJob?.isActive == true) return
        updateCheckJob = viewModelScope.launch {
            if (userInitiated) {
                _uiState.update { it.copy(updateState = UpdateCheckState.Checking) }
            }
            val result = appUpdateChecker.checkForUpdate()
            _uiState.update { state ->
                when (result) {
                    is UpdateCheckState.UpdateAvailable -> state.copy(
                        updateState = result,
                        showUpdateDialog = true
                    )
                    is UpdateCheckState.UpToDate -> state.copy(
                        updateState = result,
                        snackbarMessage = if (userInitiated) "当前已是最新版本 (v${result.currentVersion})" else state.snackbarMessage
                    )
                    is UpdateCheckState.Error -> if (userInitiated) {
                        state.copy(updateState = result)
                    } else {
                        state
                    }
                    else -> state.copy(updateState = result)
                }
            }
        }
    }

    fun dismissUpdateDialog() {
        _uiState.update { it.copy(showUpdateDialog = false) }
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
                mp4ToGifConverter = container.mp4ToGifConverter,
                historyRepository = container.historyRepository,
                settingsRepository = container.settingsRepository,
                appUpdateChecker = container.appUpdateChecker
            ) as T
        }
    }
}
