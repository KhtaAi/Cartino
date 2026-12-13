package com.example.util

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.data.model.TaskItem
import com.example.data.model.TaskList
import java.util.Locale

object TaskNotificationManager {

    const val LEGACY_CHANNEL_ID = "cartino_task_due_channel"
    const val CHANNEL_ID = "task_due_reminders_v2"
    const val CHANNEL_NAME = "یادآور وظایف"
    const val EXTRA_FROM_TASK_NOTIFICATION = "from_task_notification"
    const val EXTRA_TASK_ID = "notification_task_id"
    const val EXTRA_SNOOZE_TASK_ID = "snooze_task_id"

    private const val NOTIFICATION_ID_OFFSET = 10_000
    const val TEST_NOTIFICATION_ID = 9_001

    fun notificationIdForTask(taskId: String): Int {
        return (taskId.hashCode() and 0x00FFFFFF) + NOTIFICATION_ID_OFFSET
    }

    fun createNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    ?: return

            // Remove legacy channel so system notification settings do not show duplicates
            runCatching {
                notificationManager.deleteNotificationChannel(LEGACY_CHANNEL_ID)
            }

            val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()

            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "اعلان‌های یادآوری زمان سررسید وظایف"
                setSound(soundUri, audioAttributes)
                enableVibration(true)
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    fun formatTaskNotificationBody(
        task: TaskItem,
        listName: String
    ): String {
        val safeListName = listName.trim().ifBlank { TaskList.DEFAULT_NAME }
        val normalizedDate = JalaliCalendarHelper.normalizeJalaliDate(task.dueDateJalali)
            ?.takeIf { it.isNotBlank() }
            ?: task.dueDateJalali.trim()
        val mins = task.dueTimeMinutes
        return if (mins != null && mins in 0..1439 && normalizedDate.isNotBlank()) {
            val formattedTime = String.format(Locale.US, "%02d:%02d", mins / 60, mins % 60)
            "$safeListName • \u2068$normalizedDate\u2069 • \u2068$formattedTime\u2069"
        } else if (normalizedDate.isNotBlank()) {
            "$safeListName • \u2068$normalizedDate\u2069"
        } else {
            safeListName
        }
    }

    fun sendTaskDueNotification(
        context: Context,
        task: TaskItem,
        listName: String = TaskList.DEFAULT_NAME
    ): Boolean {
        if (!TaskReminderManager.isRemindersEnabled(context)) return false
        if (task.isCompleted || task.isSubtask) return false
        val mins = TaskReminderManager.effectiveReminderMinutes(context, task) ?: return false
        if (mins !in 0..1439) return false
        if (!JalaliCalendarHelper.isValidJalaliDate(task.dueDateJalali)) return false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                return false
            }
        }
        val managerCompat = NotificationManagerCompat.from(context)
        if (!managerCompat.areNotificationsEnabled()) {
            return false
        }

        return try {
            createNotificationChannel(context)

            val notificationId = notificationIdForTask(task.id)
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_FROM_TASK_NOTIFICATION, true)
                putExtra(EXTRA_TASK_ID, task.id)
                putExtra(EXTRA_SNOOZE_TASK_ID, task.id)
            }

            val pendingIntent = PendingIntent.getActivity(
                context,
                notificationId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val bodyText = formatTaskNotificationBody(task, listName)
            val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(context.applicationInfo.icon)
                .setContentTitle(task.title)
                .setContentText(bodyText)
                .setStyle(NotificationCompat.BigTextStyle().bigText(bodyText))
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setSound(soundUri)
                .setDefaults(NotificationCompat.DEFAULT_VIBRATE or NotificationCompat.DEFAULT_LIGHTS)

            TaskCompletionManager.buildCompletePendingIntent(
                context = context,
                taskId = task.id
            )?.let { completeIntent ->
                builder.addAction(
                    NotificationCompat.Action.Builder(
                        android.R.drawable.checkbox_on_background,
                        TaskCompletionManager.COMPLETE_ACTION_LABEL,
                        completeIntent
                    ).build()
                )
            }

            TaskSnoozeManager.getQuickOptions(context)
                .take((TaskSnoozeManager.MAX_NOTIFICATION_ACTIONS - 1).coerceAtLeast(0))
                .forEach { minutes ->
                    val actionIntent = TaskSnoozeManager.buildSnoozePendingIntent(
                        context = context,
                        taskId = task.id,
                        minutes = minutes
                    )
                    if (actionIntent != null) {
                        val actionLabel = TaskSnoozeManager.formatSnoozeDurationLabel(minutes)
                        builder.addAction(
                            NotificationCompat.Action.Builder(
                                android.R.drawable.ic_popup_reminder,
                                actionLabel,
                                actionIntent
                            ).build()
                        )
                    }
                }

            managerCompat.notify(notificationId, builder.build())
            true
        } catch (e: Throwable) {
            SyncLogger.log("TASK_NOTIF", "خطا در ارسال اعلان وظیفه: ${e.message}")
            false
        }
    }

    fun cancelTaskNotification(context: Context, taskId: String) {
        if (taskId.isBlank()) return
        runCatching {
            NotificationManagerCompat.from(context).cancel(notificationIdForTask(taskId))
        }
    }

    fun sendTestNotification(context: Context): Boolean {
        if (!ReminderReliabilityHelper.areNotificationsEnabled(context)) {
            return false
        }

        return try {
            createNotificationChannel(context)

            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_FROM_TASK_NOTIFICATION, true)
            }

            val pendingIntent = PendingIntent.getActivity(
                context,
                TEST_NOTIFICATION_ID,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val title = "اعلان آزمایشی Cartino"
            val bodyText = "اگر این اعلان را با صدا می‌بینید، یادآورها درست کار می‌کنند"
            val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)

            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(context.applicationInfo.icon)
                .setContentTitle(title)
                .setContentText(bodyText)
                .setStyle(NotificationCompat.BigTextStyle().bigText(bodyText))
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setSound(soundUri)
                .setDefaults(NotificationCompat.DEFAULT_VIBRATE or NotificationCompat.DEFAULT_LIGHTS)

            NotificationManagerCompat.from(context).notify(TEST_NOTIFICATION_ID, builder.build())
            true
        } catch (e: Throwable) {
            SyncLogger.log("TASK_NOTIF", "خطا در ارسال اعلان آزمایشی: ${e.message}")
            false
        }
    }
}
