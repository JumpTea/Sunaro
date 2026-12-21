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
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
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

private const val FEISHU_OFFICIAL_ORIGIN = "https://open.feishu.cn"
private const val SLACK_OFFICIAL_ORIGIN = "https://slack.com"
private const val NOTION_OFFICIAL_ORIGIN = "https://api.notion.com"

private const val MAX_WRITE_TEXT_CHARS = 8_000
private const val MAX_NOTION_TITLE_CHARS = 2_000
private const val MAX_NOTION_BODY_CHARS = 20_000
private const val MAX_NOTION_BLOCKS = 90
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

private fun truncateUtf16(value: String, maxLength: Int): String {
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

// ---------------------------------------------------------------------------
// Feishu / Lark Open Platform
// ---------------------------------------------------------------------------

/**
 * Feishu client backed by `https://open.feishu.cn/open-apis/...`.
 *
 * Read: lists messages of [defaultChatId] (or chats when no chat is configured).
 * Write: sends a text message to a chat/user approved via [WriteApproval].
 */
class FeishuWorkspaceClient(
    httpClient: OkHttpClient = defaultConnectorHttpClient(),
    private val defaultChatId: String? = null,
    baseUrl: String = FEISHU_OFFICIAL_ORIGIN,
    nowMillis: () -> Long = { System.currentTimeMillis() },
) : BaseWorkspaceClient(ConnectorProvider.FEISHU, httpClient, baseUrl, nowMillis) {

    override suspend fun listRecentItems(token: String, limit: Int): Result<List<WorkspaceItem>> =
        guarded(token) {
            requireToken(token)
            validateLimit(limit)
            val configuredChat = defaultChatId?.takeIf { it.isNotBlank() }
            if (configuredChat != null) {
                val chatId = requireSafeIdentifier(configuredChat, "会话 ID")
                val url = officialUrl(
                    "open-apis", "im", "v1", "messages",
                    query = linkedMapOf(
                        "container_id_type" to "chat",
                        "container_id" to chatId,
                        "sort_type" to "ByCreateTimeDesc",
                        "page_size" to minOf(limit, 50).toString(),
                    ),
                )
                val body = execute(getJson(url, token), token)
                val root = parseObject(body, token)
                ensureFeishuOk(root, token)
                root.obj("data")?.arr("items").orEmpty()
                    .mapNotNull { parseFeishuMessage(it, chatId) }
                    .take(limit)
            } else {
                val url = officialUrl(
                    "open-apis", "im", "v1", "chats",
                    query = linkedMapOf("page_size" to minOf(limit, 100).toString()),
                )
                val body = execute(getJson(url, token), token)
                val root = parseObject(body, token)
                ensureFeishuOk(root, token)
                root.obj("data")?.arr("items").orEmpty()
                    .mapNotNull { parseFeishuChat(it) }
                    .take(limit)
            }
        }

    override suspend fun submitApprovedWrite(
        token: String,
        action: WorkspaceWriteAction,
        approval: WriteApproval,
    ): Result<WorkspaceWriteReceipt> = guarded(token) {
        validateWriteApproval(token, action, approval)
        val message = action as? WorkspaceWriteAction.FeishuMessage
            ?: throw ConnectorApprovalException("飞书连接器仅支持发送消息操作")
        val receiveId = requireSafeIdentifier(message.receiveId, "接收方 ID")
        val receiveIdType = message.receiveIdType.trim().lowercase()
        if (receiveIdType !in FEISHU_RECEIVE_ID_TYPES) {
            throw ConnectorValidationException("不支持的接收方类型")
        }
        val text = requireWriteText(message.text, "消息内容")

        val content = buildJsonObject {
            put("text", JsonPrimitive(text))
        }.toString()
        val payload = buildJsonObject {
            put("receive_id", JsonPrimitive(receiveId))
            put("msg_type", JsonPrimitive("text"))
            put("content", JsonPrimitive(content))
        }
        val url = officialUrl(
            "open-apis", "im", "v1", "messages",
            query = linkedMapOf("receive_id_type" to receiveIdType),
        )
        val root = parseObject(execute(jsonPost(url, token, payload), token), token)
        ensureFeishuOk(root, token)
        val messageId = root.obj("data")?.str("message_id").orEmpty()
        if (messageId.isBlank()) {
            throw ConnectorProtocolException("飞书响应缺少 message_id")
        }
        WorkspaceWriteReceipt(
            provider = ConnectorProvider.FEISHU,
            kind = message.kind,
            target = receiveId,
            resourceId = messageId,
            approvalId = approval.approvalId,
            deliveredAtMillis = nowMillis(),
        )
    }

    private fun ensureFeishuOk(root: JsonObject, token: String) {
        val rawCode = root["code"].stringOrNull()
        val numericCode = rawCode?.trim()?.toIntOrNull()
        if (numericCode == 0) return
        val codeLabel = when {
            numericCode != null -> numericCode.toString()
            rawCode != null -> redactSecrets(rawCode, token).take(40)
            else -> "malformed"
        }
        val msg = root.str("msg")?.takeIf { it.isNotBlank() }?.let { redactSecrets(it, token) }
        val detail = if (msg.isNullOrBlank()) "code=$codeLabel" else "code=$codeLabel, msg=$msg"
        throw ConnectorProtocolException("飞书接口错误：$detail")
    }

    private fun parseFeishuMessage(element: JsonElement, chatId: String): WorkspaceItem? {
        val obj = element as? JsonObject ?: return null
        val id = obj.str("message_id")?.takeIf { it.isNotBlank() } ?: return null
        val msgType = obj.str("msg_type") ?: "text"
        val rawContent = obj.obj("body")?.str("content").orEmpty()
        val extracted = extractFeishuText(rawContent, msgType)
        val normalized = extracted.replace(Regex("\\s+"), " ").trim()
        val firstLine = extracted.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        val title = truncateUtf16(firstLine, 80).ifBlank { truncateUtf16("[$msgType]", 80) }
        return WorkspaceItem(
            id = id,
            provider = ConnectorProvider.FEISHU,
            kind = WorkspaceItemKind.MESSAGE,
            title = title,
            summary = normalized.take(280),
            author = obj.obj("sender")?.str("id"),
            containerId = obj.str("chat_id") ?: chatId,
            updatedAt = obj.str("create_time"),
            url = null,
        )
    }

    private fun parseFeishuChat(element: JsonElement): WorkspaceItem? {
        val obj = element as? JsonObject ?: return null
        val id = obj.str("chat_id")?.takeIf { it.isNotBlank() } ?: return null
        val name = obj.str("name").orEmpty().trim()
        val description = obj.str("description").orEmpty().replace(Regex("\\s+"), " ").trim()
        return WorkspaceItem(
            id = id,
            provider = ConnectorProvider.FEISHU,
            kind = WorkspaceItemKind.CONVERSATION,
            title = name.ifBlank { id },
            summary = description.take(280),
            author = obj.str("owner_id"),
            containerId = null,
            updatedAt = null,
            url = null,
        )
    }

    private fun extractFeishuText(rawContent: String, msgType: String): String {
        if (rawContent.isBlank()) return ""
        val parsed = runCatching { CoreJson.parseToJsonElement(rawContent) }.getOrNull()
        if (parsed is JsonObject) {
            parsed.str("text")?.let { return it }
            if (msgType == "post") {
                val postText = extractFeishuPostText(parsed)
                if (postText.isNotBlank()) return postText
            }
        }
        return rawContent.take(500)
    }

    private fun extractFeishuPostText(root: JsonObject): String {
        val locale = root.obj("zh_cn")
            ?: root.obj("en_us")
            ?: root.obj("ja_jp")
            ?: root.values.firstOrNull { it is JsonObject } as? JsonObject
            ?: return ""
        val title = locale.str("title").orEmpty()
        val texts = mutableListOf<String>()
        fun walk(element: JsonElement?, depth: Int) {
            if (element == null || depth > 64) return
            when (element) {
                is JsonObject -> {
                    element.str("text")?.takeIf { it.isNotBlank() }?.let { texts.add(it) }
                    for ((key, value) in element) {
                        if (key != "text") walk(value, depth + 1)
                    }
                }
                is JsonArray -> element.forEach { walk(it, depth + 1) }
                else -> Unit
            }
        }
        walk(locale["content"], 0)
        val body = texts.filter { it.isNotBlank() }.joinToString(" ")
        return listOf(title, body).filter { it.isNotBlank() }.joinToString("\n")
    }

    private companion object {
        val FEISHU_RECEIVE_ID_TYPES = setOf("chat_id", "open_id", "union_id", "user_id", "email")
    }
}

// ---------------------------------------------------------------------------
// Slack Web API
// ---------------------------------------------------------------------------

/**
 * Slack client backed by `https://slack.com/api/...` with Bearer user/bot tokens.
 *
 * Read: conversations.history for [defaultChannelId] (or conversations.list otherwise).
 * Write: chat.postMessage with an explicit approval token.
 */
class SlackWorkspaceClient(
    httpClient: OkHttpClient = defaultConnectorHttpClient(),
    private val defaultChannelId: String? = null,
    baseUrl: String = SLACK_OFFICIAL_ORIGIN,
    nowMillis: () -> Long = { System.currentTimeMillis() },
) : BaseWorkspaceClient(ConnectorProvider.SLACK, httpClient, baseUrl, nowMillis) {

    override suspend fun listRecentItems(token: String, limit: Int): Result<List<WorkspaceItem>> =
        guarded(token) {
            requireToken(token)
            validateLimit(limit)
            val configuredChannel = defaultChannelId?.takeIf { it.isNotBlank() }
            if (configuredChannel != null) {
                val channelId = requireSafeIdentifier(configuredChannel, "频道 ID")
                val url = officialUrl(
                    "api", "conversations.history",
                    query = linkedMapOf(
                        "channel" to channelId,
                        "limit" to minOf(limit, 200).toString(),
                    ),
                )
                val body = execute(getJson(url, token), token)
                val root = parseObject(body, token)
                ensureSlackOk(root, token)
                root.arr("messages").orEmpty()
                    .mapIndexedNotNull { index, element -> parseSlackMessage(element, index, channelId) }
                    .take(limit)
            } else {
                val url = officialUrl(
                    "api", "conversations.list",
                    query = linkedMapOf(
                        "limit" to minOf(limit, 100).toString(),
                        "exclude_archived" to "true",
                    ),
                )
                val body = execute(getJson(url, token), token)
                val root = parseObject(body, token)
                ensureSlackOk(root, token)
                root.arr("channels").orEmpty()
                    .mapNotNull { parseSlackChannel(it) }
                    .take(limit)
            }
        }

    override suspend fun submitApprovedWrite(
        token: String,
        action: WorkspaceWriteAction,
        approval: WriteApproval,
    ): Result<WorkspaceWriteReceipt> = guarded(token) {
        validateWriteApproval(token, action, approval)
        val message = action as? WorkspaceWriteAction.SlackMessage
            ?: throw ConnectorApprovalException("Slack 连接器仅支持发送消息操作")
        val channelId = requireSafeIdentifier(message.channel, "频道 ID")
        val text = requireWriteText(message.text, "消息内容")
        val threadTs = message.threadTs?.let { value ->
            if (!SLACK_THREAD_TS.matches(value)) throw ConnectorValidationException("线程时间戳格式无效")
            value
        }

        val payload = buildJsonObject {
            put("channel", JsonPrimitive(channelId))
            put("text", JsonPrimitive(text))
            if (threadTs != null) put("thread_ts", JsonPrimitive(threadTs))
        }
        val url = officialUrl("api", "chat.postMessage")
        val root = parseObject(execute(jsonPost(url, token, payload), token), token)
        ensureSlackOk(root, token)
        val ts = root.str("ts")?.takeIf { it.isNotBlank() }
            ?: root.obj("message")?.str("ts")?.takeIf { it.isNotBlank() }
            ?: throw ConnectorProtocolException("Slack 响应缺少消息时间戳")
        WorkspaceWriteReceipt(
            provider = ConnectorProvider.SLACK,
            kind = message.kind,
            target = root.str("channel")?.takeIf { it.isNotBlank() } ?: channelId,
            resourceId = ts,
            approvalId = approval.approvalId,
            deliveredAtMillis = nowMillis(),
        )
    }

    private fun ensureSlackOk(root: JsonObject, token: String) {
        val ok = (root["ok"] as? JsonPrimitive)?.booleanOrNull == true
        if (ok) return
        val error = root.str("error")?.takeIf { it.isNotBlank() }?.let { redactSecrets(it, token) }
            ?: "unknown_error"
        throw ConnectorProtocolException("Slack 接口错误：$error")
    }

    private fun parseSlackMessage(element: JsonElement, index: Int, channelId: String): WorkspaceItem? {
        val obj = element as? JsonObject ?: return null
        val ts = obj.str("ts")?.takeIf { it.isNotBlank() }
        val text = obj.str("text").orEmpty()
        val normalized = text.replace(Regex("\\s+"), " ").trim()
        val firstLine = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        return WorkspaceItem(
            id = ts ?: obj.str("client_msg_id")?.takeIf { it.isNotBlank() } ?: "slack-message-$index",
            provider = ConnectorProvider.SLACK,
            kind = WorkspaceItemKind.MESSAGE,
            title = firstLine.take(80).ifBlank { "(无文本)" },
            summary = normalized.take(280),
            author = obj.str("user") ?: obj.str("bot_id") ?: obj.str("username"),
            containerId = channelId,
            updatedAt = ts,
            url = null,
        )
    }

    private fun parseSlackChannel(element: JsonElement): WorkspaceItem? {
        val obj = element as? JsonObject ?: return null
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val name = obj.str("name").orEmpty().trim()
        val purpose = obj.obj("purpose")?.str("value").orEmpty()
        val topic = obj.obj("topic")?.str("value").orEmpty()
        val summary = (purpose.ifBlank { topic }).replace(Regex("\\s+"), " ").trim()
        return WorkspaceItem(
            id = id,
            provider = ConnectorProvider.SLACK,
            kind = WorkspaceItemKind.CONVERSATION,
            title = if (name.isBlank()) id else "#$name",
            summary = summary.take(280),
            author = obj.str("user"),
            containerId = null,
            updatedAt = null,
            url = null,
        )
    }

    private companion object {
        val SLACK_THREAD_TS = Regex("^\\d{1,20}\\.\\d{1,10}$")
    }
}

// ---------------------------------------------------------------------------
// Notion API
// ---------------------------------------------------------------------------

/**
 * Notion client backed by `https://api.notion.com/v1/...` with a pinned
 * `Notion-Version` header on every request.
 *
 * Read: search recent pages sorted by last_edited_time.
 * Write: create a page under an approved parent page/database.
 */
class NotionWorkspaceClient(
    httpClient: OkHttpClient = defaultConnectorHttpClient(),
    baseUrl: String = NOTION_OFFICIAL_ORIGIN,
    nowMillis: () -> Long = { System.currentTimeMillis() },
) : BaseWorkspaceClient(ConnectorProvider.NOTION, httpClient, baseUrl, nowMillis) {

    private val notionHeaders = mapOf("Notion-Version" to NOTION_API_VERSION)

    override suspend fun listRecentItems(token: String, limit: Int): Result<List<WorkspaceItem>> =
        guarded(token) {
            requireToken(token)
            validateLimit(limit)
            val payload = buildJsonObject {
                put("filter", buildJsonObject {
                    put("property", JsonPrimitive("object"))
                    put("value", JsonPrimitive("page"))
                })
                put("sort", buildJsonObject {
                    put("direction", JsonPrimitive("descending"))
                    put("timestamp", JsonPrimitive("last_edited_time"))
                })
                put("page_size", JsonPrimitive(limit))
            }
            val url = officialUrl("v1", "search")
            val request = jsonPost(url, token, payload, notionHeaders)
            val root = parseObject(execute(request, token), token)
            ensureNotionOk(root, token)
            root.arr("results").orEmpty()
                .mapNotNull { parseNotionPage(it) }
                .take(limit)
        }

    override suspend fun submitApprovedWrite(
        token: String,
        action: WorkspaceWriteAction,
        approval: WriteApproval,
    ): Result<WorkspaceWriteReceipt> = guarded(token) {
        validateWriteApproval(token, action, approval)
        val page = action as? WorkspaceWriteAction.NotionPage
            ?: throw ConnectorApprovalException("Notion 连接器仅支持创建页面操作")
        val parentId = requireSafeIdentifier(page.parentId, "父级 ID")
        val title = requireWriteText(page.title, "标题", MAX_NOTION_TITLE_CHARS)
        if (page.body.length > MAX_NOTION_BODY_CHARS) {
            throw ConnectorValidationException("正文过长")
        }
        val titleProperty = page.titleProperty.trim()
        if (
            titleProperty.isEmpty() ||
            titleProperty.length > 100 ||
            titleProperty.any { it.isISOControl() }
        ) {
            throw ConnectorValidationException("标题属性名无效")
        }
        val paragraphs = page.body
            .replace("\r\n", "\n")
            .split('\n')
            .map { it.trimEnd() }
            .filter { it.isNotBlank() }
        if (paragraphs.size > MAX_NOTION_BLOCKS) {
            throw ConnectorValidationException("正文段落过多")
        }

        val payload = buildJsonObject {
            put("parent", buildJsonObject {
                val key = when (page.parentType) {
                    NotionParentType.PAGE -> "page_id"
                    NotionParentType.DATABASE -> "database_id"
                }
                put(key, JsonPrimitive(parentId))
            })
            put("properties", buildJsonObject {
                put(titleProperty, buildJsonObject {
                    put("title", notionRichText(title))
                })
            })
            if (paragraphs.isNotEmpty()) {
                put("children", JsonArray(paragraphs.map { paragraph ->
                    buildJsonObject {
                        put("object", JsonPrimitive("block"))
                        put("type", JsonPrimitive("paragraph"))
                        put("paragraph", buildJsonObject {
                            put("rich_text", notionRichText(paragraph))
                        })
                    }
                }))
            }
        }
        val url = officialUrl("v1", "pages")
        val request = jsonPost(url, token, payload, notionHeaders)
        val root = parseObject(execute(request, token), token)
        ensureNotionOk(root, token)
        val pageId = root.str("id")?.takeIf { it.isNotBlank() }
            ?: throw ConnectorProtocolException("Notion 响应缺少页面 ID")
        WorkspaceWriteReceipt(
            provider = ConnectorProvider.NOTION,
            kind = page.kind,
            target = parentId,
            resourceId = pageId,
            approvalId = approval.approvalId,
            deliveredAtMillis = nowMillis(),
            resourceUrl = root.str("url"),
        )
    }

    private fun ensureNotionOk(root: JsonObject, token: String) {
        val objectType = root.str("object")
        val numericStatus = root["status"].stringOrNull()?.trim()?.toDoubleOrNull()
        val isError = objectType == "error" ||
            (numericStatus != null && (numericStatus.isNaN() || numericStatus >= 400.0))
        if (!isError) return
        val code = root.str("code")?.takeIf { it.isNotBlank() }?.let { redactSecrets(it, token) }
        val message = root.str("message")?.takeIf { it.isNotBlank() }?.let { redactSecrets(it, token) }
        val detail = listOfNotNull(
            code?.let { "code=$it" },
            message,
        ).joinToString(", ").ifBlank { "未知错误" }
        throw ConnectorProtocolException("Notion 接口错误：$detail")
    }

    private fun parseNotionPage(element: JsonElement): WorkspaceItem? {
        val obj = element as? JsonObject ?: return null
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return null
        if ((obj["archived"] as? JsonPrimitive)?.booleanOrNull == true) return null
        if ((obj["in_trash"] as? JsonPrimitive)?.booleanOrNull == true) return null
        val title = extractNotionTitle(obj).trim()
        val plainTexts = extractNotionPlainTexts(obj)
        val summary = truncateUtf16(plainTexts.joinToString(" · "), 280)
            .ifBlank { truncateUtf16(title, 280) }
        val parent = obj.obj("parent")
        val containerId = parent?.str("page_id")
            ?: parent?.str("database_id")
            ?: if ((parent?.get("workspace") as? JsonPrimitive)?.booleanOrNull == true) "workspace" else null
        val author = obj.obj("last_edited_by")?.str("id") ?: obj.obj("created_by")?.str("id")
        return WorkspaceItem(
            id = id,
            provider = ConnectorProvider.NOTION,
            kind = WorkspaceItemKind.PAGE,
            title = title.ifBlank { "未命名页面" },
            summary = summary.ifBlank { "未命名页面" },
            author = author,
            containerId = containerId,
            updatedAt = obj.str("last_edited_time") ?: obj.str("created_time"),
            url = obj.str("url"),
        )
    }

    private fun extractNotionTitle(page: JsonObject): String {
        val properties = page.obj("properties")
        if (properties != null) {
            var fallback: String? = null
            for ((key, value) in properties) {
                val property = value as? JsonObject ?: continue
                val titleArray = property.arr("title") ?: continue
                val text = notionRichTextText(titleArray)
                if (property.str("type") == "title") return text
                if (key.equals("title", ignoreCase = true)) fallback = text
            }
            if (fallback != null) return fallback
        }
        return when (val direct = page["title"]) {
            is JsonArray -> notionRichTextText(direct)
            is JsonPrimitive -> direct.contentOrNull.orEmpty()
            else -> ""
        }
    }

    private fun extractNotionPlainTexts(page: JsonObject): List<String> {
        val properties = page.obj("properties") ?: return emptyList()
        val texts = mutableListOf<String>()
        for ((_, value) in properties) {
            val property = value as? JsonObject ?: continue
            property.arr("title")?.let { notionRichTextText(it) }
                ?.takeIf { it.isNotBlank() }?.let { texts.add(it) }
            property.arr("rich_text")?.let { notionRichTextText(it) }
                ?.takeIf { it.isNotBlank() }?.let { texts.add(it) }
        }
        return texts.distinct()
    }

    private fun notionRichTextText(array: JsonArray?): String =
        array?.joinToString("") { element ->
            val obj = element as? JsonObject ?: return@joinToString ""
            obj.str("plain_text") ?: obj.obj("text")?.str("content") ?: ""
        }.orEmpty()

    private fun notionRichText(text: String): JsonArray {
        val chunks = mutableListOf<String>()
        if (text.isEmpty()) {
            chunks.add("")
        } else {
            var index = 0
            while (index < text.length) {
                var end = minOf(index + 2_000, text.length)
                if (end < text.length && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) {
                    end -= 1
                }
                chunks.add(text.substring(index, end))
                index = end
            }
        }
        return JsonArray(
            chunks.map { chunk ->
                buildJsonObject {
                    put("type", JsonPrimitive("text"))
                    put("text", buildJsonObject {
                        put("content", JsonPrimitive(chunk))
                    })
                }
            },
        )
    }
}

// ---------------------------------------------------------------------------
// Small JSON extraction helpers
// ---------------------------------------------------------------------------

private fun JsonElement?.stringOrNull(): String? = (this as? JsonPrimitive)?.contentOrNull

private fun JsonObject.str(key: String): String? = this[key].stringOrNull()

private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

private fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray
