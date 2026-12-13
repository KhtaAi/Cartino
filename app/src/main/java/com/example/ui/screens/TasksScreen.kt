package com.example.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EventBusy
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material.icons.filled.Today
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.example.data.model.TaskItem
import com.example.data.model.TaskList
import com.example.ui.ALL_TASKS_VIRTUAL_LIST_ID
import com.example.ui.CartinoViewModel
import com.example.ui.NEXT_7_DAYS_VIRTUAL_LIST_ID
import com.example.ui.OVERDUE_VIRTUAL_LIST_ID
import com.example.ui.TODAY_VIRTUAL_LIST_ID
import com.example.ui.components.AddEditTaskDialog
import com.example.ui.components.MoveTaskToListDialog
import com.example.ui.components.SelectParentTaskDialog
import com.example.ui.components.TaskItemRow
import com.example.ui.components.TaskSnoozeDialog
import com.example.ui.components.TaskViewSheet
import com.example.ui.components.formatSnoozeSnackbarMessage
import com.example.ui.theme.VazirmatnFontFamily
import com.example.util.JalaliCalendarHelper
import com.example.util.TaskSmartViewFilter
import com.example.util.TaskSnoozeManager
import com.example.util.TextPreprocessor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Locale

enum class TaskSortMode(val prefValue: String, val titleFa: String) {
    MANUAL("MANUAL", "ترتیب دستی"),
    DUE_DATE("DUE_DATE", "بر اساس تاریخ");

    companion object {
        fun fromPref(value: String?): TaskSortMode =
            entries.firstOrNull { it.prefValue == value } ?: MANUAL
    }
}

private data class TaskDragSession(
    val taskId: String,
    val listId: String,
    val parentTaskId: String?,
    val initialOrderIds: List<String>,
    val workingOrderIds: List<String>,
    val dragOffsetY: Float
)

private data class OptimisticTaskOrder(
    val listId: String,
    val parentTaskId: String?,
    val baselineIds: List<String>,
    val reorderedIds: List<String>
)

internal fun normalizeTaskSearchText(text: String): String {
    if (text.isBlank()) return ""
    return TextPreprocessor.convertPersianArabicDigitsToEnglish(text)
        .replace('ي', 'ی')
        .replace('ك', 'ک')
        .replace('أ', 'ا')
        .replace('إ', 'ا')
        .replace('آ', 'ا')
        .replace('ۀ', 'ه')
        .replace('ة', 'ه')
        .replace("\u200c", "")
        .replace(" ", "")
        .replace("(", "")
        .replace(")", "")
        .replace("-", "")
        .lowercase(Locale.US)
}

internal fun sortActiveTasks(tasks: List<TaskItem>, sortMode: TaskSortMode): List<TaskItem> {
    return when (sortMode) {
        TaskSortMode.MANUAL -> tasks.sortedWith(
            compareBy<TaskItem> { it.sortOrder }.thenBy { it.createdAt }
        )
        TaskSortMode.DUE_DATE -> tasks.sortedWith(
            compareBy<TaskItem> { it.dueDateJalali.isBlank() }
                .thenBy { if (it.dueDateJalali.isBlank()) "~" else it.dueDateJalali }
                .thenBy { it.dueTimeMinutes ?: Int.MAX_VALUE }
                .thenBy { it.sortOrder }
                .thenBy { it.createdAt }
        )
    }
}

private fun applyIdOrder(items: List<TaskItem>, orderedIds: List<String>): List<TaskItem> {
    if (items.isEmpty() || orderedIds.isEmpty()) return items
    val byId = items.associateBy { it.id }
    val result = mutableListOf<TaskItem>()
    val seen = mutableSetOf<String>()
    for (id in orderedIds) {
        val item = byId[id]
        if (item != null && seen.add(id)) {
            result.add(item)
        }
    }
    for (item in items) {
        if (seen.add(item.id)) {
            result.add(item)
        }
    }
    return result
}

