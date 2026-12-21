// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.NotificationFilterConfig
import io.sunaro.app.core.brain.BrainChunk
import io.sunaro.app.core.brain.BrainMode
import io.sunaro.app.core.brain.BrainProvider
import io.sunaro.app.core.brain.BrainRequest
import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.digest.DigestEngine
import io.sunaro.app.core.digest.InboxAccess
import io.sunaro.app.core.digest.InfoBuffer
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSource
import io.sunaro.app.core.digest.InfoSourceKind
import io.sunaro.app.core.digest.InfoSourceRegistry
import io.sunaro.app.core.evolution.AdaptiveTuner
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/**
 * Cycle 1 / C2Early_T28_CoreDigest_1_ReDoS_
 *
 * Read-only adversarial fuzz suite for:
 *  - core/digest/DigestEngine.kt
 *  - core/digest/DigestSyncWorker.kt (Android-only, static audit)
 *  - core/digest/DigestWorkScheduler.kt (Android-only, static audit)
 *  - core/digest/InboxAccess.kt
 *  - core/digest/InfoBuffer.kt
 *
 * Directions: ReDoS/backtracking, long repeated strings, Unicode surrogate pairs/lone
 * surrogates, RTL bidi controls, NUL/control bytes.
 *
 * Pure JVM / public-internal API only; no android.* framework objects are instantiated.
 */
class Fuzz_C2Early_T28_CoreDigest_1_ReDoS__Test {

    private companion object {
        const val BASE_SEED = 0x01D00

        val NASTY_TEXT_TOKENS = listOf(
            "", " ", "\t", "\n", "\r\n", "\u0000", "\u0001\u0007\u001B", "\u007F",
            "\u0080\u009F", "\u00A0", "\u3000", "\u202E", "\u202A\u200F", "\u2066\u2069",
            "\uFEFF", "\uFFFD", "😀", "👨‍👩‍👧‍👦", "𠀀", "\uD83D", "\uDE00",
            "(3条新消息)", "（12+条以上新消息）", " ( 1 条新消息 ) ", "（９条新消息）",
            "验证码", "123456", "  ( 3 条以上新消息 )  ", "../", "..\\", "://", "{}", "\""
        )
    }

    private class MutableSource(
        override val kind: InfoSourceKind = InfoSourceKind.NOTIFICATION
    ) : InfoSource {
        @Volatile
        var next: List<InfoItem> = emptyList()

        @Volatile
        var failure: RuntimeException? = null

        override suspend fun pull(since: Long): List<InfoItem> {
            failure?.let { throw it }
            return next
        }
    }

    private class ScriptedProvider(
        override val mode: BrainMode,
        private val ready: Boolean,
        @Volatile var reply: String = ""
    ) : BrainProvider {
        override fun isReady(): Boolean = ready

        override fun stream(request: BrainRequest): Flow<BrainChunk> = flow {
            if (reply.isNotEmpty()) emit(BrainChunk.Token(reply))
            emit(BrainChunk.Done)
        }
    }

    private fun Random.weirdText(maxLen: Int, allowLoneSurrogate: Boolean = true): String {
        if (maxLen <= 0) return ""
        val target = nextInt(0, maxLen + 1)
        val sb = StringBuilder()
        var guard = 0
        val maxSteps = target * 2 + 16
        while (sb.length < target && guard < maxSteps) {
            guard++
            when (nextInt(16)) {
                0 -> sb.append(nextInt(0, 0x20).toChar())
                1 -> sb.append('\u0000')
                2 -> sb.append(nextInt(0x7F, 0xA0).toChar())
                3 -> sb.append("😀")
                4 -> sb.append("👨‍👩‍👧‍👦")
                5 -> if (allowLoneSurrogate) {
                    sb.append(if (nextBoolean()) '\uD83D' else '\uDE00')
                } else {
                    sb.append("𠀀")
                }
                6 -> sb.append('\u202E')
                7 -> sb.append("\u202A\u200F")
                8 -> sb.append("\u2066\u2069")
                9 -> sb.append('\uFEFF')
                10 -> sb.append('\uFFFD')
                11, 12 -> sb.append(NASTY_TEXT_TOKENS[nextInt(NASTY_TEXT_TOKENS.size)])
                13 -> sb.append(" ".repeat(nextInt(1, 24)))
                14 -> sb.append("(1条新消息)")
                else -> sb.append(nextInt(0x20, 0x7F).toChar())
            }
        }
        var result = if (sb.length > maxLen) sb.substring(0, maxLen) else sb.toString()
        if (!allowLoneSurrogate && result.isNotEmpty() && result.last().isHighSurrogate()) {
            result = result.dropLast(1)
        }
        return result
    }

