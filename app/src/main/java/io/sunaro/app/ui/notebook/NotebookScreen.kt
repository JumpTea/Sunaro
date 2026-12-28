// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.notebook

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import io.sunaro.app.R
import io.sunaro.app.core.notebook.NoteSaveState
import io.sunaro.app.core.session.SessionMeta
import io.sunaro.app.core.session.SessionScope
import io.sunaro.app.ui.components.PullCordSessionHost
import io.sunaro.app.ui.components.ScopedInputBar
import io.sunaro.app.ui.drawer.DeleteSessionDialog
import io.sunaro.app.ui.drawer.RenameSessionDialog
import io.sunaro.app.ui.home.ChatStream
import io.sunaro.app.ui.panels.HairlineDivider
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.share.SessionShareSheet
import io.sunaro.app.ui.shell.*
import io.sunaro.app.ui.theme.SunaroSpace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NotebookScreen(
    vm: SunaroViewModel,
    onBack: () -> Unit
) {
    val loadIssue by vm.core.notes.loadIssue.collectAsStateWithLifecycle()
    loadIssue?.let {
        NoteRecovery(it, onBack, vm.core.notes::retryLoad)
        return
    }
    // Capture the rendered revision. Asynchronous actions must compare against this snapshot.
    val doc = vm.activeNote.collectAsStateWithLifecycle().value
    val index by vm.noteIndex.collectAsStateWithLifecycle()
    val canUndo by vm.canUndoNote.collectAsStateWithLifecycle()
    val canRedo by vm.canRedoNote.collectAsStateWithLifecycle()
    val proposal by vm.notebookProposal.collectAsStateWithLifecycle()
    val lines by vm.notebookLines.collectAsStateWithLifecycle()
    val busy by vm.notebookBusy.collectAsStateWithLifecycle()
    val skills by vm.notebookSkills.collectAsStateWithLifecycle()
    val brainMode by vm.core.brain.mode.collectAsStateWithLifecycle()
    val localIds = remember(skills, brainMode) {
        skills.filter(vm.core.notebookAgent::usesLocal).mapTo(mutableSetOf()) { it.id }
    }
    val localWriting = brainMode == io.sunaro.app.core.brain.BrainMode.MIMIC
    val quickSkills = remember(skills, localIds) {
        val first = listOf("note.summary", "note.checklist", "note.local_clean", "note.format")
        skills.filterNot { it.id == "note.format" && it.id in localIds && "note.local_clean" in localIds }
            .sortedBy { skill ->
                if (skill.id in localIds) first.indexOf(skill.id).takeIf { it >= 0 } ?: first.size
                else Int.MAX_VALUE
            }
    }
    val notice by vm.notebookNotice.collectAsStateWithLifecycle()
    val activeSessionId by vm.notebookActiveSessionId.collectAsStateWithLifecycle()
    val sessionIdx by vm.sessionIndexFlow.collectAsStateWithLifecycle()
    val notebookSessions = remember(sessionIdx) {
        sessionIdx.sessions.filter { it.scope == SessionScope.NOTEBOOK }
    }

    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    fun notifyEditor(message: String) {
        snackbar.currentSnackbarData?.dismiss()
        scope.launch { snackbar.showSnackbar(message, withDismissAction = true) }
    }
    LaunchedEffect(notice) {
        notice?.let { msg ->
            notifyEditor(msg)
            vm.clearNotebookNotice()
        }
    }

    var previewMode by remember { mutableStateOf(false) }
    var showChatDrawer by remember { mutableStateOf(false) }
    var showNoteList by remember { mutableStateOf(false) }
    var listError by remember { mutableStateOf(false) }
    var showSkillsSheet by remember { mutableStateOf(false) }
    var showExport by remember { mutableStateOf(false) }
    var cordOpen by remember { mutableStateOf(false) }
    var renamingMeta by remember { mutableStateOf<SessionMeta?>(null) }
    var deletingMeta by remember { mutableStateOf<SessionMeta?>(null) }
    var sharingMeta by remember { mutableStateOf<SessionMeta?>(null) }

    val saveState by vm.core.notes.saveState.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    val writeError = stringResource(R.string.note_write_failed)
    val saved = stringResource(R.string.note_edited)
    val reviewFirst = stringResource(R.string.note_review_waiting)
    var saving by remember { mutableStateOf(false) }
    var editorFocused by remember(doc.id, previewMode, showChatDrawer) { mutableStateOf(false) }
    var prompt by rememberSaveable(doc.id, activeSessionId) { mutableStateOf("") }
    var leaveWarning by remember { mutableStateOf(false) }
    val keyboard = WindowInsets.isImeVisible
    fun transact(complete: () -> Unit = {}, work: () -> Boolean) {
        if (saving) return
        listError = false
        saving = true
        scope.launch {
            try {
                if (withContext(Dispatchers.IO) { work() }) complete()
                else if (showNoteList) listError = true else notifyEditor(writeError)
            } finally {
                saving = false
            }
        }
    }
    fun back() {
        focus.clearFocus()
        when {
            cordOpen -> cordOpen = false
            showChatDrawer -> showChatDrawer = false
            previewMode -> previewMode = false
            saving -> return
            else -> {
                saving = true
                scope.launch {
                    try {
                        if (withContext(Dispatchers.IO) { vm.flushActiveNote() }) onBack()
                        else leaveWarning = true
                    } finally { saving = false }
                }
            }
        }
    }
    BackHandler(onBack = ::back)
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, vm) {
        fun flush() {
            vm.viewModelScope.launch(Dispatchers.IO) { vm.flushActiveNote() }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) flush()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            flush()
        }
    }
    val review = proposal?.takeIf { it.targetNoteId == doc.id }
    val editing = keyboard && editorFocused
    val scroll = key(doc.id) { rememberScrollState() }
    val previewScroll = key(doc.id) { rememberLazyListState() }
    val cursors = remember(doc.id) { NotebookCursors() }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout)).imePadding()) {
            NotebookHeader(doc.title, index.notes.size, previewMode, showChatDrawer, ::back, {
                focus.clearFocus()
                listError = false
                showNoteList = true
            }) {
                focus.clearFocus()
                if (showChatDrawer) showChatDrawer = false else previewMode = !previewMode
            }
            NotebookActions(
                canUndo && !saving, canRedo && !saving,
                { transact({ showChatDrawer = false }) { vm.undoNote() } },
                { transact({ showChatDrawer = false }) { vm.redoNote() } },
                lines.size, skills.size, showChatDrawer,
                { focus.clearFocus(); showChatDrawer = !showChatDrawer },
                { focus.clearFocus(); showSkillsSheet = true },
                { focus.clearFocus(); showExport = true }
            )
            if (saveState == NoteSaveState.FAILED) {
                TextButton(
                    { transact({ notifyEditor(saved) }) { vm.flushActiveNote() } },
                    Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                    enabled = !saving
                ) {
                    Text(stringResource(R.string.note_status_failed), Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    Text(stringResource(R.string.note_save_retry), color = MaterialTheme.colorScheme.onSurface)
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (showChatDrawer) {
                    ChatStream(lines = lines, onFeedback = vm::feedback, onHandoff = {},
                        emptyContent = {
                            Text(stringResource(if (localWriting) R.string.note_local_hint else R.string.note_chat_hint),
                                Modifier.verticalScroll(rememberScrollState()).padding(SunaroSpace.gutter),
                                style = MaterialTheme.typography.bodyMedium)
                        })
                } else key(doc.id) {
                    NotebookEditor(doc, cursors, scroll, previewScroll, previewMode, saveState,
                        !saving, { title, content ->
                            val latest = vm.activeNote.value
                            if (!saving && latest.id == doc.id) {
                                vm.updateActiveNote(title ?: latest.title, content ?: latest.content)
                            }
                        }, { editorFocused = it })
                }
            }
            SnackbarHost(snackbar)
            if (!editing) {
                HairlineDivider()
                if (review != null) {
                    NoteProposalCard(
                        doc, review,
                        onReplace = { vm.applyNotebookReplace(); showChatDrawer = false },
                        onAppend = { vm.applyNotebookAppend(); showChatDrawer = false },
                        onDismiss = vm::dismissNotebookProposal,
                        saveOriginal = vm::flushActiveNote,
                        current = { !saving && vm.activeNote.value == doc && vm.notebookProposal.value == review }
                    )
                } else if (!keyboard && !showChatDrawer) {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = SunaroSpace.lg, vertical = SunaroSpace.xs),
                        horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)
                    ) {
                        items(quickSkills.filter { !localWriting || it.id in localIds }, key = { it.id }) { skill ->
                            PillButton(
                                text = skill.displayTitle(skill.id in localIds), enabled = !busy && !saving, haptic = true,
                                onClick = {
                                    if (skill.id !in localIds) showChatDrawer = true
                                    vm.runNotebookSkill(skill.id)
                                }
                            )
                        }
                    }
                }
                ScopedInputBar(
                    placeholder = stringResource(
                        if (showChatDrawer && !keyboard) R.string.notebook_input_placeholder else R.string.note_prompt_short
                    ), busy = busy,
                    input = prompt, onInputChange = { prompt = it },
                    onSend = {
                        if (review != null) notifyEditor(reviewFirst)
                        else if (!saving && doc.id == vm.activeNote.value.id) {
                            prompt = ""
                            showChatDrawer = true
                            vm.sendNotebookPrompt(it)
                        }
                    },
                    onStop = vm::stopNotebookPrompt
                )
            }
        }
        // Top-right physical pull-cord + roll-down scoped session sheet
        PullCordSessionHost(
            scopeTitle = stringResource(R.string.notebook_sessions_title),
            sessions = notebookSessions,
            activeSessionId = activeSessionId,
            expanded = cordOpen,
            onExpandedChange = { cordOpen = it },
            onSelectSession = { vm.switchNotebookSession(it.id) },
            onNewSession = vm::newNotebookSession,
            onTogglePin = { vm.togglePinNotebookSession(it.id) },
            onRenameSession = { renamingMeta = it },
            onShareSession = { sharingMeta = it },
            onDeleteSession = { deletingMeta = it }
        )
    }

    if (leaveWarning) AlertDialog(
        onDismissRequest = { leaveWarning = false },
        text = { Text(stringResource(R.string.note_status_failed)) },
        confirmButton = {
            TextButton({ leaveWarning = false; back() }) { Text(stringResource(R.string.note_save_retry)) }
        },
        dismissButton = {
            TextButton({ leaveWarning = false }) { Text(stringResource(R.string.action_cancel)) }
        }
    )
    if (showNoteList) {
        NoteListSheet(
            notes = index.notes,
            activeNoteId = doc.id,
            saving = saving,
            error = if (listError) writeError else null,
            repo = vm.core.notes,
            onSelect = { note -> transact({ showNoteList = false; showChatDrawer = false; previewMode = false }) { vm.selectNote(note.id) != null } },
            onCreate = { transact({ showNoteList = false; showChatDrawer = false; previewMode = false }) { vm.createNote().id != doc.id } },
            onTogglePin = { note -> transact { vm.togglePinNote(note.id) } },
            onDelete = { note -> transact { vm.deleteNote(note.id) } },
            onDismiss = { showNoteList = false }
        )
    }
    if (showSkillsSheet) {
        NotebookSkillsSheet(
            skills = quickSkills,
            localIds = localIds,
            localWriting = localWriting,
            enabled = !busy && !saving,
            onRunSkill = { skill ->
                if (review != null) notifyEditor(reviewFirst)
                else if (!busy && !saving) {
                    if (skill.id !in localIds) showChatDrawer = true
                    vm.runNotebookSkill(skill.id)
                }
            },
            onDismiss = { showSkillsSheet = false }
        )
    }
    if (showExport) {
        NoteExportSheet(doc = doc, onMessage = ::notifyEditor, onDismiss = { showExport = false })
    }
    renamingMeta?.let { meta ->
        RenameSessionDialog(
            meta = meta,
            onConfirm = { vm.renameNotebookSession(meta.id, it) },
            onDismiss = { renamingMeta = null }
        )
    }
    deletingMeta?.let { meta ->
        DeleteSessionDialog(
            meta = meta,
            onConfirm = { vm.deleteNotebookSession(meta.id) },
            onDismiss = { deletingMeta = null }
        )
    }
    sharingMeta?.let { meta ->
        val shareLines by produceState<List<io.sunaro.app.core.brain.ChatLine>?>(null, meta.id) {
            value = withContext(Dispatchers.IO) { vm.loadSessionLines(meta.id) }
        }
        SessionShareSheet(
            meta = meta,
            lines = shareLines ?: return@let,
            onResultMessage = ::notifyEditor,
            onDismiss = { sharingMeta = null }
        )
    }
}
