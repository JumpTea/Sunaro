// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.gallery

import io.sunaro.app.uiString
import io.sunaro.app.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import io.sunaro.app.core.gallery.GalleryRecallCard
import io.sunaro.app.core.gallery.MediaItem
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroRadius

@Composable
internal fun GalleryRecallStrip(
    cards: List<GalleryRecallCard>, visible: List<MediaItem>, thumbnails: ImageLoader,
    active: GalleryRecallCard?, onChoose: (GalleryRecallCard?) -> Unit
) {
    var expanded by remember { mutableStateOf(true) }
    val covers = remember(visible) { visible.associateBy { it.id } }
    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton({ expanded = !expanded }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                Text(stringResource(R.string.ui_gallery_recall_strip_device), style = MaterialTheme.typography.titleSmall)
                SunaroIcon(if (expanded) SunaroIcons.ChevronDown else SunaroIcons.ChevronRight,
                    if (expanded) uiString(R.string.ui_gallery_recall_strip_collapse) else uiString(R.string.ui_gallery_recall_strip_expand), size = 18.dp)
            }
            if (active != null) {
                Text(active.title, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                TextButton({ onChoose(null) }) { Text(stringResource(R.string.ui_gallery_recall_strip_clear)) }
            }
        }
        if (expanded) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(cards, key = { it.id }) { card ->
                val chosen = card.id == active?.id
                val colors = MaterialTheme.colorScheme
                Surface(
                    onClick = { onChoose(if (chosen) null else card) },
                    modifier = Modifier.width(190.dp).semantics { selected = chosen },
                    color = if (chosen) colors.primaryContainer else colors.surfaceContainer,
                    shape = SunaroRadius.Md
                ) {
                    Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        covers[card.coverItemId]?.let { item ->
                            AsyncImage(model = galleryThumbnailRequest(item), imageLoader = thumbnails,
                                contentDescription = null, contentScale = ContentScale.Crop,
                                modifier = Modifier.size(46.dp).clip(SunaroRadius.Sm))
                        }
                        Column {
                            Text(card.title.substringAfter(" · "), style = MaterialTheme.typography.labelLarge,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(card.title.substringBefore(" · ") + " · " + card.itemIds.size + uiString(R.string.ui_gallery_recall_strip_items),
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}
