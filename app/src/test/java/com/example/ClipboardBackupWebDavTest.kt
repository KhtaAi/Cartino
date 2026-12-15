package com.example

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CartinoDatabase
import com.example.data.model.ClipboardGroup
import com.example.data.model.ClipboardItem
import com.example.ui.CartinoViewModel
import com.example.ui.ClipboardBackupUiState
import com.example.ui.SyncUiState
import com.example.ui.screens.SecuritySettingsScreen
import com.example.ui.theme.CartinoTheme
import com.example.util.ClipboardBackupManager
import com.example.util.ClipboardVaultManager
import com.example.util.SecurityManager
import com.example.util.SyncLogger
import com.example.util.VaultArchiveManager
import com.example.util.WebDavConfig
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ClipboardBackupWebDavTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var application: Application
    private lateinit var db: CartinoDatabase
    private lateinit var viewModel: CartinoViewModel

    private val strongPassword = "WebDavClipboard!2026"

    private fun prefs() = application.getSharedPreferences(ClipboardVaultManager.PREFS_NAME, Context.MODE_PRIVATE)

    @Before
    fun setup(): Unit = runBlocking {
        application = ApplicationProvider.getApplicationContext()
        prefs().edit().clear().commit()
        SyncLogger.clear()
        ShadowToast.reset()
        cleanupCacheTempFiles()

        setSecurityManagerTestKey(generateAes256Key())
        ClipboardBackupManager.setTestMasterPasswordProviderForTesting { "" }

        db = CartinoDatabase.getDatabase(application)
        db.clipboardDao().clearAllItems()
        db.clipboardDao().clearAllGroups()

        viewModel = CartinoViewModel(application)
        viewModel.resetSyncState()
    }

    @After
    fun tearDown(): Unit = runBlocking {
        ClipboardVaultManager.awaitPendingJobsForTesting()
        ClipboardBackupManager.setTestMasterPasswordProviderForTesting(null)
        setSecurityManagerTestKey(null)
        db.clipboardDao().clearAllItems()
        db.clipboardDao().clearAllGroups()
        SyncLogger.clear()
        ShadowToast.reset()
        cleanupCacheTempFiles()
    }

    private fun cleanupCacheTempFiles() {
        application.cacheDir.listFiles()?.forEach { file ->
            if (file.name.startsWith("clipboard_upload_") || file.name.startsWith("clipboard_download_")) {
                file.delete()
            }
        }
    }

    private fun countClipboardTempFiles(): Int {
        return application.cacheDir.listFiles()?.count { file ->
            file.name.startsWith("clipboard_upload_") || file.name.startsWith("clipboard_download_")
        } ?: 0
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

    private fun setSettingsContent() {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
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

    private fun waitUntilLoadingState(timeoutMs: Long = 10_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (viewModel.clipboardBackupUiState.value is ClipboardBackupUiState.Loading) {
                composeTestRule.waitForIdle()
                return
            }
            Thread.sleep(15)
        }
        assertTrue(
            "Expected Loading state, got ${viewModel.clipboardBackupUiState.value}",
            viewModel.clipboardBackupUiState.value is ClipboardBackupUiState.Loading
        )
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
    fun resolveRemoteClipboardPathAndUrl_derivesFromParentDirectoryOfRemotePath() {
        assertEquals(
            "cartino_clipboard.cclip",
            ClipboardBackupManager.resolveRemoteClipboardPath("cartino_backup.enc")
        )
        assertEquals(
            "folder/sub/cartino_clipboard.cclip",
            ClipboardBackupManager.resolveRemoteClipboardPath("/folder/sub/cartino_backup.enc")
        )
        assertEquals(
            "folder/sub/cartino_clipboard.cclip",
            ClipboardBackupManager.resolveRemoteClipboardPath("folder/sub/")
        )
        assertEquals(
            "cartino_clipboard.cclip",
            ClipboardBackupManager.resolveRemoteClipboardPath("")
        )

        val targetUrl = ClipboardBackupManager.resolveWebDavTargetUrl(
            WebDavConfig(
                serverUrl = "https://dav.example.com/root",
                username = "user",
                password = "secret",
                remotePath = "team/vault/cartino_backup.enc"
            )
        )
        assertEquals("https://dav.example.com/root/team/vault/cartino_clipboard.cclip", targetUrl)
    }

    @Test
    fun webDavUpload_sendsValidMagicToDerivedPathOverwritesExistingAndSetsTimestampAndLog() = runBlocking {
        val grp = ClipboardGroup(id = "wd-g1", name = "گروه وب‌داو", createdAt = 100L)
        db.clipboardDao().insertGroup(grp)
        seedClipboardItem("wd-p1", "wd-g1", "آیتم سرور", "WEBDAV_SECRET_CLIP_1", isRecent = false)
        seedClipboardItem("wd-r1", null, "", "WEBDAV_RECENT_CLIP_1", isRecent = true)

        val requests = CopyOnWriteArrayList<String>()
        val authHeaders = CopyOnWriteArrayList<String>()
        val storedBodies = CopyOnWriteArrayList<ByteArray>()

        withLocalWebDavServer(
            handler = { method, path, headers, body ->
                requests.add("$method $path")
                authHeaders.add(headers["authorization"] ?: "")
                if (method == "PUT") {
                    storedBodies.add(body)
                    WebDavStubResponse(201, "Created", ByteArray(0))
                } else {
                    WebDavStubResponse(404, "Not Found", ByteArray(0))
                }
            }
        ) { baseUrl ->
            viewModel.updateWebDavConfig(
                WebDavConfig(
                    serverUrl = "$baseUrl/dav",
                    username = "alice",
                    password = "token123",
                    remotePath = "sub/cartino_backup.enc"
                )
            )
            viewModel.resetSyncState()
            setSettingsContent()

            composeTestRule.onNodeWithTag("clipboard_backup_webdav_upload_button")
                .performScrollTo()
                .performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("clipboard_backup_password_dialog").assertIsDisplayed()
            composeTestRule.onNodeWithTag("clipboard_backup_password_input")
                .performTextReplacement(strongPassword)
            composeTestRule.onNodeWithTag("clipboard_backup_password_confirm").performClick()

            waitUntilClipboardBackupSettled()
            assertTrue(viewModel.clipboardBackupUiState.value is ClipboardBackupUiState.Success)
            assertEquals(listOf("PUT /dav/sub/cartino_clipboard.cclip"), requests.toList())
            assertTrue(authHeaders.single().startsWith("Basic "))
            assertTrue(ClipboardBackupManager.isClipboardBackupBytes(storedBodies.single()))
            assertTrue(prefs().getLong(CartinoViewModel.PREF_LAST_CLIP_BACKUP_TIMESTAMP, 0L) > 0L)
            assertEquals(SyncUiState.Idle, viewModel.syncState.value)

            val toast = ShadowToast.getTextOfLatestToast() ?: ""
            assertTrue(toast.contains("2"))

            val logsText = SyncLogger.getAllLogsText()
            assertTrue(logsText.contains("[CLIPBOARD_BACKUP]"))
            assertFalse(logsText.contains("WEBDAV_SECRET_CLIP_1"))
            assertFalse(logsText.contains("WEBDAV_RECENT_CLIP_1"))
            assertFalse(logsText.contains(strongPassword))
            assertFalse(logsText.contains("token123"))
            assertEquals(0, countClipboardTempFiles())
        }
    }

    @Test
    fun webDavRoundtrip_emptyDbRestoresGroupsPermanentAndRecentItemsAndCleansTempFile() = runBlocking {
        val grp = ClipboardGroup(id = "rt-g1", name = "لیست ابری", createdAt = 100L)
        db.clipboardDao().insertGroup(grp)
        seedClipboardItem("rt-p1", "rt-g1", "آیتم دائمی ابری", "CLOUD_PERM_PAYLOAD", isRecent = false)
        seedClipboardItem("rt-r1", null, "", "CLOUD_RECENT_PAYLOAD", isRecent = true)

        val storage = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()

        withLocalWebDavServer(
            handler = { method, path, _, body ->
                when (method) {
                    "PUT" -> {
                        storage[path] = body
                        WebDavStubResponse(201, "Created", ByteArray(0))
                    }
                    "GET" -> {
                        val data = storage[path]
                        if (data != null) {
                            WebDavStubResponse(200, "OK", data)
                        } else {
                            WebDavStubResponse(404, "Not Found", ByteArray(0))
                        }
                    }
                    else -> WebDavStubResponse(405, "Method Not Allowed", ByteArray(0))
                }
            }
        ) { baseUrl ->
            viewModel.updateWebDavConfig(
                WebDavConfig(
                    serverUrl = "$baseUrl/dav",
                    username = "alice",
                    password = "token123",
                    remotePath = "backups/cartino_backup.enc"
                )
            )
            viewModel.resetSyncState()
            setSettingsContent()

            // 1. Upload
            composeTestRule.onNodeWithTag("clipboard_backup_webdav_upload_button")
                .performScrollTo()
                .performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("clipboard_backup_password_input")
                .performTextReplacement(strongPassword)
            composeTestRule.onNodeWithTag("clipboard_backup_password_confirm").performClick()
            waitUntilClipboardBackupSettled()
            assertTrue(storage.containsKey("/dav/backups/cartino_clipboard.cclip"))

            // 2. Wipe local DB completely
            db.clipboardDao().clearAllItems()
            db.clipboardDao().clearAllGroups()
            assertEquals(0, db.clipboardDao().getAllGroupsList().size)
            assertEquals(0, db.clipboardDao().getAllPermanentItemsList().size)

            // 3. Download & Restore into empty DB
            composeTestRule.onNodeWithTag("clipboard_backup_webdav_download_button")
                .performScrollTo()
                .performClick()

            waitForDialogTag("clipboard_backup_password_dialog")
            composeTestRule.onNodeWithTag("clipboard_backup_password_input")
                .performTextReplacement(strongPassword)
            composeTestRule.onNodeWithTag("clipboard_backup_password_confirm").performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("clipboard_backup_merge_dialog").assertIsDisplayed()
            composeTestRule.onNodeWithTag("clipboard_backup_merge_confirm").performClick()

            waitForDialogTag("clipboard_backup_result_dialog")
            composeTestRule.onNodeWithTag("clipboard_backup_result_ok").performClick()
            composeTestRule.waitForIdle()

            val groups = db.clipboardDao().getAllGroupsList()
            val perms = db.clipboardDao().getAllPermanentItemsList()
            val recents = db.clipboardDao().getRecentItemsList()
            assertEquals(1, groups.size)
            assertEquals("لیست ابری", groups.single().name)
            assertEquals(1, perms.size)
            assertEquals("CLOUD_PERM_PAYLOAD", SecurityManager.decryptField(perms.single().content))
            assertEquals(1, recents.size)
            assertEquals("CLOUD_RECENT_PAYLOAD", SecurityManager.decryptField(recents.single().content))
            assertEquals(SyncUiState.Idle, viewModel.syncState.value)
            assertEquals(0, countClipboardTempFiles())
        }
    }

    @Test
    fun webDavRoundtrip_populatedDbWithAskUserResolvesConflictAndReplacesExistingItem() = runBlocking {
        // Prepare remote .cclip archive in memory
        val srcGrp = ClipboardGroup(id = "src-g", name = "لیست مشترک", createdAt = 100L)
        db.clipboardDao().insertGroup(srcGrp)
        seedClipboardItem("src-1", "src-g", "نسخه جدید سرور", "CONFLICT_CONTENT", isRecent = false)
        seedClipboardItem("src-2", "src-g", "آیتم تازه سرور", "FRESH_SERVER_CONTENT", isRecent = false)

        val baos = ByteArrayOutputStream()
        ClipboardBackupManager.createBackupToStream(
            context = application,
            outputStream = baos,
            password = strongPassword.toCharArray(),
            includeRecent = false
        )
        val cclipBytes = baos.toByteArray()

        // Seed populated DB with conflicting item under old name
        db.clipboardDao().clearAllItems()
        db.clipboardDao().clearAllGroups()
        val destGrp = ClipboardGroup(id = "dest-g", name = "لیست مشترک", createdAt = 50L)
        db.clipboardDao().insertGroup(destGrp)
        seedClipboardItem("dest-1", "dest-g", "نسخه قدیمی محلی", "CONFLICT_CONTENT", isRecent = false)

        withLocalWebDavServer(
            handler = { method, path, _, _ ->
                if (method == "GET" && path == "/dav/cartino_clipboard.cclip") {
                    WebDavStubResponse(200, "OK", cclipBytes)
                } else {
                    WebDavStubResponse(404, "Not Found", ByteArray(0))
                }
            }
        ) { baseUrl ->
            viewModel.updateWebDavConfig(
                WebDavConfig(
                    serverUrl = "$baseUrl/dav",
                    username = "alice",
                    password = "token123",
                    remotePath = "cartino_backup.enc"
                )
            )
            setSettingsContent()

            composeTestRule.onNodeWithTag("clipboard_backup_webdav_download_button")
                .performScrollTo()
                .performClick()

            waitForDialogTag("clipboard_backup_password_dialog")
            composeTestRule.onNodeWithTag("clipboard_backup_password_input")
                .performTextReplacement(strongPassword)
            composeTestRule.onNodeWithTag("clipboard_backup_password_confirm").performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("clipboard_backup_merge_ask").performClick()
            composeTestRule.onNodeWithTag("clipboard_backup_merge_confirm").performClick()

            waitForDialogTag("clipboard_backup_conflict_dialog")
            composeTestRule.onNodeWithText("نسخه جدید سرور", substring = true).assertIsDisplayed()
            composeTestRule.onNodeWithTag("clipboard_backup_conflict_replace").performClick()

            waitForDialogTag("clipboard_backup_result_dialog")
            composeTestRule.onNodeWithTag("clipboard_backup_result_ok").performClick()

            val perms = db.clipboardDao().getAllPermanentItemsList()
            assertEquals(2, perms.size)
            assertTrue(perms.any { it.name == "نسخه جدید سرور" })
            assertTrue(perms.any { it.name == "آیتم تازه سرور" })
            assertFalse(perms.any { it.name == "نسخه قدیمی محلی" })
            assertEquals(0, countClipboardTempFiles())
        }
    }

    @Test
    fun webDavDownload_missingRemoteFile404ShowsClearErrorAndInsertsNothing() = runBlocking {
        withLocalWebDavServer(
            handler = { _, _, _, _ -> WebDavStubResponse(404, "Not Found", ByteArray(0)) }
        ) { baseUrl ->
            viewModel.updateWebDavConfig(
                WebDavConfig(
                    serverUrl = "$baseUrl/dav",
                    username = "alice",
                    password = "token123",
                    remotePath = "cartino_backup.enc"
                )
            )
            setSettingsContent()

            composeTestRule.onNodeWithTag("clipboard_backup_webdav_download_button")
                .performScrollTo()
                .performClick()

            waitUntilClipboardBackupSettled()
            val state = viewModel.clipboardBackupUiState.value
            assertTrue(state is ClipboardBackupUiState.Error)
            assertEquals("فایل پشتیبان کلیپ‌بورد روی سرور یافت نشد", (state as ClipboardBackupUiState.Error).message)
            assertEquals("فایل پشتیبان کلیپ‌بورد روی سرور یافت نشد", ShadowToast.getTextOfLatestToast())
            composeTestRule.onNodeWithTag("clipboard_backup_password_dialog").assertDoesNotExist()
            assertEquals(0, db.clipboardDao().getAllGroupsList().size)
            assertEquals(0, db.clipboardDao().getAllPermanentItemsList().size)
            assertEquals(0, db.clipboardDao().getRecentItemsList().size)
            assertEquals(0, countClipboardTempFiles())
        }
    }

    @Test
    fun webDavDownload_nonCclipPayloadRejectsWithoutPasswordDialogAndCleansTempFile() = runBlocking {
        val cvaultPayload = VaultArchiveManager.MAGIC_HEADER.toByteArray(Charsets.US_ASCII) + ByteArray(32)
        withLocalWebDavServer(
            handler = { _, _, _, _ -> WebDavStubResponse(200, "OK", cvaultPayload) }
        ) { baseUrl ->
            viewModel.updateWebDavConfig(
                WebDavConfig(
                    serverUrl = "$baseUrl/dav",
                    username = "alice",
                    password = "token123",
                    remotePath = "cartino_backup.enc"
                )
            )
            setSettingsContent()

            composeTestRule.onNodeWithTag("clipboard_backup_webdav_download_button")
                .performScrollTo()
                .performClick()

            waitUntilClipboardBackupSettled()
            val state = viewModel.clipboardBackupUiState.value
            assertTrue(state is ClipboardBackupUiState.Error)
            assertTrue((state as ClipboardBackupUiState.Error).message.contains(".cvault"))
            composeTestRule.onNodeWithTag("clipboard_backup_password_dialog").assertDoesNotExist()
            assertEquals(0, db.clipboardDao().getAllPermanentItemsList().size)
            assertEquals(0, countClipboardTempFiles())
        }
    }

    @Test
    fun webDavActions_invalidOrBlankConfigFailsImmediatelyWithZeroNetworkRequests() {
        val requestCount = AtomicInteger(0)
        withLocalWebDavServer(
            handler = { _, _, _, _ ->
                requestCount.incrementAndGet()
                WebDavStubResponse(200, "OK", ByteArray(0))
            }
        ) { _ ->
            // Blank WebDavConfig
            viewModel.updateWebDavConfig(WebDavConfig("", "", "", "cartino_backup.enc"))
            viewModel.resetSyncState()
            setSettingsContent()

            composeTestRule.onNodeWithTag("clipboard_backup_webdav_upload_button")
                .performScrollTo()
                .performClick()
            composeTestRule.waitForIdle()

            val uploadErr = viewModel.clipboardBackupUiState.value
            assertTrue(uploadErr is ClipboardBackupUiState.Error)
            assertTrue((uploadErr as ClipboardBackupUiState.Error).message.contains("WebDAV"))
            composeTestRule.onNodeWithTag("clipboard_backup_password_dialog").assertDoesNotExist()
            assertEquals(0, requestCount.get())

            // Invalid scheme config on download
            viewModel.updateWebDavConfig(WebDavConfig("ftp://bad-host/dav", "u", "p", "cartino_backup.enc"))
            viewModel.resetSyncState()
            composeTestRule.onNodeWithTag("clipboard_backup_webdav_download_button")
                .performScrollTo()
                .performClick()
            composeTestRule.waitForIdle()

            val downloadErr = viewModel.clipboardBackupUiState.value
            assertTrue(downloadErr is ClipboardBackupUiState.Error)
            assertTrue((downloadErr as ClipboardBackupUiState.Error).message.contains("WebDAV"))
            assertEquals(0, requestCount.get())
            assertEquals(SyncUiState.Idle, viewModel.syncState.value)
        }
    }

    @Test
    fun webDavUpload_shortPasswordRejectedWithoutNetworkRequestOrTimestamp() {
        val requestCount = AtomicInteger(0)
        withLocalWebDavServer(
            handler = { _, _, _, _ ->
                requestCount.incrementAndGet()
                WebDavStubResponse(201, "Created", ByteArray(0))
            }
        ) { baseUrl ->
            viewModel.updateWebDavConfig(
                WebDavConfig(
                    serverUrl = "$baseUrl/dav",
                    username = "alice",
                    password = "token123",
                    remotePath = "cartino_backup.enc"
                )
            )
            setSettingsContent()

            composeTestRule.onNodeWithTag("clipboard_backup_webdav_upload_button")
                .performScrollTo()
                .performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("clipboard_backup_password_dialog").assertIsDisplayed()
            composeTestRule.onNodeWithTag("clipboard_backup_password_input").performTextReplacement("short123")
            composeTestRule.onNodeWithTag("clipboard_backup_password_confirm").performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("clipboard_backup_password_dialog").assertIsDisplayed()
            composeTestRule.onNodeWithTag("clipboard_backup_password_error").assertIsDisplayed()
            assertEquals(0, requestCount.get())
            assertEquals(0L, prefs().getLong(CartinoViewModel.PREF_LAST_CLIP_BACKUP_TIMESTAMP, 0L))
        }
    }

    @Test
    fun webDavDownload_whileBusyDisablesClipboardButtonsAndKeepsSyncStateIsolated() {
        val requestStarted = CountDownLatch(1)
        val allowResponse = CountDownLatch(1)

        withLocalWebDavServer(
            handler = { _, _, _, _ ->
                requestStarted.countDown()
                allowResponse.await(10, TimeUnit.SECONDS)
                WebDavStubResponse(404, "Not Found", ByteArray(0))
            }
        ) { baseUrl ->
            viewModel.updateWebDavConfig(
                WebDavConfig(
                    serverUrl = "$baseUrl/dav",
                    username = "alice",
                    password = "token123",
                    remotePath = "cartino_backup.enc"
                )
            )
            viewModel.resetSyncState()
            setSettingsContent()

            composeTestRule.onNodeWithTag("clipboard_backup_webdav_download_button")
                .performScrollTo()
                .performClick()

            assertTrue(requestStarted.await(5, TimeUnit.SECONDS))
            waitUntilLoadingState()

            // Isolated from main SyncUiState; all clipboard backup controls disabled while busy
            assertEquals(SyncUiState.Idle, viewModel.syncState.value)
            composeTestRule.onNodeWithTag("clipboard_backup_local_backup_button").assertIsNotEnabled()
            composeTestRule.onNodeWithTag("clipboard_backup_local_restore_button").assertIsNotEnabled()
            composeTestRule.onNodeWithTag("clipboard_backup_webdav_upload_button").assertIsNotEnabled()
            composeTestRule.onNodeWithTag("clipboard_backup_webdav_download_button").assertIsNotEnabled()
            composeTestRule.onNodeWithTag("clipboard_backup_include_recent_switch").assertIsNotEnabled()

            // Release response -> buttons re-enable after settling
            allowResponse.countDown()
            waitUntilClipboardBackupSettled()

            composeTestRule.onNodeWithTag("clipboard_backup_local_backup_button").assertIsEnabled()
            composeTestRule.onNodeWithTag("clipboard_backup_local_restore_button").assertIsEnabled()
            composeTestRule.onNodeWithTag("clipboard_backup_webdav_upload_button").assertIsEnabled()
            composeTestRule.onNodeWithTag("clipboard_backup_webdav_download_button").assertIsEnabled()
            composeTestRule.onNodeWithTag("clipboard_backup_include_recent_switch").assertIsEnabled()
        }
    }

    private data class WebDavStubResponse(
        val statusCode: Int,
        val reason: String,
        val body: ByteArray
    )

    private inline fun withLocalWebDavServer(
        crossinline handler: (
            method: String,
            path: String,
            headers: Map<String, String>,
            body: ByteArray
        ) -> WebDavStubResponse,
        block: (baseUrl: String) -> Unit
    ) {
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val running = AtomicBoolean(true)
        val acceptThread = Thread {
            while (running.get()) {
                val socket = try {
                    server.accept()
                } catch (_: Throwable) {
                    break
                }
                Thread {
                    socket.use { s ->
                        val input = s.getInputStream()
                        val requestLine = readHttpLine(input) ?: return@Thread
                        val parts = requestLine.split(" ")
                        val method = parts.getOrNull(0).orEmpty()
                        val path = parts.getOrNull(1).orEmpty()
                        val headers = mutableMapOf<String, String>()
                        var contentLength = 0
                        while (true) {
                            val line = readHttpLine(input) ?: break
                            if (line.isEmpty()) break
                            val idx = line.indexOf(':')
                            if (idx > 0) {
                                val key = line.substring(0, idx).trim().lowercase(Locale.ROOT)
                                val value = line.substring(idx + 1).trim()
                                headers[key] = value
                                if (key == "content-length") {
                                    contentLength = value.toIntOrNull() ?: 0
                                }
                            }
                        }
                        val body = if (contentLength > 0) readExactBytes(input, contentLength) else ByteArray(0)
                        val resp = handler(method, path, headers, body)
                        val out = s.getOutputStream()
                        val headerText = "HTTP/1.1 ${resp.statusCode} ${resp.reason}\r\n" +
                            "Content-Length: ${resp.body.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        out.write(headerText.toByteArray(Charsets.US_ASCII))
                        out.write(resp.body)
                        out.flush()
                    }
                }.start()
            }
        }
        acceptThread.start()
        try {
            block("http://127.0.0.1:${server.localPort}")
        } finally {
            running.set(false)
            runCatching { server.close() }
        }
    }

    private fun readHttpLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) {
                if (sb.isNotEmpty() && sb[sb.length - 1] == '\r') {
                    sb.deleteCharAt(sb.length - 1)
                }
                return sb.toString()
            }
            sb.append(b.toChar())
        }
    }

    private fun readExactBytes(input: InputStream, count: Int): ByteArray {
        val result = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(result, offset, count - offset)
            if (read == -1) break
            offset += read
        }
        return if (offset == count) result else result.copyOf(offset)
    }
}
