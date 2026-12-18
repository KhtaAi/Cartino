package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CartinoDatabase
import com.example.data.local.MIGRATION_10_11
import com.example.data.local.MIGRATION_11_12
import com.example.data.local.MIGRATION_12_13
import com.example.data.local.MIGRATION_3_4
import com.example.data.local.MIGRATION_4_5
import com.example.data.local.MIGRATION_5_6
import com.example.data.local.MIGRATION_6_7
import com.example.data.local.MIGRATION_7_8
import com.example.data.local.MIGRATION_8_9
import com.example.data.local.MIGRATION_9_10
import com.example.data.model.ClipboardGroup
import com.example.data.model.ClipboardItem
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ClipboardMigrationTest {

    private lateinit var context: Context
    private val testDbName = "test_migration_11_12.db"

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(testDbName)
    }

    @After
    fun tearDown() {
        context.deleteDatabase(testDbName)
    }

    @Test
    fun migration_11_to_12_createsClipboardTables_andPreservesAllExistingData() = runBlocking {
        // 1. Create genuine version-11 SQLite database with all v11 tables and seeded rows
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(testDbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(11) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `bank_cards` (`id` TEXT NOT NULL, `cardNumber` TEXT NOT NULL, `bankName` TEXT NOT NULL, `bankCode` TEXT NOT NULL, `cardHolderName` TEXT NOT NULL, `iban` TEXT NOT NULL, `expiryYear` TEXT NOT NULL, `expiryMonth` TEXT NOT NULL, `cvv2` TEXT NOT NULL, `colorStartHex` TEXT NOT NULL, `colorEndHex` TEXT NOT NULL, `accountNumber` TEXT NOT NULL, `notes` TEXT NOT NULL, `customFieldsJson` TEXT NOT NULL, `isFavorite` INTEGER NOT NULL, `reminderMonthsBefore` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `identity_documents` (`id` TEXT NOT NULL, `groupId` TEXT, `title` TEXT NOT NULL, `docType` TEXT NOT NULL, `nationalCode` TEXT NOT NULL, `documentNumber` TEXT NOT NULL, `issueDate` TEXT NOT NULL, `expiryDate` TEXT NOT NULL, `imagePathFront` TEXT, `imagePathBack` TEXT, `notes` TEXT NOT NULL, `customFieldsJson` TEXT NOT NULL, `fieldPlacementsJson` TEXT NOT NULL, `reminderMonthsBefore` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `document_groups` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `parentGroupId` TEXT, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `password_groups` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `parentGroupId` TEXT, `isFavorite` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `password_entries` (`id` TEXT NOT NULL, `groupId` TEXT, `title` TEXT NOT NULL, `username` TEXT NOT NULL, `password` TEXT NOT NULL, `website` TEXT NOT NULL, `notes` TEXT NOT NULL, `customFieldsJson` TEXT NOT NULL, `isFavorite` INTEGER NOT NULL, `contentHash` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `generated_password_history` (`id` TEXT NOT NULL, `password` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `vault_groups` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `parentGroupId` TEXT, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `vault_files` (`id` TEXT NOT NULL, `groupId` TEXT, `displayName` TEXT NOT NULL, `originalFileName` TEXT NOT NULL, `mimeType` TEXT NOT NULL, `sizeBytes` INTEGER NOT NULL, `sha256` TEXT NOT NULL, `storageName` TEXT NOT NULL, `encryptionVersion` INTEGER NOT NULL, `notes` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `task_lists` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `sortOrder` INTEGER NOT NULL DEFAULT 0, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `tasks` (`id` TEXT NOT NULL, `listId` TEXT NOT NULL, `parentTaskId` TEXT, `title` TEXT NOT NULL, `details` TEXT NOT NULL DEFAULT '', `dueDateJalali` TEXT NOT NULL DEFAULT '', `dueTimeMinutes` INTEGER, `completedAt` INTEGER, `sortOrder` INTEGER NOT NULL DEFAULT 0, `recurrenceType` INTEGER NOT NULL DEFAULT 0, `recurrenceInterval` INTEGER NOT NULL DEFAULT 1, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `autoCleanMode` INTEGER NOT NULL DEFAULT 0, `autoCleanValue` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))"
                        )

                        // Seed sentinel v11 rows across all tables
                        db.execSQL(
                            "INSERT INTO `bank_cards` VALUES ('card-v11', '6037991122334455', 'ملی', '017', 'رضا محمدی', 'IR1234', '1408', '05', '123', '#000000', '#111111', '9988', '', '', 1, 2, 1000)"
                        )
                        db.execSQL(
                            "INSERT INTO `document_groups` VALUES ('doc-grp-v11', 'شخصی', NULL, 1000)"
                        )
                        db.execSQL(
                            "INSERT INTO `identity_documents` VALUES ('doc-v11', 'doc-grp-v11', 'کارت ملی', 'NATIONAL_CARD', '0011223344', 'A123', '1400/01/01', '1407/01/01', NULL, NULL, '', '[]', '{}', 2, 1000)"
                        )
                        db.execSQL(
                            "INSERT INTO `password_groups` VALUES ('pwd-grp-v11', 'ایمیل', NULL, 1, 1000)"
                        )
                        db.execSQL(
                            "INSERT INTO `password_entries` VALUES ('pwd-v11', 'pwd-grp-v11', 'Gmail', 'user', 'secret', 'gmail.com', '', '[]', 1, 'hash1', 1000, 2000)"
                        )
                        db.execSQL(
                            "INSERT INTO `generated_password_history` VALUES ('gph-v11', 'ENC:abc', 1000)"
                        )
                        db.execSQL(
                            "INSERT INTO `vault_groups` VALUES ('vg-v11', 'اسناد مالی', NULL, 1000)"
                        )
                        db.execSQL(
                            "INSERT INTO `vault_files` VALUES ('vf-v11', 'vg-v11', 'سند', 'doc.pdf', 'application/pdf', 1024, 'abcd', 'vf-v11.vault', 1, '', 1000, 1000)"
                        )
                        db.execSQL(
                            "INSERT INTO `task_lists` VALUES ('tl-v11', 'کارها', 0, 1000)"
                        )
                        db.execSQL(
                            "INSERT INTO `tasks` VALUES ('t-v11', 'tl-v11', NULL, 'پیگیری قبض', 'توضیح', '1405/09/10', 540, NULL, 0, 1, 1, 1000, 1500, 1, 5)"
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build()
        )
        helper.writableDatabase.close()

        // 2. Open with Room at version 12 (strict Room schema validation)
        val db = Room.databaseBuilder(context, CartinoDatabase::class.java, testDbName)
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
            .allowMainThreadQueries()
            .build()

        try {
            // 3. Assert all v11 data survived untouched
            val card = db.bankCardDao().getCardById("card-v11")
            assertNotNull(card)
            assertEquals("ملی", card?.bankName)

            val docGroup = db.identityDocumentDao().getGroupById("doc-grp-v11")
            assertNotNull(docGroup)
            assertEquals("شخصی", docGroup?.name)

            val doc = db.identityDocumentDao().getDocumentById("doc-v11")
            assertNotNull(doc)
            assertEquals("کارت ملی", doc?.title)

            val pwdGroup = db.passwordDao().getGroupById("pwd-grp-v11")
            assertNotNull(pwdGroup)
            assertTrue(pwdGroup!!.isFavorite)

            val pwdEntry = db.passwordDao().getEntryById("pwd-v11")
            assertNotNull(pwdEntry)
            assertEquals("Gmail", pwdEntry?.title)

            val genHistory = db.passwordDao().getHistoryById("gph-v11")
            assertNotNull(genHistory)
            assertEquals("ENC:abc", genHistory?.password)

            val vaultGroup = db.vaultDao().getGroupById("vg-v11")
            assertNotNull(vaultGroup)
            assertEquals("اسناد مالی", vaultGroup?.name)

            val vaultFile = db.vaultDao().getFileById("vf-v11")
            assertNotNull(vaultFile)
            assertEquals("سند", vaultFile?.displayName)

            val taskList = db.taskDao().getTaskListById("tl-v11")
            assertNotNull(taskList)
            assertEquals("کارها", taskList?.name)

            val task = db.taskDao().getTaskById("t-v11")
            assertNotNull(task)
            assertEquals("پیگیری قبض", task?.title)
            assertEquals(1, task?.autoCleanMode)
            assertEquals(5, task?.autoCleanValue)

            // 4. Verify new clipboard_groups & clipboard_items tables pass Room validation and work
            val clipboardDao = db.clipboardDao()
            assertEquals(0, clipboardDao.countRecentItems())
            assertTrue(clipboardDao.getAllGroupsList().isEmpty())

            val group = ClipboardGroup(
                id = "cg-1",
                name = "حساب‌ها",
                parentGroupId = null,
                isFavorite = true,
                createdAt = 5000L
            )
            clipboardDao.insertGroup(group)
            assertEquals("حساب‌ها", clipboardDao.getGroupById("cg-1")?.name)

            val item = ClipboardItem(
                id = "ci-1",
                groupId = "cg-1",
                name = "شبا اصلی",
                content = "ENC:test",
                direction = ClipboardItem.DIRECTION_LTR,
                isSensitive = true,
                isRecent = false,
                contentHash = "hash-ci-1",
                createdAt = 5000L,
                updatedAt = 5000L
            )
            clipboardDao.insertItem(item)
            val loadedItem = clipboardDao.getItemById("ci-1")
            assertNotNull(loadedItem)
            assertEquals("cg-1", loadedItem?.groupId)
            assertEquals(ClipboardItem.DIRECTION_LTR, loadedItem?.direction)
            assertTrue(loadedItem!!.isSensitive)
            assertNull(clipboardDao.findRecentByHash("hash-ci-1"))
        } finally {
            db.close()
        }
    }

    @Test
    fun migration_11_to_12_directExecution_isIdempotentAndPreservesExistingTables() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(testDbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(11) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `task_lists` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `sortOrder` INTEGER NOT NULL DEFAULT 0, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                        )
                        db.execSQL("INSERT INTO `task_lists` VALUES ('tl-1', 'روزانه', 0, 500)")
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build()
        )
        val sqliteDb = helper.writableDatabase
        try {
            MIGRATION_11_12.migrate(sqliteDb)
            MIGRATION_11_12.migrate(sqliteDb)

            sqliteDb.query("SELECT id, name FROM task_lists WHERE id = 'tl-1'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("روزانه", cursor.getString(1))
            }
            sqliteDb.query(
                "SELECT name FROM sqlite_master WHERE type='table' AND name IN ('clipboard_groups', 'clipboard_items')"
            ).use { cursor ->
                assertEquals(2, cursor.count)
            }
        } finally {
            sqliteDb.close()
        }
    }

    @Test
    fun migration_12_to_13_addsMediaColumns_preservesTextRows_andQueriesStorageNames() = runBlocking {
        val v12DbName = "test_migration_12_13.db"
        context.deleteDatabase(v12DbName)

        // 1. Create genuine version-12 SQLite database with seeded v12 clipboard rows
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(v12DbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(12) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `bank_cards` (`id` TEXT NOT NULL, `cardNumber` TEXT NOT NULL, `bankName` TEXT NOT NULL, `bankCode` TEXT NOT NULL, `cardHolderName` TEXT NOT NULL, `iban` TEXT NOT NULL, `expiryYear` TEXT NOT NULL, `expiryMonth` TEXT NOT NULL, `cvv2` TEXT NOT NULL, `colorStartHex` TEXT NOT NULL, `colorEndHex` TEXT NOT NULL, `accountNumber` TEXT NOT NULL, `notes` TEXT NOT NULL, `customFieldsJson` TEXT NOT NULL, `isFavorite` INTEGER NOT NULL, `reminderMonthsBefore` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `identity_documents` (`id` TEXT NOT NULL, `groupId` TEXT, `title` TEXT NOT NULL, `docType` TEXT NOT NULL, `nationalCode` TEXT NOT NULL, `documentNumber` TEXT NOT NULL, `issueDate` TEXT NOT NULL, `expiryDate` TEXT NOT NULL, `imagePathFront` TEXT, `imagePathBack` TEXT, `notes` TEXT NOT NULL, `customFieldsJson` TEXT NOT NULL, `fieldPlacementsJson` TEXT NOT NULL, `reminderMonthsBefore` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `document_groups` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `parentGroupId` TEXT, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `password_groups` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `parentGroupId` TEXT, `isFavorite` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `password_entries` (`id` TEXT NOT NULL, `groupId` TEXT, `title` TEXT NOT NULL, `username` TEXT NOT NULL, `password` TEXT NOT NULL, `website` TEXT NOT NULL, `notes` TEXT NOT NULL, `customFieldsJson` TEXT NOT NULL, `isFavorite` INTEGER NOT NULL, `contentHash` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `generated_password_history` (`id` TEXT NOT NULL, `password` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `vault_groups` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `parentGroupId` TEXT, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `vault_files` (`id` TEXT NOT NULL, `groupId` TEXT, `displayName` TEXT NOT NULL, `originalFileName` TEXT NOT NULL, `mimeType` TEXT NOT NULL, `sizeBytes` INTEGER NOT NULL, `sha256` TEXT NOT NULL, `storageName` TEXT NOT NULL, `encryptionVersion` INTEGER NOT NULL, `notes` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `task_lists` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `sortOrder` INTEGER NOT NULL DEFAULT 0, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `tasks` (`id` TEXT NOT NULL, `listId` TEXT NOT NULL, `parentTaskId` TEXT, `title` TEXT NOT NULL, `details` TEXT NOT NULL DEFAULT '', `dueDateJalali` TEXT NOT NULL DEFAULT '', `dueTimeMinutes` INTEGER, `completedAt` INTEGER, `sortOrder` INTEGER NOT NULL DEFAULT 0, `recurrenceType` INTEGER NOT NULL DEFAULT 0, `recurrenceInterval` INTEGER NOT NULL DEFAULT 1, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `autoCleanMode` INTEGER NOT NULL DEFAULT 0, `autoCleanValue` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `clipboard_groups` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `parentGroupId` TEXT, `isFavorite` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `clipboard_items` (`id` TEXT NOT NULL, `groupId` TEXT, `name` TEXT NOT NULL, `content` TEXT NOT NULL, `direction` INTEGER NOT NULL, `isSensitive` INTEGER NOT NULL, `isRecent` INTEGER NOT NULL, `contentHash` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                        )

                        db.execSQL(
                            "INSERT INTO `clipboard_groups` VALUES ('cg-v12', 'کلیپ‌های مهم', NULL, 1, 1000)"
                        )
                        db.execSQL(
                            "INSERT INTO `clipboard_items` VALUES ('ci-v12-perm', 'cg-v12', 'کد ملی', 'ENC:0011223344', 2, 1, 0, 'hash-perm', 1000, 2000)"
                        )
                        db.execSQL(
                            "INSERT INTO `clipboard_items` VALUES ('ci-v12-recent', NULL, '', 'متن کپی شده', 1, 0, 1, 'hash-recent', 3000, 4000)"
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build()
        )
        helper.writableDatabase.close()

        // 2. Open with Room at version 13 (strict Room schema validation)
        val db = Room.databaseBuilder(context, CartinoDatabase::class.java, v12DbName)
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
            .allowMainThreadQueries()
            .build()

        try {
            val clipboardDao = db.clipboardDao()

            // 3. Existing text rows survived untouched and received backward-compatible defaults
            val perm = clipboardDao.getItemById("ci-v12-perm")
            assertNotNull(perm)
            assertEquals("cg-v12", perm!!.groupId)
            assertEquals("کد ملی", perm.name)
            assertEquals("ENC:0011223344", perm.content)
            assertEquals(ClipboardItem.DIRECTION_LTR, perm.direction)
            assertTrue(perm.isSensitive)
            assertFalse(perm.isRecent)
            assertEquals("hash-perm", perm.contentHash)
            assertEquals(1000L, perm.createdAt)
            assertEquals(2000L, perm.updatedAt)
            assertEquals("text/plain", perm.mimeType)
            assertNull(perm.storageName)
            assertEquals(0L, perm.sizeBytes)
            assertEquals("", perm.sha256)
            assertFalse(perm.isImage)

            val recent = clipboardDao.getItemById("ci-v12-recent")
            assertNotNull(recent)
            assertEquals("متن کپی شده", recent!!.content)
            assertEquals("text/plain", recent.mimeType)
            assertNull(recent.storageName)
            assertEquals(0L, recent.sizeBytes)
            assertEquals("", recent.sha256)
            assertFalse(recent.isImage)

            // No storageNames exist yet
            assertTrue(clipboardDao.getAllStorageNames().isEmpty())

            // 4. Insert an image row and a blank-storageName row to verify getAllStorageNames query
            val imageItem = ClipboardItem(
                id = "ci-v13-img",
                groupId = "cg-v12",
                name = "اسکرین‌شات رسید",
                content = "",
                isRecent = false,
                mimeType = "image/png",
                storageName = "sample-uuid.cmedia",
                sizeBytes = 4096L,
                sha256 = "deadbeef01234567"
            )
            val blankStorageRow = ClipboardItem(
                id = "ci-v13-blank",
                content = "متن ساده",
                mimeType = "text/plain",
                storageName = "   "
            )
            clipboardDao.insertItem(imageItem)
            clipboardDao.insertItem(blankStorageRow)

            val loadedImage = clipboardDao.getItemById("ci-v13-img")
            assertNotNull(loadedImage)
            assertTrue(loadedImage!!.isImage)
            assertEquals("image/png", loadedImage.mimeType)
            assertEquals("sample-uuid.cmedia", loadedImage.storageName)
            assertEquals(4096L, loadedImage.sizeBytes)
            assertEquals("deadbeef01234567", loadedImage.sha256)

            // Only non-empty storageNames should be returned
            assertEquals(listOf("sample-uuid.cmedia"), clipboardDao.getAllStorageNames())
        } finally {
            db.close()
            context.deleteDatabase(v12DbName)
        }
    }
}
