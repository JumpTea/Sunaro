// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.gallery

import io.sunaro.app.core.vision.VisualSignature
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.abs

/**
 * 1. Local 0-Token perceptual dHash + burst timestamp clustering for duplicate / burst photo filtering.
 */
class DuplicateGallerySkill : GallerySkill {
    override val id: String = "gallery.duplicate"
    override val title: String = "相似与连拍去重"

    override fun matches(ctx: GallerySkillContext): Boolean {
        val q = ctx.prompt.lowercase()
        return KEYWORDS.any { q.contains(it) }
    }

    override suspend fun prepare(ctx: GallerySkillContext): GallerySkillResult {
        val images = ctx.allItems
            .filter { it.kind == MediaKind.IMAGE }
            .sortedByDescending { it.dateModifiedSec }
            .take(MAX_SCAN_IMAGES)

        val groups = mutableListOf<MutableList<Pair<MediaItem, VisualSignature>>>()
        for (item in images) {
            currentCoroutineContext().ensureActive()
            val signature = ctx.signature(item) ?: continue
            // Prevent chaining: A ~ B and B ~ C must not group unrelated A and C.
            val group = groups.firstOrNull { members ->
                members.all { (other, sample) ->
                    val burst = abs(item.dateModifiedSec - other.dateModifiedSec) <= BURST_WINDOW_SEC
                    signature.similarTo(sample, burst)
                }
            }
            if (group == null) groups.add(mutableListOf(item to signature)) else group.add(item to signature)
        }
        val checked = groups.sumOf { it.size }
        val clusters = groups.filter { it.size > 1 }.map { group -> group.map { it.first.id } }
        return GallerySkillResult(
            action = GalleryAction.DUPLICATES,
            localMatchedIds = clusters.flatten().toSet(),
            checked = checked,
            clusters = clusters,
            skipped = images.size - checked
        )
    }

    companion object {
        private const val MAX_SCAN_IMAGES = 80
        private const val BURST_WINDOW_SEC = 8L
        private val KEYWORDS = listOf("相似", "重复", "连拍", "去重", "查重", "挑一张", "选最好")
    }
}

/**
 * 2. Multimodal photography coaching: exposure, color temperature, framing/crop & retouching advice.
 */
class RetouchAdviceGallerySkill : GallerySkill {
    override val id: String = "gallery.retouch"
    override val title: String = "构图与修图建议"

    override fun matches(ctx: GallerySkillContext): Boolean {
        val q = ctx.prompt.lowercase()
        if (("点评" in q || "评价" in q) && "修图" !in q && "调色" !in q) return false
        return KEYWORDS.any { q.contains(it) }
    }

    override suspend fun prepare(ctx: GallerySkillContext): GallerySkillResult {
        return GallerySkillResult(
            GalleryAction.RETOUCH,
            "请从明暗层次、色温和裁切构图给出具体可操作的建议，说明调整会怎样改变氛围。"
        )
    }

    companion object {
        private val KEYWORDS = listOf("修图", "调色", "构图", "裁剪", "裁切", "曝光", "色温", "后期", "滤镜")
    }
}

/**
 * 3. Memory Story essay generator with structured `<memory_story>` tag for one-tap saving into Sunaro Notebook.
 */
class MemoryStoryGallerySkill : GallerySkill {
    override val id: String = "gallery.story"
    override val title: String = "相册回忆故事"

    override fun matches(ctx: GallerySkillContext): Boolean {
        val q = ctx.prompt.lowercase()
        return KEYWORDS.any { q.contains(it) }
    }

    override suspend fun prepare(ctx: GallerySkillContext): GallerySkillResult {
        return GallerySkillResult(
            GalleryAction.STORY,
            """请据所选画面写一篇温柔、具体的 Markdown 回忆随记。
用 <memory_story title="简短标题">完整正文</memory_story> 包裹随记，标签外简短说明。"""
        )
    }

    companion object {
        private val KEYWORDS = listOf("回忆", "故事", "游记", "日记", "写成笔记", "纪念", "回忆录")
    }
}
