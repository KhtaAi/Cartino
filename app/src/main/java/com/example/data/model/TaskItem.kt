package com.example.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(tableName = "tasks")
data class TaskItem(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val listId: String,
    val parentTaskId: String? = null,
    val title: String,
    val details: String = "",
    val dueDateJalali: String = "",
    val dueTimeMinutes: Int? = null,
    val completedAt: Long? = null,
    val sortOrder: Int = 0,
    val recurrenceType: Int = RECURRENCE_NONE,
    val recurrenceInterval: Int = 1,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val autoCleanMode: Int = AUTO_CLEAN_OFF,
    val autoCleanValue: Int = 0
) {
    val isCompleted: Boolean
        get() = completedAt != null

    val isSubtask: Boolean
        get() = parentTaskId != null

    companion object {
        const val RECURRENCE_NONE = 0
        const val RECURRENCE_DAILY = 1
        const val RECURRENCE_WEEKLY = 2
        const val RECURRENCE_MONTHLY = 3
        const val RECURRENCE_YEARLY = 4

        const val AUTO_CLEAN_OFF = 0
        const val AUTO_CLEAN_COUNT = 1
        const val AUTO_CLEAN_AGE_DAYS = 2

        const val MIN_AUTO_CLEAN_COUNT = 1
        const val MAX_AUTO_CLEAN_COUNT = 1000
        const val MIN_AUTO_CLEAN_AGE_DAYS = 1
        const val MAX_AUTO_CLEAN_AGE_DAYS = 3650
    }
}
