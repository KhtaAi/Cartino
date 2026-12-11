package com.example

import com.example.data.model.TaskItem
import com.example.util.JalaliCalendarHelper
import com.example.util.JalaliDate
import com.example.util.TaskRecurrenceManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.TimeZone

class TaskRecurrenceTest {

    @Test
    fun daily_crossesMonthEndAndYearEnd_forBothNonLeapAndLeapEsfand() {
        // 31-day first half of year -> Mehr 1
        assertEquals(
            "1405/07/01",
            TaskRecurrenceManager.calculateNextDueDate(
                completedDueDateJalali = "1405/06/31",
                recurrenceType = TaskItem.RECURRENCE_DAILY,
                recurrenceInterval = 1,
                todayJalali = "1405/06/31"
            )
        )

        // Non-leap Esfand 29 -> Farvardin 1
        assertFalse(JalaliCalendarHelper.isJalaliLeapYear(1404))
        assertEquals(
            "1405/01/01",
            TaskRecurrenceManager.calculateNextDueDate(
                completedDueDateJalali = "1404/12/29",
                recurrenceType = TaskItem.RECURRENCE_DAILY,
                recurrenceInterval = 1,
                todayJalali = "1404/12/29"
            )
        )

        // Leap Esfand 29 -> Esfand 30 -> next year Farvardin 1
        assertTrue(JalaliCalendarHelper.isJalaliLeapYear(1403))
        assertEquals(
            "1403/12/30",
            TaskRecurrenceManager.calculateNextDueDate(
                completedDueDateJalali = "1403/12/29",
                recurrenceType = TaskItem.RECURRENCE_DAILY,
                recurrenceInterval = 1,
                todayJalali = "1403/12/29"
            )
        )
        assertEquals(
            "1404/01/01",
            TaskRecurrenceManager.calculateNextDueDate(
                completedDueDateJalali = "1403/12/30",
                recurrenceType = TaskItem.RECURRENCE_DAILY,
                recurrenceInterval = 1,
                todayJalali = "1403/12/30"
            )
        )
    }

    @Test
    fun weekly_preservesDayOfWeek_acrossMonthAndYearBoundaries() {
        fun dayOfWeekFor(jalaliStr: String): Int {
            val d = JalaliCalendarHelper.parseJalaliDate(jalaliStr)!!
            val (gy, gm, gd) = JalaliCalendarHelper.jalaliToGregorian(d.year, d.month, d.day)
            val cal = GregorianCalendar(TimeZone.getTimeZone("UTC")).apply {
                clear()
                set(gy, gm - 1, gd, 0, 0, 0)
            }
            return cal.get(Calendar.DAY_OF_WEEK)
        }

        val start = "1404/12/26"
        val next = TaskRecurrenceManager.calculateNextDueDate(
            completedDueDateJalali = start,
            recurrenceType = TaskItem.RECURRENCE_WEEKLY,
            recurrenceInterval = 1,
            todayJalali = start
        )!!
        assertEquals("1405/01/04", next)
        assertEquals(dayOfWeekFor(start), dayOfWeekFor(next))

        val second = TaskRecurrenceManager.calculateNextDueDate(
            completedDueDateJalali = next,
            recurrenceType = TaskItem.RECURRENCE_WEEKLY,
            recurrenceInterval = 1,
            todayJalali = next
        )!!
        assertEquals("1405/01/11", second)
        assertEquals(dayOfWeekFor(start), dayOfWeekFor(second))
    }

    @Test
    fun monthly_normalAndClampedEndOfMonth_seriesContinuesWithClampedDay() {
        // Normal mid-month progression
        assertEquals(
            "1405/03/15",
            TaskRecurrenceManager.calculateNextDueDate(
                completedDueDateJalali = "1405/02/15",
                recurrenceType = TaskItem.RECURRENCE_MONTHLY,
                recurrenceInterval = 1,
                todayJalali = "1405/02/15"
            )
        )

        // Clamp from day 31 in Shahrivar to day 30 in Mehr
        val oct = TaskRecurrenceManager.calculateNextDueDate(
            completedDueDateJalali = "1405/06/31",
            recurrenceType = TaskItem.RECURRENCE_MONTHLY,
            recurrenceInterval = 1,
            todayJalali = "1405/06/31"
        )!!
        assertEquals("1405/07/30", oct)

        // Subsequent step continues from clamped day 30
        val aban = TaskRecurrenceManager.calculateNextDueDate(
            completedDueDateJalali = oct,
            recurrenceType = TaskItem.RECURRENCE_MONTHLY,
            recurrenceInterval = 1,
            todayJalali = oct
        )!!
        assertEquals("1405/08/30", aban)

        // Clamp in non-leap Esfand (1405) to 29, then Farvardin stays 29
        assertFalse(JalaliCalendarHelper.isJalaliLeapYear(1405))
        val esfand = TaskRecurrenceManager.calculateNextDueDate(
            completedDueDateJalali = "1405/11/30",
            recurrenceType = TaskItem.RECURRENCE_MONTHLY,
            recurrenceInterval = 1,
            todayJalali = "1405/11/30"
        )!!
        assertEquals("1405/12/29", esfand)
        assertEquals(
            "1406/01/29",
            TaskRecurrenceManager.calculateNextDueDate(
                completedDueDateJalali = esfand,
                recurrenceType = TaskItem.RECURRENCE_MONTHLY,
                recurrenceInterval = 1,
                todayJalali = esfand
            )
        )
    }

