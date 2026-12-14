package com.example

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.core.app.NotificationCompat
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
import com.example.ui.CartinoViewModel
import com.example.util.JalaliCalendarHelper
import com.example.util.SyncLogger
import com.example.util.TaskCompleteReceiver
import com.example.util.TaskCompletionManager
import com.example.util.TaskDueWorker
import com.example.util.TaskNotificationManager
import com.example.util.TaskReminderManager
import com.example.util.TaskSnoozeManager
import com.example.util.TaskSnoozeReceiver
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
class TaskSnoozeTest {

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

    private fun postDummyNotification(taskId: String) {
        TaskNotificationManager.createNotificationChannel(application)
        val n: Notification = NotificationCompat.Builder(application, TaskNotificationManager.CHANNEL_ID)
            .setSmallIcon(application.applicationInfo.icon)
            .setContentTitle("Dummy $taskId")
            .build()
        notificationManager.notify(TaskNotificationManager.notificationIdForTask(taskId), n)
    }

    @Test
    fun computeSnoozeTarget_crossesMidnightMonthEndAndJalaliYearEnd_anchoredToNow() {
        val utc = TimeZone.getTimeZone("UTC")

        // Crossing midnight: 1405/03/10 23:50 + 20m -> 1405/03/11 00:10
        val midnightBase = JalaliCalendarHelper.jalaliToEpochMillis(1405, 3, 10, 23, 50, utc)
        val midnightTarget = TaskSnoozeManager.computeSnoozeTarget(midnightBase, 20, utc)
        assertEquals("1405/03/11", midnightTarget.dueDateJalali)
        assertEquals(10, midnightTarget.dueTimeMinutes)

        // Crossing Jalali month-end (Shahrivar 31 -> Mehr 1): 1405/06/31 23:45 + 30m -> 1405/07/01 00:15
        val monthEndBase = JalaliCalendarHelper.jalaliToEpochMillis(1405, 6, 31, 23, 45, utc)
        val monthEndTarget = TaskSnoozeManager.computeSnoozeTarget(monthEndBase, 30, utc)
        assertEquals("1405/07/01", monthEndTarget.dueDateJalali)
        assertEquals(15, monthEndTarget.dueTimeMinutes)

        // Crossing non-leap Jalali year-end (1404 Esfand has 29 days): 1404/12/29 23:50 + 20m -> 1405/01/01 00:10
        val nonLeapYearEnd = JalaliCalendarHelper.jalaliToEpochMillis(1404, 12, 29, 23, 50, utc)
        val nonLeapTarget = TaskSnoozeManager.computeSnoozeTarget(nonLeapYearEnd, 20, utc)
        assertEquals("1405/01/01", nonLeapTarget.dueDateJalali)
        assertEquals(10, nonLeapTarget.dueTimeMinutes)

        // Crossing leap Jalali year-end (1403 Esfand has 30 days)
        val leapDay29 = JalaliCalendarHelper.jalaliToEpochMillis(1403, 12, 29, 23, 50, utc)
        val leapTarget30 = TaskSnoozeManager.computeSnoozeTarget(leapDay29, 20, utc)
        assertEquals("1403/12/30", leapTarget30.dueDateJalali)
        assertEquals(10, leapTarget30.dueTimeMinutes)

        val leapDay30 = JalaliCalendarHelper.jalaliToEpochMillis(1403, 12, 30, 23, 50, utc)
        val leapNextYear = TaskSnoozeManager.computeSnoozeTarget(leapDay30, 20, utc)
        assertEquals("1404/01/01", leapNextYear.dueDateJalali)
        assertEquals(10, leapNextYear.dueTimeMinutes)
    }

