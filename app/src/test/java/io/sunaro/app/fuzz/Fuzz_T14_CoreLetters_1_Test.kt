// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.letters.AgentTaskState
import io.sunaro.app.core.letters.AppStep
import io.sunaro.app.core.letters.ArticleText
import io.sunaro.app.core.letters.CalendarMatch
import io.sunaro.app.core.letters.CalendarReview
import io.sunaro.app.core.letters.CitationMatch
import io.sunaro.app.core.letters.DictationDraft
import io.sunaro.app.core.letters.DraftProtocol
import io.sunaro.app.core.letters.ErrandAction
import io.sunaro.app.core.letters.Evidence
import io.sunaro.app.core.letters.Letter
import io.sunaro.app.core.letters.LetterPolicy
import io.sunaro.app.core.letters.Lookup
import io.sunaro.app.core.letters.Mailbox
import io.sunaro.app.core.letters.NimTool
import io.sunaro.app.core.letters.SourceWatch
import io.sunaro.app.core.letters.TaskEvent
import io.sunaro.app.core.letters.TaskKind
import io.sunaro.app.core.letters.TaskLog
import io.sunaro.app.core.letters.TaskPhase
import io.sunaro.app.core.letters.Thought
import io.sunaro.app.core.letters.ThoughtStage
import io.sunaro.app.core.letters.ToolWorkflow
import io.sunaro.app.core.letters.WorkflowAction
import io.sunaro.app.core.letters.activities
import io.sunaro.app.core.letters.calendarArguments
import io.sunaro.app.core.letters.checklistText
import io.sunaro.app.core.letters.edited
import io.sunaro.app.core.letters.needsDecision
import io.sunaro.app.core.letters.remainingForCheck
import io.sunaro.app.core.letters.visibleReceipts
import io.sunaro.app.core.letters.withReceipt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import kotlin.random.Random

private val SURROGATE_HIGH: Char = 0xD800.toChar()
private val SURROGATE_LOW: Char = 0xDC00.toChar()

private val EDGE_CHARS = charArrayOf(
    '\u0000', '\u0001', '\u007F', '\u0085', '\u200B', '\u202E', '\u2028',
    SURROGATE_HIGH, SURROGATE_LOW, '\uFEFF'
)

private val EDGE_TOKENS = listOf(
    "", " ", "\t", "\n", "\r\n", "abc", "München", "中文测试", "العربية", "😀🚀",
    SURROGATE_HIGH.toString(), SURROGATE_LOW.toString(),
    "&#0;", "&#x0;", "&#x110000;", "&#xD800;", "&amp;", "<!--", "-->", "<", ">", "</",
    "<script>", "</script>", "\"", "'", "[S1]", "[S2]", "[S0]", "[S999999999]", "[S+1]", "[S 1]",
    "[x]", "- ", "✓", "[ ]", "../", "%2e%2e%2f", "{", "}", "[]", "null", "NaN", "Infinity",
    "https://example.com/?a=1", "a@b.co"
)

private fun randomText(rnd: Random, maxTokens: Int = 16): String {
    val builder = StringBuilder()
    repeat(rnd.nextInt(0, maxTokens + 1)) {
        if (rnd.nextInt(8) == 0) builder.append(EDGE_CHARS[rnd.nextInt(EDGE_CHARS.size)])
        else builder.append(EDGE_TOKENS[rnd.nextInt(EDGE_TOKENS.size)])
        if (builder.length >= 4200) return builder.toString()
    }
    return builder.toString()
}

private fun randomEpoch(rnd: Random): Long =
    rnd.nextLong(-2_000_000_000_000L, 4_000_000_000_500L)

private fun failRound(round: Int, operation: String, error: Throwable): Nothing =
    throw AssertionError("Round $round: $operation threw ${error::class.java.name}: ${error.message}", error)

private fun dictationTextValid(text: String): Boolean =
    text.isNotBlank() &&
        text.none { it.isISOControl() && it !in "\t\n\r" } &&
        runCatching { text.encodeToByteArray(throwOnInvalidSequence = true) }.isSuccess

class Fuzz_T14_CoreLetters_1_Test {

