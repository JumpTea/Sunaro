// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import kotlinx.coroutines.launch
import io.sunaro.app.core.connectors.*
import io.sunaro.app.core.connectors.oauth.ConnectorCatalog
import io.sunaro.app.core.connectors.oauth.ConnectorSetupState
import io.sunaro.app.core.connectors.oauth.OAuthSessionStatus
import io.sunaro.app.ui.panels.PreferenceIcons
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.settings.SegmentTabButton
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.*

@Composable
internal fun CapabilityHubSheet(
    vm: SunaroViewModel,
    canStart: Boolean,
    dismiss: () -> Unit,
    edit: (String) -> Unit,
    skill: (String) -> Unit,
    reconcile: (suspend () -> String)?,
    shortcuts: @Composable ColumnScope.() -> Unit
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var category by rememberSaveable { mutableStateOf(HubCategory.ALL) }
    var query by remember { mutableStateOf("") }
    val hub = vm.core.connectorHub
    val state by hub.overview.collectAsStateWithLifecycle()
    var detail by rememberSaveable { mutableStateOf<HubApp?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { hub.refresh() }
    SunaroSheet(stringResource(R.string.ui_cap_hub_title), dismiss, stableHeight = true) {
        Row(Modifier.fillMaxWidth().selectableGroup()
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = .06f), SunaroRadius.Md).padding(3.dp)) {
            listOf(R.string.ui_cap_device, R.string.ui_cap_apps, R.string.ui_cap_skills).forEachIndexed { i, label ->
                SegmentTabButton(stringResource(label), tab == i, { tab = i }, Modifier.weight(1f))
            }
        }
        when (tab) {
            0 -> {
                HubHint(stringResource(R.string.ui_cap_device_info))
                DeviceCapabilities(vm)
                OutlinedButton({ expanded = !expanded }, Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.ui_cap_more))
                    SunaroIcon(if (expanded) SunaroIcons.ChevronDown else SunaroIcons.ChevronRight, null)
                }
                if (expanded) shortcuts()
            }
            1 -> {
                OutlinedTextField(query, { query = it.take(100) }, Modifier.fillMaxWidth(), singleLine = true,
                    placeholder = { Text(stringResource(R.string.ui_cap_search)) }, shape = SunaroRadius.Md,
                    leadingIcon = { SunaroIcon(SunaroIcons.Search, null) })
                Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HubCategory.entries.forEach { filter ->
                        FilterChip(category == filter, { category = filter },
                            label = { Text(stringResource(filter.label)) }, shape = SunaroRadius.Pill)
                    }
                }
                val connect = rememberConnectorAction(hub, reconcile)
                val apps = HubApp.filter(category, query)
                if (apps.isEmpty()) HubHint(stringResource(R.string.ui_cap_no_results))
                apps.forEach { app ->
                    val tile = state.oauthApps.find { it.id == app.oauthId }
                    CapabilityRow(app.icon(), stringResource(app.title), stringResource(app.description),
                        app.badge(state), stringResource(app.actionLabel(state)),
                        status = tile?.connectionLabel(), open = { detail = app }, compact = true) { connect(app) }
                }
            }
            else -> SkillLibrary(vm, canStart, skill)
        }
    }
    detail?.let { app ->
        ConnectorDetailSheet(app, hub, state, canStart, { detail = null }, edit, reconcile)
    }
}

