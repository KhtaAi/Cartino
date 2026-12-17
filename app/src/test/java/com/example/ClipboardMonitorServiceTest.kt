package com.example

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.example.shizuku.IClipboardMonitorCallback
import com.example.util.ClipboardMonitorService
import com.example.util.ClipboardVaultManager
import com.example.util.ShizukuHelper
import org.junit.After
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
import org.robolectric.shadows.ShadowLooper
import rikka.shizuku.Shizuku

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ClipboardMonitorServiceTest {

    private lateinit var application: Application
    private lateinit var notificationManager: NotificationManager
    private lateinit var clipboardManager: ClipboardManager

    private class FakeMonitorBridge : ClipboardMonitorService.MonitorBridge {
        var callback: IClipboardMonitorCallback? = null
        var bindCount: Int = 0
        var stopAndUnbindCount: Int = 0

        override fun bindAndStart(
            callback: IClipboardMonitorCallback,
            onDisconnected: () -> Unit
        ): Boolean {
            this.callback = callback
            bindCount++
            return true
        }

        override fun stopAndUnbind(remove: Boolean) {
            stopAndUnbindCount++
            callback = null
        }

        fun emit(text: String?) {
            callback?.onClipboardTextChanged(text)
        }
    }

    private lateinit var latestFakeBridge: FakeMonitorBridge

    @Before
    fun setup() {
        application = ApplicationProvider.getApplicationContext()
        application.getSharedPreferences(ClipboardVaultManager.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        notificationManager = application.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        clipboardManager = application.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        ShizukuHelper.resetBackendForTesting()
        ClipboardMonitorService.bridgeFactoryForTesting = {
            FakeMonitorBridge().also { latestFakeBridge = it }
        }
    }

    @After
    fun tearDown() {
        ClipboardMonitorService.resetBridgeFactoryForTesting()
        ShizukuHelper.resetBackendForTesting()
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
    fun startCommand_createsLowImportanceSilentChannelAndForegroundNotificationWithStopActionAndStartSticky() {
        installFakeShizukuBackend(ready = true)
        ClipboardMonitorService.setMonitorEnabled(application, true)

        val startIntent = Intent(application, ClipboardMonitorService::class.java)
        val controller = Robolectric.buildService(ClipboardMonitorService::class.java, startIntent).create()
        val service = controller.get()

        val startResult = service.onStartCommand(startIntent, 0, 1)
        assertEquals(Service.START_STICKY, startResult)

        // Verify NotificationChannel configuration
        val channel = notificationManager.getNotificationChannel(ClipboardMonitorService.CHANNEL_ID)
        assertNotNull(channel)
        assertEquals(ClipboardMonitorService.CHANNEL_NAME, channel!!.name.toString())
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
        assertEquals(null, channel.sound)
        assertFalse(channel.shouldVibrate())

        // Verify Foreground Notification details
        val shadowService = Shadows.shadowOf(service)
        assertFalse(shadowService.isStoppedBySelf)
        assertFalse(shadowService.isForegroundStopped)
        assertEquals(ClipboardMonitorService.NOTIFICATION_ID, shadowService.lastForegroundNotificationId)

        val notification = shadowService.lastForegroundNotification
        assertNotNull(notification)
        assertEquals(ClipboardMonitorService.CHANNEL_ID, notification!!.channelId)
        assertEquals(
            ClipboardMonitorService.NOTIFICATION_TITLE,
            notification.extras.getString(Notification.EXTRA_TITLE)
        )
        assertEquals(
            ClipboardMonitorService.NOTIFICATION_TEXT,
            notification.extras.getString(Notification.EXTRA_TEXT)
        )
        assertEquals(ClipboardMonitorService.NOTIFICATION_COLOR_GREEN, notification.color)
        assertTrue((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0)

        // Verify STOP action PendingIntent
        val stopAction = notification.actions?.firstOrNull {
            it.title?.toString() == ClipboardMonitorService.NOTIFICATION_ACTION_STOP_LABEL
        }
        assertNotNull(stopAction)
        val wrappedStopIntent = Shadows.shadowOf(stopAction!!.actionIntent).savedIntent
        assertEquals(ClipboardMonitorService.ACTION_STOP_MONITOR, wrappedStopIntent.action)
        assertEquals(ClipboardMonitorService::class.java.name, wrappedStopIntent.component?.className)

        controller.destroy()
    }

    @Test
    fun startCommand_registersClipboardListenerOnce_andUnregistersOnDestroy() {
        installFakeShizukuBackend(ready = true)
        ClipboardMonitorService.setMonitorEnabled(application, true)

        val startIntent = Intent(application, ClipboardMonitorService::class.java)
        val controller = Robolectric.buildService(ClipboardMonitorService::class.java, startIntent).create()
        val service = controller.get()

        service.onStartCommand(startIntent, 0, 1)
        service.onStartCommand(startIntent, 0, 2)
        assertTrue(service.isClipListenerRegistered)

        // Single clip change must increment count exactly once (not duplicated across start commands)
        assertEquals(1, latestFakeBridge.bindCount)
        latestFakeBridge.emit("sample-1")
        ShadowLooper.idleMainLooper()
        assertEquals(1, service.clipChangedEventCount)

        controller.destroy()
        assertFalse(service.isClipListenerRegistered)

        // Clip change after destroy must not reach unregistered listener
        latestFakeBridge.emit("sample-2")
        ShadowLooper.idleMainLooper()
        assertEquals(1, service.clipChangedEventCount)
    }

    @Test
    fun actionStopMonitor_stopsForegroundAndStopsService() {
        installFakeShizukuBackend(ready = true)
        ClipboardMonitorService.setMonitorEnabled(application, true)

        val startIntent = Intent(application, ClipboardMonitorService::class.java)
        val controller = Robolectric.buildService(ClipboardMonitorService::class.java, startIntent).create()
        val service = controller.get()
        service.onStartCommand(startIntent, 0, 1)

        val stopIntent = Intent(application, ClipboardMonitorService::class.java).apply {
            action = ClipboardMonitorService.ACTION_STOP_MONITOR
        }
        val result = service.onStartCommand(stopIntent, 0, 2)

        val shadowService = Shadows.shadowOf(service)
        assertEquals(Service.START_NOT_STICKY, result)
        assertTrue(shadowService.isForegroundStopped)
        assertTrue(shadowService.isStoppedBySelf)
        assertFalse(service.isClipListenerRegistered)
        assertFalse(ClipboardMonitorService.isMonitorEnabled(application))
    }

    @Test
    fun startCommand_whenGuardFailsOrShizukuDies_stopsSelfImmediately() {
        // Case 1: default pref disabled (guard prevents unexpected sticky restart)
        installFakeShizukuBackend(ready = true)
        assertFalse(ClipboardMonitorService.isMonitorEnabled(application))

        val controllerDisabled = Robolectric.buildService(ClipboardMonitorService::class.java).create()
        val serviceDisabled = controllerDisabled.get()
        val disabledResult = serviceDisabled.onStartCommand(null, 0, 1)
        assertEquals(Service.START_NOT_STICKY, disabledResult)
        assertTrue(Shadows.shadowOf(serviceDisabled).isStoppedBySelf)
        assertFalse(serviceDisabled.isClipListenerRegistered)

        // Case 2: enabled, but Shizuku unavailable
        installFakeShizukuBackend(ready = false)
        ClipboardMonitorService.setMonitorEnabled(application, true)
        val controllerNoShizuku = Robolectric.buildService(ClipboardMonitorService::class.java).create()
        val serviceNoShizuku = controllerNoShizuku.get()
        val noShizukuResult = serviceNoShizuku.onStartCommand(
            Intent(application, ClipboardMonitorService::class.java),
            0,
            1
        )
        assertEquals(Service.START_NOT_STICKY, noShizukuResult)
        assertTrue(Shadows.shadowOf(serviceNoShizuku).isStoppedBySelf)

        // Case 3: running service stops itself if Shizuku binder dies mid-run
        installFakeShizukuBackend(ready = true)
        val controllerRunning = Robolectric.buildService(ClipboardMonitorService::class.java).create()
        val serviceRunning = controllerRunning.get()
        serviceRunning.onStartCommand(Intent(application, ClipboardMonitorService::class.java), 0, 1)
        assertTrue(serviceRunning.isClipListenerRegistered)

        installFakeShizukuBackend(ready = false)
        serviceRunning.triggerBinderDeadForTesting()
        ShadowLooper.idleMainLooper()
        assertTrue(Shadows.shadowOf(serviceRunning).isForegroundStopped)
        assertTrue(Shadows.shadowOf(serviceRunning).isStoppedBySelf)
        assertFalse(serviceRunning.isClipListenerRegistered)
    }
}
