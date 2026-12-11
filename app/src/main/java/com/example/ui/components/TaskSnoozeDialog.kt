package com.example.ui.components

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.data.model.TaskItem
import com.example.ui.theme.VazirmatnFontFamily
import com.example.util.JalaliCalendarHelper
import com.example.util.JalaliDate
import com.example.util.TaskReminderManager
import com.example.util.TaskSnoozeManager
import java.util.Locale

internal fun formatSnoozeSnackbarMessage(jalaliDate: String, timeMinutes: Int): String {
    val safeMins = timeMinutes.coerceIn(0, 1439)
    val formattedTime = String.format(Locale.US, "%02d:%02d", safeMins / 60, safeMins % 60)
    return "تعویق تا \u2068$jalaliDate\u2069 ساعت \u2068$formattedTime\u2069"
}

@Composable
fun TaskSnoozeDialog(
    task: TaskItem,
    quickOptions: List<Int>,
    onSnoozeByMinutes: (Int) -> Unit,
    onSnoozeTo: (jalaliDate: String, timeMinutes: Int) -> Unit,
    onMarkDone: () -> Unit,
    onDismiss: () -> Unit,
    todayDateProvider: () -> JalaliDate = { JalaliCalendarHelper.getCurrentJalaliDate() },
    currentTimeMillisProvider: () -> Long = { System.currentTimeMillis() }
) {
    val context = LocalContext.current
    var showDatePicker by remember(task.id) { mutableStateOf(false) }
    var showTimePicker by remember(task.id) { mutableStateOf(false) }
    var pickedCustomDate by remember(task.id) { mutableStateOf<String?>(null) }

    CompositionLocalProvider(
        LocalLayoutDirection provides LayoutDirection.Rtl,
        LocalTextStyle provides TextStyle(fontFamily = VazirmatnFontFamily)
    ) {
        AlertDialog(
            onDismissRequest = onDismiss,
            modifier = Modifier.testTag("task_snooze_dialog"),
            shape = RoundedCornerShape(24.dp),
            containerColor = MaterialTheme.colorScheme.surface,
            title = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "به تعویق انداختن",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = task.title,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    quickOptions.forEach { minutes ->
                        SnoozeOptionRow(
                            label = TaskSnoozeManager.formatSnoozeDurationLabel(minutes),
                            icon = Icons.Default.Schedule,
                            onClick = { onSnoozeByMinutes(minutes) },
                            modifier = Modifier.testTag("task_snooze_option_$minutes")
                        )
                    }

                    SnoozeOptionRow(
                        label = "فردا ساعت \u20689:00\u2069",
                        icon = Icons.Default.WbSunny,
                        onClick = {
                            val tomorrowDate = JalaliCalendarHelper.addDaysToJalaliDate(
                                date = todayDateProvider(),
                                days = 1
                            ).toString()
                            onSnoozeTo(tomorrowDate, 9 * 60)
                        },
                        modifier = Modifier.testTag("task_snooze_tomorrow")
                    )

                    SnoozeOptionRow(
                        label = "انتخاب تاریخ و ساعت…",
                        icon = Icons.Default.CalendarMonth,
                        onClick = { showDatePicker = true },
                        modifier = Modifier.testTag("task_snooze_custom")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = onMarkDone,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("task_snooze_done")
                ) {
                    Text("انجام شد", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                Button(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("task_snooze_cancel")
                ) {
                    Text("انصراف", fontWeight = FontWeight.Medium)
                }
            }
        )
    }

    if (showDatePicker) {
        val today = todayDateProvider()
        val parsedTaskDate = JalaliCalendarHelper.parseJalaliDate(task.dueDateJalali)
        val initialDate = if (parsedTaskDate != null && parsedTaskDate >= today) {
            parsedTaskDate
        } else {
            today
        }
        JalaliDatePickerDialog(
            initialYear = initialDate.year,
            initialMonth = initialDate.month,
            initialDay = initialDate.day,
            showDay = true,
            onDismiss = { showDatePicker = false },
            onSelect = { y, m, d ->
                pickedCustomDate = String.format(Locale.US, "%04d/%02d/%02d", y, m, d)
                showDatePicker = false
                showTimePicker = true
            }
        )
    }

    if (showTimePicker && pickedCustomDate != null) {
        val initHour = task.dueTimeMinutes?.takeIf { it in 0..1439 }?.div(60) ?: 9
        val initMinute = task.dueTimeMinutes?.takeIf { it in 0..1439 }?.rem(60) ?: 0
        TaskTimePickerDialog(
            initialHour = initHour,
            initialMinute = initMinute,
            onDismiss = { showTimePicker = false },
            onConfirm = { hour, minute ->
                val targetDate = pickedCustomDate ?: return@TaskTimePickerDialog
                val targetTimeMinutes = hour * 60 + minute
                val nowMillis = currentTimeMillisProvider()
                val targetMillis = TaskReminderManager.calculateDueEpochMillis(
                    dueDateJalali = targetDate,
                    dueTimeMinutes = targetTimeMinutes
                )
                if (targetMillis == null || targetMillis <= nowMillis) {
                    Toast.makeText(context, "زمان باید در آینده باشد", Toast.LENGTH_SHORT).show()
                    showTimePicker = false
                } else {
                    showTimePicker = false
                    onSnoozeTo(targetDate, targetTimeMinutes)
                }
            }
        )
    }
}

@Composable
private fun SnoozeOptionRow(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}
