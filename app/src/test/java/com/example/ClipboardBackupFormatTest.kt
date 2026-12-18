package com.example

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
import com.example.util.ClipboardBackupLimitException
import com.example.util.ClipboardBackupManager
import com.example.util.ClipboardBackupPayload
import com.example.util.ClipboardVaultManager
import com.example.util.SecurityManager
import com.example.util.VaultArchiveManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
import java.nio.ByteBuffer
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ClipboardBackupFormatTest {

    private lateinit var context: Context
    private lateinit var db: CartinoDatabase
    private lateinit var dao: ClipboardDao
    private lateinit var tempDir: File

    private val validPassword = "ClipboardStrongPass!2026".toCharArray()

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "clipboard_backup_format_test").apply {
            deleteRecursively()
            mkdirs()
        }
        setSecurityManagerTestKey(generateAes256Key())
        ClipboardBackupManager.setTestMasterPasswordProviderForTesting(null)

        db = Room.inMemoryDatabaseBuilder(context, CartinoDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.clipboardDao()
    }

    @After
    fun tearDown() {
        db.close()
        tempDir.deleteRecursively()
        setSecurityManagerTestKey(null)
        ClipboardBackupManager.setTestMasterPasswordProviderForTesting(null)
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

    @Test
    fun roundTrip_fromDaoWithCorrectPassword_restoresExactGroupsAndPlaintextItems_andNoPlaintextOnDisk() = runBlocking {
        val rootGroup = ClipboardGroup(
            id = "grp-root",
            name = "بانکی",
            parentGroupId = null,
            isFavorite = true,
            createdAt = 1_000L
        )
        val childGroup = ClipboardGroup(
            id = "grp-child",
            name = "شبا و کارت",
            parentGroupId = "grp-root",
            isFavorite = false,
            createdAt = 2_000L
        )
        dao.insertGroup(rootGroup)
        dao.insertGroup(childGroup)

        val secretIban = "IR820540102680020817909002_CONFIDENTIAL"
        val rtlNote = "کد رهگیری مالیاتی بسیار محرمانه"
        val recentText = "RECENT_CLIP_TOKEN_9911"

        val permItem = ClipboardVaultManager.savePermanentItem(
            dao = dao,
            content = secretIban,
            groupId = "grp-child",
            name = "شبا اصلی",
            direction = ClipboardItem.DIRECTION_LTR,
            isSensitive = true,
            nowMillis = 3_000L
        )!!
        val rootPermItem = ClipboardVaultManager.savePermanentItem(
            dao = dao,
            content = rtlNote,
            groupId = null,
            name = "رهگیری",
            direction = ClipboardItem.DIRECTION_RTL,
            isSensitive = false,
            nowMillis = 4_000L
        )!!
        val recentItem = ClipboardVaultManager.recordCopy(
            dao = dao,
            content = recentText,
            name = "اخیر",
            direction = ClipboardItem.DIRECTION_AUTO,
            isSensitive = true,
            nowMillis = 5_000L
        )!!

        // Verify DB really holds device-encrypted ENC: ciphertext
        assertTrue(dao.getItemById(permItem.id)!!.content.startsWith("ENC:"))

        val backupFile = File(tempDir, "backup_test.cclip")
        val payload = ClipboardBackupManager.buildPayload(dao = dao, includeRecent = true, nowMillis = 9_999L)
        ClipboardBackupManager.writePayloadToUri(
            context = context,
            payload = payload,
            targetUri = Uri.fromFile(backupFile),
            password = validPassword
        )

        assertTrue(backupFile.exists())
        val rawBytes = backupFile.readBytes()

        // Header layout checks: 12B ASCII "CARTINO_CLIP" + 4B BE version=1 + 16B salt + 12B IV + encrypted GZIP + 16B GCM tag
        assertTrue(rawBytes.size > 44 + 16)
        assertEquals("CARTINO_CLIP", rawBytes.copyOfRange(0, 12).toString(Charsets.US_ASCII))
        assertEquals(1, ByteBuffer.wrap(rawBytes.copyOfRange(12, 16)).int)

        // Ensure no plaintext content, group name, kind marker, or ENC: device ciphertext leaks onto disk
        val rawText = rawBytes.toString(Charsets.UTF_8)
        assertFalse(rawText.contains(secretIban))
        assertFalse(rawText.contains(rtlNote))
        assertFalse(rawText.contains(recentText))
        assertFalse(rawText.contains("شبا اصلی"))
        assertFalse(rawText.contains("cartino_clipboard"))
        assertFalse(rawText.contains("ENC:"))

        // Read back with same password
        val restored = ClipboardBackupManager.readBackupFromUri(
            context = context,
            sourceUri = Uri.fromFile(backupFile),
            password = validPassword
        )

        assertEquals(ClipboardBackupPayload.KIND_CLIPBOARD_BACKUP, restored.kind)
        assertEquals(1, restored.version)
        assertEquals(9_999L, restored.timestamp)
        assertTrue(restored.includeRecent)

        assertEquals(2, restored.groups.size)
        assertEquals(rootGroup, restored.groups.first { it.id == "grp-root" }.toEntity())
        assertEquals(childGroup, restored.groups.first { it.id == "grp-child" }.toEntity())

        assertEquals(3, restored.items.size)
        val restoredPerm = restored.items.first { it.id == permItem.id }
        assertEquals("grp-child", restoredPerm.groupId)
        assertEquals("شبا اصلی", restoredPerm.name)
        assertEquals(secretIban, restoredPerm.content)
        assertFalse(restoredPerm.content.startsWith("ENC:"))
        assertEquals(ClipboardItem.DIRECTION_LTR, restoredPerm.direction)
        assertTrue(restoredPerm.isSensitive)
        assertFalse(restoredPerm.isRecent)
        assertEquals(ClipboardItem.computeContentHash(secretIban), restoredPerm.contentHash)

        val restoredRoot = restored.items.first { it.id == rootPermItem.id }
        assertEquals(rtlNote, restoredRoot.content)
        assertEquals(ClipboardItem.DIRECTION_RTL, restoredRoot.direction)

        val restoredRecent = restored.items.first { it.id == recentItem.id }
        assertEquals(recentText, restoredRecent.content)
        assertTrue(restoredRecent.isRecent)
    }

    @Test
    fun crossDeviceSimulation_readsBackupOnlyWithPasswordWithoutOriginalDeviceKey() = runBlocking {
        // Device A encrypts item into Room with Key A and exports .cclip
        val deviceASecret = "CrossDeviceSecret_778899_AZ"
        val item = ClipboardVaultManager.savePermanentItem(
            dao = dao,
            content = deviceASecret,
            groupId = null,
            name = "کلید متقاطع",
            nowMillis = 10_000L
        )!!
        assertTrue(dao.getItemById(item.id)!!.content.startsWith("ENC:"))

        val backupFile = File(tempDir, "cross_device.cclip")
        ClipboardBackupManager.createBackupToStream(
            dao = dao,
            outputStream = backupFile.outputStream().also { it.close() }.let { backupFile.outputStream() },
            password = validPassword,
            includeRecent = true,
            nowMillis = 20_000L
        )

        // Switch to Device B (different KeyStore AES key, and even null key first)
        setSecurityManagerTestKey(null)
        val payloadWithNoDeviceKey = ClipboardBackupManager.readBackupFromUri(
            context = context,
            sourceUri = Uri.fromFile(backupFile),
            password = validPassword
        )
        assertEquals(1, payloadWithNoDeviceKey.items.size)
        assertEquals(deviceASecret, payloadWithNoDeviceKey.items.single().content)

        setSecurityManagerTestKey(generateAes256Key())
        val payloadOnDeviceB = ClipboardBackupManager.readBackupFromUri(
            context = context,
            sourceUri = Uri.fromFile(backupFile),
            password = validPassword
        )
        assertEquals(deviceASecret, payloadOnDeviceB.items.single().content)
        assertNotEquals(dao.getItemById(item.id)!!.content, payloadOnDeviceB.items.single().content)
    }

    @Test
    fun includeRecentFalse_excludesRecentItems_whilePreservingPermanentAndGroups() = runBlocking {
        dao.insertGroup(ClipboardGroup(id = "g1", name = "لیست ۱", createdAt = 100L))
        val perm = ClipboardVaultManager.savePermanentItem(
            dao = dao,
            content = "PERMANENT_KEEP_ME",
            groupId = "g1",
            name = "دائمی",
            nowMillis = 200L
        )!!
        ClipboardVaultManager.recordCopy(
            dao = dao,
            content = "RECENT_EXCLUDE_ME",
            nowMillis = 300L
        )!!

        val out = ByteArrayOutputStream()
        ClipboardBackupManager.createBackupToStream(
            dao = dao,
            outputStream = out,
            password = validPassword,
            includeRecent = false,
            nowMillis = 400L
        )

        val restored = ClipboardBackupManager.readBackupFromStream(
            inputStream = ByteArrayInputStream(out.toByteArray()),
            password = validPassword
        )

        assertFalse(restored.includeRecent)
        assertEquals(1, restored.groups.size)
        assertEquals(1, restored.items.size)
        assertEquals(perm.id, restored.items.single().id)
        assertEquals("PERMANENT_KEEP_ME", restored.items.single().content)
        assertTrue(restored.items.none { it.isRecent })
    }

    @Test
    fun wrongPassword_andTamperedCiphertext_rejectedWithAeadBadTagException() = runBlocking {
        val samplePayload = createSamplePayload(itemCount = 2)
        val out = ByteArrayOutputStream()
        ClipboardBackupManager.writePayloadToStream(samplePayload, out, validPassword)
        val validBytes = out.toByteArray()

        // Wrong password
        try {
            ClipboardBackupManager.readBackupFromStream(
                inputStream = ByteArrayInputStream(validBytes),
                password = "WrongPassword12345!".toCharArray()
            )
            fail("Expected AEADBadTagException for wrong password")
        } catch (e: AEADBadTagException) {
            assertTrue(e.message?.isNotBlank() == true)
        }

        // Tamper final byte (GCM tag)
        val tampered = validBytes.copyOf()
        tampered[tampered.lastIndex] = (tampered[tampered.lastIndex].toInt() xor 0xFF).toByte()
        try {
            ClipboardBackupManager.readBackupFromStream(
                inputStream = ByteArrayInputStream(tampered),
                password = validPassword
            )
            fail("Expected AEADBadTagException for tampered GCM tag")
        } catch (e: AEADBadTagException) {
            assertTrue(e.message?.isNotBlank() == true)
        }
    }

    @Test
    fun unknownVersion_isRejected() = runBlocking {
        val out = ByteArrayOutputStream()
        ClipboardBackupManager.writePayloadToStream(createSamplePayload(1), out, validPassword)
        val bytesV2 = out.toByteArray()
        val versionBytes = ByteBuffer.allocate(4).putInt(2).array()
        System.arraycopy(versionBytes, 0, bytesV2, 12, 4)

        try {
            ClipboardBackupManager.readBackupFromStream(ByteArrayInputStream(bytesV2), validPassword)
            fail("Expected ClipboardBackupFormatException for unknown version 2")
        } catch (e: ClipboardBackupFormatException) {
            assertTrue(e.message!!.contains("2"))
        }
    }

    @Test
    fun truncatedFiles_areRejectedCleanlyAtEveryBoundary() = runBlocking {
        val out = ByteArrayOutputStream()
        ClipboardBackupManager.writePayloadToStream(createSamplePayload(3), out, validPassword)
        val validBytes = out.toByteArray()

        val cutLengths = listOf(0, 5, 11, 12, 14, 20, 43, 44, validBytes.size - 16, validBytes.size - 1)
        for (len in cutLengths) {
            val truncated = validBytes.copyOf(len)
            var rejected = false
            try {
                ClipboardBackupManager.readBackupFromStream(ByteArrayInputStream(truncated), validPassword)
            } catch (_: Exception) {
                rejected = true
            }
            assertTrue("Expected truncated .cclip of length $len to be rejected", rejected)
        }
    }

    @Test
    fun magicDetection_distinguishesCclipFromEncAndCvault() = runBlocking {
        // 1. Valid .cclip
        val cclipOut = ByteArrayOutputStream()
        ClipboardBackupManager.writePayloadToStream(createSamplePayload(1), cclipOut, validPassword)
        val cclipBytes = cclipOut.toByteArray()
        val cclipFile = File(tempDir, "sample.cclip").apply { writeBytes(cclipBytes) }

        assertTrue(ClipboardBackupManager.isClipboardBackupBytes(cclipBytes))
        assertTrue(ClipboardBackupManager.isClipboardBackupStream(ByteArrayInputStream(cclipBytes)))
        assertTrue(ClipboardBackupManager.isClipboardBackupUri(context, Uri.fromFile(cclipFile)))
        assertFalse(BackupSyncManager.isVaultArchiveBytes(cclipBytes))

        // 2. .enc Base64 payload
        val encString = SecurityManager.encryptData("{\"version\":5}", validPassword)
        val encBytes = encString.toByteArray(Charsets.UTF_8)
        val encFile = File(tempDir, "backup.enc").apply { writeBytes(encBytes) }

        assertFalse(ClipboardBackupManager.isClipboardBackupBytes(encBytes))
        assertFalse(ClipboardBackupManager.isClipboardBackupUri(context, Uri.fromFile(encFile)))

        // 3. .cvault binary header ("CARTINO_VAULT" + version + salt + iv + ...)
        val cvaultHeader = VaultArchiveManager.MAGIC_HEADER.toByteArray(Charsets.US_ASCII) + ByteArray(40)
        val cvaultFile = File(tempDir, "vault.cvault").apply { writeBytes(cvaultHeader) }

        assertTrue(BackupSyncManager.isVaultArchiveBytes(cvaultHeader))
        assertFalse(ClipboardBackupManager.isClipboardBackupBytes(cvaultHeader))
        assertFalse(ClipboardBackupManager.isClipboardBackupUri(context, Uri.fromFile(cvaultFile)))

        // 4. Too-short bytes
        assertFalse(ClipboardBackupManager.isClipboardBackupBytes(ByteArray(0)))
        assertFalse(ClipboardBackupManager.isClipboardBackupBytes("CARTINO_CLI".toByteArray(Charsets.US_ASCII)))
    }

    @Test
    fun guards_rejectShortPassword_over5000Items_andOver2MbJson_withoutWritingPartialFile() = runBlocking {
        val samplePayload = createSamplePayload(1)

        // 1. Short password (11 chars < 12) must fail and not write partial file
        val shortPassFile = File(tempDir, "should_not_exist_short.cclip")
        val shortPassOut = ByteArrayOutputStream()
        try {
            ClipboardBackupManager.writePayloadToStream(samplePayload, shortPassOut, "12345678901".toCharArray())
            fail("Expected IllegalArgumentException for password < 12 chars")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("12"))
        }
        assertEquals(0, shortPassOut.size())

        try {
            ClipboardBackupManager.writePayloadToUri(
                context = context,
                payload = samplePayload,
                targetUri = Uri.fromFile(shortPassFile),
                password = "short".toCharArray()
            )
            fail("Expected IllegalArgumentException for short password on Uri")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        assertFalse(shortPassFile.exists())

        // Exactly 12 chars must succeed
        val exact12Out = ByteArrayOutputStream()
        ClipboardBackupManager.writePayloadToStream(samplePayload, exact12Out, "Abcd1234Efgh".toCharArray())
        assertTrue(exact12Out.size() > 44)

        // 2. > 5000 items guard
        val tooManyItemsPayload = createSamplePayload(itemCount = ClipboardBackupManager.MAX_ITEMS + 1)
        val tooManyOut = ByteArrayOutputStream()
        val tooManyFile = File(tempDir, "should_not_exist_count.cclip")
        try {
            ClipboardBackupManager.writePayloadToStream(tooManyItemsPayload, tooManyOut, validPassword)
            fail("Expected ClipboardBackupLimitException for > 5000 items")
        } catch (_: ClipboardBackupLimitException) {
            // expected
        }
        assertEquals(0, tooManyOut.size())

        try {
            ClipboardBackupManager.writePayloadToUri(context, tooManyItemsPayload, Uri.fromFile(tooManyFile), validPassword)
            fail("Expected ClipboardBackupLimitException on Uri for > 5000 items")
        } catch (_: ClipboardBackupLimitException) {
            // expected
        }
        assertFalse(tooManyFile.exists())

        // 3. > 2MB JSON guard (600 items * 4000 chars > 2.4MB JSON, under 5000 item cap)
        val bigChunk = "A".repeat(4000)
        val oversizedItems = (1..600).map { idx ->
            ClipboardBackupItem(
                id = "big-$idx",
                name = "آیتم بزرگ $idx",
                content = bigChunk,
                contentHash = "hash-$idx",
                createdAt = idx.toLong(),
                updatedAt = idx.toLong()
            )
        }
        val oversizedPayload = ClipboardBackupPayload(items = oversizedItems)
        val oversizedOut = ByteArrayOutputStream()
        val oversizedFile = File(tempDir, "should_not_exist_size.cclip")

        try {
            ClipboardBackupManager.writePayloadToStream(oversizedPayload, oversizedOut, validPassword)
            fail("Expected ClipboardBackupLimitException for > 2MB JSON")
        } catch (_: ClipboardBackupLimitException) {
            // expected
        }
        assertEquals(0, oversizedOut.size())

        try {
            ClipboardBackupManager.writePayloadToUri(context, oversizedPayload, Uri.fromFile(oversizedFile), validPassword)
            fail("Expected ClipboardBackupLimitException on Uri for > 2MB JSON")
        } catch (_: ClipboardBackupLimitException) {
            // expected
        }
        assertFalse(oversizedFile.exists())
    }

    @Test
    fun argon2Parameters_andEffectivePasswordResolution_workIndependently() {
        val salt = ByteArray(16) { it.toByte() }
        val key1 = ClipboardBackupManager.deriveBackupKey(validPassword, salt)
        val key2 = ClipboardBackupManager.deriveBackupKey(validPassword, salt)
        assertEquals(32, key1.size)
        assertArrayEquals(key1, key2)

        ClipboardBackupManager.setTestMasterPasswordProviderForTesting { "MasterBackupPass123" }
        assertEquals(
            "MasterBackupPass123",
            ClipboardBackupManager.resolveEffectivePassword(context, explicitPassword = "")
        )
        assertEquals(
            "ExplicitOverridePass123",
            ClipboardBackupManager.resolveEffectivePassword(context, explicitPassword = "ExplicitOverridePass123")
        )
    }

    @Test
    fun buildPayload_excludesImageItems_whilePreservingTextItems() = runBlocking {
        val group = ClipboardGroup(
            id = "grp-media-mix",
            name = "گروه ترکیبی",
            createdAt = 1_000L
        )
        dao.insertGroup(group)

        val permText = ClipboardVaultManager.savePermanentItem(
            dao = dao,
            content = "PERM_TEXT_SHOULD_EXPORT",
            groupId = group.id,
            name = "متن دائمی",
            nowMillis = 2_000L
        )!!
        val recentText = ClipboardVaultManager.recordCopy(
            dao = dao,
            content = "RECENT_TEXT_SHOULD_EXPORT",
            name = "متن اخیر",
            nowMillis = 3_000L
        )!!

        val permImage = ClipboardItem(
            id = "img-perm-1",
            groupId = group.id,
            name = "تصویر دائمی",
            content = "",
            direction = ClipboardItem.DIRECTION_AUTO,
            isSensitive = false,
            isRecent = false,
            contentHash = "sha_perm_img_1",
            createdAt = 4_000L,
            updatedAt = 4_000L,
            mimeType = "image/png",
            storageName = "perm_image_1.cmedia",
            sizeBytes = 2048L,
            sha256 = "sha_perm_img_1"
        )
        val recentImage = ClipboardItem(
            id = "img-recent-1",
            groupId = null,
            name = "تصویر اخیر",
            content = "",
            direction = ClipboardItem.DIRECTION_AUTO,
            isSensitive = false,
            isRecent = true,
            contentHash = "sha_recent_img_1",
            createdAt = 5_000L,
            updatedAt = 5_000L,
            mimeType = "image/jpeg",
            storageName = "recent_image_1.cmedia",
            sizeBytes = 4096L,
            sha256 = "sha_recent_img_1"
        )
        dao.insertItem(permImage)
        dao.insertItem(recentImage)

        val payloadIncludeRecent = ClipboardBackupManager.buildPayload(
            dao = dao,
            includeRecent = true,
            nowMillis = 10_000L
        )
        assertEquals(ClipboardBackupManager.FORMAT_VERSION, payloadIncludeRecent.version)
        assertEquals(listOf(permText.id, recentText.id), payloadIncludeRecent.items.map { it.id })
        assertFalse(payloadIncludeRecent.items.any { it.id == permImage.id || it.id == recentImage.id })

        val payloadExcludeRecent = ClipboardBackupManager.buildPayload(
            dao = dao,
            includeRecent = false,
            nowMillis = 10_000L
        )
        assertEquals(listOf(permText.id), payloadExcludeRecent.items.map { it.id })

        // Verify .cclip write/read round-trip keeps format and restores only text items cleanly
        val backupFile = File(tempDir, "text_only_with_images_in_db.cclip")
        ClipboardBackupManager.writePayloadToUri(
            context = context,
            payload = payloadIncludeRecent,
            targetUri = Uri.fromFile(backupFile),
            password = validPassword
        )
        val readBack = ClipboardBackupManager.readBackupFromUri(
            context = context,
            sourceUri = Uri.fromFile(backupFile),
            password = validPassword
        )
        assertEquals(ClipboardBackupPayload.KIND_CLIPBOARD_BACKUP, readBack.kind)
        assertEquals(1, readBack.version)
        assertEquals(listOf(permText.id, recentText.id), readBack.items.map { it.id })
    }

    private fun createSamplePayload(itemCount: Int): ClipboardBackupPayload {
        val groups = listOf(
            ClipboardBackupGroup(
                id = "grp-1",
                name = "گروه نمونه",
                parentGroupId = null,
                isFavorite = true,
                createdAt = 1000L
            )
        )
        val items = (1..itemCount).map { idx ->
            val content = "SampleClipboardContent_$idx"
            ClipboardBackupItem(
                id = "item-$idx",
                groupId = if (idx % 2 == 0) "grp-1" else null,
                name = "آیتم $idx",
                content = content,
                direction = ClipboardItem.DIRECTION_AUTO,
                isSensitive = idx % 3 == 0,
                isRecent = idx % 5 == 0,
                contentHash = ClipboardItem.computeContentHash(content),
                createdAt = 1000L + idx,
                updatedAt = 2000L + idx
            )
        }
        return ClipboardBackupPayload(
            timestamp = 123_456L,
            includeRecent = true,
            groups = groups,
            items = items
        )
    }
}