@Composable
internal fun CapabilityRow(
    icon: ImageVector, title: String, description: String, badge: String?, action: String,
    status: String? = null, open: (() -> Unit)? = null, compact: Boolean = false,
    enabled: Boolean = true, onAction: () -> Unit
) {
    val visuals = LocalSunaroVisuals.current
    Surface(Modifier.fillMaxWidth(), shape = SunaroRadius.Md, color = visuals.materials.card,
        border = BorderStroke(.5.dp, visuals.materials.hairline)) {
        Row(Modifier.then(if (open != null) Modifier.clickable(role = Role.Button, onClick = open) else Modifier)
            .padding(12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SunaroIcon(icon, null, tint = MaterialTheme.colorScheme.onSurface, size = 20.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(description, style = MaterialTheme.typography.bodySmall, color = visuals.muted,
                    maxLines = if (compact) 1 else 5, overflow = TextOverflow.Ellipsis)
                if (badge != null) Text(badge, Modifier.background(
                    MaterialTheme.colorScheme.onSurface.copy(alpha = .06f), SunaroRadius.Sm)
                    .padding(horizontal = 7.dp, vertical = 3.dp), style = MaterialTheme.typography.labelSmall)
                if (status != null) HubHint(status)
            }
            FilledTonalButton(onAction, enabled = enabled, shape = SunaroRadius.Pill,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) { Text(action) }
        }
    }
}

@Composable
internal fun HubHint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = LocalSunaroVisuals.current.muted)
}

internal fun HubApp.icon() = when (this) {
    HubApp.FEISHU, HubApp.SLACK -> SunaroIcons.Meet
    HubApp.DINGTALK, HubApp.WECOM, HubApp.WECHAT -> SunaroIcons.Chat
    HubApp.GMAIL, HubApp.PROXY -> SunaroIcons.Envelope
    HubApp.CALENDAR -> PreferenceIcons.Clock
    HubApp.DRIVE, HubApp.SYNC -> PreferenceIcons.Cloud
    HubApp.NOTION -> SunaroIcons.Note
    HubApp.MCP -> SunaroIcons.Tiles
    HubApp.PC -> SunaroIcons.Keyboard
    else -> SunaroIcons.Link
}

private fun HubApp.actionLabel(state: ConnectorHubOverview) = when {
    connected(state) || this == HubApp.MCP && state.mcpServers.isNotEmpty() -> R.string.ui_cap_manage
    category == HubCategory.OTHER -> R.string.ui_cap_setup
    else -> R.string.ui_cap_connect
}

@Composable
private fun HubApp.badge(state: ConnectorHubOverview): String {
    val scope = stringResource(if (hasWrites) R.string.ui_cap_write else R.string.ui_cap_readonly)
    val connector = oauthId?.let(ConnectorCatalog::find)
    val status = when {
        connected(state) -> null
        connector != null && state.oauthApps.any { it.id == oauthId && it.setupState == ConnectorSetupState.READY } ->
            stringResource(if (connector.supportsPkce) R.string.ui_cap_pkce else R.string.ui_scope_ready_authorize)
        this == HubApp.FEISHU -> stringResource(R.string.ui_cap_feishu_setup)
        connector?.requiresBroker == true -> stringResource(R.string.ui_cap_broker)
        else -> null
    }
    return listOfNotNull(status, scope).joinToString(" · ")
}

