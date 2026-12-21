// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.NotificationFilterConfig
import io.sunaro.app.core.digest.Digest
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoPriority
import io.sunaro.app.core.digest.InfoSource
import io.sunaro.app.core.digest.InfoSourceKind
import io.sunaro.app.core.digest.InfoSourceRegistry
import io.sunaro.app.core.digest.LocalDigestComposer
import io.sunaro.app.core.digest.MessageBrief
import io.sunaro.app.core.digest.NotificationFilter
import io.sunaro.app.core.digest.TranscriptSource
import io.sunaro.app.core.digest.inPriorityOrder
import io.sunaro.app.core.digest.isMissedCall
import io.sunaro.app.core.digest.priority
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

/**
 * T29_CoreDigest_2 fuzz suite:
 *  - InfoModels.kt / InfoPriority.kt
 *  - LocalDigestComposer.kt
 *  - MessageBrief.kt
 *  - NotificationFilter.kt
 *
 * Pure Kotlin/JVM logic only; no android.* framework types are instantiated.
 */
class Fuzz_T29_CoreDigest_2_Test {

    private companion object {
        const val BASE_SEED = 0x295A1D2

        val NASTY_ATOMS = listOf(
            "", " ", "\t", "\n", "\r\n", "\u0000", "\u0001\u0007\u001B", "\u007F",
            "\u3000", "\u202E", "\u202A\u200F", "\uFEFF", "\uFFFD",
            "😀", "👨‍👩‍👧‍👦", "\uD83D", "\uDE00", "a\uD83D", "\uDE00b",
            "验证码", "校验码", "动态密码", "安全码", "密码", "口令", "动态码",
            "登录码", "取款码", "支付码", "密钥",
            "OTP", "otp", "PIN", "passcode", "password", "token", "api_key",
            "verification code", "one-time code", "security code", "sign-in code",
            "1234", "123456", "12345678", "123456789", "123 456", "123-456", "１２３４５６",
            "(3条新消息)", "（12+条以上新消息）", "   ( 1 条新消息 )  ",
            "../../etc/passwd", "..\\..\\windows\\system32", "var\\tmp\\x", "/:",
            "://", "http://[::1", "%%%", "\u0000://", "--help", "-1",
            "0.5", "NaN", "Infinity",
            "总结消息", "整理消息", "提取重点", "摘要：", "请帮我整理消息：",
            "今天下午3点", "改到周五", "请回复确认", "记得带证件", "好的", "谢谢！",
            "deadline", "please confirm", "RSVP", "cancelled", "postponed"
        )

        val CN_SENSITIVE = listOf(
            "验证码", "校验码", "安全码", "密码", "口令",
            "动态码", "登录码", "取款码", "支付码", "密钥"
        )

        val OTP_FILTER_KEYWORDS = listOf(
            "验证码", "动态密码", "校验码", "安全码", "动态口令", "登录码",
            "verification code", "one-time", "otp", "passcode"
        )

        val OTP_MODEL_KEYWORD = Regex(
            """验证码|校验码|安全码|密码|口令|动态码|登录码|取款码|支付码|密钥|动态密码|动态口令|(?:otp|pin|passcode|password|token|api[ _-]?key|one[ -]time|(?:verification|security|login|sign[ -]?in)[ -]?code)(?![A-Za-z])""",
            RegexOption.IGNORE_CASE
        )
        val OTP_CODE_UNICODE = Regex("(?U)(?<!\\d)\\d{4,8}(?!\\d)")
        val OTP_SPACED_UNICODE = Regex("(?U)(?<!\\d)\\d{3}[\\s-]\\d{3}(?!\\d)")

        val SHORTCUTS = listOf(
            "消息摘要", "整理消息", "整理一段消息", "整理通知", "整理一下通知", "汇总消息",
            "提取消息重点", "提取重点", "摘录分析", "消息摘录分析", "看看消息", "总结消息",
            "重要通知", "有哪些重要消息", "今天有什么重要消息"
        )

        val WEIRD_DOUBLES = listOf(
            -1.0, -0.0, 0.0, 0.4999999, 0.5, 0.5000001, 1.0, 42.0,
            Double.MAX_VALUE, Double.MIN_VALUE, -Double.MAX_VALUE,
            Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NaN
        )

        val KNOWN_APP_LABELS = mapOf(
            "com.tencent.mm" to "微信",
            "com.tencent.mobileqq" to "QQ",
            "com.tencent.tim" to "TIM",
            "com.ss.android.lark" to "飞书",
            "com.alibaba.android.rimet" to "钉钉",
            "com.eg.android.AlipayGphone" to "支付宝",
            "com.taobao.taobao" to "淘宝",
            "com.jingdong.app.mall" to "京东",
            "tv.danmaku.bili" to "哔哩哔哩",
            "com.xingin.xhs" to "小红书",
            "com.ss.android.ugc.aweme" to "抖音",
            "com.android.mms" to "短信",
            "com.xiaomi.mirror" to "小米互联",
            "com.miui.securitycenter" to "安全中心",
            "com.google.android.gm" to "Gmail",
            "org.telegram.messenger" to "Telegram"
        )
    }

