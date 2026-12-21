// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.ui.notebook.NoteReviewResult
import io.sunaro.app.ui.notebook.commitNoteReview
import io.sunaro.app.ui.notebook.notePreviewChunks
import io.sunaro.app.ui.notebook.noteTextParts
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * T44_UiMarkdownShareNotebook fuzz suite.
 *
 * Pure-JVM targets from the assigned fragment:
 * - ui/notebook/NoteReview.kt: noteTextParts(), commitNoteReview()
 * - ui/notebook/NotebookEditor.kt: notePreviewChunks()
 * - ui/notebook/NotebookSkillsSheet.kt: NotebookSkill.displayTitle/displayDetails are @Composable
 *   and only branch on public skill metadata + stringResource, covered by static audit.
 * - ui/components/SimpleMarkdownView.kt: private parseInlineMarkdown()/ORDERED_LIST_REGEX are
 *   Compose/Color-bound (static audit only).
 * - ui/components, ui/share and ui/notebook/NoteExporter.kt: Compose or Android Framework
 *   (Context/Bitmap/Uri/Intent) bound, covered by staticAuditMarker + report audit.
 *
 * No Android Framework class (Context/Bitmap/Uri/Log) is instantiated here.
 */
class Fuzz_T44_UiMarkdownShareNotebook_Test {