    @Test
    fun handleSnooze_updatesDbClearsNotifiedFlagCancelsOldAlarmAndSchedulesNewExactAlarm() = runBlocking {
        val utc = TimeZone.getTimeZone("UTC")
        val list = TaskList(id = "list-snooze", name = "تعویق")
        taskDao.insertTaskList(list)

        val initialTask = TaskItem(
            id = "snooze-1",
            listId = list.id,
            title = "ارسال گزارش",
            dueDateJalali = "1490/04/10",
            dueTimeMinutes = 10 * 60,
            updatedAt = 100L
        )
        taskDao.insertTask(initialTask)

        // Pre-state: notified flag set, legacy work enqueued, old alarm scheduled, notification shown
        TaskReminderManager.markTaskNotified(application, initialTask.id)
        val legacyReq = OneTimeWorkRequestBuilder<TaskDueWorker>()
            .addTag(TaskReminderManager.WORK_TAG_TASK_DUE)
            .setInputData(workDataOf(TaskDueWorker.KEY_TASK_ID to initialTask.id))
            .build()
        workManager.enqueueUniqueWork(
            TaskReminderManager.uniqueWorkName(initialTask.id),
            ExistingWorkPolicy.REPLACE,
            legacyReq
        ).result.get()
        postDummyNotification(initialTask.id)

        val newDate = "1490/04/10"
        val newMinutes = 12 * 60 + 30
        val newDueMillis = TaskReminderManager.calculateDueEpochMillis(newDate, newMinutes, utc)!!
        val nowMillis = newDueMillis - 60 * 60 * 1000L

        val result = TaskSnoozeManager.handleSnooze(
            context = application,
            taskId = initialTask.id,
            targetJalaliDate = newDate,
            targetTimeMinutes = newMinutes,
            nowMillis = nowMillis,
            timeZone = utc
        )

        assertTrue(result)
        val saved = taskDao.getTaskById(initialTask.id)!!
        assertEquals(newDate, saved.dueDateJalali)
        assertEquals(newMinutes, saved.dueTimeMinutes)
        assertEquals(nowMillis, saved.updatedAt)

        // task_notified_{id} cleared and notification dismissed
        assertFalse(TaskReminderManager.isTaskNotified(application, initialTask.id))
        assertNull(
            Shadows.shadowOf(notificationManager)
                .getNotification(TaskNotificationManager.notificationIdForTask(initialTask.id))
        )

        // Legacy work cancelled
        val workInfos = workManager.getWorkInfosForUniqueWork(
            TaskReminderManager.uniqueWorkName(initialTask.id)
        ).get()
        assertTrue(workInfos.all { it.state == WorkInfo.State.CANCELLED || it.state.isFinished })

        // New exact alarm scheduled at targetMillis
        assertEquals(1, shadowAlarmManager.scheduledAlarms.size)
        val alarm = shadowAlarmManager.scheduledAlarms.first()
        assertEquals(AlarmManager.RTC_WAKEUP, alarm.type)
        assertEquals(newDueMillis, alarm.triggerAtMs)
        assertTrue(alarm.allowWhileIdle)
    }

    @Test
    fun handleSnooze_doesNotScheduleAlarm_whenRemindersDisabledOrTargetInPast() = runBlocking {
        val utc = TimeZone.getTimeZone("UTC")
        val list = TaskList(id = "list-snooze-skip", name = "تست")
        taskDao.insertTaskList(list)

        val task = TaskItem(
            id = "snooze-no-alarm",
            listId = list.id,
            title = "وظیفه بدون آلارم جدید",
            dueDateJalali = "1490/05/01",
            dueTimeMinutes = 9 * 60
        )
        taskDao.insertTask(task)

        // Reminders disabled -> updates DB & dismisses notification, does NOT schedule alarm
        TaskReminderManager.setRemindersEnabled(application, false)
        postDummyNotification(task.id)
        val futureTargetMillis = TaskReminderManager.calculateDueEpochMillis("1490/05/02", 600, utc)!!
        val okDisabled = TaskSnoozeManager.handleSnooze(
            context = application,
            taskId = task.id,
            targetJalaliDate = "1490/05/02",
            targetTimeMinutes = 600,
            nowMillis = futureTargetMillis - 60_000L,
            timeZone = utc
        )
        assertTrue(okDisabled)
        assertEquals("1490/05/02", taskDao.getTaskById(task.id)?.dueDateJalali)
        assertEquals(600, taskDao.getTaskById(task.id)?.dueTimeMinutes)
        assertNull(
            Shadows.shadowOf(notificationManager)
                .getNotification(TaskNotificationManager.notificationIdForTask(task.id))
        )
        assertTrue(shadowAlarmManager.scheduledAlarms.isEmpty())

        // Reminders enabled, but target <= nowMillis -> updates DB, no alarm scheduled
        TaskReminderManager.setRemindersEnabled(application, true)
        val pastDate = "1400/01/10"
        val pastMinutes = 540
        val pastMillis = TaskReminderManager.calculateDueEpochMillis(pastDate, pastMinutes, utc)!!
        val okPast = TaskSnoozeManager.handleSnooze(
            context = application,
            taskId = task.id,
            targetJalaliDate = pastDate,
            targetTimeMinutes = pastMinutes,
            nowMillis = pastMillis + 5_000L,
            timeZone = utc
        )
        assertTrue(okPast)
        assertEquals(pastDate, taskDao.getTaskById(task.id)?.dueDateJalali)
        assertTrue(shadowAlarmManager.scheduledAlarms.isEmpty())
    }