    private fun Random.weirdString(maxLen: Int): String {
        if (maxLen <= 0) return ""
        val target = nextInt(0, maxLen + 1)
        val sb = StringBuilder()
        var guard = 0
        val maxSteps = target * 2 + 16
        while (sb.length < target && guard < maxSteps) {
            guard++
            when (nextInt(13)) {
                0 -> sb.append(nextInt(0, 0x20).toChar())
                1 -> sb.append('\u0000')
                2 -> sb.append("😀")
                3 -> sb.append(if (nextBoolean()) '\uD83D' else '\uDE00')
                4 -> sb.append('\u202E')
                5 -> sb.append('\u3000')
                6, 7, 8 -> sb.append(NASTY_ATOMS[nextInt(NASTY_ATOMS.size)])
                else -> sb.append(nextInt(0x20, 0x7F).toChar())
            }
        }
        return if (sb.length > maxLen) sb.substring(0, maxLen) else sb.toString()
    }

    private fun Random.randomPkg(): String {
        val fixed = listOf(
            "", " ", "com.tencent.mm", "com.tencent.mobileqq", "com.example.app",
            "com", "org..x", ".", "...", "a.b.c.d", "用户包名", "com.\u0000.app",
            "\uD83D\uDE00.pkg", "../../pkg", "COM.TENCENT.MM", "com.google.android.gm"
        )
        return if (nextInt(4) == 0) weirdString(30) else fixed[nextInt(fixed.size)]
    }

    private fun Random.randomInfoItem(index: Int): InfoItem {
        val kind = InfoSourceKind.entries[nextInt(InfoSourceKind.entries.size)]
        val pkg = randomPkg()
        val label = if (nextInt(4) == 0) "" else weirdString(18)
        val title = when (nextInt(6)) {
            0 -> if (nextBoolean()) "未接来电" else "未接来电 (${nextInt(100)}条新消息)"
            1 -> ""
            2 -> weirdString(50)
            3 -> "   (3条新消息)"
            4 -> "通知$index"
            else -> NASTY_ATOMS[nextInt(NASTY_ATOMS.size)]
        }
        val body = when (nextInt(5)) {
            0 -> ""
            1 -> weirdString(80)
            2 -> weirdString(400)
            3 -> "今天下午3点开会，请回复确认"
            else -> NASTY_ATOMS[nextInt(NASTY_ATOMS.size)]
        }
        val ts = when (nextInt(7)) {
            0 -> Long.MIN_VALUE
            1 -> Long.MAX_VALUE
            2 -> 0L
            3 -> -1L
            4 -> Long.MAX_VALUE - nextInt(0, 1000)
            5 -> Long.MIN_VALUE + nextInt(0, 1000)
            else -> nextLong(-10_000L, 10_000L)
        }
        val rawId = weirdString(20)
        return InfoItem(
            id = if (rawId.isBlank()) "id-$index" else rawId,
            kind = kind,
            sourcePkg = pkg,
            sourceLabel = label,
            title = title,
            body = body,
            timestamp = ts,
            handled = nextInt(5) == 0,
            threadKey = if (nextInt(4) == 0) weirdString(20) else ""
        )
    }

    private fun Random.randomWeights(): Map<String, Double> {
        val keys = listOf("", " ", "com.tencent.mm", "com.example.app", "com", "a", "用户包名", "  ")
        val map = linkedMapOf<String, Double>()
        repeat(nextInt(0, 7)) {
            map[keys[nextInt(keys.size)]] = WEIRD_DOUBLES[nextInt(WEIRD_DOUBLES.size)]
        }
        return map
    }

