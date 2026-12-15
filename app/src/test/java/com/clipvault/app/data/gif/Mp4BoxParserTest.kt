package com.clipvault.app.data.gif

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

class Mp4BoxParserTest {

    @Test
    fun `parses Twitter ftypiso5 mvhd v0 duration accurately`() {
        val ftyp = box("ftyp", "iso5\u0000\u0000\u0002\u0000iso6mp41".toByteArray(Charsets.ISO_8859_1))

        // mvhd version 0: 4 bytes version/flags + 4 creation + 4 mod + 4 timescale (100) + 4 duration (683)
        val mvhdPayload = ByteBuffer.allocate(24)
            .putInt(0) // version 0 + flags
            .putInt(0) // creation
            .putInt(0) // modification
            .putInt(100) // timescale
            .putInt(683) // duration => 6830 ms
            .putInt(0x00010000) // rate
            .array()
        val moov = box("moov", box("mvhd", mvhdPayload))

        val mp4 = ByteArrayOutputStream().apply {
            write(ftyp)
            write(moov)
        }.toByteArray()

        assertEquals(6830L, Mp4BoxParser.readDurationMs(mp4))
    }

    @Test
    fun `falls back to mdhd when mvhd duration is zero`() {
        val mvhdPayload = ByteBuffer.allocate(20)
            .putInt(0)
            .putInt(0)
            .putInt(0)
            .putInt(1000)
            .putInt(0) // zero duration in mvhd
            .array()

        val mdhdPayload = ByteBuffer.allocate(20)
            .putInt(0)
            .putInt(0)
            .putInt(0)
            .putInt(30000) // timescale
            .putInt(150000) // 5.0 seconds
            .array()

        val moov = box(
            "moov",
            concat(
                box("mvhd", mvhdPayload),
                box("trak", box("mdia", box("mdhd", mdhdPayload)))
            )
        )

        assertEquals(5000L, Mp4BoxParser.readDurationMs(moov))
    }

    @Test
    fun `normalizes Twitter ftypiso5 brand to isom in-place for non-fragmented MP4`() {
        val ftyp = box("ftyp", "iso5\u0000\u0000\u0002\u0000iso6mp41".toByteArray(Charsets.ISO_8859_1))
        val mvhdPayload = ByteBuffer.allocate(20)
            .putInt(0).putInt(0).putInt(0).putInt(100).putInt(683).array()
        val moov = box("moov", box("mvhd", mvhdPayload))
        val mdat = box("mdat", ByteArray(32))

        val tempFile = java.io.File.createTempFile("vidgif_iso5_", ".mp4")
        try {
            val original = concat(ftyp, moov, mdat)
            tempFile.writeBytes(original)

            val patched = Mp4BoxParser.normalizeIso5BrandInPlace(tempFile)
            org.junit.Assert.assertTrue("Expected iso5 brand to be patched", patched)

            val updated = tempFile.readBytes()
            assertEquals("File length must remain unchanged to preserve stco offsets", original.size, updated.size)
            assertEquals("isom", String(updated, 8, 4, Charsets.ISO_8859_1))
            assertEquals("iso2", String(updated, 16, 4, Charsets.ISO_8859_1))
            assertEquals("mp41", String(updated, 20, 4, Charsets.ISO_8859_1))
            assertEquals(6830L, Mp4BoxParser.readDurationMs(tempFile))
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun `does not patch fragmented MP4 containing moof box`() {
        val ftyp = box("ftyp", "iso5\u0000\u0000\u0002\u0000iso6mp41".toByteArray(Charsets.ISO_8859_1))
        val moov = box("moov", ByteArray(16))
        val moof = box("moof", ByteArray(16))

        val tempFile = java.io.File.createTempFile("vidgif_frag_", ".mp4")
        try {
            tempFile.writeBytes(concat(ftyp, moov, moof))
            val patched = Mp4BoxParser.normalizeIso5BrandInPlace(tempFile)
            org.junit.Assert.assertFalse("Fragmented MP4 must not be patched", patched)
            assertEquals("iso5", String(tempFile.readBytes(), 8, 4, Charsets.ISO_8859_1))
        } finally {
            tempFile.delete()
        }
    }

    private fun box(type: String, payload: ByteArray): ByteArray {
        val total = 8 + payload.size
        return ByteBuffer.allocate(total)
            .putInt(total)
            .put(type.toByteArray(Charsets.ISO_8859_1))
            .put(payload)
            .array()
    }

    private fun concat(vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        parts.forEach { out.write(it) }
        return out.toByteArray()
    }
}
