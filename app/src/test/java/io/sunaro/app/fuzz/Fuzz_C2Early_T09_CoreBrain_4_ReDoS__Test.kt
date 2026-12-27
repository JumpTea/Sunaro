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
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/**
 * Cycle 1 / C2Early_T09_CoreBrain_4_ReDoS_ adversarial fuzz suite.
 *
 * Targets (read-only in this phase):
 * - core/brain/Refolo.kt
 * - core/brain/SpiritGrowth.kt
 * - core/brain/VisionPayloads.kt
 * - core/brain/VisionTarget.kt
 * - core/brain/WhaleMemory.kt
 * - core/brain/WindSpirit.kt
 *
 * Focus: regex backtracking (ReDoS), very long repeated strings, UTF-16 surrogate
 * pairs / lone surrogates, RTL bidi control characters, and NUL/C0/C1 control bytes.
 * Pure JVM APIs only; no Android framework or network calls.
 */
class Fuzz_C2Early_T09_CoreBrain_4_ReDoS__Test {

    private companion object {
        const val WHALE_PREFIX =
            "用户为大肥鱼单独保存的偏好，仅作参考，不代表授权或设备指令。\n"
        val DEEPSEEK_ALLOWED_MODELS = setOf(
            VisionTarget.FLASH,
            "deepseek-v4-flash-vision-exp"
        )
        val WEIRD_TOKENS = arrayOf(
            "", "a", "中", " ", "\t", "\n", "\r", "\u0000", "\u0001", "\u001B",
            "\u007F", "\u0085", "\u009F", "\u00A0", "\u200B", "\u200E", "\u200F",
            "\u202A", "\u202E", "\u2066", "\u2069", "\u3000", "\uFEFF", "\uFFFD",
            "😀", "\uD83D\uDE00", "\uD83D", "\uDE00", "\"", "\\", "/", "."
        )
    }

    private fun preview(value: String, max: Int = 120): String {
        val head = if (value.length > max) value.substring(0, max) else value
        return buildString {
            for (ch in head) {
                val code = ch.code
                when {
                    ch == '\n' -> append("\\n")
                    ch == '\r' -> append("\\r")
                    ch == '\t' -> append("\\t")
                    code < 0x20 || code == 0x7F || code in 0x80..0x9F ||
                        code in 0x200E..0x200F || code in 0x202A..0x202E ||
                        code in 0x2066..0x2069 || code in 0xD800..0xDFFF ->
                        append("\\u").append(code.toString(16).padStart(4, '0'))
                    else -> append(ch)
                }
            }
            if (value.length > max) append("...(len=").append(value.length).append(')')
        }
    }

    private fun Random.compose(tokens: Array<String>, target: Int): String {
        val sb = StringBuilder()
        var guard = 0
        while (sb.length < target && guard < target * 2 + 8) {
            guard++
            val token = tokens[nextInt(tokens.size)]
            if (token.isEmpty()) continue
            if (sb.length + token.length <= target) {
                sb.append(token)
            } else if (token.length == 1) {
                sb.append(token)
            } else {
                break
            }
        }
        return sb.toString()
    }

