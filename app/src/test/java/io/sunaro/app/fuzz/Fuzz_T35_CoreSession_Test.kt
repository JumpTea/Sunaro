// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.brain.BrainChunk
import io.sunaro.app.core.brain.BrainMode
import io.sunaro.app.core.brain.BrainProvider
import io.sunaro.app.core.brain.BrainPurpose
import io.sunaro.app.core.brain.BrainRequest
import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatLineKind
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.HomePersona
import io.sunaro.app.core.brain.ImageAttachment
import io.sunaro.app.core.brain.MoodTagParser
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.session.ArchiveProblem
import io.sunaro.app.core.session.LiveArchive
import io.sunaro.app.core.session.LiveMediaItem
import io.sunaro.app.core.session.LiveMediaKind
import io.sunaro.app.core.session.LiveMediaRef
import io.sunaro.app.core.session.ScopedConversationEngine
import io.sunaro.app.core.session.SessionIndex
import io.sunaro.app.core.session.SessionMeta
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.session.SessionScope
import io.sunaro.app.core.session.SessionTitleGenerator
import io.sunaro.app.core.session.SessionTranscript
import io.sunaro.app.core.session.historyScope
import io.sunaro.app.core.session.withoutWhaleTurns
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.HistoryCipher
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.UUID
import javax.crypto.KeyGenerator
import kotlin.random.Random

/**
 * Cycle 1 fuzz/robustness tests for T35_CoreSession:
 * LiveArchive, ScopedConversationEngine, SessionModels, SessionRepository,
 * SessionTitleGenerator, TranscriptPages, WhaleTurns.
 *
 * Regression fuzz suite covering session archiving, routing, and transcript bounds.
 */
class Fuzz_T35_CoreSession_Test {
    private fun card(scope: SessionScope) = if (scope == SessionScope.CARD) "test-card" else ""


    private val weirdPieces = listOf(
        "a", "我", "😀", "\uD83D", "\uDE00", "\u0000", "\u0001", "\u001F",
        "\u202E", "\n", "\r", "\t", "?", "？", "，", "。", "！", ";", "；", " ",
        "../../", "\"", "\\", "`", "{", "}", "[", "]", "<mood:calm>", "<mood:warm>",
        "<mood:", "**", "#", "吗", "呢", "abc", "123", "-1", "9".repeat(19)
    )

    private val safePieces = weirdPieces.filter { it != "\uD83D" && it != "\uDE00" }

    private val scopePieces = listOf(
        "", " ", "\u0000", "\u0000\u0001\u001F\u007F", "a".repeat(5000),
        "😀🎉👨‍👩‍👧‍👦", "\uD83D", "\uDE00", "\uD83D\uDE00",
        "\u202Eabc\u200F", "../../etc/passwd", "a".repeat(31) + "😀",
        "a".repeat(12) + "😀😀", "a".repeat(15) + "😀",
        "a".repeat(63) + "😀", "<mood:calm>", "<mood:warm>你好",
        "标题：**周末旅行计划**<mood:warm>", "Title: 「关于睡眠」",
        "\"}\\{[]", "```json\n{}\n```", "<<<>>>", "\r\n\t",
        "user@example.com", "https://例え.example/../%00", "image/jpeg; charset=💥",
        "2026-99-99T99:99:99Z", "{\"a\":\"\\\"}\\\"\"}"
    )

    private fun randomWeird(rnd: Random, maxPieces: Int = 28, safe: Boolean = false): String {
        val pieces = if (safe) safePieces else weirdPieces
        val sb = StringBuilder()
        val count = rnd.nextInt(0, maxPieces + 1)
        repeat(count) { sb.append(pieces[rnd.nextInt(pieces.size)]) }
        return sb.toString()
    }

    private fun randomWithCorpus(rnd: Random, i: Int, maxPieces: Int = 28, safe: Boolean = false): String =
        if (i < scopePieces.size) scopePieces[i] else randomWeird(rnd, maxPieces, safe)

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

    private fun describe(s: String, max: Int = 100): String {
        val cleaned = s.replace("\u0000", "\\0").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t")
        return if (cleaned.length <= max) cleaned else cleaned.take(max) + "..."
    }

    private fun record(failures: MutableList<String>, message: String, cap: Int = 80) {
        if (failures.size < cap) failures += message
    }

    private fun assertNoFailures(title: String, failures: List<String>) {
        assertTrue(
            "$title found ${failures.size} issue(s):\n" + failures.take(10).joinToString("\n"),
            failures.isEmpty()
        )
    }

    private class ScriptedProvider(
        override val mode: BrainMode,
        private val ready: Boolean,
        private val script: (BrainRequest) -> List<BrainChunk>
    ) : BrainProvider {
        override fun isReady(): Boolean = ready
        override fun stream(request: BrainRequest): Flow<BrainChunk> = flow {
            for (chunk in script(request)) emit(chunk)
        }
    }

    private fun idleProvider(mode: BrainMode, ready: Boolean): BrainProvider =
        ScriptedProvider(mode, ready) { listOf(BrainChunk.Done) }

    // ---------------------------------------------------------------------
    // 1. SessionTitleGenerator + SessionRepository title/preview boundaries
    // ---------------------------------------------------------------------

