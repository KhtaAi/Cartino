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
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CartinoDatabase
import com.example.shizuku.ClipboardMonitorUserService
import com.example.shizuku.IClipboardMonitorCallback
import com.example.ui.CartinoViewModel
import com.example.ui.screens.SecuritySettingsScreen
import com.example.ui.theme.CartinoTheme
import com.example.util.ClipboardMediaStorage
import com.example.util.ClipboardMonitorService
import com.example.util.ClipboardMonitorTrace
import com.example.util.ClipboardMonitorTraceBuffer
import com.example.util.ClipboardVaultManager
import com.example.util.SecurityManager
import com.example.util.ShizukuHelper
import com.example.util.SyncLogger
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import rikka.shizuku.Shizuku
import java.io.File
import java.io.FileInputStream
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ClipboardMonitorTraceTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var application: Application
    private lateinit var db: CartinoDatabase
    private lateinit var systemClipboard: ClipboardManager
    private lateinit var tempDir: File
    private lateinit var testMediaKey: SecretKey

    private class FakeTraceClipProvider : ContentProvider() {
        val entries = mutableMapOf<String, Pair<File, Throwable?>>()

        override fun onCreate(): Boolean = true
        override fun getType(uri: Uri): String? = "image/png"
        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor? = null

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
            val (file, failure) = entries[uri.toString()] ?: return null
            if (failure != null) throw failure
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }

    private class ForwardingUserServiceBridge(
        private val userService: ClipboardMonitorUserService,
        private val scratchDir: File
    ) : ClipboardMonitorService.MonitorBridge {
        var callback: IClipboardMonitorCallback? = null

        override fun bindAndStart(
            callback: IClipboardMonitorCallback,
            onDisconnected: () -> Unit
        ): Boolean {
            this.callback = callback
            val simBinderCallback = object : IClipboardMonitorCallback.Stub() {
                override fun onClipboardTextChanged(text: String?) {
                    callback.onClipboardTextChanged(text)
                }

                override fun onClipboardImageReceived(
                    pfd: ParcelFileDescriptor?,
                    mimeType: String?,
                    sizeBytes: Long,
                    sourcePackage: String?
                ) {
                    val copy = pfd?.let { incoming ->
                        val tmp = File.createTempFile("trace_ipc_", ".bin", scratchDir)
                        FileInputStream(incoming.fileDescriptor).use { input ->
                            tmp.outputStream().use { out -> input.copyTo(out) }
                        }
                        ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)
                    }
                    callback.onClipboardImageReceived(copy, mimeType, sizeBytes, sourcePackage)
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
            field.set(userService, simBinderCallback)
            return true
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
        ClipboardMonitorTrace.clear()
        ShadowToast.reset()

        tempDir = File(application.cacheDir, "clip_monitor_trace_test").apply {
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
        ClipboardMonitorTrace.clear()
        SyncLogger.clear()
        ShadowToast.reset()
        db.clipboardDao().clearAllItems()
        db.clipboardDao().clearAllGroups()
        setSecurityManagerTestKey(null)
        ClipboardMediaStorage.setTestKeyProviderForTesting(null)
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
    fun ringBuffer_enforcesCapacityAndSupportsDumpAndClear() {
        val small = ClipboardMonitorTraceBuffer(maxEntries = 3)
        small.record("first", timestampMillis = 1_000L)
        small.record("second", timestampMillis = 2_000L)
        small.record("third", timestampMillis = 3_000L)
        small.record("fourth", timestampMillis = 4_000L)

        assertEquals(3, small.size())
        val lines = small.dump().split("\n")
        assertEquals(3, lines.size)
        assertFalse(lines.any { it.contains("first") })
        assertTrue(lines[0].contains("second"))
        assertTrue(lines[2].contains("fourth"))
        assertTrue(Regex("""\d{2}:\d{2}:\d{2}\.\d{3} second""").matches(lines[0]))

        small.clear()
        assertEquals(0, small.size())
        assertEquals("", small.dump())

        // Verify singleton ring-buffer cap (400 lines)
        assertEquals(400, ClipboardMonitorTrace.MAX_ENTRIES)
        for (i in 1..450) {
            ClipboardMonitorTrace.record("evt#$i")
        }
        assertEquals(400, ClipboardMonitorTrace.size())
        val singletonDump = ClipboardMonitorTrace.dump()
        assertFalse(singletonDump.contains("evt#1\n"))
        assertTrue(singletonDump.contains("evt#51"))
        assertTrue(singletonDump.contains("evt#450"))
    }

    @Test
    fun sanitize_stripsNewlinesControlCharsPathsAndCapsLength_preservingMimes() {
        val dirty = "us.clip mimes=[text/html,image/png]\r\n\t\u0007 " +
            "uri=content://com.example.provider/private/secret_card.png " +
            "file=file:///storage/emulated/0/DCIM/Screenshots/my_secret.jpg " +
            "abs=/data/user/0/com.example/files/bank.png"
        val cleaned = ClipboardMonitorTrace.sanitize(dirty)

        assertFalse(cleaned.contains("\n"))
        assertFalse(cleaned.contains("\r"))
        assertFalse(cleaned.contains("\t"))
        assertFalse(cleaned.contains("\u0007"))
        assertFalse(cleaned.contains("secret_card.png"))
        assertFalse(cleaned.contains("my_secret.jpg"))
        assertFalse(cleaned.contains("bank.png"))
        assertFalse(cleaned.contains("/private/"))
        assertFalse(cleaned.contains("/storage/emulated/0/"))
        assertTrue(cleaned.contains("text/html,image/png"))
        assertTrue(cleaned.contains("content://com.example.provider/<redacted>"))
        assertTrue(cleaned.contains("file://<redacted>"))
        assertTrue(cleaned.contains("<path>"))

        val huge = "x".repeat(ClipboardMonitorTrace.MAX_LINE_LENGTH + 120)
        assertEquals(ClipboardMonitorTrace.MAX_LINE_LENGTH, ClipboardMonitorTrace.sanitize(huge).length)
    }

    @Test
    fun onTraceEvent_fromUserService_appendsToAppTrace_withoutLeakingSentinelContent(): Unit = runBlocking {
        installFakeShizukuBackend(ready = true)
        ClipboardMonitorService.setMonitorEnabled(application, true)
        ClipboardMonitorService.setScreenshotWatchEnabled(application, false)

        val authority = "com.example.test.trace.provider"
        val provider = Robolectric.buildContentProvider(FakeTraceClipProvider::class.java)
            .create(authority)
            .get()

        val secretText = "SUPER_SECRET_PASSWORD_SENTINEL_999"
        val secretFilename = "bank_statement_secret_file.png"
        val okUri = Uri.parse("content://$authority/private/$secretFilename")
        val deniedUri = Uri.parse("content://$authority/private/denied_$secretFilename")
        val okFile = File(tempDir, secretFilename).apply { writeBytes(Random(99).nextBytes(1024)) }
        provider.entries[okUri.toString()] = okFile to null
        provider.entries[deniedUri.toString()] = okFile to SecurityException("denied")

        val userService = ClipboardMonitorUserService(application).apply {
            retryDelaysMsForTesting = listOf(0L)
            sleepForTesting = {}
        }
        val bridge = ForwardingUserServiceBridge(userService, tempDir)
        ClipboardMonitorService.bridgeFactoryForTesting = { bridge }

        val controller = Robolectric.buildService(ClipboardMonitorService::class.java).create()
        controller.get().onStartCommand(Intent(application, ClipboardMonitorService::class.java), 0, 1)

        // 1) Secret text clip
        userService.dispatchClipData(ClipData.newPlainText("secret", secretText), traceOrigin = "event")
        // 2) Multi-item web image clip (item0=html, item1=image)
        val multiClip = ClipData(
            ClipDescription("web-img", arrayOf("text/html", "image/png")),
            ClipData.Item("<b>html</b>")
        ).apply {
            addItem(ClipData.Item(okUri))
        }
        userService.dispatchClipData(multiClip, traceOrigin = "event")
        // 3) Denied image clip
        userService.dispatchClipData(
            ClipData(ClipDescription("denied", arrayOf("image/png")), ClipData.Item(deniedUri)),
            traceOrigin = "event"
        )

        ClipboardVaultManager.awaitPendingJobsForTesting()

        val dump = ClipboardMonitorTrace.dump()
        assertTrue("Expected us.clip in trace:\n$dump", dump.contains("us.clip"))
        assertTrue("Expected mimes summary in trace:\n$dump", dump.contains("mimes=[text/html,image/png]"))
        assertTrue("Expected chosen=1 in trace:\n$dump", dump.contains("chosen=1"))
        assertTrue("Expected auth=$authority in trace:\n$dump", dump.contains("auth=$authority"))
        assertTrue("Expected us.open ok in trace:\n$dump", dump.contains("us.open ok"))
        assertTrue("Expected us.open fail SecurityException in trace:\n$dump", dump.contains("exc=SecurityException"))
        assertTrue("Expected app.text in trace:\n$dump", dump.contains("app.text #1"))
        assertTrue("Expected app.img.recv in trace:\n$dump", dump.contains("app.img.recv #1"))
        assertTrue("Expected app.img.import ok in trace:\n$dump", dump.contains("app.img.import ok"))
        assertTrue("Expected app.diag in trace:\n$dump", dump.contains("app.diag code=open_security"))

        // Ensure zero sentinel/content/path leakage
        assertFalse(dump.contains(secretText))
        assertFalse(dump.contains(secretFilename))
        assertFalse(dump.contains("/private/"))
        assertFalse(dump.contains("<b>html</b>"))

        controller.destroy()
    }

    @Test
    fun settingsTraceCopyAndClearButtons_copyDumpToClipboardAndClearTrace() {
        ClipboardMonitorTrace.clear()
        ClipboardMonitorTrace.record("us.clip #1 origin=event items=1 mimes=[image/png] chosen=0 hasUri=true auth=media mimeSrc=description")
        ClipboardMonitorTrace.record("app.img.import ok #1 bytes=1024 mime=image/png sha=abcdef12")
        val expectedDump = ClipboardMonitorTrace.dump()
        val viewModel = CartinoViewModel(application)

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    SecuritySettingsScreen(viewModel = viewModel)
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_monitor_trace_copy")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeTestRule.waitForIdle()

        val clipText = systemClipboard.primaryClip?.getItemAt(0)?.text?.toString()
        assertEquals(expectedDump, clipText)
        assertNotNull(ShadowToast.getTextOfLatestToast())

        composeTestRule.onNodeWithTag("clipboard_monitor_trace_clear")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeTestRule.waitForIdle()

        assertEquals("", ClipboardMonitorTrace.dump())
        assertEquals(0, ClipboardMonitorTrace.size())
    }
}
