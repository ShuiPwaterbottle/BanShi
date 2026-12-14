package com.clipvault.app.data.resolver

import com.clipvault.app.data.network.HttpClientProvider
import com.clipvault.app.domain.model.AppSettings
import com.clipvault.app.domain.model.ExtractedLink
import com.clipvault.app.domain.model.Platform
import com.clipvault.app.domain.model.VideoInfo
import com.clipvault.app.domain.model.VideoVariant
import com.clipvault.app.domain.parser.UrlExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Resolves public X (Twitter) video posts via public open-source embed JSON APIs
 * (FxTwitter primary, VxTwitter fallback). Does not bypass private/protected accounts.
 */
class XVideoResolver(
    private val client: OkHttpClient = HttpClientProvider.apiClient,
    private val json: Json = HttpClientProvider.json,
    private val fxApiBase: String = "https://api.fxtwitter.com",
    private val vxApiBase: String = "https://api.vxtwitter.com"
) : VideoResolver {

    private val resolutionInUrlRegex = Regex("""/(\d{2,4})x(\d{2,4})/""")

    override suspend fun resolve(link: ExtractedLink, settings: AppSettings): Result<VideoInfo> {
        return withContext(Dispatchers.IO) {
            runCatching {
                val resolvedLink = if (link.contentId == null) {
                    val expanded = resolveFinalUrl(client, link.originalUrl)
                    UrlExtractor.parseSingleUrl(expanded)
                        ?: throw ResolverException("无法从短链接识别有效的 X 推文 ID")
                } else {
                    link
                }

                val tweetId = resolvedLink.contentId
                    ?: throw ResolverException("未找到有效的 X 推文链接（缺少 status ID）")

                val fxResult = runCatching { fetchFromFxTwitter(tweetId, resolvedLink.normalizedUrl) }
                if (fxResult.isSuccess) {
                    return@runCatching fxResult.getOrThrow()
                }

                val vxResult = runCatching { fetchFromVxTwitter(tweetId, resolvedLink.normalizedUrl) }
                if (vxResult.isSuccess) {
                    return@runCatching vxResult.getOrThrow()
                }

                throw fxResult.exceptionOrNull()
                    ?: vxResult.exceptionOrNull()
                    ?: ResolverException("X 视频解析失败，请确认链接是否为公开视频推文")
            }
        }
    }

    private fun fetchFromFxTwitter(tweetId: String, sourceUrl: String): VideoInfo {
        val request = Request.Builder()
            .url("$fxApiBase/status/$tweetId")
            .header("Accept", "application/json")
            .header("User-Agent", "ClipVault/1.0 (Android)")
            .get()
            .build()

        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (response.code == 404) {
                throw ResolverException("推文不存在、已被删除，或为私密账号内容")
            }
            if (!response.isSuccessful) {
                throw ResolverException("FxTwitter 接口响应异常 (HTTP ${response.code})")
            }
            return parseFxTwitterJson(body, sourceUrl)
        }
    }

    private fun fetchFromVxTwitter(tweetId: String, sourceUrl: String): VideoInfo {
        val request = Request.Builder()
            .url("$vxApiBase/Twitter/status/$tweetId")
            .header("Accept", "application/json")
            .header("User-Agent", "ClipVault/1.0 (Android)")
            .get()
            .build()

        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw ResolverException("VxTwitter 接口响应异常 (HTTP ${response.code})")
            }
            return parseVxTwitterJson(body, sourceUrl)
        }
    }

    internal fun parseFxTwitterJson(rawBody: String, sourceUrl: String): VideoInfo {
        val root = json.parseToJsonElement(rawBody).jsonObject
        val tweet = root["tweet"]?.jsonObject
            ?: throw ResolverException("未获取到推文详情，可能为私密推文或已删除")

        val mainVideos = tweet["media"]?.jsonObject?.get("videos")?.jsonArray.orEmpty()
        val quotedTweet = tweet["quote"]?.jsonObject
        val targetTweet: JsonObject
        val videosArray = if (mainVideos.isNotEmpty()) {
            targetTweet = tweet
            mainVideos
        } else {
            val quotedVideos = quotedTweet?.get("media")?.jsonObject?.get("videos")?.jsonArray.orEmpty()
            if (quotedVideos.isNotEmpty() && quotedTweet != null) {
                targetTweet = quotedTweet
                quotedVideos
            } else {
                throw ResolverException("该 X 推文中未检测到可下载的视频内容")
            }
        }

        val authorObj = targetTweet["author"]?.jsonObject
        val authorName = authorObj?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "X 用户" }
        val screenName = authorObj?.get("screen_name")?.jsonPrimitive?.contentOrNull
        val text = targetTweet["text"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val title = text.ifBlank { "${authorName} 的 X 视频" }

        val variants = mutableListOf<VideoVariant>()
        var primaryThumb: String? = null
        var primaryDuration: Int? = null
        val multiVideo = videosArray.size > 1

        videosArray.forEachIndexed { mediaIdx, videoElem ->
            val videoObj = videoElem.jsonObject
            val thumb = videoObj["thumbnail_url"]?.jsonPrimitive?.contentOrNull
            if (primaryThumb == null && !thumb.isNullOrBlank()) {
                primaryThumb = thumb
            }
            val durationSec = videoObj["duration"]?.jsonPrimitive?.doubleOrNull?.roundToInt()
            if (primaryDuration == null && durationSec != null && durationSec > 0) {
                primaryDuration = durationSec
            }

            val defaultWidth = videoObj["width"]?.jsonPrimitive?.intOrNull
            val defaultHeight = videoObj["height"]?.jsonPrimitive?.intOrNull
            val rawVariants = videoObj["variants"]?.jsonArray.orEmpty()
            val mp4Items = mutableListOf<VideoVariant>()

            rawVariants.forEachIndexed { vIdx, variantElem ->
                val vObj = variantElem.jsonObject
                val contentType = vObj["content_type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val url = vObj["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (url.isNotBlank() && contentType.contains("mp4", ignoreCase = true)) {
                    val bitrate = vObj["bitrate"]?.jsonPrimitive?.longOrNull
                    val (w, h) = extractDimensionsFromUrl(url) ?: (defaultWidth to defaultHeight)
                    mp4Items += VideoVariant(
                        id = "x_${mediaIdx}_$vIdx",
                        label = buildQualityLabel(mediaIdx, multiVideo, w, h, bitrate),
                        downloadUrl = url,
                        width = w,
                        height = h,
                        bitrate = bitrate,
                        mediaIndex = mediaIdx
                    )
                }
            }

            if (mp4Items.isEmpty()) {
                val directUrl = videoObj["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (directUrl.isNotBlank()) {
                    val (w, h) = extractDimensionsFromUrl(directUrl) ?: (defaultWidth to defaultHeight)
                    mp4Items += VideoVariant(
                        id = "x_${mediaIdx}_direct",
                        label = buildQualityLabel(mediaIdx, multiVideo, w, h, null),
                        downloadUrl = directUrl,
                        width = w,
                        height = h,
                        mediaIndex = mediaIdx
                    )
                }
            }

            val sortedUnique = mp4Items
                .distinctBy { it.downloadUrl }
                .sortedWith(
                    compareByDescending<VideoVariant> { it.bitrate ?: 0L }
                        .thenByDescending { (it.width ?: 0) * (it.height ?: 0) }
                )
            variants += sortedUnique
        }

        if (variants.isEmpty()) {
            throw ResolverException("未提取到有效的 X MP4 视频流")
        }

        return VideoInfo(
            platform = Platform.X,
            sourceUrl = sourceUrl,
            title = title,
            author = authorName,
            authorHandle = screenName?.let { "@$it" },
            thumbnailUrl = primaryThumb,
            durationSeconds = primaryDuration,
            variants = variants,
            resolverSource = "FxTwitter 公开接口"
        )
    }

    internal fun parseVxTwitterJson(rawBody: String, sourceUrl: String): VideoInfo {
        val root = json.parseToJsonElement(rawBody).jsonObject
        val mediaExtended = root["media_extended"]?.jsonArray.orEmpty()
        val videoEntries = mediaExtended.map { it.jsonObject }.filter {
            val type = it["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
            type == "video" || type == "gif"
        }

        if (videoEntries.isEmpty()) {
            throw ResolverException("该 X 推文中未检测到视频")
        }

        val authorName = root["user_name"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "X 用户" }
        val screenName = root["user_screen_name"]?.jsonPrimitive?.contentOrNull
        val text = root["text"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val title = text.ifBlank { "${authorName} 的 X 视频" }
        val multiVideo = videoEntries.size > 1

        val variants = videoEntries.mapIndexedNotNull { idx, item ->
            val url = item["url"]?.jsonPrimitive?.contentOrNull ?: return@mapIndexedNotNull null
            val sizeObj = item["size"]?.jsonObject
            val w = sizeObj?.get("width")?.jsonPrimitive?.intOrNull
            val h = sizeObj?.get("height")?.jsonPrimitive?.intOrNull
            VideoVariant(
                id = "vx_$idx",
                label = buildQualityLabel(idx, multiVideo, w, h, null),
                downloadUrl = url,
                width = w,
                height = h,
                mediaIndex = idx
            )
        }

        val thumb = videoEntries.firstOrNull()?.get("thumbnail_url")?.jsonPrimitive?.contentOrNull
        val durationMs = videoEntries.firstOrNull()?.get("duration_millis")?.jsonPrimitive?.longOrNull

        return VideoInfo(
            platform = Platform.X,
            sourceUrl = sourceUrl,
            title = title,
            author = authorName,
            authorHandle = screenName?.let { "@$it" },
            thumbnailUrl = thumb,
            durationSeconds = durationMs?.let { (it / 1000L).toInt() },
            variants = variants,
            resolverSource = "VxTwitter 公开接口"
        )
    }

    private fun extractDimensionsFromUrl(url: String): Pair<Int?, Int?>? {
        val match = resolutionInUrlRegex.find(url) ?: return null
        val w = match.groupValues[1].toIntOrNull()
        val h = match.groupValues[2].toIntOrNull()
        return if (w != null && h != null) w to h else null
    }

    private fun buildQualityLabel(
        mediaIdx: Int,
        multiVideo: Boolean,
        width: Int?,
        height: Int?,
        bitrate: Long?
    ): String {
        val prefix = if (multiVideo) "视频 ${mediaIdx + 1} · " else ""
        val qualityPart = when {
            width != null && height != null -> {
                val shortSide = min(width, height)
                "${shortSide}p MP4"
            }
            bitrate != null && bitrate > 0 -> {
                val kbps = bitrate / 1000L
                if (kbps >= 1000) String.format(Locale.US, "%.1f Mbps MP4", kbps / 1000.0) else "${kbps} kbps MP4"
            }
            else -> "标准 MP4"
        }
        return "$prefix$qualityPart"
    }
}
