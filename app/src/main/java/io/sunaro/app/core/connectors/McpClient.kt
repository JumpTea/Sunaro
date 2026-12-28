// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors

import io.sunaro.app.core.store.awaitResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Dns
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * DNS resolver wrapper that blocks hostnames resolving to loopback/private/link-local/reserved
 * addresses. Loopback resolution is only allowed for localhost-style debug hostnames.
 */
class McpSafeDns(private val delegate: Dns = Dns.SYSTEM) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val allowLoopback = McpEndpointPolicy.isLoopbackHostname(hostname)
        val addresses = delegate.lookup(hostname)
        if (addresses.isEmpty()) throw UnknownHostException("No address resolved for MCP endpoint")
        if (addresses.any { McpEndpointPolicy.isBlockedAddress(it, allowLoopback = allowLoopback) }) {
            throw UnknownHostException("Blocked non-public MCP endpoint address")
        }
        return addresses
    }
}

/**
 * Production HTTPS transport for MCP. Redirects are never followed, connection failures are not
 * retried, per-call timeouts are enforced, and response bodies are streamed with a hard byte cap
 * so a hostile server cannot exhaust memory or hang the caller.
 */
class OkHttpMcpTransport(
    private val client: OkHttpClient = sharedClient
) : McpHttpTransport {
    override suspend fun post(request: McpHttpRequest): McpHttpResponse {
        try {
            val httpRequest = Request.Builder()
                .url(request.url)
                .post(request.body.toRequestBody(JSON_MEDIA_TYPE))
                .apply {
                    request.headers.forEach { (name, value) -> header(name, value) }
                }
                .build()
            val call = client.newCall(httpRequest)
            call.timeout().timeout(request.timeoutMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
            val response = call.awaitResponse()
            response.use { received ->
                if (received.code in 300..399) {
                    return McpHttpResponse(
                        statusCode = received.code,
                        headers = headersToMap(received.headers),
                        body = "",
                        contentType = received.header("Content-Type")
                    )
                }
                val responseBody = received.body
                val contentLength = responseBody?.contentLength() ?: -1L
                if (contentLength > request.maxResponseBytes.toLong()) {
                    throw McpException.ResponseTooLarge(request.url.host, request.maxResponseBytes)
                }
                val text = if (responseBody == null) {
                    ""
                } else {
                    readLimited(responseBody, request.maxResponseBytes, request.url.host)
                }
                return McpHttpResponse(
                    statusCode = received.code,
                    headers = headersToMap(received.headers),
                    body = text,
                    contentType = received.header("Content-Type")
                )
            }
        } catch (error: McpException) {
            throw error
        } catch (error: TimeoutCancellationException) {
            throw error
        } catch (error: CancellationException) {
            throw error
        } catch (error: InterruptedIOException) {
            throw McpException.Timeout(request.url.host)
        } catch (error: IOException) {
            throw McpException.Transport(request.url.host, "网络请求失败", error)
        }
    }

    private fun readLimited(body: ResponseBody, maxBytes: Int, serverId: String): String {
        val source = body.source()
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val remaining = maxBytes - total + 1
            if (remaining <= 0) throw McpException.ResponseTooLarge(serverId, maxBytes)
            val read = source.read(buffer, 0, minOf(buffer.size, remaining))
            if (read == -1) break
            if (read == 0) continue
            total += read
            if (total > maxBytes) throw McpException.ResponseTooLarge(serverId, maxBytes)
            output.write(buffer, 0, read)
        }
        return output.toByteArray().toString(Charsets.UTF_8)
    }

    private fun headersToMap(headers: Headers): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (index in 0 until headers.size) {
            map[headers.name(index)] = headers.value(index)
        }
        return map
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val sharedClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .dns(McpSafeDns())
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .build()
        }
    }
}

