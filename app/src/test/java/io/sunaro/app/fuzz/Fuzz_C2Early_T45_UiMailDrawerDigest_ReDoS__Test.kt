// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composer
import io.sunaro.app.core.mail.MailCheck
import io.sunaro.app.core.mail.MailService
import io.sunaro.app.core.session.SessionMeta
import io.sunaro.app.core.session.SessionScope
import io.sunaro.app.ui.drawer.ConversationGroup
import io.sunaro.app.ui.drawer.DrawerTool
import io.sunaro.app.ui.drawer.groupConversations
import io.sunaro.app.ui.drawer.shortcutColumns
import io.sunaro.app.ui.mail.checkLabel
import io.sunaro.app.ui.mail.mailText
import io.sunaro.app.ui.mail.openMailCodePage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.jvm.functions.Function4
import kotlin.random.Random

/**
 * C2Early_T45_UiMailDrawerDigest_ReDoS_ fuzz suite.
 *
 * Focus: regex backtracking (ReDoS), very long repeated runs, unpaired/supplementary
 * UTF-16 surrogates, RTL bidi controls and NUL/control-byte boundaries.
 *
 * Only pure-JVM callable APIs from the assigned ui/mail, ui/drawer and ui/digest files
 * are invoked:
 * - ConversationGroups.kt: DrawerTool.matches, groupConversations
 * - DrawerChrome.kt: shortcutColumns
 * - InboxDialog.kt: LazyListScope.mailText (observed through JVM-only dynamic proxies)
 * - MailCodeGuide.kt: openMailCodePage
 * - MailAccountScreen.kt: checkLabel
 */
class Fuzz_C2Early_T45_UiMailDrawerDigest_ReDoS__Test {

    private companion object {
        val DRAWER_TERMS = mapOf(
            DrawerTool.HOME to "智能家居 设备 场景 灯光 控灯 开灯 关灯 Home Assistant HA MQTT NFC 蓝牙",
            DrawerTool.MARKET to "插件市场 社区 扩展 商店 模板 制作 导入 下载 GitHub Plugin Market Community",
            DrawerTool.NOTES to "笔记本 随记 写作",
            DrawerTool.GALLERY to "图库 相册 照片 视频",
            DrawerTool.GUIDE to "引导 帮助 新手 教程 工具 加号 + ＋"
        )

        val ASCII_WHITESPACE = charArrayOf(' ', '\t', '\n', '\r', '\u000B', '\u000C')

        val UNICODE_WHITESPACE: List<Char> = listOf(
            '\u00A0', '\u1680', '\u2000', '\u2001', '\u2002', '\u2003', '\u2004',
            '\u2005', '\u2006', '\u2007', '\u2008', '\u2009', '\u200A', '\u2028',
            '\u2029', '\u202F', '\u205F', '\u3000'
        ).filter { it.isWhitespace() }

        val BIDI_CONTROLS = listOf(
            '\u061C', '\u200E', '\u200F', '\u202A', '\u202B', '\u202C', '\u202D',
            '\u202E', '\u2066', '\u2067', '\u2068', '\u2069'
        )

        val CONTROL_CHARS: List<Char> = (0..0x1F).map { it.toChar() } +
            listOf('\u007F', '\u0085', '\u009F')

        val SURROGATE_FRAGMENTS = listOf(
            "\uD800", "\uDC00", "\uD83D", "\uDE00", "\uD83D\uDE00",
            "\uDBFF\uDFFF", "\uD800\uD800", "\uDC00\uDC00",
            "👨‍👩‍👧‍👦", "\u0000", "\u202E"
        )

        val SPECIAL_FLOATS = listOf(
            Float.NaN,
            Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY,
            Float.MAX_VALUE,
            -Float.MAX_VALUE,
            Float.MIN_VALUE,
            -Float.MIN_VALUE,
            0f,
            -0.0f,
            1f,
            -1f,
            840f,
            839.999f,
            840.001f
        )

        fun defaultReturnFor(type: Class<*>): Any? = when (type) {
            java.lang.Boolean.TYPE -> false
            java.lang.Byte.TYPE -> 0.toByte()
            java.lang.Short.TYPE -> 0.toShort()
            java.lang.Integer.TYPE -> 0
            java.lang.Long.TYPE -> 0L
            java.lang.Float.TYPE -> 0f
            java.lang.Double.TYPE -> 0.0
            java.lang.Character.TYPE -> '\u0000'
            java.lang.Void.TYPE -> null
            else -> null
        }
    }

