package com.example.util

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * Helper for checking device reminder reliability conditions (battery optimization &
 * notification permission/channel availability), building zero-permission system settings
 * Intents, and providing per-OEM Persian troubleshooting hints.
 */
object ReminderReliabilityHelper {

    const val FORCE_STOP_NOTE: String =
        "توجه: اگر برنامه را از تنظیمات سیستم به‌صورت دستی توقف اجباری (Force Stop) کنید " +
            "یا سیستم آن را در خواب عمیق قرار دهد، تمام آلارم‌ها توسط اندروید متوقف می‌شوند " +
            "و تا زمانی که دوباره Cartino را باز نکنید، یادآوری ارسال نخواهد شد."

    @VisibleForTesting
    internal var isIgnoringBatteryOptimizationsOverride: ((Context) -> Boolean)? = null

    @VisibleForTesting
    internal var areNotificationsEnabledOverride: ((Context) -> Boolean)? = null

    @JvmOverloads
    fun isIgnoringBatteryOptimizations(
        context: Context,
        checker: ((Context) -> Boolean)? = isIgnoringBatteryOptimizationsOverride
    ): Boolean {
        if (checker != null) {
            return checker(context)
        }
        val appContext = context.applicationContext
        val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            runCatching {
                powerManager.isIgnoringBatteryOptimizations(appContext.packageName)
            }.getOrDefault(false)
        } else {
            true
        }
    }

    @JvmOverloads
    fun areNotificationsEnabled(
        context: Context,
        checker: ((Context) -> Boolean)? = areNotificationsEnabledOverride
    ): Boolean {
        if (checker != null) {
            return checker(context)
        }
        val appContext = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return runCatching {
            NotificationManagerCompat.from(appContext).areNotificationsEnabled()
        }.getOrDefault(false)
    }

    fun buildBatterySettingsIntent(): Intent {
        return Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    }

    fun buildAppNotificationSettingsIntent(context: Context): Intent {
        return buildAppNotificationSettingsIntent(context.applicationContext.packageName)
    }

    @SuppressLint("InlinedApi")
    fun buildAppNotificationSettingsIntent(packageName: String): Intent {
        return Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        }
    }

    fun forceStopNote(): String = FORCE_STOP_NOTE

    fun manufacturerHint(manufacturer: String = Build.MANUFACTURER.orEmpty()): String {
        return when (manufacturer.trim().lowercase()) {
            "samsung" ->
                "در گوشی‌های سامسونگ: به مسیر Apps → Cartino → Battery بروید و گزینه " +
                    "«Unrestricted» (بدون محدودیت) را انتخاب کنید. همچنین در بخش " +
                    "Background usage limits برنامه Cartino را از لیست «Sleeping apps» و " +
                    "«Deep sleeping apps» حذف کنید."

            "xiaomi", "redmi", "poco" ->
                "در گوشی‌های شیائومی / ردمی / پوکو: در اطلاعات برنامه Cartino گزینه " +
                    "«Autostart» را فعال کنید و در بخش «Battery saver» حالت " +
                    "«No restrictions» (بدون محدودیت) را انتخاب نمایید."

            "huawei", "honor" ->
                "در گوشی‌های هواوی / آنر: به Settings → Battery → App launch بروید، " +
                    "مدیریت خودکار Cartino را غیرفعال کنید و هر سه گزینه Auto-launch، " +
                    "Secondary launch و Run in background را روشن بگذارید."

            "oneplus", "oppo", "realme" ->
                "در گوشی‌های وان‌پلاس / اوپو / ریلمی: به App info → Battery usage بروید " +
                    "و گزینه‌های فعالیت در پس‌زمینه (Allow background activity) و اجرای خودکار " +
                    "(Allow auto launch) را برای Cartino فعال کنید."

            "vivo", "iqoo" ->
                "در گوشی‌های ویوو: به Settings → Battery → Background power consumption management " +
                    "بروید، برای Cartino گزینه «High background power consumption» را انتخاب کنید " +
                    "و Autostart را فعال نمایید."

            else ->
                "در تنظیمات گوشی به مسیر Apps → Cartino → Battery بروید و حالت " +
                    "«Unrestricted» (بدون محدودیت / Don't optimize) را انتخاب کنید تا سیستم " +
                    "برنامه را در حالت خواب محدود نکند."
        }
    }
}
