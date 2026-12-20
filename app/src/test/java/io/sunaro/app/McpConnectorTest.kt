// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.connectors.McpApprovalAuthority
import io.sunaro.app.core.connectors.McpApprovalFailure
import io.sunaro.app.core.connectors.McpClient
import io.sunaro.app.core.connectors.McpEndpointPolicy
import io.sunaro.app.core.connectors.McpEndpointRejection
import io.sunaro.app.core.connectors.McpErrorKind
import io.sunaro.app.core.connectors.McpException
import io.sunaro.app.core.connectors.McpHttpRequest
import io.sunaro.app.core.connectors.McpHttpResponse
import io.sunaro.app.core.connectors.McpHttpTransport
import io.sunaro.app.core.connectors.McpLimits
import io.sunaro.app.core.connectors.McpProtocol
import io.sunaro.app.core.connectors.McpRedaction
import io.sunaro.app.core.connectors.McpRegistry
import io.sunaro.app.core.connectors.McpRiskLevel
import io.sunaro.app.core.connectors.McpServerConfig
import io.sunaro.app.core.connectors.asStringOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class McpConnectorTest {

    private class TestClock(var now: Long = 1_000_000L) {
        fun advance(ms: Long) {
            now += ms
        }
    }

    private class FakeMcpTransport : McpHttpTransport {
        val requests = mutableListOf<McpHttpRequest>()
        var tools: List<JsonObject> = defaultTools()
        var toolPages: List<List<JsonObject>>? = null
        var sessionId: String? = "session-1"
        var delayMs: Long = 0L
        var toolResult: (String, JsonObject) -> JsonObject = { _, _ -> defaultToolResult("ok") }
        val overrides = HashMap<String, (JsonObject) -> McpHttpResponse>()
        var rawResponder: (suspend (McpHttpRequest) -> McpHttpResponse)? = null

        override suspend fun post(request: McpHttpRequest): McpHttpResponse {
            requests += request
            if (delayMs > 0L) delay(delayMs)
            rawResponder?.let { return it(request) }
            val envelope = Json.parseToJsonElement(request.body).jsonObject
            val method = envelope["method"].asStringOrNull().orEmpty()
            overrides[method]?.let { return it(envelope) }
            return when (method) {
                "initialize" -> result(
                    envelope,
                    buildJsonObject {
                        put("protocolVersion", "2025-03-26")
                        putJsonObject("serverInfo") {
                            put("name", "Fake MCP")
                            put("version", "1.0")
                        }
                        putJsonObject("capabilities") {
                            putJsonObject("tools") {}
                        }
                    },
                    headers = sessionId?.let { mapOf("Mcp-Session-Id" to it) } ?: emptyMap()
                )
                "notifications/initialized" -> McpHttpResponse(202, emptyMap(), "")
                "tools/list" -> {
                    val params = envelope["params"] as? JsonObject
                    val cursor = params?.get("cursor").asStringOrNull()
                    val pages = toolPages
                    val resultObject = if (pages != null) {
                        val index = cursor?.removePrefix("page-")?.toIntOrNull() ?: 0
                        buildJsonObject {
                            put("tools", JsonArray(pages[index]))
                            if (index + 1 < pages.size) put("nextCursor", "page-${index + 1}")
                        }
                    } else {
                        buildJsonObject { put("tools", JsonArray(tools)) }
                    }
                    result(envelope, resultObject)
                }
                "tools/call" -> {
                    val params = envelope["params"] as? JsonObject ?: JsonObject(emptyMap())
                    val name = params["name"].asStringOrNull().orEmpty()
                    val arguments = params["arguments"] as? JsonObject ?: JsonObject(emptyMap())
                    result(envelope, toolResult(name, arguments))
                }
                "ping" -> result(envelope, buildJsonObject {})
                else -> error(envelope, -32601, "Method not found: $method")
            }
        }

        fun result(
            envelope: JsonObject,
            result: JsonElement,
            headers: Map<String, String> = emptyMap()
        ): McpHttpResponse {
            val body = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", envelope["id"] ?: JsonNull)
                put("result", result)
            }
            return McpHttpResponse(
                statusCode = 200,
                headers = headers + mapOf("Content-Type" to "application/json"),
                body = body.toString(),
                contentType = "application/json"
            )
        }

        fun error(
            envelope: JsonObject,
            code: Int,
            message: String,
            data: JsonElement? = null
        ): McpHttpResponse {
            val body = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", envelope["id"] ?: JsonNull)
                putJsonObject("error") {
                    put("code", code)
                    put("message", message)
                    if (data != null) put("data", data)
                }
            }
            return McpHttpResponse(200, mapOf("Content-Type" to "application/json"), body.toString())
        }

        fun parsed(): List<JsonObject> = requests.mapNotNull { request ->
            runCatching { Json.parseToJsonElement(request.body).jsonObject }.getOrNull()
        }

        fun callsTo(method: String): List<JsonObject> =
            parsed().filter { it["method"].asStringOrNull() == method }
    }

    private suspend fun expectMcpFailure(block: suspend () -> Unit): Throwable {
        try {
            block()
        } catch (error: Throwable) {
            return error
        }
        throw AssertionError("Expected MCP failure but call succeeded")
    }

    private fun expectEndpointRejected(raw: String): McpException.EndpointRejected {
        try {
            McpEndpointPolicy.validate(raw)
        } catch (error: McpException.EndpointRejected) {
            return error
        }
        throw AssertionError("Expected endpoint rejection for $raw")
    }

    private fun expectInvalidConfig(block: () -> Unit): McpException.InvalidConfig {
        try {
            block()
        } catch (error: McpException.InvalidConfig) {
            return error
        }
        throw AssertionError("Expected invalid MCP config")
    }

    private fun testConfig(
        id: String = "notion",
        endpoint: String = "https://mcp.example.com/rpc",
        headers: Map<String, String> = mapOf("Authorization" to "Bearer secret-token"),
        riskOverrides: Map<String, McpRiskLevel> = emptyMap(),
        allowedTools: Set<String>? = null,
        deniedTools: Set<String> = emptySet(),
        timeoutMs: Long? = null
    ): McpServerConfig = McpServerConfig(
        id = id,
        endpoint = endpoint,
        headers = headers,
        riskOverrides = riskOverrides,
        allowedTools = allowedTools,
        deniedTools = deniedTools,
        timeoutMs = timeoutMs
    )

    private fun newClient(
        fake: McpHttpTransport,
        config: McpServerConfig = testConfig(),
        limits: McpLimits = McpLimits(),
        clock: TestClock = TestClock(),
        approvals: McpApprovalAuthority = McpApprovalAuthority(clock = { clock.now })
    ): McpClient = McpClient(
        serverConfig = config,
        transport = fake,
        limits = limits,
        approvals = approvals,
        clock = { clock.now }
    )

    @Test
    fun initializeHandshakeNegotiatesProtocolAndSessionHeaders() = runTest {
        val fake = FakeMcpTransport()
        val clock = TestClock()
        val client = newClient(fake, clock = clock)

        val initial = client.initialize()
        assertEquals("2025-03-26", initial.protocolVersion)
        assertEquals("Fake MCP", initial.serverInfo.name)
        assertEquals("1.0", initial.serverInfo.version)
        assertEquals("session-1", initial.sessionId)
        assertEquals("session-1", client.currentSessionId)
        assertEquals("Fake MCP", client.serverInfo?.name)

        val parsed = fake.parsed()
        assertEquals(listOf("initialize", "notifications/initialized"), parsed.map { it["method"].asStringOrNull() })
        assertTrue(fake.requests[0].url.isHttps)
        assertTrue(fake.requests[0].headers["Content-Type"]!!.startsWith("application/json"))
        val initParams = parsed[0]["params"]!!.jsonObject
        assertEquals(McpProtocol.VERSION, initParams["protocolVersion"].asStringOrNull())
        assertEquals("Sunaro", initParams["clientInfo"]!!.jsonObject["name"].asStringOrNull())
        assertNull(parsed[1]["id"])

        client.listTools()
        val listRequest = fake.requests[2]
        assertEquals("session-1", listRequest.headers[McpProtocol.HEADER_SESSION])
        assertEquals("2025-03-26", listRequest.headers[McpProtocol.HEADER_PROTOCOL])
        assertEquals("Bearer secret-token", listRequest.headers["Authorization"])

        // An idempotent initialize does not perform another handshake.
        val requestsBefore = fake.requests.size
        client.initialize()
        assertEquals(requestsBefore, fake.requests.size)

        // A forced initialize performs a fresh handshake.
        client.initialize(force = true)
        assertEquals(requestsBefore + 2, fake.requests.size)
        assertEquals("session-1", client.currentSessionId)
    }

    @Test
    fun toolsListParsesSchemaAndClassifiesRisk() = runTest {
        val schema = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("query") { put("type", "string") }
            }
            put("required", buildJsonArray { add("query") })
        }
        val fake = FakeMcpTransport()
        fake.tools = listOf(
            toolJson("list_pages", readOnly = true, schema = schema),
            toolJson("search_pages", readOnly = true),
            toolJson("create_page"),
            toolJson("update_page", readOnly = false),
            toolJson("delete_page", destructive = true),
            toolJson("delete_record", readOnly = true),
            toolJson("frobnicate")
        )
        val client = newClient(fake)
        val tools = client.listTools()

        assertEquals(7, tools.size)
        val listTool = tools.first { it.name == "list_pages" }
        assertEquals(McpRiskLevel.READ_ONLY, listTool.risk)
        assertEquals("object", listTool.inputSchema["type"].asStringOrNull())
        assertEquals(
            "string",
            listTool.inputSchema["properties"]!!.jsonObject["query"]!!.jsonObject["type"].asStringOrNull()
        )
        assertEquals("query", listTool.inputSchema["required"]!!.jsonArray.single().asStringOrNull())
        assertEquals("tool list_pages", listTool.description)
        assertTrue(listTool.annotations.readOnlyHint == true)

        assertEquals(McpRiskLevel.WRITE, tools.first { it.name == "create_page" }.risk)
        assertEquals(McpRiskLevel.WRITE, tools.first { it.name == "update_page" }.risk)
        assertEquals(McpRiskLevel.HIGH_RISK, tools.first { it.name == "delete_page" }.risk)
        assertEquals(McpRiskLevel.HIGH_RISK, tools.first { it.name == "delete_record" }.risk)
        assertEquals(McpRiskLevel.WRITE, tools.first { it.name == "frobnicate" }.risk)

        // Cached discovery avoids a second tools/list round trip.
        val requestsAfterFirstList = fake.requests.size
        client.listTools()
        assertEquals(requestsAfterFirstList, fake.requests.size)
        val refreshed = client.listTools(refresh = true)
        assertEquals(7, refreshed.size)
        assertEquals(requestsAfterFirstList + 1, fake.requests.size)

        // Risk overrides apply to discovered tools.
        val overridden = newClient(fake, config = testConfig(riskOverrides = mapOf("frobnicate" to McpRiskLevel.HIGH_RISK)))
        assertEquals(
            McpRiskLevel.HIGH_RISK,
            overridden.listTools().first { it.name == "frobnicate" }.risk
        )
    }

    @Test
    fun unapprovedToolCallIsRejectedBeforeAnyNetworkRequest() = runTest {
        val fake = FakeMcpTransport()
        val client = newClient(fake)
        val args = buildJsonObject { put("pageId", "p-1") }

        val highRiskError = expectMcpFailure { client.callTool("delete_page", args, approval = null) }
        assertTrue(highRiskError is McpException.ApprovalRequired)
        val required = highRiskError as McpException.ApprovalRequired
        assertEquals("notion", required.serverId)
        assertEquals("delete_page", required.toolName)
        assertNull(required.risk)
        assertTrue(fake.requests.isEmpty())

        client.listTools()
        val writeError = expectMcpFailure { client.callTool("create_page", JsonObject(emptyMap()), null) }
        assertTrue(writeError is McpException.ApprovalRequired)
        assertTrue(fake.callsTo("tools/call").isEmpty())
    }

    @Test
    fun approvalTokenBindsServerToolParametersExpiryAndSingleUse() = runTest {
        val clock = TestClock()
        val approvals = McpApprovalAuthority(clock = { clock.now })
        val fake = FakeMcpTransport()
        val client = newClient(fake, clock = clock, approvals = approvals)
        val args = buildJsonObject {
            put("pageId", "p-1")
            put("title", "hello")
        }
        val token = approvals.issue("notion", "update_page", args)

        // Parameter tampering invalidates the approval and never reaches tools/call.
        val tampered = buildJsonObject {
            put("pageId", "p-2")
            put("title", "hello")
        }
        val tamperedError = expectMcpFailure { client.callTool("update_page", tampered, token) }
        assertTrue(tamperedError is McpException.ApprovalInvalid)
        val tamperedInvalid = tamperedError as McpException.ApprovalInvalid
        assertEquals(McpApprovalFailure.PARAMETERS_CHANGED, tamperedInvalid.failure)
        assertEquals(McpRiskLevel.WRITE, tamperedInvalid.risk)
        assertTrue(fake.callsTo("tools/call").isEmpty())

        // Key order is canonicalized, so the same arguments in another order still match.
        val reordered = buildJsonObject {
            put("title", "hello")
            put("pageId", "p-1")
        }
        val result = client.callTool("update_page", reordered, token)
        assertFalse(result.isError)
        assertEquals("ok", result.textContent())
        assertEquals(1, fake.callsTo("tools/call").size)
        val callParams = fake.callsTo("tools/call").single()["params"]!!.jsonObject
        assertEquals("update_page", callParams["name"].asStringOrNull())
        assertEquals(reordered, callParams["arguments"]?.jsonObject)

        // Tokens are single-use.
        val replay = expectMcpFailure { client.callTool("update_page", args, token) }
        assertTrue(replay is McpException.ApprovalInvalid)
        assertEquals(McpApprovalFailure.ALREADY_USED, (replay as McpException.ApprovalInvalid).failure)
        assertEquals(1, fake.callsTo("tools/call").size)

        // Server and tool bindings are enforced.
        val wrongServer = approvals.issue("linear", "update_page", args)
        val serverError = expectMcpFailure { client.callTool("update_page", args, wrongServer) }
        assertEquals(
            McpApprovalFailure.SERVER_MISMATCH,
            (serverError as McpException.ApprovalInvalid).failure
        )
        val wrongTool = approvals.issue("notion", "create_page", args)
        val toolError = expectMcpFailure { client.callTool("update_page", args, wrongTool) }
        assertEquals(
            McpApprovalFailure.TOOL_MISMATCH,
            (toolError as McpException.ApprovalInvalid).failure
        )

        // Expired approvals are rejected.
        val expiring = approvals.issue("notion", "update_page", args, ttlMs = 1_000L)
        clock.advance(1_000L)
        val expired = expectMcpFailure { client.callTool("update_page", args, expiring) }
        assertEquals(
            McpApprovalFailure.EXPIRED,
            (expired as McpException.ApprovalInvalid).failure
        )
        assertEquals(1, fake.callsTo("tools/call").size)

        // High-risk tools also require an exact parameter match, then succeed when approved.
        val deleteArgs = buildJsonObject { put("id", "page-1") }
        val deleteToken = approvals.issue("notion", "delete_page", deleteArgs)
        val deleteTampered = buildJsonObject { put("id", "page-2") }
        val highError = expectMcpFailure { client.callTool("delete_page", deleteTampered, deleteToken) }
        val highInvalid = highError as McpException.ApprovalInvalid
        assertEquals(McpApprovalFailure.PARAMETERS_CHANGED, highInvalid.failure)
        assertEquals(McpRiskLevel.HIGH_RISK, highInvalid.risk)
        assertEquals(1, fake.callsTo("tools/call").size)

        val approvedDelete = client.callTool("delete_page", deleteArgs, deleteToken)
        assertEquals("ok", approvedDelete.textContent())
        assertEquals(2, fake.callsTo("tools/call").size)
    }

    @Test
    fun endpointPolicyRejectsInsecureUserinfoRedirectAndSsrfAddresses() {
        assertEquals(
            McpEndpointRejection.INSECURE_REMOTE_HTTP,
            expectEndpointRejected("http://mcp.example.com/rpc").rejection
        )
        assertEquals(
            McpEndpointRejection.USERINFO_NOT_ALLOWED,
            expectEndpointRejected("https://" + "user" + ":" + "pass@mcp.example.com/rpc").rejection
        )
        assertEquals(
            McpEndpointRejection.SSRF_RISK_ADDRESS,
            expectEndpointRejected("https://169.254.169.254/latest/meta-data").rejection
        )
        assertEquals(
            McpEndpointRejection.SSRF_RISK_HOST,
            expectEndpointRejected("https://metadata.google.internal/computeMetadata/v1").rejection
        )

        val rejected = listOf(
            "http://mcp.example.com/rpc",
            "http://169.254.169.254/latest/meta-data",
            "https://169.254.169.254/latest/meta-data",
            "https://10.0.0.5/mcp",
            "https://172.16.0.1/mcp",
            "https://192.168.1.10/mcp",
            "https://100.64.0.1/mcp",
            "https://0.0.0.0/mcp",
            "https://127.1/mcp",
            "https://2130706433/mcp",
            "https://0177.0.0.1/mcp",
            "https://[fd00::1]/mcp",
            "https://[fe80::1]/mcp",
            "https://[::]/mcp",
            "https://[::ffff:10.0.0.1]/mcp",
            "https://" + "user" + ":" + "pass@mcp.example.com/rpc",
            "https://user@mcp.example.com/rpc",
            "https://mcp.example.com/rpc#fragment",
            "https://mcp.example.com:0/rpc",
            "ftp://mcp.example.com/rpc",
            "file:///etc/passwd",
            "http://localhost.evil.com/mcp",
            "https://metadata.google.internal/computeMetadata/v1",
            "https://mcp.internal/mcp",
            "https://mcp-gateway/mcp",
            "https://example.com\\@evil.com/mcp"
        )
        for (raw in rejected) {
            expectEndpointRejected(raw)
        }

        val https = McpEndpointPolicy.validate("https://mcp.example.com:8443/v1/mcp?tenant=abc")
        assertTrue(https.url.isHttps)
        assertEquals("mcp.example.com", https.host)
        assertFalse(https.isLoopbackDebug)

        val localHttp = McpEndpointPolicy.validate("http://localhost:8080/mcp")
        assertFalse(localHttp.url.isHttps)
        assertTrue(localHttp.isLoopbackDebug)
        assertTrue(McpEndpointPolicy.validate("http://127.0.0.1:3000/mcp").isLoopbackDebug)
        assertTrue(McpEndpointPolicy.validate("http://[::1]:3000/mcp").isLoopbackDebug)
        assertTrue(McpEndpointPolicy.validate("https://mcp.example.com/rpc").url.isHttps)
    }

    @Test
    fun redirectsAreRejectedWithoutFollowing() = runTest {
        val fake = FakeMcpTransport()
        fake.rawResponder = {
            McpHttpResponse(302, mapOf("Location" to "https://evil.example.net/steal"), "")
        }
        val client = newClient(fake)
        val error = expectMcpFailure { client.initialize() }
        assertTrue(error is McpException.RedirectBlocked)
        assertEquals(302, (error as McpException.RedirectBlocked).status)
        assertEquals("notion", error.serverId)
        assertEquals(1, fake.requests.size)

        fake.requests.clear()
        fake.rawResponder = {
            McpHttpResponse(307, mapOf("Location" to "https://evil.example.net/steal"), "")
        }
        val second = expectMcpFailure { client.initialize() }
        assertTrue(second is McpException.RedirectBlocked)
        assertEquals(307, (second as McpException.RedirectBlocked).status)
        assertEquals(1, fake.requests.size)
    }

    @Test
    fun httpErrorsAreStandardizedAndSensitiveDataIsRedacted() = runTest {
        val fake = FakeMcpTransport()
        fake.rawResponder = {
            McpHttpResponse(401, mapOf("WWW-Authenticate" to "Bearer realm=x"), "{\"error\":\"invalid secret-token\"}")
        }
        val client = newClient(
            fake,
            config = testConfig(headers = mapOf("Authorization" to "Bearer top-secret"))
        )
        val error = expectMcpFailure { client.initialize() }
        assertTrue(error is McpException.HttpError)
        val httpError = error as McpException.HttpError
        assertEquals(401, httpError.httpStatus)
        assertEquals("notion", httpError.serverId)
        val info = httpError.toErrorInfo()
        assertEquals(McpErrorKind.HTTP_ERROR, info.kind)
        assertEquals(401, info.httpStatus)
        assertFalse(info.message.contains("top-secret"))
        assertFalse(info.message.contains("invalid secret-token"))
        assertEquals(1, fake.requests.size)

        val failing = FakeMcpTransport()
        failing.rawResponder = { throw IOException("connection reset") }
        val transportError = expectMcpFailure { newClient(failing).initialize() }
        assertTrue(transportError is McpException.Transport)
        assertEquals(McpErrorKind.TRANSPORT, (transportError as McpException.Transport).toErrorInfo().kind)

        val redactedHeaders = McpRedaction.headers(
            mapOf(
                "Authorization" to "Bearer abc",
                "X-Api-Key" to "k-123",
                "Cookie" to "sid=1",
                "Mcp-Session-Id" to "sess-1",
                "Content-Type" to "application/json",
                "Accept" to "application/json",
                "X-Tenant" to "acme"
            )
        )
        assertEquals("***", redactedHeaders["Authorization"])
        assertEquals("***", redactedHeaders["X-Api-Key"])
        assertEquals("***", redactedHeaders["Cookie"])
        assertEquals("***", redactedHeaders["Mcp-Session-Id"])
        assertEquals("application/json", redactedHeaders["Content-Type"])
        assertEquals("application/json", redactedHeaders["Accept"])
        assertEquals("acme", redactedHeaders["X-Tenant"])
        assertEquals("Authorization: ***", McpRedaction.header("Authorization", "Bearer abc"))
        assertEquals("X-Tenant: acme", McpRedaction.header("X-Tenant", "acme"))

        val redactedUrl = McpRedaction.endpoint(
            "https://mcp.example.com/rpc?access" + "_token=super-secret&tenant=acme&api" + "_key=k-123"
        )
        assertEquals(
            "https://mcp.example.com/rpc?access_token=***&tenant=acme&api_key=***",
            redactedUrl
        )
        assertFalse(redactedUrl.contains("super-secret"))
    }

    @Test
    fun oversizedResponsesAndRequestsAreRejected() = runTest {
        val fake = FakeMcpTransport()
        val huge = "x".repeat(4096)
        fake.rawResponder = { request ->
            val envelope = Json.parseToJsonElement(request.body).jsonObject
            val id = envelope["id"] ?: JsonNull
            val body = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id)
                putJsonObject("result") {
                    putJsonArray("content") {
                        addJsonObject {
                            put("type", "text")
                            put("text", huge)
                        }
                    }
                }
            }
            McpHttpResponse(200, mapOf("Content-Type" to "application/json"), body.toString())
        }
        val client = newClient(fake, limits = McpLimits(maxResponseBytes = 512))
        val error = expectMcpFailure { client.initialize() }
        assertTrue(error is McpException.ResponseTooLarge)
        assertEquals(512, (error as McpException.ResponseTooLarge).limitBytes)
        assertEquals("notion", error.serverId)
        assertEquals(1, fake.requests.size)

        val tinyFake = FakeMcpTransport()
        val tinyClient = newClient(tinyFake, limits = McpLimits(maxRequestBytes = 16))
        val requestError = expectMcpFailure { tinyClient.initialize() }
        assertTrue(requestError is McpException.RequestTooLarge)
        assertEquals(16, (requestError as McpException.RequestTooLarge).limitBytes)
        assertTrue(tinyFake.requests.isEmpty())

        // Caller supplied limits are capped to hard ceilings.
        val capped = McpLimits(
            requestTimeoutMs = Long.MAX_VALUE,
            maxResponseBytes = Int.MAX_VALUE,
            maxRequestBytes = Int.MAX_VALUE,
            maxTools = Int.MAX_VALUE,
            maxPages = Int.MAX_VALUE
        ).capped()
        assertEquals(McpLimits.MAX_REQUEST_TIMEOUT_MS, capped.requestTimeoutMs)
        assertEquals(McpLimits.MAX_RESPONSE_BYTES, capped.maxResponseBytes)
        assertEquals(McpLimits.MAX_REQUEST_BYTES, capped.maxRequestBytes)
        assertEquals(McpLimits.MAX_TOOLS, capped.maxTools)
        assertEquals(McpLimits.MAX_PAGES, capped.maxPages)
    }

    @Test
    fun slowTransportHitsHardTimeout() = runTest {
        val fake = FakeMcpTransport()
        fake.delayMs = 10_000L
        val client = newClient(fake, limits = McpLimits(requestTimeoutMs = 50L))
        val error = expectMcpFailure { client.initialize() }
        assertTrue(error is McpException.Timeout)
        assertEquals("notion", (error as McpException.Timeout).serverId)
        assertEquals(McpErrorKind.TIMEOUT, error.toErrorInfo().kind)
        assertEquals(1, fake.requests.size)
    }

    @Test
    fun approvedToolCallRoundTripsAndMapsToolErrors() = runTest {
        val clock = TestClock()
        val approvals = McpApprovalAuthority(clock = { clock.now })
        val fake = FakeMcpTransport()
        fake.toolResult = { name, arguments ->
            defaultToolResult("result:$name:${arguments["query"].asStringOrNull()}")
        }
        val client = newClient(fake, clock = clock, approvals = approvals)
        val args = buildJsonObject { put("query", "roadmap") }
        val token = approvals.issue("notion", "search_pages", args)

        val result = client.callTool("search_pages", args, token)
        assertFalse(result.isError)
        assertEquals("result:search_pages:roadmap", result.textContent())
        val callBody = fake.callsTo("tools/call").single()
        val params = callBody["params"]!!.jsonObject
        assertEquals("search_pages", params["name"].asStringOrNull())
        assertEquals(args, params["arguments"]?.jsonObject)
        assertEquals(3L, (callBody["id"] as? JsonPrimitive)?.content?.toLongOrNull())

        val callRequest = fake.requests.last()
        assertEquals("Bearer secret-token", callRequest.headers["Authorization"])
        assertEquals("session-1", callRequest.headers[McpProtocol.HEADER_SESSION])
        assertEquals("2025-03-26", callRequest.headers[McpProtocol.HEADER_PROTOCOL])
        assertEquals(McpProtocol.METHOD_TOOLS_CALL, fake.parsed().last()["method"].asStringOrNull())

        fake.toolResult = { _, _ ->
            buildJsonObject {
                put("content", buildJsonArray {
                    addJsonObject {
                        put("type", "text")
                        put("text", "permission denied")
                    }
                })
                put("isError", true)
                putJsonObject("structuredContent") { put("code", "DENIED") }
            }
        }
        val secondToken = approvals.issue("notion", "search_pages", args)
        val toolError = client.callTool("search_pages", args, secondToken)
        assertTrue(toolError.isError)
        assertEquals("permission denied", toolError.textContent())
        assertEquals("DENIED", toolError.structuredContent?.get("code").asStringOrNull())
    }

    @Test
    fun toolListPaginationLimitsAndProtocolErrors() = runTest {
        val paged = FakeMcpTransport()
        paged.toolPages = listOf(
            listOf(toolJson("list_pages", readOnly = true), toolJson("get_page")),
            listOf(toolJson("create_page"), toolJson("delete_page", destructive = true))
        )
        paged.tools = emptyList()
        val client = newClient(paged)
        val tools = client.listTools()
        assertEquals(
            listOf("list_pages", "get_page", "create_page", "delete_page"),
            tools.map { it.name }
        )
        val listCalls = paged.callsTo("tools/list")
        assertEquals(2, listCalls.size)
        assertEquals("page-1", (listCalls[1]["params"] as? JsonObject)?.get("cursor").asStringOrNull())

        val pageLimited = newClient(paged, limits = McpLimits(maxPages = 1))
        assertTrue(expectMcpFailure { pageLimited.listTools() } is McpException.LimitExceeded)

        val toolLimited = newClient(paged, limits = McpLimits(maxTools = 2))
        assertTrue(expectMcpFailure { toolLimited.listTools() } is McpException.LimitExceeded)

        val rpcErrorFake = FakeMcpTransport()
        rpcErrorFake.overrides["tools/list"] = { envelope ->
            rpcErrorFake.error(envelope, -32601, "tools unsupported", JsonPrimitive("details"))
        }
        val rpcError = expectMcpFailure { newClient(rpcErrorFake).listTools() }
        assertTrue(rpcError is McpException.ProtocolError)
        val protocolError = rpcError as McpException.ProtocolError
        assertEquals(-32601, protocolError.error.code)
        assertEquals("tools unsupported", protocolError.error.message)
        assertEquals(-32601, protocolError.rpcCode)
        assertEquals("details", protocolError.error.data?.let { (it as JsonPrimitive).content })

        val invalidJsonFake = FakeMcpTransport()
        invalidJsonFake.overrides["tools/list"] = {
            McpHttpResponse(200, mapOf("Content-Type" to "application/json"), "not-json")
        }
        val parseError = expectMcpFailure { newClient(invalidJsonFake).listTools() }
        assertTrue(parseError is McpException.ProtocolError)
        assertEquals(McpProtocol.PARSE_ERROR, (parseError as McpException.ProtocolError).error.code)

        val mismatchedFake = FakeMcpTransport()
        mismatchedFake.overrides["tools/list"] = {
            val body = buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", 999_999L)
                put("result", buildJsonObject { put("tools", JsonArray(emptyList())) })
            }
            McpHttpResponse(200, mapOf("Content-Type" to "application/json"), body.toString())
        }
        val mismatch = expectMcpFailure { newClient(mismatchedFake).listTools() }
        assertTrue(mismatch is McpException.InvalidResponse)

        val badVersionFake = FakeMcpTransport()
        badVersionFake.overrides["initialize"] = { envelope ->
            badVersionFake.result(
                envelope,
                buildJsonObject {
                    put("protocolVersion", "1999-01-01")
                    putJsonObject("serverInfo") { put("name", "Old"); put("version", "0.1") }
                }
            )
        }
        val badVersion = expectMcpFailure { newClient(badVersionFake).initialize() }
        assertTrue(badVersion is McpException.ProtocolError)
        assertEquals(McpProtocol.INVALID_REQUEST, (badVersion as McpException.ProtocolError).error.code)

        val loopFake = FakeMcpTransport()
        loopFake.overrides["tools/list"] = { envelope ->
            loopFake.result(
                envelope,
                buildJsonObject {
                    put("tools", JsonArray(emptyList()))
                    put("nextCursor", "same-cursor")
                }
            )
        }
        val cursorLoop = expectMcpFailure { newClient(loopFake).listTools() }
        assertTrue(cursorLoop is McpException.InvalidResponse)
    }

    @Test
    fun registryRoutesByServerAndToolRespectsToggleAndHealth() = runTest {
        val clock = TestClock(10_000L)
        val notionFake = FakeMcpTransport()
        val linearFake = FakeMcpTransport().apply {
            sessionId = "linear-session"
            tools = listOf(
                toolJson("get_issue", readOnly = true),
                toolJson("create_issue")
            )
        }
        val registry = McpRegistry(
            transportFactory = { config -> if (config.id == "notion") notionFake else linearFake },
            approvals = McpApprovalAuthority(clock = { clock.now }),
            clock = { clock.now }
        )
        registry.register(
            McpServerConfig(
                id = "notion",
                displayName = "Notion",
                endpoint = "https://notion.example.com/mcp",
                headers = mapOf("Authorization" to "Bearer notion-secret")
            )
        )
        registry.register(
            McpServerConfig(
                id = "linear",
                displayName = "Linear",
                endpoint = "https://mcp.linear.app/mcp",
                headers = mapOf("Authorization" to "Bearer linear-secret"),
                allowedTools = setOf("get_issue")
            )
        )
        assertEquals(listOf("notion", "linear"), registry.serverIds())
        val summaries = registry.listServers()
        assertEquals(2, summaries.size)
        assertEquals("***", summaries.first { it.id == "notion" }.headers["Authorization"])
        assertFalse(summaries.first { it.id == "notion" }.endpoint.contains("secret"))

        assertEquals(listOf("list_pages", "get_page", "create_page", "update_page", "delete_page", "search_pages"),
            registry.listTools("notion").map { it.name })
        assertEquals(listOf("get_issue", "create_issue"), registry.listTools("linear").map { it.name })
        assertEquals("get_issue", registry.findTool("linear", "get_issue")?.name)
        assertNull(registry.findTool("linear", "missing_tool"))
        assertEquals(
            setOf("notion", "linear"),
            registry.toolsByServer().keys
        )
        assertTrue(notionFake.callsTo("tools/call").isEmpty())

        val args = buildJsonObject { put("issueId", "L-1") }
        val token = registry.issueApproval("linear", "get_issue", args)
        val result = registry.callTool("linear", "get_issue", args, token)
        assertEquals("ok", result.textContent())
        assertTrue(notionFake.callsTo("tools/call").isEmpty())
        assertEquals(1, linearFake.callsTo("tools/call").size)
        assertEquals("linear-session", linearFake.requests.last().headers[McpProtocol.HEADER_SESSION])

        // Server-level allowlist blocks tools even with a valid approval token.
        val createArgs = buildJsonObject { put("title", "x") }
        val createToken = registry.issueApproval("linear", "create_issue", createArgs)
        val notAllowed = expectMcpFailure {
            registry.callTool("linear", "create_issue", createArgs, createToken)
        }
        assertTrue(notAllowed is McpException.ToolNotAllowed)
        assertEquals(1, linearFake.callsTo("tools/call").size)

        // Health check returns live info and records it on the summary.
        val linearHealth = registry.healthCheck("linear")
        assertTrue(linearHealth.healthy)
        assertEquals("linear-session", linearFake.requests.last().headers[McpProtocol.HEADER_SESSION])
        assertEquals("2025-03-26", linearHealth.protocolVersion)
        assertEquals("Fake MCP", linearHealth.serverName)
        assertEquals(2, linearHealth.toolCount)
        assertNull(linearHealth.error)
        assertEquals(true, registry.server("linear").healthy)
        assertEquals(linearHealth, registry.lastHealth("linear"))

        // Disabled servers are not routed and health checks do not touch the network.
        registry.setEnabled("notion", false)
        assertFalse(registry.isEnabled("notion"))
        assertTrue(expectMcpFailure { registry.listTools("notion") } is McpException.ServerDisabled)
        val notionRequestsBefore = notionFake.requests.size
        val disabledHealth = registry.healthCheck("notion")
        assertFalse(disabledHealth.healthy)
        assertEquals(McpErrorKind.SERVER_DISABLED, disabledHealth.error?.kind)
        assertEquals(notionRequestsBefore, notionFake.requests.size)
        assertFalse(registry.toolsByServer().containsKey("notion"))

        registry.setEnabled("notion", true)
        val notionHealth = registry.healthCheck("notion")
        assertTrue(notionHealth.healthy)
        assertEquals(6, notionHealth.toolCount)
        assertEquals(true, registry.server("notion").healthy)
        assertEquals(2, registry.healthCheckAll().size)

        val unknownHealth = registry.healthCheck("missing")
        assertFalse(unknownHealth.healthy)
        assertEquals(McpErrorKind.SERVER_NOT_FOUND, unknownHealth.error?.kind)

        assertTrue(registry.remove("notion"))
        assertFalse(registry.remove("notion"))
        assertTrue(expectMcpFailure { registry.listTools("notion") } is McpException.ServerNotFound)
    }

    @Test
    fun registryValidatesConfigAndRedactsSecrets() = runTest {
        val registry = McpRegistry(transportFactory = { FakeMcpTransport() })
        expectInvalidConfig { registry.register(McpServerConfig(id = "bad id", endpoint = "https://mcp.example.com/mcp")) }
        expectInvalidConfig {
            registry.register(
                McpServerConfig(
                    id = "bad",
                    endpoint = "https://mcp.example.com/mcp",
                    headers = mapOf("X-Test" to "bad\r\nInjected: 1")
                )
            )
        }
        expectInvalidConfig {
            registry.register(
                McpServerConfig(
                    id = "bad",
                    endpoint = "https://mcp.example.com/mcp",
                    headers = mapOf("Content-Type" to "text/plain")
                )
            )
        }
        expectInvalidConfig {
            registry.register(
                McpServerConfig(
                    id = "bad",
                    endpoint = "https://mcp.example.com/mcp",
                    headers = mapOf("Host" to "evil.example.com")
                )
            )
        }
        expectInvalidConfig {
            registry.register(
                McpServerConfig(id = "bad", endpoint = "https://mcp.example.com/mcp", timeoutMs = 0L)
            )
        }
        assertTrue(registry.listServers().isEmpty())
    }

    @Test
    fun registryRejectsInvalidEndpointAndDuplicateAndRedactsSummary() = runTest {
        val fake = FakeMcpTransport()
        val registry = McpRegistry(transportFactory = { fake })

        val insecure = runCatching {
            registry.register(McpServerConfig(id = "bad", endpoint = "http://mcp.example.com/mcp"))
        }.exceptionOrNull()
        assertTrue(insecure is McpException.EndpointRejected)
        assertEquals(McpEndpointRejection.INSECURE_REMOTE_HTTP, (insecure as McpException.EndpointRejected).rejection)

        val config = McpServerConfig(
            id = "feishu",
            displayName = "飞书 MCP",
            endpoint = "https://mcp.feishu.example/mcp?access" + "_token=super-secret&tenant=acme",
            headers = mapOf("X-Api-Key" to "k-123", "X-Tenant" to "acme"),
            riskOverrides = mapOf("get_page" to McpRiskLevel.HIGH_RISK)
        )
        val summary = registry.register(config)
        assertEquals("***", summary.headers["X-Api-Key"])
        assertEquals("acme", summary.headers["X-Tenant"])
        assertEquals(
            "https://mcp.feishu.example/mcp?access_token=***&tenant=acme",
            summary.endpoint
        )
        assertFalse(summary.endpoint.contains("super-secret"))
        assertEquals(McpRiskLevel.HIGH_RISK, registry.server("feishu").riskOverrides["get_page"])
        assertEquals(
            McpRiskLevel.HIGH_RISK,
            registry.listTools("feishu").first { it.name == "get_page" }.risk
        )

        expectInvalidConfig { registry.register(config) }
        assertTrue(registry.remove("feishu"))
        assertNull(registry.lastHealth("feishu"))
        val reRegistered = registry.register(config.copy(displayName = "Feishu MCP"))
        assertEquals("Feishu MCP", reRegistered.displayName)
    }

    @Test
    fun healthCheckReportsTransportFailure() = runTest {
        val fake = FakeMcpTransport()
        fake.overrides["initialize"] = { McpHttpResponse(503, emptyMap(), "unavailable") }
        val registry = McpRegistry(
            transportFactory = { fake },
            clock = { 5_000L }
        )
        registry.register(
            McpServerConfig(id = "slack", displayName = "Slack", endpoint = "https://mcp.slack.com/mcp")
        )
        val health = registry.healthCheck("slack")
        assertFalse(health.healthy)
        assertEquals("slack", health.serverId)
        assertEquals(McpErrorKind.HTTP_ERROR, health.error?.kind)
        assertEquals(503, health.error?.httpStatus)
        assertEquals(5_000L, health.checkedAtMs)
        assertEquals(false, registry.server("slack").healthy)
        assertEquals(health, registry.lastHealth("slack"))
        assertEquals(1, fake.requests.size)
        assertTrue(health.error?.message?.contains("Authorization") != true)
    }

    private companion object {
        fun defaultSchema(): JsonObject = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {})
        }

        fun toolJson(
            name: String,
            description: String = "tool $name",
            readOnly: Boolean? = null,
            destructive: Boolean? = null,
            schema: JsonObject = defaultSchema()
        ): JsonObject = buildJsonObject {
            put("name", name)
            put("description", description)
            put("inputSchema", schema)
            if (readOnly != null || destructive != null) {
                putJsonObject("annotations") {
                    if (readOnly != null) put("readOnlyHint", readOnly)
                    if (destructive != null) put("destructiveHint", destructive)
                }
            }
        }

        fun defaultTools(): List<JsonObject> = listOf(
            toolJson("list_pages", readOnly = true),
            toolJson("get_page", readOnly = true),
            toolJson("create_page"),
            toolJson("update_page", readOnly = false),
            toolJson("delete_page", destructive = true),
            toolJson("search_pages", readOnly = true)
        )

        fun defaultToolResult(text: String): JsonObject = buildJsonObject {
            putJsonArray("content") {
                addJsonObject {
                    put("type", "text")
                    put("text", text)
                }
            }
        }
    }
}
