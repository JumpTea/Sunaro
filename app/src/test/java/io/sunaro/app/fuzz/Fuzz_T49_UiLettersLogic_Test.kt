// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.connectors.OAuthAppTile
import io.sunaro.app.core.connectors.oauth.ConnectorSetupState
import io.sunaro.app.core.connectors.remote.RemotePcState
import io.sunaro.app.core.letters.ActivityEntry
import io.sunaro.app.core.letters.TaskEvent
import io.sunaro.app.core.letters.ThoughtStage
import io.sunaro.app.core.mail.MailAccounts
import io.sunaro.app.core.mail.MailCredential
import io.sunaro.app.core.mail.MailVault
import io.sunaro.app.core.mail.VaultSnapshot
import io.sunaro.app.ui.letters.BriefSnapshot
import io.sunaro.app.ui.letters.ConnectorChat
import io.sunaro.app.ui.letters.HANDOFF_TTL_MS
import io.sunaro.app.ui.letters.HandoffEnvelope
import io.sunaro.app.ui.letters.HandoffKind
import io.sunaro.app.ui.letters.activityKeys
import io.sunaro.app.ui.letters.bridgeLabel
import io.sunaro.app.ui.letters.callHeadline
import io.sunaro.app.ui.letters.connectionLabel
import io.sunaro.app.ui.letters.errandTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.time.Instant
import java.time.Year
import java.time.ZoneId
import kotlin.random.Random

/**
 * T49_UiLettersLogic fuzz suite.
 *
 * Targets pure/state logic in ui/letters:
 * - ActivityRows.kt: activityKeys
 * - CallPresentation.kt: callHeadline
 * - ErrandCard.kt: errandTime
 * - ConnectorChat.kt: HANDOFF_TTL_MS / HandoffEnvelope / BriefSnapshot /
 *   ConnectorChat handoff state machine, privateFollowUp, modelInput
 * - ConnectorEcosystemSheets.kt: connectionLabel / bridgeLabel
 *
 * Android-heavy composables are intentionally not instantiated (no Context/Bitmap/Uri/Log).
 */
class Fuzz_T49_UiLettersLogic_Test {

    private companion object {
        const val MARKER = "通话重点 · 本机摘录"

        val EDGE_TOKENS = listOf(
            "", " ", "\t", "\n", "\r\n", "\u0000", "\u0001\u0007\u001b", "\u007f",
            "\u3000", "\u202E", "\u202A\u200F", "\uFEFF", "\uFFFD", "\uD83D", "\uDE00",
            "\uD83D\uDE00", "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67",
            "العربية", "中文测试", "a\uD83D", "\uDE00b",
            "../", "..\\..\\windows\\system32", "/etc/passwd", "file:///etc/hosts",
            "content://secret/asset", "javascript:alert(1)", "http://[::1",
            "https://exa mple.com/?q=1#f", "ftp://server/file", "mqtt://broker:1883/topic",
            "NaN", "Infinity", "-Infinity", "-0.0", "9223372036854775808", "-9223372036854775809",
            "{\"a\":[[[{\"b\":null}]]]}", "[[[[[[", "{\"__proto__\":{\"x\":1}}",
            "MIME-Version: 1.0\r\nContent-Type: text/html; charset=utf-8\r\n\r\n<body>",
            "a@b.co", "bad@@example", "user%40host", "C:\\Windows\\System32",
            "**bold** `code` [x](javascript:alert(1))", "1970-01-01T00:00:00Z",
            " · ", " ·", "x · ", " · y", "日历 · ", "Re: "
        )

        val SENSITIVE_WORDS = listOf("密码", "授权码", "口令", "验证码")

        val CONFIRM_PHRASES = listOf(
            "确认发送", "确认发送这封邮件", "取消写信", "取消邮件", "不发了", "关闭草稿"
        )

        val DIRECT_CITATION = Regex("@|原信|收件人|发件人|回邮件|写信给|草稿|转发邮件|这封|那封")
    }

