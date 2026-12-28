// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.shell

import io.sunaro.app.uiString
import io.sunaro.app.R
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.notebook.NoteDocument
import io.sunaro.app.core.notebook.NoteEditProposal
import io.sunaro.app.core.notebook.NoteIndex
import io.sunaro.app.core.notebook.NotebookSkill
import io.sunaro.app.core.session.SessionIndex
import kotlinx.coroutines.flow.StateFlow

val SunaroViewModel.sessionIndexFlow: StateFlow<SessionIndex> get() = core.sessions.index

// ---- AI Notebook accessors ----
val SunaroViewModel.noteIndex: StateFlow<NoteIndex> get() = core.notes.index
val SunaroViewModel.activeNote: StateFlow<NoteDocument> get() = core.notes.activeDoc
val SunaroViewModel.canUndoNote: StateFlow<Boolean> get() = core.notes.canUndo
val SunaroViewModel.canRedoNote: StateFlow<Boolean> get() = core.notes.canRedo
val SunaroViewModel.notebookProposal: StateFlow<NoteEditProposal?> get() = core.notebookAgent.pendingProposal

val SunaroViewModel.notebookLines: StateFlow<List<ChatLine>> get() = core.notebookConversation.lines
val SunaroViewModel.notebookBusy: StateFlow<Boolean> get() = core.notebookConversation.busy
val SunaroViewModel.notebookActiveSessionId: StateFlow<String> get() = core.notebookConversation.activeSessionId
val SunaroViewModel.notebookSkills: StateFlow<List<NotebookSkill>> get() = core.notebookAgent.registeredSkills
val SunaroViewModel.notebookNotice: StateFlow<String?> get() = core.notebookAgent.lastNotice

fun SunaroViewModel.createNote() = core.notes.createNote()
fun SunaroViewModel.selectNote(id: String) = core.notes.selectNote(id)
fun SunaroViewModel.updateActiveNote(title: String, content: String) = core.notes.updateNote(title, content)
fun SunaroViewModel.flushActiveNote() = core.notes.flush()
fun SunaroViewModel.undoNote() = core.notes.undo()
fun SunaroViewModel.redoNote() = core.notes.redo()
fun SunaroViewModel.togglePinNote(id: String) = core.notes.togglePin(id)
fun SunaroViewModel.deleteNote(id: String) = core.notes.deleteNote(id)

fun SunaroViewModel.sendNotebookPrompt(text: String, label: String = uiString(R.string.ui_sunaro_view_model_stage2_ai_suggestion)) = core.notebookAgent.ask(text, label)
fun SunaroViewModel.runNotebookSkill(skillId: String) = core.notebookAgent.runSkill(skillId)
fun SunaroViewModel.clearNotebookNotice() = core.notebookAgent.clearNotice()
fun SunaroViewModel.stopNotebookPrompt() = core.notebookAgent.stop()
fun SunaroViewModel.applyNotebookReplace() = core.notebookAgent.applyReplace()
fun SunaroViewModel.applyNotebookAppend() = core.notebookAgent.applyAppend()
fun SunaroViewModel.dismissNotebookProposal() = core.notebookAgent.dismissProposal()

fun SunaroViewModel.newNotebookSession() = core.notebookConversation.newSession()
fun SunaroViewModel.switchNotebookSession(id: String) = core.notebookConversation.switchSession(id)
fun SunaroViewModel.deleteNotebookSession(id: String) = core.notebookConversation.deleteSession(id)
fun SunaroViewModel.renameNotebookSession(id: String, title: String) = core.notebookConversation.renameSession(id, title)
fun SunaroViewModel.togglePinNotebookSession(id: String) = core.notebookConversation.togglePinSession(id)
