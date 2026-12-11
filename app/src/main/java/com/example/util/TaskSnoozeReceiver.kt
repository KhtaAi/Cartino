package com.example.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

class TaskSnoozeReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        if (intent.action != TaskSnoozeManager.ACTION_TASK_SNOOZE) return

        val taskId = intent.getStringExtra(TaskSnoozeManager.EXTRA_TASK_ID)
            ?.takeIf { it.isNotBlank() }
            ?: return
        val minutes = intent.getIntExtra(TaskSnoozeManager.EXTRA_SNOOZE_MINUTES, -1)
        if (minutes !in TaskSnoozeManager.MIN_SNOOZE_MINUTES..TaskSnoozeManager.MAX_SNOOZE_MINUTES) {
            return
        }

        val appContext = context.applicationContext
        val pendingResult: PendingResult? = goAsync()

        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                withTimeout(8_000L) {
                    val nowMillis = System.currentTimeMillis()
                    val target = TaskSnoozeManager.computeSnoozeTarget(
                        nowMillis = nowMillis,
                        minutes = minutes
                    )
                    TaskSnoozeManager.handleSnooze(
                        context = appContext,
                        taskId = taskId,
                        targetJalaliDate = target.dueDateJalali,
                        targetTimeMinutes = target.dueTimeMinutes,
                        nowMillis = nowMillis
                    )
                }
            } catch (e: Throwable) {
                SyncLogger.log("TASK_SNOOZE_RECEIVER", "خطا در تعویق وظیفه $taskId: ${e.message}")
            } finally {
                pendingResult?.finish()
            }
        }
    }
}
