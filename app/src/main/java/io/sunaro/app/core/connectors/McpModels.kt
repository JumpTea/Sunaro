// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object McpProtocol {
    const val JSONRPC = "2.0"
    const val VERSION = "2025-03-26"
    val SUPPORTED_VERSIONS: Set<String> = setOf("2024-11-05", "2025-03-26", "2025-06-18")
    const val METHOD_INITIALIZE = "initialize"
    const val METHOD_INITIALIZED = "notifications/initialized"
    const val METHOD_TOOLS_LIST = "tools/list"
    const val METHOD_TOOLS_CALL = "tools/call"
    const val METHOD_PING = "ping"
    const val HEADER_SESSION = "Mcp-Session-Id"
    const val HEADER_PROTOCOL = "MCP-Protocol-Version"
    const val CLIENT_NAME = "Sunaro"
    const val CLIENT_VERSION = "1.0"
    const val PARSE_ERROR = -32700
    const val INVALID_REQUEST = -32600
    const val METHOD_NOT_FOUND = -32601
    const val INVALID_PARAMS = -32602
    const val INTERNAL_ERROR = -32603
}

internal val McpJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = false
    allowSpecialFloatingPointValues = false
}

internal fun JsonElement?.asStringOrNull(): String? =
    (this as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonElement?.asBoolOrNull(): Boolean? =
    (this as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull()

internal fun JsonElement?.asLongOrNull(): Long? =
    (this as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()

data class McpLimits(
    val requestTimeoutMs: Long = 15_000L,
    val maxResponseBytes: Int = 1_000_000,
    val maxRequestBytes: Int = 256_000,
    val maxTools: Int = 512,
    val maxPages: Int = 20
) {
    init {
        require(requestTimeoutMs > 0L) { "requestTimeoutMs must be positive" }
        require(maxResponseBytes > 0) { "maxResponseBytes must be positive" }
        require(maxRequestBytes > 0) { "maxRequestBytes must be positive" }
        require(maxTools > 0) { "maxTools must be positive" }
        require(maxPages > 0) { "maxPages must be positive" }
    }

    /** Clamp caller-supplied values to the module's non-negotiable hard ceilings. */
    fun capped(): McpLimits = McpLimits(
        requestTimeoutMs = requestTimeoutMs.coerceAtMost(MAX_REQUEST_TIMEOUT_MS),
        maxResponseBytes = maxResponseBytes.coerceAtMost(MAX_RESPONSE_BYTES),
        maxRequestBytes = maxRequestBytes.coerceAtMost(MAX_REQUEST_BYTES),
        maxTools = maxTools.coerceAtMost(MAX_TOOLS),
        maxPages = maxPages.coerceAtMost(MAX_PAGES)
    )

    fun withServerTimeout(timeoutMs: Long?): McpLimits {
        val base = capped()
        if (timeoutMs == null) return base
        require(timeoutMs > 0L) { "timeoutMs must be positive" }
        return base.copy(requestTimeoutMs = timeoutMs.coerceAtMost(MAX_REQUEST_TIMEOUT_MS))
    }

    companion object {
        const val MAX_REQUEST_TIMEOUT_MS = 60_000L
        const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024
        const val MAX_REQUEST_BYTES = 2 * 1024 * 1024
        const val MAX_TOOLS = 4096
        const val MAX_PAGES = 100
    }
}

enum class McpRiskLevel {
    READ_ONLY,
    WRITE,
    HIGH_RISK;

    val isWriteOrHigher: Boolean get() = this != READ_ONLY
}

data class McpToolAnnotations(
    val title: String? = null,
    val readOnlyHint: Boolean? = null,
    val destructiveHint: Boolean? = null,
    val idempotentHint: Boolean? = null,
    val openWorldHint: Boolean? = null
)

data class McpTool(
    val name: String,
    val title: String? = null,
    val description: String = "",
    val inputSchema: JsonObject = JsonObject(emptyMap()),
    val outputSchema: JsonObject? = null,
    val annotations: McpToolAnnotations = McpToolAnnotations(),
    val risk: McpRiskLevel = McpRiskLevel.WRITE
)

data class McpContent(
    val type: String,
    val text: String? = null,
    val raw: JsonObject = JsonObject(emptyMap())
)

data class McpToolResult(
    val content: List<McpContent> = emptyList(),
    val isError: Boolean = false,
    val structuredContent: JsonObject? = null
) {
    fun textContent(): String = content.mapNotNull { it.text }.joinToString("\n")
}

data class McpServerInfo(
    val name: String,
    val version: String = ""
)

data class McpInitializeResult(
    val protocolVersion: String,
    val serverInfo: McpServerInfo,
    val capabilities: JsonObject = JsonObject(emptyMap()),
    val sessionId: String? = null
)

data class McpServerConfig(
    val id: String,
    val endpoint: String,
    val displayName: String = id,
    val enabled: Boolean = true,
    val headers: Map<String, String> = emptyMap(),
    val riskOverrides: Map<String, McpRiskLevel> = emptyMap(),
    val allowedTools: Set<String>? = null,
    val deniedTools: Set<String> = emptySet(),
    val timeoutMs: Long? = null
)

data class McpServerSummary(
    val id: String,
    val displayName: String,
    val endpoint: String,
    val enabled: Boolean,
    val headers: Map<String, String>,
    val riskOverrides: Map<String, McpRiskLevel>,
    val allowedTools: Set<String>?,
    val deniedTools: Set<String>,
    val timeoutMs: Long?,
    val healthy: Boolean? = null,
    val lastHealth: McpHealth? = null
)

data class McpHttpRequest(
    val url: HttpUrl,
    val headers: Map<String, String>,
    val body: String,
    val timeoutMs: Long,
    val maxResponseBytes: Int
)

data class McpHttpResponse(
    val statusCode: Int,
    val headers: Map<String, String> = emptyMap(),
    val body: String = "",
    val contentType: String? = null
)

interface McpHttpTransport {
    suspend fun post(request: McpHttpRequest): McpHttpResponse
}

enum class McpErrorKind {
    INVALID_CONFIG,
    ENDPOINT_REJECTED,
    SERVER_NOT_FOUND,
    SERVER_DISABLED,
    TIMEOUT,
    TRANSPORT,
    REDIRECT_BLOCKED,
    HTTP_ERROR,
    RESPONSE_TOO_LARGE,
    REQUEST_TOO_LARGE,
    INVALID_RESPONSE,
    PROTOCOL_ERROR,
    APPROVAL_REQUIRED,
    APPROVAL_INVALID,
    TOOL_NOT_FOUND,
    TOOL_NOT_ALLOWED,
    LIMIT_EXCEEDED
}

data class McpErrorInfo(
    val kind: McpErrorKind,
    val message: String,
    val httpStatus: Int? = null,
    val rpcCode: Int? = null,
    val approvalFailure: McpApprovalFailure? = null
)

data class McpJsonRpcError(
    val code: Int,
    val message: String,
    val data: JsonElement? = null
)

enum class McpEndpointRejection {
    INVALID_URL,
    UNSUPPORTED_SCHEME,
    INSECURE_REMOTE_HTTP,
    USERINFO_NOT_ALLOWED,
    MISSING_HOST,
    INVALID_PORT,
    FRAGMENT_NOT_ALLOWED,
    SSRF_RISK_ADDRESS,
    SSRF_RISK_HOST
}

enum class McpApprovalFailure {
    INVALID_SIGNATURE,
    SERVER_MISMATCH,
    TOOL_MISMATCH,
    PARAMETERS_CHANGED,
    EXPIRED,
    NOT_YET_VALID,
    ALREADY_USED
}

data class McpHealth(
    val serverId: String,
    val healthy: Boolean,
    val protocolVersion: String? = null,
    val serverName: String? = null,
    val serverVersion: String? = null,
    val toolCount: Int? = null,
    val latencyMs: Long? = null,
    val error: McpErrorInfo? = null,
    val checkedAtMs: Long = 0L
)

sealed class McpException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    abstract val kind: McpErrorKind
    open val httpStatus: Int? get() = null
    open val rpcCode: Int? get() = null
    open val approvalFailure: McpApprovalFailure? get() = null

    fun toErrorInfo(): McpErrorInfo = McpErrorInfo(
        kind = kind,
        message = message ?: kind.name,
        httpStatus = httpStatus,
        rpcCode = rpcCode,
        approvalFailure = approvalFailure
    )

    class InvalidConfig(message: String) : McpException(message) {
        override val kind: McpErrorKind get() = McpErrorKind.INVALID_CONFIG
    }

    class EndpointRejected(
        val rejection: McpEndpointRejection,
        detail: String
    ) : McpException("MCP endpoint rejected (${rejection.name}): $detail") {
        override val kind: McpErrorKind get() = McpErrorKind.ENDPOINT_REJECTED
    }

    class ServerNotFound(val serverId: String) : McpException("MCP server not found: $serverId") {
        override val kind: McpErrorKind get() = McpErrorKind.SERVER_NOT_FOUND
    }

    class ServerDisabled(val serverId: String) : McpException("MCP server disabled: $serverId") {
        override val kind: McpErrorKind get() = McpErrorKind.SERVER_DISABLED
    }

    class Timeout(val serverId: String) : McpException("MCP request timed out: $serverId") {
        override val kind: McpErrorKind get() = McpErrorKind.TIMEOUT
    }

    class Transport(
        val serverId: String,
        detail: String = "MCP transport failure",
        cause: Throwable? = null
    ) : McpException("$detail ($serverId)", cause) {
        override val kind: McpErrorKind get() = McpErrorKind.TRANSPORT
    }

    class RedirectBlocked(val serverId: String, val status: Int) :
        McpException("MCP redirect blocked: HTTP $status") {
        override val kind: McpErrorKind get() = McpErrorKind.REDIRECT_BLOCKED
    }

    class HttpError(val serverId: String, override val httpStatus: Int) :
        McpException("MCP HTTP error: status $httpStatus") {
        override val kind: McpErrorKind get() = McpErrorKind.HTTP_ERROR
    }

    class ResponseTooLarge(val serverId: String, val limitBytes: Int) :
        McpException("MCP response exceeds limit of $limitBytes bytes") {
        override val kind: McpErrorKind get() = McpErrorKind.RESPONSE_TOO_LARGE
    }

    class RequestTooLarge(val serverId: String, val limitBytes: Int) :
        McpException("MCP request exceeds limit of $limitBytes bytes") {
        override val kind: McpErrorKind get() = McpErrorKind.REQUEST_TOO_LARGE
    }

    class InvalidResponse(val serverId: String, detail: String) :
        McpException("Invalid MCP response: $detail") {
        override val kind: McpErrorKind get() = McpErrorKind.INVALID_RESPONSE
    }

    class ProtocolError(val error: McpJsonRpcError) :
        McpException("MCP protocol error ${error.code}: ${error.message}") {
        override val kind: McpErrorKind get() = McpErrorKind.PROTOCOL_ERROR
        override val rpcCode: Int get() = error.code
    }

    class ApprovalRequired(
        val serverId: String,
        val toolName: String,
        val risk: McpRiskLevel? = null
    ) : McpException(
        "Explicit approval required for $serverId/$toolName" + (risk?.let { " (${it.name})" } ?: "")
    ) {
        override val kind: McpErrorKind get() = McpErrorKind.APPROVAL_REQUIRED
    }

    class ApprovalInvalid(
        val failure: McpApprovalFailure,
        val serverId: String,
        val toolName: String,
        val risk: McpRiskLevel
    ) : McpException("Approval token rejected for $serverId/$toolName (${failure.name}, risk=${risk.name})") {
        override val kind: McpErrorKind get() = McpErrorKind.APPROVAL_INVALID
        override val approvalFailure: McpApprovalFailure get() = failure
    }

    class ToolNotFound(val serverId: String, val toolName: String) :
        McpException("MCP tool not found: $serverId/$toolName") {
        override val kind: McpErrorKind get() = McpErrorKind.TOOL_NOT_FOUND
    }

    class ToolNotAllowed(val serverId: String, val toolName: String) :
        McpException("MCP tool not allowed: $serverId/$toolName") {
        override val kind: McpErrorKind get() = McpErrorKind.TOOL_NOT_ALLOWED
    }

    class LimitExceeded(val serverId: String, detail: String) :
        McpException("MCP limit exceeded: $detail") {
        override val kind: McpErrorKind get() = McpErrorKind.LIMIT_EXCEEDED
    }

    companion object {
        internal fun normalize(error: Throwable, serverId: String): McpException = when (error) {
            is McpException -> error
            is java.util.concurrent.TimeoutException -> Timeout(serverId)
            is java.io.InterruptedIOException -> Timeout(serverId)
            else -> Transport(serverId, "MCP transport failure", error)
        }
    }
}

/** Deterministic canonical JSON used to bind an approval to the exact tool arguments. */
object McpCanonicalJson {
    private const val HEX_DIGITS = "0123456789abcdef"

    fun canonical(element: JsonElement): String = buildString { appendCanonical(this, element) }

    fun paramsHash(arguments: JsonObject): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(canonical(arguments).toByteArray(Charsets.UTF_8))
        return hex(digest)
    }

    private fun appendCanonical(out: StringBuilder, element: JsonElement) {
        when (element) {
            is JsonObject -> {
                out.append('{')
                var first = true
                for (key in element.keys.sorted()) {
                    if (!first) out.append(',')
                    first = false
                    appendJsonString(out, key)
                    out.append(':')
                    appendCanonical(out, element.getValue(key))
                }
                out.append('}')
            }
            is JsonArray -> {
                out.append('[')
                element.forEachIndexed { index, item ->
                    if (index > 0) out.append(',')
                    appendCanonical(out, item)
                }
                out.append(']')
            }
            is JsonNull -> out.append("null")
            is JsonPrimitive -> {
                if (element.isString) {
                    appendJsonString(out, element.content)
                } else {
                    val content = element.content
                    val numeric = content.toDoubleOrNull()
                    if ((numeric != null && !numeric.isFinite()) ||
                        content == "NaN" || content == "Infinity" || content == "-Infinity" ||
                        content == "+Infinity"
                    ) {
                        throw IllegalArgumentException("Non-finite JSON number is not allowed")
                    }
                    out.append(content)
                }
            }
            else -> throw IllegalArgumentException("Unsupported JSON element")
        }
    }

    private fun appendJsonString(out: StringBuilder, value: String) {
        out.append('"')
        for (char in value) {
            when (char) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> {
                    val code = char.code
                    if (code < 0x20 || code > 0x7e) {
                        out.append("\\u")
                        out.append(HEX_DIGITS[(code ushr 12) and 0xF])
                        out.append(HEX_DIGITS[(code ushr 8) and 0xF])
                        out.append(HEX_DIGITS[(code ushr 4) and 0xF])
                        out.append(HEX_DIGITS[code and 0xF])
                    } else {
                        out.append(char)
                    }
                }
            }
        }
        out.append('"')
    }

    internal fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
}

