package com.example.ui

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import com.example.util.JalaliCalendarHelper
import com.example.data.model.BankCard
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.components.AddEditCardDialog
import com.example.ui.screens.CameraOcrScreen
import com.example.ui.screens.CardsScreen
import com.example.ui.screens.ClipboardScreen
import com.example.ui.screens.DocumentsScreen
import com.example.ui.screens.FeaturesHubScreen
import com.example.ui.screens.PasswordsScreen
import com.example.ui.screens.SecuritySettingsScreen
import com.example.ui.screens.TasksScreen
import com.example.ui.screens.VaultScreen
import com.example.ui.theme.EmeraldStatus
import com.example.ui.theme.GoldPrimary
import com.example.ui.theme.TextMutedDark
import com.example.util.SecurityManager
import com.example.util.findActivity
import com.example.util.ExpiringItem
import com.example.util.ExpiryCheckWorker
import com.example.util.ExpiryNotificationManager
import com.example.util.ExpiryReminderManager
import com.example.util.TaskNotificationManager
import com.example.util.TaskReminderManager
import com.example.util.ClipboardMonitorService
import com.example.util.ClipboardVaultManager
import com.example.ui.components.JalaliDatePickerDialog
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.ExistingPeriodicWorkPolicy
import java.util.concurrent.TimeUnit
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.activity.ComponentActivity

enum class CartinoTab(val titleFa: String) {
    CARDS("کارت‌ها"),
    TASKS("وظایف"),
    FEATURES("امکانات"),
    PASSWORDS("پسوردها"),
    SETTINGS("تنظیمات")
}

