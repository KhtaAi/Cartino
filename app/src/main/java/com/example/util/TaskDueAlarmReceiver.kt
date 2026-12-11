package com.example.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

class TaskDueAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        if (intent.action != TaskReminderManager.ACTION_TASK_DUE) return

        val taskId = intent.getStringExtra(TaskReminderManager.EXTRA_TASK_ID)
            ?.takeIf { it.isNotBlank() }
            ?: return

        val appContext = context.applicationContext
        val pendingResult: PendingResult? = goAsync()

        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                withTimeout(8_000L) {
                    TaskReminderManager.handleAlarmFire(appContext, taskId)
                }
            } catch (e: Throwable) {
                SyncLogger.log("TASK_ALARM_RECEIVER", "خطا در اجرای آلارم وظیفه $taskId: ${e.message}")
            } finally {
                pendingResult?.finish()
            }
        }
    }
}