/**
 * A user-issued approval bound to one server, one tool and the canonical hash of the exact
 * arguments. Tokens are HMAC-signed by [McpApprovalAuthority], expire, and are single-use.
 */
class ApprovalToken internal constructor(
    val tokenId: String,
    val serverId: String,
    val toolName: String,
    val paramsHash: String,
    val issuedAtMs: Long,
    val expiresAtMs: Long,
    internal val signature: String
) {
    override fun toString(): String =
        "ApprovalToken(tokenId=$tokenId, serverId=$serverId, toolName=$toolName, expiresAtMs=$expiresAtMs)"
}

class McpApprovalAuthority(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val maxTtlMs: Long = DEFAULT_MAX_TTL_MS,
    private val defaultTtlMs: Long = DEFAULT_TTL_MS,
    private val maxRememberedTokens: Int = 4096
) {
    init {
        require(maxTtlMs > 0L) { "maxTtlMs must be positive" }
        require(defaultTtlMs > 0L) { "defaultTtlMs must be positive" }
        require(maxRememberedTokens > 0) { "maxRememberedTokens must be positive" }
    }

    private val secret = ByteArray(32).also { SecureRandom().nextBytes(it) }
    private val lock = Any()
    private val consumed = LinkedHashMap<String, Long>()
    private val evictedTokenBits = BooleanArray(
        maxOf(4096, minOf(maxRememberedTokens.toLong() * 16L, 262_144L).toInt())
    )

    fun issue(
        serverId: String,
        toolName: String,
        arguments: JsonObject,
        ttlMs: Long = defaultTtlMs
    ): ApprovalToken {
        require(serverId.isNotBlank()) { "serverId must not be blank" }
        require(toolName.isNotBlank()) { "toolName must not be blank" }
        require(ttlMs > 0L) { "ttlMs must be positive" }
        val now = clock()
        val effectiveTtl = minOf(ttlMs, maxTtlMs)
        val expiresAt = if (now > Long.MAX_VALUE - effectiveTtl) Long.MAX_VALUE else now + effectiveTtl
        val tokenId = randomHex(16)
        val paramsHash = McpCanonicalJson.paramsHash(arguments)
        val signature = sign(serverId, toolName, paramsHash, expiresAt, tokenId)
        return ApprovalToken(
            tokenId = tokenId,
            serverId = serverId,
            toolName = toolName,
            paramsHash = paramsHash,
            issuedAtMs = now,
            expiresAtMs = expiresAt,
            signature = signature
        )
    }

    /**
     * Verifies signature, binding, expiry and parameter hash, then consumes the token atomically.
     * Returns null on success or the precise rejection reason. A tampered parameter set does not
     * burn the token; a mismatched call is rejected without consuming it.
     */
    fun verifyAndConsume(
        token: ApprovalToken,
        serverId: String,
        toolName: String,
        arguments: JsonObject,
        nowMs: Long = clock()
    ): McpApprovalFailure? {
        val expected = sign(token.serverId, token.toolName, token.paramsHash, token.expiresAtMs, token.tokenId)
        if (!constantTimeEquals(expected, token.signature)) return McpApprovalFailure.INVALID_SIGNATURE
        if (token.serverId != serverId) return McpApprovalFailure.SERVER_MISMATCH
        if (token.toolName != toolName) return McpApprovalFailure.TOOL_MISMATCH
        if (nowMs < token.issuedAtMs) return McpApprovalFailure.NOT_YET_VALID
        if (nowMs >= token.expiresAtMs) return McpApprovalFailure.EXPIRED
        val actualHash = McpCanonicalJson.paramsHash(arguments)
        if (!constantTimeEquals(token.paramsHash, actualHash)) return McpApprovalFailure.PARAMETERS_CHANGED
        synchronized(lock) {
            purgeLocked(nowMs)
            if (consumed.containsKey(token.tokenId) || wasEvictedLocked(token.tokenId)) {
                return McpApprovalFailure.ALREADY_USED
            }
            consumed[token.tokenId] = token.expiresAtMs
            while (consumed.size > maxRememberedTokens) {
                val iterator = consumed.entries.iterator()
                if (!iterator.hasNext()) break
                val evicted = iterator.next()
                iterator.remove()
                rememberEvictedLocked(evicted.key)
            }
        }
        return null
    }

    private fun purgeLocked(now: Long) {
        val iterator = consumed.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value <= now) iterator.remove()
        }
    }

    private fun rememberEvictedLocked(tokenId: String) {
        forEachTokenBit(tokenId) { index -> evictedTokenBits[index] = true }
    }

    private fun wasEvictedLocked(tokenId: String): Boolean {
        var present = true
        forEachTokenBit(tokenId) { index -> if (!evictedTokenBits[index]) present = false }
        return present
    }

    private fun forEachTokenBit(tokenId: String, action: (Int) -> Unit) {
        val digest = MessageDigest.getInstance("SHA-256").digest(tokenId.toByteArray(Charsets.UTF_8))
        val bitCount = evictedTokenBits.size
        for (index in 0 until 3) {
            val offset = index * 4
            val value = ((digest[offset].toInt() and 0xFF) shl 24) or
                ((digest[offset + 1].toInt() and 0xFF) shl 16) or
                ((digest[offset + 2].toInt() and 0xFF) shl 8) or
                (digest[offset + 3].toInt() and 0xFF)
            action(Math.floorMod(value, bitCount))
        }
    }

    private fun sign(
        serverId: String,
        toolName: String,
        paramsHash: String,
        expiresAtMs: Long,
        tokenId: String
    ): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret, "HmacSHA256"))
        val payload = listOf(serverId, toolName, paramsHash, expiresAtMs.toString(), tokenId)
            .joinToString("\n")
        return McpCanonicalJson.hex(mac.doFinal(payload.toByteArray(Charsets.UTF_8)))
    }

    private fun randomHex(size: Int): String {
        val bytes = ByteArray(size)
        SecureRandom().nextBytes(bytes)
        return McpCanonicalJson.hex(bytes)
    }

    private fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    companion object {
        const val DEFAULT_TTL_MS = 120_000L
        const val DEFAULT_MAX_TTL_MS = 600_000L
    }
}
