package com.example.util

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.example.data.local.CartinoDatabase
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone

data class SnoozeTarget(
    val dueDateJalali: String,
    val dueTimeMinutes: Int
)

object TaskSnoozeManager {

    const val PREFS_NAME = TaskReminderManager.PREFS_NAME
    const val KEY_SNOOZE_QUICK_OPTIONS = "task_snooze_quick_options"
    const val DEFAULT_QUICK_OPTIONS_CSV = "5,15,30,60"
    val DEFAULT_QUICK_OPTIONS: List<Int> = listOf(5, 15, 30, 60)

    const val MIN_SNOOZE_MINUTES = 1
    const val MAX_SNOOZE_MINUTES = 10_080
    const val MAX_QUICK_OPTIONS_COUNT = 6
    const val MAX_NOTIFICATION_ACTIONS = 3

    const val ACTION_TASK_SNOOZE = "com.aistudio.cartino.app.ACTION_TASK_SNOOZE"
    const val EXTRA_TASK_ID = "task_id"
    const val EXTRA_SNOOZE_MINUTES = "snooze_minutes"

    private const val SNOOZE_REQUEST_CODE_PREFIX_BIT = 0x40000000

    private fun getPrefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * Computes target Jalali date (`yyyy/MM/dd`) and minute-of-day (`0..1439`) by adding
     * [minutes] to [nowMillis] in [timeZone] (never anchored to the previous due time).
     */
    fun computeSnoozeTarget(
        nowMillis: Long,
        minutes: Int,
        timeZone: TimeZone = TimeZone.getDefault()
    ): SnoozeTarget {
        require(minutes in MIN_SNOOZE_MINUTES..MAX_SNOOZE_MINUTES) {
            "دقایق تعویق باید بین $MIN_SNOOZE_MINUTES تا $MAX_SNOOZE_MINUTES باشد"
        }
        val targetMillis = nowMillis + minutes * 60_000L
        val cal = GregorianCalendar(timeZone).apply {
            timeInMillis = targetMillis
        }
        val jDate = JalaliCalendarHelper.gregorianToJalali(
            gYear = cal.get(Calendar.YEAR),
            gMonth = cal.get(Calendar.MONTH) + 1,
            gDay = cal.get(Calendar.DAY_OF_MONTH)
        )
        val minuteOfDay = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        return SnoozeTarget(
            dueDateJalali = jDate.toString(),
            dueTimeMinutes = minuteOfDay
        )
    }

    fun sanitizeQuickOptions(values: List<Int>): List<Int> {
        val valid = values
            .filter { it in MIN_SNOOZE_MINUTES..MAX_SNOOZE_MINUTES }
            .distinct()
            .take(MAX_QUICK_OPTIONS_COUNT)
        return valid.ifEmpty { DEFAULT_QUICK_OPTIONS }
    }

    fun parseQuickOptions(raw: String?): List<Int> {
        if (raw.isNullOrBlank()) return DEFAULT_QUICK_OPTIONS
        val tokens = raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return DEFAULT_QUICK_OPTIONS
        val parsed = tokens.mapNotNull { token ->
            val normalized = TextPreprocessor.convertPersianArabicDigitsToEnglish(token)
            normalized.toIntOrNull()?.takeIf { it in MIN_SNOOZE_MINUTES..MAX_SNOOZE_MINUTES }
        }
        return sanitizeQuickOptions(parsed)
    }

    fun getQuickOptions(context: Context): List<Int> {
        val raw = getPrefs(context).getString(KEY_SNOOZE_QUICK_OPTIONS, DEFAULT_QUICK_OPTIONS_CSV)
        return parseQuickOptions(raw)
    }

    fun setQuickOptions(context: Context, options: List<Int>): List<Int> {
        val sanitized = sanitizeQuickOptions(options)
        getPrefs(context).edit()
            .putString(KEY_SNOOZE_QUICK_OPTIONS, sanitized.joinToString(","))
            .apply()
        return sanitized
    }

