// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors.providers

import io.sunaro.app.R
import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import io.sunaro.app.uiString
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.time.DateTimeException
import java.time.OffsetDateTime

class DingTalkWorkspaceClient(
    httpClient: OkHttpClient = defaultConnectorHttpClient(),
    baseUrl: String = "https://api.dingtalk.com",
    nowMillis: () -> Long = System::currentTimeMillis,
) : BaseWorkspaceClient(ConnectorProvider.DINGTALK, httpClient, baseUrl, nowMillis) {

    private suspend fun request(token: String, request: Request): JsonObject {
        val authenticated = request.newBuilder().removeHeader("Authorization")
            .header("x-acs-dingtalk-access-token", token).build()
        val root = parseObject(execute(authenticated, token), token)
        if (root.str("code")?.let { it != "0" && it != "OK" } == true || root.str("success") == "false") {
            throw ConnectorProtocolException("钉钉接口未成功")
        }
        return root
    }

    private suspend fun profile(token: String): Pair<String, String> {
        val root = request(token, getJson(officialUrl("v1.0", "contact", "users", "me"), token))
        val id = (root["unionId"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw ConnectorProtocolException("钉钉响应缺少 unionId")
        return requireSafeIdentifier(id, "unionId") to root.str("nick").orEmpty()
    }

    private fun calendar(id: String) = officialUrl("v1.0", "calendar", "users", id, "calendars", "primary", "events")

    override suspend fun listRecentItems(token: String, limit: Int): Result<List<WorkspaceItem>> = guarded(token) {
        requireToken(token)
        validateLimit(limit)
        val (id, nick) = profile(token)
        // These two read APIs are independently enabled by the tenant. Preserve cancellation.
        val tasks = guarded(token) {
            val url = officialUrl("v1.0", "todo", "users", id, "org", "tasks", "query")
            val result = request(token, jsonPost(url, token, buildJsonObject { put("isDone", false) }))
            val rows = result.arr("todoCards") ?: result.arr("todoTasks") ?: result.arr("tasks") ?: result.arr("items")
            rows.orEmpty().mapNotNull { row ->
                val task = (row as? JsonObject)?.let { it.obj("task") ?: it } ?: return@mapNotNull null
                val key = task.str("taskId") ?: task.str("id") ?: return@mapNotNull null
                val title = task.str("subject") ?: task.str("title") ?: return@mapNotNull null
                WorkspaceItem(key, provider, WorkspaceItemKind.PAGE, truncateUtf16(title, 120),
                    truncateUtf16(task.str("description") ?: uiString(R.string.ui_workspace_todo), 280),
                    updatedAt = task.str("modifiedTime"))
            }.take(limit)
        }.getOrDefault(emptyList())
        val events = guarded(token) {
            val result = request(token, getJson(calendar(id), token))
            (result.arr("events") ?: result.arr("items")).orEmpty().mapNotNull { row ->
                val event = row as? JsonObject ?: return@mapNotNull null
                val key = event.str("id") ?: event.str("eventId") ?: return@mapNotNull null
                val title = event.str("summary") ?: return@mapNotNull null
                val start = event.obj("start")
                WorkspaceItem(key, provider, WorkspaceItemKind.CONVERSATION, truncateUtf16(title, 120),
                    truncateUtf16(start?.str("dateTime") ?: start?.str("date") ?: uiString(R.string.ui_workspace_event), 280),
                    updatedAt = event.str("updated"))
            }.take(limit)
        }.getOrDefault(emptyList())
        if (tasks.isEmpty() && events.isEmpty()) {
            listOf(WorkspaceItem(id, provider, WorkspaceItemKind.CONVERSATION,
                truncateUtf16(nick, 80).ifBlank { uiString(R.string.ui_cap_dingtalk) },
                uiString(R.string.ui_workspace_profile)))
        } else buildList {
            for (index in 0 until maxOf(tasks.size, events.size)) {
                tasks.getOrNull(index)?.let(::add)
                events.getOrNull(index)?.let(::add)
            }
        }.take(limit)
    }

    override suspend fun submitApprovedWrite(
        token: String, action: WorkspaceWriteAction, approval: WriteApproval,
    ): Result<WorkspaceWriteReceipt> = guarded(token) {
        validateWriteApproval(token, action, approval)
        val fields = when (action) {
            is WorkspaceWriteAction.DingTalkTodo -> buildJsonObject {
                put("subject", OutboundPrivacyGateway.redact(requireWriteText(action.subject, "待办标题", 500)).text)
                if (action.description.isNotEmpty()) {
                    put("description", OutboundPrivacyGateway.redact(requireWriteText(action.description, "待办描述")).text)
                }
                action.dueTimeMillis?.let {
                    if (it !in 1..253402300799999L) throw ConnectorValidationException("待办时间无效")
                    put("dueTime", it)
                }
            }
            is WorkspaceWriteAction.DingTalkCalendarEvent -> buildJsonObject {
                validateEventTimes(action.startIso, action.endIso)
                put("summary", OutboundPrivacyGateway.redact(requireWriteText(action.summary, "日程标题", 500)).text)
                putJsonObject("start") { put("dateTime", action.startIso) }
                putJsonObject("end") { put("dateTime", action.endIso) }
            }
            else -> throw ConnectorApprovalException("钉钉操作类型无效")
        }
        val (id, _) = profile(token)
        val post = if (action is WorkspaceWriteAction.DingTalkTodo) {
            val url = officialUrl("v1.0", "todo", "users", id, "tasks")
            jsonPost(url, token, buildJsonObject {
                fields.forEach { (key, value) -> put(key, value) }
                put("creatorId", id)
                putJsonArray("executorIds") { add(id) }
            })
        } else jsonPost(calendar(id), token, fields)
        validateWriteApproval(token, action, approval)
        val root = request(token, post)
        val key = if (action is WorkspaceWriteAction.DingTalkTodo) "taskId" else "eventId"
        val resource = (root.str("id") ?: root.str(key))?.takeIf { it.isNotBlank() && it != token }
            ?: throw ConnectorProtocolException("钉钉响应缺少资源 ID")
        WorkspaceWriteReceipt(provider, action.kind, action.target, resource, approval.approvalId, nowMillis())
    }
}

internal fun validateEventTimes(start: String, end: String) {
    val valid = try {
        start.length <= 40 && end.length <= 40 && OffsetDateTime.parse(start).isBefore(OffsetDateTime.parse(end))
    } catch (_: DateTimeException) {
        false
    }
    if (!valid) throw ConnectorValidationException("日程时间无效")
}
