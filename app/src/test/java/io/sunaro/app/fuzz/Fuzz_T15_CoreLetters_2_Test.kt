// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.brain.BrainConfig
import io.sunaro.app.core.digest.InboxAccess
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSourceKind
import io.sunaro.app.core.letters.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import kotlin.random.Random

/**
 * T15_CoreLetters_2 fuzz suite: Nim workflows, reminders, research offers and reports slice.
 *
 * Pure targets exercised:
 *  - LetterPolicy (classification, queueing, budget/time math, split protocol)
 *  - LocalInitiative (resolved/soon/expiry/smallTalk/checklist/suggestion)
 *  - LetterAccess / LetterTarget.api (grant state machine + URL canonicalization)
 *  - MaterialBatch / MaterialContext / ProjectDocument preview coupling
 *  - LetterDispatch.reconcile + PendingLetters validation/advance
 *  - MeetingSource.drafts/current (notification -> calendar draft versioning)
 *
 * Android-coupled files (LetterWorker, LetterBox, Initiative) are not instantiated; see
 * staticAuditMarker() and the accompanying Chinese report for their static boundary audit.
 */
class Fuzz_T15_CoreLetters_2_Test {

    private companion object {
        const val BASE_SEED = 0x7715

        val WEIRD_TOKENS = listOf(
            "", " ", "\t", "\n", "\r", "\r\n", "\u0000", "\u0001\u0007\u001b", "\u007f",
            "\u3000", "\u202E", "\u202A\u200F", "\uFEFF", "\uFFFD",
            "😀", "👨‍👩‍👧‍👦", "\uD83D", "\uDE00", "a\uD83D", "\uDE00b",
            "../", "..\\", "/etc/passwd", "file:///tmp/x",
            "https://evil.test/a?b=1#c", "http://example.com", "file:///etc/passwd",
            "RESEARCH_WIKI", "RESEARCH_ARXIV", "RESEARCH_BAD", "SILENT", "IDEA", "ASK", "WAIT", "RESOLVED",
            "明天", "明天出门", "马上", "马上出门", "已经完成", "取消提醒", "提醒",
            "去旅行清单", "帮我列购物清单", "面试该带什么", "出门前带什么",
            "密码", "验证码", "1234567", "a".repeat(28), "%1\$s", "%%", "@", ":", "：", "，",
            "\"", "\\", "</script>", "{{7*7}}", "${'$'}{jndi:ldap://x}"
        )

        val EXTREME_LONGS = longArrayOf(
            Long.MIN_VALUE, Long.MIN_VALUE + 1, -1L, 0L, 1L, 60_000L,
            1_800_000_000_000L, Long.MAX_VALUE - 1, Long.MAX_VALUE
        )
    }

    private fun Random.timestamp(): Long = when (nextInt(8)) {
        0 -> Long.MIN_VALUE
        1 -> Long.MAX_VALUE
        2 -> 0L
        3 -> -1L
        4 -> 1L
        5 -> 1_800_000_000_000L
        6 -> nextLong()
        else -> nextLong(-1_000_000_000_000L, 1_000_000_000_000L)
    }

    private fun Random.moderateTime(): Long = when (nextInt(6)) {
        0 -> 1L
        1 -> 1_000_000L
        2 -> 1_700_000_000_000L
        3 -> 1_800_000_000_000L
        4 -> nextLong(1L, 2_000_000_000_000L)
        else -> nextLong(1_000_000L, 2_000_000_000_000L)
    }

    private fun Random.weirdString(maxLen: Int): String {
        val target = if (maxLen <= 0) 0 else nextInt(maxLen + 1)
        val sb = StringBuilder()
        var guard = 0
        while (sb.length < target && guard < target * 2 + 8) {
            guard++
            when (nextInt(12)) {
                0 -> sb.append(nextInt(0, 0x20).toChar())
                1 -> sb.append('\u0000')
                2 -> sb.append("😀")
                3 -> sb.append(if (nextBoolean()) '\uD83D' else '\uDE00')
                4 -> sb.append("\u202E")
                5 -> sb.append("\u3000")
                6, 7 -> sb.append(WEIRD_TOKENS[nextInt(WEIRD_TOKENS.size)])
                else -> sb.appendCodePoint(nextInt(0x20, 0x7F))
            }
        }
        return if (sb.length > maxLen) sb.substring(0, maxLen) else sb.toString()
    }

    // ---------------------------------------------------------------------
    // 1. Protocol parsing: LetterPolicy.split + PartnerReply.parse
    // ---------------------------------------------------------------------

    private fun checkSplitAndReply(raw: String) {
        val lines = LetterPolicy.split(raw)
        assertTrue("split size must be <= 3 for raw='$raw'", lines.size <= 3)
        assertEquals("split lines must be distinct", lines.size, lines.distinct().size)
        for (line in lines) {
            assertTrue("line must not be blank", line.isNotBlank())
            assertTrue("line length ${line.length} must be <= 360", line.length <= 360)
            val last = line.lastOrNull()
            assertFalse("line must not end with high surrogate", last != null && last.isHighSurrogate())
            assertFalse("line must not equal SILENT", line.equals("SILENT", ignoreCase = true))
        }
        val firstTrimmed = raw.trim().lines().firstOrNull()?.trim()
        if (firstTrimmed.equals("SILENT", ignoreCase = true)) {
            assertTrue("first line SILENT must yield empty split", lines.isEmpty())
        }

        val reply = PartnerReply.parse(raw)
        assertTrue("reply lines <= 3", reply.lines.size <= 3)
        assertEquals("reply lines distinct", reply.lines.size, reply.lines.distinct().size)
        for (line in reply.lines) {
            assertTrue("reply line blank", line.isNotBlank())
            assertTrue("reply line too long: ${line.length}", line.length <= 360)
            val last = line.lastOrNull()
            assertFalse("reply line trailing high surrogate", last != null && last.isHighSurrogate())
        }
        if (!raw.trim().startsWith("RESEARCH_")) {
            assertEquals("non-research reply must equal LetterPolicy.split", lines, reply.lines)
            assertNull("non-research reply must not carry an offer", reply.offer)
        }
        val offer = reply.offer
        if (offer != null) {
            assertTrue("offer must be valid", offer.valid)
            assertTrue("offer with empty lines must be rejected", reply.lines.isNotEmpty())
            assertTrue("offer lines must not be sensitive", reply.lines.none { LetterPolicy.sensitive(it) })
            assertTrue("offer must originate from RESEARCH_ header", raw.trim().startsWith("RESEARCH_"))
        }
    }

