package com.clipvault.app.data.gif

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.max

/**
 * Pure-Kotlin ISO BMFF (MP4) H.264/HEVC video sample demuxer.
 *
 * Completely independent of Android Stagefright's `MediaExtractor` / `MPEG4Extractor`,
 * serving as a rock-solid fallback for Twitter `ftypiso5` MP4s or OEM ROMs where the
 * platform extractor fails to expose tracks or samples.
 */
object Mp4SampleDemuxer {

    private val ANNEX_B_START_CODE = byteArrayOf(0, 0, 0, 1)
    private const val MAX_MOOV_BYTES = 32 * 1024 * 1024 // 32 MB safety cap

    data class VideoSample(
        val fileOffset: Long,
        val size: Int,
        val ptsUs: Long,
        val isKeyFrame: Boolean
    )

    data class VideoTrack(
        val mime: String,
        val width: Int,
        val height: Int,
        val rotation: Int,
        val durationMs: Long,
        val timescale: Long,
        val nalLengthSize: Int,
        val csd0: ByteArray,
        val csd1: ByteArray?,
        val samples: List<VideoSample>,
        val maxSampleSize: Int
    )

    fun parseVideoTrack(file: File): VideoTrack? {
        if (!file.exists() || file.length() < 32L) return null
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val moovBytes = readTopLevelBoxPayload(raf, "moov") ?: return@use null
                parseMoovForVideoTrack(moovBytes)
            }
        }.getOrNull()
    }

    fun parseVideoTrack(mp4Bytes: ByteArray): VideoTrack? {
        if (mp4Bytes.size < 32) return null
        return runCatching {
            val moovRange = findBoxRange(mp4Bytes, 0, mp4Bytes.size, "moov") ?: return@runCatching null
            parseMoovForVideoTrack(mp4Bytes.copyOfRange(moovRange.first, moovRange.second))
        }.getOrNull()
    }

    /**
     * Converts a single length-prefixed AVCC/HVCC sample into an Annex-B byte stream
     * (`00 00 00 01` start codes) suitable for direct `MediaCodec` input.
     */
    fun convertSampleToAnnexB(
        rawSample: ByteArray,
        nalLengthSize: Int,
        mime: String,
        csd0: ByteArray,
        csd1: ByteArray?,
        prependCsdIfMissing: Boolean
    ): ByteArray {
        val lenBytes = nalLengthSize.coerceIn(1, 4)
        val out = ByteArrayOutputStream(rawSample.size + 64)
        var pos = 0
        var hasSps = false
        var validNals = 0

        // First scan to see if SPS/VPS is already present when prependCsdIfMissing is requested
        if (prependCsdIfMissing) {
            var scan = 0
            while (scan + lenBytes <= rawSample.size) {
                val naluLen = readLength(rawSample, scan, lenBytes)
                scan += lenBytes
                if (naluLen <= 0 || scan + naluLen > rawSample.size) break
                val firstByte = rawSample[scan].toInt() and 0xFF
                if (mime == "video/avc" && (firstByte and 0x1F) == 7) {
                    hasSps = true
                    break
                }
                if (mime == "video/hevc" && ((firstByte ushr 1) and 0x3F) == 32) {
                    hasSps = true
                    break
                }
                scan += naluLen
            }
            if (!hasSps) {
                if (csd0.isNotEmpty()) out.write(csd0)
                if (csd1 != null && csd1.isNotEmpty()) out.write(csd1)
            }
        }

        while (pos + lenBytes <= rawSample.size) {
            val naluLen = readLength(rawSample, pos, lenBytes)
            pos += lenBytes
            if (naluLen <= 0 || pos + naluLen > rawSample.size) {
                break
            }
            out.write(ANNEX_B_START_CODE)
            out.write(rawSample, pos, naluLen)
            pos += naluLen
            validNals++
        }

        if (validNals == 0) {
            // Sample may already be Annex-B formatted
            val fallback = ByteArrayOutputStream(rawSample.size + 64)
            if (prependCsdIfMissing) {
                if (csd0.isNotEmpty()) fallback.write(csd0)
                if (csd1 != null && csd1.isNotEmpty()) fallback.write(csd1)
            }
            fallback.write(rawSample)
            return fallback.toByteArray()
        }

        return out.toByteArray()
    }

    /**
     * Reads sample bytes from [raf] and converts them to Annex-B format.
     */
    fun readSampleAnnexB(
        raf: RandomAccessFile,
        track: VideoTrack,
        sampleIndex: Int,
        prependCsdIfMissing: Boolean
    ): ByteArray? {
        val sample = track.samples.getOrNull(sampleIndex) ?: return null
        if (sample.size <= 0 || sample.fileOffset < 0L || sample.fileOffset + sample.size > raf.length()) {
            return null
        }
        val raw = ByteArray(sample.size)
        raf.seek(sample.fileOffset)
        raf.readFully(raw)
        return convertSampleToAnnexB(
            rawSample = raw,
            nalLengthSize = track.nalLengthSize,
            mime = track.mime,
            csd0 = track.csd0,
            csd1 = track.csd1,
            prependCsdIfMissing = prependCsdIfMissing
        )
    }

    private fun readTopLevelBoxPayload(raf: RandomAccessFile, targetType: String): ByteArray? {
        val fileLen = raf.length()
        val header = ByteArray(8)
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

            if (boxType == targetType) {
                val payloadLen = boxSize - headerLen
                if (payloadLen <= 0L || payloadLen > MAX_MOOV_BYTES) return null
                val buf = ByteArray(payloadLen.toInt())
                raf.seek(offset + headerLen)
                raf.readFully(buf)
                return buf
            }
            offset += boxSize
        }
        return null
    }

    private fun parseMoovForVideoTrack(moov: ByteArray): VideoTrack? {
        var movieTimescale = 0L
        var movieDurationMs = 0L

        forEachChildBox(moov, 0, moov.size) { type, start, end ->
            if (type == "mvhd") {
                val (ts, dur) = parseMvhdOrMdhd(moov, start, end) ?: return@forEachChildBox
                if (ts > 0L) {
                    movieTimescale = ts
                    if (dur > 0L) movieDurationMs = (dur * 1000L) / ts
                }
            }
        }

        var result: VideoTrack? = null
        forEachChildBox(moov, 0, moov.size) { type, start, end ->
            if (type == "trak" && result == null) {
                result = parseTrakBox(moov, start, end, movieTimescale, movieDurationMs)
            }
        }
        return result
    }

    private fun parseTrakBox(
        buf: ByteArray,
        start: Int,
        end: Int,
        movieTimescale: Long,
        movieDurationMs: Long
    ): VideoTrack? {
        var tkhdWidth = 0
        var tkhdHeight = 0
        var rotation = 0
        var editMediaTimeOffset = 0L
        var mdiaRange: Pair<Int, Int>? = null

        forEachChildBox(buf, start, end) { type, s, e ->
            when (type) {
                "tkhd" -> {
                    val info = parseTkhd(buf, s, e)
                    if (info != null) {
                        tkhdWidth = info.width
                        tkhdHeight = info.height
                        rotation = info.rotation
                    }
                }
                "edts" -> {
                    val elst = findBoxRange(buf, s, e, "elst")
                    if (elst != null) {
                        editMediaTimeOffset = parseElstMediaTimeOffset(buf, elst.first, elst.second)
                    }
                }
                "mdia" -> mdiaRange = s to e
            }
        }

        val (mdiaStart, mdiaEnd) = mdiaRange ?: return null
        var handlerType = ""
        var timescale = 0L
        var mdhdDuration = 0L
        var minfRange: Pair<Int, Int>? = null

        forEachChildBox(buf, mdiaStart, mdiaEnd) { type, s, e ->
            when (type) {
                "hdlr" -> {
                    if (e - s >= 12) {
                        handlerType = String(buf, s + 8, 4, Charsets.ISO_8859_1)
                    }
                }
                "mdhd" -> {
                    val parsed = parseMvhdOrMdhd(buf, s, e)
                    if (parsed != null) {
                        timescale = parsed.first
                        mdhdDuration = parsed.second
                    }
                }
                "minf" -> minfRange = s to e
            }
        }

        if (handlerType.isNotEmpty() && handlerType != "vide") return null
        val (minfStart, minfEnd) = minfRange ?: return null
        val stblRange = findBoxRange(buf, minfStart, minfEnd, "stbl") ?: return null

        var stsdInfo: StsdCodecInfo? = null
        var sttsDeltas: LongArray? = null
        var cttsOffsets: LongArray? = null
        var stssSyncSet: HashSet<Int>? = null
        var stscEntries: List<StscEntry>? = null
        var sampleSizes: IntArray? = null
        var chunkOffsets: LongArray? = null

        forEachChildBox(buf, stblRange.first, stblRange.second) { type, s, e ->
            when (type) {
                "stsd" -> stsdInfo = parseStsd(buf, s, e)
                "stts" -> sttsDeltas = parseStts(buf, s, e)
                "ctts" -> cttsOffsets = parseCtts(buf, s, e)
                "stss" -> stssSyncSet = parseStss(buf, s, e)
                "stsc" -> stscEntries = parseStsc(buf, s, e)
                "stsz" -> sampleSizes = parseStsz(buf, s, e)
                "stco" -> chunkOffsets = parseStco(buf, s, e)
                "co64" -> chunkOffsets = parseCo64(buf, s, e)
            }
        }

        val codec = stsdInfo ?: return null
        val sizes = sampleSizes ?: return null
        val chunks = chunkOffsets ?: return null
        val stsc = stscEntries ?: return null
        if (sizes.isEmpty() || chunks.isEmpty() || stsc.isEmpty()) return null

        val effectiveTimescale = when {
            timescale > 0L -> timescale
            movieTimescale > 0L -> movieTimescale
            else -> 1000L
        }

        // Expand stsc + chunkOffsets + sampleSizes into per-sample file offsets
        val sampleOffsets = LongArray(sizes.size)
        var sampleIdx = 0
        for (chunkIdx in chunks.indices) {
            val oneBasedChunk = chunkIdx + 1
            val samplesInChunk = samplesPerChunkFor(stsc, oneBasedChunk)
            var currentOffset = chunks[chunkIdx]
            for (k in 0 until samplesInChunk) {
                if (sampleIdx >= sizes.size) break
                sampleOffsets[sampleIdx] = currentOffset
                currentOffset += sizes[sampleIdx].toLong()
                sampleIdx++
            }
            if (sampleIdx >= sizes.size) break
        }
        if (sampleIdx == 0) return null

        val totalSamples = sampleIdx
        val samples = ArrayList<VideoSample>(totalSamples)
        var dts = 0L
        var maxSampleSize = 0
        var maxPtsUs = 0L

        for (i in 0 until totalSamples) {
            val delta = if (sttsDeltas != null && i < sttsDeltas!!.size) {
                sttsDeltas!![i]
            } else {
                sttsDeltas?.lastOrNull() ?: (effectiveTimescale / 30L).coerceAtLeast(1L)
            }
            val cts = if (cttsOffsets != null && i < cttsOffsets!!.size) cttsOffsets!![i] else 0L
            val adjustedPts = dts + cts - editMediaTimeOffset
            val ptsUs = max(0L, (adjustedPts * 1_000_000L) / effectiveTimescale)
            if (ptsUs > maxPtsUs) maxPtsUs = ptsUs

            val sz = sizes[i]
            if (sz > maxSampleSize) maxSampleSize = sz

            val isKey = stssSyncSet == null || stssSyncSet!!.contains(i + 1)
            samples.add(
                VideoSample(
                    fileOffset = sampleOffsets[i],
                    size = sz,
                    ptsUs = ptsUs,
                    isKeyFrame = isKey
                )
            )
            dts += delta
        }

        val width = codec.width.takeIf { it > 0 } ?: tkhdWidth.takeIf { it > 0 } ?: 0
        val height = codec.height.takeIf { it > 0 } ?: tkhdHeight.takeIf { it > 0 } ?: 0
        val durationMs = when {
            mdhdDuration > 0L && effectiveTimescale > 0L -> (mdhdDuration * 1000L) / effectiveTimescale
            movieDurationMs > 0L -> movieDurationMs
            dts > 0L && effectiveTimescale > 0L -> (dts * 1000L) / effectiveTimescale
            maxPtsUs > 0L -> maxPtsUs / 1000L
            else -> 0L
        }

        return VideoTrack(
            mime = codec.mime,
            width = width,
            height = height,
            rotation = rotation,
            durationMs = durationMs,
            timescale = effectiveTimescale,
            nalLengthSize = codec.nalLengthSize,
            csd0 = codec.csd0,
            csd1 = codec.csd1,
            samples = samples,
            maxSampleSize = maxSampleSize
        )
    }

    private data class TkhdInfo(val width: Int, val height: Int, val rotation: Int)

    private fun parseTkhd(buf: ByteArray, start: Int, end: Int): TkhdInfo? {
        val len = end - start
        if (len < 84) return null
        val version = buf[start].toInt() and 0xFF
        val matrixOff = if (version == 1) start + 52 else start + 40
        val widthOff = matrixOff + 36
        if (widthOff + 8 > end) return null

        val a = readInt32(buf, matrixOff)
        val b = readInt32(buf, matrixOff + 4)
        val c = readInt32(buf, matrixOff + 12)
        val d = readInt32(buf, matrixOff + 16)
        val rotation = when {
            a == 0 && b > 0 && c < 0 && d == 0 -> 90
            a < 0 && b == 0 && c == 0 && d < 0 -> 180
            a == 0 && b < 0 && c > 0 && d == 0 -> 270
            else -> 0
        }

        val width = (readUInt32(buf, widthOff) ushr 16).toInt()
        val height = (readUInt32(buf, widthOff + 4) ushr 16).toInt()
        return TkhdInfo(width, height, rotation)
    }

    private fun parseElstMediaTimeOffset(buf: ByteArray, start: Int, end: Int): Long {
        if (end - start < 8) return 0L
        val version = buf[start].toInt() and 0xFF
        val count = readUInt32(buf, start + 4).toInt().coerceAtMost(64)
        var pos = start + 8
        for (i in 0 until count) {
            if (version == 1) {
                if (pos + 20 > end) break
                val mediaTime = readInt64(buf, pos + 8)
                if (mediaTime >= 0L) return mediaTime
                pos += 20
            } else {
                if (pos + 12 > end) break
                val mediaTime = readInt32(buf, pos + 4).toLong()
                if (mediaTime >= 0L) return mediaTime
                pos += 12
            }
        }
        return 0L
    }

    private fun parseMvhdOrMdhd(buf: ByteArray, start: Int, end: Int): Pair<Long, Long>? {
        val len = end - start
        if (len < 20) return null
        val version = buf[start].toInt() and 0xFF
        return when (version) {
            0 -> {
                val ts = readUInt32(buf, start + 12)
                val dur = readUInt32(buf, start + 16)
                val safeDur = if (dur == 0xFFFFFFFFL) 0L else dur
                ts to safeDur
            }
            1 -> {
                if (len < 32) return null
                val ts = readUInt32(buf, start + 20)
                val dur = readUInt64(buf, start + 24)
                ts to dur
            }
            else -> null
        }
    }

    private data class StsdCodecInfo(
        val mime: String,
        val width: Int,
        val height: Int,
        val nalLengthSize: Int,
        val csd0: ByteArray,
        val csd1: ByteArray?
    )

    private fun parseStsd(buf: ByteArray, start: Int, end: Int): StsdCodecInfo? {
        if (end - start < 16) return null
        var result: StsdCodecInfo? = null
        // FullBox(4) + entry_count(4) => child sample entries start at start + 8
        forEachChildBox(buf, start + 8, end) { entryType, entryStart, entryEnd ->
            if (result != null) return@forEachChildBox
            val entryLen = entryEnd - entryStart
            if (entryLen < 78) return@forEachChildBox

            val width = readUInt16(buf, entryStart + 24)
            val height = readUInt16(buf, entryStart + 26)
            val childStart = entryStart + 78

            when (entryType) {
                "avc1", "avc3" -> {
                    val avccRange = findBoxRange(buf, childStart, entryEnd, "avcC") ?: return@forEachChildBox
                    val parsed = parseAvcC(buf, avccRange.first, avccRange.second) ?: return@forEachChildBox
                    result = StsdCodecInfo(
                        mime = "video/avc",
                        width = width,
                        height = height,
                        nalLengthSize = parsed.nalLengthSize,
                        csd0 = parsed.csd0,
                        csd1 = parsed.csd1
                    )
                }
                "hvc1", "hev1" -> {
                    val hvccRange = findBoxRange(buf, childStart, entryEnd, "hvcC") ?: return@forEachChildBox
                    val parsed = parseHvcC(buf, hvccRange.first, hvccRange.second) ?: return@forEachChildBox
                    result = StsdCodecInfo(
                        mime = "video/hevc",
                        width = width,
                        height = height,
                        nalLengthSize = parsed.nalLengthSize,
                        csd0 = parsed.csd0,
                        csd1 = null
                    )
                }
            }
        }
        return result
    }

    private data class CodecConfigData(
        val nalLengthSize: Int,
        val csd0: ByteArray,
        val csd1: ByteArray?
    )

    private fun parseAvcC(buf: ByteArray, start: Int, end: Int): CodecConfigData? {
        if (end - start < 7) return null
        val nalLengthSize = (buf[start + 4].toInt() and 0x03) + 1
        val numSps = buf[start + 5].toInt() and 0x1F
        var pos = start + 6

        val spsOut = ByteArrayOutputStream()
        for (i in 0 until numSps) {
            if (pos + 2 > end) return null
            val spsLen = readUInt16(buf, pos)
            pos += 2
            if (spsLen <= 0 || pos + spsLen > end) return null
            spsOut.write(ANNEX_B_START_CODE)
            spsOut.write(buf, pos, spsLen)
            pos += spsLen
        }

        if (pos + 1 > end) return null
        val numPps = buf[pos].toInt() and 0xFF
        pos += 1

        val ppsOut = ByteArrayOutputStream()
        for (i in 0 until numPps) {
            if (pos + 2 > end) return null
            val ppsLen = readUInt16(buf, pos)
            pos += 2
            if (ppsLen <= 0 || pos + ppsLen > end) return null
            ppsOut.write(ANNEX_B_START_CODE)
            ppsOut.write(buf, pos, ppsLen)
            pos += ppsLen
        }

        val csd0 = spsOut.toByteArray()
        val csd1 = ppsOut.toByteArray()
        if (csd0.isEmpty()) return null
        return CodecConfigData(
            nalLengthSize = nalLengthSize,
            csd0 = csd0,
            csd1 = csd1.takeIf { it.isNotEmpty() }
        )
    }

    private fun parseHvcC(buf: ByteArray, start: Int, end: Int): CodecConfigData? {
        if (end - start < 23) return null
        val nalLengthSize = (buf[start + 21].toInt() and 0x03) + 1
        val numArrays = buf[start + 22].toInt() and 0xFF
        var pos = start + 23
        val csdOut = ByteArrayOutputStream()

        for (a in 0 until numArrays) {
            if (pos + 3 > end) break
            pos += 1 // array_completeness + nal_unit_type
            val numNalus = readUInt16(buf, pos)
            pos += 2
            for (n in 0 until numNalus) {
                if (pos + 2 > end) break
                val naluLen = readUInt16(buf, pos)
                pos += 2
                if (naluLen <= 0 || pos + naluLen > end) break
                csdOut.write(ANNEX_B_START_CODE)
                csdOut.write(buf, pos, naluLen)
                pos += naluLen
            }
        }

        val csd0 = csdOut.toByteArray()
        if (csd0.isEmpty()) return null
        return CodecConfigData(nalLengthSize = nalLengthSize, csd0 = csd0, csd1 = null)
    }

    private fun parseStts(buf: ByteArray, start: Int, end: Int): LongArray? {
        if (end - start < 8) return null
        val entryCount = readUInt32(buf, start + 4).toInt()
        if (entryCount <= 0 || start + 8 + entryCount * 8 > end) return null
        var total = 0L
        for (i in 0 until entryCount) {
            total += readUInt32(buf, start + 8 + i * 8)
            if (total > 2_000_000L) return null
        }
        val out = LongArray(total.toInt())
        var idx = 0
        for (i in 0 until entryCount) {
            val count = readUInt32(buf, start + 8 + i * 8).toInt()
            val delta = readUInt32(buf, start + 12 + i * 8)
            for (k in 0 until count) {
                if (idx < out.size) out[idx++] = delta
            }
        }
        return out
    }

    private fun parseCtts(buf: ByteArray, start: Int, end: Int): LongArray? {
        if (end - start < 8) return null
        val version = buf[start].toInt() and 0xFF
        val entryCount = readUInt32(buf, start + 4).toInt()
        if (entryCount <= 0 || start + 8 + entryCount * 8 > end) return null
        var total = 0L
        for (i in 0 until entryCount) {
            total += readUInt32(buf, start + 8 + i * 8)
            if (total > 2_000_000L) return null
        }
        val out = LongArray(total.toInt())
        var idx = 0
        for (i in 0 until entryCount) {
            val count = readUInt32(buf, start + 8 + i * 8).toInt()
            val offsetVal = if (version == 1) {
                readInt32(buf, start + 12 + i * 8).toLong()
            } else {
                readUInt32(buf, start + 12 + i * 8)
            }
            for (k in 0 until count) {
                if (idx < out.size) out[idx++] = offsetVal
            }
        }
        return out
    }

    private fun parseStss(buf: ByteArray, start: Int, end: Int): HashSet<Int>? {
        if (end - start < 8) return null
        val count = readUInt32(buf, start + 4).toInt()
        if (count <= 0 || start + 8 + count * 4 > end) return null
        val set = HashSet<Int>(count)
        for (i in 0 until count) {
            set.add(readUInt32(buf, start + 8 + i * 4).toInt())
        }
        return set
    }

    private data class StscEntry(val firstChunk: Int, val samplesPerChunk: Int)

    private fun parseStsc(buf: ByteArray, start: Int, end: Int): List<StscEntry>? {
        if (end - start < 8) return null
        val count = readUInt32(buf, start + 4).toInt()
        if (count <= 0 || start + 8 + count * 12 > end) return null
        val list = ArrayList<StscEntry>(count)
        for (i in 0 until count) {
            val base = start + 8 + i * 12
            val firstChunk = readUInt32(buf, base).toInt()
            val spc = readUInt32(buf, base + 4).toInt()
            list.add(StscEntry(firstChunk, spc))
        }
        return list
    }

    private fun samplesPerChunkFor(entries: List<StscEntry>, oneBasedChunk: Int): Int {
        var spc = entries.first().samplesPerChunk
        for (entry in entries) {
            if (entry.firstChunk <= oneBasedChunk) {
                spc = entry.samplesPerChunk
            } else {
                break
            }
        }
        return spc
    }

    private fun parseStsz(buf: ByteArray, start: Int, end: Int): IntArray? {
        if (end - start < 12) return null
        val uniformSize = readUInt32(buf, start + 4).toInt()
        val count = readUInt32(buf, start + 8).toInt()
        if (count <= 0 || count > 2_000_000) return null
        if (uniformSize > 0) {
            return IntArray(count) { uniformSize }
        }
        if (start + 12 + count * 4 > end) return null
        return IntArray(count) { i ->
            readUInt32(buf, start + 12 + i * 4).toInt()
        }
    }

    private fun parseStco(buf: ByteArray, start: Int, end: Int): LongArray? {
        if (end - start < 8) return null
        val count = readUInt32(buf, start + 4).toInt()
        if (count <= 0 || start + 8 + count * 4 > end) return null
        return LongArray(count) { i ->
            readUInt32(buf, start + 8 + i * 4)
        }
    }

    private fun parseCo64(buf: ByteArray, start: Int, end: Int): LongArray? {
        if (end - start < 8) return null
        val count = readUInt32(buf, start + 4).toInt()
        if (count <= 0 || start + 8 + count * 8 > end) return null
        return LongArray(count) { i ->
            readUInt64(buf, start + 8 + i * 8)
        }
    }

    private inline fun forEachChildBox(
        buf: ByteArray,
        start: Int,
        end: Int,
        action: (type: String, payloadStart: Int, payloadEnd: Int) -> Unit
    ) {
        var pos = start
        while (pos + 8 <= end) {
            var boxSize = readUInt32(buf, pos)
            val boxType = String(buf, pos + 4, 4, Charsets.ISO_8859_1)
            var headerLen = 8
            if (boxSize == 1L) {
                if (pos + 16 > end) break
                boxSize = readUInt64(buf, pos + 8)
                headerLen = 16
            } else if (boxSize == 0L) {
                boxSize = (end - pos).toLong()
            }
            if (boxSize < headerLen || pos + boxSize > end) break
            val payloadStart = pos + headerLen
            val payloadEnd = pos + boxSize.toInt()
            action(boxType, payloadStart, payloadEnd)
            pos = payloadEnd
        }
    }

    private fun findBoxRange(buf: ByteArray, start: Int, end: Int, targetType: String): Pair<Int, Int>? {
        var found: Pair<Int, Int>? = null
        forEachChildBox(buf, start, end) { type, s, e ->
            if (type == targetType && found == null) {
                found = s to e
            }
        }
        return found
    }

    private fun readLength(buf: ByteArray, offset: Int, lenBytes: Int): Int {
        var value = 0
        for (i in 0 until lenBytes) {
            value = (value shl 8) or (buf[offset + i].toInt() and 0xFF)
        }
        return value
    }

    private fun readUInt16(buf: ByteArray, offset: Int): Int {
        return ((buf[offset].toInt() and 0xFF) shl 8) or (buf[offset + 1].toInt() and 0xFF)
    }

    private fun readInt32(buf: ByteArray, offset: Int): Int {
        return ((buf[offset].toInt() and 0xFF) shl 24) or
            ((buf[offset + 1].toInt() and 0xFF) shl 16) or
            ((buf[offset + 2].toInt() and 0xFF) shl 8) or
            (buf[offset + 3].toInt() and 0xFF)
    }

    private fun readUInt32(buf: ByteArray, offset: Int): Long {
        return readInt32(buf, offset).toLong() and 0xFFFFFFFFL
    }

    private fun readInt64(buf: ByteArray, offset: Int): Long {
        val hi = readUInt32(buf, offset)
        val lo = readUInt32(buf, offset + 4)
        return (hi shl 32) or lo
    }

    private fun readUInt64(buf: ByteArray, offset: Int): Long = readInt64(buf, offset)
}
