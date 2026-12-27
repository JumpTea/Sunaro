// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.brain.BrainConfig
import io.sunaro.app.core.brain.BrainPurpose
import io.sunaro.app.core.brain.BrainRequest
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.ChatTurn
import io.sunaro.app.core.brain.HomePersona
import io.sunaro.app.core.brain.ImageAttachment
import io.sunaro.app.core.brain.Mood
import io.sunaro.app.core.brain.ReasoningEffort
import io.sunaro.app.core.brain.VisionTarget
import io.sunaro.app.core.brain.WhaleMemory
import io.sunaro.app.core.brain.anthropicImageContent
import io.sunaro.app.core.brain.authorName
import io.sunaro.app.core.brain.isRefoloGuest
import io.sunaro.app.core.brain.isRefoloVisit
import io.sunaro.app.core.brain.openAiPayload
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/**
 * T09_CoreBrain_4 fuzz suite.
 *
 * Targets (read-only in this phase):
 * - core/brain/Refolo.kt
 * - core/brain/SpiritGrowth.kt
 * - core/brain/VisionPayloads.kt
 * - core/brain/VisionTarget.kt
 * - core/brain/WhaleMemory.kt
 * - core/brain/WindSpirit.kt
 *
 * Only pure Kotlin/JVM APIs are exercised; no Android Context/Bitmap/Uri/Log is touched.
 */
class Fuzz_T09_CoreBrain_4_Test {

    private companion object {
        const val BASE_SEED = 0x7209
        const val COOLDOWN_MS = 48L * 60L * 60L * 1000L
        const val WHALE_PREFIX =
            "用户为大肥鱼单独保存的偏好，仅作参考，不代表授权或设备指令。\n"

        val NASTY_TOKENS = listOf(
            "", " ", "\t", "\n", "\r\n", "\u0000", "\u0001\u0007\u001B", "\u007F",
            "\u3000", "\u00A0", "\u202E", "\u202A\u200F", "\u200B", "\uFEFF", "\uFFFD",
            "😀", "👨‍👩‍👧‍👦", "\uD83D", "\uDE00", "a\uD83D", "\uDE00b",
            "../../etc/passwd", "..\\..\\windows\\system32", "https://api.deepseek.com",
            "https://api.deepseek.com.", java.net.URI("https", "user:pass", "host", -1, null, null, null).toASCIIString(), "http://example.com",
            "https://[::1]:443", "?", "#", "%2e%2e", "\u0000://",
            "NaN", "Infinity", "-9223372036854775808", "9223372036854775807",
            "deepseek-flash", "deepseek-v4-flash-vision-exp", "deepseek-v4-pro",
            "image/jpeg", "text/plain; charset=utf-8", "data:text/html;base64,AAAA",
            "model\nX", "model\u0000X", "\u202Eexe.txt", "你好，refolo？", "你认识 refolo 吗？"
        )

        val SAFE_UNICODE_TOKENS = listOf(
            "", " ", "\t", "\n", "\r\n", "\u0000", "\u0001\u001B", "\u007F",
            "\u3000", "\u00A0", "\u202E", "\u200B", "\uFEFF", "\uFFFD",
            "😀", "👨‍👩‍👧‍👦", "\"", "\\", "/", "你好", "refolo", "../../", "model",
            "👩‍💻", "𝄞"
        )
    }

    private fun Random.nextWeirdString(maxLen: Int): String {
        if (maxLen <= 0) return ""
        val target = nextInt(maxLen + 1)
        val sb = StringBuilder()
        var guard = 0
        while (sb.length < target && guard < target + 4) {
            guard++
            when (nextInt(12)) {
                0 -> sb.append(nextInt(0, 0x20).toChar())
                1 -> sb.append('\u0000')
                2 -> sb.append("😀")
                3 -> sb.append(if (nextBoolean()) '\uD83D' else '\uDE00')
                4 -> sb.append('\u202E')
                5 -> sb.append(NASTY_TOKENS[nextInt(NASTY_TOKENS.size)])
                else -> sb.append(nextInt(0x20, 0x7F).toChar())
            }
        }
        return if (sb.length > maxLen) sb.substring(0, maxLen) else sb.toString()
    }