    @Test
    fun handleSnooze_guardsRejectCompletedSubtaskMissingAndInvalidTarget_andDismissStaleNotification() =
        runBlocking {
            val list = TaskList(id = "list-guards", name = "گاردها")
            taskDao.insertTaskList(list)

            val completed = TaskItem(
                id = "guard-done",
                listId = list.id,
                title = "تکمیل‌شده",
                dueDateJalali = "1490/06/01",
                dueTimeMinutes = 600,
                completedAt = 1234L
            )
            val activeParent = TaskItem(
                id = "guard-parent",
                listId = list.id,
                title = "والد",
                dueDateJalali = "1490/06/01",
                dueTimeMinutes = 600
            )
            val subtask = TaskItem(
                id = "guard-sub",
                listId = list.id,
                parentTaskId = activeParent.id,
                title = "زیرکار",
                dueDateJalali = "1490/06/01",
                dueTimeMinutes = 600
            )
            taskDao.insertTasks(listOf(completed, activeParent, subtask))

            val shadowNm = Shadows.shadowOf(notificationManager)

            postDummyNotification(completed.id)
            assertFalse(TaskSnoozeManager.handleSnooze(application, completed.id, "1490/06/02", 700))
            assertNull(shadowNm.getNotification(TaskNotificationManager.notificationIdForTask(completed.id)))
            assertEquals("1490/06/01", taskDao.getTaskById(completed.id)?.dueDateJalali)

            postDummyNotification(subtask.id)
            assertFalse(TaskSnoozeManager.handleSnooze(application, subtask.id, "1490/06/02", 700))
            assertNull(shadowNm.getNotification(TaskNotificationManager.notificationIdForTask(subtask.id)))
            assertEquals("1490/06/01", taskDao.getTaskById(subtask.id)?.dueDateJalali)

            postDummyNotification("missing-task")
            assertFalse(TaskSnoozeManager.handleSnooze(application, "missing-task", "1490/06/02", 700))
            assertNull(shadowNm.getNotification(TaskNotificationManager.notificationIdForTask("missing-task")))

            postDummyNotification(activeParent.id)
            assertFalse(TaskSnoozeManager.handleSnooze(application, activeParent.id, "invalid-date", 700))
            assertNull(shadowNm.getNotification(TaskNotificationManager.notificationIdForTask(activeParent.id)))
            assertEquals("1490/06/01", taskDao.getTaskById(activeParent.id)?.dueDateJalali)

            postDummyNotification(activeParent.id)
            assertFalse(TaskSnoozeManager.handleSnooze(application, activeParent.id, "1490/06/02", 1440))
            assertNull(shadowNm.getNotification(TaskNotificationManager.notificationIdForTask(activeParent.id)))
            assertEquals(600, taskDao.getTaskById(activeParent.id)?.dueTimeMinutes)

            assertTrue(shadowAlarmManager.scheduledAlarms.isEmpty())
        }

