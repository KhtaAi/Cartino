package com.example.util

import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import com.example.data.local.CartinoDatabase
import com.example.data.local.ClipboardDao
import com.example.data.model.ClipboardGroup
import com.example.data.model.ClipboardItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

data class ClipboardCascadeStats(
    val groupCount: Int,
    val itemCount: Int
)

data class ClipboardCascadeDeleteResult(
    val deletedGroupCount: Int,
    val deletedItemCount: Int
)

object ClipboardVaultManager {

    const val PREFS_NAME = "cartino_prefs"
    const val PREF_CAPTURE_IN_APP_COPIES = "clipboard_capture_in_app_copies"
    const val PREF_READ_SYSTEM_CLIPBOARD_ON_OPEN = "clipboard_read_system_on_open"
    const val PREF_RECENT_MAX_COUNT = "clipboard_recent_max_count"
    const val PREF_RECENT_TTL_HOURS = "clipboard_recent_ttl_hours"

    const val DEFAULT_CAPTURE_IN_APP_COPIES = true
    const val DEFAULT_READ_SYSTEM_CLIPBOARD_ON_OPEN = false
    const val DEFAULT_RECENT_MAX_COUNT = 25
    const val DEFAULT_RECENT_TTL_HOURS = 24
    const val MAX_CONTENT_LENGTH = 4000
    const val HOUR_MILLIS = 3_600_000L

    private val clipboardMutex = Mutex()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeAsyncJobs = ConcurrentHashMap.newKeySet<Job>()

    private fun launchTrackedIo(block: suspend CoroutineScope.() -> Unit): Job {
        val job = ioScope.launch(start = CoroutineStart.LAZY, block = block)
        activeAsyncJobs.add(job)
        job.invokeOnCompletion { activeAsyncJobs.remove(job) }
        job.start()
        return job
    }

    internal suspend fun awaitPendingJobsForTesting() {
        while (true) {
            val pending = activeAsyncJobs.toList()
            if (pending.isEmpty()) break
            pending.forEach { it.join() }
        }
    }

    private fun prefs(context: Context): SharedPreferences {
        return context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private fun dao(context: Context): ClipboardDao {
        return CartinoDatabase.getDatabase(context.applicationContext).clipboardDao()
    }

    // ==========================================
    // Preferences
    // ==========================================

    fun isInAppCopyCaptureEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(PREF_CAPTURE_IN_APP_COPIES, DEFAULT_CAPTURE_IN_APP_COPIES)
    }

