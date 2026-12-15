package com.clipvault.app.data.gif

import java.nio.ByteBuffer

/**
 * Pure-Kotlin YUV 4:2:0 -> ARGB_8888 scaler & rotator.
 *
 * Works with any Android MediaCodec `Image` (`YUV_420_888`, both planar I420 and
 * semi-planar NV12/NV21) as well as raw ByteBuffer outputs, handling arbitrary
 * crop rects, row strides, pixel strides, and clockwise display rotations.
 */
object YuvToArgbConverter {

    fun convertYuv420PlanesToArgb(
        yBuf: ByteBuffer,
        uBuf: ByteBuffer,
        vBuf: ByteBuffer,
        yRowStride: Int,
        yPixelStride: Int,
        uRowStride: Int,
        uPixelStride: Int,
        vRowStride: Int,
        vPixelStride: Int,
        cropLeft: Int,
        cropTop: Int,
        cropWidth: Int,
        cropHeight: Int,
        rotationDegrees: Int,
        outWidth: Int,
        outHeight: Int,
        outArgb: IntArray
    ) {
        val rot = ((rotationDegrees % 360) + 360) % 360
        val dispW = if (rot == 90 || rot == 270) cropHeight else cropWidth
        val dispH = if (rot == 90 || rot == 270) cropWidth else cropHeight

        val yLimit = yBuf.limit()
        val uLimit = uBuf.limit()
        val vLimit = vBuf.limit()

        var outIdx = 0
        for (oy in 0 until outHeight) {
            val dy = (oy * dispH) / outHeight
            for (ox in 0 until outWidth) {
                val dx = (ox * dispW) / outWidth

                val sx: Int
                val sy: Int
                when (rot) {
                    90 -> {
                        sx = dy
                        sy = cropHeight - 1 - dx
                    }
                    180 -> {
                        sx = cropWidth - 1 - dx
                        sy = cropHeight - 1 - dy
                    }
                    270 -> {
                        sx = cropWidth - 1 - dy
                        sy = dx
                    }
                    else -> {
                        sx = dx
                        sy = dy
                    }
                }

                val px = (cropLeft + sx).coerceAtLeast(0)
                val py = (cropTop + sy).coerceAtLeast(0)
                val cx = px ushr 1
                val cy = py ushr 1

                val yPos = (py * yRowStride + px * yPixelStride).coerceIn(0, yLimit - 1)
                val uPos = (cy * uRowStride + cx * uPixelStride).coerceIn(0, uLimit - 1)
                val vPos = (cy * vRowStride + cx * vPixelStride).coerceIn(0, vLimit - 1)

                val yVal = yBuf.get(yPos).toInt() and 0xFF
                val uVal = uBuf.get(uPos).toInt() and 0xFF
                val vVal = vBuf.get(vPos).toInt() and 0xFF

                outArgb[outIdx++] = yuvToArgbPixel(yVal, uVal, vVal)
            }
        }
    }

    fun convertRawYuv420BufferToArgb(
        buf: ByteBuffer,
        stride: Int,
        sliceHeight: Int,
        semiPlanar: Boolean,
        cropLeft: Int,
        cropTop: Int,
        cropWidth: Int,
        cropHeight: Int,
        rotationDegrees: Int,
        outWidth: Int,
        outHeight: Int,
        outArgb: IntArray
    ) {
        val rot = ((rotationDegrees % 360) + 360) % 360
        val dispW = if (rot == 90 || rot == 270) cropHeight else cropWidth
        val dispH = if (rot == 90 || rot == 270) cropWidth else cropHeight

        val limit = buf.limit()
        val uvPlaneOffset = stride * sliceHeight
        val halfStride = stride ushr 1
        val halfSlice = sliceHeight ushr 1
        val vPlaneOffset = uvPlaneOffset + halfStride * halfSlice

        var outIdx = 0
        for (oy in 0 until outHeight) {
            val dy = (oy * dispH) / outHeight
            for (ox in 0 until outWidth) {
                val dx = (ox * dispW) / outWidth

                val sx: Int
                val sy: Int
                when (rot) {
                    90 -> {
                        sx = dy
                        sy = cropHeight - 1 - dx
                    }
                    180 -> {
                        sx = cropWidth - 1 - dx
                        sy = cropHeight - 1 - dy
                    }
                    270 -> {
                        sx = cropWidth - 1 - dy
                        sy = dx
                    }
                    else -> {
                        sx = dx
                        sy = dy
                    }
                }

                val px = (cropLeft + sx).coerceAtLeast(0)
                val py = (cropTop + sy).coerceAtLeast(0)
                val cx = px ushr 1
                val cy = py ushr 1

                val yPos = (py * stride + px).coerceIn(0, limit - 1)
                val uPos: Int
                val vPos: Int
                if (semiPlanar) {
                    val base = uvPlaneOffset + cy * stride + (cx shl 1)
                    uPos = base.coerceIn(0, limit - 1)
                    vPos = (base + 1).coerceIn(0, limit - 1)
                } else {
                    uPos = (uvPlaneOffset + cy * halfStride + cx).coerceIn(0, limit - 1)
                    vPos = (vPlaneOffset + cy * halfStride + cx).coerceIn(0, limit - 1)
                }

                val yVal = buf.get(yPos).toInt() and 0xFF
                val uVal = buf.get(uPos).toInt() and 0xFF
                val vVal = buf.get(vPos).toInt() and 0xFF

                outArgb[outIdx++] = yuvToArgbPixel(yVal, uVal, vVal)
            }
        }
    }

    /**
     * Converts bottom-up RGBA_8888 bytes from OpenGL `glReadPixels` into a top-down
     * Android `ARGB_8888` pixel array (`0xFFRRGGBB`).
     */
    fun rgbaBottomUpToArgbTopDown(
        rgbaBuf: ByteBuffer,
        width: Int,
        height: Int,
        outArgb: IntArray
    ) {
        val rowBytes = width * 4
        var dstIdx = 0
        for (row in 0 until height) {
            val srcRow = height - 1 - row
            var srcPos = srcRow * rowBytes
            for (col in 0 until width) {
                val r = rgbaBuf.get(srcPos).toInt() and 0xFF
                val g = rgbaBuf.get(srcPos + 1).toInt() and 0xFF
                val b = rgbaBuf.get(srcPos + 2).toInt() and 0xFF
                outArgb[dstIdx++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                srcPos += 4
            }
        }
    }

    internal fun yuvToArgbPixel(y: Int, u: Int, v: Int): Int {
        val c = (y - 16).coerceAtLeast(0)
        val d = u - 128
        val e = v - 128
        val r = ((298 * c + 409 * e + 128) shr 8).coerceIn(0, 255)
        val g = ((298 * c - 100 * d - 208 * e + 128) shr 8).coerceIn(0, 255)
        val b = ((298 * c + 516 * d + 128) shr 8).coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
