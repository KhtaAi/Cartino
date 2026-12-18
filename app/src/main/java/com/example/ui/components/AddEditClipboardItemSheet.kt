package com.example.ui.components

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.example.data.model.ClipboardItem
import com.example.ui.theme.VazirmatnFontFamily
import com.example.util.ClipboardMediaStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.Locale

private data class PickedImageMeta(
    val displayName: String,
    val sizeBytes: Long,
    val previewBytes: ByteArray?,
    val isOversize: Boolean
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddEditClipboardItemSheet(
    initialItem: ClipboardItem? = null,
    onDismiss: () -> Unit,
    onSave: (name: String, content: String, direction: Int) -> Unit,
    onSaveImage: (
        name: String,
        imageUri: Uri?,
        direction: Int,
        isSensitive: Boolean,
        onComplete: () -> Unit,
        onError: (String) -> Unit
    ) -> Unit = { _, _, _, _, onComplete, _ -> onComplete() }
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val stateKey = initialItem?.id ?: "new_clipboard_item"
    val isEditing = initialItem != null
    val initialIsImage = initialItem?.isImage == true

    var isImageMode by remember(stateKey) { mutableStateOf(initialIsImage) }
    var name by remember(stateKey) { mutableStateOf(initialItem?.name ?: "") }
    var content by remember(stateKey) { mutableStateOf(initialItem?.content ?: "") }
    var direction by remember(stateKey) {
        mutableIntStateOf(initialItem?.direction ?: ClipboardItem.DIRECTION_AUTO)
    }
    var isSensitive by remember(stateKey) {
        mutableStateOf(initialItem?.isSensitive ?: false)
    }
    var selectedImageUri by remember(stateKey) { mutableStateOf<Uri?>(null) }
    var pickedDisplayName by remember(stateKey) {
        mutableStateOf(initialItem?.name?.takeIf { initialIsImage && it.isNotBlank() } ?: "")
    }
    var pickedSizeBytes by remember(stateKey) {
        mutableLongStateOf(if (initialIsImage) initialItem?.sizeBytes ?: 0L else 0L)
    }
    var previewBytes by remember(stateKey) { mutableStateOf<ByteArray?>(null) }
    var isImageOversize by remember(stateKey) { mutableStateOf(false) }
    var imageSaveError by remember(stateKey) { mutableStateOf<String?>(null) }
    var isSaving by remember(stateKey) { mutableStateOf(false) }
    var attemptedSubmit by remember(stateKey) { mutableStateOf(false) }

    val hasExistingImage = initialIsImage && !initialItem?.storageName.isNullOrBlank()

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            selectedImageUri = uri
            imageSaveError = null
        }
    }

    LaunchedEffect(selectedImageUri, initialItem?.id, initialItem?.storageName, initialIsImage) {
        val uri = selectedImageUri
        if (uri != null) {
            val meta = withContext(Dispatchers.IO) {
                inspectPickedImage(context, uri)
            }
            pickedDisplayName = meta.displayName
            pickedSizeBytes = meta.sizeBytes
            previewBytes = meta.previewBytes
            isImageOversize = meta.isOversize
        } else if (initialIsImage && !initialItem?.storageName.isNullOrBlank()) {
            val existingBytes = withContext(Dispatchers.IO) {
                runCatching {
                    ClipboardMediaStorage.openDecryptedInputStream(context, initialItem!!.storageName!!).use {
                        it.readBytes()
                    }
                }.getOrNull()
            }
            pickedDisplayName = initialItem?.name?.takeIf { it.isNotBlank() } ?: "تصویر ذخیره‌شده"
            pickedSizeBytes = initialItem?.sizeBytes ?: (existingBytes?.size?.toLong() ?: 0L)
            previewBytes = existingBytes
            isImageOversize = false
        } else {
            pickedDisplayName = ""
            pickedSizeBytes = 0L
            previewBytes = null
            isImageOversize = false
        }
    }

    val trimmedName = name.trim()
    val nameError: String? = if (attemptedSubmit && trimmedName.isEmpty()) {
        "نام آیتم الزامی است"
    } else null

    val contentError: String? = if (!isImageMode && attemptedSubmit && content.isBlank()) {
        "محتوای آیتم نمی‌تواند خالی باشد"
    } else null

    val imageError: String? = when {
        !isImageMode -> null
        !imageSaveError.isNullOrBlank() -> imageSaveError
        isImageOversize -> "حجم تصویر نباید بیشتر از ۲۵ مگابایت (25 MB) باشد"
        attemptedSubmit && selectedImageUri == null && !hasExistingImage -> "لطفاً یک تصویر انتخاب کنید"
        else -> null
    }

    ModalBottomSheet(
        onDismissRequest = { if (!isSaving) onDismiss() },
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = { BottomSheetDefaults.DragHandle() }
    ) {
        CompositionLocalProvider(
            LocalLayoutDirection provides LayoutDirection.Rtl,
            LocalTextStyle provides TextStyle(fontFamily = VazirmatnFontFamily)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(
                        text = if (isEditing) "ویرایش آیتم کلیپ‌بورد" else "آیتم کلیپ‌بورد جدید",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    // Mode Switch: متن / تصویر (locked while editing an existing item)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("clipboard_item_mode_switch"),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        DirectionOptionPill(
                            label = "متن",
                            selected = !isImageMode,
                            enabled = !isEditing && !isSaving,
                            onClick = {
                                if (!isEditing) {
                                    isImageMode = false
                                    attemptedSubmit = false
                                    imageSaveError = null
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("clipboard_item_mode_text")
                        )
                        DirectionOptionPill(
                            label = "تصویر",
                            selected = isImageMode,
                            enabled = !isEditing && !isSaving,
                            onClick = {
                                if (!isEditing) {
                                    isImageMode = true
                                    attemptedSubmit = false
                                    imageSaveError = null
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("clipboard_item_mode_image")
                        )
                    }

                    // Field 1: Name
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedTextField(
                            value = name,
                            onValueChange = { name = it },
                            label = { Text("نام آیتم *") },
                            placeholder = {
                                Text(if (isImageMode) "مثال: کارت ملی یا رسید پرداخت" else "مثال: شماره شبا یا آدرس")
                            },
                            isError = nameError != null,
                            singleLine = true,
                            enabled = !isSaving,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("clipboard_item_name_input")
                        )
                        if (nameError != null) {
                            Text(
                                text = nameError,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.testTag("clipboard_item_name_error")
                            )
                        }
                    }

                    if (!isImageMode) {
                        // Field 2 (Text): Content
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            OutlinedTextField(
                                value = content,
                                onValueChange = { content = it },
                                label = { Text("محتوا *") },
                                placeholder = { Text("متن مورد نظر برای ذخیره و کپی سریع...") },
                                isError = contentError != null,
                                minLines = 3,
                                maxLines = 6,
                                enabled = !isSaving,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("clipboard_item_content_input")
                            )
                            if (contentError != null) {
                                Text(
                                    text = contentError,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.testTag("clipboard_item_content_error")
                                )
                            }
                        }
                    } else {
                        // Field 2 (Image): SAF Picker + Preview + Validation
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { imagePickerLauncher.launch(arrayOf("image/*")) },
                                enabled = !isSaving,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("clipboard_item_image_picker")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.PhotoLibrary,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if (selectedImageUri != null || hasExistingImage) {
                                        "تغییر تصویر از گالری/فایل"
                                    } else {
                                        "انتخاب تصویر از گالری/فایل"
                                    },
                                    fontWeight = FontWeight.SemiBold
                                )
                            }

                            if (selectedImageUri != null || hasExistingImage) {
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                    border = BorderStroke(
                                        1.dp,
                                        if (isImageOversize) {
                                            MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
                                        } else {
                                            MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
                                        }
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("clipboard_item_image_preview")
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        val fallbackPainter = rememberVectorPainter(Icons.Default.Image)
                                        Box(
                                            modifier = Modifier
                                                .size(56.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(MaterialTheme.colorScheme.surfaceVariant),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (previewBytes != null) {
                                                val imageRequest = remember(previewBytes) {
                                                    buildClipboardImageRequest(context, previewBytes)
                                                }
                                                AsyncImage(
                                                    model = imageRequest,
                                                    contentDescription = "پیش‌نمایش تصویر انتخاب‌شده",
                                                    placeholder = fallbackPainter,
                                                    error = fallbackPainter,
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier.fillMaxSize()
                                                )
                                            } else {
                                                Icon(
                                                    imageVector = Icons.Default.Image,
                                                    contentDescription = "پیش‌نمایش تصویر",
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.size(26.dp)
                                                )
                                            }
                                        }

                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = pickedDisplayName.ifBlank { "تصویر انتخاب‌شده" },
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (pickedSizeBytes > 0L) {
                                                Spacer(modifier = Modifier.height(2.dp))
                                                Text(
                                                    text = formatClipboardMediaSize(pickedSizeBytes),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = if (isImageOversize) {
                                                        MaterialTheme.colorScheme.error
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurfaceVariant
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            if (imageError != null) {
                                Text(
                                    text = imageError,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.testTag("clipboard_item_image_error")
                                )
                            }
                        }
                    }

                    // Field 3: Direction 3-way selector (Auto / RTL / LTR)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "جهت نمایش",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            DirectionOptionPill(
                                label = "خودکار",
                                selected = direction == ClipboardItem.DIRECTION_AUTO,
                                enabled = !isSaving,
                                onClick = { direction = ClipboardItem.DIRECTION_AUTO },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("clipboard_item_direction_auto")
                            )
                            DirectionOptionPill(
                                label = "\u2068RTL\u2069",
                                selected = direction == ClipboardItem.DIRECTION_RTL,
                                enabled = !isSaving,
                                onClick = { direction = ClipboardItem.DIRECTION_RTL },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("clipboard_item_direction_rtl")
                            )
                            DirectionOptionPill(
                                label = "\u2068LTR\u2069",
                                selected = direction == ClipboardItem.DIRECTION_LTR,
                                enabled = !isSaving,
                                onClick = { direction = ClipboardItem.DIRECTION_LTR },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("clipboard_item_direction_ltr")
                            )
                        }
                    }

                    // Field 4 (Image): Sensitive Switch
                    if (isImageMode) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "محرمانه",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = "ماسک thumbnail در لیست و فعال‌سازی محافظ صفحه در نمایشگر",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Switch(
                                    checked = isSensitive,
                                    onCheckedChange = { isSensitive = it },
                                    enabled = !isSaving,
                                    modifier = Modifier.testTag("clipboard_item_sensitive_switch")
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            attemptedSubmit = true
                            imageSaveError = null
                            if (!isImageMode) {
                                val isValid = trimmedName.isNotEmpty() && content.isNotBlank()
                                if (isValid) {
                                    onSave(trimmedName, content, direction)
                                }
                            } else {
                                val hasImage = selectedImageUri != null || hasExistingImage
                                val isValid = trimmedName.isNotEmpty() && hasImage && !isImageOversize
                                if (isValid) {
                                    isSaving = true
                                    onSaveImage(
                                        trimmedName,
                                        selectedImageUri,
                                        direction,
                                        isSensitive,
                                        { isSaving = false },
                                        { err ->
                                            isSaving = false
                                            imageSaveError = err
                                        }
                                    )
                                }
                            }
                        },
                        enabled = !isSaving,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                            .testTag("clipboard_item_save")
                    ) {
                        if (isSaving) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            Text("ذخیره", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        }
                    }

                    Button(
                        onClick = onDismiss,
                        enabled = !isSaving,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                            .testTag("clipboard_item_cancel")
                    ) {
                        Text("انصراف", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    }
                }
            }
        }
    }
}