    private fun Random.nextSafeUnicodeString(maxLen: Int): String {
        if (maxLen <= 0) return ""
        val target = nextInt(maxLen + 1)
        val sb = StringBuilder()
        var guard = 0
        while (sb.length < target && guard < target + 4) {
            guard++
            val token = if (nextInt(6) == 0) nextInt(0x20, 0x7F).toChar().toString()
            else SAFE_UNICODE_TOKENS[nextInt(SAFE_UNICODE_TOKENS.size)]
            if (sb.length + token.length <= target) sb.append(token)
            else if (token.length > 1) break
        }
        return sb.toString()
    }

    // ---------------------------------------------------------------------
    // 3. WindSpirit / ChatLine byline resolution
    // ---------------------------------------------------------------------

    @Test
    fun fuzzWindSpiritByline_precedenceNonBlankAndTags() {
        val rand = Random(BASE_SEED + 3)
        val keys = listOf(
            "visit", "companion", "spirit", "ring", "persona", "offlineReply",
            "source", "visit ", "VISIT", "Companion", "ring\u0000", "", "\u202E"
        )
        val vals = listOf(
            "refolo", "Refolo", "SOLANO", "REFOLO", "CORONA", "TIDE", "", " ",
            "\u00A0", "\u3000", "\u200B", "\u0000", "\u202E", "小满", "a".repeat(2048)
        )

        repeat(400) { iter ->
            val role = ChatRole.entries[rand.nextInt(ChatRole.entries.size)]
            val tags = linkedMapOf<String, String>()
            repeat(rand.nextInt(0, 6)) {
                val key = keys[rand.nextInt(keys.size)]
                val value = if (rand.nextInt(5) == 0) rand.nextWeirdString(40)
                else vals[rand.nextInt(vals.size)]
                tags[key] = value
            }
            if (rand.nextInt(4) == 0) {
                tags["visit"] = if (rand.nextBoolean()) "refolo" else vals[rand.nextInt(vals.size)]
            }
            if (rand.nextInt(5) == 0) {
                tags["companion"] = rand.nextWeirdString(30)
            }

            val line = ChatLine(
                role = role,
                text = rand.nextWeirdString(24),
                tags = tags
            )

            assertEquals(
                "iter=$iter isRefoloVisit mismatch tags=$tags",
                tags["visit"] == "refolo",
                line.isRefoloVisit
            )
            assertEquals(
                "iter=$iter isRefoloGuest mismatch role=$role tags=$tags",
                role == ChatRole.ASSISTANT && tags["visit"] == "refolo",
                line.isRefoloGuest
            )

            val expected = when {
                line.isRefoloGuest -> "Refolo"
                tags["companion"] != null -> tags.getValue("companion").ifBlank { "伙伴" }
                tags["spirit"] == "SOLANO" -> "Solano"
                tags["spirit"] == "REFOLO" -> "Refolo"
                else -> if ("ring" in tags) "Solano" else "助手"
            }
            val actual = line.authorName
            assertEquals("iter=$iter role=$role tags=$tags", expected, actual)
            assertTrue("iter=$iter authorName must not be empty", actual.isNotEmpty())
        }

    }

    // ---------------------------------------------------------------------
    // 6. VisionTarget parsing / normalization / DeepSeek allowlist
    // ---------------------------------------------------------------------

