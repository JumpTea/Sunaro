// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.letters.AgentTaskState
import io.sunaro.app.core.letters.AppStep
import io.sunaro.app.core.letters.ArticleText
import io.sunaro.app.core.letters.CitationMatch
import io.sunaro.app.core.letters.DictationDraft
import io.sunaro.app.core.letters.DraftProtocol
import io.sunaro.app.core.letters.ErrandAction
import io.sunaro.app.core.letters.Letter
import io.sunaro.app.core.letters.Mailbox
import io.sunaro.app.core.letters.NimTool
import io.sunaro.app.core.letters.TaskKind
import io.sunaro.app.core.letters.TaskPhase
import io.sunaro.app.core.letters.activities
import io.sunaro.app.core.letters.calendarTitle
import io.sunaro.app.core.letters.checklistText
import io.sunaro.app.core.letters.edited
import io.sunaro.app.core.letters.remainingForCheck
import io.sunaro.app.core.letters.withReceipt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import kotlin.random.Random

private val C2_HIGH: Char = 0xD800.toChar()
private val C2_LOW: Char = 0xDC00.toChar()

private fun c2Fail(round: Int, operation: String, error: Throwable): Nothing =
    throw AssertionError("Round $round: $operation threw ${error::class.java.name}: ${error.message}", error)

private fun c2WellFormed(text: String): Boolean {
    var i = 0
    while (i < text.length) {
        val c = text[i]
        when {
            c.isHighSurrogate() -> {
                if (i + 1 >= text.length || !text[i + 1].isLowSurrogate()) return false
                i += 2
            }
            c.isLowSurrogate() -> return false
            else -> i++
        }
    }
    return true
}

private fun c2ValidDictation(text: String): Boolean =
    text.isNotBlank() &&
        text.none { it.isISOControl() && it !in "\t\n\r" } &&
        runCatching { text.encodeToByteArray(throwOnInvalidSequence = true) }.isSuccess

private inline fun c2Timed(label: String, budgetMs: Long, block: () -> Unit) {
    val started = System.nanoTime()
    block()
    val elapsedMs = (System.nanoTime() - started) / 1_000_000L
    assertTrue("$label exceeded ${budgetMs}ms budget: ${elapsedMs}ms", elapsedMs <= budgetMs)
}

private fun c2CodePoints(text: String): String =
    text.take(32).map { "U+%04X".format(it.code) }.joinToString(",")

/**
 * Cycle 1, C2Early_T14_CoreLetters_1_ReDoS_.
 * Focus: regex backtracking (ReDoS), overlong repeated strings, Unicode surrogate pairs,
 * RTL/bidi controls, NUL/C0/C1 control-byte boundaries.
 */
class Fuzz_C2Early_T14_CoreLetters_1_ReDoS__Test {

