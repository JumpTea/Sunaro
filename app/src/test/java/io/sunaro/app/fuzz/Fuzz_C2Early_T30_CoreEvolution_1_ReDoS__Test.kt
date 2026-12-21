// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.AccessOptions
import io.sunaro.app.core.brain.BrainChunk
import io.sunaro.app.core.brain.BrainMode
import io.sunaro.app.core.brain.BrainProvider
import io.sunaro.app.core.brain.BrainRequest
import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.MimicBrain
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.evolution.AdaptiveTuner
import io.sunaro.app.core.evolution.Feedback
import io.sunaro.app.core.evolution.HabitKind
import io.sunaro.app.core.evolution.HabitLogStore
import io.sunaro.app.core.evolution.MemoryDreamer
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.evolution.TunePolarity
import io.sunaro.app.core.evolution.safeSingleLine
import io.sunaro.app.core.evolution.stripUnpairedSurrogates
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.session.SessionScope
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import kotlin.random.Random

class Fuzz_C2Early_T30_CoreEvolution_1_ReDoS__Test {

    private fun ch(vararg codePoints: Int): String {
        val sb = StringBuilder()
        for (cp in codePoints) sb.appendCodePoint(cp)
        return sb.toString()
    }

    private val NUL = ch(0x0000)
    private val SOH = ch(0x0001)
    private val US = ch(0x001F)
    private val DEL = ch(0x007F)
    private val NEL = ch(0x0085)
    private val CSI = ch(0x009B)
    private val ALM = ch(0x061C)
    private val LRM = ch(0x200E)
    private val RLM = ch(0x200F)
    private val LSEP = ch(0x2028)
    private val PSEP = ch(0x2029)
    private val LRE = ch(0x202A)
    private val RLO = ch(0x202E)
    private val LRI = ch(0x2066)
    private val PDI = ch(0x2069)
    private val HIGH = ch(0xD83D)
    private val LOW = ch(0xDE00)
    private val EMOJI = ch(0x1F600)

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

    private fun containsBidiControl(s: String): Boolean {
        for (c in s) {
            val cp = c.code
            if (cp == 0x061C || cp in 0x200E..0x200F || cp in 0x202A..0x202E || cp in 0x2066..0x2069) {
                return true
            }
        }
        return false
    }

    private fun containsIsoControl(s: String): Boolean {
        for (c in s) if (Character.isISOControl(c)) return true
        return false
    }

    private fun containsLineSeparator(s: String): Boolean {
        for (c in s) {
            val cp = c.code
            if (cp == 0x2028 || cp == 0x2029) return true
        }
        return false
    }

    private fun describe(s: String, max: Int = 120): String {
        val sb = StringBuilder()
        var i = 0
        while (i < s.length && sb.length < max) {
            val c = s[i]
            val code = c.code
            when {
                code == 0x00 -> sb.append("<NUL>")
                code == 0x0A -> sb.append("<LF>")
                code == 0x0D -> sb.append("<CR>")
                code == 0x09 -> sb.append("<TAB>")
                code < 0x20 || code == 0x7F || code in 0x80..0x9F ||
                    code == 0x061C || code in 0x200E..0x200F ||
                    code in 0x202A..0x202E || code in 0x2066..0x2069 ->
                    sb.append("<U+").append(code.toString(16).padStart(4, '0')).append('>')
                c.isHighSurrogate() && (i + 1 >= s.length || !s[i + 1].isLowSurrogate()) ->
                    sb.append("<HI:").append(code.toString(16)).append('>')
                c.isLowSurrogate() && (i == 0 || !s[i - 1].isHighSurrogate()) ->
                    sb.append("<LO:").append(code.toString(16)).append('>')
                else -> sb.append(c)
            }
            i++
        }
        if (i < s.length) sb.append("...")
        return sb.toString()
    }

    private fun addFailure(failures: MutableList<String>, message: String, limit: Int = 14) {
        if (failures.size < limit) failures += message
    }

