// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors.providers

import io.sunaro.app.core.store.CoreJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import okhttp3.OkHttpClient

private const val FEISHU_OFFICIAL_ORIGIN = "https://open.feishu.cn"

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
