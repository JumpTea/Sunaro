// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.hub

import io.sunaro.app.core.brain.BrainConfig
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

/** The application interceptor always returns a synthetic response. It never calls proceed. */
class HubTransportTest {
    private val cfg = BrainConfig("https://model.invalid/v1", "test")
    private val target = HubTarget.from(cfg)!!
    private val data = listOf(Passage("示例", "请在明天 14:00 提交报告"))

    private fun fake(code: Int = 200, reply: String, inspect: (String) -> Unit) =
        OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val buffer = Buffer()
            request.body!!.writeTo(buffer)
            inspect(buffer.readUtf8())
            Response.Builder().protocol(Protocol.HTTP_1_1).request(request)
                .header("Location", "https://other.invalid/").code(code).message("test")
                .body(reply.toResponseBody()).build()
        }.build()

    private fun response(content: String) = buildJsonObject {
        put("choices", buildJsonArray {
            add(buildJsonObject { put("message", buildJsonObject { put("content", content) }) })
        })
    }.toString()

    @Test fun fullAdapterDisclosesOnlyChosenFieldsAndReturnsClosedTags() = runTest {
        val messages = mutableListOf<String>()
        val client = HubCloudClient({ cfg }, { "synthetic" }) {
            fake(reply = response("""[{"index":0,"hint":"TASK","score":8}]""")) { messages.add(it) }
        }
        assertEquals(listOf(Cue(Hint.TASK, 8)), client.classify(target, data) { true })
        assertTrue(messages.single().contains("请在明天 14:00 提交报告"))
        for (term in listOf("synthetic", "sourcePkg", "threadKey", "timestamp", "device", "contacts")) {
            assertFalse(messages.single().contains(term))
        }
    }

    @Test fun invalidDestinationMissingKeyAndLostConsentCauseZeroHttpAttempts() = runTest {
        var count = 0
        val blocked = fake(reply = "{}") { count++ }
        val wrong = HubCloudClient({ cfg.copy(model = "other") }, { "synthetic" }) { blocked }
        val missing = HubCloudClient({ cfg }, { null }) { blocked }
        val revoked = HubCloudClient({ cfg }, { "synthetic" }) { blocked }
        assertTrue(runCatching { wrong.classify(target, data) { true } }.isFailure)
        assertTrue(runCatching { missing.classify(target, data) { true } }.isFailure)
        assertTrue(runCatching { revoked.classify(target, data) { false } }.isFailure)
        assertEquals(0, count)
    }

    @Test fun redirectsOversizeNonconformingAndLateResultsStayOutOfApp() = runTest {
        for ((code, body) in listOf(
            302 to "moved", 200 to response("请打开勿扰"), 200 to "x".repeat(65537),
            200 to response("""[{"index":0,"hint":"TASK","score":8}]""")
        )) {
            var count = 0
            val client = HubCloudClient({ cfg }, { "synthetic" }) {
                fake(code, body) { count++ }
            }
            val result = runCatching { client.classify(target, data) { count == 0 || !body.contains("TASK") } }
            assertTrue(result.isFailure)
            assertEquals(1, count)
        }
    }
}
