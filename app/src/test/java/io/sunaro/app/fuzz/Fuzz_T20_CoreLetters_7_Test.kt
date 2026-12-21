// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.hub.BusySlot
import io.sunaro.app.core.letters.AppStep
import io.sunaro.app.core.letters.NimTool
import io.sunaro.app.core.letters.ProjectDocument
import io.sunaro.app.core.letters.StepEvent
import io.sunaro.app.core.letters.ToolPlan
import io.sunaro.app.core.letters.ToolWorkflow
import io.sunaro.app.core.letters.VisiblePage
import io.sunaro.app.core.letters.VisualMaterial
import io.sunaro.app.core.letters.VoiceDraft
import io.sunaro.app.core.letters.WorkflowAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.random.Random

class Fuzz_T20_CoreLetters_7_Test {

    private val planTokens = listOf(
        "a", "Z", "0", "9", " ", ":", "：", "\n", "\r", "\t", "；", "#", ".", "@", "/", "\\",
        "-", "_", "+", "中", "文", "😀", "\uD800", "\uDC00", "\u0000", "\u001F", "\u007F",
        "\u202E", "\u200B", "\u2F00", "\u2FD5", "..", "../", "等1完成后", "等5完成后",
        "同上", "先", "再", "然后", "请", "帮我", "邮件", "发邮件", "短信", "发短信",
        "日历", "安排日历", "打电话", "拨号", "Slack", "slack", "给"
    )

    private val extremeLongs = longArrayOf(
        Long.MIN_VALUE, Long.MAX_VALUE, 0L, 1L, -1L, 60_000L,
        Long.MAX_VALUE - 60_000L, 1_000_000L
    )

    // ---------------------------------------------------------------------
    // Random generators
    // ---------------------------------------------------------------------

    private fun Random.randomText(maxLen: Int): String {
        if (maxLen <= 0) return ""
        val target = nextInt(0, maxLen + 1)
        if (target == 0) return ""
        val sb = StringBuilder(target + 2)
        while (sb.length < target) {
            when (nextInt(15)) {
                0 -> sb.append(nextInt(0, 0x80).toChar())
                1 -> sb.append(nextInt(0x2F00, 0x2FD6).toChar())
                2 -> sb.append('\uD800')
                3 -> sb.append('\uDC00')
                4 -> sb.appendCodePoint(nextInt(0x1F300, 0x1FAFF))
                5 -> sb.append('\u202E')
                6 -> sb.append('\u200B')
                7 -> sb.append('\uFEFF')
                8 -> sb.append("..")
                9 -> sb.append("../")
                10 -> sb.append('@')
                11 -> sb.append('：')
                12 -> sb.append('\n')
                13 -> sb.append('\u0000')
                else -> sb.append(nextInt(32, 127).toChar())
            }
        }
        return sb.toString()
    }

    private fun Random.randomPlanInput(): String {
        val target = when (nextInt(11)) {
            0 -> 0
            1 -> 1
            2 -> nextInt(2, 20)
            3 -> nextInt(20, 200)
            4 -> 500
            5 -> 1999
            6 -> 2000
            7 -> 2001
            8 -> nextInt(2002, 2800)
            9 -> nextInt(50, 1000)
            else -> nextInt(0, 400)
        }
        if (target == 0) return ""
        val sb = StringBuilder(minOf(target + 16, 3000))
        while (sb.length < target) {
            val token = planTokens[nextInt(planTokens.size)]
            if (sb.length + token.length > 3000) break
            sb.append(token)
        }
        return sb.toString()
    }

    private fun Random.mutateString(base: String): String {
        val sb = StringBuilder(base)
        repeat(nextInt(1, 5)) {
            when (nextInt(3)) {
                0 -> if (sb.isNotEmpty()) sb.deleteCharAt(nextInt(sb.length))
                1 -> if (sb.length < 2800) sb.insert(
                    nextInt(0, sb.length + 1),
                    planTokens[nextInt(planTokens.size)]
                )
                else -> if (sb.isNotEmpty()) sb.setCharAt(
                    nextInt(sb.length),
                    planTokens[nextInt(planTokens.size)].first()
                )
            }
        }
        return sb.toString().take(2800)
    }

    private fun Random.randomRequires(): Set<Int> {
        val size = nextInt(0, 4)
        val values = mutableSetOf<Int>()
        repeat(size) { values += nextInt(-2, 8) }
        return values
    }

