package com.clipvault.app.data.resolver

import com.clipvault.app.domain.model.AppSettings
import com.clipvault.app.domain.model.ExtractedLink
import com.clipvault.app.domain.model.Platform
import com.clipvault.app.domain.model.VideoInfo

/**
 * Routes each link to its platform resolver, with optional fallback or priority
 * to a user-configured self-hosted resolver API.
 */
class CompositeVideoResolver(
    private val xResolver: VideoResolver,
    private val instagramResolver: VideoResolver,
    private val bilibiliResolver: VideoResolver,
    private val customApiResolver: CustomApiResolver
) : VideoResolver {

    override suspend fun resolve(link: ExtractedLink, settings: AppSettings): Result<VideoInfo> {
        val builtIn = when (link.platform) {
            Platform.X -> xResolver
            Platform.INSTAGRAM -> instagramResolver
            Platform.BILIBILI -> bilibiliResolver
            Platform.LOCAL -> return Result.failure(ResolverException("本地文件请直接在「MP4 转 GIF」页处理"))
        }

        val hasCustomEndpoint = settings.customResolverUrl.isNotBlank()
        val useCustomFirst = hasCustomEndpoint &&
            (settings.preferCustomResolver || link.platform == Platform.INSTAGRAM)

        return if (useCustomFirst) {
            val customResult = customApiResolver.resolve(link, settings)
            if (customResult.isSuccess) customResult else builtIn.resolve(link, settings)
        } else {
            val primaryResult = builtIn.resolve(link, settings)
            if (primaryResult.isSuccess || !hasCustomEndpoint) {
                primaryResult
            } else {
                val fallbackResult = customApiResolver.resolve(link, settings)
                if (fallbackResult.isSuccess) fallbackResult else primaryResult
            }
        }
    }
}
