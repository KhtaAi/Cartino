package com.example.util

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.example.data.local.CartinoDatabase
import com.example.data.model.BankCard
import com.example.data.model.DocumentGroup
import com.example.data.model.IdentityDocument
import com.example.data.model.PasswordEntry
import com.example.data.model.PasswordGroup
import com.example.data.model.TaskItem
import com.example.data.model.TaskList
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

data class BackupRestoreResult(
    val cardsCount: Int,
    val docsCount: Int,
    val passwordsCount: Int,
    val newGroupsCount: Int = 0,
    val reusedGroupsCount: Int = 0,
    val updatedPasswordsCount: Int = 0,
    val skippedPasswordsCount: Int = 0,
    val newDocGroupsCount: Int = 0,
    val reusedDocGroupsCount: Int = 0,
    val newTaskListsCount: Int = 0,
    val reusedTaskListsCount: Int = 0,
    val restoredTasksCount: Int = 0,
    val skippedTasksCount: Int = 0
)

data class BackupPayload(
    val version: Int = 5,
    val totpSecret: String = "",
    val timestamp: Long = System.currentTimeMillis(),
    val totpRequired: Boolean = false,
    val cards: List<BankCard> = emptyList(),
    val documents: List<IdentityDocument> = emptyList(),
    val passwordGroups: List<PasswordGroup> = emptyList(),
    val passwordEntries: List<PasswordEntry> = emptyList(),
    val documentGroups: List<DocumentGroup> = emptyList(),
    val taskLists: List<TaskList> = emptyList(),
    val tasks: List<TaskItem> = emptyList()
)

data class WebDavConfig(
    val serverUrl: String = "",
    val username: String = "",
    val password: String = "",
    val remotePath: String = "cartino_backup.enc"
)

class VaultArchiveNotFoundException(message: String) : IllegalStateException(message)

object BackupSyncManager {

    const val CURRENT_PAYLOAD_VERSION = 5

