package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import com.example.data.model.ClipboardItem
import com.example.util.ClipboardAutoClearManager
import com.example.util.ClipboardMediaStorage
import com.example.util.SyncLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

private const val SHARED_CLIPBOARD_IMAGES_DIR = "shared_clipboard_images"

@Composable
fun ClipboardImageViewerDialog(
    item: ClipboardItem,
    isGlobalFlagSecureEnabled: Boolean,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current

    val displayTitle = remember(item.name, item.isSensitive) {
        when {
            item.name.isNotBlank() -> item.name
            item.isSensitive -> "تصویر محرمانه"
            else -> "تصویر کلیپ‌بورد"
        }
    }

    val viewerTags = remember {
        SecureImageViewerTags.fromPrefix(
            prefix = "clipboard_image_viewer_",
            titleTag = "clipboard_viewer_title"
        )
    }

    SecureZoomableImageViewer(
        sourceKey = "${item.id}_${item.storageName}_${item.updatedAt}",
        title = displayTitle,
        sizeBytes = item.sizeBytes,
        mimeType = item.mimeType,
        isSensitive = item.isSensitive,
        isGlobalFlagSecureEnabled = isGlobalFlagSecureEnabled,
        openDecryptedStream = {
            val storageName = item.storageName?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("نام فایل تصویر نامعتبر است")
            ClipboardMediaStorage.openDecryptedInputStream(context, storageName)
        },
        testTagPrefix = "clipboard_image_viewer_",
        tags = viewerTags,
        onCleanup = { cleanupSharedClipboardImageTempFiles(context) },
        onDismiss = onDismiss,
        onShare = {
            val shareResult = withContext(Dispatchers.IO) {
                runCatching {
                    val uri = createTempShareClipboardImageUri(context, item)
                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                        type = item.mimeType.takeIf {
                            it.startsWith("image/", ignoreCase = true)
                        } ?: "image/*"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        clipData = ClipData.newRawUri(displayTitle, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    Intent.createChooser(sendIntent, "اشتراک‌گذاری از Cartino")
                }
            }
            withContext(Dispatchers.Main) {
                shareResult.onSuccess { chooserIntent ->
                    runCatching {
                        context.startActivity(chooserIntent)
                    }.onFailure {
                        cleanupSharedClipboardImageTempFiles(context)
                        Toast.makeText(
                            context,
                            "برنامه‌ای برای اشتراک‌گذاری تصویر یافت نشد",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }.onFailure { err ->
                    cleanupSharedClipboardImageTempFiles(context)
                    Toast.makeText(
                        context,
                        err.localizedMessage ?: "خطا در آماده‌سازی تصویر برای اشتراک‌گذاری",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        },
        onDetailsClick = null
    )
}

internal fun cleanupSharedClipboardImageTempFiles(context: Context) {
    runCatching {
        val dir = File(context.applicationContext.cacheDir, SHARED_CLIPBOARD_IMAGES_DIR)
        if (dir.exists()) {
            dir.listFiles()?.forEach { file ->
                if (file.isFile) {
                    file.delete()
                }
            }
        }
    }
}

internal fun createTempShareClipboardImageUri(context: Context, item: ClipboardItem): android.net.Uri {
    val appContext = context.applicationContext
    val storageName = item.storageName?.takeIf { it.isNotBlank() }
        ?: throw IllegalStateException("نام فایل تصویر نامعتبر است")
    val dir = File(appContext.cacheDir, SHARED_CLIPBOARD_IMAGES_DIR).apply { mkdirs() }
    cleanupSharedClipboardImageTempFiles(appContext)

    val ext = when (item.mimeType.lowercase()) {
        "image/jpeg", "image/jpg" -> "jpg"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "image/bmp" -> "bmp"
        else -> "png"
    }
    val tempFile = File(dir, "cartino_${UUID.randomUUID()}.$ext")
    try {
        ClipboardMediaStorage.openDecryptedInputStream(appContext, storageName).use { input ->
            tempFile.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        return FileProvider.getUriForFile(
            appContext,
            "${appContext.packageName}.fileprovider",
            tempFile
        )
    } catch (t: Throwable) {
        runCatching { tempFile.delete() }
        throw t
    }
}

internal fun deleteSharedClipboardImageTempFileForUri(context: Context, uri: Uri) {
    runCatching {
        val fileName = uri.lastPathSegment?.takeIf {
            it.isNotBlank() && !it.contains('/') && !it.contains('\\') && !it.contains("..")
        } ?: return
        val dir = File(context.applicationContext.cacheDir, SHARED_CLIPBOARD_IMAGES_DIR)
        val target = File(dir, fileName)
        if (target.exists() && target.isFile && target.parentFile?.canonicalPath == dir.canonicalPath) {
            target.delete()
        }
    }
}

internal fun deliverClipboardImageToSystemAndScheduleClear(
    context: Context,
    imageUri: Uri
) {
    val appContext = context.applicationContext
    val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newUri(appContext.contentResolver, "Cartino Image", imageUri)
    clipboard.setPrimaryClip(clip)
    ClipboardAutoClearManager.onImageCopied(appContext, imageUri)
    SyncLogger.log("CLIPBOARD_MEDIA", "تصویر غیرمحرمانه از CCB به کلیپ‌بورد سیستم منتقل شد")
}