enum class FeaturesSubScreen(val titleFa: String) {
    HUB("امکانات"),
    DOCUMENTS("مدارک"),
    VAULT("صندوق"),
    CLIPBOARD("کلیپ‌بورد")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    viewModel: CartinoViewModel,
    openTasksTabRequest: Boolean = false,
    onTasksTabRequestHandled: () -> Unit = {},
    pendingSnoozeTaskIdRequest: String? = null,
    onSnoozeTaskIdRequestHandled: () -> Unit = {}
) {
    val context = LocalContext.current
    var currentTab by remember { mutableStateOf(CartinoTab.CARDS) }
    var currentFeatureScreen by remember { mutableStateOf(FeaturesSubScreen.HUB) }

    val cards by viewModel.allCards.collectAsState()
    val documents by viewModel.allDocuments.collectAsState()
    val documentGroups by viewModel.allDocumentGroups.collectAsState()
    val vaultFiles by viewModel.allVaultFiles.collectAsState()
    val clipboardPermanentItems by viewModel.allClipboardPermanentItems.collectAsState()
    val searchQuery by viewModel.searchQuery.collectAsState()
    val scannedCardData by viewModel.scannedCardData.collectAsState()
    val isBiometricEnabled by viewModel.isBiometricEnabled.collectAsState()
    val isFlagSecureEnabled by viewModel.isFlagSecureEnabled.collectAsState()

    var isUnlocked by remember { mutableStateOf(!isBiometricEnabled) }
    var isScanningCard by remember { mutableStateOf(false) }
    var showScannedDialog by remember { mutableStateOf(false) }

    var showNotificationExpiryDialog by remember { mutableStateOf(false) }
    var notificationDialogItems by remember { mutableStateOf<List<ExpiringItem>>(emptyList()) }
    var showDatePickerForSnooze by remember { mutableStateOf(false) }
    var earliestExpiryItem by remember { mutableStateOf<ExpiringItem?>(null) }

    // Request notification permission once if Android 13+
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                val activity = context.findActivity() as? ComponentActivity
                activity?.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }
    }

    // Register daily worker & execute immediate expiry check when unlocked
    LaunchedEffect(isUnlocked, cards, documents) {
        if (isUnlocked) {
            try {
                val workRequest = PeriodicWorkRequestBuilder<ExpiryCheckWorker>(24, TimeUnit.HOURS).build()
                WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                    "ExpiryCheckWorker",
                    ExistingPeriodicWorkPolicy.KEEP,
                    workRequest
                )
            } catch (e: Throwable) {
                // Ignore worker errors if any
            }

            val dueItems = ExpiryReminderManager.getDueExpiringItems(cards, documents, context)
            if (dueItems.isNotEmpty()) {
                ExpiryNotificationManager.sendExpirySummaryNotification(context, dueItems)
            }
        }
    }

    // Register daily task catch-up worker & execute immediate task reminder catch-up when unlocked
    LaunchedEffect(isUnlocked) {
        if (isUnlocked) {
            TaskReminderManager.ensureCatchupPeriodicWork(context)
            viewModel.triggerTaskRemindersCatchupAndReschedule()
        }
    }

    // Handle Intent when app is opened via notification click
    LaunchedEffect(isUnlocked, cards, documents) {
        if (isUnlocked) {
            val activity = context.findActivity()
            val intent = activity?.intent
            if (intent != null && intent.getBooleanExtra("from_expiry_notification", false)) {
                val notifIds = intent.getStringArrayExtra("notification_item_ids")?.toList() ?: emptyList()
                val dueItems = ExpiryReminderManager.getDueExpiringItems(cards, documents, context)
                val itemsToShow = if (notifIds.isNotEmpty()) {
                    val filtered = dueItems.filter { it.id in notifIds }
                    if (filtered.isNotEmpty()) filtered else dueItems
                } else {
                    dueItems
                }

                if (itemsToShow.isNotEmpty()) {
                    notificationDialogItems = itemsToShow
                    showNotificationExpiryDialog = true
                }

                // Consume intent extras immediately
                intent.removeExtra("from_expiry_notification")
                intent.removeExtra("notification_item_ids")
            }
        }
    }

    // Handle Task Due Notification deep-link -> open Tasks tab & optional Snooze dialog after unlock
    LaunchedEffect(isUnlocked, openTasksTabRequest, pendingSnoozeTaskIdRequest) {
        if (isUnlocked) {
            val activity = context.findActivity()
            val intent = activity?.intent
            val hasTaskNotifExtra = intent?.getBooleanExtra(
                TaskNotificationManager.EXTRA_FROM_TASK_NOTIFICATION,
                false
            ) == true
            val intentSnoozeTaskId = intent?.getStringExtra(
                TaskNotificationManager.EXTRA_SNOOZE_TASK_ID
            )?.takeIf { it.isNotBlank() }
            val effectiveSnoozeTaskId = pendingSnoozeTaskIdRequest?.takeIf { it.isNotBlank() }
                ?: intentSnoozeTaskId

            if (openTasksTabRequest || hasTaskNotifExtra || effectiveSnoozeTaskId != null) {
                currentTab = CartinoTab.TASKS
                if (effectiveSnoozeTaskId != null) {
                    viewModel.requestSnoozeFromNotification(effectiveSnoozeTaskId)
                }
                intent?.removeExtra(TaskNotificationManager.EXTRA_FROM_TASK_NOTIFICATION)
                intent?.removeExtra(TaskNotificationManager.EXTRA_TASK_ID)
                intent?.removeExtra(TaskNotificationManager.EXTRA_SNOOZE_TASK_ID)
                onTasksTabRequestHandled()
                onSnoozeTaskIdRequestHandled()
            }
        }
    }

    // Trigger Screen Protection
    LaunchedEffect(isFlagSecureEnabled) {
        val activity = context.findActivity()
        if (activity != null) {
            SecurityManager.setScreenProtection(activity, isFlagSecureEnabled)
        }
    }

    // Trigger Biometric Check on Launch if enabled
    LaunchedEffect(isBiometricEnabled) {
        if (isBiometricEnabled && !isUnlocked) {
            val activity = context.findActivity()
            if (activity != null && SecurityManager.isBiometricAvailable(context)) {
                SecurityManager.authenticateBiometric(
                    activity = activity,
                    onSuccess = { isUnlocked = true },
                    onError = { err ->
                        Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                    }
                )
            } else {
                isUnlocked = true
            }
        } else {
            isUnlocked = true
        }
    }

    // Auto Re-lock after 60+ seconds in background if biometric is enabled
    var backgroundTimeMs by remember { mutableStateOf(0L) }
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner, isBiometricEnabled) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                backgroundTimeMs = System.currentTimeMillis()
            } else if (event == Lifecycle.Event.ON_START) {
                if (backgroundTimeMs != 0L) {
                    val elapsedSeconds = (System.currentTimeMillis() - backgroundTimeMs) / 1000
                    backgroundTimeMs = 0L
                    if (isBiometricEnabled && elapsedSeconds >= 60) {
                        isUnlocked = false
                        val activity = context.findActivity()
                        if (activity != null && SecurityManager.isBiometricAvailable(context)) {
                            SecurityManager.authenticateBiometric(
                                activity = activity,
                                onSuccess = { isUnlocked = true },
                                onError = { err ->
                                    Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                                }
                            )
                        } else {
                            isUnlocked = true
                        }
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Set Persian Right-To-Left (RTL) Layout Direction
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        if (!isUnlocked) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background
            ) {
                Box(
                    modifier = Modifier.statusBarsPadding(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(72.dp)
                                .clip(CircleShape)
                                .background(GoldPrimary.copy(alpha = 0.15f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = "Locked",
                                tint = GoldPrimary,
                                modifier = Modifier.size(36.dp)
                            )
                        }
                        Text(
                            text = "مخزن امن کارتینو قفل است",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "برای دسترسی به کارت‌ها و مدارک احراز هویت کنید",
                            fontSize = 13.sp,
                            color = TextMutedDark
                        )
                        Button(
                            onClick = {
                                val activity = context.findActivity()
                                if (activity != null) {
                                    SecurityManager.authenticateBiometric(
                                        activity = activity,
                                        onSuccess = { isUnlocked = true },
                                        onError = { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
                                    )
                                }
                            },
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Default.Security, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("بازکردن با اثر انگشت")
                        }
                    }
                }
            }
        } else if (isScanningCard) {
            CameraOcrScreen(
                onCardScanned = { data ->
                    viewModel.setScannedCardData(data)
                    showScannedDialog = true
                    isScanningCard = false
                },
                onBackClick = { isScanningCard = false }
            )
        } else {
            LaunchedEffect(isUnlocked) {
                if (isUnlocked) {
                    ClipboardMonitorService.ensureRunningIfEnabled(context)
                }
            }

            val unlockedLifecycleOwner = LocalLifecycleOwner.current
            val currentIsUnlocked by rememberUpdatedState(isUnlocked)
            DisposableEffect(unlockedLifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME && currentIsUnlocked) {
                        ClipboardVaultManager.onAppResumedUnlocked(context)
                        ClipboardVaultManager.onAppResumedUnlockedForImage(context)
                        ClipboardMonitorService.ensureRunningIfEnabled(context)
                    }
                }
                unlockedLifecycleOwner.lifecycle.addObserver(observer)
                onDispose {
                    unlockedLifecycleOwner.lifecycle.removeObserver(observer)
                }
            }

            LaunchedEffect(currentTab) {
                if (currentTab != CartinoTab.FEATURES) {
                    currentFeatureScreen = FeaturesSubScreen.HUB
                }
            }

            LaunchedEffect(currentFeatureScreen) {
                if (currentFeatureScreen != FeaturesSubScreen.CLIPBOARD) {
                    viewModel.resetClipboardNavigation()
                }
            }

            BackHandler(
                enabled = currentTab == CartinoTab.FEATURES &&
                    currentFeatureScreen != FeaturesSubScreen.HUB
            ) {
                currentFeatureScreen = FeaturesSubScreen.HUB
            }

            Scaffold(
                topBar = {
                    if (currentTab == CartinoTab.FEATURES) {
                        TopAppBar(
                            title = {
                                Text(
                                    text = currentFeatureScreen.titleFa,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.testTag("features_top_bar_title")
                                )
                            },
                            navigationIcon = {
                                if (currentFeatureScreen != FeaturesSubScreen.HUB) {
                                    IconButton(
                                        onClick = { currentFeatureScreen = FeaturesSubScreen.HUB },
                                        modifier = Modifier.testTag("features_back_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                            contentDescription = "بازگشت"
                                        )
                                    }
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = MaterialTheme.colorScheme.surface,
                                titleContentColor = MaterialTheme.colorScheme.onSurface,
                                navigationIconContentColor = MaterialTheme.colorScheme.onSurface
                            )
                        )
                    } else if (currentTab == CartinoTab.TASKS) {
                        TopAppBar(
                            title = {
                                Text(
                                    text = CartinoTab.TASKS.titleFa,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.testTag("tasks_top_bar_title")
                                )
                            },
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = MaterialTheme.colorScheme.surface,
                                titleContentColor = MaterialTheme.colorScheme.onSurface,
                                navigationIconContentColor = MaterialTheme.colorScheme.onSurface
                            )
                        )
                    }
                },
                bottomBar = {
                    NavigationBar(
                        containerColor = com.example.ui.theme.KeePassGreenBottomNav,
                        contentColor = Color.White,
                        tonalElevation = 8.dp,
                        windowInsets = WindowInsets.navigationBars
                    ) {
                        val navItemColors = NavigationBarItemDefaults.colors(
                            selectedIconColor = MaterialTheme.colorScheme.primary,
                            selectedTextColor = MaterialTheme.colorScheme.primary,
                            indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.25f),
                            unselectedIconColor = Color(0xFF9CA3AF),
                            unselectedTextColor = Color(0xFF9CA3AF)
                        )

                        NavigationBarItem(
                            selected = currentTab == CartinoTab.CARDS,
                            onClick = { currentTab = CartinoTab.CARDS },
                            icon = { Icon(Icons.Default.CreditCard, contentDescription = "کارت‌ها") },
                            label = { Text("کارت‌ها") },
                            colors = navItemColors,
                            modifier = Modifier.testTag("nav_tab_cards")
                        )
                        NavigationBarItem(
                            selected = currentTab == CartinoTab.TASKS,
                            onClick = { currentTab = CartinoTab.TASKS },
                            icon = { Icon(Icons.Default.TaskAlt, contentDescription = "وظایف") },
                            label = { Text("وظایف") },
                            colors = navItemColors,
                            modifier = Modifier.testTag("nav_tab_tasks")
                        )
                        NavigationBarItem(
                            selected = currentTab == CartinoTab.FEATURES,
                            onClick = {
                                currentTab = CartinoTab.FEATURES
                                currentFeatureScreen = FeaturesSubScreen.HUB
                            },
                            icon = { Icon(Icons.Default.Apps, contentDescription = "امکانات") },
                            label = { Text("امکانات") },
                            colors = navItemColors,
                            modifier = Modifier.testTag("nav_tab_features")
                        )
                        NavigationBarItem(
                            selected = currentTab == CartinoTab.PASSWORDS,
                            onClick = { currentTab = CartinoTab.PASSWORDS },
                            icon = { Icon(Icons.Default.VpnKey, contentDescription = "پسوردها") },
                            label = { Text("پسوردها") },
                            colors = navItemColors,
                            modifier = Modifier.testTag("nav_tab_passwords")
                        )
                        NavigationBarItem(
                            selected = currentTab == CartinoTab.SETTINGS,
                            onClick = { currentTab = CartinoTab.SETTINGS },
                            icon = { Icon(Icons.Default.Security, contentDescription = "تنظیمات") },
                            label = { Text("تنظیمات") },
                            colors = navItemColors,
                            modifier = Modifier.testTag("nav_tab_settings")
                        )
                    }
                }
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .consumeWindowInsets(innerPadding)
                ) {
                    when (currentTab) {
                        CartinoTab.CARDS -> CardsScreen(
                            cards = cards,
                            searchQuery = searchQuery,
                            onSearchQueryChange = { viewModel.updateSearchQuery(it) },
                            onFavoriteToggle = { viewModel.toggleFavoriteCard(it) },
                            onDeleteCard = { viewModel.deleteCard(it) },
                            onSaveCard = { viewModel.addOrUpdateCard(it) },
                            onNavigateToScan = { isScanningCard = true }
                        )
                        CartinoTab.TASKS -> TasksScreen(
                            viewModel = viewModel
                        )
                        CartinoTab.FEATURES -> {
                            when (currentFeatureScreen) {
                                FeaturesSubScreen.HUB -> FeaturesHubScreen(
                                    documentsCount = documents.size,
                                    vaultFilesCount = vaultFiles.size,
                                    clipboardItemsCount = clipboardPermanentItems.size,
                                    onOpenDocuments = { currentFeatureScreen = FeaturesSubScreen.DOCUMENTS },
                                    onOpenVault = { currentFeatureScreen = FeaturesSubScreen.VAULT },
                                    onOpenClipboard = { currentFeatureScreen = FeaturesSubScreen.CLIPBOARD }
                                )
                                FeaturesSubScreen.DOCUMENTS -> DocumentsScreen(
                                    documents = documents,
                                    groups = documentGroups,
                                    searchQuery = searchQuery,
                                    onSearchQueryChange = { viewModel.updateSearchQuery(it) },
                                    onDeleteDocument = { viewModel.deleteDocument(it) },
                                    onSaveDocument = { viewModel.addOrUpdateDocument(it) },
                                    onAddOrUpdateGroup = { viewModel.addOrUpdateDocumentGroup(it) },
                                    onDeleteGroupCascade = { group, onSuccess, onError ->
                                        viewModel.deleteDocumentGroupCascade(group, onSuccess, onError)
                                    }
                                )
                                FeaturesSubScreen.VAULT -> VaultScreen(
                                    viewModel = viewModel
                                )
                                FeaturesSubScreen.CLIPBOARD -> ClipboardScreen(
                                    viewModel = viewModel
                                )
                            }
                        }
                        CartinoTab.PASSWORDS -> PasswordsScreen(
                            viewModel = viewModel
                        )
                        CartinoTab.SETTINGS -> SecuritySettingsScreen(
                            viewModel = viewModel
                        )
                    }
                }
            }

            if (showScannedDialog && scannedCardData != null) {
                AddEditCardDialog(
                    scannedData = scannedCardData,
                    onDismiss = {
                        showScannedDialog = false
                        viewModel.setScannedCardData(null)
                    },
                    onSave = { newCard ->
                        viewModel.addOrUpdateCard(newCard)
                        showScannedDialog = false
                        viewModel.setScannedCardData(null)
                        currentTab = CartinoTab.CARDS
                        Toast.makeText(context, "کارت اسکن شده با موفقیت ذخیره شد", Toast.LENGTH_SHORT).show()
                    }
                )
            }

            if (showNotificationExpiryDialog && notificationDialogItems.isNotEmpty()) {
                AlertDialog(
                    onDismissRequest = { showNotificationExpiryDialog = false },
                    icon = {
                        Icon(
                            imageVector = Icons.Default.NotificationsActive,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(32.dp)
                        )
                    },
                    title = {
                        Text(
                            text = "یادآور انقضای کارت‌ها و مدارک",
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp
                        )
                    },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "موارد زیر نیاز به تمدید یا توجه دارند:",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            notificationDialogItems.forEach { item ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(10.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = item.title,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 13.sp,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = item.detail,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                val earliest = notificationDialogItems.minByOrNull {
                                    String.format("%04d/%02d/%02d", it.expiryYear, it.expiryMonth, it.expiryDay)
                                }
                                earliestExpiryItem = earliest
                                showDatePickerForSnooze = true
                            }
                        ) {
                            Text("دوباره یادآوری کن")
                        }
                    },
                    dismissButton = {
                        OutlinedButton(
                            onClick = {
                                ExpiryReminderManager.dismissItems(context, notificationDialogItems.map { it.id })
                                showNotificationExpiryDialog = false
                            }
                        ) {
                            Text("دیگر نشان نده")
                        }
                    }
                )
            }

            if (showDatePickerForSnooze && earliestExpiryItem != null) {
                JalaliDatePickerDialog(
                    initialYear = earliestExpiryItem?.expiryYear,
                    initialMonth = earliestExpiryItem?.expiryMonth,
                    initialDay = earliestExpiryItem?.expiryDay,
                    showDay = true,
                    onDismiss = { showDatePickerForSnooze = false },
                    onSelect = { y, m, d ->
                        val selectedJalaliStr = String.format("%04d/%02d/%02d", y, m, d)
                        val todayJalaliStr = JalaliCalendarHelper.getCurrentJalaliDate().toString()
                        val finalSnoozeDate = if (selectedJalaliStr < todayJalaliStr) todayJalaliStr else selectedJalaliStr

                        ExpiryReminderManager.snoozeItems(context, notificationDialogItems.map { it.id }, finalSnoozeDate)
                        showDatePickerForSnooze = false
                        showNotificationExpiryDialog = false
                    }
                )
            }
        }
    }
}
