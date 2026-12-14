package com.clipvault.app.data.resolver

import com.clipvault.app.data.network.HttpClientProvider
import com.clipvault.app.domain.model.AppSettings
import com.clipvault.app.domain.model.ExtractedLink
import com.clipvault.app.domain.model.VideoInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

interface VideoResolver {
    suspend fun resolve(link: ExtractedLink, settings: AppSettings): Result<VideoInfo>
}

class ResolverException(message: String, cause: Throwable? = null) : Exception(message, cause)

internal suspend fun resolveFinalUrl(
    client: OkHttpClient,
    url: String,
    extraHeaders: Map<String, String> = emptyMap()
): String = withContext(Dispatchers.IO) {
    val requestBuilder = Request.Builder()
        .url(url)
        .header("User-Agent", HttpClientProvider.DESKTOP_USER_AGENT)
        .get()
    extraHeaders.forEach { (k, v) -> requestBuilder.header(k, v) }

    client.newCall(requestBuilder.build()).execute().use { response ->
        response.request.url.toString()
    }
}
