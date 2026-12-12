package com.example

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.data.local.CartinoDatabase
import com.example.data.local.TaskDao
import com.example.data.model.TaskItem
import com.example.data.model.TaskList
import com.example.ui.ALL_TASKS_VIRTUAL_LIST_ID
import com.example.ui.CartinoViewModel
import com.example.ui.PREF_TASKS_ACTIVE_LIST_ID
import com.example.ui.PREF_TASKS_LAST_REAL_LIST_ID
import com.example.ui.screens.TaskSortMode
import com.example.ui.screens.TasksScreen
import com.example.ui.screens.TasksScreenContent
import com.example.ui.theme.CartinoTheme
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.example.util.TaskReminderManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TaskAllTasksViewTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var application: Application
    private lateinit var db: CartinoDatabase
    private lateinit var taskDao: TaskDao
    private val viewModelStores = mutableListOf<ViewModelStore>()

    @Before
    fun setup(): Unit = runBlocking {
        application = ApplicationProvider.getApplicationContext()
        application.getSharedPreferences(TaskReminderManager.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()

        db = CartinoDatabase.getDatabase(application)
        taskDao = db.taskDao()
        taskDao.clearAllTasks()
        taskDao.clearAllTaskLists()
    }

    @After
    fun tearDown() {
        viewModelStores.forEach { it.clear() }
        viewModelStores.clear()
    }

    private fun createManagedViewModel(): CartinoViewModel {
        val store = ViewModelStore()
        viewModelStores.add(store)
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return CartinoViewModel(application) as T
            }
        }
        return ViewModelProvider(store, factory)[CartinoViewModel::class.java]
    }

    private fun prefs() =
        application.getSharedPreferences(TaskReminderManager.PREFS_NAME, Context.MODE_PRIVATE)

    private fun waitUntilCondition(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertTrue("Condition was not satisfied within ${timeoutMs}ms", predicate())
    }

    @Test
    fun switcherPinsAllTasksRowWithTotalOpenCountAndNoMenu_andSelectsVirtualView() {
        val personal = TaskList(id = "l-personal", name = "شخصی", sortOrder = 0)
        val work = TaskList(id = "l-work", name = "اداری", sortOrder = 1)
        val tasks = listOf(
            TaskItem(id = "t1", listId = personal.id, title = "خرید نان", sortOrder = 0),
            TaskItem(id = "t2", listId = personal.id, title = "ورزش", completedAt = 1000L, sortOrder = 1),
            TaskItem(id = "sub1", listId = personal.id, parentTaskId = "t1", title = "زیرکار باز", sortOrder = 0),
            TaskItem(id = "t3", listId = work.id, title = "گزارش ماهانه", sortOrder = 0),
            TaskItem(id = "t4", listId = work.id, title = "تماس با تیم", sortOrder = 1)
        )
        var selectedActiveId by mutableStateOf<String?>(personal.id)

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(personal, work),
                        tasks = tasks,
                        searchQuery = "",
                        onSearchQueryChange = {},
                        activeListId = selectedActiveId,
                        lastRealListId = personal.id,
                        onActiveListChange = { selectedActiveId = it }
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("tasks_list_switcher").performClick()
        composeTestRule.waitForIdle()

        // Virtual "همه وظایف" row sits above real lists with open top-level count = 3 (t1, t3, t4)
        val allRow = composeTestRule.onNodeWithTag("task_list_all_row")
        val firstRealRow = composeTestRule.onNodeWithTag("task_list_sheet_item_${personal.id}")
        allRow.assertIsDisplayed()
        assertTrue(
            allRow.fetchSemanticsNode().boundsInRoot.top <
                firstRealRow.fetchSemanticsNode().boundsInRoot.top
        )
        composeTestRule.onNodeWithText("همه وظایف").assertIsDisplayed()
        composeTestRule.onNodeWithText("3", substring = false).assertExists()
        composeTestRule.onNodeWithTag("task_list_menu_$ALL_TASKS_VIRTUAL_LIST_ID").assertDoesNotExist()

        allRow.performClick()
        composeTestRule.waitForIdle()

        assertEquals(ALL_TASKS_VIRTUAL_LIST_ID, selectedActiveId)
        composeTestRule.onNodeWithTag("tasks_list_switcher").assertTextContains("همه وظایف", substring = true)
        composeTestRule.onNodeWithTag("tasks_list_switcher").assertTextContains("3", substring = true)
    }

    @Test
    fun allTasksView_rendersMultiListTasksWithChips_andRespectsManualAndDueDateOrder() {
        val listA = TaskList(id = "la", name = "لیست اول", sortOrder = 0, createdAt = 100L)
        val listB = TaskList(id = "lb", name = "لیست دوم", sortOrder = 1, createdAt = 200L)
        val tasks = listOf(
            TaskItem(
                id = "tb-early",
                listId = listB.id,
                title = "کار فوری لیست دوم",
                dueDateJalali = "1405/09/10",
                dueTimeMinutes = 9 * 60,
                sortOrder = 0
            ),
            TaskItem(
                id = "ta-nodate",
                listId = listA.id,
                title = "کار بدون تاریخ لیست اول",
                dueDateJalali = "",
                sortOrder = 0
            ),
            TaskItem(
                id = "ta-late",
                listId = listA.id,
                title = "کار دیرتر لیست اول",
                dueDateJalali = "1405/09/25",
                sortOrder = 1
            )
        )
        var sortMode by mutableStateOf(TaskSortMode.MANUAL)

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(listA, listB),
                        tasks = tasks,
                        searchQuery = "",
                        onSearchQueryChange = {},
                        sortMode = sortMode,
                        onSortModeChange = { sortMode = it },
                        activeListId = ALL_TASKS_VIRTUAL_LIST_ID,
                        lastRealListId = listA.id
                    )
                }
            }
        }

        // All parents rendered with their real list chip
        composeTestRule.onNodeWithTag("task_row_ta-nodate").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_row_ta-late").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_row_tb-early").assertIsDisplayed()

        composeTestRule.onNodeWithTag("task_list_chip_ta-nodate", useUnmergedTree = true).assertExists()
        composeTestRule.onNodeWithTag("task_list_chip_tb-early", useUnmergedTree = true).assertExists()
        composeTestRule.onAllNodesWithText("لیست اول").assertCountEquals(2)
        composeTestRule.onAllNodesWithText("لیست دوم").assertCountEquals(1)

        // MANUAL mode: listA (sortOrder 0) tasks precede listB (sortOrder 1)
        val topANoDate = composeTestRule.onNodeWithTag("task_row_ta-nodate").fetchSemanticsNode().boundsInRoot.top
        val topALate = composeTestRule.onNodeWithTag("task_row_ta-late").fetchSemanticsNode().boundsInRoot.top
        val topBEarly = composeTestRule.onNodeWithTag("task_row_tb-early").fetchSemanticsNode().boundsInRoot.top
        assertTrue(topANoDate < topALate)
        assertTrue(topALate < topBEarly)

        // DUE_DATE mode: earliest date first, undated last across all lists
        sortMode = TaskSortMode.DUE_DATE
        composeTestRule.waitForIdle()

        val dueBEarly = composeTestRule.onNodeWithTag("task_row_tb-early").fetchSemanticsNode().boundsInRoot.top
        val dueALate = composeTestRule.onNodeWithTag("task_row_ta-late").fetchSemanticsNode().boundsInRoot.top
        val dueANoDate = composeTestRule.onNodeWithTag("task_row_ta-nodate").fetchSemanticsNode().boundsInRoot.top
        assertTrue(dueBEarly < dueALate)
        assertTrue(dueALate < dueANoDate)
    }

    @Test
    fun allTasksView_completionFromAllTasksMovesTaskToCompletedAndUpdatesOpenCount() {
        val listA = TaskList(id = "la", name = "خانه", sortOrder = 0)
        val listB = TaskList(id = "lb", name = "کار", sortOrder = 1)
        var tasksState by mutableStateOf(
            listOf(
                TaskItem(id = "t1", listId = listA.id, title = "پرداخت اجاره", sortOrder = 0),
                TaskItem(id = "t2", listId = listB.id, title = "ارسال ایمیل", sortOrder = 0)
            )
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(listA, listB),
                        tasks = tasksState,
                        searchQuery = "",
                        onSearchQueryChange = {},
                        activeListId = ALL_TASKS_VIRTUAL_LIST_ID,
                        lastRealListId = listA.id,
                        onToggleComplete = { target ->
                            tasksState = tasksState.map {
                                if (it.id == target.id) {
                                    it.copy(completedAt = if (it.completedAt == null) 5000L else null)
                                } else it
                            }
                        }
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("tasks_list_switcher").assertTextContains("2", substring = true)

        composeTestRule.onNodeWithTag("task_checkbox_t2").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("tasks_list_switcher").assertTextContains("1", substring = true)
        composeTestRule.onNodeWithTag("task_row_t2").assertDoesNotExist()
        composeTestRule.onNodeWithTag("tasks_completed_header").assertIsDisplayed()
        composeTestRule.onNodeWithText("انجام‌شده‌ها (1)").assertIsDisplayed()
    }

    @Test
    fun allTasksView_hidesDragHandlesAndMoveUpDownMenuItemsInBothSortModes() {
        val listA = TaskList(id = "la", name = "لیست یک", sortOrder = 0)
        val listB = TaskList(id = "lb", name = "لیست دو", sortOrder = 1)
        val tasks = listOf(
            TaskItem(id = "p1", listId = listA.id, title = "والد اول", sortOrder = 0),
            TaskItem(id = "s1", listId = listA.id, parentTaskId = "p1", title = "زیرکار اول", sortOrder = 0),
            TaskItem(id = "s2", listId = listA.id, parentTaskId = "p1", title = "زیرکار دوم", sortOrder = 1),
            TaskItem(id = "p2", listId = listB.id, title = "والد دوم", sortOrder = 0)
        )
        var sortMode by mutableStateOf(TaskSortMode.MANUAL)

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(listA, listB),
                        tasks = tasks,
                        searchQuery = "",
                        onSearchQueryChange = {},
                        sortMode = sortMode,
                        onSortModeChange = { sortMode = it },
                        activeListId = ALL_TASKS_VIRTUAL_LIST_ID,
                        lastRealListId = listA.id
                    )
                }
            }
        }

        // MANUAL mode: no drag handles, no move up/down on parent or subtask
        composeTestRule.onNodeWithTag("task_drag_handle_p1").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_drag_handle_s1").assertDoesNotExist()

        composeTestRule.onNodeWithTag("task_menu_p1").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_move_up_p1").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_move_down_p1").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_snooze_p1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_move_to_list_p1").assertIsDisplayed()

        // Close menu and check subtask menu
        composeTestRule.onNodeWithTag("task_menu_s1").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_move_up_s1").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_move_down_s1").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_promote_s1").assertIsDisplayed()

        // DUE_DATE mode: also no drag handles or move up/down items
        sortMode = TaskSortMode.DUE_DATE
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_drag_handle_p1").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_menu_p2").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_move_up_p2").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_move_down_p2").assertDoesNotExist()
    }

    @Test
    fun allTasksView_aggregatesCompletedParentsAcrossListsWithSubtasksAndListChips() {
        val listA = TaskList(id = "la", name = "آلفا", sortOrder = 0)
        val listB = TaskList(id = "lb", name = "بتا", sortOrder = 1)
        val tasks = listOf(
            TaskItem(
                id = "c1",
                listId = listA.id,
                title = "تکمیل قدیمی",
                completedAt = 2000L,
                sortOrder = 0
            ),
            TaskItem(
                id = "c1-sub",
                listId = listA.id,
                parentTaskId = "c1",
                title = "زیرکار تکمیل‌شده",
                completedAt = 1500L,
                sortOrder = 0
            ),
            TaskItem(
                id = "c2",
                listId = listB.id,
                title = "تکمیل جدید",
                completedAt = 9000L,
                sortOrder = 0
            )
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(listA, listB),
                        tasks = tasks,
                        searchQuery = "",
                        onSearchQueryChange = {},
                        activeListId = ALL_TASKS_VIRTUAL_LIST_ID,
                        lastRealListId = listA.id
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("tasks_completed_header").assertIsDisplayed()
        composeTestRule.onNodeWithText("انجام‌شده‌ها (2)").assertIsDisplayed()

        composeTestRule.onNodeWithTag("tasks_completed_header").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("tasks_main_list").performScrollToNode(hasTestTag("task_row_c2"))
        composeTestRule.onNodeWithTag("task_row_c2").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_list_chip_c2", useUnmergedTree = true).assertExists()

        composeTestRule.onNodeWithTag("tasks_main_list").performScrollToNode(hasTestTag("task_subtask_row_c1-sub"))
        composeTestRule.onNodeWithTag("task_row_c1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_subtask_row_c1-sub").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_list_chip_c1", useUnmergedTree = true).assertExists()

        val c2Top = composeTestRule.onNodeWithTag("task_row_c2").fetchSemanticsNode().boundsInRoot.top
        val c1Top = composeTestRule.onNodeWithTag("task_row_c1").fetchSemanticsNode().boundsInRoot.top
        assertTrue(c2Top < c1Top)
    }

    @Test
    fun allTasksView_fabUsesLastRealList_excludesAllTasksFromSelector_andStaysInAllTasksAfterSave() {
        runBlocking {
            val personal = TaskList(id = "l-personal", name = "شخصی", sortOrder = 0)
            val work = TaskList(id = "l-work", name = "پروژه اداری", sortOrder = 1)
            taskDao.insertTaskList(personal)
            taskDao.insertTaskList(work)
            prefs().edit()
                .putString(PREF_TASKS_ACTIVE_LIST_ID, ALL_TASKS_VIRTUAL_LIST_ID)
                .putString(PREF_TASKS_LAST_REAL_LIST_ID, work.id)
                .commit()
        }

        val vm = createManagedViewModel()
        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreen(viewModel = vm)
                }
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithTag("tasks_fab_add").fetchSemanticsNodes().isNotEmpty() &&
                vm.allTaskLists.value.size == 2
        }

        composeTestRule.onNodeWithTag("tasks_fab_add").performClick()
        composeTestRule.waitForIdle()

        // Default list selector shows last real list ("پروژه اداری"), never "همه وظایف"
        composeTestRule.onNodeWithTag("task_sheet_list_selector")
            .assertTextContains("پروژه اداری", substring = true)

        // Open list dropdown and verify real lists appear while virtual "همه وظایف" does not
        composeTestRule.onNodeWithTag("task_sheet_list_selector").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onAllNodesWithText("همه وظایف").assertCountEquals(1)
        composeTestRule.onAllNodesWithText("شخصی").assertCountEquals(1)
        composeTestRule.onAllNodesWithText("پروژه اداری").assertCountEquals(2)
        composeTestRule.onAllNodesWithText("پروژه اداری")[1].performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_sheet_title_field").performScrollTo().performTextInput("ثبت جلسه جدید")
        composeTestRule.onNodeWithTag("task_sheet_save").performClick()
        composeTestRule.waitForIdle()

        // Saved into real list "l-work", stayed in All Tasks view, and visible with its list chip
        waitUntilCondition {
            runBlocking {
                taskDao.getTasksListByListId("l-work").any { it.title == "ثبت جلسه جدید" }
            }
        }
        val savedTask = runBlocking {
            taskDao.getTasksListByListId("l-work").first { it.title == "ثبت جلسه جدید" }
        }
        assertEquals(ALL_TASKS_VIRTUAL_LIST_ID, vm.activeTaskListId.value)
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithTag("task_row_${savedTask.id}").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("task_row_${savedTask.id}").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_list_chip_${savedTask.id}", useUnmergedTree = true).assertExists()
        composeTestRule.onNodeWithTag("tasks_list_switcher").assertTextContains("همه وظایف", substring = true)
    }

    @Test
    fun viewModel_persistsAllTasksIdNeverInDb_fallsBackLastRealOnDelete_andRestoresAllTasksView() {
        runBlocking {
            val defaultList = TaskList(id = "l-def", name = TaskList.DEFAULT_NAME, sortOrder = 0)
            val workList = TaskList(id = "l-work", name = "پروژه", sortOrder = 1)
            taskDao.insertTaskList(defaultList)
            taskDao.insertTaskList(workList)
            taskDao.insertTask(TaskItem(id = "t-def", listId = defaultList.id, title = "کار پیش‌فرض"))
            taskDao.insertTask(TaskItem(id = "t-work", listId = workList.id, title = "کار پروژه"))
        }

        val vm1 = createManagedViewModel()
        vm1.setActiveTaskList("l-work")
        waitUntilCondition {
            vm1.activeTaskListId.value == "l-work" &&
                vm1.lastRealTaskListId.value == "l-work" &&
                prefs().getString(PREF_TASKS_LAST_REAL_LIST_ID, null) == "l-work"
        }

        // Switch to All Tasks -> active is virtual ID, lastReal remains "l-work", virtual ID never in DB
        vm1.setActiveTaskList(ALL_TASKS_VIRTUAL_LIST_ID)
        waitUntilCondition {
            vm1.activeTaskListId.value == ALL_TASKS_VIRTUAL_LIST_ID &&
                prefs().getString(PREF_TASKS_ACTIVE_LIST_ID, null) == ALL_TASKS_VIRTUAL_LIST_ID
        }
        assertEquals("l-work", vm1.lastRealTaskListId.value)
        runBlocking {
            assertNull(taskDao.getTaskListById(ALL_TASKS_VIRTUAL_LIST_ID))
        }

        // Deleting last real list while in All Tasks keeps active as All Tasks & resets lastReal to remaining first list
        runBlocking {
            assertTrue(vm1.deleteTaskListCascadeInternal("l-work"))
        }
        assertEquals(ALL_TASKS_VIRTUAL_LIST_ID, vm1.activeTaskListId.value)
        assertEquals("l-def", vm1.lastRealTaskListId.value)
        assertEquals("l-def", prefs().getString(PREF_TASKS_LAST_REAL_LIST_ID, null))

        // Re-insert second task & verify recreated ViewModel validates and preserves ALL_TASKS_VIRTUAL_LIST_ID
        runBlocking {
            val extra = TaskList(id = "l-extra", name = "خرید", sortOrder = 1)
            taskDao.insertTaskList(extra)
            taskDao.insertTask(TaskItem(id = "t-extra", listId = extra.id, title = "خرید شیر"))
        }

        val vm2 = createManagedViewModel()
        runBlocking { vm2.validateInitialActiveTaskListInternal() }
        assertEquals(ALL_TASKS_VIRTUAL_LIST_ID, vm2.activeTaskListId.value)
        assertEquals("l-def", vm2.lastRealTaskListId.value)

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreen(viewModel = vm2)
                }
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithTag("task_row_t-def").fetchSemanticsNodes().isNotEmpty() &&
                composeTestRule.onAllNodesWithTag("task_row_t-extra").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("tasks_list_switcher").assertTextContains("همه وظایف", substring = true)
        composeTestRule.onNodeWithTag("task_row_t-def").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_row_t-extra").assertIsDisplayed()
    }
}