    private fun Random.nextWeirdString(maxLen: Int): String {
        if (maxLen <= 0) return ""
        val target = nextInt(0, maxLen + 1)
        val sb = StringBuilder()
        var guard = 0
        while (sb.length < target && guard < target + 24) {
            guard++
            val token = when (nextInt(20)) {
                0 -> nextInt(0, 0x20).toChar().toString()
                1 -> "\uD83D"
                2 -> "\uDE00"
                3 -> "\uD83D\uDE00"
                4 -> EDGE_TOKENS[nextInt(EDGE_TOKENS.size)] + EDGE_TOKENS[nextInt(EDGE_TOKENS.size)]
                else -> EDGE_TOKENS[nextInt(EDGE_TOKENS.size)]
            }
            sb.append(token)
        }
        return if (sb.length > maxLen) sb.substring(0, maxLen) else sb.toString()
    }

    private fun Random.nextExtremeLong(): Long = when (nextInt(10)) {
        0 -> Long.MIN_VALUE
        1 -> Long.MAX_VALUE
        2 -> Long.MIN_VALUE + 1
        3 -> Long.MAX_VALUE - 1
        4 -> 0L
        5 -> -1L
        6 -> 1L
        7 -> nextLong(-HANDOFF_TTL_MS, HANDOFF_TTL_MS)
        else -> nextLong()
    }

    private fun Random.nextSummaryLine(): String = when (nextInt(9)) {
        0 -> "语音通话 · 01:05"
        1 -> MARKER
        2 -> nextWeirdString(30) + " · " + nextWeirdString(90)
        3 -> nextWeirdString(140)
        4 -> " · " + nextWeirdString(12)
        5 -> nextWeirdString(24) + " · "
        6 -> "x".repeat(nextInt(0, 120))
        7 -> " · "
        else -> nextWeirdString(24)
    }

    private fun ttlWithinBounds(at: Long, now: Long): Boolean {
        if (now < at) return false
        val elapsed = BigInteger.valueOf(now).subtract(BigInteger.valueOf(at))
        return elapsed <= BigInteger.valueOf(HANDOFF_TTL_MS)
    }

    private fun emptyVault(): MailVault = object : MailVault {
        override fun load(): VaultSnapshot = VaultSnapshot(emptyList())
        override fun write(id: String, value: MailCredential?): Boolean = true
    }

    // ---------------------------------------------------------------------
    // 1. ActivityRows.activityKeys
    // ---------------------------------------------------------------------

    @Test
    fun fuzzActivityKeysUniquenessDeterminismAndAnchoring() {
        val rnd = Random(0x7491)
        val events = TaskEvent.entries
        val stages = ThoughtStage.entries
        assertTrue(activityKeys(emptyList()).isEmpty())

        repeat(400) { round ->
            val size = rnd.nextInt(0, 36)
            val rows = List(size) { index ->
                val event = if (rnd.nextInt(4) == 0) null else events[rnd.nextInt(events.size)]
                val time = rnd.nextExtremeLong()
                val id = when (rnd.nextInt(9)) {
                    0 -> "a"
                    1 -> "a-"
                    2 -> "a-1"
                    3 -> "-"
                    4 -> "\u0000"
                    else -> rnd.nextWeirdString(22)
                }
                val stage = if (event == null) stages[rnd.nextInt(stages.size)] else null
                ActivityEntry(time, id, rnd.nextWeirdString(30) + index, event, stage)
            }
            val keys = try {
                activityKeys(rows)
            } catch (t: Throwable) {
                throw AssertionError("activityKeys threw at round $round, rows=$rows", t)
            }
            assertEquals("round $round size", rows.size, keys.size)
            assertEquals("round $round duplicate keys: $keys", rows.size, keys.toSet().size)
            keys.forEachIndexed { index, key ->
                val row = rows[index]
                val prefix = if (row.event == null) "thought-${row.id}-" else "task-${row.id}-${row.time}-${row.event}-"
                assertTrue("round $round index $index key='$key' prefix='$prefix'", key.startsWith(prefix))
                assertTrue(
                    "round $round index $index key='$key' missing occurrence suffix",
                    key.substringAfterLast('-').toIntOrNull() != null
                )
            }
            assertEquals("round $round not deterministic", keys, activityKeys(rows))

            val mutated = rows.map {
                it.copy(
                    title = rnd.nextWeirdString(10),
                    stage = stages[rnd.nextInt(stages.size)]
                )
            }
            assertEquals("round $round title/stage should not affect keys", keys, activityKeys(mutated))

            val prepend = ActivityEntry(
                time = rnd.nextExtremeLong(),
                id = if (rnd.nextBoolean()) "new-${rnd.nextLong()}" else rnd.nextWeirdString(16),
                title = rnd.nextWeirdString(16),
                event = if (rnd.nextBoolean()) null else events[rnd.nextInt(events.size)],
                stage = if (rnd.nextBoolean()) stages[rnd.nextInt(stages.size)] else null
            )
            assertEquals(
                "round $round prepending a newer row must keep old keys anchored",
                keys,
                activityKeys(listOf(prepend) + rows).drop(1)
            )
        }
    }

