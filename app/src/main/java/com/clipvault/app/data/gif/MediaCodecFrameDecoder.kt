package com.clipvault.app.data.gif

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.max

/**
 * Multi-engine `MediaCodec` video frame decoder designed for universal Android compatibility
 * (including Twitter `ftypiso5` non-16-aligned 270x270 H.264 GIFs with B-frames and edit lists).
 *
 * Decoding cascade (stops as soon as an engine produces valid frames):
 * 1. `MediaExtractor` + `MediaCodec` -> offscreen `EGL14`/`GLES20` `SurfaceTexture` (`glReadPixels`)
 * 2. `MediaExtractor` + `MediaCodec` -> software YUV420 `Image`/`ByteBuffer`
 * 3. Pure-Kotlin `Mp4SampleDemuxer` + `MediaCodec` -> offscreen `EGL14`/`GLES20` `SurfaceTexture`
 * 4. Pure-Kotlin `Mp4SampleDemuxer` + `MediaCodec` -> software YUV420 `Image`/`ByteBuffer`
 */
class MediaCodecFrameDecoder(private val context: Context) {

    data class DecodeOutcome(
        val encodedCount: Int,
        val diagnostics: List<String>
    )

    private data class SamplePacket(
        val size: Int,
        val ptsUs: Long,
        val flags: Int
    )

    private interface SampleSource : AutoCloseable {
        val label: String
        val mime: String
        val rotation: Int
        fun createMediaFormat(): MediaFormat
        fun resetToStart(startUs: Long)
        fun readNextSample(target: ByteBuffer): SamplePacket?
    }

    suspend fun decodeFrames(
        localFile: File?,
        contentUri: Uri?,
        startMs: Long,
        endMs: Long,
        frameStepMs: Long,
        maxFrames: Int,
        outWidth: Int,
        outHeight: Int,
        fallbackRotation: Int,
        onFrame: suspend (argbPixels: IntArray, frameIndex: Int) -> Unit
    ): DecodeOutcome {
        val startUs = max(0L, startMs) * 1000L
        val endUs = if (endMs > startMs) endMs * 1000L else Long.MAX_VALUE
        val stepUs = max(40L, frameStepMs) * 1000L
        val diagnostics = mutableListOf<String>()

        // Source 1: Android MediaExtractor
        val extractorSource = tryOpenMediaExtractorSource(localFile, contentUri, fallbackRotation, diagnostics)
        if (extractorSource != null) {
            try {
                val surfaceCount = decodeWithSurfaceMode(
                    source = extractorSource,
                    startUs = startUs,
                    endUs = endUs,
                    stepUs = stepUs,
                    maxFrames = maxFrames,
                    outWidth = outWidth,
                    outHeight = outHeight,
                    diagnostics = diagnostics,
                    onFrame = onFrame
                )
                if (surfaceCount > 0) return DecodeOutcome(surfaceCount, diagnostics)

                val byteBufCount = decodeWithByteBufferMode(
                    source = extractorSource,
                    startUs = startUs,
                    endUs = endUs,
                    stepUs = stepUs,
                    maxFrames = maxFrames,
                    outWidth = outWidth,
                    outHeight = outHeight,
                    diagnostics = diagnostics,
                    onFrame = onFrame
                )
                if (byteBufCount > 0) return DecodeOutcome(byteBufCount, diagnostics)
            } finally {
                runCatching { extractorSource.close() }
            }
        }

        // Source 2: Pure-Kotlin MP4 Demuxer (bypasses Android Stagefright MPEG4Extractor completely)
        if (localFile != null) {
            val mp4Source = tryOpenPureMp4Source(localFile, fallbackRotation, diagnostics)
            if (mp4Source != null) {
                try {
                    val surfaceCount = decodeWithSurfaceMode(
                        source = mp4Source,
                        startUs = startUs,
                        endUs = endUs,
                        stepUs = stepUs,
                        maxFrames = maxFrames,
                        outWidth = outWidth,
                        outHeight = outHeight,
                        diagnostics = diagnostics,
                        onFrame = onFrame
                    )
                    if (surfaceCount > 0) return DecodeOutcome(surfaceCount, diagnostics)

                    val byteBufCount = decodeWithByteBufferMode(
                        source = mp4Source,
                        startUs = startUs,
                        endUs = endUs,
                        stepUs = stepUs,
                        maxFrames = maxFrames,
                        outWidth = outWidth,
                        outHeight = outHeight,
                        diagnostics = diagnostics,
                        onFrame = onFrame
                    )
                    if (byteBufCount > 0) return DecodeOutcome(byteBufCount, diagnostics)
                } finally {
                    runCatching { mp4Source.close() }
                }
            }
        }

        return DecodeOutcome(0, diagnostics)
    }

