// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.gallery

import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Local semantic index persistence for Smart Gallery media items.
 */
class GalleryIndexStore(private val store: JsonStore) {

    private val lock = Any()
    private val _index = MutableStateFlow(
        try {
            store.readOrDefault(STORE_NAME, MediaVisionIndex.serializer()) { MediaVisionIndex() }
        } catch (_: StackOverflowError) {
            // Deeply nested corrupt JSON must not crash gallery startup; fall back to an empty index.
            MediaVisionIndex()
        }
    )
    val index: StateFlow<MediaVisionIndex> = _index.asStateFlow()

    fun get(mediaId: Long): MediaVisionEntry? = _index.value.entries[mediaId]

    fun put(entry: MediaVisionEntry): Boolean = synchronized(lock) {
        val merged = _index.value.entries + (entry.mediaId to entry)
        val bounded = if (merged.size > MAX_ENTRIES) {
            merged.entries
                .withIndex()
                .sortedWith { a, b ->
                    val byTime = b.value.value.indexedAt.compareTo(a.value.value.indexedAt)
                    if (byTime != 0) {
                        byTime
                    } else {
                        val aIsEntry = a.value.key == entry.mediaId
                        val bIsEntry = b.value.key == entry.mediaId
                        when {
                            aIsEntry && !bIsEntry -> -1
                            bIsEntry && !aIsEntry -> 1
                            else -> a.index.compareTo(b.index)
                        }
                    }
                }
                .take(MAX_ENTRIES)
                .associate { it.value.key to it.value.value }
        } else {
            merged
        }
        // Never report success when capacity eviction would silently drop the entry just written.
        if (entry.mediaId !in bounded) return false
        val next = _index.value.copy(entries = bounded)
        commit(next)
    }

    fun clear() = synchronized(lock) {
        val empty = MediaVisionIndex()
        commit(empty)
    }

    private fun commit(next: MediaVisionIndex): Boolean {
        if (!store.write(STORE_NAME, MediaVisionIndex.serializer(), next)) return false
        _index.value = next
        return true
    }

    companion object {
        private const val STORE_NAME = "gallery_vision_index"
        private const val MAX_ENTRIES = 1000
    }
}
