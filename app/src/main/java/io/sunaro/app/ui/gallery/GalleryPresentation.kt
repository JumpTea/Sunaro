// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.gallery

import io.sunaro.app.core.gallery.GalleryAccess
import io.sunaro.app.core.gallery.GalleryFilterState
import io.sunaro.app.core.gallery.MediaItem

/** The permission result may arrive before or after ON_RESUME, including a same-scope reselection. */
internal data class GalleryWindow(val foreground: Boolean = false, val requesting: Boolean = false) {
    val visible get() = foreground && !requesting
    fun resume() = copy(foreground = true)
    fun pause() = copy(foreground = false)
    fun request() = copy(requesting = true)
    fun returned() = copy(requesting = false)
}

internal fun visibleGalleryItems(
    media: List<MediaItem>, access: GalleryAccess, filter: GalleryFilterState
) = media.filter { item ->
    access.allows(item.kind) &&
        (filter.kind == null || filter.kind == item.kind) &&
        (filter.bucket == null || filter.bucket == item.bucketName) &&
        filter.aiMatchedIds?.contains(item.id) != false
}

internal fun reviewIsVisible(
    sessionId: String,
    activeSessionId: String,
    items: List<MediaItem>,
    current: List<MediaItem>,
    access: GalleryAccess
): Boolean = sessionId == activeSessionId && items.isNotEmpty() &&
    items.all { item -> access.allows(item.kind) && item in current }
