package com.example

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.Data
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import com.example.data.local.CartinoDatabase
import com.example.data.local.TaskDao
import com.example.data.model.TaskItem
import com.example.data.model.TaskList
import com.example.ui.CartinoViewModel
import com.example.util.BackupPayload
import com.example.util.BackupSyncManager
import com.example.util.SecurityManager
import com.example.util.SyncLogger
import com.example.util.TaskAutoCleanManager
import com.example.util.TaskCompleteReceiver
import com.example.util.TaskCompletionManager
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
import java.util.concurrent.Executors

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TaskAutoCleanTest {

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
    fun backupPayloadV5_roundTripWithAutoCleanPolicies_preservesValidPolicies() = runBlocking {
        val list = TaskList(id = "v5-list", name = "پشتیبان")
        taskDao.insertTaskList(list)

        val countTask = TaskItem(
            id = "v5-count",
            listId = list.id,
            title = "مرور روزانه",
            dueDateJalali = "1405/08/10",
            recurrenceType = TaskItem.RECURRENCE_DAILY,
            autoCleanMode = TaskItem.AUTO_CLEAN_COUNT,
            autoCleanValue = 7
        )
        val ageTask = TaskItem(
            id = "v5-age",
            listId = list.id,
            title = "ارسال فاکتور",
            dueDateJalali = "1405/08/12",
            recurrenceType = TaskItem.RECURRENCE_MONTHLY,
            autoCleanMode = TaskItem.AUTO_CLEAN_AGE_DAYS,
            autoCleanValue = 30
        )
        val offTask = TaskItem(
            id = "v5-off",
            listId = list.id,
            title = "وظیفه بدون پاک‌سازی",
            autoCleanMode = TaskItem.AUTO_CLEAN_OFF,
            autoCleanValue = 0
        )
        taskDao.insertTasks(listOf(countTask, ageTask, offTask))

        val password = "BackupV5Strong!Pass"
        val encrypted = BackupSyncManager.createEncryptedBackupPayload(application, password)

        taskDao.clearAllTasks()
        taskDao.clearAllTaskLists()

        val result = BackupSyncManager.restoreFromEncryptedPayload(application, encrypted, password)
        assertEquals(3, result.restoredTasksCount)

        val restoredCount = taskDao.getTaskById("v5-count")!!
        assertEquals(TaskItem.AUTO_CLEAN_COUNT, restoredCount.autoCleanMode)
        assertEquals(7, restoredCount.autoCleanValue)

        val restoredAge = taskDao.getTaskById("v5-age")!!
        assertEquals(TaskItem.AUTO_CLEAN_AGE_DAYS, restoredAge.autoCleanMode)
        assertEquals(30, restoredAge.autoCleanValue)

        val restoredOff = taskDao.getTaskById("v5-off")!!
        assertEquals(TaskItem.AUTO_CLEAN_OFF, restoredOff.autoCleanMode)
        assertEquals(0, restoredOff.autoCleanValue)
    }

    @Test
    fun legacyPayloadsV1ToV4_withoutAutoCleanFields_restoreWithDefaultsZero() = runBlocking {
        val password = "LegacyV1ToV4!Pass"
        val v4WithoutAutoCleanJson = """
            {
              "version": 4,
              "totpSecret": "",
              "timestamp": 1730000000000,
              "totpRequired": false,
              "taskLists": [
                {
                  "id": "v4-list",
                  "name": "لیست قدیمی v4",
                  "sortOrder": 0,
                  "createdAt": 1000
                }
              ],
              "tasks": [
                {
                  "id": "v4-task",
                  "listId": "v4-list",
                  "parentTaskId": null,
                  "title": "وظیفه v4",
                  "details": "",
                  "dueDateJalali": "1405/07/01",
                  "dueTimeMinutes": 600,
                  "completedAt": null,
                  "sortOrder": 0,
                  "recurrenceType": 0,
                  "recurrenceInterval": 1,
                  "createdAt": 1000,
                  "updatedAt": 1000
                }
              ]
            }
        """.trimIndent()
        val encryptedV4 = SecurityManager.encryptData(v4WithoutAutoCleanJson, password.toCharArray())

        val meta = BackupSyncManager.inspectBackupMetadata(encryptedV4, password)
        assertFalse(meta.first)
        val res = BackupSyncManager.restoreFromEncryptedPayload(application, encryptedV4, password)
        assertEquals(1, res.restoredTasksCount)

        val restored = taskDao.getTaskById("v4-task")!!
        assertEquals(TaskItem.AUTO_CLEAN_OFF, restored.autoCleanMode)
        assertEquals(0, restored.autoCleanValue)

        // Also ensure v1..v3 JSON payloads are accepted by BackupSyncManager v5 ceiling
        val v1Json = """
            {"version":1,"totpSecret":"","timestamp":1700000000000,"totpRequired":false,"cards":[],"documents":[]}
        """.trimIndent()
        val resV1 = BackupSyncManager.restoreFromEncryptedPayload(
            application,
            SecurityManager.encryptData(v1Json, password.toCharArray()),
            password
        )
        assertEquals(0, resV1.restoredTasksCount)
    }

    @Test
    fun backupVersionGuard_acceptsVersion5AndRejectsVersion6() = runBlocking {
        val password = "VersionGuard!Pass"
        val v5Json = """
            {"version":5,"totpSecret":"","timestamp":1740000000000,"totpRequired":false,"taskLists":[],"tasks":[]}
        """.trimIndent()
        val encV5 = SecurityManager.encryptData(v5Json, password.toCharArray())
        val metaV5 = BackupSyncManager.inspectBackupMetadata(encV5, password)
        assertFalse(metaV5.first)
        val resV5 = BackupSyncManager.restoreFromEncryptedPayload(application, encV5, password)
        assertEquals(0, resV5.restoredTasksCount)

        val v6Json = """
            {"version":6,"totpSecret":"","timestamp":1740000000000,"totpRequired":false,"taskLists":[],"tasks":[]}
        """.trimIndent()
        val encV6 = SecurityManager.encryptData(v6Json, password.toCharArray())

        var inspectRejected = false
        try {
            BackupSyncManager.inspectBackupMetadata(encV6, password)
        } catch (_: IllegalArgumentException) {
            inspectRejected = true
        }
        assertTrue(inspectRejected)

        var restoreRejected = false
        try {
            BackupSyncManager.restoreFromEncryptedPayload(application, encV6, password)
        } catch (_: IllegalArgumentException) {
            restoreRejected = true
        }
        assertTrue(restoreRejected)
    }

    @Test
    fun restoreSanitization_resetsInvalidModesAndValues_andForcesOffOnSubtasks() = runBlocking {
        val password = "SanitizePolicy!Pass"
        val listJson = """{"id":"san-list","name":"پاک‌سازی ورودی","sortOrder":0,"createdAt":1000}"""
        val tasksJson = """
            [
              {"id":"t-bad-mode-neg","listId":"san-list","title":"مد منفی","autoCleanMode":-1,"autoCleanValue":5},
              {"id":"t-bad-mode-3","listId":"san-list","title":"مد ۳","autoCleanMode":3,"autoCleanValue":5},
              {"id":"t-count-zero","listId":"san-list","title":"تعداد صفر","autoCleanMode":1,"autoCleanValue":0},
              {"id":"t-count-over","listId":"san-list","title":"تعداد زیاد","autoCleanMode":1,"autoCleanValue":1001},
              {"id":"t-age-zero","listId":"san-list","title":"روز صفر","autoCleanMode":2,"autoCleanValue":0},
              {"id":"t-age-over","listId":"san-list","title":"روز زیاد","autoCleanMode":2,"autoCleanValue":3651},
              {"id":"t-off-nonzero","listId":"san-list","title":"خاموش با مقدار","autoCleanMode":0,"autoCleanValue":9},
              {"id":"t-valid-count-max","listId":"san-list","title":"تعداد معتبر","autoCleanMode":1,"autoCleanValue":1000},
              {"id":"t-valid-age-max","listId":"san-list","title":"روز معتبر","autoCleanMode":2,"autoCleanValue":3650},
              {"id":"t-sub","listId":"san-list","parentTaskId":"t-valid-count-max","title":"زیرکار","autoCleanMode":1,"autoCleanValue":5}
            ]
        """.trimIndent()
        val rawJson = """
            {
              "version": 5,
              "totpSecret": "",
              "timestamp": 1740000000000,
              "totpRequired": false,
              "taskLists": [$listJson],
              "tasks": $tasksJson
            }
        """.trimIndent()
        val encrypted = SecurityManager.encryptData(rawJson, password.toCharArray())
        BackupSyncManager.restoreFromEncryptedPayload(application, encrypted, password)

        for (invalidId in listOf(
            "t-bad-mode-neg",
            "t-bad-mode-3",
            "t-count-zero",
            "t-count-over",
            "t-age-zero",
            "t-age-over",
            "t-off-nonzero",
            "t-sub"
        )) {
            val loaded = taskDao.getTaskById(invalidId)!!
            assertEquals("Mode mismatch for $invalidId", TaskItem.AUTO_CLEAN_OFF, loaded.autoCleanMode)
            assertEquals("Value mismatch for $invalidId", 0, loaded.autoCleanValue)
        }

        val validCount = taskDao.getTaskById("t-valid-count-max")!!
        assertEquals(TaskItem.AUTO_CLEAN_COUNT, validCount.autoCleanMode)
        assertEquals(1000, validCount.autoCleanValue)

        val validAge = taskDao.getTaskById("t-valid-age-max")!!
        assertEquals(TaskItem.AUTO_CLEAN_AGE_DAYS, validAge.autoCleanMode)
        assertEquals(3650, validAge.autoCleanValue)
    }

    @Test
    fun pruneByCount_keepsNewestNCompletedAndDeletesOlderOnesAndLogs() = runBlocking {
        val list = TaskList(id = "prune-list", name = "تعداد")
        taskDao.insertTaskList(list)

        val items = (1..5).map { idx ->
            TaskItem(
                id = "occ-$idx",
                listId = list.id,
                title = "  گزارش روزانه  ",
                completedAt = idx * 10_000L,
                recurrenceType = TaskItem.RECURRENCE_DAILY,
                autoCleanMode = TaskItem.AUTO_CLEAN_COUNT,
                autoCleanValue = 2
            )
        }
        taskDao.insertTasks(items)

        val deleted = TaskAutoCleanManager.pruneByCount(application, items.last())
        assertEquals(3, deleted)

        val remainingIds = taskDao.getTasksListByListId(list.id).map { it.id }.toSet()
        assertEquals(setOf("occ-4", "occ-5"), remainingIds)
        assertTrue(SyncLogger.getAllLogsText().contains("[TASK_AUTOCLEAN]"))
    }

    @Test
    fun sweepByAge_deletesStrictlyOlderThanXDays_andRespectsExactBoundary() = runBlocking {
        val list = TaskList(id = "age-list", name = "زمانی")
        taskDao.insertTaskList(list)

        val now = 1_800_000_000_000L
        val sevenDaysMs = 7L * TaskAutoCleanManager.DAY_MILLIS

        // Exact boundary (now - 7 days) -> MUST be kept (not strictly older)
        val exactBoundary = TaskItem(
            id = "age-boundary",
            listId = list.id,
            title = "مرز دقیق",
            completedAt = now - sevenDaysMs,
            autoCleanMode = TaskItem.AUTO_CLEAN_AGE_DAYS,
            autoCleanValue = 7
        )
        // 1 ms strictly older -> MUST be deleted
        val oneMsOlder = TaskItem(
            id = "age-expired",
            listId = list.id,
            title = "منقضی‌شده",
            completedAt = now - sevenDaysMs - 1L,
            autoCleanMode = TaskItem.AUTO_CLEAN_AGE_DAYS,
            autoCleanValue = 7
        )
        // Own policy 30 days, completed 10 days ago -> MUST be kept
        val longerPolicy = TaskItem(
            id = "age-30d",
            listId = list.id,
            title = "سیاست ۳۰ روزه",
            completedAt = now - 10L * TaskAutoCleanManager.DAY_MILLIS,
            autoCleanMode = TaskItem.AUTO_CLEAN_AGE_DAYS,
            autoCleanValue = 30
        )
        taskDao.insertTasks(listOf(exactBoundary, oneMsOlder, longerPolicy))

        val deleted = TaskAutoCleanManager.sweepByAge(application, nowMillis = now)
        assertEquals(1, deleted)
        assertNull(taskDao.getTaskById("age-expired"))
        assertNotNull(taskDao.getTaskById("age-boundary"))
        assertNotNull(taskDao.getTaskById("age-30d"))
        assertTrue(SyncLogger.getAllLogsText().contains("[TASK_AUTOCLEAN]"))
    }

    @Test
    fun autoClean_neverDeletesActiveTasksOrNextRecurringOccurrence() = runBlocking {
        val list = TaskList(id = "guard-active-list", name = "محافظ")
        taskDao.insertTaskList(list)

        val now = 1_800_000_000_000L
        val oldCompleted1 = TaskItem(
            id = "done-1",
            listId = list.id,
            title = "مرتب‌سازی",
            dueDateJalali = "1490/01/01",
            completedAt = 10_000L,
            recurrenceType = TaskItem.RECURRENCE_DAILY,
            autoCleanMode = TaskItem.AUTO_CLEAN_COUNT,
            autoCleanValue = 1
        )
        val activeSameSeriesAgePolicy = TaskItem(
            id = "active-old-created",
            listId = list.id,
            title = "مرتب‌سازی",
            dueDateJalali = "1490/08/01",
            completedAt = null,
            recurrenceType = TaskItem.RECURRENCE_DAILY,
            createdAt = 1_000L,
            updatedAt = 1_000L,
            autoCleanMode = TaskItem.AUTO_CLEAN_AGE_DAYS,
            autoCleanValue = 1
        )
        val activeToComplete = TaskItem(
            id = "active-to-complete",
            listId = list.id,
            title = "مرتب‌سازی",
            dueDateJalali = "1490/08/10",
            completedAt = null,
            recurrenceType = TaskItem.RECURRENCE_DAILY,
            autoCleanMode = TaskItem.AUTO_CLEAN_COUNT,
            autoCleanValue = 1
        )
        taskDao.insertTasks(listOf(oldCompleted1, activeSameSeriesAgePolicy, activeToComplete))

        // Age sweep must NOT touch uncompleted task even with very old createdAt
        assertEquals(0, TaskAutoCleanManager.sweepByAge(application, nowMillis = now))
        assertNotNull(taskDao.getTaskById("active-old-created"))

        // Completing activeToComplete triggers pruneByCount (keep 1), deleting done-1 but preserving active next occurrence
        val result = TaskCompletionManager.toggleTaskCompletion(
            context = application,
            taskId = activeToComplete.id,
            todayJalali = "1490/08/10"
        )
        assertNotNull(result)
        val nextOccurrence = result!!.second
        assertNotNull(nextOccurrence)

        assertNull(taskDao.getTaskById("done-1"))
        assertNotNull(taskDao.getTaskById(activeToComplete.id))
        assertNotNull(taskDao.getTaskById(nextOccurrence!!.id))
        assertNotNull(taskDao.getTaskById("active-old-created"))
    }

    @Test
    fun autoClean_deletionCancelsAlarmDismissesNotificationDeletesSubtasksAndClearsNotifiedFlag() =
        runBlocking {
            val list = TaskList(id = "cleanup-list", name = "پاک‌سازی منابع")
            taskDao.insertTaskList(list)

            val now = 1_800_000_000_000L
            val expiredParent = TaskItem(
                id = "expired-with-alarm",
                listId = list.id,
                title = "بایگانی شود",
                dueDateJalali = "1490/08/10",
                dueTimeMinutes = 600,
                completedAt = now - 5L * TaskAutoCleanManager.DAY_MILLIS,
                autoCleanMode = TaskItem.AUTO_CLEAN_AGE_DAYS,
                autoCleanValue = 3
            )
            val childSub = TaskItem(
                id = "expired-child-sub",
                listId = list.id,
                parentTaskId = expiredParent.id,
                title = "زیرکار بایگانی"
            )
            taskDao.insertTasks(listOf(expiredParent, childSub))

            // Simulate leftover alarm, notification, and notified flag
            TaskReminderManager.scheduleTaskReminder(application, expiredParent.copy(completedAt = null))
            TaskReminderManager.markTaskNotified(application, expiredParent.id)
            postDummyNotification(expiredParent.id)
            assertEquals(1, shadowAlarmManager.scheduledAlarms.size)
            assertNotNull(
                Shadows.shadowOf(notificationManager)
                    .getNotification(TaskNotificationManager.notificationIdForTask(expiredParent.id))
            )

            val deleted = TaskAutoCleanManager.sweepByAge(application, nowMillis = now)
            assertEquals(1, deleted)
            assertNull(taskDao.getTaskById(expiredParent.id))
            assertNull(taskDao.getTaskById(childSub.id))
            assertTrue(shadowAlarmManager.scheduledAlarms.isEmpty())
            assertFalse(TaskReminderManager.isTaskNotified(application, expiredParent.id))
            assertNull(
                Shadows.shadowOf(notificationManager)
                    .getNotification(TaskNotificationManager.notificationIdForTask(expiredParent.id))
            )
        }

    @Test
    fun recurringCompletion_inheritsPolicyToNextOccurrence_forcesOffOnSubtasks_andPrunesViaBothPaths() =
        runBlocking {
            val list = TaskList(id = "inherit-list", name = "ارث‌بری")
            taskDao.insertTaskList(list)

            // Pre-existing completed occurrence in series
            val olderDone = TaskItem(
                id = "inherit-old-done",
                listId = list.id,
                title = "پرداخت قبض",
                dueDateJalali = "1490/06/01",
                completedAt = 5_000L,
                recurrenceType = TaskItem.RECURRENCE_MONTHLY,
                autoCleanMode = TaskItem.AUTO_CLEAN_COUNT,
                autoCleanValue = 1
            )
            val activeParent = TaskItem(
                id = "inherit-active",
                listId = list.id,
                title = "پرداخت قبض",
                dueDateJalali = "1490/07/01",
                dueTimeMinutes = 540,
                recurrenceType = TaskItem.RECURRENCE_MONTHLY,
                autoCleanMode = TaskItem.AUTO_CLEAN_COUNT,
                autoCleanValue = 1
            )
            val sub = TaskItem(
                id = "inherit-sub",
                listId = list.id,
                parentTaskId = activeParent.id,
                title = "چک کردن مبلغ",
                autoCleanMode = TaskItem.AUTO_CLEAN_COUNT,
                autoCleanValue = 5
            )
            taskDao.insertTasks(listOf(olderDone, activeParent, sub))

            // Complete via notification receiver path
            TaskCompleteReceiver().onReceive(
                application,
                TaskCompletionManager.buildCompleteIntent(application, activeParent.id)
            )

            val deadline = System.currentTimeMillis() + 5_000L
            while (taskDao.getTaskById(olderDone.id) != null && System.currentTimeMillis() < deadline) {
                Thread.sleep(25L)
            }

            // Oldest completed pruned (keep last 1 -> activeParent kept, olderDone deleted)
            assertNull(taskDao.getTaskById(olderDone.id))
            assertTrue(taskDao.getTaskById(activeParent.id)!!.isCompleted)

            // Next occurrence created and inherited parent policy; subtask forced OFF/0
            val nextParent = taskDao.getTasksListByListId(list.id)
                .firstOrNull { it.parentTaskId == null && !it.isCompleted }
            assertNotNull(nextParent)
            assertEquals(TaskItem.AUTO_CLEAN_COUNT, nextParent!!.autoCleanMode)
            assertEquals(1, nextParent.autoCleanValue)

            val nextSub = taskDao.getSubtasksListByParentId(nextParent.id).single()
            assertEquals(TaskItem.AUTO_CLEAN_OFF, nextSub.autoCleanMode)
            assertEquals(0, nextSub.autoCleanValue)
        }

    @Test
    fun seriesIdentity_differentListOrDifferentRecurrenceIsNeverDeleted() = runBlocking {
        val listA = TaskList(id = "list-A", name = "لیست الف")
        val listB = TaskList(id = "list-B", name = "لیست ب")
        taskDao.insertTaskList(listA)
        taskDao.insertTaskList(listB)

        val a1 = TaskItem(
            id = "a1",
            listId = listA.id,
            title = "یادداشت هفتگی",
            completedAt = 1_000L,
            recurrenceType = TaskItem.RECURRENCE_WEEKLY,
            autoCleanMode = TaskItem.AUTO_CLEAN_COUNT,
            autoCleanValue = 1
        )
        val a2 = TaskItem(
            id = "a2",
            listId = listA.id,
            title = "  یادداشت هفتگی ",
            completedAt = 2_000L,
            recurrenceType = TaskItem.RECURRENCE_WEEKLY,
            autoCleanMode = TaskItem.AUTO_CLEAN_COUNT,
            autoCleanValue = 1
        )
        val otherListSameTitle = TaskItem(
            id = "b1",
            listId = listB.id,
            title = "یادداشت هفتگی",
            completedAt = 500L,
            recurrenceType = TaskItem.RECURRENCE_WEEKLY,
            autoCleanMode = TaskItem.AUTO_CLEAN_COUNT,
            autoCleanValue = 1
        )
        val sameListDifferentRecurrence = TaskItem(
            id = "a-daily",
            listId = listA.id,
            title = "یادداشت هفتگی",
            completedAt = 400L,
            recurrenceType = TaskItem.RECURRENCE_DAILY,
            autoCleanMode = TaskItem.AUTO_CLEAN_COUNT,
            autoCleanValue = 1
        )
        taskDao.insertTasks(listOf(a1, a2, otherListSameTitle, sameListDifferentRecurrence))

        val deleted = TaskAutoCleanManager.pruneByCount(application, a2)
        assertEquals(1, deleted)
        assertNull(taskDao.getTaskById("a1"))
        assertNotNull(taskDao.getTaskById("a2"))
        assertNotNull(taskDao.getTaskById("b1"))
        assertNotNull(taskDao.getTaskById("a-daily"))
    }

    @Test
    fun offPolicyAndInvalidValues_performNoDeletion() = runBlocking {
        val list = TaskList(id = "off-list", name = "خاموش")
        taskDao.insertTaskList(list)

        val offOld = TaskItem(
            id = "off-1",
            listId = list.id,
            title = "عادی",
            completedAt = 100L,
            recurrenceType = TaskItem.RECURRENCE_DAILY,
            autoCleanMode = TaskItem.AUTO_CLEAN_OFF,
            autoCleanValue = 1
        )
        val off2 = offOld.copy(id = "off-2", completedAt = 200L)
        val invalidCountZero = TaskItem(
            id = "inv-cnt-0",
            listId = list.id,
            title = "نامعتبر",
            completedAt = 100L,
            autoCleanMode = TaskItem.AUTO_CLEAN_COUNT,
            autoCleanValue = 0
        )
        val invalidAgeOver = TaskItem(
            id = "inv-age-over",
            listId = list.id,
            title = "نامعتبر سن",
            completedAt = 100L,
            autoCleanMode = TaskItem.AUTO_CLEAN_AGE_DAYS,
            autoCleanValue = 9999
        )
        taskDao.insertTasks(listOf(offOld, off2, invalidCountZero, invalidAgeOver))

        assertEquals(0, TaskAutoCleanManager.pruneByCount(application, off2))
        assertEquals(0, TaskAutoCleanManager.pruneByCount(application, invalidCountZero))
        assertEquals(0, TaskAutoCleanManager.sweepByAge(application, nowMillis = 1_900_000_000_000L))
        assertEquals(4, taskDao.getTasksListByListId(list.id).size)
    }

    @Test
    fun triggers_taskDueWorkerAndViewModelInitRunAgeSweep() = runBlocking {
        val list = TaskList(id = "trigger-list", name = "تریگر")
        taskDao.insertTaskList(list)

        val now = System.currentTimeMillis()
        val expiredForWorker = TaskItem(
            id = "trig-worker-expired",
            listId = list.id,
            title = "منقضی کارگر",
            completedAt = now - 5L * TaskAutoCleanManager.DAY_MILLIS,
            autoCleanMode = TaskItem.AUTO_CLEAN_AGE_DAYS,
            autoCleanValue = 2
        )
        val freshKeep = TaskItem(
            id = "trig-keep",
            listId = list.id,
            title = "تازه",
            completedAt = now - TaskAutoCleanManager.DAY_MILLIS,
            autoCleanMode = TaskItem.AUTO_CLEAN_AGE_DAYS,
            autoCleanValue = 5
        )
        taskDao.insertTasks(listOf(expiredForWorker, freshKeep))

        val workResult = TaskDueWorker.executeDoWork(application, Data.EMPTY)
        assertEquals(ListenableWorker.Result.success(), workResult)

        assertNull(taskDao.getTaskById("trig-worker-expired"))
        assertNotNull(taskDao.getTaskById("trig-keep"))

        // Also verify CartinoViewModel.init invokes sweepByAge cleanly
        val expiredForInit = TaskItem(
            id = "trig-init-expired",
            listId = list.id,
            title = "منقضی شروع اپ",
            completedAt = now - 10L * TaskAutoCleanManager.DAY_MILLIS,
            autoCleanMode = TaskItem.AUTO_CLEAN_AGE_DAYS,
            autoCleanValue = 3
        )
        taskDao.insertTask(expiredForInit)

        val vm = CartinoViewModel(application)
        vm.initialTasksSetupJob.join()

        assertNull(taskDao.getTaskById("trig-init-expired"))
        assertNotNull(taskDao.getTaskById("trig-keep"))
    }
}