    // ---------------------------------------------------------------------
    // 2. CallPresentation.callHeadline
    // ---------------------------------------------------------------------

    @Test
    fun fuzzCallHeadlineMalformedSummariesAndSurrogateBoundaries() {
        val rnd = Random(0x7492)
        val problems = mutableListOf<String>()

        fun note(text: String) {
            if (problems.size < 12) problems += text
        }

        repeat(400) { round ->
            val count = when (rnd.nextInt(10)) {
                0 -> 0
                1 -> 1
                2 -> 2
                else -> rnd.nextInt(3, 12)
            }
            val lines = List(count) { index ->
                when {
                    index == 1 && rnd.nextBoolean() -> MARKER
                    index == 0 && rnd.nextBoolean() -> "语音通话 · " + rnd.nextWeirdString(20)
                    else -> rnd.nextSummaryLine()
                }
            }
            val result = try {
                callHeadline(lines)
            } catch (t: Throwable) {
                throw AssertionError("callHeadline threw at round $round, lines=$lines", t)
            }
            if (lines.getOrNull(1) != MARKER) {
                assertEquals("round $round direct branch", lines.getOrNull(1), result)
            } else if (result != null) {
                val pointLine = lines.drop(2).lastOrNull { " · " in it }
                if (pointLine != null) {
                    if (result.length > 61) note("round $round length=${result.length} lines=$lines result='$result'")
                    if (result.isNotEmpty() && result.last().isHighSurrogate()) {
                        note("round $round dangling high surrogate result='$result' lines=$lines")
                    }
                    if (result.isEmpty()) {
                        note("round $round non-empty point line returned empty, lines=$lines")
                    }
                }
            }
        }

        // Explicit empty-point edge: last line contains the separator but no text.
        val emptyPoint = callHeadline(listOf("语音通话 · 00:01", MARKER, "上一轮 · 有内容", " · "))
        if (emptyPoint.isNullOrEmpty()) {
            note("empty point edge returned '${emptyPoint ?: "null"}' instead of falling back")
        }

        assertTrue(
            "callHeadline invariant violations (${problems.size}):\n" + problems.joinToString("\n"),
            problems.isEmpty()
        )

        // Well-formed surrogate pairs across the 60-char cut must never be split.
        val longPair = callHeadline(
            listOf("语音通话 · 00:01", MARKER, "x · " + "a".repeat(59) + "\uD83D\uDE00" + "tail")
        )
        assertEquals("a".repeat(59) + "…", longPair)
        val exact60 = "\uD83D\uDE00".repeat(30)
        assertEquals(
            exact60,
            callHeadline(listOf("语音通话 · 00:01", MARKER, "x · $exact60"))
        )
    }

    // ---------------------------------------------------------------------
    // 3. ErrandCard.errandTime
    // ---------------------------------------------------------------------

