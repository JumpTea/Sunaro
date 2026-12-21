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
import io.sunaro.app.core.letters.LocalDefault
import io.sunaro.app.core.letters.Lookup
import io.sunaro.app.core.letters.MailDelivery
import io.sunaro.app.core.letters.Mailbox
import io.sunaro.app.core.letters.NimTool
import io.sunaro.app.core.letters.PageResearch
import io.sunaro.app.core.letters.RevisionSource
import io.sunaro.app.core.letters.ReviewedLinks
import io.sunaro.app.core.letters.ReviewedReport
import io.sunaro.app.core.letters.SharedProjectText
import io.sunaro.app.core.letters.SourceChecks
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
import io.sunaro.app.core.letters.LetterPolicy
import io.sunaro.app.core.letters.hasReviewedReceipt
import io.sunaro.app.core.letters.hasReviewedReport
import io.sunaro.app.core.letters.watchableSources
import io.sunaro.app.core.letters.voicePreview
import io.sunaro.app.core.letters.stopWatch
import io.sunaro.app.core.letters.preference
import io.sunaro.app.core.letters.accepts
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

private class FuzzDelivery : MailDelivery {
    val taskCalls = mutableListOf<Triple<String, Long, Boolean>>()
    var notifyCount = 0
    override fun schedule(time: Long) {}
    override fun dismiss() {}
    override fun notifyUser() { notifyCount++ }
    override fun task(id: String, at: Long, cloud: Boolean, replace: Boolean) {
        taskCalls += Triple(id, at, cloud)
    }
}

private fun fuzzWikiEvidence(id: Long = 123L, revision: Long = 5L) =
    Evidence("Wiki", "Excerpt", "https://en.wikipedia.org/?curid=$id", revision = revision)

private fun fuzzArxivEvidence(id: String = "2401.12345", version: Long = 2L) =
    Evidence("Paper", "Abstract", "https://arxiv.org/abs/${id}v$version")

private fun fuzzDaySafeNow(): Long {
    val base = 1_767_261_600_000L
    return (0..48).map { base + it * 3_600_000L }.first { LetterPolicy.daytime(it) == it }
}

class Fuzz_T19_CoreLetters_6_Test {

    @Test
    fun fuzzReviewedLinksParseAndMerge() {
        val rng = Random(0x19C1)
        val atoms = listOf(
            "https://en.wikipedia.org/?curid=123",
            "https://en.wikipedia.org/?curid=0",
            "https://arxiv.org/abs/2401.12345v2",
            "https://example.com/a",
            "http://x",
            "ftp://foo",
            "https://en.wikipedia.org/wiki/Foo",
            "www.example.com",
            "mailto:a@b",
            "a://b",
            "https://evil.com/?a=1#frag",
            java.net.URI("https", "user:pass", "example.com", -1, "/", null, null).toASCIIString(),
            "https://en.wikipedia.org/?curid=1&x=1",
            "https://[::1]/",
            "https://a.b/c",
            "https://good-site.org/page",
            "https://good-site.org/page?x=1",
            "https://good-site.org/delete",
            "https://en.wikipedia.org/?curid=2://x",
            "../", "/.%2e/", "%2e%2e", "a\\b",
            "\u0000", "\u0007", "\u202e", "😀", "\uD800", "\uDC00",
            " ", "\n", "\r\n", "\t", "simple", "<", ">", "\"", "@", "#", "?", "%2e"
        )
        val existingPool = listOf(
            "", "   ", "not a url",
            "https://en.wikipedia.org/?curid=1",
            "https://arxiv.org/abs/2401.12345",
            "https://en.wikipedia.org/?curid=2\nhttps://arxiv.org/abs/2401.12345",
            "https://en.wikipedia.org/?curid=3\nhttps://en.wikipedia.org/?curid=4",
            "https://a.b/c\nhttps://d.e/f\nhttps://g.h/i",
            "https://en.wikipedia.org/?curid=5\n".repeat(200)
        )
        repeat(400) { round ->
            val sb = StringBuilder()
            if (rng.nextInt(40) == 0) {
                sb.append("a".repeat(ReviewedLinks.MAX_INPUT + 10))
            } else {
                val count = rng.nextInt(0, 40)
                repeat(count) {
                    sb.append(atoms[rng.nextInt(atoms.size)])
                    sb.append(if (rng.nextBoolean()) ' ' else '\n')
                }
            }
            val input = sb.toString()
            val parsed = ReviewedLinks.parse(input)
            if (input.length > ReviewedLinks.MAX_INPUT) {
                assertNull("oversized input must be rejected (round $round)", parsed)
                return@repeat
            }
            assertNotNull("parse should return a result for bounded input", parsed)
            val links = parsed!!
            assertTrue("candidates bounded to 12", links.candidates.size <= 12)
            assertTrue("omitted must be non-negative", links.omitted >= 0)
            links.candidates.forEach { site ->
                val canonical = site.url.toString()
                assertEquals(canonical, ArticleAddress.parse(canonical)?.url?.toString())
                assertTrue(PageResearch.safeSeed(site))
            }
            val pool = links.candidates
            val selected = buildList {
                repeat(rng.nextInt(0, 5)) {
                    if (pool.isNotEmpty()) add(pool[rng.nextInt(pool.size)])
                }
            }
            val existing = if (rng.nextInt(4) == 0) {
                atoms[rng.nextInt(atoms.size)]
            } else {
                existingPool[rng.nextInt(existingPool.size)]
            }
            val merged = links.merge(existing, selected)
            if (selected.isEmpty() || selected.size > 3) {
                assertNull("empty or oversized selection must not merge", merged)
            }
            if (merged != null) {
                assertNotNull("merged text must remain valid seed list", PageResearch.seeds(merged))
            }
        }
        val first = ReviewedLinks.parse("https://en.wikipedia.org/?curid=1")!!
        val other = ArticleAddress.parse("https://good-site.org/page")!!
        assertNull("foreign ArticleAddress instance must be rejected", first.merge("", listOf(other)))
        assertNull(ReviewedLinks.parse("a".repeat(ReviewedLinks.MAX_INPUT + 1)))
        val nul = ReviewedLinks.parse("https://en.wikipedia.org/?curid=1\u0000")
        assertNotNull(nul)
        assertTrue("NUL URL must not become a candidate", nul!!.candidates.isEmpty())
        assertTrue("NUL URL must be counted as omitted", nul.omitted >= 1)
    }

