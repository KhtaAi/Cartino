package com.example.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.example.util.SecurityManager
import java.security.MessageDigest
import java.util.UUID

@Entity(tableName = "clipboard_items")
data class ClipboardItem(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val groupId: String? = null,
    val name: String = "",
    val content: String = "",
    val direction: Int = DIRECTION_AUTO,
    val isSensitive: Boolean = false,
    val isRecent: Boolean = false,
    val contentHash: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val mimeType: String = MIME_TYPE_TEXT_PLAIN,
    val storageName: String? = null,
    val sizeBytes: Long = 0L,
    val sha256: String = ""
) {
    val isImage: Boolean
        get() = mimeType.startsWith("image/", ignoreCase = true) && !storageName.isNullOrBlank()

    /**
     * Encrypts [content] using [SecurityManager.encryptField].
     * Already-encrypted values (prefixed with "ENC:") and blank strings are returned unchanged.
     */
    fun encrypted(): ClipboardItem = copy(
        content = SecurityManager.encryptField(content)
    )

    /**
     * Decrypts [content] using [SecurityManager.decryptField].
     */
    fun decrypted(): ClipboardItem = copy(
        content = SecurityManager.decryptField(content)
    )

    companion object {
        const val DIRECTION_AUTO = 0
        const val DIRECTION_RTL = 1
        const val DIRECTION_LTR = 2
        const val MIME_TYPE_TEXT_PLAIN = "text/plain"

        fun computeContentHash(plainContent: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val hashBytes = digest.digest(plainContent.toByteArray(Charsets.UTF_8))
            return hashBytes.joinToString("") { "%02x".format(it) }
        }
    }
}
