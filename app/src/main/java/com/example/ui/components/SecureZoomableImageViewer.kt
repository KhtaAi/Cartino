package com.example.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ZoomOutMap
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.example.ui.theme.VazirmatnFontFamily
import com.example.util.SecurityManager
import com.example.util.findActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream

internal const val MAX_DISPLAY_IMAGE_DIMENSION_PX = 4096

internal data class SecureImageViewerTags(
    val dialog: String,
    val title: String,
    val resetZoom: String,
    val close: String,
    val sensitiveBadge: String,
    val content: String,
    val shareButton: String,
    val detailsButton: String
) {
    companion object {
        fun fromPrefix(
            prefix: String,
            titleTag: String = "${prefix}title"
        ): SecureImageViewerTags = SecureImageViewerTags(
            dialog = "${prefix}dialog",
            title = titleTag,
            resetZoom = "${prefix}reset_zoom",
            close = "${prefix}close",
            sensitiveBadge = "${prefix}sensitive_badge",
            content = "${prefix}content",
            shareButton = "${prefix}share",
            detailsButton = "${prefix}details"
        )
    }
}

internal fun calculateInSampleSize(
    width: Int,
    height: Int,
    maxDimensionPx: Int = MAX_DISPLAY_IMAGE_DIMENSION_PX
): Int {
    if (width <= 0 || height <= 0 || maxDimensionPx <= 0) return 1
    var inSampleSize = 1
    while (
        ((width + inSampleSize - 1) / inSampleSize) > maxDimensionPx ||
        ((height + inSampleSize - 1) / inSampleSize) > maxDimensionPx
    ) {
        inSampleSize *= 2
    }
    return inSampleSize
}

internal fun decodeSampledBitmapFromEncryptedStream(
    openStream: () -> InputStream,
    maxDimensionPx: Int = MAX_DISPLAY_IMAGE_DIMENSION_PX
): Bitmap {
    val boundsOptions = BitmapFactory.Options().apply {
        inJustDecodeBounds = true
    }
    openStream().use { stream ->
        val buffered = BufferedInputStream(stream, 64 * 1024)
        BitmapFactory.decodeStream(buffered, null, boundsOptions)
        val drainBuffer = ByteArray(16 * 1024)
        while (buffered.read(drainBuffer) != -1) {
            // Drain stream to EOF so AES-GCM tag verification executes on the entire file
        }
    }

    val sampleSize = calculateInSampleSize(
        width = boundsOptions.outWidth,
        height = boundsOptions.outHeight,
        maxDimensionPx = maxDimensionPx
    )

    val decodeOptions = BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    return openStream().use { stream ->
        val buffered = BufferedInputStream(stream, 64 * 1024)
        val bitmap = BitmapFactory.decodeStream(buffered, null, decodeOptions)
            ?: throw IOException("خطا در رمزگشایی یا بارگذاری تصویر")
        val drainBuffer = ByteArray(16 * 1024)
        while (buffered.read(drainBuffer) != -1) {
            // Drain stream to EOF so AES-GCM tag verification executes on the entire file
        }
        bitmap
    }
}

