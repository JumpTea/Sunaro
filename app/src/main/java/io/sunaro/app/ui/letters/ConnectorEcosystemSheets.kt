// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import io.sunaro.app.R
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import io.sunaro.app.core.connectors.ConnectorHubOverview
import io.sunaro.app.core.connectors.ConnectorScopes
import io.sunaro.app.core.connectors.McpAuditReceipt
import io.sunaro.app.core.connectors.McpRiskLevel
import io.sunaro.app.core.connectors.McpServerTile
import io.sunaro.app.core.connectors.NimConnectorHub
import io.sunaro.app.core.connectors.OAuthAppTile
import io.sunaro.app.core.connectors.oauth.ConnectorAction
import io.sunaro.app.core.connectors.oauth.ConnectorCatalog
import io.sunaro.app.core.connectors.oauth.ConnectorSetupState
import io.sunaro.app.core.connectors.oauth.OAuthSessionStatus
import io.sunaro.app.core.connectors.oauth.OAuthStart
import io.sunaro.app.core.connectors.remote.RemotePcState
import io.sunaro.app.core.emanator
import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import io.sunaro.app.core.sync.AgentProxyAddress
import io.sunaro.app.core.sync.ProxyMailGuard
import io.sunaro.app.ui.panels.PreferenceDetail
import io.sunaro.app.ui.panels.PreferenceGroup
import io.sunaro.app.ui.panels.PreferenceIcons
import io.sunaro.app.ui.panels.PreferenceToggle
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.theme.*
import java.net.URI
import java.text.DateFormat
import java.util.Date
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun OAuthAppTile.connectionLabel() = ConnectorScopes.oauthScope(this).statusLabel

internal fun RemotePcState.bridgeLabel() = when (this) {
    RemotePcState.UNPAIRED -> uiString(R.string.ui_connector_ecosystem_sheets_unpaired)
    RemotePcState.CONNECTED -> uiString(R.string.ui_connector_ecosystem_sheets_connected)
    RemotePcState.OFFLINE, RemotePcState.DISCONNECTED -> uiString(R.string.ui_connector_ecosystem_sheets_offline)
    RemotePcState.REVOKED -> uiString(R.string.ui_connector_ecosystem_sheets_revoked)
}

internal suspend fun launchConnectorAuthorization(
    hub: NimConnectorHub, id: String, approved: Set<String> = emptySet(), open: (String) -> Unit
): String? {
    val outcome = try {
        withContext(Dispatchers.IO) { hub.beginOAuthAuthorization(id, approved) }
    } catch (cancel: CancellationException) {
        hub.cancelOAuthAuthorization(id)
        throw cancel
    } catch (_: Exception) {
        return uiString(R.string.ui_connector_ecosystem_sheets_cannot_start_authorization_check_client)
    }
    return when (outcome) {
        is OAuthStart.Ready -> if (attempt { open(outcome.request.authorizationUrl) }) null else {
            hub.cancelOAuthAuthorization(id)
            uiString(R.string.ui_connector_ecosystem_sheets_cannot_open_authorization_page_check)
        }
        is OAuthStart.NeedsSetup -> outcome.setup.message
    }
}