    @Test
    fun fuzzLetterPolicySplitAndPartnerReplyParse() {
        val rand = Random(BASE_SEED + 1)
        val boundaryCases = listOf(
            "", " ", "\n", "\r\n", "SILENT", "  silent  ", "SILENT\nanything",
            "hello\nSILENT\nworld", "a\nb\nc\nd\ne",
            "RESEARCH_WIKI", "RESEARCH_WIKI\n", "RESEARCH_WIKI\nq\ngoal\nreason",
            "RESEARCH_ARXIV\nquery words\ngoal description\nreason line",
            "RESEARCH_BAD\nq\ngoal\nreason", "RESEARCH_WIKI\nq\ngoal",
            "a".repeat(359) + "😀", "a".repeat(360) + "😀",
            "\uD83D".repeat(10), "x\u0000y\n\u202Eevil\n\uD83D",
            "line\rwith\rcarriage\rreturns"
        )
        for (raw in boundaryCases) checkSplitAndReply(raw)

        repeat(360) { iter ->
            val raw = when (iter % 6) {
                0 -> listOf("SILENT", "RESEARCH_WIKI", "RESEARCH_ARXIV", "IDEA", "ASK", "WAIT", "RESOLVED", "hello", "")
                    .shuffled(rand)
                    .joinToString(listOf("\n", "\r\n", "\r")[rand.nextInt(3)])
                1 -> "RESEARCH_${listOf("WIKI", "ARXIV", "BAD", "")[rand.nextInt(4)]}\n" +
                    List(rand.nextInt(0, 5)) { rand.weirdString(80) }.joinToString("\n")
                2 -> rand.weirdString(1200)
                3 -> List(rand.nextInt(1, 6)) { rand.weirdString(400) }.joinToString("\n")
                4 -> "RESEARCH_WIKI\n" + rand.weirdString(90) + "\n" + rand.weirdString(260) + "\n" + rand.weirdString(700)
                else -> rand.weirdString(rand.nextInt(0, 420))
            }
            checkSplitAndReply(raw)
        }

        assertTrue(LetterPolicy.split("SILENT\nanything").isEmpty())
        assertTrue(LetterPolicy.split("  silent  ").isEmpty())
        assertEquals(listOf("a", "b"), LetterPolicy.split("a\nSILENT\nb"))
        val cut = LetterPolicy.split("a".repeat(359) + "😀")
        assertEquals(1, cut.size)
        assertEquals(359, cut[0].length)
        assertFalse(cut[0].last().isHighSurrogate())
        // Valid offer protocol round-trip.
        val good = "RESEARCH_WIKI\npublic query\ngoal description\nreason one\nreason two"
        val parsed = PartnerReply.parse(good)
        assertNotNull(parsed.offer)
        assertEquals(listOf("reason one", "reason two"), parsed.lines)
    }

    // ---------------------------------------------------------------------
    // 2. Classification / regexes: LocalInitiative + LetterPolicy.topic
    // ---------------------------------------------------------------------

    private fun Random.classificationText(): String = when (nextInt(8)) {
        0 -> weirdString(nextInt(0, 500))
        1 -> listOf(
            "明天", "马上", "已经完成", "取消提醒", "密码", "验证码", "https://x", "1234567",
            "喜欢", "纠结", "准备", "清单", "帮我列购物清单", "去旅行清单", "面试该带什么",
            "提醒我明天九点开会", "嗯嗯", "好的！", "出门前带什么", "明天提醒我"
        ).shuffled(this).take(nextInt(1, 7)).joinToString(listOf("", " ", "，", "\n")[nextInt(4)])
        2 -> "嗯".repeat(nextInt(0, 200)) + listOf("", "！", "。", "?", "!", "\u202E", " ")[nextInt(7)]
        3 -> "a".repeat(nextInt(0, 300))
        4 -> "😀".repeat(nextInt(0, 80)) + listOf("马上出发", "明天", "去旅行清单", "")[nextInt(4)]
        5 -> "明天" + " ".repeat(nextInt(0, 20)) + "提醒我"
        6 -> listOf("去旅行清单", "面试该带什么", "去健身房清单", "出门该带什么", "好的！", "已经完成了", "马上出门")[nextInt(7)]
        else -> weirdString(80)
    }

    @Test
    fun fuzzLocalInitiativeAndTopicClassification() {
        val rand = Random(BASE_SEED + 2)
        var checklistHits = 0
        var suggestionHits = 0
        var soonHits = 0

        repeat(400) { iter ->
            val text = when (iter) {
                0 -> "去旅行清单"
                1 -> "马上出门"
                2 -> "喜欢"
                3 -> "纠结"
                else -> rand.classificationText()
            }
            val sensitive = LetterPolicy.sensitive(text)
            val topic = LetterPolicy.topic(text)
            assertTrue("topic out of range: $topic", topic in -1..3)
            if (sensitive) assertEquals("sensitive text must be topic -1", -1, topic)
            if (LocalInitiative.resolved(text)) assertEquals("resolved text must be topic -1", -1, topic)

            val soon = LocalInitiative.soon(text)
            if (soon) soonHits++
            val created = rand.nextLong(0L, 1_000_000_000_000L)
            val expiry = LocalInitiative.expiresAt(text, created)
            if (soon) assertEquals(created + 15 * 60_000L, expiry)
            else assertEquals(Long.MAX_VALUE, expiry)

            LocalInitiative.smallTalk(text)

            val errand = LocalInitiative.checklist(text, rand.nextBoolean()) { "资源$it" }
            if (errand != null) {
                checklistHits++
                assertEquals(TaskKind.CHECKLIST, errand.kind)
                assertTrue(errand.text.isNotBlank())
            }

            val strings: (Int) -> String = { id ->
                when {
                    id == 0 -> "清单"
                    id % 3 == 0 -> "模板 %1\$s"
                    else -> "资源$id"
                }
            }
            val suggestion = LocalInitiative.suggestion(text, strings)
            if (suggestion.lines.isNotEmpty()) suggestionHits++
            assertTrue("suggestion lines <= 3", suggestion.lines.size <= 3)
            for (line in suggestion.lines) {
                assertTrue("suggestion line blank", line.isNotBlank())
                assertTrue("suggestion line too long: ${line.length}", line.length <= 360)
                val last = line.lastOrNull()
                assertFalse("suggestion line trailing high surrogate", last != null && last.isHighSurrogate())
            }
            if (sensitive) assertTrue("sensitive text must not produce suggestion lines", suggestion.lines.isEmpty())
        }

        assertTrue("expected checklist branch coverage, got $checklistHits", checklistHits > 0)
        assertTrue("expected suggestion branch coverage, got $suggestionHits", suggestionHits > 0)
        assertTrue("expected soon branch coverage, got $soonHits", soonHits > 0)

        assertTrue(LocalInitiative.smallTalk("好的！"))
        assertTrue(LocalInitiative.smallTalk("ok!!!"))
        assertTrue(LocalInitiative.smallTalk("  THANKS... "))
        assertFalse(LocalInitiative.smallTalk("好的但是明天"))
        assertTrue(LocalInitiative.soon("马上出门"))
        assertFalse(LocalInitiative.soon("明天马上出门"))
        assertFalse(LocalInitiative.soon("马上出门不需要提醒"))
        assertTrue(LocalInitiative.resolved("行程已经取消了"))
        assertFalse(LocalInitiative.resolved("明天去旅行"))
        assertNotNull(LocalInitiative.checklist("去旅行清单", true) { "x" })
        assertNull(LocalInitiative.checklist("别列出去旅行清单", true) { "x" })
    }

