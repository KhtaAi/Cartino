package com.example.util

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.example.data.local.CartinoDatabase
import com.example.data.model.TaskItem
import com.example.data.model.TaskList
import java.util.TimeZone
import java.util.concurrent.TimeUnit

object TaskReminderManager {

    const val PREFS_NAME = "cartino_prefs"
    const val KEY_TASK_REMINDERS_ENABLED = "task_reminders_enabled"
    const val KEY_DEFAULT_REMINDER_ENABLED = "task_default_reminder_enabled"
    const val KEY_DEFAULT_REMINDER_MINUTES = "task_default_reminder_minutes"
    const val DEFAULT_REMINDER_ENABLED = true
    const val DEFAULT_REMINDER_MINUTES = 540
    const val KEY_TASK_NOTIFIED_PREFIX = "task_notified_"
    const val UNIQUE_WORK_PREFIX = "task_due_"
    const val CATCHUP_UNIQUE_WORK_NAME = "task_due_catchup"
    const val WORK_TAG_TASK_DUE = "cartino_task_due_work"
    const val ACTION_TASK_DUE = "com.aistudio.cartino.app.ACTION_TASK_DUE"
    const val EXTRA_TASK_ID = "task_id"

    private fun getPrefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun uniqueWorkName(taskId: String): String = "$UNIQUE_WORK_PREFIX$taskId"

    fun alarmRequestCode(taskId: String): Int = TaskNotificationManager.notificationIdForTask(taskId)

    fun buildAlarmIntent(context: Context, taskId: String): Intent {
        return Intent(context.applicationContext, TaskDueAlarmReceiver::class.java).apply {
            action = ACTION_TASK_DUE
            putExtra(EXTRA_TASK_ID, taskId)
        }
    }

    internal fun buildAlarmPendingIntent(
        context: Context,
        taskId: String,
        flags: Int = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    ): PendingIntent? {
        if (taskId.isBlank()) return null
        return runCatching {
            PendingIntent.getBroadcast(
                context.applicationContext,
                alarmRequestCode(taskId),
                buildAlarmIntent(context, taskId),
                flags
            )
        }.getOrNull()
    }