    private fun recordFailure(failures: MutableList<String>, message: String) {
        if (failures.size < 24) failures += message
    }

    private fun describe(value: String): String {
        val sb = StringBuilder()
        for (ch in value.take(96)) {
            when {
                ch == '\n' -> sb.append("\\n")
                ch == '\r' -> sb.append("\\r")
                ch == '\t' -> sb.append("\\t")
                ch == '\\' -> sb.append("\\\\")
                ch.code < 0x20 || ch.code == 0x7F || ch.isHighSurrogate() || ch.isLowSurrogate() ->
                    sb.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                else -> sb.append(ch)
            }
        }
        return if (value.length > 96) "$sb...(len=${value.length})" else sb.toString()
    }

    private fun splitByKotlinWhitespace(value: String): List<String> {
        val out = mutableListOf<String>()
        val current = StringBuilder()
        for (ch in value) {
            if (ch.isWhitespace()) {
                if (current.isNotEmpty()) {
                    out += current.toString()
                    current.setLength(0)
                }
            } else {
                current.append(ch)
            }
        }
        if (current.isNotEmpty()) out += current.toString()
        return out
    }

    // ---------------------------------------------------------------------
    // 1. DrawerTool.matches: ReDoS patterns / megabyte-scale runs / controls
    // ---------------------------------------------------------------------

    @Test
    fun fuzzDrawerToolMatches_redosAndLongRepeats() {
        val rnd = Random(0x01D00 + 1)
        val failures = mutableListOf<String>()
        val tools = DrawerTool.entries
        val weirdTokens = listOf("Home", "Assistant", "x", "\u0000", "\u202E", "\uD800", "\uDC00", "😀")

        fun checkQuery(query: String, label: String, expectedTool: DrawerTool? = null) {
            try {
                val start = System.nanoTime()
                val results = tools.map { it.matches(query) }
                val elapsed = System.nanoTime() - start
                if (elapsed > 3_000_000_000L) {
                    recordFailure(
                        failures,
                        "$label len=${query.length} DrawerTool.matches took ${elapsed / 1_000_000}ms " +
                            "head='${describe(query)}'"
                    )
                }
                val again = tools.map { it.matches(query) }
                if (results != again) {
                    recordFailure(failures, "$label non-deterministic results for '${describe(query)}'")
                }
                if (query.isBlank() && results.any { it }) {
                    recordFailure(failures, "$label blank query matched: '${describe(query)}'")
                }
                if (expectedTool != null && !results[expectedTool.ordinal]) {
                    recordFailure(
                        failures,
                        "$label valid ASCII-separated query did not match $expectedTool: '${describe(query)}'"
                    )
                }
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "$label len=${query.length} DrawerTool.matches threw " +
                        "${t::class.qualifiedName}: ${t.message} head='${describe(query)}'"
                )
            }
        }

