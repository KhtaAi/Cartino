package com.example

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CartinoDatabase
import com.example.data.local.ClipboardDao
import com.example.data.model.ClipboardGroup
import com.example.data.model.ClipboardItem
import com.example.util.BackupSyncManager
import com.example.util.ClipboardBackupFormatException
import com.example.util.ClipboardBackupGroup
import com.example.util.ClipboardBackupItem
import com.example.util.ClipboardBackupManager
import com.example.util.ClipboardBackupPayload
import com.example.util.ClipboardMergeStrategy
import com.example.util.ClipboardVaultManager
import com.example.util.SecurityManager
import com.example.util.VaultArchiveManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ClipboardRestoreTest {

    private lateinit var context: Context
    private lateinit var db: CartinoDatabase
    private lateinit var dao: ClipboardDao
    private lateinit var tempDir: File
    private lateinit var systemClipboard: ClipboardManager

    private val backupPassword = "RestoreStrongPassword!2026".toCharArray()

    @Before
    fun setup(): Unit = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(ClipboardVaultManager.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()

        tempDir = File(context.cacheDir, "clipboard_restore_test").apply {
            deleteRecursively()
            mkdirs()
        }

        setSecurityManagerTestKey(generateAes256Key())
        db = CartinoDatabase.getDatabase(context)
        dao = db.clipboardDao()
        dao.clearAllItems()
        dao.clearAllGroups()

        systemClipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        systemClipboard.setPrimaryClip(ClipData.newPlainText("initial", "SYSTEM_CLIP_UNCHANGED"))
    }

    @After
    fun tearDown(): Unit = runBlocking {
        dao.clearAllItems()
        dao.clearAllGroups()
        tempDir.deleteRecursively()
        setSecurityManagerTestKey(null)
    }

    private fun generateAes256Key(): SecretKey {
        val keyGen = KeyGenerator.getInstance("AES")
        keyGen.init(256)
        return keyGen.generateKey()
    }

    private fun setSecurityManagerTestKey(key: SecretKey?) {
        val field = SecurityManager::class.java.getDeclaredField("cachedSecretKey")
        field.isAccessible = true
        field.set(SecurityManager, key)
    }

    private suspend fun writePayloadToTempFile(
        payload: ClipboardBackupPayload,
        name: String = "test.cclip"
    ): File {
        val file = File(tempDir, name)
        ClipboardBackupManager.writePayloadToUri(
            context = context,
            payload = payload,
            targetUri = Uri.fromFile(file),
            password = backupPassword
        )
        return file
    }

    @Test
    fun roundTripToEmptyDb_reproducesNestedGroupsAndItemsIncludingFreshRecent() = runBlocking {
        val rootGrp = ClipboardBackupGroup(
            id = "src-root",
            name = "مالی",
            parentGroupId = null,
            isFavorite = true,
            createdAt = 10_000L
        )
        val childGrp = ClipboardBackupGroup(
            id = "src-child",
            name = "حساب‌ها",
            parentGroupId = "src-root",
            isFavorite = false,
            createdAt = 20_000L
        )
        val permItem = ClipboardBackupItem(
            id = "src-perm-1",
            groupId = "src-child",
            name = "شبا",
            content = "IR1234567890",
            direction = ClipboardItem.DIRECTION_LTR,
            isSensitive = true,
            isRecent = false,
            contentHash = ClipboardItem.computeContentHash("IR1234567890"),
            createdAt = 11_000L,
            updatedAt = 22_000L
        )
        val rootItem = ClipboardBackupItem(
            id = "src-perm-2",
            groupId = null,
            name = "یادداشت",
            content = "یادداشت ریشه",
            direction = ClipboardItem.DIRECTION_RTL,
            isSensitive = false,
            isRecent = false,
            contentHash = ClipboardItem.computeContentHash("یادداشت ریشه"),
            createdAt = 33_000L,
            updatedAt = 44_000L
        )
        val oldRecentItem = ClipboardBackupItem(
            id = "src-recent-1",
            groupId = null,
            name = "",
            content = "OLD_RECENT_TOKEN",
            direction = ClipboardItem.DIRECTION_AUTO,
            isSensitive = false,
            isRecent = true,
            contentHash = ClipboardItem.computeContentHash("OLD_RECENT_TOKEN"),
            createdAt = 1_000L,
            updatedAt = 2_000L
        )

        val payload = ClipboardBackupPayload(
            timestamp = 50_000L,
            includeRecent = true,
            // Intentionally put child before parent to prove topological order
            groups = listOf(childGrp, rootGrp),
            items = listOf(permItem, rootItem, oldRecentItem)
        )
        val file = writePayloadToTempFile(payload)
        val restoreMoment = 9_000_000_000L

        val report = ClipboardBackupManager.restoreClipboardBackup(
            context = context,
            sourceUri = Uri.fromFile(file),
            password = backupPassword,
            strategy = ClipboardMergeStrategy.SKIP,
            nowMillis = restoreMoment
        )

        assertEquals(2, report.newGroups)
        assertEquals(0, report.reusedGroups)
        assertEquals(2, report.newItems)
        assertEquals(0, report.skippedItems)
        assertEquals(0, report.replacedItems)
        assertEquals(0, report.renamedItems)
        assertEquals(1, report.recentRestored)

        val dbGroups = dao.getAllGroupsList()
        assertEquals(2, dbGroups.size)
        val restoredRoot = dbGroups.first { it.name == "مالی" }
        val restoredChild = dbGroups.first { it.name == "حساب‌ها" }
        assertNull(restoredRoot.parentGroupId)
        assertTrue(restoredRoot.isFavorite)
        assertEquals(restoredRoot.id, restoredChild.parentGroupId)

        val dbPerms = dao.getAllPermanentItemsList()
        assertEquals(2, dbPerms.size)
        val restoredPerm = dbPerms.first { it.name == "شبا" }
        assertEquals(restoredChild.id, restoredPerm.groupId)
        assertTrue(restoredPerm.content.startsWith("ENC:"))
        assertEquals("IR1234567890", SecurityManager.decryptField(restoredPerm.content))
        assertEquals(11_000L, restoredPerm.createdAt)
        assertEquals(22_000L, restoredPerm.updatedAt)
        assertEquals(ClipboardItem.DIRECTION_LTR, restoredPerm.direction)
        assertTrue(restoredPerm.isSensitive)

        val dbRecent = dao.getRecentItemsList()
        assertEquals(1, dbRecent.size)
        val restoredRecent = dbRecent.single()
        assertTrue(restoredRecent.isRecent)
        assertEquals("OLD_RECENT_TOKEN", SecurityManager.decryptField(restoredRecent.content))
        assertEquals(restoreMoment, restoredRecent.createdAt)
        assertEquals(restoreMoment, restoredRecent.updatedAt)
    }

    @Test
    fun mergeIntoPopulatedDb_reusesSameNameSameParentGroupsWithoutDuplication() = runBlocking {
        val existingParent = ClipboardGroup(id = "ex-parent", name = "کاری", parentGroupId = null, createdAt = 100L)
        val existingChild = ClipboardGroup(id = "ex-child", name = "سرورها", parentGroupId = "ex-parent", createdAt = 200L)
        dao.insertGroup(existingParent)
        dao.insertGroup(existingChild)

        val payload = ClipboardBackupPayload(
            groups = listOf(
                ClipboardBackupGroup(id = "b-parent", name = "کاری", parentGroupId = null, createdAt = 500L),
                ClipboardBackupGroup(id = "b-child", name = "سرورها", parentGroupId = "b-parent", createdAt = 600L),
                ClipboardBackupGroup(id = "b-new", name = "جدید", parentGroupId = "b-parent", createdAt = 700L)
            ),
            items = listOf(
                ClipboardBackupItem(
                    id = "i-1",
                    groupId = "b-child",
                    name = "IP",
                    content = "10.0.0.1",
                    createdAt = 800L,
                    updatedAt = 800L
                ),
                ClipboardBackupItem(
                    id = "i-2",
                    groupId = "b-new",
                    name = "کلید",
                    content = "NEW_KEY",
                    createdAt = 900L,
                    updatedAt = 900L
                )
            )
        )
        val file = writePayloadToTempFile(payload)

        val report = ClipboardBackupManager.restoreClipboardBackup(
            context = context,
            sourceUri = Uri.fromFile(file),
            password = backupPassword,
            strategy = ClipboardMergeStrategy.SKIP
        )

        assertEquals(1, report.newGroups)
        assertEquals(2, report.reusedGroups)
        assertEquals(2, report.newItems)

        val allGroups = dao.getAllGroupsList()
        assertEquals(3, allGroups.size)

        val itemsInExistingChild = dao.getPermanentItemsListByGroupId("ex-child")
        assertEquals(1, itemsInExistingChild.size)
        assertEquals("10.0.0.1", SecurityManager.decryptField(itemsInExistingChild.single().content))

        val createdNewGroup = allGroups.first { it.name == "جدید" }
        assertEquals("ex-parent", createdNewGroup.parentGroupId)
        val itemsInNewGroup = dao.getPermanentItemsListByGroupId(createdNewGroup.id)
        assertEquals(1, itemsInNewGroup.size)
        assertEquals("NEW_KEY", SecurityManager.decryptField(itemsInNewGroup.single().content))
    }

    @Test
    fun permanentHashCollision_skipStrategy_skipsDuplicateAndKeepsExisting() = runBlocking {
        val group = ClipboardGroup(id = "g1", name = "لیست", createdAt = 100L)
        dao.insertGroup(group)
        val existing = ClipboardVaultManager.savePermanentItem(
            dao = dao,
            content = "SHARED_SECRET",
            groupId = "g1",
            name = "نام اصلی",
            direction = ClipboardItem.DIRECTION_RTL,
            isSensitive = false,
            nowMillis = 500L
        )!!

        val payload = ClipboardBackupPayload(
            groups = listOf(ClipboardBackupGroup(id = "src-g1", name = "لیست", createdAt = 100L)),
            items = listOf(
                ClipboardBackupItem(
                    id = "src-dup",
                    groupId = "src-g1",
                    name = "نام ورودی",
                    content = "SHARED_SECRET",
                    direction = ClipboardItem.DIRECTION_LTR,
                    isSensitive = true,
                    createdAt = 900L,
                    updatedAt = 900L
                )
            )
        )
        val file = writePayloadToTempFile(payload)

        val report = ClipboardBackupManager.restoreClipboardBackup(
            context = context,
            sourceUri = Uri.fromFile(file),
            password = backupPassword,
            strategy = ClipboardMergeStrategy.SKIP
        )

        assertEquals(0, report.newGroups)
        assertEquals(1, report.reusedGroups)
        assertEquals(0, report.newItems)
        assertEquals(1, report.skippedItems)
        assertEquals(0, report.replacedItems)
        assertEquals(0, report.renamedItems)

        val stored = dao.getPermanentItemsListByGroupId("g1")
        assertEquals(1, stored.size)
        assertEquals(existing.id, stored.single().id)
        assertEquals("نام اصلی", stored.single().name)
        assertEquals(ClipboardItem.DIRECTION_RTL, stored.single().direction)
        assertFalse(stored.single().isSensitive)
    }

    @Test
    fun permanentHashCollision_replaceStrategy_overwritesMetadataAndContentOnExisting() = runBlocking {
        val group = ClipboardGroup(id = "g1", name = "لیست", createdAt = 100L)
        dao.insertGroup(group)
        val existing = ClipboardVaultManager.savePermanentItem(
            dao = dao,
            content = "SHARED_SECRET",
            groupId = "g1",
            name = "نام قدیمی",
            direction = ClipboardItem.DIRECTION_AUTO,
            isSensitive = false,
            nowMillis = 500L
        )!!

        val payload = ClipboardBackupPayload(
            groups = listOf(ClipboardBackupGroup(id = "src-g1", name = "لیست", createdAt = 100L)),
            items = listOf(
                ClipboardBackupItem(
                    id = "src-dup",
                    groupId = "src-g1",
                    name = "نام جایگزین",
                    content = "SHARED_SECRET",
                    direction = ClipboardItem.DIRECTION_LTR,
                    isSensitive = true,
                    createdAt = 900L,
                    updatedAt = 950L
                )
            )
        )
        val file = writePayloadToTempFile(payload)
        val replaceTime = 12_345_678L

        val report = ClipboardBackupManager.restoreClipboardBackup(
            context = context,
            sourceUri = Uri.fromFile(file),
            password = backupPassword,
            strategy = ClipboardMergeStrategy.REPLACE,
            nowMillis = replaceTime
        )

        assertEquals(0, report.newItems)
        assertEquals(0, report.skippedItems)
        assertEquals(1, report.replacedItems)
        assertEquals(0, report.renamedItems)

        val stored = dao.getPermanentItemsListByGroupId("g1")
        assertEquals(1, stored.size)
        assertEquals(existing.id, stored.single().id)
        assertEquals("نام جایگزین", stored.single().name)
        assertEquals(ClipboardItem.DIRECTION_LTR, stored.single().direction)
        assertTrue(stored.single().isSensitive)
        assertEquals(replaceTime, stored.single().updatedAt)
        assertEquals("SHARED_SECRET", SecurityManager.decryptField(stored.single().content))
    }

    @Test
    fun permanentHashCollision_renameStrategy_insertsSecondItemWithUniqueSuffix() = runBlocking {
        val group = ClipboardGroup(id = "g1", name = "لیست", createdAt = 100L)
        dao.insertGroup(group)
        ClipboardVaultManager.savePermanentItem(
            dao = dao,
            content = "SHARED_SECRET",
            groupId = "g1",
            name = "کد",
            nowMillis = 500L
        )!!

        val payload = ClipboardBackupPayload(
            groups = listOf(ClipboardBackupGroup(id = "src-g1", name = "لیست", createdAt = 100L)),
            items = listOf(
                ClipboardBackupItem(
                    id = "src-dup-1",
                    groupId = "src-g1",
                    name = "کد",
                    content = "SHARED_SECRET",
                    createdAt = 900L,
                    updatedAt = 950L
                )
            )
        )
        val out = ByteArrayOutputStream()
        ClipboardBackupManager.writePayloadToStream(payload, out, backupPassword)

        val report = ClipboardBackupManager.restoreClipboardBackup(
            context = context,
            inputStream = ByteArrayInputStream(out.toByteArray()),
            password = backupPassword,
            strategy = ClipboardMergeStrategy.RENAME
        )

        assertEquals(0, report.newItems)
        assertEquals(0, report.skippedItems)
        assertEquals(0, report.replacedItems)
        assertEquals(1, report.renamedItems)

        val stored = dao.getPermanentItemsListByGroupId("g1")
        assertEquals(2, stored.size)
        val names = stored.map { it.name }.toSet()
        assertTrue(names.contains("کد"))
        assertTrue(names.contains("کد (1)"))
    }

    @Test
    fun cycleGuard_andMissingParentGroup_andMissingItemGroup_resolveSafelyToRoot() = runBlocking {
        val payload = ClipboardBackupPayload(
            groups = listOf(
                ClipboardBackupGroup(id = "cyc-a", name = "حلقه الف", parentGroupId = "cyc-b", createdAt = 10L),
                ClipboardBackupGroup(id = "cyc-b", name = "حلقه ب", parentGroupId = "cyc-a", createdAt = 20L),
                ClipboardBackupGroup(id = "self-c", name = "خودحلقه", parentGroupId = "self-c", createdAt = 30L),
                ClipboardBackupGroup(id = "orphan-d", name = "والد گمشده", parentGroupId = "nonexistent-parent", createdAt = 40L)
            ),
            items = listOf(
                ClipboardBackupItem(
                    id = "item-in-cycle",
                    groupId = "cyc-b",
                    name = "در حلقه",
                    content = "CYCLE_SAFE_TEXT",
                    createdAt = 50L,
                    updatedAt = 50L
                ),
                ClipboardBackupItem(
                    id = "item-missing-group",
                    groupId = "nonexistent-group",
                    name = "گروه گمشده",
                    content = "ORPHAN_ITEM_TO_ROOT",
                    createdAt = 60L,
                    updatedAt = 60L
                )
            )
        )
        val file = writePayloadToTempFile(payload)

        val report = ClipboardBackupManager.restoreClipboardBackup(
            context = context,
            sourceUri = Uri.fromFile(file),
            password = backupPassword,
            strategy = ClipboardMergeStrategy.SKIP
        )

        assertEquals(4, report.newGroups)
        assertEquals(2, report.newItems)

        val dbGroups = dao.getAllGroupsList()
        val cycA = dbGroups.first { it.name == "حلقه الف" }
        val cycB = dbGroups.first { it.name == "حلقه ب" }
        val selfC = dbGroups.first { it.name == "خودحلقه" }
        val orphanD = dbGroups.first { it.name == "والد گمشده" }

        // No cycles remain: cyc-a promoted to root, cyc-b under cyc-a; self-c & orphan-d at root
        assertNull(cycA.parentGroupId)
        assertEquals(cycA.id, cycB.parentGroupId)
        assertNull(selfC.parentGroupId)
        assertNull(orphanD.parentGroupId)

        // Verify every group's parent chain terminates cleanly
        val byId = dbGroups.associateBy { it.id }
        for (g in dbGroups) {
            val visited = mutableSetOf<String>()
            var cur: ClipboardGroup? = g
            while (cur != null) {
                assertTrue("Cycle detected in restored DB groups!", visited.add(cur.id))
                cur = cur.parentGroupId?.let { byId[it] }
            }
        }

        val itemInCycle = dao.getAllPermanentItemsList().first { it.name == "در حلقه" }
        assertEquals(cycB.id, itemInCycle.groupId)

        val orphanItem = dao.getAllPermanentItemsList().first { it.name == "گروه گمشده" }
        assertNull(orphanItem.groupId)
    }

    @Test
    fun recentItems_refreshTtlAnchor_dedupeByHash_trimToCap_andSurviveImmediateTtlSweep() = runBlocking {
        // Set tight recent cap = 3 and TTL = 1 hour
        ClipboardVaultManager.setRecentMaxCount(context, 3)
        ClipboardVaultManager.setRecentTtlHours(context, 1)

        val existingRecent = ClipboardVaultManager.recordCopy(
            dao = dao,
            content = "RECENT_SHARED",
            name = "قدیمی",
            nowMillis = 1_000L
        )!!
        ClipboardVaultManager.recordCopy(
            dao = dao,
            content = "RECENT_LOCAL_STAY",
            nowMillis = 2_000L
        )!!

        // Incoming backup has very old timestamps (10L, 20L, 30L)
        val payload = ClipboardBackupPayload(
            includeRecent = true,
            items = listOf(
                ClipboardBackupItem(
                    id = "r-dup",
                    name = "نام تازه",
                    content = "RECENT_SHARED",
                    isRecent = true,
                    createdAt = 10L,
                    updatedAt = 20L
                ),
                ClipboardBackupItem(
                    id = "r-new-1",
                    content = "RECENT_FROM_BACKUP_1",
                    isRecent = true,
                    createdAt = 30L,
                    updatedAt = 40L
                ),
                ClipboardBackupItem(
                    id = "r-new-2",
                    content = "RECENT_FROM_BACKUP_2",
                    isRecent = true,
                    createdAt = 50L,
                    updatedAt = 60L
                )
            )
        )
        val file = writePayloadToTempFile(payload)
        val nowRestore = 10_000_000L

        val report = ClipboardBackupManager.restoreClipboardBackup(
            context = context,
            sourceUri = Uri.fromFile(file),
            password = backupPassword,
            nowMillis = nowRestore
        )

        assertEquals(3, report.recentRestored)

        // Cap = 3 must trim total recent rows from 4 down to 3 (oldest local "RECENT_LOCAL_STAY" trimmed)
        val recents = dao.getRecentItemsList()
        assertEquals(3, recents.size)
        val recentContents = recents.map { SecurityManager.decryptField(it.content) }.toSet()
        assertEquals(setOf("RECENT_SHARED", "RECENT_FROM_BACKUP_1", "RECENT_FROM_BACKUP_2"), recentContents)

        // Deduplicated existing row kept ID and refreshed updatedAt to nowRestore
        val updatedShared = recents.first { SecurityManager.decryptField(it.content) == "RECENT_SHARED" }
        assertEquals(existingRecent.id, updatedShared.id)
        assertEquals("نام تازه", updatedShared.name)
        assertEquals(nowRestore, updatedShared.updatedAt)

        // New recent rows got createdAt = nowRestore and updatedAt = nowRestore
        val fresh1 = recents.first { SecurityManager.decryptField(it.content) == "RECENT_FROM_BACKUP_1" }
        assertEquals(nowRestore, fresh1.createdAt)
        assertEquals(nowRestore, fresh1.updatedAt)

        // Running TTL sweep right after restore (at nowRestore + 1 minute with TTL = 1h) must delete ZERO restored items
        val swept = ClipboardVaultManager.sweepExpiredRecent(dao = dao, ttlHours = 1, nowMillis = nowRestore + 60_000L)
        assertEquals(0, swept)
        assertEquals(3, dao.getRecentItemsList().size)
    }

    @Test
    fun restore_doesNotTouchSystemClipboard_orTotpPrefs_orEncCvaultArtifacts() = runBlocking {
        val prefs = context.getSharedPreferences(ClipboardVaultManager.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putLong("last_enc_backup_timestamp", 777L).commit()

        val payload = ClipboardBackupPayload(
            items = listOf(
                ClipboardBackupItem(
                    id = "i-1",
                    content = "DO_NOT_COPY_TO_SYSTEM",
                    isRecent = false,
                    createdAt = 100L,
                    updatedAt = 100L
                )
            )
        )
        val file = writePayloadToTempFile(payload)

        val report = ClipboardBackupManager.restoreClipboardBackup(
            context = context,
            sourceUri = Uri.fromFile(file),
            password = backupPassword
        )
        assertEquals(1, report.newItems)

        // System clipboard untouched
        assertEquals("SYSTEM_CLIP_UNCHANGED", systemClipboard.primaryClip?.getItemAt(0)?.text?.toString())
        // Backup timestamps untouched & no TOTP prefs written
        assertEquals(777L, prefs.getLong("last_enc_backup_timestamp", -1L))
        assertFalse(prefs.contains("totp_secret"))
        assertFalse(prefs.contains("totp_enabled"))
        assertEquals(5, BackupSyncManager.CURRENT_PAYLOAD_VERSION)
        assertEquals(2, VaultArchiveManager.FORMAT_VERSION)
    }

    @Test
    fun atomicity_badPayloadOrTransactionError_leavesDatabaseUntouchedWithZeroInserts() = runBlocking {
        val preGroup = ClipboardGroup(id = "pre-g", name = "موجود", createdAt = 100L)
        dao.insertGroup(preGroup)
        ClipboardVaultManager.savePermanentItem(dao, "PRE_EXISTING_CONTENT", "pre-g", name = "موجود", nowMillis = 200L)

        // Case 1: Wrong password -> AEADBadTagException, 0 changes
        val validFile = writePayloadToTempFile(
            ClipboardBackupPayload(
                groups = listOf(ClipboardBackupGroup(id = "new-g", name = "جدید", createdAt = 300L)),
                items = listOf(ClipboardBackupItem(id = "new-i", groupId = "new-g", content = "NEW_DATA", createdAt = 400L, updatedAt = 400L))
            )
        )
        try {
            ClipboardBackupManager.restoreClipboardBackup(
                context = context,
                sourceUri = Uri.fromFile(validFile),
                password = "WrongPassword!12345".toCharArray()
            )
            fail("Expected AEADBadTagException")
        } catch (_: AEADBadTagException) {
            // expected
        }
        assertEquals(1, dao.getAllGroupsList().size)
        assertEquals(1, dao.getAllItemsList().size)

        // Case 2: Invalid kind/version payload -> ClipboardBackupFormatException, 0 changes
        try {
            ClipboardBackupManager.restoreFromPayload(
                db = db,
                payload = ClipboardBackupPayload(
                    kind = "wrong_kind",
                    groups = listOf(ClipboardBackupGroup(id = "new-g", name = "جدید", createdAt = 300L)),
                    items = listOf(ClipboardBackupItem(id = "new-i", groupId = "new-g", content = "NEW_DATA", createdAt = 400L, updatedAt = 400L))
                )
            )
            fail("Expected ClipboardBackupFormatException")
        } catch (_: ClipboardBackupFormatException) {
            // expected
        }
        assertEquals(1, dao.getAllGroupsList().size)
        assertEquals(1, dao.getAllItemsList().size)

        // Case 3: Mid-transaction failure (device KeyStore missing while encrypting 1st item after group insert) -> Room rolls back new group too!
        val isolatedDb = Room.inMemoryDatabaseBuilder(context, CartinoDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val isolatedDao = isolatedDb.clipboardDao()
            isolatedDao.insertGroup(preGroup)
            setSecurityManagerTestKey(null)
            var failed = false
            try {
                ClipboardBackupManager.restoreFromPayload(
                    db = isolatedDb,
                    payload = ClipboardBackupPayload(
                        groups = listOf(ClipboardBackupGroup(id = "tx-g", name = "گروه تراکنش", createdAt = 300L)),
                        items = listOf(
                            ClipboardBackupItem(
                                id = "tx-i",
                                groupId = "tx-g",
                                name = "آیتم تراکنش",
                                content = "NEEDS_KEYSTORE",
                                createdAt = 400L,
                                updatedAt = 400L
                            )
                        )
                    )
                )
            } catch (_: IllegalStateException) {
                failed = true
            }
            assertTrue(failed)
            assertEquals("Transaction rollback must undo newly inserted group!", 1, isolatedDao.getAllGroupsList().size)
            assertEquals("pre-g", isolatedDao.getAllGroupsList().single().id)
            assertEquals(0, isolatedDao.getAllItemsList().size)
        } finally {
            isolatedDb.close()
        }
    }

    @Test
    fun askUserStrategy_appliesCallbackDecisionsPerConflict_andDefaultsToSkipWithoutCallback() = runBlocking {
        val group = ClipboardGroup(id = "g1", name = "مشترک", createdAt = 100L)
        dao.insertGroup(group)
        val item1 = ClipboardVaultManager.savePermanentItem(
            dao = dao,
            content = "CONFLICT_ALPHA",
            groupId = "g1",
            name = "آلفا",
            isSensitive = false,
            nowMillis = 200L
        )!!
        val item2 = ClipboardVaultManager.savePermanentItem(
            dao = dao,
            content = "CONFLICT_BETA",
            groupId = "g1",
            name = "بتا",
            nowMillis = 300L
        )!!
        val item3 = ClipboardVaultManager.savePermanentItem(
            dao = dao,
            content = "CONFLICT_GAMMA",
            groupId = "g1",
            name = "گاما",
            nowMillis = 400L
        )!!

        val payload = ClipboardBackupPayload(
            groups = listOf(ClipboardBackupGroup(id = "b-g1", name = "مشترک", createdAt = 100L)),
            items = listOf(
                ClipboardBackupItem(
                    id = "inc-1",
                    groupId = "b-g1",
                    name = "آلفا جایگزین",
                    content = "CONFLICT_ALPHA",
                    isSensitive = true,
                    createdAt = 500L,
                    updatedAt = 500L
                ),
                ClipboardBackupItem(
                    id = "inc-2",
                    groupId = "b-g1",
                    name = "بتا",
                    content = "CONFLICT_BETA",
                    createdAt = 600L,
                    updatedAt = 600L
                ),
                ClipboardBackupItem(
                    id = "inc-3",
                    groupId = "b-g1",
                    name = "گاما ردشده",
                    content = "CONFLICT_GAMMA",
                    createdAt = 700L,
                    updatedAt = 700L
                ),
                ClipboardBackupItem(
                    id = "inc-4",
                    groupId = "b-g1",
                    name = "دلتا جدید",
                    content = "BRAND_NEW_DELTA",
                    createdAt = 800L,
                    updatedAt = 800L
                )
            )
        )
        val file = writePayloadToTempFile(payload)

        // 1. Without callback -> ASK_USER acts as SKIP on all 3 conflicts, inserts only new item
        val noCallbackReport = ClipboardBackupManager.restoreClipboardBackup(
            context = context,
            sourceUri = Uri.fromFile(file),
            password = backupPassword,
            strategy = ClipboardMergeStrategy.ASK_USER,
            onConflict = null
        )
        assertEquals(1, noCallbackReport.reusedGroups)
        assertEquals(1, noCallbackReport.newItems)
        assertEquals(3, noCallbackReport.skippedItems)
        assertEquals(0, noCallbackReport.replacedItems)
        assertEquals(0, noCallbackReport.renamedItems)

        // 2. With suspend callback -> applies REPLACE on ALPHA, RENAME on BETA, SKIP on GAMMA
        val seenConflicts = mutableListOf<String>()
        val callbackReport = ClipboardBackupManager.restoreClipboardBackup(
            context = context,
            sourceUri = Uri.fromFile(file),
            password = backupPassword,
            strategy = ClipboardMergeStrategy.ASK_USER,
            nowMillis = 5_000_000L
        ) { info ->
            seenConflicts.add(info.incomingItem.content)
            assertEquals(4, info.totalConflicts)
            assertFalse(info.existingItem.content.startsWith("ENC:"))
            when (info.incomingItem.content) {
                "CONFLICT_ALPHA" -> ClipboardMergeStrategy.REPLACE
                "CONFLICT_BETA" -> ClipboardMergeStrategy.RENAME
                "CONFLICT_GAMMA" -> ClipboardMergeStrategy.SKIP
                else -> ClipboardMergeStrategy.SKIP
            }
        }

        assertEquals(listOf("CONFLICT_ALPHA", "CONFLICT_BETA", "CONFLICT_GAMMA", "BRAND_NEW_DELTA"), seenConflicts)
        assertEquals(0, callbackReport.newItems)
        assertEquals(2, callbackReport.skippedItems) // GAMMA + DELTA
        assertEquals(1, callbackReport.replacedItems) // ALPHA
        assertEquals(1, callbackReport.renamedItems)  // BETA

        val itemsAfter = dao.getPermanentItemsListByGroupId("g1")
        assertEquals(5, itemsAfter.size) // existing: alpha, beta, gamma, delta + renamed beta (1)
        val alphaAfter = itemsAfter.first { it.id == item1.id }
        assertEquals("آلفا جایگزین", alphaAfter.name)
        assertTrue(alphaAfter.isSensitive)

        val gammaAfter = itemsAfter.first { it.id == item3.id }
        assertEquals("گاما", gammaAfter.name)

        assertTrue(itemsAfter.any { it.id != item2.id && it.name == "بتا (1)" })
    }
}
