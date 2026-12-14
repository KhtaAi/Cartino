package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.data.model.ClipboardGroup
import com.example.ui.theme.VazirmatnFontFamily

@Composable
fun AddClipboardListDialog(
    parentGroupId: String?,
    existingGroups: List<ClipboardGroup>,
    initialGroup: ClipboardGroup? = null,
    onDismiss: () -> Unit,
    onSave: (trimmedName: String) -> Unit
) {
    val stateKey = initialGroup?.id ?: "new_${parentGroupId ?: "root"}"
    var name by remember(stateKey) { mutableStateOf(initialGroup?.name ?: "") }
    var attemptedSubmit by remember(stateKey) { mutableStateOf(false) }

    val resolvedParentId = initialGroup?.parentGroupId ?: parentGroupId
    val siblingNames = remember(existingGroups, resolvedParentId, initialGroup?.id) {
        existingGroups
            .filter { it.parentGroupId == resolvedParentId && it.id != initialGroup?.id }
            .map { it.name.trim().lowercase() }
            .toSet()
    }

    val trimmed = name.trim()
    val isDuplicate = trimmed.isNotEmpty() && trimmed.lowercase() in siblingNames
    val isBlankError = attemptedSubmit && trimmed.isEmpty()

    val errorMessage: String? = when {
        isDuplicate -> "لیستی با این نام در این سطح وجود دارد"
        isBlankError -> "نام لیست نمی‌تواند خالی باشد"
        else -> null
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (initialGroup != null) "تغییر نام لیست" else "لیست جدید",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            CompositionLocalProvider(
                LocalLayoutDirection provides LayoutDirection.Rtl,
                LocalTextStyle provides TextStyle(fontFamily = VazirmatnFontFamily)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("نام لیست") },
                        placeholder = { Text("مثال: شماره حساب‌ها، متن‌های آماده") },
                        isError = errorMessage != null,
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("clipboard_list_name_input")
                    )
                    if (errorMessage != null) {
                        Text(
                            text = errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("clipboard_list_name_error")
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    attemptedSubmit = true
                    if (trimmed.isNotEmpty() && !isDuplicate) {
                        onSave(trimmed)
                    }
                },
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("clipboard_list_save")
            ) {
                Text("ذخیره")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("clipboard_list_cancel")
            ) {
                Text("انصراف")
            }
        }
    )
}
