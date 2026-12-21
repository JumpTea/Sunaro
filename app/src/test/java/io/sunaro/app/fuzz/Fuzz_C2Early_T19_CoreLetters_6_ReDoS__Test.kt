// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.digest.InboxAccess
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSourceKind
import io.sunaro.app.core.letters.AgentTaskState
import io.sunaro.app.core.letters.ArticleAddress
import io.sunaro.app.core.letters.ChoiceKind
import io.sunaro.app.core.letters.DefaultAction
import io.sunaro.app.core.letters.Evidence
import io.sunaro.app.core.letters.LetterAccess
import io.sunaro.app.core.letters.LetterPolicy
import io.sunaro.app.core.letters.LocalDefault
import io.sunaro.app.core.letters.MailDelivery
import io.sunaro.app.core.letters.Mailbox
import io.sunaro.app.core.letters.MonitorCadence
import io.sunaro.app.core.letters.NimTool
import io.sunaro.app.core.letters.PageResearch
import io.sunaro.app.core.letters.ReportFormat
import io.sunaro.app.core.letters.RevisionSource
import io.sunaro.app.core.letters.ReviewedLinks
import io.sunaro.app.core.letters.ReviewedReport
import io.sunaro.app.core.letters.SharedProjectText
import io.sunaro.app.core.letters.SourceHints
import io.sunaro.app.core.letters.SourceWatch
import io.sunaro.app.core.letters.StepResult
import io.sunaro.app.core.letters.TaskBoard
import io.sunaro.app.core.letters.TaskEvent
import io.sunaro.app.core.letters.TaskExecutor
import io.sunaro.app.core.letters.TaskKind
import io.sunaro.app.core.letters.TaskLog
import io.sunaro.app.core.letters.TaskPhase
import io.sunaro.app.core.letters.ToolWorkflow
import io.sunaro.app.core.letters.accepts
import io.sunaro.app.core.letters.preference
import io.sunaro.app.core.letters.voicePreview
import io.sunaro.app.core.letters.watchableSources
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

private fun c2l6WellFormed(text: String): Boolean {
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

private fun c2l6StrictUtf8(text: String): Boolean =
    runCatching { text.encodeToByteArray(throwOnInvalidSequence = true) }.isSuccess

private fun c2l6HasForbiddenInvisible(text: String): Boolean {
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        val allowedLine = cp == '\n'.code || cp == '\r'.code || cp == '\t'.code
        if ((Character.isISOControl(cp) && !allowedLine) ||
            Character.getType(cp) == Character.FORMAT.toInt()) return true
        i += Character.charCount(cp)
    }
    return false
}

private fun c2l6ForbiddenCodePoints(text: String, allowLineWhitespace: Boolean = false): List<Int> {
    val out = mutableListOf<Int>()
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        val allowedLine = allowLineWhitespace && (cp == '\n'.code || cp == '\r'.code || cp == '\t'.code)
        if ((Character.isISOControl(cp) && !allowedLine) ||
            Character.getType(cp) == Character.FORMAT.toInt()) out += cp
        i += Character.charCount(cp)
    }
    return out
}

private fun c2l6Escaped(text: String, limit: Int = 120): String {
    val sb = StringBuilder()
    for (ch in text) {
        when {
            ch == '\n' -> sb.append("\\n")
            ch == '\r' -> sb.append("\\r")
            ch == '\t' -> sb.append("\\t")
            ch.isISOControl() || ch.category == CharCategory.FORMAT || ch.isSurrogate() ->
                sb.append("\\u%04X".format(ch.code))
            else -> sb.append(ch)
        }
        if (sb.length >= limit) {
            sb.append("...")
            break
        }
    }
    return sb.toString()
}

private fun c2l6Fail(round: Int, operation: String, error: Throwable): Nothing =
    throw AssertionError("Round $round: $operation threw ${error::class.java.name}: ${error.message}", error)

private fun c2l6Record(defects: MutableMap<String, String>, key: String, message: String) {
    if (key !in defects) defects[key] = message
}

private class C2L6Delivery : MailDelivery {
    override fun schedule(time: Long) {}
    override fun dismiss() {}
    override fun notifyUser() {}
}

private fun c2l6WikiEvidence(id: Long = 123L, revision: Long = 5L) =
    Evidence("Wiki", "Excerpt", "https://en.wikipedia.org/?curid=$id", revision = revision)

private fun c2l6ArxivEvidence(id: String = "2401.12345", version: Long = 2L) =
    Evidence("Paper", "Abstract", "https://arxiv.org/abs/${id}v$version")

/**
 * Cycle 1 / C2Early_T19_CoreLetters_6_ReDoS_.
 * Focus: regex backtracking (ReDoS), overlong repeated strings, Unicode surrogate pairs,
 * RTL/bidi format controls, NUL/C0/C1/DEL control-byte boundaries.
 *
 * Pure-JVM public/internal API only. No Android Framework types are constructed.
 */
class Fuzz_C2Early_T19_CoreLetters_6_ReDoS__Test {

    @Test(timeout = 30_000)
    fun fuzzReviewedReportPrepareRegexBacktracking() {
        val rnd = Random(0x01D00 + 0)
        val defects = linkedMapOf<String, String>()
        val pieces = listOf(
            "a", "b", "Z", "0", "9", ".", "-", "+", ":", "/", "://", "//", "www.", "mailto:",
            "http://", "https://", "a.".repeat(8), "www", "http", "https",
            "[S1]", "[s +2 ]", "[S" + "1".repeat(12), "[S", "]", " ", "\t", "\n",
            "claim", "研究", "结论", "😀"
        )
        repeat(420) { round ->
            val target = when (rnd.nextInt(20)) {
                0 -> rnd.nextInt(800, 1600)
                1, 2, 3 -> rnd.nextInt(250, 800)
                else -> rnd.nextInt(1, 260)
            }
            val output = buildString {
                append("claim ")
                while (length < target) {
                    val piece = pieces[rnd.nextInt(pieces.size)]
                    if (length + piece.length > 4200) break
                    append(piece)
                }
            }
            val task = AgentTaskState(
                goal = "g$round", kind = TaskKind.DRAFT, scheduled = 1L, id = "p$round",
                phase = TaskPhase.DONE, output = output, reviewed = true
            )
            val report = try {
                ReviewedReport.preview(task, null, "REF")
            } catch (t: Throwable) {
                c2l6Fail(round, "ReviewedReport.preview(output.length=${output.length})", t)
            }
            if (report != null) {
                assertTrue("Round $round report text must be nonblank", report.text.isNotBlank())
                if (round % 50 == 0 && output.length < 300) {
                    val again = ReviewedReport.preview(task, null, "REF")
                    assertEquals("Round $round preview must be deterministic", report.text, again?.text)
                }
            }
        }

        // Unbounded, unanchored scheme-star scanning on a near-match with no "://".
        val linkBait = "a".repeat(20_000)
        val baitTask = AgentTaskState(
            goal = "g", kind = TaskKind.DRAFT, scheduled = 1L, id = "link-bait",
            phase = TaskPhase.DONE, output = linkBait, reviewed = true
        )
        val started = System.nanoTime()
        val baitReport = ReviewedReport.preview(baitTask, null, "REF")
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        assertNotNull("link-bait preview must still return the inert text", baitReport)
        if (elapsedMs > 300L) {
            c2l6Record(
                defects, "review-link-redos",
                "ReviewedReport.kt:49,71 link.replace(task.output) exhibits quadratic backtracking: " +
                    "input=\"a\".repeat(20000) took ${elapsedMs}ms (budget 300ms); " +
                    "3x scale observed ~O(n^2)."
            )
        }

        // Offline receipt output is allowed up to 12,000 chars by OfflineTicket.plain.
        val receiptTask = AgentTaskState(
            goal = "g", kind = TaskKind.CHECKLIST, scheduled = 1L, id = "receipt-bait",
            phase = TaskPhase.DONE, output = "a".repeat(12_000), offline = true,
            timeline = listOf(TaskLog(1L, TaskEvent.READY), TaskLog(2L, TaskEvent.COMPLETED))
        )
        val receiptStarted = System.nanoTime()
        val receipt = ReviewedReport.receipt(receiptTask, null, "REF")
        val receiptMs = (System.nanoTime() - receiptStarted) / 1_000_000L
        assertNotNull("valid 12k offline receipt must remain readable", receipt)
        if (receiptMs > 500L) {
            c2l6Record(
                defects, "review-receipt-redos",
                "ReviewedReport.kt:49,71 quadratic link regex also affects valid max-size receipt: " +
                    "output=\"a\".repeat(12000) took ${receiptMs}ms (budget 500ms)."
            )
        }

        // Linear control corpus: citation regex + long non-letter digit/spacing runs must stay fast.
        val citationStarted = System.nanoTime()
        val citationOutputs = listOf(
            "[S" + " ".repeat(20_000),
            "[S" + "1".repeat(20_000),
            "[S" + " ".repeat(10_000) + "1".repeat(10_000) + "]",
            "1".repeat(20_000),
            "claim [S1] ".repeat(2_000)
        )
        for ((index, output) in citationOutputs.withIndex()) {
            val task = AgentTaskState(
                goal = "g", kind = TaskKind.DRAFT, scheduled = 1L, id = "cit-$index",
                phase = TaskPhase.DONE, output = output, reviewed = true
            )
            val report = try {
                ReviewedReport.preview(task, null, "REF")
            } catch (t: Throwable) {
                throw AssertionError("citation corpus[$index] threw ${t::class.java.name}: ${t.message}", t)
            }
            if (report != null) assertTrue("citation corpus[$index] must stay nonblank", report.text.isNotBlank())
        }
        val citationMs = (System.nanoTime() - citationStarted) / 1_000_000L
        if (citationMs > 2_000L) {
            c2l6Record(
                defects, "review-citation-slow",
                "ReviewedReport.kt:48 citation regex exceeded 2000ms on linear corpus: ${citationMs}ms."
            )
        }

        assertTrue(
            "ReviewedReport regex/ReDoS boundary defects:\n" + defects.values.joinToString("\n"),
            defects.isEmpty()
        )
    }