    // ---------------------------------------------------------------------
    // 3. LetterAccess state machine + LetterTarget.api URL parsing
    // ---------------------------------------------------------------------

    @Test
    fun fuzzLetterAccessAndTargetApi() {
        val rand = Random(BASE_SEED + 3)
        val destinations = listOf("", " ", "deepseek-account", "model-1", "https://x", "😀", "\u0000", "a".repeat(100))
        val levels = listOf(0, 1, 2)

        repeat(350) {
            val access = LetterAccess(
                shape = rand.nextInt(),
                since = rand.timestamp(),
                destination = destinations[rand.nextInt(destinations.size)],
                cloudSince = rand.timestamp(),
                notify = rand.nextBoolean(),
                limit = listOf(Int.MIN_VALUE, -1, 0, 1, 3, 16, 17, Int.MAX_VALUE)[rand.nextInt(8)],
                uncapped = rand.nextBoolean(),
                reflectSince = rand.timestamp(),
                independentChat = rand.nextBoolean(),
                initiativeLevel = listOf<Int?>(null, 0, 1, 2)[rand.nextInt(4)],
                useConnectedModel = rand.nextBoolean()
            )

            for (count in listOf(Int.MIN_VALUE, -7, -1, 0, 1, access.limit, 15, 16, 17, Int.MAX_VALUE)) {
                val expected = access.uncapped || count < access.limit.coerceIn(1, 16)
                assertEquals("withinBudget($count) for limit=${access.limit} uncapped=${access.uncapped}", expected, access.withinBudget(count))
            }

            for (source in listOf("", " ", "chat-1", "😀", "\u0000")) {
                val created = rand.timestamp()
                val expected = access.enabled && created >= access.since &&
                    (source.isBlank() || access.watchesHome) &&
                    (access.destination.isEmpty() || (access.cloudSince > 0 && created >= access.cloudSince))
                assertEquals(
                    "allows(source='$source', created=$created) for $access",
                    expected,
                    access.allows(source, created)
                )
            }
            assertFalse(access.allows("", 0L) && !access.enabled)

            val offline = access.offline()
            assertTrue(offline.destination.isEmpty())
            assertEquals(0L, offline.cloudSince)
            assertEquals(0L, offline.reflectSince)
            assertFalse(offline.uncapped)
            assertFalse(offline.independentChat)
            assertFalse(offline.reflects)

            val stopped = access.stop()
            assertFalse(stopped.enabled)
            assertFalse(stopped.reflects)
            assertTrue(stopped.destination.isEmpty())
            assertFalse(stopped.notify)
            assertEquals(0L, stopped.since)

            val withoutHome = access.withoutHome()
            assertFalse(withoutHome.watchesHome)
            if (!access.independentChat && access.destination.isNotEmpty()) {
                assertEquals(stopped, withoutHome)
            }

            val level = levels[rand.nextInt(levels.size)]
            val withLevel = access.withInitiative(level)
            assertEquals(level, withLevel.initiativeLevel)
            assertEquals(level > 0, withLevel.notify)
            assertEquals(level == 2, withLevel.uncapped)
            assertEquals(if (level == 2) access.reflectSince else 0L, withLevel.reflectSince)
            assertTrue(withLevel.checksMail == (level == 2))
            assertTrue(withLevel.reflectionAllowed == (level == 2))
            for (bad in listOf(-1, 3, Int.MIN_VALUE, Int.MAX_VALUE)) {
                try {
                    access.withInitiative(bad)
                    fail("withInitiative($bad) must reject out-of-range levels")
                } catch (_: IllegalArgumentException) {
                    // expected contract
                }
            }

            val id = destinations[rand.nextInt(destinations.size)]
            val at = rand.timestamp()
            val granted = access.allowModel(id, at)
            assertEquals(id, granted.destination)
            assertEquals(at, granted.cloudSince)
            assertEquals(0L, granted.reflectSince)
            assertTrue(granted.independentChat)
            assertTrue(granted.useConnectedModel)

            val connected = access.connectedTo(id, at)
            val expectedConnected = if (!access.useConnectedModel || id.isBlank() ||
                access.destination.isNotEmpty() || at <= 0L
            ) {
                access
            } else {
                val modelGrant = access.allowModel(id, at)
                if (access.initiativeLevel == 2) modelGrant.copy(uncapped = true, reflectSince = at) else modelGrant
            }
            assertEquals("connectedTo($id, $at) mismatch", expectedConnected, connected)
        }

        // LetterTarget.api validation & canonicalization.
        val invalidConfigs = listOf(
            BrainConfig("", "m"),
            BrainConfig("   ", "m"),
            BrainConfig("http://example.com", "m"),
            BrainConfig("ftp://example.com", "m"),
            BrainConfig("not a url", "m"),
            BrainConfig("https://", "m"),
            BrainConfig(java.net.URI("https", "user:pass", "example.com", -1, null, null, null).toASCIIString(), "m"),
            BrainConfig("https://user@example.com", "m"),
            BrainConfig("https://example.com/?a=1", "m"),
            BrainConfig("https://example.com/#frag", "m"),
            BrainConfig("https://example.com", ""),
            BrainConfig("https://example.com", "  "),
            BrainConfig("https://exa mple.com", "m"),
            BrainConfig("https://example.com/\u0000", "m")
        )
        for (config in invalidConfigs) {
            assertNull("LetterTarget.api must reject $config", LetterTarget.api(config))
        }

        val hex = Regex("[0-9a-f]{64}")
        val valid = LetterTarget.api(BrainConfig("https://example.com/v1", "model-x"))
        assertNotNull(valid)
        val target = valid!!
        assertTrue("id must be 64 lowercase hex chars: ${target.id}", hex.matches(target.id))
        assertTrue(target.label.contains("example.com"))
        assertTrue(target.label.contains("model-x"))
        assertEquals(target, LetterTarget.api(BrainConfig("https://example.com/v1", "model-x")))
        assertEquals(
            "equivalent normalized URLs must yield the same target id",
            target.id,
            LetterTarget.api(BrainConfig("https://EXAMPLE.com:443/v1", "model-x"))?.id
        )

        repeat(240) {
            val endpoint = buildString {
                append(
                    when (rand.nextInt(6)) {
                        0 -> "https://"
                        1, 2 -> "http://"
                        3 -> "ftp://"
                        4 -> ""
                        else -> "https://"
                    }
                )
                append(rand.weirdString(40))
                if (rand.nextBoolean()) append("/").append(rand.weirdString(20))
                if (rand.nextBoolean()) append("?").append(rand.weirdString(10))
                if (rand.nextBoolean()) append("#").append(rand.weirdString(10))
            }
            val model = rand.weirdString(30)
            val result = runCatching { LetterTarget.api(BrainConfig(endpoint, model)) }
            assertTrue(
                "LetterTarget.api threw for endpoint='$endpoint' model='$model': ${result.exceptionOrNull()}",
                result.isSuccess
            )
            val parsed = result.getOrNull()
            if (parsed != null) {
                assertTrue("fuzzed target id malformed: ${parsed.id}", hex.matches(parsed.id))
                assertTrue("fuzzed target label blank", parsed.label.isNotBlank())
            }
        }
    }