@Composable
internal fun OAuthConnectorDetailSheet(hub: NimConnectorHub, app: OAuthAppTile, dismiss: () -> Unit) {
    val connector = ConnectorCatalog.find(app.id)
    val browser = LocalUriHandler.current
    val config = hub.oauthConfig(app.id)
    var clientId by remember(app.id) { mutableStateOf(config.clientId.orEmpty()) }
    var brokerUrl by remember(app.id) { mutableStateOf(config.brokerUrl.orEmpty()) }
    var redirect by remember(app.id) { mutableStateOf(hub.oauthRedirect(app.id)) }
    val edited = clientId.trim() != config.clientId.orEmpty() ||
        brokerUrl.trim().trimEnd('/') != config.brokerUrl.orEmpty() || redirect != hub.oauthRedirect(app.id)
    var launching by remember(app.id) { mutableStateOf(false) }
    var error by remember(app.id) { mutableStateOf<String?>(null) }
    var saved by remember(app.id) { mutableStateOf(false) }
    var disconnecting by remember(app.id) { mutableStateOf(false) }
    val disconnectScope = rememberCoroutineScope()
    val scope = remember(app) { ConnectorScopes.oauthScope(app) }
    val session = remember(hub, app) { hub.oauth.snapshot(app.id) }
    val pending = session.status == OAuthSessionStatus.AUTHORIZATION_PENDING
    val refreshing = session.status == OAuthSessionStatus.REFRESHING
    LaunchedEffect(hub) { hub.workflows.bindWorkspaceOAuth(hub.oauth) }
    SunaroSheet(app.displayName, dismiss) {
        if (app.id == ConnectorCatalog.FEISHU) HubHint(uiString(R.string.ui_cap_feishu_pkce))
        else if (connector?.requiresBroker == true) HubHint(uiString(R.string.ui_cap_broker_help))
        else if (app.setupState == ConnectorSetupState.NEEDS_CONFIGURATION) HubHint(uiString(R.string.ui_cap_client))
        PreferenceGroup(uiString(R.string.ui_connected_apps_connection_status)) {
            PreferenceDetail(SunaroIcons.Link, scope.statusLabel, app.statusDetail)
        }
        PreferenceGroup(uiString(R.string.ui_connector_ecosystem_sheets_permissions_access)) {
            PreferenceDetail(SunaroIcons.Search, uiString(R.string.ui_connector_ecosystem_sheets_read_access), scope.readScope)
            PreferenceDetail(SunaroIcons.Note, uiString(R.string.ui_connector_ecosystem_sheets_write_access), scope.writeScope)
            PreferenceDetail(
                SunaroIcons.Link,
                uiString(R.string.ui_connector_ecosystem_sheets_authorization),
                scope.reauthHint ?: when {
                    app.approvalCount == 0 -> uiString(R.string.ui_connector_ecosystem_sheets_identity_only_no_write_access)
                    else -> uiString(R.string.ui_connector_ecosystem_sheets_only_read_access_requested_here)
                }
            )
        }
        if (connector == null) {
            ConnectorError(uiString(R.string.ui_connector_ecosystem_sheets_cannot_load_official_settings_try))
            return@SunaroSheet
        }
        ConnectorSection(uiString(R.string.ui_connector_ecosystem_sheets_app_configuration)) {
            ConnectorText(when {
                !connector.supportsPkce -> uiString(R.string.ui_connector_ecosystem_sheets_pkce_unavailable_managed_proxy_must)
                connector.requiresBroker -> uiString(R.string.ui_connector_ecosystem_sheets_supports_pkce_s256_managed_proxy)
                else -> uiString(R.string.ui_connector_ecosystem_sheets_supports_pkce_s256_verify_callback)
            })
            connector.setupNotes.forEach { ConnectorText(it) }
            if (connector.requiresBroker) {
                ConnectorText(uiString(R.string.ui_connector_ecosystem_sheets_register_proxy_callback_provider_store))
            }
            SelectionContainer { ConnectorText(uiString(R.string.ui_connector_ecosystem_sheets_default_callback_example_n, redirect)) }
            ConnectorText(uiString(R.string.ui_connector_ecosystem_sheets_check_that_provider_allows_address))
            var linkError by remember { mutableStateOf(false) }
            listOf(uiString(R.string.ui_connector_ecosystem_sheets_developer_console) to connector.consoleUrl, uiString(R.string.ui_connector_ecosystem_sheets_official_docs) to connector.documentationUrl)
                .forEach { (label, url) ->
                    ConnectorButton(label) { linkError = !attempt { browser.openUri(url) } }
                }
            if (linkError) ConnectorError(uiString(R.string.ui_connector_ecosystem_sheets_cannot_open_link_check_browser))
            if (session.status == OAuthSessionStatus.DISCONNECTED) {
                val idLabel = when (connector.id) {
                    ConnectorCatalog.WECHAT_OPEN -> "AppID"
                    ConnectorCatalog.WECOM -> "CorpID"
                    else -> "Client ID"
                }
                ConnectorText(uiString(R.string.ui_connector_ecosystem_sheets_enter_only_public_keep_secrets, idLabel))
                ConnectorField(idLabel, clientId, KeyboardType.Ascii) {
                    clientId = it
                    saved = false
                    error = null
                }
                if (app.id in ConnectorCatalog.brokerIds) {
                    ConnectorField(uiString(R.string.ui_oauth_broker_url), brokerUrl, KeyboardType.Uri) {
                        brokerUrl = it
                        saved = false
                        error = null
                    }
                    ConnectorText(uiString(R.string.ui_oauth_trusted_broker))
                    val alternate = if (redirect == ConnectorCatalog.CALLBACK_URI_EXAMPLE)
                        io.sunaro.app.core.connectors.oauth.ConnectorLoopbackCallback.DEFAULT_REDIRECT
                    else ConnectorCatalog.CALLBACK_URI_EXAMPLE
                    ConnectorButton(uiString(R.string.ui_oauth_switch_redirect, alternate)) {
                        redirect = alternate
                        saved = false
                        error = null
                    }
                }
                if (saved && !edited) ConnectorText(uiString(R.string.ui_connector_ecosystem_sheets_saved, idLabel))
                ConnectorButton(uiString(R.string.ui_connector_ecosystem_sheets_save, idLabel), enabled = clientId.isNotBlank()) {
                    val id = clientId.trim()
                    when {
                        !ConnectorCatalog.isUsableClientId(id) || !OutboundPrivacyGateway.isSafe(id) ->
                            error = uiString(R.string.ui_connector_ecosystem_sheets_copy_valid_public_from_console, idLabel)
                        attempt {
                            val setup = hub.configureOAuthClient(app.id, id, redirect, brokerUrl)
                            check(setup.state != ConnectorSetupState.NEEDS_CONFIGURATION)
                        } -> {
                            clientId = id
                            error = null
                            saved = true
                        }
                        else -> error = uiString(R.string.ui_connector_ecosystem_sheets_settings_unsaved_check_callback_url, idLabel)
                    }
                }
            }
            ConnectorError(error)
            if (app.setupState == ConnectorSetupState.READY && !refreshing) {
                val authLabel = when {
                    pending -> uiString(R.string.ui_connector_ecosystem_sheets_restart_pkce_authorization)
                    app.connected || app.needsReauth -> uiString(R.string.ui_connector_ecosystem_sheets_reauthorize_pkce)
                    else -> uiString(R.string.ui_connector_ecosystem_sheets_authorize_pkce)
                }
                fun authorize(approved: Set<String>) {
                    if (launching) return
                    launching = true
                    disconnectScope.launch {
                        try {
                            error = launchConnectorAuthorization(hub, app.id, approved, browser::openUri)
                        } finally {
                            launching = false
                        }
                    }
                }
                ConnectorButton(authLabel, enabled = !disconnecting && !edited && !launching) { authorize(emptySet()) }
                if (app.connected && connector.id in ConnectorCatalog.brokerIds && connector.supportsPkce) {
                    connector.approvalActions.filterNot { session.scopes.containsAll(it.scopes) }.forEach { action ->
                        ConnectorButton(uiString(R.string.ui_oauth_request_write, action.title),
                            enabled = !disconnecting && !launching) { authorize(setOf(action.id)) }
                    }
                }
            }
            if (disconnecting) ConnectorText(uiString(R.string.ui_connector_ecosystem_sheets_disconnecting))
            else if (session.status != OAuthSessionStatus.DISCONNECTED) {
                ConfirmRemoval(uiString(R.string.ui_connector_ecosystem_sheets_disconnect), uiString(R.string.ui_connector_ecosystem_sheets_clear_local_sessions_pending_requests)) {
                    disconnecting = true
                    error = null
                    disconnectScope.launch {
                        try {
                            withContext(Dispatchers.IO) { hub.disconnectOAuth(app.id) }
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (_: Exception) {
                            error = uiString(R.string.ui_connector_ecosystem_sheets_cannot_confirm_local_access_was)
                        } finally {
                            disconnecting = false
                        }
                    }
                }
            }
        }
        val granted = if (session.connected) session.scopes else emptySet()
        ActionList(uiString(R.string.ui_connector_ecosystem_sheets_read_only_permissions), connector.readOnlyActions, granted)
        ActionList(uiString(R.string.ui_connector_ecosystem_sheets_approval_required), connector.approvalActions, granted)
        PreferenceGroup(uiString(R.string.ui_connector_ecosystem_sheets_official_endpoints)) {
            SelectionContainer {
                Column {
                    PreferenceDetail(SunaroIcons.Link, uiString(R.string.ui_connector_ecosystem_sheets_authorization_2), connector.authorizationEndpoint)
                    PreferenceDetail(SunaroIcons.Link, uiString(R.string.ui_connector_ecosystem_sheets_token_exchange), connector.tokenEndpoint)
                    connector.refreshEndpoint?.let { PreferenceDetail(SunaroIcons.Link, uiString(R.string.ui_connector_ecosystem_sheets_refresh), it) }
                    connector.revocationEndpoint?.let { PreferenceDetail(SunaroIcons.Link, uiString(R.string.ui_connector_ecosystem_sheets_revoke), it) }
                }
            }
        }
    }
}

@Composable
private fun ActionList(title: String, actions: List<ConnectorAction>, granted: Set<String>) {
    ConnectorSection(uiString(R.string.ui_connector_ecosystem_sheets_permissions, title, actions.size)) {
        if (actions.isEmpty()) ConnectorText(uiString(R.string.ui_connector_ecosystem_sheets_no_permissions_type))
        actions.forEachIndexed { index, action ->
            if (index > 0) HorizontalDivider(color = LocalSunaroVisuals.current.materials.hairline)
            Text(action.title, style = MaterialTheme.typography.titleSmall)
            ConnectorText(action.scopes.joinToString(" · "))
            if (granted.containsAll(action.scopes)) ConnectorText(uiString(R.string.ui_connector_ecosystem_sheets_granted_session))
            action.note?.let { ConnectorText(it) }
        }
    }
}

@Composable
internal fun McpManagerSheet(hub: NimConnectorHub, servers: List<McpServerTile>, dismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var endpoint by remember { mutableStateOf("") }
    // Keep credentials out of saved instance state, feedback and server summaries.
    var token by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var added by remember { mutableStateOf(false) }
    SunaroSheet(uiString(R.string.ui_connected_apps_custom_mcp_servers), dismiss) {
        McpAuditHistory(hub, servers)
        servers.forEach { server ->
            key(server.id) { McpService(hub, server) }
        }
        ConnectorSection(uiString(R.string.ui_connector_ecosystem_sheets_new_server)) {
            ConnectorText(uiString(R.string.ui_connector_ecosystem_sheets_add_only_trusted_https_servers))
            ConnectorField(uiString(R.string.ui_connector_ecosystem_sheets_server_name), name) { name = it; error = null; added = false }
            ConnectorField(uiString(R.string.ui_connector_ecosystem_sheets_https_endpoint), endpoint, KeyboardType.Uri) { endpoint = it; error = null; added = false }
            ConnectorField(uiString(R.string.ui_connector_ecosystem_sheets_bearer_token_optional), token, KeyboardType.Password) {
                token = it
                error = null
                added = false
            }
            ConnectorError(error)
            if (added) ConnectorText(uiString(R.string.ui_connector_ecosystem_sheets_server_added_check_its_health))
            ConnectorButton(uiString(R.string.ui_connector_ecosystem_sheets_add_server), enabled = name.isNotBlank() && endpoint.isNotBlank()) {
                val url = endpoint.trim()
                val trimmedName = name.trim()
                val trimmedToken = token.trim()
                val uri = runCatching { URI(url) }.getOrNull()
                when {
                    trimmedName.isEmpty() || !validMcpName(trimmedName) ->
                        error = uiString(R.string.ui_connector_ecosystem_sheets_use_1_128_characters_without)
                    uri == null || !uri.scheme.equals("https", true) || uri.host.isNullOrBlank() ||
                        uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null ||
                        (uri.port != -1 && uri.port !in 1..65535) ->
                        error = uiString(R.string.ui_connector_ecosystem_sheets_use_https_valid_port_remove)
                    trimmedToken.any { it.code !in 33..126 } -> error = uiString(R.string.ui_connector_ecosystem_sheets_check_token_spaces_line_breaks)
                    attempt {
                        hub.registerMcpServer(UUID.randomUUID().toString(), trimmedName, url,
                            trimmedToken.ifEmpty { null }).getOrThrow()
                    } -> {
                        token = ""
                        name = ""
                        endpoint = ""
                        error = null
                        added = true
                    }
                    else -> error = uiString(R.string.ui_connector_ecosystem_sheets_could_not_add_server_check)
                }
            }
        }
    }
}

@Composable
private fun McpAuditHistory(hub: NimConnectorHub, servers: List<McpServerTile>) {
    var receipts by remember(hub, servers) { mutableStateOf(hub.mcp.auditReceipts(limit = 8)) }
    val format = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM) }
    ConnectorSection(uiString(R.string.ui_connector_ecosystem_sheets_recent_tool_calls_redacted_receipts)) {
        if (receipts.isEmpty()) ConnectorText(uiString(R.string.ui_connector_ecosystem_sheets_no_receipts_yet_unapproved_requests))
        receipts.forEachIndexed { index, receipt ->
            if (index > 0) HorizontalDivider(color = LocalSunaroVisuals.current.materials.hairline)
            val risk = when (receipt.risk) {
                McpRiskLevel.READ_ONLY -> uiString(R.string.ui_connector_ecosystem_sheets_read_only)
                McpRiskLevel.WRITE -> uiString(R.string.ui_connector_ecosystem_sheets_write)
                McpRiskLevel.HIGH_RISK -> uiString(R.string.ui_connector_ecosystem_sheets_high_risk)
            }
            val serverIndex = servers.indexOfFirst { it.id == receipt.serverId }
            val source = if (serverIndex >= 0) uiString(R.string.ui_connector_ecosystem_sheets_server, serverIndex + 1) else uiString(R.string.ui_connector_ecosystem_sheets_server_removed)
            Text("$source · ${format.format(Date(receipt.executedAtMs))} · $risk",
                style = MaterialTheme.typography.titleSmall)
            ConnectorText(receipt.auditDescription())
        }
        ConnectorButton(uiString(R.string.ui_connector_ecosystem_sheets_refresh_receipts)) { receipts = hub.mcp.auditReceipts(limit = 8) }
    }
}

