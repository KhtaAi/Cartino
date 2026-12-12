package com.example

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.data.model.TaskItem
import com.example.data.model.TaskList
import com.example.ui.ALL_TASKS_VIRTUAL_LIST_ID
import com.example.ui.screens.TasksScreenContent
import com.example.ui.theme.CartinoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TaskViewModeTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun sampleList(id: String = "l1", name: String = "وظایف من") =
        TaskList(id = id, name = name, sortOrder = 0, createdAt = 100L)

    @Test
    fun clickingTaskRow_opensReadOnlyTaskViewSheetWithMetadataAndCloseButton() {
        val list = sampleList()
        val task = TaskItem(
            id = "t1",
            listId = list.id,
            title = "بازبینی قرارداد",
            details = "بررسی بندهای مالی\nتایید نهایی حقوقی",
            dueDateJalali = "1405/09/25",
            dueTimeMinutes = 14 * 60 + 30,
            recurrenceType = TaskItem.RECURRENCE_WEEKLY,
            sortOrder = 0
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(list),
                        tasks = listOf(task),
                        searchQuery = "",
                        onSearchQueryChange = {},
                        activeListId = list.id
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("task_row_t1").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_view_sheet").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_view_title").assertTextContains("بازبینی قرارداد")
        composeTestRule.onNodeWithTag("task_view_details").assertTextContains("بررسی بندهای مالی", substring = true)
        composeTestRule.onNodeWithTag("task_view_date_chip").assertTextContains("1405/09/25", substring = true)
        composeTestRule.onNodeWithTag("task_view_time").assertTextContains("14:30", substring = true)
        composeTestRule.onNodeWithTag("task_view_repeat_chip").assertTextContains("هفتگی", substring = true)
        composeTestRule.onNodeWithTag("task_view_list_chip").assertDoesNotExist()

        composeTestRule.onNodeWithTag("task_view_close_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_view_sheet").assertDoesNotExist()
    }

    @Test
    fun readOnlyViewSheet_containsNoEditableTextFields() {
        val list = sampleList()
        val task = TaskItem(
            id = "t1",
            listId = list.id,
            title = "ارسال گزارش",
            details = "متن توضیحات کامل",
            dueDateJalali = "1405/10/01",
            sortOrder = 0
        )
        val sub = TaskItem(
            id = "s1",
            listId = list.id,
            parentTaskId = "t1",
            title = "جمع‌آوری آمار",
            sortOrder = 0
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(list),
                        tasks = listOf(task, sub),
                        searchQuery = "",
                        onSearchQueryChange = {},
                        activeListId = list.id
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("task_row_t1").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_view_sheet").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_sheet_title_field").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_sheet_details_field").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_sheet_subtask_input").assertDoesNotExist()

        val editableInsideViewSheet = SemanticsMatcher.expectValue(
            key = androidx.compose.ui.semantics.SemanticsProperties.IsEditable,
            expectedValue = true
        )
        composeTestRule.onAllNodes(
            hasAnyAncestor(hasTestTag("task_view_sheet")) and (hasSetTextAction() or editableInsideViewSheet),
            useUnmergedTree = true
        ).assertCountEquals(0)
    }

    @Test
    fun clickingEditButtonInViewSheet_closesViewSheetAndOpensPrefilledEditDialog() {
        val list = sampleList()
        val task = TaskItem(
            id = "t-edit",
            listId = list.id,
            title = "خرید تجهیزات",
            details = "کابل شبکه و آداپتور",
            dueDateJalali = "1405/09/28",
            dueTimeMinutes = 9 * 60 + 15,
            recurrenceType = TaskItem.RECURRENCE_MONTHLY,
            sortOrder = 0
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(list),
                        tasks = listOf(task),
                        searchQuery = "",
                        onSearchQueryChange = {},
                        activeListId = list.id
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("task_row_t-edit").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_view_sheet").assertIsDisplayed()

        composeTestRule.onNodeWithTag("task_view_edit_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_view_sheet").assertDoesNotExist()
        composeTestRule.onNodeWithText("ویرایش وظیفه").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_sheet_title_field").assertTextContains("خرید تجهیزات")
        composeTestRule.onNodeWithTag("task_sheet_details_field").assertTextContains("کابل شبکه و آداپتور")
        composeTestRule.onNodeWithTag("task_sheet_date_button").assertTextContains("1405/09/28", substring = true)
        composeTestRule.onNodeWithTag("task_sheet_time_button").assertTextContains("09:15", substring = true)
        composeTestRule.onNodeWithTag("task_sheet_recurrence_selector")
            .performScrollTo()
            .assertTextContains("ماهانه", substring = true)
    }

    @Test
    fun threeDotEditMenuItem_opensEditDialogDirectlyWithoutViewSheet() {
        val list = sampleList()
        val task = TaskItem(
            id = "t-menu",
            listId = list.id,
            title = "تماس با مشتری",
            details = "پیگیری فاکتور",
            sortOrder = 0
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(list),
                        tasks = listOf(task),
                        searchQuery = "",
                        onSearchQueryChange = {},
                        activeListId = list.id
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("task_menu_t-menu").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_edit_t-menu").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_view_sheet").assertDoesNotExist()
        composeTestRule.onNodeWithText("ویرایش وظیفه").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_sheet_title_field").assertTextContains("تماس با مشتری")
    }

    @Test
    fun togglingSubtaskInsideTaskViewSheet_updatesSubtaskCompletionLive() {
        val list = sampleList()
        var tasksState by mutableStateOf(
            listOf(
                TaskItem(id = "p1", listId = list.id, title = "آماده‌سازی ارائه", sortOrder = 0),
                TaskItem(id = "s1", listId = list.id, parentTaskId = "p1", title = "ساخت اسلایدها", sortOrder = 0),
                TaskItem(id = "s2", listId = list.id, parentTaskId = "p1", title = "مرور متن", sortOrder = 1)
            )
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(list),
                        tasks = tasksState,
                        searchQuery = "",
                        onSearchQueryChange = {},
                        activeListId = list.id,
                        onToggleComplete = { target ->
                            tasksState = tasksState.map {
                                if (it.id == target.id) {
                                    it.copy(completedAt = if (it.completedAt == null) 5000L else null)
                                } else {
                                    it
                                }
                            }
                        }
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("task_row_p1").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_view_subtask_s1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_view_subtasks_progress").assertTextContains("0/2")

        composeTestRule.onNodeWithTag("task_view_subtask_checkbox_s1").performClick()
        composeTestRule.waitForIdle()

        assertTrue(tasksState.first { it.id == "s1" }.isCompleted)
        composeTestRule.onNodeWithTag("task_view_sheet").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_view_subtasks_progress").assertTextContains("1/2")

        // Undo completion from the same read-only view sheet
        composeTestRule.onNodeWithTag("task_view_subtask_checkbox_s1").performClick()
        composeTestRule.waitForIdle()
        assertEquals(null, tasksState.first { it.id == "s1" }.completedAt)
        composeTestRule.onNodeWithTag("task_view_subtasks_progress").assertTextContains("0/2")
    }

    @Test
    fun allTasksView_showsListChipInsideTaskViewSheet() {
        val listWork = sampleList(id = "l-work", name = "پروژه اداری")
        val task = TaskItem(
            id = "t-all",
            listId = listWork.id,
            title = "ارسال نامه رسمی",
            dueDateJalali = "1405/10/05",
            sortOrder = 0
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(listWork),
                        tasks = listOf(task),
                        searchQuery = "",
                        onSearchQueryChange = {},
                        activeListId = ALL_TASKS_VIRTUAL_LIST_ID,
                        lastRealListId = listWork.id
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("task_row_t-all").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_view_sheet").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_view_list_chip").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_view_list_chip").assertTextContains("پروژه اداری", substring = true)
    }

    @Test
    fun fabStillOpensCreateModeAddEditTaskDialog() {
        val list = sampleList()
        val existing = TaskItem(id = "t1", listId = list.id, title = "کار قبلی", sortOrder = 0)

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(list),
                        tasks = listOf(existing),
                        searchQuery = "",
                        onSearchQueryChange = {},
                        activeListId = list.id
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("tasks_fab_add").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_view_sheet").assertDoesNotExist()
        composeTestRule.onNodeWithText("وظیفه جدید").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_sheet_title_field").assertIsDisplayed()
    }
}
