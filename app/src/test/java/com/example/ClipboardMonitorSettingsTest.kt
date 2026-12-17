package com.example

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CartinoDatabase
import com.example.ui.CartinoViewModel
import com.example.ui.screens.SecuritySettingsScreen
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import rikka.shizuku.Shizuku
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ClipboardMonitorSettingsTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var application: Application
    private lateinit var db: CartinoDatabase
    private lateinit var viewModel: CartinoViewModel

    private fun prefs() = application.getSharedPreferences(ClipboardVaultManager.PREFS_NAME, Context.MODE_PRIVATE)

    @Before
    fun setup(): Unit = runBlocking {
        application = ApplicationProvider.getApplicationContext()
        prefs().edit().clear().commit()
        ShadowToast.reset()
        ShizukuHelper.resetBackendForTesting()
        ClipboardMonitorService.resetBridgeFactoryForTesting()

        val keyGen = KeyGenerator.getInstance("AES")
        keyGen.init(256)
        setSecurityManagerTestKey(keyGen.generateKey())

        db = CartinoDatabase.getDatabase(application)
        db.clipboardDao().clearAllItems()
        db.clipboardDao().clearAllGroups()

        viewModel = CartinoViewModel(application)
    }

    @After
    fun tearDown(): Unit = runBlocking {
        ClipboardVaultManager.awaitPendingJobsForTesting()
        ClipboardMonitorService.setMonitorEnabled(application, false)
        ClipboardMonitorService.resetBridgeFactoryForTesting()
        ShizukuHelper.resetBackendForTesting()
        ShadowToast.reset()
        db.clipboardDao().clearAllItems()
        db.clipboardDao().clearAllGroups()
        setSecurityManagerTestKey(null)
    }

    private fun setSecurityManagerTestKey(key: SecretKey?) {
        val field = SecurityManager::class.java.getDeclaredField("cachedSecretKey")
        field.isAccessible = true
        field.set(SecurityManager, key)
    }

    private fun installFakeShizukuBackend(
        available: Boolean,
        granted: Boolean,
        onRequestPermission: (Int) -> Unit = {}
    ) {
        ShizukuHelper.backend = object : ShizukuHelper.ShizukuBackend {
            override fun pingBinder(): Boolean = available
            override fun isPreV11(): Boolean = false
            override fun checkSelfPermission(): Int =
                if (available && granted) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
            override fun requestPermission(requestCode: Int) {
                onRequestPermission(requestCode)
            }
            override fun addBinderDeadListener(listener: Shizuku.OnBinderDeadListener) = Unit
            override fun removeBinderDeadListener(listener: Shizuku.OnBinderDeadListener) = Unit
            override fun addBinderReceivedListener(listener: Shizuku.OnBinderReceivedListener) = Unit
            override fun removeBinderReceivedListener(listener: Shizuku.OnBinderReceivedListener) = Unit
            override fun addRequestPermissionResultListener(listener: Shizuku.OnRequestPermissionResultListener) = Unit
            override fun removeRequestPermissionResultListener(listener: Shizuku.OnRequestPermissionResultListener) = Unit
        }
    }

    private fun renderSecuritySettings() {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    SecuritySettingsScreen(viewModel = viewModel)
                }
            }
        }
        composeTestRule.waitForIdle()
    }

    @Test
    fun defaultRender_switchIsOff_statusIsDisabled_andGuideIsVisible() {
        installFakeShizukuBackend(available = false, granted = false)
        renderSecuritySettings()

        composeTestRule.onNodeWithTag("clipboard_monitor_switch").performScrollTo().assertIsOff()
        composeTestRule.onNodeWithTag("clipboard_monitor_status")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("غیرفعال")
        composeTestRule.onNodeWithTag("clipboard_monitor_guide")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("ثبت کپی‌های داخل اپ", substring = true)
            .assertTextContains("توقف", substring = true)
            .assertTextContains("TTL", substring = true)
        composeTestRule.onNodeWithTag("clipboard_monitor_request_permission")
            .performScrollTo()
            .assertIsNotEnabled()
    }

    @Test
    fun toggleOnWithoutShizuku_keepsSwitchOff_showsPersianToast_andStatusUnavailable() {
        installFakeShizukuBackend(available = false, granted = false)
        renderSecuritySettings()

        composeTestRule.onNodeWithTag("clipboard_monitor_switch").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_monitor_switch").assertIsOff()
        assertFalse(ClipboardMonitorService.isMonitorEnabled(application))
        composeTestRule.onNodeWithTag("clipboard_monitor_status")
            .performScrollTo()
            .assertTextContains("Shizuku در دسترس نیست")

        val toast = ShadowToast.getTextOfLatestToast()
        assertNotNull(toast)
        assertTrue(toast!!.contains("Shizuku"))
        assertNull(Shadows.shadowOf(application).nextStartedService)
    }

    @Test
    fun toggleOnWhenShizukuReadyAndPermitted_enablesPref_startsForegroundService_andShowsActiveStatus() {
        installFakeShizukuBackend(available = true, granted = true)
        renderSecuritySettings()

        composeTestRule.onNodeWithTag("clipboard_monitor_switch").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_monitor_switch").assertIsOn()
        assertTrue(ClipboardMonitorService.isMonitorEnabled(application))

        val startedIntent = Shadows.shadowOf(application).nextStartedService
        assertNotNull(startedIntent)
        assertEquals(ClipboardMonitorService::class.java.name, startedIntent!!.component?.className)
        assertEquals(ClipboardMonitorService.ACTION_START_MONITOR, startedIntent.action)

        composeTestRule.onNodeWithTag("clipboard_monitor_status")
            .performScrollTo()
            .assertTextContains("فعال — در حال اجرا")
    }

    @Test
    fun toggleOff_disablesPref_stopsService_andShowsDisabledStatus() {
        installFakeShizukuBackend(available = true, granted = true)
        renderSecuritySettings()

        // First enable
        composeTestRule.onNodeWithTag("clipboard_monitor_switch").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        assertTrue(ClipboardMonitorService.isMonitorEnabled(application))
        // Drain start intent
        Shadows.shadowOf(application).nextStartedService

        // Now disable
        composeTestRule.onNodeWithTag("clipboard_monitor_switch").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_monitor_switch").assertIsOff()
        assertFalse(ClipboardMonitorService.isMonitorEnabled(application))

        val stoppedIntent = Shadows.shadowOf(application).nextStoppedService
        val stopActionIntent = Shadows.shadowOf(application).nextStartedService
        val stoppedViaStopService = stoppedIntent?.component?.className == ClipboardMonitorService::class.java.name
        val stoppedViaAction = stopActionIntent?.action == ClipboardMonitorService.ACTION_STOP_MONITOR
        assertTrue(stoppedViaStopService || stoppedViaAction)

        composeTestRule.onNodeWithTag("clipboard_monitor_status")
            .performScrollTo()
            .assertTextContains("غیرفعال")
    }

    @Test
    fun openShizukuButton_launchesShizukuPackageWhenInstalled_andFallsBackToAppDetailsWhenAbsent() {
        installFakeShizukuBackend(available = false, granted = false)
        renderSecuritySettings()

        // Case 1: Shizuku not installed -> fallback to Cartino app details settings
        composeTestRule.onNodeWithTag("clipboard_monitor_open_shizuku").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        val fallbackIntent = Shadows.shadowOf(application).nextStartedActivity
        assertNotNull(fallbackIntent)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, fallbackIntent!!.action)
        assertEquals(
            Uri.fromParts("package", application.packageName, null),
            fallbackIntent.data
        )

        // Case 2: Shizuku installed with launch activity -> launches moe.shizuku.privileged.api
        val shizukuComponent = ComponentName(
            ShizukuHelper.SHIZUKU_PACKAGE_NAME,
            "${ShizukuHelper.SHIZUKU_PACKAGE_NAME}.MainActivity"
        )
        val shadowPm = Shadows.shadowOf(application.packageManager)
        shadowPm.addActivityIfNotPresent(shizukuComponent)
        shadowPm.addIntentFilterForActivity(
            shizukuComponent,
            IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
        )

        composeTestRule.onNodeWithTag("clipboard_monitor_open_shizuku").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        val launchIntent = Shadows.shadowOf(application).nextStartedActivity
        assertNotNull(launchIntent)
        val targetPackage = launchIntent!!.component?.packageName ?: launchIntent.`package`
        assertEquals(ShizukuHelper.SHIZUKU_PACKAGE_NAME, targetPackage)
    }

    @Test
    fun onResume_refreshesStatusWhenFakeShizukuBackendChangesBetweenReadyAndNotReady() {
        installFakeShizukuBackend(available = true, granted = true)
        renderSecuritySettings()

        // Enable while ready
        composeTestRule.onNodeWithTag("clipboard_monitor_switch").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_monitor_status")
            .performScrollTo()
            .assertTextContains("فعال — در حال اجرا")

        // Change backend to unavailable and trigger ON_RESUME
        installFakeShizukuBackend(available = false, granted = false)
        composeTestRule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        composeTestRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_monitor_status")
            .performScrollTo()
            .assertTextContains("Shizuku در دسترس نیست")

        // Change backend back to ready and trigger ON_RESUME
        installFakeShizukuBackend(available = true, granted = true)
        composeTestRule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        composeTestRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_monitor_status")
            .performScrollTo()
            .assertTextContains("فعال", substring = true)
    }

    @Test
    fun batteryHelpButton_opensExistingBatteryHelpDialog() {
        installFakeShizukuBackend(available = false, granted = false)
        renderSecuritySettings()

        composeTestRule.onNodeWithTag("clipboard_monitor_battery_help").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("battery_help_dialog").assertIsDisplayed()
    }

    @Test
    fun availableWithoutPermission_enablesRequestButton_requestsPermission_andShowsPermissionStatusOnToggle() {
        val requestedCodes = mutableListOf<Int>()
        installFakeShizukuBackend(
            available = true,
            granted = false,
            onRequestPermission = { requestedCodes.add(it) }
        )
        renderSecuritySettings()

        composeTestRule.onNodeWithTag("clipboard_monitor_request_permission")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        composeTestRule.waitForIdle()

        assertEquals(listOf(ShizukuHelper.DEFAULT_PERMISSION_REQUEST_CODE), requestedCodes)

        composeTestRule.onNodeWithTag("clipboard_monitor_switch").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_monitor_switch").assertIsOff()
        assertFalse(ClipboardMonitorService.isMonitorEnabled(application))
        composeTestRule.onNodeWithTag("clipboard_monitor_status")
            .performScrollTo()
            .assertTextContains("مجوز Shizuku داده نشده")
        assertEquals(2, requestedCodes.size)
    }
}
