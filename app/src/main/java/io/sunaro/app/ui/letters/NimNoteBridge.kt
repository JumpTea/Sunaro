// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.sunaro.app.core.letters.TaskBoard
import io.sunaro.app.core.mail.CaptureDraft
import io.sunaro.app.core.mail.CaptureKind
import io.sunaro.app.core.notebook.NoteCommand
import io.sunaro.app.core.notebook.NoteContinuity
import io.sunaro.app.core.notebook.NoteDocument
import io.sunaro.app.core.notebook.NoteRepository
import io.sunaro.app.core.notebook.NoteSearchMatch
import io.sunaro.app.ui.panels.SunaroSheet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * UI state holder for deterministic Notebook ↔ Nim commands (`Search`, `Append`, `ExtractTodos`).
 * Kept separate from [LettersScreen] so the conversation surface stays modular.
 */
internal sealed interface NimNoteDialog {
    data class SearchResults(val query: String, val matches: List<NoteSearchMatch>) : NimNoteDialog
    data class AppendPick(val matches: List<NoteSearchMatch>, val addition: String) : NimNoteDialog
    data class AppendConfirm(val doc: NoteDocument, val addition: String) : NimNoteDialog
    data class TodoPick(val matches: List<NoteSearchMatch>) : NimNoteDialog
    data class TodoConfirm(val doc: NoteDocument, val linesText: String) : NimNoteDialog
}

internal fun resolveNoteCommand(
    cmd: NoteCommand,
    notes: NoteRepository,
    paused: Boolean,
    onFeedback: (String) -> Unit,
    onDialog: (NimNoteDialog) -> Unit
) {
    when (cmd) {
        is NoteCommand.Search -> {
            // Read-only search remains available even when Nim is paused.
            val matches = NoteContinuity.search(notes, cmd.query)
            if (matches.isEmpty()) {
                onFeedback("没有找到包含「${cmd.query}」的笔记。")
            } else {
                onDialog(NimNoteDialog.SearchResults(cmd.query, matches))
            }
        }
        is NoteCommand.Append -> {
            if (paused) {
                onFeedback("Nim 已暂停，恢复后再向笔记追加内容。")
                return
            }
            val matches = NoteContinuity.search(notes, cmd.targetTitle)
            when {
                matches.isEmpty() -> onFeedback("未找到匹配「${cmd.targetTitle}」的笔记，请先确认标题。")
                matches.size == 1 -> {
                    val doc = notes.previewNote(matches.first().id)
                    if (doc == null) onFeedback("未能读取目标笔记，请稍后重试。")
                    else onDialog(NimNoteDialog.AppendConfirm(doc, cmd.content))
                }
                else -> onDialog(NimNoteDialog.AppendPick(matches, cmd.content))
            }
        }
        is NoteCommand.ExtractTodos -> {
            if (paused) {
                onFeedback("Nim 已暂停，恢复后再整理待办清单。")
                return
            }
            if (cmd.query.isBlank()) {
                val doc = notes.activeDoc.value
                val todos = NoteContinuity.extractUncheckedTodos(doc.content)
                onDialog(NimNoteDialog.TodoConfirm(doc, todos.joinToString("\n")))
                return
            }
            val matches = NoteContinuity.search(notes, cmd.query)
            when {
                matches.isEmpty() -> onFeedback("未找到匹配「${cmd.query}」的笔记。")
                matches.size == 1 -> {
                    val doc = notes.previewNote(matches.first().id)
                    if (doc == null) onFeedback("未能读取目标笔记，请稍后重试。")
                    else {
                        val todos = NoteContinuity.extractUncheckedTodos(doc.content)
                        onDialog(NimNoteDialog.TodoConfirm(doc, todos.joinToString("\n")))
                    }
                }
                else -> onDialog(NimNoteDialog.TodoPick(matches))
            }
        }
    }
}