    @Test
    fun fuzzArticleTextExtraction() {
        val rnd = Random(0xA71C1E)
        val fragments = listOf(
            "", "plain text", " ", "\t", "\n", "\r\n", "<", ">", "<<", ">>",
            "<!-- comment -->", "<!--", "-->", "<div>", "</div>", "<p>", "</p>", "<br>", "<br/>",
            "<script>a<b</script>", "<script>", "</script>", "<style>p{color:red}</style>", "</style>",
            "<title>x</title>", "<textarea>", "</textarea>", "<iframe>", "</iframe>",
            "<svg>", "</svg>", "<head>", "</head>", "<body>", "</body>", "<nav>", "</nav>",
            "<a href=\"https://example.com\">", "<a href='x>y'>", "</a>",
            "&amp;", "&lt;", "&gt;", "&quot;", "&nbsp;", "&bogus;",
            "&#65;", "&#x41;", "&#x1F600;", "&#xD800;", "&#xDFFF;", "&#x110000;", "&#x10FFFF;",
            "中文", "العربية", "😀", SURROGATE_HIGH.toString(), SURROGATE_LOW.toString()
        )
        repeat(400) { round ->
            val html = buildString {
                repeat(rnd.nextInt(0, 36)) {
                    when (rnd.nextInt(4)) {
                        0 -> append(fragments[rnd.nextInt(fragments.size)])
                        1 -> append('<').append(fragments[rnd.nextInt(fragments.size)]).append('>')
                        2 -> append(fragments[rnd.nextInt(fragments.size)]).append('\n')
                        else -> append(listOf("abc", " ", "中文", "😀", SURROGATE_HIGH.toString(), SURROGATE_LOW.toString())[rnd.nextInt(6)])
                    }
                }
                if (round % 37 == 0) append("x".repeat(5000))
                if (round % 53 == 0) repeat(70) { append("<svg>") }
            }
            val anchors = mutableListOf<String>()
            val extraction = try {
                ArticleText.extract(html, anchor = { tag -> if (anchors.size < 32) anchors.add(tag) })
            } catch (t: Throwable) {
                failRound(round, "ArticleText.extract(html.length=${html.length})", t)
            }
            val lines = if (extraction.text.isEmpty()) emptyList() else extraction.text.split('\n')
            assertTrue(
                "Round $round produced blank/whitespace line: ${lines.take(5)}",
                lines.all { it.isNotEmpty() && it == it.trim() }
            )
            assertTrue(
                "Round $round produced non-newline ISO control char",
                extraction.text.none { it.isISOControl() && it != '\n' }
            )
            assertTrue("Round $round returned null-like extraction", extraction.text.isNotEmpty() || !html.contains("visible"))
            if (html.startsWith("<!--") && !html.contains("-->")) {
                assertTrue("Round $round unclosed comment must mark incomplete", extraction.incomplete)
            }
        }

        // Unclosed raw/ignored/tag states must be marked incomplete and never throw.
        assertTrue(ArticleText.extract("<script>unterminated").incomplete)
        assertTrue(ArticleText.extract("<svg><svg>unterminated").incomplete)
        assertTrue(ArticleText.extract("<!-- unterminated").incomplete)
        assertTrue(ArticleText.extract("<div title=\"unterminated").incomplete)
        assertTrue(ArticleText.extract("<svg>".repeat(65)).incomplete)

        // Known boundary defect: numeric character references must not inject NUL/C1 controls into inert text.
        val defects = mutableListOf<String>()
        val nul = ArticleText.extract("safe&#0;text").text
        if (nul.any { it == '\u0000' }) {
            defects += "ArticleText.extract(\"safe&#0;text\") injected NUL: ${nul.map { it.code }}"
        }
        val c1 = ArticleText.extract("a&#x85;b").text
        if (c1.any { it.isISOControl() }) {
            defects += "ArticleText.extract(\"a&#x85;b\") injected C1 control: ${c1.map { it.code }}"
        }
        assertTrue("ArticleText entity boundary defects:\n" + defects.joinToString("\n"), defects.isEmpty())
    }

    @Test
    fun fuzzAgentTaskStateWorkflowAndDateMath() {
        val rnd = Random(0x2A95E)
        val phases = TaskPhase.values().toList()
        val kinds = TaskKind.values().toList()
        val events = TaskEvent.values().toList()
        val utc = ZoneId.of("UTC")
        val repeatChoices = listOf(0, 1, 7, 2, -1, 365)
        val statusChoices = listOf("ASK", "CONTINUE", "REVIEW", "LOOKUP", "ASK_WIKI", "", "review", "REVIEW extra")

        repeat(350) { round ->
            val anchor = randomEpoch(rnd)
            val now = randomEpoch(rnd)
            val days = if (rnd.nextBoolean()) 1 else 7
            val next = try {
                AgentTaskState.nextOccurrence(anchor, now, days, utc)
            } catch (t: Throwable) {
                failRound(round, "nextOccurrence($anchor,$now,$days,UTC)", t)
            }
            assertTrue("Round $round next=$next must be after now=$now", next > now)
            assertEquals(
                "Round $round next occurrence must stay aligned to anchor in UTC",
                0L,
                (next - anchor) % (days * 86_400_000L)
            )

            var task = AgentTaskState(
                goal = randomText(rnd, 10),
                kind = kinds[rnd.nextInt(kinds.size)],
                scheduled = randomEpoch(rnd),
                repeatDays = repeatChoices[rnd.nextInt(repeatChoices.size)],
                id = if (rnd.nextInt(12) == 0) "" else "task-$round",
                due = randomEpoch(rnd),
                phase = phases[rnd.nextInt(phases.size)],
                version = rnd.nextLong(1L, 10_000L),
                output = randomText(rnd, 8),
                steps = rnd.nextInt(0, 10),
                maxSteps = rnd.nextInt(1, 10),
                instructions = randomText(rnd, 6),
                destination = randomText(rnd, 4)
            )
            repeat(rnd.nextInt(1, 8)) {
                task = try {
                    task.transition(randomEpoch(rnd), phases[rnd.nextInt(phases.size)], events[rnd.nextInt(events.size)])
                } catch (t: Throwable) {
                    failRound(round, "AgentTaskState.transition", t)
                }
                assertTrue("Round $round timeline exceeded 24", task.timeline.size <= 24)
            }

            val resultText = randomText(rnd, 8)
            val finished = try {
                task.finish(now, resultText)
            } catch (t: Throwable) {
                failRound(round, "AgentTaskState.finish", t)
            }
            assertEquals("Round $round finish output mismatch", resultText, finished.output)
            if (task.repeatDays == 1 || task.repeatDays == 7) {
                assertEquals("Round $round recurring finish must re-queue", TaskPhase.QUEUED, finished.phase)
                assertTrue("Round $round recurring finish must schedule after now", finished.scheduled > now)
                assertEquals(finished.scheduled, finished.due)
            } else {
                assertEquals("Round $round one-off finish must complete", TaskPhase.DONE, finished.phase)
                assertEquals(0L, finished.scheduled)
                assertEquals(0L, finished.due)
            }

            val lookupA = Lookup(randomText(rnd, 5), rnd.nextBoolean())
            val lookupB = Lookup(randomText(rnd, 5), rnd.nextBoolean())
            task = task.copy(
                lookup = if (rnd.nextBoolean()) lookupA else null,
                secondLookup = if (rnd.nextBoolean()) lookupB else null,
                proposed = if (rnd.nextBoolean()) lookupA else null,
                declined = rnd.nextBoolean()
            )
            val interrupted = try {
                task.interrupted(now)
            } catch (t: Throwable) {
                failRound(round, "AgentTaskState.interrupted", t)
            }
            if (task.watch == null) {
                assertEquals(TaskPhase.INTERRUPTED, interrupted.phase)
                assertNull(interrupted.lookup)
                assertNull(interrupted.secondLookup)
                assertNull(interrupted.proposed)
            }
            try {
                task.copy(watch = SourceWatch(1, 1, 1, 100L, 200L, checking = true)).interrupted(now)
            } catch (t: Throwable) {
                failRound(round, "AgentTaskState.interrupted(checking watch)", t)
            }

            val prior = randomText(rnd, 8)
            val raw = statusChoices[rnd.nextInt(statusChoices.size)] + "\n" + randomText(rnd, 12)
            val decoded = try {
                DraftProtocol.decode(raw, prior)
            } catch (t: Throwable) {
                failRound(round, "DraftProtocol.decode", t)
            }
            val trimmedInput = raw.trim()
            val status = trimmedInput.substringBefore('\n').trim()
            val body = trimmedInput.substringAfter('\n', "").trim()
            when (status) {
                "ASK" -> if (body.isEmpty()) {
                    assertEquals(TaskPhase.INTERRUPTED, decoded.state)
                    assertEquals("", decoded.text)
                } else {
                    assertEquals(TaskPhase.WAITING, decoded.state)
                    assertEquals(body, decoded.text)
                }
                "CONTINUE" -> if (body.isEmpty()) {
                    assertEquals(TaskPhase.INTERRUPTED, decoded.state)
                    assertEquals("", decoded.text)
                } else if (body == prior) {
                    assertEquals(TaskPhase.REVIEW, decoded.state)
                    assertEquals(body, decoded.text)
                } else {
                    assertEquals(TaskPhase.QUEUED, decoded.state)
                    assertEquals(body, decoded.text)
                }
                "REVIEW" -> if (body.isEmpty()) {
                    assertEquals(TaskPhase.INTERRUPTED, decoded.state)
                    assertEquals("", decoded.text)
                } else {
                    assertEquals(TaskPhase.REVIEW, decoded.state)
                    assertEquals(body, decoded.text)
                }
                else -> {
                    assertEquals(TaskPhase.REVIEW, decoded.state)
                    assertEquals(trimmedInput, decoded.text)
                }
            }

            val items = try {
                DraftProtocol.pendingItems(randomText(rnd, 30))
            } catch (t: Throwable) {
                failRound(round, "DraftProtocol.pendingItems", t)
            }
            assertEquals("Round $round pending items must be distinct", items.size, items.distinct().size)
            assertTrue(
                "Round $round pending item invariant broken: $items",
                items.all { it.isNotBlank() && !it.startsWith("[x]", true) && !it.startsWith("✓") }
            )

            try {
                task.copy(evidence = emptyList()).request()
            } catch (t: Throwable) {
                failRound(round, "AgentTaskState.request", t)
            }
        }

        for (bad in listOf(0, 2, -1, Int.MIN_VALUE, Int.MAX_VALUE)) {
            val error = runCatching { AgentTaskState.nextOccurrence(0L, 0L, bad, utc) }.exceptionOrNull()
            assertTrue("days=$bad should be rejected with IllegalArgumentException, got $error", error is IllegalArgumentException)
        }

        // Known boundary defect: valid recurrence input at Long.MAX_VALUE must not throw uncaught arithmetic exception.
        val overflow = runCatching {
            AgentTaskState.nextOccurrence(Long.MAX_VALUE, Long.MAX_VALUE, 1, utc)
        }.exceptionOrNull()
        assertNull(
            "nextOccurrence(Long.MAX_VALUE, Long.MAX_VALUE, 1, UTC) threw " +
                (overflow?.let { "${it::class.java.name}: ${it.message}" } ?: "nothing"),
            overflow
        )
    }

