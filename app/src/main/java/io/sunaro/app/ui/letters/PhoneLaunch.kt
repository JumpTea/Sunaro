// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import android.app.Activity
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.sunaro.app.core.mail.*
import kotlinx.coroutines.launch

private data class LaunchOutcome(val started: Boolean, val message: String)

private fun PhoneAction.open(context: Context): LaunchOutcome = try {
    context.startActivity(intent())
    LaunchOutcome(true, result + "。")
} catch (_: RuntimeException) {
    LaunchOutcome(false, "没有可用的" + label + "应用，未完成操作。")
}

/** Claim a request once, outside the scrolling list. Recomposition and history must never re-launch it. */
@Composable
internal fun PhoneLaunch(chat: ConnectorChat, manage: () -> Unit) {
    val context = LocalContext.current
    val state by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    var choosing by remember { mutableStateOf(false) }
    val document = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (choosing) {
            choosing = false
            chat.pickedDocument(context.applicationContext, result.data?.data?.takeIf { result.resultCode == Activity.RESULT_OK })
        }
    }
    val plan = chat.appLaunch
    LaunchedEffect(plan, state) {
        if (state != Lifecycle.State.RESUMED || plan == null || !chat.claimLaunch(plan)) return@LaunchedEffect
        when (plan) {
            is NimPlan.External -> {
                val action = plan.action
                chat.armExternalHandoff(action)
                val launched = action.open(context)
                if (!launched.started) chat.disarmHandoff()
                chat.message = launched.message
            }
            NimPlan.Document -> try {
                choosing = true
                chat.armDocumentHandoff()
                document.launch(materialIntent(false))
            } catch (_: RuntimeException) {
                choosing = false
                chat.disarmHandoff()
                chat.message = "文件选择器不可用。"
            }
            NimPlan.ConnectMail -> {
                chat.armAccountHandoff()
                chat.message = "可以在这里连接或管理邮箱。"
                manage()
            }
            else -> Unit
        }
    }
}

@Composable
internal fun MeetingLink(chat: ConnectorChat, action: PhoneAction.Draft) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember(action) { mutableStateOf(false) }
    OutlinedButton(onClick = {
        if (chat.meeting === action && !chat.busy && !checking) {
            checking = true
            scope.launch {
                try {
                    if (chat.verifyMeeting(action)) {
                        chat.armExternalHandoff(action)
                        val launched = action.open(context)
                        if (launched.started) {
                            chat.consumeMeeting(action)
                        } else {
                            chat.disarmHandoff()
                        }
                        chat.message = launched.message
                    }
                } finally {
                    checking = false
                }
            }
        }
    }, modifier = Modifier.padding(start = 44.dp).heightIn(min = 48.dp),
        enabled = chat.meeting === action && !chat.busy && !checking) {
        Text("在日历中核对")
    }
    Text("仅交接草稿，需在日历中保存", Modifier.padding(start = 44.dp, end = 8.dp),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
