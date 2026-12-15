package com.clipvault.app.data.gif

import java.io.BufferedOutputStream
import java.io.OutputStream
import java.util.PriorityQueue
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin standards-compliant GIF89a animated image encoder.
 *
 * Uses per-frame Median-Cut 256-color quantization with a 15-bit RGB lookup cache
 * and a fast open-addressed LZW compressor. Zero native dependencies.
 */
class AnimatedGifEncoder(
    outputStream: OutputStream,
    private val width: Int,
    private val height: Int,
    private val loopCount: Int = 0 // 0 = loop forever
) {
    private val out = BufferedOutputStream(outputStream, 32 * 1024)
    private var started = false
    private var finished = false

    fun start() {
        if (started) return
        started = true

        // 1. GIF89a Header
        out.write('G'.code)
        out.write('I'.code)
        out.write('F'.code)
        out.write('8'.code)
        out.write('9'.code)
        out.write('a'.code)

        // 2. Logical Screen Descriptor (no global color table; each frame writes an optimal local table)
        writeShortLE(width)
        writeShortLE(height)
        out.write(0x70) // GCT flag=0, color res=7 (8-bit), sort=0, size=0
        out.write(0x00) // background color index
        out.write(0x00) // pixel aspect ratio

        // 3. NETSCAPE2.0 Application Extension for looping animation
        out.write(0x21)
        out.write(0xFF)
        out.write(0x0B)
        out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
        out.write(0x03)
        out.write(0x01)
        writeShortLE(loopCount)
        out.write(0x00)
    }

    /**
     * Appends one ARGB_8888 pixel frame of size [width] x [height].
     * @param argbPixels packed ARGB ints (`0xAARRGGBB`)
     * @param delayMs frame display duration in milliseconds
     */
    fun addFrame(argbPixels: IntArray, delayMs: Int) {
        require(argbPixels.size == width * height) {
            "Expected ${width * height} pixels, got ${argbPixels.size}"
        }
        if (!started) start()

        val palette = buildMedianCutPalette(argbPixels)
        val indexedPixels = mapPixelsToPalette(argbPixels, palette)

        // 1. Graphic Control Extension
        val delayCentis = max(2, (delayMs + 5) / 10) // minimum 20ms for smooth playback in players
        out.write(0x21)
        out.write(0xF9)
        out.write(0x04)
        out.write(0x04) // disposal=1 (do not dispose), user input=0, transparent=0
        writeShortLE(delayCentis)
        out.write(0x00) // transparent color index
        out.write(0x00) // block terminator

        // 2. Image Descriptor with 256-color Local Color Table
        out.write(0x2C)
        writeShortLE(0) // left
        writeShortLE(0) // top
        writeShortLE(width)
        writeShortLE(height)
        out.write(0x87) // LCT flag=1, interlace=0, sort=0, LCT size=7 => 256 entries

        // 3. Local Color Table (256 * 3 bytes)
        out.write(palette)

        // 4. LZW compressed pixel stream
        writeLzwData(indexedPixels)
    }

    fun finish() {
        if (finished) return
        if (!started) start()
        finished = true
        out.write(0x3B) // GIF Trailer
        out.flush()
    }

    private fun writeShortLE(value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
    }

    private data class ColorBox(
        val colors: IntArray,
        val start: Int,
        val end: Int, // exclusive
        val rMin: Int,
        val rMax: Int,
        val gMin: Int,
        val gMax: Int,
        val bMin: Int,
        val bMax: Int
    ) {
        val count: Int get() = end - start
        val longestAxis: Int
            get() {
                val dr = rMax - rMin
                val dg = gMax - gMin
                val db = bMax - bMin
                return when {
                    dg >= dr && dg >= db -> 1
                    dr >= dg && dr >= db -> 0
                    else -> 2
                }
            }
        val volumeScore: Int
            get() = max(rMax - rMin, max(gMax - gMin, bMax - bMin)) * count
    }

    private fun createBox(colors: IntArray, start: Int, end: Int): ColorBox {
        var rMin = 255
        var rMax = 0
        var gMin = 255
        var gMax = 0
        var bMin = 255
        var bMax = 0
        for (i in start until end) {
            val c = colors[i]
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            if (r < rMin) rMin = r
            if (r > rMax) rMax = r
            if (g < gMin) gMin = g
            if (g > gMax) gMax = g
            if (b < bMin) bMin = b
            if (b > bMax) bMax = b
        }
        return ColorBox(colors, start, end, rMin, rMax, gMin, gMax, bMin, bMax)
    }

    private fun buildMedianCutPalette(pixels: IntArray): ByteArray {
        // Sample up to ~8192 pixels uniformly for fast palette generation
        val step = max(1, pixels.size / 8192)
        val sampleCount = (pixels.size + step - 1) / step
        val sample = IntArray(sampleCount)
        var sIdx = 0
        var i = 0
        while (i < pixels.size && sIdx < sampleCount) {
            sample[sIdx++] = pixels[i] and 0x00FFFFFF
            i += step
        }

        val queue = PriorityQueue<ColorBox>(256, compareByDescending { it.volumeScore })
        queue.add(createBox(sample, 0, sIdx))

        while (queue.size < 256) {
            val box = queue.poll() ?: break
            if (box.count <= 1 || (box.rMax == box.rMin && box.gMax == box.gMin && box.bMax == box.bMin)) {
                queue.add(box)
                break
            }

            val axis = box.longestAxis
            val slice = box.colors.copyOfRange(box.start, box.end)
            val boxed = slice.sortedBy { c ->
                when (axis) {
                    0 -> (c ushr 16) and 0xFF
                    1 -> (c ushr 8) and 0xFF
                    else -> c and 0xFF
                }
            }
            for (k in boxed.indices) {
                box.colors[box.start + k] = boxed[k]
            }

            val mid = box.start + box.count / 2
            queue.add(createBox(box.colors, box.start, mid))
            queue.add(createBox(box.colors, mid, box.end))
        }

        val palette = ByteArray(256 * 3)
        var idx = 0
        for (box in queue) {
            if (idx >= 256) break
            var rSum = 0L
            var gSum = 0L
            var bSum = 0L
            for (k in box.start until box.end) {
                val c = box.colors[k]
                rSum += (c ushr 16) and 0xFF
                gSum += (c ushr 8) and 0xFF
                bSum += c and 0xFF
            }
            val cnt = max(1, box.count)
            palette[idx * 3] = (rSum / cnt).toInt().toByte()
            palette[idx * 3 + 1] = (gSum / cnt).toInt().toByte()
            palette[idx * 3 + 2] = (bSum / cnt).toInt().toByte()
            idx++
        }
        return palette
    }

    private fun mapPixelsToPalette(pixels: IntArray, palette: ByteArray): ByteArray {
        val lut = IntArray(32768) { -1 }
        val result = ByteArray(pixels.size)

        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            val key = ((r ushr 3) shl 10) or ((g ushr 3) shl 5) or (b ushr 3)

            var best = lut[key]
            if (best == -1) {
                var bestDist = Int.MAX_VALUE
                best = 0
                for (p in 0 until 256) {
                    val pr = palette[p * 3].toInt() and 0xFF
                    val pg = palette[p * 3 + 1].toInt() and 0xFF
                    val pb = palette[p * 3 + 2].toInt() and 0xFF
                    val dr = r - pr
                    val dg = g - pg
                    val db = b - pb
                    // Perceptual RGB weighting (2:4:3 approx)
                    val dist = dr * dr * 2 + dg * dg * 4 + db * db * 3
                    if (dist < bestDist) {
                        bestDist = dist
                        best = p
                        if (dist == 0) break
                    }
                }
                lut[key] = best
            }
            result[i] = best.toByte()
        }
        return result
    }

    private fun writeLzwData(indexedPixels: ByteArray) {
        val minCodeSize = 8
        out.write(minCodeSize)

        val clearCode = 1 shl minCodeSize // 256
        val eoiCode = clearCode + 1 // 257
        val maxCode = 4096
        val hashSize = 5003

        val hashKeys = IntArray(hashSize) { -1 }
        val hashVals = IntArray(hashSize)

        val blockBuf = ByteArray(256)
        var blockLen = 0
        var bitBuf = 0
        var bitCount = 0

        var codeSize = minCodeSize + 1 // 9
        var nextCode = eoiCode + 1 // 258

        fun flushBlock() {
            if (blockLen > 0) {
                out.write(blockLen)
                out.write(blockBuf, 0, blockLen)
                blockLen = 0
            }
        }

        fun emitCode(code: Int) {
            bitBuf = bitBuf or (code shl bitCount)
            bitCount += codeSize
            while (bitCount >= 8) {
                blockBuf[blockLen++] = (bitBuf and 0xFF).toByte()
                bitBuf = bitBuf ushr 8
                bitCount -= 8
                if (blockLen == 255) {
                    flushBlock()
                }
            }
        }

        fun resetTable() {
            hashKeys.fill(-1)
            codeSize = minCodeSize + 1
            nextCode = eoiCode + 1
        }

        emitCode(clearCode)

        if (indexedPixels.isNotEmpty()) {
            var prefix = indexedPixels[0].toInt() and 0xFF
            for (i in 1 until indexedPixels.size) {
                val k = indexedPixels[i].toInt() and 0xFF
                val combinedKey = (prefix shl 8) or k
                var slot = (combinedKey * 31) % hashSize
                if (slot < 0) slot += hashSize

                var foundCode = -1
                while (hashKeys[slot] != -1) {
                    if (hashKeys[slot] == combinedKey) {
                        foundCode = hashVals[slot]
                        break
                    }
                    slot++
                    if (slot == hashSize) slot = 0
                }

                if (foundCode != -1) {
                    prefix = foundCode
                } else {
                    emitCode(prefix)
                    if (nextCode < maxCode) {
                        hashKeys[slot] = combinedKey
                        hashVals[slot] = nextCode
                        if (nextCode == (1 shl codeSize) && codeSize < 12) {
                            codeSize++
                        }
                        nextCode++
                    } else {
                        emitCode(clearCode)
                        resetTable()
                    }
                    prefix = k
                }
            }
            emitCode(prefix)
        }

        emitCode(eoiCode)
        if (bitCount > 0) {
            blockBuf[blockLen++] = (bitBuf and 0xFF).toByte()
            if (blockLen == 255) flushBlock()
        }
        flushBlock()
        out.write(0x00) // LZW sub-block terminator
    }
}
