// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.sunaro.app.core.letters.TaskBoard
import io.sunaro.app.core.notebook.NoteRepository
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.theme.*

@Composable
internal fun CaptureSheet(chat: ConnectorChat, review: CaptureReview, notes: NoteRepository,
    board: TaskBoard, full: Boolean) {
    // A draft must disappear with the foreground session, including after process recreation.
    var draft by remember(review) { mutableStateOf(review.initial) }
    var expanded by remember(review) { mutableStateOf(false) }
    var includeFollowUp by remember(review) { mutableStateOf(review.followUpSlot != null) }
    val keyboard = LocalSoftwareKeyboardController.current
    val tap = rememberActionHaptic()
    val list = draft.checklist
    val busy = chat.busy
    val followUp = review.followUpSlot
    val followUpIndex = if (followUp != null) {
        followUp.itemIndex ?: if (draft.lines.size == 1) 0 else -1
    } else -1
    val followUpTarget = if (followUp != null && includeFollowUp) draft.lines.getOrNull(followUpIndex) else null
    val problem = remember(draft, full, followUp, includeFollowUp, followUpTarget) {
        when {
            list && full -> "待办已满，请先清理已完成的任务。"
            draft.problem() != null -> draft.problem()
            followUp != null && includeFollowUp && followUpTarget == null ->
                "第 ${followUp.itemIndex?.plus(1) ?: 1} 项当前不存在，请调整清单条目或改为只保存清单。"
            else -> null
        }
    }
    val colors = MaterialTheme.colorScheme
    val materials = LocalSunaroVisuals.current.materials
    val background = materials.chrome
    val fieldColors = TextFieldDefaults.colors(focusedContainerColor = background,
        unfocusedContainerColor = background, focusedIndicatorColor = Color.Transparent,
        unfocusedIndicatorColor = Color.Transparent)
    fun close() { keyboard?.hide(); chat.cancelCapture(review) }

    SunaroSheet(if (list) "整理待办" else "新建笔记", ::close, dismissible = !review.writing, footer = {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End) {
            val textColors = ButtonDefaults.textButtonColors(contentColor = colors.onSurface)
            val compact = LocalDensity.current.fontScale > 1.15f
            if (review.row != null) TextButton({
                keyboard?.hide()
                expanded = !expanded
            }, enabled = !busy, colors = textColors) {
                Text(if (compact) { if (expanded) "收起" else "原信" }
                    else if (expanded) "收起原信" else "核对原信")
            }
            Spacer(Modifier.weight(1f))
            TextButton(::close, enabled = !review.writing, colors = textColors) { Text("取消") }
            Spacer(Modifier.width(6.dp))
            Button({
                tap()
                keyboard?.hide()
                chat.saveCapture(review, draft, followUp = followUp.takeIf { includeFollowUp }) { approved ->
                    when {
                        approved.checklist ->
                            if (board.saveChecklistLines(approved.lines)) CaptureCommit.Saved(CaptureReceipt.Checklist)
                            else CaptureCommit.Failed
                        review.agenda != null ->
                            when (val saved = board.saveAgendaNote(review.agenda.stamps) {
                                notes.importReviewed(approved.title, approved.text)
                            }) {
                                is TaskBoard.AgendaNoteSave.Saved -> CaptureCommit.Saved(CaptureReceipt.Note(saved.id))
                                TaskBoard.AgendaNoteSave.Stale -> CaptureCommit.StaleAgenda
                                TaskBoard.AgendaNoteSave.Paused -> CaptureCommit.Paused
                                TaskBoard.AgendaNoteSave.Failed -> CaptureCommit.Failed
                            }
                        else ->
                            board.saveLocalNote { notes.importReviewed(approved.title, approved.text) }
                                ?.let { CaptureCommit.Saved(CaptureReceipt.Note(it)) }
                                ?: CaptureCommit.Failed
                    }
                }
            }, enabled = !busy && problem == null, colors = ButtonDefaults.buttonColors(
                containerColor = materials.ink, contentColor = materials.onInk)) {
                Text(when {
                    review.writing -> "保存中…"
                    busy -> "核对中…"
                    list -> "保存清单"
                    else -> "保存笔记"
                })
            }
        }
    }) {
        review.agenda?.let { snap ->
            Text(
                "来自当前未完成待办（共 ${snap.itemCount} 项），保存前会自动核对勾选状态。",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurface
            )
        }
        review.row?.let { source ->
            val index = chat.rows.indexOf(source) + 1
            val sender = source.header.from.ifBlank { "未知发件人" }
            Text("第 ${index} 封 · " + sender, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurface)
            if (expanded) OriginalLetter(source, review.original)
            if (list) Text(if (review.initial.text.isBlank()) "没找到明确标出的待办。可以核对原信，手动补充。"
                else "已提取 ${review.initial.lines.size} 项，每行一件，可直接修改。",
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurface)
        }
        if (!list) TextField(draft.title, {
            draft = draft.copy(title = it)
            review.error = ""
        }, Modifier.fillMaxWidth(), singleLine = true, enabled = !busy, label = { Text("标题") },
            shape = SunaroRadius.Md, colors = fieldColors)
        if (followUp != null) {
            Surface(
                Modifier.fillMaxWidth(),
                shape = SunaroRadius.Md,
                color = background
            ) {
                Column(
                    Modifier.padding(SunaroSpace.md),
                    verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)
                ) {
                    if (includeFollowUp) {
                        Text(
                            if (followUpTarget != null) {
                                "第 1 步保存清单；第 2 步为第 ${followUpIndex + 1} 项「${followUpTarget.take(32)}」查找 ${followUp.spec.summary()} 空档。"
                            } else {
                                "第 ${followUp.itemIndex?.plus(1) ?: 1} 项当前不存在，可调整清单条目或改为只保存清单。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurface
                        )
                        TextButton(
                            onClick = { includeFollowUp = false },
                            enabled = !busy,
                            colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurface)
                        ) { Text("只保存清单（不找空档）") }
                    } else {
                        Text(
                            "已切换为只保存清单，不安排后续空档。",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurface
                        )
                        TextButton(
                            onClick = { includeFollowUp = true },
                            enabled = !busy,
                            colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurface)
                        ) { Text("恢复查找空档") }
                    }
                }
            }
        }
        val label = if (list) "待办事项" else "笔记内容"
        TextField(draft.text, {
            draft = draft.copy(text = it)
            review.error = ""
        }, Modifier.fillMaxWidth().semantics { contentDescription = label }, enabled = !busy,
            minLines = 3, maxLines = 8, placeholder = { Text(if (list) "每行一件待办" else "写点什么…") },
            shape = SunaroRadius.Md, colors = fieldColors)
        val error = review.error.ifBlank { problem.orEmpty() }
        if (error.isNotEmpty() && (draft.text.isNotEmpty() || full && list || review.error.isNotEmpty())) {
            Text(error, color = colors.error, style = MaterialTheme.typography.bodySmall)
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}
