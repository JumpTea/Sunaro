// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.brain.AccountCredentials
import io.sunaro.app.core.brain.BrainChunk
import io.sunaro.app.core.brain.BrainConfig
import io.sunaro.app.core.brain.BrainPurpose
import io.sunaro.app.core.brain.BrainRequest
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
import io.sunaro.app.core.brain.ImageAttachment
import io.sunaro.app.core.brain.LoginState
import io.sunaro.app.core.brain.Ring
import io.sunaro.app.core.brain.contextText
import io.sunaro.app.core.brain.isTemporaryChat
import io.sunaro.app.core.brain.withName
import io.sunaro.app.core.store.CoreJson
import java.text.Normalizer
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.random.Random

/**
 * T07_CoreBrain_2 fuzz suite: LLM routing/auth gates, SSE/catalog parsers,
 * companion-name rendering, account session state machine and persona helpers.
 *
 * All inputs are deterministic (fixed seed) and pure JVM; no Android Framework
 * objects are instantiated.
 */
class Fuzz_T07_CoreBrain_2_Test {

    private val edgeTexts = listOf(
        "",
        " ",
        "\u0000",
        "\u0001\u0002\u001f\u007f",
        "\n\r\t",
        "小满",
        "Ｒｅｆｏｌｏ",
        "Refolo",
        "refolo",
        "  Refolio  ",
        "【伙伴名】",
        "【伙伴",
        "【",
        "a【伙伴名】b【伙伴名】",
        "👨‍👩‍👧‍👦",
        "\uD83D\uDE00",
        "\uD800",
        "\uDC00",
        "שלום",
        "العربية",
        "\u202Eabc",
        "../..",
        "..\\..",
        "/etc/passwd",
        "https://evil.example",
        "a".repeat(21),
        "a".repeat(4096)
    )

    private data class EventCase(val raw: String, val expected: BrainChunk?, val label: String)

    private class FakeCredentials(
        var stored: String?,
        var clearOk: Boolean = true
    ) : AccountCredentials {
        var writes = 0
        var clears = 0
        var reads = 0
        override fun read(): String? {
            reads++
            return stored
        }

        override fun save(value: String): Boolean {
            writes++
            stored = value
            return true
        }

        override fun clear(): Boolean {
            clears++
            if (clearOk) stored = null
            return clearOk
        }
    }

    private fun Random.mutatedText(round: Int, maxLen: Int = 2048): String {
        val sb = StringBuilder(edgeTexts[(round + nextInt(edgeTexts.size)) % edgeTexts.size])
        repeat(nextInt(1, 5)) {
            when (nextInt(8)) {
                0 -> if (sb.isNotEmpty()) sb.deleteCharAt(nextInt(sb.length))
                1 -> {
                    val pos = if (sb.isEmpty()) 0 else nextInt(sb.length + 1)
                    sb.insert(pos, nextInt(0, 0x3000).toChar())
                }
                2 -> sb.append(edgeTexts[nextInt(edgeTexts.size)])
                3 -> if (sb.isNotEmpty()) sb.setCharAt(nextInt(sb.length), nextInt(0, 0x10000).toChar())
                4 -> {
                    val cp = nextInt(0, 0x110000)
                    sb.append(if (cp in 0xD800..0xDFFF) '\uFFFD' else String(Character.toChars(cp)))
                }
                5 -> if (sb.length > 1) sb.setLength(nextInt(0, sb.length))
                6 -> if (sb.length < maxLen) sb.append(sb)
                else -> sb.append(edgeTexts[nextInt(edgeTexts.size)])
            }
        }
        return if (sb.length > maxLen) sb.substring(0, maxLen) else sb.toString()
    }