    @Test
    fun fuzzAppStepValidationAndCalendarFlow() {
        val rnd = Random(0x3A99)
        val tools = NimTool.values().toList()
        val actions = WorkflowAction.values().toList()
        val matchChoices: List<CalendarMatch?> = listOf<CalendarMatch?>(null) + CalendarMatch.values().toList()
        val phone = Regex("""\+?[0-9]{3,15}""")

        repeat(350) { round ->
            val tool = tools[rnd.nextInt(tools.size)]
            val target = randomText(rnd, 6)
            val text = randomText(rnd, 24)
            val start: Long? = when (rnd.nextInt(8)) {
                0 -> null
                1 -> Long.MIN_VALUE
                2 -> Long.MAX_VALUE
                3 -> Long.MAX_VALUE - rnd.nextInt(0, 7_200_001)
                4 -> 0L
                5 -> -1L
                else -> rnd.nextLong(-10_000L, 5_000_000_000_000L)
            }
            val mailVersion: String? = when (rnd.nextInt(6)) {
                0 -> null
                1 -> ""
                2 -> "a".repeat(44)
                3 -> "a".repeat(43)
                4 -> "a".repeat(45)
                else -> randomText(rnd, 4)
            }
            val requires = if (rnd.nextBoolean()) emptySet() else setOf(rnd.nextInt(-2, 6), rnd.nextInt(-2, 6))
            val step = AppStep(tool, target, text, start, requires, mailVersion)
            val valid = try {
                step.valid()
            } catch (t: Throwable) {
                failRound(round, "AppStep.valid(tool=$tool)", t)
            }
            if (valid) {
                assertTrue("Round $round valid step text too long", text.length <= 2000)
                if (start != null) {
                    assertEquals(NimTool.CALENDAR, tool)
                    assertTrue(start in 1..(Long.MAX_VALUE - 60 * LetterPolicy.MINUTE))
                }
                if (mailVersion != null) {
                    assertTrue(start != null && mailVersion.length == 44)
                }
                when (tool) {
                    NimTool.EMAIL -> {
                        assertTrue(target.contains('@'))
                        assertTrue(text.isNotBlank())
                    }
                    NimTool.PHONE -> {
                        assertTrue(text.isEmpty())
                        assertTrue(phone.matches(target))
                    }
                    NimTool.SMS -> {
                        assertTrue(text.isNotBlank())
                        assertTrue(phone.matches(target))
                    }
                    NimTool.SLACK, NimTool.CALENDAR -> {
                        assertTrue(target.isEmpty() && text.isNotBlank())
                    }
                    else -> throw AssertionError("Round $round unsupported tool $tool validated")
                }
            } else if (tool == NimTool.MEMORY || tool == NimTool.BROWSER) {
                assertFalse("Round $round MEMORY/BROWSER must never be valid", valid)
            }

            val reservation = if (rnd.nextBoolean()) "reservation-$round" else ""
            val flow = ToolWorkflow(steps = listOf(step), reservation = reservation)
            val args = try {
                flow.calendarArguments()
            } catch (t: Throwable) {
                failRound(round, "ToolWorkflow.calendarArguments", t)
            }
            if (reservation.isNotEmpty() && valid && tool == NimTool.CALENDAR && start != null) {
                assertNotNull(args)
                val calendarArgs = args!!
                assertEquals(3, calendarArgs.size)
                assertEquals(start.toString(), calendarArgs[1])
                assertEquals((start + 60 * LetterPolicy.MINUTE).toString(), calendarArgs[2])
                val expectedTitle = step.text.lineSequence().map { it.trim() }
                    .firstOrNull { it.isNotEmpty() }.orEmpty()
                    .take(100).dropLastWhile(Char::isHighSurrogate)
                assertEquals(expectedTitle, calendarArgs[0])
            } else {
                assertNull("Round $round calendarArguments must reject non-pending/invalid step", args)
            }

            val review = CalendarReview(
                reservation = if (rnd.nextBoolean()) flow.reservation else randomText(rnd, 2),
                match = matchChoices[rnd.nextInt(matchChoices.size)],
                manual = rnd.nextBoolean()
            )
            val action = actions[rnd.nextInt(actions.size)]
            val permitted = try {
                review.permits(flow, action)
            } catch (t: Throwable) {
                failRound(round, "CalendarReview.permits", t)
            }
            val expected = flow.pending && review.reservation == flow.reservation && when (action) {
                WorkflowAction.VERIFY -> review.manual || review.match == CalendarMatch.ONE
                WorkflowAction.NOT_DONE -> review.manual
                else -> false
            }
            assertEquals("Round $round CalendarReview.permits mismatch", expected, permitted)
        }

        // Boundary checks around the start+60min arithmetic guard.
        val maxStart = Long.MAX_VALUE - 60 * LetterPolicy.MINUTE
        assertTrue(AppStep(NimTool.CALENDAR, "", "ok", maxStart).valid())
        assertFalse(AppStep(NimTool.CALENDAR, "", "ok", maxStart + 1).valid())
        assertFalse(AppStep(NimTool.CALENDAR, "", "ok", Long.MIN_VALUE).valid())

        // Known boundary defects: blank event title after leading newline and split surrogate pairs in 100-char title.
        val defects = mutableListOf<String>()
        val blankTitleFlow = ToolWorkflow(
            steps = listOf(AppStep(NimTool.CALENDAR, "", "\nTeam meeting", 1_700_000_000_000L)),
            reservation = "r"
        )
        val blankArgs = blankTitleFlow.calendarArguments()
        if (blankArgs == null || blankArgs[0].isBlank()) {
            defects += "calendarArguments returns blank title for nonblank text with leading newline: ${blankArgs?.toList()}"
        }
        val emojiTitle = "a".repeat(99) + "😀"
        val splitFlow = ToolWorkflow(
            steps = listOf(AppStep(NimTool.CALENDAR, "", emojiTitle, 1_700_000_000_000L)),
            reservation = "r"
        )
        val splitArgs = splitFlow.calendarArguments()
        if (splitArgs != null && splitArgs[0].lastOrNull()?.isHighSurrogate() == true) {
            defects += "calendarArguments split a surrogate pair at index 100: last=U+${splitArgs[0].last().code.toString(16)}"
        }
        assertTrue("AppStep/Calendar boundary defects:\n" + defects.joinToString("\n"), defects.isEmpty())
    }

