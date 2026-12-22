package com.example

import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CartinoDatabase
import com.example.shizuku.ClipboardMonitorPolicy
import com.example.shizuku.ClipboardMonitorUserService
import com.example.shizuku.IClipboardMonitorCallback
import com.example.util.ClipboardMediaStorage
import com.example.util.ClipboardMonitorService
import com.example.util.ClipboardMonitorTrace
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
        val scriptedOpenFailures: ArrayDeque<Throwable> = ArrayDeque(),
        val dataPath: String? = null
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
            val cursor = MatrixCursor(
                arrayOf(
                    OpenableColumns.DISPLAY_NAME,
                    OpenableColumns.SIZE,
                    MediaStore.MediaColumns.DATA
                )
            )
            cursor.addRow(arrayOf(entry.file.name, entry.reportedSize, entry.dataPath))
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

                override fun onDiagnosticEvent(
                    code: String?,
                    exceptionClass: String?,
                    authority: String?,
                    mimeSource: String?
                ) = Unit
                override fun onTraceEvent(line: String?) = Unit
                override fun onImageClipPending(uriString: String?, mimeType: String?) = Unit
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

                override fun onDiagnosticEvent(
                    code: String?,
                    exceptionClass: String?,
                    authority: String?,
                    mimeSource: String?
                ) = Unit
                override fun onTraceEvent(line: String?) = Unit
                override fun onImageClipPending(uriString: String?, mimeType: String?) = Unit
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

                override fun onDiagnosticEvent(
                    code: String?,
                    exceptionClass: String?,
                    authority: String?,
                    mimeSource: String?
                ) = Unit
                override fun onTraceEvent(line: String?) = Unit
                override fun onImageClipPending(uriString: String?, mimeType: String?) = Unit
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

                override fun onDiagnosticEvent(
                    code: String?,
                    exceptionClass: String?,
                    authority: String?,
                    mimeSource: String?
                ) = Unit
                override fun onTraceEvent(line: String?) = Unit
                override fun onImageClipPending(uriString: String?, mimeType: String?) = Unit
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

                override fun onDiagnosticEvent(
                    code: String?,
                    exceptionClass: String?,
                    authority: String?,
                    mimeSource: String?
                ) = Unit
                override fun onTraceEvent(line: String?) = Unit
                override fun onImageClipPending(uriString: String?, mimeType: String?) = Unit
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

            override fun onDiagnosticEvent(
                code: String?,
                exceptionClass: String?,
                authority: String?,
                mimeSource: String?
            ) = Unit
            override fun onTraceEvent(line: String?) = Unit
            override fun onImageClipPending(uriString: String?, mimeType: String?) = Unit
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

                override fun onDiagnosticEvent(
                    code: String?,
                    exceptionClass: String?,
                    authority: String?,
                    mimeSource: String?
                ) = Unit
                override fun onTraceEvent(line: String?) = Unit
                override fun onImageClipPending(uriString: String?, mimeType: String?) = Unit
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

    @Test
    fun chooseImageItemIndex_handlesHtmlPlusImage_textOnly_andUriWithoutMime() {
        // 1) html + image description -> image index (1)
        val htmlImageDesc = ClipDescription("web", arrayOf("text/html", "image/png"))
        assertEquals(1, ClipboardMonitorPolicy.chooseImageItemIndex(htmlImageDesc, 2))

        val htmlImageClip = ClipData(
            htmlImageDesc,
            ClipData.Item("caption", "<img src=\"https://example.test/p.png\">", null, null)
        ).apply {
            addItem(ClipData.Item(Uri.parse("content://com.example.web/img/1")))
        }
        assertEquals(1, ClipboardMonitorPolicy.chooseImageItemIndex(htmlImageClip))

        // 2) Text-only clip -> -1
        val textDesc = ClipDescription("txt", arrayOf("text/plain"))
        assertEquals(-1, ClipboardMonitorPolicy.chooseImageItemIndex(textDesc, 1))
        assertEquals(-1, ClipboardMonitorPolicy.chooseImageItemIndex(ClipData.newPlainText("lbl", "hello")))

        // 3) URI clip without image MIME -> URI item index
        val uriOnlyNoImageMime = ClipData(
            ClipDescription("bin", arrayOf("application/octet-stream")),
            ClipData.Item(Uri.parse("content://com.example.web/blob/42"))
        )
        assertEquals(0, ClipboardMonitorPolicy.chooseImageItemIndex(uriOnlyNoImageMime))

        val htmlThenUriNoImageMime = ClipData(
            ClipDescription("web", arrayOf("text/html", "text/uri-list")),
            ClipData.Item("caption", "<p>hi</p>", null, null)
        ).apply {
            addItem(ClipData.Item(Uri.parse("content://com.example.web/blob/photo.webp")))
        }
        assertEquals(1, ClipboardMonitorPolicy.chooseImageItemIndex(htmlThenUriNoImageMime))

        // Verify MIME source labels across description / resolver / extension / fallback
        assertEquals(
            ClipboardMonitorPolicy.MimeResolution("image/png", ClipboardMonitorPolicy.MIME_SOURCE_DESCRIPTION),
            ClipboardMonitorPolicy.resolveImageOrClipMimeTypeWithSource(htmlImageClip) { null }
        )
        assertEquals(
            ClipboardMonitorPolicy.MimeResolution("image/jpeg", ClipboardMonitorPolicy.MIME_SOURCE_RESOLVER),
            ClipboardMonitorPolicy.resolveImageOrClipMimeTypeWithSource(uriOnlyNoImageMime) { "image/jpeg" }
        )
        assertEquals(
            ClipboardMonitorPolicy.MimeResolution("image/webp", ClipboardMonitorPolicy.MIME_SOURCE_EXTENSION),
            ClipboardMonitorPolicy.resolveImageOrClipMimeTypeWithSource(htmlThenUriNoImageMime) { null }
        )
        val wildcardClip = ClipData(
            ClipDescription("wild", arrayOf("image/*")),
            ClipData.Item(Uri.parse("content://com.example.web/blob/noext"))
        )
        assertEquals(
            ClipboardMonitorPolicy.MimeResolution("image/*", ClipboardMonitorPolicy.MIME_SOURCE_FALLBACK),
            ClipboardMonitorPolicy.resolveImageOrClipMimeTypeWithSource(wildcardClip) { null }
        )
    }

    @Test
    fun userService_usesShellIdentityResolverSeam_withComAndroidShellCallingPackage() {
        val authority = "com.example.test.clipmedia.shellid"
        val provider = Robolectric.buildContentProvider(ReliableTestContentProvider::class.java)
            .create(authority)
            .get()

        val bytesA = Random(1201).nextBytes(2048)
        val uriA = Uri.parse("content://$authority/item/shell_a")
        provider.entries[uriA.toString()] = ProviderEntry(
            file = File(tempSourceDir, "shell_a.png").apply { writeBytes(bytesA) },
            mimeType = "image/png",
            reportedSize = bytesA.size.toLong()
        )

        val bytesB = Random(1202).nextBytes(2048)
        val uriB = Uri.parse("content://$authority/item/shell_b")
        provider.entries[uriB.toString()] = ProviderEntry(
            file = File(tempSourceDir, "shell_b.webp").apply { writeBytes(bytesB) },
            mimeType = "image/webp",
            reportedSize = bytesB.size.toLong()
        )

        val captured = mutableListOf<CapturedImage>()
        val cb = object : IClipboardMonitorCallback.Stub() {
            override fun onClipboardTextChanged(text: String?) = Unit
            override fun onClipboardImageReceived(
                pfd: ParcelFileDescriptor?,
                mimeType: String?,
                sizeBytes: Long,
                sourcePackage: String?
            ) {
                captured.add(
                    CapturedImage(
                        bytes = ParcelFileDescriptor.AutoCloseInputStream(pfd!!).use { it.readBytes() },
                        mimeType = mimeType,
                        sizeBytes = sizeBytes,
                        sourcePackage = sourcePackage
                    )
                )
            }

            override fun onDiagnosticEvent(
                code: String?,
                exceptionClass: String?,
                authority: String?,
                mimeSource: String?
            ) = Unit
            override fun onTraceEvent(line: String?) = Unit
            override fun onImageClipPending(uriString: String?, mimeType: String?) = Unit
        }

        // Part A: resolverFactoryForTesting seam asserts callingPackage == com.android.shell
        val factoryCallingPackages = mutableListOf<String>()
        val userServiceWithFactory = ClipboardMonitorUserService(application).apply {
            resolverFactoryForTesting = { ctx, callingPkg ->
                factoryCallingPackages.add(callingPkg)
                ctx?.contentResolver
            }
        }
        attachCallbackForTesting(userServiceWithFactory, cb)

        userServiceWithFactory.dispatchClipData(
            ClipData(ClipDescription("imgA", arrayOf("image/*")), ClipData.Item(uriA))
        )
        assertEquals(listOf(ClipboardMonitorUserService.SHELL_PACKAGE_NAME), factoryCallingPackages)
        assertEquals("com.android.shell", userServiceWithFactory.lastResolverCallingPackageForTesting)
        assertEquals(1, captured.size)
        assertEquals("image/png", captured[0].mimeType)
        assertArrayEquals(bytesA, captured[0].bytes)

        // Part B: packageContextFactoryForTesting seam asserts createPackageContext flags and com.android.shell identity
        var seenPackage: String? = null
        var seenFlags: Int? = null
        var wrapperResolverQueries = 0
        val shellWrappedContext = object : ContextWrapper(application) {
            override fun getPackageName(): String = ClipboardMonitorUserService.SHELL_PACKAGE_NAME
            override fun getOpPackageName(): String = ClipboardMonitorUserService.SHELL_PACKAGE_NAME
            override fun getContentResolver(): android.content.ContentResolver {
                wrapperResolverQueries++
                return super.getContentResolver()
            }
        }
        val userServiceWithContextSeam = ClipboardMonitorUserService(application).apply {
            packageContextFactoryForTesting = { _, pkg, flags ->
                seenPackage = pkg
                seenFlags = flags
                shellWrappedContext
            }
        }
        attachCallbackForTesting(userServiceWithContextSeam, cb)

        userServiceWithContextSeam.dispatchClipData(
            ClipData(ClipDescription("imgB", arrayOf("image/*")), ClipData.Item(uriB))
        )
        assertEquals("com.android.shell", seenPackage)
        assertEquals(Context.CONTEXT_IGNORE_SECURITY, seenFlags)
        assertTrue(wrapperResolverQueries > 0)
        assertEquals("com.android.shell", userServiceWithContextSeam.lastResolverCallingPackageForTesting)
        assertEquals(2, captured.size)
        assertEquals("image/webp", captured[1].mimeType)
        assertArrayEquals(bytesB, captured[1].bytes)
        assertTrue(provider.openedPfds.all { it.closed })
    }

    @Test
    fun multiItemWebClip_item0HtmlAndItem1Image_deliversImageCallback_inEventAndCompensatoryPaths() {
        val authority = "com.example.test.clipmedia.multiitem"
        val provider = Robolectric.buildContentProvider(ReliableTestContentProvider::class.java)
            .create(authority)
            .get()

        val webImageBytes = Random(1301).nextBytes(4096)
        val webImageUri = Uri.parse("content://$authority/web/copied_image_no_ext")
        provider.entries[webImageUri.toString()] = ProviderEntry(
            file = File(tempSourceDir, "web_img.png").apply { writeBytes(webImageBytes) },
            mimeType = "image/png",
            reportedSize = webImageBytes.size.toLong()
        )

        val multiItemClip = ClipData(
            ClipDescription("web-img", arrayOf("text/html", "image/png")),
            ClipData.Item("alt", "<img src=\"https://example.test/img.png\">", null, null)
        ).apply {
            addItem(ClipData.Item(webImageUri))
        }

        val capturedImages = mutableListOf<CapturedImage>()
        val capturedTexts = mutableListOf<String?>()
        val cb = object : IClipboardMonitorCallback.Stub() {
            override fun onClipboardTextChanged(text: String?) {
                capturedTexts.add(text)
            }

            override fun onClipboardImageReceived(
                pfd: ParcelFileDescriptor?,
                mimeType: String?,
                sizeBytes: Long,
                sourcePackage: String?
            ) {
                capturedImages.add(
                    CapturedImage(
                        bytes = ParcelFileDescriptor.AutoCloseInputStream(pfd!!).use { it.readBytes() },
                        mimeType = mimeType,
                        sizeBytes = sizeBytes,
                        sourcePackage = sourcePackage
                    )
                )
            }

            override fun onDiagnosticEvent(
                code: String?,
                exceptionClass: String?,
                authority: String?,
                mimeSource: String?
            ) = Unit
            override fun onTraceEvent(line: String?) = Unit
            override fun onImageClipPending(uriString: String?, mimeType: String?) = Unit
        }

        // Event path
        val userServiceEvent = ClipboardMonitorUserService(application)
        attachCallbackForTesting(userServiceEvent, cb)
        userServiceEvent.dispatchClipData(multiItemClip, sourcePackageOverride = "com.android.chrome")

        assertEquals(0, capturedTexts.size)
        assertEquals(1, capturedImages.size)
        assertEquals("image/png", capturedImages[0].mimeType)
        assertEquals("com.android.chrome", capturedImages[0].sourcePackage)
        assertArrayEquals(webImageBytes, capturedImages[0].bytes)

        // Compensatory read path
        val userServiceComp = ClipboardMonitorUserService(application).apply {
            primaryClipOverrideForTesting = { multiItemClip to "com.android.chrome" }
        }
        userServiceComp.startMonitoring(cb)
        assertEquals(2, capturedImages.size)
        assertArrayEquals(webImageBytes, capturedImages[1].bytes)
        assertEquals(2, provider.openFileCallCount)
        assertTrue(provider.openedPfds.all { it.closed })
    }

    @Test
    fun openSecurityException_retriesOnceWithSameResolver_logsOpenSecurityWithoutContent_andListenerSurvives() {
        val authority = "com.example.test.clipmedia.security"
        val provider = Robolectric.buildContentProvider(ReliableTestContentProvider::class.java)
            .create(authority)
            .get()

        val secretFileName = "secret_user_passport_scan.png"
        val deniedUri = Uri.parse("content://$authority/private/$secretFileName")
        provider.entries[deniedUri.toString()] = ProviderEntry(
            file = File(tempSourceDir, secretFileName).apply { writeBytes(Random(1401).nextBytes(1024)) },
            mimeType = "image/png",
            reportedSize = 1024L,
            scriptedOpenFailures = ArrayDeque(
                listOf(
                    SecurityException("grant missing attempt 1"),
                    SecurityException("grant missing attempt 2")
                )
            )
        )

        val okBytes = Random(1402).nextBytes(2048)
        val okUri = Uri.parse("content://$authority/public/next_ok")
        provider.entries[okUri.toString()] = ProviderEntry(
            file = File(tempSourceDir, "next_ok.png").apply { writeBytes(okBytes) },
            mimeType = "image/png",
            reportedSize = okBytes.size.toLong()
        )

        val resolverIdentityCalls = mutableListOf<String>()
        val recordedDelays = mutableListOf<Long>()
        val capturedImages = mutableListOf<CapturedImage>()

        val userService = ClipboardMonitorUserService(application).apply {
            retryDelaysMsForTesting = listOf(250L) // exactly 1 retry
            sleepForTesting = { delayMs -> recordedDelays.add(delayMs) }
            resolverFactoryForTesting = { ctx, callingPkg ->
                resolverIdentityCalls.add(callingPkg)
                ctx?.contentResolver
            }
        }
        userService.startMonitoring(
            object : IClipboardMonitorCallback.Stub() {
                override fun onClipboardTextChanged(text: String?) = Unit
                override fun onClipboardImageReceived(
                    pfd: ParcelFileDescriptor?,
                    mimeType: String?,
                    sizeBytes: Long,
                    sourcePackage: String?
                ) {
                    capturedImages.add(
                        CapturedImage(
                            bytes = ParcelFileDescriptor.AutoCloseInputStream(pfd!!).use { it.readBytes() },
                            mimeType = mimeType,
                            sizeBytes = sizeBytes,
                            sourcePackage = sourcePackage
                        )
                    )
                }

                override fun onDiagnosticEvent(
                    code: String?,
                    exceptionClass: String?,
                    authority: String?,
                    mimeSource: String?
                ) {
                    SyncLogger.log(
                        "CLIPBOARD_MONITOR",
                        "code=$code, exc=$exceptionClass, authority=$authority, mimeSource=$mimeSource"
                    )
                }

                override fun onTraceEvent(line: String?) = Unit
                override fun onImageClipPending(uriString: String?, mimeType: String?) = Unit
            }
        )

        // First clip hits SecurityException on initial attempt + 1 retry -> final rejection
        userService.dispatchClipData(
            ClipData(ClipDescription("denied", arrayOf("image/png")), ClipData.Item(deniedUri))
        )

        assertEquals(2, provider.openFileCallCount)
        assertEquals(1, userService.retryAttemptCount)
        assertEquals(listOf(250L), recordedDelays)
        assertEquals(1, userService.rejectedImageCount)
        assertEquals(0, capturedImages.size)
        assertTrue(userService.isListenerActiveForTesting)
        assertEquals(listOf("com.android.shell"), resolverIdentityCalls)

        val logs = SyncLogger.getAllLogsText()
        assertTrue(logs.contains("[CLIPBOARD_MONITOR]"))
        assertTrue(logs.contains("code=open_security"))
        assertTrue(logs.contains("exc=SecurityException"))
        assertTrue(logs.contains("authority=$authority"))
        assertTrue(logs.contains("mimeSource=description"))
        assertFalse(logs.contains(secretFileName))
        assertFalse(logs.contains("/private/"))

        // Listener remains alive and delivers subsequent valid image
        userService.dispatchClipData(
            ClipData(ClipDescription("ok", arrayOf("image/png")), ClipData.Item(okUri))
        )
        assertEquals(1, capturedImages.size)
        assertArrayEquals(okBytes, capturedImages.single().bytes)
        assertTrue(provider.openedPfds.all { it.closed })
    }

    @Test
    fun rejectionLogs_noImageItemAndMimeUnresolved_emitStructuredCodesWithoutLeakingPaths() {
        val authority = "com.example.test.clipmedia.logcodes"
        val provider = Robolectric.buildContentProvider(ReliableTestContentProvider::class.java)
            .create(authority)
            .get()

        val secretDocName = "private_contract_2026.pdf"
        val pdfUri = Uri.parse("content://$authority/docs/$secretDocName")
        provider.entries[pdfUri.toString()] = ProviderEntry(
            file = File(tempSourceDir, secretDocName).apply { writeBytes("%PDF-1.7".toByteArray()) },
            mimeType = "application/pdf",
            reportedSize = 8L
        )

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
                ) = Unit

                override fun onDiagnosticEvent(
                    code: String?,
                    exceptionClass: String?,
                    authority: String?,
                    mimeSource: String?
                ) {
                    SyncLogger.log(
                        "CLIPBOARD_MONITOR",
                        "code=$code, exc=$exceptionClass, authority=$authority, mimeSource=$mimeSource"
                    )
                }

                override fun onTraceEvent(line: String?) = Unit
                override fun onImageClipPending(uriString: String?, mimeType: String?) = Unit
            }
        )

        // Image description with null URI -> no_image_item
        userService.dispatchClipData(
            ClipData(ClipDescription("empty-img", arrayOf("image/png")), ClipData.Item(null as String?))
        )
        // Non-image URI without text -> mime_unresolved
        userService.dispatchClipData(
            ClipData(ClipDescription("pdf", arrayOf("application/pdf")), ClipData.Item(pdfUri))
        )

        assertEquals(2, userService.rejectedImageCount)
        val logs = SyncLogger.getAllLogsText()
        assertTrue(logs.contains("code=no_image_item"))
        assertTrue(logs.contains("code=mime_unresolved"))
        assertTrue(logs.contains("authority=$authority"))
        assertFalse(logs.contains(secretDocName))
        assertFalse(logs.contains("/docs/"))
    }

    @Test
    fun securityExceptionWithDataColumn_fallsBackToReadOnlyFileIo_andSendsPfd() {
        ClipboardMonitorTrace.clear()
        val authority = "com.example.test.clipmedia.e1fileio"
        val provider = Robolectric.buildContentProvider(ReliableTestContentProvider::class.java)
            .create(authority)
            .get()

        val secretFileName = "secret_gallery_file_io.jpg"
        val realFile = File(tempSourceDir, secretFileName)
        val payload = Random(3101).nextBytes(4096)
        realFile.writeBytes(payload)

        val uri = Uri.parse("content://$authority/media/$secretFileName")
        provider.entries[uri.toString()] = ProviderEntry(
            file = realFile,
            mimeType = "image/jpeg",
            reportedSize = payload.size.toLong(),
            scriptedOpenFailures = ArrayDeque(
                listOf(
                    SecurityException("shell denied 1"),
                    SecurityException("shell denied 2")
                )
            ),
            dataPath = realFile.absolutePath
        )

        val capturedImages = mutableListOf<CapturedImage>()
        val pendingCalls = mutableListOf<Pair<String?, String?>>()
        val traceLines = mutableListOf<String>()

        val userService = ClipboardMonitorUserService(application).apply {
            retryDelaysMsForTesting = listOf(0L)
            sleepForTesting = {}
            allowedFileIoRootsForTesting = listOf(tempSourceDir)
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
                    capturedImages.add(
                        CapturedImage(
                            bytes = ParcelFileDescriptor.AutoCloseInputStream(pfd!!).use { it.readBytes() },
                            mimeType = mimeType,
                            sizeBytes = sizeBytes,
                            sourcePackage = sourcePackage
                        )
                    )
                }

                override fun onDiagnosticEvent(
                    code: String?,
                    exceptionClass: String?,
                    authority: String?,
                    mimeSource: String?
                ) = Unit

                override fun onTraceEvent(line: String?) {
                    if (line != null) traceLines.add(line)
                }

                override fun onImageClipPending(uriString: String?, mimeType: String?) {
                    pendingCalls.add(uriString to mimeType)
                }
            }
        )

        userService.dispatchClipData(
            ClipData(ClipDescription("gallery", arrayOf("image/jpeg")), ClipData.Item(uri))
        )

        assertEquals(2, provider.openFileCallCount)
        assertEquals(1, capturedImages.size)
        assertArrayEquals(payload, capturedImages.single().bytes)
        assertEquals("image/jpeg", capturedImages.single().mimeType)
        assertTrue(pendingCalls.isEmpty())
        assertEquals(0, userService.rejectedImageCount)

        val joinedTrace = traceLines.joinToString("\n")
        assertTrue("Expected us.open fileio ok in trace:\n$joinedTrace", joinedTrace.contains("us.open fileio ok auth=$authority"))
        assertFalse(joinedTrace.contains(secretFileName))
        assertFalse(joinedTrace.contains(tempSourceDir.absolutePath))
    }

    @Test
    fun securityExceptionWithoutDataColumn_emitsOnImageClipPending_withoutPfd_andKeepsListenerAlive() {
        ClipboardMonitorTrace.clear()
        val authority = "com.example.test.clipmedia.e1pending"
        val provider = Robolectric.buildContentProvider(ReliableTestContentProvider::class.java)
            .create(authority)
            .get()

        val secretFileName = "secret_chrome_blob.png"
        val deniedUri = Uri.parse("content://$authority/private/$secretFileName")
        provider.entries[deniedUri.toString()] = ProviderEntry(
            file = File(tempSourceDir, secretFileName).apply { writeBytes(Random(3201).nextBytes(1024)) },
            mimeType = "image/png",
            reportedSize = 1024L,
            scriptedOpenFailures = ArrayDeque(
                listOf(
                    SecurityException("fileprovider denied 1"),
                    SecurityException("fileprovider denied 2")
                )
            ),
            dataPath = null
        )

        val okBytes = Random(3202).nextBytes(2048)
        val okUri = Uri.parse("content://$authority/public/after_pending.png")
        provider.entries[okUri.toString()] = ProviderEntry(
            file = File(tempSourceDir, "after_pending.png").apply { writeBytes(okBytes) },
            mimeType = "image/png",
            reportedSize = okBytes.size.toLong()
        )

        val capturedImages = mutableListOf<CapturedImage>()
        val pendingCalls = mutableListOf<Pair<String?, String?>>()
        val traceLines = mutableListOf<String>()

        val userService = ClipboardMonitorUserService(application).apply {
            retryDelaysMsForTesting = listOf(0L)
            sleepForTesting = {}
        }
        userService.startMonitoring(
            object : IClipboardMonitorCallback.Stub() {
                override fun onClipboardTextChanged(text: String?) = Unit
                override fun onClipboardImageReceived(
                    pfd: ParcelFileDescriptor?,
                    mimeType: String?,
                    sizeBytes: Long,
                    sourcePackage: String?
                ) {
                    capturedImages.add(
                        CapturedImage(
                            bytes = ParcelFileDescriptor.AutoCloseInputStream(pfd!!).use { it.readBytes() },
                            mimeType = mimeType,
                            sizeBytes = sizeBytes,
                            sourcePackage = sourcePackage
                        )
                    )
                }

                override fun onDiagnosticEvent(
                    code: String?,
                    exceptionClass: String?,
                    authority: String?,
                    mimeSource: String?
                ) = Unit

                override fun onTraceEvent(line: String?) {
                    if (line != null) traceLines.add(line)
                }

                override fun onImageClipPending(uriString: String?, mimeType: String?) {
                    pendingCalls.add(uriString to mimeType)
                }
            }
        )

        userService.dispatchClipData(
            ClipData(ClipDescription("chrome", arrayOf("image/png")), ClipData.Item(deniedUri))
        )

        assertEquals(listOf(deniedUri.toString() to "image/png"), pendingCalls)
        assertEquals(0, capturedImages.size)
        assertTrue(userService.isListenerActiveForTesting)

        val joinedTrace = traceLines.joinToString("\n")
        assertTrue("Expected us.pending sent in trace:\n$joinedTrace", joinedTrace.contains("us.pending sent auth=$authority"))
        assertFalse(joinedTrace.contains(secretFileName))
        assertFalse(joinedTrace.contains("/private/"))

        // Listener remains alive and delivers subsequent valid image
        userService.dispatchClipData(
            ClipData(ClipDescription("ok", arrayOf("image/png")), ClipData.Item(okUri))
        )
        assertEquals(1, capturedImages.size)
        assertArrayEquals(okBytes, capturedImages.single().bytes)
        assertTrue(provider.openedPfds.all { it.closed })
    }

    private fun sha256Hex(bytes: ByteArray): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
    }
}
