package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.ClipboardItem
import com.example.ui.theme.VazirmatnFontFamily
import com.example.util.ClipboardVaultManager
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddEditClipboardItemSheet(
    initialItem: ClipboardItem? = null,
    onDismiss: () -> Unit,
    onSave: (name: String, content: String, direction: Int) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val stateKey = initialItem?.id ?: "new_clipboard_item"

    var name by remember(stateKey) { mutableStateOf(initialItem?.name ?: "") }
    var content by remember(stateKey) { mutableStateOf(initialItem?.content ?: "") }
    var direction by remember(stateKey) {
        mutableIntStateOf(initialItem?.direction ?: ClipboardItem.DIRECTION_AUTO)
    }
    var attemptedSubmit by remember(stateKey) { mutableStateOf(false) }

    val trimmedName = name.trim()
    val nameError: String? = if (attemptedSubmit && trimmedName.isEmpty()) {
        "نام آیتم الزامی است"
    } else null

    val contentError: String? = when {
        content.length > ClipboardVaultManager.MAX_CONTENT_LENGTH ->
            "حداکثر طول مجاز \u2068${String.format(Locale.US, "%d", ClipboardVaultManager.MAX_CONTENT_LENGTH)}\u2069 کاراکتر است"
        attemptedSubmit && content.isBlank() ->
            "محتوای آیتم نمی‌تواند خالی باشد"
        else -> null
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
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
                        text = if (initialItem != null) "ویرایش آیتم کلیپ‌بورد" else "آیتم کلیپ‌بورد جدید",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    // Field 1: Name
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedTextField(
                            value = name,
                            onValueChange = { name = it },
                            label = { Text("نام آیتم *") },
                            placeholder = { Text("مثال: شماره شبا یا آدرس") },
                            isError = nameError != null,
                            singleLine = true,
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

                    // Field 2: Content
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedTextField(
                            value = content,
                            onValueChange = { content = it },
                            label = { Text("محتوا *") },
                            placeholder = { Text("متن مورد نظر برای ذخیره و کپی سریع...") },
                            isError = contentError != null,
                            minLines = 3,
                            maxLines = 6,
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
                                onClick = { direction = ClipboardItem.DIRECTION_AUTO },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("clipboard_item_direction_auto")
                            )
                            DirectionOptionPill(
                                label = "\u2068RTL\u2069",
                                selected = direction == ClipboardItem.DIRECTION_RTL,
                                onClick = { direction = ClipboardItem.DIRECTION_RTL },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("clipboard_item_direction_rtl")
                            )
                            DirectionOptionPill(
                                label = "\u2068LTR\u2069",
                                selected = direction == ClipboardItem.DIRECTION_LTR,
                                onClick = { direction = ClipboardItem.DIRECTION_LTR },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("clipboard_item_direction_ltr")
                            )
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
                            val isValid = trimmedName.isNotEmpty() &&
                                content.isNotBlank() &&
                                content.length <= ClipboardVaultManager.MAX_CONTENT_LENGTH
                            if (isValid) {
                                onSave(trimmedName, content, direction)
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                            .testTag("clipboard_item_save")
                    ) {
                        Text("ذخیره", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    }

                    Button(
                        onClick = onDismiss,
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

@Composable
private fun DirectionOptionPill(
    label: String,
    selected: Boolean,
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
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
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
