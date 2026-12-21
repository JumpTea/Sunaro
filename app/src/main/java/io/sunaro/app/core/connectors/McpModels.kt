// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI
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

data class ValidatedEndpoint(
    val url: HttpUrl,
    val isLoopbackDebug: Boolean,
    val host: String
)

/**
 * Endpoint guard shared by URL validation and the DNS resolver used by the OkHttp transport.
 * Only HTTPS endpoints are accepted, plus cleartext loopback endpoints for local debugging.
 * Userinfo, fragments, ambiguous numeric hosts, private/link-local/loopback (unless debug)
 * and reserved address ranges are rejected.
 */
object McpEndpointPolicy {
    private val SAFE_LABEL = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")
    private val IPV4_LIKE = Regex(
        "^(?:0x[0-9a-f]+|[0-9]+)(?:\\.(?:0x[0-9a-f]+|[0-9]+)){0,3}$",
        RegexOption.IGNORE_CASE
    )
    private val BLOCKED_HOSTS = setOf(
        "metadata",
        "metadata.google.internal",
        "metadata.goog",
        "instance-data",
        "instance-data.ec2.internal",
        "metadata.azure.internal"
    )

    fun validate(raw: String): ValidatedEndpoint {
        if (raw.isBlank() || raw.length > 4096) {
            throw McpException.EndpointRejected(McpEndpointRejection.INVALID_URL, "端点为空或过长")
        }
        if (raw.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7f } || '\\' in raw) {
            throw McpException.EndpointRejected(McpEndpointRejection.INVALID_URL, "端点包含非法字符")
        }
        val uri = try {
            URI(raw)
        } catch (_: Exception) {
            throw McpException.EndpointRejected(McpEndpointRejection.INVALID_URL, "端点 URL 无法解析")
        }
        val scheme = uri.scheme?.lowercase()
            ?: throw McpException.EndpointRejected(McpEndpointRejection.UNSUPPORTED_SCHEME, "缺少 URL scheme")
        if (scheme != "https" && scheme != "http") {
            throw McpException.EndpointRejected(McpEndpointRejection.UNSUPPORTED_SCHEME, "仅支持 HTTPS（或 localhost HTTP 调试）")
        }
        if (uri.rawUserInfo != null || uri.userInfo != null) {
            throw McpException.EndpointRejected(McpEndpointRejection.USERINFO_NOT_ALLOWED, "禁止在端点 URL 中携带用户凭据")
        }
        if (uri.rawFragment != null) {
            throw McpException.EndpointRejected(McpEndpointRejection.FRAGMENT_NOT_ALLOWED, "端点 URL 不允许 fragment")
        }
        if (uri.port == 0) {
            throw McpException.EndpointRejected(McpEndpointRejection.INVALID_PORT, "端口无效")
        }
        if (uri.port > 65535) {
            throw McpException.EndpointRejected(McpEndpointRejection.INVALID_PORT, "端口超出范围")
        }
        val rawHost = uri.host
            ?: throw McpException.EndpointRejected(McpEndpointRejection.MISSING_HOST, "缺少有效主机名")
        val lowerHost = rawHost.lowercase()
        val bracketedIpv6 = lowerHost.startsWith("[") && lowerHost.endsWith("]")
        val bareHost = if (bracketedIpv6) lowerHost.substring(1, lowerHost.length - 1) else lowerHost.removeSuffix(".")
        if (bareHost.isBlank() || '%' in bareHost) {
            throw McpException.EndpointRejected(McpEndpointRejection.MISSING_HOST, "主机名无效")
        }

