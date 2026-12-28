// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors

import kotlinx.serialization.json.JsonObject

/**
 * Manages multiple user-configured MCP servers (for example Notion, Linear, Slack, Feishu or a
 * self-hosted gateway). Routes tool discovery/calls by server id and tool name, supports
 * enable/disable, caches one protocol client per enabled server, and records health state.
 */
class McpRegistry(
    private val transportFactory: (McpServerConfig) -> McpHttpTransport = { OkHttpMcpTransport() },
    limits: McpLimits = McpLimits(),
    val approvals: McpApprovalAuthority = McpApprovalAuthority(),
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val baseLimits: McpLimits = limits.capped()
    private val lock = Any()
    private val configs = LinkedHashMap<String, McpServerConfig>()
    private val clients = HashMap<String, McpClient>()
    private val health = HashMap<String, McpHealth>()

    fun register(config: McpServerConfig): McpServerSummary {
        McpServerConfigValidator.validate(config)
        synchronized(lock) {
            if (configs.containsKey(config.id)) {
                throw McpException.InvalidConfig("MCP 服务器已注册：${config.id}")
            }
            configs[config.id] = config
            health.remove(config.id)
            return summaryLocked(config)
        }
    }

    fun registerAll(servers: Iterable<McpServerConfig>): List<McpServerSummary> =
        servers.map { register(it) }

    fun remove(serverId: String): Boolean = synchronized(lock) {
        val existed = configs.remove(serverId) != null
        clients.remove(serverId)
        health.remove(serverId)
        existed
    }

    fun setEnabled(serverId: String, enabled: Boolean) {
        synchronized(lock) {
            val config = configs[serverId] ?: throw McpException.ServerNotFound(serverId)
            if (config.enabled == enabled) return
            configs[serverId] = config.copy(enabled = enabled)
            clients.remove(serverId)
            health.remove(serverId)
        }
    }

    fun isEnabled(serverId: String): Boolean = synchronized(lock) {
        val config = configs[serverId] ?: throw McpException.ServerNotFound(serverId)
        config.enabled
    }

    fun serverIds(): List<String> = synchronized(lock) { configs.keys.toList() }

    fun auditReceipts(serverId: String? = null, limit: Int = 20): List<McpAuditReceipt> = synchronized(lock) {
        val list = if (serverId != null) clients[serverId]?.auditLog?.recent(limit).orEmpty()
        else clients.values.flatMap { it.auditLog.recent(limit) }.sortedByDescending { it.executedAtMs }
        list.take(limit.coerceAtLeast(0))
    }

    fun listServers(): List<McpServerSummary> = synchronized(lock) {
        configs.values.map { summaryLocked(it) }
    }

    fun server(serverId: String): McpServerSummary = synchronized(lock) {
        val config = configs[serverId] ?: throw McpException.ServerNotFound(serverId)
        summaryLocked(config)
    }

    fun client(serverId: String): McpClient = synchronized(lock) {
        val config = configs[serverId] ?: throw McpException.ServerNotFound(serverId)
        if (!config.enabled) throw McpException.ServerDisabled(serverId)
        clients.getOrPut(serverId) {
            McpClient(
                serverConfig = config,
                transport = transportFactory(config),
                limits = baseLimits,
                approvals = approvals,
                clock = clock
            )
        }
    }

    suspend fun listTools(serverId: String, refresh: Boolean = false): List<McpTool> =
        client(serverId).listTools(refresh)

    suspend fun findTool(serverId: String, toolName: String): McpTool? =
        listTools(serverId).firstOrNull { it.name == toolName }

    suspend fun toolsByServer(): Map<String, List<McpTool>> {
        val ids = synchronized(lock) {
            configs.values.filter { it.enabled }.map { it.id }
        }
        val result = LinkedHashMap<String, List<McpTool>>()
        for (id in ids) {
            result[id] = client(id).listTools()
        }
        return result
    }

    suspend fun callTool(
        serverId: String,
        toolName: String,
        arguments: JsonObject = JsonObject(emptyMap()),
        approval: ApprovalToken? = null
    ): McpToolResult = client(serverId).callTool(toolName, arguments, approval)

    /**
     * Issues a user approval token for the exact server/tool/arguments triple. In a UI flow this
     * is called only after the user explicitly confirms the previewed tool call.
     */
    fun issueApproval(
        serverId: String,
        toolName: String,
        arguments: JsonObject,
        ttlMs: Long = McpApprovalAuthority.DEFAULT_TTL_MS
    ): ApprovalToken {
        synchronized(lock) {
            if (!configs.containsKey(serverId)) throw McpException.ServerNotFound(serverId)
        }
        return approvals.issue(serverId, toolName, arguments, ttlMs)
    }

    suspend fun healthCheck(serverId: String): McpHealth {
        val config = synchronized(lock) { configs[serverId] }
        if (config == null) {
            return recordHealth(
                McpHealth(
                    serverId = serverId,
                    healthy = false,
                    error = McpErrorInfo(McpErrorKind.SERVER_NOT_FOUND, "MCP server not found: $serverId"),
                    checkedAtMs = clock()
                )
            )
        }
        if (!config.enabled) {
            return recordHealth(
                McpHealth(
                    serverId = serverId,
                    healthy = false,
                    error = McpErrorInfo(McpErrorKind.SERVER_DISABLED, "MCP server disabled: $serverId"),
                    checkedAtMs = clock()
                )
            )
        }
        val client = try {
            client(serverId)
        } catch (error: McpException) {
            return recordHealth(
                McpHealth(
                    serverId = serverId,
                    healthy = false,
                    error = error.toErrorInfo(),
                    checkedAtMs = clock()
                )
            )
        }
        return recordHealth(client.healthCheck())
    }

    suspend fun healthCheckAll(): List<McpHealth> {
        val ids = synchronized(lock) { configs.keys.toList() }
        return ids.map { healthCheck(it) }
    }

    fun lastHealth(serverId: String): McpHealth? = synchronized(lock) { health[serverId] }

    private fun recordHealth(result: McpHealth): McpHealth {
        synchronized(lock) {
            if (configs.containsKey(result.serverId)) health[result.serverId] = result
        }
        return result
    }

    private fun summaryLocked(config: McpServerConfig): McpServerSummary {
        val last = health[config.id]
        return McpServerSummary(
            id = config.id,
            displayName = config.displayName,
            endpoint = McpRedaction.endpoint(config.endpoint),
            enabled = config.enabled,
            headers = McpRedaction.headers(config.headers),
            riskOverrides = config.riskOverrides.toMap(),
            allowedTools = config.allowedTools?.toSet(),
            deniedTools = config.deniedTools.toSet(),
            timeoutMs = config.timeoutMs,
            healthy = last?.healthy,
            lastHealth = last
        )
    }
}