    @Test
    fun taskSnoozeReceiver_onReceive_reschedulesWithoutPostingNotification_andIgnoresInvalidIntents() =
        runBlocking {
            val list = TaskList(id = "list-rx-snooze", name = "گیرنده تعویق")
            taskDao.insertTaskList(list)
            val task = TaskItem(
                id = "rx-snooze-1",
                listId = list.id,
                title = "پیگیری سفارش",
                dueDateJalali = "1400/01/01",
                dueTimeMinutes = 540,
                updatedAt = 500L
            )
            taskDao.insertTask(task)

            val receiver = TaskSnoozeReceiver()
            val shadowNm = Shadows.shadowOf(notificationManager)

            // Unrelated action & invalid minutes should do nothing
            receiver.onReceive(
                application,
                Intent("com.example.UNKNOWN")
                    .putExtra(TaskSnoozeManager.EXTRA_TASK_ID, task.id)
                    .putExtra(TaskSnoozeManager.EXTRA_SNOOZE_MINUTES, 15)
            )
            receiver.onReceive(
                application,
                Intent(TaskSnoozeManager.ACTION_TASK_SNOOZE)
                    .putExtra(TaskSnoozeManager.EXTRA_TASK_ID, task.id)
                    .putExtra(TaskSnoozeManager.EXTRA_SNOOZE_MINUTES, 0)
            )
            receiver.onReceive(
                application,
                Intent(TaskSnoozeManager.ACTION_TASK_SNOOZE)
                    .putExtra(TaskSnoozeManager.EXTRA_TASK_ID, task.id)
                    .putExtra(TaskSnoozeManager.EXTRA_SNOOZE_MINUTES, 10081)
            )
            assertEquals(500L, taskDao.getTaskById(task.id)?.updatedAt)

            // Show current notification & set notified flag, then trigger snooze +15 min via Receiver
            postDummyNotification(task.id)
            TaskReminderManager.markTaskNotified(application, task.id)
            assertNotNull(shadowNm.getNotification(TaskNotificationManager.notificationIdForTask(task.id)))

            val beforeMillis = System.currentTimeMillis()
            val expectedMinTarget = TaskSnoozeManager.computeSnoozeTarget(beforeMillis, 15)

            receiver.onReceive(
                application,
                TaskSnoozeManager.buildSnoozeIntent(application, task.id, 15)
            )

            val deadline = System.currentTimeMillis() + 5_000L
            while ((taskDao.getTaskById(task.id)?.updatedAt ?: 500L) == 500L &&
                System.currentTimeMillis() < deadline
            ) {
                Thread.sleep(25L)
            }

            val updated = taskDao.getTaskById(task.id)!!
            val afterMillis = System.currentTimeMillis()
            val updatedDueMillis = TaskReminderManager.calculateDueEpochMillis(
                updated.dueDateJalali,
                updated.dueTimeMinutes
            )!!
            val minExpectedEpoch = TaskReminderManager.calculateDueEpochMillis(
                expectedMinTarget.dueDateJalali,
                expectedMinTarget.dueTimeMinutes
            )!!
            val maxTarget = TaskSnoozeManager.computeSnoozeTarget(afterMillis, 15)
            val maxExpectedEpoch = TaskReminderManager.calculateDueEpochMillis(
                maxTarget.dueDateJalali,
                maxTarget.dueTimeMinutes
            )!!
            assertTrue(updated.updatedAt > 500L)
            assertTrue(updatedDueMillis in minExpectedEpoch..maxExpectedEpoch)
            assertFalse(TaskReminderManager.isTaskNotified(application, task.id))
            // Existing notification dismissed and NO new notification posted
            assertNull(shadowNm.getNotification(TaskNotificationManager.notificationIdForTask(task.id)))
            assertTrue(shadowNm.allNotifications.isEmpty())
            // New alarm scheduled in AlarmManager
            assertEquals(1, shadowAlarmManager.scheduledAlarms.size)
        }