        val literalAddress: InetAddress?
        val loopbackHost: Boolean
        if (':' in bareHost) {
            if (!bareHost.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }) {
                throw McpException.EndpointRejected(McpEndpointRejection.INVALID_URL, "IPv6 地址无效")
            }
            literalAddress = try {
                InetAddress.getByName(bareHost)
            } catch (_: Exception) {
                throw McpException.EndpointRejected(McpEndpointRejection.INVALID_URL, "IPv6 地址无效")
            }
            loopbackHost = literalAddress.isLoopbackAddress
            if (isBlockedAddress(literalAddress, allowLoopback = true)) {
                throw McpException.EndpointRejected(McpEndpointRejection.SSRF_RISK_ADDRESS, "拒绝访问内网、链路本地或保留 IPv6 地址")
            }
        } else {
            val canonicalIpv4 = parseCanonicalIpv4(bareHost)
            if (canonicalIpv4 != null) {
                literalAddress = canonicalIpv4
                loopbackHost = canonicalIpv4.isLoopbackAddress
                if (isBlockedAddress(canonicalIpv4, allowLoopback = true)) {
                    throw McpException.EndpointRejected(McpEndpointRejection.SSRF_RISK_ADDRESS, "拒绝访问内网、链路本地或保留 IPv4 地址")
                }
            } else if (IPV4_LIKE.matches(bareHost)) {
                throw McpException.EndpointRejected(McpEndpointRejection.SSRF_RISK_HOST, "拒绝模糊数字形式的 IP 主机名")
            } else {
                literalAddress = null
                val localName = bareHost == "localhost" || bareHost.endsWith(".localhost")
                loopbackHost = localName
                if (!localName) {
                    if (bareHost in BLOCKED_HOSTS) {
                        throw McpException.EndpointRejected(McpEndpointRejection.SSRF_RISK_HOST, "拒绝云元数据主机名")
                    }
                    if (bareHost.endsWith(".local") || bareHost.endsWith(".internal") ||
                        bareHost.endsWith(".lan") || bareHost.endsWith(".home.arpa")
                    ) {
                        throw McpException.EndpointRejected(McpEndpointRejection.SSRF_RISK_HOST, "拒绝内网专用主机名后缀")
                    }
                    val labels = bareHost.split('.')
                    if (labels.size < 2 || labels.any { !SAFE_LABEL.matches(it) }) {
                        throw McpException.EndpointRejected(McpEndpointRejection.SSRF_RISK_HOST, "主机名不符合公网域名格式")
                    }
                }
            }
        }

        if (scheme == "http" && !loopbackHost) {
            throw McpException.EndpointRejected(McpEndpointRejection.INSECURE_REMOTE_HTTP, "禁止未加密的远端 HTTP 端点")
        }
        val url = raw.toHttpUrlOrNull()
            ?: throw McpException.EndpointRejected(McpEndpointRejection.INVALID_URL, "无法规范化端点 URL")
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) {
            throw McpException.EndpointRejected(McpEndpointRejection.USERINFO_NOT_ALLOWED, "禁止在端点 URL 中携带用户凭据")
        }
        if (scheme == "https" && !url.isHttps) {
            throw McpException.EndpointRejected(McpEndpointRejection.INVALID_URL, "URL scheme 不一致")
        }
        if (scheme == "http" && url.isHttps) {
            throw McpException.EndpointRejected(McpEndpointRejection.INVALID_URL, "URL scheme 不一致")
        }
        return ValidatedEndpoint(
            url = url,
            isLoopbackDebug = loopbackHost,
            host = bareHost
        )
    }

    fun isLoopbackHostname(hostname: String): Boolean {
        val stripped = hostname.lowercase().removePrefix("[").removeSuffix("]").removeSuffix(".")
        if (stripped == "localhost" || stripped.endsWith(".localhost")) return true
        if (':' in stripped) {
            return try {
                InetAddress.getByName(stripped).isLoopbackAddress
            } catch (_: Exception) {
                false
            }
        }
        return parseCanonicalIpv4(stripped)?.isLoopbackAddress == true
    }

    /**
     * True when an address must not be contacted. Loopback is only permitted when explicitly
     * flagged as a localhost debug endpoint.
     */
    fun isBlockedAddress(address: InetAddress, allowLoopback: Boolean): Boolean {
        if (address.isLoopbackAddress) return !allowLoopback
        if (address.isAnyLocalAddress || address.isLinkLocalAddress || address.isMulticastAddress) return true
        if (address.isSiteLocalAddress) return true
        val bytes = address.address
        return if (address is Inet4Address && bytes.size == 4) {
            isBlockedIpv4(bytes)
        } else {
            isBlockedIpv6(bytes)
        }
    }

    private fun parseCanonicalIpv4(host: String): InetAddress? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val bytes = ByteArray(4)
        for (index in parts.indices) {
            val part = parts[index]
            if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) return null
            if (part.length > 1 && part.startsWith('0')) return null
            val value = part.toIntOrNull() ?: return null
            if (value !in 0..255) return null
            bytes[index] = value.toByte()
        }
        return InetAddress.getByAddress(bytes)
    }

    private fun isBlockedIpv4(bytes: ByteArray): Boolean {
        val a = bytes[0].toInt() and 0xFF
        val b = bytes[1].toInt() and 0xFF
        val c = bytes[2].toInt() and 0xFF
        return when {
            a == 0 || a == 10 || a == 127 -> true
            a == 100 && b in 64..127 -> true
            a == 169 && b == 254 -> true
            a == 172 && b in 16..31 -> true
            a == 192 && b == 0 -> true
            a == 192 && b == 88 && c == 99 -> true
            a == 192 && b == 168 -> true
            a == 198 && b in 18..19 -> true
            a == 198 && b == 51 && c == 100 -> true
            a == 203 && b == 0 && c == 113 -> true
            a >= 224 -> true
            else -> false
        }
    }

    private fun isBlockedIpv6(bytes: ByteArray): Boolean {
        if (bytes.size != 16) return true
        val bytesInt = IntArray(16) { bytes[it].toInt() and 0xFF }
        val firstTenZero = (0..9).all { bytesInt[it] == 0 }
        if (firstTenZero && bytesInt[10] == 0xFF && bytesInt[11] == 0xFF) {
            return isBlockedIpv4(bytes.copyOfRange(12, 16))
        }
        // Deprecated IPv4-compatible ::/96, including :: and ::1 after loopback handling.
        if ((0..11).all { bytesInt[it] == 0 }) return true
        val b0 = bytesInt[0]
        val b1 = bytesInt[1]
        val b2 = bytesInt[2]
        val b3 = bytesInt[3]
        if (b0 == 0x00 && b1 == 0x64 && b2 == 0xFF && b3 == 0x9B) {
            return isBlockedIpv4(bytes.copyOfRange(12, 16))
        }
        if ((b0 and 0xFE) == 0xFC) return true
        if (b0 == 0x20 && b1 == 0x02) return true
        if (b0 == 0x20 && b1 == 0x01 && b2 == 0x0D && b3 == 0xB8) return true
        if (b0 == 0x20 && b1 == 0x01 && b2 == 0x00 && b3 == 0x00) return true
        // 100::/64 discard-only prefix.
        if (b0 == 0x01 && b1 == 0x00 && (2..7).all { bytesInt[it] == 0 }) return true
        // 2001:2::/48 benchmarking prefix.
        if (b0 == 0x20 && b1 == 0x01 && b2 == 0x00 && b3 == 0x02 &&
            bytesInt[4] == 0x00 && bytesInt[5] == 0x00
        ) {
            return true
        }
        // 2001:20::/28 ORCHIDv2 prefix.
        if (b0 == 0x20 && b1 == 0x01 && b2 == 0x00 && (b3 and 0xF0) == 0x20) return true
        return false
    }
}

