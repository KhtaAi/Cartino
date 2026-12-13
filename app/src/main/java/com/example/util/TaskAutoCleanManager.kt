package com.example.util

import android.content.Context
import com.example.data.local.CartinoDatabase
import com.example.data.local.TaskDao
import com.example.data.model.TaskItem
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Automated housekeeping for completed tasks (off / keep last N / delete older than X days).
 *
 * Lock ordering invariant:
 * - Count-based pruning triggered by completion runs under
 *   `taskMutationMutex -> completionMutex -> autoCleanMutex` (or `completionMutex -> autoCleanMutex`
 *   from [TaskCompleteReceiver]).
 * - Age-based sweeping ([sweepByAge]) acquires ONLY [autoCleanMutex], never ViewModel or
 *   completion mutexes, preventing lock-order inversion cycles.
 */
object TaskAutoCleanManager {

    const val LOG_TAG = "TASK_AUTOCLEAN"
    const val DAY_MILLIS = 86_400_000L

    private val autoCleanMutex = Mutex()

    fun sanitizePolicy(
        mode: Int,
        value: Int,
        isSubtask: Boolean = false
    ): Pair<Int, Int> {
        if (isSubtask) return TaskItem.AUTO_CLEAN_OFF to 0
        return when (mode) {
            TaskItem.AUTO_CLEAN_COUNT ->
                if (value in TaskItem.MIN_AUTO_CLEAN_COUNT..TaskItem.MAX_AUTO_CLEAN_COUNT) {
                    TaskItem.AUTO_CLEAN_COUNT to value
                } else {
                    TaskItem.AUTO_CLEAN_OFF to 0
                }
            TaskItem.AUTO_CLEAN_AGE_DAYS ->
                if (value in TaskItem.MIN_AUTO_CLEAN_AGE_DAYS..TaskItem.MAX_AUTO_CLEAN_AGE_DAYS) {
                    TaskItem.AUTO_CLEAN_AGE_DAYS to value
                } else {
                    TaskItem.AUTO_CLEAN_OFF to 0
                }
            else -> TaskItem.AUTO_CLEAN_OFF to 0
        }
    }

    /**
     * Pure selector for count-based pruning: filters completed top-level tasks matching the same
     * series identity (`listId + title.trim() + recurrenceType`), sorts newest completed first,
     * and returns those strictly beyond [keepCount]. Active tasks (`completedAt == null`) and
     * subtasks are never selected.
     */
    fun selectExcessCompletedOccurrences(
        candidates: List<TaskItem>,
        anchorTask: TaskItem,
        keepCount: Int
    ): List<TaskItem> {
        if (keepCount !in TaskItem.MIN_AUTO_CLEAN_COUNT..TaskItem.MAX_AUTO_CLEAN_COUNT) {
            return emptyList()
        }
        val anchorTitle = anchorTask.title.trim()
        val series = candidates
            .filter { candidate ->
                candidate.parentTaskId == null &&
                    candidate.completedAt != null &&
                    candidate.listId == anchorTask.listId &&
                    candidate.recurrenceType == anchorTask.recurrenceType &&
                    candidate.title.trim() == anchorTitle
            }
            .sortedWith(
                compareByDescending<TaskItem> { it.completedAt ?: Long.MIN_VALUE }
                    .thenByDescending { it.updatedAt }
                    .thenByDescending { it.createdAt }
                    .thenByDescending { it.id }
            )
        if (series.size <= keepCount) return emptyList()
        return series.drop(keepCount)
    }

    /**
     * Pure selector for age-based sweeping: selects completed top-level tasks whose own valid
     * age policy (`AUTO_CLEAN_AGE_DAYS`) has `completedAt < nowMillis - days * DAY_MILLIS`.
     * Exact boundary (`completedAt == nowMillis - days * DAY_MILLIS`) is preserved.
     */
    fun selectExpiredByAgeTasks(
        tasks: List<TaskItem>,
        nowMillis: Long
    ): List<TaskItem> {
        return tasks.filter { task ->
            if (task.parentTaskId != null) return@filter false
            val completedAt = task.completedAt ?: return@filter false
            val (mode, days) = sanitizePolicy(
                mode = task.autoCleanMode,
                value = task.autoCleanValue,
                isSubtask = false
            )
            if (mode != TaskItem.AUTO_CLEAN_AGE_DAYS) return@filter false
            val cutoffMillis = nowMillis - days.toLong() * DAY_MILLIS
            completedAt < cutoffMillis
        }
    }

    suspend fun pruneByCount(
        context: Context,
        completedTask: TaskItem
    ): Int = autoCleanMutex.withLock {
        if (completedTask.isSubtask || !completedTask.isCompleted) return@withLock 0
        val (mode, keepCount) = sanitizePolicy(
            mode = completedTask.autoCleanMode,
            value = completedTask.autoCleanValue,
            isSubtask = false
        )
        if (mode != TaskItem.AUTO_CLEAN_COUNT) return@withLock 0

        val appContext = context.applicationContext
        val taskDao = CartinoDatabase.getDatabase(appContext).taskDao()
        val candidates = taskDao.getCompletedTopLevelTasksByListAndRecurrence(
            listId = completedTask.listId,
            recurrenceType = completedTask.recurrenceType
        )
        val toDelete = selectExcessCompletedOccurrences(
            candidates = candidates,
            anchorTask = completedTask,
            keepCount = keepCount
        )
        if (toDelete.isEmpty()) return@withLock 0

        val deletedCount = deleteCompletedTasksAndCleanup(
            appContext = appContext,
            taskDao = taskDao,
            tasksToDelete = toDelete
        )
        if (deletedCount > 0) {
            SyncLogger.log(
                LOG_TAG,
                "پاک‌سازی بر اساس تعداد: $deletedCount نمونه انجام‌شده قدیمی حذف شد (نگهداری $keepCount مورد اخیر)"
            )
        }
        deletedCount
    }

    suspend fun sweepByAge(
        context: Context,
        nowMillis: Long = System.currentTimeMillis()
    ): Int = autoCleanMutex.withLock {
        val appContext = context.applicationContext
        val taskDao = CartinoDatabase.getDatabase(appContext).taskDao()
        val candidates = taskDao.getCompletedTopLevelTasksByAutoCleanMode(TaskItem.AUTO_CLEAN_AGE_DAYS)
        val toDelete = selectExpiredByAgeTasks(candidates, nowMillis)
        if (toDelete.isEmpty()) return@withLock 0

        val deletedCount = deleteCompletedTasksAndCleanup(
            appContext = appContext,
            taskDao = taskDao,
            tasksToDelete = toDelete
        )
        if (deletedCount > 0) {
            SyncLogger.log(
                LOG_TAG,
                "پاک‌سازی زمانی: $deletedCount وظیفه انجام‌شده قدیمی‌تر از مهلت حذف شد"
            )
        }
        deletedCount
    }

    private suspend fun deleteCompletedTasksAndCleanup(
        appContext: Context,
        taskDao: TaskDao,
        tasksToDelete: List<TaskItem>
    ): Int {
        val candidateIds = tasksToDelete
            .filter { it.parentTaskId == null && it.completedAt != null }
            .map { it.id }
            .distinct()
        if (candidateIds.isEmpty()) return 0

        val deletedIds = taskDao.deleteCompletedTasksWithSubtasks(candidateIds)
        for (taskId in deletedIds) {
            TaskReminderManager.cancelTaskReminder(appContext, taskId)
            TaskReminderManager.clearTaskNotified(appContext, taskId)
        }
        return deletedIds.size
    }
}