    @Test
    fun fuzzErrandTimeExtremeEpochs() {
        val rnd = Random(0x7493)
        val special = listOf(
            Long.MIN_VALUE, Long.MIN_VALUE + 1, Long.MAX_VALUE - 1, Long.MAX_VALUE,
            -62135596800000L, -1L, 0L, 1L, 253402300799999L, 253402300800000L
        )
        val values = special + List(300) { rnd.nextLong() }
        val zone = ZoneId.systemDefault()
        val currentYear = Year.now(zone).value

        values.forEachIndexed { index, at ->
            val text = try {
                errandTime(at)
            } catch (t: Throwable) {
                throw AssertionError("errandTime($at) threw at index $index", t)
            }
            assertTrue("errandTime($at) returned empty", text.isNotEmpty())
            assertTrue("errandTime($at) missing 月: '$text'", text.contains("月"))
            assertTrue("errandTime($at) missing 日: '$text'", text.contains("日"))
            assertTrue("errandTime($at) missing time: '$text'", text.contains(":"))
            val year = Instant.ofEpochMilli(at).atZone(zone).year
            if (year == currentYear) {
                assertFalse("errandTime($at) same-year should use short format: '$text'", text.contains("年"))
            } else {
                assertTrue("errandTime($at) other-year should use full format: '$text'", text.contains("年"))
            }
        }
    }

    // ---------------------------------------------------------------------
    // 4. HandoffEnvelope / BriefSnapshot text formatters
    // ---------------------------------------------------------------------

    @Test
    fun fuzzHandoffEnvelopeAndBriefSnapshotFormatting() {
        val rnd = Random(0x7494)
        val kinds = HandoffKind.entries

        repeat(350) { round ->
            val kind = kinds[rnd.nextInt(kinds.size)]
            val action = rnd.nextWeirdString(90)
            val status = rnd.nextWeirdString(90)
            val at = rnd.nextExtremeLong()
            val envelope = HandoffEnvelope(kind, action, status, at)
            val text = try {
                envelope.text()
            } catch (t: Throwable) {
                throw AssertionError("HandoffEnvelope.text threw at round $round", t)
            }
            assertEquals("round $round envelope text", "$action · $status", text)
            assertEquals(kind, envelope.kind)
            assertEquals(at, envelope.at)

            val summary = if (rnd.nextInt(5) == 0) listOf("", " ", "\t\n", "\u3000", "\uFEFF")[rnd.nextInt(5)]
                else rnd.nextWeirdString(120)
            val calendar = when (rnd.nextInt(7)) {
                0 -> listOf("", "  ", "\n")[rnd.nextInt(3)]
                1 -> "日历 · " + rnd.nextWeirdString(50)
                2 -> "日历 · "
                3 -> "日历 · 日历 · " + rnd.nextWeirdString(20)
                else -> rnd.nextWeirdString(80)
            }
            val tasks = if (rnd.nextInt(5) == 0) "\u3000 \t" else rnd.nextWeirdString(120)
            val rowKeys = List(rnd.nextInt(0, 5)) { rnd.nextWeirdString(20) }
            val createdAt = rnd.nextExtremeLong()
            val snapshot = BriefSnapshot(summary, calendar, tasks, createdAt, rowKeys)
            val rendered = try {
                snapshot.text()
            } catch (t: Throwable) {
                throw AssertionError("BriefSnapshot.text threw at round $round", t)
            }
            assertEquals("round $round mail alias", summary, snapshot.mail)
            val calendarPart = if (calendar.isBlank()) "未读取日历" else calendar.removePrefix("日历 · ")
            val expected = listOf(
                "日程 · " + calendarPart,
                "来信 · " + summary.ifBlank { "未查看来信" },
                "待办 · " + tasks.ifBlank { "暂无待办" }
            ).joinToString("\n")
            assertEquals("round $round snapshot text", expected, rendered)
            assertTrue("round $round calendar prefix", rendered.startsWith("日程 · "))
            assertTrue("round $round mail prefix", rendered.contains("\n来信 · "))
            assertTrue("round $round tasks prefix", rendered.contains("\n待办 · "))
            assertEquals(createdAt, snapshot.createdAt)
            assertEquals(rowKeys, snapshot.rowKeys)
        }
    }

