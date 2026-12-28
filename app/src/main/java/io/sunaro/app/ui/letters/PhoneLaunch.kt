// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import android.app.Activity
import android.content.Intent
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import io.sunaro.app.core.letters.LetterBox
import io.sunaro.app.core.letters.PendingMeeting
import io.sunaro.app.core.letters.calendarTitle
import io.sunaro.app.core.mail.*
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class LaunchOutcome(val started: Boolean, val message: String)

/** Only foreground UI sees a place. The background handoff envelope keeps the generic result. */
internal fun PhoneAction.open(launch: (Intent) -> Unit): LaunchOutcome = try {
    launch(intent())
    LaunchOutcome(true, if (this is PhoneAction.Map) "$result：$place" else result + "。")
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
    LaunchedEffect(plan, state, chat.busy) {
        if (state != Lifecycle.State.RESUMED || plan == null || !chat.claimLaunch(plan)) return@LaunchedEffect
        when (plan) {
            is NimPlan.External -> {
                val action = plan.action
                chat.armExternalHandoff(action)
                val launched = action.open(context::startActivity)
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

internal class CalendarHandoff(launching: MutableState<String?>, val open: (Intent) -> Unit) {
    var inFlight by launching
}

/** Keep the launcher outside the lazy list. The result only signals a return, never a save. */
@Composable
internal fun rememberCalendarHandoff(): CalendarHandoff {
    val launching = remember { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        launching.value = null
    }
    return remember(launcher) { CalendarHandoff(launching) { launcher.launch(it) } }
}

@Composable
internal fun MeetingLink(chat: ConnectorChat, action: PhoneAction.Draft, service: LetterBox,
    calendar: CalendarHandoff) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var checking by remember(action) { mutableStateOf(false) }
    val box by service.state.collectAsStateWithLifecycle()
    val blocked = chat.meetingLead != null && box.meeting != null && !checking
    OutlinedButton(onClick = {
        if (chat.meeting === action && !chat.busy && !checking && calendar.inFlight == null && !blocked) {
            checking = true
            scope.launch {
                var ticket: PendingMeeting? = null
                var opened = false
                try {
                    if (service.state.value.paused) {
                        chat.message = "Nim 已暂停，未打开日历。"
                        return@launch
                    }
                    if (!chat.verifyMeeting(action)) return@launch
                    val lead = chat.meetingLead
                    if (lead != null) {
                        val pending = PendingMeeting(calendarTitle(action.step.text),
                            requireNotNull(action.step.start), lead, chat.clock())
                        ticket = pending
                        calendar.inFlight = pending.id
                        if (!service.tasks.holdMeeting(pending)) {
                            if (chat.meeting === action) chat.message = "未打开日历。请先检查待确认的日程、已有提醒或任务数量。"
                            return@launch
                        }
                        if (!chat.verifyMeeting(action) || service.state.value.meeting != pending) return@launch
                    }
                    if (lifecycle.currentState != Lifecycle.State.RESUMED || service.state.value.paused) return@launch
                    if (lead == null) chat.armExternalHandoff(action)
                    val launched = if (lead == null) action.open(context::startActivity) else action.open(calendar.open)
                    opened = launched.started
                    if (opened) chat.consumeMeeting(action) else chat.disarmHandoff()
                    chat.message = if (opened && lead != null) "已打开日历草稿。" else launched.message
                } finally {
                    if (!opened) ticket?.let {
                        withContext(NonCancellable) { service.tasks.dropMeeting(it) }
                        if (calendar.inFlight == it.id) calendar.inFlight = null
                    }
                    checking = false
                }
            }
        }
    }, modifier = Modifier.padding(start = 44.dp).heightIn(min = 48.dp),
        enabled = chat.meeting === action && !chat.busy && !checking && !blocked && calendar.inFlight == null) {
        Text("在日历中核对")
    }
    Text(if (blocked) "请先确认或取消上一场会议的提醒。"
        else if (chat.meetingLead == null) "仅交接草稿，需在日历中保存"
        else "本机会加密暂存会议标题和时间，最长 15 分钟。如已授权，返回时会核对日历。",
        Modifier.padding(start = 44.dp, end = 8.dp),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
