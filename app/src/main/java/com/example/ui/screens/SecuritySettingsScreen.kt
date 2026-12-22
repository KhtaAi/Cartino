package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SettingsBrightness
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Snooze
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.example.ui.CartinoViewModel
import com.example.ui.ClipboardReturnMode
import com.example.ui.components.ClipboardBackupDialogsHost
import com.example.ui.components.ClipboardBackupSectionCard
import com.example.ui.components.TaskTimePickerDialog
import com.example.ui.components.rememberClipboardBackupController
import com.example.ui.theme.VazirmatnFontFamily
import com.example.util.ClipboardMonitorService
import com.example.util.ClipboardMonitorTrace
import com.example.util.ClipboardVaultManager
import com.example.util.ReminderReliabilityHelper
import com.example.util.SecurityManager
import com.example.util.ShizukuHelper
import com.example.util.TaskNotificationManager
import com.example.util.TaskReminderManager
import com.example.util.TaskSnoozeManager
import com.example.util.TextPreprocessor
import com.example.util.findActivity
import rikka.shizuku.Shizuku
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

private const val PREF_SYNC_SECTION_EXPANDED = "settings_sync_backup_expanded"
private const val PREF_CLIPBOARD_SECTION_EXPANDED = CartinoViewModel.PREF_SETTINGS_CLIPBOARD_EXPANDED

private sealed interface UpdateCheckState {
    object Idle : UpdateCheckState
    object Checking : UpdateCheckState
    data class Available(val latestTag: String, val releaseUrl: String) : UpdateCheckState
    data class UpToDate(val installedVersion: String) : UpdateCheckState
    data class Error(val message: String) : UpdateCheckState
}