    private fun assertNoFailures(title: String, failures: List<String>) {
        assertTrue(
            "$title found ${failures.size} issue(s):\n" + failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 1. MemoryModels: safeSingleLine / stripUnpairedSurrogates adversarial
    //    Unicode, surrogate pairs, NUL/C0/C1 controls, RTL bidi controls,
    //    long repeated strings and ReDoS-shaped flat input.
    // ---------------------------------------------------------------------
    @Test
    fun memoryModels_safeSingleLineAndSurrogates_adversarialUnicodeFuzz() {
        val rnd = Random(0x01D00 + 1)
        val failures = mutableListOf<String>()

        fun verify(input: String, max: Int, label: String) {
            val stripped = try {
                input.stripUnpairedSurrogates()
            } catch (t: Throwable) {
                addFailure(
                    failures,
                    "$label stripUnpairedSurrogates threw ${t::class.simpleName}: ${t.message}, " +
                        "inputLen=${input.length}, input=${describe(input)}"
                )
                return
            }
            if (hasUnpairedSurrogate(stripped)) {
                addFailure(
                    failures,
                    "$label stripUnpairedSurrogates kept unpaired surrogate: " +
                        "inputLen=${input.length}, out=${describe(stripped)}"
                )
            }
            if (stripped.stripUnpairedSurrogates() != stripped) {
                addFailure(failures, "$label stripUnpairedSurrogates is not idempotent: ${describe(stripped)}")
            }

            val out = try {
                input.safeSingleLine(max)
            } catch (t: Throwable) {
                addFailure(
                    failures,
                    "$label safeSingleLine(max=$max) threw ${t::class.simpleName}: ${t.message}, " +
                        "inputLen=${input.length}, input=${describe(input)}"
                )
                return
            }
            if (out.length > max) {
                addFailure(failures, "$label safeSingleLine(max=$max) exceeded limit: len=${out.length}, out=${describe(out)}")
            }
            if (hasUnpairedSurrogate(out)) {
                addFailure(failures, "$label safeSingleLine(max=$max) produced unpaired surrogate: out=${describe(out)}")
            }
            if (containsIsoControl(out)) {
                addFailure(
                    failures,
                    "$label safeSingleLine(max=$max) kept ISO/C1 control char: " +
                        "input=${describe(input)}, out=${describe(out)}"
                )
            }
            if (containsBidiControl(out)) {
                addFailure(
                    failures,
                    "$label safeSingleLine(max=$max) kept RTL/bidi control char: " +
                        "input=${describe(input)}, out=${describe(out)}"
                )
            }
            if (containsLineSeparator(out)) {
                addFailure(
                    failures,
                    "$label safeSingleLine(max=$max) kept line/paragraph separator: " +
                        "input=${describe(input)}, out=${describe(out)}"
                )
            }
        }

        val curated = listOf(
            "a${LRM}b${RLM}c${ALM}d",
            "a${RLO}b",
            "a${LRE}b${LRI}c${PDI}d",
            "a${NEL}b${CSI}c",
            "a${NUL}b${SOH}c${US}d${DEL}e",
            "a${LSEP}b${PSEP}c",
            "我${LRM}咖啡",
            "我${NEL}咖啡",
            "a".repeat(5000),
            "ab".repeat(2000) + EMOJI,
            HIGH + "a".repeat(100) + LOW,
            "a".repeat(79) + EMOJI,
            "a".repeat(78) + EMOJI,
            EMOJI.repeat(60)
        )
        curated.forEachIndexed { idx, s ->
            verify(s, 80, "curated[$idx]")
            verify(s, 1, "curated[$idx] max=1")
            verify(s, 2, "curated[$idx] max=2")
        }

        val piecePool = arrayOf(
            "a", "我", NUL, SOH, US, DEL, NEL, CSI, ALM, LRM, RLM, LRE, RLO, LRI, PDI,
            LSEP, PSEP, HIGH, LOW, EMOJI, ch(0x0D, 0x0A), ch(0x09), " ", "？", "，"
        )
        repeat(400) { round ->
            val sb = StringBuilder()
            repeat(rnd.nextInt(0, 80)) { sb.append(piecePool[rnd.nextInt(piecePool.size)]) }
            if (rnd.nextInt(8) == 0) sb.append("a".repeat(rnd.nextInt(200, 3000)))
            if (rnd.nextInt(10) == 0) sb.append(EMOJI.repeat(rnd.nextInt(50, 400)))
            val input = sb.toString()
            val max = when (rnd.nextInt(6)) {
                0 -> 0
                1 -> 1
                2 -> 2
                3 -> 80
                4 -> rnd.nextInt(3, 200)
                else -> 500
            }
            verify(input, max, "round $round")
        }

        assertNoFailures("MemoryModels safeSingleLine/stripUnpairedSurrogates Unicode fuzz", failures)
    }

    // ---------------------------------------------------------------------
    // 2. HabitLogStore: topic truncation boundary splitting surrogate pairs,
    //    persisted JSON round-trip, summary bounds and control-byte mutation.
    // ---------------------------------------------------------------------
    @Test
    fun habitLogStore_topicBoundaryAndSurrogate_fuzz() {
        val dir = Files.createTempDirectory("fuzz_c2_t30_hl_topic").toFile()
        try {
            val store = JsonStore(dir)
            val bus = SignalBus()
            val habits = HabitLogStore(store, bus)
            val rnd = Random(0x01D00 + 2)
            val failures = mutableListOf<String>()

            fun inspect(label: String, log: HabitLogStore) {
                val entry = log.state.value.entries.lastOrNull()
                if (entry == null) {
                    addFailure(failures, "$label has no HabitEntry after record")
                    return
                }
                if (hasUnpairedSurrogate(entry.topic)) {
                    addFailure(
                        failures,
                        "$label topic contains unpaired surrogate: len=${entry.topic.length}, " +
                            "topic=${describe(entry.topic)}"
                    )
                }
                if (entry.topic.length > 120) {
                    addFailure(failures, "$label topic length ${entry.topic.length} > 120")
                }
                if (hasUnpairedSurrogate(entry.summary)) {
                    addFailure(failures, "$label summary contains unpaired surrogate: ${describe(entry.summary)}")
                }
                if (entry.summary.length > 80) {
                    addFailure(failures, "$label summary length ${entry.summary.length} > 80")
                }
                if (containsIsoControl(entry.summary)) {
                    addFailure(failures, "$label summary contains ISO/C1 control: ${describe(entry.summary)}")
                }
            }

            // Deterministic boundary repro: 119 ASCII + one surrogate pair, take(120) splits it.
            habits.record(HabitKind.MANUAL_CONTROL, "a".repeat(119) + EMOJI, "边界探针")
            inspect("curated boundary", habits)

            val kinds = HabitKind.values()
            val summaryPieces = arrayOf(
                "a", "我", NUL, SOH, US, DEL, NEL, CSI, ALM, LRM, RLM, LRE, RLO, LRI, PDI,
                LSEP, PSEP, HIGH, LOW, EMOJI, ch(0x0A), ch(0x0D), ch(0x09), " ", "，", "。"
            )
            repeat(350) { round ->
                val baseLen = when (rnd.nextInt(5)) {
                    0 -> 118
                    1 -> 119
                    2 -> 120
                    3 -> rnd.nextInt(0, 140)
                    else -> rnd.nextInt(0, 30)
                }
                val topic = buildString {
                    repeat(baseLen) { append(if (rnd.nextInt(6) == 0) "我" else "a") }
                    when (rnd.nextInt(6)) {
                        0 -> append(EMOJI)
                        1 -> append(EMOJI)
                        2 -> append(HIGH)
                        3 -> append(LOW)
                        4 -> append(NUL)
                        else -> append(RLO)
                    }
                }
                val summary = buildString {
                    append("事件$round:")
                    val pieceCount = if (rnd.nextInt(8) == 0) rnd.nextInt(500, 4000) else rnd.nextInt(1, 50)
                    repeat(pieceCount) { append(summaryPieces[rnd.nextInt(summaryPieces.size)]) }
                }
                val exc = runCatching {
                    habits.record(kinds[rnd.nextInt(kinds.size)], topic, summary, rnd.nextBoolean())
                }.exceptionOrNull()
                if (exc != null) {
                    addFailure(
                        failures,
                        "round $round record threw ${exc::class.simpleName}: ${exc.message}, topic=${describe(topic)}"
                    )
                } else {
                    inspect("round $round", habits)
                }
            }

            habits.record(HabitKind.MANUAL_CONTROL, "b".repeat(119) + EMOJI, "持久化边界探针")
            inspect("curated persisted", habits)
            val reloaded = HabitLogStore(store, bus)
            inspect("reloaded", reloaded)

            assertNoFailures("HabitLogStore topic boundary/surrogate fuzz", failures)
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 3. AdaptiveTuner: adversarial string keys/packages/targets/actions with
    //    NUL, controls, bidi marks, unpaired surrogates and huge repeats.
    // ---------------------------------------------------------------------
    @Test
    fun adaptiveTuner_adversarialStringInputs_fuzz() {
        val dir = Files.createTempDirectory("fuzz_c2_t30_tuner").toFile()
        try {
            var now = 0L
            val bus = SignalBus()
            val store = JsonStore(dir)
            val tuner = AdaptiveTuner(store, bus) { now }
            val rnd = Random(0x01D00 + 3)
            val failures = mutableListOf<String>()

            val keyPool = (0 until 24).map { i ->
                when (i % 6) {
                    0 -> "key${NUL}${i}"
                    1 -> RLO + "key$i" + "a".repeat(120)
                    2 -> "key$i${RLM}${LRM}"
                    3 -> "key$i$HIGH"
                    4 -> "k".repeat(400 + i * 7) + i
                    else -> "key$i$EMOJI"
                }
            }
            val pkgPool = (0 until 24).map { i ->
                when (i % 5) {
                    0 -> "pkg$i$NUL$NEL"
                    1 -> "pkg$i$ALM$RLM"
                    2 -> "p".repeat(300 + i * 5) + i
                    3 -> "pkg$i$EMOJI$HIGH"
                    else -> "pkg$i$CSI"
                }
            }
            val actionPool = arrayOf(
                "user_disabled", "ui_comfort_increase", "ui_comfort_zero", "ui_dim_zero",
                "ui_warm_zero", "ui_dnd_off", "chat_dnd_off", "ui_dnd_" + "x".repeat(1000),
                NUL + RLM, ""
            )
            val feedbacks = Feedback.values()
            val polarities = TunePolarity.values()

            repeat(320) { round ->
                val key = keyPool[rnd.nextInt(keyPool.size)]
                val pkg = pkgPool[rnd.nextInt(pkgPool.size)]
                val action = actionPool[rnd.nextInt(actionPool.size)]
                val target = when (rnd.nextInt(5)) {
                    0 -> "l1.comfort"
                    1 -> "l1.dnd"
                    2 -> "l1.volume"
                    3 -> "t$round$NUL$RLM"
                    else -> "t".repeat(500) + round
                }
                val exc = runCatching {
                    tuner.declare(
                        key,
                        rnd.nextDouble(-5.0, 5.0),
                        -1.0,
                        1.0,
                        0.1,
                        polarities[rnd.nextInt(polarities.size)]
                    )
                    tuner.value(key, Double.NaN)
                    if (rnd.nextInt(5) == 0) {
                        tuner.feedback(key, feedbacks[rnd.nextInt(feedbacks.size)])
                    }
                    tuner.notifyFeedback(pkg, rnd.nextBoolean())
                    tuner.importance(pkg)
                    tuner.recordReflexFire(
                        "rule$round$NUL$RLO",
                        listOf("l1.comfort", "l1.dnd"),
                        key,
                        verbs = mapOf(
                            "l1.comfort" to setOf("dim", "warm"),
                            "l1.dnd" to emptySet()
                        )
                    )
                    now += rnd.nextLong(0, 20_000L)
                    tuner.observeUserManualAction(target, action)
                    if (rnd.nextInt(25) == 0) {
                        tuner.resetParam(key)
                        tuner.setAutomaticAdjustment(rnd.nextBoolean())
                        tuner.resetNotificationPriority(pkg)
                        tuner.recordReflexFire("rule2$NUL", listOf("l1.comfort"), key)
                    }
                }.exceptionOrNull()

                if (exc != null) {
                    addFailure(
                        failures,
                        "round $round AdaptiveTuner threw ${exc::class.simpleName}: ${exc.message}, " +
                            "key=${describe(key)}, pkg=${describe(pkg)}, target=${describe(target)}"
                    )
                }
                val state = tuner.state.value
                if (state.pkgImportance.size > 200) {
                    addFailure(failures, "round $round pkgImportance size ${state.pkgImportance.size} > 200")
                }
                if (state.overrides.size > 40) {
                    addFailure(failures, "round $round overrides size ${state.overrides.size} > 40")
                }
                state.params.values.forEach { p ->
                    if (!p.value.isFinite() || p.value < p.min || p.value > p.max) {
                        addFailure(failures, "round $round param ${describe(p.key)} out of range: ${p.value} !in ${p.min}..${p.max}")
                    }
                }
            }

            val reloaded = runCatching { AdaptiveTuner(store, SignalBus()) }
            val reloadExc = reloaded.exceptionOrNull()
            if (reloadExc != null) {
                addFailure(
                    failures,
                    "reload AdaptiveTuner threw ${reloadExc::class.simpleName}: ${reloadExc.message}"
                )
            } else {
                val state = reloaded.getOrThrow().state.value
                if (state.pkgImportance.size > 200) {
                    addFailure(failures, "reloaded pkgImportance size ${state.pkgImportance.size} > 200")
                }
                if (state.overrides.size > 40) {
                    addFailure(failures, "reloaded overrides size ${state.overrides.size} > 40")
                }
            }

            assertNoFailures("AdaptiveTuner adversarial string input fuzz", failures)
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 4. MemoryDreamer: local regex ReDoS / long repeated strings and
    //    surrogate/bidi/NUL boundary propagation into LongTermFact.
    // ---------------------------------------------------------------------
    @Test
    fun memoryDreamer_localRegexReDoSAndControlChars_fuzz() {
        val dir = Files.createTempDirectory("fuzz_c2_t30_dream").toFile()
        try {
            val access = AccessOptions(
                useMemory = true,
                sharedPages = setOf("MAIN", "WORLD", "NOTEBOOK", "GALLERY"),
                cloudDream = false
            )
            val store = JsonStore(dir)
            val sessions = SessionRepository(store)
            val memory = MemoryStore(store) { access }
            val bus = SignalBus()
            val habits = HabitLogStore(store, bus)
            val cloud = object : BrainProvider {
                override val mode = BrainMode.CLOUD
                override fun isReady() = true
                override fun stream(request: BrainRequest) = flow {
                    emit(BrainChunk.Error("local-only fuzz provider"))
                }
            }
            val dreamer = MemoryDreamer(memory, sessions, habits, BrainRouter(cloud, MimicBrain()), bus) { access }
            val sessionId = sessions.ensureActiveSession(SessionScope.MAIN, "fuzz").id
            val rnd = Random(0x01D00 + 4)
            val failures = mutableListOf<String>()

            fun checkFact(label: String, summary: String) {
                if (summary.isBlank() || summary.length > 120) {
                    addFailure(failures, "$label fact summary invalid length=${summary.length}: ${describe(summary)}")
                }
                if (hasUnpairedSurrogate(summary)) {
                    addFailure(failures, "$label fact summary has unpaired surrogate: ${describe(summary)}")
                }
                if (containsIsoControl(summary)) {
                    addFailure(failures, "$label fact summary kept ISO/C1 control: ${describe(summary)}")
                }
                if (containsBidiControl(summary)) {
                    addFailure(failures, "$label fact summary kept RTL/bidi control: ${describe(summary)}")
                }
            }

            fun runDream(label: String, text: String): List<String> {
                val line = ChatLine(
                    role = ChatRole.USER,
                    text = if (text.isBlank()) "我喜欢咖啡" else text,
                    createdAt = 1_000L + label.hashCode().toLong().let { if (it < 0) -it else it }
                )
                if (!sessions.saveLines(sessionId, SessionScope.MAIN, listOf(line))) {
                    addFailure(failures, "$label saveLines returned false")
                    return emptyList()
                }
                val beforeIds = memory.profile.value.facts.map { it.id }.toSet()
                val start = System.nanoTime()
                var thrown: Throwable? = null
                var result: Result<io.sunaro.app.core.evolution.DreamRecord>? = null
                try {
                    result = runBlocking { dreamer.dream("manual") }
                } catch (t: Throwable) {
                    thrown = t
                }
                val elapsedMs = (System.nanoTime() - start) / 1_000_000L
                if (elapsedMs > 5_000L) {
                    addFailure(
                        failures,
                        "$label possible regex/IO blowup: elapsedMs=$elapsedMs, textLen=${text.length}, text=${describe(text)}"
                    )
                }
                if (thrown != null) {
                    addFailure(
                        failures,
                        "$label dream threw ${thrown::class.simpleName}: ${thrown.message}, text=${describe(text)}"
                    )
                    return emptyList()
                }
                val res = result
                if (res == null) {
                    addFailure(failures, "$label dream returned no result")
                    return emptyList()
                }
                if (res.isFailure) {
                    addFailure(failures, "$label dream failed: ${res.exceptionOrNull()}, text=${describe(text)}")
                    return emptyList()
                }
                val record = res.getOrThrow()
                if (record.mode != "LOCAL") {
                    addFailure(failures, "$label expected LOCAL dream, got ${record.mode}")
                }
                if (record.summary.isBlank()) {
                    addFailure(failures, "$label dream summary blank")
                }
                val added = memory.profile.value.facts.filter { it.id !in beforeIds }
                added.forEach { f -> checkFact(label, f.summary) }
                return added.map { it.summary }
            }

            // Deterministic control/bidi propagation probes.
            val probes = listOf(
                "我喜欢${LRM}探针Z",
                "我喜欢${NEL}探针Q",
                "我喜欢${ALM}探针W"
            )
            probes.forEachIndexed { idx, probe ->
                val added = runDream("curated[$idx]", probe)
                if (added.isEmpty()) {
                    addFailure(failures, "curated[$idx] produced no fact for ${describe(probe)}")
                }
            }

            val piecePool = arrayOf(
                "a", "我", NUL, NEL, CSI, ALM, LRM, RLM, RLO, LRI, LSEP,
                HIGH, LOW, EMOJI, "?", "？", "吗", "，", "。", "！", ";", "；", " ", "“", "”"
            )
            val verbs = arrayOf("不再喜欢", "不喜欢", "更喜欢", "喜欢", "偏好", "习惯", "计划", "打算")
            repeat(300) { round ->
                val text = when (rnd.nextInt(8)) {
                    0 -> "我喜欢" + "a".repeat(rnd.nextInt(50, 5000))
                    1 -> "我" + "现在".repeat(rnd.nextInt(10, 200))
                    2 -> ("这一次" + "，").repeat(rnd.nextInt(10, 80)) + "我喜欢咖啡"
                    3 -> "我" + "喜欢".repeat(rnd.nextInt(10, 150))
                    4 -> buildString {
                        append("我")
                        append(listOf("现在", "以后", "")[rnd.nextInt(3)])
                        append(verbs[rnd.nextInt(verbs.size)])
                        repeat(rnd.nextInt(0, 60)) { append(piecePool[rnd.nextInt(piecePool.size)]) }
                    }
                    5 -> "a".repeat(rnd.nextInt(1000, 20000))
                    6 -> "我" + "a".repeat(rnd.nextInt(0, 40)) + "喜欢" + EMOJI.repeat(rnd.nextInt(1, 60))
                    else -> "我喜欢" + listOf(
                        LRM, RLM, ALM, NEL, NUL, HIGH, EMOJI, RLO, LSEP
                    )[rnd.nextInt(9)] + "咖啡$round"
                }
                runDream("round $round", text)
            }

            assertNoFailures("MemoryDreamer local regex/ReDoS/control char fuzz", failures)
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 5. HabitLogStore: formatForPrompt / slotFrequencySummary /
    //    detectLocalRoutines with bidi, C1, NUL and long repeated summaries.
    // ---------------------------------------------------------------------
    @Test
    fun habitLogStore_formatAndRoutines_controlChars_fuzz() {
        val dir = Files.createTempDirectory("fuzz_c2_t30_hl_format").toFile()
        try {
            val bus = SignalBus()
            val habits = HabitLogStore(JsonStore(dir), bus)
            val rnd = Random(0x01D00 + 5)
            val failures = mutableListOf<String>()

            fun checkText(label: String, text: String) {
                if (hasUnpairedSurrogate(text)) {
                    addFailure(failures, "$label contains unpaired surrogate: ${describe(text)}")
                }
                if (text.split('\n').any(::containsIsoControl)) {
                    addFailure(failures, "$label kept ISO/C1 control: ${describe(text)}")
                }
                if (containsBidiControl(text)) {
                    addFailure(failures, "$label kept RTL/bidi control: ${describe(text)}")
                }
                if (containsLineSeparator(text)) {
                    addFailure(failures, "$label kept line/paragraph separator: ${describe(text)}")
                }
            }

            // Deterministic probe: three identical summaries produce prompt, frequency and routine output.
            val probe = "探针${LRM}RLM${NEL}NEL${ALM}ALM"
            repeat(3) { habits.record(HabitKind.MANUAL_CONTROL, "topic", probe) }
            checkText("curated formatForPrompt", habits.formatForPrompt(10))
            checkText("curated slotFrequencySummary", habits.slotFrequencySummary(0L))
            habits.detectLocalRoutines(3, 0L).forEach { r ->
                checkText("curated routine label", r.label)
                checkText("curated routine windowHint", r.windowHint)
            }

            val piecePool = arrayOf(
                "触发规则:", "触碰NFC:", "a", "我", NUL, SOH, US, DEL, NEL, CSI,
                ALM, LRM, RLM, RLO, LRI, LSEP, PSEP, HIGH, LOW, EMOJI,
                ch(0x0A), ch(0x0D), ch(0x09), " ", "，", "。"
            )
            val kinds = HabitKind.values()
            repeat(300) { round ->
                val summary = buildString {
                    if (rnd.nextBoolean()) {
                        append(if (rnd.nextBoolean()) "触发规则:" else "触碰NFC:")
                    }
                    val pieceCount = if (rnd.nextInt(12) == 0) rnd.nextInt(200, 2500) else rnd.nextInt(1, 45)
                    repeat(pieceCount) { append(piecePool[rnd.nextInt(piecePool.size)]) }
                    append(round)
                }
                val recordExc = runCatching {
                    habits.record(kinds[rnd.nextInt(kinds.size)], "topic", summary, rnd.nextBoolean())
                }.exceptionOrNull()
                if (recordExc != null) {
                    addFailure(
                        failures,
                        "round $round record threw ${recordExc::class.simpleName}: ${recordExc.message}, " +
                            "summary=${describe(summary)}"
                    )
                    return@repeat
                }

                val limit = when (rnd.nextInt(6)) {
                    0 -> -7
                    1 -> 0
                    2 -> 1
                    3 -> 35
                    4 -> 120
                    else -> rnd.nextInt(1, 60)
                }
                val after = when (rnd.nextInt(4)) {
                    0 -> Long.MIN_VALUE
                    1 -> Long.MAX_VALUE
                    2 -> 0L
                    else -> rnd.nextLong()
                }
                val minOcc = rnd.nextInt(-2, 5)
                val out = runCatching {
                    Triple(
                        habits.formatForPrompt(limit),
                        habits.slotFrequencySummary(after),
                        habits.detectLocalRoutines(minOcc, after)
                    )
                }.getOrElse { t ->
                    addFailure(
                        failures,
                        "round $round format/frequency/routines threw ${t::class.simpleName}: ${t.message}, " +
                            "limit=$limit, after=$after, minOcc=$minOcc"
                    )
                    return@repeat
                }
                checkText("round $round prompt", out.first)
                checkText("round $round frequency", out.second)
                if (out.third.size > 4) {
                    addFailure(failures, "round $round routines size ${out.third.size} > 4")
                }
                out.third.forEach { r ->
                    checkText("round $round routine label", r.label)
                    checkText("round $round routine hint", r.windowHint)
                    if (r.label.length > 28) {
                        addFailure(failures, "round $round routine label length ${r.label.length} > 28: ${describe(r.label)}")
                    }
                    if (!r.confidence.isFinite() || r.confidence !in 0.55..0.92) {
                        addFailure(failures, "round $round routine confidence invalid: ${r.confidence}")
                    }
                }
            }

            assertNoFailures("HabitLogStore format/routines control char fuzz", failures)
        } finally {
            dir.deleteRecursively()
        }
    }
}