    // ---------------------------------------------------------------------
    // 4. LetterPolicy time / budget / queue math + extreme value discoveries
    // ---------------------------------------------------------------------

    @Test
    fun fuzzLetterPolicyTimeAndBudget() {
        val rand = Random(BASE_SEED + 4)
        val failureMessages = mutableListOf<String>()

        fun capture(name: String, block: () -> Unit) {
            try {
                block()
            } catch (t: Throwable) {
                failureMessages += "$name -> ${t::class.java.simpleName}: ${t.message}"
            }
        }

        repeat(320) {
            val now = rand.moderateTime()
            val access = LetterAccess(
                since = listOf(0L, 1L, -1L, 1_000_000L)[rand.nextInt(4)],
                destination = listOf("", "dest", " ")[rand.nextInt(3)],
                cloudSince = listOf(0L, 1L, 1_000_000L)[rand.nextInt(3)],
                notify = rand.nextBoolean(),
                limit = listOf(1, 3, 16)[rand.nextInt(3)],
                uncapped = rand.nextBoolean(),
                reflectSince = listOf(0L, 1L)[rand.nextInt(2)],
                independentChat = rand.nextBoolean(),
                initiativeLevel = listOf<Int?>(null, 0, 1, 2)[rand.nextInt(4)],
                useConnectedModel = rand.nextBoolean()
            )
            val box = Mailbox(
                source = listOf("", "src")[rand.nextInt(2)],
                excerpt = rand.weirdString(30),
                due = if (rand.nextBoolean()) 0L else now + rand.nextLong(-1_000L, 10_000_000L),
                received = rand.nextLong(0L, now + 1L),
                lastAttempt = rand.nextLong(0L, now + 90 * 60_000L),
                day = rand.nextLong(-10L, 10L),
                attempts = rand.nextInt(0, 20),
                paused = rand.nextBoolean()
            )

            val today = LetterPolicy.day(now)
            assertEquals("day must be deterministic", today, LetterPolicy.day(now))
            val daytime = LetterPolicy.daytime(now)
            assertTrue("daytime($now)=$daytime must not move backwards", daytime >= now)
            assertEquals("daytime must be idempotent", daytime, LetterPolicy.daytime(daytime))

            val canReserve = access.destination.isEmpty() || box.day < today ||
                (box.day == today && access.withinBudget(box.attempts))
            assertEquals("canReserve mismatch", canReserve, LetterPolicy.canReserve(box, today, access))

            val due = if (rand.nextBoolean()) 0L else now + rand.nextLong(-100_000L, 10_000_000L)
            val wake = LetterPolicy.budgetWake(box, now, access, due)
            if (due <= 0L || canReserve) {
                assertEquals("budgetWake must keep due when allowed", due, wake)
            } else {
                assertTrue("budgetWake=$wake must be >= now=$now", wake >= now)
                assertTrue("budgetWake=$wake must be >= due=$due", wake >= due)
            }

            val next = LetterPolicy.nextDelivery(box, now, access)
            if (box.paused || box.due <= 0L || !access.allows(box.source, box.received)) {
                assertEquals("blocked delivery must wake at 0", 0L, next)
            }
            if (next > 0L) {
                assertTrue("nextDelivery=$next must be >= now=$now", next >= now)
                assertTrue("nextDelivery must respect cooldown window: $next - ${box.received}", next - box.received in 0L..(36 * 60 * 60_000L))
                assertTrue("nextDelivery must be within expiry", next <= LocalInitiative.expiresAt(box.excerpt, box.received))
            }
            assertEquals("canSend must agree with nextDelivery", now > 0L && next == now, LetterPolicy.canSend(box, now, access))

            val text = rand.classificationText()
            val source = listOf("", "src", "😀", "\u0000")[rand.nextInt(4)]
            val kind = LetterPolicy.topic(text)
            val queued = LetterPolicy.queue(box, text, source, now, access)
            if (!access.allows(source, now)) {
                assertEquals("disallowed queue must be no-op", box, queued)
            } else if (kind < 0) {
                val expected = if (source.isEmpty() || box.source == source) box.cleared() else box
                assertEquals("decline/sensitive queue must clear matching source", expected, queued)
            } else if (box.paused || text.isBlank() || LocalInitiative.smallTalk(text)) {
                assertEquals("paused/blank/smallTalk queue must be no-op", box, queued)
            } else if (kind == 0 && (access.destination.isEmpty() || box.due > 0L)) {
                assertEquals("kind 0 gating must be no-op", box, queued)
            } else if (queued != box) {
                if (queued.source == source && queued.received == now) {
                    assertEquals(LetterPolicy.excerpt(text), queued.excerpt)
                    assertTrue("queued excerpt must not retain controls/format", queued.excerpt.none { LetterPolicy.unsafeChar(it) })
                    assertEquals(0, queued.round)
                    assertTrue("queued due must be positive", queued.due > 0L)
                } else {
                    assertEquals("", queued.source)
                    assertEquals("", queued.excerpt)
                    assertEquals(0L, queued.due)
                    assertEquals(0L, queued.received)
                    assertEquals(0, queued.round)
                }
            }
        }

        // ---- Explicit extreme-value / invariant discoveries (expected to fail on current code) ----
        capture("LetterPolicy.queue(明天, Long.MAX_VALUE)") {
            val access = LetterAccess(
                since = 1L, destination = "", cloudSince = 0L, notify = false,
                limit = 3, uncapped = false, reflectSince = 0L, independentChat = false,
                initiativeLevel = 0, useConnectedModel = true
            )
            val result = LetterPolicy.queue(Mailbox(), "明天出门", "", Long.MAX_VALUE, access)
            assertNotNull(result)
        }
        capture("LocalInitiative.expiresAt(soon, Long.MAX_VALUE) overflow") {
            val created = Long.MAX_VALUE
            val expiry = LocalInitiative.expiresAt("马上出门", created)
            assertTrue("expiresAt must not wrap negative: expiry=$expiry created=$created", expiry >= created)
        }
        capture("LetterPolicy.nextDelivery(lastAttempt=Long.MAX_VALUE) cooldown overflow") {
            val base = 1_800_000_000_000L
            val now = LetterPolicy.daytime(base)
            val access = LetterAccess(since = 1L, destination = "", cloudSince = 0L, reflectSince = 0L)
            val box = Mailbox(
                source = "", excerpt = "普通内容", due = now, received = now,
                lastAttempt = Long.MAX_VALUE, paused = false, day = LetterPolicy.day(now), attempts = 0
            )
            val next = LetterPolicy.nextDelivery(box, now, access)
            assertFalse("future lastAttempt overflowed cooldown: next=$next now=$now", next == now)
            assertFalse("canSend must be false when lastAttempt is in the future", LetterPolicy.canSend(box, now, access))
        }
        capture("LetterPolicy.budgetWake(Long.MAX_VALUE) overflow") {
            val now = Long.MAX_VALUE
            val access = LetterAccess(
                since = 1L, destination = "dest", cloudSince = 1L, limit = 1, uncapped = false,
                reflectSince = 0L, independentChat = true, initiativeLevel = 2, useConnectedModel = true
            )
            val today = LetterPolicy.day(now)
            val box = Mailbox(day = today, attempts = 5)
            assertFalse(LetterPolicy.canReserve(box, today, access))
            val wake = LetterPolicy.budgetWake(box, now, access, now - 1_000L)
            assertTrue(wake > 0L)
        }

        assertTrue(
            "Extreme timestamp / invariant defects detected:\n" + failureMessages.joinToString("\n"),
            failureMessages.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 5. MaterialBatch / MaterialContext
    // ---------------------------------------------------------------------

    private fun makeDoc(text: String): ProjectDocument =
        ProjectDocument.preview(
            ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)),
            "text/plain",
            "orig"
        )

