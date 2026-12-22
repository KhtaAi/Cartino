package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.example.data.model.ClipboardGroup
import com.example.data.model.ClipboardItem
import kotlinx.coroutines.flow.Flow

@Dao
interface ClipboardDao {

    // ==========================================
    // ClipboardGroup Operations
    // ==========================================

    @Query("SELECT * FROM clipboard_groups ORDER BY isFavorite DESC, name ASC")
    fun getAllGroups(): Flow<List<ClipboardGroup>>

    @Query("SELECT * FROM clipboard_groups ORDER BY isFavorite DESC, name ASC")
    suspend fun getAllGroupsList(): List<ClipboardGroup>

    @Query("SELECT * FROM clipboard_groups WHERE (:parentGroupId IS NULL AND parentGroupId IS NULL) OR parentGroupId = :parentGroupId ORDER BY isFavorite DESC, name ASC")
    fun getGroupsByParentId(parentGroupId: String?): Flow<List<ClipboardGroup>>

    @Query("SELECT * FROM clipboard_groups WHERE id = :id")
    suspend fun getGroupById(id: String): ClipboardGroup?

    @Query("SELECT * FROM clipboard_groups WHERE LOWER(name) = LOWER(:name) AND ((:parentGroupId IS NULL AND parentGroupId IS NULL) OR parentGroupId = :parentGroupId) LIMIT 1")
    suspend fun findGroupByNameAndParent(name: String, parentGroupId: String?): ClipboardGroup?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertGroup(group: ClipboardGroup)

    @Update
    suspend fun updateGroup(group: ClipboardGroup)

    @Query("UPDATE clipboard_groups SET isFavorite = :isFavorite WHERE id = :groupId")
    suspend fun updateGroupFavorite(groupId: String, isFavorite: Boolean)

    @Query("DELETE FROM clipboard_groups WHERE id = :id")
    suspend fun deleteGroupById(id: String)

    @Query("DELETE FROM clipboard_groups WHERE id IN (:groupIds)")
    suspend fun deleteGroupsByIds(groupIds: List<String>): Int

    @Query("DELETE FROM clipboard_groups")
    suspend fun clearAllGroups()

    // ==========================================
    // ClipboardItem Operations
    // ==========================================

    @Query("SELECT * FROM clipboard_items WHERE isRecent = 1 ORDER BY updatedAt DESC, createdAt DESC, id DESC")
    fun getRecentItems(): Flow<List<ClipboardItem>>

    @Query("SELECT * FROM clipboard_items WHERE isRecent = 1 ORDER BY updatedAt DESC, createdAt DESC, id DESC")
    suspend fun getRecentItemsList(): List<ClipboardItem>

    @Query("SELECT * FROM clipboard_items WHERE isRecent = 0 ORDER BY updatedAt DESC, createdAt DESC, id DESC")
    fun getAllPermanentItems(): Flow<List<ClipboardItem>>

    @Query("SELECT * FROM clipboard_items WHERE isRecent = 0 ORDER BY updatedAt DESC, createdAt DESC, id DESC")
    suspend fun getAllPermanentItemsList(): List<ClipboardItem>

    @Query(
        "SELECT * FROM clipboard_items " +
            "WHERE isRecent = 0 " +
            "AND ((:groupId IS NULL AND groupId IS NULL) OR groupId = :groupId) " +
            "ORDER BY updatedAt DESC, createdAt DESC, id DESC"
    )
    fun getPermanentItemsByGroupId(groupId: String?): Flow<List<ClipboardItem>>

    @Query(
        "SELECT * FROM clipboard_items " +
            "WHERE isRecent = 0 " +
            "AND ((:groupId IS NULL AND groupId IS NULL) OR groupId = :groupId) " +
            "ORDER BY updatedAt DESC, createdAt DESC, id DESC"
    )
    suspend fun getPermanentItemsListByGroupId(groupId: String?): List<ClipboardItem>

    @Query("SELECT * FROM clipboard_items ORDER BY updatedAt DESC, createdAt DESC, id DESC")
    fun getAllItems(): Flow<List<ClipboardItem>>

    @Query("SELECT * FROM clipboard_items ORDER BY updatedAt DESC, createdAt DESC, id DESC")
    suspend fun getAllItemsList(): List<ClipboardItem>

    @Query("SELECT * FROM clipboard_items WHERE id = :id")
    suspend fun getItemById(id: String): ClipboardItem?

    @Query("SELECT storageName FROM clipboard_items WHERE storageName IS NOT NULL AND TRIM(storageName) != ''")
    suspend fun getAllStorageNames(): List<String>

    @Query(
        "SELECT storageName FROM clipboard_items " +
            "WHERE isRecent = 1 AND updatedAt < :cutoffMillis " +
            "AND storageName IS NOT NULL AND TRIM(storageName) != ''"
    )
    suspend fun getExpiredRecentStorageNames(cutoffMillis: Long): List<String>

    @Query(
        "SELECT storageName FROM clipboard_items " +
            "WHERE isRecent = 1 " +
            "AND storageName IS NOT NULL AND TRIM(storageName) != '' " +
            "AND id NOT IN (" +
            "SELECT id FROM clipboard_items WHERE isRecent = 1 ORDER BY updatedAt DESC, createdAt DESC, id DESC LIMIT :maxCount" +
            ")"
    )
    suspend fun getOutOfLimitRecentStorageNames(maxCount: Int): List<String>

