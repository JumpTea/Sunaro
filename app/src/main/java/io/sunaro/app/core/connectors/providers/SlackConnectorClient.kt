// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors.providers

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import okhttp3.OkHttpClient

private const val SLACK_OFFICIAL_ORIGIN = "https://slack.com"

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
