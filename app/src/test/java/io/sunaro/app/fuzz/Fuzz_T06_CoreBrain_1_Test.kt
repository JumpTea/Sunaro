// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.CoreSettings
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.mail.*
import io.sunaro.app.core.store.CoreHttp
import io.sunaro.app.core.store.SecretStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * Cycle 1 fuzz harness for T06_CoreBrain_1:
 * AccountTools, AgentIntent, ApiConnection, BrainModels, BrainProvider, BrainRouter, BrowserSignIn.
 *
 * Every test is deterministic (fixed seed) and executes 300-400 mutation rounds.
 * Tests intentionally assert invariants; failures point at parsers/state-machines that
 * lose data, depend on token chunk boundaries, accept control characters, or throw
 * unexpected exception types on malformed remote payloads.
 */
class Fuzz_T06_CoreBrain_1_Test {

    // ---------------------------------------------------------------------
    // Shared fuzz helpers
    // ---------------------------------------------------------------------

    private val weirdPool = listOf(
        "a", "Z", "0", "9", " ", "\t", "\r", "\n", "\u0000", "\u0001", "\u001F",
        "\u202A", "\u202E", "\u2066", "\u2069", "\uFFFD", "\uD800", "\uDC00", "😀", "❤️",
        "中文", "邮箱", "密码", "验证码", "@", ":", "/", "\\", "<", ">", "..", "../",
        "%00", "%0d%0a", "null", "true", "[]", "{}", "\"", "'", ";", ",",
        "<think>", "</think>", "<mood:calm>", "<mood:UNKNOWN>", "<mood:calm",
        "<world_action>", "</world_action>", "<note_draft>", "</note_draft>",
        "<gallery_filter>", "</gallery_filter>", "<memory_story>", "</memory_story>"
    )

    private fun addViolation(target: MutableList<String>, message: String) {
        if (target.size < 12) target.add(message)
    }

    private fun Random.weirdString(maxTokens: Int = 12): String = buildString {
        val count = nextInt(0, maxTokens + 1)
        repeat(count) { append(weirdPool[nextInt(weirdPool.size)]) }
    }

    private fun Random.splitRandom(text: String): List<String> {
        if (text.isEmpty()) return if (nextBoolean()) listOf("") else emptyList()
        val chunks = mutableListOf<String>()
        var index = 0
        while (index < text.length) {
            val length = if (nextInt(4) == 0) 1 else nextInt(1, 6)
            val end = minOf(text.length, index + length)
            chunks.add(text.substring(index, end))
            index = end
        }
        if (nextInt(5) == 0) chunks.add(0, "")
        if (nextInt(5) == 0) chunks.add("")
        return chunks
    }

    private fun Random.randomEndpoint(): String {
        val pool = listOf(
            "", "   ", "https://api.example.com/v1", "HTTPS://API.EXAMPLE.COM/v1",
            "https://api.example.com:443/v1", "https://api.example.com/path?x=1",
            "https://api.example.com/path#frag", "http://api.example.com/v1",
            java.net.URI("https", "user:pass", "api.example.com", -1, "/v1", null, null).toASCIIString(), "https://user@api.example.com/v1",
            "https://@api.example.com/v1", "https://127.0.0.1:8443/v1",
            "https://[::1]:8443/v1", "https://例子.测试/v1", "not a url", "ftp://api.example.com",
            "https://api.example.com\\evil/v1", "https://api.example.com/v1?",
            "https://api.example.com/v1#", "https://api.example.com/v1\n",
            "\u0000https://api.example.com", "https://api.example.com/" + "a".repeat(80),
            "javascript:alert(1)", "https://evil.example@api.example.com/v1"
        )
        return pool[nextInt(pool.size)]
    }

    private fun Random.randomModel(): String {
        val pool = listOf("", " ", "model-x", "deepseek-chat", "模型-1", "\u0000", "x".repeat(120), " gpt-4o ")
        return pool[nextInt(pool.size)]
    }

    private fun Random.randomBrainConfig(): BrainConfig = BrainConfig(
        endpoint = randomEndpoint(),
        model = randomModel(),
        reasoningEffort = ReasoningEffort.entries[nextInt(ReasoningEffort.entries.size)]
    )

    private fun Random.randomAgentOutput(): String {
        val toolNames = AgentTool.entries.map { it.name }
        return when (nextInt(10)) {
            0 -> weirdString(20)
            1 -> {
                val tool = toolNames[nextInt(toolNames.size)]
                val arg = weirdString(4)
                "$tool $arg"
            }
            2 -> {
                val tool = toolNames[nextInt(toolNames.size)]
                val arg = listOf("", "1", "0", "101", "-1", "2147483648", "a\tb", "👍", "明天下午有哪些空档？", "x".repeat(nextInt(0, 120)))[nextInt(10)]
                if (arg.isEmpty()) tool else "$tool $arg"
            }
            3 -> "WRITE\n" + listOf(
                "请把邮箱发给谁？", "请把邮箱\r发给谁？", "请提供邮箱地址？", "发给谁？",
                "请把邮箱发给 user@example.com？", "密码是啥？", "请把邮箱发给谁?\n第二行？"
            )[nextInt(7)]
            4 -> "CHAT " + listOf("", "👍", "❤️", "😄", "🎉", "🤔", "🙂", "ok")[nextInt(8)]
            5 -> "READ " + listOf("", "1", "100", "101", "0", "-5", "1\t", "999999999999")[nextInt(8)]
            6 -> "SEARCH " + weirdString(3)
            7 -> "CALENDAR " + listOf("", "今天", "明天下午有哪些空档？", "今天三点有空吗？", "x".repeat(60), "明天\r下午三点有空吗？")[nextInt(6)]
            else -> toolNames[nextInt(toolNames.size)]
        }
    }

    private fun Random.randomInputText(): String = when (nextInt(5)) {
        0 -> weirdString(20)
        1 -> "请帮我搜索 " + weirdString(5)
        2 -> "邮箱 someone@example.com " + weirdString(4)
        3 -> "a\tb\r\nc " + weirdString(3)
        else -> "明天下午有哪些空档？"
    }

    // ---------------------------------------------------------------------
    // 1. AccountTools.parseWallets
    // ---------------------------------------------------------------------

    private fun Random.randomWalletPayload(): Pair<String, List<Wallet>> {
        val expected = mutableListOf<Wallet>()
        val arms = listOf("normal_wallets", "bonus_wallets")
        val parts = arms.map { name ->
            val rows = mutableListOf<String>()
            repeat(nextInt(0, 3)) {
                val currency = if (nextBoolean()) "CNY" else "USD"
                val amount = listOf(
                    "0", "0.000", "1.2300", "100", "-5.50", "1e2", "1e-32", "9".repeat(48)
                )[nextInt(8)]
                expected.add(Wallet(currency, BigDecimal(amount).stripTrailingZeros().toPlainString(), name == "bonus_wallets"))
                rows.add("""{"currency":"$currency","balance":"$amount"}""")
            }
            "\"$name\":[${rows.joinToString(",")}]"
        }
        return """{"code":0,"data":{"biz_code":0,"biz_data":{${parts.joinToString(",")}}}}""" to expected
    }

    private fun Random.mutateJson(base: String): String {
        var text = base
        val jsonChars = "{}[]\":,0123456789.eE+-abcXYZ_ normal_walletsbonus_currencybalancecodebiz_data\u0000\u001F\u202E\u2066\uFFFD\\/"
        repeat(nextInt(1, 6)) {
            if (text.isEmpty()) {
                text = weirdString(8)
            } else {
                val index = nextInt(text.length + 1)
                when (nextInt(6)) {
                    0 -> if (index < text.length) text = text.removeRange(index, index + 1)
                    1 -> text = text.substring(0, index) + jsonChars[nextInt(jsonChars.length)] + text.substring(index)
                    2 -> if (index < text.length) {
                        text = text.substring(0, index) + jsonChars[nextInt(jsonChars.length)] + text.substring(index + 1)
                    }
                    3 -> text = text.substring(0, index)
                    4 -> text = text + weirdString(6)
                    else -> {
                        val pos = nextInt(text.length)
                        text = text.substring(0, pos) + weirdString(3) + text.substring(pos)
                    }
                }
            }
        }
        return text
    }

