package com.example

import com.example.data.model.TaskItem
import com.example.util.JalaliCalendarHelper
import com.example.util.TaskNotificationManager
import com.example.util.TaskReminderManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.TimeZone

class TaskReminderTest {

    @Test
    fun calculateDueEpochMillis_convertsJalaliDateAndTime_includingYearEndAndLeapBoundaries() {
        val utc = TimeZone.getTimeZone("UTC")

        // Non-leap year-end: 1404/12/29 23:59 -> 2026-03-20 23:59:00.000 UTC
        val yearEndMillis = TaskReminderManager.calculateDueEpochMillis(
            dueDateJalali = "1404/12/29",
            dueTimeMinutes = 23 * 60 + 59,
            timeZone = utc
        )
        assertNotNull(yearEndMillis)

        val expectedYearEnd = GregorianCalendar(utc).apply {
            clear()
            set(2026, Calendar.MARCH, 20, 23, 59, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        assertEquals(expectedYearEnd, yearEndMillis)

        // Next minute crosses into 1405/01/01 00:00
        val newYearMillis = TaskReminderManager.calculateDueEpochMillis(
            dueDateJalali = "1405/01/01",
            dueTimeMinutes = 0,
            timeZone = utc
        )!!
        assertEquals(60_000L, newYearMillis - yearEndMillis!!)

        // Leap year Esfand 30: 1403/12/30 14:30 -> 2025-03-20 14:30:00.000 UTC
        val leapEndMillis = TaskReminderManager.calculateDueEpochMillis(
            dueDateJalali = "1403/12/30",
            dueTimeMinutes = 14 * 60 + 30,
            timeZone = utc
        )
        val expectedLeap = GregorianCalendar(utc).apply {
            clear()
            set(2025, Calendar.MARCH, 20, 14, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        assertEquals(expectedLeap, leapEndMillis)

        // Date-only or invalid inputs return null
        assertNull(TaskReminderManager.calculateDueEpochMillis("1405/01/01", null, utc))
        assertNull(TaskReminderManager.calculateDueEpochMillis("", 600, utc))
        assertNull(TaskReminderManager.calculateDueEpochMillis("1404/12/30", 600, utc))
        assertNull(TaskReminderManager.calculateDueEpochMillis("1405/01/01", 1440, utc))
    }

    @Test
    fun calculateDueEpochMillis_respectsTimeZoneOffset() {
        val utc = TimeZone.getTimeZone("UTC")
        val tehran = TimeZone.getTimeZone("Asia/Tehran") // UTC+03:30

        val utcMillis = TaskReminderManager.calculateDueEpochMillis("1405/06/15", 10 * 60, utc)!!
        val tehranMillis = TaskReminderManager.calculateDueEpochMillis("1405/06/15", 10 * 60, tehran)!!

        // 10:00 in Tehran (UTC+03:30) is 06:30 UTC -> 3.5 hours earlier
        assertEquals(3 * 3600_000L + 30 * 60_000L, utcMillis - tehranMillis)
    }

    @Test
    fun selectDueCatchupTasks_filtersActiveTimedPastOrEqualAndNotNotified_sortedByDueTimestamp() {
        val utc = TimeZone.getTimeZone("UTC")
        val nowMillis = TaskReminderManager.calculateDueEpochMillis("1405/06/15", 12 * 60, utc)!!

        val pastTimed = TaskItem(
            id = "t-past",
            listId = "l1",
            title = "وظیفه گذشته",
            dueDateJalali = "1405/06/15",
            dueTimeMinutes = 9 * 60 + 15
        )
        val exactNowTimed = TaskItem(
            id = "t-now",
            listId = "l1",
            title = "وظیفه دقیقاً اکنون",
            dueDateJalali = "1405/06/15",
            dueTimeMinutes = 12 * 60
        )
        val futureTimed = TaskItem(
            id = "t-future",
            listId = "l1",
            title = "وظیفه آینده",
            dueDateJalali = "1405/06/15",
            dueTimeMinutes = 12 * 60 + 1
        )
        val alreadyNotified = TaskItem(
            id = "t-notified",
            listId = "l1",
            title = "اعلان‌شده قبلی",
            dueDateJalali = "1405/06/14",
            dueTimeMinutes = 10 * 60
        )
        val completedPast = TaskItem(
            id = "t-completed",
            listId = "l1",
            title = "انجام‌شده",
            dueDateJalali = "1405/06/14",
            dueTimeMinutes = 8 * 60,
            completedAt = 5000L
        )
        val dateOnlyPast = TaskItem(
            id = "t-date-only",
            listId = "l1",
            title = "فقط تاریخ",
            dueDateJalali = "1405/06/14",
            dueTimeMinutes = null
        )
        val subtaskTimed = TaskItem(
            id = "t-sub",
            listId = "l1",
            parentTaskId = "t-past",
            title = "زیرکار",
            dueDateJalali = "1405/06/14",
            dueTimeMinutes = 8 * 60
        )

        val candidates = listOf(
            exactNowTimed,
            futureTimed,
            alreadyNotified,
            completedPast,
            dateOnlyPast,
            subtaskTimed,
            pastTimed
        )

        val selectedWithDefaultOn = TaskReminderManager.selectDueCatchupTasks(
            tasks = candidates,
            nowMillis = nowMillis,
            isAlreadyNotified = { id -> id == "t-notified" },
            timeZone = utc,
            defaultReminderEnabled = true,
            defaultReminderMinutes = 9 * 60
        )
        assertEquals(listOf("t-date-only", "t-past", "t-now"), selectedWithDefaultOn.map { it.id })

        val selectedWithDefaultOff = TaskReminderManager.selectDueCatchupTasks(
            tasks = candidates,
            nowMillis = nowMillis,
            isAlreadyNotified = { id -> id == "t-notified" },
            timeZone = utc,
            defaultReminderEnabled = false
        )
        assertEquals(listOf("t-past", "t-now"), selectedWithDefaultOff.map { it.id })
    }

    @Test
    fun formatTaskNotificationBody_includesListNameAndLatinDigitsInBidiIsolates() {
        val task = TaskItem(
            id = "t-fmt",
            listId = "l1",
            title = "پرداخت قبض",
            dueDateJalali = "۱۴۰۵/۶/۵",
            dueTimeMinutes = 9 * 60 + 5
        )

        val body = TaskNotificationManager.formatTaskNotificationBody(task, "کارهای شخصی")
        assertEquals("کارهای شخصی • \u20681405/06/05\u2069 • \u206809:05\u2069", body)
    }
}
