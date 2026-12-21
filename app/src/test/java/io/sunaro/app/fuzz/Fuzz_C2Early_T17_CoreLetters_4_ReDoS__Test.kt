// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.evolution.LongTermFact
import io.sunaro.app.core.letters.*
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.nio.charset.CharacterCodingException
import java.security.MessageDigest
import kotlin.random.Random
import kotlin.text.CharCategory

class Fuzz_C2Early_T17_CoreLetters_4_ReDoS__Test {

    private val pool: List<Char> = buildList {
        addAll("abcXYZ019 -_./:@?#\\\"'<>=&;%+[]{}()\n\r\t".toList())
        add('\u0000'); add('\u0001'); add('\u0007'); add('\u001F'); add('\u007F'); add('\u0085')
        add('中'); add('文'); add('我'); add('喜'); add('欢'); add('请'); add('记'); add('住')
        add('\u202E'); add('\u202C'); add('\u2066'); add('\u2069'); add('\u200E'); add('\u200F')
        add('\u200B'); add('\uFEFF'); add('\uFFFD'); add('\u00A0'); add('\u3000')
        add('\uD800'); add('\uDC00'); add('\uD83D'); add('\uDE00')
    }

    private fun addIssue(issues: MutableList<String>, message: String) {
        if (issues.size < 64) issues += message
    }

    private fun randomText(rnd: Random, maxLen: Int = 64): String {
        val n = if (maxLen <= 0) 0 else rnd.nextInt(0, maxLen + 1)
        val sb = StringBuilder(n)
        repeat(n) { sb.append(pool[rnd.nextInt(pool.size)]) }
        return sb.toString()
    }

    private fun mutate(rnd: Random, source: String, maxExtra: Int = 8): String {
        val sb = StringBuilder(source)
        repeat(rnd.nextInt(0, maxExtra + 1)) {
            val pos = if (sb.isEmpty()) 0 else rnd.nextInt(0, sb.length + 1)
            when (rnd.nextInt(4)) {
                0 -> sb.insert(pos.coerceIn(0, sb.length), pool[rnd.nextInt(pool.size)])
                1 -> if (sb.isNotEmpty()) sb.deleteCharAt(pos.coerceAtMost(sb.length - 1))
                2 -> if (sb.isNotEmpty()) sb.setCharAt(rnd.nextInt(sb.length), pool[rnd.nextInt(pool.size)])
                else -> sb.insert(pos.coerceIn(0, sb.length), randomText(rnd, 8))
            }
        }
        return sb.toString()
    }