    @Test(timeout = 30_000)
    fun fuzzReviewedReportSurrogateAndInvisibleControlExcerpts() {
        val rnd = Random(0x01D00 + 1)
        val defects = linkedMapOf<String, String>()
        val pieces = listOf(
            "claim ", "alpha ", "中文", "。", " ", "\n", "\t",
            "😀", "𠮷", "👨‍👩‍👧‍👦",
            "\uD800", "\uDC00", "\uD83D", "\uDE00",
            "\u202E", "\u202A", "\u2066", "\u2069", "\u200F", "\u200E", "\u061C",
            "\u0000", "\u0001", "\u0007", "\u000B", "\u000C", "\u001B", "\u007F", "\u0085", "\u009F",
            "[S1]", "https://example.com/a", "www.example.com/x"
        )
        repeat(420) { round ->
            val output = buildString {
                append("claim ")
                repeat(rnd.nextInt(1, 28)) {
                    if (length < 1200) append(pieces[rnd.nextInt(pieces.size)])
                }
            }
            val task = AgentTaskState(
                goal = "g$round", kind = TaskKind.DRAFT, scheduled = 1L, id = "e$round",
                phase = TaskPhase.DONE, output = output, reviewed = true
            )
            val report = try {
                ReviewedReport.preview(task, null, "REF")
            } catch (t: Throwable) {
                c2l6Fail(round, "ReviewedReport.preview(round=$round)", t)
            }
            if (report == null) return@repeat
            val text = report.text
            assertTrue("Round $round report text must be nonblank", text.isNotBlank())
            if (c2l6HasForbiddenInvisible(text)) {
                c2l6Record(
                    defects, "report-prepare-controls",
                    "ReviewedReport.kt:70-75 prepare preserves invisible controls/FORMAT from output: " +
                        "input=${c2l6Escaped(output)}"
                )
            }
            if (!c2l6StrictUtf8(text) || !c2l6WellFormed(text)) {
                c2l6Record(
                    defects, "report-prepare-surrogate",
                    "ReviewedReport.kt:70-75 prepare preserves malformed UTF-16 surrogate from output: " +
                        "input=${c2l6Escaped(output)}"
                )
            }
            val starts = intArrayOf(
                0, text.length, -1, text.length + 1, Int.MIN_VALUE, Int.MAX_VALUE,
                rnd.nextInt(-2, text.length + 3)
            )
            val ends = intArrayOf(
                0, text.length, -1, text.length + 1, Int.MIN_VALUE, Int.MAX_VALUE,
                rnd.nextInt(-2, text.length + 3)
            )
            repeat(3) {
                val start = starts[rnd.nextInt(starts.size)]
                val end = ends[rnd.nextInt(ends.size)]
                val excerpt = try {
                    report.excerpt(start, end, "标签$round")
                } catch (t: Throwable) {
                    c2l6Fail(round, "ReviewedReport.excerpt($start,$end,text.length=${text.length})", t)
                }
                if (excerpt != null) {
                    assertTrue(
                        "Round $round accepted out-of-range excerpt $start..$end/${text.length}",
                        start in 0 until text.length && end in (start + 1)..text.length && end - start <= 4000
                    )
                    assertTrue("Round $round excerpt must be valid Evidence", excerpt.valid)
                    assertEquals(
                        "Round $round excerpt must equal trimmed slice",
                        text.substring(start, end).trim(), excerpt.excerpt
                    )
                    if (!c2l6StrictUtf8(excerpt.excerpt) || !c2l6WellFormed(excerpt.excerpt)) {
                        c2l6Record(
                            defects, "excerpt-internal-surrogate",
                            "ReviewedReport.kt:41-44 accepts an excerpt containing an internal lone surrogate: " +
                                "range=$start..$end source=${c2l6Escaped(text)}"
                        )
                    }
                    if (c2l6HasForbiddenInvisible(excerpt.excerpt)) {
                        c2l6Record(
                            defects, "excerpt-controls",
                            "ReviewedReport.kt:41-44 returns Evidence with NUL/C1/bidi FORMAT: " +
                                "range=$start..$end excerpt=${c2l6Escaped(excerpt.excerpt)}"
                        )
                    }
                }
            }
        }

        // Deterministic: a malformed lone high surrogate in the middle is accepted.
        val malformed = "aa\uD800bb"
        val malformedTask = AgentTaskState(
            goal = "g", kind = TaskKind.DRAFT, scheduled = 1L, id = "lone",
            phase = TaskPhase.DONE, output = malformed, reviewed = true
        )
        val malformedReport = ReviewedReport.preview(malformedTask, null, "REF")
        assertNotNull("malformed preview still yields a report", malformedReport)
        val malformedValue = malformedReport!!
        val leaked = malformedValue.excerpt(0, malformedValue.text.length, "L")
        if (leaked != null && (!c2l6StrictUtf8(leaked.excerpt) || !c2l6WellFormed(leaked.excerpt))) {
            c2l6Record(
                defects, "excerpt-lone-high",
                "ReviewedReport.kt:41-44 excerpt(0,5,\"L\") on \"aa\\uD800bb\" returns valid Evidence " +
                    "with lone high surrogate (strict encode fails): excerpt=${c2l6Escaped(leaked.excerpt)}"
            )
        }

        // Deterministic: NUL / bidi controls survive prepare and excerpt.
        val control = "claim \u0000\u202E safe [S1]"
        val controlTask = AgentTaskState(
            goal = "g", kind = TaskKind.DRAFT, scheduled = 1L, id = "ctrl",
            phase = TaskPhase.DONE, output = control, reviewed = true
        )
        val controlReport = ReviewedReport.preview(controlTask, null, "REF")!!
        val controlExcerpt = controlReport.excerpt(0, controlReport.text.length, "L")
        if (c2l6HasForbiddenInvisible(controlReport.text) ||
            controlExcerpt?.let { c2l6HasForbiddenInvisible(it.excerpt) } == true
        ) {
            c2l6Record(
                defects, "excerpt-control-deterministic",
                "ReviewedReport.kt:70-75 + :41-44 keep U+0000/U+202E into report/Evidence: " +
                    "text=${c2l6Escaped(controlReport.text)}"
            )
        }

        // Well-formed surrogate pair boundaries must never split when slicing.
        val pairOutput = "a".repeat(10) + "😀" + "b".repeat(10)
        val pairTask = AgentTaskState(
            goal = "g", kind = TaskKind.DRAFT, scheduled = 1L, id = "pair",
            phase = TaskPhase.DONE, output = pairOutput, reviewed = true
        )
        val pairReport = ReviewedReport.preview(pairTask, null, "REF")!!
        val pairText = pairReport.text
        for (start in 0 until pairText.length) {
            for (end in (start + 1)..pairText.length) {
                val selected = pairReport.excerpt(start, end, "L") ?: continue
                assertTrue(
                    "well-formed slice $start..$end split surrogate pair",
                    c2l6StrictUtf8(selected.excerpt) && c2l6WellFormed(selected.excerpt)
                )
            }
        }

        assertTrue(
            "ReviewedReport surrogate/control defects:\n" + defects.values.joinToString("\n"),
            defects.isEmpty()
        )
    }