    fun setInAppCopyCaptureEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(PREF_CAPTURE_IN_APP_COPIES, enabled).apply()
    }

    fun isReadSystemClipboardOnOpenEnabled(context: Context): Boolean {
        return prefs(context).getBoolean(
            PREF_READ_SYSTEM_CLIPBOARD_ON_OPEN,
            DEFAULT_READ_SYSTEM_CLIPBOARD_ON_OPEN
        )
    }

    fun setReadSystemClipboardOnOpenEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(PREF_READ_SYSTEM_CLIPBOARD_ON_OPEN, enabled).apply()
    }

    fun getRecentMaxCount(context: Context): Int {
        val stored = prefs(context).getInt(PREF_RECENT_MAX_COUNT, DEFAULT_RECENT_MAX_COUNT)
        return if (stored >= 1) stored else DEFAULT_RECENT_MAX_COUNT
    }

    fun setRecentMaxCount(context: Context, maxCount: Int) {
        val valid = maxCount.coerceAtLeast(1)
        prefs(context).edit().putInt(PREF_RECENT_MAX_COUNT, valid).apply()
    }

    fun getRecentTtlHours(context: Context): Int {
        val stored = prefs(context).getInt(PREF_RECENT_TTL_HOURS, DEFAULT_RECENT_TTL_HOURS)
        return stored.coerceAtLeast(0)
    }

    fun setRecentTtlHours(context: Context, ttlHours: Int) {
        val valid = ttlHours.coerceAtLeast(0)
        prefs(context).edit().putInt(PREF_RECENT_TTL_HOURS, valid).apply()
    }

    // ==========================================
    // Recent Copy Recording, Dedupe, Cap & TTL
    // ==========================================

    fun recordCopyAsync(
        context: Context,
        content: String,
        name: String = "",
        direction: Int = ClipboardItem.DIRECTION_AUTO,
        isSensitive: Boolean = false,
        respectInAppCapturePref: Boolean = true,
        nowMillis: Long = System.currentTimeMillis(),
        onComplete: ((ClipboardItem?) -> Unit)? = null
    ): Job? {
        val appContext = context.applicationContext
        if (content.isBlank() || content.length > MAX_CONTENT_LENGTH) {
            onComplete?.invoke(null)
            return null
        }
        if (respectInAppCapturePref && !isInAppCopyCaptureEnabled(appContext)) {
            onComplete?.invoke(null)
            return null
        }
        return launchTrackedIo {
            val saved = runCatching {
                recordCopy(
                    context = appContext,
                    content = content,
                    name = name,
                    direction = direction,
                    isSensitive = isSensitive,
                    respectInAppCapturePref = respectInAppCapturePref,
                    nowMillis = nowMillis
                )
            }.getOrNull()
            onComplete?.invoke(saved)
        }
    }

    fun recordCopyAsync(
        dao: ClipboardDao,
        content: String,
        name: String = "",
        direction: Int = ClipboardItem.DIRECTION_AUTO,
        isSensitive: Boolean = false,
        maxRecentCount: Int = DEFAULT_RECENT_MAX_COUNT,
        ttlHours: Int = DEFAULT_RECENT_TTL_HOURS,
        nowMillis: Long = System.currentTimeMillis(),
        onComplete: ((ClipboardItem?) -> Unit)? = null
    ): Job? {
        if (content.isBlank() || content.length > MAX_CONTENT_LENGTH) {
            onComplete?.invoke(null)
            return null
        }
        return launchTrackedIo {
            val saved = runCatching {
                recordCopy(
                    dao = dao,
                    content = content,
                    name = name,
                    direction = direction,
                    isSensitive = isSensitive,
                    maxRecentCount = maxRecentCount,
                    ttlHours = ttlHours,
                    nowMillis = nowMillis
                )
            }.getOrNull()
            onComplete?.invoke(saved)
        }
    }

    suspend fun recordCopy(
        context: Context,
        content: String,
        name: String = "",
        direction: Int = ClipboardItem.DIRECTION_AUTO,
        isSensitive: Boolean = false,
        respectInAppCapturePref: Boolean = true,
        nowMillis: Long = System.currentTimeMillis()
    ): ClipboardItem? {
        if (content.isBlank() || content.length > MAX_CONTENT_LENGTH) {
            return null
        }
        if (respectInAppCapturePref && !isInAppCopyCaptureEnabled(context)) {
            return null
        }
        return recordCopy(
            dao = dao(context),
            content = content,
            name = name,
            direction = direction,
            isSensitive = isSensitive,
            maxRecentCount = getRecentMaxCount(context),
            ttlHours = getRecentTtlHours(context),
            nowMillis = nowMillis
        )
    }

    suspend fun recordCopy(
        dao: ClipboardDao,
        content: String,
        name: String = "",
        direction: Int = ClipboardItem.DIRECTION_AUTO,
        isSensitive: Boolean = false,
        maxRecentCount: Int = DEFAULT_RECENT_MAX_COUNT,
        ttlHours: Int = DEFAULT_RECENT_TTL_HOURS,
        nowMillis: Long = System.currentTimeMillis()
    ): ClipboardItem? = clipboardMutex.withLock {
        if (content.isBlank() || content.length > MAX_CONTENT_LENGTH) return@withLock null

        val hash = ClipboardItem.computeContentHash(content)
        val encryptedContent = SecurityManager.encryptField(content)
        val existingRecents = dao.findAllRecentByHash(hash)

        val savedItem = if (existingRecents.isNotEmpty()) {
            val primary = existingRecents.first()
            if (existingRecents.size > 1) {
                dao.deleteItemsByIds(existingRecents.drop(1).map { it.id })
            }
            val updated = primary.copy(
                name = if (name.isNotBlank()) name else primary.name,
                content = encryptedContent,
                direction = if (direction != ClipboardItem.DIRECTION_AUTO) direction else primary.direction,
                isSensitive = primary.isSensitive || isSensitive,
                isRecent = true,
                contentHash = hash,
                updatedAt = nowMillis
            )
            dao.updateItem(updated)
            updated
        } else {
            val inserted = ClipboardItem(
                groupId = null,
                name = name,
                content = encryptedContent,
                direction = direction,
                isSensitive = isSensitive,
                isRecent = true,
                contentHash = hash,
                createdAt = nowMillis,
                updatedAt = nowMillis
            )
            dao.insertItem(inserted)
            inserted
        }

        val safeMaxCount = maxRecentCount.coerceAtLeast(1)
        dao.trimRecentItemsToLimit(safeMaxCount)

        if (ttlHours > 0) {
            val cutoffMillis = nowMillis - ttlHours.toLong() * HOUR_MILLIS
            dao.deleteExpiredRecentItems(cutoffMillis)
        }

        savedItem.copy(content = content)
    }

    fun readSystemClipboardText(context: Context): String? {
        return runCatching {
            val clipboard = context.applicationContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.primaryClip
                ?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)
                ?.text
                ?.toString()
        }.getOrNull()
    }

    fun onAppResumedUnlocked(
        context: Context,
        nowMillis: Long = System.currentTimeMillis()
    ): Job {
        val appContext = context.applicationContext
        val shouldReadSystem = isReadSystemClipboardOnOpenEnabled(appContext)
        val clipText = if (shouldReadSystem) readSystemClipboardText(appContext) else null

        return launchTrackedIo {
            val databaseDao = dao(appContext)
            if (clipText != null && clipText.isNotBlank() && clipText.length <= MAX_CONTENT_LENGTH) {
                val latestRecent = databaseDao.getRecentItemsList().firstOrNull()
                val clipHash = ClipboardItem.computeContentHash(clipText)
                if (latestRecent?.contentHash != clipHash) {
                    recordCopyAsync(
                        context = appContext,
                        content = clipText,
                        respectInAppCapturePref = false,
                        nowMillis = nowMillis
                    )?.join()
                }
            }
            sweepExpiredRecent(
                dao = databaseDao,
                ttlHours = getRecentTtlHours(appContext),
                nowMillis = nowMillis
            )
        }
    }

    suspend fun sweepExpiredRecent(
        context: Context,
        nowMillis: Long = System.currentTimeMillis()
    ): Int {
        return sweepExpiredRecent(
            dao = dao(context),
            ttlHours = getRecentTtlHours(context),
            nowMillis = nowMillis
        )
    }

    suspend fun sweepExpiredRecent(
        dao: ClipboardDao,
        ttlHours: Int = DEFAULT_RECENT_TTL_HOURS,
        nowMillis: Long = System.currentTimeMillis()
    ): Int = clipboardMutex.withLock {
        if (ttlHours <= 0) return@withLock 0
        val cutoffMillis = nowMillis - ttlHours.toLong() * HOUR_MILLIS
        dao.deleteExpiredRecentItems(cutoffMillis)
    }

    suspend fun enforceRecentLimit(
        context: Context,
        maxRecentCount: Int = getRecentMaxCount(context)
    ): Int {
        return enforceRecentLimit(dao = dao(context), maxRecentCount = maxRecentCount)
    }

    suspend fun enforceRecentLimit(
        dao: ClipboardDao,
        maxRecentCount: Int = DEFAULT_RECENT_MAX_COUNT
    ): Int = clipboardMutex.withLock {
        dao.trimRecentItemsToLimit(maxRecentCount.coerceAtLeast(1))
    }

    // ==========================================
    // Permanent Conversion & Storage
    // ==========================================

    suspend fun savePermanent(
        context: Context,
        itemId: String,
        groupId: String?,
        name: String? = null,
        direction: Int? = null,
        isSensitive: Boolean? = null,
        nowMillis: Long = System.currentTimeMillis()
    ): ClipboardItem? {
        return savePermanent(
            dao = dao(context),
            itemId = itemId,
            groupId = groupId,
            name = name,
            direction = direction,
            isSensitive = isSensitive,
            nowMillis = nowMillis
        )
    }

    suspend fun savePermanent(
        dao: ClipboardDao,
        itemId: String,
        groupId: String?,
        name: String? = null,
        direction: Int? = null,
        isSensitive: Boolean? = null,
        nowMillis: Long = System.currentTimeMillis()
    ): ClipboardItem? = clipboardMutex.withLock {
        val existing = dao.getItemById(itemId) ?: return@withLock null
        val plainContent = SecurityManager.decryptField(existing.content)
        val encryptedContent = SecurityManager.encryptField(plainContent)
        val resolvedHash = if (existing.contentHash.isNotBlank()) {
            existing.contentHash
        } else {
            ClipboardItem.computeContentHash(plainContent)
        }
        val updated = existing.copy(
            groupId = groupId,
            name = name ?: existing.name,
            content = encryptedContent,
            direction = direction ?: existing.direction,
            isSensitive = isSensitive ?: existing.isSensitive,
            isRecent = false,
            contentHash = resolvedHash,
            updatedAt = nowMillis
        )
        dao.updateItem(updated)
        updated.copy(content = plainContent)
    }

    suspend fun savePermanentItem(
        context: Context,
        content: String,
        groupId: String?,
        name: String = "",
        direction: Int = ClipboardItem.DIRECTION_AUTO,
        isSensitive: Boolean = false,
        nowMillis: Long = System.currentTimeMillis()
    ): ClipboardItem? {
        return savePermanentItem(
            dao = dao(context),
            content = content,
            groupId = groupId,
            name = name,
            direction = direction,
            isSensitive = isSensitive,
            nowMillis = nowMillis
        )
    }

    suspend fun savePermanentItem(
        dao: ClipboardDao,
        content: String,
        groupId: String?,
        name: String = "",
        direction: Int = ClipboardItem.DIRECTION_AUTO,
        isSensitive: Boolean = false,
        nowMillis: Long = System.currentTimeMillis()
    ): ClipboardItem? = clipboardMutex.withLock {
        if (content.isBlank()) return@withLock null
        val hash = ClipboardItem.computeContentHash(content)
        val encryptedContent = SecurityManager.encryptField(content)
        val item = ClipboardItem(
            groupId = groupId,
            name = name,
            content = encryptedContent,
            direction = direction,
            isSensitive = isSensitive,
            isRecent = false,
            contentHash = hash,
            createdAt = nowMillis,
            updatedAt = nowMillis
        )
        dao.insertItem(item)
        item.copy(content = content)
    }

    // ==========================================
    // Decrypted Reactive Reads
    // ==========================================

    fun observeRecentItems(context: Context): Flow<List<ClipboardItem>> {
        return observeRecentItems(dao(context))
    }

    fun observeRecentItems(dao: ClipboardDao): Flow<List<ClipboardItem>> {
        return dao.getRecentItems().map { items -> items.map { it.decrypted() } }
    }

    fun observePermanentItems(context: Context): Flow<List<ClipboardItem>> {
        return observePermanentItems(dao(context))
    }

    fun observePermanentItems(dao: ClipboardDao): Flow<List<ClipboardItem>> {
        return dao.getAllPermanentItems().map { items -> items.map { it.decrypted() } }
    }

    fun observePermanentItemsByGroup(context: Context, groupId: String?): Flow<List<ClipboardItem>> {
        return observePermanentItemsByGroup(dao(context), groupId)
    }

    fun observePermanentItemsByGroup(dao: ClipboardDao, groupId: String?): Flow<List<ClipboardItem>> {
        return dao.getPermanentItemsByGroupId(groupId).map { items -> items.map { it.decrypted() } }
    }

    fun observeAllGroups(context: Context): Flow<List<ClipboardGroup>> {
        return observeAllGroups(dao(context))
    }

    fun observeAllGroups(dao: ClipboardDao): Flow<List<ClipboardGroup>> {
        return dao.getAllGroups()
    }

    suspend fun getDecryptedItemById(context: Context, id: String): ClipboardItem? {
        return getDecryptedItemById(dao(context), id)
    }

    suspend fun getDecryptedItemById(dao: ClipboardDao, id: String): ClipboardItem? {
        return dao.getItemById(id)?.decrypted()
    }

    // ==========================================
    // Recursive Group Cascade Counting & Deletion
    // ==========================================

    fun collectGroupSubtreeIds(
        allGroups: List<ClipboardGroup>,
        rootGroupId: String
    ): List<String> {
        if (allGroups.none { it.id == rootGroupId }) return emptyList()
        val childrenByParent = allGroups.groupBy { it.parentGroupId }
        val visited = linkedSetOf<String>()

        fun dfs(currentId: String) {
            if (!visited.add(currentId)) return
            val children = childrenByParent[currentId].orEmpty()
            for (child in children) {
                dfs(child.id)
            }
        }

        dfs(rootGroupId)
        return visited.toList()
    }

    suspend fun countGroupCascadeStats(
        context: Context,
        groupId: String
    ): ClipboardCascadeStats {
        return countGroupCascadeStats(dao(context), groupId)
    }

    suspend fun countGroupCascadeStats(
        dao: ClipboardDao,
        groupId: String
    ): ClipboardCascadeStats {
        val allGroups = dao.getAllGroupsList()
        val subtreeIds = collectGroupSubtreeIds(allGroups, groupId)
        if (subtreeIds.isEmpty()) return ClipboardCascadeStats(groupCount = 0, itemCount = 0)
        var itemCount = 0
        for (id in subtreeIds) {
            itemCount += dao.countItemsByGroup(id)
        }
        return ClipboardCascadeStats(
            groupCount = subtreeIds.size,
            itemCount = itemCount
        )
    }

    suspend fun deleteGroupCascade(
        context: Context,
        groupId: String
    ): ClipboardCascadeDeleteResult {
        return deleteGroupCascade(dao(context), groupId)
    }

    suspend fun deleteGroupCascade(
        dao: ClipboardDao,
        groupId: String
    ): ClipboardCascadeDeleteResult = clipboardMutex.withLock {
        val allGroups = dao.getAllGroupsList()
        val subtreeIds = collectGroupSubtreeIds(allGroups, groupId)
        if (subtreeIds.isEmpty()) {
            return@withLock ClipboardCascadeDeleteResult(deletedGroupCount = 0, deletedItemCount = 0)
        }
        val deletedItems = dao.deleteGroupsAndItemsCascade(subtreeIds)
        ClipboardCascadeDeleteResult(
            deletedGroupCount = subtreeIds.size,
            deletedItemCount = deletedItems
        )
    }
}