    @Test
    fun quickOptions_defaultsParseValidationAndMaxLimit() {
        val prefs = application.getSharedPreferences(TaskReminderManager.PREFS_NAME, Context.MODE_PRIVATE)

        // Default when unset
        assertEquals(listOf(5, 15, 30, 60), TaskSnoozeManager.getQuickOptions(application))

        // Invalid stored value falls back to default
        prefs.edit().putString(TaskSnoozeManager.KEY_SNOOZE_QUICK_OPTIONS, "0, -10, abc, 10081").commit()
        assertEquals(listOf(5, 15, 30, 60), TaskSnoozeManager.getQuickOptions(application))

        // Sanitize deduplicates, validates 1..10080, and caps at 6
        val sanitized = TaskSnoozeManager.setQuickOptions(
            application,
            listOf(10, 10, 0, 20, 10081, 30, 60, 120, 1440, 2880)
        )
        assertEquals(listOf(10, 20, 30, 60, 120, 1440), sanitized)
        assertEquals(
            "10,20,30,60,120,1440",
            prefs.getString(TaskSnoozeManager.KEY_SNOOZE_QUICK_OPTIONS, null)
        )
        assertEquals(listOf(10, 20, 30, 60, 120, 1440), TaskSnoozeManager.getQuickOptions(application))

        // Persian digits supported in CSV parser
        assertEquals(listOf(5, 45), TaskSnoozeManager.parseQuickOptions("۵, ۴۵, 0"))
    }

