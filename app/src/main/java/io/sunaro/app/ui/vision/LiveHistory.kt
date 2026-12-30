// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.vision

import android.graphics.BitmapFactory
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.session.*
import io.sunaro.app.core.voice.SunaroNativeSpeech
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private class Preview(val title: Int, val text: String, val image: ImageBitmap?)

internal fun LiveMediaItem.thumbnail(full: Boolean): ImageBitmap? {
    if (kind != LiveMediaKind.FRAME) return null
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
        inSampleSize = if (full) 1 else 4
    })?.asImageBitmap()
}

/** Only visible rows are decoded. Audio bytes and original images are not retained by the list. */
private fun LiveArchive.preview(ref: LiveMediaRef, full: Boolean): Preview? {
    val media = read(ref) ?: return null
    val title = when (media.kind) {
        LiveMediaKind.INPUT -> R.string.history_input
        LiveMediaKind.OUTPUT -> R.string.history_reply
        LiveMediaKind.FRAME ->
            if (media.question.isNotBlank()) R.string.history_asked else R.string.history_observed
    }
    val image = media.thumbnail(full)
    if (media.kind == LiveMediaKind.FRAME && image == null) return null
    val text = listOf(media.question, media.caption).filter { it.isNotBlank() }.joinToString("\n")
    return Preview(title, text, image)
}

@Composable
internal fun LiveHistory(
    vm: SunaroViewModel, close: () -> Unit, pick: ((LiveMediaRef) -> Unit)? = null
) {
    val archive = vm.core.liveArchive
    val id by vm.activeSessionId.collectAsStateWithLifecycle()
    val version by archive.version.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var all by remember { mutableStateOf(pick != null) }
    var confirm by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf<LiveMediaRef?>(null) }
    var failed by remember { mutableStateOf<LiveMediaRef?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    val conversion = remember(id) { VisionConversionState() }
    val index by produceState<ArchiveIndex?>(null, version, id, all) {
        value = withContext(Dispatchers.IO) { archive.index(id, all) }
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val listener = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) playing = null
        }
        owner.lifecycle.addObserver(listener)
        onDispose { owner.lifecycle.removeObserver(listener) }
    }
    LaunchedEffect(playing) {
        val selected = playing ?: return@LaunchedEffect
        failed = null
        progress = 0f
        val audio = SunaroNativeSpeech(context.applicationContext)
        try {
            val item = withContext(Dispatchers.IO) { archive.read(selected) }
            if (item == null || item.kind == LiveMediaKind.FRAME ||
                audio.playSynthesizedBytes(item.bytes, item.type) { head, end ->
                    if (playing == selected && end > 0) progress = (head.toFloat() / end).coerceIn(0f, 1f)
                }.isFailure) failed = selected
        } finally {
            audio.releaseAll()
            if (playing == selected) playing = null
        }
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false
    )) {
        val view = LocalView.current
        val dark = LocalSunaroVisuals.current.isDark
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground) {
            Column(Modifier.windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
                .padding(horizontal = SunaroSpace.gutter)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = close) {
                        SunaroIcon(SunaroIcons.Back, stringResource(R.string.history_back))
                    }
                    Text(stringResource(if (pick == null) R.string.history_open else R.string.history_pick),
                        Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                }
                LiveStorageNotice(vm)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (showAll in listOf(false, true)) {
                        FilterChip(
                            selected = all == showAll,
                            onClick = { playing = null; all = showAll },
                            label = { Text(stringResource(if (showAll) R.string.history_every else R.string.history_current)) }
                        )
                    }
                }
                val data = index
                if (data == null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    return@Column
                }
                key(all) {
                    LazyColumn(
                        Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        item {
                            if (pick == null) MediaPreference(vm)
                            Text(
                                stringResource(R.string.history_size, Formatter.formatShortFileSize(context, data.bytes),
                                    Formatter.formatShortFileSize(context, data.allBytes)),
                                style = MaterialTheme.typography.labelLarge
                            )
                            Text(stringResource(if (pick == null) R.string.history_compare_note else R.string.history_pick_note),
                                style = MaterialTheme.typography.bodySmall, color = LocalSunaroVisuals.current.muted)
                            if (pick == null && data.records.isNotEmpty()) OutlinedButton(onClick = {
                                playing = null
                                confirm = true
                            }, enabled = !deleting, contentPadding = visionPillPadding,
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                                Text(stringResource(if (all) R.string.history_delete_all else R.string.history_delete_current))
                            }
                        }
                        if (data.records.isEmpty()) item {
                            Column(Modifier.padding(vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                SunaroIcon(SunaroIcons.History, null, size = 34.dp)
                                Text(stringResource(R.string.history_none), style = MaterialTheme.typography.titleMedium)
                                Text(stringResource(R.string.history_none_note), color = LocalSunaroVisuals.current.muted)
                            }
                        }
                        items(data.records, key = { it.key }) { ref ->
                            HistoryRow(
                                archive, ref, version, pick, playing == ref, progress, failed == ref,
                                conversion
                            ) { playing = if (playing == ref) null else ref }
                        }
                    }
                }
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(stringResource(if (all) R.string.history_delete_all else R.string.history_delete_current)) },
        text = { Text(stringResource(R.string.history_delete_note)) },
        confirmButton = {
            TextButton(onClick = {
                confirm = false
                deleting = true
                val selected = id.takeUnless { all }
                scope.launch {
                    withContext(Dispatchers.IO) { archive.clear(selected) }
                    deleting = false
                }
            }) { Text(stringResource(R.string.history_delete_confirm), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.action_cancel)) } }
    )
    VisionConversionDialog(vm, conversion)
}

@Composable
private fun HistoryRow(
    archive: LiveArchive, ref: LiveMediaRef, version: Long,
    pick: ((LiveMediaRef) -> Unit)?, playing: Boolean, progress: Float, failed: Boolean,
    conversion: VisionConversionState,
    play: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val preview by produceState<Preview?>(null, ref, expanded, version) {
        value = withContext(Dispatchers.IO) { archive.preview(ref, expanded) }
    }
    val date = remember(ref) { SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(ref.time)) }
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val item = preview
            Text(date, style = MaterialTheme.typography.labelSmall, color = LocalSunaroVisuals.current.muted)
            if (item == null) return@Column
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(item.title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (item.image == null) {
                    FilledTonalButton(onClick = play, contentPadding = visionPillPadding) {
                        Text(stringResource(if (playing) R.string.history_stop else R.string.history_play))
                    }
                }
            }
            if (item.image != null) {
                Image(
                    item.image, stringResource(R.string.history_full),
                    Modifier.fillMaxWidth().height(if (expanded) 460.dp else 160.dp)
                        .clip(RoundedCornerShape(16.dp)).clickable { expanded = !expanded }
                )
                if (pick != null) {
                    FilledTonalButton(onClick = { pick(ref) }) { Text(stringResource(R.string.history_compare)) }
                }
            }
            if (playing) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            if (failed) Text(stringResource(R.string.history_error_play), color = MaterialTheme.colorScheme.error)
            if (item.text.isNotEmpty()) {
                Text(item.text, style = MaterialTheme.typography.bodyMedium)
                if (pick == null) VisionConversionBar(item.text, conversion)
            }
        }
    }
}
