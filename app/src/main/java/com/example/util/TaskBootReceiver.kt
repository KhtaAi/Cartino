package com.example.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

class TaskBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        if (intent.action !in SUPPORTED_ACTIONS) return

        val appContext = context.applicationContext
        val pendingResult: PendingResult? = goAsync()

        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                withTimeout(8_000L) {
                    handleBootOrUpdate(appContext)
                }
            } catch (e: Throwable) {
                SyncLogger.log("TASK_BOOT_RECEIVER", "خطا در باززمان‌بندی پس از بوت/به‌روزرسانی: ${e.message}")
            } finally {
                pendingResult?.finish()
            }
        }
    }

    companion object {
        private val SUPPORTED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON"
        )

        internal suspend fun handleBootOrUpdate(context: Context) {
            val appContext = context.applicationContext
            TaskReminderManager.rescheduleAllFutureAlarms(appContext)
            TaskReminderManager.runMissedCatchupNotificationsFromDb(appContext)
            TaskReminderManager.ensureCatchupPeriodicWork(appContext)
        }
    }
}