    @Test
    fun yearly_30EsfandInLeapYear_clampsTo29EsfandInNonLeapYear() {
        assertTrue(JalaliCalendarHelper.isJalaliLeapYear(1403))
        assertFalse(JalaliCalendarHelper.isJalaliLeapYear(1404))

        assertEquals(
            "1404/12/29",
            TaskRecurrenceManager.calculateNextDueDate(
                completedDueDateJalali = "1403/12/30",
                recurrenceType = TaskItem.RECURRENCE_YEARLY,
                recurrenceInterval = 1,
                todayJalali = "1403/12/30"
            )
        )

        // Normal yearly date across year boundary
        assertEquals(
            "1406/04/10",
            TaskRecurrenceManager.calculateNextDueDate(
                completedDueDateJalali = "1405/04/10",
                recurrenceType = TaskItem.RECURRENCE_YEARLY,
                recurrenceInterval = 1,
                todayJalali = "1405/04/10"
            )
        )
    }

    @Test
    fun intervalGreaterThanOne_advancesCorrectlyAtFunctionLevel() {
        assertEquals(
            "1405/07/02",
            TaskRecurrenceManager.calculateNextDueDate(
                completedDueDateJalali = "1405/06/30",
                recurrenceType = TaskItem.RECURRENCE_DAILY,
                recurrenceInterval = 3,
                todayJalali = "1405/06/30"
            )
        )
        assertEquals(
            "1405/01/15",
            TaskRecurrenceManager.calculateNextDueDate(
                completedDueDateJalali = "1405/01/01",
                recurrenceType = TaskItem.RECURRENCE_WEEKLY,
                recurrenceInterval = 2,
                todayJalali = "1405/01/01"
            )
        )
        assertEquals(
            "1406/02/15",
            TaskRecurrenceManager.calculateNextDueDate(
                completedDueDateJalali = "1405/10/15",
                recurrenceType = TaskItem.RECURRENCE_MONTHLY,
                recurrenceInterval = 4,
                todayJalali = "1405/10/15"
            )
        )
        assertEquals(
            "1405/12/29",
            TaskRecurrenceManager.calculateNextDueDate(
                completedDueDateJalali = "1403/12/30",
                recurrenceType = TaskItem.RECURRENCE_YEARLY,
                recurrenceInterval = 2,
                todayJalali = "1403/12/30"
            )
        )
        // Also verify advanceOneOccurrence directly
        assertEquals(
            JalaliDate(1405, 7, 1),
            TaskRecurrenceManager.advanceOneOccurrence(
                date = JalaliDate(1405, 6, 30),
                recurrenceType = TaskItem.RECURRENCE_DAILY,
                interval = 2
            )
        )
    }

    @Test
    fun catchUpRule_guaranteesFirstOccurrenceStrictlyAfterDueAndAtLeastToday() {
        // Due yesterday -> completes today -> lands on today (not yesterday)
        assertEquals(
            "1405/05/11",
            TaskRecurrenceManager.calculateNextDueDate(
                completedDueDateJalali = "1405/05/10",
                recurrenceType = TaskItem.RECURRENCE_DAILY,
                recurrenceInterval = 1,
                todayJalali = "1405/05/11"
            )
        )

        // Due today -> completes today -> lands on tomorrow (strictly after due date)
        assertEquals(
            "1405/05/12",
            TaskRecurrenceManager.calculateNextDueDate(
                completedDueDateJalali = "1405/05/11",
                recurrenceType = TaskItem.RECURRENCE_DAILY,
                recurrenceInterval = 1,
                todayJalali = "1405/05/11"
            )
        )

        // Overdue by 10 days (daily) -> catches up to today
        assertEquals(
            "1405/05/11",
            TaskRecurrenceManager.calculateNextDueDate(
                completedDueDateJalali = "1405/05/01",
                recurrenceType = TaskItem.RECURRENCE_DAILY,
                recurrenceInterval = 1,
                todayJalali = "1405/05/11"
            )
        )

        // Overdue by 10 days (weekly) -> 05/01 -> 05/08 (< today) -> 05/15 (>= today, preserves weekday)
        assertEquals(
            "1405/05/15",
            TaskRecurrenceManager.calculateNextDueDate(
                completedDueDateJalali = "1405/05/01",
                recurrenceType = TaskItem.RECURRENCE_WEEKLY,
                recurrenceInterval = 1,
                todayJalali = "1405/05/11"
            )
        )

        // RECURRENCE_NONE or blank date returns null
        assertNull(
            TaskRecurrenceManager.calculateNextDueDate(
                completedDueDateJalali = "1405/05/11",
                recurrenceType = TaskItem.RECURRENCE_NONE,
                todayJalali = "1405/05/11"
            )
        )
        assertNull(
            TaskRecurrenceManager.calculateNextDueDate(
                completedDueDateJalali = "",
                recurrenceType = TaskItem.RECURRENCE_DAILY,
                todayJalali = "1405/05/11"
            )
        )
    }
}
