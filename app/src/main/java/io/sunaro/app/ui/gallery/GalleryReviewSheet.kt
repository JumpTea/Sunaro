// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.gallery

import android.media.MediaMetadataRetriever
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.video.videoFrameMillis
import coil3.video.videoFrameOption
import io.sunaro.app.R
import io.sunaro.app.core.gallery.GalleryAction
import io.sunaro.app.core.gallery.GalleryReview
import io.sunaro.app.core.gallery.MediaKind
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.theme.LocalSunaroVisuals

@Composable
internal fun GalleryReviewSheet(
    review: GalleryReview,
    onDismiss: () -> Unit,
    onConfirm: (Boolean) -> Unit
) {
    val isIndex = review.task.action == GalleryAction.INDEX
    val count = review.items.size
    val videos = review.items.count { it.kind == MediaKind.VIDEO }
    var share by remember(review) { mutableStateOf(false) }
    var previewed by remember(review) { mutableStateOf(emptySet<Int>()) }
    var failed by remember(review) { mutableStateOf(false) }
    val visuals = LocalSunaroVisuals.current
    val context = LocalContext.current
    SunaroSheet(
        title = stringResource(if (isIndex) R.string.gallery_review_index else R.string.gallery_review_title),
        onDismiss = onDismiss
    ) {
        Text(
            stringResource(
                if (review.target.isAccount) R.string.gallery_review_account else R.string.gallery_review_recipient,
                review.target.origin, review.target.model
            ),
            style = MaterialTheme.typography.titleSmall
        )
        Text(
            if (isIndex) stringResource(R.string.gallery_review_many, count)
            else stringResource(R.string.gallery_review_single),
            style = MaterialTheme.typography.bodyMedium
        )
        Text(
            stringResource(R.string.gallery_review_count, count - videos, videos),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            review.items.forEachIndexed { index, item ->
                val request = remember(review, item) {
                    ImageRequest.Builder(context).data(item.contentUri)
                        .size(320)
                        .diskCachePolicy(CachePolicy.DISABLED)
                        .memoryCachePolicy(CachePolicy.DISABLED)
                        .apply {
                            if (item.kind == MediaKind.VIDEO) {
                                videoFrameMillis(item.durationMs.coerceAtLeast(0) / 2)
                                videoFrameOption(MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                            }
                        }.build()
                }
                Box(
                    Modifier.size(if (count == 1) 144.dp else 76.dp)
                        .clip(visuals.shapes.card).background(MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    AsyncImage(
                        model = request,
                        contentDescription = stringResource(R.string.gallery_review_thumb, index + 1) +
                            " · " + mediaLabel(item),
                        modifier = Modifier.matchParentSize(),
                        contentScale = ContentScale.Fit,
                        onSuccess = { previewed = previewed + index },
                        onError = { failed = true }
                    )
                }
            }
        }
        if (failed || previewed.size < count) Text(
            stringResource(if (failed) R.string.gallery_decode_failed else R.string.gallery_scope_review_loading),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium,
            color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
        )
        if (review.prompt.isNotEmpty()) Text(review.prompt, style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.gallery_review_omit), style = MaterialTheme.typography.bodySmall, color = visuals.muted)
        if (isIndex || review.preferences == null) {
            Text(
                stringResource(if (isIndex) R.string.gallery_review_index_private else R.string.gallery_review_memory_off),
                style = MaterialTheme.typography.bodySmall, color = visuals.muted
            )
        } else {
            Row(
                Modifier.fillMaxWidth().toggleable(share, role = Role.Checkbox) { share = it },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Checkbox(checked = share, onCheckedChange = null)
                Text(stringResource(R.string.gallery_review_share), style = MaterialTheme.typography.titleSmall)
            }
            if (share) {
                Text(
                    stringResource(if (review.preferences.isEmpty()) R.string.gallery_review_no_memory else R.string.gallery_review_memory),
                    style = MaterialTheme.typography.bodySmall
                )
                review.preferences.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
            }
        }
        PillButton(
            text = stringResource(R.string.gallery_review_confirm, count), emphasized = true,
            enabled = !failed && count > 0 && previewed.size == count, haptic = true, onClick = { onConfirm(share) },
            modifier = Modifier.fillMaxWidth()
        )
        PillButton(stringResource(R.string.action_cancel), onDismiss, modifier = Modifier.fillMaxWidth())
    }
}
