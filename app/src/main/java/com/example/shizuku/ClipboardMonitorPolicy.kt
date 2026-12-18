package com.example.shizuku

import android.content.ClipData
import android.net.Uri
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
        val description = clipData.description
        if (description != null) {
            val count = description.mimeTypeCount
            for (i in 0 until count) {
                val candidate = description.getMimeType(i)?.trim()?.takeIf { it.isNotBlank() } ?: continue
                if (isSupportedImageMime(candidate)) {
                    return candidate.lowercase()
                }
            }
            if (uriMime != null && isSupportedImageMime(uriMime)) {
                return uriMime.lowercase()
            }
            for (i in 0 until count) {
                val candidate = description.getMimeType(i)?.trim()?.takeIf { it.isNotBlank() }
                if (candidate != null) return candidate.lowercase()
            }
        }
        return uriMime?.lowercase()
    }

    /**
     * Accepts only `image/<subtype>` MIME types (case-insensitive) with a non-empty subtype.
     */
    fun isSupportedImageMime(mimeType: String?): Boolean {
        val trimmed = mimeType?.trim() ?: return false
        return trimmed.startsWith("image/", ignoreCase = true) && trimmed.length > "image/".length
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
