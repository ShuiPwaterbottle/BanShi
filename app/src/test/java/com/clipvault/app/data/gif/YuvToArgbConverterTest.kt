package com.clipvault.app.data.gif

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class YuvToArgbConverterTest {

    @Test
    fun `converts white, black, and red YUV pixels accurately`() {
        val white = YuvToArgbConverter.yuvToArgbPixel(y = 235, u = 128, v = 128)
        assertEquals(0xFF, (white ushr 24) and 0xFF)
        assertTrue(((white ushr 16) and 0xFF) >= 250)
        assertTrue(((white ushr 8) and 0xFF) >= 250)
        assertTrue((white and 0xFF) >= 250)

        val black = YuvToArgbConverter.yuvToArgbPixel(y = 16, u = 128, v = 128)
        assertEquals(0xFF000000.toInt(), black)

        val red = YuvToArgbConverter.yuvToArgbPixel(y = 81, u = 90, v = 240)
        val r = (red ushr 16) and 0xFF
        val g = (red ushr 8) and 0xFF
        val b = red and 0xFF
        assertTrue("Expected high R, got $r", r > 220)
        assertTrue("Expected low G, got $g", g < 20)
        assertTrue("Expected low B, got $b", b < 20)
    }

    @Test
    fun `scales and rotates YUV_420_888 planar buffers cleanly`() {
        val w = 4
        val h = 4
        val yBytes = ByteArray(w * h) { idx ->
            // Top half bright (235), bottom half dark (16)
            if (idx < w * 2) 235.toByte() else 16.toByte()
        }
        val uBytes = ByteArray((w / 2) * (h / 2)) { 128.toByte() }
        val vBytes = ByteArray((w / 2) * (h / 2)) { 128.toByte() }

        val out0 = IntArray(w * h)
        YuvToArgbConverter.convertYuv420PlanesToArgb(
            yBuf = ByteBuffer.wrap(yBytes),
            uBuf = ByteBuffer.wrap(uBytes),
            vBuf = ByteBuffer.wrap(vBytes),
            yRowStride = w,
            yPixelStride = 1,
            uRowStride = w / 2,
            uPixelStride = 1,
            vRowStride = w / 2,
            vPixelStride = 1,
            cropLeft = 0,
            cropTop = 0,
            cropWidth = w,
            cropHeight = h,
            rotationDegrees = 0,
            outWidth = w,
            outHeight = h,
            outArgb = out0
        )
        // Top-left is white, bottom-left is black
        assertTrue(((out0[0] ushr 16) and 0xFF) >= 250)
        assertEquals(0xFF000000.toInt(), out0[w * 3])

        // Rotate 90 deg CW: top half moves to right half
        val out90 = IntArray(w * h)
        YuvToArgbConverter.convertYuv420PlanesToArgb(
            yBuf = ByteBuffer.wrap(yBytes),
            uBuf = ByteBuffer.wrap(uBytes),
            vBuf = ByteBuffer.wrap(vBytes),
            yRowStride = w,
            yPixelStride = 1,
            uRowStride = w / 2,
            uPixelStride = 1,
            vRowStride = w / 2,
            vPixelStride = 1,
            cropLeft = 0,
            cropTop = 0,
            cropWidth = w,
            cropHeight = h,
            rotationDegrees = 90,
            outWidth = w,
            outHeight = h,
            outArgb = out90
        )
        // After 90 deg CW, left column (dx=0) comes from original bottom (black), right column (dx=3) from original top (white)
        assertEquals(0xFF000000.toInt(), out90[0])
        assertTrue(((out90[3] ushr 16) and 0xFF) >= 250)
    }

    @Test
    fun `flips OpenGL bottom-up RGBA pixels to top-down ARGB cleanly`() {
        // 2x2 image in OpenGL glReadPixels bottom-up order:
        // Row 0 (GL bottom): Red, Green
        // Row 1 (GL top):    Blue, White
        val rgba = byteArrayOf(
            // GL row 0 (bottom)
            0xFF.toByte(), 0x00, 0x00, 0xFF.toByte(), // Red
            0x00, 0xFF.toByte(), 0x00, 0xFF.toByte(), // Green
            // GL row 1 (top)
            0x00, 0x00, 0xFF.toByte(), 0xFF.toByte(), // Blue
            0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte() // White
        )
        val out = IntArray(4)
        YuvToArgbConverter.rgbaBottomUpToArgbTopDown(ByteBuffer.wrap(rgba), 2, 2, out)

        // Top-down row 0 should be Blue, White
        assertEquals(0xFF0000FF.toInt(), out[0])
        assertEquals(0xFFFFFFFF.toInt(), out[1])
        // Top-down row 1 should be Red, Green
        assertEquals(0xFFFF0000.toInt(), out[2])
        assertEquals(0xFF00FF00.toInt(), out[3])
    }
}
