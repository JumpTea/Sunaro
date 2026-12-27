// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.sunaro.app.core.connectors.proactive.ProactiveFollowupEngine
import io.sunaro.app.core.hub.CalendarRead
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.mail.PhoneAction
import io.sunaro.app.ui.theme.SunaroSpace
import java.time.ZoneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** No notification or extra worker. Surface one still-open errand when the conversation is idle. */
@Composable
internal fun automaticFollowup(service: LetterBox, box: Mailbox, config: LetterAccess, idle: Boolean,
    open: () -> Unit): InlineTurn? {
    var hidden by remember { mutableStateOf(false) }
    if (!idle || hidden || config.initiativeLevel != 2 || box.paused || box.meeting != null ||
        box.tasks.none { it.awaitsUser && !it.followupDismissed }) return null
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    if (lifecycle != Lifecycle.State.RESUMED) return null
    val now by produceState(System.currentTimeMillis(), box.tasks) {
        while (true) {
            value = System.currentTimeMillis()
            delay(LetterPolicy.MINUTE)
        }
    }
    val hint = NimFollowups.automatic(box, config.initiativeLevel, now) ?: return null
    val scope = rememberCoroutineScope()
    val notify = nimNotificationsActive(config.notify)
    val at = remember(hint.task) { now }
    return InlineTurn("followup-" + hint.task.id, at) {
        val title = LetterPolicy.excerpt(hint.title)
        val detail = if (hint.task.kind == TaskKind.CHECKLIST) "清单上还剩$title。" else "「$title」还没标记完成。"
        NimBubble(if (notify) detail else "$detail\n通知未开启，提醒仅在 Nim 中显示。", false, config.shape)
        FlowRow(Modifier.padding(start = 44.dp), horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
            if (hint.task.kind == TaskKind.REMINDER && !hint.task.handled) {
                TextButton(onClick = {
                    scope.launch {
                        if (service.tasks.act(hint.task, ErrandAction.Done)) hidden = true
                    }
                }) { Text("已完成") }
            }
            TextButton(onClick = {
                scope.launch {
                    if (service.tasks.act(hint.task, if (hint.task.kind == TaskKind.CHECKLIST)
                            ErrandAction.CheckLater else ErrandAction.Later)) hidden = true
                }
            }) { Text("10 分钟后提醒") }
            TextButton(onClick = open) { Text("查看待办") }
            TextButton(onClick = {
                scope.launch {
                    if (service.tasks.dismissFollowup(hint.task)) hidden = true
                }
            }) { Text("不再提示") }
        }
    }
}

