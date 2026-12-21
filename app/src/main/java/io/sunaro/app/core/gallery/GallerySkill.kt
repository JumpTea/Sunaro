// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.gallery

import io.sunaro.app.core.vision.VisualSignature

data class GallerySkillContext(
    val prompt: String,
    val selectedItems: List<MediaItem>,
    val allItems: List<MediaItem>,
    val indexMap: Map<Long, MediaVisionEntry>,
    val signature: suspend (MediaItem) -> VisualSignature? = { null }
)

enum class GalleryAction {
    SEARCH, DUPLICATES, CRITIQUE, STORY, RETOUCH, INDEX, HELP
}

/** No skill has an encoder or network client. Only an approved review can produce attachments. */
data class GallerySkillResult(
    val action: GalleryAction,
    val extraSystemContext: String = "",
    val localMatchedIds: Set<Long>? = null,
    val checked: Int = 0,
    val clusters: List<List<Long>> = emptyList(),
    val skipped: Int = 0
) {
    val groups get() = clusters.size
}

/**
 * Extensible plugin contract for Smart Gallery AI capabilities
 * (search, critique, future deduplication, story albums, editing advice, etc.).
 */
interface GallerySkill {
    val id: String
    val title: String
    fun matches(ctx: GallerySkillContext): Boolean
    suspend fun prepare(ctx: GallerySkillContext): GallerySkillResult
}

class GallerySkillRegistry(initialSkills: List<GallerySkill>) {
    private val skills = initialSkills.toMutableList()

    fun register(skill: GallerySkill) {
        skills.removeAll { it.id == skill.id }
        skills.add(0, skill)
    }

    fun resolve(ctx: GallerySkillContext): GallerySkill {
        return skills.firstOrNull { it.matches(ctx) } ?: skills.lastOrNull() ?: EMPTY_FALLBACK
    }

    fun all(): List<GallerySkill> = skills.toList()

    private companion object {
        val EMPTY_FALLBACK: GallerySkill = object : GallerySkill {
            override val id: String = "gallery.help"
            override val title: String = "Gallery Help"

            override fun matches(ctx: GallerySkillContext): Boolean = false

            override suspend fun prepare(ctx: GallerySkillContext): GallerySkillResult =
                GallerySkillResult(action = GalleryAction.HELP)
        }
    }
}
