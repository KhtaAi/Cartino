package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.model.BankCard
import com.example.data.model.ClipboardGroup
import com.example.data.model.ClipboardItem
import com.example.data.model.DocumentGroup
import com.example.data.model.DocumentType
import com.example.data.model.GeneratedPasswordHistory
import com.example.data.model.IdentityDocument
import com.example.data.model.PasswordEntry
import com.example.data.model.PasswordGroup
import com.example.data.model.TaskItem
import com.example.data.model.TaskList
import com.example.data.model.VaultFile
import com.example.data.model.VaultGroup

class DocumentTypeConverter {
    @TypeConverter
    fun fromDocumentType(type: DocumentType): String = type.name

    @TypeConverter
    fun toDocumentType(value: String): DocumentType = runCatching { DocumentType.valueOf(value) }.getOrDefault(DocumentType.OTHER)
}

val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE bank_cards ADD COLUMN reminderMonthsBefore INTEGER NOT NULL DEFAULT 2")
        db.execSQL("ALTER TABLE identity_documents ADD COLUMN reminderMonthsBefore INTEGER NOT NULL DEFAULT 2")
    }
}

val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `password_groups` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `parentGroupId` TEXT, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `password_entries` (`id` TEXT NOT NULL, `groupId` TEXT, `title` TEXT NOT NULL, `username` TEXT NOT NULL, `password` TEXT NOT NULL, `website` TEXT NOT NULL, `notes` TEXT NOT NULL, `customFieldsJson` TEXT NOT NULL, `isFavorite` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `generated_password_history` (`id` TEXT NOT NULL, `password` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
        )
    }
}

val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE password_entries ADD COLUMN contentHash TEXT NOT NULL DEFAULT ''")
    }
}

val MIGRATION_6_7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE password_groups ADD COLUMN isFavorite INTEGER NOT NULL DEFAULT 0")
    }
}

val MIGRATION_7_8 = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `document_groups` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `parentGroupId` TEXT, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
        )
        db.execSQL("ALTER TABLE identity_documents ADD COLUMN groupId TEXT")
    }
}

val MIGRATION_8_9 = object : Migration(8, 9) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `vault_groups` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `parentGroupId` TEXT, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `vault_files` (`id` TEXT NOT NULL, `groupId` TEXT, `displayName` TEXT NOT NULL, `originalFileName` TEXT NOT NULL, `mimeType` TEXT NOT NULL, `sizeBytes` INTEGER NOT NULL, `sha256` TEXT NOT NULL, `storageName` TEXT NOT NULL, `encryptionVersion` INTEGER NOT NULL, `notes` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
        )
    }
}

val MIGRATION_9_10 = object : Migration(9, 10) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `task_lists` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `sortOrder` INTEGER NOT NULL DEFAULT 0, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `tasks` (`id` TEXT NOT NULL, `listId` TEXT NOT NULL, `parentTaskId` TEXT, `title` TEXT NOT NULL, `details` TEXT NOT NULL DEFAULT '', `dueDateJalali` TEXT NOT NULL DEFAULT '', `dueTimeMinutes` INTEGER, `completedAt` INTEGER, `sortOrder` INTEGER NOT NULL DEFAULT 0, `recurrenceType` INTEGER NOT NULL DEFAULT 0, `recurrenceInterval` INTEGER NOT NULL DEFAULT 1, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
        )
    }
}

val MIGRATION_10_11 = object : Migration(10, 11) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE tasks ADD COLUMN autoCleanMode INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE tasks ADD COLUMN autoCleanValue INTEGER NOT NULL DEFAULT 0")
    }
}

val MIGRATION_11_12 = object : Migration(11, 12) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `clipboard_groups` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `parentGroupId` TEXT, `isFavorite` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `clipboard_items` (`id` TEXT NOT NULL, `groupId` TEXT, `name` TEXT NOT NULL, `content` TEXT NOT NULL, `direction` INTEGER NOT NULL, `isSensitive` INTEGER NOT NULL, `isRecent` INTEGER NOT NULL, `contentHash` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
        )
    }
}

val MIGRATION_12_13 = object : Migration(12, 13) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE clipboard_items ADD COLUMN mimeType TEXT NOT NULL DEFAULT 'text/plain'")
        db.execSQL("ALTER TABLE clipboard_items ADD COLUMN storageName TEXT")
        db.execSQL("ALTER TABLE clipboard_items ADD COLUMN sizeBytes INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE clipboard_items ADD COLUMN sha256 TEXT NOT NULL DEFAULT ''")
    }
}

@Database(
    entities = [
        BankCard::class,
        IdentityDocument::class,
        DocumentGroup::class,
        PasswordGroup::class,
        PasswordEntry::class,
        GeneratedPasswordHistory::class,
        VaultGroup::class,
        VaultFile::class,
        TaskList::class,
        TaskItem::class,
        ClipboardGroup::class,
        ClipboardItem::class
    ],
    version = 13,
    exportSchema = false
)
@TypeConverters(DocumentTypeConverter::class)
abstract class CartinoDatabase : RoomDatabase() {
    abstract fun bankCardDao(): BankCardDao
    abstract fun identityDocumentDao(): IdentityDocumentDao
    abstract fun passwordDao(): PasswordDao
    abstract fun vaultDao(): VaultDao
    abstract fun taskDao(): TaskDao
    abstract fun clipboardDao(): ClipboardDao

    companion object {
        @Volatile
        private var INSTANCE: CartinoDatabase? = null

        fun getDatabase(context: Context): CartinoDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    CartinoDatabase::class.java,
                    "cartino_secure_db"
                )
                .addMigrations(
                    MIGRATION_3_4,
                    MIGRATION_4_5,
                    MIGRATION_5_6,
                    MIGRATION_6_7,
                    MIGRATION_7_8,
                    MIGRATION_8_9,
                    MIGRATION_9_10,
                    MIGRATION_10_11,
                    MIGRATION_11_12,
                    MIGRATION_12_13
                )
                .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
