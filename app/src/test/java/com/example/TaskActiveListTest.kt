package com.example

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.data.local.CartinoDatabase
import com.example.data.local.TaskDao
import com.example.data.model.TaskItem
import com.example.data.model.TaskList
import com.example.ui.CartinoViewModel
import com.example.ui.PREF_TASKS_ACTIVE_LIST_ID
import com.example.ui.screens.TasksScreen
import com.example.ui.theme.CartinoTheme
import com.example.util.TaskReminderManager
import kotlinx.coroutines.runBlocking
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
class TaskActiveListTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var application: Application
    private lateinit var db: CartinoDatabase
    private lateinit var taskDao: TaskDao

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
    fun initialActiveTaskListId_loadsValidIdFromPrefs() = runBlocking {
        val defaultList = TaskList(id = "list-default", name = TaskList.DEFAULT_NAME, sortOrder = 0)
        val workList = TaskList(id = "list-work", name = "کارهای اداری", sortOrder = 1)
        taskDao.insertTaskList(defaultList)
        taskDao.insertTaskList(workList)

        prefs().edit().putString(PREF_TASKS_ACTIVE_LIST_ID, workList.id).commit()

        val vm = CartinoViewModel(application)
        assertEquals(workList.id, vm.activeTaskListId.value)

        vm.validateInitialActiveTaskListInternal()
        assertEquals(workList.id, vm.activeTaskListId.value)
        assertEquals(workList.id, prefs().getString(PREF_TASKS_ACTIVE_LIST_ID, null))
    }

    @Test
    fun initialActiveTaskListId_resetsInvalidOrDeletedIdToNull() = runBlocking {
        val defaultList = TaskList(id = "list-default", name = TaskList.DEFAULT_NAME, sortOrder = 0)
        taskDao.insertTaskList(defaultList)

        prefs().edit().putString(PREF_TASKS_ACTIVE_LIST_ID, "deleted-list-id").commit()

        val vm = CartinoViewModel(application)
        vm.validateInitialActiveTaskListInternal()

        waitUntilCondition {
            vm.activeTaskListId.value == null && !prefs().contains(PREF_TASKS_ACTIVE_LIST_ID)
        }
        assertNull(vm.activeTaskListId.value)
        assertFalse(prefs().contains(PREF_TASKS_ACTIVE_LIST_ID))
    }

    @Test
    fun setActiveTaskList_withValidIdUpdatesStateAndPrefs() = runBlocking {
        val defaultList = TaskList(id = "list-default", name = TaskList.DEFAULT_NAME, sortOrder = 0)
        val workList = TaskList(id = "list-work", name = "کار", sortOrder = 1)
        taskDao.insertTaskList(defaultList)
        taskDao.insertTaskList(workList)

        val vm = CartinoViewModel(application)
        assertNull(vm.activeTaskListId.value)

        vm.setActiveTaskList(workList.id)
        waitUntilCondition {
            vm.activeTaskListId.value == workList.id &&
                prefs().getString(PREF_TASKS_ACTIVE_LIST_ID, null) == workList.id
        }

        val recreatedVm = CartinoViewModel(application)
        assertEquals(workList.id, recreatedVm.activeTaskListId.value)
    }

    @Test
    fun setActiveTaskList_withInvalidOrBlankIdResetsStateAndPrefsToNull() = runBlocking {
        val defaultList = TaskList(id = "list-default", name = TaskList.DEFAULT_NAME, sortOrder = 0)
        val workList = TaskList(id = "list-work", name = "کار", sortOrder = 1)
        taskDao.insertTaskList(defaultList)
        taskDao.insertTaskList(workList)

        val vm = CartinoViewModel(application)
        vm.setActiveTaskList(workList.id)
        waitUntilCondition { vm.activeTaskListId.value == workList.id }

        vm.setActiveTaskList("non-existent-list")
        waitUntilCondition {
            vm.activeTaskListId.value == null && !prefs().contains(PREF_TASKS_ACTIVE_LIST_ID)
        }

        vm.setActiveTaskList(workList.id)
        waitUntilCondition { vm.activeTaskListId.value == workList.id }

        vm.setActiveTaskList("   ")
        waitUntilCondition {
            vm.activeTaskListId.value == null && !prefs().contains(PREF_TASKS_ACTIVE_LIST_ID)
        }
    }

    @Test
    fun deletingActiveTaskList_clearsActiveStateAndPref_whileDeletingOtherListPreservesIt() = runBlocking {
        val defaultList = TaskList(id = "list-default", name = TaskList.DEFAULT_NAME, sortOrder = 0)
        val workList = TaskList(id = "list-work", name = "کار", sortOrder = 1)
        val otherList = TaskList(id = "list-other", name = "متفرقه", sortOrder = 2)
        taskDao.insertTaskList(defaultList)
        taskDao.insertTaskList(workList)
        taskDao.insertTaskList(otherList)

        val vm = CartinoViewModel(application)
        vm.setActiveTaskList(workList.id)
        waitUntilCondition {
            vm.activeTaskListId.value == workList.id &&
                prefs().getString(PREF_TASKS_ACTIVE_LIST_ID, null) == workList.id
        }

        // Deleting a non-active list preserves activeTaskListId
        assertTrue(vm.deleteTaskListCascadeInternal(otherList.id))
        assertEquals(workList.id, vm.activeTaskListId.value)
        assertEquals(workList.id, prefs().getString(PREF_TASKS_ACTIVE_LIST_ID, null))

        // Deleting the active list clears activeTaskListId & pref
        assertTrue(vm.deleteTaskListCascadeInternal(workList.id))
        assertNull(vm.activeTaskListId.value)
        assertFalse(prefs().contains(PREF_TASKS_ACTIVE_LIST_ID))
    }

    @Test
    fun tasksScreen_opensOnSavedActiveList_andSwitchesPersistInUi() {
        runBlocking {
            val defaultList = TaskList(id = "list-default", name = TaskList.DEFAULT_NAME, sortOrder = 0)
            val workList = TaskList(id = "list-work", name = "پروژه", sortOrder = 1)
            taskDao.insertTaskList(defaultList)
            taskDao.insertTaskList(workList)
            taskDao.insertTask(TaskItem(id = "t-default", listId = defaultList.id, title = "وظیفه پیش‌فرض"))
            taskDao.insertTask(TaskItem(id = "t-work", listId = workList.id, title = "وظیفه پروژه"))
            prefs().edit().putString(PREF_TASKS_ACTIVE_LIST_ID, workList.id).commit()
        }

        val vm = CartinoViewModel(application)
        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreen(viewModel = vm)
                }
            }
        }

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithTag("task_row_t-work").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("task_row_t-work").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_row_t-default").assertDoesNotExist()

        // Switch via TaskListBottomSheet to default list and verify persistence
        composeTestRule.onNodeWithTag("tasks_list_switcher").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_list_sheet_item_list-default").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithTag("task_row_t-default").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("task_row_t-default").assertIsDisplayed()
        waitUntilCondition {
            vm.activeTaskListId.value == "list-default" &&
                prefs().getString(PREF_TASKS_ACTIVE_LIST_ID, null) == "list-default"
        }
    }

    @Test
    fun tasksScreen_defaultsToFirstListWhenNoPref_andCreatingThenDeletingActiveListUpdatesPref() {
        val defaultList = TaskList(id = "list-default", name = TaskList.DEFAULT_NAME, sortOrder = 0)
        val secondList = TaskList(id = "list-second", name = "دوم", sortOrder = 1)
        runBlocking {
            taskDao.insertTaskList(defaultList)
            taskDao.insertTaskList(secondList)
            taskDao.insertTask(TaskItem(id = "t-first", listId = defaultList.id, title = "کار اول"))
            taskDao.insertTask(TaskItem(id = "t-second", listId = secondList.id, title = "کار دوم"))
        }

        val vm = CartinoViewModel(application)
        assertNull(vm.activeTaskListId.value)

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    TasksScreen(viewModel = vm)
                }
            }
        }

        // Opens on first list when activeTaskListId is null
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithTag("task_row_t-first").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("task_row_t-first").assertIsDisplayed()
        composeTestRule.onNodeWithTag("task_row_t-second").assertDoesNotExist()

        // Create new list via UI -> auto-selected & saved as active
        composeTestRule.onNodeWithTag("tasks_list_switcher").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_list_create_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_list_name_input").performTextInput("خرید")
        composeTestRule.onNodeWithTag("task_list_dialog_confirm").performClick()
        composeTestRule.waitForIdle()

        waitUntilCondition {
            val id = vm.activeTaskListId.value
            !id.isNullOrBlank() &&
                id != defaultList.id &&
                id != secondList.id &&
                prefs().getString(PREF_TASKS_ACTIVE_LIST_ID, null) == id
        }
        val createdId = vm.activeTaskListId.value!!
        composeTestRule.onNodeWithTag("tasks_empty_state").assertIsDisplayed()
        composeTestRule.onNodeWithText("خرید").assertIsDisplayed()

        // Delete active newly-created list -> activeTaskListId resets to null and screen falls back to first list
        composeTestRule.onNodeWithTag("tasks_list_switcher").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_list_menu_$createdId").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("task_list_delete_$createdId").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("confirm_delete_task_list").performClick()
        composeTestRule.waitForIdle()

        waitUntilCondition {
            vm.activeTaskListId.value == null && !prefs().contains(PREF_TASKS_ACTIVE_LIST_ID)
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            composeTestRule.onAllNodesWithTag("task_row_t-first").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("task_row_t-first").assertIsDisplayed()
    }
}
