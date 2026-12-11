package com.example

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.example.data.local.CartinoDatabase
import com.example.data.local.TaskDao
import com.example.data.model.DocumentGroup
import com.example.data.model.PasswordGroup
import com.example.data.model.TaskItem
import com.example.data.model.TaskList
import com.example.ui.CartinoViewModel
import com.example.ui.SyncUiState
import com.example.ui.components.BackupScopeDialog
import com.example.ui.components.ScopeDialogMode
import com.example.ui.theme.CartinoTheme
import com.example.util.BackupPayload
import com.example.util.BackupSyncManager
import com.example.util.JalaliCalendarHelper
import com.example.util.SecurityManager
import com.example.util.TaskReminderManager
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.first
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executors

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TaskBackupTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var application: Application
    private lateinit var db: CartinoDatabase
    private lateinit var taskDao: TaskDao
    private lateinit var workManager: WorkManager

    private val moshi = Moshi.Builder()
        .add(KotlinJsonAdapterFactory())
        .build()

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

        db = CartinoDatabase.getDatabase(application)
        taskDao = db.taskDao()
        clearAllDbTables()
    }

    @After
    fun tearDown(): Unit = runBlocking {
        runCatching { workManager.cancelAllWork().result.get() }
        clearAllDbTables()
    }

    private suspend fun clearAllDbTables() {
        taskDao.clearAllTasks()
        taskDao.clearAllTaskLists()
        db.bankCardDao().clearAll()
        db.identityDocumentDao().clearAll()
        db.identityDocumentDao().clearAllGroups()
        db.passwordDao().clearAllEntries()
        db.passwordDao().clearAllGroups()
    }

    private suspend fun seedTaskData(): Triple<TaskList, TaskList, List<TaskItem>> {
        val list1 = TaskList(id = "list-default", name = TaskList.DEFAULT_NAME, sortOrder = 0, createdAt = 1000L)
        val list2 = TaskList(id = "list-work", name = "کار", sortOrder = 1, createdAt = 2000L)
        taskDao.insertTaskList(list1)
        taskDao.insertTaskList(list2)

        val p1 = TaskItem(
            id = "task-p1",
            listId = list1.id,
            parentTaskId = null,
            title = "پرداخت قبض برق",
            details = "شماره شناسه 12345",
            dueDateJalali = "1405/08/10",
            dueTimeMinutes = 9 * 60 + 30,
            completedAt = null,
            sortOrder = 0,
            recurrenceType = TaskItem.RECURRENCE_MONTHLY,
            recurrenceInterval = 1,
            createdAt = 3000L,
            updatedAt = 3100L
        )
        val p2Completed = TaskItem(
            id = "task-p2",
            listId = list2.id,
            parentTaskId = null,
            title = "ارسال قرارداد",
            details = "پیوست PDF",
            dueDateJalali = "1405/07/01",
            dueTimeMinutes = null,
            completedAt = 50000L,
            sortOrder = 0,
            recurrenceType = TaskItem.RECURRENCE_NONE,
            recurrenceInterval = 1,
            createdAt = 4000L,
            updatedAt = 50000L
        )
        val sub1 = TaskItem(
            id = "task-s1",
            listId = list1.id,
            parentTaskId = p1.id,
            title = "گرفتن تاییدیه",
            details = "",
            dueDateJalali = "",
            dueTimeMinutes = null,
            completedAt = 4500L,
            sortOrder = 0,
            recurrenceType = TaskItem.RECURRENCE_NONE,
            recurrenceInterval = 1,
            createdAt = 3500L,
            updatedAt = 4500L
        )
        val tasks = listOf(p1, p2Completed, sub1)
        taskDao.insertTasks(tasks)
        return Triple(list1, list2, tasks)
    }

    @Test
    fun backupV4_roundTrip_preservesAllTaskFieldsAndExcludesDevicePrefs() = runBlocking {
        val (list1, list2, _) = seedTaskData()

        // Set device prefs that MUST NOT enter the payload
        val prefs = application.getSharedPreferences("cartino_prefs", Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean("task_reminders_enabled", false)
            .putString("tasks_sort_mode", "DUE_DATE")
            .putBoolean("task_notified_task-p1", true)
            .commit()

        val password = "StrongBackupV4Pass!2026"
        val encrypted = BackupSyncManager.createEncryptedBackupPayload(application, password)

        // Inspect metadata accepts v4
        val metadata = BackupSyncManager.inspectBackupMetadata(encrypted, password)
        assertFalse(metadata.first)
        assertFalse(metadata.second)

        // Verify decrypted JSON contains version 4, all task fields, and excludes device prefs
        val decryptedJson = SecurityManager.decryptData(encrypted, password.toCharArray())
        assertFalse(decryptedJson.contains("task_reminders_enabled"))
        assertFalse(decryptedJson.contains("tasks_sort_mode"))
        assertFalse(decryptedJson.contains("task_notified_"))
        val parsedPayload = moshi.adapter(BackupPayload::class.java).fromJson(decryptedJson)!!
        assertEquals(4, parsedPayload.version)
        assertEquals(2, parsedPayload.taskLists.size)
        assertEquals(3, parsedPayload.tasks.size)

        // Clear DB and restore
        clearAllDbTables()
        val result = BackupSyncManager.restoreFromEncryptedPayload(application, encrypted, password)
        assertEquals(2, result.newTaskListsCount)
        assertEquals(0, result.reusedTaskListsCount)
        assertEquals(3, result.restoredTasksCount)
        assertEquals(0, result.skippedTasksCount)

        val restoredLists = taskDao.getAllTaskListsList()
        assertEquals(listOf(list1.id, list2.id), restoredLists.map { it.id })

        val p1 = taskDao.getTaskById("task-p1")!!
        assertEquals("پرداخت قبض برق", p1.title)
        assertEquals("شماره شناسه 12345", p1.details)
        assertEquals("1405/08/10", p1.dueDateJalali)
        assertEquals(570, p1.dueTimeMinutes)
        assertNull(p1.completedAt)
        assertEquals(TaskItem.RECURRENCE_MONTHLY, p1.recurrenceType)
        assertEquals(1, p1.recurrenceInterval)
        assertEquals(3000L, p1.createdAt)
        assertEquals(3100L, p1.updatedAt)

        val p2 = taskDao.getTaskById("task-p2")!!
        assertEquals(50000L, p2.completedAt)
        assertNull(p2.dueTimeMinutes)

        val s1 = taskDao.getTaskById("task-s1")!!
        assertEquals("task-p1", s1.parentTaskId)
        assertEquals(4500L, s1.completedAt)
    }

    @Test
    fun legacyPayloadsV1V2V3_restoreIdenticallyWithoutTouchingLocalTasks() = runBlocking {
        val localList = TaskList(id = "local-l", name = "لیست محلی", sortOrder = 0)
        val localTask = TaskItem(id = "local-t", listId = localList.id, title = "وظیفه محلی موجود")
        taskDao.insertTaskList(localList)
        taskDao.insertTask(localTask)

        val password = "LegacyCompat!Pass"
        val v1Json = """
            {
              "version": 1,
              "totpSecret": "",
              "timestamp": 1700000000000,
              "totpRequired": false,
              "cards": [],
              "documents": []
            }
        """.trimIndent()
        val v2Json = """
            {
              "version": 2,
              "totpSecret": "",
              "timestamp": 1700000000000,
              "totpRequired": false,
              "cards": [],
              "documents": [],
              "passwordGroups": [
                {
                  "id": "pg-v2",
                  "name": "گروه پسورد v2",
                  "createdAt": 1700000000000
                }
              ],
              "passwordEntries": []
            }
        """.trimIndent()
        val v3Payload = BackupPayload(
            version = 3,
            documentGroups = listOf(DocumentGroup(id = "dg-v3", name = "مدارک v3"))
        )
        val v3Json = moshi.adapter(BackupPayload::class.java).toJson(v3Payload)

        for ((ver, json) in listOf(1 to v1Json, 2 to v2Json, 3 to v3Json)) {
            val enc = SecurityManager.encryptData(json, password.toCharArray())
            val res = BackupSyncManager.restoreFromEncryptedPayload(application, enc, password)
            assertEquals("Failed for v$ver", 0, res.newTaskListsCount)
            assertEquals("Failed for v$ver", 0, res.reusedTaskListsCount)
            assertEquals("Failed for v$ver", 0, res.restoredTasksCount)
            assertEquals("Failed for v$ver", 0, res.skippedTasksCount)
        }

        assertEquals(1, db.passwordDao().getAllGroups().first().size)
        assertEquals(1, db.identityDocumentDao().getAllGroups().first().size)
        assertEquals("وظیفه محلی موجود", taskDao.getTaskById("local-t")?.title)
        assertEquals(1, taskDao.getAllTasksList().size)
    }

    @Test
    fun unsupportedVersionAboveCeiling_isRejected() = runBlocking {
        val password = "FutureVersionPass!"
        val v5Json = """
            {
              "version": 5,
              "totpSecret": "",
              "timestamp": 1700000000000,
              "totpRequired": false
            }
        """.trimIndent()
        val encrypted = SecurityManager.encryptData(v5Json, password.toCharArray())

        var inspectFailed = false
        try {
            BackupSyncManager.inspectBackupMetadata(encrypted, password)
        } catch (_: IllegalArgumentException) {
            inspectFailed = true
        }
        assertTrue(inspectFailed)

        var restoreFailed = false
        try {
            BackupSyncManager.restoreFromEncryptedPayload(application, encrypted, password)
        } catch (_: IllegalArgumentException) {
            restoreFailed = true
        }
        assertTrue(restoreFailed)
    }

    @Test
    fun incrementalRestore_reusesSameNameListCaseInsensitiveTrimmed_andReassignsCollidingListId() = runBlocking {
        val localWork = TaskList(id = "local-work-id", name = "Work", sortOrder = 0)
        val localFinance = TaskList(id = "collide-id", name = "مالی", sortOrder = 1)
        taskDao.insertTaskList(localWork)
        taskDao.insertTaskList(localFinance)

        val backupLists = listOf(
            TaskList(id = "backup-work-id", name = "  work  ", sortOrder = 0),
            TaskList(id = "collide-id", name = "خرید", sortOrder = 1)
        )
        val backupTasks = listOf(
            TaskItem(id = "t-in-work", listId = "backup-work-id", title = "کار اول"),
            TaskItem(id = "t-in-shop", listId = "collide-id", title = "خرید میوه")
        )
        val enc = encryptPayload(BackupPayload(version = 4, taskLists = backupLists, tasks = backupTasks), "Pass!123")
        val result = BackupSyncManager.restoreFromEncryptedPayload(application, enc, "Pass!123")

        assertEquals(1, result.reusedTaskListsCount)
        assertEquals(1, result.newTaskListsCount)
        assertEquals(2, result.restoredTasksCount)

        val allLists = taskDao.getAllTaskListsList()
        assertEquals(3, allLists.size)
        val shoppingList = allLists.first { it.name == "خرید" }
        assertNotEquals("collide-id", shoppingList.id)
        assertEquals("مالی", taskDao.getTaskListById("collide-id")?.name)

        assertEquals("local-work-id", taskDao.getTaskById("t-in-work")?.listId)
        assertEquals(shoppingList.id, taskDao.getTaskById("t-in-shop")?.listId)
    }

    @Test
    fun incrementalRestore_skipsDuplicateTaskIdsWithoutOverwritingLocalData() = runBlocking {
        val list = TaskList(id = "l1", name = TaskList.DEFAULT_NAME, sortOrder = 0)
        taskDao.insertTaskList(list)
        val existingTask = TaskItem(
            id = "dup-task",
            listId = list.id,
            title = "عنوان محلی دست‌نخورده",
            details = "جزئیات محلی",
            sortOrder = 0
        )
        taskDao.insertTask(existingTask)

        val payload = BackupPayload(
            version = 4,
            taskLists = listOf(TaskList(id = "l1", name = TaskList.DEFAULT_NAME, sortOrder = 0)),
            tasks = listOf(
                TaskItem(id = "dup-task", listId = "l1", title = "عنوان جدید بک‌آپ", details = "تغییریافته", sortOrder = 0),
                TaskItem(id = "new-task", listId = "l1", title = "وظیفه جدید", sortOrder = 1)
            )
        )
        val result = BackupSyncManager.restoreFromEncryptedPayload(
            application,
            encryptPayload(payload, "Pass!123"),
            "Pass!123"
        )

        assertEquals(1, result.skippedTasksCount)
        assertEquals(1, result.restoredTasksCount)
        val kept = taskDao.getTaskById("dup-task")!!
        assertEquals("عنوان محلی دست‌نخورده", kept.title)
        assertEquals("جزئیات محلی", kept.details)
        assertNotNull(taskDao.getTaskById("new-task"))
    }

    @Test
    fun incrementalRestore_shuffledPayload_processesParentBeforeChildAndAppendsPreservingOrder() = runBlocking {
        val list = TaskList(id = "l-order", name = TaskList.DEFAULT_NAME, sortOrder = 0)
        taskDao.insertTaskList(list)
        // Existing local tasks with gap sortOrders (0 and 4)
        taskDao.insertTasks(
            listOf(
                TaskItem(id = "local-1", listId = list.id, title = "محلی ۱", sortOrder = 0, createdAt = 100L),
                TaskItem(id = "local-2", listId = list.id, title = "محلی ۲", sortOrder = 4, createdAt = 200L)
            )
        )

        // Shuffled payload: subtasks come BEFORE their parents, and p1 has sortOrder=2 while p2 has sortOrder=9
        val shuffledTasks = listOf(
            TaskItem(id = "sub-b", listId = list.id, parentTaskId = "p-2", title = "زیرکار ب", sortOrder = 5),
            TaskItem(id = "sub-a", listId = list.id, parentTaskId = "p-2", title = "زیرکار الف", sortOrder = 1),
            TaskItem(id = "p-2", listId = list.id, parentTaskId = null, title = "والد دوم", sortOrder = 9),
            TaskItem(id = "p-1", listId = list.id, parentTaskId = null, title = "والد اول", sortOrder = 2)
        )
        val payload = BackupPayload(
            version = 4,
            taskLists = listOf(list),
            tasks = shuffledTasks
        )
        val result = BackupSyncManager.restoreFromEncryptedPayload(
            application,
            encryptPayload(payload, "Pass!123"),
            "Pass!123"
        )
        assertEquals(4, result.restoredTasksCount)

        val topLevelOrdered = taskDao.getTasksInScope(list.id, null)
        assertEquals(listOf("local-1", "local-2", "p-1", "p-2"), topLevelOrdered.map { it.id })
        assertEquals(listOf(0, 1, 2, 3), topLevelOrdered.map { it.sortOrder })

        val subtasksOrdered = taskDao.getTasksInScope(list.id, "p-2")
        assertEquals(listOf("sub-a", "sub-b"), subtasksOrdered.map { it.id })
        assertEquals(listOf(0, 1), subtasksOrdered.map { it.sortOrder })
    }

    @Test
    fun incrementalRestore_missingParent_promotesDefensivelyToTopLevel() = runBlocking {
        val list = TaskList(id = "l1", name = TaskList.DEFAULT_NAME, sortOrder = 0)
        val orphan = TaskItem(
            id = "orphan-sub",
            listId = list.id,
            parentTaskId = "non-existent-parent",
            title = "زیرکار بی‌والد",
            dueDateJalali = "1405/09/01"
        )
        val payload = BackupPayload(
            version = 4,
            taskLists = listOf(list),
            tasks = listOf(orphan)
        )

        val result = BackupSyncManager.restoreFromEncryptedPayload(
            application,
            encryptPayload(payload, "Pass!123"),
            "Pass!123"
        )
        assertEquals(1, result.restoredTasksCount)
        val restored = taskDao.getTaskById("orphan-sub")!!
        assertNull(restored.parentTaskId)
        assertEquals("1405/09/01", restored.dueDateJalali)
    }

    @Test
    fun incrementalRestore_missingList_ensuresDefaultListAndPlacesTaskInsideIt() = runBlocking {
        // Start with completely empty DB (no lists)
        assertTrue(taskDao.getAllTaskListsList().isEmpty())

        val taskWithMissingList = TaskItem(
            id = "task-missing-list",
            listId = "unknown-list-id",
            title = "وظیفه بدون لیست"
        )
        val payload = BackupPayload(
            version = 4,
            taskLists = emptyList(),
            tasks = listOf(taskWithMissingList)
        )

        val result = BackupSyncManager.restoreFromEncryptedPayload(
            application,
            encryptPayload(payload, "Pass!123"),
            "Pass!123"
        )
        assertEquals(1, result.restoredTasksCount)

        val lists = taskDao.getAllTaskListsList()
        assertEquals(1, lists.size)
        assertEquals(TaskList.DEFAULT_NAME, lists.single().name)
        val restored = taskDao.getTaskById("task-missing-list")!!
        assertEquals(lists.single().id, restored.listId)
    }

    @Test
    fun incrementalRestore_deepChainAndForbiddenSubtaskFields_flattensAndNeutralizes() = runBlocking {
        val list = TaskList(id = "l1", name = TaskList.DEFAULT_NAME, sortOrder = 0)
        // Shuffled deep chain A -> B -> C where subtasks contain forbidden fields
        val taskC = TaskItem(
            id = "node-c",
            listId = list.id,
            parentTaskId = "node-b",
            title = "سطح دو",
            details = "جزئیات غیرمجاز C",
            dueDateJalali = "1405/10/10",
            dueTimeMinutes = 600,
            recurrenceType = TaskItem.RECURRENCE_DAILY,
            recurrenceInterval = 3
        )
        val taskB = TaskItem(
            id = "node-b",
            listId = list.id,
            parentTaskId = "node-a",
            title = "سطح یک",
            details = "جزئیات غیرمجاز B",
            dueDateJalali = "1405/10/05",
            dueTimeMinutes = 480,
            recurrenceType = TaskItem.RECURRENCE_WEEKLY,
            recurrenceInterval = 2
        )
        val taskA = TaskItem(
            id = "node-a",
            listId = list.id,
            parentTaskId = null,
            title = "ریشه"
        )

        val payload = BackupPayload(
            version = 4,
            taskLists = listOf(list),
            tasks = listOf(taskC, taskB, taskA)
        )
        val result = BackupSyncManager.restoreFromEncryptedPayload(
            application,
            encryptPayload(payload, "Pass!123"),
            "Pass!123"
        )
        assertEquals(3, result.restoredTasksCount)

        val savedA = taskDao.getTaskById("node-a")!!
        val savedB = taskDao.getTaskById("node-b")!!
        val savedC = taskDao.getTaskById("node-c")!!

        assertNull(savedA.parentTaskId)
        assertEquals("node-a", savedB.parentTaskId)
        // Depth > 1 flattened directly to root node-a
        assertEquals("node-a", savedC.parentTaskId)

        for (sub in listOf(savedB, savedC)) {
            assertEquals("", sub.details)
            assertEquals("", sub.dueDateJalali)
            assertNull(sub.dueTimeMinutes)
            assertEquals(TaskItem.RECURRENCE_NONE, sub.recurrenceType)
            assertEquals(1, sub.recurrenceInterval)
        }
    }

    @Test
    fun viewModelLocalRestore_reschedulesTimedReminders_andLeavesMessageUnchangedWhenNoTasks(): Unit = runBlocking {
        val viewModel = CartinoViewModel(application)
        viewModel.ensureDefaultTaskListInternal()

        val futureDate = JalaliCalendarHelper.addDaysToJalaliDate(
            JalaliCalendarHelper.getCurrentJalaliDate(),
            5
        ).toString()

        // 1. Restore V4 backup with a future timed task -> schedules WorkManager + appends task counts
        val list = TaskList(id = "l-rem", name = "یادآوری", sortOrder = 0)
        val futureTimedTask = TaskItem(
            id = "t-future-rem",
            listId = list.id,
            title = "جلسه مهم",
            dueDateJalali = futureDate,
            dueTimeMinutes = 11 * 60 + 15
        )
        val v4Enc = encryptPayload(
            BackupPayload(version = 4, taskLists = listOf(list), tasks = listOf(futureTimedTask)),
            "VmRestorePass!1"
        )
        val v4File = File(application.cacheDir, "v4_backup_test.enc").apply { writeText(v4Enc) }

        viewModel.restoreLocalBackupFromUri(Uri.fromFile(v4File), "VmRestorePass!1")
        waitUntilSyncStateSettled(viewModel)

        val v4State = viewModel.syncState.value as SyncUiState.Success
        assertTrue("Expected task list count in message: ${v4State.message}", v4State.message.contains("لیست وظیفه"))
        assertTrue("Expected task count in message: ${v4State.message}", v4State.message.contains("1 وظیفه"))

        val alarmManager = application.getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager
        val shadowAlarmManager = Shadows.shadowOf(alarmManager)
        val hasScheduledAlarm = shadowAlarmManager.scheduledAlarms.any { scheduled ->
            val savedIntent = Shadows.shadowOf(scheduled.operation).savedIntent
            savedIntent.action == TaskReminderManager.ACTION_TASK_DUE &&
                savedIntent.getStringExtra(TaskReminderManager.EXTRA_TASK_ID) == "t-future-rem"
        }
        assertTrue(hasScheduledAlarm)

        // 2. Restore V3 backup with NO tasks -> success message MUST NOT mention task counts
        viewModel.resetSyncState()
        val v3Enc = encryptPayload(
            BackupPayload(
                version = 3,
                documentGroups = listOf(DocumentGroup(id = "dg-v3-msg", name = "مدارک تست")),
                passwordGroups = listOf(PasswordGroup(id = "pg-v3-msg", name = "پسورد تست"))
            ),
            "VmRestorePass!1"
        )
        val v3File = File(application.cacheDir, "v3_backup_test.enc").apply { writeText(v3Enc) }

        viewModel.restoreLocalBackupFromUri(Uri.fromFile(v3File), "VmRestorePass!1")
        waitUntilSyncStateSettled(viewModel)

        val v3State = viewModel.syncState.value as SyncUiState.Success
        assertFalse("V3 message should stay unchanged: ${v3State.message}", v3State.message.contains("لیست وظیفه"))
        assertFalse("V3 message should stay unchanged: ${v3State.message}", v3State.message.contains("وظیفه"))
        assertTrue(v3State.message.contains("1 گروه مدرک جدید"))

        v4File.delete()
        v3File.delete()
        Unit
    }

    @Test
    fun backupScopeDialog_mentionsTasksExplicitlyUnderAppDataOnly() {
        composeTestRule.setContent {
            CartinoTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    BackupScopeDialog(
                        mode = ScopeDialogMode.BACKUP,
                        onConfirm = {},
                        onDismiss = {}
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("فقط داده‌های اپ (.enc)").assertIsDisplayed()
        composeTestRule.onNodeWithText("کارت‌ها، مدارک، پسوردها و وظایف").assertIsDisplayed()
    }

    private fun encryptPayload(payload: BackupPayload, password: String): String {
        val json = moshi.adapter(BackupPayload::class.java).toJson(payload)
        return SecurityManager.encryptData(json, password.toCharArray())
    }

    private fun waitUntilSyncStateSettled(viewModel: CartinoViewModel, timeoutMs: Long = 20_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val state = viewModel.syncState.value
            if (state is SyncUiState.Success || state is SyncUiState.Error) {
                return
            }
            Thread.sleep(25)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }
}
