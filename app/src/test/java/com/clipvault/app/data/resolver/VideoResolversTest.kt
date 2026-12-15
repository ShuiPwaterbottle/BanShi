package com.clipvault.app.data.resolver

import com.clipvault.app.domain.model.AppSettings
import com.clipvault.app.domain.model.ExtractedLink
import com.clipvault.app.domain.model.MediaKind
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
            assertEquals(MediaKind.VIDEO, info.mediaKind)
            assertEquals(2, info.variants.size)
            assertEquals("720p MP4", info.variants[0].label)
            assertEquals("360p MP4", info.variants[1].label)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `XVideoResolver detects X animated GIF posts accurately`() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "code": 200,
                  "tweet": {
                    "text": "Funny cat reaction",
                    "author": { "name": "Cat Lover", "screen_name": "cat_lover" },
                    "media": {
                      "all": [
                        {
                          "type": "gif",
                          "url": "https://video.twimg.com/tweet_video/AbCdEfG123.mp4",
                          "thumbnail_url": "https://pbs.twimg.com/tweet_video_thumb/AbCdEfG123.jpg",
                          "width": 498,
                          "height": 280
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
                originalUrl = "https://x.com/cat_lover/status/987654321",
                normalizedUrl = "https://x.com/i/status/987654321",
                contentId = "987654321"
            )

            val result = resolver.resolve(link, AppSettings())
            assertTrue(result.isSuccess)
            val info = result.getOrThrow()
            assertEquals(MediaKind.GIF, info.mediaKind)
            assertTrue(info.variants.first().isGif)
            assertEquals("280p GIF 源", info.variants.first().label)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `BilibiliVideoResolver fetches spi cookie and parses view and playurl`() = runTest {
        val server = MockWebServer()
        // 1. /x/frontend/finger/spi
        server.enqueue(
            MockResponse().setBody(
                """{"code":0,"data":{"b_3":"TEST_BUVID3","b_4":"TEST_BUVID4"}}"""
            )
        )
        // 2. /x/web-interface/view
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
        // 3. Primary qn=80 playurl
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
        // 4. Secondary qn=32 playurl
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

            // Verify spi was fetched and Cookie header attached to /view
            server.takeRequest() // spi
            val viewReq = server.takeRequest()
            assertEquals("buvid3=TEST_BUVID3; buvid4=TEST_BUVID4", viewReq.getHeader("Cookie"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `BilibiliVideoResolver falls back to pagelist when view returns HTTP 412`() = runTest {
        val server = MockWebServer()
        // 1. initial spi
        server.enqueue(MockResponse().setBody("""{"code":0,"data":{"b_3":"B3_1","b_4":"B4_1"}}"""))
        // 2. first /view -> 412
        server.enqueue(MockResponse().setResponseCode(412).setBody("""{"code":-412,"message":"request was banned"}"""))
        // 3. refreshed spi
        server.enqueue(MockResponse().setBody("""{"code":0,"data":{"b_3":"B3_2","b_4":"B4_2"}}"""))
        // 4. retry /view -> still 412
        server.enqueue(MockResponse().setResponseCode(412).setBody("""{"code":-412,"message":"request was banned"}"""))
        // 5. fallback /x/player/pagelist -> 200
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "code": 0,
                  "data": [
                    {
                      "cid": 999888,
                      "page": 1,
                      "part": "412降级恢复测试视频",
                      "duration": 120,
                      "first_frame": "http://i1.hdslb.com/bfs/storyff/frame.jpg"
                    }
                  ]
                }
                """.trimIndent()
            )
        )
        // 6. primary playurl
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "code": 0,
                  "data": {
                    "quality": 64,
                    "accept_quality": [64],
                    "accept_description": ["高清 720P"],
                    "durl": [{"size": 5242880, "url": "https://cdn.bilivideo.com/fallback720.mp4", "backup_url": null}]
                  }
                }
                """.trimIndent()
            )
        )
        // 7. secondary playurl
        server.enqueue(MockResponse().setResponseCode(404))
        server.start()

        try {
            val baseUrl = server.url("").toString().trimEnd('/')
            val resolver = BilibiliVideoResolver(client = OkHttpClient(), apiBase = baseUrl)
            val link = ExtractedLink(
                platform = Platform.BILIBILI,
                originalUrl = "https://www.bilibili.com/video/BV19WyAzbEVH",
                normalizedUrl = "https://www.bilibili.com/video/BV19WyAzbEVH",
                contentId = "BV19WyAzbEVH",
                pageIndex = 1
            )

            val result = resolver.resolve(link, AppSettings())
            assertTrue(result.isSuccess)
            val info = result.getOrThrow()
            assertEquals("412降级恢复测试视频", info.title)
            assertEquals("https://i1.hdslb.com/bfs/storyff/frame.jpg", info.thumbnailUrl)
            assertEquals("https://cdn.bilivideo.com/fallback720.mp4", info.variants.first().downloadUrl)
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

    @Test
    fun `CustomApiResolver parses rich metadata and X GIF fields`() {
        val resolver = CustomApiResolver()
        val link = ExtractedLink(
            platform = Platform.X,
            originalUrl = "https://x.com/cat_lover/status/123456",
            normalizedUrl = "https://x.com/i/status/123456",
            contentId = "123456"
        )

        val info = resolver.parseCustomResponse(
            rawBody = """
                {
                  "status": "redirect",
                  "url": "https://video.twimg.com/tweet_video/DemoGif.mp4",
                  "filename": "Funny_Cat.mp4",
                  "title": "Funny Cat Reaction",
                  "author": "Cat Lover",
                  "authorHandle": "@cat_lover",
                  "thumbnail": "https://pbs.twimg.com/tweet_video_thumb/DemoGif.jpg",
                  "duration": 4,
                  "isGif": true,
                  "width": 498,
                  "height": 280,
                  "qualityLabel": "280p GIF 源",
                  "variants": [
                    {
                      "id": "cloud_0",
                      "label": "280p GIF 源",
                      "url": "https://video.twimg.com/tweet_video/DemoGif.mp4",
                      "width": 498,
                      "height": 280,
                      "isGif": true
                    }
                  ]
                }
            """.trimIndent(),
            link = link
        )

        assertEquals("Funny Cat Reaction", info.title)
        assertEquals("Cat Lover", info.author)
        assertEquals("@cat_lover", info.authorHandle)
        assertEquals("https://pbs.twimg.com/tweet_video_thumb/DemoGif.jpg", info.thumbnailUrl)
        assertEquals(4, info.durationSeconds)
        assertEquals(MediaKind.GIF, info.mediaKind)
        assertTrue(info.variants.first().isGif)
        assertEquals("280p GIF 源", info.variants.first().label)
    }

    @Test
    fun `CustomApiResolver parses Bilibili multi-variant DASH merge and pages`() {
        val resolver = CustomApiResolver()
        val link = ExtractedLink(
            platform = Platform.BILIBILI,
            originalUrl = "https://www.bilibili.com/video/BV19WyAzbEVH?p=2",
            normalizedUrl = "https://www.bilibili.com/video/BV19WyAzbEVH?p=2",
            contentId = "BV19WyAzbEVH",
            pageIndex = 2
        )

        val info = resolver.parseCustomResponse(
            rawBody = """
                {
                  "status": "tunnel",
                  "url": "http://158.158.126.88/stream/tok1080",
                  "filename": "demo.mp4",
                  "title": "测试合集 [P2 第二集]",
                  "author": "测试UP主",
                  "thumbnail": "https://i0.hdslb.com/cover.jpg",
                  "duration": 180,
                  "isGif": false,
                  "currentPage": 2,
                  "pages": [
                    {"page": 1, "cid": 1001, "title": "第一集", "duration": 90},
                    {"page": 2, "cid": 1002, "title": "第二集", "duration": 180}
                  ],
                  "variants": [
                    {"id": "bili_dash_80", "label": "1080P MP4 · 云端合并", "url": "http://158.158.126.88/stream/tok1080", "width": 1920, "height": 1080, "isGif": false},
                    {"id": "bili_dash_64", "label": "720P MP4 · 云端合并", "url": "http://158.158.126.88/stream/tok720", "width": 1280, "height": 720, "isGif": false}
                  ]
                }
            """.trimIndent(),
            link = link
        )

        assertEquals("测试合集 [P2 第二集]", info.title)
        assertEquals("测试UP主", info.author)
        assertEquals(2, info.currentPage)
        assertEquals(2, info.pages.size)
        assertEquals(2, info.variants.size)
        assertEquals("1080P MP4 · 云端合并", info.variants[0].label)
        assertEquals(1080, info.variants[0].height)
        assertEquals(MediaKind.VIDEO, info.mediaKind)
    }

    @Test
    fun `CustomApiResolver derives cloud GIF endpoint cleanly`() {
        assertEquals(
            "http://158.158.126.88/r/secret/gif",
            CustomApiResolver.buildCloudGifEndpoint("http://158.158.126.88/r/secret/")
        )
        assertEquals(
            "https://api.example.com/gif",
            CustomApiResolver.buildCloudGifEndpoint("https://api.example.com/resolve")
        )
        assertEquals(null, CustomApiResolver.buildCloudGifEndpoint("not-a-url"))
    }
}
