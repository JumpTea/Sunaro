// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors

import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import io.sunaro.app.core.privacy.SensitiveKind
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID

data class McpArgumentIssue(val field: String, val reason: String)

/**
 * Validates MCP `tools/call` arguments against the tool's declared JSON Schema (required fields
 * and primitive/container types) and scans string values with [OutboundPrivacyGateway] to prevent
 * accidental secret/OTP/card/ID/path leakage to third-party MCP servers.
 */
object McpArgumentValidator {
    fun validate(tool: McpTool, arguments: JsonObject): List<McpArgumentIssue> {
        val issues = mutableListOf<McpArgumentIssue>()
        val schema = tool.inputSchema
        val required = (schema["required"] as? JsonArray).orEmpty().mapNotNull { it.asStringOrNull() }
        for (field in required) {
            val value = arguments[field]
            if (value == null || value is JsonNull) {
                issues += McpArgumentIssue(field, "缺少必填参数")
            }
        }
        val properties = schema["properties"] as? JsonObject
        if (properties != null) {
            for ((name, propDef) in properties) {
                val value = arguments[name] ?: continue
                if (value is JsonNull) continue
                val expectedType = (propDef as? JsonObject)?.get("type").asStringOrNull() ?: continue
                if (!matchesType(expectedType, value)) {
                    issues += McpArgumentIssue(name, "参数类型不匹配（期望 $expectedType）")
                }
            }
        }
        scanPrivacy("", arguments, issues)
        return issues
    }

    private fun matchesType(expected: String, element: JsonElement): Boolean = when (expected) {
        "string" -> element is JsonPrimitive && element.isString
        "boolean" -> element is JsonPrimitive && !element.isString && element.content.toBooleanStrictOrNull() != null
        "integer" -> element is JsonPrimitive && !element.isString && element.content.toLongOrNull() != null
        "number" -> element is JsonPrimitive && !element.isString && element.content.toDoubleOrNull()?.isFinite() == true
        "array" -> element is JsonArray
        "object" -> element is JsonObject
        else -> true
    }

    private fun scanPrivacy(path: String, element: JsonElement, out: MutableList<McpArgumentIssue>) {
        when (element) {
            is JsonPrimitive -> if (element.isString) {
                val hits = OutboundPrivacyGateway.inspect(element.content).filter { it != SensitiveKind.CONTROL_CHARS }
                if (hits.isNotEmpty()) {
                    val label = path.ifEmpty { "arguments" }
                    out += McpArgumentIssue(label, "包含潜在敏感信息（${hits.joinToString("、") { it.label }}）")
                }
            }
            is JsonArray -> element.forEachIndexed { idx, child -> scanPrivacy("$path[$idx]", child, out) }
            is JsonObject -> element.forEach { (k, v) ->
                val childPath = if (path.isEmpty()) k else "$path.$k"
                scanPrivacy(childPath, v, out)
            }
        }
    }
}

data class McpAuditReceipt(
    val receiptId: String,
    val serverId: String,
    val toolName: String,
    val risk: McpRiskLevel,
    val approvalId: String,
    val executedAtMs: Long,
    val succeeded: Boolean,
    val summary: String
)

/** Thread-safe bounded ring buffer storing redacted MCP tool execution receipts. */
class McpAuditLog(private val capacity: Int = 64) {
    private val lock = Any()
    private val entries = ArrayDeque<McpAuditReceipt>()

    fun record(
        serverId: String,
        toolName: String,
        risk: McpRiskLevel,
        approvalId: String,
        executedAtMs: Long,
        succeeded: Boolean,
        summary: String
    ): McpAuditReceipt {
        val safeSummary = OutboundPrivacyGateway.redact(summary).text.take(180)
        val receipt = McpAuditReceipt(
            receiptId = UUID.randomUUID().toString(),
            serverId = serverId,
            toolName = toolName,
            risk = risk,
            approvalId = approvalId,
            executedAtMs = executedAtMs,
            succeeded = succeeded,
            summary = safeSummary
        )
        synchronized(lock) {
            if (entries.size >= capacity) entries.removeFirst()
            entries.addLast(receipt)
        }
        return receipt
    }

    fun recent(limit: Int = 20): List<McpAuditReceipt> = synchronized(lock) {
        entries.toList().asReversed().take(limit.coerceAtLeast(0))
    }

    fun count(): Int = synchronized(lock) { entries.size }

    fun clear() = synchronized(lock) { entries.clear() }
}
