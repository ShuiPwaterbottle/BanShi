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
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Extracts publicly exposed OpenGraph / embed video metadata for public Instagram posts & Reels.
 * Does not bypass login walls, private accounts, or anti-bot challenges.
 * For higher reliability on restricted Instagram regions/IPs, users can configure a self-hosted
 * resolver endpoint in Settings.
 */
class InstagramVideoResolver(
    private val client: OkHttpClient = HttpClientProvider.apiClient,
    private val baseUrl: String = "https://www.instagram.com"
) : VideoResolver {

    private val ogVideoRegex = Regex(
        """<meta[^>]+property=["']og:video(?::secure_url)?["'][^>]+content=["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val ogVideoReversedRegex = Regex(
        """<meta[^>]+content=["']([^"']+)["'][^>]+property=["']og:video(?::secure_url)?["']""",
        RegexOption.IGNORE_CASE
    )
    private val ogImageRegex = Regex(
        """<meta[^>]+property=["']og:image["'][^>]+content=["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val ogTitleRegex = Regex(
        """<meta[^>]+property=["']og:title["'][^>]+content=["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val jsonVideoUrlRegex = Regex("\"video_url\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])+)\"")
    private val jsonDisplayUrlRegex = Regex("\"display_url\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])+)\"")
    private val jsonUsernameRegex = Regex("\"username\"\\s*:\\s*\"([^\"]+)\"")

    override suspend fun resolve(link: ExtractedLink, settings: AppSettings): Result<VideoInfo> {
        return withContext(Dispatchers.IO) {
            runCatching {
                val resolvedLink = if (link.contentId == null) {
                    val expanded = resolveFinalUrl(client, link.originalUrl)
                    UrlExtractor.parseSingleUrl(expanded)
                        ?: throw ResolverException("无法识别有效的 Instagram 帖子或 Reel 链接")
                } else {
                    link
                }

                val shortcode = resolvedLink.contentId
                    ?: throw ResolverException("链接缺少有效的 Instagram 短码 (reel/p/tv)")

                val candidateUrls = listOf(
                    "$baseUrl/p/$shortcode/embed/captioned/",
                    "$baseUrl/reel/$shortcode/"
                )

                var lastError: Throwable? = null
                for (targetUrl in candidateUrls) {
                    val parsed = runCatching {
                        val html = fetchHtml(targetUrl)
                        parsePublicHtml(html, resolvedLink.normalizedUrl, shortcode)
                    }
                    if (parsed.isSuccess) {
                        return@runCatching parsed.getOrThrow()
                    }
                    lastError = parsed.exceptionOrNull()
                }

                throw lastError ?: ResolverException(
                    "Instagram 未公开返回直链视频（可能受登录限制或为私密帖子）。可在「设置」中配置自托管解析服务提升成功率。"
                )
            }
        }
    }

    private fun fetchHtml(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", HttpClientProvider.DESKTOP_USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml")
            .header("Accept-Language", "en-US,en;q=0.9")
            .get()
            .build()

        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw ResolverException("Instagram 页面返回状态码 HTTP ${response.code}")
            }
            return body
        }
    }

    internal fun parsePublicHtml(html: String, sourceUrl: String, shortcode: String): VideoInfo {
        val rawVideoUrl = ogVideoRegex.find(html)?.groupValues?.get(1)
            ?: ogVideoReversedRegex.find(html)?.groupValues?.get(1)
            ?: jsonVideoUrlRegex.find(html)?.groupValues?.get(1)

        if (rawVideoUrl.isNullOrBlank()) {
            throw ResolverException(
                "未从 Instagram 公开页面提取到视频直链（该内容可能需要登录、为图文帖，或受访问限制）。可在「设置」中配置自托管解析服务。"
            )
        }

        val cleanVideoUrl = unescapeUrl(rawVideoUrl)
        val rawThumb = ogImageRegex.find(html)?.groupValues?.get(1)
            ?: jsonDisplayUrlRegex.find(html)?.groupValues?.get(1)
        val cleanThumb = rawThumb?.let { unescapeUrl(it) }

        val rawTitle = ogTitleRegex.find(html)?.groupValues?.get(1)?.let { decodeHtmlEntities(it) }
        val username = jsonUsernameRegex.find(html)?.groupValues?.get(1)

        val title = rawTitle?.takeIf { it.isNotBlank() } ?: "Instagram Reel ($shortcode)"
        val author = username?.takeIf { it.isNotBlank() } ?: "Instagram 创作者"

        return VideoInfo(
            platform = Platform.INSTAGRAM,
            sourceUrl = sourceUrl,
            title = title,
            author = author,
            authorHandle = username?.let { "@$it" },
            thumbnailUrl = cleanThumb,
            variants = listOf(
                VideoVariant(
                    id = "ig_public_0",
                    label = "原画质 MP4",
                    downloadUrl = cleanVideoUrl,
                    requestHeaders = mapOf("User-Agent" to HttpClientProvider.DESKTOP_USER_AGENT)
                )
            ),
            resolverSource = "Instagram 公开元数据"
        )
    }

    internal fun unescapeUrl(raw: String): String {
        return decodeHtmlEntities(
            raw.replace("\\/", "/")
                .replace("\\u0026", "&")
                .replace("\\u002F", "/")
                .replace("\\u003d", "=")
                .replace("\\u003D", "=")
        ).trim()
    }

    private fun decodeHtmlEntities(input: String): String {
        return input
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&#x27;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
    }
}
