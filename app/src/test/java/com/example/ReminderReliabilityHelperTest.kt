package com.example

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.PowerManager
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.util.ReminderReliabilityHelper
import com.example.util.TaskNotificationManager
import com.example.util.TaskReminderManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ReminderReliabilityHelperTest {

    private lateinit var application: Application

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
    }

    @After
    fun tearDown() {
        ReminderReliabilityHelper.isIgnoringBatteryOptimizationsOverride = null
        ReminderReliabilityHelper.areNotificationsEnabledOverride = null
    }

    @Test
    fun isIgnoringBatteryOptimizations_reflectsPowerManagerAndInjectableSeam() {
        val pm = application.getSystemService(Context.POWER_SERVICE) as PowerManager
        val shadowPm = Shadows.shadowOf(pm)

        shadowPm.setIgnoringBatteryOptimizations(application.packageName, false)
        assertFalse(ReminderReliabilityHelper.isIgnoringBatteryOptimizations(application))

        shadowPm.setIgnoringBatteryOptimizations(application.packageName, true)
        assertTrue(ReminderReliabilityHelper.isIgnoringBatteryOptimizations(application))

        assertFalse(ReminderReliabilityHelper.isIgnoringBatteryOptimizations(application) { false })
        assertTrue(ReminderReliabilityHelper.isIgnoringBatteryOptimizations(application) { true })
    }

    @Test
    fun buildBatterySettingsIntent_targetsIgnoreBatteryOptimizationSettings() {
        val intent = ReminderReliabilityHelper.buildBatterySettingsIntent()
        assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, intent.action)
    }

    @Test
    fun buildAppNotificationSettingsIntent_targetsAppNotificationSettingsWithPackageExtra() {
        val intent = ReminderReliabilityHelper.buildAppNotificationSettingsIntent(application)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, intent.action)
        assertEquals(application.packageName, intent.getStringExtra(Settings.EXTRA_APP_PACKAGE))
    }

    @Test
    fun manufacturerHint_returnsTargetedHintsForOemsAndGenericFallback() {
        val samsungHint = ReminderReliabilityHelper.manufacturerHint("Samsung")
        assertTrue(samsungHint.contains("سامسونگ"))
        assertTrue(samsungHint.contains("Unrestricted"))
        assertTrue(samsungHint.contains("Sleeping apps"))
        assertTrue(samsungHint.contains("Deep sleeping apps"))

        val xiaomiHint = ReminderReliabilityHelper.manufacturerHint("Xiaomi")
        assertTrue(xiaomiHint.contains("شیائومی"))
        assertTrue(xiaomiHint.contains("Autostart"))
        assertTrue(xiaomiHint.contains("No restrictions"))

        val pocoHint = ReminderReliabilityHelper.manufacturerHint("poco")
        assertTrue(pocoHint.contains("Autostart"))

        val huaweiHint = ReminderReliabilityHelper.manufacturerHint("HUAWEI")
        assertTrue(huaweiHint.contains("هواوی"))
        assertTrue(huaweiHint.contains("App launch"))

        val oppoHint = ReminderReliabilityHelper.manufacturerHint("realme")
        assertTrue(oppoHint.contains("Allow background activity"))

        val vivoHint = ReminderReliabilityHelper.manufacturerHint("vivo")
        assertTrue(vivoHint.contains("ویوو"))

        val genericHint = ReminderReliabilityHelper.manufacturerHint("PixelUnknown")
        assertTrue(genericHint.contains("Unrestricted"))

        assertTrue(ReminderReliabilityHelper.forceStopNote().contains("Force Stop"))
    }

    @Test
    fun sendTestNotification_postsOnV2ChannelWithReservedId_andLeavesTaskNotifiedUntouched() {
        val sampleTaskId = "real-task-1"
        assertNotEquals(
            TaskNotificationManager.TEST_NOTIFICATION_ID,
            TaskNotificationManager.notificationIdForTask(sampleTaskId)
        )

        val sent = TaskNotificationManager.sendTestNotification(application)
        assertTrue(sent)

        val nm = application.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = nm.getNotificationChannel(TaskNotificationManager.CHANNEL_ID)
        assertNotNull(channel)
        assertNotNull(channel.sound)

        val shadowNm = Shadows.shadowOf(nm)
        val posted = shadowNm.getNotification(TaskNotificationManager.TEST_NOTIFICATION_ID)
        assertNotNull(posted)
        assertEquals("اعلان آزمایشی Cartino", posted.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(
            "اگر این اعلان را با صدا می‌بینید، یادآورها درست کار می‌کنند",
            posted.extras.getString(Notification.EXTRA_TEXT)
        )
        assertTrue((posted.flags and Notification.FLAG_AUTO_CANCEL) != 0)
        assertNotNull(posted.contentIntent)
        val savedIntent = Shadows.shadowOf(posted.contentIntent).savedIntent
        assertTrue(
            savedIntent.getBooleanExtra(TaskNotificationManager.EXTRA_FROM_TASK_NOTIFICATION, false)
        )

        val prefs = application.getSharedPreferences(TaskReminderManager.PREFS_NAME, Context.MODE_PRIVATE)
        assertFalse(TaskReminderManager.isTaskNotified(application, sampleTaskId))
        assertTrue(
            prefs.all.keys.none { it.startsWith(TaskReminderManager.KEY_TASK_NOTIFIED_PREFIX) }
        )
    }

    @Test
    fun sendTestNotification_returnsFalseWhenNotificationsDisabled() {
        Shadows.shadowOf(application).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = application.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNm = Shadows.shadowOf(nm)
        nm.cancelAll()

        val sent = TaskNotificationManager.sendTestNotification(application)
        assertFalse(sent)
        assertTrue(shadowNm.allNotifications.isEmpty())
    }
}
