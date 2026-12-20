// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.gallery

import io.sunaro.app.core.brain.ActionTagMask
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
        if (!ready(review, one) || index.index.value.current(item) != null) return GalleryNotice.STALE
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
        val entry = MediaVisionEntry(
            mediaId = item.id,
            mediaKind = item.kind,
            modifiedSec = item.dateModifiedSec,
            mediaSize = item.sizeBytes,
            caption = parsed.caption.trim().take(36),
            tags = parsed.tags.map { it.trim().take(16) }.filter(String::isNotBlank).distinct().take(6),
            mood = parsed.mood.trim().take(12)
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
    val clean = ActionTagMask.maskForDisplay(raw).trim()
    val story = if (task == GalleryAction.STORY) STORY.find(raw) else null
    val body = story?.groupValues?.get(2)?.trim().orEmpty()
    if (body.isNotEmpty()) {
        val title = story?.groupValues?.get(1)?.trim()?.take(64).orEmpty().ifBlank { "相册回忆随记" }
        saveDraft(GalleryStoryDraft(UUID.randomUUID().toString(), title, body))
        // The text remains available in this session after the user dismisses the draft.
        return PostReplyOutcome("$title\n\n$body")
    }
    return PostReplyOutcome(clean.ifBlank { "没有收到可显示的内容，请检查视觉模型。" })
}

private val STORY = Regex("""<memory_story(?:\s+title="([^"]*)")?>([\s\S]*?)</memory_story>""", RegexOption.IGNORE_CASE)