@Composable
internal fun FollowupAnswer(turn: ConnectorChat.Turn, chat: ConnectorChat, engine: ProactiveFollowupEngine,
    service: LetterBox, box: Mailbox, config: LetterAccess, open: () -> Unit) {
    if (box.paused) {
        NimBubble("Nim 已暂停，恢复后再跟进。", false, config.shape)
        return
    }
    val calendar = "空档" in turn.ask.filterNot { it.isWhitespace() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by lifecycle.currentStateAsState()
    val zone = ZoneId.systemDefault()
    var refresh by remember(turn) { mutableIntStateOf(0) }
    var items by remember(turn, box.tasks, zone, refresh) { mutableStateOf<List<FollowupItem>?>(null) }
    var note by remember(turn, box.tasks) { mutableStateOf("") }
    LaunchedEffect(turn, box.tasks, state, zone, refresh) {
        if (state != Lifecycle.State.RESUMED) return@LaunchedEffect
        val now = System.currentTimeMillis()
        val spec = if (calendar) SlotParser.parseOrDefault(turn.ask) else null
        val query = spec?.resolve(now, zone)
        if (calendar && (spec == null || query == null)) {
            if (service.state.value.paused || service.state.value.tasks != box.tasks) return@LaunchedEffect
            note = "未能确定日期或时长，请说明如“明天下午半小时”。"
            items = NimFollowups.requested(engine, box, now, zone, null, false)
            return@LaunchedEffect
        }
        val useCustom = spec?.explicitDateOrDuration == true && query != null
        val read = calendar && NimFollowups.canSuggestSlot(box, now, zone, if (useCustom) query else null)
        val slots = if (read) chat.followupCalendar(
            if (useCustom) query.start else now,
            if (useCustom) query.end else NimFollowups.dayEnd(now, zone)
        ) else null
        if (service.state.value.paused || service.state.value.tasks != box.tasks) return@LaunchedEffect
        val plan = NimFollowups.requested(engine, box, now, zone, slots, read, if (useCustom) query else null)
        note = when {
            !calendar -> ""
            !read -> if (useCustom) "${query.label}没有适合预留${query.durationLabel()}的待办，未读取日历。"
                else "今天没有适合预留一小时的待办，未读取日历。"
            slots == null -> "没有可核对的日历忙闲，暂时无法判断空档。"
            plan.none { it.slot != null } -> if (useCustom) "${query.label}暂时没有合适的${query.durationLabel()}安排建议。"
                else "今天暂时没有合适的一小时安排建议。"
            else -> ""
        }
        items = plan
    }
    val suggestions = items
    if (suggestions == null) {
        NimWaiting(config.shape)
        return
    }
    val first = suggestions.firstOrNull()
    val notify = nimNotificationsActive(config.notify)
    var status by remember(turn, first, refresh) { mutableStateOf("") }
    var retry by remember(turn, first, refresh) { mutableStateOf(false) }
    NimBubble(buildString {
        if (first == null) append("目前没有未处理的提醒、清单或七天内到期的提醒。")
        for (item in suggestions) {
            if (isNotEmpty()) append("\n")
            val task = item.task
            val label = when {
                task.kind == TaskKind.CHECKLIST -> "清单还剩"
                task.awaitsUser -> "待确认"
                else -> NimFollowups.time(task.due, zone)
            }
            append(label + " · " + LetterPolicy.sanitize(item.title, 90))
            item.slot?.takeUnless { retry }?.let {
                val end = NimFollowups.time(it.endAt, zone).substringAfterLast(' ')
                append("\n可以先留出 ${NimFollowups.time(it.startAt, zone)}–$end。")
            }
            if (task.checklistCheckAt > 0) append("\n已设好剩余项提醒，${NimFollowups.time(task.checklistCheckAt, zone)} 再看。")
        }
        if (note.isNotEmpty()) append("\n$note")
        if (status.isNotEmpty()) append("\n$status")
        if (first?.task?.awaitsUser == true && !notify) append("\n通知未开启，提醒仅在 Nim 中显示。")
    }, false, config.shape)
    if (first == null) return
    val scope = rememberCoroutineScope()
    var working by remember(turn, first) { mutableStateOf(false) }
    val context = LocalContext.current
    val task = first.task
    val step = first.calendar()
    val action = when {
        !task.awaitsUser -> null
        task.kind == TaskKind.REMINDER -> ErrandAction.Later
        task.checklistCheckAt == 0L -> ErrandAction.CheckLater
        else -> null
    }
    FlowRow(Modifier.fillMaxWidth().padding(start = 44.dp),
        horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
        if (retry) {
            OutlinedButton(onClick = { refresh++ }, enabled = !working) { Text("重新找空档") }
        } else if (step != null && status.isEmpty()) {
            OutlinedButton(onClick = {
                if (working) return@OutlinedButton
                working = true
                scope.launch {
                    try {
                        val slot = requireNotNull(first.slot)
                        val busy = chat.followupCalendar(slot.startAt, slot.endAt)
                        status = when {
                            !first.stillFree(service.state.value, System.currentTimeMillis(), busy) ||
                                lifecycle.currentState != Lifecycle.State.RESUMED || ZoneId.systemDefault() != zone -> {
                                retry = true
                                if (busy != null && CalendarRead.busy(busy, slot.startAt, slot.endAt))
                                    "这段时间已有安排，未打开日历。"
                                else "现在无法核实这个空档，未打开日历。"
                            }
                            else -> {
                                val draft = PhoneAction.Draft(step, "日历", step.text)
                                chat.armExternalHandoff(draft)
                                try {
                                    context.startActivity(draft.intent())
                                    draft.result
                                } catch (_: RuntimeException) {
                                    chat.disarmHandoff()
                                    "未能打开日历。"
                                }
                            }
                        }
                    } finally {
                        working = false
                    }
                }
            }, enabled = !working) { Text("核对日历草稿") }
        } else if (action != null) {
            if (task.awaitsUser && task.kind == TaskKind.REMINDER && !task.handled) {
                OutlinedButton(onClick = {
                    if (working) return@OutlinedButton
                    working = true
                    scope.launch {
                        try {
                            if (!service.tasks.act(task, ErrandAction.Done)) status = "这项待办已变化，请重新核对。"
                        } finally {
                            working = false
                        }
                    }
                }, enabled = !working) { Text("已完成") }
            }
            OutlinedButton(onClick = {
                if (working) return@OutlinedButton
                working = true
                scope.launch {
                    try {
                        if (!service.tasks.act(task, action)) status = "这项待办已变化，请重新核对。"
                    } finally {
                        working = false
                    }
                }
            }, enabled = !working) { Text(if (suggestions.size > 1) "首项 10 分钟后提醒" else "10 分钟后提醒") }
        }
        if (task.awaitsUser && !task.followupDismissed) {
            TextButton(onClick = {
                if (working) return@TextButton
                working = true
                scope.launch {
                    try {
                        if (!service.tasks.dismissFollowup(task)) status = "这项待办已变化，请重新核对。"
                    } finally {
                        working = false
                    }
                }
            }, enabled = !working) { Text("不再提示") }
        }
        TextButton(onClick = open) { Text("查看待办") }
    }
}
