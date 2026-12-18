package com.example.util

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.annotation.VisibleForTesting
import com.example.ui.components.cleanupSharedClipboardImageTempFiles
import com.example.ui.components.deleteSharedClipboardImageTempFileForUri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

object ClipboardAutoClearManager {
    private val scope = CoroutineScope(Dispatchers.Main)
    private var job: Job? = null

    fun onCopied(context: Context, copiedText: String) {
        if (copiedText.isNotBlank() &&
            ClipboardVaultManager.isInAppCopyCaptureEnabled(context)
        ) {
            ClipboardVaultManager.recordCopyAsync(
                context = context,
                content = copiedText
            )
        }
        val prefs = context.applicationContext.getSharedPreferences("cartino_prefs", Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean("clipboard_auto_clear_enabled", true)
        val seconds = prefs.getInt("clipboard_auto_clear_seconds", 15)
        job?.cancel()
        if (!enabled || seconds <= 0 || copiedText.isBlank()) return
        job = scope.launch {
            delay(seconds * 1000L)
            runCatching {
                val clipboard = context.applicationContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val current = clipboard.primaryClip?.getItemAt(0)?.text?.toString()
                if (current == copiedText) {
                    if (android.os.Build.VERSION.SDK_INT >= 33) {
                        clipboard.clearPrimaryClip()
                    } else {
                        clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
                    }
                }
            }
        }
    }

    fun onImageCopied(context: Context, copiedImageUri: Uri) {
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences("cartino_prefs", Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean("clipboard_auto_clear_enabled", true)
        val seconds = prefs.getInt("clipboard_auto_clear_seconds", 15)
        job?.cancel()
        if (!enabled || seconds <= 0) return
        job = scope.launch {
            delay(seconds * 1000L)
            runCatching {
                val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val currentUri = clipboard.primaryClip
                    ?.takeIf { it.itemCount > 0 }
                    ?.getItemAt(0)
                    ?.uri
                if (currentUri == copiedImageUri) {
                    if (android.os.Build.VERSION.SDK_INT >= 33) {
                        clipboard.clearPrimaryClip()
                    } else {
                        clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
                    }
                    cleanupSharedClipboardImageTempFiles(appContext)
                    SyncLogger.log("CLIPBOARD_MEDIA", "پاک‌سازی خودکار کلیپ تصویر و فایل موقت انجام شد")
                } else {
                    deleteSharedClipboardImageTempFileForUri(appContext, copiedImageUri)
                }
            }
        }
    }

    @VisibleForTesting
    internal fun cancelPendingClearForTesting() {
        job?.cancel()
        job = null
    }
}
