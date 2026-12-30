// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors.providers

import io.sunaro.app.core.mail.MailDraft
import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.util.Base64

/** All workspace clients use their pinned production origins. Credentials are supplied per call. */
internal fun ConnectorProvider.createWorkspaceClient(
    clock: () -> Long,
    http: OkHttpClient = defaultConnectorHttpClient()
): WorkspaceConnectorClient = when (this) {
    ConnectorProvider.FEISHU -> FeishuWorkspaceClient(http, nowMillis = clock)
    ConnectorProvider.DINGTALK -> DingTalkWorkspaceClient(http, nowMillis = clock)
    ConnectorProvider.SLACK -> SlackWorkspaceClient(http, nowMillis = clock)
    ConnectorProvider.NOTION -> NotionWorkspaceClient(http, nowMillis = clock)
    ConnectorProvider.GOOGLE_GMAIL -> GoogleGmailConnectorClient(http, nowMillis = clock)
    ConnectorProvider.GOOGLE_CALENDAR -> GoogleCalendarConnectorClient(http, nowMillis = clock)
    ConnectorProvider.GOOGLE_DRIVE -> GoogleDriveConnectorClient(http, nowMillis = clock)
    ConnectorProvider.WECHAT_OPEN -> WeChatOpenConnectorClient(http, nowMillis = clock)
    ConnectorProvider.WECOM -> WeComConnectorClient(http, nowMillis = clock)
}

