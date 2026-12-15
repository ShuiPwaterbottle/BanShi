package com.clipvault.app.data.update

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateCheckerTest {

    @Test
    fun `isNewerVersion compares semantic version segments accurately`() {
        assertTrue(AppUpdateChecker.isNewerVersion("v1.2.0", "1.1.3"))
        assertTrue(AppUpdateChecker.isNewerVersion("v1.10.0", "1.2.9"))
        assertTrue(AppUpdateChecker.isNewerVersion("2.0.0", "1.9.9"))
        assertTrue(AppUpdateChecker.isNewerVersion("v1.2.1", "1.2"))

        assertFalse(AppUpdateChecker.isNewerVersion("v1.2.0", "1.2.0"))
        assertFalse(AppUpdateChecker.isNewerVersion("v1.1.3", "1.2.0"))
        assertFalse(AppUpdateChecker.isNewerVersion("invalid", "1.2.0"))
    }

    @Test
    fun `checkForUpdate parses GitHub release with APK asset`() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "tag_name": "v1.3.0",
                  "name": "VidGif v1.3.0",
                  "html_url": "https://github.com/ShuiPwaterbottle/VidGif/releases/tag/v1.3.0",
                  "body": "### 新功能\n- 测试更新说明",
                  "published_at": "2026-12-20T00:00:00Z",
                  "assets": [
                    {
                      "name": "VidGif-v1.3.0.apk",
                      "size": 12582912,
                      "browser_download_url": "https://github.com/ShuiPwaterbottle/VidGif/releases/download/v1.3.0/VidGif-v1.3.0.apk"
                    }
                  ]
                }
                """.trimIndent()
            )
        )
        server.start()

        try {
            val checker = AppUpdateChecker(
                client = OkHttpClient(),
                latestReleaseApiUrl = server.url("/releases/latest").toString()
            )
            val state = checker.checkForUpdate(currentVersion = "1.2.0")
            assertTrue(state is UpdateCheckState.UpdateAvailable)
            val release = (state as UpdateCheckState.UpdateAvailable).release
            assertEquals("v1.3.0", release.tagName)
            assertEquals("1.3.0", release.versionName)
            assertEquals(12582912L, release.apkSizeBytes)
            assertEquals(
                "https://github.com/ShuiPwaterbottle/VidGif/releases/download/v1.3.0/VidGif-v1.3.0.apk",
                release.apkDownloadUrl
            )
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `checkForUpdate returns UpToDate when already on latest release`() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "tag_name": "v1.2.0",
                  "name": "VidGif v1.2.0",
                  "html_url": "https://github.com/ShuiPwaterbottle/VidGif/releases/tag/v1.2.0",
                  "assets": []
                }
                """.trimIndent()
            )
        )
        server.start()

        try {
            val checker = AppUpdateChecker(
                client = OkHttpClient(),
                latestReleaseApiUrl = server.url("/releases/latest").toString()
            )
            val state = checker.checkForUpdate(currentVersion = "1.2.0")
            assertTrue(state is UpdateCheckState.UpToDate)
            val upToDate = state as UpdateCheckState.UpToDate
            assertEquals("1.2.0", upToDate.currentVersion)
            assertEquals("1.2.0", upToDate.latestVersion)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `checkForUpdate handles HTTP errors gracefully`() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"message":"rate limit"}"""))
        server.start()

        try {
            val checker = AppUpdateChecker(
                client = OkHttpClient(),
                latestReleaseApiUrl = server.url("/releases/latest").toString()
            )
            val state = checker.checkForUpdate(currentVersion = "1.2.0")
            assertTrue(state is UpdateCheckState.Error)
            assertTrue((state as UpdateCheckState.Error).message.contains("403"))
        } finally {
            server.shutdown()
        }
    }
}
