// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.hub

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import io.sunaro.app.R
import io.sunaro.app.core.hub.*
import io.sunaro.app.ui.panels.HairlineDivider
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.launch

@Composable
internal fun HubSettings(state: HubView, hub: MobileHub) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val config = state.config
    var failed by remember { mutableStateOf(false) }
    Small(stringResource(R.string.hub_grant_explain))
    if (config.paused) Section(stringResource(R.string.hub_paused))
    Group {
        Section(stringResource(R.string.hub_device))
        PermissionRow(Scene.READING, state, hub)
        HairlineDivider()
        PermissionRow(Scene.AUDIO, state, hub)
        HairlineDivider()
        PermissionRow(Scene.MEDIA, state, hub)
    }
    Group {
        Section(stringResource(R.string.hub_incoming))
        if (!state.access) {
            Small(stringResource(R.string.hub_system_explain))
            OutlinedButton(onClick = {
                failed = runCatching {
                    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                }.isFailure
            }) { Text(stringResource(R.string.hub_open_system)) }
            if (failed) Text(stringResource(R.string.hub_no_settings), color = MaterialTheme.colorScheme.error)
        }
        PermissionRow(Scene.INBOX, state, hub, state.access)
        if (Scene.INBOX in config.grants) {
            HairlineDivider()
            PermissionRow(Scene.PRIORITY, state, hub)
            HairlineDivider()
            PermissionRow(Scene.CONTENT, state, hub)
            if (Scene.CONTENT in config.grants) {
                HairlineDivider()
                PermissionRow(Scene.FOLLOW, state, hub)
            }
        }
    }
    PersonalSignals(state, hub)
    Group {
        Section(stringResource(R.string.hub_cloud))
        HubCloudSettings(state, hub)
    }
    Group {
        PermissionRow(Scene.LEARNING, state, hub)
    }
    if (config.grants.isNotEmpty()) {
        OutlinedButton(onClick = { scope.launch { hub.pause(!config.paused) } }, Modifier.fillMaxWidth()) {
            Text(stringResource(if (config.paused) R.string.hub_resume else R.string.hub_pause))
        }
    }
}

@Composable
internal fun PermissionRow(scene: Scene, state: HubView, hub: MobileHub, enabled: Boolean = true) {
    val (label, details) = when (scene) {
        Scene.READING -> R.string.hub_reading to R.string.hub_reading_detail
        Scene.AUDIO -> R.string.hub_audio to R.string.hub_audio_detail
        Scene.INBOX -> R.string.hub_group to R.string.hub_group_detail
        Scene.PRIORITY -> R.string.hub_priority to R.string.hub_priority_detail
        Scene.CONTENT -> R.string.hub_content to R.string.hub_content_detail
        Scene.LEARNING -> R.string.hub_learn to R.string.hub_learn_detail
        Scene.MEDIA -> R.string.hub_media to R.string.hub_playback_detail
        Scene.CALENDAR -> R.string.hub_calendar_scene to R.string.hub_calendar_scope
        Scene.MISSED -> R.string.hub_missed to R.string.hub_missed_scope
        Scene.FOLLOW -> R.string.hub_follow to R.string.hub_follow_scope
    }
    val scope = rememberCoroutineScope()
    val tap = rememberActionHaptic()
    val checked = scene in state.config.grants
    var ask by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().toggleable(checked, enabled, Role.Switch) {
            tap()
            if (it) ask = true else scope.launch { issue = !hub.configure(scene, false) }
        },
        verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Switch(checked, null, enabled = enabled)
        }
        Small(stringResource(details))
    }
    if (issue) Small(stringResource(R.string.hub_retry))
    if (ask && enabled && !checked) Confirm(stringResource(label), stringResource(details), R.string.hub_allow,
        { ask = false }) {
        ask = false
        scope.launch { issue = !hub.configure(scene, true) }
    }
}

@Composable
private fun HubCloudSettings(state: HubView, hub: MobileHub) {
    val config = state.config
    val current = config.cloud
    val target = state.target
    val scope = rememberCoroutineScope()
    var requested by remember(target, current) { mutableStateOf<Allowance?>(null) }
    var unlimited by remember(target, current) { mutableStateOf(false) }
    var issue by remember { mutableStateOf(false) }
    Small(stringResource(R.string.hub_cloud_detail))
    Small(stringResource(R.string.hub_budget, state.used))
    Text(stringResource(phaseText(state.phase)), style = MaterialTheme.typography.titleSmall)
    if (issue) Text(stringResource(R.string.hub_retry), color = MaterialTheme.colorScheme.error)
    if (current != null) {
        OutlinedButton(onClick = { scope.launch { hub.cloud(null) } }) { Text(stringResource(R.string.hub_revoke)) }
    }
    if (target == null) {
        Small(stringResource(R.string.hub_cloud_setup))
        return
    }
    Text(stringResource(R.string.hub_target, target.model, target.endpoint))
    if (!config.allows(Scene.CONTENT)) {
        Small(stringResource(R.string.hub_cloud_depends))
        return
    }
    Allowance.entries.forEach { plan ->
        val checked = current?.allowance == plan
        OutlinedButton(onClick = { requested = plan }, enabled = !checked, modifier = Modifier.fillMaxWidth()) {
            if (checked) SunaroIcon(SunaroIcons.Check, null)
            Text(budgetLabel(plan))
        }
    }
    requested?.let { plan ->
        val send = {
            requested = null
            unlimited = false
            scope.launch { issue = !hub.cloud(target, plan) }
        }
        if (unlimited && plan == Allowance.UNLIMITED) {
            Confirm(stringResource(R.string.hub_unlimited), stringResource(R.string.hub_unlimited_detail),
                R.string.hub_accept_cost, { requested = null; unlimited = false }) { send() }
        } else {
            Confirm(stringResource(R.string.hub_cloud_consent), stringResource(R.string.hub_consent_text,
                target.model, target.endpoint, budgetLabel(plan)), R.string.hub_allow, { requested = null }) {
                if (plan == Allowance.UNLIMITED) unlimited = true else send()
            }
        }
    }
}

@Composable
private fun budgetLabel(plan: Allowance) = if (plan.limit == null) stringResource(R.string.hub_unlimited)
    else stringResource(R.string.hub_plan, plan.limit)

private fun phaseText(phase: CloudPhase) = when (phase) {
    CloudPhase.OFF -> R.string.hub_off
    CloudPhase.IDLE -> R.string.hub_ready
    CloudPhase.WAITING -> R.string.hub_wait
    CloudPhase.RUNNING -> R.string.hub_running
    CloudPhase.COMPLETE -> R.string.hub_complete
    CloudPhase.LIMIT -> R.string.hub_limit
    CloudPhase.LOCAL -> R.string.hub_local
    CloudPhase.BLOCKED -> R.string.hub_blocked
    CloudPhase.CHANGED -> R.string.hub_changed
    CloudPhase.ERROR -> R.string.hub_error
}
