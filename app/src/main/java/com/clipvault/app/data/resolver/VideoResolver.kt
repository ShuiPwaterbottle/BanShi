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

/**
 * Expands short redirect links (e.g. b23.tv, bili2233.cn) by inspecting the HTTP 3xx
 * Location header directly without fetching the final destination HTML page.
 */
internal suspend fun resolveRedirectLocation(
    client: OkHttpClient,
    url: String,
    extraHeaders: Map<String, String> = emptyMap(),
    maxHops: Int = 4
): String = withContext(Dispatchers.IO) {
    val noRedirectClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    var currentUrl = url
    repeat(maxHops) {
        val requestBuilder = Request.Builder()
            .url(currentUrl)
            .header("User-Agent", HttpClientProvider.DESKTOP_USER_AGENT)
            .get()
        extraHeaders.forEach { (k, v) -> requestBuilder.header(k, v) }

        val nextLocation = noRedirectClient.newCall(requestBuilder.build()).execute().use { response ->
            if (response.isRedirect) {
                val loc = response.header("Location")
                if (!loc.isNullOrBlank()) {
                    response.request.url.resolve(loc)?.toString() ?: loc
                } else {
                    null
                }
            } else {
                null
            }
        }

        if (nextLocation.isNullOrBlank() || nextLocation == currentUrl) {
            return@withContext currentUrl
        }
        currentUrl = nextLocation
    }
    currentUrl
}
