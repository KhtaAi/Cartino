package com.example.util

import com.example.data.model.TaskItem

object TaskRecurrenceManager {

    private const val MAX_CATCH_UP_ITERATIONS = 200_000

    fun recurrenceLabel(recurrenceType: Int): String = when (recurrenceType) {
        TaskItem.RECURRENCE_DAILY -> "روزانه"
        TaskItem.RECURRENCE_WEEKLY -> "هفتگی"
        TaskItem.RECURRENCE_MONTHLY -> "ماهانه"
        TaskItem.RECURRENCE_YEARLY -> "سالانه"
        else -> "بدون تکرار"
    }

    /**
     * Advances [date] by exactly one recurrence step in the Jalali calendar.
     *
     * Rules:
     * - DAILY: +[interval] days
     * - WEEKLY: +(7 * [interval]) days (preserves day of week)
     * - MONTHLY: +[interval] months, clamping day to target month's length
     * - YEARLY: +[interval] years, clamping Esfand 30 in non-leap years to Esfand 29
     */
    fun advanceOneOccurrence(
        date: JalaliDate,
        recurrenceType: Int,
        interval: Int = 1
    ): JalaliDate? {
        val safeInterval = interval.coerceAtLeast(1)
        return when (recurrenceType) {
            TaskItem.RECURRENCE_DAILY ->
                JalaliCalendarHelper.addDaysToJalaliDate(date, safeInterval)

            TaskItem.RECURRENCE_WEEKLY ->
                JalaliCalendarHelper.addDaysToJalaliDate(date, safeInterval * 7)

            TaskItem.RECURRENCE_MONTHLY -> {
                val totalMonths = (date.year * 12 + (date.month - 1)) + safeInterval
                val targetYear = totalMonths / 12
                val targetMonth = (totalMonths % 12) + 1
                val maxDay = JalaliCalendarHelper.jalaliMonthLength(targetYear, targetMonth)
                JalaliDate(targetYear, targetMonth, minOf(date.day, maxDay))
            }

            TaskItem.RECURRENCE_YEARLY -> {
                val targetYear = date.year + safeInterval
                val maxDay = JalaliCalendarHelper.jalaliMonthLength(targetYear, date.month)
                JalaliDate(targetYear, date.month, minOf(date.day, maxDay))
            }

            else -> null
        }
    }

    /**
     * Pure calculation of the next due date (canonical `yyyy/MM/dd` Latin digits) for a completed
     * recurring task.
     *
     * Guarantees:
     * - Output is strictly greater than [completedDueDateJalali].
     * - Output is greater than or equal to [todayJalali] (catch-up rule prevents generating overdue
     *   clones when completing late; after monthly/yearly clamping the series continues using the
     *   clamped day).
     * - Returns `null` if [recurrenceType] is NONE/invalid or [completedDueDateJalali] is blank/invalid.
     */
    fun calculateNextDueDate(
        completedDueDateJalali: String,
        recurrenceType: Int,
        recurrenceInterval: Int = 1,
        todayJalali: String = JalaliCalendarHelper.getCurrentJalaliDate().toString()
    ): String? {
        if (recurrenceType !in TaskItem.RECURRENCE_DAILY..TaskItem.RECURRENCE_YEARLY) {
            return null
        }
        val completedDate = JalaliCalendarHelper.parseJalaliDate(completedDueDateJalali) ?: return null
        val todayDate = JalaliCalendarHelper.parseJalaliDate(todayJalali)
            ?: JalaliCalendarHelper.getCurrentJalaliDate()

        val safeInterval = recurrenceInterval.coerceAtLeast(1)
        var candidate = advanceOneOccurrence(completedDate, recurrenceType, safeInterval) ?: return null

        var steps = 0
        while (candidate < todayDate && steps < MAX_CATCH_UP_ITERATIONS) {
            candidate = advanceOneOccurrence(candidate, recurrenceType, safeInterval) ?: return null
            steps++
        }

        return candidate.toString()
    }
}