    @Test
    fun sendTaskDueNotification_addsDoneAndFirstTwoSnoozeActions_andTestNotificationHasNoActions() {
        val task = TaskItem(
            id = "notif-snooze-1",
            listId = "list-1",
            title = "چک کردن ایمیل",
            dueDateJalali = "1490/08/10",
            dueTimeMinutes = 15 * 60
        )
        val shadowNm = Shadows.shadowOf(notificationManager)
        val expectedBody = TaskNotificationManager.formatTaskNotificationBody(task, "کار")

        // Default quick options [5, 15, 30, 60] -> custom RemoteViews with Done + first 2 snooze options
        assertTrue(TaskNotificationManager.sendTaskDueNotification(application, task, "کار"))
        val posted = shadowNm.getNotification(TaskNotificationManager.notificationIdForTask(task.id))
        assertNotNull(posted)
        assertTrue(posted.actions == null || posted.actions.isEmpty())
        assertNotNull(posted.contentView)
        assertNotNull(posted.headsUpContentView)
        assertNotNull(posted.bigContentView)

        val collapsedRoot = posted.contentView.apply(application, FrameLayout(application))
        assertEquals(task.title, collapsedRoot.findViewById<TextView>(R.id.tv_notif_collapsed_title).text.toString())
        assertEquals(expectedBody, collapsedRoot.findViewById<TextView>(R.id.tv_notif_collapsed_time).text.toString())

        val headsupRoot = posted.headsUpContentView.apply(application, FrameLayout(application))
        assertEquals(View.VISIBLE, headsupRoot.findViewById<TextView>(R.id.btn_notif_headsup_done).visibility)
        assertEquals("انجام شد", headsupRoot.findViewById<TextView>(R.id.btn_notif_headsup_done).text.toString())
        assertEquals(View.VISIBLE, headsupRoot.findViewById<TextView>(R.id.btn_notif_headsup_snooze_1).visibility)
        assertEquals("5 دقیقه", headsupRoot.findViewById<TextView>(R.id.btn_notif_headsup_snooze_1).text.toString())
        assertEquals(View.VISIBLE, headsupRoot.findViewById<TextView>(R.id.btn_notif_headsup_snooze_2).visibility)
        assertEquals("15 دقیقه", headsupRoot.findViewById<TextView>(R.id.btn_notif_headsup_snooze_2).text.toString())

        val expandedRoot = posted.bigContentView.apply(application, FrameLayout(application))
        assertEquals(View.VISIBLE, expandedRoot.findViewById<TextView>(R.id.btn_notif_expanded_done).visibility)
        assertEquals("انجام شد", expandedRoot.findViewById<TextView>(R.id.btn_notif_expanded_done).text.toString())
        assertEquals(View.VISIBLE, expandedRoot.findViewById<TextView>(R.id.btn_notif_expanded_snooze_1).visibility)
        assertEquals("5 دقیقه", expandedRoot.findViewById<TextView>(R.id.btn_notif_expanded_snooze_1).text.toString())
        assertEquals(View.VISIBLE, expandedRoot.findViewById<TextView>(R.id.btn_notif_expanded_snooze_2).visibility)
        assertEquals("15 دقیقه", expandedRoot.findViewById<TextView>(R.id.btn_notif_expanded_snooze_2).text.toString())

        for ((rv, ids) in listOf(
            posted.headsUpContentView to Triple(R.id.btn_notif_headsup_done, R.id.btn_notif_headsup_snooze_1, R.id.btn_notif_headsup_snooze_2),
            posted.bigContentView to Triple(R.id.btn_notif_expanded_done, R.id.btn_notif_expanded_snooze_1, R.id.btn_notif_expanded_snooze_2)
        )) {
            val donePi = extractClickPendingIntent(rv, ids.first)
            assertNotNull(donePi)
            val doneShadow = Shadows.shadowOf(donePi)
            assertEquals(TaskCompleteReceiver::class.java.name, doneShadow.savedIntent.component?.className)
            assertEquals(TaskCompletionManager.ACTION_TASK_COMPLETE, doneShadow.savedIntent.action)
            assertEquals(task.id, doneShadow.savedIntent.getStringExtra(TaskCompletionManager.EXTRA_TASK_ID))
            assertTrue(doneShadow.requestCode in 0x20000000..0x3FFFFFFF)

            val action1Pi = extractClickPendingIntent(rv, ids.second)
            assertNotNull(action1Pi)
            val action1Shadow = Shadows.shadowOf(action1Pi)
            assertEquals(TaskSnoozeReceiver::class.java.name, action1Shadow.savedIntent.component?.className)
            assertEquals(TaskSnoozeManager.ACTION_TASK_SNOOZE, action1Shadow.savedIntent.action)
            assertEquals(task.id, action1Shadow.savedIntent.getStringExtra(TaskSnoozeManager.EXTRA_TASK_ID))
            assertEquals(5, action1Shadow.savedIntent.getIntExtra(TaskSnoozeManager.EXTRA_SNOOZE_MINUTES, -1))
            assertTrue(action1Shadow.requestCode >= 0x40000000)

            val action2Pi = extractClickPendingIntent(rv, ids.third)
            assertNotNull(action2Pi)
            val action2Shadow = Shadows.shadowOf(action2Pi)
            assertEquals(TaskSnoozeReceiver::class.java.name, action2Shadow.savedIntent.component?.className)
            assertEquals(TaskSnoozeManager.ACTION_TASK_SNOOZE, action2Shadow.savedIntent.action)
            assertEquals(task.id, action2Shadow.savedIntent.getStringExtra(TaskSnoozeManager.EXTRA_TASK_ID))
            assertEquals(15, action2Shadow.savedIntent.getIntExtra(TaskSnoozeManager.EXTRA_SNOOZE_MINUTES, -1))
            assertTrue(action2Shadow.requestCode >= 0x40000000)
        }

        assertNotNull(posted.contentIntent)
        val contentShadow = Shadows.shadowOf(posted.contentIntent)
        assertEquals(TaskNotificationManager.notificationIdForTask(task.id), contentShadow.requestCode)
        assertTrue(contentShadow.savedIntent.getBooleanExtra(TaskNotificationManager.EXTRA_FROM_TASK_NOTIFICATION, false))
        assertEquals(task.id, contentShadow.savedIntent.getStringExtra(TaskNotificationManager.EXTRA_TASK_ID))
        assertEquals(task.id, contentShadow.savedIntent.getStringExtra(TaskNotificationManager.EXTRA_SNOOZE_TASK_ID))

        // Custom 2 options -> "انجام شد" + both formatted labels (both VISIBLE)
        notificationManager.cancelAll()
        TaskSnoozeManager.setQuickOptions(application, listOf(10, 120))
        assertTrue(TaskNotificationManager.sendTaskDueNotification(application, task, "کار"))
        val customPosted = shadowNm.getNotification(TaskNotificationManager.notificationIdForTask(task.id))
        assertNotNull(customPosted)
        assertTrue(customPosted.actions == null || customPosted.actions.isEmpty())
        assertNotNull(customPosted.headsUpContentView)
        assertNotNull(customPosted.bigContentView)

        val customHeadsup = customPosted.headsUpContentView.apply(application, FrameLayout(application))
        assertEquals("انجام شد", customHeadsup.findViewById<TextView>(R.id.btn_notif_headsup_done).text.toString())
        assertEquals(View.VISIBLE, customHeadsup.findViewById<TextView>(R.id.btn_notif_headsup_snooze_1).visibility)
        assertEquals("10 دقیقه", customHeadsup.findViewById<TextView>(R.id.btn_notif_headsup_snooze_1).text.toString())
        assertEquals(View.VISIBLE, customHeadsup.findViewById<TextView>(R.id.btn_notif_headsup_snooze_2).visibility)
        assertEquals("2 ساعت", customHeadsup.findViewById<TextView>(R.id.btn_notif_headsup_snooze_2).text.toString())

        val customExpanded = customPosted.bigContentView.apply(application, FrameLayout(application))
        assertEquals("انجام شد", customExpanded.findViewById<TextView>(R.id.btn_notif_expanded_done).text.toString())
        assertEquals(View.VISIBLE, customExpanded.findViewById<TextView>(R.id.btn_notif_expanded_snooze_1).visibility)
        assertEquals("10 دقیقه", customExpanded.findViewById<TextView>(R.id.btn_notif_expanded_snooze_1).text.toString())
        assertEquals(View.VISIBLE, customExpanded.findViewById<TextView>(R.id.btn_notif_expanded_snooze_2).visibility)
        assertEquals("2 ساعت", customExpanded.findViewById<TextView>(R.id.btn_notif_expanded_snooze_2).text.toString())

        val customSnooze1 = Shadows.shadowOf(extractClickPendingIntent(customPosted.headsUpContentView, R.id.btn_notif_headsup_snooze_1))
        assertEquals(10, customSnooze1.savedIntent.getIntExtra(TaskSnoozeManager.EXTRA_SNOOZE_MINUTES, -1))
        assertTrue(customSnooze1.requestCode >= 0x40000000)
        val customSnooze2 = Shadows.shadowOf(extractClickPendingIntent(customPosted.bigContentView, R.id.btn_notif_expanded_snooze_2))
        assertEquals(120, customSnooze2.savedIntent.getIntExtra(TaskSnoozeManager.EXTRA_SNOOZE_MINUTES, -1))
        assertTrue(customSnooze2.requestCode >= 0x40000000)

        // Test notification remains action-free and without custom RemoteViews
        assertTrue(TaskNotificationManager.sendTestNotification(application))
        val testPosted = shadowNm.getNotification(TaskNotificationManager.TEST_NOTIFICATION_ID)
        assertNotNull(testPosted)
        assertTrue(testPosted.actions == null || testPosted.actions.isEmpty())
        assertNull(testPosted.contentView)
        assertNull(testPosted.headsUpContentView)
        assertNull(testPosted.bigContentView)
    }

