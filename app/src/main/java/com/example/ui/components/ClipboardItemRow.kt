package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.example.data.model.ClipboardItem
import com.example.util.ClipboardMediaStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
fun ClipboardItemRow(
    item: ClipboardItem,
    onClick: () -> Unit,
    onEditClick: () -> Unit,
    onDeleteClick: () -> Unit,
    onSavePermanentClick: (() -> Unit)? = null,
    onViewClick: () -> Unit = {},
    onShareClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var isMenuExpanded by remember { mutableStateOf(false) }

    val displayTitle = remember(item.name, item.content, item.isSensitive, item.isImage) {
        when {
            item.name.isNotBlank() -> item.name
            item.isImage && item.isSensitive -> "تصویر محرمانه"
            item.isImage -> "تصویر"
            item.isSensitive -> "آیتم محرمانه"
            else -> item.content.trim().lineSequence().firstOrNull()?.takeIf { it.isNotBlank() } ?: "آیتم کلیپ‌بورد"
        }
    }

    val previewText = remember(item.content, item.isSensitive, item.isImage, item.sizeBytes) {
        when {
            item.isImage && item.isSensitive -> "تصویر محرمانه (برای مشاهده بزنید)"
            item.isImage && item.sizeBytes > 0L -> "تصویر • ${formatClipboardMediaSize(item.sizeBytes)}"
            item.isImage -> "تصویر رمزنگاری‌شده"
            item.isSensitive -> "••••••••"
            else -> item.content.trim()
        }
    }

    val directionLabel = when (item.direction) {
        ClipboardItem.DIRECTION_RTL -> "\u2068RTL\u2069"
        ClipboardItem.DIRECTION_LTR -> "\u2068LTR\u2069"
        else -> "خودکار"
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .testTag("clipboard_item_${item.id}"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.22f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (item.isImage) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .testTag("clipboard_item_thumbnail_${item.id}"),
                        contentAlignment = Alignment.Center
                    ) {
                        if (item.isSensitive) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.92f))
                                    .testTag("clipboard_item_thumbnail_mask_${item.id}"),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = "تصویر محرمانه قفل‌شده",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        } else {
                            val storageName = item.storageName
                            var thumbnailBytes by remember(item.id, storageName, item.updatedAt) {
                                mutableStateOf<ByteArray?>(null)
                            }
                            LaunchedEffect(item.id, storageName, item.updatedAt) {
                                thumbnailBytes = if (!storageName.isNullOrBlank()) {
                                    withContext(Dispatchers.IO) {
                                        runCatching {
                                            ClipboardMediaStorage.openDecryptedInputStream(context, storageName).use {
                                                it.readBytes()
                                            }
                                        }.getOrNull()
                                    }
                                } else null
                            }

                            val fallbackPainter = rememberVectorPainter(Icons.Default.Image)
                            if (thumbnailBytes != null) {
                                val imageRequest = remember(thumbnailBytes) {
                                    buildClipboardImageRequest(context, thumbnailBytes)
                                }
                                AsyncImage(
                                    model = imageRequest,
                                    contentDescription = displayTitle,
                                    placeholder = fallbackPainter,
                                    error = fallbackPainter,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Image,
                                    contentDescription = displayTitle,
                                    tint = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.14f),
                        modifier = Modifier.size(42.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = "کپی آیتم",
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = displayTitle,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .testTag("clipboard_item_title_${item.id}")
                        )
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                        ) {
                            Text(
                                text = directionLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }

                    if (item.isImage || (previewText.isNotBlank() && (item.name.isNotBlank() || item.isSensitive))) {
                        Spacer(modifier = Modifier.height(3.dp))
                        val contentDirection = when {
                            item.isImage -> LayoutDirection.Rtl
                            item.direction == ClipboardItem.DIRECTION_RTL -> LayoutDirection.Rtl
                            item.direction == ClipboardItem.DIRECTION_LTR -> LayoutDirection.Ltr
                            else -> LocalLayoutDirection.current
                        }
                        CompositionLocalProvider(LocalLayoutDirection provides contentDirection) {
                            Text(
                                text = previewText,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    textDirection = when {
                                        item.isImage -> TextDirection.Rtl
                                        item.direction == ClipboardItem.DIRECTION_RTL -> TextDirection.Rtl
                                        item.direction == ClipboardItem.DIRECTION_LTR -> TextDirection.Ltr
                                        else -> TextDirection.Content
                                    }
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }

            Box {
                IconButton(
                    onClick = { isMenuExpanded = true },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("clipboard_item_menu_${item.id}")
                ) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = "گزینه‌های آیتم",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                DropdownMenu(
                    expanded = isMenuExpanded,
                    onDismissRequest = { isMenuExpanded = false }
                ) {
                    if (item.isRecent && onSavePermanentClick != null) {
                        DropdownMenuItem(
                            text = { Text("ذخیره در لیست…") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.BookmarkAdd,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                            },
                            onClick = {
                                isMenuExpanded = false
                                onSavePermanentClick()
                            },
                            modifier = Modifier.testTag("clipboard_item_save_permanent_${item.id}")
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("نمایش") },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Visibility,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp)
                            )
                        },
                        onClick = {
                            isMenuExpanded = false
                            onViewClick()
                        },
                        modifier = Modifier.testTag("clipboard_item_view_${item.id}")
                    )
                    if (item.isImage && onShareClick != null) {
                        DropdownMenuItem(
                            text = { Text("اشتراک") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Share,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp)
                                )
                            },
                            onClick = {
                                isMenuExpanded = false
                                onShareClick()
                            },
                            modifier = Modifier.testTag("clipboard_item_share_${item.id}")
                        )
                    }
                    if (!item.isImage) {
                        DropdownMenuItem(
                            text = { Text("ویرایش") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Edit,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp)
                                )
                            },
                            onClick = {
                                isMenuExpanded = false
                                onEditClick()
                            },
                            modifier = Modifier.testTag("clipboard_item_edit_${item.id}")
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("حذف", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(20.dp)
                            )
                        },
                        onClick = {
                            isMenuExpanded = false
                            onDeleteClick()
                        },
                        modifier = Modifier.testTag("clipboard_item_delete_${item.id}")
                    )
                }
            }
        }
    }
}

internal fun formatClipboardMediaSize(bytes: Long): String {
    if (bytes <= 0L) return "\u20680 B\u2069"
    return when {
        bytes < 1024L -> "\u2068$bytes B\u2069"
        bytes < 1024L * 1024L -> {
            val kb = bytes / 1024.0
            "\u2068${String.format(Locale.US, "%.1f KB", kb)}\u2069"
        }
        else -> {
            val mb = bytes / (1024.0 * 1024.0)
            "\u2068${String.format(Locale.US, "%.1f MB", mb)}\u2069"
        }
    }
}