    @Test
    fun fuzzReviewedReportExcerptAndTimeline() {
        val rng = Random(0x19C2)
        val outputPieces = listOf(
            "text ", "[S1]", "[s +2 ]", "[S999]", "[S\u0661]",
            "https://example.com/path ", "[link](https://a.b/c) ",
            "www.example.com ", "mailto:x@y.z ", "\n", "  ", "😀",
            "\uD800", "\uDC00", "\u202e", "\u0000", "\u0007", "。"
        )
        val events = TaskEvent.entries
        repeat(400) { round ->
            val output = buildString {
                repeat(rng.nextInt(0, 70)) {
                    when (rng.nextInt(5)) {
                        0 -> append(outputPieces[rng.nextInt(outputPieces.size)])
                        1 -> append((0x20 + rng.nextInt(0x5F)).toChar())
                        else -> append(('a'.code + rng.nextInt(26)).toChar())
                    }
                }
            }
            val kind = when (rng.nextInt(3)) {
                0 -> TaskKind.DRAFT
                1 -> TaskKind.CHECKLIST
                else -> TaskKind.REMINDER
            }
            val offline = when (kind) {
                TaskKind.CHECKLIST -> rng.nextInt(2) == 0
                else -> rng.nextInt(8) == 0
            }
            val timeline = buildList {
                repeat(rng.nextInt(0, 5)) {
                    add(TaskLog(rng.nextLong(), events[rng.nextInt(events.size)]))
                }
            }
            val id = if (rng.nextInt(8) == 0) "" else "p$round"
            val phase = if (rng.nextInt(10) == 0) TaskPhase.entries[rng.nextInt(TaskPhase.entries.size)]
            else TaskPhase.DONE
            val version = listOf(Long.MIN_VALUE, -1L, 0L, 1L, 2L, Long.MAX_VALUE)[rng.nextInt(6)]
            val task = AgentTaskState(
                goal = "goal", kind = kind, scheduled = 1L, id = id, phase = phase,
                version = version, output = output, offline = offline,
                reviewed = rng.nextBoolean(), timeline = timeline
            )
            val reportOk = task.hasReviewedReport(null)
            val receiptOk = task.hasReviewedReceipt(null)
            if (reportOk) {
                assertTrue(task.id.isNotBlank())
                assertTrue("cloud is required for report", task.cloud)
                assertFalse(task.offline)
                assertEquals(TaskPhase.DONE, task.phase)
                assertTrue(task.output.isNotBlank())
            }
            if (receiptOk) {
                assertTrue(task.offline)
                assertEquals(TaskKind.CHECKLIST, task.kind)
                assertEquals(TaskPhase.DONE, task.phase)
                assertTrue(task.id.isNotBlank())
                assertTrue(task.output.isNotBlank())
            }
            val preview = ReviewedReport.preview(task, null, "REF")
            val receipt = ReviewedReport.receipt(task, null, "REF")
            if (!reportOk) assertNull(preview)
            if (!receiptOk) assertNull(receipt)
            val report = preview ?: receipt ?: return@repeat
            assertTrue(report.text.isNotBlank())
            assertTrue("origin must stay bound to the task", report.current(listOf(task), null))
            val text = report.text
            val starts = listOf(
                0, -1, text.length, text.length + 1, Int.MIN_VALUE, Int.MAX_VALUE,
                rng.nextInt(-2, text.length + 3)
            )
            val ends = listOf(
                0, -1, text.length, text.length + 1, Int.MIN_VALUE, Int.MAX_VALUE,
                rng.nextInt(-2, text.length + 3)
            )
            val start = starts[rng.nextInt(starts.size)]
            val end = ends[rng.nextInt(ends.size)]
            val label = when (rng.nextInt(4)) {
                0 -> ""
                1 -> "L" + round
                2 -> "x".repeat(201)
                else -> "标签😀"
            }
            val excerpt = report.excerpt(start, end, label)
            if (excerpt != null) {
                assertTrue(start >= 0 && end <= text.length && end > start && end - start <= 4000)
                assertFalse(text[start].isLowSurrogate())
                assertFalse(text[end - 1].isHighSurrogate())
                assertTrue(excerpt.valid)
                assertEquals(text.substring(start, end).trim(), excerpt.excerpt)
            }
            val item = Evidence("t", "x", "https://example.com/a")
            assertTrue(
                ReviewedReport.matchingProjects(listOf(task), "cur", item, "REF").isEmpty()
            )
        }
    }

