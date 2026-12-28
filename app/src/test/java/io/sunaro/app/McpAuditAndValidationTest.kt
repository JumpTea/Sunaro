// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.connectors.McpArgumentValidator
import io.sunaro.app.core.connectors.McpAuditLog
import io.sunaro.app.core.connectors.McpRiskLevel
import io.sunaro.app.core.connectors.McpTool
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test

class McpAuditAndValidationTest {

    @Test fun validatesRequiredFieldsTypesAndOutboundSecrets() {
        val schema = buildJsonObject {
            put("type", "object")
            put("required", JsonArray(listOf(JsonPrimitive("query"))))
            put("properties", buildJsonObject {
                put("query", buildJsonObject { put("type", "string") })
                put("limit", buildJsonObject { put("type", "integer") })
            })
        }
        val tool = McpTool(name = "search", inputSchema = schema, risk = McpRiskLevel.READ_ONLY)

        val missing = McpArgumentValidator.validate(tool, JsonObject(emptyMap()))
        assertTrue(missing.any { it.field == "query" })

        val badType = McpArgumentValidator.validate(tool, buildJsonObject {
            put("query", "ok")
            put("limit", "not-a-number")
        })
        assertTrue(badType.any { it.field == "limit" })

        val secret = "sk-" + "a1B2c3D4e5F6g7H8i9J0k1L2m3N4"
        val leaked = McpArgumentValidator.validate(tool, buildJsonObject {
            put("query", "发送验证码 482910 和密钥 $secret")
            put("limit", 5)
        })
        assertTrue(leaked.any { it.field == "query" })

        val clean = McpArgumentValidator.validate(tool, buildJsonObject {
            put("query", "Q1 产品规划")
            put("limit", 5)
        })
        assertTrue(clean.isEmpty())
    }

    @Test fun auditLogIsBoundedAndRedactsSummaries() {
        val log = McpAuditLog(capacity = 2)
        val secret = "sk-" + "a1B2c3D4e5F6g7H8i9J0k1L2m3N4"
        log.record("s1", "t1", McpRiskLevel.READ_ONLY, "ap1", 100L, true, "first")
        log.record("s1", "t2", McpRiskLevel.WRITE, "ap2", 200L, false, "failed with $secret")
        log.record("s1", "t3", McpRiskLevel.READ_ONLY, "ap3", 300L, true, "third")

        assertEquals(2, log.count())
        val recent = log.recent()
        assertEquals(listOf("t3", "t2"), recent.map { it.toolName })
        assertFalse(secret in recent[1].summary)
    }
}
