package com.example

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.data.local.CartinoDatabase
import com.example.data.local.TaskDao
import com.example.data.model.TaskItem
import com.example.data.model.TaskList
import com.example.ui.CartinoViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TaskDataTest {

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
    fun seeding_isIdempotentAndRaceSafe() = runBlocking {
        val results = (1..8).map {
            async { viewModel.ensureDefaultTaskListInternal() }
        }.awaitAll()

        val lists = taskDao.getAllTaskListsList()
        assertEquals(1, lists.size)
        assertEquals(TaskList.DEFAULT_NAME, lists.first().name)
        assertTrue(results.all { it.id == lists.first().id })
    }

    @Test
    fun taskList_crud_addRenameAndOrdering() = runBlocking {
        val defaultList = viewModel.ensureDefaultTaskListInternal()
        val workList = viewModel.addOrUpdateTaskListInternal(TaskList(name = "  کارهای اداری  "))
        val shoppingList = viewModel.addOrUpdateTaskListInternal(TaskList(name = "خرید"))

        assertEquals("کارهای اداری", workList.name)
        assertEquals(1, workList.sortOrder)
        assertEquals(2, shoppingList.sortOrder)

        val renamed = viewModel.addOrUpdateTaskListInternal(workList.copy(name = "پروژه جدید"))
        assertEquals("پروژه جدید", renamed.name)
        assertEquals(workList.id, renamed.id)

        val all = taskDao.getAllTaskListsList()
        assertEquals(listOf(defaultList.id, workList.id, shoppingList.id), all.map { it.id })
    }

    @Test
    fun taskList_deleteCascade_removesTasksAndSubtasks_withoutAffectingOtherLists() = runBlocking {
        val list1 = viewModel.ensureDefaultTaskListInternal()
        val list2 = viewModel.addOrUpdateTaskListInternal(TaskList(name = "سفر"))

        val t1 = viewModel.addOrUpdateTaskInternal(TaskItem(listId = list1.id, title = "بستن چمدان"))
        viewModel.addOrUpdateTaskInternal(TaskItem(listId = list1.id, parentTaskId = t1.id, title = "پاسپورت"))
        val t2 = viewModel.addOrUpdateTaskInternal(TaskItem(listId = list2.id, title = "رزرو هتل"))

        assertTrue(viewModel.deleteTaskListCascadeInternal(list1.id))

        val remainingLists = taskDao.getAllTaskListsList()
        assertEquals(1, remainingLists.size)
        assertEquals(list2.id, remainingLists.first().id)

        val remainingTasks = taskDao.getAllTasksList()
        assertEquals(1, remainingTasks.size)
        assertEquals(t2.id, remainingTasks.first().id)
    }

    @Test
    fun taskList_deleteLastList_recreatesDefaultList() = runBlocking {
        val onlyList = viewModel.ensureDefaultTaskListInternal()
        viewModel.addOrUpdateTaskInternal(TaskItem(listId = onlyList.id, title = "کار موقت"))

        assertTrue(viewModel.deleteTaskListCascadeInternal(onlyList.id))

        val lists = taskDao.getAllTaskListsList()
        assertEquals(1, lists.size)
        assertEquals(TaskList.DEFAULT_NAME, lists.first().name)
        assertTrue(lists.first().id != onlyList.id)
        assertTrue(taskDao.getAllTasksList().isEmpty())
    }

    @Test
    fun task_rejectsBlankTitle_andUpdatesTimestampOnMutation() = runBlocking {
        val list = viewModel.ensureDefaultTaskListInternal()

        var blankRejected = false
        try {
            viewModel.addOrUpdateTaskInternal(TaskItem(listId = list.id, title = "   "))
        } catch (e: IllegalArgumentException) {
            blankRejected = true
        }
        assertTrue(blankRejected)

        val created = viewModel.addOrUpdateTaskInternal(
            TaskItem(listId = list.id, title = "  تماس با بانک  ", createdAt = 1000L, updatedAt = 1000L)
        )
        assertEquals("تماس با بانک", created.title)
        assertEquals(1000L, created.createdAt)
        assertTrue(created.updatedAt >= 1000L)

        Thread.sleep(5)
        val edited = viewModel.addOrUpdateTaskInternal(created.copy(title = "تماس با شعبه مرکزی"))
        assertEquals(created.createdAt, edited.createdAt)
        assertTrue(edited.updatedAt > created.updatedAt)
    }

    @Test
    fun subtask_rejectsSecondLevelNesting_inBothDirections() = runBlocking {
        val list = viewModel.ensureDefaultTaskListInternal()
        val otherList = viewModel.addOrUpdateTaskListInternal(TaskList(name = "لیست دوم"))

        val parent = viewModel.addOrUpdateTaskInternal(TaskItem(listId = list.id, title = "والد"))
        val child = viewModel.addOrUpdateTaskInternal(
            TaskItem(listId = list.id, parentTaskId = parent.id, title = "زیرکار اول")
        )
        val anotherTop = viewModel.addOrUpdateTaskInternal(TaskItem(listId = list.id, title = "وظیفه مستقل"))

        // Direction 1: Cannot add a subtask under an existing subtask
        var nestedUnderSubtaskRejected = false
        try {
            viewModel.addOrUpdateTaskInternal(
                TaskItem(listId = list.id, parentTaskId = child.id, title = "زیرکار سطح دو")
            )
        } catch (e: IllegalArgumentException) {
            nestedUnderSubtaskRejected = true
        }
        assertTrue(nestedUnderSubtaskRejected)

        // Direction 2: Cannot indent a task that already has subtasks
        var indentParentRejected = false
        try {
            viewModel.setTaskParentInternal(parent.id, anotherTop.id)
        } catch (e: IllegalArgumentException) {
            indentParentRejected = true
        }
        assertTrue(indentParentRejected)

        // Direction 3: Cannot attach subtask to a parent in a different list
        var crossListParentRejected = false
        try {
            viewModel.addOrUpdateTaskInternal(
                TaskItem(listId = otherList.id, parentTaskId = parent.id, title = "زیرکار اشتباه")
            )
        } catch (e: IllegalArgumentException) {
            crossListParentRejected = true
        }
        assertTrue(crossListParentRejected)
    }

    @Test
    fun subtask_neutralizesDisallowedFieldsOnSaveAndIndent() = runBlocking {
        val list = viewModel.ensureDefaultTaskListInternal()
        val parent = viewModel.addOrUpdateTaskInternal(TaskItem(listId = list.id, title = "کار اصلی"))

        val savedSub = viewModel.addOrUpdateTaskInternal(
            TaskItem(
                listId = list.id,
                parentTaskId = parent.id,
                title = "زیرکار تمیز",
                details = "جزئیات غیرمجاز",
                dueDateJalali = "1405/04/10",
                dueTimeMinutes = 600,
                recurrenceType = TaskItem.RECURRENCE_WEEKLY,
                recurrenceInterval = 2
            )
        )
        assertEquals("", savedSub.details)
        assertEquals("", savedSub.dueDateJalali)
        assertNull(savedSub.dueTimeMinutes)
        assertEquals(TaskItem.RECURRENCE_NONE, savedSub.recurrenceType)
        assertEquals(1, savedSub.recurrenceInterval)

        // Indenting an existing top-level task must also clear disallowed fields
        val richTop = viewModel.addOrUpdateTaskInternal(
            TaskItem(
                listId = list.id,
                title = "تبدیل‌شونده",
                details = "توضیح",
                dueDateJalali = "1405/05/01",
                dueTimeMinutes = 800,
                recurrenceType = TaskItem.RECURRENCE_DAILY,
                recurrenceInterval = 3
            )
        )
        val indented = viewModel.setTaskParentInternal(richTop.id, parent.id)
        assertEquals(parent.id, indented.parentTaskId)
        assertEquals("", indented.details)
        assertEquals("", indented.dueDateJalali)
        assertNull(indented.dueTimeMinutes)
        assertEquals(TaskItem.RECURRENCE_NONE, indented.recurrenceType)
        assertEquals(1, indented.recurrenceInterval)
    }

    @Test
    fun toggleTaskCompletion_togglesCompletedAt_withoutTouchingSubtasksOrRecurrence() = runBlocking {
        val list = viewModel.ensureDefaultTaskListInternal()
        val parent = viewModel.addOrUpdateTaskInternal(
            TaskItem(
                listId = list.id,
                title = "تمدید بیمه",
                dueDateJalali = "1405/06/01",
                recurrenceType = TaskItem.RECURRENCE_YEARLY
            )
        )
        val sub = viewModel.addOrUpdateTaskInternal(
            TaskItem(listId = list.id, parentTaskId = parent.id, title = "استعلام قیمت")
        )

        val completed = viewModel.toggleTaskCompletionInternal(parent.id)
        assertNotNull(completed?.completedAt)
        assertNull(taskDao.getTaskById(sub.id)?.completedAt)
        assertEquals(4, taskDao.getAllTasksList().size) // Stage 5 creates next recurring occurrence + copied subtask

        val undone = viewModel.toggleTaskCompletionInternal(parent.id)
        assertNull(undone?.completedAt)
    }

    @Test
    fun moveTaskToList_movesSubtasks_promotesToTopLevel_andAppendsSortOrder() = runBlocking {
        val list1 = viewModel.ensureDefaultTaskListInternal()
        val list2 = viewModel.addOrUpdateTaskListInternal(TaskList(name = "کارهای منزل"))

        val existingInList2 = viewModel.addOrUpdateTaskInternal(TaskItem(listId = list2.id, title = "خرید نان"))
        val parent1 = viewModel.addOrUpdateTaskInternal(TaskItem(listId = list1.id, title = "بازسازی"))
        val sub1 = viewModel.addOrUpdateTaskInternal(
            TaskItem(listId = list1.id, parentTaskId = parent1.id, title = "رنگ‌آمیزی")
        )
        val otherInList1 = viewModel.addOrUpdateTaskInternal(TaskItem(listId = list1.id, title = "مرتب‌سازی"))

        // Move parent1 + its subtask sub1 to list2
        val movedParent = viewModel.moveTaskToListInternal(parent1.id, list2.id)
        assertEquals(list2.id, movedParent.listId)
        assertNull(movedParent.parentTaskId)
        assertEquals(1, movedParent.sortOrder)
        assertEquals(0, taskDao.getTaskById(existingInList2.id)?.sortOrder)

        val movedSub = taskDao.getTaskById(sub1.id)
        assertEquals(list2.id, movedSub?.listId)
        assertEquals(parent1.id, movedSub?.parentTaskId)

        // Source list remaining task renumbered to 0
        assertEquals(0, taskDao.getTaskById(otherInList1.id)?.sortOrder)

        // Move a subtask itself to list1 -> becomes top-level in target list
        val promoted = viewModel.moveTaskToListInternal(sub1.id, list1.id)
        assertEquals(list1.id, promoted.listId)
        assertNull(promoted.parentTaskId)
        assertEquals(1, promoted.sortOrder)
    }

    @Test
    fun deleteTaskWithSubtasks_removesChildrenAndRenumbersRemaining() = runBlocking {
        val list = viewModel.ensureDefaultTaskListInternal()
        val t1 = viewModel.addOrUpdateTaskInternal(TaskItem(listId = list.id, title = "اول"))
        viewModel.addOrUpdateTaskInternal(TaskItem(listId = list.id, parentTaskId = t1.id, title = "زیرکار ۱"))
        val t2 = viewModel.addOrUpdateTaskInternal(TaskItem(listId = list.id, title = "دوم"))

        assertTrue(viewModel.deleteTaskWithSubtasksInternal(t1.id))

        val remaining = taskDao.getAllTasksList()
        assertEquals(1, remaining.size)
        assertEquals(t2.id, remaining.first().id)
        assertEquals(0, remaining.first().sortOrder)
    }

    @Test
    fun reorderTasks_renumbersContiguouslyWithinScopeOnly() = runBlocking {
        val list = viewModel.ensureDefaultTaskListInternal()
        val t0 = viewModel.addOrUpdateTaskInternal(TaskItem(listId = list.id, title = "A"))
        val t1 = viewModel.addOrUpdateTaskInternal(TaskItem(listId = list.id, title = "B"))
        val t2 = viewModel.addOrUpdateTaskInternal(TaskItem(listId = list.id, title = "C"))
        val sub0 = viewModel.addOrUpdateTaskInternal(TaskItem(listId = list.id, parentTaskId = t0.id, title = "Sub1"))
        val sub1 = viewModel.addOrUpdateTaskInternal(TaskItem(listId = list.id, parentTaskId = t0.id, title = "Sub2"))

        viewModel.reorderTasksInternal(list.id, null, listOf(t2.id, t0.id, t1.id))

        val topOrdered = taskDao.getTasksInScope(list.id, null)
        assertEquals(listOf(t2.id, t0.id, t1.id), topOrdered.map { it.id })
        assertEquals(listOf(0, 1, 2), topOrdered.map { it.sortOrder })

        // Subtask order untouched
        val subs = taskDao.getTasksInScope(list.id, t0.id)
        assertEquals(listOf(sub0.id, sub1.id), subs.map { it.id })
        assertEquals(listOf(0, 1), subs.map { it.sortOrder })
    }

    @Test
    fun orphanTask_isMappedToDefaultListInViewModelFlow_withoutDeletion() = runBlocking {
        val defaultList = viewModel.ensureDefaultTaskListInternal()
        val orphan = TaskItem(
            id = "orphan-1",
            listId = "non-existent-list",
            title = "وظیفه سرگردان"
        )
        taskDao.insertTask(orphan)

        val observed = java.util.concurrent.atomic.AtomicReference<List<TaskItem>>(emptyList())
        val collectorJob = launch(Dispatchers.Default) {
            viewModel.allTasks.collect { observed.set(it) }
        }
        try {
            val deadline = System.currentTimeMillis() + 5_000L
            while (observed.get().none { it.id == "orphan-1" } && System.currentTimeMillis() < deadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val mapped = observed.get().firstOrNull { it.id == "orphan-1" }
            assertNotNull("Expected orphan task to appear in ViewModel allTasks flow", mapped)
            assertEquals(defaultList.id, mapped?.listId)
            assertFalse(taskDao.getTaskById("orphan-1") == null)
        } finally {
            collectorJob.cancel()
        }
    }

    @Test
    fun jalaliDateAndTimeValidation_acceptsValidAndRejectsInvalidValues() = runBlocking {
        val list = viewModel.ensureDefaultTaskListInternal()

        // Valid Persian-digit date + leap Esfand 30 in 1403 + edge minutes 0 and 1439
        val valid1 = viewModel.addOrUpdateTaskInternal(
            TaskItem(
                listId = list.id,
                title = "تاریخ فارسی",
                dueDateJalali = "۱۴۰۵/۲/۹",
                dueTimeMinutes = 0
            )
        )
        assertEquals("1405/02/09", valid1.dueDateJalali)
        assertEquals(0, valid1.dueTimeMinutes)

        val validLeap = viewModel.addOrUpdateTaskInternal(
            TaskItem(
                listId = list.id,
                title = "کبیسه",
                dueDateJalali = "1403/12/30",
                dueTimeMinutes = 1439
            )
        )
        assertEquals("1403/12/30", validLeap.dueDateJalali)
        assertEquals(1439, validLeap.dueTimeMinutes)

        val invalidDates = listOf("1404/12/30", "1404/13/01", "1404/07/31", "1404-01-01", "abc")
        for (badDate in invalidDates) {
            var rejected = false
            try {
                viewModel.addOrUpdateTaskInternal(
                    TaskItem(listId = list.id, title = "نامعتبر", dueDateJalali = badDate)
                )
            } catch (e: IllegalArgumentException) {
                rejected = true
            }
            assertTrue("Expected invalid date to be rejected: $badDate", rejected)
        }

        for (badTime in listOf(-1, 1440, 2000)) {
            var rejected = false
            try {
                viewModel.addOrUpdateTaskInternal(
                    TaskItem(listId = list.id, title = "ساعت نامعتبر", dueTimeMinutes = badTime)
                )
            } catch (e: IllegalArgumentException) {
                rejected = true
            }
            assertTrue("Expected invalid time to be rejected: $badTime", rejected)
        }
    }
}
