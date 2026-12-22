package com.example

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CartinoDatabase
import com.example.data.model.ClipboardGroup
import com.example.data.model.ClipboardItem
import com.example.ui.CartinoViewModel
import com.example.ui.MainScreen
import com.example.ui.screens.ClipboardScreen
import com.example.ui.theme.CartinoTheme
import com.example.util.ClipboardMediaStorage
import com.example.util.ClipboardVaultManager
import com.example.util.SecurityManager
import java.io.File
import kotlin.random.Random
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

    private fun readTextLayoutResult(testTag: String, useUnmergedTree: Boolean = false): TextLayoutResult {
        val node = composeTestRule.onNodeWithTag(testTag, useUnmergedTree = useUnmergedTree).fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        val action = node.config[SemanticsActions.GetTextLayoutResult]
        val succeeded = action.action?.invoke(results) ?: false
        assertTrue("GetTextLayoutResult failed for $testTag", succeeded && results.isNotEmpty())
        return results.first()
    }

    @Test
    fun itemRow_displaysFullLongNameWithoutEllipsis(): Unit = runBlocking {
        val longName = "این یک نام بسیار طولانی برای آیتم کلیپ‌بورد است که باید به‌صورت کامل در چندین خط بدون هیچ برش و نقطه‌چین نمایش داده شود — " +
            "Long Clipboard Item Title Segment One Segment Two Segment Three Segment Four Segment Five Segment Six Segment Seven Segment Eight Segment Nine Segment Ten"
        val saved = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "short-content",
            groupId = null,
            name = longName
        )!!

        composeTestRule.setContent {
            CartinoTheme {
                ClipboardScreen(viewModel = viewModel)
            }
        }
        composeTestRule.waitUntil(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("clipboard_item_title_${saved.id}", useUnmergedTree = true).assertIsDisplayed()
            }.isSuccess
        }

        composeTestRule.onNodeWithTag("clipboard_item_title_${saved.id}", useUnmergedTree = true).assertTextEquals(longName)
        val layoutResult = readTextLayoutResult("clipboard_item_title_${saved.id}", useUnmergedTree = true)
        val diag = "lines=${layoutResult.lineCount}, maxLines=${layoutResult.layoutInput.maxLines}, overflow=${layoutResult.layoutInput.overflow}, hasOverflow=${layoutResult.hasVisualOverflow}"
        assertEquals(diag, Int.MAX_VALUE, layoutResult.layoutInput.maxLines)
        assertNotEquals(diag, TextOverflow.Ellipsis, layoutResult.layoutInput.overflow)
        assertFalse(diag, layoutResult.hasVisualOverflow)
        assertFalse(diag, layoutResult.isLineEllipsized(layoutResult.lineCount - 1))
    }

    @Test
    fun itemMenu_hasViewOptionForPermanentAndRecentItems_andOpensFullscreenViewer(): Unit = runBlocking {
        val perm = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "FULL_PERM_LINE_1\nFULL_PERM_LINE_2",
            groupId = null,
            name = "آیتم دائمی"
        )!!
        val recent = ClipboardVaultManager.recordCopy(
            dao = db.clipboardDao(),
            content = "RECENT_FULL_CONTENT_XYZ",
            name = "کپی اخیر تست"
        )!!

        composeTestRule.setContent {
            CartinoTheme {
                ClipboardScreen(viewModel = viewModel)
            }
        }
        composeTestRule.waitUntil(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("clipboard_item_menu_${perm.id}").assertIsDisplayed()
            }.isSuccess
        }

        // Permanent item menu -> View opens fullscreen viewer without copying to clipboard
        composeTestRule.onNodeWithTag("clipboard_item_menu_${perm.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_item_view_${perm.id}").assertIsDisplayed()
        composeTestRule.onNodeWithText("نمایش").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_item_view_${perm.id}").performClick()

        composeTestRule.waitUntil(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("clipboard_viewer_dialog").assertIsDisplayed()
            }.isSuccess
        }
        composeTestRule.onNodeWithTag("clipboard_viewer_title").assertTextEquals("آیتم دائمی")
        composeTestRule.onNodeWithTag("clipboard_viewer_content").assertTextEquals("FULL_PERM_LINE_1\nFULL_PERM_LINE_2")
        assertEquals("", systemClipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty())

        composeTestRule.onNodeWithTag("clipboard_viewer_close").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_viewer_dialog").assertDoesNotExist()

        // Recent item menu -> View opens fullscreen viewer as well
        composeTestRule.onNodeWithTag("clipboard_recent_row").performClick()
        composeTestRule.waitUntil(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("clipboard_item_menu_${recent.id}").assertIsDisplayed()
            }.isSuccess
        }

        composeTestRule.onNodeWithTag("clipboard_item_menu_${recent.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_item_view_${recent.id}").performClick()

        composeTestRule.waitUntil(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("clipboard_viewer_dialog").assertIsDisplayed()
            }.isSuccess
        }
        composeTestRule.onNodeWithTag("clipboard_viewer_content").assertTextEquals("RECENT_FULL_CONTENT_XYZ")
    }

    @Test
    fun viewer_displaysFullDecryptedContent_evenForSensitiveItem_whileListStaysMasked(): Unit = runBlocking {
        val secretContent = "SECRET_LINE_1\nSECRET_LINE_2\nSECRET_TOKEN_999"
        val sensitive = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = secretContent,
            groupId = null,
            name = "آیتم محرمانه",
            isSensitive = true
        )!!

        composeTestRule.setContent {
            CartinoTheme {
                ClipboardScreen(viewModel = viewModel)
            }
        }
        composeTestRule.waitUntil(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("clipboard_item_${sensitive.id}").assertIsDisplayed()
            }.isSuccess
        }

        // List preview stays masked
        composeTestRule.onNodeWithText("••••••••").assertIsDisplayed()
        assertEquals(0, composeTestRule.onAllNodesWithText(secretContent).fetchSemanticsNodes().size)

        // Open fullscreen viewer via View option -> unmasked full decrypted content shown
        composeTestRule.onNodeWithTag("clipboard_item_menu_${sensitive.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_item_view_${sensitive.id}").performClick()

        composeTestRule.waitUntil(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("clipboard_viewer_dialog").assertIsDisplayed()
            }.isSuccess
        }
        composeTestRule.onNodeWithTag("clipboard_viewer_content").assertTextEquals(secretContent)
    }

    @Test
    fun viewer_appliesSavedDirection_rtlLtrAndAuto(): Unit = runBlocking {
        val rtlItem = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "Mixed English Start محتوای راست به چپ",
            groupId = null,
            name = "آیتم راست‌به‌چپ",
            direction = ClipboardItem.DIRECTION_RTL
        )!!
        val ltrItem = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "متن فارسی با جهت چپ‌به‌راست",
            groupId = null,
            name = "آیتم چپ‌به‌راست",
            direction = ClipboardItem.DIRECTION_LTR
        )!!
        val autoLtrItem = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "https://cartino.example.com/auto-ltr",
            groupId = null,
            name = "آیتم خودکار انگلیسی",
            direction = ClipboardItem.DIRECTION_AUTO
        )!!
        val autoRtlItem = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "سلام متن خودکار فارسی",
            groupId = null,
            name = "آیتم خودکار فارسی",
            direction = ClipboardItem.DIRECTION_AUTO
        )!!

        composeTestRule.setContent {
            CartinoTheme {
                ClipboardScreen(viewModel = viewModel)
            }
        }
        composeTestRule.waitUntil(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("clipboard_list").performScrollToNode(hasTestTag("clipboard_item_menu_${rtlItem.id}"))
                composeTestRule.onNodeWithTag("clipboard_item_menu_${rtlItem.id}").assertIsDisplayed()
            }.isSuccess
        }

        fun openViewerAndReadLayout(itemId: String): TextLayoutResult {
            composeTestRule.onNodeWithTag("clipboard_list").performScrollToNode(hasTestTag("clipboard_item_menu_${itemId}"))
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("clipboard_item_menu_${itemId}").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("clipboard_item_view_${itemId}").performClick()
            composeTestRule.waitUntil(5000) {
                runCatching {
                    composeTestRule.onNodeWithTag("clipboard_viewer_content").assertIsDisplayed()
                }.isSuccess
            }
            val layout = readTextLayoutResult("clipboard_viewer_content")
            composeTestRule.onNodeWithTag("clipboard_viewer_close").performClick()
            composeTestRule.waitForIdle()
            return layout
        }

        val rtlLayout = openViewerAndReadLayout(rtlItem.id)
        assertEquals(TextDirection.Rtl, rtlLayout.layoutInput.style.textDirection)
        assertEquals(LayoutDirection.Rtl, rtlLayout.layoutInput.layoutDirection)
        assertEquals(ResolvedTextDirection.Rtl, rtlLayout.getParagraphDirection(0))

        val ltrLayout = openViewerAndReadLayout(ltrItem.id)
        assertEquals(TextDirection.Ltr, ltrLayout.layoutInput.style.textDirection)
        assertEquals(LayoutDirection.Ltr, ltrLayout.layoutInput.layoutDirection)
        assertEquals(ResolvedTextDirection.Ltr, ltrLayout.getParagraphDirection(0))

        val autoLtrLayout = openViewerAndReadLayout(autoLtrItem.id)
        assertEquals(TextDirection.Content, autoLtrLayout.layoutInput.style.textDirection)
        assertEquals(LayoutDirection.Ltr, autoLtrLayout.layoutInput.layoutDirection)
        assertEquals(ResolvedTextDirection.Ltr, autoLtrLayout.getParagraphDirection(0))

        val autoRtlLayout = openViewerAndReadLayout(autoRtlItem.id)
        assertEquals(TextDirection.Content, autoRtlLayout.layoutInput.style.textDirection)
        assertEquals(LayoutDirection.Rtl, autoRtlLayout.layoutInput.layoutDirection)
        assertEquals(ResolvedTextDirection.Rtl, autoRtlLayout.getParagraphDirection(0))
    }

    @Test
    fun viewer_copyButtonCopiesFullContentToSystemClipboardAndShowsToast(): Unit = runBlocking {
        val fullContent = "COPY_FROM_VIEWER_2026\nSECOND_LINE"
        val saved = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = fullContent,
            groupId = null,
            name = "آیتم کپی از نمایشگر"
        )!!

        composeTestRule.setContent {
            CartinoTheme {
                ClipboardScreen(viewModel = viewModel)
            }
        }
        composeTestRule.waitUntil(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("clipboard_item_menu_${saved.id}").assertIsDisplayed()
            }.isSuccess
        }

        composeTestRule.onNodeWithTag("clipboard_item_menu_${saved.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_item_view_${saved.id}").performClick()

        composeTestRule.waitUntil(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("clipboard_viewer_copy").assertIsDisplayed()
            }.isSuccess
        }
        assertEquals("", systemClipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty())

        composeTestRule.onNodeWithTag("clipboard_viewer_copy").performClick()
        composeTestRule.waitUntil(5000) {
            ShadowLooper.idleMainLooper()
            ShadowToast.getTextOfLatestToast() != null
        }
        ClipboardVaultManager.awaitPendingJobsForTesting()

        assertEquals(fullContent, systemClipboard.primaryClip?.getItemAt(0)?.text?.toString())
        assertEquals("در کلیپ‌بورد کپی شد", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun viewer_closeButtonAndSystemBackDismissOnlyViewerAndStayOnClipboardScreen(): Unit = runBlocking {
        val group = ClipboardGroup(id = "grp_viewer", name = "لیست داخلی", parentGroupId = null)
        db.clipboardDao().insertGroup(group)
        val item = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "INSIDE_SUBGROUP_CONTENT",
            groupId = group.id,
            name = "آیتم زیرلیست"
        )!!

        var backDispatcher: OnBackPressedDispatcher? = null
        composeTestRule.setContent {
            backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            CartinoTheme {
                MainScreen(viewModel = viewModel)
            }
        }
        composeTestRule.waitForIdle()

        // Navigate into Features -> Clipboard -> Subgroup
        composeTestRule.onNodeWithTag("nav_tab_features").performClick()
        composeTestRule.waitUntil(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("feature_card_clipboard").assertIsDisplayed()
            }.isSuccess
        }
        composeTestRule.onNodeWithTag("feature_card_clipboard").performClick()
        composeTestRule.waitUntil(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("clipboard_group_${group.id}").assertIsDisplayed()
            }.isSuccess
        }
        composeTestRule.onNodeWithTag("clipboard_group_${group.id}").performClick()
        composeTestRule.waitUntil(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("clipboard_item_menu_${item.id}").assertIsDisplayed()
            }.isSuccess
        }

        // Open viewer and dismiss via Close button -> stays in Clipboard subgroup
        composeTestRule.onNodeWithTag("clipboard_item_menu_${item.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_item_view_${item.id}").performClick()
        composeTestRule.waitUntil(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("clipboard_viewer_dialog").assertIsDisplayed()
            }.isSuccess
        }

        composeTestRule.onNodeWithTag("clipboard_viewer_close").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_viewer_dialog").assertDoesNotExist()
        composeTestRule.onNodeWithTag("features_top_bar_title").assertTextEquals("کلیپ‌بورد")
        composeTestRule.onNodeWithTag("clipboard_breadcrumb_group_${group.id}").assertIsDisplayed()

        // Re-open viewer and dismiss via System Back -> closes ONLY viewer and stays in Clipboard subgroup
        composeTestRule.onNodeWithTag("clipboard_item_menu_${item.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_item_view_${item.id}").performClick()
        composeTestRule.waitUntil(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("clipboard_viewer_dialog").assertIsDisplayed()
            }.isSuccess
        }

        composeTestRule.runOnUiThread {
            backDispatcher?.onBackPressed()
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_viewer_dialog").assertDoesNotExist()
        composeTestRule.onNodeWithTag("features_top_bar_title").assertTextEquals("کلیپ‌بورد")
        composeTestRule.onNodeWithTag("clipboard_breadcrumb_group_${group.id}").assertIsDisplayed()
    }

    @Test
    fun addItemSheet_longContentOver10000Chars_savesWithoutLengthError(): Unit = runBlocking {
        val longContent = "متن بلند فارسی و انگلیسی ".repeat(500) // > 12,000 chars
        assertTrue(longContent.length > 10_000)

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

        composeTestRule.onNodeWithTag("clipboard_item_name_input").performScrollTo().performTextInput("آیتم طولانی")
        composeTestRule.onNodeWithTag("clipboard_item_content_input").performScrollTo().performTextReplacement(longContent)
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_item_content_error").assertDoesNotExist()
        composeTestRule.onNodeWithTag("clipboard_item_save").performClick()

        composeTestRule.waitUntil(5000) {
            runBlocking { db.clipboardDao().getAllPermanentItemsList().size == 1 }
        }

        val saved = db.clipboardDao().getAllPermanentItemsList().single()
        assertEquals("آیتم طولانی", saved.name)
        assertEquals(longContent, saved.decrypted().content)
    }

    @Test
    fun viewer_liveDirectionSelector_updatesRenderLiveAndPersistsWithoutMutatingOtherFields(): Unit = runBlocking {
        val fixedTimestamp = 1_700_000_000_000L
        val recentContent = "Mixed Start محتوای راست به چپ"
        val recentItem = ClipboardVaultManager.recordCopy(
            dao = db.clipboardDao(),
            content = recentContent,
            name = "آیتم اخیر زنده",
            direction = ClipboardItem.DIRECTION_AUTO,
            isSensitive = false,
            nowMillis = fixedTimestamp
        )!!
        val originalHash = recentItem.contentHash
        val originalUpdatedAt = recentItem.updatedAt

        composeTestRule.setContent {
            CartinoTheme {
                ClipboardScreen(viewModel = viewModel)
            }
        }
        composeTestRule.waitUntil(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("clipboard_recent_row").assertIsDisplayed()
            }.isSuccess
        }

        composeTestRule.onNodeWithTag("clipboard_recent_row").performClick()
        composeTestRule.waitUntil(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("clipboard_item_menu_${recentItem.id}").assertIsDisplayed()
            }.isSuccess
        }

        composeTestRule.onNodeWithTag("clipboard_item_menu_${recentItem.id}").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_item_view_${recentItem.id}").performClick()

        composeTestRule.waitUntil(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("clipboard_viewer_dialog").assertIsDisplayed()
            }.isSuccess
        }

        // Initial selection matches stored DIRECTION_AUTO and renders AUTO (LTR due to leading Latin)
        composeTestRule.onNodeWithTag("clipboard_viewer_direction_auto").assertIsSelected()
        composeTestRule.onNodeWithTag("clipboard_viewer_direction_rtl").assertIsNotSelected()
        composeTestRule.onNodeWithTag("clipboard_viewer_direction_ltr").assertIsNotSelected()
        val initialLayout = readTextLayoutResult("clipboard_viewer_content")
        assertEquals(TextDirection.Content, initialLayout.layoutInput.style.textDirection)
        assertEquals(LayoutDirection.Ltr, initialLayout.layoutInput.layoutDirection)

        // Click RTL -> updates viewer content render live WITHOUT closing/reopening and persists to DB
        ShadowToast.reset()
        composeTestRule.onNodeWithTag("clipboard_viewer_direction_rtl").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_viewer_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_viewer_direction_rtl").assertIsSelected()
        composeTestRule.onNodeWithTag("clipboard_viewer_direction_auto").assertIsNotSelected()
        composeTestRule.onNodeWithTag("clipboard_viewer_direction_ltr").assertIsNotSelected()

        val liveRtlLayout = readTextLayoutResult("clipboard_viewer_content")
        assertEquals(TextDirection.Rtl, liveRtlLayout.layoutInput.style.textDirection)
        assertEquals(LayoutDirection.Rtl, liveRtlLayout.layoutInput.layoutDirection)
        assertEquals(ResolvedTextDirection.Rtl, liveRtlLayout.getParagraphDirection(0))
        assertNull(ShadowToast.getTextOfLatestToast())

        composeTestRule.waitUntil(5000) {
            runBlocking {
                db.clipboardDao().getItemById(recentItem.id)?.direction == ClipboardItem.DIRECTION_RTL
            }
        }

        val dbAfterRtl = db.clipboardDao().getItemById(recentItem.id)!!
        assertEquals(ClipboardItem.DIRECTION_RTL, dbAfterRtl.direction)
        assertTrue(dbAfterRtl.isRecent)
        assertEquals(originalHash, dbAfterRtl.contentHash)
        assertEquals(originalUpdatedAt, dbAfterRtl.updatedAt)
        assertEquals("آیتم اخیر زنده", dbAfterRtl.name)
        assertEquals(recentContent, dbAfterRtl.decrypted().content)
        assertFalse(dbAfterRtl.isSensitive)
    }

    @Test
    fun recentOverflowMenu_presentInRecentView_withClearAllOption_andHiddenOutsideRecentView() {
        composeTestRule.setContent {
            CartinoTheme {
                ClipboardScreen(viewModel = viewModel)
            }
        }
        composeTestRule.waitForIdle()

        // Hidden at root
        composeTestRule.onNodeWithTag("clipboard_recent_menu").assertDoesNotExist()

        // Navigate into recent view
        composeTestRule.runOnUiThread {
            viewModel.setCurrentClipboardGroupId(CartinoViewModel.CLIPBOARD_VIRTUAL_RECENT_ID)
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_recent_menu").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_recent_clear_all").assertIsDisplayed()
        composeTestRule.onNodeWithText("حذف همه کپی‌های اخیر").assertIsDisplayed()
    }

    @Test
    fun clearAllRecentDialog_showsTotalCount_cancelPreservesAll_confirmDeletesOnlyRecentAndMediaWithToast(): Unit = runBlocking {
        ClipboardMediaStorage.setTestKeyProviderForTesting {
            val field = SecurityManager::class.java.getDeclaredField("cachedSecretKey")
            field.isAccessible = true
            field.get(SecurityManager) as SecretKey
        }
        val tempDir = File(application.cacheDir, "clear_all_recent_ui_test").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            val recentText1 = ClipboardVaultManager.recordCopy(application, "UI_RECENT_1", nowMillis = 1_000L)!!
            val recentText2 = ClipboardVaultManager.recordCopy(application, "UI_RECENT_2", nowMillis = 2_000L)!!
            val recentImg = ClipboardVaultManager.recordImageCopyFromBytes(
                context = application,
                bytes = Random(801).nextBytes(2048),
                mimeType = "image/png",
                nowMillis = 3_000L
            )!!
            val permText = ClipboardVaultManager.savePermanentItem(
                context = application,
                content = "UI_PERM_KEEP",
                groupId = null,
                name = "متن دائمی"
            )!!
            val permImgFile = File(tempDir, "perm_keep.png").apply {
                writeBytes(Random(802).nextBytes(2048))
            }
            val permImg = ClipboardVaultManager.savePermanentImageFromUri(
                context = application,
                uri = android.net.Uri.fromFile(permImgFile),
                groupId = null,
                name = "تصویر دائمی"
            )

            composeTestRule.setContent {
                CartinoTheme {
                    ClipboardScreen(viewModel = viewModel)
                }
            }

            composeTestRule.waitUntil(5000) {
                runCatching {
                    composeTestRule.onNodeWithTag("clipboard_recent_row").assertIsDisplayed()
                }.isSuccess
            }
            composeTestRule.onNodeWithTag("clipboard_recent_row").performClick()
            composeTestRule.waitUntil(5000) {
                runCatching {
                    composeTestRule.onNodeWithTag("clipboard_recent_menu").assertIsDisplayed()
                }.isSuccess
            }

            // Open menu -> Clear all -> verify dialog shows total recent count (3)
            composeTestRule.onNodeWithTag("clipboard_recent_menu").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("clipboard_recent_clear_all").performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("clipboard_recent_clear_confirm_dialog").assertIsDisplayed()
            composeTestRule.onNodeWithText(
                "آیا از حذف همه \u20683\u2069 مورد کپی اخیر (متن و تصویر) و فایل‌های رسانه آن‌ها مطمئن هستید؟ آیتم‌های دائمی دست‌نخورده باقی می‌مانند."
            ).assertIsDisplayed()

            // Cancel -> nothing deleted
            composeTestRule.onNodeWithTag("clipboard_recent_clear_cancel").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("clipboard_recent_clear_confirm_dialog").assertDoesNotExist()
            assertEquals(3, db.clipboardDao().countRecentItems())
            assertTrue(ClipboardMediaStorage.exists(application, recentImg.storageName!!))

            // Re-open -> Confirm -> deletes all 3 recent rows & media; permanent items stay untouched; toast shown
            ShadowToast.reset()
            composeTestRule.onNodeWithTag("clipboard_recent_menu").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("clipboard_recent_clear_all").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("clipboard_recent_clear_confirm").performClick()

            composeTestRule.waitUntil(5000) {
                ShadowLooper.idleMainLooper()
                runBlocking { db.clipboardDao().countRecentItems() == 0 } &&
                    ShadowToast.getTextOfLatestToast() != null
            }

            assertNull(db.clipboardDao().getItemById(recentText1.id))
            assertNull(db.clipboardDao().getItemById(recentText2.id))
            assertNull(db.clipboardDao().getItemById(recentImg.id))
            assertFalse(ClipboardMediaStorage.exists(application, recentImg.storageName!!))

            assertNotNull(db.clipboardDao().getItemById(permText.id))
            assertNotNull(db.clipboardDao().getItemById(permImg.id))
            assertTrue(ClipboardMediaStorage.exists(application, permImg.storageName!!))
            assertEquals("\u20683\u2069 مورد کپی اخیر حذف شد", ShadowToast.getTextOfLatestToast())
        } finally {
            ClipboardMediaStorage.setTestKeyProviderForTesting(null)
            ClipboardMediaStorage.getMediaDirectory(application).deleteRecursively()
            tempDir.deleteRecursively()
        }
    }
}
