package com.example.util

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.data.local.CartinoDatabase
import com.example.data.model.TaskList

class TaskDueWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        return try {
            if (!TaskReminderManager.isRemindersEnabled(applicationContext)) {
                return Result.success()
            }

            val db = CartinoDatabase.getDatabase(applicationContext)
            val taskDao = db.taskDao()
            val targetTaskId = inputData.getString(KEY_TASK_ID)?.takeIf { it.isNotBlank() }

            if (targetTaskId != null) {
                val task = taskDao.getTaskById(targetTaskId)
                if (task == null ||
                    task.isCompleted ||
                    task.isSubtask ||
                    task.dueTimeMinutes == null ||
                    task.dueTimeMinutes !in 0..1439 ||
                    TaskReminderManager.isTaskNotified(applicationContext, task.id)
                ) {
                    return Result.success()
                }

                val listName = taskDao.getTaskListById(task.listId)?.name ?: TaskList.DEFAULT_NAME
                val sent = TaskNotificationManager.sendTaskDueNotification(
                    context = applicationContext,
                    task = task,
                    listName = listName
                )
                if (sent) {
                    TaskReminderManager.markTaskNotified(applicationContext, task.id)
                }
                Result.success()
            } else {
                val tasks = taskDao.getAllTasksList()
                val listsById = taskDao.getAllTaskListsList().associate { it.id to it.name }
                TaskReminderManager.runCatchupAndReschedule(
                    context = applicationContext,
                    tasks = tasks,
                    listNamesById = listsById
                )
                Result.success()
            }
        } catch (e: Throwable) {
            SyncLogger.log("TASK_REMINDER_WORKER", "خطا در کارگر یادآور وظایف: ${e.message}")
            Result.retry()
        }
    }

    companion object {
        const val KEY_TASK_ID = "task_id"
    }
}
