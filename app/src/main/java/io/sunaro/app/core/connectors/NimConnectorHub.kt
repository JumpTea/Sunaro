// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors

import io.sunaro.app.BuildConfig
import io.sunaro.app.R
import io.sunaro.app.uiString
import io.sunaro.app.core.connectors.oauth.*
import io.sunaro.app.core.connectors.providers.*
import io.sunaro.app.core.connectors.proactive.ProactiveFollowupEngine
import io.sunaro.app.core.connectors.remote.RemotePcBridge
import io.sunaro.app.core.connectors.remote.RemotePcHost
import io.sunaro.app.core.connectors.remote.RemotePcPairingInvite
import io.sunaro.app.core.connectors.remote.RemotePcState
import io.sunaro.app.core.connectors.workflow.ConnectorWorkflowEngine
import io.sunaro.app.core.connectors.workflow.WorkflowSnapshot
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.store.SecretStore
import io.sunaro.app.core.sync.AgentProxyAddress
import io.sunaro.app.core.sync.DeviceSyncEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class OAuthAppTile(
    val id: String,
    val displayName: String,
    val provider: String,
    val summary: String,
    val setupState: ConnectorSetupState,
    val connected: Boolean,
    val statusLabel: String,
    val statusDetail: String,
    val readOnlyCount: Int,
    val approvalCount: Int,
    val consoleUrl: String,
    val documentationUrl: String,
    val setupNotes: List<String>,
    val needsReauth: Boolean = false
)

data class McpServerTile(
    val id: String,
    val name: String,
    val endpoint: String,
    val enabled: Boolean,
    val healthy: Boolean?,
    val toolCount: Int,
    val statusLabel: String
)

data class ConnectorHubOverview(
    val oauthApps: List<OAuthAppTile>,
    val mcpServers: List<McpServerTile>,
    val remotePcState: RemotePcState,
    val remotePcHostName: String?,
    val remotePcAuditCount: Int,
    val proxyMailboxAddress: String?,
    val personalMailboxCount: Int,
    val syncEnabled: Boolean,
    val syncPendingCount: Int,
    val syncDeviceId: String,
    val activeWorkflowCount: Int,
    val pendingApprovalCount: Int
)

@Serializable
private data class HubSettings(
    val deviceId: String = UUID.randomUUID().toString(),
    val syncEnabled: Boolean = false,
    val proxyAddress: String? = null,
    val clientIds: Map<String, String> = emptyMap(),
    val redirects: Map<String, String> = emptyMap(),
    val brokerUrls: Map<String, String> = emptyMap()
)

private const val SETTINGS_FILE = "nim_connector_hub"