    @Test
    fun fuzzCitationMatchNavigation() {
        val rnd = Random(0xC17A)
        val fragments = listOf(
            "", " ", "\t", ",", "，", "、", ".", "。", "!", "?", "！", "？", "；", ";", "\n", "\r\n",
            "\"", "”", "」", "’", "[S1]", "[S2]", "[S3]", "[S4]", "[S5]", "[S6]",
            "[S0]", "[S7]", "[S01]", "[S+1]", "[S 1]", "[S999999999]", "[s1]",
            "alpha", "beta", "gamma", "study", "results", "2024", "3.14",
            "研究", "表明", "显示", "资料", "指出", "中文句子", "材料", "😀", "العربية",
            SURROGATE_HIGH.toString(), SURROGATE_LOW.toString(), "\u0001"
        )
        repeat(350) { round ->
            val report = buildString {
                repeat(rnd.nextInt(0, 32)) { append(fragments[rnd.nextInt(fragments.size)]) }
            }
            val excerpt = buildString {
                repeat(rnd.nextInt(0, 32)) { append(fragments[rnd.nextInt(fragments.size)]) }
            }
            val id = rnd.nextInt(-2, 10)
            val result = try {
                CitationMatch.find(report, id, excerpt)
            } catch (t: Throwable) {
                failRound(round, "CitationMatch.find(id=$id, report.length=${report.length}, excerpt.length=${excerpt.length})", t)
            }
            if (id !in 1..6 || report.isEmpty() || report.length > 8192 || excerpt.isEmpty() || excerpt.length > 4000) {
                assertNull("Round $round out-of-range guard failed", result)
            } else if (result != null) {
                assertTrue("Round $round result must be nonblank", result.isNotBlank())
                assertTrue("Round $round result must be a trimmed excerpt sentence: [$result]", excerpt.contains(result))
                assertEquals("Round $round find must be deterministic", result, CitationMatch.find(report, id, excerpt))
            }
            if (round % 50 == 0) {
                assertNull(CitationMatch.find("a".repeat(8193) + "[S1]", 1, "a"))
                assertNull(CitationMatch.find("[S1] a", 1, "b".repeat(4001)))
                assertNull(CitationMatch.find("", 1, "a"))
                assertNull(CitationMatch.find("[S1] no marker for id", 2, "some sentence"))
            }
        }
    }

    @Test
    fun fuzzDictationDraftStateMachine() {
        val rnd = Random(0xD1C7)
        val apiChoices = listOf(Int.MIN_VALUE, -1, 0, 30, 31, 32, Int.MAX_VALUE)
        repeat(400) { round ->
            val original = randomText(rnd, 20)
            val draft = DictationDraft(original)
            var startSuccesses = 0
            var reviewSuccesses = 0
            var closed = false
            repeat(12) {
                when (rnd.nextInt(6)) {
                    0 -> {
                        val started = try {
                            draft.start(
                                apiChoices[rnd.nextInt(apiChoices.size)],
                                rnd.nextBoolean(),
                                rnd.nextBoolean(),
                                rnd.nextBoolean(),
                                rnd.nextBoolean()
                            )
                        } catch (t: Throwable) {
                            failRound(round, "DictationDraft.start", t)
                        }
                        if (started) {
                            startSuccesses++
                            assertEquals("Round $round start succeeded twice", 1, startSuccesses)
                        }
                    }
                    1 -> {
                        val raw = if (rnd.nextInt(10) == 0) null else randomText(rnd, 28)
                        val reviewed = try {
                            draft.review(raw)
                        } catch (t: Throwable) {
                            failRound(round, "DictationDraft.review", t)
                        }
                        if (reviewed != null) {
                            reviewSuccesses++
                            assertEquals("Round $round review succeeded twice", 1, reviewSuccesses)
                            assertTrue("Round $round review text not valid", dictationTextValid(reviewed))
                            assertTrue("Round $round review text too long", reviewed.length <= 4000)
                        }
                    }
                    2 -> {
                        val current = if (rnd.nextBoolean()) original else randomText(rnd, 10)
                        assertEquals(current == original, draft.matches(current))
                    }
                    3 -> {
                        val current = if (rnd.nextInt(3) == 0) original else randomText(rnd, 14)
                        val edited = if (rnd.nextInt(18) == 0) "x".repeat(4001) else randomText(rnd, 18)
                        val matches = current == original
                        val proposed = try {
                            draft.proposal(current, edited)
                        } catch (t: Throwable) {
                            failRound(round, "DictationDraft.proposal", t)
                        }
                        if (closed) assertNull("Round $round proposal after close must be null", proposed)
                        if (proposed != null) {
                            assertTrue("Round $round proposal without matching original", matches)
                            assertTrue("Round $round proposal too long", proposed.length <= 600)
                            assertTrue("Round $round proposal not valid", dictationTextValid(proposed))
                            assertTrue("Round $round proposal must extend current", proposed.startsWith(current))
                        }
                    }
                    4 -> {
                        val current = if (rnd.nextInt(3) == 0) original else randomText(rnd, 14)
                        val edited = randomText(rnd, 18)
                        val confirmed = try {
                            draft.confirm(current, edited)
                        } catch (t: Throwable) {
                            failRound(round, "DictationDraft.confirm", t)
                        }
                        if (closed) assertNull("Round $round confirm after close must be null", confirmed)
                        if (confirmed != null) {
                            assertTrue("Round $round confirmed text not valid", dictationTextValid(confirmed))
                            assertTrue("Round $round confirmed text too long", confirmed.length <= 600)
                            closed = true
                        }
                    }
                    5 -> {
                        draft.cancel()
                        closed = true
                    }
                }
                if (closed) {
                    assertNull("Round $round proposal after close must stay null", draft.proposal(original, "abc"))
                    assertNull("Round $round confirm after close must stay null", draft.confirm(original, "abc"))
                }
            }
        }

        val draft = DictationDraft("orig")
        assertFalse(draft.start(30, true, true, true, false))
        assertTrue(draft.start(31, true, true, true, false))
        assertFalse(draft.start(31, true, true, true, false))
        assertEquals("hello", draft.review("  hello  "))
        assertEquals("orig\nmore", draft.proposal("orig", "  more  "))
        assertEquals("orig\nmore", draft.confirm("orig", "more"))
        assertNull(draft.confirm("orig", "more"))
        assertNull(draft.proposal("orig", "more"))
        val bundledOldApi = DictationDraft("")
        assertTrue(bundledOldApi.start(30, true, true, true, true))
    }

