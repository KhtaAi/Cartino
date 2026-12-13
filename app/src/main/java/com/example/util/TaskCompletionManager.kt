package com.example.util

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.example.data.local.CartinoDatabase
import com.example.data.model.TaskItem
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * Shared, ViewModel-independent core for task completion (including recurring next-occurrence
 * generation and reminder synchronization).
 *
 * Lock ordering invariant: whenever [CartinoViewModel] calls into [TaskCompletionManager],
 * `taskMutationMutex` MUST be acquired before [completionMutex]. [TaskCompletionManager] never
 * acquires any ViewModel mutex, preventing lock-order inversion deadlocks.
 */
object TaskCompletionManager {

    const val ACTION_TASK_COMPLETE = "com.aistudio.cartino.app.ACTION_TASK_COMPLETE"
    const val EXTRA_TASK_ID = "task_id"
    const val COMPLETE_ACTION_LABEL = "انجام شد"

    // Disjoint positive 31-bit range [0x20000000..0x3FFFFFFF]:
    // - Notification/Alarm IDs occupy [10_000..16_787_215] (0x00002710..0x0100270F)
    // - Snooze action PendingIntents occupy [0x40000000..0x7FFFFFFF]
    private const val COMPLETE_REQUEST_CODE_PREFIX_BIT = 0x20000000

    private val completionMutex = Mutex()

    fun completeRequestCode(taskId: String): Int {
        return (taskId.hashCode() and 0x1FFFFFFF) or COMPLETE_REQUEST_CODE_PREFIX_BIT
    }

    fun buildCompleteIntent(context: Context, taskId: String): Intent {
        return Intent(context.applicationContext, TaskCompleteReceiver::class.java).apply {
            action = ACTION_TASK_COMPLETE
            putExtra(EXTRA_TASK_ID, taskId)
        }
    }

    fun buildCompletePendingIntent(
        context: Context,
        taskId: String,
        flags: Int = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    ): PendingIntent? {
        if (taskId.isBlank()) return null
        return runCatching {
            PendingIntent.getBroadcast(
                context.applicationContext,
                completeRequestCode(taskId),
                buildCompleteIntent(context, taskId),
                flags
            )
        }.getOrNull()
    }

    suspend fun toggleTaskCompletion(
        context: Context,
        taskId: String,
        todayJalali: String = JalaliCalendarHelper.getCurrentJalaliDate().toString()
    ): Pair<TaskItem, TaskItem?>? = completionMutex.withLock {
        toggleTaskCompletionLocked(
            appContext = context.applicationContext,
            taskId = taskId,
            todayJalali = todayJalali
        )
    }

    /**
     * Complete-only entry point for notification quick action ([TaskCompleteReceiver]).
     * Guards against missing, already-completed, or subtask items: never uncompletes or mutates
     * an ineligible item, only dismissing any stale notification for [taskId].
     */
    suspend fun completeTaskFromNotificationAction(
        context: Context,
        taskId: String,
        todayJalali: String = JalaliCalendarHelper.getCurrentJalaliDate().toString()
    ): Pair<TaskItem, TaskItem?>? = completionMutex.withLock {
        if (taskId.isBlank()) return@withLock null
        val appContext = context.applicationContext
        val taskDao = CartinoDatabase.getDatabase(appContext).taskDao()
        val existing = taskDao.getTaskById(taskId)
        if (existing == null || existing.isCompleted || existing.isSubtask) {
            TaskNotificationManager.cancelTaskNotification(appContext, taskId)
            return@withLock null
        }
        toggleTaskCompletionLocked(
            appContext = appContext,
            taskId = taskId,
            todayJalali = todayJalali
        )
    }