    @Test
    fun fuzzRegexBacktrackingBaitOnArticleCitationAndPhoneRegex() {
        val rnd = Random(0x01D00 + 0)

        val articleBait = listOf(
            "&", "&#", "&#x", "&#X", ";", "#", "x", "a", "0", "9", "F", "f",
            "&amp;", "&#0;", "&#x10FFFF;", "&#xD800;", "&#x110000;", "&#9999999;", "&#12345678;",
            "a".repeat(64), "0".repeat(96), "f".repeat(48), "&".repeat(80), "&#".repeat(64),
            "x".repeat(120), " ".repeat(80), "\u00A0".repeat(40)
        )
        repeat(360) { round ->
            val html = buildString {
                repeat(rnd.nextInt(1, 18)) {
                    when (rnd.nextInt(6)) {
                        0 -> append(articleBait[rnd.nextInt(articleBait.size)])
                        1 -> append(articleBait[rnd.nextInt(articleBait.size)].repeat(rnd.nextInt(2, 12)))
                        2 -> append('<').append(
                            listOf("p", "div", "script", "style", "a href=\"x\"", "!--")[rnd.nextInt(6)]
                        ).append('>')
                        3 -> append("a".repeat(rnd.nextInt(0, 400)))
                        4 -> append("&#").append("9".repeat(rnd.nextInt(1, 500))).append(';')
                        else -> append(articleBait[rnd.nextInt(articleBait.size)])
                    }
                }
            }
            try {
                ArticleText.extract(html)
            } catch (t: Throwable) {
                c2Fail(round, "ArticleText.extract(regex-bait length=${html.length})", t)
            }
        }

        val citationFragments = listOf(
            "", " ", "\t", ".", "..", "...", "....".repeat(20), "\"", "”", "’", "”\"",
            "!", "！！", "?", "。", "；", "\n", "\r\n", "[S1]", "[S2]", "[S0]",
            "[S999999999999999999999999]", "[S" + "1".repeat(80) + "]", "[S" + "1".repeat(80),
            "alpha", "beta", "study", "results", "2024", "1".repeat(80), "1.".repeat(40),
            "3.14." + "1".repeat(60), "研究", "表明", "中文句子", "材料",
            "一".repeat(120), "a".repeat(120)
        )
        repeat(340) { round ->
            val report = buildString {
                repeat(rnd.nextInt(1, 28)) {
                    val fragment = citationFragments[rnd.nextInt(citationFragments.size)]
                    if (length + fragment.length <= 8192) append(fragment)
                }
                if (length + 4 <= 8192 && rnd.nextInt(4) != 0) append("[S1]")
            }
            val excerpt = buildString {
                repeat(rnd.nextInt(1, 28)) {
                    val fragment = citationFragments[rnd.nextInt(citationFragments.size)]
                    if (length + fragment.length <= 4000) append(fragment)
                }
            }
            val id = rnd.nextInt(1, 7)
            val result = try {
                CitationMatch.find(report, id, excerpt)
            } catch (t: Throwable) {
                c2Fail(round, "CitationMatch.find(id=$id, report=${report.length}, excerpt=${excerpt.length})", t)
            }
            if (result != null) {
                assertTrue("Round $round citation result must be nonblank", result.isNotBlank())
                assertTrue("Round $round citation result must come from excerpt: [$result]", excerpt.contains(result))
                if (round % 7 == 0) {
                    assertEquals(
                        "Round $round citation result must be deterministic",
                        result,
                        CitationMatch.find(report, id, excerpt)
                    )
                }
            }
        }

        val phoneTargets = listOf(
            "", "+", "1", "123", "1".repeat(15), "1".repeat(16),
            "+123456789012345", "a".repeat(2000), "1".repeat(2000), "+" + "1".repeat(2000),
            "١٢٣٤٥٦٧٨٩", "\u200E123456", "123\u0000456", "123\u202E456", "１２３４５"
        )
        val texts = listOf(
            "", " ", "hi", "中文", "x".repeat(2000), "x".repeat(2001),
            "hello\u0000world", "line1\nline2", "\t\n\r"
        )
        val phoneRegex = Regex("""\+?[0-9]{3,15}""")
        val appStepStarted = System.nanoTime()
        repeat(320) { round ->
            val tool = listOf(NimTool.PHONE, NimTool.SMS, NimTool.SLACK, NimTool.CALENDAR)[rnd.nextInt(4)]
            val target = if (rnd.nextInt(3) == 0) {
                phoneTargets[rnd.nextInt(phoneTargets.size)]
            } else {
                buildString {
                    if (rnd.nextBoolean()) append('+')
                    repeat(rnd.nextInt(0, 40)) {
                        if (rnd.nextInt(7) == 0) append('a') else append(('0'.code + rnd.nextInt(10)).toChar())
                    }
                }
            }
            val step = AppStep(
                tool = tool,
                target = target,
                text = texts[rnd.nextInt(texts.size)],
                start = if (rnd.nextInt(6) == 0) rnd.nextLong(1L, Long.MAX_VALUE - 3_600_000L) else null,
                mailVersion = if (rnd.nextInt(12) == 0) "v".repeat(44) else null
            )
            val valid = try {
                step.valid()
            } catch (t: Throwable) {
                c2Fail(round, "AppStep.valid(tool=$tool, target.length=${target.length})", t)
            }
            if (valid) {
                assertTrue("Round $round valid step exceeded text limit", step.text.length <= 2000)
                when (tool) {
                    NimTool.PHONE -> {
                        assertTrue("Round $round PHONE text must be empty", step.text.isEmpty())
                        assertTrue("Round $round PHONE target must match regex", phoneRegex.matches(target))
                    }
                    NimTool.SMS -> {
                        assertTrue("Round $round SMS text must be nonblank", step.text.isNotBlank())
                        assertTrue("Round $round SMS target must match regex", phoneRegex.matches(target))
                    }
                    NimTool.SLACK, NimTool.CALENDAR -> {
                        assertTrue("Round $round Slack/Calendar target must be empty", target.isEmpty())
                        assertTrue("Round $round Slack/Calendar text must be nonblank", step.text.isNotBlank())
                    }
                    else -> throw AssertionError("Round $round unexpected valid tool $tool")
                }
            }
        }
        val appStepMs = (System.nanoTime() - appStepStarted) / 1_000_000L
        assertTrue("AppStep phone regex loop exceeded 5000ms budget: ${appStepMs}ms", appStepMs <= 5000L)

        c2Timed("ArticleText regex stress corpus", 5000L) {
            repeat(10) {
                ArticleText.extract("&#" + "9".repeat(100_000))
                ArticleText.extract("&" + "a".repeat(100_000))
                ArticleText.extract(("&#x" + "f".repeat(32)).repeat(2000))
            }
        }
        c2Timed("CitationMatch regex stress corpus", 5000L) {
            val report = "alpha beta [S2] ".repeat(400).take(8188) + "[S1]"
            val normalExcerpt = "alpha beta" + "。".repeat(3800) + "\"x"
            CitationMatch.find(report, 1, normalExcerpt)
            CitationMatch.find("alpha beta [S1]", 1, "alpha beta." + ".".repeat(3900) + "x")
            CitationMatch.find("研究 [S1]", 1, "研究".repeat(2000))
            CitationMatch.find("claim [S1]", 1, "\"." + "\"".repeat(3900) + "x")
        }
    }