    @Test
    fun fuzzRevisionSourceFromAndWatchable() {
        val rng = Random(0x19C3)
        val urls = listOf(
            "https://en.wikipedia.org/?curid=123",
            "https://zh.wikipedia.org/?curid=1",
            "https://en.wikipedia.org/?curid=0",
            "https://en.wikipedia.org/?curid=99999999999999999999",
            "https://en.wikipedia.org/?curid=1&x=1",
            "http://en.wikipedia.org/?curid=1",
            "https://en.wikipedia.org/wiki/Foo",
            "https://arxiv.org/abs/2401.12345v2",
            "https://arxiv.org/abs/2401.12345v999999999",
            "https://arxiv.org/abs/2401.12345v0",
            "https://arxiv.org/abs/2401.12345",
            "https://arxiv.org/abs/hep-th/9901001v1",
            "https://arxiv.org/abs/a-b/1234567v3",
            "https://arxiv.org/abs/../../etc/passwd",
            "https://arxiv.org/abs/2401.12345v2/../x",
            "https://arxiv.org/abs/2401.12345v2\u0000",
            "https://en.wikipedia.org/?curid=1/../x",
            "", "not a url", "https://evil.example/?curid=1"
        )
        repeat(400) { round ->
            val url = when (rng.nextInt(6)) {
                0 -> "https://en.wikipedia.org/?curid=" + buildString {
                    append(('1'.code + rng.nextInt(9)).toChar())
                    repeat(rng.nextInt(0, 22)) { append(('0'.code + rng.nextInt(10)).toChar()) }
                }
                1 -> "https://arxiv.org/abs/" + buildString {
                    if (rng.nextBoolean()) {
                        repeat(4) { append(('0'.code + rng.nextInt(10)).toChar()) }
                        append('.')
                        repeat(rng.nextInt(4, 7)) { append(('0'.code + rng.nextInt(10)).toChar()) }
                    } else {
                        append(('a'.code + rng.nextInt(26)).toChar())
                        append(('a'.code + rng.nextInt(26)).toChar())
                        append("-th/")
                        repeat(7) { append(('0'.code + rng.nextInt(10)).toChar()) }
                    }
                    if (rng.nextInt(4) != 0) {
                        append('v')
                        repeat(rng.nextInt(1, 10)) { append(('1'.code + rng.nextInt(9)).toChar()) }
                    }
                }
                else -> urls[rng.nextInt(urls.size)]
            }
            val revision = listOf(0L, 1L, 2L, Long.MAX_VALUE, Long.MIN_VALUE, -1L, rng.nextLong())[rng.nextInt(7)]
            val goodText = rng.nextInt(10) != 0
            val title = if (goodText) "Title $round" else listOf("", " ", "x".repeat(201))[rng.nextInt(3)]
            val excerpt = if (goodText) "Excerpt $round" else listOf("", " ", "x".repeat(4001))[rng.nextInt(3)]
            val item = Evidence(title, excerpt, url, revision, article = rng.nextInt(8) == 0)
            val source = RevisionSource.from(item)
            if (source != null) {
                assertTrue(item.valid)
                assertFalse(item.article)
                assertTrue("version must be positive", source.version > 0)
                assertTrue(source.host in setOf("arxiv.org", "en.wikipedia.org", "zh.wikipedia.org"))
                val endpoint = source.endpoint()
                assertTrue(endpoint.startsWith("https://"))
                assertTrue(endpoint.contains("id_list=") || endpoint.contains("pageids="))
                assertTrue(source.sameSource(source))
                assertTrue("source must accept its own evidence", source.accepts(item))
            }
        }
        repeat(150) { round ->
            val count = rng.nextInt(1, 7)
            val items = List(count) {
                if (rng.nextBoolean()) fuzzWikiEvidence(rng.nextLong(1, 100000), rng.nextLong(1, 1000))
                else fuzzArxivEvidence(rng.longToId(), rng.nextLong(1, 100))
            }
            val output = buildString {
                repeat(rng.nextInt(0, 8)) { append("[S${rng.nextInt(-1, 8)}] text ") }
                if (isBlank()) append("[S1]")
            }
            val task = AgentTaskState(
                goal = "g", kind = TaskKind.DRAFT, scheduled = 1L, id = "t$round",
                phase = TaskPhase.DONE, output = output, versions = listOf(output),
                versionSourceCounts = listOf(count), evidence = items, reviewed = true
            )
            assertTrue(task.hasReviewedReport(null))
            val map = task.watchableSources()
            assertTrue(map.keys.all { it in 1..count })
            map.forEach { (n, source) ->
                val expected = RevisionSource.from(items[n - 1])
                assertNotNull(expected)
                val exp = expected!!
                assertEquals(exp.host, source.host)
                assertEquals(exp.id, source.id)
                assertEquals(exp.version, source.version)
            }
        }
    }

    private fun Random.longToId(): String {
        val a = nextInt(1000, 10000)
        val b = nextInt(10000, 100000)
        return "$a.$b"
    }

