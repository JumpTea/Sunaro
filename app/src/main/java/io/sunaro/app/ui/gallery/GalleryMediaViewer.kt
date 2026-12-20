// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.gallery

import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import io.sunaro.app.R
import io.sunaro.app.core.gallery.MediaItem
import io.sunaro.app.core.gallery.MediaKind
import io.sunaro.app.core.gallery.MediaVisionEntry
import io.sunaro.app.ui.components.ChromeIconButton
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import io.sunaro.app.ui.theme.SunaroSpace
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun GalleryMediaViewer(
    item: MediaItem,
    visionEntry: MediaVisionEntry?,
    selected: Boolean,
    enabled: Boolean,
    onToggleSelect: () -> Unit,
    onAskAbout: () -> Unit,
    onDismiss: () -> Unit
) {
    val visuals = LocalSunaroVisuals.current
    val context = LocalContext.current
    val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        .format(Date(item.dateModifiedSec * 1000L))
    val label = mediaLabel(item)
    var failed by remember(item) { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
                .padding(SunaroSpace.md)
        ) {
            val maxDetailsHeight = maxHeight * .32f
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ChromeIconButton(SunaroIcons.Close, stringResource(R.string.gallery_viewer_close), onDismiss)
                    PillButton(
                        text = if (selected) stringResource(R.string.gallery_remove_selection) else stringResource(R.string.gallery_select_btn),
                        emphasized = selected,
                        enabled = enabled,
                        haptic = true,
                        onClick = onToggleSelect
                    )
                }

                if (failed) {
                    Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                        contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.gallery_scope_preview_failed),
                            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.bodyMedium)
                    }
                } else if (item.kind == MediaKind.VIDEO) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .clip(visuals.shapes.card)
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f)),
                        contentAlignment = Alignment.Center
                    ) {
                        AndroidView(
                            factory = { ctx ->
                                VideoView(ctx).apply {
                                    val controller = MediaController(ctx)
                                    controller.setAnchorView(this)
                                    setMediaController(controller)
                                    contentDescription = label
                                    setOnErrorListener { _, _, _ -> failed = true; true }
                                    setOnPreparedListener { mp ->
                                        mp.isLooping = false
                                        if (isAttachedToWindow && !failed) start()
                                    }
                                    runCatching { setVideoURI(item.contentUri.toUri()) }
                                        .onFailure { failed = true }
                                }
                            },
                            onRelease = { view ->
                                view.setOnPreparedListener(null)
                                view.setOnErrorListener(null)
                                runCatching { view.stopPlayback() }
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                } else {
                    AsyncImage(
                        model = remember(context, item) {
                            ImageRequest.Builder(context)
                                .data(item.contentUri)
                                .memoryCachePolicy(CachePolicy.DISABLED)
                                .diskCachePolicy(CachePolicy.DISABLED)
                                .build()
                        },
                        contentDescription = label,
                        onError = { failed = true },
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(visuals.shapes.card)
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                        .heightIn(max = maxDetailsHeight)
                        .verticalScroll(rememberScrollState())
                        .padding(SunaroSpace.md),
                    verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)
                ) {
                    Text(
                        text = item.displayName.ifBlank { stringResource(R.string.gallery_scope_untitled) },
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = listOf(item.bucketName, dateStr).filter(String::isNotBlank).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = visuals.muted
                    )
                    if (visionEntry != null) {
                        Text(
                            text = visionEntry.caption,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (visionEntry.tags.isNotEmpty()) {
                            Text(
                                text = visionEntry.tags.joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall,
                                color = visuals.telemetry
                            )
                        }
                    }
                }
                PillButton(
                    text = stringResource(R.string.gallery_ask_about_item),
                    emphasized = true,
                    onClick = onAskAbout,
                    enabled = enabled && !failed,
                    haptic = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}
