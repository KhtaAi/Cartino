package com.example

import android.app.Application
import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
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
class TaskSubtaskUiTest {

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
    fun nestedSubtasksRenderIndentedWithProgressChip_andStayManuallyOrderedEvenInDueDateMode() {
        val defaultList = sampleList()
        val tasks = listOf(
            sampleTask(id = "p1", title = "سفر شمال", dueDateJalali = "1405/10/10", sortOrder = 0),
            sampleTask(id = "s1", parentTaskId = "p1", title = "رزرو اقامتگاه", completedAt = 1000L, sortOrder = 0),
            sampleTask(id = "s2", parentTaskId = "p1", title = "چک کردن ماشین", sortOrder = 1),
            sampleTask(id = "p2", title = "خرید بلیت", dueDateJalali = "1405/09/15", sortOrder = 1)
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

        // Progress chip "1/2" shown on parent row
        composeTestRule.onNodeWithTag("task_subtask_progress_p1", useUnmergedTree = true).assertExists()
        composeTestRule.onNodeWithText("1/2", substring = true).assertExists()

        // Subtasks rendered nested immediately below parent without collapsing, and completed subtask does NOT go to completed section
        composeTestRule.onNodeWithTag("tasks_completed_header").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_subtask_row_s1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_subtask_row_s2").assertIsDisplayed()

        val p1Bounds = composeTestRule.onNodeWithTag("task_row_p1").fetchSemanticsNode().boundsInRoot
        val s1Bounds = composeTestRule.onNodeWithTag("task_subtask_row_s1").fetchSemanticsNode().boundsInRoot
        val s2Bounds = composeTestRule.onNodeWithTag("task_subtask_row_s2").fetchSemanticsNode().boundsInRoot
        val p2Bounds = composeTestRule.onNodeWithTag("task_row_p2").fetchSemanticsNode().boundsInRoot

        // RTL indentation puts subtask right edge further left than parent right edge
        assertTrue(s1Bounds.right < p1Bounds.right)
        assertTrue(p1Bounds.top < s1Bounds.top)
        assertTrue(s1Bounds.top < s2Bounds.top)
        assertTrue(s2Bounds.top < p2Bounds.top)

        // Switch to DUE_DATE mode: p2 moves above p1, while s1 remains above s2 under p1
        sortMode = TaskSortMode.DUE_DATE
        composeTestRule.waitForIdle()

        val p2TopDue = composeTestRule.onNodeWithTag("task_row_p2").fetchSemanticsNode().boundsInRoot.top
        val p1TopDue = composeTestRule.onNodeWithTag("task_row_p1").fetchSemanticsNode().boundsInRoot.top
        val s1TopDue = composeTestRule.onNodeWithTag("task_subtask_row_s1").fetchSemanticsNode().boundsInRoot.top
        val s2TopDue = composeTestRule.onNodeWithTag("task_subtask_row_s2").fetchSemanticsNode().boundsInRoot.top
        assertTrue(p2TopDue < p1TopDue)
        assertTrue(p1TopDue < s1TopDue)
        assertTrue(s1TopDue < s2TopDue)
    }

    @Test
    fun addSubtaskFromParentMenu_opensSimplifiedSubtaskSheetAndSavesUnderParent() {
        val defaultList = sampleList()
        var tasksState by mutableStateOf(
            listOf(sampleTask(id = "p1", title = "پروژه اصلی", sortOrder = 0))
        )
        var savedTask: TaskItem? = null

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(defaultList),
                        tasks = tasksState,
                        searchQuery = "",
                        onSearchQueryChange = {},
                        onSaveTask = { newTask ->
                            savedTask = newTask
                            tasksState = tasksState + newTask
                        },
                        onToggleComplete = { target ->
                            tasksState = tasksState.map {
                                if (it.id == target.id) {
                                    it.copy(completedAt = if (it.completedAt == null) 1234L else null)
                                } else it
                            }
                        }
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("task_menu_p1").performClick()
        composeTestRule.onNodeWithTag("task_add_subtask_p1").performClick()
        composeTestRule.waitForIdle()

        // Simplified subtask mode hides details, date, time, and list selector
        composeTestRule.onNodeWithText("زیرکار جدید").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_sheet_details_field").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_sheet_date_button").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_sheet_time_button").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_sheet_list_selector").assertDoesNotExist()

