package com.example.shizuku

import android.content.ClipData
import android.content.ClipDescription
import android.net.Uri
import android.os.Build
import android.webkit.MimeTypeMap
import com.example.util.ClipboardMediaTooLargeException
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * Pure policy helpers for extracting plain text or image metadata from clipboard items,
 * computing bounded stream SHA-256 hashes, and deciding whether consecutive clipboard
 * emissions should be deduplicated before crossing IPC boundaries.
 *
 * Never logs clipboard content.
 */
object ClipboardMonitorPolicy {

    private const val STREAM_BUFFER_BYTES = 64 * 1024

    /**
     * Normalizes a candidate CharSequence into plain non-blank text, returning null for
     * null, empty, or whitespace-only inputs.
     */
    fun normalizePlainText(text: CharSequence?): String? {
        if (text == null) return null
        val plain = text.toString()
        return if (plain.isBlank()) null else plain
    }

    /**
     * Extracts plain text from the primary item of a [ClipData].
     * Non-text clips (e.g., URIs or Intents without text) and blank clips return null.
     */
    fun extractPlainText(clipData: ClipData?): String? {
        if (clipData == null || clipData.itemCount <= 0) return null
        val item = clipData.getItemAt(0) ?: return null
        return normalizePlainText(item.text)
    }

    /**
     * Returns true when [candidateText] is non-blank plain text and differs from
     * [lastEmittedText] (consecutive identical suppression).
     */
    fun shouldEmit(candidateText: String?, lastEmittedText: String?): Boolean {
        val normalized = normalizePlainText(candidateText) ?: return false
        return normalized != lastEmittedText
    }

    /**
     * Infers the MIME type from [ClipData.getDescription] or the primary item's [Uri] extension.
     * Prefers an explicit `image/<subtype>` type if multiple MIME types are advertised.
     */
    fun extractMimeType(clipData: ClipData?): String? {
        if (clipData == null || clipData.itemCount <= 0) return null
        val uriMime = inferMimeTypeFromUri(clipData.getItemAt(0)?.uri)
        val descMime = extractMimeTypeFromDescription(clipData)
        if (isConcreteImageMime(descMime)) {
            return descMime
        }
        if (uriMime != null && isSupportedImageMime(uriMime)) {
            return uriMime.lowercase()
        }
        return descMime ?: uriMime?.lowercase()
    }

    /**
     * Extracts the best MIME type from [ClipData.getDescription] alone:
     * concrete `image/<subtype>` first, then `image/<wildcard>`, then any non-blank MIME type.
     */
    fun extractMimeTypeFromDescription(clipData: ClipData?): String? {
        val description = clipData?.description ?: return null
        val count = description.mimeTypeCount
        var wildcardImage: String? = null
        var firstNonBlank: String? = null
        for (i in 0 until count) {
            val candidate = description.getMimeType(i)?.trim()?.takeIf { it.isNotBlank() }?.lowercase()
                ?: continue
            if (isConcreteImageMime(candidate)) {
                return candidate
            }
            if (candidate == "image/*" && wildcardImage == null) {
                wildcardImage = candidate
            }
            if (firstNonBlank == null) {
                firstNonBlank = candidate
            }
        }
        return wildcardImage ?: firstNonBlank
    }

    /**
     * Resolved MIME type paired with the source that supplied it:
     * `"description"`, `"resolver"`, `"extension"`, `"fallback"`, or `"none"`.
     */
    data class MimeResolution(
        val mimeType: String?,
        val source: String
    )

    const val MIME_SOURCE_DESCRIPTION = "description"
    const val MIME_SOURCE_RESOLVER = "resolver"
    const val MIME_SOURCE_EXTENSION = "extension"
    const val MIME_SOURCE_FALLBACK = "fallback"
    const val MIME_SOURCE_NONE = "none"

