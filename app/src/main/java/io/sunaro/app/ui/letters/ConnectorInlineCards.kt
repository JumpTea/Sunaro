// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import io.sunaro.app.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.sunaro.app.core.connectors.proactive.FollowupAction
import io.sunaro.app.core.connectors.proactive.FollowupSuggestion as ProactiveSuggestion
import io.sunaro.app.core.connectors.proactive.FollowupUrgency
import io.sunaro.app.core.connectors.workflow.WorkflowSnapshot
import io.sunaro.app.core.connectors.workflow.WorkflowState
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.SunaroSpace

@Composable
private fun Modifier.connectorSurface(shape: Shape): Modifier {
    val colors = MaterialTheme.colorScheme
    val end = lerp(colors.surface, colors.secondaryContainer, .24f)
    return clip(shape)
        .background(Brush.linearGradient(listOf(colors.surface, end)))
        .border(.5.dp, LocalSunaroVisuals.current.materials.hairline, shape)
}

@Composable
private fun ConnectorPanel(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        Column(
            modifier.widthIn(max = 520.dp).fillMaxWidth().connectorSurface(SunaroRadius.Lg)
                .padding(SunaroSpace.lg),
            verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm),
            content = content
        )
    }
}

@Composable
private fun ConnectorHeading(title: String) {
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun ConnectorTag(label: String, warning: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Text(
        label,
        Modifier.background(if (warning) colors.errorContainer else colors.secondaryContainer, SunaroRadius.Md)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        color = if (warning) colors.onErrorContainer else colors.onSecondaryContainer,
        style = MaterialTheme.typography.labelMedium
    )
}

@Composable
fun MailFormPreviewCard(
    title: String, deadline: String?, location: String?, fields: List<Pair<String, String>>,
    stateLabel: String, statusNote: String, modifier: Modifier = Modifier
) {
    ConnectorPanel(modifier) {
        ConnectorTag(uiString(R.string.ui_connector_inline_cards_local_preview_only_no_automatic))
        ConnectorHeading(title)
        if (!deadline.isNullOrBlank()) Text(uiString(R.string.ui_connector_inline_cards_deadline, deadline), style = MaterialTheme.typography.bodyMedium)
        if (!location.isNullOrBlank()) Text(uiString(R.string.ui_connector_inline_cards_location, location), style = MaterialTheme.typography.bodyMedium)
        for ((name, value) in fields) {
            Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                Text(name, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                Text(value.ifBlank { uiString(R.string.ui_connector_inline_cards_unspecified) }, Modifier.weight(2f), style = MaterialTheme.typography.bodyMedium)
            }
        }
        Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
            ConnectorTag(stateLabel)
            if (statusNote.isNotBlank()) Text(statusNote, style = MaterialTheme.typography.bodySmall)
        }
    }
}

data class TripSegmentUi(
    val kindLabel: String, val title: String, val timeLabel: String, val routeLabel: String
)