    @Test
    fun fuzzOverlongRepeatedStringsAndExtractionLimits() {
        val rnd = Random(0x01D00 + 1)
        val suffixTokens = listOf("a", "中", "😀", "العربية", "\n", "<", ">", "&", "\u202E", "\t")

        repeat(360) { round ->
            val html = when (rnd.nextInt(8)) {
                0 -> "a".repeat(rnd.nextInt(200, 2500))
                1 -> "<svg>".repeat(rnd.nextInt(1, 75))
                2 -> "<script>x</script>".repeat(rnd.nextInt(1, 30))
                3 -> "<!--x-->".repeat(rnd.nextInt(1, 100))
                4 -> ("</script" + " ".repeat(rnd.nextInt(1, 10))).repeat(rnd.nextInt(1, 30))
                5 -> "<div title=\"" + "\"".repeat(rnd.nextInt(10, 300)) + ">x</div>"
                6 -> "&".repeat(rnd.nextInt(100, 2000))
                else -> buildString {
                    repeat(rnd.nextInt(1, 80)) {
                        if (length < 2400) append(suffixTokens[rnd.nextInt(suffixTokens.size)])
                    }
                }
            }
            val extraction = try {
                ArticleText.extract(html)
            } catch (t: Throwable) {
                c2Fail(round, "ArticleText.extract(long length=${html.length})", t)
            }
            assertTrue(
                "Round $round extracted text must not contain NUL",
                extraction.text.none { it == '\u0000' }
            )

            val titleInput = "\n".repeat(rnd.nextInt(0, 3)) +
                "t".repeat(rnd.nextInt(0, 500)) + "😀" + "z".repeat(rnd.nextInt(0, 300))
            val title = try {
                calendarTitle(titleInput)
            } catch (t: Throwable) {
                c2Fail(round, "calendarTitle(length=${titleInput.length})", t)
            }
            assertTrue("Round $round calendarTitle length=${title.length} exceeds 100", title.length <= 100)
            assertTrue("Round $round calendarTitle must stay well-formed", c2WellFormed(title))

            val body = buildString {
                repeat(rnd.nextInt(1, 260)) {
                    if (length < 900) append(suffixTokens[rnd.nextInt(suffixTokens.size)])
                }
            }
            val phase = if (rnd.nextBoolean()) TaskPhase.DONE else TaskPhase.QUEUED
            val task = AgentTaskState(
                goal = body,
                kind = TaskKind.REMINDER,
                scheduled = rnd.nextLong(),
                id = "id-$round",
                output = body,
                phase = phase
            )
            val box = Mailbox(messages = List(rnd.nextInt(0, 5)) { Letter("old", it.toLong(), taskId = "old$it") })
            val receipt = try {
                box.withReceipt(task, 123L + round)
            } catch (t: Throwable) {
                c2Fail(round, "Mailbox.withReceipt(body.length=${body.length})", t)
            }
            val last = receipt.messages.last()
            assertTrue("Round $round receipt text length=${last.text.length} exceeds 600", last.text.length <= 600)
            assertEquals(
                "Round $round receipt body truncation mismatch",
                body.take(600).dropLastWhile { it.isHighSurrogate() },
                last.text
            )
            assertEquals(123L + round, last.time)
            assertEquals(task.id, last.taskId)

            val goalLines = listOf(
                "- [ ] item", "[ ] task", "- item ", "✓ done", "[x] skip", "[X] caps",
                "", "  -  spaced", "[ ]", "- ", "[ ] " + "x".repeat(rnd.nextInt(0, 200))
            )
            val goal = buildString {
                repeat(rnd.nextInt(1, 40)) {
                    append(goalLines[rnd.nextInt(goalLines.size)])
                    append(if (rnd.nextBoolean()) '\n' else "\r\n")
                }
            }
            val pending = try {
                DraftProtocol.pendingItems(goal)
            } catch (t: Throwable) {
                c2Fail(round, "DraftProtocol.pendingItems(lines goal)", t)
            }
            assertEquals("Round $round pending items must be distinct", pending.size, pending.distinct().size)
            assertTrue(
                "Round $round pending item invariant broken: $pending",
                pending.all { it.isNotBlank() && !it.startsWith("[x]", true) && !it.startsWith("✓") }
            )
            val checklistTask = AgentTaskState(
                goal = goal, kind = TaskKind.CHECKLIST, scheduled = 0L, phase = TaskPhase.DONE
            )
            val rendered = checklistTask.checklistText()
            val renderedLines = if (rendered.isEmpty()) emptyList() else rendered.split('\n')
            assertEquals("Round $round checklist line count mismatch", pending.size, renderedLines.size)
            assertTrue(
                "Round $round checklist line prefix mismatch",
                renderedLines.all { it.startsWith("✓ ") || it.startsWith("□ ") }
            )

            val draft = DictationDraft("orig")
            assertTrue("Round $round dictation start", draft.start(31, true, true, true, false))
            val textLength = when (rnd.nextInt(7)) {
                0 -> 3998
                1 -> 3999
                2 -> 4000
                3 -> 4001
                4 -> 5000
                5 -> rnd.nextInt(0, 4200)
                else -> rnd.nextInt(0, 50)
            }
            val reviewedText = "x".repeat(textLength)
            val reviewed = try {
                draft.review(reviewedText)
            } catch (t: Throwable) {
                c2Fail(round, "DictationDraft.review(length=$textLength)", t)
            }
            if (textLength == 0 || textLength > 4000) {
                assertNull("Round $round review length=$textLength must be rejected", reviewed)
            } else {
                assertEquals("Round $round reviewed text mismatch", reviewedText, reviewed)
            }

            val proposalDraft = DictationDraft("orig")
            assertTrue(proposalDraft.start(31, true, true, true, false))
            assertEquals("orig", proposalDraft.review("orig"))
            val editedLength = when (rnd.nextInt(6)) {
                0 -> 594
                1 -> 595
                2 -> 596
                3 -> 4000
                4 -> 4001
                else -> rnd.nextInt(0, 700)
            }
            val edited = "x".repeat(editedLength)
            val proposed = try {
                proposalDraft.proposal("orig", edited)
            } catch (t: Throwable) {
                c2Fail(round, "DictationDraft.proposal(length=$editedLength)", t)
            }
            val expectedProposal = if (editedLength in 1..(600 - "orig\n".length)) "orig\n$edited" else null
            assertEquals("Round $round proposal mismatch at length=$editedLength", expectedProposal, proposed)
        }

        c2Timed("ArticleText long linear scan", 5000L) {
            val plain = "a".repeat(200_000)
            val extraction = ArticleText.extract(plain)
            assertEquals(200_000, extraction.text.length)
            val script = "<script>" + "</scriptX".repeat(20_000) + "</script>" + "b".repeat(5000)
            val afterScript = ArticleText.extract(script)
            assertFalse("Round raw scan should complete", afterScript.incomplete)
            assertEquals("b".repeat(5000), afterScript.text)
            assertTrue(ArticleText.extract("<svg>".repeat(70)).incomplete)
        }
    }

