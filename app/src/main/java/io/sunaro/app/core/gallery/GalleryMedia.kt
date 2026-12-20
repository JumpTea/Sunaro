// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.gallery

import io.sunaro.app.core.vision.VisualSignature
import io.sunaro.app.core.brain.ImageAttachment
import kotlinx.coroutines.flow.StateFlow

interface GalleryMedia {
    val items: StateFlow<List<MediaItem>>
    suspend fun isCurrent(item: MediaItem): Boolean
    suspend fun encodeForVision(item: MediaItem, indexing: Boolean): ImageAttachment?
    suspend fun signature(item: MediaItem): VisualSignature?
}

data class GalleryAccess(
    val images: Boolean,
    val videos: Boolean,
    val partial: Boolean
) {
    val any get() = images || videos || partial
    val full get() = images && videos
    fun allows(kind: MediaKind) = partial || if (kind == MediaKind.IMAGE) images else videos
}
