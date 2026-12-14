package com.clipvault.app.domain.parser

import com.clipvault.app.domain.model.ExtractedLink
import com.clipvault.app.domain.model.Platform
import java.net.URI

/**
 * Extracts and normalizes supported video URLs from raw pasted or shared text
 * (including Bilibili share strings like "【视频标题】 https://b23.tv/xxxxxxx").
 */
object UrlExtractor {

    private val urlRegex = Regex("""https?://[^\s\u3000"'<>（）【】「」]+""", RegexOption.IGNORE_CASE)
    private val trailingPunctuation = setOf('.', ',', ';', '!', '?', ')', ']', '}', '。', '，', '！', '？', '】', '」', '）')

    private val xStatusRegex = Regex("""/status(?:es)?/(\d+)""", RegexOption.IGNORE_CASE)
    private val igShortcodeRegex = Regex("""/(?:reel|reels|p|tv)/([A-Za-z0-9_-]+)""", RegexOption.IGNORE_CASE)
    private val bvidRegex = Regex("""(BV[0-9A-Za-z]{10})""")
    private val aidRegex = Regex("""/video/av(\d+)""", RegexOption.IGNORE_CASE)
    private val pageQueryRegex = Regex("""(?:^|&)p=(\d+)""", RegexOption.IGNORE_CASE)

    private val xHosts = setOf(
        "x.com", "www.x.com", "mobile.x.com",
        "twitter.com", "www.twitter.com", "mobile.twitter.com",
        "fxtwitter.com", "vxtwitter.com", "fixupx.com", "t.co"
    )

    private val instagramHosts = setOf(
        "instagram.com", "www.instagram.com", "m.instagram.com",
        "instagr.am", "www.instagr.am", "ddinstagram.com"
    )

    private val bilibiliHosts = setOf(
        "bilibili.com", "www.bilibili.com", "m.bilibili.com",
        "b23.tv", "www.b23.tv", "bili2233.cn"
    )

    fun extract(rawInput: String): ExtractedLink? {
        if (rawInput.isBlank()) return null

        val matches = urlRegex.findAll(rawInput).map { match ->
            trimTrailingPunctuation(match.value)
        }

        for (candidate in matches) {
            parseSingleUrl(candidate)?.let { return it }
        }

        // Also handle bare BV IDs pasted directly by users (e.g. "BV1xx411c7mD")
        bvidRegex.find(rawInput.trim())?.let { bvMatch ->
            val bvid = bvMatch.groupValues[1]
            val canonical = "https://www.bilibili.com/video/$bvid"
            return ExtractedLink(
                platform = Platform.BILIBILI,
                originalUrl = canonical,
                normalizedUrl = canonical,
                contentId = bvid,
                pageIndex = 1
            )
        }

        return null
    }

    fun parseSingleUrl(rawUrl: String): ExtractedLink? {
        val cleaned = trimTrailingPunctuation(rawUrl.trim())
        val uri = runCatching { URI(cleaned) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        val path = uri.path.orEmpty()
        val query = uri.rawQuery.orEmpty()

        return when {
            host in xHosts -> {
                val tweetId = xStatusRegex.find(path)?.groupValues?.get(1)
                val normalized = if (tweetId != null) {
                    "https://x.com/i/status/$tweetId"
                } else {
                    cleaned
                }
                ExtractedLink(
                    platform = Platform.X,
                    originalUrl = cleaned,
                    normalizedUrl = normalized,
                    contentId = tweetId
                )
            }

            host in instagramHosts -> {
                val match = igShortcodeRegex.find(path)
                val shortcode = match?.groupValues?.get(1)
                val normalized = if (shortcode != null) {
                    val segment = if (path.contains("/p/", ignoreCase = true)) "p" else "reel"
                    "https://www.instagram.com/$segment/$shortcode/"
                } else {
                    cleaned
                }
                ExtractedLink(
                    platform = Platform.INSTAGRAM,
                    originalUrl = cleaned,
                    normalizedUrl = normalized,
                    contentId = shortcode
                )
            }

            host in bilibiliHosts -> {
                val bvid = bvidRegex.find(path)?.groupValues?.get(1)
                val aid = if (bvid == null) {
                    aidRegex.find(path)?.groupValues?.get(1)?.let { "av$it" }
                } else {
                    null
                }
                val contentId = bvid ?: aid
                val page = pageQueryRegex.find(query)?.groupValues?.get(1)?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                val normalized = when {
                    bvid != null -> {
                        if (page > 1) "https://www.bilibili.com/video/$bvid?p=$page"
                        else "https://www.bilibili.com/video/$bvid"
                    }
                    aid != null -> {
                        if (page > 1) "https://www.bilibili.com/video/$aid?p=$page"
                        else "https://www.bilibili.com/video/$aid"
                    }
                    else -> cleaned
                }
                ExtractedLink(
                    platform = Platform.BILIBILI,
                    originalUrl = cleaned,
                    normalizedUrl = normalized,
                    contentId = contentId,
                    pageIndex = page
                )
            }

            else -> null
        }
    }

    private fun trimTrailingPunctuation(url: String): String {
        var end = url.length
        while (end > 0 && url[end - 1] in trailingPunctuation) {
            end--
        }
        return url.substring(0, end)
    }
}
