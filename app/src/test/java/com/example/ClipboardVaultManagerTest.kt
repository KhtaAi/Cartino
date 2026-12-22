package com.example

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CartinoDatabase
import com.example.data.local.ClipboardDao
import com.example.data.model.ClipboardGroup
import com.example.data.model.ClipboardItem
import com.example.ui.CartinoViewModel
import com.example.util.ClipboardCascadeDeleteResult
import com.example.util.ClipboardCascadeStats
import com.example.util.ClipboardMediaStorage
import com.example.util.ClipboardMediaTooLargeException
import com.example.util.ClipboardVaultManager
import com.example.util.SecurityManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ClipboardVaultManagerTest {

    private lateinit var context: Context
    private lateinit var db: CartinoDatabase
    private lateinit var dao: ClipboardDao
    private val fileBackedDbName = "test_clipboard_disk.db"
    private lateinit var mediaSourceTempDir: File
    private lateinit var testMediaSecretKey: SecretKey

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(ClipboardVaultManager.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        context.deleteDatabase(fileBackedDbName)
        mediaSourceTempDir = File(context.cacheDir, "clipboard_vault_media_sources").apply {
            deleteRecursively()
            mkdirs()
        }
        ClipboardMediaStorage.getMediaDirectory(context).deleteRecursively()
        ClipboardMediaStorage.getMediaDirectory(context)

        // Inject real AES-256 SecretKey into SecurityManager cache so encryptField/decryptField
        // exercise genuine AES/GCM/NoPadding without requiring hardware AndroidKeyStore on JVM.
        val keyGen = KeyGenerator.getInstance("AES")
        keyGen.init(256)
        val secretKey: SecretKey = keyGen.generateKey()
        testMediaSecretKey = keyGen.generateKey()
        setSecurityManagerTestKey(secretKey)
        ClipboardMediaStorage.setTestKeyProviderForTesting { testMediaSecretKey }
        ClipboardMediaStorage.setTestAvailableSpaceProviderForTesting(null)

        runBlocking {
            val appDao = CartinoDatabase.getDatabase(context).clipboardDao()
            appDao.clearAllItems()
            appDao.clearAllGroups()
        }

        db = Room.inMemoryDatabaseBuilder(context, CartinoDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.clipboardDao()
    }

    @After
    fun tearDown() {
        runBlocking {
            ClipboardVaultManager.awaitPendingJobsForTesting()
            val appDao = CartinoDatabase.getDatabase(context).clipboardDao()
            appDao.clearAllItems()
            appDao.clearAllGroups()
        }
        db.close()
        context.deleteDatabase(fileBackedDbName)
        setSecurityManagerTestKey(null)
        ClipboardMediaStorage.setTestAvailableSpaceProviderForTesting(null)
        ClipboardMediaStorage.setTestKeyProviderForTesting(null)
        ClipboardMediaStorage.getMediaDirectory(context).deleteRecursively()
        mediaSourceTempDir.deleteRecursively()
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
        assertTrue(ClipboardVaultManager.isReadSystemClipboardOnOpenEnabled(context))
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

    @Test
    fun savePermanentImageFromUri_encryptsMediaFile_insertsMediaRow_andFailsLoudWithoutPartialRow() = runBlocking {
        val appDao = CartinoDatabase.getDatabase(context).clipboardDao()
        val group = ClipboardGroup(id = "grp-perm-img", name = "تصاویر دائمی")
        appDao.insertGroup(group)

        val imageBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47) + Random(42).nextBytes(48 * 1024)
        val sourceFile = createTempImageFile("manual_saved.png", imageBytes)
        val expectedSha = sha256Hex(imageBytes)

        val saved = ClipboardVaultManager.savePermanentImageFromUri(
            context = context,
            uri = Uri.fromFile(sourceFile),
            groupId = group.id,
            name = "اسکرین‌شات مهم",
            isSensitive = true,
            nowMillis = 5_000L
        )

        assertFalse(saved.isRecent)
        assertTrue(saved.isImage)
        assertEquals(group.id, saved.groupId)
        assertEquals("اسکرین‌شات مهم", saved.name)
        assertEquals("", saved.content)
        assertEquals("image/png", saved.mimeType)
        assertEquals(imageBytes.size.toLong(), saved.sizeBytes)
        assertEquals(expectedSha, saved.sha256)
        assertEquals(expectedSha, saved.contentHash)
        assertNotNull(saved.storageName)
        assertTrue(ClipboardMediaStorage.exists(context, saved.storageName!!))

        val decrypted = ClipboardMediaStorage.openDecryptedInputStream(context, saved.storageName!!).use {
            it.readBytes()
        }
        assertArrayEquals(imageBytes, decrypted)

        // Insufficient space failure: must fail loud with Persian message and insert zero extra DB rows or files
        ClipboardMediaStorage.setTestAvailableSpaceProviderForTesting { 64L }
        try {
            ClipboardVaultManager.savePermanentImageFromUri(
                context = context,
                uri = Uri.fromFile(sourceFile),
                groupId = group.id,
                name = "should-fail-space"
            )
            fail("Expected IOException on insufficient space")
        } catch (expected: IOException) {
            assertTrue(expected.message?.contains("فضای خالی") == true)
        } finally {
            ClipboardMediaStorage.setTestAvailableSpaceProviderForTesting(null)
        }

        // Size limit failure: >25MB (or custom limit) must fail loud without inserting DB row or leaving files
        val overLimitFile = createTempImageFile("oversized.jpg", Random(99).nextBytes(2048))
        try {
            ClipboardVaultManager.savePermanentImageFromUri(
                context = context,
                uri = Uri.fromFile(overLimitFile),
                groupId = group.id,
                maxImageBytes = 1024L
            )
            fail("Expected ClipboardMediaTooLargeException on oversized image")
        } catch (expected: ClipboardMediaTooLargeException) {
            assertTrue(expected.message?.contains("سقف مجاز") == true)
        }

        assertEquals(1, appDao.getAllPermanentItemsList().size)
        val diskFiles = ClipboardMediaStorage.getMediaDirectory(context).listFiles().orEmpty()
        assertEquals(listOf(saved.storageName), diskFiles.map { it.name })
    }

    @Test
    fun recordImageCopy_dedupesBySha256_bumpsUpdatedAt_andLeavesNoOrphanMediaFile() = runBlocking {
        val appDao = CartinoDatabase.getDatabase(context).clipboardDao()
        val imgOneBytes = Random(101).nextBytes(24 * 1024)
        val imgTwoBytes = Random(202).nextBytes(18 * 1024)

        val imgOneFileA = createTempImageFile("clip_one_a.png", imgOneBytes)
        val imgOneFileB = createTempImageFile("clip_one_b.png", imgOneBytes)
        val imgTwoFile = createTempImageFile("clip_two.webp", imgTwoBytes)

        val first = ClipboardVaultManager.recordImageCopy(
            context = context,
            uri = Uri.fromFile(imgOneFileA),
            nowMillis = 1_000L
        )!!
        val second = ClipboardVaultManager.recordImageCopy(
            context = context,
            uri = Uri.fromFile(imgTwoFile),
            nowMillis = 2_000L
        )!!

        // Re-copying identical image bytes from another URI dedupes on sha256, bumps updatedAt, and leaves no orphan
        val recopied = ClipboardVaultManager.recordImageCopy(
            context = context,
            uri = Uri.fromFile(imgOneFileB),
            nowMillis = 5_000L
        )!!

        assertEquals(first.id, recopied.id)
        assertEquals(first.storageName, recopied.storageName)
        assertEquals(1_000L, recopied.createdAt)
        assertEquals(5_000L, recopied.updatedAt)
        assertEquals(2, appDao.countRecentItems())

        val ordered = ClipboardVaultManager.observeRecentItems(context).first()
        assertEquals(listOf(first.id, second.id), ordered.map { it.id })

        val mediaFilesOnDisk = ClipboardMediaStorage.getMediaDirectory(context).listFiles().orEmpty()
        assertEquals(setOf(first.storageName!!, second.storageName!!), mediaFilesOnDisk.map { it.name }.toSet())

        val decrypted = ClipboardMediaStorage.openDecryptedInputStream(context, recopied.storageName!!).use {
            it.readBytes()
        }
        assertArrayEquals(imgOneBytes, decrypted)
    }

    @Test
    fun sweepExpiredRecent_context_deletesExpiredImageRowsAndMediaFiles_preservingFreshAndPermanent() = runBlocking {
        val appDao = CartinoDatabase.getDatabase(context).clipboardDao()
        val t0 = 100L * ClipboardVaultManager.HOUR_MILLIS
        val hour = ClipboardVaultManager.HOUR_MILLIS
        ClipboardVaultManager.setRecentTtlHours(context, 24)
        ClipboardVaultManager.setRecentMaxCount(context, 25)

        val expiredBytes = Random(1).nextBytes(4096)
        val freshBytes = Random(2).nextBytes(4096)
        val permBytes = Random(3).nextBytes(4096)

        val expiredImg = ClipboardVaultManager.recordImageCopyFromBytes(
            context = context,
            bytes = expiredBytes,
            mimeType = "image/png",
            nowMillis = t0
        )!!
        val freshImg = ClipboardVaultManager.recordImageCopyFromBytes(
            context = context,
            bytes = freshBytes,
            mimeType = "image/jpeg",
            nowMillis = t0 + 2L * hour
        )!!
        val permImg = ClipboardVaultManager.savePermanentImageFromUri(
            context = context,
            uri = Uri.fromFile(createTempImageFile("perm_ttl.png", permBytes)),
            groupId = null,
            nowMillis = t0
        )

        val swept = ClipboardVaultManager.sweepExpiredRecent(
            context = context,
            nowMillis = t0 + 24L * hour + 1L
        )

        assertEquals(1, swept)
        assertNull(appDao.getItemById(expiredImg.id))
        assertFalse(ClipboardMediaStorage.exists(context, expiredImg.storageName!!))

        assertNotNull(appDao.getItemById(freshImg.id))
        assertTrue(ClipboardMediaStorage.exists(context, freshImg.storageName!!))
        assertNotNull(appDao.getItemById(permImg.id))
        assertTrue(ClipboardMediaStorage.exists(context, permImg.storageName!!))
    }

    @Test
    fun enforceRecentLimit_trimsTextAndImagesIndependently_andDeletesTrimmedMediaFiles() = runBlocking {
        val appDao = CartinoDatabase.getDatabase(context).clipboardDao()
        ClipboardVaultManager.setRecentMaxCount(context, 25)
        ClipboardVaultManager.setRecentImageMaxCount(context, 30)
        ClipboardVaultManager.setRecentTtlHours(context, 24)

        val img1 = ClipboardVaultManager.recordImageCopyFromBytes(
            context = context,
            bytes = Random(11).nextBytes(3072),
            mimeType = "image/png",
            nowMillis = 1_000L
        )!!
        val img2 = ClipboardVaultManager.recordImageCopyFromBytes(
            context = context,
            bytes = Random(22).nextBytes(3072),
            mimeType = "image/png",
            nowMillis = 2_000L
        )!!
        val img3 = ClipboardVaultManager.recordImageCopyFromBytes(
            context = context,
            bytes = Random(33).nextBytes(3072),
            mimeType = "image/png",
            nowMillis = 3_000L
        )!!

        val txt1 = ClipboardVaultManager.recordCopy(context, "text-1", nowMillis = 4_000L)!!
        val txt2 = ClipboardVaultManager.recordCopy(context, "text-2", nowMillis = 5_000L)!!
        val txt3 = ClipboardVaultManager.recordCopy(context, "text-3", nowMillis = 6_000L)!!

        // Trimming text cap to 2 must ONLY remove oldest text (txt1) and leave all 3 images untouched
        val textTrimmed = ClipboardVaultManager.enforceRecentLimit(
            context = context,
            maxRecentCount = 2,
            maxRecentImageCount = 30
        )
        assertEquals(1, textTrimmed)
        assertNull(appDao.getItemById(txt1.id))
        assertNotNull(appDao.getItemById(txt2.id))
        assertNotNull(appDao.getItemById(txt3.id))
        assertEquals(3, appDao.countRecentImageItems())
        assertTrue(ClipboardMediaStorage.exists(context, img1.storageName!!))
        assertTrue(ClipboardMediaStorage.exists(context, img2.storageName!!))
        assertTrue(ClipboardMediaStorage.exists(context, img3.storageName!!))

        // New text copy via Context when text cap=2 must NOT evict any image
        ClipboardVaultManager.setRecentMaxCount(context, 2)
        val txt4 = ClipboardVaultManager.recordCopy(
            context = context,
            content = "latest-text-must-not-evict-images",
            nowMillis = 7_000L
        )!!
        assertNotNull(txt4)
        assertNull(appDao.getItemById(txt2.id))
        assertEquals(2, appDao.countRecentTextItems())
        assertEquals(3, appDao.countRecentImageItems())
        assertTrue(ClipboardMediaStorage.exists(context, img1.storageName!!))

        // Trimming image cap to 2 must ONLY evict oldest image (img1) and delete its media file; text stays untouched
        ClipboardVaultManager.setRecentImageMaxCount(context, 2)
        val img4 = ClipboardVaultManager.recordImageCopyFromBytes(
            context = context,
            bytes = Random(44).nextBytes(3072),
            mimeType = "image/png",
            nowMillis = 8_000L
        )!!
        assertNotNull(img4)
        assertNull(appDao.getItemById(img1.id))
        assertNull(appDao.getItemById(img2.id))
        assertFalse(ClipboardMediaStorage.exists(context, img1.storageName!!))
        assertFalse(ClipboardMediaStorage.exists(context, img2.storageName!!))
        assertNotNull(appDao.getItemById(img3.id))
        assertNotNull(appDao.getItemById(img4.id))
        assertTrue(ClipboardMediaStorage.exists(context, img3.storageName!!))
        assertTrue(ClipboardMediaStorage.exists(context, img4.storageName!!))
        assertEquals(2, appDao.countRecentTextItems())
        assertEquals(2, appDao.countRecentImageItems())
    }

    @Test
    fun clearAllRecent_deletesAllRecentTextAndImageRowsAndMedia_preservingPermanentItems() = runBlocking {
        val appDao = CartinoDatabase.getDatabase(context).clipboardDao()

        val recentText1 = ClipboardVaultManager.recordCopy(context, "recent-text-1", nowMillis = 1_000L)!!
        val recentText2 = ClipboardVaultManager.recordCopy(context, "recent-text-2", nowMillis = 2_000L)!!
        val recentImg = ClipboardVaultManager.recordImageCopyFromBytes(
            context = context,
            bytes = Random(701).nextBytes(2048),
            mimeType = "image/png",
            nowMillis = 3_000L
        )!!
        val permText = ClipboardVaultManager.savePermanentItem(
            context = context,
            content = "permanent-text-safe",
            groupId = null,
            name = "دائمی متنی"
        )!!
        val permImg = ClipboardVaultManager.savePermanentImageFromUri(
            context = context,
            uri = Uri.fromFile(createTempImageFile("perm_clear_all.png", Random(702).nextBytes(2048))),
            groupId = null,
            name = "دائمی تصویری"
        )

        val deletedCount = ClipboardVaultManager.clearAllRecent(context)

        assertEquals(3, deletedCount)
        assertEquals(0, appDao.countRecentItems())
        assertNull(appDao.getItemById(recentText1.id))
        assertNull(appDao.getItemById(recentText2.id))
        assertNull(appDao.getItemById(recentImg.id))
        assertFalse(ClipboardMediaStorage.exists(context, recentImg.storageName!!))

        assertNotNull(appDao.getItemById(permText.id))
        assertNotNull(appDao.getItemById(permImg.id))
        assertTrue(ClipboardMediaStorage.exists(context, permImg.storageName!!))
    }

    @Test
    fun deleteGroupCascade_context_deletesSubtreeMediaFiles_preservingUnrelatedMedia() = runBlocking {
        val appDao = CartinoDatabase.getDatabase(context).clipboardDao()
        val root = ClipboardGroup(id = "g-img-root", name = "پوشه ریشه")
        val child = ClipboardGroup(id = "g-img-child", name = "زیرپوشه", parentGroupId = root.id)
        val unrelated = ClipboardGroup(id = "g-img-other", name = "متفرقه")
        listOf(root, child, unrelated).forEach { appDao.insertGroup(it) }

        val rootImg = ClipboardVaultManager.savePermanentImageFromUri(
            context = context,
            uri = Uri.fromFile(createTempImageFile("root.png", Random(301).nextBytes(2048))),
            groupId = root.id
        )
        val childImg = ClipboardVaultManager.savePermanentImageFromUri(
            context = context,
            uri = Uri.fromFile(createTempImageFile("child.jpg", Random(302).nextBytes(2048))),
            groupId = child.id
        )
        val otherBytes = Random(303).nextBytes(2048)
        val unrelatedImg = ClipboardVaultManager.savePermanentImageFromUri(
            context = context,
            uri = Uri.fromFile(createTempImageFile("other.png", otherBytes)),
            groupId = unrelated.id
        )
        val recentBytes = Random(304).nextBytes(2048)
        val recentImg = ClipboardVaultManager.recordImageCopyFromBytes(
            context = context,
            bytes = recentBytes,
            mimeType = "image/webp"
        )!!

        val result = ClipboardVaultManager.deleteGroupCascade(context, root.id)
        assertEquals(ClipboardCascadeDeleteResult(deletedGroupCount = 2, deletedItemCount = 2), result)

        assertNull(appDao.getItemById(rootImg.id))
        assertNull(appDao.getItemById(childImg.id))
        assertFalse(ClipboardMediaStorage.exists(context, rootImg.storageName!!))
        assertFalse(ClipboardMediaStorage.exists(context, childImg.storageName!!))

        assertNotNull(appDao.getItemById(unrelatedImg.id))
        assertTrue(ClipboardMediaStorage.exists(context, unrelatedImg.storageName!!))
        assertArrayEquals(
            otherBytes,
            ClipboardMediaStorage.openDecryptedInputStream(context, unrelatedImg.storageName!!).use { it.readBytes() }
        )

        assertNotNull(appDao.getItemById(recentImg.id))
        assertTrue(ClipboardMediaStorage.exists(context, recentImg.storageName!!))
    }

    @Test
    fun cleanupOrphanMediaFiles_andViewModelWrappers_manageSaveDeleteCascadeAndOrphans() = runBlocking {
        val app = context.applicationContext as Application
        val appDao = CartinoDatabase.getDatabase(app).clipboardDao()
        val group = ClipboardGroup(id = "vm-grp-1", name = "گروه ویومدل")
        val cascadeGroup = ClipboardGroup(id = "vm-grp-cascade", name = "گروه حذفی")
        appDao.insertGroup(group)
        appDao.insertGroup(cascadeGroup)

        val viewModel = CartinoViewModel(app)

        // 1) Manual save through CartinoViewModel
        val savedBytes = Random(501).nextBytes(8192)
        val savedLatch = CountDownLatch(1)
        var vmSavedItem: ClipboardItem? = null
        var vmError: String? = null
        viewModel.saveClipboardImageFromUri(
            uri = Uri.fromFile(createTempImageFile("vm_saved.png", savedBytes)),
            groupId = group.id,
            name = "  تصویر ویومدل  ",
            isSensitive = true,
            onSuccess = { item ->
                vmSavedItem = item
                savedLatch.countDown()
            },
            onError = { err ->
                vmError = err
                savedLatch.countDown()
            }
        )
        awaitLatchWithMainLooper(savedLatch)
        assertNull(vmError)
        assertNotNull(vmSavedItem)
        assertEquals("تصویر ویومدل", vmSavedItem!!.name)
        assertTrue(vmSavedItem!!.isImage)
        assertTrue(ClipboardMediaStorage.exists(app, vmSavedItem!!.storageName!!))

        // 2) Inject orphan .cmedia & .part alongside referenced file -> cleanupOrphanClipboardMediaFiles removes only orphans
        val mediaDir = ClipboardMediaStorage.getMediaDirectory(app)
        val orphanMedia = File(mediaDir, "orphan_leftover_vm.cmedia").apply { writeBytes(ByteArray(400) { 0x5A }) }
        val stalePart = File(mediaDir, "tmp_abandoned_vm.part").apply { writeBytes(ByteArray(250) { 0x6B }) }

        val cleanupResult = viewModel.cleanupOrphanClipboardMediaFilesInternal()
        assertEquals(2, cleanupResult.deletedCount)
        assertEquals(650L, cleanupResult.freedBytes)
        assertFalse(orphanMedia.exists())
        assertFalse(stalePart.exists())
        assertTrue(ClipboardMediaStorage.exists(app, vmSavedItem!!.storageName!!))

        // 3) Single-item media-aware delete via CartinoViewModel
        val deleteLatch = CountDownLatch(1)
        viewModel.deleteClipboardItem(
            item = vmSavedItem!!,
            onSuccess = { deleteLatch.countDown() },
            onError = { err ->
                vmError = err
                deleteLatch.countDown()
            }
        )
        awaitLatchWithMainLooper(deleteLatch)
        assertNull(appDao.getItemById(vmSavedItem!!.id))
        assertFalse(ClipboardMediaStorage.exists(app, vmSavedItem!!.storageName!!))

        // 4) Cascade group delete via CartinoViewModel deletes media file on disk
        val cascadeImg = ClipboardVaultManager.savePermanentImageFromUri(
            context = app,
            uri = Uri.fromFile(createTempImageFile("vm_cascade.jpg", Random(502).nextBytes(4096))),
            groupId = cascadeGroup.id
        )
        assertTrue(ClipboardMediaStorage.exists(app, cascadeImg.storageName!!))
        val cascadeLatch = CountDownLatch(1)
        var cascadeResult: ClipboardCascadeDeleteResult? = null
        viewModel.deleteClipboardGroupCascade(
            group = cascadeGroup,
            onSuccess = { res ->
                cascadeResult = res
                cascadeLatch.countDown()
            },
            onError = { err ->
                vmError = err
                cascadeLatch.countDown()
            }
        )
        awaitLatchWithMainLooper(cascadeLatch)
        assertEquals(ClipboardCascadeDeleteResult(deletedGroupCount = 1, deletedItemCount = 1), cascadeResult)
        assertNull(appDao.getItemById(cascadeImg.id))
        assertFalse(ClipboardMediaStorage.exists(app, cascadeImg.storageName!!))
    }

    @Test
    fun recordImageCopyAsync_whenInAppCaptureDisabled_returnsNullWithoutWritingMedia() = runBlocking {
        val appDao = CartinoDatabase.getDatabase(context).clipboardDao()
        ClipboardVaultManager.setInAppCopyCaptureEnabled(context, false)
        val file = createTempImageFile("disabled_capture.png", Random(601).nextBytes(2048))

        var callbackResult: ClipboardItem? = ClipboardItem(id = "sentinel")
        ClipboardVaultManager.recordImageCopyAsync(
            context = context,
            uri = Uri.fromFile(file),
            respectInAppCapturePref = true,
            nowMillis = 12_345L
        ) { result ->
            callbackResult = result
        }
        ClipboardVaultManager.awaitPendingJobsForTesting()

        assertNull(callbackResult)
        assertEquals(0, appDao.countRecentItems())
        assertEquals(0, ClipboardMediaStorage.getMediaDirectory(context).listFiles().orEmpty().size)
    }

    private fun createTempImageFile(name: String, bytes: ByteArray): File {
        return File(mediaSourceTempDir, name).apply { writeBytes(bytes) }
    }

    private fun sha256Hex(bytes: ByteArray): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
    }

    private fun awaitLatchWithMainLooper(latch: CountDownLatch) {
        val deadline = System.currentTimeMillis() + 10_000L
        while (latch.count > 0 && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            latch.await(20L, TimeUnit.MILLISECONDS)
        }
        assertEquals(0L, latch.count)
    }
}
