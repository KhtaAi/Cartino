package com.example.util

import com.example.data.model.ClipboardGroup
import com.example.data.model.ClipboardItem

data class ClipboardBackupGroup(
    val id: String,
    val name: String,
    val parentGroupId: String? = null,
    val isFavorite: Boolean = false,
    val createdAt: Long
) {
    fun toEntity(): ClipboardGroup = ClipboardGroup(
        id = id,
        name = name,
        parentGroupId = parentGroupId,
        isFavorite = isFavorite,
        createdAt = createdAt
    )

    companion object {
        fun fromEntity(entity: ClipboardGroup): ClipboardBackupGroup = ClipboardBackupGroup(
            id = entity.id,
            name = entity.name,
            parentGroupId = entity.parentGroupId,
            isFavorite = entity.isFavorite,
            createdAt = entity.createdAt
        )
    }
}

data class ClipboardBackupItem(
    val id: String,
    val groupId: String? = null,
    val name: String = "",
    val content: String = "",
    val direction: Int = ClipboardItem.DIRECTION_AUTO,
    val isSensitive: Boolean = false,
    val isRecent: Boolean = false,
    val contentHash: String = "",
    val createdAt: Long,
    val updatedAt: Long
) {
    companion object {
        fun fromDecryptedContent(
            entity: ClipboardItem,
            plainContent: String
        ): ClipboardBackupItem = ClipboardBackupItem(
            id = entity.id,
            groupId = entity.groupId,
            name = entity.name,
            content = plainContent,
            direction = entity.direction,
            isSensitive = entity.isSensitive,
            isRecent = entity.isRecent,
            contentHash = entity.contentHash.ifBlank { ClipboardItem.computeContentHash(plainContent) },
            createdAt = entity.createdAt,
            updatedAt = entity.updatedAt
        )
    }
}

data class ClipboardBackupPayload(
    val kind: String = KIND_CLIPBOARD_BACKUP,
    val version: Int = CURRENT_VERSION,
    val timestamp: Long = System.currentTimeMillis(),
    val includeRecent: Boolean = true,
    val groups: List<ClipboardBackupGroup> = emptyList(),
    val items: List<ClipboardBackupItem> = emptyList()
) {
    companion object {
        const val KIND_CLIPBOARD_BACKUP = "cartino_clipboard"
        const val CURRENT_VERSION = 1
    }
}