@Composable
fun TasksScreen(
    viewModel: CartinoViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val taskLists by viewModel.allTaskLists.collectAsState()
    val tasks by viewModel.allTasks.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val sortModePref by viewModel.tasksSortMode.collectAsState()
    val activeTaskListId by viewModel.activeTaskListId.collectAsState()
    val lastRealTaskListId by viewModel.lastRealTaskListId.collectAsState()
    val snoozeQuickOptions by viewModel.taskSnoozeQuickOptions.collectAsState()
    val pendingSnoozeTaskId by viewModel.pendingSnoozeTaskId.collectAsState()
    var snoozeTargetTask by remember { mutableStateOf<TaskItem?>(null) }
    var pendingSnackbarEvent by remember { mutableStateOf<Pair<Long, String>?>(null) }
    val coroutineScope = rememberCoroutineScope()

    LaunchedEffect(pendingSnoozeTaskId) {
        val taskId = pendingSnoozeTaskId ?: return@LaunchedEffect
        val resolved = viewModel.resolveTaskForSnooze(taskId)
        viewModel.consumePendingSnooze()
        if (resolved == null) {
            withContext(Dispatchers.Main) {
                Toast.makeText(context, "وظیفه دیگر در دسترس نیست", Toast.LENGTH_SHORT).show()
            }
        } else if (!resolved.isCompleted && !resolved.isSubtask) {
            snoozeTargetTask = resolved
        }
    }

    TasksScreenContent(
        taskLists = taskLists,
        tasks = tasks,
        searchQuery = searchQuery,
        onSearchQueryChange = { viewModel.updateSearchQuery(it) },
        sortMode = TaskSortMode.fromPref(sortModePref),
        onSortModeChange = { mode -> viewModel.setTasksSortMode(mode.prefValue) },
        activeListId = activeTaskListId,
        lastRealListId = lastRealTaskListId,
        onActiveListChange = { listId -> viewModel.setActiveTaskList(listId) },
        snoozeTargetTask = snoozeTargetTask,
        onSnoozeTargetTaskChange = { snoozeTargetTask = it },
        snoozeQuickOptions = snoozeQuickOptions,
        onSnoozeByMinutes = { task, minutes ->
            val callTimeMillis = System.currentTimeMillis()
            snoozeTargetTask = null
            viewModel.snoozeTaskByMinutes(
                taskId = task.id,
                minutes = minutes,
                onSuccess = { snoozed ->
                    if (snoozed) {
                        coroutineScope.launch {
                            val fresh = viewModel.resolveTaskForSnooze(task.id)
                            val fallback = TaskSnoozeManager.computeSnoozeTarget(callTimeMillis, minutes)
                            val targetDate = fresh?.dueDateJalali?.takeIf { it.isNotBlank() }
                                ?: fallback.dueDateJalali
                            val targetMins = fresh?.dueTimeMinutes ?: fallback.dueTimeMinutes
                            pendingSnackbarEvent = System.nanoTime() to
                                formatSnoozeSnackbarMessage(targetDate, targetMins)
                        }
                    }
                },
                onError = { err -> Toast.makeText(context, err, Toast.LENGTH_SHORT).show() }
            )
        },
        onSnoozeTo = { task, jalaliDate, timeMinutes ->
            snoozeTargetTask = null
            viewModel.snoozeTaskTo(
                taskId = task.id,
                jalaliDate = jalaliDate,
                timeMinutes = timeMinutes,
                onSuccess = { snoozed ->
                    if (snoozed) {
                        pendingSnackbarEvent = System.nanoTime() to
                            formatSnoozeSnackbarMessage(jalaliDate, timeMinutes)
                    }
                },
                onError = { err -> Toast.makeText(context, err, Toast.LENGTH_SHORT).show() }
            )
        },
        onSnoozeMarkDone = { task ->
            snoozeTargetTask = null
            viewModel.toggleTaskCompletion(
                taskId = task.id,
                onError = { err -> Toast.makeText(context, err, Toast.LENGTH_SHORT).show() },
                onNextOccurrenceCreated = { nextTask ->
                    pendingSnackbarEvent = System.nanoTime() to
                        "انجام شد؛ سررسید بعدی: \u2068${nextTask.dueDateJalali}\u2069"
                }
            )
        },
        onToggleComplete = { task ->
            viewModel.toggleTaskCompletion(
                taskId = task.id,
                onError = { err -> Toast.makeText(context, err, Toast.LENGTH_SHORT).show() },
                onNextOccurrenceCreated = { nextTask ->
                    pendingSnackbarEvent = System.nanoTime() to
                        "انجام شد؛ سررسید بعدی: \u2068${nextTask.dueDateJalali}\u2069"
                }
            )
        },
        onSaveTask = { task ->
            viewModel.addOrUpdateTask(
                task = task,
                onAutoCleaned = { cleanedCount ->
                    if (cleanedCount > 0) {
                        pendingSnackbarEvent = System.nanoTime() to
                            String.format(Locale.US, "%d نمونهٔ انجام‌شده پاک شد", cleanedCount)
                    }
                },
                onError = { err -> Toast.makeText(context, err, Toast.LENGTH_SHORT).show() }
            )
        },
        onDeleteTask = { task ->
            viewModel.deleteTaskWithSubtasks(
                task = task,
                onError = { err -> Toast.makeText(context, err, Toast.LENGTH_SHORT).show() }
            )
        },
        onRestoreTasks = { snapshot ->
            viewModel.restoreTasks(
                tasksToRestore = snapshot,
                onError = { err -> Toast.makeText(context, err, Toast.LENGTH_SHORT).show() }
            )
        },
        onSaveTaskList = { list ->
            val isNewList = taskLists.none { it.id == list.id }
            viewModel.addOrUpdateTaskList(
                taskList = list,
                onSuccess = { saved ->
                    if (isNewList) {
                        viewModel.setActiveTaskList(saved.id)
                    }
                },
                onError = { err -> Toast.makeText(context, err, Toast.LENGTH_SHORT).show() }
            )
        },
        onDeleteTaskListCascade = { list ->
            viewModel.deleteTaskListCascade(
                taskList = list,
                onError = { err -> Toast.makeText(context, err, Toast.LENGTH_SHORT).show() }
            )
        },
        onMoveTaskToList = { task, targetList ->
            viewModel.moveTaskToList(
                taskId = task.id,
                targetListId = targetList.id,
                onError = { err -> Toast.makeText(context, err, Toast.LENGTH_SHORT).show() }
            )
        },
        onSetTaskParent = { task, newParentId ->
            viewModel.setTaskParent(
                taskId = task.id,
                newParentTaskId = newParentId,
                onError = { err -> Toast.makeText(context, err, Toast.LENGTH_SHORT).show() }
            )
        },
        onReorderTasks = { listId, parentTaskId, orderedIds ->
            viewModel.reorderTasks(
                listId = listId,
                parentTaskId = parentTaskId,
                orderedTaskIds = orderedIds,
                onError = { err -> Toast.makeText(context, err, Toast.LENGTH_SHORT).show() }
            )
        },
        modifier = modifier,
        snackbarEvent = pendingSnackbarEvent,
        onSnackbarEventConsumed = { pendingSnackbarEvent = null }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TasksScreenContent(
    taskLists: List<TaskList>,
    tasks: List<TaskItem>,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    sortMode: TaskSortMode = TaskSortMode.MANUAL,
    onSortModeChange: (TaskSortMode) -> Unit = {},
    onToggleComplete: (TaskItem) -> Unit = {},
    onSaveTask: (TaskItem) -> Unit = {},
    onDeleteTask: (TaskItem) -> Unit = {},
    onRestoreTasks: (List<TaskItem>) -> Unit = {},
    onSaveTaskList: (TaskList) -> Unit = {},
    onDeleteTaskListCascade: (TaskList) -> Unit = {},
    todayJalali: String = JalaliCalendarHelper.getCurrentJalaliDate().toString(),
    currentMinutesOfDay: Int = remember {
        Calendar.getInstance().let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }
    },
    modifier: Modifier = Modifier,
    onMoveTaskToList: (TaskItem, TaskList) -> Unit = { _, _ -> },
    onSetTaskParent: (TaskItem, String?) -> Unit = { _, _ -> },
    onReorderTasks: (String, String?, List<String>) -> Unit = { _, _, _ -> },
    snackbarEvent: Pair<Long, String>? = null,
    onSnackbarEventConsumed: () -> Unit = {},
    activeListId: String? = null,
    lastRealListId: String? = null,
    onActiveListChange: (String?) -> Unit = {},
    snoozeTargetTask: TaskItem? = null,
    onSnoozeTargetTaskChange: (TaskItem?) -> Unit = {},
    snoozeQuickOptions: List<Int> = TaskSnoozeManager.DEFAULT_QUICK_OPTIONS,
    onSnoozeByMinutes: (TaskItem, Int) -> Unit = { _, _ -> },
    onSnoozeTo: (TaskItem, String, Int) -> Unit = { _, _, _ -> },
    onSnoozeMarkDone: (TaskItem) -> Unit = { onToggleComplete(it) }
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    LaunchedEffect(snackbarEvent) {
        val event = snackbarEvent ?: return@LaunchedEffect
        snackbarHostState.currentSnackbarData?.dismiss()
        snackbarHostState.showSnackbar(
            message = event.second,
            duration = SnackbarDuration.Short
        )
        onSnackbarEventConsumed()
    }

    var selectedListId by rememberSaveable { mutableStateOf(activeListId) }
    LaunchedEffect(activeListId) {
        selectedListId = activeListId
    }

    val isAllTasksView = selectedListId == ALL_TASKS_VIRTUAL_LIST_ID
    val isTodayView = selectedListId == TODAY_VIRTUAL_LIST_ID
    val isNext7DaysView = selectedListId == NEXT_7_DAYS_VIRTUAL_LIST_ID
    val isOverdueView = selectedListId == OVERDUE_VIRTUAL_LIST_ID
    val isSmartView = isTodayView || isNext7DaysView || isOverdueView
    val isVirtualView = isAllTasksView || isSmartView

    val resolvedCurrentList = remember(taskLists, selectedListId, isVirtualView) {
        if (isVirtualView) {
            null
        } else {
            taskLists.find { it.id == selectedListId }
                ?: taskLists.firstOrNull()
        }
    }

    val completedSectionScopeKey = if (isVirtualView) {
        selectedListId
    } else {
        resolvedCurrentList?.id
    }
    var isCompletedExpanded by rememberSaveable(completedSectionScopeKey) { mutableStateOf(false) }
    val mainListState = rememberLazyListState()

    LaunchedEffect(sortMode, completedSectionScopeKey) {
        mainListState.scrollToItem(0)
    }

    BackHandler(enabled = searchQuery.isNotBlank()) {
        onSearchQueryChange("")
    }

    val isSearching = searchQuery.isNotBlank()
    val isManualDragEnabled = sortMode == TaskSortMode.MANUAL && !isSearching && !isVirtualView
    val listById = remember(taskLists) { taskLists.associateBy { it.id } }
    val taskById = remember(tasks) { tasks.associateBy { it.id } }
    val listRankById = remember(taskLists) {
        taskLists
            .sortedWith(compareBy<TaskList> { it.sortOrder }.thenBy { it.createdAt })
            .mapIndexed { index, list -> list.id to index }
            .toMap()
    }

    val currentListId = resolvedCurrentList?.id
    val currentListTopLevelTasks = remember(
        tasks,
        currentListId,
        isAllTasksView,
        isTodayView,
        isNext7DaysView,
        isOverdueView,
        todayJalali,
        currentMinutesOfDay
    ) {
        val topLevel = tasks.filter { it.parentTaskId == null }
        when {
            isTodayView -> topLevel.filter { TaskSmartViewFilter.isToday(it, todayJalali) }
            isNext7DaysView -> topLevel.filter { TaskSmartViewFilter.isNext7Days(it, todayJalali) }
            isOverdueView -> topLevel.filter {
                TaskSmartViewFilter.isOverdue(it, todayJalali, currentMinutesOfDay)
            }
            isAllTasksView || currentListId == null -> topLevel
            else -> topLevel.filter { it.listId == currentListId }
        }
    }

    // Subtasks are always sorted manually by their own sortOrder even in due-date mode
    val subtasksByParentId = remember(tasks) {
        tasks.filter { it.parentTaskId != null }
            .groupBy { it.parentTaskId!! }
            .mapValues { (_, list) ->
                list.sortedWith(compareBy<TaskItem> { it.sortOrder }.thenBy { it.createdAt })
            }
    }

    val activeTasks = remember(
        currentListTopLevelTasks,
        sortMode,
        isAllTasksView,
        isSmartView,
        listRankById
    ) {
        val activeOnly = currentListTopLevelTasks.filter { !it.isCompleted }
        when {
            isSmartView -> TaskSmartViewFilter.sortSmartViewTasks(activeOnly)
            isAllTasksView && sortMode == TaskSortMode.MANUAL -> activeOnly.sortedWith(
                compareBy<TaskItem> { listRankById[it.listId] ?: Int.MAX_VALUE }
                    .thenBy { it.sortOrder }
                    .thenBy { it.createdAt }
            )
            else -> sortActiveTasks(
                tasks = activeOnly,
                sortMode = sortMode
            )
        }
    }

    val completedTasks = remember(currentListTopLevelTasks, isOverdueView) {
        if (isOverdueView) {
            emptyList()
        } else {
            currentListTopLevelTasks
                .filter { it.isCompleted }
                .sortedWith(
                    compareByDescending<TaskItem> { it.completedAt ?: 0L }
                        .thenByDescending { it.updatedAt }
                )
        }
    }

    var dragSession by remember { mutableStateOf<TaskDragSession?>(null) }
    var optimisticOrder by remember { mutableStateOf<OptimisticTaskOrder?>(null) }

    LaunchedEffect(tasks, currentListId, sortMode) {
        val pending = optimisticOrder
        if (pending != null) {
            if (pending.listId != currentListId || sortMode != TaskSortMode.MANUAL && pending.parentTaskId == null) {
                optimisticOrder = null
            } else {
                val currentBaseline = if (pending.parentTaskId == null) {
                    activeTasks.map { it.id }
                } else {
                    subtasksByParentId[pending.parentTaskId].orEmpty().map { it.id }
                }
                if (currentBaseline != pending.baselineIds) {
                    optimisticOrder = null
                }
            }
        }
    }

    val displayedActiveTasks = remember(activeTasks, dragSession, optimisticOrder, currentListId, sortMode) {
        val activeDrag = dragSession
        val pending = optimisticOrder
        when {
            sortMode == TaskSortMode.MANUAL &&
                activeDrag != null &&
                activeDrag.parentTaskId == null &&
                activeDrag.listId == currentListId -> {
                applyIdOrder(activeTasks, activeDrag.workingOrderIds)
            }
            sortMode == TaskSortMode.MANUAL &&
                pending != null &&
                pending.parentTaskId == null &&
                pending.listId == currentListId &&
                activeTasks.map { it.id } == pending.baselineIds -> {
                applyIdOrder(activeTasks, pending.reorderedIds)
            }
            else -> activeTasks
        }
    }

    fun displayedSubtasksFor(parentId: String): List<TaskItem> {
        val base = subtasksByParentId[parentId].orEmpty()
        val activeDrag = dragSession
        val pending = optimisticOrder
        return when {
            activeDrag != null && activeDrag.parentTaskId == parentId -> {
                applyIdOrder(base, activeDrag.workingOrderIds)
            }
            pending != null &&
                pending.parentTaskId == parentId &&
                base.map { it.id } == pending.baselineIds -> {
                applyIdOrder(base, pending.reorderedIds)
            }
            else -> base
        }
    }

    val openCountsByListId = remember(tasks, taskLists) {
        taskLists.associate { list ->
            list.id to tasks.count { it.listId == list.id && it.parentTaskId == null && !it.isCompleted }
        }
    }
    val allListsOpenCount = remember(tasks) {
        tasks.count { it.parentTaskId == null && !it.isCompleted }
    }
    val todayOpenCount = remember(tasks, todayJalali) {
        tasks.count { !it.isCompleted && TaskSmartViewFilter.isToday(it, todayJalali) }
    }
    val next7DaysOpenCount = remember(tasks, todayJalali) {
        tasks.count { !it.isCompleted && TaskSmartViewFilter.isNext7Days(it, todayJalali) }
    }
    val overdueOpenCount = remember(tasks, todayJalali, currentMinutesOfDay) {
        tasks.count { TaskSmartViewFilter.isOverdue(it, todayJalali, currentMinutesOfDay) }
    }

    val searchResults = remember(tasks, searchQuery, isSearching) {
        if (!isSearching) {
            emptyList()
        } else {
            val q = normalizeTaskSearchText(searchQuery)
            tasks.filter { item ->
                normalizeTaskSearchText(item.title).contains(q) ||
                    normalizeTaskSearchText(item.details).contains(q)
            }.sortedWith(
                compareBy<TaskItem> { it.isCompleted }
                    .thenBy { it.sortOrder }
                    .thenBy { it.createdAt }
            )
        }
    }

    var showListSwitcherSheet by remember { mutableStateOf(false) }
    var sortMenuExpanded by remember { mutableStateOf(false) }
    var showAddTaskSheet by remember { mutableStateOf(false) }
    var selectedTaskForView by remember { mutableStateOf<TaskItem?>(null) }
    var editingTask by remember { mutableStateOf<TaskItem?>(null) }
    var subtaskParentTarget by remember { mutableStateOf<TaskItem?>(null) }

    val onOpenTaskView: (TaskItem) -> Unit = { task ->
        selectedTaskForView = task
    }
    val onEditTask: (TaskItem) -> Unit = { task ->
        selectedTaskForView = null
        editingTask = task
    }

    var moveTargetTask by remember { mutableStateOf<TaskItem?>(null) }
    var indentTargetTask by remember { mutableStateOf<TaskItem?>(null) }

    var showCreateListDialog by remember { mutableStateOf(false) }
    var listToRename by remember { mutableStateOf<TaskList?>(null) }
    var listToDelete by remember { mutableStateOf<TaskList?>(null) }

    val latestDisplayedActiveTasks by rememberUpdatedState(displayedActiveTasks)
    val latestSubtasksByParentId by rememberUpdatedState(subtasksByParentId)
    val latestOnReorderTasks by rememberUpdatedState(onReorderTasks)

    fun showTransientSnackbar(message: String) {
        coroutineScope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(
                message = message,
                duration = SnackbarDuration.Short
            )
        }
    }

    fun handleDeleteWithUndo(task: TaskItem) {
        val snapshot = listOf(task) + tasks.filter { it.parentTaskId == task.id }
        onDeleteTask(task)
        coroutineScope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            val result = snackbarHostState.showSnackbar(
                message = "وظیفه حذف شد",
                actionLabel = "واگرد",
                duration = SnackbarDuration.Short
            )
            if (result == SnackbarResult.ActionPerformed) {
                onRestoreTasks(snapshot)
            }
        }
    }

    fun swapAndReorder(
        listId: String,
        parentTaskId: String?,
        orderedIds: List<String>,
        fromIndex: Int,
        toIndex: Int
    ) {
        if (fromIndex !in orderedIds.indices || toIndex !in orderedIds.indices || fromIndex == toIndex) {
            return
        }
        val mutable = orderedIds.toMutableList()
        val moved = mutable.removeAt(fromIndex)
        mutable.add(toIndex, moved)
        optimisticOrder = OptimisticTaskOrder(
            listId = listId,
            parentTaskId = parentTaskId,
            baselineIds = orderedIds,
            reorderedIds = mutable
        )
        onReorderTasks(listId, parentTaskId, mutable)
    }

    fun createDragHandleModifier(task: TaskItem, scopeListId: String): Modifier {
        val targetTaskId = task.id
        val targetListId = task.listId
        val targetParentId = task.parentTaskId
        return Modifier.pointerInput(targetTaskId, scopeListId, targetParentId, isManualDragEnabled) {
            if (!isManualDragEnabled) return@pointerInput
            detectDragGesturesAfterLongPress(
                onDragStart = {
                    val initialIds = if (targetParentId == null) {
                        latestDisplayedActiveTasks.map { it.id }
                    } else {
                        latestSubtasksByParentId[targetParentId].orEmpty().map { it.id }
                    }
                    if (targetTaskId in initialIds) {
                        dragSession = TaskDragSession(
                            taskId = targetTaskId,
                            listId = targetListId,
                            parentTaskId = targetParentId,
                            initialOrderIds = initialIds,
                            workingOrderIds = initialIds,
                            dragOffsetY = 0f
                        )
                    }
                },
                onDragEnd = {
                    val session = dragSession
                    dragSession = null
                    if (session != null && session.workingOrderIds != session.initialOrderIds) {
                        optimisticOrder = OptimisticTaskOrder(
                            listId = session.listId,
                            parentTaskId = session.parentTaskId,
                            baselineIds = session.initialOrderIds,
                            reorderedIds = session.workingOrderIds
                        )
                        latestOnReorderTasks(
                            session.listId,
                            session.parentTaskId,
                            session.workingOrderIds
                        )
                    }
                },
                onDragCancel = {
                    dragSession = null
                },
                onDrag = { change, dragAmount ->
                    change.consume()
                    val session = dragSession ?: return@detectDragGesturesAfterLongPress
                    var newOffsetY = session.dragOffsetY + dragAmount.y
                    val ids = session.workingOrderIds.toMutableList()
                    val currentIdx = ids.indexOf(session.taskId)
                    if (currentIdx >= 0) {
                        val visibleItems = mainListState.layoutInfo.visibleItemsInfo
                        fun lazyKey(id: String) =
                            if (session.parentTaskId == null) "active_$id" else "subtask_$id"

                        fun groupBounds(id: String): Pair<Int, Int>? {
                            val header = visibleItems.firstOrNull { it.key == lazyKey(id) } ?: return null
                            if (session.parentTaskId != null) {
                                return header.offset to (header.offset + header.size)
                            }
                            val subs = latestSubtasksByParentId[id].orEmpty()
                            var maxBottom = header.offset + header.size
                            for (sub in subs) {
                                val subInfo = visibleItems.firstOrNull { it.key == "subtask_${sub.id}" }
                                if (subInfo != null) {
                                    maxBottom = maxOf(maxBottom, subInfo.offset + subInfo.size)
                                }
                            }
                            return header.offset to maxBottom
                        }

                        val currentInfo = visibleItems.firstOrNull { it.key == lazyKey(session.taskId) }
                        val currentBounds = groupBounds(session.taskId)
                        if (currentInfo != null && currentBounds != null) {
                            val draggedCenterY =
                                currentInfo.offset + currentInfo.size / 2f + newOffsetY

                            if (newOffsetY < 0f && currentIdx > 0) {
                                val prevId = ids[currentIdx - 1]
                                val prevInfo = visibleItems.firstOrNull { it.key == lazyKey(prevId) }
                                if (prevInfo != null && draggedCenterY < prevInfo.offset + prevInfo.size / 2f) {
                                    ids[currentIdx] = prevId
                                    ids[currentIdx - 1] = session.taskId
                                    newOffsetY += (currentInfo.offset - prevInfo.offset)
                                }
                            } else if (newOffsetY > 0f && currentIdx < ids.lastIndex) {
                                val nextId = ids[currentIdx + 1]
                                val nextInfo = visibleItems.firstOrNull { it.key == lazyKey(nextId) }
                                val nextBounds = groupBounds(nextId)
                                if (nextInfo != null && nextBounds != null &&
                                    draggedCenterY > nextInfo.offset + nextInfo.size / 2f
                                ) {
                                    ids[currentIdx] = nextId
                                    ids[currentIdx + 1] = session.taskId
                                    newOffsetY -= (nextBounds.second - currentBounds.second)
                                }
                            }

                            val visualTop = currentInfo.offset + newOffsetY
                            val visualBottom = visualTop + currentInfo.size
                            val viewportStart = mainListState.layoutInfo.viewportStartOffset
                            val viewportEnd = mainListState.layoutInfo.viewportEndOffset
                            if (visualTop < viewportStart + 60f) {
                                coroutineScope.launch { mainListState.scrollBy(-12f) }
                            } else if (visualBottom > viewportEnd - 60f) {
                                coroutineScope.launch { mainListState.scrollBy(12f) }
                            }
                        }
                    }

                    dragSession = session.copy(
                        workingOrderIds = ids,
                        dragOffsetY = newOffsetY
                    )
                }
            )
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    selectedTaskForView = null
                    editingTask = null
                    subtaskParentTarget = null
                    showAddTaskSheet = true
                },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shape = CircleShape,
                modifier = Modifier.testTag("tasks_fab_add")
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = "افزودن وظیفه"
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp)
        ) {
            Spacer(modifier = Modifier.height(8.dp))

            // Shared Search Bar
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = { Text("جستجو در همه وظایف...") },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = "جستجو",
                        tint = MaterialTheme.colorScheme.primary
                    )
                },
                trailingIcon = if (searchQuery.isNotEmpty()) {
                    {
                        IconButton(
                            onClick = { onSearchQueryChange("") },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("tasks_search_clear")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "پاک کردن جستجو",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else null,
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outline
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("tasks_search_input")
            )

            Spacer(modifier = Modifier.height(10.dp))

            if (!isSearching) {
                // Top Row: List Switcher + Sort Menu
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val openCount = if (isAllTasksView) allListsOpenCount else activeTasks.size
                    val switcherTitle = when {
                        isAllTasksView -> "همه وظایف"
                        isTodayView -> "امروز"
                        isNext7DaysView -> "۷ روز آینده"
                        isOverdueView -> "عقب‌افتاده"
                        else -> resolvedCurrentList?.name ?: TaskList.DEFAULT_NAME
                    }
                    val switcherIcon = when {
                        isAllTasksView -> Icons.Default.Checklist
                        isTodayView -> Icons.Default.Today
                        isNext7DaysView -> Icons.Default.DateRange
                        isOverdueView -> Icons.Default.EventBusy
                        else -> Icons.AutoMirrored.Filled.List
                    }
                    val isOverdueBadgeHighlight = isOverdueView && openCount > 0
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { showListSwitcherSheet = true }
                            .testTag("tasks_list_switcher")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = switcherIcon,
                                    contentDescription = null,
                                    tint = if (isOverdueBadgeHighlight) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    },
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = switcherTitle,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (isOverdueBadgeHighlight) {
                                        MaterialTheme.colorScheme.error.copy(alpha = 0.14f)
                                    } else {
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                    }
                                ) {
                                    Text(
                                        text = String.format(Locale.US, "%d", openCount),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isOverdueBadgeHighlight) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.primary
                                        },
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                    )
                                }
                            }

                            Icon(
                                imageVector = Icons.Default.ArrowDropDown,
                                contentDescription = "انتخاب لیست",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (!isSmartView) {
                        Box {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
                            ) {
                                IconButton(
                                    onClick = { sortMenuExpanded = true },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("tasks_sort_menu")
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.Sort,
                                        contentDescription = "مرتب‌سازی",
                                        tint = if (sortMode == TaskSortMode.DUE_DATE) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                    )
                                }
                            }

                            DropdownMenu(
                                expanded = sortMenuExpanded,
                                onDismissRequest = { sortMenuExpanded = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text(TaskSortMode.MANUAL.titleFa) },
                                    trailingIcon = if (sortMode == TaskSortMode.MANUAL) {
                                        {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    } else null,
                                    onClick = {
                                        sortMenuExpanded = false
                                        onSortModeChange(TaskSortMode.MANUAL)
                                    },
                                    modifier = Modifier.testTag("tasks_sort_option_manual")
                                )
                                DropdownMenuItem(
                                    text = { Text(TaskSortMode.DUE_DATE.titleFa) },
                                    trailingIcon = if (sortMode == TaskSortMode.DUE_DATE) {
                                        {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    } else null,
                                    onClick = {
                                        sortMenuExpanded = false
                                        onSortModeChange(TaskSortMode.DUE_DATE)
                                    },
                                    modifier = Modifier.testTag("tasks_sort_option_due_date")
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
            }

            if (isSearching) {
                if (searchResults.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(bottom = 80.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(horizontal = 24.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(24.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.size(80.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Search,
                                        contentDescription = null,
                                        modifier = Modifier.size(40.dp),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                text = "موردی مطابق با جستجوی شما پیدا نشد",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "عبارت دیگری را جستجو کنید",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(bottom = 96.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.testTag("tasks_search_results_list")
                    ) {
                        items(searchResults, key = { "search_${it.id}" }) { task ->
                            val listName = listById[task.listId]?.name
                            val parentTitle = task.parentTaskId?.let { pid -> taskById[pid]?.title }
                            val childSubs = if (task.isSubtask) {
                                emptyList()
                            } else {
                                subtasksByParentId[task.id].orEmpty()
                            }
                            TaskItemRow(
                                task = task,
                                onToggleComplete = { onToggleComplete(task) },
                                onClick = { onOpenTaskView(task) },
                                onEditClick = { onEditTask(task) },
                                onDelete = { handleDeleteWithUndo(task) },
                                isSubtaskRow = false,
                                subtaskDoneCount = childSubs.count { it.isCompleted },
                                subtaskTotalCount = childSubs.size,
                                showDragHandle = false,
                                onAddSubtask = if (!task.isSubtask) {
                                    { subtaskParentTarget = task }
                                } else null,
                                onIndentToSubtask = if (!task.isSubtask && childSubs.isEmpty()) {
                                    { indentTargetTask = task }
                                } else null,
                                onPromoteToTopLevel = if (task.isSubtask) {
                                    { onSetTaskParent(task, null) }
                                } else null,
                                onMoveToList = { moveTargetTask = task },
                                onSnooze = if (!task.isSubtask && !task.isCompleted) {
                                    { onSnoozeTargetTaskChange(task) }
                                } else null,
                                onMoveUp = {},
                                canMoveUp = false,
                                onMoveDown = {},
                                canMoveDown = false,
                                listNameBadge = listName,
                                parentTaskTitle = parentTitle,
                                todayJalali = todayJalali,
                                currentMinutesOfDay = currentMinutesOfDay
                            )
                        }
                    }
                }
            } else {
                val isListCompletelyEmpty = activeTasks.isEmpty() && completedTasks.isEmpty()

                if (isListCompletelyEmpty) {
                    val emptyTitleText = when {
                        isTodayView -> "امروز وظیفه‌ای نداری"
                        isNext7DaysView -> "در ۷ روز آینده وظیفه‌ای نیست"
                        isOverdueView -> "وظیفه عقب‌افتاده‌ای نداری"
                        else -> "وظیفه‌ای ندارید"
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(bottom = 80.dp)
                            .testTag("tasks_empty_state"),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(horizontal = 24.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(24.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.size(80.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.TaskAlt,
                                        contentDescription = emptyTitleText,
                                        modifier = Modifier.size(40.dp),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                text = emptyTitleText,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "با لمس دکمه + اولین وظیفه خود را اضافه کنید",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        state = mainListState,
                        contentPadding = PaddingValues(bottom = 96.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.testTag("tasks_main_list")
                    ) {
                        if (displayedActiveTasks.isEmpty()) {
                            item(key = "all_completed_banner") {
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.08f),
                                    border = BorderStroke(
                                        1.dp,
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = when {
                                            isTodayView -> "همه وظایف امروز انجام شده‌اند"
                                            isNext7DaysView -> "همه وظایف ۷ روز آینده انجام شده‌اند"
                                            isAllTasksView -> "همه وظایف انجام شده‌اند"
                                            else -> "همه وظایف این لیست انجام شده‌اند"
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.Medium,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.padding(vertical = 14.dp, horizontal = 12.dp)
                                    )
                                }
                            }
                        } else {
                            val activeIds = displayedActiveTasks.map { it.id }
                            displayedActiveTasks.forEachIndexed { parentIndex, parentTask ->
                                val parentSubtasks = displayedSubtasksFor(parentTask.id)
                                val subDoneCount = parentSubtasks.count { it.isCompleted }
                                val subTotalCount = parentSubtasks.size
                                val canMoveParentUp = isManualDragEnabled && parentIndex > 0
                                val canMoveParentDown =
                                    isManualDragEnabled && parentIndex < displayedActiveTasks.lastIndex

                                item(key = "active_${parentTask.id}") {
                                    val isDraggingThis = dragSession?.taskId == parentTask.id
                                    val dragOffsetY = if (isDraggingThis) dragSession?.dragOffsetY ?: 0f else 0f
                                    val itemModifier = Modifier
                                        .zIndex(if (isDraggingThis) 10f else 0f)
                                        .then(if (!isDraggingThis) Modifier.animateItem() else Modifier)
                                        .graphicsLayer {
                                            translationY = dragOffsetY
                                            scaleX = if (isDraggingThis) 1.02f else 1f
                                            scaleY = if (isDraggingThis) 1.02f else 1f
                                            shadowElevation = if (isDraggingThis) 10.dp.toPx() else 0f
                                        }

                                    TaskItemRow(
                                        task = parentTask,
                                        onToggleComplete = { onToggleComplete(parentTask) },
                                        onClick = { onOpenTaskView(parentTask) },
                                        onEditClick = { onEditTask(parentTask) },
                                        onDelete = { handleDeleteWithUndo(parentTask) },
                                        modifier = itemModifier,
                                        isSubtaskRow = false,
                                        subtaskDoneCount = subDoneCount,
                                        subtaskTotalCount = subTotalCount,
                                        showDragHandle = isManualDragEnabled,
                                        isDragging = isDraggingThis,
                                        dragHandleModifier = if (isManualDragEnabled) {
                                            createDragHandleModifier(parentTask, parentTask.listId)
                                        } else {
                                            Modifier
                                        },
                                        onAddSubtask = { subtaskParentTarget = parentTask },
                                        onIndentToSubtask = if (subTotalCount == 0) {
                                            { indentTargetTask = parentTask }
                                        } else null,
                                        onMoveToList = { moveTargetTask = parentTask },
                                        onSnooze = { onSnoozeTargetTaskChange(parentTask) },
                                        onMoveUp = if (isVirtualView) null else {
                                            {
                                                swapAndReorder(
                                                    listId = parentTask.listId,
                                                    parentTaskId = null,
                                                    orderedIds = activeIds,
                                                    fromIndex = parentIndex,
                                                    toIndex = parentIndex - 1
                                                )
                                            }
                                        },
                                        canMoveUp = canMoveParentUp,
                                        onMoveDown = if (isVirtualView) null else {
                                            {
                                                swapAndReorder(
                                                    listId = parentTask.listId,
                                                    parentTaskId = null,
                                                    orderedIds = activeIds,
                                                    fromIndex = parentIndex,
                                                    toIndex = parentIndex + 1
                                                )
                                            }
                                        },
                                        canMoveDown = canMoveParentDown,
                                        listNameBadge = if (isVirtualView) {
                                            listById[parentTask.listId]?.name
                                        } else {
                                            null
                                        },
                                        todayJalali = todayJalali,
                                        currentMinutesOfDay = currentMinutesOfDay
                                    )
                                }

                                val subIds = parentSubtasks.map { it.id }
                                parentSubtasks.forEachIndexed { subIndex, subtask ->
                                    val canMoveSubUp = subIndex > 0
                                    val canMoveSubDown = subIndex < parentSubtasks.lastIndex

                                    item(key = "subtask_${subtask.id}") {
                                        val isDraggingSub = dragSession?.taskId == subtask.id
                                        val isDraggingParentGroup = dragSession?.taskId == parentTask.id
                                        val isDraggingVisual = isDraggingSub || isDraggingParentGroup
                                        val dragOffsetY = if (isDraggingVisual) {
                                            dragSession?.dragOffsetY ?: 0f
                                        } else {
                                            0f
                                        }
                                        val subModifier = Modifier
                                            .zIndex(if (isDraggingVisual) 10f else 0f)
                                            .then(if (!isDraggingVisual) Modifier.animateItem() else Modifier)
                                            .graphicsLayer {
                                                translationY = dragOffsetY
                                                scaleX = if (isDraggingVisual) 1.02f else 1f
                                                scaleY = if (isDraggingVisual) 1.02f else 1f
                                                shadowElevation = if (isDraggingVisual) 8.dp.toPx() else 0f
                                            }

                                        TaskItemRow(
                                            task = subtask,
                                            onToggleComplete = { onToggleComplete(subtask) },
                                            onClick = { onOpenTaskView(subtask) },
                                            onEditClick = { onEditTask(subtask) },
                                            onDelete = { handleDeleteWithUndo(subtask) },
                                            modifier = subModifier,
                                            isSubtaskRow = true,
                                            showDragHandle = isManualDragEnabled,
                                            isDragging = isDraggingSub,
                                            dragHandleModifier = if (isManualDragEnabled) {
                                                createDragHandleModifier(subtask, subtask.listId)
                                            } else {
                                                Modifier
                                            },
                                            onPromoteToTopLevel = { onSetTaskParent(subtask, null) },
                                            onMoveToList = { moveTargetTask = subtask },
                                            onMoveUp = if (isVirtualView) null else {
                                                {
                                                    swapAndReorder(
                                                        listId = subtask.listId,
                                                        parentTaskId = parentTask.id,
                                                        orderedIds = subIds,
                                                        fromIndex = subIndex,
                                                        toIndex = subIndex - 1
                                                    )
                                                }
                                            },
                                            canMoveUp = canMoveSubUp,
                                            onMoveDown = if (isVirtualView) null else {
                                                {
                                                    swapAndReorder(
                                                        listId = subtask.listId,
                                                        parentTaskId = parentTask.id,
                                                        orderedIds = subIds,
                                                        fromIndex = subIndex,
                                                        toIndex = subIndex + 1
                                                    )
                                                }
                                            },
                                            canMoveDown = canMoveSubDown,
                                            todayJalali = todayJalali,
                                            currentMinutesOfDay = currentMinutesOfDay
                                        )
                                    }
                                }
                            }
                        }

                        if (completedTasks.isNotEmpty()) {
                            item(key = "completed_section_header") {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 6.dp)
                                        .heightIn(min = 48.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable { isCompletedExpanded = !isCompletedExpanded }
                                        .testTag("tasks_completed_header")
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 14.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "انجام‌شده‌ها (${
                                                String.format(Locale.US, "%d", completedTasks.size)
                                            })",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Icon(
                                            imageVector = if (isCompletedExpanded) {
                                                Icons.Default.KeyboardArrowUp
                                            } else {
                                                Icons.Default.KeyboardArrowDown
                                            },
                                            contentDescription = if (isCompletedExpanded) "بستن" else "باز کردن",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }

                            if (isCompletedExpanded) {
                                completedTasks.forEach { completedParent ->
                                    val completedSubs = subtasksByParentId[completedParent.id].orEmpty()
                                    val subDoneCount = completedSubs.count { it.isCompleted }
                                    val subTotalCount = completedSubs.size

                                    item(key = "completed_${completedParent.id}") {
                                        TaskItemRow(
                                            task = completedParent,
                                            onToggleComplete = { onToggleComplete(completedParent) },
                                            onClick = { onOpenTaskView(completedParent) },
                                            onEditClick = { onEditTask(completedParent) },
                                            onDelete = { handleDeleteWithUndo(completedParent) },
                                            isSubtaskRow = false,
                                            subtaskDoneCount = subDoneCount,
                                            subtaskTotalCount = subTotalCount,
                                            showDragHandle = false,
                                            onAddSubtask = { subtaskParentTarget = completedParent },
                                            onIndentToSubtask = if (subTotalCount == 0) {
                                                { indentTargetTask = completedParent }
                                            } else null,
                                            onMoveToList = { moveTargetTask = completedParent },
                                            onMoveUp = if (isVirtualView) null else { {} },
                                            canMoveUp = false,
                                            onMoveDown = if (isVirtualView) null else { {} },
                                            canMoveDown = false,
                                            listNameBadge = if (isVirtualView) {
                                                listById[completedParent.listId]?.name
                                            } else {
                                                null
                                            },
                                            todayJalali = todayJalali,
                                            currentMinutesOfDay = currentMinutesOfDay
                                        )
                                    }

                                    completedSubs.forEach { sub ->
                                        item(key = "completed_sub_${sub.id}") {
                                            TaskItemRow(
                                                task = sub,
                                                onToggleComplete = { onToggleComplete(sub) },
                                                onClick = { onOpenTaskView(sub) },
                                                onEditClick = { onEditTask(sub) },
                                                onDelete = { handleDeleteWithUndo(sub) },
                                                isSubtaskRow = true,
                                                showDragHandle = false,
                                                onPromoteToTopLevel = { onSetTaskParent(sub, null) },
                                                onMoveToList = { moveTargetTask = sub },
                                                onMoveUp = if (isVirtualView) null else { {} },
                                                canMoveUp = false,
                                                onMoveDown = if (isVirtualView) null else { {} },
                                                canMoveDown = false,
                                                todayJalali = todayJalali,
                                                currentMinutesOfDay = currentMinutesOfDay
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // List Switcher Bottom Sheet
    if (showListSwitcherSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showListSwitcherSheet = false },
            sheetState = sheetState,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            dragHandle = { BottomSheetDefaults.DragHandle() }
        ) {
            CompositionLocalProvider(LocalTextStyle provides TextStyle(fontFamily = VazirmatnFontFamily)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 12.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "لیست‌های وظایف",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        TextButton(
                            onClick = { showCreateListDialog = true },
                            modifier = Modifier
                                .heightIn(min = 40.dp)
                                .testTag("task_list_create_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("لیست جدید", fontWeight = FontWeight.Bold)
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))

                    val pinnedVirtualRows = listOf(
                        Triple(ALL_TASKS_VIRTUAL_LIST_ID, "همه وظایف", "task_list_all_row"),
                        Triple(TODAY_VIRTUAL_LIST_ID, "امروز", "task_list_today_row"),
                        Triple(NEXT_7_DAYS_VIRTUAL_LIST_ID, "۷ روز آینده", "task_list_next7_row"),
                        Triple(OVERDUE_VIRTUAL_LIST_ID, "عقب‌افتاده", "task_list_overdue_row")
                    )

                    pinnedVirtualRows.forEach { (virtualId, label, tag) ->
                        val isPinnedSelected = selectedListId == virtualId
                        val pinnedCount = when (virtualId) {
                            ALL_TASKS_VIRTUAL_LIST_ID -> allListsOpenCount
                            TODAY_VIRTUAL_LIST_ID -> todayOpenCount
                            NEXT_7_DAYS_VIRTUAL_LIST_ID -> next7DaysOpenCount
                            OVERDUE_VIRTUAL_LIST_ID -> overdueOpenCount
                            else -> 0
                        }
                        val isOverdueHighlight =
                            virtualId == OVERDUE_VIRTUAL_LIST_ID && pinnedCount > 0
                        val pinnedIcon = when (virtualId) {
                            TODAY_VIRTUAL_LIST_ID -> Icons.Default.Today
                            NEXT_7_DAYS_VIRTUAL_LIST_ID -> Icons.Default.DateRange
                            OVERDUE_VIRTUAL_LIST_ID -> Icons.Default.EventBusy
                            else -> Icons.Default.Checklist
                        }

                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isPinnedSelected) {
                                if (isOverdueHighlight) {
                                    MaterialTheme.colorScheme.error.copy(alpha = 0.14f)
                                } else {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                                }
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                            },
                            border = if (isPinnedSelected) {
                                BorderStroke(
                                    1.dp,
                                    if (isOverdueHighlight) {
                                        MaterialTheme.colorScheme.error.copy(alpha = 0.45f)
                                    } else {
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
                                    }
                                )
                            } else null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 38.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    selectedListId = virtualId
                                    onActiveListChange(virtualId)
                                    showListSwitcherSheet = false
                                }
                                .testTag(tag)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (isPinnedSelected) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = "انتخاب‌شده",
                                        tint = if (isOverdueHighlight) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.primary
                                        },
                                        modifier = Modifier.size(20.dp)
                                    )
                                } else {
                                    Icon(
                                        imageVector = pinnedIcon,
                                        contentDescription = null,
                                        tint = if (isOverdueHighlight) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.primary
                                        },
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = if (isPinnedSelected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (isPinnedSelected) {
                                        if (isOverdueHighlight) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.primary
                                        }
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = String.format(Locale.US, "%d", pinnedCount),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isOverdueHighlight) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))

                    taskLists.forEach { list ->
                        val isSelected = !isAllTasksView && list.id == resolvedCurrentList?.id
                        val listOpenCount = openCountsByListId[list.id] ?: 0
                        var listMenuExpanded by remember(list.id) { mutableStateOf(false) }

                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                            },
                            border = if (isSelected) {
                                BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
                            } else null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 38.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    selectedListId = list.id
                                    onActiveListChange(list.id)
                                    showListSwitcherSheet = false
                                }
                                .testTag("task_list_sheet_item_${list.id}")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = "انتخاب‌شده",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                } else {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.List,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                }

                                Text(
                                    text = list.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )

                                Spacer(modifier = Modifier.width(8.dp))

                                Text(
                                    text = String.format(Locale.US, "%d", listOpenCount),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )

                                Box {
                                    IconButton(
                                        onClick = { listMenuExpanded = true },
                                        modifier = Modifier
                                            .size(40.dp)
                                            .testTag("task_list_menu_${list.id}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.MoreVert,
                                            contentDescription = "گزینه‌های لیست",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }

                                    DropdownMenu(
                                        expanded = listMenuExpanded,
                                        onDismissRequest = { listMenuExpanded = false }
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("تغییر نام") },
                                            leadingIcon = {
                                                Icon(Icons.Default.Edit, contentDescription = null)
                                            },
                                            onClick = {
                                                listMenuExpanded = false
                                                listToRename = list
                                            },
                                            modifier = Modifier.testTag("task_list_rename_${list.id}")
                                        )
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = "حذف",
                                                    color = MaterialTheme.colorScheme.error
                                                )
                                            },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = Icons.Default.Delete,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.error
                                                )
                                            },
                                            onClick = {
                                                listMenuExpanded = false
                                                listToDelete = list
                                            },
                                            modifier = Modifier.testTag("task_list_delete_${list.id}")
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Create List Dialog
    if (showCreateListDialog) {
        var nameInput by remember { mutableStateOf("") }
        var hasEdited by remember { mutableStateOf(false) }
        val trimmed = nameInput.trim()
        val isBlank = trimmed.isEmpty()
        val isDuplicate = trimmed.isNotEmpty() && taskLists.any {
            it.name.trim().equals(trimmed, ignoreCase = true)
        }
        val errorText = when {
            isDuplicate -> "لیستی با این نام وجود دارد"
            hasEdited && isBlank -> "نام لیست نمی‌تواند خالی باشد"
            else -> null
        }

        AlertDialog(
            onDismissRequest = { showCreateListDialog = false },
            title = { Text("لیست جدید", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("نام لیست جدید را وارد کنید:")
                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = {
                            nameInput = it
                            hasEdited = true
                        },
                        placeholder = { Text("مثال: خریدها، کارهای اداری") },
                        isError = errorText != null,
                        supportingText = errorText?.let { msg ->
                            { Text(msg, color = MaterialTheme.colorScheme.error) }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("task_list_name_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (!isBlank && !isDuplicate) {
                            val newList = TaskList(name = trimmed)
                            onSaveTaskList(newList)
                            selectedListId = newList.id
                            showCreateListDialog = false
                            showListSwitcherSheet = false
                        }
                    },
                    enabled = !isBlank && !isDuplicate,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("task_list_dialog_confirm")
                ) {
                    Text("ایجاد")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showCreateListDialog = false },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("انصراف")
                }
            }
        )
    }

    // Rename List Dialog
    listToRename?.let { target ->
        var nameInput by remember(target.id) { mutableStateOf(target.name) }
        var hasEdited by remember(target.id) { mutableStateOf(false) }
        val trimmed = nameInput.trim()
        val isBlank = trimmed.isEmpty()
        val isDuplicate = trimmed.isNotEmpty() && taskLists.any {
            it.id != target.id && it.name.trim().equals(trimmed, ignoreCase = true)
        }
        val errorText = when {
            isDuplicate -> "لیستی با این نام وجود دارد"
            hasEdited && isBlank -> "نام لیست نمی‌تواند خالی باشد"
            else -> null
        }

        AlertDialog(
            onDismissRequest = { listToRename = null },
            title = { Text("تغییر نام لیست", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("نام جدید لیست را وارد کنید:")
                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = {
                            nameInput = it
                            hasEdited = true
                        },
                        isError = errorText != null,
                        supportingText = errorText?.let { msg ->
                            { Text(msg, color = MaterialTheme.colorScheme.error) }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("task_list_name_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (!isBlank && !isDuplicate) {
                            onSaveTaskList(target.copy(name = trimmed))
                            listToRename = null
                        }
                    },
                    enabled = !isBlank && !isDuplicate,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("task_list_dialog_confirm")
                ) {
                    Text("ذخیره")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { listToRename = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("انصراف")
                }
            }
        )
    }

    // Cascade Delete List Confirmation Dialog
    listToDelete?.let { target ->
        val totalItemsCount = remember(target.id, tasks) {
            tasks.count { it.listId == target.id }
        }
        val isLastList = taskLists.size <= 1
        val message = buildString {
            append(
                "آیا از حذف لیست «${target.name}» اطمینان دارید؟ با حذف این لیست، \u2068${
                    String.format(Locale.US, "%d", totalItemsCount)
                }\u2069 وظیفه و زیرکار موجود در آن برای همیشه حذف خواهند شد."
            )
            if (isLastList) {
                append(
                    "\n\nاین آخرین لیست است؛ پس از حذف، لیست پیش‌فرض «${TaskList.DEFAULT_NAME}» به‌طور خودکار دوباره ساخته می‌شود."
                )
            }
        }

        AlertDialog(
            onDismissRequest = { listToDelete = null },
            title = {
                Text(
                    text = "حذف لیست وظایف",
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.error
                )
            },
            text = { Text(text = message) },
            confirmButton = {
                Button(
                    onClick = {
                        val deleting = target
                        val wasActive = deleting.id == resolvedCurrentList?.id
                        listToDelete = null
                        showListSwitcherSheet = false
                        if (wasActive) {
                            selectedListId = null
                            onActiveListChange(null)
                        }
                        onDeleteTaskListCascade(deleting)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("confirm_delete_task_list")
                ) {
                    Text("حذف")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { listToDelete = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text("انصراف")
                }
            }
        )
    }

    // Move Task / Subtask To Another List Dialog
    moveTargetTask?.let { target ->
        val childCount = if (target.isSubtask) 0 else subtasksByParentId[target.id]?.size ?: 0
        MoveTaskToListDialog(
            task = target,
            subtaskCount = childCount,
            availableLists = taskLists,
            openCountsByListId = openCountsByListId,
            onDismiss = { moveTargetTask = null },
            onSelectList = { destination ->
                moveTargetTask = null
                onMoveTaskToList(target, destination)
                showTransientSnackbar("به «${destination.name}» منتقل شد")
            }
        )
    }

    // Select Parent Task Dialog (Indent top-level task to subtask)
    indentTargetTask?.let { target ->
        val candidates = remember(tasks, target.id, target.listId) {
            tasks.filter {
                it.listId == target.listId && it.parentTaskId == null && it.id != target.id
            }.sortedWith(
                compareBy<TaskItem> { it.isCompleted }
                    .thenBy { it.sortOrder }
                    .thenBy { it.createdAt }
            )
        }
        SelectParentTaskDialog(
            task = target,
            candidateParents = candidates,
            onDismiss = { indentTargetTask = null },
            onSelectParent = { chosenParent ->
                indentTargetTask = null
                onSetTaskParent(target, chosenParent.id)
            }
        )
    }

    // Read-Only Task View ModalBottomSheet
    selectedTaskForView?.let { target ->
        val liveViewTask = taskById[target.id] ?: target
        val viewSubtasks = if (!liveViewTask.isSubtask) {
            subtasksByParentId[liveViewTask.id].orEmpty()
        } else {
            emptyList()
        }
        TaskViewSheet(
            task = liveViewTask,
            subtasks = viewSubtasks,
            listName = listById[liveViewTask.listId]?.name,
            showListChip = isVirtualView,
            onToggleSubtaskComplete = { sub ->
                onToggleComplete(sub)
            },
            onEdit = {
                onEditTask(liveViewTask)
            },
            onDismiss = {
                selectedTaskForView = null
            }
        )
    }

    // Add / Edit Task / Add Subtask ModalBottomSheet
    if (showAddTaskSheet || editingTask != null || subtaskParentTarget != null) {
        val resolvedLastRealListId = lastRealListId
            ?.takeIf { candidate -> taskLists.any { it.id == candidate } }
            ?: taskLists.firstOrNull()?.id.orEmpty()
        val defaultTargetListId = if (isVirtualView) {
            resolvedLastRealListId
        } else {
            resolvedCurrentList?.id ?: resolvedLastRealListId
        }
        val liveEditingTask = editingTask?.let { taskById[it.id] ?: it }
        val editingSubtasks = if (liveEditingTask != null && !liveEditingTask.isSubtask) {
            subtasksByParentId[liveEditingTask.id].orEmpty()
        } else {
            emptyList()
        }
        val defaultDueDateForCreate = remember(
            isTodayView,
            isOverdueView,
            isNext7DaysView,
            todayJalali,
            liveEditingTask,
            subtaskParentTarget
        ) {
            if (liveEditingTask != null || subtaskParentTarget != null) {
                ""
            } else when {
                isTodayView || isOverdueView ->
                    TaskSmartViewFilter.normalizedTodayOrNull(todayJalali) ?: todayJalali
                isNext7DaysView ->
                    TaskSmartViewFilter.tomorrowJalaliDate(todayJalali)
                else -> ""
            }
        }

        AddEditTaskDialog(
            initialTask = liveEditingTask,
            fixedParentTask = subtaskParentTarget,
            subtasks = editingSubtasks,
            availableLists = taskLists,
            defaultListId = defaultTargetListId,
            defaultDueDateJalali = defaultDueDateForCreate,
            onDismiss = {
                showAddTaskSheet = false
                editingTask = null
                subtaskParentTarget = null
            },
            onSave = { saved ->
                val isCreatingTopLevel = liveEditingTask == null && subtaskParentTarget == null
                onSaveTask(saved)
                showAddTaskSheet = false
                editingTask = null
                subtaskParentTarget = null
                if (isSmartView && isCreatingTopLevel) {
                    val savedListName = listById[saved.listId]?.name ?: TaskList.DEFAULT_NAME
                    showTransientSnackbar("در لیست «$savedListName» ذخیره شد")
                }
            },
            onQuickAddSubtask = { subTitle ->
                val parent = liveEditingTask ?: return@AddEditTaskDialog
                onSaveTask(
                    TaskItem(
                        listId = parent.listId,
                        parentTaskId = parent.id,
                        title = subTitle
                    )
                )
            },
            onToggleSubtaskComplete = { sub ->
                onToggleComplete(sub)
            },
            onDeleteSubtask = { sub ->
                handleDeleteWithUndo(sub)
            }
        )
    }

    snoozeTargetTask?.let { target ->
        val liveTarget = taskById[target.id] ?: target
        if (!liveTarget.isCompleted && !liveTarget.isSubtask) {
            TaskSnoozeDialog(
                task = liveTarget,
                quickOptions = snoozeQuickOptions,
                onSnoozeByMinutes = { minutes -> onSnoozeByMinutes(liveTarget, minutes) },
                onSnoozeTo = { jalaliDate, timeMinutes ->
                    onSnoozeTo(liveTarget, jalaliDate, timeMinutes)
                },
                onMarkDone = { onSnoozeMarkDone(liveTarget) },
                onDismiss = { onSnoozeTargetTaskChange(null) },
                todayDateProvider = {
                    JalaliCalendarHelper.parseJalaliDate(todayJalali)
                        ?: JalaliCalendarHelper.getCurrentJalaliDate()
                }
            )
        }
    }
}