private fun inspectPickedImage(
    context: android.content.Context,
    uri: Uri
): PickedImageMeta {
    val resolver = context.contentResolver
    var displayName = uri.lastPathSegment?.substringAfterLast('/') ?: "تصویر انتخاب‌شده"
    var reportedSize = -1L

    runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let {
                            displayName = it
                        }
                    }
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        reportedSize = cursor.getLong(sizeIdx)
                    }
                }
            }
    }

    if (reportedSize > ClipboardMediaStorage.MAX_IMAGE_BYTES) {
        return PickedImageMeta(
            displayName = displayName,
            sizeBytes = reportedSize,
            previewBytes = null,
            isOversize = true
        )
    }

    var measuredSize = reportedSize
    val previewBytes = runCatching {
        resolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(buf)
                if (read == -1) break
                total += read
                if (total > ClipboardMediaStorage.MAX_IMAGE_BYTES) {
                    measuredSize = total
                    return@runCatching null
                }
                out.write(buf, 0, read)
            }
            if (measuredSize <= 0L) measuredSize = total
            out.toByteArray()
        }
    }.getOrNull()

    val oversize = measuredSize > ClipboardMediaStorage.MAX_IMAGE_BYTES
    return PickedImageMeta(
        displayName = displayName,
        sizeBytes = measuredSize.coerceAtLeast(0L),
        previewBytes = if (oversize) null else previewBytes,
        isOversize = oversize
    )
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

@Composable
private fun DirectionOptionPill(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        },
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
            }
        ),
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick
            )
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
    }
}
