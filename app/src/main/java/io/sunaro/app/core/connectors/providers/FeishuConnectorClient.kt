// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors.providers

import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import io.sunaro.app.core.store.CoreJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl
import okhttp3.OkHttpClient

private const val FEISHU_OFFICIAL_ORIGIN = "https://open.feishu.cn"

/**
 * Feishu client backed by `https://open.feishu.cn/open-apis/...`.
 *
 * Read: lists messages of [defaultChatId] (or chats when no chat is configured).
 * Writes are bound to one approved message, task or event.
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
        val resource = when (action) {
            is WorkspaceWriteAction.FeishuMessage -> sendMessage(token, action, approval)
            is WorkspaceWriteAction.FeishuTask -> createTask(token, action)
            is WorkspaceWriteAction.FeishuCalendarEvent -> createEvent(token, action, approval)
            else -> throw ConnectorApprovalException("飞书操作类型无效")
        }
        if (resource.isNullOrBlank()) throw ConnectorProtocolException("飞书响应缺少资源 ID")
        WorkspaceWriteReceipt(provider, action.kind, action.target, resource, approval.approvalId, nowMillis())
    }

    private suspend fun post(token: String, url: HttpUrl, payload: JsonObject): JsonObject {
        val root = parseObject(execute(jsonPost(url, token, payload), token), token)
        ensureFeishuOk(root, token)
        return root.obj("data") ?: throw ConnectorProtocolException("飞书响应缺少 data")
    }

    private suspend fun createTask(token: String, action: WorkspaceWriteAction.FeishuTask): String? {
        val payload = buildJsonObject {
            put("summary", OutboundPrivacyGateway.redact(requireWriteText(action.summary, "任务标题", 500)).text)
            if (action.description.isNotEmpty()) {
                put("description", OutboundPrivacyGateway.redact(requireWriteText(action.description, "任务描述")).text)
            }
            action.dueTimestampSec?.let { seconds ->
                if (seconds !in 1..253402300799L) throw ConnectorValidationException("任务截止时间无效")
                // Task v2 uses millisecond strings, Calendar v4 uses seconds.
                putJsonObject("due") { put("timestamp", (seconds * 1000).toString()) }
            }
        }
        val data = post(token, officialUrl("open-apis", "task", "v2", "tasks"), payload)
        return data.obj("task")?.str("guid") ?: data.obj("task")?.str("task_id") ?: data.str("task_id")
    }

    private suspend fun createEvent(
        token: String, action: WorkspaceWriteAction.FeishuCalendarEvent, approval: WriteApproval,
    ): String? {
        if (action.startTimestampSec <= 0 || action.endTimestampSec <= action.startTimestampSec ||
            action.endTimestampSec > 253402300799L) throw ConnectorValidationException("日程时间无效")
        val payload = buildJsonObject {
            put("summary", OutboundPrivacyGateway.redact(requireWriteText(action.summary, "日程标题", 500)).text)
            putJsonObject("start_time") { put("timestamp", action.startTimestampSec.toString()) }
            putJsonObject("end_time") { put("timestamp", action.endTimestampSec.toString()) }
        }
        // "primary" identifies this session's own calendar. Feishu exposes the lookup as a
        // read-only POST. Never choose the first of multiple calendars or guess an ID.
        val calendar = if (action.calendarId == "primary") {
            val lookup = officialUrl("open-apis", "calendar", "v4", "calendars", "primary")
            val data = post(token, lookup, buildJsonObject {})
            val entry = data.arr("calendars")?.singleOrNull() as? JsonObject
            val id = entry?.obj("calendar")?.str("calendar_id")
                ?: throw ConnectorProtocolException("飞书未返回唯一主日历")
            validateWriteApproval(token, action, approval)
            requireSafeIdentifier(id, "主日历 ID")
        } else requireSafeIdentifier(action.calendarId, "日历 ID")
        val url = officialUrl("open-apis", "calendar", "v4", "calendars", calendar, "events")
        val data = post(token, url, payload)
        return data.obj("event")?.str("event_id") ?: data.str("event_id")
    }

    private suspend fun sendMessage(token: String, message: WorkspaceWriteAction.FeishuMessage,
        approval: WriteApproval): String? {
        val receiveId = requireSafeIdentifier(message.receiveId, "接收方 ID")
        val receiveIdType = message.receiveIdType.trim().lowercase()
        if (receiveIdType !in FEISHU_RECEIVE_ID_TYPES) {
            throw ConnectorValidationException("不支持的接收方类型")
        }
        val text = OutboundPrivacyGateway.redact(requireWriteText(message.text, "消息内容")).text

        val content = buildJsonObject {
            put("text", JsonPrimitive(text))
        }.toString()
        val payload = buildJsonObject {
            put("receive_id", JsonPrimitive(receiveId))
            put("msg_type", JsonPrimitive("text"))
            put("content", JsonPrimitive(content))
            if (approval.approvalId.matches(Regex("[0-9a-fA-F-]{36}"))) put("uuid", approval.approvalId)
        }
        val url = officialUrl(
            "open-apis", "im", "v1", "messages",
            query = linkedMapOf("receive_id_type" to receiveIdType),
        )
        return post(token, url, payload).str("message_id")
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
