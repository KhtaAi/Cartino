package com.example.util

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.data.model.TaskItem
import com.example.data.model.TaskList
import java.util.TimeZone
import java.util.concurrent.TimeUnit

object TaskReminderManager {

    const val PREFS_NAME = "cartino_prefs"
    const val KEY_TASK_REMINDERS_ENABLED = "task_reminders_enabled"
    const val KEY_TASK_NOTIFIED_PREFIX = "task_notified_"
    const val UNIQUE_WORK_PREFIX = "task_due_"
    const val CATCHUP_UNIQUE_WORK_NAME = "task_due_catchup"
    const val WORK_TAG_TASK_DUE = "cartino_task_due_work"

    private fun getPrefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun uniqueWorkName(taskId: String): String = "$UNIQUE_WORK_PREFIX$taskId"

    fun isRemindersEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_TASK_REMINDERS_ENABLED, true)
    }

    fun setRemindersEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_TASK_REMINDERS_ENABLED, enabled).commit()
    }

    fun isTaskNotified(context: Context, taskId: String): Boolean {
        if (taskId.isBlank()) return false
        return getPrefs(context).getBoolean("$KEY_TASK_NOTIFIED_PREFIX$taskId", false)
    }

    fun markTaskNotified(context: Context, taskId: String) {
        if (taskId.isBlank()) return
        getPrefs(context).edit().putBoolean("$KEY_TASK_NOTIFIED_PREFIX$taskId", true).commit()
    }

    fun clearTaskNotified(context: Context, taskId: String) {
        if (taskId.isBlank()) return
        getPrefs(context).edit().remove("$KEY_TASK_NOTIFIED_PREFIX$taskId").commit()
    }

    /**
     * Converts a Jalali date (`yyyy/MM/dd`) and minute-of-day (`0..1439`) to epoch milliseconds
     * in [timeZone]. Returns `null` for date-only tasks (`dueTimeMinutes == null`) or invalid inputs.
     */
    fun calculateDueEpochMillis(
        dueDateJalali: String,
        dueTimeMinutes: Int?,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long? {
        if (dueTimeMinutes == null || dueTimeMinutes !in 0..1439) return null
        val parsed = JalaliCalendarHelper.parseJalaliDate(dueDateJalali) ?: return null
        val hour = dueTimeMinutes / 60
        val minute = dueTimeMinutes % 60
        return JalaliCalendarHelper.jalaliToEpochMillis(
            jy = parsed.year,
            jm = parsed.month,
            jd = parsed.day,
            hour = hour,
            minute = minute,
            timeZone = timeZone
        )
    }

    /**
     * Pure selector for catch-up reminders: active, top-level, timed tasks whose due timestamp
     * is `<= nowMillis` and have not yet been marked notified.
     */
    fun selectDueCatchupTasks(
        tasks: List<TaskItem>,
        nowMillis: Long,
        isAlreadyNotified: (String) -> Boolean,
        timeZone: TimeZone = TimeZone.getDefault()
    ): List<TaskItem> {
        return tasks.mapNotNull { task ->
            if (task.isCompleted || task.isSubtask) return@mapNotNull null
            if (isAlreadyNotified(task.id)) return@mapNotNull null
            val dueMillis = calculateDueEpochMillis(
                dueDateJalali = task.dueDateJalali,
                dueTimeMinutes = task.dueTimeMinutes,
                timeZone = timeZone
            ) ?: return@mapNotNull null
            if (dueMillis <= nowMillis) task to dueMillis else null
        }
            .sortedBy { it.second }
            .map { it.first }
    }

    fun selectDueCatchupTasks(
        context: Context,
        tasks: List<TaskItem>,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): List<TaskItem> {
        return selectDueCatchupTasks(
            tasks = tasks,
            nowMillis = nowMillis,
            isAlreadyNotified = { taskId -> isTaskNotified(context, taskId) },
            timeZone = timeZone
        )
    }

    /**
     * Schedules a unique WorkManager [OneTimeWorkRequest] named `task_due_{id}` if [task] is
     * active, top-level, timed, reminders are enabled, not already notified, and due in the future.
     * Otherwise cancels any pending work for [task.id] and returns `false`.
     */
    fun scheduleTaskReminder(
        context: Context,
        task: TaskItem,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): Boolean {
        if (!isRemindersEnabled(context) ||
            task.isCompleted ||
            task.isSubtask
        ) {
            cancelTaskReminder(context, task.id)
            return false
        }
        if (isTaskNotified(context, task.id)) {
            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .cancelUniqueWork(uniqueWorkName(task.id))
            }
            return false
        }

        val dueMillis = calculateDueEpochMillis(
            dueDateJalali = task.dueDateJalali,
            dueTimeMinutes = task.dueTimeMinutes,
            timeZone = timeZone
        )
        if (dueMillis == null) {
            cancelTaskReminder(context, task.id)
            return false
        }
        if (dueMillis <= nowMillis) {
            runCatching {
                WorkManager.getInstance(context.applicationContext)
                    .cancelUniqueWork(uniqueWorkName(task.id))
            }
            return false
        }

        val initialDelayMs = (dueMillis - nowMillis).coerceAtLeast(0L)
        return try {
            val request = OneTimeWorkRequestBuilder<TaskDueWorker>()
                .setInitialDelay(initialDelayMs, TimeUnit.MILLISECONDS)
                .addTag(WORK_TAG_TASK_DUE)
                .setInputData(workDataOf(TaskDueWorker.KEY_TASK_ID to task.id))
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                uniqueWorkName(task.id),
                ExistingWorkPolicy.REPLACE,
                request
            )
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun cancelTaskReminder(context: Context, taskId: String) {
        if (taskId.isBlank()) return
        runCatching {
            WorkManager.getInstance(context.applicationContext)
                .cancelUniqueWork(uniqueWorkName(taskId))
        }
        TaskNotificationManager.cancelTaskNotification(context, taskId)
    }

    fun cancelAllTaskReminders(context: Context, taskIds: List<String> = emptyList()) {
        runCatching {
            val workManager = WorkManager.getInstance(context.applicationContext)
            workManager.cancelAllWorkByTag(WORK_TAG_TASK_DUE)
            taskIds.forEach { id ->
                if (id.isNotBlank()) {
                    workManager.cancelUniqueWork(uniqueWorkName(id))
                }
            }
        }
        taskIds.forEach { id ->
            TaskNotificationManager.cancelTaskNotification(context, id)
        }
    }

    fun rescheduleAllFutureReminders(
        context: Context,
        tasks: List<TaskItem>,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ) {
        if (!isRemindersEnabled(context)) {
            cancelAllTaskReminders(context, tasks.map { it.id })
            return
        }
        tasks.forEach { task ->
            if (task.isCompleted || task.isSubtask || task.dueTimeMinutes == null) {
                cancelTaskReminder(context, task.id)
            } else if (!isTaskNotified(context, task.id)) {
                val dueMillis = calculateDueEpochMillis(task.dueDateJalali, task.dueTimeMinutes, timeZone)
                if (dueMillis != null && dueMillis > nowMillis) {
                    scheduleTaskReminder(context, task, nowMillis, timeZone)
                }
            }
        }
    }

    fun runCatchupAndReschedule(
        context: Context,
        tasks: List<TaskItem>,
        listNamesById: Map<String, String>,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): Int {
        if (!isRemindersEnabled(context)) {
            cancelAllTaskReminders(context, tasks.map { it.id })
            return 0
        }

        val dueCatchup = selectDueCatchupTasks(
            context = context,
            tasks = tasks,
            nowMillis = nowMillis,
            timeZone = timeZone
        )
        var sentCount = 0
        dueCatchup.forEach { task ->
            val listName = listNamesById[task.listId] ?: TaskList.DEFAULT_NAME
            val sent = TaskNotificationManager.sendTaskDueNotification(
                context = context,
                task = task,
                listName = listName
            )
            if (sent) {
                markTaskNotified(context, task.id)
                sentCount++
            }
        }

        rescheduleAllFutureReminders(
            context = context,
            tasks = tasks,
            nowMillis = nowMillis,
            timeZone = timeZone
        )
        return sentCount
    }

    fun ensureCatchupPeriodicWork(context: Context) {
        runCatching {
            val request = PeriodicWorkRequestBuilder<TaskDueWorker>(24, TimeUnit.HOURS).build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                CATCHUP_UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
