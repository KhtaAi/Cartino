package com.example

import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.ParcelFileDescriptor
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

    @Test
    fun appSideShaAndStreamingLimit_whenSizeUnknownMinusOne_computesExpectedShaAndEnforces25MbLimit(): Unit = runBlocking {
        installFakeShizukuBackend(ready = true)
        ClipboardMonitorService.setMonitorEnabled(application, true)

        val fakeBridge = RecordingFakeBridge()
        ClipboardMonitorService.bridgeFactoryForTesting = { fakeBridge }

        val controller = Robolectric.buildService(ClipboardMonitorService::class.java).create()
        val service = controller.get()
        service.onStartCommand(Intent(application, ClipboardMonitorService::class.java), 0, 1)

        // Part A: Unknown size (-1L) delivered over screenshot IPC -> app computes exact sha256 and actual sizeBytes
        val payload = Random(555).nextBytes(16 * 1024 + 93)
        val expectedSha = sha256Hex(payload)
        val unknownFile = File(tempSourceDir, "unknown.png").apply { writeBytes(payload) }
        val unknownTrackedPfd = TrackedParcelFileDescriptor(
            ParcelFileDescriptor.open(unknownFile, ParcelFileDescriptor.MODE_READ_ONLY)
        )

        fakeBridge.callback!!.onClipboardImageReceived(
            unknownTrackedPfd,
            "image/png",
            -1L,
            ClipboardMonitorUserService.SCREENSHOT_SOURCE_PACKAGE
        )
        ClipboardVaultManager.awaitPendingJobsForTesting()

        assertEquals(1, service.imageReceivedEventCount)
        assertTrue(unknownTrackedPfd.closed)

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
            ClipboardMonitorUserService.SCREENSHOT_SOURCE_PACKAGE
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

        // Part B: UserService keeps listener alive even if an unguarded callback throws RuntimeException during scanScreenshots
        val screenshotsDir = File(tempSourceDir, "DCIM/Screenshots").apply { mkdirs() }
        File(screenshotsDir, "shot1.png").apply {
            writeBytes(Random(704).nextBytes(1024))
            setLastModified(110_000L)
        }
        val okBytes = Random(703).nextBytes(2048)
        File(screenshotsDir, "shot2.png").apply {
            writeBytes(okBytes)
            setLastModified(115_000L)
        }

        val userService = ClipboardMonitorUserService(application).apply {
            screenshotDirsForTesting = listOf(screenshotsDir)
        }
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
            }
        )

        userService.scanScreenshots(sinceMillis = 100_000L)
        assertTrue(userService.isListenerActiveForTesting)
        assertEquals(1, userService.rejectedImageCount)
        assertEquals(1, delivered.size)
        assertArrayEquals(okBytes, delivered.single())
    }

    @Test
    fun pfdClosedInAllPaths_screenshotScanOversizedAndSuccess_andAppSideRejections(): Unit = runBlocking {
        // 1) UserService scanScreenshots: oversized file rejected, valid file emitted cleanly
        val screenshotsDir = File(tempSourceDir, "DCIM/Screenshots").apply { mkdirs() }
        val smallLimitBytes = Random(801).nextBytes(2048)
        File(screenshotsDir, "stat_over.png").apply {
            writeBytes(smallLimitBytes)
            setLastModified(110_000L)
        }
        val okBytes = Random(802).nextBytes(1024)
        File(screenshotsDir, "ok.png").apply {
            writeBytes(okBytes)
            setLastModified(115_000L)
        }

        val received = mutableListOf<ByteArray>()
        val userService = ClipboardMonitorUserService(application).apply {
            maxImageBytesForTesting = 1500L
            screenshotDirsForTesting = listOf(screenshotsDir)
        }
        val field = ClipboardMonitorUserService::class.java.getDeclaredField("callback")
        field.isAccessible = true
        field.set(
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
            }
        )

        val emitted = userService.scanScreenshots(sinceMillis = 100_000L)
        assertEquals(1, emitted)
        assertEquals(1, userService.rejectedImageCount)
        assertEquals(1, received.size)
        assertArrayEquals(okBytes, received.single())

        // 2) App side: invalid MIME, sizeBytes > MAX_IMAGE_BYTES, and null PFD close PFD cleanly
        installFakeShizukuBackend(ready = true)
        ClipboardMonitorService.setMonitorEnabled(application, true)
        val fakeBridge = RecordingFakeBridge()
        ClipboardMonitorService.bridgeFactoryForTesting = { fakeBridge }
        val controller = Robolectric.buildService(ClipboardMonitorService::class.java).create()
        controller.get().onStartCommand(Intent(application, ClipboardMonitorService::class.java), 0, 1)

        val okFile = File(screenshotsDir, "ok.png")
        val pfdInvalidMime = TrackedParcelFileDescriptor(
            ParcelFileDescriptor.open(okFile, ParcelFileDescriptor.MODE_READ_ONLY)
        )
        val pfdOverLimit = TrackedParcelFileDescriptor(
            ParcelFileDescriptor.open(okFile, ParcelFileDescriptor.MODE_READ_ONLY)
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
    fun compensatoryRead_onStartMonitoringAndReconnect_ignoresImageClips_andEmitsDeduplicatedText() {
        val imageUri = Uri.parse("content://com.example.test.clipmedia.compensatory/item/initial")
        var currentClip: ClipData = ClipData(ClipDescription("img", arrayOf("image/png")), ClipData.Item(imageUri))
        val emittedImages = mutableListOf<String?>()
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
                emittedImages.add(mimeType)
            }

            override fun onDiagnosticEvent(
                code: String?,
                exceptionClass: String?,
                authority: String?,
                mimeSource: String?
            ) = Unit
            override fun onTraceEvent(line: String?) = Unit
        }

        // Initial startMonitoring with an image clip must emit neither image nor text
        userService.startMonitoring(callback1)
        assertTrue(emittedImages.isEmpty())
        assertTrue(emittedTexts.isEmpty())

        // Clipboard changes to plain text -> compensatory read on reconnect emits text once
        currentClip = ClipData.newPlainText("txt", "copied-before-reconnect")
        userService.startMonitoring(callback1)
        assertEquals(listOf("copied-before-reconnect"), emittedTexts)

        // Reconnect again with same text -> deduplicated
        userService.startMonitoring(callback1)
        assertEquals(listOf("copied-before-reconnect"), emittedTexts)
        assertTrue(emittedImages.isEmpty())
    }

    private fun sha256Hex(bytes: ByteArray): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
    }
}
