package com.example

import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CartinoDatabase
import com.example.data.model.ClipboardItem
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import rikka.shizuku.Shizuku
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ClipboardScreenshotWatchTest {

    private lateinit var application: Application
    private lateinit var db: CartinoDatabase
    private lateinit var systemClipboard: ClipboardManager
    private lateinit var tempDir: File
    private lateinit var testMediaKey: SecretKey

    private class TrackedPfd(delegate: ParcelFileDescriptor) : ParcelFileDescriptor(delegate) {
        @Volatile
        var closed: Boolean = false
            private set

        override fun close() {
            closed = true
            super.close()
        }
    }

    private data class MediaRow(
        val id: Long,
        val file: File,
        val mimeType: String?,
        val dateAddedSeconds: Long,
        val displayName: String,
        val relativePath: String?,
        val dataPath: String?,
        val scriptedOpenFailure: Throwable? = null
    )

    private class FakeMediaStoreProvider : ContentProvider() {
        val rows = mutableListOf<MediaRow>()
        val clipEntries = mutableMapOf<String, Pair<File, Throwable?>>()
        val openedPfds = mutableListOf<TrackedPfd>()

        override fun onCreate(): Boolean = true

        override fun getType(uri: Uri): String? {
            val id = runCatching { ContentUris.parseId(uri) }.getOrNull()
            if (id != null) {
                return rows.firstOrNull { it.id == id }?.mimeType
            }
            return "image/png"
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor {
            val cols = arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.MIME_TYPE,
                MediaStore.Images.Media.DATE_ADDED,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.RELATIVE_PATH,
                MediaStore.Images.Media.DATA
            )
            val cursor = MatrixCursor(cols)
            for (row in rows) {
                cursor.addRow(
                    arrayOf<Any?>(
                        row.id,
                        row.mimeType,
                        row.dateAddedSeconds,
                        row.displayName,
                        row.relativePath,
                        row.dataPath
                    )
                )
            }
            return cursor
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
            clipEntries[uri.toString()]?.let { (file, failure) ->
                if (failure != null) throw failure
                return TrackedPfd(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)).also {
                    openedPfds.add(it)
                }
            }
            val id = runCatching { ContentUris.parseId(uri) }.getOrNull() ?: return null
            val row = rows.firstOrNull { it.id == id } ?: return null
            if (row.scriptedOpenFailure != null) throw row.scriptedOpenFailure
            return TrackedPfd(ParcelFileDescriptor.open(row.file, ParcelFileDescriptor.MODE_READ_ONLY)).also {
                openedPfds.add(it)
            }
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    private class UserServiceBridge(
        private val userService: ClipboardMonitorUserService,
        private val tempDir: File
    ) : ClipboardMonitorService.MonitorBridge {
        var callback: IClipboardMonitorCallback? = null
        val scanCallsSinceMillis = mutableListOf<Long>()

        override fun bindAndStart(
            callback: IClipboardMonitorCallback,
            onDisconnected: () -> Unit
        ): Boolean {
            this.callback = callback
            val binderSimCallback = object : IClipboardMonitorCallback.Stub() {
                override fun onClipboardTextChanged(text: String?) {
                    callback.onClipboardTextChanged(text)
                }

                override fun onClipboardImageReceived(
                    pfd: ParcelFileDescriptor?,
                    mimeType: String?,
                    sizeBytes: Long,
                    sourcePackage: String?
                ) {
                    // Simulate Binder IPC fd duplication across UserService -> app process boundary
                    // (Robolectric's ShadowParcelFileDescriptor does not support OS-level dup reliably).
                    val independentPfd = pfd?.let { incoming ->
                        val tmp = File.createTempFile("binder_ipc_", ".bin", tempDir)
                        ParcelFileDescriptor.AutoCloseInputStream(incoming).use { input ->
                            tmp.outputStream().use { output -> input.copyTo(output) }
                        }
                        ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)
                    }
                    callback.onClipboardImageReceived(independentPfd, mimeType, sizeBytes, sourcePackage)
                }

                override fun onDiagnosticEvent(
                    code: String?,
                    exceptionClass: String?,
                    authority: String?,
                    mimeSource: String?
                ) {
                    callback.onDiagnosticEvent(code, exceptionClass, authority, mimeSource)
                }

                override fun onTraceEvent(line: String?) {
                    callback.onTraceEvent(line)
                }

                override fun onImageClipPending(uriString: String?, mimeType: String?) {
                    callback.onImageClipPending(uriString, mimeType)
                }
            }
            val field = ClipboardMonitorUserService::class.java.getDeclaredField("callback")
            field.isAccessible = true
            field.set(userService, binderSimCallback)
            return true
        }

        override fun scanScreenshots(sinceMillis: Long): Int {
            scanCallsSinceMillis.add(sinceMillis)
            return userService.scanScreenshots(sinceMillis)
        }

        override fun stopAndUnbind(remove: Boolean) {
            callback = null
            userService.stopMonitoring()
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

        tempDir = File(application.cacheDir, "clip_screenshot_watch_test").apply {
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
        ClipboardMediaStorage.setTestKeyProviderForTesting(null)
        ClipboardMediaStorage.setTestAvailableSpaceProviderForTesting(null)
        ClipboardMediaStorage.getMediaDirectory(application).deleteRecursively()
        tempDir.deleteRecursively()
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
    fun scanScreenshots_returnsOnlyNewScreenshotRows_andRejectsOldAndNonScreenshots() {
        ClipboardMonitorTrace.clear()
        val screenshotsDir = File(tempDir, "DCIM/Screenshots").apply { mkdirs() }
        val otherDir = File(tempDir, "DCIM/Camera").apply { mkdirs() }

        val pngBytes = Random(1).nextBytes(1024)
        val webpBytes = Random(2).nextBytes(1024)
        val jpgBytes = Random(3).nextBytes(1024)

        // Old screenshot -> rejected
        File(screenshotsDir, "Screenshot_old_secret.png").apply {
            writeBytes(Random(10).nextBytes(512))
            setLastModified(90_000L)
        }
        // New non-image file in Screenshots -> rejected
        File(screenshotsDir, "notes_secret.txt").apply {
            writeBytes("not an image".toByteArray())
            setLastModified(112_000L)
        }
        // Zero-byte image file -> rejected
        File(screenshotsDir, "empty.png").apply {
            writeBytes(ByteArray(0))
            setLastModified(113_000L)
        }
        // New camera photo outside Screenshots dir -> rejected
        File(otherDir, "IMG_20261222.jpg").apply {
            writeBytes(Random(11).nextBytes(512))
            setLastModified(120_000L)
        }
        // Accepted new screenshots sorted ascending by lastModified
        val pngName = "secret_cap_1.png"
        File(screenshotsDir, pngName).apply {
            writeBytes(pngBytes)
            setLastModified(110_000L)
        }
        val webpName = "secret_cap_2.webp"
        File(screenshotsDir, webpName).apply {
            writeBytes(webpBytes)
            setLastModified(115_000L)
        }
        val jpgName = "Screenshot_20261222_secret.jpg"
        File(screenshotsDir, jpgName).apply {
            writeBytes(jpgBytes)
            setLastModified(118_000L)
        }

        val captured = mutableListOf<Triple<ByteArray, Long, String?>>()
        val capturedMimes = mutableListOf<String?>()
        val traceLines = mutableListOf<String>()
        val userService = ClipboardMonitorUserService(application).apply {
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
                    captured.add(
                        Triple(
                            ParcelFileDescriptor.AutoCloseInputStream(pfd!!).use { it.readBytes() },
                            sizeBytes,
                            sourcePackage
                        )
                    )
                    capturedMimes.add(mimeType)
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
                override fun onImageClipPending(uriString: String?, mimeType: String?) = Unit
            }
        )

        val emitted = userService.scanScreenshots(sinceMillis = 100_000L)

        assertEquals(3, emitted)
        assertEquals(3, captured.size)
        assertArrayEquals(pngBytes, captured[0].first)
        assertArrayEquals(webpBytes, captured[1].first)
        assertArrayEquals(jpgBytes, captured[2].first)
        assertEquals(listOf("image/png", "image/webp", "image/jpeg"), capturedMimes)
        assertTrue(captured.all { it.second == -1L && it.third == "screenshot" })

        val joinedTrace = traceLines.joinToString("\n")
        assertTrue("Expected us.scan.dir in trace:\n$joinedTrace", joinedTrace.contains("us.scan.dir"))
        assertTrue("Expected us.scan.fileio ok in trace:\n$joinedTrace", joinedTrace.contains("us.scan.fileio ok dir=Screenshots"))
        assertFalse(joinedTrace.contains(pngName))
        assertFalse(joinedTrace.contains(webpName))
        assertFalse(joinedTrace.contains(jpgName))
        assertFalse(joinedTrace.contains(screenshotsDir.absolutePath))
    }

    @Test
    fun contentObserverOnChange_triggersScanScreenshots_recordsImage_andAdvancesSinceMillis(): Unit = runBlocking {
        ClipboardMonitorTrace.clear()
        installFakeShizukuBackend(ready = true)
        ClipboardMonitorService.setMonitorEnabled(application, true)
        ClipboardMonitorService.setScreenshotWatchEnabled(application, true)
        ClipboardMonitorService.setLastScreenshotScanMillis(application, 100_000L)

        val authority = "com.example.test.mediastore.observer"
        val collectionUri = Uri.parse("content://$authority/images/media")
        val screenshotsDir = File(tempDir, "Pictures/Screenshots").apply { mkdirs() }

        val userService = ClipboardMonitorUserService(application).apply {
            screenshotDirsForTesting = listOf(screenshotsDir)
        }
        val bridge = UserServiceBridge(userService, tempDir)
        ClipboardMonitorService.bridgeFactoryForTesting = { bridge }

        var nowMillis = 105_000L
        val controller = Robolectric.buildService(ClipboardMonitorService::class.java).create()
        val service = controller.get().apply {
            screenshotContentUriForTesting = collectionUri
            clockMillisForTesting = { nowMillis }
        }
        service.onStartCommand(Intent(application, ClipboardMonitorService::class.java), 0, 1)
        ClipboardVaultManager.awaitPendingJobsForTesting()

        assertTrue(service.isScreenshotObserverRegistered)
        assertEquals(listOf(100_000L), bridge.scanCallsSinceMillis)
        assertEquals(105_000L, ClipboardMonitorService.getLastScreenshotScanMillis(application))

        // Add a new screenshot file after start scan and fire ContentObserver.onChange
        val shotBytes = Random(2026).nextBytes(4096)
        val shotFileName = "Screenshot_new_private.png"
        File(screenshotsDir, shotFileName).apply {
            writeBytes(shotBytes)
            setLastModified(106_000L)
        }
        nowMillis = 108_000L
        service.screenshotObserverForTesting?.onChange(false, ContentUris.withAppendedId(collectionUri, 99L))
        ShadowLooper.idleMainLooper()
        ClipboardVaultManager.awaitPendingJobsForTesting()

        assertEquals(listOf(100_000L, 105_000L), bridge.scanCallsSinceMillis)
        assertEquals(108_000L, ClipboardMonitorService.getLastScreenshotScanMillis(application))
        assertEquals(
            "Expected 1 received screenshot; logs=${SyncLogger.getAllLogsText()}",
            1,
            service.imageReceivedEventCount
        )

        val recents = ClipboardVaultManager.observeRecentItems(application).first()
        assertEquals(1, recents.size)
        val stored = recents.single()
        assertTrue(stored.isImage)
        assertEquals("image/png", stored.mimeType)
        val decrypted = ClipboardMediaStorage.openDecryptedInputStream(application, stored.storageName!!).use {
            it.readBytes()
        }
        assertArrayEquals(shotBytes, decrypted)

        val traceDump = ClipboardMonitorTrace.dump()
        assertTrue("Expected us.scan.dir in trace:\n$traceDump", traceDump.contains("us.scan.dir"))
        assertFalse(traceDump.contains(shotFileName))
        assertFalse(traceDump.contains(screenshotsDir.absolutePath))

        controller.destroy()
        assertFalse(service.isScreenshotObserverRegistered)
    }

    @Test
    fun screenshotSubToggleDisabled_preventsObserverRegistrationAndScanning(): Unit = runBlocking {
        installFakeShizukuBackend(ready = true)
        ClipboardMonitorService.setMonitorEnabled(application, true)
        ClipboardMonitorService.setScreenshotWatchEnabled(application, false)

        val userService = ClipboardMonitorUserService(application)
        val bridge = UserServiceBridge(userService, tempDir)
        ClipboardMonitorService.bridgeFactoryForTesting = { bridge }

        val controller = Robolectric.buildService(ClipboardMonitorService::class.java).create()
        val service = controller.get()
        service.onStartCommand(Intent(application, ClipboardMonitorService::class.java), 0, 1)
        service.triggerScreenshotScan()
        ClipboardVaultManager.awaitPendingJobsForTesting()

        assertFalse(service.isScreenshotObserverRegistered)
        assertTrue(bridge.scanCallsSinceMillis.isEmpty())
        assertEquals(0, db.clipboardDao().countRecentItems())

        // Enabling sub-toggle while running registers observer and triggers scan
        ClipboardMonitorService.setScreenshotWatchEnabled(application, true)
        ShadowLooper.idleMainLooper()
        ClipboardVaultManager.awaitPendingJobsForTesting()
        assertTrue(service.isScreenshotObserverRegistered)
        assertEquals(1, bridge.scanCallsSinceMillis.size)

        // Disabling again unregisters observer immediately
        ClipboardMonitorService.setScreenshotWatchEnabled(application, false)
        ShadowLooper.idleMainLooper()
        assertFalse(service.isScreenshotObserverRegistered)

        controller.destroy()
    }

    @Test
    fun readOnOpenHooks_alwaysReadWhenPrefEnabledEvenIfMonitorActive_andSkipWhenPrefDisabled(): Unit = runBlocking {
        val now = 1_000_000_000L
        val authority = "com.example.test.mediastore.fallback"
        val provider = Robolectric.buildContentProvider(FakeMediaStoreProvider::class.java)
            .create(authority)
            .get()
        val imgBytes = Random(55).nextBytes(2048)
        val imgFile = File(tempDir, "fallback.png").apply { writeBytes(imgBytes) }
        val imgUri = Uri.parse("content://$authority/clip/fallback.png")
        provider.clipEntries[imgUri.toString()] = imgFile to null

        // Insert expired recent row to prove TTL sweep still runs
        val expiredId = "expired-row"
        db.clipboardDao().insertItem(
            ClipboardItem(
                id = expiredId,
                content = SecurityManager.encryptField("old-expired"),
                isRecent = true,
                contentHash = ClipboardItem.computeContentHash("old-expired"),
                createdAt = 1L,
                updatedAt = 1L
            )
        )

        // Part A: Pref ON + Monitor enabled + Shizuku ready -> D1: still reads text and image (TTL sweep also runs)
        installFakeShizukuBackend(ready = true)
        ClipboardMonitorService.setMonitorEnabled(application, true)
        ClipboardVaultManager.setReadSystemClipboardOnOpenEnabled(application, true)

        systemClipboard.setPrimaryClip(ClipData.newPlainText("txt", "read-even-when-active"))
        ClipboardVaultManager.onAppResumedUnlocked(application, nowMillis = now).join()

        systemClipboard.setPrimaryClip(ClipData(ClipDescription("img", arrayOf("image/png")), ClipData.Item(imgUri)))
        ClipboardVaultManager.onAppResumedUnlockedForImage(application, nowMillis = now + 1000L).join()

        val recentsWhenActive = ClipboardVaultManager.observeRecentItems(application).first()
        assertEquals(2, recentsWhenActive.size)
        assertTrue(recentsWhenActive.any { !it.isImage && it.content == "read-even-when-active" })
        assertTrue(recentsWhenActive.any { it.isImage })

        // Re-reading the exact same text and image should not create duplicates
        systemClipboard.setPrimaryClip(ClipData.newPlainText("txt", "read-even-when-active"))
        ClipboardVaultManager.onAppResumedUnlocked(application, nowMillis = now + 2000L).join()
        systemClipboard.setPrimaryClip(ClipData(ClipDescription("img", arrayOf("image/png")), ClipData.Item(imgUri)))
        ClipboardVaultManager.onAppResumedUnlockedForImage(application, nowMillis = now + 3000L).join()
        assertEquals(2, db.clipboardDao().countRecentItems())

        // Part B: Pref OFF -> skips reading system clipboard for both text and image
        ClipboardVaultManager.setReadSystemClipboardOnOpenEnabled(application, false)
        systemClipboard.setPrimaryClip(ClipData.newPlainText("txt", "skip-when-pref-off"))
        ClipboardVaultManager.onAppResumedUnlocked(application, nowMillis = now + 4000L).join()
        systemClipboard.setPrimaryClip(ClipData(ClipDescription("img", arrayOf("image/png")), ClipData.Item(imgUri)))
        ClipboardVaultManager.onAppResumedUnlockedForImage(application, nowMillis = now + 5000L).join()

        val recentsAfterPrefOff = ClipboardVaultManager.observeRecentItems(application).first()
        assertEquals(2, recentsAfterPrefOff.size)
        assertFalse(recentsAfterPrefOff.any { it.content == "skip-when-pref-off" })
    }

    @Test
    fun userServiceDiagnosticEvent_forwardsToAppSyncLogger_withCodesAndNoContent(): Unit = runBlocking {
        installFakeShizukuBackend(ready = true)
        ClipboardMonitorService.setMonitorEnabled(application, true)
        ClipboardMonitorService.setScreenshotWatchEnabled(application, false)

        val authority = "com.example.test.mediastore.diag"
        val provider = Robolectric.buildContentProvider(FakeMediaStoreProvider::class.java)
            .create(authority)
            .get()

        val secretFilename = "secret_bank_receipt.png"
        val deniedUri = Uri.parse("content://$authority/private/$secretFilename")
        val dummyFile = File(tempDir, secretFilename).apply { writeBytes(Random(77).nextBytes(512)) }
        provider.clipEntries[deniedUri.toString()] = dummyFile to SecurityException("denied")

        val userService = ClipboardMonitorUserService(application).apply {
            retryDelaysMsForTesting = listOf(0L)
            sleepForTesting = {}
        }
        val bridge = UserServiceBridge(userService, tempDir)
        ClipboardMonitorService.bridgeFactoryForTesting = { bridge }

        val controller = Robolectric.buildService(ClipboardMonitorService::class.java).create()
        controller.get().onStartCommand(Intent(application, ClipboardMonitorService::class.java), 0, 1)

        userService.dispatchClipData(
            ClipData(ClipDescription("denied", arrayOf("image/png")), ClipData.Item(deniedUri))
        )

        val logs = SyncLogger.getAllLogsText()
        assertTrue(logs.contains("[CLIPBOARD_MONITOR]"))
        assertTrue(logs.contains("code=open_security"))
        assertTrue(logs.contains("exc=SecurityException"))
        assertTrue(logs.contains("authority=$authority"))
        assertTrue(logs.contains("mimeSource=description"))
        assertFalse(logs.contains(secretFilename))
        assertFalse(logs.contains("/private/"))

        // Verify service-side sanitization strips unsafe authority containing path
        bridge.callback!!.onDiagnosticEvent("open_io", "IOException", "bad/authority/secret.png", "resolver")
        val updatedLogs = SyncLogger.getAllLogsText()
        assertTrue(updatedLogs.contains("code=open_io"))
        assertTrue(updatedLogs.contains("authority=none"))
        assertFalse(updatedLogs.contains("secret.png"))

        controller.destroy()
    }

    @Test
    fun pendingImageClip_importedOnForegroundResumeAndCleared_andKeptOnSecurityException(): Unit = runBlocking {
        ClipboardMonitorTrace.clear()
        installFakeShizukuBackend(ready = true)
        ClipboardMonitorService.setMonitorEnabled(application, true)
        ClipboardMonitorService.setScreenshotWatchEnabled(application, false)
        // Even if read-on-open toggle is OFF, pending clip should still be imported on resume
        ClipboardVaultManager.setReadSystemClipboardOnOpenEnabled(application, false)

        val authority = "com.example.test.pending.provider"
        val provider = Robolectric.buildContentProvider(FakeMediaStoreProvider::class.java)
            .create(authority)
            .get()

        val secretFileName = "secret_web_copy_88.png"
        val pendingUri = Uri.parse("content://$authority/private/$secretFileName")
        val imgBytes = Random(2027).nextBytes(3072)
        val imgFile = File(tempDir, secretFileName).apply { writeBytes(imgBytes) }

        val userService = ClipboardMonitorUserService(application)
        val bridge = UserServiceBridge(userService, tempDir)
        ClipboardMonitorService.bridgeFactoryForTesting = { bridge }

        val controller = Robolectric.buildService(ClipboardMonitorService::class.java).create()
        controller.get().onStartCommand(Intent(application, ClipboardMonitorService::class.java), 0, 1)

        // UserService notifies app of pending FileProvider clip
        bridge.callback!!.onImageClipPending(pendingUri.toString(), "image/png")
        val savedPending = ClipboardMonitorService.getPendingImageClip(application)
        assertEquals(pendingUri.toString(), savedPending?.uriString)
        assertEquals("image/png", savedPending?.mimeType)

        // 1) Foreground resume hits SecurityException -> pending MUST be kept
        provider.clipEntries[pendingUri.toString()] = imgFile to SecurityException("not yet granted")
        systemClipboard.setPrimaryClip(ClipData(ClipDescription("web", arrayOf("image/png")), ClipData.Item(pendingUri)))
        ClipboardVaultManager.onAppResumedUnlockedForImage(application, nowMillis = 200_000L).join()

        assertEquals(0, db.clipboardDao().countRecentItems())
        assertEquals(pendingUri.toString(), ClipboardMonitorService.getPendingImageClip(application)?.uriString)

        // 2) Next foreground resume succeeds -> imports exact bytes and clears pending
        provider.clipEntries[pendingUri.toString()] = imgFile to null
        ClipboardVaultManager.onAppResumedUnlockedForImage(application, nowMillis = 205_000L).join()

        assertEquals(null, ClipboardMonitorService.getPendingImageClip(application))
        val recents = ClipboardVaultManager.observeRecentItems(application).first()
        assertEquals(1, recents.size)
        val stored = recents.single()
        assertTrue(stored.isImage)
        assertEquals("image/png", stored.mimeType)
        val decrypted = ClipboardMediaStorage.openDecryptedInputStream(application, stored.storageName!!).use {
            it.readBytes()
        }
        assertArrayEquals(imgBytes, decrypted)
        assertTrue(provider.openedPfds.all { it.closed })

        val dump = ClipboardMonitorTrace.dump()
        assertTrue("Expected app.pending.recv in trace:\n$dump", dump.contains("app.pending.recv auth=$authority"))
        assertTrue("Expected app.foreground.import fail in trace:\n$dump", dump.contains("app.foreground.import fail"))
        assertTrue("Expected exc=SecurityException in trace:\n$dump", dump.contains("exc=SecurityException"))
        assertTrue("Expected app.foreground.import ok in trace:\n$dump", dump.contains("app.foreground.import ok"))
        assertFalse(dump.contains(secretFileName))
        assertFalse(dump.contains("/private/"))

        controller.destroy()
    }
}
