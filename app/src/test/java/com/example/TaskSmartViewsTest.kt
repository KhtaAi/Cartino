package com.example

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.data.local.CartinoDatabase
import com.example.data.local.TaskDao
import com.example.data.model.TaskItem
import com.example.data.model.TaskList
import com.example.ui.ALL_TASKS_VIRTUAL_LIST_ID
import com.example.ui.CartinoViewModel
import com.example.ui.NEXT_7_DAYS_VIRTUAL_LIST_ID
import com.example.ui.OVERDUE_VIRTUAL_LIST_ID
import com.example.ui.PREF_TASKS_ACTIVE_LIST_ID
import com.example.ui.PREF_TASKS_LAST_REAL_LIST_ID
import com.example.ui.TODAY_VIRTUAL_LIST_ID
import com.example.ui.VIRTUAL_TASK_LIST_IDS
import com.example.ui.screens.TasksScreen
import com.example.ui.screens.TasksScreenContent
import com.example.ui.theme.CartinoTheme
import com.example.util.BackupPayload
import com.example.util.BackupSyncManager
import com.example.util.SecurityManager
import com.example.util.TaskReminderManager
import com.example.util.TaskSmartViewFilter
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class TaskSmartViewsTest {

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

    private fun task(
        id: String,
        listId: String = "l1",
        parentTaskId: String? = null,
        title: String = "کار $id",
        dueDate: String = "",
        dueTime: Int? = null,
        completedAt: Long? = null,
        sortOrder: Int = 0
    ) = TaskItem(
        id = id,
        listId = listId,
        parentTaskId = parentTaskId,
        title = title,
        dueDateJalali = dueDate,
        dueTimeMinutes = dueTime,
        completedAt = completedAt,
        sortOrder = sortOrder
    )

    @Test
    fun filter_respectsTodayTomorrowDay7Day8BoundariesAcrossMonthAndYearRollover() {
        val today = "1405/06/30"
        val tYesterday = task("past", dueDate = "1405/06/29")
        val tToday = task("today", dueDate = "1405/06/30")
        val tTomorrow = task("tomorrow", dueDate = "1405/06/31")
        val tDay7 = task("day7", dueDate = "1405/07/06") // 06/30 + 7 days = 07/06 (Shahrivar has 31 days)
        val tDay8 = task("day8", dueDate = "1405/07/07")

        assertTrue(TaskSmartViewFilter.isToday(tToday, today))
        assertFalse(TaskSmartViewFilter.isToday(tYesterday, today))
        assertFalse(TaskSmartViewFilter.isToday(tTomorrow, today))

        assertFalse(TaskSmartViewFilter.isNext7Days(tYesterday, today))
        assertFalse(TaskSmartViewFilter.isNext7Days(tToday, today))
        assertTrue(TaskSmartViewFilter.isNext7Days(tTomorrow, today))
        assertTrue(TaskSmartViewFilter.isNext7Days(tDay7, today))
        assertFalse(TaskSmartViewFilter.isNext7Days(tDay8, today))

        // Esfand -> Farvardin year boundary (1404 is non-leap, Esfand has 29 days)
        val yearEndToday = "1404/12/28"
        val tYearNext1 = task("yn1", dueDate = "1404/12/29")
        val tYearNext7 = task("yn7", dueDate = "1405/01/06")
        val tYearNext8 = task("yn8", dueDate = "1405/01/07")
        assertTrue(TaskSmartViewFilter.isNext7Days(tYearNext1, yearEndToday))
        assertTrue(TaskSmartViewFilter.isNext7Days(tYearNext7, yearEndToday))
        assertFalse(TaskSmartViewFilter.isNext7Days(tYearNext8, yearEndToday))
        assertEquals("1404/12/29", TaskSmartViewFilter.tomorrowJalaliDate(yearEndToday))
    }

    @Test
    fun filter_overdueChecksPastDateAndPastTimeToday_andNeverIncludesCompletedOrUndated() {
        val today = "1405/09/15"
        val nowMins = 10 * 60 // 10:00

        val pastDateUntimed = task("p1", dueDate = "1405/09/14", dueTime = null)
        val todayPastTime = task("p2", dueDate = today, dueTime = 9 * 60 + 59)
        val todayExactNow = task("p3", dueDate = today, dueTime = 10 * 60)
        val todayFutureTime = task("p4", dueDate = today, dueTime = 10 * 60 + 1)
        val todayUntimed = task("p5", dueDate = today, dueTime = null)
        val futureDate = task("p6", dueDate = "1405/09/16", dueTime = 8 * 60)
        val undated = task("p7", dueDate = "", dueTime = null)
        val completedPast = task("p8", dueDate = "1405/09/10", dueTime = 8 * 60, completedAt = 5000L)
        val completedTodayPastTime = task("p9", dueDate = today, dueTime = 8 * 60, completedAt = 5000L)

        assertTrue(TaskSmartViewFilter.isOverdue(pastDateUntimed, today, nowMins))
        assertTrue(TaskSmartViewFilter.isOverdue(todayPastTime, today, nowMins))
        assertFalse(TaskSmartViewFilter.isOverdue(todayExactNow, today, nowMins))
        assertFalse(TaskSmartViewFilter.isOverdue(todayFutureTime, today, nowMins))
        assertFalse(TaskSmartViewFilter.isOverdue(todayUntimed, today, nowMins))
        assertFalse(TaskSmartViewFilter.isOverdue(futureDate, today, nowMins))

        // Undated excluded from all 3 smart views
        assertFalse(TaskSmartViewFilter.isToday(undated, today))
        assertFalse(TaskSmartViewFilter.isNext7Days(undated, today))
        assertFalse(TaskSmartViewFilter.isOverdue(undated, today, nowMins))

        // Completed never overdue, but completed with today's date still matches Today for completed section
        assertFalse(TaskSmartViewFilter.isOverdue(completedPast, today, nowMins))
        assertFalse(TaskSmartViewFilter.isOverdue(completedTodayPastTime, today, nowMins))
        assertTrue(TaskSmartViewFilter.isToday(completedTodayPastTime, today))
    }

    @Test
    fun viewModel_virtualSmartIdsNeverInsertedInDbOrBackup_andPreserveLastRealList() {
        val personal = TaskList(id = "l-personal", name = "شخصی", sortOrder = 0)
        val work = TaskList(id = "l-work", name = "اداری", sortOrder = 1)
        runBlocking {
            taskDao.insertTaskList(personal)
            taskDao.insertTaskList(work)
            taskDao.insertTask(task(id = "t1", listId = work.id, title = "وظیفه اداری", dueDate = "1405/09/15"))
        }

        val vm1 = createManagedViewModel()
        vm1.setActiveTaskList(work.id)
        waitUntilCondition {
            vm1.activeTaskListId.value == work.id &&
                vm1.lastRealTaskListId.value == work.id &&
                prefs().getString(PREF_TASKS_LAST_REAL_LIST_ID, null) == work.id
        }

        val smartIds = listOf(
            TODAY_VIRTUAL_LIST_ID,
            NEXT_7_DAYS_VIRTUAL_LIST_ID,
            OVERDUE_VIRTUAL_LIST_ID
        )
        smartIds.forEach { virtualId ->
            vm1.setActiveTaskList(virtualId)
            waitUntilCondition {
                vm1.activeTaskListId.value == virtualId &&
                    prefs().getString(PREF_TASKS_ACTIVE_LIST_ID, null) == virtualId
            }
            assertEquals(work.id, vm1.lastRealTaskListId.value)
            assertEquals(work.id, prefs().getString(PREF_TASKS_LAST_REAL_LIST_ID, null))

            runBlocking {
                assertNull(taskDao.getTaskListById(virtualId))
                assertFalse(vm1.deleteTaskListCascadeInternal(virtualId))

                val failedListInsert = runCatching {
                    vm1.addOrUpdateTaskListInternal(TaskList(id = virtualId, name = "مجازی"))
                }
                assertTrue(failedListInsert.isFailure)

                val failedTaskInsert = runCatching {
                    vm1.addOrUpdateTaskInternal(task(id = "bad_$virtualId", listId = virtualId))
                }
                assertTrue(failedTaskInsert.isFailure)
                assertNull(taskDao.getTaskById("bad_$virtualId"))
            }
        }

        // Verify persisted smart view survives ViewModel recreation
        val vm2 = createManagedViewModel()
        runBlocking { vm2.validateInitialActiveTaskListInternal() }
        assertEquals(OVERDUE_VIRTUAL_LIST_ID, vm2.activeTaskListId.value)
        assertEquals(work.id, vm2.lastRealTaskListId.value)

        // Verify encrypted backup payload contains zero virtual list IDs
        val backupEncrypted = runBlocking {
            BackupSyncManager.createEncryptedBackupPayload(application, "SecretPass#1")
        }
        val decryptedJson = SecurityManager.decryptData(backupEncrypted, "SecretPass#1".toCharArray())
        val payload = Moshi.Builder()
            .add(KotlinJsonAdapterFactory())
            .build()
            .adapter(BackupPayload::class.java)
            .fromJson(decryptedJson)!!
        assertTrue(payload.taskLists.none { it.id in VIRTUAL_TASK_LIST_IDS })
        assertTrue(payload.tasks.none { it.listId in VIRTUAL_TASK_LIST_IDS })
        assertEquals(2, payload.taskLists.size)
        assertEquals(1, payload.tasks.size)
    }

    @Test
    fun switcher_pinsSmartViewsInOrderWithLatinCountsErrorOverdueAndNoMenus() {
        val today = "1405/09/15"
        val nowMins = 11 * 60
        val personal = TaskList(id = "l-personal", name = "شخصی", sortOrder = 0)
        val tasks = listOf(
            task("t-today-1", listId = personal.id, dueDate = today, dueTime = 14 * 60),
            task("t-today-done", listId = personal.id, dueDate = today, completedAt = 1000L),
            task("t-next-1", listId = personal.id, dueDate = "1405/09/16"),
            task("t-next-2", listId = personal.id, dueDate = "1405/09/22"),
            task("t-overdue-1", listId = personal.id, dueDate = "1405/09/10"),
            task("t-overdue-2", listId = personal.id, dueDate = today, dueTime = 9 * 60),
            task("t-overdue-3", listId = personal.id, dueDate = "1405/09/01"),
            task("t-nodate", listId = personal.id, dueDate = "")
        )
        var capturedErrorColor = Color.Unspecified

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    capturedErrorColor = androidx.compose.material3.MaterialTheme.colorScheme.error
                    TasksScreenContent(
                        taskLists = listOf(personal),
                        tasks = tasks,
                        searchQuery = "",
                        onSearchQueryChange = {},
                        activeListId = personal.id,
                        lastRealListId = personal.id,
                        todayJalali = today,
                        currentMinutesOfDay = nowMins
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag("tasks_list_switcher").performClick()
        composeTestRule.waitForIdle()

        val allRow = composeTestRule.onNodeWithTag("task_list_all_row")
        val todayRow = composeTestRule.onNodeWithTag("task_list_today_row")
        val next7Row = composeTestRule.onNodeWithTag("task_list_next7_row")
        val overdueRow = composeTestRule.onNodeWithTag("task_list_overdue_row")
        val realRow = composeTestRule.onNodeWithTag("task_list_sheet_item_${personal.id}")

        allRow.assertIsDisplayed()
        todayRow.assertIsDisplayed()
        next7Row.assertIsDisplayed()
        overdueRow.assertIsDisplayed()
        realRow.assertIsDisplayed()

        // Order check: All Tasks < Today < Next 7 Days < Overdue < Real List
        val topAll = allRow.fetchSemanticsNode().boundsInRoot.top
        val topToday = todayRow.fetchSemanticsNode().boundsInRoot.top
        val topNext7 = next7Row.fetchSemanticsNode().boundsInRoot.top
        val topOverdue = overdueRow.fetchSemanticsNode().boundsInRoot.top
        val topReal = realRow.fetchSemanticsNode().boundsInRoot.top
        assertTrue(topAll < topToday)
        assertTrue(topToday < topNext7)
        assertTrue(topNext7 < topOverdue)
        assertTrue(topOverdue < topReal)

        // Open counts: All=7, Today=2 (t-today-1 & t-overdue-2), Next7=2, Overdue=3
        allRow.assertTextContains("7", substring = true)
        todayRow.assertTextContains("2", substring = true)
        next7Row.assertTextContains("2", substring = true)
        overdueRow.assertTextContains("3", substring = true)

        // Overdue count "3" uses error color when > 0
        val overdueCountNode = composeTestRule.onNodeWithText(
            "3",
            substring = false,
            useUnmergedTree = true
        ).fetchSemanticsNode()
        val textLayoutResults = mutableListOf<TextLayoutResult>()
        overdueCountNode.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(textLayoutResults)
        assertTrue(textLayoutResults.isNotEmpty())
        assertEquals(capturedErrorColor, textLayoutResults.first().layoutInput.style.color)

        // Zero 3-dot menus for virtual rows
        composeTestRule.onNodeWithTag("task_list_menu_$ALL_TASKS_VIRTUAL_LIST_ID").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_list_menu_$TODAY_VIRTUAL_LIST_ID").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_list_menu_$NEXT_7_DAYS_VIRTUAL_LIST_ID").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_list_menu_$OVERDUE_VIRTUAL_LIST_ID").assertDoesNotExist()
    }

    @Test
    fun smartViews_sortAscendingByDateAndTime_nestSubtasks_showListChips_andHideSortDragMove() {
        val today = "1405/09/15"
        val listA = TaskList(id = "la", name = "خانه", sortOrder = 0)
        val listB = TaskList(id = "lb", name = "اداره", sortOrder = 1)
        val tasks = listOf(
            task("d2-untimed", listId = listA.id, title = "پس‌فردا بی‌ساعت", dueDate = "1405/09/17", dueTime = null),
            task("d2-10am", listId = listB.id, title = "پس‌فردا ۱۰ صبح", dueDate = "1405/09/17", dueTime = 10 * 60),
            task("d1-15pm", listId = listB.id, title = "فردا ۳ عصر", dueDate = "1405/09/16", dueTime = 15 * 60),
            task("d1-sub", listId = listB.id, parentTaskId = "d1-15pm", title = "زیرکار فردا"),
            task("d1-done", listId = listA.id, title = "فردا تکمیل‌شده", dueDate = "1405/09/16", completedAt = 2000L),
            task("today-done", listId = listA.id, title = "امروز تکمیل‌شده", dueDate = today, completedAt = 3000L),
            task("d8-out", listId = listA.id, title = "روز هشتم خارج از بازه", dueDate = "1405/09/23")
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(listA, listB),
                        tasks = tasks,
                        searchQuery = "",
                        onSearchQueryChange = {},
                        activeListId = NEXT_7_DAYS_VIRTUAL_LIST_ID,
                        lastRealListId = listA.id,
                        todayJalali = today,
                        currentMinutesOfDay = 9 * 60
                    )
                }
            }
        }

        // Sort menu hidden in smart view
        composeTestRule.onNodeWithTag("tasks_sort_menu").assertDoesNotExist()

        // Active Next-7 tasks + nested subtask + list chips shown; out-of-range task hidden
        composeTestRule.onNodeWithTag("task_row_d1-15pm").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_subtask_row_d1-sub").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_row_d2-10am").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_row_d2-untimed").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_row_d8-out").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_list_chip_d2-10am", useUnmergedTree = true).assertExists()

        // Order: d1-15pm < d2-10am < d2-untimed (untimed after timed on same day)
        val top1 = composeTestRule.onNodeWithTag("task_row_d1-15pm").fetchSemanticsNode().boundsInRoot.top
        val top2 = composeTestRule.onNodeWithTag("task_row_d2-10am").fetchSemanticsNode().boundsInRoot.top
        val top3 = composeTestRule.onNodeWithTag("task_row_d2-untimed").fetchSemanticsNode().boundsInRoot.top
        assertTrue(top1 < top2)
        assertTrue(top2 < top3)

        // Completed section only includes Next-7 completed (1: d1-done), not Today's completed (today-done)
        composeTestRule.onNodeWithTag("tasks_main_list")
            .performScrollToNode(hasTestTag("tasks_completed_header"))
        composeTestRule.onNodeWithTag("tasks_completed_header").assertIsDisplayed()
        composeTestRule.onNodeWithText("انجام‌شده‌ها (1)").assertIsDisplayed()

        // Drag handles and Move Up / Move Down menu items hidden
        composeTestRule.onNodeWithTag("tasks_main_list")
            .performScrollToNode(hasTestTag("task_row_d1-15pm"))
        composeTestRule.onNodeWithTag("task_drag_handle_d1-15pm").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_drag_handle_d1-sub").assertDoesNotExist()

        composeTestRule.onNodeWithTag("task_menu_d1-15pm").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_move_up_d1-15pm").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_move_down_d1-15pm").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_snooze_d1-15pm").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_move_to_list_d1-15pm").assertIsDisplayed()
    }

    @Test
    fun overdueView_hidesCompletedSectionCompletelyAndRemovesTaskWhenCompleted() {
        val today = "1405/09/15"
        val personal = TaskList(id = "l1", name = "شخصی", sortOrder = 0)
        var tasksState by mutableStateOf(
            listOf(
                task("ov1", listId = personal.id, title = "کار عقب‌افتاده", dueDate = "1405/09/12"),
                task("done-past", listId = personal.id, title = "تکمیل گذشته", dueDate = "1405/09/10", completedAt = 1000L)
            )
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(personal),
                        tasks = tasksState,
                        searchQuery = "",
                        onSearchQueryChange = {},
                        activeListId = OVERDUE_VIRTUAL_LIST_ID,
                        lastRealListId = personal.id,
                        todayJalali = today,
                        currentMinutesOfDay = 10 * 60,
                        onToggleComplete = { target ->
                            tasksState = tasksState.map {
                                if (it.id == target.id) it.copy(completedAt = 5000L) else it
                            }
                        }
                    )
                }
            }
        }

        // Completed section hidden in Overdue even though done-past has past date
        composeTestRule.onNodeWithTag("tasks_completed_header").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_row_ov1").assertIsDisplayed()

        // Complete ov1 -> disappears cleanly and Overdue empty state shows (still no completed section)
        composeTestRule.onNodeWithTag("task_checkbox_ov1").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_row_ov1").assertDoesNotExist()
        composeTestRule.onNodeWithTag("tasks_completed_header").assertDoesNotExist()
        composeTestRule.onNodeWithTag("tasks_empty_state").assertIsDisplayed()
        composeTestRule.onNodeWithText("وظیفه عقب‌افتاده‌ای نداری").assertIsDisplayed()
    }

    @Test
    fun fabInSmartViews_prefillsExpectedDate_keepsTimeEmpty_usesLastRealList_showsSnackbar_andStaysInView() {
        val personal = TaskList(id = "l-personal", name = "شخصی", sortOrder = 0)
        val work = TaskList(id = "l-work", name = "اداری", sortOrder = 1)
        runBlocking {
            taskDao.insertTaskList(personal)
            taskDao.insertTaskList(work)
            prefs().edit()
                .putString(PREF_TASKS_ACTIVE_LIST_ID, NEXT_7_DAYS_VIRTUAL_LIST_ID)
                .putString(PREF_TASKS_LAST_REAL_LIST_ID, work.id)
                .commit()
        }

        val todayExpected = com.example.util.JalaliCalendarHelper.getCurrentJalaliDate().toString()
        val tomorrowExpected = TaskSmartViewFilter.tomorrowJalaliDate(todayExpected)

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

        // 1. Next 7 Days -> FAB prefills tomorrow, empty time, last real list ("اداری")
        composeTestRule.onNodeWithTag("tasks_fab_add").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_sheet_date_button").assertTextContains(tomorrowExpected, substring = true)
        composeTestRule.onNodeWithTag("task_sheet_time_button").assertTextContains("انتخاب ساعت", substring = true)
        composeTestRule.onNodeWithTag("task_sheet_list_selector").assertTextContains("اداری", substring = true)

        composeTestRule.onNodeWithTag("task_sheet_title_field").performScrollTo().performTextInput("برنامه فردا")
        composeTestRule.onNodeWithTag("task_sheet_save").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("در لیست «اداری» ذخیره شد").assertIsDisplayed()
        assertEquals(NEXT_7_DAYS_VIRTUAL_LIST_ID, vm.activeTaskListId.value)
        waitUntilCondition {
            runBlocking {
                taskDao.getTasksListByListId(work.id).any {
                    it.title == "برنامه فردا" && it.dueDateJalali == tomorrowExpected && it.dueTimeMinutes == null
                }
            }
        }

        // 2. Switch to Today -> FAB prefills today
        composeTestRule.onNodeWithTag("tasks_list_switcher").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_list_today_row").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("tasks_fab_add").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_sheet_date_button").assertTextContains(todayExpected, substring = true)
        composeTestRule.onNodeWithTag("task_sheet_time_button").assertTextContains("انتخاب ساعت", substring = true)
        composeTestRule.onNodeWithTag("task_sheet_cancel").performClick()
        composeTestRule.waitForIdle()

        // 3. Switch to Overdue -> FAB prefills today
        composeTestRule.onNodeWithTag("tasks_list_switcher").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_list_overdue_row").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("tasks_fab_add").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_sheet_date_button").assertTextContains(todayExpected, substring = true)
        composeTestRule.onNodeWithTag("task_sheet_cancel").performClick()
        composeTestRule.waitForIdle()
    }

    @Test
    fun smartViews_renderDedicatedEmptyStates_andGlobalSearchRemainsCrossList() {
        val personal = TaskList(id = "l1", name = "شخصی", sortOrder = 0)
        val undatedTask = task("t-search", listId = personal.id, title = "خرید بلیت قطار", dueDate = "")
        var activeId by mutableStateOf<String?>(TODAY_VIRTUAL_LIST_ID)
        var query by mutableStateOf("")

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(personal),
                        tasks = listOf(undatedTask),
                        searchQuery = query,
                        onSearchQueryChange = { query = it },
                        activeListId = activeId,
                        lastRealListId = personal.id,
                        todayJalali = "1405/09/15",
                        currentMinutesOfDay = 10 * 60
                    )
                }
            }
        }

        // Today empty state
        composeTestRule.onNodeWithTag("tasks_empty_state").assertIsDisplayed()
        composeTestRule.onNodeWithText("امروز وظیفه‌ای نداری").assertIsDisplayed()

        // Next 7 Days empty state
        activeId = NEXT_7_DAYS_VIRTUAL_LIST_ID
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("tasks_empty_state").assertIsDisplayed()
        composeTestRule.onNodeWithText("در ۷ روز آینده وظیفه‌ای نیست").assertIsDisplayed()

        // Overdue empty state
        activeId = OVERDUE_VIRTUAL_LIST_ID
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("tasks_empty_state").assertIsDisplayed()
        composeTestRule.onNodeWithText("وظیفه عقب‌افتاده‌ای نداری").assertIsDisplayed()

        // Global search still finds undated task while active view is Overdue
        query = "قطار"
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("tasks_search_results_list").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_row_t-search").assertIsDisplayed()
    }

    @Test
    fun todayView_filtersCompletedSectionByToday_andRowOpensReadOnlyViewSheetWithListChip() {
        val today = "1405/09/15"
        val personal = TaskList(id = "l1", name = "شخصی", sortOrder = 0)
        val tasks = listOf(
            task("t-open", listId = personal.id, title = "کار باز امروز", dueDate = today, dueTime = 16 * 60),
            task("t-done-today", listId = personal.id, title = "تکمیل امروز", dueDate = today, completedAt = 4000L),
            task("t-done-other", listId = personal.id, title = "تکمیل دیروز", dueDate = "1405/09/14", completedAt = 5000L)
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(personal),
                        tasks = tasks,
                        searchQuery = "",
                        onSearchQueryChange = {},
                        activeListId = TODAY_VIRTUAL_LIST_ID,
                        lastRealListId = personal.id,
                        todayJalali = today,
                        currentMinutesOfDay = 10 * 60
                    )
                }
            }
        }

        // Completed header counts only today's completed task (1), excluding yesterday's completed task
        composeTestRule.onNodeWithTag("tasks_completed_header").assertIsDisplayed()
        composeTestRule.onNodeWithText("انجام‌شده‌ها (1)").assertIsDisplayed()

        // Clicking row body opens read-only TaskViewSheet with the real list chip, not AddEditTaskDialog
        composeTestRule.onNodeWithTag("task_row_t-open").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_view_sheet").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_view_list_chip", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_sheet_title_field").assertDoesNotExist()

        // Clicking Edit opens AddEditTaskDialog
        composeTestRule.onNodeWithTag("task_view_edit_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_sheet_title_field").assertIsDisplayed()
    }

    @Test
    fun smartViews_indentCandidatesStayWithinTaskList_andSnoozingRemovesTaskFromOverdue() {
        val today = "1405/09/15"
        val listA = TaskList(id = "la", name = "خانه", sortOrder = 0)
        val listB = TaskList(id = "lb", name = "کار", sortOrder = 1)
        var tasksState by mutableStateOf(
            listOf(
                task("ov-a1", listId = listA.id, title = "عقب‌افتاده خانه ۱", dueDate = "1405/09/10"),
                task("ov-a2", listId = listA.id, title = "عقب‌افتاده خانه ۲", dueDate = "1405/09/11"),
                task("ov-b1", listId = listB.id, title = "عقب‌افتاده کار ۱", dueDate = "1405/09/12")
            )
        )
        var snoozeTarget by mutableStateOf<TaskItem?>(null)

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreenContent(
                        taskLists = listOf(listA, listB),
                        tasks = tasksState,
                        searchQuery = "",
                        onSearchQueryChange = {},
                        activeListId = OVERDUE_VIRTUAL_LIST_ID,
                        lastRealListId = listA.id,
                        todayJalali = today,
                        currentMinutesOfDay = 10 * 60,
                        snoozeTargetTask = snoozeTarget,
                        onSnoozeTargetTaskChange = { snoozeTarget = it },
                        onSnoozeTo = { target, newDate, newTime ->
                            snoozeTarget = null
                            tasksState = tasksState.map {
                                if (it.id == target.id) {
                                    it.copy(dueDateJalali = newDate, dueTimeMinutes = newTime)
                                } else it
                            }
                        }
                    )
                }
            }
        }

        // Indent on ov-a1 should only show same-list candidate ov-a2, never cross-list ov-b1
        composeTestRule.onNodeWithTag("task_menu_ov-a1").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_indent_ov-a1").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("parent_picker_item_ov-a2").assertIsDisplayed()
        composeTestRule.onNodeWithTag("parent_picker_item_ov-b1").assertDoesNotExist()
        composeTestRule.onNodeWithText("انصراف").performClick()
        composeTestRule.waitForIdle()

        // Snoozing ov-a1 to tomorrow moves it out of Overdue cleanly
        composeTestRule.onNodeWithTag("task_menu_ov-a1").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_snooze_ov-a1").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_snooze_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_snooze_tomorrow").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("task_row_ov-a1").assertDoesNotExist()
        composeTestRule.onNodeWithTag("task_row_ov-a2").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_row_ov-b1").assertIsDisplayed()
    }
}
