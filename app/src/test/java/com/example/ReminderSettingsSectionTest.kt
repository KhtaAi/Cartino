package com.example

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.ui.CartinoViewModel
import com.example.ui.screens.SecuritySettingsScreen
import com.example.ui.theme.CartinoTheme
import com.example.util.ReminderReliabilityHelper
import com.example.util.TaskNotificationManager
import com.example.util.TaskReminderManager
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ReminderSettingsSectionTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var application: Application
    private lateinit var viewModel: CartinoViewModel

    @Before
    fun setup() {
        application = ApplicationProvider.getApplicationContext()
        application.getSharedPreferences(TaskReminderManager.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()

        ReminderReliabilityHelper.isIgnoringBatteryOptimizationsOverride = null
        ReminderReliabilityHelper.areNotificationsEnabledOverride = null

        Shadows.shadowOf(application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = application.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        Shadows.shadowOf(nm).setNotificationsEnabled(true)
        nm.cancelAll()

        viewModel = CartinoViewModel(application)
    }

    @After
    fun tearDown() {
        ReminderReliabilityHelper.isIgnoringBatteryOptimizationsOverride = null
        ReminderReliabilityHelper.areNotificationsEnabledOverride = null
    }

    private fun setSettingsContent() {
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
    fun remindersSection_isExpandedByDefaultAndRendersAllRowsAndTags() {
        setSettingsContent()

        composeTestRule.onNodeWithTag("settings_reminders_section").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_task_reminders_row").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_task_reminders_switch").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_battery_optimization_row").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_battery_settings_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_battery_help_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_notification_permission_row").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_notification_settings_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_send_test_notification").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun movedTaskRemindersSwitch_togglesPrefAndState() {
        setSettingsContent()

        composeTestRule.onNodeWithTag("settings_task_reminders_switch")
            .performScrollTo()
            .assertIsOn()
            .performClick()
        composeTestRule.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        composeTestRule.onNodeWithTag("settings_task_reminders_switch").assertIsOff()
        assertFalse(TaskReminderManager.isRemindersEnabled(application))

        composeTestRule.onNodeWithTag("settings_task_reminders_switch").performClick()
        composeTestRule.waitForIdle()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        composeTestRule.onNodeWithTag("settings_task_reminders_switch").assertIsOn()
        assertTrue(TaskReminderManager.isRemindersEnabled(application))
    }

    @Test
    fun batteryOptimizationRow_reflectsIgnoredAndRestrictedStates() {
        var ignoringState by mutableStateOf(false)
        ReminderReliabilityHelper.isIgnoringBatteryOptimizationsOverride = { ignoringState }

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    // Use key on ignoringState? No, test checks fresh composition for each state
                    if (!ignoringState) {
                        SecuritySettingsScreen(viewModel = viewModel)
                    } else {
                        SecuritySettingsScreen(viewModel = viewModel)
                    }
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_battery_optimization_row").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("برای دریافت به‌موقع، بهینه‌سازی باتری را غیرفعال کنید")
            .performScrollTo()
            .assertIsDisplayed()

        // Switch state and force fresh composition
        ReminderReliabilityHelper.isIgnoringBatteryOptimizationsOverride = { true }
        ignoringState = true
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("بهینه‌سازی باتری غیرفعال است")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun settingsButtons_launchBatteryAndNotificationSettingsIntents() {
        setSettingsContent()
        val shadowActivity = Shadows.shadowOf(composeTestRule.activity)

        composeTestRule.onNodeWithTag("settings_battery_settings_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        val batteryIntent = shadowActivity.nextStartedActivity
        assertNotNull(batteryIntent)
        assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, batteryIntent.action)

        composeTestRule.onNodeWithTag("settings_notification_settings_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        val notifIntent = shadowActivity.nextStartedActivity
        assertNotNull(notifIntent)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, notifIntent.action)
        assertEquals(application.packageName, notifIntent.getStringExtra(Settings.EXTRA_APP_PACKAGE))
    }

    @Test
    fun testNotificationButton_postsNotificationWhenEnabled_andOpensSettingsWithToastWhenDisabled() {
        ReminderReliabilityHelper.areNotificationsEnabledOverride = { true }
        setSettingsContent()

        composeTestRule.onNodeWithTag("settings_send_test_notification").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        val nm = application.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNm = Shadows.shadowOf(nm)
        val posted = shadowNm.getNotification(TaskNotificationManager.TEST_NOTIFICATION_ID)
        assertNotNull(posted)
        assertEquals("اعلان آزمایشی Cartino", posted.extras.getString(Notification.EXTRA_TITLE))

        // Now simulate notifications disabled
        nm.cancelAll()
        ReminderReliabilityHelper.areNotificationsEnabledOverride = { false }
        composeTestRule.onNodeWithTag("settings_send_test_notification").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        assertNull(shadowNm.getNotification(TaskNotificationManager.TEST_NOTIFICATION_ID))
        assertTrue(ShadowToast.getTextOfLatestToast().orEmpty().contains("مجوز اعلان"))
        val redirectIntent = Shadows.shadowOf(composeTestRule.activity).nextStartedActivity
        assertNotNull(redirectIntent)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, redirectIntent.action)
    }

    @Test
    fun batteryHelpDialog_showsOemHintAndForceStopNoteAndDismisses() {
        val originalManufacturer = Build.MANUFACTURER
        ReflectionHelpers.setStaticField(Build::class.java, "MANUFACTURER", "samsung")
        try {
            setSettingsContent()

            composeTestRule.onNodeWithTag("settings_battery_help_button").performScrollTo().performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("battery_help_dialog").assertIsDisplayed()
            composeTestRule.onNodeWithText("Unrestricted", substring = true).assertIsDisplayed()
            composeTestRule.onNodeWithText("Force Stop", substring = true).assertIsDisplayed()

            composeTestRule.onNodeWithText("بستن").performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("battery_help_dialog").assertDoesNotExist()
        } finally {
            ReflectionHelpers.setStaticField(Build::class.java, "MANUFACTURER", originalManufacturer)
        }
    }
}