    private fun Random.randomValidStep(): AppStep {
        return when (nextInt(5)) {
            0 -> AppStep(
                NimTool.EMAIL,
                "u${nextInt(0, 1000)}@ex.com",
                "hello ${nextInt(0, 1000)}"
            )
            1 -> AppStep(NimTool.SLACK, "", "slack ${nextInt(0, 1000)}")
            2 -> AppStep(
                NimTool.SMS,
                "1" + nextInt(10_000_000, 99_999_999),
                "sms ${nextInt(0, 1000)}"
            )
            3 -> AppStep(
                NimTool.PHONE,
                "+" + nextInt(100_000_000, 999_999_999),
                ""
            )
            else -> AppStep(
                NimTool.CALENDAR,
                "",
                "meet ${nextInt(0, 1000)}",
                start = if (nextBoolean()) 1L + nextLong(0, 10_000_000L) else null
            )
        }
    }

    private fun Random.randomMalformedStep(): AppStep {
        val tool = NimTool.entries[nextInt(NimTool.entries.size)]
        return AppStep(
            tool = tool,
            target = if (nextBoolean()) randomText(30) else "",
            text = if (nextBoolean()) randomText(80) else "x".repeat(nextInt(1900, 2005)),
            start = if (nextBoolean()) extremeLongs[nextInt(extremeLongs.size)] else null,
            requires = randomRequires(),
            mailVersion = if (nextBoolean()) randomText(50) else null
        )
    }

    private fun Random.randomStep(): AppStep =
        if (nextInt(10) < 8) randomValidStep() else randomMalformedStep()

    private fun Random.mutateText(text: String): String = when (nextInt(4)) {
        0 -> text + randomText(10)
        1 -> text.drop(nextInt(0, text.length + 1))
        2 -> {
            val pos = nextInt(0, text.length + 1)
            text.substring(0, pos) + randomText(5) + text.substring(pos)
        }
        else -> text.reversed()
    }

    // ---------------------------------------------------------------------
    // 1. ToolPlan.parse fuzz
    // ---------------------------------------------------------------------