    private val moshi = Moshi.Builder()
        .add(KotlinJsonAdapterFactory())
        .build()

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private fun isTotpEnabledInPrefs(context: Context): Boolean {
        return try {
            val masterKey = androidx.security.crypto.MasterKey.Builder(context)
                .setKeyScheme(androidx.security.crypto.MasterKey.KeyScheme.AES256_GCM)
                .build()
            val prefs = androidx.security.crypto.EncryptedSharedPreferences.create(
                context,
                "cartino_encrypted_prefs",
                masterKey,
                androidx.security.crypto.EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                androidx.security.crypto.EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
            prefs.getString("totp_enabled", "false") == "true"
        } catch (e: Throwable) {
            false
        }
    }

    private fun getTotpSecretFromPrefs(context: Context): String {
        return try {
            val masterKey = androidx.security.crypto.MasterKey.Builder(context)
                .setKeyScheme(androidx.security.crypto.MasterKey.KeyScheme.AES256_GCM)
                .build()
            val prefs = androidx.security.crypto.EncryptedSharedPreferences.create(
                context,
                "cartino_encrypted_prefs",
                masterKey,
                androidx.security.crypto.EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                androidx.security.crypto.EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
            prefs.getString("totp_secret", "") ?: ""
        } catch (e: Throwable) {
            ""
        }
    }

    private fun saveTotpSecretToPrefs(context: Context, secret: String) {
        try {
            val masterKey = androidx.security.crypto.MasterKey.Builder(context)
                .setKeyScheme(androidx.security.crypto.MasterKey.KeyScheme.AES256_GCM)
                .build()
            val prefs = androidx.security.crypto.EncryptedSharedPreferences.create(
                context,
                "cartino_encrypted_prefs",
                masterKey,
                androidx.security.crypto.EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                androidx.security.crypto.EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
            prefs.edit()
                .putString("totp_secret", secret)
                .putString("totp_enabled", "true")
                .apply()
        } catch (e: Throwable) {
            SyncLogger.log("RESTORE", "خطا در ذخیره‌سازی امن TOTP Secret: ${e.message}")
            throw IllegalStateException("امکان ذخیره‌سازی امن TOTP Secret در سیستم رمزنگاری دستگاه وجود ندارد: ${e.localizedMessage}", e)
        }
    }

    /**
     * Generates an encrypted backup payload string from Room DB using user password.
     */
    suspend fun createEncryptedBackupPayload(context: Context, password: String): String = withContext(Dispatchers.IO) {
        SyncLogger.log("BACKUP", "شروع ساخت بسته رمزنگاری شده...")
        val db = CartinoDatabase.getDatabase(context)
        val cards = db.bankCardDao().getAllCards().first().map { it.decrypted() }
        val docs = db.identityDocumentDao().getAllDocuments().first().map { it.decrypted() }
        val docGroups = db.identityDocumentDao().getAllGroups().first()
        val groups = db.passwordDao().getAllGroups().first()
        val entries = db.passwordDao().getAllEntries().first().map { it.decrypted() }
        val taskLists = db.taskDao().getAllTaskListsList()
        val tasks = db.taskDao().getAllTasksList()

        val totpActive = isTotpEnabledInPrefs(context)
        val secret = if (totpActive) getTotpSecretFromPrefs(context) else ""
        if (totpActive && secret.isNotBlank()) {
            SyncLogger.log("BACKUP", "Secret TOTP با موفقیت در فایل پشتیبان ذخیره شد")
        }
        SyncLogger.log(
            "BACKUP",
            "تعداد کارت‌ها: ${cards.size} | تعداد مدارک: ${docs.size} (${docGroups.size} گروه) | تعداد گروه‌های پسورد: ${groups.size} | تعداد پسوردها: ${entries.size} | تعداد لیست‌های وظیفه: ${taskLists.size} | تعداد وظایف: ${tasks.size} | TOTP: ${if (totpActive) "فعال" else "غیرفعال"}"
        )

        val payload = BackupPayload(
            version = CURRENT_PAYLOAD_VERSION,
            totpSecret = secret,
            totpRequired = totpActive,
            cards = cards,
            documents = docs,
            passwordGroups = groups,
            passwordEntries = entries,
            documentGroups = docGroups,
            taskLists = taskLists,
            tasks = tasks
        )

        val adapter = moshi.adapter(BackupPayload::class.java)
        val jsonString = adapter.toJson(payload)

        val encrypted = SecurityManager.encryptData(jsonString, password.toCharArray())
        SyncLogger.log("BACKUP", "بسته AES-256 (Argon2id) آماده شد. حجم فایل رمز شده: ${encrypted.length} کاراکتر")
        encrypted
    }

    /**
     * Inspects backup payload metadata (totpRequired, hasTotpSecret) using user password.
     */
    suspend fun inspectBackupMetadata(
        encryptedBase64: String,
        password: String
    ): Pair<Boolean, Boolean> = withContext(Dispatchers.IO) {
        val decryptedJson = try {
            SecurityManager.decryptData(encryptedBase64, password.toCharArray())
        } catch (e: Exception) {
            SyncLogger.log("RESTORE", "خطا در رمزگشایی: کلمه عبور اشتباه است یا ساختار فایل آسیب دیده. (${e.message})")
            throw e
        }

        val adapter = moshi.adapter(BackupPayload::class.java)
        val payload = adapter.fromJson(decryptedJson) ?: run {
            SyncLogger.log("RESTORE", "خطا: ساختار JSON بسته بازیابی معتبر نیست")
            throw IllegalArgumentException("فرمت محتوای بک‌آپ خوانا نیست")
        }
        if (payload.version !in 1..CURRENT_PAYLOAD_VERSION) {
            SyncLogger.log("RESTORE", "خطا: نسخه بک‌آپ (${payload.version}) پشتیبانی نمی‌شود")
            throw IllegalArgumentException("نسخه فایل پشتیبان (\u2068${payload.version}\u2069) پشتیبانی نمی‌شود")
        }

        Pair(payload.totpRequired, payload.totpSecret.isNotBlank())
    }

    /**
     * Inspects backup file metadata directly from a SAF Uri.
     */
    suspend fun inspectBackupMetadataFromUri(
        context: Context,
        uri: Uri,
        password: String
    ): Pair<Boolean, Boolean> = withContext(Dispatchers.IO) {
        val payloadText = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?: run {
                SyncLogger.log("LOCAL_FILE", "خطا: عدم امکان خواندن فایل از URI")
                throw IllegalStateException("امکان خواندن فایل انتخاب‌شده وجود ندارد")
            }
        inspectBackupMetadata(payloadText, password)
    }

    /**
     * Restores records into Room DB from an encrypted backup payload.
     */
    suspend fun restoreFromEncryptedPayload(
        context: Context,
        encryptedBase64: String,
        password: String,
        totpCode: String? = null
    ): BackupRestoreResult = withContext(Dispatchers.IO) {
        SyncLogger.log("RESTORE", "شروع رمزگشایی بسته داده‌ها...")
        val decryptedJson = try {
            SecurityManager.decryptData(encryptedBase64, password.toCharArray())
        } catch (e: Exception) {
            SyncLogger.log("RESTORE", "خطا در رمزگشایی: کلمه عبور اشتباه است یا ساختار فایل آسیب دیده. (${e.message})")
            throw e
        }

        val adapter = moshi.adapter(BackupPayload::class.java)
        val payload = adapter.fromJson(decryptedJson) ?: run {
            SyncLogger.log("RESTORE", "خطا: ساختار JSON بسته بازیابی معتبر نیست")
            throw IllegalArgumentException("فرمت محتوای بک‌آپ خوانا نیست")
        }
        if (payload.version !in 1..CURRENT_PAYLOAD_VERSION) {
            SyncLogger.log("RESTORE", "خطا: نسخه بک‌آپ (${payload.version}) پشتیبانی نمی‌شود")
            throw IllegalArgumentException("نسخه فایل پشتیبان (\u2068${payload.version}\u2069) پشتیبانی نمی‌شود")
        }

        if (payload.totpRequired) {
            SyncLogger.log("RESTORE", "این فایل پشتیبان به احراز هویت دو مرحله‌ای (TOTP) نیاز دارد")
            val backupSecret = payload.totpSecret
            if (backupSecret.isBlank()) {
                SyncLogger.log("RESTORE", "خطا: فایل پشتیبان قدیمی است و Secret TOTP در آن موجود نیست")
                throw IllegalArgumentException("این فایل پشتیبان قدیمی است و Secret TOTP در آن ذخیره نشده. لطفاً از نسخه جدیدتر بکآپ بگیرید.")
            }

            if (totpCode.isNullOrBlank() || !TotpManager.verifyTotp(backupSecret, totpCode)) {
                SyncLogger.log("RESTORE", "خطا: کد TOTP واردشده اشتباه است یا با Secret بکآپ مطابقت ندارد")
                throw IllegalArgumentException("کد TOTP واردشده با Secret ذخیره‌شده در بکآپ مطابقت ندارد.")
            }

            saveTotpSecretToPrefs(context, backupSecret)
            SyncLogger.log("RESTORE", "TOTP Secret از بکآپ بازیابی و در دستگاه فعال شد.")
        }

        val db = CartinoDatabase.getDatabase(context)

        var addedCards = 0
        var addedDocs = 0
        var addedPasswords = 0
        var updatedPasswords = 0
        var skippedPasswords = 0
        var newGroupsCount = 0
        var reusedGroupsCount = 0
        var newDocGroupsCount = 0
        var reusedDocGroupsCount = 0

        payload.cards.forEach { card ->
            db.bankCardDao().insertCard(card.encrypted())
            addedCards++
        }

        // Map old document groupId to resolved DB groupId
        val docGroupIdMap = mutableMapOf<String, String>()

        // Resolve document groups hierarchically to preserve tree structure
        val remainingDocGroups = payload.documentGroups.toMutableList()
        var maxDocGroupIterations = remainingDocGroups.size + 1
        while (remainingDocGroups.isNotEmpty() && maxDocGroupIterations > 0) {
            maxDocGroupIterations--
            val iter = remainingDocGroups.iterator()
            var progressed = false
            while (iter.hasNext()) {
                val group = iter.next()
                val parentResolved = group.parentGroupId == null || docGroupIdMap.containsKey(group.parentGroupId)
                if (parentResolved) {
                    val mappedParentId = group.parentGroupId?.let { docGroupIdMap[it] ?: it }
                    val existing = db.identityDocumentDao().findGroupByNameAndParent(group.name.trim(), mappedParentId)
                    if (existing != null) {
                        docGroupIdMap[group.id] = existing.id
                        reusedDocGroupsCount++
                    } else {
                        val newGroup = DocumentGroup(
                            name = group.name.trim(),
                            parentGroupId = mappedParentId,
                            createdAt = group.createdAt
                        )
                        db.identityDocumentDao().insertGroup(newGroup)
                        docGroupIdMap[group.id] = newGroup.id
                        newDocGroupsCount++
                    }
                    iter.remove()
                    progressed = true
                }
            }
            if (!progressed && remainingDocGroups.isNotEmpty()) {
                // If any orphaned groups remain, resolve them under root
                val group = remainingDocGroups.removeAt(0)
                val existing = db.identityDocumentDao().findGroupByNameAndParent(group.name.trim(), null)
                if (existing != null) {
                    docGroupIdMap[group.id] = existing.id
                    reusedDocGroupsCount++
                } else {
                    val newGroup = DocumentGroup(
                        name = group.name.trim(),
                        parentGroupId = null,
                        createdAt = group.createdAt
                    )
                    db.identityDocumentDao().insertGroup(newGroup)
                    docGroupIdMap[group.id] = newGroup.id
                    newDocGroupsCount++
                }
            }
        }

        payload.documents.forEach { doc ->
            val plain = runCatching { doc.decrypted() }.getOrDefault(doc)
            val targetGroupId = if (plain.groupId == null) {
                null
            } else {
                docGroupIdMap[plain.groupId]
            }
            val docToSave = plain.copy(groupId = targetGroupId)
            db.identityDocumentDao().insertDocument(docToSave.encrypted())
            addedDocs++
        }

        // Map old groupId to resolved DB groupId
        val groupIdMap = mutableMapOf<String, String>()

        // Resolve password groups hierarchically to preserve tree structure
        val remainingGroups = payload.passwordGroups.toMutableList()
        var maxIterations = remainingGroups.size + 1
        while (remainingGroups.isNotEmpty() && maxIterations > 0) {
            maxIterations--
            val iter = remainingGroups.iterator()
            var progressed = false
            while (iter.hasNext()) {
                val group = iter.next()
                val parentResolved = group.parentGroupId == null || groupIdMap.containsKey(group.parentGroupId)
                if (parentResolved) {
                    val mappedParentId = group.parentGroupId?.let { groupIdMap[it] ?: it }
                    val existing = db.passwordDao().findGroupByNameAndParent(group.name.trim(), mappedParentId)
                    if (existing != null) {
                        groupIdMap[group.id] = existing.id
                        reusedGroupsCount++
                    } else {
                        val newGroup = PasswordGroup(
                            name = group.name.trim(),
                            parentGroupId = mappedParentId,
                            createdAt = group.createdAt
                        )
                        db.passwordDao().insertGroup(newGroup)
                        groupIdMap[group.id] = newGroup.id
                        newGroupsCount++
                    }
                    iter.remove()
                    progressed = true
                }
            }
            if (!progressed && remainingGroups.isNotEmpty()) {
                // If any orphaned groups remain, resolve them under root
                val group = remainingGroups.removeAt(0)
                val existing = db.passwordDao().findGroupByNameAndParent(group.name.trim(), null)
                if (existing != null) {
                    groupIdMap[group.id] = existing.id
                    reusedGroupsCount++
                } else {
                    val newGroup = PasswordGroup(
                        name = group.name.trim(),
                        parentGroupId = null,
                        createdAt = group.createdAt
                    )
                    db.passwordDao().insertGroup(newGroup)
                    groupIdMap[group.id] = newGroup.id
                    newGroupsCount++
                }
            }
        }

        // Load existing entries in DB to perform smart deduplication
        val existingDbEntries = db.passwordDao().getAllEntriesList().mapNotNull { raw ->
            runCatching { raw.decrypted() }.getOrNull()
        }
        val existingHashesByGroup = mutableMapOf<String?, MutableSet<String>>()
        val existingByIdentity = mutableMapOf<String?, MutableMap<Triple<String, String, String>, PasswordEntry>>()

        for (item in existingDbEntries) {
            val h = if (item.contentHash.isNotBlank()) item.contentHash else PasswordEntry.computeHash(item)
            existingHashesByGroup.getOrPut(item.groupId) { mutableSetOf() }.add(h)
            val key = Triple(item.title.trim().lowercase(), item.username.trim().lowercase(), item.website.trim().lowercase())
            existingByIdentity.getOrPut(item.groupId) { mutableMapOf() }[key] = item
        }

        for (rawEntry in payload.passwordEntries) {
            val plain = runCatching { rawEntry.decrypted() }.getOrDefault(rawEntry)
            val targetGroupId = if (plain.groupId == null) {
                // Problem 4: Auto-group by domain for root items without group
                val domainTitle = DomainUtils.extractDomainTitle(plain.website, plain.title)
                val existingDomainGroup = db.passwordDao().findGroupByNameAndParent(domainTitle, null)
                if (existingDomainGroup != null) {
                    existingDomainGroup.id
                } else {
                    val newDomainGroup = PasswordGroup(name = domainTitle, parentGroupId = null)
                    db.passwordDao().insertGroup(newDomainGroup)
                    newGroupsCount++
                    newDomainGroup.id
                }
            } else {
                groupIdMap[plain.groupId] ?: plain.groupId
            }

            val hash = PasswordEntry.computeHash(plain)
            val identityKey = Triple(plain.title.trim().lowercase(), plain.username.trim().lowercase(), plain.website.trim().lowercase())

            val groupHashes = existingHashesByGroup.getOrPut(targetGroupId) { mutableSetOf() }
            val groupIdentities = existingByIdentity.getOrPut(targetGroupId) { mutableMapOf() }

            if (groupHashes.contains(hash)) {
                // Exact duplicate content -> skip
                skippedPasswords++
                continue
            }

            val existingEntry = groupIdentities[identityKey]
            if (existingEntry != null) {
                // Identity matches but content changed -> update
                val updated = existingEntry.copy(
                    groupId = targetGroupId,
                    password = plain.password,
                    notes = plain.notes,
                    customFieldsJson = plain.customFieldsJson,
                    isFavorite = plain.isFavorite,
                    contentHash = hash,
                    updatedAt = System.currentTimeMillis()
                )
                db.passwordDao().insertEntry(updated.encrypted())
                groupHashes.add(hash)
                groupIdentities[identityKey] = updated
                updatedPasswords++
            } else {
                // Brand new entry -> insert
                val newEntry = plain.copy(
                    id = java.util.UUID.randomUUID().toString(),
                    groupId = targetGroupId,
                    contentHash = hash,
                    createdAt = System.currentTimeMillis(),
                    updatedAt = System.currentTimeMillis()
                )
                db.passwordDao().insertEntry(newEntry.encrypted())
                groupHashes.add(hash)
                groupIdentities[identityKey] = newEntry
                addedPasswords++
            }
        }

        val taskSummary = restoreTasksFromPayload(db, payload)
        if (taskSummary.restoredTasksCount > 0) {
            TaskReminderManager.rescheduleAllFutureReminders(
                context = context,
                tasks = db.taskDao().getAllTasksList()
            )
        }

        SyncLogger.log(
            "RESTORE",
            "بازیابی با موفقیت انجام شد: $addedCards کارت، $addedDocs مدرک ($newDocGroupsCount گروه جدید مدارک، $reusedDocGroupsCount گروه تطبیق‌یافته)، $addedPasswords پسورد جدید، $updatedPasswords به‌روزرسانی، $skippedPasswords ردشده ($newGroupsCount گروه جدید پسورد، $reusedGroupsCount گروه تطبیق‌یافته)، ${taskSummary.newTaskListsCount} لیست وظیفه جدید، ${taskSummary.reusedTaskListsCount} لیست وظیفه تطبیق‌یافته، ${taskSummary.restoredTasksCount} وظیفه جدید، ${taskSummary.skippedTasksCount} وظیفه تکراری ردشده"
        )
        BackupRestoreResult(
            cardsCount = addedCards,
            docsCount = addedDocs,
            passwordsCount = addedPasswords,
            newGroupsCount = newGroupsCount,
            reusedGroupsCount = reusedGroupsCount,
            updatedPasswordsCount = updatedPasswords,
            skippedPasswordsCount = skippedPasswords,
            newDocGroupsCount = newDocGroupsCount,
            reusedDocGroupsCount = reusedDocGroupsCount,
            newTaskListsCount = taskSummary.newTaskListsCount,
            reusedTaskListsCount = taskSummary.reusedTaskListsCount,
            restoredTasksCount = taskSummary.restoredTasksCount,
            skippedTasksCount = taskSummary.skippedTasksCount
        )
    }

    private data class TaskRestoreSummary(
        val newTaskListsCount: Int = 0,
        val reusedTaskListsCount: Int = 0,
        val restoredTasksCount: Int = 0,
        val skippedTasksCount: Int = 0
    )

    private data class IndexedPayloadTask(
        val index: Int,
        val task: TaskItem,
        val resolvedRootParentId: String? = null
    )

    private suspend fun restoreTasksFromPayload(
        db: CartinoDatabase,
        payload: BackupPayload
    ): TaskRestoreSummary {
        if (payload.taskLists.isEmpty() && payload.tasks.isEmpty()) {
            return TaskRestoreSummary()
        }

        val taskDao = db.taskDao()
        return db.withTransaction {
            val existingLists = taskDao.getAllTaskListsList()
            val existingListsById = existingLists.associateBy { it.id }.toMutableMap()
            val existingListsByNormName = mutableMapOf<String, TaskList>()
            existingLists.forEach { list ->
                existingListsByNormName.putIfAbsent(list.name.trim().lowercase(Locale.ROOT), list)
            }
            val listIdMap = mutableMapOf<String, String>()
            var nextListSortOrder = (existingLists.maxOfOrNull { it.sortOrder } ?: -1) + 1
            var newTaskListsCount = 0
            var reusedTaskListsCount = 0

            val orderedBackupLists = payload.taskLists.sortedWith(
                compareBy<TaskList>({ it.sortOrder }, { it.createdAt })
            )
            for (backupList in orderedBackupLists) {
                val cleanName = backupList.name.trim().ifBlank { TaskList.DEFAULT_NAME }
                val normKey = cleanName.lowercase(Locale.ROOT)
                val existingMatch = existingListsByNormName[normKey]
                if (existingMatch != null) {
                    if (backupList.id.isNotBlank()) {
                        listIdMap[backupList.id] = existingMatch.id
                    }
                    reusedTaskListsCount++
                } else {
                    val resolvedId = if (backupList.id.isNotBlank() && !existingListsById.containsKey(backupList.id)) {
                        backupList.id
                    } else {
                        UUID.randomUUID().toString()
                    }
                    val newList = TaskList(
                        id = resolvedId,
                        name = cleanName,
                        sortOrder = nextListSortOrder++,
                        createdAt = backupList.createdAt
                    )
                    taskDao.insertTaskList(newList)
                    existingListsById[newList.id] = newList
                    existingListsByNormName[normKey] = newList
                    if (backupList.id.isNotBlank()) {
                        listIdMap[backupList.id] = newList.id
                    }
                    newTaskListsCount++
                }
            }

            suspend fun resolveFallbackDefaultListId(): String {
                val defaultKey = TaskList.DEFAULT_NAME.lowercase(Locale.ROOT)
                existingListsByNormName[defaultKey]?.let { return it.id }
                existingListsById.values.minByOrNull { it.sortOrder }?.let { return it.id }
                val created = taskDao.ensureDefaultTaskList(TaskList.DEFAULT_NAME)
                existingListsById[created.id] = created
                existingListsByNormName.putIfAbsent(created.name.trim().lowercase(Locale.ROOT), created)
                nextListSortOrder = maxOf(nextListSortOrder, created.sortOrder + 1)
                newTaskListsCount++
                return created.id
            }

            val existingTasks = taskDao.getAllTasksList()
            val existingTasksById = existingTasks.associateBy { it.id }.toMutableMap()

            val seenPayloadIds = mutableSetOf<String>()
            val dedupedPayload = mutableListOf<IndexedPayloadTask>()
            payload.tasks.forEachIndexed { idx, task ->
                if (task.id.isBlank() || seenPayloadIds.add(task.id)) {
                    dedupedPayload.add(IndexedPayloadTask(index = idx, task = task))
                }
            }
            val payloadTasksById = dedupedPayload
                .filter { it.task.id.isNotBlank() }
                .associateBy { it.task.id }

            fun resolveRootParentId(task: TaskItem): String? {
                var currentParentId = task.parentTaskId?.takeIf { it.isNotBlank() } ?: return null
                if (currentParentId == task.id) return null
                val visited = mutableSetOf<String>()
                if (task.id.isNotBlank()) visited.add(task.id)

                while (true) {
                    if (!visited.add(currentParentId)) {
                        return null
                    }
                    val dbParent = existingTasksById[currentParentId]
                    if (dbParent != null) {
                        val nextParent = dbParent.parentTaskId?.takeIf { it.isNotBlank() }
                        if (nextParent == null) {
                            return dbParent.id
                        }
                        currentParentId = nextParent
                        continue
                    }
                    val payloadParent = payloadTasksById[currentParentId]
                    if (payloadParent != null) {
                        val nextParent = payloadParent.task.parentTaskId?.takeIf { it.isNotBlank() }
                        if (nextParent == null) {
                            return payloadParent.task.id
                        }
                        currentParentId = nextParent
                        continue
                    }
                    return null
                }
            }

            val resolvedPayload = dedupedPayload.map { item ->
                item.copy(resolvedRootParentId = resolveRootParentId(item.task))
            }

            val topLevelItems = resolvedPayload
                .filter { it.resolvedRootParentId == null }
                .sortedWith(compareBy<IndexedPayloadTask>({ it.task.sortOrder }, { it.task.createdAt }, { it.index }))

            val subtaskItems = resolvedPayload
                .filter { it.resolvedRootParentId != null }
                .sortedWith(compareBy<IndexedPayloadTask>({ it.task.sortOrder }, { it.task.createdAt }, { it.index }))

            val scopeNextSortOrder = mutableMapOf<Pair<String, String?>, Int>()
            fun nextAppendSortOrder(listId: String, parentTaskId: String?): Int {
                val key = listId to parentTaskId
                val next = scopeNextSortOrder.getOrPut(key) {
                    val currentMax = existingTasksById.values
                        .filter { it.listId == listId && it.parentTaskId == parentTaskId }
                        .maxOfOrNull { it.sortOrder }
                        ?: -1
                    currentMax + 1
                }
                scopeNextSortOrder[key] = next + 1
                return next
            }

            val tasksToInsert = mutableListOf<TaskItem>()
            val touchedScopes = linkedSetOf<Pair<String, String?>>()
            var restoredTasksCount = 0
            var skippedTasksCount = 0

            // Pass 1: Top-level tasks
            for (item in topLevelItems) {
                val raw = item.task
                if (raw.id.isNotBlank() && existingTasksById.containsKey(raw.id)) {
                    skippedTasksCount++
                    continue
                }
                val resolvedId = raw.id.ifBlank { UUID.randomUUID().toString() }
                val resolvedListId = listIdMap[raw.listId]
                    ?: existingListsById[raw.listId]?.id
                    ?: resolveFallbackDefaultListId()

                val cleanDate = JalaliCalendarHelper.normalizeJalaliDate(raw.dueDateJalali) ?: ""
                val cleanTime = raw.dueTimeMinutes?.takeIf { it in 0..1439 }
                val validRecurrence = raw.recurrenceType in TaskItem.RECURRENCE_NONE..TaskItem.RECURRENCE_YEARLY &&
                    cleanDate.isNotEmpty()
                val cleanRecurrenceType = if (validRecurrence) raw.recurrenceType else TaskItem.RECURRENCE_NONE
                val cleanRecurrenceInterval = if (cleanRecurrenceType == TaskItem.RECURRENCE_NONE) {
                    1
                } else {
                    raw.recurrenceInterval.coerceAtLeast(1)
                }

                val (cleanAutoCleanMode, cleanAutoCleanValue) = TaskAutoCleanManager.sanitizePolicy(
                    mode = raw.autoCleanMode,
                    value = raw.autoCleanValue,
                    isSubtask = false
                )

                val appendSortOrder = nextAppendSortOrder(resolvedListId, null)
                val prepared = raw.copy(
                    id = resolvedId,
                    listId = resolvedListId,
                    parentTaskId = null,
                    dueDateJalali = cleanDate,
                    dueTimeMinutes = cleanTime,
                    sortOrder = appendSortOrder,
                    recurrenceType = cleanRecurrenceType,
                    recurrenceInterval = cleanRecurrenceInterval,
                    autoCleanMode = cleanAutoCleanMode,
                    autoCleanValue = cleanAutoCleanValue
                )
                tasksToInsert.add(prepared)
                existingTasksById[prepared.id] = prepared
                touchedScopes.add(resolvedListId to null)
                restoredTasksCount++
            }

            // Pass 2: Subtasks (with parent guaranteed in DB/map, depth flattened to 1, forbidden fields cleared)
            for (item in subtaskItems) {
                val raw = item.task
                if (raw.id.isNotBlank() && existingTasksById.containsKey(raw.id)) {
                    skippedTasksCount++
                    continue
                }
                val resolvedId = raw.id.ifBlank { UUID.randomUUID().toString() }
                val resolvedParent = item.resolvedRootParentId?.let { existingTasksById[it] }
                if (resolvedParent == null) {
                    val fallbackListId = listIdMap[raw.listId]
                        ?: existingListsById[raw.listId]?.id
                        ?: resolveFallbackDefaultListId()
                    val (cleanAutoCleanMode, cleanAutoCleanValue) = TaskAutoCleanManager.sanitizePolicy(
                        mode = raw.autoCleanMode,
                        value = raw.autoCleanValue,
                        isSubtask = false
                    )
                    val appendSortOrder = nextAppendSortOrder(fallbackListId, null)
                    val prepared = raw.copy(
                        id = resolvedId,
                        listId = fallbackListId,
                        parentTaskId = null,
                        dueDateJalali = JalaliCalendarHelper.normalizeJalaliDate(raw.dueDateJalali) ?: "",
                        dueTimeMinutes = raw.dueTimeMinutes?.takeIf { it in 0..1439 },
                        sortOrder = appendSortOrder,
                        autoCleanMode = cleanAutoCleanMode,
                        autoCleanValue = cleanAutoCleanValue
                    )
                    tasksToInsert.add(prepared)
                    existingTasksById[prepared.id] = prepared
                    touchedScopes.add(fallbackListId to null)
                    restoredTasksCount++
                    continue
                }

                val resolvedListId = resolvedParent.listId
                val appendSortOrder = nextAppendSortOrder(resolvedListId, resolvedParent.id)
                val prepared = raw.copy(
                    id = resolvedId,
                    listId = resolvedListId,
                    parentTaskId = resolvedParent.id,
                    details = "",
                    dueDateJalali = "",
                    dueTimeMinutes = null,
                    sortOrder = appendSortOrder,
                    recurrenceType = TaskItem.RECURRENCE_NONE,
                    recurrenceInterval = 1,
                    autoCleanMode = TaskItem.AUTO_CLEAN_OFF,
                    autoCleanValue = 0
                )
                tasksToInsert.add(prepared)
                existingTasksById[prepared.id] = prepared
                touchedScopes.add(resolvedListId to resolvedParent.id)
                restoredTasksCount++
            }

            if (tasksToInsert.isNotEmpty()) {
                taskDao.insertTasks(tasksToInsert)
            }

            for ((scopeListId, scopeParentId) in touchedScopes) {
                val scopeTasks = taskDao.getTasksInScope(scopeListId, scopeParentId)
                val renumbered = scopeTasks.mapIndexedNotNull { index, task ->
                    if (task.sortOrder != index) task.copy(sortOrder = index) else null
                }
                if (renumbered.isNotEmpty()) {
                    taskDao.updateTasks(renumbered)
                }
            }

            TaskRestoreSummary(
                newTaskListsCount = newTaskListsCount,
                reusedTaskListsCount = reusedTaskListsCount,
                restoredTasksCount = restoredTasksCount,
                skippedTasksCount = skippedTasksCount
            )
        }
    }

    /**
     * Creates an encrypted backup file directly to a user-chosen SAF Uri on local storage.
     */
    suspend fun createEncryptedBackupToUri(context: Context, uri: Uri, password: String) = withContext(Dispatchers.IO) {
        SyncLogger.log("LOCAL_FILE", "نوشتن بک‌آپ محلی در مسیر URI: $uri")
        val payload = createEncryptedBackupPayload(context, password)
        context.contentResolver.openOutputStream(uri)?.use { outputStream ->
            outputStream.write(payload.toByteArray(Charsets.UTF_8))
        } ?: run {
            SyncLogger.log("LOCAL_FILE", "خطا: عدم امکان بازکردن Output Stream در URI")
            throw IllegalStateException("امکان نوشتن در مسیر انتخاب‌شده وجود ندارد")
        }
        SyncLogger.log("LOCAL_FILE", "ذخیره‌سازی فایل محلی با موفقیت به پایان رسید")
    }

    /**
     * Restores encrypted backup file directly from a user-chosen SAF Uri.
     */
    suspend fun restoreFromEncryptedUri(
        context: Context,
        uri: Uri,
        password: String,
        totpCode: String? = null
    ): BackupRestoreResult = withContext(Dispatchers.IO) {
        SyncLogger.log("LOCAL_FILE", "خواندن فایل بک‌آپ محلی از URI: $uri")
        val payloadText = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?: run {
                SyncLogger.log("LOCAL_FILE", "خطا: عدم امکان خواندن فایل از URI")
                throw IllegalStateException("امکان خواندن فایل انتخاب‌شده وجود ندارد")
            }
        restoreFromEncryptedPayload(context, payloadText, password, totpCode)
    }

    private fun extractHost(url: String): String {
        val clean = url.trim()
        if (clean.isBlank()) return ""
        return runCatching {
            val uri = java.net.URI(if (clean.contains("://")) clean else "http://$clean")
            uri.host ?: clean
        }.getOrDefault(clean)
    }

    private fun maskUsername(username: String): String {
        val clean = username.trim()
        return if (clean.length >= 2) {
            clean.take(2) + "***"
        } else {
            "***"
        }
    }

    private fun extractFileName(remotePath: String): String {
        val clean = remotePath.trim().removePrefix("/")
        val lastSlash = clean.lastIndexOf('/')
        val name = if (lastSlash >= 0) clean.substring(lastSlash + 1) else clean
        return if (name.isBlank()) "cartino_backup.enc" else if (name.endsWith(".enc", ignoreCase = true)) name else "$name.enc"
    }

    /**
     * Uploads backup file to WebDAV server (e.g. Koofr, Nextcloud, personal server).
     */
    suspend fun uploadToWebDav(config: WebDavConfig, encryptedPayload: String): Boolean = withContext(Dispatchers.IO) {
        val serverUrlClean = config.serverUrl.trim()
        val usernameClean = config.username.trim()
        val passwordClean = config.password.trim()
        val remotePathClean = config.remotePath.trim().removePrefix("/")

        val serverHost = extractHost(serverUrlClean)
        val maskedUser = maskUsername(usernameClean)
        val fileNameOnly = extractFileName(remotePathClean)

        SyncLogger.log("WEBDAV_PUT", "شروع فرایند آپلود WebDAV...")
        SyncLogger.log("WEBDAV_PUT", "آدرس سرور: '$serverHost'")
        SyncLogger.log("WEBDAV_PUT", "نام کاربری: '$maskedUser'")
        SyncLogger.log("WEBDAV_PUT", "طول کلید/رمزعبور: ${passwordClean.length} کاراکتر")

        if (serverUrlClean.isBlank() || usernameClean.isBlank() || passwordClean.isBlank()) {
            SyncLogger.log("WEBDAV_PUT", "خطا: مشخصات اتصال کامل نیست")
            throw IllegalArgumentException("آدرس سرور، نام کاربری و کلمه عبور WebDAV را وارد و تایید کنید")
        }

        val baseUrl = if (serverUrlClean.endsWith("/")) serverUrlClean else "$serverUrlClean/"
        val fileName = if (remotePathClean.isBlank()) "cartino_backup.enc" else if (remotePathClean.endsWith(".enc", ignoreCase = true)) remotePathClean else "$remotePathClean.enc"
        val targetUrl = "$baseUrl$fileName"

        SyncLogger.log("WEBDAV_PUT", "فایل مقصد آپلود: $fileNameOnly")

        val credential = Credentials.basic(usernameClean, passwordClean, Charsets.UTF_8)
        val requestBody = encryptedPayload.toRequestBody("text/plain; charset=utf-8".toMediaType())

        val request = Request.Builder()
            .url(targetUrl)
            .header("Authorization", credential)
            .header("User-Agent", "Cartino-Android-WebDAV/1.0")
            .header("Accept", "*/*")
            .put(requestBody)
            .build()

        try {
            SyncLogger.log("WEBDAV_PUT", "در حال ارسال درخواست HTTP PUT...")
            val response = httpClient.newCall(request).execute()
            val code = response.code
            val message = response.message
            SyncLogger.log("WEBDAV_PUT", "پاسخ دریافتی از سرور: کد HTTP $code ($message)")

            if (!response.isSuccessful) {
                when (code) {
                    401 -> {
                        SyncLogger.log("WEBDAV_PUT", "خطای 401 Unauthorized: نام کاربری یا App Token سرویس Koofr اشتباه است. لطفا App Token معتبر ایجاد و وارد کنید.")
                        throw IllegalStateException("خطای احراز هویت سرور WebDAV (کد 401): نام کاربری یا App Token اشتباه است.")
                    }
                    403 -> {
                        SyncLogger.log("WEBDAV_PUT", "خطای 403 Forbidden: عدم داشتن دسترسی لازم در سرور.")
                        throw IllegalStateException("خطا در دسترسی سرور (کد 403): عدم مجوز نوشتن در پوشه.")
                    }
                    404 -> {
                        SyncLogger.log("WEBDAV_PUT", "خطای 404 Not Found: مسیر پوشه در سرور یافت نشد.")
                        throw IllegalStateException("مسیر سرور WebDAV یافت نشد (کد 404). پوشه را در سرور بررسی کنید.")
                    }
                    else -> {
                        SyncLogger.log("WEBDAV_PUT", "خطا در آپلود به سرور (کد $code)")
                        throw IllegalStateException("خطا در آپلود به سرور WebDAV (کد: $code)")
                    }
                }
            }
            SyncLogger.log("WEBDAV_PUT", "آپلود فایل با موفقیت کامل انجام شد.")
            true
        } catch (e: IOException) {
            SyncLogger.log("WEBDAV_PUT", "خطای ارتباط شبکه: ${e.localizedMessage}")
            throw e
        }
    }

    /**
     * Downloads backup file from WebDAV server.
     */
    suspend fun downloadFromWebDav(config: WebDavConfig): String = withContext(Dispatchers.IO) {
        val serverUrlClean = config.serverUrl.trim()
        val usernameClean = config.username.trim()
        val passwordClean = config.password.trim()
        val remotePathClean = config.remotePath.trim().removePrefix("/")

        val serverHost = extractHost(serverUrlClean)
        val maskedUser = maskUsername(usernameClean)
        val fileNameOnly = extractFileName(remotePathClean)

        SyncLogger.log("WEBDAV_GET", "شروع فرایند دریافت از سرور WebDAV...")
        SyncLogger.log("WEBDAV_GET", "آدرس سرور: '$serverHost'")
        SyncLogger.log("WEBDAV_GET", "نام کاربری: '$maskedUser'")

        if (serverUrlClean.isBlank() || usernameClean.isBlank() || passwordClean.isBlank()) {
            SyncLogger.log("WEBDAV_GET", "خطا: مشخصات اتصال کامل نیست")
            throw IllegalArgumentException("اطلاعات سرور، نام کاربری و کلمه عبور WebDAV کامل نیست")
        }

        val baseUrl = if (serverUrlClean.endsWith("/")) serverUrlClean else "$serverUrlClean/"
        val fileName = if (remotePathClean.isBlank()) "cartino_backup.enc" else if (remotePathClean.endsWith(".enc", ignoreCase = true)) remotePathClean else "$remotePathClean.enc"
        val targetUrl = "$baseUrl$fileName"

        SyncLogger.log("WEBDAV_GET", "فایل مقصد دریافت: $fileNameOnly")

        val credential = Credentials.basic(usernameClean, passwordClean, Charsets.UTF_8)

        val request = Request.Builder()
            .url(targetUrl)
            .header("Authorization", credential)
            .header("User-Agent", "Cartino-Android-WebDAV/1.0")
            .header("Accept", "*/*")
            .get()
            .build()

        try {
            SyncLogger.log("WEBDAV_GET", "در حال ارسال درخواست HTTP GET...")
            val response = httpClient.newCall(request).execute()
            val code = response.code
            val message = response.message
            SyncLogger.log("WEBDAV_GET", "پاسخ دریافتی: کد HTTP $code ($message)")

            if (!response.isSuccessful) {
                when (code) {
                    401 -> {
                        SyncLogger.log("WEBDAV_GET", "خطای 401 Unauthorized: احراز هویت ناموفق بود. نام کاربری یا App Token را چک کنید.")
                        throw IllegalStateException("خطای احراز هویت WebDAV (کد 401): نام کاربری یا App Token اشتباه است.")
                    }
                    404 -> {
                        SyncLogger.log("WEBDAV_GET", "خطای 404 Not Found: فایل '$fileNameOnly' در سرور یافت نشد.")
                        throw IllegalStateException("فایل بک‌آپ با نام $fileNameOnly در سرور WebDAV یافت نشد (کد: 404)")
                    }
                    else -> {
                        SyncLogger.log("WEBDAV_GET", "خطا در دریافت فایل از سرور (کد $code)")
                        throw IllegalStateException("خطا در دریافت فایل از WebDAV (کد: $code)")
                    }
                }
            }

            val bodyText = response.body?.string() ?: run {
                SyncLogger.log("WEBDAV_GET", "خطا: بدنه پاسخ سرور خالی است")
                throw IllegalStateException("پاسخ دریافتی از سرور خالی است")
            }
            SyncLogger.log("WEBDAV_GET", "دریافت فایل با موفقیت انجام شد (حجم: ${bodyText.length} کاراکتر)")
            bodyText
        } catch (e: Exception) {
            SyncLogger.log("WEBDAV_GET", "خطای ارتباط شبکه: ${e.localizedMessage}")
            throw e
        }
    }

    fun extractVaultFileName(remotePath: String): String {
        val clean = remotePath.trim().removePrefix("/")
        val lastSlash = clean.lastIndexOf('/')
        val dir = if (lastSlash >= 0) clean.substring(0, lastSlash + 1) else ""
        val name = if (lastSlash >= 0) clean.substring(lastSlash + 1) else clean

        val vaultName = if (name.isBlank()) {
            "cartino_vault.cvault"
        } else if (name.endsWith(".enc", ignoreCase = true)) {
            name.substring(0, name.length - 4) + ".cvault"
        } else if (name.endsWith(".cvault", ignoreCase = true)) {
            name
        } else {
            "$name.cvault"
        }
        return "$dir$vaultName"
    }

    fun isVaultArchiveUri(context: Context, uri: Uri): Boolean {
        return try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val header = ByteArray(13)
                var totalRead = 0
                while (totalRead < 13) {
                    val r = stream.read(header, totalRead, 13 - totalRead)
                    if (r == -1) break
                    totalRead += r
                }
                totalRead == 13 && header.toString(Charsets.US_ASCII) == VaultArchiveManager.MAGIC_HEADER
            } ?: false
        } catch (e: Throwable) {
            false
        }
    }

    fun isVaultArchiveBytes(bytes: ByteArray): Boolean {
        if (bytes.size < 13) return false
        return bytes.take(13).toByteArray().toString(Charsets.US_ASCII) == VaultArchiveManager.MAGIC_HEADER
    }

    /**
     * Uploads a streaming .cvault archive to WebDAV server.
     */
    suspend fun uploadVaultArchiveToWebDav(
        context: Context,
        config: WebDavConfig,
        password: CharArray
    ): Boolean = withContext(Dispatchers.IO) {
        val serverUrlClean = config.serverUrl.trim()
        val usernameClean = config.username.trim()
        val passwordClean = config.password.trim()
        val remotePathClean = config.remotePath.trim().removePrefix("/")

        val serverHost = extractHost(serverUrlClean)
        val maskedUser = maskUsername(usernameClean)
        val vaultFileName = extractVaultFileName(remotePathClean)
        val lastSlash = vaultFileName.lastIndexOf('/')
        val fileNameOnly = if (lastSlash >= 0) vaultFileName.substring(lastSlash + 1) else vaultFileName

        SyncLogger.log("WEBDAV_PUT", "شروع فرایند آپلود آرشیو صندوق به WebDAV...")
        SyncLogger.log("WEBDAV_PUT", "آدرس سرور: '$serverHost'")
        SyncLogger.log("WEBDAV_PUT", "نام کاربری: '$maskedUser'")

        if (serverUrlClean.isBlank() || usernameClean.isBlank() || passwordClean.isBlank()) {
            SyncLogger.log("WEBDAV_PUT", "خطا: مشخصات اتصال کامل نیست")
            throw IllegalArgumentException("آدرس سرور، نام کاربری و کلمه عبور WebDAV را وارد و تایید کنید")
        }

        val baseUrl = if (serverUrlClean.endsWith("/")) serverUrlClean else "$serverUrlClean/"
        val targetUrl = "$baseUrl$vaultFileName"
        SyncLogger.log("WEBDAV_PUT", "فایل مقصد آپلود صندوق: $fileNameOnly")

        val tempFile = File.createTempFile("vault_upload_", ".cvault", context.cacheDir)
        try {
            val tempUri = Uri.fromFile(tempFile)
            val archiveResult = VaultArchiveManager.createVaultArchive(context, tempUri, password)
            if (!archiveResult.success) {
                SyncLogger.log("WEBDAV_PUT", "خطا در ساخت آرشیو صندوق: ${archiveResult.errorMessage}")
                throw IllegalStateException(archiveResult.errorMessage ?: "خطا در ساخت آرشیو صندوق")
            }

            val credential = Credentials.basic(usernameClean, passwordClean, Charsets.UTF_8)
            val requestBody = tempFile.asRequestBody("application/octet-stream".toMediaType())

            val request = Request.Builder()
                .url(targetUrl)
                .header("Authorization", credential)
                .header("User-Agent", "Cartino-Android-WebDAV/1.0")
                .header("Accept", "*/*")
                .put(requestBody)
                .build()

            SyncLogger.log("WEBDAV_PUT", "در حال ارسال فایل آرشیو صندوق به سرور (${tempFile.length()} بایت)...")
            val response = httpClient.newCall(request).execute()
            val code = response.code
            val message = response.message
            SyncLogger.log("WEBDAV_PUT", "پاسخ دریافتی: کد HTTP $code ($message)")

            if (!response.isSuccessful) {
                when (code) {
                    401 -> {
                        SyncLogger.log("WEBDAV_PUT", "خطای 401 Unauthorized: نام کاربری یا رمز WebDAV اشتباه است.")
                        throw IllegalStateException("خطای احراز هویت سرور WebDAV (کد 401): نام کاربری یا App Token اشتباه است.")
                    }
                    403 -> {
                        SyncLogger.log("WEBDAV_PUT", "خطای 403 Forbidden: عدم داشتن مجوز نوشتن در پوشه سرور.")
                        throw IllegalStateException("خطا در دسترسی سرور (کد 403): عدم مجوز نوشتن در پوشه.")
                    }
                    404 -> {
                        SyncLogger.log("WEBDAV_PUT", "خطای 404 Not Found: مسیر سرور یافت نشد.")
                        throw IllegalStateException("مسیر سرور WebDAV یافت نشد (کد 404). پوشه را در سرور بررسی کنید.")
                    }
                    else -> {
                        SyncLogger.log("WEBDAV_PUT", "خطا در آپلود آرشیو صندوق به سرور (کد $code)")
                        throw IllegalStateException("خطا در آپلود به سرور WebDAV (کد: $code)")
                    }
                }
            }
            SyncLogger.log("WEBDAV_PUT", "آپلود آرشیو صندوق با موفقیت انجام شد.")
            true
        } catch (e: Exception) {
            SyncLogger.log("WEBDAV_PUT", "خطای ارتباط یا ساخت آرشیو: ${e.localizedMessage}")
            throw e
        } finally {
            tempFile.delete()
        }
    }

    /**
     * Downloads vault archive from WebDAV into a local temporary File.
     * The caller is responsible for deleting the returned temp file when done.
     */
    suspend fun downloadVaultArchiveToTempFile(context: Context, config: WebDavConfig): File = withContext(Dispatchers.IO) {
        val serverUrlClean = config.serverUrl.trim()
        val usernameClean = config.username.trim()
        val passwordClean = config.password.trim()
        val remotePathClean = config.remotePath.trim().removePrefix("/")

        val serverHost = extractHost(serverUrlClean)
        val maskedUser = maskUsername(usernameClean)
        val vaultFileName = extractVaultFileName(remotePathClean)
        val lastSlash = vaultFileName.lastIndexOf('/')
        val fileNameOnly = if (lastSlash >= 0) vaultFileName.substring(lastSlash + 1) else vaultFileName

        SyncLogger.log("WEBDAV_GET", "شروع دریافت آرشیو صندوق از سرور WebDAV...")
        SyncLogger.log("WEBDAV_GET", "آدرس سرور: '$serverHost'")
        SyncLogger.log("WEBDAV_GET", "نام کاربری: '$maskedUser'")

        if (serverUrlClean.isBlank() || usernameClean.isBlank() || passwordClean.isBlank()) {
            SyncLogger.log("WEBDAV_GET", "خطا: مشخصات اتصال کامل نیست")
            throw IllegalArgumentException("اطلاعات سرور، نام کاربری و کلمه عبور WebDAV کامل نیست")
        }

        val baseUrl = if (serverUrlClean.endsWith("/")) serverUrlClean else "$serverUrlClean/"
        val targetUrl = "$baseUrl$vaultFileName"
        SyncLogger.log("WEBDAV_GET", "فایل مقصد دریافت صندوق: $fileNameOnly")

        val credential = Credentials.basic(usernameClean, passwordClean, Charsets.UTF_8)
        val request = Request.Builder()
            .url(targetUrl)
            .header("Authorization", credential)
            .header("User-Agent", "Cartino-Android-WebDAV/1.0")
            .header("Accept", "*/*")
            .get()
            .build()

        try {
            SyncLogger.log("WEBDAV_GET", "در حال ارسال درخواست دریافت آرشیو صندوق...")
            val response = httpClient.newCall(request).execute()
            val code = response.code
            val message = response.message
            SyncLogger.log("WEBDAV_GET", "پاسخ دریافتی: کد HTTP $code ($message)")

            if (!response.isSuccessful) {
                when (code) {
                    401 -> {
                        SyncLogger.log("WEBDAV_GET", "خطای 401 Unauthorized: احراز هویت ناموفق بود.")
                        throw IllegalStateException("خطای احراز هویت WebDAV (کد 401): نام کاربری یا App Token اشتباه است.")
                    }
                    404 -> {
                        SyncLogger.log("WEBDAV_GET", "خطای 404 Not Found: فایل '$fileNameOnly' در سرور یافت نشد.")
                        throw VaultArchiveNotFoundException("فایل آرشیو صندوق با نام $fileNameOnly در سرور WebDAV یافت نشد (کد: 404)")
                    }
                    else -> {
                        SyncLogger.log("WEBDAV_GET", "خطا در دریافت فایل از سرور (کد $code)")
                        throw IllegalStateException("خطا در دریافت فایل از WebDAV (کد: $code)")
                    }
                }
            }

            val tempFile = File.createTempFile("vault_download_", ".cvault", context.cacheDir)
            response.body?.byteStream()?.use { input ->
                tempFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            } ?: run {
                tempFile.delete()
                SyncLogger.log("WEBDAV_GET", "خطا: بدنه پاسخ سرور خالی است")
                throw IllegalStateException("پاسخ دریافتی از سرور خالی است")
            }

            SyncLogger.log("WEBDAV_GET", "دریافت فایل آرشیو صندوق انجام شد (${tempFile.length()} بایت)")
            tempFile
        } catch (e: Exception) {
            SyncLogger.log("WEBDAV_GET", "خطای ارتباط شبکه: ${e.localizedMessage}")
            throw e
        }
    }

    /**
     * Downloads vault archive from WebDAV as a ByteArray (convenience/test helper).
     */
    suspend fun downloadVaultArchiveFromWebDav(config: WebDavConfig): ByteArray? = withContext(Dispatchers.IO) {
        val serverUrlClean = config.serverUrl.trim()
        val usernameClean = config.username.trim()
        val passwordClean = config.password.trim()
        val remotePathClean = config.remotePath.trim().removePrefix("/")
        val vaultFileName = extractVaultFileName(remotePathClean)

        if (serverUrlClean.isBlank() || usernameClean.isBlank() || passwordClean.isBlank()) {
            throw IllegalArgumentException("اطلاعات سرور، نام کاربری و کلمه عبور WebDAV کامل نیست")
        }

        val baseUrl = if (serverUrlClean.endsWith("/")) serverUrlClean else "$serverUrlClean/"
        val targetUrl = "$baseUrl$vaultFileName"

        val credential = Credentials.basic(usernameClean, passwordClean, Charsets.UTF_8)
        val request = Request.Builder()
            .url(targetUrl)
            .header("Authorization", credential)
            .header("User-Agent", "Cartino-Android-WebDAV/1.0")
            .header("Accept", "*/*")
            .get()
            .build()

        val response = httpClient.newCall(request).execute()
        if (!response.isSuccessful) {
            null
        } else {
            response.body?.bytes()
        }
    }
}

