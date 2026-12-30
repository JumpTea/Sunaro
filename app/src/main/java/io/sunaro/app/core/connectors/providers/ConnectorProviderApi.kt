// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors.providers

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Upper bound for any connector HTTP response body (1 MiB) to avoid OOM on hostile/broken peers. */
const val MAX_CONNECTOR_RESPONSE_BYTES: Long = 1_048_576L

/** Pinned Notion REST API version sent with every Notion request. */
const val NOTION_API_VERSION: String = "2022-06-28"

/** Official third-party workspace providers supported by Sunaro connectors. */
enum class ConnectorProvider(
    val id: String,
    val displayName: String,
    val officialHost: String,
) {
    FEISHU("feishu", "飞书", "open.feishu.cn"),
    SLACK("slack", "Slack", "slack.com"),
    NOTION("notion", "Notion", "api.notion.com"),
    GOOGLE_GMAIL("google-gmail", "Google Workspace · Gmail", "gmail.googleapis.com"),
    GOOGLE_CALENDAR("google-calendar", "Google Workspace · 日历", "www.googleapis.com"),
    GOOGLE_DRIVE("google-drive", "Google Workspace · 云端硬盘", "www.googleapis.com"),
    WECHAT_OPEN("wechat-open", "微信开放平台", "api.weixin.qq.com"),
    WECOM("wecom", "企业微信 WeCom", "qyapi.weixin.qq.com"),
    DINGTALK("dingtalk", "钉钉", "api.dingtalk.com"),
}

enum class WorkspaceItemKind { MESSAGE, PAGE, CONVERSATION }

/** Read-only summary of a recent workspace message / chat / page. */
data class WorkspaceItem(
    val id: String,
    val provider: ConnectorProvider,
    val kind: WorkspaceItemKind,
    val title: String,
    val summary: String,
    val author: String? = null,
    val containerId: String? = null,
    val updatedAt: String? = null,
    val url: String? = null,
)

enum class WorkspaceWriteKind { SEND_MESSAGE, CREATE_PAGE, CREATE_DRAFT, CREATE_EVENT, CREATE_FILE, CREATE_TASK, SEND_EMAIL }

enum class NotionParentType { PAGE, DATABASE }

/**
 * Typed outbound write action. A model may propose an action, but it can never
 * execute one without an explicit host-issued [WriteApproval] bound to the action.
 */
sealed class WorkspaceWriteAction {
    abstract val provider: ConnectorProvider
    abstract val kind: WorkspaceWriteKind
    abstract val target: String
    abstract val content: String

    data class FeishuMessage(
        val receiveId: String,
        val text: String,
        val receiveIdType: String = "chat_id",
    ) : WorkspaceWriteAction() {
        override val provider: ConnectorProvider get() = ConnectorProvider.FEISHU
        override val kind: WorkspaceWriteKind get() = WorkspaceWriteKind.SEND_MESSAGE
        override val target: String get() = receiveId
        override val content: String get() = text
    }

    data class FeishuTask(
        val summary: String,
        val description: String = "",
        val dueTimestampSec: Long? = null,
    ) : WorkspaceWriteAction() {
        override val provider get() = ConnectorProvider.FEISHU
        override val kind get() = WorkspaceWriteKind.CREATE_TASK
        override val target get() = "me"
        override val content get() = listOf(summary, description).filter(String::isNotEmpty).joinToString("\n")
    }

    data class FeishuCalendarEvent(
        val calendarId: String = "primary",
        val summary: String,
        val startTimestampSec: Long,
        val endTimestampSec: Long,
    ) : WorkspaceWriteAction() {
        override val provider get() = ConnectorProvider.FEISHU
        override val kind get() = WorkspaceWriteKind.CREATE_EVENT
        override val target get() = calendarId
        override val content get() = "$summary ($startTimestampSec -> $endTimestampSec)"
    }

    data class DingTalkTodo(
        val subject: String,
        val description: String = "",
        val dueTimeMillis: Long? = null,
    ) : WorkspaceWriteAction() {
        override val provider get() = ConnectorProvider.DINGTALK
        override val kind get() = WorkspaceWriteKind.CREATE_TASK
        override val target get() = "me"
        override val content get() = listOf(subject, description).filter(String::isNotEmpty).joinToString("\n")
    }

