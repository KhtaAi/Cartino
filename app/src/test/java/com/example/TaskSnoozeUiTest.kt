package com.example

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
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
import com.example.ui.MainScreen
import com.example.ui.screens.SecuritySettingsScreen
import com.example.ui.screens.TasksScreen
import com.example.ui.theme.CartinoTheme
import com.example.util.JalaliCalendarHelper
import com.example.util.TaskNotificationManager
import com.example.util.TaskReminderManager
import com.example.util.TaskSnoozeManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowToast
import java.util.Locale
import java.util.concurrent.Executors

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TaskSnoozeUiTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var application: Application
    private lateinit var db: CartinoDatabase
    private lateinit var taskDao: TaskDao
    private lateinit var alarmManager: AlarmManager
    private lateinit var shadowAlarmManager: ShadowAlarmManager
    private lateinit var notificationManager: NotificationManager
    private lateinit var workManager: WorkManager

    @Before
    fun setup(): Unit = runBlocking {
        application = ApplicationProvider.getApplicationContext()
        application.getSharedPreferences(TaskReminderManager.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        ShadowToast.reset()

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
    }

    @After
    fun tearDown() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        runCatching { workManager.cancelAllWork().result.get() }
    }

    private fun waitUntilCondition(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(25)
        }
        assertTrue("Condition was not satisfied within ${timeoutMs}ms", predicate())
    }

    @Test
    fun notificationContentIntent_usesPerTaskRequestCodeAndSnoozeExtra_andOpensDialogViaMainScreen() {
        val list = TaskList(id = "list-notif-1", name = "لیست")
        val taskA = TaskItem(
            id = "notif-task-alpha",
            listId = list.id,
            title = "تماس با بانک",
            dueDateJalali = "1490/04/10",
            dueTimeMinutes = 10 * 60
        )
        val taskB = TaskItem(
            id = "notif-task-beta",
            listId = list.id,
            title = "ارسال فاکتور",
            dueDateJalali = "1490/04/11",
            dueTimeMinutes = 11 * 60
        )
        runBlocking {
            taskDao.insertTaskList(list)
            taskDao.insertTasks(listOf(taskA, taskB))
        }

        // Send notifications for two different tasks -> per-task requestCodes keep extras distinct
        assertTrue(TaskNotificationManager.sendTaskDueNotification(application, taskA, list.name))
        assertTrue(TaskNotificationManager.sendTaskDueNotification(application, taskB, list.name))

        val shadowNm = Shadows.shadowOf(notificationManager)
        val notifA = shadowNm.getNotification(TaskNotificationManager.notificationIdForTask(taskA.id))
        val notifB = shadowNm.getNotification(TaskNotificationManager.notificationIdForTask(taskB.id))
        assertNotNull(notifA)
        assertNotNull(notifB)

        val piShadowA = Shadows.shadowOf(notifA.contentIntent)
        val piShadowB = Shadows.shadowOf(notifB.contentIntent)
        assertNotEquals(piShadowA.requestCode, piShadowB.requestCode)
        assertEquals(TaskNotificationManager.notificationIdForTask(taskA.id), piShadowA.requestCode)
        assertEquals(TaskNotificationManager.notificationIdForTask(taskB.id), piShadowB.requestCode)
        assertEquals(taskA.id, piShadowA.savedIntent.getStringExtra(TaskNotificationManager.EXTRA_SNOOZE_TASK_ID))
        assertEquals(taskB.id, piShadowB.savedIntent.getStringExtra(TaskNotificationManager.EXTRA_SNOOZE_TASK_ID))
        assertTrue(piShadowA.savedIntent.getBooleanExtra(TaskNotificationManager.EXTRA_FROM_TASK_NOTIFICATION, false))

        // Forward notification extras into MainScreen -> switches to Tasks tab & opens Snooze dialog
        val vm = CartinoViewModel(application)
        vm.toggleBiometricEnabled(false)
        val openTasksTab = piShadowB.savedIntent.getBooleanExtra(
            TaskNotificationManager.EXTRA_FROM_TASK_NOTIFICATION,
            false
        )
        val snoozeTaskId = piShadowB.savedIntent.getStringExtra(
            TaskNotificationManager.EXTRA_SNOOZE_TASK_ID
        )
        var handled = false

        composeTestRule.setContent {
            CartinoTheme {
                MainScreen(
                    viewModel = vm,
                    openTasksTabRequest = openTasksTab,
                    pendingSnoozeTaskIdRequest = snoozeTaskId,
                    onSnoozeTaskIdRequestHandled = { handled = true }
                )
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithTag("task_snooze_dialog").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("task_snooze_dialog").assertIsDisplayed()
        composeTestRule.onNode(
            hasAnyAncestor(hasTestTag("task_snooze_dialog")).and(hasText("به تعویق انداختن"))
        ).assertIsDisplayed()
        composeTestRule.onNode(
            hasAnyAncestor(hasTestTag("task_snooze_dialog")).and(hasText(taskB.title))
        ).assertIsDisplayed()
        assertTrue(handled)
        assertNull(vm.pendingSnoozeTaskId.value)
    }

    @Test
    fun mainActivity_consumesSnoozeExtraOneShot_andDoesNotReopenAfterDismissAndRecreation() {
        val list = TaskList(id = "list-oneshot", name = "یکبار")
        val task = TaskItem(
            id = "oneshot-task-1",
            listId = list.id,
            title = "تحویل بسته",
            dueDateJalali = "1490/05/01",
            dueTimeMinutes = 14 * 60
        )
        runBlocking {
            taskDao.insertTaskList(list)
            taskDao.insertTask(task)
        }

        val launchIntent = Intent(application, MainActivity::class.java).apply {
            putExtra(TaskNotificationManager.EXTRA_FROM_TASK_NOTIFICATION, true)
            putExtra(TaskNotificationManager.EXTRA_TASK_ID, task.id)
            putExtra(TaskNotificationManager.EXTRA_SNOOZE_TASK_ID, task.id)
        }

        val controller = Robolectric.buildActivity(MainActivity::class.java, launchIntent).setup()
        try {
            waitUntilCondition {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                !controller.get().intent.hasExtra(TaskNotificationManager.EXTRA_SNOOZE_TASK_ID) &&
                    !controller.get().intent.hasExtra(TaskNotificationManager.EXTRA_FROM_TASK_NOTIFICATION)
            }

            // Simulate rotation / recreation after one-shot consumption
            controller.recreate()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertFalse(controller.get().intent.hasExtra(TaskNotificationManager.EXTRA_SNOOZE_TASK_ID))
            assertFalse(controller.get().intent.hasExtra(TaskNotificationManager.EXTRA_FROM_TASK_NOTIFICATION))

            // Also verify ViewModel one-shot consumption when MainScreen is recreated after dismiss
            val vm = CartinoViewModel(application)
            vm.requestSnoozeFromNotification(task.id)
            assertEquals(task.id, vm.pendingSnoozeTaskId.value)
            vm.consumePendingSnooze()
            assertNull(vm.pendingSnoozeTaskId.value)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun snoozeDialog_quickOption_updatesTaskReschedulesAlarmAndShowsBidiSnackbar() {
        val list = TaskList(id = "list-quick", name = "سریع")
        val task = TaskItem(
            id = "quick-snooze-1",
            listId = list.id,
            title = "پاسخ به پیام",
            dueDateJalali = "1400/01/01",
            dueTimeMinutes = 8 * 60
        )
        runBlocking {
            taskDao.insertTaskList(list)
            taskDao.insertTask(task)
        }

        val vm = CartinoViewModel(application)
        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreen(viewModel = vm)
                }
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithTag("task_menu_${task.id}").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("task_menu_${task.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_snooze_${task.id}").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_snooze_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_snooze_option_15").assertIsDisplayed()
        composeTestRule.onNodeWithText("15 دقیقه").assertIsDisplayed()

        val beforeClickMillis = System.currentTimeMillis()
        composeTestRule.onNodeWithTag("task_snooze_option_15").performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithTag("task_snooze_dialog").fetchSemanticsNodes().isEmpty() &&
                shadowAlarmManager.scheduledAlarms.isNotEmpty()
        }

        val updated = runBlocking { taskDao.getTaskById(task.id)!! }
        val afterMillis = System.currentTimeMillis()
        val minExpected = TaskSnoozeManager.computeSnoozeTarget(beforeClickMillis, 15)
        val maxExpected = TaskSnoozeManager.computeSnoozeTarget(afterMillis, 15)
        val actualEpoch = TaskReminderManager.calculateDueEpochMillis(
            updated.dueDateJalali,
            updated.dueTimeMinutes
        )!!
        val minEpoch = TaskReminderManager.calculateDueEpochMillis(
            minExpected.dueDateJalali,
            minExpected.dueTimeMinutes
        )!!
        val maxEpoch = TaskReminderManager.calculateDueEpochMillis(
            maxExpected.dueDateJalali,
            maxExpected.dueTimeMinutes
        )!!
        assertTrue(actualEpoch in minEpoch..maxEpoch)
        assertEquals(1, shadowAlarmManager.scheduledAlarms.size)
        assertEquals(actualEpoch, shadowAlarmManager.scheduledAlarms.first().triggerAtMs)

        val formattedTime = String.format(
            Locale.US,
            "%02d:%02d",
            updated.dueTimeMinutes!! / 60,
            updated.dueTimeMinutes!! % 60
        )
        val expectedSnackbar = "تعویق تا \u2068${updated.dueDateJalali}\u2069 ساعت \u2068$formattedTime\u2069"
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithText(expectedSnackbar).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText(expectedSnackbar).assertIsDisplayed()
    }

    @Test
    fun snoozeDialog_tomorrowAtNine_setsTomorrowJalali0900AndReschedulesAlarm() {
        val list = TaskList(id = "list-tomorrow", name = "فردا")
        val task = TaskItem(
            id = "tomorrow-task-1",
            listId = list.id,
            title = "تماس صبحگاهی",
            dueDateJalali = "1400/01/01",
            dueTimeMinutes = 12 * 60
        )
        runBlocking {
            taskDao.insertTaskList(list)
            taskDao.insertTask(task)
        }

        val vm = CartinoViewModel(application)
        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreen(viewModel = vm)
                }
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithTag("task_menu_${task.id}").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("task_menu_${task.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_snooze_${task.id}").performClick()
        composeTestRule.waitForIdle()

        val expectedTomorrow = JalaliCalendarHelper.addDaysToJalaliDate(
            JalaliCalendarHelper.getCurrentJalaliDate(),
            1
        ).toString()

        composeTestRule.onNodeWithTag("task_snooze_tomorrow")
            .performScrollTo()
            .performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithTag("task_snooze_dialog").fetchSemanticsNodes().isEmpty() &&
                shadowAlarmManager.scheduledAlarms.isNotEmpty()
        }

        val updated = runBlocking { taskDao.getTaskById(task.id)!! }
        assertEquals(expectedTomorrow, updated.dueDateJalali)
        assertEquals(9 * 60, updated.dueTimeMinutes)

        val expectedSnackbar = "تعویق تا \u2068$expectedTomorrow\u2069 ساعت \u206809:00\u2069"
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithText(expectedSnackbar).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText(expectedSnackbar).assertIsDisplayed()
    }

    @Test
    fun snoozeDialog_customDateTime_rejectsPastWithToastAndAcceptsFuture() {
        val list = TaskList(id = "list-custom", name = "دلخواه")
        val task = TaskItem(
            id = "custom-snooze-1",
            listId = list.id,
            title = "جلسه پروژه",
            dueDateJalali = "1400/02/02",
            dueTimeMinutes = 10 * 60 + 30
        )
        runBlocking {
            taskDao.insertTaskList(list)
            taskDao.insertTask(task)
        }

        val vm = CartinoViewModel(application)
        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreen(viewModel = vm)
                }
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithTag("task_menu_${task.id}").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("task_menu_${task.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_snooze_${task.id}").performClick()
        composeTestRule.waitForIdle()

        // Step 1: Select a guaranteed past date (15th of 1 month earlier)
        composeTestRule.onNodeWithTag("task_snooze_custom")
            .performScrollTo()
            .performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithContentDescription("ماه قبل").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithContentDescription("ماه قبل").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("15").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("تأیید").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithTag("time_picker_confirm").fetchSemanticsNodes().isNotEmpty()
        }

        composeTestRule.onNodeWithTag("time_picker_confirm").performClick()
        composeTestRule.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals("زمان باید در آینده باشد", ShadowToast.getTextOfLatestToast())
        val unchanged = runBlocking { taskDao.getTaskById(task.id)!! }
        assertEquals("1400/02/02", unchanged.dueDateJalali)
        assertEquals(10 * 60 + 30, unchanged.dueTimeMinutes)
        assertTrue(shadowAlarmManager.scheduledAlarms.isEmpty())
        composeTestRule.onNodeWithTag("task_snooze_dialog").assertIsDisplayed()

        // Step 2: Select a guaranteed future date (15th of 1 month forward)
        composeTestRule.onNodeWithTag("task_snooze_custom")
            .performScrollTo()
            .performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithContentDescription("ماه بعد").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithContentDescription("ماه بعد").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("15").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("تأیید").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithTag("time_picker_confirm").fetchSemanticsNodes().isNotEmpty()
        }

        composeTestRule.onNodeWithTag("time_picker_confirm").performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithTag("task_snooze_dialog").fetchSemanticsNodes().isEmpty() &&
                shadowAlarmManager.scheduledAlarms.isNotEmpty()
        }

        val updated = runBlocking { taskDao.getTaskById(task.id)!! }
        assertNotEquals("1400/02/02", updated.dueDateJalali)
        assertEquals(10 * 60 + 30, updated.dueTimeMinutes)
    }

    @Test
    fun snoozeDialog_markDone_completesTaskAndCreatesNextRecurringOccurrence() {
        val list = TaskList(id = "list-done", name = "تکرار")
        val recurring = TaskItem(
            id = "rec-done-1",
            listId = list.id,
            title = "ورزش روزانه",
            dueDateJalali = "1490/05/10",
            dueTimeMinutes = 9 * 60,
            recurrenceType = TaskItem.RECURRENCE_DAILY,
            recurrenceInterval = 1
        )
        runBlocking {
            taskDao.insertTaskList(list)
            taskDao.insertTask(recurring)
        }

        val vm = CartinoViewModel(application)
        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreen(viewModel = vm)
                }
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithTag("task_menu_${recurring.id}").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("task_menu_${recurring.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_snooze_${recurring.id}").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_snooze_done").assertIsDisplayed().performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking {
                taskDao.getTaskById(recurring.id)?.isCompleted == true &&
                    taskDao.getTasksListByListId(list.id).size >= 2
            }
        }

        composeTestRule.onNodeWithTag("task_snooze_dialog").assertDoesNotExist()
        val allInList = runBlocking { taskDao.getTasksListByListId(list.id) }
        val next = allInList.firstOrNull { it.id != recurring.id }
        assertNotNull(next)
        assertEquals("1490/05/11", next?.dueDateJalali)
        assertEquals(9 * 60, next?.dueTimeMinutes)
        assertFalse(next?.isCompleted ?: true)
    }

    @Test
    fun rowMenu_snoozeVisibleForActiveTopLevelAndDateOnly_hiddenForSubtaskAndCompleted() {
        val list = TaskList(id = "list-visibility", name = "نمایش منو")
        val activeParent = TaskItem(
            id = "vis-parent",
            listId = list.id,
            title = "وظیفه زمان‌دار",
            dueDateJalali = "1490/06/01",
            dueTimeMinutes = 11 * 60,
            sortOrder = 0
        )
        val dateOnlyParent = TaskItem(
            id = "vis-date-only",
            listId = list.id,
            title = "وظیفه فقط تاریخ",
            dueDateJalali = "1490/06/02",
            dueTimeMinutes = null,
            sortOrder = 1
        )
        val activeSubtask = TaskItem(
            id = "vis-sub",
            listId = list.id,
            parentTaskId = activeParent.id,
            title = "زیرکار فعال",
            sortOrder = 0
        )
        val completedParent = TaskItem(
            id = "vis-done",
            listId = list.id,
            title = "وظیفه تکمیل‌شده",
            completedAt = 1234L,
            sortOrder = 2
        )
        runBlocking {
            taskDao.insertTaskList(list)
            taskDao.insertTasks(listOf(activeParent, dateOnlyParent, activeSubtask, completedParent))
        }

        val vm = CartinoViewModel(application)
        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreen(viewModel = vm)
                }
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithTag("task_menu_${activeParent.id}").fetchSemanticsNodes().isNotEmpty()
        }

        // Subtask row menu -> no snooze item
        composeTestRule.onNodeWithTag("task_menu_${activeSubtask.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_edit_${activeSubtask.id}").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_snooze_${activeSubtask.id}").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_edit_${activeSubtask.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("انصراف").performClick()
        composeTestRule.waitForIdle()

        // Completed row menu (expand completed section first) -> no snooze item
        composeTestRule.onNodeWithTag("tasks_main_list")
            .performScrollToNode(hasTestTag("tasks_completed_header"))
        composeTestRule.onNodeWithTag("tasks_completed_header").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("tasks_main_list")
            .performScrollToNode(hasTestTag("task_menu_${completedParent.id}"))
        composeTestRule.onNodeWithTag("task_menu_${completedParent.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_edit_${completedParent.id}").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_snooze_${completedParent.id}").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_edit_${completedParent.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("انصراف").performClick()
        composeTestRule.waitForIdle()

        // Date-only active top-level -> snooze item IS displayed and opens dialog -> assigns time on snooze
        composeTestRule.onNodeWithTag("tasks_main_list")
            .performScrollToNode(hasTestTag("task_menu_${dateOnlyParent.id}"))
        composeTestRule.onNodeWithTag("task_menu_${dateOnlyParent.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_snooze_${dateOnlyParent.id}").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_snooze_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_snooze_option_5").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithTag("task_snooze_dialog").fetchSemanticsNodes().isEmpty() &&
                runBlocking { taskDao.getTaskById(dateOnlyParent.id)?.dueTimeMinutes != null }
        }

        val snoozedDateOnly = runBlocking { taskDao.getTaskById(dateOnlyParent.id)!! }
        assertNotNull(snoozedDateOnly.dueTimeMinutes)
        val expectedEpoch = TaskReminderManager.calculateDueEpochMillis(
            snoozedDateOnly.dueDateJalali,
            snoozedDateOnly.dueTimeMinutes
        )!!
        assertTrue(shadowAlarmManager.scheduledAlarms.any { it.triggerAtMs == expectedEpoch })
    }

    @Test
    fun settings_snoozeQuickOptionsEditor_validatesCsvSavesValidAndRejectsInvalid() {
        val vm = CartinoViewModel(application)
        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    SecuritySettingsScreen(viewModel = vm)
                }
            }
        }

        composeTestRule.onNodeWithTag("settings_snooze_quick_options_row")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_snooze_quick_options_edit")
            .performScrollTo()
            .performClick()
        composeTestRule.waitForIdle()

        // Invalid: out of range (0)
        composeTestRule.onNodeWithTag("snooze_options_input").performTextClearance()
        composeTestRule.onNodeWithTag("snooze_options_input").performTextInput("0, 15")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("snooze_options_save").assertIsNotEnabled()

        // Invalid: duplicate
        composeTestRule.onNodeWithTag("snooze_options_input").performTextClearance()
        composeTestRule.onNodeWithTag("snooze_options_input").performTextInput("10, 10")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("snooze_options_save").assertIsNotEnabled()

        // Invalid: more than 6 options
        composeTestRule.onNodeWithTag("snooze_options_input").performTextClearance()
        composeTestRule.onNodeWithTag("snooze_options_input").performTextInput("1,2,3,4,5,6,7")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("snooze_options_save").assertIsNotEnabled()

        // Invalid: non-numeric
        composeTestRule.onNodeWithTag("snooze_options_input").performTextClearance()
        composeTestRule.onNodeWithTag("snooze_options_input").performTextInput("abc, 10")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("snooze_options_save").assertIsNotEnabled()

        // Cancel preserves default
        composeTestRule.onNodeWithText("انصراف").performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(5, 15, 30, 60), vm.taskSnoozeQuickOptions.value)

        // Re-open and save valid CSV
        composeTestRule.onNodeWithTag("settings_snooze_quick_options_edit").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("snooze_options_input").performTextClearance()
        composeTestRule.onNodeWithTag("snooze_options_input").performTextInput("10, 45, 120")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("snooze_options_save").assertIsEnabled().performClick()
        composeTestRule.waitForIdle()

        assertEquals(listOf(10, 45, 120), vm.taskSnoozeQuickOptions.value)
        assertEquals(listOf(10, 45, 120), TaskSnoozeManager.getQuickOptions(application))
        composeTestRule.onNodeWithText("10 دقیقه • 45 دقیقه • 2 ساعت")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun pendingSnooze_forDeletedCompletedOrSubtask_consumesSafelyWithoutCrashAndShowsToastForDeleted() {
        val list = TaskList(id = "list-pending-guard", name = "گارد")
        val parent = TaskItem(
            id = "pg-parent",
            listId = list.id,
            title = "والد تکمیل‌شده",
            completedAt = 100L
        )
        val subtask = TaskItem(
            id = "pg-sub",
            listId = list.id,
            parentTaskId = parent.id,
            title = "زیرکار"
        )
        runBlocking {
            taskDao.insertTaskList(list)
            taskDao.insertTasks(listOf(parent, subtask))
        }

        val vm = CartinoViewModel(application)
        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreen(viewModel = vm)
                }
            }
        }
        composeTestRule.waitForIdle()

        // 1. Deleted / missing task -> consumed + Toast shown + no dialog
        vm.requestSnoozeFromNotification("deleted-task-xyz")
        composeTestRule.waitUntil(timeoutMillis = 5_000L) { vm.pendingSnoozeTaskId.value == null }
        composeTestRule.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        composeTestRule.onNodeWithTag("task_snooze_dialog").assertDoesNotExist()
        assertEquals("وظیفه دیگر در دسترس نیست", ShadowToast.getTextOfLatestToast())

        // 2. Completed task -> consumed silently, no dialog, no crash
        ShadowToast.reset()
        vm.requestSnoozeFromNotification(parent.id)
        composeTestRule.waitUntil(timeoutMillis = 5_000L) { vm.pendingSnoozeTaskId.value == null }
        composeTestRule.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        composeTestRule.onNodeWithTag("task_snooze_dialog").assertDoesNotExist()
        assertNull(ShadowToast.getTextOfLatestToast())

        // 3. Subtask -> consumed silently, no dialog, no crash
        vm.requestSnoozeFromNotification(subtask.id)
        composeTestRule.waitUntil(timeoutMillis = 5_000L) { vm.pendingSnoozeTaskId.value == null }
        composeTestRule.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        composeTestRule.onNodeWithTag("task_snooze_dialog").assertDoesNotExist()
        assertNull(ShadowToast.getTextOfLatestToast())
    }
}
