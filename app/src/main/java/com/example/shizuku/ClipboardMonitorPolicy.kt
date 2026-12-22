package com.example.shizuku

import android.content.ClipData
import com.example.util.ClipboardMediaTooLargeException
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * Pure policy helpers for extracting plain text from clipboard items, validating
 * image MIME types for screenshot capture, computing bounded stream SHA-256 hashes,
 * and deciding whether consecutive clipboard emissions should be deduplicated
 * before crossing IPC boundaries.
 *
 * Never logs clipboard content.
 */
object ClipboardMonitorPolicy {

    private const val STREAM_BUFFER_BYTES = 64 * 1024

    const val MIME_SOURCE_EXTENSION = "extension"
    const val MIME_SOURCE_NONE = "none"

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
}