    /**
     * Selects the index of the best candidate image item inside a (possibly multi-item) clip.
     *
     * Rules:
     * 1. Returns the first index whose [clipDescription] MIME type starts with `image/`.
     *    When [hasUriAt] is provided, prefers an `image/` MIME index that actually holds a URI.
     * 2. If no `image/` MIME matched a URI item and [hasUriAt] is provided, returns the first
     *    index in `0 until itemCount` with a non-null URI so the caller can resolve MIME via
     *    resolver, URI extension, or wildcard fallback.
     * 3. Returns `-1` when no image candidate exists.
     */
    fun chooseImageItemIndex(
        clipDescription: ClipDescription?,
        itemCount: Int,
        hasUriAt: ((Int) -> Boolean)? = null
    ): Int {
        if (itemCount <= 0) return -1
        var foundAnyImageMime = false
        if (clipDescription != null) {
            val mimeCount = clipDescription.mimeTypeCount
            for (i in 0 until mimeCount) {
                val mime = clipDescription.getMimeType(i)
                if (isSupportedImageMime(mime)) {
                    foundAnyImageMime = true
                    if (hasUriAt != null) {
                        if (i < itemCount && hasUriAt(i)) {
                            return i
                        }
                    } else if (i < itemCount) {
                        return i
                    }
                }
            }
        }
        if (hasUriAt != null) {
            for (i in 0 until itemCount) {
                if (hasUriAt(i)) {
                    return i
                }
            }
        } else if (foundAnyImageMime) {
            return 0
        }
        return -1
    }

    /**
     * Convenience overload that inspects [clipData] items for non-null URIs.
     */
    fun chooseImageItemIndex(clipData: ClipData?): Int {
        if (clipData == null || clipData.itemCount <= 0) return -1
        return chooseImageItemIndex(
            clipDescription = clipData.description,
            itemCount = clipData.itemCount,
            hasUriAt = { index -> clipData.getItemAt(index)?.uri != null }
        )
    }

    /**
     * Resolves MIME type and its source using the reliability fallback chain for [itemIndex]:
     * 1. Concrete `image/<subtype>` from [ClipData.getDescription] (`description`).
     * 2. If missing, non-image, or wildcard, query shell [resolverGetType] for item URI (`resolver`).
     * 3. Fall back to URI extension (`extension`) or wildcard image fallback (`fallback`).
     */
    fun resolveImageOrClipMimeTypeWithSource(
        clipData: ClipData?,
        itemIndex: Int = chooseImageItemIndex(clipData).takeIf { it >= 0 } ?: 0,
        resolverGetType: (Uri) -> String?
    ): MimeResolution {
        if (clipData == null || clipData.itemCount <= 0) {
            return MimeResolution(null, MIME_SOURCE_NONE)
        }
        val descMime = extractMimeTypeFromDescription(clipData)
        if (isConcreteImageMime(descMime)) {
            return MimeResolution(descMime, MIME_SOURCE_DESCRIPTION)
        }
        val safeIndex = itemIndex.coerceIn(0, clipData.itemCount - 1)
        val uri = clipData.getItemAt(safeIndex)?.uri
            ?: return if (descMime != null) {
                MimeResolution(descMime, MIME_SOURCE_DESCRIPTION)
            } else {
                MimeResolution(null, MIME_SOURCE_NONE)
            }
        val resolverMime = runCatching { resolverGetType(uri) }
            .getOrNull()
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?.lowercase()
        if (isConcreteImageMime(resolverMime)) {
            return MimeResolution(resolverMime, MIME_SOURCE_RESOLVER)
        }
        val uriExtMime = inferMimeTypeFromUri(uri)?.lowercase()
        if (isConcreteImageMime(uriExtMime)) {
            return MimeResolution(uriExtMime, MIME_SOURCE_EXTENSION)
        }
        if (isSupportedImageMime(descMime)) {
            return MimeResolution(descMime, MIME_SOURCE_FALLBACK)
        }
        if (isSupportedImageMime(resolverMime)) {
            return MimeResolution(resolverMime, MIME_SOURCE_RESOLVER)
        }
        return when {
            descMime != null -> MimeResolution(descMime, MIME_SOURCE_DESCRIPTION)
            resolverMime != null -> MimeResolution(resolverMime, MIME_SOURCE_RESOLVER)
            uriExtMime != null -> MimeResolution(uriExtMime, MIME_SOURCE_EXTENSION)
            else -> MimeResolution(null, MIME_SOURCE_NONE)
        }
    }