@Composable
fun TripItineraryCard(
    title: String, segments: List<TripSegmentUi>, conflicts: List<String>, missingInfo: List<String>,
    modifier: Modifier = Modifier
) {
    ConnectorPanel(modifier) {
        ConnectorHeading(title)
        conflicts.forEach { ConnectorTag(uiString(R.string.ui_connector_inline_cards_travel_conflict, it), warning = true) }
        Column {
            segments.forEachIndexed { index, segment ->
                Row(Modifier.height(IntrinsicSize.Min).semantics(mergeDescendants = true) {},
                    horizontalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
                    Column(Modifier.fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Spacer(Modifier.height(5.dp))
                        Box(Modifier.size(9.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
                        if (index < segments.lastIndex) {
                            Spacer(Modifier.width(2.dp).weight(1f).background(MaterialTheme.colorScheme.outlineVariant))
                        }
                    }
                    Column(Modifier.weight(1f).padding(bottom = SunaroSpace.sm)) {
                        Text("${segment.timeLabel} · ${segment.kindLabel}", style = MaterialTheme.typography.labelLarge)
                        Text(segment.title, style = MaterialTheme.typography.titleSmall)
                        if (segment.routeLabel.isNotBlank()) {
                            Text(segment.routeLabel, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
        missingInfo.forEach { Text(uiString(R.string.ui_connector_inline_cards_missing, it), style = MaterialTheme.typography.bodyMedium) }
    }
}

@Composable
fun ProactiveFollowupStrip(
    suggestions: List<ProactiveSuggestion>, onAction: (ProactiveSuggestion) -> Unit,
    onDismiss: (String) -> Unit, modifier: Modifier = Modifier
) {
    if (suggestions.isEmpty()) return
    ConnectorPanel(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            SunaroIcon(SunaroIcons.Sparkle, null)
            ConnectorHeading(uiString(R.string.ui_connector_inline_cards_suggested_opening))
        }
        Text(stringResource(R.string.ui_connector_inline_cards_runs_only_after_confirmation), style = MaterialTheme.typography.bodySmall)
        suggestions.take(3).forEach { item ->
            key(item.id) {
                val urgency = when (item.urgency) {
                    FollowupUrgency.CRITICAL -> uiString(R.string.ui_connector_inline_cards_urgent)
                    FollowupUrgency.HIGH -> uiString(R.string.ui_connector_inline_cards_priority)
                    FollowupUrgency.NORMAL -> uiString(R.string.ui_connector_inline_cards_normal)
                }
                val action = when (item.action) {
                    FollowupAction.VIEW_ORIGINAL -> uiString(R.string.ui_connector_inline_cards_view_source)
                    FollowupAction.DRAFT_REPLY -> uiString(R.string.ui_connector_inline_cards_draft_reply)
                    FollowupAction.ADD_CALENDAR_DRAFT -> uiString(R.string.ui_connector_inline_cards_draft_event)
                    FollowupAction.SNOOZE -> uiString(R.string.ui_connector_inline_cards_remind_later)
                    FollowupAction.IGNORE -> uiString(R.string.ui_connector_inline_cards_dismiss_suggestion)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                    ConnectorTag(urgency, item.urgency != FollowupUrgency.NORMAL)
                    Text(item.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    IconButton(onClick = { onDismiss(item.id) }, modifier = Modifier.size(48.dp)) {
                        SunaroIcon(SunaroIcons.Close, uiString(R.string.ui_connector_inline_cards_dismiss_suggestion_2, item.title))
                    }
                }
                Text(item.reason, style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = { onAction(item) }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(uiString(R.string.ui_connector_ecosystem_sheets_confirm, action))
                }
            }
        }
    }
}

@Composable
fun ConnectorApprovalCard(
    targetLabel: String, actionTitle: String, riskLabel: String, summary: String, digestShort: String,
    busy: Boolean, onApprove: () -> Unit, onReject: () -> Unit, modifier: Modifier = Modifier
) {
    val materials = LocalSunaroVisuals.current.materials
    ConnectorPanel(modifier) {
        ConnectorTag(uiString(R.string.ui_connector_inline_cards_external_action, riskLabel), warning = true)
        ConnectorHeading(actionTitle)
        Text(uiString(R.string.ui_connector_inline_cards_target, targetLabel), style = MaterialTheme.typography.labelLarge)
        Text(summary, style = MaterialTheme.typography.bodyMedium)
        Text(uiString(R.string.ui_connector_inline_cards_action_fingerprint, digestShort), style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
            horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            val button = Modifier.weight(1f).heightIn(min = 48.dp)
            OutlinedButton(onClick = onReject, enabled = !busy, modifier = button,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)) {
                Text(stringResource(R.string.ui_connector_inline_cards_reject))
            }
            Button(onClick = onApprove, enabled = !busy, modifier = button,
                colors = ButtonDefaults.buttonColors(containerColor = materials.ink, contentColor = materials.onInk)) {
                Text(if (busy) uiString(R.string.ui_connector_inline_cards_processing) else uiString(R.string.ui_connector_inline_cards_approve))
            }
        }
    }
}

@Composable
fun WorkflowProgressCapsule(
    snapshot: WorkflowSnapshot, onClick: () -> Unit, modifier: Modifier = Modifier
) {
    val running = snapshot.activeStepIds.size
    val waiting = snapshot.waitingApprovalStepIds.size
    val status = when (snapshot.state) {
        WorkflowState.PENDING -> uiString(R.string.ui_connector_inline_cards_pending)
        WorkflowState.RUNNING, WorkflowState.WAITING_APPROVAL -> buildList {
            if (running > 0) add(uiString(R.string.ui_connector_inline_cards_steps_running, running))
            if (waiting > 0) add(uiString(R.string.ui_connector_inline_cards_steps_awaiting_approval, waiting))
            else if (snapshot.state == WorkflowState.WAITING_APPROVAL) add(uiString(R.string.ui_connector_inline_cards_awaiting_approval))
            if (isEmpty() && snapshot.state == WorkflowState.RUNNING) add(uiString(R.string.ui_connector_inline_cards_running))
        }.joinToString(" · ")
        WorkflowState.PAUSED -> uiString(R.string.ui_connected_apps_paused)
        WorkflowState.COMPLETED -> uiString(R.string.ui_connector_inline_cards_completed)
        WorkflowState.FAILED -> uiString(R.string.ui_connector_inline_cards_failed)
        WorkflowState.BLOCKED -> uiString(R.string.ui_connector_inline_cards_blocked)
        WorkflowState.CANCELLED -> uiString(R.string.ui_connector_inline_cards_canceled)
    }
    val ink = MaterialTheme.colorScheme.onSurface
    Row(
        modifier.connectorSurface(CircleShape)
            .clickable(role = Role.Button, onClickLabel = uiString(R.string.ui_connector_inline_cards_view_workflow_details), onClick = onClick)
            .heightIn(min = 48.dp).semantics { liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = SunaroSpace.lg, vertical = SunaroSpace.sm),
        horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(snapshot.title.ifBlank { uiString(R.string.ui_connector_inline_cards_workflow) }, Modifier.weight(1f, fill = false), color = ink,
            style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(status, color = ink, style = MaterialTheme.typography.labelLarge)
        SunaroIcon(SunaroIcons.ChevronRight, null, tint = ink)
    }
}