@Composable
private fun ConnectorDetailSheet(
    app: HubApp, hub: NimConnectorHub, state: ConnectorHubOverview, canStart: Boolean,
    close: () -> Unit, edit: (String) -> Unit, reconcile: (suspend () -> String)?
) {
    val prompts = app.prompts()
    var selected by rememberSaveable(app) { mutableIntStateOf(0) }
    val connector = app.oauthId?.let(ConnectorCatalog::find)
    val visuals = LocalSunaroVisuals.current
    SunaroSheet(stringResource(app.title), close, footer = {
        Button({ if (canStart) edit(prompts[selected]) }, Modifier.fillMaxWidth(), enabled = canStart) {
            Text(stringResource(R.string.ui_cap_try))
        }
    }) {
        val connect = rememberConnectorAction(hub, reconcile)
        Text(stringResource(app.description), style = MaterialTheme.typography.titleMedium)
        if (connector != null) {
            Text(stringResource(R.string.ui_connector_ecosystem_sheets_read_access), style = MaterialTheme.typography.labelLarge)
            HubHint(connector.readOnlyActions.joinToString(" · ") { it.title })
            if (connector.approvalActions.isNotEmpty()) {
                Text(stringResource(R.string.ui_connector_ecosystem_sheets_approval_required),
                    style = MaterialTheme.typography.labelLarge)
                HubHint(connector.approvalActions.joinToString(" · ") { it.title })
            }
        }
        HubHint(stringResource(if (app.hasWrites) R.string.ui_cap_detail_policy else R.string.ui_cap_detail_read))
        if (connector != null) HubHint(stringResource(R.string.ui_cap_privacy))
        if (!app.connected(state)) when {
            app == HubApp.FEISHU -> HubHint(stringResource(R.string.ui_cap_feishu_pkce))
            app == HubApp.DINGTALK -> HubHint(stringResource(R.string.ui_cap_ding_help))
            connector?.requiresBroker == true -> HubHint(stringResource(R.string.ui_cap_broker_help))
            connector != null -> state.oauthApps.find { it.id == app.oauthId }?.let { HubHint(it.statusDetail) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FilledTonalButton({ connect(app) }) { Text(stringResource(app.actionLabel(state))) }
            if (connector != null && !app.connected(state) && hub.oauth.setup(connector.id).canBeginAuthorization) {
                val configure = rememberConnectorAction(hub, configure = true)
                TextButton({ configure(app) }) { Text(stringResource(R.string.ui_connector_ecosystem_sheets_app_configuration)) }
            }
        }
        Text(stringResource(R.string.ui_cap_example), style = MaterialTheme.typography.titleSmall)
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            prompts.forEachIndexed { i, prompt ->
                Surface(shape = SunaroRadius.Md, color = visuals.materials.card,
                    border = BorderStroke(.5.dp, if (selected == i) MaterialTheme.colorScheme.onSurface
                        else visuals.materials.hairline)) {
                    Row(Modifier.fillMaxWidth().selectable(selected == i, role = Role.RadioButton) { selected = i }
                        .padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(prompt, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        if (i == selected) SunaroIcon(SunaroIcons.Check, null, size = 18.dp)
                    }
                }
            }
        }
        if (!canStart) HubHint(stringResource(R.string.ui_connected_apps_finish_current_action_before_starting))
    }
}

/** All entry points share the same live OAuth checks. Opening a detail view never starts a grant. */
@Composable
internal fun rememberConnectorAction(
    hub: NimConnectorHub, reconcile: (suspend () -> String)? = null, configure: Boolean = false
): (HubApp) -> Unit {
    val browser = LocalUriHandler.current
    val state by hub.overview.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableStateOf<HubApp?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val close = { page = null }
    val scope = rememberCoroutineScope()
    var launching by remember { mutableStateOf(false) }
    page?.let { app ->
        when (app) {
            HubApp.MCP -> McpManagerSheet(hub, state.mcpServers, close)
            HubApp.PROXY -> ProxyMailboxSheet(hub, state, close)
            HubApp.PC -> RemotePcSheet(hub, state, close)
            HubApp.SYNC -> DeviceSyncSheet(hub, state, close, reconcile)
            else -> state.oauthApps.find { it.id == app.oauthId }?.let { OAuthConnectorDetailSheet(hub, it, close) }
        }
    }
    error?.let { message ->
        AlertDialog(onDismissRequest = { error = null }, text = { Text(message) },
            confirmButton = { TextButton({ error = null }) { Text(stringResource(R.string.action_close)) } })
    }
    return { app ->
        val id = app.oauthId
        if (!configure && id != null && hub.oauth.setup(id).canBeginAuthorization &&
            hub.oauth.snapshot(id).status in setOf(OAuthSessionStatus.DISCONNECTED, OAuthSessionStatus.EXPIRED)) {
            if (!launching) {
                launching = true
                scope.launch {
                    try {
                        error = launchConnectorAuthorization(hub, id, open = browser::openUri)
                        if (error != null) page = app
                    } finally {
                        launching = false
                    }
                }
            }
        } else page = app
    }
}
