package com.example

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CartinoDatabase
import com.example.data.model.ClipboardItem
import com.example.ui.CartinoViewModel
import com.example.ui.MainScreen
import com.example.ui.theme.CartinoTheme
import com.example.util.ClipboardAutoClearManager
import com.example.util.ClipboardVaultManager
import com.example.util.SecurityManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBiometricManager
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ClipboardHookTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var application: Application
    private lateinit var systemClipboard: ClipboardManager

    @Before
    fun setup() = runBlocking {
        application = ApplicationProvider.getApplicationContext()
        application.getSharedPreferences(ClipboardVaultManager.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()

        val keyGen = KeyGenerator.getInstance("AES")
        keyGen.init(256)
        setSecurityManagerTestKey(keyGen.generateKey())

        val db = CartinoDatabase.getDatabase(application)
        db.clipboardDao().clearAllItems()
        db.clipboardDao().clearAllGroups()

        systemClipboard = application.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        systemClipboard.setPrimaryClip(ClipData.newPlainText("", ""))
    }

    @After
    fun tearDown() = runBlocking {
        ClipboardVaultManager.awaitPendingJobsForTesting()
        ShadowBiometricManager.reset()
        val db = CartinoDatabase.getDatabase(application)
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
    fun onCopied_whenInAppCaptureEnabled_recordsItemAsync_andPreservesAutoClear() = runBlocking {
        val secret = "6037991122334455"
        systemClipboard.setPrimaryClip(ClipData.newPlainText("card", secret))

        ClipboardAutoClearManager.onCopied(application, secret)
        ClipboardVaultManager.awaitPendingJobsForTesting()

        val recents = ClipboardVaultManager.observeRecentItems(application).first()
        assertEquals(1, recents.size)
        assertEquals(secret, recents.first().content)
        assertTrue(recents.first().isRecent)

        val rawDbItem = CartinoDatabase.getDatabase(application).clipboardDao().getItemById(recents.first().id)
        assertNotNull(rawDbItem)
        assertTrue(rawDbItem!!.content.startsWith("ENC:"))

        // Auto-clear must still clear system clipboard after configured delay (default 15s)
        ShadowLooper.idleMainLooper(15, TimeUnit.SECONDS)
        val afterClear = systemClipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
        assertEquals("", afterClear)
    }

    @Test
    fun onCopied_whenInAppCaptureDisabled_doesNotRecord_butStillAutoClears() = runBlocking {
        ClipboardVaultManager.setInAppCopyCaptureEnabled(application, false)
        val secret = "do-not-record-me"
        systemClipboard.setPrimaryClip(ClipData.newPlainText("secret", secret))

        ClipboardAutoClearManager.onCopied(application, secret)
        ClipboardVaultManager.awaitPendingJobsForTesting()

        assertEquals(0, CartinoDatabase.getDatabase(application).clipboardDao().countRecentItems())

        // Auto-clear must still function when in-app copy capture is disabled
        ShadowLooper.idleMainLooper(15, TimeUnit.SECONDS)
        val afterClear = systemClipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
        assertEquals("", afterClear)
    }

    @Test
    fun onCopied_withBlankText_doesNotRecord() = runBlocking {
        ClipboardAutoClearManager.onCopied(application, "   \n\t  ")
        ClipboardVaultManager.awaitPendingJobsForTesting()

        assertEquals(0, CartinoDatabase.getDatabase(application).clipboardDao().countRecentItems())
    }

    @Test
    fun onCopied_withLongContent_recordsWithoutLengthCap() = runBlocking {
        val mediumLong = "x".repeat(5000)
        ClipboardAutoClearManager.onCopied(application, mediumLong)
        ClipboardVaultManager.awaitPendingJobsForTesting()

        val veryLong = "y".repeat(50_000)
        Thread.sleep(5)
        ClipboardAutoClearManager.onCopied(application, veryLong)
        ClipboardVaultManager.awaitPendingJobsForTesting()

        val recents = ClipboardVaultManager.observeRecentItems(application).first()
        assertEquals(2, recents.size)
        assertEquals(veryLong, recents[0].content)
        assertEquals(mediumLong, recents[1].content)
    }

    @Test
    fun onCopied_dedupesSameContent_movesToTopWithoutDuplicateRow() = runBlocking {
        ClipboardAutoClearManager.onCopied(application, "اول")
        ClipboardVaultManager.awaitPendingJobsForTesting()
        val firstBefore = ClipboardVaultManager.observeRecentItems(application).first().single()

        Thread.sleep(5)
        ClipboardAutoClearManager.onCopied(application, "دوم")
        ClipboardVaultManager.awaitPendingJobsForTesting()

        Thread.sleep(5)
        ClipboardAutoClearManager.onCopied(application, "اول")
        ClipboardVaultManager.awaitPendingJobsForTesting()

        val recents = ClipboardVaultManager.observeRecentItems(application).first()
        assertEquals(2, recents.size)
        assertEquals(listOf("اول", "دوم"), recents.map { it.content })
        assertEquals(firstBefore.id, recents.first().id)
        assertTrue(recents.first().updatedAt > firstBefore.updatedAt)
    }

    @Test
    fun onAppResumedUnlocked_readOnOpenDisabled_doesNotRecordSystemClip_andSweepsExpired() = runBlocking {
        val dao = CartinoDatabase.getDatabase(application).clipboardDao()
        val now = 100L * ClipboardVaultManager.HOUR_MILLIS

        val expired = ClipboardVaultManager.recordCopy(
            dao = dao,
            content = "expired-recent",
            nowMillis = now - 25L * ClipboardVaultManager.HOUR_MILLIS
        )!!
        val fresh = ClipboardVaultManager.recordCopy(
            dao = dao,
            content = "fresh-recent",
            nowMillis = now - 2L * ClipboardVaultManager.HOUR_MILLIS
        )!!

        ClipboardVaultManager.setReadSystemClipboardOnOpenEnabled(application, false)
        systemClipboard.setPrimaryClip(ClipData.newPlainText("ext", "external-secret"))
        ClipboardVaultManager.onAppResumedUnlocked(application, nowMillis = now).join()

        val recents = ClipboardVaultManager.observeRecentItems(application).first()
        assertEquals(1, recents.size)
        assertEquals(fresh.id, recents.first().id)
        assertNull(dao.getItemById(expired.id))
    }

    @Test
    fun onAppResumedUnlocked_readOnOpenEnabled_recordsDifferentClip_skipsSameAsLatest_andSweepsExpired() = runBlocking {
        val dao = CartinoDatabase.getDatabase(application).clipboardDao()
        val now = 100L * ClipboardVaultManager.HOUR_MILLIS

        val expired = ClipboardVaultManager.recordCopy(
            dao = dao,
            content = "expired-before-open",
            nowMillis = now - 26L * ClipboardVaultManager.HOUR_MILLIS
        )!!

        ClipboardVaultManager.setReadSystemClipboardOnOpenEnabled(application, true)
        systemClipboard.setPrimaryClip(ClipData.newPlainText("ext", "copied-outside"))

        ClipboardVaultManager.onAppResumedUnlocked(application, nowMillis = now).join()

        val afterFirstOpen = ClipboardVaultManager.observeRecentItems(application).first()
        assertNull(dao.getItemById(expired.id))
        assertEquals(1, afterFirstOpen.size)
        assertEquals("copied-outside", afterFirstOpen.first().content)
        val firstUpdatedAt = afterFirstOpen.first().updatedAt

        // Second resume with same system clipboard text must NOT update updatedAt or duplicate
        ClipboardVaultManager.onAppResumedUnlocked(application, nowMillis = now + 5_000L).join()
        val afterSecondOpen = ClipboardVaultManager.observeRecentItems(application).first()
        assertEquals(1, afterSecondOpen.size)
        assertEquals(firstUpdatedAt, afterSecondOpen.first().updatedAt)

        // Long system clipboard (> 4000 chars) must also be recorded without truncation
        val longClip = "z".repeat(4001)
        systemClipboard.setPrimaryClip(ClipData.newPlainText("long", longClip))
        ClipboardVaultManager.onAppResumedUnlocked(application, nowMillis = now + 10_000L).join()
        assertEquals(2, dao.countRecentItems())
        val afterThirdOpen = ClipboardVaultManager.observeRecentItems(application).first()
        assertEquals(2, afterThirdOpen.size)
        assertEquals(longClip, afterThirdOpen.first().content)
    }

    @Test
    fun mainScreen_resumeHook_runsOnlyWhenUnlocked_andObserverDetachesOnDispose() = runBlocking {
        val dao = CartinoDatabase.getDatabase(application).clipboardDao()
        val fakeOwner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        fakeOwner.registry.currentState = Lifecycle.State.STARTED

        // Seed an expired item (updatedAt = 1L) so sweep on ON_RESUME removes it
        dao.insertItem(
            ClipboardItem(
                id = "expired-item",
                content = SecurityManager.encryptField("old-text"),
                isRecent = true,
                contentHash = ClipboardItem.computeContentHash("old-text"),
                createdAt = 1L,
                updatedAt = 1L
            )
        )

        ClipboardVaultManager.setReadSystemClipboardOnOpenEnabled(application, true)
        systemClipboard.setPrimaryClip(ClipData.newPlainText("ext", "from-outside-resume"))

        val viewModel = CartinoViewModel(application)
        viewModel.toggleBiometricEnabled(false)
        var showMain by mutableStateOf(true)

        composeTestRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides fakeOwner) {
                CartinoTheme {
                    if (showMain) {
                        MainScreen(viewModel = viewModel)
                    }
                }
            }
        }
        composeTestRule.waitForIdle()

        // While only STARTED (not RESUMED), ON_RESUME has not fired yet
        assertNotNull(dao.getItemById("expired-item"))
        assertEquals(1, dao.countRecentItems())

        // Transition to RESUMED -> triggers ON_RESUME hook (reads clip + sweeps expired)
        composeTestRule.runOnUiThread {
            fakeOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeTestRule.waitForIdle()
        ClipboardVaultManager.awaitPendingJobsForTesting()

        assertNull(dao.getItemById("expired-item"))
        val recents = ClipboardVaultManager.observeRecentItems(application).first()
        assertEquals(listOf("from-outside-resume"), recents.map { it.content })

        // Dispose MainScreen -> observer must be removed so later ON_RESUME does nothing
        showMain = false
        composeTestRule.waitForIdle()

        systemClipboard.setPrimaryClip(ClipData.newPlainText("ext2", "after-dispose-should-ignore"))
        composeTestRule.runOnUiThread {
            fakeOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            fakeOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeTestRule.waitForIdle()
        ClipboardVaultManager.awaitPendingJobsForTesting()

        val afterDispose = ClipboardVaultManager.observeRecentItems(application).first()
        assertEquals(listOf("from-outside-resume"), afterDispose.map { it.content })
    }

    @Test
    fun mainScreen_whenLocked_neverReadsSystemClipboardOnResume() = runBlocking {
        // Make biometric appear available so MainScreen stays locked on launch
        val biometricMgr = application.getSystemService(android.hardware.biometrics.BiometricManager::class.java)
        val shadowBio = Shadow.extract<ShadowBiometricManager>(biometricMgr)
        shadowBio.setCanAuthenticate(true)

        val hostActivity = Robolectric.buildActivity(FragmentActivity::class.java).create().start().get()
        val viewModel = CartinoViewModel(application)
        viewModel.toggleBiometricEnabled(true)

        ClipboardVaultManager.setReadSystemClipboardOnOpenEnabled(application, true)
        systemClipboard.setPrimaryClip(ClipData.newPlainText("locked", "locked-secret-clip"))

        val fakeOwner = object : LifecycleOwner {
            val registry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = registry
        }
        fakeOwner.registry.currentState = Lifecycle.State.STARTED

        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalContext provides hostActivity,
                LocalLifecycleOwner provides fakeOwner
            ) {
                CartinoTheme {
                    MainScreen(viewModel = viewModel)
                }
            }
        }
        composeTestRule.waitForIdle()

        // Confirm lock screen is displayed
        composeTestRule.onNodeWithText("مخزن امن کارتینو قفل است").assertIsDisplayed()

        // Fire ON_RESUME while locked -> must NOT read system clipboard
        composeTestRule.runOnUiThread {
            fakeOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeTestRule.waitForIdle()
        ClipboardVaultManager.awaitPendingJobsForTesting()

        assertEquals(0, CartinoDatabase.getDatabase(application).clipboardDao().countRecentItems())
    }

    @Test
    fun onCopied_withVeryLongContent100k_recordsAndDedupesWithoutDuplicateRow() = runBlocking {
        val veryLong = "L".repeat(100_000)

        ClipboardAutoClearManager.onCopied(application, veryLong)
        ClipboardVaultManager.awaitPendingJobsForTesting()

        val firstList = ClipboardVaultManager.observeRecentItems(application).first()
        assertEquals(1, firstList.size)
        val firstItem = firstList.single()
        assertEquals(veryLong, firstItem.content)

        Thread.sleep(5)
        ClipboardAutoClearManager.onCopied(application, veryLong)
        ClipboardVaultManager.awaitPendingJobsForTesting()

        val secondList = ClipboardVaultManager.observeRecentItems(application).first()
        assertEquals(1, secondList.size)
        val updatedItem = secondList.single()
        assertEquals(firstItem.id, updatedItem.id)
        assertEquals(veryLong, updatedItem.content)
        assertTrue(updatedItem.updatedAt > firstItem.updatedAt)
    }

    @Test
    fun onAppResumedUnlocked_whenDefaultEnabled_recordsLongSystemClip50k() = runBlocking {
        assertTrue(ClipboardVaultManager.isReadSystemClipboardOnOpenEnabled(application))
        val longSystemClip = "S".repeat(50_000)
        systemClipboard.setPrimaryClip(ClipData.newPlainText("long-ext", longSystemClip))

        ClipboardVaultManager.onAppResumedUnlocked(application, nowMillis = 123_456_789L).join()

        val recents = ClipboardVaultManager.observeRecentItems(application).first()
        assertEquals(1, recents.size)
        assertEquals(longSystemClip, recents.single().content)
    }
}