private val auditToolName = Regex("[a-zA-Z0-9_.-]{1,80}")

/** McpClient records after approval. Failed receipts can include untrusted schema keys or RPC errors. */
internal fun McpAuditReceipt.auditDescription(): String {
    val name = toolName.takeIf { auditToolName.matches(it) && OutboundPrivacyGateway.isSafe(it) }
        ?: uiString(R.string.ui_connector_ecosystem_sheets_tool_name_hidden)
    val approval = if (approvalId.isBlank()) uiString(R.string.ui_connector_ecosystem_sheets_no_approval_record) else uiString(R.string.ui_connector_ecosystem_sheets_approval_verified)
    // The receipt has no separate validation flag. Never label an ambiguous failure as a pass.
    // Match the original audit tokens. Only the approved summary labels reach the view.
    val validationIssue = when {
        "缺少必填参数" in summary -> uiString(R.string.ui_audit_missing)
        "参数类型不匹配" in summary -> uiString(R.string.ui_audit_type)
        "包含潜在敏感信息" in summary -> uiString(R.string.ui_audit_sensitive)
        else -> null
    }
    val validation = when {
        succeeded -> uiString(R.string.ui_connector_ecosystem_sheets_valid_arguments_call_succeeded)
        summary == "工具返回错误" -> uiString(R.string.ui_connector_ecosystem_sheets_valid_arguments_call_failed)
        validationIssue != null -> uiString(R.string.ui_connector_ecosystem_sheets_invalid_arguments)
        else -> uiString(R.string.ui_connector_ecosystem_sheets_validation_call_failed)
    }
    val safeSummary = when {
        validationIssue != null -> validationIssue
        summary == "调用完成" && succeeded -> uiString(R.string.ui_audit_complete)
        summary == "工具返回错误" -> uiString(R.string.ui_audit_error)
        summary == "调用失败" -> uiString(R.string.ui_audit_failed)
        else -> uiString(R.string.ui_connector_ecosystem_sheets_details_hidden)
    }
    return uiString(R.string.ui_connector_ecosystem_sheets_n_receipt_summary, name, approval, validation, safeSummary)
}

