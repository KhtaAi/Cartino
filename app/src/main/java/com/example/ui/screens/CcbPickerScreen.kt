package com.example.ui.screens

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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.data.model.ClipboardGroup
import com.example.data.model.ClipboardItem
import com.example.ui.CartinoViewModel
import com.example.util.TextPreprocessor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
fun CcbPickerScreen(
    viewModel: CartinoViewModel,
    isReadOnly: Boolean,
    onSelectPlainText: (String) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    sessionKey: Int = 0,
    decryptItem: suspend (String) -> ClipboardItem? = { itemId ->
        viewModel.getDecryptedClipboardItemById(itemId)
    },
    onCopyFallbackAndFinish: (String) -> Unit = { _ -> onCancel() },
    onImageItemUnsupported: () -> Unit = onCancel
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val groups by viewModel.allClipboardGroups.collectAsState()
    val permanentItems by viewModel.allClipboardPermanentItems.collectAsState()
    val recentItems by viewModel.recentClipboardItems.collectAsState()

    var currentGroupId by rememberSaveable(sessionKey) { mutableStateOf<String?>(null) }
    var searchQuery by rememberSaveable(sessionKey) { mutableStateOf("") }
    var isDecrypting by remember(sessionKey) { mutableStateOf(false) }

    val normalizedQuery = remember(searchQuery) { normalizeCcbSearchText(searchQuery) }
    val isSearchActive = searchQuery.isNotBlank() && normalizedQuery.isNotEmpty()

    val isRecentView = currentGroupId == CartinoViewModel.CLIPBOARD_VIRTUAL_RECENT_ID
    val currentGroup = remember(groups, currentGroupId, isRecentView) {
        if (currentGroupId == null || isRecentView) null else groups.firstOrNull { it.id == currentGroupId }
    }

    BackHandler {
        when {
            searchQuery.isNotEmpty() -> searchQuery = ""
            isRecentView -> currentGroupId = null
            currentGroupId != null -> currentGroupId = currentGroup?.parentGroupId
            else -> onCancel()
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

    val searchResults = remember(permanentItems, recentItems, isSearchActive, normalizedQuery) {
        if (!isSearchActive) {
            emptyList()
        } else {
            (permanentItems + recentItems)
                .distinctBy { it.id }
                .filter { item ->
                    val nameMatch = item.name.isNotBlank() &&
                        normalizeCcbSearchText(item.name).contains(normalizedQuery)
                    val contentMatch = !item.isSensitive &&
                        normalizeCcbSearchText(item.content).contains(normalizedQuery)
                    nameMatch || contentMatch
                }
        }
    }

    val handleItemClick: (ClipboardItem) -> Unit = { item ->
        if (item.isImage) {
            Toast.makeText(
                context,
                "این آیتم تصویری است؛ از منوی «نمایش» در خود Cartino برای مشاهده استفاده کنید",
                Toast.LENGTH_SHORT
            ).show()
            onImageItemUnsupported()
        } else if (!isDecrypting) {
            isDecrypting = true
            val clickSessionKey = sessionKey
            scope.launch {
                val decryptedItem = runCatching {
                    decryptItem(item.id)
                }.getOrNull()
                val plainContent = decryptedItem?.content.orEmpty()
                withContext(Dispatchers.Main) {
                    if (sessionKey != clickSessionKey) {
                        return@withContext
                    }
                    isDecrypting = false
                    if (decryptedItem?.isImage == true) {
                        Toast.makeText(
                            context,
                            "این آیتم تصویری است؛ از منوی «نمایش» در خود Cartino برای مشاهده استفاده کنید",
                            Toast.LENGTH_SHORT
                        ).show()
                        onImageItemUnsupported()
                    } else if (plainContent.isEmpty() || plainContent.startsWith("ENC:")) {
                        Toast.makeText(
                            context,
                            "خطا در رمزگشایی محتوای آیتم",
                            Toast.LENGTH_SHORT
                        ).show()
                    } else if (isReadOnly) {
                        onCopyFallbackAndFinish(plainContent)
                    } else {
                        onSelectPlainText(plainContent)
                    }
                }
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("ccb_picker_screen")
    ) {
        // Header with title and Close button
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "کلیپ‌بورد کارتینو",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag("ccb_header_title")
            )
            IconButton(
                onClick = onCancel,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("ccb_close_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "بستن",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.16f))

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 2.dp),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = "جستجو",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (searchQuery.isEmpty()) {
                        Text(
                            text = "جستجو در کلیپ‌بورد…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("ccb_search_input")
                    )
                }
                if (searchQuery.isNotEmpty()) {
                    IconButton(
                        onClick = { searchQuery = "" },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("ccb_search_clear")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "پاک کردن جستجو",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }

        if (isReadOnly) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 2.dp)
                    .testTag("ccb_readonly_banner"),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.35f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "فیلد مقصد فقط‌خواندنی است؛ آیتم انتخابی در کلیپ‌بورد کپی می‌شود",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }
        }

        if (!isSearchActive) {
            CcbBreadcrumbBar(
                breadcrumbGroups = breadcrumbGroups,
                isRecentView = isRecentView,
                onNavigateToGroup = { targetGroupId ->
                    currentGroupId = targetGroupId
                }
            )
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .testTag("ccb_list"),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 2.dp,
                bottom = 6.dp
            ),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (isSearchActive) {
                if (searchResults.isEmpty()) {
                    item(key = "ccb_search_empty") {
                        CcbEmptyStateCard(
                            title = "موردی مطابق جستجو یافت نشد",
                            subtitle = "عبارت دیگری را جستجو کنید یا جستجو را پاک کنید."
                        )
                    }
                } else {
                    items(items = searchResults, key = { "search_${it.id}" }) { item ->
                        CcbPickerItemRow(
                            item = item,
                            enabled = !isDecrypting,
                            onClick = { handleItemClick(item) }
                        )
                    }
                }
            } else if (isRecentView) {
                if (recentItems.isEmpty()) {
                    item(key = "ccb_recent_empty") {
                        CcbEmptyStateCard(
                            title = "کپی اخیری ثبت نشده است",
                            subtitle = "پس از کپی کردن متن در برنامه، موارد اخیر این‌جا نمایش داده می‌شوند."
                        )
                    }
                } else {
                    items(items = recentItems, key = { "recent_${it.id}" }) { item ->
                        CcbPickerItemRow(
                            item = item,
                            enabled = !isDecrypting,
                            onClick = { handleItemClick(item) }
                        )
                    }
                }
            } else {
                if (currentGroupId == null) {
                    item(key = "ccb_virtual_recent_row") {
                        CcbRecentVirtualRow(
                            recentCount = recentItems.size,
                            onClick = {
                                currentGroupId = CartinoViewModel.CLIPBOARD_VIRTUAL_RECENT_ID
                            }
                        )
                    }
                }

                items(items = childGroups, key = { "group_${it.id}" }) { group ->
                    val subGroupCount = groups.count { it.parentGroupId == group.id }
                    val itemCount = permanentItems.count { it.groupId == group.id }
                    CcbPickerGroupRow(
                        group = group,
                        subGroupCount = subGroupCount,
                        itemCount = itemCount,
                        onClick = { currentGroupId = group.id }
                    )
                }

                items(items = currentPermanentItems, key = { "item_${it.id}" }) { item ->
                    CcbPickerItemRow(
                        item = item,
                        enabled = !isDecrypting,
                        onClick = { handleItemClick(item) }
                    )
                }

                if (childGroups.isEmpty() && currentPermanentItems.isEmpty()) {
                    item(key = "ccb_level_empty") {
                        CcbEmptyStateCard(
                            title = if (currentGroupId == null) "کلیپ‌بورد خالی است" else "این لیست خالی است",
                            subtitle = if (currentGroupId == null) {
                                "در اپ کارتینو (تب امکانات ← کلیپ‌بورد) لیست یا آیتم بسازید."
                            } else {
                                "در این لیست هنوز آیتم یا زیرلیستی ذخیره نشده است."
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CcbBreadcrumbBar(
    breadcrumbGroups: List<ClipboardGroup>,
    isRecentView: Boolean,
    onNavigateToGroup: (String?) -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp)
            .testTag("ccb_breadcrumb_bar"),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onNavigateToGroup(null) }
                    .padding(horizontal = 8.dp, vertical = 6.dp)
                    .testTag("ccb_breadcrumb_root")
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
                        .testTag("ccb_breadcrumb_recent")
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
                            .testTag("ccb_breadcrumb_group_${group.id}")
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
private fun CcbRecentVirtualRow(
    recentCount: Int,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .testTag("ccb_recent_row"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                    modifier = Modifier.size(34.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.History,
                            contentDescription = "کپی‌های اخیر",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column {
                    Text(
                        text = "کپی‌های اخیر",
                        style = MaterialTheme.typography.titleSmall,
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
private fun CcbPickerGroupRow(
    group: ClipboardGroup,
    subGroupCount: Int,
    itemCount: Int,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .testTag("ccb_group_${group.id}"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                    modifier = Modifier.size(34.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Folder,
                            contentDescription = "لیست کلیپ‌بورد",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column {
                    Text(
                        text = group.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "\u2068${String.format(Locale.US, "%d", subGroupCount)}\u2069 زیرلیست • \u2068${String.format(Locale.US, "%d", itemCount)}\u2069 آیتم",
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
private fun CcbPickerItemRow(
    item: ClipboardItem,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val displayTitle = remember(item.name, item.content, item.isSensitive, item.isImage) {
        when {
            item.name.isNotBlank() -> item.name
            item.isImage && item.isSensitive -> "تصویر محرمانه"
            item.isImage -> "تصویر"
            item.isSensitive -> "آیتم محرمانه"
            else -> item.content.trim().lineSequence().firstOrNull()?.takeIf { it.isNotBlank() }
                ?: "آیتم کلیپ‌بورد"
        }
    }

    val previewText = remember(item.content, item.isSensitive, item.isImage) {
        when {
            item.isImage && item.isSensitive -> "تصویر محرمانه (نمایش در Cartino)"
            item.isImage -> "تصویر (نمایش در Cartino)"
            item.isSensitive -> "••••••••"
            else -> item.content.trim()
        }
    }

    val directionLabel = when (item.direction) {
        ClipboardItem.DIRECTION_RTL -> "\u2068RTL\u2069"
        ClipboardItem.DIRECTION_LTR -> "\u2068LTR\u2069"
        else -> "خودکار"
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .testTag("ccb_item_${item.id}"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.22f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.14f),
                modifier = Modifier.size(34.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (item.isImage) Icons.Default.Image else Icons.Default.ContentCopy,
                        contentDescription = if (item.isImage) "آیتم تصویر" else "انتخاب آیتم",
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = displayTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
                    ) {
                        Text(
                            text = directionLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }

                if (item.isImage || (previewText.isNotBlank() && (item.name.isNotBlank() || item.isSensitive))) {
                    Spacer(modifier = Modifier.height(3.dp))
                    val contentDirection = when {
                        item.isImage -> LayoutDirection.Rtl
                        item.direction == ClipboardItem.DIRECTION_RTL -> LayoutDirection.Rtl
                        item.direction == ClipboardItem.DIRECTION_LTR -> LayoutDirection.Ltr
                        else -> LocalLayoutDirection.current
                    }
                    CompositionLocalProvider(LocalLayoutDirection provides contentDirection) {
                        Text(
                            text = previewText,
                            style = MaterialTheme.typography.bodySmall.copy(
                                textDirection = when {
                                    item.isImage -> TextDirection.Rtl
                                    item.direction == ClipboardItem.DIRECTION_RTL -> TextDirection.Rtl
                                    item.direction == ClipboardItem.DIRECTION_LTR -> TextDirection.Ltr
                                    else -> TextDirection.Content
                                }
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CcbEmptyStateCard(
    title: String,
    subtitle: String
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .testTag("ccb_empty_state"),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = Icons.Default.ContentPaste,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(32.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

private fun normalizeCcbSearchText(text: String): String {
    if (text.isBlank()) return ""
    return TextPreprocessor.convertPersianArabicDigitsToEnglish(text)
        .replace('ي', 'ی')
        .replace('ك', 'ک')
        .replace('أ', 'ا')
        .replace('إ', 'ا')
        .replace('آ', 'ا')
        .replace('ۀ', 'ه')
        .replace('ة', 'ه')
        .replace("\u200c", "")
        .replace(" ", "")
        .replace("(", "")
        .replace(")", "")
        .replace("-", "")
        .lowercase(Locale.US)
}