    private fun Random.randomTitle(): String = when (nextInt(8)) {
        0 -> ""
        1 -> " "
        2 -> "标题"
        3 -> "标题😀"
        4 -> "a".repeat(100)
        5 -> "a".repeat(101)
        6 -> "\u0000标题"
        else -> weirdString(120)
    }

    @Test
    fun fuzzMaterialBatchChoicesAndTitles() {
        val rand = Random(BASE_SEED + 5)
        val issueHits = mutableSetOf<BatchIssue>()
        var confirmedCount = 0

        repeat(260) { iter ->
            val fileCount = rand.nextInt(1, MaterialBatch.MAX_FILES + 1)
            val docs: List<ProjectDocument?> = List(fileCount) { idx ->
                when (rand.nextInt(5)) {
                    0 -> null
                    1 -> makeDoc("文档$idx 内容 第一段\n\n第二段 ${rand.nextInt(1000)}")
                    2 -> makeDoc("a".repeat(4100 + rand.nextInt(0, 200)))
                    else -> makeDoc("短文档$idx 😀 内容")
                }
            }
            val evidenceCount = rand.nextInt(0, 4)
            val originalEvidence = List(evidenceCount) { i ->
                Evidence("原始$i", "原始摘录$i-" + "x".repeat(rand.nextInt(0, 50)))
            }
            val context = MaterialContext(
                goal = "目标$iter",
                evidence = originalEvidence,
                recipient = null,
                project = null,
                version = null,
                lookupSites = rand.nextInt(0, 3)
            )
            val batch = MaterialBatch(context, docs)
            val initial = batch.initial { "候选$it" }
            assertEquals(fileCount, initial.size)
            for ((i, choice) in initial.withIndex()) {
                assertEquals(docs[i] != null, choice.included)
                if (docs[i]?.sections?.size == 1) assertNotNull(choice.range) else assertNull(choice.range)
            }

            val choices = List(if (rand.nextInt(5) == 0) fileCount + 1 else fileCount) { idx ->
                val base = initial.getOrNull(idx) ?: MaterialChoice("x", null, true)
                val range = when (rand.nextInt(6)) {
                    0 -> base.range
                    1 -> null
                    2 -> MaterialRange(rand.nextInt(-2, 3), rand.nextInt(-5, 10), rand.nextInt(-5, 10))
                    3 -> MaterialRange(0, 0, 0)
                    4 -> MaterialRange(Int.MIN_VALUE, Int.MAX_VALUE, Int.MIN_VALUE)
                    else -> MaterialRange(0, 1, 0)
                }
                val title = if (rand.nextInt(3) == 0) rand.randomTitle() else base.title
                val included = if (rand.nextInt(5) == 0) !base.included else base.included
                MaterialChoice(title, range, included)
            }
            val current = if (rand.nextInt(6) == 0) context.copy(goal = context.goal + "!") else context

            val issue = batch.issue(choices, current)
            if (issue != null) issueHits.add(issue)
            if (choices.size != fileCount || current != context) {
                assertEquals(BatchIssue.CHANGED, issue)
            } else if (choices.none { it.included }) {
                assertEquals(BatchIssue.EMPTY, issue)
            }

            val confirmed = batch.confirm(choices, current)
            if (issue == null) {
                assertNotNull("confirm must succeed when issue is null", confirmed)
                confirmedCount++
                val added = confirmed!!.drop(originalEvidence.size)
                assertTrue(added.all { it.title.isNotBlank() && it.excerpt.isNotBlank() })
                assertEquals(BatchIssue.CHANGED, batch.issue(choices, current))
                batch.close()
                assertNull(batch.confirm(choices, current))
            } else {
                assertNull(confirmed)
                batch.close()
            }
            assertNull(batch.excerpt(0, MaterialChoice("t", MaterialRange(0, 0, 0), true)))
        }

        // Deterministic contract checks.
        val emptyCtx = MaterialContext("g", emptyList(), null, lookupSites = 0)
        val oneDoc = makeDoc("唯一文档内容")
        val simple = MaterialBatch(emptyCtx, listOf(oneDoc))
        assertEquals(BatchIssue.EMPTY, simple.issue(listOf(MaterialChoice("t", MaterialRange(0, 0, 0), false)), emptyCtx))
        assertNull(simple.confirm(listOf(MaterialChoice("t", MaterialRange(0, 0, 0), false)), emptyCtx))
        simple.close()
        assertEquals(BatchIssue.CHANGED, simple.issue(listOf(MaterialChoice("t", MaterialRange(0, 0, 0), true)), emptyCtx))
        assertTrue("expected CHANGED issue hit in fuzz", issueHits.contains(BatchIssue.CHANGED))
        assertTrue("expected EMPTY issue hit in fuzz", issueHits.contains(BatchIssue.EMPTY))
        assertTrue("expected at least one confirmed batch, got $confirmedCount", confirmedCount > 0)

        // MaterialContext.availableIn fuzz.
        repeat(150) {
            val taskId = listOf("p1", "p2", "", "😀")[rand.nextInt(4)]
            val version = listOf<Long?>(null, 0L, 1L, 2L, Long.MAX_VALUE)[rand.nextInt(5)]
            val ctx = MaterialContext(
                goal = "g",
                evidence = emptyList(),
                recipient = null,
                project = listOf<String?>(null, taskId)[rand.nextInt(2)],
                version = version,
                lookupSites = 0
            )
            val taskVersion = listOf(0L, 1L, 2L, Long.MAX_VALUE)[rand.nextInt(4)]
            val phase = TaskPhase.entries[rand.nextInt(TaskPhase.entries.size)]
            val offline = rand.nextBoolean()
            val task = AgentTaskState("g", TaskKind.DRAFT, 1L, id = taskId, phase = phase, version = taskVersion, offline = offline)
            val tasks = when (rand.nextInt(4)) {
                0 -> emptyList()
                1 -> listOf(task)
                2 -> listOf(task, task.copy(id = taskId + "x"))
                else -> listOf(task, task)
            }
            val box = Mailbox(paused = rand.nextBoolean(), tasks = tasks)
            val expected = !box.paused && if (ctx.project == null) ctx.version == null else
                box.tasks.singleOrNull { it.id == ctx.project }?.let {
                    ctx.version == it.version && it.cloud && !it.offline && it.phase != TaskPhase.DONE
                } == true
            assertEquals("availableIn mismatch for project=${ctx.project} version=${ctx.version}", expected, ctx.availableIn(box))
        }

        // ---- Explicit title validation discovery ----
        val bidiTitle = "报告\u202Eexe.txt"
        val formatTitle = "报告\u200B隐藏"
        assertFalse("MaterialBatch.validTitle must reject bidi override U+202E", MaterialBatch.validTitle(bidiTitle))
        assertFalse("MaterialBatch.validTitle must reject zero-width format U+200B", MaterialBatch.validTitle(formatTitle))
    }