    private fun hasUnpairedSurrogate(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c.isHighSurrogate() -> {
                    if (i + 1 >= text.length || !text[i + 1].isLowSurrogate()) return true
                    i += 2
                }
                c.isLowSurrogate() -> return true
                else -> i++
            }
        }
        return false
    }

    private fun esc(s: String): String {
        val sb = StringBuilder()
        val limit = minOf(s.length, 160)
        for (i in 0 until limit) {
            val c = s[i]
            when {
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c.code < 0x20 || c.code == 0x7F || c.code in 0x80..0x9F || c.isSurrogate() ->
                    sb.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> sb.append(c)
            }
        }
        if (s.length > limit) sb.append("...<len=").append(s.length).append('>')
        return sb.toString()
    }

    private fun jsonQuote(s: String): String {
        val sb = StringBuilder(s.length + 2)
        sb.append('"')
        for (c in s) {
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c.code < 0x20 || c.code == 0x7F || c.code in 0x80..0x9F || c == '\u2028' || c == '\u2029' ->
                    sb.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                else -> sb.append(c)
            }
        }
        sb.append('"')
        return sb.toString()
    }

    private fun Random.nextCloudReply(iter: Int): String {
        val headline = when (nextInt(5)) {
            0 -> "a".repeat(199) + "😀" + "b".repeat(nextInt(0, 20))
            1 -> "a".repeat(198) + "😀" + "b".repeat(nextInt(0, 20))
            2 -> "😀".repeat(nextInt(60, 130))
            3 -> "\u202E" + "标题\u0000\u0001".repeat(nextInt(10, 60)) + "\u200F"
            else -> " ".repeat(nextInt(0, 20)) + "H" + " ".repeat(nextInt(0, 20))
        }
        val bullets = List(nextInt(1, 5)) { idx ->
            when ((iter + idx + nextInt(4)) % 4) {
                0 -> "b".repeat(299) + "😀" + "c".repeat(nextInt(0, 10))
                1 -> "b".repeat(298) + "😀"
                2 -> "\u202E" + "验证码".repeat(nextInt(1, 40)) + "\u0000"
                else -> "x".repeat(nextInt(1, 40))
            }
        }
        return "{\"headline\":${jsonQuote(headline)},\"bullets\":[" +
            bullets.joinToString(",") { jsonQuote(it) } + "]}"
    }

    // ---------------------------------------------------------------------
    // 1. InfoBuffer: surrogate / bidi / NUL / long chains + persistence
    // ---------------------------------------------------------------------

    @Test
    fun fuzzInfoBuffer_surrogateBidiControlAndLongRepeats() {
        val rand = Random(BASE_SEED + 0)
        val root = Files.createTempDirectory("sunaro_fuzz_c2_t28_1").toFile()
        try {
            val store = JsonStore(root)
            repeat(320) { iter ->
                val buffer = InfoBuffer(store)
                buffer.clear()

                val items = List(rand.nextInt(1, 5)) { idx ->
                    val longTail = if (rand.nextInt(7) == 0) {
                        val unit = listOf(" ", "a", "\u202E", "\uD800", "\u0000", "(1条新消息)")[rand.nextInt(6)]
                        val count = if (unit == "(1条新消息)") rand.nextInt(1, 8) else rand.nextInt(60, 260)
                        unit.repeat(count)
                    } else {
                        ""
                    }
                    val ts = when (rand.nextInt(6)) {
                        0 -> Long.MIN_VALUE
                        1 -> Long.MAX_VALUE
                        2 -> 0L
                        3 -> -1L
                        else -> rand.nextLong(-1_000_000L, 1_000_000L)
                    }
                    InfoItem(
                        id = "r$iter-$idx-" + rand.weirdText(24),
                        kind = InfoSourceKind.entries[rand.nextInt(InfoSourceKind.entries.size)],
                        sourcePkg = rand.weirdText(20),
                        sourceLabel = rand.weirdText(24) + longTail.take(32),
                        title = rand.weirdText(40) + longTail,
                        body = rand.weirdText(70) + longTail.take(64),
                        timestamp = ts,
                        handled = rand.nextInt(4) == 0,
                        threadKey = if (rand.nextInt(3) == 0) rand.weirdText(20) else ""
                    )
                }

                assertTrue(
                    "upsertAll must persist round=$iter",
                    buffer.upsertAll(items)
                )

                val victim = items[rand.nextInt(items.size)]
                when (rand.nextInt(5)) {
                    0 -> buffer.markHandled(victim.id, rand.nextBoolean())
                    1 -> buffer.markThreadHandled(victim.normalizedThreadKey(), rand.nextBoolean())
                    2 -> buffer.markVisible(setOf(victim.id, rand.weirdText(12)), rand.nextBoolean())
                    3 -> buffer.markAllHandled()
                    else -> buffer.clearHandled(if (rand.nextBoolean()) null else setOf(victim.id))
                }

                val all = buffer.all()
                assertEquals(
                    "duplicate ids round=$iter",
                    all.size,
                    all.map { it.id }.toSet().size
                )
                assertTrue("stored cap exceeded round=$iter size=${all.size}", all.size <= 300)
                val perThread = all.groupingBy { it.normalizedThreadKey() }.eachCount()
                assertTrue(
                    "per-thread cap exceeded round=$iter: $perThread",
                    perThread.values.all { it <= 12 }
                )
                assertEquals(
                    "unhandled count mismatch round=$iter",
                    all.count { !it.handled },
                    buffer.count.value
                )
                val threshold = longArrayOf(
                    Long.MIN_VALUE, Long.MAX_VALUE, 0L, -1L, 1L
                )[rand.nextInt(5)]
                assertEquals(
                    "since() mismatch round=$iter threshold=$threshold",
                    all.filter { it.timestamp >= threshold },
                    buffer.since(threshold)
                )

                val snapshot = all.toSet()
                val snapshotCount = buffer.count.value
                val reloaded = InfoBuffer(store)
                assertEquals(
                    "persistence round-trip lost/mangled surrogate/NUL/bidi round=$iter",
                    snapshot,
                    reloaded.all().toSet()
                )
                assertEquals(
                    "persistence count mismatch round=$iter",
                    snapshotCount,
                    reloaded.count.value
                )
            }
        } finally {
            runCatching { root.deleteRecursively() }
        }
    }

    // ---------------------------------------------------------------------
    // 2. Discovery: InfoBuffer.fingerprint collapses malformed surrogates
    // ---------------------------------------------------------------------

    @Test
    fun discover_infoBuffer_fingerprintUnpairedSurrogateCollision() {
        val rand = Random(BASE_SEED + 1)
        val root = Files.createTempDirectory("sunaro_fuzz_c2_t28_2").toFile()
        val violations = mutableListOf<String>()
        try {
            val buffer = InfoBuffer(JsonStore(root))
            repeat(300) { iter ->
                buffer.clear()
                val prefix = "notif-$iter-" + rand.weirdText(10, allowLoneSurrogate = false)
                val pair = when (iter % 3) {
                    0 -> (prefix + "\uD800") to (prefix + "\uD801")
                    1 -> (prefix + "\uDC00") to (prefix + "\uDFFF")
                    else -> (prefix + "?") to (prefix + "\uD83D")
                }
                val idA = pair.first
                val idB = pair.second
                val itemA = InfoItem(
                    id = idA,
                    kind = InfoSourceKind.NOTIFICATION,
                    sourcePkg = "pkg",
                    sourceLabel = "label",
                    title = "titleA",
                    body = "bodyA",
                    timestamp = 1_000L,
                    handled = false
                )
                val itemB = itemA.copy(id = idB, title = "titleB", body = "bodyB")

                if (!buffer.add(itemA)) {
                    if (violations.size < 6) {
                        violations.add("iter=$iter setup add(itemA) failed id=${esc(idA)}")
                    }
                    return@repeat
                }
                buffer.markHandled(idA, true)
                buffer.clearHandled(setOf(idA))

                val addedB = buffer.add(itemB)
                val storedB = buffer.all().any { it.id == idB }
                if (!addedB || !storedB) {
                    if (violations.size < 6) {
                        violations.add(
                            "iter=$iter distinct ids ${esc(idA)} vs ${esc(idB)} share fingerprint; " +
                                "after dismissing A, add(B)=$addedB storedB=$storedB"
                        )
                    }
                }
            }
        } finally {
            runCatching { root.deleteRecursively() }
        }
        assertTrue(
            "InfoBuffer.fingerprint (InfoBuffer.kt:131-132) uses lossy UTF-8 encoding for " +
                "unpaired surrogates, so distinct notification IDs collide in dismissed suppression:\n" +
                violations.joinToString("\n"),
            violations.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 3. DigestEngine.selectCloudCandidates: adversarial thread keys
    // ---------------------------------------------------------------------

    @Test
    fun fuzzDigestEngine_selectCloudCandidates_adversarialThreadKeys() {
        val rand = Random(BASE_SEED + 2)
        val kinds = InfoSourceKind.entries
        repeat(400) { iter ->
            val items = List(rand.nextInt(0, 26)) { idx ->
                val title = when (rand.nextInt(6)) {
                    0 -> " ".repeat(rand.nextInt(20, 260)) + "x"
                    1 -> "(1条新消息)".repeat(rand.nextInt(1, 12)) + rand.weirdText(20)
                    2 -> rand.weirdText(16) + "（12+条以上新消息）".repeat(rand.nextInt(1, 4))
                    3 -> "a".repeat(rand.nextInt(30, 260))
                    4 -> rand.weirdText(40) + "\u202E" + rand.weirdText(20)
                    else -> rand.weirdText(60)
                }
                InfoItem(
                    id = "sel-$iter-$idx-" + rand.weirdText(10),
                    kind = kinds[rand.nextInt(kinds.size)],
                    sourcePkg = rand.weirdText(18),
                    sourceLabel = rand.weirdText(20),
                    title = title,
                    body = rand.weirdText(50),
                    timestamp = rand.nextLong(),
                    handled = rand.nextInt(5) == 0,
                    threadKey = if (rand.nextInt(3) == 0) rand.weirdText(16) else ""
                )
            }
            val maxItems = rand.nextInt(-2, 30)
            val maxPerThread = rand.nextInt(-1, 6)
            val selected = DigestEngine.selectCloudCandidates(items, maxItems, maxPerThread)

            val limit = maxItems.coerceAtLeast(0)
            val pool = items.filterNot { it.handled }
            val counts = HashMap<String, Int>()
            val expected = ArrayList<InfoItem>()
            for (item in pool) {
                if (expected.size >= limit) break
                val key = item.normalizedThreadKey()
                val used = counts[key] ?: 0
                if (used < maxPerThread) {
                    counts[key] = used + 1
                    expected.add(item)
                }
            }

            assertEquals(
                "select mismatch iter=$iter maxItems=$maxItems maxPerThread=$maxPerThread",
                expected,
                selected
            )
            assertTrue("selected size over limit iter=$iter", selected.size <= limit)
            assertTrue("handled item leaked iter=$iter", selected.all { !it.handled })
            if (maxPerThread <= 0) {
                assertTrue("maxPerThread<=0 must select none iter=$iter", selected.isEmpty())
            }
            assertEquals(
                "selectCloudCandidates must be deterministic iter=$iter",
                selected,
                DigestEngine.selectCloudCandidates(items, maxItems, maxPerThread)
            )
            for (item in selected) {
                val key = item.normalizedThreadKey()
                assertEquals(
                    "normalizedThreadKey fixed point broken iter=$iter key=${esc(key)}",
                    key,
                    item.copy(threadKey = key).normalizedThreadKey()
                )
            }
        }
    }

    // ---------------------------------------------------------------------
    // 4. DigestEngine.refresh cloud/local with Unicode/control boundaries
    // ---------------------------------------------------------------------

    @Test
    fun fuzzDigestEngine_refreshCloudBidiNulSurrogateBoundaries() = runTest {
        val rand = Random(BASE_SEED + 3)
        val root = Files.createTempDirectory("sunaro_fuzz_c2_t28_4").toFile()
        try {
            val store = JsonStore(root)
            val tuner = AdaptiveTuner(store, SignalBus())
            val buffer = InfoBuffer(store)
            val sources = InfoSourceRegistry()
            val source = MutableSource(InfoSourceKind.NOTIFICATION)
            sources.register(source)
            val cloud = ScriptedProvider(BrainMode.CLOUD, ready = true)
            val mimic = ScriptedProvider(BrainMode.MIMIC, ready = true)
            val router = BrainRouter(cloud, mimic)
            var allowCloud = true
            val engine = DigestEngine(
                buffer = buffer,
                sources = sources,
                tuner = tuner,
                router = router,
                store = store,
                include = { true },
                label = { "" },
                allowCloud = { allowCloud }
            )
            var cloudCount = 0
            val malformedReplies = listOf(
                "", "not json", "null", "[]", "{}", "{\"headline\":\"   \"}",
                "{\"headline\":\"H\",\"bullets\":[null]}", "{\"headline\":123}",
                "{\"headline\":\"H\",\"bullets\":[\"a\""
            )

            repeat(300) { iter ->
                buffer.clear()
                val baseTs = System.currentTimeMillis() - rand.nextInt(0, 60_000)
                val itemCount = rand.nextInt(1, 4)
                source.next = List(itemCount) { idx ->
                    val title = when (rand.nextInt(4)) {
                        0 -> " ".repeat(rand.nextInt(50, 260)) + "标题"
                        1 -> rand.weirdText(32) + "(3条新消息)".repeat(rand.nextInt(0, 4))
                        2 -> rand.weirdText(60) + "\u202E" + rand.weirdText(16)
                        else -> rand.weirdText(90)
                    }
                    InfoItem(
                        id = "eng-$iter-$idx-" + rand.weirdText(8),
                        kind = InfoSourceKind.NOTIFICATION,
                        sourcePkg = "pkg." + rand.nextInt(4),
                        sourceLabel = rand.weirdText(50),
                        title = title,
                        body = rand.weirdText(140),
                        timestamp = baseTs + idx,
                        handled = false,
                        threadKey = if (rand.nextInt(3) == 0) rand.weirdText(16) else ""
                    )
                }
                source.failure = null
                val validCloudReply = rand.nextInt(4) != 0
                allowCloud = rand.nextBoolean()
                cloud.reply = if (validCloudReply) {
                    rand.nextCloudReply(iter)
                } else {
                    malformedReplies[rand.nextInt(malformedReplies.size)]
                }

                val digest = engine.refresh()

                assertFalse("refreshing flag must reset iter=$iter", engine.refreshing.value)
                assertTrue("headline blank iter=$iter", digest.headline.isNotBlank())
                assertTrue("bullets > 3 iter=$iter", digest.bullets.size <= 3)
                assertEquals("itemCount mismatch iter=$iter mode=${digest.mode}", itemCount, digest.itemCount)
                assertTrue(
                    "unexpected mode=${digest.mode} iter=$iter",
                    digest.mode == "LOCAL" || digest.mode == "CLOUD"
                )
                if (digest.mode == "CLOUD") {
                    cloudCount++
                    assertTrue("CLOUD digest without allowCloud iter=$iter", allowCloud)
                    assertTrue(
                        "CLOUD headline exceeds safeTake(200) iter=$iter len=${digest.headline.length}",
                        digest.headline.length <= 200
                    )
                    assertTrue(
                        "CLOUD bullet exceeds safeTake(300) iter=$iter",
                        digest.bullets.all { it.length <= 300 }
                    )
                    assertTrue(
                        "CLOUD headline contains unpaired surrogate iter=$iter headline=${esc(digest.headline)}",
                        !hasUnpairedSurrogate(digest.headline)
                    )
                    assertTrue(
                        "CLOUD bullet contains unpaired surrogate iter=$iter bullets=${digest.bullets.map { esc(it) }}",
                        digest.bullets.none { hasUnpairedSurrogate(it) }
                    )
                } else {
                    assertTrue("LOCAL bullets must be 1..3 iter=$iter", digest.bullets.size in 1..3)
                    assertTrue("LOCAL bullet blank iter=$iter", digest.bullets.all { it.isNotBlank() })
                }
            }
            assertTrue("fuzz did not reach CLOUD path", cloudCount > 0)
        } finally {
            runCatching { root.deleteRecursively() }
        }
    }

    // ---------------------------------------------------------------------
    // 5. Discovery: quadratic regex backtracking on long repeated strings
    // ---------------------------------------------------------------------

    @Test
    fun discover_digestInfoBuffer_countSuffixRegexQuadraticReDoS() {
        val rand = Random(BASE_SEED + 4)
        repeat(300) { iter ->
            val title = when (rand.nextInt(4)) {
                0 -> " ".repeat(rand.nextInt(40, 400)) + "x"
                1 -> "（".repeat(rand.nextInt(20, 200))
                2 -> "1".repeat(rand.nextInt(40, 400)) + "x"
                else -> "(1条新消息)".repeat(rand.nextInt(1, 25)) + rand.weirdText(20)
            }
            val item = InfoItem(
                id = "redos-$iter",
                kind = InfoSourceKind.NOTIFICATION,
                sourcePkg = "pkg",
                sourceLabel = "lbl",
                title = title,
                body = "body",
                timestamp = 1L,
                handled = false
            )
            val selected = DigestEngine.selectCloudCandidates(listOf(item), 5, 3)
            assertEquals("unhandled item must survive selection iter=$iter", 1, selected.size)
            assertEquals("selected item must equal input iter=$iter", item, selected[0])
            val key = item.normalizedThreadKey()
            assertTrue("key prefix mismatch iter=$iter", key.startsWith("pkg|"))
        }

        fun measure(n: Int): Long {
            val title = " ".repeat(n) + "x"
            val item = InfoItem(
                id = "redos-scale-$n",
                kind = InfoSourceKind.NOTIFICATION,
                sourcePkg = "pkg",
                sourceLabel = "lbl",
                title = title,
                body = "body",
                timestamp = 1L,
                handled = false
            )
            var best = Long.MAX_VALUE
            repeat(3) {
                val t0 = System.nanoTime()
                DigestEngine.selectCloudCandidates(listOf(item), 5, 3)
                val dt = System.nanoTime() - t0
                if (dt < best) best = dt
            }
            return best
        }

        // Warm up JIT / regex engine.
        measure(2_000)
        measure(2_000)
        val small = measure(4_000)
        val large = measure(16_000)
        val ratio = large.toDouble() / small.toDouble().coerceAtLeast(1.0)
        assertTrue(
            "Quadratic ReDoS in InfoItem count-suffix regex (InfoModels.kt:36,41) reachable via " +
                "InfoBuffer.bounded (InfoBuffer.kt:104) and DigestEngine.selectCloudCandidates " +
                "(DigestEngine.kt:188): 4x input length produced time ratio=$ratio " +
                "(4000=>${small / 1_000_000.0}ms, 16000=>${large / 1_000_000.0}ms); expected near-linear (<8)",
            ratio < 8.0
        )
    }

    // ---------------------------------------------------------------------
    // 6. InboxAccess: allows / folderId under bidi, NUL, surrogates
    // ---------------------------------------------------------------------

    @Test
    fun fuzzInboxAccess_allowsBidiNulSurrogateAndFolderIds() {
        val rand = Random(BASE_SEED + 5)
        repeat(340) { iter ->
            val folder = when (rand.nextInt(8)) {
                0 -> null
                1 -> ""
                2 -> "   \t\n"
                3 -> "\u0000"
                4 -> "\u202E"
                5 -> "fold\u0000:$iter"
                6 -> "a".repeat(rand.nextInt(100, 300))
                else -> rand.weirdText(24)
            }
            val muted = if (rand.nextInt(3) == 0) {
                setOf("com.muted", "com.\u0000.\u202E")
            } else {
                emptySet()
            }
            val blockOtp = rand.nextBoolean()
            val cfg = NotificationFilterConfig(
                blockOtpCodes = blockOtp,
                collapseBurstWindowSec = rand.nextInt(-2, 5),
                mutedPackages = muted
            )
            val access = InboxAccess(
                notifications = rand.nextBoolean(),
                calls = rand.nextBoolean(),
                folder = folder,
                filter = cfg
            )
            val kind = InfoSourceKind.entries[rand.nextInt(InfoSourceKind.entries.size)]
            val pkg = listOf(
                "com.muted", "com.tencent.mm", "pkg", "",
                "com.\u0000.\u202E", rand.weirdText(16)
            )[rand.nextInt(6)]
            val id = when (kind) {
                InfoSourceKind.TRANSCRIPT -> {
                    if (rand.nextBoolean() && folder != null) {
                        "transcript:$folder:" + rand.weirdText(12)
                    } else {
                        "transcript:" + rand.weirdText(20)
                    }
                }
                else -> rand.weirdText(24)
            }
            val title = if (rand.nextInt(5) == 0) "验证码" else rand.weirdText(30)
            val body = when (rand.nextInt(4)) {
                0 -> "123456"
                1 -> "１２３４５６"
                2 -> " ".repeat(rand.nextInt(1, 80)) + "\u0000"
                else -> rand.weirdText(50)
            }
            val item = InfoItem(
                id = id,
                kind = kind,
                sourcePkg = pkg,
                sourceLabel = rand.weirdText(12),
                title = title,
                body = body,
                timestamp = rand.nextLong()
            )
            val allowed = access.allows(item)
            when (kind) {
                InfoSourceKind.CALL_LOG -> assertEquals("CALL_LOG iter=$iter", access.calls, allowed)
                InfoSourceKind.TRANSCRIPT -> {
                    val expected = !folder.isNullOrBlank() && id.startsWith("transcript:$folder:")
                    assertEquals(
                        "TRANSCRIPT iter=$iter folder=${esc(folder.toString())} id=${esc(id)}",
                        expected,
                        allowed
                    )
                }
                InfoSourceKind.NOTIFICATION -> {
                    if (!access.notifications) {
                        assertFalse("notifications disabled iter=$iter", allowed)
                    }
                    if (pkg in muted) {
                        assertFalse("muted package must reject iter=$iter", allowed)
                    }
                    if (access.notifications && pkg !in muted && !blockOtp) {
                        assertTrue("unblocked notification must pass iter=$iter", allowed)
                    }
                }
            }

            val prefix = "content://tree/$iter/" + rand.weirdText(8, allowLoneSurrogate = false) + "/"
            val suffix = "/" + rand.nextInt(10000)
            val malformed = listOf(
                prefix + "?" + suffix,
                prefix + "\uD800" + suffix,
                prefix + "\uD801" + suffix,
                prefix + "\uDC00" + suffix
            )
            val ids = malformed.map { InboxAccess.folderId(it) }
            assertEquals(
                "folderId collision across distinct malformed strings iter=$iter",
                4,
                ids.toSet().size
            )
            ids.forEach { out ->
                assertEquals("folderId length iter=$iter", 43, out.length)
                assertFalse("folderId padding iter=$iter", out.contains('='))
                assertTrue(
                    "folderId alphabet iter=$iter",
                    out.all { it.isLetterOrDigit() || it == '-' || it == '_' }
                )
            }
            val validEmojiId = InboxAccess.folderId(prefix + "😀" + suffix)
            assertFalse("valid pair collided with malformed iter=$iter", validEmojiId in ids)

            if (iter % 50 == 0) {
                val huge = ("\u202E\u0000😀" + "x").repeat(4000)
                val hugeId = InboxAccess.folderId(huge)
                assertEquals("huge folderId deterministic iter=$iter", hugeId, InboxAccess.folderId(huge))
                assertEquals("huge folderId length iter=$iter", 43, hugeId.length)
            }
        }
    }
}