    private fun hasUnpairedSurrogate(value: String): Boolean {
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c.isHighSurrogate()) {
                if (i + 1 >= value.length || !value[i + 1].isLowSurrogate()) return true
                i += 2
            } else if (c.isLowSurrogate()) {
                return true
            } else {
                i++
            }
        }
        return false
    }

    private fun hasFormat(value: String) = value.any { it.category == CharCategory.FORMAT }

    private fun hasUnicodeSeparator(value: String) = value.any { it == '\u2028' || it == '\u2029' }

    private fun isValidUtf16(value: String) =
        runCatching { value.encodeToByteArray(throwOnInvalidSequence = true) }.isSuccess

    private fun isExpectedDocumentFailure(t: Throwable): Boolean =
        t is ProjectDocument.Oversize || t is ProjectDocument.Unsupported ||
            t is ProjectDocument.Empty || t is IllegalArgumentException ||
            t is CharacterCodingException

    private fun xmlEscape(value: String): String = buildString {
        for (c in value) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> {
                    val valid = c == '\t' || c == '\n' || c == '\r' ||
                        (c.code >= 0x20 && c !in '\uD800'..'\uDFFF')
                    if (valid) append(c)
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // 1. PageResearch: ReDoS / super-long repeats / surrogate / bidi / NUL
    // ---------------------------------------------------------------------
    @Test(timeout = 120_000)
    fun fuzzPageResearchRegexAndUnicodeBoundaries() {
        val rnd = Random(0x01D00 + 0)
        val issues = mutableListOf<String>()
        val base = requireNotNull(ArticleAddress.parse("https://example.com/docs/start"))

        val longRepeats = listOf(
            "a".repeat(4000),
            "\u202E".repeat(700),
            "\uD800".repeat(700),
            "\u0000".repeat(700),
            "删除".repeat(600),
            "not ".repeat(600),
            "1".repeat(4000) + "." + "2".repeat(1500) + "%",
            "a。".repeat(1600)
        )
        val hrefs = listOf(
            "/docs/next", "https://other.example.org/x", "//other.example.org/x",
            "/delete/1", "/accounts/login", "/%2e%2e/x", "/../x", "/ok?x=1", "/ok#f",
            "", " ", "mailto:a@b.com", "javascript:alert(1)", "/中文/路径", "/%E4%B8%AD",
            "/\\evil", "/a\u0000b", "/a\u202Eb", "/" + "a".repeat(1100),
            "/confirm", "/admin/panel", "/buy/now", "/Download/file", "/safe/page",
            "/\uD800", "/\uDC00x", "/\u2066rtl\u2069", "/" + "a".repeat(500)
        )

        repeat(380) { round ->
            val raw = if (round % 31 == 0) {
                longRepeats[rnd.nextInt(longRepeats.size)] + randomText(rnd, 24)
            } else if (round % 17 == 0) {
                randomText(rnd, 2500)
            } else {
                randomText(rnd, 140)
            }

            try {
                val q = PageResearch.publicQuery(raw)
                if (q != null) {
                    if (q.length !in 2..100 || q != q.trim() || q.any(Char::isISOControl) ||
                        q.any { !it.isLetterOrDigit() && it !in " -+" } || q.none(Char::isLetter) ||
                        q.count(Char::isDigit) >= 7 || !Lookup(q, false).allowed() || hasFormat(q)) {
                        addIssue(issues, "round=$round publicQuery invariant broken q=${q.take(60)}")
                    }
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round publicQuery threw ${t::class.java.name}: ${t.message}")
            }

            val seedInput = when (rnd.nextInt(6)) {
                0 -> raw
                1 -> listOf("https://example.com/a", "https://example.org/b")
                    .joinToString(if (rnd.nextBoolean()) "\n" else "\r\n")
                2 -> "https://example.com/" + randomText(rnd, rnd.nextInt(0, 220))
                3 -> listOf("https://example.com/a", "https://example.org/b", "https://third.example.net/c")
                    .shuffled(rnd).take(rnd.nextInt(1, 4))
                    .joinToString("\n") { mutate(rnd, it, 5) }
                4 -> listOf("https://example.com/a", "https://example.com/b")
                    .joinToString("\n") + "\n" + randomText(rnd, 30)
                else -> raw.take(1922) + "\nhttps://example.org/" + randomText(rnd, 20)
            }
            try {
                val seeds = PageResearch.seeds(seedInput)
                if (seeds != null) {
                    if (seeds.size !in 1..3 || seeds.map { it.url.host }.distinct().size != seeds.size ||
                        !seeds.all(PageResearch::safeSeed)) {
                        addIssue(issues, "round=$round seeds invariant broken input=${seedInput.take(80)}")
                    }
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round seeds threw ${t::class.java.name}: ${t.message}")
            }

            val path = mutate(rnd, hrefs[rnd.nextInt(hrefs.size)], if (round % 19 == 0) 1100 else 8)
            val quote = if (rnd.nextBoolean()) '"' else '\''
            val tag = when (rnd.nextInt(6)) {
                0 -> "a href=$quote$path$quote"
                1 -> "A HREF = \"$path\""
                2 -> "a data-x=\"1\" href='$path'"
                3 -> randomText(rnd, 50) + " href=\"$path\""
                4 -> "href" + " ".repeat(rnd.nextInt(0, 60)) + "=\n\"$path\""
                else -> "a href=\"$path\"" + "x".repeat(rnd.nextInt(0, 40))
            }
            val allowCandidate = rnd.nextBoolean()
            try {
                val resolved = PageResearch.resolve(base, tag, allowCandidate)
                if (tag.length > 1024 && resolved != null) {
                    addIssue(issues, "round=$round resolve accepted tag longer than 1024")
                }
                if (resolved != null) {
                    if (!resolved.url.isHttps || resolved.url.port != 443 ||
                        resolved.url.username.isNotEmpty() || resolved.url.password.isNotEmpty() ||
                        resolved.url.query != null || resolved.url.fragment != null) {
                        addIssue(issues, "round=$round resolve invalid address ${resolved.url}")
                    }
                    if (!allowCandidate && resolved.url.host != base.url.host) {
                        addIssue(issues, "round=$round resolve crossed host without allowCandidate")
                    }
                    if (!PageResearch.safeSeed(resolved)) {
                        addIssue(issues, "round=$round resolve returned unsafe path ${resolved.url}")
                    }
                    if (resolved.url.pathSegments.any { seg ->
                            seg.any { it.isISOControl() || it.category == CharCategory.FORMAT }
                        }) {
                        addIssue(issues, "round=$round resolve returned control/FORMAT segment")
                    }
                    val reparsed = ArticleAddress.parse(resolved.url.toString())
                    if (reparsed == null || reparsed.url.toString() != resolved.url.toString()) {
                        addIssue(issues, "round=$round resolve roundtrip failed for ${resolved.url}")
                    }
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round resolve threw ${t::class.java.name} tag=${tag.take(80)}")
            }

            val report = buildString {
                append(randomText(rnd, 60))
                repeat(rnd.nextInt(0, 5)) { append(" [S").append(rnd.nextInt(-1, 9)).append("] ") }
                append(randomText(rnd, 40))
            }
            val excerpt = buildString {
                repeat(rnd.nextInt(0, 5)) { append(randomText(rnd, 40)).append('。') }
            }
            val id = rnd.nextInt(-1, 9)
            try {
                val review = assessCitation(report, id, excerpt)
                assertNotNull(review)
            } catch (t: Throwable) {
                addIssue(issues, "round=$round assessCitation threw ${t::class.java.name}: ${t.message}")
            }
        }

        // Deterministic adversarial probes for regex backtracking and unicode boundaries.
        try {
            assertNull("publicQuery must reject >100 chars",
                PageResearch.publicQuery("a" + "b".repeat(8000)))
            assertNull("publicQuery must reject NUL", PageResearch.publicQuery("a\u0000b"))
            assertNull("publicQuery must reject bidi FORMAT", PageResearch.publicQuery("a\u202Eb"))
            assertNull("publicQuery must reject lone surrogate", PageResearch.publicQuery("a\uD800b"))
            val exact = PageResearch.publicQuery("a" + " ".repeat(98) + "b")
            if (exact == null || exact.length != 100) addIssue(issues, "publicQuery rejected valid 100-char query")
        } catch (t: Throwable) {
            addIssue(issues, "publicQuery deterministic probe threw ${t::class.java.name}: ${t.message}")
        }
        try {
            assertNull("resolve must reject >1024 tag",
                PageResearch.resolve(base, "a href=\"" + "a".repeat(1200) + "\""))
        } catch (t: Throwable) {
            addIssue(issues, "resolve long-tag probe threw ${t::class.java.name}: ${t.message}")
        }
        try {
            assertNull("seeds must reject >1922 chars",
                PageResearch.seeds("https://example.com/" + "a".repeat(2200)))
        } catch (t: Throwable) {
            addIssue(issues, "seeds long probe threw ${t::class.java.name}: ${t.message}")
        }
        try {
            val review = assessCitation(
                "用户喜欢苹果" + " [S1]".repeat(2500),
                1,
                "用户喜欢苹果。"
            )
            assertNotNull(review)
        } catch (t: Throwable) {
            addIssue(issues, "assessCitation repeated-marker probe threw ${t::class.java.name}: ${t.message}")
        }
        try {
            val review = assessCitation(
                "结论 " + "\u202E\u0000\uD800".repeat(500) + " [S1]",
                1,
                "结论\u202E\u0000\uD800。"
            )
            assertNotNull(review)
        } catch (t: Throwable) {
            addIssue(issues, "assessCitation unicode probe threw ${t::class.java.name}: ${t.message}")
        }

        assertTrue("PageResearch fuzz issues:\n" + issues.joinToString("\n"), issues.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 2. PartnerMemory / WorkGuidance: ReDoS, long context, bidi, NUL, surrogate
    // ---------------------------------------------------------------------
    @Test(timeout = 120_000)
    fun fuzzPartnerMemoryRegexAndControlBoundaries() {
        val rnd = Random(0x01D00 + 1)
        val issues = mutableListOf<String>()
        val grant = LetterAccess(since = 1L, destination = "svc-main", cloudSince = 1L, independentChat = true)
        assertTrue("grant fixture must be enabled", grant.enabled)
        val prefixes = listOf(
            "我喜欢", "请记住", "我更喜欢", "以后请", "下次请", "I prefer ", "I like ",
            "记住：", "回答请简短", "请用中文回复", "我通常", "please remember "
        )

        repeat(400) { round ->
            val longTail = if (round % 41 == 0) "a".repeat(rnd.nextInt(1500, 6000)) else ""
            val baseText = prefixes[rnd.nextInt(prefixes.size)] + randomText(rnd, 60)
            val text = when (rnd.nextInt(6)) {
                0 -> baseText + longTail
                1 -> randomText(rnd, 180)
                2 -> baseText + " ".repeat(rnd.nextInt(0, 30)) + mutate(rnd, baseText, 8)
                3 -> "I like " + mutate(rnd, randomText(rnd, 70), 8)
                4 -> ("回答请简短" + randomText(rnd, 40)).take(160) + longTail.take(20)
                else -> mutate(rnd, baseText, 12) + longTail.take(120)
            }

            val authorize = rnd.nextBoolean()
            try {
                val edited = WorkGuidance().edit(text, grant, authorize)
                if (edited != null) {
                    val clean = text.trim()
                    if (clean.isEmpty()) {
                        if (edited != WorkGuidance()) addIssue(issues, "round=$round edit blank not default")
                    } else {
                        if (edited.text != clean) addIssue(issues, "round=$round edit text not trimmed")
                        if (edited.text.length > 600 ||
                            edited.text.any { it.isISOControl() && it !in "\n\r\t" } ||
                            hasFormat(edited.text) || hasUnpairedSurrogate(edited.text)) {
                            addIssue(issues, "round=$round edit admitted invalid text")
                        }
                        if (authorize) {
                            if (!edited.approved(grant)) {
                                addIssue(issues, "round=$round edit(authorize=true) not approved")
                            }
                        } else if (!edited.draft) {
                            addIssue(issues, "round=$round edit(authorize=false) was not draft")
                        }
                    }
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round WorkGuidance.edit threw ${t::class.java.name}: ${t.message}")
            }

            try {
                val gText = if (rnd.nextBoolean()) text.take(700) else randomText(rnd, 90)
                val gDest = randomText(rnd, 30)
                val gSince = rnd.nextLong(0L, 3L)
                val gRev = randomText(rnd, 10)
                val wg = WorkGuidance(gText, gDest, gSince, gRev)
                val g = grant.copy(destination = gDest, cloudSince = gSince)
                val ok = wg.approved(g)
                if (ok) {
                    if (gText.isBlank() || gText.length > 600 ||
                        gText.any { it.isISOControl() && it !in "\n\r\t" } ||
                        hasFormat(gText) || hasUnpairedSurrogate(gText) ||
                        gDest.isBlank() || gDest.any(Char::isISOControl) ||
                        hasFormat(gDest) || hasUnpairedSurrogate(gDest)) {
                        addIssue(issues, "round=$round WorkGuidance.approved accepted invalid state")
                    }
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round WorkGuidance.approved threw ${t::class.java.name}: ${t.message}")
            }

            val mem = PartnerMemory(since = 1L, destination = "svc-main", learning = true, enabled = true)
            val time = rnd.nextLong(-1000L, 5000L)
            try {
                val learned = mem.learn(text, time)
                for (entry in learned.saved + learned.suggestions) {
                    if (entry.text.isBlank() || entry.text.length > 160 ||
                        entry.text.any(Char::isISOControl) || hasFormat(entry.text) ||
                        hasUnpairedSurrogate(entry.text)) {
                        addIssue(issues, "round=$round learn stored invalid text=${entry.text.take(40)}")
                    }
                }
                if (learned.saved.size + learned.links.size > 16) {
                    addIssue(issues, "round=$round learn exceeded saved+links capacity")
                }
                if (learned.suggestions.size > 5) {
                    addIssue(issues, "round=$round learn exceeded suggestions capacity")
                }

                val cleanForStore = if (rnd.nextInt(5) == 0) {
                    prefixes[rnd.nextInt(prefixes.size)] + randomText(rnd, rnd.nextInt(0, 220))
                } else {
                    randomText(rnd, rnd.nextInt(0, 200))
                }
                val poolEntries = learned.saved + learned.suggestions
                val original = if (rnd.nextBoolean() && poolEntries.isNotEmpty()) {
                    poolEntries[rnd.nextInt(poolEntries.size)]
                } else null
                val conflicts = learned.conflicts(cleanForStore, original)
                if (rnd.nextInt(5) == 0 && conflicts.isNotEmpty()) {
                    val misuse = learned.store(cleanForStore, time, original, conflicts.drop(1))
                    if (misuse != null) addIssue(issues, "round=$round store accepted mismatched replace list")
                }
                val stored = learned.store(cleanForStore, time, original, conflicts)
                if (stored != null) {
                    if (stored.saved.any {
                            it.text.isBlank() || it.text.length > 160 ||
                                it.text.any(Char::isISOControl) || hasFormat(it.text) ||
                                hasUnpairedSurrogate(it.text)
                        }) {
                        addIssue(issues, "round=$round store persisted invalid text")
                    }
                    if (stored.saved.size + stored.links.size > 16) {
                        addIssue(issues, "round=$round store exceeded capacity")
                    }
                    if (stored.saved.firstOrNull()?.text != cleanForStore.trim()) {
                        addIssue(issues, "round=$round store did not put clean entry first")
                    }
                }

                val context = if (round % 53 == 0) {
                    "回答简短".repeat(2000) + randomText(rnd, 40)
                } else if (round % 11 == 0) {
                    "a".repeat(rnd.nextInt(1000, 12000)) + "回答"
                } else {
                    "回答简短" + randomText(rnd, 100)
                }
                val facts = List(rnd.nextInt(0, 5)) { index ->
                    val summary = if (rnd.nextInt(4) == 0) {
                        randomText(rnd, 180)
                    } else {
                        prefixes[rnd.nextInt(prefixes.size)] + randomText(rnd, 80)
                    }
                    LongTermFact(
                        id = "f$index",
                        category = if (rnd.nextBoolean()) "preference" else "偏好",
                        summary = summary,
                        sourceScope = if (rnd.nextBoolean()) "USER" else "MAIN",
                        updatedAt = rnd.nextLong(0L, 10000L)
                    )
                }
                val selected = learned.select(context, facts)
                if (selected.size > 3) addIssue(issues, "round=$round select returned >3 items")
                for (item in selected) {
                    if (item.isBlank() || item.any(Char::isISOControl) ||
                        hasFormat(item) || hasUnpairedSurrogate(item)) {
                        addIssue(issues, "round=$round select emitted invalid text=${item.take(40)}")
                    }
                }
                val linked = learned.linked(facts)
                for ((link, fact) in linked) {
                    if (link != MemoryLink.of(fact)) addIssue(issues, "round=$round linked fingerprint mismatch")
                }
                for (fact in facts) {
                    val link = MemoryLink.of(fact)
                    if (!Regex("[0-9a-f]{64}").matches(link.fingerprint)) {
                        addIssue(issues, "round=$round MemoryLink digest malformed=${link.fingerprint.take(20)}")
                    }
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round PartnerMemory operation threw ${t::class.java.name}: ${t.message}")
            }

            try {
                val ok = PartnerMemory.looksLikePreference(text)
                if (ok && (text.length !in 5..160 || text.any(Char::isISOControl) ||
                        hasFormat(text) || hasUnpairedSurrogate(text))) {
                    addIssue(issues, "round=$round looksLikePreference accepted invalid text")
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round looksLikePreference threw ${t::class.java.name}")
            }
        }

        // Persisted/deserialized saved entries bypass learn()/store() validation and are re-emitted by select().
        try {
            val dirtyText = "回答\u202E\u0000\uD800简短"
            val dirtyMem = PartnerMemory(
                enabled = true,
                saved = listOf(NimMemory(dirtyText, 0L))
            )
            val out = dirtyMem.select("", emptyList())
            if (out.any { hasFormat(it) || it.any(Char::isISOControl) || hasUnpairedSurrogate(it) }) {
                addIssue(issues, "PartnerMemory.select emitted unvalidated persisted saved text=${out.firstOrNull()?.take(40)}")
            }
        } catch (t: Throwable) {
            addIssue(issues, "PartnerMemory.select persisted probe threw ${t::class.java.name}: ${t.message}")
        }

        // Boundary probe: U+2028/U+2029 are Zl/Zp (neither ISOControl nor FORMAT) and bypass text guards.
        try {
            val editedSep = WorkGuidance().edit("回答\u2028简短\u2029正文", grant, true)
            if (editedSep != null && hasUnicodeSeparator(editedSep.text)) {
                addIssue(issues, "WorkGuidance.edit accepted U+2028/U+2029 line/paragraph separator")
            }
            val memSep = PartnerMemory(since = 1L, destination = "svc-main", learning = true, enabled = true)
            val storedSep = memSep.store("请回答\u2028简短", 10L)
            if (storedSep != null && (storedSep.saved + storedSep.suggestions).any { hasUnicodeSeparator(it.text) }) {
                addIssue(issues, "PartnerMemory.store accepted U+2028/U+2029 line/paragraph separator")
            }
            if (PartnerMemory.looksLikePreference("请记住\u2028偏好")) {
                addIssue(issues, "PartnerMemory.looksLikePreference accepted U+2028 separator")
            }
        } catch (t: Throwable) {
            addIssue(issues, "Unicode separator probe threw ${t::class.java.name}: ${t.message}")
        }

        assertTrue("PartnerMemory fuzz issues:\n" + issues.joinToString("\n"), issues.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 3. PendingLetters / ProjectAccess: extremes, long repeats, dirty fields
    // ---------------------------------------------------------------------
    @Test(timeout = 120_000)
    fun fuzzPendingLettersAndProjectAccessBoundaries() {
        val rnd = Random(0x01D00 + 2)
        val issues = mutableListOf<String>()
        val baseGrant = LetterAccess(since = 1L, destination = "", cloudSince = 0L)
        assertTrue("base grant fixture must be enabled", baseGrant.enabled)
        val timeChoices = longArrayOf(
            Long.MIN_VALUE, -1L, 0L, 1L, 1000L,
            1000L + 30 * LetterPolicy.MINUTE,
            Long.MAX_VALUE - 1000L, Long.MAX_VALUE
        )

        repeat(360) { round ->
            val id = "d$round"
            val threadId = "t$round"
            val thought = Thought("s", "t", 1L, 2L, id = threadId, stage = ThoughtStage.SHARED)
            val box = Mailbox(
                messages = listOf(Letter("msg", 1L, dispatch = id)),
                paused = rnd.nextBoolean(),
                thoughts = listOf(thought)
            )
            val started = timeChoices[rnd.nextInt(timeChoices.size)]
            val time = timeChoices[rnd.nextInt(timeChoices.size)]
            val due = timeChoices[rnd.nextInt(timeChoices.size)]
            val expiresAt = timeChoices[rnd.nextInt(timeChoices.size)]
            val remaining = List(rnd.nextInt(0, 4)) {
                if (rnd.nextInt(5) == 0) "a".repeat(rnd.nextInt(300, 520)) else randomText(rnd, 420)
            }
            val proactive = rnd.nextBoolean()
            val thread = if (rnd.nextBoolean()) "" else threadId
            val sources = if (rnd.nextBoolean()) emptyList<String>() else listOf("src")
            val pending = PendingLetters(
                id = id, due = due, started = started, remaining = remaining,
                proactive = proactive, grant = baseGrant, sources = sources,
                thread = thread, expiresAt = expiresAt
            )

            try {
                val valid = pending.valid(box, time, baseGrant) { true }
                if (valid) {
                    if (remaining.size !in 1..2) addIssue(issues, "round=$round valid accepted remaining.size=${remaining.size}")
                    for (text in remaining) {
                        if (text.isBlank() || text.length > 360 || text.any(Char::isISOControl) ||
                            hasFormat(text) || !isValidUtf16(text)) {
                            addIssue(issues, "round=$round valid accepted dirty remaining text")
                        }
                    }
                    if (started <= 0L || time < started || time - started > 30 * LetterPolicy.MINUTE) {
                        addIssue(issues, "round=$round valid accepted invalid started/time")
                    }
                    if (due <= started || due - started > 30 * LetterPolicy.MINUTE) {
                        addIssue(issues, "round=$round valid accepted invalid due")
                    }
                    if (maxOf(due, time) > expiresAt) {
                        addIssue(issues, "round=$round valid accepted expired pending")
                    }
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round PendingLetters.valid threw ${t::class.java.name}: ${t.message}")
            }

            try {
                val next = pending.advance(box, time)
                if (time < due || remaining.isEmpty()) {
                    if (next != box) addIssue(issues, "round=$round advance changed box when not deliverable")
                } else {
                    if (next.messages.lastOrNull()?.text != cleanLetterText(remaining.first())) {
                        addIssue(issues, "round=$round advance did not append first remaining line")
                    }
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round PendingLetters.advance threw ${t::class.java.name}: ${t.message}")
            }

            try {
                val nextTime = PendingLetters.nextTime(time, remaining.firstOrNull().orEmpty())
                if (nextTime < time) {
                    addIssue(issues, "round=$round nextTime overflowed to past time=$time next=$nextTime")
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round PendingLetters.nextTime threw ${t::class.java.name}: ${t.message}")
            }

            try {
                val lines = when (rnd.nextInt(4)) {
                    0 -> emptyList()
                    1 -> listOf("正文$round")
                    else -> listOf("正文$round", "后续$round").take(rnd.nextInt(2, 3))
                }
                val checklist = if (rnd.nextBoolean()) "清单$round" else ""
                val reply = PartnerReply(lines = lines, checklist = checklist)
                val before = Mailbox(messages = listOf(Letter("old", 1L, dispatch = "old")))
                val received = before.receiveFirst(reply, time, baseGrant)
                if (lines.isEmpty()) {
                    if (received != before) addIssue(issues, "round=$round receiveFirst changed box for empty lines")
                } else {
                    if (received.messages.lastOrNull()?.text != lines.first()) {
                        addIssue(issues, "round=$round receiveFirst did not append first line")
                    }
                    val expectedPending = lines.size > 1
                    if ((received.pending != null) != expectedPending) {
                        addIssue(issues, "round=$round receiveFirst pending presence mismatch")
                    }
                    if (received.pending != null && received.pending?.remaining != lines.drop(1).take(2)) {
                        addIssue(issues, "round=$round receiveFirst pending remaining mismatch")
                    }
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round receiveFirst threw ${t::class.java.name}: ${t.message}")
            }

            try {
                val target = if (rnd.nextInt(4) == 0) null else LetterTarget(
                    id = randomText(rnd, rnd.nextInt(0, 50)),
                    label = "label"
                )
                val access = LetterAccess(
                    since = rnd.nextInt(0, 2).toLong(),
                    destination = randomText(rnd, rnd.nextInt(0, 30)),
                    cloudSince = rnd.nextLong(-1L, 2L),
                    independentChat = rnd.nextBoolean()
                )
                val recipient = ProjectRecipient.from(access, target)
                if (recipient != null) {
                    if (target == null || !access.enabled || target.id.isBlank() ||
                        access.destination != target.id || access.cloudSince <= 0L ||
                        recipient.approvedAt != access.cloudSince || recipient.target != target) {
                        addIssue(issues, "round=$round ProjectRecipient.from invariant broken")
                    }
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round ProjectRecipient.from threw ${t::class.java.name}: ${t.message}")
            }

            try {
                val grant = LetterAccess(
                    since = rnd.nextInt(0, 2).toLong(),
                    destination = if (rnd.nextBoolean()) "svc" else "",
                    cloudSince = rnd.nextLong(0L, 3L),
                    independentChat = rnd.nextBoolean()
                )
                val offline = rnd.nextBoolean()
                val task = AgentTaskState(
                    goal = "g",
                    kind = TaskKind.DRAFT,
                    scheduled = 0L,
                    phase = TaskPhase.values()[rnd.nextInt(TaskPhase.values().size)],
                    destination = if (rnd.nextBoolean()) grant.destination else "other",
                    approvedAt = if (rnd.nextBoolean()) grant.cloudSince else rnd.nextLong(0L, 3L),
                    offline = offline,
                    proposed = if (rnd.nextBoolean()) Lookup("q", false) else null
                )
                val boxToReconcile = Mailbox(tasks = listOf(task))
                val out = boxToReconcile.reconcileProjects(grant, time)
                if (out.guidance != "") addIssue(issues, "round=$round reconcileProjects did not clear guidance")
                val outTask = out.tasks.firstOrNull()
                if (outTask == null) {
                    addIssue(issues, "round=$round reconcileProjects dropped task")
                } else {
                    val connected = grant.enabled && grant.cloudSince > 0L && grant.destination.isNotBlank()
                    val matched = connected && task.destination == grant.destination &&
                        task.approvedAt == grant.cloudSince
                    val unchanged = offline || matched
                    if (unchanged && outTask != task) {
                        addIssue(issues, "round=$round reconcileProjects changed offline/matching task")
                    }
                    if (!unchanged && (outTask.proposed != null || outTask.lookup != null ||
                            outTask.secondLookup != null || outTask.candidates.isNotEmpty())) {
                        addIssue(issues, "round=$round reconcileProjects retained revoked fields")
                    }
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round reconcileProjects threw ${t::class.java.name}: ${t.message}")
            }
        }

        // New boundary probes: suggestedList is never validated by valid()/advance().
        try {
            val grant = LetterAccess(since = 1L)
            val id = "probe"
            val box = Mailbox(messages = listOf(Letter("hello", 100L, dispatch = id)))
            val dirtySuggested = "清单\u202E\u0000\uD800内容"
            val pending = PendingLetters(
                id = id, due = 2000L, started = 1000L, remaining = listOf("正文"),
                proactive = false, grant = grant, suggestedList = dirtySuggested
            )
            val ok = pending.valid(box, 1500L, grant) { true }
            if (ok) {
                addIssue(issues, "PendingLetters.valid accepted dirty suggestedList (FORMAT/NUL/lone surrogate)")
                val advanced = pending.advance(box, 2000L)
                if (advanced.messages.lastOrNull()?.suggestedList == dirtySuggested) {
                    addIssue(issues, "PendingLetters.advance emitted dirty suggestedList into Letter")
                }
            }
        } catch (t: Throwable) {
            addIssue(issues, "PendingLetters suggestedList probe threw ${t::class.java.name}: ${t.message}")
        }

        // New boundary probe: receiveFirst delivers unvalidated first line and checklist immediately.
        try {
            val grant = LetterAccess(since = 1L)
            val dirtyLine = "回答\u202E正文\u0000\uD800"
            val dirtyChecklist = "清单\u202E\u0000"
            val delivered = Mailbox().receiveFirst(
                PartnerReply(listOf(dirtyLine), checklist = dirtyChecklist),
                1000L,
                grant
            )
            val line = delivered.messages.lastOrNull()
            if (line != null && (line.text.any(Char::isISOControl) || hasFormat(line.text) ||
                    hasUnpairedSurrogate(line.text))) {
                addIssue(issues, "Mailbox.receiveFirst delivered unvalidated dirty first line")
            }
            if (line != null && (line.suggestedList.any(Char::isISOControl) ||
                    hasFormat(line.suggestedList) || hasUnpairedSurrogate(line.suggestedList))) {
                addIssue(issues, "Mailbox.receiveFirst delivered unvalidated dirty checklist/suggestedList")
            }
        } catch (t: Throwable) {
            addIssue(issues, "receiveFirst dirty probe threw ${t::class.java.name}: ${t.message}")
        }

        // Boundary probe: U+2028/U+2029 pass cleanText() and are delivered verbatim.
        try {
            val grant = LetterAccess(since = 1L)
            val id = "sep-probe"
            val box = Mailbox(messages = listOf(Letter("hello", 100L, dispatch = id)))
            val sepText = "正文\u2028第二行\u2029第三行"
            val pending = PendingLetters(
                id = id, due = 2000L, started = 1000L, remaining = listOf(sepText),
                proactive = false, grant = grant
            )
            if (pending.valid(box, 1500L, grant) { true }) {
                val advanced = pending.advance(box, 2000L)
                if (advanced.messages.lastOrNull()?.text?.let { hasUnicodeSeparator(it) } == true) {
                    addIssue(issues, "PendingLetters.cleanText/advance accepted U+2028/U+2029 line/paragraph separator")
                }
            }
        } catch (t: Throwable) {
            addIssue(issues, "PendingLetters separator probe threw ${t::class.java.name}: ${t.message}")
        }

        assertTrue("PendingLetters/ProjectAccess fuzz issues:\n" + issues.joinToString("\n"), issues.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 4. ProjectDocument / ProjectPlan: bytes, UTF-8 truncation, bidi, 800-cut
    // ---------------------------------------------------------------------
    @Test(timeout = 120_000)
    fun fuzzProjectDocumentAndPlanBoundaries() {
        val rnd = Random(0x01D00 + 3)
        val issues = mutableListOf<String>()
        val types = listOf<String?>(
            "text/plain", "text/markdown", "text/x-markdown", "text/plain; charset=utf-8",
            "TEXT/PLAIN", "text/html", null, "text/plain; charset=latin1", ""
        )

        repeat(400) { round ->
            val rawText = if (round % 43 == 0) {
                "长文".repeat(rnd.nextInt(500, 2200)) + randomText(rnd, 30)
            } else {
                randomText(rnd, rnd.nextInt(0, 180))
            }
            val bytes = when (rnd.nextInt(8)) {
                0 -> rawText.toByteArray(Charsets.UTF_8)
                1 -> byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + rawText.toByteArray(Charsets.UTF_8)
                2 -> rawText.toByteArray(Charsets.UTF_8) + byteArrayOf(0xC3.toByte(), 0x28)
                3 -> rnd.nextBytes(ByteArray(rnd.nextInt(0, 120)))
                4 -> ("line1\r\nline2\rline3\n" + rawText).toByteArray(Charsets.UTF_8)
                5 -> byteArrayOf(0x00) + rawText.toByteArray(Charsets.UTF_8)
                6 -> ("<html><body>" + rawText + "<p>x</p></body></html>").toByteArray(Charsets.UTF_8)
                else -> rawText.toByteArray(Charsets.UTF_8)
            }
            val original = if (rnd.nextBoolean()) rawText else randomText(rnd, 80)
            val type = types[rnd.nextInt(types.size)]
            val usePreview = rnd.nextBoolean()
            val limit = when (rnd.nextInt(8)) {
                0 -> 1
                1 -> ProjectDocument.MAX_BYTES
                2 -> rnd.nextInt(1, 64)
                else -> rnd.nextInt(1, 4096)
            }
            val missing = if (rnd.nextInt(4) == 0) listOf(1, 2) else emptyList()
            val doc = try {
                if (usePreview) {
                    ProjectDocument.preview(ByteArrayInputStream(bytes), type, original, missing, limit)
                } else {
                    ProjectDocument.read(ByteArrayInputStream(bytes), type, original, missing)
                }
            } catch (t: Throwable) {
                if (!isExpectedDocumentFailure(t)) {
                    addIssue(issues, "round=$round document decode threw unexpected " +
                        "${t::class.java.name} (preview=$usePreview limit=$limit bytes=${bytes.size})")
                }
                null
            }

            if (doc != null) {
                try {
                    if (doc.sections.isEmpty() ||
                        doc.sections.any { it.isEmpty() || it.length > ProjectDocument.LIMIT ||
                            hasUnpairedSurrogate(it) }) {
                        addIssue(issues, "round=$round sections invalid sizes=${doc.sections.map { it.length }}")
                    }
                    if (doc.meta.shownChars != doc.sections.sumOf { it.length }) {
                        addIssue(issues, "round=$round shownChars mismatch")
                    }
                    if (!doc.matches(original)) addIssue(issues, "round=$round fresh document does not match original")

                    val query = if (rnd.nextBoolean()) randomText(rnd, 30) else
                        doc.sections.first().take(rnd.nextInt(0, minOf(20, doc.sections.first().length + 1)))
                    val found = doc.find(query)
                    val maxIndex = doc.sections.size + maxOf(0, doc.sections.size - 1)
                    if (found.any { it !in 0 until maxIndex } || found.distinct().size != found.size) {
                        addIssue(issues, "round=$round find returned invalid/duplicate indexes")
                    }

                    val sectionIndex = rnd.nextInt(-3, doc.sections.size * 2 + 3)
                    val section = doc.section(sectionIndex)
                    if (sectionIndex in doc.sections.indices && section != doc.sections[sectionIndex]) {
                        addIssue(issues, "round=$round section returned wrong content")
                    }
                    if (sectionIndex !in doc.sections.indices &&
                        sectionIndex - doc.sections.size !in 0 until doc.sections.lastIndex && section != null) {
                        addIssue(issues, "round=$round section returned non-null for invalid index")
                    }
                    if (section != null && (section.length > ProjectDocument.LIMIT ||
                            hasUnpairedSurrogate(section))) {
                        addIssue(issues, "round=$round section broke size/surrogate invariant")
                    }

                    val start = rnd.nextInt(-5, 4200)
                    val end = if (rnd.nextBoolean()) start + rnd.nextInt(-2, 260) else rnd.nextInt(-5, 4200)
                    val excerpt = doc.excerpt(sectionIndex, start, end)
                    if (excerpt != null) {
                        if (excerpt.isBlank() || excerpt.first().isLowSurrogate() ||
                            excerpt.last().isHighSurrogate() || hasUnpairedSurrogate(excerpt)) {
                            addIssue(issues, "round=$round excerpt invariant broken")
                        }
                    }
                    val current = if (rnd.nextBoolean()) original else original + "x"
                    val proposal = doc.proposal(current, sectionIndex, start, end)
                    if (proposal != null) {
                        if (proposal.length > ProjectDocument.LIMIT || !proposal.startsWith(original)) {
                            addIssue(issues, "round=$round proposal invariant broken")
                        }
                    }
                    val confirmed = doc.confirm(original, sectionIndex, start, end)
                    if (confirmed != null && doc.matches(original)) {
                        addIssue(issues, "round=$round confirm did not close document")
                    }
                } catch (t: Throwable) {
                    addIssue(issues, "round=$round document method threw ${t::class.java.name}: ${t.message}")
                }
            }

            if (round % 11 == 0) {
                try {
                    val stamp = ProjectDocument.SourceStamp.of(bytes)
                    val expectedDigest = MessageDigest.getInstance("SHA-256")
                        .digest(bytes).joinToString("") { "%02x".format(it) }
                    if (stamp.size != bytes.size.toLong() || stamp.digest != expectedDigest) {
                        addIssue(issues, "round=$round SourceStamp.of(bytes) invalid")
                    }
                    val streamStamp = ProjectDocument.SourceStamp.of(
                        ByteArrayInputStream(bytes), bytes.size.toLong()
                    )
                    if (streamStamp != stamp) addIssue(issues, "round=$round SourceStamp stream mismatch")
                } catch (t: Throwable) {
                    addIssue(issues, "round=$round SourceStamp threw ${t::class.java.name}")
                }
            }

            val labels = List(rnd.nextInt(0, 4)) {
                when (rnd.nextInt(7)) {
                    0 -> ""
                    1 -> "x".repeat(rnd.nextInt(90, 130))
                    2 -> randomText(rnd, 30)
                    3 -> "步骤\u202E$it"
                    4 -> "步骤\uD800$it"
                    5 -> "步骤\u0000$it"
                    else -> "步骤 $it"
                }
            }
            val labelLimit = rnd.nextInt(-2, 8)
            try {
                val ok = ProjectPlan.valid(labels, labelLimit)
                if (ok) {
                    if (labels.size !in 1..labelLimit || labels.any {
                            it.isBlank() || it.length > 100 || it.any(Char::isISOControl) ||
                                it.any { ch -> ch.category == CharCategory.FORMAT } || hasUnpairedSurrogate(it)
                        } || labels.distinct().size != labels.size) {
                        addIssue(issues, "round=$round ProjectPlan.valid accepted invalid label")
                    }
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round ProjectPlan.valid threw ${t::class.java.name}")
            }

            val plan = ProjectPlan(
                produced = List(rnd.nextInt(0, 15)) { randomText(rnd, 20) },
                remaining = List(rnd.nextInt(0, 5)) { randomText(rnd, 20) },
                question = randomText(rnd, 40),
                edited = rnd.nextBoolean()
            )
            try {
                plan.context()
            } catch (t: Throwable) {
                addIssue(issues, "round=$round ProjectPlan.context threw ${t::class.java.name}")
            }
            val stepResult = StepResult(
                state = TaskPhase.values()[rnd.nextInt(TaskPhase.values().size)],
                text = if (round % 29 == 0) randomText(rnd, 2500) else randomText(rnd, 60),
                plan = List(rnd.nextInt(0, 4)) { randomText(rnd, 20) }
            )
            val finalStep = rnd.nextBoolean()
            try {
                val advanced = plan.advance(stepResult, finalStep)
                if (advanced.question.isNotEmpty()) addIssue(issues, "round=$round advance did not clear question")
                if (finalStep && advanced.remaining.isNotEmpty()) addIssue(issues, "round=$round advance left remaining")
            } catch (t: Throwable) {
                addIssue(issues, "round=$round ProjectPlan.advance threw ${t::class.java.name}")
            }

            val task = AgentTaskState(
                goal = "goal",
                kind = if (rnd.nextInt(4) != 0) TaskKind.DRAFT else TaskKind.REMINDER,
                scheduled = 100L,
                phase = TaskPhase.values()[rnd.nextInt(TaskPhase.values().size)],
                steps = rnd.nextInt(0, 4),
                maxSteps = rnd.nextInt(1, 7),
                plan = ProjectPlan(remaining = List(rnd.nextInt(0, 4)) { randomText(rnd, 15) }),
                output = randomText(rnd, 40),
                evidence = List(rnd.nextInt(0, 3)) { Evidence("t$it", "e$it") },
                versions = List(rnd.nextInt(0, 6)) { randomText(rnd, 30) },
                versionSourceCounts = emptyList(),
                reservedSteps = rnd.nextInt(0, 8)
            ).let { baseTask ->
                baseTask.copy(versionSourceCounts = List(baseTask.versions.size) {
                    rnd.nextInt(0, baseTask.evidence.size + 1)
                })
            }
            val raw = when (rnd.nextInt(8)) {
                0 -> "CONTINUE\nPLAN [\"a\",\"b\"]\nbody"
                1 -> "CONTINUE\r\nPLAN [\"核对材料\",\"整理结论\"]\r\n正文"
                2 -> "REVIEW\n正文" + randomText(rnd, 30)
                3 -> "CONTINUE\nPLAN [broken\nbody"
                4 -> "CONTINUE\nPLAN []\nbody"
                5 -> "CONTINUE\nPLAN [\"a\",\"a\"]\nbody"
                6 -> "CONTINUE\nPLAN [\"" + randomText(rnd, 20) + "\",\"" +
                    randomText(rnd, 20) + "\"]\n" + randomText(rnd, 80)
                else -> mutate(rnd, "CONTINUE\nPLAN [\"x\",\"y\"]\nbody", 10)
            }
            try {
                val decoded = ProjectPlan.decode(raw, task)
                if (decoded.state == TaskPhase.QUEUED) {
                    if (decoded.plan.isNotEmpty()) {
                        if (decoded.plan.size < 2 || !ProjectPlan.valid(decoded.plan, task.maxSteps - task.steps) ||
                            decoded.text.isBlank() || task.plan.remaining.isNotEmpty()) {
                            addIssue(issues, "round=$round decode QUEUED invariant broken")
                        }
                        if (decoded.plan.any { hasUnpairedSurrogate(it) || hasFormat(it) }) {
                            addIssue(issues, "round=$round decode accepted invalid plan label")
                        }
                    } else if (task.plan.remaining.isEmpty() || decoded.text.isBlank()) {
                        addIssue(issues, "round=$round decode QUEUED invariant broken")
                    }
                }
                if (decoded.state == TaskPhase.INTERRUPTED && decoded.text.isNotEmpty()) {
                    addIssue(issues, "round=$round decode INTERRUPTED with non-empty text")
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round ProjectPlan.decode threw ${t::class.java.name}: ${t.message}")
            }

            val result = if (rnd.nextInt(8) == 0) null else stepResult
            try {
                val actual = task.resultState(result)
                val expected = when {
                    result == null -> TaskPhase.INTERRUPTED
                    !task.cloud -> result.state
                    result.state == TaskPhase.INTERRUPTED -> result.state
                    task.evidence.isNotEmpty() && !task.citationsComplete(result.text) -> TaskPhase.WAITING
                    result.state == TaskPhase.QUEUED &&
                        (task.reservedSteps >= task.maxSteps || result.text in task.versions ||
                            task.plan.remaining.size == 1) -> TaskPhase.REVIEW
                    else -> result.state
                }
                if (actual != expected) addIssue(issues, "round=$round resultState expected $expected got $actual")
            } catch (t: Throwable) {
                addIssue(issues, "round=$round ProjectPlan.resultState threw ${t::class.java.name}: ${t.message}")
            }

            try {
                val progressed = task.withProgress(task, result)
                if (!task.cloud || result == null || task.phase == TaskPhase.INTERRUPTED) {
                    if (progressed != task) addIssue(issues, "round=$round withProgress should preserve task")
                } else if (result.state == TaskPhase.WAITING) {
                    if (progressed.output != task.output ||
                        progressed.plan.question.length > 800) {
                        addIssue(issues, "round=$round withProgress WAITING invariant broken")
                    }
                } else {
                    if (progressed.versions.size != progressed.versionSourceCounts.size ||
                        progressed.versions.size > 5 || progressed.versionSourceCounts.size > 5) {
                        addIssue(issues, "round=$round withProgress versions/counts misaligned")
                    }
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round ProjectPlan.withProgress threw ${t::class.java.name}: ${t.message}")
            }
        }

        // New boundary probe: ProjectDocument accepts bidi FORMAT / zero-width / BOM-in-body.
        try {
            val text = "前\u202E\u200B\uFEFF文"
            val doc = ProjectDocument.read(
                ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)),
                "text/plain",
                ""
            )
            if (doc.sections.any { hasFormat(it) }) {
                addIssue(issues, "ProjectDocument.read accepted bidi FORMAT controls into sections")
            }
        } catch (t: Throwable) {
            addIssue(issues, "ProjectDocument bidi probe threw ${t::class.java.name}: ${t.message}")
        }

        // New boundary probe: withProgress take(800) cuts a valid surrogate pair and preserves controls/FORMAT.
        try {
            val task = AgentTaskState(
                goal = "g",
                kind = TaskKind.DRAFT,
                scheduled = 0L,
                phase = TaskPhase.RUNNING,
                output = "old"
            )
            val splitText = "a".repeat(799) + "\uD83D\uDE00" + "tail"
            val splitProgress = task.withProgress(task, StepResult(TaskPhase.WAITING, splitText))
            if (hasUnpairedSurrogate(splitProgress.plan.question)) {
                addIssue(issues, "ProjectPlan.withProgress take(800) split a surrogate pair into orphan high surrogate")
            }
            val dirtyText = "问题\u202E\u0000正文"
            val dirtyProgress = task.withProgress(task, StepResult(TaskPhase.WAITING, dirtyText))
            if (dirtyProgress.plan.question.any { it.isISOControl() || it.category == CharCategory.FORMAT }) {
                addIssue(issues, "ProjectPlan.withProgress accepted FORMAT/NUL into plan.question")
            }
        } catch (t: Throwable) {
            addIssue(issues, "ProjectPlan withProgress probe threw ${t::class.java.name}: ${t.message}")
        }

        // Boundary probe: U+2028/U+2029 bypass ProjectDocument control check and ProjectPlan.valid.
        try {
            val sepText = "前\u2028中\u2029后"
            val doc = ProjectDocument.read(
                ByteArrayInputStream(sepText.toByteArray(Charsets.UTF_8)),
                "text/plain",
                ""
            )
            if (doc.sections.any { hasUnicodeSeparator(it) }) {
                addIssue(issues, "ProjectDocument.read accepted U+2028/U+2029 line/paragraph separator")
            }
            if (ProjectPlan.valid(listOf("步骤\u2028一", "步骤二"), 3)) {
                addIssue(issues, "ProjectPlan.valid accepted U+2028 line/paragraph separator")
            }
        } catch (t: Throwable) {
            addIssue(issues, "Document/Plan separator probe threw ${t::class.java.name}: ${t.message}")
        }

        assertTrue("ProjectDocument/ProjectPlan fuzz issues:\n" + issues.joinToString("\n"), issues.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 5. PublicArticle / PublicResearch: select trim, HTML/XML, ReDoS, bidi
    // ---------------------------------------------------------------------
    @Test(timeout = 120_000)
    fun fuzzPublicArticleAndResearchBoundaries() {
        val rnd = Random(0x01D00 + 4)
        val issues = mutableListOf<String>()
        val base = requireNotNull(ArticleAddress.parse("https://example.com/docs/start"))
        val urlTemplates = listOf(
            "https://example.com/a/b", "https://sub.example.org/path%20x?q=1",
            "https://user@example.com/", "https://example.com:8443/x",
            "https://example.com/%2e%2e/x", "https://example.com/../x",
            "https://login.example.com/", "https://example.com/auth",
            "https://example.com/" + "a".repeat(40), "https://例え.テスト/x",
            "https://127.0.0.1/x", "https://example.test/x", "ftp://example.com/x",
            "https://example.com:443/x#frag", "https://example.com/x?y=1",
            "https://example.com/" + "a".repeat(32), "https://example.com/" + "1".repeat(32),
            "https://example.com/\\evil", "https://example.com/%00", "https://example.com/\u202E"
        )

        repeat(450) { round ->
            val candidate = if (round % 47 == 0) {
                "https://example.com/" + "a".repeat(rnd.nextInt(700, 1400)) + randomText(rnd, 6)
            } else {
                mutate(rnd, urlTemplates[rnd.nextInt(urlTemplates.size)], 10)
            }
            try {
                val parsed = ArticleAddress.parse(candidate)
                if (parsed != null) {
                    val url = parsed.url
                    if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() ||
                        url.password.isNotEmpty() || url.query != null || url.fragment != null ||
                        url.toString().length > 640 || url.host.length > 253 ||
                        hasUnpairedSurrogate(url.toString())) {
                        addIssue(issues, "round=$round parse admitted invalid URL $url")
                    }
                    for (segment in url.pathSegments) {
                        if (segment.any { it.isISOControl() || it.category == CharCategory.FORMAT ||
                                it in "/\\@?#;=&%\uFFFD" }) {
                            addIssue(issues, "round=$round parse admitted unsafe segment")
                        }
                    }
                    val reparsed = ArticleAddress.parse(url.toString())
                    if (reparsed == null || reparsed.url.toString() != url.toString()) {
                        addIssue(issues, "round=$round ArticleAddress roundtrip failed $url")
                    }
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round ArticleAddress.parse threw ${t::class.java.name} input=${candidate.take(80)}")
            }

            val previewText = if (round % 37 == 0) {
                ("段落\n" + "a".repeat(rnd.nextInt(500, 5000)) + "\n\uD83D\uDE00") + randomText(rnd, 30)
            } else {
                randomText(rnd, 90)
            }
            val preview = ArticlePreview(base, previewText, clipped = false)
            try {
                val cursor = rnd.nextInt(-5, previewText.length + 6)
                val range = preview.paragraph(cursor)
                if (range != null) {
                    val start = range.first
                    val end = range.last + 1
                    if (start < 0 || end > previewText.length || start >= end ||
                        previewText.substring(start, end).isBlank() ||
                        (start > 0 && previewText[start - 1] != '\n') ||
                        (end < previewText.length && previewText[end] != '\n')) {
                        addIssue(issues, "round=$round paragraph invariant broken cursor=$cursor")
                    }
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round paragraph threw ${t::class.java.name}")
            }

            val selectLimit = listOf(-1, 0, 1, 10, 4000, 5000)[rnd.nextInt(6)]
            val start = rnd.nextInt(-5, previewText.length + 5)
            val end = rnd.nextInt(-5, previewText.length + 5)
            val label = randomText(rnd, 220)
            try {
                val evidence = preview.select(start, end, label, selectLimit)
                if (evidence != null) {
                    if (!evidence.valid || !evidence.article || evidence.url != base.url.toString() ||
                        evidence.excerpt.length > minOf(4000, selectLimit)) {
                        addIssue(issues, "round=$round select returned invalid Evidence")
                    }
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round select threw ${t::class.java.name}")
            }

            try {
                val size = if (rnd.nextBoolean()) 4 else 16
                val addr = InetAddress.getByAddress(rnd.nextBytes(ByteArray(size)))
                PublicArticle.publicAddress(addr)
            } catch (t: Throwable) {
                addIssue(issues, "round=$round publicAddress threw ${t::class.java.name}")
            }

            val html = rnd.nextBoolean()
            val raw = if (html) {
                val href = listOf(
                    "/next", "https://other.example.org/x", "/../x", "/delete", "/ok",
                    "/" + "a".repeat(2000), "/\u202E\u0000", "/\uD800"
                ).random(rnd)
                "<html><body><p>" + randomText(rnd, 100) +
                    "</p><a href=\"$href\">link</a></body></html>"
            } else if (round % 41 == 0) {
                ("正文" + "\u202E\u0000\uD800").repeat(rnd.nextInt(20, 200))
            } else {
                randomText(rnd, 120)
            }
            val bytes = when (rnd.nextInt(7)) {
                0 -> randomText(rnd, 100).toByteArray(Charsets.UTF_8)
                1 -> raw.toByteArray(Charsets.UTF_8)
                2 -> rnd.nextBytes(ByteArray(rnd.nextInt(0, 100)))
                3 -> byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + raw.toByteArray(Charsets.UTF_8)
                4 -> byteArrayOf(0x00) + raw.toByteArray(Charsets.UTF_8)
                5 -> byteArrayOf(0x41, 0x01, 0x02, 0x42)
                else -> raw.toByteArray(Charsets.UTF_8)
            }
            try {
                val decoded = PublicArticle.decode(base, bytes, html)
                if (decoded.text.isBlank() || decoded.text.length > 24000 ||
                    decoded.text.any { it.isISOControl() && it !in "\r\n\t" } ||
                    decoded.text.any { it.category == CharCategory.FORMAT } ||
                    hasUnpairedSurrogate(decoded.text) ||
                    decoded.text.first().isLowSurrogate() || decoded.text.last().isHighSurrogate()) {
                    addIssue(issues, "round=$round decode text invariant broken")
                }
                if (decoded.links.any { it.url.host != base.url.host } ||
                    decoded.candidates.any { it.url.host == base.url.host } ||
                    decoded.links.size + decoded.candidates.size > 48) {
                    addIssue(issues, "round=$round decode link partition/bound broken")
                }
            } catch (_: ArticleReadFailure) {
                // expected domain rejection (SIZE/TYPE/EMPTY)
            } catch (t: Throwable) {
                addIssue(issues, "round=$round decode leaked ${t::class.java.name}: ${t.message}")
            }

            val entryCount = rnd.nextInt(0, 5)
            val entries = (0 until entryCount).joinToString("") { idx ->
                val id = when (rnd.nextInt(4)) {
                    0 -> "http://arxiv.org/abs/2401." + (10000 + rnd.nextInt(89999))
                    1 -> "https://arxiv.org/abs/2401.01234v2"
                    2 -> "http://arxiv.org/abs/hep-th/990100" + (idx % 10)
                    else -> "https://arxiv.org/abs/" + xmlEscape(randomText(rnd, 30))
                }
                val title = xmlEscape("Title $idx " + randomText(rnd, 50))
                val summary = xmlEscape("Summary $idx " + randomText(rnd, 80))
                "<entry><id>$id</id><title>$title</title><summary>$summary</summary></entry>"
            }
            val feed = when (rnd.nextInt(7)) {
                0, 1 -> """<?xml version="1.0" encoding="UTF-8"?><feed xmlns="http://www.w3.org/2005/Atom">$entries</feed>"""
                2 -> randomText(rnd, 160)
                3 -> "<feed xmlns=\"http://www.w3.org/2005/Atom\"><entry><id>https://arxiv.org/abs/2401.01234</id>" +
                    "<title>" + xmlEscape(randomText(rnd, 60)) + "</title><summary>" +
                    xmlEscape(randomText(rnd, 80)) + "</summary></entry></feed>"
                4 -> "<?xml version=\"1.0\"?><feed xmlns=\"http://www.w3.org/2005/Atom\">" +
                    "<entry><id>https://arxiv.org/abs/2401.01234</id><title>A\u0000B</title>" +
                    "<summary>S</summary></entry></feed>"
                5 -> "<?xml version=\"1.0\"?><feed xmlns=\"http://www.w3.org/2005/Atom\">" +
                    "<entry><id>https://arxiv.org/abs/2401.01234</id><title>A\uD800B</title>" +
                    "<summary>S</summary></entry></feed>"
                else -> """<?xml version="1.0"?><feed xmlns="http://www.w3.org/2005/Atom">$entries</feed>"""
            }
            val rows = try {
                PublicResearch.parseFeed(feed)
            } catch (_: IllegalArgumentException) {
                null
            } catch (t: Throwable) {
                addIssue(issues, "round=$round parseFeed leaked ${t::class.java.name}: ${t.message}")
                null
            }
            if (rows != null) {
                if (rows.size > 3) addIssue(issues, "round=$round parseFeed returned >3 rows")
                for (row in rows) {
                    if (row.title.isBlank() || row.title.length > 200 ||
                        row.excerpt.isBlank() || row.excerpt.length > 4000 ||
                        hasUnpairedSurrogate(row.title) || hasUnpairedSurrogate(row.excerpt)) {
                        addIssue(issues, "round=$round parseFeed returned invalid Evidence")
                    }
                }
            }
        }

        // New boundary probe: select() trims whitespace after the boundary check and exposes orphan surrogates.
        try {
            val trailing = ArticlePreview(base, "ok\uD800 ", clipped = false)
            val selectedTrailing = trailing.select(0, trailing.text.length, "label")
            if (selectedTrailing != null && hasUnpairedSurrogate(selectedTrailing.excerpt)) {
                addIssue(issues, "ArticlePreview.select exposed trailing orphan high surrogate after trim")
            }
            val leading = ArticlePreview(base, " \uDC00x", clipped = false)
            val selectedLeading = leading.select(0, leading.text.length, "label")
            if (selectedLeading != null && hasUnpairedSurrogate(selectedLeading.excerpt)) {
                addIssue(issues, "ArticlePreview.select exposed leading orphan low surrogate after trim")
            }
        } catch (t: Throwable) {
            addIssue(issues, "ArticlePreview.select surrogate probe threw ${t::class.java.name}")
        }

        // New boundary probe: parseFeed carries bidi FORMAT from Atom title/summary into Evidence.
        try {
            val feed = """<?xml version="1.0" encoding="UTF-8"?><feed xmlns="http://www.w3.org/2005/Atom">""" +
                "<entry><id>https://arxiv.org/abs/2401.01234</id>" +
                "<title>A\u202EB\u2066</title><summary>S\u202E\u200Btext</summary></entry></feed>"
            val rows = PublicResearch.parseFeed(feed)
            if (rows.any { hasFormat(it.title) || hasFormat(it.excerpt) }) {
                addIssue(issues, "PublicResearch.parseFeed accepted bidi FORMAT into Evidence title/summary")
            }
        } catch (t: Throwable) {
            addIssue(issues, "PublicResearch bidi feed probe threw ${t::class.java.name}: ${t.message}")
        }

        // Long repeated strings in feed must stay bounded and complete without ReDoS.
        try {
            val hugeFeed = "<?xml version=\"1.0\"?><feed xmlns=\"http://www.w3.org/2005/Atom\">" +
                "<entry><id>https://arxiv.org/abs/2401.01234</id>" +
                "<title>" + "T".repeat(30000) + "</title>" +
                "<summary>" + "S".repeat(30000) + "</summary></entry></feed>"
            val rows = PublicResearch.parseFeed(hugeFeed)
            if (rows.size != 1 || rows.first().title.length > 200 || rows.first().excerpt.length > 2400) {
                addIssue(issues, "parseFeed long repeated title/summary was not clipped correctly")
            }
        } catch (t: Throwable) {
            addIssue(issues, "parseFeed long repeated probe threw ${t::class.java.name}: ${t.message}")
        }

        // PublicArticle.decode NUL/control byte boundaries.
        try {
            var nulRejected = false
            try {
                PublicArticle.decode(base, byteArrayOf(0x00), false)
            } catch (_: ArticleReadFailure) {
                nulRejected = true
            }
            if (!nulRejected) addIssue(issues, "PublicArticle.decode accepted NUL byte")
            val controlled = PublicArticle.decode(base, byteArrayOf(0x41, 0x01, 0x02, 0x42), false)
            if (controlled.text != "AB") addIssue(issues, "PublicArticle.decode failed to strip control bytes")
        } catch (t: Throwable) {
            addIssue(issues, "PublicArticle.decode control probe threw ${t::class.java.name}: ${t.message}")
        }

        // Boundary probe: U+2028/U+2029 are neither ISOControl nor FORMAT and survive decode().
        try {
            for (html in listOf(false, true)) {
                val body = if (html) "<p>A\u2028B\u2029C</p>" else "A\u2028B\u2029C"
                val decoded = PublicArticle.decode(base, body.toByteArray(Charsets.UTF_8), html)
                if (hasUnicodeSeparator(decoded.text)) {
                    addIssue(issues, "PublicArticle.decode(html=$html) accepted U+2028/U+2029 line/paragraph separator")
                }
            }
        } catch (t: Throwable) {
            addIssue(issues, "PublicArticle separator probe threw ${t::class.java.name}: ${t.message}")
        }

        assertTrue("PublicArticle/PublicResearch fuzz issues:\n" + issues.joinToString("\n"), issues.isEmpty())
    }
}
