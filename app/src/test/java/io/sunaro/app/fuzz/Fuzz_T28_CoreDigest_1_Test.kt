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
 * T28_CoreDigest_1 fuzz suite.
 *
 * Targets (read-only in this cycle):
 *  - core/digest/DigestEngine.kt
 *  - core/digest/DigestSyncWorker.kt (Android/WorkManager, static audit marker)
 *  - core/digest/DigestWorkScheduler.kt (Android/WorkManager, static audit marker)
 *  - core/digest/InboxAccess.kt (pure allows()/folderId() fuzzed; Context APIs audited statically)
 *  - core/digest/InfoBuffer.kt
 *
 * No real android.content.Context / Uri / Bitmap / Log is instantiated.
 */
class Fuzz_T28_CoreDigest_1_Test {

    private companion object {
        const val BASE_SEED = 0x7A28
        const val DEFAULT_WINDOW_MS = 12L * 60L * 60L * 1000L

        val OTP_KEYWORDS = listOf(
            "验证码", "动态密码", "校验码", "安全码", "动态口令", "登录码",
            "verification code", "one-time", "otp", "passcode"
        )
        val OTP_CODE_REGEX = Regex("(?<!\\d)\\d{4,8}(?!\\d)")
        val OTP_SPACED_REGEX = Regex("(?<!\\d)\\d{3}[\\s-]\\d{3}(?!\\d)")

        val NASTY_TOKENS = listOf(
            "", " ", "\t", "\n", "\r\n", "\u0000", "\u0001\u0007\u001b", "\u007f",
            "\u3000", "\u202E", "\u202A\u200F", "\uFEFF", "\uFFFD",
            "😀", "👨‍👩‍👧‍👦", "\uD83D", "\uDE00", "a\uD83D", "\uDE00b",
            "验证码", "验证码 123456", "OTP 654321", "123 456",
            "(3条新消息)", "（12+条以上新消息）",
            "../../etc/passwd", "..\\..\\windows\\system32", "://", "http://[::1",
            "%%%", "\u0000://", "NaN", "Infinity", "-1", "0", "1",
            "transcript:abc:def", "transcript:", "notif:k:1"
        )

        // Tokens guaranteed to be well-formed Unicode (no lone surrogates).
        val SAFE_TOKENS = listOf(
            "", " ", "\t", "\n", "\r\n", "\u0000", "\u0001\u0007\u001b", "\u007f",
            "\u3000", "\u202E", "\u202A\u200F", "\uFEFF", "\uFFFD",
            "😀", "👨‍👩‍👧‍👦", "验证码", "OTP 654321",
            "(3条新消息)", "../../etc/passwd", "://", "transcript:abc:def"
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

    private fun Random.nextWeirdString(maxLen: Int, allowLoneSurrogate: Boolean = true): String {
        if (maxLen <= 0) return ""
        val target = nextInt(maxLen + 1)
        val tokens = if (allowLoneSurrogate) NASTY_TOKENS else SAFE_TOKENS
        val sb = StringBuilder()
        var guard = 0
        while (sb.length < target && guard < target + 4) {
            guard++
            val choice = nextInt(if (allowLoneSurrogate) 14 else 12)
            when (choice) {
                0 -> sb.append(nextInt(0, 0x20).toChar())
                1 -> sb.append('\u0000')
                2 -> sb.append("😀")
                3 -> if (allowLoneSurrogate) {
                    sb.append(if (nextBoolean()) '\uD83D' else '\uDE00')
                } else {
                    sb.append("👨‍👩‍👧‍👦")
                }
                4 -> sb.append("\u202E")
                5 -> sb.append("\u3000")
                6, 7 -> sb.append(tokens[nextInt(tokens.size)])
                else -> sb.append(nextInt(0x20, 0x7F).toChar())
            }
        }
        var result = if (sb.length > maxLen) sb.substring(0, maxLen) else sb.toString()
        if (!allowLoneSurrogate && result.isNotEmpty() && result.last().isHighSurrogate()) {
            result = result.dropLast(1)
        }
        return result
    }

    private fun Random.nextPkg(): String {
        val pkgs = listOf(
            "", " ", "com.tencent.mm", "com.mobileqq", "com.example.app",
            "com", "org..x", ".", "...", "a.b.c.d", "用户包名", "com.\u0000.app",
            "😀.pkg", "../../pkg", "COM.TENCENT.MM", "com.muted"
        )
        return if (nextInt(4) == 0) nextWeirdString(24) else pkgs[nextInt(pkgs.size)]
    }

    private fun Random.nextFuzzTimestamp(): Long {
        val special = longArrayOf(
            Long.MIN_VALUE, Long.MAX_VALUE, 0L, -1L, 1L, 1_000_000_000_000L
        )
        return if (nextInt(5) == 0) nextLong(-1_000_000L, 1_000_000L) else special[nextInt(special.size)]
    }

    private fun Random.nextItem(index: Int): InfoItem {
        val rawId = nextWeirdString(12)
        return InfoItem(
            id = if (rawId.isEmpty()) "id-$index" else rawId,
            kind = InfoSourceKind.entries[nextInt(InfoSourceKind.entries.size)],
            sourcePkg = nextPkg(),
            sourceLabel = nextWeirdString(15),
            title = nextWeirdString(30),
            body = nextWeirdString(60),
            timestamp = nextFuzzTimestamp(),
            handled = nextInt(4) == 0,
            threadKey = if (nextInt(3) == 0) nextWeirdString(12) else ""
        )
    }

    private fun Random.nextInboxAccess(): InboxAccess {
        val mutedSet = if (nextInt(3) == 0) setOf("com.muted", "com.tencent.mm") else emptySet()
        val folder = when (nextInt(6)) {
            0 -> null
            1 -> ""
            2 -> "   "
            3 -> "fold"
            4 -> "fold:sub"
            else -> "\u202E\u0000😀"
        }
        return InboxAccess(
            notifications = nextBoolean(),
            calls = nextBoolean(),
            folder = folder,
            filter = NotificationFilterConfig(
                blockOtpCodes = nextBoolean(),
                collapseBurstWindowSec = nextInt(-5, 220),
                mutedPackages = mutedSet
            )
        )
    }

    private fun Random.nextEngineItem(
        iteration: Int,
        index: Int,
        allNotifications: Boolean,
        anchor: Long
    ): InfoItem {
        val kind = if (allNotifications) {
            InfoSourceKind.NOTIFICATION
        } else {
            InfoSourceKind.entries[nextInt(InfoSourceKind.entries.size)]
        }
        val times = longArrayOf(
            Long.MIN_VALUE, Long.MAX_VALUE, 0L, -1L, 1_000_000_000_000L,
            anchor - 60_000L, anchor + 60_000L
        )
        return InfoItem(
            id = "e-$iteration-$index-" + nextWeirdString(8),
            kind = kind,
            sourcePkg = nextPkg(),
            sourceLabel = nextWeirdString(14),
            title = nextWeirdString(36),
            body = nextWeirdString(120),
            timestamp = times[nextInt(times.size)],
            handled = nextInt(8) == 0,
            threadKey = if (nextInt(3) == 0) nextWeirdString(12) else ""
        )
    }

    private fun Random.nextCloudReply(): String {
        val nasty = listOf(
            "",
            "not json",
            "null",
            "[]",
            "{}",
            "{\"headline\":\"\"}",
            "{\"headline\":\"   \",\"bullets\":[\"a\"]}",
            "{\"headline\":\"H\",\"bullets\":[\"\",\"   \",\" b \"]}",
            "```json\n{\"headline\":\"今天\",\"bullets\":[\"a\",\"b\",\"c\",\"d\"]}\n```",
            "{\"headline\":\"H\",\"bullets\":[null]}",
            "{\"headline\":123}",
            "{\"headline\":\"H\",\"bullets\":[\"x\"],\"unknown\":{\"deep\":1}}",
            "{\"headline\":\"😀 \\u202E \\u0000\",\"bullets\":[\"😀\",\"验证码\",\"\"]}",
            "<think>{\"headline\":\"thinking\",\"bullets\":[\"x\"]}</think>",
            "<think>hidden</think>{\"headline\":\"visible\",\"bullets\":[\"ok\"]}",
            "{\"headline\":\"H\",\"bullets\":[\"" + "x".repeat(500) + "\"]}",
            "{\"headline\":\"" + "H".repeat(2000) + "\",\"bullets\":[]}",
            "{\"headline\":\"H\",\"nested\":[" +
                "[".repeat(40) + "]".repeat(40) + "]}",
            "{\"headline\":\"H\",\"bullets\":[\"a\"]} trailing",
            "```json\n{\"headline\":\"H\",\"bullets\":[\"a\"```",
            "{\"headline\":\"H\",\"bullets\":[\"a\"],\"x\":\"\u0000\u202E\"}"
        )
        if (nextInt(3) != 0) return nasty[nextInt(nasty.size)]
        val h = buildString { repeat(nextInt(0, 12)) { append(('a' + nextInt(26))) } }
        val bullets = List(nextInt(0, 6)) {
            buildString { repeat(nextInt(0, 10)) { append(('a' + nextInt(26))) } }
        }
        return "{\"headline\":\"$h\",\"bullets\":[${bullets.joinToString(",") { "\"$it\"" }}]}"
    }

    // ---------------------------------------------------------------------
    // 1. DigestEngine.selectCloudCandidates
    // ---------------------------------------------------------------------

    @Test
    fun fuzzSelectCloudCandidates_invariants() {
        val rand = Random(BASE_SEED + 1)
        val kinds = InfoSourceKind.entries
        repeat(250) { iter ->
            val items = List(rand.nextInt(0, 26)) { idx ->
                InfoItem(
                    id = if (rand.nextInt(5) == 0) "" else "sel-$iter-$idx-" + rand.nextWeirdString(8),
                    kind = kinds[rand.nextInt(kinds.size)],
                    sourcePkg = rand.nextPkg(),
                    sourceLabel = rand.nextWeirdString(18),
                    title = rand.nextWeirdString(40),
                    body = rand.nextWeirdString(60),
                    timestamp = rand.nextFuzzTimestamp(),
                    handled = rand.nextInt(4) == 0,
                    threadKey = if (rand.nextInt(3) == 0) rand.nextWeirdString(15) else ""
                )
            }
            val maxItems = rand.nextInt(0, 30)
            val maxPerThread = rand.nextInt(-1, 6)
            val selected = DigestEngine.selectCloudCandidates(items, maxItems, maxPerThread)

            val pool = items.filterNot { it.handled }
            val counts = HashMap<String, Int>()
            val expected = ArrayList<InfoItem>()
            for (item in pool) {
                if (expected.size >= maxItems) break
                val key = item.normalizedThreadKey()
                val used = counts[key] ?: 0
                if (used < maxPerThread) {
                    counts[key] = used + 1
                    expected.add(item)
                }
            }

            assertEquals(
                "selection mismatch iter=$iter maxItems=$maxItems maxPerThread=$maxPerThread",
                expected,
                selected
            )
            assertTrue(selected.size <= maxItems)
            assertTrue(selected.all { !it.handled })
            val perThread = selected.groupingBy { it.normalizedThreadKey() }.eachCount()
            assertTrue(perThread.values.all { maxPerThread <= 0 || it <= maxPerThread })
        }
        assertTrue(DigestEngine.selectCloudCandidates(emptyList(), 0, 3).isEmpty())
        assertTrue(DigestEngine.selectCloudCandidates(emptyList(), 5, 0).isEmpty())
        assertTrue(DigestEngine.selectCloudCandidates(emptyList(), 5, -2).isEmpty())
    }

    // ---------------------------------------------------------------------
    // 2. InfoBuffer operations / invariants / persistence round-trip
    // ---------------------------------------------------------------------

    @Test
    fun fuzzInfoBuffer_operationsAndRoundTrip() {
        val rand = Random(BASE_SEED + 2)
        val root = Files.createTempDirectory("sunaro_fuzz_t28_buf").toFile()
        try {
            repeat(200) { iter ->
                val dir = File(root, "r$iter").apply { mkdirs() }
                val store = JsonStore(dir)
                var currentAccess = rand.nextInboxAccess()
                val buffer = InfoBuffer(store) { currentAccess }
                buffer.recheckAccess()

                repeat(5) { opIter ->
                    when (rand.nextInt(9)) {
                        0 -> buffer.upsertAll(List(rand.nextInt(0, 7)) { rand.nextItem(opIter) })
                        1 -> buffer.add(rand.nextItem(opIter))
                        2 -> buffer.markHandled(rand.nextWeirdString(10), rand.nextBoolean())
                        3 -> buffer.markThreadHandled(rand.nextWeirdString(10), rand.nextBoolean())
                        4 -> buffer.markVisible(
                            setOf(rand.nextWeirdString(8), rand.nextWeirdString(8)),
                            rand.nextBoolean()
                        )
                        5 -> buffer.clearHandled(
                            if (rand.nextBoolean()) null else setOf(rand.nextWeirdString(8))
                        )
                        6 -> buffer.markAllHandled()
                        7 -> {
                            currentAccess = rand.nextInboxAccess()
                            buffer.recheckAccess()
                        }
                        8 -> if (rand.nextInt(50) == 0) buffer.clear()
                    }
                    buffer.recheckAccess()

                    val all = buffer.all()
                    assertEquals(
                        "duplicate ids iter=$iter op=$opIter",
                        all.size,
                        all.map { it.id }.toSet().size
                    )
                    assertTrue(
                        "hidden/disallowed item leaked iter=$iter op=$opIter",
                        all.all { currentAccess.allows(it) }
                    )
                    assertTrue("stored cap exceeded: ${all.size}", all.size <= 300)
                    val perThread = all.groupingBy { it.normalizedThreadKey() }.eachCount()
                    assertTrue(
                        "per-thread cap exceeded iter=$iter: $perThread",
                        perThread.values.all { it <= 12 }
                    )
                    assertEquals(
                        "unhandled count mismatch iter=$iter op=$opIter",
                        all.count { !it.handled },
                        buffer.count.value
                    )
                    val threshold = rand.nextFuzzTimestamp()
                    assertEquals(
                        "since() mismatch iter=$iter threshold=$threshold",
                        all.filter { it.timestamp >= threshold },
                        buffer.since(threshold)
                    )
                }

                val snapshot = buffer.all().toSet()
                val snapshotCount = buffer.count.value
                val reloaded = InfoBuffer(store) { currentAccess }
                reloaded.recheckAccess()
                assertEquals(
                    "persistence round-trip mismatch iter=$iter",
                    snapshot,
                    reloaded.all().toSet()
                )
                assertEquals(snapshotCount, reloaded.count.value)
            }
        } finally {
            runCatching { root.deleteRecursively() }
        }
    }

    // ---------------------------------------------------------------------
    // 3. InboxAccess.allows + folderId
    // ---------------------------------------------------------------------

    @Test
    fun fuzzInboxAccess_allowsAndFolderId() {
        val rand = Random(BASE_SEED + 3)
        val folders = listOf(
            null, "", "   ", "\t\n", "fold", "fold:sub", "a/b",
            "\u0000", "../../etc", "\u202E", "😀", "fold\u3000"
        )
        val seenIds = HashMap<String, String>()

        repeat(300) { iter ->
            val mutedSet = if (rand.nextInt(3) == 0) {
                setOf("com.muted", "com.tencent.mm")
            } else {
                emptySet()
            }
            val blockOtp = rand.nextBoolean()
            val cfg = NotificationFilterConfig(
                blockOtpCodes = blockOtp,
                collapseBurstWindowSec = rand.nextInt(-10, 200),
                mutedPackages = mutedSet
            )
            val folder = folders[rand.nextInt(folders.size)]
            val access = InboxAccess(
                notifications = rand.nextBoolean(),
                calls = rand.nextBoolean(),
                folder = folder,
                filter = cfg
            )
            assertEquals("data class copy must equal", access, access.copy())
            assertFalse(
                "copy with different filter must differ",
                access == access.copy(filter = cfg.copy(blockOtpCodes = !blockOtp))
            )

            repeat(3) { itemIdx ->
                val kind = InfoSourceKind.entries[rand.nextInt(InfoSourceKind.entries.size)]
                val itemId = when (rand.nextInt(4)) {
                    0 -> "transcript:$folder:" + rand.nextWeirdString(16)
                    1 -> "transcript:" + rand.nextWeirdString(16)
                    2 -> "transcript:" + folder + "x:" + rand.nextWeirdString(8)
                    else -> rand.nextWeirdString(24)
                }
                val title = rand.nextWeirdString(30)
                val body = rand.nextWeirdString(60)
                val pkg = rand.nextPkg()
                val item = InfoItem(
                    id = itemId,
                    kind = kind,
                    sourcePkg = pkg,
                    sourceLabel = rand.nextWeirdString(12),
                    title = title,
                    body = body,
                    timestamp = rand.nextFuzzTimestamp()
                )
                val expected = when (kind) {
                    InfoSourceKind.CALL_LOG -> access.calls
                    InfoSourceKind.TRANSCRIPT ->
                        !folder.isNullOrBlank() && item.id.startsWith("transcript:$folder:")
                    InfoSourceKind.NOTIFICATION -> {
                        val combined = "$title $body"
                        val hasKeyword = OTP_KEYWORDS.any { combined.contains(it, ignoreCase = true) }
                        val hasCode = OTP_CODE_REGEX.containsMatchIn(combined) ||
                            OTP_SPACED_REGEX.containsMatchIn(combined)
                        access.notifications && pkg !in mutedSet && !(blockOtp && hasKeyword && hasCode)
                    }
                }
                assertEquals(
                    "allows mismatch iter=$iter idx=$itemIdx kind=$kind folder=$folder pkg=$pkg id=$itemId",
                    expected,
                    access.allows(item)
                )
            }

            val weirdTree = "content://tree/" + rand.nextWeirdString(24, allowLoneSurrogate = false)
            val id1 = InboxAccess.folderId(weirdTree)
            val id2 = InboxAccess.folderId(weirdTree)
            assertEquals("folderId must be deterministic", id1, id2)
            assertEquals("SHA-256 base64url without padding has length 43", 43, id1.length)
            assertTrue("folderId alphabet", id1.all { it.isLetterOrDigit() || it == '-' || it == '_' })
            assertFalse("folderId must not contain padding", id1.contains('='))

            // ASCII strings have unambiguous encoding under every JVM charset.
            val distinctAscii = "tree:$iter:${rand.nextInt()}:${rand.nextLong()}"
            val prevWeird = seenIds.put(id1, weirdTree)
            if (prevWeird != null && prevWeird != weirdTree) {
                fail("folderId collision for safe strings: '$prevWeird' vs '$weirdTree'")
            }
            val asciiId = InboxAccess.folderId(distinctAscii)
            val prevAscii = seenIds.put(asciiId, distinctAscii)
            if (prevAscii != null && prevAscii != distinctAscii) {
                fail("folderId collision for ASCII strings: '$prevAscii' vs '$distinctAscii'")
            }

            if (iter % 50 == 0) {
                val huge = "x".repeat(20_000)
                assertEquals(43, InboxAccess.folderId(huge).length)
            }
        }
    }

    // ---------------------------------------------------------------------
    // 4. DigestEngine.refresh / rebuildLocal under malformed inputs
    // ---------------------------------------------------------------------

    @Test
    fun fuzzDigestEngine_refreshLocalCloudAndExtremeWindows() = runTest {
        val rand = Random(BASE_SEED + 4)
        val root = Files.createTempDirectory("sunaro_fuzz_t28_engine").toFile()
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
            val anchor = System.currentTimeMillis()
            val windows = longArrayOf(
                DEFAULT_WINDOW_MS, 0L, 1L, -1L, Long.MIN_VALUE, Long.MAX_VALUE, DEFAULT_WINDOW_MS + 1
            )

            repeat(200) { iter ->
                buffer.clear()
                val count = rand.nextInt(0, 16)
                val allNotifications = rand.nextInt(3) != 0
                val items = List(count) { idx ->
                    rand.nextEngineItem(iter, idx, allNotifications, anchor)
                }
                source.next = items
                source.failure = if (rand.nextInt(10) == 0) {
                    IllegalStateException("simulated source failure")
                } else {
                    null
                }
                cloud.reply = rand.nextCloudReply()
                allowCloud = rand.nextBoolean()
                val window = windows[rand.nextInt(windows.size)]

                val digest = engine.refresh(window)

                assertFalse("refreshing flag must reset at iter=$iter", engine.refreshing.value)
                assertTrue("unexpected mode=${digest.mode}", digest.mode == "LOCAL" || digest.mode == "CLOUD")
                assertTrue("headline blank iter=$iter mode=${digest.mode}", digest.headline.isNotBlank())
                assertTrue("bullets > 3 iter=$iter", digest.bullets.size <= 3)
                if (digest.mode == "CLOUD") {
                    assertTrue("CLOUD digest without allowCloud iter=$iter", allowCloud)
                    assertTrue("cloud bullets must be trimmed nonblank", digest.bullets.all { it.isNotBlank() })
                } else {
                    assertTrue(
                        "LOCAL digest bullets must be 1..3 iter=$iter got=${digest.bullets.size}",
                        digest.bullets.size in 1..3
                    )
                    assertTrue("LOCAL bullets must be nonblank", digest.bullets.all { it.isNotBlank() })
                }

                val all = buffer.all()
                assertTrue("buffer cap exceeded iter=$iter size=${all.size}", all.size <= 300)
                assertEquals("duplicate ids iter=$iter", all.size, all.map { it.id }.toSet().size)
                val perThread = all.groupingBy { it.normalizedThreadKey() }.eachCount()
                assertTrue("per-thread cap exceeded iter=$iter", perThread.values.all { it <= 12 })

                val sinceCheck = System.currentTimeMillis() - window
                val expectedCount = buffer.since(sinceCheck).size
                assertEquals(
                    "itemCount mismatch iter=$iter window=$window mode=${digest.mode}",
                    expectedCount,
                    digest.itemCount
                )

                if (iter % 10 == 0) {
                    val local = engine.rebuildLocal()
                    assertEquals("rebuildLocal must force LOCAL iter=$iter", "LOCAL", local.mode)
                    assertTrue("local headline blank", local.headline.isNotBlank())
                    assertTrue("local bullets size=${local.bullets.size}", local.bullets.size in 1..3)
                    assertTrue("local bullet blank", local.bullets.all { it.isNotBlank() })
                    val sinceLocal = System.currentTimeMillis() - DEFAULT_WINDOW_MS
                    assertEquals(
                        "rebuildLocal itemCount mismatch iter=$iter",
                        buffer.since(sinceLocal).size,
                        local.itemCount
                    )
                }
            }
        } finally {
            runCatching { root.deleteRecursively() }
        }
    }

    // ---------------------------------------------------------------------
    // 5. Discovery: DigestEngine.selectCloudCandidates negative maxItems
    // ---------------------------------------------------------------------

    @Test
    fun discover_selectCloudCandidates_negativeMaxItemsThrows() {
        val rand = Random(BASE_SEED + 5)
        val negativeChoices = intArrayOf(-1, -2, -33, -1000, Int.MIN_VALUE)
        val violations = mutableListOf<String>()
        repeat(200) { iter ->
            val maxItems = negativeChoices[rand.nextInt(negativeChoices.size)]
            val poolSize = rand.nextInt(0, 6)
            val items = List(poolSize) { idx ->
                InfoItem(
                    id = "neg-$iter-$idx",
                    kind = InfoSourceKind.NOTIFICATION,
                    sourcePkg = "pkg",
                    sourceLabel = "label",
                    title = "title-$idx",
                    body = "body",
                    timestamp = rand.nextFuzzTimestamp()
                )
            }
            try {
                val got = DigestEngine.selectCloudCandidates(items, maxItems = maxItems, maxPerThread = 3)
                if (got.isNotEmpty()) {
                    violations.add("iter=$iter maxItems=$maxItems returned ${got.size} items")
                }
            } catch (e: Throwable) {
                if (violations.size < 5) {
                    violations.add(
                        "iter=$iter poolSize=$poolSize maxItems=$maxItems threw " +
                            "${e::class.java.name}: ${e.message}"
                    )
                } else {
                    violations.add("iter=$iter repeated")
                }
            }
        }
        assertTrue(
            "selectCloudCandidates must not throw on negative maxItems:\n${violations.take(6).joinToString("\n")}",
            violations.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 6. Discovery: InfoBuffer.add boolean contract
    // ---------------------------------------------------------------------

    @Test
    fun discover_infoBuffer_addReturnsTrueWhenItemNotStored() {
        val rand = Random(BASE_SEED + 6)
        val root = Files.createTempDirectory("sunaro_fuzz_t28_add").toFile()
        val violations = mutableListOf<String>()
        try {
            repeat(200) { iter ->
                val dir = File(root, "r$iter").apply { mkdirs() }
                val buffer = InfoBuffer(JsonStore(dir))
                val item = InfoItem(
                    id = "dismissed-$iter-" + rand.nextWeirdString(10),
                    kind = InfoSourceKind.entries[rand.nextInt(InfoSourceKind.entries.size)],
                    sourcePkg = rand.nextPkg(),
                    sourceLabel = rand.nextWeirdString(10),
                    title = rand.nextWeirdString(20),
                    body = rand.nextWeirdString(30),
                    timestamp = rand.nextLong(),
                    handled = false
                )
                val first = buffer.add(item)
                if (!first) violations.add("iter=$iter first add unexpectedly rejected id=${item.id}")
                buffer.markHandled(item.id, true)
                buffer.clearHandled(setOf(item.id))
                val presentAfterClear = buffer.all().any { it.id == item.id }
                val second = buffer.add(item)
                val presentAfterSecond = buffer.all().any { it.id == item.id }
                if (presentAfterClear || presentAfterSecond) {
                    violations.add("iter=$iter dismissed item reappeared id=${item.id}")
                }
                if (second && !presentAfterSecond) {
                    violations.add("iter=$iter add() returned true but dismissed item was not stored")
                }
            }

            // Capacity eviction: new item dropped by bound must not report success.
            val capDir = File(root, "cap").apply { mkdirs() }
            val capBuffer = InfoBuffer(JsonStore(capDir))
            val base = 2_000_000_000_000L
            val bulk = (0 until 300).map { idx ->
                InfoItem(
                    id = "cap-$idx",
                    kind = InfoSourceKind.NOTIFICATION,
                    sourcePkg = "pkg",
                    sourceLabel = "label",
                    title = "title-$idx",
                    body = "body",
                    timestamp = base + idx
                )
            }
            assertTrue("bulk upsert must persist", capBuffer.upsertAll(bulk))
            val older = InfoItem(
                id = "older-dropped",
                kind = InfoSourceKind.NOTIFICATION,
                sourcePkg = "pkg",
                sourceLabel = "label",
                title = "old",
                body = "body",
                timestamp = 1L
            )
            val added = capBuffer.add(older)
            val present = capBuffer.all().any { it.id == older.id }
            if (added && !present) {
                violations.add("iter=cap add() returned true when older item was evicted by MAX_ITEMS")
            }
        } finally {
            runCatching { root.deleteRecursively() }
        }
        assertTrue(
            "InfoBuffer.add boolean contract violated:\n${violations.take(8).joinToString("\n")}",
            violations.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 7. Discovery: InboxAccess.folderId lossy malformed-UTF-16 encoding
    // ---------------------------------------------------------------------

    @Test
    fun discover_inboxAccess_folderIdLoneSurrogateCollision() {
        val rand = Random(BASE_SEED + 7)
        val violations = mutableListOf<String>()
        repeat(200) { iter ->
            val prefix = "content://tree/doc-${rand.nextInt()}-${rand.nextLong()}/"
            val suffix = "/child-${rand.nextInt(1000)}"
            val withQuestion = prefix + "?" + suffix
            val high800 = prefix + "\uD800" + suffix
            val high801 = prefix + "\uD801" + suffix
            val idQuestion = InboxAccess.folderId(withQuestion)
            val id800 = InboxAccess.folderId(high800)
            val id801 = InboxAccess.folderId(high801)

            if (withQuestion != high800 && idQuestion == id800) {
                if (violations.size < 4) {
                    violations.add("iter=$iter '?' and lone U+D800 collapse to the same folderId prefix=$prefix")
                }
            }
            if (high800 != high801 && id800 == id801) {
                if (violations.size < 4) {
                    violations.add("iter=$iter lone U+D800 and U+D801 collapse to the same folderId prefix=$prefix")
                }
            }
        }
        assertTrue(
            "InboxAccess.folderId must not collapse distinct treeUri strings before SHA-256:\n" +
                violations.joinToString("\n"),
            violations.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 8. Android Framework dependent targets: static audit marker
    // ---------------------------------------------------------------------

    @Test
    fun staticAuditMarker() {
        // DigestSyncWorker (CoroutineWorker/WorkManager/Context) and DigestWorkScheduler
        // (WorkManager/Constraints/PeriodicWorkRequestBuilder) plus InboxAccess's Context-facing
        // methods (read/notificationsAllowed/approvedFolder/observe) require Android Framework
        // classes that are not mocked in this JVM fuzz slice. Pure logic in InboxAccess
        // (allows/folderId) is fuzzed above; static boundary audit is documented in
        // T28_CoreDigest_1.md.
        assertTrue("Static boundary audit marker for Android-only targets", true)
    }

    private fun fail(message: String): Nothing = throw AssertionError(message)
}
