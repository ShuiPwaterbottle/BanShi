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
import kotlin.math.max

/**
 * Decodes video frames sequentially using Android's `MediaExtractor` + `MediaCodec`
 * (preferring standard software decoders like `c2.android.avc.decoder` / `OMX.google.h264.decoder`
 * to avoid OEM hardware `MediaMetadataRetriever` quirks on non-16-aligned or `ftypiso5` MP4s).
 */
class MediaCodecFrameDecoder(private val context: Context) {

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
    ): Int {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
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
                else -> return 0
            }

            var videoTrackIndex = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) {
                    videoTrackIndex = i
                    inputFormat = fmt
                    break
                }
            }
            if (videoTrackIndex < 0 || inputFormat == null) return 0

            val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: return 0
            val rotation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                inputFormat.containsKey(MediaFormat.KEY_ROTATION)
            ) {
                inputFormat.getInteger(MediaFormat.KEY_ROTATION)
            } else {
                fallbackRotation
            }

            extractor.selectTrack(videoTrackIndex)

            val startUs = max(0L, startMs) * 1000L
            val endUs = if (endMs > startMs) endMs * 1000L else Long.MAX_VALUE
            val stepUs = max(40L, frameStepMs) * 1000L

            if (startUs > 0L) {
                extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }

            // Configure decoder in flexible YUV420 ByteBuffer/Image mode (no Surface/EGL required)
            inputFormat.setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
            )

            codec = createPreferredDecoder(mime, inputFormat)
            codec.start()

            val bufferInfo = MediaCodec.BufferInfo()
            val argbPixels = IntArray(outWidth * outHeight)
            var currentOutputFormat: MediaFormat = codec.outputFormat
            var inputDone = false
            var outputDone = false
            var encodedCount = 0
            var nextSampleUs = startUs
            var hasEmittedFirst = false
            var emptyOutputSpins = 0

            while (!outputDone && encodedCount < maxFrames) {
                if (!currentCoroutineContext().isActive) {
                    throw CancellationException("MediaCodec decoding cancelled")
                }

                // 1. Feed compressed samples into decoder
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        val sampleSize = if (inBuf != null) extractor.readSampleData(inBuf, 0) else -1
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val sampleTimeUs = extractor.sampleTime
                            codec.queueInputBuffer(inIdx, 0, sampleSize, sampleTimeUs, 0)
                            extractor.advance()
                            // Allow a short margin past endUs for B-frame reordering before signaling EOS
                            if (endUs != Long.MAX_VALUE && sampleTimeUs > endUs + 500_000L) {
                                val eosIdx = codec.dequeueInputBuffer(10_000L)
                                if (eosIdx >= 0) {
                                    codec.queueInputBuffer(eosIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputDone = true
                                }
                            }
                        }
                    }
                }

                // 2. Drain decoded output frames
                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                when {
                    outIdx >= 0 -> {
                        emptyOutputSpins = 0
                        val isEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        val hasData = bufferInfo.size > 0
                        val ptsUs = bufferInfo.presentationTimeUs

                        val shouldSample = hasData && (
                            (!hasEmittedFirst && (startUs == 0L || ptsUs >= startUs)) ||
                                (hasEmittedFirst && ptsUs >= nextSampleUs && ptsUs <= endUs + 20_000L)
                            )

                        if (shouldSample) {
                            val converted = extractArgbFromOutput(
                                codec = codec,
                                outIdx = outIdx,
                                outputFormat = currentOutputFormat,
                                rotation = rotation,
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
                        currentOutputFormat = codec.outputFormat
                    }

                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (inputDone) {
                            emptyOutputSpins++
                            if (emptyOutputSpins > 60) {
                                outputDone = true
                            }
                        }
                    }
                }
            }

            return encodedCount
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
            runCatching { fis?.close() }
        }
    }

    private fun createPreferredDecoder(mime: String, format: MediaFormat): MediaCodec {
        val codecList = MediaCodecList(MediaCodecList.ALL_CODECS)
        val candidates = codecList.codecInfos
            .filter { !it.isEncoder && it.supportedTypes.any { t -> t.equals(mime, ignoreCase = true) } }
            .sortedByDescending { info ->
                val name = info.name.lowercase()
                when {
                    name.startsWith("c2.android.") -> 100
                    name.startsWith("omx.google.") -> 90
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info.isSoftwareOnly -> 80
                    else -> 10
                }
            }

        var lastError: Exception? = null
        for (info in candidates) {
            var attempt: MediaCodec? = null
            try {
                attempt = MediaCodec.createByCodecName(info.name)
                attempt.configure(format, null, null, 0)
                return attempt
            } catch (e: Exception) {
                runCatching { attempt?.release() }
                lastError = e
            }
        }

        // Last resort: default platform decoder without forcing color format
        format.setInteger(
            MediaFormat.KEY_COLOR_FORMAT,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
        )
        return try {
            MediaCodec.createDecoderByType(mime).apply {
                configure(format, null, null, 0)
            }
        } catch (e: Exception) {
            throw (lastError ?: e)
        }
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

    private fun MediaFormat.getIntegerOrDefault(key: String, default: Int): Int {
        return if (containsKey(key)) {
            runCatching { getInteger(key) }.getOrDefault(default)
        } else {
            default
        }
    }
}
