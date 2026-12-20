// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.hub

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.sunaro.app.R
import io.sunaro.app.core.hub.*
import io.sunaro.app.ui.panels.HairlineDivider
import io.sunaro.app.ui.theme.SunaroSpace
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
internal fun PersonalSignals(state: HubView, hub: MobileHub) {
    val scope = rememberCoroutineScope()
    var denied by remember { mutableStateOf(false) }
    val calendar = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        denied = !granted
        scope.launch { hub.refresh() }
    }
    Group {
        Section(stringResource(R.string.hub_local_context))
        if (!state.context.calendarPermission) {
            Small(stringResource(R.string.hub_calendar_scope))
            OutlinedButton(onClick = { calendar.launch(Manifest.permission.READ_CALENDAR) }) {
                Text(stringResource(R.string.hub_calendar_permission))
            }
            if (denied) Small(stringResource(R.string.hub_calendar_denied))
        }
        PermissionRow(Scene.CALENDAR, state, hub, state.context.calendarPermission)
        HairlineDivider()
        PermissionRow(Scene.MISSED, state, hub, state.context.callPermission)
        if (!state.context.callPermission) Small(stringResource(R.string.hub_calls_disabled))
    }
}

@Composable
internal fun ContextCard(state: HubView, hub: MobileHub) {
    val config = state.config
    if (!config.allows(Scene.CALENDAR) && !config.allows(Scene.MISSED) && !config.allows(Scene.MEDIA)) return
    Group {
        if (config.allows(Scene.CALENDAR)) {
            Section(when {
                state.context.slots == null -> stringResource(R.string.hub_calendar_unknown)
                state.busyUntil == null -> stringResource(R.string.hub_free)
                else -> stringResource(R.string.hub_busy_to, localTime(state.busyUntil))
            })
        }
        if (config.allows(Scene.MISSED)) {
            val count = state.context.missed
            Small(if (count != null) stringResource(R.string.hub_call_count, count)
                else stringResource(R.string.hub_calls_unknown))
        }
        if (config.allows(Scene.MEDIA)) PlaybackButtons(hub)
    }
}

@Composable
private fun PlaybackButtons(hub: MobileHub) {
    val scope = rememberCoroutineScope()
    var request by remember { mutableStateOf<MediaRequest?>(null) }
    var failed by remember { mutableStateOf(false) }
    var foreground by remember { mutableStateOf(true) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { foreground = false; request = null }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { foreground = true }
    Small(stringResource(R.string.hub_playback_detail))
    Playback.entries.forEach { action ->
        val label = if (action == Playback.PAUSE) R.string.hub_pause_music else R.string.hub_play
        OutlinedButton(onClick = {
            scope.launch {
                val review = hub.requestPlayback(action)
                if (foreground) request = review
                failed = review == null
            }
        }, Modifier.fillMaxWidth()) { Text(stringResource(label)) }
    }
    if (failed) Small(stringResource(R.string.hub_playback_unavailable))
    request?.let { intent ->
        val label = if (intent.action == Playback.PAUSE) R.string.hub_pause_music else R.string.hub_play
        DisposableEffect(intent) { onDispose { hub.scope.launch { hub.cancelPlayback(intent) } } }
        Confirm(stringResource(label), stringResource(R.string.hub_playback_confirm), label, { request = null }) {
            scope.launch {
                failed = !hub.commitPlayback(intent)
                request = null
            }
        }
    }
}

@Composable
internal fun FollowLine(history: List<Change>, clash: Clash) {
    val latest = history.lastOrNull() ?: return
    val status = updateLabel(latest.kind)
    Text(stringResource(R.string.hub_changes, history.size, stringResource(status)),
        style = MaterialTheme.typography.titleSmall)
    if (latest.from != null && latest.to != null && latest.to != latest.from) {
        Small(stringResource(R.string.hub_moved, localTime(latest.from), localTime(latest.to)))
    }
    if (clash != Clash.NONE) {
        val match = when (clash) {
            Clash.BOTH -> R.string.hub_overlap_both
            Clash.BUSY -> R.string.hub_overlap_busy
            else -> R.string.hub_overlap_notice
        }
        Text(stringResource(match), color = MaterialTheme.colorScheme.error)
    }
}

private fun updateLabel(kind: UpdateKind) = when (kind) {
    UpdateKind.FIRST -> R.string.hub_first
    UpdateKind.MOVED -> R.string.hub_moved_tag
    UpdateKind.NUDGE -> R.string.hub_nudge
    UpdateKind.FINISHED -> R.string.hub_finished
    UpdateKind.CANCELLED -> R.string.hub_closed
    UpdateKind.UPDATED -> R.string.hub_updated
}

private fun localTime(ms: Long) = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ms))

@Composable
internal fun TaskArchive(hub: MobileHub, state: HubView) {
    val scope = rememberCoroutineScope()
    var expanded by remember { mutableStateOf(false) }
    var rows by remember { mutableStateOf<List<SavedTask>>(emptyList()) }
    var failed by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { expanded = false; rows = emptyList() }
    LaunchedEffect(expanded, state.savedCount) { rows = if (expanded) hub.savedTasks() else emptyList() }
    Group {
        Section(stringResource(R.string.hub_saved_title))
        Small(stringResource(R.string.hub_saved_note))
        OutlinedButton(onClick = { expanded = !expanded }) {
            Text(stringResource(if (expanded) R.string.hub_hide_saved else R.string.hub_show_saved))
        }
        if (expanded) {
            if (state.vaultProblem) Small(stringResource(R.string.hub_cipher_error))
            else if (rows.isEmpty()) Small(stringResource(R.string.hub_no_saved))
            if (failed) Small(stringResource(R.string.hub_retry))
            rows.forEach { task ->
                key(task) {
                    HairlineDivider()
                    Text(task.title)
                    Small(task.excerpt)
                    task.changes.forEach { change ->
                        Small(stringResource(R.string.hub_result, localTime(change.at), stringResource(updateLabel(change.kind))))
                    }
                    var ask by remember { mutableStateOf(false) }
                    TextButton(onClick = { ask = true }) { Text(stringResource(R.string.hub_delete_task)) }
                    if (ask) Confirm(stringResource(R.string.hub_delete_task), stringResource(R.string.hub_delete_note),
                        R.string.hub_delete_task, { ask = false }) {
                        ask = false
                        scope.launch { failed = !hub.deleteTask(task) }
                    }
                }
            }
            if (rows.isNotEmpty() || state.vaultProblem) TextButton(onClick = { confirm = true }) {
                Text(stringResource(R.string.hub_purge))
            }
        }
    }
    if (confirm) Confirm(stringResource(R.string.hub_purge), stringResource(R.string.hub_delete_note),
        R.string.hub_purge, { confirm = false }) {
        confirm = false
        scope.launch { failed = !hub.clearTasks() }
    }
}

@Composable
internal fun ChangesPreview(changes: List<Change>) {
    if (changes.size < 2) return
    Section(stringResource(R.string.hub_changes_title))
    changes.forEach { update ->
        Small(stringResource(R.string.hub_result, localTime(update.at), stringResource(updateLabel(update.kind))))
        update.to?.let { Small(stringResource(R.string.hub_time, localTime(it))) }
    }
}
