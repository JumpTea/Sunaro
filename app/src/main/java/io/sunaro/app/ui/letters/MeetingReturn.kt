// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.sunaro.app.core.connectors.workflow.WorkflowSnapshot
import io.sunaro.app.core.letters.CalendarMatch
import io.sunaro.app.core.letters.MeetingWorkflow
import io.sunaro.app.core.letters.PendingMeeting
import io.sunaro.app.core.letters.TaskBoard
import io.sunaro.app.ui.theme.SunaroSpace
import kotlinx.coroutines.launch

@Composable
internal fun ReviewOnReturn(ticket: PendingMeeting, workflow: MeetingWorkflow) {
    val state by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    LaunchedEffect(ticket, state) {
        if (state == Lifecycle.State.RESUMED) {
            // A calendar app can take the foreground just after startActivity returns.
            withFrameNanos { }
            workflow.review(ticket)
        }
    }
}

@Composable
internal fun MeetingReturn(ticket: PendingMeeting, workflow: MeetingWorkflow, shown: WorkflowSnapshot?,
    board: TaskBoard, shape: Int, notify: Boolean) {
    val scope = rememberCoroutineScope()
    val notifyUser = nimNotificationsActive(notify)
    val waiting = shown?.pendingApproval != null
    var message by remember(ticket, shown?.revision) { mutableStateOf("") }
    val status = when {
        shown?.isTerminal == true -> "本次核对已结束，未添加新提醒。请检查已有提醒，或重新打开原信。"
        !waiting -> if (shown?.activeStepIds?.contains("remind") == true) "正在添加本机提醒…" else "正在核对日历…"
        else -> when (shown?.step("check")?.output) {
            CalendarMatch.ONE.name -> "日历里有一条相同标题和时间的安排。"
            CalendarMatch.MANY.name -> "找到了多条相同安排，请核对后再确认。"
            CalendarMatch.NONE.name -> "没找到完全匹配的日程，请核对是否按原时间保存。"
            else -> "无法核实保存结果，请你核对日程。"
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
        NimBubble(buildString {
            appendLine(ticket.title)
            appendLine("${ticket.time(ticket.start)} 开始 · 提前 ${ticket.lead} 分钟")
            append(status)
            if (waiting) {
                append("\n确认后，${ticket.time(ticket.due)} 提醒你。")
                if (!notifyUser) append("\n通知未开启，提醒仅在 Nim 中显示。")
            }
            if (message.isNotEmpty()) append("\n$message")
        }, false, shape)
        Row(Modifier.fillMaxWidth().padding(start = 44.dp),
            horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            if (waiting) {
                Button(onClick = {
                    if (!workflow.confirm(ticket, shown)) message = "这次确认已失效，请检查已有提醒。"
                }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                    Text("已按原时间保存，添加提醒")
                }
            }
            if (waiting || shown?.isTerminal == true) TextButton(onClick = {
                scope.launch {
                    if (!board.dropMeeting(ticket)) message = "状态已变化，请重新核对。"
                }
            }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(if (waiting) "不提醒" else "关闭")
            }
        }
    }
}
