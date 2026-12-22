package com.example.util

import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.webkit.MimeTypeMap
import com.example.data.local.CartinoDatabase
import com.example.data.local.ClipboardDao
import com.example.data.model.ClipboardGroup
import com.example.data.model.ClipboardItem
import com.example.shizuku.ClipboardMonitorPolicy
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
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.io.IOException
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
    const val DEFAULT_READ_SYSTEM_CLIPBOARD_ON_OPEN = true
    const val DEFAULT_RECENT_MAX_COUNT = 25
    const val DEFAULT_RECENT_TTL_HOURS = 24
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

    internal fun launchTrackedMonitorIo(block: suspend CoroutineScope.() -> Unit): Job {
        return launchTrackedIo(block)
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
        if (content.isBlank()) {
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
        if (content.isBlank()) {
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
        if (content.isBlank()) {
            return null
        }
        val appContext = context.applicationContext
        if (respectInAppCapturePref && !isInAppCopyCaptureEnabled(appContext)) {
            return null
        }
        return recordCopyLocked(
            appContext = appContext,
            dao = dao(appContext),
            content = content,
            name = name,
            direction = direction,
            isSensitive = isSensitive,
            maxRecentCount = getRecentMaxCount(appContext),
            ttlHours = getRecentTtlHours(appContext),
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
    ): ClipboardItem? = recordCopyLocked(
        appContext = null,
        dao = dao,
        content = content,
        name = name,
        direction = direction,
        isSensitive = isSensitive,
        maxRecentCount = maxRecentCount,
        ttlHours = ttlHours,
        nowMillis = nowMillis
    )

    private suspend fun recordCopyLocked(
        appContext: Context?,
        dao: ClipboardDao,
        content: String,
        name: String,
        direction: Int,
        isSensitive: Boolean,
        maxRecentCount: Int,
        ttlHours: Int,
        nowMillis: Long
    ): ClipboardItem? = clipboardMutex.withLock {
        if (content.isBlank()) return@withLock null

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
        trimRecentToLimitLocked(appContext, dao, safeMaxCount)

        if (ttlHours > 0) {
            sweepExpiredRecentLocked(appContext, dao, ttlHours, nowMillis)
        }

        savedItem.copy(content = content)
    }

    fun recordImageCopyAsync(
        context: Context,
        uri: Uri,
        name: String = "",
        isSensitive: Boolean = false,
        respectInAppCapturePref: Boolean = true,
        maxImageBytes: Long = ClipboardMediaStorage.MAX_IMAGE_BYTES,
        nowMillis: Long = System.currentTimeMillis(),
        onComplete: ((ClipboardItem?) -> Unit)? = null
    ): Job? {
        val appContext = context.applicationContext
        if (respectInAppCapturePref && !isInAppCopyCaptureEnabled(appContext)) {
            onComplete?.invoke(null)
            return null
        }
        return launchTrackedIo {
            val saved = runCatching {
                recordImageCopy(
                    context = appContext,
                    uri = uri,
                    name = name,
                    isSensitive = isSensitive,
                    respectInAppCapturePref = respectInAppCapturePref,
                    maxImageBytes = maxImageBytes,
                    nowMillis = nowMillis
                )
            }.getOrNull()
            onComplete?.invoke(saved)
        }
    }

    fun recordImageCopyAsync(
        context: Context,
        storageName: String,
        mimeType: String,
        sizeBytes: Long,
        sha256: String,
        name: String = "",
        isSensitive: Boolean = false,
        respectInAppCapturePref: Boolean = false,
        nowMillis: Long = System.currentTimeMillis(),
        onComplete: ((ClipboardItem?) -> Unit)? = null
    ): Job? {
        val appContext = context.applicationContext
        if (storageName.isBlank() || sha256.isBlank() || sizeBytes <= 0L) {
            onComplete?.invoke(null)
            return null
        }
        if (respectInAppCapturePref && !isInAppCopyCaptureEnabled(appContext)) {
            onComplete?.invoke(null)
            return null
        }
        return launchTrackedIo {
            val saved = runCatching {
                recordPreImportedImageCopy(
                    context = appContext,
                    storageName = storageName,
                    mimeType = mimeType,
                    sizeBytes = sizeBytes,
                    sha256 = sha256,
                    name = name,
                    isSensitive = isSensitive,
                    respectInAppCapturePref = respectInAppCapturePref,
                    nowMillis = nowMillis
                )
            }.getOrNull()
            onComplete?.invoke(saved)
        }
    }

    suspend fun recordPreImportedImageCopy(
        context: Context,
        storageName: String,
        mimeType: String,
        sizeBytes: Long,
        sha256: String,
        name: String = "",
        isSensitive: Boolean = false,
        respectInAppCapturePref: Boolean = false,
        nowMillis: Long = System.currentTimeMillis()
    ): ClipboardItem? = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        if (storageName.isBlank() || sha256.isBlank() || sizeBytes <= 0L) {
            return@withContext null
        }
        if (respectInAppCapturePref && !isInAppCopyCaptureEnabled(appContext)) {
            return@withContext null
        }
        val databaseDao = dao(appContext)
        clipboardMutex.withLock {
            val resolvedMimeType = resolveImageMimeType(mimeType, null)
            val imported = ClipboardMediaImportResult(
                storageName = storageName,
                sizeBytes = sizeBytes,
                sha256 = sha256,
                mimeType = resolvedMimeType
            )
            persistRecordedImageLocked(
                appContext = appContext,
                dao = databaseDao,
                imported = imported,
                resolvedMimeType = resolvedMimeType,
                name = name,
                isSensitive = isSensitive,
                maxRecentCount = getRecentMaxCount(appContext),
                ttlHours = getRecentTtlHours(appContext),
                nowMillis = nowMillis
            )
        }
    }

    suspend fun recordImageCopy(
        context: Context,
        uri: Uri,
        name: String = "",
        isSensitive: Boolean = false,
        respectInAppCapturePref: Boolean = true,
        maxImageBytes: Long = ClipboardMediaStorage.MAX_IMAGE_BYTES,
        nowMillis: Long = System.currentTimeMillis()
    ): ClipboardItem? = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        if (respectInAppCapturePref && !isInAppCopyCaptureEnabled(appContext)) {
            return@withContext null
        }
        val databaseDao = dao(appContext)
        clipboardMutex.withLock {
            val imported = ClipboardMediaStorage.importFromUri(
                context = appContext,
                uri = uri,
                maxImageBytes = maxImageBytes
            )
            if (imported.sizeBytes <= 0L) {
                runCatching { ClipboardMediaStorage.delete(appContext, imported.storageName) }
                return@withLock null
            }
            val resolvedMimeType = resolveImageMimeType(imported.mimeType, uri)
            persistRecordedImageLocked(
                appContext = appContext,
                dao = databaseDao,
                imported = imported,
                resolvedMimeType = resolvedMimeType,
                name = name,
                isSensitive = isSensitive,
                maxRecentCount = getRecentMaxCount(appContext),
                ttlHours = getRecentTtlHours(appContext),
                nowMillis = nowMillis
            )
        }
    }

    suspend fun recordImageCopyFromBytes(
        context: Context,
        bytes: ByteArray,
        mimeType: String = "image/png",
        name: String = "",
        isSensitive: Boolean = false,
        respectInAppCapturePref: Boolean = true,
        maxImageBytes: Long = ClipboardMediaStorage.MAX_IMAGE_BYTES,
        nowMillis: Long = System.currentTimeMillis()
    ): ClipboardItem? = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        if (respectInAppCapturePref && !isInAppCopyCaptureEnabled(appContext)) {
            return@withContext null
        }
        if (bytes.isEmpty()) {
            return@withContext null
        }
        val databaseDao = dao(appContext)
        clipboardMutex.withLock {
            val resolvedMimeType = resolveImageMimeType(mimeType, null)
            val imported = ClipboardMediaStorage.importFromBytes(
                context = appContext,
                bytes = bytes,
                mimeType = resolvedMimeType,
                maxImageBytes = maxImageBytes
            )
            persistRecordedImageLocked(
                appContext = appContext,
                dao = databaseDao,
                imported = imported,
                resolvedMimeType = resolvedMimeType,
                name = name,
                isSensitive = isSensitive,
                maxRecentCount = getRecentMaxCount(appContext),
                ttlHours = getRecentTtlHours(appContext),
                nowMillis = nowMillis
            )
        }
    }

    private suspend fun persistRecordedImageLocked(
        appContext: Context,
        dao: ClipboardDao,
        imported: ClipboardMediaImportResult,
        resolvedMimeType: String,
        name: String,
        isSensitive: Boolean,
        maxRecentCount: Int,
        ttlHours: Int,
        nowMillis: Long
    ): ClipboardItem {
        val candidateMediaToDelete = linkedSetOf<String>()
        val savedItem = try {
            val existingRecents = dao.findAllRecentByHash(imported.sha256)
            if (existingRecents.isNotEmpty()) {
                val primary = existingRecents.first()
                val extraRows = existingRecents.drop(1)
                if (extraRows.isNotEmpty()) {
                    extraRows.mapNotNull { it.storageName?.takeIf(String::isNotBlank) }
                        .forEach { candidateMediaToDelete.add(it) }
                    dao.deleteItemsByIds(extraRows.map { it.id })
                }
                val existingStorageName = primary.storageName?.takeIf { it.isNotBlank() }
                val keepExistingFile = existingStorageName != null &&
                    ClipboardMediaStorage.exists(appContext, existingStorageName)
                val chosenStorageName = if (keepExistingFile) {
                    candidateMediaToDelete.add(imported.storageName)
                    existingStorageName!!
                } else {
                    if (existingStorageName != null) {
                        candidateMediaToDelete.add(existingStorageName)
                    }
                    imported.storageName
                }
                val updated = primary.copy(
                    name = if (name.isNotBlank()) name else primary.name,
                    content = "",
                    direction = ClipboardItem.DIRECTION_AUTO,
                    isSensitive = primary.isSensitive || isSensitive,
                    isRecent = true,
                    contentHash = imported.sha256,
                    updatedAt = nowMillis,
                    mimeType = if (primary.mimeType.startsWith("image/", ignoreCase = true)) {
                        primary.mimeType
                    } else {
                        resolvedMimeType
                    },
                    storageName = chosenStorageName,
                    sizeBytes = if (keepExistingFile && primary.sizeBytes > 0L) {
                        primary.sizeBytes
                    } else {
                        imported.sizeBytes
                    },
                    sha256 = imported.sha256
                )
                dao.updateItem(updated)
                updated
            } else {
                val inserted = ClipboardItem(
                    groupId = null,
                    name = name,
                    content = "",
                    direction = ClipboardItem.DIRECTION_AUTO,
                    isSensitive = isSensitive,
                    isRecent = true,
                    contentHash = imported.sha256,
                    createdAt = nowMillis,
                    updatedAt = nowMillis,
                    mimeType = resolvedMimeType,
                    storageName = imported.storageName,
                    sizeBytes = imported.sizeBytes,
                    sha256 = imported.sha256
                )
                dao.insertItem(inserted)
                inserted
            }
        } catch (t: Throwable) {
            runCatching { ClipboardMediaStorage.delete(appContext, imported.storageName) }
            throw t
        }

        val safeMaxCount = maxRecentCount.coerceAtLeast(1)
        trimRecentToLimitLocked(appContext, dao, safeMaxCount)
        if (ttlHours > 0) {
            sweepExpiredRecentLocked(appContext, dao, ttlHours, nowMillis)
        }
        deleteMediaFilesIfUnreferenced(appContext, dao, candidateMediaToDelete)
        return savedItem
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

    private fun shouldReadSystemClipboardOnOpen(context: Context): Boolean {
        return isReadSystemClipboardOnOpenEnabled(context)
    }

    fun onAppResumedUnlocked(
        context: Context,
        nowMillis: Long = System.currentTimeMillis()
    ): Job {
        val appContext = context.applicationContext
        val shouldReadSystem = shouldReadSystemClipboardOnOpen(appContext)
        val clipText = if (shouldReadSystem) readSystemClipboardText(appContext) else null

        return launchTrackedIo {
            val databaseDao = dao(appContext)
            if (clipText != null && clipText.isNotBlank()) {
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
                context = appContext,
                nowMillis = nowMillis
            )
            enforceRecentLimit(
                context = appContext
            )
        }
    }

    fun onAppResumedUnlockedForImage(
        context: Context,
        nowMillis: Long = System.currentTimeMillis()
    ): Job {
        val appContext = context.applicationContext
        val pending = ClipboardMonitorService.getPendingImageClip(appContext)
        val shouldReadSystem = shouldReadSystemClipboardOnOpen(appContext) || pending != null
        val clipData = if (shouldReadSystem) {
            runCatching {
                val clipboard = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.primaryClip
            }.getOrNull()
        } else {
            null
        }
        val clipImageIndex = ClipboardMonitorPolicy.chooseImageItemIndex(clipData)
        val clipUri = if (clipData != null && clipImageIndex >= 0 && clipImageIndex < clipData.itemCount) {
            clipData.getItemAt(clipImageIndex)?.uri
        } else {
            null
        }
        val clipMime = if (clipUri != null) {
            val resolverMime = runCatching { appContext.contentResolver.getType(clipUri) }.getOrNull()
            val policyMime = ClipboardMonitorPolicy.extractMimeType(clipData)
            when {
                ClipboardMonitorPolicy.isSupportedImageMime(resolverMime) -> resolverMime!!.trim().lowercase()
                ClipboardMonitorPolicy.isSupportedImageMime(policyMime) -> policyMime!!.trim().lowercase()
                else -> null
            }
        } else {
            null
        }

        val pendingUri = pending?.let { runCatching { Uri.parse(it.uriString) }.getOrNull() }
        val targetUri: Uri?
        val targetMime: String?
        val usingPending: Boolean
        when {
            pending != null && clipUri != null && clipUri.toString() == pending.uriString -> {
                targetUri = clipUri
                targetMime = clipMime ?: pending.mimeType
                usingPending = true
            }
            clipUri != null && clipMime != null -> {
                targetUri = clipUri
                targetMime = clipMime
                usingPending = pending != null
            }
            pendingUri != null -> {
                targetUri = pendingUri
                targetMime = pending.mimeType
                usingPending = true
            }
            else -> {
                targetUri = null
                targetMime = null
                usingPending = false
            }
        }

        return launchTrackedIo {
            if (targetUri != null && targetMime != null) {
                val safeAuth = targetUri.authority?.takeIf { !it.contains('/') && !it.contains('\\') } ?: "none"
                var pfd: ParcelFileDescriptor? = null
                var stream: FileInputStream? = null
                try {
                    pfd = appContext.contentResolver.openFileDescriptor(targetUri, "r")
                    if (pfd != null) {
                        stream = FileInputStream(pfd.fileDescriptor)
                        val resolvedMime = resolveImageMimeType(targetMime, targetUri)
                        val imported = ClipboardMediaStorage.importFromStream(
                            context = appContext,
                            inputStream = stream,
                            mimeType = resolvedMime,
                            sizeBytes = -1L,
                            maxImageBytes = ClipboardMediaStorage.MAX_IMAGE_BYTES
                        )
                        if (imported.sizeBytes > 0L) {
                            recordPreImportedImageCopy(
                                context = appContext,
                                storageName = imported.storageName,
                                mimeType = resolvedMime,
                                sizeBytes = imported.sizeBytes,
                                sha256 = imported.sha256,
                                name = "",
                                isSensitive = false,
                                respectInAppCapturePref = false,
                                nowMillis = nowMillis
                            )
                            if (usingPending) {
                                ClipboardMonitorService.clearPendingImageClip(appContext)
                            }
                            ClipboardMonitorTrace.record(
                                "app.foreground.import ok auth=$safeAuth bytes=${imported.sizeBytes} mime=$resolvedMime sha=${imported.sha256.take(8)}"
                            )
                        } else {
                            runCatching { ClipboardMediaStorage.delete(appContext, imported.storageName) }
                            if (usingPending) {
                                ClipboardMonitorService.clearPendingImageClip(appContext)
                            }
                            ClipboardMonitorTrace.record("app.foreground.import fail exc=EmptyFile auth=$safeAuth")
                        }
                    } else {
                        if (usingPending) {
                            ClipboardMonitorService.clearPendingImageClip(appContext)
                        }
                        ClipboardMonitorTrace.record("app.foreground.import fail exc=NullPfd auth=$safeAuth")
                    }
                } catch (_: SecurityException) {
                    // Keep pending URI so the next foreground resume can retry with grant.
                    ClipboardMonitorTrace.record("app.foreground.import fail exc=SecurityException auth=$safeAuth")
                } catch (t: Throwable) {
                    if (usingPending) {
                        ClipboardMonitorService.clearPendingImageClip(appContext)
                    }
                    ClipboardMonitorTrace.record(
                        "app.foreground.import fail exc=${t.javaClass.simpleName.ifBlank { "Throwable" }} auth=$safeAuth"
                    )
                } finally {
                    runCatching { stream?.close() }
                    runCatching { pfd?.close() }
                }
            }
            sweepExpiredRecent(
                context = appContext,
                nowMillis = nowMillis
            )
            enforceRecentLimit(
                context = appContext
            )
        }
    }

    suspend fun sweepExpiredRecent(
        context: Context,
        nowMillis: Long = System.currentTimeMillis()
    ): Int {
        val appContext = context.applicationContext
        return clipboardMutex.withLock {
            sweepExpiredRecentLocked(
                appContext = appContext,
                dao = dao(appContext),
                ttlHours = getRecentTtlHours(appContext),
                nowMillis = nowMillis
            )
        }
    }

    suspend fun sweepExpiredRecent(
        dao: ClipboardDao,
        ttlHours: Int = DEFAULT_RECENT_TTL_HOURS,
        nowMillis: Long = System.currentTimeMillis()
    ): Int = clipboardMutex.withLock {
        sweepExpiredRecentLocked(
            appContext = null,
            dao = dao,
            ttlHours = ttlHours,
            nowMillis = nowMillis
        )
    }

    suspend fun enforceRecentLimit(
        context: Context,
        maxRecentCount: Int = getRecentMaxCount(context)
    ): Int {
        val appContext = context.applicationContext
        return clipboardMutex.withLock {
            trimRecentToLimitLocked(
                appContext = appContext,
                dao = dao(appContext),
                maxRecentCount = maxRecentCount
            )
        }
    }

    suspend fun enforceRecentLimit(
        dao: ClipboardDao,
        maxRecentCount: Int = DEFAULT_RECENT_MAX_COUNT
    ): Int = clipboardMutex.withLock {
        trimRecentToLimitLocked(
            appContext = null,
            dao = dao,
            maxRecentCount = maxRecentCount
        )
    }

    private suspend fun sweepExpiredRecentLocked(
        appContext: Context?,
        dao: ClipboardDao,
        ttlHours: Int,
        nowMillis: Long
    ): Int {
        if (ttlHours <= 0) return 0
        val cutoffMillis = nowMillis - ttlHours.toLong() * HOUR_MILLIS
        val expiredStorageNames = if (appContext != null) {
            dao.getExpiredRecentStorageNames(cutoffMillis)
        } else {
            emptyList()
        }
        val deletedCount = dao.deleteExpiredRecentItems(cutoffMillis)
        if (appContext != null && expiredStorageNames.isNotEmpty()) {
            deleteMediaFilesIfUnreferenced(appContext, dao, expiredStorageNames)
        }
        return deletedCount
    }

    private suspend fun trimRecentToLimitLocked(
        appContext: Context?,
        dao: ClipboardDao,
        maxRecentCount: Int
    ): Int {
        val safeMaxCount = maxRecentCount.coerceAtLeast(1)
        val outOfLimitStorageNames = if (appContext != null) {
            dao.getOutOfLimitRecentStorageNames(safeMaxCount)
        } else {
            emptyList()
        }
        val deletedCount = dao.trimRecentItemsToLimit(safeMaxCount)
        if (appContext != null && outOfLimitStorageNames.isNotEmpty()) {
            deleteMediaFilesIfUnreferenced(appContext, dao, outOfLimitStorageNames)
        }
        return deletedCount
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

    suspend fun savePermanentImageFromUri(
        context: Context,
        uri: Uri,
        groupId: String? = null,
        name: String = "",
        isSensitive: Boolean = false,
        direction: Int = ClipboardItem.DIRECTION_AUTO,
        maxImageBytes: Long = ClipboardMediaStorage.MAX_IMAGE_BYTES,
        nowMillis: Long = System.currentTimeMillis()
    ): ClipboardItem = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val databaseDao = dao(appContext)
        clipboardMutex.withLock {
            val imported = ClipboardMediaStorage.importFromUri(
                context = appContext,
                uri = uri,
                maxImageBytes = maxImageBytes
            )
            if (imported.sizeBytes <= 0L) {
                runCatching { ClipboardMediaStorage.delete(appContext, imported.storageName) }
                throw IOException("فایل تصویر انتخاب‌شده خالی است")
            }
            val resolvedMimeType = resolveImageMimeType(imported.mimeType, uri)
            val item = ClipboardItem(
                groupId = groupId,
                name = name,
                content = "",
                direction = direction,
                isSensitive = isSensitive,
                isRecent = false,
                contentHash = imported.sha256,
                createdAt = nowMillis,
                updatedAt = nowMillis,
                mimeType = resolvedMimeType,
                storageName = imported.storageName,
                sizeBytes = imported.sizeBytes,
                sha256 = imported.sha256
            )
            try {
                databaseDao.insertItem(item)
            } catch (t: Throwable) {
                runCatching { ClipboardMediaStorage.delete(appContext, imported.storageName) }
                throw t
            }
            item
        }
    }

    suspend fun updatePermanentImageItem(
        context: Context,
        itemId: String,
        name: String,
        direction: Int = ClipboardItem.DIRECTION_AUTO,
        isSensitive: Boolean,
        newImageUri: Uri? = null,
        maxImageBytes: Long = ClipboardMediaStorage.MAX_IMAGE_BYTES,
        nowMillis: Long = System.currentTimeMillis()
    ): ClipboardItem = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val databaseDao = dao(appContext)
        clipboardMutex.withLock {
            val existing = databaseDao.getItemById(itemId)
                ?: throw IllegalStateException("آیتم تصویر یافت نشد")
            val trimmedName = name.trim()

            if (newImageUri == null) {
                val updated = existing.copy(
                    name = trimmedName,
                    content = "",
                    direction = direction,
                    isSensitive = isSensitive,
                    updatedAt = nowMillis
                )
                databaseDao.updateItem(updated)
                return@withLock updated
            }

            val imported = ClipboardMediaStorage.importFromUri(
                context = appContext,
                uri = newImageUri,
                maxImageBytes = maxImageBytes
            )
            if (imported.sizeBytes <= 0L) {
                runCatching { ClipboardMediaStorage.delete(appContext, imported.storageName) }
                throw IOException("فایل تصویر انتخاب‌شده خالی است")
            }
            val resolvedMimeType = resolveImageMimeType(imported.mimeType, newImageUri)
            val oldStorageName = existing.storageName?.takeIf { it.isNotBlank() }
            val updated = existing.copy(
                name = trimmedName,
                content = "",
                direction = direction,
                isSensitive = isSensitive,
                contentHash = imported.sha256,
                updatedAt = nowMillis,
                mimeType = resolvedMimeType,
                storageName = imported.storageName,
                sizeBytes = imported.sizeBytes,
                sha256 = imported.sha256
            )
            try {
                databaseDao.updateItem(updated)
            } catch (t: Throwable) {
                runCatching { ClipboardMediaStorage.delete(appContext, imported.storageName) }
                throw t
            }
            if (oldStorageName != null && oldStorageName != imported.storageName) {
                deleteMediaFilesIfUnreferenced(appContext, databaseDao, listOf(oldStorageName))
            }
            updated
        }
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

    suspend fun deleteItem(
        context: Context,
        item: ClipboardItem
    ) = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val databaseDao = dao(appContext)
        clipboardMutex.withLock {
            val current = databaseDao.getItemById(item.id)
            val candidates = buildList {
                item.storageName?.takeIf { it.isNotBlank() }?.let(::add)
                current?.storageName?.takeIf { it.isNotBlank() }?.let(::add)
            }
            databaseDao.deleteItemById(item.id)
            deleteMediaFilesIfUnreferenced(appContext, databaseDao, candidates)
        }
    }

    suspend fun deleteItemById(
        context: Context,
        itemId: String
    ): Boolean = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val databaseDao = dao(appContext)
        clipboardMutex.withLock {
            val existing = databaseDao.getItemById(itemId) ?: return@withLock false
            val candidates = listOfNotNull(existing.storageName?.takeIf { it.isNotBlank() })
            databaseDao.deleteItemById(itemId)
            deleteMediaFilesIfUnreferenced(appContext, databaseDao, candidates)
            true
        }
    }

    suspend fun cleanupOrphanMediaFiles(context: Context): ClipboardMediaCleanupResult =
        withContext(Dispatchers.IO) {
            val appContext = context.applicationContext
            val databaseDao = dao(appContext)
            clipboardMutex.withLock {
                val validStorageNames = databaseDao.getAllStorageNames().toSet()
                ClipboardMediaStorage.cleanupOrphanFiles(appContext, validStorageNames)
            }
        }

    suspend fun deleteGroupCascade(
        context: Context,
        groupId: String
    ): ClipboardCascadeDeleteResult {
        val appContext = context.applicationContext
        return deleteGroupCascadeLocked(
            appContext = appContext,
            dao = dao(appContext),
            groupId = groupId
        )
    }

    suspend fun deleteGroupCascade(
        dao: ClipboardDao,
        groupId: String
    ): ClipboardCascadeDeleteResult = deleteGroupCascadeLocked(
        appContext = null,
        dao = dao,
        groupId = groupId
    )

    private suspend fun deleteGroupCascadeLocked(
        appContext: Context?,
        dao: ClipboardDao,
        groupId: String
    ): ClipboardCascadeDeleteResult = clipboardMutex.withLock {
        val allGroups = dao.getAllGroupsList()
        val subtreeIds = collectGroupSubtreeIds(allGroups, groupId)
        if (subtreeIds.isEmpty()) {
            return@withLock ClipboardCascadeDeleteResult(deletedGroupCount = 0, deletedItemCount = 0)
        }
        val subtreeSet = subtreeIds.toSet()
        val mediaCandidates = if (appContext != null) {
            dao.getAllItemsList()
                .asSequence()
                .filter { it.groupId != null && it.groupId in subtreeSet }
                .mapNotNull { it.storageName?.takeIf(String::isNotBlank) }
                .distinct()
                .toList()
        } else {
            emptyList()
        }
        val deletedItems = dao.deleteGroupsAndItemsCascade(subtreeIds)
        if (appContext != null && mediaCandidates.isNotEmpty()) {
            deleteMediaFilesIfUnreferenced(appContext, dao, mediaCandidates)
        }
        ClipboardCascadeDeleteResult(
            deletedGroupCount = subtreeIds.size,
            deletedItemCount = deletedItems
        )
    }

    private suspend fun deleteMediaFilesIfUnreferenced(
        context: Context,
        dao: ClipboardDao,
        candidates: Collection<String>
    ) {
        val nonBlank = candidates.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.toSet()
        if (nonBlank.isEmpty()) return
        val stillReferenced = dao.getAllStorageNames().toSet()
        for (name in nonBlank) {
            if (name !in stillReferenced) {
                runCatching { ClipboardMediaStorage.delete(context, name) }
            }
        }
    }

    internal fun resolveImageMimeType(rawMimeType: String, uri: Uri? = null): String {
        val trimmed = rawMimeType.trim()
        if (trimmed.startsWith("image/", ignoreCase = true)) {
            return trimmed
        }
        val ext = uri?.lastPathSegment
            ?.substringAfterLast('.', missingDelimiterValue = "")
            ?.lowercase()
            ?.takeIf { it.isNotBlank() }
        if (ext != null) {
            val guessed = runCatching {
                MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            }.getOrNull()
            if (!guessed.isNullOrBlank() && guessed.startsWith("image/", ignoreCase = true)) {
                return guessed
            }
            when (ext) {
                "png" -> return "image/png"
                "jpg", "jpeg" -> return "image/jpeg"
                "webp" -> return "image/webp"
                "gif" -> return "image/gif"
                "heic" -> return "image/heic"
                "heif" -> return "image/heif"
                "bmp" -> return "image/bmp"
            }
        }
        return "image/*"
    }
}
