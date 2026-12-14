package com.clipvault.app.data.resolver

import com.clipvault.app.domain.model.AppSettings
import com.clipvault.app.domain.model.ExtractedLink
import com.clipvault.app.domain.model.Platform
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoResolversTest {

    @Test
    fun `XVideoResolver parses FxTwitter multi-variant MP4 response`() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "code": 200,
                  "tweet": {
                    "text": "Sample X clip",
                    "author": { "name": "Demo Creator", "screen_name": "demo_creator" },
                    "media": {
                      "videos": [
                        {
                          "url": "https://video.twimg.com/ext_tw_video/1/pu/vid/1280x720/high.mp4",
                          "thumbnail_url": "https://pbs.twimg.com/thumb.jpg",
                          "duration": 14.6,
                          "width": 1280,
                          "height": 720,
                          "variants": [
                            { "content_type": "application/x-mpegURL", "url": "https://video.twimg.com/a.m3u8" },
                            { "content_type": "video/mp4", "bitrate": 832000, "url": "https://video.twimg.com/vid/640x360/low.mp4" },
                            { "content_type": "video/mp4", "bitrate": 2176000, "url": "https://video.twimg.com/vid/1280x720/high.mp4" }
                          ]
                        }
                      ]
                    }
                  }
                }
                """.trimIndent()
            )
        )
        server.start()

        try {
            val baseUrl = server.url("").toString().trimEnd('/')
            val resolver = XVideoResolver(
                client = OkHttpClient(),
                fxApiBase = baseUrl,
                vxApiBase = baseUrl
            )
            val link = ExtractedLink(
                platform = Platform.X,
                originalUrl = "https://x.com/demo_creator/status/123456",
                normalizedUrl = "https://x.com/i/status/123456",
                contentId = "123456"
            )

            val result = resolver.resolve(link, AppSettings())
            assertTrue(result.isSuccess)
            val info = result.getOrThrow()
            assertEquals("Sample X clip", info.title)
            assertEquals("@demo_creator", info.authorHandle)
            assertEquals(15, info.durationSeconds)
            assertEquals(2, info.variants.size)
            assertEquals("720p MP4", info.variants[0].label)
            assertEquals("360p MP4", info.variants[1].label)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `BilibiliVideoResolver parses view and progressive playurl with Referer header`() = runTest {
        val server = MockWebServer()
        // 1. /x/web-interface/view
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "code": 0,
                  "data": {
                    "bvid": "BV1xx411c7mD",
                    "title": "测试多P视频",
                    "pic": "http://i0.hdslb.com/bfs/archive/cover.jpg",
                    "duration": 180,
                    "owner": { "name": "测试UP主" },
                    "pages": [
                      { "page": 1, "cid": 1001, "part": "第一集", "duration": 90 },
                      { "page": 2, "cid": 1002, "part": "第二集", "duration": 90 }
                    ]
                  }
                }
                """.trimIndent()
            )
        )
        // 2. Primary qn=80 playurl
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "code": 0,
                  "data": {
                    "quality": 64,
                    "accept_quality": [64, 32],
                    "accept_description": ["高清 720P", "清晰 480P"],
                    "durl": [
                      {
                        "size": 10485760,
                        "url": "https://cdn.bilivideo.com/720p.mp4",
                        "backup_url": ["https://backup.bilivideo.com/720p.mp4"]
                      }
                    ]
                  }
                }
                """.trimIndent()
            )
        )
        // 3. Secondary qn=32 playurl
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "code": 0,
                  "data": {
                    "quality": 32,
                    "accept_quality": [64, 32],
                    "accept_description": ["高清 720P", "清晰 480P"],
                    "durl": [
                      {
                        "size": 4194304,
                        "url": "https://cdn.bilivideo.com/480p.mp4",
                        "backup_url": []
                      }
                    ]
                  }
                }
                """.trimIndent()
            )
        )
        server.start()

        try {
            val baseUrl = server.url("").toString().trimEnd('/')
            val resolver = BilibiliVideoResolver(client = OkHttpClient(), apiBase = baseUrl)
            val link = ExtractedLink(
                platform = Platform.BILIBILI,
                originalUrl = "https://www.bilibili.com/video/BV1xx411c7mD?p=2",
                normalizedUrl = "https://www.bilibili.com/video/BV1xx411c7mD?p=2",
                contentId = "BV1xx411c7mD",
                pageIndex = 2
            )

            val result = resolver.resolve(link, AppSettings())
            assertTrue(result.isSuccess)
            val info = result.getOrThrow()
            assertEquals("测试多P视频 [P2 第二集]", info.title)
            assertEquals("测试UP主", info.author)
            assertEquals("https://i0.hdslb.com/bfs/archive/cover.jpg", info.thumbnailUrl)
            assertEquals(2, info.currentPage)
            assertEquals(2, info.pages.size)
            assertEquals(2, info.variants.size)
            assertEquals(BilibiliVideoResolver.BILIBILI_REFERER, info.variants[0].requestHeaders["Referer"])
            assertEquals(listOf("https://backup.bilivideo.com/720p.mp4"), info.variants[0].backupUrls)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `InstagramVideoResolver extracts og video and unescapes entities`() {
        val resolver = InstagramVideoResolver()
        val html = """
            <html><head>
              <meta property="og:title" content="Creator on Instagram: &quot;Sunny day&quot;" />
              <meta property="og:image" content="https://scontent.cdninstagram.com/thumb.jpg?a=1&amp;b=2" />
              <meta property="og:video:secure_url" content="https://scontent.cdninstagram.com/reel.mp4?x=1&amp;y=2" />
            </head></html>
        """.trimIndent()

        val info = resolver.parsePublicHtml(
            html = html,
            sourceUrl = "https://www.instagram.com/reel/AbCd123/",
            shortcode = "AbCd123"
        )

        assertEquals(Platform.INSTAGRAM, info.platform)
        assertEquals("https://scontent.cdninstagram.com/reel.mp4?x=1&y=2", info.variants.first().downloadUrl)
        assertEquals("https://scontent.cdninstagram.com/thumb.jpg?a=1&b=2", info.thumbnailUrl)
    }

    @Test
    fun `CustomApiResolver parses Cobalt tunnel response`() {
        val resolver = CustomApiResolver()
        val link = ExtractedLink(
            platform = Platform.INSTAGRAM,
            originalUrl = "https://www.instagram.com/reel/AbCd123/",
            normalizedUrl = "https://www.instagram.com/reel/AbCd123/",
            contentId = "AbCd123"
        )

        val info = resolver.parseCustomResponse(
            rawBody = """{"status":"tunnel","url":"https://my-api.local/stream/video.mp4","filename":"reel_demo.mp4"}""",
            link = link
        )

        assertEquals("reel_demo", info.title)
        assertEquals("https://my-api.local/stream/video.mp4", info.variants.first().downloadUrl)
    }
}
