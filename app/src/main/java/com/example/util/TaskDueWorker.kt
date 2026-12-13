package com.example.util

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.WorkerParameters
import com.example.data.local.CartinoDatabase

class TaskDueWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = executeDoWork(applicationContext, inputData)

    companion object {
        const val KEY_TASK_ID = "task_id"

        internal suspend fun executeDoWork(appContext: Context, inputData: Data = Data.EMPTY): Result {
            return try {
                val targetTaskId = inputData.getString(KEY_TASK_ID)?.takeIf { it.isNotBlank() }

                if (targetTaskId == null) {
                    TaskAutoCleanManager.sweepByAge(appContext)
                }

                if (!TaskReminderManager.isRemindersEnabled(appContext)) {
                    return Result.success()
                }

                if (targetTaskId != null) {
                    // Legacy fallback path for any pre-migration one-time work
                    TaskReminderManager.handleAlarmFire(appContext, targetTaskId)
                    Result.success()
                } else {
                    val taskDao = CartinoDatabase.getDatabase(appContext).taskDao()
                    val tasks = taskDao.getAllTasksList()
                    val listsById = taskDao.getAllTaskListsList().associate { it.id to it.name }
                    TaskReminderManager.runCatchupAndReschedule(
                        context = appContext,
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
    }
}