    private fun inspectWalletRaw(raw: String, violations: MutableList<String>) {
        val wallets = try {
            parseWallets(raw)
        } catch (t: Throwable) {
            val controlled = t is BrowserSignIn.Denied ||
                t is IllegalArgumentException || t is IllegalStateException
            if (!controlled) {
                addViolation(violations, "parseWallets unexpected ${t::class.simpleName}: ${t.message} input=${raw.take(100)}")
            }
            return
        }
        if (wallets.any { it.currency !in setOf("CNY", "USD") }) {
            addViolation(violations, "parseWallets returned illegal currency: $wallets")
        }
        if (wallets.any { it.amount.isEmpty() || it.amount.any { ch -> ch == 'e' || ch == 'E' } }) {
            addViolation(violations, "parseWallets returned non-plain amount: $wallets")
        }
    }

    @Test
    fun fuzzParseWalletsMalformedJsonAndInvariants() {
        val r = Random(20261220L)
        val violations = mutableListOf<String>()

        val validSample = """{"code":0,"data":{"biz_code":0,"biz_data":{"normal_wallets":[{"currency":"CNY","balance":"1.2300"}],"bonus_wallets":[]}}}"""
        val targeted = listOf(
            "", "   ", "{}", "[]", "null", "true",
            "{\"code\":40003}",
            "{\"code\":0}",
            "{\"code\":0,\"data\":{}}",
            "{\"code\":0,\"data\":{\"biz_code\":0}}",
            "{\"code\":0,\"data\":{\"biz_code\":0,\"biz_data\":{}}}",
            "{\"code\":0,\"data\":{\"biz_code\":0,\"biz_data\":{\"normal_wallets\":[],\"bonus_wallets\":[]}}}",
            validSample.replace("\"CNY\"", "\"EUR\""),
            validSample.replace("1.2300", "1,000"),
            validSample.replace("1.2300", "1e33"),
            validSample.replace("1.2300", "NaN"),
            validSample.replace("1.2300", "9".repeat(49)),
            "\u0000", "😀", "\uD800", "\u202E", "<script>",
            "{\"code\":0,\"data\":{\"biz_code\":0,\"biz_data\":" + "[".repeat(64) + "0" + "]".repeat(64) + "}}"
        )

        // Explicitly validate the 40003 denial path.
        try {
            parseWallets("{\"code\":40003}")
            addViolation(violations, "code=40003 did not throw BrowserSignIn.Denied")
        } catch (_: BrowserSignIn.Denied) {
            // expected
        } catch (t: Throwable) {
            addViolation(violations, "code=40003 threw ${t::class.simpleName} instead of Denied")
        }

        repeat(300) { round ->
            if (round < targeted.size) {
                inspectWalletRaw(targeted[round], violations)
            } else if (round % 5 == 0) {
                val (raw, expected) = r.randomWalletPayload()
                try {
                    val got = parseWallets(raw)
                    if (got != expected) {
                        addViolation(violations, "valid wallet payload mismatch: raw=$raw got=$got expected=$expected")
                    }
                } catch (t: Throwable) {
                    addViolation(violations, "valid wallet payload threw ${t::class.simpleName}: $raw")
                }
            } else {
                val base = if (round % 3 == 0) validSample else r.randomWalletPayload().first
                inspectWalletRaw(r.mutateJson(base), violations)
            }
        }

        val tools = AccountTool.entries
        if (tools.any { !it.url.startsWith("https://") }) {
            addViolation(violations, "AccountTool contains non-HTTPS endpoint")
        }

        assertTrue(buildString {
            append("parseWallets fuzz violations:\n")
            violations.forEach { append(" - ").append(it).append('\n') }
        }, violations.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 2. AgentIntent
    // ---------------------------------------------------------------------

    private fun evaluateAgentOutput(
        output: String, input: String, home: Boolean, r: Random, violations: MutableList<String>
    ) {
        val parsed = try {
            AgentIntent.parse(output, input, home)
        } catch (t: Throwable) {
            addViolation(violations, "AgentIntent.parse threw ${t::class.simpleName} for output=${output.take(80)}")
            return
        }

        if (parsed != null) {
            if ((parsed.argument + parsed.question).any { it.isISOControl() }) {
                addViolation(
                    violations,
                    "AgentIntent.parse accepted ISO control chars: tool=${parsed.tool} arg=${parsed.argument.take(40)} question=${parsed.question.take(40)}"
                )
            }
            if (home && parsed.tool in setOf(
                    AgentTool.DAY, AgentTool.DOCUMENT, AgentTool.AUTHOR, AgentTool.CONTENT, AgentTool.SUBJECT
                )) {
                addViolation(violations, "AgentIntent.parse allowed home-forbidden tool ${parsed.tool}")
            }
            if (!home && parsed.tool in setOf(
                    AgentTool.STATUS, AgentTool.BRIEF, AgentTool.CONTROL,
                    AgentTool.VISIT, AgentTool.CODE, AgentTool.TERMINAL, AgentTool.DEVOPS
                )) {
                addViolation(violations, "AgentIntent.parse allowed non-home-forbidden tool ${parsed.tool}")
            }
            if (parsed.question.isNotEmpty()) {
                if (parsed.tool != AgentTool.WRITE) {
                    addViolation(violations, "AgentIntent.parse accepted question for ${parsed.tool}")
                }
                if (parsed.question.length > 70 || parsed.question.last() !in "？?") {
                    addViolation(violations, "AgentIntent.parse accepted malformed question: ${parsed.question.take(80)}")
                }
            }
            when (parsed.tool) {
                AgentTool.CHAT -> {
                    if (parsed.argument.isNotEmpty() && (home || parsed.argument !in setOf("👍", "❤️", "😄", "🎉", "🤔"))) {
                        addViolation(violations, "AgentIntent.parse accepted invalid CHAT arg=${parsed.argument}")
                    }
                }
                AgentTool.READ, AgentTool.REPLY -> {
                    if (parsed.argument.isNotEmpty() && parsed.argument.toIntOrNull() !in 1..100) {
                        addViolation(violations, "AgentIntent.parse accepted invalid READ/REPLY arg=${parsed.argument}")
                    }
                }
                AgentTool.CALENDAR -> if (parsed.argument.length !in 2..48) {
                    addViolation(violations, "AgentIntent.parse accepted invalid CALENDAR length")
                }
                AgentTool.SEARCH -> if (parsed.argument.isEmpty() || parsed.argument !in input) {
                    addViolation(violations, "AgentIntent.parse accepted SEARCH arg not in input")
                }
                else -> if (parsed.argument.isNotEmpty()) {
                    addViolation(violations, "AgentIntent.parse accepted unexpected arg for ${parsed.tool}")
                }
            }

            try {
                val plan = parsed.plan(r.nextInt(-2, 12), r.nextInt(-2, 12))
                if (parsed.tool == AgentTool.READ || parsed.tool == AgentTool.REPLY) {
                    if (plan is NimPlan.Read) {
                        val follow = plan.follow
                        if (follow != null && follow.index < 0) {
                            addViolation(violations, "plan returned negative read index")
                        }
                    }
                }
            } catch (t: Throwable) {
                addViolation(violations, "AgentIntent.plan threw ${t::class.simpleName}: ${t.message} tool=${parsed.tool} arg=${parsed.argument.take(60)}")
            }
            try {
                parsed.errand(input)
            } catch (t: Throwable) {
                addViolation(violations, "AgentIntent.errand threw ${t::class.simpleName}: ${t.message}")
            }
        }
    }

    private fun Random.addressCandidate(): String {
        val locals = listOf("a", "foo.bar+tag", ".leading", "trailing.", "a..b", "x".repeat(65), "用户", "a\tb", "", "a b")
        val domains = listOf("example.com", "sub.example.co", "b", "b.c", "-bad.com", "bad-.com", "exa_mple.com", "例子.测试", "a.b.c.d", "x".repeat(70) + ".com")
        val boundaryL = listOf("", " ", "<", "(", ":", ",", "x", ">", "\"", "（", "邮箱")
        val boundaryR = listOf("", " ", ">", ")", ",", ".", "!", "?", "x", "，", "。", "@", "\t", "\u0000")
        return buildString {
            append(boundaryL[nextInt(boundaryL.size)])
            append(locals[nextInt(locals.size)])
            append('@')
            append(domains[nextInt(domains.size)])
            append(boundaryR[nextInt(boundaryR.size)])
            if (nextInt(5) == 0) append("@second.com")
            if (nextInt(6) == 0) append("../etc/passwd")
        }
    }

    @Test
    fun fuzzAgentIntentParseAddressAndPrivacy() {
        val r = Random(20261221L)
        val violations = mutableListOf<String>()

        val targeted = listOf(
            Triple("WRITE\n请把邮箱\r发给谁？", "写邮件", false),
            Triple("SEARCH a\tb", "a\tb", false),
            Triple("CHAT 👍", "hi", false),
            Triple("CHAT 👍", "hi", true),
            Triple("READ 1", "hi", false),
            Triple("READ 0", "hi", false),
            Triple("READ 101", "hi", false),
            Triple("CALENDAR 明天下午有哪些空档？", "hi", false),
            Triple("WRITE\n请把邮箱发给谁？", "写邮件", false),
            Triple("CHAR " + "😀", "hi", false)
        )
        targeted.forEach { (output, input, home) ->
            evaluateAgentOutput(output, input, home, r, violations)
        }

        repeat(400) { round ->
            val output = if (round % 3 == 0) r.randomAgentOutput() else r.weirdString(10)
            val input = r.randomInputText()
            if (round % 4 == 0) {
                val home = r.nextBoolean()
                evaluateAgentOutput(output, input, home, r, violations)
            }

            val candidate = if (round % 2 == 0) r.addressCandidate() else r.weirdString(12)
            val address = try {
                AgentIntent.addressIn(candidate)
            } catch (t: Throwable) {
                addViolation(violations, "addressIn threw ${t::class.simpleName} for ${candidate.take(80)}")
                null
            }
            if (address != null) {
                if (!MailDraft.validAddress(address) || address !in candidate) {
                    addViolation(violations, "addressIn returned invalid/foreign address=$address from=${candidate.take(80)}")
                }
            }

            try {
                AgentIntent.privateTurn(candidate)
                AgentIntent.prompt("正在写信 " + r.weirdString(4), r.nextBoolean())
                val shareable = AgentIntent.shareable(candidate)
                if (shareable && ('@' in candidate || AgentIntent.privateTurn(candidate))) {
                    addViolation(violations, "shareable accepted private text=${candidate.take(80)}")
                }
                if (shareable && (candidate.length !in 1..600)) {
                    addViolation(violations, "shareable accepted invalid length")
                }
            } catch (t: Throwable) {
                addViolation(violations, "AgentIntent privacy helper threw ${t::class.simpleName}: ${t.message}")
            }

            for (request in listOf(null, HomeMailRequest.newLetter())) {
                val modelText = try {
                    AgentIntent.modelText(candidate, request)
                } catch (t: Throwable) {
                    addViolation(violations, "modelText threw ${t::class.simpleName}: ${t.message}")
                    null
                }
                if (modelText != null) {
                    if ('@' in modelText || !AgentIntent.shareable(modelText)) {
                        addViolation(violations, "modelText returned non-shareable/unredacted text=${modelText.take(80)}")
                    }
                    val email = AgentIntent.addressIn(candidate)
                    if (email != null && email != candidate && email in modelText) {
                        addViolation(violations, "modelText leaked email $email")
                    }
                }
            }
        }

        assertTrue(buildString {
            append("AgentIntent fuzz violations:\n")
            violations.forEach { append(" - ").append(it).append('\n') }
        }, violations.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 3. BrainModels
    // ---------------------------------------------------------------------

    @Test
    fun fuzzBrainModelsVisionAndEligibility() {
        val r = Random(20261222L)
        val violations = mutableListOf<String>()

        val nonAccountTarget = VisionTarget.from(BrainConfig("https://api.example.com/v1", "vision-model"))
        val accountTarget = VisionTarget.account("login")
        val mimeChoices = listOf("image/jpeg", "image/jpg", "IMAGE/JPEG", "", "image/png", "\u0000")
        val dataChoices = listOf("", " ", "QQ==", "A".repeat(64), "\u0000", "😀")

        fun checkEligibility(request: BrainRequest, label: String) {
            val validVision = try {
                request.validVisionTurn()
            } catch (t: Throwable) {
                addViolation(violations, "validVisionTurn threw ${t::class.simpleName}: ${t.message} ($label)")
                false
            }
            if (validVision) {
                if (!request.isVision || request.approvedVision == null || request.homeText || request.accountDream) {
                    addViolation(violations, "validVisionTurn true but flags inconsistent ($label)")
                }
                val last = request.turns.lastOrNull()
                if (last == null || last.role != ChatRole.USER || last.images.isEmpty() ||
                    request.turns.dropLast(1).any { it.role != ChatRole.SYSTEM || it.images.isNotEmpty() } ||
                    last.images.any { it.mimeType != "image/jpeg" || it.base64Data.isBlank() }
                ) {
                    addViolation(violations, "validVisionTurn violated structural invariant ($label)")
                }
            }
            val eligible = try {
                request.eligibleForAccount()
            } catch (t: Throwable) {
                addViolation(violations, "eligibleForAccount threw ${t::class.simpleName}: ${t.message} ($label)")
                false
            }
            if (eligible) {
                if (request.approvedVision != null) {
                    if (!request.approvedVision.isAccount || !validVision) {
                        addViolation(violations, "eligibleForAccount vision mismatch ($label)")
                    }
                } else {
                    if (request.turns.any { it.images.isNotEmpty() }) {
                        addViolation(violations, "eligibleForAccount accepted image turns without vision ($label)")
                    }
                    // DeepSeekChat.messages requires a trailing USER turn; eligibility must agree.
                    if (request.turns.lastOrNull()?.role != ChatRole.USER) {
                        addViolation(
                            violations,
                            "eligibleForAccount true without trailing USER turn (turns=${request.turns.map { it.role }}, " +
                                "homeText=${request.homeText}, accountDream=${request.accountDream}, purpose=${request.purpose})"
                        )
                    }
                }
            }
        }

        // Guaranteed edge cases matching the invariant above.
        checkEligibility(BrainRequest(turns = emptyList(), homeText = true, purpose = BrainPurpose.CHAT), "empty-home")
        checkEligibility(
            BrainRequest(turns = listOf(ChatTurn(ChatRole.SYSTEM, "sys")), homeText = true, purpose = BrainPurpose.CHAT),
            "system-only-home"
        )
        checkEligibility(
            BrainRequest(
                turns = listOf(ChatTurn(ChatRole.USER, "u"), ChatTurn(ChatRole.ASSISTANT, "a")),
                homeText = true, purpose = BrainPurpose.CHAT
            ),
            "assistant-tail-home"
        )
        checkEligibility(
            BrainRequest(turns = emptyList(), accountDream = true, purpose = BrainPurpose.MEMORY_DREAM),
            "empty-dream"
        )

        repeat(300) { round ->
            val moodInput = if (round % 2 == 0) r.weirdString(6) else listOf("CALM", " calm\n", "WARM", "curious", "PLAYFUL", "focused", "unknown", "")[r.nextInt(8)]
            try {
                val mood = Mood.fromKey(moodInput)
                if (mood != null) {
                    if (mood.key != moodInput.trim().lowercase()) {
                        addViolation(violations, "Mood.fromKey mismatch input=$moodInput -> $mood")
                    }
                    if (Mood.fromKey("  " + mood.key.uppercase() + "\n") != mood) {
                        addViolation(violations, "Mood.fromKey not case/whitespace idempotent for $mood")
                    }
                }
            } catch (t: Throwable) {
                addViolation(violations, "Mood.fromKey threw ${t::class.simpleName} for $moodInput")
            }

            val turns = mutableListOf<ChatTurn>()
            repeat(r.nextInt(0, 5)) {
                val role = ChatRole.entries[r.nextInt(ChatRole.entries.size)]
                val images = if (r.nextInt(3) == 0) {
                    List(r.nextInt(0, 4)) {
                        ImageAttachment(mimeChoices[r.nextInt(mimeChoices.size)], dataChoices[r.nextInt(dataChoices.size)])
                    }
                } else emptyList()
                turns.add(ChatTurn(role, r.weirdString(4), images))
            }
            val purpose = BrainPurpose.entries[r.nextInt(BrainPurpose.entries.size)]
            val approved = when (r.nextInt(3)) {
                0 -> null
                1 -> nonAccountTarget
                else -> accountTarget
            }
            val request = BrainRequest(
                turns = turns,
                purpose = purpose,
                homeText = r.nextBoolean(),
                accountDream = r.nextBoolean(),
                approvedVision = approved,
                compareFrames = r.nextBoolean()
            )
            checkEligibility(request, "round-$round")
            try {
                if (request.isVision != (purpose == BrainPurpose.GALLERY_AGENT ||
                        purpose == BrainPurpose.GALLERY_INDEX || purpose == BrainPurpose.LIVE_VISION)) {
                    addViolation(violations, "isVision inconsistent with purpose $purpose")
                }
                if (request.wantsAccount != (request.homeText || request.accountDream || approved?.isAccount == true)) {
                    addViolation(violations, "wantsAccount inconsistent")
                }
            } catch (t: Throwable) {
                addViolation(violations, "BrainRequest property threw ${t::class.simpleName}: ${t.message}")
            }

            val targetConfig = BrainConfig(r.randomEndpoint(), r.randomModel())
            try {
                val target = VisionTarget.from(targetConfig)
                if (target != null) {
                    if (!target.origin.startsWith("https://") || target.model.isBlank()) {
                        addViolation(violations, "VisionTarget.from returned insecure/blank target from $targetConfig")
                    }
                    if (!target.matches(target) || target.matches(null)) {
                        addViolation(violations, "VisionTarget.matches self/null invariant broken")
                    }
                }
            } catch (t: Throwable) {
                addViolation(violations, "VisionTarget.from threw ${t::class.simpleName} for $targetConfig")
            }
        }

        assertTrue(buildString {
            append("BrainModels fuzz violations:\n")
            violations.forEach { append(" - ").append(it).append('\n') }
        }, violations.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 4. ThinkBlockStripper
    // ---------------------------------------------------------------------

    private fun streamThink(chunks: List<String>): String {
        val stripper = ThinkBlockStripper()
        val out = StringBuilder()
        for (chunk in chunks) out.append(stripper.feed(chunk))
        out.append(stripper.flush())
        return out.toString()
    }

    @Test
    fun fuzzThinkBlockStripperChunkBoundariesAndFlush() {
        val r = Random(20261223L)
        val violations = mutableListOf<String>()

        val segments = listOf(
            "alpha", "beta", " ", "\n", "😀", "\u0000",
            "<think>", "</think>", "<THINK>", "</THiNk>",
            "<think >", "<think", "</think", "<think<think>",
            "<think>SECRET_MARKER</think>", "<think>SECRET_MARKER",
            "</think>visible"
        )
        val hiddenRegex = Regex("(?i)<think>SECRET_MARKER</think>")

        // Out-of-order state machine: flush() should leave a reusable/reset filter.
        val resetProbe = ThinkBlockStripper()
        val beforeFlush = resetProbe.feed("<think>hidden")
        val flushed = resetProbe.flush()
        val afterFlush = resetProbe.feed("visible") + resetProbe.flush()
        if (beforeFlush.isNotEmpty() || flushed.isNotEmpty()) {
            addViolation(violations, "ThinkBlockStripper leaked hidden text on flush: before=$beforeFlush flushed=$flushed")
        }
        if (afterFlush != "visible") {
            addViolation(violations, "ThinkBlockStripper.flush did not reset inThink (after flush stream('visible')='$afterFlush')")
        }

        val targeted = listOf(
            "plain",
            "<think>SECRET_MARKER</think>visible",
            "<THINK>SECRET_MARKER</THINK>visible",
            "a<think>SECRET_MARKER</think>b",
            "a<thi",
            "a<think>SECRET_MARKER</think>b<think>SECRET_MARKER</think>c",
            "unclosed<think>SECRET_MARKER",
            "</think>outside"
        )
        targeted.forEach { text ->
            val whole = streamThink(listOf(text))
            val charByChar = streamThink(text.map { it.toString() })
            val randomSplit = streamThink(r.splitRandom(text))
            if (whole != charByChar || whole != randomSplit) {
                addViolation(violations, "ThinkBlockStripper chunk invariance broken: text='$text' whole='$whole' char='$charByChar' split='$randomSplit'")
            }
            if (hiddenRegex.containsMatchIn(text) && "SECRET_MARKER" in whole) {
                addViolation(violations, "ThinkBlockStripper leaked SECRET_MARKER for '$text'")
            }
        }

        repeat(300) { round ->
            val text = buildString {
                repeat(r.nextInt(0, 14)) { append(segments[r.nextInt(segments.size)]) }
            }
            val whole = try {
                streamThink(listOf(text))
            } catch (t: Throwable) {
                addViolation(violations, "ThinkBlockStripper whole threw ${t::class.simpleName}: ${t.message}")
                ""
            }
            val char = try {
                streamThink(text.map { it.toString() })
            } catch (t: Throwable) {
                addViolation(violations, "ThinkBlockStripper char threw ${t::class.simpleName}: ${t.message}")
                ""
            }
            val split = try {
                streamThink(r.splitRandom(text))
            } catch (t: Throwable) {
                addViolation(violations, "ThinkBlockStripper split threw ${t::class.simpleName}: ${t.message}")
                ""
            }
            if (whole != char || whole != split) {
                addViolation(violations, "ThinkBlockStripper round-$round chunk mismatch: text='${text.take(120)}' whole='$whole' char='$char' split='$split'")
            }
            if (hiddenRegex.containsMatchIn(text) && "SECRET_MARKER" in whole.replace("<", "")) {
                addViolation(violations, "ThinkBlockStripper round-$round leaked marker for '${text.take(120)}'")
            }
        }

        assertTrue(buildString {
            append("ThinkBlockStripper fuzz violations:\n")
            violations.forEach { append(" - ").append(it).append('\n') }
        }, violations.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 5. MoodTagParser
    // ---------------------------------------------------------------------

    private fun streamMood(chunks: List<String>): Pair<Mood?, String> {
        val parser = MoodTagParser()
        var mood: Mood? = null
        val text = StringBuilder()
        for (chunk in chunks) {
            val parsed = parser.feed(chunk)
            if (parsed.mood != null) mood = parsed.mood
            text.append(parsed.text)
        }
        val tail = parser.flush()
        if (tail.mood != null) mood = tail.mood
        text.append(tail.text)
        return mood to text.toString()
    }

    @Test
    fun fuzzMoodTagParserChunkBoundariesAndStripAll() {
        val r = Random(20261224L)
        val violations = mutableListOf<String>()

        val targeted = listOf(
            "", "plain", "<mood:calm>hi", "  <mood:calm>hi", "  <b>x", "  hi",
            "<mood:calm>  hi", "<mood:calm>\thi", "a<mood:CALM>b<mood:warm>c",
            "<mood:unknown>keep", "x<mood:ca", "<m", "<mo", "<mood:", "<mood:calm",
            "<mood:" + " ".repeat(30) + "calm>hi",
            "<mood:\n" + " ".repeat(32) + "warm>\ntext",
            "text\u0000<mood:playful>😀"
        )

        // flush() on a partial tag should release the buffered text only once.
        val partialParser = MoodTagParser()
        val held = partialParser.feed("<mood:ca")
        val flushed = partialParser.flush()
        val flushedAgain = partialParser.flush()
        if (held.text.isNotEmpty() || held.mood != null || flushed.text != "<mood:ca" || flushed.mood != null || flushedAgain.text.isNotEmpty()) {
            addViolation(violations, "MoodTagParser partial flush invariant broken: held=$held flushed=$flushed again=$flushedAgain")
        }

        fun checkMoodCase(text: String, label: String) {
            val whole = try { streamMood(listOf(text)) } catch (t: Throwable) {
                addViolation(violations, "MoodTagParser whole threw ${t::class.simpleName}: ${t.message} ($label)")
                return
            }
            val char = try { streamMood(text.map { it.toString() }) } catch (t: Throwable) {
                addViolation(violations, "MoodTagParser char threw ${t::class.simpleName}: ${t.message} ($label)")
                return
            }
            val split = try { streamMood(r.splitRandom(text)) } catch (t: Throwable) {
                addViolation(violations, "MoodTagParser split threw ${t::class.simpleName}: ${t.message} ($label)")
                return
            }
            if (whole != char || whole != split) {
                addViolation(violations, "MoodTagParser chunk invariance broken ($label): text='${text.take(100)}' whole=$whole char=$char split=$split")
            }
            val stripped = try { MoodTagParser.stripAll(text) } catch (t: Throwable) {
                addViolation(violations, "MoodTagParser.stripAll threw ${t::class.simpleName}: ${t.message} ($label)")
                return
            }
            if (whole.first != stripped.first || char.first != stripped.first) {
                addViolation(violations, "MoodTagParser stream/stripAll mood mismatch ($label): text='${text.take(100)}' whole=${whole.first} char=${char.first} strip=${stripped.first}")
            }
        }

        targeted.forEachIndexed { index, text -> checkMoodCase(text, "target-$index") }

        // Deterministic chunk-boundary case: leading whitespace before '<' must not depend on split.
        val wholeLeading = streamMood(listOf("  <b>x"))
        val splitLeading = streamMood(listOf("  <", "b>x"))
        if (wholeLeading != splitLeading) {
            addViolation(violations, "MoodTagParser split after '<' changed leading whitespace: whole=$wholeLeading split=$splitLeading")
        }
        // Deterministic long-whitespace mood tag: single token vs streamed split.
        val longTag = "<mood:" + " ".repeat(30) + "calm>hi"
        val longWhole = streamMood(listOf(longTag))
        val longChar = streamMood(longTag.map { it.toString() })
        if (longWhole != longChar) {
            addViolation(violations, "MoodTagParser long-whitespace mood tag differs when streamed: whole=$longWhole char=$longChar")
        }

        val segments = listOf(
            "text", " ", "\n", "\t", "😀", "\u0000",
            "<mood:calm>", "<mood:WARM>", "<mood:curious>", "<mood: unknown>",
            "<mood:calm", "<mood:", "<m", "<", "<other>", "</mood:calm>",
            "<mood:" + " ".repeat(30) + "calm>", "<mood:playful>"
        )
        repeat(300) { round ->
            val text = buildString {
                repeat(r.nextInt(0, 10)) { append(segments[r.nextInt(segments.size)]) }
            }
            checkMoodCase(text, "round-$round")
        }

        assertTrue(buildString {
            append("MoodTagParser fuzz violations:\n")
            violations.forEach { append(" - ").append(it).append('\n') }
        }, violations.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 6. ActionTagMask
    // ---------------------------------------------------------------------

    @Test
    fun fuzzActionTagMaskCompletedAndPartialBoundaries() {
        val r = Random(20261225L)
        val violations = mutableListOf<String>()
        val payload = "PAYLOAD_9182"

        val lowerCases = listOf(
            "<world_action>$payload</world_action>",
            "<note_draft>$payload</note_draft>",
            "<gallery_filter>$payload</gallery_filter>",
            "<memory_story id=\"x\">$payload</memory_story>"
        )
        lowerCases.forEach { tag ->
            val input = "before $tag after"
            val out = try { ActionTagMask.maskForDisplay(input) } catch (t: Throwable) {
                addViolation(violations, "ActionTagMask threw ${t::class.simpleName}: ${t.message}")
                input
            }
            if (payload in out) {
                addViolation(violations, "ActionTagMask leaked completed lowercase action payload: input=$input output=$out")
            }
        }

        // Case-insensitivity: the partial-prefix logic is ignoreCase, completed removal should agree.
        val upperCases = listOf(
            "<WORLD_ACTION>$payload</WORLD_ACTION>",
            "<Note_Draft>$payload</Note_Draft>",
            "<GALLERY_FILTER>$payload</GALLERY_FILTER>",
            "<MEMORY_STORY id=\"x\">$payload</MEMORY_STORY>"
        )
        upperCases.forEach { tag ->
            val out = try { ActionTagMask.maskForDisplay(tag) } catch (t: Throwable) {
                addViolation(violations, "ActionTagMask threw on uppercase ${t::class.simpleName}: ${t.message}")
                tag
            }
            if (payload in out) {
                addViolation(violations, "ActionTagMask leaked completed mixed-case action payload: input=$tag output=$out")
            }
        }

        // Unrelated tags that merely share a prefix must not truncate normal display text.
        val unrelated = listOf(
            "Use <gallery_filtering> now",
            "Check <note_drafting> result",
            "See <world_actionable> item",
            "Read <memory_storybook> page"
        )
        unrelated.forEach { input ->
            val out = ActionTagMask.maskForDisplay(input)
            if (out != input) {
                addViolation(violations, "ActionTagMask truncated unrelated prefix text: input='$input' output='$out'")
            }
        }

        val pieces = listOf(
            "hello", " ", "world", "😀", "\u0000", "<", ">", "<b>bold</b>", "</world_action>",
            "<world_action>", "</world_action>", "<note_draft>", "</note_draft>",
            "<gallery_filter>", "</gallery_filter>", "<memory_story>", "</memory_story>",
            "<memory_story a=\"b\">", "<gallery_filtering>", "<note_drafting>", "$payload"
        )
        repeat(300) { round ->
            val input = buildString {
                repeat(r.nextInt(0, 9)) { append(pieces[r.nextInt(pieces.size)]) }
            }
            val first = try {
                ActionTagMask.maskForDisplay(input)
            } catch (t: Throwable) {
                addViolation(violations, "ActionTagMask round-$round threw ${t::class.simpleName}: ${t.message}")
                ""
            }
            val second = try {
                ActionTagMask.maskForDisplay(first)
            } catch (t: Throwable) {
                addViolation(violations, "ActionTagMask second pass threw ${t::class.simpleName}: ${t.message}")
                ""
            }
            if (first != second) {
                addViolation(violations, "ActionTagMask not idempotent: input='${input.take(100)}' first='$first' second='$second'")
            }
        }

        assertTrue(buildString {
            append("ActionTagMask fuzz violations:\n")
            violations.forEach { append(" - ").append(it).append('\n') }
        }, violations.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 7. ApiConnection + BrowserSignIn
    // ---------------------------------------------------------------------

    private class FakeSignInProvider(
        private val origin: HttpUrl
    ) : BrowserSignIn.Provider<String> {
        override val authorizationOrigin: HttpUrl get() = origin
        var cancels = 0
            private set
        override suspend fun cancel(verifier: String) {
            cancels++
        }
        override suspend fun begin(redirect: String, state: String, challengeS256: String): HttpUrl = origin
        override suspend fun exchange(redirect: String, code: String, verifier: String): String = "token"
    }

    private fun secureEndpointForTest(raw: String): Boolean {
        if (raw.isEmpty() || raw.any { it.isISOControl() || it.isWhitespace() }) return false
        val address = raw.toHttpUrlOrNull() ?: return false
        return address.isHttps && address.username.isEmpty() && address.password.isEmpty() &&
            address.query == null && address.fragment == null
    }

    private fun Random.randomOriginUrl(): HttpUrl? {
        val scheme = listOf("https", "http", "HTTPS", "ftp")[nextInt(4)]
        val user = if (nextInt(4) == 0) listOf("user:pass@", "user@", "@")[nextInt(3)] else ""
        val host = listOf("example.com", "127.0.0.1:8443", "[::1]:8443", "a.b", "example.com:8443")[nextInt(5)]
        val path = listOf("/", "/authorize", "", "//", "/oauth/callback")[nextInt(5)]
        val query = if (nextInt(4) == 0) listOf("?x=1", "?", "?a=b#c")[nextInt(3)] else ""
        val fragment = if (nextInt(4) == 0) listOf("#f", "#")[nextInt(2)] else ""
        return "$scheme://$user$host$path$query$fragment".toHttpUrlOrNull()
    }

    @Test
    fun fuzzApiConnectionAndBrowserSignIn() = runTest {
        val r = Random(20261226L)
        val violations = mutableListOf<String>()
        val browserSignIn = BrowserSignIn()

        // Explicit insecure endpoints must never trigger a secret read.
        val insecureEndpoints = listOf(
            "http://api.example.com/v1",
            java.net.URI("https", "user:pass", "api.example.com", -1, "/v1", null, null).toASCIIString(),
            "https://api.example.com/v1?x=1",
            "https://api.example.com/v1#frag",
            "not a url",
            ""
        )
        insecureEndpoints.forEach { endpoint ->
            val reads = mutableListOf<String>()
            try {
                val (cfg, key) = apiCredentials(
                    primary = { BrainConfig(endpoint, "model") },
                    vision = null,
                    read = { reads += it; "SECRET_KEY" }
                )
                if (key.isNotEmpty() || reads.isNotEmpty() || cfg.endpoint != endpoint) {
                    addViolation(violations, "apiCredentials leaked/read key for insecure endpoint '$endpoint' -> key='$key' reads=$reads")
                }
            } catch (t: Throwable) {
                addViolation(violations, "apiCredentials threw ${t::class.simpleName} for endpoint '$endpoint': ${t.message}")
            }
        }

        // Endpoints carrying ISO control characters (NUL/CR/LF/TAB) must fail closed,
        // even if OkHttp trims leading/trailing ASCII whitespace before parsing.
        val controlEndpoints = listOf(
            "\u0000https://api.example.com/v1",
            "https://api.example.com/v1\n",
            "https://api.example.com/v1\r\n",
            "\thttps://api.example.com/v1\r"
        )
        controlEndpoints.forEach { endpoint ->
            val reads = mutableListOf<String>()
            try {
                val (cfg, key) = apiCredentials(
                    primary = { BrainConfig(endpoint, "model") },
                    vision = null,
                    read = { reads += it; "SECRET_KEY" }
                )
                if (key.isNotEmpty() || reads.isNotEmpty() || cfg.endpoint != endpoint) {
                    addViolation(
                        violations,
                        "apiCredentials accepted control-char endpoint '$endpoint' -> key='$key' reads=$reads"
                    )
                }
            } catch (t: Throwable) {
                addViolation(violations, "apiCredentials threw ${t::class.simpleName} for control endpoint: ${t.message}")
            }
        }

        repeat(250) { round ->
            // ---- ApiConnection.apiCredentials fuzz ----
            val main = r.randomBrainConfig()
            val camera = if (r.nextBoolean()) null else r.randomBrainConfig()
            val keys = mapOf(
                SecretStore.KEY_BRAIN_API to if (r.nextBoolean()) "brain-key" else "",
                SecretStore.KEY_VISION_API to if (r.nextBoolean()) "vision-key" else ""
            )
            val reads = mutableListOf<String>()
            val togglePrimary = r.nextInt(8) == 0
            var primaryCalls = 0
            val primarySupplier: () -> BrainConfig = {
                primaryCalls++
                if (togglePrimary && primaryCalls > 1) main.copy(model = main.model + "_changed") else main
            }
            val visionSupplier: (() -> BrainConfig)? = if (camera == null) null else {
                val captured = camera
                val supplier: () -> BrainConfig = { captured }
                supplier
            }
            val expectedDestination = if (camera == null) main else main.copy(
                endpoint = camera.endpoint.ifBlank { main.endpoint },
                model = camera.model.ifBlank { main.model }
            )
            try {
                val (destination, key) = apiCredentials(
                    primary = primarySupplier,
                    vision = visionSupplier,
                    read = { slot -> reads += slot; keys[slot] ?: "" }
                )
                if (destination != expectedDestination) {
                    addViolation(violations, "apiCredentials destination mismatch: got=$destination expected=$expectedDestination")
                }
                    val destinationSecure = try {
                        secureEndpointForTest(destination.endpoint)
                    } catch (t: Throwable) {
                        addViolation(violations, "secureEndpointForTest threw ${t::class.simpleName}: ${t.message}")
                        false
                    }
                if (!destinationSecure) {
                    if (key.isNotEmpty()) {
                        addViolation(violations, "apiCredentials returned key='$key' for insecure destination '${destination.endpoint}'")
                    }
                    if (reads.isNotEmpty()) {
                        addViolation(violations, "apiCredentials read secrets=$reads before rejecting insecure destination '${destination.endpoint}'")
                    }
                }
                if (togglePrimary && key.isNotEmpty()) {
                    addViolation(violations, "apiCredentials did not fail closed when primary config changed mid-read")
                }
            } catch (t: Throwable) {
                addViolation(violations, "apiCredentials threw ${t::class.simpleName} for main=$main camera=$camera: ${t.message}")
            }

            // ---- ApiConnection.ApiChange.inspect fuzz ----
            val current = CoreSettings(brain = r.randomBrainConfig(), visionBrain = r.randomBrainConfig())
            val next = r.randomBrainConfig()
            val savedKey = r.nextBoolean()
            val visionKey = r.nextBoolean()
            val change = try {
                ApiChange.inspect(current, next, savedKey, visionKey)
            } catch (t: Throwable) {
                addViolation(violations, "ApiChange.inspect threw ${t::class.simpleName}: ${t.message}")
                null
            }
            if (change != null) {
                val nextSecure = try {
                    secureEndpointForTest(next.endpoint)
                } catch (t: Throwable) {
                    addViolation(violations, "ApiChange endpoint parse threw ${t::class.simpleName}: ${t.message}")
                    false
                }
                if (!nextSecure || next.model.isBlank()) {
                    if (change != ApiChange.INVALID) {
                        addViolation(violations, "ApiChange.inspect accepted invalid next=$next as $change")
                    }
                } else {
                    val sameOrigin = CoreHttp.sameSecureOrigin(current.brain.endpoint, next.endpoint)
                    val expected = if (!sameOrigin) {
                        when {
                            savedKey -> ApiChange.KEY_CONFLICT
                            visionKey && current.visionBrain.endpoint.isBlank() -> ApiChange.VISION_CONFLICT
                            else -> ApiChange.OK
                        }
                    } else ApiChange.OK
                    if (change != expected) {
                        addViolation(violations, "ApiChange.inspect mismatch current=${current.brain} vision=${current.visionBrain} next=$next savedKey=$savedKey visionKey=$visionKey got=$change expected=$expected")
                    }
                }
            }

            // ---- BrowserSignIn origin validation fuzz ----
            val origin = r.randomOriginUrl()
            if (origin != null) {
                val validOrigin = origin.isHttps && origin.encodedPath == "/" && origin.query == null &&
                    origin.username.isEmpty() && origin.password.isEmpty() && origin.fragment == null
                if (!validOrigin) {
                    val provider = FakeSignInProvider(origin)
                    var opened = false
                    try {
                        browserSignIn.signIn(provider, timeoutMs = 500L) {
                            opened = true
                            throw AssertionError("openBrowser must not be called for invalid origin")
                        }
                        addViolation(violations, "BrowserSignIn accepted invalid origin $origin")
                    } catch (_: IllegalArgumentException) {
                        // expected rejection; running flag must be reset in finally
                    } catch (t: Throwable) {
                        addViolation(violations, "BrowserSignIn invalid origin $origin threw ${t::class.simpleName}: ${t.message}")
                    }
                    if (opened) addViolation(violations, "BrowserSignIn opened browser for invalid origin $origin")
                }
            }
        }

        // Valid origin, begin() fails: cancel() must run and running flag must reset.
        val okOrigin = "https://example.com/".toHttpUrl()
        val cancelCount = AtomicInteger()
        val failingProvider = object : BrowserSignIn.Provider<String> {
            override val authorizationOrigin: HttpUrl = okOrigin
            override suspend fun cancel(verifier: String) {
                cancelCount.incrementAndGet()
            }
            override suspend fun begin(redirect: String, state: String, challengeS256: String): HttpUrl {
                throw IllegalStateException("begin-boom")
            }
            override suspend fun exchange(redirect: String, code: String, verifier: String): String = "token"
        }
        repeat(2) {
            try {
                browserSignIn.signIn(failingProvider, timeoutMs = 2_000L) {
                    throw AssertionError("openBrowser must not be called when begin fails")
                }
                addViolation(violations, "BrowserSignIn did not propagate begin failure")
            } catch (e: IllegalStateException) {
                if (e.message != "begin-boom") {
                    addViolation(violations, "BrowserSignIn begin failure wrong message/reset issue: ${e.message}")
                }
            } catch (t: Throwable) {
                addViolation(violations, "BrowserSignIn begin failure unexpected ${t::class.simpleName}: ${t.message}")
            }
        }
        if (cancelCount.get() != 2) {
            addViolation(violations, "BrowserSignIn cancel() calls expected 2, got ${cancelCount.get()}")
        }

        // Provider.begin() returning a different host must be rejected before opening the browser.
        val wrongHost = "https://evil.example/authorize".toHttpUrl()
        val wrongHostCancels = AtomicInteger()
        val wrongHostProvider = object : BrowserSignIn.Provider<String> {
            override val authorizationOrigin: HttpUrl = okOrigin
            override suspend fun cancel(verifier: String) {
                wrongHostCancels.incrementAndGet()
            }
            override suspend fun begin(redirect: String, state: String, challengeS256: String): HttpUrl = wrongHost
            override suspend fun exchange(redirect: String, code: String, verifier: String): String = "token"
        }
        try {
            browserSignIn.signIn(wrongHostProvider, timeoutMs = 2_000L) {
                throw AssertionError("openBrowser must not be called for foreign host redirect")
            }
            addViolation(violations, "BrowserSignIn accepted foreign host authorization URL")
        } catch (_: IllegalArgumentException) {
            // expected require() rejection
        } catch (t: Throwable) {
            addViolation(violations, "BrowserSignIn foreign host threw ${t::class.simpleName}: ${t.message}")
        }
        if (wrongHostCancels.get() != 1) {
            addViolation(violations, "BrowserSignIn foreign host did not call cancel once: ${wrongHostCancels.get()}")
        }

        assertTrue(buildString {
            append("ApiConnection/BrowserSignIn fuzz violations:\n")
            violations.forEach { append(" - ").append(it).append('\n') }
        }, violations.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 8. BrainRouter / BrainProvider.complete / inferIntent
    // ---------------------------------------------------------------------

    private class FakeBrainProvider(
        override val mode: BrainMode = BrainMode.CLOUD,
        private val ready: Boolean = true,
        private val chunks: List<BrainChunk> = emptyList(),
        private val deepSeek: Boolean = false,
        private val target: VisionTarget? = null
    ) : BrainProvider {
        var calls = 0
        override fun isReady(): Boolean = ready
        override fun servesDeepSeek(): Boolean = deepSeek
        override fun visionTarget(): VisionTarget? = target
        override fun stream(request: BrainRequest): Flow<BrainChunk> = flow {
            calls++
            for (chunk in chunks) emit(chunk)
        }
    }

    @Test
    fun fuzzBrainRouterProviderCompletionAndInferIntent() = runTest {
        val r = Random(20261227L)
        val violations = mutableListOf<String>()
        val hiddenRegex = Regex("(?i)<think>HIDDEN_X</think>")
        val moodRegex = Regex("(?i)<mood:calm>")

        val normalTurns = listOf(ChatTurn(ChatRole.SYSTEM, "sys"), ChatTurn(ChatRole.USER, "hello"))
        val tokenPool = listOf(
            "<think>HIDDEN_X</think>visible", "<think>", "HIDDEN_X", "</think>visible",
            "hello", " ", "\n", "😀", "\u0000", "<mood:calm>hi", "<mood:UNKNOWN>x", ""
        )

        repeat(250) { round ->
            val chunks = mutableListOf<BrainChunk>()
            repeat(r.nextInt(0, 8)) {
                when (r.nextInt(6)) {
                    0 -> chunks.add(BrainChunk.MoodShift(Mood.entries[r.nextInt(Mood.entries.size)]))
                    1 -> chunks.add(BrainChunk.Error("err-${r.nextInt(5)}"))
                    2 -> chunks.add(BrainChunk.Done)
                    else -> chunks.add(BrainChunk.Token(tokenPool[r.nextInt(tokenPool.size)]))
                }
            }
            val cloud = FakeBrainProvider(chunks = chunks, deepSeek = r.nextBoolean())
            val mimic = FakeBrainProvider(mode = BrainMode.MIMIC, ready = true, chunks = listOf(BrainChunk.Token("mimic")))
            val router = BrainRouter(cloud, mimic)
            val request = BrainRequest(
                turns = normalTurns,
                purpose = if (r.nextInt(4) == 0) BrainPurpose.MEMORY_DREAM else BrainPurpose.CHAT
            )

            val out = try {
                router.stream(request).toList()
            } catch (t: Throwable) {
                addViolation(violations, "BrainRouter.stream threw ${t::class.simpleName}: ${t.message}")
                emptyList()
            }
            // Tokens after Done are intentionally dropped by the router, so compare only active tokens.
            val activeTokens = chunks.takeWhile { it !is BrainChunk.Done }
                .filterIsInstance<BrainChunk.Token>().joinToString("") { it.text }
            val visibleText = out.filterIsInstance<BrainChunk.Token>().joinToString("") { it.text }
            // A marker appearing outside <think> tags is legitimately visible; only flag true hidden-block leaks.
            val outsideThink = Regex("(?is)<think>.*?</think>").replace(activeTokens, "")
            if (hiddenRegex.containsMatchIn(activeTokens) && "HIDDEN_X" !in outsideThink && "HIDDEN_X" in visibleText) {
                addViolation(violations, "BrainRouter leaked hidden think marker: provider='${activeTokens.take(120)}' visible='$visibleText'")
            }
            if (moodRegex.containsMatchIn(activeTokens) && moodRegex.containsMatchIn(visibleText)) {
                addViolation(violations, "BrainRouter leaked mood tag: provider='${activeTokens.take(120)}' visible='$visibleText'")
            }

            val completed = try {
                router.complete(request)
            } catch (t: Throwable) {
                addViolation(violations, "BrainRouter.complete threw ${t::class.simpleName}: ${t.message}")
                null
            }
            if (completed != null) {
                val err = out.filterIsInstance<BrainChunk.Error>().lastOrNull()?.message
                val sb = out.filterIsInstance<BrainChunk.Token>().joinToString("") { it.text }
                val expectedFailure = err != null && (sb.isEmpty() || request.purpose == BrainPurpose.MEMORY_DREAM)
                if (completed.isFailure != expectedFailure) {
                    addViolation(violations, "BrainRouter.complete success/failure mismatch: purpose=${request.purpose} err=$err sb='$sb' result=$completed")
                }
                if (!expectedFailure && completed.getOrNull() != sb) {
                    addViolation(violations, "BrainRouter.complete text mismatch: got='${completed.getOrNull()}' expected='$sb'")
                }
            }

            val direct = try {
                cloud.complete(request)
            } catch (t: Throwable) {
                addViolation(violations, "BrainProvider.complete threw ${t::class.simpleName}: ${t.message}")
                null
            }
            if (direct != null) {
                val rawErr = chunks.filterIsInstance<BrainChunk.Error>().lastOrNull()?.message
                val rawText = chunks.filterIsInstance<BrainChunk.Token>().joinToString("") { it.text }
                val directFailure = rawErr != null && rawText.isEmpty()
                if (direct.isFailure != directFailure) {
                    addViolation(violations, "BrainProvider.complete failure mismatch: err=$rawErr text='$rawText' result=$direct")
                }
                if (!directFailure && direct.getOrNull() != rawText) {
                    addViolation(violations, "BrainProvider.complete text mismatch: got='${direct.getOrNull()}' expected='$rawText'")
                }
            }

            // Account routing branch.
            if (round % 3 == 0) {
                val accountReady = r.nextBoolean()
                val account = FakeBrainProvider(
                    ready = accountReady,
                    chunks = listOf(BrainChunk.Token("<think>HIDDEN_X</think>ok"), BrainChunk.Done)
                )
                val cloudDown = FakeBrainProvider(mode = BrainMode.CLOUD, ready = false, chunks = listOf(BrainChunk.Token("cloud")))
                val mimicAcc = FakeBrainProvider(mode = BrainMode.MIMIC, ready = true, chunks = listOf(BrainChunk.Token("mimic")))
                val routerAcc = BrainRouter(cloudDown, mimicAcc, account = account)
                val reqAcc = BrainRequest(turns = listOf(ChatTurn(ChatRole.USER, "hi")), homeText = true)
                val outAcc = try {
                    routerAcc.stream(reqAcc).toList()
                } catch (t: Throwable) {
                    addViolation(violations, "BrainRouter account stream threw ${t::class.simpleName}: ${t.message}")
                    emptyList()
                }
                if (accountReady) {
                    val text = outAcc.filterIsInstance<BrainChunk.Token>().joinToString("") { it.text }
                    if (text != "ok" || outAcc.any { it is BrainChunk.Error }) {
                        addViolation(violations, "BrainRouter account route text/error mismatch: text='$text' out=$outAcc")
                    }
                    if (cloudDown.calls != 0 || mimicAcc.calls != 0) {
                        addViolation(violations, "BrainRouter account route leaked to cloud/mimic")
                    }
                } else {
                    if (outAcc.none { it is BrainChunk.Error && it.message.contains("账号连接已变更") }) {
                        addViolation(violations, "BrainRouter missing account-changed error when account not ready: $outAcc")
                    }
                    if (account.calls != 0) addViolation(violations, "BrainRouter called unready account provider")
                }
            }

            // inferIntent fuzz through the real router stream transform.
            if (round % 2 == 0) {
                val rawOutput = r.randomAgentOutput()
                val intentChunks: MutableList<BrainChunk> =
                    r.splitRandom(rawOutput).map { BrainChunk.Token(it) }.toMutableList()
                val includeDone = r.nextInt(4) != 0
                if (includeDone) intentChunks.add(BrainChunk.Done)
                val includeError = r.nextInt(8) == 0
                if (includeError) intentChunks.add(BrainChunk.Error("intent-err"))
                val cloudI = FakeBrainProvider(chunks = intentChunks)
                val routerI = BrainRouter(cloudI, mimic)
                val input = r.randomInputText()
                val intent = try {
                    routerI.inferIntent(input, "当前是主页。", account = false)
                } catch (t: Throwable) {
                    addViolation(violations, "inferIntent threw ${t::class.simpleName}: ${t.message}")
                    null
                }
                if (intent != null) {
                    if (!AgentIntent.shareable(input)) {
                        addViolation(violations, "inferIntent returned intent for non-shareable input=${input.take(60)}")
                    }
                    if (intent.tool in setOf(
                            AgentTool.DAY, AgentTool.DOCUMENT, AgentTool.AUTHOR, AgentTool.CONTENT, AgentTool.SUBJECT
                        )) {
                        addViolation(violations, "inferIntent returned home-forbidden tool ${intent.tool}")
                    }
                    if (!includeDone || includeError) {
                        addViolation(violations, "inferIntent returned intent without clean Done: done=$includeDone error=$includeError")
                    }
                }
                if (!AgentIntent.shareable(input) && cloudI.calls != 0) {
                    addViolation(violations, "inferIntent called provider for non-shareable input")
                }
            }
        }

        // Targeted router behaviours.
        val cloudMood = FakeBrainProvider(
            chunks = listOf(
                BrainChunk.Token("<thi"),
                BrainChunk.Token("nk>HIDDEN_X</think><mood:calm>"),
                BrainChunk.Token("hi"),
                BrainChunk.Done
            )
        )
        val routerMood = BrainRouter(cloudMood, FakeBrainProvider(mode = BrainMode.MIMIC))
        val moodOut = routerMood.stream(BrainRequest(turns = normalTurns)).toList()
        if (moodOut.filterIsInstance<BrainChunk.Token>().joinToString("") { it.text } != "hi") {
            addViolation(violations, "BrainRouter think/mood cross-token stripping failed: $moodOut")
        }
        if (moodOut.none { it is BrainChunk.MoodShift && it.mood == Mood.CALM } || moodOut.lastOrNull() != BrainChunk.Done) {
            addViolation(violations, "BrainRouter missing MoodShift/Done ordering: $moodOut")
        }

        // Abrupt provider end without Done: buffered <think> prefix must not be dropped.
        val abruptCloud = FakeBrainProvider(chunks = listOf(BrainChunk.Token("hello")))
        val abruptRouter = BrainRouter(abruptCloud, FakeBrainProvider(mode = BrainMode.MIMIC))
        val abruptOut = abruptRouter.stream(BrainRequest(turns = normalTurns)).toList()
        val abruptText = abruptOut.filterIsInstance<BrainChunk.Token>().joinToString("") { it.text }
        if (abruptText != "hello") {
            addViolation(violations, "BrainRouter abrupt stream end (no Done) lost text: out=$abruptOut text='$abruptText'")
        }
        val abruptComplete = try {
            abruptRouter.complete(BrainRequest(turns = normalTurns))
        } catch (t: Throwable) {
            addViolation(violations, "BrainRouter abrupt complete threw ${t::class.simpleName}: ${t.message}")
            null
        }
        if (abruptComplete != null && abruptComplete.isSuccess && abruptComplete.getOrNull() != "hello") {
            addViolation(violations, "BrainRouter abrupt complete truncated result: $abruptComplete")
        }

        val cutCloud = FakeBrainProvider(
            chunks = listOf(BrainChunk.Token("visible"), BrainChunk.Error("cut"))
        )
        val cutRouter = BrainRouter(cutCloud, FakeBrainProvider(mode = BrainMode.MIMIC))
        val cutOut = cutRouter.stream(BrainRequest(turns = normalTurns)).toList()
        val cutText = cutOut.filterIsInstance<BrainChunk.Token>().joinToString("") { it.text }
        if (cutText != "visible") {
            addViolation(violations, "BrainRouter Error-without-Done lost buffered text: out=$cutOut text='$cutText'")
        }
        val cutComplete = try {
            cutRouter.complete(BrainRequest(turns = normalTurns))
        } catch (t: Throwable) {
            addViolation(violations, "BrainRouter cut complete threw ${t::class.simpleName}: ${t.message}")
            null
        }
        if (cutComplete != null && cutComplete.isSuccess && cutComplete.getOrNull() != "visible") {
            addViolation(violations, "BrainRouter cut complete silently returned truncated success: $cutComplete")
        }

        val cloudDown = FakeBrainProvider(mode = BrainMode.CLOUD, ready = false)
        val mimicProvider = FakeBrainProvider(
            mode = BrainMode.MIMIC, ready = true,
            chunks = listOf(BrainChunk.Token("offline"), BrainChunk.Done)
        )
        val routerOffline = BrainRouter(cloudDown, mimicProvider)
        var offlineCalled = false
        val offlineOut = routerOffline.stream(BrainRequest(turns = normalTurns)) { offlineCalled = true }.toList()
        if (!offlineCalled || offlineOut.filterIsInstance<BrainChunk.Token>().joinToString("") { it.text } != "offline") {
            addViolation(violations, "BrainRouter mimic/offline path broken: called=$offlineCalled out=$offlineOut")
        }

        val noAccountRouter = BrainRouter(
            FakeBrainProvider(chunks = listOf(BrainChunk.Token("should-not-stream"))),
            FakeBrainProvider(mode = BrainMode.MIMIC)
        )
        val noAccountOut = noAccountRouter.stream(
            BrainRequest(turns = listOf(ChatTurn(ChatRole.USER, "hi")), homeText = true)
        ).toList()
        if (noAccountOut.none { it is BrainChunk.Error && it.message.contains("账号连接已变更") }) {
            addViolation(violations, "BrainRouter homeText request without account did not fail closed: $noAccountOut")
        }

        val deepSeekRouter = BrainRouter(
            FakeBrainProvider(ready = true, deepSeek = false, chunks = listOf(BrainChunk.Token("x"), BrainChunk.Done)),
            FakeBrainProvider(mode = BrainMode.MIMIC)
        )
        val deepSeekOut = deepSeekRouter.stream(
            BrainRequest(turns = normalTurns, deepSeekOnly = true)
        ).toList()
        val deepSeekError = deepSeekOut.firstOrNull() as? BrainChunk.Error
        if (deepSeekError == null || !deepSeekError.message.contains("请先登录 DeepSeek")) {
            addViolation(violations, "BrainRouter deepSeekOnly guard broken: $deepSeekOut")
        }

        val connectionResult = noAccountRouter.testCloudConnection()
        if (connectionResult.ok || connectionResult.latencyMs != 0L || connectionResult.message.isBlank()) {
            addViolation(violations, "BrainRouter.testCloudConnection non-SSE fallback broken: $connectionResult")
        }

        // Vision completion invariants.
        val visionTarget = VisionTarget.from(BrainConfig(endpoint = "https://api.example.com/v1", model = "vision-model"))
        if (visionTarget == null) {
            addViolation(violations, "VisionTarget.from rejected a valid https vision config")
        } else {
            val target = visionTarget
            val visionTurns = listOf(
                ChatTurn(ChatRole.SYSTEM, "sys"),
                ChatTurn(ChatRole.USER, "see", listOf(ImageAttachment("image/jpeg", "QQ==")))
            )
            fun visionRequest(chunks: List<BrainChunk>): Pair<BrainRouter, BrainRequest> {
                val provider = FakeBrainProvider(ready = true, chunks = chunks, target = target)
                val routerV = BrainRouter(provider, FakeBrainProvider(mode = BrainMode.MIMIC))
                return routerV to BrainRequest(
                    turns = visionTurns,
                    purpose = BrainPurpose.LIVE_VISION,
                    approvedVision = target
                )
            }
            val visionCases = listOf(
                Triple(listOf<BrainChunk>(BrainChunk.Token("hi")), true, "missing Done"),
                Triple(listOf<BrainChunk>(BrainChunk.Token("hi"), BrainChunk.Done), false, "normal"),
                Triple(listOf<BrainChunk>(BrainChunk.Error("e"), BrainChunk.Done), true, "error with Done"),
                Triple(listOf<BrainChunk>(BrainChunk.Token("   "), BrainChunk.Done), true, "blank reply"),
                Triple(listOf<BrainChunk>(BrainChunk.Token("<think>hidden</think>"), BrainChunk.Done), true, "hidden-only reply")
            )
            visionCases.forEach { (chunks, shouldFail, label) ->
                val (routerV, requestV) = visionRequest(chunks)
                val result = try {
                    routerV.complete(requestV)
                } catch (t: Throwable) {
                    addViolation(violations, "BrainRouter vision complete threw ${t::class.simpleName} ($label): ${t.message}")
                    null
                }
                if (result != null && result.isFailure != shouldFail) {
                    addViolation(violations, "BrainRouter vision complete mismatch ($label): result=$result")
                }
            }
        }

        assertTrue(buildString {
            append("BrainRouter/BrainProvider fuzz violations:\n")
            violations.forEach { append(" - ").append(it).append('\n') }
        }, violations.isEmpty())
    }
}