    data class DingTalkCalendarEvent(
        val summary: String,
        val startIso: String,
        val endIso: String,
    ) : WorkspaceWriteAction() {
        override val provider get() = ConnectorProvider.DINGTALK
        override val kind get() = WorkspaceWriteKind.CREATE_EVENT
        override val target get() = "primary"
        override val content get() = "$summary ($startIso -> $endIso)"
    }

    data class SlackMessage(
        val channel: String,
        val text: String,
        val threadTs: String? = null,
    ) : WorkspaceWriteAction() {
        override val provider: ConnectorProvider get() = ConnectorProvider.SLACK
        override val kind: WorkspaceWriteKind get() = WorkspaceWriteKind.SEND_MESSAGE
        override val target: String get() = channel
        override val content: String get() = text
    }

    data class NotionPage(
        val parentId: String,
        val title: String,
        val body: String = "",
        val parentType: NotionParentType = NotionParentType.PAGE,
        val titleProperty: String = "title",
    ) : WorkspaceWriteAction() {
        override val provider: ConnectorProvider get() = ConnectorProvider.NOTION
        override val kind: WorkspaceWriteKind get() = WorkspaceWriteKind.CREATE_PAGE
        override val target: String get() = parentId
        override val content: String get() = if (body.isBlank()) title else "$title\n$body"
    }

    data class GoogleGmailDraft(
        val to: String,
        val subject: String,
        val body: String,
    ) : WorkspaceWriteAction() {
        override val provider: ConnectorProvider get() = ConnectorProvider.GOOGLE_GMAIL
        override val kind: WorkspaceWriteKind get() = WorkspaceWriteKind.CREATE_DRAFT
        override val target: String get() = to
        override val content: String get() = "$subject\n$body"
    }

    data class GoogleGmailSend(
        val to: String,
        val subject: String,
        val body: String,
    ) : WorkspaceWriteAction() {
        override val provider get() = ConnectorProvider.GOOGLE_GMAIL
        override val kind get() = WorkspaceWriteKind.SEND_EMAIL
        override val target get() = to
        override val content get() = "$subject\n$body"
    }

    data class GoogleCalendarEvent(
        val calendarId: String = "primary",
        val summary: String,
        val startIso: String,
        val endIso: String,
    ) : WorkspaceWriteAction() {
        override val provider: ConnectorProvider get() = ConnectorProvider.GOOGLE_CALENDAR
        override val kind: WorkspaceWriteKind get() = WorkspaceWriteKind.CREATE_EVENT
        override val target: String get() = calendarId
        override val content: String get() = "$summary ($startIso -> $endIso)"
    }

    data class GoogleDriveFile(
        val name: String,
        val mimeType: String = "text/plain",
        val parentFolderId: String? = null,
    ) : WorkspaceWriteAction() {
        override val provider: ConnectorProvider get() = ConnectorProvider.GOOGLE_DRIVE
        override val kind: WorkspaceWriteKind get() = WorkspaceWriteKind.CREATE_FILE
        override val target: String get() = parentFolderId ?: "root"
        override val content: String get() = name
    }
}

/**
 * Explicit human/system approval token for an outbound write. It binds the provider,
 * operation kind, destination target hash, content hash and an expiry instant.
 * Any modification to the action changes a hash and invalidates the token.
 */
