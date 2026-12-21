// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.notebook

import io.sunaro.app.R
import io.sunaro.app.core.brain.MoodTagParser
import io.sunaro.app.core.session.PostReplyOutcome
import io.sunaro.app.core.session.ScopedConversationEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * AI & pluggable-skill Notebook writing partner: injects the active note's Markdown content as context,
 * executes local 0-Token or LLM-backed [NotebookSkill]s, and extracts `<note_draft>` proposals safely.
 */
class NotebookAgent(
    private val engine: ScopedConversationEngine,
    private val notes: NoteRepository,
    private val skills: NotebookSkillRegistry,
    private val scope: CoroutineScope,
    private val offline: () -> Boolean = { false },
    private val label: (Int) -> String = { "" }
) {
    private val sequence = AtomicLong()
    private val _pendingProposal = MutableStateFlow<NoteEditProposal?>(null)
    val pendingProposal: StateFlow<NoteEditProposal?> = _pendingProposal.asStateFlow()

    private val _lastNotice = MutableStateFlow<String?>(null)
    val lastNotice: StateFlow<String?> = _lastNotice.asStateFlow()

    val registeredSkills: StateFlow<List<NotebookSkill>>
        get() = skills.skills

    init {
        scope.launch {
            notes.activeDoc.collect {
                val proposal = _pendingProposal.value ?: return@collect
                if (!proposal.matches(notes.activeDoc.value) && _pendingProposal.compareAndSet(proposal, null)) {
                    _lastNotice.value = label(R.string.notebook_local_changed)
                }
            }
        }
    }

    fun usesLocal(skill: NotebookSkill): Boolean = skill.isLocalOnly ||
        (offline() && (skill is SummaryOutlineNotebookSkill || skill is ChecklistNotebookSkill ||
            skill is FormatNotebookSkill))

    fun runSkill(skillId: String) {
        val skill = skills.findById(skillId) ?: return
        executeWithSkill(skill.defaultPrompt, skill.title, explicitSkill = skill)
    }

    fun ask(rawInput: String, actionLabel: String = "AI 建议") {
        val prompt = rawInput.trim()
        if (prompt.isEmpty()) return
        executeWithSkill(prompt, actionLabel, explicitSkill = null)
    }

    private fun executeWithSkill(
        prompt: String,
        actionLabel: String,
        explicitSkill: NotebookSkill?
    ) {
        // Capture the page and network choice at the tap, before the first asynchronous boundary.
        val doc = notes.activeDoc.value
        if (doc.id.isBlank() || engine.busy.value) return
        if (_pendingProposal.value?.matches(doc) == true) {
            _lastNotice.value = label(R.string.note_review_waiting)
            return
        }
        val local = offline()
        val ticket = sequence.incrementAndGet()
        val session = engine.activeSessionId.value
        fun current(): Boolean {
            if (sequence.get() != ticket || engine.activeSessionId.value != session) return false
            if (notes.activeDoc.value === doc) return true
            _lastNotice.value = label(R.string.notebook_local_changed)
            return false
        }
        scope.launch {
            if (!current()) return@launch
            val ctx = NotebookSkillContext(
                doc = doc,
                userPrompt = prompt,
                allNotes = notes.index.value.notes
            )
            val matchedSkill = explicitSkill ?: skills.resolve(ctx)
            if (matchedSkill?.isLocalOnly == true || local || offline()) {
                val result = when {
                    matchedSkill?.isLocalOnly == true -> matchedSkill.prepare(ctx)
                    matchedSkill is FormatNotebookSkill -> LocalCleanStatsNotebookSkill().prepare(ctx)
                    matchedSkill is ChecklistNotebookSkill -> LocalNotebook.extract(doc, true, label)
                    matchedSkill is SummaryOutlineNotebookSkill -> LocalNotebook.extract(doc, false, label)
                    else -> NotebookSkillResult(localNotice = label(R.string.notebook_local_options))
                }
                if (!current()) return@launch
                _pendingProposal.value = result.localProposal?.copy(
                    targetNoteId = doc.id, targetUpdatedAt = doc.updatedAt, local = true
                )
                _lastNotice.value = result.localNotice
                return@launch
            }

            val prepared = matchedSkill?.prepare(ctx)
            val effectiveLabel = matchedSkill?.title ?: actionLabel
            val effectivePrompt = prepared?.effectivePrompt?.ifBlank { null } ?: prompt
            val context = buildString {
                append("【当前笔记本标题】").append(doc.title).append('\n')
                append("【当前笔记正文（Markdown）】\n")
                val excerpt = if (doc.content.length > MAX_CONTEXT_CHARS) {
                    doc.content.take(MAX_CONTEXT_CHARS).dropLastWhile(Char::isHighSurrogate)
                } else {
                    doc.content
                }
                append(excerpt.ifBlank { "（当前正文为空）" })
                if (doc.content.length > MAX_CONTEXT_CHARS) {
                    append("\n…（已截取前 $MAX_CONTEXT_CHARS 字）")
                }
                if (!prepared?.extraSystemContext.isNullOrBlank()) {
                    append("\n\n").append(prepared?.extraSystemContext)
                }
            }

            if (!current()) return@launch
            if (offline()) {
                _lastNotice.value = label(R.string.notebook_local_options)
                return@launch
            }
            engine.send(effectivePrompt, extraSystemContext = context) { _, rawReply ->
                val strippedReply = MoodTagParser.stripAll(rawReply).second
                val match = DRAFT_REGEX.find(strippedReply)
                val draft = match?.groupValues?.getOrNull(1)?.replace(DRAFT_TAG_REGEX, "")?.trim()
                if (!draft.isNullOrBlank() && !current()) {
                    return@send PostReplyOutcome(cleanedText = label(R.string.notebook_local_changed))
                }
                val cleaned = strippedReply.replace(DRAFT_REGEX, "").replace(DRAFT_TAG_REGEX, "").trim()
                    .ifBlank { if (!draft.isNullOrBlank()) "已为你生成一版修改建议，请查看下方预览卡片。" else strippedReply }

                if (!draft.isNullOrBlank()) {
                    _pendingProposal.value = NoteEditProposal(
                        id = UUID.randomUUID().toString(),
                        actionLabel = effectiveLabel,
                        suggestedText = draft,
                        targetNoteId = doc.id,
                        targetUpdatedAt = doc.updatedAt
                    )
                }
                PostReplyOutcome(cleanedText = cleaned)
            }
        }
    }

    fun stop() {
        sequence.incrementAndGet()
        engine.stop()
    }

    fun clearNotice() {
        _lastNotice.value = null
    }

    fun applyReplace() = apply(append = false)

    fun applyAppend() = apply(append = true)

    private fun apply(append: Boolean) {
        val prop = _pendingProposal.value ?: return
        if (!_pendingProposal.compareAndSet(prop, null)) return
        if (!notes.applyReviewed(prop, append)) {
            _lastNotice.value = label(R.string.notebook_local_changed)
        }
    }

    fun dismissProposal() {
        sequence.incrementAndGet()
        _pendingProposal.value = null
    }

    companion object {
        private const val MAX_CONTEXT_CHARS = 4000
        private val DRAFT_REGEX = Regex("<note_draft>([\\s\\S]*?)</note_draft>", RegexOption.IGNORE_CASE)
        private val DRAFT_TAG_REGEX = Regex("</?\\s*note_draft\\s*>", RegexOption.IGNORE_CASE)
    }
}