@Composable
private fun McpService(hub: NimConnectorHub, server: McpServerTile) {
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val host = remember(server.endpoint) { runCatching { URI(server.endpoint).host }.getOrNull() }
    PreferenceGroup(server.name) {
        PreferenceToggle(SunaroIcons.Tiles, uiString(R.string.ui_connector_ecosystem_sheets_enable_server), server.enabled, { enabled ->
            error = if (attempt { hub.setMcpServerEnabled(server.id, enabled).getOrThrow() }) null
                else uiString(R.string.ui_connector_ecosystem_sheets_could_not_update_server_try)
        }, listOfNotNull(host, server.statusLabel, uiString(R.string.ui_connector_ecosystem_sheets_tools, server.toolCount)).joinToString(" · "))
        ConnectorBody {
            ConnectorError(error)
            ConnectorButton(if (checking) uiString(R.string.ui_connector_ecosystem_sheets_checking) else uiString(R.string.ui_connector_ecosystem_sheets_health_check), enabled = server.enabled && !checking) {
                checking = true
                error = null
                scope.launch {
                    try {
                        val health = withContext(Dispatchers.IO) { hub.checkMcpHealth(server.id) }
                        if (!health.healthy) error = uiString(R.string.ui_connector_ecosystem_sheets_health_check_failed_check_url)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        error = uiString(R.string.ui_connector_ecosystem_sheets_check_incomplete_verify_connectivity_retry)
                    } finally {
                        checking = false
                    }
                }
            }
            if (!checking) ConfirmRemoval(uiString(R.string.ui_connector_ecosystem_sheets_delete_server), uiString(R.string.ui_connector_ecosystem_sheets_you_ll_need_add_server)) {
                if (!attempt { check(hub.removeMcpServer(server.id)) }) error = uiString(R.string.ui_connector_ecosystem_sheets_could_not_delete_try_again)
            }
        }
    }
}

