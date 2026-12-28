// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import android.content.ContentUris
import android.content.Intent
import android.provider.CalendarContract
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.sunaro.app.core.letters.AgentTaskState
import io.sunaro.app.core.letters.AppStep
import io.sunaro.app.core.letters.BriefAction
import io.sunaro.app.core.letters.BriefKind
import io.sunaro.app.core.letters.BriefSlots
import io.sunaro.app.core.letters.BriefState
import io.sunaro.app.core.letters.LetterBox
import io.sunaro.app.core.letters.LocalBriefings
import io.sunaro.app.core.letters.MorningItem
import io.sunaro.app.core.letters.NimTool
import io.sunaro.app.core.letters.VerifiedMorning
import io.sunaro.app.core.letters.slots
import io.sunaro.app.core.mail.CaptureDraft
import io.sunaro.app.core.mail.CaptureKind
import io.sunaro.app.core.mail.Delivery
import io.sunaro.app.core.mail.MailAccounts
import io.sunaro.app.core.mail.MailDraft
import io.sunaro.app.core.mail.MeetingChange
import io.sunaro.app.core.mail.MeetingChangeKind
import io.sunaro.app.core.mail.MeetingChangeParser
import io.sunaro.app.core.mail.MeetingMatch
import io.sunaro.app.core.mail.replyOrigin
import io.sunaro.app.core.mail.submitReply
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.SunaroSpace
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val morningClockFmt = DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA)

internal fun morningClock(time: Long?): String = time?.takeIf { it > 0 }?.let {
    Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(morningClockFmt)
} ?: ""

