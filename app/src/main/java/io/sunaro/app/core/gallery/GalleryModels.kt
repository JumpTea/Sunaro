// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.gallery

import io.sunaro.app.core.brain.VisionTarget
import kotlinx.serialization.Serializable

enum class MediaKind {
    IMAGE,
    VIDEO
}

data class MediaItem(
    val id: Long,
    val contentUri: String,
    val displayName: String,
    val bucketName: String,
    val mimeType: String,
    val kind: MediaKind,
    val dateModifiedSec: Long,
    val durationMs: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val orientationDeg: Int = 0,
    val sizeBytes: Long = 0L
)

@Serializable
data class MediaVisionEntry(
    val mediaId: Long,
    val caption: String = "",
    val tags: List<String> = emptyList(),
    val mood: String = "",
    val indexedAt: Long = System.currentTimeMillis(),
    val mediaKind: MediaKind? = null,
    val modifiedSec: Long? = null,
    val mediaSize: Long? = null
)

@Serializable
data class MediaVisionIndex(
    val entries: Map<Long, MediaVisionEntry> = emptyMap(),
    val schema: Int = 2
) {
    fun current(item: MediaItem): MediaVisionEntry? = entries[item.id]?.takeIf {
        it.mediaId == item.id && it.mediaKind == item.kind &&
            it.modifiedSec == item.dateModifiedSec && it.mediaSize == item.sizeBytes
    }
}

data class GalleryFilterState(
    val kind: MediaKind? = null,
    val bucket: String? = null,
    val aiMatchedIds: Set<Long>? = null,
    val aiSummary: String? = null,
    val duplicates: Boolean = false,
    val clusters: List<List<Long>> = emptyList()
)

data class IndexingProgress(
    val running: Boolean = false,
    val completed: Int = 0,
    val total: Int = 0
)

data class GalleryStoryDraft(
    val id: String,
    val title: String,
    val content: String,
    val createdAt: Long = System.currentTimeMillis()
)

/** Exists only while the user is reviewing this exact set. Never persisted or logged. */
class GalleryReview internal constructor(
    val sessionId: String,
    val prompt: String,
    val items: List<MediaItem>,
    val target: VisionTarget,
    val task: GallerySkillResult,
    val preferences: List<String>?
)

enum class GalleryNotice {
    PICK_MEDIA, LIMIT_SELECTED, LIMIT_CHAT, MODEL_NEEDED, STALE, READ_FAILED,
    INDEX_CURRENT, INDEX_STOPPED, INDEX_FAILED, WRITE_FAILED, INDEX_COMPLETE, SAVE_FAILED
}

data class GallerySummary(
    val result: GallerySkillResult,
    val count: Int = result.localMatchedIds?.size ?: 0
)