    private fun esc(s: String): String {
        val sb = StringBuilder()
        val limit = minOf(s.length, 140)
        for (i in 0 until limit) {
            val c = s[i]
            when {
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c.code < 0x20 || c.code == 0x7F ->
                    sb.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                c.isHighSurrogate() || c.isLowSurrogate() ->
                    sb.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> sb.append(c)
            }
        }
        if (s.length > limit) sb.append("...<len=").append(s.length).append('>')
        return sb.toString()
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

    private class FakeSource(override val kind: InfoSourceKind) : InfoSource {
        override suspend fun pull(since: Long): List<InfoItem> = emptyList()
    }

    // ---------------------------------------------------------------------
    // 1. MessageBrief.summarize invariants
    // ---------------------------------------------------------------------

    @Test
    fun fuzzMessageBrief_summarizeStructuralInvariants() {
        val rand = Random(BASE_SEED + 101)
        var executed = 0
        repeat(320) { iter ->
            val raw = when (iter % 6) {
                0 -> NASTY_ATOMS[rand.nextInt(NASTY_ATOMS.size)]
                1 -> rand.weirdString(180)
                2 -> List(rand.nextInt(1, 7)) { rand.weirdString(35) }.joinToString(
                    listOf("\n", "\r\n", "\r")[rand.nextInt(3)]
                )
                3 -> rand.weirdString(900)
                4 -> buildString {
                    repeat(rand.nextInt(0, 7)) {
                        append(NASTY_ATOMS[rand.nextInt(NASTY_ATOMS.size)])
                        append(if (rand.nextBoolean()) "。" else " ")
                    }
                }
                else -> rand.weirdString(250)
            }
            val input = if (raw.length > MessageBrief.INPUT_LIMIT) raw.substring(0, MessageBrief.INPUT_LIMIT) else raw
            val result = MessageBrief.summarize(input)
            executed++

            assertTrue(
                "points.size=${result.points.size} must be 0..6 input=${esc(input)}",
                result.points.size in 0..6
            )
            assertEquals(
                "inputLines mismatch input=${esc(input)}",
                input.lineSequence().filterNot(String::isBlank).count(),
                result.inputLines
            )
            assertEquals(
                "points must be distinct input=${esc(input)}",
                result.points.size,
                result.points.toSet().size
            )
            for (p in result.points) {
                assertTrue("blank point text input=${esc(input)}", p.text.isNotBlank())
                assertTrue("source must be >=1 got=${p.source}", p.source >= 1)
                assertTrue("invalid kind=${p.kind}", p.kind.ordinal in 0..4)
                assertTrue("summary too long len=${p.text.length} input=${esc(input)}", p.text.length <= 142)
            }

            val lines = input.lineSequence().filterNot(String::isBlank).toList()
            for ((idx, line) in lines.withIndex()) {
                if (CN_SENSITIVE.any { line.contains(it) }) {
                    assertTrue(
                        "sensitive CN line must set hidden=true line=${esc(line)} input=${esc(input)}",
                        result.hidden
                    )
                    assertTrue(
                        "sensitive line index must not produce a point idx=${idx + 1} input=${esc(input)}",
                        result.points.none { it.source == idx + 1 }
                    )
                }
            }
        }
        assertEquals(320, executed)

        val exact = "a".repeat(MessageBrief.INPUT_LIMIT)
        val exactResult = MessageBrief.summarize(exact)
        assertTrue(exactResult.points.isNotEmpty())
        assertTrue(exactResult.points.size <= 6)

        var threw = false
        try {
            MessageBrief.summarize("a".repeat(MessageBrief.INPUT_LIMIT + 1))
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue("INPUT_LIMIT + 1 must throw IllegalArgumentException per contract", threw)
    }

    // ---------------------------------------------------------------------
    // 2. MessageBrief privacy boundaries (exposes real leaks)
    // ---------------------------------------------------------------------

    @Test
    fun fuzzMessageBrief_privacyBoundaries() {
        val rand = Random(BASE_SEED + 102)
        val compactSamples = mutableListOf<String>()
        var compactFailures = 0
        val englishKeywords = listOf(
            "otp", "OTP", "pin", "PIN", "passcode", "Passcode",
            "password", "PASSWORD", "token", "Token",
            "api_key", "api-key", "api key",
            "verification code", "security code", "login code",
            "sign-in code", "sign in code", "one-time code", "one-time password"
        )
        val compactPrefixes = listOf("", "您的", "您的 ", "【通知】")
        val compactSuffixes = listOf("", "，请勿泄露", "，5分钟内有效", " 感谢")
        repeat(230) { iter ->
            val kw = englishKeywords[rand.nextInt(englishKeywords.size)]
            val len = rand.nextInt(4, 9)
            val code = buildString { repeat(len) { append(('0' + rand.nextInt(10))) } }
            val prefix = compactPrefixes[rand.nextInt(compactPrefixes.size)]
            val suffix = compactSuffixes[rand.nextInt(compactSuffixes.size)]
            val input = "$prefix$kw$code$suffix"
            val res = MessageBrief.summarize(input)
            val leaked = !res.hidden || res.points.any { it.text.contains(code) }
            if (leaked) {
                compactFailures++
                if (compactSamples.size < 3) {
                    compactSamples.add(
                        "iter=$iter input=${esc(input)} hidden=${res.hidden} " +
                            "points=${res.points.map { esc(it.text) }}"
                    )
                }
            }
        }

        val adjacentSamples = mutableListOf<String>()
        var adjacentFailures = 0
        val cnAndEnKeywords = listOf("验证码", "动态密码", "校验码", "安全码", "动态口令", "登录码", "OTP", "passcode")
        val middleLines = listOf("请查收", "详见下文", "以下内容", "稍后发送", "😀", "code below")
        val separators = listOf("\n", "\r\n", "\r")
        repeat(230) { iter ->
            val kw = cnAndEnKeywords[rand.nextInt(cnAndEnKeywords.size)]
            val len = rand.nextInt(4, 9)
            val code = buildString { repeat(len) { append(('0' + rand.nextInt(10))) } }
            val middle = middleLines[rand.nextInt(middleLines.size)]
            val sep = separators[rand.nextInt(separators.size)]
            val input = "$kw$sep$middle$sep$code"
            val res = MessageBrief.summarize(input)
            if (res.points.any { it.text.contains(code) }) {
                adjacentFailures++
                if (adjacentSamples.size < 3) {
                    adjacentSamples.add(
                        "iter=$iter input=${esc(input)} hidden=${res.hidden} " +
                            "points=${res.points.map { esc(it.text) }}"
                    )
                }
            }
        }

        val problems = mutableListOf<String>()
        if (compactFailures > 0) {
            problems.add(
                "compactEnglishKeywordOtpLeak x$compactFailures (MessageBrief.kt:14,41) samples=$compactSamples"
            )
        }
        if (adjacentFailures > 0) {
            problems.add(
                "detachedCodeBeyondOneMiddleLineLeak x$adjacentFailures (MessageBrief.kt:38-44) samples=$adjacentSamples"
            )
        }
        assertTrue(
            "MessageBrief privacy boundary violations:\n" + problems.joinToString("\n"),
            problems.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 3. MessageBrief.fromHome routing
    // ---------------------------------------------------------------------

    @Test
    fun fuzzMessageBrief_fromHomeRoutingInvariants() {
        val rand = Random(BASE_SEED + 103)
        val prefixes = listOf("", " ", "\u3000", "请", "请帮我", "请 帮我  ", "请帮我 ")
        val separators = listOf("：", ":", "\r", "\n", "\r\n")
        repeat(280) { iter ->
            val shortcut = SHORTCUTS[rand.nextInt(SHORTCUTS.size)]
            val payload = rand.weirdString(140)
            val sep = separators[rand.nextInt(separators.size)]
            val prefix = prefixes[rand.nextInt(prefixes.size)]
            val input = prefix + shortcut + sep + payload
            val got = MessageBrief.fromHome(input)
            assertNotNull("expected local route iter=$iter input=${esc(input)}", got)
            assertEquals(
                "payload mismatch iter=$iter input=${esc(input)}",
                payload.trim(),
                got
            )
        }
        repeat(200) { iter ->
            val text = rand.weirdString(140)
            val got = MessageBrief.fromHome(text)
            if (got != null) {
                assertTrue(
                    "returned payload longer than input iter=$iter input=${esc(text)}",
                    got.length <= text.length
                )
            }
        }
        for (s in SHORTCUTS) {
            assertEquals("", MessageBrief.fromHome(s))
            assertEquals("", MessageBrief.fromHome("  $s  "))
            assertEquals("", MessageBrief.fromHome("$s。"))
        }
        assertEquals("", MessageBrief.fromHome("请帮我整理消息"))
        assertEquals("", MessageBrief.fromHome("请 帮我 整理消息"))
        assertNull(MessageBrief.fromHome(""))
        val huge = "x".repeat(MessageBrief.INPUT_LIMIT + 321)
        assertEquals(huge, MessageBrief.fromHome("总结消息：$huge"))
        assertEquals(huge, MessageBrief.fromHome("总结：\n$huge"))
    }

    // ---------------------------------------------------------------------
    // 4. InfoPriority / ordering
    // ---------------------------------------------------------------------

    @Test
    fun fuzzInfoPriority_orderingInvariants() {
        val rand = Random(BASE_SEED + 104)
        val base = InfoItem("id", InfoSourceKind.NOTIFICATION, "pkg", "l", "t", "b")

        assertEquals(InfoPriority.IMPORTANT, base.priority(mapOf("pkg" to 0.5000001)))
        assertEquals(InfoPriority.NORMAL, base.priority(mapOf("pkg" to 0.5)))
        assertEquals(InfoPriority.LESS, base.priority(mapOf("pkg" to 0.4999999)))
        assertEquals(InfoPriority.NORMAL, base.priority(mapOf("pkg" to Double.NaN)))
        assertEquals(InfoPriority.IMPORTANT, base.priority(mapOf("pkg" to Double.POSITIVE_INFINITY)))
        assertEquals(InfoPriority.LESS, base.priority(mapOf("pkg" to Double.NEGATIVE_INFINITY)))
        assertEquals(InfoPriority.NORMAL, base.priority(emptyMap()))
        assertEquals(
            InfoPriority.MISSED,
            InfoItem("id", InfoSourceKind.CALL_LOG, "pkg", "l", "未接来电", "b")
                .priority(mapOf("pkg" to 1.0))
        )
        assertEquals(
            InfoPriority.NORMAL,
            InfoItem("id", InfoSourceKind.NOTIFICATION, "  ", "l", "t", "b")
                .priority(mapOf("  " to 1.0, "" to 1.0))
        )

        repeat(300) { iter ->
            val weights = rand.randomWeights()
            val items = List(rand.nextInt(0, 30)) { idx -> rand.randomInfoItem(idx) }
            val ordered = items.inPriorityOrder(weights)

            assertEquals("size changed iter=$iter", items.size, ordered.size)
            assertEquals(
                "multiset changed iter=$iter",
                items.groupingBy { it }.eachCount(),
                ordered.groupingBy { it }.eachCount()
            )

            fun orderScore(item: InfoItem): Double =
                if (item.kind == InfoSourceKind.NOTIFICATION) weights[item.sourcePkg] ?: 0.5 else 0.5

            for (i in 1 until ordered.size) {
                val a = ordered[i - 1]
                val b = ordered[i]
                assertFalse(
                    "handled item sorted before unhandled iter=$iter",
                    a.handled && !b.handled
                )
                if (a.handled == b.handled) {
                    val pa = a.priority(weights)
                    val pb = b.priority(weights)
                    assertTrue(
                        "priority order broken iter=$iter pa=$pa pb=$pb",
                        pa.ordinal <= pb.ordinal
                    )
                    if (pa == pb) {
                        val sa = orderScore(a)
                        val sb = orderScore(b)
                        if (!sa.isNaN() && !sb.isNaN()) {
                            assertTrue(
                                "score descending broken iter=$iter sa=$sa sb=$sb",
                                sa >= sb
                            )
                            if (sa == sb) {
                                assertTrue(
                                    "timestamp descending broken iter=$iter tsA=${a.timestamp} tsB=${b.timestamp}",
                                    a.timestamp >= b.timestamp
                                )
                            }
                        }
                    }
                }
            }

            for (item in items) {
                val p = item.priority(weights)
                if (item.isMissedCall()) {
                    assertEquals(InfoPriority.MISSED, p)
                }
                if (item.kind != InfoSourceKind.NOTIFICATION && !item.isMissedCall()) {
                    assertEquals(InfoPriority.NORMAL, p)
                }
                if (item.kind == InfoSourceKind.NOTIFICATION && item.sourcePkg.isBlank()) {
                    assertEquals(InfoPriority.NORMAL, p)
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // 5. LocalDigestComposer invariants + transcript preview surrogate boundary
    // ---------------------------------------------------------------------

    @Test
    fun fuzzLocalDigestComposer_invariantsAndPreviewSurrogates() {
        val rand = Random(BASE_SEED + 105)
        repeat(260) { iter ->
            val items = List(rand.nextInt(0, 20)) { idx -> rand.randomInfoItem(idx) }
            val weights = rand.randomWeights()
            var labelCalls = 0
            val digest: Digest = LocalDigestComposer.compose(
                items = items,
                label = {
                    labelCalls++
                    if (rand.nextBoolean()) rand.weirdString(12) else ""
                },
                weights = weights
            )
            assertEquals("LOCAL", digest.mode)
            assertEquals("itemCount mismatch iter=$iter", items.size, digest.itemCount)
            assertTrue("blank headline iter=$iter", digest.headline.isNotBlank())
            assertTrue("bullets size=${digest.bullets.size} iter=$iter", digest.bullets.size in 1..3)
            for (b in digest.bullets) {
                assertTrue("blank bullet iter=$iter headline=${esc(digest.headline)}", b.isNotBlank())
            }
            assertTrue("label invoked too often calls=$labelCalls iter=$iter", labelCalls <= 3)
            if (items.isEmpty()) {
                assertEquals(0, digest.itemCount)
                assertEquals(1, digest.bullets.size)
            }
            if (items.isNotEmpty() && items.all { it.handled }) {
                assertTrue(
                    "all-handled headline should contain count ${items.size}: ${esc(digest.headline)}",
                    digest.headline.contains(items.size.toString())
                )
            }
        }

        // Transcript preview at LocalDigestComposer.kt:84 uses take(40) without surrogate check.
        val surrogateSamples = mutableListOf<String>()
        var surrogateFailures = 0
        repeat(200) { iter ->
            val base = rand.randomInfoItem(iter)
            val prefix = ('a' + (iter % 26)).toString().repeat(39)
            val body = prefix + "😀" + "b".repeat(rand.nextInt(0, 20))
            val transcript = base.copy(
                id = "transcript-$iter",
                kind = InfoSourceKind.TRANSCRIPT,
                title = "录音备忘",
                body = body,
                handled = false
            )
            val digest = LocalDigestComposer.compose(listOf(transcript))
            val broken = digest.bullets.filter { hasUnpairedSurrogate(it) }
            if (broken.isNotEmpty()) {
                surrogateFailures++
                if (surrogateSamples.size < 3) {
                    surrogateSamples.add(
                        "iter=$iter bullets=${digest.bullets.map { esc(it) }}"
                    )
                }
            }
        }
        assertTrue(
            "LocalDigestComposer transcript preview produced unpaired surrogates x$surrogateFailures " +
                "(LocalDigestComposer.kt:84) samples=$surrogateSamples",
            surrogateFailures == 0
        )
    }

    // ---------------------------------------------------------------------
    // 6. NotificationFilter OTP / mute / burst model
    // ---------------------------------------------------------------------

    @Test
    fun fuzzNotificationFilter_otpMuteAndBurstModel() {
        val rand = Random(BASE_SEED + 106)
        val pkgPool = listOf("", "com.muted", "com.tencent.mm", "com.sms", "com.example.app", "a.b")

        repeat(220) { iter ->
            val muted = listOf("com.muted", "com.tencent.mm").filter { rand.nextBoolean() }.toSet()
            val blockOtp = rand.nextBoolean()
            val filter = NotificationFilter {
                NotificationFilterConfig(
                    blockOtpCodes = blockOtp,
                    collapseBurstWindowSec = 0,
                    mutedPackages = muted
                )
            }
            val pkg = pkgPool[rand.nextInt(pkgPool.size)]
            val title = if (rand.nextInt(3) == 0) {
                OTP_FILTER_KEYWORDS[rand.nextInt(OTP_FILTER_KEYWORDS.size)]
            } else {
                rand.weirdString(36)
            }
            val body = if (rand.nextInt(3) == 0) {
                val len = rand.nextInt(4, 9)
                buildString { repeat(len) { append(('0' + rand.nextInt(10))) } }
            } else {
                rand.weirdString(90)
            }
            val ts = rand.nextLong(-100_000L, 100_000L)
            val combined = "$title $body"
            val hasKeyword = OTP_MODEL_KEYWORD.containsMatchIn(combined)
            val hasCode = OTP_CODE_UNICODE.containsMatchIn(combined) ||
                OTP_SPACED_UNICODE.containsMatchIn(combined)
            val expected = when {
                pkg in muted -> false
                blockOtp && hasKeyword && hasCode -> false
                else -> true
            }
            val actual = filter.shouldAccept(pkg, title, body, ts)
            assertEquals(
                "iter=$iter pkg=${esc(pkg)} muted=$muted blockOtp=$blockOtp " +
                    "title=${esc(title)} body=${esc(body)}",
                expected,
                actual
            )
            val kind = if (rand.nextBoolean()) {
                InfoSourceKind.NOTIFICATION
            } else {
                InfoSourceKind.entries[rand.nextInt(InfoSourceKind.entries.size)]
            }
            val item = InfoItem("id-$iter", kind, pkg, "lbl", title, body, ts)
            if (item.kind == InfoSourceKind.NOTIFICATION) {
                assertEquals("includes mismatch iter=$iter", expected, filter.includes(item))
            } else {
                assertTrue("non-notification must always be included iter=$iter", filter.includes(item))
            }
        }

        val windows = listOf(-10, -1, 0, 1, 5, 15, 120, 500, Int.MIN_VALUE, Int.MAX_VALUE)
        val textPairs = listOf(
            "提醒" to "x".repeat(60) + "A",
            "提醒" to "x".repeat(60) + "B",
            "标题2" to "短正文",
            " 提醒 " to "  xyz ".repeat(20)
        )
        val burstPkgs = listOf("pkg.a", "pkg.b", "pkg.c")
        repeat(240) { scenario ->
            val windowSec = windows[rand.nextInt(windows.size)]
            val windowMs = windowSec.coerceIn(0, 120) * 1000L
            val filter = NotificationFilter {
                NotificationFilterConfig(blockOtpCodes = false, collapseBurstWindowSec = windowSec)
            }
            data class Entry(val sig: String, val at: Long)
            val model = mutableMapOf<String, Entry>()
            var now = rand.nextLong(-500_000L, 500_000L)
            repeat(rand.nextInt(6, 18)) { ev ->
                val pkg = burstPkgs[rand.nextInt(burstPkgs.size)]
                val (title, body) = textPairs[rand.nextInt(textPairs.size)]
                now += rand.nextLong(-3_000L, windowMs.coerceAtMost(50_000L) + 3_001L)
                val sig = "${title.trim()}|${body.trim().take(48)}"
                val prev = model[pkg]
                val expected = if (windowMs <= 0L || prev == null ||
                    !((now - prev.at) in 0L..windowMs && prev.sig == sig)
                ) {
                    true
                } else {
                    false
                }
                val actual = filter.shouldAccept(pkg, title, body, now)
                assertEquals(
                    "burst mismatch scenario=$scenario ev=$ev windowSec=$windowSec " +
                        "pkg=$pkg now=$now prev=$prev",
                    expected,
                    actual
                )
                if (windowMs > 0L && actual) {
                    model[pkg] = Entry(sig, now)
                }
            }
        }

        val bypassFilter = NotificationFilter {
            NotificationFilterConfig(blockOtpCodes = false, collapseBurstWindowSec = 15)
        }
        assertTrue(bypassFilter.shouldAccept("pkg.z", "T", "B", 1_000L))
        assertFalse(bypassFilter.shouldAccept("pkg.z", "T", "B", 2_000L))
        assertTrue(bypassFilter.shouldAccept("pkg.z", "T", "B", 2_000L, bypassRateLimit = true))
        assertFalse(
            "bypass must not mutate burst recent entry",
            bypassFilter.shouldAccept("pkg.z", "T", "B", 3_000L)
        )
    }

    // ---------------------------------------------------------------------
    // 7. NotificationFilter security boundaries / overflow / false positives
    // ---------------------------------------------------------------------

    @Test
    fun fuzzNotificationFilter_securityBoundariesAndFalsePositives() {
        val rand = Random(BASE_SEED + 107)
        val unicodeKeywords = listOf(
            "验证码", "动态密码", "校验码", "安全码", "动态口令", "登录码",
            "OTP", "otp", "passcode", "verification code"
        )
        val falsePositiveWords = listOf("hotpot", "hotplate", "footprint", "footpath", "potpie")

        var unicodeCount = 0
        var overflowCount = 0
        var falsePositiveCount = 0
        val unicodeSamples = mutableListOf<String>()
        val overflowSamples = mutableListOf<String>()
        val falsePositiveSamples = mutableListOf<String>()

        repeat(480) { iter ->
            when (iter % 3) {
                0 -> {
                    val kw = unicodeKeywords[rand.nextInt(unicodeKeywords.size)]
                    val digits = List(6) { rand.nextInt(10) }
                    val ascii = digits.joinToString("")
                    val fullWidth = digits.joinToString("") { ('０' + it).toString() }
                    val style = rand.nextInt(5)
                    val code = when (style) {
                        0 -> fullWidth
                        1 -> fullWidth.substring(0, 3) +
                            (if (rand.nextBoolean()) " " else "-") + fullWidth.substring(3)
                        2 -> fullWidth.substring(0, 3) + "\u3000" + fullWidth.substring(3)
                        3 -> ascii.substring(0, 3) + "\u3000" + ascii.substring(3)
                        else -> fullWidth.substring(0, 3) + "\u202F" + fullWidth.substring(3)
                    }
                    val title = listOf("短信", "新消息", "安全提醒")[rand.nextInt(3)]
                    val body = "$kw：$code，${rand.nextInt(1, 10)}分钟内有效"
                    val filter = NotificationFilter {
                        NotificationFilterConfig(blockOtpCodes = true, collapseBurstWindowSec = 0)
                    }
                    val accepted = filter.shouldAccept("com.android.mms", title, body, 1_000L)
                    if (accepted) {
                        unicodeCount++
                        if (unicodeSamples.size < 3) {
                            unicodeSamples.add("iter=$iter title=$title body=${esc(body)} accepted=true")
                        }
                    }
                }
                1 -> {
                    val windowSec = listOf(1, 5, 15, 120)[rand.nextInt(4)]
                    val filter = NotificationFilter {
                        NotificationFilterConfig(blockOtpCodes = false, collapseBurstWindowSec = windowSec)
                    }
                    val p = rand.nextInt(0, 500)
                    val q = rand.nextInt(0, 500)
                    val prevTs = Long.MAX_VALUE - q
                    val postTs = Long.MIN_VALUE + p
                    val first = filter.shouldAccept("pkg.$iter", "T", "B", prevTs)
                    val second = filter.shouldAccept("pkg.$iter", "T", "B", postTs)
                    if (!first || !second) {
                        overflowCount++
                        if (overflowSamples.size < 3) {
                            overflowSamples.add(
                                "iter=$iter windowSec=$windowSec prevTs=$prevTs postTs=$postTs " +
                                    "signedDiff=${postTs - prevTs} first=$first second=$second expectedSecond=true"
                            )
                        }
                    }
                }
                else -> {
                    val word = falsePositiveWords[rand.nextInt(falsePositiveWords.size)]
                    val year = 2000 + rand.nextInt(30)
                    val title = listOf("聚会安排", "出行记录", "晚餐推荐")[rand.nextInt(3)]
                    val body = "周末$word $year ${rand.nextInt(1, 10)}人"
                    val filter = NotificationFilter {
                        NotificationFilterConfig(blockOtpCodes = true, collapseBurstWindowSec = 0)
                    }
                    val accepted = filter.shouldAccept("com.example.app", title, body, 1_000L)
                    if (!accepted) {
                        falsePositiveCount++
                        if (falsePositiveSamples.size < 3) {
                            falsePositiveSamples.add(
                                "iter=$iter title=$title body=${esc(body)} accepted=false expected=true"
                            )
                        }
                    }
                }
            }
        }

        val problems = mutableListOf<String>()
        if (unicodeCount > 0) {
            problems.add(
                "unicodeDigit/spaceOtpBypass x$unicodeCount (NotificationFilter.kt:55-59,68-69) " +
                    "samples=$unicodeSamples"
            )
        }
        if (overflowCount > 0) {
            problems.add(
                "burstTimestampOverflow x$overflowCount (NotificationFilter.kt:47) " +
                    "samples=$overflowSamples"
            )
        }
        if (falsePositiveCount > 0) {
            problems.add(
                "otpSubstringFalsePositive x$falsePositiveCount (NotificationFilter.kt:56,64-67) " +
                    "samples=$falsePositiveSamples"
            )
        }
        assertTrue(
            "NotificationFilter boundary violations:\n" + problems.joinToString("\n"),
            problems.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 8. InfoModels / Registry / resolveReadableAppLabel
    // ---------------------------------------------------------------------

    @Test
    fun fuzzInfoModelsRegistryAndAppLabels() {
        val rand = Random(BASE_SEED + 108)
        val kinds = InfoSourceKind.entries
        val suffixes = listOf(
            " (3条新消息)", "（12+条以上新消息）", "  ( 1 条新消息 )  ",
            "", "（9条新消息）", " (9条以上新消息)"
        )

        repeat(300) { iter ->
            // --- InfoItem displayTitle / normalizedThreadKey ---
            val title = rand.weirdString(50) + suffixes[rand.nextInt(suffixes.size)]
            val pkg = rand.randomPkg()
            val label = rand.weirdString(20)
            val threadKey = if (rand.nextInt(3) == 0) "" else rand.weirdString(20)
            val kind = kinds[rand.nextInt(kinds.size)]
            val item = InfoItem(
                id = "id-$iter",
                kind = kind,
                sourcePkg = pkg,
                sourceLabel = label,
                title = title,
                body = rand.weirdString(30),
                timestamp = rand.nextLong(),
                handled = rand.nextBoolean(),
                threadKey = threadKey
            )
            val d = item.displayTitle()
            assertEquals("displayTitle deterministic iter=$iter", d, item.displayTitle())
            assertTrue(
                "displayTitle grew title iter=$iter lenD=${d.length} lenT=${title.length}",
                d.length <= title.length
            )
            val key = item.normalizedThreadKey()
            assertTrue("threadKey deterministic iter=$iter", key == item.normalizedThreadKey())
            if (threadKey.isNotBlank()) {
                assertEquals("explicit threadKey must win iter=$iter", threadKey, key)
            } else {
                val expectPrefix = (if (pkg.isBlank()) kind.name else pkg) + "|"
                assertTrue(
                    "generated key prefix mismatch iter=$iter expect=$expectPrefix key=${esc(key)}",
                    key.startsWith(expectPrefix)
                )
            }
            assertEquals(
                "generated key must be a fixed point iter=$iter",
                key,
                item.copy(threadKey = key).normalizedThreadKey()
            )

            // --- resolveReadableAppLabel ---
            val pm = if (rand.nextBoolean()) null else rand.weirdString(30)
            val subst = if (rand.nextBoolean()) null else rand.weirdString(30)
            val resolved = NotificationFilter.resolveReadableAppLabel(pkg, pm, subst)
            assertNotNull("label result must be non-null iter=$iter", resolved)
            fun expectedSanitized(raw: String): String {
                val sb = StringBuilder(raw.length)
                var pendingSpace = false
                for (ch in raw) {
                    val isControl = ch.isISOControl() || ch.isWhitespace() || Character.isWhitespace(ch) ||
                        Character.isSpaceChar(ch) || ch in '\u202A'..'\u202E' ||
                        ch in '\u2066'..'\u2069' || ch == '\u200E' || ch == '\u200F' || ch == '\u061C'
                    if (isControl) {
                        if (sb.isNotEmpty()) pendingSpace = true
                    } else {
                        if (pendingSpace) {
                            sb.append(' ')
                            pendingSpace = false
                        }
                        sb.append(ch)
                    }
                }
                return sb.toString()
            }
            val cleanPm = pm?.trim()?.let { expectedSanitized(it) }?.takeIf {
                it.isNotEmpty() && !it.equals(pkg.trim(), ignoreCase = true)
            }
            val cleanSubst = subst?.trim()?.let { expectedSanitized(it) }?.takeIf { it.isNotEmpty() }
            when {
                cleanPm != null -> assertEquals("pm precedence iter=$iter", cleanPm, resolved)
                cleanSubst != null -> assertEquals("subst precedence iter=$iter", cleanSubst, resolved)
                pkg in KNOWN_APP_LABELS -> assertEquals(
                    "known label iter=$iter pkg=$pkg",
                    KNOWN_APP_LABELS[pkg],
                    resolved
                )
                else -> {
                    if (pkg.isEmpty()) {
                        assertEquals("empty pkg fallback iter=$iter", "", resolved)
                    } else {
                        assertTrue(
                            "fallback label blank iter=$iter pkg=${esc(pkg)}",
                            resolved.isNotEmpty()
                        )
                    }
                    assertTrue(
                        "fallback label inflated pkg iter=$iter pkg=${esc(pkg)} result=${esc(resolved)}",
                        resolved.length <= pkg.length
                    )
                }
            }

            // --- InfoSourceRegistry dedupe by kind + class ---
            val registry = InfoSourceRegistry()
            repeat(rand.nextInt(0, 22)) {
                registry.register(FakeSource(kinds[rand.nextInt(kinds.size)]))
                val all = registry.all()
                val pairs = all.map { it.kind to it::class }
                assertEquals("duplicate kind+class iter=$iter", pairs.size, pairs.toSet().size)
                assertTrue("at most one per kind for single class iter=$iter", all.size <= kinds.size)
            }
        }

        for ((pkg, expected) in KNOWN_APP_LABELS) {
            assertEquals(expected, NotificationFilter.resolveReadableAppLabel(pkg, null, null))
        }
        assertEquals("", NotificationFilter.resolveReadableAppLabel("", null, null))
        assertEquals("微信", NotificationFilter.resolveReadableAppLabel("com.tencent.mm", "  ", null))
        assertEquals("X", NotificationFilter.resolveReadableAppLabel("com.x", " com.x ", null))
        assertEquals("X", NotificationFilter.resolveReadableAppLabel("com.x ", "com.x", null))
        assertFalse(
            "fallback label must not contain control characters",
            NotificationFilter.resolveReadableAppLabel("com.evil\nspoof", null, null).contains('\n')
        )
        assertEquals(
            "张三",
            InfoItem("i", InfoSourceKind.NOTIFICATION, "p", "l", "张三 (3条新消息)", "b").displayTitle()
        )
        assertEquals(
            "群聊",
            InfoItem("i", InfoSourceKind.NOTIFICATION, "p", "l", "群聊（12+条以上新消息）", "b").displayTitle()
        )
        assertEquals(
            "标题",
            InfoItem("i", InfoSourceKind.NOTIFICATION, "p", "l", "  标题 ( 1 条新消息 )  ", "b").displayTitle()
        )

        val transcript = object : TranscriptSource {
            override suspend fun pull(since: Long): List<InfoItem> = emptyList()
        }
        assertEquals(InfoSourceKind.TRANSCRIPT, transcript.kind)
    }
}