    fun formatSnoozeDurationLabel(minutes: Int): String {
        return when {
            minutes >= 1440 && minutes % 1440 == 0 ->
                String.format(Locale.US, "%d روز", minutes / 1440)
            minutes >= 60 && minutes % 60 == 0 ->
                String.format(Locale.US, "%d ساعت", minutes / 60)
            else ->
                String.format(Locale.US, "%d دقیقه", minutes)
        }
    }

    fun snoozeRequestCode(taskId: String, minutes: Int): Int {
        var hash = 17
        hash = 31 * hash + taskId.hashCode()
        hash = 31 * hash + minutes
        return (hash and 0x3FFFFFFF) or SNOOZE_REQUEST_CODE_PREFIX_BIT
    }

    fun buildSnoozeIntent(context: Context, taskId: String, minutes: Int): Intent {
        return Intent(context.applicationContext, TaskSnoozeReceiver::class.java).apply {
            action = ACTION_TASK_SNOOZE
            putExtra(EXTRA_TASK_ID, taskId)
            putExtra(EXTRA_SNOOZE_MINUTES, minutes)
        }
    }

    fun buildSnoozePendingIntent(
        context: Context,
        taskId: String,
        minutes: Int,
        flags: Int = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    ): PendingIntent? {
        if (taskId.isBlank() || minutes !in MIN_SNOOZE_MINUTES..MAX_SNOOZE_MINUTES) return null
        return runCatching {
            PendingIntent.getBroadcast(
                context.applicationContext,
                snoozeRequestCode(taskId, minutes),
                buildSnoozeIntent(context, taskId, minutes),
                flags
            )
        }.getOrNull()
    }

    /**
     * Shared snooze core:
     * 1. Reads the task fresh from Room and checks guards (exists, active, top-level).
     *    Even if guards reject, any stale notification for [taskId] is dismissed.
     * 2. Updates `dueDateJalali`, `dueTimeMinutes`, and `updatedAt` in Room.
     * 3. Clears `task_notified_{id}` flag.
     * 4. Cancels any previous alarm/work and dismisses displayed notification.
     * 5. Schedules a new exact alarm if reminders are enabled and the target is in the future.
     */
    suspend fun handleSnooze(
        context: Context,
        taskId: String,
        targetJalaliDate: String,
        targetTimeMinutes: Int,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): Boolean {
        if (taskId.isBlank()) return false
        val appContext = context.applicationContext

        val normalizedDate = JalaliCalendarHelper.normalizeJalaliDate(targetJalaliDate)
        if (normalizedDate.isNullOrBlank() || targetTimeMinutes !in 0..1439) {
            TaskNotificationManager.cancelTaskNotification(appContext, taskId)
            return false
        }

        val taskDao = CartinoDatabase.getDatabase(appContext).taskDao()
        val task = taskDao.getTaskById(taskId)
        if (task == null || task.isCompleted || task.isSubtask) {
            TaskNotificationManager.cancelTaskNotification(appContext, taskId)
            return false
        }

        val updatedTask = task.copy(
            dueDateJalali = normalizedDate,
            dueTimeMinutes = targetTimeMinutes,
            updatedAt = nowMillis
        )
        taskDao.updateTask(updatedTask)

        TaskReminderManager.clearTaskNotified(appContext, task.id)
        TaskReminderManager.cancelTaskReminder(appContext, task.id)

        val targetMillis = TaskReminderManager.calculateDueEpochMillis(
            dueDateJalali = normalizedDate,
            dueTimeMinutes = targetTimeMinutes,
            timeZone = timeZone
        )
        if (TaskReminderManager.isRemindersEnabled(appContext) &&
            targetMillis != null &&
            targetMillis > nowMillis
        ) {
            TaskReminderManager.scheduleTaskReminder(
                context = appContext,
                task = updatedTask,
                nowMillis = nowMillis,
                timeZone = timeZone
            )
        }
        return true
    }
}
