package com.example

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.WorkManager
import com.example.data.local.CartinoDatabase
import com.example.data.local.TaskDao
import com.example.data.model.TaskItem
import com.example.data.model.TaskList
import com.example.ui.CartinoViewModel
import com.example.ui.screens.SecuritySettingsScreen
import com.example.ui.theme.CartinoTheme
import com.example.util.JalaliCalendarHelper
import com.example.util.TaskNotificationManager
import com.example.util.TaskReminderManager
import com.example.util.TaskSmartViewFilter
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.util.TimeZone
import java.util.concurrent.Executors

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TaskDefaultReminderTimeTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var application: Application
    private lateinit var alarmManager: AlarmManager
    private lateinit var shadowAlarmManager: ShadowAlarmManager
    private lateinit var notificationManager: NotificationManager
    private lateinit var db: CartinoDatabase
    private lateinit var taskDao: TaskDao
    private lateinit var viewModel: CartinoViewModel
    private lateinit var workManager: WorkManager

    @Before
    fun setup(): Unit = runBlocking {
        application = ApplicationProvider.getApplicationContext()
        application.getSharedPreferences(TaskReminderManager.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()

        if (!WorkManager.isInitialized()) {
            WorkManager.initialize(
                application,
                Configuration.Builder()
                    .setMinimumLoggingLevel(android.util.Log.DEBUG)
                    .setExecutor(Executors.newSingleThreadExecutor())
                    .build()
            )
        }
        workManager = WorkManager.getInstance(application)
        workManager.cancelAllWork().result.get()

        alarmManager = application.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        shadowAlarmManager = Shadows.shadowOf(alarmManager)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)

        notificationManager =
            application.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        Shadows.shadowOf(application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        Shadows.shadowOf(notificationManager).setNotificationsEnabled(true)
        notificationManager.cancelAll()

        db = CartinoDatabase.getDatabase(application)
        taskDao = db.taskDao()
        taskDao.clearAllTasks()
        taskDao.clearAllTaskLists()

        viewModel = CartinoViewModel(application)
        viewModel.initialTasksSetupJob.join()
        viewModel.ensureDefaultTaskListInternal()
    }

    @After
    fun tearDown() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        runCatching { workManager.cancelAllWork().result.get() }
    }

    @Test
    fun effectiveReminderMinutes_handlesExplicitDateOnlyEnabledAndDisabled() {
        val timedTask = TaskItem(
            id = "t-timed",
            listId = "l1",
            title = "ساعت‌دار",
            dueDateJalali = "1405/06/15",
            dueTimeMinutes = 14 * 60 + 25
        )
        val dateOnlyTask = TaskItem(
            id = "t-date",
            listId = "l1",
            title = "بدون ساعت",
            dueDateJalali = "1405/06/15",
            dueTimeMinutes = null
        )

        // 1. Explicit time always wins regardless of default toggle
        assertEquals(
            14 * 60 + 25,
            TaskReminderManager.effectiveReminderMinutes(
                task = timedTask,
                defaultReminderEnabled = true,
                defaultReminderMinutes = 540
            )
        )
        assertEquals(
            14 * 60 + 25,
            TaskReminderManager.effectiveReminderMinutes(
                task = timedTask,
                defaultReminderEnabled = false,
                defaultReminderMinutes = 540
            )
        )

        // 2. Date-only + enabled returns default reminder minutes (clamped 0..1439)
        assertEquals(
            540,
            TaskReminderManager.effectiveReminderMinutes(
                task = dateOnlyTask,
                defaultReminderEnabled = true,
                defaultReminderMinutes = 540
            )
        )
        assertEquals(
            1439,
            TaskReminderManager.effectiveReminderMinutes(
                task = dateOnlyTask,
                defaultReminderEnabled = true,
                defaultReminderMinutes = 2000
            )
        )

        // 3. Date-only + disabled returns null
        assertNull(
            TaskReminderManager.effectiveReminderMinutes(
                task = dateOnlyTask,
                defaultReminderEnabled = false,
                defaultReminderMinutes = 540
            )
        )
    }

    @Test
    fun scheduleTaskReminder_schedulesDateOnlyTaskAtDefaultTimeInShadowAlarmManager() {
        val tehran = TimeZone.getTimeZone("Asia/Tehran")
        val dateOnlyTask = TaskItem(
            id = "date-sched-1",
            listId = "l1",
            title = "کار روزانه",
            dueDateJalali = "1490/04/12",
            dueTimeMinutes = null
        )
        val expectedDueMillis = TaskReminderManager.calculateDueEpochMillis(
            dueDateJalali = dateOnlyTask.dueDateJalali,
            dueTimeMinutes = TaskReminderManager.DEFAULT_REMINDER_MINUTES,
            timeZone = tehran
        )!!
        val nowMillis = expectedDueMillis - 2 * 3600_000L

        assertTrue(TaskReminderManager.isDefaultReminderEnabled(application))
        assertEquals(540, TaskReminderManager.getDefaultReminderMinutes(application))

        val scheduled = TaskReminderManager.scheduleTaskReminder(
            context = application,
            task = dateOnlyTask,
            nowMillis = nowMillis,
            timeZone = tehran
        )

        assertTrue(scheduled)
        assertEquals(1, shadowAlarmManager.scheduledAlarms.size)
        val alarm = shadowAlarmManager.scheduledAlarms.first()
        assertEquals(AlarmManager.RTC_WAKEUP, alarm.type)
        assertEquals(expectedDueMillis, alarm.triggerAtMs)
        assertEquals(
            dateOnlyTask.id,
            Shadows.shadowOf(alarm.operation).savedIntent.getStringExtra(TaskReminderManager.EXTRA_TASK_ID)
        )
    }

    @Test
    fun scheduleTaskReminder_doesNotScheduleDateOnlyTaskWhenDefaultReminderDisabled() {
        val utc = TimeZone.getTimeZone("UTC")
        val dateOnlyTask = TaskItem(
            id = "date-disabled-1",
            listId = "l1",
            title = "کار بدون یادآور پیش‌فرض",
            dueDateJalali = "1490/04/15",
            dueTimeMinutes = null
        )
        val defaultDueMillis = TaskReminderManager.calculateDueEpochMillis(
            dueDateJalali = dateOnlyTask.dueDateJalali,
            dueTimeMinutes = 540,
            timeZone = utc
        )!!
        val nowMillis = defaultDueMillis - 3600_000L

        TaskReminderManager.setDefaultReminderEnabled(application, false)

        val scheduled = TaskReminderManager.scheduleTaskReminder(
            context = application,
            task = dateOnlyTask,
            nowMillis = nowMillis,
            timeZone = utc
        )

        assertFalse(scheduled)
        assertTrue(shadowAlarmManager.scheduledAlarms.isEmpty())
    }

    @Test
    fun selectDueCatchupTasks_includesDateOnlyTaskPastDefaultTimeWhenEnabled() {
        val utc = TimeZone.getTimeZone("UTC")
        val nowMillis = TaskReminderManager.calculateDueEpochMillis("1405/06/15", 10 * 60, utc)!!

        val dateOnlyPastDefault = TaskItem(
            id = "catchup-date-past",
            listId = "l1",
            title = "فقط تاریخ سررسید گذشته",
            dueDateJalali = "1405/06/15",
            dueTimeMinutes = null
        )
        val dateOnlyFutureDate = TaskItem(
            id = "catchup-date-future",
            listId = "l1",
            title = "فقط تاریخ فردا",
            dueDateJalali = "1405/06/16",
            dueTimeMinutes = null
        )

        val selectedEnabled = TaskReminderManager.selectDueCatchupTasks(
            tasks = listOf(dateOnlyFutureDate, dateOnlyPastDefault),
            nowMillis = nowMillis,
            isAlreadyNotified = { false },
            timeZone = utc,
            defaultReminderEnabled = true,
            defaultReminderMinutes = 9 * 60
        )
        assertEquals(listOf("catchup-date-past"), selectedEnabled.map { it.id })

        val selectedDisabled = TaskReminderManager.selectDueCatchupTasks(
            tasks = listOf(dateOnlyFutureDate, dateOnlyPastDefault),
            nowMillis = nowMillis,
            isAlreadyNotified = { false },
            timeZone = utc,
            defaultReminderEnabled = false,
            defaultReminderMinutes = 9 * 60
        )
        assertTrue(selectedDisabled.isEmpty())
    }

    @Test
    fun handleAlarmFire_postsNotificationForDateOnlyTaskAndMarksNotified() = runBlocking {
        val list = TaskList(id = "list-date-fire", name = "لیست روزانه")
        val dateOnlyTask = TaskItem(
            id = "fire-date-only-1",
            listId = list.id,
            title = "خرید نان",
            dueDateJalali = "1490/05/05",
            dueTimeMinutes = null
        )
        taskDao.insertTaskList(list)
        taskDao.insertTask(dateOnlyTask)

        val fired = TaskReminderManager.handleAlarmFire(application, dateOnlyTask.id)

        assertTrue(fired)
        assertTrue(TaskReminderManager.isTaskNotified(application, dateOnlyTask.id))
        val posted = Shadows.shadowOf(notificationManager)
            .getNotification(TaskNotificationManager.notificationIdForTask(dateOnlyTask.id))
        assertNotNull(posted)
        assertEquals(TaskNotificationManager.CHANNEL_ID, posted.channelId)
    }

    @Test
    fun changingDefaultReminderTimeInViewModel_reschedulesExistingDateOnlyAlarm() = runBlocking {
        val defaultList = viewModel.ensureDefaultTaskListInternal()
        val futureDate = JalaliCalendarHelper.addDaysToJalaliDate(
            JalaliCalendarHelper.getCurrentJalaliDate(),
            5
        ).toString()

        val dateOnlyTask = viewModel.addOrUpdateTaskInternal(
            TaskItem(
                id = "vm-resched-date-1",
                listId = defaultList.id,
                title = "وظیفه بدون ساعت آینده",
                dueDateJalali = futureDate,
                dueTimeMinutes = null
            )
        )

        val initialDue = TaskReminderManager.calculateDueEpochMillis(futureDate, 540)!!
        val initialAlarm = shadowAlarmManager.scheduledAlarms.firstOrNull {
            Shadows.shadowOf(it.operation).savedIntent.getStringExtra(TaskReminderManager.EXTRA_TASK_ID) == dateOnlyTask.id
        }
        assertNotNull(initialAlarm)
        assertEquals(initialDue, initialAlarm!!.triggerAtMs)

        val newMinutes = 11 * 60 + 45
        viewModel.setTaskDefaultReminderMinutesInternal(newMinutes)

        val updatedDue = TaskReminderManager.calculateDueEpochMillis(futureDate, newMinutes)!!
        val updatedAlarms = shadowAlarmManager.scheduledAlarms.filter {
            Shadows.shadowOf(it.operation).savedIntent.getStringExtra(TaskReminderManager.EXTRA_TASK_ID) == dateOnlyTask.id
        }
        assertEquals(1, updatedAlarms.size)
        assertEquals(updatedDue, updatedAlarms.first().triggerAtMs)

        // Range validation clamps invalid values to 0..1439
        assertEquals(1439, viewModel.setTaskDefaultReminderMinutesInternal(5000))
        assertEquals(1439, viewModel.taskDefaultReminderMinutes.value)
        assertEquals(0, viewModel.setTaskDefaultReminderMinutesInternal(-10))
        assertEquals(0, viewModel.taskDefaultReminderMinutes.value)
    }

    @Test
    fun taskSmartViewFilter_isOverdue_remainsUnchangedForDateOnlyTasks() {
        val today = "1405/06/15"
        val yesterday = "1405/06/14"
        val afterDefaultTimeMinutes = 20 * 60 // 20:00 (well past 09:00 default reminder)

        val todayDateOnly = TaskItem(
            id = "overdue-today-date-only",
            listId = "l1",
            title = "امروز بدون ساعت",
            dueDateJalali = today,
            dueTimeMinutes = null
        )
        val yesterdayDateOnly = TaskItem(
            id = "overdue-yesterday-date-only",
            listId = "l1",
            title = "دیروز بدون ساعت",
            dueDateJalali = yesterday,
            dueTimeMinutes = null
        )

        assertFalse(TaskSmartViewFilter.isOverdue(todayDateOnly, today, afterDefaultTimeMinutes))
        assertTrue(TaskSmartViewFilter.isOverdue(yesterdayDateOnly, today, afterDefaultTimeMinutes))
    }

    @Test
    fun settingsDefaultReminderRow_updatesSwitchTimeButtonAndOpensTimePicker() {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    SecuritySettingsScreen(viewModel = viewModel)
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_default_reminder_row").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_default_reminder_switch").assertIsOn()
        composeTestRule.onNodeWithTag("settings_default_reminder_time_button").assertIsEnabled()
        composeTestRule.onNodeWithText("09:00").assertIsDisplayed()

        // Turning switch off disables time button and updates prefs/StateFlow
        composeTestRule.onNodeWithTag("settings_default_reminder_switch").performClick()
        composeTestRule.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        composeTestRule.onNodeWithTag("settings_default_reminder_switch").assertIsOff()
        composeTestRule.onNodeWithTag("settings_default_reminder_time_button").assertIsNotEnabled()
        assertFalse(viewModel.taskDefaultReminderEnabled.value)
        assertFalse(TaskReminderManager.isDefaultReminderEnabled(application))

        // Turning switch back on re-enables time button
        composeTestRule.onNodeWithTag("settings_default_reminder_switch").performClick()
        composeTestRule.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        composeTestRule.onNodeWithTag("settings_default_reminder_switch").assertIsOn()
        composeTestRule.onNodeWithTag("settings_default_reminder_time_button").assertIsEnabled()
        assertTrue(viewModel.taskDefaultReminderEnabled.value)

        // Updating default time via ViewModel reflects on button text, and clicking opens TaskTimePickerDialog
        runBlocking {
            viewModel.setTaskDefaultReminderMinutesInternal(16 * 60 + 30)
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("16:30").assertIsDisplayed()

        composeTestRule.onNodeWithTag("settings_default_reminder_time_button").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithTag("time_picker_confirm").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("time_picker_preview").assertIsDisplayed()
        composeTestRule.onNodeWithTag("time_picker_confirm").performClick()
        composeTestRule.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals(16 * 60 + 30, viewModel.taskDefaultReminderMinutes.value)
        assertEquals(16 * 60 + 30, TaskReminderManager.getDefaultReminderMinutes(application))
    }
}
