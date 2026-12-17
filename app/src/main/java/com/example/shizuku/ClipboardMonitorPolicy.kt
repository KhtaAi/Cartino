package com.example.shizuku

import android.content.ClipData

/**
 * Pure policy helpers for extracting plain text from clipboard items and deciding whether
 * consecutive clipboard emissions should be deduplicated before crossing IPC boundaries.
 *
 * Never logs clipboard content.
 */
object ClipboardMonitorPolicy {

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
}
