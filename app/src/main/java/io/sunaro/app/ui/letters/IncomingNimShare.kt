// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import android.content.Intent
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.mail.CaptureDraft
import io.sunaro.app.core.mail.CaptureKind
import io.sunaro.app.core.plans.PlanCardTodos
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.rememberActionHaptic
import kotlinx.coroutines.*

/** Keep unsaved text in this activity's memory only. No URI coercion, persistence or automatic action. */
internal class IncomingNimShare : ViewModel() {
    sealed interface Review {
        class Note(val text: String) : Review
        class Checklist(val initialText: String) : Review
        class Project(val source: Evidence, val grant: LetterAccess, val service: LetterTarget) : Review
    }

    var editor by mutableStateOf<TextFieldValue?>(null)
        private set
    var review by mutableStateOf<Review?>(null)
        private set
    var notice by mutableStateOf<Int?>(null)
        private set
    var conflict by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set

    fun receive(intent: Intent) {
        if (editor != null) {
            conflict = true
            return
        }
        val text = runCatching {
            val clip = intent.clipData
            val item = if (clip != null && clip.itemCount == 1) clip.getItemAt(0) else null
            SharedProjectText.accept(
                intent.action == Intent.ACTION_SEND, intent.type,
                intent.getCharSequenceExtra(Intent.EXTRA_TEXT) as? String,
                intent.data != null || intent.hasExtra(Intent.EXTRA_STREAM) ||
                    intent.hasExtra(Intent.EXTRA_HTML_TEXT) || item?.uri != null ||
                    item?.intent != null || item?.htmlText != null,
                clip?.itemCount ?: 0, item?.text as? String
            )
        }.getOrNull()
        notice = if (text == null) R.string.nim_share_invalid else null
        editor = text?.let { TextFieldValue(it) }
    }

    fun edit(value: TextFieldValue) {
        if (editor != null && review == null && value.text.length <= SharedProjectText.MAX_INPUT) editor = value
    }

    fun preview(value: TextFieldValue, choice: Review) {
        if (editor === value && review == null) review = choice
    }

    fun back() {
        if (busy) return
        review = null
        failed = false
    }

    fun dismiss() {
        if (busy) return
        back()
        editor = null
        notice = null
        conflict = false
    }

    fun save(choice: Review, action: suspend () -> Boolean) {
        if (busy || review !== choice) return
        busy = true
        failed = false
        viewModelScope.launch {
            try {
                if (withContext(Dispatchers.IO) { action() }) {
                    editor = null
                    review = null
                    notice = when (choice) {
                        is Review.Note -> R.string.nim_share_note_ok
                        is Review.Checklist -> R.string.nim_share_checklist_ok
                        is Review.Project -> R.string.nim_share_project_ok
                    }
                } else failed = true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                editor = null
                review = null
                notice = R.string.nim_share_unknown
            } finally {
                busy = false
            }
        }
    }
}

@Composable
internal fun IncomingShareSheet(
    vm: SunaroViewModel, state: IncomingNimShare = viewModel(),
    onBrief: (String) -> Unit, onMail: (String) -> Unit
) {
    val message = state.notice
    val editor = state.editor
    if (message == null && editor == null) return
    val tap = rememberActionHaptic()
    val choice = state.review
    key(choice, message) {
        SunaroSheet(stringResource(R.string.nim_share_title), state::dismiss) {
            if (state.conflict) Text(stringResource(R.string.nim_share_busy))
            if (message != null) {
                Text(stringResource(message))
                Button({ tap(); state.dismiss() }) { Text(stringResource(R.string.nim_share_done)) }
                return@SunaroSheet
            }
            if (editor == null) return@SunaroSheet
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (state.failed) Text(stringResource(R.string.nim_share_failed), color = MaterialTheme.colorScheme.error)
            val label = stringResource(R.string.nim_share_label)
            if (choice is IncomingNimShare.Review.Note) {
                Text(stringResource(R.string.nim_share_note_confirm))
                Text(choice.text)
                val notes = vm.core.notes
                Button({
                    tap()
                    state.save(choice) { notes.importDraft(label, choice.text) }
                }, enabled = !state.busy) { Text(stringResource(R.string.nim_share_save)) }
            } else if (choice is IncomingNimShare.Review.Checklist) {
                var edited by remember(choice) { mutableStateOf(choice.initialText) }
                val draft = remember(edited) { CaptureDraft(CaptureKind.CHECKLIST, "", edited) }
                val problem = draft.problem()
                val paused = vm.core.letters.state.collectAsStateWithLifecycle().value.paused
                Text(stringResource(R.string.ui_incoming_nim_share_enter_one_task_per_line))
                OutlinedTextField(
                    edited,
                    { edited = it },
                    Modifier.fillMaxWidth(),
                    minLines = 3,
                    maxLines = 8,
                    label = { Text(stringResource(R.string.ui_capture_sheet_tasks)) }
                )
                if (problem != null) Text(problem, color = MaterialTheme.colorScheme.error)
                if (paused) Text(stringResource(R.string.task_pause_hint), color = MaterialTheme.colorScheme.error)
                val tasks = vm.core.letters.tasks
                Button({
                    tap()
                    val lines = draft.lines
                    state.save(choice) { tasks.saveChecklistLines(lines) }
                }, enabled = !state.busy && !paused && problem == null) { Text(stringResource(R.string.ui_incoming_nim_share_confirm_checklist)) }
            } else {
                ProjectOrPreview(vm, state, editor, label, choice as? IncomingNimShare.Review.Project, onBrief, onMail)
            }
            if (choice != null) TextButton({ tap(); state.back() }, enabled = !state.busy) {
                Text(stringResource(R.string.nim_share_back))
            }
            TextButton({ tap(); state.dismiss() }, enabled = !state.busy) {
                Text(stringResource(R.string.setup_cancel))
            }
        }
    }
}