    @Test
    fun fuzzSharedProjectTextBoundaries() {
        val rng = Random(0x19C4)
        val pieces = listOf(
            "a", "Z", " ", "\n", "\r", "\t", "\u0000", "\u0007", "\u001f",
            "\u202e", "\u200d", "😀", "\uD800", "\uDC00", "汉字", "../", "<script>"
        )
        repeat(450) { round ->
            val targetLen = if (rng.nextInt(80) == 0) rng.nextInt(12001, 13001) else rng.nextInt(0, 120)
            val text = buildString {
                while (this.length < targetLen) {
                    val piece = pieces[rng.nextInt(pieces.size)]
                    if (this.length + piece.length > targetLen) break
                    append(piece)
                }
            }
            val singleSend = rng.nextBoolean()
            val type = listOf(null, "text/plain", "TEXT/PLAIN", "text/html", "text/plain; charset=utf-8", "")[rng.nextInt(6)]
            val hasAttachment = rng.nextBoolean()
            val clipCount = listOf(-1, 0, 1, 2, Int.MIN_VALUE, Int.MAX_VALUE, rng.nextInt(-3, 5))[rng.nextInt(7)]
            val clipText = listOf(text, null, text + "x", "")[rng.nextInt(4)]
            val validArgs = singleSend && type.equals("text/plain", true) && !hasAttachment &&
                clipCount in 0..1 && (clipCount != 1 || clipText == text)
            val accepted = SharedProjectText.accept(
                singleSend, type, text, hasAttachment, clipCount, clipText
            )
            if (!validArgs) {
                assertNull("invalid envelope arguments must reject (round $round)", accepted)
            } else {
                val textValid = text.length in 1..SharedProjectText.MAX_INPUT && text.isNotBlank() &&
                    text.none { (it.isISOControl() && it !in "\n\r\t") || it.category == CharCategory.FORMAT } &&
                    runCatching { text.encodeToByteArray(throwOnInvalidSequence = true) }.isSuccess
                if (textValid) assertEquals(text, accepted) else assertNull(accepted)
            }
            if (accepted != null) {
                assertTrue(accepted.length in 1..SharedProjectText.MAX_INPUT)
                assertTrue(accepted.isNotBlank())
                assertTrue(accepted.none { (it.isISOControl() && it !in "\n\r\t") || it.category == CharCategory.FORMAT })
                assertTrue(runCatching { accepted.encodeToByteArray(throwOnInvalidSequence = true) }.isSuccess)
            }
            val starts = listOf(
                0, text.length, -1, text.length + 1, Int.MIN_VALUE, Int.MAX_VALUE,
                rng.nextInt(-3, text.length + 4)
            )
            val ends = listOf(
                0, text.length, -1, text.length + 1, Int.MIN_VALUE, Int.MAX_VALUE,
                rng.nextInt(-3, text.length + 4)
            )
            val start = starts[rng.nextInt(starts.size)]
            val end = ends[rng.nextInt(ends.size)]
            val excerpt = SharedProjectText.excerpt(text, start, end)
            if (text.length > SharedProjectText.MAX_INPUT) {
                assertNull("oversized source text must reject excerpt", excerpt)
            }
            if (excerpt != null) {
                assertTrue(start in 0..text.length && end in start..text.length)
                val raw = if (start == end) text else text.substring(start, end)
                assertEquals(raw.trim(), excerpt)
                assertTrue(excerpt.length <= 4000)
                assertTrue(excerpt.isNotBlank())
                assertTrue(excerpt.none { (it.isISOControl() && it !in "\n\r\t") || it.category == CharCategory.FORMAT })
                assertTrue(runCatching { excerpt.encodeToByteArray(throwOnInvalidSequence = true) }.isSuccess)
            }
        }
        assertNull(SharedProjectText.excerpt("ab\uD83D\uDE00cd", 3, 5))
        assertNull(SharedProjectText.excerpt("ab\uD83D\uDE00cd", 2, 3))
        assertNull(SharedProjectText.accept(true, "text/plain", "\uD83D", false, 0, null))
        assertNull(SharedProjectText.accept(true, "text/plain", "ok", true, 0, null))
        assertNull(SharedProjectText.accept(true, "text/plain", "ok", false, 1, "OK"))
        assertNull(SharedProjectText.accept(false, "text/plain", "ok", false, 0, null))
        assertNull(SharedProjectText.accept(true, "text/html", "ok", false, 0, null))
    }

