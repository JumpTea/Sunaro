// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors.providers

import io.sunaro.app.core.store.CoreHttp
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.awaitResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import okio.Buffer
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

private const val MAX_WRITE_TEXT_CHARS = 8_000
private const val READ_CHUNK_BYTES = 8_192L

private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

/** Shared hardened OkHttp client: no redirects, no silent retries, bounded timeouts. */
fun defaultConnectorHttpClient(): OkHttpClient =
    CoreHttp.shared.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

/**
 * Common security envelope for all workspace connectors:
 * - fixed official HTTPS origin, validated before every request (no token leak to other hosts)
 * - redirects disabled and 3xx rejected explicitly
 * - streamed response reads capped at [MAX_CONNECTOR_RESPONSE_BYTES]
 * - approval validation happens before any network I/O
 * - all error text is scrubbed of bearer tokens
 */
abstract class BaseWorkspaceClient internal constructor(
    override val provider: ConnectorProvider,
    httpClient: OkHttpClient,
    private val baseUrl: String,
    protected val nowMillis: () -> Long,
) : WorkspaceConnectorClient {
    private val http: OkHttpClient = httpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    protected suspend fun <T> guarded(token: String, block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: ConnectorException) {
        Result.failure(e)
    } catch (e: Throwable) {
        val safe = redactSecrets(e.message ?: e.javaClass.simpleName, token)
        Result.failure(ConnectorException("${provider.displayName} 连接器请求失败：$safe"))
    }

    protected fun requireToken(token: String) {
        if (token.isBlank()) throw ConnectorSecurityException("未提供访问令牌")
        if (token.length > 4_096) throw ConnectorSecurityException("访问令牌格式无效")
        for (ch in token) {
            if (ch.code < 0x21 || ch.code > 0x7e) throw ConnectorSecurityException("访问令牌格式无效")
        }
    }

    protected fun validateLimit(limit: Int) {
        if (limit !in 1..100) throw ConnectorValidationException("limit 必须在 1..100 之间")
    }

    protected fun requireSafeIdentifier(value: String, label: String): String {
        if (
            value.length > 200 ||
            value.contains("..") ||
            !SAFE_IDENTIFIER.matches(value)
        ) {
            throw ConnectorValidationException("${label}格式无效")
        }
        return value
    }

    protected fun requireWriteText(
        value: String,
        label: String,
        maxLength: Int = MAX_WRITE_TEXT_CHARS,
    ): String {
        if (value.isBlank()) throw ConnectorValidationException("${label}不能为空")
        if (value.length > maxLength) throw ConnectorValidationException("${label}过长")
        return value
    }

    protected fun validateWriteApproval(
        token: String,
        action: WorkspaceWriteAction,
        approval: WriteApproval,
    ) {
        requireToken(token)
        if (action.provider != provider) {
            throw ConnectorApprovalException("写操作与当前连接器不匹配，已拒绝发送")
        }
        if (approval.provider != provider) {
            throw ConnectorApprovalException("审批令牌与当前连接器不匹配，已拒绝发送")
        }
        if (approval.kind != action.kind) {
            throw ConnectorApprovalException("审批令牌与操作类型不匹配，已拒绝发送")
        }
        if (approval.approvalId.isBlank() || approval.approvedBy.isBlank()) {
            throw ConnectorApprovalException("审批令牌缺少有效签发信息，已拒绝发送")
        }
        if (approval.expiresAtEpochMillis <= approval.issuedAtEpochMillis) {
            throw ConnectorApprovalException("审批令牌有效期无效，已拒绝发送")
        }
        if (nowMillis() >= approval.expiresAtEpochMillis) {
            throw ConnectorApprovalException("审批令牌已过期，已拒绝发送")
        }
        val expectedTarget = WriteApproval.targetHash(action)
        if (!MessageDigests.equal(expectedTarget, approval.targetHash)) {
            throw ConnectorApprovalException("审批令牌与目标不匹配，已拒绝发送")
        }
        val expectedContent = WriteApproval.contentHash(action)
        if (!MessageDigests.equal(expectedContent, approval.contentHash)) {
            throw ConnectorApprovalException("审批令牌与内容不匹配，已拒绝发送")
        }
    }

    /** Builds a URL strictly under the provider's pinned HTTPS origin. */
    protected fun officialUrl(
        vararg segments: String,
        query: Map<String, String> = emptyMap(),
    ): HttpUrl {
        val origin = officialOrigin()
        val builder = origin.newBuilder()
        for (segment in segments) {
            if (
                segment.isEmpty() ||
                segment == "." ||
                segment == ".." ||
                segment.contains('/') ||
                segment.contains('\\')
            ) {
                throw ConnectorSecurityException("连接器接口路径无效")
            }
            builder.addPathSegment(segment)
        }
        for ((name, value) in query) {
            builder.addQueryParameter(name, value)
        }
        val built = builder.build()
        requireOfficial(built)
        return built
    }

    private fun officialOrigin(): HttpUrl {
        val parsed = baseUrl.toHttpUrlOrNull()
            ?: throw ConnectorSecurityException("连接器接口地址无效")
        val clean = parsed.isHttps &&
            parsed.host == provider.officialHost &&
            parsed.port == 443 &&
            parsed.encodedUsername.isEmpty() &&
            parsed.encodedPassword.isEmpty() &&
            parsed.encodedPath == "/" &&
            parsed.query == null &&
            parsed.fragment == null
        if (!clean) {
            throw ConnectorSecurityException("拒绝访问非官方域名，仅允许 https://${provider.officialHost}")
        }
        return parsed
    }

    private fun requireOfficial(url: HttpUrl) {
        val ok = url.isHttps &&
            url.host == provider.officialHost &&
            url.port == 443 &&
            url.encodedUsername.isEmpty() &&
            url.encodedPassword.isEmpty()
        if (!ok) {
            throw ConnectorSecurityException("拒绝向非官方域名发送连接器请求")
        }
    }

    protected fun getJson(
        url: HttpUrl,
        token: String,
        headers: Map<String, String> = emptyMap(),
    ): Request {
        requireOfficial(url)
        val builder = Request.Builder().url(url)
        // Caller headers are applied first so they can never override auth/accept headers.
        for ((name, value) in headers) builder.header(name, value)
        builder
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .get()
        return builder.build()
    }

    protected fun jsonPost(
        url: HttpUrl,
        token: String,
        payload: JsonObject,
        headers: Map<String, String> = emptyMap(),
    ): Request {
        requireOfficial(url)
        val builder = Request.Builder().url(url)
        // Caller headers are applied first so they can never override auth/content-type headers.
        for ((name, value) in headers) builder.header(name, value)
        builder
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .header("Content-Type", "application/json; charset=utf-8")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
        return builder.build()
    }

    protected suspend fun execute(request: Request, token: String): String = withContext(Dispatchers.IO) {
        requireOfficial(request.url)
        val response = try {
            http.newCall(request).awaitResponse()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw ConnectorException(
                "${provider.displayName} 网络请求失败：${redactSecrets(e.message ?: "IO 错误", token)}",
            )
        }
        response.use { resp ->
            if (resp.code in 300..399) {
                throw ConnectorSecurityException(
                    "${provider.displayName} 返回重定向（HTTP ${resp.code}），已拒绝跟随",
                )
            }
            if (!resp.isSuccessful) {
                val rawError = try {
                    readBodyLimited(resp.body)
                } catch (_: ConnectorResponseLimitException) {
                    ""
                }
                val detail = extractErrorDetail(rawError, token)
                val message = if (detail.isNullOrBlank()) {
                    "${provider.displayName} HTTP ${resp.code}"
                } else {
                    "${provider.displayName} HTTP ${resp.code}: $detail"
                }
                throw ConnectorHttpException(resp.code, message)
            }
            readBodyLimited(resp.body)
        }
    }

    private fun readBodyLimited(body: ResponseBody?): String {
        if (body == null) return ""
        if (body.contentLength() > MAX_CONNECTOR_RESPONSE_BYTES) {
            throw ConnectorResponseLimitException(responseTooLargeMessage())
        }
        val source = body.source()
        val buffer = Buffer()
        var total = 0L
        while (true) {
            val read = source.read(buffer, READ_CHUNK_BYTES)
            if (read == -1L) break
            total += read
            if (total > MAX_CONNECTOR_RESPONSE_BYTES) {
                throw ConnectorResponseLimitException(responseTooLargeMessage())
            }
        }
        return buffer.readString(Charsets.UTF_8)
    }

    private fun responseTooLargeMessage(): String =
        "${provider.displayName} 响应体超过大小上限（$MAX_CONNECTOR_RESPONSE_BYTES 字节）"

    private fun extractErrorDetail(rawBody: String, token: String): String? {
        if (rawBody.isBlank()) return null
        val root = runCatching { CoreJson.parseToJsonElement(rawBody) as? JsonObject }.getOrNull()
            ?: return null
        val parts = mutableListOf<String>()
        // Intentionally allow-list field names: never echo headers, "provided" tokens, etc.
        for (key in listOf("error", "code", "msg", "message")) {
            val value = root[key].stringOrNull()?.takeIf { it.isNotBlank() } ?: continue
            val clean = redactSecrets(value, token).take(100)
            if (clean.isNotBlank()) parts.add("$key=$clean")
        }
        return parts.joinToString(", ").takeIf { it.isNotBlank() }
    }

    protected fun parseObject(body: String, token: String): JsonObject {
        if (body.isBlank()) {
            throw ConnectorProtocolException("${provider.displayName} 返回空响应")
        }
        val element = try {
            CoreJson.parseToJsonElement(body)
        } catch (_: Exception) {
            throw ConnectorProtocolException("${provider.displayName} 返回了无法解析的响应")
        } catch (_: StackOverflowError) {
            throw ConnectorProtocolException("${provider.displayName} 返回了无法解析的响应")
        }
        return element as? JsonObject
            ?: throw ConnectorProtocolException("${provider.displayName} 响应格式无效")
    }

    private object MessageDigests {
        fun equal(a: String, b: String): Boolean = java.security.MessageDigest.isEqual(
            a.toByteArray(Charsets.UTF_8),
            b.toByteArray(Charsets.UTF_8),
        )
    }

    private companion object {
        val SAFE_IDENTIFIER = Regex("^[A-Za-z0-9][A-Za-z0-9._@-]{0,199}$")
    }
}

private const val REDACTED_PLACEHOLDER = "[redacted]"
private const val SAFE_REDACTED_PLACEHOLDER = "[***]"

private val BEARER_SECRET = Regex("""(?i)\b(Bearer)\s+("[^"]*"|'[^']*'|[^\s]+)""")
private val TOKEN_FIELD_SECRET = Regex(
    """(?i)\b(access_token|refresh_token|authorization|token|secret)\b(["']?\s*[:=]\s*)("[^"]*"|'[^']*'|[^\s]+)""",
)
private val CONTROL_WHITESPACE = Regex("[\\r\\n\\t]+")

internal fun truncateUtf16(value: String, maxLength: Int): String {
    if (maxLength <= 0) return ""
    if (value.length <= maxLength) return value
    var end = maxLength
    if (end > 0 && value[end - 1].isHighSurrogate() && value[end].isLowSurrogate()) {
        end -= 1
    }
    return value.substring(0, end)
}

/** Removes any bearer/access token material from untrusted error text before surfacing it. */
internal fun redactSecrets(raw: String, token: String?): String {
    val placeholder = if (
        token != null &&
        token.isNotEmpty() &&
        REDACTED_PLACEHOLDER.contains(token, ignoreCase = true)
    ) {
        SAFE_REDACTED_PLACEHOLDER
    } else {
        REDACTED_PLACEHOLDER
    }
    var text = raw
    if (!token.isNullOrEmpty()) {
        text = text.replace(token, placeholder)
        val encoded = runCatching { URLEncoder.encode(token, "UTF-8") }.getOrNull()
        if (!encoded.isNullOrEmpty() && encoded != token) {
            text = text.replace(encoded, placeholder)
        }
    }
    // Redact bearer values before key/value fields so "Authorization: Bearer X" cannot
    // leave the token material exposed after only the "Bearer" prefix is replaced.
    text = BEARER_SECRET.replace(text) { match ->
        "${match.groupValues[1]} $placeholder"
    }
    text = TOKEN_FIELD_SECRET.replace(text) { match ->
        "${match.groupValues[1]}${match.groupValues[2]}$placeholder"
    }
    return truncateUtf16(text.replace(CONTROL_WHITESPACE, " ").trim(), 160)
}

internal fun JsonElement?.stringOrNull(): String? = (this as? JsonPrimitive)?.contentOrNull

internal fun JsonObject.str(key: String): String? = this[key].stringOrNull()

internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

internal fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray
