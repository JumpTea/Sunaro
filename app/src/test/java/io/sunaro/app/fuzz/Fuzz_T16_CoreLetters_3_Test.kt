// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.letters.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

class Fuzz_T16_CoreLetters_3_Test {

    private fun weird(r: Random, maxParts: Int = 8): String {
        val parts = listOf(
            "", "a", "中文", "😀", "\uD800", "\uDC00", "\u0000", "\u0001", "\u0007",
            "\n", "\r", "\t", "\u202E", "../", "\\", "\"", "?", "#", "@", "%2e",
            " ".repeat(3), "x".repeat(200), "עברית", "🙂🙃", "[ ]", "- "
        )
        return buildString {
            repeat(r.nextInt(maxParts + 1)) { append(parts[r.nextInt(parts.size)]) }
        }
    }

    private fun jsonString(s: String): String = buildString {
        append('"')
        for (ch in s) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20 || ch.code == 0x7F || ch.isHighSurrogate() || ch.isLowSurrogate()) {
                    append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    append(ch)
                }
            }
        }
        append('"')
    }

    private fun sha256Hex(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun xmlEscape(s: String): String = buildString {
        for (ch in s) when (ch) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&apos;")
            else -> append(ch)
        }
    }

    private fun zipOf(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, data) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun randomCandidate(r: Random, cap: Int): String {
        val pieces = listOf(
            "", "a", "中", "😀", "\uD800", "\uDC00", "\u0000", "\u0007", "\n", "\t",
            "\"", "\\", "../", " ", "×", "עברית", "x".repeat(50)
        )
        if (r.nextInt(12) == 0) return "a".repeat(cap + 1)
        val s = buildString { repeat(r.nextInt(14)) { append(pieces[r.nextInt(pieces.size)]) } }
        return if (s.length > cap + 5) s.take(cap + 5) else s
    }

    private fun mutateString(r: Random, s: String): String {
        val chars = charArrayOf('{', '}', '[', ']', ':', '"', '\\', '\u0000', 'a', '\n')
        val sb = StringBuilder(s)
        when (r.nextInt(4)) {
            0 -> if (sb.isNotEmpty()) sb.deleteCharAt(r.nextInt(sb.length))
            1 -> sb.insert(r.nextInt(sb.length + 1), chars[r.nextInt(chars.size)])
            2 -> if (sb.isNotEmpty()) sb.setCharAt(r.nextInt(sb.length), chars[r.nextInt(chars.size)])
            else -> {
                val out = StringBuilder()
                repeat(r.nextInt(10)) {
                    out.append(if (sb.isEmpty()) 'x' else sb[r.nextInt(sb.length)])
                }
                return out.toString()
            }
        }
        return sb.toString()
    }

    @Test
    fun monitorSummaryAndPagePriceFuzz() {
        val r = Random(0x16C0_1101)
        var failure: String? = null
        fun bad(msg: String) {
            if (failure == null) failure = msg
        }
        val tokens = listOf(
            "¥", "￥", "元", "0", "1", "9", "12", "99", "12345678", "9".repeat(12),
            ".", ".5", ".12", ".123", ",", "，", " ", "\t", "\n", "\r", "\u0000", "\u0007",
            "起", "/", "每", "万", "千", "折", "%", "–", "~", "至", "-", "约", "券", "定金", "预付",
            "😀", "中", "\uD800", "\uDC00", "\u202E", "NaN", "Infinity", "e3"
        )
        val candidates = listOf(
            "", "0", "1", "12", "12.3", "12.34", "99999999.99", "100000000", "01",
            ".5", "1.", "-1", "1.234", "１２", "1e3", "NaN", "Infinity", "99999999.999",
            "9".repeat(100), "0".repeat(8)
        )
        repeat(300) { i ->
            try {
                val candidate = if (i < candidates.size) candidates[i] else buildString {
                    repeat(r.nextInt(15)) { append(tokens[r.nextInt(tokens.size)]) }
                }
                val cents = PagePrice.cents(candidate)
                if (cents != null && cents !in 0L..9_999_999_999L) {
                    bad("iter=$i cents out of range=$cents candidate=${candidate.take(80)}")
                }
                val text = when (i) {
                    0 -> ""
                    1 -> "a".repeat(10_000)
                    2 -> "¥" + "9".repeat(5_000)
                    3 -> "😀".repeat(600)
                    else -> buildString {
                        repeat(r.nextInt(30)) { append(tokens[r.nextInt(tokens.size)]) }
                    }
                }
                val extracted = PagePrice.extract(text)
                if (extracted != null && extracted !in 0L..9_999_999_999L) {
                    bad("iter=$i extract out of range=$extracted text=${text.take(80)}")
                }
                val target = when (r.nextInt(6)) {
                    0 -> null
                    1 -> 0L
                    2 -> 1L
                    3 -> 9_999_999_999L
                    4 -> -1L
                    else -> r.nextLong()
                }
                val cadence = MonitorCadence.values()[r.nextInt(MonitorCadence.values().size)]
                val summary = MonitorSummary(
                    cadence = cadence,
                    target = target,
                    retainPreview = r.nextBoolean(),
                    lastPrice = if (r.nextBoolean()) null else r.nextLong(),
                    uncertain = r.nextBoolean(),
                    sample = weird(r, 12),
                    before = weird(r, 12),
                    count = r.nextInt(-1000, 1000),
                    waiting = if (i % 37 == 0) Int.MAX_VALUE else r.nextInt(20),
                    since = when (r.nextInt(4)) {
                        0 -> 0L
                        1 -> r.nextLong()
                        2 -> r.nextLong(1L, Long.MAX_VALUE)
                        else -> 1_700_000_000_000L
                    },
                    reported = r.nextLong()
                )
                val now = when (r.nextInt(4)) {
                    0 -> 0L
                    1 -> r.nextLong()
                    2 -> 1_700_000_000_000L
                    else -> r.nextLong(1L, Long.MAX_VALUE)
                }
                val out = summary.observe(text, r.nextBoolean(), now)
                if (out.cadence != cadence || out.target != target || out.retainPreview != summary.retainPreview) {
                    bad("iter=$i observe changed immutable fields")
                }
                if (target == null && out.uncertain) bad("iter=$i uncertain=true with null target")
                if (out.sample.length > 380) bad("iter=$i sample too long=${out.sample.length}")
                if (out.sample.isNotEmpty() && out.sample.last().isHighSurrogate()) {
                    bad("iter=$i sample ends with high surrogate")
                }
                if (out.waiting < 0) {
                    bad("iter=$i waiting overflowed negative=${out.waiting} old=${summary.waiting} cadence=$cadence changed=${out.reported == now}")
                }
            } catch (t: Throwable) {
                bad("iter=$i MonitorSummary/PagePrice threw ${t::class.java.name}: ${t.message}")
            }
        }
        try {
            val extreme = MonitorSummary(cadence = MonitorCadence.DAILY, waiting = Int.MAX_VALUE, since = 1L)
                .observe("x", changed = true, now = 2L)
            if (extreme.waiting < 0) {
                bad("MonitorSummary.observe waiting overflow: waiting=${extreme.waiting}")
            }
        } catch (t: Throwable) {
            bad("MonitorSummary.observe extreme threw ${t::class.java.name}: ${t.message}")
        }
        failure?.let { fail(it) }
    }

    @Test
    fun nimAgendaAndCallLogFuzz() {
        val r = Random(0x16C0_1102)
        var failure: String? = null
        fun bad(msg: String) {
            if (failure == null) failure = msg
        }
        val known = listOf(
            "还有什么没做", "帮我看看还有什么没做吗？", "我的待办？", "我的提醒呢！",
            "帮我查一下待办事项", "清单还剩什么", "还差什么没带", "看看提醒和清单"
        )
        val agendaPool = listOf(
            "帮我", "给我", "看看", "查查", "列一下", "我", "还有什么没做", "我的待办",
            "待办事项", "提醒和清单", "吗", "呢", "？", "?", "。", "！", "!", " ", "\t",
            "\u0000", "😀", "\uD800", "עברית", "../"
        )
        repeat(300) { i ->
            try {
                val input = when {
                    i < known.size -> known[i]
                    i == 297 -> "a".repeat(51)
                    i == 298 -> "请列一下我的待办"
                    else -> buildString {
                        repeat(r.nextInt(9)) { append(agendaPool[r.nextInt(agendaPool.size)]) }
                    }
                }
                val requested = NimAgenda.requested(input)
                if (input.length > 50 && requested) bad("iter=$i requested=true for length=${input.length}")
                val tasks = List(r.nextInt(9)) {
                    val kind = TaskKind.values()[r.nextInt(TaskKind.values().size)]
                    val goal = if (r.nextInt(4) == 0) "" else weird(r, 4) + (if (r.nextBoolean()) "\n- item" else "")
                    AgentTaskState(
                        goal = goal,
                        kind = kind,
                        scheduled = r.nextLong(),
                        repeatDays = when (r.nextInt(4)) {
                            0 -> 0
                            1 -> 1
                            2 -> 7
                            else -> r.nextInt()
                        },
                        due = r.nextLong(),
                        phase = TaskPhase.values()[r.nextInt(TaskPhase.values().size)],
                        latestReportAt = when (r.nextInt(3)) {
                            0 -> 0L
                            1 -> r.nextLong()
                            else -> r.nextLong(1L, Long.MAX_VALUE)
                        },
                        offline = r.nextBoolean(),
                        handled = r.nextBoolean(),
                        checked = List(r.nextInt(4)) { r.nextInt(4) }.toSet()
                    )
                }
                val pending = NimAgenda.pending(tasks)
                for (t in pending) {
                    val eligible = t.awaitsUser ||
                        (!t.offline && !t.handled && t.kind == TaskKind.REMINDER &&
                            t.phase in setOf(TaskPhase.QUEUED, TaskPhase.RUNNING))
                    if (!eligible) bad("iter=$i pending included ineligible task")
                }
                for (j in 1 until pending.size) {
                    val prevKey = pending[j - 1].phase != TaskPhase.DONE
                    val curKey = pending[j].phase != TaskPhase.DONE
                    if (prevKey && !curKey) bad("iter=$i pending sort key violated")
                    if (prevKey == curKey && pending[j - 1].due > pending[j].due) {
                        bad("iter=$i pending due order violated")
                    }
                }
                for (t in tasks) {
                    if (t.awaitsUser) {
                        if (t.offline || t.cloud || t.handled || t.phase != TaskPhase.DONE ||
                            t.latestReportAt <= 0L || t.repeatDays != 0
                        ) bad("iter=$i awaitsUser invariant broken")
                        if (t.kind != TaskKind.REMINDER &&
                            DraftProtocol.pendingItems(t.goal).indices.none { it !in t.checked }
                        ) bad("iter=$i awaitsUser checklist invariant broken")
                    }
                }
            } catch (t: Throwable) {
                bad("iter=$i NimAgenda threw ${t::class.java.name}: ${t.message}")
            }
        }
        if (NimAgenda.requested("还 有 什 么 没 做 ？") != true) {
            bad("NimAgenda.requested rejected a valid spaced question")
        }
        repeat(250) { i ->
            try {
                val log = NimCallLog()
                val connected = when (r.nextInt(5)) {
                    0 -> 0L
                    1 -> 1L
                    2 -> 1_700_000_000_000L
                    3 -> r.nextLong(1L, Long.MAX_VALUE)
                    else -> r.nextLong()
                }
                val connectNow = if (r.nextBoolean()) {
                    if (connected > Long.MIN_VALUE + 10_000_000L) connected - r.nextLong(0L, 5_000_000L) else connected
                } else r.nextLong()
                if (r.nextBoolean()) log.connect(connectNow)
                val wasReady = log.ready
                repeat(r.nextInt(1, 6)) {
                    log.note(weird(r, 10), weird(r, 18))
                }
                val durNow = when (r.nextInt(5)) {
                    0 -> connectNow
                    1 -> if (connectNow > Long.MIN_VALUE + 10_000L) connectNow - r.nextLong(0L, 10_000L) else connectNow
                    2 -> if (connectNow < Long.MAX_VALUE - 10_000L) connectNow + r.nextLong(0L, 10_000L) else connectNow
                    3 -> r.nextLong()
                    else -> 1_700_000_000_000L
                }
                val duration = log.duration(durNow)
                if (!Regex("^[0-9]{2,}:[0-9]{2}$").matches(duration)) {
                    bad("iter=$i bad duration format=$duration")
                }
                if (durNow <= connectNow && duration != "00:00") {
                    bad("iter=$i duration overflow now=$durNow connected=$connectNow duration=$duration")
                }
                val finishNow = when (r.nextInt(4)) {
                    0 -> connectNow
                    1 -> durNow
                    2 -> r.nextLong()
                    else -> 1_700_000_000_000L
                }
                val issue = if (r.nextInt(4) == 0) null else weird(r, 4)
                val first = log.finish(finishNow, issue)
                if (first == null) bad("iter=$i first finish returned null")
                if (log.finish(finishNow, "second") != null) bad("iter=$i second finish returned non-null")
                if (first != null) {
                    if (wasReady && !first.startsWith("语音通话 · ")) bad("iter=$i ready finish title=$first")
                    if (!wasReady && !first.startsWith("语音通话 · 未接通")) bad("iter=$i not-ready finish title=$first")
                    log.note(weird(r, 6), weird(r, 6))
                    if (log.finish(finishNow, "after") != null) bad("iter=$i finish after finished accepted")
                }
            } catch (t: Throwable) {
                bad("iter=$i NimCallLog threw ${t::class.java.name}: ${t.message}")
            }
        }
        try {
            val log = NimCallLog()
            log.connect(1000L)
            val duration = log.duration(Long.MIN_VALUE)
            if (duration != "00:00") {
                bad("NimCallLog.duration overflow: connected=1000 now=Long.MIN_VALUE produced '$duration'")
            }
        } catch (t: Throwable) {
            bad("NimCallLog.duration extreme threw ${t::class.java.name}: ${t.message}")
        }
        failure?.let { fail(it) }
    }

    @Test
    fun nimErrandParserAndExtremeClockFuzz() {
        val r = Random(0x16C0_1103)
        var failure: String? = null
        fun bad(msg: String) {
            if (failure == null) failure = msg
        }
        val zones = listOf(
            ZoneId.of("UTC"), ZoneId.of("Asia/Shanghai"),
            ZoneId.of("America/New_York"), ZoneId.of("Pacific/Apia")
        )
        val tokens = listOf(
            "提醒我", "提醒一下", "叫我", "请", "麻烦", "帮我", "在", "今天", "明天", "明早", "明晚",
            "今晚", "后天", "每天", "凌晨", "早上", "上午", "中午", "下午", "晚上", "傍晚",
            "0", "1", "2", "9", "10", "11", "12", "13", "23", "24", "99", "零", "一", "两", "三",
            "十", "十二", "二十三", "九十九", "半", "点", "点半", "点分", "点30分", ":30", "：00",
            "分钟", "分", "小时", "个小时", "半小时", "个半小时", "天后", "之后", "以后",
            "出发", "出门", "开会", "提前", "1小时", "30分钟", "一会", "喝水", "交作业", "清单",
            "列清单", "购物清单", "待办事项", "，", ",", "；", ";", "、", "。", "！", "？", "?",
            " ", "\t", "\n", "\r", "：", ":", "- ", "[ ]", "[x]", "😀", "中文", "עברית",
            "\u0000", "\u0001", "\u202E", "\uD800", "\uDC00", "../", "x".repeat(120)
        )
        repeat(300) { i ->
            var text = ""
            var now = 0L
            var zone = zones[0]
            try {
                text = when (i) {
                    0 -> ""
                    1 -> "a".repeat(601)
                    2 -> "提醒我".repeat(200)
                    else -> buildString {
                        repeat(r.nextInt(10)) { append(tokens[r.nextInt(tokens.size)]) }
                    }
                }
                now = when {
                    i == 298 -> Long.MAX_VALUE
                    i == 299 -> Long.MIN_VALUE
                    i % 13 == 0 -> if (r.nextBoolean()) {
                        Long.MAX_VALUE - r.nextLong(0L, 100_000_000L)
                    } else {
                        Long.MIN_VALUE + r.nextLong(0L, 100_000_000L)
                    }
                    else -> 1_700_000_000_000L + r.nextLong(-10_000_000_000L, 10_000_000_000L)
                }
                zone = zones[r.nextInt(zones.size)]
                val items = NimErrand.items(text)
                if (items.any { it.isBlank() } || items.distinct().size != items.size) {
                    bad("iter=$i NimErrand.items returned blank or duplicate items=$items")
                }
                val parsed = NimErrand.from(text, now, zone)
                if (parsed != null) {
                    if (parsed.kind == TaskKind.DRAFT) bad("iter=$i from returned DRAFT")
                    val normalNow = if (now in -1_000_000_000_000L..4_000_000_000_000L) now else 1_700_000_000_000L
                    parsed.proposal(now)
                    val proposal = parsed.proposal(normalNow)
                    if (proposal != null) {
                        if (proposal.goal.isBlank() || proposal.goal.length > 600) {
                            bad("iter=$i proposal goal invalid len=${proposal.goal.length}")
                        }
                        if (proposal.goal.any { it.isISOControl() && it !in "\n\r\t" }) {
                            bad("iter=$i proposal goal has control chars")
                        }
                        if (proposal.due < normalNow || proposal.due <= 0L) {
                            bad("iter=$i proposal due invalid due=${proposal.due} now=$normalNow")
                        }
                        if (proposal.repeatDays !in setOf(0, 1, 7)) bad("iter=$i proposal repeat invalid")
                        if (parsed.kind == TaskKind.CHECKLIST && proposal.repeatDays != 0) {
                            bad("iter=$i checklist proposal repeat != 0")
                        }
                    }
                }
                val tomorrowNow = if (now == Long.MAX_VALUE || now == Long.MIN_VALUE) 1_700_000_000_000L else now
                val tm = NimErrand.tomorrowMorning(tomorrowNow, zone)
                if (tm <= 0L) bad("iter=$i tomorrowMorning non-positive=$tm")
            } catch (t: Throwable) {
                bad("iter=$i NimErrand threw ${t::class.java.name}: ${t.message} text=${text.take(80)} now=$now zone=$zone")
            }
        }
        val extremes = listOf<Pair<String, () -> Any?>>(
            "from(23点提醒我喝水, Long.MAX_VALUE, UTC)" to {
                NimErrand.from("23点提醒我喝水", Long.MAX_VALUE, ZoneId.of("UTC"))
            },
            "from(0点提醒我喝水, Long.MIN_VALUE, UTC)" to {
                NimErrand.from("0点提醒我喝水", Long.MIN_VALUE, ZoneId.of("UTC"))
            },
            "tomorrowMorning(Long.MAX_VALUE, UTC)" to {
                NimErrand.tomorrowMorning(Long.MAX_VALUE, ZoneId.of("UTC"))
            }
        )
        for ((label, block) in extremes) {
            try {
                block()
            } catch (t: Throwable) {
                bad("$label threw ${t::class.java.name}: ${t.message}")
            }
        }
        failure?.let { fail(it) }
    }

    @Test
    fun noteDifferenceAndOfficeTextFuzz() {
        val r = Random(0x16C0_1104)
        var failure: String? = null
        fun bad(msg: String) {
            if (failure == null) failure = msg
        }
        val pool = listOf(
            "", "a", "b", "\n", "\r\n", "中", "😀", "\uD800", "\uDC00", "\u0000",
            "\u202E", " ", "line1\nline2\n", "x".repeat(200), "../"
        )
        val safeParts = listOf(
            "a", "中", "😀", "\u202E", "עברית", "&", "<", ">", "\"", "'", " ",
            "\n", "\t", "../", "🙂", "z".repeat(80)
        )
        val entryNames = listOf(
            "word/document.xml", "xl/sharedStrings.xml", "xl/worksheets/sheet1.xml",
            "ppt/slides/slide1.xml", "xl/charts/chart1.xml", "../evil.xml",
            "xl/worksheets/sheet999999.xml", "ppt/slides/slide12.xml"
        )
        repeat(250) { i ->
            try {
                val before = when (i) {
                    0 -> ""
                    1 -> "a".repeat(5000)
                    else -> buildString { repeat(r.nextInt(13)) { append(pool[r.nextInt(pool.size)]) } }
                }
                val after = when (i) {
                    2 -> before
                    3 -> ""
                    4 -> before + pool[r.nextInt(pool.size)]
                    else -> buildString { repeat(r.nextInt(13)) { append(pool[r.nextInt(pool.size)]) } }
                }
                val diff = NoteDifference.compare(before, after)
                if (diff.prefix < 0 || diff.suffix < 0) bad("iter=$i negative diff counts")
                if (before == after && diff.removed != diff.added) bad("iter=$i identical strings diff changed")
                if (before.isEmpty() && diff.removed.isNotEmpty()) bad("iter=$i empty before removed nonempty")
                if (after.isEmpty() && diff.added.isNotEmpty()) bad("iter=$i empty after added nonempty")
                if (!before.contains(diff.removed) || !after.contains(diff.added)) {
                    bad("iter=$i diff slice not substring")
                }
            } catch (t: Throwable) {
                bad("iter=$i NoteDifference threw ${t::class.java.name}: ${t.message}")
            }
            try {
                if (i % 2 == 0) {
                    val type = when (i % 3) {
                        0 -> OfficeText.WORD
                        1 -> OfficeText.SHEET
                        else -> OfficeText.SLIDES
                    }
                    val payload = "hello-" + buildString {
                        repeat(r.nextInt(8)) { append(safeParts[r.nextInt(safeParts.size)]) }
                    }
                    val escaped = xmlEscape(payload)
                    val (name, xml) = when (type) {
                        OfficeText.WORD -> "word/document.xml" to
                            """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>$escaped</w:t></w:r></w:p></w:body></w:document>"""
                        OfficeText.SHEET -> "xl/worksheets/sheet1.xml" to
                            """<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData><row r="1"><c r="A1" t="inlineStr"><is><t>$escaped</t></is></c></row></sheetData></worksheet>"""
                        else -> "ppt/slides/slide1.xml" to
                            """<p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><p:cSld><p:spTree><p:sp><p:txBody><a:p><a:r><a:t>$escaped</a:t></a:r></a:p></p:txBody></p:sp></p:spTree></p:cSld></p:sld>"""
                    }
                    val zip = zipOf(listOf(name to xml.toByteArray(Charsets.UTF_8)))
                    val result = OfficeText.extract(ByteArrayInputStream(zip), type)
                    if (!result.contains("hello-")) bad("iter=$i OfficeText lost marker result=${result.take(120)}")
                    if (result.length > ProjectDocument.MAX_BYTES) bad("iter=$i OfficeText output too large")
                } else {
                    val type = if (r.nextInt(5) == 0) "application/octet-stream" else OfficeText.types[r.nextInt(OfficeText.types.size)]
                    val name = entryNames[r.nextInt(entryNames.size)]
                    val content = when (r.nextInt(5)) {
                        0 -> byteArrayOf(0, 1, 2, 3, 4, 5)
                        1 -> ("<!DOCTYPE x [<!ENTITY e \"boom\">]><w:document><w:body><w:p><w:r><w:t>&e;</w:t></w:r></w:p></w:body></w:document>").toByteArray()
                        2 -> ("<w:document><w:body>" + "<w:p>".repeat(80) + "x" + "</w:p>".repeat(80) + "</w:body></w:document>").toByteArray()
                        3 -> weird(r, 12).toByteArray()
                        else -> safeParts[r.nextInt(safeParts.size)].toByteArray()
                    }
                    val zip = if (r.nextInt(5) == 0) byteArrayOf(0x50, 0x4b, 0x03, 0x04) else {
                        zipOf(listOf(name to content))
                    }
                    try {
                        val result = OfficeText.extract(ByteArrayInputStream(zip), type)
                        if (result.isEmpty()) bad("iter=$i OfficeText returned empty string")
                        if (result.length > ProjectDocument.MAX_BYTES) bad("iter=$i OfficeText output over limit")
                    } catch (e: Throwable) {
                        val allowed = e is ProjectDocument.Oversize || e is ProjectDocument.Unsupported ||
                            e is ProjectDocument.Empty || e is java.io.IOException
                        if (!allowed) bad("iter=$i OfficeText malformed threw ${e::class.java.name}: ${e.message}")
                    }
                }
            } catch (t: Throwable) {
                bad("iter=$i OfficeText valid zip threw ${t::class.java.name}: ${t.message}")
            }
        }
        fun expectUnsupported(label: String, xml: String) {
            val zip = zipOf(listOf("word/document.xml" to xml.toByteArray(Charsets.UTF_8)))
            try {
                OfficeText.extract(ByteArrayInputStream(zip), OfficeText.WORD)
                bad("$label was accepted")
            } catch (e: ProjectDocument.Unsupported) {
                // expected
            } catch (t: Throwable) {
                bad("$label threw ${t::class.java.name} instead of Unsupported")
            }
        }
        expectUnsupported(
            "DTD/entity XML",
            """<!DOCTYPE w:document [<!ENTITY x "boom">]><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>&x;</w:t></w:r></w:p></w:body></w:document>"""
        )
        expectUnsupported(
            "deep nested XML",
            "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>" +
                "<w:p>".repeat(80) + "x" + "</w:p>".repeat(80) + "</w:body></w:document>"
        )
        failure?.let { fail(it) }
    }

    @Test
    fun offlineTicketSerializationAndReceiptFuzz() {
        val r = Random(0x16C0_1105)
        var failure: String? = null
        fun bad(msg: String) {
            if (failure == null) failure = msg
        }
        val nowBase = 1_700_000_000_000L
        val goodOutput = "hello\nworld 中 😀"
        val good = OfflineTicket(
            operation = "diff",
            left = "left line",
            right = "right line\n😀",
            expires = nowBase + 60_000L,
            id = "123e4567-e89b-12d3-a456-426614174000",
            protocol = 1
        )
        if (!good.valid(nowBase)) bad("known-good OfflineTicket rejected by valid()")
        val goodDigest = sha256Hex(good.encode())
        fun receipt(id: String, digest: String, output: String, protocolJson: String): String =
            "{\"id\":${jsonString(id)},\"digest\":${jsonString(digest)},\"output\":${jsonString(output)},\"protocol\":$protocolJson}"
        val goodRaw = receipt(good.id, goodDigest, goodOutput, "1")
        val goodReview = try {
            good.inspect(goodRaw, nowBase)
        } catch (t: Throwable) {
            bad("known-good inspect threw ${t::class.java.name}: ${t.message}")
            null
        }
        if (goodReview is ReceiptReview.Preview) {
            if (goodReview.output != goodOutput) bad("known-good preview output mismatch")
        } else {
            bad("known-good receipt not preview: ${(goodReview as? ReceiptReview.Rejected)?.issue}")
        }
        if (good.verify(goodRaw, nowBase) != goodOutput) bad("known-good verify mismatch")
        fun expectReject(label: String, raw: String, expected: ReceiptIssue? = null) {
            try {
                when (val review = good.inspect(raw, nowBase)) {
                    is ReceiptReview.Preview -> bad("$label unexpectedly accepted")
                    is ReceiptReview.Rejected -> if (expected != null && review.issue != expected) {
                        bad("$label expected $expected got ${review.issue}")
                    }
                }
            } catch (t: Throwable) {
                bad("$label threw ${t::class.java.name}: ${t.message}")
            }
        }
        expectReject(
            "duplicate id field",
            "{\"id\":${jsonString(good.id)},\"id\":${jsonString(good.id)},\"digest\":${jsonString(goodDigest)},\"output\":${jsonString(goodOutput)},\"protocol\":1}",
            ReceiptIssue.FORMAT
        )
        expectReject("string protocol", receipt(good.id, goodDigest, goodOutput, jsonString("1")), ReceiptIssue.VERSION)
        expectReject("protocol 2", receipt(good.id, goodDigest, goodOutput, "2"), ReceiptIssue.VERSION)
        expectReject("wrong id", receipt(UUID.randomUUID().toString(), goodDigest, goodOutput, "1"), ReceiptIssue.MISMATCH)
        expectReject("wrong digest", receipt(good.id, "0".repeat(64), goodOutput, "1"), ReceiptIssue.MISMATCH)
        expectReject("NUL output", receipt(good.id, goodDigest, "a\u0000b", "1"), ReceiptIssue.CONTENT)
        expectReject("empty output", receipt(good.id, goodDigest, "", "1"), ReceiptIssue.CONTENT)
        expectReject("array in raw", goodRaw + "[]", ReceiptIssue.FORMAT)
        expectReject("deep nested objects", "{".repeat(100) + goodRaw, ReceiptIssue.FORMAT)
        expectReject("oversize raw", receipt(good.id, goodDigest, "a".repeat(40_000), "1"), ReceiptIssue.SIZE)
        repeat(300) { i ->
            try {
                val op = listOf("diff", "outline", "", "DIFF", "delete", "diff ")[r.nextInt(6)]
                val left = randomCandidate(r, 4000)
                val right = randomCandidate(r, 4000)
                val expires = when (r.nextInt(10)) {
                    0 -> Long.MIN_VALUE
                    1 -> -1L
                    2 -> 0L
                    3 -> nowBase - 1L
                    4 -> nowBase
                    5 -> nowBase + 1L
                    6 -> nowBase + OfflineTicket.WINDOW
                    7 -> nowBase + OfflineTicket.WINDOW + 1L
                    8 -> Long.MAX_VALUE
                    else -> r.nextLong()
                }
                val id = when (r.nextInt(5)) {
                    0 -> UUID.randomUUID().toString()
                    1 -> UUID.randomUUID().toString().uppercase()
                    2 -> "bad"
                    3 -> ""
                    else -> UUID.randomUUID().toString()
                }
                val protocol = when (r.nextInt(5)) {
                    0 -> 1
                    1 -> 0
                    2 -> 2
                    3 -> -1
                    else -> r.nextInt()
                }
                val now = when (r.nextInt(8)) {
                    0 -> Long.MIN_VALUE
                    1 -> -1L
                    2 -> 0L
                    3 -> nowBase
                    4 -> Long.MAX_VALUE
                    else -> r.nextLong()
                }
                val ticket = OfflineTicket(op, left, right, expires, id, protocol)
                val valid = ticket.valid(now)
                if (valid) {
                    if (protocol != 1 || op !in setOf("diff", "outline") || id.length != 36) {
                        bad("iter=$i valid() accepted malformed metadata")
                    }
                    if (now < 0L || expires <= now || expires - now > OfflineTicket.WINDOW) {
                        bad("iter=$i valid() accepted bad window")
                    }
                    if (!OfflineTicket.plain(left, 4000)) bad("iter=$i valid() accepted bad left")
                    if (op == "diff" && !OfflineTicket.plain(right, 4000)) bad("iter=$i valid() accepted bad right")
                    if (op == "outline" && right.isNotEmpty()) bad("iter=$i valid() accepted outline with right")
                }
                val encoded = ticket.encode()
                if (encoded.isEmpty()) bad("iter=$i encode returned empty")
                val output = randomCandidate(r, 12_000)
                val raw = receipt(id, sha256Hex(encoded), output, "1")
                val review = ticket.inspect(raw, now)
                val preview = when (review) {
                    is ReceiptReview.Rejected -> null
                    is ReceiptReview.Preview -> review.output
                }
                if (ticket.verify(raw, now) != preview) bad("iter=$i verify != inspect preview")
                if (preview != null) {
                    if (!valid) bad("iter=$i preview returned for invalid ticket")
                    if (!OfflineTicket.plain(preview, 12_000)) bad("iter=$i preview not plain; rawLen=${raw.length}")
                    if (preview != output) bad("iter=$i preview output mismatch")
                }
                val expectedPreview = valid && raw.length <= OfflineTicket.MAX_RECEIPT &&
                    raw.toByteArray().size <= OfflineTicket.MAX_RECEIPT && OfflineTicket.plain(output, 12_000)
                if (expectedPreview && preview == null) {
                    val issue = (review as? ReceiptReview.Rejected)?.issue
                    bad("iter=$i expected preview but rejected issue=$issue rawLen=${raw.length}")
                }
                val mutated = mutateString(r, raw)
                try {
                    val mutatedReview = ticket.inspect(mutated, now)
                    if (mutatedReview is ReceiptReview.Preview) {
                        if (!valid || !OfflineTicket.plain(mutatedReview.output, 12_000)) {
                            bad("iter=$i mutated preview escaped validation")
                        }
                    }
                } catch (t: Throwable) {
                    bad("iter=$i inspect(mutated) threw ${t::class.java.name}: ${t.message}")
                }
                val garbage = weird(r, 8) + listOf("{", "}", "[", "]", ":", "\"", "\\", "null", "1e9999", "\u0000", "{}")[r.nextInt(11)]
                try {
                    val garbageReview = ticket.inspect(garbage, now)
                    if (garbageReview is ReceiptReview.Preview && !valid) {
                        bad("iter=$i garbage preview for invalid ticket")
                    }
                } catch (t: Throwable) {
                    bad("iter=$i inspect(garbage) threw ${t::class.java.name}: ${t.message}")
                }
            } catch (t: Throwable) {
                bad("iter=$i OfflineTicket threw ${t::class.java.name}: ${t.message}")
            }
        }
        failure?.let { fail(it) }
    }

    @Test
    fun pageMonitorAndArticleAddressFuzz() {
        val r = Random(0x16C0_1106)
        var failure: String? = null
        fun bad(msg: String) {
            if (failure == null) failure = msg
        }
        val validUrl = "https://news.site.org/articles/2026/story-1"
        val validAddress = ArticleAddress.parse(validUrl)
        if (validAddress == null) {
            fail("fixture URL was rejected by ArticleAddress.parse: $validUrl")
            return
        }
        val urlPieces = listOf(
            "https://", "http://", "news.site.org", "local", "localhost", "a.b.test", "EXAMPLE.COM",
            "ex-ample.com", "127.0.0.1", "[::1]", "user@", "pass:", ":443", ":8443", "/", "/a",
            "/../", "/%2e%2e/", "/auth", "/login", "/token", "/" + "a".repeat(40), "?x=1",
            "#frag", "%", " ", "\t", "\u0000", "😀", "עברית", "\u202E", ".", "..", "\\", "@",
            "x".repeat(650)
        )
        val keywords = listOf(
            "", "price", "¥", "中文", "😀", "\uD800", "\u0000", " ", "k".repeat(81), "k".repeat(80)
        )
        val sampleTexts = listOf(
            "", "hello", "line\nhello\nworld", "¥99 元", "😀".repeat(500), "\n".repeat(400),
            "\u0000", "\uD800", "a".repeat(5000), "price 12.34\nprice 99\n", "\n\nprice\n"
        )
        repeat(250) { i ->
            try {
                val url = when (i % 5) {
                    0 -> validUrl
                    1 -> buildString { repeat(r.nextInt(8)) { append(urlPieces[r.nextInt(urlPieces.size)]) } }
                    2 -> "https://" + urlPieces[r.nextInt(urlPieces.size)].replace("https://", "") + "." +
                        listOf("com", "org", "net", "local", "test")[r.nextInt(5)]
                    3 -> if (r.nextBoolean()) validUrl.removeSuffix("/story-1") else validUrl + "/"
                    else -> weird(r, 6)
                }
                val address = ArticleAddress.parse(url)
                if (address != null) {
                    val canonical = address.url.toString()
                    if (url.length !in 10..640) bad("iter=$i accepted URL length=${url.length}")
                    if (!url.startsWith("https://")) bad("iter=$i accepted non-https URL")
                    if (url.any {
                            it.isWhitespace() || it.isISOControl() || it.category == CharCategory.FORMAT ||
                                it in "\\@?#"
                        }
                    ) bad("iter=$i accepted URL with forbidden char")
                    if (canonical.length > 640 || !address.url.isHttps || address.url.port != 443) {
                        bad("iter=$i accepted noncanonical target url=$canonical")
                    }
                    if (address.url.query != null || address.url.fragment != null ||
                        address.url.username.isNotEmpty() || address.url.password.isNotEmpty()
                    ) bad("iter=$i accepted URL with query/fragment/userinfo")
                    val again = ArticleAddress.parse(canonical)
                    if (again?.url?.toString() != canonical) {
                        bad("iter=$i parse not idempotent canonical=$canonical again=${again?.url}")
                    }
                }
                val keyword = if (i < keywords.size) keywords[i] else weird(r, 4)
                val target = when (r.nextInt(4)) {
                    0 -> null
                    1 -> 1L
                    2 -> 9_999_999_999L
                    else -> if (r.nextBoolean()) r.nextLong() else 0L
                }
                val hours = when (r.nextInt(6)) {
                    0 -> 0
                    1 -> -1
                    2 -> 1
                    3 -> 24
                    4 -> 168
                    else -> r.nextInt(1, 169)
                }
                val expires = when (r.nextInt(4)) {
                    0 -> Long.MAX_VALUE
                    1 -> 0L
                    2 -> -1L
                    else -> r.nextLong()
                }
                val checked = when (r.nextInt(4)) {
                    0 -> 0L
                    1 -> r.nextLong()
                    2 -> 1_700_000_000_000L
                    else -> 1_700_000_000_000L - r.nextLong(0L, 100_000_000_000L)
                }
                val attempted = when (r.nextInt(4)) {
                    0 -> 0L
                    1 -> r.nextLong()
                    2 -> 1_700_000_000_000L
                    else -> checked
                }
                val cadence = MonitorCadence.values()[r.nextInt(MonitorCadence.values().size)]
                val monitor = PageMonitor(
                    url = url,
                    keyword = keyword,
                    baseline = "",
                    checked = checked,
                    hours = hours,
                    expires = expires,
                    attempted = attempted,
                    summary = MonitorSummary(cadence = cadence, target = target, retainPreview = r.nextBoolean())
                )
                val extremeNow = i % 23 == 0
                val now = when {
                    extremeNow -> if (i % 46 == 0) Long.MAX_VALUE else Long.MIN_VALUE
                    r.nextInt(4) == 0 -> 0L
                    r.nextInt(4) == 0 -> 1_700_000_000_000L
                    else -> r.nextLong(1L, 4_000_000_000_000L)
                }
                val authorized = monitor.authorized(now)
                if (authorized) {
                    if (target != null && target !in 1L..9_999_999_999L) bad("iter=$i authorized bad target")
                    if (monitor.hours !in 1..168) bad("iter=$i authorized bad hours=${monitor.hours}")
                    if (now >= monitor.expires) bad("iter=$i authorized expired monitor")
                    if (monitor.keyword.length > 80) bad("iter=$i authorized keyword too long")
                    if (ArticleAddress.parse(monitor.url)?.url?.toString() != monitor.url) {
                        bad("iter=$i authorized noncanonical URL")
                    }
                }
                if (!extremeNow) {
                    val due = monitor.due(now)
                    if (due) {
                        if (!authorized) bad("iter=$i due=true without authorized")
                        if (LetterPolicy.daytime(now) != now) bad("iter=$i due=true outside daytime")
                    }
                }
                if (address != null && address.url.toString() == url) {
                    val compareNow = 1_700_000_000_000L + r.nextLong(-1_000_000_000L, 1_000_000_000L)
                    val pageText = sampleTexts[r.nextInt(sampleTexts.size)] + weird(r, 4)
                    val preview = ArticlePreview(
                        address,
                        pageText,
                        clipped = r.nextBoolean(),
                        incomplete = r.nextInt(5) == 0
                    )
                    val compared = monitor.compare(preview, compareNow)
                    val shouldFail = preview.incomplete || (preview.clipped && monitor.summary.target != null)
                    if (compared.failed != shouldFail) {
                        bad("iter=$i compare failed=${compared.failed} expected=$shouldFail clipped=${preview.clipped} incomplete=${preview.incomplete}")
                    }
                    if (compared.checked != compareNow || compared.attempted != 0L) {
                        bad("iter=$i compare did not update checked/attempted")
                    }
                    if (compared.summary.sample.length > 380) bad("iter=$i compare sample too long")
                    if (compared.summary.sample.isNotEmpty() && compared.summary.sample.last().isHighSurrogate()) {
                        bad("iter=$i compare sample ends high surrogate")
                    }
                    if (!shouldFail && compared.baseline.length != 44) bad("iter=$i compare baseline not base64 sha256")
                    if (!shouldFail && compared.blocks.any { it.length != 44 }) bad("iter=$i compare block hash length")
                    val ack = compared.acknowledged()
                    if (ack.change.isNotEmpty() || ack.summary.before.isNotEmpty() ||
                        ack.summary.count != 0 || ack.summary.waiting != 0
                    ) bad("iter=$i acknowledged did not clear fields")
                    val nextCadence = MonitorCadence.values()[r.nextInt(MonitorCadence.values().size)]
                    val reCadence = compared.withCadence(nextCadence)
                    if (reCadence.summary.cadence != nextCadence || reCadence.summary.waiting != 0 ||
                        reCadence.summary.since != 0L
                    ) bad("iter=$i withCadence did not reset state")
                }
            } catch (t: Throwable) {
                bad("iter=$i PageMonitor threw ${t::class.java.name}: ${t.message}")
            }
        }
        try {
            val date = Instant.ofEpochMilli(1_700_000_000_000L).atZone(ZoneId.systemDefault()).toLocalDate()
            val noon = date.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            if (LetterPolicy.daytime(noon) != noon) bad("fixture noon was not daytime")
            val monitor = PageMonitor(
                url = validUrl,
                keyword = "",
                baseline = "",
                checked = Long.MIN_VALUE,
                attempted = Long.MIN_VALUE,
                hours = 1,
                expires = Long.MAX_VALUE
            )
            if (!monitor.authorized(noon)) bad("fixture extreme monitor not authorized")
            if (!monitor.due(noon)) {
                bad("PageMonitor.due overflow: checked/attempted=Long.MIN_VALUE now=$noon returned false")
            }
        } catch (t: Throwable) {
            bad("PageMonitor.due extreme threw ${t::class.java.name}: ${t.message}")
        }
        failure?.let { fail(it) }
    }

    @Test
    fun nimToolsGrantAndMonitorFuzz() = runTest {
        val r = Random(0x16C0_1107)
        var failure: String? = null
        fun bad(msg: String) {
            if (failure == null) failure = msg
        }
        val fixedNow = 1_700_000_000_000L
        val delivery = object : MailDelivery {
            override fun schedule(time: Long) {}
            override fun dismiss() {}
            override fun notifyUser() {}
        }
        val edgeDays = listOf(30, 365, 25, 1, 24)
        repeat(200) { i ->
            try {
                if (i < 120) {
                    val days = if (i < edgeDays.size) edgeDays[i] else r.nextInt(1, 366)
                    val tool = NimTool.values()[r.nextInt(NimTool.values().size)]
                    var state = Mailbox()
                    val paused = if (i % 31 == 30) {
                        state = state.copy(paused = true)
                        true
                    } else false
                    val tools = NimTools(
                        lock = kotlinx.coroutines.sync.Mutex(),
                        load = { state },
                        save = {
                            state = it
                            true
                        },
                        delivery = delivery,
                        notify = { false },
                        clock = { fixedNow }
                    )
                    if (paused) {
                        val ok = tools.grant(tool, true, days)
                        if (ok) bad("iter=$i grant succeeded while paused")
                        if (state.grants.contains(tool.name)) bad("iter=$i paused grant mutated state")
                    } else {
                        val ok = tools.grant(tool, true, days)
                        if (!ok) bad("iter=$i grant returned false for valid days=$days")
                        val expectedEnd = fixedNow + days.toLong() * 24L * PageMonitor.HOUR
                        val actualEnd = state.grantEnds[tool.name]
                        if (actualEnd != expectedEnd) {
                            bad("iter=$i grantEnds mismatch tool=$tool days=$days expected=$expectedEnd actual=$actualEnd")
                        }
                        if (!state.permits(tool, fixedNow + 1000L)) {
                            bad("iter=$i newly granted tool not permitted tool=$tool days=$days end=${state.grantEnds[tool.name]}")
                        }
                        val revoked = tools.grant(tool, false)
                        if (!revoked) bad("iter=$i revoke returned false")
                        if (state.grants.contains(tool.name) || state.grantEnds.containsKey(tool.name)) {
                            bad("iter=$i revoke did not clear grant")
                        }
                    }
                } else {
                    val address = ArticleAddress.parse("https://news.site.org/articles/2026/story-1")
                        ?: error("fixture URL rejected")
                    var state = Mailbox()
                    val tools = NimTools(
                        lock = kotlinx.coroutines.sync.Mutex(),
                        load = { state },
                        save = {
                            state = it
                            true
                        },
                        delivery = delivery,
                        notify = { false },
                        clock = { fixedNow }
                    )
                    val base = PageMonitor(
                        url = address.url.toString(),
                        keyword = "k",
                        baseline = "",
                        checked = 0L,
                        hours = 1,
                        expires = Long.MAX_VALUE
                    )
                    if (!tools.monitor(null, base) || state.monitors.size != 1) {
                        bad("iter=$i first monitor add failed")
                    }
                    if (tools.monitor(null, base)) bad("iter=$i duplicate monitor add accepted")
                    val second = base.copy(
                        generation = UUID.randomUUID().toString(),
                        url = "https://news.site.org/articles/2026/story-2"
                    )
                    if (!tools.monitor(null, second) || state.monitors.size != 2) {
                        bad("iter=$i second monitor add failed")
                    }
                    val tampered = base.acknowledged().copy(change = "x")
                    if (tools.monitor(state.monitors.first(), tampered)) {
                        bad("iter=$i arbitrary monitor rewrite accepted")
                    }
                    if (!tools.monitor(state.monitors.first(), base.acknowledged())) {
                        bad("iter=$i acknowledge update failed")
                    }
                    val cadence = MonitorCadence.values()[r.nextInt(MonitorCadence.values().size)]
                    val cadenceNext = state.monitors.first().withCadence(cadence)
                    if (!tools.monitor(state.monitors.first(), cadenceNext)) {
                        bad("iter=$i cadence update failed")
                    }
                    if (!tools.monitor(state.monitors.first(), null) ||
                        state.monitors.any { it.generation == base.generation }
                    ) bad("iter=$i monitor removal failed")
                    state = state.copy(paused = true)
                    val pausedAdd = base.copy(generation = UUID.randomUUID().toString())
                    if (tools.monitor(null, pausedAdd)) bad("iter=$i paused monitor add accepted")
                }
            } catch (t: Throwable) {
                bad("iter=$i NimTools threw ${t::class.java.name}: ${t.message}")
            }
        }
        failure?.let { fail(it) }
    }
}
