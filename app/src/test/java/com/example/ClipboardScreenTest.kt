package com.example

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CartinoDatabase
import com.example.data.model.ClipboardGroup
import com.example.data.model.ClipboardItem
import com.example.ui.CartinoViewModel
import com.example.ui.MainScreen
import com.example.ui.screens.ClipboardScreen
import com.example.ui.theme.CartinoTheme
import com.example.util.ClipboardVaultManager
import com.example.util.SecurityManager
import kotlinx.coroutines.flow.first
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ClipboardScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var application: Application
    private lateinit var db: CartinoDatabase
    private lateinit var viewModel: CartinoViewModel
    private lateinit var systemClipboard: ClipboardManager

    @Before
    fun setup(): Unit = runBlocking {
        application = ApplicationProvider.getApplicationContext()
        application.getSharedPreferences(ClipboardVaultManager.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        ShadowToast.reset()

        val keyGen = KeyGenerator.getInstance("AES")
        keyGen.init(256)
        setSecurityManagerTestKey(keyGen.generateKey())

        db = CartinoDatabase.getDatabase(application)
        db.clipboardDao().clearAllItems()
        db.clipboardDao().clearAllGroups()
        db.identityDocumentDao().clearAll()
        db.identityDocumentDao().clearAllGroups()
        db.vaultDao().getAllFilesList().forEach {
            db.vaultDao().deleteFileById(it.id)
        }

        systemClipboard = application.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        systemClipboard.setPrimaryClip(ClipData.newPlainText("", ""))

        viewModel = CartinoViewModel(application)
        viewModel.toggleBiometricEnabled(false)
    }

    @After
    fun tearDown(): Unit = runBlocking {
        ClipboardVaultManager.awaitPendingJobsForTesting()
        ShadowToast.reset()
        db.clipboardDao().clearAllItems()
        db.clipboardDao().clearAllGroups()
        setSecurityManagerTestKey(null)
    }

    private fun setSecurityManagerTestKey(key: SecretKey?) {
        val field = SecurityManager::class.java.getDeclaredField("cachedSecretKey")
        field.isAccessible = true
        field.set(SecurityManager, key)
    }

    @Test
    fun hub_showsClipboardCard_navigatesBack_systemBack_andResetsOnTabExit(): Unit = runBlocking {
        ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "IR123456789",
            groupId = null,
            name = "شبا"
        )

        var backDispatcher: OnBackPressedDispatcher? = null
        composeTestRule.setContent {
            backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            CartinoTheme {
                MainScreen(viewModel = viewModel)
            }
        }
        composeTestRule.waitForIdle()

        // Go to Features Hub
        composeTestRule.onNodeWithTag("nav_tab_features").performClick()
        composeTestRule.waitUntil(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("feature_card_clipboard").assertIsDisplayed()
                composeTestRule.onNodeWithText("\u20681\u2069 آیتم").assertIsDisplayed()
            }.isSuccess
        }

        // Open Clipboard sub-screen
        composeTestRule.onNodeWithTag("feature_card_clipboard").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("features_top_bar_title").assertTextEquals("کلیپ‌بورد")
        composeTestRule.onNodeWithTag("features_back_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_fab").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_recent_row").assertIsDisplayed()

        // TopBar back returns to Hub
        composeTestRule.onNodeWithTag("features_back_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("features_top_bar_title").assertTextEquals("امکانات")

        // Open Clipboard again -> System back returns to Hub
        composeTestRule.onNodeWithTag("feature_card_clipboard").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("features_top_bar_title").assertTextEquals("کلیپ‌بورد")

        composeTestRule.runOnUiThread {
            backDispatcher?.onBackPressed()
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("features_top_bar_title").assertTextEquals("امکانات")

        // Open Clipboard -> switch tab and return -> resets to Hub
        composeTestRule.onNodeWithTag("feature_card_clipboard").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("nav_tab_tasks").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("nav_tab_features").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("features_top_bar_title").assertTextEquals("امکانات")

        // Open Clipboard -> re-click Features tab -> resets to Hub
        composeTestRule.onNodeWithTag("feature_card_clipboard").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("features_top_bar_title").assertTextEquals("کلیپ‌بورد")
        composeTestRule.onNodeWithTag("nav_tab_features").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("features_top_bar_title").assertTextEquals("امکانات")
    }

    @Test
    fun fab_showsTwoOptionsInRealViews_andIsHiddenInRecentView() {
        composeTestRule.setContent {
            CartinoTheme {
                ClipboardScreen(viewModel = viewModel)
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_fab").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_fab").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_fab_new_list").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_fab_new_item").assertIsDisplayed()

        // Switch directly to virtual recent view -> FAB must be hidden
        composeTestRule.runOnUiThread {
            viewModel.setCurrentClipboardGroupId(CartinoViewModel.CLIPBOARD_VIRTUAL_RECENT_ID)
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_fab").assertDoesNotExist()
        composeTestRule.onNodeWithTag("clipboard_fab_new_list").assertDoesNotExist()
        composeTestRule.onNodeWithTag("clipboard_fab_new_item").assertDoesNotExist()
    }

    @Test
    fun addListDialog_validatesBlankAndDuplicateNamesInSameParent(): Unit = runBlocking {
        db.clipboardDao().insertGroup(ClipboardGroup(id = "g1", name = "بانکی", parentGroupId = null))

        composeTestRule.setContent {
            CartinoTheme {
                ClipboardScreen(viewModel = viewModel)
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_fab").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_fab_new_list").performClick()
        composeTestRule.waitForIdle()

        // Blank submit shows error
        composeTestRule.onNodeWithTag("clipboard_list_save").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_list_name_error").assertIsDisplayed()

        // Duplicate name shows error and blocks save
        composeTestRule.onNodeWithTag("clipboard_list_name_input").performTextInput("بانکی")
        composeTestRule.onNodeWithTag("clipboard_list_save").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_list_name_error").assertIsDisplayed()
        assertEquals(1, db.clipboardDao().getAllGroupsList().size)

        // Unique name succeeds
        composeTestRule.onNodeWithTag("clipboard_list_name_input").performTextInput(" جدید")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_list_save").performClick()

        composeTestRule.waitUntil(5000) {
            runBlocking { db.clipboardDao().getAllGroupsList().size == 2 }
        }
        composeTestRule.onNodeWithText("بانکی جدید").assertIsDisplayed()
    }

    @Test
    fun addItemSheet_threeFieldsAndDirectionSelector_savesEncryptedWithChosenDirection(): Unit = runBlocking {
        composeTestRule.setContent {
            CartinoTheme {
                ClipboardScreen(viewModel = viewModel)
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_fab").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_fab_new_item").performClick()
        composeTestRule.waitForIdle()

        // Default direction is auto
        composeTestRule.onNodeWithTag("clipboard_item_direction_auto").assertIsSelected()
        composeTestRule.onNodeWithTag("clipboard_item_direction_rtl").assertIsNotSelected()
        composeTestRule.onNodeWithTag("clipboard_item_direction_ltr").assertIsNotSelected()

        // Empty save validates name and content separately
        composeTestRule.onNodeWithTag("clipboard_item_save").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_item_name_error").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_item_content_error").performScrollTo().assertIsDisplayed()

        // Fill 3 fields with LTR direction
        composeTestRule.onNodeWithTag("clipboard_item_name_input").performScrollTo().performTextInput("ایمیل")
        composeTestRule.onNodeWithTag("clipboard_item_content_input").performScrollTo().performTextInput("team@cartino.ir")
        composeTestRule.onNodeWithTag("clipboard_item_direction_ltr").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_item_direction_ltr").assertIsSelected()

        composeTestRule.onNodeWithTag("clipboard_item_save").performClick()

        composeTestRule.waitUntil(5000) {
            runBlocking { db.clipboardDao().getAllPermanentItemsList().size == 1 }
        }

        val rawItem = db.clipboardDao().getAllPermanentItemsList().single()
        assertEquals("ایمیل", rawItem.name)
        assertEquals(ClipboardItem.DIRECTION_LTR, rawItem.direction)
        assertFalse(rawItem.isRecent)
        assertTrue(rawItem.content.startsWith("ENC:"))
        assertEquals("team@cartino.ir", rawItem.decrypted().content)
    }

    @Test
    fun clickingItemRow_decryptsCopiesSetsToastAndRecordsInRecent(): Unit = runBlocking {
        val saved = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "Wifi#Secret2026",
            groupId = null,
            name = "وای‌فای"
        )!!

        composeTestRule.setContent {
            CartinoTheme {
                ClipboardScreen(viewModel = viewModel)
            }
        }
        composeTestRule.waitUntil(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("clipboard_item_${saved.id}").assertIsDisplayed()
            }.isSuccess
        }

        composeTestRule.onNodeWithTag("clipboard_item_${saved.id}").performClick()
        composeTestRule.waitUntil(5000) {
            ShadowLooper.idleMainLooper()
            ShadowToast.getTextOfLatestToast() != null
        }
        ClipboardVaultManager.awaitPendingJobsForTesting()

        val clipText = systemClipboard.primaryClip?.getItemAt(0)?.text?.toString()
        assertEquals("Wifi#Secret2026", clipText)
        assertEquals("در کلیپ‌بورد کپی شد", ShadowToast.getTextOfLatestToast())

        val recents = ClipboardVaultManager.observeRecentItems(db.clipboardDao()).first()
        assertEquals(1, recents.size)
        assertEquals("Wifi#Secret2026", recents.first().content)
    }

    @Test
    fun recentVirtualRow_showsCount_opensVirtualViewWithoutInsertingDbGroup(): Unit = runBlocking {
        ClipboardVaultManager.recordCopy(db.clipboardDao(), "Recent Alpha", nowMillis = 1000L)
        ClipboardVaultManager.recordCopy(db.clipboardDao(), "Recent Beta", nowMillis = 2000L)

        composeTestRule.setContent {
            CartinoTheme {
                ClipboardScreen(viewModel = viewModel)
            }
        }

        composeTestRule.waitUntil(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("clipboard_recent_row").assertIsDisplayed()
                composeTestRule.onNodeWithText("\u20682\u2069 مورد").assertIsDisplayed()
            }.isSuccess
        }

        composeTestRule.onNodeWithTag("clipboard_recent_row").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Recent Beta").assertIsDisplayed()
        composeTestRule.onNodeWithText("Recent Alpha").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_fab").assertDoesNotExist()
        assertTrue(
            db.clipboardDao().getAllGroupsList().none {
                it.id == CartinoViewModel.CLIPBOARD_VIRTUAL_RECENT_ID
            }
        )
    }

    @Test
    fun savePermanentFromRecent_movesItemToTargetGroupAndRemovesFromRecent(): Unit = runBlocking {
        val targetGroup = ClipboardGroup(id = "grp_codes", name = "کدها", parentGroupId = null)
        db.clipboardDao().insertGroup(targetGroup)
        val recentItem = ClipboardVaultManager.recordCopy(
            dao = db.clipboardDao(),
            content = "PROMO-2026",
            name = "کد تخفیف"
        )!!

        composeTestRule.setContent {
            CartinoTheme {
                ClipboardScreen(viewModel = viewModel)
            }
        }

        composeTestRule.waitUntil(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("clipboard_recent_row").assertIsDisplayed()
                composeTestRule.onNodeWithTag("clipboard_group_${targetGroup.id}").assertIsDisplayed()
            }.isSuccess
        }

        composeTestRule.onNodeWithTag("clipboard_recent_row").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_item_menu_${recentItem.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_item_save_permanent_${recentItem.id}").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_group_picker_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_pick_group_${targetGroup.id}").performClick()

        composeTestRule.waitUntil(5000) {
            runBlocking { db.clipboardDao().getRecentItemsList().isEmpty() }
        }

        val moved = db.clipboardDao().getItemById(recentItem.id)
        assertNotNull(moved)
        assertFalse(moved!!.isRecent)
        assertEquals(targetGroup.id, moved.groupId)

        // Return to root and open target group -> item must be there
        composeTestRule.onNodeWithTag("clipboard_breadcrumb_root").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_group_${targetGroup.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_item_${recentItem.id}").assertIsDisplayed()
    }

    @Test
    fun deleteGroupCascade_displaysAccurateRecursiveCountsAndDeletesSubtreeOnly(): Unit = runBlocking {
        val parent = ClipboardGroup(id = "g_parent", name = "والد", parentGroupId = null)
        val child = ClipboardGroup(id = "g_child", name = "زیرمجموعه", parentGroupId = "g_parent")
        val grandChild = ClipboardGroup(id = "g_grand", name = "نوه", parentGroupId = "g_child")
        val unrelated = ClipboardGroup(id = "g_other", name = "متفرقه", parentGroupId = null)

        db.clipboardDao().insertGroup(parent)
        db.clipboardDao().insertGroup(child)
        db.clipboardDao().insertGroup(grandChild)
        db.clipboardDao().insertGroup(unrelated)

        val itemInParent = ClipboardVaultManager.savePermanentItem(db.clipboardDao(), "P1", "g_parent", "مورد اول")!!
        val itemInGrand = ClipboardVaultManager.savePermanentItem(db.clipboardDao(), "G1", "g_grand", "مورد نوه")!!
        val itemUnrelated = ClipboardVaultManager.savePermanentItem(db.clipboardDao(), "O1", "g_other", "مورد سالم")!!
        val recent = ClipboardVaultManager.recordCopy(db.clipboardDao(), "Recent Keep")!!

        composeTestRule.setContent {
            CartinoTheme {
                ClipboardScreen(viewModel = viewModel)
            }
        }

        composeTestRule.waitUntil(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("clipboard_group_${parent.id}").assertIsDisplayed()
            }.isSuccess
        }

        composeTestRule.onNodeWithTag("clipboard_group_menu_${parent.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_group_delete_${parent.id}").performClick()

        composeTestRule.waitUntil(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("clipboard_delete_confirm_dialog").assertIsDisplayed()
            }.isSuccess
        }

        // Verify recursive counts (3 groups: parent + child + grandChild, 2 items)
        val expectedCountText = "با حذف این لیست، \u20683\u2069 لیست و \u20682\u2069 آیتم حذف خواهند شد. آیا مطمئن هستید؟"
        composeTestRule.onNodeWithText(expectedCountText).assertIsDisplayed()

        composeTestRule.onNodeWithTag("clipboard_delete_confirm").performClick()

        composeTestRule.waitUntil(5000) {
            runBlocking { db.clipboardDao().getAllGroupsList().size == 1 }
        }

        assertNull(db.clipboardDao().getGroupById(parent.id))
        assertNull(db.clipboardDao().getGroupById(child.id))
        assertNull(db.clipboardDao().getGroupById(grandChild.id))
        assertNull(db.clipboardDao().getItemById(itemInParent.id))
        assertNull(db.clipboardDao().getItemById(itemInGrand.id))

        assertNotNull(db.clipboardDao().getGroupById(unrelated.id))
        assertNotNull(db.clipboardDao().getItemById(itemUnrelated.id))
        assertNotNull(db.clipboardDao().getItemById(recent.id))
    }

    @Test
    fun breadcrumb_displaysNestedPathAndJumpsToAncestorAndRoot(): Unit = runBlocking {
        val g1 = ClipboardGroup(id = "b_1", name = "سطح یک", parentGroupId = null)
        val g2 = ClipboardGroup(id = "b_2", name = "سطح دو", parentGroupId = "b_1")
        val g3 = ClipboardGroup(id = "b_3", name = "سطح سه", parentGroupId = "b_2")
        db.clipboardDao().insertGroup(g1)
        db.clipboardDao().insertGroup(g2)
        db.clipboardDao().insertGroup(g3)

        composeTestRule.setContent {
            CartinoTheme {
                ClipboardScreen(viewModel = viewModel)
            }
        }

        composeTestRule.waitUntil(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("clipboard_group_${g1.id}").assertIsDisplayed()
            }.isSuccess
        }

        composeTestRule.onNodeWithTag("clipboard_group_${g1.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_group_${g2.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_group_${g3.id}").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_breadcrumb").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_breadcrumb_root").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_breadcrumb_group_${g1.id}").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_breadcrumb_group_${g2.id}").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_breadcrumb_group_${g3.id}").assertIsDisplayed()

        // Jump to g1 via breadcrumb
        composeTestRule.onNodeWithTag("clipboard_breadcrumb_group_${g1.id}").performClick()
        composeTestRule.waitForIdle()
        assertEquals(g1.id, viewModel.currentClipboardGroupId.value)
        composeTestRule.onNodeWithTag("clipboard_group_${g2.id}").assertIsDisplayed()

        // Jump to root via breadcrumb
        composeTestRule.onNodeWithTag("clipboard_breadcrumb_root").performClick()
        composeTestRule.waitForIdle()
        assertNull(viewModel.currentClipboardGroupId.value)
        composeTestRule.onNodeWithTag("clipboard_recent_row").assertIsDisplayed()
    }
}