    private suspend fun toggleTaskCompletionLocked(
        appContext: Context,
        taskId: String,
        todayJalali: String
    ): Pair<TaskItem, TaskItem?>? {
        val taskDao = CartinoDatabase.getDatabase(appContext).taskDao()
        val existing = taskDao.getTaskById(taskId) ?: return null
        val now = System.currentTimeMillis()
        val wasCompleted = existing.completedAt != null
        val toggled = existing.copy(
            completedAt = if (wasCompleted) null else now,
            updatedAt = now
        )

        var createdNextParent: TaskItem? = null
        var createdNextSubtasks: List<TaskItem> = emptyList()

        if (!wasCompleted &&
            existing.parentTaskId == null &&
            existing.recurrenceType != TaskItem.RECURRENCE_NONE &&
            JalaliCalendarHelper.isValidJalaliDate(existing.dueDateJalali)
        ) {
            val nextDue = TaskRecurrenceManager.calculateNextDueDate(
                completedDueDateJalali = existing.dueDateJalali,
                recurrenceType = existing.recurrenceType,
                recurrenceInterval = existing.recurrenceInterval,
                todayJalali = todayJalali
            )
            if (nextDue != null) {
                val listTasks = taskDao.getTasksListByListId(existing.listId)
                val duplicateExists = listTasks.any { candidate ->
                    candidate.id != existing.id &&
                        candidate.parentTaskId == null &&
                        candidate.completedAt == null &&
                        candidate.title.trim() == existing.title.trim() &&
                        candidate.recurrenceType == existing.recurrenceType &&
                        candidate.dueDateJalali == nextDue
                }
                if (!duplicateExists) {
                    val (inheritedAutoCleanMode, inheritedAutoCleanValue) =
                        TaskAutoCleanManager.sanitizePolicy(
                            mode = existing.autoCleanMode,
                            value = existing.autoCleanValue,
                            isSubtask = false
                        )
                    val nextSortOrder = listTasks.count { it.parentTaskId == null }
                    val nextParentId = UUID.randomUUID().toString()
                    createdNextParent = TaskItem(
                        id = nextParentId,
                        listId = existing.listId,
                        parentTaskId = null,
                        title = existing.title,
                        details = existing.details,
                        dueDateJalali = nextDue,
                        dueTimeMinutes = existing.dueTimeMinutes,
                        completedAt = null,
                        sortOrder = nextSortOrder,
                        recurrenceType = existing.recurrenceType,
                        recurrenceInterval = existing.recurrenceInterval.coerceAtLeast(1),
                        createdAt = now,
                        updatedAt = now,
                        autoCleanMode = inheritedAutoCleanMode,
                        autoCleanValue = inheritedAutoCleanValue
                    )
                    val existingSubtasks = taskDao.getSubtasksListByParentId(existing.id)
                        .sortedWith(compareBy<TaskItem> { it.sortOrder }.thenBy { it.createdAt })
                    createdNextSubtasks = existingSubtasks.mapIndexed { index, sub ->
                        TaskItem(
                            id = UUID.randomUUID().toString(),
                            listId = existing.listId,
                            parentTaskId = nextParentId,
                            title = sub.title,
                            details = "",
                            dueDateJalali = "",
                            dueTimeMinutes = null,
                            completedAt = null,
                            sortOrder = index,
                            recurrenceType = TaskItem.RECURRENCE_NONE,
                            recurrenceInterval = 1,
                            createdAt = now,
                            updatedAt = now,
                            autoCleanMode = TaskItem.AUTO_CLEAN_OFF,
                            autoCleanValue = 0
                        )
                    }
                }
            }
        }

        taskDao.completeTaskAndInsertNextOccurrence(
            completedTask = toggled,
            nextParentTask = createdNextParent,
            nextSubtasks = createdNextSubtasks
        )

        if (toggled.isCompleted) {
            TaskReminderManager.cancelTaskReminder(appContext, toggled.id)
            TaskReminderManager.clearTaskNotified(appContext, toggled.id)
            if (createdNextParent != null &&
                TaskReminderManager.effectiveReminderMinutes(appContext, createdNextParent) != null &&
                TaskReminderManager.isRemindersEnabled(appContext)
            ) {
                TaskReminderManager.clearTaskNotified(appContext, createdNextParent.id)
                TaskReminderManager.scheduleTaskReminder(appContext, createdNextParent)
            }
            if (!toggled.isSubtask && toggled.autoCleanMode == TaskItem.AUTO_CLEAN_COUNT) {
                TaskAutoCleanManager.pruneByCount(appContext, toggled)
            }
        } else {
            TaskReminderManager.clearTaskNotified(appContext, toggled.id)
            if (!toggled.isSubtask &&
                TaskReminderManager.effectiveReminderMinutes(appContext, toggled) != null &&
                TaskReminderManager.isRemindersEnabled(appContext)
            ) {
                TaskReminderManager.scheduleTaskReminder(appContext, toggled)
            }
        }

        return toggled to createdNextParent
    }
}