@Composable
internal fun RemotePcSheet(hub: NimConnectorHub, overview: ConnectorHubOverview, dismiss: () -> Unit) {
    val state = overview.remotePcState
    var failed by remember(state) { mutableStateOf(false) }
    SunaroSheet(uiString(R.string.ui_connected_apps_remote_pc_bridge), dismiss) {
        PreferenceGroup(uiString(R.string.ui_connector_ecosystem_sheets_pairing_status)) {
            PreferenceDetail(SunaroIcons.Keyboard, state.bridgeLabel(), when (state) {
                RemotePcState.UNPAIRED -> uiString(R.string.ui_connector_ecosystem_sheets_pair_computer_before_using_remote)
                RemotePcState.REVOKED -> uiString(R.string.ui_connector_ecosystem_sheets_bridge_access_revoked_pair_again)
                else -> overview.remotePcHostName ?: uiString(R.string.ui_connector_ecosystem_sheets_paired_computer)
            })
            PreferenceDetail(SunaroIcons.History, uiString(R.string.ui_connector_ecosystem_sheets_audit_log), uiString(R.string.ui_connector_ecosystem_sheets_entries, overview.remotePcAuditCount))
        }
        if (state != RemotePcState.UNPAIRED && state != RemotePcState.REVOKED) {
            ConnectorSection(uiString(R.string.ui_connector_ecosystem_sheets_access)) {
                if (failed) ConnectorError(uiString(R.string.ui_connector_ecosystem_sheets_could_not_revoke_access_check))
                ConfirmRemoval(uiString(R.string.ui_connector_ecosystem_sheets_unpair), uiString(R.string.ui_connector_ecosystem_sheets_computer_will_lose_bridge_access)) {
                    failed = !attempt { hub.revokeRemotePc() }
                }
            }
        }
    }
}