private fun JsonElement?.textOrNull(): String? =
    (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

/** Read only selected headers. Creating drafts and sending mail use distinct approvals and APIs. */
class GoogleGmailConnectorClient internal constructor(
    httpClient: OkHttpClient = defaultConnectorHttpClient(),
    baseUrl: String = "https://gmail.googleapis.com",
    nowMillis: () -> Long = System::currentTimeMillis,
) : BaseWorkspaceClient(ConnectorProvider.GOOGLE_GMAIL, httpClient, baseUrl, nowMillis) {

    constructor(httpClient: OkHttpClient = defaultConnectorHttpClient()) : this(
        httpClient = httpClient,
        baseUrl = "https://gmail.googleapis.com",
        nowMillis = System::currentTimeMillis,
    )

    override suspend fun listRecentItems(token: String, limit: Int): Result<List<WorkspaceItem>> =
        guarded(token) {
            requireToken(token)
            validateLimit(limit)
            val url = officialUrl(
                "gmail", "v1", "users", "me", "messages",
                query = mapOf("maxResults" to limit.toString()),
            )
            val root = parseObject(execute(getJson(url, token), token), token)
            val items = (root["messages"] as? JsonArray).orEmpty().mapNotNull { entry ->
                val obj = entry as? JsonObject ?: return@mapNotNull null
                val id = obj["id"].textOrNull() ?: return@mapNotNull null
                val threadId = obj["threadId"].textOrNull()
                WorkspaceItem(
                    id = id,
                    provider = ConnectorProvider.GOOGLE_GMAIL,
                    kind = WorkspaceItemKind.MESSAGE,
                    title = "Gmail 邮件 #$id",
                    summary = threadId?.let { "会话 $it" } ?: "邮件摘要",
                    containerId = threadId,
                )
            }
            items.take(limit).mapIndexed { index, item ->
                if (index >= 5) item else guarded(token) { metadata(token, item) }.getOrDefault(item)
            }
        }

    private suspend fun metadata(token: String, item: WorkspaceItem): WorkspaceItem {
        val id = requireSafeIdentifier(item.id, "Gmail ID")
        val url = officialUrl("gmail", "v1", "users", "me", "messages", id).newBuilder()
            .addQueryParameter("format", "metadata")
            .addQueryParameter("metadataHeaders", "Subject")
            .addQueryParameter("metadataHeaders", "From")
            .addQueryParameter("metadataHeaders", "Date").build()
        val root = parseObject(execute(getJson(url, token), token, expectedStatus = 200), token)
        if (root.str("id")?.let { it != id } == true) return item
        val headers = root.obj("payload")?.arr("headers") ?: return item
        fun header(name: String) = headers.firstNotNullOfOrNull { row ->
            (row as? JsonObject)?.takeIf { it.str("name").equals(name, true) }?.get("value").textOrNull()
                ?.trim()?.takeIf(String::isNotBlank)?.let { truncateUtf16(it, 180) }
        }
        val subject = header("Subject") ?: return item
        val from = header("From") ?: return item
        val date = header("Date") ?: return item
        return item.copy(title = subject, summary = "$from · $date", author = from, updatedAt = date)
    }

    override suspend fun submitApprovedWrite(
        token: String,
        action: WorkspaceWriteAction,
        approval: WriteApproval,
    ): Result<WorkspaceWriteReceipt> = guarded(token) {
        validateWriteApproval(token, action, approval)
        val sending = action is WorkspaceWriteAction.GoogleGmailSend
        val (to, subject, body) = when (action) {
            is WorkspaceWriteAction.GoogleGmailSend -> {
                if (!MailDraft.validAddress(action.to) || !validGmailSubject(action.subject)) {
                    throw ConnectorValidationException("Gmail 收件人或主题无效")
                }
                Triple(action.to, action.subject, requireWriteText(action.body, "邮件正文"))
            }
            is WorkspaceWriteAction.GoogleGmailDraft -> {
                if (action.to.any(Char::isISOControl) || !MailDraft.validAddress(action.to.trim())) {
                    throw ConnectorValidationException("Gmail 收件人无效")
                }
                Triple(action.to.trim(), action.subject, action.body)
            }
            else -> throw ConnectorApprovalException("操作类型与 Gmail 连接器不匹配")
        }
        val safeSubject = OutboundPrivacyGateway.redact(subject).text.replace("\r", " ").replace("\n", " ")
        val safeBody = OutboundPrivacyGateway.redact(body).text
        val rawMime = "To: $to\r\nSubject: $safeSubject\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\n$safeBody"
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(rawMime.toByteArray(Charsets.UTF_8))
        val message = buildJsonObject { put("raw", encoded) }
        val payload = if (sending) message else buildJsonObject { put("message", message) }
        val url = if (sending) officialUrl("gmail", "v1", "users", "me", "messages", "send")
            else officialUrl("gmail", "v1", "users", "me", "drafts")
        val root = parseObject(execute(jsonPost(url, token, payload), token), token)
        val id = root["id"].textOrNull()?.takeIf { it.isNotBlank() }
            ?: throw ConnectorProtocolException("Gmail 回执缺少 id")
        WorkspaceWriteReceipt(
            provider = ConnectorProvider.GOOGLE_GMAIL,
            kind = action.kind,
            target = action.target,
            resourceId = id,
            approvalId = approval.approvalId,
            deliveredAtMillis = nowMillis(),
        )
    }
}

private val unsafeSubject = Regex("""[\p{Cc}\p{Cf}\p{Zl}\p{Zp}]|%(?:25)*(?:0d|0a)|=\?""", RegexOption.IGNORE_CASE)
internal fun validGmailSubject(subject: String) =
    subject.isNotBlank() && subject.length <= 250 && !unsafeSubject.containsMatchIn(subject)

/** Google Workspace Calendar connector: read-only event listing and approval-gated event creation. */
class GoogleCalendarConnectorClient internal constructor(
    httpClient: OkHttpClient = defaultConnectorHttpClient(),
    baseUrl: String = "https://www.googleapis.com",
    nowMillis: () -> Long = System::currentTimeMillis,
) : BaseWorkspaceClient(ConnectorProvider.GOOGLE_CALENDAR, httpClient, baseUrl, nowMillis) {

    constructor(httpClient: OkHttpClient = defaultConnectorHttpClient()) : this(
        httpClient = httpClient,
        baseUrl = "https://www.googleapis.com",
        nowMillis = System::currentTimeMillis,
    )

    override suspend fun listRecentItems(token: String, limit: Int): Result<List<WorkspaceItem>> =
        guarded(token) {
            requireToken(token)
            validateLimit(limit)
            val url = officialUrl(
                "calendar", "v3", "calendars", "primary", "events",
                query = mapOf("maxResults" to limit.toString(), "singleEvents" to "true"),
            )
            val root = parseObject(execute(getJson(url, token), token), token)
            (root["items"] as? JsonArray).orEmpty().mapNotNull { entry ->
                val obj = entry as? JsonObject ?: return@mapNotNull null
                val id = obj["id"].textOrNull() ?: return@mapNotNull null
                val summary = obj["summary"].textOrNull() ?: "（无标题日程）"
                val startObj = obj["start"] as? JsonObject
                val startTime = startObj?.get("dateTime").textOrNull() ?: startObj?.get("date").textOrNull()
                WorkspaceItem(
                    id = id,
                    provider = ConnectorProvider.GOOGLE_CALENDAR,
                    kind = WorkspaceItemKind.CONVERSATION,
                    title = summary,
                    summary = startTime?.let { "开始时间：$it" } ?: "日程项",
                    updatedAt = obj["updated"].textOrNull(),
                    url = obj["htmlLink"].textOrNull(),
                )
            }
        }

    override suspend fun submitApprovedWrite(
        token: String,
        action: WorkspaceWriteAction,
        approval: WriteApproval,
    ): Result<WorkspaceWriteReceipt> = guarded(token) {
        validateWriteApproval(token, action, approval)
        val event = action as? WorkspaceWriteAction.GoogleCalendarEvent
            ?: throw ConnectorApprovalException("操作类型与 Google 日历连接器不匹配")
        val calendarId = requireSafeIdentifier(event.calendarId, "日历 ID")
        validateEventTimes(event.startIso, event.endIso)
        val safeSummary = OutboundPrivacyGateway.redact(requireWriteText(event.summary, "日程标题", 500)).text
        val payload = buildJsonObject {
            put("summary", safeSummary)
            put("start", buildJsonObject { put("dateTime", event.startIso) })
            put("end", buildJsonObject { put("dateTime", event.endIso) })
        }
        val url = officialUrl("calendar", "v3", "calendars", calendarId, "events")
        val root = parseObject(execute(jsonPost(url, token, payload), token), token)
        val eventId = root["id"].textOrNull()
            ?: throw ConnectorProtocolException("Google 日历创建回执缺少 id")
        WorkspaceWriteReceipt(
            provider = ConnectorProvider.GOOGLE_CALENDAR,
            kind = WorkspaceWriteKind.CREATE_EVENT,
            target = calendarId,
            resourceId = eventId,
            approvalId = approval.approvalId,
            deliveredAtMillis = nowMillis(),
            resourceUrl = root["htmlLink"].textOrNull(),
        )
    }
}

/** Google Workspace Drive connector: read-only file listing and approval-gated metadata creation. */
class GoogleDriveConnectorClient internal constructor(
    httpClient: OkHttpClient = defaultConnectorHttpClient(),
    baseUrl: String = "https://www.googleapis.com",
    nowMillis: () -> Long = System::currentTimeMillis,
) : BaseWorkspaceClient(ConnectorProvider.GOOGLE_DRIVE, httpClient, baseUrl, nowMillis) {

    constructor(httpClient: OkHttpClient = defaultConnectorHttpClient()) : this(
        httpClient = httpClient,
        baseUrl = "https://www.googleapis.com",
        nowMillis = System::currentTimeMillis,
    )

    override suspend fun listRecentItems(token: String, limit: Int): Result<List<WorkspaceItem>> =
        guarded(token) {
            requireToken(token)
            validateLimit(limit)
            val url = officialUrl(
                "drive", "v3", "files",
                query = mapOf(
                    "pageSize" to limit.toString(),
                    "fields" to "files(id,name,mimeType,modifiedTime,webViewLink)",
                ),
            )
            val root = parseObject(execute(getJson(url, token), token), token)
            (root["files"] as? JsonArray).orEmpty().mapNotNull { entry ->
                val obj = entry as? JsonObject ?: return@mapNotNull null
                val id = obj["id"].textOrNull() ?: return@mapNotNull null
                WorkspaceItem(
                    id = id,
                    provider = ConnectorProvider.GOOGLE_DRIVE,
                    kind = WorkspaceItemKind.PAGE,
                    title = obj["name"].textOrNull() ?: "（未命名文件）",
                    summary = obj["mimeType"].textOrNull() ?: "云端文件",
                    updatedAt = obj["modifiedTime"].textOrNull(),
                    url = obj["webViewLink"].textOrNull(),
                )
            }
        }

    override suspend fun submitApprovedWrite(
        token: String,
        action: WorkspaceWriteAction,
        approval: WriteApproval,
    ): Result<WorkspaceWriteReceipt> = guarded(token) {
        validateWriteApproval(token, action, approval)
        val file = action as? WorkspaceWriteAction.GoogleDriveFile
            ?: throw ConnectorApprovalException("操作类型与 Google Drive 连接器不匹配")
        val safeName = OutboundPrivacyGateway.redact(requireWriteText(file.name, "文件名", 255)).text
        val payload = buildJsonObject {
            put("name", safeName)
            put("mimeType", file.mimeType)
            file.parentFolderId?.let { parent ->
                put("parents", buildJsonArray { add(JsonPrimitive(requireSafeIdentifier(parent, "目录 ID"))) })
            }
        }
        val url = officialUrl("drive", "v3", "files")
        val root = parseObject(execute(jsonPost(url, token, payload), token), token)
        val fileId = root["id"].textOrNull()
            ?: throw ConnectorProtocolException("Google Drive 创建回执缺少 id")
        WorkspaceWriteReceipt(
            provider = ConnectorProvider.GOOGLE_DRIVE,
            kind = WorkspaceWriteKind.CREATE_FILE,
            target = file.parentFolderId ?: "root",
            resourceId = fileId,
            approvalId = approval.approvalId,
            deliveredAtMillis = nowMillis(),
            resourceUrl = root["webViewLink"].textOrNull(),
        )
    }
}

/** WeChat Open Platform connector: read-only identity recognition; writes always fail closed. */
class WeChatOpenConnectorClient internal constructor(
    httpClient: OkHttpClient = defaultConnectorHttpClient(),
    baseUrl: String = "https://api.weixin.qq.com",
    nowMillis: () -> Long = System::currentTimeMillis,
) : BaseWorkspaceClient(ConnectorProvider.WECHAT_OPEN, httpClient, baseUrl, nowMillis) {

    override suspend fun listRecentItems(token: String, limit: Int): Result<List<WorkspaceItem>> =
        guarded(token) {
            requireToken(token)
            validateLimit(limit)
            val url = officialUrl("sns", "userinfo", query = mapOf("access_token" to token, "openid" to "me"))
            val root = parseObject(execute(getJson(url, token), token), token)
            val openId = root["openid"].textOrNull()
                ?: throw ConnectorProtocolException("微信开放平台响应缺少 openid")
            val nickname = root["nickname"].textOrNull() ?: "微信用户"
            listOf(
                WorkspaceItem(
                    id = openId,
                    provider = ConnectorProvider.WECHAT_OPEN,
                    kind = WorkspaceItemKind.CONVERSATION,
                    title = nickname,
                    summary = "只读身份标识（不授予写入权限）",
                )
            )
        }

    override suspend fun submitApprovedWrite(
        token: String,
        action: WorkspaceWriteAction,
        approval: WriteApproval,
    ): Result<WorkspaceWriteReceipt> = Result.failure(
        ConnectorApprovalException("微信开放平台仅支持只读身份识别，不提供写入操作"),
    )
}

/** WeCom connector: read-only member identity lookup; writes always fail closed. */
class WeComConnectorClient internal constructor(
    httpClient: OkHttpClient = defaultConnectorHttpClient(),
    baseUrl: String = "https://qyapi.weixin.qq.com",
    nowMillis: () -> Long = System::currentTimeMillis,
) : BaseWorkspaceClient(ConnectorProvider.WECOM, httpClient, baseUrl, nowMillis) {

    override suspend fun listRecentItems(token: String, limit: Int): Result<List<WorkspaceItem>> =
        guarded(token) {
            requireToken(token)
            validateLimit(limit)
            val url = officialUrl("cgi-bin", "auth", "getuserinfo", query = mapOf("access_token" to token))
            val root = parseObject(execute(getJson(url, token), token), token)
            val userId = root["userid"].textOrNull() ?: root["open_userid"].textOrNull()
                ?: throw ConnectorProtocolException("企业微信响应缺少成员身份标识")
            listOf(
                WorkspaceItem(
                    id = userId,
                    provider = ConnectorProvider.WECOM,
                    kind = WorkspaceItemKind.CONVERSATION,
                    title = userId,
                    summary = "企业微信只读成员身份（不授予写入权限）",
                )
            )
        }

    override suspend fun submitApprovedWrite(
        token: String,
        action: WorkspaceWriteAction,
        approval: WriteApproval,
    ): Result<WorkspaceWriteReceipt> = Result.failure(
        ConnectorApprovalException("企业微信仅支持只读成员身份识别，不提供写入操作"),
    )
}