    @Test
    fun fuzzSessionTitleGeneratorAndTitlePersistenceBoundaries() = runTest {
        val dir = Files.createTempDirectory("fuzz_t35_title").toFile()
        try {
            val store = JsonStore(dir)
            val repo = SessionRepository(store)
            val router = BrainRouter(
                ScriptedProvider(BrainMode.CLOUD, false) { emptyList() },
                ScriptedProvider(BrainMode.MIMIC, true) { listOf(BrainChunk.Done) }
            )
            val gen = SessionTitleGenerator(router, repo)
            val rnd = Random(0x3501)
            val failures = mutableListOf<String>()

            val titleCorpus = listOf(
                "标题：**周末旅行计划**<mood:warm>",
                "Title: 「关于睡眠」",
                "a".repeat(15) + "😀",
                "a".repeat(12) + "😀😀",
                "\u0000abc",
                "a\u0001b",
                "  \n\t  ",
                "#".repeat(40),
                "``code``__bold__",
                "标题：" + "哈".repeat(30),
                "\u202Eabc\u200F",
                "a".repeat(5000)
            )

            // 300 rounds of pure sanitizeTitle mutation
            repeat(300) { i ->
                val raw = if (i < titleCorpus.size) titleCorpus[i] else randomWithCorpus(rnd, i)
                val result = runCatching { gen.sanitizeTitle(raw) }
                val out = result.getOrNull()
                if (result.isFailure) {
                    val e = result.exceptionOrNull()!!
                    record(failures, "sanitizeTitle threw ${e::class.simpleName}: ${e.message} for ${describe(raw)}")
                    return@repeat
                }
                if (out != null) {
                    if (out.length > 16) record(failures, "sanitizeTitle exceeded 16 chars (${out.length}) for ${describe(raw)}")
                    if (hasUnpairedSurrogate(out)) {
                        record(failures, "DEFECT sanitizeTitle split surrogate pair: input=${describe(raw)} -> ${describe(out)}")
                    }
                    if (out.any { it.code < 0x20 || it.code == 0x7F }) {
                        record(failures, "DEFECT sanitizeTitle kept C0/control chars: input=${describe(raw)} -> ${describe(out)}")
                    }
                    if (MoodTagParser.stripAll(out).second != out) {
                        record(failures, "sanitizeTitle output still changes under MoodTagParser.stripAll: ${describe(out)}")
                    }
                }
            }

            // 250 rounds of createSession + localOnly generateIfEligible title persistence
            val greetingCorpus = listOf(
                "a".repeat(63) + "😀",
                "<mood:warm>\nhi",
                "hello\r\nworld",
                "\u0000",
                "g".repeat(500),
                "a".repeat(7) + "😀" + "b".repeat(56)
            )
            repeat(250) { i ->
                val userText = if (i < titleCorpus.size) titleCorpus[i] else randomWithCorpus(rnd, i)
                val assistantText = if (i % 3 == 0) randomWeird(rnd) else "assistant"
                val greeting = when {
                    i < greetingCorpus.size -> greetingCorpus[i]
                    i % 5 == 0 -> randomWeird(rnd)
                    else -> "greet_$i"
                }
                val createdRes = runCatching { repo.createSession(SessionScope.MAIN, greeting = greeting) }
                val created = createdRes.getOrNull()
                if (created == null) {
                    val e = createdRes.exceptionOrNull()!!
                    record(failures, "createSession threw ${e::class.simpleName}: ${e.message} for greeting=${describe(greeting)}")
                    return@repeat
                }
                if (hasUnpairedSurrogate(created.preview)) {
                    record(failures, "DEFECT createSession greeting preview split surrogate: greeting=${describe(greeting)} -> preview=${describe(created.preview)}")
                }
                if (created.preview.any { it == '\n' || it == '\r' }) {
                    record(failures, "DEFECT createSession greeting preview kept raw newline/CR: greeting=${describe(greeting)} -> preview=${describe(created.preview)}")
                }
                if (MoodTagParser.stripAll(created.preview).second != created.preview) {
                    record(failures, "DEFECT createSession greeting preview not mood-sanitized: greeting=${describe(greeting)} -> preview=${describe(created.preview)}")
                }

                if (userText.trim().isNotEmpty()) {
                    val genRes = runCatching { gen.generateIfEligible(created.id, userText, assistantText, localOnly = true) }
                    if (genRes.isFailure) {
                        val e = genRes.exceptionOrNull()!!
                        record(failures, "generateIfEligible threw ${e::class.simpleName}: ${e.message} for ${describe(userText)}")
                    } else {
                        val meta = repo.getMeta(created.id)
                        if (meta == null) {
                            record(failures, "generateIfEligible lost session meta for id=${created.id}")
                        } else {
                            if (!meta.titleAutoGenerated) {
                                record(failures, "localOnly generateIfEligible did not mark titleAutoGenerated for ${describe(userText)}")
                            }
                            if (meta.title.isBlank()) {
                                record(failures, "localOnly generateIfEligible produced blank title for ${describe(userText)}")
                            }
                            if (meta.title.length > 16) {
                                record(failures, "local title exceeded 16 chars (${meta.title.length}) for ${describe(userText)}")
                            }
                            if (hasUnpairedSurrogate(meta.title)) {
                                record(failures, "DEFECT localFallbackTitle split surrogate: user=${describe(userText)} -> title=${describe(meta.title)}")
                            }
                            if (meta.title.any { it.code < 0x20 || it.code == 0x7F }) {
                                record(failures, "DEFECT localFallbackTitle persisted C0/control chars: user=${describe(userText)} -> title=${describe(meta.title)}")
                            }
                        }
                    }
                }
                val delRes = runCatching { repo.deleteSession(created.id) }
                if (delRes.isFailure) {
                    val e = delRes.exceptionOrNull()!!
                    record(failures, "deleteSession threw ${e::class.simpleName}: ${e.message}")
                }
            }

            assertNoFailures("SessionTitleGenerator/Repository title boundaries", failures)
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 2. TranscriptPages paging + corrupted persisted transcript fuzz
    // ---------------------------------------------------------------------

    @Test
    fun fuzzTranscriptPagesPagingAndCorruptedPersistence() {
        val dir = Files.createTempDirectory("fuzz_t35_pages").toFile()
        try {
            val store = JsonStore(dir)
            val repo = SessionRepository(store)
            val rnd = Random(0x3502)
            val failures = mutableListOf<String>()
            val scopes = SessionScope.entries
            val counts = intArrayOf(0, 1, 2, 79, 80, 81, 159, 160, 161, 239, 240, 241, 319, 320, 321)

            fun buildLines(count: Int): List<ChatLine> = List(count) { idx ->
                val role = when (rnd.nextInt(3)) { 0 -> ChatRole.USER; 1 -> ChatRole.ASSISTANT; else -> ChatRole.SYSTEM }
                val kind = when (rnd.nextInt(8)) { 0 -> ChatLineKind.NOTICE; 1 -> ChatLineKind.HANDOFF; else -> ChatLineKind.TEXT }
                var text = if (rnd.nextInt(5) == 0) randomWeird(rnd, 10, safe = true) else "line_${idx}_" + randomWeird(rnd, 4, safe = true)
                if (role == ChatRole.ASSISTANT && kind == ChatLineKind.TEXT && rnd.nextInt(4) == 0) {
                    text = "<mood:warm>" + text
                }
                val tags = if (rnd.nextInt(4) == 0) mapOf("persona" to HomePersona.WHALE.name) else emptyMap()
                ChatLine(
                    role = role,
                    text = text,
                    kind = kind,
                    streaming = rnd.nextInt(7) == 0,
                    thinking = rnd.nextInt(7) == 0,
                    tags = tags,
                    createdAt = rnd.nextLong(-10_000L, 10_000L)
                )
            }

            fun expectedAfterLoad(raw: List<ChatLine>): List<ChatLine> = raw.map { line ->
                val base = if (line.streaming || line.thinking) line.copy(streaming = false, thinking = false) else line
                if (base.role == ChatRole.ASSISTANT && base.kind == ChatLineKind.TEXT) {
                    val cleaned = MoodTagParser.stripAll(base.text).second
                    if (cleaned != base.text) base.copy(text = cleaned) else base
                } else {
                    base
                }
            }

            val sidByScope = mutableMapOf<SessionScope, String>()
            scopes.forEach { scope ->
                sidByScope[scope] = repo.createSession(scope, greeting = "g_$scope", cardId = card(scope)).id
            }

            // 250 rounds of paging roundtrip across all scopes and boundary sizes
            repeat(250) { i ->
                val scope = scopes[rnd.nextInt(scopes.size)]
                val sid = sidByScope.getValue(scope)
                val count = if (rnd.nextInt(5) == 0) counts[rnd.nextInt(counts.size)] else rnd.nextInt(0, 340)
                val raw = buildLines(count)
                val saveRes = runCatching { repo.saveLines(sid, scope, raw) }
                if (saveRes.isFailure) {
                    val e = saveRes.exceptionOrNull()!!
                    record(failures, "saveLines threw ${e::class.simpleName}: ${e.message} (scope=$scope count=$count)")
                    return@repeat
                }
                if (!saveRes.getOrThrow()) {
                    record(failures, "saveLines returned false for scope=$scope count=$count")
                    return@repeat
                }
                val expected = expectedAfterLoad(raw)
                val expectedCount = raw.count { it.kind == ChatLineKind.TEXT && it.text.isNotBlank() }
                val meta = repo.getMeta(sid)
                if (meta == null) {
                    record(failures, "saveLines lost meta for $sid")
                } else {
                    if (meta.messageCount != expectedCount) {
                        record(failures, "messageCount mismatch scope=$scope count=$count expected=$expectedCount actual=${meta.messageCount}")
                    }
                    if (meta.messageCount < 0) {
                        record(failures, "negative messageCount scope=$scope count=$count -> ${meta.messageCount}")
                    }
                }
                val loaded = repo.loadLines(sid)
                if (loaded != expected) {
                    record(failures, "paging roundtrip mismatch scope=$scope count=$count expectedSize=${expected.size} actualSize=${loaded.size}")
                }
                if (scope !in setOf(SessionScope.MAIN, SessionScope.WHALE, SessionScope.CARD)) {
                    if (store.exists("session_${sid}_page_0")) {
                        record(failures, "non-paged scope $scope wrote page_0 file")
                    }
                } else if (raw.size >= 160 && !store.exists("session_${sid}_page_0")) {
                    record(failures, "expected page_0 for scope=$scope count=$count")
                }
            }

            // 200 rounds of corrupted transcript persistence
            repeat(200) { i ->
                when (rnd.nextInt(5)) {
                    0, 1 -> {
                        val sid = repo.createSession(SessionScope.MAIN, greeting = "g").id
                        val lines = listOf(
                            ChatLine(role = ChatRole.USER, text = "u_$i"),
                            ChatLine(role = ChatRole.ASSISTANT, text = "a_$i")
                        )
                        val crafted = listOf(-2, Int.MIN_VALUE, Int.MAX_VALUE, -100_000, -1_000_000)
                            .let { it[rnd.nextInt(it.size)] }
                        store.write(
                            "session_$sid",
                            SessionTranscript.serializer(),
                            SessionTranscript(sid, SessionScope.MAIN, lines, earlierPages = 0, earlierMessages = crafted)
                        )
                        val recent = repo.loadLines(sid, recentOnly = true)
                        if (recent.size != lines.size) {
                            record(failures, "recentOnly load of crafted transcript returned ${recent.size} lines")
                        }
                        val saveOk = runCatching { repo.saveLines(sid, SessionScope.MAIN, lines) }.getOrDefault(false)
                        val meta = repo.getMeta(sid)
                        if (!saveOk) {
                            record(failures, "saveLines returned false for crafted earlierMessages=$crafted")
                        }
                        if (meta != null && meta.messageCount < 0) {
                            record(failures, "DEFECT corrupted earlierMessages=$crafted produced negative messageCount=${meta.messageCount}")
                        }
                        repo.deleteSession(sid)
                    }
                    2, 3 -> {
                        val sid = repo.createSession(SessionScope.MAIN, greeting = "g").id
                        val lines = listOf(ChatLine(role = ChatRole.USER, text = "u_$i"))
                        val mode = rnd.nextInt(3)
                        val crafted = when (mode) {
                            0 -> SessionTranscript("wrong-$sid", SessionScope.MAIN, lines)
                            1 -> SessionTranscript(sid, SessionScope.WORLD, lines)
                            else -> SessionTranscript(
                                sid, SessionScope.MAIN, lines,
                                earlierPages = if (rnd.nextBoolean()) -1 else 100_001
                            )
                        }
                        store.write("session_$sid", SessionTranscript.serializer(), crafted)
                        val loaded = repo.loadLines(sid)
                        if (loaded.isNotEmpty()) {
                            record(failures, "mismatched transcript was loaded (mode=$mode): ${loaded.size} lines")
                        }
                        val saveOk = repo.saveLines(sid, SessionScope.MAIN, lines)
                        if (saveOk) {
                            record(failures, "DEFECT mismatched transcript was overwritten by saveLines (mode=$mode)")
                        }
                        val after = store.read("session_$sid", SessionTranscript.serializer())
                        if (after != crafted) {
                            record(failures, "mismatched transcript content changed after rejected save (mode=$mode)")
                        }
                        repo.deleteSession(sid)
                    }
                    else -> {
                        val sid = repo.createSession(SessionScope.MAIN, greeting = "g").id
                        val raw = buildLines(200)
                        val expectedFull = expectedAfterLoad(raw)
                        repo.saveLines(sid, SessionScope.MAIN, raw)
                        store.write(
                            "session_${sid}_page_0",
                            SessionTranscript.serializer(),
                            SessionTranscript(sid, SessionScope.MAIN, listOf(ChatLine(role = ChatRole.USER, text = "damaged")))
                        )
                        val loadedRes = runCatching { repo.loadLines(sid) }
                        if (loadedRes.isFailure) {
                            val e = loadedRes.exceptionOrNull()!!
                            record(failures, "loadLines threw on damaged page: ${e::class.simpleName}: ${e.message}")
                        } else {
                            val loaded = loadedRes.getOrThrow()
                            val expectedTail = expectedFull.takeLast(120)
                            if (loaded != expectedTail) {
                                record(failures, "damaged early page fallback mismatch expected=${expectedTail.size} actual=${loaded.size}")
                            }
                        }
                        repo.deleteSession(sid)
                    }
                }
            }

            assertNoFailures("TranscriptPages paging/corrupted persistence", failures)
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 3. SessionRepository state machine, search and extreme limits
    // ---------------------------------------------------------------------

    @Test
    fun fuzzSessionRepositoryStateMachineSearchAndExtremeLimits() {
        val dir = Files.createTempDirectory("fuzz_t35_repo").toFile()
        try {
            val repo = SessionRepository(JsonStore(dir))
            val rnd = Random(0x3503)
            val failures = mutableListOf<String>()
            val scopes = SessionScope.entries
            val intSpecials = intArrayOf(0, 1, -1, 64, Int.MIN_VALUE, Int.MAX_VALUE, 160, 999)

            fun checkInvariants(tag: String) {
                val index = repo.index.value
                val ids = index.sessions.map { it.id }
                if (ids.size != ids.toSet().size) {
                    record(failures, "$tag duplicate session ids in index")
                }
                for ((owner, id) in index.activeByCard) {
                    val meta = index.sessions.singleOrNull { it.id == id }
                    if (meta?.scope != SessionScope.CARD || meta.cardId != owner) {
                        record(failures, "$tag activeByCard[$owner]=$id has invalid ownership")
                    }
                }
                for ((scope, id) in index.activeByScope) {
                    val meta = index.sessions.firstOrNull { it.id == id }
                    if (meta == null || meta.scope != scope) {
                        record(failures, "$tag activeByScope[$scope]=$id has invalid meta scope=${meta?.scope}")
                    }
                }
                for (scope in scopes) {
                    val list = repo.sessionsFor(scope, card(scope))
                    if (list.any { it.scope != scope }) {
                        record(failures, "$tag sessionsFor($scope) leaked another scope")
                    }
                    for (j in 0 until list.size - 1) {
                        val a = list[j]
                        val b = list[j + 1]
                        if (!a.pinned && b.pinned) {
                            record(failures, "$tag sort violated pinned order")
                        }
                        if (a.pinned == b.pinned && a.updatedAt < b.updatedAt) {
                            record(failures, "$tag sort violated updatedAt order")
                        }
                    }
                }
            }

            val seed = repo.createSession(SessionScope.MAIN, greeting = "seed")
            repo.saveLines(
                seed.id, SessionScope.MAIN,
                listOf(ChatLine(role = ChatRole.USER, text = "seed question"), ChatLine(role = ChatRole.ASSISTANT, text = "seed answer"))
            )

            // 300 rounds of mixed repository operations
            repeat(300) { i ->
                val scope = scopes[rnd.nextInt(scopes.size)]
                when (rnd.nextInt(9)) {
                    0 -> {
                        val title = if (rnd.nextInt(4) == 0) randomWeird(rnd, 8) else "t_$i"
                        val greeting = if (rnd.nextInt(3) == 0) randomWeird(rnd, 8) else "hello_$i"
                        val created = runCatching { repo.createSession(scope, title = title, greeting = greeting, cardId = card(scope)) }
                        if (created.isFailure) {
                            val e = created.exceptionOrNull()!!
                            record(failures, "createSession threw ${e::class.simpleName}: ${e.message}")
                        } else if (repo.getMeta(created.getOrThrow().id) == null) {
                            record(failures, "createSession returned meta not present in index")
                        }
                    }
                    1 -> {
                        val ensured = runCatching { repo.ensureActiveSession(scope, randomWeird(rnd, 8), card(scope)) }
                        if (ensured.isFailure) {
                            val e = ensured.exceptionOrNull()!!
                            record(failures, "ensureActiveSession threw ${e::class.simpleName}: ${e.message}")
                        } else {
                            val meta = ensured.getOrThrow()
                            if (meta.scope != scope) record(failures, "ensureActiveSession returned wrong scope ${meta.scope} != $scope")
                            if (repo.activeSessionId(scope, card(scope)) != meta.id) record(failures, "ensureActiveSession did not activate returned id")
                        }
                    }
                    2 -> {
                        val all = repo.index.value.sessions
                        if (all.isNotEmpty()) {
                            val meta = all[rnd.nextInt(all.size)]
                            val before = repo.activeSessionId(meta.scope, meta.cardId)
                            val targetScope = if (rnd.nextInt(4) == 0) scopes[rnd.nextInt(scopes.size)] else meta.scope
                            val selected = repo.selectSession(targetScope, meta.id, card(targetScope))
                            if (targetScope == meta.scope) {
                                if (selected == null) record(failures, "selectSession failed for valid same-scope id")
                                if (repo.activeSessionId(meta.scope, meta.cardId) != meta.id) record(failures, "selectSession did not update active")
                            } else {
                                if (selected != null) record(failures, "selectSession accepted foreign scope")
                                if (repo.activeSessionId(meta.scope, meta.cardId) != before) record(failures, "invalid selectSession changed active")
                            }
                        }
                    }
                    3 -> {
                        val all = repo.index.value.sessions
                        if (all.isNotEmpty()) {
                            val meta = all[rnd.nextInt(all.size)]
                            val lines = List(rnd.nextInt(1, 5)) { idx ->
                                ChatLine(
                                    role = if (rnd.nextBoolean()) ChatRole.USER else ChatRole.ASSISTANT,
                                    text = if (rnd.nextInt(4) == 0) randomWeird(rnd, 6, safe = true) else "m_${i}_$idx",
                                    kind = if (rnd.nextInt(5) == 0) ChatLineKind.NOTICE else ChatLineKind.TEXT,
                                    streaming = rnd.nextInt(6) == 0,
                                    thinking = rnd.nextInt(6) == 0
                                )
                            }
                            val targetScope = if (rnd.nextInt(4) == 0) scopes[rnd.nextInt(scopes.size)] else meta.scope
                            val ok = runCatching { repo.saveLines(meta.id, targetScope, lines) }
                            if (ok.isFailure) {
                                val e = ok.exceptionOrNull()!!
                                record(failures, "saveLines threw ${e::class.simpleName}: ${e.message}")
                            } else if (targetScope != meta.scope) {
                                if (ok.getOrThrow()) record(failures, "saveLines accepted wrong scope")
                            } else if (!ok.getOrThrow()) {
                                record(failures, "saveLines failed for existing session")
                            } else {
                                val after = repo.getMeta(meta.id)
                                val expectedCount = lines.count { it.kind == ChatLineKind.TEXT && it.text.isNotBlank() }
                                if (after == null || after.messageCount != expectedCount) {
                                    record(failures, "saveLines messageCount mismatch expected=$expectedCount actual=${after?.messageCount}")
                                }
                            }
                        }
                    }
                    4 -> {
                        val all = repo.index.value.sessions
                        if (all.isNotEmpty()) {
                            val meta = all[rnd.nextInt(all.size)]
                            val title = randomWeird(rnd, 10)
                            val manual = rnd.nextBoolean()
                            val ok = runCatching { repo.renameSession(meta.id, title, manual) }
                            if (ok.isFailure) {
                                val e = ok.exceptionOrNull()!!
                                record(failures, "renameSession threw ${e::class.simpleName}: ${e.message}")
                            } else if (title.trim().isEmpty() && ok.getOrThrow()) {
                                record(failures, "renameSession accepted blank title")
                            }
                        }
                    }
                    5 -> {
                        val all = repo.index.value.sessions
                        if (all.isNotEmpty()) {
                            val meta = all[rnd.nextInt(all.size)]
                            val before = meta.pinned
                            repo.togglePin(meta.id)
                            val after = repo.getMeta(meta.id)?.pinned
                            if (after != !before) record(failures, "togglePin did not invert pinned")
                        }
                    }
                    6 -> {
                        val all = repo.index.value.sessions
                        if (all.isNotEmpty()) {
                            val meta = all[rnd.nextInt(all.size)]
                            val next = runCatching { repo.deleteSession(meta.id, fallbackGreeting = "fallback_$i") }
                            if (next.isFailure) {
                                val e = next.exceptionOrNull()!!
                                record(failures, "deleteSession threw ${e::class.simpleName}: ${e.message}")
                            } else if (repo.getMeta(meta.id) != null) {
                                record(failures, "deleteSession did not remove id")
                            }
                        } else {
                            val next = repo.deleteSession("missing_$i")
                            if (next != null) record(failures, "deleteSession returned meta for missing id")
                        }
                    }
                    7 -> {
                        val query = when {
                            i % 20 == 0 -> "a".repeat(5000)
                            rnd.nextInt(3) == 0 -> randomWeird(rnd, 8, safe = true)
                            else -> ""
                        }
                        val res = runCatching { repo.search(scope, query, card(scope)) }
                        if (res.isFailure) {
                            val e = res.exceptionOrNull()!!
                            record(failures, "search threw ${e::class.simpleName}: ${e.message}")
                        } else {
                            val items = res.getOrThrow()
                            if (items.any { it.scope != scope }) record(failures, "search leaked another scope")
                            if (items.map { it.id }.size != items.map { it.id }.toSet().size) {
                                record(failures, "search returned duplicate ids")
                            }
                            if (query.trim().isEmpty() && items != repo.sessionsFor(scope, card(scope))) {
                                record(failures, "blank search did not equal sessionsFor(scope)")
                            }
                            val scopedIds = repo.sessionsFor(scope, card(scope)).map { it.id }.toSet()
                            if (items.any { it.id !in scopedIds }) record(failures, "search returned unknown id")
                        }
                    }
                    else -> {
                        if (rnd.nextInt(2) == 0) {
                            val id = if (rnd.nextInt(3) == 0) "missing_" + randomWeird(rnd, 5) else (repo.index.value.sessions.randomOrNull(rnd)?.id ?: "missing")
                            val res = runCatching { repo.loadLines(id) }
                            if (res.isFailure) {
                                val e = res.exceptionOrNull()!!
                                record(failures, "loadLines threw ${e::class.simpleName}: ${e.message}")
                            }
                        } else {
                            val allowed = scopes.filter { rnd.nextBoolean() }.map { it.name }.toSet()
                            val after = longArrayOf(Long.MIN_VALUE, 0L, Long.MAX_VALUE, System.currentTimeMillis())[rnd.nextInt(4)]
                            val res = runCatching {
                                repo.recentSnippetsAcrossScopes(
                                    limitSessions = rnd.nextInt(0, 8),
                                    maxTurns = rnd.nextInt(0, 7),
                                    allowed = allowed,
                                    after = after
                                )
                            }
                            if (res.isFailure) {
                                val e = res.exceptionOrNull()!!
                                record(failures, "recentSnippetsAcrossScopes(valid params) threw ${e::class.simpleName}: ${e.message}")
                            } else {
                                val snippets = res.getOrThrow()
                                for (s in snippets) {
                                    if (s.scope in setOf(SessionScope.WHALE, SessionScope.CARD) || s.scope.name !in allowed) {
                                        record(failures, "snippet leaked disallowed scope ${s.scope}")
                                    }
                                    if (s.createdAt <= after) record(failures, "snippet createdAt did not satisfy after filter")
                                    if (s.text.length > 160) record(failures, "snippet exceeded 160 chars")
                                    if ('\n' in s.text) record(failures, "snippet kept raw newline")
                                }
                            }
                        }
                    }
                }
                checkInvariants("round=$i")
                val sessions = repo.index.value.sessions
                if (sessions.size > 30) {
                    val candidates = sessions.filter { it.id != repo.activeSessionId(it.scope, it.cardId) }
                    val victim = if (candidates.isEmpty()) sessions.first() else candidates[rnd.nextInt(candidates.size)]
                    repo.deleteSession(victim.id, "cap_$i")
                }
            }
            assertNoFailures("SessionRepository state machine/search", failures)

            // Ensure at least one candidate with messageCount > 0 exists for maxTurns path
            val maintain = repo.createSession(SessionScope.MAIN, greeting = "hi")
            repo.saveLines(maintain.id, SessionScope.MAIN, listOf(ChatLine(role = ChatRole.USER, text = "maintain question")))

            // 200 rounds of extreme negative limits (DEFECT EXPOSURE expected)
            val limitFailures = mutableListOf<String>()
            repeat(200) { i ->
                val (limit, turns) = if (i % 2 == 0) {
                    -rnd.nextInt(1, 100_000) to rnd.nextInt(0, 6)
                } else {
                    rnd.nextInt(0, 6) to -rnd.nextInt(1, 100_000)
                }
                val res = runCatching {
                    repo.recentSnippetsAcrossScopes(
                        limitSessions = limit,
                        maxTurns = turns,
                        allowed = setOf("MAIN", "WORLD", "NOTEBOOK", "GALLERY"),
                        after = -1L
                    )
                }
                val exc = res.exceptionOrNull()
                if (exc != null) {
                    record(
                        limitFailures,
                        "DEFECT recentSnippetsAcrossScopes(limitSessions=$limit, maxTurns=$turns) threw " +
                            "${exc::class.simpleName}: ${exc.message}"
                    )
                }
            }
            assertNoFailures("recentSnippetsAcrossScopes extreme limits", limitFailures)
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 4. ScopedConversationEngine cross-scope isolation + invalid switch
    // ---------------------------------------------------------------------

    @Test
    fun fuzzScopedConversationEngineCrossScopeAndInvalidSwitch() = runTest {
        val rnd = Random(0x3504)
        val crossFailures = mutableListOf<String>()
        val switchFailures = mutableListOf<String>()

        // Phase A: GALLERY engine mutating MAIN sessions (DEFECT EXPOSURE expected)
        val dir1 = Files.createTempDirectory("fuzz_t35_cross").toFile()
        try {
            val store = JsonStore(dir1)
            val repo = SessionRepository(store)
            val mainA = repo.createSession(SessionScope.MAIN, title = "mainA", greeting = "A")
            val mainB = repo.createSession(SessionScope.MAIN, title = "mainB", greeting = "B")
            repo.createSession(SessionScope.WORLD, title = "world", greeting = "W")
            val gallery = repo.createSession(SessionScope.GALLERY, title = "gallery", greeting = "G")
            val router = BrainRouter(
                ScriptedProvider(BrainMode.CLOUD, true) { listOf(BrainChunk.Token("ok"), BrainChunk.Done) },
                ScriptedProvider(BrainMode.MIMIC, true) { listOf(BrainChunk.Done) }
            )
            val memory = MemoryStore(store)
            val engine = ScopedConversationEngine(
                scope = SessionScope.GALLERY,
                defaultGreeting = "gallery-greet",
                systemPrompt = "sys",
                purpose = BrainPurpose.CHAT,
                router = router,
                memory = memory,
                sessions = repo,
                titleGenerator = SessionTitleGenerator(router, repo),
                coroutineScope = this
            )
            if (engine.activeSessionId.value != gallery.id) {
                record(crossFailures, "gallery engine did not initialize on gallery session")
            }

            repeat(200) { i ->
                val beforeTitle = repo.getMeta(mainA.id)?.title
                val title = "hack_${i}_" + randomWithCorpus(rnd, i, 10)
                engine.renameSession(mainA.id, title)
                val afterTitle = repo.getMeta(mainA.id)?.title
                if (afterTitle != beforeTitle) {
                    record(
                        crossFailures,
                        "DEFECT GALLERY engine renameSession mutated MAIN session title (round=$i, " +
                            "${describe(beforeTitle.orEmpty())} -> ${describe(afterTitle.orEmpty())})"
                    )
                }
                if (i % 10 == 0) {
                    val beforePin = repo.getMeta(mainA.id)?.pinned
                    engine.togglePinSession(mainA.id)
                    if (repo.getMeta(mainA.id)?.pinned != beforePin) {
                        record(crossFailures, "DEFECT GALLERY engine togglePinSession mutated MAIN session pin (round=$i)")
                    }
                }
            }

            val activeBeforeDelete = engine.activeSessionId.value
            engine.deleteSession(mainA.id)
            if (repo.getMeta(mainA.id) == null) {
                record(crossFailures, "DEFECT GALLERY engine deleteSession deleted MAIN session ${mainA.id}")
            }
            val hijacked = engine.activeSessionId.value
            if (hijacked != activeBeforeDelete) {
                val hijackedScope = repo.getMeta(hijacked)?.scope
                record(
                    crossFailures,
                    "DEFECT GALLERY engine activeSessionId hijacked to $hijacked scope=$hijackedScope after foreign delete"
                )
            }
            if (repo.getMeta(mainB.id) == null) {
                record(crossFailures, "MAIN sibling session unexpectedly removed")
            }
        } finally {
            dir1.deleteRecursively()
        }

        // Phase B: invalid switchSession must not abort an in-flight turn (DEFECT EXPOSURE expected)
        val dir2 = Files.createTempDirectory("fuzz_t35_switch").toFile()
        try {
            val store = JsonStore(dir2)
            val repo = SessionRepository(store)
            val router = BrainRouter(
                ScriptedProvider(BrainMode.CLOUD, true) { listOf(BrainChunk.Token("ok"), BrainChunk.Done) },
                ScriptedProvider(BrainMode.MIMIC, true) { listOf(BrainChunk.Done) }
            )
            val memory = MemoryStore(store)
            val engine = ScopedConversationEngine(
                scope = SessionScope.MAIN,
                defaultGreeting = "hello",
                systemPrompt = "sys",
                purpose = BrainPurpose.CHAT,
                router = router,
                memory = memory,
                sessions = repo,
                titleGenerator = SessionTitleGenerator(router, repo),
                coroutineScope = this
            )
            val activeId = engine.activeSessionId.value
            val badIds = listOf("", "missing", "../etc/passwd", "\u0000", "not-a-session", "temporary-bad", "a".repeat(300))

            repeat(200) { i ->
                val input = "m_${i}_" + randomWeird(rnd, 12)
                val sent = engine.send(input)
                if (!sent) {
                    record(switchFailures, "send returned false for nonblank input at round=$i")
                    return@repeat
                }
                if (!engine.busy.value) {
                    record(switchFailures, "send did not set busy=true synchronously at round=$i")
                }
                val badId = badIds[i % badIds.size] + "_$i"
                engine.switchSession(badId)
                if (engine.activeSessionId.value != activeId) {
                    record(switchFailures, "invalid switchSession changed active session at round=$i")
                }
                if (!engine.busy.value) {
                    record(
                        switchFailures,
                        "DEFECT switchSession(invalid id=$badId) aborted in-flight turn: busy became false at round=$i"
                    )
                }
                testScheduler.advanceUntilIdle()
                if (engine.busy.value) {
                    record(switchFailures, "busy remained true after advanceUntilIdle at round=$i")
                }
                engine.stop()
                testScheduler.advanceUntilIdle()
            }
        } finally {
            dir2.deleteRecursively()
        }

        val combined = mutableListOf<String>()
        if (crossFailures.isNotEmpty()) {
            combined += "--- cross-scope isolation ---"
            combined += crossFailures
        }
        if (switchFailures.isNotEmpty()) {
            combined += "--- invalid switchSession ---"
            combined += switchFailures
        }
        assertNoFailures("ScopedConversationEngine cross-scope/switch", combined)
    }

    // ---------------------------------------------------------------------
    // 5. ScopedConversationEngine send/appendLocal roundtrip fuzz
    // ---------------------------------------------------------------------

    @Test
    fun fuzzScopedConversationEngineSendAndAppendRoundTrip() = runTest {
        val dir = Files.createTempDirectory("fuzz_t35_send").toFile()
        try {
            val store = JsonStore(dir)
            val repo = SessionRepository(store)
            val memory = MemoryStore(store)
            var scenario = 0
            var tokenText = ""
            val cloud = ScriptedProvider(BrainMode.CLOUD, true) {
                when (scenario) {
                    0 -> listOf(BrainChunk.Token(tokenText), BrainChunk.Done)
                    1 -> listOf(BrainChunk.Token(tokenText))
                    2 -> listOf(BrainChunk.Error("E:$tokenText"), BrainChunk.Done)
                    3 -> listOf(BrainChunk.Done)
                    else -> listOf(BrainChunk.Token("<mood:calm>$tokenText"), BrainChunk.Done)
                }
            }
            val router = BrainRouter(
                cloud,
                ScriptedProvider(BrainMode.MIMIC, true) { listOf(BrainChunk.Done) }
            )
            val engine = ScopedConversationEngine(
                scope = SessionScope.MAIN,
                defaultGreeting = "greeting",
                systemPrompt = "system",
                purpose = BrainPurpose.CHAT,
                router = router,
                memory = memory,
                sessions = repo,
                titleGenerator = SessionTitleGenerator(router, repo),
                coroutineScope = this
            )
            val rnd = Random(0x3505)
            val failures = mutableListOf<String>()
            val activeId = engine.activeSessionId.value

            // 250 rounds of send with success/error/incomplete/token-mutation/attachment scenarios
            repeat(250) { i ->
                if (i % 20 == 0) {
                    val blank = listOf("", " ", "\n\t", "   \r\n  ")[rnd.nextInt(4)]
                    val before = engine.lines.value
                    val sent = engine.send(blank)
                    if (sent) record(failures, "send accepted blank input ${describe(blank)} at round=$i")
                    if (engine.lines.value != before) record(failures, "blank send mutated lines at round=$i")
                    return@repeat
                }
                scenario = rnd.nextInt(5)
                tokenText = "T:" + randomWeird(rnd, 14)
                val attachments = if (rnd.nextInt(10) == 0) {
                    List(rnd.nextInt(1, 4)) {
                        ImageAttachment(
                            mimeType = listOf("image/jpeg", "image/png", "image/💥", "", "\u0000")[rnd.nextInt(5)],
                            base64Data = if (rnd.nextBoolean()) randomWeird(rnd, 6) else "a".repeat(rnd.nextInt(0, 80))
                        )
                    }
                } else {
                    emptyList()
                }
                val raw = "m_${i}_" + randomWeird(rnd, 14)
                val extra = if (rnd.nextInt(5) == 0) randomWeird(rnd, 6) else ""
                val sent = runCatching { engine.send(raw, extraSystemContext = extra, attachments = attachments) }
                if (sent.isFailure) {
                    val e = sent.exceptionOrNull()!!
                    record(failures, "send threw ${e::class.simpleName}: ${e.message} at round=$i")
                    return@repeat
                }
                if (!sent.getOrThrow()) {
                    record(failures, "send returned false for nonblank input at round=$i")
                    return@repeat
                }
                testScheduler.advanceUntilIdle()
                val lines = engine.lines.value
                if (engine.busy.value) record(failures, "busy stuck true after send at round=$i")
                if (engine.activeSessionId.value != activeId) record(failures, "send changed active session at round=$i")
                if (lines.size > 80) record(failures, "lines exceeded 80 (${lines.size}) at round=$i")
                if (lines.any { it.streaming || it.thinking }) {
                    record(failures, "send left streaming/thinking line at round=$i")
                }
                val last = lines.lastOrNull()
                if (last == null || last.role != ChatRole.ASSISTANT || last.kind != ChatLineKind.TEXT) {
                    record(failures, "send did not append assistant text reply at round=$i")
                    return@repeat
                }
                val expectedSuccess = attachments.isEmpty() && (scenario == 0 || scenario == 4)
                if (expectedSuccess) {
                    val expectedDisplay = MoodTagParser.stripAll(
                        if (scenario == 4) "<mood:calm>$tokenText" else tokenText
                    ).second
                    if (last.text != expectedDisplay) {
                        record(
                            failures,
                            "success display mismatch round=$i expected=${describe(expectedDisplay)} actual=${describe(last.text)}"
                        )
                    }
                    if (last.tags.isNotEmpty()) {
                        record(failures, "success reply kept tags=${last.tags} at round=$i")
                    }
                } else {
                    if (last.tags["error"] != "1") record(failures, "error branch missing error=1 tag at round=$i")
                    if (last.text.isBlank()) record(failures, "error branch saved blank text at round=$i")
                }
                val loaded = repo.loadLines(activeId)
                if (loaded.size != lines.size) {
                    record(failures, "saved line count mismatch round=$i engine=${lines.size} loaded=${loaded.size}")
                }
                if (loaded.lastOrNull()?.id != last.id) {
                    record(failures, "saved last line id mismatch at round=$i")
                }
                if (expectedSuccess && !hasUnpairedSurrogate(last.text) && loaded.lastOrNull()?.text != last.text) {
                    record(
                        failures,
                        "saved success reply changed on load round=$i expected=${describe(last.text)} actual=${describe(loaded.lastOrNull()?.text.orEmpty())}"
                    )
                }
            }

            // 200 rounds of appendLocal with malformed user/response values
            repeat(200) { i ->
                val user = randomWeird(rnd, 12)
                val response = randomWeird(rnd, 12)
                val showResults = rnd.nextBoolean()
                val res = runCatching { engine.appendLocal(activeId, user, response, showResults) }
                if (res.isFailure) {
                    val e = res.exceptionOrNull()!!
                    record(failures, "appendLocal threw ${e::class.simpleName}: ${e.message} at round=$i")
                    return@repeat
                }
                testScheduler.advanceUntilIdle()
                val lines = engine.lines.value
                if (engine.busy.value) record(failures, "appendLocal left busy=true at round=$i")
                if (lines.size > 80) record(failures, "appendLocal lines exceeded 80 (${lines.size}) at round=$i")
                if (lines.size < 2) {
                    record(failures, "appendLocal did not add two lines at round=$i")
                    return@repeat
                }
                val u = lines[lines.size - 2]
                val a = lines.last()
                val expectedUserTags = mapOf("localOnly" to "true", "galleryView" to if (showResults) "grid" else "chat")
                val expectedAssistantTags = mapOf("localOnly" to "true")
                if (u.role != ChatRole.USER || u.text != user || u.tags != expectedUserTags) {
                    record(failures, "appendLocal user line mismatch at round=$i")
                }
                if (a.role != ChatRole.ASSISTANT || a.text != response || a.tags != expectedAssistantTags) {
                    record(failures, "appendLocal assistant line mismatch at round=$i")
                }
            }

            assertNoFailures("ScopedConversationEngine send/append roundtrip", failures)
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 6. WhaleTurns filtering invariants + duplicate id fuzz
    // ---------------------------------------------------------------------

    @Test
    fun fuzzWhaleTurnsFilteringAndDuplicateIdCollisions() {
        val rnd = Random(0x3506)
        val failures = mutableListOf<String>()
        val roles = ChatRole.entries
        val idPool = listOf("id0", "id1", "id2", "id3")

        repeat(300) { round ->
            val size = rnd.nextInt(0, 14)
            val useDuplicatePool = round % 2 == 0 || rnd.nextInt(3) == 0
            val lines = List(size) { idx ->
                val id = if (useDuplicatePool) idPool[rnd.nextInt(idPool.size)] else "u_${round}_$idx"
                val tags = if (rnd.nextInt(4) == 0) mapOf("persona" to HomePersona.WHALE.name) else {
                    if (rnd.nextInt(5) == 0) mapOf("persona" to HomePersona.DEFAULT.name) else emptyMap()
                }
                ChatLine(
                    id = id,
                    role = if (rnd.nextInt(5) == 0) ChatRole.ASSISTANT else roles[rnd.nextInt(roles.size)],
                    text = randomWeird(rnd, 6, safe = true),
                    tags = tags
                )
            }
            val input = if (round == 0) {
                listOf(
                    ChatLine(id = "u", role = ChatRole.USER, text = "q"),
                    ChatLine(id = "w", role = ChatRole.ASSISTANT, text = "whale", tags = mapOf("persona" to HomePersona.WHALE.name)),
                    ChatLine(id = "u", role = ChatRole.ASSISTANT, text = "keep-me")
                )
            } else {
                lines
            }
            val hasWhale = input.any { it.tags["persona"] == HomePersona.WHALE.name }
            val result = runCatching { input.withoutWhaleTurns() }
            if (result.isFailure) {
                val e = result.exceptionOrNull()!!
                record(failures, "withoutWhaleTurns threw ${e::class.simpleName}: ${e.message} at round=$round")
                return@repeat
            }
            val out = result.getOrThrow()
            if (!hasWhale && out !== input) {
                record(failures, "withoutWhaleTurns copied list despite no whale line at round=$round")
            }
            if (out.any { it.tags["persona"] == HomePersona.WHALE.name }) {
                record(failures, "withoutWhaleTurns leaked whale line at round=$round")
            }
            // Subsequence by identity + which input indices survived
            val retained = BooleanArray(input.size)
            var cursor = 0
            var subsequenceOk = true
            for (line in out) {
                var found = false
                while (cursor < input.size) {
                    if (input[cursor] === line) {
                        retained[cursor] = true
                        cursor++
                        found = true
                        break
                    }
                    cursor++
                }
                if (!found) {
                    subsequenceOk = false
                    break
                }
            }
            if (!subsequenceOk) {
                record(failures, "withoutWhaleTurns output is not an ordered subsequence at round=$round")
            } else {
                for (idx in input.indices) {
                    if (!retained[idx]) {
                        val line = input[idx]
                        if (line.tags["persona"] != HomePersona.WHALE.name && line.role != ChatRole.USER) {
                            record(
                                failures,
                                "DEFECT withoutWhaleTurns removed non-whale/non-user line due to id collision: " +
                                    "id=${line.id} role=${line.role} text=${describe(line.text)} at round=$round"
                            )
                        }
                    }
                }
            }
            // When ids are unique, expected filtering is exactly the implementation's contract.
            if (input.map { it.id }.toSet().size == input.size) {
                val excluded = mutableSetOf<String>()
                var userId: String? = null
                for (line in input) {
                    if (line.role == ChatRole.USER) userId = line.id
                    if (line.tags["persona"] == HomePersona.WHALE.name) {
                        excluded.add(line.id)
                        userId?.let(excluded::add)
                    }
                }
                val expected = input.filterNot { it.id in excluded }
                if (out != expected) {
                    record(
                        failures,
                        "unique-id whale filtering mismatch round=$round expected=${expected.size} actual=${out.size}"
                    )
                }
            }
        }

        // historyScope mapping invariant (3 rounds x samples)
        repeat(3) {
            assertEquals(SessionScope.WHALE, HomePersona.WHALE.historyScope)
            assertEquals(SessionScope.MAIN, HomePersona.DEFAULT.historyScope)
            assertEquals(SessionScope.MAIN, HomePersona.NATIVE.historyScope)
        }
        assertNoFailures("WhaleTurns filtering", failures)
    }

    // ---------------------------------------------------------------------
    // 7. LiveArchive malformed refs, path validation, corrupted bytes
    // ---------------------------------------------------------------------

    @Test
    fun fuzzLiveArchiveMalformedRefsBytesAndPathValidation() {
        val dir = Files.createTempDirectory("fuzz_t35_live").toFile()
        val archiveDir = File(dir, "archive").apply { mkdirs() }
        val aesKey = KeyGenerator.getInstance("AES").apply { init(128) }.generateKey()
        val cipher = HistoryCipher { aesKey }
        val archiveJob = Job()
        val archiveScope = CoroutineScope(archiveJob)
        val archive = LiveArchive(
            folder = archiveDir,
            cipher = cipher,
            scope = archiveScope,
            space = { Long.MAX_VALUE },
            allowed = { true }
        )
        try {
            val rnd = Random(0x3507)
            val failures = mutableListOf<String>()
            val validSession = UUID.randomUUID().toString()
            val validKey = "1700000000000_${UUID.randomUUID()}"

            // 250 rounds of LiveMediaRef.time on malformed keys (DEFECT EXPOSURE expected)
            val badKeys = listOf(
                "", "_", "abc_$validSession", "-1_$validSession",
                "9999999999999999999_$validSession", " 1700000000000_$validSession",
                "\u0000_$validSession", "１２３_$validSession", "1700000000000",
                "1700000000000_", "1700000000000_zz", "\u202E1700000000000_$validSession"
            )
            val keyCorpus = badKeys + listOf(validKey)
            repeat(250) { i ->
                val key = if (i < keyCorpus.size) keyCorpus[i] else buildString {
                    when (rnd.nextInt(5)) {
                        0 -> append(rnd.nextLong())
                        1 -> append("a".repeat(rnd.nextInt(0, 25)))
                        2 -> append(rnd.nextLong())
                        3 -> append("9".repeat(rnd.nextInt(1, 25)))
                        else -> append(randomWeird(rnd, 6))
                    }
                    if (rnd.nextBoolean()) append('_')
                    append(if (rnd.nextBoolean()) validSession else randomWeird(rnd, 4))
                }
                val ref = LiveMediaRef(validSession, key)
                val res = runCatching { ref.time }
                val exc = res.exceptionOrNull()
                if (exc != null) {
                    record(
                        failures,
                        "DEFECT LiveMediaRef.time threw ${exc::class.simpleName}: ${exc.message} for key=${describe(key)}"
                    )
                }
            }

            // 200 rounds of malformed id path-validation checks
            val sentinelDir = File(archiveDir, validSession).apply { mkdirs() }
            val sentinelFile = File(sentinelDir, validKey).apply { writeText("keep") }
            val badIds = listOf(
                "", "../$validSession", "..\\..\\x", validSession.uppercase(),
                validSession.replace("-", ""), "$validSession ", " $validSession",
                "$validSession/..", "{$validSession}", "0".repeat(36), "\u0000$validSession"
            )
            repeat(200) { i ->
                val badId = if (i < badIds.size) badIds[i] else randomWeird(rnd, 8)
                if (archive.recording(badId) != null) {
                    record(failures, "recording accepted malformed id=${describe(badId)}")
                }
                if (archive.clear(badId)) {
                    record(failures, "clear accepted malformed id=${describe(badId)}")
                }
            }
            if (!sentinelFile.exists()) record(failures, "malformed clear deleted sentinel file")
            if (!archive.clear(validSession)) record(failures, "valid clear(validSession) returned false")
            if (sentinelDir.exists() || sentinelFile.exists()) record(failures, "valid clear did not delete session directory")

            // 200 rounds of random/corrupted encrypted bytes
            val session2 = UUID.randomUUID().toString()
            val key2 = "1700000000001_${UUID.randomUUID()}"
            val targetDir = File(archiveDir, session2).apply { mkdirs() }
            val targetFile = File(targetDir, key2)
            val ref2 = LiveMediaRef(session2, key2)
            repeat(200) { i ->
                val len = when (rnd.nextInt(6)) {
                    0 -> 0
                    1 -> 1
                    2 -> rnd.nextInt(2, 16)
                    3 -> rnd.nextInt(16, 128)
                    4 -> rnd.nextInt(128, 2048)
                    else -> 16
                }
                val bytes = ByteArray(len)
                rnd.nextBytes(bytes)
                targetFile.writeBytes(bytes)
                val res = runCatching { archive.read(ref2) }
                if (res.isFailure) {
                    val e = res.exceptionOrNull()!!
                    record(failures, "read threw ${e::class.simpleName}: ${e.message} on random bytes len=$len")
                } else if (res.getOrNull() != null) {
                    record(failures, "read accepted corrupted bytes len=$len")
                }
                if (archive.problem.value != ArchiveProblem.READ) {
                    record(failures, "read corruption did not set READ problem (len=$len, problem=${archive.problem.value})")
                }
            }

            // Positive roundtrip of the documented sealed payload format
            val session3 = UUID.randomUUID().toString()
            val key3 = "1700000000002_${UUID.randomUUID()}"
            val payload = byteArrayOf(1, 2, 3, 4, 5)
            val rawOut = ByteArrayOutputStream()
            DataOutputStream(rawOut).use { out ->
                out.writeUTF("FRAME")
                out.writeUTF("jpeg")
                out.writeUTF("q\u0000\n")
                out.writeUTF("c😀")
                out.write(payload)
            }
            val sealed = cipher.seal("$session3/$key3", rawOut.toByteArray())
            File(archiveDir, session3).mkdirs()
            File(File(archiveDir, session3), key3).writeBytes(sealed)
            val item: LiveMediaItem? = archive.read(LiveMediaRef(session3, key3))
            if (item == null) {
                record(failures, "valid sealed LiveArchive item read returned null (problem=${archive.problem.value})")
            } else {
                if (item.kind != LiveMediaKind.FRAME || item.type != "jpeg") {
                    record(failures, "valid item decoded wrong kind/type: ${item.kind}/${item.type}")
                }
                if (item.question != "q\u0000\n" || item.caption != "c😀") {
                    record(failures, "valid item decoded wrong question/caption")
                }
                if (!item.bytes.contentEquals(payload)) record(failures, "valid item bytes corrupted")
                val encoded = item.asFrame().base64Data
                if (encoded != Base64.getEncoder().encodeToString(payload)) {
                    record(failures, "asFrame base64 mismatch")
                }
            }
            // clear(id) clears stored media and revokes writers issued before it. With the external
            // allowed authority still returning true, a fresh recording for that id remains valid.
            if (archive.recording(validSession) == null) {
                record(failures, "valid recording rejected after clear(id) despite allowed=true")
            }
            // A fresh valid id with allowed=true should also be accepted
            if (archive.recording(session3) == null) {
                record(failures, "valid lowercase UUID recording rejected")
            }
            assertNoFailures("LiveArchive fuzz", failures)
        } finally {
            archiveJob.cancel()
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 8. SessionModels serialization + corrupted index fuzz
    // ---------------------------------------------------------------------

    @Test
    fun fuzzSessionModelsCorruptedIndexAndSerializationRoundTrip() {
        val dir = Files.createTempDirectory("fuzz_t35_models").toFile()
        try {
            val rnd = Random(0x3508)
            val failures = mutableListOf<String>()
            val indexFile = File(dir, "sessions_index.json")

            val malformedCorpus = listOf(
                "", "null", "[]", "{}", "{", "}", "{\"sessions\":[{\"id\":\"x\"}]}",
                "{\"activeByScope\":{\"MAIN\":\"x\"},\"sessions\":[]}",
                "{\"sessions\":[{\"id\":\"a\",\"scope\":\"UNKNOWN\",\"title\":\"x\"}]}",
                "{\"sessions\":[{\"id\":\"a\",\"scope\":\"MAIN\",\"title\":\"x\",\"messageCount\":999999999999999999999999}]}",
                "{\"sessions\":[{\"id\":\"a\",\"scope\":\"MAIN\",\"title\":\"\u0000\"}]}",
                "{\"sessions\":[" + "[".repeat(200) + "0" + "]".repeat(200) + "]}",
                "{\"sessions\":[{\"id\":\"a\",\"scope\":\"MAIN\",\"title\":\"x\",\"createdAt\":-9223372036854775809}]}",
                "{\"sessions\":[{\"id\":\"a\",\"scope\":\"MAIN\",\"title\":\"x\",\"createdAt\":9223372036854775808,\"updatedAt\":1e309}]}",
                "```json\n{}\n```"
            )

            fun jsonFragment(): String = when (rnd.nextInt(6)) {
                0 -> "{\"id\":\"" + randomWeird(rnd, 5) + "\",\"scope\":\"MAIN\",\"title\":\"" + randomWeird(rnd, 5) + "\"}"
                1 -> "{\"id\":123,\"scope\":\"MAIN\",\"title\":null}"
                2 -> "null"
                3 -> "\"just-a-string\""
                4 -> "{\"id\":\"a\",\"scope\":\"" + randomWeird(rnd, 3) + "\",\"title\":\"t\"}"
                else -> "[" + randomWeird(rnd, 3) + "]"
            }

            // 200 rounds of malformed sessions_index.json construction
            repeat(200) { i ->
                val raw = if (i < malformedCorpus.size) malformedCorpus[i] else when (rnd.nextInt(4)) {
                    0 -> "{\"sessions\":[" + jsonFragment() + "]}"
                    1 -> "[".repeat(rnd.nextInt(0, 60)) + randomWeird(rnd, 10) + "]".repeat(rnd.nextInt(0, 20))
                    2 -> "{\"activeByScope\":{\"MAIN\":\"" + randomWeird(rnd, 5) + "\"},\"sessions\":" +
                        (if (rnd.nextBoolean()) "[]" else "null") + "}"
                    else -> randomWeird(rnd, 20)
                }
                indexFile.writeText(raw)
                val res = runCatching {
                    val repo = SessionRepository(JsonStore(dir))
                    repo.index.value.sessions.size
                    repo.sessionsFor(SessionScope.MAIN)
                    repo.activeSessionId(SessionScope.MAIN)
                }
                if (res.isFailure) {
                    val e = res.exceptionOrNull()!!
                    record(
                        failures,
                        "SessionRepository malformed index threw ${e::class.simpleName}: ${e.message} (round=$i)"
                    )
                }
            }

            // Adversarial but syntactically valid index: duplicate ids, dangling activeByScope, extreme values
            val adversarial = SessionIndex(
                activeByScope = mapOf(SessionScope.MAIN to "badactive", SessionScope.WORLD to "missing"),
                sessions = listOf(
                    SessionMeta(
                        id = "dup", scope = SessionScope.MAIN, title = "dup1", preview = "p", messageCount = Int.MIN_VALUE,
                        createdAt = Long.MIN_VALUE, updatedAt = Long.MAX_VALUE
                    ),
                    SessionMeta(
                        id = "dup", scope = SessionScope.MAIN, title = "dup2", preview = "p2", messageCount = Int.MAX_VALUE,
                        createdAt = Long.MAX_VALUE, updatedAt = Long.MIN_VALUE
                    ),
                    SessionMeta(id = "badactive", scope = SessionScope.WORLD, title = "world", updatedAt = 0L),
                    SessionMeta(id = "m2", scope = SessionScope.MAIN, title = "m2", updatedAt = 1L)
                )
            )
            indexFile.writeText(CoreJson.encodeToString(SessionIndex.serializer(), adversarial))
            val repo = SessionRepository(JsonStore(dir))
            val ids = repo.index.value.sessions.map { it.id }
            if (ids.size != ids.toSet().size) {
                record(failures, "DEFECT loadOrInitIndex accepted duplicate session ids: $ids")
            }
            val activeMain = runCatching { repo.ensureActiveSession(SessionScope.MAIN, "hi") }
            if (activeMain.isFailure) {
                record(failures, "ensureActiveSession(MAIN) threw on adversarial index")
            } else {
                val m = activeMain.getOrThrow()
                if (m.scope != SessionScope.MAIN || repo.activeSessionId(SessionScope.MAIN) != m.id) {
                    record(failures, "ensureActiveSession(MAIN) failed to heal dangling activeByScope")
                }
            }
            val activeWorld = runCatching { repo.ensureActiveSession(SessionScope.WORLD, "hi") }
            if (activeWorld.isFailure) {
                record(failures, "ensureActiveSession(WORLD) threw on adversarial index")
            } else {
                val m = activeWorld.getOrThrow()
                if (m.scope != SessionScope.WORLD || repo.activeSessionId(SessionScope.WORLD) != m.id) {
                    record(failures, "ensureActiveSession(WORLD) failed to heal dangling activeByScope")
                }
            }
            if (repo.sessionsFor(SessionScope.MAIN).any { it.scope != SessionScope.MAIN }) {
                record(failures, "sessionsFor(MAIN) leaked scope on adversarial index")
            }
            if (runCatching { repo.deleteSession("dup", "fb") }.isFailure) {
                record(failures, "deleteSession(duplicate id) threw")
            }

            // 250 rounds of SessionModels serialization / UTF-8 persistence roundtrip
            val transcriptStore = JsonStore(dir)
            val intSpecials = intArrayOf(Int.MIN_VALUE, Int.MAX_VALUE, -1, 0, 1, 100_000)
            val longSpecials = longArrayOf(Long.MIN_VALUE, Long.MAX_VALUE, -1L, 0L, 1L, System.currentTimeMillis())
            repeat(250) { i ->
                val text = if (i % 5 == 0) "a\uD83D" + randomWeird(rnd, 6) else randomWeird(rnd, 12)
                val meta = SessionMeta(
                    id = "id_$i",
                    scope = SessionScope.entries[rnd.nextInt(SessionScope.entries.size)],
                    title = text,
                    titleAutoGenerated = rnd.nextBoolean(),
                    pinned = rnd.nextBoolean(),
                    preview = randomWeird(rnd, 8),
                    messageCount = intSpecials[rnd.nextInt(intSpecials.size)],
                    createdAt = longSpecials[rnd.nextInt(longSpecials.size)],
                    updatedAt = longSpecials[rnd.nextInt(longSpecials.size)]
                )
                val metaRes = runCatching {
                    val json = CoreJson.encodeToString(SessionMeta.serializer(), meta)
                    CoreJson.decodeFromString(SessionMeta.serializer(), json)
                }
                if (metaRes.isFailure) {
                    val e = metaRes.exceptionOrNull()!!
                    record(failures, "SessionMeta JSON roundtrip threw ${e::class.simpleName}: ${e.message} (round=$i)")
                } else if (metaRes.getOrThrow() != meta) {
                    record(failures, "SessionMeta JSON roundtrip changed value (round=$i)")
                }

                val line = ChatLine(
                    role = ChatRole.entries[rnd.nextInt(ChatRole.entries.size)],
                    text = text,
                    tags = mapOf("k" to randomWeird(rnd, 4)),
                    createdAt = longSpecials[rnd.nextInt(longSpecials.size)]
                )
                val transcript = SessionTranscript(
                    id = "t_$i",
                    scope = meta.scope,
                    lines = listOf(line),
                    earlierPages = intSpecials[rnd.nextInt(intSpecials.size)],
                    earlierMessages = intSpecials[rnd.nextInt(intSpecials.size)]
                )
                val transcriptRes = runCatching {
                    val name = "fuzz_transcript_$i"
                    check(transcriptStore.write(name, SessionTranscript.serializer(), transcript))
                    transcriptStore.read(name, SessionTranscript.serializer()) ?: error("read returned null")
                }
                if (transcriptRes.isFailure) {
                    val e = transcriptRes.exceptionOrNull()!!
                    record(failures, "SessionTranscript UTF-8 roundtrip threw ${e::class.simpleName}: ${e.message} (round=$i)")
                } else if (transcriptRes.getOrThrow() != transcript) {
                    if (hasUnpairedSurrogate(text) || transcript.lines.any { hasUnpairedSurrogate(it.text) }) {
                        record(failures, "DEFECT JsonStore UTF-8 persistence altered unpaired surrogate in transcript (round=$i)")
                    } else {
                        record(failures, "SessionTranscript UTF-8 roundtrip changed value (round=$i)")
                    }
                }
            }

            assertNoFailures("SessionModels/corrupted index", failures)
        } finally {
            dir.deleteRecursively()
        }
    }
}