    fun isRemindersEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_TASK_REMINDERS_ENABLED, true)
    }

    fun setRemindersEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_TASK_REMINDERS_ENABLED, enabled).commit()
    }

    fun isDefaultReminderEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_DEFAULT_REMINDER_ENABLED, DEFAULT_REMINDER_ENABLED)
    }

    fun setDefaultReminderEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_DEFAULT_REMINDER_ENABLED, enabled).commit()
    }

    fun getDefaultReminderMinutes(context: Context): Int {
        val raw = getPrefs(context).getInt(KEY_DEFAULT_REMINDER_MINUTES, DEFAULT_REMINDER_MINUTES)
        return raw.coerceIn(0, 1439)
    }

    fun setDefaultReminderMinutes(context: Context, minutes: Int): Int {
        val clamped = minutes.coerceIn(0, 1439)
        getPrefs(context).edit().putInt(KEY_DEFAULT_REMINDER_MINUTES, clamped).commit()
        return clamped
    }

    fun formatMinutesOfDay(minutes: Int): String {
        val clamped = minutes.coerceIn(0, 1439)
        return String.format(java.util.Locale.US, "%02d:%02d", clamped / 60, clamped % 60)
    }

    /**
     * Pure helper returning the effective reminder minute-of-day (`0..1439`) for [task]:
     * - If [task.dueTimeMinutes] is present, returns it when in `0..1439` (else `null`).
     * - If [task.dueTimeMinutes] is `null` and [defaultReminderEnabled] is `true`, returns
     *   [defaultReminderMinutes] clamped to `0..1439`.
     * - If [task.dueTimeMinutes] is `null` and [defaultReminderEnabled] is `false`, returns `null`.
     */
    fun effectiveReminderMinutes(
        task: TaskItem,
        defaultReminderEnabled: Boolean,
        defaultReminderMinutes: Int
    ): Int? {
        val explicit = task.dueTimeMinutes
        if (explicit != null) {
            return explicit.takeIf { it in 0..1439 }
        }
        if (!defaultReminderEnabled) return null
        return defaultReminderMinutes.coerceIn(0, 1439)
    }

    fun effectiveReminderMinutes(context: Context, task: TaskItem): Int? {
        val appContext = context.applicationContext
        return effectiveReminderMinutes(
            task = task,
            defaultReminderEnabled = isDefaultReminderEnabled(appContext),
            defaultReminderMinutes = getDefaultReminderMinutes(appContext)
        )
    }

    fun isTaskNotified(context: Context, taskId: String): Boolean {
        if (taskId.isBlank()) return false
        return getPrefs(context).getBoolean("$KEY_TASK_NOTIFIED_PREFIX$taskId", false)
    }

    fun markTaskNotified(context: Context, taskId: String) {
        if (taskId.isBlank()) return
        getPrefs(context).edit().putBoolean("$KEY_TASK_NOTIFIED_PREFIX$taskId", true).commit()
    }

    fun clearTaskNotified(context: Context, taskId: String) {
        if (taskId.isBlank()) return
        getPrefs(context).edit().remove("$KEY_TASK_NOTIFIED_PREFIX$taskId").commit()
    }

    /**
     * Converts a Jalali date (`yyyy/MM/dd`) and minute-of-day (`0..1439`) to epoch milliseconds
     * in [timeZone]. Returns `null` for date-only tasks (`dueTimeMinutes == null`) or invalid inputs.
     */
    fun calculateDueEpochMillis(
        dueDateJalali: String,
        dueTimeMinutes: Int?,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long? {
        if (dueTimeMinutes == null || dueTimeMinutes !in 0..1439) return null
        val parsed = JalaliCalendarHelper.parseJalaliDate(dueDateJalali) ?: return null
        val hour = dueTimeMinutes / 60
        val minute = dueTimeMinutes % 60
        return JalaliCalendarHelper.jalaliToEpochMillis(
            jy = parsed.year,
            jm = parsed.month,
            jd = parsed.day,
            hour = hour,
            minute = minute,
            timeZone = timeZone
        )
    }

    /**
     * Pure selector for catch-up reminders: active, top-level tasks with an effective reminder time
     * whose due timestamp is `<= nowMillis` and have not yet been marked notified.
     */
    fun selectDueCatchupTasks(
        tasks: List<TaskItem>,
        nowMillis: Long,
        isAlreadyNotified: (String) -> Boolean,
        timeZone: TimeZone = TimeZone.getDefault(),
        defaultReminderEnabled: Boolean = DEFAULT_REMINDER_ENABLED,
        defaultReminderMinutes: Int = DEFAULT_REMINDER_MINUTES
    ): List<TaskItem> {
        return tasks.mapNotNull { task ->
            if (task.isCompleted || task.isSubtask) return@mapNotNull null
            if (isAlreadyNotified(task.id)) return@mapNotNull null
            val effectiveMinutes = effectiveReminderMinutes(
                task = task,
                defaultReminderEnabled = defaultReminderEnabled,
                defaultReminderMinutes = defaultReminderMinutes
            ) ?: return@mapNotNull null
            val dueMillis = calculateDueEpochMillis(
                dueDateJalali = task.dueDateJalali,
                dueTimeMinutes = effectiveMinutes,
                timeZone = timeZone
            ) ?: return@mapNotNull null
            if (dueMillis <= nowMillis) task to dueMillis else null
        }
            .sortedBy { it.second }
            .map { it.first }
    }

    fun selectDueCatchupTasks(
        context: Context,
        tasks: List<TaskItem>,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): List<TaskItem> {
        val appContext = context.applicationContext
        return selectDueCatchupTasks(
            tasks = tasks,
            nowMillis = nowMillis,
            isAlreadyNotified = { taskId -> isTaskNotified(appContext, taskId) },
            timeZone = timeZone,
            defaultReminderEnabled = isDefaultReminderEnabled(appContext),
            defaultReminderMinutes = getDefaultReminderMinutes(appContext)
        )
    }

    private fun cancelAlarmOnly(context: Context, taskId: String) {
        if (taskId.isBlank()) return
        val appContext = context.applicationContext
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        val existingPi = buildAlarmPendingIntent(
            context = appContext,
            taskId = taskId,
            flags = PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (existingPi != null) {
            runCatching { alarmManager?.cancel(existingPi) }
            runCatching { existingPi.cancel() }
        }
    }

    internal fun cancelLegacyOneTimeWork(context: Context, taskId: String) {
        if (taskId.isBlank()) return
        runCatching {
            WorkManager.getInstance(context.applicationContext)
                .cancelUniqueWork(uniqueWorkName(taskId))
        }
    }

    internal fun cancelAllLegacyOneTimeWorks(context: Context, taskIds: List<String> = emptyList()) {
        runCatching {
            val workManager = WorkManager.getInstance(context.applicationContext)
            workManager.cancelAllWorkByTag(WORK_TAG_TASK_DUE)
            taskIds.forEach { id ->
                if (id.isNotBlank()) {
                    workManager.cancelUniqueWork(uniqueWorkName(id))
                }
            }
        }
    }

    private fun cancelPendingAlarmAndLegacyWork(context: Context, taskId: String) {
        cancelAlarmOnly(context, taskId)
        cancelLegacyOneTimeWork(context, taskId)
    }

    /**
     * Schedules a precise RTC_WAKEUP alarm via [AlarmManager] (`setExactAndAllowWhileIdle` when
     * exact alarms are allowed, or `setAndAllowWhileIdle` fallback on API 31+ when exact alarm
     * access is revoked) if [task] is active, top-level, timed, reminders are enabled, not already
     * notified, and due in the future. Otherwise cancels any pending alarm/work and returns `false`.
     */
    fun scheduleTaskReminder(
        context: Context,
        task: TaskItem,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): Boolean {
        val appContext = context.applicationContext
        if (!isRemindersEnabled(appContext) ||
            task.isCompleted ||
            task.isSubtask
        ) {
            cancelTaskReminder(appContext, task.id)
            return false
        }
        if (isTaskNotified(appContext, task.id)) {
            cancelPendingAlarmAndLegacyWork(appContext, task.id)
            return false
        }

        val effectiveMinutes = effectiveReminderMinutes(appContext, task)
        val dueMillis = calculateDueEpochMillis(
            dueDateJalali = task.dueDateJalali,
            dueTimeMinutes = effectiveMinutes,
            timeZone = timeZone
        )
        if (dueMillis == null) {
            cancelTaskReminder(appContext, task.id)
            return false
        }
        if (dueMillis <= nowMillis) {
            cancelPendingAlarmAndLegacyWork(appContext, task.id)
            return false
        }

        cancelLegacyOneTimeWork(appContext, task.id)

        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            ?: return false
        val pendingIntent = buildAlarmPendingIntent(
            context = appContext,
            taskId = task.id,
            flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        ) ?: return false

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (alarmManager.canScheduleExactAlarms()) {
                    alarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        dueMillis,
                        pendingIntent
                    )
                } else {
                    SyncLogger.log(
                        "TASK_REMINDER",
                        "مجوز آلارم دقیق فعال نیست؛ استفاده از زمان‌بندی غیردقیق برای وظیفه ${task.id}"
                    )
                    alarmManager.setAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        dueMillis,
                        pendingIntent
                    )
                }
            } else {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    dueMillis,
                    pendingIntent
                )
            }
            true
        } catch (e: SecurityException) {
            SyncLogger.log(
                "TASK_REMINDER",
                "خطای دسترسی آلارم دقیق؛ fallback غیردقیق برای وظیفه ${task.id}: ${e.message}"
            )
            runCatching {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    dueMillis,
                    pendingIntent
                )
                true
            }.getOrDefault(false)
        } catch (e: Throwable) {
            SyncLogger.log("TASK_REMINDER", "خطا در زمان‌بندی آلارم وظیفه ${task.id}: ${e.message}")
            false
        }
    }

    fun cancelTaskReminder(context: Context, taskId: String) {
        if (taskId.isBlank()) return
        val appContext = context.applicationContext
        cancelPendingAlarmAndLegacyWork(appContext, taskId)
        TaskNotificationManager.cancelTaskNotification(appContext, taskId)
    }

    fun cancelAllTaskReminders(context: Context, taskIds: List<String> = emptyList()) {
        val appContext = context.applicationContext
        cancelAllLegacyOneTimeWorks(appContext, taskIds)
        taskIds.forEach { id ->
            if (id.isNotBlank()) {
                cancelAlarmOnly(appContext, id)
                TaskNotificationManager.cancelTaskNotification(appContext, id)
            }
        }
    }

    suspend fun rescheduleAllFutureAlarms(
        context: Context,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ) {
        val appContext = context.applicationContext
        val tasks = CartinoDatabase.getDatabase(appContext).taskDao().getAllTasksList()
        rescheduleAllFutureReminders(
            context = appContext,
            tasks = tasks,
            nowMillis = nowMillis,
            timeZone = timeZone
        )
    }

    fun rescheduleAllFutureReminders(
        context: Context,
        tasks: List<TaskItem>,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ) {
        val appContext = context.applicationContext
        cancelAllLegacyOneTimeWorks(appContext, tasks.map { it.id })
        if (!isRemindersEnabled(appContext)) {
            cancelAllTaskReminders(appContext, tasks.map { it.id })
            return
        }
        tasks.forEach { task ->
            scheduleTaskReminder(appContext, task, nowMillis, timeZone)
        }
    }

    suspend fun handleAlarmFire(context: Context, taskId: String): Boolean {
        if (taskId.isBlank()) return false
        val appContext = context.applicationContext
        if (!isRemindersEnabled(appContext)) return false

        val taskDao = CartinoDatabase.getDatabase(appContext).taskDao()
        val task = taskDao.getTaskById(taskId) ?: return false
        val effectiveMinutes = effectiveReminderMinutes(appContext, task)
        if (task.isCompleted ||
            task.isSubtask ||
            effectiveMinutes == null ||
            effectiveMinutes !in 0..1439 ||
            isTaskNotified(appContext, task.id)
        ) {
            return false
        }

        val listName = taskDao.getTaskListById(task.listId)?.name ?: TaskList.DEFAULT_NAME
        val sent = TaskNotificationManager.sendTaskDueNotification(
            context = appContext,
            task = task,
            listName = listName
        )
        if (sent) {
            markTaskNotified(appContext, task.id)
        }
        return sent
    }

    internal fun sendMissedCatchupNotifications(
        context: Context,
        tasks: List<TaskItem>,
        listNamesById: Map<String, String>,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): Int {
        val appContext = context.applicationContext
        if (!isRemindersEnabled(appContext)) return 0
        val dueCatchup = selectDueCatchupTasks(
            context = appContext,
            tasks = tasks,
            nowMillis = nowMillis,
            timeZone = timeZone
        )
        var sentCount = 0
        dueCatchup.forEach { task ->
            val listName = listNamesById[task.listId] ?: TaskList.DEFAULT_NAME
            val sent = TaskNotificationManager.sendTaskDueNotification(
                context = appContext,
                task = task,
                listName = listName
            )
            if (sent) {
                markTaskNotified(appContext, task.id)
                sentCount++
            }
        }
        return sentCount
    }

    suspend fun runMissedCatchupNotificationsFromDb(
        context: Context,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): Int {
        val appContext = context.applicationContext
        if (!isRemindersEnabled(appContext)) return 0
        val taskDao = CartinoDatabase.getDatabase(appContext).taskDao()
        val tasks = taskDao.getAllTasksList()
        val listsById = taskDao.getAllTaskListsList().associate { it.id to it.name }
        return sendMissedCatchupNotifications(
            context = appContext,
            tasks = tasks,
            listNamesById = listsById,
            nowMillis = nowMillis,
            timeZone = timeZone
        )
    }

    fun runCatchupAndReschedule(
        context: Context,
        tasks: List<TaskItem>,
        listNamesById: Map<String, String>,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): Int {
        val appContext = context.applicationContext
        if (!isRemindersEnabled(appContext)) {
            cancelAllTaskReminders(appContext, tasks.map { it.id })
            return 0
        }

        val sentCount = sendMissedCatchupNotifications(
            context = appContext,
            tasks = tasks,
            listNamesById = listNamesById,
            nowMillis = nowMillis,
            timeZone = timeZone
        )

        rescheduleAllFutureReminders(
            context = appContext,
            tasks = tasks,
            nowMillis = nowMillis,
            timeZone = timeZone
        )
        return sentCount
    }

    fun ensureCatchupPeriodicWork(context: Context) {
        runCatching {
            val request = PeriodicWorkRequestBuilder<TaskDueWorker>(24, TimeUnit.HOURS).build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                CATCHUP_UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