    private fun hasUnpairedSurrogate(s: String): Boolean {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c.isHighSurrogate()) {
                if (i + 1 >= s.length || !s[i + 1].isLowSurrogate()) return true
                i += 2
            } else if (c.isLowSurrogate()) {
                return true
            } else {
                i++
            }
        }
        return false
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

    private fun preview(s: String): String {
        val escaped = s.take(80)
            .replace("\u0000", "\\0")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
        return if (s.length > 80) "$escaped…(len=${s.length})" else escaped
    }

    private fun assertNoViolations(violations: List<String>) {
        if (violations.isNotEmpty()) {
            fail("Fuzz found ${violations.size} violation(s). First 5:\n" +
                violations.take(5).joinToString("\n"))
        }
    }

    private fun awaitSettled(session: DeepSeekSession, timeoutMs: Long = 4000) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (session.state.value.working && System.nanoTime() < deadline) {
            Thread.sleep(2)
        }
    }

    @Test
    fun companionNameFuzzNeverAcceptsUnsafeOrLeaksPartialToken() {
        val random = Random(0x0701)
        val violations = mutableListOf<String>()

        assertTrue(CompanionName.valid("小满"))
        assertFalse(CompanionName.valid("Refolo"))
        assertFalse(CompanionName.valid("Ｒｅｆｏｌｏ"))
        assertTrue(CompanionName.reserved("  Ｒｅｆｏｌｏ  "))
        assertFalse(CompanionName.valid("a/b"))
        assertFalse(CompanionName.valid("a".repeat(21)))
        assertFalse(CompanionName.valid("😀"))
        assertEquals("我是", CompanionName.render("我是【伙伴", "小满", streaming = true))
        assertEquals("我是小满", CompanionName.render("我是【伙伴名】", "小满", streaming = true))

        repeat(400) { round ->
            val raw = random.mutatedText(round)

            val reserved = try {
                CompanionName.reserved(raw)
            } catch (t: Throwable) {
                violations.add("round=$round reserved threw ${t.javaClass.simpleName} for ${preview(raw)}")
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
                violations.add("round=$round valid threw ${t.javaClass.simpleName} for ${preview(raw)}")
                false
            }
            if (accepted) {
                if (reserved) violations.add("round=$round accepted reserved input=${preview(raw)}")
                if (raw.isNotEmpty() && raw.length !in 1..20) {
                    violations.add("round=$round accepted bad length=${raw.length} input=${preview(raw)}")
                }
                if (raw.isNotEmpty() && (hasUnpairedSurrogate(raw) || raw.any {
                        it == '\u0000' || it.isISOControl() ||
                            it == '/' || it == '\\'
                    })
                ) {
                    violations.add("round=$round accepted unsafe char input=${preview(raw)}")
                }
                if (raw.isNotEmpty() && !hasLetterOrDigit(raw)) {
                    violations.add("round=$round accepted name without letter/digit input=${preview(raw)}")
                }
            }

            val safeName = when (round % 5) {
                0 -> ""
                1 -> "小满"
                2 -> "Solano"
                3 -> "A·B"
                else -> "x_y"
            }
            val text = random.mutatedText(round + 11)
            val streaming = round % 2 == 0
            val renderedSafe = try {
                CompanionName.render(text, safeName, streaming)
            } catch (t: Throwable) {
                violations.add("round=$round render threw ${t.javaClass.simpleName} for ${preview(text)}")
                ""
            }
            if ('【' !in text) {
                if (renderedSafe != text) {
                    violations.add("round=$round render changed token-free text=${preview(text)}")
                }
            } else if (!streaming) {
                val expected = text.replace(CompanionName.TOKEN, safeName.ifBlank { CompanionName.DEFAULT })
                if (renderedSafe != expected) {
                    violations.add("round=$round render replace mismatch text=${preview(text)}")
                }
            } else if (raw.isNotEmpty()) {
                val start = text.lastIndexOf('【')
                val suffix = text.substring(start)
                if (suffix.length >= 2 &&
                    suffix.length < CompanionName.TOKEN.length &&
                    CompanionName.TOKEN.startsWith(suffix) &&
                    !text.take(start).contains(suffix) &&
                    renderedSafe.contains(suffix)
                ) {
                    violations.add("round=$round streaming leaked partial token='$suffix' rendered=${preview(renderedSafe)}")
                }
            }

            val arbitraryName = edgeTexts[random.nextInt(edgeTexts.size)]
            try {
                CompanionName.render(text, arbitraryName, streaming)
            } catch (t: Throwable) {
                violations.add("round=$round render arbitrary name threw ${t.javaClass.simpleName}")
            }

            val tags = if (round % 2 == 0) mapOf("k" to "v") else mapOf("nameTemplate" to "stale")
            val line = ChatLine(role = ChatRole.ASSISTANT, text = text, tags = tags)
            val with = try {
                line.withName(text, safeName, partial = streaming)
            } catch (t: Throwable) {
                violations.add("round=$round withName threw ${t.javaClass.simpleName}")
                line
            }
            val expectedVisible = CompanionName.render(text, safeName, streaming)
            if (with.text != expectedVisible) {
                violations.add("round=$round withName text mismatch")
            }
            if (expectedVisible == text) {
                if ("nameTemplate" in with.tags) {
                    violations.add("round=$round withName kept stale nameTemplate")
                }
            } else if (with.tags["nameTemplate"] != text) {
                violations.add("round=$round withName lost template metadata")
            }
            if (with.contextText != (with.tags["nameTemplate"] ?: with.text)) {
                violations.add("round=$round contextText invariant broken")
            }
        }
        assertNoViolations(violations)
    }

    @Test
    fun deepSeekAccountOfficialAndWhaleGateFuzz() {
        val random = Random(0x0702)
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
            "$endpoint/v1",
            "$endpoint/chat/completions",
            "$endpoint/v1/chat/completions",
            " $endpoint ",
            "http://api.deepseek.com",
            "https://api.deepseek.com.evil.com",
            "https://api.deepseek.com@evil.com",
            "https://api.deepseek.com:8443",
            "https://api.deepseek.com/v2",
            "https://api.deepseek.com/V1",
            "https://api.deepseek.com/v1/../v1",
            "https://api.deepseek.com/v1?x=1",
            "https://api.deepseek.com#frag",
            "https://evil.com/#$endpoint",
            "\u0000$endpoint",
            "//api.deepseek.com/v1",
            ""
        )
        val modelBases = listOf(
            "deepseek-chat",
            "deepseek-reasoner",
            "deepseek-flash",
            "deepseek-v4-flash-vision-exp",
            "deepseek-r1.5",
            "deepseek-",
            "deepseek--chat",
            "deepseek-a.",
            "deepseek_chat",
            "DeepSeek-chat",
            "deepseek-chat\n",
            "deepseek-猫",
            "",
            "deepseek-" + "a".repeat(1000)
        )

        assertFalse(DeepSeekAccount.official("http://api.deepseek.com"))
        assertFalse(DeepSeekAccount.official("https://api.deepseek.com.evil.com"))
        assertFalse(DeepSeekAccount.official("https://api.deepseek.com@evil.com"))
        assertFalse(DeepSeekAccount.official("https://api.deepseek.com:8443"))
        assertFalse(DeepSeekAccount.official("https://api.deepseek.com/v2"))
        assertFalse(DeepSeekAccount.official("https://api.deepseek.com/v1/chat"))
        assertTrue(DeepSeekAccount.supportsWhale(BrainConfig(endpoint, "deepseek-chat")))
        assertTrue(DeepSeekAccount.supportsWhale(BrainConfig("$endpoint/v1/", "deepseek-v4-flash-vision-exp")))
        assertFalse(DeepSeekAccount.supportsWhale(BrainConfig("http://api.deepseek.com", "deepseek-chat")))
        assertFalse(DeepSeekAccount.supportsWhale(BrainConfig(endpoint, "deepseek-")))
        assertFalse(DeepSeekAccount.supportsWhale(BrainConfig(endpoint, "deepseek--chat")))
        assertFalse(DeepSeekAccount.supportsWhale(BrainConfig(endpoint, "deepseek-chat\n")))

        val regex = Regex("deepseek-[a-z0-9]+(?:[.-][a-z0-9]+)*")
        repeat(400) { round ->
            val urlBase = urlBases[random.nextInt(urlBases.size)]
            val url = if (round % 2 == 0) {
                random.mutatedText(round, 256).let { if (it.isEmpty()) urlBase else it }
            } else {
                val chars = StringBuilder(urlBase)
                val mutationChars = ":=/?\\@#\u0000\u00a0"
                repeat(random.nextInt(1, 4)) {
                    if (chars.isNotEmpty()) {
                        when (random.nextInt(3)) {
                            0 -> chars.deleteCharAt(random.nextInt(chars.length))
                            1 -> chars.insert(random.nextInt(chars.length + 1), mutationChars[random.nextInt(mutationChars.length)])
                            else -> chars.setCharAt(random.nextInt(chars.length), mutationChars[random.nextInt(mutationChars.length)])
                        }
                    }
                }
                chars.toString()
            }
            val official = try {
                DeepSeekAccount.official(url)
            } catch (t: Throwable) {
                violations.add("round=$round official threw ${t.javaClass.simpleName} for ${preview(url)}")
                false
            }
            if (official && url.trim().trimEnd('/') !in officialSet) {
                violations.add("round=$round official accepted unexpected url=${preview(url)}")
            }
            val model = if (round % 3 == 0) {
                modelBases[random.nextInt(modelBases.size)]
            } else {
                val base = modelBases[random.nextInt(modelBases.size)]
                val sb = StringBuilder(base)
                repeat(random.nextInt(1, 3)) {
                    when (random.nextInt(3)) {
                        0 -> if (sb.isNotEmpty()) sb.deleteCharAt(random.nextInt(sb.length))
                        1 -> sb.insert(random.nextInt(sb.length + 1), random.nextInt(32, 127).toChar())
                        else -> if (sb.isNotEmpty()) sb.setCharAt(random.nextInt(sb.length), random.nextInt(0, 0x3000).toChar())
                    }
                }
                sb.toString()
            }
            val whale = try {
                DeepSeekAccount.supportsWhale(BrainConfig(endpoint = url, model = model))
            } catch (t: Throwable) {
                violations.add("round=$round supportsWhale threw ${t.javaClass.simpleName} for model=${preview(model)}")
                false
            }
            if (whale) {
                if (!official) violations.add("round=$round whale accepted non-official url=${preview(url)}")
                if (!regex.matches(model)) violations.add("round=$round whale accepted bad model=${preview(model)}")
            }
        }
        assertNoViolations(violations)
    }

    @Test
    fun deepSeekBrowserValidatorsAndDestinationFuzz() {
        val random = Random(0x0703)
        val violations = mutableListOf<String>()

        assertTrue(DeepSeekBrowser.validToken("a"))
        assertTrue(DeepSeekBrowser.validToken("!~\"\\"))
        assertTrue(DeepSeekBrowser.validToken("a".repeat(8192)))
        assertFalse(DeepSeekBrowser.validToken(""))
        assertFalse(DeepSeekBrowser.validToken("a".repeat(8193)))
        assertFalse(DeepSeekBrowser.validToken("a b"))
        assertFalse(DeepSeekBrowser.validToken("a\nb"))
        assertFalse(DeepSeekBrowser.validToken("a\u0000b"))
        assertFalse(DeepSeekBrowser.validToken("é"))
        assertFalse(DeepSeekBrowser.validToken("\u007f"))

        val validUrl = "https://platform.deepseek.com/dsh/authorize"
        val urlBases = listOf(
            validUrl,
            "https://platform.deepseek.com:443/dsh/authorize",
            "https://platform.deepseek.com/dsh/authorize?state=abc",
            "https://platform.deepseek.com/dsh/authorize?",
            "https://platform.deepseek.com/dsh/authorize#",
            "https://platform.deepseek.com/dsh/authorize?x=1#frag",
            "http://platform.deepseek.com/dsh/authorize",
            "https://evil.com/dsh/authorize",
            "https://platform.deepseek.com.evil.com/dsh/authorize",
            "https://evil.com@platform.deepseek.com/dsh/authorize",
            "https://platform.deepseek.com@evil.com/dsh/authorize",
            java.net.URI("https", "user:pass", "platform.deepseek.com", -1, "/dsh/authorize", null, null).toASCIIString(),
            "https://platform.deepseek.com:8443/dsh/authorize",
            "https://platform.deepseek.com/dsh/authorized",
            "https://platform.deepseek.com/dsh/authorize/",
            "https://platform.deepseek.com/DSH/authorize",
            "https://platform.deepseek.com/dsh/../dsh/authorize",
            "https://platform.deepseek.com/./dsh/authorize",
            "https://platform.deepseek.com/dsh/%61uthorize",
            "https://platform.deepseek.com//dsh/authorize",
            "https://platform.deepseek.com/dsh/authorize\\@evil.com",
            "https://platform.deepseek.com/dsh/authorize%23x",
            "https://platform.deepseek.com/dsh/authorize\n",
            "https://platform.deepseek.com/dsh/authorize\u0000",
            "https://PLATFORM.deepseek.com/dsh/authorize",
            "https://platform.deepseek.com./dsh/authorize",
            "https://127.0.0.1/dsh/authorize",
            "https://[::1]/dsh/authorize",
            "javascript:alert(1)",
            "//platform.deepseek.com/dsh/authorize",
            "/dsh/authorize",
            "",
            "https://platform.deepseek.com\\@evil.com/dsh/authorize",
            "https://platform.deepseek.com/dsh/authorize?next=https://evil.com"
        )

        var acceptedCount = 0
        repeat(350) { round ->
            if (round < 100) {
                val len = random.nextInt(0, 9000)
                val token = buildString(len) {
                    repeat(len) { append(random.nextInt(32, 127).toChar()) }
                }
                val valid = try {
                    DeepSeekBrowser.validToken(token)
                } catch (t: Throwable) {
                    violations.add("round=$round validToken threw ${t.javaClass.simpleName}")
                    false
                }
                val expectedValid = token.length in 1..8192 && token.all { it.code in 33..126 }
                if (valid != expectedValid) {
                    violations.add("round=$round validToken mismatch len=${token.length}")
                }
            }

            val candidate = when (round % 3) {
                0 -> urlBases[round % urlBases.size]
                1 -> {
                    val sb = StringBuilder(urlBases[random.nextInt(urlBases.size)])
                    repeat(random.nextInt(1, 4)) {
                        val chars = ":=/?\\@#\u0000\n \u00a0"
                        when (random.nextInt(3)) {
                            0 -> if (sb.isNotEmpty()) sb.deleteCharAt(random.nextInt(sb.length))
                            1 -> sb.insert(random.nextInt(sb.length + 1), chars[random.nextInt(chars.length)])
                            else -> if (sb.isNotEmpty()) sb.setCharAt(random.nextInt(sb.length), chars[random.nextInt(chars.length)])
                        }
                    }
                    sb.toString()
                }
                else -> random.mutatedText(round + 300, 2048)
            }

            val json = """{"authorize_url":${jsonString(candidate)}}"""
            val obj = try {
                CoreJson.parseToJsonElement(json).jsonObject
            } catch (t: Throwable) {
                violations.add("round=$round test json build failed for ${preview(candidate)}: ${t.javaClass.simpleName}")
                return@repeat
            }
            val url: okhttp3.HttpUrl? = try {
                DeepSeekBrowser.destination(obj, "authorize_url", "/dsh/authorize")
            } catch (_: Exception) {
                null
            } catch (e: Error) {
                violations.add("round=$round destination threw Error ${e.javaClass.simpleName} for ${preview(candidate)}")
                null
            }
            if (url != null) {
                acceptedCount++
                if (!url.isHttps) violations.add("round=$round accepted non-https url=${preview(candidate)}")
                if (url.host != "platform.deepseek.com") violations.add("round=$round accepted host=${url.host} input=${preview(candidate)}")
                if (url.port != 443) violations.add("round=$round accepted port=${url.port} input=${preview(candidate)}")
                if (url.username.isNotEmpty() || url.password.isNotEmpty()) {
                    violations.add("round=$round accepted credentials input=${preview(candidate)}")
                }
                if (url.fragment != null) violations.add("round=$round accepted fragment input=${preview(candidate)}")
                if (url.encodedPath != "/dsh/authorize") {
                    violations.add("round=$round accepted path=${url.encodedPath} input=${preview(candidate)}")
                }
                if (url.query != null) {
                    violations.add("round=$round destination accepted query='${url.query}' input=${preview(candidate)}")
                }
            }
        }

        if (acceptedCount == 0) {
            violations.add("destination rejected every corpus URL (including valid base)")
        }
        // Missing field / non-string JSON values must be rejected, never return a URL.
        for (bad in listOf("{}", """{"authorize_url":null}""", """{"authorize_url":123}""",
            """{"authorize_url":{}}""", """{"authorize_url":[]}""", """{"authorize_url":true}""")) {
            val obj = CoreJson.parseToJsonElement(bad).jsonObject
            val url = try {
                DeepSeekBrowser.destination(obj, "authorize_url", "/dsh/authorize")
            } catch (_: Exception) {
                null
            } catch (e: Error) {
                violations.add("destination threw Error ${e.javaClass.simpleName} for $bad")
                null
            }
            if (url != null) violations.add("destination accepted malformed field payload=$bad")
        }
        assertNoViolations(violations)
    }

    @Test
    fun deepSeekChatSupportsFlashMalformedCatalogFuzz() {
        val random = Random(0x0704)
        val violations = mutableListOf<String>()

        assertTrue(DeepSeekChat.supportsFlash("""{"data":[{"id":"deepseek-flash"}]}"""))
        assertTrue(DeepSeekChat.supportsFlash("""{"data":[null,{"id":"deepseek-flash","client_requirements":null}]}"""))
        assertTrue(DeepSeekChat.supportsFlash("""{"data":[{"id":"deepseek-flash","client_requirements":{}}]}"""))
        assertFalse(DeepSeekChat.supportsFlash("""{"data":[{"id":"deepseek-flash","client_requirements":{"deepseek-harness":{}}}]}"""))
        assertFalse(DeepSeekChat.supportsFlash("""{"data":[]}"""))
        assertFalse(DeepSeekChat.supportsFlash("""{"data":null}"""))
        assertFalse(DeepSeekChat.supportsFlash("""{"data":[{"id":"deepseek-chat"}]}"""))
        assertFalse(DeepSeekChat.supportsFlash("""{"data":[{"id":123}]}"""))

        val deepArray = "[".repeat(64) + "]".repeat(64)
        val catalogBases = listOf(
            """{"data":[{"id":"deepseek-flash"}]}""",
            """{"data":[null,{"id":"deepseek-flash","client_requirements":null}]}""",
            """{"data":[{"id":"deepseek-flash","client_requirements":{}}]}""",
            """{"data":[{"id":"deepseek-flash","client_requirements":{"deepseek-harness":{}}}]}""",
            """{"data":[{"id":"deepseek-flash","client_requirements":"deepseek-harness"}]}""",
            """{"data":[{"id":"deepseek-flash","client_requirements":[]}]}""",
            """{"data":[{"id":"deepseek-flash","client_requirements":true}]}""",
            """{"data":[{"id":"deepseek-flash","client_requirements":123}]}""",
            """{"data":[{"id":"deepseek-flash"},{"id":"deepseek-chat"}]}""",
            """{"data":[{"id":"deepseek-flash","id":"deepseek-chat"}]}""",
            """{"data":[{"id":"deepseek-flash"},1,null,"x"]}""",
            """{"data":[{"id":"deepseek-flash "}]}""",
            """{"data":[{"id":"DeepSeek-flash"}]}""",
            """{"data":[{"id":null}]}""",
            """{"data":[{"id":"deepseek-flash","n":1e999}]}""",
            """{"data":[{"id":"deepseek-flash","n":-1e999}]}""",
            """{"data":[{"id":"deepseek-flash","b":true,"s":"中文😀\u0000"}]}""",
            """{"data":[{"id":"deepseek-flash","deep":$deepArray}]}""",
            """{"data":[{}]}""",
            """{"data":{}}""",
            """{"data":"x"}""",
            """{"data":[[]]}""",
            """{"models":[{"id":"deepseek-flash"}]}""",
            """{"data":[{"id":"deepseek-flash"}]} trailing""",
            """{"data":[{"id":"deepseek-flash"}""",
            """{"data":[{"id":"deepseek-flash"]]}""",
            """{"data":[{"id":"deepseek-flash"}],}""",
            """{"data":[,{"id":"deepseek-flash"}]}""",
            """{"data":[{"id":"\uD800"}]}""",
            """{"data":[{"id":"deepseek-flash"}]}{}""",
            """{}""",
            """[]""",
            """null""",
            """true""",
            """123""",
            """\"deepseek-flash\"""",
            """{""",
            """}""",
            """""",
            "   ",
            "not json at all",
            "{\"data\":[{\"id\":\"deepseek-flash\",\"x\":NaN}]}",
            "{\"data\":[{\"id\":\"deepseek-flash\",\"x\":Infinity}]}",
            "{\"data\":\"\\uD800\"}",
            "{\"data\":[{\"id\":\"deepseek-flash\"}],\"code\":40003}"
        )

        val punctuation = "{}[],:\"\\0123456789.eE+-truefalsnul \u0000\n\t"
        repeat(350) { round ->
            val raw = if (round < catalogBases.size) {
                catalogBases[round]
            } else {
                val sb = StringBuilder(catalogBases[random.nextInt(catalogBases.size)])
                repeat(random.nextInt(1, 4)) {
                    when (random.nextInt(3)) {
                        0 -> if (sb.isNotEmpty()) sb.deleteCharAt(random.nextInt(sb.length))
                        1 -> sb.insert(random.nextInt(sb.length + 1), punctuation[random.nextInt(punctuation.length)])
                        else -> if (sb.isNotEmpty()) sb.setCharAt(random.nextInt(sb.length), punctuation[random.nextInt(punctuation.length)])
                    }
                }
                sb.toString().take(4096)
            }
            try {
                DeepSeekChat.supportsFlash(raw)
            } catch (t: Throwable) {
                violations.add("round=$round supportsFlash threw ${t.javaClass.simpleName}: ${t.message} input=${preview(raw)}")
            }
        }
        assertNoViolations(violations)
    }

    @Test
    fun deepSeekChatParseEventMalformedSseFuzz() {
        val random = Random(0x0705)
        val violations = mutableListOf<String>()
        val cases = mutableListOf<EventCase>()

        val textSamples = listOf(
            "", "hi", "中文😀", "\u0000", "\uD800", "a".repeat(4096),
            "line1\nline2", "\"quoted\"\\", "שלום", "\u202Eabc"
        )
        repeat(150) { i ->
            val text = if (i < textSamples.size) textSamples[i] else random.mutatedText(i, 512)
            cases += EventCase(
                """{"type":"content_block_delta","delta":{"type":"text_delta","text":${jsonString(text)}}}""",
                BrainChunk.Token(text),
                "valid-token-$i"
            )
        }
        cases += EventCase("""{"type":"message_stop"}""", BrainChunk.Done, "done")
        cases += EventCase("""{"type":"error","error":{"message":"x"}}""",
            BrainChunk.Error("DeepSeek 账号服务未完成本次请求"), "error")
        cases += EventCase("""{"type":"ping"}""", null, "ping")
        cases += EventCase("""{"type":"unknown","x":1}""", null, "unknown")
        cases += EventCase("""{"type":null}""", null, "null-type")
        cases += EventCase("""{"type":123}""", null, "numeric-type")
        cases += EventCase("""{"type":{}}""", null, "object-type")
        cases += EventCase("""{}""", null, "empty-object")

        val nonStringEvents = listOf(
            """{"type":"content_block_delta","delta":{"type":"text_delta","text":null}}""",
            """{"type":"content_block_delta","delta":{"type":"text_delta","text":123}}""",
            """{"type":"content_block_delta","delta":{"type":"text_delta","text":true}}""",
            """{"type":"content_block_delta","delta":{"type":"text_delta","text":{}}}""",
            """{"type":"content_block_delta","delta":{"type":"text_delta","text":[]}}""",
            """{"type":"content_block_delta","delta":{"type":"text_delta","text":1.5}}""",
            """{"type":"content_block_delta","delta":{"type":"text_delta","text":${deepArrayForTest()}}}""",
            """{"type":"content_block_delta","delta":{"type":"text_delta"}}""",
            """{"type":"content_block_delta","delta":{"type":"thinking_delta","text":"x"}}""",
            """{"type":"content_block_delta","delta":{"type":null,"text":"x"}}""",
            """{"type":"content_block_delta","delta":{"type":123,"text":"x"}}""",
            """{"type":"content_block_delta","delta":null}""",
            """{"type":"content_block_delta","delta":"x"}""",
            """{"type":"content_block_delta","delta":[]}""",
            """{"type":"content_block_delta","delta":{}}""",
            """{"type":"content_block_delta"}""",
            """[]""",
            """null""",
            """true""",
            """123""",
            """\"text\"""",
            "",
            " ",
            "{",
            "}",
            """{"type":"message_stop"""",
            """{"type":"content_block_delta","delta":{"type":"text_delta","text":"x"""",
            """{"type":"content_block_delta","delta":{"type":"text_delta","text":"x"}} trailing""",
            """{"type":"message_stop"} trailing""",
            """{"type":"content_block_delta","delta":{"type":"text_delta","text":"bad\q"}}""",
            """{"type":"content_block_delta","delta":{"type":"text_delta","text":"unterminated}}"""
        )
        repeat(100) { i ->
            cases += EventCase(nonStringEvents[i % nonStringEvents.size], null, "invalid-$i")
        }
        cases += EventCase(
            """{"type":"content_block_delta","delta":{"type":"text_delta","text":"x"},"extra":[1,2]}""",
            BrainChunk.Token("x"), "extra-fields")

        for ((index, case) in cases.withIndex()) {
            val actual = try {
                DeepSeekChat.parseEvent(case.raw)
            } catch (t: Throwable) {
                violations.add("case#$index ${case.label} threw ${t.javaClass.simpleName}: ${t.message} input=${preview(case.raw)}")
                continue
            }
            if (actual != case.expected) {
                violations.add("case#$index ${case.label} expected=${case.expected} actual=$actual input=${preview(case.raw)}")
            }
        }

        val mutationPunctuation = "{}[],:\"\\0123456789.eE+-truefalsnul \u0000\n\t"
        repeat(150) { round ->
            val base = cases[random.nextInt(cases.size)].raw
            val sb = StringBuilder(base)
            repeat(random.nextInt(1, 4)) {
                when (random.nextInt(3)) {
                    0 -> if (sb.isNotEmpty()) sb.deleteCharAt(random.nextInt(sb.length))
                    1 -> sb.insert(random.nextInt(sb.length + 1), mutationPunctuation[random.nextInt(mutationPunctuation.length)])
                    else -> if (sb.isNotEmpty()) sb.setCharAt(random.nextInt(sb.length), mutationPunctuation[random.nextInt(mutationPunctuation.length)])
                }
            }
            val mutated = sb.toString().take(4096)
            try {
                DeepSeekChat.parseEvent(mutated)
            } catch (t: Throwable) {
                violations.add("mutation#$round threw ${t.javaClass.simpleName}: ${t.message} input=${preview(mutated)}")
            }
        }
        assertNoViolations(violations)
    }

    private fun deepArrayForTest(): String = "[".repeat(64) + "]".repeat(64)

    @Test
    fun deepSeekChatMessagesRoundTripAndIsolationFuzz() {
        val random = Random(0x0706)
        val violations = mutableListOf<String>()
        val contentPool = edgeTexts + listOf(
            "hello", "line1\nline2", "\"quoted\"", "\\backslash", "a".repeat(200),
            "x\u0000y", "👨‍👩‍👧‍👦", "שלום", "\uD800", "\uDC00", "{not json}", "../.."
        )

        repeat(250) { round ->
            val count = random.nextInt(1, 9)
            val turns = MutableList(count) {
                val role = when (random.nextInt(4)) {
                    0 -> ChatRole.SYSTEM
                    1, 2 -> ChatRole.USER
                    else -> ChatRole.ASSISTANT
                }
                val content = if (random.nextBoolean()) {
                    contentPool[random.nextInt(contentPool.size)]
                } else {
                    random.mutatedText(round * 13 + it, 512)
                }
                ChatTurn(role = role, content = content)
            }

            if (round % 8 == 0) {
                val last = turns.lastIndex
                val illegal = when ((round / 8) % 4) {
                    0 -> BrainRequest(
                        turns = turns.mapIndexed { idx, t ->
                            if (idx == last) t.copy(role = ChatRole.ASSISTANT) else t
                        },
                        purpose = BrainPurpose.CHAT,
                        homeText = true
                    )
                    1 -> BrainRequest(
                        turns = turns.mapIndexed { idx, t ->
                            if (idx == last) t.copy(
                                role = ChatRole.USER,
                                images = listOf(ImageAttachment("image/jpeg", "eA=="))
                            ) else t
                        },
                        purpose = BrainPurpose.CHAT,
                        homeText = true
                    )
                    2 -> BrainRequest(
                        turns = turns.mapIndexed { idx, t ->
                            if (idx == last) t.copy(role = ChatRole.USER) else t
                        },
                        purpose = BrainPurpose.LIVE_VISION,
                        homeText = true
                    )
                    else -> BrainRequest(
                        turns = turns.mapIndexed { idx, t ->
                            if (idx == last) t.copy(role = ChatRole.USER) else t
                        },
                        purpose = BrainPurpose.CHAT,
                        homeText = true,
                        accountDream = true
                    )
                }
                val rejected = try {
                    DeepSeekChat.messages(illegal)
                    false
                } catch (_: IllegalArgumentException) {
                    true
                } catch (t: Throwable) {
                    violations.add("round=$round illegal request threw ${t.javaClass.simpleName}: ${t.message}")
                    false
                }
                if (!rejected) {
                    violations.add("round=$round ineligible request was not rejected")
                }
                return@repeat
            }

            turns[turns.lastIndex] = turns.last().copy(role = ChatRole.USER, images = emptyList())
            val request = BrainRequest(turns = turns, purpose = BrainPurpose.CHAT, homeText = true)
            if (!request.eligibleForAccount()) {
                violations.add("round=$round constructed request unexpectedly ineligible")
                return@repeat
            }
            val output = try {
                DeepSeekChat.messages(request)
            } catch (t: Throwable) {
                violations.add("round=$round messages threw ${t.javaClass.simpleName}: ${t.message}")
                return@repeat
            }
            val parsed = try {
                CoreJson.parseToJsonElement(output).jsonObject
            } catch (t: Throwable) {
                violations.add("round=$round messages output invalid JSON (${t.javaClass.simpleName})")
                return@repeat
            }
            if (parsed["model"]?.jsonPrimitive?.content != "deepseek-flash") {
                violations.add("round=$round model mismatch")
            }
            if (parsed["max_tokens"]?.jsonPrimitive?.content != "2048") {
                violations.add("round=$round max_tokens mismatch=${parsed["max_tokens"]}")
            }
            if (parsed["stream"]?.jsonPrimitive?.content != "true") {
                violations.add("round=$round stream mismatch")
            }
            val systemExpected = turns.filter { it.role == ChatRole.SYSTEM }
                .joinToString("\n") { it.content }
            if (parsed["system"]?.jsonPrimitive?.content != systemExpected) {
                violations.add("round=$round system join mismatch")
            }
            val messages = try {
                parsed.getValue("messages").jsonArray
            } catch (t: Throwable) {
                violations.add("round=$round messages array missing: ${t.javaClass.simpleName}")
                emptyList()
            }
            val expectedTurns = turns.filter { it.role != ChatRole.SYSTEM }
                .dropWhile { it.role != ChatRole.USER }
            if (messages.size != expectedTurns.size) {
                violations.add("round=$round message count mismatch expected=${expectedTurns.size} actual=${messages.size}")
                return@repeat
            }
            expectedTurns.forEachIndexed { index, turn ->
                val message = try {
                    messages[index].jsonObject
                } catch (t: Throwable) {
                    violations.add("round=$round message#$index not object")
                    return@forEachIndexed
                }
                val role = message["role"]?.jsonPrimitive?.content
                val content = message["content"]?.jsonPrimitive?.content
                if (role != turn.role.name.lowercase()) {
                    violations.add("round=$round message#$index role mismatch expected=${turn.role} actual=$role")
                }
                if (role == "system") {
                    violations.add("round=$round system leaked into messages")
                }
                if (content != turn.content) {
                    violations.add("round=$round message#$index content mismatch len=${turn.content.length}")
                }
            }
        }
        assertNoViolations(violations)
    }

    @Test
    fun deepSeekSessionCredentialAndStateMachineFuzz() = runTest {
        val testScope = this
        val random = Random(0x0707)
        val violations = mutableListOf<String>()
        val failingTransport = okhttp3.OkHttpClient.Builder()
            .followRedirects(false)
            .retryOnConnectionFailure(false)
            .addInterceptor { _ -> throw java.io.IOException("offline fixture") }
            .build()

        repeat(200) { round ->
            val stored: String? = when (random.nextInt(7)) {
                0 -> null
                1 -> ""
                2 -> "a".repeat(random.nextInt(8180, 8200))
                3 -> random.mutatedText(round, 512)
                4 -> "sample_grant"
                5 -> {
                    val len = random.nextInt(1, 40)
                    buildString(len) {
                        repeat(len) { append(random.nextInt(33, 127).toChar()) }
                    }
                }
                else -> edgeTexts[random.nextInt(edgeTexts.size)]
            }
            val credentials = FakeCredentials(stored)
            var resets = 0
            var cancels = 0
            val session = DeepSeekSession(credentials, { resets++ }, { cancels++ }) { failingTransport }
            val expectedSigned = stored != null && DeepSeekBrowser.validToken(stored)
            if (session.signedIn.value != expectedSigned) {
                violations.add("round=$round signedIn mismatch stored=${preview(stored ?: "<null>")} expected=$expectedSigned")
            }
            val gen = session.generation
            val current = try {
                session.current(gen)
            } catch (t: Throwable) {
                violations.add("round=$round current threw ${t.javaClass.simpleName}")
                null
            }
            if (expectedSigned) {
                if (current != stored) violations.add("round=$round current mismatch for signed-in session")
            } else if (current != null) {
                violations.add("round=$round current returned value while signed out")
            }
            if (session.current(Any()) != null) {
                violations.add("round=$round current accepted wrong generation")
            }

            when (round % 6) {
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
                2, 3 -> {
                    session.expire(gen)
                    if (expectedSigned) {
                        if (session.signedIn.value) violations.add("round=$round expire kept signedIn")
                        if (session.current(gen) != null) violations.add("round=$round expire kept current token")
                        if (session.state.value != LoginState.EXPIRED) {
                            violations.add("round=$round expire state=${session.state.value}")
                        }
                        if (credentials.stored != null) violations.add("round=$round expire did not clear credential")
                        if (resets != 1 || cancels != 1) {
                            violations.add("round=$round expire hooks resets=$resets cancels=$cancels")
                        }
                    } else if (session.signedIn.value || session.state.value != LoginState.IDLE) {
                        violations.add("round=$round signed-out expire mutated state=${session.state.value}")
                    }
                }
                4 -> {
                    val ok = session.disconnect(testScope)
                    if (expectedSigned) {
                        if (!ok) {
                            violations.add("round=$round signed-in disconnect returned false")
                        } else {
                            awaitSettled(session)
                            if (session.signedIn.value) violations.add("round=$round disconnect kept signedIn")
                            if (session.state.value !in setOf(
                                    LoginState.SIGNED_OUT,
                                    LoginState.REMOTE_UNCONFIRMED,
                                    LoginState.REMOVAL_FAILED
                                )
                            ) {
                                violations.add("round=$round disconnect state=${session.state.value}")
                            }
                            if (credentials.stored != null) violations.add("round=$round disconnect did not clear credential")
                            if (resets != 1 || cancels != 1) {
                                violations.add("round=$round disconnect hooks resets=$resets cancels=$cancels")
                            }
                            if (session.current(gen) != null) violations.add("round=$round disconnect old generation still current")
                        }
                    } else if (ok) {
                        violations.add("round=$round signed-out disconnect unexpectedly started")
                    }
                }
                else -> {
                    val ok = session.connect(testScope, "<p>return-$round</p>") { }
                    if (expectedSigned) {
                        if (ok) violations.add("round=$round signed-in connect unexpectedly started")
                    } else {
                        if (!ok) {
                            violations.add("round=$round signed-out connect refused")
                        } else {
                            awaitSettled(session)
                            if (session.state.value != LoginState.NETWORK_ERROR) {
                                violations.add("round=$round failed connect state=${session.state.value}")
                            }
                            if (session.signedIn.value) violations.add("round=$round failed connect signed in")
                            if (credentials.stored != stored) {
                                violations.add("round=$round failed connect changed stored credential")
                            }
                        }
                    }
                }
            }
        }

        // Deterministic clear-failure retry path.
        val clearFail = FakeCredentials("sample_grant", clearOk = false)
        var clearResets = 0
        var clearCancels = 0
        val clearSession = DeepSeekSession(clearFail, { clearResets++ }, { clearCancels++ }) { failingTransport }
        assertTrue(clearSession.disconnect(testScope))
        awaitSettled(clearSession)
        assertEquals(LoginState.REMOVAL_FAILED, clearSession.state.value)
        assertFalse(clearSession.signedIn.value)
        clearFail.clearOk = true
        assertTrue(clearSession.disconnect(testScope))
        awaitSettled(clearSession)
        assertEquals(LoginState.REMOTE_UNCONFIRMED, clearSession.state.value)
        assertNull(clearFail.stored)
        assertNull(clearSession.current(clearSession.generation))

        // Malformed legacy credential is not considered signed in and is never returned.
        val badCredential = FakeCredentials("bad\ntoken")
        val badSession = DeepSeekSession(badCredential, {}, {}) { failingTransport }
        assertFalse(badSession.signedIn.value)
        assertFalse(badSession.disconnect(testScope))
        assertNull(badSession.current(badSession.generation))

        assertNoViolations(violations)
    }

    @Test
    fun homePersonaAndConversationStringFuzz() {
        val random = Random(0x0708)
        val violations = mutableListOf<String>()
        val greeting = ConversationEngine.DEFAULT_GREETING

        repeat(300) { round ->
            val nickname = random.mutatedText(round, 512)
            for (persona in HomePersona.entries) {
                val signature = try {
                    persona.signature(nickname)
                } catch (t: Throwable) {
                    violations.add("round=$round ${persona.name}.signature threw ${t.javaClass.simpleName}")
                    continue
                }
                val expected = when (persona) {
                    HomePersona.SOLANO -> if (nickname.isBlank()) CompanionName.DEFAULT else nickname
                    HomePersona.NATIVE -> "AI"
                    HomePersona.WHALE -> "大肥鱼"
                }
                if (signature != expected) {
                    violations.add("round=$round ${persona.name}.signature mismatch nickname=${preview(nickname)}")
                }
                val prompt = try {
                    persona.prompt(Ring.CORONA, signature)
                } catch (t: Throwable) {
                    violations.add("round=$round ${persona.name}.prompt threw ${t.javaClass.simpleName}")
                    continue
                }
                if (prompt.isBlank()) {
                    violations.add("round=$round ${persona.name}.prompt blank")
                }
                if (persona == HomePersona.SOLANO && !nickname.isBlank() &&
                    signature != CompanionName.DEFAULT && CompanionName.TOKEN !in prompt
                ) {
                    violations.add("round=$round SOLANO prompt missing nickname token")
                }
                if (persona == HomePersona.SOLANO && signature == CompanionName.DEFAULT &&
                    "当前以 Solano 自称。" !in prompt
                ) {
                    violations.add("round=$round default SOLANO prompt missing default self reference")
                }
            }

            val candidate = random.mutatedText(round + 400, 256)
            val expectedTemporary = candidate.startsWith("temporary-")
            if (candidate.isTemporaryChat != expectedTemporary) {
                violations.add("round=$round isTemporaryChat mismatch input=${preview(candidate)}")
            }

            val greetingCandidate = when (round % 5) {
                0 -> greeting
                1 -> "夜色刚好，$greeting"
                2 -> "夜色刚好，夜色刚好，$greeting"
                3 -> " $greeting "
                else -> random.mutatedText(round + 700, 512)
            }
            val expectedGreeting = greetingCandidate.removePrefix("夜色刚好，") == greeting
            if (ConversationEngine.isDefaultGreeting(greetingCandidate) != expectedGreeting) {
                violations.add("round=$round isDefaultGreeting mismatch input=${preview(greetingCandidate)}")
            }

            val template = if (random.nextBoolean()) random.mutatedText(round + 900, 256) else null
            val tags = if (template != null) mapOf("nameTemplate" to template, "k" to "v") else emptyMap()
            val line = ChatLine(role = ChatRole.ASSISTANT, text = candidate, tags = tags)
            if (line.contextText != (template ?: candidate)) {
                violations.add("round=$round contextText mismatch")
            }
        }
        assertNoViolations(violations)
    }
}