    @Test
    fun fuzzUnicodeSurrogatePairsAtTruncationEdges() {
        val rnd = Random(0x01D00 + 2)
        val emojis = listOf("😀", "🚀", "👨‍👩‍👧‍👦", "𠮷", "𝄞", "🏳️‍🌈")
        val cutoffs = listOf(0, 1, 2, 98, 99, 100, 101, 102, 598, 599, 600, 601, 3998, 3999, 4000, 4001)

        repeat(400) { round ->
            val pos = if (rnd.nextInt(3) == 0) cutoffs[rnd.nextInt(cutoffs.size)] else rnd.nextInt(0, 610)
            val emoji = emojis[rnd.nextInt(emojis.size)]
            val suffix = if (rnd.nextInt(4) == 0) {
                "中".repeat(rnd.nextInt(0, 40))
            } else {
                "z".repeat(rnd.nextInt(0, 12))
            }
            val clean = "a".repeat(pos) + emoji + suffix
            val malformed = rnd.nextInt(5) == 0
            val text = if (malformed) {
                val at = rnd.nextInt(0, clean.length + 1)
                val lone = if (rnd.nextBoolean()) C2_HIGH else C2_LOW
                clean.substring(0, at) + lone + clean.substring(at)
            } else {
                clean
            }
            val wellFormed = c2WellFormed(text)
            if (!malformed) assertTrue("Round $round constructed text must be valid UTF-16", wellFormed)

            val title = try {
                calendarTitle(text)
            } catch (t: Throwable) {
                c2Fail(round, "calendarTitle(surrogate round=$round)", t)
            }
            assertTrue("Round $round calendarTitle length=${title.length} exceeds 100", title.length <= 100)
            if (wellFormed) {
                assertTrue("Round $round calendarTitle split a surrogate pair", c2WellFormed(title))
                assertTrue("Round $round calendarTitle became blank", title.isNotBlank())
            }

            val task = AgentTaskState(goal = text, kind = TaskKind.REMINDER, scheduled = round.toLong())
            val feed = try {
                Mailbox(tasks = listOf(task)).activities(decisions = false)
            } catch (t: Throwable) {
                c2Fail(round, "Mailbox.activities(surrogate round=$round)", t)
            }
            val entryTitle = feed.single().title
            assertTrue("Round $round activity title exceeds 100", entryTitle.length <= 100)
            if (wellFormed) {
                assertTrue("Round $round activity title split a surrogate pair", c2WellFormed(entryTitle))
            }

            val receiptTask = AgentTaskState(
                goal = text,
                kind = TaskKind.REMINDER,
                scheduled = 1L,
                output = text,
                phase = TaskPhase.DONE
            )
            val receiptText = try {
                Mailbox().withReceipt(receiptTask, 1L).messages.last().text
            } catch (t: Throwable) {
                c2Fail(round, "Mailbox.withReceipt(surrogate round=$round)", t)
            }
            assertTrue("Round $round receipt length=${receiptText.length} exceeds 600", receiptText.length <= 600)
            if (wellFormed) {
                assertTrue("Round $round receipt split a surrogate pair", c2WellFormed(receiptText))
            }
            assertEquals(
                "Round $round receipt truncation mismatch",
                text.take(600).dropLastWhile { it.isHighSurrogate() },
                receiptText
            )

            val pendingItems = try {
                DraftProtocol.pendingItems(text)
            } catch (t: Throwable) {
                c2Fail(round, "DraftProtocol.pendingItems(surrogate round=$round)", t)
            }
            if (wellFormed) {
                assertTrue("Round $round pendingItems broke well-formed UTF-16", pendingItems.all { c2WellFormed(it) })
            }

            val reviewDraft = DictationDraft("orig")
            assertTrue(reviewDraft.start(31, true, true, true, false))
            val reviewed = try {
                reviewDraft.review(text)
            } catch (t: Throwable) {
                c2Fail(round, "DictationDraft.review(surrogate malformed=$malformed)", t)
            }
            if (malformed || text.length > 4000) {
                assertNull("Round $round malformed/oversized dictation must be rejected", reviewed)
            } else {
                assertEquals("Round $round valid dictation review mismatch", text, reviewed)
            }

            val proposalDraft = DictationDraft("orig")
            assertTrue(proposalDraft.start(31, true, true, true, false))
            assertEquals("orig", proposalDraft.review("orig"))
            val proposed = try {
                proposalDraft.proposal("orig", text)
            } catch (t: Throwable) {
                c2Fail(round, "DictationDraft.proposal(surrogate malformed=$malformed)", t)
            }
            if (malformed || text.length > 4000) {
                assertNull("Round $round malformed/oversized dictation proposal must be rejected", proposed)
            } else if (proposed != null) {
                assertTrue("Round $round proposal exceeds 600", proposed.length <= 600)
                assertTrue("Round $round proposal broke UTF-16", c2WellFormed(proposed))
                assertTrue("Round $round proposal must extend current", proposed.startsWith("orig"))
            }
        }

        val emojiAt100 = "a".repeat(99) + "😀"
        assertEquals("a".repeat(99), calendarTitle(emojiAt100))
        val emojiAt98 = "a".repeat(98) + "😀" + "b"
        assertEquals("a".repeat(98) + "😀", calendarTitle(emojiAt98))
        assertEquals("a".repeat(99), Mailbox(
            tasks = listOf(AgentTaskState(goal = emojiAt100, kind = TaskKind.REMINDER, scheduled = 1L))
        ).activities(false).single().title)

        val malformedCorpus = listOf(
            "a${C2_HIGH}b", "a${C2_LOW}b", "$C2_HIGH$C2_HIGH", "$C2_LOW$C2_HIGH", "😀".dropLast(1)
        )
        for (sample in malformedCorpus) {
            assertFalse("Malformed sample must be invalid UTF-16: $sample", c2WellFormed(sample))
            val draft = DictationDraft("orig")
            assertTrue(draft.start(31, true, true, true, false))
            assertNull("Malformed input must be rejected by review", draft.review(sample))
            val proposalDraft = DictationDraft("orig")
            assertTrue(proposalDraft.start(31, true, true, true, false))
            assertEquals("orig", proposalDraft.review("orig"))
            assertNull("Malformed input must be rejected by proposal", proposalDraft.proposal("orig", sample))
            val extracted = ArticleText.extract(sample).text
            val title = calendarTitle(sample)
            assertTrue("Raw malformed sample must not crash title", title.length <= 100)
            if (!c2WellFormed(extracted)) {
                // Recorded below as a boundary defect; only assert stability here.
                assertTrue(extracted.isNotEmpty() || extracted.isEmpty())
            }
        }

        val defects = mutableListOf<String>()
        val lone = ArticleText.extract("a${C2_HIGH}b${C2_LOW}c").text
        if (!c2WellFormed(lone)) {
            defects += "ArticleText.kt:63/110 preserves unpaired surrogate in inert text: " +
                "input=\"a\\uD800b\\uDC00c\" output=${c2CodePoints(lone)}"
        }
        val loneLow = calendarTitle("a${C2_LOW}")
        if (!c2WellFormed(loneLow)) {
            defects += "CalendarMatch.kt:23-24 calendarTitle preserves unpaired low surrogate: " +
                "input=\"a\\uDC00\" output=${c2CodePoints(loneLow)}"
        }
        assertTrue("Unicode surrogate boundary defects:\n" + defects.joinToString("\n"), defects.isEmpty())
    }

