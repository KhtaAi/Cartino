package com.example

import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.PersistableBundle
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CartinoDatabase
import com.example.shizuku.ClipboardMonitorPolicy
import com.example.shizuku.ClipboardMonitorUserService
import com.example.shizuku.IClipboardMonitorCallback
import com.example.util.ClipboardMediaStorage
import com.example.util.ClipboardMediaTooLargeException
import com.example.util.ClipboardMonitorService
import com.example.util.ClipboardVaultManager
import com.example.util.SecurityManager
import com.example.util.ShizukuHelper
import com.example.util.SyncLogger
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import rikka.shizuku.Shizuku
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ClipboardMonitorImageBridgeTest {

    private lateinit var application: Application
    private lateinit var db: CartinoDatabase
    private lateinit var systemClipboard: ClipboardManager
    private lateinit var tempSourceDir: File
    private lateinit var testMediaKey: SecretKey

    private class TrackedParcelFileDescriptor(delegate: ParcelFileDescriptor) : ParcelFileDescriptor(delegate) {
        @Volatile
        var closed: Boolean = false
            private set

        override fun close() {
            closed = true
            super.close()
        }
    }

    private class RecordingFakeBridge : ClipboardMonitorService.MonitorBridge {
        var callback: IClipboardMonitorCallback? = null

        override fun bindAndStart(
            callback: IClipboardMonitorCallback,
            onDisconnected: () -> Unit
        ): Boolean {
            this.callback = callback
            return true
        }

        override fun stopAndUnbind(remove: Boolean) {
            callback = null
        }
    }

    private data class ProviderEntry(
        val file: File,
        val mimeType: String,
        val reportedSize: Long?
    )

    private class FakeClipboardMediaProvider : ContentProvider() {
        val entries = mutableMapOf<String, ProviderEntry>()
        val openedPfds = mutableListOf<TrackedParcelFileDescriptor>()
        var openFileCallCount = 0

        override fun onCreate(): Boolean = true

        override fun getType(uri: Uri): String? = entries[uri.toString()]?.mimeType

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor? {
            val entry = entries[uri.toString()] ?: return null
            val cursor = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
            cursor.addRow(arrayOf(entry.file.name, entry.reportedSize))
            return cursor
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
            openFileCallCount++
            val entry = entries[uri.toString()] ?: return null
            val realPfd = ParcelFileDescriptor.open(entry.file, ParcelFileDescriptor.MODE_READ_ONLY)
            val tracked = TrackedParcelFileDescriptor(realPfd)
            openedPfds.add(tracked)
            return tracked
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    private data class ReceivedImageCall(
        val bytes: ByteArray,
        val mimeType: String?,
        val sizeBytes: Long,
        val sourcePackage: String?
    )

    @Before
    fun setup(): Unit = runBlocking {
        application = ApplicationProvider.getApplicationContext()
        application.getSharedPreferences(ClipboardVaultManager.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        SyncLogger.clear()

        tempSourceDir = File(application.cacheDir, "clip_image_bridge_test").apply {
            deleteRecursively()
            mkdirs()
        }
        ClipboardMediaStorage.getMediaDirectory(application).deleteRecursively()
        ClipboardMediaStorage.getMediaDirectory(application)

        val keyGen = KeyGenerator.getInstance("AES")
        keyGen.init(256)
        setSecurityManagerTestKey(keyGen.generateKey())
        testMediaKey = keyGen.generateKey()
        ClipboardMediaStorage.setTestKeyProviderForTesting { testMediaKey }
        ClipboardMediaStorage.setTestAvailableSpaceProviderForTesting(null)

        db = CartinoDatabase.getDatabase(application)
        db.clipboardDao().clearAllItems()
        db.clipboardDao().clearAllGroups()

        systemClipboard = application.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        systemClipboard.setPrimaryClip(ClipData.newPlainText("", ""))

        ShizukuHelper.resetBackendForTesting()
        ClipboardMonitorService.resetBridgeFactoryForTesting()
    }

    @After
    fun tearDown(): Unit = runBlocking {
        ClipboardVaultManager.awaitPendingJobsForTesting()
        ClipboardMonitorService.resetBridgeFactoryForTesting()
        ShizukuHelper.resetBackendForTesting()
        SyncLogger.clear()
        db.clipboardDao().clearAllItems()
        db.clipboardDao().clearAllGroups()
        setSecurityManagerTestKey(null)
        ClipboardMediaStorage.setTestAvailableSpaceProviderForTesting(null)
        ClipboardMediaStorage.setTestKeyProviderForTesting(null)
        ClipboardMediaStorage.getMediaDirectory(application).deleteRecursively()
        tempSourceDir.deleteRecursively()
    }

    private fun setSecurityManagerTestKey(key: SecretKey?) {
        val field = SecurityManager::class.java.getDeclaredField("cachedSecretKey")
        field.isAccessible = true
        field.set(SecurityManager, key)
    }

    private fun installFakeShizukuBackend(ready: Boolean) {
        ShizukuHelper.backend = object : ShizukuHelper.ShizukuBackend {
            override fun pingBinder(): Boolean = ready
            override fun isPreV11(): Boolean = false
            override fun checkSelfPermission(): Int =
                if (ready) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
            override fun requestPermission(requestCode: Int) = Unit
            override fun addBinderDeadListener(listener: Shizuku.OnBinderDeadListener) = Unit
            override fun removeBinderDeadListener(listener: Shizuku.OnBinderDeadListener) = Unit
            override fun addBinderReceivedListener(listener: Shizuku.OnBinderReceivedListener) = Unit
            override fun removeBinderReceivedListener(listener: Shizuku.OnBinderReceivedListener) = Unit
            override fun addRequestPermissionResultListener(listener: Shizuku.OnRequestPermissionResultListener) = Unit
            override fun removeRequestPermissionResultListener(listener: Shizuku.OnRequestPermissionResultListener) = Unit
        }
    }

    @Test
    fun userService_withImageClipMultiItemWebOrPdfUri_emitsNeitherImageNorText_andCreatesNoRecent_whileTextWorks(): Unit = runBlocking {
        val authority = "com.example.test.clipmedia.ignored"
        val provider = Robolectric.buildContentProvider(FakeClipboardMediaProvider::class.java)
            .create(authority)
            .get()

        val imageBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47) + Random(1234).nextBytes(4 * 1024)
        val imageFile = File(tempSourceDir, "copied_photo.png").apply { writeBytes(imageBytes) }
        val imageUri = Uri.parse("content://$authority/item/1")
        provider.entries[imageUri.toString()] = ProviderEntry(
            file = imageFile,
            mimeType = "image/png",
            reportedSize = imageBytes.size.toLong()
        )

        val pdfFile = File(tempSourceDir, "doc.pdf").apply { writeBytes("%PDF-1.7 sample".toByteArray()) }
        val pdfUri = Uri.parse("content://$authority/doc/1")
        provider.entries[pdfUri.toString()] = ProviderEntry(
            file = pdfFile,
            mimeType = "application/pdf",
            reportedSize = pdfFile.length()
        )

        val receivedImages = mutableListOf<ReceivedImageCall>()
        val receivedTexts = mutableListOf<String?>()
        val userService = ClipboardMonitorUserService(application)
        val callbackField = ClipboardMonitorUserService::class.java.getDeclaredField("callback")
        callbackField.isAccessible = true
        callbackField.set(
            userService,
            object : IClipboardMonitorCallback.Stub() {
                override fun onClipboardTextChanged(text: String?) {
                    receivedTexts.add(text)
                }

                override fun onClipboardImageReceived(
                    pfd: ParcelFileDescriptor?,
                    mimeType: String?,
                    sizeBytes: Long,
                    sourcePackage: String?
                ) {
                    receivedImages.add(
                        ReceivedImageCall(ByteArray(0), mimeType, sizeBytes, sourcePackage)
                    )
                }

                override fun onDiagnosticEvent(
                    code: String?,
                    exceptionClass: String?,
                    authority: String?,
                    mimeSource: String?
                ) = Unit

                override fun onTraceEvent(line: String?) = Unit
            }
        )

        // Single image URI clip
        val imageDescription = ClipDescription("img", arrayOf("image/png")).apply {
            extras = PersistableBundle().apply {
                putString("sourcePackage", "com.source.gallery")
            }
        }
        userService.dispatchClipData(ClipData(imageDescription, ClipData.Item(imageUri)))

        // Multi-item web clip (HTML + image URI)
        val multiWebClip = ClipData(
            ClipDescription("web-img", arrayOf("text/html", "image/png")),
            ClipData.Item("", "<img src=\"https://example.test/p.png\">")
        ).apply {
            addItem(ClipData.Item(imageUri))
        }
        userService.dispatchClipData(multiWebClip, sourcePackageOverride = "com.android.chrome")

        // PDF URI clip
        userService.dispatchClipData(
            ClipData(ClipDescription("pdf", arrayOf("application/pdf")), ClipData.Item(pdfUri))
        )

        ClipboardVaultManager.awaitPendingJobsForTesting()

        assertEquals(0, receivedImages.size)
        assertEquals(0, receivedTexts.size)
        assertEquals(0, provider.openFileCallCount)
        assertEquals(0, userService.rejectedImageCount)
        assertEquals(0, db.clipboardDao().countRecentItems())

        // Plain text clip must continue working normally
        userService.dispatchClipData(ClipData.newPlainText("label", "plain-text-still-works"))
        assertEquals(0, receivedImages.size)
        assertEquals(listOf("plain-text-still-works"), receivedTexts)
    }

    @Test
    fun clipboardMonitorService_receivesPfd_encryptsMedia_recordsRecent_closesPfd_andDoesNotWriteClipboard(): Unit = runBlocking {
        installFakeShizukuBackend(ready = true)
        ClipboardMonitorService.setMonitorEnabled(application, true)
        ClipboardVaultManager.setInAppCopyCaptureEnabled(application, false)
        systemClipboard.setPrimaryClip(ClipData.newPlainText("sentinel", "keep-system-clipboard-intact"))

        val fakeBridge = RecordingFakeBridge()
        ClipboardMonitorService.bridgeFactoryForTesting = { fakeBridge }

        val controller = Robolectric.buildService(ClipboardMonitorService::class.java).create()
        val service = controller.get()
        service.onStartCommand(Intent(application, ClipboardMonitorService::class.java), 0, 1)

        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47) + Random(4242).nextBytes(28 * 1024)
        val expectedSha = sha256Hex(pngBytes)
        val sourceFile = File(tempSourceDir, "secret_user_photo_name.png").apply { writeBytes(pngBytes) }
        val trackedPfd = TrackedParcelFileDescriptor(
            ParcelFileDescriptor.open(sourceFile, ParcelFileDescriptor.MODE_READ_ONLY)
        )

        val callback = fakeBridge.callback!!
        callback.onClipboardImageReceived(
            trackedPfd,
            "image/png",
            pngBytes.size.toLong(),
            "com.example.photos"
        )
        ClipboardVaultManager.awaitPendingJobsForTesting()

        assertTrue("Incoming Binder PFD must be closed", trackedPfd.closed)
        assertEquals(1, service.imageReceivedEventCount)

        val recents = ClipboardVaultManager.observeRecentItems(application).first()
        assertEquals(1, recents.size)
        val stored = recents.single()
        assertTrue(stored.isRecent)
        assertTrue(stored.isImage)
        assertEquals("", stored.content)
        assertEquals("image/png", stored.mimeType)
        assertEquals(pngBytes.size.toLong(), stored.sizeBytes)
        assertEquals(expectedSha, stored.sha256)
        assertEquals(expectedSha, stored.contentHash)
        assertNotNull(stored.storageName)
        assertTrue(ClipboardMediaStorage.exists(application, stored.storageName!!))

        val decrypted = ClipboardMediaStorage.openDecryptedInputStream(application, stored.storageName!!).use {
            it.readBytes()
        }
        assertArrayEquals(pngBytes, decrypted)

        // Never writes into system clipboard
        assertEquals(
            "keep-system-clipboard-intact",
            systemClipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
        )

        // Only diagnostic log with sha256 prefix & counters; never leaks original filename
        val logs = SyncLogger.getAllLogsText()
        assertTrue(logs.contains("CLIPBOARD_MONITOR"))
        assertTrue(logs.contains(expectedSha.take(8)))
        assertFalse(logs.contains("secret_user_photo_name.png"))

        // Second copy of identical image deduplicates in DB and leaves only 1 .cmedia on disk
        val secondTrackedPfd = TrackedParcelFileDescriptor(
            ParcelFileDescriptor.open(sourceFile, ParcelFileDescriptor.MODE_READ_ONLY)
        )
        callback.onClipboardImageReceived(
            secondTrackedPfd,
            "image/png",
            pngBytes.size.toLong(),
            "com.example.photos"
        )
        ClipboardVaultManager.awaitPendingJobsForTesting()
        assertTrue(secondTrackedPfd.closed)
        assertEquals(1, db.clipboardDao().countRecentItems())
        assertEquals(1, ClipboardMediaStorage.getMediaDirectory(application).listFiles().orEmpty().size)

        controller.destroy()
    }

    @Test
    fun clipboardMonitorService_whenPrefDisabled_closesPfdWithoutRecordingAndStopsService(): Unit = runBlocking {
        installFakeShizukuBackend(ready = true)
        ClipboardMonitorService.setMonitorEnabled(application, true)

        val fakeBridge = RecordingFakeBridge()
        ClipboardMonitorService.bridgeFactoryForTesting = { fakeBridge }

        val controller = Robolectric.buildService(ClipboardMonitorService::class.java).create()
        val service = controller.get()
        service.onStartCommand(Intent(application, ClipboardMonitorService::class.java), 0, 1)

        val imageFile = File(tempSourceDir, "ignored_when_disabled.jpg").apply {
            writeBytes(Random(909).nextBytes(2048))
        }
        val trackedPfd = TrackedParcelFileDescriptor(
            ParcelFileDescriptor.open(imageFile, ParcelFileDescriptor.MODE_READ_ONLY)
        )

        ClipboardMonitorService.setMonitorEnabled(application, false)
        fakeBridge.callback!!.onClipboardImageReceived(
            trackedPfd,
            "image/jpeg",
            imageFile.length(),
            "com.example.disabled"
        )
        ShadowLooper.idleMainLooper()
        ClipboardVaultManager.awaitPendingJobsForTesting()

        assertTrue("PFD must be closed even when monitor pref is off", trackedPfd.closed)
        assertEquals(0, db.clipboardDao().countRecentItems())
        assertEquals(0, ClipboardMediaStorage.getMediaDirectory(application).listFiles().orEmpty().size)
        assertTrue(Shadows.shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun clipboardMonitorService_whenImportFromStreamFails_closesPfd_logsRejection_withoutCrashing(): Unit = runBlocking {
        installFakeShizukuBackend(ready = true)
        ClipboardMonitorService.setMonitorEnabled(application, true)

        val fakeBridge = RecordingFakeBridge()
        ClipboardMonitorService.bridgeFactoryForTesting = { fakeBridge }

        val controller = Robolectric.buildService(ClipboardMonitorService::class.java).create()
        val service = controller.get()
        service.onStartCommand(Intent(application, ClipboardMonitorService::class.java), 0, 1)

        val imageBytes = Random(515).nextBytes(4096)
        val imageFile = File(tempSourceDir, "space_fail.webp").apply { writeBytes(imageBytes) }
        val trackedPfd = TrackedParcelFileDescriptor(
            ParcelFileDescriptor.open(imageFile, ParcelFileDescriptor.MODE_READ_ONLY)
        )

        // Trigger deterministic IO failure inside ClipboardMediaStorage.importFromStream
        ClipboardMediaStorage.setTestAvailableSpaceProviderForTesting { 0L }

        fakeBridge.callback!!.onClipboardImageReceived(
            trackedPfd,
            "image/webp",
            imageBytes.size.toLong(),
            "com.example.camera"
        )
        ClipboardVaultManager.awaitPendingJobsForTesting()

        assertTrue("PFD must be closed when importFromStream throws", trackedPfd.closed)
        assertEquals(1, service.imageRejectedEventCount)
        assertEquals(0, db.clipboardDao().countRecentItems())
        assertEquals(0, ClipboardMediaStorage.getMediaDirectory(application).listFiles().orEmpty().size)
        assertFalse(Shadows.shadowOf(service).isStoppedBySelf)
        assertTrue(SyncLogger.getAllLogsText().contains("رد تصویر کلیپ‌بورد: دلیل="))

        controller.destroy()
    }

    @Test
    fun clipboardMonitorPolicy_imageHelpers_validateMimeAndBoundedSha256() {
        assertTrue(ClipboardMonitorPolicy.isSupportedImageMime("image/png"))
        assertTrue(ClipboardMonitorPolicy.isSupportedImageMime("IMAGE/JPEG"))
        assertTrue(ClipboardMonitorPolicy.isSupportedImageMime("image/webp"))
        assertTrue(ClipboardMonitorPolicy.isSupportedImageMime("image/heic"))
        assertFalse(ClipboardMonitorPolicy.isSupportedImageMime("application/pdf"))
        assertFalse(ClipboardMonitorPolicy.isSupportedImageMime("text/plain"))
        assertFalse(ClipboardMonitorPolicy.isSupportedImageMime("image/"))
        assertFalse(ClipboardMonitorPolicy.isSupportedImageMime(null))

        val sample = Random(77).nextBytes(128 * 1024 + 17)
        val (sha, total) = ClipboardMonitorPolicy.computeSha256FromStream(
            inputStream = ByteArrayInputStream(sample),
            sizeLimitBytes = ClipboardMediaStorage.MAX_IMAGE_BYTES
        )
        assertEquals(sha256Hex(sample), sha)
        assertEquals(sample.size.toLong(), total)

        try {
            ClipboardMonitorPolicy.computeSha256FromStream(
                inputStream = ByteArrayInputStream(sample),
                sizeLimitBytes = 1024L
            )
            fail("Expected ClipboardMediaTooLargeException when stream exceeds size limit")
        } catch (expected: ClipboardMediaTooLargeException) {
            assertTrue(expected.message?.contains("1024") == true)
        }
    }

    private fun sha256Hex(bytes: ByteArray): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
    }
}
