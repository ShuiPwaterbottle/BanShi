package com.clipvault.app.data.update

import com.clipvault.app.BuildConfig
import com.clipvault.app.data.network.HttpClientProvider
import com.clipvault.app.data.network.asArrayOrEmpty
import com.clipvault.app.data.network.asLongOrNull
import com.clipvault.app.data.network.asObjectOrNull
import com.clipvault.app.data.network.asStringOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

data class AppReleaseInfo(
    val tagName: String,
    val versionName: String,
    val releaseName: String,
    val changelog: String,
    val htmlUrl: String,
    val apkDownloadUrl: String?,
    val apkSizeBytes: Long?,
    val publishedAt: String?
)

sealed interface UpdateCheckState {
    data object Idle : UpdateCheckState
    data object Checking : UpdateCheckState
    data class UpToDate(val currentVersion: String, val latestVersion: String) : UpdateCheckState
    data class UpdateAvailable(val release: AppReleaseInfo) : UpdateCheckState
    data class Error(val message: String) : UpdateCheckState
}

/**
 * Checks GitHub Releases API for newer BanShi APK builds.
 */
class AppUpdateChecker(
    private val client: OkHttpClient = HttpClientProvider.apiClient,
    private val json: Json = HttpClientProvider.json,
    private val latestReleaseApiUrl: String = DEFAULT_LATEST_RELEASE_API
) {
    companion object {
        const val REPO_RELEASES_PAGE = "https://github.com/ShuiPwaterbottle/BanShi/releases"
        const val DEFAULT_LATEST_RELEASE_API =
            "https://api.github.com/repos/ShuiPwaterbottle/BanShi/releases/latest"

        internal fun normalizeVersion(raw: String): String =
            raw.trim().removePrefix("v").removePrefix("V").substringBefore("-").trim()

        /**
         * Returns true if [remoteTag] represents a strictly newer semantic version than [currentVersion].
         */
        fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
            val remoteParts = normalizeVersion(remoteTag)
                .split(".")
                .map { it.toIntOrNull() ?: 0 }
            val currentParts = normalizeVersion(currentVersion)
                .split(".")
                .map { it.toIntOrNull() ?: 0 }

            if (remoteParts.isEmpty() || remoteParts.all { it == 0 }) return false
            val maxLen = maxOf(remoteParts.size, currentParts.size)
            for (i in 0 until maxLen) {
                val r = remoteParts.getOrElse(i) { 0 }
                val c = currentParts.getOrElse(i) { 0 }
                if (r != c) return r > c
            }
            return false
        }
    }

    suspend fun checkForUpdate(
        currentVersion: String = BuildConfig.VERSION_NAME
    ): UpdateCheckState = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder()
                .url(latestReleaseApiUrl)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "BanShi/$currentVersion (Android)")
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@runCatching UpdateCheckState.Error("检查更新失败 (HTTP ${response.code})")
                }
                parseLatestReleaseResponse(body, currentVersion)
            }
        }.getOrElse { err ->
            UpdateCheckState.Error("检查更新失败：${err.message ?: "网络连接异常"}")
        }
    }

    internal fun parseLatestReleaseResponse(
        rawBody: String,
        currentVersion: String
    ): UpdateCheckState {
        val root = runCatching { json.parseToJsonElement(rawBody).asObjectOrNull() }.getOrNull()
            ?: return UpdateCheckState.Error("更新接口返回的数据格式无效")

        val tagName = root["tag_name"].asStringOrNull()?.trim().orEmpty()
        if (tagName.isBlank()) {
            return UpdateCheckState.Error("未获取到最新版本号")
        }

        val normalizedRemote = normalizeVersion(tagName)
        if (!isNewerVersion(tagName, currentVersion)) {
            return UpdateCheckState.UpToDate(
                currentVersion = normalizeVersion(currentVersion),
                latestVersion = normalizedRemote
            )
        }

        val releaseName = root["name"].asStringOrNull()?.trim().orEmpty().ifBlank { "BanShi $tagName" }
        val changelog = root["body"].asStringOrNull()?.trim().orEmpty()
        val htmlUrl = root["html_url"].asStringOrNull()?.trim().orEmpty().ifBlank { REPO_RELEASES_PAGE }
        val publishedAt = root["published_at"].asStringOrNull()?.trim()

        val assets = root["assets"].asArrayOrEmpty().mapNotNull { it.asObjectOrNull() }
        val apkAsset = assets.firstOrNull { asset ->
            val name = asset["name"].asStringOrNull().orEmpty()
            name.endsWith(".apk", ignoreCase = true) &&
                (name.contains("BanShi", ignoreCase = true) || name.contains("VidGif", ignoreCase = true))
        } ?: assets.firstOrNull { asset ->
            asset["name"].asStringOrNull().orEmpty().endsWith(".apk", ignoreCase = true)
        }

        val apkDownloadUrl = apkAsset?.get("browser_download_url").asStringOrNull()?.trim()
        val apkSizeBytes = apkAsset?.get("size").asLongOrNull()

        return UpdateCheckState.UpdateAvailable(
            AppReleaseInfo(
                tagName = tagName,
                versionName = normalizedRemote,
                releaseName = releaseName,
                changelog = changelog,
                htmlUrl = htmlUrl,
                apkDownloadUrl = apkDownloadUrl,
                apkSizeBytes = apkSizeBytes,
                publishedAt = publishedAt
            )
        )
    }
}