    @Test
    fun fuzzSourceHintsAndDigestOverflow() {
        val rng = Random(0x19C5)
        val queries = listOf("", "  ", "待办", "任务", "会议", "改期", "取消", "please", "记得", "报告", "😀")
        val titlePieces = listOf("记得提交报告", "会议改到十点", "取消会议", "please submit", "普通通知", "验证码1234", "https://x.y")
        val bodyPieces = listOf("请提交", "明天下午三点", "已经完成", "body", "密码", "\u0000", "😀")
        repeat(350) { round ->
            val item = InfoItem(
                id = "i$round", kind = InfoSourceKind.NOTIFICATION, sourcePkg = "pkg$round",
                sourceLabel = "App", title = titlePieces[rng.nextInt(titlePieces.size)],
                body = bodyPieces[rng.nextInt(bodyPieces.size)],
                timestamp = rng.nextLong(-1_000_000_000_000L, 1_000_000_000_000L),
                handled = rng.nextBoolean()
            )
            val query = queries[rng.nextInt(queries.size)]
            val matched = SourceHints.matches(item, query)
            val term = query.trim()
            if (term.isEmpty() || (item.sourceLabel + item.title + item.body).contains(term, true)) {
                assertTrue("literal match should succeed", matched)
            }
            val preview = voicePreview(
                when (rng.nextInt(4)) {
                    0 -> "  RESEARCH_WIKI\nline"
                    1 -> "SILENT\nhello"
                    2 -> "R"
                    else -> "line one\nline two\nline three\nline four"
                }
            )
            if (preview.isNotEmpty()) assertTrue(preview.lines().size <= 3)

            val expected = if (rng.nextBoolean()) mapOf("a" to 1L) else emptyMap()
            val box = Mailbox(
                sourceHints = expected,
                paused = rng.nextBoolean(),
                grants = if (rng.nextBoolean()) setOf(NimTool.MEMORY.name) else emptySet(),
                grantEnds = mapOf(NimTool.MEMORY.name to Long.MAX_VALUE)
            )
            val selected = when (rng.nextInt(5)) {
                0 -> emptySet()
                1 -> setOf("")
                2 -> setOf("x".repeat(256))
                3 -> (0 until 33).map { "k$it" }.toSet()
                else -> setOf("a", "b")
            }
            val now = rng.nextLong(-1000L, 100000L)
            val updated = SourceHints.update(box, expected, selected, now)
            val shouldAccept = expected == box.sourceHints && selected.size <= 32 &&
                selected.none { it.isBlank() || it.length > 255 } &&
                (selected.isEmpty() || (box.permits(NimTool.MEMORY, now) && !box.paused))
            if (!shouldAccept) {
                assertNull("invalid source hint update must reject", updated)
            } else {
                assertNotNull(updated)
                assertEquals(selected, updated!!.sourceHints.keys)
                selected.forEach { key ->
                    assertEquals(expected[key] ?: now, updated.sourceHints[key])
                }
            }
            if (rng.nextBoolean()) {
                val digestNow = 1_700_000_000_000L + rng.nextLong(0, 1_000_000)
                val since = digestNow - rng.nextLong(1, 2 * 24 * 60 * 60_000L)
                val digestItem = InfoItem(
                    id = "d$round", kind = InfoSourceKind.NOTIFICATION, sourcePkg = "pkg",
                    sourceLabel = "App", title = titlePieces[rng.nextInt(titlePieces.size)],
                    body = bodyPieces[rng.nextInt(bodyPieces.size)],
                    timestamp = digestNow - rng.nextLong(0, 2 * 24 * 60 * 60_000L),
                    handled = rng.nextBoolean()
                )
                val digestBox = Mailbox(
                    sourceHints = mapOf("pkg" to since),
                    grants = setOf(NimTool.MEMORY.name),
                    grantEnds = mapOf(NimTool.MEMORY.name to Long.MAX_VALUE),
                    paused = rng.nextInt(10) == 0
                )
                val digest = SourceHints.digest(
                    digestBox, listOf(digestItem), InboxAccess(notifications = true), digestNow, query
                )
                if (digest != null) {
                    assertTrue(digest.tasks >= 0 && digest.meetings >= 0 && digest.changes >= 0 && digest.sharedTimes >= 0)
                    assertTrue(digest.tasks + digest.meetings + digest.changes in 0..1)
                }
            }
        }
        val futureBox = Mailbox(
            sourceHints = mapOf("pkg" to Long.MIN_VALUE),
            grants = setOf(NimTool.MEMORY.name),
            grantEnds = mapOf(NimTool.MEMORY.name to Long.MAX_VALUE)
        )
        val futureItem = InfoItem(
            id = "future", kind = InfoSourceKind.NOTIFICATION, sourcePkg = "pkg",
            sourceLabel = "App", title = "记得提交报告", body = "请提交",
            timestamp = Long.MAX_VALUE
        )
        val overflowDigest = SourceHints.digest(
            futureBox, listOf(futureItem), InboxAccess(notifications = true), Long.MIN_VALUE
        )
        assertNull("future timestamp overflow must not satisfy 0 until DAY", overflowDigest)
    }

