// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.gallery

import io.sunaro.app.core.brain.BrainPurpose
import io.sunaro.app.core.brain.BrainRequest
import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.ChatTurn
import io.sunaro.app.core.brain.ImageAttachment
import io.sunaro.app.core.brain.Persona
import io.sunaro.app.core.session.PostReplyOutcome
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.JsonExtractor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
private data class GalleryIndexPayload(
    val caption: String = "",
    val tags: List<String> = emptyList(),
    val mood: String = ""
)

internal class GalleryVision(
    private val media: GalleryMedia,
    private val router: BrainRouter,
    private val index: GalleryIndexStore
) {
    suspend fun ready(review: GalleryReview, items: List<MediaItem>): Boolean {
        currentCoroutineContext().ensureActive()
        return items.all { media.isCurrent(it) } && review.target.matches(router.visionTarget())
    }

    suspend fun encode(review: GalleryReview): List<ImageAttachment>? {
        val encoded = mutableListOf<ImageAttachment>()
        for (item in review.items) {
            currentCoroutineContext().ensureActive()
            encoded.add(media.encodeForVision(item, indexing = false) ?: return null)
        }
        return encoded
    }

    suspend fun indexOne(review: GalleryReview, item: MediaItem): GalleryNotice? {
        val one = listOf(item)
        if (!ready(review, one)) return GalleryNotice.STALE
        if (index.index.value.current(item) != null) return GalleryNotice.INDEX_CURRENT
        val attachment = media.encodeForVision(item, indexing = true) ?: return GalleryNotice.READ_FAILED
        if (!ready(review, one)) return GalleryNotice.STALE
        val request = BrainRequest(
            turns = listOf(
                ChatTurn(ChatRole.SYSTEM, Persona.GALLERY_INDEX_SYSTEM_PROMPT),
                ChatTurn(ChatRole.USER, "请按要求描述所附画面。", images = listOf(attachment))
            ),
            purpose = BrainPurpose.GALLERY_INDEX,
            approvedVision = review.target
        )
        val raw = router.complete(request).getOrNull() ?: return GalleryNotice.INDEX_FAILED
        val json = JsonExtractor.extractFirstObject(raw) ?: return GalleryNotice.INDEX_FAILED
        val parsed = runCatching { CoreJson.decodeFromString(GalleryIndexPayload.serializer(), json) }
            .getOrNull()?.takeIf { it.caption.isNotBlank() } ?: return GalleryNotice.INDEX_FAILED
        if (!ready(review, one)) return GalleryNotice.STALE
        if (index.index.value.current(item) != null) return GalleryNotice.INDEX_CURRENT
        val entry = MediaVisionEntry(
            mediaId = item.id,
            mediaKind = item.kind,
            modifiedSec = item.dateModifiedSec,
            mediaSize = item.sizeBytes,
            caption = parsed.caption.trim().takeWellFormed(36),
            tags = parsed.tags.asSequence()
                .map { it.trim().takeWellFormed(16) }
                .filter { it.isNotBlank() }
                .distinctBy { it.lowercase() }
                .take(6)
                .toList(),
            mood = parsed.mood.trim().takeWellFormed(12)
        )
        currentCoroutineContext().ensureActive()
        return if (index.put(entry)) null else GalleryNotice.WRITE_FAILED
    }
}

internal fun galleryReply(
    task: GalleryAction,
    raw: String,
    saveDraft: (GalleryStoryDraft) -> Unit
): PostReplyOutcome {
    val storySource = if (task == GalleryAction.STORY) NON_STORY_BLOCKS.replace(raw, "") else ""
    val story = if (task == GalleryAction.STORY) STORY.find(storySource) else null
    val body = story?.groupValues?.get(2)?.trim().orEmpty()
    if (body.isNotEmpty()) {
        val title = story?.groupValues?.get(1)?.trim().orEmpty()
            .takeWellFormed(64)
            .ifBlank { "相册回忆随记" }
        saveDraft(GalleryStoryDraft(UUID.randomUUID().toString(), title, body))
        // The text remains available in this session after the user dismisses the draft.
        return PostReplyOutcome("$title\n\n$body")
    }
    val clean = cleanForDisplay(raw).trim()
    return PostReplyOutcome(clean.ifBlank { "没有收到可显示的内容，请检查视觉模型。" })
}

private fun cleanForDisplay(raw: String): String =
    ACTION_TAG.replace(ALL_ACTION_BLOCKS.replace(raw, ""), "")

// Truncate on code-point boundaries and replace unpaired surrogates so output stays valid UTF-16.
private fun String.takeWellFormed(maxCodeUnits: Int): String {
    if (maxCodeUnits <= 0) return ""
    val out = StringBuilder(minOf(length, maxCodeUnits))
    var i = 0
    while (i < length) {
        val c = this[i]
        when {
            c.isHighSurrogate() && i + 1 < length && this[i + 1].isLowSurrogate() -> {
                if (out.length + 2 > maxCodeUnits) break
                out.append(c).append(this[i + 1])
                i += 2
            }
            c.isHighSurrogate() || c.isLowSurrogate() -> {
                if (out.length + 1 > maxCodeUnits) break
                out.append('\uFFFD')
                i++
            }
            else -> {
                if (out.length + 1 > maxCodeUnits) break
                out.append(c)
                i++
            }
        }
    }
    return out.toString()
}

private val NON_STORY_BLOCKS = Regex(
    "<world_action(?:\\s+[^>]*)?>[\\s\\S]*?</world_action\\s*>" +
        "|<note_draft(?:\\s+[^>]*)?>[\\s\\S]*?</note_draft\\s*>" +
        "|<gallery_filter(?:\\s+[^>]*)?>[\\s\\S]*?</gallery_filter\\s*>",
    RegexOption.IGNORE_CASE
)

private val ALL_ACTION_BLOCKS = Regex(
    "<world_action(?:\\s+[^>]*)?>[\\s\\S]*?</world_action\\s*>" +
        "|<note_draft(?:\\s+[^>]*)?>[\\s\\S]*?</note_draft\\s*>" +
        "|<gallery_filter(?:\\s+[^>]*)?>[\\s\\S]*?</gallery_filter\\s*>" +
        "|<memory_story(?:\\s+[^>]*)?>[\\s\\S]*?</memory_story\\s*>",
    RegexOption.IGNORE_CASE
)

private val ACTION_TAG = Regex(
    "</?(?:world_action|note_draft|gallery_filter|memory_story)(?:\\s[^>]*)?\\s*>",
    RegexOption.IGNORE_CASE
)

private val STORY = Regex(
    """<memory_story(?:\s+title="([^"]*)")?\s*>([\s\S]*?)</memory_story>""",
    RegexOption.IGNORE_CASE
)
