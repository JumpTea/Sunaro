// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.brain.AccountCredentials
import io.sunaro.app.core.brain.BrainChunk
import io.sunaro.app.core.brain.BrainConfig
import io.sunaro.app.core.brain.BrainRequest
import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.ChatTurn
import io.sunaro.app.core.brain.CompanionName
import io.sunaro.app.core.brain.ConversationEngine
import io.sunaro.app.core.brain.DeepSeekAccount
import io.sunaro.app.core.brain.DeepSeekBrowser
import io.sunaro.app.core.brain.DeepSeekChat
import io.sunaro.app.core.brain.DeepSeekSession
import io.sunaro.app.core.brain.HomePersona
import io.sunaro.app.core.brain.LoginState
import io.sunaro.app.core.brain.MimicBrain
import io.sunaro.app.core.brain.Ring
import io.sunaro.app.core.brain.contextText
import io.sunaro.app.core.brain.isTemporaryChat
import io.sunaro.app.core.brain.withName
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.session.SessionScope
import io.sunaro.app.core.session.SessionTitleGenerator
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.JsonStore
import java.nio.file.Files
import java.text.Normalizer
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Cycle 1 / C2Early_T07_CoreBrain_2 / ReDoS + ultra-long repeats + Unicode surrogate pairs +
 * RTL bidi controls + NUL/control-byte boundaries.
 *
 * Pure JVM only. Seeds are fixed as Random(0x01D00 + idx). No Android Framework, disk-backed
 * stores use temporary folders, and no network call is made.
 */
class Fuzz_C2Early_T07_CoreBrain_2_ReDoS__Test {

    private class FakeCredentials(
        var stored: String?,
        var clearOk: Boolean = true
    ) : AccountCredentials {
        var writes = 0
        override fun read(): String? = stored
        override fun save(value: String): Boolean {
            writes++
            stored = value
            return true
        }
        override fun clear(): Boolean {
            if (clearOk) stored = null
            return clearOk
        }
    }

    private fun Random.mutatedText(bases: List<String>, maxLen: Int): String {
        val sb = StringBuilder(bases[nextInt(bases.size)])
        repeat(nextInt(1, 5)) {
            when (nextInt(8)) {
                0 -> if (sb.isNotEmpty()) sb.deleteCharAt(nextInt(sb.length))
                1 -> {
                    val pos = if (sb.isEmpty()) 0 else nextInt(sb.length + 1)
                    sb.insert(pos, nextInt(0, 0x10000).toChar())
                }
                2 -> sb.append(bases[nextInt(bases.size)])
                3 -> if (sb.isNotEmpty()) sb.setCharAt(nextInt(sb.length), nextInt(0, 0x10000).toChar())
                4 -> {
                    val cp = nextInt(0, 0x110000)
                    sb.append(if (cp in 0xD800..0xDFFF) '\uFFFD' else String(Character.toChars(cp)))
                }
                5 -> if (sb.length > 1) sb.setLength(nextInt(0, sb.length))
                6 -> if (sb.length < maxLen) sb.append(sb.toString())
                else -> sb.append(bases[nextInt(bases.size)])
            }
        }
        return if (sb.length > maxLen) sb.substring(0, maxLen) else sb.toString()
    }

    private fun preview(s: String): String = buildString {
        for (c in s.take(96)) {
            when {
                c == '\u0000' -> append("\\0")
                c.isISOControl() || c.isSurrogate() ->
                    append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> append(c)
            }
        }
        if (s.length > 96) append("…(len=${s.length})")
    }

    private fun jsonString(s: String): String = buildString(s.length + 16) {
        append('"')
        for (c in s) {
            when {
                c == '"' -> append("\\\"")
                c == '\\' -> append("\\\\")
                c == '\b' -> append("\\b")
                c == '\u000C' -> append("\\f")
                c == '\n' -> append("\\n")
                c == '\r' -> append("\\r")
                c == '\t' -> append("\\t")
                c.code < 0x20 || c.code == 0x7f || c.isSurrogate() -> {
                    append("\\u")
                    append(c.code.toString(16).padStart(4, '0'))
                }
                else -> append(c)
            }
        }
        append('"')
    }

