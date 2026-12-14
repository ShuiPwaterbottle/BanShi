package com.clipvault.app.data.download

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.clipvault.app.data.network.HttpClientProvider
import com.clipvault.app.domain.model.DownloadRecord
import com.clipvault.app.domain.model.VideoInfo
import com.clipvault.app.domain.model.VideoVariant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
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

/**
 * Streams video bytes directly into Android's public Movies/ClipVault directory
 * via MediaStore (API 29+) or external Movies folder + FileProvider (API 26-28).
 * Supports custom per-platform headers (e.g., Bilibili Referer) and backup CDN failover.
 */
class VideoDownloader(
    private val context: Context,
    private val client: OkHttpClient = HttpClientProvider.downloadClient
) {

    fun download(videoInfo: VideoInfo, variant: VideoVariant): Flow<DownloadProgress> = flow {
        emit(DownloadProgress.Downloading(bytesRead = 0L, totalBytes = variant.fileSizeBytes ?: -1L, progressFraction = null))

        val candidateUrls = buildList {
            add(variant.downloadUrl)
            addAll(variant.backupUrls)
        }.distinct()

        var activeResponse: Response? = null
        var lastError: Exception? = null

        for (url in candidateUrls) {
            try {
                val requestBuilder = Request.Builder()
                    .url(url)
                    .header("User-Agent", HttpClientProvider.DESKTOP_USER_AGENT)
                    .get()
                variant.requestHeaders.forEach { (k, v) -> requestBuilder.header(k, v) }

                val response = client.newCall(requestBuilder.build()).execute()
                if (response.isSuccessful && response.body != null) {
                    activeResponse = response
                    break
                } else {
                    val code = response.code
                    response.close()
                    lastError = IllegalStateException("视频服务器返回 HTTP $code")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                lastError = e
            }
        }

        val response = activeResponse
        if (response == null) {
            emit(DownloadProgress.Failed(lastError?.message ?: "无法连接到视频下载服务器"))
            return@flow
        }

        val fileName = buildSafeFileName(videoInfo)
        val body = response.body
        if (body == null) {
            response.close()
            emit(DownloadProgress.Failed("服务器返回空视频流"))
            return@flow
        }

        val totalBytes = body.contentLength().takeIf { it > 0L } ?: (variant.fileSizeBytes ?: -1L)
        var target: OutputTarget? = null

        try {
            target = createOutputTarget(fileName, variant.mimeType)
            var bytesRead = 0L
            var lastEmitTime = 0L
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)

            response.use {
                body.byteStream().use { input ->
                    target.outputStream.use { output ->
                        while (true) {
                            if (!currentCoroutineContext().isActive) {
                                throw CancellationException("User cancelled download")
                            }
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            bytesRead += read

                            val now = System.currentTimeMillis()
                            if (now - lastEmitTime >= 120L || bytesRead == totalBytes) {
                                lastEmitTime = now
                                val fraction = if (totalBytes > 0L) {
                                    (bytesRead.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                                } else {
                                    null
                                }
                                emit(DownloadProgress.Downloading(bytesRead, totalBytes, fraction))
                            }
                        }
                        output.flush()
                    }
                }
            }

            val savedUri = target.commit()
            val record = DownloadRecord(
                id = UUID.randomUUID().toString(),
                platform = videoInfo.platform,
                title = videoInfo.title,
                author = videoInfo.author,
                sourceUrl = videoInfo.sourceUrl,
                thumbnailUrl = videoInfo.thumbnailUrl,
                qualityLabel = variant.label,
                fileName = fileName,
                contentUri = savedUri.toString(),
                fileSizeBytes = bytesRead,
                downloadedAtMillis = System.currentTimeMillis()
            )
            emit(DownloadProgress.Completed(record))
        } catch (ce: CancellationException) {
            target?.abort()
            emit(DownloadProgress.Cancelled)
            throw ce
        } catch (e: Exception) {
            target?.abort()
            emit(DownloadProgress.Failed(e.message ?: "视频写入本地失败"))
        }
    }.flowOn(Dispatchers.IO)

    private fun buildSafeFileName(videoInfo: VideoInfo): String {
        val prefix = videoInfo.platform.shortLabel.lowercase(Locale.ROOT)
            .replace("b站", "bilibili")
        val sanitizedTitle = videoInfo.title
            .replace(Regex("""[\\/:*?"<>|\r\n\t]+"""), "_")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(42)
            .ifBlank { "video" }
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        return "${prefix}_${sanitizedTitle}_$timestamp.mp4"
    }

    private sealed interface OutputTarget {
        val outputStream: OutputStream
        fun commit(): Uri
        fun abort()
    }

    private fun createOutputTarget(fileName: String, mimeType: String): OutputTarget {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Video.Media.MIME_TYPE, mimeType)
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/ClipVault")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("无法在系统相册中创建视频文件")
            val stream = resolver.openOutputStream(uri)
                ?: run {
                    resolver.delete(uri, null, null)
                    throw IllegalStateException("无法打开相册输出流")
                }

            object : OutputTarget {
                override val outputStream: OutputStream = stream
                override fun commit(): Uri {
                    val doneValues = ContentValues().apply {
                        put(MediaStore.Video.Media.IS_PENDING, 0)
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
            val publicMoviesDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                "ClipVault"
            )
            val targetDir = if (publicMoviesDir.exists() || publicMoviesDir.mkdirs()) {
                publicMoviesDir
            } else {
                File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "ClipVault").apply {
                    mkdirs()
                }
            }

            val outFile = File(targetDir, fileName)
            val stream = FileOutputStream(outFile)

            object : OutputTarget {
                override val outputStream: OutputStream = stream
                override fun commit(): Uri {
                    MediaScannerConnection.scanFile(
                        context,
                        arrayOf(outFile.absolutePath),
                        arrayOf(mimeType),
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
