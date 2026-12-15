package com.clipvault.app.data.gif

import java.io.File
import java.io.RandomAccessFile

/**
 * Lightweight pure-Kotlin ISO BMFF (MP4) box parser that reads video duration
 * directly from `moov -> mvhd` (or `trak -> mdia -> mdhd` / `mvex -> mehd`).
 *
 * Used as a rock-solid fallback when Android OEM `MediaMetadataRetriever` returns
 * null duration on Twitter `ftypiso5` GIF MP4 files.
 */
object Mp4BoxParser {

    private val containerBoxes = setOf("moov", "trak", "mdia", "mvex")

    fun readDurationMs(file: File): Long? {
        if (!file.exists() || file.length() < 16L) return null
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                parseBoxes(raf, 0L, raf.length(), depth = 0)
            }
        }.getOrNull()
    }

    fun readDurationMs(bytes: ByteArray): Long? {
        if (bytes.size < 16) return null
        return runCatching {
            parseBoxesFromBytes(bytes, 0, bytes.size, depth = 0)
        }.getOrNull()
    }

    /**
     * Twitter/X GIF MP4 files are standard non-fragmented `moov`+`mdat` files, yet carry
     * `ftyp` major brand `iso5` (and compatible brand `iso6`), which causes some Android OEM
     * Stagefright `MediaMetadataRetriever` / `MediaExtractor` implementations to reject the
     * container or fail to decode frames.
     *
     * When the file has a top-level `moov` box and no `moof` box, patching `iso5` -> `isom`
     * and `iso6` -> `iso2` in-place preserves exact file length and all `stco` offsets while
     * making the container universally readable as standard MP4.
     *
     * @return `true` if the file header was patched.
     */
    fun normalizeIso5BrandInPlace(file: File): Boolean {
        if (!file.exists() || file.length() < 24L) return false
        return runCatching {
            RandomAccessFile(file, "rw").use { raf ->
                val fileLen = raf.length()
                val header = ByteArray(8)
                var ftypStart = -1L
                var ftypSize = 0L
                var hasMoov = false
                var hasMoof = false

                var offset = 0L
                while (offset + 8L <= fileLen) {
                    raf.seek(offset)
                    if (raf.read(header) != 8) break
                    var boxSize = readUInt32(header, 0)
                    val boxType = String(header, 4, 4, Charsets.ISO_8859_1)
                    var headerLen = 8L
                    if (boxSize == 1L) {
                        if (offset + 16L > fileLen) break
                        val ext = ByteArray(8)
                        if (raf.read(ext) != 8) break
                        boxSize = readUInt64(ext, 0)
                        headerLen = 16L
                    } else if (boxSize == 0L) {
                        boxSize = fileLen - offset
                    }
                    if (boxSize < headerLen || offset + boxSize > fileLen) break

                    when (boxType) {
                        "ftyp" -> if (ftypStart < 0L) {
                            ftypStart = offset + headerLen
                            ftypSize = boxSize - headerLen
                        }
                        "moov" -> hasMoov = true
                        "moof" -> hasMoof = true
                    }
                    offset += boxSize
                }

                if (ftypStart < 0L || ftypSize < 8L || ftypSize > 256L || !hasMoov || hasMoof) {
                    return@use false
                }

                val payload = ByteArray(ftypSize.toInt())
                raf.seek(ftypStart)
                raf.readFully(payload)

                if (!normalizeFtypPayloadBytes(payload)) return@use false

                raf.seek(ftypStart)
                raf.write(payload)
                true
            }
        }.getOrDefault(false)
    }

    internal fun normalizeFtypPayloadBytes(payload: ByteArray): Boolean {
        if (payload.size < 8) return false
        var changed = false

        // Major brand at bytes 0..3
        val major = String(payload, 0, 4, Charsets.ISO_8859_1)
        if (major == "iso5" || major == "iso6") {
            "isom".toByteArray(Charsets.ISO_8859_1).copyInto(payload, 0)
            changed = true
        }

        // Compatible brands start at byte 8 (4 bytes each)
        var pos = 8
        while (pos + 4 <= payload.size) {
            val brand = String(payload, pos, 4, Charsets.ISO_8859_1)
            if (brand == "iso5" || brand == "iso6") {
                "iso2".toByteArray(Charsets.ISO_8859_1).copyInto(payload, pos)
                changed = true
            }
            pos += 4
        }
        return changed
    }

    private fun parseBoxes(raf: RandomAccessFile, start: Long, end: Long, depth: Int): Long? {
        if (depth > 6) return null
        var offset = start
        var fallbackMdhdMs: Long? = null
        val header = ByteArray(8)

        while (offset + 8L <= end) {
            raf.seek(offset)
            if (raf.read(header) != 8) break

            var boxSize = readUInt32(header, 0)
            val boxType = String(header, 4, 4, Charsets.ISO_8859_1)
            var headerLen = 8L

            if (boxSize == 1L) {
                if (offset + 16L > end) break
                val ext = ByteArray(8)
                if (raf.read(ext) != 8) break
                boxSize = readUInt64(ext, 0)
                headerLen = 16L
            } else if (boxSize == 0L) {
                boxSize = end - offset
            }

            if (boxSize < headerLen || offset + boxSize > end) break

            val payloadStart = offset + headerLen
            val payloadEnd = offset + boxSize

            when (boxType) {
                "mvhd" -> {
                    val payloadLen = (payloadEnd - payloadStart).toInt().coerceAtMost(64)
                    if (payloadLen >= 20) {
                        val payload = ByteArray(payloadLen)
                        raf.seek(payloadStart)
                        raf.readFully(payload)
                        val ms = parseMvhdOrMdhdMs(payload)
                        if (ms != null && ms > 0L) return ms
                    }
                }

                "mdhd" -> {
                    val payloadLen = (payloadEnd - payloadStart).toInt().coerceAtMost(64)
                    if (payloadLen >= 20) {
                        val payload = ByteArray(payloadLen)
                        raf.seek(payloadStart)
                        raf.readFully(payload)
                        val ms = parseMvhdOrMdhdMs(payload)
                        if (ms != null && ms > 0L && (fallbackMdhdMs == null || ms > fallbackMdhdMs)) {
                            fallbackMdhdMs = ms
                        }
                    }
                }

                in containerBoxes -> {
                    val nested = parseBoxes(raf, payloadStart, payloadEnd, depth + 1)
                    if (nested != null && nested > 0L) {
                        if (boxType == "moov") return nested
                        if (fallbackMdhdMs == null || nested > fallbackMdhdMs) {
                            fallbackMdhdMs = nested
                        }
                    }
                }
            }

            offset = payloadEnd
        }

        return fallbackMdhdMs
    }

    private fun parseBoxesFromBytes(buf: ByteArray, start: Int, end: Int, depth: Int): Long? {
        if (depth > 6) return null
        var offset = start
        var fallbackMdhdMs: Long? = null

        while (offset + 8 <= end) {
            var boxSize = readUInt32(buf, offset)
            val boxType = String(buf, offset + 4, 4, Charsets.ISO_8859_1)
            var headerLen = 8L

            if (boxSize == 1L) {
                if (offset + 16 > end) break
                boxSize = readUInt64(buf, offset + 8)
                headerLen = 16L
            } else if (boxSize == 0L) {
                boxSize = (end - offset).toLong()
            }

            if (boxSize < headerLen || offset + boxSize > end) break

            val payloadStart = offset + headerLen.toInt()
            val payloadEnd = offset + boxSize.toInt()

            when (boxType) {
                "mvhd" -> {
                    val payload = buf.copyOfRange(payloadStart, minOf(payloadEnd, payloadStart + 64))
                    val ms = parseMvhdOrMdhdMs(payload)
                    if (ms != null && ms > 0L) return ms
                }

                "mdhd" -> {
                    val payload = buf.copyOfRange(payloadStart, minOf(payloadEnd, payloadStart + 64))
                    val ms = parseMvhdOrMdhdMs(payload)
                    if (ms != null && ms > 0L && (fallbackMdhdMs == null || ms > fallbackMdhdMs)) {
                        fallbackMdhdMs = ms
                    }
                }

                in containerBoxes -> {
                    val nested = parseBoxesFromBytes(buf, payloadStart, payloadEnd, depth + 1)
                    if (nested != null && nested > 0L) {
                        if (boxType == "moov") return nested
                        if (fallbackMdhdMs == null || nested > fallbackMdhdMs) {
                            fallbackMdhdMs = nested
                        }
                    }
                }
            }

            offset = payloadEnd
        }

        return fallbackMdhdMs
    }

    private fun parseMvhdOrMdhdMs(payload: ByteArray): Long? {
        if (payload.size < 20) return null
        val version = payload[0].toInt() and 0xFF
        return when (version) {
            0 -> {
                // FullBox(4) + creation(4) + modification(4) + timescale(4) + duration(4)
                val timescale = readUInt32(payload, 12)
                val duration = readUInt32(payload, 16)
                if (timescale > 0L && duration > 0L && duration != 0xFFFFFFFFL) {
                    (duration * 1000L) / timescale
                } else {
                    null
                }
            }

            1 -> {
                if (payload.size < 32) return null
                // FullBox(4) + creation(8) + modification(8) + timescale(4) + duration(8)
                val timescale = readUInt32(payload, 20)
                val duration = readUInt64(payload, 24)
                if (timescale > 0L && duration > 0L) {
                    (duration * 1000L) / timescale
                } else {
                    null
                }
            }

            else -> null
        }
    }

    private fun readUInt32(buf: ByteArray, offset: Int): Long {
        return ((buf[offset].toLong() and 0xFF) shl 24) or
            ((buf[offset + 1].toLong() and 0xFF) shl 16) or
            ((buf[offset + 2].toLong() and 0xFF) shl 8) or
            (buf[offset + 3].toLong() and 0xFF)
    }

    private fun readUInt64(buf: ByteArray, offset: Int): Long {
        val hi = readUInt32(buf, offset)
        val lo = readUInt32(buf, offset + 4)
        return (hi shl 32) or lo
    }
}
