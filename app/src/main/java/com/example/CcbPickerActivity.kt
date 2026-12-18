package com.example

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.model.ClipboardItem
import com.example.ui.CartinoViewModel
import com.example.ui.components.deliverClipboardImageToSystemAndScheduleClear
import com.example.ui.screens.CcbPickerScreen
import com.example.ui.theme.CartinoTheme
import com.example.ui.theme.GoldPrimary
import com.example.util.ClipboardAutoClearManager
import com.example.util.SecurityManager

class CcbPickerActivity : FragmentActivity() {

    private val selectedTextState = mutableStateOf<String?>(null)
    private val isReadOnlyState = mutableStateOf(false)
    private var sessionCounter: Int = 0
    private val sessionTrigger = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        sessionCounter = savedInstanceState?.getInt(KEY_SESSION_COUNTER, 0) ?: 0
        sessionTrigger.intValue = sessionCounter

        if (!parseProcessTextIntent(intent)) {
            cancelAndFinish()
            return
        }

        // Default FLAG_SECURE is enabled before showing any content
        SecurityManager.setScreenProtection(this, true)

        setContent {
            val viewModel: CartinoViewModel = viewModel()
            val themeMode by viewModel.appThemeMode.collectAsState()
            val accentPalette by viewModel.appAccentPalette.collectAsState()
            val isBiometricEnabled by viewModel.isBiometricEnabled.collectAsState()
            val isFlagSecureEnabled by viewModel.isFlagSecureEnabled.collectAsState()
            val isReadOnly by isReadOnlyState
            val currentSessionKey by sessionTrigger

            var isUnlocked by rememberSaveable(currentSessionKey) {
                mutableStateOf(!isBiometricEnabled)
            }
            var authErrorMessage by rememberSaveable(currentSessionKey) {
                mutableStateOf<String?>(null)
            }

            LaunchedEffect(isFlagSecureEnabled) {
                SecurityManager.setScreenProtection(this@CcbPickerActivity, isFlagSecureEnabled)
            }

            fun requestBiometricAuth() {
                val onSuccess: () -> Unit = {
                    authErrorMessage = null
                    isUnlocked = true
                }
                val onError: (String) -> Unit = { err ->
                    authErrorMessage = err.takeIf { it.isNotBlank() }
                    if (err.isNotBlank()) {
                        Toast.makeText(this@CcbPickerActivity, err, Toast.LENGTH_SHORT).show()
                    }
                }
                val testOverride = biometricAuthenticateOverride
                if (testOverride != null) {
                    testOverride(this@CcbPickerActivity, onSuccess, onError)
                } else {
                    SecurityManager.authenticateBiometric(
                        activity = this@CcbPickerActivity,
                        title = "تأیید هویت کلیپ‌بورد",
                        subtitle = "برای دسترسی به کلیپ‌بورد کارتینو احراز هویت کنید",
                        onSuccess = onSuccess,
                        onError = onError
                    )
                }
            }

            LaunchedEffect(isBiometricEnabled, currentSessionKey) {
                if (isBiometricEnabled) {
                    if (SecurityManager.isBiometricAvailable(this@CcbPickerActivity)) {
                        if (!isUnlocked) {
                            requestBiometricAuth()
                        }
                    } else {
                        isUnlocked = true
                    }
                } else {
                    isUnlocked = true
                }
            }

            BackHandler(enabled = !isUnlocked) {
                cancelAndFinish()
            }

            CartinoTheme(
                themeMode = themeMode,
                accentPalette = accentPalette
            ) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("ccb_backdrop"),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = { cancelAndFinish() }
                                )
                                .testTag("ccb_scrim")
                        )

                        val dialogWidth = maxWidth * 0.9f
                        val maxDialogHeight = maxHeight * 0.75f

                        Card(
                            shape = RoundedCornerShape(28.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surface
                            ),
                            border = BorderStroke(
                                width = 1.dp,
                                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
                            ),
                            elevation = CardDefaults.cardElevation(defaultElevation = 12.dp),
                            modifier = Modifier
                                .width(dialogWidth)
                                .heightIn(max = maxDialogHeight)
                                .pointerInput(Unit) {
                                    awaitPointerEventScope {
                                        while (true) {
                                            awaitPointerEvent()
                                        }
                                    }
                                }
                                .testTag("ccb_dialog_card")
                        ) {
                            if (!isUnlocked) {
                                CcbBiometricLockContent(
                                    errorMessage = authErrorMessage,
                                    onRetryAuth = { requestBiometricAuth() },
                                    onCancel = { cancelAndFinish() }
                                )
                            } else {
                                val capturedSessionKey = currentSessionKey
                                key(currentSessionKey) {
                                    CcbPickerScreen(
                                        viewModel = viewModel,
                                        sessionKey = currentSessionKey,
                                        isReadOnly = isReadOnly,
                                        decryptItem = { itemId ->
                                            val override = decryptItemOverride
                                            if (override != null) {
                                                override(itemId)
                                            } else {
                                                viewModel.getDecryptedClipboardItemById(itemId)
                                            }
                                        },
                                        onSelectPlainText = { plainText ->
                                            if (sessionTrigger.intValue == capturedSessionKey) {
                                                deliverResultAndFinish(plainText)
                                            }
                                        },
                                        onCopyFallbackAndFinish = { plainText ->
                                            if (sessionTrigger.intValue == capturedSessionKey) {
                                                copyToClipboardFallbackAndFinish(plainText)
                                            }
                                        },
                                        onCopyImageAndFinish = { imageUri ->
                                            if (sessionTrigger.intValue == capturedSessionKey) {
                                                copyImageToClipboardAndFinish(imageUri)
                                            }
                                        },
                                        onImageItemUnsupported = {
                                            if (sessionTrigger.intValue == capturedSessionKey) {
                                                cancelAndFinish()
                                            }
                                        },
                                        onCancel = { cancelAndFinish() }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_SESSION_COUNTER, sessionCounter)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!parseProcessTextIntent(intent)) {
            cancelAndFinish()
            return
        }
        sessionCounter += 1
        sessionTrigger.intValue = sessionCounter
    }

    private fun parseProcessTextIntent(targetIntent: Intent?): Boolean {
        if (targetIntent?.action != Intent.ACTION_PROCESS_TEXT) {
            return false
        }
        selectedTextState.value = targetIntent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
        isReadOnlyState.value = targetIntent.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false)
        return true
    }

    private fun deliverResultAndFinish(plainText: String) {
        val resultIntent = Intent().apply {
            putExtra(Intent.EXTRA_PROCESS_TEXT, plainText)
        }
        setResult(Activity.RESULT_OK, resultIntent)
        finish()
    }

    private fun copyToClipboardFallbackAndFinish(plainText: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Cartino", plainText))
        ClipboardAutoClearManager.onCopied(this, plainText)
        Toast.makeText(
            this,
            "در کلیپ‌بورد کپی شد؛ به‌صورت دستی جای‌گذاری کنید",
            Toast.LENGTH_SHORT
        ).show()
        cancelAndFinish()
    }

    private fun copyImageToClipboardAndFinish(imageUri: Uri) {
        deliverClipboardImageToSystemAndScheduleClear(this, imageUri)
        Toast.makeText(
            this,
            "تصویر در کلیپ‌بورد قرار گرفت؛ در فیلد مقصد Paste کنید",
            Toast.LENGTH_SHORT
        ).show()
        cancelAndFinish()
    }

    private fun cancelAndFinish() {
        setResult(Activity.RESULT_CANCELED)
        finish()
    }

    internal companion object {
        private const val KEY_SESSION_COUNTER = "ccb_session_counter"

        @Volatile
        internal var biometricAuthenticateOverride: ((
            activity: FragmentActivity,
            onSuccess: () -> Unit,
            onError: (String) -> Unit
        ) -> Unit)? = null

        @Volatile
        internal var decryptItemOverride: (suspend (itemId: String) -> ClipboardItem?)? = null
    }
}

@Composable
private fun CcbBiometricLockContent(
    errorMessage: String?,
    onRetryAuth: () -> Unit,
    onCancel: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("ccb_lock_container")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "کلیپ‌بورد کارتینو",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag("ccb_header_title")
            )
            IconButton(
                onClick = onCancel,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("ccb_close_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "بستن",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.16f))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(GoldPrimary.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = "قفل بیومتریک",
                    tint = GoldPrimary,
                    modifier = Modifier.size(32.dp)
                )
            }

            Text(
                text = "کلیپ‌بورد کارتینو قفل است",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )

            Text(
                text = "برای مشاهده و انتخاب آیتم‌ها احراز هویت کنید",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            Button(
                onClick = onRetryAuth,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("ccb_retry_auth_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Security,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("احراز هویت مجدد")
            }
        }
    }
}
