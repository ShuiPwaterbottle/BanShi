package com.clipvault.app.data.gif

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import com.clipvault.app.data.network.HttpClientProvider
import com.clipvault.app.domain.model.DownloadRecord
import com.clipvault.app.domain.model.Platform
import com.clipvault.app.domain.model.VideoInfo
import com.clipvault.app.domain.model.VideoVariant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Converts either a local MP4 video Uri or a remote resolved VideoInfo/VideoVariant
 * into a looping animated GIF (.gif) saved directly to Android's Pictures/VidGif gallery.
 *
 * Uses `MediaExtractor` + software `MediaCodec` (`MediaCodecFrameDecoder`) as the primary
 * frame extraction engine for broad device/container compatibility and speed, falling back
 * to `MediaMetadataRetriever` if needed.
 */
class Mp4ToGifConverter(
    private val context: Context,
    private val client: OkHttpClient = HttpClientProvider.downloadClient
) {
    companion object {
        const val MAX_GIF_DURATION_MS = 20_000L
        const val DEFAULT_REMOTE_VIDEO_GIF_CLIP_MS = 12_000L
    }

    private val codecDecoder = MediaCodecFrameDecoder(context)

    private data class ProbedVideoInfo(
        val durationMs: Long,
        val width: Int,
        val height: Int,
        val rotation: Int,
        val frameCount: Int?
    )

    suspend fun inspectLocalVideo(uri: Uri): Result<LocalVideoMetadata> = withContext(Dispatchers.IO) {
        runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                runCatching { retriever.setDataSource(context, uri) }
                val probed = probeVideoInfo(
                    retriever = retriever,
                    localFile = null,
                    contentUri = uri,
                    hintWidth = null,
                    hintHeight = null,
                    hintDurationSec = null
                )

                if (probed.durationMs <= 0L || probed.width <= 0 || probed.height <= 0) {
                    throw IllegalStateException("无法读取该视频文件的有效时长或分辨率")
                }

                LocalVideoMetadata(
                    uri = uri.toString(),
                    displayName = queryDisplayName(uri) ?: "本地视频.mp4",
                    durationMs = probed.durationMs,
                    width = probed.width,
                    height = probed.height
                )
            } finally {
                runCatching { retriever.release() }
            }
        }
    }

    fun convertLocalVideo(
        uri: Uri,
        title: String,
        options: GifConversionOptions
    ): Flow<GifConversionProgress> = flow {
        emit(GifConversionProgress.Preparing("正在读取本地视频帧信息..."))
        convertSourceToGif(
            localFile = null,
            contentUri = uri,
            platform = Platform.LOCAL,
            title = title.removeSuffix(".mp4").removeSuffix(".MP4"),
            author = "本地转换",
            sourceUrl = uri.toString(),
            thumbnailUrl = null,
            hintWidth = null,
            hintHeight = null,
            hintDurationSec = null,
            options = options,
            emitProgress = { emit(it) }
        )
    }.flowOn(Dispatchers.IO)

    fun downloadAndConvertRemoteToGif(
        videoInfo: VideoInfo,
        variant: VideoVariant,
        options: GifConversionOptions,
        cloudGifEndpoint: String? = null
    ): Flow<GifConversionProgress> = flow {
        if (!cloudGifEndpoint.isNullOrBlank()) {
            emit(GifConversionProgress.Preparing("正在通过云端 FFmpeg 生成高画质 GIF..."))
            val cloudRecord = try {
                downloadCloudGif(
                    cloudGifEndpoint = cloudGifEndpoint,
                    videoInfo = videoInfo,
                    variant = variant,
                    options = options
                )
            } catch (ce: CancellationException) {
                emit(GifConversionProgress.Cancelled)
                throw ce
            } catch (_: Exception) {
                null
            }
            if (cloudRecord != null) {
                emit(GifConversionProgress.Completed(cloudRecord))
                return@flow
            }
            emit(GifConversionProgress.Preparing("云端转 GIF 暂不可用，自动切换本机转码..."))
        } else {
            emit(GifConversionProgress.Preparing("正在下载视频源文件用于生成 GIF..."))
        }

        val tempFile = File(context.cacheDir, "vidgif_src_${System.currentTimeMillis()}.mp4")
        try {
            downloadToTempFile(variant, tempFile)
            // Twitter/X GIF MP4s are non-fragmented moov+mdat containers stamped with ftypiso5,
            // which breaks some Android OEM extractors. Normalizing iso5 -> isom in-place
            // keeps exact file size & chunk offsets while maximizing compatibility.
            Mp4BoxParser.normalizeIso5BrandInPlace(tempFile)
            emit(GifConversionProgress.Preparing("源文件已就绪，正在解码并编码 GIF 动图..."))

            convertSourceToGif(
                localFile = tempFile,
                contentUri = null,
                platform = videoInfo.platform,
                title = videoInfo.title,
                author = videoInfo.author,
                sourceUrl = videoInfo.sourceUrl,
                thumbnailUrl = videoInfo.thumbnailUrl,
                hintWidth = variant.width,
                hintHeight = variant.height,
                hintDurationSec = videoInfo.durationSeconds,
                options = options,
                emitProgress = { emit(it) }
            )
        } catch (ce: CancellationException) {
            emit(GifConversionProgress.Cancelled)
            throw ce
        } catch (e: Exception) {
            emit(GifConversionProgress.Failed(e.message ?: "远程视频转换 GIF 失败"))
        } finally {
            runCatching { if (tempFile.exists()) tempFile.delete() }
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun downloadCloudGif(
        cloudGifEndpoint: String,
        videoInfo: VideoInfo,
        variant: VideoVariant,
        options: GifConversionOptions
    ): DownloadRecord {
        val fileName = buildSafeGifName(videoInfo.platform, videoInfo.title)
        val startSec = (options.startMs / 1000.0).coerceAtLeast(0.0)
        val durationSec = ((options.endMs - options.startMs) / 1000.0).coerceIn(0.5, 20.0)
        val payload = buildJsonObject {
            put("url", JsonPrimitive(variant.downloadUrl))
            put("headers", buildJsonObject {
                variant.requestHeaders.forEach { (k, v) -> put(k, JsonPrimitive(v)) }
            })
            put("startSec", JsonPrimitive(startSec))
            put("durationSec", JsonPrimitive(durationSec))
            put("fps", JsonPrimitive(options.fps.coerceIn(5, 20)))
            put("width", JsonPrimitive(options.targetWidth.coerceIn(160, 720)))
            put("filename", JsonPrimitive(fileName))
        }.toString()

        val request = Request.Builder()
            .url(cloudGifEndpoint)
            .header("Accept", "image/gif, application/octet-stream")
            .header("Content-Type", "application/json")
            .header("User-Agent", HttpClientProvider.DEFAULT_USER_AGENT)
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        var target: GifOutputTarget? = null
        try {
            client.newCall(request).execute().use { response ->
                val body = response.body
                if (!response.isSuccessful || body == null) {
                    throw IllegalStateException("云端 GIF 接口返回 HTTP ${response.code}")
                }
                val contentType = response.header("Content-Type").orEmpty()
                if (!contentType.contains("gif", ignoreCase = true) &&
                    !contentType.contains("octet-stream", ignoreCase = true)
                ) {
                    throw IllegalStateException("云端返回非 GIF 内容 ($contentType)")
                }

                target = createGifOutputTarget(fileName)
                val counting = CountingOutputStream(target!!.outputStream)
                val headerBuf = ByteArray(6)
                var headerRead = 0
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)

                body.byteStream().use { input ->
                    while (headerRead < 6) {
                        if (!currentCoroutineContext().isActive) {
                            throw CancellationException("Cloud GIF cancelled")
                        }
                        val n = input.read(headerBuf, headerRead, 6 - headerRead)
                        if (n == -1) break
                        headerRead += n
                    }
                    if (headerRead < 6) {
                        throw IllegalStateException("云端 GIF 数据头不完整")
                    }
                    val magic = String(headerBuf, 0, 6, Charsets.US_ASCII)
                    if (magic != "GIF89a" && magic != "GIF87a") {
                        throw IllegalStateException("云端返回数据不是有效 GIF")
                    }

                    counting.use { out ->
                        out.write(headerBuf, 0, 6)
                        while (true) {
                            if (!currentCoroutineContext().isActive) {
                                throw CancellationException("Cloud GIF cancelled")
                            }
                            val read = input.read(buffer)
                            if (read == -1) break
                            out.write(buffer, 0, read)
                        }
                        out.flush()
                    }
                }

                if (counting.bytesWritten < 64L) {
                    throw IllegalStateException("云端返回的 GIF 文件为空")
                }

                val savedUri = target!!.commit()
                return DownloadRecord(
                    id = UUID.randomUUID().toString(),
                    platform = videoInfo.platform,
                    title = videoInfo.title,
                    author = videoInfo.author,
                    sourceUrl = videoInfo.sourceUrl,
                    thumbnailUrl = videoInfo.thumbnailUrl,
                    qualityLabel = "云端高画质 GIF (${options.fps}fps)",
                    fileName = fileName,
                    contentUri = savedUri.toString(),
                    fileSizeBytes = counting.bytesWritten,
                    downloadedAtMillis = System.currentTimeMillis(),
                    mimeType = "image/gif"
                )
            }
        } catch (ce: CancellationException) {
            target?.abort()
            throw ce
        } catch (e: Exception) {
            target?.abort()
            throw e
        }
    }

    private suspend fun convertSourceToGif(
        localFile: File?,
        contentUri: Uri?,
        platform: Platform,
        title: String,
        author: String,
        sourceUrl: String,
        thumbnailUrl: String?,
        hintWidth: Int?,
        hintHeight: Int?,
        hintDurationSec: Int?,
        options: GifConversionOptions,
        emitProgress: suspend (GifConversionProgress) -> Unit
    ) {
        val retriever = MediaMetadataRetriever()
        var target: GifOutputTarget? = null
        try {
            val retrieverReady = runCatching {
                when {
                    localFile != null -> {
                        FileInputStream(localFile).use { fis ->
                            retriever.setDataSource(fis.fd)
                        }
                    }
                    contentUri != null -> {
                        retriever.setDataSource(context, contentUri)
                    }
                    else -> throw IllegalStateException("缺少视频输入源")
                }
            }.isSuccess

            val probed = probeVideoInfo(
                retriever = if (retrieverReady) retriever else null,
                localFile = localFile,
                contentUri = contentUri,
                hintWidth = hintWidth,
                hintHeight = hintHeight,
                hintDurationSec = hintDurationSec
            )

            val outW = min(probed.width, options.targetWidth).coerceAtLeast(160)
            val outH = max(120, ((probed.height.toFloat() / probed.width.toFloat()) * outW).roundToInt())

            val durationMs = probed.durationMs
            val fps = options.fps.coerceIn(5, 20)
            val frameStepMs = max(50L, 1000L / fps)

            val clampedStart = if (durationMs > 0L) {
                options.startMs.coerceIn(0L, max(0L, durationMs - 200L))
            } else {
                max(0L, options.startMs)
            }
            val clampedEnd = if (durationMs > 0L) {
                val requestedEnd = if (options.endMs <= clampedStart) durationMs else options.endMs
                min(durationMs, min(requestedEnd, clampedStart + MAX_GIF_DURATION_MS))
            } else {
                clampedStart + MAX_GIF_DURATION_MS
            }
            val estimatedTotalFrames = max(1, ((clampedEnd - clampedStart) / frameStepMs).toInt().coerceAtMost(300))

            val fileName = buildSafeGifName(platform, title)
            target = createGifOutputTarget(fileName)

            val countingStream = CountingOutputStream(target.outputStream)
            val encoder = AnimatedGifEncoder(countingStream, outW, outH, loopCount = 0)
            encoder.start()

            var encodedCount = 0
            var codecError: Throwable? = null
            val decodeDiagnostics = mutableListOf<String>()

            // Primary Engine: Multi-stage MediaCodec (EGL SurfaceTexture + Software YUV + Pure-Kotlin MP4 Demuxer)
            val codecResult = runCatching {
                codecDecoder.decodeFrames(
                    localFile = localFile,
                    contentUri = contentUri,
                    startMs = clampedStart,
                    endMs = clampedEnd,
                    frameStepMs = frameStepMs,
                    maxFrames = 300,
                    outWidth = outW,
                    outHeight = outH,
                    fallbackRotation = probed.rotation
                ) { argbPixels, frameIndex ->
                    encoder.addFrame(argbPixels, frameStepMs.toInt())
                    val denom = max(estimatedTotalFrames, frameIndex)
                    emitProgress(
                        GifConversionProgress.Converting(
                            currentFrame = frameIndex,
                            totalFrames = denom,
                            progressFraction = (frameIndex.toFloat() / denom.toFloat()).coerceIn(0f, 1f)
                        )
                    )
                }
            }

            codecResult.fold(
                onSuccess = { outcome ->
                    encodedCount = outcome.encodedCount
                    decodeDiagnostics += outcome.diagnostics
                },
                onFailure = { err ->
                    if (err is CancellationException) throw err
                    codecError = err
                }
            )

            // If a local contentUri failed to decode directly (e.g. ftypiso5 local MP4),
            // copy to a temporary file, normalize ftyp, and retry with full MediaCodec + Pure MP4 Demuxer.
            if (encodedCount == 0 && localFile == null && contentUri != null) {
                val localTemp = copyContentUriToTempFile(contentUri)
                if (localTemp != null) {
                    try {
                        Mp4BoxParser.normalizeIso5BrandInPlace(localTemp)
                        val retryResult = runCatching {
                            codecDecoder.decodeFrames(
                                localFile = localTemp,
                                contentUri = null,
                                startMs = clampedStart,
                                endMs = clampedEnd,
                                frameStepMs = frameStepMs,
                                maxFrames = 300,
                                outWidth = outW,
                                outHeight = outH,
                                fallbackRotation = probed.rotation
                            ) { argbPixels, frameIndex ->
                                encoder.addFrame(argbPixels, frameStepMs.toInt())
                                val denom = max(estimatedTotalFrames, frameIndex)
                                emitProgress(
                                    GifConversionProgress.Converting(
                                        currentFrame = frameIndex,
                                        totalFrames = denom,
                                        progressFraction = (frameIndex.toFloat() / denom.toFloat()).coerceIn(0f, 1f)
                                    )
                                )
                            }
                        }
                        retryResult.fold(
                            onSuccess = { outcome ->
                                encodedCount = outcome.encodedCount
                                decodeDiagnostics += outcome.diagnostics
                            },
                            onFailure = { err ->
                                if (err is CancellationException) throw err
                                if (codecError == null) codecError = err
                            }
                        )
                    } finally {
                        runCatching { if (localTemp.exists()) localTemp.delete() }
                    }
                }
            }

            // Fallback Engine: MediaMetadataRetriever timestamp/index extraction
            if (encodedCount == 0 && retrieverReady) {
                val pixels = IntArray(outW * outH)
                if (durationMs > 0L) {
                    for (frameIdx in 0 until estimatedTotalFrames) {
                        if (!currentCoroutineContext().isActive) {
                            throw CancellationException("GIF conversion cancelled")
                        }
                        val timeUs = (clampedStart + frameIdx * frameStepMs) * 1000L
                        val rawFrame = extractScaledFrame(retriever, timeUs, outW, outH)
                        if (rawFrame != null) {
                            val prepared = ensureExactSizeArgb(rawFrame, outW, outH)
                            prepared.getPixels(pixels, 0, outW, 0, 0, outW, outH)
                            encoder.addFrame(pixels, frameStepMs.toInt())
                            encodedCount++
                            if (prepared !== rawFrame) prepared.recycle()
                            rawFrame.recycle()
                        }
                        emitProgress(
                            GifConversionProgress.Converting(
                                currentFrame = frameIdx + 1,
                                totalFrames = estimatedTotalFrames,
                                progressFraction = ((frameIdx + 1).toFloat() / estimatedTotalFrames.toFloat()).coerceIn(0f, 1f)
                            )
                        )
                    }
                }

                if (encodedCount == 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val totalIndexFrames = (probed.frameCount ?: 90).coerceIn(1, 240)
                    val stride = max(1, totalIndexFrames / 120)
                    val expectedSteps = max(1, (totalIndexFrames + stride - 1) / stride)
                    var stepNum = 0
                    var idx = 0
                    while (idx < totalIndexFrames) {
                        if (!currentCoroutineContext().isActive) {
                            throw CancellationException("GIF conversion cancelled")
                        }
                        val rawFrame = runCatching { retriever.getFrameAtIndex(idx) }.getOrNull() ?: break
                        val prepared = ensureExactSizeArgb(rawFrame, outW, outH)
                        prepared.getPixels(pixels, 0, outW, 0, 0, outW, outH)
                        encoder.addFrame(pixels, frameStepMs.toInt())
                        encodedCount++
                        if (prepared !== rawFrame) prepared.recycle()
                        rawFrame.recycle()

                        stepNum++
                        emitProgress(
                            GifConversionProgress.Converting(
                                currentFrame = stepNum,
                                totalFrames = expectedSteps,
                                progressFraction = (stepNum.toFloat() / expectedSteps.toFloat()).coerceIn(0f, 1f)
                            )
                        )
                        idx += stride
                    }
                }
            }

            if (encodedCount == 0) {
                val diagParts = buildList {
                    codecError?.let { err ->
                        val cls = err::class.java.simpleName.ifBlank { "Error" }
                        val msg = err.message?.trim()
                        add(if (msg.isNullOrBlank()) cls else "$cls: $msg")
                    }
                    if (decodeDiagnostics.isNotEmpty()) {
                        add(decodeDiagnostics.take(3).joinToString("; "))
                    }
                }
                val detail = diagParts.joinToString(" | ").take(160).let {
                    if (it.isNotBlank()) "（$it）" else ""
                }
                throw IllegalStateException("未能从该视频中解码出有效画面帧$detail")
            }

            encoder.finish()
            countingStream.close()

            val savedUri = target.commit()
            val record = DownloadRecord(
                id = UUID.randomUUID().toString(),
                platform = platform,
                title = title,
                author = author,
                sourceUrl = sourceUrl,
                thumbnailUrl = thumbnailUrl,
                qualityLabel = "GIF ${outW}p · ${fps}fps",
                fileName = fileName,
                contentUri = savedUri.toString(),
                fileSizeBytes = countingStream.bytesWritten,
                downloadedAtMillis = System.currentTimeMillis(),
                mimeType = "image/gif"
            )
            emitProgress(GifConversionProgress.Completed(record))
        } catch (ce: CancellationException) {
            target?.abort()
            emitProgress(GifConversionProgress.Cancelled)
            throw ce
        } catch (e: Exception) {
            target?.abort()
            emitProgress(GifConversionProgress.Failed(e.message ?: "GIF 编码失败"))
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun probeVideoInfo(
        retriever: MediaMetadataRetriever?,
        localFile: File?,
        contentUri: Uri?,
        hintWidth: Int?,
        hintHeight: Int?,
        hintDurationSec: Int?
    ): ProbedVideoInfo {
        var durationMs = retriever?.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toLongOrNull()?.takeIf { it > 0L } ?: 0L
        var rawW = retriever?.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            ?.toIntOrNull()?.takeIf { it > 0 } ?: 0
        var rawH = retriever?.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            ?.toIntOrNull()?.takeIf { it > 0 } ?: 0
        var rotation = retriever?.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
            ?.toIntOrNull() ?: 0
        val frameCount = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            retriever?.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
                ?.toIntOrNull()?.takeIf { it > 0 }
        } else {
            null
        }

        // Tier 2: MediaExtractor fallback
        if (durationMs <= 0L || rawW <= 0 || rawH <= 0) {
            val extractor = MediaExtractor()
            try {
                when {
                    localFile != null -> FileInputStream(localFile).use { extractor.setDataSource(it.fd) }
                    contentUri != null -> extractor.setDataSource(context, contentUri, null)
                }
                for (i in 0 until extractor.trackCount) {
                    val fmt = extractor.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (mime.startsWith("video/")) {
                        if (durationMs <= 0L && fmt.containsKey(MediaFormat.KEY_DURATION)) {
                            val durUs = fmt.getLong(MediaFormat.KEY_DURATION)
                            if (durUs > 0L) durationMs = durUs / 1000L
                        }
                        if (rawW <= 0 && fmt.containsKey(MediaFormat.KEY_WIDTH)) {
                            rawW = fmt.getInteger(MediaFormat.KEY_WIDTH)
                        }
                        if (rawH <= 0 && fmt.containsKey(MediaFormat.KEY_HEIGHT)) {
                            rawH = fmt.getInteger(MediaFormat.KEY_HEIGHT)
                        }
                        if (rotation == 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                            fmt.containsKey(MediaFormat.KEY_ROTATION)
                        ) {
                            rotation = fmt.getInteger(MediaFormat.KEY_ROTATION)
                        }
                        break
                    }
                }
            } catch (_: Exception) {
                // Fall through to Tier 3
            } finally {
                runCatching { extractor.release() }
            }
        }

        // Tier 3: Pure-Kotlin MP4 box & track metadata parser
        if (localFile != null && (durationMs <= 0L || rawW <= 0 || rawH <= 0)) {
            val demuxed = Mp4SampleDemuxer.parseVideoTrack(localFile)
            if (demuxed != null) {
                if (durationMs <= 0L && demuxed.durationMs > 0L) durationMs = demuxed.durationMs
                if (rawW <= 0 && demuxed.width > 0) rawW = demuxed.width
                if (rawH <= 0 && demuxed.height > 0) rawH = demuxed.height
                if (rotation == 0 && demuxed.rotation != 0) rotation = demuxed.rotation
            }
        }
        if (durationMs <= 0L) {
            durationMs = when {
                localFile != null -> Mp4BoxParser.readDurationMs(localFile) ?: 0L
                contentUri != null -> readDurationFromContentUri(contentUri) ?: 0L
                else -> 0L
            }
        }

        if (durationMs <= 0L && hintDurationSec != null && hintDurationSec > 0) {
            durationMs = hintDurationSec * 1000L
        }
        if (durationMs <= 0L && frameCount != null && frameCount > 0) {
            durationMs = (frameCount * 40L).coerceIn(500L, MAX_GIF_DURATION_MS)
        }

        val (srcW, srcH) = if (rotation == 90 || rotation == 270) rawH to rawW else rawW to rawH
        val finalW = srcW.takeIf { it > 0 } ?: hintWidth?.takeIf { it > 0 } ?: 480
        val finalH = srcH.takeIf { it > 0 } ?: hintHeight?.takeIf { it > 0 } ?: 480

        return ProbedVideoInfo(
            durationMs = durationMs,
            width = finalW,
            height = finalH,
            rotation = rotation,
            frameCount = frameCount
        )
    }

    private fun readDurationFromContentUri(uri: Uri): Long? {
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val buf = ByteArray(256 * 1024)
                var total = 0
                while (total < buf.size) {
                    val read = input.read(buf, total, buf.size - total)
                    if (read == -1) break
                    total += read
                }
                if (total >= 16) Mp4BoxParser.readDurationMs(buf.copyOf(total)) else null
            }
        }.getOrNull()
    }

    private fun copyContentUriToTempFile(uri: Uri): File? {
        val maxCopyBytes = 80L * 1024L * 1024L
        return runCatching {
            val temp = File(context.cacheDir, "vidgif_local_${System.currentTimeMillis()}.mp4")
            var copied = 0L
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(temp).use { output ->
                    val buf = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buf)
                        if (read == -1) break
                        copied += read
                        if (copied > maxCopyBytes) {
                            output.close()
                            temp.delete()
                            return@runCatching null
                        }
                        output.write(buf, 0, read)
                    }
                    output.flush()
                }
            } ?: return@runCatching null
            if (temp.exists() && temp.length() >= 32L) temp else {
                temp.delete()
                null
            }
        }.getOrNull()
    }

    private fun extractScaledFrame(
        retriever: MediaMetadataRetriever,
        timeUs: Long,
        outW: Int,
        outH: Int
    ): Bitmap? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            retriever.getScaledFrameAtTime(
                timeUs,
                MediaMetadataRetriever.OPTION_CLOSEST,
                outW,
                outH
            ) ?: retriever.getScaledFrameAtTime(
                timeUs,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                outW,
                outH
            )
        } else {
            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                ?: retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        }
    }

    private fun ensureExactSizeArgb(source: Bitmap, outW: Int, outH: Int): Bitmap {
        val scaled = if (source.width != outW || source.height != outH) {
            Bitmap.createScaledBitmap(source, outW, outH, true)
        } else {
            source
        }
        return if (scaled.config != Bitmap.Config.ARGB_8888) {
            val copy = scaled.copy(Bitmap.Config.ARGB_8888, false)
            if (scaled !== source) scaled.recycle()
            copy
        } else {
            scaled
        }
    }

    private suspend fun downloadToTempFile(variant: VideoVariant, outFile: File) {
        val candidateUrls = buildList {
            add(variant.downloadUrl)
            addAll(variant.backupUrls)
        }.distinct()

        var activeResponse: Response? = null
        var lastError: Exception? = null

        for (url in candidateUrls) {
            try {
                val reqBuilder = Request.Builder()
                    .url(url)
                    .header("User-Agent", HttpClientProvider.DESKTOP_USER_AGENT)
                    .get()
                variant.requestHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }
                val resp = client.newCall(reqBuilder.build()).execute()
                if (resp.isSuccessful && resp.body != null) {
                    val ct = resp.header("Content-Type").orEmpty()
                    if (ct.contains("text/html", ignoreCase = true)) {
                        resp.close()
                        lastError = IllegalStateException("源视频地址返回了网页而非视频（可能是网络/代理拦截）")
                        continue
                    }
                    activeResponse = resp
                    break
                } else {
                    val code = resp.code
                    resp.close()
                    lastError = IllegalStateException("源视频服务器返回 HTTP $code")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                lastError = e
            }
        }

        val response = activeResponse ?: throw (lastError ?: IllegalStateException("无法下载源视频"))
        val contentType = response.header("Content-Type").orEmpty()
        response.use {
            val body = it.body ?: throw IllegalStateException("服务器返回空视频流")
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            body.byteStream().use { input ->
                FileOutputStream(outFile).use { output ->
                    while (true) {
                        if (!currentCoroutineContext().isActive) {
                            throw CancellationException("Download cancelled")
                        }
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            }
        }

        if (!outFile.exists() || outFile.length() < 256L) {
            throw IllegalStateException("下载到的视频文件过小或为空（${outFile.length()} B, $contentType），请检查网络连接或代理")
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
    }

    private fun buildSafeGifName(platform: Platform, title: String): String {
        val prefix = when (platform) {
            Platform.X -> "x_gif"
            Platform.INSTAGRAM -> "ig_gif"
            Platform.BILIBILI -> "bili_gif"
            Platform.LOCAL -> "banshi"
        }
        val sanitizedTitle = title
            .replace(Regex("""[\\/:*?"<>|\r\n\t]+"""), "_")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(36)
            .ifBlank { "animation" }
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        return "${prefix}_${sanitizedTitle}_$timestamp.gif"
    }

    private class CountingOutputStream(private val delegate: OutputStream) : OutputStream() {
        var bytesWritten: Long = 0L
            private set

        override fun write(b: Int) {
            delegate.write(b)
            bytesWritten++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            delegate.write(b, off, len)
            bytesWritten += len
        }

        override fun flush() = delegate.flush()
        override fun close() = delegate.close()
    }

    private interface GifOutputTarget {
        val outputStream: OutputStream
        fun commit(): Uri
        fun abort()
    }

    private fun createGifOutputTarget(fileName: String): GifOutputTarget {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/gif")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/BanShi")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("无法在系统相册中创建 GIF 文件")
            val stream = resolver.openOutputStream(uri)
                ?: run {
                    resolver.delete(uri, null, null)
                    throw IllegalStateException("无法打开 GIF 输出流")
                }

            object : GifOutputTarget {
                override val outputStream: OutputStream = stream
                override fun commit(): Uri {
                    val doneValues = ContentValues().apply {
                        put(MediaStore.Images.Media.IS_PENDING, 0)
                    }
                    resolver.update(uri, doneValues, null, null)
                    return uri
                }

                override fun abort() {
                    runCatching { stream.close() }
                    runCatching { resolver.delete(uri, null, null) }
                }
            }
        } else {
            @Suppress("DEPRECATION")
            val publicPicturesDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                "BanShi"
            )
            val targetDir = if (publicPicturesDir.exists() || publicPicturesDir.mkdirs()) {
                publicPicturesDir
            } else {
                File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "BanShi").apply {
                    mkdirs()
                }
            }
            val outFile = File(targetDir, fileName)
            val stream = FileOutputStream(outFile)

            object : GifOutputTarget {
                override val outputStream: OutputStream = stream
                override fun commit(): Uri {
                    MediaScannerConnection.scanFile(
                        context,
                        arrayOf(outFile.absolutePath),
                        arrayOf("image/gif"),
                        null
                    )
                    return FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        outFile
                    )
                }

                override fun abort() {
                    runCatching { stream.close() }
                    runCatching { if (outFile.exists()) outFile.delete() }
                }
            }
        }
    }
}