    // ---------------------------------------------------------------------
    // 6. LetterDispatch.reconcile + PendingLetters invariants
    // ---------------------------------------------------------------------

    private class FakeDelivery : MailDelivery {
        val schedules = mutableListOf<Long>()
        val parts = mutableListOf<Long>()
        override fun schedule(time: Long) {
            schedules.add(time)
        }
        override fun part(time: Long) {
            parts.add(time)
        }
        override fun dismiss() {}
        override fun notifyUser() {}
    }

    @Test
    fun fuzzLetterDispatchReconcileAndPending() {
        val rand = Random(BASE_SEED + 6)
        val slot = LetterPolicy.daytime(1_800_000_000_000L)
        val baseAccess = LetterAccess(since = 1L, destination = "", cloudSince = 0L, notify = false, limit = 3, uncapped = false)
        val basePending = PendingLetters(
            id = "pid",
            due = slot + 1000L,
            started = slot - 1000L,
            remaining = listOf("hello"),
            proactive = false,
            grant = baseAccess
        )
        val baseBox = Mailbox(messages = listOf(Letter("hi", slot, dispatch = "pid")), pending = basePending)
        assertTrue("baseline pending must be valid", basePending.valid(baseBox, slot, baseAccess) { true })
        val baselineDelivery = FakeDelivery()
        val baselineDispatch = LetterDispatch(
            baselineDelivery, { slot }, { baseAccess }, { "" }, { true }, { emptyList<MemoryLink>() }
        )
        val baselineResult = baselineDispatch.reconcile(Mailbox(), baseBox)
        assertNotNull("baseline reconcile must retain valid new pending", baselineResult.pending)
        assertEquals("baseline reconcile must be idempotent", baselineResult, baselineDispatch.reconcile(baselineResult, baselineResult))

        val advanced = basePending.advance(baseBox, slot + 1000L)
        assertEquals(2, advanced.messages.size)
        assertNull(advanced.pending)
        assertTrue(advanced.unread)
        assertEquals("hello", advanced.messages.last().text)

        var validSurvivors = 1
        repeat(320) { iter ->
            val makeValid = rand.nextInt(3) == 0
            val access = LetterAccess(
                since = if (rand.nextInt(5) == 0) 0L else 1L,
                destination = listOf("", "dest", "other")[rand.nextInt(3)],
                cloudSince = if (rand.nextInt(5) == 0) 0L else 1L,
                notify = rand.nextBoolean(),
                limit = listOf(1, 3, 16)[rand.nextInt(3)],
                uncapped = rand.nextBoolean(),
                reflectSince = listOf(0L, 1L)[rand.nextInt(2)],
                independentChat = rand.nextBoolean(),
                initiativeLevel = listOf<Int?>(null, 0, 1, 2)[rand.nextInt(4)],
                useConnectedModel = rand.nextBoolean()
            )
            val recipient: String? = if (access.destination.isNotEmpty()) {
                if (rand.nextInt(4) == 0) "other" else access.destination
            } else if (rand.nextBoolean()) "dest" else null

            val id = if (!makeValid && rand.nextInt(10) == 0) "" else "p-$iter-${rand.nextInt(1000)}"
            val longPool = listOf(
                slot - 1000L, slot, slot + 1000L, 0L, 1L, -1L, Long.MIN_VALUE, Long.MAX_VALUE
            )
            val started = if (makeValid) slot - 1000L else longPool[rand.nextInt(longPool.size)]
            val due = if (makeValid) slot + 1000L else longPool[rand.nextInt(longPool.size)]
            val expiresAt = if (makeValid) slot + 30 * 60_000L else longPool[rand.nextInt(longPool.size)]
            val remaining = if (makeValid) {
                if (rand.nextBoolean()) listOf("ok") else listOf("one", "two")
            } else {
                when (rand.nextInt(8)) {
                    0 -> emptyList()
                    1 -> listOf(" ")
                    2 -> listOf("a", "b", "c")
                    3 -> listOf("a".repeat(361))
                    4 -> listOf("ok")
                    5 -> listOf("ok", "two")
                    6 -> listOf("😀")
                    else -> listOf("ok-$iter")
                }
            }
            val proactive = if (makeValid) rand.nextBoolean() else rand.nextBoolean()
            val wantsSource = makeValid && rand.nextBoolean()
            val sources = when {
                wantsSource -> listOf("home")
                makeValid -> emptyList()
                rand.nextInt(4) == 0 -> listOf("home")
                else -> emptyList()
            }
            val existsSet = if (wantsSource) setOf("home") else if (rand.nextBoolean()) emptySet() else setOf("home")
            val thread = if (makeValid && rand.nextInt(4) == 0) "t1" else if (!makeValid && rand.nextInt(3) == 0) "t1" else ""
            val thoughts = if (thread.isNotEmpty() && (!makeValid || rand.nextInt(4) != 0)) {
                listOf(Thought("s", "t", slot, slot + 1000L, id = thread, stage = ThoughtStage.SHARED))
            } else {
                emptyList()
            }
            val grant = if (!makeValid && rand.nextInt(5) == 0) {
                access.copy(
                    since = access.since xor 1L,
                    destination = "other",
                    cloudSince = access.cloudSince xor 1L,
                    reflectSince = access.reflectSince xor 1L,
                    independentChat = !access.independentChat
                )
            } else {
                access.copy(notify = rand.nextBoolean(), limit = listOf(1, 3)[rand.nextInt(2)])
            }
            val pending = PendingLetters(
                id = id,
                due = due,
                started = started,
                remaining = remaining,
                proactive = proactive,
                grant = grant,
                sources = sources,
                thread = thread,
                related = emptyList(),
                offer = null,
                homeFacts = if (rand.nextBoolean()) listOf(MemoryLink("f1", 1L, "fp")) else emptyList(),
                suggestedList = if (rand.nextBoolean()) "list" else "",
                expiresAt = expiresAt
            )
            val paused = if (makeValid && proactive && rand.nextInt(3) != 0) false else rand.nextBoolean()
            val messages = if (makeValid) {
                listOf(Letter("hi", slot, dispatch = id))
            } else {
                when (rand.nextInt(5)) {
                    0 -> emptyList()
                    1 -> listOf(
                        Letter("hi", slot, dispatch = id),
                        Letter("task", slot + 1L, taskId = "task", dispatch = "other")
                    )
                    2 -> listOf(Letter("x", slot, dispatch = "other"))
                    3 -> listOf(Letter("hi", slot, taskId = "task", dispatch = id))
                    else -> listOf(Letter("hi", slot, dispatch = id))
                }
            }
            val memory = PartnerMemory(shareHome = rand.nextBoolean(), since = 1L, destination = access.destination)
            val box = Mailbox(
                messages = messages,
                paused = paused,
                thoughts = thoughts,
                memory = memory,
                workGuidance = if (rand.nextBoolean()) WorkGuidance() else WorkGuidance("pref"),
                pending = pending
            )
            val previousPending = when (rand.nextInt(4)) {
                0 -> null
                1 -> pending
                2 -> pending.copy(id = "old-$iter")
                else -> pending.copy(due = pending.due)
            }
            val previous = box.copy(
                pending = previousPending,
                memory = if (rand.nextInt(3) == 0) memory.copy(shareHome = !memory.shareHome) else memory,
                workGuidance = if (rand.nextInt(3) == 0) WorkGuidance("changed") else box.workGuidance
            )

            val delivery = FakeDelivery()
            val dispatch = LetterDispatch(
                delivery,
                { slot },
                { access },
                { recipient },
                { source -> existsSet.contains(source) },
                { mem -> if (mem.shareHome) listOf(MemoryLink("f1", 1L, "fp")) else emptyList() }
            )
            val result = dispatch.reconcile(previous, box)
            if (box.pending == null) {
                assertSame("reconcile with null pending must return same box", box, result)
                return@repeat
            }
            assertEquals("reconcile must only change pending", box.copy(pending = result.pending), result)
            val surviving = result.pending
            if (surviving != null) {
                validSurvivors++
                assertTrue("surviving pending must be valid", surviving.valid(box, slot, access) { existsSet.contains(it) })
                if (surviving.grant.destination.isNotEmpty()) {
                    assertEquals("surviving pending destination must match recipient", recipient, surviving.grant.destination)
                }
                if (previous.pending?.id == box.pending.id &&
                    (box.memory != previous.memory || box.workGuidance != previous.workGuidance)
                ) {
                    fail("reconcile must clear pending when memory/workGuidance changes for same pending id")
                }
            }
            val again = dispatch.reconcile(result, result)
            assertEquals("reconcile must be idempotent", result, again)
            delivery.parts.clear()
            dispatch.saved(previous, result)
            if (previous.pending != result.pending) {
                assertEquals(listOf(result.pending?.due ?: 0L), delivery.parts)
            } else {
                assertTrue("saved() must not reschedule unchanged pending", delivery.parts.isEmpty())
            }
        }
        assertTrue("expected valid pending survivors, got $validSurvivors", validSurvivors > 1)

        // Direct valid() boundary rejection (no crash on extreme values / empty remaining).
        val emptyPending = basePending.copy(remaining = emptyList())
        assertFalse(emptyPending.valid(baseBox, slot, baseAccess) { true })
        val extremePending = basePending.copy(
            started = Long.MIN_VALUE, due = Long.MAX_VALUE, expiresAt = Long.MIN_VALUE
        )
        assertFalse(extremePending.valid(baseBox, slot, baseAccess) { true })
        val blankPending = basePending.copy(remaining = listOf("   "))
        assertFalse(blankPending.valid(baseBox, slot, baseAccess) { true })
        val tooLongPending = basePending.copy(remaining = listOf("a".repeat(361)))
        assertFalse(tooLongPending.valid(baseBox, slot, baseAccess) { true })
    }

