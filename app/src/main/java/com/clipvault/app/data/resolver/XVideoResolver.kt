package com.clipvault.app.data.resolver

import com.clipvault.app.data.network.HttpClientProvider
import com.clipvault.app.data.network.asArrayOrEmpty
import com.clipvault.app.data.network.asDoubleOrNull
import com.clipvault.app.data.network.asIntOrNull
import com.clipvault.app.data.network.asLongOrNull
import com.clipvault.app.data.network.asObjectOrNull
import com.clipvault.app.data.network.asStringOrNull
import com.clipvault.app.domain.model.AppSettings
import com.clipvault.app.domain.model.ExtractedLink
import com.clipvault.app.domain.model.MediaKind
import com.clipvault.app.domain.model.Platform
import com.clipvault.app.domain.model.VideoInfo
import com.clipvault.app.domain.model.VideoVariant
import com.clipvault.app.domain.parser.UrlExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Resolves public X (Twitter) video and GIF posts via public open-source embed JSON APIs
 * (FxTwitter primary, VxTwitter fallback). Automatically distinguishes X GIFs from videos
 * via media type ("gif") and CDN path ("/tweet_video/").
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
                    val expanded = resolveRedirectLocation(client, link.originalUrl)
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
                    ?: ResolverException("X 视频/动图解析失败，请确认链接是否为公开推文")
            }
        }
    }

    private fun fetchFromFxTwitter(tweetId: String, sourceUrl: String): VideoInfo {
        val request = Request.Builder()
            .url("$fxApiBase/status/$tweetId")
            .header("Accept", "application/json")
            .header("User-Agent", "VidGif/1.1 (Android)")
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
            .header("User-Agent", "VidGif/1.1 (Android)")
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

    private fun extractFxMediaEntries(tweet: JsonObject): List<JsonElement> {
        val mediaObj = tweet["media"].asObjectOrNull() ?: return emptyList()
        val fromVideos = mediaObj["videos"].asArrayOrEmpty()
        if (fromVideos.isNotEmpty()) return fromVideos

        // Some FxTwitter responses place animated GIFs under media.all with type == "gif"
        return mediaObj["all"].asArrayOrEmpty().filter { elem ->
            val type = elem.asObjectOrNull()?.get("type").asStringOrNull().orEmpty()
            type.equals("video", ignoreCase = true) ||
                type.equals("gif", ignoreCase = true) ||
                type.equals("animated_gif", ignoreCase = true)
        }
    }

    internal fun parseFxTwitterJson(rawBody: String, sourceUrl: String): VideoInfo {
        val root = json.parseToJsonElement(rawBody).asObjectOrNull()
            ?: throw ResolverException("FxTwitter 返回了无效响应")
        val tweet = root["tweet"].asObjectOrNull()
            ?: throw ResolverException("未获取到推文详情，可能为私密推文或已删除")

        val mainVideos = extractFxMediaEntries(tweet)
        val quotedTweet = tweet["quote"].asObjectOrNull()
        val targetTweet: JsonObject
        val videosArray = if (mainVideos.isNotEmpty()) {
            targetTweet = tweet
            mainVideos
        } else {
            val quotedVideos = quotedTweet?.let { extractFxMediaEntries(it) }.orEmpty()
            if (quotedVideos.isNotEmpty() && quotedTweet != null) {
                targetTweet = quotedTweet
                quotedVideos
            } else {
                throw ResolverException("该 X 推文中未检测到可下载的视频或 GIF 动图")
            }
        }

        val authorObj = targetTweet["author"].asObjectOrNull()
        val authorName = authorObj?.get("name").asStringOrNull().orEmpty().ifBlank { "X 用户" }
        val screenName = authorObj?.get("screen_name").asStringOrNull()
        val text = targetTweet["text"].asStringOrNull().orEmpty().trim()

        val variants = mutableListOf<VideoVariant>()
        var primaryThumb: String? = null
        var primaryDuration: Int? = null
        var detectedGif = false
        val multiVideo = videosArray.size > 1

        videosArray.forEachIndexed { mediaIdx, videoElem ->
            val videoObj = videoElem.asObjectOrNull() ?: return@forEachIndexed
            val itemType = videoObj["type"].asStringOrNull().orEmpty()
            val topUrl = videoObj["url"].asStringOrNull().orEmpty()
            val isItemGif = isGifMedia(itemType, topUrl)
            if (isItemGif) detectedGif = true

            val thumb = videoObj["thumbnail_url"].asStringOrNull()
            if (primaryThumb == null && !thumb.isNullOrBlank()) {
                primaryThumb = thumb
            }
            val durationSec = videoObj["duration"].asDoubleOrNull()?.roundToInt()
            if (primaryDuration == null && durationSec != null && durationSec > 0) {
                primaryDuration = durationSec
            }

            val defaultWidth = videoObj["width"].asIntOrNull()
            val defaultHeight = videoObj["height"].asIntOrNull()
            val rawVariants = videoObj["variants"].asArrayOrEmpty()
            val mp4Items = mutableListOf<VideoVariant>()

            rawVariants.forEachIndexed { vIdx, variantElem ->
                val vObj = variantElem.asObjectOrNull() ?: return@forEachIndexed
                val contentType = vObj["content_type"].asStringOrNull().orEmpty()
                val url = vObj["url"].asStringOrNull().orEmpty()
                if (url.isNotBlank() && contentType.contains("mp4", ignoreCase = true)) {
                    val variantIsGif = isItemGif || isGifMedia(itemType, url)
                    if (variantIsGif) detectedGif = true
                    val bitrate = vObj["bitrate"].asLongOrNull()
                    val (w, h) = extractDimensionsFromUrl(url) ?: (defaultWidth to defaultHeight)
                    mp4Items += VideoVariant(
                        id = "x_${mediaIdx}_$vIdx",
                        label = buildQualityLabel(mediaIdx, multiVideo, w, h, bitrate, variantIsGif),
                        downloadUrl = url,
                        width = w,
                        height = h,
                        bitrate = bitrate,
                        mediaIndex = mediaIdx,
                        isGif = variantIsGif
                    )
                }
            }

            if (mp4Items.isEmpty() && topUrl.isNotBlank()) {
                val (w, h) = extractDimensionsFromUrl(topUrl) ?: (defaultWidth to defaultHeight)
                mp4Items += VideoVariant(
                    id = "x_${mediaIdx}_direct",
                    label = buildQualityLabel(mediaIdx, multiVideo, w, h, null, isItemGif),
                    downloadUrl = topUrl,
                    width = w,
                    height = h,
                    mediaIndex = mediaIdx,
                    isGif = isItemGif
                )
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
            throw ResolverException("未提取到有效的 X 视频或 GIF 流")
        }

        val mediaKind = if (detectedGif && variants.all { it.isGif }) MediaKind.GIF else MediaKind.VIDEO
        val fallbackLabel = if (mediaKind == MediaKind.GIF) "GIF 动图" else "视频"
        val title = text.ifBlank { "${authorName} 的 X $fallbackLabel" }

        return VideoInfo(
            platform = Platform.X,
            sourceUrl = sourceUrl,
            title = title,
            author = authorName,
            authorHandle = screenName?.let { "@$it" },
            thumbnailUrl = primaryThumb,
            durationSeconds = primaryDuration,
            variants = variants,
            resolverSource = "FxTwitter 公开接口",
            mediaKind = mediaKind
        )
    }

    internal fun parseVxTwitterJson(rawBody: String, sourceUrl: String): VideoInfo {
        val root = json.parseToJsonElement(rawBody).asObjectOrNull()
            ?: throw ResolverException("VxTwitter 返回了无效响应")
        val mediaExtended = root["media_extended"].asArrayOrEmpty()
        val videoEntries = mediaExtended.mapNotNull { it.asObjectOrNull() }.filter {
            val type = it["type"].asStringOrNull().orEmpty()
            type.equals("video", ignoreCase = true) ||
                type.equals("gif", ignoreCase = true) ||
                type.equals("animated_gif", ignoreCase = true)
        }

        if (videoEntries.isEmpty()) {
            throw ResolverException("该 X 推文中未检测到视频或 GIF")
        }

        val authorName = root["user_name"].asStringOrNull().orEmpty().ifBlank { "X 用户" }
        val screenName = root["user_screen_name"].asStringOrNull()
        val text = root["text"].asStringOrNull().orEmpty().trim()
        val multiVideo = videoEntries.size > 1

        val variants = videoEntries.mapIndexedNotNull { idx, item ->
            val url = item["url"].asStringOrNull() ?: return@mapIndexedNotNull null
            val type = item["type"].asStringOrNull().orEmpty()
            val itemIsGif = isGifMedia(type, url)
            val sizeObj = item["size"].asObjectOrNull()
            val w = sizeObj?.get("width").asIntOrNull()
            val h = sizeObj?.get("height").asIntOrNull()
            VideoVariant(
                id = "vx_$idx",
                label = buildQualityLabel(idx, multiVideo, w, h, null, itemIsGif),
                downloadUrl = url,
                width = w,
                height = h,
                mediaIndex = idx,
                isGif = itemIsGif
            )
        }

        val mediaKind = if (variants.isNotEmpty() && variants.all { it.isGif }) MediaKind.GIF else MediaKind.VIDEO
        val title = text.ifBlank {
            "${authorName} 的 X ${if (mediaKind == MediaKind.GIF) "GIF 动图" else "视频"}"
        }
        val thumb = videoEntries.firstOrNull()?.get("thumbnail_url").asStringOrNull()
        val durationMs = videoEntries.firstOrNull()?.get("duration_millis").asLongOrNull()

        return VideoInfo(
            platform = Platform.X,
            sourceUrl = sourceUrl,
            title = title,
            author = authorName,
            authorHandle = screenName?.let { "@$it" },
            thumbnailUrl = thumb,
            durationSeconds = durationMs?.let { (it / 1000L).toInt() },
            variants = variants,
            resolverSource = "VxTwitter 公开接口",
            mediaKind = mediaKind
        )
    }

    private fun isGifMedia(type: String, url: String): Boolean {
        if (type.equals("gif", ignoreCase = true) || type.equals("animated_gif", ignoreCase = true)) {
            return true
        }
        return url.contains("/tweet_video/", ignoreCase = true)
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
        bitrate: Long?,
        isGif: Boolean
    ): String {
        val prefix = if (multiVideo) {
            if (isGif) "GIF ${mediaIdx + 1} · " else "视频 ${mediaIdx + 1} · "
        } else {
            ""
        }
        val suffix = if (isGif) "GIF 源" else "MP4"
        val qualityPart = when {
            width != null && height != null -> {
                val shortSide = min(width, height)
                "${shortSide}p $suffix"
            }
            bitrate != null && bitrate > 0 -> {
                val kbps = bitrate / 1000L
                if (kbps >= 1000) String.format(Locale.US, "%.1f Mbps %s", kbps / 1000.0, suffix)
                else "${kbps} kbps $suffix"
            }
            else -> if (isGif) "原画质 GIF 源" else "标准 MP4"
        }
        return "$prefix$qualityPart"
    }
}
