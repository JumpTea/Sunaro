// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.gallery

import io.sunaro.app.uiString
import android.Manifest
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.gallery.GalleryAccess
import io.sunaro.app.core.gallery.GalleryFilterState
import io.sunaro.app.core.gallery.GallerySemanticRecall
import io.sunaro.app.core.gallery.MediaItem
import io.sunaro.app.core.gallery.MediaKind
import io.sunaro.app.ui.components.ChromeIconButton
import io.sunaro.app.ui.components.cardSurface
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.clearGalleryAiFilter
import io.sunaro.app.ui.shell.galleryFailed
import io.sunaro.app.ui.shell.galleryFilter
import io.sunaro.app.ui.shell.galleryItems
import io.sunaro.app.ui.shell.galleryLoading
import io.sunaro.app.ui.shell.gallerySelectedIds
import io.sunaro.app.ui.shell.galleryVisionIndex
import io.sunaro.app.ui.shell.setGalleryBucketFilter
import io.sunaro.app.ui.shell.setGalleryKindFilter
import io.sunaro.app.ui.shell.toggleGallerySelect
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.rememberActionHaptic

internal fun requiredMediaPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= 34 -> arrayOf(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
    )
    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

@Composable
internal fun GalleryAccessCard(
    denied: Boolean,
    request: () -> Unit,
    openSettings: () -> Unit,
    onBack: () -> Unit
) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp)
            .cardSurface(SunaroRadius.Lg).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(stringResource(if (denied) R.string.gallery_scope_denied else R.string.gallery_perm_title),
            Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(if (denied) R.string.gallery_scope_help else R.string.gallery_perm_desc),
            style = MaterialTheme.typography.bodyMedium, color = LocalSunaroVisuals.current.muted
        )
        if (denied && Build.VERSION.SDK_INT >= 34)
            Text(stringResource(R.string.gallery_scope_select), style = MaterialTheme.typography.bodySmall)
        if (denied) PillButton(stringResource(R.string.gallery_app_settings), openSettings,
            Modifier.fillMaxWidth(), emphasized = true, haptic = true)
        PillButton(stringResource(if (denied) R.string.gallery_scope_try_again else R.string.gallery_perm_btn),
            request, Modifier.fillMaxWidth(), emphasized = !denied, haptic = true)
        PillButton(stringResource(R.string.gallery_perm_skip), onBack, Modifier.fillMaxWidth(), haptic = true)
    }
}