object McpRedaction {
    const val MASK = "***"
    private val SENSITIVE_HEADER_PARTS = listOf(
        "auth", "token", "secret", "key", "cookie", "password", "passwd",
        "credential", "session", "signature"
    )
    private val SENSITIVE_QUERY_PARTS = listOf(
        "token", "key", "secret", "auth", "password", "passwd", "sig",
        "signature", "credential", "session"
    )

    fun isSensitiveHeader(name: String): Boolean {
        val lower = name.lowercase()
        if (lower == "cookie" || lower == "set-cookie") return true
        return SENSITIVE_HEADER_PARTS.any { lower.contains(it) }
    }

    fun headers(headers: Map<String, String>): Map<String, String> =
        headers.mapValues { (name, value) -> if (isSensitiveHeader(name)) MASK else value }

    fun header(name: String, value: String): String =
        if (isSensitiveHeader(name)) "$name: $MASK" else "$name: $value"

    fun endpoint(raw: String): String {
        return try {
            val uri = URI(raw)
            val scheme = uri.scheme?.lowercase() ?: return MASK
            val host = uri.host ?: return "$scheme://$MASK"
            val port = if (uri.port >= 0) ":${uri.port}" else ""
            val path = uri.rawPath ?: ""
            val query = uri.rawQuery?.let(::redactQuery)
            val suffix = if (query != null) "?$query" else ""
            "$scheme://$host$port$path$suffix"
        } catch (_: Exception) {
            MASK
        }
    }