    private val weirdPieces = listOf(
        "", " ", "\t", "\n", "\r", "\r\n", "\u0000", "\u0001\u001F\u007F",
        "\u202E", "\u200F", "\uFEFF", "\uFFFD", "\uD800", "\uDC00",
        "😀", "🌅", "👨‍👩‍👧‍👦", "𝕏", "文", "我", "a", "Z", "0",
        "```", "```kt", "```json", "````", "  ```", "~~~", "---", "***",
        "# ", "## ", "### ", "> ", "- [ ] ", "- [x] ", "- ", "* ",
        "1. ", "999999999999999999999999. ", "[", "]", "(", ")", "**", "~~", "`",
        "<mood:happy>", "<mood:\u0000>", "../", "..\\", "/etc/passwd",
        "<script>alert(1)</script>", "\"}\\{[]", "\\", "'", "&amp;"
    )

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    private fun describe(s: String, max: Int = 96): String {
        val sb = StringBuilder()
        var i = 0
        while (i < s.length && i < max) {
            val c = s[i]
            when {
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c == '\u0000' -> sb.append("\\0")
                c.code < 0x20 || c.code == 0x7F -> {
                    sb.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                }
                else -> sb.append(c)
            }
            i++
        }
        if (s.length > max) sb.append("...(").append(s.length).append(" chars)")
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

    private fun randomWeirdText(rnd: Random, targetLen: Int): String {
        if (targetLen <= 0) return ""
        val sb = StringBuilder()
        while (sb.length < targetLen) {
            when (rnd.nextInt(9)) {
                0 -> sb.append(rnd.nextInt(0x20, 0x7F).toChar())
                1 -> sb.append(rnd.nextInt(0x80, 0x800).toChar())
                2 -> sb.append(weirdPieces[rnd.nextInt(weirdPieces.size)])
                3 -> sb.append('\uD83D')
                4 -> sb.append('\uDE00')
                5 -> sb.append('\n')
                6 -> sb.append("\r\n")
                7 -> sb.append('\u202E')
                else -> sb.append(weirdPieces[rnd.nextInt(weirdPieces.size)])
            }
        }
        return sb.toString()
    }

    private fun randomMarkdownLine(rnd: Random): String = when (rnd.nextInt(14)) {
        0 -> "```"
        1 -> listOf("```kt", "```json", "```md", "````")[rnd.nextInt(4)]
        2 -> "  ".repeat(1 + rnd.nextInt(3)) + "```"
        3 -> "```` "
        4 -> ""
        5 -> " ".repeat(1 + rnd.nextInt(5))
        6 -> "# " + randomWeirdText(rnd, rnd.nextInt(0, 24))
        7 -> "- [ ] " + randomWeirdText(rnd, rnd.nextInt(0, 24))
        8 -> "1. " + randomWeirdText(rnd, rnd.nextInt(0, 24))
        9 -> randomWeirdText(rnd, rnd.nextInt(0, 40))
        10 -> randomWeirdText(rnd, rnd.nextInt(64, 320))
        11 -> "paragraph " + rnd.nextLong().toString(36)
        12 -> "> " + randomWeirdText(rnd, rnd.nextInt(0, 16))
        else -> "  ```" + listOf("", "py", " ")[rnd.nextInt(3)]
    }

    private fun assertNoteTextPartsInvariants(input: String, label: String) {
        val parts = try {
            noteTextParts(input)
        } catch (t: Throwable) {
            throw AssertionError(
                "$label noteTextParts threw ${t::class.java.name}: ${t.message}; input=${describe(input)}",
                t
            )
        }
        if (input.isEmpty()) {
            assertTrue("$label empty input must produce no chunks, got ${parts.size}", parts.isEmpty())
            return
        }
        assertTrue("$label non-empty input must produce chunks", parts.isNotEmpty())
        assertEquals("$label chunk concatenation must round-trip", input, parts.joinToString(""))
        var offset = 0
        for ((index, chunk) in parts.withIndex()) {
            assertTrue("$label chunk $index is empty", chunk.isNotEmpty())
            assertTrue(
                "$label chunk $index too long: len=${chunk.length} input=${describe(input)}",
                chunk.length <= 1025
            )
            val newlines = chunk.count { it == '\n' }
            assertTrue(
                "$label chunk $index has too many newlines: $newlines input=${describe(input)}",
                newlines <= 24
            )
            if (offset > 0) {
                assertFalse(
                    "$label chunk $index splits a surrogate pair at $offset input=${describe(input)}",
                    input[offset - 1].isHighSurrogate() && input[offset].isLowSurrogate()
                )
            }
            val end = offset + chunk.length
            if (end < input.length) {
                assertFalse(
                    "$label chunk $index splits CRLF at $end input=${describe(input)}",
                    input[end - 1] == '\r' && input[end] == '\n'
                )
            }
            offset = end
        }
        assertEquals("$label chunk lengths must sum to input length", input.length, offset)
    }

    private fun assertPreviewChunksInvariants(source: String, label: String) {
        val parts = try {
            notePreviewChunks(source)
        } catch (t: Throwable) {
            throw AssertionError(
                "$label notePreviewChunks threw ${t::class.java.name}: ${t.message}; len=${source.length}; input=${describe(source)}",
                t
            )
        }
        if (source.isBlank()) {
            assertTrue("$label blank source must produce no chunks, got ${parts.size}", parts.isEmpty())
            return
        }
        assertTrue("$label every chunk must be non-blank", parts.all { it.isNotBlank() })
        val normalized = source.replace("\r\n", "\n").replace('\r', '\n')
        var pos = 0
        for ((index, chunk) in parts.withIndex()) {
            while (pos < normalized.length && !normalized.startsWith(chunk, pos)) {
                if (!normalized[pos].isWhitespace()) {
                    throw AssertionError(
                        "$label chunk $index content mismatch at $pos; input=${describe(source)} chunk=${describe(chunk)}"
                    )
                }
                pos++
            }
            if (!normalized.startsWith(chunk, pos)) {
                throw AssertionError(
                    "$label chunk $index missing from source; input=${describe(source)} chunk=${describe(chunk)}"
                )
            }
            pos += chunk.length
            if (index != parts.lastIndex && pos < normalized.length && normalized[pos] == '\n') pos++
        }
        while (pos < normalized.length) {
            if (!normalized[pos].isWhitespace()) {
                throw AssertionError("$label trailing non-whitespace content at $pos; input=${describe(source)}")
            }
            pos++
        }

        var fenceOpen = false
        for ((index, chunk) in parts.withIndex()) {
            assertFalse("$label chunk $index starts inside a fenced code block", fenceOpen)
            for (line in chunk.lines()) {
                if (line.trimStart().startsWith("```")) fenceOpen = !fenceOpen
            }
            if (index != parts.lastIndex) {
                assertFalse("$label chunk $index splits a fenced code block", fenceOpen)
            }
        }

        if (!hasUnpairedSurrogate(source)) {
            for ((index, chunk) in parts.withIndex()) {
                assertFalse(
                    "$label chunk $index introduced a split surrogate pair input=${describe(source)}",
                    hasUnpairedSurrogate(chunk)
                )
            }
        }
    }

    // ---------------------------------------------------------------------
    // 1. noteTextParts random Unicode / control-char fuzz
    // ---------------------------------------------------------------------
    @Test
    fun noteTextParts_fuzzRandomUnicodeInvariants() {
        val rnd = Random(44001)
        var nonEmptyRounds = 0
        repeat(500) { round ->
            val target = when (rnd.nextInt(10)) {
                0 -> 0
                1 -> rnd.nextInt(1, 16)
                2 -> rnd.nextInt(900, 1120)
                3 -> rnd.nextInt(2000, 2200)
                4 -> rnd.nextInt(2000, 6000)
                else -> rnd.nextInt(0, 700)
            }
            val generated = randomWeirdText(rnd, target)
            val input = if (rnd.nextInt(12) == 0 && generated.isNotEmpty()) {
                generated.substring(0, rnd.nextInt(generated.length + 1))
            } else {
                generated
            }
            assertNoteTextPartsInvariants(input, "round=$round seed=44001")
            if (input.isNotEmpty()) nonEmptyRounds++
        }
        assertTrue("expected mostly non-empty fuzz rounds, got $nonEmptyRounds", nonEmptyRounds > 300)
    }

    // ---------------------------------------------------------------------
    // 2. noteTextParts targeted boundary matrix + mutation
    // ---------------------------------------------------------------------
    @Test
    fun noteTextParts_targetedBoundariesAndSurrogatePairs() {
        val rnd = Random(44002)
        val bases = ArrayList<String>()
        for (offset in 1018..1026) {
            val prefix = "a".repeat(offset)
            bases += prefix + "😀" + "b".repeat(30)
            bases += prefix + "\r\n" + "c".repeat(30)
            bases += prefix + "\n" + "d".repeat(30)
            bases += prefix + "\r" + "e".repeat(30)
            bases += prefix + "\uD83D" + "f".repeat(30)
            bases += prefix + "\uDE00" + "g".repeat(30)
            bases += prefix + "文" + "h".repeat(30)
        }
        bases += "😀".repeat(700)
        bases += ("a".repeat(1022) + "😀").repeat(3)
        bases += "\r\n".repeat(30) + "x"
        bases += "\n".repeat(30) + "y"
        bases += "\r".repeat(30) + "z"
        bases += "\u202E" + "文".repeat(1500) + "\u200F"
        bases += "\u0000".repeat(1024) + "😀" + "\u0000".repeat(50)
        bases += "a".repeat(1023) + "👨‍👩‍👧‍👦" + "b".repeat(1023) + "🌅"

        val explicit = noteTextParts("a".repeat(1023) + "😀" + "b".repeat(30))
        assertEquals(1025, explicit.first().length)
        assertTrue(explicit.first().endsWith("😀"))
        assertFalse(explicit.drop(1).any { it.firstOrNull()?.isLowSurrogate() == true })

        val explicitCrlf = noteTextParts("a".repeat(1023) + "\r\n" + "b".repeat(30))
        assertEquals(1025, explicitCrlf.first().length)
        assertTrue(explicitCrlf.first().endsWith("\r\n"))

        repeat(300) { round ->
            val base = bases[rnd.nextInt(bases.size)]
            val input = when (rnd.nextInt(6)) {
                0 -> base
                1 -> {
                    val idx = rnd.nextInt(base.length + 1)
                    base.substring(0, idx) + weirdPieces[rnd.nextInt(weirdPieces.size)] + base.substring(idx)
                }
                2 -> {
                    val idx = rnd.nextInt(base.length)
                    base.removeRange(idx, minOf(base.length, idx + rnd.nextInt(1, 6)))
                }
                3 -> base + randomWeirdText(rnd, rnd.nextInt(0, 240))
                4 -> {
                    val idx = rnd.nextInt(base.length)
                    base.substring(0, idx) + randomWeirdText(rnd, 1) + base.substring(idx + 1)
                }
                else -> base.take(rnd.nextInt(base.length + 1))
            }
            assertNoteTextPartsInvariants(input, "round=$round seed=44002 base=${describe(base, 48)}")
        }
    }

    // ---------------------------------------------------------------------
    // 3. notePreviewChunks fence / round-trip fuzz
    // ---------------------------------------------------------------------
    @Test
    fun notePreviewChunks_fuzzFenceAndRoundTrip() {
        val rnd = Random(44003)
        val separators = arrayOf("\n", "\r\n", "\r")
        repeat(450) { round ->
            val lineCount = when (rnd.nextInt(10)) {
                0 -> 0
                1 -> rnd.nextInt(1, 5)
                2 -> rnd.nextInt(20, 30)
                3 -> rnd.nextInt(70, 120)
                4 -> rnd.nextInt(240, 320)
                else -> rnd.nextInt(0, 80)
            }
            val sep = separators[rnd.nextInt(separators.size)]
            val source0 = List(lineCount) { randomMarkdownLine(rnd) }.joinToString(sep)
            var source = source0
            if (rnd.nextInt(8) == 0 && source.isNotEmpty()) {
                val idx = rnd.nextInt(source.length)
                source = source.substring(0, idx) + weirdPieces[rnd.nextInt(weirdPieces.size)] + source.substring(idx + 1)
            }
            if (rnd.nextInt(13) == 0) {
                source = source.take(rnd.nextInt(source.length + 1))
            }
            assertPreviewChunksInvariants(source, "round=$round seed=44003 lines=$lineCount sep=${describe(sep)}")
        }
    }

    // ---------------------------------------------------------------------
    // 4. notePreviewChunks targeted fences / line endings / weird payloads
    // ---------------------------------------------------------------------
    @Test
    fun notePreviewChunks_targetedFenceLineEndingAndWeirdCases() {
        val rnd = Random(44004)
        val bases = ArrayList<String>()
        bases += ""
        bases += " \n\t\n".repeat(100)
        bases += "\u0000".repeat(50)
        bases += List(23) { "line $it" }.joinToString("\n") + "\n```\n" +
            List(40) { "code $it" }.joinToString("\n") + "\n```\n" +
            List(30) { "after $it" }.joinToString("\n")
        bases += "```\n" + List(120) { "inside $it" }.joinToString("\n")
        bases += List(24) { "a$it" }.joinToString("\r\n") + "\r\n```\r\n" +
            List(30) { "b$it" }.joinToString("\r\n")
        bases += "a".repeat(5000)
        bases += "🌅".repeat(2000)
        bases += "\u202E" + "rtl " + "\u200F" + "\u0007".repeat(100)
        bases += (0 until 100).joinToString("\n") { if (it % 25 == 0) "   ```" else "text $it" }
        bases += (0 until 50).joinToString("\r") { if (it % 17 == 0) "```" else "cr-line $it" }
        bases += "\uD83D\uDE00\n".repeat(60) + "tail\uD83D"
        for (n in 21..26) {
            bases += List(n) { "p$it" }.joinToString("\n") + "\n```kotlin\n" +
                List(30) { "c$it" }.joinToString("\n") + "\n```\n" +
                List(30) { "q$it" }.joinToString("\n")
        }

        repeat(300) { round ->
            var source = bases[rnd.nextInt(bases.size)]
            when (rnd.nextInt(5)) {
                0 -> {
                    if (source.isNotEmpty()) {
                        val idx = rnd.nextInt(source.length)
                        source = source.removeRange(idx, minOf(source.length, idx + rnd.nextInt(1, 8)))
                    }
                }
                1 -> {
                    val idx = rnd.nextInt(source.length + 1)
                    source = source.substring(0, idx) + weirdPieces[rnd.nextInt(weirdPieces.size)] + source.substring(idx)
                }
                2 -> {
                    if (source.isNotEmpty()) {
                        val idx = rnd.nextInt(source.length)
                        source = source.substring(0, idx) + randomWeirdText(rnd, 1) + source.substring(idx + 1)
                    }
                }
                3 -> source += randomWeirdText(rnd, rnd.nextInt(0, 160))
                else -> {
                    if (source.isNotEmpty()) source = source.take(rnd.nextInt(source.length + 1))
                }
            }
            assertPreviewChunksInvariants(source, "round=$round seed=44004 baseLen=${source.length}")
        }

        val openFence = "  ```\n" + "x\n".repeat(80)
        assertEquals(listOf(openFence), notePreviewChunks(openFence))
        assertTrue(notePreviewChunks(" \n\t\r\n".repeat(200)).isEmpty())
        val fenceAt24 = List(23) { "l$it" }.joinToString("\n") + "\n```\n" +
            List(30) { "c$it" }.joinToString("\n") + "\n```"
        assertEquals(1, notePreviewChunks(fenceAt24).size)

        val hugeSingleLine = "x".repeat(100_000)
        val hugeParts = notePreviewChunks(hugeSingleLine)
        assertTrue(hugeParts.isNotEmpty())
        assertTrue(hugeParts.all { it.length <= 2048 })
        assertEquals(hugeSingleLine, hugeParts.joinToString(""))

        val surrogateBoundary = "a".repeat(2047) + "😀" + "b".repeat(10)
        val surrogateParts = notePreviewChunks(surrogateBoundary)
        assertEquals(surrogateBoundary, surrogateParts.joinToString(""))
        assertTrue(surrogateParts.none { hasUnpairedSurrogate(it) })

        val fenceBoundary = "a".repeat(2046) + "  ```" + "b".repeat(3000)
        val fenceBoundaryParts = notePreviewChunks(fenceBoundary)
        assertEquals(fenceBoundary, fenceBoundaryParts.joinToString(""))
        assertTrue(fenceBoundaryParts.all { it.length <= 2048 })
        assertTrue(fenceBoundaryParts.none { it.trimStart().startsWith("```") })
    }

    // ---------------------------------------------------------------------
    // 5. commitNoteReview state-machine transition fuzz
    // ---------------------------------------------------------------------
    @Test
    fun commitNoteReview_fuzzStateMachineTransitions() = runTest {
        val rnd = Random(44005)
        repeat(400) { round ->
            val currentResults = BooleanArray(4) { rnd.nextBoolean() }
            val saveResult = rnd.nextBoolean()
            var currentCalls = 0
            var saveCalls = 0
            var applyCalls = 0
            val events = ArrayList<String>(4)
            val result = commitNoteReview(
                current = {
                    val value = currentResults[currentCalls.coerceAtMost(currentResults.lastIndex)]
                    currentCalls++
                    events += "current:$value"
                    value
                },
                saveOriginal = {
                    saveCalls++
                    events += "save:$saveResult"
                    saveResult
                },
                apply = {
                    applyCalls++
                    events += "apply"
                }
            )
            val label = "round=$round current=${currentResults.take(2).toList()} save=$saveResult events=$events"
            val first = currentResults[0]
            assertTrue("$label apply called more than once", applyCalls <= 1)
            when {
                !first -> {
                    assertEquals(label, NoteReviewResult.CHANGED, result)
                    assertEquals("$label currentCalls", 1, currentCalls)
                    assertEquals("$label saveCalls", 0, saveCalls)
                    assertEquals("$label applyCalls", 0, applyCalls)
                    assertEquals(label, listOf("current:false"), events)
                }
                !saveResult -> {
                    assertEquals(label, NoteReviewResult.SAVE_FAILED, result)
                    assertEquals("$label currentCalls", 1, currentCalls)
                    assertEquals("$label saveCalls", 1, saveCalls)
                    assertEquals("$label applyCalls", 0, applyCalls)
                    assertEquals(label, listOf("current:true", "save:false"), events)
                }
                !currentResults[1] -> {
                    assertEquals(label, NoteReviewResult.CHANGED, result)
                    assertEquals("$label currentCalls", 2, currentCalls)
                    assertEquals("$label saveCalls", 1, saveCalls)
                    assertEquals("$label applyCalls", 0, applyCalls)
                    assertEquals(label, listOf("current:true", "save:true", "current:false"), events)
                }
                else -> {
                    assertEquals(label, NoteReviewResult.APPLIED, result)
                    assertEquals("$label currentCalls", 2, currentCalls)
                    assertEquals("$label saveCalls", 1, saveCalls)
                    assertEquals("$label applyCalls", 1, applyCalls)
                    assertEquals(label, listOf("current:true", "save:true", "current:true", "apply"), events)
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // 6. commitNoteReview throwing callbacks / stale-snapshot fuzz
    // ---------------------------------------------------------------------
    @Test
    fun commitNoteReview_fuzzExceptionsAndStaleCallbacks() = runTest {
        val rnd = Random(44006)
        repeat(350) { round ->
            val firstCurrent = rnd.nextInt(5) != 0
            val saveThrows = rnd.nextInt(4) == 0
            val saveResult = rnd.nextBoolean()
            val secondCurrent = rnd.nextBoolean()
            val applyThrows = rnd.nextInt(5) == 0
            var currentCalls = 0
            var saveCalls = 0
            var applyCalls = 0
            val outcome = runCatching {
                commitNoteReview(
                    current = {
                        val value = if (currentCalls == 0) firstCurrent else secondCurrent
                        currentCalls++
                        value
                    },
                    saveOriginal = {
                        saveCalls++
                        if (saveThrows) throw IllegalStateException("fuzz-save-$round")
                        saveResult
                    },
                    apply = {
                        applyCalls++
                        if (applyThrows) throw IllegalArgumentException("fuzz-apply-$round")
                    }
                )
            }
            val label = "round=$round first=$firstCurrent saveThrows=$saveThrows save=$saveResult " +
                "second=$secondCurrent applyThrows=$applyThrows calls=$currentCalls/$saveCalls/$applyCalls"
            assertTrue("$label apply called more than once", applyCalls <= 1)
            when {
                !firstCurrent -> {
                    assertEquals(label, NoteReviewResult.CHANGED, outcome.getOrNull())
                    assertNull("$label unexpected exception", outcome.exceptionOrNull())
                    assertEquals("$label currentCalls", 1, currentCalls)
                    assertEquals("$label saveCalls", 0, saveCalls)
                    assertEquals("$label applyCalls", 0, applyCalls)
                }
                saveThrows -> {
                    assertTrue(
                        "$label save exception must propagate, got ${outcome.exceptionOrNull()}",
                        outcome.exceptionOrNull() is IllegalStateException
                    )
                    assertEquals("$label currentCalls", 1, currentCalls)
                    assertEquals("$label saveCalls", 1, saveCalls)
                    assertEquals("$label applyCalls", 0, applyCalls)
                }
                !saveResult -> {
                    assertEquals(label, NoteReviewResult.SAVE_FAILED, outcome.getOrNull())
                    assertNull("$label unexpected exception", outcome.exceptionOrNull())
                    assertEquals("$label currentCalls", 1, currentCalls)
                    assertEquals("$label saveCalls", 1, saveCalls)
                    assertEquals("$label applyCalls", 0, applyCalls)
                }
                !secondCurrent -> {
                    assertEquals(label, NoteReviewResult.CHANGED, outcome.getOrNull())
                    assertNull("$label unexpected exception", outcome.exceptionOrNull())
                    assertEquals("$label currentCalls", 2, currentCalls)
                    assertEquals("$label saveCalls", 1, saveCalls)
                    assertEquals("$label applyCalls", 0, applyCalls)
                }
                applyThrows -> {
                    assertTrue(
                        "$label apply exception must propagate, got ${outcome.exceptionOrNull()}",
                        outcome.exceptionOrNull() is IllegalArgumentException
                    )
                    assertEquals("$label currentCalls", 2, currentCalls)
                    assertEquals("$label saveCalls", 1, saveCalls)
                    assertEquals("$label applyCalls", 1, applyCalls)
                }
                else -> {
                    assertEquals(label, NoteReviewResult.APPLIED, outcome.getOrNull())
                    assertNull("$label unexpected exception", outcome.exceptionOrNull())
                    assertEquals("$label currentCalls", 2, currentCalls)
                    assertEquals("$label saveCalls", 1, saveCalls)
                    assertEquals("$label applyCalls", 1, applyCalls)
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // 7. Android Framework / Compose-bound fragment static marker
    // ---------------------------------------------------------------------
    @Test
    fun staticAuditMarker_androidFrameworkAndPrivateHelpers() {
        // The remaining files are Compose UI or Android Framework bound (Context, Bitmap,
        // ClipData, Intent, FileProvider, LocalContext, stringResource). They are documented
        // in the T44 report instead of being instantiated in a pure JVM unit test.
        val values = NoteReviewResult.values().toList()
        assertEquals(
            listOf(NoteReviewResult.APPLIED, NoteReviewResult.CHANGED, NoteReviewResult.SAVE_FAILED),
            values
        )
    }
}