    // ---------------------------------------------------------------------
    // 7. MeetingSource drafts/current + duplicate timestamp discovery
    // ---------------------------------------------------------------------

    private val meetingNow = 1_800_000_000_000L

    private fun meetingItem(
        id: String = "notice",
        title: String = "周会",
        body: String = "明天 10:30 开会",
        thread: String = "thread",
        timestamp: Long = meetingNow
    ) = InfoItem(
        id = id,
        kind = InfoSourceKind.NOTIFICATION,
        sourcePkg = "com.google.android.gm",
        sourceLabel = "Demo",
        title = title,
        body = body,
        timestamp = timestamp,
        handled = false,
        threadKey = thread
    )

    @Test
    fun fuzzMeetingSourceDraftsAndCurrent() {
        val rand = Random(BASE_SEED + 7)
        val access = InboxAccess(notifications = true)
        val base = meetingItem()
        val baseStep = MeetingSource.drafts(listOf(base), access, meetingNow).single()
        assertEquals(NimTool.CALENDAR, baseStep.tool)
        assertNotNull(baseStep.start)
        assertTrue(baseStep.start!! > meetingNow)
        assertNotNull(baseStep.mailVersion)
        assertEquals(44, baseStep.mailVersion!!.length)
        assertTrue(MeetingSource.current(baseStep, listOf(base), access, meetingNow))
        assertFalse(MeetingSource.current(baseStep, emptyList(), access, meetingNow))
        assertFalse(MeetingSource.current(baseStep, listOf(base), InboxAccess(), meetingNow))
        assertFalse(MeetingSource.current(baseStep.copy(start = baseStep.start!! + 1L), listOf(base), access, meetingNow))

        var nonEmptyDrafts = 0
        repeat(280) {
            val count = rand.nextInt(0, 5)
            val items = List(count) { idx ->
                val id = if (rand.nextInt(5) == 0) rand.weirdString(20) else "id-$idx-${rand.nextInt(100)}"
                val title = if (rand.nextInt(4) == 0) rand.weirdString(50) else listOf("周会", "会议通知", "Meeting", "评审")[rand.nextInt(4)]
                val body = when (rand.nextInt(5)) {
                    0 -> "明天 10:30 开会"
                    1 -> "明天 14:00 项目评审"
                    2 -> rand.weirdString(120)
                    3 -> "明天 10:30 开会 取消"
                    else -> "2030-06-15 14:30 会议"
                }
                InfoItem(
                    id = id,
                    kind = InfoSourceKind.NOTIFICATION,
                    sourcePkg = listOf("com.google.android.gm", "com.microsoft.office.outlook", "com.random", "")[rand.nextInt(4)],
                    sourceLabel = "Demo",
                    title = title,
                    body = body,
                    timestamp = meetingNow + rand.nextLong(-1000L, 1000L),
                    handled = rand.nextInt(5) == 0,
                    threadKey = listOf("", "t1", "t2", "😀")[rand.nextInt(4)]
                )
            }
            val allowed = if (rand.nextInt(6) == 0) InboxAccess() else access
            val result = runCatching { MeetingSource.drafts(items, allowed, meetingNow) }
            assertTrue("MeetingSource.drafts threw: ${result.exceptionOrNull()}", result.isSuccess)
            val drafts = result.getOrThrow()
            if (drafts.isNotEmpty()) nonEmptyDrafts++
            for (step in drafts) {
                assertEquals(NimTool.CALENDAR, step.tool)
                assertTrue(step.text.isNotBlank())
                assertNotNull(step.start)
                assertNotNull(step.mailVersion)
                assertEquals(44, step.mailVersion!!.length)
                assertTrue("current() must recognize its own generated draft", MeetingSource.current(step, items, allowed, meetingNow))
            }
            val repeated = MeetingSource.drafts(items, allowed, meetingNow)
            assertEquals(
                "drafts() must be deterministic",
                drafts.map { it.mailVersion to it.start },
                repeated.map { it.mailVersion to it.start }
            )
            for (step in drafts) {
                assertFalse(MeetingSource.current(step.copy(start = (step.start ?: 0L) + 1L), items, allowed, meetingNow))
            }
        }
        assertTrue("expected some valid meeting drafts in fuzz, got $nonEmptyDrafts", nonEmptyDrafts > 0)

        // Newer timestamp in the same thread deterministically wins.
        val older = meetingItem(id = "older", body = "明天 09:00 开会")
        val newer = meetingItem(id = "newer", body = "明天 11:00 开会", timestamp = meetingNow + 1L)
        val pair = MeetingSource.drafts(listOf(older, newer), access, meetingNow)
        assertEquals(1, pair.size)

        // ---- Explicit duplicate-timestamp tie discovery ----
        val dupA = meetingItem(id = "dup-a")
        val dupB = meetingItem(id = "dup-b")
        val single = MeetingSource.drafts(listOf(dupA), access, meetingNow)
        assertEquals("single notification must produce one calendar draft", 1, single.size)
        val both = MeetingSource.drafts(listOf(dupA, dupB), access, meetingNow)
        assertEquals(
            "two identical notifications with equal timestamp must still yield one draft, not zero",
            1,
            both.size
        )
    }

    // ---------------------------------------------------------------------
    // 8. Android-coupled entry points static audit marker
    // ---------------------------------------------------------------------

    @Test
    fun staticAuditMarker() {
        // LetterWorker / LetterBox / Initiative depend on Android Context, WorkManager or the
        // encrypted JsonStore and are not instantiated in JVM fuzz tests. Their boundary logic is
        // audited in T15_CoreLetters_2.md; this test locks the pure helper contract in LetterWorker.
        assertTrue(canPostLetter(true, true))
        assertFalse(canPostLetter(true, false))
        assertFalse(canPostLetter(false, true))
        assertFalse(canPostLetter(false, false))
        assertEquals(-1, LetterPolicy.topic("密码 1234567"))
    }
}
