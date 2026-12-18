package com.example.ui.components

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.CartinoViewModel
import com.example.ui.ClipboardBackupUiState
import com.example.ui.theme.GoldPrimary
import com.example.ui.theme.VazirmatnFontFamily
import com.example.util.BackupSyncManager
import com.example.util.ClipboardBackupManager
import com.example.util.ClipboardConflictInfo
import com.example.util.ClipboardMergeStrategy
import com.example.util.ClipboardRestoreReport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

enum class ClipboardBackupAction {
    BACKUP,
    RESTORE
}

enum class ClipboardBackupTarget {
    LOCAL_FILE,
    WEBDAV
}

@Stable
class ClipboardBackupController internal constructor(
    val viewModel: CartinoViewModel,
    internal val launchCreateDocument: (String) -> Unit,
    internal val launchOpenDocument: (Array<String>) -> Unit,
    private val onEnsureExpanded: () -> Unit,
    initialMasterPassword: String
) {
    var showPasswordDialog by mutableStateOf(false)
    var passwordAction by mutableStateOf(ClipboardBackupAction.BACKUP)
    var backupTarget by mutableStateOf(ClipboardBackupTarget.LOCAL_FILE)
    var passwordInput by mutableStateOf(initialMasterPassword)
    var passwordError by mutableStateOf<String?>(null)

    var pendingTargetUri by mutableStateOf<Uri?>(null)
    var pendingWebDavTempFile by mutableStateOf<File?>(null)
    var pendingRestorePassword by mutableStateOf("")

    var showMergeDialog by mutableStateOf(false)
    var selectedStrategy by mutableStateOf(ClipboardMergeStrategy.SKIP)

    var pendingConflictPrompt by mutableStateOf<Pair<ClipboardConflictInfo, CompletableDeferred<ClipboardMergeStrategy>>?>(null)
    var restoreReport by mutableStateOf<ClipboardRestoreReport?>(null)

    fun launchLocalBackup() {
        viewModel.resetClipboardBackupState()
        launchCreateDocument(SUGGESTED_CLIPBOARD_BACKUP_FILE_NAME)
    }

    fun launchLocalRestore() {
        viewModel.resetClipboardBackupState()
        launchOpenDocument(arrayOf("*/*"))
    }

    fun launchWebDavUpload(context: Context) {
        viewModel.resetClipboardBackupState()
        val configError = viewModel.validateClipboardWebDavConfig()
        if (configError != null) {
            viewModel.setClipboardBackupError(configError)
            Toast.makeText(context, configError, Toast.LENGTH_LONG).show()
            return
        }
        cleanupPendingWebDavTempFile()
        backupTarget = ClipboardBackupTarget.WEBDAV
        passwordAction = ClipboardBackupAction.BACKUP
        pendingTargetUri = null
        passwordInput = viewModel.masterEncryptionPassword.value
        passwordError = null
        showPasswordDialog = true
    }

    fun launchWebDavDownload(context: Context) {
        viewModel.resetClipboardBackupState()
        val configError = viewModel.validateClipboardWebDavConfig()
        if (configError != null) {
            viewModel.setClipboardBackupError(configError)
            Toast.makeText(context, configError, Toast.LENGTH_LONG).show()
            return
        }
        cleanupPendingWebDavTempFile()
        viewModel.downloadClipboardBackupFromWebDav(
            onDownloaded = { downloadedTempFile ->
                onEnsureExpanded()
                backupTarget = ClipboardBackupTarget.WEBDAV
                passwordAction = ClipboardBackupAction.RESTORE
                pendingTargetUri = null
                pendingWebDavTempFile = downloadedTempFile
                passwordInput = viewModel.masterEncryptionPassword.value
                passwordError = null
                showPasswordDialog = true
            },
            onError = { err ->
                Toast.makeText(context, err, Toast.LENGTH_LONG).show()
            }
        )
    }

    internal fun onCreateDocumentResult(uri: Uri?) {
        val targetUri = uri ?: return
        onEnsureExpanded()
        cleanupPendingWebDavTempFile()
        backupTarget = ClipboardBackupTarget.LOCAL_FILE
        passwordAction = ClipboardBackupAction.BACKUP
        pendingTargetUri = targetUri
        passwordInput = viewModel.masterEncryptionPassword.value
        passwordError = null
        showPasswordDialog = true
    }

    internal fun onOpenDocumentResult(uri: Uri?, context: Context) {
        val sourceUri = uri ?: return
        onEnsureExpanded()
        cleanupPendingWebDavTempFile()
        val isValidClipboardBackup = ClipboardBackupManager.isClipboardBackupUri(context, sourceUri)
        if (!isValidClipboardBackup) {
            val isVault = runCatching { BackupSyncManager.isVaultArchiveUri(context, sourceUri) }.getOrDefault(false)
            val errMsg = if (isVault) {
                "فایل انتخاب‌شده آرشیو صندوق (\u2068.cvault\u2069) است، نه فایل پشتیبان کلیپ‌بورد (\u2068.cclip\u2069)"
            } else {
                "فایل انتخاب‌شده از فرمت پشتیبان کلیپ‌بورد (\u2068.cclip\u2069) نیست؛ فایل‌های \u2068.enc\u2069 یا سایر فرمت‌ها در این بخش پشتیبانی نمی‌شوند"
            }
            viewModel.setClipboardBackupError(errMsg)
            Toast.makeText(context, errMsg, Toast.LENGTH_LONG).show()
            return
        }
        backupTarget = ClipboardBackupTarget.LOCAL_FILE
        passwordAction = ClipboardBackupAction.RESTORE
        pendingTargetUri = sourceUri
        passwordInput = viewModel.masterEncryptionPassword.value
        passwordError = null
        showPasswordDialog = true
    }

    private fun cleanupPendingWebDavTempFile() {
        pendingWebDavTempFile?.let { file ->
            runCatching { file.delete() }
        }
        pendingWebDavTempFile = null
    }

    fun clearPendingDialogs() {
        showPasswordDialog = false
        passwordError = null
        passwordInput = ""
        pendingTargetUri = null
        cleanupPendingWebDavTempFile()
        pendingRestorePassword = ""
        showMergeDialog = false
    }

    companion object {
        const val SUGGESTED_CLIPBOARD_BACKUP_FILE_NAME = ClipboardBackupManager.WEBDAV_CLIPBOARD_FILENAME
    }
}