    @Query(
        "SELECT storageName FROM clipboard_items " +
            "WHERE isRecent = 1 " +
            "AND (LOWER(mimeType) LIKE 'image/%' AND storageName IS NOT NULL AND TRIM(storageName) != '') " +
            "AND id NOT IN (" +
            "SELECT id FROM clipboard_items " +
            "WHERE isRecent = 1 " +
            "AND (LOWER(mimeType) LIKE 'image/%' AND storageName IS NOT NULL AND TRIM(storageName) != '') " +
            "ORDER BY updatedAt DESC, createdAt DESC, id DESC LIMIT :maxCount" +
            ")"
    )
    suspend fun getOutOfLimitRecentImageStorageNames(maxCount: Int): List<String>

    @Query(
        "SELECT storageName FROM clipboard_items " +
            "WHERE isRecent = 1 AND storageName IS NOT NULL AND TRIM(storageName) != ''"
    )
    suspend fun getAllRecentStorageNames(): List<String>

    @Query("SELECT * FROM clipboard_items WHERE isRecent = 1 AND contentHash = :contentHash ORDER BY updatedAt DESC, createdAt DESC, id DESC LIMIT 1")
    suspend fun findRecentByHash(contentHash: String): ClipboardItem?

    @Query("SELECT * FROM clipboard_items WHERE isRecent = 1 AND contentHash = :contentHash ORDER BY updatedAt DESC, createdAt DESC, id DESC")
    suspend fun findAllRecentByHash(contentHash: String): List<ClipboardItem>

    @Query("SELECT COUNT(*) FROM clipboard_items WHERE isRecent = 1")
    suspend fun countRecentItems(): Int

    @Query(
        "SELECT COUNT(*) FROM clipboard_items " +
            "WHERE isRecent = 1 " +
            "AND NOT (LOWER(mimeType) LIKE 'image/%' AND storageName IS NOT NULL AND TRIM(storageName) != '')"
    )
    suspend fun countRecentTextItems(): Int

    @Query(
        "SELECT COUNT(*) FROM clipboard_items " +
            "WHERE isRecent = 1 " +
            "AND (LOWER(mimeType) LIKE 'image/%' AND storageName IS NOT NULL AND TRIM(storageName) != '')"
    )
    suspend fun countRecentImageItems(): Int

    @Query("SELECT COUNT(*) FROM clipboard_items WHERE isRecent = 0 AND groupId = :groupId")
    suspend fun countPermanentItemsByGroup(groupId: String): Int

    @Query("SELECT COUNT(*) FROM clipboard_items WHERE groupId = :groupId")
    suspend fun countItemsByGroup(groupId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertItem(item: ClipboardItem)

    @Update
    suspend fun updateItem(item: ClipboardItem)

    @Query("DELETE FROM clipboard_items WHERE id = :id")
    suspend fun deleteItemById(id: String)

    @Query("DELETE FROM clipboard_items WHERE id IN (:ids)")
    suspend fun deleteItemsByIds(ids: List<String>): Int

    @Query("DELETE FROM clipboard_items WHERE groupId = :groupId")
    suspend fun deleteItemsByGroupId(groupId: String): Int

    @Query("DELETE FROM clipboard_items WHERE groupId IN (:groupIds)")
    suspend fun deleteItemsByGroupIds(groupIds: List<String>): Int

    @Query("DELETE FROM clipboard_items WHERE isRecent = 1 AND updatedAt < :cutoffMillis")
    suspend fun deleteExpiredRecentItems(cutoffMillis: Long): Int

    @Query(
        "DELETE FROM clipboard_items " +
            "WHERE isRecent = 1 " +
            "AND id NOT IN (" +
            "SELECT id FROM clipboard_items WHERE isRecent = 1 ORDER BY updatedAt DESC, createdAt DESC, id DESC LIMIT :maxCount" +
            ")"
    )
    suspend fun trimRecentItemsToLimit(maxCount: Int): Int

    @Query(
        "DELETE FROM clipboard_items " +
            "WHERE isRecent = 1 " +
            "AND NOT (LOWER(mimeType) LIKE 'image/%' AND storageName IS NOT NULL AND TRIM(storageName) != '') " +
            "AND id NOT IN (" +
            "SELECT id FROM clipboard_items " +
            "WHERE isRecent = 1 " +
            "AND NOT (LOWER(mimeType) LIKE 'image/%' AND storageName IS NOT NULL AND TRIM(storageName) != '') " +
            "ORDER BY updatedAt DESC, createdAt DESC, id DESC LIMIT :maxCount" +
            ")"
    )
    suspend fun trimRecentTextItemsToLimit(maxCount: Int): Int

    @Query(
        "DELETE FROM clipboard_items " +
            "WHERE isRecent = 1 " +
            "AND (LOWER(mimeType) LIKE 'image/%' AND storageName IS NOT NULL AND TRIM(storageName) != '') " +
            "AND id NOT IN (" +
            "SELECT id FROM clipboard_items " +
            "WHERE isRecent = 1 " +
            "AND (LOWER(mimeType) LIKE 'image/%' AND storageName IS NOT NULL AND TRIM(storageName) != '') " +
            "ORDER BY updatedAt DESC, createdAt DESC, id DESC LIMIT :maxCount" +
            ")"
    )
    suspend fun trimRecentImageItemsToLimit(maxCount: Int): Int

    @Query("DELETE FROM clipboard_items WHERE isRecent = 1")
    suspend fun clearRecentItems(): Int

    @Query("DELETE FROM clipboard_items")
    suspend fun clearAllItems()

    @Transaction
    suspend fun deleteGroupsAndItemsCascade(groupIds: List<String>): Int {
        if (groupIds.isEmpty()) return 0
        var deletedItems = 0
        for (chunk in groupIds.chunked(500)) {
            deletedItems += deleteItemsByGroupIds(chunk)
        }
        for (chunk in groupIds.chunked(500)) {
            deleteGroupsByIds(chunk)
        }
        return deletedItems
    }
}