    @Test
    fun toolPlanParseFuzz() {
        assertEquals(0, ToolPlan.parse("").size)
        assertEquals(0, ToolPlan.parse("a".repeat(2001)).size)

        val cal = ToolPlan.parse("日历：开会")
        assertEquals(1, cal.size)
        assertEquals(NimTool.CALENDAR, cal[0].tool)

        val phone = ToolPlan.parse("打电话：123456")
        assertEquals(1, phone.size)
        assertEquals(NimTool.PHONE, phone[0].tool)
        assertEquals("123456", phone[0].target)

        val slack = ToolPlan.parse("Slack：hello")
        assertEquals(1, slack.size)
        assertEquals(NimTool.SLACK, slack[0].tool)

        val sms = ToolPlan.parse("发短信给 123456：你好")
        assertEquals(1, sms.size)
        assertEquals(NimTool.SMS, sms[0].tool)
        assertEquals("123456", sms[0].target)
        assertEquals("你好", sms[0].text)

        val dependent = ToolPlan.parse(
            "发短信给 123456：你好\n等1完成后发邮件给 b@c.com：收到"
        )
        assertEquals(2, dependent.size)
        assertEquals(setOf(1), dependent[1].requires)

        val r = Random(20_261_220)
        val errors = mutableListOf<String>()
        repeat(500) { round ->
            val input = when {
                round % 17 == 0 -> r.mutateString(
                    "等1完成后发邮件给 a@b.com：hi\n请日历：开会；Slack：hello"
                )
                round % 29 == 0 -> r.randomPlanInput()
                else -> r.randomPlanInput()
            }
            val first = try {
                ToolPlan.parse(input)
            } catch (t: Throwable) {
                errors += "round=$round len=${input.length} input=${escape(input)} threw ${t::class.simpleName}: ${t.message}"
                null
            }
            if (first == null) return@repeat

            val second = try {
                ToolPlan.parse(input)
            } catch (t: Throwable) {
                errors += "round=$round second parse threw ${t::class.simpleName}: ${t.message}"
                return@repeat
            }
            if (first != second) {
                errors += "round=$round non-deterministic parse len=${input.length}"
            }
            if (input.length !in 1..2000 && first.isNotEmpty()) {
                errors += "round=$round length guard violated len=${input.length} size=${first.size}"
            }
            if (first.size > 5) {
                errors += "round=$round too many steps ${first.size}"
            }
            val cores = first.map { it.copy(requires = emptySet(), mailVersion = null) }
            if (cores.size != cores.distinct().size) {
                errors += "round=$round duplicate steps in ${escape(input)}"
            }
            first.forEachIndexed { index, step ->
                if (!step.valid()) {
                    errors += "round=$round invalid step[$index] tool=${step.tool} target=${escape(step.target)} text=${escape(step.text.take(80))}"
                }
                if (step.requires.any { it !in 1..index }) {
                    errors += "round=$round bad requires[$index]=${step.requires} in ${escape(input.take(120))}"
                }
            }
        }
        assertTrue(
            "ToolPlan.parse fuzz failures (${errors.size}):\n" + errors.take(8).joinToString("\n"),
            errors.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 2. ToolWorkflow state machine fuzz
    // ---------------------------------------------------------------------

    private fun assertWorkflowInvariants(wf: ToolWorkflow, context: String) {
        assertTrue("$context: steps.size=${wf.steps.size} > 5", wf.steps.size <= 5)
        wf.steps.forEachIndexed { index, step ->
            assertTrue("$context: step[$index] invalid: $step", step.valid())
            assertTrue(
                "$context: step[$index] requires=${step.requires} must be in 1..$index",
                step.requires.all { it in 1..index }
            )
        }
        val cores = wf.steps.map { it.copy(requires = emptySet(), mailVersion = null) }
        assertEquals("$context: duplicate steps", cores.size, cores.distinct().size)
        assertTrue("$context: history size=${wf.history.size}", wf.history.size <= 24)
        val suggestion = wf.suggestion
        if (suggestion.isNotEmpty()) {
            assertTrue("$context: suggestion size=${suggestion.size}", suggestion.size in 2..5)
            assertTrue("$context: suggestion not distinct", suggestion.distinct().size >= 2)
            assertEquals("$context: suggestion not suffix", suggestion, wf.recent.takeLast(suggestion.size))
            assertTrue("$context: suggestion equals template", suggestion != wf.template)
        }
    }

    @Test
    fun toolWorkflowStateMachineFuzz() {
        val r = Random(20_261_221)
        var wf = ToolWorkflow()
        repeat(r.nextInt(0, 4)) {
            val next = wf.enqueue(listOf(r.randomValidStep()))
            if (next != null) wf = next
        }
        assertWorkflowInvariants(wf, "initial")

        repeat(500) { round ->
            val prev = wf
            val context = "round=$round pending=${prev.pending} steps=${prev.steps.size}"
            when (r.nextInt(7)) {
                0 -> { // edit
                    val index = r.nextInt(-2, 7)
                    val text = if (r.nextBoolean()) "edit ${r.nextInt(100)}" else r.randomText(80)
                    val requires = r.randomRequires()
                    val next = prev.edit(index, text, requires)
                    if (next != null) {
                        assertEquals("$context edit revision", prev.revision + 1, next.revision)
                        assertFalse("$context edit while pending", prev.pending)
                        assertTrue("$context edit index", index in prev.steps.indices)
                        assertEquals("$context edit requires", requires, next.steps[index].requires)
                        assertEquals("$context edit text", text, next.steps[index].text)
                        assertEquals(
                            "$context edit mutated other fields",
                            prev.steps[index].copy(text = text, requires = requires),
                            next.steps[index]
                        )
                        assertWorkflowInvariants(next, "$context edit")
                        wf = next
                    }
                }
                1 -> { // enqueue
                    val additions = List(r.nextInt(0, 7)) { r.randomStep() }
                    val next = prev.enqueue(additions)
                    if (next != null) {
                        assertEquals("$context enqueue revision", prev.revision + 1, next.revision)
                        assertFalse("$context enqueue while pending", prev.pending)
                        assertTrue("$context enqueue empty", additions.isNotEmpty())
                        assertEquals("$context enqueue steps", prev.steps + additions, next.steps)
                        if (prev.steps.isEmpty()) {
                            assertTrue("$context enqueue identity", next.identity.isNotEmpty())
                        } else {
                            assertEquals("$context enqueue identity changed", prev.identity, next.identity)
                        }
                        assertWorkflowInvariants(next, "$context enqueue")
                        wf = next
                    }
                }
                2 -> { // move
                    val index = r.nextInt(-2, 7)
                    val to = r.nextInt(-2, 7)
                    val next = prev.move(index, to)
                    if (next != null) {
                        assertEquals("$context move revision", prev.revision + 1, next.revision)
                        assertFalse("$context move while pending", prev.pending)
                        assertEquals("$context move size", prev.steps.size, next.steps.size)
                        val beforeCores = prev.steps.map { it.copy(requires = emptySet()) }
                            .sortedBy { it.toString() }
                        val afterCores = next.steps.map { it.copy(requires = emptySet()) }
                            .sortedBy { it.toString() }
                        assertEquals("$context move changed steps", beforeCores, afterCores)
                        assertWorkflowInvariants(next, "$context move")
                        wf = next
                    }
                }
                3 -> { // transition
                    val action = WorkflowAction.entries[r.nextInt(WorkflowAction.entries.size)]
                    val now = when (r.nextInt(6)) {
                        0 -> 0L
                        1 -> 1L
                        2 -> -1000L
                        3 -> Long.MAX_VALUE / 2
                        4 -> Long.MAX_VALUE
                        else -> r.nextLong(-5000L, 5000L)
                    }
                    val next = prev.transition(action, now)
                    if (next != null) {
                        assertEquals("$context $action revision", prev.revision + 1, next.revision)
                        assertWorkflowInvariants(next, "$context $action")
                        when (action) {
                            WorkflowAction.REMOVE -> {
                                assertFalse("$context REMOVE pending", prev.pending)
                                assertTrue("$context REMOVE empty", prev.steps.isNotEmpty())
                                assertEquals("$context REMOVE steps", prev.steps.dropLast(1), next.steps)
                            }
                            WorkflowAction.RESERVE -> {
                                assertFalse("$context RESERVE pending", prev.pending)
                                assertTrue("$context RESERVE steps empty", prev.steps.isNotEmpty())
                                assertTrue("$context RESERVE reservation", next.reservation.isNotEmpty())
                                assertEquals("$context RESERVE steps changed", prev.steps, next.steps)
                                assertEquals(StepEvent.RESERVED, next.history.lastOrNull()?.event)
                            }
                            WorkflowAction.VERIFY -> {
                                assertTrue("$context VERIFY not pending", prev.pending)
                                assertTrue("$context VERIFY empty", prev.steps.isNotEmpty())
                                assertEquals("$context VERIFY size", prev.steps.size - 1, next.steps.size)
                                assertEquals("$context VERIFY reservation", "", next.reservation)
                                assertEquals(StepEvent.VERIFIED, next.history.lastOrNull()?.event)
                            }
                            WorkflowAction.UNAVAILABLE, WorkflowAction.NOT_DONE -> {
                                assertTrue("$context $action not pending", prev.pending)
                                assertTrue("$context $action empty", prev.steps.isNotEmpty())
                                assertEquals("$context $action steps changed", prev.steps, next.steps)
                                assertEquals("$context $action reservation", "", next.reservation)
                                assertEquals(
                                    if (action == WorkflowAction.UNAVAILABLE) StepEvent.UNAVAILABLE else StepEvent.NOT_DONE,
                                    next.history.lastOrNull()?.event
                                )
                            }
                            WorkflowAction.CANCEL -> {
                                assertTrue("$context CANCEL empty", prev.steps.isNotEmpty())
                                assertTrue("$context CANCEL steps not cleared", next.steps.isEmpty())
                                assertEquals("$context CANCEL reservation", "", next.reservation)
                                assertEquals(StepEvent.CANCELLED, next.history.lastOrNull()?.event)
                            }
                            WorkflowAction.DISMISS -> {
                                assertTrue("$context DISMISS recent", next.recent.isEmpty())
                            }
                            WorkflowAction.LEARN -> {
                                assertEquals("$context LEARN toggle", !prev.learning, next.learning)
                                assertTrue("$context LEARN recent", next.recent.isEmpty())
                                assertTrue(
                                    "$context LEARN defaults samples",
                                    next.defaults.values.all { it.samples.isEmpty() }
                                )
                            }
                            WorkflowAction.ACCEPT -> {
                                assertTrue("$context ACCEPT without suggestion", prev.suggestion.isNotEmpty())
                                assertEquals("$context ACCEPT template", prev.suggestion, next.template)
                                assertEquals("$context ACCEPT previous", prev.template, next.previous)
                                assertTrue("$context ACCEPT recent", next.recent.isEmpty())
                            }
                            WorkflowAction.ROLLBACK -> {
                                assertEquals("$context ROLLBACK template", prev.previous, next.template)
                                assertTrue("$context ROLLBACK previous", next.previous.isEmpty())
                                assertTrue("$context ROLLBACK recent", next.recent.isEmpty())
                            }
                            WorkflowAction.FORGET -> {
                                assertTrue("$context FORGET history", next.history.isEmpty())
                                assertTrue("$context FORGET recent", next.recent.isEmpty())
                                assertTrue("$context FORGET defaults", next.defaults.isEmpty())
                                assertTrue("$context FORGET template", next.template.isEmpty())
                                assertTrue("$context FORGET previous", next.previous.isEmpty())
                                assertFalse("$context FORGET learning", next.learning)
                            }
                        }
                        wf = next
                    }
                }
                4 -> { // suggestion + record
                    wf.suggestion
                    val tool = NimTool.entries[r.nextInt(NimTool.entries.size)]
                    val event = StepEvent.entries[r.nextInt(StepEvent.entries.size)]
                    val next = prev.record(tool, event, r.nextLong())
                    assertEquals("$context record revision", prev.revision + 1, next.revision)
                    assertEquals("$context record steps", prev.steps, next.steps)
                    assertEquals("$context record last event", event, next.history.lastOrNull()?.event)
                    assertEquals("$context record last tool", tool, next.history.lastOrNull()?.tool)
                    assertWorkflowInvariants(next, "$context record")
                    wf = next
                }
                else -> { // random data class state then read-only getters
                    val random = ToolWorkflow(
                        steps = List(r.nextInt(0, 7)) { r.randomStep() },
                        reservation = if (r.nextBoolean()) r.randomText(20) else "",
                        identity = r.randomText(30),
                        revision = r.nextLong(),
                        history = List(r.nextInt(0, 30)) {
                            io.sunaro.app.core.letters.ToolRecord(
                                NimTool.entries[r.nextInt(NimTool.entries.size)],
                                StepEvent.entries[r.nextInt(StepEvent.entries.size)],
                                r.nextLong()
                            )
                        },
                        template = List(r.nextInt(0, 4)) { NimTool.entries[r.nextInt(NimTool.entries.size)] },
                        recent = List(r.nextInt(0, 20)) { NimTool.entries[r.nextInt(NimTool.entries.size)] },
                        previous = List(r.nextInt(0, 4)) { NimTool.entries[r.nextInt(NimTool.entries.size)] },
                        learning = r.nextBoolean()
                    )
                    random.suggestion
                    random.pending
                    val mutated = random.transition(
                        WorkflowAction.entries[r.nextInt(WorkflowAction.entries.size)],
                        r.nextLong()
                    )
                    if (mutated != null) {
                        if (mutated.steps.size > 5) {
                            fail("$context random malformed transition produced >5 steps")
                        }
                    }
                }
            }
            assertWorkflowInvariants(wf, "after round=$round")
        }
    }

    // ---------------------------------------------------------------------
    // 3. VisiblePage.difference fuzz
    // ---------------------------------------------------------------------

    @Test
    fun visiblePageDifferenceFuzz() {
        val r = Random(20_261_222)
        repeat(500) { round ->
            val pathA = if (r.nextInt(4) == 0) r.randomText(20) else "docs/" + r.nextInt(5)
            val pathB = if (r.nextInt(4) == 0) pathA else pathA + "/../x"
            val textA = r.randomText(if (r.nextInt(10) == 0) 1200 else 80)
            val textB = if (r.nextInt(5) == 0) textA else r.mutateText(textA)
            val pageA = VisiblePage(pathA, textA)
            val pageB = VisiblePage(pathB, textB)

            val diff = try {
                pageA.difference(pageB)
            } catch (t: Throwable) {
                fail("round=$round VisiblePage.difference threw ${t::class.simpleName}: ${t.message}")
                return@repeat
            }
            if (pathA != pathB || textA == textB) {
                assertNull("round=$round expected null diff", diff)
            } else {
                assertNotNull("round=$round differing same-path text returned null", diff)
                if (diff != null) {
                    assertTrue("round=$round before too long ${diff.before.length}", diff.before.length <= 200)
                    assertTrue("round=$round after too long ${diff.after.length}", diff.after.length <= 200)
                    assertFalse(
                        "round=$round before splits surrogate pair",
                        splitsSurrogatePair(textA, diff.before)
                    )
                    assertFalse(
                        "round=$round after splits surrogate pair",
                        splitsSurrogatePair(textB, diff.after)
                    )
                    assertTrue("round=$round before not substring of original", textA.contains(diff.before))
                    assertTrue("round=$round after not substring of next", textB.contains(diff.after))
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // 4. VisualMaterial pure text helpers fuzz
    // ---------------------------------------------------------------------

    @Test
    fun visualMaterialTextHelpersFuzz() {
        val r = Random(20_261_223)
        repeat(500) { round ->
            val text = r.randomText(if (r.nextInt(8) == 0) 1800 else 120)

            val normalized = VisualMaterial.readingText(text)
            if (text.none { it in '\u2F00'..'\u2FD5' }) {
                assertEquals("round=$round readingText changed non-Kangxi text", text, normalized)
            }
            assertEquals(
                "round=$round readingText not idempotent",
                normalized,
                VisualMaterial.readingText(normalized)
            )

            if (text.isBlank()) {
                val thrown = try {
                    VisualMaterial.extractedText(text)
                    null
                } catch (t: Throwable) {
                    t
                }
                assertTrue(
                    "round=$round extractedText blank should throw NeedsPagePreview, got $thrown",
                    thrown is VisualMaterial.NeedsPagePreview
                )
                if (thrown is VisualMaterial.NeedsPagePreview) {
                    assertTrue("round=$round scannedPdf flag", thrown.meta.scannedPdf)
                }
            } else {
                assertEquals("round=$round extractedText changed text", text, VisualMaterial.extractedText(text))
            }

            val limit = r.nextInt(0, 300)
            val initial = r.randomText(r.nextInt(0, limit + 80))
            val target = StringBuilder(initial)
            val chunk = r.randomText(r.nextInt(0, 200))
            val returned = VisualMaterial.appendWithinLimit(target, chunk, limit)
            assertEquals("round=$round appendWithinLimit return", target.length < limit, returned)
            if (initial.length <= limit) {
                assertTrue("round=$round appendWithinLimit overflowed limit", target.length <= limit)
            }
            val resultText = target.toString()
            assertTrue("round=$round appendWithinLimit lost prefix", resultText.startsWith(initial))
            val added = resultText.length - initial.length
            assertTrue("round=$round appendWithinLimit negative added", added >= 0)
            assertTrue(
                "round=$round appendWithinLimit added too much",
                added <= minOf(maxOf(0, limit - initial.length), chunk.length)
            )
            assertEquals(
                "round=$round appendWithinLimit wrong suffix",
                initial + chunk.take(added),
                resultText
            )

            val cap = r.nextInt(0, 300)
            val capped = VisualMaterial.cappedReply(text, cap)
            assertEquals(
                "round=$round cappedReply mismatch",
                text.take(cap).dropLastWhile(Char::isHighSurrogate),
                capped
            )
            assertTrue("round=$round cappedReply over limit", capped.length <= cap)
            assertFalse(
                "round=$round cappedReply ends high surrogate",
                capped.isNotEmpty() && capped.last().isHighSurrogate()
            )
            assertTrue("round=$round cappedReply not prefix", text.take(cap).startsWith(capped))
        }
    }

    // ---------------------------------------------------------------------
    // 5. VisualMaterial.readPages fuzz
    // ---------------------------------------------------------------------

    @Test
    fun visualMaterialReadPagesFuzz() {
        val allBlank = try {
            VisualMaterial.readPages(3, "orig") { listOf(" ", "\t") }
            null
        } catch (t: Throwable) {
            t
        }
        assertTrue("all blank should throw NeedsPagePreview", allBlank is VisualMaterial.NeedsPagePreview)
        if (allBlank is VisualMaterial.NeedsPagePreview) {
            assertEquals(listOf(1, 2, 3), allBlank.meta.missingTextPages)
            assertTrue(allBlank.meta.scannedPdf)
        }

        val tooMany = try {
            VisualMaterial.readPages(101, "orig") { emptyList() }
            null
        } catch (t: Throwable) {
            t
        }
        assertTrue("101 pages should throw TooManyPages", tooMany is ProjectDocument.TooManyPages)
        if (tooMany is ProjectDocument.TooManyPages) {
            assertEquals(100, tooMany.limit)
        }

        val negative = try {
            VisualMaterial.readPages(-1, "orig") { error("must not load") }
            null
        } catch (t: Throwable) {
            t
        }
        assertTrue("negative pages should throw IllegalArgumentException", negative is IllegalArgumentException)

        val simple = VisualMaterial.readPages(2, "source") { index ->
            if (index == 0) listOf("Hello") else listOf("世界")
        }
        assertTrue(simple.matches("source"))
        val simpleText = simple.sections.joinToString("")
        assertTrue(simpleText.contains("[PDF 1]"))
        assertTrue(simpleText.contains("Hello"))
        assertTrue(simpleText.contains("[PDF 2]"))
        assertTrue(simpleText.contains("世界"))
        assertFalse(simple.meta.scannedPdf)

        val r = Random(20_261_224)
        repeat(300) { round ->
            val count = when (r.nextInt(12)) {
                0 -> 0
                1 -> 100
                2 -> 101
                3 -> -1
                4 -> -5
                else -> r.nextInt(1, 7)
            }
            val pageBlocks = List(maxOf(0, minOf(count, 8))) {
                val n = r.nextInt(0, 3)
                List(n) {
                    r.randomText(if (r.nextInt(20) == 0) 1800 else 40)
                }
            }
            val prior = if (r.nextBoolean()) "orig-$round" else r.randomText(20)
            try {
                val doc = VisualMaterial.readPages(count, prior) { index ->
                    if (index < pageBlocks.size) pageBlocks[index]
                    else listOf(if (r.nextBoolean()) "p$index" else " ")
                }
                assertTrue("round=$round matches original", doc.matches(prior))
                assertTrue("round=$round empty sections", doc.sections.isNotEmpty())
                assertFalse("round=$round scanned flag", doc.meta.scannedPdf)
                assertTrue(
                    "round=$round sections exceed MAX_BYTES",
                    doc.sections.sumOf { it.length } <= ProjectDocument.MAX_BYTES
                )
            } catch (t: Throwable) {
                val allowed = t is IllegalArgumentException ||
                    t is VisualMaterial.NeedsPagePreview ||
                    t is ProjectDocument.Oversize ||
                    t is ProjectDocument.Unsupported ||
                    t is ProjectDocument.Empty
                assertTrue(
                    "round=$round count=$count unexpected ${t::class.qualifiedName}: ${t.message}",
                    allowed
                )
            }
        }
    }

    // ---------------------------------------------------------------------
    // 6. VoiceDraft state machine fuzz
    // ---------------------------------------------------------------------

    private fun isValidAddition(value: String): Boolean =
        value.isNotBlank() && value.length <= 600 &&
            value.none { it.isISOControl() && it !in "\t\n\r" } &&
            runCatching { value.encodeToByteArray(throwOnInvalidSequence = true) }.isSuccess

    @Test
    fun voiceDraftStateMachineFuzz() {
        val r = Random(20_261_225)
        val confirms = setOf("确认发送", "确认发送这封邮件")

        repeat(500) { round ->
            val draft = VoiceDraft()
            var open = false
            var closed = false
            var action: VoiceDraft.Action? = null
            var token = 0
            var segments = ""

            repeat(r.nextInt(1, 14)) { step ->
                val context = "round=$round step=$step open=$open closed=$closed action=$action"
                when (r.nextInt(5)) {
                    0 -> { // begin
                        if (!closed && !open) {
                            val nextToken = draft.begin()
                            assertEquals("$context begin token", token + 1, nextToken)
                            assertEquals("$context exposed token", nextToken, draft.token)
                            token = nextToken
                            open = true
                            action = null
                        } else {
                            try {
                                draft.begin()
                                fail("$context begin should reject closed/open state")
                            } catch (_: IllegalStateException) {
                                // expected guard
                            }
                        }
                    }
                    1 -> { // request
                        val next = VoiceDraft.Action.entries[r.nextInt(VoiceDraft.Action.entries.size)]
                        val shouldSucceed = open && !closed && action == null
                        val actual = draft.request(next)
                        assertEquals("$context request", shouldSucceed, actual)
                        if (actual) action = next
                    }
                    2 -> { // finish
                        val id = if (r.nextInt(4) == 0) token + r.nextInt(-1, 2) else token
                        val words: String? = when (r.nextInt(7)) {
                            0 -> null
                            1 -> r.randomText(10)
                            2 -> " ".repeat(r.nextInt(0, 5))
                            3 -> "x".repeat(r.nextInt(590, 620))
                            4 -> r.randomText(700)
                            5 -> r.randomText(580)
                            else -> r.randomText(120)
                        }
                        val shouldAcceptCall = open && !closed && id == token
                        val res = draft.finish(id, words)
                        if (!shouldAcceptCall) {
                            assertNull("$context finish with invalid id/state", res)
                        } else {
                            open = false
                            val addition = words?.trim().orEmpty()
                            if (!isValidAddition(addition)) {
                                closed = true
                                val expected = segments.takeIf { it.isNotBlank() }
                                    ?.let { VoiceDraft.Result(it, false) }
                                assertEquals("$context invalid finish review", expected, res)
                            } else {
                                val joined = if (segments.isEmpty()) addition else segments + "\n" + addition
                                if (joined.length > 600) {
                                    closed = true
                                    val expected = segments.takeIf { it.isNotBlank() }
                                        ?.let { VoiceDraft.Result(it, false) }
                                    assertEquals("$context joined overflow review", expected, res)
                                } else {
                                    segments = joined
                                    if (action == VoiceDraft.Action.PAUSE) {
                                        assertNull("$context pause returned result", res)
                                    } else {
                                        closed = true
                                        val send = action == VoiceDraft.Action.SEND &&
                                            segments.trim() !in confirms
                                        assertEquals(
                                            "$context finish result",
                                            VoiceDraft.Result(segments, send),
                                            res
                                        )
                                    }
                                }
                            }
                        }
                        if (res != null) {
                            assertTrue("$context blank result", res.text.isNotBlank())
                            assertTrue("$context result too long", res.text.length <= 600)
                            assertTrue(
                                "$context result has control char",
                                res.text.none { it.isISOControl() && it !in "\t\n\r" }
                            )
                            assertTrue(
                                "$context result invalid UTF-16",
                                runCatching {
                                    res.text.encodeToByteArray(throwOnInvalidSequence = true)
                                }.isSuccess
                            )
                        }
                    }
                    3 -> { // review
                        val send = r.nextBoolean()
                        val shouldReturn = !closed && !open
                        val res = draft.review(send)
                        if (!shouldReturn) {
                            assertNull("$context review while open/closed", res)
                        } else {
                            closed = true
                            val expectsSend = send && segments.trim() !in confirms
                            val expected = segments.takeIf { it.isNotBlank() }
                                ?.let { VoiceDraft.Result(it, expectsSend) }
                            assertEquals("$context review result", expected, res)
                        }
                    }
                    else -> { // cancel
                        draft.cancel()
                        closed = true
                        open = false
                        segments = ""
                        assertNull("$context review after cancel", draft.review(true))
                        assertNull("$context finish after cancel", draft.finish(token, "x"))
                        assertFalse("$context request after cancel", draft.request(VoiceDraft.Action.SEND))
                    }
                }
                assertEquals("$context token stable", token, draft.token)
            }
        }
    }

    // ---------------------------------------------------------------------
    // 7. Targeted boundary defect probes (exposes real/potential defects)
    // ---------------------------------------------------------------------

    @Test
    fun edgeBoundaryDefectsProbe() {
        val failures = mutableListOf<String>()
        fun probe(name: String, condition: () -> Boolean) {
            try {
                if (!condition()) failures += name
            } catch (t: Throwable) {
                failures += "$name -> threw ${t::class.simpleName}: ${t.message}"
            }
        }

        probe("ToolPlan.conflict: Long addition overflow misses an overlapping slot near Long.MAX_VALUE") {
            val start = Long.MAX_VALUE - 1_000L
            ToolPlan.conflict(start, listOf(BusySlot(start - 1_000L, Long.MAX_VALUE))) == true
        }

        probe("ToolWorkflow.transition(CANCEL): stale pending state without steps cannot be cancelled") {
            val stale = ToolWorkflow(reservation = "reserved", steps = emptyList())
            val next = stale.transition(WorkflowAction.CANCEL, 0L)
            next != null && next.reservation.isEmpty() && !next.pending
        }

        probe("ToolWorkflow.transition: revision wraps at Long.MAX_VALUE") {
            val prev = ToolWorkflow(revision = Long.MAX_VALUE)
            val next = prev.transition(WorkflowAction.DISMISS, 0L)
            next != null && next.revision >= prev.revision
        }

        probe("VisualMaterial.cappedReply: negative limit throws IllegalArgumentException") {
            try {
                VisualMaterial.cappedReply("abc", -1)
                true
            } catch (_: IllegalArgumentException) {
                false
            }
        }

        probe("VisualMaterial.appendWithinLimit: Int.MIN_VALUE limit overflows and appends data") {
            val sb = StringBuilder("x")
            val returned = VisualMaterial.appendWithinLimit(sb, "abcdef", Int.MIN_VALUE)
            sb.length == 1 && !returned
        }

        probe("VisualMaterial.readPages: boundary overflow reports InputTooLarge instead of OutputTooLarge") {
            val block = "a".repeat(ProjectDocument.MAX_BYTES - 8)
            try {
                VisualMaterial.readPages(1, "orig") { listOf(block) }
                false
            } catch (_: ProjectDocument.OutputTooLarge) {
                true
            } catch (_: ProjectDocument.InputTooLarge) {
                false
            }
        }

        probe("VisiblePage.difference: surrogate-only difference yields non-null but identical samples") {
            val a = VisiblePage("a", "\uDC00")
            val b = VisiblePage("a", "\uDC01")
            val diff = a.difference(b)
            diff == null || diff.before != diff.after
        }

        probe("VisiblePage.difference: trailing unpaired high surrogate difference is erased from samples") {
            val a = VisiblePage("a", "a".repeat(1000) + "\uD800")
            val b = VisiblePage("a", "a".repeat(1000) + "\uD801")
            val diff = a.difference(b)
            diff == null || diff.before != diff.after
        }

        probe("VoiceDraft: punctuation variant of confirmation phrase can send") {
            val draft = VoiceDraft()
            val id = draft.begin()
            draft.request(VoiceDraft.Action.SEND)
            val res = draft.finish(id, "确认发送。")
            res != null && !res.send
        }

        probe("VoiceDraft: multi-segment transcript ending in confirmation phrase can send") {
            val draft = VoiceDraft()
            val first = draft.begin()
            draft.request(VoiceDraft.Action.PAUSE)
            draft.finish(first, "你好")
            val second = draft.begin()
            draft.request(VoiceDraft.Action.SEND)
            val res = draft.finish(second, "确认发送")
            res != null && !res.send
        }

        if (failures.isNotEmpty()) {
            fail("Boundary defects (${failures.size}):\n" + failures.joinToString("\n"))
        }
    }

    /** True only when every occurrence of [sample] inside [source] cuts a valid surrogate pair. */
    private fun splitsSurrogatePair(source: String, sample: String): Boolean {
        if (sample.isEmpty()) return false
        var index = source.indexOf(sample)
        if (index < 0) return false
        while (index >= 0) {
            val cutsStart = sample.first().isLowSurrogate() &&
                index > 0 && source[index - 1].isHighSurrogate()
            val end = index + sample.length
            val cutsEnd = sample.last().isHighSurrogate() &&
                end < source.length && source[end].isLowSurrogate()
            if (!cutsStart && !cutsEnd) return false
            index = source.indexOf(sample, index + 1)
        }
        return true
    }

    private fun escape(value: String): String = buildString {
        for (ch in value.take(160)) {
            when {
                ch == '\n' -> append("\\n")
                ch == '\r' -> append("\\r")
                ch == '\t' -> append("\\t")
                ch.isISOControl() || ch.isSurrogate() -> append("\\u%04x".format(ch.code))
                else -> append(ch)
            }
        }
    }
}