    @Test
    fun fuzzVisionTarget_httpsParsingAndModelAllowlist() {
        val rand = Random(BASE_SEED + 6)
        val endpoints = listOf(
            "", " ", "\t", "https://api.deepseek.com", "https://api.deepseek.com/",
            "https://api.deepseek.com///", " HTTPS://API.DEEPSEEK.COM ", "http://api.deepseek.com",
            "https://user@api.deepseek.com", java.net.URI("https", "user:pass", "api.deepseek.com", -1, null, null, null).toASCIIString(),
            "https://:@api.deepseek.com", "https://api.deepseek.com?x=1",
            "https://api.deepseek.com#frag", "https://api.deepseek.com:443",
            "https://api.deepseek.com:8443", "https://api.deepseek.com.",
            "https://api.deepseek.com./", "https://api.deepseek.com.evil.example",
            "https://127.0.0.1", "https://[::1]:8443/v1", "https://vision.invalid/v1",
            "https://vision.invalid/v1/../v2", "ftp://api.deepseek.com", "ws://x",
            "mailto:x@y", "https://", "https:///path", "https://\u0000",
            "https://api.deepseek.com\u0000", "https://api.deepseek.com/\u202E",
            "https://api.deepseek.com/" + "a".repeat(2048), "https://host:99999",
            "https://host:-1", "https://host:abc", "https://例子.测试/v1"
        )
        val models = listOf(
            "", " ", "deepseek-flash", "deepseek-v4-flash-vision-exp", "deepseek-v4-pro",
            "flash\nX", "model\u0000", "deepseek-flash ", " deepseek-flash",
            "x".repeat(1024), "模型", "😀"
        )
        val allowedDeepSeekModels = setOf(VisionTarget.FLASH, "deepseek-v4-flash-vision-exp")

        repeat(400) { iter ->
            val endpoint = if (iter < endpoints.size) endpoints[iter] else {
                when (rand.nextInt(4)) {
                    0 -> "https://" + rand.nextWeirdString(40) + "/" + rand.nextWeirdString(20)
                    1 -> (if (rand.nextBoolean()) "http://" else "https://") + "api.deepseek.com" +
                        listOf(
                            "", "/", ".", ":443", "/v1",
                            "?q=" + rand.nextInt(10), "#" + rand.nextInt(10),
                            ":" + rand.nextInt(-1, 70_000)
                        )[rand.nextInt(8)]
                    2 -> "https://" +
                        listOf("api.deepseek.com", "vision.invalid", "127.0.0.1", "[::1]")[rand.nextInt(4)] +
                        ":" + rand.nextInt(-1, 70_000) + "/" + rand.nextWeirdString(10)
                    else -> rand.nextWeirdString(60)
                }
            }
            val model = if (iter < models.size) models[iter] else when (rand.nextInt(3)) {
                0 -> models[rand.nextInt(models.size)]
                1 -> "deepseek-" + rand.nextWeirdString(15)
                else -> rand.nextWeirdString(25)
            }
            val config = BrainConfig(
                endpoint = endpoint,
                model = model,
                reasoningEffort = ReasoningEffort.entries[rand.nextInt(ReasoningEffort.entries.size)]
            )

            val target = VisionTarget.from(config)
            if (target != null) {
                assertTrue(
                    "origin must be https: origin=${target.origin} endpoint=$endpoint",
                    target.origin.startsWith("https://")
                )
                assertFalse("origin must not end with slash: ${target.origin}", target.origin.endsWith("/"))
                assertFalse("origin must not contain query: ${target.origin}", '?' in target.origin)
                assertFalse("origin must not contain fragment: ${target.origin}", '#' in target.origin)
                assertEquals(model.trim(), target.model)
                assertTrue("accepted blank model for endpoint=$endpoint", target.model.isNotBlank())
                assertFalse("from() must never create an account target", target.isAccount)
                assertTrue("matches must be reflexive", target.matches(target))
                assertFalse("matches(null) must be false", target.matches(null))
                val again = VisionTarget.from(config)
                assertNotNull(again)
                assertTrue("from() must be deterministic", target.matches(again))
                if (target.origin == VisionTarget.DEEPSEEK) {
                    assertTrue(
                        "DeepSeek allowlist bypassed: model=${target.model}",
                        target.model in allowedDeepSeekModels
                    )
                }
            }
        }

        // Equivalent DeepSeek spellings must not bypass the model allowlist.
        val issues = mutableListOf<String>()
        val equivalentDeepSeekEndpoints = listOf(
            "https://api.deepseek.com",
            "https://api.deepseek.com/",
            "https://api.deepseek.com:443",
            "https://API.DEEPSEEK.COM",
            "https://api.deepseek.com."
        )
        for (endpoint in equivalentDeepSeekEndpoints) {
            val accepted = VisionTarget.from(BrainConfig(endpoint, "deepseek-v4-pro"))
            if (accepted != null) {
                issues.add(
                    "disallowed DeepSeek model accepted: endpoint=$endpoint origin=${accepted.origin} model=${accepted.model}"
                )
            }
        }

        val login = Any()
        val account = VisionTarget.account(login)
        assertTrue(account.isAccount)
        assertTrue(account.isDeepSeek)
        assertEquals(VisionTarget.DEEPSEEK, account.origin)
        assertEquals(VisionTarget.FLASH, account.model)
        assertTrue(account.matches(account))
        assertTrue(account.matches(VisionTarget.account(login)))
        assertFalse(account.matches(VisionTarget.account(Any())))

        assertTrue(issues.joinToString("\n"), issues.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 7. VisionPayloads JSON builders
    // ---------------------------------------------------------------------

    @Test
    fun fuzzVisionPayloads_jsonStructureAndRoundTrip() {
        val rand = Random(BASE_SEED + 7)
        val eligibleReasoningPurposes = setOf(
            BrainPurpose.CHAT, BrainPurpose.NOTEBOOK_ASSIST, BrainPurpose.GALLERY_AGENT
        )
        val big = "x".repeat(2048)

        repeat(300) { iter ->
            val turns = List(rand.nextInt(0, 4)) {
                val role = ChatRole.entries[rand.nextInt(ChatRole.entries.size)]
                val count = if (rand.nextInt(3) == 0) rand.nextInt(0, 4) else 0
                val images = List(count) {
                    ImageAttachment(
                        mimeType = if (rand.nextInt(4) == 0) NASTY_TOKENS[rand.nextInt(NASTY_TOKENS.size)]
                        else listOf("image/jpeg", "image/png", "text/plain; charset=utf-8")
                            [rand.nextInt(3)],
                        base64Data = if (rand.nextBoolean()) rand.nextWeirdString(30) else big
                    )
                }
                ChatTurn(
                    role = role,
                    content = if (rand.nextInt(5) == 0) rand.nextWeirdString(60)
                    else rand.nextSafeUnicodeString(50) + rand.nextWeirdString(20),
                    images = images
                )
            }
            val purpose = BrainPurpose.entries[rand.nextInt(BrainPurpose.entries.size)]
            val approved = when (rand.nextInt(3)) {
                0 -> null
                1 -> VisionTarget.account(Any())
                else -> VisionTarget.from(BrainConfig("https://vision.invalid", "photo"))
            }
            val cfg = BrainConfig(
                endpoint = if (rand.nextBoolean()) "https://api.deepseek.com" else rand.nextWeirdString(30),
                model = if (rand.nextInt(4) == 0) rand.nextWeirdString(20)
                else listOf("deepseek-flash", "model-x", "  model-y  ")[rand.nextInt(3)],
                reasoningEffort = ReasoningEffort.entries[rand.nextInt(ReasoningEffort.entries.size)]
            )
            val request = BrainRequest(
                turns = turns,
                purpose = purpose,
                approvedVision = approved,
                homeText = rand.nextBoolean(),
                accountDream = rand.nextBoolean()
            )

            val payload = openAiPayload(request, cfg)
            val obj = Json.parseToJsonElement(payload).jsonObject
            val live = purpose == BrainPurpose.LIVE_VISION
            val flash = approved?.isDeepSeek == true

            assertEquals("iter=$iter model", cfg.model.trim(), obj.getValue("model").jsonPrimitive.content)
            assertTrue("iter=$iter stream must be true", obj.getValue("stream").jsonPrimitive.boolean)
            if (live) {
                assertEquals(256, obj.getValue("max_tokens").jsonPrimitive.int)
            } else {
                assertFalse("iter=$iter max_tokens only for LIVE_VISION", "max_tokens" in obj)
            }

            if (flash) {
                assertEquals(
                    "disabled",
                    obj.getValue("thinking").jsonObject.getValue("type").jsonPrimitive.content
                )
                assertFalse("iter=$iter thinking and reasoning_effort must be exclusive", "reasoning_effort" in obj)
            } else {
                assertFalse("iter=$iter thinking only for deepseek flash", "thinking" in obj)
                val shouldReason = purpose in eligibleReasoningPurposes &&
                    cfg.reasoningEffort != ReasoningEffort.DEFAULT
                if (shouldReason) {
                    assertEquals(
                        cfg.reasoningEffort.key,
                        obj.getValue("reasoning_effort").jsonPrimitive.content
                    )
                } else {
                    assertFalse("iter=$iter unexpected reasoning_effort", "reasoning_effort" in obj)
                }
            }

            val messages = obj.getValue("messages").jsonArray
            assertEquals("iter=$iter message count", turns.size, messages.size)
            turns.forEachIndexed { idx, turn ->
                val message = messages[idx].jsonObject
                assertEquals(
                    "iter=$iter idx=$idx role",
                    turn.role.name.lowercase(),
                    message.getValue("role").jsonPrimitive.content
                )
                if (turn.images.isEmpty()) {
                    assertEquals(
                        "iter=$iter idx=$idx content round-trip",
                        turn.content,
                        message.getValue("content").jsonPrimitive.content
                    )
                } else {
                    val blocks = message.getValue("content").jsonArray
                    assertEquals("iter=$iter idx=$idx block count", 1 + turn.images.size, blocks.size)
                    val first = blocks[0].jsonObject
                    assertEquals("text", first.getValue("type").jsonPrimitive.content)
                    assertEquals(turn.content, first.getValue("text").jsonPrimitive.content)
                    turn.images.forEachIndexed { j, image ->
                        val block = blocks[j + 1].jsonObject
                        assertEquals("image_url", block.getValue("type").jsonPrimitive.content)
                        val imageUrl = block.getValue("image_url").jsonObject
                        assertEquals(
                            "data:${image.mimeType};base64,${image.base64Data}",
                            imageUrl.getValue("url").jsonPrimitive.content
                        )
                        if (flash && live) {
                            assertEquals("low", imageUrl.getValue("detail").jsonPrimitive.content)
                        } else {
                            assertFalse("iter=$iter detail must be live+flash only", "detail" in imageUrl)
                        }
                    }
                }

                fun expectedSafeUtf16(s: String): String {
                    val sb = StringBuilder(s.length)
                    var k = 0
                    while (k < s.length) {
                        val c = s[k]
                        if (c.isHighSurrogate()) {
                            if (k + 1 < s.length && s[k + 1].isLowSurrogate()) {
                                sb.append(c).append(s[k + 1])
                                k += 2
                                continue
                            }
                            sb.append('\uFFFD')
                        } else if (c.isLowSurrogate()) {
                            sb.append('\uFFFD')
                        } else {
                            sb.append(c)
                        }
                        k++
                    }
                    return sb.toString()
                }
                val anthropic = anthropicImageContent(turn).jsonArray
                assertEquals("iter=$iter idx=$idx anthropic block count", turn.images.size + 1, anthropic.size)
                turn.images.forEachIndexed { j, image ->
                    val block = anthropic[j].jsonObject
                    assertEquals("image", block.getValue("type").jsonPrimitive.content)
                    val source = block.getValue("source").jsonObject
                    assertEquals("base64", source.getValue("type").jsonPrimitive.content)
                    assertEquals(expectedSafeUtf16(image.mimeType), source.getValue("media_type").jsonPrimitive.content)
                    assertEquals(expectedSafeUtf16(image.base64Data), source.getValue("data").jsonPrimitive.content)
                }
                val last = anthropic.last().jsonObject
                assertEquals("text", last.getValue("type").jsonPrimitive.content)
                assertEquals(expectedSafeUtf16(turn.content), last.getValue("text").jsonPrimitive.content)
            }
        }
    }

    // ---------------------------------------------------------------------
    // 8. WhaleMemory save/load limit, trim, concurrency guard and persistence
    // ---------------------------------------------------------------------

    @Test
    fun fuzzWhaleMemory_saveContractTrimLimitAndRoundTrip() = runTest {
        val dir = Files.createTempDirectory("fuzz_t09_whale").toFile()
        try {
            val store = JsonStore(dir)
            val memory = WhaleMemory(store)
            val rand = Random(BASE_SEED + 8)
            assertEquals("", memory.text.value)

            repeat(220) { iter ->
                val current = memory.text.value
                val expected = if (rand.nextInt(6) == 0) "stale-${rand.nextInt(1000)}" else current
                val value = when (rand.nextInt(8)) {
                    0 -> " ".repeat(rand.nextInt(0, 700)) + "note" + " ".repeat(rand.nextInt(0, 100))
                    1 -> rand.nextSafeUnicodeString(900)
                    2 -> " ".repeat(700) + "ok"
                    3 -> "n".repeat(WhaleMemory.LIMIT)
                    4 -> "n".repeat(WhaleMemory.LIMIT + 1)
                    5 -> (if (rand.nextBoolean()) "\u3000" else "\t") +
                        rand.nextSafeUnicodeString(50) + "\n"
                    else -> rand.nextSafeUnicodeString(120)
                }
                val next = value.trim()
                val shouldAccept = expected == current && next.length <= WhaleMemory.LIMIT
                val accepted = memory.save(expected, value)
                assertEquals(
                    "iter=$iter expectedMatches=${expected == current} currentLen=${current.length} valueLen=${value.length} trimmedLen=${next.length}",
                    shouldAccept,
                    accepted
                )
                if (shouldAccept) {
                    assertEquals(next, memory.text.value)
                    assertTrue(memory.text.value.length <= WhaleMemory.LIMIT)
                    assertEquals(next, WhaleMemory(store).text.value)
                } else {
                    assertEquals("iter=$iter rejected save mutated state", current, memory.text.value)
                    assertEquals("iter=$iter rejected save mutated store", current, WhaleMemory(store).text.value)
                }

                val context = memory.context()
                if (memory.text.value.isBlank()) {
                    assertTrue("iter=$iter blank memory must have empty context", context.isEmpty())
                } else {
                    assertTrue(context.startsWith(WHALE_PREFIX))
                    assertTrue(context.endsWith(memory.text.value.take(WhaleMemory.LIMIT)))
                    assertTrue(context.length <= WHALE_PREFIX.length + WhaleMemory.LIMIT)
                }
            }

            val issues = mutableListOf<String>()
            val lone = "a\uD83Db"
            assertTrue(memory.save(memory.text.value, lone))
            assertEquals(lone, memory.text.value)
            val restoredLone = WhaleMemory(store).text.value
            if (restoredLone != lone) {
                issues.add(
                    "lone surrogate persistence drift: expectedCodes=${lone.map { it.code }} " +
                        "actualCodes=${restoredLone.map { it.code }}"
                )
            }

            assertTrue(memory.save(memory.text.value, ""))
            File(dir, "whale_memory.json").writeText("{\"text\":\"" + "a".repeat(2000) + "\"}")
            val oversized = WhaleMemory(store)
            if (oversized.text.value.length > WhaleMemory.LIMIT) {
                issues.add(
                    "constructor loaded oversized note without clamp: len=${oversized.text.value.length} LIMIT=${WhaleMemory.LIMIT}"
                )
            }

            assertTrue(issues.joinToString("\n"), issues.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }
}