    @Test
    fun fuzzSourceWatchAndStateChecks() {
        runTest {
        val rng = Random(0x19C6)
        val sources = mapOf(
            1 to RevisionSource.from(fuzzWikiEvidence(123L, 5L))!!,
            2 to RevisionSource.from(fuzzArxivEvidence("2401.12345", 2L))!!
        )
        val evidencePool = listOf(
            fuzzWikiEvidence(123L, 5L),
            fuzzWikiEvidence(123L, 6L),
            fuzzArxivEvidence("2401.12345", 2L),
            Evidence("bad", "", "https://evil.example/x", revision = 1L),
            Evidence("", "", "")
        )
        repeat(350) { round ->
            val previous = buildMap {
                if (rng.nextBoolean()) put(1, evidencePool[rng.nextInt(evidencePool.size)])
                if (rng.nextBoolean()) put(2, evidencePool[rng.nextInt(evidencePool.size)])
                if (rng.nextInt(6) == 0) put(rng.nextInt(-2, 5), Evidence("t", "x", "https://arxiv.org/abs/2401.12345v2"))
            }
            val watch = SourceWatch(
                citation = rng.nextInt(-1, 4),
                days = listOf(-1, 0, 1, 7, 8, Int.MIN_VALUE, Int.MAX_VALUE)[rng.nextInt(7)],
                remaining = rng.nextInt(-2, 6),
                due = listOf(-1L, 0L, 1L, Long.MAX_VALUE, Long.MIN_VALUE)[rng.nextInt(5)],
                expires = rng.nextLong(),
                checking = rng.nextBoolean(),
                changed = if (rng.nextBoolean()) evidencePool[rng.nextInt(evidencePool.size)] else null,
                seen = rng.nextBoolean(),
                lastChecked = rng.nextLong(),
                previous = previous
            )
            assertEquals(
                watch.waiting,
                !watch.checking && watch.changed == null && watch.remaining in 1..3 && watch.due > 0
            )
            assertEquals(watch.active, watch.waiting || watch.checking)
            assertEquals(watch.needsReview, watch.changed != null && !watch.seen)
            val updates = watch.readUpdates(sources)
            updates.forEach { (citation, item) ->
                assertTrue("readUpdates must filter by sources[$citation]", sources[citation]?.accepts(item) == true)
            }
            val baseSource = RevisionSource.from(fuzzWikiEvidence(123L, rng.nextLong(1, 10)))!!
            val baseline = watch.baseline(baseSource)
            assertTrue(baseline.sameSource(baseSource))
            assertTrue(baseline.version >= baseSource.version)
            val now = 1_700_000_000_000L + rng.nextLong(-2_000_000_000L, 2_000_000_000L)
            val next = SourceWatch.next(now, if (rng.nextBoolean()) 1 else 7)
            assertTrue("next due must be in the future", next > now)
            val task = AgentTaskState(
                goal = "g", kind = TaskKind.DRAFT, scheduled = 1L, id = "t$round",
                phase = TaskPhase.DONE, output = "out", watch = watch
            )
            val stopped = task.stopWatch(now, TaskEvent.WATCH_STOPPED)
            if (watch.active) {
                assertEquals(TaskEvent.WATCH_STOPPED, stopped.timeline.last().event)
                assertEquals(task.version + 1, stopped.version)
                assertNotEquals(true, stopped.watch?.active, "stopped watch cannot stay active")
                if (watch.previous.isEmpty()) {
                    assertNull(stopped.watch)
                } else {
                    assertNotNull(stopped.watch)
                    assertFalse(stopped.watch!!.checking)
                    assertEquals(0, stopped.watch!!.remaining)
                    assertEquals(0L, stopped.watch!!.due)
                }
            } else {
                assertEquals(task, stopped)
            }
        }

        val failures = mutableListOf<String>()
        val extreme = runCatching { SourceWatch.next(Long.MAX_VALUE, 1) }
        if (extreme.isFailure) {
            failures += "SourceWatch.next(Long.MAX_VALUE, 1) threw " +
                "${extreme.exceptionOrNull()?.let { it::class.simpleName }}: ${extreme.exceptionOrNull()?.message}"
        }
        val now = fuzzDaySafeNow()
        val evidence = fuzzWikiEvidence(123L, 5L)
        val task = AgentTaskState(
            goal = "G", kind = TaskKind.DRAFT, scheduled = 1L, id = "t1", phase = TaskPhase.DONE,
            output = "Answer [S1]", versions = listOf("Answer [S1]"), versionSourceCounts = listOf(1),
            evidence = listOf(evidence),
            timeline = listOf(TaskLog(1, TaskEvent.READY), TaskLog(2, TaskEvent.COMPLETED)),
            reviewed = false,
            watch = SourceWatch(citation = 1, days = 1, remaining = 1, due = now, expires = now + 7 * 86_400_000L)
        )
        assertTrue("timeline-reviewed report must be recognized", task.hasReviewedReport(null))
        assertTrue("citation must be watchable before reservation", 1 in task.watchableSources())
        var box = Mailbox(tasks = listOf(task))
        val checks = SourceChecks(
            lock = Mutex(), load = { box }, save = { box = it; true },
            saveAfterReservation = { _, next -> box = next; true },
            delivery = FuzzDelivery(), clock = { now }, approved = { true }, notify = { false },
            label = { "watch" }, reader = { _, _ -> null }
        )
        val crash = runCatching { checks.run("t1") }
        if (crash.isFailure) {
            failures += "SourceChecks.run crashed " +
                "${crash.exceptionOrNull()?.let { it::class.simpleName }}: ${crash.exceptionOrNull()?.message}" +
                " (watch stuck checking=${box.tasks.singleOrNull()?.watch?.checking})"
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
        }
    }

    private fun assertNotEquals(unexpected: Any?, actual: Any?, message: String) {
        assertFalse(message, unexpected == actual)
    }

    @Test
    fun fuzzToolDefaultsStateMachine() {
        val rng = Random(0x19C7)
        val extremeValues = listOf(Int.MIN_VALUE, -100, -1, 0, 1, 2, 3, 5, 6, Int.MAX_VALUE)
        fun pick(rng: Random): Int =
            if (rng.nextBoolean()) extremeValues[rng.nextInt(extremeValues.size)] else rng.nextInt(-5, 8)
        repeat(400) { round ->
            val size = rng.nextInt(0, 6)
            val samples = List(size) { pick(rng) }
            val selected = if (rng.nextBoolean()) pick(rng) else null
            val previous = if (rng.nextBoolean()) pick(rng) else null
            val current = LocalDefault(samples, selected, previous)
            val expectedSuggestion = current.samples.firstOrNull()?.takeIf { value ->
                current.samples.size == 3 && current.samples.all { it == value } && value != current.selected
            }
            assertEquals("suggestion contract (round $round)", expectedSuggestion, current.suggestion)
            val value = pick(rng)
            val observed = current.observe(value)
            assertTrue(observed.samples.size <= 3)
            if (current.suggestion != null) {
                if (current.suggestion == value) assertEquals(current, observed)
                else assertEquals(current.copy(samples = listOf(value)), observed)
            } else {
                val updated = current.samples + value
                val expectedSamples = if (updated.size >= 3 && updated.distinct().size != 1) emptyList()
                else updated.takeLast(3)
                assertEquals(current.copy(samples = expectedSamples), observed)
            }
            val kind = ChoiceKind.entries[rng.nextInt(ChoiceKind.entries.size)]
            val learning = rng.nextBoolean()
            val defaults = if (rng.nextBoolean()) mapOf(kind to current) else emptyMap()
            val workflow = ToolWorkflow(defaults = defaults, learning = learning)
            val action = DefaultAction.entries[rng.nextInt(DefaultAction.entries.size)]
            val maybeValue = if (rng.nextInt(5) == 0) null else pick(rng)
            val preferred = workflow.preference(kind, action, maybeValue)
            val base = defaults[kind] ?: LocalDefault()
            when (action) {
                DefaultAction.OBSERVE -> {
                    if (learning && maybeValue != null && kind.accepts(maybeValue)) {
                        assertNotNull(preferred)
                        assertEquals(base.observe(maybeValue), preferred!!.defaults[kind])
                    } else {
                        assertNull(preferred)
                    }
                }
                DefaultAction.ACCEPT -> {
                    if (learning && maybeValue != null && kind.accepts(maybeValue) && base.suggestion == maybeValue) {
                        assertNotNull(preferred)
                        assertEquals(
                            LocalDefault(selected = maybeValue, previous = base.selected),
                            preferred!!.defaults[kind]
                        )
                    } else {
                        assertNull(preferred)
                    }
                }
                DefaultAction.REJECT -> {
                    assertNotNull(preferred)
                    val updated = preferred!!.defaults[kind]!!
                    assertTrue(updated.samples.isEmpty())
                    assertEquals(base.selected, updated.selected)
                    assertEquals(base.previous, updated.previous)
                }
                DefaultAction.ROLLBACK -> {
                    assertNotNull(preferred)
                    assertEquals(LocalDefault(selected = base.previous), preferred!!.defaults[kind])
                }
            }
            for (v in extremeValues) {
                val accepted = kind.accepts(v)
                when (kind) {
                    ChoiceKind.FORMAT -> assertEquals(v in 0 until io.sunaro.app.core.letters.ReportFormat.entries.size, accepted)
                    ChoiceKind.DEPTH -> assertEquals(v in 1..6, accepted)
                    ChoiceKind.ALERT -> assertEquals(v in 0 until io.sunaro.app.core.letters.MonitorCadence.entries.size, accepted)
                }
            }
        }
        assertTrue(ChoiceKind.DEPTH.accepts(1))
        assertTrue(ChoiceKind.DEPTH.accepts(6))
        assertFalse(ChoiceKind.DEPTH.accepts(0))
        assertFalse(ChoiceKind.DEPTH.accepts(7))
    }

    @Test
    fun fuzzTaskBoardUpdateAndFinish() {
        runTest {
        val rng = Random(0x19C8)
        val failures = mutableListOf<String>()
        var box = Mailbox()
        var now = 1_767_261_600_000L
        var access = LetterAccess()
        var nextResult: StepResult = StepResult(TaskPhase.DONE, "")
        val delivery = FuzzDelivery()
        val board = TaskBoard(
            lock = Mutex(), load = { box }, save = { box = it; true }, delivery = delivery,
            clock = { now }, permissions = { access }, destination = { "dest" },
            executor = TaskExecutor { nextResult }, label = { "L$it" }
        )
        val phases = TaskPhase.entries
        val events = TaskEvent.entries
        repeat(200) { round ->
            val kind = listOf(TaskKind.REMINDER, TaskKind.DRAFT, TaskKind.CHECKLIST)[rng.nextInt(3)]
            val offline = rng.nextInt(8) == 0
            val phase = phases[rng.nextInt(phases.size)]
            val maxSteps = rng.nextInt(1, 4)
            val reserved = rng.nextInt(0, maxSteps + 2)
            val task = AgentTaskState(
                goal = "goal $round", kind = kind, scheduled = 1000L,
                repeatDays = listOf(0, 1, 7)[rng.nextInt(3)], id = "t$round",
                due = 1000L + rng.nextInt(-100, 100), phase = phase,
                version = rng.nextLong(0, 1000), output = if (rng.nextBoolean()) "out" else "",
                steps = rng.nextInt(0, maxSteps + 1), reservedSteps = reserved,
                instructions = "inst",
                destination = listOf("", "dest", "other")[rng.nextInt(3)],
                approvedAt = listOf(0L, 100L, 200L)[rng.nextInt(3)],
                offline = offline, maxSteps = maxSteps,
                proposed = if (rng.nextInt(6) == 0) Lookup("q", false) else null,
                declined = rng.nextBoolean(), reviewed = rng.nextBoolean()
            )
            access = LetterAccess(
                since = if (rng.nextBoolean()) 1L else 0L,
                destination = listOf("", "dest", "other")[rng.nextInt(3)],
                cloudSince = listOf(0L, 100L,200L)[rng.nextInt(3)],
                notify = rng.nextBoolean(), limit = rng.nextInt(1, 4),
                independentChat = rng.nextBoolean()
            )
            box = Mailbox(tasks = listOf(task), paused = rng.nextInt(15) == 0)
            val command = events[rng.nextInt(events.size)]
            val instruction = listOf("", "   ", "do it", "x".repeat(801), "😀a")[rng.nextInt(5)]
            val additions = if (rng.nextInt(5) == 0) listOf(Evidence("Add", "Excerpt", "", 0)) else emptyList()
            val result = runCatching {
                if (rng.nextInt(3) == 0) {
                    board.update(task, command, instruction, additions = additions)
                } else {
                    board.update(task, command, instruction, expected = access, additions = additions)
                }
            }
            if (result.isFailure) {
                failures += "round $round update threw: ${result.exceptionOrNull()}"
                return@repeat
            }
            if (result.getOrThrow()) {
                val saved = box.tasks.singleOrNull { it.id == task.id }
                if (saved == null) {
                    failures += "round $round update true but task missing"
                } else {
                    if (saved.version != task.version + 1) failures += "round $round version not incremented"
                    if (task.offline && command != TaskEvent.COMPLETED) {
                        failures += "round $round offline accepted $command"
                    }
                    when (command) {
                        TaskEvent.PAUSED -> if (saved.phase != TaskPhase.PAUSED) failures += "round $round PAUSED phase"
                        TaskEvent.COMPLETED -> if (saved.phase != TaskPhase.DONE) failures += "round $round COMPLETED phase"
                        TaskEvent.SEARCH_DECLINED -> if (saved.phase != TaskPhase.PAUSED ||
                            saved.proposed != null || !saved.declined) failures += "round $round SEARCH_DECLINED state"
                        TaskEvent.RESUMED -> if (saved.phase != TaskPhase.QUEUED) failures += "round $round RESUMED phase"
                        TaskEvent.EDITED -> {
                            if (saved.phase != TaskPhase.QUEUED) failures += "round $round EDITED phase"
                            if (saved.instructions != instruction.trim().take(800)) {
                                failures += "round $round EDITED instruction"
                            }
                        }
                        else -> failures += "round $round unexpected accepted command $command"
                    }
                    if (additions.isNotEmpty() && command != TaskEvent.EDITED) {
                        failures += "round $round additions accepted for $command"
                    }
                    if (command == TaskEvent.EDITED && saved.evidence != task.evidence + additions) {
                        failures += "round $round EDITED evidence mismatch"
                    }
                }
            } else if (box.tasks != listOf(task)) {
                failures += "round $round rejected update mutated mailbox"
            }
        }

        access = LetterAccess()
        now = fuzzDaySafeNow()
        val states = listOf(TaskPhase.DONE, TaskPhase.REVIEW, TaskPhase.WAITING, TaskPhase.QUEUED)
        repeat(200) { round ->
            val state = states[rng.nextInt(states.size)]
            val text = buildString {
                if (round % 3 == 0) {
                    append("a".repeat(499))
                    append("😀")
                    append("b".repeat(rng.nextInt(0, 20)))
                } else {
                    val target = when (rng.nextInt(6)) {
                        0 -> 499
                        1 -> 500
                        2 -> 501
                        else -> rng.nextInt(0, 700)
                    }
                    while (length < target) {
                        val cp = when (rng.nextInt(6)) {
                            0 -> 0x1F600 + rng.nextInt(0, 80)
                            1 -> 0x4E2D
                            2 -> 'a'.code + rng.nextInt(26)
                            3 -> 0x202E
                            else -> 'x'.code
                        }
                        if (cp > 0xFFFF) appendCodePoint(cp) else append(cp.toChar())
                    }
                }
            }
            nextResult = StepResult(state, text)
            val task = AgentTaskState(
                goal = "g", kind = TaskKind.REMINDER, scheduled = 1000L, due = 1000L,
                id = "r$round", phase = TaskPhase.QUEUED, version = 1L, maxSteps = 3
            )
            box = Mailbox(tasks = listOf(task))
            val runResult = runCatching { board.run(task.id) }
            if (runResult.isFailure) {
                failures += "round $round run threw: ${runResult.exceptionOrNull()}"
                return@repeat
            }
            val saved = box.tasks.singleOrNull { it.id == task.id }
            if (saved == null) {
                failures += "round $round run lost task"
                return@repeat
            }
            if (saved.phase != state) failures += "round $round run phase ${saved.phase} != $state"
            if (saved.output != text) failures += "round $round run output mismatch"
            if (saved.version != task.version + 2L) failures += "round $round run version ${saved.version} != 3"
            if (state != TaskPhase.QUEUED) {
                val letter = box.messages.lastOrNull { it.taskId == task.id }
                if (letter == null) {
                    failures += "round $round report letter missing"
                } else {
                    val expectedPreview = text.take(500).dropLastWhile(Char::isHighSurrogate)
                    if (letter.text != expectedPreview) failures += "round $round letter preview mismatch"
                    val encoded = runCatching { letter.text.encodeToByteArray(throwOnInvalidSequence = true) }
                    if (encoded.isFailure) {
                        failures += "round $round preview split surrogate (state=$state, textLen=${text.length}, " +
                            "previewLen=${letter.text.length}): ${encoded.exceptionOrNull()?.let { it::class.simpleName }}"
                    }
                }
                if (!box.unread) failures += "round $round report not marked unread"
            }
        }
        assertTrue(
            "TaskBoard fuzz failures (first 12):\n" + failures.take(12).joinToString("\n"),
            failures.isEmpty()
        )
        }
    }
}