        composeTestRule.onNodeWithTag("task_sheet_title_field").performTextInput("مرحله اول")
        composeTestRule.onNodeWithTag("task_sheet_save").performClick()
        composeTestRule.waitForIdle()

        assertNotNull(savedTask)
        assertEquals("p1", savedTask!!.parentTaskId)
        assertEquals("list-default", savedTask!!.listId)
        assertEquals("مرحله اول", savedTask!!.title)
        composeTestRule.onNodeWithTag("task_subtask_row_${savedTask!!.id}").assertIsDisplayed()
        composeTestRule.onNodeWithText("0/1", substring = true).assertExists()

        // Toggle subtask completion updates parent progress chip to 1/1
        composeTestRule.onNodeWithTag("task_subtask_checkbox_${savedTask!!.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("1/1", substring = true).assertExists()
    }

    @Test
    fun editSheetSubtasksSection_allowsQuickAddToggleDelete_andShowsHintOnNewTask() {
        val defaultList = sampleList()
        var tasksState by mutableStateOf(
            listOf(
                sampleTask(id = "p1", title = "تنظیم قرارداد", sortOrder = 0),
                sampleTask(id = "s1", parentTaskId = "p1", title = "بررسی بند ۱", sortOrder = 0)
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
                        onSaveTask = { task ->
                            tasksState = tasksState.filterNot { it.id == task.id } + task
                        },
                        onToggleComplete = { target ->
                            tasksState = tasksState.map {
                                if (it.id == target.id) {
                                    it.copy(completedAt = if (it.completedAt == null) 2000L else null)
                                } else it
                            }
                        },
                        onDeleteTask = { target ->
                            tasksState = tasksState.filterNot { it.id == target.id || it.parentTaskId == target.id }
                        }
                    )
                }
            }
        }

        // New task creation sheet shows helper hint instead of quick-add input
        composeTestRule.onNodeWithTag("tasks_fab_add").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_sheet_subtasks_section").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("پس از ذخیره می‌توانید زیرکار اضافه کنید").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_sheet_subtask_input").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_sheet_cancel").performClick()
        composeTestRule.waitForIdle()

        // Edit existing saved parent task shows live subtasks + quick-add input
        composeTestRule.onNodeWithTag("task_row_p1").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_view_edit_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_sheet_subtasks_section").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("sheet_subtask_checkbox_s1").performScrollTo().assertIsDisplayed()

        // Quick-add a new subtask inside the edit sheet
        composeTestRule.onNodeWithTag("task_sheet_subtask_input").performScrollTo().performTextInput("امضای نهایی")
        composeTestRule.onNodeWithTag("task_sheet_subtask_add").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        val addedSub = tasksState.firstOrNull { it.parentTaskId == "p1" && it.title == "امضای نهایی" }
        assertNotNull(addedSub)

        // Toggle s1 inside edit sheet and delete it
        composeTestRule.onNodeWithTag("sheet_subtask_checkbox_s1").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertTrue(tasksState.first { it.id == "s1" }.isCompleted)

        composeTestRule.onNodeWithTag("sheet_subtask_delete_s1").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertTrue(tasksState.none { it.id == "s1" })
    }

    @Test
    fun promoteSubtaskTurnsItIntoTopLevelTask() {
        val defaultList = sampleList()
        var tasksState by mutableStateOf(
            listOf(
                sampleTask(id = "p1", title = "والد", sortOrder = 0),
                sampleTask(id = "s1", parentTaskId = "p1", title = "زیرکار قابل ارتقا", sortOrder = 0)
            )
        )
        var promotedArgs: Pair<String, String?>? = null

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(defaultList),
                        tasks = tasksState,
                        searchQuery = "",
                        onSearchQueryChange = {},
                        onSetTaskParent = { task, newParentId ->
                            promotedArgs = task.id to newParentId
                            tasksState = tasksState.map {
                                if (it.id == task.id) it.copy(parentTaskId = newParentId, sortOrder = 1) else it
                            }
                        }
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("task_menu_s1").performClick()
        composeTestRule.onNodeWithTag("task_promote_s1").performClick()
        composeTestRule.waitForIdle()

        assertEquals("s1" to null, promotedArgs)
        composeTestRule.onNodeWithTag("task_subtask_row_s1").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_row_s1").assertIsDisplayed()
    }

    @Test
    fun indentDialogIndentsSoloTask_andParentWithSubtasksHidesIndentMenuOption() {
        val defaultList = sampleList()
        var tasksState by mutableStateOf(
            listOf(
                sampleTask(id = "p1", title = "وظیفه دارای زیرکار", sortOrder = 0),
                sampleTask(id = "s1", parentTaskId = "p1", title = "زیرکار موجود", sortOrder = 0),
                sampleTask(id = "p2", title = "وظیفه مستقل", sortOrder = 1)
            )
        )
        var indentCall: Pair<String, String?>? = null

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(defaultList),
                        tasks = tasksState,
                        searchQuery = "",
                        onSearchQueryChange = {},
                        onSetTaskParent = { task, newParentId ->
                            indentCall = task.id to newParentId
                            tasksState = tasksState.map {
                                if (it.id == task.id) it.copy(parentTaskId = newParentId) else it
                            }
                        }
                    )
                }
            }
        }

        // p1 already has a subtask -> indent option must be absent from its menu
        composeTestRule.onNodeWithTag("task_menu_p1").performClick()
        composeTestRule.onNodeWithTag("task_add_subtask_p1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_indent_p1").assertDoesNotExist()
        // Close menu by clicking a neutral area or pressing escape via delete/edit? Click edit then cancel sheet
        composeTestRule.onNodeWithTag("task_edit_p1").performClick()
        composeTestRule.onNodeWithTag("task_sheet_cancel").performClick()
        composeTestRule.waitForIdle()

        // p2 has no subtasks -> indent option opens SelectParentTaskDialog excluding p2 & s1
        composeTestRule.onNodeWithTag("task_menu_p2").performClick()
        composeTestRule.onNodeWithTag("task_indent_p2").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("parent_picker_item_p2").assertDoesNotExist()
        composeTestRule.onNodeWithTag("parent_picker_item_s1").assertDoesNotExist()
        composeTestRule.onNodeWithTag("parent_picker_item_p1").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()

        assertEquals("p2" to "p1", indentCall)
        composeTestRule.onNodeWithTag("task_subtask_row_p2").assertIsDisplayed()
    }

    @Test
    fun menuMoveUpAndMoveDown_respectBoundariesAndReorderWithinScope() {
        val defaultList = sampleList()
        var tasksState by mutableStateOf(
            listOf(
                sampleTask(id = "p1", title = "اول", sortOrder = 0),
                sampleTask(id = "s1", parentTaskId = "p1", title = "زیرکار یک", sortOrder = 0),
                sampleTask(id = "s2", parentTaskId = "p1", title = "زیرکار دو", sortOrder = 1),
                sampleTask(id = "p2", title = "دوم", sortOrder = 1)
            )
        )
        val reorderCalls = mutableListOf<Triple<String, String?, List<String>>>()

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(defaultList),
                        tasks = tasksState,
                        searchQuery = "",
                        onSearchQueryChange = {},
                        onReorderTasks = { listId, parentId, ids ->
                            reorderCalls.add(Triple(listId, parentId, ids))
                            tasksState = tasksState.map { t ->
                                if (t.listId == listId && t.parentTaskId == parentId) {
                                    val idx = ids.indexOf(t.id)
                                    if (idx >= 0) t.copy(sortOrder = idx) else t
                                } else t
                            }
                        }
                    )
                }
            }
        }

        // First parent p1: move up disabled, move down enabled
        composeTestRule.onNodeWithTag("task_menu_p1").performClick()
        composeTestRule.onNodeWithTag("task_move_up_p1").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("task_move_down_p1").assertIsEnabled().performClick()
        composeTestRule.waitForIdle()

        assertEquals(Triple("list-default", null, listOf("p2", "p1")), reorderCalls.last())
        val p2Top = composeTestRule.onNodeWithTag("task_row_p2").fetchSemanticsNode().boundsInRoot.top
        val p1Top = composeTestRule.onNodeWithTag("task_row_p1").fetchSemanticsNode().boundsInRoot.top
        assertTrue(p2Top < p1Top)

        // Subtask s2 moves up above s1 within p1 scope
        composeTestRule.onNodeWithTag("task_menu_s2").performClick()
        composeTestRule.onNodeWithTag("task_move_down_s2").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("task_move_up_s2").assertIsEnabled().performClick()
        composeTestRule.waitForIdle()

        assertEquals(Triple("list-default", "p1", listOf("s2", "s1")), reorderCalls.last())
        val s2Top = composeTestRule.onNodeWithTag("task_subtask_row_s2").fetchSemanticsNode().boundsInRoot.top
        val s1Top = composeTestRule.onNodeWithTag("task_subtask_row_s1").fetchSemanticsNode().boundsInRoot.top
        assertTrue(s2Top < s1Top)
    }

    @Test
    fun moveTaskToListDialog_movesParentWithSubtasksShowsSnackbar_andPromotesMovedSubtask(): Unit = runBlocking {
        val l1 = sampleList(id = "l1", name = TaskList.DEFAULT_NAME, sortOrder = 0)
        val l2 = sampleList(id = "l2", name = "کار", sortOrder = 1)
        var listsState by mutableStateOf(listOf(l1, l2))
        var tasksState by mutableStateOf(
            listOf(
                sampleTask(id = "p1", listId = "l1", title = "کار مشترک", sortOrder = 0),
                sampleTask(id = "s1", listId = "l1", parentTaskId = "p1", title = "زیرکار همراه", sortOrder = 0)
            )
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listsState,
                        tasks = tasksState,
                        searchQuery = "",
                        onSearchQueryChange = {},
                        onMoveTaskToList = { target, dest ->
                            tasksState = tasksState.map { item ->
                                when {
                                    item.id == target.id -> item.copy(listId = dest.id, parentTaskId = null)
                                    item.parentTaskId == target.id -> item.copy(listId = dest.id)
                                    else -> item
                                }
                            }
                        }
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("task_menu_p1").performClick()
        composeTestRule.onNodeWithTag("task_move_to_list_p1").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("move_dialog_item_l1").assertDoesNotExist()
        composeTestRule.onNodeWithTag("move_dialog_item_l2").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("به «کار» منتقل شد").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tasks_empty_state").assertIsDisplayed()

        // Switch to destination list "کار" -> parent + subtask are both present
        composeTestRule.onNodeWithTag("tasks_list_switcher").performClick()
        composeTestRule.onNodeWithTag("task_list_sheet_item_l2").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_row_p1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_subtask_row_s1").assertIsDisplayed()

        // Verify ViewModel.moveTaskToListInternal promotes a moved subtask to top-level in target list
        val application = ApplicationProvider.getApplicationContext<Application>()
        application.getSharedPreferences("cartino_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        val db = CartinoDatabase.getDatabase(application)
        db.taskDao().clearAllTasks()
        db.taskDao().clearAllTaskLists()
        val vm = CartinoViewModel(application)
        val src = vm.addOrUpdateTaskListInternal(TaskList(id = "vm-l1", name = "مبدا", sortOrder = 0))
        val dst = vm.addOrUpdateTaskListInternal(TaskList(id = "vm-l2", name = "مقصد", sortOrder = 1))
        val vmParent = vm.addOrUpdateTaskInternal(TaskItem(id = "vm-p1", listId = src.id, title = "والد"))
        val vmSub = vm.addOrUpdateTaskInternal(
            TaskItem(id = "vm-s1", listId = src.id, parentTaskId = vmParent.id, title = "زیرکار")
        )
        val movedSub = vm.moveTaskToListInternal(vmSub.id, dst.id)
        assertEquals(dst.id, movedSub.listId)
        assertNull(movedSub.parentTaskId)
    }

    @Test
    fun completedParentWithChildrenMovesTogetherToCompletedSection_andCountsOnlyParent() {
        val defaultList = sampleList()
        val tasks = listOf(
            sampleTask(id = "p_done", title = "کار تکمیل‌شده", completedAt = 5000L, sortOrder = 0),
            sampleTask(id = "s_done", parentTaskId = "p_done", title = "زیرکار تمام", completedAt = 4000L, sortOrder = 0),
            sampleTask(id = "s_open", parentTaskId = "p_done", title = "زیرکار باز", completedAt = null, sortOrder = 1)
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(defaultList),
                        tasks = tasks,
                        searchQuery = "",
                        onSearchQueryChange = {}
                    )
                }
            }
        }

        // Completed section header counts only top-level parent (1, not 3) and starts collapsed
        composeTestRule.onNodeWithTag("tasks_completed_header").assertIsDisplayed()
        composeTestRule.onNodeWithText("انجام‌شده‌ها (1)").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_row_p_done").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_subtask_row_s_open").assertDoesNotExist()

        // Expand completed section -> parent and BOTH subtasks (open & completed) render nested there
        composeTestRule.onNodeWithTag("tasks_completed_header").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_row_p_done").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_subtask_row_s_done").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tasks_main_list")
            .performScrollToNode(hasTestTag("task_subtask_row_s_open"))
        composeTestRule.onNodeWithTag("task_subtask_row_s_open").assertIsDisplayed()
    }

    @Test
    fun dragHandlesShownOnlyInManualModeWithoutSearch_andLongPressDragReordersTasks() {
        val defaultList = sampleList()
        var tasksState by mutableStateOf(
            listOf(
                sampleTask(id = "p1", title = "اول", dueDateJalali = "1405/10/20", sortOrder = 0),
                sampleTask(id = "p2", title = "دوم", dueDateJalali = "1405/09/10", sortOrder = 1)
            )
        )
        var sortMode by mutableStateOf(TaskSortMode.MANUAL)
        var searchQuery by mutableStateOf("")
        var reorderedResult: List<String>? = null

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(defaultList),
                        tasks = tasksState,
                        searchQuery = searchQuery,
                        onSearchQueryChange = { searchQuery = it },
                        sortMode = sortMode,
                        onSortModeChange = { sortMode = it },
                        onReorderTasks = { listId, parentId, ids ->
                            if (parentId == null) {
                                reorderedResult = ids
                                tasksState = tasksState.map { t ->
                                    val idx = ids.indexOf(t.id)
                                    if (t.listId == listId && t.parentTaskId == null && idx >= 0) {
                                        t.copy(sortOrder = idx)
                                    } else t
                                }
                            }
                        }
                    )
                }
            }
        }

        // Manual mode & no search -> drag handles are visible
        composeTestRule.onNodeWithTag("task_drag_handle_p1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_drag_handle_p2").assertIsDisplayed()

        // Long-press drag handle of p1 downward past p2 triggers reorderTasks
        val p1TopBefore = composeTestRule.onNodeWithTag("task_row_p1").fetchSemanticsNode().boundsInRoot.top
        val p2Bounds = composeTestRule.onNodeWithTag("task_row_p2").fetchSemanticsNode().boundsInRoot
        val dragDistance = (p2Bounds.bottom - p1TopBefore) + 20f

        composeTestRule.onNodeWithTag("task_drag_handle_p1").performTouchInput {
            down(center)
            advanceEventTime(650L)
            moveBy(Offset(0f, dragDistance))
            advanceEventTime(50L)
            up()
        }
        composeTestRule.waitForIdle()

        assertEquals(listOf("p2", "p1"), reorderedResult)

        // Switching to DUE_DATE hides drag handles completely
        composeTestRule.onNodeWithTag("tasks_sort_menu").performClick()
        composeTestRule.onNodeWithTag("tasks_sort_option_due_date").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_drag_handle_p1").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_drag_handle_p2").assertDoesNotExist()

        // Back to MANUAL + active search also hides drag handles
        sortMode = TaskSortMode.MANUAL
        searchQuery = "اول"
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_drag_handle_p1").assertDoesNotExist()
    }
}
