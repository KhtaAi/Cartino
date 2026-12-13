package com.example.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

class TaskCompleteReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        if (intent.action != TaskCompletionManager.ACTION_TASK_COMPLETE) return

        val taskId = intent.getStringExtra(TaskCompletionManager.EXTRA_TASK_ID)
            ?.takeIf { it.isNotBlank() }
            ?: return

        val appContext = context.applicationContext
        val pendingResult: PendingResult? = goAsync()

        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                withTimeout(8_000L) {
                    TaskCompletionManager.completeTaskFromNotificationAction(
                        context = appContext,
                        taskId = taskId
                    )
                }
            } catch (e: Throwable) {
                SyncLogger.log("TASK_COMPLETE_RECEIVER", "خطا در تکمیل وظیفه $taskId: ${e.message}")
            } finally {
                pendingResult?.finish()
            }
        }
    }
}