@Composable
internal fun ProxyMailboxSheet(hub: NimConnectorHub, overview: ConnectorHubOverview, dismiss: () -> Unit) {
    val current = overview.proxyMailboxAddress
    val mail = LocalContext.current.emanator().mailAccounts
    val scope = rememberCoroutineScope()
    var address by remember(current) { mutableStateOf(current.orEmpty()) }
    var error by remember(current) { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    var personal by remember(mail) { mutableStateOf<List<String>?>(null) }
    suspend fun checkDirectory(): List<String>? {
        checking = true
        try {
            val directory = mail.directory(retry = true)
            personal = directory.accounts.map { it.address }.takeIf { directory.unavailable == 0 }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            personal = null
        } finally {
            checking = false
        }
        return personal
    }
    LaunchedEffect(mail, overview.personalMailboxCount) { checkDirectory() }
    val conflict = personal?.let { accounts ->
        address.takeIf { it.isNotBlank() }?.let { ProxyMailGuard.checkIdentityConflict(it, accounts) }
    }
    fun update(value: String?) {
        if (attempt { hub.setProxyMailbox(value).getOrThrow() }) dismiss()
        else error = uiString(R.string.ui_connector_ecosystem_sheets_could_not_update_proxy_identity)
    }
    SunaroSheet(uiString(R.string.ui_connected_apps_proxy_mail_identity), dismiss) {
        PreferenceGroup(uiString(R.string.ui_connector_ecosystem_sheets_current_identity)) {
            PreferenceDetail(SunaroIcons.Envelope, current ?: uiString(R.string.ui_connector_ecosystem_sheets_unset),
                uiString(R.string.ui_connector_ecosystem_sheets_isolated_from_personal_sending_accounts, personal?.size ?: overview.personalMailboxCount))
        }
        ConnectorSection(uiString(R.string.ui_connector_ecosystem_sheets_sending_safeguards)) {
            ConnectorText(uiString(R.string.ui_connector_ecosystem_sheets_proxy_mail_can_receive_reply))
            ConnectorText(uiString(R.string.ui_connector_ecosystem_sheets_changing_sender_requires_separate_confirmation))
            ConnectorText(uiString(R.string.ui_connector_ecosystem_sheets_identity_content_sensitive_data_are))
            val currentConflict = current?.let { raw -> personal?.let { ProxyMailGuard.checkIdentityConflict(raw, it) } }
            when {
                checking -> ConnectorText(uiString(R.string.ui_connector_ecosystem_sheets_checking_personal_mail))
                personal == null -> {
                    ConnectorError(uiString(R.string.ui_connector_ecosystem_sheets_some_personal_accounts_are_unreadable))
                    ConnectorButton(uiString(R.string.ui_connector_ecosystem_sheets_recheck)) { scope.launch { checkDirectory() } }
                }
                currentConflict != null -> ConnectorError(currentConflict)
                current == null -> ConnectorText(uiString(R.string.ui_connector_ecosystem_sheets_address_must_differ_from_every))
                else -> ConnectorText(uiString(R.string.ui_connector_ecosystem_sheets_proxy_address_differs_from_all))
            }
        }
        ConnectorSection(uiString(R.string.ui_connector_ecosystem_sheets_set_proxy_address)) {
            ConnectorText(uiString(R.string.ui_connector_ecosystem_sheets_enter_an_assigned_address_such))
            ConnectorField(uiString(R.string.ui_connector_ecosystem_sheets_proxy_mailbox), address, KeyboardType.Email) { address = it; error = null }
            val parsed = AgentProxyAddress.parse(address)
            ConnectorError(error ?: conflict?.takeUnless { parsed?.address == current })
            ConnectorButton(uiString(R.string.ui_connector_ecosystem_sheets_save_address), enabled = !checking && personal != null && conflict == null &&
                parsed != null && parsed.address != current) {
                val candidate = parsed?.address ?: return@ConnectorButton
                scope.launch {
                    val accounts = checkDirectory() ?: return@launch
                    if (AgentProxyAddress.parse(address)?.address != candidate) return@launch
                    error = ProxyMailGuard.checkIdentityConflict(candidate, accounts)
                    if (error == null) update(candidate)
                }
            }
            if (current != null && !checking) ConfirmRemoval(uiString(R.string.ui_connector_ecosystem_sheets_clear_proxy_address), uiString(R.string.ui_connector_ecosystem_sheets_disables_proxy_identity_personal_accounts)) {
                update(null)
            }
        }
    }
}

@Composable
internal fun DeviceSyncSheet(
    hub: NimConnectorHub,
    overview: ConnectorHubOverview,
    dismiss: () -> Unit,
    onReconcile: (suspend () -> String)? = null
) {
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    var reconciling by remember { mutableStateOf(false) }
    var reconcileResult by remember { mutableStateOf<String?>(null) }
    SunaroSheet(uiString(R.string.ui_connected_apps_encrypted_device_sync), dismiss) {
        PreferenceGroup(uiString(R.string.ui_connector_ecosystem_sheets_sync_settings)) {
            PreferenceToggle(PreferenceIcons.Cloud, uiString(R.string.ui_connector_ecosystem_sheets_enable_encrypted_sync), overview.syncEnabled, {
                failed = !attempt { hub.setSyncEnabled(it) }
            }, uiString(R.string.ui_connector_ecosystem_sheets_end_end_aes_gcm_encryption))
            if (failed) ConnectorBody { ConnectorError(uiString(R.string.ui_connector_ecosystem_sheets_sync_settings_unsaved_try_again)) }
            HorizontalDivider(color = LocalSunaroVisuals.current.materials.hairline)
            PreferenceDetail(SunaroIcons.Device, uiString(R.string.ui_connector_ecosystem_sheets_local_device_id), overview.syncDeviceId)
            PreferenceDetail(PreferenceIcons.Clock, uiString(R.string.ui_connector_ecosystem_sheets_pending_sync), uiString(R.string.ui_connector_ecosystem_sheets_items, overview.syncPendingCount))
        }
        ConnectorSection(uiString(R.string.ui_connector_ecosystem_sheets_cross_device_continuity)) {
            ConnectorText(uiString(R.string.ui_connector_ecosystem_sheets_reconnect_task_fingerprints_identify_matching))
            reconcileResult?.let { ConnectorText(it) }
            if (onReconcile != null) {
                ConnectorButton(
                    label = if (reconciling) uiString(R.string.ui_connector_ecosystem_sheets_verifying) else uiString(R.string.ui_cap_sync_approve),
                    enabled = overview.syncEnabled && !reconciling
                ) {
                    reconciling = true
                    scope.launch {
                        try {
                            reconcileResult = onReconcile()
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (_: Exception) {
                            reconcileResult = uiString(R.string.ui_connector_ecosystem_sheets_verification_incomplete_try_later)
                        } finally {
                            reconciling = false
                        }
                    }
                }
            }
        }
    }
}

private fun validMcpName(name: String): Boolean {
    if (name.length > 128) return false
    var index = 0
    while (index < name.length) {
        val char = name[index]
        if (Character.isISOControl(char) || Character.getType(char) == Character.FORMAT.toInt()) return false
        if (char.isHighSurrogate()) {
            if (index + 1 >= name.length || !name[index + 1].isLowSurrogate()) return false
            index += 2
        } else if (char.isLowSurrogate()) {
            return false
        } else {
            index++
        }
    }
    return true
}

// Provider exceptions may include request details. Only show local, action-specific messages.
private inline fun attempt(action: () -> Unit): Boolean = try {
    action()
    true
} catch (cancel: CancellationException) {
    throw cancel
} catch (_: Exception) {
    false
}

@Composable
private fun ConnectorSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    PreferenceGroup(title) { ConnectorBody(content) }
}

@Composable
private fun ConnectorBody(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = SunaroSpace.lg, vertical = SunaroSpace.sm),
        verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm), content = content)
}

