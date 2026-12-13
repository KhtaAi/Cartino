package com.example

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.data.local.CartinoDatabase
import com.example.data.local.TaskDao
import com.example.data.model.TaskItem
import com.example.data.model.TaskList
import com.example.ui.CartinoViewModel
import com.example.ui.components.AddEditTaskDialog
import com.example.ui.components.TaskViewSheet
import com.example.ui.screens.TasksScreen
import com.example.ui.theme.CartinoTheme
import com.example.util.TaskReminderManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TaskAutoCleanUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var application: Application
    private lateinit var taskDao: TaskDao

    @Before
    fun setup() = runBlocking {
        application = ApplicationProvider.getApplicationContext()
        application.getSharedPreferences(TaskReminderManager.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()

        taskDao = CartinoDatabase.getDatabase(application).taskDao()
        taskDao.clearAllTasks()
        taskDao.clearAllTaskLists()
    }

    private fun pumpMainLooper() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun addEditDialog_subtaskMode_hidesAutoCleanSectionCompletely() {
        val defaultList = TaskList(id = "l1", name = TaskList.DEFAULT_NAME)
        val parent = TaskItem(id = "p1", listId = defaultList.id, title = "وظیفه والد")
        var editedTask by mutableStateOf<TaskItem?>(null)
        var fixedParent by mutableStateOf<TaskItem?>(parent)

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    AddEditTaskDialog(
                        initialTask = editedTask,
                        fixedParentTask = fixedParent,
                        availableLists = listOf(defaultList),
                        defaultListId = defaultList.id,
                        onDismiss = {},
                        onSave = {}
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_sheet_autoclean_section").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_sheet_autoclean_selector").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_sheet_autoclean_warning").assertDoesNotExist()

        // Edit existing subtask -> still completely hidden
        fixedParent = null
        editedTask = TaskItem(
            id = "sub-1",
            listId = defaultList.id,
            parentTaskId = parent.id,
            title = "زیرکار اول",
            autoCleanMode = TaskItem.AUTO_CLEAN_COUNT,
            autoCleanValue = 3
        )
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_sheet_autoclean_section").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_sheet_autoclean_selector").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_sheet_autoclean_warning").assertDoesNotExist()

        // Top-level task -> visible
        editedTask = null
        fixedParent = null
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_sheet_autoclean_section")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun addEditDialog_selectorStates_swapLabels_alwaysShowWarning_andResetOnOff() {
        val defaultList = TaskList(id = "l1", name = TaskList.DEFAULT_NAME)
        val expectedWarning =
            "حذف خودکار دائمی است و قابل واگرد نیست؛ فقط نمونه‌های انجام‌شده حذف می‌شوند و وظیفهٔ فعال هرگز پاک نمی‌شود."

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    AddEditTaskDialog(
                        availableLists = listOf(defaultList),
                        defaultListId = defaultList.id,
                        onDismiss = {},
                        onSave = {}
                    )
                }
            }
        }

        // Initial OFF state: warning shown, numeric input hidden
        composeTestRule.onNodeWithTag("task_sheet_autoclean_selector")
            .performScrollTo()
            .assertTextContains("خاموش")
        composeTestRule.onNodeWithTag("task_sheet_autoclean_warning")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains(expectedWarning)
        composeTestRule.onNodeWithTag("task_sheet_autoclean_value_input").assertDoesNotExist()

        // Select COUNT
        composeTestRule.onNodeWithTag("task_sheet_autoclean_selector")
            .performScrollTo()
            .performClick()
        composeTestRule.onNodeWithTag("task_sheet_autoclean_option_count").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_sheet_autoclean_value_input")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("تعداد نمونه‌های انجام‌شدهٔ نگه‌داشته‌شده").assertExists()
        composeTestRule.onNodeWithTag("task_sheet_autoclean_warning")
            .performScrollTo()
            .assertIsDisplayed()

        composeTestRule.onNodeWithTag("task_sheet_autoclean_value_input")
            .performScrollTo()
            .performTextInput("7")
        composeTestRule.waitForIdle()

        // Select AGE_DAYS
        composeTestRule.onNodeWithTag("task_sheet_autoclean_selector")
            .performScrollTo()
            .performClick()
        composeTestRule.onNodeWithTag("task_sheet_autoclean_option_age").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("حذف نمونه‌های قدیمی‌تر از چند روز").assertExists()
        composeTestRule.onNodeWithTag("task_sheet_autoclean_warning")
            .performScrollTo()
            .assertIsDisplayed()

        // Return to OFF -> clears input & removes error
        composeTestRule.onNodeWithTag("task_sheet_autoclean_selector")
            .performScrollTo()
            .performClick()
        composeTestRule.onNodeWithTag("task_sheet_autoclean_option_off").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_sheet_autoclean_value_input").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_sheet_autoclean_error").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_sheet_save").assertIsEnabled()

        // Re-select COUNT -> previously typed "7" was cleared
        composeTestRule.onNodeWithTag("task_sheet_autoclean_selector")
            .performScrollTo()
            .performClick()
        composeTestRule.onNodeWithTag("task_sheet_autoclean_option_count").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_sheet_autoclean_error").assertExists()
        composeTestRule.onNodeWithTag("task_sheet_save").assertIsNotEnabled()
    }

    @Test
    fun addEditDialog_liveValidation_disablesSaveOnInvalidValues_andEnablesOnValid() {
        val defaultList = TaskList(id = "l1", name = TaskList.DEFAULT_NAME)

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    AddEditTaskDialog(
                        availableLists = listOf(defaultList),
                        defaultListId = defaultList.id,
                        onDismiss = {},
                        onSave = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("task_sheet_title_field")
            .performScrollTo()
            .performTextInput("مرور هفتگی")

        // Count mode invalid values: empty, 0, 1001, abc
        composeTestRule.onNodeWithTag("task_sheet_autoclean_selector")
            .performScrollTo()
            .performClick()
        composeTestRule.onNodeWithTag("task_sheet_autoclean_option_count").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_sheet_autoclean_error").assertExists()
        composeTestRule.onNodeWithTag("task_sheet_save").assertIsNotEnabled()

        listOf("0", "1001", "abc").forEach { invalid ->
            composeTestRule.onNodeWithTag("task_sheet_autoclean_value_input")
                .performScrollTo()
                .performTextReplacement(invalid)
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("task_sheet_autoclean_error").assertExists()
            composeTestRule.onNodeWithTag("task_sheet_save").assertIsNotEnabled()
        }

        composeTestRule.onNodeWithTag("task_sheet_autoclean_value_input")
            .performScrollTo()
            .performTextReplacement("1000")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_sheet_autoclean_error").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_sheet_save").assertIsEnabled()

        // Age mode invalid value: 3651; valid value: 3650
        composeTestRule.onNodeWithTag("task_sheet_autoclean_selector")
            .performScrollTo()
            .performClick()
        composeTestRule.onNodeWithTag("task_sheet_autoclean_option_age").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_sheet_autoclean_value_input")
            .performScrollTo()
            .performTextReplacement("3651")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_sheet_autoclean_error").assertExists()
        composeTestRule.onNodeWithTag("task_sheet_save").assertIsNotEnabled()

        composeTestRule.onNodeWithTag("task_sheet_autoclean_value_input")
            .performScrollTo()
            .performTextReplacement("3650")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_sheet_autoclean_error").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_sheet_save").assertIsEnabled()
    }

    @Test
    fun addEditDialog_savingPolicyAndSubtaskGuard_producesExpectedTaskItem() {
        val defaultList = TaskList(id = "l1", name = TaskList.DEFAULT_NAME)
        var editedTask by mutableStateOf<TaskItem?>(null)
        var lastSaved: TaskItem? = null

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    AddEditTaskDialog(
                        initialTask = editedTask,
                        availableLists = listOf(defaultList),
                        defaultListId = defaultList.id,
                        onDismiss = {},
                        onSave = { lastSaved = it }
                    )
                }
            }
        }

        // Save count = 5
        composeTestRule.onNodeWithTag("task_sheet_title_field")
            .performScrollTo()
            .performTextInput("پشتیبان روزانه")
        composeTestRule.onNodeWithTag("task_sheet_autoclean_selector")
            .performScrollTo()
            .performClick()
        composeTestRule.onNodeWithTag("task_sheet_autoclean_option_count").performClick()
        composeTestRule.onNodeWithTag("task_sheet_autoclean_value_input")
            .performScrollTo()
            .performTextInput("5")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_sheet_save").performClick()
        composeTestRule.waitForIdle()

        assertEquals(TaskItem.AUTO_CLEAN_COUNT, lastSaved?.autoCleanMode)
        assertEquals(5, lastSaved?.autoCleanValue)

        // Subtask with stale policy saved -> always forced to OFF / 0
        editedTask = TaskItem(
            id = "sub-dirty",
            listId = defaultList.id,
            parentTaskId = "parent-1",
            title = "زیرکار نمونه",
            autoCleanMode = TaskItem.AUTO_CLEAN_COUNT,
            autoCleanValue = 4
        )
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_sheet_save").performClick()
        composeTestRule.waitForIdle()

        assertEquals(TaskItem.AUTO_CLEAN_OFF, lastSaved?.autoCleanMode)
        assertEquals(0, lastSaved?.autoCleanValue)
    }

    @Test
    fun addEditDialog_editingExistingTask_prefillsPolicyModeAndValue() {
        val defaultList = TaskList(id = "l1", name = TaskList.DEFAULT_NAME)
        var editedTask by mutableStateOf(
            TaskItem(
                id = "t-count",
                listId = defaultList.id,
                title = "قبض ماهانه",
                autoCleanMode = TaskItem.AUTO_CLEAN_COUNT,
                autoCleanValue = 12
            )
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    AddEditTaskDialog(
                        initialTask = editedTask,
                        availableLists = listOf(defaultList),
                        defaultListId = defaultList.id,
                        onDismiss = {},
                        onSave = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("task_sheet_autoclean_selector")
            .performScrollTo()
            .assertTextContains("بر اساس تعداد")
        composeTestRule.onNodeWithTag("task_sheet_autoclean_value_input")
            .performScrollTo()
            .assertTextContains("12")
        composeTestRule.onNodeWithTag("task_sheet_save").assertIsEnabled()

        editedTask = TaskItem(
            id = "t-age",
            listId = defaultList.id,
            title = "گزارش فصلی",
            autoCleanMode = TaskItem.AUTO_CLEAN_AGE_DAYS,
            autoCleanValue = 90
        )
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_sheet_autoclean_selector")
            .performScrollTo()
            .assertTextContains("بر اساس زمان")
        composeTestRule.onNodeWithTag("task_sheet_autoclean_value_input")
            .performScrollTo()
            .assertTextContains("90")
    }

    @Test
    fun taskViewSheet_displaysAutoCleanChipOnlyForValidTopLevelPolicies() {
        var viewedTask by mutableStateOf(
            TaskItem(
                id = "t1",
                listId = "l1",
                title = "مرور روزانه",
                autoCleanMode = TaskItem.AUTO_CLEAN_COUNT,
                autoCleanValue = 4
            )
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TaskViewSheet(
                        task = viewedTask,
                        onEdit = {},
                        onDismiss = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("task_view_autoclean_chip")
            .assertIsDisplayed()
            .assertTextContains("پاک‌سازی خودکار: نگه‌داشتن 4 نمونه")

        viewedTask = viewedTask.copy(
            autoCleanMode = TaskItem.AUTO_CLEAN_AGE_DAYS,
            autoCleanValue = 14
        )
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_view_autoclean_chip")
            .assertIsDisplayed()
            .assertTextContains("پاک‌سازی خودکار: حذف پس از 14 روز")

        viewedTask = viewedTask.copy(
            autoCleanMode = TaskItem.AUTO_CLEAN_OFF,
            autoCleanValue = 0
        )
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_view_autoclean_chip").assertDoesNotExist()

        viewedTask = TaskItem(
            id = "sub1",
            listId = "l1",
            parentTaskId = "t1",
            title = "زیرکار",
            autoCleanMode = TaskItem.AUTO_CLEAN_COUNT,
            autoCleanValue = 4
        )
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_view_autoclean_chip").assertDoesNotExist()
    }

    @Test
    fun tasksScreen_savingCountPolicy_immediatelyPrunesOlderCompletedAndShowsSnackbar() {
        val viewModel = CartinoViewModel(application)
        val list = TaskList(id = "oc-list", name = "لیست تست", sortOrder = 0, createdAt = 100L)
        runBlocking {
            viewModel.initialTasksSetupJob.join()
            taskDao.clearAllTasks()
            taskDao.clearAllTaskLists()
            taskDao.insertTaskList(list)
            viewModel.setActiveTaskList(list.id)

            for (i in 1..5) {
                taskDao.insertTask(
                    TaskItem(
                        id = "done-$i",
                        listId = list.id,
                        title = "گزارش روزانه",
                        dueDateJalali = "1405/08/0$i",
                        recurrenceType = TaskItem.RECURRENCE_DAILY,
                        completedAt = i * 1_000L,
                        sortOrder = i
                    )
                )
            }
            taskDao.insertTask(
                TaskItem(
                    id = "active-1",
                    listId = list.id,
                    title = "گزارش روزانه",
                    dueDateJalali = "1405/08/10",
                    recurrenceType = TaskItem.RECURRENCE_DAILY,
                    completedAt = null,
                    sortOrder = 0
                )
            )
        }

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreen(viewModel = viewModel)
                }
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 5000) {
            pumpMainLooper()
            composeTestRule.onAllNodesWithText("گزارش روزانه").fetchSemanticsNodes().isNotEmpty()
        }

        composeTestRule.onNodeWithTag("task_row_active-1").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_view_edit_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_sheet_autoclean_selector")
            .performScrollTo()
            .performClick()
        composeTestRule.onNodeWithTag("task_sheet_autoclean_option_count").performClick()
        composeTestRule.onNodeWithTag("task_sheet_autoclean_value_input")
            .performScrollTo()
            .performTextInput("2")
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_sheet_save").performClick()

        composeTestRule.waitUntil(timeoutMillis = 5000) {
            pumpMainLooper()
            val all = runBlocking { taskDao.getAllTasksList() }
            val completedIds = all.filter { it.isCompleted }.map { it.id }.toSet()
            completedIds == setOf("done-4", "done-5") &&
                composeTestRule.onAllNodesWithText("3 نمونهٔ انجام‌شده پاک شد")
                    .fetchSemanticsNodes().isNotEmpty()
        }

        val afterSave = runBlocking { taskDao.getAllTasksList() }
        val activeAfter = afterSave.find { it.id == "active-1" }
        assertNotNull(activeAfter)
        assertEquals(TaskItem.AUTO_CLEAN_COUNT, activeAfter?.autoCleanMode)
        assertEquals(2, activeAfter?.autoCleanValue)
        assertEquals(setOf("done-4", "done-5"), afterSave.filter { it.isCompleted }.map { it.id }.toSet())
        composeTestRule.onNodeWithText("3 نمونهٔ انجام‌شده پاک شد").assertIsDisplayed()
    }

    @Test
    fun tasksScreen_changingPolicyToOff_deletesNothingAndShowsNoCleanupSnackbar() {
        val viewModel = CartinoViewModel(application)
        val list = TaskList(id = "off-list", name = "لیست خاموش", sortOrder = 0, createdAt = 100L)
        runBlocking {
            viewModel.initialTasksSetupJob.join()
            taskDao.clearAllTasks()
            taskDao.clearAllTaskLists()
            taskDao.insertTaskList(list)
            viewModel.setActiveTaskList(list.id)

            for (i in 1..3) {
                taskDao.insertTask(
                    TaskItem(
                        id = "off-done-$i",
                        listId = list.id,
                        title = "مرور کتاب",
                        dueDateJalali = "1405/08/0$i",
                        recurrenceType = TaskItem.RECURRENCE_DAILY,
                        autoCleanMode = TaskItem.AUTO_CLEAN_COUNT,
                        autoCleanValue = 5,
                        completedAt = i * 1_000L,
                        sortOrder = i
                    )
                )
            }
            taskDao.insertTask(
                TaskItem(
                    id = "off-active",
                    listId = list.id,
                    title = "مرور کتاب",
                    dueDateJalali = "1405/08/10",
                    recurrenceType = TaskItem.RECURRENCE_DAILY,
                    autoCleanMode = TaskItem.AUTO_CLEAN_COUNT,
                    autoCleanValue = 5,
                    completedAt = null,
                    sortOrder = 0
                )
            )
        }

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreen(viewModel = viewModel)
                }
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 5000) {
            pumpMainLooper()
            composeTestRule.onAllNodesWithText("مرور کتاب").fetchSemanticsNodes().isNotEmpty()
        }

        composeTestRule.onNodeWithTag("task_row_off-active").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_view_edit_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_sheet_autoclean_selector")
            .performScrollTo()
            .performClick()
        composeTestRule.onNodeWithTag("task_sheet_autoclean_option_off").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_sheet_save").performClick()

        composeTestRule.waitUntil(timeoutMillis = 5000) {
            pumpMainLooper()
            val saved = runBlocking { taskDao.getTaskById("off-active") }
            saved?.autoCleanMode == TaskItem.AUTO_CLEAN_OFF
        }
        composeTestRule.waitForIdle()
        pumpMainLooper()

        val allAfter = runBlocking { taskDao.getAllTasksList() }
        assertEquals(0, allAfter.find { it.id == "off-active" }?.autoCleanValue)
        assertEquals(3, allAfter.count { it.isCompleted })
        composeTestRule.onNodeWithText("نمونهٔ انجام‌شده پاک شد", substring = true).assertDoesNotExist()
    }
}
