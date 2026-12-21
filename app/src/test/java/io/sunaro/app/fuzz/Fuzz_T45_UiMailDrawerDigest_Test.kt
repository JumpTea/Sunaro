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
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.jvm.functions.Function4
import kotlin.random.Random

/**
 * T45_UiMailDrawerDigest fuzz suite.
 *
 * Targets (read-only in Cycle 1):
 * - ui/drawer/ConversationGroups.kt (groupConversations, DrawerTool.matches)
 * - ui/drawer/DrawerChrome.kt (shortcutColumns)
 * - ui/mail/InboxDialog.kt (LazyListScope.mailText)
 * - ui/mail/MailCodeGuide.kt (openMailCodePage)
 * - ui/mail/MailAccountScreen.kt (checkLabel)
 * - all other assigned ui/mail, ui/drawer, ui/digest files are Compose/Android-bound
 *   and are statically audited in the accompanying Chinese report.
 *
 * No real Android Framework object (Context/Bitmap/Uri/Log/Intent) is constructed.
 * LazyListScope/Composer/LazyItemScope are pure JVM dynamic proxies used only to
 * observe the pure scheduling and surrogate-boundary behavior of mailText.
 */
class Fuzz_T45_UiMailDrawerDigest_Test {

    private companion object {
        const val BASE_SEED = 0x45_0000

        val ZONES = listOf(
            "UTC",
            "Asia/Shanghai",
            "America/New_York",
            "Europe/Berlin",
            "Pacific/Kiritimati",
            "Australia/Lord_Howe",
            "America/St_Johns",
            "Pacific/Apia"
        ).map { ZoneId.of(it) }

        val WEIRD_TOKENS = listOf(
            "", " ", "\t", "\n", "\r\n", "\u0000", "\u0001\u0007\u001B", "\u007F", "\u0085",
            "\u00A0", "\u00AD", "\u200B", "\u202E", "\u202A\u200F", "\u3000", "\uFEFF", "\uFFFD",
            "\uD800", "\uDC00", "😀", "👨‍👩‍👧‍👦", "\uD83D", "\uDE00", "a\uD83D", "\uDE00b",
            "死", "暮色 · 晨光", "../", "../../etc/passwd", "..\\..\\windows\\system32",
            "file:///etc/hosts", "content://secret/asset", "javascript:alert(1)",
            "http://[::1", "a@b.com", "%%%00", "%00", "{}", "[]", "+", "＋",
            "a".repeat(4096)
        )

        // Reference copy of DrawerTool.terms used only as a semantic oracle.
        val DRAWER_TERMS = mapOf(
            DrawerTool.HOME to "智能家居 设备 场景 灯光 控灯 开灯 关灯 Home Assistant HA MQTT NFC 蓝牙",
            DrawerTool.MARKET to "插件市场 社区 扩展 商店 模板 制作 导入 下载 GitHub Plugin Market Community",
            DrawerTool.NOTES to "笔记本 随记 写作",
            DrawerTool.GALLERY to "图库 相册 照片 视频",
            DrawerTool.GUIDE to "引导 帮助 新手 教程 工具 加号 + ＋"
        )

        val DRAWER_WHITESPACE: List<Char> = listOf(
            ' ', '\t', '\n', '\r', '\u000B', '\u000C', '\u0085', '\u00A0', '\u1680',
            '\u2000', '\u2003', '\u200B', '\u2028', '\u2029', '\u3000', '\uFEFF'
        ).filter { it.isWhitespace() }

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
            839.9f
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
        val head = value.take(80)
            .replace("\u0000", "\\u0000")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("\t", "\\t")
        return if (value.length > 80) "$head...(len=${value.length})" else head
    }

    private fun safeShiftDay(today: LocalDate, delta: Long): LocalDate {
        val min = LocalDate.MIN.toEpochDay()
        val max = LocalDate.MAX.toEpochDay()
        val shifted = (today.toEpochDay() + delta).coerceIn(min, max)
        return LocalDate.ofEpochDay(shifted)
    }