class McpClient(
    serverConfig: McpServerConfig,
    private val transport: McpHttpTransport = OkHttpMcpTransport(),
    limits: McpLimits = McpLimits(),
    val approvals: McpApprovalAuthority = McpApprovalAuthority(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    val auditLog: McpAuditLog = McpAuditLog()
) {
    private val validated: ValidatedEndpoint = McpServerConfigValidator.validate(serverConfig)
    val config: McpServerConfig = serverConfig
    val serverId: String get() = config.id
    val endpoint: HttpUrl get() = validated.url
    val isLoopbackDebug: Boolean get() = validated.isLoopbackDebug

    private val limits: McpLimits = limits.withServerTimeout(serverConfig.timeoutMs)
    private val stateMutex = Mutex()
    private val nextId = AtomicLong(1L)

    @Volatile
    private var session: McpInitializeResult? = null

    @Volatile
    private var cachedTools: List<McpTool>? = null

    val serverInfo: McpServerInfo? get() = session?.serverInfo
    val protocolVersion: String? get() = session?.protocolVersion
    val currentSessionId: String? get() = session?.sessionId

    suspend fun initialize(force: Boolean = false): McpInitializeResult = stateMutex.withLock {
        if (force) {
            session = null
            cachedTools = null
        }
        ensureInitializedLocked()
    }

    suspend fun listTools(refresh: Boolean = false): List<McpTool> {
        if (!refresh) cachedTools?.let { return it }
        return stateMutex.withLock {
            if (!refresh) cachedTools?.let { return@withLock it }
            ensureInitializedLocked()
            val discovered = fetchToolsLocked()
            cachedTools = discovered
            discovered
        }
    }

    /**
     * Calls a tool. Every tools/call requires an explicit user-issued [ApprovalToken] bound to
     * this server, this tool and the canonical hash of [arguments]. High-risk and write tools can
     * never bypass this check; unapproved or tampered calls are rejected before any tools/call
     * request is sent.
     */
    suspend fun callTool(
        toolName: String,
        arguments: JsonObject = JsonObject(emptyMap()),
        approval: ApprovalToken? = null
    ): McpToolResult {
        if (approval == null) {
            throw McpException.ApprovalRequired(serverId, toolName, risk = null)
        }
        if (toolName in config.deniedTools) {
            throw McpException.ToolNotAllowed(serverId, toolName)
        }
        config.allowedTools?.let { allowed ->
            if (toolName !in allowed) throw McpException.ToolNotAllowed(serverId, toolName)
        }
        val tool = resolveTool(toolName)
        val failure = approvals.verifyAndConsume(approval, serverId, toolName, arguments)
        if (failure != null) {
            throw McpException.ApprovalInvalid(failure, serverId, toolName, tool.risk)
        }
        val argIssues = McpArgumentValidator.validate(tool, arguments)
        if (argIssues.isNotEmpty()) {
            val detail = argIssues.joinToString("；") { "${it.field}: ${it.reason}" }
            auditLog.record(serverId, toolName, tool.risk, approval.tokenId, clock(), succeeded = false, summary = detail)
            throw McpException.InvalidResponse(serverId, "参数校验未通过：$detail")
        }
        val params = buildJsonObject {
            put("name", toolName)
            put("arguments", arguments)
        }
        val id = nextId.getAndIncrement()
        val established = stateMutex.withLock {
            ensureInitializedLocked()
            session ?: throw McpException.InvalidResponse(serverId, "session not established")
        }
        return try {
            val outcome = sendRpc(
                method = McpProtocol.METHOD_TOOLS_CALL,
                params = params,
                id = id,
                sessionIdOverride = established.sessionId,
                protocolOverride = established.protocolVersion
            )
            val result = outcome.result as? JsonObject
                ?: throw McpException.InvalidResponse(serverId, "tools/call result must be an object")
            val parsed = parseToolResult(result)
            auditLog.record(
                serverId = serverId,
                toolName = toolName,
                risk = tool.risk,
                approvalId = approval.tokenId,
                executedAtMs = clock(),
                succeeded = !parsed.isError,
                summary = if (parsed.isError) "工具返回错误" else "调用完成"
            )
            parsed
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            auditLog.record(
                serverId = serverId,
                toolName = toolName,
                risk = tool.risk,
                approvalId = approval.tokenId,
                executedAtMs = clock(),
                succeeded = false,
                summary = e.message ?: "调用失败"
            )
            throw e
        }
    }

    suspend fun healthCheck(): McpHealth {
        val started = clock()
        return try {
            val established = initialize()
            val tools = listTools(refresh = true)
            val finished = clock()
            McpHealth(
                serverId = serverId,
                healthy = true,
                protocolVersion = established.protocolVersion,
                serverName = established.serverInfo.name,
                serverVersion = established.serverInfo.version,
                toolCount = tools.size,
                latencyMs = (finished - started).coerceAtLeast(0L),
                error = null,
                checkedAtMs = finished
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val finished = clock()
            val normalized = McpException.normalize(error, serverId)
            McpHealth(
                serverId = serverId,
                healthy = false,
                latencyMs = (finished - started).coerceAtLeast(0L),
                error = normalized.toErrorInfo(),
                checkedAtMs = finished
            )
        }
    }

    private suspend fun ensureInitializedLocked(): McpInitializeResult {
        session?.let { return it }
        val params = buildJsonObject {
            put("protocolVersion", McpProtocol.VERSION)
            put("capabilities", buildJsonObject {})
            put("clientInfo", buildJsonObject {
                put("name", McpProtocol.CLIENT_NAME)
                put("version", McpProtocol.CLIENT_VERSION)
            })
        }
        val id = nextId.getAndIncrement()
        val outcome = sendRpc(
            method = McpProtocol.METHOD_INITIALIZE,
            params = params,
            id = id,
            sessionIdOverride = null,
            protocolOverride = null
        )
        val result = outcome.result as? JsonObject
            ?: throw McpException.InvalidResponse(serverId, "initialize result must be an object")
        val protocolVersion = result["protocolVersion"].asStringOrNull()?.takeIf { it.isNotBlank() }
            ?: throw McpException.InvalidResponse(serverId, "initialize result missing protocolVersion")
        if (protocolVersion !in McpProtocol.SUPPORTED_VERSIONS) {
            throw McpException.ProtocolError(
                McpJsonRpcError(McpProtocol.INVALID_REQUEST, "Unsupported MCP protocol version: $protocolVersion")
            )
        }
        val serverInfoObject = result["serverInfo"] as? JsonObject
        val serverInfo = McpServerInfo(
            name = serverInfoObject?.get("name").asStringOrNull().orEmpty().ifBlank { "unknown" },
            version = serverInfoObject?.get("version").asStringOrNull().orEmpty()
        )
        val capabilities = result["capabilities"] as? JsonObject ?: JsonObject(emptyMap())
        val newSessionId = outcome.header(McpProtocol.HEADER_SESSION)?.let(::validateSessionId)
        sendRpc(
            method = McpProtocol.METHOD_INITIALIZED,
            params = JsonObject(emptyMap()),
            id = null,
            sessionIdOverride = newSessionId,
            protocolOverride = protocolVersion
        )
        val established = McpInitializeResult(
            protocolVersion = protocolVersion,
            serverInfo = serverInfo,
            capabilities = capabilities,
            sessionId = newSessionId
        )
        session = established
        cachedTools = null
        return established
    }

    private suspend fun fetchToolsLocked(): List<McpTool> {
        val collected = LinkedHashMap<String, McpTool>()
        val seenCursors = HashSet<String>()
        var cursor: String? = null
        var page = 0
        while (true) {
            if (page >= limits.maxPages) {
                throw McpException.LimitExceeded(serverId, "tools/list exceeded ${limits.maxPages} pages")
            }
            page++
            val params = if (cursor == null) {
                JsonObject(emptyMap())
            } else {
                buildJsonObject { put("cursor", cursor) }
            }
            val id = nextId.getAndIncrement()
            val outcome = sendRpc(
                method = McpProtocol.METHOD_TOOLS_LIST,
                params = params,
                id = id,
                sessionIdOverride = session?.sessionId,
                protocolOverride = session?.protocolVersion
            )
            val result = outcome.result as? JsonObject
                ?: throw McpException.InvalidResponse(serverId, "tools/list result must be an object")
            val toolsArray = result["tools"] as? JsonArray
                ?: throw McpException.InvalidResponse(serverId, "tools/list result missing tools array")
            for (element in toolsArray) {
                val toolObject = element as? JsonObject
                    ?: throw McpException.InvalidResponse(serverId, "tool entry must be an object")
                val tool = parseTool(toolObject)
                if (collected.containsKey(tool.name)) {
                    throw McpException.InvalidResponse(serverId, "duplicate tool name: ${tool.name}")
                }
                if (collected.size >= limits.maxTools) {
                    throw McpException.LimitExceeded(serverId, "tools/list exceeded ${limits.maxTools} tools")
                }
                collected[tool.name] = tool
            }
            val next = result["nextCursor"].asStringOrNull()?.takeIf { it.isNotBlank() }
            if (next == null) break
            if (!seenCursors.add(next)) {
                throw McpException.InvalidResponse(serverId, "tools/list cursor loop")
            }
            cursor = next
        }
        return collected.values.toList()
    }

    private fun parseTool(toolObject: JsonObject): McpTool {
        val name = toolObject["name"].asStringOrNull()?.takeIf { it.isNotBlank() }
            ?: throw McpException.InvalidResponse(serverId, "tool missing name")
        if (name.length > 256) {
            throw McpException.InvalidResponse(serverId, "tool name too long")
        }
        val annotationsObject = toolObject["annotations"] as? JsonObject
        val annotations = McpToolAnnotations(
            title = annotationsObject?.get("title").asStringOrNull(),
            readOnlyHint = annotationsObject?.get("readOnlyHint").asBoolOrNull(),
            destructiveHint = annotationsObject?.get("destructiveHint").asBoolOrNull(),
            idempotentHint = annotationsObject?.get("idempotentHint").asBoolOrNull(),
            openWorldHint = annotationsObject?.get("openWorldHint").asBoolOrNull()
        )
        val title = toolObject["title"].asStringOrNull() ?: annotations.title
        val description = toolObject["description"].asStringOrNull().orEmpty()
        val inputSchema = toolObject["inputSchema"] as? JsonObject ?: buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {})
        }
        val outputSchema = toolObject["outputSchema"] as? JsonObject
        val risk = McpRiskClassifier.classify(name, annotations, config.riskOverrides)
        return McpTool(
            name = name,
            title = title,
            description = description,
            inputSchema = inputSchema,
            outputSchema = outputSchema,
            annotations = annotations,
            risk = risk
        )
    }

    private suspend fun resolveTool(toolName: String): McpTool {
        val cached = cachedTools ?: listTools()
        cached.firstOrNull { it.name == toolName }?.let { return it }
        val refreshed = listTools(refresh = true)
        return refreshed.firstOrNull { it.name == toolName }
            ?: throw McpException.ToolNotFound(serverId, toolName)
    }

    private fun parseToolResult(result: JsonObject): McpToolResult {
        val contentElement = result["content"]
        val content = when (contentElement) {
            null, is JsonNull -> emptyList()
            is JsonArray -> contentElement.map { element ->
                val objectValue = element as? JsonObject ?: JsonObject(mapOf("value" to element))
                McpContent(
                    type = objectValue["type"].asStringOrNull().orEmpty().ifBlank { "unknown" },
                    text = objectValue["text"].asStringOrNull(),
                    raw = objectValue
                )
            }
            else -> throw McpException.InvalidResponse(serverId, "tools/call content must be an array")
        }
        val isErrorElement = result["isError"]
        val isError = when {
            isErrorElement == null -> false
            isErrorElement is JsonPrimitive && !isErrorElement.isString && isErrorElement !is JsonNull &&
                (isErrorElement.content == "true" || isErrorElement.content == "false") ->
                isErrorElement.content == "true"
            else -> throw McpException.InvalidResponse(serverId, "isError must be a boolean")
        }
        val structuredContent = when (val structured = result["structuredContent"]) {
            null, is JsonNull -> null
            is JsonObject -> structured
            else -> throw McpException.InvalidResponse(serverId, "structuredContent must be an object")
        }
        return McpToolResult(
            content = content,
            isError = isError,
            structuredContent = structuredContent
        )
    }

    private suspend fun sendRpc(
        method: String,
        params: JsonElement?,
        id: Long?,
        sessionIdOverride: String?,
        protocolOverride: String?
    ): RpcOutcome {
        val envelope = buildJsonObject {
            put("jsonrpc", McpProtocol.JSONRPC)
            if (id != null) put("id", id)
            put("method", method)
            if (params != null) put("params", params)
        }
        val bodyText = McpJson.encodeToString(JsonElement.serializer(), envelope)
        val bodyBytes = bodyText.toByteArray(Charsets.UTF_8)
        if (bodyBytes.size > limits.maxRequestBytes) {
            throw McpException.RequestTooLarge(serverId, limits.maxRequestBytes)
        }
        val headers = LinkedHashMap<String, String>()
        headers["Content-Type"] = "application/json; charset=utf-8"
        headers["Accept"] = "application/json"
        headers["User-Agent"] = "Sunaro-MCP/1.0"
        config.headers.forEach { (name, value) -> headers[name] = value }
        if (sessionIdOverride != null) headers[McpProtocol.HEADER_SESSION] = sessionIdOverride
        if (protocolOverride != null) headers[McpProtocol.HEADER_PROTOCOL] = protocolOverride
        val request = McpHttpRequest(
            url = validated.url,
            headers = headers,
            body = bodyText,
            timeoutMs = limits.requestTimeoutMs,
            maxResponseBytes = limits.maxResponseBytes
        )
        val response = try {
            withTimeout(limits.requestTimeoutMs) { transport.post(request) }
        } catch (error: TimeoutCancellationException) {
            throw McpException.Timeout(serverId)
        } catch (error: CancellationException) {
            throw error
        } catch (error: McpException) {
            throw error
        } catch (error: Exception) {
            throw McpException.normalize(error, serverId)
        }
        if (response.statusCode in 300..399) {
            throw McpException.RedirectBlocked(serverId, response.statusCode)
        }
        val responseBytes = response.body.toByteArray(Charsets.UTF_8).size
        if (responseBytes > limits.maxResponseBytes) {
            throw McpException.ResponseTooLarge(serverId, limits.maxResponseBytes)
        }
        if (response.statusCode !in 200..299) {
            throw McpException.HttpError(serverId, response.statusCode)
        }
        if (id == null) return RpcOutcome(null, response)
        if (response.body.isBlank()) {
            throw McpException.InvalidResponse(serverId, "empty response body")
        }
        val parsed = try {
            McpJson.parseToJsonElement(response.body)
        } catch (_: SerializationException) {
            throw McpException.ProtocolError(McpJsonRpcError(McpProtocol.PARSE_ERROR, "Invalid JSON response"))
        } catch (_: IllegalArgumentException) {
            throw McpException.ProtocolError(McpJsonRpcError(McpProtocol.PARSE_ERROR, "Invalid JSON response"))
        }
        if (parsed is kotlinx.serialization.json.JsonPrimitive && !parsed.isString &&
            parsed.content != "true" && parsed.content != "false" && parsed.content != "null" &&
            parsed.content.toDoubleOrNull() == null
        ) {
            throw McpException.ProtocolError(McpJsonRpcError(McpProtocol.PARSE_ERROR, "Invalid JSON response"))
        }
        val objectValue = parsed as? JsonObject
            ?: throw McpException.InvalidResponse(serverId, "response must be a JSON object")
        if (objectValue["jsonrpc"].asStringOrNull() != McpProtocol.JSONRPC) {
            throw McpException.InvalidResponse(serverId, "invalid jsonrpc version")
        }
        val idMatches = objectValue["id"]?.let { candidate ->
            candidate.asLongOrNull() == id || candidate.asStringOrNull() == id.toString()
        } == true
        if (!idMatches) {
            throw McpException.InvalidResponse(serverId, "mismatched response id")
        }
        val errorElement = objectValue["error"]
        if (errorElement != null && errorElement !is JsonNull) {
            val errorObject = errorElement as? JsonObject
                ?: throw McpException.InvalidResponse(serverId, "malformed JSON-RPC error")
            val rawCode = errorObject["code"].asLongOrNull()
            val code = if (rawCode != null && rawCode in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) {
                rawCode.toInt()
            } else {
                McpProtocol.INTERNAL_ERROR
            }
            val message = errorObject["message"].asStringOrNull().orEmpty().ifBlank { "MCP server error" }
            throw McpException.ProtocolError(McpJsonRpcError(code, message, errorObject["data"]))
        }
        if (!objectValue.containsKey("result")) {
            throw McpException.InvalidResponse(serverId, "missing result")
        }
        return RpcOutcome(objectValue["result"], response)
    }

    private fun validateSessionId(raw: String): String {
        if (raw.isBlank() || raw.length > 256 || raw.any { it.code !in 0x20..0x7e }) {
            throw McpException.InvalidResponse(serverId, "invalid MCP session id header")
        }
        return raw
    }

    private data class RpcOutcome(
        val result: JsonElement?,
        val response: McpHttpResponse
    ) {
        fun header(name: String): String? =
            response.headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
    }
}
