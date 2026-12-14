package com.clipvault.app.domain.parser

import com.clipvault.app.domain.model.Platform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class UrlExtractorTest {

    @Test
    fun `extracts X status URL with query params`() {
        val raw = "Check this out https://x.com/AndroidDev/status/1845678901234567890?s=20&t=abc"
        val result = UrlExtractor.extract(raw)

        assertNotNull(result)
        assertEquals(Platform.X, result!!.platform)
        assertEquals("1845678901234567890", result.contentId)
        assertEquals("https://x.com/i/status/1845678901234567890", result.normalizedUrl)
    }

    @Test
    fun `extracts Instagram reel URL`() {
        val raw = "https://www.instagram.com/reel/C8xYz123AbC/?igsh=MzRlODBiNWFlZA=="
        val result = UrlExtractor.extract(raw)

        assertNotNull(result)
        assertEquals(Platform.INSTAGRAM, result!!.platform)
        assertEquals("C8xYz123AbC", result.contentId)
        assertEquals("https://www.instagram.com/reel/C8xYz123AbC/", result.normalizedUrl)
    }

    @Test
    fun `extracts Bilibili short link from share copy text`() {
        val raw = "【4K航拍风景测试】 https://b23.tv/AbCd123"
        val result = UrlExtractor.extract(raw)

        assertNotNull(result)
        assertEquals(Platform.BILIBILI, result!!.platform)
        assertEquals("https://b23.tv/AbCd123", result.originalUrl)
        assertNull(result.contentId)
    }

    @Test
    fun `extracts Bilibili BV URL with multi-part page parameter`() {
        val raw = "https://www.bilibili.com/video/BV1xx411c7mD/?p=3&spm_id_from=333.999"
        val result = UrlExtractor.extract(raw)

        assertNotNull(result)
        assertEquals(Platform.BILIBILI, result!!.platform)
        assertEquals("BV1xx411c7mD", result.contentId)
        assertEquals(3, result.pageIndex)
        assertEquals("https://www.bilibili.com/video/BV1xx411c7mD?p=3", result.normalizedUrl)
    }

    @Test
    fun `extracts bare BV id`() {
        val result = UrlExtractor.extract("BV1GJ411x7h7")

        assertNotNull(result)
        assertEquals(Platform.BILIBILI, result!!.platform)
        assertEquals("BV1GJ411x7h7", result.contentId)
        assertEquals(1, result.pageIndex)
    }

    @Test
    fun `returns null for unsupported URL`() {
        assertNull(UrlExtractor.extract("https://example.com/video/123"))
        assertNull(UrlExtractor.extract("plain text with no link"))
    }
}