    @Test
    fun fuzzRtlBidiAndNulControlBytes() {
        val rnd = Random(0x01D00 + 3)
        val bidi = listOf(
            "\u202A", "\u202B", "\u202C", "\u202D", "\u202E",
            "\u2066", "\u2067", "\u2068", "\u2069", "\u200E", "\u200F", "\u061C"
        )
        val controls = listOf(
            "\u0000", "\u0001", "\u0007", "\u0008", "\u000B", "\u000C",
            "\u001B", "\u001F", "\u007F", "\u0080", "\u0085", "\u009F"
        )
        val pieces = listOf(
            "hello", "中文", "العربية", "עברית", "😀", "[S1]", "。", ".", "\n", "\t",
            "&#0;", "&#x85;", "&#x202E;", "[ ] item", "- item", "alpha", "beta"
        )
        val toxic = bidi + controls
        val rawControlChars = controls.map { it[0] }.toSet()

        repeat(380) { round ->
            val body = buildString {
                repeat(rnd.nextInt(1, 30)) {
                    if (length < 600) {
                        when (rnd.nextInt(5)) {
                            0 -> append(pieces[rnd.nextInt(pieces.size)])
                            1 -> append(toxic[rnd.nextInt(toxic.size)])
                            2 -> append(toxic[rnd.nextInt(toxic.size)].repeat(rnd.nextInt(1, 8)))
                            else -> append(pieces[rnd.nextInt(pieces.size)])
                        }
                    }
                }
            }

            val html = buildString {
                repeat(rnd.nextInt(1, 12)) {
                    if (length < 900) {
                        append(
                            listOf(
                                body, "<p>$body</p>", "<!--$body-->", "<a title=\"$body\">",
                                "&amp;", "&#0;", "&#x1F;", "&#x202E;"
                            )[rnd.nextInt(8)]
                        )
                    }
                }
            }
            val extraction = try {
                ArticleText.extract(html)
            } catch (t: Throwable) {
                c2Fail(round, "ArticleText.extract(control/bidi round=$round)", t)
            }
            if (html.none { it in rawControlChars }) {
                assertTrue(
                    "Round $round entity-sanitized extraction leaked ISO control: " +
                        c2CodePoints(extraction.text.filter { it.isISOControl() && it !in "\t\n\r" }),
                    extraction.text.none { it.isISOControl() && it !in "\t\n\r" }
                )
            }

            val report = "claim $body [S1]".take(8192)
            val excerpt = "$body $body $body".take(4000)
            val citation = try {
                CitationMatch.find(report, 1, excerpt)
            } catch (t: Throwable) {
                c2Fail(round, "CitationMatch.find(control/bidi round=$round)", t)
            }
            if (citation != null) {
                assertTrue("Round $round citation result must be nonblank", citation.isNotBlank())
                assertTrue("Round $round citation result must come from excerpt", excerpt.contains(citation))
            }

            val tool = listOf(NimTool.PHONE, NimTool.SMS, NimTool.SLACK, NimTool.CALENDAR)[rnd.nextInt(4)]
            val target = when (tool) {
                NimTool.PHONE, NimTool.SMS -> if (rnd.nextInt(3) == 0) {
                    listOf(
                        "123", "+123456789012345", "１２３４５", "١٢٣٤٥", "+", "1".repeat(16),
                        "123" + toxic[rnd.nextInt(toxic.size)]
                    )[rnd.nextInt(7)]
                } else {
                    buildString {
                        if (rnd.nextBoolean()) append('+')
                        repeat(rnd.nextInt(0, 30)) {
                            if (rnd.nextInt(6) == 0) append(toxic[rnd.nextInt(toxic.size)])
                            else append(('0'.code + rnd.nextInt(10)).toChar())
                        }
                    }
                }
                NimTool.SLACK, NimTool.CALENDAR -> listOf("", body.take(20), "bad")[rnd.nextInt(3)]
                else -> body.take(20)
            }
            val actionText = if (tool == NimTool.PHONE) "" else body
            val step = AppStep(
                tool = tool,
                target = target,
                text = actionText,
                start = if (tool == NimTool.CALENDAR && rnd.nextBoolean()) 1_700_000_000_000L else null
            )
            val valid = try {
                step.valid()
            } catch (t: Throwable) {
                c2Fail(round, "AppStep.valid(control/bidi tool=$tool)", t)
            }
            if (valid) {
                assertTrue("Round $round valid step text too long", actionText.length <= 2000)
                if (tool == NimTool.SLACK || tool == NimTool.CALENDAR) {
                    assertTrue("Round $round Slack/Calendar target must be empty", target.isEmpty())
                    assertTrue("Round $round Slack/Calendar text must be nonblank", actionText.isNotBlank())
                }
            }

            val items = try {
                DraftProtocol.pendingItems(body)
            } catch (t: Throwable) {
                c2Fail(round, "DraftProtocol.pendingItems(control/bidi round=$round)", t)
            }
            assertEquals("Round $round pending items must be distinct", items.size, items.distinct().size)
            assertTrue(
                "Round $round pending item invariant broken",
                items.all { it.isNotBlank() && !it.startsWith("[x]", true) && !it.startsWith("✓") }
            )
            try {
                DraftProtocol.decode("REVIEW\n$body", "prior")
            } catch (t: Throwable) {
                c2Fail(round, "DraftProtocol.decode(control/bidi round=$round)", t)
            }

            val draft = DictationDraft("orig")
            assertTrue(draft.start(31, true, true, true, false))
            val review = try {
                draft.review(body)
            } catch (t: Throwable) {
                c2Fail(round, "DictationDraft.review(control/bidi round=$round)", t)
            }
            val hasForbiddenControl = body.any { it.isISOControl() && it !in "\t\n\r" }
            if (hasForbiddenControl) {
                assertNull("Round $round dictation must reject ISO controls", review)
            } else if (review != null) {
                assertTrue("Round $round reviewed dictation is invalid", c2ValidDictation(review))
            }

            val goal = "$body\n- [ ] next"
            val task = AgentTaskState(
                goal = goal,
                kind = TaskKind.CHECKLIST,
                scheduled = 0L,
                phase = TaskPhase.DONE,
                output = "",
                latestReportAt = 1L
            )
            try {
                task.checklistText()
                task.edited(ErrandAction.Toggle(0), 10_000L)
                task.edited(ErrandAction.Toggle(1), 10_000L)
                task.remainingForCheck(10_000L)
                calendarTitle(body)
                Mailbox(tasks = listOf(task)).activities(decisions = false)
            } catch (t: Throwable) {
                c2Fail(round, "Errand/Activity/Calendar control/bidi round=$round", t)
            }
        }

        val defects = mutableListOf<String>()
        val rawNul = ArticleText.extract("safe\u0000text")
        if (rawNul.text.contains('\u0000')) {
            defects += "ArticleText.kt:63,110-111 raw NUL bypasses entity control filter: " +
                "input=\"safe\\u0000text\" output=${c2CodePoints(rawNul.text)}"
        }
        val rawC1 = ArticleText.extract("a\u0001b\u007Fc\u0085d\u009Fe")
        val leaked = rawC1.text.filter { it.isISOControl() && it !in "\t\n\r" }
        if (leaked.isNotEmpty()) {
            defects += "ArticleText.kt:63,110-111 raw C0/C1/DEL controls preserved: " +
                "input=\"a\\u0001b\\u007Fc\\u0085d\\u009Fe\" leaked=${c2CodePoints(leaked)}"
        }
        val entityControls = ArticleText.extract("a&#0;b&#x1;c&#x7F;d&#x85;e&#x9F;f")
        if (entityControls.text.any { it.isISOControl() && it !in "\t\n\r" }) {
            defects += "ArticleText.kt:20-21 entity sanitizer regression: " +
                c2CodePoints(entityControls.text)
        }
        val bidiEntity = ArticleText.extract("&#x202E;abc")
        if (bidiEntity.text.contains('\u202E')) {
            defects += "ArticleText.kt:20-22,63 allows bidi override in inert text: " +
                "input=\"&#x202E;abc\" output=${c2CodePoints(bidiEntity.text)}"
        }
        val smsNul = AppStep(NimTool.SMS, "123", "hello\u0000world").valid()
        if (smsNul) {
            defects += "AppSteps.kt:14-20 AppStep.valid accepts NUL in SMS text: " +
                "input=AppStep(SMS,\"123\",\"hello\\u0000world\").valid()==true"
        }
        val slackC1 = AppStep(NimTool.SLACK, "", "hello\u0085world\u202E").valid()
        if (slackC1) {
            defects += "AppSteps.kt:14-20 AppStep.valid accepts C1/bidi controls in Slack text: " +
                "input=AppStep(SLACK,\"\",\"hello\\u0085world\\u202E\").valid()==true"
        }
        val invisible = DictationDraft("orig")
        invisible.start(31, true, true, true, false)
        if (invisible.review("\u202E") != null) {
            defects += "DictationDraft.kt:16,37-39 accepts visually blank bidi-only text: " +
                "input=review(\"\\u202E\") returned non-null"
        }
        assertTrue("RTL/bidi and NUL/control boundary defects:\n" + defects.joinToString("\n"), defects.isEmpty())
    }

