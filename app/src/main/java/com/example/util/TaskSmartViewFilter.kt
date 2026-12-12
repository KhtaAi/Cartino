package com.example.util

import com.example.data.model.TaskItem
import com.example.ui.ALL_TASKS_VIRTUAL_LIST_ID
import com.example.ui.NEXT_7_DAYS_VIRTUAL_LIST_ID
import com.example.ui.OVERDUE_VIRTUAL_LIST_ID
import com.example.ui.TODAY_VIRTUAL_LIST_ID
import com.example.ui.VIRTUAL_TASK_LIST_IDS

object TaskSmartViewFilter {

    fun isSmartViewId(listId: String?): Boolean =
        listId == TODAY_VIRTUAL_LIST_ID ||
            listId == NEXT_7_DAYS_VIRTUAL_LIST_ID ||
            listId == OVERDUE_VIRTUAL_LIST_ID

    fun isVirtualListId(listId: String?): Boolean =
        listId != null && listId in VIRTUAL_TASK_LIST_IDS

    fun normalizedTodayOrNull(todayJalali: String): String? =
        JalaliCalendarHelper.normalizeJalaliDate(todayJalali)?.takeIf { it.isNotBlank() }

    fun normalizedTaskDueDateOrNull(task: TaskItem): String? {
        if (task.isSubtask) return null
        if (task.dueDateJalali.isBlank()) return null
        return JalaliCalendarHelper.normalizeJalaliDate(task.dueDateJalali)?.takeIf { it.isNotBlank() }
    }

    fun isToday(task: TaskItem, todayJalali: String): Boolean {
        val normalizedToday = normalizedTodayOrNull(todayJalali) ?: return false
        val dueDate = normalizedTaskDueDateOrNull(task) ?: return false
        return dueDate == normalizedToday
    }

    fun isNext7Days(task: TaskItem, todayJalali: String): Boolean {
        val normalizedToday = normalizedTodayOrNull(todayJalali) ?: return false
        val todayParsed = JalaliCalendarHelper.parseJalaliDate(normalizedToday) ?: return false
        val maxDate = JalaliCalendarHelper.addDaysToJalaliDate(todayParsed, 7).toString()
        val dueDate = normalizedTaskDueDateOrNull(task) ?: return false
        return dueDate > normalizedToday && dueDate <= maxDate
    }

    fun isOverdue(
        task: TaskItem,
        todayJalali: String,
        currentMinutesOfDay: Int
    ): Boolean {
        if (task.isCompleted) return false
        val normalizedToday = normalizedTodayOrNull(todayJalali) ?: return false
        val dueDate = normalizedTaskDueDateOrNull(task) ?: return false
        return when {
            dueDate < normalizedToday -> true
            dueDate == normalizedToday -> {
                val mins = task.dueTimeMinutes
                mins != null && mins in 0..1439 && mins < currentMinutesOfDay
            }
            else -> false
        }
    }

    fun matchesView(
        viewId: String?,
        task: TaskItem,
        todayJalali: String,
        currentMinutesOfDay: Int
    ): Boolean {
        return when (viewId) {
            ALL_TASKS_VIRTUAL_LIST_ID -> !task.isSubtask
            TODAY_VIRTUAL_LIST_ID -> isToday(task, todayJalali)
            NEXT_7_DAYS_VIRTUAL_LIST_ID -> isNext7Days(task, todayJalali)
            OVERDUE_VIRTUAL_LIST_ID -> isOverdue(task, todayJalali, currentMinutesOfDay)
            else -> false
        }
    }

    fun sortSmartViewTasks(tasks: List<TaskItem>): List<TaskItem> {
        return tasks.sortedWith(
            compareBy<TaskItem> {
                JalaliCalendarHelper.normalizeJalaliDate(it.dueDateJalali)
                    ?.takeIf { d -> d.isNotBlank() }
                    ?: "~"
            }
                .thenBy { it.dueTimeMinutes ?: Int.MAX_VALUE }
                .thenBy { it.sortOrder }
                .thenBy { it.createdAt }
        )
    }

    fun tomorrowJalaliDate(todayJalali: String): String {
        val normalizedToday = normalizedTodayOrNull(todayJalali)
            ?: JalaliCalendarHelper.getCurrentJalaliDate().toString()
        val parsed = JalaliCalendarHelper.parseJalaliDate(normalizedToday)
            ?: JalaliCalendarHelper.getCurrentJalaliDate()
        return JalaliCalendarHelper.addDaysToJalaliDate(parsed, 1).toString()
    }
}
