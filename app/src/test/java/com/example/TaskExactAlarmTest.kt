package com.example

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.data.local.CartinoDatabase
import com.example.data.local.TaskDao
import com.example.data.model.TaskItem
import com.example.data.model.TaskList
import com.example.util.SyncLogger
import com.example.util.TaskBootReceiver
import com.example.util.TaskDueAlarmReceiver
import com.example.util.TaskDueWorker
import com.example.util.TaskNotificationManager
import com.example.util.TaskReminderManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.util.TimeZone
import java.util.concurrent.Executors

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TaskExactAlarmTest {

    private lateinit var application: Application
    private lateinit var alarmManager: AlarmManager
    private lateinit var shadowAlarmManager: ShadowAlarmManager
    private lateinit var notificationManager: NotificationManager
    private lateinit var db: CartinoDatabase
    private lateinit var taskDao: TaskDao
    private lateinit var workManager: WorkManager

    @Before
    fun setup(): Unit = runBlocking {
        application = ApplicationProvider.getApplicationContext()
        SyncLogger.clear()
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
    }

    @After
    fun tearDown() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        runCatching { workManager.cancelAllWork().result.get() }
    }

    @Test
    fun scheduleTaskReminder_schedulesExactRtcWakeupAlarmAtDueMillis_forFutureTimedTask() {
        val utc = TimeZone.getTimeZone("UTC")
        val task = TaskItem(
            id = "exact-1",
            listId = "list-1",
            title = "جلسه مهم",
            dueDateJalali = "1490/03/15",
            dueTimeMinutes = 14 * 60 + 30
        )
        val expectedDueMillis = TaskReminderManager.calculateDueEpochMillis(
            dueDateJalali = task.dueDateJalali,
            dueTimeMinutes = task.dueTimeMinutes,
            timeZone = utc
        )!!
        val nowMillis = expectedDueMillis - 60 * 60 * 1000L

        val scheduled = TaskReminderManager.scheduleTaskReminder(
            context = application,
            task = task,
            nowMillis = nowMillis,
            timeZone = utc
        )

        assertTrue(scheduled)
        assertEquals(1, shadowAlarmManager.scheduledAlarms.size)
        val alarm = shadowAlarmManager.scheduledAlarms.first()
        assertEquals(AlarmManager.RTC_WAKEUP, alarm.type)
        assertEquals(expectedDueMillis, alarm.triggerAtMs)
        assertTrue(alarm.allowWhileIdle)

        val shadowPi = Shadows.shadowOf(alarm.operation)
        val intent = shadowPi.savedIntent
        assertEquals(TaskDueAlarmReceiver::class.java.name, intent.component?.className)
        assertEquals(TaskReminderManager.ACTION_TASK_DUE, intent.action)
        assertEquals(task.id, intent.getStringExtra(TaskReminderManager.EXTRA_TASK_ID))
        assertEquals(TaskReminderManager.alarmRequestCode(task.id), shadowPi.requestCode)
    }

    @Test
    fun cancelTaskReminder_cancelsScheduledAlarmAndLegacyOneTimeWork() {
        val utc = TimeZone.getTimeZone("UTC")
        val task = TaskItem(
            id = "exact-cancel-1",
            listId = "list-1",
            title = "لغو آلارم",
            dueDateJalali = "1490/04/10",
            dueTimeMinutes = 9 * 60
        )
        val dueMillis = TaskReminderManager.calculateDueEpochMillis(
            task.dueDateJalali,
            task.dueTimeMinutes,
            utc
        )!!

        // Enqueue legacy one-time work too
        val legacyReq = OneTimeWorkRequestBuilder<TaskDueWorker>()
            .addTag(TaskReminderManager.WORK_TAG_TASK_DUE)
            .setInputData(workDataOf(TaskDueWorker.KEY_TASK_ID to task.id))
            .build()
        workManager.enqueueUniqueWork(
            TaskReminderManager.uniqueWorkName(task.id),
            ExistingWorkPolicy.REPLACE,
            legacyReq
        ).result.get()

        assertTrue(
            TaskReminderManager.scheduleTaskReminder(
                context = application,
                task = task,
                nowMillis = dueMillis - 30_000L,
                timeZone = utc
            )
        )
        assertEquals(1, shadowAlarmManager.scheduledAlarms.size)

        TaskReminderManager.cancelTaskReminder(application, task.id)

        assertTrue(shadowAlarmManager.scheduledAlarms.isEmpty())
        val workInfos = workManager.getWorkInfosForUniqueWork(
            TaskReminderManager.uniqueWorkName(task.id)
        ).get()
        assertTrue(workInfos.all { it.state == WorkInfo.State.CANCELLED || it.state.isFinished })
    }

    @Test
    fun scheduleTaskReminder_ignoresPastNotifiedCompletedSubtaskAndDateOnlyTasks() {
        val utc = TimeZone.getTimeZone("UTC")
        val futureDate = "1490/05/01"
        val futureDue = TaskReminderManager.calculateDueEpochMillis(futureDate, 600, utc)!!
        val nowMillis = futureDue - 60_000L

        val pastTask = TaskItem(
            id = "skip-past",
            listId = "l1",
            title = "گذشته",
            dueDateJalali = futureDate,
            dueTimeMinutes = 600
        )
        assertFalse(
            TaskReminderManager.scheduleTaskReminder(
                application,
                pastTask,
                nowMillis = futureDue + 1_000L,
                timeZone = utc
            )
        )

        val notifiedTask = pastTask.copy(id = "skip-notified")
        TaskReminderManager.markTaskNotified(application, notifiedTask.id)
        assertFalse(
            TaskReminderManager.scheduleTaskReminder(
                application,
                notifiedTask,
                nowMillis = nowMillis,
                timeZone = utc
            )
        )

        val completedTask = pastTask.copy(id = "skip-completed", completedAt = 1234L)
        assertFalse(
            TaskReminderManager.scheduleTaskReminder(
                application,
                completedTask,
                nowMillis = nowMillis,
                timeZone = utc
            )
        )

        val subtask = pastTask.copy(id = "skip-sub", parentTaskId = "parent-1")
        assertFalse(
            TaskReminderManager.scheduleTaskReminder(
                application,
                subtask,
                nowMillis = nowMillis,
                timeZone = utc
            )
        )

        val dateOnly = pastTask.copy(
            id = "skip-date-only",
            dueDateJalali = "1490/05/02",
            dueTimeMinutes = null
        )
        val expectedDefaultDue = TaskReminderManager.calculateDueEpochMillis(
            dateOnly.dueDateJalali,
            TaskReminderManager.DEFAULT_REMINDER_MINUTES,
            utc
        )!!
        assertTrue(
            TaskReminderManager.scheduleTaskReminder(
                application,
                dateOnly,
                nowMillis = nowMillis,
                timeZone = utc
            )
        )
        assertEquals(1, shadowAlarmManager.scheduledAlarms.size)
        assertEquals(expectedDefaultDue, shadowAlarmManager.scheduledAlarms.first().triggerAtMs)

        TaskReminderManager.setDefaultReminderEnabled(application, false)
        assertFalse(
            TaskReminderManager.scheduleTaskReminder(
                application,
                dateOnly,
                nowMillis = nowMillis,
                timeZone = utc
            )
        )

        assertTrue(shadowAlarmManager.scheduledAlarms.isEmpty())
    }

    @Test
    fun scheduleTaskReminder_fallsBackToInexactAllowWhileIdle_whenExactAlarmPermissionRevoked() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        assertFalse(alarmManager.canScheduleExactAlarms())

        val utc = TimeZone.getTimeZone("UTC")
        val task = TaskItem(
            id = "fallback-inexact-1",
            listId = "l1",
            title = "یادآور بدون مجوز دقیق",
            dueDateJalali = "1490/06/20",
            dueTimeMinutes = 11 * 60
        )
        val dueMillis = TaskReminderManager.calculateDueEpochMillis(
            task.dueDateJalali,
            task.dueTimeMinutes,
            utc
        )!!

        val scheduled = TaskReminderManager.scheduleTaskReminder(
            context = application,
            task = task,
            nowMillis = dueMillis - 120_000L,
            timeZone = utc
        )

        assertTrue(scheduled)
        assertEquals(1, shadowAlarmManager.scheduledAlarms.size)
        val alarm = shadowAlarmManager.scheduledAlarms.first()
        assertEquals(AlarmManager.RTC_WAKEUP, alarm.type)
        assertEquals(dueMillis, alarm.triggerAtMs)
        assertTrue(alarm.allowWhileIdle)
        assertTrue(
            SyncLogger.logs.value.any { it.contains("TASK_REMINDER") && it.contains("غیردقیق") }
        )
    }

    @Test
    fun handleAlarmFire_postsSoundNotificationAndMarksNotified_forEligibleTask() = runBlocking {
        val list = TaskList(id = "list-alarm", name = "کارهای مهم")
        val task = TaskItem(
            id = "fire-ok-1",
            listId = list.id,
            title = "تماس با پزشک",
            dueDateJalali = "1490/07/01",
            dueTimeMinutes = 16 * 60 + 15
        )
        taskDao.insertTaskList(list)
        taskDao.insertTask(task)

        val result = TaskReminderManager.handleAlarmFire(application, task.id)

        assertTrue(result)
        assertTrue(TaskReminderManager.isTaskNotified(application, task.id))
        val shadowNm = Shadows.shadowOf(notificationManager)
        val posted = shadowNm.getNotification(TaskNotificationManager.notificationIdForTask(task.id))
        assertNotNull(posted)
        assertEquals(TaskNotificationManager.CHANNEL_ID, posted.channelId)
    }

    @Test
    fun handleAlarmFire_respectsAllGuards_andSkipsNotification() = runBlocking {
        val list = TaskList(id = "list-guards", name = "گاردها")
        taskDao.insertTaskList(list)

        val completed = TaskItem(
            id = "guard-completed",
            listId = list.id,
            title = "تکمیل‌شده",
            dueDateJalali = "1490/07/02",
            dueTimeMinutes = 600,
            completedAt = 100L
        )
        val subtask = TaskItem(
            id = "guard-sub",
            listId = list.id,
            parentTaskId = "guard-completed",
            title = "زیرکار",
            dueDateJalali = "1490/07/02",
            dueTimeMinutes = 600
        )
        val dateOnly = TaskItem(
            id = "guard-date-only",
            listId = list.id,
            title = "فقط تاریخ",
            dueDateJalali = "1490/07/02",
            dueTimeMinutes = null
        )
        val alreadyNotified = TaskItem(
            id = "guard-notified",
            listId = list.id,
            title = "قبلا اعلان‌شده",
            dueDateJalali = "1490/07/02",
            dueTimeMinutes = 600
        )
        val active = TaskItem(
            id = "guard-active",
            listId = list.id,
            title = "فعال",
            dueDateJalali = "1490/07/02",
            dueTimeMinutes = 600
        )
        taskDao.insertTasks(listOf(completed, subtask, dateOnly, alreadyNotified, active))
        TaskReminderManager.markTaskNotified(application, alreadyNotified.id)

        assertFalse(TaskReminderManager.handleAlarmFire(application, "non-existent-id"))
        assertFalse(TaskReminderManager.handleAlarmFire(application, completed.id))
        assertFalse(TaskReminderManager.handleAlarmFire(application, subtask.id))
        TaskReminderManager.setDefaultReminderEnabled(application, false)
        assertFalse(TaskReminderManager.handleAlarmFire(application, dateOnly.id))
        assertFalse(TaskReminderManager.handleAlarmFire(application, alreadyNotified.id))

        TaskReminderManager.setRemindersEnabled(application, false)
        assertFalse(TaskReminderManager.handleAlarmFire(application, active.id))

        assertTrue(Shadows.shadowOf(notificationManager).allNotifications.isEmpty())

        TaskReminderManager.setRemindersEnabled(application, true)
        TaskReminderManager.setDefaultReminderEnabled(application, true)
        assertTrue(TaskReminderManager.handleAlarmFire(application, dateOnly.id))
        assertNotNull(
            Shadows.shadowOf(notificationManager)
                .getNotification(TaskNotificationManager.notificationIdForTask(dateOnly.id))
        )
    }

    @Test
    fun taskDueAlarmReceiver_onReceive_firesAlarmAndIgnoresUnrelatedActions() {
        runBlocking {
            val list = TaskList(id = "list-rx", name = "دریافت‌کننده")
            val task = TaskItem(
                id = "rx-task-1",
                listId = list.id,
                title = "اجرای آلارم در پس‌زمینه",
                dueDateJalali = "1490/08/15",
                dueTimeMinutes = 18 * 60
            )
            taskDao.insertTaskList(list)
            taskDao.insertTask(task)
        }

        val receiver = TaskDueAlarmReceiver()

        // Unrelated action -> ignored
        receiver.onReceive(
            application,
            Intent("com.example.WRONG_ACTION").putExtra(TaskReminderManager.EXTRA_TASK_ID, "rx-task-1")
        )
        assertFalse(TaskReminderManager.isTaskNotified(application, "rx-task-1"))

        // Valid action -> notifies and marks notified
        receiver.onReceive(
            application,
            TaskReminderManager.buildAlarmIntent(application, "rx-task-1")
        )

        val deadline = System.currentTimeMillis() + 5_000L
        while (!TaskReminderManager.isTaskNotified(application, "rx-task-1") &&
            System.currentTimeMillis() < deadline
        ) {
            Thread.sleep(25L)
        }

        assertTrue(TaskReminderManager.isTaskNotified(application, "rx-task-1"))
        val posted = Shadows.shadowOf(notificationManager)
            .getNotification(TaskNotificationManager.notificationIdForTask("rx-task-1"))
        assertNotNull(posted)
    }

    @Test
    fun rescheduleAllFutureAlarms_schedulesOnlyFutureEligibleTasksAndClearsLegacyWork() =
        runBlocking {
            val list = TaskList(id = "list-resched", name = "باززمان‌بندی")
            taskDao.insertTaskList(list)

            val future1 = TaskItem(
                id = "resched-f1",
                listId = list.id,
                title = "آینده ۱",
                dueDateJalali = "1490/09/01",
                dueTimeMinutes = 10 * 60
            )
            val future2 = TaskItem(
                id = "resched-f2",
                listId = list.id,
                title = "آینده ۲",
                dueDateJalali = "1490/09/02",
                dueTimeMinutes = 12 * 60
            )
            val past = TaskItem(
                id = "resched-past",
                listId = list.id,
                title = "گذشته",
                dueDateJalali = "1400/01/01",
                dueTimeMinutes = 9 * 60
            )
            val completed = TaskItem(
                id = "resched-done",
                listId = list.id,
                title = "انجام‌شده",
                dueDateJalali = "1490/09/03",
                dueTimeMinutes = 10 * 60,
                completedAt = 999L
            )
            val subtask = TaskItem(
                id = "resched-sub",
                listId = list.id,
                parentTaskId = future1.id,
                title = "زیرکار",
                dueDateJalali = "1490/09/03",
                dueTimeMinutes = 10 * 60
            )
            val dateOnly = TaskItem(
                id = "resched-date",
                listId = list.id,
                title = "بدون ساعت",
                dueDateJalali = "1490/09/04",
                dueTimeMinutes = null
            )
            val notifiedFuture = TaskItem(
                id = "resched-notified",
                listId = list.id,
                title = "اعلان‌شده",
                dueDateJalali = "1490/09/05",
                dueTimeMinutes = 10 * 60
            )
            taskDao.insertTasks(listOf(future1, future2, past, completed, subtask, dateOnly, notifiedFuture))
            TaskReminderManager.markTaskNotified(application, notifiedFuture.id)

            // Enqueue legacy one-time work to verify cleanup
            val legacyReq = OneTimeWorkRequestBuilder<TaskDueWorker>()
                .addTag(TaskReminderManager.WORK_TAG_TASK_DUE)
                .setInputData(workDataOf(TaskDueWorker.KEY_TASK_ID to future1.id))
                .build()
            workManager.enqueueUniqueWork(
                TaskReminderManager.uniqueWorkName(future1.id),
                ExistingWorkPolicy.REPLACE,
                legacyReq
            ).result.get()

            TaskReminderManager.rescheduleAllFutureAlarms(application)

            val scheduledWithDefaultOn = shadowAlarmManager.scheduledAlarms.mapNotNull { alarm ->
                Shadows.shadowOf(alarm.operation).savedIntent.getStringExtra(TaskReminderManager.EXTRA_TASK_ID)
            }.toSet()
            assertEquals(setOf("resched-f1", "resched-f2", "resched-date"), scheduledWithDefaultOn)

            TaskReminderManager.setDefaultReminderEnabled(application, false)
            TaskReminderManager.rescheduleAllFutureAlarms(application)

            val scheduledWithDefaultOff = shadowAlarmManager.scheduledAlarms.mapNotNull { alarm ->
                Shadows.shadowOf(alarm.operation).savedIntent.getStringExtra(TaskReminderManager.EXTRA_TASK_ID)
            }.toSet()
            assertEquals(setOf("resched-f1", "resched-f2"), scheduledWithDefaultOff)

            val legacyInfos = workManager.getWorkInfosByTag(TaskReminderManager.WORK_TAG_TASK_DUE).get()
            assertTrue(legacyInfos.all { it.state == WorkInfo.State.CANCELLED || it.state.isFinished })
        }

    @Test
    fun taskBootReceiver_reschedulesFutureAlarms_notifiesMissedOnce_andEnsuresCatchupPeriodicWork() =
        runBlocking {
            val list = TaskList(id = "list-boot", name = "بوت")
            taskDao.insertTaskList(list)

            val missedTask = TaskItem(
                id = "boot-missed-1",
                listId = list.id,
                title = "جامانده در خاموشی",
                dueDateJalali = "1400/02/10",
                dueTimeMinutes = 8 * 60
            )
            val futureTask = TaskItem(
                id = "boot-future-1",
                listId = list.id,
                title = "آینده پس از بوت",
                dueDateJalali = "1490/10/10",
                dueTimeMinutes = 14 * 60
            )
            taskDao.insertTasks(listOf(missedTask, futureTask))

            TaskBootReceiver.handleBootOrUpdate(application)

            // Future alarm rescheduled
            val scheduledTaskIds = shadowAlarmManager.scheduledAlarms.mapNotNull { alarm ->
                Shadows.shadowOf(alarm.operation).savedIntent.getStringExtra(TaskReminderManager.EXTRA_TASK_ID)
            }
            assertEquals(listOf("boot-future-1"), scheduledTaskIds)

            // Missed overdue notified once
            assertTrue(TaskReminderManager.isTaskNotified(application, "boot-missed-1"))
            val shadowNm = Shadows.shadowOf(notificationManager)
            assertEquals(1, shadowNm.allNotifications.size)

            // Periodic catch-up work ensured
            val catchupInfos = workManager.getWorkInfosForUniqueWork(
                TaskReminderManager.CATCHUP_UNIQUE_WORK_NAME
            ).get()
            assertTrue(catchupInfos.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING })

            // Second boot/update event does not duplicate notification for missedTask
            val bootReceiver = TaskBootReceiver()
            bootReceiver.onReceive(application, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
            Thread.sleep(400L)
            assertEquals(1, shadowNm.allNotifications.size)
        }

    @Test
    fun createNotificationChannel_configuresHighImportanceWithSound_andDeletesLegacyChannel() {
        val legacyChannel = NotificationChannel(
            TaskNotificationManager.LEGACY_CHANNEL_ID,
            "Legacy",
            NotificationManager.IMPORTANCE_HIGH
        )
        notificationManager.createNotificationChannel(legacyChannel)
        assertNotNull(notificationManager.getNotificationChannel(TaskNotificationManager.LEGACY_CHANNEL_ID))

        TaskNotificationManager.createNotificationChannel(application)

        assertNull(notificationManager.getNotificationChannel(TaskNotificationManager.LEGACY_CHANNEL_ID))
        val v2Channel = notificationManager.getNotificationChannel(TaskNotificationManager.CHANNEL_ID)
        assertNotNull(v2Channel)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, v2Channel.importance)
        assertNotNull(v2Channel.sound)
        assertTrue(v2Channel.shouldVibrate())
    }
}
