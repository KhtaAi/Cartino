package com.example

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CartinoDatabase
import com.example.ui.CartinoViewModel
import com.example.ui.ClipboardReturnMode
import com.example.ui.screens.ClipboardScreenContent
import com.example.ui.screens.SecuritySettingsScreen
import com.example.ui.theme.CartinoTheme
import com.example.util.ClipboardVaultManager
import com.example.util.SecurityManager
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
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ClipboardSettingsTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var application: Application
    private lateinit var db: CartinoDatabase
    private lateinit var viewModel: CartinoViewModel
    private lateinit var systemClipboard: ClipboardManager

    private fun prefs() = application.getSharedPreferences(ClipboardVaultManager.PREFS_NAME, Context.MODE_PRIVATE)

    @Before
    fun setup(): Unit = runBlocking {
        application = ApplicationProvider.getApplicationContext()
        prefs().edit().clear().commit()
        ShadowToast.reset()

        val keyGen = KeyGenerator.getInstance("AES")
        keyGen.init(256)
        setSecurityManagerTestKey(keyGen.generateKey())

        db = CartinoDatabase.getDatabase(application)
        db.clipboardDao().clearAllItems()
        db.clipboardDao().clearAllGroups()

        systemClipboard = application.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        systemClipboard.setPrimaryClip(ClipData.newPlainText("", ""))

        viewModel = CartinoViewModel(application)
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
    fun clipboardSection_defaultsAndExpandedStatePersistAcrossRecomposition() {
        var renderEpoch by mutableIntStateOf(0)

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    if (renderEpoch >= 0) {
                        androidx.compose.runtime.key(renderEpoch) {
                            SecuritySettingsScreen(viewModel = viewModel)
                        }
                    }
                }
            }
        }
        composeTestRule.waitForIdle()

        // Section visible and expanded by default with agreed defaults
        composeTestRule.onNodeWithTag("clipboard_settings_section").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_settings_record_switch").performScrollTo().assertIsOn()
        composeTestRule.onNodeWithTag("clipboard_settings_read_on_open_switch").performScrollTo().assertIsOn()
        composeTestRule.onNodeWithText(
            "به‌دلیل محدودیت اندروید، فقط آخرین متن کپی‌شده هنگام باز شدن اپ و پس از احراز هویت ثبت می‌شود؛ ثبت پیوسته در پس‌زمینه ممکن نیست."
        ).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_settings_cap_input").performScrollTo().assertTextContains("25")
        composeTestRule.onNodeWithTag("clipboard_settings_ttl_24h").performScrollTo().assertIsSelected()
        composeTestRule.onNodeWithTag("clipboard_settings_return_only_ccb").performScrollTo().assertIsSelected()

        // Collapse section -> saves pref false & hides content
        composeTestRule.onNodeWithTag("clipboard_settings_section_header").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        assertFalse(prefs().getBoolean(CartinoViewModel.PREF_SETTINGS_CLIPBOARD_EXPANDED, true))
        composeTestRule.onNodeWithTag("clipboard_settings_record_switch").assertDoesNotExist()

        // Re-create screen -> stays collapsed from pref
        renderEpoch++
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_settings_section").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("clipboard_settings_record_switch").assertDoesNotExist()

        // Re-expand section -> saves pref true & shows content
        composeTestRule.onNodeWithTag("clipboard_settings_section_header").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        assertTrue(prefs().getBoolean(CartinoViewModel.PREF_SETTINGS_CLIPBOARD_EXPANDED, false))
        composeTestRule.onNodeWithTag("clipboard_settings_record_switch").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun clipboardSwitches_persistToExistingPhase1PrefKeys() {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    SecuritySettingsScreen(viewModel = viewModel)
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_settings_record_switch").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("clipboard_settings_read_on_open_switch").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        assertFalse(ClipboardVaultManager.isInAppCopyCaptureEnabled(application))
        assertFalse(ClipboardVaultManager.isReadSystemClipboardOnOpenEnabled(application))
        assertFalse(prefs().getBoolean(ClipboardVaultManager.PREF_CAPTURE_IN_APP_COPIES, true))
        assertFalse(prefs().getBoolean(ClipboardVaultManager.PREF_READ_SYSTEM_CLIPBOARD_ON_OPEN, true))

        // Fresh ViewModel must restore persisted values from the same Phase 1 keys
        val freshVm = CartinoViewModel(application)
        assertFalse(freshVm.clipboardCaptureInAppCopies.value)
        assertFalse(freshVm.clipboardReadSystemOnOpen.value)
    }

    @Test
    fun recentCapInput_showsErrorOnInvalid_doesNotPersistInvalid_andSavesValidImmediately() {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    SecuritySettingsScreen(viewModel = viewModel)
                }
            }
        }
        composeTestRule.waitForIdle()

        // Below minimum (< 5)
        composeTestRule.onNodeWithTag("clipboard_settings_cap_input").performScrollTo().performTextReplacement("3")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_settings_cap_error").performScrollTo().assertIsDisplayed()
        assertEquals(25, viewModel.clipboardRecentMaxCount.value)
        assertEquals(25, ClipboardVaultManager.getRecentMaxCount(application))

        // Above maximum (> 200)
        composeTestRule.onNodeWithTag("clipboard_settings_cap_input").performScrollTo().performTextReplacement("250")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_settings_cap_error").performScrollTo().assertIsDisplayed()
        assertEquals(25, viewModel.clipboardRecentMaxCount.value)
        assertEquals(25, ClipboardVaultManager.getRecentMaxCount(application))

        // Empty input
        composeTestRule.onNodeWithTag("clipboard_settings_cap_input").performScrollTo().performTextReplacement("")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_settings_cap_error").performScrollTo().assertIsDisplayed()
        assertEquals(25, viewModel.clipboardRecentMaxCount.value)

        // Valid input -> clears error and persists immediately to Phase 1 pref key
        composeTestRule.onNodeWithTag("clipboard_settings_cap_input").performScrollTo().performTextReplacement("75")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_settings_cap_error").assertDoesNotExist()
        assertEquals(75, viewModel.clipboardRecentMaxCount.value)
        assertEquals(75, prefs().getInt(ClipboardVaultManager.PREF_RECENT_MAX_COUNT, -1))
    }

    @Test
    fun viewModelSetters_coerceCapToRange_andValidateTtlAndReturnMode() {
        viewModel.setClipboardRecentMaxCount(1)
        assertEquals(5, viewModel.clipboardRecentMaxCount.value)
        assertEquals(5, ClipboardVaultManager.getRecentMaxCount(application))

        viewModel.setClipboardRecentMaxCount(500)
        assertEquals(200, viewModel.clipboardRecentMaxCount.value)
        assertEquals(200, ClipboardVaultManager.getRecentMaxCount(application))

        viewModel.setClipboardRecentTtlHours(-10)
        assertEquals(24, viewModel.clipboardRecentTtlHours.value)

        viewModel.setClipboardRecentTtlHours(99)
        assertEquals(24, viewModel.clipboardRecentTtlHours.value)

        viewModel.setClipboardRecentTtlHours(168)
        assertEquals(168, viewModel.clipboardRecentTtlHours.value)
        assertEquals(168, ClipboardVaultManager.getRecentTtlHours(application))

        assertEquals(ClipboardReturnMode.ONLY_CCB, ClipboardReturnMode.fromPref("UNKNOWN_MODE"))
    }

    @Test
    fun ttlAndReturnModeSelectors_persistSelectionAcrossViewModels() {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    SecuritySettingsScreen(viewModel = viewModel)
                }
            }
        }
        composeTestRule.waitForIdle()

        // Test TTL options
        composeTestRule.onNodeWithTag("clipboard_settings_ttl_1h").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_settings_ttl_1h").assertIsSelected()
        assertEquals(1, prefs().getInt(ClipboardVaultManager.PREF_RECENT_TTL_HOURS, -1))

        composeTestRule.onNodeWithTag("clipboard_settings_ttl_7d").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_settings_ttl_7d").assertIsSelected()
        assertEquals(168, prefs().getInt(ClipboardVaultManager.PREF_RECENT_TTL_HOURS, -1))

        composeTestRule.onNodeWithTag("clipboard_settings_ttl_never").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_settings_ttl_never").assertIsSelected()
        assertEquals(0, prefs().getInt(ClipboardVaultManager.PREF_RECENT_TTL_HOURS, -1))

        composeTestRule.onNodeWithTag("clipboard_settings_ttl_24h").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_settings_ttl_24h").assertIsSelected()
        assertEquals(24, prefs().getInt(ClipboardVaultManager.PREF_RECENT_TTL_HOURS, -1))

        // Test Return Mode options
        composeTestRule.onNodeWithTag("clipboard_settings_return_off").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_settings_return_off").assertIsSelected()
        composeTestRule.onNodeWithTag("clipboard_settings_return_only_ccb").assertIsNotSelected()
        assertEquals("OFF", prefs().getString(CartinoViewModel.PREF_CLIPBOARD_RETURN_MODE, null))

        composeTestRule.onNodeWithTag("clipboard_settings_return_always").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("clipboard_settings_return_always").assertIsSelected()
        assertEquals("ALWAYS", prefs().getString(CartinoViewModel.PREF_CLIPBOARD_RETURN_MODE, null))

        // Verify fresh ViewModel reads persisted values
        val freshVm = CartinoViewModel(application)
        assertEquals(24, freshVm.clipboardRecentTtlHours.value)
        assertEquals(ClipboardReturnMode.ALWAYS, freshVm.clipboardReturnMode.value)
    }

    @Test
    fun copyRowClick_whenReturnModeAlways_invokesOnReturnToPreviousAppExactlyOnce(): Unit = runBlocking {
        val item = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "ALWAYS_RETURN_TEXT",
            groupId = null,
            name = "متن تستی"
        )!!
        viewModel.setClipboardReturnMode(ClipboardReturnMode.ALWAYS)

        var returnCallbackCount by mutableIntStateOf(0)
        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    val mode by viewModel.clipboardReturnMode.collectAsState()
                    ClipboardScreenContent(
                        viewModel = viewModel,
                        returnMode = mode,
                        onReturnToPreviousApp = { returnCallbackCount++ }
                    )
                }
            }
        }

        composeTestRule.waitUntil(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("clipboard_item_${item.id}").assertIsDisplayed()
            }.isSuccess
        }

        composeTestRule.onNodeWithTag("clipboard_item_${item.id}").performClick()
        composeTestRule.waitUntil(5000) {
            ShadowLooper.idleMainLooper()
            ShadowToast.getTextOfLatestToast() != null
        }
        ClipboardVaultManager.awaitPendingJobsForTesting()

        assertEquals("ALWAYS_RETURN_TEXT", systemClipboard.primaryClip?.getItemAt(0)?.text?.toString())
        assertEquals(1, returnCallbackCount)
    }

    @Test
    fun copyRowClick_whenReturnModeOffOrOnlyCcb_doesNotInvokeOnReturnToPreviousApp(): Unit = runBlocking {
        val item = ClipboardVaultManager.savePermanentItem(
            dao = db.clipboardDao(),
            content = "NO_RETURN_TEXT",
            groupId = null,
            name = "آیتم معمولی"
        )!!

        var modeState by mutableStateOf(ClipboardReturnMode.OFF)
        var returnCallbackCount = 0

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                CartinoTheme {
                    ClipboardScreenContent(
                        viewModel = viewModel,
                        returnMode = modeState,
                        onReturnToPreviousApp = { returnCallbackCount++ }
                    )
                }
            }
        }

        composeTestRule.waitUntil(5000) {
            runCatching {
                composeTestRule.onNodeWithTag("clipboard_item_${item.id}").assertIsDisplayed()
            }.isSuccess
        }

        // Case 1: OFF -> 0 calls
        composeTestRule.onNodeWithTag("clipboard_item_${item.id}").performClick()
        composeTestRule.waitUntil(5000) {
            ShadowLooper.idleMainLooper()
            ShadowToast.getTextOfLatestToast() != null
        }
        ClipboardVaultManager.awaitPendingJobsForTesting()
        assertEquals("NO_RETURN_TEXT", systemClipboard.primaryClip?.getItemAt(0)?.text?.toString())
        assertEquals(0, returnCallbackCount)

        // Case 2: ONLY_CCB -> 0 calls
        ShadowToast.reset()
        systemClipboard.setPrimaryClip(ClipData.newPlainText("", ""))
        modeState = ClipboardReturnMode.ONLY_CCB
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("clipboard_item_${item.id}").performClick()
        composeTestRule.waitUntil(5000) {
            ShadowLooper.idleMainLooper()
            ShadowToast.getTextOfLatestToast() != null
        }
        ClipboardVaultManager.awaitPendingJobsForTesting()
        assertEquals("NO_RETURN_TEXT", systemClipboard.primaryClip?.getItemAt(0)?.text?.toString())
        assertEquals(0, returnCallbackCount)
    }

    @Test
    fun readSystemClipboardOnOpen_whenPrefsCleared_defaultsOnInManagerAndViewModel_andExplicitOffPersists() {
        prefs().edit().clear().commit()

        assertTrue(ClipboardVaultManager.isReadSystemClipboardOnOpenEnabled(application))
        val freshVm = CartinoViewModel(application)
        assertTrue(freshVm.clipboardReadSystemOnOpen.value)

        freshVm.setClipboardReadSystemOnOpen(false)
        assertFalse(ClipboardVaultManager.isReadSystemClipboardOnOpenEnabled(application))

        val reloadedVm = CartinoViewModel(application)
        assertFalse(reloadedVm.clipboardReadSystemOnOpen.value)
    }
}
