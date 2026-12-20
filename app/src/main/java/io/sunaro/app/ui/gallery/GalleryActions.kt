// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.gallery

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.gallery.GalleryNotice
import io.sunaro.app.ui.components.ChromeIconButton
import io.sunaro.app.ui.components.cardSurface
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.batchIndexGallery
import io.sunaro.app.ui.shell.clearGalleryNotice
import io.sunaro.app.ui.shell.clearGallerySelection
import io.sunaro.app.ui.shell.galleryIndexing
import io.sunaro.app.ui.shell.galleryNotice
import io.sunaro.app.ui.shell.gallerySelectedIds
import io.sunaro.app.ui.shell.stopGalleryPrompt
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroRadius

private val LOCAL = listOf(
    R.string.gallery_local_chip to R.string.gallery_tip_scan,
    R.string.gallery_chip_find_recent to R.string.gallery_tip_recent,
    R.string.gallery_chip_find_video to R.string.gallery_tip_video
)
private val VISION = listOf(
    R.string.gallery_chip_critique to R.string.gallery_tip_critique,
    R.string.gallery_chip_retouch to R.string.gallery_tip_retouch,
    R.string.gallery_chip_story to R.string.gallery_tip_story
)

@Composable
internal fun GalleryCommands(vm: SunaroViewModel, busy: Boolean, onAsk: (String) -> Unit) {
    val selection by vm.gallerySelectedIds.collectAsStateWithLifecycle()
    val progress by vm.galleryIndexing.collectAsStateWithLifecycle()
    val index by vm.core.galleryIndex.index.collectAsStateWithLifecycle()
    var confirm by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var failure by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    if (confirm) androidx.compose.material3.AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.gallery_clear_index, index.entries.size)) },
        text = { Text(stringResource(if (failure) R.string.history_error_delete else R.string.gallery_clear_note)) },
        confirmButton = {
            androidx.compose.material3.TextButton(enabled = !busy && !progress.running, onClick = {
                scope.launch {
                    failure = !kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        vm.core.galleryIndex.clear()
                    }
                    if (!failure) confirm = false
                }
            }) { Text(stringResource(R.string.action_delete)) }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.action_cancel)) }
        }
    )
    val chosen = selection.isNotEmpty()
    val scroll = rememberLazyListState()
    LaunchedEffect(chosen, progress.running) { scroll.scrollToItem(0) }
    LazyRow(
        state = scroll,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (progress.running) {
            item {
                PillButton(
                    stringResource(R.string.gallery_index_progress, progress.completed, progress.total),
                    vm::stopGalleryPrompt, emphasized = true, haptic = true
                )
            }
        } else {
            if (chosen) item {
                val clear = stringResource(R.string.gallery_scope_unselect, selection.size)
                PillButton(
                    stringResource(R.string.gallery_selected_count, selection.size),
                    vm::clearGallerySelection, Modifier.semantics { contentDescription = clear },
                    enabled = !busy, haptic = true
                )
            }
            if (chosen) {
                items(VISION) { (label, prompt) ->
                    val text = stringResource(prompt)
                    PillButton(stringResource(label), { onAsk(text) },
                        enabled = !busy, haptic = true, emphasized = label == R.string.gallery_chip_critique)
                }
                item {
                    PillButton(stringResource(R.string.gallery_index_chip), vm::batchIndexGallery,
                        enabled = !busy, haptic = true)
                }
            }
            items(LOCAL) { (label, prompt) ->
                val text = stringResource(prompt)
                PillButton(stringResource(label), { onAsk(text) }, enabled = !busy, haptic = true)
            }
            if (index.entries.isNotEmpty()) item {
                PillButton(stringResource(R.string.gallery_clear_index, index.entries.size),
                    { failure = false; confirm = true }, enabled = !busy, haptic = true)
            }
        }
    }
}

@Composable
internal fun GalleryNoticeCard(vm: SunaroViewModel, openModel: () -> Unit) {
    val notice by vm.galleryNotice.collectAsStateWithLifecycle()
    val progress by vm.galleryIndexing.collectAsStateWithLifecycle()
    val value = notice ?: return
    val message = when (value) {
        GalleryNotice.PICK_MEDIA -> R.string.gallery_select_hint
        GalleryNotice.LIMIT_SELECTED -> R.string.gallery_select_limit
        GalleryNotice.LIMIT_CHAT -> R.string.gallery_chat_limit
        GalleryNotice.MODEL_NEEDED -> R.string.gallery_model_needed
        GalleryNotice.STALE -> R.string.gallery_stale
        GalleryNotice.READ_FAILED -> R.string.gallery_decode_failed
        GalleryNotice.INDEX_CURRENT -> R.string.gallery_index_current
        GalleryNotice.INDEX_STOPPED -> R.string.gallery_index_stopped
        GalleryNotice.INDEX_FAILED -> R.string.gallery_index_failed
        GalleryNotice.WRITE_FAILED -> R.string.gallery_index_write_failed
        GalleryNotice.INDEX_COMPLETE -> R.string.gallery_index_complete
        GalleryNotice.SAVE_FAILED -> R.string.gallery_story_failed
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)
            .cardSurface(SunaroRadius.Lg).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Column(Modifier.weight(1f).heightIn(max = 120.dp).verticalScroll(rememberScrollState())) {
            val progressText = if (value in listOf(GalleryNotice.INDEX_FAILED, GalleryNotice.WRITE_FAILED, GalleryNotice.INDEX_STOPPED))
                stringResource(R.string.gallery_index_progress_last, progress.completed, progress.total) else ""
            Text(
                text = progressText + stringResource(message, progress.completed),
                style = MaterialTheme.typography.bodyMedium
            )
            if (value == GalleryNotice.MODEL_NEEDED) {
                PillButton(stringResource(R.string.gallery_vision_model_btn), { vm.clearGalleryNotice(); openModel() })
            }
        }
        ChromeIconButton(SunaroIcons.Close, stringResource(R.string.cd_dismiss), vm::clearGalleryNotice)
    }
}
