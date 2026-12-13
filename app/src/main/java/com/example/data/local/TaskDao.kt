package com.example.data.local

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.example.data.model.TaskItem
import com.example.data.model.TaskList
import kotlinx.coroutines.flow.Flow

@Dao
interface TaskDao {

    // ==========================================
    // TaskList Operations
    // ==========================================

    @Query("SELECT * FROM task_lists ORDER BY sortOrder ASC, createdAt ASC")
    fun getAllTaskLists(): Flow<List<TaskList>>

    @Query("SELECT * FROM task_lists ORDER BY sortOrder ASC, createdAt ASC")
    suspend fun getAllTaskListsList(): List<TaskList>

    @Query("SELECT * FROM task_lists WHERE id = :id")
    suspend fun getTaskListById(id: String): TaskList?

    @Query("SELECT COUNT(*) FROM task_lists")
    suspend fun getTaskListCount(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTaskList(taskList: TaskList)

    @Update
    suspend fun updateTaskList(taskList: TaskList)

    @Delete
    suspend fun deleteTaskList(taskList: TaskList)

    @Query("DELETE FROM task_lists WHERE id = :id")
    suspend fun deleteTaskListById(id: String)

    @Query("DELETE FROM task_lists")
    suspend fun clearAllTaskLists()

    // ==========================================
    // TaskItem Operations
    // ==========================================

    @Query("SELECT * FROM tasks ORDER BY sortOrder ASC, createdAt ASC")
    fun getAllTasks(): Flow<List<TaskItem>>

    @Query("SELECT * FROM tasks ORDER BY sortOrder ASC, createdAt ASC")
    suspend fun getAllTasksList(): List<TaskItem>

    @Query("SELECT * FROM tasks WHERE id = :id")
    suspend fun getTaskById(id: String): TaskItem?

    @Query("SELECT * FROM tasks WHERE listId = :listId ORDER BY sortOrder ASC, createdAt ASC")
    fun getTasksByListId(listId: String): Flow<List<TaskItem>>

    @Query("SELECT * FROM tasks WHERE listId = :listId ORDER BY sortOrder ASC, createdAt ASC")
    suspend fun getTasksListByListId(listId: String): List<TaskItem>

    @Query("SELECT * FROM tasks WHERE parentTaskId = :parentTaskId ORDER BY sortOrder ASC, createdAt ASC")
    fun getSubtasksByParentId(parentTaskId: String): Flow<List<TaskItem>>

    @Query("SELECT * FROM tasks WHERE parentTaskId = :parentTaskId ORDER BY sortOrder ASC, createdAt ASC")
    suspend fun getSubtasksListByParentId(parentTaskId: String): List<TaskItem>

    @Query(
        "SELECT * FROM tasks " +
            "WHERE listId = :listId " +
            "AND ((:parentTaskId IS NULL AND parentTaskId IS NULL) OR parentTaskId = :parentTaskId) " +
            "ORDER BY sortOrder ASC, createdAt ASC"
    )
    suspend fun getTasksInScope(listId: String, parentTaskId: String?): List<TaskItem>

    @Query(
        "SELECT * FROM tasks " +
            "WHERE listId = :listId " +
            "AND parentTaskId IS NULL " +
            "AND recurrenceType = :recurrenceType " +
            "AND completedAt IS NOT NULL " +
            "ORDER BY completedAt DESC, updatedAt DESC, createdAt DESC"
    )
    suspend fun getCompletedTopLevelTasksByListAndRecurrence(
        listId: String,
        recurrenceType: Int
    ): List<TaskItem>

    @Query(
        "SELECT * FROM tasks " +
            "WHERE parentTaskId IS NULL " +
            "AND completedAt IS NOT NULL " +
            "AND autoCleanMode = :mode"
    )
    suspend fun getCompletedTopLevelTasksByAutoCleanMode(mode: Int): List<TaskItem>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTask(task: TaskItem)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTasks(tasks: List<TaskItem>)

    @Update
    suspend fun updateTask(task: TaskItem)

    @Update
    suspend fun updateTasks(tasks: List<TaskItem>)

    @Delete
    suspend fun deleteTask(task: TaskItem)

    @Query("DELETE FROM tasks WHERE id = :id")
    suspend fun deleteTaskById(id: String)

    @Query("DELETE FROM tasks WHERE listId = :listId")
    suspend fun deleteTasksByListId(listId: String)

    @Query("DELETE FROM tasks WHERE parentTaskId = :parentTaskId")
    suspend fun deleteSubtasksByParentId(parentTaskId: String)

    @Query("DELETE FROM tasks")
    suspend fun clearAllTasks()

    // ==========================================
    // Transactional Operations
    // ==========================================

    @Transaction
    suspend fun ensureDefaultTaskList(defaultName: String = TaskList.DEFAULT_NAME): TaskList {
        val existing = getAllTaskListsList()
        if (existing.isNotEmpty()) {
            return existing.first()
        }
        val created = TaskList(
            name = defaultName,
            sortOrder = 0,
            createdAt = System.currentTimeMillis()
        )
        insertTaskList(created)
        return created
    }

    @Transaction
    suspend fun deleteTaskListCascadeAndEnsureDefault(
        listId: String,
        defaultName: String = TaskList.DEFAULT_NAME
    ): Boolean {
        val target = getTaskListById(listId) ?: return false
        deleteTasksByListId(target.id)
        deleteTaskListById(target.id)
        if (getTaskListCount() == 0) {
            insertTaskList(
                TaskList(
                    name = defaultName,
                    sortOrder = 0,
                    createdAt = System.currentTimeMillis()
                )
            )
        } else {
            val remaining = getAllTaskListsList()
            remaining.forEachIndexed { index, list ->
                if (list.sortOrder != index) {
                    updateTaskList(list.copy(sortOrder = index))
                }
            }
        }
        return true
    }

    @Transaction
    suspend fun deleteTaskWithSubtasks(taskId: String): Boolean {
        val target = getTaskById(taskId) ?: return false
        deleteSubtasksByParentId(target.id)
        deleteTaskById(target.id)
        return true
    }

    @Transaction
    suspend fun reorderTaskLists(orderedListIds: List<String>) {
        val current = getAllTaskListsList()
        if (current.isEmpty()) return
        val byId = current.associateBy { it.id }
        val ordered = mutableListOf<TaskList>()
        val seen = mutableSetOf<String>()
        for (id in orderedListIds) {
            val list = byId[id]
            if (list != null && seen.add(id)) {
                ordered.add(list)
            }
        }
        for (list in current) {
            if (seen.add(list.id)) {
                ordered.add(list)
            }
        }
        ordered.forEachIndexed { index, list ->
            if (list.sortOrder != index) {
                updateTaskList(list.copy(sortOrder = index))
            }
        }
    }

    @Transaction
    suspend fun reorderTasksInScope(
        listId: String,
        parentTaskId: String?,
        orderedTaskIds: List<String>,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val current = getTasksInScope(listId, parentTaskId)
        if (current.isEmpty()) return
        val byId = current.associateBy { it.id }
        val ordered = mutableListOf<TaskItem>()
        val seen = mutableSetOf<String>()
        for (id in orderedTaskIds) {
            val item = byId[id]
            if (item != null && seen.add(id)) {
                ordered.add(item)
            }
        }
        for (item in current) {
            if (seen.add(item.id)) {
                ordered.add(item)
            }
        }
        val renumbered = ordered.mapIndexed { index, item ->
            if (item.sortOrder != index) {
                item.copy(sortOrder = index, updatedAt = nowMs)
            } else {
                item
            }
        }
        updateTasks(renumbered)
    }

    @Transaction
    suspend fun insertTaskWithSubtasks(
        parentTask: TaskItem,
        subtasks: List<TaskItem>
    ) {
        insertTask(parentTask)
        if (subtasks.isNotEmpty()) {
            insertTasks(subtasks)
        }
    }

    @Transaction
    suspend fun completeTaskAndInsertNextOccurrence(
        completedTask: TaskItem,
        nextParentTask: TaskItem?,
        nextSubtasks: List<TaskItem>
    ) {
        updateTask(completedTask)
        if (nextParentTask != null) {
            insertTask(nextParentTask)
            if (nextSubtasks.isNotEmpty()) {
                insertTasks(nextSubtasks)
            }
        }
    }

    @Transaction
    suspend fun deleteCompletedTasksWithSubtasks(taskIds: List<String>): List<String> {
        val deletedIds = mutableListOf<String>()
        for (taskId in taskIds) {
            val target = getTaskById(taskId) ?: continue
            if (target.parentTaskId != null || target.completedAt == null) continue
            deleteSubtasksByParentId(target.id)
            deleteTaskById(target.id)
            deletedIds.add(target.id)
        }
        return deletedIds
    }
}
