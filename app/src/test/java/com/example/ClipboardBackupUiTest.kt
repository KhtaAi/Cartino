package com.example

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CartinoDatabase
import com.example.data.model.ClipboardGroup
import com.example.data.model.ClipboardItem
import com.example.ui.CartinoViewModel
import com.example.ui.ClipboardBackupUiState
import com.example.ui.SyncUiState
import com.example.ui.screens.SecuritySettingsScreen
import com.example.ui.theme.CartinoTheme
import com.example.util.BackupSyncManager
import com.example.util.ClipboardBackupManager
import com.example.util.ClipboardVaultManager
import com.example.util.SecurityManager
import com.example.util.SyncLogger
import com.example.util.VaultArchiveManager
import com.example.util.VaultStorageManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ClipboardBackupUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var application: Application
    private lateinit var db: CartinoDatabase
    private lateinit var viewModel: CartinoViewModel
    private lateinit var tempDir: File
    private lateinit var systemClipboard: ClipboardManager

    private val strongPassword = "StrongClipBackup!2026"

    private fun prefs() = application.getSharedPreferences(ClipboardVaultManager.PREFS_NAME, Context.MODE_PRIVATE)

    private class FakeActivityResultRegistryOwner(
        private val onCreateResult: (suggestedName: String) -> Uri? = { null },
        private val onOpenResult: () -> Uri? = { null }
    ) : ActivityResultRegistryOwner {
        var lastCreateSuggestedName: String? = null
        var lastOpenMimeTypes: Array<String>? = null

        override val activityResultRegistry: ActivityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?
            ) {
                when (contract) {
                    is ActivityResultContracts.CreateDocument -> {
                        val name = input as? String ?: ""
                        lastCreateSuggestedName = name
                        dispatchResult(requestCode, onCreateResult(name))
                    }
                    is ActivityResultContracts.OpenDocument -> {
                        @Suppress("UNCHECKED_CAST")
                        lastOpenMimeTypes = input as? Array<String>
                        dispatchResult(requestCode, onOpenResult())
                    }
                }
            }
        }
    }

    @Before
    fun setup(): Unit = runBlocking {
        application = ApplicationProvider.getApplicationContext()
        prefs().edit().clear().commit()
        SyncLogger.clear()
        ShadowToast.reset()

        tempDir = File(application.cacheDir, "clipboard_backup_ui_test").apply {
            deleteRecursively()
            mkdirs()
        }

        val testKey = generateAes256Key()
        setSecurityManagerTestKey(testKey)
        VaultStorageManager.setTestKeyProviderForTesting { testKey }
        ClipboardBackupManager.setTestMasterPasswordProviderForTesting { "" }

        db = CartinoDatabase.getDatabase(application)
        db.clipboardDao().clearAllItems()
        db.clipboardDao().clearAllGroups()

        systemClipboard = application.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        systemClipboard.setPrimaryClip(ClipData.newPlainText("init", "SYSTEM_KEEP_ME"))

        viewModel = CartinoViewModel(application)
    }

    @After
    fun tearDown(): Unit = runBlocking {
        ClipboardVaultManager.awaitPendingJobsForTesting()
        ClipboardBackupManager.setTestMasterPasswordProviderForTesting(null)
        VaultStorageManager.setTestKeyProviderForTesting(null)
        setSecurityManagerTestKey(null)
        db.clipboardDao().clearAllItems()
        db.clipboardDao().clearAllGroups()
        SyncLogger.clear()
        ShadowToast.reset()
        tempDir.deleteRecursively()
    }

    private fun generateAes256Key(): SecretKey {
        val keyGen = KeyGenerator.getInstance("AES")
        keyGen.init(256)
        return keyGen.generateKey()
    }

    private fun setSecurityManagerTestKey(key: SecretKey?) {
        val field = SecurityManager::class.java.getDeclaredField("cachedSecretKey")
        field.isAccessible = true
        field.set(SecurityManager, key)
    }

    private fun setSettingsContent(registryOwner: ActivityResultRegistryOwner) {
        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalLayoutDirection provides LayoutDirection.Rtl,
                LocalActivityResultRegistryOwner provides registryOwner
            ) {
                CartinoTheme {
                    SecuritySettingsScreen(viewModel = viewModel)
                }
            }
        }
        composeTestRule.waitForIdle()
    }

    private fun waitUntilClipboardBackupSettled(timeoutMs: Long = 20_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val state = viewModel.clipboardBackupUiState.value
            if (state is ClipboardBackupUiState.Success || state is ClipboardBackupUiState.Error) {
                composeTestRule.waitForIdle()
                return
            }
            Thread.sleep(25)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        composeTestRule.waitForIdle()
    }

    private fun waitForDialogTag(tag: String, timeoutMs: Long = 20_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (composeTestRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()) {
                composeTestRule.waitForIdle()
                return
            }
            Thread.sleep(25)
        }
        composeTestRule.onNodeWithTag(tag).assertIsDisplayed()
    }

    private fun seedClipboardItem(
        id: String,
        groupId: String?,
        name: String,
        plainContent: String,
        isRecent: Boolean = false,
        createdAt: Long = 1000L
    ): ClipboardItem {
        val item = ClipboardItem(
            id = id,
            groupId = groupId,
            name = name,
            content = SecurityManager.encryptField(plainContent),
            direction = ClipboardItem.DIRECTION_AUTO,
            isSensitive = false,
            isRecent = isRecent,
            contentHash = ClipboardItem.computeContentHash(plainContent),
            createdAt = createdAt,
            updatedAt = createdAt
        )
        runBlocking { db.clipboardDao().insertItem(item) }
        return item
    }

    @Test
    fun clipboardBackupCard_displaysAmberWarningBannerAndIncludeRecentDefaultsOn() {
        val owner = FakeActivityResultRegistryOwner()
        setSettingsContent(owner)

        composeTestRule.onNodeWithTag("clipboard_backup_section").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_backup_warning_banner").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "این فایل عامل دوم (TOTP) ندارد؛ محافظ آن فقط رمز عبور رمزنگاری است؛ فایل را امن نگه دارید."
        ).assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_backup_include_recent_switch").performScrollTo().assertIsOn()
        composeTestRule.onNodeWithTag("clipboard_backup_local_backup_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_backup_local_restore_button").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun includeRecentToggle_persistsPreferenceAndOmitsRecentItemsFromExportWhenOff() = runBlocking {
        seedClipboardItem(
            id = "perm-1",
            groupId = null,
            name = "آیتم دائمی",
            plainContent = "PERM_SECRET_VALUE",
            isRecent = false
        )
        seedClipboardItem(
            id = "rec-1",
            groupId = null,
            name = "کپی اخیر",
            plainContent = "RECENT_EPHEMERAL_VALUE",
            isRecent = true
        )

        val outFile = File(tempDir, "no_recent.cclip")
        val owner = FakeActivityResultRegistryOwner(
            onCreateResult = { Uri.fromFile(outFile) }
        )
        setSettingsContent(owner)

        // Toggle includeRecent OFF
        composeTestRule.onNodeWithTag("clipboard_backup_include_recent_switch")
            .performScrollTo()
            .performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_backup_include_recent_switch").assertIsOff()
        assertFalse(prefs().getBoolean(CartinoViewModel.PREF_CLIPBOARD_BACKUP_INCLUDE_RECENT, true))

        // Export backup
        composeTestRule.onNodeWithTag("clipboard_backup_local_backup_button")
            .performScrollTo()
            .performClick()
        composeTestRule.waitForIdle()

        assertEquals("cartino_clipboard.cclip", owner.lastCreateSuggestedName)
        composeTestRule.onNodeWithTag("clipboard_backup_password_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_backup_password_input").performTextReplacement(strongPassword)
        composeTestRule.onNodeWithTag("clipboard_backup_password_confirm").performClick()

        waitUntilClipboardBackupSettled()
        assertTrue(viewModel.clipboardBackupUiState.value is ClipboardBackupUiState.Success)
        assertTrue(outFile.exists())

        val payload = ClipboardBackupManager.readBackupFromUri(
            application,
            Uri.fromFile(outFile),
            strongPassword.toCharArray()
        )
        assertFalse(payload.includeRecent)
        assertEquals(1, payload.items.size)
        assertEquals("PERM_SECRET_VALUE", payload.items.single().content)
        assertFalse(payload.items.single().isRecent)
    }

    @Test
    fun localBackupFlow_writesValidCclipMagicAndRecordsLastClipBackupTimestamp() = runBlocking {
        val group = ClipboardGroup(id = "grp-1", name = "گروه پشتیبان", createdAt = 100L)
        db.clipboardDao().insertGroup(group)
        seedClipboardItem("p1", "grp-1", "رمز کلید", "BACKUP_PERM_TEXT", isRecent = false)
        seedClipboardItem("r1", null, "", "BACKUP_RECENT_TEXT", isRecent = true)

        viewModel.updateMasterEncryptionPassword("MasterBackupPass!2026")
        viewModel.resetSyncState()
        val outFile = File(tempDir, "full_backup.cclip")
        val owner = FakeActivityResultRegistryOwner(
            onCreateResult = { Uri.fromFile(outFile) }
        )
        setSettingsContent(owner)

        composeTestRule.onNodeWithTag("clipboard_backup_local_backup_button")
            .performScrollTo()
            .performClick()
        composeTestRule.waitForIdle()

        // Password dialog opens pre-filled; confirm directly using master password
        composeTestRule.onNodeWithTag("clipboard_backup_password_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_backup_password_confirm").performClick()

        waitUntilClipboardBackupSettled()
        assertTrue(viewModel.clipboardBackupUiState.value is ClipboardBackupUiState.Success)
        assertTrue(outFile.exists())
        assertTrue(ClipboardBackupManager.isClipboardBackupUri(application, Uri.fromFile(outFile)))
        assertTrue(prefs().getLong(CartinoViewModel.PREF_LAST_CLIP_BACKUP_TIMESTAMP, 0L) > 0L)

        // SyncState for .enc/.cvault must remain untouched
        assertEquals(SyncUiState.Idle, viewModel.syncState.value)

        // Toast + SyncLogger checks (counts only, zero plaintext content/passwords)
        val toast = ShadowToast.getTextOfLatestToast() ?: ""
        assertTrue(toast.contains("2"))
        val logsText = SyncLogger.getAllLogsText()
        assertTrue(logsText.contains("[CLIPBOARD_BACKUP]"))
        assertFalse(logsText.contains("BACKUP_PERM_TEXT"))
        assertFalse(logsText.contains("BACKUP_RECENT_TEXT"))
        assertFalse(logsText.contains("MasterBackupPass!2026"))
    }

    @Test
    fun passwordDialog_shortPasswordShowsErrorAndDoesNotWriteFileOrTimestamp() {
        val outFile = File(tempDir, "should_not_exist.cclip")
        val owner = FakeActivityResultRegistryOwner(
            onCreateResult = { Uri.fromFile(outFile) }
        )
        setSettingsContent(owner)

        composeTestRule.onNodeWithTag("clipboard_backup_local_backup_button")
            .performScrollTo()
            .performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_backup_password_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_backup_password_input").performTextReplacement("short123")
        composeTestRule.onNodeWithTag("clipboard_backup_password_confirm").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_backup_password_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_backup_password_error").assertIsDisplayed()
        assertFalse(outFile.exists())
        assertEquals(0L, prefs().getLong(CartinoViewModel.PREF_LAST_CLIP_BACKUP_TIMESTAMP, 0L))
    }

    @Test
    fun localRestoreFlow_rejectsEncAndCvaultFilesImmediatelyWithoutPasswordDialog() = runBlocking {
        // 1. Real .enc file
        val encFile = File(tempDir, "legacy.enc")
        BackupSyncManager.createEncryptedBackupToUri(
            application,
            Uri.fromFile(encFile),
            "EncBackupPass!2026"
        )

        var nextOpenUri: Uri = Uri.fromFile(encFile)
        val owner = FakeActivityResultRegistryOwner(
            onOpenResult = { nextOpenUri }
        )
        setSettingsContent(owner)

        composeTestRule.onNodeWithTag("clipboard_backup_local_restore_button")
            .performScrollTo()
            .performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_backup_password_dialog").assertDoesNotExist()
        assertTrue(viewModel.clipboardBackupUiState.value is ClipboardBackupUiState.Error)
        assertTrue((ShadowToast.getTextOfLatestToast() ?: "").contains(".cclip"))

        // 2. Real .cvault header bytes
        val cvaultFile = File(tempDir, "archive.cvault").apply {
            writeBytes(VaultArchiveManager.MAGIC_HEADER.toByteArray(Charsets.US_ASCII) + ByteArray(16))
        }
        nextOpenUri = Uri.fromFile(cvaultFile)
        ShadowToast.reset()

        composeTestRule.onNodeWithTag("clipboard_backup_local_restore_button")
            .performScrollTo()
            .performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_backup_password_dialog").assertDoesNotExist()
        val cvaultState = viewModel.clipboardBackupUiState.value
        assertTrue(cvaultState is ClipboardBackupUiState.Error)
        assertTrue((cvaultState as ClipboardBackupUiState.Error).message.contains(".cvault"))
    }

    @Test
    fun localRestoreFlow_strategyDialogDefaultsSkipAndCompletesWithReportDialog() = runBlocking {
        // Build source backup with 1 new group, 1 new item, 1 conflicting item, 1 recent item
        val grp = ClipboardGroup(id = "g-src", name = "لیست مشترک", createdAt = 100L)
        db.clipboardDao().insertGroup(grp)
        seedClipboardItem("src-dup", "g-src", "تکراری", "DUP_CONTENT", isRecent = false)
        seedClipboardItem("src-new", "g-src", "جدید", "BRAND_NEW_CONTENT", isRecent = false)
        seedClipboardItem("src-rec", null, "", "RESTORED_RECENT_CONTENT", isRecent = true)

        val backupFile = File(tempDir, "restore_skip.cclip")
        ClipboardBackupManager.createBackupToUri(
            context = application,
            targetUri = Uri.fromFile(backupFile),
            password = strongPassword.toCharArray(),
            includeRecent = true
        )

        // Reset DB to target state containing "لیست مشترک" and the duplicate item only
        db.clipboardDao().clearAllItems()
        db.clipboardDao().clearAllGroups()
        val destGrp = ClipboardGroup(id = "g-dest", name = "لیست مشترک", createdAt = 50L)
        db.clipboardDao().insertGroup(destGrp)
        seedClipboardItem("dest-dup", "g-dest", "تکراری موجود", "DUP_CONTENT", isRecent = false)

        val owner = FakeActivityResultRegistryOwner(
            onOpenResult = { Uri.fromFile(backupFile) }
        )
        setSettingsContent(owner)

        composeTestRule.onNodeWithTag("clipboard_backup_local_restore_button")
            .performScrollTo()
            .performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_backup_password_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_backup_password_input").performTextReplacement(strongPassword)
        composeTestRule.onNodeWithTag("clipboard_backup_password_confirm").performClick()
        composeTestRule.waitForIdle()

        // Strategy dialog appears with SKIP selected by default
        composeTestRule.onNodeWithTag("clipboard_backup_merge_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_backup_merge_skip").assertIsSelected()
        composeTestRule.onNodeWithTag("clipboard_backup_merge_replace").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_backup_merge_rename").assertIsDisplayed()

        composeTestRule.onNodeWithTag("clipboard_backup_merge_confirm").performClick()

        waitForDialogTag("clipboard_backup_result_dialog")
        composeTestRule.onNodeWithTag("clipboard_backup_result_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_backup_result_ok").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_backup_result_dialog").assertDoesNotExist()

        val permItems = db.clipboardDao().getAllPermanentItemsList()
        val recItems = db.clipboardDao().getRecentItemsList()
        assertEquals(2, permItems.size)
        assertEquals(1, recItems.size)
    }

    @Test
    fun perConflictDialog_bridgesCompletableDeferredAndAppliesReplaceAndRenameDecisions() = runBlocking {
        val grp = ClipboardGroup(id = "g-conflict", name = "لیست برخورد", createdAt = 100L)
        db.clipboardDao().insertGroup(grp)
        seedClipboardItem("c-1", "g-conflict", "آیتم اول جدید", "SAME_HASH_1", isRecent = false, createdAt = 100L)
        seedClipboardItem("c-2", "g-conflict", "آیتم دوم جدید", "SAME_HASH_2", isRecent = false, createdAt = 200L)

        val backupFile = File(tempDir, "conflicts.cclip")
        ClipboardBackupManager.createBackupToUri(
            context = application,
            targetUri = Uri.fromFile(backupFile),
            password = strongPassword.toCharArray(),
            includeRecent = false
        )

        // Replace target DB with pre-existing conflicting items
        db.clipboardDao().clearAllItems()
        db.clipboardDao().clearAllGroups()
        val targetGrp = ClipboardGroup(id = "g-target", name = "لیست برخورد", createdAt = 50L)
        db.clipboardDao().insertGroup(targetGrp)
        seedClipboardItem("existing-1", "g-target", "آیتم اول قدیمی", "SAME_HASH_1", isRecent = false, createdAt = 50L)
        seedClipboardItem("existing-2", "g-target", "آیتم دوم قدیمی", "SAME_HASH_2", isRecent = false, createdAt = 60L)

        val owner = FakeActivityResultRegistryOwner(
            onOpenResult = { Uri.fromFile(backupFile) }
        )
        setSettingsContent(owner)

        composeTestRule.onNodeWithTag("clipboard_backup_local_restore_button")
            .performScrollTo()
            .performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_backup_password_input").performTextReplacement(strongPassword)
        composeTestRule.onNodeWithTag("clipboard_backup_password_confirm").performClick()
        composeTestRule.waitForIdle()

        // Choose ASK_USER option in merge strategy dialog
        composeTestRule.onNodeWithTag("clipboard_backup_merge_ask").performClick()
        composeTestRule.onNodeWithTag("clipboard_backup_merge_confirm").performClick()

        // Conflict 1: choose REPLACE
        waitForDialogTag("clipboard_backup_conflict_dialog")
        composeTestRule.onNodeWithText("آیتم اول جدید", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_backup_conflict_replace").performClick()

        // Conflict 2: choose RENAME
        waitForDialogTag("clipboard_backup_conflict_dialog")
        composeTestRule.onNodeWithText("آیتم دوم جدید", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_backup_conflict_rename").performClick()

        // Result dialog appears with replaced=1 & renamed=1
        waitForDialogTag("clipboard_backup_result_dialog")
        composeTestRule.onNodeWithTag("clipboard_backup_result_ok").performClick()

        val finalItems = db.clipboardDao().getAllPermanentItemsList()
        assertEquals(3, finalItems.size)
        assertTrue(finalItems.any { it.name == "آیتم اول جدید" })
        assertTrue(finalItems.any { it.name == "آیتم دوم قدیمی" })
        assertTrue(finalItems.any { it.name.startsWith("آیتم دوم جدید (") })
    }

    @Test
    fun clipboardBackupAndRestore_neverTouchesTotpSystemClipboardOrEncCvaultState() = runBlocking {
        viewModel.enableTotp("JBSWY3DPEHPK3PXP")
        viewModel.resetSyncState()
        systemClipboard.setPrimaryClip(ClipData.newPlainText("guard", "SYSTEM_KEEP_ME"))

        val encSentinel = File(application.filesDir, "existing_backup.enc").apply {
            writeText("ENC_SENTINEL_UNTOUCHED")
        }
        val cvaultSentinel = File(application.filesDir, "existing_vault.cvault").apply {
            writeText("CVAULT_SENTINEL_UNTOUCHED")
        }

        try {
            seedClipboardItem("iso-1", null, "آیتم امن", "SENSITIVE_CLIP_SECRET", isRecent = false)
            val cclipFile = File(tempDir, "isolated.cclip")
            ClipboardBackupManager.createBackupToUri(
                context = application,
                targetUri = Uri.fromFile(cclipFile),
                password = strongPassword.toCharArray(),
                includeRecent = true
            )
            db.clipboardDao().clearAllItems()

            val owner = FakeActivityResultRegistryOwner(
                onOpenResult = { Uri.fromFile(cclipFile) }
            )
            setSettingsContent(owner)

            composeTestRule.onNodeWithTag("clipboard_backup_local_restore_button")
                .performScrollTo()
                .performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("clipboard_backup_password_input").performTextReplacement(strongPassword)
            composeTestRule.onNodeWithTag("clipboard_backup_password_confirm").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("clipboard_backup_merge_confirm").performClick()

            waitForDialogTag("clipboard_backup_result_dialog")
            composeTestRule.onNodeWithTag("clipboard_backup_result_ok").performClick()

            // Verify TOTP, system clipboard, .enc/.cvault sentinel files, syncState, and logs
            assertTrue(viewModel.isTotpEnabled.value)
            assertEquals("JBSWY3DPEHPK3PXP", viewModel.totpSecret.value)
            assertEquals("SYSTEM_KEEP_ME", systemClipboard.primaryClip?.getItemAt(0)?.text?.toString())
            assertEquals("ENC_SENTINEL_UNTOUCHED", encSentinel.readText())
            assertEquals("CVAULT_SENTINEL_UNTOUCHED", cvaultSentinel.readText())
            assertEquals(SyncUiState.Idle, viewModel.syncState.value)

            val logsText = SyncLogger.getAllLogsText()
            assertTrue(logsText.contains("[CLIPBOARD_BACKUP]"))
            assertFalse(logsText.contains("SENSITIVE_CLIP_SECRET"))
            assertFalse(logsText.contains(strongPassword))
        } finally {
            encSentinel.delete()
            cvaultSentinel.delete()
        }
    }
}