    private suspend fun decodeWithSurfaceMode(
        source: SampleSource,
        startUs: Long,
        endUs: Long,
        stepUs: Long,
        maxFrames: Int,
        outWidth: Int,
        outHeight: Int,
        diagnostics: MutableList<String>,
        onFrame: suspend (argbPixels: IntArray, frameIndex: Int) -> Unit
    ): Int {
        val candidates = findCandidateDecoders(source.mime, softwareOnlyPreference = true).take(6)
        val codecNames: List<String?> = candidates.map { it.name }.ifEmpty { listOf(null) }

        for (codecName in codecNames) {
            if (!currentCoroutineContext().isActive) {
                throw CancellationException("MediaCodec Surface decoding cancelled")
            }

            var renderer: EglSurfaceFrameRenderer? = null
            var codec: MediaCodec? = null
            var encodedCount = 0
            var samplesFed = 0
            var outputsSeen = 0

            try {
                source.resetToStart(startUs)
                val format = source.createMediaFormat()
                renderer = EglSurfaceFrameRenderer(outWidth, outHeight, source.rotation)
                codec = if (codecName != null) {
                    MediaCodec.createByCodecName(codecName)
                } else {
                    MediaCodec.createDecoderByType(source.mime)
                }
                codec.configure(format, renderer.surface, null, 0)
                codec.start()

                val bufferInfo = MediaCodec.BufferInfo()
                val argbPixels = IntArray(outWidth * outHeight)
                var inputDone = false
                var endOfRangeQueued = false
                var outputDone = false
                var nextSampleUs = startUs
                var hasEmittedFirst = false
                var emptyOutputSpins = 0
                var noProgressSpins = 0

                while (!outputDone && encodedCount < maxFrames) {
                    if (!currentCoroutineContext().isActive) {
                        throw CancellationException("MediaCodec Surface decoding cancelled")
                    }

                    var progressed = false

                    // 1. Feed compressed samples
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(10_000L)
                        if (inIdx >= 0) {
                            progressed = true
                            val inBuf = codec.getInputBuffer(inIdx)
                            if (endOfRangeQueued || inBuf == null) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                inBuf.clear()
                                val packet = source.readNextSample(inBuf)
                                if (packet == null) {
                                    codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputDone = true
                                } else {
                                    codec.queueInputBuffer(inIdx, 0, packet.size, packet.ptsUs, packet.flags)
                                    samplesFed++
                                    if (endUs != Long.MAX_VALUE && packet.ptsUs > endUs + 500_000L) {
                                        endOfRangeQueued = true
                                    }
                                }
                            }
                        }
                    }

                    // 2. Drain decoded output frames to SurfaceTexture
                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                    when {
                        outIdx >= 0 -> {
                            progressed = true
                            emptyOutputSpins = 0
                            outputsSeen++
                            val isEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            val hasFrame = bufferInfo.size > 0 || !isEos
                            val ptsUs = bufferInfo.presentationTimeUs

                            val shouldSample = hasFrame && (
                                (!hasEmittedFirst && (startUs == 0L || ptsUs >= startUs)) ||
                                    (hasEmittedFirst && ptsUs >= nextSampleUs && ptsUs <= endUs + 20_000L)
                                )

                            if (shouldSample) {
                                codec.releaseOutputBuffer(outIdx, true)
                                val captured = renderer.awaitAndReadFrame(argbPixels)
                                if (captured) {
                                    hasEmittedFirst = true
                                    nextSampleUs = ptsUs + stepUs
                                    encodedCount++
                                    onFrame(argbPixels, encodedCount)
                                }
                            } else {
                                codec.releaseOutputBuffer(outIdx, false)
                            }

                            if (isEos || (hasEmittedFirst && ptsUs > endUs)) {
                                outputDone = true
                            }
                        }

                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            progressed = true
                        }

                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (inputDone) {
                                emptyOutputSpins++
                                if (emptyOutputSpins > 200) {
                                    outputDone = true
                                }
                            }
                        }
                    }

