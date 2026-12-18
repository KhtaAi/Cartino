package com.example

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import android.view.WindowManager
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.LayoutDirection
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CartinoDatabase
import com.example.data.model.VaultFile
import com.example.data.model.VaultGroup
import com.example.ui.CartinoViewModel
import com.example.ui.MainScreen
import com.example.ui.components.MAX_DISPLAY_IMAGE_DIMENSION_PX
import com.example.ui.components.calculateInSampleSize
import com.example.ui.components.decodeSampledBitmapFromEncryptedStream
import com.example.ui.screens.VaultScreen
import com.example.ui.theme.CartinoTheme
import com.example.util.SecurityManager
import com.example.util.VaultStorageManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VaultImageViewerTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var application: Application
    private lateinit var db: CartinoDatabase
    private lateinit var viewModel: CartinoViewModel
    private lateinit var systemClipboard: ClipboardManager
    private lateinit var vaultSecretKey: SecretKey
    private val activeControllers = mutableListOf<ActivityController<out Activity>>()

    @Before
    fun setup(): Unit = runBlocking {
        application = ApplicationProvider.getApplicationContext()
        ShadowToast.reset()
        VaultStorageManager.getVaultDirectory(application).deleteRecursively()
        VaultStorageManager.getVaultDirectory(application)

        val keyGen = KeyGenerator.getInstance("AES")
        keyGen.init(256)
        setSecurityManagerTestKey(keyGen.generateKey())
        vaultSecretKey = keyGen.generateKey()
        VaultStorageManager.setTestKeyProviderForTesting { vaultSecretKey }

        db = CartinoDatabase.getDatabase(application)
        db.vaultDao().getAllFilesList().forEach { db.vaultDao().deleteFileById(it.id) }
        db.vaultDao().getAllGroupsList().forEach { db.vaultDao().deleteGroupById(it.id) }

        systemClipboard = application.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        systemClipboard.setPrimaryClip(ClipData.newPlainText("sentinel", "CLIPBOARD_SENTINEL"))

        viewModel = CartinoViewModel(application)
        viewModel.toggleBiometricEnabled(false)
        viewModel.toggleFlagSecureEnabled(false)
    }

    @After
    fun tearDown(): Unit = runBlocking {
        activeControllers.forEach { controller ->
            runCatching { controller.pause().stop().destroy() }
        }
        activeControllers.clear()
        ShadowToast.reset()
        db.vaultDao().getAllFilesList().forEach { db.vaultDao().deleteFileById(it.id) }
        db.vaultDao().getAllGroupsList().forEach { db.vaultDao().deleteGroupById(it.id) }
        VaultStorageManager.setTestKeyProviderForTesting(null)
        VaultStorageManager.getVaultDirectory(application).deleteRecursively()
        setSecurityManagerTestKey(null)
    }

    private fun setSecurityManagerTestKey(key: SecretKey?) {
        val field = SecurityManager::class.java.getDeclaredField("cachedSecretKey")
        field.isAccessible = true
        field.set(SecurityManager, key)
    }

    private fun createSamplePngBytes(width: Int = 32, height: Int = 32): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.rgb(40, 130, 200))
        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            bitmap.recycle()
            out.toByteArray()
        }
    }

    private suspend fun insertEncryptedVaultImage(
        id: String = "img_1",
        groupId: String? = null,
        displayName: String = "کارت خودرو",
        originalFileName: String = "car_card.png",
        mimeType: String = "image/png"
    ): VaultFile {
        val pngBytes = createSamplePngBytes()
        val storageName = VaultStorageManager.importFromBytes(
            context = application,
            storageName = "$id.vault",
            bytes = pngBytes
        )
        val sha256 = MessageDigest.getInstance("SHA-256")
            .digest(pngBytes)
            .joinToString("") { "%02x".format(it) }
        val file = VaultFile(
            id = id,
            groupId = groupId,
            displayName = displayName,
            originalFileName = originalFileName,
            mimeType = mimeType,
            sizeBytes = pngBytes.size.toLong(),
            sha256 = sha256,
            storageName = storageName,
            notes = ""
        )
        db.vaultDao().insertFile(file)
        return file
    }

    private suspend fun insertVaultPdfFile(
        id: String = "pdf_1",
        groupId: String? = null,
        displayName: String = "سند PDF"
    ): VaultFile {
        val pdfBytes = "%PDF-1.4 sample".toByteArray()
        val storageName = VaultStorageManager.importFromBytes(
            context = application,
            storageName = "$id.vault",
            bytes = pdfBytes
        )
        val sha256 = MessageDigest.getInstance("SHA-256")
            .digest(pdfBytes)
            .joinToString("") { "%02x".format(it) }
        val file = VaultFile(
            id = id,
            groupId = groupId,
            displayName = displayName,
            originalFileName = "doc.pdf",
            mimeType = "application/pdf",
            sizeBytes = pdfBytes.size.toLong(),
            sha256 = sha256,
            storageName = storageName,
            notes = ""
        )
        db.vaultDao().insertFile(file)
        return file
    }

    private fun waitForTag(tag: String, timeoutMs: Long = 10_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (composeTestRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()) {
                composeTestRule.waitForIdle()
                return
            }
            Thread.sleep(20)
        }
        composeTestRule.onNodeWithTag(tag).assertExists()
    }

    private fun waitForTagDisappear(tag: String, timeoutMs: Long = 10_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (composeTestRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()) {
                composeTestRule.waitForIdle()
                return
            }
            Thread.sleep(20)
        }
        assertEquals(0, composeTestRule.onAllNodesWithTag(tag).fetchSemanticsNodes().size)
    }

    @Test
    fun clickingVaultImageFile_opensSharedZoomableViewer_andNotDetailsSheet(): Unit = runBlocking {
        val imageFile = insertEncryptedVaultImage(
            id = "v_img_1",
            displayName = "بیمه‌نامه تصویری",
            mimeType = "image/png"
        )

        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        activeControllers.add(controller)
        val hostActivity = controller.get()

        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalContext provides hostActivity,
                LocalLayoutDirection provides LayoutDirection.Rtl
            ) {
                CartinoTheme {
                    VaultScreen(viewModel = viewModel)
                }
            }
        }
        waitForTag("vault_file_${imageFile.id}")

        composeTestRule.onNodeWithTag("vault_file_${imageFile.id}").performClick()
        waitForTag("vault_image_viewer_dialog")

        composeTestRule.onNodeWithTag("vault_image_viewer_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("vault_image_viewer_title").assertTextEquals("بیمه‌نامه تصویری")
        composeTestRule.onNodeWithTag("vault_image_viewer_content").assertIsDisplayed()
        composeTestRule.onNodeWithTag("vault_image_viewer_close").assertIsDisplayed()
        composeTestRule.onNodeWithTag("vault_image_viewer_details").assertIsDisplayed()

        // No Copy button, no Share button for Vault, and no Details sheet opened
        composeTestRule.onNodeWithTag("vault_image_viewer_share").assertDoesNotExist()
        composeTestRule.onNodeWithTag("clipboard_viewer_copy").assertDoesNotExist()
        composeTestRule.onNodeWithTag("vault_file_save_button").assertDoesNotExist()
        composeTestRule.onNodeWithTag("vault_file_export_button").assertDoesNotExist()

        // Wait for IO decode to finish and decoded Image composable to be displayed without load error
        composeTestRule.waitUntil(10_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            composeTestRule.waitForIdle()
            val errorShown = runCatching {
                composeTestRule.onNodeWithText("خطا در رمزگشایی", substring = true).assertIsDisplayed()
            }.isSuccess
            if (errorShown) throw AssertionError("Vault image viewer failed to decode encrypted file")
            runCatching {
                composeTestRule.onNodeWithContentDescription("بیمه‌نامه تصویری").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }

        // System clipboard untouched; FLAG_SECURE stays false when global policy is false
        assertEquals(
            "CLIPBOARD_SENTINEL",
            systemClipboard.primaryClip?.getItemAt(0)?.text?.toString()
        )
        assertEquals(0, hostActivity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
    }

    @Test
    fun clickingVaultNonImagePdfFile_opensDetailsSheetDirectly_andNotViewer(): Unit = runBlocking {
        val pdfFile = insertVaultPdfFile(id = "v_pdf_1", displayName = "گزارش پزشکی")

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    VaultScreen(viewModel = viewModel)
                }
            }
        }
        waitForTag("vault_file_${pdfFile.id}")

        composeTestRule.onNodeWithTag("vault_file_${pdfFile.id}").performClick()
        waitForTag("vault_file_save_button")

        composeTestRule.onNodeWithTag("vault_file_export_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("vault_file_save_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("vault_image_viewer_dialog").assertDoesNotExist()
    }

    @Test
    fun clickingDetailsAndEditInVaultViewer_closesViewerAndOpensDetailsSheetForSameFile(): Unit = runBlocking {
        val imageFile = insertEncryptedVaultImage(
            id = "v_img_details",
            displayName = "قبض اول",
            mimeType = "image/jpeg"
        )

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    VaultScreen(viewModel = viewModel)
                }
            }
        }
        waitForTag("vault_file_${imageFile.id}")

        composeTestRule.onNodeWithTag("vault_file_${imageFile.id}").performClick()
        waitForTag("vault_image_viewer_details")

        composeTestRule.onNodeWithTag("vault_image_viewer_details").performClick()
        waitForTagDisappear("vault_image_viewer_dialog")
        waitForTag("vault_file_display_name_input")

        composeTestRule.onNodeWithTag("vault_file_export_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("vault_file_display_name_input").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("vault_file_save_button").performScrollTo().assertIsDisplayed()

        // Updating name from details sheet updates the same VaultFile
        composeTestRule.onNodeWithTag("vault_file_display_name_input").performScrollTo().performTextReplacement("قبض ویرایش‌شده")
        composeTestRule.onNodeWithTag("vault_file_save_button").performScrollTo().performClick()
        waitForTagDisappear("vault_file_save_button")

        composeTestRule.waitUntil(5_000L) {
            runBlocking {
                db.vaultDao().getFileById(imageFile.id)?.displayName == "قبض ویرایش‌شده"
            }
        }
    }

    @Test
    fun closeButtonAndBackInVaultViewer_dismissOnlyViewer_andStayInCurrentVaultGroup(): Unit = runBlocking {
        val group = VaultGroup(id = "grp_docs", name = "مدارک", parentGroupId = null)
        db.vaultDao().insertGroup(group)
        val imageFile = insertEncryptedVaultImage(
            id = "v_img_nav",
            groupId = group.id,
            displayName = "پاسپورت تصویری"
        )

        var backDispatcher: OnBackPressedDispatcher? = null
        composeTestRule.setContent {
            backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    MainScreen(viewModel = viewModel)
                }
            }
        }
        composeTestRule.waitForIdle()

        // Navigate Features -> Vault -> Group "مدارک"
        composeTestRule.onNodeWithTag("nav_tab_features").performClick()
        waitForTag("feature_card_vault")
        composeTestRule.onNodeWithTag("feature_card_vault").performClick()
        waitForTag("vault_group_${group.id}")
        composeTestRule.onNodeWithTag("vault_group_${group.id}").performClick()
        waitForTag("vault_file_${imageFile.id}")

        // Open viewer -> Close button returns to same Vault group
        composeTestRule.onNodeWithTag("vault_file_${imageFile.id}").performClick()
        waitForTag("vault_image_viewer_dialog")
        composeTestRule.onNodeWithTag("vault_image_viewer_close").performClick()
        waitForTagDisappear("vault_image_viewer_dialog")

        composeTestRule.onNodeWithTag("features_top_bar_title").assertTextEquals("صندوق")
        composeTestRule.onNodeWithTag("vault_file_${imageFile.id}").assertIsDisplayed()

        // Re-open viewer -> Back dismisses ONLY viewer and stays in same Vault group
        composeTestRule.onNodeWithTag("vault_file_${imageFile.id}").performClick()
        waitForTag("vault_image_viewer_dialog")

        composeTestRule.runOnUiThread {
            backDispatcher?.onBackPressed()
        }
        waitForTagDisappear("vault_image_viewer_dialog")

        composeTestRule.onNodeWithTag("features_top_bar_title").assertTextEquals("صندوق")
        composeTestRule.onNodeWithTag("vault_file_${imageFile.id}").assertIsDisplayed()
    }

    @Test
    fun calculateInSampleSize_respects4096MaxDimensionBound_andReturns1ForSmallDimensions() {
        assertEquals(4096, MAX_DISPLAY_IMAGE_DIMENSION_PX)

        // Small and boundary dimensions -> 1
        assertEquals(1, calculateInSampleSize(640, 480))
        assertEquals(1, calculateInSampleSize(1920, 1080))
        assertEquals(1, calculateInSampleSize(4096, 4096))
        assertEquals(1, calculateInSampleSize(0, 0))
        assertEquals(1, calculateInSampleSize(-100, 500))

        // Large dimensions -> power of 2 such that sampled max side <= 4096
        assertEquals(2, calculateInSampleSize(8192, 4096))
        assertEquals(2, calculateInSampleSize(6000, 8000))
        assertEquals(4, calculateInSampleSize(8193, 4000))
        assertEquals(4, calculateInSampleSize(12000, 9000))
        assertEquals(8, calculateInSampleSize(20000, 30000))

        listOf(
            5000 to 3000,
            8192 to 8192,
            8193 to 4096,
            16385 to 12000
        ).forEach { (w, h) ->
            val sample = calculateInSampleSize(w, h)
            val sampledMax = maxOf((w + sample - 1) / sample, (h + sample - 1) / sample)
            assertNotEquals(1, sample)
            assert(sampledMax <= 4096) { "Expected sampled max <= 4096 for ${w}x$h with sample=$sample, got $sampledMax" }
        }
    }

    @Test
    fun decodeSampledBitmapFromEncryptedStream_decodesEncryptedVaultImageWithinBounds(): Unit = runBlocking {
        val file = insertEncryptedVaultImage(id = "v_decode_ok", displayName = "تست دیکود")
        val decoded = decodeSampledBitmapFromEncryptedStream(
            openStream = { viewModel.openVaultFileDecryptedStream(file) }
        )
        assertEquals(32, decoded.width)
        assertEquals(32, decoded.height)
    }
}
