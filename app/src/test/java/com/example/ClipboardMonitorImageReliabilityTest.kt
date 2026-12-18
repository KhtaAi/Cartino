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
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CartinoDatabase
import com.example.shizuku.ClipboardMonitorUserService
import com.example.shizuku.IClipboardMonitorCallback
import com.example.util.ClipboardMediaStorage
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import rikka.shizuku.Shizuku
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ClipboardMonitorImageReliabilityTest {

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
        val mimeType: String?,
        val reportedSize: Long?,
        val scriptedOpenFailures: ArrayDeque<Throwable> = ArrayDeque()
    )

    private class ReliableTestContentProvider : ContentProvider() {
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
            if (entry.scriptedOpenFailures.isNotEmpty()) {
                throw entry.scriptedOpenFailures.removeFirst()
            }
            val realPfd = ParcelFileDescriptor.open(entry.file, ParcelFileDescriptor.MODE_READ_ONLY)
            val tracked = TrackedParcelFileDescriptor(realPfd)
            openedPfds.add(tracked)
            return tracked
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    private data class CapturedImage(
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

        tempSourceDir = File(application.cacheDir, "clip_image_reliability_test").apply {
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

    private fun attachCallbackForTesting(
        userService: ClipboardMonitorUserService,
        callback: IClipboardMonitorCallback
    ) {
        val field = ClipboardMonitorUserService::class.java.getDeclaredField("callback")
        field.isAccessible = true
        field.set(userService, callback)
    }

    @Test
    fun mimeFallback_whenClipDescriptionIsWildcardOrNonImage_usesShellContentResolverAndAnyImageSource() {
        val authority = "com.example.test.clipmedia.mimefallback"
        val provider = Robolectric.buildContentProvider(ReliableTestContentProvider::class.java)
            .create(authority)
            .get()

        val webpBytes = Random(11).nextBytes(2048)
        val jpegBytes = Random(22).nextBytes(3072)
        val wildcardBytes = Random(33).nextBytes(1024)

        val webpUri = Uri.parse("content://$authority/item/no_ext_1")
        val jpegUri = Uri.parse("content://$authority/item/no_ext_2")
        val wildcardUri = Uri.parse("content://$authority/item/no_ext_3")

        provider.entries[webpUri.toString()] = ProviderEntry(
            file = File(tempSourceDir, "blob1").apply { writeBytes(webpBytes) },
            mimeType = "image/webp",
            reportedSize = webpBytes.size.toLong()
        )
        provider.entries[jpegUri.toString()] = ProviderEntry(
            file = File(tempSourceDir, "blob2").apply { writeBytes(jpegBytes) },
            mimeType = "image/jpeg",
            reportedSize = jpegBytes.size.toLong()
        )
        provider.entries[wildcardUri.toString()] = ProviderEntry(
            file = File(tempSourceDir, "blob3").apply { writeBytes(wildcardBytes) },
            mimeType = null,
            reportedSize = wildcardBytes.size.toLong()
        )

        val captured = mutableListOf<CapturedImage>()
        val userService = ClipboardMonitorUserService(application)
        attachCallbackForTesting(
            userService,
            object : IClipboardMonitorCallback.Stub() {
                override fun onClipboardTextChanged(text: String?) = Unit
                override fun onClipboardImageReceived(
                    pfd: ParcelFileDescriptor?,
                    mimeType: String?,
                    sizeBytes: Long,
                    sourcePackage: String?
                ) {
                    val bytes = ParcelFileDescriptor.AutoCloseInputStream(pfd!!).use { it.readBytes() }
                    captured.add(CapturedImage(bytes, mimeType, sizeBytes, sourcePackage))
                }
            }
        )

        // 1) ClipDescription = "image/*" -> fallback to ContentResolver.getType -> "image/webp"
        userService.dispatchClipData(
            ClipData(ClipDescription("wild", arrayOf("image/*")), ClipData.Item(webpUri))
        )
        // 2) ClipDescription = "application/octet-stream" -> fallback to ContentResolver.getType -> "image/jpeg"
        userService.dispatchClipData(
            ClipData(ClipDescription("bin", arrayOf("application/octet-stream")), ClipData.Item(jpegUri))
        )
        // 3) ClipDescription = "image/*" and ContentResolver.getType = null -> still treated as image/*
        userService.dispatchClipData(
            ClipData(ClipDescription("wild2", arrayOf("image/*")), ClipData.Item(wildcardUri))
        )

        assertEquals(3, captured.size)
        assertEquals("image/webp", captured[0].mimeType)
        assertArrayEquals(webpBytes, captured[0].bytes)
        assertEquals("image/jpeg", captured[1].mimeType)
        assertArrayEquals(jpegBytes, captured[1].bytes)
        assertEquals("image/*", captured[2].mimeType)
        assertArrayEquals(wildcardBytes, captured[2].bytes)
        assertEquals(3, provider.openFileCallCount)
        assertTrue(provider.openedPfds.all { it.closed })
    }

    @Test
    fun streamOpenRetry_whenTransientSecurityOrFileNotFoundOccurs_retriesWith250And750DelaysThenSucceeds() {
        val authority = "com.example.test.clipmedia.retry"
        val provider = Robolectric.buildContentProvider(ReliableTestContentProvider::class.java)
            .create(authority)
            .get()

        val imageBytes = Random(101).nextBytes(8192)
        val imageUri = Uri.parse("content://$authority/item/transient")
        provider.entries[imageUri.toString()] = ProviderEntry(
            file = File(tempSourceDir, "transient.png").apply { writeBytes(imageBytes) },
            mimeType = "image/png",
            reportedSize = imageBytes.size.toLong(),
            scriptedOpenFailures = ArrayDeque(
                listOf(
                    SecurityException("transient permission grant lag"),
                    FileNotFoundException("transient file write in progress")
                )
            )
        )

        val recordedDelays = mutableListOf<Long>()
        val captured = mutableListOf<CapturedImage>()
        val userService = ClipboardMonitorUserService(application).apply {
            sleepForTesting = { delayMs -> recordedDelays.add(delayMs) }
        }
        attachCallbackForTesting(
            userService,
            object : IClipboardMonitorCallback.Stub() {
                override fun onClipboardTextChanged(text: String?) = Unit
                override fun onClipboardImageReceived(
                    pfd: ParcelFileDescriptor?,
                    mimeType: String?,
                    sizeBytes: Long,
                    sourcePackage: String?
                ) {
                    val bytes = ParcelFileDescriptor.AutoCloseInputStream(pfd!!).use { it.readBytes() }
                    captured.add(CapturedImage(bytes, mimeType, sizeBytes, sourcePackage))
                }
            }
        )

        userService.dispatchClipData(
            ClipData(ClipDescription("img", arrayOf("image/png")), ClipData.Item(imageUri))
        )

        assertEquals(listOf(250L, 750L), recordedDelays)
        assertEquals(2, userService.retryAttemptCount)
        assertEquals(3, provider.openFileCallCount)
        assertEquals(0, userService.rejectedImageCount)
        assertEquals(1, captured.size)
        assertArrayEquals(imageBytes, captured.single().bytes)
        assertTrue(provider.openedPfds.all { it.closed })
    }

    @Test
    fun appSideShaAndStreamingLimit_whenSizeUnknownMinusOne_computesExpectedShaAndEnforces25MbLimit(): Unit = runBlocking {
        installFakeShizukuBackend(ready = true)
        ClipboardMonitorService.setMonitorEnabled(application, true)

        val fakeBridge = RecordingFakeBridge()
        ClipboardMonitorService.bridgeFactoryForTesting = { fakeBridge }

        val controller = Robolectric.buildService(ClipboardMonitorService::class.java).create()
        val service = controller.get()
        service.onStartCommand(Intent(application, ClipboardMonitorService::class.java), 0, 1)

        // Part A: Unknown size (-1L) via UserService -> app computes exact sha256 and actual sizeBytes
        val authority = "com.example.test.clipmedia.appsha"
        val provider = Robolectric.buildContentProvider(ReliableTestContentProvider::class.java)
            .create(authority)
            .get()
        val payload = Random(555).nextBytes(16 * 1024 + 93)
        val expectedSha = sha256Hex(payload)
        val unknownSizeUri = Uri.parse("content://$authority/item/unknown_size")
        provider.entries[unknownSizeUri.toString()] = ProviderEntry(
            file = File(tempSourceDir, "unknown.png").apply { writeBytes(payload) },
            mimeType = "image/png",
            reportedSize = null
        )

        val userService = ClipboardMonitorUserService(application)
        var sentSizeBytes: Long? = null
        attachCallbackForTesting(
            userService,
            object : IClipboardMonitorCallback.Stub() {
                override fun onClipboardTextChanged(text: String?) = Unit
                override fun onClipboardImageReceived(
                    pfd: ParcelFileDescriptor?,
                    mimeType: String?,
                    sizeBytes: Long,
                    sourcePackage: String?
                ) {
                    sentSizeBytes = sizeBytes
                    fakeBridge.callback!!.onClipboardImageReceived(pfd, mimeType, sizeBytes, sourcePackage)
                    runBlocking { ClipboardVaultManager.awaitPendingJobsForTesting() }
                }
            }
        )

        userService.dispatchClipData(
            ClipData(ClipDescription("img", arrayOf("image/png")), ClipData.Item(unknownSizeUri))
        )
        ClipboardVaultManager.awaitPendingJobsForTesting()

        assertEquals(-1L, sentSizeBytes)
        assertEquals(1, service.imageReceivedEventCount)
        assertTrue(provider.openedPfds.all { it.closed })

        val stored = ClipboardVaultManager.observeRecentItems(application).first().single()
        assertEquals(expectedSha, stored.sha256)
        assertEquals(payload.size.toLong(), stored.sizeBytes)

        // Part B: App-side streaming limit rejects > 25MB even when sizeBytes == -1L
        val oversizedBytes = ByteArray(ClipboardMediaStorage.MAX_IMAGE_BYTES.toInt() + 128) { 0x2B }
        val oversizedFile = File(tempSourceDir, "too_big_stream.jpg").apply { writeBytes(oversizedBytes) }
        val oversizedTrackedPfd = TrackedParcelFileDescriptor(
            ParcelFileDescriptor.open(oversizedFile, ParcelFileDescriptor.MODE_READ_ONLY)
        )
        fakeBridge.callback!!.onClipboardImageReceived(
            oversizedTrackedPfd,
            "image/jpeg",
            -1L,
            "com.example.oversized"
        )
        ClipboardVaultManager.awaitPendingJobsForTesting()

        assertTrue(oversizedTrackedPfd.closed)
        assertEquals(1, service.imageRejectedEventCount)
        assertEquals(1, db.clipboardDao().countRecentItems())
        assertTrue(SyncLogger.getAllLogsText().contains("دلیل=حجم_بیش_از_سقف"))

        controller.destroy()
    }

    @Test
    fun callbackExceptionIsolation_whenCallbackThrows_neverPropagatesToBinder_listenerSurvivesAndDeliversNextEvent(): Unit = runBlocking {
        // Part A: App-side monitorCallback catches exceptions and keeps receiving subsequent events
        installFakeShizukuBackend(ready = true)
        ClipboardMonitorService.setMonitorEnabled(application, true)
        val fakeBridge = RecordingFakeBridge()
        ClipboardMonitorService.bridgeFactoryForTesting = { fakeBridge }

        val controller = Robolectric.buildService(ClipboardMonitorService::class.java).create()
        val service = controller.get()
        service.onStartCommand(Intent(application, ClipboardMonitorService::class.java), 0, 1)

        var shouldThrowInPreHook = true
        service.onImageReceivedPreHookForTesting = {
            if (shouldThrowInPreHook) {
                throw IllegalStateException("simulated app callback crash")
            }
        }

        val firstBytes = Random(701).nextBytes(4096)
        val firstFile = File(tempSourceDir, "first.png").apply { writeBytes(firstBytes) }
        val firstPfd = TrackedParcelFileDescriptor(
            ParcelFileDescriptor.open(firstFile, ParcelFileDescriptor.MODE_READ_ONLY)
        )
        // Must NOT throw out of binder callback
        fakeBridge.callback!!.onClipboardImageReceived(firstPfd, "image/png", firstBytes.size.toLong(), "pkg")
        ClipboardVaultManager.awaitPendingJobsForTesting()

        assertTrue(firstPfd.closed)
        assertEquals(1, service.imageRejectedEventCount)
        assertEquals(0, service.imageReceivedEventCount)
        assertFalse(Shadows.shadowOf(service).isStoppedBySelf)

        // Next event must succeed
        shouldThrowInPreHook = false
        val secondBytes = Random(702).nextBytes(4096)
        val secondFile = File(tempSourceDir, "second.png").apply { writeBytes(secondBytes) }
        val secondPfd = TrackedParcelFileDescriptor(
            ParcelFileDescriptor.open(secondFile, ParcelFileDescriptor.MODE_READ_ONLY)
        )
        fakeBridge.callback!!.onClipboardImageReceived(secondPfd, "image/png", secondBytes.size.toLong(), "pkg")
        ClipboardVaultManager.awaitPendingJobsForTesting()

        assertTrue(secondPfd.closed)
        assertEquals(1, service.imageReceivedEventCount)
        assertEquals(1, db.clipboardDao().countRecentItems())
        controller.destroy()

        // Part B: UserService keeps listener alive even if an unguarded callback throws RuntimeException
        val authority = "com.example.test.clipmedia.isolation"
        val provider = Robolectric.buildContentProvider(ReliableTestContentProvider::class.java)
            .create(authority)
            .get()
        val uri1 = Uri.parse("content://$authority/item/err1")
        val uri2 = Uri.parse("content://$authority/item/ok2")
        val okBytes = Random(703).nextBytes(2048)
        provider.entries[uri1.toString()] = ProviderEntry(
            File(tempSourceDir, "e1.png").apply { writeBytes(Random(704).nextBytes(1024)) },
            "image/png",
            1024L
        )
        provider.entries[uri2.toString()] = ProviderEntry(
            File(tempSourceDir, "e2.png").apply { writeBytes(okBytes) },
            "image/png",
            okBytes.size.toLong()
        )

        val userService = ClipboardMonitorUserService(application)
        val delivered = mutableListOf<ByteArray>()
        var failFirst = true
        userService.startMonitoring(
            object : IClipboardMonitorCallback.Stub() {
                override fun onClipboardTextChanged(text: String?) = Unit
                override fun onClipboardImageReceived(
                    pfd: ParcelFileDescriptor?,
                    mimeType: String?,
                    sizeBytes: Long,
                    sourcePackage: String?
                ) {
                    if (failFirst) {
                        failFirst = false
                        throw RuntimeException("uncaught remote callback error")
                    }
                    delivered.add(ParcelFileDescriptor.AutoCloseInputStream(pfd!!).use { it.readBytes() })
                }
            }
        )

        userService.dispatchClipData(ClipData(ClipDescription("1", arrayOf("image/png")), ClipData.Item(uri1)))
        assertTrue(userService.isListenerActiveForTesting)
        userService.dispatchClipData(ClipData(ClipDescription("2", arrayOf("image/png")), ClipData.Item(uri2)))

        assertEquals(1, delivered.size)
        assertArrayEquals(okBytes, delivered.single())
        assertTrue(provider.openedPfds.all { it.closed })
    }

    @Test
    fun pfdClosedInAllPaths_success_oversized_retriesExhausted_null_and_ioFailure(): Unit = runBlocking {
        val authority = "com.example.test.clipmedia.pfdclose"
        val provider = Robolectric.buildContentProvider(ReliableTestContentProvider::class.java)
            .create(authority)
            .get()

        // 1) UserService: statSize > maxImageBytesForTesting -> closes PFD without calling callback
        val smallLimitBytes = Random(801).nextBytes(2048)
        val oversizedUri = Uri.parse("content://$authority/item/stat_oversized")
        provider.entries[oversizedUri.toString()] = ProviderEntry(
            file = File(tempSourceDir, "stat_over.png").apply { writeBytes(smallLimitBytes) },
            mimeType = "image/png",
            reportedSize = null
        )

        // 2) UserService: retry exhaustion with IOException
        val failingUri = Uri.parse("content://$authority/item/io_fail")
        provider.entries[failingUri.toString()] = ProviderEntry(
            file = File(tempSourceDir, "io_fail.png").apply { writeBytes(smallLimitBytes) },
            mimeType = "image/png",
            reportedSize = smallLimitBytes.size.toLong(),
            scriptedOpenFailures = ArrayDeque(
                listOf(IOException("e1"), IOException("e2"), IOException("e3"))
            )
        )

        // 3) UserService: normal success
        val okBytes = Random(802).nextBytes(1024)
        val okUri = Uri.parse("content://$authority/item/ok")
        provider.entries[okUri.toString()] = ProviderEntry(
            file = File(tempSourceDir, "ok.png").apply { writeBytes(okBytes) },
            mimeType = "image/png",
            reportedSize = okBytes.size.toLong()
        )

        val userService = ClipboardMonitorUserService(application).apply {
            maxImageBytesForTesting = 1500L
            sleepForTesting = { }
        }
        attachCallbackForTesting(
            userService,
            object : IClipboardMonitorCallback.Stub() {
                override fun onClipboardTextChanged(text: String?) = Unit
                override fun onClipboardImageReceived(
                    pfd: ParcelFileDescriptor?,
                    mimeType: String?,
                    sizeBytes: Long,
                    sourcePackage: String?
                ) {
                    // Intentionally do NOT close pfd here to verify UserService's finally closes it
                }
            }
        )

        userService.dispatchClipData(ClipData(ClipDescription("1", arrayOf("image/png")), ClipData.Item(oversizedUri)))
        userService.dispatchClipData(ClipData(ClipDescription("2", arrayOf("image/png")), ClipData.Item(failingUri)))
        userService.dispatchClipData(ClipData(ClipDescription("3", arrayOf("image/png")), ClipData.Item(okUri)))

        assertEquals(2, userService.rejectedImageCount)
        assertEquals(2, provider.openedPfds.size) // stat_oversized + ok (io_fail threw before creating PFD)
        assertTrue(provider.openedPfds.all { it.closed })

        // 4) App side: invalid MIME, sizeBytes > MAX_IMAGE_BYTES, and IOException close PFD
        installFakeShizukuBackend(ready = true)
        ClipboardMonitorService.setMonitorEnabled(application, true)
        val fakeBridge = RecordingFakeBridge()
        ClipboardMonitorService.bridgeFactoryForTesting = { fakeBridge }
        val controller = Robolectric.buildService(ClipboardMonitorService::class.java).create()
        controller.get().onStartCommand(Intent(application, ClipboardMonitorService::class.java), 0, 1)

        val pfdInvalidMime = TrackedParcelFileDescriptor(
            ParcelFileDescriptor.open(File(tempSourceDir, "ok.png"), ParcelFileDescriptor.MODE_READ_ONLY)
        )
        val pfdOverLimit = TrackedParcelFileDescriptor(
            ParcelFileDescriptor.open(File(tempSourceDir, "ok.png"), ParcelFileDescriptor.MODE_READ_ONLY)
        )
        fakeBridge.callback!!.onClipboardImageReceived(pfdInvalidMime, "application/pdf", 1024L, "pkg")
        fakeBridge.callback!!.onClipboardImageReceived(
            pfdOverLimit,
            "image/png",
            ClipboardMediaStorage.MAX_IMAGE_BYTES + 1L,
            "pkg"
        )
        fakeBridge.callback!!.onClipboardImageReceived(null, "image/png", 100L, "pkg")
        ClipboardVaultManager.awaitPendingJobsForTesting()

        assertTrue(pfdInvalidMime.closed)
        assertTrue(pfdOverLimit.closed)
        controller.destroy()
    }

    @Test
    fun compensatoryRead_onStartMonitoringAndReconnect_emitsCurrentClipAndDeduplicatesConsecutive() {
        val authority = "com.example.test.clipmedia.compensatory"
        val provider = Robolectric.buildContentProvider(ReliableTestContentProvider::class.java)
            .create(authority)
            .get()

        val initialBytes = Random(901).nextBytes(3072)
        val initialUri = Uri.parse("content://$authority/item/initial")
        provider.entries[initialUri.toString()] = ProviderEntry(
            file = File(tempSourceDir, "initial.png").apply { writeBytes(initialBytes) },
            mimeType = "image/png",
            reportedSize = initialBytes.size.toLong()
        )

        var currentClip: ClipData = ClipData(ClipDescription("img", arrayOf("image/png")), ClipData.Item(initialUri))
        val emittedImages = mutableListOf<CapturedImage>()
        val emittedTexts = mutableListOf<String?>()

        val userService = ClipboardMonitorUserService(application).apply {
            primaryClipOverrideForTesting = { currentClip to "com.gallery.app" }
        }

        val callback1 = object : IClipboardMonitorCallback.Stub() {
            override fun onClipboardTextChanged(text: String?) {
                emittedTexts.add(text)
            }

            override fun onClipboardImageReceived(
                pfd: ParcelFileDescriptor?,
                mimeType: String?,
                sizeBytes: Long,
                sourcePackage: String?
            ) {
                val bytes = ParcelFileDescriptor.AutoCloseInputStream(pfd!!).use { it.readBytes() }
                emittedImages.add(CapturedImage(bytes, mimeType, sizeBytes, sourcePackage))
            }
        }

        // Initial startMonitoring must perform compensatory read for the existing image clip
        userService.startMonitoring(callback1)
        assertEquals(1, emittedImages.size)
        assertArrayEquals(initialBytes, emittedImages[0].bytes)
        assertEquals("com.gallery.app", emittedImages[0].sourcePackage)

        // Reconnect (calling startMonitoring with refreshed callback while clip hasn't changed) -> deduped
        userService.startMonitoring(callback1)
        assertEquals(1, emittedImages.size)

        // Clipboard changes while reconnecting to plain text -> compensatory read on reconnect emits new text
        currentClip = ClipData.newPlainText("txt", "copied-before-reconnect")
        userService.startMonitoring(callback1)
        assertEquals(listOf("copied-before-reconnect"), emittedTexts)
        assertTrue(provider.openedPfds.all { it.closed })
    }

    @Test
    fun dedupeInRetry_failedClipNotMarkedEmitted_succeededRetryClipDeduplicatedOnRepeat() {
        val authority = "com.example.test.clipmedia.retrydedupe"
        val provider = Robolectric.buildContentProvider(ReliableTestContentProvider::class.java)
            .create(authority)
            .get()

        val imgBytes = Random(950).nextBytes(4096)
        val uri = Uri.parse("content://$authority/item/retry_dedupe")
        val entry = ProviderEntry(
            file = File(tempSourceDir, "retry_dedupe.png").apply { writeBytes(imgBytes) },
            mimeType = "image/png",
            reportedSize = imgBytes.size.toLong(),
            scriptedOpenFailures = ArrayDeque(
                listOf(
                    SecurityException("fail-1"),
                    SecurityException("fail-2"),
                    SecurityException("fail-3")
                )
            )
        )
        provider.entries[uri.toString()] = entry

        val received = mutableListOf<ByteArray>()
        val userService = ClipboardMonitorUserService(application).apply {
            sleepForTesting = { }
        }
        attachCallbackForTesting(
            userService,
            object : IClipboardMonitorCallback.Stub() {
                override fun onClipboardTextChanged(text: String?) = Unit
                override fun onClipboardImageReceived(
                    pfd: ParcelFileDescriptor?,
                    mimeType: String?,
                    sizeBytes: Long,
                    sourcePackage: String?
                ) {
                    received.add(ParcelFileDescriptor.AutoCloseInputStream(pfd!!).use { it.readBytes() })
                }
            }
        )

        val clip = ClipData(ClipDescription("img", arrayOf("image/png")), ClipData.Item(uri))

        // First dispatch fails all 3 attempts -> rejected, must NOT be marked as emitted
        userService.dispatchClipData(clip)
        assertEquals(0, received.size)
        assertEquals(1, userService.rejectedImageCount)

        // Now next attempt fails once and succeeds on retry #1 -> emits once
        entry.scriptedOpenFailures.addLast(IOException("transient-1"))
        userService.dispatchClipData(clip)
        assertEquals(1, received.size)
        assertArrayEquals(imgBytes, received.single())

        // Duplicate dispatch of the same clip after retry succeeded -> suppressed by dedupe
        userService.dispatchClipData(clip)
        assertEquals(1, received.size)
        assertEquals(5, provider.openFileCallCount)
        assertTrue(provider.openedPfds.all { it.closed })
    }

    private fun sha256Hex(bytes: ByteArray): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
    }
}
