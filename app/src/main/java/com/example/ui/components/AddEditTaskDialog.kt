package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.TaskItem
import com.example.data.model.TaskList
import com.example.ui.theme.VazirmatnFontFamily
import com.example.util.TaskAutoCleanManager
import com.example.util.TaskRecurrenceManager
import com.example.util.TextPreprocessor
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddEditTaskDialog(
    initialTask: TaskItem? = null,
    fixedParentTask: TaskItem? = null,
    subtasks: List<TaskItem> = emptyList(),
    availableLists: List<TaskList>,
    defaultListId: String,
    defaultDueDateJalali: String = "",
    onDismiss: () -> Unit,
    onSave: (TaskItem) -> Unit,
    onQuickAddSubtask: (String) -> Unit = {},
    onToggleSubtaskComplete: (TaskItem) -> Unit = {},
    onDeleteSubtask: (TaskItem) -> Unit = {}
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val isEditing = initialTask != null
    val isSubtaskMode = fixedParentTask != null || initialTask?.isSubtask == true

    val resolvedInitialListId = remember(
        initialTask?.id,
        fixedParentTask?.id,
        defaultListId,
        availableLists
    ) {
        val raw = fixedParentTask?.listId ?: initialTask?.listId ?: defaultListId
        if (availableLists.any { it.id == raw }) raw else availableLists.firstOrNull()?.id ?: raw
    }

    val stateKey = initialTask?.id ?: fixedParentTask?.id?.let { "new_sub_$it" } ?: "new_top"
    var title by remember(stateKey) { mutableStateOf(initialTask?.title ?: "") }
    var details by remember(stateKey) { mutableStateOf(initialTask?.details ?: "") }
    var dueDateJalali by remember(stateKey) {
        mutableStateOf(
            initialTask?.dueDateJalali
                ?: if (fixedParentTask == null) defaultDueDateJalali.trim() else ""
        )
    }
    var dueTimeMinutes by remember(stateKey) { mutableStateOf(initialTask?.dueTimeMinutes) }
    var recurrenceType by remember(stateKey) {
        mutableIntStateOf(initialTask?.recurrenceType ?: TaskItem.RECURRENCE_NONE)
    }
    val initialAutoCleanPolicy = remember(stateKey) {
        if (initialTask == null || isSubtaskMode) {
            TaskItem.AUTO_CLEAN_OFF to 0
        } else {
            TaskAutoCleanManager.sanitizePolicy(
                mode = initialTask.autoCleanMode,
                value = initialTask.autoCleanValue,
                isSubtask = false
            )
        }
    }
    var autoCleanMode by remember(stateKey) { mutableIntStateOf(initialAutoCleanPolicy.first) }
    var autoCleanValueText by remember(stateKey) {
        mutableStateOf(
            if (initialAutoCleanPolicy.first != TaskItem.AUTO_CLEAN_OFF && initialAutoCleanPolicy.second > 0) {
                initialAutoCleanPolicy.second.toString()
            } else {
                ""
            }
        )
    }
    var selectedListId by remember(stateKey, resolvedInitialListId) {
        mutableStateOf(resolvedInitialListId)
    }

    var quickSubtaskTitle by remember(stateKey) { mutableStateOf("") }
    var showTitleError by remember(stateKey) { mutableStateOf(false) }
    var isListDropdownExpanded by remember { mutableStateOf(false) }
    var isRecurrenceDropdownExpanded by remember { mutableStateOf(false) }
    var isAutoCleanDropdownExpanded by remember(stateKey) { mutableStateOf(false) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }

    val normalizedAutoCleanInput = TextPreprocessor.convertPersianArabicDigitsToEnglish(
        autoCleanValueText.trim()
    )
    val parsedAutoCleanValue: Int? = if (
        normalizedAutoCleanInput.isNotEmpty() &&
        normalizedAutoCleanInput.all { it in '0'..'9' }
    ) {
        normalizedAutoCleanInput.toIntOrNull()
    } else {
        null
    }
    val autoCleanError: String? = if (isSubtaskMode) {
        null
    } else {
        when (autoCleanMode) {
            TaskItem.AUTO_CLEAN_COUNT -> {
                if (parsedAutoCleanValue == null ||
                    parsedAutoCleanValue !in TaskItem.MIN_AUTO_CLEAN_COUNT..TaskItem.MAX_AUTO_CLEAN_COUNT
                ) {
                    String.format(
                        Locale.US,
                        "عدد باید بین %d تا %d باشد",
                        TaskItem.MIN_AUTO_CLEAN_COUNT,
                        TaskItem.MAX_AUTO_CLEAN_COUNT
                    )
                } else {
                    null
                }
            }
            TaskItem.AUTO_CLEAN_AGE_DAYS -> {
                if (parsedAutoCleanValue == null ||
                    parsedAutoCleanValue !in TaskItem.MIN_AUTO_CLEAN_AGE_DAYS..TaskItem.MAX_AUTO_CLEAN_AGE_DAYS
                ) {
                    String.format(
                        Locale.US,
                        "عدد باید بین %d تا %d باشد",
                        TaskItem.MIN_AUTO_CLEAN_AGE_DAYS,
                        TaskItem.MAX_AUTO_CLEAN_AGE_DAYS
                    )
                } else {
                    null
                }
            }
            else -> null
        }
    }
    val isAutoCleanValid = autoCleanError == null

    val selectedListName = remember(selectedListId, availableLists) {
        availableLists.find { it.id == selectedListId }?.name ?: TaskList.DEFAULT_NAME
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = { BottomSheetDefaults.DragHandle() }
    ) {
        CompositionLocalProvider(LocalTextStyle provides TextStyle(fontFamily = VazirmatnFontFamily)) {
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
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    val sheetTitle = when {
                        isSubtaskMode && isEditing -> "ویرایش زیرکار"
                        isSubtaskMode -> "زیرکار جدید"
                        isEditing -> "ویرایش وظیفه"
                        else -> "وظیفه جدید"
                    }

                    Text(
                        text = sheetTitle,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    // Title (Required)
                    OutlinedTextField(
                        value = title,
                        onValueChange = {
                            title = it
                            if (it.isNotBlank()) showTitleError = false
                        },
                        label = {
                            Text(if (isSubtaskMode) "عنوان زیرکار *" else "عنوان وظیفه *")
                        },
                        placeholder = {
                            Text(
                                if (isSubtaskMode) "مثال: تماس با پشتیبانی" else "مثال: پرداخت قبض برق"
                            )
                        },
                        isError = showTitleError && title.isBlank(),
                        supportingText = if (showTitleError && title.isBlank()) {
                            { Text("عنوان وظیفه الزامی است", color = MaterialTheme.colorScheme.error) }
                        } else null,
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("task_sheet_title_field")
                    )

                    if (isSubtaskMode) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            val hintText = if (fixedParentTask != null) {
                                "زیرکارِ «${fixedParentTask.title}» (لیست و والد ثابت هستند)"
                            } else {
                                "زیرکارها فقط دارای عنوان و وضعیت انجام هستند."
                            }
                            Text(
                                text = hintText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    } else {
                        // Multiline Details
                        OutlinedTextField(
                            value = details,
                            onValueChange = { details = it },
                            label = { Text("جزئیات (اختیاری)") },
                            placeholder = { Text("یادداشت یا توضیحات تکمیلی...") },
                            minLines = 3,
                            maxLines = 5,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("task_sheet_details_field")
                        )

                        // Jalali Due Date Picker + Clear Date
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "تاریخ سررسید (شمسی)",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                    border = BorderStroke(
                                        1.dp,
                                        if (dueDateJalali.isNotBlank()) {
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                                        } else {
                                            MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
                                        }
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable { showDatePicker = true }
                                        .testTag("task_sheet_date_button")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Event,
                                            contentDescription = null,
                                            tint = if (dueDateJalali.isNotBlank()) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = if (dueDateJalali.isNotBlank()) {
                                                "\u2068$dueDateJalali\u2069"
                                            } else {
                                                "انتخاب تاریخ"
                                            },
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (dueDateJalali.isNotBlank()) FontWeight.Bold else FontWeight.Normal,
                                            color = if (dueDateJalali.isNotBlank()) {
                                                MaterialTheme.colorScheme.onSurface
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            }
                                        )
                                    }
                                }

                                if (dueDateJalali.isNotBlank()) {
                                    TextButton(
                                        onClick = {
                                            dueDateJalali = ""
                                            recurrenceType = TaskItem.RECURRENCE_NONE
                                            isRecurrenceDropdownExpanded = false
                                        },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("task_sheet_clear_date")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("حذف تاریخ", fontSize = 13.sp)
                                    }
                                }
                            }
                        }

                        // Optional Time Picker + Clear Time
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "ساعت (اختیاری)",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val formattedTime = dueTimeMinutes?.let { mins ->
                                    String.format(Locale.US, "%02d:%02d", mins / 60, mins % 60)
                                }
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                    border = BorderStroke(
                                        1.dp,
                                        if (formattedTime != null) {
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                                        } else {
                                            MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
                                        }
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable { showTimePicker = true }
                                        .testTag("task_sheet_time_button")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.AccessTime,
                                            contentDescription = null,
                                            tint = if (formattedTime != null) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = if (formattedTime != null) {
                                                "\u2068$formattedTime\u2069"
                                            } else {
                                                "انتخاب ساعت"
                                            },
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (formattedTime != null) FontWeight.Bold else FontWeight.Normal,
                                            color = if (formattedTime != null) {
                                                MaterialTheme.colorScheme.onSurface
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            }
                                        )
                                    }
                                }

                                if (dueTimeMinutes != null) {
                                    TextButton(
                                        onClick = { dueTimeMinutes = null },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("task_sheet_clear_time")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("حذف ساعت", fontSize = 13.sp)
                                    }
                                }
                            }
                        }

                        // Recurrence Selector (Top-level tasks only; disabled until a due date is selected)
                        val recurrenceOptions = remember {
                            listOf(
                                TaskItem.RECURRENCE_NONE,
                                TaskItem.RECURRENCE_DAILY,
                                TaskItem.RECURRENCE_WEEKLY,
                                TaskItem.RECURRENCE_MONTHLY,
                                TaskItem.RECURRENCE_YEARLY
                            )
                        }
                        val hasDueDate = dueDateJalali.isNotBlank()
                        val effectiveRecurrenceType = if (hasDueDate) {
                            recurrenceType
                        } else {
                            TaskItem.RECURRENCE_NONE
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "تکرار",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            ExposedDropdownMenuBox(
                                expanded = isRecurrenceDropdownExpanded && hasDueDate,
                                onExpandedChange = {
                                    if (hasDueDate) {
                                        isRecurrenceDropdownExpanded = !isRecurrenceDropdownExpanded
                                    }
                                }
                            ) {
                                OutlinedTextField(
                                    value = TaskRecurrenceManager.recurrenceLabel(effectiveRecurrenceType),
                                    onValueChange = {},
                                    readOnly = true,
                                    enabled = hasDueDate,
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.Repeat,
                                            contentDescription = null,
                                            tint = if (hasDueDate && effectiveRecurrenceType != TaskItem.RECURRENCE_NONE) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            }
                                        )
                                    },
                                    trailingIcon = {
                                        ExposedDropdownMenuDefaults.TrailingIcon(
                                            expanded = isRecurrenceDropdownExpanded && hasDueDate
                                        )
                                    },
                                    supportingText = if (!hasDueDate) {
                                        {
                                            Text(
                                                text = "ابتدا تاریخ سررسید را انتخاب کنید",
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    } else null,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .menuAnchor()
                                        .testTag("task_sheet_recurrence_selector")
                                )

                                ExposedDropdownMenu(
                                    expanded = isRecurrenceDropdownExpanded && hasDueDate,
                                    onDismissRequest = { isRecurrenceDropdownExpanded = false }
                                ) {
                                    recurrenceOptions.forEach { option ->
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = TaskRecurrenceManager.recurrenceLabel(option),
                                                    fontWeight = if (option == effectiveRecurrenceType) {
                                                        FontWeight.Bold
                                                    } else {
                                                        FontWeight.Normal
                                                    }
                                                )
                                            },
                                            onClick = {
                                                recurrenceType = option
                                                isRecurrenceDropdownExpanded = false
                                            },
                                            modifier = Modifier.testTag("task_sheet_recurrence_option_$option")
                                        )
                                    }
                                }
                            }
                        }

                        // Auto-Clean Completed Tasks Section (Top-level tasks only)
                        val autoCleanOptions = remember {
                            listOf(
                                Triple(TaskItem.AUTO_CLEAN_OFF, "خاموش", "task_sheet_autoclean_option_off"),
                                Triple(TaskItem.AUTO_CLEAN_COUNT, "بر اساس تعداد", "task_sheet_autoclean_option_count"),
                                Triple(TaskItem.AUTO_CLEAN_AGE_DAYS, "بر اساس زمان", "task_sheet_autoclean_option_age")
                            )
                        }
                        val selectedAutoCleanLabel = autoCleanOptions
                            .firstOrNull { it.first == autoCleanMode }?.second
                            ?: "خاموش"

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("task_sheet_autoclean_section"),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "پاک‌سازی خودکار انجام‌شده‌ها",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )

                            ExposedDropdownMenuBox(
                                expanded = isAutoCleanDropdownExpanded,
                                onExpandedChange = { isAutoCleanDropdownExpanded = !isAutoCleanDropdownExpanded }
                            ) {
                                OutlinedTextField(
                                    value = selectedAutoCleanLabel,
                                    onValueChange = {},
                                    readOnly = true,
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.DeleteSweep,
                                            contentDescription = null,
                                            tint = if (autoCleanMode != TaskItem.AUTO_CLEAN_OFF) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            }
                                        )
                                    },
                                    trailingIcon = {
                                        ExposedDropdownMenuDefaults.TrailingIcon(
                                            expanded = isAutoCleanDropdownExpanded
                                        )
                                    },
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .menuAnchor()
                                        .testTag("task_sheet_autoclean_selector")
                                )

                                ExposedDropdownMenu(
                                    expanded = isAutoCleanDropdownExpanded,
                                    onDismissRequest = { isAutoCleanDropdownExpanded = false }
                                ) {
                                    autoCleanOptions.forEach { (modeOption, label, optionTag) ->
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = label,
                                                    fontWeight = if (modeOption == autoCleanMode) {
                                                        FontWeight.Bold
                                                    } else {
                                                        FontWeight.Normal
                                                    }
                                                )
                                            },
                                            onClick = {
                                                autoCleanMode = modeOption
                                                if (modeOption == TaskItem.AUTO_CLEAN_OFF) {
                                                    autoCleanValueText = ""
                                                }
                                                isAutoCleanDropdownExpanded = false
                                            },
                                            modifier = Modifier.testTag(optionTag)
                                        )
                                    }
                                }
                            }

                            if (autoCleanMode != TaskItem.AUTO_CLEAN_OFF) {
                                val valueFieldLabel = if (autoCleanMode == TaskItem.AUTO_CLEAN_COUNT) {
                                    "تعداد نمونه‌های انجام‌شدهٔ نگه‌داشته‌شده"
                                } else {
                                    "حذف نمونه‌های قدیمی‌تر از چند روز"
                                }
                                val valueFieldPlaceholder = if (autoCleanMode == TaskItem.AUTO_CLEAN_COUNT) {
                                    "1..1000"
                                } else {
                                    "1..3650"
                                }
                                OutlinedTextField(
                                    value = autoCleanValueText,
                                    onValueChange = { input ->
                                        autoCleanValueText = TextPreprocessor.convertPersianArabicDigitsToEnglish(input)
                                    },
                                    label = { Text(valueFieldLabel) },
                                    placeholder = { Text(valueFieldPlaceholder) },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    isError = autoCleanError != null,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("task_sheet_autoclean_value_input")
                                )
                                if (autoCleanError != null) {
                                    Text(
                                        text = autoCleanError,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp)
                                            .testTag("task_sheet_autoclean_error")
                                    )
                                }
                            }

                            Text(
                                text = "حذف خودکار دائمی است و قابل واگرد نیست؛ فقط نمونه‌های انجام‌شده حذف می‌شوند و وظیفهٔ فعال هرگز پاک نمی‌شود.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("task_sheet_autoclean_warning")
                            )
                        }

                        // Target List Selector
                        if (availableLists.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = "لیست",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                ExposedDropdownMenuBox(
                                    expanded = isListDropdownExpanded,
                                    onExpandedChange = { isListDropdownExpanded = !isListDropdownExpanded }
                                ) {
                                    OutlinedTextField(
                                        value = selectedListName,
                                        onValueChange = {},
                                        readOnly = true,
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.List,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                        },
                                        trailingIcon = {
                                            ExposedDropdownMenuDefaults.TrailingIcon(
                                                expanded = isListDropdownExpanded
                                            )
                                        },
                                        shape = RoundedCornerShape(14.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .menuAnchor()
                                            .testTag("task_sheet_list_selector")
                                    )

                                    ExposedDropdownMenu(
                                        expanded = isListDropdownExpanded,
                                        onDismissRequest = { isListDropdownExpanded = false }
                                    ) {
                                        availableLists.forEach { list ->
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        text = list.name,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        fontWeight = if (list.id == selectedListId) {
                                                            FontWeight.Bold
                                                        } else {
                                                            FontWeight.Normal
                                                        }
                                                    )
                                                },
                                                onClick = {
                                                    selectedListId = list.id
                                                    isListDropdownExpanded = false
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Subtasks section (saved top-level edit vs creation helper hint)
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))

                        if (isEditing && initialTask != null) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("task_sheet_subtasks_section"),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "زیرکارها",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    if (subtasks.isNotEmpty()) {
                                        val doneCount = subtasks.count { it.isCompleted }
                                        Text(
                                            text = String.format(
                                                Locale.US,
                                                "%d/%d",
                                                doneCount,
                                                subtasks.size
                                            ),
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }

                                subtasks.forEach { sub ->
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 4.dp, vertical = 2.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(48.dp)
                                                    .clip(CircleShape)
                                                    .clickable(role = Role.Checkbox) {
                                                        onToggleSubtaskComplete(sub)
                                                    }
                                                    .semantics {
                                                        contentDescription = if (sub.isCompleted) {
                                                            "علامت‌گذاری زیرکار ${sub.title} به‌عنوان انجام‌نشده"
                                                        } else {
                                                            "تکمیل زیرکار ${sub.title}"
                                                        }
                                                    }
                                                    .testTag("sheet_subtask_checkbox_${sub.id}"),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(18.dp)
                                                        .clip(CircleShape)
                                                        .background(
                                                            if (sub.isCompleted) {
                                                                MaterialTheme.colorScheme.primary
                                                            } else {
                                                                MaterialTheme.colorScheme.surface.copy(alpha = 0.5f)
                                                            }
                                                        )
                                                        .border(
                                                            width = 1.8.dp,
                                                            color = if (sub.isCompleted) {
                                                                MaterialTheme.colorScheme.primary
                                                            } else {
                                                                MaterialTheme.colorScheme.onSurfaceVariant
                                                            },
                                                            shape = CircleShape
                                                        ),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    if (sub.isCompleted) {
                                                        Icon(
                                                            imageVector = Icons.Default.Check,
                                                            contentDescription = null,
                                                            tint = MaterialTheme.colorScheme.onPrimary,
                                                            modifier = Modifier.size(12.dp)
                                                        )
                                                    }
                                                }
                                            }

                                            Text(
                                                text = sub.title,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = if (sub.isCompleted) {
                                                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                                                } else {
                                                    MaterialTheme.colorScheme.onSurface
                                                },
                                                textDecoration = if (sub.isCompleted) {
                                                    TextDecoration.LineThrough
                                                } else {
                                                    TextDecoration.None
                                                },
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )

                                            IconButton(
                                                onClick = { onDeleteSubtask(sub) },
                                                modifier = Modifier
                                                    .size(48.dp)
                                                    .testTag("sheet_subtask_delete_${sub.id}")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.DeleteOutline,
                                                    contentDescription = "حذف زیرکار ${sub.title}",
                                                    tint = MaterialTheme.colorScheme.error
                                                )
                                            }
                                        }
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    OutlinedTextField(
                                        value = quickSubtaskTitle,
                                        onValueChange = { quickSubtaskTitle = it },
                                        placeholder = { Text("افزودن زیرکار...") },
                                        singleLine = true,
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("task_sheet_subtask_input")
                                    )
                                    FilledTonalIconButton(
                                        onClick = {
                                            val cleanSub = quickSubtaskTitle.trim()
                                            if (cleanSub.isNotEmpty()) {
                                                onQuickAddSubtask(cleanSub)
                                                quickSubtaskTitle = ""
                                            }
                                        },
                                        enabled = quickSubtaskTitle.trim().isNotEmpty(),
                                        modifier = Modifier
                                            .size(48.dp)
                                            .testTag("task_sheet_subtask_add")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Add,
                                            contentDescription = "افزودن زیرکار"
                                        )
                                    }
                                }
                            }
                        } else {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("task_sheet_subtasks_section")
                            ) {
                                Text(
                                    text = "پس از ذخیره می‌توانید زیرکار اضافه کنید",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }
                    }
                }

                // Action Buttons Row (Primary Save + SurfaceVariant Cancel)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Button(
                        onClick = {
                            val trimmedTitle = title.trim()
                            if (trimmedTitle.isEmpty()) {
                                showTitleError = true
                                return@Button
                            }
                            val cleanedDueDate = dueDateJalali.trim()
                            val finalRecurrenceType = if (isSubtaskMode || cleanedDueDate.isEmpty()) {
                                TaskItem.RECURRENCE_NONE
                            } else {
                                recurrenceType
                            }
                            val finalRecurrenceInterval = if (finalRecurrenceType == TaskItem.RECURRENCE_NONE) {
                                1
                            } else {
                                initialTask?.recurrenceInterval?.coerceAtLeast(1) ?: 1
                            }
                            val (finalAutoCleanMode, finalAutoCleanValue) = if (isSubtaskMode) {
                                TaskItem.AUTO_CLEAN_OFF to 0
                            } else {
                                TaskAutoCleanManager.sanitizePolicy(
                                    mode = autoCleanMode,
                                    value = parsedAutoCleanValue ?: 0,
                                    isSubtask = false
                                )
                            }
                            val savedTask = when {
                                initialTask != null -> {
                                    if (isSubtaskMode) {
                                        initialTask.copy(
                                            title = trimmedTitle,
                                            autoCleanMode = TaskItem.AUTO_CLEAN_OFF,
                                            autoCleanValue = 0
                                        )
                                    } else {
                                        initialTask.copy(
                                            listId = selectedListId,
                                            title = trimmedTitle,
                                            details = details.trim(),
                                            dueDateJalali = cleanedDueDate,
                                            dueTimeMinutes = dueTimeMinutes,
                                            recurrenceType = finalRecurrenceType,
                                            recurrenceInterval = finalRecurrenceInterval,
                                            autoCleanMode = finalAutoCleanMode,
                                            autoCleanValue = finalAutoCleanValue
                                        )
                                    }
                                }
                                fixedParentTask != null -> {
                                    TaskItem(
                                        listId = fixedParentTask.listId,
                                        parentTaskId = fixedParentTask.id,
                                        title = trimmedTitle
                                    )
                                }
                                else -> {
                                    TaskItem(
                                        listId = selectedListId,
                                        title = trimmedTitle,
                                        details = details.trim(),
                                        dueDateJalali = cleanedDueDate,
                                        dueTimeMinutes = dueTimeMinutes,
                                        recurrenceType = finalRecurrenceType,
                                        recurrenceInterval = finalRecurrenceInterval,
                                        autoCleanMode = finalAutoCleanMode,
                                        autoCleanValue = finalAutoCleanValue
                                    )
                                }
                            }
                            onSave(savedTask)
                        },
                        enabled = isAutoCleanValid,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                            .testTag("task_sheet_save")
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
                            .testTag("task_sheet_cancel")
                    ) {
                        Text("انصراف", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    }
                }
            }
        }
    }

    if (showDatePicker) {
        val parts = dueDateJalali.split("/")
        val initY = parts.getOrNull(0)?.toIntOrNull()
        val initM = parts.getOrNull(1)?.toIntOrNull()
        val initD = parts.getOrNull(2)?.toIntOrNull()
        JalaliDatePickerDialog(
            initialYear = initY,
            initialMonth = initM,
            initialDay = initD,
            showDay = true,
            onDismiss = { showDatePicker = false },
            onSelect = { y, m, d ->
                dueDateJalali = String.format(Locale.US, "%04d/%02d/%02d", y, m, d)
                showDatePicker = false
            }
        )
    }

    if (showTimePicker) {
        val initH = dueTimeMinutes?.div(60) ?: 9
        val initM = dueTimeMinutes?.rem(60) ?: 0
        TaskTimePickerDialog(
            initialHour = initH,
            initialMinute = initM,
            onDismiss = { showTimePicker = false },
            onConfirm = { h, m ->
                dueTimeMinutes = h * 60 + m
                showTimePicker = false
            }
        )
    }
}
