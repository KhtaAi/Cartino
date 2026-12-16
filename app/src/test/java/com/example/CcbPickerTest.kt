package com.example

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.view.WindowManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CartinoDatabase
import com.example.data.model.ClipboardGroup
import com.example.data.model.ClipboardItem
import com.example.util.ClipboardVaultManager
import com.example.util.SecurityManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CcbPickerTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var application: Application
    private lateinit var db: CartinoDatabase
    private lateinit var systemClipboard: ClipboardManager
    private val activeControllers = mutableListOf<ActivityController<CcbPickerActivity>>()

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
        CcbPickerActivity.biometricAuthenticateOverride = null
        CcbPickerActivity.decryptItemOverride = null

        val keyGen = KeyGenerator.getInstance("AES")
        keyGen.init(256)
        setSecurityManagerTestKey(keyGen.generateKey())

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
        CcbPickerActivity.biometricAuthenticateOverride = null
        CcbPickerActivity.decryptItemOverride = null
        ClipboardVaultManager.awaitPendingJobsForTesting()
        ShadowBiometricManager.reset()
        ShadowToast.reset()
        ShadowLooper.idleMainLooper()
        db.clipboardDao().clearAllItems()
        db.clipboardDao().clearAllGroups()
        setSecurityManagerTestKey(null)
    }

    private fun setSecurityManagerTestKey(key: SecretKey?) {
        val field = SecurityManager::class.java.getDeclaredField("cachedSecretKey")
        field.isAccessible = true
        field.set(SecurityManager, key)
    }

    private fun waitUntilWithLooper(timeoutMillis: Long = 5000, condition: () -> Boolean) {
        composeTestRule.waitUntil(timeoutMillis) {
            ShadowLooper.idleMainLooper()
            condition()
        }
        ShadowLooper.idleMainLooper()
        composeTestRule.waitForIdle()
    }

    private fun buildProcessTextIntent(
        action: String? = Intent.ACTION_PROCESS_TEXT,
        mimeType: String? = "text/plain",
        selectedText: String? = "selected",
        readOnly: Boolean? = false
    ): Intent {
        return Intent().apply {
            if (action != null) this.action = action
            if (mimeType != null) this.type = mimeType
            if (selectedText != null) putExtra(Intent.EXTRA_PROCESS_TEXT, selectedText)
            if (readOnly != null) putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, readOnly)
        }
    }

    private fun launchPickerController(
        action: String? = Intent.ACTION_PROCESS_TEXT,
        mimeType: String? = "text/plain",
        selectedText: String? = "selected",
        readOnly: Boolean? = false
    ): ActivityController<CcbPickerActivity> {
        val intent = buildProcessTextIntent(
            action = action,
            mimeType = mimeType,
            selectedText = selectedText,
            readOnly = readOnly
        )
        val controller = Robolectric.buildActivity(CcbPickerActivity::class.java, intent).setup()
        activeControllers.add(controller)
        ShadowLooper.idleMainLooper()
        composeTestRule.waitForIdle()
        return controller
    }

    private fun launchPicker(
        action: String? = Intent.ACTION_PROCESS_TEXT,
        mimeType: String? = "text/plain",
        selectedText: String? = "selected",
        readOnly: Boolean? = false
    ): CcbPickerActivity {
        return launchPickerController(
            action = action,
            mimeType = mimeType,
            selectedText = selectedText,
            readOnly = readOnly
        ).get()
    }

    @Test
    fun manifest_resolvesActionProcessTextWithCcbLabelAndIsolatedTaskFlags() {
        val pm = application.packageManager
        val ccbComponent = ComponentName(application, CcbPickerActivity::class.java)
        val info = pm.getActivityInfo(ccbComponent, PackageManager.GET_META_DATA)

        assertTrue(info.exported)
        assertEquals("CCB", info.loadLabel(pm).toString())
        assertTrue((info.flags and ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS) != 0)
        assertEquals(0, info.flags and ActivityInfo.FLAG_NO_HISTORY)
        assertEquals(ActivityInfo.LAUNCH_SINGLE_INSTANCE, info.launchMode)
        assertTrue(info.taskAffinity.isNullOrEmpty())
        assertEquals(R.style.Theme_Cartino_CcbDialog, info.theme)

        val pkgInfo = pm.getPackageInfo(application.packageName, PackageManager.GET_PERMISSIONS)
        val requested = pkgInfo.requestedPermissions?.toSet().orEmpty()
        assertFalse(android.Manifest.permission.SYSTEM_ALERT_WINDOW in requested)
        assertFalse(android.Manifest.permission.READ_EXTERNAL_STORAGE in requested)
        assertFalse(android.Manifest.permission.WRITE_EXTERNAL_STORAGE in requested)
        assertTrue(android.Manifest.permission.USE_BIOMETRIC in requested)

        val processTextIntent = Intent(Intent.ACTION_PROCESS_TEXT).apply {
            type = "text/plain"
        }
        val resolved = pm.queryIntentActivities(processTextIntent, PackageManager.MATCH_DEFAULT_ONLY)
        val match = resolved.firstOrNull {
            it.activityInfo.packageName == application.packageName &&
                it.activityInfo.name == CcbPickerActivity::class.java.name
        }
        assertNotNull(match)
        assertEquals("CCB", match!!.loadLabel(pm).toString())
    }

    @Test
    fun selectItem_returnsOkWithDecryptedProcessTextAndFinishes(): Unit = runBlocking {
        val saved = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "IR990120000000001234567890",
            groupId = null,
            name = "شماره شبا"
        )!!

        val activity = launchPicker(selectedText = "متن قبلی")

        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_item_${saved.id}").assertIsDisplayed()
            }.isSuccess
        }

        composeTestRule.onNodeWithTag("ccb_item_${saved.id}").performClick()

        waitUntilWithLooper(5000) { activity.isFinishing }
        val shadow = Shadows.shadowOf(activity)
        assertEquals(Activity.RESULT_OK, shadow.resultCode)
        assertEquals(
            "IR990120000000001234567890",
            shadow.resultIntent?.getStringExtra(Intent.EXTRA_PROCESS_TEXT)
        )
    }

    @Test
    fun selectItem_doesNotTouchSystemClipboardRecentOrDatabaseMetadata(): Unit = runBlocking {
        val fixedTimestamp = 1_700_000_000_000L
        val expectedHash = ClipboardItem.computeContentHash("payload-unchanged")
        val saved = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "payload-unchanged",
            groupId = null,
            name = "متن آزمایشی",
            nowMillis = fixedTimestamp
        )!!

        val activity = launchPicker()

        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_item_${saved.id}").assertIsDisplayed()
            }.isSuccess
        }

        composeTestRule.onNodeWithTag("ccb_item_${saved.id}").performClick()
        waitUntilWithLooper(5000) { activity.isFinishing }
        ClipboardVaultManager.awaitPendingJobsForTesting()

        // System clipboard preserved
        assertEquals("SYS_SENTINEL", systemClipboard.primaryClip?.getItemAt(0)?.text?.toString())
        // No recent entry created
        assertEquals(0, db.clipboardDao().countRecentItems())
        // Existing item's updatedAt & contentHash untouched
        val reloaded = db.clipboardDao().getItemById(saved.id)!!
        assertEquals(fixedTimestamp, reloaded.updatedAt)
        assertEquals(expectedHash, reloaded.contentHash)
        assertFalse(reloaded.isRecent)
    }

    @Test
    fun invalidAction_immediatelyCancelsAndFinishes() {
        val activity = launchPicker(action = Intent.ACTION_VIEW, mimeType = null, selectedText = null)

        assertTrue(activity.isFinishing)
        assertEquals(Activity.RESULT_CANCELED, Shadows.shadowOf(activity).resultCode)
    }

    @Test
    fun readOnlyMode_showsNoticeDisablesItemClickAllowsGroupNavigation(): Unit = runBlocking {
        val group = ClipboardGroup(id = "g_ro", name = "بانکی")
        db.clipboardDao().insertGroup(group)
        val rootItem = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "root-secret",
            groupId = null,
            name = "آیتم ریشه"
        )!!
        val childItem = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "child-secret",
            groupId = group.id,
            name = "آیتم داخلی"
        )!!

        val activity = launchPicker(readOnly = true)

        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_group_${group.id}").assertIsDisplayed()
            }.isSuccess
        }
        composeTestRule.onNodeWithTag("ccb_list").performScrollToNode(hasTestTag("ccb_item_${rootItem.id}"))
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("ccb_readonly_banner").assertIsDisplayed()
        composeTestRule.onNodeWithText("فیلد مقصد فقط‌خواندنی است؛ آیتم انتخابی در کلیپ‌بورد کپی می‌شود")
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("ccb_item_${rootItem.id}").assertIsDisplayed()
        composeTestRule.onNodeWithTag("ccb_item_${rootItem.id}").assertIsEnabled()

        // Navigation into group still works in read-only mode
        composeTestRule.onNodeWithTag("ccb_list").performScrollToNode(hasTestTag("ccb_group_${group.id}"))
        composeTestRule.onNodeWithTag("ccb_group_${group.id}").performClick()
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_item_${childItem.id}").assertIsDisplayed()
            }.isSuccess
        }
        composeTestRule.onNodeWithTag("ccb_item_${childItem.id}").assertIsEnabled()

        // Selecting an item in read-only mode copies via fallback and finishes with RESULT_CANCELED
        composeTestRule.onNodeWithTag("ccb_item_${childItem.id}").performClick()
        waitUntilWithLooper(5000) { activity.isFinishing }
        val shadow = Shadows.shadowOf(activity)
        assertEquals(Activity.RESULT_CANCELED, shadow.resultCode)
        assertNull(shadow.resultIntent?.getStringExtra(Intent.EXTRA_PROCESS_TEXT))
        assertEquals("child-secret", systemClipboard.primaryClip?.getItemAt(0)?.text?.toString())
        assertEquals("در کلیپ‌بورد کپی شد؛ به‌صورت دستی جای‌گذاری کنید", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun biometricGate_hidesClipboardWhenLocked_unlocksAfterSuccess_andBackCancelsWhenLocked(): Unit = runBlocking {
        val saved = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "hidden-vault-text",
            groupId = null,
            name = "مورد محرمانه"
        )!!

        val biometricMgr = application.getSystemService(android.hardware.biometrics.BiometricManager::class.java)
        val shadowBio = Shadow.extract<ShadowBiometricManager>(biometricMgr)
        shadowBio.setCanAuthenticate(true)

        var pendingOnSuccess: (() -> Unit)? = null
        var pendingOnError: ((String) -> Unit)? = null
        CcbPickerActivity.biometricAuthenticateOverride = { _, onSuccess, onError ->
            pendingOnSuccess = onSuccess
            pendingOnError = onError
        }

        val lockedActivity = launchPicker()

        waitUntilWithLooper(5000) { pendingOnSuccess != null }
        composeTestRule.onNodeWithTag("ccb_lock_container").assertIsDisplayed()
        composeTestRule.onNodeWithTag("ccb_retry_auth_button").assertIsDisplayed()
        // Zero clipboard items in composition / semantics while locked
        composeTestRule.onNodeWithTag("ccb_item_${saved.id}").assertDoesNotExist()
        assertEquals(0, composeTestRule.onAllNodesWithText("مورد محرمانه").fetchSemanticsNodes().size)
        assertEquals(0, composeTestRule.onAllNodesWithText("hidden-vault-text").fetchSemanticsNodes().size)

        // Error keeps picker locked
        composeTestRule.runOnUiThread {
            pendingOnError?.invoke("لغو شد")
        }
        ShadowLooper.idleMainLooper()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("ccb_lock_container").assertIsDisplayed()
        composeTestRule.onNodeWithTag("ccb_item_${saved.id}").assertDoesNotExist()

        // Retry and simulate biometric success -> unlocks list
        pendingOnSuccess = null
        composeTestRule.onNodeWithTag("ccb_retry_auth_button").performScrollTo().performClick()
        waitUntilWithLooper(5000) { pendingOnSuccess != null }
        composeTestRule.runOnUiThread {
            pendingOnSuccess?.invoke()
        }
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_item_${saved.id}").assertIsDisplayed()
            }.isSuccess
        }

        // Now verify Back in locked state cancels with RESULT_CANCELED
        pendingOnSuccess = null
        val backTestActivity = launchPicker()
        waitUntilWithLooper(5000) { pendingOnSuccess != null }
        composeTestRule.onNodeWithTag("ccb_lock_container").assertIsDisplayed()
        composeTestRule.runOnUiThread {
            backTestActivity.onBackPressedDispatcher.onBackPressed()
        }
        waitUntilWithLooper(5000) { backTestActivity.isFinishing }
        assertEquals(Activity.RESULT_CANCELED, Shadows.shadowOf(backTestActivity).resultCode)
    }

    @Test
    fun flagSecure_isAppliedToWindowByDefault() {
        val activity = launchPicker()
        val flags = activity.window.attributes.flags
        assertTrue((flags and WindowManager.LayoutParams.FLAG_SECURE) != 0)
    }

    @Test
    fun navigation_entersGroupAndRecentView_showsLatinCount_andBackPopsThenCancelsAtRoot(): Unit = runBlocking {
        val group = ClipboardGroup(id = "g_work", name = "کار")
        db.clipboardDao().insertGroup(group)
        val childItem = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "work@example.com",
            groupId = group.id,
            name = "ایمیل کاری"
        )!!
        ClipboardVaultManager.recordCopy(dao = db.clipboardDao(), content = "recent-1", nowMillis = 1000L)
        ClipboardVaultManager.recordCopy(dao = db.clipboardDao(), content = "recent-2", nowMillis = 2000L)

        val activity = launchPicker()

        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_recent_row").assertIsDisplayed()
                composeTestRule.onNodeWithTag("ccb_group_${group.id}").assertIsDisplayed()
            }.isSuccess
        }

        // Latin digit count with bidi isolate
        composeTestRule.onNodeWithText("\u20682\u2069 مورد").assertIsDisplayed()

        // Enter group
        composeTestRule.onNodeWithTag("ccb_group_${group.id}").performClick()
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_item_${childItem.id}").assertIsDisplayed()
                composeTestRule.onNodeWithTag("ccb_breadcrumb_group_${group.id}").assertIsDisplayed()
            }.isSuccess
        }

        // Back goes up one level to root
        composeTestRule.runOnUiThread {
            activity.onBackPressedDispatcher.onBackPressed()
        }
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_recent_row").assertIsDisplayed()
            }.isSuccess
        }
        assertFalse(activity.isFinishing)

        // Back at root closes with RESULT_CANCELED
        composeTestRule.runOnUiThread {
            activity.onBackPressedDispatcher.onBackPressed()
        }
        waitUntilWithLooper(5000) { activity.isFinishing }
        assertEquals(Activity.RESULT_CANCELED, Shadows.shadowOf(activity).resultCode)
    }

    @Test
    fun sensitiveItem_masksPreviewWithBullets_andReturnsRealPlaintextOnClick(): Unit = runBlocking {
        val secretText = "S3cr3t#Vault!42"
        val saved = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = secretText,
            groupId = null,
            name = "رمز بانکی",
            isSensitive = true
        )!!

        val activity = launchPicker()

        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_item_${saved.id}").assertIsDisplayed()
            }.isSuccess
        }

        composeTestRule.onNodeWithText("••••••••").assertIsDisplayed()
        assertEquals(0, composeTestRule.onAllNodesWithText(secretText).fetchSemanticsNodes().size)

        composeTestRule.onNodeWithTag("ccb_item_${saved.id}").performClick()
        waitUntilWithLooper(5000) { activity.isFinishing }
        val shadow = Shadows.shadowOf(activity)
        assertEquals(Activity.RESULT_OK, shadow.resultCode)
        assertEquals(secretText, shadow.resultIntent?.getStringExtra(Intent.EXTRA_PROCESS_TEXT))
    }

    @Test
    fun closeButton_returnsCanceledWithNoResultExtras() {
        val activity = launchPicker()

        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_close_button").assertIsDisplayed()
            }.isSuccess
        }

        composeTestRule.onNodeWithTag("ccb_close_button").performClick()
        waitUntilWithLooper(5000) { activity.isFinishing }

        val shadow = Shadows.shadowOf(activity)
        assertEquals(Activity.RESULT_CANCELED, shadow.resultCode)
        assertNull(shadow.resultIntent?.getStringExtra(Intent.EXTRA_PROCESS_TEXT))
    }

    @Test
    fun decryptFailure_showsErrorToastAndKeepsPickerOpen(): Unit = runBlocking {
        val saved = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "cannot-decrypt-after-key-loss",
            groupId = null,
            name = "آیتم قفل‌شده"
        )!!

        val activity = launchPicker()

        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_item_${saved.id}").assertIsDisplayed()
            }.isSuccess
        }

        // Simulate keystore unavailability during click-time decryption
        setSecurityManagerTestKey(null)

        composeTestRule.onNodeWithTag("ccb_item_${saved.id}").performClick()
        waitUntilWithLooper(5000) {
            ShadowToast.getTextOfLatestToast() == "خطا در رمزگشایی محتوای آیتم"
        }

        assertFalse(activity.isFinishing)
    }

    @Test
    fun newIntent_whenBiometricEnabled_relocksHidesItemsAndUnlocksOnNewAuth(): Unit = runBlocking {
        val saved = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "biometric-relock-secret",
            groupId = null,
            name = "آیتم حساس نشست"
        )!!

        val biometricMgr = application.getSystemService(android.hardware.biometrics.BiometricManager::class.java)
        Shadow.extract<ShadowBiometricManager>(biometricMgr).setCanAuthenticate(true)

        var pendingOnSuccess: (() -> Unit)? = null
        CcbPickerActivity.biometricAuthenticateOverride = { _, onSuccess, _ ->
            pendingOnSuccess = onSuccess
        }

        val controller = launchPickerController(selectedText = "اول")
        waitUntilWithLooper(5000) { pendingOnSuccess != null }
        composeTestRule.runOnUiThread {
            pendingOnSuccess?.invoke()
        }
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_item_${saved.id}").assertIsDisplayed()
            }.isSuccess
        }

        // Send a second valid PROCESS_TEXT intent on the still-running singleInstance Activity
        pendingOnSuccess = null
        controller.newIntent(buildProcessTextIntent(selectedText = "دوم"))
        ShadowLooper.idleMainLooper()
        composeTestRule.waitForIdle()

        waitUntilWithLooper(5000) { pendingOnSuccess != null }
        composeTestRule.onNodeWithTag("ccb_lock_container").assertIsDisplayed()
        composeTestRule.onNodeWithTag("ccb_item_${saved.id}").assertDoesNotExist()
        assertEquals(0, composeTestRule.onAllNodesWithText("آیتم حساس نشست").fetchSemanticsNodes().size)
        assertEquals(0, composeTestRule.onAllNodesWithText("biometric-relock-secret").fetchSemanticsNodes().size)

        // Unlocking second session reveals clipboard again
        composeTestRule.runOnUiThread {
            pendingOnSuccess?.invoke()
        }
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_item_${saved.id}").assertIsDisplayed()
            }.isSuccess
        }
    }

    @Test
    fun newIntent_resetsNavigationBackToRoot(): Unit = runBlocking {
        val group = ClipboardGroup(id = "g_nested", name = "پوشه داخلی")
        db.clipboardDao().insertGroup(group)
        val childItem = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "nested-content",
            groupId = group.id,
            name = "آیتم داخل پوشه"
        )!!
        ClipboardVaultManager.recordCopy(dao = db.clipboardDao(), content = "recent-entry", nowMillis = 5000L)

        val controller = launchPickerController(selectedText = "اول")
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_group_${group.id}").assertIsDisplayed()
            }.isSuccess
        }

        composeTestRule.onNodeWithTag("ccb_group_${group.id}").performClick()
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_item_${childItem.id}").assertIsDisplayed()
                composeTestRule.onNodeWithTag("ccb_breadcrumb_group_${group.id}").assertIsDisplayed()
            }.isSuccess
        }

        // New intent resets picker back to root
        controller.newIntent(buildProcessTextIntent(selectedText = "دوم"))
        ShadowLooper.idleMainLooper()
        composeTestRule.waitForIdle()

        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_recent_row").assertIsDisplayed()
                composeTestRule.onNodeWithTag("ccb_group_${group.id}").assertIsDisplayed()
            }.isSuccess
        }
        composeTestRule.onNodeWithTag("ccb_item_${childItem.id}").assertDoesNotExist()
        composeTestRule.onNodeWithTag("ccb_breadcrumb_group_${group.id}").assertDoesNotExist()
    }

    @Test
    fun newIntent_updatesReadOnlyFlagInBothDirections(): Unit = runBlocking {
        val saved = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "editable-payload",
            groupId = null,
            name = "آیتم تست حالت خواندنی"
        )!!

        val controller = launchPickerController(readOnly = false)
        val activity = controller.get()

        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_item_${saved.id}").assertIsDisplayed()
            }.isSuccess
        }
        composeTestRule.onNodeWithTag("ccb_readonly_banner").assertDoesNotExist()
        composeTestRule.onNodeWithTag("ccb_item_${saved.id}").assertIsEnabled()

        // Second intent switches to read-only = true (banner appears, item stays enabled for clipboard fallback)
        controller.newIntent(buildProcessTextIntent(readOnly = true))
        ShadowLooper.idleMainLooper()
        composeTestRule.waitForIdle()

        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_readonly_banner").assertIsDisplayed()
            }.isSuccess
        }
        composeTestRule.onNodeWithText("فیلد مقصد فقط‌خواندنی است؛ آیتم انتخابی در کلیپ‌بورد کپی می‌شود")
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("ccb_item_${saved.id}").assertIsEnabled()

        // Third intent switches back to read-only = false (banner disappears, item returns RESULT_OK directly)
        controller.newIntent(buildProcessTextIntent(readOnly = false))
        ShadowLooper.idleMainLooper()
        composeTestRule.waitForIdle()

        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_readonly_banner").assertDoesNotExist()
                composeTestRule.onNodeWithTag("ccb_item_${saved.id}").assertIsEnabled()
            }.isSuccess
        }

        composeTestRule.onNodeWithTag("ccb_item_${saved.id}").performClick()
        waitUntilWithLooper(5000) { activity.isFinishing }
        val shadow = Shadows.shadowOf(activity)
        assertEquals(Activity.RESULT_OK, shadow.resultCode)
        assertEquals("editable-payload", shadow.resultIntent?.getStringExtra(Intent.EXTRA_PROCESS_TEXT))
        assertEquals("SYS_SENTINEL", systemClipboard.primaryClip?.getItemAt(0)?.text?.toString())

        // Fourth launch with readOnly = true triggers fallback copy -> RESULT_CANCELED
        controller.pause().stop().destroy()
        activeControllers.remove(controller)
        ShadowLooper.idleMainLooper()
        val readOnlyController = launchPickerController(readOnly = true)
        val readOnlyActivity = readOnlyController.get()
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_item_${saved.id}").assertIsDisplayed()
            }.isSuccess
        }
        composeTestRule.onNodeWithTag("ccb_item_${saved.id}").performClick()
        waitUntilWithLooper(5000) { readOnlyActivity.isFinishing }
        val readOnlyShadow = Shadows.shadowOf(readOnlyActivity)
        assertEquals(Activity.RESULT_CANCELED, readOnlyShadow.resultCode)
        assertNull(readOnlyShadow.resultIntent?.getStringExtra(Intent.EXTRA_PROCESS_TEXT))
        assertEquals("editable-payload", systemClipboard.primaryClip?.getItemAt(0)?.text?.toString())
    }

    @Test
    fun newIntent_withInvalidAction_immediatelyCancelsWithNoExtrasAndFinishes() {
        val controller = launchPickerController()
        val activity = controller.get()
        assertFalse(activity.isFinishing)

        controller.newIntent(Intent(Intent.ACTION_VIEW))
        ShadowLooper.idleMainLooper()
        composeTestRule.waitForIdle()

        assertTrue(activity.isFinishing)
        val shadow = Shadows.shadowOf(activity)
        assertEquals(Activity.RESULT_CANCELED, shadow.resultCode)
        assertNull(shadow.resultIntent?.getStringExtra(Intent.EXTRA_PROCESS_TEXT))
    }

    @Test
    fun newIntent_discardsInFlightDecryptionFromPreviousSession(): Unit = runBlocking {
        val staleItem = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "STALE_TEXT",
            groupId = null,
            name = "آیتم کند قبلی"
        )!!
        val freshItem = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "FRESH_TEXT",
            groupId = null,
            name = "آیتم نشست جدید"
        )!!

        val staleDeferred = CompletableDeferred<ClipboardItem?>()
        CcbPickerActivity.decryptItemOverride = { id ->
            if (id == staleItem.id) {
                staleDeferred.await()
            } else {
                ClipboardVaultManager.getDecryptedItemById(db.clipboardDao(), id)
            }
        }

        val controller = launchPickerController(selectedText = "اول")
        val activity = controller.get()

        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_item_${staleItem.id}").assertIsDisplayed()
            }.isSuccess
        }

        // Start in-flight decryption in session 0
        composeTestRule.onNodeWithTag("ccb_item_${staleItem.id}").performClick()
        ShadowLooper.idleMainLooper()
        composeTestRule.waitForIdle()

        // New intent arrives before previous decryption finishes
        controller.newIntent(buildProcessTextIntent(selectedText = "دوم"))
        ShadowLooper.idleMainLooper()
        composeTestRule.waitForIdle()

        // Late completion of session 0 must NOT finish or deliver stale result to session 1
        staleDeferred.complete(staleItem.copy(content = "STALE_TEXT"))
        ShadowLooper.idleMainLooper()
        composeTestRule.waitForIdle()

        assertFalse(activity.isFinishing)
        assertNull(Shadows.shadowOf(activity).resultIntent?.getStringExtra(Intent.EXTRA_PROCESS_TEXT))

        // Session 1 item click delivers fresh result normally
        composeTestRule.onNodeWithTag("ccb_item_${freshItem.id}").performClick()
        waitUntilWithLooper(5000) { activity.isFinishing }
        val shadow = Shadows.shadowOf(activity)
        assertEquals(Activity.RESULT_OK, shadow.resultCode)
        assertEquals("FRESH_TEXT", shadow.resultIntent?.getStringExtra(Intent.EXTRA_PROCESS_TEXT))
    }

    @Test
    fun recreation_preservesNavigationInSameSession_whileNewIntentResets(): Unit = runBlocking {
        val group = ClipboardGroup(id = "g_rot", name = "گروه پایدار")
        db.clipboardDao().insertGroup(group)
        val childItem = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "rot-content",
            groupId = group.id,
            name = "آیتم داخل گروه"
        )!!

        val controller = launchPickerController()
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_group_${group.id}").assertIsDisplayed()
            }.isSuccess
        }

        composeTestRule.onNodeWithTag("ccb_group_${group.id}").performClick()
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_item_${childItem.id}").assertIsDisplayed()
            }.isSuccess
        }

        // Config change / recreation within the same session keeps current group
        controller.recreate()
        ShadowLooper.idleMainLooper()
        composeTestRule.waitForIdle()

        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_item_${childItem.id}").assertIsDisplayed()
                composeTestRule.onNodeWithTag("ccb_breadcrumb_group_${group.id}").assertIsDisplayed()
            }.isSuccess
        }
    }

    @Test
    fun readOnlyFallback_copiesToClipboard_recordsRecent_showsToast_andFinishesCanceled(): Unit = runBlocking {
        val secretText = "IR880120000000009876543210"
        ClipboardVaultManager.setInAppCopyCaptureEnabled(application, true)
        val saved = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = secretText,
            groupId = null,
            name = "شبا حقوق"
        )!!

        val activity = launchPicker(readOnly = true)
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_item_${saved.id}").assertIsDisplayed()
            }.isSuccess
        }

        composeTestRule.onNodeWithTag("ccb_item_${saved.id}").performClick()
        waitUntilWithLooper(5000) { activity.isFinishing }
        ClipboardVaultManager.awaitPendingJobsForTesting()

        val shadow = Shadows.shadowOf(activity)
        assertEquals(Activity.RESULT_CANCELED, shadow.resultCode)
        assertNull(shadow.resultIntent?.getStringExtra(Intent.EXTRA_PROCESS_TEXT))
        assertEquals(secretText, systemClipboard.primaryClip?.getItemAt(0)?.text?.toString())
        assertEquals("در کلیپ‌بورد کپی شد؛ به‌صورت دستی جای‌گذاری کنید", ShadowToast.getTextOfLatestToast())
        assertEquals(1, db.clipboardDao().countRecentItems())
    }

    @Test
    fun readOnlyFallback_autoClearsSystemClipboardAfterConfiguredDelay(): Unit = runBlocking {
        application.getSharedPreferences("cartino_prefs", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        val secretText = "auto-clear-fallback-secret"
        val saved = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = secretText,
            groupId = null,
            name = "آیتم پاک‌سازی خودکار"
        )!!

        val activity = launchPicker(readOnly = true)
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_item_${saved.id}").assertIsDisplayed()
            }.isSuccess
        }

        composeTestRule.onNodeWithTag("ccb_item_${saved.id}").performClick()
        waitUntilWithLooper(5000) { activity.isFinishing }
        ClipboardVaultManager.awaitPendingJobsForTesting()

        assertEquals(secretText, systemClipboard.primaryClip?.getItemAt(0)?.text?.toString())

        // Default auto-clear delay is 15 seconds
        ShadowLooper.idleMainLooper(15, TimeUnit.SECONDS)
        val afterClear = systemClipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
        assertEquals("", afterClear)
    }

    @Test
    fun readOnlyFallback_decryptFailure_showsErrorToast_doesNotCopyOrFinish(): Unit = runBlocking {
        val saved = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "cannot-decrypt-readonly",
            groupId = null,
            name = "آیتم خراب"
        )!!

        val activity = launchPicker(readOnly = true)
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_item_${saved.id}").assertIsDisplayed()
            }.isSuccess
        }

        // Simulate decryption failure returning ENC: payload
        CcbPickerActivity.decryptItemOverride = {
            saved.copy(content = "ENC:broken_ciphertext")
        }

        composeTestRule.onNodeWithTag("ccb_item_${saved.id}").performClick()
        waitUntilWithLooper(5000) {
            ShadowToast.getTextOfLatestToast() == "خطا در رمزگشایی محتوای آیتم"
        }

        assertFalse(activity.isFinishing)
        assertEquals("SYS_SENTINEL", systemClipboard.primaryClip?.getItemAt(0)?.text?.toString())
        assertEquals(0, db.clipboardDao().countRecentItems())
    }

    @Test
    fun search_findsPermanentAndRecentItemsWithNormalization_hidesGroupsAndBreadcrumbs_andSelectsOk(): Unit = runBlocking {
        val group = ClipboardGroup(id = "g_bank", name = "بانک")
        db.clipboardDao().insertGroup(group)
        val permItem = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "کد ملی ۱۲۳۴۵۶",
            groupId = group.id,
            name = "کارت بانک ملی"
        )!!
        val recentItem = ClipboardVaultManager.recordCopy(
            dao = db.clipboardDao(),
            content = "آبی\u200cنشان ۱۲۳",
            nowMillis = 9000L
        )!!

        val activity = launchPicker()
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_group_${group.id}").assertIsDisplayed()
            }.isSuccess
        }

        // Query uses Arabic kaf/yeh + Latin digits, matching normalized Persian digits & text inside recent content
        composeTestRule.onNodeWithTag("ccb_search_input").performTextInput("آبينشان 123")
        ShadowLooper.idleMainLooper()
        composeTestRule.waitForIdle()

        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_item_${recentItem.id}").assertIsDisplayed()
            }.isSuccess
        }
        composeTestRule.onNodeWithTag("ccb_group_${group.id}").assertDoesNotExist()
        composeTestRule.onNodeWithTag("ccb_recent_row").assertDoesNotExist()
        composeTestRule.onNodeWithTag("ccb_breadcrumb_bar").assertDoesNotExist()
        composeTestRule.onNodeWithTag("ccb_item_${permItem.id}").assertDoesNotExist()

        // Clear search and query with Arabic kaf/yeh & normalized digits matching permanent item inside group
        composeTestRule.onNodeWithTag("ccb_search_clear").performClick()
        ShadowLooper.idleMainLooper()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("ccb_search_input").performTextInput("كارت")
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_item_${permItem.id}").assertIsDisplayed()
            }.isSuccess
        }

        composeTestRule.onNodeWithTag("ccb_item_${permItem.id}").performClick()
        waitUntilWithLooper(5000) { activity.isFinishing }
        val shadow = Shadows.shadowOf(activity)
        assertEquals(Activity.RESULT_OK, shadow.resultCode)
        assertEquals("کد ملی ۱۲۳۴۵۶", shadow.resultIntent?.getStringExtra(Intent.EXTRA_PROCESS_TEXT))
    }

    @Test
    fun search_sensitiveItemMatchesNameOnly_keepsPreviewMasked(): Unit = runBlocking {
        val secretContent = "TopSecretToken987"
        val sensitiveItem = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = secretContent,
            groupId = null,
            name = "توکن ادمین",
            isSensitive = true
        )!!

        launchPicker()
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_item_${sensitiveItem.id}").assertIsDisplayed()
            }.isSuccess
        }

        // Searching by sensitive content must NOT find the item
        composeTestRule.onNodeWithTag("ccb_search_input").performTextInput("TopSecretToken")
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_empty_state").assertIsDisplayed()
            }.isSuccess
        }
        composeTestRule.onNodeWithTag("ccb_item_${sensitiveItem.id}").assertDoesNotExist()

        // Searching by name finds the item while keeping preview masked
        composeTestRule.onNodeWithTag("ccb_search_clear").performClick()
        composeTestRule.onNodeWithTag("ccb_search_input").performTextInput("ادمین")
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_item_${sensitiveItem.id}").assertIsDisplayed()
            }.isSuccess
        }
        composeTestRule.onNodeWithText("••••••••").assertIsDisplayed()
        assertEquals(0, composeTestRule.onAllNodesWithText(secretContent).fetchSemanticsNodes().size)
    }

    @Test
    fun search_backPriorityClearsSearchThenPopsNavigationThenCancels_preservingPreviousGroup(): Unit = runBlocking {
        val group = ClipboardGroup(id = "g_nav", name = "گروه مقصد")
        db.clipboardDao().insertGroup(group)
        val childItem = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "inside-group-value",
            groupId = group.id,
            name = "آیتم داخل گروه"
        )!!
        val rootOther = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "global-other-value",
            groupId = null,
            name = "آیتم بیرون"
        )!!

        val activity = launchPicker()
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_group_${group.id}").assertIsDisplayed()
            }.isSuccess
        }

        // Navigate into group first
        composeTestRule.onNodeWithTag("ccb_group_${group.id}").performClick()
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_item_${childItem.id}").assertIsDisplayed()
                composeTestRule.onNodeWithTag("ccb_breadcrumb_group_${group.id}").assertIsDisplayed()
            }.isSuccess
        }

        // Search globally while inside group
        composeTestRule.onNodeWithTag("ccb_search_input").performTextInput("آیتم بیرون")
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_item_${rootOther.id}").assertIsDisplayed()
            }.isSuccess
        }
        composeTestRule.onNodeWithTag("ccb_breadcrumb_bar").assertDoesNotExist()

        // 1st Back clears search and restores previous group location (still inside g_nav)
        composeTestRule.runOnUiThread {
            activity.onBackPressedDispatcher.onBackPressed()
        }
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_breadcrumb_group_${group.id}").assertIsDisplayed()
                composeTestRule.onNodeWithTag("ccb_item_${childItem.id}").assertIsDisplayed()
            }.isSuccess
        }
        assertFalse(activity.isFinishing)

        // 2nd Back pops group up to root
        composeTestRule.runOnUiThread {
            activity.onBackPressedDispatcher.onBackPressed()
        }
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_group_${group.id}").assertIsDisplayed()
            }.isSuccess
        }
        assertFalse(activity.isFinishing)

        // 3rd Back at root finishes with RESULT_CANCELED
        composeTestRule.runOnUiThread {
            activity.onBackPressedDispatcher.onBackPressed()
        }
        waitUntilWithLooper(5000) { activity.isFinishing }
        assertEquals(Activity.RESULT_CANCELED, Shadows.shadowOf(activity).resultCode)
    }

    @Test
    fun search_emptyResultsShowsEmptyState_andClearRestoresRoot(): Unit = runBlocking {
        val group = ClipboardGroup(id = "g_root_restore", name = "لیست اصلی")
        db.clipboardDao().insertGroup(group)
        val saved = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "sample-text",
            groupId = null,
            name = "نمونه"
        )!!

        launchPicker()
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_group_${group.id}").assertIsDisplayed()
            }.isSuccess
        }

        composeTestRule.onNodeWithTag("ccb_search_input").performTextInput("عبارت ناموجود")
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_empty_state").assertIsDisplayed()
            }.isSuccess
        }
        composeTestRule.onNodeWithText("موردی مطابق جستجو یافت نشد").assertIsDisplayed()
        composeTestRule.onNodeWithTag("ccb_search_clear").assertIsDisplayed()

        composeTestRule.onNodeWithTag("ccb_search_clear").performClick()
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_group_${group.id}").assertIsDisplayed()
            }.isSuccess
        }
        composeTestRule.onNodeWithTag("ccb_list").performScrollToNode(hasTestTag("ccb_item_${saved.id}"))
        composeTestRule.onNodeWithTag("ccb_item_${saved.id}").assertIsDisplayed()
        composeTestRule.onNodeWithTag("ccb_search_clear").assertDoesNotExist()
    }

    @Test
    fun search_queryPreservedOnRecreation_andResetOnNewIntent(): Unit = runBlocking {
        val alpha = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "alpha-content",
            groupId = null,
            name = "آلفا"
        )!!
        val beta = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "beta-content",
            groupId = null,
            name = "بتا"
        )!!

        val controller = launchPickerController()
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_item_${alpha.id}").assertIsDisplayed()
            }.isSuccess
        }

        composeTestRule.onNodeWithTag("ccb_search_input").performTextInput("بتا")
        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_item_${beta.id}").assertIsDisplayed()
            }.isSuccess
        }
        composeTestRule.onNodeWithTag("ccb_item_${alpha.id}").assertDoesNotExist()

        // Recreation (rotation) preserves search query and filtered results
        controller.recreate()
        ShadowLooper.idleMainLooper()
        composeTestRule.waitForIdle()

        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_search_clear").assertIsDisplayed()
                composeTestRule.onNodeWithTag("ccb_item_${beta.id}").assertIsDisplayed()
            }.isSuccess
        }
        composeTestRule.onNodeWithTag("ccb_item_${alpha.id}").assertDoesNotExist()

        // New intent resets search query back to empty and restores full root list
        controller.newIntent(buildProcessTextIntent(selectedText = "جدید"))
        ShadowLooper.idleMainLooper()
        composeTestRule.waitForIdle()

        waitUntilWithLooper(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("ccb_item_${alpha.id}").assertIsDisplayed()
            }.isSuccess
        }
        composeTestRule.onNodeWithTag("ccb_list").performScrollToNode(hasTestTag("ccb_item_${beta.id}"))
        composeTestRule.onNodeWithTag("ccb_item_${beta.id}").assertIsDisplayed()
        composeTestRule.onNodeWithTag("ccb_search_clear").assertDoesNotExist()
    }
}