@Composable
internal fun GalleryLibrary(
    vm: SunaroViewModel,
    access: GalleryAccess,
    reselect: () -> Unit,
    refresh: () -> Unit,
    busy: Boolean,
    query: String,
    matches: List<MediaItem>?,
    clearSearch: () -> Unit,
    onPreview: (MediaItem) -> Unit
) {
    val media by vm.galleryItems.collectAsStateWithLifecycle()
    val loading by vm.galleryLoading.collectAsStateWithLifecycle()
    val failed by vm.galleryFailed.collectAsStateWithLifecycle()
    val selectedIds by vm.gallerySelectedIds.collectAsStateWithLifecycle()
    val filters by vm.galleryFilter.collectAsStateWithLifecycle()
    val searching = query.isNotBlank()
    val filter = if (searching) GalleryFilterState(kind = filters.kind, bucket = filters.bucket) else filters
    val index by vm.galleryVisionIndex.collectAsStateWithLifecycle()
    val buckets = remember(media, access) {
        media.asSequence().filter { access.allows(it.kind) }
            .map { it.bucketName }.filter { it.isNotBlank() }.distinct().toList()
    }
    val candidates = if (searching) matches.orEmpty() else media
    val visible = remember(candidates, access, filter) { visibleGalleryItems(candidates, access, filter) }
    val cards = remember(visible, searching, filter.duplicates) {
        if (searching || filter.duplicates) emptyList() else GallerySemanticRecall.buildRecallCards(visible)
    }
    var recallId by remember(cards) { mutableStateOf<String?>(null) }
    val recall = cards.firstOrNull { it.id == recallId }
    val filtered = remember(visible, recall) {
        if (recall == null) visible else {
            val ids = recall.itemIds.toSet()
            visible.filter { it.id in ids }
        }
    }
    val today = stringResource(R.string.gallery_date_today)
    val yesterday = stringResource(R.string.gallery_date_yesterday)
    val groupLabel = stringResource(R.string.gallery_similar_group)
    val partialLabel = stringResource(R.string.gallery_scope_partial_group)
    val sections = remember(filtered, filter, query, today, yesterday, groupLabel, partialLabel) {
        if (searching) listOf(GalleryDateSection("search", uiString(R.string.ui_gallery_library_by_relevance), filtered))
        else if (!filter.duplicates) groupMediaByDay(filtered, today, yesterday)
        else {
            val byId = filtered.associateBy { it.id }
            filter.clusters.mapIndexedNotNull { index, ids ->
                val members = ids.mapNotNull(byId::get)
                if (members.isEmpty()) null else GalleryDateSection(
                    "cluster_$index", if (members.size < ids.size) partialLabel.format(index + 1, ids.size)
                        else groupLabel.format(index + 1), members
                )
            }
        }
    }
    val thumbnails = rememberGalleryThumbnails()
    val grid = rememberLazyGridState()
    val tabs = rememberLazyListState()
    val narrowed = filter.kind != null || filter.bucket != null
    val hidden = remember(filtered, selectedIds) { selectedIds.count { id -> filtered.none { it.id == id } } }
    val tap = rememberActionHaptic()
    LaunchedEffect(filter, query, recallId) {
        grid.scrollToItem(0)
        if (!narrowed) tabs.scrollToItem(0)
    }
    fun clearCategory() {
        vm.setGalleryKindFilter(null)
        vm.setGalleryBucketFilter(null)
    }
    val reset = {
        clearSearch()
        recallId = null
        clearCategory()
        vm.clearGalleryAiFilter()
    }

    Column(Modifier.fillMaxSize()) {
        LazyRow(
            state = tabs,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!access.full) item {
                PillButton(stringResource(R.string.gallery_reselect), reselect, enabled = !busy, haptic = true)
            }
            item {
                val all = !searching && recall == null && filter == GalleryFilterState()
                PillButton(stringResource(R.string.gallery_filter_all), reset, Modifier.semantics { this.selected = all },
                    emphasized = all, haptic = !all)
            }
            items(MediaKind.entries.filter(access::allows)) { kind ->
                PillButton(
                    stringResource(if (kind == MediaKind.IMAGE) R.string.gallery_filter_images else R.string.gallery_filter_videos),
                    onClick = { vm.setGalleryKindFilter(if (filter.kind == kind) null else kind) },
                    modifier = Modifier.semantics { this.selected = filter.kind == kind },
                    emphasized = filter.kind == kind, haptic = true
                )
            }
            items(buckets) { bucket ->
                PillButton(
                    bucket.take(32), { vm.setGalleryBucketFilter(if (filter.bucket == bucket) null else bucket) },
                    modifier = Modifier.semantics { this.selected = filter.bucket == bucket },
                    emphasized = filter.bucket == bucket, haptic = true
                )
            }
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(100.dp),
            state = grid,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (cards.isNotEmpty()) item(key = "recall", span = { GridItemSpan(maxLineSpan) }) {
                GalleryRecallStrip(cards, visible, thumbnails, recall) { recallId = it?.id }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val scope = stringResource(when {
                            access.full -> R.string.gallery_local_scope
                            access.partial -> R.string.gallery_local_part
                            access.images -> R.string.gallery_scope_images
                            else -> R.string.gallery_scope_videos
                        }, media.size)
                        Text(if (searching) uiString(R.string.ui_gallery_library_local_search, query) else filter.aiSummary ?: scope,
                            maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyMedium)
                        if ((searching || filter.aiSummary != null) && !access.full)
                            Text(scope, style = MaterialTheme.typography.bodySmall)
                        if (narrowed || recall != null) Text(stringResource(R.string.gallery_scope_visible, filtered.size),
                            style = MaterialTheme.typography.labelLarge)
                        if (hidden > 0) Text(stringResource(R.string.gallery_scope_hidden, hidden),
                            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
                        if (filter.duplicates && filtered.isNotEmpty())
                            Text(stringResource(R.string.gallery_scan_hint), style = MaterialTheme.typography.bodySmall)
                        if (filtered.isNotEmpty() && !filter.duplicates)
                            Text(stringResource(R.string.gallery_select_hint), style = MaterialTheme.typography.bodySmall)
                    }
                    if (searching || filter.aiSummary != null && filtered.isNotEmpty()) {
                        ChromeIconButton(SunaroIcons.Close, stringResource(R.string.gallery_clear_filters),
                            { tap(); if (searching) clearSearch() else reset() }, size = 48.dp)
                    }
                }
            }
            val canRestore = narrowed && !filter.aiMatchedIds.isNullOrEmpty()
            if (canRestore && filtered.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                PillButton(stringResource(R.string.gallery_scope_restore), ::clearCategory, haptic = true)
            }
            if (filtered.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    GalleryEmpty(
                        loading = loading || searching && matches == null, failed = failed, noMedia = media.isEmpty(),
                        duplicates = filter.duplicates, refresh = refresh, restore = canRestore,
                        reset = if (canRestore) ::clearCategory else reset
                    )
                }
            } else {
                sections.forEach { section ->
                    item(key = "day_${section.key}", span = { GridItemSpan(maxLineSpan) }) {
                        GalleryDateHeader(label = section.label, count = section.items.size)
                    }
                    items(section.items, key = { it.contentUri }) { item ->
                        GalleryGridTile(
                            thumbnails = thumbnails, item = item, selected = item.id in selectedIds, indexed = index.current(item) != null,
                            selectionEnabled = !busy,
                            onPreview = { onPreview(item) }, onToggleSelect = { vm.toggleGallerySelect(item.id) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GalleryEmpty(
    loading: Boolean, failed: Boolean, noMedia: Boolean, duplicates: Boolean,
    refresh: () -> Unit, restore: Boolean, reset: () -> Unit
) {
    val title = when {
        loading -> R.string.gallery_loading
        failed -> R.string.gallery_access_failed
        noMedia -> R.string.gallery_empty
        restore -> R.string.gallery_scope_excluded
        duplicates -> R.string.gallery_scan_empty
        else -> R.string.gallery_no_match
    }
    val hint = when {
        loading || failed || restore -> null
        noMedia -> R.string.gallery_empty_hint
        duplicates -> R.string.gallery_scan_hint
        else -> R.string.gallery_no_match_hint
    }
    Column(
        Modifier.fillMaxWidth().padding(vertical = 12.dp).cardSurface(SunaroRadius.Lg).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
        hint?.let { Text(stringResource(it), style = MaterialTheme.typography.bodyMedium, color = LocalSunaroVisuals.current.muted) }
        if (!loading) {
            if (noMedia || failed) PillButton(stringResource(R.string.gallery_refresh), refresh, haptic = true)
            else PillButton(stringResource(if (restore) R.string.gallery_scope_restore
                else R.string.gallery_clear_filters), reset, haptic = true)
        }
    }
}