    private fun hasLetterOrDigit(s: String): Boolean {
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (Character.isLetterOrDigit(cp)) return true
            i += Character.charCount(cp)
        }
        return false
    }

    private fun wellFormed(s: String): Boolean {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c.isHighSurrogate()) {
                if (i + 1 >= s.length || !s[i + 1].isLowSurrogate()) return false
                i += 2
            } else if (c.isLowSurrogate()) {
                return false
            } else {
                i++
            }
        }
        return true
    }

    private fun assertNoViolations(violations: List<String>) {
        if (violations.isNotEmpty()) {
            fail("Fuzz found ${violations.size} violation(s). First 8:\n" +
                violations.take(8).joinToString("\n"))
        }
    }

    @Test(timeout = 30_000L)
    fun companionNameReDoS_surrogateRtlNulBoundaryFuzz() {
        val random = Random(0x01D00 + 0)
        val violations = mutableListOf<String>()

        val corpus = listOf(
            "",
            " ",
            "\u0000",
            "\u0001\u0002\u001f\u007f",
            "\n\r\t",
            "小满",
            "Refolo",
            "refolo",
            "Ｒｅｆｏｌｏ",
            "  Refolio  ",
            "【伙伴名】",
            "【伙伴",
            "【",
            "a【伙伴名】b【伙伴名】",
            "😀",
            "\uD83D\uDE00",
            "\uD800",
            "\uDC00",
            "a\uD800b",
            "a\uDC00b",
            "שלום",
            "العربية",
            "\u202Eabc",
            "\u2066abc\u2069",
            "a".repeat(21),
            "a".repeat(4096)
        )
        val safeNames = listOf("", "小满", "Solano", "A·B", "x_y", "a.b'c-d e")

        // Bounded {1,20} regex must stay linear even on an ultra-long single-character run.
        val reDosProbe = "a".repeat(50000)
        val started = System.nanoTime()
        val acceptedProbe = try {
            CompanionName.valid(reDosProbe)
        } catch (t: Throwable) {
            violations.add("CompanionName.valid threw ${t.javaClass.name} on 50000-char run")
            false
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        if (acceptedProbe) violations.add("CompanionName.valid accepted a 50000-char run")
        if (elapsedMs > 3000L) {
            violations.add("CompanionName.valid ReDoS guard exceeded: ${elapsedMs}ms on 50000 chars")
        }

        repeat(450) { round ->
            val raw = random.mutatedText(corpus, maxLen = 512)

            val reserved = try {
                CompanionName.reserved(raw)
            } catch (t: Throwable) {
                violations.add("round=$round reserved threw ${t.javaClass.name} for ${preview(raw)}")
                false
            }
            val expectedReserved = Normalizer.normalize(raw.trim(), Normalizer.Form.NFKC)
                .equals("Refolo", ignoreCase = true)
            if (reserved != expectedReserved) {
                violations.add("round=$round reserved mismatch input=${preview(raw)}")
            }

            val accepted = try {
                CompanionName.valid(raw)
            } catch (t: Throwable) {
                violations.add("round=$round valid threw ${t.javaClass.name} for ${preview(raw)}")
                false
            }
            if (accepted) {
                if (reserved) violations.add("round=$round valid accepted reserved input=${preview(raw)}")
                if (raw.any {
                        it == '\u0000' || it.isISOControl() || it == '\u202E' || it == '\u2066' ||
                            it == '\u2069' || it == '/' || it == '\\'
                    }
                ) {
                    violations.add("round=$round valid accepted control/bidi/path input=${preview(raw)}")
                }
                if (raw.isNotEmpty() && !hasLetterOrDigit(raw)) {
                    violations.add("round=$round valid accepted name without letter/digit input=${preview(raw)}")
                }
            }

            val name = safeNames[round % safeNames.size]
            val text = random.mutatedText(corpus, maxLen = 512)
            val streaming = round % 2 == 0
            val rendered = try {
                CompanionName.render(text, name, streaming)
            } catch (t: Throwable) {
                violations.add("round=$round render threw ${t.javaClass.name} for ${preview(text)}")
                ""
            }
            if ('【' !in text) {
                if (rendered != text) {
                    violations.add("round=$round render changed token-free text=${preview(text)}")
                }
            } else if (!streaming) {
                val expected = text.replace(CompanionName.TOKEN, name.ifBlank { CompanionName.DEFAULT })
                if (rendered != expected) {
                    violations.add("round=$round render replace mismatch text=${preview(text)}")
                }
            }
        }

        // Deterministic partial-token / bidi / NUL checks.
        assertEquals("我是", CompanionName.render("我是【伙伴", "小满", streaming = true))
        assertEquals("我是小满", CompanionName.render("我是【伙伴名】", "小满", streaming = true))
        assertEquals("【提示】", CompanionName.render("【提示】", "小满", streaming = true))
        assertEquals("\u0000\u202E", CompanionName.render("\u0000\u202E", "小满"))

        // Unicode surrogate-pair boundary: regex counts code points, but isLetterOrDigit scans UTF-16 chars.
        val deseret = String(Character.toChars(0x10400)) // U+10400 DESERET CAPITAL LETTER LONG I (Lu)
        val cjkExtB = String(Character.toChars(0x20BB7)) // U+20BB7 CJK UNIFIED IDEOGRAPH-20BB7 (Lo)
        val mixed = "a" + deseret.repeat(19) // 20 code points, 39 UTF-16 code units
        val mixedValid = try {
            CompanionName.valid(mixed)
        } catch (t: Throwable) {
            violations.add("valid threw on mixed supplementary input: ${t.javaClass.name}")
            false
        }
        if (mixedValid && mixed.length > 20) {
            violations.add(
                "[P2] CompanionName.kt:35-38 accepts 'a' + 19 supplementary letters as 20 code points " +
                    "but length=${mixed.length} UTF-16 units (>20): ${preview(mixed)}"
            )
        }
        val soleCjkExtBValid = try {
            CompanionName.valid(cjkExtB)
        } catch (t: Throwable) {
            violations.add("valid threw on U+20BB7: ${t.javaClass.name}")
            false
        }
        if (!soleCjkExtBValid) {
            violations.add(
                "[P2] CompanionName.kt:35-38 rejects sole supplementary-plane letter U+20BB7 " +
                    "(regex \\p{L} matches, but Char.isLetterOrDigit() checks surrogate code units)"
            )
        }
        assertNoViolations(violations)
    }

    @Test(timeout = 30_000L)
    fun conversationAndPersonaSurrogateRtlNulBoundaryFuzz() {
        val random = Random(0x01D00 + 1)
        val violations = mutableListOf<String>()
        val dir = Files.createTempDirectory("sunaro_c2_conv_fuzz").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = JsonStore(dir)
            val sessions = SessionRepository(store)
            val meta = sessions.ensureActiveSession(SessionScope.MAIN, ConversationEngine.DEFAULT_GREETING)
            val seededLines = listOf(
                // high surrogate exactly at index 199: must be dropped with its low surrogate at 200.
                ChatLine(role = ChatRole.USER, text = "a".repeat(199) + "😀tail"),
                // surrogate pair straddling 198/199: must stay intact.
                ChatLine(role = ChatRole.ASSISTANT, text = "b".repeat(198) + "😀tail"),
                // RTL override + NUL + long repeat.
                ChatLine(role = ChatRole.USER, text = "\u202E" + "c".repeat(250) + "\u0000tail")
            )
            if (!sessions.saveLines(meta.id, SessionScope.MAIN, seededLines)) {
                violations.add("saveLines failed for seeded conversation")
            }
            val router = BrainRouter(MimicBrain(), MimicBrain())
            val engine = ConversationEngine(
                router = router,
                bus = SignalBus(),
                memory = MemoryStore(store),
                sessions = sessions,
                titleGenerator = SessionTitleGenerator(router, sessions),
                scope = scope
            )
            val id = engine.activeSessionId.value
            val context = try {
                engine.liveContext(id, "query")
            } catch (t: Throwable) {
                violations.add("liveContext threw ${t.javaClass.name}: ${t.message}")
                ""
            }
            if (context.isNotEmpty()) {
                if (!wellFormed(context)) {
                    violations.add("Conversation.kt:38-43 takeWellFormed left an unpaired surrogate in liveContext")
                }
                if (!context.contains("a".repeat(199))) {
                    violations.add("liveContext lost the 199-char prefix at surrogate cut")
                }
                if (!context.contains("😀")) {
                    violations.add("liveContext split the surrogate pair straddling index 198/199")
                }
            }

            val corpus = listOf(
                "",
                " ",
                "\u0000",
                "\u0001\u001f\u007f",
                "\n\r\t",
                "temporary-abc",
                "temporary-\u0000\u202E",
                "夜色刚好，" + ConversationEngine.DEFAULT_GREETING,
                ConversationEngine.DEFAULT_GREETING,
                "小满",
                "【伙伴名】",
                "【伙伴",
                "😀",
                "\uD800",
                "\uDC00",
                "\u202Eabc",
                "\u2066abc\u2069",
                "a".repeat(500)
            )

            repeat(380) { round ->
                val raw = random.mutatedText(corpus, maxLen = 768)

                val temporaryExpected = raw.startsWith("temporary-")
                if (raw.isTemporaryChat != temporaryExpected) {
                    violations.add("round=$round isTemporaryChat mismatch input=${preview(raw)}")
                }
                val greetingExpected = raw.removePrefix("夜色刚好，") == ConversationEngine.DEFAULT_GREETING
                if (ConversationEngine.isDefaultGreeting(raw) != greetingExpected) {
                    violations.add("round=$round isDefaultGreeting mismatch input=${preview(raw)}")
                }

                val name = listOf("", "小满", "Solano", "x" + String(Character.toChars(0x10400)))[round % 4]
                val line = ChatLine(
                    role = if (round % 2 == 0) ChatRole.USER else ChatRole.ASSISTANT,
                    text = raw,
                    tags = if (round % 3 == 0) mapOf("nameTemplate" to "stale", "k" to "v") else mapOf("k" to "v")
                )
                val with = try {
                    line.withName(raw, name, partial = round % 2 == 0)
                } catch (t: Throwable) {
                    violations.add("round=$round withName threw ${t.javaClass.name} for ${preview(raw)}")
                    line
                }
                val expectedVisible = CompanionName.render(raw, name, round % 2 == 0)
                if (with.text != expectedVisible) {
                    violations.add("round=$round withName text mismatch input=${preview(raw)}")
                }
                if (expectedVisible == raw) {
                    if ("nameTemplate" in with.tags) {
                        violations.add("round=$round withName kept stale nameTemplate")
                    }
                } else if (with.tags["nameTemplate"] != raw) {
                    violations.add("round=$round withName lost nameTemplate metadata")
                }
                if (with.contextText != (with.tags["nameTemplate"] ?: with.text)) {
                    violations.add("round=$round contextText invariant broken")
                }

                for (persona in HomePersona.entries) {
                    val signature = try {
                        persona.signature(raw)
                    } catch (t: Throwable) {
                        violations.add("round=$round ${persona.name}.signature threw ${t.javaClass.name}")
                        continue
                    }
                    val expectedSignature = when (persona) {
                        HomePersona.SOLANO -> if (raw.isBlank()) CompanionName.DEFAULT else raw
                        HomePersona.NATIVE -> "AI"
                        HomePersona.WHALE -> "大肥鱼"
                    }
                    if (signature != expectedSignature) {
                        violations.add("round=$round ${persona.name}.signature mismatch input=${preview(raw)}")
                    }
                    val prompt = try {
                        persona.prompt(Ring.CORONA, signature)
                    } catch (t: Throwable) {
                        violations.add("round=$round ${persona.name}.prompt threw ${t.javaClass.name}")
                        continue
                    }
                    if (prompt.isEmpty()) {
                        violations.add("round=$round ${persona.name}.prompt produced empty prompt")
                    }
                    if (persona == HomePersona.SOLANO) {
                        if (signature != CompanionName.DEFAULT && CompanionName.TOKEN !in prompt) {
                            violations.add("round=$round SOLANO prompt missing name token")
                        }
                        if (signature == CompanionName.DEFAULT && "Solano" !in prompt) {
                            violations.add("round=$round SOLANO default prompt missing Solano identity")
                        }
                    }
                }

                if (round % 4 == 0) {
                    val query = random.mutatedText(corpus, maxLen = 256)
                    val live = try {
                        engine.liveContext(id, query)
                    } catch (t: Throwable) {
                        violations.add("round=$round liveContext threw ${t.javaClass.name} for query=${preview(query)}")
                        ""
                    }
                    if (!wellFormed(live)) {
                        violations.add("round=$round liveContext query output contained unpaired surrogate")
                    }
                }
            }
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
        assertNoViolations(violations)
    }

    @Test(timeout = 30_000L)
    fun deepSeekAccountModelRegexReDoSStackFuzz() {
        val random = Random(0x01D00 + 2)
        val violations = mutableListOf<String>()
        val endpoint = DeepSeekAccount.ENDPOINT
        val officialSet = setOf(
            endpoint,
            "$endpoint/v1",
            "$endpoint/chat/completions",
            "$endpoint/v1/chat/completions"
        )
        val urlBases = listOf(
            endpoint,
            "$endpoint/",
            "$endpoint/v1/",
            " $endpoint ",
            "\u0000$endpoint",
            "http://api.deepseek.com",
            "https://api.deepseek.com.evil.com",
            "https://api.deepseek.com@evil.com",
            "https://api.deepseek.com:8443",
            "https://api.deepseek.com/v2",
            "$endpoint/" + "a".repeat(2048),
            "$endpoint" + "/".repeat(4096),
            "\u202E$endpoint",
            "\uD800$endpoint"
        )
        val modelBases = listOf(
            "deepseek-chat",
            "deepseek-reasoner",
            "deepseek-flash",
            "deepseek-v4-flash-vision-exp",
            "deepseek-",
            "deepseek--chat",
            "deepseek-a.",
            "deepseek-a-",
            "deepseek_chat",
            "DeepSeek-chat",
            "deepseek-chat\n",
            "deepseek-\u0000",
            "deepseek-\u202Echat",
            "deepseek-\uD800",
            "deepseek-猫",
            "deepseek-" + "a".repeat(2048)
        )

        val probeModel = "deepseek-" + "a.".repeat(20000) + "!"
        val probeOutcome = try {
            DeepSeekAccount.supportsWhale(BrainConfig(endpoint, probeModel))
            "returned"
        } catch (t: Throwable) {
            "threw:${t.javaClass.name}"
        }
        if (probeOutcome != "returned") {
            violations.add(
                "[P1] DeepSeekAccount.modelId regex in DeepSeekAccount.kt:15-16 $probeOutcome " +
                    "on \"deepseek-\" + \"a.\".repeat(20000) + \"!\" (len=${probeModel.length})"
            )
        }

        // Keep the adversarial probes explicit so any regression is reported precisely.
        val adversarial = listOf(
            "deepseek-" + "a.".repeat(20000) + "!",
            "deepseek-" + "a-".repeat(20000) + "!",
            "deepseek-" + "a.".repeat(20000) + "a",
            "deepseek-" + "a-".repeat(20000) + "a"
        )
        for (model in adversarial) {
            val started = System.nanoTime()
            try {
                DeepSeekAccount.supportsWhale(BrainConfig(endpoint, model))
                val ms = (System.nanoTime() - started) / 1_000_000L
                if (ms > 2000L) {
                    violations.add("supportsWhale slow: ${ms}ms for model length=${model.length}")
                }
            } catch (t: Throwable) {
                val ms = (System.nanoTime() - started) / 1_000_000L
                violations.add(
                    "[P1] DeepSeekAccount.kt:15-16 modelId regex threw ${t.javaClass.name} " +
                        "in ${ms}ms for model len=${model.length} prefix=${preview(model.take(64))} " +
                        "(e.g. \"deepseek-\" + \"a.\".repeat(20000) + \"!\")"
                )
            }
        }

        repeat(350) { round ->
            val url = if (round < urlBases.size) {
                urlBases[round]
            } else {
                random.mutatedText(urlBases, maxLen = 1024)
            }
            val official = try {
                DeepSeekAccount.official(url)
            } catch (t: Throwable) {
                violations.add("round=$round official threw ${t.javaClass.name} for ${preview(url)}")
                false
            }
            val expectedOfficial = url.trim().trimEnd('/') in officialSet
            if (official != expectedOfficial) {
                violations.add("round=$round official mismatch input=${preview(url)}")
            }

            val model = if (round < modelBases.size) {
                modelBases[round]
            } else {
                random.mutatedText(modelBases, maxLen = 512)
            }
            val whale = try {
                DeepSeekAccount.supportsWhale(BrainConfig(endpoint = endpoint, model = model))
            } catch (t: Throwable) {
                violations.add(
                    "round=$round supportsWhale threw ${t.javaClass.name} for model=${preview(model)}"
                )
                false
            }
            if (whale) {
                val regex = Regex("deepseek-[a-z0-9]+(?:[.-][a-z0-9]+)*")
                if (!regex.matches(model)) {
                    violations.add("round=$round supportsWhale accepted bad model=${preview(model)}")
                }
            }
        }
        assertNoViolations(violations)
    }

    @Test(timeout = 30_000L)
    fun deepSeekBrowserTokenDestinationUnicodeBoundaryFuzz() {
        val random = Random(0x01D00 + 3)
        val violations = mutableListOf<String>()

        val tokenCorpus = listOf(
            "",
            " ",
            "a",
            "!~\"\\",
            "a".repeat(8192),
            "a".repeat(8193),
            "a".repeat(20000),
            "\u0000",
            "\u007f",
            "a\nb",
            "a\u202Eb",
            "\u202Eabc",
            "\u2066abc\u2069",
            "\uD800",
            "\uDC00",
            "😀",
            "a b"
        )

        repeat(380) { round ->
            val token = when {
                round < tokenCorpus.size -> tokenCorpus[round]
                round % 5 == 0 -> {
                    val len = random.nextInt(8180, 8210)
                    buildString(len) {
                        repeat(len) { append(random.nextInt(33, 127).toChar()) }
                    }
                }
                round % 5 == 1 -> {
                    val len = random.nextInt(1, 9000)
                    buildString(len) {
                        repeat(len) { append(random.nextInt(0, 128).toChar()) }
                    }
                }
                else -> random.mutatedText(tokenCorpus, maxLen = 9000)
            }
            val valid = try {
                DeepSeekBrowser.validToken(token)
            } catch (t: Throwable) {
                violations.add("round=$round validToken threw ${t.javaClass.name} len=${token.length}")
                false
            }
            val expected = token.length in 1..8192 && token.all { it.code in 33..126 }
            if (valid != expected) {
                violations.add("round=$round validToken mismatch len=${token.length} input=${preview(token)}")
            }
        }

        val validUrl = "https://platform.deepseek.com/dsh/authorize"
        val urlBases = listOf(
            validUrl,
            "https://platform.deepseek.com:443/dsh/authorize",
            "https://platform.deepseek.com/dsh/authorize?state=abc",
            "https://platform.deepseek.com/dsh/authorize?",
            "https://platform.deepseek.com/dsh/authorize#frag",
            "http://platform.deepseek.com/dsh/authorize",
            "https://evil.com/dsh/authorize",
            "https://platform.deepseek.com.evil.com/dsh/authorize",
            "https://evil.com@platform.deepseek.com/dsh/authorize",
            java.net.URI("https", "user:pass", "platform.deepseek.com", -1, "/dsh/authorize", null, null).toASCIIString(),
            "https://platform.deepseek.com:8443/dsh/authorize",
            "https://platform.deepseek.com/dsh/authorized",
            "https://platform.deepseek.com/dsh/authorize/",
            "https://platform.deepseek.com/dsh/authorize\n",
            "https://platform.deepseek.com/dsh/authorize\u0000",
            "https://PLATFORM.deepseek.com/dsh/authorize",
            "https://platform.deepseek.com./dsh/authorize",
            "https://platform.deepseek.com/dsh/authorize\u202E",
            "\u202E" + validUrl,
            "https://platform.deepseek.com/\uD800/dsh/authorize",
            "https://127.0.0.1/dsh/authorize",
            "https://[::1]/dsh/authorize",
            "javascript:alert(1)",
            "",
            "a".repeat(4096)
        )

        val baseUrl = try {
            DeepSeekBrowser.destination(
                buildJsonObject { put("authorize_url", validUrl) },
                "authorize_url",
                "/dsh/authorize"
            )
        } catch (t: Throwable) {
            violations.add("destination rejected valid baseline URL: ${t.javaClass.name}")
            null
        }
        if (baseUrl == null) violations.add("destination returned null for valid baseline URL")

        repeat(380) { round ->
            val candidate = if (round < urlBases.size) {
                urlBases[round]
            } else {
                random.mutatedText(urlBases, maxLen = 2048)
            }
            val obj = buildJsonObject { put("authorize_url", candidate) }
            val url = try {
                DeepSeekBrowser.destination(obj, "authorize_url", "/dsh/authorize")
            } catch (_: Exception) {
                null
            } catch (t: Throwable) {
                violations.add(
                    "round=$round destination threw ${t.javaClass.name} for input=${preview(candidate)}"
                )
                null
            }
            if (url != null) {
                if (!url.isHttps) violations.add("round=$round accepted non-https input=${preview(candidate)}")
                if (url.host != "platform.deepseek.com") {
                    violations.add("round=$round accepted host=${url.host} input=${preview(candidate)}")
                }
                if (url.port != 443) violations.add("round=$round accepted port=${url.port}")
                if (url.username.isNotEmpty() || url.password.isNotEmpty()) {
                    violations.add("round=$round accepted userinfo input=${preview(candidate)}")
                }
                if (url.query != null) violations.add("round=$round accepted query input=${preview(candidate)}")
                if (url.fragment != null) violations.add("round=$round accepted fragment input=${preview(candidate)}")
                if (url.encodedPath != "/dsh/authorize") {
                    violations.add("round=$round accepted path=${url.encodedPath} input=${preview(candidate)}")
                }
            }
        }

        // Ultra-long repeated URL stress: must reject quickly via IllegalArgumentException, never Error.
        val longUrl = "https://platform.deepseek.com/" + "a".repeat(100000)
        val started = System.nanoTime()
        try {
            DeepSeekBrowser.destination(
                buildJsonObject { put("authorize_url", longUrl) },
                "authorize_url",
                "/dsh/authorize"
            )
            violations.add("destination accepted a 100000-char wrong path")
        } catch (_: IllegalArgumentException) {
            // expected
        } catch (t: Throwable) {
            violations.add("destination threw ${t.javaClass.name} on 100000-char URL")
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        if (elapsedMs > 3000L) {
            violations.add("destination ReDoS guard exceeded: ${elapsedMs}ms on 100000-char URL")
        }
        assertNoViolations(violations)
    }

    @Test(timeout = 30_000L)
    fun deepSeekChatSseCatalogUnicodeReDoSStackFuzz() {
        val random = Random(0x01D00 + 4)
        val violations = mutableListOf<String>()
        val samples = listOf(
            "",
            "hi",
            "中文😀",
            "\u0000",
            "\u0001\u001f\u007f",
            "\u202Eabc",
            "\u2066abc\u2069",
            "\uD800",
            "\uDC00",
            "a\uD800b",
            "a".repeat(8192),
            "【伙伴名】",
            "line1\nline2",
            "\"quoted\"\\"
        )

        assertEquals(
            BrainChunk.Token("😀\u0000\u202E"),
            DeepSeekChat.parseEvent(
                """{"type":"content_block_delta","delta":{"type":"text_delta","text":${jsonString("😀\u0000\u202E")}}}"""
            )
        )
        assertEquals(BrainChunk.Done, DeepSeekChat.parseEvent("""{"type":"message_stop"}"""))
        assertNull(DeepSeekChat.parseEvent(""))
        assertTrue(DeepSeekChat.supportsFlash("""{"data":[{"id":"deepseek-flash"}]}"""))
        assertFalse(DeepSeekChat.supportsFlash("""{"data":[{"id":"deepseek-flash","client_requirements":{"deepseek-harness":{}}}]}"""))

        val jsonBases = listOf(
            """{"type":"content_block_delta","delta":{"type":"text_delta","text":"x"}}""",
            """{"type":"message_stop"}""",
            """{"type":"error"}""",
            """{"data":[{"id":"deepseek-flash"}]}""",
            """{"data":[{"id":"deepseek-flash","client_requirements":null}]}""",
            """{"data":[]}""",
            """[]""",
            """{"type":"content_block_delta","delta":{"type":"text_delta","text":null}}"""
        )
        val punctuation = "{}[],:\"\\0123456789.eE+-truefalsnul \u0000\n\t\u202E\uD800"

        repeat(360) { round ->
            val text = if (round < samples.size) {
                samples[round]
            } else {
                random.mutatedText(samples, maxLen = 1024)
            }
            val raw = """{"type":"content_block_delta","delta":{"type":"text_delta","text":${jsonString(text)}}}"""
            val chunk = try {
                DeepSeekChat.parseEvent(raw)
            } catch (t: Throwable) {
                violations.add("round=$round parseEvent valid event threw ${t.javaClass.name}")
                null
            }
            if (chunk != BrainChunk.Token(text)) {
                violations.add(
                    "round=$round parseEvent token mismatch input=${preview(text)} actual=${chunk?.javaClass?.simpleName}"
                )
            }

            val malformed = if (round % 3 == 0) {
                val base = jsonBases[random.nextInt(jsonBases.size)]
                val sb = StringBuilder(base)
                repeat(random.nextInt(1, 4)) {
                    when (random.nextInt(3)) {
                        0 -> if (sb.isNotEmpty()) sb.deleteCharAt(random.nextInt(sb.length))
                        1 -> sb.insert(random.nextInt(sb.length + 1), punctuation[random.nextInt(punctuation.length)])
                        else -> if (sb.isNotEmpty()) {
                            sb.setCharAt(random.nextInt(sb.length), punctuation[random.nextInt(punctuation.length)])
                        }
                    }
                }
                sb.toString().take(2048)
            } else {
                random.mutatedText(jsonBases + raw, maxLen = 2048)
            }
            try {
                DeepSeekChat.parseEvent(malformed)
            } catch (t: Throwable) {
                violations.add(
                    "round=$round parseEvent malformed threw ${t.javaClass.name} for ${preview(malformed)}"
                )
            }
            try {
                DeepSeekChat.supportsFlash(malformed)
            } catch (t: Throwable) {
                violations.add(
                    "round=$round supportsFlash threw ${t.javaClass.name} for ${preview(malformed)}"
                )
            }

            if (round % 3 == 0) {
                val userText = random.mutatedText(samples, maxLen = 512)
                val request = BrainRequest(
                    turns = listOf(
                        ChatTurn(ChatRole.SYSTEM, "sys\u0000\u202E\uD800"),
                        ChatTurn(ChatRole.USER, userText)
                    ),
                    homeText = true
                )
                val output = try {
                    DeepSeekChat.messages(request)
                } catch (t: Throwable) {
                    violations.add("round=$round messages threw ${t.javaClass.name} input=${preview(userText)}")
                    null
                }
                if (output != null) {
                    val parsed = try {
                        CoreJson.parseToJsonElement(output).jsonObject
                    } catch (t: Throwable) {
                        violations.add("round=$round messages output invalid JSON (${t.javaClass.name})")
                        null
                    }
                    if (parsed != null) {
                        val messages = parsed["messages"]?.jsonArray
                        if (messages == null || messages.size != 1) {
                            violations.add("round=$round messages array shape mismatch")
                        } else {
                            val content = messages[0].jsonObject["content"]?.jsonPrimitive?.content
                            if (content != userText) {
                                violations.add(
                                    "round=$round messages content roundtrip mismatch input=${preview(userText)}"
                                )
                            }
                        }
                    }
                }
            }
        }

        // Deep nesting / repeated bracket stress must not escape as Throwable from either API.
        val deepArray = "[".repeat(1024) + "]".repeat(1024)
        try {
            assertFalse(DeepSeekChat.supportsFlash(deepArray))
        } catch (t: Throwable) {
            violations.add("supportsFlash threw ${t.javaClass.name} on deep array")
        }
        try {
            DeepSeekChat.parseEvent(deepArray)
        } catch (t: Throwable) {
            violations.add("parseEvent threw ${t.javaClass.name} on deep array")
        }
        assertNoViolations(violations)
    }

    @Test(timeout = 30_000L)
    fun deepSeekSessionGrantSurrogateRtlNulBoundaryFuzz() {
        val random = Random(0x01D00 + 5)
        val violations = mutableListOf<String>()
        val tokenCorpus = listOf(
            null,
            "",
            " ",
            "a",
            "sample_grant",
            "a".repeat(8192),
            "a".repeat(8193),
            "a".repeat(20000),
            "a\nb",
            "a\u0000b",
            "a\u202Eb",
            "\u202Eabc",
            "a\uD800b",
            "a\uDC00b",
            "😀",
            "é"
        )

        repeat(420) { round ->
            val stored: String? = when {
                round < tokenCorpus.size -> tokenCorpus[round]
                round % 6 == 0 -> null
                round % 6 == 1 -> {
                    val len = random.nextInt(1, 9000)
                    buildString(len) { repeat(len) { append(random.nextInt(0, 128).toChar()) } }
                }
                round % 6 == 2 -> "a".repeat(random.nextInt(8180, 8210))
                round % 6 == 3 -> {
                    val len = random.nextInt(1, 8193)
                    buildString(len) { repeat(len) { append(random.nextInt(33, 127).toChar()) } }
                }
                else -> random.mutatedText(tokenCorpus.filterNotNull(), maxLen = 9000)
            }
            val credentials = FakeCredentials(stored)
            var resets = 0
            var cancels = 0
            val session = try {
                DeepSeekSession(credentials, { resets++ }, { cancels++ })
            } catch (t: Throwable) {
                violations.add("round=$round DeepSeekSession ctor threw ${t.javaClass.name}")
                null
            }
            if (session == null) return@repeat

            val expectedSigned = stored != null && DeepSeekBrowser.validToken(stored)
            if (session.signedIn.value != expectedSigned) {
                violations.add(
                    "round=$round signedIn mismatch stored=${preview(stored ?: "<null>")} expected=$expectedSigned"
                )
            }
            val generation = session.generation
            val current = try {
                session.current(generation)
            } catch (t: Throwable) {
                violations.add("round=$round current threw ${t.javaClass.name}")
                null
            }
            if (expectedSigned) {
                if (current != stored) {
                    violations.add("round=$round current mismatch for signed-in token len=${stored?.length}")
                }
            } else if (current != null) {
                violations.add("round=$round current returned value while signed out")
            }
            if (session.current(Any()) != null) {
                violations.add("round=$round current accepted wrong generation")
            }

            when (round % 5) {
                0 -> {
                    session.cancel()
                    if (session.signedIn.value != expectedSigned) {
                        violations.add("round=$round idle cancel changed signedIn")
                    }
                }
                1 -> {
                    session.expire(Any())
                    if (session.signedIn.value != expectedSigned) {
                        violations.add("round=$round stale expire changed signedIn")
                    }
                }
                else -> {
                    session.expire(generation)
                    if (expectedSigned) {
                        if (session.signedIn.value) violations.add("round=$round expire kept signedIn")
                        if (session.current(generation) != null) {
                            violations.add("round=$round expire kept current token")
                        }
                        if (session.state.value != LoginState.EXPIRED) {
                            violations.add("round=$round expire state=${session.state.value}")
                        }
                        if (credentials.stored != null) {
                            violations.add("round=$round expire did not clear credential")
                        }
                        if (resets != 1 || cancels != 1) {
                            violations.add("round=$round expire hooks resets=$resets cancels=$cancels")
                        }
                    } else if (session.signedIn.value || session.state.value != LoginState.IDLE) {
                        violations.add("round=$round signed-out expire mutated state=${session.state.value}")
                    }
                }
            }
        }

        // Invalid stored credential with clear failure remains signed out; expire is a no-op.
        val clearFail = FakeCredentials("a\u0000\u202E\uD800", clearOk = false)
        val clearSession = DeepSeekSession(clearFail, {}, {})
        assertFalse(clearSession.signedIn.value)
        clearSession.expire(clearSession.generation)
        assertEquals(LoginState.IDLE, clearSession.state.value)

        // Valid grant with RTL/NUL must never pass validation.
        val badGrant = FakeCredentials("\u202E" + "a".repeat(8192))
        val badSession = DeepSeekSession(badGrant, {}, {})
        assertFalse(badSession.signedIn.value)
        assertNull(badSession.current(badSession.generation))

        assertNoViolations(violations)
    }
}
