package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.filled.AddTask
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.NorthWest
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Snooze
import androidx.compose.material.icons.filled.SubdirectoryArrowLeft
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.TaskItem
import com.example.util.JalaliCalendarHelper
import com.example.util.TaskRecurrenceManager
import java.util.Calendar
import java.util.Locale

internal enum class TaskDueStatus {
    NONE,
    OVERDUE,
    TODAY,
    UPCOMING
}

internal fun formatTaskDueChipText(dueDateJalali: String, dueTimeMinutes: Int?): String {
    val cleanDate = dueDateJalali.trim()
    val formattedTime = dueTimeMinutes?.takeIf { it in 0..1439 }?.let { mins ->
        String.format(Locale.US, "%02d:%02d", mins / 60, mins % 60)
    }
    return when {
        cleanDate.isNotBlank() && formattedTime != null -> "\u2068$cleanDate\u2069 • \u2068$formattedTime\u2069"
        cleanDate.isNotBlank() -> "\u2068$cleanDate\u2069"
        formattedTime != null -> "\u2068$formattedTime\u2069"
        else -> ""
    }
}

internal fun evaluateTaskDueStatus(
    task: TaskItem,
    todayJalali: String = JalaliCalendarHelper.getCurrentJalaliDate().toString(),
    currentMinutesOfDay: Int = Calendar.getInstance().let {
        it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE)
    }
): TaskDueStatus {
    val cleanDate = task.dueDateJalali.trim()
    if (cleanDate.isBlank() && task.dueTimeMinutes == null) return TaskDueStatus.NONE
    if (task.isCompleted) return TaskDueStatus.UPCOMING
    if (cleanDate.isBlank()) return TaskDueStatus.UPCOMING

    return when {
        cleanDate < todayJalali -> TaskDueStatus.OVERDUE
        cleanDate == todayJalali -> {
            val mins = task.dueTimeMinutes
            if (mins != null && mins < currentMinutesOfDay) {
                TaskDueStatus.OVERDUE
            } else {
                TaskDueStatus.TODAY
            }
        }
        else -> TaskDueStatus.UPCOMING
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaskItemRow(
    task: TaskItem,
    onToggleComplete: () -> Unit,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    onEditClick: () -> Unit = onClick,
    isSubtaskRow: Boolean = false,
    subtaskDoneCount: Int = 0,
    subtaskTotalCount: Int = 0,
    showDragHandle: Boolean = false,
    isDragging: Boolean = false,
    dragHandleModifier: Modifier = Modifier,
    onAddSubtask: (() -> Unit)? = null,
    onIndentToSubtask: (() -> Unit)? = null,
    onPromoteToTopLevel: (() -> Unit)? = null,
    onMoveToList: (() -> Unit)? = null,
    onSnooze: (() -> Unit)? = null,
    onMoveUp: (() -> Unit)? = null,
    canMoveUp: Boolean = false,
    onMoveDown: (() -> Unit)? = null,
    canMoveDown: Boolean = false,
    listNameBadge: String? = null,
    parentTaskTitle: String? = null,
    todayJalali: String = JalaliCalendarHelper.getCurrentJalaliDate().toString(),
    currentMinutesOfDay: Int = remember {
        Calendar.getInstance().let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }
    }
) {
    var menuExpanded by remember { mutableStateOf(false) }

    val dueText = remember(task.dueDateJalali, task.dueTimeMinutes, isSubtaskRow) {
        if (isSubtaskRow) "" else formatTaskDueChipText(task.dueDateJalali, task.dueTimeMinutes)
    }
    val dueStatus = remember(task, todayJalali, currentMinutesOfDay) {
        evaluateTaskDueStatus(task, todayJalali, currentMinutesOfDay)
    }

    val dueColor = when (dueStatus) {
        TaskDueStatus.OVERDUE -> MaterialTheme.colorScheme.error
        TaskDueStatus.TODAY -> MaterialTheme.colorScheme.primary
        TaskDueStatus.UPCOMING, TaskDueStatus.NONE -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val checkboxBorderColor = when {
        task.isCompleted -> MaterialTheme.colorScheme.primary
        !isSubtaskRow && dueStatus == TaskDueStatus.OVERDUE -> MaterialTheme.colorScheme.error
        !isSubtaskRow && dueStatus == TaskDueStatus.TODAY -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val rowTag = if (isSubtaskRow) "task_subtask_row_${task.id}" else "task_row_${task.id}"
    val checkboxTag = if (isSubtaskRow) "task_subtask_checkbox_${task.id}" else "task_checkbox_${task.id}"

    val outerContainerModifier = if (isSubtaskRow) {
        modifier
            .fillMaxWidth()
            .padding(start = 32.dp)
    } else {
        modifier.fillMaxWidth()
    }

    Box(modifier = outerContainerModifier) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(if (isSubtaskRow) 14.dp else 16.dp))
                .clickable(onClick = onClick)
                .testTag(rowTag),
            shape = RoundedCornerShape(if (isSubtaskRow) 14.dp else 16.dp),
            colors = CardDefaults.cardColors(
                containerColor = when {
                    isDragging -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.96f)
                    isSubtaskRow -> MaterialTheme.colorScheme.surfaceVariant.copy(
                        alpha = if (task.isCompleted) 0.28f else 0.46f
                    )
                    else -> MaterialTheme.colorScheme.surfaceVariant.copy(
                        alpha = if (task.isCompleted) 0.38f else 0.65f
                    )
                }
            ),
            border = BorderStroke(
                width = if (isDragging) 1.5.dp else 1.dp,
                color = if (isDragging) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
                } else {
                    MaterialTheme.colorScheme.outline.copy(alpha = if (isSubtaskRow) 0.16f else 0.2f)
                }
            )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = if (isSubtaskRow) 4.dp else 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (showDragHandle) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .semantics(mergeDescendants = true) {
                                contentDescription = "تغییر ترتیب ${task.title}"
                            }
                            .testTag("task_drag_handle_${task.id}")
                            .then(dragHandleModifier),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.DragIndicator,
                            contentDescription = null,
                            tint = if (isDragging) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                            },
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                // Circular Google-Tasks-style checkbox with 48dp touch target
                val circleSize = if (isSubtaskRow) 18.dp else 22.dp
                val checkIconSize = if (isSubtaskRow) 12.dp else 14.dp
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Checkbox, onClick = onToggleComplete)
                        .semantics {
                            contentDescription = if (task.isCompleted) {
                                "علامت‌گذاری ${task.title} به‌عنوان انجام‌نشده"
                            } else {
                                "تکمیل ${task.title}"
                            }
                        }
                        .testTag(checkboxTag),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(circleSize)
                            .clip(CircleShape)
                            .background(
                                if (task.isCompleted) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.surface.copy(alpha = 0.4f)
                            )
                            .border(
                                width = if (isSubtaskRow) 1.8.dp else 2.dp,
                                color = checkboxBorderColor,
                                shape = CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (task.isCompleted) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(checkIconSize)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.width(2.dp))

                // Main content: title + metadata chips/icons
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = 4.dp)
                ) {
                    Text(
                        text = task.title,
                        style = if (isSubtaskRow) {
                            MaterialTheme.typography.bodyLarge
                        } else {
                            MaterialTheme.typography.titleMedium
                        },
                        fontWeight = when {
                            task.isCompleted -> FontWeight.Normal
                            isSubtaskRow -> FontWeight.Medium
                            else -> FontWeight.SemiBold
                        },
                        color = if (task.isCompleted) {
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        textDecoration = if (task.isCompleted) TextDecoration.LineThrough else TextDecoration.None,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )

                    val showProgressChip = !isSubtaskRow && !task.isSubtask && subtaskTotalCount > 0
                    val showNotesIcon = !isSubtaskRow && task.details.isNotBlank()
                    val showRepeatIcon = !isSubtaskRow && !task.isSubtask &&
                        task.recurrenceType != TaskItem.RECURRENCE_NONE
                    val hasMetadata = !isSubtaskRow && (
                        dueText.isNotEmpty() ||
                            showRepeatIcon ||
                            showNotesIcon ||
                            showProgressChip ||
                            !listNameBadge.isNullOrBlank() ||
                            !parentTaskTitle.isNullOrBlank()
                        )

                    if (hasMetadata) {
                        Spacer(modifier = Modifier.height(6.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (dueText.isNotEmpty()) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = dueColor.copy(alpha = 0.14f),
                                    border = BorderStroke(0.8.dp, dueColor.copy(alpha = 0.35f)),
                                    modifier = Modifier.align(Alignment.CenterVertically)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Event,
                                            contentDescription = null,
                                            tint = dueColor,
                                            modifier = Modifier.size(13.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = dueText,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = dueColor
                                        )
                                    }
                                }
                            }

                            if (showRepeatIcon) {
                                Icon(
                                    imageVector = Icons.Default.Repeat,
                                    contentDescription = TaskRecurrenceManager.recurrenceLabel(task.recurrenceType),
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .size(16.dp)
                                        .align(Alignment.CenterVertically)
                                        .testTag("task_repeat_icon_${task.id}")
                                )
                            }

                            if (showProgressChip) {
                                val allSubtasksDone = subtaskDoneCount == subtaskTotalCount
                                val progressColor = if (allSubtasksDone) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (allSubtasksDone) {
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                                    } else {
                                        MaterialTheme.colorScheme.surface.copy(alpha = 0.55f)
                                    },
                                    border = BorderStroke(
                                        0.8.dp,
                                        progressColor.copy(alpha = 0.3f)
                                    ),
                                    modifier = Modifier
                                        .align(Alignment.CenterVertically)
                                        .testTag("task_subtask_progress_${task.id}")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Checklist,
                                            contentDescription = null,
                                            tint = progressColor,
                                            modifier = Modifier.size(13.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = String.format(
                                                Locale.US,
                                                "%d/%d",
                                                subtaskDoneCount,
                                                subtaskTotalCount
                                            ),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = progressColor
                                        )
                                    }
                                }
                            }

                            if (showNotesIcon) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Notes,
                                    contentDescription = "دارای جزئیات",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .size(16.dp)
                                        .align(Alignment.CenterVertically)
                                        .testTag("task_notes_icon_${task.id}")
                                )
                            }

                            if (!parentTaskTitle.isNullOrBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.14f),
                                    modifier = Modifier.align(Alignment.CenterVertically)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.SubdirectoryArrowLeft,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.secondary,
                                            modifier = Modifier.size(13.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = "زیرکارِ $parentTaskTitle",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.secondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }

                            if (!listNameBadge.isNullOrBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    border = BorderStroke(
                                        0.8.dp,
                                        MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
                                    ),
                                    modifier = Modifier
                                        .align(Alignment.CenterVertically)
                                        .testTag("task_list_chip_${task.id}")
                                ) {
                                    Text(
                                        text = listNameBadge,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // 3-dot row menu
                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("task_menu_${task.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = "گزینه‌های وظیفه",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("ویرایش") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Edit,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onEditClick()
                            },
                            modifier = Modifier.testTag("task_edit_${task.id}")
                        )

                        if (!isSubtaskRow && !task.isSubtask && !task.isCompleted && onSnooze != null) {
                            DropdownMenuItem(
                                text = { Text("به تعویق انداختن…") },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Snooze,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurface
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onSnooze()
                                },
                                modifier = Modifier.testTag("task_snooze_${task.id}")
                            )
                        }

                        if (isSubtaskRow || task.isSubtask) {
                            if (onPromoteToTopLevel != null) {
                                DropdownMenuItem(
                                    text = { Text("تبدیل به وظیفه مستقل") },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.NorthWest,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurface
                                        )
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        onPromoteToTopLevel()
                                    },
                                    modifier = Modifier.testTag("task_promote_${task.id}")
                                )
                            }
                        } else {
                            if (onAddSubtask != null) {
                                DropdownMenuItem(
                                    text = { Text("افزودن زیرکار") },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.AddTask,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurface
                                        )
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        onAddSubtask()
                                    },
                                    modifier = Modifier.testTag("task_add_subtask_${task.id}")
                                )
                            }

                            if (onIndentToSubtask != null) {
                                DropdownMenuItem(
                                    text = { Text("تبدیل به زیرکار…") },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.SubdirectoryArrowLeft,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurface
                                        )
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        onIndentToSubtask()
                                    },
                                    modifier = Modifier.testTag("task_indent_${task.id}")
                                )
                            }
                        }

                        if (onMoveToList != null) {
                            DropdownMenuItem(
                                text = { Text("انتقال به لیست…") },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.DriveFileMove,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurface
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onMoveToList()
                                },
                                modifier = Modifier.testTag("task_move_to_list_${task.id}")
                            )
                        }

                        if (onMoveUp != null || onMoveDown != null) {
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.16f)
                            )
                        }

                        if (onMoveUp != null) {
                            DropdownMenuItem(
                                text = { Text("انتقال به بالا") },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.ArrowUpward,
                                        contentDescription = null,
                                        tint = if (canMoveUp) {
                                            MaterialTheme.colorScheme.onSurface
                                        } else {
                                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                        }
                                    )
                                },
                                enabled = canMoveUp,
                                onClick = {
                                    menuExpanded = false
                                    onMoveUp()
                                },
                                modifier = Modifier.testTag("task_move_up_${task.id}")
                            )
                        }

                        if (onMoveDown != null) {
                            DropdownMenuItem(
                                text = { Text("انتقال به پایین") },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.ArrowDownward,
                                        contentDescription = null,
                                        tint = if (canMoveDown) {
                                            MaterialTheme.colorScheme.onSurface
                                        } else {
                                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                        }
                                    )
                                },
                                enabled = canMoveDown,
                                onClick = {
                                    menuExpanded = false
                                    onMoveDown()
                                },
                                modifier = Modifier.testTag("task_move_down_${task.id}")
                            )
                        }

                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.16f)
                        )

                        DropdownMenuItem(
                            text = { Text("حذف", color = MaterialTheme.colorScheme.error) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onDelete()
                            },
                            modifier = Modifier.testTag("task_delete_${task.id}")
                        )
                    }
                }
            }
        }
    }
}