    // ---------------------------------------------------------------------
    // 5. ConnectorChat handoff TTL state machine
    // ---------------------------------------------------------------------

    @Test
    fun fuzzConnectorChatHandoffTtlBoundariesAndOverflow() = runTest {
        val rnd = Random(0x7495)
        val kinds = HandoffKind.entries
        val chat = ConnectorChat(MailAccounts(emptyVault()), this, { true }) { _, _ -> null }
        val edges = longArrayOf(
            Long.MIN_VALUE, Long.MIN_VALUE + 1, -1L, 0L, 1L,
            HANDOFF_TTL_MS - 1, HANDOFF_TTL_MS, HANDOFF_TTL_MS + 1,
            Long.MAX_VALUE - 1, Long.MAX_VALUE
        )
        val pairs = ArrayList<Pair<Long, Long>>()
        for (first in edges) for (second in edges) pairs += first to second
        val deltas = longArrayOf(
            -1L, 0L, 1L, HANDOFF_TTL_MS - 1, HANDOFF_TTL_MS, HANDOFF_TTL_MS + 1,
            Long.MIN_VALUE, Long.MAX_VALUE
        )
        repeat(200) {
            val base = rnd.nextLong()
            pairs += base to (base + deltas[rnd.nextInt(deltas.size)])
        }
        assertEquals(300, pairs.size)

        val problems = mutableListOf<String>()
        fun note(text: String) {
            if (problems.size < 16) problems += text
        }

        pairs.forEachIndexed { round, (at, stopNow) ->
            val kind = kinds[round % kinds.size]
            val action = "act-$round"
            val status = "status-$round"

            chat.clear()
            chat.armHandoff(kind, action, status, at)
            chat.stopForBackground(stopNow)
            val expectedValid = ttlWithinBounds(at, stopNow)
            val expected = if (expectedValid) HandoffEnvelope(kind, action, status, at) else null
            if (chat.handoffReceipt != expected) {
                note("stop[$round] at=$at now=$stopNow expected=$expected actual=${chat.handoffReceipt}")
            }
            // Stopping twice must never resurrect a cleared armed envelope.
            chat.stopForBackground(stopNow)
            if (chat.handoffReceipt != null) {
                note("stop-twice[$round] at=$at now=$stopNow receipt=${chat.handoffReceipt}")
            }

            // Now verify resumeFromBackground expiry/skew with a known valid receipt.
            chat.clear()
            chat.armHandoff(kind, action, status, at)
            chat.stopForBackground(at)
            val stored = chat.handoffReceipt
            if (stored == null) {
                note("setup[$round] at=$at failed to store receipt")
            } else {
                val resumeNow = stopNow
                val resumed = chat.resumeFromBackground(resumeNow)
                val resumeValid = ttlWithinBounds(at, resumeNow)
                val expectedResume = if (resumeValid) HandoffEnvelope(kind, action, status, at) else null
                if (resumed != expectedResume) {
                    note("resume[$round] at=$at now=$resumeNow expected=$expectedResume actual=$resumed")
                }
                if (!resumeValid && chat.resumeFromBackground(resumeNow) != null) {
                    note("resume-expired[$round] at=$at now=$resumeNow receipt survived expiry")
                }
            }
        }

        assertTrue(
            "ConnectorChat handoff TTL invariant violations (${problems.size}):\n" + problems.joinToString("\n"),
            problems.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 6. ConnectorChat privacy/input guards
    // ---------------------------------------------------------------------

    @Test
    fun fuzzConnectorChatPrivateFollowUpAndModelInputWeirdInputs() = runTest {
        val rnd = Random(0x7496)
        val chat = ConnectorChat(MailAccounts(emptyVault()), this, { false }) { _, _ -> null }

        assertFalse(chat.privateFollowUp("hello there"))

        repeat(300) { round ->
            val input = rnd.nextWeirdString(180)
            val follow = try {
                chat.privateFollowUp(input)
            } catch (t: Throwable) {
                throw AssertionError("privateFollowUp threw at round $round, input='$input'", t)
            }
            val trimmed = input.trim()
            val mustStayLocal = SENSITIVE_WORDS.any { input.contains(it) } || DIRECT_CITATION.containsMatchIn(trimmed)
            if (mustStayLocal) {
                assertTrue("round $round sensitive/citation input escaped local guard: '$input'", follow)
            }

            val model = try {
                chat.modelInput(input, null)
            } catch (t: Throwable) {
                throw AssertionError("modelInput threw at round $round, input='$input'", t)
            }
            if (input.trim() in CONFIRM_PHRASES) {
                assertNull("round $round confirmation phrase leaked to model: '$input'", model)
            }
        }

        for (word in SENSITIVE_WORDS) {
            assertTrue("credential word '$word' must stay local", chat.privateFollowUp("前缀${word}后缀"))
        }
        for (token in listOf("@", "原信", "收件人", "发件人", "回邮件", "写信给", "草稿", "转发邮件", "这封", "那封")) {
            assertTrue("citation token '$token' must stay local", chat.privateFollowUp("前缀${token}后缀"))
        }
        for (phrase in CONFIRM_PHRASES) {
            assertNull("confirmation phrase '$phrase' must stay local", chat.modelInput(phrase, null))
        }
    }

    // ---------------------------------------------------------------------
    // 7. Connector ecosystem label helpers
    // ---------------------------------------------------------------------

    @Test
    fun fuzzConnectorLabelsExhaustiveAndWeirdFields() {
        val rnd = Random(0x7497)
        val states = ConnectorSetupState.entries
        val crazyInts = intArrayOf(Int.MIN_VALUE, -1, 0, 1, Int.MAX_VALUE)
        repeat(200) {
            val connected = rnd.nextBoolean()
            val state = states[rnd.nextInt(states.size)]
            val tile = OAuthAppTile(
                id = rnd.nextWeirdString(24),
                displayName = rnd.nextWeirdString(50),
                provider = rnd.nextWeirdString(20),
                summary = rnd.nextWeirdString(120),
                setupState = state,
                connected = connected,
                statusLabel = rnd.nextWeirdString(30),
                statusDetail = rnd.nextWeirdString(120),
                readOnlyCount = crazyInts[rnd.nextInt(crazyInts.size)],
                approvalCount = crazyInts[rnd.nextInt(crazyInts.size)],
                consoleUrl = rnd.nextWeirdString(80),
                documentationUrl = rnd.nextWeirdString(80),
                setupNotes = List(rnd.nextInt(0, 4)) { rnd.nextWeirdString(40) }
            )
            val expected = when {
                connected -> "已连接"
                state == ConnectorSetupState.READY -> "可授权"
                state == ConnectorSetupState.NEEDS_BROKER -> "需服务端代理"
                else -> "待配置"
            }
            val label = try {
                tile.connectionLabel()
            } catch (t: Throwable) {
                throw AssertionError("connectionLabel threw for tile=$tile", t)
            }
            assertEquals("connectionLabel precedence", expected, label)
        }

        val expectedBridge = mapOf(
            RemotePcState.UNPAIRED to "未配对",
            RemotePcState.CONNECTED to "已连接",
            RemotePcState.OFFLINE to "离线",
            RemotePcState.DISCONNECTED to "离线",
            RemotePcState.REVOKED to "已撤销"
        )
        assertEquals(RemotePcState.entries.size, expectedBridge.size)
        for (state in RemotePcState.entries) {
            assertEquals("bridgeLabel($state)", expectedBridge[state], state.bridgeLabel())
        }
    }

    // ---------------------------------------------------------------------
    // 8. Static audit marker for Android/Compose-heavy files
    // ---------------------------------------------------------------------

    @Test
    fun staticAuditMarker() {
        // Compose/Android-heavy siblings cannot be instantiated on the JVM without fakes.
        // This marker keeps the suite compiling and pins the shared TTL contract audited above.
        assertEquals(120_000L, HANDOFF_TTL_MS)
        assertTrue(HANDOFF_TTL_MS > 0L)
    }
}