private enum class ClipboardMonitorUiStatus(val label: String) {
    DISABLED("غیرفعال"),
    ACTIVE_RUNNING("فعال — در حال اجرا"),
    ACTIVE_STOPPED("فعال — سرویس متوقف شده"),
    SHIZUKU_UNAVAILABLE("Shizuku در دسترس نیست"),
    PERMISSION_DENIED("مجوز Shizuku داده نشده")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SecuritySettingsScreen(
    viewModel: CartinoViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val isBiometricEnabled by viewModel.isBiometricEnabled.collectAsState()
    val isFlagSecureEnabled by viewModel.isFlagSecureEnabled.collectAsState()
    val isClipboardAutoClearEnabled by viewModel.clipboardAutoClearEnabled.collectAsState()
    val clipboardAutoClearSeconds by viewModel.clipboardAutoClearSeconds.collectAsState()
    val clipboardCaptureInAppCopies by viewModel.clipboardCaptureInAppCopies.collectAsState()
    val clipboardReadSystemOnOpen by viewModel.clipboardReadSystemOnOpen.collectAsState()
    val clipboardRecentMaxCount by viewModel.clipboardRecentMaxCount.collectAsState()
    val clipboardRecentImageMaxCount by viewModel.clipboardRecentImageMaxCount.collectAsState()
    val clipboardRecentTtlHours by viewModel.clipboardRecentTtlHours.collectAsState()
    val clipboardReturnMode by viewModel.clipboardReturnMode.collectAsState()
    val isTotpEnabled by viewModel.isTotpEnabled.collectAsState()
    val isTaskRemindersEnabled by viewModel.taskRemindersEnabled.collectAsState()
    val isDefaultReminderEnabled by viewModel.taskDefaultReminderEnabled.collectAsState()
    val defaultReminderMinutes by viewModel.taskDefaultReminderMinutes.collectAsState()
    val snoozeQuickOptions by viewModel.taskSnoozeQuickOptions.collectAsState()
    val appThemeMode by viewModel.appThemeMode.collectAsState()
    val appAccentPalette by viewModel.appAccentPalette.collectAsState()
    val masterPassword by viewModel.masterEncryptionPassword.collectAsState()

    val isBiometricHardwareAvailable = remember(context) { SecurityManager.isBiometricAvailable(context) }

    val versionName = remember(context) {
        try {
            val pInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            pInfo.versionName ?: "1.0.7"
        } catch (e: Exception) {
            "1.0.7"
        }
    }

    val prefs = remember(context) {
        context.getSharedPreferences("cartino_prefs", Context.MODE_PRIVATE)
    }
    var isSyncSectionExpanded by remember {
        mutableStateOf(prefs.getBoolean(PREF_SYNC_SECTION_EXPANDED, true))
    }
    val setSyncSectionExpanded: (Boolean) -> Unit = remember(prefs) {
        { expanded ->
            isSyncSectionExpanded = expanded
            prefs.edit().putBoolean(PREF_SYNC_SECTION_EXPANDED, expanded).apply()
        }
    }

    // Hoisted at Screen level so SAF launchers and dialogs survive section collapse/expand
    val syncBackupController = rememberSyncBackupController(
        viewModel = viewModel,
        onEnsureExpanded = {
            if (!isSyncSectionExpanded) {
                setSyncSectionExpanded(true)
            }
        }
    )

    val clipboardBackupController = rememberClipboardBackupController(
        viewModel = viewModel,
        onEnsureExpanded = {
            if (!isSyncSectionExpanded) {
                setSyncSectionExpanded(true)
            }
        }
    )

    var isClipboardSectionExpanded by remember {
        mutableStateOf(prefs.getBoolean(PREF_CLIPBOARD_SECTION_EXPANDED, true))
    }
    val setClipboardSectionExpanded: (Boolean) -> Unit = remember(prefs) {
        { expanded ->
            isClipboardSectionExpanded = expanded
            prefs.edit().putBoolean(PREF_CLIPBOARD_SECTION_EXPANDED, expanded).apply()
        }
    }

    var isRemindersSectionExpanded by remember { mutableStateOf(true) }
    var isGroup1Expanded by remember { mutableStateOf(false) }
    var isGroup2Expanded by remember { mutableStateOf(false) }
    var isGroup3Expanded by remember { mutableStateOf(false) }

    var showTotpSetupDialog by remember { mutableStateOf(false) }
    var showTotpDisableConfirmDialog by remember { mutableStateOf(false) }
    var showBatteryHelpDialog by remember { mutableStateOf(false) }
    var showEditSnoozeOptionsDialog by remember { mutableStateOf(false) }
    var showDefaultReminderTimePicker by remember { mutableStateOf(false) }

    var isIgnoringBattery by remember(context) {
        mutableStateOf(ReminderReliabilityHelper.isIgnoringBatteryOptimizations(context))
    }
    var areNotificationsEnabled by remember(context) {
        mutableStateOf(ReminderReliabilityHelper.areNotificationsEnabled(context))
    }

    var isClipboardMonitorEnabled by remember(context) {
        mutableStateOf(ClipboardMonitorService.isMonitorEnabled(context))
    }
    var isScreenshotWatchEnabled by remember(context) {
        mutableStateOf(ClipboardMonitorService.isScreenshotWatchEnabled(context))
    }
    var isShizukuAvailable by remember(context) {
        mutableStateOf(ShizukuHelper.isShizukuAvailable(context))
    }
    var hasShizukuPermission by remember(context) {
        mutableStateOf(ShizukuHelper.hasShizukuPermission(context))
    }
    var isMonitorServiceRunning by remember {
        mutableStateOf(ClipboardMonitorService.isRunning)
    }
    var pendingMonitorServiceStart by remember { mutableStateOf(false) }
    var pendingEnableAfterShizukuPermission by remember { mutableStateOf(false) }
    var monitorBlockedStatus by remember { mutableStateOf<ClipboardMonitorUiStatus?>(null) }

    val startContinuousMonitorService: () -> Unit = remember(context) {
        {
            monitorBlockedStatus = null
            pendingEnableAfterShizukuPermission = false
            ClipboardMonitorService.setMonitorEnabled(context, true)
            isClipboardMonitorEnabled = true
            pendingMonitorServiceStart = true
            val startIntent = Intent(context, ClipboardMonitorService::class.java).apply {
                action = ClipboardMonitorService.ACTION_START_MONITOR
            }
            ContextCompat.startForegroundService(context, startIntent)
        }
    }

    val enableContinuousClipboardMonitor: () -> Unit = remember(context) {
        {
            val availableNow = ShizukuHelper.isShizukuAvailable(context)
            val permittedNow = availableNow && ShizukuHelper.hasShizukuPermission(context)
            isShizukuAvailable = availableNow
            hasShizukuPermission = permittedNow
            isMonitorServiceRunning = ClipboardMonitorService.isRunning

            when {
                !availableNow -> {
                    ClipboardMonitorService.setMonitorEnabled(context, false)
                    isClipboardMonitorEnabled = false
                    pendingMonitorServiceStart = false
                    pendingEnableAfterShizukuPermission = false
                    monitorBlockedStatus = ClipboardMonitorUiStatus.SHIZUKU_UNAVAILABLE
                    Toast.makeText(
                        context,
                        "برنامه Shizuku نصب یا فعال نیست؛ ابتدا Shizuku را راه‌اندازی کنید.",
                        Toast.LENGTH_LONG
                    ).show()
                }
                !permittedNow -> {
                    ClipboardMonitorService.setMonitorEnabled(context, false)
                    isClipboardMonitorEnabled = false
                    pendingMonitorServiceStart = false
                    monitorBlockedStatus = ClipboardMonitorUiStatus.PERMISSION_DENIED
                    val activity = context.findHostActivity()
                    if (activity != null) {
                        pendingEnableAfterShizukuPermission = true
                        ShizukuHelper.requestShizukuPermission(
                            activity,
                            ShizukuHelper.DEFAULT_PERMISSION_REQUEST_CODE
                        )
                    }
                    Toast.makeText(
                        context,
                        "مجوز Shizuku داده نشده است؛ لطفاً دسترسی را تایید کنید.",
                        Toast.LENGTH_LONG
                    ).show()
                }
                else -> startContinuousMonitorService()
            }
        }
    }

    val disableContinuousClipboardMonitor: () -> Unit = remember(context) {
        {
            monitorBlockedStatus = null
            pendingEnableAfterShizukuPermission = false
            pendingMonitorServiceStart = false
            ClipboardMonitorService.setMonitorEnabled(context, false)
            isClipboardMonitorEnabled = false
            if (ClipboardMonitorService.isRunning) {
                val stopIntent = Intent(context, ClipboardMonitorService::class.java).apply {
                    action = ClipboardMonitorService.ACTION_STOP_MONITOR
                }
                runCatching { context.startService(stopIntent) }
            } else {
                runCatching {
                    context.stopService(Intent(context, ClipboardMonitorService::class.java))
                }
            }
            isMonitorServiceRunning = ClipboardMonitorService.isRunning
        }
    }

    DisposableEffect(context, prefs) {
        val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            when (key) {
                ClipboardMonitorService.PREF_CLIPBOARD_MONITOR_ENABLED -> {
                    val enabledNow = ClipboardMonitorService.isMonitorEnabled(context)
                    isClipboardMonitorEnabled = enabledNow
                    isMonitorServiceRunning = ClipboardMonitorService.isRunning
                    if (!enabledNow) {
                        pendingMonitorServiceStart = false
                    } else {
                        monitorBlockedStatus = null
                    }
                }
                ClipboardMonitorService.PREF_CLIPBOARD_MONITOR_SCREENSHOTS_ENABLED -> {
                    isScreenshotWatchEnabled = ClipboardMonitorService.isScreenshotWatchEnabled(context)
                }
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(prefListener)

        val permissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode != ShizukuHelper.DEFAULT_PERMISSION_REQUEST_CODE) return@OnRequestPermissionResultListener
            val availableNow = ShizukuHelper.isShizukuAvailable(context)
            val grantedNow = grantResult == PackageManager.PERMISSION_GRANTED ||
                (availableNow && ShizukuHelper.hasShizukuPermission(context))
            isShizukuAvailable = availableNow
            hasShizukuPermission = grantedNow
            isMonitorServiceRunning = ClipboardMonitorService.isRunning

            if (availableNow && grantedNow) {
                monitorBlockedStatus = null
                if (pendingEnableAfterShizukuPermission) {
                    startContinuousMonitorService()
                }
            } else {
                pendingEnableAfterShizukuPermission = false
                monitorBlockedStatus = if (!availableNow) {
                    ClipboardMonitorUiStatus.SHIZUKU_UNAVAILABLE
                } else {
                    ClipboardMonitorUiStatus.PERMISSION_DENIED
                }
            }
        }
        ShizukuHelper.addRequestPermissionResultListener(permissionListener)

        onDispose {
            prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
            ShizukuHelper.removeRequestPermissionResultListener(permissionListener)
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        isIgnoringBattery = ReminderReliabilityHelper.isIgnoringBatteryOptimizations(context)
        areNotificationsEnabled = ReminderReliabilityHelper.areNotificationsEnabled(context)
        val enabledNow = ClipboardMonitorService.isMonitorEnabled(context)
        val screenshotsEnabledNow = ClipboardMonitorService.isScreenshotWatchEnabled(context)
        val availableNow = ShizukuHelper.isShizukuAvailable(context)
        val permissionNow = availableNow && ShizukuHelper.hasShizukuPermission(context)
        val runningNow = ClipboardMonitorService.isRunning
        isClipboardMonitorEnabled = enabledNow
        isScreenshotWatchEnabled = screenshotsEnabledNow
        isShizukuAvailable = availableNow
        hasShizukuPermission = permissionNow
        isMonitorServiceRunning = runningNow
        pendingMonitorServiceStart = false
        monitorBlockedStatus = if (!enabledNow) {
            when (monitorBlockedStatus) {
                ClipboardMonitorUiStatus.SHIZUKU_UNAVAILABLE,
                ClipboardMonitorUiStatus.PERMISSION_DENIED -> when {
                    !availableNow -> ClipboardMonitorUiStatus.SHIZUKU_UNAVAILABLE
                    !permissionNow -> ClipboardMonitorUiStatus.PERMISSION_DENIED
                    else -> null
                }
                else -> null
            }
        } else {
            null
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "تنظیمات و امنیت",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(bottom = 4.dp)
        )

        // ==================== GROUP 0: همگام‌سازی و پشتیبان‌گیری ====================
        CollapsibleSectionCard(
            title = "همگام‌سازی و پشتیبان‌گیری",
            icon = Icons.Default.CloudSync,
            isExpanded = isSyncSectionExpanded,
            onToggle = { setSyncSectionExpanded(!isSyncSectionExpanded) },
            modifier = Modifier.testTag("sync_backup_section_card")
        ) {
            SyncBackupSectionContent(
                viewModel = viewModel,
                controller = syncBackupController
            )
            ClipboardBackupSectionCard(
                viewModel = viewModel,
                controller = clipboardBackupController
            )
        }

        // ==================== GROUP 0.5: یادآورها و اعلان‌ها ====================
        CollapsibleSectionCard(
            title = "یادآورها و اعلان‌ها",
            icon = Icons.Default.NotificationsActive,
            isExpanded = isRemindersSectionExpanded,
            onToggle = { isRemindersSectionExpanded = !isRemindersSectionExpanded },
            modifier = Modifier.testTag("settings_reminders_section")
        ) {
            // Item 1: Task Due Reminders Toggle (moved from security group; same tags & pref)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_task_reminders_row"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.NotificationsActive,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("یادآور وظایف", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text(
                            text = "اعلان زمان سررسید برای وظایف ساعت‌دار",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                Switch(
                    checked = isTaskRemindersEnabled,
                    onCheckedChange = { viewModel.setTaskRemindersEnabled(it) },
                    modifier = Modifier.testTag("settings_task_reminders_switch")
                )
            }

            HorizontalDivider(
                modifier = Modifier.fillMaxWidth(),
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
            )

            // Item 1.5: Default Reminder Time for Date-Only Tasks
            val formattedDefaultReminderTime = remember(defaultReminderMinutes) {
                TaskReminderManager.formatMinutesOfDay(defaultReminderMinutes)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_default_reminder_row"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Schedule,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("یادآور وظایف بدون ساعت", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text(
                            text = if (isDefaultReminderEnabled) {
                                "اعلان در ساعت پیش‌فرض \u2068$formattedDefaultReminderTime\u2069"
                            } else {
                                "برای وظایف بدون ساعت اعلان ارسال نمی‌شود"
                            },
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { showDefaultReminderTimePicker = true },
                        enabled = isDefaultReminderEnabled,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("settings_default_reminder_time_button")
                    ) {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(
                                text = formattedDefaultReminderTime,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Switch(
                        checked = isDefaultReminderEnabled,
                        onCheckedChange = { viewModel.setTaskDefaultReminderEnabled(it) },
                        modifier = Modifier.testTag("settings_default_reminder_switch")
                    )
                }
            }

            HorizontalDivider(
                modifier = Modifier.fillMaxWidth(),
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
            )

            // Item 2: Battery Optimization Status & OEM Guide
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_battery_optimization_row"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (isIgnoringBattery) Icons.Default.CheckCircle else Icons.Default.Warning,
                        contentDescription = if (isIgnoringBattery) "بهینه‌سازی باتری غیرفعال است" else "نیاز به تنظیم باتری",
                        tint = if (isIgnoringBattery) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "وضعیت بهینه‌سازی باتری",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                        Text(
                            text = if (isIgnoringBattery) {
                                "بهینه‌سازی باتری غیرفعال است"
                            } else {
                                "برای دریافت به‌موقع، بهینه‌سازی باتری را غیرفعال کنید"
                            },
                            fontSize = 11.sp,
                            color = if (isIgnoringBattery) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.error
                            }
                        )
                    }
                }

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            openSystemSettingsIntent(
                                context = context,
                                intent = ReminderReliabilityHelper.buildBatterySettingsIntent()
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("settings_battery_settings_button")
                    ) {
                        Text("تنظیمات باتری", fontSize = 12.sp)
                    }

                    OutlinedButton(
                        onClick = { showBatteryHelpDialog = true },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("settings_battery_help_button")
                    ) {
                        Text("راهنما", fontSize = 12.sp)
                    }
                }
            }

            HorizontalDivider(
                modifier = Modifier.fillMaxWidth(),
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
            )

            // Item 3: App Notification Permission / Channel Status
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_notification_permission_row"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (areNotificationsEnabled) Icons.Default.CheckCircle else Icons.Default.Warning,
                        contentDescription = if (areNotificationsEnabled) "اعلان‌ها فعال است" else "اعلان‌ها غیرفعال است",
                        tint = if (areNotificationsEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "وضعیت اعلان‌ها",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                        Text(
                            text = if (areNotificationsEnabled) {
                                "اعلان‌های برنامه فعال است"
                            } else {
                                "اعلان‌های برنامه غیرفعال است"
                            },
                            fontSize = 11.sp,
                            color = if (areNotificationsEnabled) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.error
                            }
                        )
                    }
                }

                OutlinedButton(
                    onClick = {
                        openSystemSettingsIntent(
                            context = context,
                            intent = ReminderReliabilityHelper.buildAppNotificationSettingsIntent(context)
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("settings_notification_settings_button")
                ) {
                    Text("تنظیمات اعلان‌ها", fontSize = 12.sp)
                }
            }

            HorizontalDivider(
                modifier = Modifier.fillMaxWidth(),
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
            )

            // Item 4: Send Test Notification
            Button(
                onClick = {
                    val enabledNow = ReminderReliabilityHelper.areNotificationsEnabled(context)
                    areNotificationsEnabled = enabledNow
                    if (!enabledNow) {
                        Toast.makeText(
                            context,
                            "ابتدا مجوز اعلان‌ها را در تنظیمات سیستم فعال کنید",
                            Toast.LENGTH_LONG
                        ).show()
                        openSystemSettingsIntent(
                            context = context,
                            intent = ReminderReliabilityHelper.buildAppNotificationSettingsIntent(context)
                        )
                    } else {
                        val sent = TaskNotificationManager.sendTestNotification(context)
                        Toast.makeText(
                            context,
                            if (sent) "اعلان آزمایشی ارسال شد" else "ارسال اعلان آزمایشی انجام نشد",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("settings_send_test_notification")
            ) {
                Icon(
                    imageVector = Icons.Default.NotificationsActive,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("ارسال اعلان آزمایشی", fontWeight = FontWeight.Bold)
            }

            HorizontalDivider(
                modifier = Modifier.fillMaxWidth(),
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
            )

            // Item 5: Quick Snooze Options
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_snooze_quick_options_row"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Snooze,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("گزینه‌های سریع تعویق", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text(
                            text = snoozeQuickOptions.joinToString(" • ") {
                                TaskSnoozeManager.formatSnoozeDurationLabel(it)
                            },
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                OutlinedButton(
                    onClick = { showEditSnoozeOptionsDialog = true },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("settings_snooze_quick_options_edit")
                ) {
                    Text("ویرایش", fontSize = 12.sp)
                }
            }
        }

        // ==================== GROUP 0.75: کلیپ‌بورد ====================
        CollapsibleSectionCard(
            title = "کلیپ‌بورد",
            icon = Icons.Default.ContentPaste,
            isExpanded = isClipboardSectionExpanded,
            onToggle = { setClipboardSectionExpanded(!isClipboardSectionExpanded) },
            modifier = Modifier.testTag("clipboard_settings_section"),
            headerModifier = Modifier.testTag("clipboard_settings_section_header")
        ) {
            // 1. Capture in-app copies switch
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "ثبت کپی‌های داخل اپ",
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                    Text(
                        text = "ذخیره خودکار متن‌های کپی‌شده در بخش کپی‌های اخیر",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = clipboardCaptureInAppCopies,
                    onCheckedChange = { viewModel.setClipboardCaptureInAppCopies(it) },
                    modifier = Modifier.testTag("clipboard_settings_record_switch")
                )
            }

            HorizontalDivider(
                modifier = Modifier.fillMaxWidth(),
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
            )

            // 2. Read system clipboard on open switch
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "خواندن کلیپ هنگام باز شدن اپ (پشتیبان)",
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                    Text(
                        text = "همیشه هنگام باز شدن اپ و پس از احراز هویت، آخرین متن کپی‌شده خوانده می‌شود؛ حذف تکراری جلوی ثبت مجدد را می‌گیرد.",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = clipboardReadSystemOnOpen,
                    onCheckedChange = { viewModel.setClipboardReadSystemOnOpen(it) },
                    modifier = Modifier.testTag("clipboard_settings_read_on_open_switch")
                )
            }

            HorizontalDivider(
                modifier = Modifier.fillMaxWidth(),
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
            )

            // 2.5 Continuous background clipboard monitor (Shizuku)
            val monitorUiStatus = resolveClipboardMonitorUiStatus(
                monitorEnabled = isClipboardMonitorEnabled,
                isShizukuAvailable = isShizukuAvailable,
                hasShizukuPermission = hasShizukuPermission,
                isServiceRunning = isMonitorServiceRunning,
                pendingServiceStart = pendingMonitorServiceStart,
                lastBlockedReason = monitorBlockedStatus
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("clipboard_monitor_section"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "رصد پیوسته کلیپ‌بورد (\u2068Shizuku\u2069)",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                        Text(
                            text = "ثبت خودکار کپی‌های همه برنامه‌ها در پس‌زمینه با کمک \u2068Shizuku\u2069",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Switch(
                        checked = isClipboardMonitorEnabled,
                        onCheckedChange = { enabled ->
                            if (enabled) {
                                enableContinuousClipboardMonitor()
                            } else {
                                disableContinuousClipboardMonitor()
                            }
                        },
                        modifier = Modifier.testTag("clipboard_monitor_switch")
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp)
                        .testTag("clipboard_monitor_screenshots_row"),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "ثبت خودکار اسکرین‌شات‌ها",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.sp
                        )
                        Text(
                            text = "ثبت اسکرین‌شات‌های جدید در کپی‌های اخیر (فقط هنگام فعال بودن رصد پیوسته)",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Switch(
                        checked = isScreenshotWatchEnabled,
                        onCheckedChange = { enabled ->
                            ClipboardMonitorService.setScreenshotWatchEnabled(context, enabled)
                            isScreenshotWatchEnabled = enabled
                        },
                        modifier = Modifier.testTag("clipboard_monitor_screenshots_switch")
                    )
                }

                val (statusBg, statusFg, statusIcon) = when (monitorUiStatus) {
                    ClipboardMonitorUiStatus.ACTIVE_RUNNING -> Triple(
                        MaterialTheme.colorScheme.primaryContainer,
                        MaterialTheme.colorScheme.onPrimaryContainer,
                        Icons.Default.CheckCircle
                    )
                    ClipboardMonitorUiStatus.ACTIVE_STOPPED,
                    ClipboardMonitorUiStatus.PERMISSION_DENIED -> Triple(
                        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                        MaterialTheme.colorScheme.onErrorContainer,
                        Icons.Default.Warning
                    )
                    ClipboardMonitorUiStatus.SHIZUKU_UNAVAILABLE -> Triple(
                        MaterialTheme.colorScheme.errorContainer,
                        MaterialTheme.colorScheme.onErrorContainer,
                        Icons.Default.Warning
                    )
                    ClipboardMonitorUiStatus.DISABLED -> Triple(
                        MaterialTheme.colorScheme.surface,
                        MaterialTheme.colorScheme.onSurfaceVariant,
                        Icons.Default.Info
                    )
                }

                Surface(
                    color = statusBg,
                    shape = RoundedCornerShape(10.dp),
                    border = if (monitorUiStatus == ClipboardMonitorUiStatus.DISABLED) {
                        BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                    } else {
                        null
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics(mergeDescendants = true) {}
                        .testTag("clipboard_monitor_status")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = statusIcon,
                            contentDescription = null,
                            tint = statusFg,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = monitorUiStatus.label,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = statusFg
                        )
                    }
                }

                Surface(
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.75f),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics(mergeDescendants = true) {}
                        .testTag("clipboard_monitor_guide")
                ) {
                    Text(
                        text = "• نیازمند نصب و فعال بودن برنامه \u2068Shizuku\u2069 و اعطای مجوز دسترسی به کارتینو است.\n" +
                            "• کپی‌های متنی همه برنامه‌ها را به‌صورت خودکار در پس‌زمینه در کپی‌های اخیر ثبت می‌کند.\n" +
                            "• هنگام فعالیت، یک اعلان پایدار و بی‌صدا همراه با دکمه «توقف» نمایش داده می‌شود.\n" +
                            "• مستقل از کلید «ثبت کپی‌های داخل اپ» کار می‌کند و به سقف و \u2068TTL\u2069 کپی‌های اخیر احترام می‌گذارد.\n" +
                            "• در هر زمان می‌توانید رصد را از همین کلید یا از دکمه توقف داخل اعلان متوقف کنید.",
                        fontSize = 11.sp,
                        lineHeight = 18.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(12.dp)
                    )
                }

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { openShizukuOrAppDetails(context) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("clipboard_monitor_open_shizuku")
                    ) {
                        Text("باز کردن \u2068Shizuku\u2069", fontSize = 12.sp)
                    }

                    OutlinedButton(
                        onClick = {
                            val availableNow = ShizukuHelper.isShizukuAvailable(context)
                            val permittedNow = availableNow && ShizukuHelper.hasShizukuPermission(context)
                            isShizukuAvailable = availableNow
                            hasShizukuPermission = permittedNow
                            if (availableNow && !permittedNow) {
                                val activity = context.findHostActivity()
                                if (activity != null) {
                                    ShizukuHelper.requestShizukuPermission(
                                        activity,
                                        ShizukuHelper.DEFAULT_PERMISSION_REQUEST_CODE
                                    )
                                }
                            }
                        },
                        enabled = isShizukuAvailable && !hasShizukuPermission,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("clipboard_monitor_request_permission")
                    ) {
                        Text("درخواست مجوز \u2068Shizuku\u2069", fontSize = 12.sp)
                    }

                    OutlinedButton(
                        onClick = { showBatteryHelpDialog = true },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("clipboard_monitor_battery_help")
                    ) {
                        Text("راهنمای باتری", fontSize = 12.sp)
                    }

                    OutlinedButton(
                        onClick = {
                            val report = ClipboardMonitorTrace.dump()
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            clipboard?.setPrimaryClip(ClipData.newPlainText("clipboard_monitor_trace", report))
                            Toast.makeText(
                                context,
                                if (report.isEmpty()) "گزارش تشخیصی خالی است و در کلیپ‌بورد کپی شد" else "گزارش تشخیصی ضبط تصویر کپی شد",
                                Toast.LENGTH_SHORT
                            ).show()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("clipboard_monitor_trace_copy")
                    ) {
                        Text("کپی گزارش تشخیصی ضبط تصویر", fontSize = 12.sp)
                    }

                    OutlinedButton(
                        onClick = {
                            ClipboardMonitorTrace.clear()
                            Toast.makeText(
                                context,
                                "گزارش تشخیصی پاک شد",
                                Toast.LENGTH_SHORT
                            ).show()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("clipboard_monitor_trace_clear")
                    ) {
                        Text("پاک کردن گزارش", fontSize = 12.sp)
                    }
                }
            }

            HorizontalDivider(
                modifier = Modifier.fillMaxWidth(),
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
            )

            // 3. Recent items cap numeric input for text (5..200)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "سقف کپی‌های اخیر (متن)",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )

                var capInputText by remember(clipboardRecentMaxCount) {
                    mutableStateOf(String.format(Locale.US, "%d", clipboardRecentMaxCount))
                }
                var capError by remember(clipboardRecentMaxCount) { mutableStateOf<String?>(null) }

                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    OutlinedTextField(
                        value = capInputText,
                        onValueChange = { raw ->
                            val normalized = TextPreprocessor.convertPersianArabicDigitsToEnglish(raw)
                            capInputText = normalized
                            val trimmed = normalized.trim()
                            val parsed = trimmed.toIntOrNull()
                            when {
                                trimmed.isEmpty() -> {
                                    capError = "لطفاً عددی بین \u20685\u2069 تا \u2068200\u2069 وارد کنید"
                                }
                                parsed == null -> {
                                    capError = "فقط عدد صحیح مجاز است"
                                }
                                parsed !in CartinoViewModel.CLIPBOARD_RECENT_MIN_CAP..CartinoViewModel.CLIPBOARD_RECENT_MAX_CAP -> {
                                    capError = "مقدار باید بین \u20685\u2069 تا \u2068200\u2069 باشد"
                                }
                                else -> {
                                    capError = null
                                    viewModel.setClipboardRecentMaxCount(parsed)
                                }
                            }
                        },
                        label = { Text("تعداد حداکثر (\u20685\u2069 تا \u2068200\u2069)") },
                        isError = capError != null,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("clipboard_settings_cap_input")
                    )
                }

                if (capError != null) {
                    Text(
                        text = capError!!,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("clipboard_settings_cap_error")
                    )
                }
            }

            HorizontalDivider(
                modifier = Modifier.fillMaxWidth(),
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
            )

            // 3.5 Recent image/screenshot items cap numeric input (5..200)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "سقف کپی‌های اخیر (تصویر/اسکرین‌شات)",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )

                var imageCapInputText by remember(clipboardRecentImageMaxCount) {
                    mutableStateOf(String.format(Locale.US, "%d", clipboardRecentImageMaxCount))
                }
                var imageCapError by remember(clipboardRecentImageMaxCount) { mutableStateOf<String?>(null) }

                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    OutlinedTextField(
                        value = imageCapInputText,
                        onValueChange = { raw ->
                            val normalized = TextPreprocessor.convertPersianArabicDigitsToEnglish(raw)
                            imageCapInputText = normalized
                            val trimmed = normalized.trim()
                            val parsed = trimmed.toIntOrNull()
                            when {
                                trimmed.isEmpty() -> {
                                    imageCapError = "لطفاً عددی بین \u20685\u2069 تا \u2068200\u2069 وارد کنید"
                                }
                                parsed == null -> {
                                    imageCapError = "فقط عدد صحیح مجاز است"
                                }
                                parsed !in CartinoViewModel.CLIPBOARD_RECENT_MIN_CAP..CartinoViewModel.CLIPBOARD_RECENT_MAX_CAP -> {
                                    imageCapError = "مقدار باید بین \u20685\u2069 تا \u2068200\u2069 باشد"
                                }
                                else -> {
                                    imageCapError = null
                                    viewModel.setClipboardRecentImageMaxCount(parsed)
                                }
                            }
                        },
                        label = { Text("تعداد حداکثر (\u20685\u2069 تا \u2068200\u2069)") },
                        isError = imageCapError != null,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("clipboard_settings_image_cap_input")
                    )
                }

                if (imageCapError != null) {
                    Text(
                        text = imageCapError!!,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("clipboard_settings_image_cap_error")
                    )
                }
            }

            HorizontalDivider(
                modifier = Modifier.fillMaxWidth(),
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
            )

            // 4. Recent TTL 4-way selector (1h / 24h / 7d / never)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "مدت نگهداری کپی‌های اخیر (TTL)",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                val ttlOptions = listOf(
                    Triple(1, "\u20681\u2069 ساعت", "clipboard_settings_ttl_1h"),
                    Triple(24, "\u206824\u2069 ساعت", "clipboard_settings_ttl_24h"),
                    Triple(168, "\u20687\u2069 روز", "clipboard_settings_ttl_7d"),
                    Triple(0, "هرگز", "clipboard_settings_ttl_never")
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ttlOptions.forEach { (hours, label, tag) ->
                        val selected = clipboardRecentTtlHours == hours
                        FilterChip(
                            selected = selected,
                            onClick = { viewModel.setClipboardRecentTtlHours(hours) },
                            label = {
                                Text(
                                    text = label,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                                )
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag(tag)
                        )
                    }
                }
            }

            HorizontalDivider(
                modifier = Modifier.fillMaxWidth(),
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
            )

            // 5. Return mode 3-way selector (OFF / ONLY_CCB / ALWAYS)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "بازگشت خودکار پس از کپی",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "تعیین بازگشت به برنامه قبلی پس از کپی آیتم کلیپ‌بورد",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val returnOptions = listOf(
                    Triple(ClipboardReturnMode.OFF, "خاموش", "clipboard_settings_return_off"),
                    Triple(ClipboardReturnMode.ONLY_CCB, "فقط \u2068CCB\u2069", "clipboard_settings_return_only_ccb"),
                    Triple(ClipboardReturnMode.ALWAYS, "همیشه", "clipboard_settings_return_always")
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    returnOptions.forEach { (mode, label, tag) ->
                        val selected = clipboardReturnMode == mode
                        FilterChip(
                            selected = selected,
                            onClick = { viewModel.setClipboardReturnMode(mode) },
                            label = {
                                Text(
                                    text = label,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                                )
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag(tag)
                        )
                    }
                }
            }
        }

        // ==================== GROUP 1: ظاهر و تم ====================
        CollapsibleSectionCard(
            title = "ظاهر و تم",
            icon = Icons.Default.Palette,
            isExpanded = isGroup1Expanded,
            onToggle = { isGroup1Expanded = !isGroup1Expanded }
        ) {
            // Item 1: Theme Mode Selection
            Column {
                Text("۱- حالت پوسته (تیره / روشن / سیستم)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Spacer(modifier = Modifier.height(8.dp))

                var themeDropdownExpanded by remember { mutableStateOf(false) }

                val themeOptions = listOf(
                    Triple("DARK", "تیره (دارک)", Icons.Default.DarkMode),
                    Triple("LIGHT", "روشن (لایت)", Icons.Default.LightMode),
                    Triple("SYSTEM", "تابع سیستم", Icons.Default.SettingsBrightness)
                )

                val selectedThemeOption = themeOptions.find { it.first == appThemeMode } ?: themeOptions[0]

                Box(modifier = Modifier.fillMaxWidth()) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { themeDropdownExpanded = !themeDropdownExpanded },
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = selectedThemeOption.third,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(
                                    text = selectedThemeOption.second,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Icon(
                                imageVector = Icons.Default.ArrowDropDown,
                                contentDescription = "بازکردن منو",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }

                    DropdownMenu(
                        expanded = themeDropdownExpanded,
                        onDismissRequest = { themeDropdownExpanded = false },
                        modifier = Modifier
                            .fillMaxWidth(0.85f)
                            .background(MaterialTheme.colorScheme.surface)
                    ) {
                        themeOptions.forEach { (modeKey, modeLabel, icon) ->
                            val isSelected = appThemeMode == modeKey
                            DropdownMenuItem(
                                text = {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = modeLabel,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                            fontSize = 13.sp
                                        )
                                        if (isSelected) {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = icon,
                                        contentDescription = null,
                                        tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                },
                                onClick = {
                                    viewModel.setAppThemeMode(modeKey)
                                    themeDropdownExpanded = false
                                }
                            )
                        }
                    }
                }
            }

            HorizontalDivider(
                modifier = Modifier.fillMaxWidth(),
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
            )

            // Item 2: UI Color Palette Selection
            Column {
                Text("۲- پالت رنگی کامل UI برنامه", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Spacer(modifier = Modifier.height(10.dp))

                val paletteOptions = listOf(
                    Triple("GREEN", Color(0xFF10B981), "سبز اصلی"),
                    Triple("GOLD", Color(0xFFF59E0B), "طلایی"),
                    Triple("CYAN", Color(0xFF06B6D4), "فیروزه‌ای"),
                    Triple("PURPLE", Color(0xFF8B5CF6), "بنفش"),
                    Triple("EMERALD", Color(0xFF059669), "زمردی")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    paletteOptions.forEach { (paletteKey, paletteColor, paletteName) ->
                        val isSelected = appAccentPalette == paletteKey
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { viewModel.setAppAccentPalette(paletteKey) }
                                .padding(4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(paletteColor),
                                contentAlignment = Alignment.Center
                            ) {
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = "انتخاب شده",
                                        tint = Color.White,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = paletteName,
                                fontSize = 10.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        // ==================== GROUP 2: امنیت و احراز هویت ====================
        CollapsibleSectionCard(
            title = "امنیت و احراز هویت",
            icon = Icons.Default.Security,
            isExpanded = isGroup2Expanded,
            onToggle = { isGroup2Expanded = !isGroup2Expanded }
        ) {
            // Item 1: Biometric Lock
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Fingerprint, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("قفل بیومتریک (اثر انگشت)", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text(
                                text = if (isBiometricHardwareAvailable) "سنسور بیومتریک دستگاه فعال است" else "سنسور بیومتریک روی دستگاه یافت نشد",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    Switch(
                        checked = isBiometricEnabled,
                        onCheckedChange = { viewModel.toggleBiometricEnabled(it) }
                    )
                }

                if (isBiometricEnabled) {
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = {
                            val activity = context.findActivity()
                            if (activity != null) {
                                SecurityManager.authenticateBiometric(
                                    activity = activity,
                                    onSuccess = {
                                        Toast.makeText(context, "احراز هویت بیومتریک با موفقیت انجام شد!", Toast.LENGTH_SHORT).show()
                                    },
                                    onError = { err ->
                                        Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                                    }
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Security, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("آزمایش سنسور اثر انگشت")
                    }
                }
            }

            HorizontalDivider(
                modifier = Modifier.fillMaxWidth(),
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
            )

            // Item 2: TOTP 2FA
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Security,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("احراز هویت دو مرحله‌ای (TOTP)", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text(
                                text = if (isTotpEnabled) "فعال - آماده استفاده در بازیابی" else "غیرفعال",
                                fontSize = 11.sp,
                                color = if (isTotpEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    Switch(
                        checked = isTotpEnabled,
                        onCheckedChange = { checked ->
                            if (checked) {
                                showTotpSetupDialog = true
                            } else {
                                showTotpDisableConfirmDialog = true
                            }
                        }
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = "TOTP فقط هنگام بازیابی فایل پشتیبانی لازم است. پشتیبان‌گیری و همگام‌سازی نیازی به آن ندارند.",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 16.sp
                )

                if (isTotpEnabled) {
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = { showTotpDisableConfirmDialog = true },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    ) {
                        Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("غیرفعال‌سازی TOTP")
                    }
                }
            }

            HorizontalDivider(
                modifier = Modifier.fillMaxWidth(),
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
            )

            // Item 3: Master Encryption Password
            Column {
                var passwordInput by remember { mutableStateOf("") }
                var isPasswordVisible by remember { mutableStateOf(false) }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Key, contentDescription = null, tint = com.example.ui.theme.GoldPrimary)
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("رمز عبور همگام‌سازی و پشتیبان‌گیری", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text(
                            text = "رمز عبور ثابت برای رمزنگاری فایلهای همگام‌سازی ابری و محلی",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                if (masterPassword.length in 1..7) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "رمز فعلی شما کوتاه و ضعیف است؛ لطفاً هرچه زودتر آن را تغییر دهید.",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                }

                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    OutlinedTextField(
                        value = passwordInput,
                        onValueChange = { newValue ->
                            if (newValue.length <= 70) {
                                passwordInput = newValue
                            }
                        },
                        label = { Text("کلمه عبور رمزنگاری (تا ۷۰ کاراکتر)") },
                        placeholder = { Text("برای تغییر، رمز جدید وارد کنید") },
                        singleLine = true,
                        visualTransformation = if (isPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { isPasswordVisible = !isPasswordVisible }) {
                                Icon(
                                    imageVector = if (isPasswordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = "Toggle Password Visibility"
                                )
                            }
                        },
                        supportingText = {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                val helperText = when {
                                    passwordInput.length in 1..7 -> "حداقل \u2068۸\u2069 کاراکتر الزامی است"
                                    passwordInput.length in 8..59 -> "برای امنیت بیشتر، \u2068۶۰\u2069 تا \u2068۷۰\u2069 کاراکتر توصیه می‌شود"
                                    passwordInput.length in 60..70 -> "طول کلمه عبور ایده‌آل و امن است"
                                    else -> "طول توصیه شده: \u2068۶۰\u2069 تا \u2068۷۰\u2069 کاراکتر"
                                }
                                val helperColor = when {
                                    passwordInput.length in 1..7 -> MaterialTheme.colorScheme.error
                                    passwordInput.length in 60..70 -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                                Text(
                                    text = helperText,
                                    color = helperColor,
                                    fontSize = 10.sp
                                )
                                Text(
                                    text = "\u2068${passwordInput.length}\u2069 / \u2068۷۰\u2069",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (masterPassword.isNotBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {
                            val activity = context.findActivity()
                            if (activity != null && SecurityManager.isBiometricAvailable(context)) {
                                SecurityManager.authenticateBiometric(
                                    activity = activity,
                                    title = "احراز هویت بیومتریک",
                                    subtitle = "برای مشاهده رمز عبور همگام‌سازی اثر انگشت خود را اسکن کنید",
                                    onSuccess = {
                                        passwordInput = masterPassword
                                    },
                                    onError = {
                                        passwordInput = ""
                                        Toast.makeText(context, "احراز هویت لغو شد؛ رمز نمایش داده نشد", Toast.LENGTH_SHORT).show()
                                    }
                                )
                            } else {
                                passwordInput = ""
                                Toast.makeText(context, "احراز هویت لغو شد؛ رمز نمایش داده نشد", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Visibility, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("نمایش رمز فعلی")
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                Button(
                    onClick = {
                        viewModel.updateMasterEncryptionPassword(passwordInput)
                        passwordInput = ""
                        isPasswordVisible = false
                        Toast.makeText(context, "کلمه عبور همگام‌سازی با موفقیت ذخیره شد", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = passwordInput.length >= 8
                ) {
                    Icon(Icons.Default.Save, contentDescription = "Save Password", modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("ذخیره کلمه عبور همگام‌سازی", fontWeight = FontWeight.Bold)
                }
            }

            HorizontalDivider(
                modifier = Modifier.fillMaxWidth(),
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
            )

            // Item 4: FLAG_SECURE Screenshot Protection
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Shield, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("محافظت در برابر اسکرین‌شات (FLAG_SECURE)", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text(
                                text = "جلوگیری از ضبط صفحه و اسکرین‌شات در صفحات کارت‌ها",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    Switch(
                        checked = isFlagSecureEnabled,
                        onCheckedChange = {
                            viewModel.toggleFlagSecureEnabled(it)
                            val activity = context.findActivity()
                            if (activity != null) {
                                SecurityManager.setScreenProtection(activity, it)
                            }
                        }
                    )
                }
            }

            HorizontalDivider(
                modifier = Modifier.fillMaxWidth(),
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
            )

            // Item 5: Auto-Clear Clipboard
            Column {
                var showDisableClipboardDialog by remember { mutableStateOf(false) }

                if (showDisableClipboardDialog) {
                    AlertDialog(
                        onDismissRequest = { showDisableClipboardDialog = false },
                        title = { Text("غیرفعال‌سازی پاکسازی خودکار کلیپ‌بورد", fontWeight = FontWeight.Bold) },
                        text = {
                            Text("بدون پاکسازی خودکار، داده‌های کپی‌شده (مانند CVV2 یا شماره کارت) در کلیپ‌بورد باقی می‌مانند و ممکن است توسط سایر اپ‌ها خوانده شوند.")
                        },
                        confirmButton = {
                            Button(
                                onClick = {
                                    showDisableClipboardDialog = false
                                    viewModel.setClipboardAutoClearEnabled(false)
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                            ) {
                                Text("غیرفعال‌سازی")
                            }
                        },
                        dismissButton = {
                            OutlinedButton(onClick = { showDisableClipboardDialog = false }) {
                                Text("انصراف")
                            }
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("پاکسازی خودکار کلیپ‌بورد", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text(
                                text = "حذف خودکار داده‌های کپی‌شده از حافظه موقت پس از زمان مشخص",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    Switch(
                        checked = isClipboardAutoClearEnabled,
                        onCheckedChange = { checked ->
                            if (!checked) {
                                showDisableClipboardDialog = true
                            } else {
                                viewModel.setClipboardAutoClearEnabled(true)
                            }
                        }
                    )
                }

                if (isClipboardAutoClearEnabled) {
                    Spacer(modifier = Modifier.height(12.dp))

                    Text(
                        text = "پیش‌تنظیم‌های زمان پاکسازی:",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    val presets = listOf(5, 15, 30, 60, 120)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        presets.forEach { sec ->
                            val isSelected = (clipboardAutoClearSeconds == sec)
                            FilterChip(
                                selected = isSelected,
                                onClick = { viewModel.setClipboardAutoClearSeconds(sec) },
                                label = {
                                    Text(
                                        text = "\u2068$sec\u2069 ثانیه",
                                        fontSize = 12.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                    )
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Text(
                        text = "مقدار سفارشی (\u2068۱\u2069 تا \u2068۳۶۰۰\u2069 ثانیه):",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(6.dp))

                    var customInputText by remember(clipboardAutoClearSeconds) {
                        mutableStateOf(clipboardAutoClearSeconds.toString())
                    }

                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        OutlinedTextField(
                            value = customInputText,
                            onValueChange = { newValue ->
                                val digitsOnly = newValue.filter { it.isDigit() }
                                if (digitsOnly.length <= 4) {
                                    customInputText = digitsOnly
                                    val parsed = digitsOnly.toIntOrNull()
                                    if (parsed != null && parsed in 1..3600) {
                                        viewModel.setClipboardAutoClearSeconds(parsed)
                                    }
                                }
                            },
                            label = { Text("زمان (ثانیه)") },
                            placeholder = { Text("مثلاً 30") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Text(
                        text = "زمان فعلی: \u2068$clipboardAutoClearSeconds\u2069 ثانیه",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

        }

        // ==================== GROUP 3: به‌روزرسانی و اطلاعات ====================
        CollapsibleSectionCard(
            title = "به‌روزرسانی و اطلاعات",
            icon = Icons.Default.SystemUpdate,
            isExpanded = isGroup3Expanded,
            onToggle = { isGroup3Expanded = !isGroup3Expanded }
        ) {
            // Item 1: Check for Updates
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.SystemUpdate, contentDescription = null, tint = com.example.ui.theme.GoldPrimary)
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("بررسی به‌روزرسانی برنامه", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text(
                            text = "ارتباط با گیتهاب جهت دریافت نسخه جدید",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                val coroutineScope = rememberCoroutineScope()
                var updateState by remember { mutableStateOf<UpdateCheckState>(UpdateCheckState.Idle) }

                when (val state = updateState) {
                    is UpdateCheckState.Idle -> {
                        Button(
                            onClick = {
                                coroutineScope.launch {
                                    updateState = UpdateCheckState.Checking
                                    withContext(Dispatchers.IO) {
                                        try {
                                            val url = URL("https://api.github.com/repos/KhtaAi/Cartino/releases/latest")
                                            val conn = url.openConnection() as HttpURLConnection
                                            conn.requestMethod = "GET"
                                            conn.setRequestProperty("User-Agent", "CartinoApp")
                                            conn.connectTimeout = 7000
                                            conn.readTimeout = 7000

                                            if (conn.responseCode == 200) {
                                                val responseText = conn.inputStream.bufferedReader().use { it.readText() }
                                                val json = JSONObject(responseText)
                                                val tagName = json.optString("tag_name", "").trim()
                                                val htmlUrl = json.optString("html_url", "https://github.com/KhtaAi/Cartino/releases")

                                                val cleanTag = tagName.removePrefix("v").trim()
                                                val cleanInstalled = versionName.removePrefix("v").trim()

                                                if (cleanTag.isNotBlank() && cleanTag != cleanInstalled) {
                                                    updateState = UpdateCheckState.Available(latestTag = "v$cleanTag", releaseUrl = htmlUrl)
                                                } else {
                                                    updateState = UpdateCheckState.UpToDate(installedVersion = "v$cleanInstalled")
                                                }
                                            } else {
                                                updateState = UpdateCheckState.Error("کد پاسخ گیتهاب: ${conn.responseCode}")
                                            }
                                        } catch (e: Exception) {
                                            updateState = UpdateCheckState.Error(e.localizedMessage ?: "خطای ارتباط با شبکه")
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("بررسی نسخه جدید در گیتهاب")
                        }
                    }
                    is UpdateCheckState.Checking -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(8.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(12.dp))
                            Text("در حال بررسی آخرین انتشار گیتهاب...", fontSize = 12.sp)
                        }
                    }
                    is UpdateCheckState.Available -> {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Download, contentDescription = null, tint = com.example.ui.theme.GoldPrimary)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "نسخه جدید ${state.latestTag} در گیتهاب منتشر شده است!",
                                    fontWeight = FontWeight.Bold,
                                    color = com.example.ui.theme.GoldPrimary,
                                    fontSize = 12.sp
                                )
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            Button(
                                onClick = {
                                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(state.releaseUrl))
                                    context.startActivity(intent)
                                },
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.buttonColors(containerColor = com.example.ui.theme.GoldPrimary)
                            ) {
                                Text("دریافت نسخه جدید از گیتهاب (Releases)", color = Color.Black, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    is UpdateCheckState.UpToDate -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = Color(0xFF10B981))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "برنامه شما آپدیت است (${state.installedVersion})",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF10B981)
                            )
                        }
                    }
                    is UpdateCheckState.Error -> {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "خطا در بررسی به‌روزرسانی: ${state.message}",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.error
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = { updateState = UpdateCheckState.Idle },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("تلاش مجدد")
                            }
                        }
                    }
                }
            }

            HorizontalDivider(
                modifier = Modifier.fillMaxWidth(),
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
            )

            // Item 2: About Cartino & Database Security Details
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Info, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(modifier = Modifier.width(10.dp))
                    Text("درباره Cartino و امنیت داده‌ها", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = "Cartino اپلیکیشن حرفه‌ای و امن مدیریت کارت‌های بانکی و مدارک شناسایی ایرانی با قابلیت اسکن هوشمند OCR، همگام‌سازی ابری WebDAV و پشتیبان‌گیری محلی است.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 18.sp
                )

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = "تمام رکوردها با الگوریتم پیشرفته AES-256 (پایه‌گذاری شده بر Argon2id) و کلیدهای امنیتی Android KeyStore به‌صورت آفلاین ذخیره می‌شوند.",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 16.sp
                )

                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = "نسخه نصب‌شده: v\u2068$versionName\u2069",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }

    // Dialogs at Screen level
    if (showTotpSetupDialog) {
        com.example.ui.components.TotpSetupDialog(
            onConfirmEnable = { secret ->
                viewModel.enableTotp(secret)
                showTotpSetupDialog = false
                Toast.makeText(context, "احراز هویت دو مرحله‌ای (TOTP) با موفقیت فعال شد", Toast.LENGTH_LONG).show()
            },
            onDismiss = { showTotpSetupDialog = false }
        )
    }

    if (showTotpDisableConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showTotpDisableConfirmDialog = false },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.disableTotp()
                        showTotpDisableConfirmDialog = false
                        Toast.makeText(context, "احراز هویت دو مرحله‌ای غیرفعال شد", Toast.LENGTH_SHORT).show()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("غیرفعال‌سازی")
                }
            },
            dismissButton = {
                TextButton(onClick = { showTotpDisableConfirmDialog = false }) {
                    Text("انصراف")
                }
            },
            title = { Text("غیرفعال‌سازی TOTP", fontWeight = FontWeight.Bold) },
            text = { Text("آیا از غیرفعال‌سازی احراز هویت دو مرحله‌ای اطمینان دارید؟ پس از غیرفعال‌سازی، بازیابی فایل‌های پشتیبان نیازی به کد یکبارمصرف نخواهد داشت.") }
        )
    }

    if (showBatteryHelpDialog) {
        val manufacturerGuide = ReminderReliabilityHelper.manufacturerHint()
        val forceStopNote = ReminderReliabilityHelper.forceStopNote()
        AlertDialog(
            onDismissRequest = { showBatteryHelpDialog = false },
            modifier = Modifier.testTag("battery_help_dialog"),
            title = {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Text(
                        text = "راهنمای دریافت به‌موقع یادآورها",
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            text = {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = manufacturerGuide,
                            style = MaterialTheme.typography.bodyMedium,
                            lineHeight = 20.sp
                        )
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Text(
                                text = forceStopNote,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                lineHeight = 18.sp,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Button(
                        onClick = { showBatteryHelpDialog = false },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text("بستن")
                    }
                }
            }
        )
    }

    if (showEditSnoozeOptionsDialog) {
        var csvInput by remember(showEditSnoozeOptionsDialog) {
            mutableStateOf(snoozeQuickOptions.joinToString(", "))
        }
        val (parsedOptions, validationError) = validateSnoozeQuickOptionsCsv(csvInput)

        AlertDialog(
            onDismissRequest = { showEditSnoozeOptionsDialog = false },
            title = {
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                    LocalTextStyle provides TextStyle(fontFamily = VazirmatnFontFamily)
                ) {
                    Text(
                        text = "گزینه‌های سریع تعویق",
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            text = {
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                    LocalTextStyle provides TextStyle(fontFamily = VazirmatnFontFamily)
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "دقیقه‌های دلخواه را با کاما (,) جدا کنید (۱ تا ۱۰۰۸۰، یکتا، حداکثر ۶ گزینه):",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            OutlinedTextField(
                                value = csvInput,
                                onValueChange = { csvInput = it },
                                placeholder = { Text("5, 15, 30, 60") },
                                singleLine = true,
                                isError = validationError != null,
                                supportingText = validationError?.let { msg ->
                                    {
                                        Text(
                                            text = msg,
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("snooze_options_input")
                            )
                        }
                    }
                }
            },
            confirmButton = {
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                    LocalTextStyle provides TextStyle(fontFamily = VazirmatnFontFamily)
                ) {
                    Button(
                        onClick = {
                            if (parsedOptions != null && validationError == null) {
                                viewModel.setTaskSnoozeQuickOptions(parsedOptions)
                                showEditSnoozeOptionsDialog = false
                            }
                        },
                        enabled = parsedOptions != null && validationError == null,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("snooze_options_save")
                    ) {
                        Text("ذخیره", fontWeight = FontWeight.Bold)
                    }
                }
            },
            dismissButton = {
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                    LocalTextStyle provides TextStyle(fontFamily = VazirmatnFontFamily)
                ) {
                    TextButton(
                        onClick = { showEditSnoozeOptionsDialog = false },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text("انصراف")
                    }
                }
            }
        )
    }

    if (showDefaultReminderTimePicker) {
        TaskTimePickerDialog(
            initialHour = defaultReminderMinutes / 60,
            initialMinute = defaultReminderMinutes % 60,
            onDismiss = { showDefaultReminderTimePicker = false },
            onConfirm = { hour, minute ->
                viewModel.setTaskDefaultReminderMinutes(hour * 60 + minute)
                showDefaultReminderTimePicker = false
            }
        )
    }

    // Hoisted Sync & Backup Dialogs at Screen level
    SyncBackupDialogsHost(controller = syncBackupController)
    ClipboardBackupDialogsHost(controller = clipboardBackupController)
}

internal fun validateSnoozeQuickOptionsCsv(raw: String): Pair<List<Int>?, String?> {
    if (raw.isBlank()) {
        return null to "حداقل یک گزینه وارد کنید"
    }
    val normalized = TextPreprocessor.convertPersianArabicDigitsToEnglish(raw)
    val tokens = normalized.split(",").map { it.trim() }
    if (tokens.any { it.isEmpty() }) {
        return null to "فرمت CSV نامعتبر است (مثال: 5, 15, 30, 60)"
    }
    val parsed = ArrayList<Int>(tokens.size)
    for (token in tokens) {
        val value = token.toIntOrNull()
            ?: return null to "فقط اعداد صحیح با کاما (,) مجاز هستند"
        if (value !in TaskSnoozeManager.MIN_SNOOZE_MINUTES..TaskSnoozeManager.MAX_SNOOZE_MINUTES) {
            return null to "هر عدد باید بین 1 تا 10080 دقیقه باشد"
        }
        parsed.add(value)
    }
    if (parsed.distinct().size != parsed.size) {
        return null to "اعداد تکراری مجاز نیستند"
    }
    if (parsed.size > TaskSnoozeManager.MAX_QUICK_OPTIONS_COUNT) {
        return null to "حداکثر 6 گزینه قابل تعریف است"
    }
    return parsed to null
}

private fun openSystemSettingsIntent(context: Context, intent: Intent) {
    val prepared = Intent(intent).apply {
        if (context !is android.app.Activity) {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
    try {
        context.startActivity(prepared)
    } catch (_: Throwable) {
        val fallback = Intent(
            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        ).apply {
            if (context !is android.app.Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        runCatching { context.startActivity(fallback) }.onFailure {
            Toast.makeText(context, "باز کردن تنظیمات سیستم امکان‌پذیر نشد", Toast.LENGTH_SHORT).show()
        }
    }
}

private fun resolveClipboardMonitorUiStatus(
    monitorEnabled: Boolean,
    isShizukuAvailable: Boolean,
    hasShizukuPermission: Boolean,
    isServiceRunning: Boolean,
    pendingServiceStart: Boolean,
    lastBlockedReason: ClipboardMonitorUiStatus?
): ClipboardMonitorUiStatus {
    if (!monitorEnabled) {
        return lastBlockedReason ?: ClipboardMonitorUiStatus.DISABLED
    }
    if (!isShizukuAvailable) {
        return ClipboardMonitorUiStatus.SHIZUKU_UNAVAILABLE
    }
    if (!hasShizukuPermission) {
        return ClipboardMonitorUiStatus.PERMISSION_DENIED
    }
    return if (isServiceRunning || pendingServiceStart) {
        ClipboardMonitorUiStatus.ACTIVE_RUNNING
    } else {
        ClipboardMonitorUiStatus.ACTIVE_STOPPED
    }
}

private fun openShizukuOrAppDetails(context: Context) {
    val launchIntent = runCatching {
        context.packageManager.getLaunchIntentForPackage(ShizukuHelper.SHIZUKU_PACKAGE_NAME)
    }.getOrNull()
    val targetIntent = launchIntent ?: Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null)
    )
    if (context !is android.app.Activity) {
        targetIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching {
        context.startActivity(targetIntent)
    }.onFailure {
        val fallback = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        ).apply {
            if (context !is android.app.Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        runCatching { context.startActivity(fallback) }.onFailure {
            Toast.makeText(context, "باز کردن Shizuku یا تنظیمات برنامه امکان‌پذیر نشد", Toast.LENGTH_SHORT).show()
        }
    }
}

private tailrec fun Context.findHostActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.findHostActivity()
    else -> null
}

@Composable
private fun CollapsibleSectionCard(
    title: String,
    icon: ImageVector,
    isExpanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    headerModifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val rotationAngle by animateFloatAsState(
        targetValue = if (isExpanded) 180f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "ArrowRotation"
    )

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            modifier = Modifier.animateContentSize(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessLow
                )
            )
        ) {
            // Header Row
            Row(
                modifier = headerModifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clickable(onClick = onToggle)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                Icon(
                    imageVector = Icons.Default.ArrowDropDown,
                    contentDescription = if (isExpanded) "بستن گروه" else "بازکردن گروه",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .size(24.dp)
                        .rotate(rotationAngle)
                )
            }

            if (isExpanded) {
                HorizontalDivider(
                    modifier = Modifier.fillMaxWidth(),
                    thickness = 1.dp,
                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    content()
                }
            }
        }
    }
}
