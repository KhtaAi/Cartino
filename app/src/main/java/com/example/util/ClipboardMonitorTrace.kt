package com.example.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Thread-safe bounded ring buffer for content-free diagnostic trace lines covering the
 * clipboard & screenshot capture pipeline.
 *
 * Strictly sanitizes every line to strip control characters, newlines, full paths, and
 * content/file URIs, and enforces a fixed per-line length and total entry cap.
 */
class ClipboardMonitorTraceBuffer(
    val maxEntries: Int = ClipboardMonitorTrace.MAX_ENTRIES,
    val maxLineLength: Int = ClipboardMonitorTrace.MAX_LINE_LENGTH
) {
    private val lock = Any()
    private val entries = ArrayDeque<String>(maxEntries.coerceAtLeast(1))
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun record(
        rawLine: String?,
        timestampMillis: Long = System.currentTimeMillis()
    ): String {
        val sanitized = ClipboardMonitorTrace.sanitize(rawLine, maxLineLength)
        synchronized(lock) {
            val formattedTime = timeFormat.format(Date(timestampMillis))
            val entry = "$formattedTime $sanitized"
            val limit = maxEntries.coerceAtLeast(1)
            while (entries.size >= limit) {
                entries.removeFirst()
            }
            entries.addLast(entry)
            return entry
        }
    }

    fun dump(): String = synchronized(lock) {
        if (entries.isEmpty()) "" else entries.joinToString("\n")
    }

    fun clear() = synchronized(lock) {
        entries.clear()
    }

    fun size(): Int = synchronized(lock) {
        entries.size
    }
}

object ClipboardMonitorTrace {
    const val MAX_ENTRIES = 400
    const val MAX_LINE_LENGTH = 300

    private val defaultBuffer = ClipboardMonitorTraceBuffer(
        maxEntries = MAX_ENTRIES,
        maxLineLength = MAX_LINE_LENGTH
    )

    private val CONTENT_URI_WITH_PATH_REGEX =
        Regex("content://([A-Za-z0-9._-]+)/[^\\s,;)\\]]*", RegexOption.IGNORE_CASE)
    private val FILE_URI_REGEX =
        Regex("file://[^\\s,;)\\]]*", RegexOption.IGNORE_CASE)
    private val ABSOLUTE_PATH_REGEX =
        Regex("(?<![A-Za-z0-9_:/])/(?:[A-Za-z0-9._%-]+/)+[A-Za-z0-9._%-]*")
    private val MULTI_SPACE_REGEX = Regex("\\s+")

    fun sanitize(raw: String?, maxLineLength: Int = MAX_LINE_LENGTH): String {
        if (raw.isNullOrEmpty()) return "empty"
        val stripped = buildString(raw.length) {
            for (ch in raw) {
                if (ch.code < 0x20 || ch.code == 0x7F || ch == '\u2028' || ch == '\u2029') {
                    append(' ')
                } else {
                    append(ch)
                }
            }
        }
        val withoutContentPaths = CONTENT_URI_WITH_PATH_REGEX.replace(stripped) { match ->
            "content://${match.groupValues[1]}/<redacted>"
        }
        val withoutFileUris = FILE_URI_REGEX.replace(withoutContentPaths, "file://<redacted>")
        val withoutAbsPaths = ABSOLUTE_PATH_REGEX.replace(withoutFileUris, "<path>")
        val collapsed = MULTI_SPACE_REGEX.replace(withoutAbsPaths, " ").trim()
        if (collapsed.isEmpty()) return "empty"
        val safeMax = maxLineLength.coerceAtLeast(1)
        return if (collapsed.length <= safeMax) collapsed else collapsed.substring(0, safeMax)
    }

    fun record(
        line: String?,
        timestampMillis: Long = System.currentTimeMillis()
    ): String = defaultBuffer.record(line, timestampMillis)

    fun dump(): String = defaultBuffer.dump()

    fun clear() = defaultBuffer.clear()

    fun size(): Int = defaultBuffer.size()
}
