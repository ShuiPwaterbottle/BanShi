package com.clipvault.app.di

import android.content.Context
import com.clipvault.app.data.download.VideoDownloader
import com.clipvault.app.data.gif.Mp4ToGifConverter
import com.clipvault.app.data.network.HttpClientProvider
import com.clipvault.app.data.resolver.BilibiliVideoResolver
import com.clipvault.app.data.resolver.CompositeVideoResolver
import com.clipvault.app.data.resolver.CustomApiResolver
import com.clipvault.app.data.resolver.InstagramVideoResolver
import com.clipvault.app.data.resolver.VideoResolver
import com.clipvault.app.data.resolver.XVideoResolver
import com.clipvault.app.data.storage.DownloadHistoryRepository
import com.clipvault.app.data.storage.SettingsRepository
import com.clipvault.app.data.update.AppUpdateChecker

class AppContainer(appContext: Context) {

    val customApiResolver: CustomApiResolver = CustomApiResolver(
        client = HttpClientProvider.apiClient,
        json = HttpClientProvider.json
    )

    val appUpdateChecker: AppUpdateChecker = AppUpdateChecker(
        client = HttpClientProvider.apiClient,
        json = HttpClientProvider.json
    )

    val videoResolver: VideoResolver = CompositeVideoResolver(
        xResolver = XVideoResolver(HttpClientProvider.apiClient, HttpClientProvider.json),
        instagramResolver = InstagramVideoResolver(HttpClientProvider.apiClient),
        bilibiliResolver = BilibiliVideoResolver(HttpClientProvider.apiClient, HttpClientProvider.json),
        customApiResolver = customApiResolver
    )

    val videoDownloader: VideoDownloader = VideoDownloader(
        context = appContext,
        client = HttpClientProvider.downloadClient
    )

    val mp4ToGifConverter: Mp4ToGifConverter = Mp4ToGifConverter(
        context = appContext,
        client = HttpClientProvider.downloadClient
    )

    val historyRepository: DownloadHistoryRepository = DownloadHistoryRepository(appContext)
    val settingsRepository: SettingsRepository = SettingsRepository(appContext)
}
