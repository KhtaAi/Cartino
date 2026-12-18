package com.example

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import coil.request.CachePolicy
import com.example.data.local.CartinoDatabase
import com.example.ui.components.buildClipboardImageRequest
import com.example.util.ClipboardAutoClearManager
import com.example.util.ClipboardMediaStorage
import com.example.util.ClipboardVaultManager
import com.example.util.SecurityManager
import com.example.util.SyncLogger
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
import org.robolectric.shadows.ShadowBiometricManager
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import org.robolectric.shadow.api.Shadow
import java.io.File
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CcbImageDeliveryTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var application: Application
    private lateinit var db: CartinoDatabase
    private lateinit var systemClipboard: ClipboardManager
    private lateinit var tempSourceDir: File
    private lateinit var mediaSecretKey: SecretKey
    private val activeControllers = mutableListOf<ActivityController<CcbPickerActivity>>()

    @Before
    fun setup(): Unit = runBlocking {
        application = ApplicationProvider.getApplicationContext()
        application.getSharedPreferences(ClipboardVaultManager.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        application.getSharedPreferences("cartino_prefs", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        ShadowBiometricManager.reset()
        val biometricMgr = application.getSystemService(android.hardware.biometrics.BiometricManager::class.java)
        Shadow.extract<ShadowBiometricManager>(biometricMgr).setCanAuthenticate(false)
        ShadowToast.reset()
        SyncLogger.clear()
        ClipboardAutoClearManager.cancelPendingClearForTesting()
        resetFileProviderCacheForTesting()
        CcbPickerActivity.biometricAuthenticateOverride = null
        CcbPickerActivity.decryptItemOverride = null

        tempSourceDir = File(application.cacheDir, "ccb_image_delivery_test_src").apply {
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
        systemClipboard.setPrimaryClip(ClipData.newPlainText("sentinel", "SYS_SENTINEL"))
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
        ShadowLooper.idleMainLooper()
        db.clipboardDao().clearAllItems()
        db.clipboardDao().clearAllGroups()
        setSecurityManagerTestKey(null)
        ClipboardMediaStorage.setTestKeyProviderForTesting(null)
        ClipboardMediaStorage.setTestAvailableSpaceProviderForTesting(null)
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

    private fun createSamplePngFile(
        fileName: String,
        color: Int = Color.rgb(25, 135, 220)
    ): File {
        val file = File(tempSourceDir, fileName)
        val bitmap = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        file.outputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bitmap.recycle()
        return file
    }

    private fun launchPicker(readOnly: Boolean = false): ActivityController<CcbPickerActivity> {
        val intent = Intent().apply {
            action = Intent.ACTION_PROCESS_TEXT
            type = "text/plain"
            putExtra(Intent.EXTRA_PROCESS_TEXT, "selected-text")
            putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, readOnly)
        }
        val controller = Robolectric.buildActivity(CcbPickerActivity::class.java, intent).setup()
        activeControllers.add(controller)
        ShadowLooper.idleMainLooper()
        composeTestRule.waitForIdle()
        return controller
    }

    private fun waitForTag(
        tag: String,
        useUnmergedTree: Boolean = false,
        timeoutMs: Long = 10_000L
    ) {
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

    private fun waitUntilActivityFinishing(activity: Activity, timeoutMs: Long = 10_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && !activity.isFinishing) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            composeTestRule.waitForIdle()
            Thread.sleep(20)
        }
        assertTrue("Activity should be finishing", activity.isFinishing)
    }

    @Test
    fun ccbPicker_imageRows_showThumbnailWithNoCacheRequest_andSensitiveImageShowsLockMask(): Unit =
        runBlocking {
            val normalFile = createSamplePngFile("ccb_thumb_normal.png", Color.GREEN)
            val sensitiveFile = createSamplePngFile("ccb_thumb_sensitive.png", Color.RED)

            val normalImage = ClipboardVaultManager.savePermanentImageFromUri(
                context = application,
                uri = Uri.fromFile(normalFile),
                groupId = null,
                name = "رسید عادی",
                isSensitive = false
            )!!
            val sensitiveImage = ClipboardVaultManager.savePermanentImageFromUri(
                context = application,
                uri = Uri.fromFile(sensitiveFile),
                groupId = null,
                name = "رسید محرمانه",
                isSensitive = true
            )!!

            val req = buildClipboardImageRequest(application, normalFile.readBytes())
            assertEquals(CachePolicy.DISABLED, req.memoryCachePolicy)
            assertEquals(CachePolicy.DISABLED, req.diskCachePolicy)

            launchPicker()

            waitForTag("ccb_item_${normalImage.id}")
            composeTestRule.onNodeWithTag("ccb_item_${normalImage.id}").performScrollTo().assertIsDisplayed()
            composeTestRule.onNodeWithTag("ccb_item_thumbnail_${normalImage.id}", useUnmergedTree = true)
                .assertIsDisplayed()
            waitForTag("ccb_item_thumbnail_image_${normalImage.id}", useUnmergedTree = true)
            composeTestRule.onNodeWithTag("ccb_item_thumbnail_image_${normalImage.id}", useUnmergedTree = true)
                .assertIsDisplayed()
            assertEquals(
                0,
                composeTestRule.onAllNodesWithTag(
                    "ccb_item_thumbnail_mask_${normalImage.id}",
                    useUnmergedTree = true
                ).fetchSemanticsNodes().size
            )

            composeTestRule.onNodeWithTag("ccb_item_${sensitiveImage.id}").performScrollTo().assertIsDisplayed()
            composeTestRule.onNodeWithTag("ccb_item_thumbnail_${sensitiveImage.id}", useUnmergedTree = true)
                .assertIsDisplayed()
            composeTestRule.onNodeWithTag("ccb_item_thumbnail_mask_${sensitiveImage.id}", useUnmergedTree = true)
                .assertIsDisplayed()
            assertEquals(
                0,
                composeTestRule.onAllNodesWithTag(
                    "ccb_item_thumbnail_image_${sensitiveImage.id}",
                    useUnmergedTree = true
                ).fetchSemanticsNodes().size
            )
        }

    @Test
    fun ccbPicker_clickingNonSensitiveImage_inEditableAndReadOnlyModes_setsFileProviderUriClip_showsToast_createsTempFile_andFinishesCanceled(): Unit =
        runBlocking {
            val pngFile = createSamplePngFile("ccb_deliver.png", Color.BLUE)
            val expectedBytes = pngFile.readBytes()
            val savedImage = ClipboardVaultManager.savePermanentImageFromUri(
                context = application,
                uri = Uri.fromFile(pngFile),
                groupId = null,
                name = "کارت تصویری",
                isSensitive = false
            )!!

            listOf(false, true).forEach { isReadOnly ->
                ShadowToast.reset()
                ClipboardAutoClearManager.cancelPendingClearForTesting()
                File(application.cacheDir, "shared_clipboard_images").deleteRecursively()
                systemClipboard.setPrimaryClip(ClipData.newPlainText("sentinel", "SYS_SENTINEL"))

                val controller = launchPicker(readOnly = isReadOnly)
                val activity = controller.get()

                waitForTag("ccb_item_${savedImage.id}")
                composeTestRule.onNodeWithTag("ccb_item_${savedImage.id}").performClick()

                waitUntilActivityFinishing(activity)

                val shadow = Shadows.shadowOf(activity)
                assertEquals(Activity.RESULT_CANCELED, shadow.resultCode)
                assertNull(shadow.resultIntent?.getStringExtra(Intent.EXTRA_PROCESS_TEXT))
                assertEquals(
                    "تصویر در کلیپ‌بورد قرار گرفت؛ در فیلد مقصد Paste کنید",
                    ShadowToast.getTextOfLatestToast()
                )

                val primaryClip = systemClipboard.primaryClip
                assertNotNull(primaryClip)
                assertEquals(1, primaryClip!!.itemCount)
                val clipUri = primaryClip.getItemAt(0).uri
                assertNotNull(clipUri)
                assertEquals("content", clipUri!!.scheme)
                assertEquals("${application.packageName}.fileprovider", clipUri.authority)
                assertTrue(
                    "Expected MIME description to include image/*, got mimeCount=${primaryClip.description.mimeTypeCount}",
                    (0 until primaryClip.description.mimeTypeCount).any { idx ->
                        primaryClip.description.getMimeType(idx).startsWith("image/")
                    }
                )

                val deliveredBytes = application.contentResolver.openInputStream(clipUri)?.use {
                    it.readBytes()
                }
                assertArrayEquals(expectedBytes, deliveredBytes)

                val sharedDir = File(application.cacheDir, "shared_clipboard_images")
                val tempFiles = sharedDir.listFiles()?.filter { it.isFile }.orEmpty()
                assertEquals(1, tempFiles.size)
                assertEquals(clipUri.lastPathSegment, tempFiles.single().name)
                assertEquals(0, db.clipboardDao().countRecentItems())

                controller.pause().stop().destroy()
                activeControllers.remove(controller)
            }
        }

    @Test
    fun ccbPicker_autoClearAfterDelay_clearsImageClipAndDeletesTempFile_andRespectsDisabledSetting(): Unit =
        runBlocking {
            val pngFile = createSamplePngFile("ccb_autoclear.png", Color.CYAN)
            val savedImage = ClipboardVaultManager.savePermanentImageFromUri(
                context = application,
                uri = Uri.fromFile(pngFile),
                groupId = null,
                name = "تصویر با تایمر",
                isSensitive = false
            )!!

            // Part A: Enabled auto-clear (10 seconds) -> clears clip AND deletes temp file
            application.getSharedPreferences("cartino_prefs", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("clipboard_auto_clear_enabled", true)
                .putInt("clipboard_auto_clear_seconds", 10)
                .commit()

            val controller1 = launchPicker(readOnly = false)
            val activity1 = controller1.get()
            waitForTag("ccb_item_${savedImage.id}")
            composeTestRule.onNodeWithTag("ccb_item_${savedImage.id}").performClick()
            waitUntilActivityFinishing(activity1)

            val clipUri1 = systemClipboard.primaryClip?.getItemAt(0)?.uri
            assertNotNull(clipUri1)
            val sharedDir = File(application.cacheDir, "shared_clipboard_images")
            assertEquals(1, sharedDir.listFiles()?.count { it.isFile } ?: 0)

            ShadowLooper.idleMainLooper(10, TimeUnit.SECONDS)

            val clipAfterDelay = systemClipboard.primaryClip
            val uriAfterDelay = clipAfterDelay?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
            val textAfterDelay = clipAfterDelay?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString().orEmpty()
            assertNull(uriAfterDelay)
            assertEquals("", textAfterDelay)
            assertEquals(0, sharedDir.listFiles()?.count { it.isFile } ?: 0)

            controller1.pause().stop().destroy()
            activeControllers.remove(controller1)

            // Part B: If user overwrote clipboard before timer fires, keep user's new clip intact
            val controller2 = launchPicker(readOnly = false)
            val activity2 = controller2.get()
            waitForTag("ccb_item_${savedImage.id}")
            composeTestRule.onNodeWithTag("ccb_item_${savedImage.id}").performClick()
            waitUntilActivityFinishing(activity2)

            systemClipboard.setPrimaryClip(ClipData.newPlainText("user", "KEEP_USER_TEXT"))
            ShadowLooper.idleMainLooper(10, TimeUnit.SECONDS)
            assertEquals("KEEP_USER_TEXT", systemClipboard.primaryClip?.getItemAt(0)?.text?.toString())
            assertEquals(0, sharedDir.listFiles()?.count { it.isFile } ?: 0)

            controller2.pause().stop().destroy()
            activeControllers.remove(controller2)

            // Part C: Disabled auto-clear -> both clip URI and temp file stay beyond timer delay
            application.getSharedPreferences("cartino_prefs", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("clipboard_auto_clear_enabled", false)
                .putInt("clipboard_auto_clear_seconds", 10)
                .commit()

            val controller3 = launchPicker(readOnly = false)
            val activity3 = controller3.get()
            waitForTag("ccb_item_${savedImage.id}")
            composeTestRule.onNodeWithTag("ccb_item_${savedImage.id}").performClick()
            waitUntilActivityFinishing(activity3)

            val clipUri3 = systemClipboard.primaryClip?.getItemAt(0)?.uri
            assertNotNull(clipUri3)
            ShadowLooper.idleMainLooper(60, TimeUnit.SECONDS)

            assertEquals(clipUri3, systemClipboard.primaryClip?.getItemAt(0)?.uri)
            assertEquals(1, sharedDir.listFiles()?.count { it.isFile } ?: 0)

            controller3.pause().stop().destroy()
            activeControllers.remove(controller3)
        }

    @Test
    fun ccbPicker_clickingSensitiveImage_doesNotWriteClipboardOrCreateTempFile_showsGuidanceToast_andFinishesCanceled(): Unit =
        runBlocking {
            val pngFile = createSamplePngFile("ccb_sensitive_blocked.png", Color.MAGENTA)
            val sensitiveImage = ClipboardVaultManager.savePermanentImageFromUri(
                context = application,
                uri = Uri.fromFile(pngFile),
                groupId = null,
                name = "سند تصویری محرمانه",
                isSensitive = true
            )!!

            listOf(false, true).forEach { isReadOnly ->
                ShadowToast.reset()
                systemClipboard.setPrimaryClip(ClipData.newPlainText("sentinel", "SYS_SENTINEL"))
                val sharedDir = File(application.cacheDir, "shared_clipboard_images")
                sharedDir.deleteRecursively()

                val controller = launchPicker(readOnly = isReadOnly)
                val activity = controller.get()

                waitForTag("ccb_item_${sensitiveImage.id}")
                composeTestRule.onNodeWithTag("ccb_item_${sensitiveImage.id}").performClick()

                waitUntilActivityFinishing(activity)

                val shadow = Shadows.shadowOf(activity)
                assertEquals(Activity.RESULT_CANCELED, shadow.resultCode)
                assertNull(shadow.resultIntent?.getStringExtra(Intent.EXTRA_PROCESS_TEXT))
                assertEquals(
                    "تصویر محرمانه قابل انتقال از این مسیر نیست؛ آن را در خود کارتینو مشاهده کنید",
                    ShadowToast.getTextOfLatestToast()
                )
                assertEquals("SYS_SENTINEL", systemClipboard.primaryClip?.getItemAt(0)?.text?.toString())
                assertNull(systemClipboard.primaryClip?.getItemAt(0)?.uri)
                assertEquals(0, sharedDir.listFiles()?.count { it.isFile } ?: 0)

                controller.pause().stop().destroy()
                activeControllers.remove(controller)
            }
        }

    @Test
    fun ccbPicker_secondImageCopy_deletesFirstTempFile_leavingOnlySecondTempFile(): Unit =
        runBlocking {
            application.getSharedPreferences("cartino_prefs", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("clipboard_auto_clear_enabled", false)
                .commit()

            val file1Src = createSamplePngFile("ccb_img_one.png", Color.YELLOW)
            val file2Src = createSamplePngFile("ccb_img_two.png", Color.DKGRAY)

            val image1 = ClipboardVaultManager.savePermanentImageFromUri(
                context = application,
                uri = Uri.fromFile(file1Src),
                groupId = null,
                name = "تصویر اول",
                isSensitive = false
            )!!
            val image2 = ClipboardVaultManager.savePermanentImageFromUri(
                context = application,
                uri = Uri.fromFile(file2Src),
                groupId = null,
                name = "تصویر دوم",
                isSensitive = false
            )!!

            val sharedDir = File(application.cacheDir, "shared_clipboard_images")

            // First copy
            val controller1 = launchPicker()
            val activity1 = controller1.get()
            waitForTag("ccb_item_${image1.id}")
            composeTestRule.onNodeWithTag("ccb_item_${image1.id}").performClick()
            waitUntilActivityFinishing(activity1)

            val uri1 = systemClipboard.primaryClip?.getItemAt(0)?.uri!!
            val firstTempFiles = sharedDir.listFiles()?.filter { it.isFile }.orEmpty()
            assertEquals(1, firstTempFiles.size)
            val firstTempFile = firstTempFiles.single()
            assertTrue(firstTempFile.exists())

            controller1.pause().stop().destroy()
            activeControllers.remove(controller1)

            // Second copy
            val controller2 = launchPicker()
            val activity2 = controller2.get()
            waitForTag("ccb_item_${image2.id}")
            composeTestRule.onNodeWithTag("ccb_item_${image2.id}").performClick()
            waitUntilActivityFinishing(activity2)

            val uri2 = systemClipboard.primaryClip?.getItemAt(0)?.uri!!
            assertNotEquals(uri1, uri2)
            assertFalse("First temp file should be deleted when second image is copied", firstTempFile.exists())

            val secondTempFiles = sharedDir.listFiles()?.filter { it.isFile }.orEmpty()
            assertEquals(1, secondTempFiles.size)
            assertEquals(uri2.lastPathSegment, secondTempFiles.single().name)
            assertArrayEquals(
                file2Src.readBytes(),
                application.contentResolver.openInputStream(uri2)?.use { it.readBytes() }
            )

            controller2.pause().stop().destroy()
            activeControllers.remove(controller2)
        }

    @Test
    fun ccbPicker_textRowAndTextDelivery_remainUnchangedAlongsideImages(): Unit =
        runBlocking {
            val pngFile = createSamplePngFile("ccb_with_text.png", Color.BLACK)
            val imageItem = ClipboardVaultManager.savePermanentImageFromUri(
                context = application,
                uri = Uri.fromFile(pngFile),
                groupId = null,
                name = "تصویر همراه",
                isSensitive = false
            )!!
            val textItem = ClipboardVaultManager.savePermanentItem(
                dao = db.clipboardDao(),
                content = "plain-text-unchanged-123",
                groupId = null,
                name = "متن ثابت"
            )!!

            val controller = launchPicker(readOnly = false)
            val activity = controller.get()

            waitForTag("ccb_item_${textItem.id}")
            waitForTag("ccb_item_${imageItem.id}")

            // Text row has no image thumbnail; image row does
            composeTestRule.onNodeWithTag("ccb_item_${textItem.id}").performScrollTo().assertIsDisplayed()
            assertEquals(
                0,
                composeTestRule.onAllNodesWithTag(
                    "ccb_item_thumbnail_${textItem.id}",
                    useUnmergedTree = true
                ).fetchSemanticsNodes().size
            )
            composeTestRule.onNodeWithTag("ccb_item_${imageItem.id}").performScrollTo().assertIsDisplayed()
            composeTestRule.onNodeWithTag("ccb_item_thumbnail_${imageItem.id}", useUnmergedTree = true)
                .assertIsDisplayed()

            composeTestRule.onNodeWithTag("ccb_item_${textItem.id}").performScrollTo().performClick()
            waitUntilActivityFinishing(activity)

            val shadow = Shadows.shadowOf(activity)
            assertEquals(Activity.RESULT_OK, shadow.resultCode)
            assertEquals(
                "plain-text-unchanged-123",
                shadow.resultIntent?.getStringExtra(Intent.EXTRA_PROCESS_TEXT)
            )
            assertEquals("SYS_SENTINEL", systemClipboard.primaryClip?.getItemAt(0)?.text?.toString())
            val sharedDir = File(application.cacheDir, "shared_clipboard_images")
            assertEquals(0, sharedDir.listFiles()?.count { it.isFile } ?: 0)

            // Also verify text auto-clear path remains intact
            ClipboardAutoClearManager.onCopied(application, "TEXT_TO_AUTO_CLEAR")
            systemClipboard.setPrimaryClip(ClipData.newPlainText("t", "TEXT_TO_AUTO_CLEAR"))
            ShadowLooper.idleMainLooper(15, TimeUnit.SECONDS)
            assertEquals("", systemClipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty())

            controller.pause().stop().destroy()
            activeControllers.remove(controller)
        }
}