    @Test
    fun fuzzErrandActionAndReceipts() {
        val rnd = Random(0xE22A)
        val phases = TaskPhase.values().toList()
        val kinds = TaskKind.values().toList()
        val events = TaskEvent.values().toList()
        val actionPool: List<ErrandAction> = listOf(
            ErrandAction.Done, ErrandAction.Undo, ErrandAction.Later,
            ErrandAction.CheckLater, ErrandAction.StopCheck,
            ErrandAction.Toggle(Int.MIN_VALUE), ErrandAction.Toggle(-1),
            ErrandAction.Toggle(0), ErrandAction.Toggle(1), ErrandAction.Toggle(2),
            ErrandAction.Toggle(4), ErrandAction.Toggle(Int.MAX_VALUE)
        )
        val goalLines = listOf(
            "- [ ] write report", "[ ] call mum", "- [x] done", "✓ already",
            "", "  -  task", "plain item", "😀 emoji", "[X] caps", "- [ ]", "- item ",
            "very long item " + "x".repeat(120)
        )
        repeat(350) { round ->
            val goal = buildString {
                repeat(rnd.nextInt(0, 8)) {
                    append(goalLines[rnd.nextInt(goalLines.size)])
                    append(if (rnd.nextBoolean()) "\n" else "\r\n")
                }
            }
            val editable = rnd.nextInt(4) != 0
            val kind = if (editable) listOf(TaskKind.REMINDER, TaskKind.CHECKLIST)[rnd.nextInt(2)]
            else kinds[rnd.nextInt(kinds.size)]
            val phase = if (editable) TaskPhase.DONE else phases[rnd.nextInt(phases.size)]
            val repeatDays = if (editable) 0 else listOf(0, 1, 7, 2)[rnd.nextInt(4)]
            val offline = !editable && rnd.nextBoolean()
            val latestReportAt = if (editable) {
                if (rnd.nextInt(12) == 0) 2_000L else 100L
            } else {
                listOf(0L, -1L, 1L, 5_000L, Long.MAX_VALUE)[rnd.nextInt(5)]
            }
            val now = if (latestReportAt in 1..2000) rnd.nextLong(2_500L, 5_000_000_000_000L)
            else rnd.nextLong(-10_000L, 5_000_000_000_000L)
            val checked: Set<Int> = buildSet {
                repeat(rnd.nextInt(0, 5)) {
                    add(if (rnd.nextInt(8) == 0) listOf(-1, 99, Int.MAX_VALUE)[rnd.nextInt(3)] else rnd.nextInt(0, 6))
                }
            }
            val checkAt: Long = when (rnd.nextInt(7)) {
                0 -> 0L
                1 -> -1L
                2 -> 1L
                3 -> now
                4 -> now + 10 * LetterPolicy.MINUTE
                5 -> Long.MAX_VALUE
                else -> now - 5 * LetterPolicy.MINUTE
            }
            val timeline = List(rnd.nextInt(0, 30)) {
                TaskLog(rnd.nextLong(-5_000_000_000_000L, 5_000_000_000_000L), events[rnd.nextInt(events.size)])
            }
            val task = AgentTaskState(
                goal = goal,
                kind = kind,
                scheduled = rnd.nextLong(-1_000_000L, 5_000_000_000_000L),
                repeatDays = repeatDays,
                id = "errand-$round",
                due = rnd.nextLong(-1_000_000L, 5_000_000_000_000L),
                phase = phase,
                version = rnd.nextLong(1L, 10_000L),
                output = randomText(rnd, 10),
                latestReportAt = latestReportAt,
                offline = offline,
                handled = rnd.nextBoolean(),
                checked = checked,
                checklistCheckAt = checkAt,
                timeline = timeline
            )

            val pending = DraftProtocol.pendingItems(goal)
            val rendered = try {
                task.checklistText(checked)
            } catch (t: Throwable) {
                failRound(round, "AgentTaskState.checklistText", t)
            }
            if (pending.isEmpty()) {
                assertEquals("Round $round empty checklist must render empty", "", rendered)
            } else {
                val lines = rendered.split('\n')
                assertEquals("Round $round checklist line count", pending.size, lines.size)
                pending.forEachIndexed { index, item ->
                    val expected = if (index in checked) "✓ $item" else "□ $item"
                    assertEquals("Round $round checklist line $index", expected, lines[index])
                }
            }

            val box = Mailbox(
                messages = List(rnd.nextInt(0, 5)) {
                    Letter(randomText(rnd, 6), rnd.nextLong(0L, 5_000_000_000_000L), taskId = "old-$it")
                },
                tasks = listOf(task)
            )
            val at = randomEpoch(rnd)
            val receiptBox = try {
                box.withReceipt(task, at)
            } catch (t: Throwable) {
                failRound(round, "Mailbox.withReceipt", t)
            }
            assertNull("Round $round withReceipt must clear pending", receiptBox.pending)
            val last = receiptBox.messages.last()
            val expectedBody = (if (task.phase == TaskPhase.DONE) task.output else task.goal)
                .take(600)
                .dropLastWhile { it.isHighSurrogate() }
            assertEquals("Round $round receipt text mismatch", expectedBody, last.text)
            assertEquals(at, last.time)
            assertEquals(task.id, last.taskId)
            assertEquals(task.due, last.scheduledFor)
            assertTrue("Round $round receipt must not end in high surrogate", last.text.lastOrNull()?.isHighSurrogate() != true)

            val action = actionPool[rnd.nextInt(actionPool.size)]
            val edited = try {
                task.edited(action, now)
            } catch (t: Throwable) {
                failRound(round, "AgentTaskState.edited(action=$action)", t)
            }
            val guardFails = kind == TaskKind.DRAFT || task.offline || task.phase != TaskPhase.DONE ||
                task.repeatDays != 0 || task.latestReportAt <= 0L || task.latestReportAt > now
            if (guardFails) {
                assertNull("Round $round edited must reject guarded state/action=$action", edited)
            } else if (edited != null) {
                assertEquals("Round $round edited changed id", task.id, edited.id)
                assertEquals("Round $round edited changed kind", task.kind, edited.kind)
                assertEquals("Round $round edited version increment", task.version + 1, edited.version)
                when (kind) {
                    TaskKind.CHECKLIST -> when (action) {
                        ErrandAction.StopCheck -> {
                            assertTrue(task.checklistCheckAt > 0L)
                            assertEquals(0L, edited.checklistCheckAt)
                        }
                        ErrandAction.CheckLater -> {
                            assertFalse(task.handled)
                            assertTrue(task.checked.size < pending.size)
                            assertEquals(0L, task.checklistCheckAt)
                            assertEquals(now + 10 * LetterPolicy.MINUTE, edited.checklistCheckAt)
                        }
                        is ErrandAction.Toggle -> {
                            val expectedMarked = if (action.index in task.checked) task.checked - action.index
                            else task.checked + action.index
                            assertEquals("Round $round toggle marked set", expectedMarked, edited.checked)
                            assertEquals("Round $round toggle handled", expectedMarked.size == pending.size, edited.handled)
                            assertEquals("Round $round toggle output", edited.checklistText(expectedMarked), edited.output)
                            assertEquals(
                                "Round $round toggle checkAt",
                                if (expectedMarked.size == pending.size) 0L else task.checklistCheckAt,
                                edited.checklistCheckAt
                            )
                        }
                        else -> throw AssertionError("Round $round unsupported checklist action produced edit: $action")
                    }
                    TaskKind.REMINDER -> when (action) {
                        ErrandAction.Done -> assertTrue(edited.handled)
                        ErrandAction.Undo -> assertFalse(edited.handled)
                        ErrandAction.Later -> {
                            assertFalse(task.handled)
                            val expectedAt = now + 10 * LetterPolicy.MINUTE
                            assertEquals(TaskPhase.QUEUED, edited.phase)
                            assertEquals(expectedAt, edited.scheduled)
                            assertEquals(expectedAt, edited.due)
                            assertEquals(0L, edited.latestReportAt)
                            assertEquals(TaskEvent.RESUMED, edited.timeline.last().event)
                            assertEquals(now, edited.timeline.last().time)
                        }
                        else -> throw AssertionError("Round $round unsupported reminder action produced edit: $action")
                    }
                    else -> throw AssertionError("Round $round non-editable kind produced edit: $kind")
                }
            }

            val remaining = try {
                task.remainingForCheck(now)
            } catch (t: Throwable) {
                failRound(round, "AgentTaskState.remainingForCheck", t)
            }
            val inWindow = (now - task.checklistCheckAt) in 0..(30 * LetterPolicy.MINUTE)
            val remainingGuard = task.phase != TaskPhase.DONE || task.kind != TaskKind.CHECKLIST ||
                task.repeatDays != 0 || task.handled || task.offline ||
                task.checklistCheckAt <= 0L || !inWindow
            val expectedRemaining = if (remainingGuard) emptyList()
            else pending.filterIndexed { index, _ -> index !in task.checked }
            assertEquals("Round $round remainingForCheck mismatch", expectedRemaining, remaining)

            val letters = List(rnd.nextInt(0, 9)) {
                val id = listOf("", "a", "b", "c")[rnd.nextInt(4)]
                Letter(
                    text = randomText(rnd, 4),
                    time = rnd.nextLong(-1_000_000L, 5_000_000_000_000L),
                    taskId = id,
                    scheduledFor = listOf(0L, 1L, 5L)[rnd.nextInt(3)],
                    checklistCheck = rnd.nextInt(4) == 0,
                    thread = randomText(rnd, 2)
                )
            }
            val visible = try {
                letters.visibleReceipts()
            } catch (t: Throwable) {
                failRound(round, "visibleReceipts", t)
            }
            var cursor = 0
            for (line in visible) {
                while (cursor < letters.size && letters[cursor] != line) cursor++
                assertTrue("Round $round visibleReceipts changed order/added element", cursor < letters.size)
                cursor++
            }
            assertEquals(
                "Round $round guaranteed blank/checklist receipts were dropped",
                letters.count { it.taskId.isBlank() || it.checklistCheck },
                visible.count { it.taskId.isBlank() || it.checklistCheck }
            )
            assertEquals(
                "Round $round actual report receipts scheduledFor=0 were dropped",
                letters.count { it.taskId.isNotBlank() && !it.checklistCheck && it.scheduledFor == 0L },
                visible.count { it.taskId.isNotBlank() && !it.checklistCheck && it.scheduledFor == 0L }
            )
        }

        // Known boundary defects from extreme clock/version values.
        val defects = mutableListOf<String>()
        val nowMax = Long.MAX_VALUE - 1_000L
        val reminder = AgentTaskState(
            goal = "x", kind = TaskKind.REMINDER, scheduled = 1L, phase = TaskPhase.DONE, latestReportAt = 1L
        )
        val later = reminder.edited(ErrandAction.Later, nowMax)
        if (later == null || later.scheduled <= nowMax) {
            defects += "edited(Later, now=$nowMax) overflowed schedule to ${later?.scheduled} (phase=${later?.phase})"
        }
        val checklist = AgentTaskState(
            goal = "- a\n- b", kind = TaskKind.CHECKLIST, scheduled = 1L, phase = TaskPhase.DONE, latestReportAt = 1L
        )
        val checkLater = checklist.edited(ErrandAction.CheckLater, nowMax)
        if (checkLater == null || checkLater.checklistCheckAt <= nowMax) {
            defects += "edited(CheckLater, now=$nowMax) overflowed checklistCheckAt to ${checkLater?.checklistCheckAt}"
        }
        val remainingOverflow = checklist.copy(checklistCheckAt = Long.MAX_VALUE)
            .remainingForCheck(Long.MIN_VALUE)
        if (remainingOverflow.isNotEmpty()) {
            defects += "remainingForCheck(now=Long.MIN_VALUE, checklistCheckAt=Long.MAX_VALUE) returned $remainingOverflow"
        }
        val versionOverflow = checklist.copy(version = Long.MAX_VALUE).edited(ErrandAction.Toggle(0), 1_000L)
        if (versionOverflow != null && versionOverflow.version < 0L) {
            defects += "edited() overflowed version Long.MAX_VALUE -> ${versionOverflow.version}"
        }
        assertTrue("ErrandAction extreme boundary defects:\n" + defects.joinToString("\n"), defects.isEmpty())
    }