@Composable
private fun ConnectorText(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
}

@Composable
private fun ConnectorError(message: String?) {
    if (message == null) return
    Surface(shape = SunaroRadius.Sm, color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer) {
        Text(message, Modifier.fillMaxWidth().padding(SunaroSpace.md)
            .semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun ConnectorField(label: String, value: String, type: KeyboardType = KeyboardType.Text,
    change: (String) -> Unit) {
    OutlinedTextField(value, change, Modifier.fillMaxWidth().heightIn(min = 56.dp),
        label = { Text(label) }, singleLine = true, shape = SunaroRadius.Sm,
        keyboardOptions = KeyboardOptions(keyboardType = type),
        visualTransformation = if (type == KeyboardType.Password) PasswordVisualTransformation()
            else VisualTransformation.None)
}

@Composable
private fun ConnectorButton(label: String, enabled: Boolean = true, destructive: Boolean = false,
    action: () -> Unit) {
    OutlinedButton(action, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = enabled,
        shape = SunaroRadius.Pill) {
        Text(label, color = if (destructive) MaterialTheme.colorScheme.error else LocalContentColor.current)
    }
}

@Composable
private fun ConfirmRemoval(label: String, warning: String, action: () -> Unit) {
    var confirming by remember { mutableStateOf(false) }
    if (confirming) {
        ConnectorText(warning)
        ConnectorButton(uiString(R.string.ui_capture_sheet_cancel)) { confirming = false }
    }
    ConnectorButton(if (confirming) uiString(R.string.ui_connector_ecosystem_sheets_confirm, label) else label, destructive = true) {
        if (confirming) {
            confirming = false
            action()
        } else confirming = true
    }
}