        repeat(420) { iter ->
            val query: String = when (rnd.nextInt(6)) {
                0 -> {
                    val unit = listOf(" ", "\t", "\r\n", "a", " \u0000", "\uD83D\uDE00", "\u202E")[
                        rnd.nextInt(7)
                    ]
                    val reps = if (rnd.nextInt(5) == 0) rnd.nextInt(20_000, 60_001) else rnd.nextInt(1, 4000)
                    buildString {
                        repeat(reps) { append(unit) }
                        if (rnd.nextBoolean()) append("Home")
                    }
                }
                1 -> {
                    val count = rnd.nextInt(1, 248)
                    buildString {
                        repeat(count) { i ->
                            if (i > 0) {
                                repeat(rnd.nextInt(1, 4)) {
                                    append(ASCII_WHITESPACE[rnd.nextInt(ASCII_WHITESPACE.size)])
                                }
                            }
                            if (rnd.nextInt(3) == 0) {
                                val tool = tools[rnd.nextInt(tools.size)]
                                val tokens = DRAWER_TERMS.getValue(tool).split(' ')
                                append(tokens[rnd.nextInt(tokens.size)])
                            } else {
                                append(weirdTokens[rnd.nextInt(weirdTokens.size)])
                            }
                        }
                    }
                }
                2 -> {
                    val pattern = listOf("a ", " a", "a\t", "a\n", "a\u000Ba", "a\u000Ca", "a \u0000", "a\r\n")[
                        rnd.nextInt(8)
                    ]
                    val reps = rnd.nextInt(1, 3001)
                    buildString {
                        if (rnd.nextBoolean()) append("Home ")
                        repeat(reps) { append(pattern) }
                        append("Assistant")
                    }
                }
                3 -> {
                    val tool = tools[rnd.nextInt(tools.size)]
                    val tokens = DRAWER_TERMS.getValue(tool).split(' ')
                    val count = rnd.nextInt(1, 5)
                    buildString {
                        repeat(rnd.nextInt(0, 4)) { append(ASCII_WHITESPACE[rnd.nextInt(ASCII_WHITESPACE.size)]) }
                        repeat(count) { i ->
                            if (i > 0) {
                                repeat(rnd.nextInt(1, 3)) {
                                    append(ASCII_WHITESPACE[rnd.nextInt(ASCII_WHITESPACE.size)])
                                }
                            }
                            append(tokens[rnd.nextInt(tokens.size)])
                        }
                        repeat(rnd.nextInt(0, 4)) { append(ASCII_WHITESPACE[rnd.nextInt(ASCII_WHITESPACE.size)]) }
                    }
                }
                4 -> {
                    val hugeToken = if (rnd.nextBoolean()) {
                        "a".repeat(rnd.nextInt(0, 12_000))
                    } else {
                        "😀".repeat(rnd.nextInt(0, 6000))
                    }
                    buildString {
                        append("Home")
                        repeat(rnd.nextInt(1, 500)) { append(' ') }
                        append(hugeToken)
                        if (rnd.nextBoolean()) append("\u0000")
                    }
                }
                else -> {
                    val pool = listOf(
                        "\u0000", "\u0001", "\u0007", "\u001B", "\u007F", "\u202E",
                        "\u202A\u200F", "\u200B", "\uFEFF", "\uD800", "\uDC00", "😀", "x"
                    )
                    val n = rnd.nextInt(0, 2000)
                    buildString {
                        repeat(n) { append(pool[rnd.nextInt(pool.size)]) }
                        if (rnd.nextInt(7) == 0) append(" Home")
                    }
                }
            }
            checkQuery(query, "iter=$iter")
        }

        // Explicit megabyte-scale pathological runs outside the mutation loop.
        checkQuery("Home" + " ".repeat(400_000), "huge-trailing-spaces", DrawerTool.HOME)
        checkQuery((" ".repeat(200) + "Home").repeat(500), "huge-token-run")
        checkQuery("a ".repeat(100_000), "huge-repeated-pair")
        checkQuery("\u0000 ".repeat(100_000), "huge-nul-space-run")