    @Test
    fun fuzzActivityFeedProjection() {
        val rnd = Random(0xF33D)
        val phases = TaskPhase.values().toList()
        val kinds = TaskKind.values().toList()
        val events = TaskEvent.values().toList()
        val stages = ThoughtStage.values().toList()
        repeat(300) { round ->
            val tasks = List(rnd.nextInt(0, 7)) { index ->
                AgentTaskState(
                    goal = randomText(rnd, 14),
                    kind = kinds[rnd.nextInt(kinds.size)],
                    scheduled = randomEpoch(rnd),
                    id = if (rnd.nextInt(15) == 0) "" else "task-$round-$index",
                    phase = phases[rnd.nextInt(phases.size)],
                    timeline = List(rnd.nextInt(0, 8)) {
                        TaskLog(randomEpoch(rnd), events[rnd.nextInt(events.size)])
                    },
                    watch = if (rnd.nextInt(5) == 0) {
                        SourceWatch(
                            citation = 1, days = 1, remaining = 1, due = 100L, expires = 200L,
                            changed = Evidence("title", "excerpt"), seen = rnd.nextBoolean()
                        )
                    } else null
                )
            }
            val thoughts = List(rnd.nextInt(0, 7)) { index ->
                val created = randomEpoch(rnd)
                Thought(
                    source = randomText(rnd, 3),
                    text = randomText(rnd, 12),
                    created = created,
                    due = randomEpoch(rnd),
                    id = "thought-$round-$index",
                    stage = stages[rnd.nextInt(stages.size)],
                    updated = randomEpoch(rnd)
                )
            }
            val box = Mailbox(tasks = tasks, thoughts = thoughts)
            val all = try {
                box.activities(decisions = false)
            } catch (t: Throwable) {
                failRound(round, "Mailbox.activities(false)", t)
            }
            val decisions = try {
                box.activities(decisions = true)
            } catch (t: Throwable) {
                failRound(round, "Mailbox.activities(true)", t)
            }
            val expectedAll = tasks.sumOf { if (it.timeline.isEmpty()) 1 else it.timeline.size } + thoughts.size
            assertEquals("Round $round full activity count", expectedAll, all.size)
            assertTrue(
                "Round $round full activity feed not sorted descending",
                all.zipWithNext().all { (left, right) -> left.time >= right.time }
            )
            assertTrue(
                "Round $round decision activity feed not sorted descending",
                decisions.zipWithNext().all { (left, right) -> left.time >= right.time }
            )
            val expectedDecisions = tasks.count { it.needsDecision } +
                thoughts.count { it.stage == ThoughtStage.WAITING || it.stage == ThoughtStage.INTERRUPTED }
            assertEquals("Round $round decision activity count", expectedDecisions, decisions.size)
            assertTrue("Round $round decisions must be a subset of all activities", all.containsAll(decisions))
            for (entry in decisions) {
                if (entry.stage != null) {
                    assertTrue(
                        "Round $round decision thought stage must be WAITING/INTERRUPTED",
                        entry.stage == ThoughtStage.WAITING || entry.stage == ThoughtStage.INTERRUPTED
                    )
                } else {
                    assertTrue(
                        "Round $round decision task entry must map to needsDecision task",
                        tasks.any { it.id == entry.id && it.needsDecision }
                    )
                }
            }
            assertTrue(
                "Round $round decision thoughts must remain included",
                thoughts.filter { it.stage == ThoughtStage.WAITING || it.stage == ThoughtStage.INTERRUPTED }
                    .all { thought -> decisions.any { it.id == thought.id && it.stage == thought.stage } }
            )
        }

        // Known boundary defect: take(100) can cut a surrogate pair in half.
        val defects = mutableListOf<String>()
        val emojiGoal = "a".repeat(99) + "😀"
        val task = AgentTaskState(goal = emojiGoal, kind = TaskKind.REMINDER, scheduled = 42L)
        val entry = Mailbox(tasks = listOf(task)).activities(decisions = false).single()
        if (entry.title.lastOrNull()?.isHighSurrogate() == true) {
            defects += "activities() title take(100) left dangling high surrogate: length=${entry.title.length}, last=U+${entry.title.last().code.toString(16)}"
        }
        assertTrue("ActivityFeed boundary defects:\n" + defects.joinToString("\n"), defects.isEmpty())
    }
}