@Composable
fun rememberClipboardBackupController(
    viewModel: CartinoViewModel,
    onEnsureExpanded: () -> Unit = {}
): ClipboardBackupController {
    val context = LocalContext.current
    val masterPassword by viewModel.masterEncryptionPassword.collectAsState()

    var launchCreateRef: ((String) -> Unit)? by remember { mutableStateOf(null) }
    var launchOpenRef: ((Array<String>) -> Unit)? by remember { mutableStateOf(null) }

    val controller = remember(viewModel) {
        ClipboardBackupController(
            viewModel = viewModel,
            launchCreateDocument = { fileName -> launchCreateRef?.invoke(fileName) },
            launchOpenDocument = { mimeTypes -> launchOpenRef?.invoke(mimeTypes) },
            onEnsureExpanded = onEnsureExpanded,
            initialMasterPassword = masterPassword
        )
    }

    val createDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri: Uri? ->
        controller.onCreateDocumentResult(uri)
    }

    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        controller.onOpenDocumentResult(uri, context)
    }

    launchCreateRef = { fileName -> createDocumentLauncher.launch(fileName) }
    launchOpenRef = { mimeTypes -> openDocumentLauncher.launch(mimeTypes) }

    return controller
}

@Composable
fun ClipboardBackupSectionCard(
    viewModel: CartinoViewModel,
    controller: ClipboardBackupController,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val includeRecent by viewModel.clipboardBackupIncludeRecent.collectAsState()
    val uiState by viewModel.clipboardBackupUiState.collectAsState()
    val isBusy = uiState is ClipboardBackupUiState.Loading

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("clipboard_backup_section"),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.ContentPaste,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "پشتیبان‌گیری کلیپ‌بورد (\u2068.cclip\u2069)",
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleMedium
                )
            }

            // Fixed Amber Warning Banner
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = GoldPrimary.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, GoldPrimary.copy(alpha = 0.45f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("clipboard_backup_warning_banner")
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = GoldPrimary,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "این فایل عامل دوم (TOTP) ندارد؛ محافظ آن فقط رمز عبور رمزنگاری است؛ فایل را امن نگه دارید.",
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            // Isolated clipboard backup status indicator
            when (val state = uiState) {
                is ClipboardBackupUiState.Loading -> {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "در حال پردازش پشتیبان کلیپ‌بورد...",
                                fontSize = 12.sp
                            )
                        }
                    }
                }
                is ClipboardBackupUiState.Success -> {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Save,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = state.message,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
                is ClipboardBackupUiState.Error -> {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = state.message,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }
                ClipboardBackupUiState.Idle -> {}
            }

            // Include recent switch
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "شامل کپی‌های اخیر",
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                    Text(
                        text = "ذخیره آیتم‌های بخش «کپی‌های اخیر» در خروجی \u2068.cclip\u2069",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = includeRecent,
                    onCheckedChange = { viewModel.setClipboardBackupIncludeRecent(it) },
                    enabled = !isBusy,
                    modifier = Modifier.testTag("clipboard_backup_include_recent_switch")
                )
            }

            HorizontalDivider(
                modifier = Modifier.fillMaxWidth(),
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
            )

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "می‌توانید فایل \u2068.cclip\u2069 را روی حافظه دستگاه، Google Drive یا سرور \u2068WebDAV\u2069 ذخیره و بازیابی کنید.",
                        fontSize = 11.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("clipboard_backup_image_note")
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "توجه: فایل‌های تصویری در بک‌آپ \u2068.cclip\u2069 ذخیره نمی‌شوند؛ برای پشتیبان‌گیری از تصاویر از بک‌آپ کامل داده‌ها (\u2068.enc\u2069) یا صندوق (\u2068.cvault\u2069) استفاده کنید.",
                        fontSize = 11.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { controller.launchLocalBackup() },
                    enabled = !isBusy,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("clipboard_backup_local_backup_button")
                ) {
                    Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("بکاپ", maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    onClick = { controller.launchLocalRestore() },
                    enabled = !isBusy,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("clipboard_backup_local_restore_button")
                ) {
                    Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("بازیابی از فایل", maxLines = 1, softWrap = false)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { controller.launchWebDavUpload(context) },
                    enabled = !isBusy,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.tertiary),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("clipboard_backup_webdav_upload_button")
                ) {
                    Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("ارسال \u2068WebDAV\u2069", maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    onClick = { controller.launchWebDavDownload(context) },
                    enabled = !isBusy,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("clipboard_backup_webdav_download_button")
                ) {
                    Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("دریافت \u2068WebDAV\u2069", maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ClipboardBackupDialogsHost(
    controller: ClipboardBackupController
) {
    val context = LocalContext.current
    val viewModel = controller.viewModel
    val includeRecent by viewModel.clipboardBackupIncludeRecent.collectAsState()

    // 1. Password Dialog (for Backup & Restore)
    if (controller.showPasswordDialog) {
        AlertDialog(
            onDismissRequest = { controller.clearPendingDialogs() },
            modifier = Modifier.testTag("clipboard_backup_password_dialog"),
            title = {
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                    LocalTextStyle provides TextStyle(fontFamily = VazirmatnFontFamily)
                ) {
                    Text(
                        text = if (controller.passwordAction == ClipboardBackupAction.BACKUP) {
                            "رمز عبور پشتیبان کلیپ‌بورد"
                        } else {
                            "ورود رمز عبور فایل کلیپ‌بورد"
                        },
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            text = {
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                    LocalTextStyle provides TextStyle(fontFamily = VazirmatnFontFamily)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "حداقل \u2068${ClipboardBackupManager.MIN_PASSWORD_LENGTH}\u2069 کاراکتر برای رمزنگاری/رمزگشایی فایل \u2068.cclip\u2069 الزامی است.",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            OutlinedTextField(
                                value = controller.passwordInput,
                                onValueChange = { updated ->
                                    controller.passwordInput = updated
                                    if (updated.length >= ClipboardBackupManager.MIN_PASSWORD_LENGTH) {
                                        controller.passwordError = null
                                    }
                                },
                                label = {
                                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                                        Text("رمز عبور (\u206812\u2069+ کاراکتر)")
                                    }
                                },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                textStyle = TextStyle(textDirection = TextDirection.Ltr),
                                isError = controller.passwordError != null,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("clipboard_backup_password_input")
                            )
                        }
                        controller.passwordError?.let { errText ->
                            Text(
                                text = errText,
                                color = MaterialTheme.colorScheme.error,
                                fontSize = 12.sp,
                                modifier = Modifier.testTag("clipboard_backup_password_error")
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
                            val pwd = controller.passwordInput
                            if (pwd.isBlank() || pwd.length < ClipboardBackupManager.MIN_PASSWORD_LENGTH) {
                                controller.passwordError =
                                    "رمز عبور باید حداقل \u2068${ClipboardBackupManager.MIN_PASSWORD_LENGTH}\u2069 کاراکتر باشد"
                                return@Button
                            }
                            if (controller.backupTarget == ClipboardBackupTarget.LOCAL_FILE && controller.pendingTargetUri == null) {
                                controller.clearPendingDialogs()
                                return@Button
                            }
                            if (controller.backupTarget == ClipboardBackupTarget.WEBDAV &&
                                controller.passwordAction == ClipboardBackupAction.RESTORE &&
                                controller.pendingWebDavTempFile == null
                            ) {
                                controller.clearPendingDialogs()
                                return@Button
                            }
                            controller.showPasswordDialog = false
                            controller.passwordError = null
                            if (controller.passwordAction == ClipboardBackupAction.BACKUP) {
                                val targetUri = controller.pendingTargetUri
                                controller.pendingTargetUri = null
                                controller.passwordInput = ""
                                if (controller.backupTarget == ClipboardBackupTarget.WEBDAV) {
                                    viewModel.exportClipboardBackupToWebDav(
                                        password = pwd,
                                        includeRecent = includeRecent,
                                        onSuccess = { payload ->
                                            Toast.makeText(
                                                context,
                                                "پشتیبان کلیپ‌بورد با \u2068${payload.items.size}\u2069 آیتم در سرور WebDAV ذخیره شد",
                                                Toast.LENGTH_LONG
                                            ).show()
                                        },
                                        onError = { err ->
                                            Toast.makeText(context, err, Toast.LENGTH_LONG).show()
                                        }
                                    )
                                } else if (targetUri != null) {
                                    viewModel.exportClipboardBackupToUri(
                                        uri = targetUri,
                                        password = pwd,
                                        includeRecent = includeRecent,
                                        onSuccess = { payload ->
                                            Toast.makeText(
                                                context,
                                                "پشتیبان کلیپ‌بورد با \u2068${payload.items.size}\u2069 آیتم ذخیره شد",
                                                Toast.LENGTH_LONG
                                            ).show()
                                        },
                                        onError = { err ->
                                            Toast.makeText(context, err, Toast.LENGTH_LONG).show()
                                        }
                                    )
                                }
                            } else {
                                controller.pendingRestorePassword = pwd
                                controller.passwordInput = ""
                                controller.selectedStrategy = ClipboardMergeStrategy.SKIP
                                controller.showMergeDialog = true
                            }
                        },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("clipboard_backup_password_confirm")
                    ) {
                        Text("تایید")
                    }
                }
            },
            dismissButton = {
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                    LocalTextStyle provides TextStyle(fontFamily = VazirmatnFontFamily)
                ) {
                    TextButton(
                        onClick = { controller.clearPendingDialogs() },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("clipboard_backup_password_cancel")
                    ) {
                        Text("انصراف")
                    }
                }
            }
        )
    }

    // 2. Merge Strategy Dialog
    if (controller.showMergeDialog) {
        AlertDialog(
            onDismissRequest = { controller.clearPendingDialogs() },
            modifier = Modifier.testTag("clipboard_backup_merge_dialog"),
            title = {
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                    LocalTextStyle provides TextStyle(fontFamily = VazirmatnFontFamily)
                ) {
                    Text("استراتژی ادغام کلیپ‌بورد", fontWeight = FontWeight.Bold)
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
                            text = "در صورت وجود آیتم هم‌محتوا در لیست مقصد، چه رفتاری انجام شود؟",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        val options = listOf(
                            Triple(ClipboardMergeStrategy.SKIP, "رد کردن موارد تکراری", "clipboard_backup_merge_skip"),
                            Triple(ClipboardMergeStrategy.REPLACE, "جایگزینی موارد تکراری", "clipboard_backup_merge_replace"),
                            Triple(ClipboardMergeStrategy.RENAME, "تغییر نام و نگهداری هر دو", "clipboard_backup_merge_rename"),
                            Triple(ClipboardMergeStrategy.ASK_USER, "پرسش برای هر برخورد", "clipboard_backup_merge_ask")
                        )

                        options.forEach { (strategy, label, tag) ->
                            val selected = controller.selectedStrategy == strategy
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                                } else {
                                    MaterialTheme.colorScheme.surface
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .selectable(
                                        selected = selected,
                                        role = Role.RadioButton,
                                        onClick = { controller.selectedStrategy = strategy }
                                    )
                                    .testTag(tag)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(
                                        selected = selected,
                                        onClick = null
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                                    )
                                }
                            }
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
                            val sourceUri = controller.pendingTargetUri
                            val webDavTempFile = controller.pendingWebDavTempFile
                            val pwd = controller.pendingRestorePassword
                            val strategy = controller.selectedStrategy
                            val target = controller.backupTarget
                            controller.showMergeDialog = false
                            controller.pendingTargetUri = null
                            controller.pendingWebDavTempFile = null
                            controller.pendingRestorePassword = ""
                            val conflictHandler: suspend (ClipboardConflictInfo) -> ClipboardMergeStrategy = { conflict ->
                                val deferred = CompletableDeferred<ClipboardMergeStrategy>()
                                withContext(Dispatchers.Main) {
                                    controller.pendingConflictPrompt = conflict to deferred
                                }
                                deferred.await()
                            }
                            if (target == ClipboardBackupTarget.WEBDAV && webDavTempFile != null) {
                                viewModel.restoreClipboardBackupFromTempFile(
                                    tempFile = webDavTempFile,
                                    password = pwd,
                                    strategy = strategy,
                                    onConflict = conflictHandler,
                                    onSuccess = { report ->
                                        controller.restoreReport = report
                                    },
                                    onError = { err ->
                                        Toast.makeText(context, err, Toast.LENGTH_LONG).show()
                                    }
                                )
                            } else if (sourceUri != null) {
                                viewModel.restoreClipboardBackupFromUri(
                                    uri = sourceUri,
                                    password = pwd,
                                    strategy = strategy,
                                    onConflict = conflictHandler,
                                    onSuccess = { report ->
                                        controller.restoreReport = report
                                    },
                                    onError = { err ->
                                        Toast.makeText(context, err, Toast.LENGTH_LONG).show()
                                    }
                                )
                            }
                        },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("clipboard_backup_merge_confirm")
                    ) {
                        Text("ادامه")
                    }
                }
            },
            dismissButton = {
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                    LocalTextStyle provides TextStyle(fontFamily = VazirmatnFontFamily)
                ) {
                    TextButton(
                        onClick = { controller.clearPendingDialogs() },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("clipboard_backup_merge_cancel")
                    ) {
                        Text("انصراف")
                    }
                }
            }
        )
    }

    // 3. Per-Conflict Decision Dialog (CompletableDeferred bridge)
    controller.pendingConflictPrompt?.let { (conflict, deferred) ->
        val incomingLabel = conflict.incomingItem.name.ifBlank { "آیتم بی‌نام" }
        val existingLabel = conflict.existingItem.name.ifBlank { "آیتم بی‌نام" }
        AlertDialog(
            onDismissRequest = {
                controller.pendingConflictPrompt = null
                deferred.complete(ClipboardMergeStrategy.SKIP)
            },
            modifier = Modifier.testTag("clipboard_backup_conflict_dialog"),
            title = {
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                    LocalTextStyle provides TextStyle(fontFamily = VazirmatnFontFamily)
                ) {
                    Text("برخورد در بازیابی آیتم", fontWeight = FontWeight.Bold)
                }
            },
            text = {
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                    LocalTextStyle provides TextStyle(fontFamily = VazirmatnFontFamily)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "آیتم واردشده «$incomingLabel» با آیتم موجود «$existingLabel» هم‌محتوا است.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            text = "تعداد کل برخوردها: \u2068${conflict.totalConflicts}\u2069",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            confirmButton = {
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                    LocalTextStyle provides TextStyle(fontFamily = VazirmatnFontFamily)
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TextButton(
                            onClick = {
                                controller.pendingConflictPrompt = null
                                deferred.complete(ClipboardMergeStrategy.SKIP)
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("clipboard_backup_conflict_skip")
                        ) {
                            Text("رد")
                        }
                        OutlinedButton(
                            onClick = {
                                controller.pendingConflictPrompt = null
                                deferred.complete(ClipboardMergeStrategy.RENAME)
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("clipboard_backup_conflict_rename")
                        ) {
                            Text("تغییر نام")
                        }
                        Button(
                            onClick = {
                                controller.pendingConflictPrompt = null
                                deferred.complete(ClipboardMergeStrategy.REPLACE)
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("clipboard_backup_conflict_replace")
                        ) {
                            Text("جایگزینی")
                        }
                    }
                }
            }
        )
    }

    // 4. Restore Report Dialog
    controller.restoreReport?.let { report ->
        AlertDialog(
            onDismissRequest = { controller.restoreReport = null },
            modifier = Modifier.testTag("clipboard_backup_result_dialog"),
            title = {
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                    LocalTextStyle provides TextStyle(fontFamily = VazirmatnFontFamily)
                ) {
                    Text("گزارش بازیابی کلیپ‌بورد", fontWeight = FontWeight.Bold)
                }
            },
            text = {
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                    LocalTextStyle provides TextStyle(fontFamily = VazirmatnFontFamily)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        ReportCountRow("لیست‌های جدید", report.newGroups)
                        ReportCountRow("لیست‌های منطبق", report.reusedGroups)
                        Spacer(modifier = Modifier.height(2.dp))
                        ReportCountRow("آیتم‌های جدید", report.newItems)
                        ReportCountRow("آیتم‌های ردشده", report.skippedItems)
                        ReportCountRow("آیتم‌های جایگزین‌شده", report.replacedItems)
                        ReportCountRow("آیتم‌های تغییرنام‌یافته", report.renamedItems)
                        ReportCountRow("کپی‌های اخیر بازیابی‌شده", report.recentRestored)
                    }
                }
            },
            confirmButton = {
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                    LocalTextStyle provides TextStyle(fontFamily = VazirmatnFontFamily)
                ) {
                    Button(
                        onClick = { controller.restoreReport = null },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("clipboard_backup_result_ok")
                    ) {
                        Text("تایید")
                    }
                }
            }
        )
    }
}

@Composable
private fun ReportCountRow(label: String, count: Int) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = "\u2068$count\u2069",
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
