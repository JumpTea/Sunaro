// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.gallery.GalleryAccess
import io.sunaro.app.core.gallery.GalleryFilterState
import io.sunaro.app.core.gallery.MediaItem
import io.sunaro.app.core.gallery.MediaKind
import io.sunaro.app.ui.gallery.GalleryWindow
import io.sunaro.app.ui.gallery.reviewIsVisible
import io.sunaro.app.ui.gallery.visibleGalleryItems
import org.junit.Assert.*
import org.junit.Test

class GalleryPresentationTest {
    private val photos = GalleryAccess(images = true, videos = false, partial = false)
    private val partial = GalleryAccess(images = false, videos = false, partial = true)
    private val image = MediaItem(1, "content://media/images/1", "pic.jpg", "New", "image/jpeg", MediaKind.IMAGE, 12)
    private val video = MediaItem(2, "content://media/video/2", "clip.mp4", "Old", "video/mp4", MediaKind.VIDEO, 10)
    private val items = listOf(image, video)

    @Test fun resumeAndPermissionCallbackInEitherOrderRevealOnlyOneFreshWindow() {
        val started = GalleryWindow().resume()
        assertTrue(started.visible)
        val pending = started.request()
        assertFalse(pending.visible)
        assertTrue(pending.returned().visible)
        val paused = pending.pause()
        assertFalse(paused.visible)
        assertFalse(paused.returned().visible)
        assertFalse(paused.resume().visible)
        assertEquals(started, paused.returned().resume())
        assertEquals(started, paused.resume().returned())
    }

    @Test fun categoryFiltersNeverExpandCurrentPermissionOrLocalMatches() {
        val filter = GalleryFilterState(aiMatchedIds = setOf(video.id))
        assertTrue(visibleGalleryItems(items, photos, filter).isEmpty())
        assertEquals(listOf(image), visibleGalleryItems(items, photos, GalleryFilterState()))
        assertEquals(listOf(video), visibleGalleryItems(items, partial, filter))
        assertTrue(visibleGalleryItems(items, partial, filter.copy(kind = MediaKind.IMAGE)).isEmpty())
        assertTrue(visibleGalleryItems(items, partial, filter.copy(bucket = image.bucketName)).isEmpty())
        assertTrue(visibleGalleryItems(listOf(image), partial, filter).isEmpty())
    }

    @Test fun samePermissionFlagCannotRestoreRemovedOrReplacedSelections() {
        assertTrue(reviewIsVisible("a", "a", items, items, partial))
        assertFalse(reviewIsVisible("a", "b", items, items, partial))
        assertFalse(reviewIsVisible("a", "a", emptyList(), items, partial))
        assertFalse(reviewIsVisible("a", "a", items, items, photos))
        assertFalse(reviewIsVisible("a", "a", items, listOf(image), partial))
        assertFalse(reviewIsVisible("a", "a", items, listOf(image, video.copy(dateModifiedSec = 15)), partial))
        assertFalse(reviewIsVisible("a", "a", items, items, GalleryAccess(false, false, false)))
    }
}
