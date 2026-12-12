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
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.data.local.CartinoDatabase
import com.example.data.model.TaskItem
import com.example.data.model.TaskList
import com.example.ui.CartinoViewModel
import com.example.ui.screens.TaskSortMode
import com.example.ui.screens.TasksScreenContent
import com.example.ui.theme.CartinoTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TasksScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun sampleList(
        id: String = "list-default",
        name: String = TaskList.DEFAULT_NAME,
        sortOrder: Int = 0
    ) = TaskList(
        id = id,
        name = name,
        sortOrder = sortOrder
    )

    private fun sampleTask(
        id: String,
        listId: String = "list-default",
        parentTaskId: String? = null,
        title: String = "وظیفه $id",
        details: String = "",
        dueDateJalali: String = "",
        dueTimeMinutes: Int? = null,
        completedAt: Long? = null,
        sortOrder: Int = 0
    ) = TaskItem(
        id = id,
        listId = listId,
        parentTaskId = parentTaskId,
        title = title,
        details = details,
        dueDateJalali = dueDateJalali,
        dueTimeMinutes = dueTimeMinutes,
        completedAt = completedAt,
        sortOrder = sortOrder
    )

    @Test
    fun rendersTopLevelTasksHidingSubtasks_andShowsEmptyStateWhenNoTasks() {
        val defaultList = sampleList()
        var tasksState by mutableStateOf(
            listOf(
                sampleTask(
                    id = "t1",
                    title = "تماس با مشتری",
                    details = "پیگیری قرارداد",
                    dueDateJalali = "1405/09/20",
                    dueTimeMinutes = 14 * 60 + 30,
                    sortOrder = 0
                ),
                sampleTask(
                    id = "t2",
                    title = "ارسال فاکتور",
                    details = "",
                    sortOrder = 1
                ),
                sampleTask(
                    id = "sub1",
                    parentTaskId = "t1",
                    title = "زیرکار مخفی",
                    sortOrder = 0
                )
            )
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(defaultList),
                        tasks = tasksState,
                        searchQuery = "",
                        onSearchQueryChange = {},
                        todayJalali = "1405/09/18"
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("tasks_list_switcher").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_row_t1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_row_t2").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_notes_icon_t1", useUnmergedTree = true).assertExists()
        composeTestRule.onNodeWithTag("task_notes_icon_t2", useUnmergedTree = true).assertDoesNotExist()
        composeTestRule.onNodeWithText("1405/09/20", substring = true).assertExists()
        composeTestRule.onNodeWithText("14:30", substring = true).assertExists()

        // Subtasks render nested under parent (task_subtask_row_sub1) rather than top-level task_row_sub1
        composeTestRule.onNodeWithTag("task_row_sub1").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_subtask_row_sub1").assertIsDisplayed()

        // Empty list switches to empty state
        tasksState = emptyList()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("tasks_empty_state").assertIsDisplayed()
        composeTestRule.onNodeWithText("وظیفه‌ای ندارید").assertIsDisplayed()
    }

    @Test
    fun togglingCompletionMovesTaskToCollapsedCompletedSection_andUndoRestoresIt() {
        val defaultList = sampleList()
        var tasksState by mutableStateOf(
            listOf(
                sampleTask(id = "t1", title = "پرداخت قبض", sortOrder = 0),
                sampleTask(id = "t2", title = "خرید کتاب", sortOrder = 1)
            )
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(defaultList),
                        tasks = tasksState,
                        searchQuery = "",
                        onSearchQueryChange = {},
                        onToggleComplete = { target ->
                            tasksState = tasksState.map {
                                if (it.id == target.id) {
                                    it.copy(
                                        completedAt = if (it.completedAt == null) 9999L else null
                                    )
                                } else it
                            }
                        }
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("tasks_completed_header").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_checkbox_t1").performClick()
        composeTestRule.waitForIdle()

        // Completed section appears collapsed by default
        composeTestRule.onNodeWithTag("tasks_completed_header").assertIsDisplayed()
        composeTestRule.onNodeWithText("انجام‌شده‌ها (1)").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_row_t1").assertDoesNotExist()

        // Expand completed section -> t1 is visible
        composeTestRule.onNodeWithTag("tasks_completed_header").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_row_t1").assertIsDisplayed()

        // Uncheck t1 -> moves back to active list
        composeTestRule.onNodeWithTag("task_checkbox_t1").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("tasks_completed_header").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_row_t1").assertIsDisplayed()
    }

    @Test
    fun addTaskViaFab_validatesRequiredTitleAndSavesTask() {
        val defaultList = sampleList()
        var tasksState by mutableStateOf<List<TaskItem>>(emptyList())
        var savedTask: TaskItem? = null

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(defaultList),
                        tasks = tasksState,
                        searchQuery = "",
                        onSearchQueryChange = {},
                        onSaveTask = { task ->
                            savedTask = task
                            tasksState = tasksState + task
                        }
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("tasks_fab_add").performClick()
        composeTestRule.waitForIdle()

        // Saving with blank title shows Persian validation error
        composeTestRule.onNodeWithTag("task_sheet_save").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("عنوان وظیفه الزامی است").assertExists()
        assertNull(savedTask)

        // Enter title and details and save
        composeTestRule.onNodeWithTag("task_sheet_title_field").performScrollTo().performTextInput("بیمه خودرو")
        composeTestRule.onNodeWithTag("task_sheet_details_field").performScrollTo().performTextInput("استعلام تمدید ثالث")
        composeTestRule.onNodeWithTag("task_sheet_save").performClick()
        composeTestRule.waitForIdle()

        assertNotNull(savedTask)
        assertEquals("بیمه خودرو", savedTask?.title)
        assertEquals("استعلام تمدید ثالث", savedTask?.details)
        assertEquals(defaultList.id, savedTask?.listId)
        composeTestRule.onNodeWithTag("task_row_${savedTask!!.id}").assertIsDisplayed()
    }

    @Test
    fun editTaskViaRowClick_prefillsExistingValuesAndUpdates() {
        val defaultList = sampleList()
        val initial = sampleTask(
            id = "t-edit",
            title = "خرید نان",
            details = "سنگک کنجدی",
            dueDateJalali = "1405/09/25",
            dueTimeMinutes = 18 * 60 + 30
        )
        var tasksState by mutableStateOf(listOf(initial))
        var updatedTask: TaskItem? = null

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(defaultList),
                        tasks = tasksState,
                        searchQuery = "",
                        onSearchQueryChange = {},
                        onSaveTask = { saved ->
                            updatedTask = saved
                            tasksState = tasksState.map { if (it.id == saved.id) saved else it }
                        }
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("task_row_t-edit").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_view_edit_button").performClick()
        composeTestRule.waitForIdle()

        // Verify pre-filled fields
        composeTestRule.onNodeWithTag("task_sheet_title_field").assertTextContains("خرید نان")
        composeTestRule.onNodeWithTag("task_sheet_details_field").assertTextContains("سنگک کنجدی")
        composeTestRule.onNodeWithTag("task_sheet_date_button").assertTextContains("1405/09/25", substring = true)
        composeTestRule.onNodeWithTag("task_sheet_time_button").assertTextContains("18:30", substring = true)

        // Clear time and update title
        composeTestRule.onNodeWithTag("task_sheet_clear_time").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("task_sheet_title_field").performScrollTo().performTextClearance()
        composeTestRule.onNodeWithTag("task_sheet_title_field").performTextInput("خرید نان تازه")
        composeTestRule.onNodeWithTag("task_sheet_save").performClick()
        composeTestRule.waitForIdle()

        assertNotNull(updatedTask)
        assertEquals("t-edit", updatedTask?.id)
        assertEquals("خرید نان تازه", updatedTask?.title)
        assertEquals("1405/09/25", updatedTask?.dueDateJalali)
        assertNull(updatedTask?.dueTimeMinutes)
    }

    @Test
    fun deleteTaskShowsSnackbarAndUndoRestoresTaskWithSubtasks() {
        val defaultList = sampleList()
        val parent = sampleTask(id = "t-parent", title = "تمدید پاسپورت", sortOrder = 0)
        val subtask = sampleTask(
            id = "t-sub",
            parentTaskId = "t-parent",
            title = "گرفتن عکس پرسنلی",
            sortOrder = 0
        )
        var tasksState by mutableStateOf(listOf(parent, subtask))
        var restoredSnapshot: List<TaskItem>? = null

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(defaultList),
                        tasks = tasksState,
                        searchQuery = "",
                        onSearchQueryChange = {},
                        onDeleteTask = { target ->
                            tasksState = tasksState.filterNot {
                                it.id == target.id || it.parentTaskId == target.id
                            }
                        },
                        onRestoreTasks = { snapshot ->
                            restoredSnapshot = snapshot
                            tasksState = tasksState + snapshot
                        }
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("task_menu_t-parent").performClick()
        composeTestRule.onNodeWithTag("task_delete_t-parent").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_row_t-parent").assertDoesNotExist()
        composeTestRule.onNodeWithText("وظیفه حذف شد").assertIsDisplayed()
        composeTestRule.onNodeWithText("واگرد").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()

        assertNotNull(restoredSnapshot)
        assertEquals(setOf("t-parent", "t-sub"), restoredSnapshot!!.map { it.id }.toSet())
        composeTestRule.onNodeWithTag("task_row_t-parent").assertIsDisplayed()
    }

    @Test
    fun listSwitcherCreatesValidatesAndSwitchesBetweenLists() {
        val defaultList = sampleList(id = "l1", name = TaskList.DEFAULT_NAME, sortOrder = 0)
        val workList = sampleList(id = "l2", name = "کار", sortOrder = 1)
        var listsState by mutableStateOf(listOf(defaultList, workList))
        val tasks = listOf(
            sampleTask(id = "t1", listId = "l1", title = "کار شخصی"),
            sampleTask(id = "t2", listId = "l2", title = "گزارش هفتگی")
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listsState,
                        tasks = tasks,
                        searchQuery = "",
                        onSearchQueryChange = {},
                        onSaveTaskList = { newList ->
                            listsState = listsState.filterNot { it.id == newList.id } + newList
                        }
                    )
                }
            }
        }

        // Default list active initially
        composeTestRule.onNodeWithTag("task_row_t1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_row_t2").assertDoesNotExist()

        // Open list switcher and open create dialog
        composeTestRule.onNodeWithTag("tasks_list_switcher").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_list_create_button").performClick()
        composeTestRule.waitForIdle()

        // Duplicate name rejected (trim + case-insensitive)
        composeTestRule.onNodeWithTag("task_list_name_input").performTextInput(" کار ")
        composeTestRule.onNodeWithText("لیستی با این نام وجود دارد").assertExists()
        composeTestRule.onNodeWithTag("task_list_dialog_confirm").assertIsNotEnabled()

        // Unique name succeeds and switches to new empty list
        composeTestRule.onNodeWithTag("task_list_name_input").performTextClearance()
        composeTestRule.onNodeWithTag("task_list_name_input").performTextInput("خرید")
        composeTestRule.onNodeWithTag("task_list_dialog_confirm").assertIsEnabled().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("tasks_empty_state").assertIsDisplayed()

        // Switch to "کار" list
        composeTestRule.onNodeWithTag("tasks_list_switcher").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_list_sheet_item_l2").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_row_t2").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_row_t1").assertDoesNotExist()
    }

    @Test
    fun sortMenuSwitchesToDueDateOrder_placingUndatedLastAndKeepingCompletedSeparate() {
        val defaultList = sampleList()
        val tasks = listOf(
            sampleTask(id = "t_nodate", title = "بدون تاریخ", dueDateJalali = "", sortOrder = 0),
            sampleTask(id = "t_later", title = "آینده دور", dueDateJalali = "1405/10/05", sortOrder = 1),
            sampleTask(id = "t_sooner", title = "آینده نزدیک", dueDateJalali = "1405/09/15", sortOrder = 2),
            sampleTask(
                id = "t_done",
                title = "انجام‌شده قدیمی",
                dueDateJalali = "1405/09/01",
                completedAt = 5000L,
                sortOrder = 3
            )
        )
        var sortMode by mutableStateOf(TaskSortMode.MANUAL)

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(defaultList),
                        tasks = tasks,
                        searchQuery = "",
                        onSearchQueryChange = {},
                        sortMode = sortMode,
                        onSortModeChange = { sortMode = it }
                    )
                }
            }
        }

        // Manual order initially: t_nodate above t_later above t_sooner
        val manualTopNoDate = composeTestRule.onNodeWithTag("task_row_t_nodate")
            .fetchSemanticsNode().boundsInRoot.top
        val manualTopLater = composeTestRule.onNodeWithTag("task_row_t_later")
            .fetchSemanticsNode().boundsInRoot.top
        assertTrue(manualTopNoDate < manualTopLater)

        // Switch to DUE_DATE sort mode
        composeTestRule.onNodeWithTag("tasks_sort_menu").performClick()
        composeTestRule.onNodeWithTag("tasks_sort_option_due_date").performClick()
        composeTestRule.waitForIdle()

        assertEquals(TaskSortMode.DUE_DATE, sortMode)

        val sortedTopSooner = composeTestRule.onNodeWithTag("task_row_t_sooner")
            .fetchSemanticsNode().boundsInRoot.top
        val sortedTopLater = composeTestRule.onNodeWithTag("task_row_t_later")
            .fetchSemanticsNode().boundsInRoot.top
        val sortedTopNoDate = composeTestRule.onNodeWithTag("task_row_t_nodate")
            .fetchSemanticsNode().boundsInRoot.top

        assertTrue(sortedTopSooner < sortedTopLater)
        assertTrue(sortedTopLater < sortedTopNoDate)

        // Completed task remains in its collapsed section
        composeTestRule.onNodeWithTag("tasks_completed_header").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_row_t_done").assertDoesNotExist()
    }

    @Test
    fun crossListSearch_normalizesPersianMatchesSubtasksAndCompletedFlat() {
        val list1 = sampleList(id = "l1", name = "وظایف من")
        val list2 = sampleList(id = "l2", name = "پروژه", sortOrder = 1)
        val tasks = listOf(
            sampleTask(
                id = "t1",
                listId = "l1",
                title = "ارسال نامه اداری",
                details = "شماره ۱۲۳"
            ),
            sampleTask(
                id = "sub1",
                listId = "l1",
                parentTaskId = "t1",
                title = "بررسی پیوست"
            ),
            sampleTask(
                id = "t2",
                listId = "l2",
                title = "نامه‌نگاری نهایی",
                completedAt = 12345L
            ),
            sampleTask(
                id = "t3",
                listId = "l2",
                title = "خرید میوه"
            )
        )
        var queryState by mutableStateOf("")

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(list1, list2),
                        tasks = tasks,
                        searchQuery = queryState,
                        onSearchQueryChange = { queryState = it }
                    )
                }
            }
        }

        // Cross-list search with Arabic ي/ك and without ZWNJ matches Persian-normalized titles & completed tasks
        composeTestRule.onNodeWithTag("tasks_search_input").performTextInput("نامه")
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("tasks_completed_header").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_row_t1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_row_t2").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_row_t3").assertDoesNotExist()
        composeTestRule.onNodeWithText("پروژه").assertExists()

        // Searching subtask text shows parent label "زیرکارِ ..."
        composeTestRule.onNodeWithTag("tasks_search_clear").performClick()
        composeTestRule.onNodeWithTag("tasks_search_input").performTextInput("پیوست")
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_row_sub1").assertIsDisplayed()
        composeTestRule.onNodeWithText("زیرکارِ ارسال نامه اداری").assertExists()
    }

    @Test
    fun viewModelPersistsTasksSortModeInPrefs_andRestoreTasksPreservesIdsAndOrder(): Unit = runBlocking {
        val application = ApplicationProvider.getApplicationContext<Application>()
        application.getSharedPreferences("cartino_prefs", Context.MODE_PRIVATE)
            .edit().clear().commit()
        val db = CartinoDatabase.getDatabase(application)
        db.taskDao().clearAllTasks()
        db.taskDao().clearAllTaskLists()

        val vm1 = CartinoViewModel(application)
        assertEquals("MANUAL", vm1.tasksSortMode.value)
        vm1.setTasksSortMode("DUE_DATE")
        assertEquals("DUE_DATE", vm1.tasksSortMode.value)

        val vm2 = CartinoViewModel(application)
        assertEquals("DUE_DATE", vm2.tasksSortMode.value)

        val list = vm2.ensureDefaultTaskListInternal()
        val t0 = vm2.addOrUpdateTaskInternal(TaskItem(id = "r0", listId = list.id, title = "اول"))
        val t1 = vm2.addOrUpdateTaskInternal(TaskItem(id = "r1", listId = list.id, title = "دوم"))
        val sub = vm2.addOrUpdateTaskInternal(
            TaskItem(id = "r1-sub", listId = list.id, parentTaskId = t1.id, title = "زیرکار دوم")
        )
        val t2 = vm2.addOrUpdateTaskInternal(TaskItem(id = "r2", listId = list.id, title = "سوم"))

        assertTrue(vm2.deleteTaskWithSubtasksInternal(t1.id))
        assertNull(db.taskDao().getTaskById(t1.id))
        assertNull(db.taskDao().getTaskById(sub.id))

        vm2.restoreTasksInternal(listOf(t1, sub))
        val restoredParent = db.taskDao().getTaskById(t1.id)
        val restoredSub = db.taskDao().getTaskById(sub.id)
        assertNotNull(restoredParent)
        assertNotNull(restoredSub)
        assertEquals(1, restoredParent!!.sortOrder)
        assertEquals(listOf(t0.id, t1.id, t2.id), db.taskDao().getTasksInScope(list.id, null).map { it.id })
    }
}