    /**
     * Resolves MIME type using the reliability fallback chain:
     * 1. Concrete `image/<subtype>` from [ClipData.getDescription].
     * 2. If missing, non-image, or `image/<wildcard>`, query shell [resolverGetType] for [Uri].
     * 3. Fall back to [Uri] extension or wildcard `image/<wildcard>` if any source indicated `image/`.
     */
    fun resolveImageOrClipMimeType(
        clipData: ClipData?,
        resolverGetType: (Uri) -> String?
    ): String? {
        return resolveImageOrClipMimeTypeWithSource(
            clipData = clipData,
            itemIndex = chooseImageItemIndex(clipData).takeIf { it >= 0 } ?: 0,
            resolverGetType = resolverGetType
        ).mimeType
    }

    /**
     * Accepts only `image/<subtype>` MIME types (case-insensitive) with a non-empty subtype.
     */
    fun isSupportedImageMime(mimeType: String?): Boolean {
        val trimmed = mimeType?.trim() ?: return false
        return trimmed.startsWith("image/", ignoreCase = true) && trimmed.length > "image/".length
    }

    /**
     * Returns true for concrete `image/<subtype>` MIME types (excluding wildcard `image/<wildcard>`).
     */
    fun isConcreteImageMime(mimeType: String?): Boolean {
        val trimmed = mimeType?.trim()?.lowercase() ?: return false
        return trimmed.startsWith("image/") &&
            trimmed.length > "image/".length &&
            trimmed != "image/*"
    }

    /**
     * Builds a metadata-only key for consecutive image clip deduplication without reading bytes.
     */
    fun buildImageClipDedupeKey(
        clipData: ClipData,
        uri: Uri,
        mimeType: String,
        reportedSizeBytes: Long
    ): String {
        val timestamp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { clipData.description?.timestamp ?: 0L }.getOrDefault(0L)
        } else {
            0L
        }
        return "$uri|$mimeType|$reportedSizeBytes|$timestamp"
    }

    /**
     * Computes SHA-256 hex digest and total byte count from [inputStream] using a 64KB buffer.
     * Throws [ClipboardMediaTooLargeException] immediately if read bytes exceed [sizeLimitBytes].
     */
    @Throws(IOException::class)
    fun computeSha256FromStream(
        inputStream: InputStream,
        sizeLimitBytes: Long
    ): Pair<String, Long> {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        var totalBytes = 0L
        while (true) {
            val read = inputStream.read(buffer)
            if (read == -1) break
            totalBytes += read.toLong()
            if (totalBytes > sizeLimitBytes) {
                throw ClipboardMediaTooLargeException(
                    "حجم تصویر بیشتر از سقف مجاز ($sizeLimitBytes بایت) است"
                )
            }
            digest.update(buffer, 0, read)
        }
        val shaHex = digest.digest().joinToString("") { "%02x".format(it) }
        return shaHex to totalBytes
    }

    /**
     * Extracts best-effort source package name from [ClipData.getDescription] extras/API if exposed.
     * Never throws; returns empty string if unavailable.
     */
    fun extractSourcePackage(clipData: ClipData?): String {
        val description = clipData?.description ?: return ""
        val extras = description.extras
        if (extras != null) {
            for (key in SOURCE_PACKAGE_EXTRA_KEYS) {
                val value = extras.getString(key)?.trim()
                if (!value.isNullOrEmpty()) return value
            }
        }
        val reflected = runCatching {
            description.javaClass.getMethod("getPackageName").invoke(description) as? String
        }.getOrNull()?.trim()
        if (!reflected.isNullOrEmpty()) return reflected
        return ""
    }

    private fun inferMimeTypeFromUri(uri: Uri?): String? {
        val ext = uri?.lastPathSegment
            ?.substringAfterLast('.', missingDelimiterValue = "")
            ?.lowercase()
            ?.takeIf { it.isNotBlank() }
            ?: return null
        val mapped = runCatching {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
        }.getOrNull()
        if (!mapped.isNullOrBlank()) return mapped
        return when (ext) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "heic" -> "image/heic"
            "heif" -> "image/heif"
            "bmp" -> "image/bmp"
            else -> null
        }
    }

    private val SOURCE_PACKAGE_EXTRA_KEYS = arrayOf(
        "android.content.extra.SOURCE_PACKAGE",
        "sourcePackage",
        "source_package",
        "packageName"
    )
}
