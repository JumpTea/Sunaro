// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.notebook

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class NotebookSkillContext(
    val doc: NoteDocument,
    val userPrompt: String,
    val allNotes: List<NoteMeta>
)

data class NotebookSkillResult(
    val extraSystemContext: String = "",
    val effectivePrompt: String = "",
    val localProposal: NoteEditProposal? = null,
    val localNotice: String? = null
)

/**
 * Hot-pluggable skill contract for AI & 0-Token local Notebook extensions.
 */
interface NotebookSkill {
    val id: String
    val title: String
    val description: String
    val defaultPrompt: String
    val isLocalOnly: Boolean get() = false

    fun matches(ctx: NotebookSkillContext): Boolean
    suspend fun prepare(ctx: NotebookSkillContext): NotebookSkillResult
}

class NotebookSkillRegistry(initialSkills: List<NotebookSkill>) {
    private val lock = Any()
    private val _skills = MutableStateFlow(initialSkills.toList())
    val skills: StateFlow<List<NotebookSkill>> = _skills.asStateFlow()

    fun register(skill: NotebookSkill) = synchronized(lock) {
        val next = _skills.value.filterNot { it.id == skill.id } + skill
        _skills.value = next
    }

    fun unregister(skillId: String) = synchronized(lock) {
        _skills.value = _skills.value.filterNot { it.id == skillId }
    }

    fun findById(skillId: String): NotebookSkill? =
        _skills.value.firstOrNull { it.id == skillId }

    fun resolve(ctx: NotebookSkillContext): NotebookSkill? =
        _skills.value.firstOrNull { it.matches(ctx) }

    fun all(): List<NotebookSkill> = _skills.value
}