@Composable
internal fun NimNoteDialogHost(
    dialog: NimNoteDialog,
    notes: NoteRepository,
    tasks: TaskBoard,
    paused: Boolean,
    onDismiss: () -> Unit,
    onReplace: (NimNoteDialog) -> Unit,
    onFeedback: (String) -> Unit,
    onOpenNotebook: () -> Unit,
    onFindSlotAfterSave: (() -> Unit)? = null
) {
    val scope = rememberCoroutineScope()
    when (dialog) {
        is NimNoteDialog.SearchResults -> {
            val single = dialog.matches.singleOrNull()
            SunaroSheet("笔记查找 · ${dialog.query}", onDismiss) {
                if (single != null) {
                    Text(single.title, style = MaterialTheme.typography.titleMedium)
                    if (single.preview.isNotBlank()) {
                        Text(single.preview, style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Button(
                        onClick = {
                            onDismiss()
                            notes.selectNote(single.id)
                            onOpenNotebook()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("打开笔记") }
                } else {
                    Text("找到 ${dialog.matches.size} 篇相关笔记，请选择要打开的一篇：",
                        style = MaterialTheme.typography.bodySmall)
                    dialog.matches.forEachIndexed { index, match ->
                        Column(
                            Modifier.fillMaxWidth()
                                .clickable {
                                    onDismiss()
                                    notes.selectNote(match.id)
                                    onOpenNotebook()
                                }
                                .padding(vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text("${index + 1}. ${match.title}", style = MaterialTheme.typography.titleSmall)
                            if (match.preview.isNotBlank()) {
                                Text(
                                    match.preview,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        if (index < dialog.matches.lastIndex) HorizontalDivider()
                    }
                }
            }
        }
        is NimNoteDialog.AppendPick -> {
            SunaroSheet("选择要追加的笔记", onDismiss) {
                Text("找到多篇匹配笔记，请先确认目标：", style = MaterialTheme.typography.bodySmall)
                dialog.matches.forEachIndexed { index, match ->
                    Column(
                        Modifier.fillMaxWidth()
                            .clickable {
                                val doc = notes.previewNote(match.id)
                                if (doc != null) onReplace(NimNoteDialog.AppendConfirm(doc, dialog.addition))
                                else {
                                    onDismiss()
                                    onFeedback("未能读取所选笔记。")
                                }
                            }
                            .padding(vertical = 8.dp)
                    ) {
                        Text("${index + 1}. ${match.title}", style = MaterialTheme.typography.titleSmall)
                        if (match.preview.isNotBlank()) {
                            Text(match.preview, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (index < dialog.matches.lastIndex) HorizontalDivider()
                }
            }
        }
        is NimNoteDialog.AppendConfirm -> {
            val previewTail = remember(dialog.doc) {
                dialog.doc.content.lineSequence().filter { it.isNotBlank() }.toList().takeLast(3).joinToString("\n")
            }
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("确认追加到「${dialog.doc.title}」") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (previewTail.isNotBlank()) {
                            Text("当前末尾：\n$previewTail", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text("将追加：\n${dialog.addition}", style = MaterialTheme.typography.bodyMedium)
                        Text("保存后可在笔记本中撤销本次追加。", style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (paused) {
                            Text("Nim 已暂停，恢复后再写入。", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error)
                        }
                    }
                },
                dismissButton = { TextButton(onDismiss) { Text("取消") } },
                confirmButton = {
                    TextButton(
                        enabled = !paused,
                        onClick = {
                            onDismiss()
                            scope.launch {
                                val updated = withContext(Dispatchers.IO) {
                                    notes.appendReviewed(dialog.doc.id, dialog.doc.updatedAt, dialog.addition)
                                }
                                onFeedback(
                                    if (updated != null) "已追加到笔记「${updated.title}」。可在笔记本中撤销。"
                                    else "笔记已修改或写入失败，未覆盖原内容，请重试。"
                                )
                            }
                        }
                    ) { Text("确认追加") }
                }
            )
        }
        is NimNoteDialog.TodoPick -> {
            SunaroSheet("选择要提取待办的笔记", onDismiss) {
                dialog.matches.forEachIndexed { index, match ->
                    Column(
                        Modifier.fillMaxWidth()
                            .clickable {
                                val doc = notes.previewNote(match.id)
                                if (doc != null) {
                                    val todos = NoteContinuity.extractUncheckedTodos(doc.content)
                                    onReplace(NimNoteDialog.TodoConfirm(doc, todos.joinToString("\n")))
                                } else {
                                    onDismiss()
                                    onFeedback("未能读取所选笔记。")
                                }
                            }
                            .padding(vertical = 8.dp)
                    ) {
                        Text("${index + 1}. ${match.title}", style = MaterialTheme.typography.titleSmall)
                    }
                    if (index < dialog.matches.lastIndex) HorizontalDivider()
                }
            }
        }
        is NimNoteDialog.TodoConfirm -> {
            var edited by remember(dialog.doc.id, dialog.linesText) { mutableStateOf(dialog.linesText) }
            val draft = remember(edited) { CaptureDraft(CaptureKind.CHECKLIST, "", edited) }
            val problem = draft.problem()
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("从「${dialog.doc.title}」整理待办") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            if (dialog.linesText.isBlank()) "未检测到未勾选的待办项，可手动每行补充一项。"
                            else "每行一件待办，确认后保存到 Nim。",
                            style = MaterialTheme.typography.bodySmall
                        )
                        OutlinedTextField(
                            edited,
                            { edited = it },
                            Modifier.fillMaxWidth(),
                            minLines = 3,
                            maxLines = 8,
                            label = { Text("待办事项") }
                        )
                        if (problem != null) {
                            Text(problem, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error)
                        }
                        if (paused) {
                            Text("Nim 已暂停，恢复后再保存。", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error)
                        }
                    }
                },
                dismissButton = {
                    Row {
                        TextButton(onDismiss) { Text("取消") }
                        if (onFindSlotAfterSave != null) {
                            TextButton(
                                enabled = !paused && problem == null,
                                onClick = {
                                    val lines = draft.lines
                                    onDismiss()
                                    scope.launch {
                                        val ok = withContext(Dispatchers.IO) { tasks.saveChecklistLines(lines) }
                                        if (ok) {
                                            onFeedback("已保存 ${lines.size} 项待办，正在查找明天空档。")
                                            onFindSlotAfterSave()
                                        } else onFeedback("未能保存待办清单，请检查数量或暂停状态。")
                                    }
                                }
                            ) { Text("保存并找空档") }
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = !paused && problem == null,
                        onClick = {
                            val lines = draft.lines
                            onDismiss()
                            scope.launch {
                                val ok = withContext(Dispatchers.IO) { tasks.saveChecklistLines(lines) }
                                onFeedback(
                                    if (ok) "已从笔记保存 ${lines.size} 项待办到 Nim。"
                                    else "未能保存待办清单，请检查数量或暂停状态。"
                                )
                            }
                        }
                    ) { Text("保存清单") }
                }
            )
        }
    }
}
