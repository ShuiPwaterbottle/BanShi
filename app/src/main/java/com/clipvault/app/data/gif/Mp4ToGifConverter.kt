package com.clipvault.app.data.gif

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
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
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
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
 */
class Mp4ToGifConverter(
    private val context: Context,
    private val client: OkHttpClient = HttpClientProvider.downloadClient
) {
    companion object {
        const val MAX_GIF_DURATION_MS = 20_000L
        const val DEFAULT_REMOTE_VIDEO_GIF_CLIP_MS = 12_000L
    }

    suspend fun inspectLocalVideo(uri: Uri): Result<LocalVideoMetadata> = withContext(Dispatchers.IO) {
        runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
                val rawWidth = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                    ?.toIntOrNull() ?: 0
                val rawHeight = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                    ?.toIntOrNull() ?: 0
                val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                    ?.toIntOrNull() ?: 0

                val (width, height) = if (rotation == 90 || rotation == 270) {
                    rawHeight to rawWidth
                } else {
                    rawWidth to rawHeight
                }

                if (durationMs <= 0L || width <= 0 || height <= 0) {
                    throw IllegalStateException("无法读取该视频文件的有效时长或分辨率")
                }

                LocalVideoMetadata(
                    uri = uri.toString(),
                    displayName = queryDisplayName(uri) ?: "本地视频.mp4",
                    durationMs = durationMs,
                    width = width,
                    height = height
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
            sourceSetter = { retriever -> retriever.setDataSource(context, uri) },
            platform = Platform.LOCAL,
            title = title.removeSuffix(".mp4").removeSuffix(".MP4"),
            author = "本地转换",
            sourceUrl = uri.toString(),
            thumbnailUrl = null,
            options = options,
            emitProgress = { emit(it) }
        )
    }.flowOn(Dispatchers.IO)

    fun downloadAndConvertRemoteToGif(
        videoInfo: VideoInfo,
        variant: VideoVariant,
        options: GifConversionOptions
    ): Flow<GifConversionProgress> = flow {
        emit(GifConversionProgress.Preparing("正在下载视频源文件用于生成 GIF..."))

        val tempFile = File(context.cacheDir, "vidgif_src_${System.currentTimeMillis()}.mp4")
        try {
            downloadToTempFile(variant, tempFile)
            emit(GifConversionProgress.Preparing("源文件已就绪，正在编码 GIF 动图..."))

            convertSourceToGif(
                sourceSetter = { retriever -> retriever.setDataSource(tempFile.absolutePath) },
                platform = videoInfo.platform,
                title = videoInfo.title,
                author = videoInfo.author,
                sourceUrl = videoInfo.sourceUrl,
                thumbnailUrl = videoInfo.thumbnailUrl,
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

    private suspend fun convertSourceToGif(
        sourceSetter: (MediaMetadataRetriever) -> Unit,
        platform: Platform,
        title: String,
        author: String,
        sourceUrl: String,
        thumbnailUrl: String?,
        options: GifConversionOptions,
        emitProgress: suspend (GifConversionProgress) -> Unit
    ) {
        val retriever = MediaMetadataRetriever()
        var target: GifOutputTarget? = null
        try {
            sourceSetter(retriever)

            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?: throw IllegalStateException("无法获取视频时长")
            val rawW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: 480
            val rawH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: 480
            val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull() ?: 0

            val (srcW, srcH) = if (rotation == 90 || rotation == 270) rawH to rawW else rawW to rawH
            val outW = min(srcW, options.targetWidth).coerceAtLeast(160)
            val outH = max(120, ((srcH.toFloat() / srcW.toFloat()) * outW).roundToInt())

            val clampedStart = options.startMs.coerceIn(0L, max(0L, durationMs - 200L))
            val requestedEnd = if (options.endMs <= clampedStart) durationMs else options.endMs
            val clampedEnd = min(durationMs, min(requestedEnd, clampedStart + MAX_GIF_DURATION_MS))
            val clipDurationMs = max(200L, clampedEnd - clampedStart)

            val fps = options.fps.coerceIn(5, 20)
            val frameStepMs = max(50L, 1000L / fps)
            val totalFrames = max(1, (clipDurationMs / frameStepMs).toInt().coerceAtMost(300))

            val fileName = buildSafeGifName(platform, title)
            target = createGifOutputTarget(fileName)

            val countingStream = CountingOutputStream(target.outputStream)
            val encoder = AnimatedGifEncoder(countingStream, outW, outH, loopCount = 0)
            encoder.start()

            val pixels = IntArray(outW * outH)
            var encodedCount = 0

            for (frameIdx in 0 until totalFrames) {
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
                    if (prepared !== rawFrame) {
                        prepared.recycle()
                    }
                    rawFrame.recycle()
                }

                val fraction = (frameIdx + 1).toFloat() / totalFrames.toFloat()
                emitProgress(
                    GifConversionProgress.Converting(
                        currentFrame = frameIdx + 1,
                        totalFrames = totalFrames,
                        progressFraction = fraction.coerceIn(0f, 1f)
                    )
                )
            }

            if (encodedCount == 0) {
                throw IllegalStateException("未能从该视频中提取到有效画面帧")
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
            Platform.LOCAL -> "vidgif"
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
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/VidGif")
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
                "VidGif"
            )
            val targetDir = if (publicPicturesDir.exists() || publicPicturesDir.mkdirs()) {
                publicPicturesDir
            } else {
                File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "VidGif").apply {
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
