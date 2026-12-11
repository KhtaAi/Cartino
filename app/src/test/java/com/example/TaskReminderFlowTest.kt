package com.example

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.example.data.local.CartinoDatabase
import com.example.data.local.TaskDao
import com.example.data.model.TaskItem
import com.example.data.model.TaskList
import com.example.ui.CartinoViewModel
import com.example.ui.MainScreen
import com.example.ui.screens.SecuritySettingsScreen
import com.example.ui.theme.CartinoTheme
import com.example.util.TaskNotificationManager
import com.example.util.TaskReminderManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TaskReminderFlowTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var application: Application
    private lateinit var db: CartinoDatabase
    private lateinit var taskDao: TaskDao
    private lateinit var viewModel: CartinoViewModel
    private lateinit var workManager: WorkManager

    @Before
    fun setup(): Unit = runBlocking {
        application = ApplicationProvider.getApplicationContext()
        application.getSharedPreferences("cartino_prefs", Context.MODE_PRIVATE)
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

        Shadows.shadowOf(application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = application.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        Shadows.shadowOf(nm).setNotificationsEnabled(true)

        db = CartinoDatabase.getDatabase(application)
        taskDao = db.taskDao()
        taskDao.clearAllTasks()
        taskDao.clearAllTaskLists()

        viewModel = CartinoViewModel(application)
        viewModel.ensureDefaultTaskListInternal()
    }

    @After
    fun tearDown() {
        runCatching { workManager.cancelAllWork().result.get() }
    }

    @Test
    fun sendTaskDueNotification_createsHighImportanceChannel_formatsContentAndDeepLinkPendingIntent() {
        val task = TaskItem(
            id = "task-notif-1",
            listId = "list-work",
            title = "ارسال گزارش ماهانه",
            dueDateJalali = "1405/07/15",
            dueTimeMinutes = 14 * 60 + 5
        )

        val sent = TaskNotificationManager.sendTaskDueNotification(
            context = application,
            task = task,
            listName = "کارهای اداری"
        )
        assertTrue(sent)

        val nm = application.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNm = Shadows.shadowOf(nm)

        val channel = nm.getNotificationChannel(TaskNotificationManager.CHANNEL_ID)
        assertNotNull(channel)
        assertEquals(TaskNotificationManager.CHANNEL_NAME, channel.name.toString())
        assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.importance)

        val posted = shadowNm.getNotification(TaskNotificationManager.notificationIdForTask(task.id))
        assertNotNull(posted)
        assertEquals("ارسال گزارش ماهانه", posted.extras.getString(Notification.EXTRA_TITLE))
        val text = posted.extras.getString(Notification.EXTRA_TEXT).orEmpty()
        assertTrue(text.contains("کارهای اداری"))
        assertTrue(text.contains("1405/07/15"))
        assertTrue(text.contains("14:05"))

        val pendingIntent = posted.contentIntent
        assertNotNull(pendingIntent)
        val shadowPi = Shadows.shadowOf(pendingIntent)
        val savedIntent = shadowPi.savedIntent
        assertTrue(
            savedIntent.getBooleanExtra(TaskNotificationManager.EXTRA_FROM_TASK_NOTIFICATION, false)
        )
        assertEquals(task.id, savedIntent.getStringExtra(TaskNotificationManager.EXTRA_TASK_ID))
    }

    @Test
    fun sendTaskDueNotification_returnsFalseAndPostsNothing_withoutPermission() {
        Shadows.shadowOf(application).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = application.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNm = Shadows.shadowOf(nm)
        nm.cancelAll()

        val task = TaskItem(
            id = "task-no-perm",
            listId = "list-1",
            title = "تماس ضروری",
            dueDateJalali = "1405/07/15",
            dueTimeMinutes = 600
        )

        val sent = TaskNotificationManager.sendTaskDueNotification(application, task, "پیش‌فرض")
        assertFalse(sent)
        assertTrue(shadowNm.allNotifications.isEmpty())
    }

    @Test
    fun catchupAndDedupFlag_notifiesOnce_andClearsOnDueChangeOrCompletion() = runBlocking {
        val defaultList = viewModel.ensureDefaultTaskListInternal()
        val pastTask = viewModel.addOrUpdateTaskInternal(
            TaskItem(
                id = "task-catchup-1",
                listId = defaultList.id,
                title = "پیگیری قرارداد",
                dueDateJalali = "1400/01/10",
                dueTimeMinutes = 9 * 60
            )
        )

        val nm = application.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNm = Shadows.shadowOf(nm)
        nm.cancelAll()

        // First catch-up sends 1 notification and marks task_notified_{id}
        val firstSentCount = viewModel.runTaskRemindersCatchupAndRescheduleInternal(
            nowMillis = System.currentTimeMillis()
        )
        assertEquals(1, firstSentCount)
        assertTrue(TaskReminderManager.isTaskNotified(application, pastTask.id))
        assertEquals(1, shadowNm.allNotifications.size)

        // Second catch-up does not send duplicate notification
        val secondSentCount = viewModel.runTaskRemindersCatchupAndRescheduleInternal(
            nowMillis = System.currentTimeMillis()
        )
        assertEquals(0, secondSentCount)
        assertEquals(1, shadowNm.allNotifications.size)

        // Changing due time clears notified flag
        viewModel.addOrUpdateTaskInternal(pastTask.copy(dueTimeMinutes = 10 * 60))
        assertFalse(TaskReminderManager.isTaskNotified(application, pastTask.id))

        // Mark notified again, then verify completion clears it
        TaskReminderManager.markTaskNotified(application, pastTask.id)
        assertTrue(TaskReminderManager.isTaskNotified(application, pastTask.id))
        viewModel.toggleTaskCompletionInternal(pastTask.id)
        assertFalse(TaskReminderManager.isTaskNotified(application, pastTask.id))
    }

    @Test
    fun workManager_schedulesAndCancelsUniqueWork_onCreateCompleteUndoDeleteRestoreAndRecurring() =
        runBlocking {
            val defaultList = viewModel.ensureDefaultTaskListInternal()

            // Date-only task must NOT be scheduled
            val dateOnly = viewModel.addOrUpdateTaskInternal(
                TaskItem(
                    id = "task-date-only",
                    listId = defaultList.id,
                    title = "بدون ساعت",
                    dueDateJalali = "1490/01/10",
                    dueTimeMinutes = null
                )
            )
            assertTrue(
                workManager.getWorkInfosForUniqueWork(TaskReminderManager.uniqueWorkName(dateOnly.id))
                    .get()
                    .isEmpty()
            )

            // Future timed task schedules task_due_{id}
            val futureTimed = viewModel.addOrUpdateTaskInternal(
                TaskItem(
                    id = "task-future-timed",
                    listId = defaultList.id,
                    title = "جلسه آینده",
                    dueDateJalali = "1490/05/20",
                    dueTimeMinutes = 15 * 60
                )
            )
            val scheduledInfos = workManager
                .getWorkInfosForUniqueWork(TaskReminderManager.uniqueWorkName(futureTimed.id))
                .get()
            assertTrue(scheduledInfos.any { it.state == WorkInfo.State.ENQUEUED })

            // Completing cancels task_due_{id}
            viewModel.toggleTaskCompletionInternal(futureTimed.id)
            val afterCompleteInfos = workManager
                .getWorkInfosForUniqueWork(TaskReminderManager.uniqueWorkName(futureTimed.id))
                .get()
            assertTrue(afterCompleteInfos.all { it.state == WorkInfo.State.CANCELLED || it.state.isFinished })

            // Undo completion on future task reschedules task_due_{id}
            viewModel.toggleTaskCompletionInternal(futureTimed.id)
            val afterUndoInfos = workManager
                .getWorkInfosForUniqueWork(TaskReminderManager.uniqueWorkName(futureTimed.id))
                .get()
            assertTrue(afterUndoInfos.any { it.state == WorkInfo.State.ENQUEUED })

            // Deleting cancels, restoring reschedules
            val snapshot = listOf(taskDao.getTaskById(futureTimed.id)!!)
            viewModel.deleteTaskWithSubtasksInternal(futureTimed.id)
            val afterDeleteInfos = workManager
                .getWorkInfosForUniqueWork(TaskReminderManager.uniqueWorkName(futureTimed.id))
                .get()
            assertTrue(afterDeleteInfos.all { it.state == WorkInfo.State.CANCELLED || it.state.isFinished })

            viewModel.restoreTasksInternal(snapshot)
            val afterRestoreInfos = workManager
                .getWorkInfosForUniqueWork(TaskReminderManager.uniqueWorkName(futureTimed.id))
                .get()
            assertTrue(afterRestoreInfos.any { it.state == WorkInfo.State.ENQUEUED })

            // Recurring timed task completion cancels original and schedules next occurrence
            val recurring = viewModel.addOrUpdateTaskInternal(
                TaskItem(
                    id = "task-rec-timed",
                    listId = defaultList.id,
                    title = "تکرار ساعت‌دار",
                    dueDateJalali = "1490/06/10",
                    dueTimeMinutes = 11 * 60 + 30,
                    recurrenceType = TaskItem.RECURRENCE_DAILY
                )
            )
            assertTrue(
                workManager.getWorkInfosForUniqueWork(TaskReminderManager.uniqueWorkName(recurring.id))
                    .get()
                    .any { it.state == WorkInfo.State.ENQUEUED }
            )

            val (_, nextOccurrence) = viewModel.toggleTaskCompletionWithResultInternal(
                taskId = recurring.id,
                todayJalali = "1490/06/10"
            )!!
            assertNotNull(nextOccurrence)
            assertTrue(
                workManager.getWorkInfosForUniqueWork(TaskReminderManager.uniqueWorkName(recurring.id))
                    .get()
                    .all { it.state == WorkInfo.State.CANCELLED || it.state.isFinished }
            )
            assertTrue(
                workManager.getWorkInfosForUniqueWork(
                    TaskReminderManager.uniqueWorkName(nextOccurrence!!.id)
                ).get().any { it.state == WorkInfo.State.ENQUEUED }
            )
        }

    @Test
    fun settingsToggle_disablesAndReEnablesWorkManagerAndNotifications_andUpdatesUiSwitch() =
        runBlocking {
            val defaultList = viewModel.ensureDefaultTaskListInternal()
            val futureTimed = viewModel.addOrUpdateTaskInternal(
                TaskItem(
                    id = "task-toggle-1",
                    listId = defaultList.id,
                    title = "یادآور قابل خاموش‌شدن",
                    dueDateJalali = "1490/08/10",
                    dueTimeMinutes = 10 * 60
                )
            )

            assertTrue(TaskReminderManager.isRemindersEnabled(application))
            assertTrue(
                workManager.getWorkInfosForUniqueWork(TaskReminderManager.uniqueWorkName(futureTimed.id))
                    .get()
                    .any { it.state == WorkInfo.State.ENQUEUED }
            )

            // Disable reminders -> cancels scheduled work & suppresses notifications
            viewModel.setTaskRemindersEnabledInternal(false)
            assertFalse(TaskReminderManager.isRemindersEnabled(application))
            assertTrue(
                workManager.getWorkInfosForUniqueWork(TaskReminderManager.uniqueWorkName(futureTimed.id))
                    .get()
                    .all { it.state == WorkInfo.State.CANCELLED || it.state.isFinished }
            )
            assertFalse(
                TaskNotificationManager.sendTaskDueNotification(application, futureTimed, defaultList.name)
            )

            // Re-enable reminders -> reschedules future timed work
            viewModel.setTaskRemindersEnabledInternal(true)
            assertTrue(TaskReminderManager.isRemindersEnabled(application))
            assertTrue(
                workManager.getWorkInfosForUniqueWork(TaskReminderManager.uniqueWorkName(futureTimed.id))
                    .get()
                    .any { it.state == WorkInfo.State.ENQUEUED }
            )

            // Verify settings UI row inside SecuritySettingsScreen
            composeTestRule.setContent {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    CartinoTheme {
                        SecuritySettingsScreen(viewModel = viewModel)
                    }
                }
            }

            composeTestRule.onNodeWithText("امنیت و احراز هویت").performScrollTo().performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_task_reminders_row").performScrollTo().assertIsDisplayed()
            composeTestRule.onNodeWithTag("settings_task_reminders_switch").assertIsOn().performClick()
            composeTestRule.waitForIdle()

            Shadows.shadowOf(Looper.getMainLooper()).idle()
            composeTestRule.onNodeWithTag("settings_task_reminders_switch").assertIsOff()
            assertFalse(TaskReminderManager.isRemindersEnabled(application))
        }

    @Test
    fun mainScreen_enqueuesDailyCatchupPeriodicWork_andOpensTasksTabFromNotificationRequest() {
        viewModel.toggleBiometricEnabled(false)

        composeTestRule.setContent {
            CartinoTheme {
                MainScreen(
                    viewModel = viewModel,
                    openTasksTabRequest = true
                )
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithTag("tasks_top_bar_title").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("tasks_top_bar_title").assertIsDisplayed()

        val catchupInfos = workManager
            .getWorkInfosForUniqueWork(TaskReminderManager.CATCHUP_UNIQUE_WORK_NAME)
            .get()
        assertTrue(catchupInfos.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING })
    }

    @Test
    fun mainActivity_opensTasksTabFromNotificationIntent_inOnCreateAndOnNewIntent() {
        val launchIntent = Intent(application, MainActivity::class.java).apply {
            putExtra(TaskNotificationManager.EXTRA_FROM_TASK_NOTIFICATION, true)
            putExtra(TaskNotificationManager.EXTRA_TASK_ID, "task-notif-1")
        }

        val controller = Robolectric.buildActivity(MainActivity::class.java, launchIntent).setup()
        try {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertFalse(
                controller.get().intent.hasExtra(TaskNotificationManager.EXTRA_FROM_TASK_NOTIFICATION)
            )
            assertFalse(
                controller.get().intent.hasExtra(TaskNotificationManager.EXTRA_TASK_ID)
            )

            // Verify onNewIntent also consumes and forwards task notification extra
            val newIntent = Intent(application, MainActivity::class.java).apply {
                putExtra(TaskNotificationManager.EXTRA_FROM_TASK_NOTIFICATION, true)
                putExtra(TaskNotificationManager.EXTRA_TASK_ID, "task-notif-2")
            }
            controller.newIntent(newIntent)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertFalse(
                controller.get().intent.hasExtra(TaskNotificationManager.EXTRA_FROM_TASK_NOTIFICATION)
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