    private fun redactQuery(rawQuery: String): String {
        val out = StringBuilder()
        var start = 0
        while (start <= rawQuery.length) {
            var end = start
            while (end < rawQuery.length && rawQuery[end] != '&' && rawQuery[end] != ';') end++
            val pair = rawQuery.substring(start, end)
            val separator = if (end < rawQuery.length) rawQuery[end] else null
            val equals = pair.indexOf('=')
            val key = if (equals >= 0) pair.substring(0, equals) else pair
            val decodedKey = percentDecode(key).lowercase()
            val sensitive = SENSITIVE_QUERY_PARTS.any { decodedKey.contains(it) }
            if (sensitive && equals >= 0) {
                out.append(key).append('=').append(MASK)
            } else {
                out.append(pair)
            }
            if (separator == null) break
            out.append(separator)
            start = end + 1
        }
        return out.toString()
    }

    private fun percentDecode(value: String): String {
        if ('%' !in value) return value
        val out = java.io.ByteArrayOutputStream()
        val bytes = value.toByteArray(Charsets.UTF_8)
        var index = 0
        while (index < bytes.size) {
            val byte = bytes[index].toInt() and 0xFF
            if (byte == '%'.code && index + 2 < bytes.size) {
                val high = hexValue(bytes[index + 1].toInt())
                val low = hexValue(bytes[index + 2].toInt())
                if (high >= 0 && low >= 0) {
                    out.write((high shl 4) or low)
                    index += 3
                    continue
                }
            }
            out.write(byte)
            index++
        }
        return out.toByteArray().toString(Charsets.UTF_8)
    }

    private fun hexValue(byte: Int): Int = when {
        byte in '0'.code..'9'.code -> byte - '0'.code
        byte in 'a'.code..'f'.code -> byte - 'a'.code + 10
        byte in 'A'.code..'F'.code -> byte - 'A'.code + 10
        else -> -1
    }

    fun endpoint(url: HttpUrl): String = endpoint(url.toString())
}

internal object McpServerConfigValidator {
    private val ID_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
    private val HEADER_NAME_REGEX = Regex("^[!#$%&'*+\\-.^_`|~0-9A-Za-z]+$")
    private val RESERVED_HEADERS = setOf(
        "host", "content-length", "transfer-encoding", "connection", "upgrade",
        "proxy-connection", "content-type", "accept", "mcp-session-id", "mcp-protocol-version"
    )

