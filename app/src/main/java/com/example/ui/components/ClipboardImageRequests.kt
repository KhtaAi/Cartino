package com.example.ui.components

import android.content.Context
import coil.request.CachePolicy
import coil.request.ImageRequest

/**
 * Helper to build an [ImageRequest] for clipboard media with both disk and memory caches strictly disabled.
 *
 * This ensures decrypted image bytes (especially for sensitive clipboard items)
 * do not persist in Coil's in-memory bitmap pool/cache after being displayed, dismissed, or deleted.
 */
object ClipboardImageRequests {
    fun buildSecureImageRequest(
        context: Context,
        data: Any?,
        crossfade: Boolean = false,
        configure: (ImageRequest.Builder.() -> Unit)? = null
    ): ImageRequest {
        val builder = ImageRequest.Builder(context)
            .data(data)
            .diskCachePolicy(CachePolicy.DISABLED)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .crossfade(crossfade)
        configure?.invoke(builder)
        // Enforce strict cache disabling regardless of custom configure actions
        builder.diskCachePolicy(CachePolicy.DISABLED)
        builder.memoryCachePolicy(CachePolicy.DISABLED)
        return builder.build()
    }
}

/**
 * Top-level convenience function delegating to [ClipboardImageRequests.buildSecureImageRequest].
 */
fun buildClipboardImageRequest(
    context: Context,
    data: Any?,
    crossfade: Boolean = false,
    configure: (ImageRequest.Builder.() -> Unit)? = null
): ImageRequest = ClipboardImageRequests.buildSecureImageRequest(
    context = context,
    data = data,
    crossfade = crossfade,
    configure = configure
)
