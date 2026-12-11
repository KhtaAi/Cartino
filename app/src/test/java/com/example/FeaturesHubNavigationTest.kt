package com.example

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.data.local.CartinoDatabase
import com.example.ui.CartinoViewModel
import com.example.ui.MainScreen
import com.example.ui.theme.CartinoTheme
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class FeaturesHubNavigationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var application: Application
    private lateinit var viewModel: CartinoViewModel

    @Before
    fun setup(): Unit = runBlocking {
        application = ApplicationProvider.getApplicationContext()
        application.getSharedPreferences("cartino_prefs", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()

        val db = CartinoDatabase.getDatabase(application)
        db.identityDocumentDao().clearAll()
        db.identityDocumentDao().clearAllGroups()
        db.vaultDao().getAllFilesList().forEach {
            db.vaultDao().deleteFileById(it.id)
        }

        viewModel = CartinoViewModel(application)
        viewModel.toggleBiometricEnabled(false)
    }

    @Test
    fun featuresHub_showsTwoCards_opensDocuments_andReturnsToHub() {
        composeTestRule.setContent {
            CartinoTheme {
                MainScreen(viewModel = viewModel)
            }
        }
        composeTestRule.waitForIdle()

        // Verify new 5-tab bottom navigation structure
        composeTestRule.onNodeWithTag("nav_tab_cards").assertExists()
        composeTestRule.onNodeWithTag("nav_tab_tasks").assertExists()
        composeTestRule.onNodeWithTag("nav_tab_features").assertExists()
        composeTestRule.onNodeWithTag("nav_tab_passwords").assertExists()
        composeTestRule.onNodeWithTag("nav_tab_settings").assertExists()

        // Navigate to Features tab
        composeTestRule.onNodeWithTag("nav_tab_features").performClick()
        composeTestRule.waitForIdle()

        // Hub displays title and two feature cards (Documents & Vault)
        composeTestRule.onNodeWithTag("features_top_bar_title").assertTextEquals("امکانات")
        composeTestRule.onNodeWithTag("feature_card_documents").assertIsDisplayed()
        composeTestRule.onNodeWithTag("feature_card_vault").assertIsDisplayed()
        composeTestRule.onNodeWithText("0 مدرک").assertIsDisplayed()
        composeTestRule.onNodeWithText("0 فایل").assertIsDisplayed()

        // Click Documents card -> opens DocumentsScreen with updated top bar & back button
        composeTestRule.onNodeWithTag("feature_card_documents").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("features_top_bar_title").assertTextEquals("مدارک")
        composeTestRule.onNodeWithTag("features_back_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("documents_fab").assertExists()

        // Click back button -> returns to Features hub
        composeTestRule.onNodeWithTag("features_back_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("features_top_bar_title").assertTextEquals("امکانات")
        composeTestRule.onNodeWithTag("feature_card_documents").assertIsDisplayed()
        composeTestRule.onNodeWithTag("feature_card_vault").assertIsDisplayed()
        composeTestRule.onNodeWithTag("features_back_button").assertDoesNotExist()
    }

    @Test
    fun featuresHub_opensVault_showsTasksPlaceholder_andResetsSubscreenOnTabExit() {
        composeTestRule.setContent {
            CartinoTheme {
                MainScreen(viewModel = viewModel)
            }
        }
        composeTestRule.waitForIdle()

        // Open Features -> Vault
        composeTestRule.onNodeWithTag("nav_tab_features").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("feature_card_vault").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("features_top_bar_title").assertTextEquals("صندوق")
        composeTestRule.onNodeWithTag("vault_fab").assertExists()

        // Switch to Tasks tab -> verify full TasksScreen is wired
        composeTestRule.onNodeWithTag("nav_tab_tasks").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("tasks_top_bar_title").assertTextEquals("وظایف")
        composeTestRule.onNodeWithTag("tasks_list_switcher").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tasks_fab_add").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tasks_placeholder").assertDoesNotExist()

        // Return to Features tab -> must reset to Hub, not Vault
        composeTestRule.onNodeWithTag("nav_tab_features").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("features_top_bar_title").assertTextEquals("امکانات")
        composeTestRule.onNodeWithTag("feature_card_documents").assertIsDisplayed()
        composeTestRule.onNodeWithTag("feature_card_vault").assertIsDisplayed()
    }
}
