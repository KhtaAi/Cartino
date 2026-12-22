package com.example

import android.app.Application
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CartinoDatabase
import com.example.data.model.ClipboardItem
import com.example.shizuku.ClipboardMonitorPolicy
import com.example.shizuku.ClipboardMonitorUserService
import com.example.shizuku.IClipboardMonitorCallback
import com.example.util.ClipboardMonitorService
import com.example.util.ClipboardVaultManager
import com.example.util.SecurityManager
import com.example.util.ShizukuHelper
import com.example.util.SyncLogger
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import rikka.shizuku.Shizuku
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ClipboardMonitorBridgeTest {

    private lateinit var application: Application
    private lateinit var db: CartinoDatabase
    private lateinit var systemClipboard: ClipboardManager

    private class RecordingFakeBridge : ClipboardMonitorService.MonitorBridge {
        var callback: IClipboardMonitorCallback? = null
        var disconnectHandler: (() -> Unit)? = null
        val removeFlagsOnUnbind = mutableListOf<Boolean>()

        override fun bindAndStart(
            callback: IClipboardMonitorCallback,
            onDisconnected: () -> Unit
        ): Boolean {
            this.callback = callback
            this.disconnectHandler = onDisconnected
            return true
        }

        override fun stopAndUnbind(remove: Boolean) {
            removeFlagsOnUnbind.add(remove)
            callback = null
            disconnectHandler = null
        }

        fun emit(text: String?) {
            callback?.onClipboardTextChanged(text)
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

        val keyGen = KeyGenerator.getInstance("AES")
        keyGen.init(256)
        setSecurityManagerTestKey(keyGen.generateKey())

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
    fun bridgeEmitsText_recordsEncryptedRecentItem_respectingDisabledInAppPref_withoutWritingClipboardOrLoggingContent(): Unit = runBlocking {
        installFakeShizukuBackend(ready = true)
        ClipboardMonitorService.setMonitorEnabled(application, true)
        // Must still record even when in-app copy capture pref is false (respectInAppCapturePref = false)
        ClipboardVaultManager.setInAppCopyCaptureEnabled(application, false)

        val fakeBridge = RecordingFakeBridge()
        ClipboardMonitorService.bridgeFactoryForTesting = { fakeBridge }

        val controller = Robolectric.buildService(ClipboardMonitorService::class.java).create()
        val service = controller.get()
        assertEquals(Service.START_STICKY, service.onStartCommand(Intent(application, ClipboardMonitorService::class.java), 0, 1))

        val secretText = "shizuku-copied-secret-123"
        fakeBridge.emit(secretText)
        ClipboardVaultManager.awaitPendingJobsForTesting()

        val recents = ClipboardVaultManager.observeRecentItems(application).first()
        assertEquals(1, recents.size)
        val item = recents.single()
        assertEquals(secretText, item.content)
        assertTrue(item.isRecent)
        assertEquals("", item.name)
        assertEquals(ClipboardItem.DIRECTION_AUTO, item.direction)
        assertFalse(item.isSensitive)

        val rawDbItem = db.clipboardDao().getItemById(item.id)
        assertNotNull(rawDbItem)
        assertTrue(rawDbItem!!.content.startsWith("ENC:"))
        assertTrue(rawDbItem.isRecent)

        // Must never write back into system clipboard or log clipboard text
        assertEquals("", systemClipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty())
        val logs = SyncLogger.getAllLogsText()
        assertTrue(logs.contains("CLIPBOARD_MONITOR"))
        assertFalse(logs.contains(secretText))

        controller.destroy()
    }

    @Test
    fun whenMonitorPrefTurnedOff_bridgeEmissionDoesNotRecordAndStopsService() = runBlocking {
        installFakeShizukuBackend(ready = true)
        ClipboardMonitorService.setMonitorEnabled(application, true)

        val fakeBridge = RecordingFakeBridge()
        ClipboardMonitorService.bridgeFactoryForTesting = { fakeBridge }

        val controller = Robolectric.buildService(ClipboardMonitorService::class.java).create()
        val service = controller.get()
        service.onStartCommand(Intent(application, ClipboardMonitorService::class.java), 0, 1)

        // Simulate user turning off the monitor preference before callback fires
        ClipboardMonitorService.setMonitorEnabled(application, false)
        val heldCallback = fakeBridge.callback!!
        heldCallback.onClipboardTextChanged("must-not-be-saved")
        ShadowLooper.idleMainLooper()
        ClipboardVaultManager.awaitPendingJobsForTesting()

        assertEquals(0, db.clipboardDao().countRecentItems())
        assertTrue(Shadows.shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun consecutiveIdenticalBridgeEmissions_deduplicateIntoSingleRowAndUpdateTimestamp(): Unit = runBlocking {
        installFakeShizukuBackend(ready = true)
        ClipboardMonitorService.setMonitorEnabled(application, true)

        val fakeBridge = RecordingFakeBridge()
        ClipboardMonitorService.bridgeFactoryForTesting = { fakeBridge }

        val controller = Robolectric.buildService(ClipboardMonitorService::class.java).create()
        controller.get().onStartCommand(Intent(application, ClipboardMonitorService::class.java), 0, 1)

        fakeBridge.emit("repeated-clip")
        ClipboardVaultManager.awaitPendingJobsForTesting()
        val first = ClipboardVaultManager.observeRecentItems(application).first().single()

        Thread.sleep(10)
        fakeBridge.emit("repeated-clip")
        ClipboardVaultManager.awaitPendingJobsForTesting()

        val afterSecond = ClipboardVaultManager.observeRecentItems(application).first()
        assertEquals(1, afterSecond.size)
        val updated = afterSecond.single()
        assertEquals(first.id, updated.id)
        assertEquals("repeated-clip", updated.content)
        assertTrue(updated.updatedAt > first.updatedAt)

        controller.destroy()
    }

    @Test
    fun smallRecentCapAndTtlSweep_trimsOverflowAndPurgesExpiredItems(): Unit = runBlocking {
        installFakeShizukuBackend(ready = true)
        ClipboardMonitorService.setMonitorEnabled(application, true)
        ClipboardVaultManager.setRecentMaxCount(application, 3)
        ClipboardVaultManager.setRecentTtlHours(application, 24)

        val expiredId = "expired-before-bridge"
        db.clipboardDao().insertItem(
            ClipboardItem(
                id = expiredId,
                content = SecurityManager.encryptField("very-old-clip"),
                isRecent = true,
                contentHash = ClipboardItem.computeContentHash("very-old-clip"),
                createdAt = 1L,
                updatedAt = 1L
            )
        )

        val fakeBridge = RecordingFakeBridge()
        ClipboardMonitorService.bridgeFactoryForTesting = { fakeBridge }

        val controller = Robolectric.buildService(ClipboardMonitorService::class.java).create()
        controller.get().onStartCommand(Intent(application, ClipboardMonitorService::class.java), 0, 1)

        for (index in 1..5) {
            Thread.sleep(5)
            fakeBridge.emit("clip-$index")
            ClipboardVaultManager.awaitPendingJobsForTesting()
        }

        assertNull(db.clipboardDao().getItemById(expiredId))
        val recents = ClipboardVaultManager.observeRecentItems(application).first()
        assertEquals(3, recents.size)
        assertEquals(listOf("clip-5", "clip-4", "clip-3"), recents.map { it.content })

        controller.destroy()
    }

    @Test
    fun bridgeDisconnect_attemptsSingleRebindWhenShizukuReady_thenStopsWithoutLooping() {
        installFakeShizukuBackend(ready = true)
        ClipboardMonitorService.setMonitorEnabled(application, true)

        val createdBridges = mutableListOf<RecordingFakeBridge>()
        ClipboardMonitorService.bridgeFactoryForTesting = {
            RecordingFakeBridge().also { createdBridges.add(it) }
        }

        val controller = Robolectric.buildService(ClipboardMonitorService::class.java).create()
        val service = controller.get()
        service.onStartCommand(Intent(application, ClipboardMonitorService::class.java), 0, 1)
        assertEquals(1, createdBridges.size)

        // First disconnect while Shizuku is ready -> triggers exactly one rebind
        createdBridges[0].disconnectHandler?.invoke()
        ShadowLooper.idleMainLooper()
        assertEquals(2, createdBridges.size)
        assertEquals(listOf(true), createdBridges[0].removeFlagsOnUnbind)
        assertFalse(Shadows.shadowOf(service).isStoppedBySelf)
        assertTrue(service.isClipListenerRegistered)

        // Second disconnect -> must NOT rebind again; stops foreground and self
        createdBridges[1].disconnectHandler?.invoke()
        ShadowLooper.idleMainLooper()
        assertEquals(2, createdBridges.size)
        assertEquals(listOf(true), createdBridges[1].removeFlagsOnUnbind)
        assertTrue(Shadows.shadowOf(service).isForegroundStopped)
        assertTrue(Shadows.shadowOf(service).isStoppedBySelf)
        assertFalse(service.isClipListenerRegistered)
    }

    @Test
    fun nonTextAndBlankInputs_ignoredByPolicyUserServiceAndBridge(): Unit = runBlocking {
        // Policy checks
        assertNull(ClipboardMonitorPolicy.extractPlainText(null))
        assertNull(ClipboardMonitorPolicy.extractPlainText(ClipData.newPlainText("", "")))
        assertNull(ClipboardMonitorPolicy.extractPlainText(ClipData.newPlainText("ws", "   \n\t  ")))
        assertNull(
            ClipboardMonitorPolicy.extractPlainText(
                ClipData.newRawUri("uri", Uri.parse("https://cartino.example/item"))
            )
        )
        assertFalse(ClipboardMonitorPolicy.shouldEmit("same", "same"))
        assertTrue(ClipboardMonitorPolicy.shouldEmit("next", "same"))

        // UserService dispatch checks (non-text, blank, consecutive duplicate suppression)
        val emitted = mutableListOf<String?>()
        val userService = ClipboardMonitorUserService()
        val testCallback = object : IClipboardMonitorCallback.Stub() {
            override fun onClipboardTextChanged(text: String?) {
                emitted.add(text)
            }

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
            ) = Unit
            override fun onTraceEvent(line: String?) = Unit
            override fun onImageClipPending(uriString: String?, mimeType: String?) = Unit
        }
        val callbackField = ClipboardMonitorUserService::class.java.getDeclaredField("callback")
        callbackField.isAccessible = true
        callbackField.set(userService, testCallback)

        userService.dispatchClipData(null)
        userService.dispatchClipData(ClipData.newRawUri("uri", Uri.parse("content://media/external/1")))
        userService.dispatchClipData(ClipData.newPlainText("blank", "   \n "))
        userService.dispatchClipData(ClipData.newPlainText("ok", "hello"))
        userService.dispatchClipData(ClipData.newPlainText("ok-dup", "hello"))
        userService.dispatchClipData(ClipData.newPlainText("ok2", "world"))
        assertEquals(listOf("hello", "world"), emitted)

        // Bridge callback checks for blank/null strings
        installFakeShizukuBackend(ready = true)
        ClipboardMonitorService.setMonitorEnabled(application, true)
        val fakeBridge = RecordingFakeBridge()
        ClipboardMonitorService.bridgeFactoryForTesting = { fakeBridge }

        val controller = Robolectric.buildService(ClipboardMonitorService::class.java).create()
        val service = controller.get()
        service.onStartCommand(Intent(application, ClipboardMonitorService::class.java), 0, 1)

        fakeBridge.emit(null)
        fakeBridge.emit("")
        fakeBridge.emit("   \n\t ")
        ClipboardVaultManager.awaitPendingJobsForTesting()

        assertEquals(0, service.clipChangedEventCount)
        assertEquals(0, db.clipboardDao().countRecentItems())
        controller.destroy()
    }

    @Test
    fun actionStopMonitor_callsStopMonitoringAndUnbindsWithRemoveTrueAndStopsService() {
        installFakeShizukuBackend(ready = true)
        ClipboardMonitorService.setMonitorEnabled(application, true)

        val fakeBridge = RecordingFakeBridge()
        ClipboardMonitorService.bridgeFactoryForTesting = { fakeBridge }

        val startIntent = Intent(application, ClipboardMonitorService::class.java)
        val controller = Robolectric.buildService(ClipboardMonitorService::class.java, startIntent).create()
        val service = controller.get()
        service.onStartCommand(startIntent, 0, 1)
        assertTrue(service.isClipListenerRegistered)

        val stopIntent = Intent(application, ClipboardMonitorService::class.java).apply {
            action = ClipboardMonitorService.ACTION_STOP_MONITOR
        }
        val stopResult = service.onStartCommand(stopIntent, 0, 2)

        val shadowService = Shadows.shadowOf(service)
        assertEquals(Service.START_NOT_STICKY, stopResult)
        assertEquals(listOf(true), fakeBridge.removeFlagsOnUnbind)
        assertTrue(shadowService.isForegroundStopped)
        assertTrue(shadowService.isStoppedBySelf)
        assertFalse(service.isClipListenerRegistered)
        assertFalse(ClipboardMonitorService.isMonitorEnabled(application))
    }
}