@Composable
internal fun MorningDetails(
    item: MorningItem,
    slots: BriefSlots?,
    now: Long = System.currentTimeMillis(),
    hasCalendarGrant: Boolean = false
) {
    val heading = when (item.kind) {
        BriefAction.TODO -> "待办 · ${item.label}"
        BriefAction.MOVE -> "会议改期 · ${item.label}"
        BriefAction.CANCEL -> "会议取消 · ${item.label}"
        BriefAction.EVENT -> "日程 · ${item.label}"
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(heading, style = MaterialTheme.typography.titleSmall)
        item.old?.let {
            Text(
                "原时间：${morningTime(it)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        item.start?.let { start ->
            val endText = item.end?.takeIf { it > start }?.let { "–${morningClock(it)}" }.orEmpty()
            Text(
                "${if (item.kind == BriefAction.MOVE) "新时间" else "时间"}：${morningTime(start)}$endText",
                style = MaterialTheme.typography.bodyMedium
            )
        }
        if (item.received > 0L) {
            Text(
                "收信时间：${morningTime(item.received)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (item.start != null && item.kind != BriefAction.CANCEL) {
            when {
                slots != null && slots.conflicts.isEmpty() -> Text(
                    "已核对已授权日历：该时段暂无已知冲突",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
                slots != null -> {
                    val titles = slots.conflicts.joinToString("、") { it.label }
                    Text(
                        "冲突 ${slots.conflicts.size} 项：$titles",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    if (slots.alternatives.isNotEmpty()) {
                        val choices = slots.alternatives.joinToString(" / ") { morningTime(it) }
                        Text(
                            "当日备选空档：$choices",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            "当日工作时段暂无确认空闲的备选时间",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                item.start <= now -> Text(
                    "该会议时间已过，请直接核对原件。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                !hasCalendarGrant -> Text(
                    "未授权日历，无法核对冲突，请自行核对日程。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                else -> Text(
                    "日历核对不完整或已过期，暂不确认是否空闲。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MorningReview(
    briefs: LocalBriefings,
    service: LetterBox,
    accounts: MailAccounts,
    verified: VerifiedMorning,
    state: BriefState,
    tasks: List<AgentTaskState>,
    now: Long,
    close: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val original = verified.original
    val item = original.item
    val row = original.row
    val body = original.body
    val guard = verified.valid
    val zone = remember { ZoneId.systemDefault() }
    val hasCalendar = state.grants.values.any { it.source.kind == BriefKind.CALENDAR }
    val currentSlots = state.slots(item, now, zone)
    val isCalendarSource = state.grants[item.source]?.source?.kind == BriefKind.CALENDAR

    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var committed by remember { mutableStateOf(false) }

    LaunchedEffect(state, now) {
        if (!committed && !guard()) close("核对已失效或授权已变化，未执行操作。")
    }

    fun runAction(block: suspend () -> Unit) {
        if (busy || committed) return
        if (!guard()) {
            close("核对已失效或授权已变化，未执行操作。")
            return
        }
        busy = true
        status = ""
        scope.launch {
            try {
                block()
            } finally {
                busy = false
            }
        }
    }

    SunaroSheet(
        title = "核对原件与方案",
        onDismiss = { if (!busy) close("") },
        stableHeight = true,
        dismissible = !busy,
        footer = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        runAction {
                            val ok = briefs.done(item)
                            if (ok) {
                                committed = true
                                close("已标为处理过。")
                            } else {
                                status = "事项已变化或授权失效，请返回晨报刷新。"
                            }
                        }
                    },
                    enabled = !busy && !committed
                ) { Text("已处理") }
                TextButton(onClick = { close("") }, enabled = !busy) { Text("返回晨报") }
            }
        }
    ) {
        MorningDetails(item, currentSlots, now = now, hasCalendarGrant = hasCalendar)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (status.isNotBlank()) {
            Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }

        if (row != null && body != null) {
            OriginalLetter(row, body, showTitle = true)
        } else if (isCalendarSource) {
            OutlinedButton(
                onClick = {
                    if (!guard()) {
                        close("核对已失效或授权已变化，未打开日历。")
                        return@OutlinedButton
                    }
                    val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, item.ref)
                    val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                        item.start?.let { putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, it) }
                        item.end?.let { putExtra(CalendarContract.EXTRA_EVENT_END_TIME, it) }
                    }
                    try {
                        context.startActivity(intent)
                        status = "已打开系统日历查看原日程，返回后可手动标为已处理。"
                    } catch (_: RuntimeException) {
                        status = "未能打开系统日历应用。"
                    }
                },
                enabled = !busy
            ) { Text("在系统日历中查看") }
        }

        // Action 1: Mail TODO extraction & two-step confirmation
        if (item.kind == BriefAction.TODO && row != null && body != null) {
            HorizontalDivider()
            var todoText by remember(item.key) { mutableStateOf(item.label) }
            var confirmTodo by remember(item.key) { mutableStateOf(false) }
            val draft = remember(todoText) { CaptureDraft(CaptureKind.CHECKLIST, "", todoText) }
            val problem = when {
                tasks.size >= 24 -> "待办已满，请先清理已完成的任务。"
                else -> draft.problem()
            }
            Text("整理为待办清单", style = MaterialTheme.typography.titleSmall)
            OutlinedTextField(
                value = todoText,
                onValueChange = { todoText = it; confirmTodo = false; status = "" },
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy && !committed,
                minLines = 2,
                maxLines = 5,
                label = { Text("待办内容（每行一件）") }
            )
            if (problem != null) {
                Text(problem, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            if (!confirmTodo) {
                Button(
                    onClick = { confirmTodo = true },
                    enabled = !busy && !committed && problem == null
                ) { Text("保存为待办清单") }
            } else {
                Surface(
                    Modifier.fillMaxWidth(),
                    shape = SunaroRadius.Md,
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Column(Modifier.padding(SunaroSpace.sm), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("确认将 ${draft.lines.size} 项内容保存到本机待办清单？", style = MaterialTheme.typography.bodySmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    runAction {
                                        val fresh = briefs.verify(item)
                                        if (fresh == null) {
                                            if (!guard()) close("核对已失效或授权已变化，未保存清单。")
                                            else status = "暂时无法复核原件，当前编辑已保留，请稍后重试。"
                                            return@runAction
                                        }
                                        val saved = service.tasks.saveChecklistLines(draft.lines, guard)
                                        if (saved) {
                                            committed = true
                                            briefs.done(item)
                                            close("已保存到待办清单。")
                                        } else {
                                            if (!guard()) close("授权已变化，未保存清单。")
                                            else status = "未能保存清单，请检查待办数量或内容。"
                                        }
                                    }
                                },
                                enabled = !busy && !committed && problem == null
                            ) { Text("确认保存清单") }
                            TextButton(onClick = { confirmTodo = false }, enabled = !busy) { Text("继续修改") }
                        }
                    }
                }
            }
        }

        // Action 2: Meeting change reminder sync
        if (item.kind == BriefAction.MOVE || item.kind == BriefAction.CANCEL) {
            HorizontalDivider()
            val parsedChange = remember(item, row, body, zone) {
                if (row != null && body != null) {
                    val mailText = CaptureDraft.mailText(row, body) ?: return@remember null
                    MeetingChangeParser.parse(
                        row.header,
                        mailText,
                        item.received.takeIf { it > 0L } ?: item.at,
                        zone
                    )
                } else if (item.label != "日历事项") {
                    MeetingChange(
                        kind = if (item.kind == BriefAction.CANCEL) MeetingChangeKind.CANCEL else MeetingChangeKind.RESCHEDULE,
                        title = item.label,
                        oldStart = item.old,
                        newStart = item.start,
                        mailVersion = item.stamp
                    )
                } else null
            }
            val match = remember(parsedChange, tasks) {
                parsedChange?.let { MeetingChangeParser.match(it, tasks) } ?: MeetingMatch.None
            }
            var selectedTask by remember(item.key, match) {
                mutableStateOf((match as? MeetingMatch.Unique)?.task)
            }
            Text("同步本机会议提醒", style = MaterialTheme.typography.titleSmall)
            when {
                parsedChange == null -> Text(
                    "无法从原件确认唯一的会议变更信息，请手动核对。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                match is MeetingMatch.None -> Text(
                    "未找到匹配的已有本机提醒。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                match is MeetingMatch.Ambiguous && selectedTask == null -> {
                    Text(
                        "找到 ${match.candidates.size} 条同名提醒，请先选择要${if (item.kind == BriefAction.CANCEL) "取消" else "更新"}哪一条：",
                        style = MaterialTheme.typography.bodySmall
                    )
                    match.candidates.forEach { candidate ->
                        val at = candidate.scheduled.takeIf { it > 0L } ?: candidate.due
                        OutlinedButton(
                            onClick = { selectedTask = candidate },
                            enabled = !busy && !committed
                        ) { Text("${morningTime(at)} · ${candidate.goal}") }
                    }
                }
            }
            val picked = selectedTask
            if (picked != null && parsedChange != null) {
                val oldAt = picked.scheduled.takeIf { it > 0L } ?: picked.due
                Text("原提醒：${morningTime(oldAt)}", style = MaterialTheme.typography.bodySmall)
                if (item.kind == BriefAction.MOVE) {
                    val newStart = parsedChange.newStart ?: item.start
                    val leadMinutes = parsedChange.oldStart?.let { old ->
                        ((old - picked.scheduled) / 60_000L).toInt().takeIf { it in 1..1440 }
                    } ?: (match as? MeetingMatch.Unique)?.inferredLeadMinutes ?: 15
                    val newDue = newStart?.let { it - leadMinutes * 60_000L }
                    if (newDue == null || newDue <= now) {
                        Text(
                            "新会议的提前提醒时间已过，请手动调整提醒。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    } else {
                        Text(
                            "新提醒：${morningTime(newDue)}（提前 $leadMinutes 分钟）",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Button(
                            onClick = {
                                runAction {
                                    val fresh = briefs.verify(item)
                                    if (fresh == null) {
                                        if (!guard()) close("核对已失效或授权已变化，未更新提醒。")
                                        else status = "暂时无法复核原件，请稍后重试。"
                                        return@runAction
                                    }
                                    val ok = service.tasks.rescheduleMeetingReminder(picked, newDue, guard)
                                    if (ok) {
                                        committed = true
                                        briefs.done(item)
                                        close("已按新时间更新原提醒（未重复创建）。")
                                    } else {
                                        if (!guard()) close("授权已变化，未更新提醒。")
                                        else status = "原提醒状态已变化，未更新。请重新查看待办。"
                                    }
                                }
                            },
                            enabled = !busy && !committed
                        ) { Text("确认更新原提醒") }
                    }
                } else {
                    Button(
                        onClick = {
                            runAction {
                                val fresh = briefs.verify(item)
                                if (fresh == null) {
                                    if (!guard()) close("核对已失效或授权已变化，未取消提醒。")
                                    else status = "暂时无法复核原件，请稍后重试。"
                                    return@runAction
                                }
                                val ok = service.tasks.cancelMeetingReminder(picked, guard)
                                if (ok) {
                                    committed = true
                                    briefs.done(item)
                                    close("已取消原提醒，请同时在系统日历中确认原日程。")
                                } else {
                                    if (!guard()) close("授权已变化，未取消提醒。")
                                    else status = "原提醒状态已变化，未取消。请重新查看待办。"
                                }
                            }
                        },
                        enabled = !busy && !committed
                    ) { Text("确认取消原提醒") }
                }
            }
        }

        // Action 3: Calendar draft handoff for MOVE with fresh availability recheck
        if (item.kind == BriefAction.MOVE && item.start != null) {
            HorizontalDivider()
            val duration = item.end?.minus(item.start)?.let { (it / 60_000L).toInt() }?.takeIf { it in 15..240 } ?: 60
            val candidates = remember(item, currentSlots, hasCalendar, now) {
                buildList {
                    if ((!hasCalendar || currentSlots?.conflicts?.isEmpty() == true) && item.start > now) {
                        add(item.start)
                    }
                    currentSlots?.alternatives?.filter { it > now }?.forEach { if (it !in this) add(it) }
                }
            }
            var chosen by remember(item.key, candidates) {
                mutableLongStateOf(candidates.firstOrNull() ?: item.start)
            }
            Text("日历草稿", style = MaterialTheme.typography.titleSmall)
            if (candidates.isEmpty()) {
                Text(
                    "暂无可直接打开的新时间或备选空档，请先核对日历。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    candidates.forEach { slot ->
                        val label = morningTime(slot) + if (slot == item.start) "（新时间）" else "（备选）"
                        if (slot == chosen) {
                            Button(onClick = { chosen = slot }, enabled = !busy) { Text(label) }
                        } else {
                            OutlinedButton(onClick = { chosen = slot }, enabled = !busy) { Text(label) }
                        }
                    }
                }
                OutlinedButton(
                    onClick = {
                        runAction {
                            val fresh = briefs.verify(item)
                            if (fresh == null) {
                                if (!guard()) close("核对已失效或授权已变化，未打开日历。")
                                else status = "暂时无法复核原件，请稍后重试。"
                                return@runAction
                            }
                            val slotOk = briefs.checkSlot(item, chosen, verified.grants, guard)
                            if (!slotOk) {
                                status = "日历状态或空档已变化，未打开日历草稿。请刷新后重新选择。"
                                return@runAction
                            }
                            val step = AppStep(NimTool.CALENDAR, "", item.label, chosen, durationMinutes = duration)
                            if (!step.valid() || !guard()) {
                                status = "日程草稿已失效，未打开日历。"
                                return@runAction
                            }
                            try {
                                context.startActivity(step.intent())
                                status = "已打开系统日历草稿。请在日历中手动保存，返回后再标为已处理。"
                            } catch (_: RuntimeException) {
                                status = "未能打开系统日历应用。"
                            }
                        }
                    },
                    enabled = !busy && !committed && chosen > now
                ) { Text("核对并打开系统日历草稿") }
            }
        }

        // Action 4: Reply draft (only when valid outgoing replyOrigin exists)
        val origin = remember(row, body) { row?.replyOrigin(body) }
        if (row != null && body != null && origin != null) {
            HorizontalDivider()
            val subject = remember(row.header.subject) {
                val base = row.header.subject
                val prefixed = if (base.startsWith("Re:", ignoreCase = true)) base else "Re: $base"
                prefixed.take(MailDraft.SUBJECT_LIMIT).dropLastWhile(Char::isHighSurrogate)
            }
            var replyBody by remember(item.key) { mutableStateOf("") }
            var confirmSend by remember(item.key) { mutableStateOf(false) }
            val mailDraft = remember(origin.replyTo, subject, replyBody) {
                MailDraft(origin.replyTo, subject, replyBody.trim())
            }
            val validDraft = replyBody.isNotBlank() && mailDraft.validTo && mailDraft.validSubject && mailDraft.validBody
            Text("回复邮件", style = MaterialTheme.typography.titleSmall)
            Text(
                "发件人：${row.account.address}\n收件人：${origin.replyTo}\n主题：$subject",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = { replyBody = "收到，谢谢。"; confirmSend = false },
                    enabled = !busy && !committed
                ) { Text("收到，谢谢。") }
                if (item.kind == BriefAction.MOVE) {
                    TextButton(
                        onClick = { replyBody = "好的，我按新时间参加。"; confirmSend = false },
                        enabled = !busy && !committed
                    ) { Text("按新时间参加") }
                }
                currentSlots?.alternatives?.firstOrNull()?.let { alt ->
                    TextButton(
                        onClick = {
                            replyBody = "这个时间我有冲突，是否可以改到${morningTime(alt)}？"
                            confirmSend = false
                        },
                        enabled = !busy && !committed
                    ) { Text("提议 ${morningClock(alt)}") }
                }
            }
            OutlinedTextField(
                value = replyBody,
                onValueChange = { replyBody = it; confirmSend = false; status = "" },
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy && !committed,
                minLines = 2,
                maxLines = 6,
                label = { Text("回复正文") }
            )
            if (!confirmSend) {
                OutlinedButton(
                    onClick = { confirmSend = true },
                    enabled = !busy && !committed && validDraft
                ) { Text("核对发信内容") }
            } else {
                Surface(
                    Modifier.fillMaxWidth(),
                    shape = SunaroRadius.Md,
                    color = MaterialTheme.colorScheme.errorContainer
                ) {
                    Column(Modifier.padding(SunaroSpace.sm), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "即将发送：\n发件人：${row.account.address}\n收件人：${origin.replyTo}\n主题：$subject\n\n${mailDraft.body}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Text(
                            "发出后无法撤回，请仔细核对收件人和正文。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    runAction {
                                        val fresh = briefs.verify(item)
                                        val freshOrigin = fresh?.row?.replyOrigin(fresh.body)
                                        if (fresh == null || !origin.sameMessage(freshOrigin)) {
                                            if (!guard()) close("授权已变化，未发送回复。")
                                            else status = "原信、账号或网络状态已变化，未发送。当前内容已保留。"
                                            return@runAction
                                        }
                                        val result = accounts.submitReply(row, origin, mailDraft, guard)
                                        when (result) {
                                            Delivery.ACCEPTED, Delivery.CHECKED_SENT -> {
                                                committed = true
                                                briefs.done(item)
                                                close("发信服务已接受回复，尚未确认对方收到。")
                                            }
                                            Delivery.UNKNOWN -> {
                                                committed = true
                                                close("发送结果未知，请先在已发送邮件中核对，切勿重复发送。")
                                            }
                                            null -> {
                                                if (!guard()) close("授权已变化，未发送回复。")
                                                else status = "原信、账号或本机草稿已变化，未发送。当前内容已保留。"
                                            }
                                            else -> status = "发信未成功，当前内容已保留，请检查账号状态。"
                                        }
                                    }
                                },
                                enabled = !busy && !committed && validDraft
                            ) { Text("确认发送回复") }
                            TextButton(
                                onClick = { confirmSend = false },
                                enabled = !busy
                            ) { Text("返回修改") }
                        }
                    }
                }
            }
        }
    }
}