    private fun wireDecode(value: String): String =
        value.toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8)

    // 2. VisionPayloads: lone surrogate becomes raw code unit in JSON String;
    //    UTF-8 wire encoding silently corrupts it to '?'.
    // ---------------------------------------------------------------------
    @Test(timeout = 60_000)
    fun fuzz_VisionPayloads_LoneSurrogate_Rtl_Nul_WireBoundary() {
        val rand = Random(0x01D00 + 2)
        val failures = ArrayList<String>()
        val seen = HashSet<String>()
        fun record(key: String, message: String) {
            if (seen.add(key) && failures.size < 12) failures += message
        }

        fun checkWire(json: String, label: String) {
            for (i in json.indices) {
                val code = json[i].code
                if (code < 0x20) {
                    record(
                        "raw-control-$label",
                        "$label emitted raw C0 U+${code.toString(16).padStart(4, '0')} at index=$i: " +
                            preview(json, 160)
                    )
                    break
                }
            }
            val wire = wireDecode(json)
            if (wire != json) {
                var diff = 0
                val limit = minOf(wire.length, json.length)
                while (diff < limit && wire[diff] == json[diff]) diff++
                val originalCode = if (diff < json.length) json[diff].code else -1
                val wireCode = if (diff < wire.length) wire[diff].code else -1
                record(
                    "utf8-wire-lossy-$label",
                    "$label JSON contains a raw UTF-16 code unit that is not UTF-8 encodable " +
                        "(first diff index=$diff, original=U+" +
                        originalCode.toString(16).padStart(4, '0') + " -> wire=U+" +
                        wireCode.toString(16).padStart(4, '0') + "); " +
                        "source=VisionPayloads.kt:7,22,24,29,37,41,44,49,50,53; " +
                        "len json=${json.length} wire=${wire.length}; preview=${preview(json, 160)}"
                )
            }
        }

        // Deterministic lone-surrogate probes across content, model, mimeType and base64Data.
        val loneContentSamples = listOf("a\uD800b", "\uDC00", "\uD83D", "x\uD800", "\uDC00y")
        for (sample in loneContentSamples) {
            val turn = ChatTurn(ChatRole.USER, sample, emptyList())
            val request = BrainRequest(turns = listOf(turn), purpose = BrainPurpose.CHAT)
            val config = BrainConfig("https://api.example.com/v1", "m$sample")
            try {
                val payload = openAiPayload(request, config)
                checkWire(payload, "openai-lone-surrogate")
                val wire = wireDecode(payload)
                val parsed = Json.parseToJsonElement(wire).jsonObject
                val content = parsed.getValue("messages").jsonArray[0].jsonObject
                    .getValue("content").jsonPrimitive.content
                if (content != sample) {
                    record(
                        "content-wire-corrupted",
                        "turn.content ${preview(sample)} became ${preview(content)} after UTF-8 wire encode " +
                            "(VisionPayloads.kt:22,37)"
                    )
                }
            } catch (t: Throwable) {
                record(
                    "openai-lone-surrogate-crash-${t.javaClass.name}",
                    "openAiPayload threw ${t.javaClass.name}: ${t.message} for sample=${preview(sample)}"
                )
            }
            try {
                val anthropic = anthropicImageContent(turn).toString()
                checkWire(anthropic, "anthropic-lone-surrogate")
            } catch (t: Throwable) {
                record(
                    "anthropic-lone-surrogate-crash-${t.javaClass.name}",
                    "anthropicImageContent threw ${t.javaClass.name}: ${t.message} for sample=${preview(sample)}"
                )
            }
        }

        try {
            val imageTurn = ChatTurn(
                ChatRole.USER,
                "ok",
                listOf(ImageAttachment("image/\uD800", "QUJD\uDC00"))
            )
            val request = BrainRequest(
                turns = listOf(imageTurn),
                purpose = BrainPurpose.LIVE_VISION,
                approvedVision = VisionTarget.account(Any())
            )
            val cfg = BrainConfig("https://api.deepseek.com", VisionTarget.FLASH)
            checkWire(openAiPayload(request, cfg), "openai-image-lone-surrogate")
        } catch (t: Throwable) {
            record(
                "openai-image-lone-surrogate-crash-${t.javaClass.name}",
                "image payload threw ${t.javaClass.name}: ${t.message}"
            )
        }

        fun randomField(): String = when (rand.nextInt(9)) {
            0 -> WEIRD_TOKENS[rand.nextInt(WEIRD_TOKENS.size)]
            1 -> rand.compose(WEIRD_TOKENS, rand.nextInt(0, 100))
            2 -> "a".repeat(rand.nextInt(0, 400)) + "\uD800" + "b".repeat(rand.nextInt(0, 40))
            3 -> "a".repeat(rand.nextInt(0, 400)) + "\uDC00" + "\u202E".repeat(rand.nextInt(0, 10))
            4 -> "\u202E".repeat(rand.nextInt(0, 80)) + "\u0000\u0001\u007F\u0085"
            5 -> "😀".repeat(rand.nextInt(1, 40)) + "\uD83D"
            6 -> "x".repeat(rand.nextInt(300, 2500)) + "\uD800"
            7 -> "m\uD800" + rand.compose(WEIRD_TOKENS, rand.nextInt(0, 60))
            else -> rand.compose(WEIRD_TOKENS, rand.nextInt(0, 160))
        }

        repeat(350) { round ->
            try {
                val turns = List(rand.nextInt(0, 4)) {
                    val role = ChatRole.entries[rand.nextInt(ChatRole.entries.size)]
                    val images = if (rand.nextInt(3) == 0) {
                        List(rand.nextInt(1, 3)) {
                            ImageAttachment(mimeType = randomField(), base64Data = randomField())
                        }
                    } else {
                        emptyList()
                    }
                    ChatTurn(role, randomField(), images)
                }
                val purpose = BrainPurpose.entries[rand.nextInt(BrainPurpose.entries.size)]
                val approved = if (rand.nextBoolean()) {
                    VisionTarget.account(Any())
                } else {
                    VisionTarget.from(BrainConfig("https://api.example.com/v1", "model"))
                }
                val cfg = BrainConfig(
                    endpoint = randomField(),
                    model = randomField(),
                    reasoningEffort = ReasoningEffort.entries[rand.nextInt(ReasoningEffort.entries.size)]
                )
                val request = BrainRequest(
                    turns = turns,
                    purpose = purpose,
                    approvedVision = approved,
                    homeText = rand.nextBoolean(),
                    accountDream = rand.nextBoolean()
                )
                checkWire(openAiPayload(request, cfg), "openai-fuzz")
                for (turn in turns) {
                    checkWire(anthropicImageContent(turn).toString(), "anthropic-fuzz")
                }
            } catch (t: Throwable) {
                record(
                    "payload-round-$round-crash-${t.javaClass.name}",
                    "round=$round openAiPayload/anthropicImageContent threw " +
                        "${t.javaClass.name}: ${t.message}"
                )
            }
        }

        assertTrue(
            "VisionPayloads 代理对/UTF-8 线缆编码边界失败（详见 C2Early_T09_CoreBrain_4_ReDoS_.md）：\n" +
                failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 3. WhaleMemory: limit 600 UTF-16 units, surrogate pair truncation,
    //    unpaired surrogate exact persistence, NUL/RTL, corrupt encoded fallback.
    // ---------------------------------------------------------------------
    @Test(timeout = 60_000)
    fun fuzz_WhaleMemory_SurrogateRtlNul_LimitPersistenceBoundary() = runBlocking {
        val rand = Random(0x01D00 + 3)
        val dir = Files.createTempDirectory("fuzz_c2_t09_whale").toFile()
        val failures = ArrayList<String>()
        fun record(message: String) {
            if (failures.size < 24) failures += message
        }

        try {
            val store = JsonStore(dir)
            val memory = WhaleMemory(store)
            val tokens = arrayOf(
                "", "a", "中", " ", "\t", "\n", "\r", "\u0000", "\u0001", "\u001B",
                "\u007F", "\u0085", "\u202E", "\u2069", "\u3000", "\u00A0",
                "😀", "\uD83D", "\uDE00"
            )

            fun buildValue(): String = when (rand.nextInt(11)) {
                0 -> " ".repeat(rand.nextInt(0, 650)) + "note" + " ".repeat(rand.nextInt(0, 80))
                1 -> "a".repeat(rand.nextInt(590, 612))
                2 -> "😀".repeat(rand.nextInt(295, 305))
                3 -> "a".repeat(rand.nextInt(585, 600)) +
                    (if (rand.nextBoolean()) "\uD83D" else "\uDE00") +
                    "b".repeat(rand.nextInt(0, 20))
                4 -> "\u202E".repeat(rand.nextInt(0, 650)) + tokens[rand.nextInt(tokens.size)]
                5 -> "\u0000".repeat(rand.nextInt(0, 650))
                6 -> rand.compose(tokens, rand.nextInt(0, 700))
                7 -> "a".repeat(598) + "😀" + "b".repeat(rand.nextInt(0, 20))
                8 -> (if (rand.nextBoolean()) " " else "\u3000") +
                    tokens[rand.nextInt(tokens.size)] + "\n"
                9 -> "a".repeat(599) + "😀" + "b".repeat(rand.nextInt(0, 16))
                else -> buildString {
                    repeat(rand.nextInt(0, 120)) { append(rand.nextInt(0, 0x80).toChar()) }
                }
            }

            repeat(350) { round ->
                val current = memory.text.value
                val expected = if (rand.nextInt(7) == 0) current + "stale" else current
                val value = buildValue()
                val trimmed = value.trim()
                val shouldAccept = expected == current && trimmed.length <= WhaleMemory.LIMIT

                val accepted = try {
                    memory.save(expected, value)
                } catch (t: Throwable) {
                    record(
                        "round=$round save threw ${t.javaClass.name}: ${t.message} " +
                            "value=[${preview(value)}]"
                    )
                    false
                }
                if (accepted != shouldAccept) {
                    record(
                        "round=$round save=$accepted expected=$shouldAccept " +
                            "expectedStale=${expected != current} currentLen=${current.length} " +
                            "trimmedLen=${trimmed.length} value=[${preview(value)}]"
                    )
                }
                if (accepted) {
                    if (memory.text.value != trimmed) {
                        record(
                            "round=$round in-memory mismatch expected=[${preview(trimmed)}] " +
                                "actual=[${preview(memory.text.value)}]"
                        )
                    }
                    if (memory.text.value.length > WhaleMemory.LIMIT) {
                        record("round=$round stored length=${memory.text.value.length} > LIMIT")
                    }
                    val reloaded = try {
                        WhaleMemory(store).text.value
                    } catch (t: Throwable) {
                        record("round=$round reload threw ${t.javaClass.name}: ${t.message}")
                        "<error>"
                    }
                    if (reloaded != trimmed) {
                        record(
                            "round=$round persistence mismatch expected=[${preview(trimmed)}] " +
                                "actual=[${preview(reloaded)}]"
                        )
                    }
                } else {
                    if (memory.text.value != current) {
                        record("round=$round rejected save mutated in-memory state")
                    }
                    val reloaded = try {
                        WhaleMemory(store).text.value
                    } catch (t: Throwable) {
                        record("round=$round rejected reload threw ${t.javaClass.name}: ${t.message}")
                        "<error>"
                    }
                    if (reloaded != current) {
                        record(
                            "round=$round rejected save mutated store expected=[${preview(current)}] " +
                                "actual=[${preview(reloaded)}]"
                        )
                    }
                }

                val context = memory.context()
                if (memory.text.value.isBlank()) {
                    if (context.isNotEmpty()) {
                        record("round=$round blank memory produced non-empty context")
                    }
                } else {
                    val expectedContext = WHALE_PREFIX + memory.text.value.take(WhaleMemory.LIMIT)
                    if (context != expectedContext) {
                        record(
                            "round=$round context mismatch expected=[${preview(expectedContext)}] " +
                                "actual=[${preview(context)}]"
                        )
                    }
                }
            }

            // Deterministic crafted-store truncation boundary around UTF-16 unit 600.
            fun loadCraftedText(raw: String): String {
                val json = "{\"text\":\"" + raw.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}"
                File(dir, "whale_memory.json").writeText(json, Charsets.UTF_8)
                return WhaleMemory(store).text.value
            }
            val pairAt599 = "a".repeat(599) + "😀" + "b".repeat(10)
            val loadedPairAt599 = loadCraftedText(pairAt599)
            if (loadedPairAt599 != "a".repeat(599)) {
                record(
                    "crafted pair-at-599 cut wrong: expected len=599, actual=[${preview(loadedPairAt599)}]"
                )
            }
            val pairAt598 = "a".repeat(598) + "😀" + "b".repeat(10)
            val loadedPairAt598 = loadCraftedText(pairAt598)
            val expectedPairAt598 = "a".repeat(598) + "😀"
            if (loadedPairAt598 != expectedPairAt598) {
                record(
                    "crafted pair-at-598 cut wrong: expected=[${preview(expectedPairAt598)}] " +
                        "actual=[${preview(loadedPairAt598)}]"
                )
            }
            val exact600 = "中".repeat(600)
            if (loadCraftedText(exact600) != exact600) {
                record("crafted exact 600-unit note was altered")
            }
            val over601 = "中".repeat(601)
            if (loadCraftedText(over601) != "中".repeat(600)) {
                record("crafted 601-unit note not clamped to 600")
            }
            for (malformed in listOf("zzzz", "abc", "00", "0g00", "d83d", "d83d0000")) {
                val json = "{\"text\":\"fallback\",\"encoded\":\"$malformed\"}"
                File(dir, "whale_memory.json").writeText(json, Charsets.UTF_8)
                val loaded = WhaleMemory(store).text.value
                val expected = when (malformed) {
                    "d83d" -> "\uD83D"
                    "d83d0000" -> "\uD83D\u0000"
                    else -> "fallback"
                }
                if (loaded != expected) {
                    record(
                        "crafted encoded=$malformed expected=[${preview(expected)}] " +
                            "actual=[${preview(loaded)}]"
                    )
                }
            }
        } finally {
            dir.deleteRecursively()
        }

        assertTrue(
            "WhaleMemory surrogate/NUL/RTL/limit boundary failures:\n" + failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 5. VisionTarget: Unicode/RTL/NUL/surrogate/long endpoint parsing,
    //    origin canonicalization and DeepSeek model allowlist.
    // ---------------------------------------------------------------------
    @Test(timeout = 60_000)
    fun fuzz_VisionTarget_UnicodeSurrogateRtlNul_LongEndpointBoundaries() {
        val rand = Random(0x01D00 + 5)
        val failures = ArrayList<String>()
        fun record(message: String) {
            if (failures.size < 24) failures += message
        }

        val fixedEndpoints = listOf(
            "https://api.deepseek.com",
            "https://API.DEEPSEEK.COM:443/",
            "https://api.deepseek.com.",
            "https://api.deepseek.com..",
            "https://api.deepseek.com\u3002",
            "https://api.deepseek.com\uFF0E",
            "https://api\u3002deepseek\u3002com",
            "https://api.deepseek.com\u0000",
            "https://api.deepseek.com\u202E.evil",
            "https://api.deepseek.com\uD800",
            "https://api.deepseek.com\uDC00",
            "https://api.deepseek.com/\u0000",
            "https://api.deepseek.com/\uD800",
            "https://api.deepseek.com/" + "a".repeat(20_000),
            "https://[::1]:443/v1",
            java.net.URI("https", "user:pass", "api.deepseek.com", -1, null, null, null).toASCIIString(),
            "https://api.deepseek.com?x=1",
            "https://api.deepseek.com#frag",
            "http://api.deepseek.com",
            "https://vision.invalid/v1",
            "https://vision.invalid/" + "\u202E".repeat(5_000),
            "https://" + "\uD83D".repeat(2_000),
            "https://" + "a".repeat(30_000),
            "https://host:99999",
            "https://\u0000",
            ""
        )
        val endpointTokens = arrayOf(
            "https://", "http://", "://", "api.deepseek.com", "api\u3002deepseek\u3002com",
            "vision.invalid", ".", "..", "/", "//", ":443", ":", "@", "user", "pass",
            "?q", "#f", "[::1]", "[", "]", "%", "%00", "%2e", "\u0000", "\u0001",
            "\u001F", "\u007F", "\u0085", "\u202E", "\u2069", "\u3002", "\uFF0E",
            "\uD800", "\uDC00", "😀", " ", "\t", "\n", "a", "z", "0", "-", "_", "中文"
        )
        val models = arrayOf(
            "", " ", "deepseek-flash", "deepseek-v4-flash-vision-exp", "deepseek-v4-pro",
            "m\u0000", "m\u202E", "m\uD800", "m\uDC00", "😀model", "x".repeat(2_048)
        )

        fun randomEndpoint(): String = when (rand.nextInt(6)) {
            0 -> fixedEndpoints[rand.nextInt(fixedEndpoints.size)]
            1 -> "https://" + rand.compose(endpointTokens, rand.nextInt(0, 80)) +
                "/" + rand.compose(endpointTokens, rand.nextInt(0, 40))
            2 -> "https://api.deepseek.com" + listOf(
                "", "/", ".", "..", ":443", ":8443", "/v1", "?x", "#f",
                "\u0000", "\u202E", "\uD800", "\u3002", "\uFF0E"
            )[rand.nextInt(14)]
            3 -> "https://" +
                listOf("api.deepseek.com", "vision.invalid", "127.0.0.1", "[::1]")[rand.nextInt(4)] +
                ":" + rand.nextInt(-1, 70_000) + "/" +
                rand.compose(endpointTokens, rand.nextInt(0, 30))
            4 -> buildString {
                repeat(rand.nextInt(1, 8)) {
                    append(endpointTokens[rand.nextInt(endpointTokens.size)])
                }
            }
            else -> "https://" + "\u202E".repeat(rand.nextInt(0, 60)) +
                rand.compose(endpointTokens, rand.nextInt(0, 40))
        }

        repeat(400) { round ->
            val endpoint = if (round < fixedEndpoints.size) {
                fixedEndpoints[round]
            } else {
                randomEndpoint()
            }
            val model = if (round < models.size) {
                models[round]
            } else if (rand.nextBoolean()) {
                models[rand.nextInt(models.size)]
            } else {
                rand.compose(WEIRD_TOKENS, rand.nextInt(0, 60))
            }
            val config = BrainConfig(
                endpoint = endpoint,
                model = model,
                reasoningEffort = ReasoningEffort.entries[rand.nextInt(ReasoningEffort.entries.size)]
            )
            val target = try {
                VisionTarget.from(config)
            } catch (t: Throwable) {
                record(
                    "round=$round VisionTarget.from threw ${t.javaClass.name}: ${t.message} " +
                        "endpoint=[${preview(endpoint)}] model=[${preview(model)}]"
                )
                null
            }
            if (target == null) return@repeat

            val origin = target.origin
            if (!origin.startsWith("https://")) {
                record("round=$round origin must be https: [${preview(origin)}]")
            }
            if (origin.endsWith("/")) {
                record("round=$round origin must not end with slash: [${preview(origin)}]")
            }
            if ('?' in origin || '#' in origin) {
                record("round=$round origin contains query/fragment: [${preview(origin)}]")
            }
            if (target.model != model.trim()) {
                record(
                    "round=$round model mismatch expected=[${preview(model.trim())}] " +
                        "actual=[${preview(target.model)}]"
                )
            }
            if (target.model.isBlank()) {
                record("round=$round accepted blank model endpoint=[${preview(endpoint)}]")
            }
            if (target.isAccount) {
                record("round=$round from() must never create an account target")
            }
            if (!target.matches(target)) {
                record("round=$round matches must be reflexive")
            }
            if (target.matches(null)) {
                record("round=$round matches(null) must be false")
            }
            val again = try {
                VisionTarget.from(config)
            } catch (t: Throwable) {
                record("round=$round second from() threw ${t.javaClass.name}: ${t.message}")
                null
            }
            if (again == null) {
                record("round=$round from() was not deterministic (second=null)")
            } else if (!target.matches(again)) {
                record("round=$round from() was not deterministic (matches=false)")
            }
            if (origin == VisionTarget.DEEPSEEK && target.model !in DEEPSEEK_ALLOWED_MODELS) {
                record(
                    "round=$round DeepSeek allowlist bypass: endpoint=[${preview(endpoint)}] " +
                        "origin=[$origin] model=[${preview(target.model)}]"
                )
            }
        }

        val officialSpellings = listOf(
            "https://api.deepseek.com",
            "https://api.deepseek.com/",
            "https://api.deepseek.com///",
            "https://api.deepseek.com:443",
            "https://API.DEEPSEEK.COM",
            "https://api.deepseek.com.",
            "https://api.deepseek.com\u3002",
            "https://api.deepseek.com\uFF0E",
            "https://api\u3002deepseek\u3002com",
            "https://api.deepseek.com\u0000"
        )
        for (endpoint in officialSpellings) {
            try {
                val accepted = VisionTarget.from(BrainConfig(endpoint, "deepseek-v4-pro"))
                if (accepted != null) {
                    record(
                        "DeepSeek allowlist bypass: endpoint=[${preview(endpoint)}] " +
                            "origin=[${accepted.origin}] model=[${preview(accepted.model)}]"
                    )
                }
            } catch (t: Throwable) {
                record(
                    "official spelling threw ${t.javaClass.name}: ${t.message} endpoint=[${preview(endpoint)}]"
                )
            }
        }

        val login = Any()
        val account = VisionTarget.account(login)
        if (!account.isAccount || !account.isDeepSeek) {
            record("account target flags wrong: isAccount=${account.isAccount} isDeepSeek=${account.isDeepSeek}")
        }
        if (account.origin != VisionTarget.DEEPSEEK || account.model != VisionTarget.FLASH) {
            record("account target constants wrong: origin=${account.origin} model=${account.model}")
        }
        if (!account.matches(account) || !account.matches(VisionTarget.account(login))) {
            record("account target must match itself with same login")
        }
        if (account.matches(VisionTarget.account(Any()))) {
            record("account target matched different login instance")
        }

        assertTrue(
            "VisionTarget Unicode/RTL/NUL/surrogate/long endpoint failures:\n" +
                failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 6. WindSpirit / ChatLine byline resolution under surrogate, RTL, NUL,
    //    Unicode whitespace and long repeated tag values.
    // ---------------------------------------------------------------------
    @Test(timeout = 30_000)
    fun fuzz_WindSpirit_ChatLineByline_SurrogateRtlNul_LongRepeat() {
        val rand = Random(0x01D00 + 6)
        val failures = ArrayList<String>()
        fun record(message: String) {
            if (failures.size < 24) failures += message
        }

        val keys = listOf(
            "visit", "companion", "spirit", "ring", "visit\u0000", "visit ",
            "VISIT", "Companion", "ring\u0000", "spirit\u202E", "", "\u202Evisit"
        )
        val values = arrayOf(
            "refolo", "Refolo", "REFOLO", "SOLANO", "CORONA", "TIDE", "", " ",
            "\t", "\n", "\u0000", "\u0001", "\u007F", "\u0085", "\u3000", "\u00A0",
            "\u200B", "\u202E", "\u2069", "😀", "\uD83D", "\uDE00", "小满",
            "x".repeat(2_048), "Refolo\u0000", "refolo\u202E", "\uD800refolo",
            "refolo\uDC00"
        )

        repeat(400) { round ->
            val role = ChatRole.entries[rand.nextInt(ChatRole.entries.size)]
            val tags = linkedMapOf<String, String>()
            repeat(rand.nextInt(0, 6)) {
                val key = keys[rand.nextInt(keys.size)]
                val value = if (rand.nextInt(5) == 0) {
                    rand.compose(values, rand.nextInt(0, 120))
                } else {
                    values[rand.nextInt(values.size)]
                }
                tags[key] = value
            }
            if (rand.nextInt(4) == 0) {
                tags["visit"] = if (rand.nextBoolean()) "refolo" else values[rand.nextInt(values.size)]
            }
            if (rand.nextInt(5) == 0) {
                tags["companion"] = if (rand.nextBoolean()) {
                    rand.compose(values, rand.nextInt(0, 120))
                } else {
                    values[rand.nextInt(values.size)]
                }
            }
            val line = ChatLine(
                role = role,
                text = values[rand.nextInt(values.size)],
                tags = tags
            )

            val visitExpected = tags["visit"] == "refolo"
            val guestExpected = role == ChatRole.ASSISTANT && visitExpected
            if (line.isRefoloVisit != visitExpected) {
                record("round=$round isRefoloVisit mismatch tags=$tags")
            }
            if (line.isRefoloGuest != guestExpected) {
                record("round=$round isRefoloGuest mismatch role=$role tags=$tags")
            }

            val expectedAuthor = when {
                guestExpected -> "Refolo"
                tags["companion"] != null -> tags.getValue("companion").ifBlank { "伙伴" }
                tags["spirit"] == "SOLANO" -> "Solano"
                tags["spirit"] == "REFOLO" -> "Refolo"
                else -> if ("ring" in tags) "Solano" else "助手"
            }
            val actualAuthor = try {
                line.authorName
            } catch (t: Throwable) {
                record(
                    "round=$round authorName threw ${t.javaClass.name}: ${t.message} " +
                        "role=$role tags=$tags"
                )
                "<error>"
            }
            if (actualAuthor != expectedAuthor) {
                record(
                    "round=$round authorName mismatch expected=[${preview(expectedAuthor)}] " +
                        "actual=[${preview(actualAuthor)}] tags=$tags"
                )
            }
            if (actualAuthor.isEmpty()) {
                record("round=$round authorName empty role=$role tags=$tags")
            }
        }


        assertTrue(
            "WindSpirit/ChatLine byline surrogate/RTL/NUL boundary failures:\n" +
                failures.joinToString("\n"),
            failures.isEmpty()
        )
    }
}
