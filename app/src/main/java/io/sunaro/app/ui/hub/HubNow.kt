// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.hub

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.sunaro.app.R
import io.sunaro.app.core.hub.*
import io.sunaro.app.core.hub.Card as NoticeCard
import io.sunaro.app.ui.panels.HairlineDivider
import io.sunaro.app.ui.theme.SunaroSpace
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
internal fun HubNow(state: HubView, hub: MobileHub, settings: () -> Unit) {
    val scope = rememberCoroutineScope()
    val config = state.config
    val brief = state.brief
    var showDemo by remember { mutableStateOf(false) }
    Group {
        when {
            config.paused -> {
                Section(stringResource(R.string.hub_paused))
                Small(stringResource(R.string.hub_pause_detail))
                Primary(R.string.hub_resume) { scope.launch { hub.pause(false) } }
            }
            config.grants.isEmpty() -> {
                Section(stringResource(R.string.hub_intro))
                Small(stringResource(R.string.hub_intro_note))
                Primary(R.string.hub_choose, settings)
            }
            else -> {
                Section(stringResource(R.string.hub_status, config.grants.size, brief.total))
                Small(stringResource(if (config.cloud == null) R.string.hub_no_cloud else R.string.hub_has_cloud))
                if (state.reading) {
                    Text(stringResource(R.string.hub_warming, config.reading.current.threshold))
                    TextButton(onClick = { scope.launch { hub.stopReading() } }) {
                        Text(stringResource(R.string.hub_restore_light))
                    }
                }
                OutlinedButton(onClick = { scope.launch { hub.pause(true) } }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.hub_pause))
                }
            }
        }
    }
    config.muted?.let { RestoreMedia(hub, it) }
    ContextCard(state, hub)
    if (config.allows(Scene.INBOX)) {
        Section(stringResource(R.string.hub_pending))
        var expanded by remember(brief.quiet) { mutableStateOf(false) }
        LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { expanded = false }
        if (brief.folded != 0) {
            val reason = when (brief.quiet) {
                Quiet.LOW_BATTERY -> R.string.hub_low
                Quiet.HOT -> R.string.hub_hot
                Quiet.FACE_DOWN -> R.string.hub_down
                Quiet.NONE -> R.string.hub_idle
                Quiet.BUSY -> R.string.hub_busy
            }
            Small(stringResource(R.string.hub_folded, stringResource(reason), brief.folded))
            TextButton(onClick = { expanded = !expanded }) {
                Text(stringResource(if (expanded) R.string.hub_fold_again else R.string.hub_expand_once))
            }
        }
        if (brief.total == 0) Small(stringResource(R.string.hub_empty))
        var failed by remember { mutableStateOf(false) }
        if (failed) Small(stringResource(R.string.hub_retry))
        state.undoItem?.let { token ->
            TextButton(onClick = { scope.launch { failed = !hub.undoHandled(token) } }) {
                Text(stringResource(R.string.hub_undo_item))
            }
        }
        val cards = if (expanded) brief.cards + brief.deferred else brief.cards
        cards.forEach { card ->
            key(card.token) { MessageCard(hub, card, config) }
        }
    }
    TaskArchive(hub, state)
    if (state.history.isNotEmpty()) {
        Group {
            Section(stringResource(R.string.hub_activity))
            val format = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
            state.history.forEach {
                Small(stringResource(R.string.hub_result, format.format(Date(it.at)), stringResource(result(it.outcome))))
            }
            TextButton(onClick = { scope.launch { hub.clearHistory() } }) { Text(stringResource(R.string.hub_clear)) }
        }
    }
    Group {
        Section(stringResource(R.string.hub_demo))
        Small(stringResource(R.string.hub_demo_note))
        OutlinedButton(onClick = { showDemo = !showDemo }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(if (showDemo) R.string.hub_hide else R.string.hub_try))
        }
        if (showDemo) HubDemo()
    }
}

@Composable
private fun RestoreMedia(hub: MobileHub, undo: AudioUndo) {
    var ask by remember(undo) { mutableStateOf(false) }
    Group {
        Section(stringResource(R.string.hub_restore_title))
        Small(stringResource(R.string.hub_volume, undo.level, undo.max))
        Primary(R.string.hub_check_volume) { ask = true }
    }
    val scope = rememberCoroutineScope()
    if (ask) Confirm(stringResource(R.string.hub_check_volume),
        stringResource(R.string.hub_volume_warning, undo.level, undo.max), R.string.hub_restore,
        { ask = false }) {
        ask = false
        scope.launch { hub.restore(undo) }
    }
}

