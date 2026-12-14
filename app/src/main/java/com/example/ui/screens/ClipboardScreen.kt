package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.NoteAdd
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.ClipboardGroup
import com.example.data.model.ClipboardItem
import com.example.ui.CartinoViewModel
import com.example.ui.ClipboardReturnMode
import com.example.ui.components.AddClipboardListDialog
import com.example.ui.components.AddEditClipboardItemSheet
import com.example.ui.components.ClipboardGroupItem
import com.example.ui.components.ClipboardItemRow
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
    var itemToSavePermanent by remember { mutableStateOf<ClipboardItem?>(null) }

    LaunchedEffect(isRecentView) {
        if (isRecentView) {
            showFabSheet = false
            showAddGroupDialog = false
            showAddItemSheet = false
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
        scope.launch {
            val decrypted = viewModel.getDecryptedClipboardItemById(item.id) ?: item.decrypted()
            withContext(Dispatchers.Main) {
                itemToEdit = decrypted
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
                                onClick = { copyItemToClipboard(item) },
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
                                onSavePermanentClick = { itemToSavePermanent = item }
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
                            onClick = { copyItemToClipboard(item) },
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
                            onSavePermanentClick = null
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
}

@Composable
private fun ClipboardBreadcrumbBar(
    breadcrumbGroups: List<ClipboardGroup>,
    isRecentView: Boolean,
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
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 4.dp),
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
