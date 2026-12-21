// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.evolution.LongTermFact
import io.sunaro.app.core.letters.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.xml.sax.SAXParseException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.nio.charset.CharacterCodingException
import kotlin.random.Random
import kotlin.text.CharCategory

class Fuzz_T17_CoreLetters_4_Test {

    private val pool: List<Char> = buildList {
        addAll("abcXYZ019 -_./:@?#\\\"'<>=&;%+[]{}()\n\r\t".toList())
        add('\u0000'); add('\u0001'); add('\u0007'); add('\u001F')
        add('中'); add('文'); add('我'); add('喜'); add('欢'); add('请'); add('记'); add('住')
        add('\u202E'); add('\u200B'); add('\uFEFF'); add('\uFFFD'); add('\u00A0'); add('\u3000')
        add('\uD800'); add('\uDC00'); add('\uD83D'); add('\uDE00')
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

    private fun addIssue(issues: MutableList<String>, message: String) {
        if (issues.size < 24) issues += message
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

    private fun isExpectedDocumentFailure(t: Throwable): Boolean =
        t is ProjectDocument.Oversize || t is ProjectDocument.Unsupported ||
            t is ProjectDocument.Empty || t is IllegalArgumentException ||
            t is CharacterCodingException

    private fun ip4(a: Int, b: Int, c: Int, d: Int): ByteArray =
        byteArrayOf(a.toByte(), b.toByte(), c.toByte(), d.toByte())

    private fun ip6(vararg pairs: Pair<Int, Int>): ByteArray {
        val bytes = ByteArray(16)
        for ((idx, value) in pairs) bytes[idx] = value.toByte()
        return bytes
    }

    // ---------------------------------------------------------------------
    // 1. PageResearch: publicQuery / seeds / resolve / assessCitation
    // ---------------------------------------------------------------------
    @Test
    fun fuzzPageResearchParsingAndCitation() {
        val rnd = Random(0x1701)
        val issues = mutableListOf<String>()
        val base = ArticleAddress.parse("https://example.com/docs/start")
        assertNotNull("base fixture must be valid", base)
        requireNotNull(base)

        val hrefs = listOf(
            "/docs/next", "https://other.example.org/x", "//other.example.org/x",
            "/delete/1", "/accounts/login", "/%2e%2e/x", "/../x", "/ok?x=1", "/ok#f",
            "", " ", "mailto:a@b.com", "javascript:alert(1)", "/中文/路径", "/%E4%B8%AD",
            "/\\evil", "/a\u0000b", "/a\u202Eb", "/" + "a".repeat(1100),
            "/confirm", "/admin/panel", "/buy/now", "/Download/file", "/safe/page"
        )

        repeat(320) { round ->
            val raw = randomText(rnd, rnd.nextInt(0, 180))

            // publicQuery
            try {
                val q = PageResearch.publicQuery(raw)
                if (q != null) {
                    if (q.length !in 2..100 || q != q.trim() || q.any { it.isISOControl() } ||
                        q.any { !it.isLetterOrDigit() && it !in " -+" } || q.none(Char::isLetter) ||
                        q.count(Char::isDigit) >= 7 || !Lookup(q, false).allowed()) {
                        addIssue(issues, "round=$round publicQuery invariant broken q=${q.take(60)}")
                    }
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round publicQuery threw ${t::class.java.simpleName}: ${t.message}")
            }
            if (round == 0) {
                try {
                    val longQuery = PageResearch.publicQuery("a" + "b".repeat(6000))
                    if (longQuery != null) addIssue(issues, "publicQuery accepted >100 chars")
                } catch (t: Throwable) {
                    addIssue(issues, "publicQuery long threw ${t::class.java.simpleName}")
                }
            }

            // seeds
            val seedInput = when (rnd.nextInt(4)) {
                0 -> raw
                1 -> listOf(
                    "https://example.com/a", "https://example.org/b",
                    "https://third.example.net/c", "https://fourth.example.io/d"
                ).shuffled(rnd).take(rnd.nextInt(1, 5)).joinToString(if (rnd.nextBoolean()) "\n" else "\r\n")
                2 -> listOf(
                    "https://example.com/a", "https://example.com/b", "https://example.org/../x",
                    "https://user@example.net/", "https://example.com/delete", "http://example.com/x"
                ).shuffled(rnd).take(rnd.nextInt(1, 4))
                    .joinToString("\n") { mutate(rnd, it, 4) }
                else -> listOf(
                    "https://example.com/" + randomText(rnd, 30),
                    "https://example.org/" + randomText(rnd, 30)
                ).joinToString("\n")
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
                addIssue(issues, "round=$round seeds threw ${t::class.java.simpleName} input=${seedInput.take(60)}")
            }
            if (round == 1) {
                try {
                    val tooLong = PageResearch.seeds("https://example.com/" + "a".repeat(2000))
                    if (tooLong != null) addIssue(issues, "seeds accepted >1922 chars")
                } catch (t: Throwable) {
                    addIssue(issues, "seeds long threw ${t::class.java.simpleName}")
                }
            }

            // resolve
            val path = mutate(rnd, hrefs[rnd.nextInt(hrefs.size)], if (rnd.nextInt(5) == 0) 1200 else 6)
            val quote = if (rnd.nextBoolean()) '"' else '\''
            val tag = when (rnd.nextInt(5)) {
                0 -> "a href=$quote$path$quote"
                1 -> "A HREF = \"$path\""
                2 -> "a data-x=\"1\" href='$path'"
                3 -> randomText(rnd, 40) + " href=\"$path\""
                else -> "a href=\"$path\"" + "x".repeat(rnd.nextInt(0, 30))
            }
            val allowCandidate = rnd.nextBoolean()
            try {
                val resolved = PageResearch.resolve(base, tag, allowCandidate)
                if (resolved != null) {
                    if (!resolved.url.isHttps || resolved.url.port != 443 ||
                        resolved.url.username.isNotEmpty() || resolved.url.password.isNotEmpty() ||
                        resolved.url.query != null || resolved.url.fragment != null) {
                        addIssue(issues, "round=$round resolve invalid address ${resolved.url}")
                    }
                    if (!allowCandidate && resolved.url.host != base.url.host) {
                        addIssue(issues, "round=$round resolve crossed host without allowCandidate: ${resolved.url}")
                    }
                    if (!PageResearch.safeSeed(resolved)) {
                        addIssue(issues, "round=$round resolve returned unsafe path ${resolved.url}")
                    }
                    val reparsed = ArticleAddress.parse(resolved.url.toString())
                    if (reparsed == null || reparsed.url.toString() != resolved.url.toString()) {
                        addIssue(issues, "round=$round resolve roundtrip failed for ${resolved.url}")
                    }
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round resolve threw ${t::class.java.simpleName} tag=${tag.take(80)}")
            }

            // assessCitation
            val report = buildString {
                append(randomText(rnd, 80))
                repeat(rnd.nextInt(0, 4)) { append(" [S").append(rnd.nextInt(-1, 9)).append("] ") }
                append(randomText(rnd, 40))
            }
            val excerpt = buildString {
                repeat(rnd.nextInt(0, 4)) { append(randomText(rnd, 60)).append("。") }
            }
            val id = rnd.nextInt(-1, 9)
            try {
                val review = assessCitation(report, id, excerpt)
                assertNotNull(review)
            } catch (t: Throwable) {
                addIssue(issues, "round=$round assessCitation threw ${t::class.java.simpleName}: ${t.message}")
            }
        }

        try {
            val simple = assessCitation("用户喜欢苹果 [S1]", 1, "用户喜欢苹果。")
            if (simple != CitationReview.EXACT) addIssue(issues, "assessCitation exact expected EXACT got $simple")
        } catch (t: Throwable) {
            addIssue(issues, "assessCitation exact threw ${t::class.java.simpleName}")
        }

        assertTrue("PageResearch fuzz issues:\n" + issues.joinToString("\n"), issues.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 2. PartnerMemory / WorkGuidance / MemoryLink
    // ---------------------------------------------------------------------
    @Test
    fun fuzzPartnerMemoryAndGuidance() {
        val rnd = Random(0x1702)
        val issues = mutableListOf<String>()
        val grant = LetterAccess(since = 1L, destination = "dest-1", cloudSince = 1L, independentChat = true)
        assertTrue("grant fixture must be enabled", grant.enabled)
        val prefixes = listOf(
            "我喜欢", "请记住", "我更喜欢", "以后请", "下次请", "I prefer ", "I like ",
            "记住：", "回答请简短", "请用中文回复"
        )

        repeat(340) { round ->
            val pref = prefixes[rnd.nextInt(prefixes.size)] +
                randomText(rnd, if (rnd.nextInt(8) == 0) 220 else 60)
            val text = if (rnd.nextInt(3) == 0) randomText(rnd, 180) else pref

            // WorkGuidance.edit
            val authorize = rnd.nextBoolean()
            try {
                val edited = WorkGuidance().edit(text, grant, authorize)
                if (edited != null) {
                    val clean = text.trim()
                    if (clean.isEmpty()) {
                        if (edited != WorkGuidance()) addIssue(issues, "round=$round edit blank not default")
                    } else {
                        if (edited.text != clean) addIssue(issues, "round=$round edit text not trimmed")
                        if (!edited.draft && (edited.destination != grant.destination ||
                                edited.since != grant.cloudSince || edited.revision.isBlank())) {
                            addIssue(issues, "round=$round edit approved tracking fields wrong")
                        }
                        if (authorize && !edited.approved(grant)) {
                            addIssue(issues, "round=$round edit(authorize=true) result not approved")
                        }
                        if (!authorize && !edited.draft) {
                            addIssue(issues, "round=$round edit(authorize=false) was not draft")
                        }
                    }
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round WorkGuidance.edit threw ${t::class.java.simpleName}")
            }

            // PartnerMemory.learn
            val mem = PartnerMemory(since = 1L, destination = "dest-1", learning = true, enabled = true)
            val time = rnd.nextLong(-1000L, 5000L)
            try {
                val learned = mem.learn(text, time)
                for (entry in learned.saved + learned.suggestions) {
                    if (entry.text.isBlank() || entry.text.length > 160 ||
                        entry.text.any(Char::isISOControl) || hasUnpairedSurrogate(entry.text)) {
                        addIssue(issues, "round=$round learn stored invalid text=${entry.text.take(40)}")
                    }
                }
                if (learned.saved.size + learned.links.size > 16) {
                    addIssue(issues, "round=$round learn exceeded memory capacity")
                }

                // store mismatch replace must be rejected
                val cleanForStore = randomText(rnd, rnd.nextInt(0, 180))
                val original = if (rnd.nextBoolean() && (learned.saved + learned.suggestions).isNotEmpty())
                    (learned.saved + learned.suggestions)[rnd.nextInt(learned.saved.size + learned.suggestions.size)]
                else null
                val conflicts = learned.conflicts(cleanForStore, original)
                if (rnd.nextInt(4) == 0 && conflicts.isNotEmpty()) {
                    val misuse = learned.store(cleanForStore, time, original, conflicts.drop(1))
                    if (misuse != null) addIssue(issues, "round=$round store accepted mismatched replace list")
                }
                val stored = learned.store(cleanForStore, time, original, conflicts)
                if (stored != null) {
                    if (stored.saved.any { it.text.isBlank() || it.text.length > 160 ||
                            it.text.any(Char::isISOControl) || hasUnpairedSurrogate(it.text) }) {
                        addIssue(issues, "round=$round store persisted invalid text")
                    }
                    if (stored.saved.size + stored.links.size > 16) {
                        addIssue(issues, "round=$round store exceeded capacity")
                    }
                    if (stored.saved.firstOrNull()?.text != cleanForStore.trim()) {
                        addIssue(issues, "round=$round store did not put clean entry first")
                    }
                }

                // select / linked / MemoryLink
                val facts = List(rnd.nextInt(0, 5)) { index ->
                    LongTermFact(
                        id = "f$index",
                        category = if (rnd.nextBoolean()) "preference" else "other",
                        summary = randomText(rnd, 90),
                        sourceScope = if (rnd.nextBoolean()) "USER" else "MAIN",
                        updatedAt = rnd.nextLong(0L, 10000L)
                    )
                }
                val selected = learned.select(randomText(rnd, 100), facts)
                if (selected.size > 3 || selected.any { it.isBlank() }) {
                    addIssue(issues, "round=$round select returned invalid list size=${selected.size}")
                }
                for ((link, fact) in learned.linked(facts)) {
                    if (link != MemoryLink.of(fact)) addIssue(issues, "round=$round linked fingerprint mismatch")
                }
                for (fact in facts) {
                    val link = MemoryLink.of(fact)
                    if (!Regex("[0-9a-f]{64}").matches(link.fingerprint)) {
                        addIssue(issues, "round=$round MemoryLink digest malformed=${link.fingerprint.take(20)}")
                    }
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round PartnerMemory operation threw ${t::class.java.simpleName}: ${t.message}")
            }
            try {
                PartnerMemory.looksLikePreference(text)
                if (factsNotEmptyGuard(round) && false) Unit
            } catch (t: Throwable) {
                addIssue(issues, "round=$round looksLikePreference threw ${t::class.java.simpleName}")
            }
        }

        // Known validation gaps surfaced by assertions.
        try {
            val nulGuidance = WorkGuidance("a\u0000b", "dest-1", 1L, "rev")
            if (nulGuidance.approved(grant)) {
                addIssue(issues, "WorkGuidance.approved accepted NUL control char")
            }
            val surrogateGuidance = WorkGuidance("a\uD800b", "dest-1", 1L, "rev")
            if (surrogateGuidance.approved(grant)) {
                addIssue(issues, "WorkGuidance.approved accepted lone surrogate")
            }
        } catch (t: Throwable) {
            addIssue(issues, "WorkGuidance.approved probe threw ${t::class.java.simpleName}")
        }
        try {
            val learnedLone = PartnerMemory(since = 1L, destination = "dest-1", learning = true, enabled = true)
                .learn("我喜欢\uD800abc", 100L)
            if (learnedLone.saved.any { hasUnpairedSurrogate(it.text) }) {
                addIssue(issues, "PartnerMemory.learn accepted lone surrogate unlike store()")
            }
        } catch (t: Throwable) {
            addIssue(issues, "learn surrogate probe threw ${t::class.java.simpleName}")
        }
        try {
            val learnedFormat = PartnerMemory(since = 1L, destination = "dest-1", learning = true, enabled = true)
                .learn("我喜欢\u202Eabc", 100L)
            if (learnedFormat.saved.any { it.text.any { c -> c.category == CharCategory.FORMAT } }) {
                addIssue(issues, "PartnerMemory.learn accepted bidi FORMAT char")
            }
        } catch (t: Throwable) {
            addIssue(issues, "learn format probe threw ${t::class.java.simpleName}")
        }

        assertTrue("PartnerMemory fuzz issues:\n" + issues.joinToString("\n"), issues.isEmpty())
    }

    private fun factsNotEmptyGuard(round: Int) = round >= 0

    // ---------------------------------------------------------------------
    // 3. ProjectDocument: decode / preview / sections / find / excerpt / stamps
    // ---------------------------------------------------------------------
    @Test
    fun fuzzProjectDocumentBytesAndIndexes() {
        val rnd = Random(0x1703)
        val issues = mutableListOf<String>()
        val types = listOf<String?>(
            "text/plain", "text/markdown", "text/x-markdown", "text/plain; charset=utf-8",
            "TEXT/PLAIN", "text/html", null, "text/plain; charset=latin1", ""
        )

        repeat(280) { round ->
            val original = randomText(rnd, 120)
            val type = types[rnd.nextInt(types.size)]
            val raw = randomText(rnd, 180)
            val bytes: ByteArray = when (rnd.nextInt(6)) {
                0 -> raw.toByteArray(Charsets.UTF_8)
                1 -> byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + raw.toByteArray(Charsets.UTF_8)
                2 -> raw.toByteArray(Charsets.UTF_8) + byteArrayOf(0xC3.toByte(), 0x28, 0xFF.toByte())
                3 -> rnd.nextBytes(ByteArray(rnd.nextInt(0, 140)))
                4 -> ("<html><body>" + raw + "<p>x</p></body></html>").toByteArray(Charsets.UTF_8)
                else -> ("line1\r\nline2\rline3\n" + raw).toByteArray(Charsets.UTF_8)
            }
            val preview = rnd.nextBoolean()
            val limit = when (rnd.nextInt(14)) {
                0 -> 0
                1 -> -rnd.nextInt(1, 50)
                2 -> Int.MAX_VALUE
                3 -> 1
                else -> rnd.nextInt(2, 620)
            }
            val missing = if (rnd.nextInt(4) == 0) listOf(1, 2) else emptyList()
            val doc = try {
                if (preview) {
                    ProjectDocument.preview(ByteArrayInputStream(bytes), type, original, missing, limit)
                } else {
                    ProjectDocument.read(ByteArrayInputStream(bytes), type, original, missing)
                }
            } catch (t: Throwable) {
                if (!isExpectedDocumentFailure(t)) {
                    addIssue(issues, "round=$round document decode threw unexpected " +
                        "${t::class.java.name} (preview=$preview limit=$limit bytes=${bytes.size})")
                }
                null
            }

            if (doc != null) {
                try {
                    if (doc.sections.isEmpty() || doc.sections.any { it.isEmpty() || it.length > ProjectDocument.LIMIT }) {
                        addIssue(issues, "round=$round sections invalid sizes=${doc.sections.map { it.length }}")
                    }
                    if (doc.meta.state != ProjectDocument.PreviewState.READY &&
                        doc.meta.state != ProjectDocument.PreviewState.TRUNCATED) {
                        addIssue(issues, "round=$round unexpected state=${doc.meta.state}")
                    }
                    if (doc.meta.shownChars != doc.sections.sumOf { it.length }) {
                        addIssue(issues, "round=$round shownChars mismatch")
                    }
                    if (doc.truncated) {
                        if (doc.meta.totalBytes != null || doc.meta.totalChars != null) {
                            addIssue(issues, "round=$round truncated meta has totals")
                        }
                        if (doc.meta.shownBytes > limit) addIssue(issues, "round=$round shownBytes > limit")
                    } else if (!preview) {
                        if (doc.meta.shownBytes != bytes.size || doc.meta.totalBytes != bytes.size.toLong()) {
                            addIssue(issues, "round=$round READY byte meta mismatch")
                        }
                    }
                    if (!doc.matches(original)) addIssue(issues, "round=$round fresh document does not match original")

                    val query = if (rnd.nextBoolean()) randomText(rnd, 30) else
                        doc.sections.first().take(rnd.nextInt(0, minOf(20, doc.sections.first().length + 1)))
                    val found = doc.find(query)
                    val maxIndex = doc.sections.size + maxOf(0, doc.sections.size - 1)
                    if (found.any { it !in 0 until maxIndex }) {
                        addIssue(issues, "round=$round find returned out-of-range indexes")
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

                    val start = rnd.nextInt(-5, 4200)
                    val end = if (rnd.nextBoolean()) start + rnd.nextInt(-2, 200) else rnd.nextInt(-5, 4200)
                    val excerpt = doc.excerpt(sectionIndex, start, end)
                    if (excerpt != null) {
                        if (excerpt.isBlank() || excerpt.first().isLowSurrogate() || excerpt.last().isHighSurrogate()) {
                            addIssue(issues, "round=$round excerpt boundary/blank invariant broken")
                        }
                    }

                    val current = if (rnd.nextBoolean()) original else original + "x"
                    val prop = doc.proposal(current, sectionIndex, start, end)
                    if (prop != null) {
                        if (prop.length > ProjectDocument.LIMIT || !prop.startsWith(original)) {
                            addIssue(issues, "round=$round proposal length/prefix invariant broken")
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

            if (round % 5 == 0) {
                try {
                    val stamp = ProjectDocument.SourceStamp.of(bytes)
                    if (stamp.size != bytes.size.toLong() || !Regex("[0-9a-f]{64}").matches(stamp.digest)) {
                        addIssue(issues, "round=$round SourceStamp.of(bytes) invalid")
                    }
                    val streamStamp = ProjectDocument.SourceStamp.of(
                        ByteArrayInputStream(bytes), bytes.size.toLong()
                    )
                    if (streamStamp != stamp) addIssue(issues, "round=$round SourceStamp stream mismatch")
                    val shortLimit = rnd.nextLong(0L, bytes.size.toLong() + 1L)
                    try {
                        val limited = ProjectDocument.SourceStamp.of(ByteArrayInputStream(bytes), shortLimit)
                        if (bytes.size.toLong() > shortLimit) {
                            addIssue(issues, "round=$round SourceStamp accepted size above limit")
                        } else if (limited.size != bytes.size.toLong()) {
                            addIssue(issues, "round=$round SourceStamp wrong size")
                        }
                    } catch (t: Throwable) {
                        if (bytes.size.toLong() <= shortLimit || t !is ProjectDocument.SourceTooLarge) {
                            addIssue(issues, "round=$round SourceStamp limit threw ${t::class.java.simpleName}")
                        }
                    }
                } catch (t: Throwable) {
                    addIssue(issues, "round=$round SourceStamp threw ${t::class.java.simpleName}")
                }
            }
        }

        // Exact defect probes.
        try {
            ProjectDocument.preview(ByteArrayInputStream(byteArrayOf(65)), "text/plain", "", limitBytes = Int.MAX_VALUE)
            addIssue(issues, "preview(limitBytes=Int.MAX_VALUE) unexpectedly succeeded")
        } catch (t: Throwable) {
            if (t !is IllegalArgumentException && t !is ProjectDocument.Oversize) {
                addIssue(issues, "preview(limitBytes=Int.MAX_VALUE) leaked ${t::class.java.name}: ${t.message}")
            }
        }
        try {
            ProjectDocument.preview(
                ByteArrayInputStream(byteArrayOf(0xC3.toByte(), 0x28)), "text/plain", ""
            )
            addIssue(issues, "preview(invalid UTF-8) unexpectedly succeeded")
        } catch (t: Throwable) {
            if (!isExpectedDocumentFailure(t)) {
                addIssue(issues, "preview(invalid UTF-8) leaked ${t::class.java.name}: ${t.message}")
            }
        }
        try {
            ProjectDocument.SourceStamp.of(object : InputStream() {
                override fun read(): Int = 0
                override fun read(b: ByteArray, off: Int, len: Int): Int = 0
            })
            addIssue(issues, "SourceStamp zero-length read did not throw IOException")
        } catch (_: IOException) {
            // expected
        } catch (t: Throwable) {
            addIssue(issues, "SourceStamp zero-read threw unexpected ${t::class.java.name}")
        }

        assertTrue("ProjectDocument fuzz issues:\n" + issues.joinToString("\n"), issues.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 4. ProjectPlan: valid / context / advance / decode / resultState / withProgress
    // ---------------------------------------------------------------------
    @Test
    fun fuzzProjectPlanProtocolAndProgress() {
        val rnd = Random(0x1704)
        val issues = mutableListOf<String>()

        repeat(320) { round ->
            val labels = List(rnd.nextInt(0, 6)) {
                when (rnd.nextInt(6)) {
                    0 -> ""
                    1 -> "x".repeat(rnd.nextInt(90, 130))
                    2 -> randomText(rnd, 30)
                    3 -> "步骤\u0000$it"
                    4 -> "步骤\uD800$it"
                    else -> "步骤 $it"
                }
            }
            val limit = rnd.nextInt(-2, 8)
            try {
                val ok = ProjectPlan.valid(labels, limit)
                if (ok) {
                    if (labels.size !in 1..limit || labels.any {
                            it.isBlank() || it.length > 100 || it.any(Char::isISOControl)
                        } || labels.distinct().size != labels.size) {
                        addIssue(issues, "round=$round valid accepted invalid structural labels")
                    }
                    if (labels.any { hasUnpairedSurrogate(it) } ||
                        labels.any { label -> label.any { it.category == CharCategory.FORMAT } }) {
                        addIssue(issues, "round=$round valid accepted surrogate/FORMAT label")
                    }
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round ProjectPlan.valid threw ${t::class.java.simpleName}")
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
                addIssue(issues, "round=$round ProjectPlan.context threw ${t::class.java.simpleName}")
            }
            val stepResult = StepResult(
                state = TaskPhase.entries[rnd.nextInt(TaskPhase.entries.size)],
                text = randomText(rnd, 60),
                plan = List(rnd.nextInt(0, 4)) { randomText(rnd, 20) }
            )
            val final = rnd.nextBoolean()
            try {
                val advanced = plan.advance(stepResult, final)
                if (advanced.question.isNotEmpty()) addIssue(issues, "round=$round advance did not clear question")
                if (final && advanced.remaining.isNotEmpty()) addIssue(issues, "round=$round final advance left remaining")
            } catch (t: Throwable) {
                addIssue(issues, "round=$round ProjectPlan.advance threw ${t::class.java.simpleName}")
            }

            val evidence = List(rnd.nextInt(0, 3)) { Evidence("t$it", "e$it") }
            val planRemaining = List(rnd.nextInt(0, 4)) { randomText(rnd, 15) }
            val task = AgentTaskState(
                goal = "goal",
                kind = if (rnd.nextInt(4) != 0) TaskKind.DRAFT else TaskKind.REMINDER,
                scheduled = 100L,
                phase = TaskPhase.entries[rnd.nextInt(TaskPhase.entries.size)],
                steps = rnd.nextInt(0, 4),
                maxSteps = rnd.nextInt(1, 7),
                plan = ProjectPlan(remaining = planRemaining),
                output = randomText(rnd, 40),
                evidence = evidence,
                versions = List(rnd.nextInt(0, 6)) { randomText(rnd, 30) },
                versionSourceCounts = emptyList(),
                reservedSteps = rnd.nextInt(0, 8)
            ).let { baseTask ->
                val n = baseTask.versions.size
                baseTask.copy(versionSourceCounts = List(n) { rnd.nextInt(0, evidence.size + 1) })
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
                        if (decoded.plan.any { hasUnpairedSurrogate(it) || it.any { c -> c.category == CharCategory.FORMAT } }) {
                            addIssue(issues, "round=$round decode accepted surrogate/FORMAT plan labels")
                        }
                    } else if (task.plan.remaining.isEmpty() || decoded.text.isBlank()) {
                        addIssue(issues, "round=$round decode QUEUED invariant broken")
                    }
                }
                if (decoded.state == TaskPhase.INTERRUPTED && decoded.text.isNotEmpty()) {
                    addIssue(issues, "round=$round decode INTERRUPTED with non-empty text")
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round ProjectPlan.decode threw ${t::class.java.name}")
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
                addIssue(issues, "round=$round resultState threw ${t::class.java.name}")
            }

            try {
                val progressed = task.withProgress(task, result)
                if (!task.cloud || result == null || task.phase == TaskPhase.INTERRUPTED) {
                    if (progressed != task) addIssue(issues, "round=$round withProgress should preserve task")
                } else if (result.state == TaskPhase.WAITING) {
                    if (progressed.output != task.output ||
                        progressed.plan.question.length > 800 ||
                        progressed.plan.question.any { it.isISOControl() || it.category == CharCategory.FORMAT } ||
                        hasUnpairedSurrogate(progressed.plan.question)) {
                        addIssue(issues, "round=$round withProgress WAITING invariant broken")
                    }
                } else {
                    if (progressed.versions.size != progressed.versionSourceCounts.size ||
                        progressed.versions.size > 5 || progressed.versionSourceCounts.size > 5) {
                        addIssue(issues, "round=$round withProgress versions/counts misaligned")
                    }
                    if (result.text.isBlank() && progressed.versions != task.versions) {
                        addIssue(issues, "round=$round withProgress blank text changed versions")
                    }
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round withProgress threw ${t::class.java.name}")
            }
        }

        // Targeted defect probes.
        try {
            val surrogateLabels = listOf("\uD800abc", "b")
            if (ProjectPlan.valid(surrogateLabels, 3)) {
                addIssue(issues, "ProjectPlan.valid accepted lone surrogate label")
            }
            val formatLabels = listOf("\u202Eevil", "b")
            if (ProjectPlan.valid(formatLabels, 3)) {
                addIssue(issues, "ProjectPlan.valid accepted bidi FORMAT label")
            }
        } catch (t: Throwable) {
            addIssue(issues, "ProjectPlan.valid probe threw ${t::class.java.simpleName}")
        }
        try {
            val deep = "CONTINUE\nPLAN " + "[".repeat(300) + "\"a\"" + "]".repeat(300) + "\nbody"
            val task = AgentTaskState("g", TaskKind.DRAFT, 0L)
            ProjectPlan.decode(deep, task)
        } catch (t: Throwable) {
            addIssue(issues, "ProjectPlan.decode deep JSON leaked ${t::class.java.name}")
        }

        assertTrue("ProjectPlan fuzz issues:\n" + issues.joinToString("\n"), issues.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 5. PublicArticle: ArticleAddress / ArticlePreview / publicAddress / decode
    // ---------------------------------------------------------------------
    @Test
    fun fuzzPublicArticleAddressPreviewAndDecode() {
        val rnd = Random(0x1705)
        val issues = mutableListOf<String>()
        val base = ArticleAddress.parse("https://example.com/docs/start")
        assertNotNull(base)
        requireNotNull(base)

        val urlTemplates = listOf(
            "https://example.com/a/b", "https://sub.example.org/path%20x?q=1",
            "https://user@example.com/", "https://example.com:8443/x",
            "https://example.com/%2e%2e/x", "https://example.com/../x",
            "https://login.example.com/", "https://example.com/auth",
            "https://example.com/" + "a".repeat(40), "https://例え.テスト/x",
            "https://127.0.0.1/x", "https://example.test/x", "ftp://example.com/x",
            "https://example.com:443/x#frag", "https://example.com/x?y=1",
            "http://example.com/x", "https://example.com", "https://"
        )

        repeat(340) { round ->
            val candidate = mutate(rnd, urlTemplates[rnd.nextInt(urlTemplates.size)], 10)
            try {
                val parsed = ArticleAddress.parse(candidate)
                if (parsed != null) {
                    val url = parsed.url
                    if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() ||
                        url.password.isNotEmpty() || url.query != null || url.fragment != null ||
                        url.toString().length > 640 || url.host.length > 253) {
                        addIssue(issues, "round=$round parse admitted invalid URL ${url}")
                    }
                    for (segment in url.pathSegments) {
                        if (segment.any { it.isISOControl() || it.category == CharCategory.FORMAT ||
                                it in "/\\@?#;=&%\uFFFD" }) {
                            addIssue(issues, "round=$round parse admitted unsafe segment")
                        }
                    }
                    val reparsed = ArticleAddress.parse(url.toString())
                    if (reparsed == null || reparsed.url.toString() != url.toString()) {
                        addIssue(issues, "round=$round ArticleAddress roundtrip failed ${url}")
                    }
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round ArticleAddress.parse threw ${t::class.java.name} input=${candidate.take(80)}")
            }

            // ArticlePreview.paragraph
            val previewText = randomText(rnd, 90)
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
                        addIssue(issues, "round=$round paragraph invariant broken for cursor=$cursor")
                    }
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round paragraph threw ${t::class.java.name}")
            }

            // ArticlePreview.select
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
                    if (evidence.excerpt.first().isLowSurrogate() || evidence.excerpt.last().isHighSurrogate()) {
                        addIssue(issues, "round=$round select excerpt exposed orphan surrogate boundary")
                    }
                    if (hasUnpairedSurrogate(evidence.title) || hasUnpairedSurrogate(evidence.excerpt)) {
                        addIssue(issues, "round=$round select returned unpaired surrogate")
                    }
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round select threw ${t::class.java.name}")
            }

            // publicAddress fuzz on arbitrary IPv4/IPv6 byte arrays
            try {
                val size = if (rnd.nextBoolean()) 4 else 16
                val addr = InetAddress.getByAddress(rnd.nextBytes(ByteArray(size)))
                PublicArticle.publicAddress(addr)
            } catch (t: Throwable) {
                addIssue(issues, "round=$round publicAddress threw ${t::class.java.name}")
            }

            // PublicArticle.decode fuzz
            val html = rnd.nextBoolean()
            val raw = if (html) {
                val href = listOf("/next", "https://other.example.org/x", "/../x", "/delete", "/ok")
                    .random(rnd)
                "<html><body><p>" + randomText(rnd, 100) +
                    "</p><a href=\"$href\">link</a></body></html>"
            } else {
                randomText(rnd, 120)
            }
            val bytes = when (rnd.nextInt(5)) {
                0 -> randomText(rnd, 100).toByteArray(Charsets.UTF_8)
                1 -> raw.toByteArray(Charsets.UTF_8)
                2 -> rnd.nextBytes(ByteArray(rnd.nextInt(0, 80)))
                3 -> byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + raw.toByteArray(Charsets.UTF_8)
                else -> byteArrayOf(0x00) + raw.toByteArray(Charsets.UTF_8)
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
                // expected domain rejection
            } catch (t: Throwable) {
                addIssue(issues, "round=$round decode leaked ${t::class.java.name}: ${t.message}")
            }
        }

        // Known address classification probes.
        val falseAddresses = listOf(
            InetAddress.getByAddress(ip4(0, 0, 0, 0)),
            InetAddress.getByAddress(ip4(127, 0, 0, 1)),
            InetAddress.getByAddress(ip4(10, 0, 0, 1)),
            InetAddress.getByAddress(ip4(172, 16, 0, 1)),
            InetAddress.getByAddress(ip4(192, 168, 1, 1)),
            InetAddress.getByAddress(ip4(169, 254, 1, 1)),
            InetAddress.getByAddress(ip4(224, 0, 0, 1)),
            InetAddress.getByAddress(ip4(100, 64, 0, 1)),
            InetAddress.getByAddress(ip4(192, 0, 2, 1)),
            InetAddress.getByAddress(ip4(198, 51, 100, 1)),
            InetAddress.getByAddress(ip4(203, 0, 113, 1)),
            InetAddress.getByAddress(ip4(255, 255, 255, 255)),
            InetAddress.getByAddress(ip6(15 to 1)),
            InetAddress.getByAddress(ByteArray(16)),
            InetAddress.getByAddress(ip6(0 to 0xFE, 1 to 0x80, 15 to 1)),
            InetAddress.getByAddress(ip6(0 to 0xFC, 15 to 1)),
            InetAddress.getByAddress(ip6(0 to 0xFF, 1 to 0x02, 15 to 1)),
            InetAddress.getByAddress(ip6(0 to 0x20, 1 to 0x01, 2 to 0x0D, 3 to 0xB8, 15 to 1)),
            InetAddress.getByAddress(ip6(0 to 0x20, 1 to 0x02, 15 to 1))
        )
        for (addr in falseAddresses) {
            try {
                if (PublicArticle.publicAddress(addr)) addIssue(issues, "publicAddress accepted non-public $addr")
            } catch (t: Throwable) {
                addIssue(issues, "publicAddress known probe threw ${t::class.java.name}")
            }
        }
        val trueAddresses = listOf(
            InetAddress.getByAddress(ip4(8, 8, 8, 8)),
            InetAddress.getByAddress(ip4(1, 1, 1, 1)),
            InetAddress.getByAddress(ip6(0 to 0x20, 1 to 0x01, 2 to 0x48, 3 to 0x60, 4 to 0x48, 5 to 0x60,
                14 to 0x88, 15 to 0x88))
        )
        for (addr in trueAddresses) {
            try {
                if (!PublicArticle.publicAddress(addr)) addIssue(issues, "publicAddress rejected public $addr")
            } catch (t: Throwable) {
                addIssue(issues, "publicAddress public probe threw ${t::class.java.name}")
            }
        }

        // Targeted select trim-boundary probe.
        val tricky = ArticlePreview(base, "ok\uD800 ", clipped = false)
        try {
            val selected = tricky.select(0, tricky.text.length, "label")
            if (selected != null && (selected.excerpt.last().isHighSurrogate() ||
                    selected.excerpt.first().isLowSurrogate())) {
                addIssue(issues, "select exposed orphan surrogate after trim: -${selected.excerpt}")
            }
        } catch (t: Throwable) {
            addIssue(issues, "select tricky probe threw ${t::class.java.name}")
        }

        // Large payload bounds.
        try {
            val tooBig = ByteArray(512 * 1024 + 1) { 'a'.code.toByte() }
            try {
                PublicArticle.decode(base, tooBig, false)
                addIssue(issues, "decode accepted >512KiB bytes")
            } catch (failure: ArticleReadFailure) {
                if (failure.reason != ArticleFailure.SIZE) addIssue(issues, "decode >512KiB wrong reason ${failure.reason}")
            }
            val exact = ByteArray(512 * 1024) { 'a'.code.toByte() }
            val ok = PublicArticle.decode(base, exact, false)
            if (!ok.clipped || ok.text.length != 24000) addIssue(issues, "decode exact 512KiB clipping wrong")
        } catch (t: Throwable) {
            addIssue(issues, "decode large probe threw ${t::class.java.name}")
        }

        assertTrue("PublicArticle fuzz issues:\n" + issues.joinToString("\n"), issues.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 6. PublicResearch: parseFeed XML protocol
    // ---------------------------------------------------------------------
    @Test
    fun fuzzPublicResearchFeedParser() {
        val rnd = Random(0x1706)
        val issues = mutableListOf<String>()

        repeat(260) { round ->
            val raw = when (rnd.nextInt(6)) {
                0, 1 -> {
                    val entries = (0 until rnd.nextInt(0, 5)).joinToString("") { idx ->
                        val id = when (rnd.nextInt(4)) {
                            0 -> "http://arxiv.org/abs/2401." + (10000 + rnd.nextInt(89999))
                            1 -> "https://arxiv.org/abs/2401.01234v2"
                            2 -> xmlEscape(randomText(rnd, 40))
                            else -> "http://arxiv.org/abs/2501.00001"
                        }
                        val title = if (rnd.nextInt(3) == 0) randomText(rnd, 50).let(::xmlEscape)
                        else "Title $idx " + xmlEscape(randomText(rnd, 40))
                        val summary = "Summary $idx " + xmlEscape(randomText(rnd, 80))
                        "<entry><id>$id</id><title>$title</title><summary>$summary</summary></entry>"
                    }
                    "<?xml version=\"1.0\"?><feed xmlns=\"http://www.w3.org/2005/Atom\">$entries</feed>"
                }
                2 -> randomText(rnd, 160)
                3 -> "<feed><entry><id>http://arxiv.org/abs/2401.01234</id><title>x</title>" +
                    "<summary>y</summary></entry>"
                4 -> "<?xml version=\"1.0\"?><feed xmlns=\"http://www.w3.org/2005/Atom\">" +
                    "<entry><id>http://arxiv.org/abs/2401.01234</id><title>&amp;&#x4E2D;<b>bold</b></title>" +
                    "<summary><![CDATA[" + randomText(rnd, 80).replace("]]>", "") + "]]></summary></entry></feed>"
                else -> (if (rnd.nextBoolean()) "<!DOCTYPE feed []>" else "<!ENTITY x \"y\">") +
                    "<feed>" + randomText(rnd, 80) + "</feed>"
            }
            try {
                val rows = PublicResearch.parseFeed(raw)
                if (rows.size > 3 || rows.any { !it.valid || it.article || it.revision != 0L }) {
                    addIssue(issues, "round=$round parseFeed returned invalid rows")
                }
            } catch (_: IllegalArgumentException) {
                // Documented DTD/ENTITY rejection or policy require.
            } catch (t: SAXParseException) {
                addIssue(issues, "round=$round parseFeed leaked SAXParseException: ${t.message}")
            } catch (t: IllegalStateException) {
                addIssue(issues, "round=$round parseFeed leaked IllegalStateException: ${t.message}")
            } catch (t: Throwable) {
                addIssue(issues, "round=$round parseFeed leaked ${t::class.java.name}: ${t.message}")
            }
        }

        // Baseline valid feed.
        try {
            val feed = "<?xml version=\"1.0\"?><feed xmlns=\"http://www.w3.org/2005/Atom\">" +
                "<entry><id>http://arxiv.org/abs/2401.01234</id>" +
                "<title>Sample Title</title><summary>Sample abstract.</summary></entry></feed>"
            val rows = PublicResearch.parseFeed(feed)
            if (rows.size != 1 || rows[0].title != "Sample Title" ||
                rows[0].url != "https://arxiv.org/abs/2401.01234") {
                addIssue(issues, "parseFeed valid baseline mismatch rows=$rows")
            }
        } catch (t: Throwable) {
            addIssue(issues, "parseFeed baseline threw ${t::class.java.name}: ${t.message}")
        }

        // Nested markup must not drop preceding text.
        try {
            val nested = "<?xml version=\"1.0\"?><feed xmlns=\"http://www.w3.org/2005/Atom\">" +
                "<entry><id>http://arxiv.org/abs/2401.01234</id>" +
                "<title>Hello <b>World</b></title><summary>Summary</summary></entry></feed>"
            val rows = PublicResearch.parseFeed(nested)
            if (rows.isNotEmpty() && rows[0].title != "Hello World") {
                addIssue(issues, "parseFeed nested markup dropped text: got '${rows[0].title}'")
            }
        } catch (t: Throwable) {
            addIssue(issues, "parseFeed nested markup threw ${t::class.java.name}: ${t.message}")
        }

        // One /api/errors entry aborts the whole feed.
        try {
            val errorFeed = "<?xml version=\"1.0\"?><feed xmlns=\"http://www.w3.org/2005/Atom\">" +
                "<entry><id>http://arxiv.org/abs/2401.01234</id><title>Ok</title><summary>Good</summary></entry>" +
                "<entry><id>http://export.arxiv.org/api/errors</id><title>Err</title><summary>Bad</summary></entry>" +
                "</feed>"
            PublicResearch.parseFeed(errorFeed)
        } catch (t: IllegalStateException) {
            addIssue(issues, "parseFeed /api/errors entry aborted with IllegalStateException")
        } catch (t: Throwable) {
            addIssue(issues, "parseFeed /api/errors threw ${t::class.java.name}")
        }

        assertTrue("PublicResearch fuzz issues:\n" + issues.joinToString("\n"), issues.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 7. PendingLetters: valid / nextTime / advance / receiveFirst / sameSources
    // ---------------------------------------------------------------------
    @Test
    fun fuzzPendingLettersStateMachine() {
        val rnd = Random(0x1707)
        val issues = mutableListOf<String>()
        val access = LetterAccess(since = 1L, destination = "dest-1", cloudSince = 1L, independentChat = true)
        val id = "dispatch-1"
        val baseBox = Mailbox(
            messages = listOf(Letter("prev", 0L, taskId = "", dispatch = id)),
            thoughts = listOf(Thought("s", "t", 1L, 2L, id = "thr", stage = ThoughtStage.SHARED))
        )
        val basePending = PendingLetters(
            id = id, due = 100L, started = 10L, remaining = listOf("hello"),
            proactive = false, grant = access
        )
        try {
            if (!basePending.valid(baseBox, 20L, access) { true }) {
                addIssue(issues, "base PendingLetters fixture unexpectedly invalid")
            }
        } catch (t: Throwable) {
            addIssue(issues, "base valid threw ${t::class.java.name}")
        }

        val extremes = listOf(Long.MIN_VALUE, Long.MIN_VALUE + 100L, -1L, 0L, 1L, 100L,
            Long.MAX_VALUE - 2000L, Long.MAX_VALUE)

        repeat(320) { round ->
            val started = if (rnd.nextInt(6) == 0) extremes[rnd.nextInt(extremes.size)]
            else rnd.nextLong(1L, 100000L)
            val time = if (rnd.nextInt(5) == 0) extremes[rnd.nextInt(extremes.size)]
            else rnd.nextLong(0L, 100000L)
            val due = if (rnd.nextInt(6) == 0) extremes[rnd.nextInt(extremes.size)]
            else started + rnd.nextLong(1L, 500000L)
            val expiresAt = if (rnd.nextInt(5) == 0) Long.MAX_VALUE
            else rnd.nextLong(0L, 200000L)
            val remaining = List(rnd.nextInt(0, 4)) { randomText(rnd, rnd.nextInt(0, 400)) }
            val thread = listOf("", "thr", "missing")[rnd.nextInt(3)]
            val pending = PendingLetters(
                id = id, due = due, started = started, remaining = remaining,
                proactive = rnd.nextInt(5) == 0, grant = access,
                sources = List(rnd.nextInt(0, 3)) { if (rnd.nextBoolean()) "" else "home-${rnd.nextInt(3)}" },
                thread = thread,
                related = if (rnd.nextBoolean()) listOf("thr") else emptyList(),
                expiresAt = expiresAt
            )
            val box = if (rnd.nextInt(6) == 0) {
                baseBox.copy(messages = List(80) { Letter("m$it", 0L, taskId = "", dispatch = id) })
            } else baseBox
            val exists = { _: String -> rnd.nextBoolean() }
            try {
                val ok = pending.valid(box, time, access, exists)
                if (ok) {
                    if (remaining.size !in 1..2 || remaining.any { it.isBlank() || it.length > 360 }) {
                        addIssue(issues, "round=$round valid accepted malformed remaining")
                    }
                    if (started <= 0 || time < started || due <= started) {
                        addIssue(issues, "round=$round valid accepted timestamp overflow/time<started=" +
                            "$time started=$started due=$due")
                    }
                    if (due > started && started >= 0 && due - started > 1_800_000L) {
                        addIssue(issues, "round=$round valid accepted due window > MAX_AGE")
                    }
                    if (time >= started && started >= 0 && time - started > 1_800_000L) {
                        addIssue(issues, "round=$round valid accepted time window > MAX_AGE")
                    }
                    if (maxOf(due, time) > expiresAt) {
                        addIssue(issues, "round=$round valid exceeded expiresAt")
                    }
                    if (!access.enabled || !pending.grant.sameSources(access)) {
                        addIssue(issues, "round=$round valid accepted revoked/mismatched grant")
                    }
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round PendingLetters.valid threw ${t::class.java.name}: ${t.message}")
            }

            val text = randomText(rnd, rnd.nextInt(0, 100))
            val now = if (rnd.nextInt(5) == 0) extremes[rnd.nextInt(extremes.size)]
            else rnd.nextLong(0L, 100000L)
            try {
                val next = PendingLetters.nextTime(now, text)
                if (next < now) {
                    addIssue(issues, "round=$round nextTime overflow now=$now next=$next")
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round nextTime threw ${t::class.java.name}")
            }

            if (remaining.isNotEmpty()) {
                try {
                    val beforeMessages = box.messages
                    val out = pending.advance(box, now)
                    if (now < pending.due) {
                        if (out != box) addIssue(issues, "round=$round advance before due modified mailbox")
                    } else {
                        val first = cleanLetterText(pending.remaining.first())
                        val last = pending.remaining.size == 1
                        val expectedList = if (last) {
                            cleanLetterText(pending.suggestedList).takeIf { it.isNotBlank() }.orEmpty()
                        } else ""
                        val line = out.messages.last()
                        if (out.messages.size > 80 || !out.unread ||
                            line.text != first || line.dispatch != pending.id ||
                            line.proactive != pending.proactive || line.thread != pending.thread ||
                            line.fromHome != pending.sources.isNotEmpty() ||
                            line.offer != (if (last) pending.offer else null) ||
                            line.suggestedList != expectedList) {
                            addIssue(issues, "round=$round advance letter invariant broken")
                        }
                        if (last) {
                            if (out.pending != null) addIssue(issues, "round=$round advance did not clear pending")
                        } else {
                            val nextPending = out.pending
                            if (nextPending == null || nextPending.remaining != pending.remaining.drop(1) ||
                                nextPending.due != PendingLetters.nextTime(now, first)) {
                                addIssue(issues, "round=$round advance next pending invariant broken")
                            }
                        }
                        if (pending.thread.isNotEmpty()) {
                            val beforeThought = box.thoughts.firstOrNull { it.id == pending.thread }
                            val afterThought = out.thoughts.firstOrNull { it.id == pending.thread }
                            if (beforeThought != null && afterThought != null &&
                                (afterThought.answer != beforeThought.answer + "\n" + first ||
                                    afterThought.updated != now)) {
                                addIssue(issues, "round=$round advance thought update invariant broken")
                            }
                        } else if (out.thoughts != box.thoughts) {
                            addIssue(issues, "round=$round advance changed thoughts with empty thread")
                        }
                        val expectedMessages = if (beforeMessages.size < 80) beforeMessages + line
                            else (beforeMessages + line).takeLast(80)
                        if (out.messages != expectedMessages) {
                            addIssue(issues, "round=$round advance lost existing messages")
                        }
                    }
                } catch (t: Throwable) {
                    addIssue(issues, "round=$round advance threw ${t::class.java.name}: ${t.message}")
                }
            }

            // receiveFirst
            val lines = List(rnd.nextInt(0, 5)) { randomText(rnd, rnd.nextInt(0, 380)) }
            val reply = PartnerReply(
                lines = lines,
                offer = if (rnd.nextInt(4) == 0) ResearchOffer("研究目标描述", Lookup("term", false)) else null,
                checklist = if (rnd.nextBoolean()) randomText(rnd, 60) else ""
            )
            val expectedLines = reply.lines.map(::cleanLetterText).filter { it.isNotBlank() }.take(3)
            val expectedChecklist = cleanLetterText(reply.checklist).takeIf { it.isNotBlank() }.orEmpty()
            val sources = List(rnd.nextInt(0, 4)) { if (rnd.nextBoolean()) "" else "home-${rnd.nextInt(3)}" }
            val thought = if (rnd.nextBoolean()) baseBox.thoughts[0] else null
            val proactive = rnd.nextBoolean()
            try {
                val out = baseBox.receiveFirst(reply, time, access, proactive, sources, thought, expiresAt)
                if (expectedLines.isEmpty()) {
                    assertSame("empty reply must return same mailbox", baseBox, out)
                } else {
                    val first = expectedLines.first()
                    val lastLetter = out.messages.last()
                    val pending = out.pending
                    if (out.messages.size != baseBox.messages.size + 1 || !out.unread ||
                        lastLetter.text != first || lastLetter.dispatch.isBlank() ||
                        lastLetter.proactive != proactive ||
                        lastLetter.thread != thought?.id.orEmpty() ||
                        lastLetter.fromHome != sources.any { it.isNotBlank() }) {
                        addIssue(issues, "round=$round receiveFirst letter invariant broken")
                    }
                    if (expectedLines.size == 1) {
                        if (pending != null) addIssue(issues, "round=$round receiveFirst single line left pending")
                    } else {
                        if (pending == null) {
                            addIssue(issues, "round=$round receiveFirst multi line missing pending")
                        } else {
                            val homes = sources.filter { it.isNotBlank() }.distinct()
                            if (pending.id != lastLetter.dispatch || pending.started != time ||
                                pending.remaining != expectedLines.drop(1).take(2) ||
                                pending.grant != access || pending.proactive != proactive ||
                                pending.sources != homes || pending.thread != thought?.id.orEmpty() ||
                                pending.related != thought?.linked.orEmpty() ||
                                pending.offer != reply.offer || pending.expiresAt != expiresAt ||
                                pending.suggestedList != expectedChecklist ||
                                pending.due != PendingLetters.nextTime(time, first)) {
                                addIssue(issues, "round=$round receiveFirst pending invariant broken")
                            }
                        }
                    }
                    if (pending == null && (lastLetter.offer != reply.offer ||
                            lastLetter.suggestedList != expectedChecklist)) {
                        addIssue(issues, "round=$round receiveFirst last line offer/checklist wrong")
                    }
                    if (pending != null && (lastLetter.offer != null || lastLetter.suggestedList.isNotEmpty())) {
                        addIssue(issues, "round=$round receiveFirst first line should defer offer/checklist")
                    }
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round receiveFirst threw ${t::class.java.name}: ${t.message}")
            }

            // sameSources
            val other = access.copy(
                since = if (rnd.nextBoolean()) access.since else access.since + 1,
                destination = if (rnd.nextBoolean()) access.destination else "other",
                cloudSince = if (rnd.nextBoolean()) access.cloudSince else access.cloudSince + 1,
                reflectSince = if (rnd.nextBoolean()) access.reflectSince else 1L,
                independentChat = if (rnd.nextBoolean()) access.independentChat else !access.independentChat
            )
            try {
                if (access.sameSources(other) &&
                    (access.independentChat != other.independentChat || access.since != other.since ||
                        access.destination != other.destination || access.cloudSince != other.cloudSince ||
                        access.reflectSince != other.reflectSince)) {
                    addIssue(issues, "round=$round sameSources returned true for differing grants")
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round sameSources threw ${t::class.java.name}")
            }
        }

        // Targeted defect probes.
        try {
            val overflowPending = PendingLetters(
                id = id, due = Long.MIN_VALUE + 100L, started = Long.MAX_VALUE,
                remaining = listOf("x"), proactive = false, grant = access
            )
            if (overflowPending.valid(baseBox, Long.MIN_VALUE, access) { true }) {
                addIssue(issues, "valid accepted Long overflow (time=MIN, started=MAX, due=MIN+100)")
            }
        } catch (t: Throwable) {
            addIssue(issues, "valid overflow probe threw ${t::class.java.name}: ${t.message}")
        }
        try {
            val emptyPending = PendingLetters(
                id = id, due = 0L, started = 1L, remaining = emptyList(),
                proactive = false, grant = access
            )
            val unchanged = emptyPending.advance(baseBox, 100L)
            if (unchanged != baseBox) addIssue(issues, "advance(empty remaining) changed mailbox")
        } catch (t: Throwable) {
            addIssue(issues, "advance(empty remaining) threw ${t::class.java.name}: ${t.message}")
        }

        assertTrue("PendingLetters fuzz issues:\n" + issues.joinToString("\n"), issues.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 8. ProjectAccess: ProjectRecipient / reconcileProjects
    // ---------------------------------------------------------------------
    @Test
    fun fuzzProjectAccessReconciliation() {
        val rnd = Random(0x1708)
        val issues = mutableListOf<String>()
        val phases = TaskPhase.entries
        val kinds = TaskKind.entries

        repeat(320) { round ->
            val time = listOf(0L, 1L, 1000L, -1L, Long.MAX_VALUE, Long.MIN_VALUE).random(rnd)
            val access = LetterAccess(
                since = listOf(0L, 1L, -1L, 1000L).random(rnd),
                destination = listOf("", "dest", "other").random(rnd),
                cloudSince = listOf(0L, 1L, -1L, 1000L).random(rnd),
                independentChat = rnd.nextBoolean(),
                notify = rnd.nextBoolean(),
                reflectSince = listOf(0L, 1L, 1000L).random(rnd)
            )
            val connected = access.enabled && access.cloudSince > 0 && access.destination.isNotBlank()

            val target = if (rnd.nextBoolean()) null else LetterTarget(
                listOf("", "id-1", "deepseek-account", randomText(rnd, 30)).random(rnd), "label"
            )
            try {
                val recipient = ProjectRecipient.from(access, target)
                if (recipient != null) {
                    if (target == null || !access.enabled || target.id.isBlank() ||
                        access.destination != target.id || access.cloudSince <= 0 ||
                        recipient.target != target || recipient.approvedAt != access.cloudSince) {
                        addIssue(issues, "round=$round ProjectRecipient.from invariant broken")
                    }
                }
            } catch (t: Throwable) {
                addIssue(issues, "round=$round ProjectRecipient.from threw ${t::class.java.name}")
            }

            val tasks = List(rnd.nextInt(0, 5)) { index ->
                val kind = kinds[rnd.nextInt(kinds.size)]
                val watch = if (rnd.nextInt(3) == 0) SourceWatch(
                    citation = 1, days = 3,
                    remaining = if (rnd.nextBoolean()) 1 else 0,
                    due = if (rnd.nextBoolean()) time else 0L,
                    expires = if (time == Long.MAX_VALUE) Long.MAX_VALUE else time + 100L,
                    checking = rnd.nextBoolean(),
                    previous = if (rnd.nextInt(3) == 0) mapOf(1 to Evidence("t", "e")) else emptyMap()
                ) else null
                AgentTaskState(
                    goal = "goal-$index",
                    kind = kind,
                    scheduled = time,
                    id = "task-$index",
                    phase = phases[rnd.nextInt(phases.size)],
                    destination = if (rnd.nextBoolean()) access.destination else "other",
                    approvedAt = if (rnd.nextBoolean()) access.cloudSince else access.cloudSince + 1L,
                    offline = rnd.nextInt(5) == 0,
                    proposed = if (rnd.nextBoolean()) Lookup("term", rnd.nextBoolean()) else null,
                    lookup = if (rnd.nextBoolean()) Lookup("term", rnd.nextBoolean()) else null,
                    secondLookup = if (rnd.nextBoolean()) Lookup("term2", rnd.nextBoolean()) else null,
                    candidates = if (rnd.nextBoolean()) listOf(Evidence("t", "e")) else emptyList(),
                    watch = watch
                )
            }
            val messages = List(rnd.nextInt(0, 5)) {
                Letter(
                    text = randomText(rnd, 30),
                    time = listOf(0L, 1L, 999L, 1000L, 1001L).random(rnd),
                    offer = if (rnd.nextBoolean()) ResearchOffer("研究目标描述", Lookup("term", false)) else null,
                    offerClosed = rnd.nextBoolean()
                )
            }
            val memory = if (rnd.nextBoolean()) PartnerMemory() else PartnerMemory(
                since = access.cloudSince, destination = access.destination,
                enabled = rnd.nextBoolean(), shareHome = rnd.nextBoolean()
            )
            val workGuidance = when (rnd.nextInt(4)) {
                0 -> WorkGuidance()
                1 -> WorkGuidance(randomText(rnd, 30))
                2 -> WorkGuidance("guidance", access.destination, access.cloudSince, "rev-1")
                else -> WorkGuidance("bad\u0000guidance", access.destination, access.cloudSince, "rev-2")
            }
            val box = Mailbox(
                messages = messages, tasks = tasks, memory = memory,
                guidance = randomText(rnd, 20), workGuidance = workGuidance,
                paused = rnd.nextBoolean()
            )

            try {
                val out = box.reconcileProjects(access, time)
                if (out.tasks.size != tasks.size || out.messages.size != messages.size) {
                    addIssue(issues, "round=$round reconcile changed collection sizes")
                }
                tasks.forEachIndexed { index, original ->
                    val updated = out.tasks[index]
                    val matches = connected && original.destination == access.destination &&
                        original.approvedAt == access.cloudSince
                    if (!original.cloud || original.offline || matches) {
                        if (updated != original) {
                            addIssue(issues, "round=$round reconcile modified protected task index=$index")
                        }
                    } else {
                        if (updated.proposed != null || updated.lookup != null ||
                            updated.secondLookup != null || updated.candidates.isNotEmpty() ||
                            updated.phase == TaskPhase.RUNNING) {
                            addIssue(issues, "round=$round reconcile leaked cloud permission/state index=$index")
                        }
                        val active = original.runnable || original.phase == TaskPhase.RUNNING ||
                            original.proposed != null
                        if (active && updated.phase != TaskPhase.PAUSED) {
                            addIssue(issues, "round=$round reconcile active task not paused index=$index")
                        }
                    }
                }
                messages.forEachIndexed { index, original ->
                    val retained = out.messages[index]
                    val shouldClose = original.offer != null &&
                        (!connected || original.time < access.cloudSince)
                    if (shouldClose) {
                        if (retained.offer != null || !retained.offerClosed) {
                            addIssue(issues, "round=$round reconcile did not close stale offer index=$index")
                        }
                    } else if (retained != original) {
                        addIssue(issues, "round=$round reconcile modified offer unexpectedly index=$index")
                    }
                }
                val current = box.currentGuidance()
                val expectedGuidance = if (current.draft || current.approved(access)) current else WorkGuidance()
                if (out.guidance != "" || out.workGuidance != expectedGuidance) {
                    addIssue(issues, "round=$round reconcile guidance invariant broken")
                }
                val expectedMemory = if (connected && box.memory.active(access)) box.memory else PartnerMemory()
                if (out.memory != expectedMemory) {
                    addIssue(issues, "round=$round reconcile memory invariant broken")
                }
                val again = out.reconcileProjects(access, time)
                if (again != out) addIssue(issues, "round=$round reconcile not idempotent")
            } catch (t: Throwable) {
                addIssue(issues, "round=$round reconcileProjects threw ${t::class.java.name}: ${t.message}")
            }
        }

        assertTrue("ProjectAccess fuzz issues:\n" + issues.joinToString("\n"), issues.isEmpty())
    }
}