    @Test
    fun fuzzAgentTaskPendingAndErrandEditsWithToxicCorpus() {
        val rnd = Random(0x01D00 + 4)
        val phases = listOf(
            TaskPhase.DONE, TaskPhase.QUEUED, TaskPhase.REVIEW, TaskPhase.INTERRUPTED, TaskPhase.WAITING
        )
        val kinds = listOf(TaskKind.CHECKLIST, TaskKind.REMINDER, TaskKind.DRAFT)
        val toxic = listOf(
            "\u0000", "\u0001", "\u000B", "\u0085", "\u202E", "\u2066", "\u200F",
            C2_HIGH.toString(), C2_LOW.toString(), "😀", "中文", "\t", "\r\n", "  ",
            "- ", "[ ] ", "[x] ", "✓ ", "x".repeat(rnd.nextInt(1, 200))
        )
        val actions = listOf(
            ErrandAction.Done, ErrandAction.Undo, ErrandAction.Later,
            ErrandAction.CheckLater, ErrandAction.StopCheck,
            ErrandAction.Toggle(-1), ErrandAction.Toggle(0), ErrandAction.Toggle(1),
            ErrandAction.Toggle(2), ErrandAction.Toggle(Int.MAX_VALUE)
        )
        val extremeTimes = listOf(
            Long.MIN_VALUE, Long.MIN_VALUE + 1, -1L, 0L, 1L, 999L,
            Long.MAX_VALUE - 1_000L, Long.MAX_VALUE
        )
        val utc = ZoneId.of("UTC")

        repeat(320) { round ->
            val goal = buildString {
                repeat(rnd.nextInt(1, 14)) {
                    if (length < 1800) append(toxic[rnd.nextInt(toxic.size)])
                }
            }
            val items = try {
                DraftProtocol.pendingItems(goal)
            } catch (t: Throwable) {
                c2Fail(round, "DraftProtocol.pendingItems(toxic corpus)", t)
            }
            assertEquals("Round $round pending items must be distinct", items.size, items.distinct().size)
            assertTrue(
                "Round $round pending item invariant broken",
                items.all { it.isNotBlank() && !it.startsWith("[x]", true) && !it.startsWith("✓") }
            )

            val task = AgentTaskState(
                goal = goal,
                kind = kinds[rnd.nextInt(kinds.size)],
                scheduled = extremeTimes[rnd.nextInt(extremeTimes.size)],
                repeatDays = listOf(0, 0, 0, 1, 7, 2)[rnd.nextInt(6)],
                id = "t-$round",
                due = extremeTimes[rnd.nextInt(extremeTimes.size)],
                phase = if (rnd.nextInt(5) == 0) phases[rnd.nextInt(phases.size)] else TaskPhase.DONE,
                version = listOf(1L, 2L, Long.MAX_VALUE - 1, Long.MAX_VALUE)[rnd.nextInt(4)],
                output = buildString {
                    repeat(rnd.nextInt(0, 8)) {
                        if (length < 500) append(toxic[rnd.nextInt(toxic.size)])
                    }
                },
                latestReportAt = listOf(0L, 1L, 100L, -1L, Long.MAX_VALUE)[rnd.nextInt(5)],
                offline = rnd.nextInt(10) == 0,
                handled = rnd.nextBoolean(),
                checked = buildSet {
                    repeat(rnd.nextInt(0, 4)) { add(listOf(-1, 0, 1, 2, 99)[rnd.nextInt(5)]) }
                },
                checklistCheckAt = listOf(0L, 1L, 100L, Long.MAX_VALUE)[rnd.nextInt(4)]
            )

            val rendered = try {
                task.checklistText()
            } catch (t: Throwable) {
                c2Fail(round, "AgentTaskState.checklistText(toxic corpus)", t)
            }
            if (items.isEmpty()) {
                assertEquals("Round $round empty checklist must render empty", "", rendered)
            } else {
                val lines = rendered.split('\n')
                assertEquals("Round $round checklist line count mismatch", items.size, lines.size)
                assertTrue(
                    "Round $round checklist line prefix mismatch",
                    lines.all { it.startsWith("✓ ") || it.startsWith("□ ") }
                )
            }

            val decoded = try {
                DraftProtocol.decode("REVIEW\n$goal", "prior")
            } catch (t: Throwable) {
                c2Fail(round, "DraftProtocol.decode(toxic corpus)", t)
            }
            if (goal.trim().isEmpty()) {
                assertEquals("Round $round empty REVIEW body must interrupt", TaskPhase.INTERRUPTED, decoded.state)
                assertEquals("", decoded.text)
            } else {
                assertEquals("Round $round REVIEW body stage", TaskPhase.REVIEW, decoded.state)
                assertEquals("Round $round REVIEW body text", goal.trim(), decoded.text)
            }

            val now = extremeTimes[rnd.nextInt(extremeTimes.size)]
            val action = actions[rnd.nextInt(actions.size)]
            val edited = try {
                task.edited(action, now)
            } catch (t: Throwable) {
                c2Fail(round, "AgentTaskState.edited(action=$action, now=$now)", t)
            }
            if (task.version == Long.MAX_VALUE) {
                assertNull("Round $round Long.MAX_VALUE version must not be edited", edited)
            } else if (edited != null) {
                assertEquals("Round $round edited changed id", task.id, edited.id)
                assertEquals("Round $round edited changed kind", task.kind, edited.kind)
                assertEquals("Round $round edited must bump version", task.version + 1, edited.version)
                assertTrue("Round $round edited output too long for checklist", edited.output.length <= 4000)
            }

            val remaining = try {
                task.remainingForCheck(now)
            } catch (t: Throwable) {
                c2Fail(round, "AgentTaskState.remainingForCheck(now=$now)", t)
            }
            assertTrue("Round $round remainingForCheck returned blank item", remaining.all { it.isNotBlank() })

            val anchor = extremeTimes[rnd.nextInt(extremeTimes.size)]
            val nextNow = extremeTimes[rnd.nextInt(extremeTimes.size)]
            val days = if (rnd.nextBoolean()) 1 else 7
            val next = try {
                AgentTaskState.nextOccurrence(anchor, nextNow, days, utc)
            } catch (t: Throwable) {
                c2Fail(round, "nextOccurrence(anchor=$anchor, now=$nextNow, days=$days)", t)
            }
            if (nextNow < Long.MAX_VALUE) {
                assertTrue("Round $round nextOpen=$next must be after now=$nextNow", next > nextNow)
            } else {
                assertTrue("Round $round saturated nextOpen must be Long.MAX_VALUE", next >= nextNow)
            }
            if (next != Long.MAX_VALUE && (anchor >= 0) == (next >= 0)) {
                assertEquals(
                    "Round $round next occurrence alignment",
                    0L,
                    (next - anchor) % (days * 86_400_000L)
                )
            }

            val draft = DictationDraft("orig")
            assertTrue(draft.start(31, true, true, true, false))
            val reviewed = try {
                draft.review(goal)
            } catch (t: Throwable) {
                c2Fail(round, "DictationDraft.review(toxic corpus)", t)
            }
            if (reviewed != null) {
                assertTrue("Round $round reviewed dictation invalid", c2ValidDictation(reviewed))
                assertTrue("Round $round reviewed dictation exceeds 4000", reviewed.length <= 4000)
            }
        }
    }
}
