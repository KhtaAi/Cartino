package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CartinoDatabase
import com.example.data.local.MIGRATION_3_4
import com.example.data.local.MIGRATION_4_5
import com.example.data.local.MIGRATION_5_6
import com.example.data.local.MIGRATION_6_7
import com.example.data.local.MIGRATION_7_8
import com.example.data.local.MIGRATION_8_9
import com.example.data.local.MIGRATION_9_10
import com.example.data.local.MIGRATION_10_11
import com.example.data.local.MIGRATION_11_12
import com.example.data.local.MIGRATION_12_13
import com.example.data.model.TaskItem
import com.example.data.model.TaskList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TaskMigrationTest {

    private lateinit var context: Context
    private val testDbName = "test_migration_9_10.db"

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
    fun migration_9_to_10_createsTaskTables_andPreservesAllExistingData() = runBlocking {
        // 1. Create a genuine version-9 SQLite database with all v9 tables and sentinel rows
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(testDbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(9) {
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

                        // Seed sentinel v9 records
                        db.execSQL(
                            "INSERT INTO `bank_cards` VALUES ('card-v9', '6037991122334455', 'ملی', '017', 'علی رضایی', 'IR1234', '1408', '05', '123', '#000000', '#111111', '9988', '', '', 1, 2, 1000)"
                        )
                        db.execSQL(
                            "INSERT INTO `document_groups` VALUES ('doc-grp-v9', 'شخصی', NULL, 1000)"
                        )
                        db.execSQL(
                            "INSERT INTO `identity_documents` VALUES ('doc-v9', 'doc-grp-v9', 'کارت ملی', 'NATIONAL_CARD', '0011223344', 'A123', '1400/01/01', '1407/01/01', NULL, NULL, '', '[]', '{}', 2, 1000)"
                        )
                        db.execSQL(
                            "INSERT INTO `password_groups` VALUES ('pwd-grp-v9', 'ایمیل', NULL, 0, 1000)"
                        )
                        db.execSQL(
                            "INSERT INTO `password_entries` VALUES ('pwd-v9', 'pwd-grp-v9', 'Gmail', 'user', 'secret', 'gmail.com', '', '[]', 0, 'hash1', 1000, 1000)"
                        )
                        db.execSQL(
                            "INSERT INTO `vault_groups` VALUES ('vg-v9', 'اسناد محرمانه', NULL, 1000)"
                        )
                        db.execSQL(
                            "INSERT INTO `vault_files` VALUES ('vf-v9', 'vg-v9', 'سند خانه', 'deed.pdf', 'application/pdf', 4096, 'deadbeef', 'vf-v9.enc', 1, '', 1000, 1000)"
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build()
        )
        helper.writableDatabase.close()

        // 2. Open with Room at current version (11) using full migration chain (triggers strict Room schema validation)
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
            // 3. Assert all v9 data survived untouched
            val card = db.bankCardDao().getCardById("card-v9")
            assertNotNull(card)
            assertEquals("ملی", card?.bankName)

            val docGroup = db.identityDocumentDao().getGroupById("doc-grp-v9")
            assertNotNull(docGroup)
            assertEquals("شخصی", docGroup?.name)

            val doc = db.identityDocumentDao().getDocumentById("doc-v9")
            assertNotNull(doc)
            assertEquals("کارت ملی", doc?.title)

            val pwdGroup = db.passwordDao().getGroupById("pwd-grp-v9")
            assertNotNull(pwdGroup)
            assertEquals("ایمیل", pwdGroup?.name)

            val pwdEntry = db.passwordDao().getEntryById("pwd-v9")
            assertNotNull(pwdEntry)
            assertEquals("Gmail", pwdEntry?.title)

            val vaultGroup = db.vaultDao().getGroupById("vg-v9")
            assertNotNull(vaultGroup)
            assertEquals("اسناد محرمانه", vaultGroup?.name)

            val vaultFile = db.vaultDao().getFileById("vf-v9")
            assertNotNull(vaultFile)
            assertEquals("سند خانه", vaultFile?.displayName)

            // 4. Verify new task_lists and tasks tables pass Room validation and work properly
            val taskDao = db.taskDao()
            assertEquals(0, taskDao.getTaskListCount())

            val list = TaskList(id = "tl-1", name = "وظایف من", sortOrder = 0, createdAt = 2000L)
            taskDao.insertTaskList(list)
            assertEquals(1, taskDao.getTaskListCount())
            assertEquals("وظایف من", taskDao.getTaskListById("tl-1")?.name)

            val parentTask = TaskItem(
                id = "t-1",
                listId = "tl-1",
                title = "پرداخت قبض برق",
                details = "از طریق همراه بانک",
                dueDateJalali = "1405/03/15",
                dueTimeMinutes = 540,
                recurrenceType = TaskItem.RECURRENCE_MONTHLY,
                recurrenceInterval = 1,
                sortOrder = 0,
                createdAt = 2000L,
                updatedAt = 2000L
            )
            val subtask = TaskItem(
                id = "t-2",
                listId = "tl-1",
                parentTaskId = "t-1",
                title = "دریافت شناسه قبض",
                sortOrder = 0,
                createdAt = 2001L,
                updatedAt = 2001L
            )
            taskDao.insertTasks(listOf(parentTask, subtask))

            val loadedParent = taskDao.getTaskById("t-1")
            assertNotNull(loadedParent)
            assertEquals("1405/03/15", loadedParent?.dueDateJalali)
            assertEquals(540, loadedParent?.dueTimeMinutes)
            assertEquals(TaskItem.RECURRENCE_MONTHLY, loadedParent?.recurrenceType)
            assertNull(loadedParent?.completedAt)

            val subtasks = taskDao.getSubtasksListByParentId("t-1")
            assertEquals(1, subtasks.size)
            assertEquals("t-2", subtasks.first().id)
        } finally {
            db.close()
        }
    }

    @Test
    fun migration_9_to_10_directExecution_isIdempotentAndIncremental() {
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(testDbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(9) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `vault_groups` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `parentGroupId` TEXT, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                        )
                        db.execSQL("INSERT INTO `vault_groups` VALUES ('vg-1', 'مالی', NULL, 500)")
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build()
        )
        val sqliteDb = helper.writableDatabase
        try {
            MIGRATION_9_10.migrate(sqliteDb)
            MIGRATION_9_10.migrate(sqliteDb)

            sqliteDb.query("SELECT id, name FROM vault_groups WHERE id = 'vg-1'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("مالی", cursor.getString(1))
            }
            sqliteDb.query(
                "SELECT name FROM sqlite_master WHERE type='table' AND name IN ('task_lists', 'tasks')"
            ).use { cursor ->
                assertEquals(2, cursor.count)
            }
        } finally {
            sqliteDb.close()
        }
    }

    @Test
    fun migration_10_to_11_addsAutoCleanColumns_preservesAllData_andDefaultsToZero() = runBlocking {
        val v10DbName = "test_migration_10_11.db"
        context.deleteDatabase(v10DbName)

        // 1. Create genuine version-10 SQLite schema with sentinel rows
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(v10DbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(10) {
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
                            "CREATE TABLE IF NOT EXISTS `tasks` (`id` TEXT NOT NULL, `listId` TEXT NOT NULL, `parentTaskId` TEXT, `title` TEXT NOT NULL, `details` TEXT NOT NULL DEFAULT '', `dueDateJalali` TEXT NOT NULL DEFAULT '', `dueTimeMinutes` INTEGER, `completedAt` INTEGER, `sortOrder` INTEGER NOT NULL DEFAULT 0, `recurrenceType` INTEGER NOT NULL DEFAULT 0, `recurrenceInterval` INTEGER NOT NULL DEFAULT 1, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))"
                        )

                        db.execSQL("INSERT INTO `task_lists` VALUES ('tl-v10', 'کارها', 0, 1000)")
                        db.execSQL(
                            "INSERT INTO `tasks` VALUES ('t-v10-active', 'tl-v10', NULL, 'ارسال قرارداد', 'توضیح', '1405/09/10', 540, NULL, 0, 2, 1, 1000, 1000)"
                        )
                        db.execSQL(
                            "INSERT INTO `tasks` VALUES ('t-v10-done', 'tl-v10', NULL, 'خرید دفتر', '', '1405/09/01', NULL, 25000, 1, 0, 1, 1000, 25000)"
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build()
        )
        helper.writableDatabase.close()

        // 2. Open with Room at version 11 using MIGRATION_10_11 (strict Room schema validation)
        val db = Room.databaseBuilder(context, CartinoDatabase::class.java, v10DbName)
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
            val taskDao = db.taskDao()
            val active = taskDao.getTaskById("t-v10-active")
            assertNotNull(active)
            assertEquals("ارسال قرارداد", active!!.title)
            assertEquals("1405/09/10", active.dueDateJalali)
            assertEquals(540, active.dueTimeMinutes)
            assertEquals(TaskItem.RECURRENCE_WEEKLY, active.recurrenceType)
            assertEquals(TaskItem.AUTO_CLEAN_OFF, active.autoCleanMode)
            assertEquals(0, active.autoCleanValue)

            val done = taskDao.getTaskById("t-v10-done")
            assertNotNull(done)
            assertEquals(25000L, done!!.completedAt)
            assertEquals(TaskItem.AUTO_CLEAN_OFF, done.autoCleanMode)
            assertEquals(0, done.autoCleanValue)

            // Verify inserting and reading tasks with new auto-clean policy fields in v11
            val policyTask = TaskItem(
                id = "t-v11-policy",
                listId = "tl-v10",
                title = "بکاپ هفتگی",
                dueDateJalali = "1405/09/15",
                recurrenceType = TaskItem.RECURRENCE_WEEKLY,
                autoCleanMode = TaskItem.AUTO_CLEAN_COUNT,
                autoCleanValue = 5
            )
            taskDao.insertTask(policyTask)
            val loadedPolicy = taskDao.getTaskById("t-v11-policy")!!
            assertEquals(TaskItem.AUTO_CLEAN_COUNT, loadedPolicy.autoCleanMode)
            assertEquals(5, loadedPolicy.autoCleanValue)
        } finally {
            db.close()
            context.deleteDatabase(v10DbName)
        }
    }
}
