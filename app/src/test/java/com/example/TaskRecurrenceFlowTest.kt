package com.example

import android.app.Application
import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.data.local.CartinoDatabase
import com.example.data.local.TaskDao
import com.example.data.model.TaskItem
import com.example.data.model.TaskList
import com.example.ui.CartinoViewModel
import com.example.ui.components.AddEditTaskDialog
import com.example.ui.screens.TasksScreen
import com.example.ui.theme.CartinoTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TaskRecurrenceFlowTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var application: Application
    private lateinit var db: CartinoDatabase
    private lateinit var taskDao: TaskDao
    private lateinit var viewModel: CartinoViewModel

    @Before
    fun setup(): Unit = runBlocking {
        application = ApplicationProvider.getApplicationContext()
        application.getSharedPreferences("cartino_prefs", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()

        db = CartinoDatabase.getDatabase(application)
        taskDao = db.taskDao()
        taskDao.clearAllTasks()
        taskDao.clearAllTaskLists()

        viewModel = CartinoViewModel(application)
        viewModel.ensureDefaultTaskListInternal()
    }

    @Test
    fun completingRecurringTask_createsNextOccurrenceAndCopiesSubtasksUncompleted_leavingOriginalCompleted() =
        runBlocking {
            val defaultList = viewModel.ensureDefaultTaskListInternal()
            val parent = viewModel.addOrUpdateTaskInternal(
                TaskItem(
                    listId = defaultList.id,
                    title = "پرداخت اجاره",
                    details = "انتقال کارت به کارت",
                    dueDateJalali = "1405/06/31",
                    dueTimeMinutes = 9 * 60 + 30,
                    recurrenceType = TaskItem.RECURRENCE_MONTHLY,
                    recurrenceInterval = 1
                )
            )
            val sub1 = viewModel.addOrUpdateTaskInternal(
                TaskItem(
                    listId = defaultList.id,
                    parentTaskId = parent.id,
                    title = "بررسی موجودی",
                    completedAt = 1000L
                )
            )
            val sub2 = viewModel.addOrUpdateTaskInternal(
                TaskItem(
                    listId = defaultList.id,
                    parentTaskId = parent.id,
                    title = "ارسال رسید"
                )
            )

            val result = viewModel.toggleTaskCompletionWithResultInternal(
                taskId = parent.id,
                todayJalali = "1405/06/31"
            )
            assertNotNull(result)
            val (completedOriginal, nextOccurrence) = result!!
            assertNotNull(completedOriginal.completedAt)
            assertNotNull(nextOccurrence)

            val next = nextOccurrence!!
            assertNotEquals(parent.id, next.id)
            assertEquals("پرداخت اجاره", next.title)
            assertEquals("انتقال کارت به کارت", next.details)
            assertEquals("1405/07/30", next.dueDateJalali)
            assertEquals(9 * 60 + 30, next.dueTimeMinutes)
            assertEquals(TaskItem.RECURRENCE_MONTHLY, next.recurrenceType)
            assertNull(next.completedAt)
            assertNull(next.parentTaskId)

            // Original subtasks keep their state
            assertNotNull(taskDao.getTaskById(sub1.id)?.completedAt)
            assertNull(taskDao.getTaskById(sub2.id)?.completedAt)

            // Next occurrence has fresh uncompleted copies in same order
            val copiedSubs = taskDao.getSubtasksListByParentId(next.id)
            assertEquals(2, copiedSubs.size)
            assertEquals(listOf("بررسی موجودی", "ارسال رسید"), copiedSubs.map { it.title })
            assertTrue(copiedSubs.all { it.completedAt == null && it.id != sub1.id && it.id != sub2.id })
        }

    @Test
    fun antiDuplicateGuard_preventsDuplicateOnUndoAndRecomplete_andUndoPreservesGeneratedOccurrence() =
        runBlocking {
            val defaultList = viewModel.ensureDefaultTaskListInternal()
            val daily = viewModel.addOrUpdateTaskInternal(
                TaskItem(
                    listId = defaultList.id,
                    title = "مطالعه روزانه",
                    dueDateJalali = "1405/05/10",
                    recurrenceType = TaskItem.RECURRENCE_DAILY
                )
            )

            // 1. Complete -> creates occurrence for 1405/05/11
            val firstComplete = viewModel.toggleTaskCompletionWithResultInternal(
                taskId = daily.id,
                todayJalali = "1405/05/10"
            )!!
            val generatedNext = firstComplete.second!!
            assertEquals("1405/05/11", generatedNext.dueDateJalali)
            assertEquals(2, taskDao.getAllTasksList().size)

            // 2. Undo original -> generated occurrence stays untouched
            val undone = viewModel.toggleTaskCompletionWithResultInternal(
                taskId = daily.id,
                todayJalali = "1405/05/10"
            )!!
            assertNull(undone.first.completedAt)
            assertNull(undone.second)
            assertNotNull(taskDao.getTaskById(generatedNext.id))
            assertEquals(2, taskDao.getAllTasksList().size)

            // 3. Complete original again -> anti-duplicate guard suppresses second clone
            val secondComplete = viewModel.toggleTaskCompletionWithResultInternal(
                taskId = daily.id,
                todayJalali = "1405/05/10"
            )!!
            assertNotNull(secondComplete.first.completedAt)
            assertNull(secondComplete.second)
            assertEquals(2, taskDao.getAllTasksList().size)
        }

    @Test
    fun validation_rejectsRecurringTaskWithoutDueDate_andSubtaskRemainsNonRecurring() =
        runBlocking {
            val defaultList = viewModel.ensureDefaultTaskListInternal()

            var rejectedError: String? = null
            try {
                viewModel.addOrUpdateTaskInternal(
                    TaskItem(
                        listId = defaultList.id,
                        title = "تکرار بدون تاریخ",
                        dueDateJalali = "",
                        recurrenceType = TaskItem.RECURRENCE_DAILY
                    )
                )
            } catch (e: IllegalArgumentException) {
                rejectedError = e.message
            }
            assertNotNull(rejectedError)
            assertTrue(rejectedError!!.contains("تاریخ سررسید"))

            val parent = viewModel.addOrUpdateTaskInternal(
                TaskItem(listId = defaultList.id, title = "والد")
            )
            val savedSub = viewModel.addOrUpdateTaskInternal(
                TaskItem(
                    listId = defaultList.id,
                    parentTaskId = parent.id,
                    title = "زیرکار",
                    recurrenceType = TaskItem.RECURRENCE_WEEKLY
                )
            )
            assertEquals(TaskItem.RECURRENCE_NONE, savedSub.recurrenceType)
        }

    @Test
    fun addEditSheet_recurrenceDropdownBehavior_disabledWithoutDate_resetsOnClear_andHiddenInSubtaskMode() {
        val defaultList = TaskList(id = "list-1", name = TaskList.DEFAULT_NAME)
        val parent = TaskItem(id = "p-1", listId = "list-1", title = "والد")
        var editedTaskState by mutableStateOf<TaskItem?>(null)
        var fixedParentState by mutableStateOf<TaskItem?>(null)
        var lastSaved: TaskItem? = null

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    AddEditTaskDialog(
                        initialTask = editedTaskState,
                        fixedParentTask = fixedParentState,
                        availableLists = listOf(defaultList),
                        defaultListId = defaultList.id,
                        onDismiss = {},
                        onSave = { lastSaved = it }
                    )
                }
            }
        }

        // 1. New task without date -> selector disabled + helper text visible
        composeTestRule.onNodeWithTag("task_sheet_recurrence_selector")
            .performScrollTo()
            .assertIsNotEnabled()
        composeTestRule.onNodeWithText("ابتدا تاریخ سررسید را انتخاب کنید").assertIsDisplayed()

        // 2. Task with date -> selector enabled, can choose weekly and save
        editedTaskState = TaskItem(
            id = "t-dated",
            listId = "list-1",
            title = "گزارش هفتگی",
            dueDateJalali = "1405/06/15"
        )
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_sheet_recurrence_selector")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        composeTestRule.onNodeWithTag("task_sheet_recurrence_option_${TaskItem.RECURRENCE_WEEKLY}")
            .performClick()
        composeTestRule.onNodeWithTag("task_sheet_save").performClick()

        assertEquals(TaskItem.RECURRENCE_WEEKLY, lastSaved?.recurrenceType)

        // 3. Clearing date resets recurrenceType to RECURRENCE_NONE and disables selector
        editedTaskState = TaskItem(
            id = "t-clear",
            listId = "list-1",
            title = "پاک کردن تاریخ",
            dueDateJalali = "1405/06/15",
            recurrenceType = TaskItem.RECURRENCE_MONTHLY
        )
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_sheet_clear_date")
            .performScrollTo()
            .performClick()
        composeTestRule.onNodeWithTag("task_sheet_recurrence_selector")
            .performScrollTo()
            .assertIsNotEnabled()
        composeTestRule.onNodeWithTag("task_sheet_save").performClick()

        assertEquals("", lastSaved?.dueDateJalali)
        assertEquals(TaskItem.RECURRENCE_NONE, lastSaved?.recurrenceType)

        // 4. Subtask mode -> recurrence selector completely hidden
        editedTaskState = null
        fixedParentState = parent
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_sheet_recurrence_selector").assertDoesNotExist()
    }

    @Test
    fun tasksScreen_displaysRepeatIconForRecurringTask_andShowsNextDueSnackbarOnCompletion() {
        val recurringTask: TaskItem
        val normalTask: TaskItem
        runBlocking {
            val defaultList = viewModel.ensureDefaultTaskListInternal()
            recurringTask = viewModel.addOrUpdateTaskInternal(
                TaskItem(
                    listId = defaultList.id,
                    title = "جلسه هفتگی تیم",
                    dueDateJalali = "1405/09/10",
                    recurrenceType = TaskItem.RECURRENCE_WEEKLY
                )
            )
            normalTask = viewModel.addOrUpdateTaskInternal(
                TaskItem(
                    listId = defaultList.id,
                    title = "خرید میوه",
                    dueDateJalali = "1405/09/12",
                    recurrenceType = TaskItem.RECURRENCE_NONE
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

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithText("جلسه هفتگی تیم").fetchSemanticsNodes().isNotEmpty()
        }

        composeTestRule.onNodeWithTag("task_repeat_icon_${recurringTask.id}", useUnmergedTree = true)
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_repeat_icon_${normalTask.id}", useUnmergedTree = true)
            .assertDoesNotExist()

        // Complete recurring task -> Snackbar "انجام شد؛ سررسید بعدی: ..." appears
        composeTestRule.onNodeWithTag("task_checkbox_${recurringTask.id}").performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule
                .onAllNodesWithText("انجام شد؛ سررسید بعدی:", substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeTestRule.onNodeWithText("انجام شد؛ سررسید بعدی:", substring = true)
            .assertIsDisplayed()
    }
}
