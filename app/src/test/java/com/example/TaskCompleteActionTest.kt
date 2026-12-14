package com.example

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.WorkManager
import com.example.data.local.CartinoDatabase
import com.example.data.local.TaskDao
import com.example.data.model.TaskItem
import com.example.data.model.TaskList
import com.example.ui.CartinoViewModel
import com.example.util.SyncLogger
import com.example.util.TaskCompleteReceiver
import com.example.util.TaskCompletionManager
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
import java.util.concurrent.Executors

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TaskCompleteActionTest {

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
    fun sharedCore_togglesSimpleTask_andHandlesUndoWithReminderHooks() = runBlocking {
        val list = TaskList(id = "core-list", name = "هسته")
        taskDao.insertTaskList(list)
        val task = TaskItem(
            id = "core-task-1",
            listId = list.id,
            title = "تماس با پزشک",
            dueDateJalali = "1490/08/10",
            dueTimeMinutes = 14 * 60
        )
        taskDao.insertTask(task)

        TaskReminderManager.scheduleTaskReminder(application, task)
        TaskReminderManager.markTaskNotified(application, task.id)
        postDummyNotification(task.id)
        assertEquals(1, shadowAlarmManager.scheduledAlarms.size)

        // Complete via shared core
        val completedPair = TaskCompletionManager.toggleTaskCompletion(
            context = application,
            taskId = task.id,
            todayJalali = "1490/08/10"
        )
        assertNotNull(completedPair)
        assertTrue(completedPair!!.first.isCompleted)
        assertNull(completedPair.second)
        assertTrue(taskDao.getTaskById(task.id)!!.isCompleted)
        assertFalse(TaskReminderManager.isTaskNotified(application, task.id))
        assertTrue(shadowAlarmManager.scheduledAlarms.isEmpty())
        assertNull(
            Shadows.shadowOf(notificationManager)
                .getNotification(TaskNotificationManager.notificationIdForTask(task.id))
        )

        // Undo via shared core
        val undonePair = TaskCompletionManager.toggleTaskCompletion(
            context = application,
            taskId = task.id,
            todayJalali = "1490/08/10"
        )
        assertNotNull(undonePair)
        assertFalse(undonePair!!.first.isCompleted)
        assertFalse(taskDao.getTaskById(task.id)!!.isCompleted)
        assertEquals(1, shadowAlarmManager.scheduledAlarms.size)
    }

    @Test
    fun sharedCore_recurringCompletion_generatesNextOccurrenceCopiesSubtasksAndGuardsDuplicates() =
        runBlocking {
            val list = TaskList(id = "rec-core-list", name = "تکرار")
            taskDao.insertTaskList(list)
            val parent = TaskItem(
                id = "rec-parent",
                listId = list.id,
                title = "  پرداخت قبض  ",
                details = "شرح قبض",
                dueDateJalali = "1490/06/31",
                dueTimeMinutes = 10 * 60 + 30,
                recurrenceType = TaskItem.RECURRENCE_MONTHLY,
                recurrenceInterval = 1
            )
            val sub1 = TaskItem(
                id = "rec-sub-1",
                listId = list.id,
                parentTaskId = parent.id,
                title = "ورود به پنل",
                sortOrder = 0,
                completedAt = 1_000L
            )
            val sub2 = TaskItem(
                id = "rec-sub-2",
                listId = list.id,
                parentTaskId = parent.id,
                title = "ذخیره رسید",
                sortOrder = 1,
                completedAt = null
            )
            taskDao.insertTasks(listOf(parent, sub1, sub2))

            val firstResult = TaskCompletionManager.toggleTaskCompletion(
                context = application,
                taskId = parent.id,
                todayJalali = "1490/06/31"
            )
            assertNotNull(firstResult)
            assertTrue(firstResult!!.first.isCompleted)
            val nextParent = firstResult.second
            assertNotNull(nextParent)
            assertEquals("1490/07/30", nextParent!!.dueDateJalali)
            assertEquals(10 * 60 + 30, nextParent.dueTimeMinutes)
            assertFalse(nextParent.isCompleted)

            val nextSubtasks = taskDao.getSubtasksListByParentId(nextParent.id)
            assertEquals(2, nextSubtasks.size)
            assertEquals(listOf("ورود به پنل", "ذخیره رسید"), nextSubtasks.map { it.title })
            assertTrue(nextSubtasks.all { !it.isCompleted })

            // Duplicate guard: undo + complete again while active next occurrence already exists -> no duplicate
            TaskCompletionManager.toggleTaskCompletion(application, parent.id, todayJalali = "1490/06/31")
            val secondResult = TaskCompletionManager.toggleTaskCompletion(
                context = application,
                taskId = parent.id,
                todayJalali = "1490/06/31"
            )
            assertNotNull(secondResult)
            assertNull(secondResult!!.second)
            val activeParents = taskDao.getTasksListByListId(list.id)
                .filter { it.parentTaskId == null && !it.isCompleted }
            assertEquals(1, activeParents.size)
        }

    @Test
    fun taskCompleteReceiver_completesActiveTask_cancelsAlarmDismissesNotificationAndClearsNotifiedFlag() =
        runBlocking {
            val list = TaskList(id = "rx-complete-list", name = "گیرنده تکمیل")
            taskDao.insertTaskList(list)
            val task = TaskItem(
                id = "rx-complete-1",
                listId = list.id,
                title = "ارسال گزارش",
                dueDateJalali = "1490/08/20",
                dueTimeMinutes = 11 * 60,
                updatedAt = 500L
            )
            taskDao.insertTask(task)

            TaskReminderManager.scheduleTaskReminder(application, task)
            TaskReminderManager.markTaskNotified(application, task.id)
            assertTrue(TaskNotificationManager.sendTaskDueNotification(application, task, list.name))
            assertEquals(1, shadowAlarmManager.scheduledAlarms.size)

            val shadowNm = Shadows.shadowOf(notificationManager)
            assertNotNull(shadowNm.getNotification(TaskNotificationManager.notificationIdForTask(task.id)))

            TaskCompleteReceiver().onReceive(
                application,
                TaskCompletionManager.buildCompleteIntent(application, task.id)
            )

            val deadline = System.currentTimeMillis() + 5_000L
            while ((taskDao.getTaskById(task.id)?.completedAt == null) &&
                System.currentTimeMillis() < deadline
            ) {
                Thread.sleep(25L)
            }

            val updated = taskDao.getTaskById(task.id)!!
            assertTrue(updated.isCompleted)
            assertTrue(updated.updatedAt > 500L)
            assertFalse(TaskReminderManager.isTaskNotified(application, task.id))
            assertTrue(shadowAlarmManager.scheduledAlarms.isEmpty())
            assertNull(shadowNm.getNotification(TaskNotificationManager.notificationIdForTask(task.id)))
            assertTrue(shadowNm.allNotifications.isEmpty())
        }

    @Test
    fun taskCompleteReceiver_alreadyCompletedDeletedOrSubtask_doesNotMutateAndDismissesStaleNotification() =
        runBlocking {
            val list = TaskList(id = "guard-list", name = "گارد تکمیل")
            taskDao.insertTaskList(list)

            val completed = TaskItem(
                id = "guard-completed",
                listId = list.id,
                title = "انجام‌شده قبلی",
                dueDateJalali = "1490/06/01",
                dueTimeMinutes = 600,
                completedAt = 1234L,
                updatedAt = 2000L
            )
            val parent = TaskItem(
                id = "guard-parent",
                listId = list.id,
                title = "والد",
                dueDateJalali = "1490/06/01",
                dueTimeMinutes = 600
            )
            val subtask = TaskItem(
                id = "guard-subtask",
                listId = list.id,
                parentTaskId = parent.id,
                title = "زیرکار",
                updatedAt = 3000L
            )
            taskDao.insertTasks(listOf(completed, parent, subtask))

            val receiver = TaskCompleteReceiver()
            val shadowNm = Shadows.shadowOf(notificationManager)

            // 1) Already completed -> must NOT uncomplete (never blind toggle), dismisses notification
            postDummyNotification(completed.id)
            receiver.onReceive(application, TaskCompletionManager.buildCompleteIntent(application, completed.id))
            val d1 = System.currentTimeMillis() + 5_000L
            while (shadowNm.getNotification(TaskNotificationManager.notificationIdForTask(completed.id)) != null &&
                System.currentTimeMillis() < d1
            ) {
                Thread.sleep(25L)
            }
            assertNull(shadowNm.getNotification(TaskNotificationManager.notificationIdForTask(completed.id)))
            val afterCompleted = taskDao.getTaskById(completed.id)!!
            assertEquals(1234L, afterCompleted.completedAt)
            assertEquals(2000L, afterCompleted.updatedAt)

            // 2) Subtask -> must NOT complete, dismisses notification
            postDummyNotification(subtask.id)
            receiver.onReceive(application, TaskCompletionManager.buildCompleteIntent(application, subtask.id))
            val d2 = System.currentTimeMillis() + 5_000L
            while (shadowNm.getNotification(TaskNotificationManager.notificationIdForTask(subtask.id)) != null &&
                System.currentTimeMillis() < d2
            ) {
                Thread.sleep(25L)
            }
            assertNull(shadowNm.getNotification(TaskNotificationManager.notificationIdForTask(subtask.id)))
            val afterSubtask = taskDao.getTaskById(subtask.id)!!
            assertNull(afterSubtask.completedAt)
            assertEquals(3000L, afterSubtask.updatedAt)

            // 3) Deleted / missing -> no crash, dismisses stale notification
            postDummyNotification("deleted-task-id")
            receiver.onReceive(application, TaskCompletionManager.buildCompleteIntent(application, "deleted-task-id"))
            val d3 = System.currentTimeMillis() + 5_000L
            while (shadowNm.getNotification(TaskNotificationManager.notificationIdForTask("deleted-task-id")) != null &&
                System.currentTimeMillis() < d3
            ) {
                Thread.sleep(25L)
            }
            assertNull(shadowNm.getNotification(TaskNotificationManager.notificationIdForTask("deleted-task-id")))
        }

    @Test
    fun taskCompleteReceiver_ignoresWrongActionOrBlankTaskId() = runBlocking {
        val list = TaskList(id = "ignore-list", name = "نادیده‌گیری")
        taskDao.insertTaskList(list)
        val task = TaskItem(
            id = "ignore-task",
            listId = list.id,
            title = "وظیفه ثابت",
            dueDateJalali = "1490/08/01",
            dueTimeMinutes = 540,
            updatedAt = 777L
        )
        taskDao.insertTask(task)
        postDummyNotification(task.id)

        val receiver = TaskCompleteReceiver()
        receiver.onReceive(application, null)
        receiver.onReceive(
            application,
            Intent("com.example.WRONG_ACTION")
                .putExtra(TaskCompletionManager.EXTRA_TASK_ID, task.id)
        )
        receiver.onReceive(
            application,
            Intent(TaskCompletionManager.ACTION_TASK_COMPLETE)
                .putExtra(TaskCompletionManager.EXTRA_TASK_ID, "   ")
        )
        Thread.sleep(100L)

        val after = taskDao.getTaskById(task.id)!!
        assertFalse(after.isCompleted)
        assertEquals(777L, after.updatedAt)
        assertNotNull(
            Shadows.shadowOf(notificationManager)
                .getNotification(TaskNotificationManager.notificationIdForTask(task.id))
        )
    }

    @Test
    fun sendTaskDueNotification_placesDoneActionFirstFollowedByTwoSnoozeOptions_andKeepsContentIntent() {
        val task = TaskItem(
            id = "notif-order-1",
            listId = "list-1",
            title = "جلسه تیم",
            dueDateJalali = "1490/08/10",
            dueTimeMinutes = 14 * 60
        )
        val shadowNm = Shadows.shadowOf(notificationManager)
        val expectedBody = TaskNotificationManager.formatTaskNotificationBody(task, "کار")

        // Default [5, 15, 30, 60] -> "انجام شد", "5 دقیقه", "15 دقیقه" in custom RemoteViews (no standard actions)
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
        assertEquals(task.title, headsupRoot.findViewById<TextView>(R.id.tv_notif_headsup_title).text.toString())
        val headsupDone = headsupRoot.findViewById<TextView>(R.id.btn_notif_headsup_done)
        val headsupSnooze1 = headsupRoot.findViewById<TextView>(R.id.btn_notif_headsup_snooze_1)
        val headsupSnooze2 = headsupRoot.findViewById<TextView>(R.id.btn_notif_headsup_snooze_2)
        assertEquals(View.VISIBLE, headsupDone.visibility)
        assertEquals("انجام شد", headsupDone.text.toString())
        assertEquals(View.VISIBLE, headsupSnooze1.visibility)
        assertEquals("5 دقیقه", headsupSnooze1.text.toString())
        assertEquals(View.VISIBLE, headsupSnooze2.visibility)
        assertEquals("15 دقیقه", headsupSnooze2.text.toString())

        val expandedRoot = posted.bigContentView.apply(application, FrameLayout(application))
        assertEquals(task.title, expandedRoot.findViewById<TextView>(R.id.tv_notif_expanded_title).text.toString())
        assertEquals(expectedBody, expandedRoot.findViewById<TextView>(R.id.tv_notif_expanded_time).text.toString())
        val expandedDone = expandedRoot.findViewById<TextView>(R.id.btn_notif_expanded_done)
        val expandedSnooze1 = expandedRoot.findViewById<TextView>(R.id.btn_notif_expanded_snooze_1)
        val expandedSnooze2 = expandedRoot.findViewById<TextView>(R.id.btn_notif_expanded_snooze_2)
        assertEquals(View.VISIBLE, expandedDone.visibility)
        assertEquals("انجام شد", expandedDone.text.toString())
        assertEquals(View.VISIBLE, expandedSnooze1.visibility)
        assertEquals("5 دقیقه", expandedSnooze1.text.toString())
        assertEquals(View.VISIBLE, expandedSnooze2.visibility)
        assertEquals("15 دقیقه", expandedSnooze2.text.toString())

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

            val snooze0Pi = extractClickPendingIntent(rv, ids.second)
            assertNotNull(snooze0Pi)
            val snooze0Shadow = Shadows.shadowOf(snooze0Pi)
            assertEquals(TaskSnoozeReceiver::class.java.name, snooze0Shadow.savedIntent.component?.className)
            assertEquals(TaskSnoozeManager.ACTION_TASK_SNOOZE, snooze0Shadow.savedIntent.action)
            assertEquals(task.id, snooze0Shadow.savedIntent.getStringExtra(TaskSnoozeManager.EXTRA_TASK_ID))
            assertEquals(5, snooze0Shadow.savedIntent.getIntExtra(TaskSnoozeManager.EXTRA_SNOOZE_MINUTES, -1))
            assertTrue(snooze0Shadow.requestCode >= 0x40000000)

            val snooze1Pi = extractClickPendingIntent(rv, ids.third)
            assertNotNull(snooze1Pi)
            val snooze1Shadow = Shadows.shadowOf(snooze1Pi)
            assertEquals(TaskSnoozeReceiver::class.java.name, snooze1Shadow.savedIntent.component?.className)
            assertEquals(TaskSnoozeManager.ACTION_TASK_SNOOZE, snooze1Shadow.savedIntent.action)
            assertEquals(task.id, snooze1Shadow.savedIntent.getStringExtra(TaskSnoozeManager.EXTRA_TASK_ID))
            assertEquals(15, snooze1Shadow.savedIntent.getIntExtra(TaskSnoozeManager.EXTRA_SNOOZE_MINUTES, -1))
            assertTrue(snooze1Shadow.requestCode >= 0x40000000)
        }

        // Existing contentIntent for SnoozeDialog preserved
        assertNotNull(posted.contentIntent)
        val contentShadow = Shadows.shadowOf(posted.contentIntent)
        assertEquals(TaskNotificationManager.notificationIdForTask(task.id), contentShadow.requestCode)
        assertTrue(contentShadow.savedIntent.getBooleanExtra(TaskNotificationManager.EXTRA_FROM_TASK_NOTIFICATION, false))
        assertEquals(task.id, contentShadow.savedIntent.getStringExtra(TaskNotificationManager.EXTRA_TASK_ID))
        assertEquals(task.id, contentShadow.savedIntent.getStringExtra(TaskNotificationManager.EXTRA_SNOOZE_TASK_ID))

        // Custom single option [10] -> Done + "10 دقیقه" VISIBLE, second snooze chip GONE with empty text
        notificationManager.cancelAll()
        TaskSnoozeManager.setQuickOptions(application, listOf(10))
        assertTrue(TaskNotificationManager.sendTaskDueNotification(application, task, "کار"))
        val singlePosted = shadowNm.getNotification(TaskNotificationManager.notificationIdForTask(task.id))
        assertNotNull(singlePosted)
        assertTrue(singlePosted.actions == null || singlePosted.actions.isEmpty())
        assertNotNull(singlePosted.headsUpContentView)
        assertNotNull(singlePosted.bigContentView)

        val singleHeadsup = singlePosted.headsUpContentView.apply(application, FrameLayout(application))
        assertEquals(View.VISIBLE, singleHeadsup.findViewById<TextView>(R.id.btn_notif_headsup_done).visibility)
        assertEquals("انجام شد", singleHeadsup.findViewById<TextView>(R.id.btn_notif_headsup_done).text.toString())
        assertEquals(View.VISIBLE, singleHeadsup.findViewById<TextView>(R.id.btn_notif_headsup_snooze_1).visibility)
        assertEquals("10 دقیقه", singleHeadsup.findViewById<TextView>(R.id.btn_notif_headsup_snooze_1).text.toString())
        assertEquals(View.GONE, singleHeadsup.findViewById<TextView>(R.id.btn_notif_headsup_snooze_2).visibility)
        assertEquals("", singleHeadsup.findViewById<TextView>(R.id.btn_notif_headsup_snooze_2).text.toString())

        val singleExpanded = singlePosted.bigContentView.apply(application, FrameLayout(application))
        assertEquals(View.VISIBLE, singleExpanded.findViewById<TextView>(R.id.btn_notif_expanded_done).visibility)
        assertEquals("انجام شد", singleExpanded.findViewById<TextView>(R.id.btn_notif_expanded_done).text.toString())
        assertEquals(View.VISIBLE, singleExpanded.findViewById<TextView>(R.id.btn_notif_expanded_snooze_1).visibility)
        assertEquals("10 دقیقه", singleExpanded.findViewById<TextView>(R.id.btn_notif_expanded_snooze_1).text.toString())
        assertEquals(View.GONE, singleExpanded.findViewById<TextView>(R.id.btn_notif_expanded_snooze_2).visibility)
        assertEquals("", singleExpanded.findViewById<TextView>(R.id.btn_notif_expanded_snooze_2).text.toString())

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
    fun requestCodes_completeAlarmAndSnoozeRangesAreStrictlyDisjoint() {
        val taskIds = listOf(
            "t1",
            "task-alpha",
            "f3f8100a-1b2c-4d5e-8f90-abcdef123456",
            "very-long-task-identifier-999999999",
            ""
        )
        val minutesList = listOf(5, 15, 30, 60, 1440)

        for (taskId in taskIds) {
            val alarmRc = TaskReminderManager.alarmRequestCode(taskId)
            val notifId = TaskNotificationManager.notificationIdForTask(taskId)
            val completeRc = TaskCompletionManager.completeRequestCode(taskId)

            assertEquals(alarmRc, notifId)
            assertTrue(alarmRc in 10_000..16_787_215)
            assertTrue(completeRc in 0x20000000..0x3FFFFFFF)
            assertEquals(completeRc, TaskCompletionManager.completeRequestCode(taskId))
            assertNotEquals(alarmRc, completeRc)
            assertNotEquals(TaskNotificationManager.TEST_NOTIFICATION_ID, completeRc)

            for (mins in minutesList) {
                val snoozeRc = TaskSnoozeManager.snoozeRequestCode(taskId, mins)
                assertTrue(snoozeRc >= 0x40000000)
                assertNotEquals(completeRc, snoozeRc)
                assertNotEquals(alarmRc, snoozeRc)
            }
        }
    }

    @Test
    fun taskCompleteReceiver_recurringTimedAndDateOnly_generateNextOccurrenceAndScheduleNextReminder() =
        runBlocking {
            val list = TaskList(id = "rx-rec-list", name = "تکرار اعلان")
            taskDao.insertTaskList(list)

            // 1) Timed recurring task
            val timedRecurring = TaskItem(
                id = "rx-rec-timed",
                listId = list.id,
                title = "گزارش هفتگی",
                dueDateJalali = "1490/08/10",
                dueTimeMinutes = 13 * 60 + 15,
                recurrenceType = TaskItem.RECURRENCE_DAILY,
                recurrenceInterval = 1
            )
            // 2) Date-only recurring task (uses Stage L default 09:00)
            val dateOnlyRecurring = TaskItem(
                id = "rx-rec-dateonly",
                listId = list.id,
                title = "ورزش صبحگاهی",
                dueDateJalali = "1490/08/10",
                dueTimeMinutes = null,
                recurrenceType = TaskItem.RECURRENCE_DAILY,
                recurrenceInterval = 1
            )
            taskDao.insertTasks(listOf(timedRecurring, dateOnlyRecurring))
            TaskReminderManager.setDefaultReminderEnabled(application, true)
            TaskReminderManager.setDefaultReminderMinutes(application, 9 * 60)

            postDummyNotification(timedRecurring.id)
            postDummyNotification(dateOnlyRecurring.id)

            val receiver = TaskCompleteReceiver()
            receiver.onReceive(application, TaskCompletionManager.buildCompleteIntent(application, timedRecurring.id))
            receiver.onReceive(application, TaskCompletionManager.buildCompleteIntent(application, dateOnlyRecurring.id))

            val deadline = System.currentTimeMillis() + 5_000L
            while ((taskDao.getTaskById(timedRecurring.id)?.isCompleted != true ||
                    taskDao.getTaskById(dateOnlyRecurring.id)?.isCompleted != true) &&
                System.currentTimeMillis() < deadline
            ) {
                Thread.sleep(25L)
            }

            val allTasks = taskDao.getTasksListByListId(list.id)
            val nextTimed = allTasks.firstOrNull {
                it.parentTaskId == null && !it.isCompleted && it.title == timedRecurring.title
            }
            val nextDateOnly = allTasks.firstOrNull {
                it.parentTaskId == null && !it.isCompleted && it.title == dateOnlyRecurring.title
            }
            assertNotNull(nextTimed)
            assertNotNull(nextDateOnly)
            assertEquals(13 * 60 + 15, nextTimed!!.dueTimeMinutes)
            assertNull(nextDateOnly!!.dueTimeMinutes)

            // Both next occurrences must be scheduled in AlarmManager (timed + Stage L date-only)
            val scheduledCodes = shadowAlarmManager.scheduledAlarms.map {
                Shadows.shadowOf(it.operation).requestCode
            }.toSet()
            assertTrue(scheduledCodes.contains(TaskReminderManager.alarmRequestCode(nextTimed.id)))
            assertTrue(scheduledCodes.contains(TaskReminderManager.alarmRequestCode(nextDateOnly.id)))

            // Notifications dismissed and no new notification posted
            assertTrue(Shadows.shadowOf(notificationManager).allNotifications.isEmpty())
        }

    @Test
    fun viewModel_toggleTaskCompletionWithResultInternal_andPublicTogglePreserveBehaviorAndCallbacks() =
        runBlocking {
            val list = TaskList(id = "vm-comp-list", name = "ویومدل تکمیل")
            taskDao.insertTaskList(list)
            val task = TaskItem(
                id = "vm-comp-1",
                listId = list.id,
                title = "مرور روزانه",
                dueDateJalali = "1490/08/10",
                dueTimeMinutes = 16 * 60,
                recurrenceType = TaskItem.RECURRENCE_DAILY,
                recurrenceInterval = 1
            )
            taskDao.insertTask(task)

            val vm = CartinoViewModel(application)
            vm.initialTasksSetupJob.join()

            val result = vm.toggleTaskCompletionWithResultInternal(
                taskId = task.id,
                todayJalali = "1490/08/10"
            )
            assertNotNull(result)
            assertTrue(result!!.first.isCompleted)
            val nextTask = result.second
            assertNotNull(nextTask)
            assertEquals("1490/08/11", nextTask!!.dueDateJalali)
            assertEquals(16 * 60, nextTask.dueTimeMinutes)
            assertEquals(1, shadowAlarmManager.scheduledAlarms.size)

            // Also verify public toggleTaskCompletion fires onSuccess and onNextOccurrenceCreated
            var callbackToggled: TaskItem? = null
            var callbackNext: TaskItem? = null
            vm.toggleTaskCompletion(
                taskId = nextTask.id,
                onSuccess = { callbackToggled = it },
                onNextOccurrenceCreated = { callbackNext = it }
            )
            val callbackDeadline = System.currentTimeMillis() + 5_000L
            while (callbackNext == null && System.currentTimeMillis() < callbackDeadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(25L)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertNotNull(callbackToggled)
            assertTrue(callbackToggled!!.isCompleted)
            assertNotNull(callbackNext)
        }
}
