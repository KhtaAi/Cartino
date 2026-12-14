package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CartinoDatabase
import com.example.data.local.ClipboardDao
import com.example.data.model.ClipboardGroup
import com.example.data.model.ClipboardItem
import com.example.util.ClipboardCascadeDeleteResult
import com.example.util.ClipboardCascadeStats
import com.example.util.ClipboardVaultManager
import com.example.util.SecurityManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ClipboardVaultManagerTest {

    private lateinit var context: Context
    private lateinit var db: CartinoDatabase
    private lateinit var dao: ClipboardDao
    private val fileBackedDbName = "test_clipboard_disk.db"

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(ClipboardVaultManager.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        context.deleteDatabase(fileBackedDbName)

        // Inject real AES-256 SecretKey into SecurityManager cache so encryptField/decryptField
        // exercise genuine AES/GCM/NoPadding without requiring hardware AndroidKeyStore on JVM.
        val keyGen = KeyGenerator.getInstance("AES")
        keyGen.init(256)
        val secretKey: SecretKey = keyGen.generateKey()
        setSecurityManagerTestKey(secretKey)

        db = Room.inMemoryDatabaseBuilder(context, CartinoDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.clipboardDao()
    }

    @After
    fun tearDown() {
        db.close()
        context.deleteDatabase(fileBackedDbName)
        setSecurityManagerTestKey(null)
    }

    private fun setSecurityManagerTestKey(key: SecretKey?) {
        val field = SecurityManager::class.java.getDeclaredField("cachedSecretKey")
        field.isAccessible = true
        field.set(SecurityManager, key)
    }

    @Test
    fun encryptionRoundTrip_andNoPlaintextPersistedOnDisk() = runBlocking {
        val secretText = "MyUltraSecretIBAN_IR820540102680020817909002"
        val diskDb = Room.databaseBuilder(context, CartinoDatabase::class.java, fileBackedDbName)
            .allowMainThreadQueries()
            .build()

        try {
            val diskDao = diskDb.clipboardDao()
            val saved = ClipboardVaultManager.recordCopy(
                dao = diskDao,
                content = secretText,
                name = "شبا محرمانه",
                direction = ClipboardItem.DIRECTION_LTR,
                isSensitive = true,
                nowMillis = 1_000_000L
            )
            assertNotNull(saved)
            assertEquals(secretText, saved!!.content)
            assertEquals(ClipboardItem.computeContentHash(secretText), saved.contentHash)

            // Stored entity in Room must be encrypted with ENC: prefix
            val rawStored = diskDao.getItemById(saved.id)
            assertNotNull(rawStored)
            assertTrue(rawStored!!.content.startsWith("ENC:"))
            assertFalse(rawStored.content.contains(secretText))

            // Decrypted reads return exact plaintext
            val decrypted = ClipboardVaultManager.getDecryptedItemById(diskDao, saved.id)
            assertEquals(secretText, decrypted?.content)

            val recentList = ClipboardVaultManager.observeRecentItems(diskDao).first()
            assertEquals(1, recentList.size)
            assertEquals(secretText, recentList.first().content)

            // Force SQLite checkpoint/close and inspect raw DB file bytes on disk
            diskDb.close()
            val dbFile: File = context.getDatabasePath(fileBackedDbName)
            assertTrue(dbFile.exists())
            val rawDiskText = dbFile.readBytes().toString(Charsets.UTF_8)
            assertFalse("Plaintext must never appear in SQLite file on disk", rawDiskText.contains(secretText))
            assertTrue(rawDiskText.contains("ENC:"))
        } finally {
            if (diskDb.isOpen) {
                diskDb.close()
            }
        }
    }

    @Test
    fun recordCopy_dedupesByContentHashInRecent_andMovesToTop() = runBlocking {
        val first = ClipboardVaultManager.recordCopy(
            dao = dao,
            content = "متن اول",
            nowMillis = 1_000L
        )!!
        val second = ClipboardVaultManager.recordCopy(
            dao = dao,
            content = "متن دوم",
            nowMillis = 2_000L
        )!!

        // Re-copying "متن اول" at t=3_000 must NOT insert a new row; it updates updatedAt and moves to top
        val reCopied = ClipboardVaultManager.recordCopy(
            dao = dao,
            content = "متن اول",
            nowMillis = 3_000L
        )!!

        assertEquals(first.id, reCopied.id)
        assertEquals(1_000L, reCopied.createdAt)
        assertEquals(3_000L, reCopied.updatedAt)
        assertEquals(2, dao.countRecentItems())

        val ordered = ClipboardVaultManager.observeRecentItems(dao).first()
        assertEquals(listOf(first.id, second.id), ordered.map { it.id })
        assertEquals(listOf("متن اول", "متن دوم"), ordered.map { it.content })
    }

    @Test
    fun recordCopy_enforcesDefaultMaxCount25_andCustomLimit_droppingOldest() = runBlocking {
        // Default limit = 25
        for (i in 1..30) {
            ClipboardVaultManager.recordCopy(
                dao = dao,
                content = "item-$i",
                nowMillis = i * 1_000L
            )
        }

        val defaultRecents = ClipboardVaultManager.observeRecentItems(dao).first()
        assertEquals(25, defaultRecents.size)
        assertEquals("item-30", defaultRecents.first().content)
        assertEquals("item-6", defaultRecents.last().content)

        // Custom smaller limit = 3
        ClipboardVaultManager.recordCopy(
            dao = dao,
            content = "item-31",
            maxRecentCount = 3,
            nowMillis = 31_000L
        )
        val trimmed = ClipboardVaultManager.observeRecentItems(dao).first()
        assertEquals(listOf("item-31", "item-30", "item-29"), trimmed.map { it.content })
    }

    @Test
    fun sweepExpiredRecent_enforces24HourTtlOnUpdatedAt_preservingBoundaryAndPermanent() = runBlocking {
        val t0 = 1_000_000L
        val hour = ClipboardVaultManager.HOUR_MILLIS

        val oldest = ClipboardVaultManager.recordCopy(dao = dao, content = "oldest", nowMillis = t0)!!
        val boundaryPlusOne = ClipboardVaultManager.recordCopy(dao = dao, content = "boundary+1", nowMillis = t0 + 1L)!!
        val fresh = ClipboardVaultManager.recordCopy(dao = dao, content = "fresh", nowMillis = t0 + 2L * hour)!!

        // Exact 24h boundary: updatedAt == now - 24h must survive
        val sweptAtExactBoundary = ClipboardVaultManager.sweepExpiredRecent(
            dao = dao,
            ttlHours = 24,
            nowMillis = t0 + 24L * hour
        )
        assertEquals(0, sweptAtExactBoundary)
        assertEquals(3, dao.countRecentItems())

        // 1ms past 24h: only 'oldest' (updatedAt < cutoff) expires; 'boundary+1' and 'fresh' survive
        val sweptPastBoundary = ClipboardVaultManager.sweepExpiredRecent(
            dao = dao,
            ttlHours = 24,
            nowMillis = t0 + 24L * hour + 1L
        )
        assertEquals(1, sweptPastBoundary)
        assertNull(dao.getItemById(oldest.id))
        assertNotNull(dao.getItemById(boundaryPlusOne.id))
        assertNotNull(dao.getItemById(fresh.id))
    }

    @Test
    fun recentAndPermanentSeparation_savePermanentMovesItem_andSurvivesTtlCapAndRedupe() = runBlocking {
        val group = ClipboardGroup(id = "grp-1", name = "بانکی", isFavorite = true)
        dao.insertGroup(group)

        val recent = ClipboardVaultManager.recordCopy(
            dao = dao,
            content = "IR11223344556677889900",
            nowMillis = 1_000L
        )!!
        assertTrue(recent.isRecent)
        assertNull(recent.groupId)

        // Convert to permanent
        val permanent = ClipboardVaultManager.savePermanent(
            dao = dao,
            itemId = recent.id,
            groupId = group.id,
            name = "شماره شبا",
            direction = ClipboardItem.DIRECTION_LTR,
            isSensitive = true,
            nowMillis = 2_000L
        )
        assertNotNull(permanent)
        assertFalse(permanent!!.isRecent)
        assertEquals(group.id, permanent.groupId)
        assertEquals("شماره شبا", permanent.name)
        assertEquals("IR11223344556677889900", permanent.content)

        // Absent from recent, present in permanent
        assertEquals(0, dao.countRecentItems())
        assertTrue(ClipboardVaultManager.observeRecentItems(dao).first().isEmpty())
        val permInGroup = ClipboardVaultManager.observePermanentItemsByGroup(dao, group.id).first()
        assertEquals(1, permInGroup.size)
        assertEquals(permanent.id, permInGroup.first().id)

        // Far-future TTL sweep must NOT delete permanent item
        val swept = ClipboardVaultManager.sweepExpiredRecent(
            dao = dao,
            ttlHours = 24,
            nowMillis = 10_000L * ClipboardVaultManager.HOUR_MILLIS
        )
        assertEquals(0, swept)
        assertNotNull(dao.getItemById(permanent.id))

        // Re-copying the exact same text creates a distinct recent item without touching the permanent one
        val reRecent = ClipboardVaultManager.recordCopy(
            dao = dao,
            content = "IR11223344556677889900",
            nowMillis = 5_000L
        )!!
        assertTrue(reRecent.isRecent)
        assertTrue(reRecent.id != permanent.id)
        assertEquals(1, dao.countRecentItems())
        assertEquals(1, ClipboardVaultManager.observePermanentItems(dao).first().size)

        // Exceeding recent cap must NOT evict permanent item
        for (i in 1..30) {
            ClipboardVaultManager.recordCopy(
                dao = dao,
                content = "noise-$i",
                maxRecentCount = 25,
                nowMillis = 10_000L + i
            )
        }
        assertEquals(25, dao.countRecentItems())
        assertNotNull(dao.getItemById(permanent.id))
    }

    @Test
    fun deleteGroupCascade_deletesNestedSubgroupsAndItemsWithAccurateRecursiveCounts() = runBlocking {
        val root = ClipboardGroup(id = "g-root", name = "کاری")
        val child1 = ClipboardGroup(id = "g-c1", name = "مشتریان", parentGroupId = root.id)
        val grandChild1 = ClipboardGroup(id = "g-gc1", name = "قراردادها", parentGroupId = child1.id)
        val child2 = ClipboardGroup(id = "g-c2", name = "فاکتورها", parentGroupId = root.id)
        val unrelated = ClipboardGroup(id = "g-other", name = "شخصی")

        listOf(root, child1, grandChild1, child2, unrelated).forEach { dao.insertGroup(it) }

        val iRoot = ClipboardVaultManager.savePermanentItem(dao, "root-item", root.id, "r1")!!
        val iC1a = ClipboardVaultManager.savePermanentItem(dao, "c1-item-a", child1.id, "c1a")!!
        val iC1b = ClipboardVaultManager.savePermanentItem(dao, "c1-item-b", child1.id, "c1b")!!
        val iGc1a = ClipboardVaultManager.savePermanentItem(dao, "gc1-item-a", grandChild1.id, "gc1a")!!
        val iGc1b = ClipboardVaultManager.savePermanentItem(dao, "gc1-item-b", grandChild1.id, "gc1b")!!
        val iGc1c = ClipboardVaultManager.savePermanentItem(dao, "gc1-item-c", grandChild1.id, "gc1c")!!
        val iC2 = ClipboardVaultManager.savePermanentItem(dao, "c2-item", child2.id, "c2")!!

        val iOther1 = ClipboardVaultManager.savePermanentItem(dao, "other-1", unrelated.id, "o1")!!
        val iOther2 = ClipboardVaultManager.savePermanentItem(dao, "other-2", unrelated.id, "o2")!!
        val iRootPerm = ClipboardVaultManager.savePermanentItem(dao, "ungrouped-perm", null, "up")!!
        val iRecent = ClipboardVaultManager.recordCopy(dao, "recent-keep", nowMillis = 9_999L)!!

        val stats = ClipboardVaultManager.countGroupCascadeStats(dao, root.id)
        assertEquals(ClipboardCascadeStats(groupCount = 4, itemCount = 7), stats)

        val result = ClipboardVaultManager.deleteGroupCascade(dao, root.id)
        assertEquals(ClipboardCascadeDeleteResult(deletedGroupCount = 4, deletedItemCount = 7), result)

        // Target subtree groups & items removed
        listOf(root.id, child1.id, grandChild1.id, child2.id).forEach { gid ->
            assertNull(dao.getGroupById(gid))
        }
        listOf(iRoot.id, iC1a.id, iC1b.id, iGc1a.id, iGc1b.id, iGc1c.id, iC2.id).forEach { iid ->
            assertNull(dao.getItemById(iid))
        }

        // Unrelated group, ungrouped permanent item, and recent item preserved
        assertNotNull(dao.getGroupById(unrelated.id))
        assertNotNull(dao.getItemById(iOther1.id))
        assertNotNull(dao.getItemById(iOther2.id))
        assertNotNull(dao.getItemById(iRootPerm.id))
        assertNotNull(dao.getItemById(iRecent.id))

        // Non-existent group returns zero counts
        assertEquals(
            ClipboardCascadeDeleteResult(deletedGroupCount = 0, deletedItemCount = 0),
            ClipboardVaultManager.deleteGroupCascade(dao, "does-not-exist")
        )
    }

    @Test
    fun preferences_haveExpectedDefaults_andInAppCaptureToggleGatesRecordCopy() = runBlocking {
        assertTrue(ClipboardVaultManager.isInAppCopyCaptureEnabled(context))
        assertFalse(ClipboardVaultManager.isReadSystemClipboardOnOpenEnabled(context))
        assertEquals(25, ClipboardVaultManager.getRecentMaxCount(context))
        assertEquals(24, ClipboardVaultManager.getRecentTtlHours(context))

        // Blank text is never recorded
        assertNull(ClipboardVaultManager.recordCopy(context, "   "))

        // Disabling in-app copy capture prevents recording
        ClipboardVaultManager.setInAppCopyCaptureEnabled(context, false)
        assertFalse(ClipboardVaultManager.isInAppCopyCaptureEnabled(context))
        val skipped = ClipboardVaultManager.recordCopy(
            context = context,
            content = "should-not-record",
            nowMillis = 1_000L
        )
        assertNull(skipped)
        assertEquals(0, CartinoDatabase.getDatabase(context).clipboardDao().countRecentItems())

        // Re-enabling allows recording via Context overload
        ClipboardVaultManager.setInAppCopyCaptureEnabled(context, true)
        ClipboardVaultManager.setReadSystemClipboardOnOpenEnabled(context, true)
        ClipboardVaultManager.setRecentMaxCount(context, 10)
        ClipboardVaultManager.setRecentTtlHours(context, 12)

        assertTrue(ClipboardVaultManager.isReadSystemClipboardOnOpenEnabled(context))
        assertEquals(10, ClipboardVaultManager.getRecentMaxCount(context))
        assertEquals(12, ClipboardVaultManager.getRecentTtlHours(context))

        val contextDb = CartinoDatabase.getDatabase(context)
        contextDb.clipboardDao().clearAllItems()
        val recorded = ClipboardVaultManager.recordCopy(
            context = context,
            content = "recorded-via-context",
            nowMillis = 2_000L
        )
        assertNotNull(recorded)
        assertEquals("recorded-via-context", recorded!!.content)
        assertEquals(1, contextDb.clipboardDao().countRecentItems())
        contextDb.clipboardDao().clearAllItems()
    }
}
