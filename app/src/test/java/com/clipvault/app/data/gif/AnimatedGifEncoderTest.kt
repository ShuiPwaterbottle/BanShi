package com.clipvault.app.data.gif

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class AnimatedGifEncoderTest {

    @Test
    fun `encodes valid multi-frame GIF89a with NETSCAPE2_0 loop and trailer`() {
        val width = 32
        val height = 24
        val baos = ByteArrayOutputStream()

        val encoder = AnimatedGifEncoder(baos, width, height, loopCount = 0)
        encoder.start()

        val colors = listOf(0xFFFF3344.toInt(), 0xFF22CC66.toInt(), 0xFF3366FF.toInt())
        colors.forEachIndexed { idx, baseColor ->
            val pixels = IntArray(width * height) { i ->
                if ((i + idx * 5) % 4 == 0) 0xFFFFFFFF.toInt() else baseColor
            }
            encoder.addFrame(pixels, delayMs = 80)
        }
        encoder.finish()

        val bytes = baos.toByteArray()
        assertTrue("Encoded GIF should be non-trivial", bytes.size > 1000)

        // Verify GIF89a header
        val header = String(bytes, 0, 6, Charsets.US_ASCII)
        assertEquals("GIF89a", header)

        // Verify logical screen dimensions (little-endian)
        assertEquals(width, (bytes[6].toInt() and 0xFF) or ((bytes[7].toInt() and 0xFF) shl 8))
        assertEquals(height, (bytes[8].toInt() and 0xFF) or ((bytes[9].toInt() and 0xFF) shl 8))

        // Verify NETSCAPE2.0 extension exists
        val rawLatin = String(bytes, Charsets.ISO_8859_1)
        assertTrue(rawLatin.contains("NETSCAPE2.0"))

        // Verify GIF trailer byte 0x3B
        assertEquals(0x3B, bytes.last().toInt() and 0xFF)
    }
}
