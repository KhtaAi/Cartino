package com.example

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.view.WindowManager
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CartinoDatabase
import com.example.data.model.ClipboardItem
import com.example.ui.CartinoViewModel
import com.example.ui.MainScreen
import com.example.ui.screens.ClipboardScreen
import com.example.ui.screens.SecuritySettingsScreen
import com.example.ui.theme.CartinoTheme
import com.example.util.ClipboardMediaStorage
import com.example.util.ClipboardVaultManager
import com.example.util.SecurityManager
import coil.request.CachePolicy
import com.example.ui.components.ClipboardImageRequests
import com.example.ui.components.buildClipboardImageRequest
import com.example.util.ClipboardAutoClearManager
import com.example.util.SyncLogger
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBiometricManager
import org.robolectric.shadows.ShadowToast
import java.io.File
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ClipboardMediaUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var application: Application
    private lateinit var db: CartinoDatabase
    private lateinit var viewModel: CartinoViewModel
    private lateinit var systemClipboard: ClipboardManager
    private lateinit var tempSourceDir: File
    private lateinit var mediaSecretKey: SecretKey
    private val activeControllers = mutableListOf<ActivityController<out Activity>>()

    private class FakeOpenDocumentRegistryOwner(
        private val onOpenDocumentResult: (mimeTypes: Array<String>) -> Uri? = { null }
    ) : ActivityResultRegistryOwner {
        var lastMimeTypes: Array<String>? = null

        override val activityResultRegistry: ActivityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?
            ) {
                if (contract is ActivityResultContracts.OpenDocument) {
                    @Suppress("UNCHECKED_CAST")
                    val mimeTypes = input as? Array<String> ?: emptyArray()
                    lastMimeTypes = mimeTypes
                    dispatchResult(requestCode, onOpenDocumentResult(mimeTypes))
                } else {
                    dispatchResult(requestCode, null)
                }
            }
        }
    }

    @Before
    fun setup(): Unit = runBlocking {
        application = ApplicationProvider.getApplicationContext()
        application.getSharedPreferences(ClipboardVaultManager.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        ShadowBiometricManager.reset()
        val biometricMgr = application.getSystemService(android.hardware.biometrics.BiometricManager::class.java)
        Shadow.extract<ShadowBiometricManager>(biometricMgr).setCanAuthenticate(false)
        ShadowToast.reset()
        resetFileProviderCacheForTesting()
        CcbPickerActivity.biometricAuthenticateOverride = null
        CcbPickerActivity.decryptItemOverride = null

        tempSourceDir = File(application.cacheDir, "clipboard_media_ui_test_src").apply {
            deleteRecursively()
            mkdirs()
        }
        ClipboardMediaStorage.getMediaDirectory(application).deleteRecursively()
        File(application.cacheDir, "shared_clipboard_images").deleteRecursively()

        val keyGen = KeyGenerator.getInstance("AES")
        keyGen.init(256)
        setSecurityManagerTestKey(keyGen.generateKey())
        mediaSecretKey = keyGen.generateKey()
        ClipboardMediaStorage.setTestKeyProviderForTesting { mediaSecretKey }
        ClipboardMediaStorage.setTestAvailableSpaceProviderForTesting(null)

        db = CartinoDatabase.getDatabase(application)
        db.clipboardDao().clearAllItems()
        db.clipboardDao().clearAllGroups()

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
        ClipboardAutoClearManager.cancelPendingClearForTesting()
        ClipboardVaultManager.awaitPendingJobsForTesting()
        CcbPickerActivity.biometricAuthenticateOverride = null
        CcbPickerActivity.decryptItemOverride = null
        ShadowBiometricManager.reset()
        ShadowToast.reset()
        db.clipboardDao().clearAllItems()
        db.clipboardDao().clearAllGroups()
        setSecurityManagerTestKey(null)
        ClipboardMediaStorage.setTestAvailableSpaceProviderForTesting(null)
        ClipboardMediaStorage.setTestKeyProviderForTesting(null)
        ClipboardMediaStorage.getMediaDirectory(application).deleteRecursively()
        File(application.cacheDir, "shared_clipboard_images").deleteRecursively()
        tempSourceDir.deleteRecursively()
        resetFileProviderCacheForTesting()
    }

    private fun resetFileProviderCacheForTesting() {
        runCatching {
            FileProvider::class.java.declaredFields
                .filter {
                    java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                        MutableMap::class.java.isAssignableFrom(it.type)
                }
                .forEach { field ->
                    field.isAccessible = true
                    (field.get(null) as? MutableMap<*, *>)?.clear()
                }
        }
    }

    private fun setSecurityManagerTestKey(key: SecretKey?) {
        val field = SecurityManager::class.java.getDeclaredField("cachedSecretKey")
        field.isAccessible = true
        field.set(SecurityManager, key)
    }

    private fun createSamplePngFile(fileName: String = "sample.png", width: Int = 24, height: Int = 24): File {
        val file = File(tempSourceDir, fileName)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.rgb(32, 140, 210))
        file.outputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bitmap.recycle()
        return file
    }

    private fun waitForTag(tag: String, useUnmergedTree: Boolean = false, timeoutMs: Long = 10_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (composeTestRule.onAllNodesWithTag(tag, useUnmergedTree = useUnmergedTree)
                    .fetchSemanticsNodes().isNotEmpty()
            ) {
                composeTestRule.waitForIdle()
                return
            }
            Thread.sleep(20)
        }
        composeTestRule.onNodeWithTag(tag, useUnmergedTree = useUnmergedTree).assertExists()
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
    fun addItemSheet_isTextOnly_hasOnlyNameContentDirection_andNoImageOrSensitiveControls(): Unit = runBlocking {
        composeTestRule.setContent {
            CartinoTheme {
                ClipboardScreen(viewModel = viewModel)
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_fab").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_fab_new_item").performClick()
        waitForTag("clipboard_item_name_input")

        composeTestRule.onNodeWithTag("clipboard_item_name_input").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_item_content_input").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_item_direction_auto").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_item_direction_rtl").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_item_direction_ltr").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_item_save").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_item_cancel").assertIsDisplayed()

        // No image mode switch, image picker, image preview, image error, or sensitive switch
        composeTestRule.onNodeWithTag("clipboard_item_mode_switch").assertDoesNotExist()
        composeTestRule.onNodeWithTag("clipboard_item_mode_text").assertDoesNotExist()
        composeTestRule.onNodeWithTag("clipboard_item_mode_image").assertDoesNotExist()
        composeTestRule.onNodeWithTag("clipboard_item_image_picker").assertDoesNotExist()
        composeTestRule.onNodeWithTag("clipboard_item_image_preview").assertDoesNotExist()
        composeTestRule.onNodeWithTag("clipboard_item_image_error").assertDoesNotExist()
        composeTestRule.onNodeWithTag("clipboard_item_sensitive_switch").assertDoesNotExist()
        composeTestRule.onNodeWithText("انتخاب تصویر از گالری/فایل").assertDoesNotExist()
        composeTestRule.onNodeWithText("محرمانه").assertDoesNotExist()
    }

    @Test
    fun imageItemMenu_forPermanentAndRecent_hidesEdit_andKeepsViewShareSavePermanentAndDelete(): Unit = runBlocking {
        val permPng = createSamplePngFile("perm_menu.png")
        val recentPng = createSamplePngFile("recent_menu.png")

        val permItem = ClipboardVaultManager.savePermanentImageFromUri(
            context = application,
            uri = Uri.fromFile(permPng),
            groupId = null,
            name = "تصویر دائمی منو",
            isSensitive = false
        )!!
        val recentItem = ClipboardVaultManager.recordImageCopy(
            context = application,
            uri = Uri.fromFile(recentPng),
            name = "تصویر اخیر منو",
            isSensitive = false,
            respectInAppCapturePref = false
        )!!

        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        activeControllers.add(controller)
        val hostActivity = controller.get()

        composeTestRule.setContent {
            CompositionLocalProvider(LocalContext provides hostActivity) {
                CartinoTheme {
                    ClipboardScreen(viewModel = viewModel)
                }
            }
        }
        composeTestRule.waitForIdle()

        // Permanent image item menu: no Edit; View, Share, Delete exist and Share launches FileProvider chooser
        waitForTag("clipboard_item_menu_${permItem.id}")
        composeTestRule.onNodeWithTag("clipboard_item_menu_${permItem.id}").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_item_edit_${permItem.id}").assertDoesNotExist()
        composeTestRule.onNodeWithText("ویرایش").assertDoesNotExist()
        composeTestRule.onNodeWithTag("clipboard_item_view_${permItem.id}").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_item_share_${permItem.id}").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_item_delete_${permItem.id}").assertIsDisplayed()

        composeTestRule.onNodeWithTag("clipboard_item_share_${permItem.id}").performClick()
        composeTestRule.waitForIdle()

        val deadline = System.currentTimeMillis() + 10_000L
        var startedIntent: Intent? = null
        while (System.currentTimeMillis() < deadline && startedIntent == null) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            composeTestRule.waitForIdle()
            startedIntent = Shadows.shadowOf(hostActivity).nextStartedActivity
                ?: Shadows.shadowOf(application).nextStartedActivity
            if (startedIntent == null) Thread.sleep(20)
        }
        assertNotNull("Share chooser intent should be launched from menu", startedIntent)
        assertEquals(Intent.ACTION_CHOOSER, startedIntent!!.action)
        @Suppress("DEPRECATION")
        val sendIntent: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            startedIntent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        } else {
            startedIntent.getParcelableExtra(Intent.EXTRA_INTENT)
        }
        assertNotNull(sendIntent)
        assertEquals(Intent.ACTION_SEND, sendIntent!!.action)
        assertTrue(sendIntent.type?.startsWith("image/") == true)
        assertEquals(
            "CLIPBOARD_SENTINEL",
            systemClipboard.primaryClip?.getItemAt(0)?.text?.toString()
        )

        // Recent image item menu: no Edit; SavePermanent, View, Share, Delete exist and Delete removes item
        composeTestRule.onNodeWithTag("clipboard_recent_row").performScrollTo().performClick()
        waitForTag("clipboard_item_menu_${recentItem.id}")
        composeTestRule.onNodeWithTag("clipboard_item_menu_${recentItem.id}").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_item_edit_${recentItem.id}").assertDoesNotExist()
        composeTestRule.onNodeWithText("ویرایش").assertDoesNotExist()
        composeTestRule.onNodeWithTag("clipboard_item_save_permanent_${recentItem.id}").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_item_view_${recentItem.id}").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_item_share_${recentItem.id}").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_item_delete_${recentItem.id}").assertIsDisplayed()

        composeTestRule.onNodeWithTag("clipboard_item_delete_${recentItem.id}").performClick()
        waitForTagDisappear("clipboard_item_${recentItem.id}")
        assertNull(db.clipboardDao().getItemById(recentItem.id))
        assertFalse(ClipboardMediaStorage.exists(application, recentItem.storageName!!))
    }

    @Test
    fun imageItemRowClick_opensFullscreenViewer_andNeverOpensEditSheet(): Unit = runBlocking {
        val pngFile = createSamplePngFile("row_click_viewer.png")
        val imageItem = ClipboardVaultManager.savePermanentImageFromUri(
            context = application,
            uri = Uri.fromFile(pngFile),
            groupId = null,
            name = "کلیک تصویر",
            isSensitive = false
        )!!

        composeTestRule.setContent {
            CartinoTheme {
                ClipboardScreen(viewModel = viewModel)
            }
        }
        waitForTag("clipboard_item_${imageItem.id}")

        composeTestRule.onNodeWithTag("clipboard_item_${imageItem.id}").performScrollTo().performClick()
        waitForTag("clipboard_image_viewer_dialog")

        composeTestRule.onNodeWithTag("clipboard_image_viewer_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_item_name_input").assertDoesNotExist()
        composeTestRule.onNodeWithTag("clipboard_item_content_input").assertDoesNotExist()
        composeTestRule.onNodeWithTag("clipboard_item_save").assertDoesNotExist()
        assertEquals(
            "CLIPBOARD_SENTINEL",
            systemClipboard.primaryClip?.getItemAt(0)?.text?.toString()
        )
    }

    @Test
    fun textItemMenu_stillShowsEdit_andTextSheetSavesEdits(): Unit = runBlocking {
        val textItem = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "TEXT_BEFORE_EDIT",
            groupId = null,
            name = "متن قبل ویرایش",
            direction = ClipboardItem.DIRECTION_AUTO,
            isSensitive = true
        )!!

        composeTestRule.setContent {
            CartinoTheme {
                ClipboardScreen(viewModel = viewModel)
            }
        }
        waitForTag("clipboard_item_menu_${textItem.id}")

        composeTestRule.onNodeWithTag("clipboard_item_menu_${textItem.id}").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_item_view_${textItem.id}").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_item_edit_${textItem.id}").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_item_delete_${textItem.id}").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_item_share_${textItem.id}").assertDoesNotExist()

        composeTestRule.onNodeWithTag("clipboard_item_edit_${textItem.id}").performClick()
        waitForTag("clipboard_item_name_input")

        composeTestRule.onNodeWithTag("clipboard_item_mode_switch").assertDoesNotExist()
        composeTestRule.onNodeWithTag("clipboard_item_sensitive_switch").assertDoesNotExist()

        composeTestRule.onNodeWithTag("clipboard_item_name_input").performScrollTo().performTextReplacement("متن ویرایش‌شده")
        composeTestRule.onNodeWithTag("clipboard_item_content_input").performScrollTo().performTextReplacement("TEXT_AFTER_EDIT")
        composeTestRule.onNodeWithTag("clipboard_item_direction_rtl").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("clipboard_item_save").performClick()

        waitForTagDisappear("clipboard_item_save")
        composeTestRule.waitUntil(5_000L) {
            runBlocking {
                db.clipboardDao().getItemById(textItem.id)?.name == "متن ویرایش‌شده"
            }
        }

        val updated = db.clipboardDao().getItemById(textItem.id)!!
        assertFalse(updated.isImage)
        assertTrue(updated.isSensitive)
        assertEquals("متن ویرایش‌شده", updated.name)
        assertEquals("TEXT_AFTER_EDIT", updated.decrypted().content)
        assertEquals(ClipboardItem.DIRECTION_RTL, updated.direction)
    }

    @Test
    fun clipboardItemRow_forImage_displaysThumbnail_andSensitiveLockMask(): Unit = runBlocking {
        val normalPng = createSamplePngFile("normal.png")
        val sensitivePng = createSamplePngFile("secret.png")

        val normalItem = ClipboardVaultManager.savePermanentImageFromUri(
            context = application,
            uri = Uri.fromFile(normalPng),
            groupId = null,
            name = "تصویر عادی",
            isSensitive = false
        )!!
        val sensitiveItem = ClipboardVaultManager.savePermanentImageFromUri(
            context = application,
            uri = Uri.fromFile(sensitivePng),
            groupId = null,
            name = "تصویر محرمانه",
            isSensitive = true
        )!!

        composeTestRule.setContent {
            CartinoTheme {
                ClipboardScreen(viewModel = viewModel)
            }
        }
        composeTestRule.waitForIdle()

        waitForTag("clipboard_item_${normalItem.id}")
        composeTestRule.onNodeWithTag("clipboard_item_${normalItem.id}").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_item_thumbnail_${normalItem.id}", useUnmergedTree = true)
            .assertIsDisplayed()
        assertEquals(
            0,
            composeTestRule.onAllNodesWithTag(
                "clipboard_item_thumbnail_mask_${normalItem.id}",
                useUnmergedTree = true
            ).fetchSemanticsNodes().size
        )

        composeTestRule.onNodeWithTag("clipboard_item_${sensitiveItem.id}").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_item_thumbnail_${sensitiveItem.id}", useUnmergedTree = true)
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_item_thumbnail_mask_${sensitiveItem.id}", useUnmergedTree = true)
            .assertIsDisplayed()
    }

    @Test
    fun fullscreenImageViewer_opensOnClick_enforcesFlagSecureForSensitive_sharesViaFileProvider_noCopy_andCloses(): Unit =
        runBlocking {
            val pngFile = createSamplePngFile("sensitive_doc.png")
            val item = ClipboardVaultManager.savePermanentImageFromUri(
                context = application,
                uri = Uri.fromFile(pngFile),
                groupId = null,
                name = "سند محرمانه",
                isSensitive = true
            )!!

            val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
            activeControllers.add(controller)
            val hostActivity = controller.get()

            composeTestRule.setContent {
                CompositionLocalProvider(LocalContext provides hostActivity) {
                    CartinoTheme {
                        ClipboardScreen(viewModel = viewModel)
                    }
                }
            }
            composeTestRule.waitForIdle()

            assertEquals(0, hostActivity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)

            waitForTag("clipboard_item_${item.id}")
            composeTestRule.onNodeWithTag("clipboard_item_${item.id}").performScrollTo().performClick()

            waitForTag("clipboard_image_viewer_dialog")
            composeTestRule.onNodeWithTag("clipboard_image_viewer_content").assertIsDisplayed()
            composeTestRule.onNodeWithTag("clipboard_image_viewer_share").assertIsDisplayed()
            composeTestRule.onNodeWithTag("clipboard_image_viewer_close").assertIsDisplayed()
            composeTestRule.onNodeWithTag("clipboard_image_viewer_sensitive_badge").assertIsDisplayed()

            // Must NEVER expose a Copy button for image items
            assertEquals(0, composeTestRule.onAllNodesWithTag("clipboard_viewer_copy").fetchSemanticsNodes().size)

            // FLAG_SECURE must be active on host activity while viewing a sensitive image
            assertNotEquals(0, hostActivity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)

            // Wait until image finished decrypting and Share button is enabled, then click Share
            composeTestRule.waitUntil(10_000L) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                composeTestRule.waitForIdle()
                val hasError = composeTestRule.onAllNodesWithTag("clipboard_image_viewer_content")
                    .fetchSemanticsNodes().isNotEmpty() &&
                    runCatching {
                        composeTestRule.onNodeWithText("خطا در رمزگشایی", substring = true).assertIsDisplayed()
                    }.isSuccess
                if (hasError) {
                    throw AssertionError("ClipboardImageViewerDialog showed decryption loadError!")
                }
                runCatching {
                    composeTestRule.onNodeWithTag("clipboard_image_viewer_share").assertIsEnabled()
                }.isSuccess
            }
            composeTestRule.onNodeWithTag("clipboard_image_viewer_share").performClick()
            composeTestRule.waitForIdle()

            val deadline = System.currentTimeMillis() + 10_000L
            var startedIntent: Intent? = null
            while (System.currentTimeMillis() < deadline && startedIntent == null) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                composeTestRule.waitForIdle()
                startedIntent = Shadows.shadowOf(hostActivity).nextStartedActivity
                    ?: Shadows.shadowOf(application).nextStartedActivity
                if (startedIntent == null) Thread.sleep(20)
            }
            assertNotNull(
                "Share intent was not started; latestToast=${ShadowToast.getTextOfLatestToast()}",
                startedIntent
            )
            assertEquals(Intent.ACTION_CHOOSER, startedIntent!!.action)

            @Suppress("DEPRECATION")
            val sendIntent: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                startedIntent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                startedIntent.getParcelableExtra(Intent.EXTRA_INTENT)
            }
            assertNotNull(sendIntent)
            assertEquals(Intent.ACTION_SEND, sendIntent!!.action)
            assertTrue(sendIntent.type?.startsWith("image/") == true)
            assertTrue((sendIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)

            @Suppress("DEPRECATION")
            val sharedUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                sendIntent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                sendIntent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            assertNotNull(sharedUri)
            assertEquals("content", sharedUri!!.scheme)
            assertEquals("${application.packageName}.fileprovider", sharedUri.authority)

            // Close viewer -> FLAG_SECURE reverts to global setting (false) and temp files are cleaned
            composeTestRule.onNodeWithTag("clipboard_image_viewer_close").performClick()
            waitForTagDisappear("clipboard_image_viewer_dialog")
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertEquals(0, hostActivity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
            val sharedDir = File(application.cacheDir, "shared_clipboard_images")
            assertEquals(0, sharedDir.listFiles()?.size ?: 0)
            assertEquals(
                "CLIPBOARD_SENTINEL",
                systemClipboard.primaryClip?.getItemAt(0)?.text?.toString()
            )
        }

    @Test
    fun ccbPicker_clickingImageItem_inEditableAndReadOnlyModes_showsToastAndFinishesCanceled(): Unit = runBlocking {
        val pngFile = createSamplePngFile("ccb_img.png")
        val savedImage = ClipboardVaultManager.savePermanentImageFromUri(
            context = application,
            uri = Uri.fromFile(pngFile),
            groupId = null,
            name = "تصویر برای CCB",
            isSensitive = false
        )!!

        listOf(false, true).forEach { isReadOnly ->
            ShadowToast.reset()
            val intent = Intent().apply {
                action = Intent.ACTION_PROCESS_TEXT
                type = "text/plain"
                putExtra(Intent.EXTRA_PROCESS_TEXT, "selected-text")
                putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, isReadOnly)
            }
            val controller = Robolectric.buildActivity(CcbPickerActivity::class.java, intent).setup()
            activeControllers.add(controller)
            val activity = controller.get()

            composeTestRule.waitUntil(5_000L) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                composeTestRule.onAllNodesWithTag("ccb_item_${savedImage.id}").fetchSemanticsNodes().isNotEmpty()
            }
            composeTestRule.onNodeWithTag("ccb_item_${savedImage.id}").assertIsDisplayed().performClick()

            val finishDeadline = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < finishDeadline && !activity.isFinishing) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20)
            }

            assertTrue(activity.isFinishing)
            val shadow = Shadows.shadowOf(activity)
            assertEquals(Activity.RESULT_CANCELED, shadow.resultCode)
            assertNull(shadow.resultIntent?.getStringExtra(Intent.EXTRA_PROCESS_TEXT))
            assertEquals(
                "تصویر در کلیپ‌بورد قرار گرفت؛ در فیلد مقصد Paste کنید",
                ShadowToast.getTextOfLatestToast()
            )
            val clipUri = systemClipboard.primaryClip?.getItemAt(0)?.uri
            assertNotNull(clipUri)
            assertEquals("content", clipUri!!.scheme)
            assertEquals("${application.packageName}.fileprovider", clipUri.authority)
            ClipboardAutoClearManager.cancelPendingClearForTesting()
            File(application.cacheDir, "shared_clipboard_images").deleteRecursively()
            systemClipboard.setPrimaryClip(ClipData.newPlainText("sentinel", "CLIPBOARD_SENTINEL"))
            controller.pause().stop().destroy()
            activeControllers.remove(controller)
        }
    }

    @Test
    fun foregroundImageHook_onAppResumedUnlockedForImage_andMainScreenResume_capturesRecentImage(): Unit =
        runBlocking {
            val sharedDir = File(application.cacheDir, "shared_clipboard_images").apply { mkdirs() }
            val pngFile = File(sharedDir, "copied_from_gallery.png")
            val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            pngFile.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()

            val clipUri = FileProvider.getUriForFile(
                application,
                "${application.packageName}.fileprovider",
                pngFile
            )
            systemClipboard.setPrimaryClip(ClipData.newRawUri("img", clipUri))

            // 1) When readSystemClipboardOnOpen is disabled -> must NOT record
            ClipboardVaultManager.setReadSystemClipboardOnOpenEnabled(application, false)
            ClipboardVaultManager.onAppResumedUnlockedForImage(application, nowMillis = 10_000L).join()
            assertEquals(0, db.clipboardDao().countRecentItems())

            // 2) Enable readOnOpen, lock MainScreen -> ON_RESUME must NOT capture while locked
            ClipboardVaultManager.setReadSystemClipboardOnOpenEnabled(application, true)
            val biometricMgr = application.getSystemService(android.hardware.biometrics.BiometricManager::class.java)
            Shadow.extract<ShadowBiometricManager>(biometricMgr).setCanAuthenticate(true)

            val controller = Robolectric.buildActivity(FragmentActivity::class.java).create().start()
            activeControllers.add(controller)
            val hostActivity = controller.get()

            val lockedOwner = object : LifecycleOwner {
                val registry = LifecycleRegistry(this)
                override val lifecycle: Lifecycle get() = registry
            }
            lockedOwner.registry.currentState = Lifecycle.State.STARTED

            val unlockedOwner = object : LifecycleOwner {
                val registry = LifecycleRegistry(this)
                override val lifecycle: Lifecycle get() = registry
            }
            unlockedOwner.registry.currentState = Lifecycle.State.STARTED

            val lockedVm = CartinoViewModel(application)
            lockedVm.toggleBiometricEnabled(true)

            val unlockedVm = CartinoViewModel(application)
            unlockedVm.toggleBiometricEnabled(false)

            var showUnlockedScreen by mutableStateOf(false)

            composeTestRule.setContent {
                if (!showUnlockedScreen) {
                    CompositionLocalProvider(
                        LocalContext provides hostActivity,
                        LocalLifecycleOwner provides lockedOwner
                    ) {
                        CartinoTheme {
                            MainScreen(viewModel = lockedVm)
                        }
                    }
                } else {
                    CompositionLocalProvider(LocalLifecycleOwner provides unlockedOwner) {
                        CartinoTheme {
                            MainScreen(viewModel = unlockedVm)
                        }
                    }
                }
            }
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithText("مخزن امن کارتینو قفل است").assertIsDisplayed()

            composeTestRule.runOnUiThread {
                lockedOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }
            composeTestRule.waitForIdle()
            ClipboardVaultManager.awaitPendingJobsForTesting()
            assertEquals(0, db.clipboardDao().countRecentItems())

            // 3) Switch MainScreen to unlocked -> ON_RESUME captures system image clip into recent items
            Shadow.extract<ShadowBiometricManager>(biometricMgr).setCanAuthenticate(false)
            showUnlockedScreen = true
            composeTestRule.waitForIdle()

            composeTestRule.runOnUiThread {
                unlockedOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }
            composeTestRule.waitForIdle()
            ClipboardVaultManager.awaitPendingJobsForTesting()

            val recents = ClipboardVaultManager.observeRecentItems(application).first()
            assertEquals(1, recents.size)
            val captured = recents.single()
            assertTrue(captured.isImage)
            assertTrue(captured.isRecent)
            assertFalse(captured.storageName.isNullOrBlank())
            assertTrue(ClipboardMediaStorage.exists(application, captured.storageName!!))
        }

    @Test
    fun clipboardBackupSection_displaysCclipImageExclusionNote() {
        val registryOwner = FakeOpenDocumentRegistryOwner()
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

        composeTestRule.onNodeWithTag("clipboard_backup_image_note")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNode(
            hasAnyAncestor(hasTestTag("clipboard_backup_image_note")) and hasText(".cclip", substring = true),
            useUnmergedTree = true
        ).assertIsDisplayed()
        composeTestRule.onNode(
            hasAnyAncestor(hasTestTag("clipboard_backup_image_note")) and hasText("تصویری", substring = true),
            useUnmergedTree = true
        ).assertIsDisplayed()
    }

    @Test
    fun buildClipboardImageRequest_disablesBothDiskAndMemoryCachePolicies() {
        val sampleBytes = byteArrayOf(10, 20, 30, 40)
        val request = buildClipboardImageRequest(application, sampleBytes)
        assertEquals(CachePolicy.DISABLED, request.diskCachePolicy)
        assertEquals(CachePolicy.DISABLED, request.memoryCachePolicy)
        assertEquals(sampleBytes, request.data)

        val objectRequest = ClipboardImageRequests.buildSecureImageRequest(
            context = application,
            data = sampleBytes
        )
        assertEquals(CachePolicy.DISABLED, objectRequest.diskCachePolicy)
        assertEquals(CachePolicy.DISABLED, objectRequest.memoryCachePolicy)
        assertEquals(sampleBytes, objectRequest.data)
    }

    @Test
    fun cleanupOrphanClipboardMediaFiles_logsWithClipboardMediaTag_andDeletesOrphanFile(): Unit = runBlocking {
        SyncLogger.clear()
        val mediaDir = ClipboardMediaStorage.getMediaDirectory(application).apply { mkdirs() }
        val orphanFile = File(mediaDir, "orphan_test_media.cmedia").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        }
        assertTrue("Orphan file must exist initially", orphanFile.exists())

        val latch = CountDownLatch(1)
        var callbackDeletedCount = -1
        var callbackFreedBytes = -1L
        var callbackError: String? = null

        viewModel.cleanupOrphanClipboardMediaFiles(
            onSuccess = { deletedCount, freedBytes ->
                callbackDeletedCount = deletedCount
                callbackFreedBytes = freedBytes
                latch.countDown()
            },
            onError = { err ->
                callbackError = err
                latch.countDown()
            }
        )

        val deadline = System.currentTimeMillis() + 10_000L
        while (System.currentTimeMillis() < deadline && latch.count > 0) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertEquals("cleanupOrphanClipboardMediaFiles timed out", 0L, latch.count)
        assertNull("cleanupOrphanClipboardMediaFiles failed with error: $callbackError", callbackError)
        assertEquals(1, callbackDeletedCount)
        assertEquals(5L, callbackFreedBytes)
        assertFalse("Orphan file should be deleted", orphanFile.exists())

        val logsText = SyncLogger.getAllLogsText()
        assertTrue(
            "Logs must contain [CLIPBOARD_MEDIA] tag. Got: $logsText",
            logsText.contains("[CLIPBOARD_MEDIA]")
        )
        assertTrue(
            "Logs must contain cleanup summary. Got: $logsText",
            logsText.contains("پاکسازی فایل‌های یتیم رسانه کلیپ‌بورد انجام شد")
        )
    }
}