/** Call refresh after changing a non-observable engine directly, e.g. after an OAuth callback. */
class NimConnectorHub internal constructor(
    private val store: JsonStore? = null,
    secrets: SecretStore? = null,
    private val clock: () -> Long,
    transport: OAuthTokenTransport,
    publicBroker: String,
    publicClients: Map<String, String>,
    val workflows: ConnectorWorkflowEngine,
) : AutoCloseable {
    constructor(
        store: JsonStore? = null,
        secrets: SecretStore? = null,
        clock: () -> Long = System::currentTimeMillis,
        transport: OAuthTokenTransport = OAuthHttpTokenTransport(),
        publicBroker: String = BuildConfig.OAUTH_BROKER_URL,
        publicClients: Map<String, String> = mapOf(
            ConnectorCatalog.FEISHU to BuildConfig.OAUTH_FEISHU_CLIENT_ID,
            ConnectorCatalog.DINGTALK to BuildConfig.OAUTH_DINGTALK_CLIENT_ID,
            ConnectorCatalog.GOOGLE_GMAIL to BuildConfig.OAUTH_GOOGLE_CLIENT_ID,
            ConnectorCatalog.GOOGLE_CALENDAR to BuildConfig.OAUTH_GOOGLE_CLIENT_ID,
            ConnectorCatalog.GOOGLE_DRIVE to BuildConfig.OAUTH_GOOGLE_CLIENT_ID
        )
    ) : this(store, secrets, clock, transport, publicBroker, publicClients, ConnectorWorkflowEngine(clock = clock))

    private var settings = store?.read(SETTINGS_FILE, HubSettings.serializer())
        ?: HubSettings().also { store?.write(SETTINGS_FILE, HubSettings.serializer(), it) }
    private val clients = ConcurrentHashMap<String, OAuthClientConfig>().apply {
        for (app in ConnectorCatalog.all) {
            val id = app.id
            val clientId = settings.clientIds[id] ?: publicClients[id]?.takeIf(ConnectorCatalog::isUsableClientId)
            val base = if (id in ConnectorCatalog.brokerIds) settings.brokerUrls[id] ?: publicBroker else ""
            val broker = base.trim().takeIf(::validBrokerUrl)?.trimEnd('/')
            put(id, OAuthClientConfig(id, clientId, brokerUrl = broker))
        }
    }
    private val callbacks = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val listeners = mutableMapOf<String, Pair<ConnectorLoopbackCallback, Job>>()
    private val exchanging = mutableSetOf<String>()
    private val failedLogins = mutableSetOf<String>()
    @Volatile private var closed = false
    private val consumedWrites = mutableMapOf<String, Long>()

    internal fun oauthConfig(id: String) = requireNotNull(clients[id]) { "Unknown connector" }

    @Synchronized
    internal fun oauthRedirect(id: String) = settings.redirects[id] ?: ConnectorCatalog.defaultRedirect(id)
    private var syncEngine: DeviceSyncEngine? = null
    @Volatile private var lastPersonalCount = 0

    val mcp = McpRegistry(approvals = McpApprovalAuthority(clock = clock), clock = clock)
    val oauth = OAuthSessionManager(
        transport = transport,
        configs = clients,
        store = secrets?.let(::SecretStoreOAuthTokenStore) ?: InMemoryOAuthTokenStore(),
        clock = clock
    )
    val remotePc = RemotePcBridge(clock = clock)
    init { workflows.bindWorkspaceOAuth(oauth) }
    val proactive = ProactiveFollowupEngine()

    private val current = MutableStateFlow(snapshot())
    val overview: StateFlow<ConnectorHubOverview> = current.asStateFlow()

    // Workflow publication runs under the engine lock. Only project the in-memory counts here.
    private val observation = CoroutineScope(Dispatchers.Unconfined).launch {
        workflows.snapshots.collect {
            synchronized(this@NimConnectorHub) {
                current.value = current.value.withWorkflows(workflows.snapshots.value.values)
            }
        }
    }

    override fun close() {
        synchronized(this) {
            closed = true
            clients.keys.forEach(::cancelOAuthAuthorization)
        }
        callbacks.cancel()
        observation.cancel()
        workflows.close()
    }

    private fun save(next: HubSettings) {
        check(store?.write(SETTINGS_FILE, HubSettings.serializer(), next) != false) { "无法保存连接器配置" }
        settings = next
    }

    @Synchronized
    fun configureOAuthClient(
        connectorId: String,
        clientId: String,
        redirectUri: String = oauthRedirect(connectorId),
        brokerUrl: String? = oauthConfig(connectorId).brokerUrl
    ): ConnectorSetup {
        ConnectorCatalog.require(connectorId)
        val uri = try {
            URI(redirectUri)
        } catch (_: Exception) {
            throw IllegalArgumentException("无效的 OAuth 回调地址")
        }
        require(redirectUri.length <= 2048 && !uri.host.isNullOrBlank() &&
            uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
            when (uri.scheme?.lowercase()) {
                "sunaro" -> uri.port == -1
                "https" -> uri.port == -1 || uri.port in 1..65535
                "http" -> uri.host in setOf("localhost", "127.0.0.1", "[::1]") && uri.port in 1..65535
                else -> false
            }
        ) { "无效的 OAuth 回调地址" }
        val id = clientId.trim()
        require(id.isBlank() || (id.matches(Regex("[A-Za-z0-9._-]{1,512}")) &&
            !Regex("(?i)^(GOCSPX-|ya29[.]|xox|sk-|ghp_|github_pat_)").containsMatchIn(id)))
        val rawBroker = brokerUrl?.trim().orEmpty()
        require(rawBroker.isEmpty() || validBrokerUrl(rawBroker))
        val broker = rawBroker.trimEnd('/').ifEmpty { null }
        require(broker == null || (connectorId in ConnectorCatalog.brokerIds &&
            ConnectorLoopbackCallback.allowedRedirect(redirectUri)))
        val config = OAuthClientConfig(connectorId, id, brokerUrl = broker)
        check(connectorId !in exchanging)
        if (clients[connectorId] != config || redirectUri != oauthRedirect(connectorId)) {
            check(oauth.snapshot(connectorId).status == OAuthSessionStatus.DISCONNECTED) {
                "更换 Client ID 前请先断开授权"
            }
        }
        save(settings.copy(
            clientIds = settings.clientIds + (connectorId to id),
            redirects = settings.redirects + (connectorId to redirectUri),
            brokerUrls = settings.brokerUrls + (connectorId to broker.orEmpty())
        ))
        clients[connectorId] = config
        failedLogins.remove(connectorId)
        refresh()
        return oauth.setup(connectorId)
    }

    @Synchronized
    fun beginOAuthAuthorization(connectorId: String, approvedActionIds: Set<String> = emptySet()): OAuthStart {
        val setup = oauth.setup(connectorId)
        if (!setup.canBeginAuthorization) return OAuthStart.NeedsSetup(setup)
        check(!closed && connectorId !in exchanging)
        val redirect = oauthRedirect(connectorId)
        failedLogins.remove(connectorId)
        cancelOAuthAuthorization(connectorId)
        val server = ConnectorLoopbackCallback.port(redirect)?.let { ConnectorLoopbackCallback(it) }
        try {
            val start = oauth.beginAuthorization(connectorId, server?.redirect ?: redirect, approvedActionIds)
            if (start is OAuthStart.Ready && server != null) {
                val job = callbacks.launch {
                    try {
                        val uri = server.use {
                            withTimeout(OAuthSessionManager.DEFAULT_STATE_TTL_MILLIS) { it.await(start.request) }
                        }
                        completeOAuthCallback(uri)
                    } catch (error: Exception) {
                        synchronized(this@NimConnectorHub) {
                            if (listeners[connectorId]?.first === server) failedLogins.add(connectorId)
                        }
                        if (error is CancellationException) throw error
                    } finally {
                        synchronized(this@NimConnectorHub) {
                            if (listeners[connectorId]?.first === server) {
                                listeners.remove(connectorId)
                                oauth.cancelPending(connectorId)
                                refresh()
                            }
                        }
                    }
                }
                listeners[connectorId] = server to job
            } else server?.close()
            refresh()
            return start
        } catch (error: Exception) {
            server?.close()
            oauth.cancelPending(connectorId)
            throw error
        }
    }

    @Synchronized
    internal fun cancelOAuthAuthorization(id: String) {
        listeners.remove(id)?.let { (server, job) ->
            job.cancel()
            server.close()
        }
        oauth.cancelPending(id)
        if (!closed) refresh()
    }

    suspend fun completeOAuthCallback(uri: String): OAuthCompletion {
        val callback = synchronized(this) {
            check(!closed)
            oauth.handleCallback(uri).also {
                if (it is OAuthCallbackResult.Code) check(exchanging.add(it.connectorId))
            }
        }
        try {
            return when (callback) {
                is OAuthCallbackResult.Denied -> {
                    synchronized(this) { failedLogins.add(callback.connectorId) }
                    OAuthCompletion.Denied(callback.connectorId, callback.error, callback.description)
                }
                is OAuthCallbackResult.Code -> OAuthCompletion.Connected(oauth.exchangeCode(callback))
            }
        } finally {
            synchronized(this) {
                if (callback is OAuthCallbackResult.Code) exchanging.remove(callback.connectorId)
                refresh()
            }
        }
    }

    suspend fun disconnectOAuth(connectorId: String) {
        synchronized(this) {
            failedLogins.remove(connectorId)
            cancelOAuthAuthorization(connectorId)
        }
        try {
            check(oauth.disconnect(connectorId).localSessionCleared) { "无法清除本地授权" }
        } finally {
            refresh()
        }
    }

    /** Only the foreground card installs a live [WorkspaceDispatchGuard]. A copied approval
     * on its own, including one passed to a background workflow, cannot enqueue anything. */
    suspend fun executeApprovedWorkspaceWrite(
        providerId: String, action: WorkspaceWriteAction, approval: WriteApproval,
    ): Result<WorkspaceWriteReceipt> = try {
        currentCoroutineContext().ensureActive()
        if (providerId != action.provider.id || action.approvalActionId == null) {
            throw ConnectorApprovalException("写操作与连接器不匹配")
        }
        approval.validate(action.provider, action, clock())
        val foreground = currentCoroutineContext()[WorkspaceDispatchGuard]
            ?: throw ConnectorApprovalException("需要前台确认")
        val required = ConnectorCatalog.require(providerId).workspaceScopes(action)
        val revision = oauth.sessionRevision(providerId)
        fun allowed(): Boolean {
            if (closed || !foreground.allowed() || clock() !in approval.issuedAtEpochMillis until approval.expiresAtEpochMillis) return false
            val session = oauth.snapshot(providerId)
            return session.connected && session.scopes.containsAll(required) && oauth.sessionRevision(providerId) == revision
        }
        if (!allowed() || !oauth.setup(providerId).canBeginAuthorization) {
            throw ConnectorApprovalException("连接或授权无效")
        }
        val client = checkNotNull(workflows.resolveClient(providerId))
        val token = oauth.approvedAccessToken(providerId, revision)
        synchronized(consumedWrites) {
            val now = clock()
            consumedWrites.entries.removeAll { it.value <= now }
            if (approval.approvalId in consumedWrites) throw ConnectorApprovalException("审批已使用")
            consumedWrites[approval.approvalId] = approval.expiresAtEpochMillis
        }
        withContext(Dispatchers.IO + WorkspaceDispatchGuard(::allowed)) {
            if (!allowed()) throw ConnectorApprovalException("审批已失效")
            val receipt = client.submitApprovedWrite(token, action, approval).getOrThrow()
            if (receipt.resourceId.contains(token) || receipt.resourceId.isBlank()) {
                throw ConnectorProtocolException("回执无效")
            }
            Result.success(receipt)
        }
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (e: ConnectorApprovalException) {
        Result.failure(e)
    } catch (_: Exception) {
        Result.failure(ConnectorException("写入结果未确认"))
    }

    fun registerMcpServer(
        id: String,
        name: String,
        endpointUrl: String,
        bearerToken: String? = null
    ): Result<McpServerSummary> = runCatching {
        val headers = if (bearerToken.isNullOrBlank()) emptyMap()
            else mapOf("Authorization" to "Bearer ${bearerToken.trim()}")
        mcp.register(McpServerConfig(id = id, displayName = name, endpoint = endpointUrl, headers = headers))
    }.onSuccess { refresh() }

    fun setMcpServerEnabled(serverId: String, enabled: Boolean): Result<Unit> =
        runCatching { mcp.setEnabled(serverId, enabled) }.onSuccess { refresh() }

    fun removeMcpServer(serverId: String): Boolean = mcp.remove(serverId).also { refresh() }

    suspend fun checkMcpHealth(serverId: String): McpHealth =
        mcp.healthCheck(serverId).also { refresh() }

    fun beginRemotePcPairing(
        hostId: String,
        displayName: String,
        endpointUrl: String,
        hostFingerprint: String
    ): Result<RemotePcPairingInvite> = runCatching {
        remotePc.beginPairing(RemotePcHost(hostId, hostFingerprint, displayName, endpointUrl))
    }.also { refresh() } // Denied attempts are audited too.

    fun revokeRemotePc() {
        remotePc.revoke()
        refresh()
    }

    @Synchronized
    fun setProxyMailbox(rawAddress: String?): Result<AgentProxyAddress?> = runCatching {
        val proxy = if (rawAddress.isNullOrBlank()) null else {
            require(rawAddress.none { it.code < 0x20 || it.code in 0x7f..0x9f }) { "代理邮箱不能包含控制字符" }
            val address = rawAddress.trim()
            require(address.none { it.isWhitespace() }) { "代理邮箱不能包含空白字符" }
            requireNotNull(AgentProxyAddress.parse(address)) { "代理邮箱格式应为 nim+别名@域名" }
        }
        save(settings.copy(proxyAddress = proxy?.address))
        refresh()
        proxy
    }

    /** The sync provider owns the shared encryption key and self-hosted transport. */
    @Synchronized
    fun attachSyncEngine(engine: DeviceSyncEngine) {
        require(engine.deviceId == settings.deviceId)
        syncEngine = engine
        refresh()
    }

    @Synchronized
    fun setSyncEnabled(enabled: Boolean) {
        save(settings.copy(syncEnabled = enabled))
        refresh()
    }

    @Synchronized
    fun isSyncReady(): Boolean = settings.syncEnabled && syncEngine != null

    @Synchronized
    fun syncTaskRecords(): List<io.sunaro.app.core.sync.SyncRecord> =
        syncEngine?.records()?.filter { it.kind == io.sunaro.app.core.sync.SyncKind.TASK_BOARD }.orEmpty()

    @Synchronized
    fun refresh(personalMailboxCount: Int = lastPersonalCount) {
        lastPersonalCount = personalMailboxCount.coerceAtLeast(0)
        current.value = snapshot()
    }

    private fun snapshot() = ConnectorHubOverview(
        oauthApps = ConnectorCatalog.all.map(::oauthTile),
        mcpServers = mcp.listServers().map { server ->
            McpServerTile(
                server.id, server.displayName, server.endpoint, server.enabled, server.healthy,
                server.lastHealth?.toolCount ?: 0,
                when {
                    !server.enabled -> uiString(R.string.ui_hub_disabled)
                    server.healthy == true -> uiString(R.string.ui_scope_ready)
                    server.healthy == false -> uiString(R.string.ui_hub_error)
                    else -> uiString(R.string.ui_hub_unchecked)
                }
            )
        },
        remotePcState = remotePc.linkState,
        remotePcHostName = remotePc.currentHost?.displayName,
        remotePcAuditCount = remotePc.auditLog().size,
        proxyMailboxAddress = settings.proxyAddress?.let { AgentProxyAddress.parse(it)?.address },
        personalMailboxCount = lastPersonalCount,
        syncEnabled = settings.syncEnabled,
        syncPendingCount = syncEngine?.pendingEnvelopes()?.size ?: 0,
        syncDeviceId = settings.deviceId,
        activeWorkflowCount = 0,
        pendingApprovalCount = 0
    ).withWorkflows(workflows.snapshots.value.values)

    private fun ConnectorHubOverview.withWorkflows(items: Collection<WorkflowSnapshot>): ConnectorHubOverview {
        val active = items.filterNot { it.isTerminal }
        return copy(activeWorkflowCount = active.size, pendingApprovalCount = active.sumOf { it.pendingApprovals.size })
    }

    private fun oauthTile(app: OAuthConnector): OAuthAppTile {
        val setup = oauth.setup(app.id)
        val snapshot = oauth.snapshot(app.id)
        val session = if (app.id in exchanging) snapshot.copy(status = OAuthSessionStatus.AUTHORIZATION_PENDING) else snapshot
        val failure = app.id in failedLogins && !session.connected
        // Preserve the state tokens used by ConnectorScopes independently of display text.
        val label = when (session.status) {
            OAuthSessionStatus.CONNECTED -> "已连接"
            OAuthSessionStatus.AUTHORIZATION_PENDING -> "等待授权"
            OAuthSessionStatus.REFRESHING -> "正在刷新授权"
            OAuthSessionStatus.EXPIRED -> "授权已过期"
            OAuthSessionStatus.DISCONNECTED -> when (setup.state) {
                ConnectorSetupState.NEEDS_CONFIGURATION -> "待配置"
                ConnectorSetupState.NEEDS_BROKER -> "需要服务端代理"
                ConnectorSetupState.READY -> "待授权"
            }
        }
        return OAuthAppTile(
            app.id, app.displayName, app.provider, app.summary, setup.state, session.connected, label,
            if (failure) uiString(R.string.ui_cap_oauth_fail)
            else if (session.status == OAuthSessionStatus.DISCONNECTED) setup.message else uiString(
                R.string.ui_oauth_provider_status, app.displayName, when (session.status) {
                    OAuthSessionStatus.AUTHORIZATION_PENDING -> uiString(R.string.ui_oauth_pending)
                    OAuthSessionStatus.REFRESHING -> uiString(R.string.ui_oauth_refreshing)
                    OAuthSessionStatus.EXPIRED -> uiString(R.string.ui_oauth_expired)
                    else -> uiString(R.string.ui_scope_connected)
                }
            ),
            app.readOnlyActions.size, app.approvalActions.size, app.consoleUrl, app.documentationUrl, app.setupNotes,
            needsReauth = session.status == OAuthSessionStatus.EXPIRED
        )
    }

    /** Only fixed labels and counts: even user-supplied display names may contain credentials. */
    fun statusSummaryText(): String = with(overview.value) {
        val pc = when (remotePcState) {
            RemotePcState.UNPAIRED -> uiString(R.string.ui_hub_unpaired)
            RemotePcState.CONNECTED -> uiString(R.string.ui_scope_connected)
            RemotePcState.DISCONNECTED -> uiString(R.string.ui_hub_disconnected)
            RemotePcState.OFFLINE -> uiString(R.string.ui_hub_offline)
            RemotePcState.REVOKED -> uiString(R.string.ui_hub_pairing_revoked)
        }
        uiString(R.string.ui_hub_oauth_apps_connected, oauthApps.count { it.connected }, oauthApps.size) +
            uiString(R.string.ui_hub_mcp_servers_enabled_remote_pc, mcpServers.count { it.enabled }, mcpServers.size, pc) +
            uiString(R.string.ui_hub_proxy_mail_personal_accounts, if (proxyMailboxAddress == null) uiString(R.string.ui_hub_unconfigured) else uiString(R.string.ui_hub_configured), personalMailboxCount) +
            uiString(R.string.ui_hub_end_end_sync_pending, if (syncEnabled) uiString(R.string.ui_device_on) else uiString(R.string.ui_device_off), syncPendingCount) +
            uiString(R.string.ui_hub_active_workflows_awaiting_approval, activeWorkflowCount, pendingApprovalCount)
    }
}