    fun validate(config: McpServerConfig): ValidatedEndpoint {
        if (!ID_REGEX.matches(config.id)) {
            throw McpException.InvalidConfig("MCP 服务器 id 非法：${config.id}")
        }
        if (config.displayName.isBlank() || config.displayName.length > 128) {
            throw McpException.InvalidConfig("MCP 服务器显示名称无效")
        }
        if (config.headers.size > 64) {
            throw McpException.InvalidConfig("MCP 服务器请求头过多")
        }
        config.headers.forEach { (name, value) ->
            if (!HEADER_NAME_REGEX.matches(name)) {
                throw McpException.InvalidConfig("MCP 请求头名称非法：$name")
            }
            if (name.lowercase() in RESERVED_HEADERS) {
                throw McpException.InvalidConfig("MCP 请求头由客户端托管，禁止覆盖：$name")
            }
            if (value.length > 8192 || value.any { it.code < 0x20 || it.code in 0x7f..0x9f }) {
                throw McpException.InvalidConfig("MCP 请求头值非法：$name")
            }
        }
        if (config.riskOverrides.keys.any { it.isBlank() }) {
            throw McpException.InvalidConfig("MCP 风险覆盖的工具名不能为空")
        }
        config.allowedTools?.let { allowed ->
            if (allowed.any { it.isBlank() }) throw McpException.InvalidConfig("MCP 允许工具名不能为空")
        }
        if (config.deniedTools.any { it.isBlank() }) {
            throw McpException.InvalidConfig("MCP 拒绝工具名不能为空")
        }
        if (config.timeoutMs != null && config.timeoutMs <= 0L) {
            throw McpException.InvalidConfig("MCP 超时必须为正数")
        }
        return McpEndpointPolicy.validate(config.endpoint)
    }
}

object McpRiskClassifier {
    private val DESTRUCTIVE = setOf(
        "delete", "remove", "drop", "destroy", "wipe", "purge", "truncate",
        "revoke", "transfer", "pay", "purchase", "checkout", "execute", "exec",
        "shell", "admin", "format", "kill", "terminate", "reset"
    )
    private val WRITE = setOf(
        "create", "add", "update", "set", "put", "post", "send", "write",
        "append", "edit", "modify", "move", "rename", "share", "invite",
        "comment", "reply", "upload", "insert", "patch", "assign", "close",
        "open", "merge", "publish", "schedule", "cancel", "approve", "apply",
        "trigger", "run", "start", "stop", "enable", "disable", "grant",
        "save", "import", "sync", "notify", "message", "archive", "unarchive",
        "pin", "unpin", "react"
    )
    private val READ = setOf(
        "get", "list", "read", "search", "find", "fetch", "query", "describe",
        "status", "health", "lookup", "retrieve", "view", "show", "count",
        "inspect", "check", "ping", "browse", "scan", "export", "download", "watch"
    )

    fun classify(
        name: String,
        annotations: McpToolAnnotations,
        overrides: Map<String, McpRiskLevel> = emptyMap()
    ): McpRiskLevel {
        overrides[name]?.let { return it }
        val tokens = tokenize(name)
        if (annotations.destructiveHint == true || tokens.any { it in DESTRUCTIVE }) {
            return McpRiskLevel.HIGH_RISK
        }
        if (tokens.any { it in WRITE }) return McpRiskLevel.WRITE
        if (annotations.readOnlyHint == false) return McpRiskLevel.WRITE
        if (annotations.readOnlyHint == true) return McpRiskLevel.READ_ONLY
        if (tokens.any { it in READ }) return McpRiskLevel.READ_ONLY
        return McpRiskLevel.WRITE
    }

    internal fun tokenize(name: String): List<String> {
        if (name.isBlank()) return emptyList()
        val spaced = buildString {
            name.forEachIndexed { index, char ->
                if (char.isUpperCase() && index > 0 &&
                    (name[index - 1].isLowerCase() ||
                        (index + 1 < name.length && name[index + 1].isLowerCase()))
                ) {
                    append(' ')
                }
                if (!char.isLetterOrDigit()) append(' ') else append(char.lowercaseChar())
            }
        }
        return spaced.split(Regex("\\s+")).filter { it.isNotEmpty() }
    }
}
