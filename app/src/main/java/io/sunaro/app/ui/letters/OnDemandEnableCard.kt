// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.connectors.*
import io.sunaro.app.core.connectors.oauth.ConnectorCatalog
import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import io.sunaro.app.ui.panels.SettingsGroupCard
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.*
import io.sunaro.app.uiString
import kotlinx.coroutines.*

/** A local UI decision only. A provider mention is never forwarded to model intent inference. */
internal fun SunaroViewModel.chatCapability(text: String): Capability? {
    WorkspaceActionParser.parse(text)?.let { proposal -> return HubApp.entries.find { it.oauthId == proposal.providerId } }
    val match = CapabilityRequests.match(text) ?: when (val command = NimConnectorCommands.parseDirect(text)) {
        is NimConnectorCommands.ConnectorCommand.WorkspaceRecent -> HubApp.entries.find { it.oauthId == command.providerId }
        NimConnectorCommands.ConnectorCommand.McpList -> HubApp.MCP
        NimConnectorCommands.ConnectorCommand.ProxyMailStatus -> HubApp.PROXY
        NimConnectorCommands.ConnectorCommand.DeviceSyncStatus -> HubApp.SYNC
        NimConnectorCommands.ConnectorCommand.RemotePcStatus -> HubApp.PC
        else -> if (NimHome.parse(text, worldNodes.value) == NimHome.Missing) DeviceCapability.HOME else null
    }
    if (match is DeviceCapability && match != DeviceCapability.DIAL && match.enabled(this)) return null
    return match
}

@Composable
internal fun OnDemandEnableCard(
    vm: SunaroViewModel, capability: Capability, reconcile: (suspend () -> String)? = null, dismiss: () -> Unit
) = OnDemandEnableCard(vm, capability, reconcile, prompt = "", dismiss = dismiss)

@Composable
internal fun OnDemandEnableCard(
    vm: SunaroViewModel, capability: Capability, reconcile: (suspend () -> String)? = null,
    prompt: String = "", write: WorkspaceWriteState? = rememberWorkspaceWrite(prompt), dismiss: () -> Unit
) {
    key(capability, prompt) {
        when (capability) {
            is DeviceCapability -> DeviceControl(vm, capability) { active, action ->
                val dial = capability == DeviceCapability.DIAL
                EnableCard(capability, if (dial) R.string.ui_cap_dial_open else R.string.ui_cap_allow,
                    dismiss, action, granted = active && !dial)
            }
            is HubApp -> {
                val hub = vm.core.connectorHub
                val state by hub.overview.collectAsStateWithLifecycle()
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { hub.refresh() }
                val connect = rememberConnectorAction(hub, reconcile)
                val connected = capability.connected(state)
                if (write != null && write.providerId == capability.oauthId && (connected || write.job != null)) {
                    WorkspaceWriteCard(vm, capability, write, dismiss)
                } else if (connected) {
                    ConnectedResult(vm, capability, state, dismiss) { connect(capability) }
                } else EnableCard(capability, R.string.ui_cap_go, dismiss, { connect(capability) })
            }
        }
    }
}

@Composable
internal fun EnableCard(
    item: Capability, label: Int, dismiss: () -> Unit, allow: () -> Unit, granted: Boolean = false,
    busy: Boolean = false, detail: String? = null
) {
    SettingsGroupCard {
        val icon = when (item) {
            is DeviceCapability -> item.icon()
            is HubApp -> item.icon()
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SunaroIcon(icon, null, size = 20.dp)
            Text(stringResource(item.title), style = MaterialTheme.typography.titleMedium)
        }
        Text(stringResource(if (granted) R.string.ui_cap_retry else item.reason),
            style = MaterialTheme.typography.bodyMedium)
        if (detail != null) HubHint(detail)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!granted) FilledTonalButton(allow, enabled = !busy) { Text(stringResource(label)) }
            TextButton(dismiss, enabled = !busy) {
                Text(stringResource(if (granted) R.string.action_close else R.string.ui_cap_later))
            }
        }
    }
}

@Composable
private fun ConnectedResult(
    vm: SunaroViewModel, app: HubApp, state: ConnectorHubOverview, close: () -> Unit, manage: () -> Unit
) {
    val hub = vm.core.connectorHub
    val scope = rememberCoroutineScope()
    val box by vm.core.letters.state.collectAsStateWithLifecycle()
    val paused = box.paused
    val revision = box.pauseRevision
    val tile = state.oauthApps.find { it.id == app.oauthId }
    var result by remember(tile, revision) { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { job?.cancel(); result = null }
    val summary = when (app) {
        HubApp.MCP -> state.mcpServers.filter { it.enabled }.let {
            stringResource(R.string.ui_cap_mcp_count, it.size, it.sumOf { server -> server.toolCount })
        }
        HubApp.PROXY -> stringResource(R.string.ui_connected_apps_separate_sending_identity_isolated_from)
        HubApp.SYNC -> stringResource(R.string.ui_cap_sync_count, stringResource(R.string.ui_cap_on), state.syncPendingCount)
        HubApp.PC -> stringResource(R.string.ui_cap_pc_count, state.remotePcState.bridgeLabel(), state.remotePcAuditCount)
        else -> tile?.statusDetail.orEmpty()
    }
    SettingsGroupCard {
        Text(stringResource(app.title), style = MaterialTheme.typography.titleMedium)
        Text(summary, style = MaterialTheme.typography.bodyMedium)
        val id = app.oauthId
        if (id != null && hub.workflows.resolveClient(id) != null && !paused) {
            FilledTonalButton({
                job = scope.launch {
                    try {
                        val answer = withContext(Dispatchers.IO) {
                            check(vm.core.letters.canAct(revision))
                            hub.recentReadOnly(id)
                        }
                        if (vm.core.letters.canAct(revision) && hub.oauth.snapshot(id).connected) result = answer
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        result = uiString(R.string.ui_cap_read_failed)
                    } finally {
                        job = null
                        hub.refresh()
                    }
                }
            }, enabled = job == null) { Text(stringResource(R.string.ui_cap_read_count)) }
        }
        result?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        FlowRow {
            TextButton(manage) { Text(stringResource(R.string.ui_cap_manage)) }
            TextButton(close) { Text(stringResource(R.string.action_close)) }
        }
    }
}

/** Fixed read endpoint only. No user-supplied arguments, write executor, history or model context. */
private suspend fun NimConnectorHub.recentReadOnly(id: String): String {
    val connector = ConnectorCatalog.require(id)
    check(oauth.setup(id).canBeginAuthorization)
    val token = oauth.accessToken(id)
    val grant = oauth.snapshot(id)
    check(grant.connected && grant.scopes.containsAll(connector.workspaceScopes()))
    val client = checkNotNull(workflows.resolveClient(id))
    val items = client.listRecentItems(token, 5).getOrThrow()
    currentCoroutineContext().ensureActive()
    check(grant == oauth.snapshot(id))
    if (items.isEmpty()) return uiString(R.string.ui_cap_read_empty)
    return uiString(R.string.ui_cap_read_recent) + "\n" + items.take(5).joinToString("\n") {
        OutboundPrivacyGateway.redactText(it.title + " · " + it.summary)
            .replace(token, "…").replace('\n', ' ').take(200).dropLastWhile(Char::isHighSurrogate)
    }
}