                    if (progressed) {
                        noProgressSpins = 0
                    } else {
                        noProgressSpins++
                        if (noProgressSpins > 400) {
                            outputDone = true
                        }
                    }
                }

                if (encodedCount > 0) {
                    return encodedCount
                }
                diagnostics += "${source.label}/GL/${codecName ?: "default"}:0f(in=$samplesFed,out=$outputsSeen)"
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (encodedCount > 0) return encodedCount
                diagnostics += "${source.label}/GL/${codecName ?: "default"}:${formatError(e)}"
                // If EGL setup itself failed (renderer == null), skip remaining Surface attempts
                if (renderer == null) break
            } finally {
                runCatching { codec?.stop() }
                runCatching { codec?.release() }
                runCatching { renderer?.release() }
            }
        }
        return 0
    }

    private suspend fun decodeWithByteBufferMode(
        source: SampleSource,
        startUs: Long,
        endUs: Long,
        stepUs: Long,
        maxFrames: Int,
        outWidth: Int,
        outHeight: Int,
        diagnostics: MutableList<String>,
        onFrame: suspend (argbPixels: IntArray, frameIndex: Int) -> Unit
    ): Int {
        val candidates = findCandidateDecoders(source.mime, softwareOnlyPreference = true)
            .filter { info ->
                isSoftwareCodec(info) || supportsYuv420ByteBuffer(info, source.mime)
            }
            .take(4)

        val attemptSpecs: List<Pair<String?, Boolean>> = buildList {
            for (info in candidates) {
                if (supportsFlexibleYuv(info, source.mime)) {
                    add(info.name to true)
                }
                add(info.name to false)
            }
            if (isEmpty()) {
                add(null to true)
                add(null to false)
            }
        }.distinct()

        for ((codecName, forceFlexibleYuv) in attemptSpecs) {
            if (!currentCoroutineContext().isActive) {
                throw CancellationException("MediaCodec ByteBuffer decoding cancelled")
            }

            var codec: MediaCodec? = null
            var encodedCount = 0
            var samplesFed = 0
            var outputsSeen = 0

            try {
                source.resetToStart(startUs)
                val format = source.createMediaFormat()
                if (forceFlexibleYuv) {
                    format.setInteger(
                        MediaFormat.KEY_COLOR_FORMAT,
                        MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
                    )
                }

                codec = if (codecName != null) {
                    MediaCodec.createByCodecName(codecName)
                } else {
                    MediaCodec.createDecoderByType(source.mime)
                }
                codec.configure(format, null, null, 0)
                codec.start()

                val bufferInfo = MediaCodec.BufferInfo()
                val argbPixels = IntArray(outWidth * outHeight)
                // Do NOT call codec.outputFormat before INFO_OUTPUT_FORMAT_CHANGED;
                // some Android OEM implementations throw IllegalStateException(null).
                var currentOutputFormat: MediaFormat = format
                var inputDone = false
                var endOfRangeQueued = false
                var outputDone = false
                var nextSampleUs = startUs
                var hasEmittedFirst = false
                var emptyOutputSpins = 0
                var noProgressSpins = 0

                while (!outputDone && encodedCount < maxFrames) {
                    if (!currentCoroutineContext().isActive) {
                        throw CancellationException("MediaCodec ByteBuffer decoding cancelled")
                    }

                    var progressed = false

                    // 1. Feed compressed samples
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(10_000L)
                        if (inIdx >= 0) {
                            progressed = true
                            val inBuf = codec.getInputBuffer(inIdx)
                            if (endOfRangeQueued || inBuf == null) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                inBuf.clear()
                                val packet = source.readNextSample(inBuf)
                                if (packet == null) {
                                    codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputDone = true
                                } else {
                                    codec.queueInputBuffer(inIdx, 0, packet.size, packet.ptsUs, packet.flags)
                                    samplesFed++
                                    if (endUs != Long.MAX_VALUE && packet.ptsUs > endUs + 500_000L) {
                                        endOfRangeQueued = true
                                    }
                                }
                            }
                        }
                    }

                    // 2. Drain decoded output frames
                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                    when {
                        outIdx >= 0 -> {
                            progressed = true
                            emptyOutputSpins = 0
                            outputsSeen++
                            val isEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            val hasData = bufferInfo.size > 0 || !isEos
                            val ptsUs = bufferInfo.presentationTimeUs

                            val shouldSample = hasData && (
                                (!hasEmittedFirst && (startUs == 0L || ptsUs >= startUs)) ||
                                    (hasEmittedFirst && ptsUs >= nextSampleUs && ptsUs <= endUs + 20_000L)
                                )

                            if (shouldSample) {
                                val frameFormat = runCatching { codec.getOutputFormat(outIdx) }.getOrNull()
                                    ?: currentOutputFormat
                                val converted = extractArgbFromOutput(
                                    codec = codec,
                                    outIdx = outIdx,
                                    outputFormat = frameFormat,
                                    rotation = source.rotation,
                                    outWidth = outWidth,
                                    outHeight = outHeight,
                                    outArgb = argbPixels
                                )
                                if (converted) {
                                    hasEmittedFirst = true
                                    nextSampleUs = ptsUs + stepUs
                                    encodedCount++
                                    onFrame(argbPixels, encodedCount)
                                }
                            }

                            codec.releaseOutputBuffer(outIdx, false)

                            if (isEos || (hasEmittedFirst && ptsUs > endUs)) {
                                outputDone = true
                            }
                        }

                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            progressed = true
                            runCatching { codec.outputFormat }.getOrNull()?.let {
                                currentOutputFormat = it
                            }
                        }

                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (inputDone) {
                                emptyOutputSpins++
                                if (emptyOutputSpins > 200) {
                                    outputDone = true
                                }
                            }
                        }
                    }

                    if (progressed) {
                        noProgressSpins = 0
                    } else {
                        noProgressSpins++
                        if (noProgressSpins > 400) {
                            outputDone = true
                        }
                    }
                }

                if (encodedCount > 0) {
                    return encodedCount
                }
                diagnostics += "${source.label}/YUV/${codecName ?: "default"}:0f(in=$samplesFed,out=$outputsSeen)"
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (encodedCount > 0) return encodedCount
                diagnostics += "${source.label}/YUV/${codecName ?: "default"}:${formatError(e)}"
            } finally {
                runCatching { codec?.stop() }
                runCatching { codec?.release() }
            }
        }
        return 0
    }

    private fun tryOpenMediaExtractorSource(
        localFile: File?,
        contentUri: Uri?,
        fallbackRotation: Int,
        diagnostics: MutableList<String>
    ): SampleSource? {
        val extractor = MediaExtractor()
        var fis: FileInputStream? = null
        try {
            when {
                localFile != null -> {
                    fis = FileInputStream(localFile)
                    extractor.setDataSource(fis.fd)
                }
                contentUri != null -> {
                    extractor.setDataSource(context, contentUri, null)
                }
                else -> {
                    extractor.release()
                    return null
                }
            }

            var videoTrackIndex = -1
            var trackMime = ""
            var trackRotation = fallbackRotation
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) {
                    videoTrackIndex = i
                    trackMime = mime
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                        fmt.containsKey(MediaFormat.KEY_ROTATION)
                    ) {
                        trackRotation = fmt.getInteger(MediaFormat.KEY_ROTATION)
                    }
                    break
                }
            }

            if (videoTrackIndex < 0 || trackMime.isBlank()) {
                diagnostics += "Extractor:noVideoTrack(tracks=${extractor.trackCount})"
                runCatching { extractor.release() }
                runCatching { fis?.close() }
                return null
            }

            extractor.selectTrack(videoTrackIndex)
            return MediaExtractorSource(
                extractor = extractor,
                fis = fis,
                trackIndex = videoTrackIndex,
                mime = trackMime,
                rotation = trackRotation
            )
        } catch (e: Exception) {
            diagnostics += "Extractor:${formatError(e)}"
            runCatching { extractor.release() }
            runCatching { fis?.close() }
            return null
        }
    }

    private fun tryOpenPureMp4Source(
        localFile: File,
        fallbackRotation: Int,
        diagnostics: MutableList<String>
    ): SampleSource? {
        return try {
            val track = Mp4SampleDemuxer.parseVideoTrack(localFile)
            if (track == null || track.samples.isEmpty()) {
                diagnostics += "Mp4Demuxer:noSamples"
                return null
            }
            val raf = RandomAccessFile(localFile, "r")
            PureMp4DemuxerSource(
                raf = raf,
                track = track,
                fallbackRotation = fallbackRotation
            )
        } catch (e: Exception) {
            diagnostics += "Mp4Demuxer:${formatError(e)}"
            null
        }
    }

    private class MediaExtractorSource(
        private val extractor: MediaExtractor,
        private val fis: FileInputStream?,
        private val trackIndex: Int,
        override val mime: String,
        override val rotation: Int
    ) : SampleSource {
        override val label: String = "Ext"
        private var hasAdvanced = false

        override fun createMediaFormat(): MediaFormat {
            return extractor.getTrackFormat(trackIndex)
        }

        override fun resetToStart(startUs: Long) {
            if (startUs > 0L || hasAdvanced) {
                extractor.seekTo(max(0L, startUs), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }
        }

        override fun readNextSample(target: ByteBuffer): SamplePacket? {
            val sampleSize = extractor.readSampleData(target, 0)
            if (sampleSize < 0) return null
            val ptsUs = extractor.sampleTime.coerceAtLeast(0L)
            val sync = (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0
            val flags = if (sync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
            extractor.advance()
            hasAdvanced = true
            return SamplePacket(sampleSize, ptsUs, flags)
        }

        override fun close() {
            runCatching { extractor.release() }
            runCatching { fis?.close() }
        }
    }

    private class PureMp4DemuxerSource(
        private val raf: RandomAccessFile,
        private val track: Mp4SampleDemuxer.VideoTrack,
        fallbackRotation: Int
    ) : SampleSource {
        override val label: String = "Mp4"
        override val mime: String = track.mime
        override val rotation: Int = if (track.rotation != 0) track.rotation else fallbackRotation

        private var cursor = 0
        private var startIndex = 0

        override fun createMediaFormat(): MediaFormat {
            val w = track.width.coerceAtLeast(16)
            val h = track.height.coerceAtLeast(16)
            return MediaFormat.createVideoFormat(track.mime, w, h).apply {
                setByteBuffer("csd-0", ByteBuffer.wrap(track.csd0.copyOf()))
                track.csd1?.let { pps ->
                    setByteBuffer("csd-1", ByteBuffer.wrap(pps.copyOf()))
                }
                setInteger(
                    MediaFormat.KEY_MAX_INPUT_SIZE,
                    max(track.maxSampleSize * 2 + 8192, 131_072)
                )
                if (track.durationMs > 0L) {
                    setLong(MediaFormat.KEY_DURATION, track.durationMs * 1000L)
                }
            }
        }

        override fun resetToStart(startUs: Long) {
            if (startUs <= 0L) {
                cursor = 0
                startIndex = 0
                return
            }
            var targetIdx = track.samples.indexOfFirst { it.ptsUs >= startUs }
            if (targetIdx < 0) targetIdx = 0
            var keyIdx = targetIdx
            while (keyIdx > 0 && !track.samples[keyIdx].isKeyFrame) {
                keyIdx--
            }
            cursor = keyIdx
            startIndex = keyIdx
        }

        override fun readNextSample(target: ByteBuffer): SamplePacket? {
            while (cursor < track.samples.size) {
                val idx = cursor++
                val sample = track.samples[idx]
                val annexB = Mp4SampleDemuxer.readSampleAnnexB(
                    raf = raf,
                    track = track,
                    sampleIndex = idx,
                    prependCsdIfMissing = (idx == startIndex || sample.isKeyFrame)
                ) ?: continue
                if (annexB.size > target.remaining()) {
                    continue
                }
                target.put(annexB)
                val flags = if (sample.isKeyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                return SamplePacket(annexB.size, sample.ptsUs, flags)
            }
            return null
        }

        override fun close() {
            runCatching { raf.close() }
        }
    }

    private fun findCandidateDecoders(mime: String, softwareOnlyPreference: Boolean): List<MediaCodecInfo> {
        val codecList = MediaCodecList(MediaCodecList.ALL_CODECS)
        return codecList.codecInfos
            .filter { info ->
                !info.isEncoder &&
                    info.supportedTypes.any { t -> t.equals(mime, ignoreCase = true) }
            }
            .sortedByDescending { info ->
                val name = info.name.lowercase()
                val swBonus = if (softwareOnlyPreference) 100 else 0
                when {
                    name.startsWith("c2.android.") -> swBonus + 50
                    name.startsWith("omx.google.") -> swBonus + 40
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info.isSoftwareOnly -> swBonus + 30
                    name.contains(".secure") -> -100
                    else -> 20
                }
            }
            .filterNot { it.name.lowercase().contains(".secure") }
    }

    private fun isSoftwareCodec(info: MediaCodecInfo): Boolean {
        val name = info.name.lowercase()
        if (name.startsWith("c2.android.") || name.startsWith("omx.google.")) return true
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info.isSoftwareOnly
    }

    private fun supportsFlexibleYuv(info: MediaCodecInfo, mime: String): Boolean {
        return runCatching {
            val caps = info.getCapabilitiesForType(mime)
            caps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        }.getOrDefault(false)
    }

    private fun supportsYuv420ByteBuffer(info: MediaCodecInfo, mime: String): Boolean {
        return runCatching {
            val caps = info.getCapabilitiesForType(mime)
            caps.colorFormats.any { cf ->
                cf == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible ||
                    cf == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar ||
                    cf == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
            }
        }.getOrDefault(false)
    }

    private fun extractArgbFromOutput(
        codec: MediaCodec,
        outIdx: Int,
        outputFormat: MediaFormat,
        rotation: Int,
        outWidth: Int,
        outHeight: Int,
        outArgb: IntArray
    ): Boolean {
        // Primary: Android standard Image API (YUV_420_888 with exact plane strides & cropRect)
        val image = runCatching { codec.getOutputImage(outIdx) }.getOrNull()
        if (image != null) {
            try {
                if (image.planes.size >= 3) {
                    val crop = image.cropRect
                    val cropLeft = crop.left.coerceAtLeast(0)
                    val cropTop = crop.top.coerceAtLeast(0)
                    val cropW = crop.width().takeIf { it > 0 } ?: image.width
                    val cropH = crop.height().takeIf { it > 0 } ?: image.height

                    val yPlane = image.planes[0]
                    val uPlane = image.planes[1]
                    val vPlane = image.planes[2]

                    YuvToArgbConverter.convertYuv420PlanesToArgb(
                        yBuf = yPlane.buffer,
                        uBuf = uPlane.buffer,
                        vBuf = vPlane.buffer,
                        yRowStride = yPlane.rowStride,
                        yPixelStride = yPlane.pixelStride,
                        uRowStride = uPlane.rowStride,
                        uPixelStride = uPlane.pixelStride,
                        vRowStride = vPlane.rowStride,
                        vPixelStride = vPlane.pixelStride,
                        cropLeft = cropLeft,
                        cropTop = cropTop,
                        cropWidth = cropW,
                        cropHeight = cropH,
                        rotationDegrees = rotation,
                        outWidth = outWidth,
                        outHeight = outHeight,
                        outArgb = outArgb
                    )
                    return true
                }
            } finally {
                runCatching { image.close() }
            }
        }

        // Fallback: raw ByteBuffer YUV420 planar/semi-planar
        val buf = runCatching { codec.getOutputBuffer(outIdx) }.getOrNull() ?: return false
        if (buf.limit() <= 0) return false
        val width = outputFormat.getIntegerOrDefault(MediaFormat.KEY_WIDTH, outWidth)
        val height = outputFormat.getIntegerOrDefault(MediaFormat.KEY_HEIGHT, outHeight)
        val stride = outputFormat.getIntegerOrDefault(MediaFormat.KEY_STRIDE, width).coerceAtLeast(width)
        val sliceHeight = outputFormat.getIntegerOrDefault(MediaFormat.KEY_SLICE_HEIGHT, height).coerceAtLeast(height)
        val colorFormat = outputFormat.getIntegerOrDefault(
            MediaFormat.KEY_COLOR_FORMAT,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
        )
        val semiPlanar = colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar ||
            colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420PackedSemiPlanar

        val cropLeft = outputFormat.getIntegerOrDefault("crop-left", 0)
        val cropTop = outputFormat.getIntegerOrDefault("crop-top", 0)
        val cropRight = outputFormat.getIntegerOrDefault("crop-right", width - 1)
        val cropBottom = outputFormat.getIntegerOrDefault("crop-bottom", height - 1)
        val cropW = (cropRight - cropLeft + 1).coerceIn(1, width)
        val cropH = (cropBottom - cropTop + 1).coerceIn(1, height)

        YuvToArgbConverter.convertRawYuv420BufferToArgb(
            buf = buf,
            stride = stride,
            sliceHeight = sliceHeight,
            semiPlanar = semiPlanar,
            cropLeft = cropLeft,
            cropTop = cropTop,
            cropWidth = cropW,
            cropHeight = cropH,
            rotationDegrees = rotation,
            outWidth = outWidth,
            outHeight = outHeight,
            outArgb = outArgb
        )
        return true
    }

    private fun formatError(e: Throwable): String {
        val name = e::class.java.simpleName.ifBlank { "Error" }
        val msg = e.message?.trim()?.take(48)
        return if (msg.isNullOrBlank()) name else "$name($msg)"
    }

    private fun MediaFormat.getIntegerOrDefault(key: String, default: Int): Int {
        return if (containsKey(key)) {
            runCatching { getInteger(key) }.getOrDefault(default)
        } else {
            default
        }
    }
}
