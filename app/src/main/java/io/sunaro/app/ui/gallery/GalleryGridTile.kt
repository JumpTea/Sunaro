// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.size.Precision
import io.sunaro.app.R
import io.sunaro.app.core.gallery.MediaItem
import io.sunaro.app.core.gallery.MediaKind
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.rememberActionHaptic
import java.util.Locale

@Composable
internal fun mediaLabel(item: MediaItem): String {
    val kind = stringResource(
        if (item.kind == MediaKind.VIDEO) R.string.gallery_filter_videos else R.string.gallery_filter_images
    )
    return stringResource(R.string.gallery_scope_kind_name, kind,
        item.displayName.ifBlank { stringResource(R.string.gallery_scope_untitled) })
}

// A grid owns only its own decoded thumbnails. Never clear another screen's cache.
@Composable
internal fun rememberGalleryThumbnails(): ImageLoader {
    val app = LocalContext.current.applicationContext
    val loader = remember(app) {
        ImageLoader.Builder(app)
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizeBytes(8L * 1024 * 1024)
                    .weakReferencesEnabled(false)
                    .build()
            }
            .diskCache(null)
            .build()
    }
    DisposableEffect(loader) { onDispose { loader.shutdown() } }
    return loader
}

@Composable
internal fun galleryThumbnailRequest(item: MediaItem): ImageRequest {
    val context = LocalContext.current
    val edgePx = with(LocalDensity.current) { 112.dp.roundToPx().coerceAtMost(224) }
    return remember(context, item, edgePx) {
        ImageRequest.Builder(context)
            .data(item.contentUri)
            .memoryCacheKey("${item.contentUri}:${item.dateModifiedSec}:${item.sizeBytes}")
            .size(edgePx)
            .allowHardware(false)
            .precision(Precision.EXACT)
            .build()
    }
}

@Composable
internal fun GalleryGridTile(
    thumbnails: ImageLoader,
    item: MediaItem,
    selected: Boolean,
    indexed: Boolean,
    selectionEnabled: Boolean,
    onPreview: () -> Unit,
    onToggleSelect: () -> Unit
) {
    val visuals = LocalSunaroVisuals.current
    val tap = rememberActionHaptic()
    val toggle: () -> Unit = {
        if (selectionEnabled) {
            tap()
            onToggleSelect()
        }
    }
    val shape = SunaroRadius.Sm
    val label = mediaLabel(item)
    val colors = MaterialTheme.colorScheme
    var failed by remember(item) { mutableStateOf(false) }
    // Keep the center outside the 48 dp selection target. Bound the decode even on high-density screens.
    val thumbRequest = galleryThumbnailRequest(item)

    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
            .then(
                if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, shape)
                else Modifier
            )
            .combinedClickable(
                onClick = { tap(); onPreview() },
                onClickLabel = stringResource(R.string.gallery_scope_preview),
                role = Role.Button,
                onLongClickLabel = stringResource(if (selected) R.string.gallery_remove_selection else R.string.gallery_select_btn),
                hapticFeedbackEnabled = false,
                onLongClick = toggle.takeIf { selectionEnabled }
            )
    ) {
        AsyncImage(
            model = thumbRequest,
            imageLoader = thumbnails,
            contentDescription = label,
            onSuccess = { failed = false },
            onError = { failed = true },
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )

        if (failed) SunaroIcon(
            if (item.kind == MediaKind.VIDEO) SunaroIcons.Camera else SunaroIcons.Photo,
            stringResource(R.string.gallery_scope_thumbnail_failed), Modifier.align(Alignment.Center),
            tint = colors.onSurfaceVariant, size = SunaroSpace.xxl
        )
        val selectionLabel = stringResource(
            if (selected) R.string.gallery_unselect_cd else R.string.gallery_select_cd, label
        )
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .size(48.dp)
                .semantics {
                    contentDescription = selectionLabel
                }
                .toggleable(selected, enabled = selectionEnabled, role = Role.Checkbox) { toggle() }
                .padding(12.dp)
                .clip(CircleShape)
                .background(
                    if (selected) colors.primary else colors.scrim.copy(alpha = 0.45f)
                )
                .border(
                    width = 1.25.dp,
                    color = if (selected) colors.onPrimary else if (visuals.isDark) visuals.materials.ink else visuals.materials.onInk,
                    shape = CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            if (selected) {
                SunaroIcon(SunaroIcons.Check, null, tint = colors.onPrimary, size = SunaroSpace.lg)
            }
        }

        if (indexed) {
            val status = stringResource(R.string.gallery_scope_indexed)
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .semantics { contentDescription = status }
                    .padding(7.dp)
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(visuals.comfortTint)
            )
        }

        if (item.kind == MediaKind.VIDEO) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp)
                    .clip(SunaroRadius.Xs)
                    .background(MaterialTheme.colorScheme.background.copy(alpha = 0.68f))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = formatDuration(item.durationMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
        }
    }
}

private fun formatDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val m = totalSec / 60L
    val s = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", m, s)
}
