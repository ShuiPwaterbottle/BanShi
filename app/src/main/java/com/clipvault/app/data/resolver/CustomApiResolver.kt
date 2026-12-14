package com.clipvault.app.data.resolver

import com.clipvault.app.data.network.HttpClientProvider
import com.clipvault.app.domain.model.AppSettings
import com.clipvault.app.domain.model.ExtractedLink
import com.clipvault.app.domain.model.VideoInfo
import com.clipvault.app.domain.model.VideoVariant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Supports user-configured self-hosted video resolver APIs (Cobalt-compatible JSON POST API).
 * Useful as a reliable backend for Instagram, X, or higher-resolution Bilibili streams.
 */
class CustomApiResolver(
    private val client: OkHttpClient = HttpClientProvider.apiClient,
    private val json: Json = HttpClientProvider.json
) : VideoResolver {

    override suspend fun resolve(link: ExtractedLink, settings: AppSettings): Result<VideoInfo> {
        val endpoint = settings.customResolverUrl.trim()
        if (endpoint.isBlank()) {
            return Result.failure(ResolverException("未配置自定义解析服务地址"))
        }

        return withContext(Dispatchers.IO) {
            runCatching {
                val quality = settings.preferredQuality.maxHeight.coerceAtMost(1080).toString()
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
                "连接正常 (HTTP ${response.code})"
            }
        }
    }

    internal fun parseCustomResponse(rawBody: String, link: ExtractedLink): VideoInfo {
        val root = runCatching { json.parseToJsonElement(rawBody).jsonObject }
            .getOrElse { throw ResolverException("自定义解析服务返回的不是有效 JSON") }

        val status = root["status"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (status == "error") {
            val errCode = root["error"]?.jsonObject?.get("code")?.jsonPrimitive?.contentOrNull
            throw ResolverException("自定义解析服务失败：${errCode ?: "未知错误"}")
        }

        val variants = mutableListOf<VideoVariant>()
        var thumb: String? = null
        var title = "${link.platform.displayName} 视频"

        when (status) {
            "tunnel", "redirect", "stream" -> {
                val directUrl = root["url"]?.jsonPrimitive?.contentOrNull
                    ?: throw ResolverException("解析响应缺少视频下载地址")
                val filename = root["filename"]?.jsonPrimitive?.contentOrNull
                if (!filename.isNullOrBlank()) {
                    title = filename.removeSuffix(".mp4").removeSuffix(".webm")
                }
                variants += VideoVariant(
                    id = "custom_0",
                    label = "默认画质 MP4",
                    downloadUrl = directUrl,
                    mediaIndex = 0
                )
            }

            "picker" -> {
                val picker = root["picker"]?.jsonArray.orEmpty()
                picker.forEachIndexed { idx, element ->
                    val item: JsonObject = element.jsonObject
                    val type = item["type"]?.jsonPrimitive?.contentOrNull
                    val itemUrl = item["url"]?.jsonPrimitive?.contentOrNull
                    if (itemUrl != null && (type == null || type == "video" || type == "gif")) {
                        if (thumb == null) {
                            thumb = item["thumb"]?.jsonPrimitive?.contentOrNull
                        }
                        variants += VideoVariant(
                            id = "custom_picker_$idx",
                            label = "视频 ${variants.size + 1} · MP4",
                            downloadUrl = itemUrl,
                            mediaIndex = variants.size
                        )
                    }
                }
            }

            else -> {
                // Support generic simple JSON {"url": "...", "title": "...", "thumbnail": "..."}
                val directUrl = root["url"]?.jsonPrimitive?.contentOrNull
                if (!directUrl.isNullOrBlank()) {
                    title = root["title"]?.jsonPrimitive?.contentOrNull ?: title
                    thumb = root["thumbnail"]?.jsonPrimitive?.contentOrNull
                    variants += VideoVariant(
                        id = "custom_generic_0",
                        label = "MP4 视频",
                        downloadUrl = directUrl
                    )
                }
            }
        }

        if (variants.isEmpty()) {
            throw ResolverException("自定义解析服务未返回可下载的视频流")
        }

        return VideoInfo(
            platform = link.platform,
            sourceUrl = link.normalizedUrl,
            title = title,
            author = link.platform.displayName,
            thumbnailUrl = thumb,
            variants = variants,
            resolverSource = "自定义解析服务"
        )
    }
}
