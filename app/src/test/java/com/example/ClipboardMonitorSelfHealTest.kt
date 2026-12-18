package com.example

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CartinoDatabase
import com.example.shizuku.IClipboardMonitorCallback
import com.example.ui.CartinoViewModel
import com.example.ui.MainScreen
import com.example.ui.theme.CartinoTheme
import com.example.util.ClipboardMonitorService
import com.example.util.ClipboardVaultManager
import com.example.util.SecurityManager
import com.example.util.ShizukuHelper
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBiometricManager
import rikka.shizuku.Shizuku
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ClipboardMonitorSelfHealTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var application: Application
    private var activeServiceController: ServiceController<ClipboardMonitorService>? = null

    private class FakeMonitorBridge : ClipboardMonitorService.MonitorBridge {
        override fun bindAndStart(
            callback: IClipboardMonitorCallback,
            onDisconnected: () -> Unit
        ): Boolean = true

        override fun stopAndUnbind(remove: Boolean) = Unit
    }

    @Before
    fun setup(): Unit = runBlocking {
        application = ApplicationProvider.getApplicationContext()
        application.getSharedPreferences(ClipboardVaultManager.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()

        val keyGen = KeyGenerator.getInstance("AES")
        keyGen.init(256)
        setSecurityManagerTestKey(keyGen.generateKey())

        val db = CartinoDatabase.getDatabase(application)
        db.clipboardDao().clearAllItems()
        db.clipboardDao().clearAllGroups()

        ShizukuHelper.resetBackendForTesting()
        ClipboardMonitorService.setMonitorEnabled(application, false)
        ClipboardMonitorService.bridgeFactoryForTesting = { FakeMonitorBridge() }
        resetMonitorRunningState()
        drainStartedServices()
    }

    @After
    fun tearDown(): Unit = runBlocking {
        activeServiceController?.let { controller ->
            runCatching { controller.destroy() }
        }
        activeServiceController = null
        resetMonitorRunningState()

        ClipboardVaultManager.awaitPendingJobsForTesting()
        ShadowBiometricManager.reset()
        ClipboardMonitorService.setMonitorEnabled(application, false)
        ClipboardMonitorService.resetBridgeFactoryForTesting()
        ShizukuHelper.resetBackendForTesting()
        drainStartedServices()

        val db = CartinoDatabase.getDatabase(application)
        db.clipboardDao().clearAllItems()
        db.clipboardDao().clearAllGroups()
        setSecurityManagerTestKey(null)
    }

    private fun resetMonitorRunningState() {
        if (ClipboardMonitorService.isRunning) {
            Robolectric.buildService(ClipboardMonitorService::class.java).create().destroy()
        }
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

    private fun drainStartedServices() {
        val shadowApp = Shadows.shadowOf(application)
        while (shadowApp.nextStartedService != null) {
            // drain queued service start intents
        }
    }

    @Test
    fun ensureRunningIfEnabled_whenPrefDisabled_doesNotStartService() {
        installFakeShizukuBackend(ready = true)
        ClipboardMonitorService.setMonitorEnabled(application, false)
        assertFalse(ClipboardMonitorService.isMonitorEnabled(application))
        assertFalse(ClipboardMonitorService.isRunning)

        val started = ClipboardMonitorService.ensureRunningIfEnabled(application)

        assertFalse(started)
        assertNull(Shadows.shadowOf(application).nextStartedService)
    }

    @Test
    fun ensureRunningIfEnabled_whenPrefEnabledButShizukuNotReady_doesNotCrashOrStartService() {
        installFakeShizukuBackend(ready = false)
        ClipboardMonitorService.setMonitorEnabled(application, true)
        assertTrue(ClipboardMonitorService.isMonitorEnabled(application))
        assertFalse(ShizukuHelper.isFullyReady(application))

        val started = ClipboardMonitorService.ensureRunningIfEnabled(application)

        assertFalse(started)
        assertNull(Shadows.shadowOf(application).nextStartedService)
    }

    @Test
    fun ensureRunningIfEnabled_whenEnabledReadyAndNotRunning_startsForegroundServiceWithActionStartMonitor() {
        installFakeShizukuBackend(ready = true)
        ClipboardMonitorService.setMonitorEnabled(application, true)
        assertFalse(ClipboardMonitorService.isRunning)

        val started = ClipboardMonitorService.ensureRunningIfEnabled(application)

        assertTrue(started)
        val startedIntent = Shadows.shadowOf(application).nextStartedService
        assertNotNull(startedIntent)
        assertEquals(ClipboardMonitorService::class.java.name, startedIntent!!.component?.className)
        assertEquals(ClipboardMonitorService.ACTION_START_MONITOR, startedIntent.action)
        assertNull(Shadows.shadowOf(application).nextStartedService)
    }

    @Test
    fun ensureRunningIfEnabled_whenServiceAlreadyRunning_doesNotStartSecondTime() {
        installFakeShizukuBackend(ready = true)
        ClipboardMonitorService.setMonitorEnabled(application, true)

        val controller = Robolectric.buildService(ClipboardMonitorService::class.java).create()
        activeServiceController = controller
        assertTrue(ClipboardMonitorService.isRunning)
        drainStartedServices()

        val started = ClipboardMonitorService.ensureRunningIfEnabled(application)

        assertFalse(started)
        assertNull(Shadows.shadowOf(application).nextStartedService)

        controller.destroy()
        activeServiceController = null
        assertFalse(ClipboardMonitorService.isRunning)
    }

    @Test
    fun mainScreen_unlockedAndOnResumeSelfHeals_whileLockedNeverStartsService() = runBlocking {
        installFakeShizukuBackend(ready = true)
        ClipboardMonitorService.setMonitorEnabled(application, true)
        ClipboardVaultManager.setReadSystemClipboardOnOpenEnabled(application, false)
        assertFalse(ClipboardMonitorService.isRunning)

        // Make biometric available so MainScreen remains locked on initial composition
        val biometricMgr = application.getSystemService(android.hardware.biometrics.BiometricManager::class.java)
        val shadowBio = Shadow.extract<ShadowBiometricManager>(biometricMgr)
        shadowBio.setCanAuthenticate(true)

        val hostActivity = Robolectric.buildActivity(FragmentActivity::class.java).create().start().get()
        val viewModel = CartinoViewModel(application)
        viewModel.toggleBiometricEnabled(true)

        val fakeOwner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        fakeOwner.registry.currentState = Lifecycle.State.STARTED

        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalContext provides hostActivity,
                LocalLifecycleOwner provides fakeOwner
            ) {
                CartinoTheme {
                    MainScreen(viewModel = viewModel)
                }
            }
        }
        composeTestRule.waitForIdle()

        // Locked state: must not self-heal on launch or on ON_RESUME
        composeTestRule.onNodeWithText("مخزن امن کارتینو قفل است").assertIsDisplayed()
        assertNull(Shadows.shadowOf(application).nextStartedService)

        composeTestRule.runOnUiThread {
            fakeOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeTestRule.waitForIdle()
        assertNull(Shadows.shadowOf(application).nextStartedService)

        // Pause back to STARTED before unlocking so LaunchedEffect(isUnlocked) and subsequent
        // ON_RESUME can each be verified separately in Robolectric's started-service queue.
        composeTestRule.runOnUiThread {
            fakeOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        }
        composeTestRule.waitForIdle()
        assertNull(Shadows.shadowOf(application).nextStartedService)

        // Unlock -> triggers LaunchedEffect(isUnlocked) self-heal once
        viewModel.toggleBiometricEnabled(false)
        composeTestRule.waitForIdle()

        val launchHealIntent = Shadows.shadowOf(application).nextStartedService
        assertNotNull(launchHealIntent)
        assertEquals(ClipboardMonitorService::class.java.name, launchHealIntent!!.component?.className)
        assertEquals(ClipboardMonitorService.ACTION_START_MONITOR, launchHealIntent.action)
        assertNull(Shadows.shadowOf(application).nextStartedService)

        // Subsequent ON_RESUME while unlocked -> triggers LifecycleEventObserver self-heal
        composeTestRule.runOnUiThread {
            fakeOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeTestRule.waitForIdle()
        ClipboardVaultManager.awaitPendingJobsForTesting()

        val resumeHealIntent = Shadows.shadowOf(application).nextStartedService
        assertNotNull(resumeHealIntent)
        assertEquals(ClipboardMonitorService::class.java.name, resumeHealIntent!!.component?.className)
        assertEquals(ClipboardMonitorService.ACTION_START_MONITOR, resumeHealIntent.action)
        assertNull(Shadows.shadowOf(application).nextStartedService)
    }
}