    @Test(timeout = 30_000)
    fun fuzzReviewedLinksRevisionSourceAndWatchRegexBoundaries() {
        val rnd = Random(0x01D00 + 2)
        val defects = linkedMapOf<String, String>()
        val urlAtoms = listOf(
            "https://en.wikipedia.org/?curid=123",
            "https://zh.wikipedia.org/?curid=1",
            "https://en.wikipedia.org/?curid=0",
            "https://en.wikipedia.org/?curid=" + "9".repeat(30),
            "https://arxiv.org/abs/2401.12345v2",
            "https://arxiv.org/abs/2401.12345v999999999",
            "https://arxiv.org/abs/2401.12345v0",
            "https://arxiv.org/abs/hep-th/9901001v1",
            "https://arxiv.org/abs/" + "a".repeat(80) + "v1",
            "https://example.com/a",
            "https://a.b/c",
            "https://good-site.org/page",
            "https://good-site.org/delete",
            "https://example.com/%2e%2e/x",
            "https://example.com/a\\b",
            "https://example.com/x?y=1",
            "https://example.com/x#f",
            java.net.URI("https", "user:pass", "example.com", -1, "/", null, null).toASCIIString(),
            "https://" + "a".repeat(40) + ".com/",
            "https://" + "a".repeat(300) + ".com/x",
            "https://example.com/" + "a".repeat(200),
            "https://example.com/\u0000",
            "https://example.com/\u202E",
            "https://example.com/\uD800",
            "https://example.com/😀",
            "http://example.com/a", "ftp://a.b/c", "www.example.com", "mailto:a@b.c",
            "not-a-url", "https://", "://", "\u0000", "\u202E", "\uD800", "\uDC00", "😀"
        )
        repeat(400) { round ->
            val oversized = rnd.nextInt(40) == 0
            val input = if (oversized) {
                "a".repeat(ReviewedLinks.MAX_INPUT + 1 + rnd.nextInt(0, 50))
            } else {
                buildString {
                    val count = rnd.nextInt(0, 22)
                    repeat(count) {
                        if (length < ReviewedLinks.MAX_INPUT - 700) {
                            append(urlAtoms[rnd.nextInt(urlAtoms.size)])
                            append(if (rnd.nextBoolean()) ' ' else '\n')
                        }
                    }
                }
            }
            val parsed = try {
                ReviewedLinks.parse(input)
            } catch (t: Throwable) {
                c2l6Fail(round, "ReviewedLinks.parse(length=${input.length})", t)
            }
            if (input.length > ReviewedLinks.MAX_INPUT) {
                assertNull("Round $round oversized ReviewedLinks must be rejected", parsed)
                return@repeat
            }
            assertNotNull("Round $round bounded ReviewedLinks must return object", parsed)
            val links = parsed!!
            assertTrue("Round $round candidates > 12", links.candidates.size <= 12)
            assertTrue("Round $round omitted < 0", links.omitted >= 0)
            links.candidates.forEach { site ->
                val canonical = site.url.toString()
                assertEquals(canonical, ArticleAddress.parse(canonical)?.url?.toString())
                assertTrue("Round $round unsafe seed leaked", PageResearch.safeSeed(site))
                if (!c2l6StrictUtf8(canonical) || c2l6HasForbiddenInvisible(canonical)) {
                    c2l6Record(
                        defects, "links-unsafe-url",
                        "ReviewedLinks.parse/ArticleAddress.parse admitted non-strict/control URL: " +
                            c2l6Escaped(canonical)
                    )
                }
            }

            // RevisionSource regex boundaries with malformed revisions and URLs.
            val url = when (rnd.nextInt(5)) {
                0 -> urlAtoms[rnd.nextInt(urlAtoms.size)]
                1 -> "https://en.wikipedia.org/?curid=" + "1".repeat(rnd.nextInt(1, 30))
                2 -> "https://arxiv.org/abs/" + "a".repeat(rnd.nextInt(0, 90)) + "v" +
                    "9".repeat(rnd.nextInt(1, 15))
                3 -> "https://arxiv.org/abs/2401.12345v" + rnd.nextInt(0, 10)
                else -> links.candidates.firstOrNull()?.url?.toString() ?: urlAtoms[rnd.nextInt(urlAtoms.size)]
            }
            val revision = listOf(0L, 1L, 2L, Long.MIN_VALUE, -1L, Long.MAX_VALUE, rnd.nextLong())[rnd.nextInt(7)]
            val evidence = Evidence(
                title = "Title $round", excerpt = "Excerpt $round", url = url,
                revision = revision, article = rnd.nextInt(10) == 0
            )
            val source = try {
                RevisionSource.from(evidence)
            } catch (t: Throwable) {
                c2l6Fail(round, "RevisionSource.from(url=${c2l6Escaped(url)})", t)
            }
            if (source != null) {
                assertTrue("Round $round source requires valid Evidence", evidence.valid)
                assertFalse("Round $round article cannot become revision source", evidence.article)
                assertTrue("Round $round source version must be positive", source.version > 0L)
                assertTrue(source.host in setOf("arxiv.org", "en.wikipedia.org", "zh.wikipedia.org"))
                val endpoint = try {
                    source.endpoint()
                } catch (t: Throwable) {
                    c2l6Fail(round, "RevisionSource.endpoint(host=${source.host})", t)
                }
                assertTrue("Round $round endpoint must start https", endpoint.startsWith("https://"))
                assertTrue("Round $round endpoint must be strict UTF-8", c2l6StrictUtf8(endpoint))
                assertFalse("Round $round endpoint leaked invisible control", c2l6HasForbiddenInvisible(endpoint))
                assertTrue("Round $round source must accept its own evidence", source.accepts(evidence))
                assertTrue("Round $round sameSource reflexive", source.sameSource(source))
            }

            // SourceWatch state + timestamp extremes.
            val witness = Evidence("W", "E", "https://en.wikipedia.org/?curid=1", revision = rnd.nextLong(-5L, 500L))
            val baseSource = RevisionSource.from(
                Evidence("W", "E", "https://en.wikipedia.org/?curid=1", revision = 1L)
            )!!
            val days = listOf(1, 7, 0, -1, Int.MIN_VALUE, Int.MAX_VALUE)[rnd.nextInt(6)]
            val watch = SourceWatch(
                citation = rnd.nextInt(-2, 4), days = days, remaining = rnd.nextInt(-2, 5),
                due = listOf(0L, 1L, Long.MIN_VALUE, Long.MAX_VALUE, rnd.nextLong())[rnd.nextInt(5)],
                expires = rnd.nextLong(), checking = rnd.nextBoolean(),
                changed = if (rnd.nextBoolean()) evidence else null, seen = rnd.nextBoolean(),
                lastChecked = rnd.nextLong(), previous = mapOf(1 to witness, 2 to evidence)
            )
            assertTrue("Round $round watch invariant", watch.active == (watch.waiting || watch.checking))
            assertEquals("Round $round needsReview invariant", watch.changed != null && !watch.seen, watch.needsReview)
            val sources = buildMap<Int, RevisionSource> {
                put(1, baseSource)
                if (source != null) put(2, source)
            }
            val updates = try {
                watch.readUpdates(sources)
            } catch (t: Throwable) {
                c2l6Fail(round, "SourceWatch.readUpdates(round=$round)", t)
            }
            updates.forEach { (citation, item) ->
                assertTrue("Round $round update must be accepted by its source",
                    sources[citation]?.accepts(item) == true)
            }
            val baseline = try {
                watch.baseline(baseSource)
            } catch (t: Throwable) {
                c2l6Fail(round, "SourceWatch.baseline(round=$round)", t)
            }
            assertTrue(baseline.sameSource(baseSource))
            assertTrue(baseline.version >= baseSource.version)

            // Watchable sources binding on every 4th round.
            if (round % 4 == 0) {
                val items = listOf(c2l6WikiEvidence(123L, 5L))
                val output = "Claim [S1] [S0] [S99] [S-1]"
                val task = AgentTaskState(
                    goal = "g", kind = TaskKind.DRAFT, scheduled = 1L, id = "w$round",
                    phase = TaskPhase.DONE, output = output, versions = listOf(output),
                    versionSourceCounts = listOf(1), evidence = items, reviewed = true
                )
                val map = try {
                    task.watchableSources()
                } catch (t: Throwable) {
                    c2l6Fail(round, "watchableSources(round=$round)", t)
                }
                assertTrue(map.keys.all { it == 1 })
                val expected = RevisionSource.from(items[0])
                map[1]?.let { assertTrue(it.sameSource(expected!!)) }
            }
        }

        // Watch.next extreme clocks must never throw; normal clocks must be strictly future.
        val normalNow = 1_700_000_000_000L + rnd.nextLong(-2_000_000_000L, 2_000_000_000L)
        repeat(100) { round ->
            val now = when (rnd.nextInt(7)) {
                0 -> Long.MAX_VALUE
                1 -> Long.MIN_VALUE
                2 -> Long.MAX_VALUE - rnd.nextInt(0, 5)
                3 -> Long.MIN_VALUE + rnd.nextInt(0, 5)
                4 -> 0L
                5 -> -1L
                else -> normalNow + rnd.nextLong(-3 * 86_400_000L, 3 * 86_400_000L)
            }
            val days = listOf(1, 7)[rnd.nextInt(2)]
            val next = try {
                SourceWatch.next(now, days)
            } catch (t: Throwable) {
                c2l6Record(
                    defects, "watch-next-throws",
                    "SourceWatch.kt:42-51 next(now=$now, days=$days) threw " +
                        "${t::class.java.name}: ${t.message}"
                )
                return@repeat
            }
            if (now in -10_000_000_000_000L..10_000_000_000_000L) {
                assertTrue("Round $round SourceWatch.next($now,$days)=$next must be in future", next > now)
            }
        }

        // RevisionSource / Evidence URL regex linear stress.
        val hugeUrls = listOf(
            Evidence("T", "E", "https://en.wikipedia.org/?curid=" + "1".repeat(30_000), revision = 1L),
            Evidence("T", "E", "https://en.wikipedia.org/?curid=" + "9".repeat(30_000) + "x", revision = 1L),
            Evidence("T", "E", "https://arxiv.org/abs/" + "a".repeat(30_000)),
            Evidence("T", "E", "https://" + "b".repeat(30_000)),
            Evidence("T", "E", "https://example.com/" + "c".repeat(30_000))
        )
        val started = System.nanoTime()
        for ((index, item) in hugeUrls.withIndex()) {
            val result = try {
                RevisionSource.from(item)
            } catch (t: Throwable) {
                throw AssertionError("hugeUrl[$index] threw ${t::class.java.name}: ${t.message}", t)
            }
            if (result != null) {
                assertTrue(result.host in setOf("arxiv.org", "en.wikipedia.org", "zh.wikipedia.org"))
            }
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        if (elapsedMs > 1_000L) {
            c2l6Record(
                defects, "revision-source-redos",
                "RevisionSource.kt:33-44 / Evidence.publicLink exceeded 1000ms on 30k URLs: ${elapsedMs}ms"
            )
        }

        for (concealed in listOf("https://example.com/a\uD834\uDD73b", "https://example.com/a\uDB40\uDC01b")) {
            val parsed = ReviewedLinks.parse(concealed)
            val admittedPath = parsed?.candidates?.joinToString("|") { it.url.pathSegments.joinToString("/") }
            if (!admittedPath.isNullOrEmpty() && c2l6HasForbiddenInvisible(admittedPath)) {
                c2l6Record(
                    defects, "links-supplementary-format",
                    "ReviewedLinks.kt:24 admits URL whose path contains supplementary-plane FORMAT " +
                        "(ReviewedLinks -> ArticleAddress/PublicArticle.kt:33,50 Char-based check): " +
                        "input=${c2l6Escaped(concealed)} path=${c2l6Escaped(admittedPath)}"
                )
            }
        }

        // Supplementary-plane FORMAT characters bypass Char-based ArticleAddress category checks.
        for (raw in listOf("https://example.com/a\uD834\uDD73b", "https://example.com/a\uDB40\uDC01b")) {
            val links = ReviewedLinks.parse(raw)
            val path = links?.candidates?.joinToString("|") { it.url.pathSegments.joinToString("/") }.orEmpty()
            val bad = c2l6ForbiddenCodePoints(path)
            if (links?.candidates?.isNotEmpty() == true && bad.isNotEmpty()) {
                c2l6Record(
                    defects, "links-supplementary-format",
                    "ReviewedLinks.kt:24 -> PublicArticle.kt:33,50 accepted supplementary-plane FORMAT in URL path: " +
                        "raw=${c2l6Escaped(raw)} decodedPath=${c2l6Escaped(path)} " +
                        bad.joinToString { "U+%04X".format(it) }
                )
            }
        }

        assertTrue(
            "ReviewedLinks/RevisionSource/SourceWatch defects:\n" + defects.values.joinToString("\n"),
            defects.isEmpty()
        )
    }

    @Test(timeout = 30_000)
    fun fuzzSharedProjectTextConcealedUnicodeAndLongRepeats() {
        val rnd = Random(0x01D00 + 3)
        val defects = linkedMapOf<String, String>()
        val pieces = listOf(
            "a", "Z", "0", " ", "\n", "\r", "\t", "\u00A0",
            "\u0000", "\u0001", "\u0007", "\u000B", "\u000C", "\u001B", "\u001F",
            "\u007F", "\u0080", "\u0085", "\u009F",
            "\u202E", "\u202A", "\u202D", "\u2066", "\u2067", "\u2069", "\u200E", "\u200F", "\u061C",
            "\u200B", "\u200C", "\u200D", "\uFEFF",
            "\uD834\uDD73", "\uDB40\uDC01",
            "😀", "🚀", "👨‍👩‍👧‍👦", "𠮷", "\uD800", "\uDC00", "\uD83D", "\uDE00",
            "中文", "漢字", "العربية", "עברית", "https://example.com/a", "<script>", "../"
        )
        val boundaryLengths = intArrayOf(
            0, 1, 2, 3, 99, 100, 101, 3998, 3999, 4000, 4001,
            11998, 11999, 12000, 12001, 13000
        )
        repeat(450) { round ->
            val targetLength = when (rnd.nextInt(10)) {
                0, 1 -> boundaryLengths[rnd.nextInt(boundaryLengths.size)]
                2 -> rnd.nextInt(3980, 4020)
                else -> rnd.nextInt(0, 260)
            }
            val text = buildString {
                while (length < targetLength) {
                    val piece = pieces[rnd.nextInt(pieces.size)]
                    if (length + piece.length > targetLength) break
                    append(piece)
                }
            }
            val singleSend = rnd.nextBoolean()
            val type = listOf(null, "text/plain", "TEXT/PLAIN", "text/html", "text/plain; charset=utf-8", "")[rnd.nextInt(6)]
            val hasAttachment = rnd.nextBoolean()
            val clipCount = listOf(-1, 0, 1, 2, Int.MIN_VALUE, Int.MAX_VALUE, rnd.nextInt(-3, 5))[rnd.nextInt(7)]
            val clipText = listOf(text, null, text + "x", "")[rnd.nextInt(4)]
            val accepted = try {
                SharedProjectText.accept(singleSend, type, text, hasAttachment, clipCount, clipText)
            } catch (t: Throwable) {
                c2l6Fail(round, "SharedProjectText.accept(length=${text.length})", t)
            }
            val envelopeOk = singleSend && type.equals("text/plain", true) && !hasAttachment &&
                clipCount in 0..1 && (clipCount != 1 || clipText == text)
            val validText = text.length in 1..SharedProjectText.MAX_INPUT && text.isNotBlank() &&
                !c2l6HasForbiddenInvisible(text) && c2l6StrictUtf8(text)
            if (!envelopeOk) {
                assertNull("Round $round invalid envelope must reject", accepted)
            } else if (!validText) {
                if (accepted != null) {
                    c2l6Record(
                        defects, "shared-accept-unsafe",
                        "Round $round SharedProjectText.kt:15-28 accept admitted invalid text: " +
                            "input=${c2l6Escaped(text)}"
                    )
                }
            } else {
                assertEquals("Round $round valid text must pass through", text, accepted)
            }
            if (accepted != null) {
                assertTrue("Round $round accepted length", accepted.length in 1..SharedProjectText.MAX_INPUT)
                assertTrue("Round $round accepted blank", accepted.isNotBlank())
                if (c2l6HasForbiddenInvisible(accepted) || !c2l6StrictUtf8(accepted) || !c2l6WellFormed(accepted)) {
                    c2l6Record(
                        defects, "shared-accept-content",
                        "Round $round SharedProjectText.kt:26-28 accepted invisible/malformed text: " +
                            c2l6Escaped(accepted)
                    )
                }
            }

            val starts = intArrayOf(
                0, text.length, -1, text.length + 1, Int.MIN_VALUE, Int.MAX_VALUE,
                rnd.nextInt(-3, text.length + 4)
            )
            val ends = intArrayOf(
                0, text.length, -1, text.length + 1, Int.MIN_VALUE, Int.MAX_VALUE,
                rnd.nextInt(-3, text.length + 4)
            )
            val start = starts[rnd.nextInt(starts.size)]
            val end = ends[rnd.nextInt(ends.size)]
            val excerpt = try {
                SharedProjectText.excerpt(text, start, end)
            } catch (t: Throwable) {
                c2l6Fail(round, "SharedProjectText.excerpt(length=${text.length},$start,$end)", t)
            }
            if (text.length > SharedProjectText.MAX_INPUT) {
                assertNull("Round $round oversized source must reject excerpt", excerpt)
            }
            if (excerpt != null) {
                assertTrue("Round $round excerpt range $start..$end/${text.length}",
                    start in 0..text.length && end in start..text.length)
                val raw = if (start == end) text else text.substring(start, end)
                assertEquals("Round $round excerpt trim mismatch", raw.trim(), excerpt)
                assertTrue("Round $round excerpt > 4000", excerpt.length <= 4000)
                assertTrue("Round $round excerpt blank", excerpt.isNotBlank())
                if (c2l6HasForbiddenInvisible(excerpt) || !c2l6StrictUtf8(excerpt) || !c2l6WellFormed(excerpt)) {
                    c2l6Record(
                        defects, "shared-excerpt-content",
                        "Round $round SharedProjectText.kt:20-28 excerpt admitted invisible/malformed text: " +
                            c2l6Escaped(excerpt)
                    )
                }
            }
        }

        // Deterministic boundary checks at exact limits and surrogate splits.
        assertNull(SharedProjectText.accept(true, "text/plain", "a".repeat(12_001), false, 0, null))
        assertEquals("a".repeat(12_000), SharedProjectText.accept(true, "text/plain", "a".repeat(12_000), false, 0, null))
        assertNull(SharedProjectText.accept(true, "text/plain", "a\uD800b", false, 0, null))
        assertNull(SharedProjectText.accept(true, "text/plain", "a\uDC00b", false, 0, null))
        assertNull(SharedProjectText.accept(true, "text/plain", "\u202E", false, 0, null))
        assertNull(SharedProjectText.accept(true, "text/plain", "a\u0000b", false, 0, null))
        assertNull(SharedProjectText.accept(true, "text/plain", "a\u0085b", false, 0, null))
        assertNull(SharedProjectText.excerpt("ab\uD83D\uDE00cd", 3, 5))
        assertNull(SharedProjectText.excerpt("ab\uD83D\uDE00cd", 2, 3))
        assertNull(SharedProjectText.excerpt("a".repeat(12_001), 0, 1))
        for (concealed in listOf("a\uD834\uDD73b", "\uDB40\uDC01")) {
            val admitted = SharedProjectText.accept(true, "text/plain", concealed, false, 0, null)
            if (admitted != null) {
                c2l6Record(
                    defects, "shared-supplementary-format",
                    "SharedProjectText.kt:26-28 valid() Char-based FORMAT check bypassed by supplementary " +
                        "FORMAT code point: input=${c2l6Escaped(concealed)} admitted=${c2l6Escaped(admitted)}"
                )
            }
            val cut = SharedProjectText.excerpt(concealed, 0, concealed.length)
            if (cut != null) {
                c2l6Record(
                    defects, "shared-excerpt-supplementary-format",
                    "SharedProjectText.kt:20-28 excerpt() admits supplementary FORMAT code point: " +
                        "input=${c2l6Escaped(concealed)} excerpt=${c2l6Escaped(cut)}"
                )
            }
        }
        val pair = "a".repeat(10) + "😀" + "b".repeat(10)
        for (start in 0..pair.length) {
            for (end in start..pair.length) {
                val selected = SharedProjectText.excerpt(pair, start, end) ?: continue
                assertTrue(
                    "well-formed slice $start..$end split surrogate pair",
                    c2l6StrictUtf8(selected) && c2l6WellFormed(selected)
                )
            }
        }

        // Supplementary-plane FORMAT characters (surrogate pairs) bypass Char-based category checks.
        for (raw in listOf("安全\uD834\uDD73文本", "a\uDB40\uDC01b", "\uD834\uDD73")) {
            val accepted = SharedProjectText.accept(true, "text/plain", raw, false, 0, null)
            if (accepted != null) {
                c2l6Record(
                    defects, "shared-supplementary-format",
                    "SharedProjectText.kt:26-28 valid accepted supplementary-plane FORMAT via surrogate pair: " +
                        "input=${c2l6Escaped(raw)} bad=" +
                        c2l6ForbiddenCodePoints(raw).joinToString { "U+%04X".format(it) }
                )
            }
            val excerpt = SharedProjectText.excerpt(raw, 0, raw.length)
            if (excerpt != null) {
                c2l6Record(
                    defects, "shared-supplementary-format-excerpt",
                    "SharedProjectText.kt:20-28 excerpt returned supplementary-plane FORMAT text: " +
                        "input=${c2l6Escaped(raw)}"
                )
            }
        }

        assertTrue(
            "SharedProjectText boundary defects:\n" + defects.values.joinToString("\n"),
            defects.isEmpty()
        )
    }

    @Test(timeout = 30_000)
    fun fuzzSourceHintsAndVoicePreviewControlBoundaries() {
        val rnd = Random(0x01D00 + 4)
        val defects = linkedMapOf<String, String>()
        val toxicPieces = listOf(
            "hello", "report", "中文", "记得提交报告", "😀", "𠮷", "👨‍👩‍👧‍👦",
            "\u0000", "\u0001", "\u0007", "\u000B", "\u001B", "\u001F", "\u007F", "\u0080", "\u0085", "\u009F",
            "\u202E", "\u202A", "\u2066", "\u2067", "\u2069", "\u200E", "\u200F", "\u061C",
            "\u200B", "\u200D", "\uFEFF", "\uD800", "\uDC00", "\r\n", "\n", "\t", "  ",
            "[ ] item", "a".repeat(80), "😀".repeat(8)
        )
        repeat(420) { round ->
            val text = buildString {
                repeat(rnd.nextInt(1, 24)) {
                    if (length < 800) append(toxicPieces[rnd.nextInt(toxicPieces.size)])
                }
            }
            val preview = try {
                voicePreview(text)
            } catch (t: Throwable) {
                c2l6Fail(round, "voicePreview(length=${text.length})", t)
            }
            assertTrue("Round $round voice preview must have <=3 lines", preview.lines().size <= 3)
            assertTrue("Round $round voice preview line too long",
                preview.lines().all { it.length <= 360 })
            if (preview.isNotEmpty()) {
                if (c2l6HasForbiddenInvisible(preview)) {
                    c2l6Record(
                        defects, "voice-invisible",
                        "SourceHints.kt:11-16 voicePreview preserves NUL/C1/bidi FORMAT: " +
                            "input=${c2l6Escaped(text)} output=${c2l6Escaped(preview)}"
                    )
                }
                if (!c2l6StrictUtf8(preview) || !c2l6WellFormed(preview)) {
                    c2l6Record(
                        defects, "voice-surrogate",
                        "SourceHints.kt:11-16 voicePreview preserves lone surrogate: " +
                            "input=${c2l6Escaped(text)} output=${c2l6Escaped(preview)}"
                    )
                }
            }

            val sourcePkg = "pkg$round"
            val item = InfoItem(
                id = "i$round", kind = InfoSourceKind.NOTIFICATION, sourcePkg = sourcePkg,
                sourceLabel = if (rnd.nextBoolean()) "App" else text.take(30),
                title = text.take(80),
                body = if (rnd.nextBoolean()) text.take(120) else "请提交报告",
                timestamp = rnd.nextLong(-1_000_000_000_000L, 1_000_000_000_000L),
                handled = rnd.nextBoolean()
            )
            val query = when (rnd.nextInt(6)) {
                0 -> ""
                1 -> "   "
                2 -> "待办"
                3 -> "会议"
                4 -> text.take(40)
                else -> "a".repeat(rnd.nextInt(1, 200))
            }
            val matched = try {
                SourceHints.matches(item, query)
            } catch (t: Throwable) {
                c2l6Fail(round, "SourceHints.matches(round=$round)", t)
            }
            val term = query.trim()
            if (term.isEmpty() || (item.sourceLabel + item.title + item.body).contains(term, true)) {
                assertTrue("Round $round literal substring query must match", matched)
            }

            val expected = if (rnd.nextBoolean()) mapOf("pkg" to 1L) else emptyMap()
            val box = Mailbox(
                sourceHints = expected,
                paused = rnd.nextInt(12) == 0,
                grants = if (rnd.nextInt(10) == 0) emptySet() else setOf(NimTool.MEMORY.name),
                grantEnds = mapOf(NimTool.MEMORY.name to Long.MAX_VALUE)
            )
            val selected = buildSet {
                repeat(rnd.nextInt(0, 5)) {
                    add(
                        listOf(
                            "pkg", "k$round", "tok\u0000", "tok\u202E", "tok\uD800",
                            "tok\uDC00", "a".repeat(256), "", "😀pkg"
                        )[rnd.nextInt(9)]
                    )
                }
            }
            val now = rnd.nextLong(-1000L, 100_000L)
            val updated = try {
                SourceHints.update(box, expected, selected, now)
            } catch (t: Throwable) {
                c2l6Fail(round, "SourceHints.update(selected=$selected)", t)
            }
            val shouldAccept = expected == box.sourceHints && selected.size <= 32 &&
                selected.none { it.isBlank() || it.length > 255 } &&
                selected.none { c2l6HasForbiddenInvisible(it) || !c2l6StrictUtf8(it) || !c2l6WellFormed(it) } &&
                (selected.isEmpty() || (box.permits(NimTool.MEMORY, now) && !box.paused))
            if (!shouldAccept) {
                assertNull("Round $round invalid sourceHints update must reject", updated)
            } else {
                assertNotNull("Round $round valid sourceHints update must return mailbox", updated)
                assertEquals(selected, updated!!.sourceHints.keys)
                if (updated.sourceHints.keys.any { c2l6HasForbiddenInvisible(it) || !c2l6StrictUtf8(it) || !c2l6WellFormed(it) }) {
                    c2l6Record(
                        defects, "hints-update-keys",
                        "SourceHints.kt:25-27 update accepts control/bidi/lone-surrogate source ids: " +
                            "keys=${selected.filter { c2l6HasForbiddenInvisible(it) || !c2l6StrictUtf8(it) }.map { c2l6Escaped(it) }}"
                    )
                }
            }

            if (round % 4 == 0) {
                val digestNow = 1_700_000_000_000L + rnd.nextLong(0, 1_000_000)
                val digestItem = InfoItem(
                    id = "d$round", kind = InfoSourceKind.NOTIFICATION, sourcePkg = "pkg",
                    sourceLabel = "App",
                    title = listOf("记得提交报告", "会议改到十点", "普通通知", "请提交文档")[rnd.nextInt(4)],
                    body = listOf("请提交", "明天下午三点", "已经完成", "正文")[rnd.nextInt(4)],
                    timestamp = digestNow - rnd.nextLong(0, 20 * 3_600_000L),
                    handled = rnd.nextBoolean()
                )
                val digestBox = Mailbox(
                    sourceHints = mapOf("pkg" to digestNow - 2 * 86_400_000L),
                    grants = setOf(NimTool.MEMORY.name),
                    grantEnds = mapOf(NimTool.MEMORY.name to Long.MAX_VALUE),
                    paused = rnd.nextInt(10) == 0
                )
                val digest = try {
                    SourceHints.digest(
                        digestBox, listOf(digestItem), InboxAccess(notifications = true), digestNow, query
                    )
                } catch (t: Throwable) {
                    c2l6Fail(round, "SourceHints.digest(round=$round)", t)
                }
                if (digest != null) {
                    assertTrue(digest.tasks >= 0 && digest.meetings >= 0 &&
                        digest.changes >= 0 && digest.sharedTimes >= 0)
                    assertTrue(digest.tasks + digest.meetings + digest.changes in 0..1)
                }
            }
        }

        // InfoItem.normalizedThreadKey (COUNT_SUFFIX_REGEX) runs before NoticePrivacy length checks in digest.
        fun digestMs(n: Int): Double {
            val item = InfoItem(
                id = "bench-$n", kind = InfoSourceKind.NOTIFICATION, sourcePkg = "pkg",
                sourceLabel = "App", title = " ".repeat(n) + "x", body = "body", timestamp = 100L
            )
            val benchBox = Mailbox(
                sourceHints = mapOf("pkg" to 0L),
                grants = setOf(NimTool.MEMORY.name),
                grantEnds = mapOf(NimTool.MEMORY.name to Long.MAX_VALUE)
            )
            val times = (0 until 2).map {
                val t0 = System.nanoTime()
                SourceHints.digest(benchBox, listOf(item), InboxAccess(notifications = true), 1000L)
                (System.nanoTime() - t0) / 1_000_000.0
            }
            return times.minOrNull() ?: Double.MAX_VALUE
        }
        digestMs(1000)
        val threadSmall = digestMs(5000)
        val threadLarge = digestMs(20000)
        if (threadLarge > threadSmall * 6.0 + 30.0) {
            c2l6Record(
                defects, "hints-threadkey-redos",
                "SourceHints.kt:37,65 -> InfoModels.kt:36,41 COUNT_SUFFIX_REGEX quadratic on leading whitespace: " +
                    "title=' '.repeat(5000) ${"%.1f".format(threadSmall)}ms, " +
                    "' '.repeat(20000) ${"%.1f".format(threadLarge)}ms"
            )
        }

        val deterministicBox = Mailbox(
            grants = setOf(NimTool.MEMORY.name),
            grantEnds = mapOf(NimTool.MEMORY.name to Long.MAX_VALUE)
        )
        val toxicKeys = setOf("pkg\u0000", "pkg\u202E", "pkg\uD800", "pkg\uDC00")
        val deterministicUpdate = SourceHints.update(deterministicBox, emptyMap(), toxicKeys, 1000L)
        if (deterministicUpdate != null) {
            c2l6Record(
                defects, "hints-update-deterministic",
                "SourceHints.kt:25-27 update accepts source ids with NUL/bidi/lone surrogate: " +
                    "keys=${toxicKeys.map { c2l6Escaped(it) }}"
            )
        }
        val deterministicPreview = voicePreview("hello\u0000world\u202E\uD800tail")
        if (deterministicPreview.isNotEmpty() &&
            (c2l6HasForbiddenInvisible(deterministicPreview) || !c2l6StrictUtf8(deterministicPreview))
        ) {
            c2l6Record(
                defects, "voice-preview-deterministic",
                "SourceHints.kt:11-16 voicePreview(\"hello\\u0000world\\u202E\\uD800tail\") returns " +
                    "control/bidi/malformed text: ${c2l6Escaped(deterministicPreview)}"
            )
        }
        val invisibleOnly = voicePreview("\u202E")
        if (invisibleOnly.isNotEmpty()) {
            c2l6Record(
                defects, "voice-invisible-only",
                "SourceHints.kt:11-16 voicePreview(\"\\u202E\") returns visually blank bidi override: " +
                    c2l6Escaped(invisibleOnly)
            )
        }

        assertTrue(
            "SourceHints/voicePreview defects:\n" + defects.values.joinToString("\n"),
            defects.isEmpty()
        )
    }

    @Test(timeout = 30_000)
    fun fuzzTaskBoardAndToolDefaultsToxicBoundaries() = runTest {
        val rnd = Random(0x01D00 + 5)
        val defects = linkedMapOf<String, String>()
        var box = Mailbox()
        val now = 1_767_261_600_000L
        var access = LetterAccess(
            shape = 1, since = 1L, destination = "dest", cloudSince = 100L,
            notify = true, limit = 3, uncapped = false, reflectSince = 1L,
            independentChat = true, initiativeLevel = 2, useConnectedModel = true
        )
        val board = TaskBoard(
            lock = Mutex(), load = { box }, save = { box = it; true }, delivery = C2L6Delivery(),
            clock = { now }, permissions = { access }, destination = { "dest" },
            executor = TaskExecutor { _ -> StepResult(TaskPhase.DONE, "ok") }, label = { "L$it" }
        )
        val toxicTexts = listOf(
            "plain", "do\u0000it", "do\u202Eit", "x\uD800y", "x\uDC00y",
            "a".repeat(800), "a".repeat(801), "   ", "😀" + "a".repeat(798),
            "\u2066bidi", "line1\nline2", "http://example.com/a"
        )
        repeat(360) { round ->
            // TaskBoard.update(EDITED) on a cloud task: instructions flow into model prompt.
            val instruction = toxicTexts[rnd.nextInt(toxicTexts.size)] +
                if (rnd.nextInt(4) == 0) "z".repeat(rnd.nextInt(0, 20)) else ""
            val task = AgentTaskState(
                goal = "goal $round", kind = TaskKind.DRAFT, scheduled = 1000L,
                id = "u$round", phase = TaskPhase.REVIEW, version = 1L,
                output = "out", maxSteps = 3, destination = "dest", approvedAt = 100L
            )
            access = LetterAccess(
                shape = 1, since = 1L, destination = "dest", cloudSince = 100L,
                notify = true, limit = 3, uncapped = false, reflectSince = 1L,
                independentChat = true, initiativeLevel = 2, useConnectedModel = true
            )
            box = Mailbox(tasks = listOf(task))
            val accepted = try {
                board.update(task, TaskEvent.EDITED, instruction, expected = access)
            } catch (t: Throwable) {
                c2l6Fail(round, "TaskBoard.update(EDITED, instruction=${c2l6Escaped(instruction)})", t)
            }
            if (accepted) {
                val saved = box.tasks.singleOrNull { it.id == task.id }
                assertNotNull("Round $round accepted update must persist task", saved)
                assertEquals("Round $round update must bump version", task.version + 1, saved!!.version)
                assertEquals("Round $round update phase", TaskPhase.QUEUED, saved.phase)
                assertEquals(instruction.trim().take(800), saved.instructions)
                if (c2l6HasForbiddenInvisible(saved.instructions) || !c2l6StrictUtf8(saved.instructions)) {
                    c2l6Record(
                        defects, "taskboard-instruction",
                        "TaskBoard.kt:245-246,273 update(EDITED) accepts NUL/C1/bidi/lone-surrogate " +
                            "instruction: ${c2l6Escaped(saved.instructions)}"
                    )
                }
            } else if (box.tasks != listOf(task)) {
                throw AssertionError("Round $round rejected update mutated mailbox")
            }

            // Non-cloud reminder creation accepts arbitrary goal text despite other validators.
            if (round % 5 == 0) {
                val goal = toxicTexts[rnd.nextInt(toxicTexts.size)]
                val newTask = AgentTaskState(
                    goal = goal, kind = TaskKind.REMINDER, scheduled = 1000L,
                    id = "c$round", phase = TaskPhase.QUEUED, version = 1L, maxSteps = 3
                )
                box = Mailbox()
                val created = try {
                    board.create(newTask)
                } catch (t: Throwable) {
                    c2l6Fail(round, "TaskBoard.create(goal=${c2l6Escaped(goal)})", t)
                }
                if (created) {
                    val saved = box.tasks.singleOrNull { it.id == newTask.id }
                    assertNotNull("Round $round created task must persist", saved)
                    if (c2l6HasForbiddenInvisible(saved!!.goal) || !c2l6StrictUtf8(saved.goal)) {
                        c2l6Record(
                            defects, "taskboard-goal",
                            "TaskBoard.kt:128 create accepts NUL/C1/bidi/lone-surrogate goal: " +
                                c2l6Escaped(saved.goal)
                        )
                    }
                } else if (box.tasks.isNotEmpty()) {
                    throw AssertionError("Round $round rejected create mutated mailbox")
                }
            }

            // ToolDefaults boundaries: extreme ints, malformed sample lists, all actions.
            val extremeValues = listOf(Int.MIN_VALUE, -1, 0, 1, 2, 3, 4, 5, 6, Int.MAX_VALUE, rnd.nextInt(-5, 8))
            fun pick(): Int = extremeValues[rnd.nextInt(extremeValues.size)]
            val sampleCount = listOf(0, 1, 2, 3, 4, 10)[rnd.nextInt(6)]
            val samples = List(sampleCount) { pick() }
            val current = LocalDefault(
                samples = samples,
                selected = if (rnd.nextBoolean()) pick() else null,
                previous = if (rnd.nextBoolean()) pick() else null
            )
            val expectedSuggestion = current.samples.firstOrNull()?.takeIf { v ->
                current.samples.size == 3 && current.samples.all { it == v } && v != current.selected
            }
            assertEquals("Round $round LocalDefault.suggestion contract", expectedSuggestion, current.suggestion)
            val observedValue = pick()
            val observed = try {
                current.observe(observedValue)
            } catch (t: Throwable) {
                c2l6Fail(round, "LocalDefault.observe(value=$observedValue)", t)
            }
            assertTrue("Round $round observed samples > 3", observed.samples.size <= 3)
            if (current.suggestion != null) {
                if (current.suggestion == observedValue) {
                    assertEquals("Round $round suggestion accept must keep state", current, observed)
                } else {
                    assertEquals("Round $round suggestion reject must reset samples",
                        current.copy(samples = listOf(observedValue)), observed)
                }
            } else {
                val updated = current.samples + observedValue
                val expectedSamples = if (updated.size >= 3 && updated.distinct().size != 1) emptyList()
                else updated.takeLast(3)
                assertEquals("Round $round observe transition", current.copy(samples = expectedSamples), observed)
            }

            val kind = ChoiceKind.entries[rnd.nextInt(ChoiceKind.entries.size)]
            val learning = rnd.nextBoolean()
            val defaults = if (rnd.nextBoolean()) mapOf(kind to current) else emptyMap()
            val workflow = ToolWorkflow(defaults = defaults, learning = learning)
            val action = DefaultAction.entries[rnd.nextInt(DefaultAction.entries.size)]
            val maybeValue = if (rnd.nextInt(5) == 0) null else pick()
            val preferred = try {
                workflow.preference(kind, action, maybeValue)
            } catch (t: Throwable) {
                c2l6Fail(round, "ToolWorkflow.preference(kind=$kind, action=$action, value=$maybeValue)", t)
            }
            val base = defaults[kind] ?: LocalDefault()
            when (action) {
                DefaultAction.OBSERVE -> {
                    if (learning && maybeValue != null && kind.accepts(maybeValue)) {
                        assertNotNull("Round $round OBSERVE must return workflow", preferred)
                        assertEquals(base.observe(maybeValue), preferred!!.defaults[kind])
                    } else {
                        assertNull("Round $round denied OBSERVE must return null", preferred)
                    }
                }
                DefaultAction.ACCEPT -> {
                    if (learning && maybeValue != null && kind.accepts(maybeValue) &&
                        base.suggestion == maybeValue
                    ) {
                        assertNotNull("Round $round ACCEPT must return workflow", preferred)
                        assertEquals(
                            LocalDefault(selected = maybeValue, previous = base.selected),
                            preferred!!.defaults[kind]
                        )
                    } else {
                        assertNull("Round $round denied ACCEPT must return null", preferred)
                    }
                }
                DefaultAction.REJECT -> {
                    assertNotNull("Round $round REJECT must return workflow", preferred)
                    val changed = preferred!!.defaults[kind]!!
                    assertTrue("Round $round REJECT must clear samples", changed.samples.isEmpty())
                    assertEquals(base.selected, changed.selected)
                    assertEquals(base.previous, changed.previous)
                }
                DefaultAction.ROLLBACK -> {
                    assertNotNull("Round $round ROLLBACK must return workflow", preferred)
                    assertEquals(
                        LocalDefault(selected = base.previous),
                        preferred!!.defaults[kind]
                    )
                }
            }
            val probe = pick()
            when (kind) {
                ChoiceKind.FORMAT -> assertEquals(
                    "Round $round FORMAT accepts($probe)",
                    probe in 0 until ReportFormat.entries.size, kind.accepts(probe)
                )
                ChoiceKind.DEPTH -> assertEquals(
                    "Round $round DEPTH accepts($probe)",
                    probe in 1..6, kind.accepts(probe)
                )
                ChoiceKind.ALERT -> assertEquals(
                    "Round $round ALERT accepts($probe)",
                    probe in 0 until MonitorCadence.entries.size, kind.accepts(probe)
                )
            }
        }

        // Directed cloud WAITING run: finish -> withProgress(result.text.take(800)) may split a surrogate pair.
        val safeNow = (0..48).map { 1_767_261_600_000L + it * 3_600_000L }
            .first { LetterPolicy.daytime(it) == it }
        var cloudBox = Mailbox()
        var cloudResult = StepResult(TaskPhase.WAITING, "a".repeat(799) + "\uD83D\uDE00")
        val cloudAccess = LetterAccess(
            shape = 1, since = safeNow, destination = "dest", cloudSince = safeNow,
            notify = false, limit = 3, uncapped = false, reflectSince = 0L,
            independentChat = false, initiativeLevel = null, useConnectedModel = true
        )
        val cloudBoard = TaskBoard(
            lock = Mutex(), load = { cloudBox }, save = { cloudBox = it; true }, delivery = C2L6Delivery(),
            clock = { safeNow }, permissions = { cloudAccess }, destination = { "dest" },
            executor = TaskExecutor { _ -> cloudResult }, label = { "L$it" }
        )
        val cloudTask = AgentTaskState(
            goal = "g", kind = TaskKind.DRAFT, scheduled = safeNow, due = safeNow,
            id = "cloud-plan-question", phase = TaskPhase.QUEUED, version = 1L, maxSteps = 3,
            destination = "dest", approvedAt = safeNow, offline = false, output = ""
        )
        cloudBox = Mailbox(tasks = listOf(cloudTask))
        val cloudCrash = runCatching { cloudBoard.run(cloudTask.id) }
        if (cloudCrash.isFailure) {
            c2l6Record(
                defects, "taskboard-plan-question-crash",
                "TaskBoard.run(cloud WAITING) threw ${cloudCrash.exceptionOrNull()}"
            )
        } else {
            val saved = cloudBox.tasks.singleOrNull { it.id == cloudTask.id }
            if (saved == null) {
                c2l6Record(defects, "taskboard-plan-question-missing", "cloud task missing after WAITING run")
            } else if (!c2l6StrictUtf8(saved.plan.question) || !c2l6WellFormed(saved.plan.question)) {
                c2l6Record(
                    defects, "taskboard-plan-question-surrogate",
                    "TaskBoard.kt:523 -> ProjectPlan.kt:83 withProgress plan.question = result.text.take(800) " +
                        "splits surrogate pair: last=U+%04X length=${saved.plan.question.length}".format(
                            saved.plan.question.lastOrNull()?.code ?: 0
                        )
                )
            }
        }

        assertTrue(
            "TaskBoard/ToolDefaults boundary defects:\n" + defects.values.joinToString("\n"),
            defects.isEmpty()
        )
    }
}