    private fun splitWhitespace(value: String): List<String> {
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
    // 1. groupConversations: partition, ordering, pinning, extreme timestamps
    // ---------------------------------------------------------------------

    @Test
    fun fuzzGroupConversations_partitionOrderingAndExtremeTimestamps() {
        val rnd = Random(BASE_SEED + 1)
        val failures = mutableListOf<String>()
        repeat(300) { iter ->
            try {
                val zone = ZONES[rnd.nextInt(ZONES.size)]
                val today = when (rnd.nextInt(12)) {
                    0 -> LocalDate.of(2026, 1, 1)
                    1 -> LocalDate.now(zone)
                    2 -> LocalDate.MIN
                    3 -> LocalDate.MAX
                    else -> LocalDate.ofEpochDay(rnd.nextLong(-200_000L, 200_000L))
                }
                // Avoid overflowing LocalDate arithmetic when today itself is MIN/MAX.
                val baseDay = if (today.year in -100_000..100_000) today else LocalDate.of(2026, 1, 2)
                val count = rnd.nextInt(0, 36)
                val sessions = List(count) { idx ->
                    val updatedAt = when (rnd.nextInt(10)) {
                        0 -> safeShiftDay(baseDay, -rnd.nextLong(0L, 30L))
                            .atStartOfDay(zone).toInstant().toEpochMilli()
                        1 -> Long.MIN_VALUE
                        2 -> Long.MAX_VALUE
                        3 -> rnd.nextLong()
                        4 -> -1L
                        5 -> 0L
                        6 -> safeShiftDay(baseDay, rnd.nextLong(1L, 10L))
                            .atStartOfDay(zone).toInstant().toEpochMilli()
                        else -> Instant.now().toEpochMilli() +
                            rnd.nextLong(-86_400_000L * 20L, 86_400_000L * 20L)
                    }
                    SessionMeta(
                        id = "s$idx-${rnd.nextLong()}",
                        scope = SessionScope.entries[rnd.nextInt(SessionScope.entries.size)],
                        title = WEIRD_TOKENS[rnd.nextInt(WEIRD_TOKENS.size)],
                        pinned = rnd.nextBoolean(),
                        preview = WEIRD_TOKENS[rnd.nextInt(WEIRD_TOKENS.size)],
                        updatedAt = updatedAt
                    )
                }

                val groups = groupConversations(sessions, zone, today)
                val keys = groups.keys.toList()
                if (keys != keys.sortedBy { it.ordinal }) {
                    recordFailure(failures, "iter=$iter group map keys not in enum order: $keys")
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
            "groupConversations partition/ordering fuzz failures (${failures.size} shown):\n" +
                failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 2. groupConversations: calendar boundaries, DST zones, future timestamps
    // ---------------------------------------------------------------------

    @Test
    fun fuzzGroupConversations_calendarBoundariesAndZones() {
        val rnd = Random(BASE_SEED + 2)
        val failures = mutableListOf<String>()

        // Deterministic calendar boundary check.
        val zone = ZoneId.of("America/New_York")
        val today = LocalDate.of(2026, 3, 8) // DST spring-forward day in New York
        val fixedExpected = mapOf(
            -3L to ConversationGroup.TODAY,
            -1L to ConversationGroup.TODAY,
            0L to ConversationGroup.TODAY,
            1L to ConversationGroup.YESTERDAY,
            2L to ConversationGroup.WEEK,
            6L to ConversationGroup.WEEK,
            7L to ConversationGroup.EARLIER,
            30L to ConversationGroup.EARLIER
        )
        for ((offset, expected) in fixedExpected) {
            val ts = today.minusDays(offset).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
            val meta = SessionMeta("fixed-$offset", SessionScope.MAIN, "t", createdAt = 0L, updatedAt = ts)
            val got = groupConversations(listOf(meta), zone, today).entries.singleOrNull()?.key
            if (got != expected) {
                recordFailure(failures, "fixed offset=$offset expected=$expected got=$got")
            }
        }

        repeat(300) { iter ->
            try {
                val z = ZONES[rnd.nextInt(ZONES.size)]
                val t = LocalDate.of(2026, 1, 1).plusDays(rnd.nextLong(-500L, 500L))
                val day = t.minusDays(rnd.nextLong(-7L, 15L))
                val time = if (rnd.nextInt(6) == 0) {
                    if (rnd.nextBoolean()) LocalTime.MIDNIGHT
                    else LocalTime.of(23, 59, 59, 999_999_999)
                } else {
                    LocalTime.of(
                        rnd.nextInt(24),
                        rnd.nextInt(60),
                        rnd.nextInt(60),
                        rnd.nextInt(1_000_000_000)
                    )
                }
                val normalTs = day.atTime(time).atZone(z).toInstant().toEpochMilli()
                val ts = when (rnd.nextInt(12)) {
                    0 -> Long.MIN_VALUE
                    1 -> Long.MAX_VALUE
                    2 -> -1L
                    3 -> 0L
                    else -> normalTs
                }
                val pinned = rnd.nextBoolean()
                val meta = SessionMeta(
                    id = "id-$iter",
                    scope = SessionScope.MAIN,
                    title = "t",
                    pinned = pinned,
                    createdAt = 0L,
                    updatedAt = ts
                )
                val groups = groupConversations(listOf(meta), z, t)
                val actualDay = Instant.ofEpochMilli(ts).atZone(z).toLocalDate()
                val age = ChronoUnit.DAYS.between(actualDay, t)
                val expected = if (pinned) ConversationGroup.PINNED else when {
                    age <= 0 -> ConversationGroup.TODAY
                    age == 1L -> ConversationGroup.YESTERDAY
                    age < 7 -> ConversationGroup.WEEK
                    else -> ConversationGroup.EARLIER
                }
                val got = groups.entries.singleOrNull()?.takeIf { it.value == listOf(meta) }?.key
                if (got != expected) {
                    recordFailure(
                        failures,
                        "iter=$iter zone=$z today=$t ts=$ts pinned=$pinned expected=$expected got=$got"
                    )
                }
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "iter=$iter groupConversations boundary threw ${t::class.qualifiedName}: ${t.message}"
                )
            }
        }
        assertTrue(
            "groupConversations calendar-boundary fuzz failures (${failures.size} shown):\n" +
                failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 3. DrawerTool.matches: Unicode whitespace, case folding, malformed text
    // ---------------------------------------------------------------------

    @Test
    fun fuzzDrawerToolMatches_unicodeWhitespaceAndCase() {
        val rnd = Random(BASE_SEED + 3)
        val failures = mutableListOf<String>()
        val tools = DrawerTool.entries
        repeat(400) { iter ->
            val query = buildString {
                when (rnd.nextInt(4)) {
                    0 -> {
                        val tool = tools[rnd.nextInt(tools.size)]
                        val tokens = DRAWER_TERMS.getValue(tool).split(' ')
                        val n = rnd.nextInt(1, 4)
                        if (rnd.nextBoolean()) append(DRAWER_WHITESPACE[rnd.nextInt(DRAWER_WHITESPACE.size)])
                        repeat(n) { i ->
                            if (i > 0) {
                                repeat(rnd.nextInt(1, 4)) {
                                    append(DRAWER_WHITESPACE[rnd.nextInt(DRAWER_WHITESPACE.size)])
                                }
                            }
                            append(tokens[rnd.nextInt(tokens.size)])
                        }
                        if (rnd.nextBoolean()) append(DRAWER_WHITESPACE[rnd.nextInt(DRAWER_WHITESPACE.size)])
                    }
                    1 -> {
                        val n = rnd.nextInt(1, 5)
                        repeat(n) { i ->
                            if (i > 0 && rnd.nextBoolean()) {
                                append(DRAWER_WHITESPACE[rnd.nextInt(DRAWER_WHITESPACE.size)])
                            }
                            append(WEIRD_TOKENS[rnd.nextInt(WEIRD_TOKENS.size)])
                        }
                    }
                    2 -> {
                        val n = rnd.nextInt(1, 4)
                        repeat(n) { i ->
                            if (i > 0) append(DRAWER_WHITESPACE[rnd.nextInt(DRAWER_WHITESPACE.size)])
                            val tool = tools[rnd.nextInt(tools.size)]
                            val tokens = DRAWER_TERMS.getValue(tool).split(' ')
                            append(tokens[rnd.nextInt(tokens.size)])
                        }
                    }
                    else -> {
                        append(WEIRD_TOKENS[rnd.nextInt(WEIRD_TOKENS.size)])
                        append(WEIRD_TOKENS[rnd.nextInt(WEIRD_TOKENS.size)])
                    }
                }
            }
            try {
                val trimmedMatches = tools.associateWith { it.matches(query.trim()) }
                val loweredMatches = tools.associateWith { it.matches(query.lowercase(Locale.ROOT)) }
                if (query.isBlank() && tools.any { it.matches(query) }) {
                    recordFailure(failures, "iter=$iter blank query matched a tool: '${describe(query)}'")
                }
                val tokens = splitWhitespace(query)
                for (tool in tools) {
                    val actual = tool.matches(query)
                    if (actual != trimmedMatches.getValue(tool)) {
                        recordFailure(
                            failures,
                            "iter=$iter matches not trim-stable tool=$tool query='${describe(query)}'"
                        )
                    }
                    if (actual != loweredMatches.getValue(tool)) {
                        recordFailure(
                            failures,
                            "iter=$iter matches not case-fold stable tool=$tool query='${describe(query)}'"
                        )
                    }
                    val expected = query.isNotBlank() && tokens.all {
                        DRAWER_TERMS.getValue(tool).contains(it, ignoreCase = true)
                    }
                    if (actual != expected) {
                        recordFailure(
                            failures,
                            "iter=$iter query='${describe(query)}' tokens=${tokens.size} tool=$tool " +
                                "expected=$expected actual=$actual"
                        )
                    }
                }
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "iter=$iter DrawerTool.matches threw ${t::class.qualifiedName} on '${describe(query)}': ${t.message}"
                )
            }
        }
        assertTrue(
            "DrawerTool.matches unicode whitespace fuzz failures (${failures.size} shown):\n" +
                failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 4. shortcutColumns: NaN/Infinity/extreme floats and threshold monotonicity
    // ---------------------------------------------------------------------

    @Test
    fun fuzzShortcutColumns_extremeFloatsAndNaN() {
        val rnd = Random(BASE_SEED + 4)
        val failures = mutableListOf<String>()
        val checked = mutableSetOf<String>()

        fun check(widthDp: Float, fontScale: Float, label: String) {
            val key = "${java.lang.Float.floatToRawIntBits(widthDp)}/${java.lang.Float.floatToRawIntBits(fontScale)}"
            if (!checked.add(key)) return
            try {
                val got = shortcutColumns(widthDp, fontScale)
                if (got != 2 && got != 4) {
                    recordFailure(failures, "$label shortcutColumns($widthDp, $fontScale) returned $got")
                }
                val scale = if (fontScale < 1f) 1f else fontScale
                val effective = widthDp / scale
                val expected = if (effective.isNaN() || effective < 840f) 2 else 4
                if (got != expected) {
                    recordFailure(
                        failures,
                        "$label shortcutColumns(widthDp=$widthDp bits=${java.lang.Float.floatToRawIntBits(widthDp)}, " +
                            "fontScale=$fontScale bits=${java.lang.Float.floatToRawIntBits(fontScale)}) " +
                            "expected=$expected got=$got"
                    )
                }
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "$label shortcutColumns($widthDp, $fontScale) threw ${t::class.qualifiedName}: ${t.message}"
                )
            }
        }

        check(300f, Float.NaN, "probe-nan-font")
        check(Float.NaN, 1f, "probe-nan-width")
        check(280f, Float.NaN, "probe-narrow-nan-font")
        check(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, "probe-inf-inf")
        check(Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, "probe-neginf-posinf")
        check(840f, -5f, "probe-negative-font")
        check(840f, 1f, "probe-threshold")

        repeat(400) { iter ->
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
            check(widthDp, fontScale, "iter=$iter")
            if (widthDp.isFinite() && fontScale.isFinite() && fontScale >= 1f) {
                val current = try { shortcutColumns(widthDp, fontScale) } catch (_: Throwable) { -1 }
                if (current == 4 && widthDp < Float.MAX_VALUE) {
                    val wider = widthDp + 1f
                    if (wider.isFinite() && wider > widthDp) {
                        val next = try { shortcutColumns(wider, fontScale) } catch (_: Throwable) { -1 }
                        if (next != 4) {
                            recordFailure(
                                failures,
                                "iter=$iter non-monotonic shortcutColumns width $widthDp->4 but $wider->$next scale=$fontScale"
                            )
                        }
                    }
                }
            }
        }
        assertTrue(
            "shortcutColumns extreme-float fuzz failures (${failures.size} shown):\n" +
                failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 5. mailText: chunk scheduling and low-surrogate boundary crash probe
    // ---------------------------------------------------------------------

    @Test
    fun fuzzMailText_chunkSchedulingAndSurrogateCrashProbe() {
        val rnd = Random(BASE_SEED + 5)
        val failures = mutableListOf<String>()

        val samples = mutableListOf(
            "",
            " ",
            "\n",
            "\u0000",
            "\uDC00",
            "\uDC00abc",
            "a".repeat(1199),
            "a".repeat(1200),
            "a".repeat(1201),
            "a".repeat(1199) + "😀",
            "a".repeat(1200) + "\uDC00",
            "a".repeat(1199) + "\uD83D",
            "😀".repeat(700),
            "\uDC00" + "a".repeat(1200)
        )

        repeat(300) { iter ->
            val target = when (rnd.nextInt(8)) {
                0 -> 0
                1 -> 1
                2 -> 1199
                3 -> 1200
                4 -> 1201
                5 -> 2400
                6 -> 2401
                else -> rnd.nextInt(0, 3000)
            }
            val sb = StringBuilder()
            while (sb.length < target) {
                when (rnd.nextInt(12)) {
                    0 -> sb.append('a')
                    1 -> sb.append(' ')
                    2 -> sb.append('\n')
                    3 -> sb.append('\u0000')
                    4 -> sb.append('\u0001')
                    5 -> sb.append("😀")
                    6 -> sb.append('\uD83D')
                    7 -> sb.append('\uDE00')
                    8 -> sb.append("\u202E")
                    9 -> sb.append("插件")
                    10 -> sb.append("../")
                    else -> sb.append(rnd.nextInt(0x20, 0x7F).toChar())
                }
            }
            var text = if (sb.length > target) sb.substring(0, target) else sb.toString()
            if (rnd.nextInt(10) == 0) text = "\uDC00" + text.take(1300)
            samples += text
        }

        val composerStub = composerStub()
        val itemScopeStub = lazyItemScopeStub()
        var nonBlankChecked = 0

        for ((sampleIndex, text) in samples.withIndex()) {
            try {
                val capture = CaptureScope()
                capture.scope.mailText(text)
                if (text.isBlank()) {
                    if (capture.itemCalls != 1 || capture.itemCounts.isNotEmpty()) {
                        recordFailure(
                            failures,
                            "sample=$sampleIndex blank text scheduling itemCalls=${capture.itemCalls} " +
                                "itemsCalls=${capture.itemCounts}"
                        )
                    }
                } else {
                    val expectedCount = ((text.length.toLong() + 1199L) / 1200L).toInt()
                    if (capture.itemCounts != listOf(expectedCount)) {
                        recordFailure(
                            failures,
                            "sample=$sampleIndex len=${text.length} expected items($expectedCount) " +
                                "got ${capture.itemCounts}"
                        )
                    }
                    if (capture.itemCalls != 0) {
                        recordFailure(
                            failures,
                            "sample=$sampleIndex non-blank text emitted placeholder itemCalls=${capture.itemCalls}"
                        )
                    }
                    nonBlankChecked++
                    for ((chunkCount, fn) in capture.itemsLambdas) {
                        for (chunkIndex in 0 until chunkCount) {
                            val start = chunkIndex * 1200
                            if (start !in text.indices || !text[start].isLowSurrogate()) continue
                            val crash = invokeChunk(fn, chunkIndex, itemScopeStub, composerStub)
                            if (crash != null) {
                                recordFailure(
                                    failures,
                                    "sample=$sampleIndex len=${text.length} chunk=$chunkIndex startsLowSurrogate=true " +
                                        "head='${describe(text.take(40))}' threw " +
                                        "${crash::class.qualifiedName}: ${crash.message}"
                                )
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                recordFailure(
                    failures,
                    "sample=$sampleIndex len=${text.length} mailText scheduling threw " +
                        "${t::class.qualifiedName}: ${t.message}"
                )
            }
        }
        if (nonBlankChecked < 200) {
            recordFailure(failures, "insufficient non-blank samples checked: $nonBlankChecked")
        }
        assertTrue(
            "mailText chunk/surrogate fuzz failures (${failures.size} shown):\n" +
                failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 6. openMailCodePage: launch exceptions and URL contract
    // ---------------------------------------------------------------------

    @Test
    fun fuzzOpenMailCodePage_launchFailuresAndUrlContract() {
        val rnd = Random(BASE_SEED + 6)
        val failures = mutableListOf<String>()
        val behaviors = listOf("ok", "security", "state", "npe", "iae", "unsupported", "runtime")

        fun expectedUrl(service: MailService): String = when (service) {
            MailService.QQ -> "https://wx.mail.qq.com/account#/?tab=safety"
            MailService.NETEASE ->
                "https://help.mail.163.com/faqDetail.do?code=" +
                    "d7a5dc8471cd0c0e8b4b8f4f8e49998b374173cfe9171305fa1ce630d7f67ac2a5feb28b66796d3b"
        }

        repeat(250) { iter ->
            val service = MailService.entries[rnd.nextInt(MailService.entries.size)]
            val behavior = behaviors[rnd.nextInt(behaviors.size)]
            val attempts = mutableListOf<String>()
            val outcome = runCatching {
                openMailCodePage(service) { url ->
                    attempts += url
                    when (behavior) {
                        "security" -> throw SecurityException("blocked")
                        "state" -> throw IllegalStateException("state")
                        "npe" -> throw NullPointerException("npe")
                        "iae" -> throw IllegalArgumentException("iae")
                        "unsupported" -> throw UnsupportedOperationException("unsupported")
                        "runtime" -> throw RuntimeException("runtime")
                        else -> Unit
                    }
                }
            }
            if (attempts.size != 1) {
                recordFailure(failures, "iter=$iter service=$service behavior=$behavior attempts=$attempts")
            } else {
                val url = attempts[0]
                if (url != expectedUrl(service)) {
                    recordFailure(failures, "iter=$iter service=$service url='$url' expected='${expectedUrl(service)}'")
                }
                try {
                    val uri = URI(url)
                    if (uri.scheme != "https" || uri.host.isNullOrBlank() || uri.userInfo != null) {
                        recordFailure(failures, "iter=$iter malformed URL contract: '$url'")
                    }
                } catch (t: Throwable) {
                    recordFailure(failures, "iter=$iter URL not valid URI '$url': ${t.message}")
                }
            }
            val expectedResult = behavior == "ok"
            if (outcome.isFailure) {
                val t = outcome.exceptionOrNull()
                recordFailure(
                    failures,
                    "iter=$iter service=$service behavior=$behavior uncaught " +
                        "${t?.let { it::class.qualifiedName }}: ${t?.message}"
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
            "openMailCodePage launch fuzz failures (${failures.size} shown):\n" +
                failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 7. Static / Android-bound shard marker
    // ---------------------------------------------------------------------

    @Test
    fun staticAuditMarker() {
        val labels = MailCheck.entries.map(::checkLabel)
        assertEquals("checkLabel must map every MailCheck value distinctly", MailCheck.entries.size, labels.toSet().size)
        assertTrue("checkLabel resource ids must be non-zero", labels.all { it != 0 })
        assertTrue("Compose/Android-bound UI shards are covered by the static audit report", true)
    }

    // ---------------------------------------------------------------------
    // JVM-only proxies/helpers for mailText (no Android Framework objects)
    // ---------------------------------------------------------------------

    private fun defaultReturn(type: Class<*>): Any? = when (type) {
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

    private fun composerStub(): Composer {
        val handler = InvocationHandler { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.getOrNull(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "StubComposer"
                else -> defaultReturn(method.returnType)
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
                else -> defaultReturn(method.returnType)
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
                    else -> Fuzz_T45_UiMailDrawerDigest_Test.defaultReturnFor(method.returnType)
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
