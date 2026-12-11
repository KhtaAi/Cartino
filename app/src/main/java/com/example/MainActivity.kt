package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.CartinoViewModel
import com.example.ui.MainScreen
import com.example.ui.theme.CartinoTheme
import com.example.util.TaskNotificationManager

class MainActivity : FragmentActivity() {

    private val openTasksTabTrigger = mutableStateOf(false)
    private val pendingSnoozeTaskIdTrigger = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState != null) {
            openTasksTabTrigger.value = savedInstanceState.getBoolean(STATE_OPEN_TASKS_TAB, false)
            pendingSnoozeTaskIdTrigger.value = savedInstanceState.getString(STATE_PENDING_SNOOZE_TASK_ID)
        }
        consumeTaskNotificationIntent(intent)
        setContent {
            val viewModel: CartinoViewModel = viewModel()
            val themeMode by viewModel.appThemeMode.collectAsState()
            val accentPalette by viewModel.appAccentPalette.collectAsState()
            val shouldOpenTasksTab by openTasksTabTrigger
            val pendingSnoozeTaskId by pendingSnoozeTaskIdTrigger

            CartinoTheme(
                themeMode = themeMode,
                accentPalette = accentPalette
            ) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    MainScreen(
                        viewModel = viewModel,
                        openTasksTabRequest = shouldOpenTasksTab,
                        onTasksTabRequestHandled = { openTasksTabTrigger.value = false },
                        pendingSnoozeTaskIdRequest = pendingSnoozeTaskId,
                        onSnoozeTaskIdRequestHandled = { pendingSnoozeTaskIdTrigger.value = null }
                    )
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_OPEN_TASKS_TAB, openTasksTabTrigger.value)
        outState.putString(STATE_PENDING_SNOOZE_TASK_ID, pendingSnoozeTaskIdTrigger.value)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeTaskNotificationIntent(intent)
    }

    private fun consumeTaskNotificationIntent(targetIntent: Intent?) {
        if (targetIntent == null) return
        val fromTaskNotif = targetIntent.getBooleanExtra(
            TaskNotificationManager.EXTRA_FROM_TASK_NOTIFICATION,
            false
        )
        val snoozeTaskId = targetIntent.getStringExtra(
            TaskNotificationManager.EXTRA_SNOOZE_TASK_ID
        )?.takeIf { it.isNotBlank() }

        if (fromTaskNotif || snoozeTaskId != null) {
            openTasksTabTrigger.value = true
            if (snoozeTaskId != null) {
                pendingSnoozeTaskIdTrigger.value = snoozeTaskId
            }
            targetIntent.removeExtra(TaskNotificationManager.EXTRA_FROM_TASK_NOTIFICATION)
            targetIntent.removeExtra(TaskNotificationManager.EXTRA_TASK_ID)
            targetIntent.removeExtra(TaskNotificationManager.EXTRA_SNOOZE_TASK_ID)
        }
    }

    private companion object {
        private const val STATE_OPEN_TASKS_TAB = "state_open_tasks_tab"
        private const val STATE_PENDING_SNOOZE_TASK_ID = "state_pending_snooze_task_id"
    }
}
