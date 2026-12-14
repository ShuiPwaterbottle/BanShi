package com.clipvault.app.data.resolver

import com.clipvault.app.data.network.HttpClientProvider
import com.clipvault.app.domain.model.AppSettings
import com.clipvault.app.domain.model.ExtractedLink
import com.clipvault.app.domain.model.Platform
import com.clipvault.app.domain.model.QualityPreference
import com.clipvault.app.domain.model.VideoInfo
import com.clipvault.app.domain.model.VideoPage
import com.clipvault.app.domain.model.VideoVariant
import com.clipvault.app.domain.parser.UrlExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Resolves publicly accessible, free Bilibili videos (BV/AV links, b23.tv, bili2233.cn)
 * using Bilibili's public anonymous session (/x/frontend/finger/spi), web-interface view
 * (with /x/player/pagelist fallback on HTTP 412), and progressive HTML5 playurl endpoints.
 * Does not bypass VIP/paid restrictions or DRM.
 */
class BilibiliVideoResolver(
    private val client: OkHttpClient = HttpClientProvider.apiClient,
    private val json: Json = HttpClientProvider.json,
    private val apiBase: String = "https://api.bilibili.com"
) : VideoResolver {

    companion object {
        const val BILIBILI_REFERER = "https://www.bilibili.com/"
        const val BILIBILI_ORIGIN = "https://www.bilibili.com"

        private val qualityNameFallback = mapOf(
            116 to "1080P 60帧",
            80 to "1080P 高清",
            64 to "720P 高清",
            32 to "480P 清晰",
            16 to "360P 流畅"
        )

        private val qualityHeightMap = mapOf(
            116 to 1080,
            80 to 1080,
            64 to 720,
            32 to 480,
            16 to 360
        )
    }

    @Volatile
    private var cachedSessionCookie: String? = null

    override suspend fun resolve(link: ExtractedLink, settings: AppSettings): Result<VideoInfo> {
        return withContext(Dispatchers.IO) {
            runCatching {
                val resolvedLink = if (link.contentId == null) {
                    val expanded = resolveRedirectLocation(
                        client = client,
                        url = link.originalUrl
                    )
                    UrlExtractor.parseSingleUrl(expanded)
                        ?: throw ResolverException("无法从短链接识别有效的 B站视频（请确认链接有效且为普通投稿视频）")
                } else {
                    link
                }

                val contentId = resolvedLink.contentId
                    ?: throw ResolverException("未检测到有效的 B站 BV 号或 AV 号")

                val cookie = getOrFetchSessionCookie()
                val meta = fetchMetadataWithFallback(contentId, resolvedLink.pageIndex, cookie)

                val preferredQn = when (settings.preferredQuality) {
                    QualityPreference.HIGHEST -> 80
                    QualityPreference.BALANCED_720P -> 64
                    QualityPreference.COMPACT_480P -> 32
                }

                val primaryVariant = fetchProgressiveVariant(
                    bvid = meta.bvid,
                    aid = meta.aid,
                    cid = meta.selectedPage.cid,
                    qn = preferredQn,
                    highQuality = preferredQn >= 64,
                    cookie = cookie
                )

                val variants = mutableListOf(primaryVariant)

                // Offer a lower-bandwidth progressive variant when high quality was requested
                if (preferredQn >= 64) {
                    runCatching {
                        fetchProgressiveVariant(
                            bvid = meta.bvid,
                            aid = meta.aid,
                            cid = meta.selectedPage.cid,
                            qn = 32,
                            highQuality = false,
                            cookie = cookie
                        )
                    }.getOrNull()?.let { compact ->
                        if (compact.downloadUrl != primaryVariant.downloadUrl && compact.label != primaryVariant.label) {
                            variants += compact
                        }
                    }
                }

                val displayTitle = if (meta.pages.size > 1 && meta.selectedPage.title.isNotBlank()) {
                    "${meta.title} [P${meta.selectedPage.page} ${meta.selectedPage.title}]"
                } else {
                    meta.title
                }

                val canonicalId = meta.bvid ?: "av${meta.aid}"
                val canonicalUrl = if (meta.selectedPage.page > 1) {
                    "https://www.bilibili.com/video/$canonicalId?p=${meta.selectedPage.page}"
                } else {
                    "https://www.bilibili.com/video/$canonicalId"
                }

                VideoInfo(
                    platform = Platform.BILIBILI,
                    sourceUrl = canonicalUrl,
                    title = displayTitle,
                    author = meta.author,
                    thumbnailUrl = meta.coverUrl,
                    durationSeconds = meta.selectedPage.durationSeconds.takeIf { it > 0 } ?: meta.durationSeconds,
                    variants = variants,
                    pages = meta.pages,
                    currentPage = meta.selectedPage.page,
                    resolverSource = "Bilibili 公开接口"
                )
            }
        }
    }

    private fun getOrFetchSessionCookie(forceRefresh: Boolean = false): String? {
        if (!forceRefresh) {
            cachedSessionCookie?.let { return it }
        }
        return runCatching {
            val spiJson = fetchJson("$apiBase/x/frontend/finger/spi", cookie = null)
            val data = spiJson["data"]?.jsonObject ?: return@runCatching null
            val b3 = data["b_3"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val b4 = data["b_4"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val built = buildList {
                if (b3.isNotBlank()) add("buvid3=$b3")
                if (b4.isNotBlank()) add("buvid4=$b4")
            }.joinToString("; ")
            built.takeIf { it.isNotBlank() }?.also { cachedSessionCookie = it }
        }.getOrNull()
    }

    private fun fetchMetadataWithFallback(
        contentId: String,
        requestedPage: Int,
        initialCookie: String?
    ): BilibiliViewMeta {
        val isBvid = contentId.startsWith("BV")
        val viewQuery = if (isBvid) {
            "bvid=$contentId"
        } else {
            "aid=${contentId.removePrefix("av").removePrefix("AV")}"
        }

        val viewAttempt = runCatching {
            val viewJson = fetchJson("$apiBase/x/web-interface/view?$viewQuery", cookie = initialCookie)
            parseViewMetadata(viewJson, requestedPage)
        }
        if (viewAttempt.isSuccess) {
            return viewAttempt.getOrThrow()
        }

        // Refresh anonymous buvid3 cookie once if view returned HTTP 412
        val firstErr = viewAttempt.exceptionOrNull()
        if (firstErr?.message?.contains("412") == true) {
            val refreshedCookie = getOrFetchSessionCookie(forceRefresh = true)
            if (!refreshedCookie.isNullOrBlank() && refreshedCookie != initialCookie) {
                val retryAttempt = runCatching {
                    val viewJson = fetchJson("$apiBase/x/web-interface/view?$viewQuery", cookie = refreshedCookie)
                    parseViewMetadata(viewJson, requestedPage)
                }
                if (retryAttempt.isSuccess) {
                    return retryAttempt.getOrThrow()
                }
            }
        }

        // Fallback to /x/player/pagelist which remains accessible even when /view returns 412
        val pagelistAttempt = runCatching {
            val pagelistJson = fetchJson("$apiBase/x/player/pagelist?$viewQuery", cookie = initialCookie)
            parsePagelistMetadata(pagelistJson, contentId, requestedPage)
        }
        if (pagelistAttempt.isSuccess) {
            return pagelistAttempt.getOrThrow()
        }

        throw firstErr ?: pagelistAttempt.exceptionOrNull()
            ?: ResolverException("Bilibili 视频信息获取失败")
    }

    private fun fetchJson(url: String, cookie: String?): JsonObject {
        val requestBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", HttpClientProvider.DESKTOP_USER_AGENT)
            .header("Referer", BILIBILI_REFERER)
            .header("Origin", BILIBILI_ORIGIN)
            .header("Accept", "application/json, text/plain, */*")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .get()
        if (!cookie.isNullOrBlank()) {
            requestBuilder.header("Cookie", cookie)
        }

        client.newCall(requestBuilder.build()).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw ResolverException("Bilibili 接口请求失败 (HTTP ${response.code})")
            }
            return json.parseToJsonElement(body).jsonObject
        }
    }

    internal data class BilibiliViewMeta(
        val bvid: String?,
        val aid: Long?,
        val title: String,
        val author: String,
        val coverUrl: String?,
        val durationSeconds: Int?,
        val pages: List<VideoPage>,
        val selectedPage: VideoPage
    )

    internal fun parseViewMetadata(root: JsonObject, requestedPage: Int): BilibiliViewMeta {
        val code = root["code"]?.jsonPrimitive?.intOrNull ?: -1
        if (code != 0) {
            val msg = root["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val friendly = when (code) {
                -404, 62002 -> "视频不存在、已下架或仅限特定区域观看"
                -403 -> "该视频需要登录或受权限限制，仅支持公开免费视频"
                -412 -> "Bilibili 接口触发风控 (HTTP 412)"
                else -> "B站视频信息获取失败（错误码 $code${if (msg.isNotBlank()) "：$msg" else ""}）"
            }
            throw ResolverException(friendly)
        }

        val data = root["data"]?.jsonObject
            ?: throw ResolverException("B站返回的视频信息为空")

        val bvid = data["bvid"]?.jsonPrimitive?.contentOrNull
        val aid = data["aid"]?.jsonPrimitive?.longOrNull
        if (bvid.isNullOrBlank() && aid == null) {
            throw ResolverException("未能读取视频 BV/AV 号")
        }
        val title = data["title"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "B站视频 ${bvid ?: aid}" }
        val author = data["owner"]?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull
            .orEmpty().ifBlank { "UP主" }
        val coverUrl = normalizeHttpsUrl(data["pic"]?.jsonPrimitive?.contentOrNull)
        val duration = data["duration"]?.jsonPrimitive?.intOrNull

        val pages = data["pages"]?.jsonArray.orEmpty().mapIndexedNotNull { idx, elem ->
            val pObj = elem.jsonObject
            val cid = pObj["cid"]?.jsonPrimitive?.longOrNull ?: return@mapIndexedNotNull null
            VideoPage(
                page = pObj["page"]?.jsonPrimitive?.intOrNull ?: (idx + 1),
                cid = cid,
                title = pObj["part"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                durationSeconds = pObj["duration"]?.jsonPrimitive?.intOrNull ?: 0
            )
        }

        val fallbackCid = data["cid"]?.jsonPrimitive?.longOrNull
        val resolvedPages = if (pages.isNotEmpty()) {
            pages
        } else if (fallbackCid != null) {
            listOf(VideoPage(page = 1, cid = fallbackCid, title = title, durationSeconds = duration ?: 0))
        } else {
            throw ResolverException("未能获取到 B站视频分P信息 (cid)")
        }

        val selectedPage = resolvedPages.firstOrNull { it.page == requestedPage }
            ?: resolvedPages.first()

        return BilibiliViewMeta(
            bvid = bvid,
            aid = aid,
            title = title,
            author = author,
            coverUrl = coverUrl,
            durationSeconds = duration,
            pages = resolvedPages,
            selectedPage = selectedPage
        )
    }

    internal fun parsePagelistMetadata(
        root: JsonObject,
        contentId: String,
        requestedPage: Int
    ): BilibiliViewMeta {
        val code = root["code"]?.jsonPrimitive?.intOrNull ?: -1
        if (code != 0) {
            throw ResolverException("B站分P列表获取失败（错误码 $code）")
        }
        val items = root["data"]?.jsonArray.orEmpty()
        if (items.isEmpty()) {
            throw ResolverException("未找到该 B站视频的分P信息")
        }

        var firstFrame: String? = null
        val pages = items.mapIndexedNotNull { idx, elem ->
            val pObj = elem.jsonObject
            val cid = pObj["cid"]?.jsonPrimitive?.longOrNull ?: return@mapIndexedNotNull null
            if (firstFrame == null) {
                firstFrame = normalizeHttpsUrl(pObj["first_frame"]?.jsonPrimitive?.contentOrNull)
            }
            VideoPage(
                page = pObj["page"]?.jsonPrimitive?.intOrNull ?: (idx + 1),
                cid = cid,
                title = pObj["part"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                durationSeconds = pObj["duration"]?.jsonPrimitive?.intOrNull ?: 0
            )
        }

        if (pages.isEmpty()) {
            throw ResolverException("未能解析出有效的视频 cid")
        }

        val selectedPage = pages.firstOrNull { it.page == requestedPage } ?: pages.first()
        val isBvid = contentId.startsWith("BV")
        val aid = if (!isBvid) contentId.removePrefix("av").removePrefix("AV").toLongOrNull() else null

        return BilibiliViewMeta(
            bvid = if (isBvid) contentId else null,
            aid = aid,
            title = selectedPage.title.ifBlank { "B站视频 $contentId" },
            author = "Bilibili UP主",
            coverUrl = firstFrame,
            durationSeconds = selectedPage.durationSeconds.takeIf { it > 0 },
            pages = pages,
            selectedPage = selectedPage
        )
    }

    private fun fetchProgressiveVariant(
        bvid: String?,
        aid: Long?,
        cid: Long,
        qn: Int,
        highQuality: Boolean,
        cookie: String?
    ): VideoVariant {
        val idParam = if (!bvid.isNullOrBlank()) "bvid=$bvid" else "avid=$aid"
        val hqParam = if (highQuality) "&high_quality=1" else ""
        val playUrl = "$apiBase/x/player/playurl?$idParam&cid=$cid&qn=$qn&fnval=1&platform=html5$hqParam"
        val playJson = fetchJson(playUrl, cookie = cookie)
        return parsePlayUrlVariant(playJson)
    }

    internal fun parsePlayUrlVariant(root: JsonObject): VideoVariant {
        val code = root["code"]?.jsonPrimitive?.intOrNull ?: -1
        if (code != 0) {
            val msg = root["message"]?.jsonPrimitive?.contentOrNull.orEmpty()
            throw ResolverException("无法获取该 B站公开视频流（${msg.ifBlank { "可能需要大会员或登录" }}）")
        }

        val data = root["data"]?.jsonObject
            ?: throw ResolverException("播放地址响应为空")
        val durlList = data["durl"]?.jsonArray.orEmpty()
        val firstSegment = durlList.firstOrNull()?.jsonObject
            ?: throw ResolverException("未找到可直链下载的 MP4 视频流（部分番剧/付费内容不支持）")

        val streamUrl = firstSegment["url"]?.jsonPrimitive?.contentOrNull
            ?: throw ResolverException("视频流地址为空")
        val backups = firstSegment["backup_url"]?.jsonArray.orEmpty()
            .mapNotNull { it.jsonPrimitive.contentOrNull }
            .filter { it.isNotBlank() }
        val sizeBytes = firstSegment["size"]?.jsonPrimitive?.longOrNull

        val qualityCode = data["quality"]?.jsonPrimitive?.intOrNull ?: 64
        val acceptQualities = data["accept_quality"]?.jsonArray.orEmpty()
            .mapNotNull { it.jsonPrimitive.intOrNull }
        val acceptDescriptions = data["accept_description"]?.jsonArray.orEmpty()
            .mapNotNull { it.jsonPrimitive.contentOrNull }

        val descIndex = acceptQualities.indexOf(qualityCode)
        val qualityLabel = if (descIndex in acceptDescriptions.indices) {
            "${acceptDescriptions[descIndex]} MP4"
        } else {
            "${qualityNameFallback[qualityCode] ?: "标准画质"} MP4"
        }

        return VideoVariant(
            id = "bili_qn_$qualityCode",
            label = qualityLabel,
            downloadUrl = streamUrl,
            backupUrls = backups,
            mimeType = "video/mp4",
            height = qualityHeightMap[qualityCode],
            fileSizeBytes = sizeBytes,
            requestHeaders = mapOf(
                "Referer" to BILIBILI_REFERER,
                "User-Agent" to HttpClientProvider.DESKTOP_USER_AGENT
            )
        )
    }

    private fun normalizeHttpsUrl(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        return when {
            raw.startsWith("//") -> "https:$raw"
            raw.startsWith("http://") -> raw.replaceFirst("http://", "https://")
            else -> raw
        }
    }
}
