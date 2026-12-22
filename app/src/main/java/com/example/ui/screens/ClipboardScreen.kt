package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.NoteAdd
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.model.ClipboardGroup
import com.example.data.model.ClipboardItem
import com.example.ui.CartinoViewModel
import com.example.ui.ClipboardReturnMode
import com.example.ui.components.AddClipboardListDialog
import com.example.ui.components.AddEditClipboardItemSheet
import com.example.ui.components.ClipboardGroupItem
import com.example.ui.components.ClipboardImageViewerDialog
import com.example.ui.components.ClipboardItemRow
import com.example.ui.components.cleanupSharedClipboardImageTempFiles
import com.example.ui.components.createTempShareClipboardImageUri
import com.example.ui.theme.VazirmatnFontFamily
import com.example.util.ClipboardAutoClearManager
import com.example.util.ClipboardCascadeStats
import com.example.util.ClipboardVaultManager
import com.example.util.findActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private data class ClipboardGroupTreeOption(
    val group: ClipboardGroup,
    val depth: Int
)

@Composable
fun ClipboardScreen(
    viewModel: CartinoViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val returnMode by viewModel.clipboardReturnMode.collectAsState()
    val onReturnToPreviousApp = remember(context) {
        {
            context.findActivity()?.moveTaskToBack(true)
            Unit
        }
    }

    ClipboardScreenContent(
        viewModel = viewModel,
        returnMode = returnMode,
        onReturnToPreviousApp = onReturnToPreviousApp,
        modifier = modifier
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ClipboardScreenContent(
    viewModel: CartinoViewModel,
    returnMode: ClipboardReturnMode,
    onReturnToPreviousApp: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentReturnMode by rememberUpdatedState(returnMode)
    val currentOnReturnToPreviousApp by rememberUpdatedState(onReturnToPreviousApp)

    val groups by viewModel.allClipboardGroups.collectAsState()
    val permanentItems by viewModel.allClipboardPermanentItems.collectAsState()
    val recentItems by viewModel.recentClipboardItems.collectAsState()
    val currentGroupId by viewModel.currentClipboardGroupId.collectAsState()
    val isFlagSecureEnabled by viewModel.isFlagSecureEnabled.collectAsState()

    val isRecentView = currentGroupId == CartinoViewModel.CLIPBOARD_VIRTUAL_RECENT_ID
    val currentGroup = remember(groups, currentGroupId, isRecentView) {
        if (currentGroupId == null || isRecentView) null else groups.firstOrNull { it.id == currentGroupId }
    }

    // Hoisted modal/sheet/dialog states
    var showFabSheet by remember { mutableStateOf(false) }
    var showAddGroupDialog by remember { mutableStateOf(false) }
    var groupToRename by remember { mutableStateOf<ClipboardGroup?>(null) }
    var groupToDelete by remember { mutableStateOf<ClipboardGroup?>(null) }
    var deleteCascadeStats by remember { mutableStateOf<ClipboardCascadeStats?>(null) }
    var showAddItemSheet by remember { mutableStateOf(false) }
    var itemToEdit by remember { mutableStateOf<ClipboardItem?>(null) }
    var itemToView by remember { mutableStateOf<ClipboardItem?>(null) }
    var itemToSavePermanent by remember { mutableStateOf<ClipboardItem?>(null) }
    var showRecentMenu by remember { mutableStateOf(false) }
    var showClearRecentConfirmDialog by remember { mutableStateOf(false) }

    LaunchedEffect(isRecentView) {
        if (isRecentView) {
            showFabSheet = false
            showAddGroupDialog = false
            showAddItemSheet = false
        } else {
            showRecentMenu = false
            showClearRecentConfirmDialog = false
        }
    }

    LaunchedEffect(groupToDelete?.id) {
        val target = groupToDelete
        if (target == null) {
            deleteCascadeStats = null
        } else {
            val subtreeIds = ClipboardVaultManager.collectGroupSubtreeIds(groups, target.id).toSet()
            val fallbackStats = ClipboardCascadeStats(
                groupCount = subtreeIds.size,
                itemCount = permanentItems.count { it.groupId in subtreeIds }
            )
            deleteCascadeStats = fallbackStats
            deleteCascadeStats = viewModel.countClipboardGroupCascadeStats(target.id)
        }
    }

    BackHandler(enabled = currentGroupId != null) {
        if (isRecentView) {
            viewModel.setCurrentClipboardGroupId(null)
        } else {
            viewModel.setCurrentClipboardGroupId(currentGroup?.parentGroupId)
        }
    }

    BackHandler(enabled = itemToView != null) {
        itemToView = null
    }

    val breadcrumbGroups = remember(groups, currentGroupId, isRecentView) {
        if (currentGroupId == null || isRecentView) {
            emptyList()
        } else {
            val groupMap = groups.associateBy { it.id }
            val chain = mutableListOf<ClipboardGroup>()
            val visited = mutableSetOf<String>()
            var cursorId: String? = currentGroupId
            while (cursorId != null && visited.add(cursorId)) {
                val grp = groupMap[cursorId] ?: break
                chain.add(grp)
                cursorId = grp.parentGroupId
            }
            chain.reversed()
        }
    }

    val childGroups = remember(groups, currentGroupId, isRecentView) {
        if (isRecentView) emptyList() else groups.filter { it.parentGroupId == currentGroupId }
    }

    val currentPermanentItems = remember(permanentItems, currentGroupId, isRecentView) {
        if (isRecentView) emptyList() else permanentItems.filter { it.groupId == currentGroupId }
    }

    val copyItemToClipboard: (ClipboardItem) -> Unit = { item ->
        scope.launch {
            val decryptedItem = viewModel.getDecryptedClipboardItemById(item.id) ?: item.decrypted()
            if (decryptedItem.isImage) return@launch
            val plainContent = decryptedItem.content
            if (plainContent.isNotEmpty()) {
                withContext(Dispatchers.Main) {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(
                        ClipData.newPlainText(
                            decryptedItem.name.ifBlank { "کلیپ‌بورد" },
                            plainContent
                        )
                    )
                    ClipboardAutoClearManager.onCopied(context, plainContent)
                    Toast.makeText(context, "در کلیپ‌بورد کپی شد", Toast.LENGTH_SHORT).show()
                    if (currentReturnMode == ClipboardReturnMode.ALWAYS) {
                        currentOnReturnToPreviousApp()
                    }
                }
            }
        }
    }

    val openItemForEdit: (ClipboardItem) -> Unit = { item ->
        if (!item.isImage) {
            scope.launch {
                val decrypted = viewModel.getDecryptedClipboardItemById(item.id) ?: item.decrypted()
                if (!decrypted.isImage) {
                    withContext(Dispatchers.Main) {
                        itemToEdit = decrypted
                    }
                }
            }
        }
    }

    val openItemForView: (ClipboardItem) -> Unit = { item ->
        scope.launch {
            val decrypted = viewModel.getDecryptedClipboardItemById(item.id) ?: item.decrypted()
            withContext(Dispatchers.Main) {
                itemToView = decrypted
            }
        }
    }

    val shareImageItem: (ClipboardItem) -> Unit = { item ->
        if (item.isImage) {
            scope.launch {
                val shareResult = withContext(Dispatchers.IO) {
                    runCatching {
                        val decrypted = viewModel.getDecryptedClipboardItemById(item.id) ?: item.decrypted()
                        check(decrypted.isImage)
                        val displayTitle = decrypted.name.ifBlank {
                            if (decrypted.isSensitive) "تصویر محرمانه" else "تصویر کلیپ‌بورد"
                        }
                        val uri = createTempShareClipboardImageUri(context, decrypted)
                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                            type = decrypted.mimeType.takeIf {
                                it.startsWith("image/", ignoreCase = true)
                            } ?: "image/*"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            clipData = ClipData.newRawUri(displayTitle, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        Intent.createChooser(sendIntent, "اشتراک‌گذاری از Cartino")
                    }
                }
                withContext(Dispatchers.Main) {
                    shareResult.onSuccess { chooserIntent ->
                        runCatching {
                            context.startActivity(chooserIntent)
                        }.onFailure {
                            cleanupSharedClipboardImageTempFiles(context)
                            Toast.makeText(
                                context,
                                "برنامه‌ای برای اشتراک‌گذاری تصویر یافت نشد",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }.onFailure { err ->
                        cleanupSharedClipboardImageTempFiles(context)
                        Toast.makeText(
                            context,
                            err.localizedMessage ?: "خطا در آماده‌سازی تصویر برای اشتراک‌گذاری",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = Color.Transparent,
        floatingActionButton = {
            if (!isRecentView) {
                FloatingActionButton(
                    onClick = { showFabSheet = true },
                    shape = CircleShape,
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier
                        .size(56.dp)
                        .testTag("clipboard_fab")
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "افزودن"
                    )
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            ClipboardBreadcrumbBar(
                breadcrumbGroups = breadcrumbGroups,
                isRecentView = isRecentView,
                recentCount = recentItems.size,
                showRecentMenu = showRecentMenu,
                onRecentMenuExpandedChange = { showRecentMenu = it },
                onClearAllRecentClick = {
                    showRecentMenu = false
                    showClearRecentConfirmDialog = true
                },
                onNavigateToGroup = { targetGroupId ->
                    viewModel.setCurrentClipboardGroupId(targetGroupId)
                }
            )

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("clipboard_list"),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 8.dp,
                    bottom = 96.dp
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (isRecentView) {
                    if (recentItems.isEmpty()) {
                        item(key = "recent_empty") {
                            ClipboardEmptyStateCard(
                                title = "کپی اخیری ثبت نشده است",
                                subtitle = "با کپی کردن متن در داخل برنامه، موارد اخیر این‌جا نمایش داده می‌شوند."
                            )
                        }
                    } else {
                        items(items = recentItems, key = { it.id }) { item ->
                            ClipboardItemRow(
                                item = item,
                                onClick = {
                                    if (item.isImage) openItemForView(item) else copyItemToClipboard(item)
                                },
                                onEditClick = { openItemForEdit(item) },
                                onDeleteClick = {
                                    viewModel.deleteClipboardItem(
                                        item = item,
                                        onSuccess = {
                                            Toast.makeText(context, "آیتم حذف شد", Toast.LENGTH_SHORT).show()
                                        },
                                        onError = { msg ->
                                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                        }
                                    )
                                },
                                onSavePermanentClick = { itemToSavePermanent = item },
                                onViewClick = { openItemForView(item) },
                                onShareClick = if (item.isImage) { { shareImageItem(item) } } else null
                            )
                        }
                    }
                } else {
                    if (currentGroupId == null) {
                        item(key = "virtual_recent_row") {
                            RecentClipboardVirtualRow(
                                recentCount = recentItems.size,
                                onClick = {
                                    viewModel.setCurrentClipboardGroupId(
                                        CartinoViewModel.CLIPBOARD_VIRTUAL_RECENT_ID
                                    )
                                }
                            )
                        }
                    }

                    items(items = childGroups, key = { "group_${it.id}" }) { group ->
                        val subGroupCount = groups.count { it.parentGroupId == group.id }
                        val itemCount = permanentItems.count { it.groupId == group.id }
                        ClipboardGroupItem(
                            group = group,
                            subGroupCount = subGroupCount,
                            itemCount = itemCount,
                            onClick = { viewModel.setCurrentClipboardGroupId(group.id) },
                            onRenameClick = { groupToRename = group },
                            onDeleteClick = { groupToDelete = group }
                        )
                    }

                    items(items = currentPermanentItems, key = { "item_${it.id}" }) { item ->
                        ClipboardItemRow(
                            item = item,
                            onClick = {
                                if (item.isImage) openItemForView(item) else copyItemToClipboard(item)
                            },
                            onEditClick = { openItemForEdit(item) },
                            onDeleteClick = {
                                viewModel.deleteClipboardItem(
                                    item = item,
                                    onSuccess = {
                                        Toast.makeText(context, "آیتم حذف شد", Toast.LENGTH_SHORT).show()
                                    },
                                    onError = { msg ->
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    }
                                )
                            },
                            onSavePermanentClick = null,
                            onViewClick = { openItemForView(item) },
                            onShareClick = if (item.isImage) { { shareImageItem(item) } } else null
                        )
                    }

                    if (childGroups.isEmpty() && currentPermanentItems.isEmpty()) {
                        item(key = "level_empty") {
                            ClipboardEmptyStateCard(
                                title = if (currentGroupId == null) "هنوز لیست یا آیتمی ندارید" else "این لیست خالی است",
                                subtitle = "برای ساخت لیست یا آیتم جدید از دکمه + پایین استفاده کنید."
                            )
                        }
                    }
                }
            }
        }
    }

    // FAB Selection Modal Sheet (with built-in scrim)
    if (showFabSheet && !isRecentView) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showFabSheet = false },
            sheetState = sheetState,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            dragHandle = { BottomSheetDefaults.DragHandle() }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable {
                            showFabSheet = false
                            showAddGroupDialog = true
                        }
                        .testTag("clipboard_fab_new_list")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CreateNewFolder,
                            contentDescription = "لیست جدید",
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "لیست جدید",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable {
                            showFabSheet = false
                            showAddItemSheet = true
                        }
                        .testTag("clipboard_fab_new_item")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.NoteAdd,
                            contentDescription = "آیتم کلیپ‌بورد جدید",
                            tint = MaterialTheme.colorScheme.secondary
                        )
                        Text(
                            text = "آیتم کلیپ‌بورد جدید",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }

    // Add New List Dialog
    if (showAddGroupDialog && !isRecentView) {
        AddClipboardListDialog(
            parentGroupId = currentGroupId,
            existingGroups = groups,
            initialGroup = null,
            onDismiss = { showAddGroupDialog = false },
            onSave = { trimmedName ->
                viewModel.addOrUpdateClipboardGroup(
                    group = ClipboardGroup(
                        name = trimmedName,
                        parentGroupId = currentGroupId
                    ),
                    onSuccess = {
                        showAddGroupDialog = false
                        Toast.makeText(context, "لیست ذخیره شد", Toast.LENGTH_SHORT).show()
                    },
                    onError = { msg ->
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                )
            }
        )
    }

    // Fullscreen Item Content Viewer (Text vs Image)
    itemToView?.let { target ->
        if (target.isImage) {
            ClipboardImageViewerDialog(
                item = target,
                isGlobalFlagSecureEnabled = isFlagSecureEnabled,
                onDismiss = { itemToView = null }
            )
        } else {
            ClipboardItemViewerDialog(
                item = target,
                onDirectionChange = { newDirection ->
                    if (newDirection != target.direction) {
                        itemToView = target.copy(direction = newDirection)
                        viewModel.updateClipboardItemDirection(target.id, newDirection)
                    }
                },
                onCopyClick = { copyItemToClipboard(target) },
                onDismiss = { itemToView = null }
            )
        }
    }

    // Rename List Dialog
    groupToRename?.let { target ->
        AddClipboardListDialog(
            parentGroupId = target.parentGroupId,
            existingGroups = groups,
            initialGroup = target,
            onDismiss = { groupToRename = null },
            onSave = { trimmedName ->
                viewModel.addOrUpdateClipboardGroup(
                    group = target.copy(name = trimmedName),
                    onSuccess = {
                        groupToRename = null
                        Toast.makeText(context, "نام لیست تغییر یافت", Toast.LENGTH_SHORT).show()
                    },
                    onError = { msg ->
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                )
            }
        )
    }

    // Add New Item Sheet
    if (showAddItemSheet && !isRecentView) {
        AddEditClipboardItemSheet(
            initialItem = null,
            onDismiss = { showAddItemSheet = false },
            onSave = { name, content, direction ->
                viewModel.saveClipboardItem(
                    name = name,
                    content = content,
                    direction = direction,
                    isSensitive = false,
                    groupId = currentGroupId,
                    editingItem = null,
                    onSuccess = {
                        showAddItemSheet = false
                        Toast.makeText(context, "آیتم کلیپ‌بورد ذخیره شد", Toast.LENGTH_SHORT).show()
                    },
                    onError = { msg ->
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                )
            }
        )
    }

    // Edit Existing Item Sheet
    itemToEdit?.let { target ->
        if (!target.isImage) {
            AddEditClipboardItemSheet(
                initialItem = target,
                onDismiss = { itemToEdit = null },
                onSave = { name, content, direction ->
                    viewModel.saveClipboardItem(
                        name = name,
                        content = content,
                        direction = direction,
                        isSensitive = target.isSensitive,
                        groupId = target.groupId,
                        editingItem = target,
                        onSuccess = {
                            itemToEdit = null
                            Toast.makeText(context, "تغییرات آیتم ذخیره شد", Toast.LENGTH_SHORT).show()
                        },
                        onError = { msg ->
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    )
                }
            )
        }
    }

    // Save Recent Item to Permanent Group Picker
    itemToSavePermanent?.let { target ->
        ClipboardGroupPickerDialog(
            groups = groups,
            onDismiss = { itemToSavePermanent = null },
            onSelectGroup = { selectedGroupId ->
                viewModel.saveRecentClipboardItemToGroup(
                    itemId = target.id,
                    groupId = selectedGroupId,
                    onSuccess = {
                        itemToSavePermanent = null
                        Toast.makeText(context, "آیتم در لیست ذخیره شد", Toast.LENGTH_SHORT).show()
                    },
                    onError = { msg ->
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                )
            }
        )
    }

    // Cascade Group Delete Confirmation Dialog
    groupToDelete?.let { target ->
        val stats = deleteCascadeStats ?: ClipboardCascadeStats(groupCount = 1, itemCount = 0)
        AlertDialog(
            onDismissRequest = { groupToDelete = null },
            modifier = Modifier.testTag("clipboard_delete_confirm_dialog"),
            icon = {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = {
                Text(
                    text = "حذف لیست «${target.name}»",
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "با حذف این لیست، \u2068${String.format(Locale.US, "%d", stats.groupCount)}\u2069 لیست و \u2068${String.format(Locale.US, "%d", stats.itemCount)}\u2069 آیتم حذف خواهند شد. آیا مطمئن هستید؟",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteClipboardGroupCascade(
                            group = target,
                            onSuccess = { result ->
                                groupToDelete = null
                                Toast.makeText(
                                    context,
                                    "\u2068${String.format(Locale.US, "%d", result.deletedGroupCount)}\u2069 لیست و \u2068${String.format(Locale.US, "%d", result.deletedItemCount)}\u2069 آیتم حذف شدند",
                                    Toast.LENGTH_SHORT
                                ).show()
                            },
                            onError = { msg ->
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        )
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("clipboard_delete_confirm")
                ) {
                    Text("حذف")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { groupToDelete = null },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("clipboard_delete_cancel")
                ) {
                    Text("انصراف")
                }
            }
        )
    }

    // Clear All Recent Confirmation Dialog
    if (showClearRecentConfirmDialog && isRecentView) {
        val currentRecentCount = recentItems.size
        AlertDialog(
            onDismissRequest = { showClearRecentConfirmDialog = false },
            modifier = Modifier.testTag("clipboard_recent_clear_confirm_dialog"),
            icon = {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = {
                Text(
                    text = "حذف همه کپی‌های اخیر",
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "آیا از حذف همه \u2068${String.format(Locale.US, "%d", currentRecentCount)}\u2069 مورد کپی اخیر (متن و تصویر) و فایل‌های رسانه آن‌ها مطمئن هستید؟ آیتم‌های دائمی دست‌نخورده باقی می‌مانند.",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.clearAllRecentClipboardItems(
                            onSuccess = { deletedCount ->
                                showClearRecentConfirmDialog = false
                                Toast.makeText(
                                    context,
                                    "\u2068${String.format(Locale.US, "%d", deletedCount)}\u2069 مورد کپی اخیر حذف شد",
                                    Toast.LENGTH_SHORT
                                ).show()
                            },
                            onError = { msg ->
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        )
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("clipboard_recent_clear_confirm")
                ) {
                    Text("حذف همه")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showClearRecentConfirmDialog = false },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("clipboard_recent_clear_cancel")
                ) {
                    Text("انصراف")
                }
            }
        )
    }
}

@Composable
private fun ClipboardBreadcrumbBar(
    breadcrumbGroups: List<ClipboardGroup>,
    isRecentView: Boolean,
    recentCount: Int,
    showRecentMenu: Boolean,
    onRecentMenuExpandedChange: (Boolean) -> Unit,
    onClearAllRecentClick: () -> Unit,
    onNavigateToGroup: (String?) -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .testTag("clipboard_breadcrumb"),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onNavigateToGroup(null) }
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                        .testTag("clipboard_breadcrumb_root")
                ) {
                    Icon(
                        imageVector = Icons.Default.Home,
                        contentDescription = "ریشه",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "ریشه",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (breadcrumbGroups.isEmpty() && !isRecentView) FontWeight.Bold else FontWeight.Medium,
                        color = if (breadcrumbGroups.isEmpty() && !isRecentView) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }

                if (isRecentView) {
                    Icon(
                        imageVector = Icons.Default.ChevronLeft,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "کپی‌های اخیر",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                            .testTag("clipboard_breadcrumb_recent")
                    )
                } else {
                    breadcrumbGroups.forEachIndexed { index, group ->
                        val isLast = index == breadcrumbGroups.lastIndex
                        Icon(
                            imageVector = Icons.Default.ChevronLeft,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onNavigateToGroup(group.id) }
                                .padding(horizontal = 8.dp, vertical = 6.dp)
                                .testTag("clipboard_breadcrumb_group_${group.id}")
                        ) {
                            Text(
                                text = group.name,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (isLast) FontWeight.Bold else FontWeight.Medium,
                                color = if (isLast) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            if (isRecentView) {
                Box {
                    IconButton(
                        onClick = { onRecentMenuExpandedChange(true) },
                        modifier = Modifier.testTag("clipboard_recent_menu")
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = "منوی کپی‌های اخیر",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp)
                        )
                    }

                    DropdownMenu(
                        expanded = showRecentMenu,
                        onDismissRequest = { onRecentMenuExpandedChange(false) }
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "حذف همه کپی‌های اخیر",
                                    color = if (recentCount > 0) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = null,
                                    tint = if (recentCount > 0) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.size(20.dp)
                                )
                            },
                            enabled = recentCount > 0,
                            onClick = onClearAllRecentClick,
                            modifier = Modifier.testTag("clipboard_recent_clear_all")
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentClipboardVirtualRow(
    recentCount: Int,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .testTag("clipboard_recent_row"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                    modifier = Modifier.size(44.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.History,
                            contentDescription = "کپی‌های اخیر",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(14.dp))

                Column {
                    Text(
                        text = "کپی‌های اخیر",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "\u2068${String.format(Locale.US, "%d", recentCount)}\u2069 مورد",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ClipboardEmptyStateCard(
    title: String,
    subtitle: String
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.ContentPaste,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(36.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ClipboardGroupPickerDialog(
    groups: List<ClipboardGroup>,
    onDismiss: () -> Unit,
    onSelectGroup: (String?) -> Unit
) {
    val treeOptions = remember(groups) {
        val childrenByParent = groups.groupBy { it.parentGroupId }
        val result = mutableListOf<ClipboardGroupTreeOption>()
        val visited = mutableSetOf<String>()

        fun dfs(parentId: String?, depth: Int) {
            val children = childrenByParent[parentId].orEmpty()
            for (child in children) {
                if (!visited.add(child.id)) continue
                result.add(ClipboardGroupTreeOption(group = child, depth = depth))
                dfs(child.id, depth + 1)
            }
        }
        dfs(null, 0)
        // Include any orphan nodes safely
        groups.filter { it.id !in visited }.forEach { orphan ->
            result.add(ClipboardGroupTreeOption(group = orphan, depth = 0))
        }
        result
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("clipboard_group_picker_dialog"),
        title = {
            Text(
                text = "انتخاب لیست مقصد",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSelectGroup(null) }
                        .testTag("clipboard_pick_group_root")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Home,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "ریشه (بدون لیست)",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                treeOptions.forEach { option ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelectGroup(option.group.id) }
                            .testTag("clipboard_pick_group_${option.group.id}")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = (12 + option.depth * 16).dp,
                                    end = 12.dp,
                                    top = 10.dp,
                                    bottom = 10.dp
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Folder,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = option.group.name,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("انصراف")
            }
        }
    )
}

@Composable
private fun ClipboardItemViewerDialog(
    item: ClipboardItem,
    onDirectionChange: (Int) -> Unit,
    onCopyClick: () -> Unit,
    onDismiss: () -> Unit
) {
    val displayTitle = remember(item.name, item.content, item.isSensitive) {
        when {
            item.name.isNotBlank() -> item.name
            item.isSensitive -> "آیتم محرمانه"
            else -> item.content.trim().lineSequence().firstOrNull()?.takeIf { it.isNotBlank() } ?: "آیتم کلیپ‌بورد"
        }
    }

    val directionLabel = when (item.direction) {
        ClipboardItem.DIRECTION_RTL -> "\u2068RTL\u2069"
        ClipboardItem.DIRECTION_LTR -> "\u2068LTR\u2069"
        else -> "خودکار"
    }

    val contentLayoutDirection = remember(item.direction, item.content) {
        when (item.direction) {
            ClipboardItem.DIRECTION_RTL -> LayoutDirection.Rtl
            ClipboardItem.DIRECTION_LTR -> LayoutDirection.Ltr
            else -> detectAutoLayoutDirection(item.content)
        }
    }

    val contentTextDirection = when (item.direction) {
        ClipboardItem.DIRECTION_RTL -> TextDirection.Rtl
        ClipboardItem.DIRECTION_LTR -> TextDirection.Ltr
        else -> TextDirection.Content
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false
        )
    ) {
        CompositionLocalProvider(
            LocalLayoutDirection provides LayoutDirection.Rtl,
            LocalTextStyle provides TextStyle(fontFamily = VazirmatnFontFamily)
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("clipboard_viewer_dialog"),
                color = MaterialTheme.colorScheme.background
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .safeDrawingPadding()
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        tonalElevation = 1.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = displayTitle,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("clipboard_viewer_title")
                            )
                            IconButton(
                                onClick = onDismiss,
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("clipboard_viewer_close")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "بستن",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.16f))

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                                modifier = Modifier.testTag("clipboard_viewer_direction_chip")
                            ) {
                                Text(
                                    text = "جهت: $directionLabel",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            ) {
                                Text(
                                    text = "\u2068${String.format(Locale.US, "%d", item.content.length)}\u2069 کاراکتر",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ViewerDirectionOptionPill(
                                label = "خودکار",
                                selected = item.direction == ClipboardItem.DIRECTION_AUTO,
                                onClick = { onDirectionChange(ClipboardItem.DIRECTION_AUTO) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("clipboard_viewer_direction_auto")
                            )
                            ViewerDirectionOptionPill(
                                label = "\u2068RTL\u2069",
                                selected = item.direction == ClipboardItem.DIRECTION_RTL,
                                onClick = { onDirectionChange(ClipboardItem.DIRECTION_RTL) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("clipboard_viewer_direction_rtl")
                            )
                            ViewerDirectionOptionPill(
                                label = "\u2068LTR\u2069",
                                selected = item.direction == ClipboardItem.DIRECTION_LTR,
                                onClick = { onDirectionChange(ClipboardItem.DIRECTION_LTR) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("clipboard_viewer_direction_ltr")
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(
                                1.dp,
                                MaterialTheme.colorScheme.outline.copy(alpha = 0.22f)
                            ),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .padding(16.dp)
                            ) {
                                CompositionLocalProvider(
                                    LocalLayoutDirection provides contentLayoutDirection
                                ) {
                                    SelectionContainer {
                                        Text(
                                            text = item.content,
                                            style = MaterialTheme.typography.bodyLarge.copy(
                                                fontFamily = VazirmatnFontFamily,
                                                textDirection = contentTextDirection
                                            ),
                                            color = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("clipboard_viewer_content")
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        tonalElevation = 1.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.16f))
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp)
                            ) {
                                Button(
                                    onClick = onCopyClick,
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.primary
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("clipboard_viewer_copy")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ContentCopy,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "کپی",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ViewerDirectionOptionPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        },
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
            }
        ),
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
    }
}

private fun detectAutoLayoutDirection(content: String): LayoutDirection {
    for (ch in content) {
        when (Character.getDirectionality(ch)) {
            Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return LayoutDirection.Ltr
            Character.DIRECTIONALITY_RIGHT_TO_LEFT,
            Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return LayoutDirection.Rtl
        }
    }
    return LayoutDirection.Rtl
}