@Composable
internal fun SecureZoomableImageViewer(
    sourceKey: String,
    title: String,
    sizeBytes: Long,
    mimeType: String,
    isSensitive: Boolean,
    isGlobalFlagSecureEnabled: Boolean,
    openDecryptedStream: () -> InputStream,
    testTagPrefix: String = "secure_image_viewer_",
    tags: SecureImageViewerTags = SecureImageViewerTags.fromPrefix(testTagPrefix),
    onCleanup: () -> Unit = {},
    onDismiss: () -> Unit,
    onShare: (suspend () -> Unit)? = null,
    onDetailsClick: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var decodedBitmap by remember(sourceKey) { mutableStateOf<Bitmap?>(null) }
    var isLoading by remember(sourceKey) { mutableStateOf(true) }
    var loadError by remember(sourceKey) { mutableStateOf<String?>(null) }
    var isSharing by remember { mutableStateOf(false) }

    var scale by remember(sourceKey) { mutableFloatStateOf(1f) }
    var offset by remember(sourceKey) { mutableStateOf(Offset.Zero) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }

    LaunchedEffect(sourceKey) {
        withContext(Dispatchers.Main.immediate) {
            isLoading = true
            loadError = null
            decodedBitmap = null
        }
        withContext(Dispatchers.IO) {
            runCatching { onCleanup() }
        }
        val bitmapResult = withContext(Dispatchers.IO) {
            runCatching {
                decodeSampledBitmapFromEncryptedStream(openDecryptedStream)
            }
        }
        withContext(Dispatchers.Main.immediate) {
            bitmapResult.onSuccess { bmp ->
                decodedBitmap = bmp
                isLoading = false
            }.onFailure {
                decodedBitmap = null
                isLoading = false
                loadError = "خطا در رمزگشایی یا بارگذاری تصویر"
            }
        }
    }

    DisposableEffect(sourceKey, isSensitive, isGlobalFlagSecureEnabled) {
        val activity = context.findActivity()
        if (isSensitive && activity != null) {
            SecurityManager.setScreenProtection(activity, true)
        }
        onDispose {
            decodedBitmap = null
            runCatching { onCleanup() }
            if (isSensitive && activity != null) {
                SecurityManager.setScreenProtection(activity, isGlobalFlagSecureEnabled)
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false
        )
    ) {
        BackHandler(enabled = true) {
            onDismiss()
        }

        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            val shouldSecureDialog = isSensitive || isGlobalFlagSecureEnabled
            if (shouldSecureDialog) {
                dialogWindow?.setFlags(
                    WindowManager.LayoutParams.FLAG_SECURE,
                    WindowManager.LayoutParams.FLAG_SECURE
                )
            } else {
                dialogWindow?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }

        CompositionLocalProvider(
            LocalLayoutDirection provides LayoutDirection.Rtl,
            LocalTextStyle provides TextStyle(fontFamily = VazirmatnFontFamily)
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag(tags.dialog),
                color = MaterialTheme.colorScheme.background
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .safeDrawingPadding()
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        tonalElevation = 1.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag(tags.title)
                            )

                            if (scale > 1.05f) {
                                IconButton(
                                    onClick = {
                                        scale = 1f
                                        offset = Offset.Zero
                                    },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag(tags.resetZoom)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ZoomOutMap,
                                        contentDescription = "بازنشانی بزرگ‌نمایی",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }

                            IconButton(
                                onClick = onDismiss,
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag(tags.close)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "بستن",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.16f))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (sizeBytes > 0L) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                            ) {
                                Text(
                                    text = formatClipboardMediaSize(sizeBytes),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                        }
                        if (mimeType.isNotBlank()) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            ) {
                                Text(
                                    text = "\u2068$mimeType\u2069",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                        }
                        if (isSensitive) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                                modifier = Modifier.testTag(tags.sensitiveBadge)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Lock,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = "محرمانه",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
                            border = BorderStroke(
                                1.dp,
                                MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)
                            ),
                            modifier = Modifier
                                .fillMaxSize()
                                .onSizeChanged { containerSize = it }
                                .pointerInput(sourceKey) {
                                    detectTapGestures(
                                        onDoubleTap = {
                                            if (scale > 1.05f) {
                                                scale = 1f
                                                offset = Offset.Zero
                                            } else {
                                                scale = 2.5f
                                            }
                                        }
                                    )
                                }
                                .pointerInput(sourceKey) {
                                    detectTransformGestures { _, pan, zoom, _ ->
                                        val nextScale = (scale * zoom).coerceIn(1f, 5f)
                                        scale = nextScale
                                        if (nextScale <= 1f) {
                                            offset = Offset.Zero
                                        } else {
                                            val maxX = (containerSize.width * (nextScale - 1f)) / 2f
                                            val maxY = (containerSize.height * (nextScale - 1f)) / 2f
                                            offset = Offset(
                                                x = (offset.x + pan.x).coerceIn(-maxX, maxX),
                                                y = (offset.y + pan.y).coerceIn(-maxY, maxY)
                                            )
                                        }
                                    }
                                }
                                .testTag(tags.content)
                        ) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                when {
                                    isLoading -> {
                                        CircularProgressIndicator()
                                    }
                                    loadError != null || decodedBitmap == null -> {
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                            modifier = Modifier.padding(16.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.BrokenImage,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.size(36.dp)
                                            )
                                            Text(
                                                text = loadError ?: "خطا در نمایش تصویر",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.error
                                            )
                                        }
                                    }
                                    else -> {
                                        val imageBitmap = remember(decodedBitmap) {
                                            decodedBitmap?.asImageBitmap()
                                        }
                                        if (imageBitmap != null) {
                                            Image(
                                                bitmap = imageBitmap,
                                                contentDescription = title,
                                                contentScale = ContentScale.Fit,
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .padding(8.dp)
                                                    .graphicsLayer(
                                                        scaleX = scale,
                                                        scaleY = scale,
                                                        translationX = offset.x,
                                                        translationY = offset.y
                                                    )
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Bottom Bar: Share and/or Details button ONLY (never copy image to system clipboard)
                    if (onShare != null || onDetailsClick != null) {
                        Surface(
                            color = MaterialTheme.colorScheme.surface,
                            tonalElevation = 1.dp,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.16f))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (onShare != null) {
                                        Button(
                                            onClick = {
                                                if (isSharing || decodedBitmap == null) return@Button
                                                isSharing = true
                                                scope.launch {
                                                    try {
                                                        onShare()
                                                    } finally {
                                                        withContext(Dispatchers.Main.immediate) {
                                                            isSharing = false
                                                        }
                                                    }
                                                }
                                            },
                                            enabled = !isLoading && decodedBitmap != null && !isSharing,
                                            shape = RoundedCornerShape(14.dp),
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = MaterialTheme.colorScheme.primary
                                            ),
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag(tags.shareButton)
                                        ) {
                                            if (isSharing) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(18.dp),
                                                    strokeWidth = 2.dp,
                                                    color = MaterialTheme.colorScheme.onPrimary
                                                )
                                            } else {
                                                Icon(
                                                    imageVector = Icons.Default.Share,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                text = "اشتراک‌گذاری از Cartino",
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }

                                    if (onDetailsClick != null) {
                                        OutlinedButton(
                                            onClick = onDetailsClick,
                                            shape = RoundedCornerShape(14.dp),
                                            border = BorderStroke(
                                                1.dp,
                                                MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                                            ),
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag(tags.detailsButton)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Edit,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                text = "جزئیات و ویرایش",
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