@Composable
private fun MessageCard(hub: MobileHub, card: NoticeCard, config: HubConfig) {
    val scope = rememberCoroutineScope()
    var detail by remember { mutableStateOf<NoticeDetail?>(null) }
    var failed by remember { mutableStateOf(false) }
    var calendarFailed by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var foreground by remember { mutableStateOf(true) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { foreground = true }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { foreground = false; detail = null }
    Group {
        Section(stringResource(if (card.priority) R.string.hub_urgent_source else R.string.hub_source,
            card.source, stringResource(kind(card.cue.hint))))
        FollowLine(card.changes, card.clash)
        if (saved) Small(stringResource(R.string.hub_saved_ok))
        card.cue.time?.let { Text(stringResource(R.string.hub_time, it)) }
        if (card.cue.deadline) Small(stringResource(R.string.hub_deadline))
        Small(stringResource(reason(card.basis), card.cue.score, config.priority.current.threshold))
        if (failed) Small(stringResource(R.string.hub_retry))
        if (calendarFailed) Small(stringResource(R.string.hub_calendar_failed))
        OutlinedButton(onClick = {
            scope.launch {
                val current = hub.detail(card.token)
                if (foreground) detail = current
                failed = current == null
            }
        }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.hub_view)) }
        TextButton(onClick = { scope.launch { failed = !hub.handled(card.token) } }) {
            Text(stringResource(R.string.hub_done))
        }
        if (config.eligible(Decision.PRIORITY) && card.canLabel && config.priority.labels.size < Study.TOTAL) {
            HairlineDivider()
            FeedbackRow(R.string.hub_priority_ask) { scope.launch { failed = !hub.feedback(card, it) } }
        }
    }
    detail?.let { preview ->
        DisposableEffect(preview) { onDispose { hub.scope.launch { hub.dismissDetail(preview) } } }
        DetailDialog(preview, card, { detail = null }, {
            scope.launch {
                saved = hub.saveTask(preview)
                failed = !saved
                detail = null
            }
        }) {
            scope.launch {
                calendarFailed = !hub.confirmCalendar(preview)
                detail = null
            }
        }
    }
}

@Composable
private fun DetailDialog(preview: NoticeDetail, card: NoticeCard, close: () -> Unit, save: () -> Unit, open: () -> Unit) {
    var calendar by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val draft = preview.draft
    if (saving) {
        Confirm(stringResource(R.string.hub_save), stringResource(R.string.hub_save_confirmation),
            R.string.hub_save, { saving = false }, save)
    } else if (calendar && draft != null) {
        val start = DateFormat.getDateTimeInstance().format(Date(draft.start))
        Confirm(stringResource(R.string.hub_calendar), stringResource(R.string.hub_calendar_preview, draft.title, start),
            R.string.hub_calendar_open, { calendar = false }, open)
    } else {
        AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.hub_view)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                    Text(preview.title)
                    Text(preview.body)
                    Small(stringResource(R.string.hub_detail_note))
                    ChangesPreview(card.changes)
                    if (card.changes.isNotEmpty()) {
                        OutlinedButton(onClick = { saving = true }) { Text(stringResource(R.string.hub_save)) }
                    }
                }
            },
            confirmButton = {
                if (draft != null) TextButton(onClick = { calendar = true }) { Text(stringResource(R.string.hub_calendar)) }
            },
            dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.action_close)) } })
    }
}

private fun reason(basis: Basis) = when (basis) {
    Basis.PINNED -> R.string.hub_pinned
    Basis.MUTED -> R.string.hub_less
    Basis.ROUTINE -> R.string.hub_routine
    Basis.CALL -> R.string.hub_call
    Basis.CATEGORY -> R.string.hub_category
    Basis.LOCAL -> R.string.hub_local_score
    Basis.MODEL -> R.string.hub_model_score
    Basis.FOLLOW -> R.string.hub_follow_reason
    Basis.CLOSED -> R.string.hub_closed_reason
}

private fun kind(hint: Hint) = when (hint) {
    Hint.TASK -> R.string.hub_task
    Hint.APPOINTMENT -> R.string.hub_appointment
    Hint.CHANGE -> R.string.hub_change
    Hint.MESSAGE -> R.string.hub_message
    Hint.CALL -> R.string.hub_call
    Hint.CANCELLED -> R.string.hub_cancelled
}

private fun result(outcome: Outcome) = when (outcome) {
    Outcome.READING_ON -> R.string.hub_on
    Outcome.READING_OFF -> R.string.hub_light_off
    Outcome.MANUAL -> R.string.hub_manual
    Outcome.CONFLICT -> R.string.hub_conflict
    Outcome.SKIPPED -> R.string.hub_skip
    Outcome.MUTED -> R.string.hub_mute
    Outcome.RESTORED -> R.string.hub_restored
    Outcome.AUDIO_CHANGED -> R.string.hub_audio_changed
    Outcome.SAVE_FAILED -> R.string.hub_write_error
    Outcome.UNKNOWN -> R.string.hub_unknown
    Outcome.FAILED -> R.string.hub_operation_failed
    Outcome.CHARGING -> R.string.hub_charging
    Outcome.MEDIA_SENT -> R.string.hub_media_sent
    Outcome.MEDIA_UNAVAILABLE -> R.string.hub_playback_unavailable
    Outcome.FREE_AGAIN -> R.string.hub_free_again
}
