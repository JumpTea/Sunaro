// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors.providers

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient

private const val NOTION_OFFICIAL_ORIGIN = "https://api.notion.com"
private const val MAX_NOTION_TITLE_CHARS = 2_000
private const val MAX_NOTION_BODY_CHARS = 20_000
private const val MAX_NOTION_BLOCKS = 90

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
