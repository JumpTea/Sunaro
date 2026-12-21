// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.letters.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.zip.ZipInputStream
import kotlin.random.Random

/**
 * T18_CoreLetters_5 fuzz suite: Reflection, ReportDifference, ReportExport/ReportFiles,
 * Research, ResearchAudit, ResearchOffer and ResearchRound.
 *
 * Pure JVM/Kotlin paths only. ReportFormat.PDF/CHART instantiate Android Paint/PdfDocument
 * and are audited statically instead of being invoked on the JVM unit-test classpath.
 */
class Fuzz_T18_CoreLetters_5_Test {

    private companion object {
        const val BASE_SEED = 0x7A18
        const val HOUR = 3_600_000L

        val NASTY = listOf(
            "", " ", "\t", "\n", "\r\n", "\u0000", "\u0001\u0007\u001b", "\u007f",
            "\u3000", "\u202E", "\u202A\u200F", "\uFEFF", "\uFFFD", "\uFFFE", "\uFFFF",
            "😀", "👨‍👩‍👧‍👦", "\uD83D", "\uDE00", "a\uD83D", "\uDE00b",
            "[S1]", "[S 1]", "[S+1]", "[S999]", "[S-1]", "。", "！", "？", "；",
            "../", "..\\", "/etc/passwd", "file:///tmp/x", "www.example.com", "https://evil.example/a",
            "password:", "api_key=abc", "token: x", "PEM-MARKER-BLOCK",
            "00000000-0000-0000-0000-000000000000", "1234567", "aaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            "我打算练琴", "明天去公园散步", "取消提醒", "好的", "SILENT",
            "RESEARCH_WIKI", "ASK_WIKI", "LOOKUP", "REVIEW", "ASK", "IDEA", "WAIT",
            "有效期至 2024年2月30日", "截止日期：2020-01-01", "2024-01-01", "5 hours", "30%"
        )

        val SAFE_WORDS = listOf(
            "alpha", "beta", "gamma", "delta", "note", "data", "summary", "line",
            "result", "plan", "value", "分析", "结论", "😀", "✅"
        )

        val PLAN_TEXTS = listOf("明天去公园散步", "我打算练琴", "继续准备计划")

        val PURE_FORMATS = listOf(
            ReportFormat.MARKDOWN,
            ReportFormat.JSON,
            ReportFormat.WORD,
            ReportFormat.EXCEL,
            ReportFormat.SLIDES
        )
    }

    // ---------------------------------------------------------------------
    // Generators
    // ---------------------------------------------------------------------

    private fun Random.weirdString(maxLen: Int): String {
        if (maxLen <= 0) return ""
        val target = nextInt(0, maxLen + 1)
        if (target == 0) return ""
        val sb = StringBuilder()
        while (sb.length < target) {
            when (nextInt(16)) {
                0 -> sb.append(nextInt(0, 0x20).toChar())
                1 -> sb.append('\u0000')
                2 -> sb.append(NASTY[nextInt(NASTY.size)])
                3 -> sb.append(if (nextBoolean()) '\uD83D' else '\uDE00')
                4 -> sb.append('\u202E')
                5 -> sb.append('\uFFFD')
                6 -> sb.append('\uFFFE')
                7 -> sb.append("\uFEFF")
                else -> {
                    val c = when (nextInt(5)) {
                        0 -> nextInt('a'.code, 'z'.code + 1).toChar()
                        1 -> nextInt('0'.code, '9'.code + 1).toChar()
                        2 -> nextInt(0x4E00, 0x9FA5).toChar()
                        3 -> "。！？；，、|[]".getOrNull(nextInt(10)) ?: 'x'
                        else -> ' '
                    }
                    sb.append(c)
                }
            }
            if (sb.length > maxLen) return sb.substring(0, maxLen)
        }
        return sb.toString()
    }