@Composable
private fun ProjectOrPreview(
    vm: SunaroViewModel,
    state: IncomingNimShare,
    editor: TextFieldValue,
    label: String,
    project: IncomingNimShare.Review.Project?,
    onBrief: (String) -> Unit, onMail: (String) -> Unit
) {
    val service = vm.core.letters
    val box by service.state.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val account = vm.core.deepSeekChat.signedIn.collectAsStateWithLifecycle().value
    val grant = settings.letters
    val mode = vm.brainMode.collectAsStateWithLifecycle().value
    val target = remember(settings.brain, account, mode) { service.target() }?.takeIf {
        grant.enabled && grant.cloudSince > 0 && it.id == grant.destination
    }
    val blocked = when {
        target == null -> R.string.nim_share_offline
        box.paused -> R.string.task_pause_hint
        box.tasks.size >= 24 -> R.string.task_full
        else -> null
    }
    val tap = rememberActionHaptic()
    if (project != null) {
        if (blocked != null || grant != project.grant || target != project.service) {
            Text(stringResource(R.string.nim_share_changed), color = MaterialTheme.colorScheme.error)
            return
        }
        Text(stringResource(R.string.nim_share_scope))
        NewTask(vm, "", grant, target, state.busy, null, initialEvidence = listOf(project.source)) { task ->
            tap()
            state.save(project) { service.tasks.create(task) }
        }
        return
    }
    Text(stringResource(R.string.nim_share_notice))
    val selection = editor.selection
    val excerpt = remember(editor) { SharedProjectText.excerpt(editor.text, selection.min, selection.max) }
    OutlinedTextField(editor, state::edit, Modifier.fillMaxWidth(), minLines = 3, maxLines = 8,
        label = { Text(label) }, isError = excerpt == null)
    if (excerpt == null) Text(stringResource(R.string.nim_share_edit), color = MaterialTheme.colorScheme.error)
    else Text(stringResource(if (selection.collapsed) R.string.nim_share_all else R.string.nim_share_range, excerpt.length))
    if (excerpt != null) {
        Button({
            tap()
            state.dismiss()
            onBrief(excerpt)
        }, enabled = !state.busy) { Text(stringResource(R.string.brief_share)) }
        OutlinedButton({
            tap()
            state.dismiss()
            onMail(excerpt)
        }, enabled = !state.busy) { Text(stringResource(R.string.brief_share_mail)) }
    }
    if (blocked == null && target != null) {
        Button({
            tap()
            if (excerpt != null) state.preview(editor,
                IncomingNimShare.Review.Project(Evidence(label, excerpt), grant, target))
        }, enabled = excerpt != null) { Text(stringResource(R.string.nim_share_use)) }
    } else if (blocked != null) Text(stringResource(blocked), style = MaterialTheme.typography.bodySmall)
    OutlinedButton({
        tap()
        if (excerpt != null) state.preview(editor, IncomingNimShare.Review.Note(excerpt))
    }, enabled = excerpt != null) { Text(stringResource(R.string.nim_share_note)) }
    OutlinedButton({
        tap()
        if (excerpt != null) {
            val lines = PlanCardTodos.extractLines(excerpt).joinToString("\n").take(600)
            state.preview(editor, IncomingNimShare.Review.Checklist(lines))
        }
    }, enabled = excerpt != null && !box.paused && box.tasks.size < 24) {
        Text(stringResource(R.string.nim_share_checklist))
    }
}
