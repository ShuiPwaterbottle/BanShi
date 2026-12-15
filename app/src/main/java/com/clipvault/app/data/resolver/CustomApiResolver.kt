package com.clipvault.app.data.resolver

import com.clipvault.app.data.network.HttpClientProvider
import com.clipvault.app.data.network.asArrayOrEmpty
import com.clipvault.app.data.network.asBooleanOrNull
import com.clipvault.app.data.network.asDoubleOrNull
import com.clipvault.app.data.network.asIntOrNull
import com.clipvault.app.data.network.asLongOrNull
import com.clipvault.app.data.network.asObjectOrNull
import com.clipvault.app.data.network.asStringOrNull
import com.clipvault.app.domain.model.AppSettings
import com.clipvault.app.domain.model.ExtractedLink
import com.clipvault.app.domain.model.MediaKind
import com.clipvault.app.domain.model.VideoInfo
import com.clipvault.app.domain.model.VideoPage
import com.clipvault.app.domain.model.VideoVariant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Supports user-configured self-hosted video resolver APIs (Cobalt-compatible JSON POST API
 * with VidGif rich metadata, X GIF detection, multi-variant / Bilibili DASH merge, and cloud GIF).
 */
class CustomApiResolver(
    private val client: OkHttpClient = HttpClientProvider.apiClient,
    private val json: Json = HttpClientProvider.json
) : VideoResolver {

    companion object {
        /**
         * Derives the VidGif cloud FFmpeg GIF conversion endpoint (`.../gif`) from a
         * configured custom resolver URL (e.g. `http://host/r/secret/` -> `http://host/r/secret/gif`).
         */
        fun buildCloudGifEndpoint(customResolverUrl: String): String? {
            val trimmed = customResolverUrl.trim()
            if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
                return null
            }
            val withoutTrailing = trimmed.trimEnd('/')
            val base = if (withoutTrailing.endsWith("/resolve")) {
                withoutTrailing.removeSuffix("/resolve")
            } else {
                withoutTrailing
            }
            return "$base/gif"
        }
    }

    override suspend fun resolve(link: ExtractedLink, settings: AppSettings): Result<VideoInfo> {
        val endpoint = settings.customResolverUrl.trim()
        if (endpoint.isBlank()) {
            return Result.failure(ResolverException("未配置自定义解析服务地址"))
        }

        return withContext(Dispatchers.IO) {
            runCatching {
                val quality = settings.preferredQuality.maxHeight.coerceIn(360, 2160).toString()
                val escapedUrl = link.normalizedUrl.replace("\\", "\\\\").replace("\"", "\\\"")
                val payload = """{"url":"$escapedUrl","videoQuality":"$quality"}"""

                val request = Request.Builder()
                    .url(endpoint)
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/json")
                    .header("User-Agent", HttpClientProvider.DEFAULT_USER_AGENT)
                    .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()

                client.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        throw ResolverException("自定义解析服务返回错误 (HTTP ${response.code})")
                    }
                    parseCustomResponse(body, link)
                }
            }
        }
    }

    suspend fun testConnection(endpointUrl: String): Result<String> = withContext(Dispatchers.IO) {
        val trimmed = endpointUrl.trim()
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            return@withContext Result.failure(ResolverException("地址必须以 http:// 或 https:// 开头"))
        }
        runCatching {
            val request = Request.Builder()
                .url(trimmed)
                .header("Accept", "application/json")
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw ResolverException("服务返回 HTTP ${response.code}")
                }
                val root = runCatching { json.parseToJsonElement(body).asObjectOrNull() }.getOrNull()
                val service = root?.get("service").asStringOrNull()
                val version = root?.get("version").asStringOrNull()
                val caps = root?.get("capabilities").asObjectOrNull()
                if (!service.isNullOrBlank() && !version.isNullOrBlank()) {
                    val features = buildList {
                        if (caps?.get("bilibiliDashMerge").asBooleanOrNull() == true) add("1080P合并")
                        if (caps?.get("cloudGif").asBooleanOrNull() == true) add("云端GIF")
                    }
                    if (features.isNotEmpty()) {
                        "$service v$version (${features.joinToString(" / ")})"
                    } else {
                        "$service v$version (HTTP ${response.code})"
                    }
                } else {
                    "连接正常 (HTTP ${response.code})"
                }
            }
        }
    }

    internal fun parseCustomResponse(rawBody: String, link: ExtractedLink): VideoInfo {
        val root = runCatching { json.parseToJsonElement(rawBody).asObjectOrNull() }
            .getOrNull()
            ?: throw ResolverException("自定义解析服务返回的不是有效 JSON")

        val status = root["status"].asStringOrNull().orEmpty()
        if (status == "error") {
            val errCode = root["error"].asObjectOrNull()?.get("code").asStringOrNull()
            throw ResolverException("自定义解析服务失败：${errCode ?: "未知错误"}")
        }

        val richTitle = root["title"].asStringOrNull()?.trim()?.takeIf { it.isNotBlank() }
        val richAuthor = root["author"].asStringOrNull()?.trim()?.takeIf { it.isNotBlank() }
        val richAuthorHandle = root["authorHandle"].asStringOrNull()?.trim()?.takeIf { it.isNotBlank() }
        var thumb: String? = root["thumbnail"].asStringOrNull()?.trim()?.takeIf { it.isNotBlank() }
        val durationSec = root["duration"].asIntOrNull()
            ?: root["duration"].asDoubleOrNull()?.roundToInt()?.takeIf { it > 0 }
        val rootIsGif = root["isGif"].asBooleanOrNull()

        val pages = root["pages"].asArrayOrEmpty().mapNotNull { elem ->
            val obj = elem.asObjectOrNull() ?: return@mapNotNull null
            val pageNum = obj["page"].asIntOrNull() ?: return@mapNotNull null
            val cid = obj["cid"].asLongOrNull() ?: 0L
            val pageTitle = obj["title"].asStringOrNull().orEmpty().ifBlank { "P$pageNum" }
            val pageDur = obj["duration"].asIntOrNull() ?: 0
            VideoPage(
                page = pageNum,
                cid = cid,
                title = pageTitle,
                durationSeconds = pageDur
            )
        }
        val currentPage = root["currentPage"].asIntOrNull() ?: link.pageIndex

        val variants = mutableListOf<VideoVariant>()
        var title = richTitle ?: "${link.platform.displayName} 视频"

        val rootVariants = root["variants"].asArrayOrEmpty()
        if (rootVariants.isNotEmpty()) {
            rootVariants.forEachIndexed { idx, elem ->
                val obj = elem.asObjectOrNull() ?: return@forEachIndexed
                val vUrl = obj["url"].asStringOrNull()?.takeIf { it.isNotBlank() } ?: return@forEachIndexed
                val w = obj["width"].asIntOrNull()
                val h = obj["height"].asIntOrNull()
                val vIsGif = obj["isGif"].asBooleanOrNull()
                    ?: rootIsGif
                    ?: vUrl.contains("/tweet_video/", ignoreCase = true)
                val label = obj["label"].asStringOrNull()?.takeIf { it.isNotBlank() }
                    ?: buildFallbackVariantLabel(w, h, vIsGif)
                val sizeBytes = obj["fileSize"].asLongOrNull()?.takeIf { it > 0L }
                variants += VideoVariant(
                    id = obj["id"].asStringOrNull()?.takeIf { it.isNotBlank() } ?: "custom_v_$idx",
                    label = label,
                    downloadUrl = vUrl,
                    width = w,
                    height = h,
                    fileSizeBytes = sizeBytes,
                    mediaIndex = 0,
                    isGif = vIsGif
                )
            }
        }

        if (variants.isEmpty()) {
            when (status) {
                "tunnel", "redirect", "stream" -> {
                    val directUrl = root["url"].asStringOrNull()
                        ?: throw ResolverException("解析响应缺少视频下载地址")
                    if (richTitle == null) {
                        val filename = root["filename"].asStringOrNull()
                        if (!filename.isNullOrBlank()) {
                            title = filename.removeSuffix(".mp4").removeSuffix(".webm")
                        }
                    }
                    val w = root["width"].asIntOrNull()
                    val h = root["height"].asIntOrNull()
                    val sizeBytes = root["fileSize"].asLongOrNull()?.takeIf { it > 0L }
                    val isItemGif = rootIsGif ?: directUrl.contains("/tweet_video/", ignoreCase = true)
                    val label = root["qualityLabel"].asStringOrNull()?.takeIf { it.isNotBlank() }
                        ?: buildFallbackVariantLabel(w, h, isItemGif)
                    variants += VideoVariant(
                        id = "custom_0",
                        label = label,
                        downloadUrl = directUrl,
                        width = w,
                        height = h,
                        fileSizeBytes = sizeBytes,
                        mediaIndex = 0,
                        isGif = isItemGif
                    )
                }

                "picker" -> {
                    val picker = root["picker"].asArrayOrEmpty()
                    picker.forEachIndexed { idx, element ->
                        val item = element.asObjectOrNull() ?: return@forEachIndexed
                        val type = item["type"].asStringOrNull()
                        val itemUrl = item["url"].asStringOrNull()
                        if (itemUrl != null && (type == null || type == "video" || type == "gif")) {
                            if (thumb == null) {
                                thumb = item["thumb"].asStringOrNull()
                            }
                            val w = item["width"].asIntOrNull()
                            val h = item["height"].asIntOrNull()
                            val itemIsGif = item["isGif"].asBooleanOrNull()
                                ?: type.equals("gif", ignoreCase = true)
                                || itemUrl.contains("/tweet_video/", ignoreCase = true)
                            val label = item["label"].asStringOrNull()?.takeIf { it.isNotBlank() }
                                ?: "${if (itemIsGif) "GIF" else "视频"} ${variants.size + 1} · ${if (itemIsGif) "GIF 源" else "MP4"}"
                            variants += VideoVariant(
                                id = "custom_picker_$idx",
                                label = label,
                                downloadUrl = itemUrl,
                                width = w,
                                height = h,
                                mediaIndex = variants.size,
                                isGif = itemIsGif
                            )
                        }
                    }
                }

                else -> {
                    val directUrl = root["url"].asStringOrNull()
                    if (!directUrl.isNullOrBlank()) {
                        val isItemGif = rootIsGif ?: directUrl.contains("/tweet_video/", ignoreCase = true)
                        variants += VideoVariant(
                            id = "custom_generic_0",
                            label = if (isItemGif) "原画质 GIF 源" else "MP4 视频",
                            downloadUrl = directUrl,
                            isGif = isItemGif
                        )
                    }
                }
            }
        }

        if (variants.isEmpty()) {
            throw ResolverException("自定义解析服务未返回可下载的视频流")
        }

        val mediaKind = if (rootIsGif == true || variants.all { it.isGif }) {
            MediaKind.GIF
        } else {
            MediaKind.VIDEO
        }

        return VideoInfo(
            platform = link.platform,
            sourceUrl = link.normalizedUrl,
            title = title,
            author = richAuthor ?: link.platform.displayName,
            authorHandle = richAuthorHandle,
            thumbnailUrl = thumb,
            durationSeconds = durationSec,
            variants = variants,
            pages = pages,
            currentPage = currentPage,
            resolverSource = "云端自托管服务",
            mediaKind = mediaKind
        )
    }

    private fun buildFallbackVariantLabel(width: Int?, height: Int?, isGif: Boolean): String {
        val suffix = if (isGif) "GIF 源" else "MP4"
        return when {
            width != null && height != null -> "${min(width, height)}p $suffix"
            height != null -> "${height}p $suffix"
            else -> if (isGif) "原画质 GIF 源" else "默认画质 MP4"
        }
    }
}