    private fun jsonString(value: String): String = buildString {
        append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                else -> when {
                    ch < ' ' -> append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                    ch in '\uD800'..'\uDFFF' -> append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                    else -> append(ch)
                }
            }
        }
        append('"')
    }

    private fun stripLoneSurrogates(value: String): String = buildString {
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c.isHighSurrogate() && i + 1 < value.length && value[i + 1].isLowSurrogate()) {
                append(c)
                append(value[i + 1])
                i += 2
            } else if (c.isSurrogate()) {
                append('x')
                i++
            } else {
                append(c)
                i++
            }
        }
    }

    private fun zipEntryText(bytes: ByteArray, target: String): String? {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name == target) return zip.readBytes().toString(Charsets.UTF_8)
            }
        }
        return null
    }

    private fun articleEvidence(index: Int): Evidence =
        Evidence("Source $index", "Excerpt $index", "https://example.com/page$index", 0L, article = true)

    private fun baseTask(
        output: String = "report",
        evidence: List<Evidence> = emptyList(),
        lookup: Lookup? = null,
        secondLookup: Lookup? = null,
        cloud: Boolean = true,
        steps: Int = 0,
        maxSteps: Int = 3,
        declined: Boolean = false,
        phase: TaskPhase = TaskPhase.DONE,
        reviewed: Boolean = true,
        id: String = "task-1",
        checks: List<SourceCheck> = emptyList(),
        lookupRecord: Lookup? = null,
        reservedSteps: Int = steps,
        destination: String = "",
        versions: List<String> = listOf(output),
        versionSourceCounts: List<Int> = listOf(evidence.size),
        offline: Boolean = false
    ) = AgentTaskState(
        goal = "goal",
        kind = if (cloud) TaskKind.DRAFT else TaskKind.REMINDER,
        scheduled = 1L,
        id = id,
        phase = phase,
        output = output,
        steps = steps,
        reservedSteps = reservedSteps,
        maxSteps = maxSteps,
        destination = destination,
        offline = offline,
        evidence = evidence,
        versions = versions,
        versionSourceCounts = versionSourceCounts,
        reviewed = reviewed,
        lookup = lookup,
        secondLookup = secondLookup,
        declined = declined,
        checks = checks,
        lookupRecord = lookupRecord
    )

    // ---------------------------------------------------------------------
    // 1. Reflection state machine / similarity / protocol decoding
    // ---------------------------------------------------------------------

    @Test
    fun fuzzReflection_stateMachineAndDecode_invariants() {
        val rand = Random(BASE_SEED + 1)
        val actions = listOf(Feedback.CONTINUE, Feedback.SOLVED, Feedback.LESS, Feedback.RESET, Feedback.FORGET)
        val stages = listOf(
            ThoughtStage.OPEN, ThoughtStage.CONSIDERING, ThoughtStage.SHARED, ThoughtStage.WAITING,
            ThoughtStage.QUIET, ThoughtStage.RESOLVED, ThoughtStage.INTERRUPTED, ThoughtStage.DEFERRED,
            ThoughtStage.INCLUDED
        )
        val unsafeRegex = Regex("[@:/\\\\<>]")

        repeat(350) { iter ->
            val left = rand.weirdString(90)
            val right = rand.weirdString(90)
            val s1 = Reflection.similarity(left, right)
            val s2 = Reflection.similarity(right, left)
            assertFalse("similarity must not be NaN", s1.isNaN())
            assertTrue("similarity in [0,1], got $s1", s1.isFinite() && s1 in 0.0..1.0)
            assertEquals("similarity must be symmetric", s1, s2, 0.0)
            if (left == right && s1 > 0.0) assertEquals(1.0, s1, 0.0)
            assertEquals(0.0, Reflection.similarity("", left), 0.0)

            val base = rand.nextLong(100_000L, 1_000_000_000L)
            val thoughtCount = rand.nextInt(0, 7)
            val thoughts = List(thoughtCount) { idx ->
                val created = base + rand.nextLong(-90 * HOUR, 90 * HOUR)
                Thought(
                    source = listOf("", "home", "chat")[rand.nextInt(3)],
                    text = rand.weirdString(80),
                    created = created,
                    due = if (rand.nextBoolean()) created + rand.nextLong(0L, 20 * HOUR) else 0L,
                    id = "t-$iter-$idx",
                    stage = stages[rand.nextInt(stages.size)],
                    updated = created + rand.nextLong(0L, HOUR),
                    attempts = rand.nextInt(0, 4),
                    answer = rand.weirdString(20),
                    linked = if (thoughtCount > 0) listOf("t-$iter-${(idx + 1) % thoughtCount}") else emptyList(),
                    userAsked = rand.nextBoolean()
                )
            }
            val reduced = List(rand.nextInt(0, 4)) { rand.nextInt(-1, 4) }.toSet()
            val box = Mailbox(thoughts = thoughts, reduced = reduced, paused = rand.nextInt(5) == 0)
            val focus = if (thoughts.isNotEmpty() && rand.nextBoolean()) thoughts[rand.nextInt(thoughts.size)]
            else Thought("", rand.weirdString(60), base, 0L, id = "focus-$iter", stage = stages[rand.nextInt(stages.size)])

            val related = Reflection.related(box, focus)
            assertTrue("related must take at most 2", related.size <= 2)
            for (item in related) {
                assertTrue(item.id != focus.id)
                assertTrue(item.stage != ThoughtStage.RESOLVED && item.stage != ThoughtStage.QUIET)
                assertFalse(item.topic in box.reduced)
                assertTrue(thoughts.any { it.id == item.id })
            }
            assertEquals(related, Reflection.related(box, focus))

            val access = LetterAccess(
                shape = rand.nextInt(1, 4),
                since = base - 20_000L,
                destination = if (rand.nextInt(4) == 0) "" else "dest-${rand.nextInt(4)}",
                cloudSince = base - 10_000L,
                notify = rand.nextBoolean(),
                limit = rand.nextInt(-3, 25),
                uncapped = rand.nextBoolean(),
                reflectSince = base,
                independentChat = rand.nextBoolean(),
                initiativeLevel = listOf(null, 0, 1, 2)[rand.nextInt(4)],
                useConnectedModel = rand.nextBoolean()
            )
            val at = base + rand.nextLong(-40_000L, 40_000L)
            val source = listOf("", "home", "chat")[rand.nextInt(3)]
            val input = rand.weirdString(rand.nextInt(0, 280))
            val addedBox = Reflection.add(box, input, source, at, access)
            assertTrue("thought list capped at 12", addedBox.thoughts.size <= 12)
            val oldIds = box.thoughts.map { it.id }.toSet()
            for (fresh in addedBox.thoughts.filter { it.id !in oldIds }) {
                assertTrue("new snippet length <= 220", fresh.text.length <= 220)
                assertFalse(
                    "new snippet must not end with high surrogate",
                    fresh.text.isNotEmpty() && fresh.text.last().isHighSurrogate()
                )
                assertEquals(at, fresh.created)
            }

            val action = actions[rand.nextInt(actions.size)]
            val targetId = if (thoughts.isNotEmpty() && rand.nextBoolean()) thoughts[rand.nextInt(thoughts.size)].id
            else "missing-$iter"
            val feedback = Reflection.feedback(addedBox, targetId, action, at)
            if (action == Feedback.RESET) assertTrue(feedback.reduced.isEmpty())
            if (action == Feedback.FORGET) assertTrue(feedback.thoughts.none { it.id == targetId })
            if (action != Feedback.RESET && action != Feedback.FORGET) {
                assertEquals(addedBox.thoughts.size, feedback.thoughts.size)
            }

            val now = base + rand.nextLong(-200 * HOUR, 200 * HOUR)
            val next = Reflection.next(addedBox, now)
            if (next != null) {
                assertTrue(next.pending)
                assertTrue(next.stage == ThoughtStage.OPEN || next.stage == ThoughtStage.DEFERRED)
            }
            val wake = Reflection.wake(addedBox, now)
            if (addedBox.paused || next == null) {
                assertEquals(0L, wake)
            } else {
                assertEquals("wake must be deterministic", wake, Reflection.wake(addedBox, now))
            }

            val raw: String? = when (rand.nextInt(8)) {
                0 -> null
                1 -> ""
                2 -> "SILENT\n" + rand.weirdString(40)
                3 -> "IDEA\n" + rand.weirdString(50) + "\n" + rand.weirdString(50)
                4 -> "RESEARCH_WIKI\nquery ${rand.nextInt(100)}\ngoal text here\nreason line"
                5 -> "RESEARCH_ARXIV\nq\n" + rand.weirdString(20) + "\n" + rand.weirdString(30)
                6 -> listOf("RESOLVED", "WAIT", "ASK", "UNKNOWN", "RESEARCH_BAD")[rand.nextInt(5)] +
                    "\n" + rand.weirdString(40)
                else -> rand.weirdString(100)
            }
            val decoded = Reflection.decode(raw, addedBox)
            if (raw.isNullOrBlank()) assertEquals(ThoughtStage.INTERRUPTED, decoded.stage)
            assertTrue("decoded lines <= 3", decoded.lines.size <= 3)
            if (decoded.offer != null) {
                assertTrue(decoded.offer!!.valid)
                assertEquals(ThoughtStage.SHARED, decoded.stage)
                assertTrue(decoded.lines.isNotEmpty())
            }

            val reply = PartnerReply.parse(raw ?: "")
            assertTrue("partner reply lines <= 3", reply.lines.size <= 3)
            if (reply.offer != null) {
                assertTrue(reply.offer!!.valid)
                assertTrue(reply.lines.isNotEmpty())
                assertTrue(reply.lines.none { LetterPolicy.sensitive(it) })
            }

            val goal = rand.weirdString(rand.nextInt(0, 120))
            val words = rand.weirdString(rand.nextInt(0, 60))
            val draft = ResearchOffer(goal, Lookup(words, rand.nextBoolean()))
            if (draft.valid) {
                assertTrue(goal.length in 5..240)
                assertTrue(draft.query.allowed())
                assertFalse(unsafeRegex.containsMatchIn(goal))
                assertFalse(unsafeRegex.containsMatchIn(words))
            }
        }
    }

    // ---------------------------------------------------------------------
    // 2. ReportDifference / NoteDifference / ReportBars
    // ---------------------------------------------------------------------

    @Test
    fun fuzzReportDifferenceAndBars_invariants() {
        val rand = Random(BASE_SEED + 2)
        val decimalRegex = Regex("""\d{1,12}(?:\.\d{1,6})?""")

        repeat(400) { iter ->
            val a = rand.weirdString(140)
            val b = if (rand.nextInt(5) == 0) a else rand.weirdString(140)
            val diff = ReportDifference.compare(a, b)
            if (a == b) {
                assertTrue(diff.removed.isEmpty())
                assertTrue(diff.added.isEmpty())
                assertFalse(diff.grouped)
            }
            assertEquals(diff, ReportDifference.compare(a, b))

            // Label-number rewrite should keep the whole [S1] token together rather than crash.
            val labeledA = "结论 [S1] 重要。补充 [S2] 内容。"
            val labeledB = "结论 [S3] 重要。补充 [S9] 内容。"
            val labeled = ReportDifference.compare(labeledA, labeledB)
            assertTrue(labeled.grouped || labeled.removed.isNotEmpty() || labeled.added.isNotEmpty())

            val note = NoteDifference.compare(a, b)
            assertTrue(note.removed.length <= a.length)
            assertTrue(note.added.length <= b.length)

            val rowCount = rand.nextInt(0, 18)
            val lines = List(rowCount) { idx ->
                when (rand.nextInt(10)) {
                    0 -> ""
                    1 -> "|Label$idx|${rand.nextInt(0, 1000000)}"
                    2 -> "Label$idx | ${rand.nextInt(0, 1000)}.${rand.nextInt(0, 1000000)}"
                    3 -> "Label$idx\t${rand.nextInt(0, 999999).toString().padStart(6, '0')}${"." + rand.nextInt(0, 999999).toString().padStart(6, '0')}"
                    4 -> "Label${rand.nextInt(0, 4)}|${rand.nextInt(0, 100)}"
                    5 -> rand.weirdString(30)
                    else -> "Bar $idx\t${rand.nextLong(0L, 999_999_999_999L)}"
                }
            }
            val text = lines.joinToString(if (rand.nextBoolean()) "\n" else "\r\n")
            val bars = ReportBars.parse(text)
            assertTrue("bars must be empty or 2..14, iter=$iter got=${bars.size}", bars.isEmpty() || bars.size in 2..14)
            if (bars.isNotEmpty()) {
                assertEquals(bars.size, bars.map { it.label }.distinct().size)
                for (bar in bars) {
                    assertTrue(bar.label.isNotBlank())
                    assertTrue("value '${bar.value}' matches decimal row", decimalRegex.matches(bar.value))
                    assertTrue("fraction finite in [0,1]: ${bar.fraction}", bar.fraction.isFinite() && bar.fraction in 0f..1f)
                }
            }
            assertEquals(bars, ReportBars.parse(text))
        }

        assertTrue(ReportBars.parse("a|1").isEmpty())
        assertTrue(ReportBars.parse("a|1\na|2").isEmpty())
        assertTrue(ReportBars.parse("a|0\nb|0").all { it.fraction == 0f })
        assertTrue(ReportBars.parse("a|1\n\nb|2").isEmpty())
        assertTrue(ReportBars.parse("a|-1\nb|2").isEmpty())
        assertEquals(2, ReportBars.parse("a|1\nb|2").size)
        val scaled = ReportBars.parse("a|2\nb|4")
        assertEquals(0.5, scaled.first().fraction.toDouble(), 0.0001)
        assertEquals(1.0, scaled.last().fraction.toDouble(), 0.0001)
    }

    // ---------------------------------------------------------------------
    // 3. Research / ResearchRound protocol and merge invariants
    // ---------------------------------------------------------------------

    @Test
    fun fuzzResearchRoundAndProtocol_invariants() {
        val rand = Random(BASE_SEED + 3)

        repeat(350) { iter ->
            val limit = listOf(MaterialLimit.FULL, MaterialLimit.SINGLE, MaterialLimit.PAIRED)[rand.nextInt(3)]
            val limitItems = List(rand.nextInt(0, 8)) {
                val excerptLen = rand.nextInt(0, 500)
                val revision = if (rand.nextBoolean()) 0L else rand.nextLong(-2L, 100L)
                val url = if (rand.nextBoolean()) "https://en.wikipedia.org/?curid=${rand.nextInt(1, 100000)}" else rand.weirdString(30)
                Evidence(
                    title = if (rand.nextInt(6) == 0) "" else "T$it",
                    excerpt = if (excerptLen == 0) "" else "e".repeat(excerptLen),
                    url = url,
                    revision = revision,
                    article = false
                )
            }
            val sumChars = limitItems.sumOf { it.excerpt.length }
            assertEquals(limitItems.size <= limit.count && sumChars <= limit.characters, limit.fits(limitItems))
            assertTrue(limit.remainingCount(limitItems) >= 0)
            assertTrue(limit.remainingChars(limitItems) >= 0)
            assertEquals(MaterialLimit.FULL, MaterialLimit.forSites(0))
            assertEquals(MaterialLimit.SINGLE, MaterialLimit.forSites(1))
            assertEquals(MaterialLimit.PAIRED, MaterialLimit.forSites(2))
            var badSitesRejected = false
            try {
                MaterialLimit.forSites(3)
            } catch (_: IllegalArgumentException) {
                badSitesRejected = true
            }
            assertTrue(badSitesRejected)

            val words = rand.weirdString(rand.nextInt(0, 120))
            val lookup = Lookup(words, rand.nextBoolean())
            val valid = lookup.valid
            val allowed = lookup.allowed()
            if (allowed) {
                assertTrue(valid)
                assertTrue(words.length <= 100 && words.isNotBlank())
                assertTrue(words.none { it.isISOControl() })
                val endpoint = Research.endpoint(words, lookup.papers)
                assertTrue(endpoint.startsWith(if (lookup.papers) "https://export.arxiv.org/api/query" else "https://"))
                assertTrue(endpoint.contains("max_results=3") || endpoint.contains("gsrlimit=3"))
            }
            if (valid) {
                assertTrue(words.isNotBlank() && words.length <= 100 && words.none { it.isISOControl() })
            }

            val raw = when (rand.nextInt(8)) {
                0 -> "ASK_WIKI\n$words\nreason ${rand.nextInt(100)}"
                1 -> "ASK_ARXIV\r\n$words\r\nreason ${rand.nextInt(100)}"
                2 -> "LOOKUP\nreason ${rand.nextInt(100)}"
                3 -> "LOOKUP\n   "
                4 -> "REVIEW\nbody ${rand.weirdString(50)}"
                5 -> "ASK\nquestion ${rand.weirdString(40)}"
                6 -> "CONTINUE\n" + rand.weirdString(50)
                else -> rand.weirdString(80)
            }
            val taskForDecode = baseTask(
                output = "previous report",
                lookup = if (rand.nextInt(3) == 0) null else Lookup(if (rand.nextInt(5) == 0) "" else "query ${rand.nextInt(20)}", rand.nextBoolean()),
                cloud = rand.nextBoolean(),
                steps = rand.nextInt(0, 6),
                maxSteps = rand.nextInt(0, 7),
                declined = rand.nextInt(6) == 0,
                phase = TaskPhase.QUEUED,
                reviewed = false
            )
            val step = Research.decode(raw, taskForDecode)
            assertTrue(step.state in TaskPhase.entries)
            if (step.proposed != null) {
                assertTrue(taskForDecode.lookup == null)
                assertFalse(taskForDecode.declined)
                assertTrue(step.proposed!!.allowed())
            }
            if (step.state == TaskPhase.QUEUED && raw.trim().substringBefore('\n').trim() == "LOOKUP") {
                assertNotNull(taskForDecode.lookup)
                val reason = raw.trim().substringAfter('\n', "").trim()
                assertTrue(reason.isNotBlank())
                assertTrue(taskForDecode.steps + 1 < taskForDecode.maxSteps)
            }

            val items = List(rand.nextInt(0, 6)) {
                Evidence(
                    title = rand.weirdString(rand.nextInt(0, 40)),
                    excerpt = rand.weirdString(rand.nextInt(0, 80)),
                    url = if (rand.nextBoolean()) "https://en.wikipedia.org/?curid=${rand.nextInt(1, 10000)}" else rand.weirdString(20),
                    revision = rand.nextLong(-5L, 20L),
                    article = false
                )
            }
            for (item in items) {
                val ok = item.valid
                val permalink = item.permalink
                if (ok) assertTrue(permalink.isNotEmpty() || item.url.isEmpty())
            }
            val prompt = Research.prompt(items)
            if (items.isEmpty()) assertEquals("", prompt) else assertTrue(prompt.contains("S1 "))
            val reportText = buildString {
                append("body ")
                repeat(rand.nextInt(0, 5)) {
                    append("[S").append(rand.nextInt(-2, 9)).append("] ")
                    append(rand.weirdString(20))
                }
            }
            val refs = Research.references(reportText, items)
            assertTrue(refs.all { it in 1..items.size })
            assertEquals(refs, refs.distinct())
            val checks = List(rand.nextInt(0, 3)) {
                SourceCheck(Lookup("q$it", it == 1), List(rand.nextInt(0, 5)) { idx -> rand.nextInt(-1, 8) }, rand.nextInt(5) == 0)
            }
            val cited = Research.cited(reportText, items, checks)
            assertFalse(cited && refs.isEmpty() && items.isNotEmpty() && minOf(2, items.size) > 0)
            assertEquals(cited, Research.cited(reportText, items, checks))
            val note = Research.note(reportText, items)
            if (items.isEmpty()) assertEquals(reportText, note) else assertTrue(note.startsWith(reportText))

            val paperId = when (rand.nextInt(6)) {
                0 -> "https://arxiv.org/abs/${rand.nextInt(1000, 10000)}.${rand.nextInt(10000, 100000)}v${rand.nextInt(1, 9)}"
                1 -> "http://arxiv.org/abs/cs.AI/${rand.nextInt(1000000, 10000000)}"
                2 -> "https://arxiv.org/abs/" + rand.weirdString(40)
                3 -> rand.weirdString(50)
                else -> " https://arxiv.org/abs/2401.12345 "
            }
            val paper = Research.paper(paperId, rand.weirdString(rand.nextInt(0, 260)), rand.weirdString(rand.nextInt(0, 100)))
            if (paper != null) {
                assertTrue(paper.valid)
                assertTrue(paper.url.startsWith("https://arxiv.org/abs/"))
                assertTrue(paper.title.length <= 200)
                assertTrue(paper.excerpt.length <= 2400)
                assertFalse(paper.title.lastOrNull()?.isHighSurrogate() == true)
                assertFalse(paper.excerpt.lastOrNull()?.isHighSurrogate() == true)
            }

            // mergeChecks: append-only evidence, bounded material, stable citation numbering.
            val old = List(rand.nextInt(0, 3)) { i ->
                Evidence(
                    "Old $iter $i",
                    "old excerpt $iter $i",
                    if (i == 0 && rand.nextBoolean()) "https://en.wikipedia.org/?curid=${1_000_000 + iter}" else "",
                    0L,
                    false
                )
            }
            val pool = List(6) { idx ->
                when (rand.nextInt(5)) {
                    0 -> Evidence("", "excerpt $idx", "", 0L, false)
                    1 -> Evidence("Title $idx", "excerpt $iter $idx", "", 0L, false)
                    2 -> Evidence("Title $idx", "excerpt $iter $idx", "https://en.wikipedia.org/?curid=${iter * 10 + idx + 1}", 0L, false)
                    3 -> Evidence("Title $idx", "excerpt $iter ${idx % 2}", "", 0L, false)
                    else -> Evidence("Title $idx", "x".repeat(4001), "", 0L, false)
                }
            }
            val results = List(rand.nextInt(0, 3)) { i ->
                val query = Lookup("query $iter $i", i == 1)
                val rows: List<Evidence>? = if (rand.nextInt(4) == 0) null
                else List(rand.nextInt(0, 5)) { pool[rand.nextInt(pool.size)] }
                query to rows
            }
            val mergeTask = baseTask(evidence = old, phase = TaskPhase.QUEUED, reviewed = false)
            val merged = mergeTask.mergeChecks(results)
            assertEquals(old, merged.evidence.take(old.size))
            assertTrue("merged evidence must stay within MaterialLimit.FULL", Research.valid(merged.evidence))
            assertTrue(merged.evidence.size <= MaterialLimit.FULL.count)
            assertEquals(results.size, merged.checks.size)
            for ((index, check) in merged.checks.withIndex()) {
                assertEquals(results[index].first, check.query)
                assertEquals(results[index].second == null, check.failed)
                assertTrue(check.ids.all { it in 1..merged.evidence.size })
                assertTrue(check.ids.zipWithNext().all { (a, b) -> a < b })
                assertTrue(check.ids.size <= 3)
            }
            val context = merged.checkContext()
            if (merged.checks.isEmpty()) assertEquals("", context) else assertTrue(context.isNotBlank())
            assertEquals(
                merged.citationsComplete("report [S1] [S2]"),
                merged.citationsComplete("report [S1] [S2]")
            )

            val permitTask = baseTask(
                evidence = old,
                cloud = rand.nextBoolean(),
                lookup = if (rand.nextInt(3) == 0) null else Lookup(if (rand.nextInt(4) == 0) "" else "q $iter", rand.nextBoolean()),
                secondLookup = if (rand.nextInt(4) == 0) Lookup("q2", rand.nextBoolean()) else null,
                maxSteps = rand.nextInt(-1, 5),
                phase = TaskPhase.QUEUED,
                reviewed = false
            )
            val permits = permitTask.permitsValid()
            if (permitTask.lookup == null) {
                assertEquals(permitTask.secondLookup == null, permits)
            } else if (permits) {
                assertTrue(permitTask.cloud)
                assertTrue(permitTask.lookup!!.allowed())
                assertTrue(permitTask.maxSteps >= 2)
                assertTrue(Research.room(permitTask.evidence, permitTask.secondLookup != null))
            }
        }
    }

    // ---------------------------------------------------------------------
    // 4. ResearchAudit parsing, comparison and lookup gating
    // ---------------------------------------------------------------------

    @Test
    fun fuzzResearchAudit_compareAndNeedsLookup_invariants() {
        val rand = Random(BASE_SEED + 4)
        val excerptPool = listOf(
            "Effective until 2099-01-01 the policy allows 5 hours.",
            "有效期至 2024年2月30日，包含 10 分钟。",
            "截止日期：2020-01-01，最多 3 次。",
            "The study shows 12.5% of users may need 2 hours.",
            "研究显示 30% 的用户允许使用，部分情况下最多 5 分钟。",
            "Policy allows only 3 hours; some users may need 30 minutes.",
            "截止到 2019/12/31，预计 10 美元。",
            "valid through 2025.06.01 no more than 2 days"
        )
        val claimPool = listOf(
            "The policy allows 5 hours",
            "研究显示30%的用户允许使用",
            "有效期至 2024年2月30日，包含 10 分钟。",
            "截止日期：2020-01-01，最多 3 次。",
            "Short",
            "",
            "Policy allows only 3 hours"
        )
        val todayPool = listOf(
            LocalDate.of(2026, 12, 20),
            LocalDate.of(1, 1, 1),
            LocalDate.of(9999, 12, 31),
            LocalDate.ofEpochDay(rand.nextLong(-700_000L, 700_000L))
        )

        repeat(350) { iter ->
            val sources = List(rand.nextInt(0, 7)) { i ->
                when (rand.nextInt(5)) {
                    0 -> Evidence("", "excerpt $i", "", 0L, false)
                    1 -> Evidence(
                        "T$i", excerptPool[rand.nextInt(excerptPool.size)],
                        "https://en.wikipedia.org/?curid=${10 + i}", 0L, false
                    )
                    2 -> Evidence(
                        "T$i", excerptPool[rand.nextInt(excerptPool.size)],
                        "https://example.com/page$i", 0L, true
                    )
                    3 -> Evidence(
                        "T$i", rand.weirdString(if (rand.nextInt(5) == 0) 4200 else 160),
                        if (rand.nextBoolean()) "https://arxiv.org/abs/2401.1234$i" else "", 0L, false
                    )
                    else -> Evidence(
                        "T$i", excerptPool[rand.nextInt(excerptPool.size)],
                        "https://[" + rand.weirdString(10), 0L, false
                    )
                }
            }
            val report = buildString {
                repeat(rand.nextInt(0, 6)) {
                    append(claimPool[rand.nextInt(claimPool.size)])
                    val id = when (rand.nextInt(7)) {
                        0 -> "0"
                        1 -> "-1"
                        2 -> "99"
                        3 -> "+1"
                        4 -> " 1"
                        5 -> rand.nextInt(100000, 999999).toString()
                        else -> rand.nextInt(1, 9).toString()
                    }
                    append(" [S").append(id).append("]")
                    append(listOf(" ", "\n", "。", "; ", "，")[rand.nextInt(5)])
                    if (rand.nextInt(4) == 0) append(rand.weirdString(30))
                }
            }
            val today = todayPool[rand.nextInt(todayPool.size)]
            val rows = ResearchAudit.compare(report, sources, today)
            for (row in rows) {
                assertTrue("claim length ${row.claim.length}", row.claim.length in 4..256)
                assertTrue(row.sites in 0..sources.size)
                assertTrue(row.webCitations in 0..sources.size)
                assertTrue(row.sites <= row.webCitations)
                if (row.duplicateText) assertTrue(row.claim.isNotEmpty())
                for (match in row.matches) {
                    assertTrue("match id ${match.id}", match.id in 1..sources.size)
                    if (match.pastDeadline != null) {
                        assertTrue(match.cited)
                        assertTrue(match.pastDeadline!!.isBefore(today))
                    }
                }
                for ((a, b) in row.overlappingSources) {
                    assertTrue(a in 1..sources.size && b in 1..sources.size)
                    assertTrue(a < b)
                }
            }
            assertEquals(rows, ResearchAudit.compare(report, sources, today))

            val validLookup = Lookup("solar power", false)
            val evidence = sources.filter { it.valid }.take(6)
            val task = baseTask(
                evidence = evidence,
                cloud = rand.nextBoolean(),
                lookup = when (rand.nextInt(4)) {
                    0 -> null
                    1 -> Lookup("", false)
                    2 -> Lookup("contains控制\u0001", false)
                    else -> validLookup
                },
                declined = rand.nextInt(5) == 0,
                lookupRecord = if (rand.nextInt(5) == 0) validLookup else null,
                checks = if (rand.nextInt(5) == 0) listOf(SourceCheck(validLookup, listOf(1))) else emptyList(),
                steps = rand.nextInt(0, 4),
                maxSteps = rand.nextInt(0, 5),
                reservedSteps = rand.nextInt(0, 5),
                phase = TaskPhase.QUEUED,
                reviewed = false
            )
            val result = StepResult(
                state = TaskPhase.entries[rand.nextInt(TaskPhase.entries.size)],
                text = if (rand.nextBoolean()) report else rand.weirdString(40),
                lookupReason = if (rand.nextInt(4) == 0) "more evidence" else "",
                proposed = if (rand.nextInt(5) == 0) Lookup("proposal ${rand.nextInt(10)}", rand.nextBoolean()) else null
            )
            val needs = ResearchAudit.needsLookup(task, result)
            if (needs) {
                assertTrue(task.cloud)
                assertNotNull(task.lookup)
                assertFalse(task.declined)
                assertTrue(task.permitsValid())
                assertNull(task.lookupRecord)
                assertTrue(task.checks.isEmpty())
                assertTrue(task.reservedSteps < task.maxSteps)
                assertTrue(task.evidence.isNotEmpty())
                assertTrue(result.lookupReason.isBlank())
                assertNull(result.proposed)
                assertTrue(result.state == TaskPhase.REVIEW || result.state == TaskPhase.QUEUED)
                assertTrue(result.text.isNotBlank())
            }
            assertEquals(needs, ResearchAudit.needsLookup(task, result))

            val terms = List(rand.nextInt(0, 4)) {
                listOf("5", "hours", "policy", "允许", rand.weirdString(10))[rand.nextInt(5)]
            }
            val two = ResearchAudit.twoMatchingSites(sources, terms)
            if (terms.isEmpty()) assertFalse(two)
            assertEquals(two, ResearchAudit.twoMatchingSites(sources, terms))
        }

        // Deadline edge cases: invalid calendar dates must be swallowed, not thrown.
        val deadlineSources = listOf(
            Evidence("A", "有效期至 2024年2月30日。", "https://en.wikipedia.org/?curid=1", 0L, false),
            Evidence("B", "截止日期：2020-01-01 完成。", "https://en.wikipedia.org/?curid=2", 0L, false),
            Evidence("C", "valid until 9999-12-31", "https://en.wikipedia.org/?curid=3", 0L, false)
        )
        val row = ResearchAudit.compare("任务截止日期：2020-01-01 [S2]", deadlineSources, LocalDate.of(2026, 12, 20)).single()
        assertTrue(row.matches.first { it.id == 2 }.pastDeadline == LocalDate.of(2020, 1, 1))
        assertTrue(ResearchAudit.compare("任务截止日期：2020-01-01 [S2]", deadlineSources, LocalDate.of(1, 1, 1)).single()
            .matches.first { it.id == 2 }.pastDeadline == null)
    }

    // ---------------------------------------------------------------------
    // 5. ReportExport / pure ReportFormat encoders
    // ---------------------------------------------------------------------

    @Test
    fun fuzzReportExportAndFormats_previewEditSaveRoundtrip() {
        val rand = Random(BASE_SEED + 5)
        val includePool = listOf(ReportFormat.MARKDOWN, ReportFormat.JSON, ReportFormat.WORD, ReportFormat.EXCEL, ReportFormat.SLIDES)

        repeat(300) { iter ->
            val itemCount = rand.nextInt(0, 4)
            val items = List(itemCount) { articleEvidence(it) }
            val lineCount = rand.nextInt(1, 6)
            val output = List(lineCount) { idx ->
                val words = List(rand.nextInt(1, 5)) { SAFE_WORDS[rand.nextInt(SAFE_WORDS.size)] }
                words.joinToString(" ") +
                    if (idx == 0 && itemCount > 0 && rand.nextInt(3) != 0) " [S1]" else ""
            }.joinToString("\n")
            val task = baseTask(
                output = output,
                evidence = items,
                id = "task-1",
                cloud = true,
                phase = TaskPhase.DONE,
                reviewed = true,
                versions = listOf(output),
                versionSourceCounts = listOf(items.size)
            )
            val preview = ReportExport.preview(task)
            assertNotNull("safe reviewed report must preview at iter=$iter", preview)
            val shownPreview = preview!!
            assertTrue(shownPreview.current(listOf(task)))
            assertFalse(shownPreview.current(listOf(task.copy(version = 2L))))
            assertFalse(shownPreview.current(emptyList()))
            assertEquals(output, shownPreview.body)

            val format = includePool[rand.nextInt(includePool.size)]
            val include = if (shownPreview.webSources.isNotEmpty() && rand.nextBoolean()) {
                setOf(shownPreview.webSources.keys.first())
            } else {
                emptySet()
            }
            val edited = shownPreview.edited(task, output, format, include)
            assertNotNull("unchanged safe body must edit at iter=$iter", edited)
            val shownEdited = edited!!
            assertEquals(output, shownEdited.body)
            assertEquals(format, shownEdited.format)
            assertTrue(shownEdited.current(listOf(task)))

            val out = ByteArrayOutputStream()
            val status = shownEdited.saveAndVerify(
                { listOf(task) },
                { out },
                { ByteArrayInputStream(out.toByteArray()) }
            )
            assertEquals("save must verify bytes at iter=$iter format=$format", ReportExport.SaveResult.VERIFIED, status)
            assertTrue(out.size() > 0)
            if (format == ReportFormat.MARKDOWN) {
                assertEquals(shownEdited.markdown, out.toString(Charsets.UTF_8.name()))
            }
            assertFalse(
                "ReportExport is one-shot",
                shownEdited.write({ listOf(task) }, { ByteArrayOutputStream() })
            )

            // Version drift between save steps must be STALE, never VERIFIED.
            val migrated = ReportExport.preview(task)
            assertNotNull(migrated)
            val staleOut = ByteArrayOutputStream()
            val stale = migrated!!.saveAndVerify(
                { listOf(task.copy(version = 99L)) },
                { staleOut },
                { ByteArrayInputStream(staleOut.toByteArray()) }
            )
            assertEquals(ReportExport.SaveResult.STALE, stale)
        }

        // Preview must reject recognizable secrets, URLs and control bytes.
        val unsafe = listOf(
            "password: hunter2",
            "https://evil.example/a",
            "file:///tmp/secret",
            "report\u0000hidden"
        )
        for (bad in unsafe) {
            val task = baseTask(
                output = bad,
                evidence = emptyList(),
                id = "task-1",
                versions = listOf(bad),
                versionSourceCounts = listOf(0)
            )
            assertNull("unsafe output must not preview: $bad", ReportExport.preview(task))
        }

        // Edited citation list must match the original exactly.
        val sourceTask = baseTask(
            output = "Claim [S1]",
            evidence = listOf(articleEvidence(0)),
            id = "task-1",
            versions = listOf("Claim [S1]"),
            versionSourceCounts = listOf(1)
        )
        val shown = ReportExport.preview(sourceTask)
        assertNotNull(shown)
        val shownExport = shown!!
        assertNull(shownExport.edited(sourceTask, "Claim [S2]", ReportFormat.MARKDOWN))
        assertNull(shownExport.edited(sourceTask, "Claim [S1] [S1]", ReportFormat.MARKDOWN))
        assertNull(shownExport.edited(sourceTask, "Claim [S1]", ReportFormat.MARKDOWN, setOf(99)))
        assertNotNull(shownExport.edited(sourceTask, "Claim [S1]", ReportFormat.MARKDOWN, setOf(1)))
    }

    // ---------------------------------------------------------------------
    // 6. Research.wiki valid-shape parsing and Research.paper
    // ---------------------------------------------------------------------

    @Test
    fun fuzzResearchWiki_validShapeParsingAndPaper() {
        val rand = Random(BASE_SEED + 6)
        val hosts = listOf("en.wikipedia.org", "zh.wikipedia.org")

        repeat(250) { iter ->
            val host = hosts[rand.nextInt(hosts.size)]
            val raw = if (rand.nextInt(10) == 0) {
                """{"batchcomplete":true}"""
            } else {
                val pageCount = rand.nextInt(0, 6)
                val rows = List(pageCount) { i ->
                    val pageId = if (rand.nextInt(5) == 0) listOf(-1, 0)[rand.nextInt(2)]
                    else rand.nextInt(1, 1_000_000)
                    val titleRaw = when (rand.nextInt(6)) {
                        0 -> ""
                        1 -> "   "
                        2 -> stripLoneSurrogates(rand.weirdString(260))
                        else -> "Title $iter $i " + stripLoneSurrogates(rand.weirdString(20))
                    }
                    val extractRaw = when (rand.nextInt(6)) {
                        0 -> ""
                        1 -> "   "
                        2 -> stripLoneSurrogates(rand.weirdString(1400))
                        else -> "Excerpt $iter $i " + stripLoneSurrogates(rand.weirdString(60))
                    }
                    val fields = mutableListOf<String>()
                    if (rand.nextInt(4) != 0) {
                        val idx = listOf(0, 1, 2, 5, 10, rand.nextInt(0, 20))[rand.nextInt(6)]
                        fields += "\"index\":$idx"
                    }
                    fields += "\"pageid\":$pageId"
                    if (rand.nextInt(6) != 0) fields += "\"title\":${jsonString(titleRaw)}"
                    if (rand.nextInt(6) != 0) fields += "\"extract\":${jsonString(extractRaw)}"
                    if (rand.nextInt(3) != 0) {
                        val rev = listOf(0L, 1L, 42L, -5L, 9_999_999_999L)[rand.nextInt(5)]
                        fields += "\"lastrevid\":$rev"
                    }
                    "{" + fields.joinToString(",") + "}"
                }
                "{\"query\":{\"pages\":[${rows.joinToString(",")}]}}"
            }
            val result = Research.wiki(raw, host)
            assertTrue(result.size <= 3)
            assertTrue(result.all { it.valid })
            assertEquals(result.map { it.url }, result.map { it.url }.distinct())
            assertEquals(result, Research.wiki(raw, host))
            for (item in result) {
                assertTrue(item.title.isNotBlank() && item.title.length <= 200)
                assertTrue(item.excerpt.isNotBlank() && item.excerpt.length <= 1200)
                assertFalse(item.title.last().isHighSurrogate())
                assertFalse(item.excerpt.last().isHighSurrogate())
                assertTrue(item.url.startsWith("https://$host/?curid="))
            }
        }

        val orderedRaw = """{"query":{"pages":[
            {"index":3,"pageid":30,"title":"T3","extract":"E3","lastrevid":7},
            {"index":1,"pageid":10,"title":"T1","extract":"E1"},
            {"index":2,"pageid":20,"title":"T2","extract":"E2"},
            {"index":4,"pageid":40,"title":"T4","extract":"E4"}
        ]}}""".trimIndent()
        val ordered = Research.wiki(orderedRaw, "en.wikipedia.org")
        assertEquals(
            listOf(
                "https://en.wikipedia.org/?curid=10",
                "https://en.wikipedia.org/?curid=20",
                "https://en.wikipedia.org/?curid=30"
            ),
            ordered.map { it.url }
        )
        assertEquals("https://en.wikipedia.org/w/index.php?oldid=7", ordered[2].permalink)
        assertTrue(Research.wiki("""{"batchcomplete":true}""", "en.wikipedia.org").isEmpty())

        repeat(250) { iter ->
            val paperId = when (rand.nextInt(10)) {
                0 -> "https://arxiv.org/abs/${rand.nextInt(1000, 10000)}.${rand.nextInt(10000, 100000)}v${rand.nextInt(1, 9)}"
                1 -> "http://arxiv.org/abs/cs.AI/${rand.nextInt(1000000, 10000000)}"
                2 -> "https://arxiv.org/abs/" + rand.weirdString(40)
                3 -> rand.weirdString(60)
                else -> " https://arxiv.org/abs/2401.12345 "
            }
            val title = when (rand.nextInt(4)) {
                0 -> ""
                1 -> rand.weirdString(260)
                else -> "Paper $iter " + rand.weirdString(30)
            }
            val summary = when (rand.nextInt(4)) {
                0 -> " "
                1 -> rand.weirdString(2600)
                else -> "Summary $iter " + rand.weirdString(60)
            }
            val paper = Research.paper(paperId, title, summary)
            if (paper != null) {
                assertTrue(paper.valid)
                assertTrue(paper.url.startsWith("https://arxiv.org/abs/"))
                assertTrue(paper.title.isNotBlank() && paper.title.length <= 200)
                assertTrue(paper.excerpt.isNotBlank() && paper.excerpt.length <= 2400)
                assertFalse(paper.title.last().isHighSurrogate())
                assertFalse(paper.excerpt.last().isHighSurrogate())
            }
        }
        val fixed = Research.paper("https://arxiv.org/abs/2401.12345v2", "Title", "Summary")
        assertNotNull(fixed)
        assertEquals("https://arxiv.org/abs/2401.12345v2", fixed!!.url)
        assertNull(Research.paper("https://example.com/abs/2401.12345", "Title", "Summary"))
        assertNull(Research.paper("https://arxiv.org/abs/2401.12345", "", "Summary"))
    }

    // ---------------------------------------------------------------------
    // 7. Discovery: Research.wiki malformed JSON throws uncaught exceptions
    // ---------------------------------------------------------------------

    @Test
    fun discover_researchWiki_malformedJsonMustNotThrow() {
        val rand = Random(BASE_SEED + 7)
        val known = listOf(
            "", " ", "not json", "{", "}", "[]", "null", "123", "\"text\"", "{}",
            "{\"query\":null}",
            "{\"query\":{}}",
            "{\"query\":{\"pages\":null}}",
            "{\"query\":{\"pages\":{\"a\":1}}}",
            "{\"query\":{\"pages\":[null]}}",
            "{\"query\":{\"pages\":[{\"index\":null,\"pageid\":1,\"title\":\"T\",\"extract\":\"E\"}]}}",
            "{\"query\":{\"pages\":[{\"index\":{},\"pageid\":1,\"title\":\"T\",\"extract\":\"E\"}]}}",
            "{\"query\":{\"pages\":[{\"pageid\":null,\"title\":\"T\",\"extract\":\"E\"}]}}",
            "{\"query\":{\"pages\":[{\"pageid\":{},\"title\":\"T\",\"extract\":\"E\"}]}}",
            "{\"query\":{\"pages\":[{\"pageid\":1,\"title\":[],\"extract\":\"E\"}]}}",
            "{\"query\":{\"pages\":[{\"pageid\":1,\"title\":\"T\",\"extract\":{}}]}}",
            "{\"query\":{\"pages\":[{\"pageid\":1,\"title\":\"T\",\"extract\":\"E\",\"lastrevid\":[]}]}}",
            "{\"query\":{\"pages\":[{\"pageid\":1,\"title\":\"T\",\"extract\":\"E\",\"lastrevid\":null}]}}",
            "{\"error\":{\"code\":\"x\"}}",
            "{\"errors\":[]}",
            "{\"query\":{\"pages\":[{\"index\":1,\"pageid\":1,\"title\":\"T\",\"extract\":\"E\"}]},}",
            "{\"query\":{\"pages\":[{\"index\":1,\"pageid\":1,\"title\":\"T\",\"extract\":\"E\"}]}"
        )
        val base = "{\"query\":{\"pages\":[{\"index\":1,\"pageid\":123,\"title\":\"Title\",\"extract\":\"Excerpt\",\"lastrevid\":42}]}}"

        fun mutate(input: String): String {
            val sb = StringBuilder(input)
            repeat(rand.nextInt(1, 4)) {
                when (rand.nextInt(4)) {
                    0 -> if (sb.isNotEmpty()) sb.deleteCharAt(rand.nextInt(sb.length))
                    1 -> sb.insert(
                        rand.nextInt(sb.length + 1),
                        listOf('{', '}', '[', ']', '"', ':', ',', '\u0000', '\\')[rand.nextInt(9)]
                    )
                    2 -> if (sb.isNotEmpty()) {
                        sb.setCharAt(rand.nextInt(sb.length), listOf('{', '}', '[', ']', '"', ':', 'x')[rand.nextInt(7)])
                    }
                    else -> sb.append(rand.weirdString(rand.nextInt(1, 12)))
                }
            }
            return sb.toString()
        }

        var crashes = 0
        val samples = mutableListOf<String>()
        repeat(220) { iter ->
            val raw = when {
                iter < known.size -> known[iter]
                iter % 5 == 0 -> "[".repeat(rand.nextInt(1, 30))
                else -> mutate(base)
            }
            val host = if (rand.nextBoolean()) "en.wikipedia.org" else "zh.wikipedia.org"
            try {
                val out = Research.wiki(raw, host)
                assertTrue(out.size <= 3)
                assertTrue(out.all { it.valid })
            } catch (t: Throwable) {
                // Existing public contract (ResearchTest.emptySearchAndServiceFailureDiffer)
                // keeps explicit API error responses and a completely empty object as failures.
                val expectedLegacyFailure = raw.trim() == "{}" || run {
                    val root = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                        ?: return@run false
                    "error" in root || "errors" in root
                }
                if (!expectedLegacyFailure) {
                    crashes++
                    if (samples.size < 8) {
                        val input = raw.take(110).replace("\n", "\\n")
                        samples += "${t.javaClass.simpleName}: ${t.message?.take(120)} | input=$input"
                    }
                }
            }
        }
        assertTrue(
            "Research.wiki(Research.kt:147-172) must contain malformed JSON/type errors, " +
                "but $crashes/220 rounds threw unexpected uncaught exceptions. Samples: $samples",
            crashes == 0
        )
    }

    // ---------------------------------------------------------------------
    // 8. Discovery: boundary contracts across encoders, protocol and epochs
    // ---------------------------------------------------------------------

    @Test
    fun discover_boundaryContracts_encodersProtocolAndOverflow() {
        val rand = Random(BASE_SEED + 8)
        val issues = mutableListOf<String>()

        // 8a. Lone UTF-16 surrogates make ReportFormat.encode throw even for MARKDOWN/JSON.
        var surrogateThrows = 0
        var surrogateSample = ""
        repeat(200) {
            val baseText = buildString {
                repeat(rand.nextInt(3, 30)) { append(listOf('a', 'b', 'c', ' ', '1', '2')[rand.nextInt(6)]) }
            }
            val pos = rand.nextInt(0, baseText.length + 1)
            val bad = baseText.substring(0, pos) +
                (if (rand.nextBoolean()) '\uD800' else '\uDC00') + baseText.substring(pos)
            val format = PURE_FORMATS[rand.nextInt(PURE_FORMATS.size)]
            try {
                format.encode(bad)
            } catch (t: Throwable) {
                surrogateThrows++
                if (surrogateSample.isEmpty()) {
                    surrogateSample = "${format.name} -> ${t.javaClass.simpleName}: ${t.message}"
                }
            }
        }
        if (surrogateThrows > 0) {
            issues += "ReportFormat.encode (ReportFiles.kt:17) throws on unpaired surrogate " +
                "($surrogateThrows/200), sample: $surrogateSample; expected lossless rejection/handling, not uncaught exception"
        }

        // 8b. U+FFFE/U+FFFF make OfficePackage.encode throw instead of escaping/validating gracefully.
        var nonCharThrows = 0
        var nonCharSample = ""
        val officeFormats = listOf(ReportFormat.WORD, ReportFormat.EXCEL, ReportFormat.SLIDES)
        repeat(200) {
            val ch = if (rand.nextBoolean()) '\uFFFE' else '\uFFFF'
            val text = "Report ${rand.nextInt(10, 1000)} ${ch}tail ${rand.nextInt(10, 1000)}"
            val format = officeFormats[rand.nextInt(officeFormats.size)]
            try {
                format.encode(text)
            } catch (t: Throwable) {
                nonCharThrows++
                if (nonCharSample.isEmpty()) {
                    nonCharSample = "${format.name} -> ${t.javaClass.simpleName}: ${t.message}"
                }
            }
        }
        if (nonCharThrows > 0) {
            issues += "OfficePackage.encode (ReportFiles.kt:124) throws IllegalArgumentException on " +
                "noncharacters U+FFFE/U+FFFF ($nonCharThrows/200), sample: $nonCharSample"
        }

        // 8c. Nonblank <= 24000 text with 2161 short lines overflows the 180-slide cap.
        try {
            val manyLines = List(2161) { "x" }.joinToString("\n")
            assertEquals(4321, manyLines.length)
            ReportFormat.SLIDES.encode(manyLines)
        } catch (t: Throwable) {
            issues += "ReportFormat.SLIDES.encode (ReportFiles.kt:215) throws ${t.javaClass.simpleName}: ${t.message} " +
                "for a valid nonblank 4321-char report with 2161 lines (require(pages.size <= 180))"
        }

        // 8d. Office XML parts retain illegal XML 1.0 control bytes (NUL, 0x01, 0x08, 0x0B, 0x0C, 0x0E..0x1F).
        val controls = charArrayOf('\u0000', '\u0001', '\u0008', '\u000B', '\u000C', '\u000E', '\u001F')
        var xmlBad = 0
        var xmlSample = ""
        repeat(200) {
            val ctrl = controls[rand.nextInt(controls.size)]
            val text = "Report ${rand.nextInt(10, 1000)} $ctrl tail ${rand.nextInt(10, 1000)}"
            try {
                val bytes = ReportFormat.WORD.encode(text)
                val xml = zipEntryText(bytes, "word/document.xml")
                if (xml == null) {
                    xmlBad++
                    if (xmlSample.isEmpty()) xmlSample = "missing word/document.xml"
                } else if (xml.contains(ctrl)) {
                    xmlBad++
                    if (xmlSample.isEmpty()) {
                        xmlSample = "raw U+" + ctrl.code.toString(16).padStart(4, '0').uppercase() +
                            " retained in word/document.xml"
                    }
                }
            } catch (t: Throwable) {
                xmlBad++
                if (xmlSample.isEmpty()) xmlSample = "${t.javaClass.simpleName}: ${t.message}"
            }
        }
        if (xmlBad > 0) {
            issues += "OfficePackage.xml (ReportFiles.kt:110) does not escape/strip XML 1.0 illegal " +
                "controls, producing corrupt DOCX/XLSX/PPTX ($xmlBad/200), sample: $xmlSample"
        }

        // 8e. Research.decode steps+1 overflows when steps=maxSteps=Int.MAX_VALUE.
        var decodeOverflow = 0
        var decodeSample = ""
        repeat(200) {
            val lookup = Lookup("query ${rand.nextInt(100)}", rand.nextBoolean())
            val task = baseTask(
                output = "report",
                lookup = lookup,
                cloud = true,
                steps = Int.MAX_VALUE,
                maxSteps = Int.MAX_VALUE,
                phase = TaskPhase.QUEUED,
                reviewed = false
            )
            val reason = "reason ${rand.nextInt(1000)}"
            val result = Research.decode("LOOKUP\n$reason", task)
            if (result.state != TaskPhase.WAITING) {
                decodeOverflow++
                if (decodeSample.isEmpty()) {
                    decodeSample = "steps=Int.MAX_VALUE maxSteps=Int.MAX_VALUE -> ${result.state} (expected WAITING)"
                }
            }
        }
        if (decodeOverflow > 0) {
            issues += "Research.decode (Research.kt:75) Int overflow in steps + 1 bypasses maxSteps " +
                "($decodeOverflow/200), sample: $decodeSample"
        }

        // 8f. Reflection.add timestamp subtraction overflows at Long.MAX_VALUE / Long.MIN_VALUE.
        val access = LetterAccess(
            shape = 1,
            since = 1L,
            destination = "dest",
            cloudSince = 1L,
            reflectSince = 1L
        )
        var dedupBad = 0
        var dedupSample = ""
        var retentionBad = 0
        var retentionSample = ""
        repeat(200) { iter ->
            val text = PLAN_TEXTS[rand.nextInt(PLAN_TEXTS.size)]
            val other = PLAN_TEXTS[(PLAN_TEXTS.indexOf(text) + 1) % PLAN_TEXTS.size]
            try {
                val old = Thought(source = "home", text = text, created = Long.MIN_VALUE, due = 0L, id = "old-$iter")
                val out = Reflection.add(Mailbox(thoughts = listOf(old)), text, "home", Long.MAX_VALUE, access)
                val hasNew = out.thoughts.any { it.created == Long.MAX_VALUE && it.text == text }
                if (!hasNew) {
                    dedupBad++
                    if (dedupSample.isEmpty()) {
                        dedupSample = "same-text add returned created=${out.thoughts.map { it.created }}, " +
                            "expected new thought after >36h (36h overflow at Reflection.kt:76)"
                    }
                }
            } catch (t: Throwable) {
                dedupBad++
                if (dedupSample.isEmpty()) dedupSample = "threw ${t.javaClass.simpleName}: ${t.message}"
            }
            try {
                val old2 = Thought(source = "home", text = other, created = Long.MIN_VALUE, due = 0L, id = "old2-$iter")
                val out2 = Reflection.add(Mailbox(thoughts = listOf(old2)), text, "home", Long.MAX_VALUE, access)
                if (out2.thoughts.any { it.created == Long.MIN_VALUE }) {
                    retentionBad++
                    if (retentionSample.isEmpty()) {
                        retentionSample = "ancient Long.MIN_VALUE thought retained past 7-day window " +
                            "(Reflection.kt:81 overflow)"
                    }
                }
            } catch (t: Throwable) {
                retentionBad++
                if (retentionSample.isEmpty()) {
                    retentionSample = "threw ${t.javaClass.simpleName}: ${t.message} (likely Long.MAX_VALUE time arithmetic)"
                }
            }
        }
        if (dedupBad > 0) {
            issues += "Reflection.add (Reflection.kt:76) Long overflow breaks 36h dedup window " +
                "($dedupBad/200), sample: $dedupSample"
        }
        if (retentionBad > 0) {
            issues += "Reflection.add (Reflection.kt:81) Long overflow retains thoughts beyond 7 days " +
                "($retentionBad/200), sample: $retentionSample"
        }

        assertTrue(
            "Boundary contract defects:\n" + issues.joinToString("\n") { "- $it" },
            issues.isEmpty()
        )
    }
}