        assertTrue(
            "DrawerTool.matches ReDoS/long-repeat fuzz failures (${failures.size} shown):\n" +
                failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 2. DrawerTool.matches: Unicode whitespace / bidi / surrogate / NUL
    // ---------------------------------------------------------------------

    @Test
    fun fuzzDrawerToolMatches_unicodeWhitespaceBidiSurrogatesAndControls() {
        val rnd = Random(0x01D00 + 2)
        val failures = mutableListOf<String>()
        val tools = DrawerTool.entries

        // Deterministic regression probes for the Kotlin isWhitespace vs Java \s mismatch.
        val probes = listOf(
            Triple(DrawerTool.NOTES, "笔记本\u3000随记", "U+3000 IDEOGRAPHIC SPACE"),
            Triple(DrawerTool.HOME, "Home\u00A0Assistant", "U+00A0 NO-BREAK SPACE"),
            Triple(DrawerTool.MARKET, "GitHub\u2003Plugin", "U+2003 EM SPACE"),
            Triple(DrawerTool.GALLERY, "图库\u2028照片", "U+2028 LINE SEPARATOR")
        )
        for ((tool, query, label) in probes) {
            val actual = tool.matches(query)
            if (!actual) {
                recordFailure(
                    failures,
                    "probe $label tool=$tool query='${describe(query)}' expected=true actual=$actual " +
                        "(ConversationGroups.kt:45 Regex(\"\\\\s+\") does not split Kotlin Unicode whitespace)"
                )
            }
        }

        repeat(400) { iter ->
            val query: String = when (rnd.nextInt(5)) {
                0 -> {
                    val tool = tools[rnd.nextInt(tools.size)]
                    val tokens = DRAWER_TERMS.getValue(tool).split(' ')
                    val count = rnd.nextInt(2, 5)
                    buildString {
                        repeat(rnd.nextInt(0, 3)) {
                            append(UNICODE_WHITESPACE[rnd.nextInt(UNICODE_WHITESPACE.size)])
                        }
                        repeat(count) { i ->
                            if (i > 0) {
                                repeat(rnd.nextInt(1, 3)) {
                                    append(UNICODE_WHITESPACE[rnd.nextInt(UNICODE_WHITESPACE.size)])
                                }
                            }
                            append(tokens[rnd.nextInt(tokens.size)])
                        }
                        repeat(rnd.nextInt(0, 3)) {
                            append(UNICODE_WHITESPACE[rnd.nextInt(UNICODE_WHITESPACE.size)])
                        }
                    }
                }
                1 -> {
                    val tool = tools[rnd.nextInt(tools.size)]
                    val tokens = DRAWER_TERMS.getValue(tool).split(' ')
                    buildString {
                        repeat(rnd.nextInt(1, 3)) {
                            append(BIDI_CONTROLS[rnd.nextInt(BIDI_CONTROLS.size)])
                        }
                        append(tokens[rnd.nextInt(tokens.size)])
                        repeat(rnd.nextInt(1, 3)) {
                            append(BIDI_CONTROLS[rnd.nextInt(BIDI_CONTROLS.size)])
                        }
                        if (rnd.nextBoolean()) {
                            append(CONTROL_CHARS[rnd.nextInt(CONTROL_CHARS.size)])
                        }
                    }
                }
                2 -> {
                    val n = rnd.nextInt(1, 80)
                    buildString {
                        repeat(n) { append(SURROGATE_FRAGMENTS[rnd.nextInt(SURROGATE_FRAGMENTS.size)]) }
                        if (rnd.nextBoolean()) append("Home")
                    }
                }
                3 -> {
                    val unit = listOf("\u0000", "\u202E", "\u200F", "\u0007", "\u202A\u202C")[
                        rnd.nextInt(5)
                    ]
                    val n = rnd.nextInt(1, 1500)
                    buildString {
                        repeat(n) { append(unit) }
                        if (rnd.nextBoolean()) append("Home")
                    }
                }
                else -> {
                    val n = rnd.nextInt(0, 500)
                    buildString {
                        repeat(n) {
                            when (rnd.nextInt(4)) {
                                0 -> append(UNICODE_WHITESPACE[rnd.nextInt(UNICODE_WHITESPACE.size)])
                                1 -> append(BIDI_CONTROLS[rnd.nextInt(BIDI_CONTROLS.size)])
                                2 -> append(CONTROL_CHARS[rnd.nextInt(CONTROL_CHARS.size)])
                                else -> append(SURROGATE_FRAGMENTS[rnd.nextInt(SURROGATE_FRAGMENTS.size)])
                            }
                        }
                        if (rnd.nextInt(3) == 0) append(" Home")
                    }
                }
            }

            try {
                val results = tools.map { it.matches(query) }
                val again = tools.map { it.matches(query) }
                if (results != again) {
                    recordFailure(failures, "iter=$iter non-deterministic for '${describe(query)}'")
                }
                if (query.isBlank()) {
                    if (results.any { it }) {
                        recordFailure(failures, "iter=$iter blank query matched: '${describe(query)}'")
                    }
                } else {
                    val tokens = splitByKotlinWhitespace(query)
                    for (tool in tools) {
                        val expected = tokens.isNotEmpty() &&
                            tokens.all { DRAWER_TERMS.getValue(tool).contains(it, ignoreCase = true) }
                        val actual = results[tool.ordinal]
                        if (actual != expected) {
                            recordFailure(
                                failures,
                                "iter=$iter tool=$tool query='${describe(query)}' tokens=${tokens.size} " +
                                    "expected=$expected actual=$actual (ConversationGroups.kt:45)"
                            )
                        }
                    }
                }
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "iter=$iter DrawerTool.matches threw ${t::class.qualifiedName} on " +
                        "'${describe(query)}': ${t.message}"
                )
            }
        }

        assertTrue(
            "DrawerTool.matches Unicode/bidi/surrogate/control fuzz failures (${failures.size} shown):\n" +
                failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 3. mailText: surrogate chunk boundaries, RTL/NUL and huge repeats
    // ---------------------------------------------------------------------

    @Test
    fun fuzzMailText_surrogateRtlNulAndChunkBoundaries() {
        val rnd = Random(0x01D00 + 3)
        val failures = mutableListOf<String>()
        val composerStub = composerStub()
        val itemScopeStub = lazyItemScopeStub()
        val fragments = listOf(
            "a", "死", "😀", "\uD83D", "\uDE00", "\uD800", "\uDC00",
            "\u0000", "\u0001", "\u202E", "\u200F", "插件", " ", "\n", "\uFEFF", "\u200B"
        )
        var checkedNonBlank = 0

        fun checkText(text: String, label: String) {
            try {
                val capture = CaptureScope()
                capture.scope.mailText(text)
                if (text.isBlank()) {
                    if (capture.itemCalls != 1 || capture.itemCounts.isNotEmpty()) {
                        recordFailure(
                            failures,
                            "$label len=${text.length} blank scheduling itemCalls=${capture.itemCalls} " +
                                "itemsCalls=${capture.itemCounts}"
                        )
                    }
                } else {
                    checkedNonBlank++
                    val expectedCount = ((text.length.toLong() + 1199L) / 1200L).toInt()
                    if (capture.itemCounts != listOf(expectedCount)) {
                        recordFailure(
                            failures,
                            "$label len=${text.length} expected items($expectedCount) got ${capture.itemCounts}"
                        )
                    }
                    if (capture.itemCalls != 0) {
                        recordFailure(failures, "$label non-blank text emitted placeholder itemCalls=${capture.itemCalls}")
                    }
                    for ((chunkCount, fn) in capture.itemsLambdas) {
                        val indices: List<Int> = if (chunkCount <= 9) {
                            (0 until chunkCount).toList()
                        } else {
                            listOf(0, chunkCount / 2, chunkCount - 1).distinct()
                        }
                        for (chunkIndex in indices) {
                            val crash = invokeChunk(fn, chunkIndex, itemScopeStub, composerStub)
                            if (crash != null) {
                                recordFailure(
                                    failures,
                                    "$label len=${text.length} chunk=$chunkIndex/$chunkCount threw " +
                                        "${crash::class.qualifiedName}: ${crash.message} " +
                                        "head='${describe(text.take(48))}'"
                                )
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "$label len=${text.length} mailText threw ${t::class.qualifiedName}: ${t.message}"
                )
            }
        }

        // Deterministic boundary probes.
        checkText("", "probe-empty")
        checkText("\u0000", "probe-nul")
        checkText("\u202E".repeat(10), "probe-bidi")
        checkText("😀".repeat(600), "probe-emoji-1200")
        checkText("a".repeat(1199) + "😀", "probe-emoji-straddle-1200")
        checkText("😀".repeat(60_000), "probe-huge-emoji-120k")

        repeat(360) { iter ->
            val target = when (rnd.nextInt(10)) {
                0 -> 0
                1 -> 1
                2 -> 1199
                3 -> 1200
                4 -> 1201
                5 -> 2399
                6 -> 2400
                7 -> 2401
                8 -> rnd.nextInt(0, 5000)
                else -> (1200 * rnd.nextInt(1, 9) + rnd.nextInt(-2, 3)).coerceAtLeast(0)
            }
            val sb = StringBuilder()
            while (sb.length < target) {
                val frag = fragments[rnd.nextInt(fragments.size)]
                if (rnd.nextInt(8) == 0) {
                    repeat(rnd.nextInt(1, 8)) { sb.append(frag) }
                } else {
                    sb.append(frag)
                }
            }
            var text = if (sb.length > target) sb.substring(0, target) else sb.toString()
            if (rnd.nextInt(12) == 0 && target > 0) {
                text = "\uD83D" + text.take(target - 1)
            }
            checkText(text, "iter=$iter")
        }

        if (checkedNonBlank < 250) {
            recordFailure(failures, "insufficient non-blank samples checked: $checkedNonBlank")
        }
        assertTrue(
            "mailText surrogate/RTL/NUL/chunk fuzz failures (${failures.size} shown):\n" +
                failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 4. groupConversations: RTL/NUL/surrogate metadata, epochs, long runs
    // ---------------------------------------------------------------------

    @Test
    fun fuzzGroupConversations_longRepeatsSurrogatesRtlAndEpochEdges() {
        val rnd = Random(0x01D00 + 4)
        val failures = mutableListOf<String>()
        val zones = listOf(
            "UTC", "Asia/Shanghai", "America/New_York", "Pacific/Kiritimati",
            "Australia/Lord_Howe", "GMT+18:00", "GMT-18:00"
        ).map { ZoneId.of(it) }
        val fragments = listOf(
            "", "t", "\u0000", "\u202E", "\u202A\u200F", "\u200B", "\uFEFF",
            "\uD83D", "\uDE00", "😀", "死", "a".repeat(512), "😀".repeat(64)
        )

        repeat(360) { iter ->
            try {
                val zone = zones[rnd.nextInt(zones.size)]
                val today = when (rnd.nextInt(10)) {
                    0 -> LocalDate.of(2026, 1, 1)
                    1 -> LocalDate.of(1970, 1, 1)
                    2 -> LocalDate.of(1969, 12, 31)
                    3 -> LocalDate.MIN
                    4 -> LocalDate.MAX
                    else -> LocalDate.ofEpochDay(rnd.nextLong(-1_000_000L, 1_000_001L))
                }
                val count = rnd.nextInt(0, 36)
                val sessions = List(count) { idx ->
                    val updatedAt = when (rnd.nextInt(12)) {
                        0 -> Long.MIN_VALUE
                        1 -> Long.MAX_VALUE
                        2 -> Long.MIN_VALUE + 1
                        3 -> Long.MAX_VALUE - 1
                        4 -> -1L
                        5 -> 0L
                        6 -> 1L
                        else -> LocalDate.of(2026, 1, 1)
                            .plusDays(rnd.nextLong(-20L, 21L))
                            .atStartOfDay(zone)
                            .toInstant()
                            .toEpochMilli()
                    }
                    fun weirdText(): String = buildString {
                        repeat(rnd.nextInt(0, 5)) { append(fragments[rnd.nextInt(fragments.size)]) }
                        if (rnd.nextInt(40) == 0) append("😀".repeat(2000))
                    }
                    SessionMeta(
                        id = if (rnd.nextInt(20) == 0) "dup-id" else "s$idx-${rnd.nextInt(0, 64)}",
                        scope = SessionScope.entries[rnd.nextInt(SessionScope.entries.size)],
                        title = weirdText(),
                        pinned = rnd.nextBoolean(),
                        preview = weirdText(),
                        messageCount = rnd.nextInt(0, 100_000),
                        createdAt = if (rnd.nextBoolean()) 0L else Long.MIN_VALUE,
                        updatedAt = updatedAt
                    )
                }

                val groups = groupConversations(sessions, zone, today)
                val keys = groups.keys.toList()
                if (keys != keys.sortedBy { it.ordinal }) {
                    recordFailure(failures, "iter=$iter group keys not in enum order: $keys")
                }
                if (groups.values.any { it.isEmpty() }) {
                    recordFailure(failures, "iter=$iter empty group list present")
                }
                val flat = groups.values.flatten()
                if (flat.size != sessions.size) {
                    recordFailure(failures, "iter=$iter partition size changed: in=${sessions.size} out=${flat.size}")
                }
                if (sessions.groupingBy { it }.eachCount() != flat.groupingBy { it }.eachCount()) {
                    recordFailure(failures, "iter=$iter partition multiset changed")
                }
                groups.forEach { (group, list) ->
                    if (group == ConversationGroup.PINNED && list.any { !it.pinned }) {
                        recordFailure(failures, "iter=$iter unpinned session placed in PINNED")
                    }
                    if (group != ConversationGroup.PINNED && list.any { it.pinned }) {
                        recordFailure(failures, "iter=$iter pinned session placed outside PINNED: $group")
                    }
                    if (list.zipWithNext().any { (a, b) -> a.updatedAt < b.updatedAt }) {
                        recordFailure(failures, "iter=$iter group $group not sorted descending by updatedAt")
                    }
                }
                for (session in sessions) {
                    val day = Instant.ofEpochMilli(session.updatedAt).atZone(zone).toLocalDate()
                    val age = ChronoUnit.DAYS.between(day, today)
                    val expected = if (session.pinned) ConversationGroup.PINNED else when {
                        age <= 0 -> ConversationGroup.TODAY
                        age == 1L -> ConversationGroup.YESTERDAY
                        age < 7 -> ConversationGroup.WEEK
                        else -> ConversationGroup.EARLIER
                    }
                    val actual = groups.entries.firstOrNull { session in it.value }?.key
                    if (actual != expected) {
                        recordFailure(
                            failures,
                            "iter=$iter zone=$zone today=$today updatedAt=${session.updatedAt} " +
                                "pinned=${session.pinned} expected=$expected actual=$actual"
                        )
                    }
                }
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "iter=$iter groupConversations threw ${t::class.qualifiedName}: ${t.message}"
                )
            }
        }
        assertTrue(
            "groupConversations long/unicode/epoch fuzz failures (${failures.size} shown):\n" +
                failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 5. shortcutColumns + openMailCodePage + checkLabel boundaries
    // ---------------------------------------------------------------------

    @Test
    fun fuzzShortcutColumnsCodePageAndCheckLabelEdgeBoundaries() {
        val rnd = Random(0x01D00 + 5)
        val failures = mutableListOf<String>()
        val behaviors = listOf("ok", "security", "state", "npe", "iae", "unsupported", "runtime")

        val labels = MailCheck.entries.map(::checkLabel)
        assertEquals("checkLabel must map every MailCheck value distinctly", MailCheck.entries.size, labels.toSet().size)
        assertTrue("checkLabel resource ids must be non-zero", labels.all { it != 0 })

        fun expectedUrl(service: MailService): String = when (service) {
            MailService.QQ -> "https://wx.mail.qq.com/account#/?tab=safety"
            MailService.NETEASE ->
                "https://help.mail.163.com/faqDetail.do?code=" +
                    "d7a5dc8471cd0c0e8b4b8f4f8e49998b374173cfe9171305fa1ce630d7f67ac2a5feb28b66796d3b"
        }

        repeat(320) { iter ->
            val widthDp = if (rnd.nextBoolean()) {
                SPECIAL_FLOATS[rnd.nextInt(SPECIAL_FLOATS.size)]
            } else {
                Float.fromBits(rnd.nextInt())
            }
            val fontScale = if (rnd.nextBoolean()) {
                SPECIAL_FLOATS[rnd.nextInt(SPECIAL_FLOATS.size)]
            } else {
                Float.fromBits(rnd.nextInt())
            }
            try {
                val got = shortcutColumns(widthDp, fontScale)
                val scale = if (fontScale < 1f) 1f else fontScale
                val effective = widthDp / scale
                val expected = if (effective.isNaN() || effective < 840f) 2 else 4
                if (got != expected || (got != 2 && got != 4)) {
                    recordFailure(
                        failures,
                        "iter=$iter shortcutColumns(widthDp=$widthDp bits=${java.lang.Float.floatToRawIntBits(widthDp)}, " +
                            "fontScale=$fontScale bits=${java.lang.Float.floatToRawIntBits(fontScale)}) " +
                            "expected=$expected got=$got"
                    )
                }
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "iter=$iter shortcutColumns($widthDp, $fontScale) threw " +
                        "${t::class.qualifiedName}: ${t.message}"
                )
            }

            val service = MailService.entries[rnd.nextInt(MailService.entries.size)]
            val behavior = behaviors[rnd.nextInt(behaviors.size)]
            val attempts = mutableListOf<String>()
            val outcome = runCatching {
                openMailCodePage(service) { url ->
                    attempts += url
                    val msg = "\u0000\u202E\uD83D" + "x".repeat(rnd.nextInt(1, 2048))
                    when (behavior) {
                        "security" -> throw SecurityException(msg)
                        "state" -> throw IllegalStateException(msg)
                        "npe" -> throw NullPointerException(msg)
                        "iae" -> throw IllegalArgumentException(msg)
                        "unsupported" -> throw UnsupportedOperationException(msg)
                        "runtime" -> throw RuntimeException(msg)
                        else -> Unit
                    }
                }
            }
            if (attempts.size != 1 || attempts[0] != expectedUrl(service)) {
                recordFailure(
                    failures,
                    "iter=$iter service=$service behavior=$behavior attempts=$attempts expected=${expectedUrl(service)}"
                )
            }
            val uri = runCatching { URI(attempts.firstOrNull().orEmpty()) }.getOrNull()
            if (uri == null || uri.scheme != "https" || uri.host.isNullOrBlank() || uri.userInfo != null) {
                recordFailure(failures, "iter=$iter malformed URL contract: '$attempts'")
            }
            val expectedResult = behavior == "ok"
            if (outcome.isFailure) {
                val t = outcome.exceptionOrNull()
                recordFailure(
                    failures,
                    "iter=$iter openMailCodePage uncaught ${t?.let { it::class.qualifiedName }}: ${t?.message}"
                )
            } else if (outcome.getOrNull() != expectedResult) {
                recordFailure(
                    failures,
                    "iter=$iter service=$service behavior=$behavior returned ${outcome.getOrNull()} " +
                        "expected=$expectedResult"
                )
            }
        }
        assertTrue(
            "shortcutColumns/openMailCodePage/checkLabel boundary fuzz failures (${failures.size} shown):\n" +
                failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // JVM-only proxies/helpers for mailText (no Android Framework objects)
    // ---------------------------------------------------------------------

    private fun composerStub(): Composer {
        val handler = InvocationHandler { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.getOrNull(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "StubComposer"
                else -> defaultReturnFor(method.returnType)
            }
        }
        return Proxy.newProxyInstance(
            Composer::class.java.classLoader,
            arrayOf(Composer::class.java),
            handler
        ) as Composer
    }

    private fun lazyItemScopeStub(): LazyItemScope {
        val handler = InvocationHandler { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.getOrNull(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "StubLazyItemScope"
                else -> defaultReturnFor(method.returnType)
            }
        }
        return Proxy.newProxyInstance(
            LazyItemScope::class.java.classLoader,
            arrayOf(LazyItemScope::class.java),
            handler
        ) as LazyItemScope
    }

    private class CaptureScope {
        val itemCounts = mutableListOf<Int>()
        val itemsLambdas = mutableListOf<Pair<Int, Any>>()
        var itemCalls = 0

        val scope: LazyListScope = Proxy.newProxyInstance(
            LazyListScope::class.java.classLoader,
            arrayOf(LazyListScope::class.java),
            InvocationHandler { proxy, method, args ->
                when (method.name) {
                    "item" -> {
                        itemCalls++
                        null
                    }
                    "items" -> {
                        val count = (args?.getOrNull(0) as? Int) ?: -1
                        itemCounts += count
                        val fn = args?.firstOrNull { it is Function4<*, *, *, *, *> }
                        if (fn != null) itemsLambdas += count to fn
                        null
                    }
                    "stickyHeader" -> null
                    "equals" -> proxy === args?.getOrNull(0)
                    "hashCode" -> System.identityHashCode(proxy)
                    "toString" -> "CaptureLazyListScope"
                    else -> Fuzz_C2Early_T45_UiMailDrawerDigest_ReDoS__Test.defaultReturnFor(method.returnType)
                }
            }
        ) as LazyListScope
    }

    private fun invokeChunk(
        fn: Any,
        index: Int,
        itemScope: LazyItemScope,
        composer: Composer
    ): Throwable? {
        val method = fn.javaClass.methods.firstOrNull { candidate ->
            candidate.name == "invoke" &&
                candidate.parameterTypes.size == 4 &&
                candidate.parameterTypes[2].isInstance(composer)
        } ?: return null
        return try {
            method.isAccessible = true
            method.invoke(fn, itemScope, index, composer, 0)
            null
        } catch (t: Throwable) {
            var current: Throwable? = t
            var found: Throwable? = null
            var depth = 0
            while (current != null && depth < 8) {
                if (current is StringIndexOutOfBoundsException) {
                    found = current
                    break
                }
                current = if (current is InvocationTargetException) current.targetException else current.cause
                depth++
            }
            found
        }
    }
}
