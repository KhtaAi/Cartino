package com.example

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyProperties
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.ClipboardItem
import com.example.util.ClipboardMediaStorage
import com.example.util.ClipboardMediaTooLargeException
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ClipboardMediaStorageTest {

    private lateinit var context: Context
    private lateinit var sourceTempDir: File
    private lateinit var testSecretKey: SecretKey

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        sourceTempDir = File(context.cacheDir, "clipboard_media_test_sources").apply {
            deleteRecursively()
            mkdirs()
        }
        ClipboardMediaStorage.getMediaDirectory(context).deleteRecursively()
        ClipboardMediaStorage.getMediaDirectory(context)

        val keyGen = KeyGenerator.getInstance("AES")
        keyGen.init(256)
        testSecretKey = keyGen.generateKey()
        ClipboardMediaStorage.setTestKeyProviderForTesting { testSecretKey }
        ClipboardMediaStorage.setTestAvailableSpaceProviderForTesting(null)
    }

    @After
    fun tearDown() {
        ClipboardMediaStorage.setTestAvailableSpaceProviderForTesting(null)
        ClipboardMediaStorage.setTestKeyProviderForTesting(null)
        ClipboardMediaStorage.getMediaDirectory(context).deleteRecursively()
        sourceTempDir.deleteRecursively()
    }

    @Test
    fun roundTrip_importFromBytes_isByteForByteIdentical_withMatchingSha256() {
        val original = ByteArray(256) { it.toByte() } + Random(101).nextBytes(150 * 1024)
        val expectedSha = sha256Hex(original)

        val imported = ClipboardMediaStorage.importFromBytes(
            context = context,
            bytes = original,
            mimeType = "image/png"
        )

        assertEquals(original.size.toLong(), imported.sizeBytes)
        assertEquals(expectedSha, imported.sha256)
        assertEquals("image/png", imported.mimeType)
        assertTrue(ClipboardMediaStorage.exists(context, imported.storageName))
        assertTrue(ClipboardMediaStorage.size(context, imported.storageName) >= original.size.toLong() + 28L)

        val encryptedDiskFile = File(ClipboardMediaStorage.getMediaDirectory(context), imported.storageName)
        assertFalse(encryptedDiskFile.readBytes().contentEquals(original))

        val decrypted = ClipboardMediaStorage.openDecryptedInputStream(context, imported.storageName).use {
            it.readBytes()
        }
        assertArrayEquals(original, decrypted)
        assertEquals(expectedSha, sha256Hex(decrypted))
    }

    @Test
    fun roundTrip_importFromUri_multiChunkStreaming_isByteForByteIdentical() {
        val totalBytes = (512 * 1024) + 321 // > 8x 64KB chunks
        val original = Random(2026_02).nextBytes(totalBytes)
        val inputFile = File(sourceTempDir, "sample_image.jpg").apply { writeBytes(original) }
        val expectedSha = sha256Hex(original)

        val imported = ClipboardMediaStorage.importFromUri(context, Uri.fromFile(inputFile))

        assertEquals(totalBytes.toLong(), imported.sizeBytes)
        assertEquals(expectedSha, imported.sha256)
        assertTrue(ClipboardMediaStorage.exists(context, imported.storageName))

        val decryptedDigest = MessageDigest.getInstance("SHA-256")
        val out = ByteArrayOutputStream(totalBytes)
        ClipboardMediaStorage.openDecryptedInputStream(context, imported.storageName).use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read == -1) break
                decryptedDigest.update(buf, 0, read)
                out.write(buf, 0, read)
            }
        }

        val decryptedBytes = out.toByteArray()
        assertArrayEquals(original, decryptedBytes)
        assertEquals(expectedSha, decryptedDigest.digest().joinToString("") { "%02x".format(it) })
    }

    @Test
    fun tamperDetection_flippingOneByte_failsLoudOnDecryption() {
        val original = Random(777).nextBytes(96 * 1024)
        val imported = ClipboardMediaStorage.importFromBytes(context, original)

        val encryptedFile = File(ClipboardMediaStorage.getMediaDirectory(context), imported.storageName)
        val diskBytes = encryptedFile.readBytes()
        // Format: [12B IV][ciphertext + 16B GCM tag] -> flip a byte inside ciphertext
        val tamperIndex = 12 + 250
        diskBytes[tamperIndex] = (diskBytes[tamperIndex].toInt() xor 0x01).toByte()
        encryptedFile.writeBytes(diskBytes)

        try {
            ClipboardMediaStorage.openDecryptedInputStream(context, imported.storageName).use { input ->
                input.readBytes()
            }
            fail("Expected IOException when encrypted clipboard media is tampered")
        } catch (expected: IOException) {
            assertTrue(expected.message?.isNotBlank() == true)
        }
    }

    @Test
    fun maxImageBytesLimit_exceeding25MB_rejectsAndCleansTempFiles() {
        val overLimitSize = ClipboardMediaStorage.MAX_IMAGE_BYTES.toInt() + 1
        val oversizedBytes = ByteArray(overLimitSize) { 0x2A }

        try {
            ClipboardMediaStorage.importFromBytes(context, oversizedBytes)
            fail("Expected ClipboardMediaTooLargeException for >25MB byte payload")
        } catch (expected: ClipboardMediaTooLargeException) {
            assertTrue(expected.message?.contains("25") == true)
        }

        val oversizedFile = File(sourceTempDir, "oversized_25mb_plus.png").apply {
            writeBytes(oversizedBytes)
        }
        try {
            ClipboardMediaStorage.importFromUri(context, Uri.fromFile(oversizedFile))
            fail("Expected ClipboardMediaTooLargeException for >25MB URI payload")
        } catch (expected: ClipboardMediaTooLargeException) {
            assertTrue(expected.message?.contains("25") == true)
        }

        val leftover = ClipboardMediaStorage.getMediaDirectory(context).listFiles().orEmpty()
        assertEquals(0, leftover.size)
        assertFalse(leftover.any { it.name.endsWith(".part") })
    }

    @Test
    fun cleanupOrphanFiles_deletesUnreferencedAndPartFiles_andKeepsReferenced() {
        val keepPayload = Random(1).nextBytes(2048)
        val dropPayload = Random(2).nextBytes(3072)

        val keepImported = ClipboardMediaStorage.importFromBytes(context, keepPayload)
        val dropImported = ClipboardMediaStorage.importFromBytes(context, dropPayload)

        val mediaDir = ClipboardMediaStorage.getMediaDirectory(context)
        val orphanFile = File(mediaDir, "orphan_leftover.cmedia").apply { writeBytes(ByteArray(512) { 0x11 }) }
        val partFile = File(mediaDir, "tmp_incomplete.part").apply { writeBytes(ByteArray(256) { 0x22 }) }

        val result = ClipboardMediaStorage.cleanupOrphanFiles(
            context = context,
            validStorageNames = setOf(keepImported.storageName)
        )

        assertEquals(3, result.deletedCount)
        assertTrue(result.freedBytes > 0L)
        assertTrue(ClipboardMediaStorage.exists(context, keepImported.storageName))
        assertFalse(ClipboardMediaStorage.exists(context, dropImported.storageName))
        assertFalse(orphanFile.exists())
        assertFalse(partFile.exists())

        val decryptedKeep = ClipboardMediaStorage.openDecryptedInputStream(context, keepImported.storageName).use {
            it.readBytes()
        }
        assertArrayEquals(keepPayload, decryptedKeep)
    }

    @Test
    fun decryption_succeedsWithoutBiometricAuth_andKeySpecIsUnboundFromAuth() {
        val keySpec = ClipboardMediaStorage.buildKeyGenParameterSpec()
        assertEquals(ClipboardMediaStorage.KEY_ALIAS, keySpec.keystoreAlias)
        assertEquals("cartino_clipboard_media_key", keySpec.keystoreAlias)
        assertFalse(keySpec.isUserAuthenticationRequired)
        assertEquals(256, keySpec.keySize)
        assertTrue(keySpec.blockModes.contains(KeyProperties.BLOCK_MODE_GCM))
        assertTrue(keySpec.encryptionPaddings.contains(KeyProperties.ENCRYPTION_PADDING_NONE))
        assertEquals(
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            keySpec.purposes
        )

        val payload = "PNG_HEADER_SIMULATION".toByteArray()
        val imported = ClipboardMediaStorage.importFromBytes(context, payload)

        // Decryption works directly via ApplicationContext without any Activity or BiometricPrompt
        val decrypted = ClipboardMediaStorage.openDecryptedInputStream(context, imported.storageName).use {
            it.readBytes()
        }
        assertArrayEquals(payload, decrypted)
    }

    @Test
    fun helpers_deleteSizeInsufficientSpaceAndPathTraversal_behaveSafely() {
        val payload = ByteArray(1024) { 0x3C }
        val imported = ClipboardMediaStorage.importFromBytes(context, payload)

        assertTrue(ClipboardMediaStorage.exists(context, imported.storageName))
        assertTrue(ClipboardMediaStorage.size(context, imported.storageName) >= 1024L + 28L)
        assertFalse(ClipboardMediaStorage.exists(context, "../escape.cmedia"))
        assertEquals(0L, ClipboardMediaStorage.size(context, "../escape.cmedia"))

        assertTrue(ClipboardMediaStorage.delete(context, imported.storageName))
        assertFalse(ClipboardMediaStorage.exists(context, imported.storageName))
        assertEquals(0L, ClipboardMediaStorage.getTotalStorageSizeBytes(context))

        // Insufficient space check
        ClipboardMediaStorage.setTestAvailableSpaceProviderForTesting { 100L }
        try {
            ClipboardMediaStorage.importFromBytes(context, payload)
            fail("Expected IOException when available space is insufficient")
        } catch (expected: IOException) {
            assertTrue(expected.message?.contains("فضای خالی") == true)
        }
    }

    @Test
    fun clipboardItem_isImageAndEncryptionNoOp_forMediaRows() {
        val textItem = ClipboardItem(content = "hello")
        assertFalse(textItem.isImage)
        assertEquals("text/plain", textItem.mimeType)

        val missingStorageImage = ClipboardItem(
            content = "",
            mimeType = "image/jpeg",
            storageName = null
        )
        assertFalse(missingStorageImage.isImage)

        val validImageItem = ClipboardItem(
            content = "",
            mimeType = "image/png",
            storageName = "img-1.cmedia",
            sizeBytes = 2048L,
            sha256 = "abc123"
        )
        assertTrue(validImageItem.isImage)
        assertEquals(validImageItem, validImageItem.encrypted())
        assertEquals(validImageItem, validImageItem.decrypted())
    }

    private fun sha256Hex(bytes: ByteArray): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
    }
}