    private fun extractClickPendingIntent(remoteViews: RemoteViews, viewId: Int): PendingIntent? {
        val actions = readField<List<*>?>(remoteViews, "mActions") ?: return null
        for (action in actions) {
            if (action == null) continue
            val nested = readField<RemoteViews?>(action, "mNestedViews")
            if (nested != null) {
                extractClickPendingIntent(nested, viewId)?.let { return it }
            }
            val actionViewId = readField<Int?>(action, "viewId")
            if (actionViewId == viewId) {
                val directPi = readField<PendingIntent?>(action, "pendingIntent")
                if (directPi != null) return directPi
                val response = readField<Any?>(action, "mResponse")
                if (response != null) {
                    val responsePi = readField<PendingIntent?>(response, "mPendingIntent")
                    if (responsePi != null) return responsePi
                }
            }
        }
        return null
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> readField(target: Any, fieldName: String): T? {
        var clazz: Class<*>? = target.javaClass
        while (clazz != null) {
            try {
                val field = clazz.getDeclaredField(fieldName)
                field.isAccessible = true
                return field.get(target) as? T
            } catch (_: NoSuchFieldException) {
                clazz = clazz.superclass
            }
        }
        return null
    }

    @Test
    fun snoozeRequestCode_isDeterministicAndDistinctFromAlarmRequestCodes() {
        val taskIds = listOf("t1", "task-alpha", "f3f8100a-1b2c-4d5e-8f90-abcdef123456", "")
        val minutesList = listOf(5, 15, 30, 60, 1440)

        for (taskId in taskIds) {
            val alarmCode = TaskReminderManager.alarmRequestCode(taskId)
            val snoozeCodesForTask = minutesList.map { mins ->
                val rc = TaskSnoozeManager.snoozeRequestCode(taskId, mins)
                assertEquals(rc, TaskSnoozeManager.snoozeRequestCode(taskId, mins))
                assertNotEquals(alarmCode, rc)
                assertNotEquals(TaskNotificationManager.TEST_NOTIFICATION_ID, rc)
                rc
            }
            assertEquals(minutesList.size, snoozeCodesForTask.toSet().size)
        }
    }

    @Test
    fun viewModel_snoozeQuickOptionsAndSnoozeWrappers_persistAndReschedule() = runBlocking {
        val utc = TimeZone.getTimeZone("UTC")
        val list = TaskList(id = "vm-list", name = "ویومدل")
        taskDao.insertTaskList(list)

        val task = TaskItem(
            id = "vm-snooze-task",
            listId = list.id,
            title = "تماس با پشتیبانی",
            dueDateJalali = "1490/09/15",
            dueTimeMinutes = 11 * 60
        )
        taskDao.insertTask(task)

        val vm = CartinoViewModel(application)
        assertEquals(listOf(5, 15, 30, 60), vm.taskSnoozeQuickOptions.value)

        vm.setTaskSnoozeQuickOptions(listOf(10, 30, 60, 10, 99999))
        assertEquals(listOf(10, 30, 60), vm.taskSnoozeQuickOptions.value)
        assertEquals(listOf(10, 30, 60), TaskSnoozeManager.getQuickOptions(application))

        val baseMillis = JalaliCalendarHelper.jalaliToEpochMillis(1490, 9, 15, 11, 0, utc)
        assertTrue(vm.snoozeTaskByMinutesInternal(task.id, 30, nowMillis = baseMillis))

        val afterRelative = taskDao.getTaskById(task.id)!!
        assertEquals("1490/09/15", afterRelative.dueDateJalali)
        assertEquals(11 * 60 + 30, afterRelative.dueTimeMinutes)

        assertTrue(vm.snoozeTaskToInternal(task.id, "1490/09/16", 8 * 60 + 15, nowMillis = baseMillis))
        val afterExact = taskDao.getTaskById(task.id)!!
        assertEquals("1490/09/16", afterExact.dueDateJalali)
        assertEquals(8 * 60 + 15, afterExact.dueTimeMinutes)
        assertEquals(1, shadowAlarmManager.scheduledAlarms.size)
    }

    @Test
    fun snoozedRecurringTask_completesAndSchedulesNextOccurrenceFromSnoozedDueDateAndTime() =
        runBlocking {
            val utc = TimeZone.getTimeZone("UTC")
            val list = TaskList(id = "rec-list", name = "تکرار")
            taskDao.insertTaskList(list)

            val recurring = TaskItem(
                id = "rec-snooze-1",
                listId = list.id,
                title = "مرور روزانه",
                dueDateJalali = "1490/05/10",
                dueTimeMinutes = 9 * 60,
                recurrenceType = TaskItem.RECURRENCE_DAILY,
                recurrenceInterval = 1
            )
            taskDao.insertTask(recurring)

            val vm = CartinoViewModel(application)
            val nowMillis = JalaliCalendarHelper.jalaliToEpochMillis(1490, 5, 10, 9, 0, utc)
            assertTrue(
                vm.snoozeTaskToInternal(
                    taskId = recurring.id,
                    jalaliDate = "1490/05/12",
                    timeMinutes = 14 * 60 + 45,
                    nowMillis = nowMillis
                )
            )

            val completionResult = vm.toggleTaskCompletionWithResultInternal(
                taskId = recurring.id,
                todayJalali = "1490/05/12"
            )
            assertNotNull(completionResult)
            val nextTask = completionResult?.second
            assertNotNull(nextTask)
            assertEquals("1490/05/13", nextTask?.dueDateJalali)
            assertEquals(14 * 60 + 45, nextTask?.dueTimeMinutes)
        }
}