data class WriteApproval @JvmOverloads constructor(
    val approvalId: String,
    val provider: ConnectorProvider,
    val kind: WorkspaceWriteKind,
    val targetHash: String,
    val contentHash: String,
    val issuedAtEpochMillis: Long,
    val expiresAtEpochMillis: Long,
    val approvedBy: String,
    private val signature: String = "",
) {
    // The public hashes bind structured fields. A process-only MAC also binds the issuer,
    // approval id and lifetime so copying the data class cannot extend or retarget consent.
    private fun sign(action: WorkspaceWriteAction): String {
        val payload = sha256Hex(listOf(approvalId, provider.id, kind.name, targetHash, contentHash,
            action.target, issuedAtEpochMillis.toString(), expiresAtEpochMillis.toString(), approvedBy))
        val mac = Mac.getInstance("HmacSHA256").apply { init(signingKey) }
        return Base64.getEncoder().encodeToString(mac.doFinal(payload.toByteArray(Charsets.US_ASCII)))
    }

    internal fun validate(expected: ConnectorProvider, action: WorkspaceWriteAction, now: Long) {
        fun same(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
        val reason = when {
            action.provider != expected || provider != expected -> "审批令牌与当前连接器不匹配"
            kind != action.kind -> "审批令牌与操作类型不匹配"
            approvalId.isBlank() || approvedBy.isBlank() -> "审批令牌缺少有效签发信息"
            now < issuedAtEpochMillis || expiresAtEpochMillis <= issuedAtEpochMillis -> "审批令牌有效期无效"
            now >= expiresAtEpochMillis -> "审批令牌已过期"
            !same(targetHash(action), targetHash) -> "审批令牌与目标不匹配"
            !same(contentHash(action), contentHash) -> "审批令牌与内容不匹配"
            !same(sign(action), signature) -> "审批令牌签名无效"
            else -> return
        }
        throw ConnectorApprovalException("$reason，已拒绝发送")
    }

    companion object {
        private val signingKey by lazy {
            SecretKeySpec(ByteArray(32).also(SecureRandom()::nextBytes), "HmacSHA256")
        }

        fun issue(
            provider: ConnectorProvider,
            action: WorkspaceWriteAction,
            approvedBy: String,
            nowMillis: Long,
            expiresAtEpochMillis: Long,
            approvalId: String = UUID.randomUUID().toString(),
        ): WriteApproval {
            require(action.provider == provider) { "审批提供方与写操作不匹配" }
            require(approvedBy.isNotBlank()) { "审批人不能为空" }
            require(approvalId.isNotBlank()) { "审批编号不能为空" }
            require(expiresAtEpochMillis > nowMillis) { "审批过期时间必须晚于签发时间" }
            return WriteApproval(
                approvalId = approvalId,
                provider = provider,
                kind = action.kind,
                targetHash = targetHash(action),
                contentHash = contentHash(action),
                issuedAtEpochMillis = nowMillis,
                expiresAtEpochMillis = expiresAtEpochMillis,
                approvedBy = approvedBy,
            ).let { it.copy(signature = it.sign(action)) }
        }

        fun targetHash(action: WorkspaceWriteAction): String = sha256Hex(canonicalTarget(action))

        fun contentHash(action: WorkspaceWriteAction): String = sha256Hex(canonicalContent(action))

        private fun canonicalTarget(action: WorkspaceWriteAction): List<String> = when (action) {
            is WorkspaceWriteAction.FeishuTask, is WorkspaceWriteAction.DingTalkTodo ->
                listOf(action.provider.id, action.kind.name, "user", action.target)
            is WorkspaceWriteAction.FeishuCalendarEvent, is WorkspaceWriteAction.DingTalkCalendarEvent ->
                listOf(action.provider.id, action.kind.name, "calendar_id", action.target)
            is WorkspaceWriteAction.GoogleGmailSend ->
                listOf(action.provider.id, action.kind.name, "to", action.to)
            is WorkspaceWriteAction.FeishuMessage -> listOf(
                "feishu",
                action.kind.name,
                "receive_id_type",
                action.receiveIdType.trim().lowercase(),
                "receive_id",
                action.receiveId,
            )
            is WorkspaceWriteAction.SlackMessage -> listOf(
                "slack",
                action.kind.name,
                "channel",
                action.channel,
                "thread",
                action.threadTs?.let { "ts:$it" } ?: "none",
            )
            is WorkspaceWriteAction.NotionPage -> listOf(
                "notion",
                action.kind.name,
                "parent_type",
                action.parentType.name,
                "parent_id",
                action.parentId,
            )
            is WorkspaceWriteAction.GoogleGmailDraft -> listOf(
                "google-gmail",
                action.kind.name,
                "to",
                action.to.trim().lowercase(),
            )
            is WorkspaceWriteAction.GoogleCalendarEvent -> listOf(
                "google-calendar",
                action.kind.name,
                "calendar_id",
                action.calendarId,
            )
            is WorkspaceWriteAction.GoogleDriveFile -> listOf(
                "google-drive",
                action.kind.name,
                "parent_folder_id",
                action.parentFolderId ?: "root",
            )
        }

        private fun canonicalContent(action: WorkspaceWriteAction): List<String> = when (action) {
            is WorkspaceWriteAction.FeishuTask -> listOf(
                "summary", action.summary, "description", action.description, "due_seconds", action.dueTimestampSec.toString(),
            )
            is WorkspaceWriteAction.DingTalkTodo -> listOf(
                "subject", action.subject, "description", action.description, "due_millis", action.dueTimeMillis.toString(),
            )
            is WorkspaceWriteAction.FeishuCalendarEvent -> listOf(
                "summary", action.summary, "start", action.startTimestampSec.toString(), "end", action.endTimestampSec.toString(),
            )
            is WorkspaceWriteAction.DingTalkCalendarEvent -> listOf(
                "summary", action.summary, "start", action.startIso, "end", action.endIso,
            )
            is WorkspaceWriteAction.GoogleGmailSend -> listOf("subject", action.subject, "body", action.body)
            is WorkspaceWriteAction.FeishuMessage -> listOf(action.text)
            is WorkspaceWriteAction.SlackMessage -> listOf(action.text)
            is WorkspaceWriteAction.NotionPage -> listOf(
                "title_property",
                action.titleProperty.trim(),
                "title",
                action.title,
                "body",
                action.body,
            )
            is WorkspaceWriteAction.GoogleGmailDraft -> listOf(
                "subject",
                action.subject,
                "body",
                action.body,
            )
            is WorkspaceWriteAction.GoogleCalendarEvent -> listOf(
                "summary",
                action.summary,
                "start",
                action.startIso,
                "end",
                action.endIso,
            )
            is WorkspaceWriteAction.GoogleDriveFile -> listOf(
                "name",
                action.name,
                "mime_type",
                action.mimeType,
            )
        }

        private fun sha256Hex(parts: List<String>): String {
            val digest = MessageDigest.getInstance("SHA-256")
            for (part in parts) {
                val bytes = encodeWtf8(part)
                digest.update("${bytes.size}:".toByteArray(Charsets.UTF_8))
                digest.update(bytes)
                digest.update('\n'.code.toByte())
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        /**
         * WTF-8 style lossless encoding: well-formed surrogate pairs use standard UTF-8 bytes
         * (so existing hashes for valid strings stay byte-for-byte identical), while unpaired
         * surrogates are preserved as 3-byte sequences instead of collapsing to '?'.
         */
        private fun encodeWtf8(value: String): ByteArray {
            val out = ByteArrayOutputStream(value.length * 3 + 4)
            var i = 0
            while (i < value.length) {
                val ch = value[i]
                val codePoint: Int
                if (ch.isHighSurrogate() && i + 1 < value.length && value[i + 1].isLowSurrogate()) {
                    codePoint = 0x10000 + ((ch.code - 0xD800) shl 10) + (value[i + 1].code - 0xDC00)
                    i += 2
                } else {
                    codePoint = ch.code
                    i += 1
                }
                when {
                    codePoint < 0x80 -> out.write(codePoint)
                    codePoint < 0x800 -> {
                        out.write(0xC0 or (codePoint shr 6))
                        out.write(0x80 or (codePoint and 0x3F))
                    }
                    codePoint < 0x10000 -> {
                        out.write(0xE0 or (codePoint shr 12))
                        out.write(0x80 or ((codePoint shr 6) and 0x3F))
                        out.write(0x80 or (codePoint and 0x3F))
                    }
                    else -> {
                        out.write(0xF0 or (codePoint shr 18))
                        out.write(0x80 or ((codePoint shr 12) and 0x3F))
                        out.write(0x80 or ((codePoint shr 6) and 0x3F))
                        out.write(0x80 or (codePoint and 0x3F))
                    }
                }
            }
            return out.toByteArray()
        }
    }
}

data class WorkspaceWriteReceipt(
    val provider: ConnectorProvider,
    val kind: WorkspaceWriteKind,
    val target: String,
    val resourceId: String,
    val approvalId: String,
    val deliveredAtMillis: Long,
    val resourceUrl: String? = null,
)

/** Unified contract for workspace connectors. */
interface WorkspaceConnectorClient {
    val provider: ConnectorProvider

    /** Read-only list of recent messages / chats / pages. Never performs a write. */
    suspend fun listRecentItems(token: String, limit: Int = 20): Result<List<WorkspaceItem>>

    /**
     * Executes an outbound write only when [approval] is a valid, unexpired token
     * issued for exactly this [action] and this provider. Rejected writes never
     * touch the network.
     */
    suspend fun submitApprovedWrite(
        token: String,
        action: WorkspaceWriteAction,
        approval: WriteApproval,
    ): Result<WorkspaceWriteReceipt>
}

open class ConnectorException(message: String) : Exception(message)

class ConnectorApprovalException(message: String) : ConnectorException(message)

class ConnectorSecurityException(message: String) : ConnectorException(message)

class ConnectorValidationException(message: String) : ConnectorException(message)

class ConnectorProtocolException(message: String) : ConnectorException(message)

class ConnectorResponseLimitException(message: String) : ConnectorException(message)

class ConnectorHttpException(val statusCode: Int, message: String) : ConnectorException(message)
