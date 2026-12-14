package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale

data class FeatureHubItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val iconTint: Color,
    val testTag: String,
    val onClick: () -> Unit
)

@Composable
fun FeaturesHubScreen(
    documentsCount: Int,
    vaultFilesCount: Int,
    clipboardItemsCount: Int = 0,
    onOpenDocuments: () -> Unit,
    onOpenVault: () -> Unit,
    onOpenClipboard: () -> Unit = {},
    modifier: Modifier = Modifier,
    extraItems: List<FeatureHubItem> = emptyList()
) {
    val documentsTint = MaterialTheme.colorScheme.secondary
    val vaultTint = MaterialTheme.colorScheme.primary
    val clipboardTint = MaterialTheme.colorScheme.tertiary

    val items = remember(
        documentsCount,
        vaultFilesCount,
        clipboardItemsCount,
        documentsTint,
        vaultTint,
        clipboardTint,
        extraItems,
        onOpenDocuments,
        onOpenVault,
        onOpenClipboard
    ) {
        listOf(
            FeatureHubItem(
                id = "documents",
                title = "مدارک",
                subtitle = "${String.format(Locale.US, "%d", documentsCount)} مدرک",
                icon = Icons.Default.Description,
                iconTint = documentsTint,
                testTag = "feature_card_documents",
                onClick = onOpenDocuments
            ),
            FeatureHubItem(
                id = "vault",
                title = "صندوق",
                subtitle = "${String.format(Locale.US, "%d", vaultFilesCount)} فایل",
                icon = Icons.Default.Inventory2,
                iconTint = vaultTint,
                testTag = "feature_card_vault",
                onClick = onOpenVault
            ),
            FeatureHubItem(
                id = "clipboard",
                title = "کلیپ‌بورد",
                subtitle = "\u2068${String.format(Locale.US, "%d", clipboardItemsCount)}\u2069 آیتم",
                icon = Icons.Default.ContentPaste,
                iconTint = clipboardTint,
                testTag = "feature_card_clipboard",
                onClick = onOpenClipboard
            )
        ) + extraItems
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("features_hub_list"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(items = items, key = { it.id }) { item ->
            FeatureHubCard(item = item)
        }
    }
}

@Composable
private fun FeatureHubCard(
    item: FeatureHubItem,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = item.onClick)
            .testTag(item.testTag),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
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
                    color = item.iconTint.copy(alpha = 0.16f),
                    modifier = Modifier.size(48.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = item.icon,
                            contentDescription = item.title,
                            tint = item.iconTint,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(14.dp))

                Column {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = item.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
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
