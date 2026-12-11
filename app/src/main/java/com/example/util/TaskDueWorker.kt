package com.example.util

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.data.local.CartinoDatabase

class TaskDueWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        return try {
            if (!TaskReminderManager.isRemindersEnabled(applicationContext)) {
                return Result.success()
            }

            val targetTaskId = inputData.getString(KEY_TASK_ID)?.takeIf { it.isNotBlank() }

            if (targetTaskId != null) {
                // Legacy fallback path for any pre-migration one-time work
                TaskReminderManager.handleAlarmFire(applicationContext, targetTaskId)
                Result.success()
            } else {
                val taskDao = CartinoDatabase.getDatabase(applicationContext).taskDao()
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
