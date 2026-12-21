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
import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.evolution.AdaptiveTuner
import io.sunaro.app.core.evolution.DreamRecord
import io.sunaro.app.core.evolution.Episode
import io.sunaro.app.core.evolution.Feedback
import io.sunaro.app.core.evolution.HabitEntry
import io.sunaro.app.core.evolution.HabitKind
import io.sunaro.app.core.evolution.HabitLogStore
import io.sunaro.app.core.evolution.LongTermFact
import io.sunaro.app.core.evolution.MemoryDreamer
import io.sunaro.app.core.evolution.MemoryProfile
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.evolution.Routine
import io.sunaro.app.core.evolution.sharesAllPages
import io.sunaro.app.core.evolution.Trait
import io.sunaro.app.core.evolution.TunePolarity
import io.sunaro.app.core.evolution.TunedParam
import io.sunaro.app.core.evolution.TunerState
import io.sunaro.app.core.evolution.visibleTo
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.session.SessionScope
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

class Fuzz_T30_CoreEvolution_1_Test {

    private val weirdStrings = listOf(
        "", " ", "\u0000", "\u0000\u0001\u001F\u007F", "a".repeat(5000),
        "😀🎉👨‍👩‍👧‍👦", "\uD83D", "\uDE00", "\uD83D\uDE00",
        "\u202Eabc\u200F", "main/../../etc/passwd", "\"}\\{[]",
        "我喜欢短句", "我不再喜欢咖啡，我现在更喜欢茶。",
        "触发规则:😀\n第二行", "<<<>>>", "\r\n\t", "ﬁ", "𝕏",
        "a".repeat(79) + "😀", "a".repeat(74) + "😀", "a".repeat(59) + "😀",
        "a".repeat(35) + "😀", "a".repeat(23) + "😀",
        "user_disabled", "ui_dim_zero", "l1.comfort", "```json\n{}\n```"
    )

    private val specialDoubles = doubleArrayOf(
        Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
        Double.MAX_VALUE, Double.MIN_VALUE, -0.0, 0.0, 1.0, -1.0, 1e-300, 1e300
    )

    private val specialLongs = longArrayOf(
        Long.MIN_VALUE, Long.MAX_VALUE, -1L, 0L, 1L, 60_000L, 60_001L,
        1_800_000L, -60_000L, Long.MIN_VALUE + 60_000L, Long.MAX_VALUE - 60_000L,
        System.currentTimeMillis()
    )

    private fun pickDouble(rnd: Random): Double = when (rnd.nextInt(7)) {
        0 -> specialDoubles[rnd.nextInt(specialDoubles.size)]
        1 -> rnd.nextDouble(-1e6, 1e6)
        2 -> rnd.nextLong().toDouble()
        3 -> rnd.nextDouble(-1.0, 1.0)
        4 -> rnd.nextInt(-5, 6).toDouble()
        5 -> if (rnd.nextBoolean()) Double.MAX_VALUE else Double.MIN_VALUE
        else -> rnd.nextDouble(0.0, 1.0)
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

    private fun describe(s: String, max: Int = 90): String {
        val cleaned = s.replace("\u0000", "\\0").replace("\n", "\\n").replace("\r", "\\r")
        return if (cleaned.length <= max) cleaned else cleaned.take(max) + "..."
    }

    private fun assertNoFailures(title: String, failures: List<String>) {
        assertTrue(
            "$title found ${failures.size} issue(s):\n" + failures.take(8).joinToString("\n"),
            failures.isEmpty()
        )
    }

    private fun randomUtf8ish(rnd: Random, maxPieces: Int = 40): String {
        val pieces = listOf(
            "a", "我", "😀", "\uD83D", "\uDE00", "\u0000", "\u001F", "\u202E",
            "\n", "\r", "\t", "?", "？", "，", "。", "！", ";", "；", " ",
            "../../", "\"", "\\", "`", "{", "}", "[", "]", "吗", "呢"
        )
        val sb = StringBuilder()
        val count = rnd.nextInt(0, maxPieces)
        repeat(count) { sb.append(pieces[rnd.nextInt(pieces.size)]) }
        return sb.toString()
    }

    private fun jsonQuote(s: String): String = buildString {
        append('"')
        for (c in s) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c < ' ') append("\\u").append(c.code.toString(16).padStart(4, '0')) else append(c)
            }
        }
        append('"')
    }

    // ---------------------------------------------------------------------
    // 1. AdaptiveTuner numeric / persistence fuzz
    // ---------------------------------------------------------------------
    @Test
    fun adaptiveTuner_declareFeedbackFuzz_exposesMalformedNumericInputs() {
        val dir = Files.createTempDirectory("fuzz_t30_at1").toFile()
        try {
            val store = JsonStore(dir)
            val tuner = AdaptiveTuner(store, SignalBus())
            val rnd = Random(30101)
            val failures = mutableListOf<String>()

            repeat(300) { i ->
                val key = if (i % 7 == 0) weirdStrings[rnd.nextInt(weirdStrings.size)].take(12) else "param_$i"
                val a = pickDouble(rnd)
                val b = pickDouble(rnd)
                val (min, max) = if (rnd.nextInt(5) == 0) maxOf(a, b) to minOf(a, b) else minOf(a, b) to maxOf(a, b)
                val default = pickDouble(rnd)
                val step = pickDouble(rnd)
                val polarity = if (rnd.nextBoolean()) TunePolarity.HIGHER_IS_STRICTER else TunePolarity.LOWER_IS_STRICTER

                val declareExc = runCatching {
                    tuner.declare(key, default, min, max, step, polarity)
                }.exceptionOrNull()
                if (declareExc != null) {
                    if (failures.size < 120) failures +=
                        "declare(key=${describe(key)}, default=$default, min=$min, max=$max, step=$step) threw " +
                            "${declareExc::class.simpleName}: ${declareExc.message}"
                    return@repeat
                }

                val param = tuner.state.value.params[key] ?: run {
                    if (failures.size < 120) failures += "declare succeeded but key=${describe(key)} missing from state"
                    return@repeat
                }
                if (param.value.isNaN()) {
                    if (failures.size < 120) failures +=
                        "declare stored NaN value: $param (input default=$default min=$min max=$max step=$step)"
                }
                if (param.value.isInfinite()) {
                    if (failures.size < 120) failures +=
                        "declare stored infinite value: $param (input default=$default min=$min max=$max step=$step)"
                }
                if (param.min.isNaN() || param.max.isNaN() || param.step.isNaN()) {
                    if (failures.size < 120) failures += "declare stored NaN bound/step: $param"
                }
                if (param.min > param.max) {
                    if (failures.size < 120) failures += "declare stored inverted bounds min>max: $param"
                }
                if (param.min.isFinite() && param.max.isFinite() && param.min <= param.max &&
                    param.value.isFinite() && (param.value < param.min || param.value > param.max)
                ) {
                    if (failures.size < 120) failures += "declare stored out-of-range value: $param"
                }

                val feedback = listOf(Feedback.ACCEPT, Feedback.REJECT_TOO_EAGER, Feedback.REJECT_TOO_LATE)[rnd.nextInt(3)]
                val fbExc = runCatching { tuner.feedback(key, feedback) }.exceptionOrNull()
                if (fbExc != null) {
                    if (failures.size < 120) failures +=
                        "feedback(key=${describe(key)}, $feedback) on $param threw ${fbExc::class.simpleName}: ${fbExc.message}"
                } else {
                    val after = tuner.state.value.params[key]
                    if (after != null && after.value.isNaN()) {
                        if (failures.size < 120) failures += "feedback($feedback) produced NaN value: $after (from $param)"
                    }
                    if (after != null && after.min <= after.max &&
                        after.value.isFinite() && (after.value < after.min || after.value > after.max)
                    ) {
                        if (failures.size < 120) failures += "feedback($feedback) produced out-of-range value: $after"
                    }
                }
                val resetExc = runCatching { tuner.resetParam(key) }.exceptionOrNull()
                if (resetExc != null) {
                    if (failures.size < 120) failures +=
                        "resetParam(${describe(key)}) threw ${resetExc::class.simpleName}: ${resetExc.message}"
                }
            }

            // Corrupted persisted state: min > max loaded from disk, then feedback is invoked.
            val corruptState = TunerState(
                params = mapOf(
                    "corrupt" to TunedParam(
                        key = "corrupt", value = 5.0, min = 10.0, max = -10.0, step = 1.0
                    )
                )
            )
            val wrote = store.write("adaptive_tuner", TunerState.serializer(), corruptState)
            if (!wrote) {
                failures += "test setup: could not persist malformed TunerState"
            } else {
                val restored = AdaptiveTuner(store, SignalBus())
                val exc = runCatching { restored.feedback("corrupt", Feedback.REJECT_TOO_EAGER) }.exceptionOrNull()
                if (exc != null) {
                    failures += "persisted min>max: feedback('corrupt') threw ${exc::class.simpleName}: ${exc.message}"
                }
                val nanState = TunerState(
                    params = mapOf(
                        "nanParam" to TunedParam(key = "nanParam", value = Double.NaN, min = 0.0, max = 1.0, step = 0.1)
                    )
                )
                if (store.write("adaptive_tuner", TunerState.serializer(), nanState)) {
                    val restoredNan = AdaptiveTuner(store, SignalBus())
                    val v = restoredNan.value("nanParam", 0.5)
                    if (v.isNaN()) failures += "persisted NaN value returned unchanged by value()"
                }
            }
            assertNoFailures("AdaptiveTuner declare/feedback fuzz", failures)
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 2. AdaptiveTuner manual override / reflex state machine fuzz
    // ---------------------------------------------------------------------
    private fun isReversalAction(action: String): Boolean = when (action) {
        "user_disabled" -> true
        "chat_comfort_off", "ui_comfort_zero", "ui_comfort_reset",
        "ui_dim_zero", "ui_warm_zero" -> true
        "chat_dnd_off", "chat_dnd_restore", "ui_dnd_off", "ui_dnd_restore" -> true
        else -> false
    }

    @Test
    fun adaptiveTuner_overrideStateMachineFuzz_preservesBoundsAndWindows() {
        val dir = Files.createTempDirectory("fuzz_t30_at2").toFile()
        val dir2 = Files.createTempDirectory("fuzz_t30_at2b").toFile()
        try {
            var now = 0L
            val tuner = AdaptiveTuner(JsonStore(dir), SignalBus()) { now }
            val rnd = Random(30102)
            val failures = mutableListOf<String>()
            tuner.declare("threshold", 0.5, 0.0, 1.0, 0.1)

            val targets = listOf(
                "l1.comfort", "l1.dnd", "l1.volume", "", "l1.comfort\u0000",
                "../l1.comfort", "😀", "x".repeat(1000), "l1.comfort "
            )
            val actions = listOf(
                "user_disabled", "chat_comfort_off", "ui_comfort_zero", "ui_comfort_reset",
                "ui_dim_zero", "ui_warm_zero", "chat_dnd_off", "chat_dnd_restore",
                "ui_dnd_off", "ui_dnd_restore", "ui_comfort_increase", "ui_comfort_adjust",
                "chat_comfort_on", "ui_dnd_custom", "chat_dnd_x", "ui_volume_up",
                "chat_volume_down", "", "UNKNOWN\n", "user_disabled\u0000"
            )
            val feedbacks = listOf(Feedback.ACCEPT, Feedback.REJECT_TOO_EAGER, Feedback.REJECT_TOO_LATE)

            repeat(350) { i ->
                now = specialLongs[rnd.nextInt(specialLongs.size)]
                val fireTarget = targets[rnd.nextInt(targets.size)]
                val ruleId = weirdStrings[rnd.nextInt(weirdStrings.size)].take(20)
                val paramKey = when (rnd.nextInt(5)) {
                    0 -> "threshold"
                    1 -> null
                    2 -> ""
                    3 -> "missing"
                    else -> weirdStrings[rnd.nextInt(weirdStrings.size)].take(10)
                }
                val verbs = mutableMapOf<String, Set<String>>()
                if (rnd.nextBoolean()) {
                    verbs[fireTarget] = when (rnd.nextInt(4)) {
                        0 -> emptySet()
                        1 -> setOf("dim")
                        2 -> setOf("warm")
                        else -> setOf("dim", "warm", "x")
                    }
                }
                val active = rnd.nextBoolean()
                if (rnd.nextInt(4) != 0) {
                    val exc = runCatching {
                        tuner.recordReflexFire(ruleId, listOf(fireTarget), paramKey, verbs) { active }
                    }.exceptionOrNull()
                    if (exc != null && failures.size < 120) {
                        failures += "recordReflexFire threw ${exc::class.simpleName}: ${exc.message}"
                    }
                }

                val observeTarget = if (rnd.nextBoolean()) fireTarget else targets[rnd.nextInt(targets.size)]
                val action = actions[rnd.nextInt(actions.size)]
                val observed = runCatching { tuner.observeUserManualAction(observeTarget, action) }
                val exc = observed.exceptionOrNull()
                if (exc != null) {
                    if (failures.size < 120) {
                        failures += "observeUserManualAction(target=${describe(observeTarget)}, action=${describe(action)}) " +
                            "threw ${exc::class.simpleName}: ${exc.message}"
                    }
                } else {
                    val ev = observed.getOrNull()
                    if (ev != null) {
                        if (ev.target != observeTarget) {
                            if (failures.size < 120) failures += "override event target mismatch: ${ev.target} vs $observeTarget"
                        }
                        if (!isReversalAction(ev.userAction)) {
                            if (failures.size < 120) failures += "override emitted for non-reversal action ${ev.userAction}"
                        }
                        if (ev.target !in setOf("l1.comfort", "l1.dnd")) {
                            if (failures.size < 120) failures += "override emitted for unsupported target ${describe(ev.target)}"
                        }
                    }
                }

                val pkg = when (rnd.nextInt(6)) {
                    0 -> weirdStrings[rnd.nextInt(weirdStrings.size)].take(2000)
                    1 -> ""
                    2 -> "   "
                    3 -> "pkg_${rnd.nextInt(260)}"
                    4 -> "../../pkg/${rnd.nextInt(50)}"
                    else -> "p${rnd.nextInt(1000)}"
                }
                val nf = runCatching { tuner.notifyFeedback(pkg, rnd.nextBoolean()) }
                if (nf.isFailure && failures.size < 120) {
                    failures += "notifyFeedback(pkg=${describe(pkg, 40)}) threw: ${nf.exceptionOrNull()}"
                }
                if (rnd.nextInt(10) == 0) {
                    val rr = runCatching { tuner.resetNotificationPriority(pkg) }
                    if (rr.isFailure && failures.size < 120) {
                        failures += "resetNotificationPriority threw: ${rr.exceptionOrNull()}"
                    }
                }
                if (rnd.nextInt(8) == 0) {
                    val sa = runCatching { tuner.setAutomaticAdjustment(rnd.nextBoolean()) }
                    if (sa.isFailure && failures.size < 120) {
                        failures += "setAutomaticAdjustment threw: ${sa.exceptionOrNull()}"
                    }
                }
                if (rnd.nextInt(12) == 0) {
                    val fb = runCatching { tuner.feedback("threshold", feedbacks[rnd.nextInt(feedbacks.size)]) }
                    if (fb.isFailure && failures.size < 120) {
                        failures += "feedback(threshold) threw: ${fb.exceptionOrNull()}"
                    }
                }

                val st = tuner.state.value
                if (st.overrides.size > 40) {
                    if (failures.size < 120) failures += "overrides exceeded cap 40: ${st.overrides.size} at round $i"
                }
                if (st.pkgImportance.size > 200) {
                    if (failures.size < 120) failures += "pkgImportance exceeded cap 200: ${st.pkgImportance.size} at round $i"
                }
                st.pkgImportance.forEach { (k, v) ->
                    if (!v.isFinite() || v < 0.05 || v > 1.0) {
                        if (failures.size < 120) failures += "pkgImportance invalid for ${describe(k, 30)}: $v"
                    }
                }
                st.params["threshold"]?.let { p ->
                    if (!p.value.isFinite() || p.value < p.min || p.value > p.max) {
                        if (failures.size < 120) failures += "threshold param invariant broken: $p"
                    }
                }
            }

            // Exercise the 200-entry eviction path deterministically.
            repeat(260) { idx ->
                runCatching { tuner.notifyFeedback("evict_$idx", idx % 2 == 0) }
            }
            if (tuner.state.value.pkgImportance.size > 200) {
                failures += "pkgImportance cap not enforced after 260 unique packages: ${tuner.state.value.pkgImportance.size}"
            }

            // Elapsed-clock overflow: Long.MIN_VALUE - Long.MAX_VALUE wraps to 1 ms, inside the 60s window.
            var t = Long.MAX_VALUE
            val tuner2 = AdaptiveTuner(JsonStore(dir2), SignalBus()) { t }
            tuner2.declare("p", 0.5, 0.0, 1.0, 0.1)
            tuner2.recordReflexFire("rule.overflow", listOf("l1.comfort"), "p")
            t = Long.MIN_VALUE
            val overflowRes = runCatching { tuner2.observeUserManualAction("l1.comfort", "chat_comfort_off") }
            if (overflowRes.isFailure) {
                failures += "elapsed overflow observeUserManualAction threw: ${overflowRes.exceptionOrNull()}"
            } else if (overflowRes.getOrNull() != null) {
                failures += "elapsed overflow accepted backwards override: firedAt=Long.MAX_VALUE, elapsed=Long.MIN_VALUE " +
                    "(difference wrapped to 1ms inside 0..60000ms window)"
            }

            assertNoFailures("AdaptiveTuner override state machine fuzz", failures)
        } finally {
            dir.deleteRecursively()
            dir2.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 3. HabitLogStore record / formatting / routine detection fuzz
    // ---------------------------------------------------------------------
    @Test
    fun habitLogStore_recordFormatFuzz_exposesTruncationAndLimitDefects() {
        val dir = Files.createTempDirectory("fuzz_t30_hab1").toFile()
        try {
            val store = JsonStore(dir)
            val bus = SignalBus()
            val habits = HabitLogStore(store, bus)
            val rnd = Random(30103)
            val failures = mutableListOf<String>()

            // Deterministic surrogate-pair split: 79 'a' + emoji (2 UTF-16 units) -> take(80) halves the emoji.
            habits.record(HabitKind.MANUAL_CONTROL, "topic", "a".repeat(79) + "😀")
            val stored = habits.state.value.entries.last()
            if (hasUnpairedSurrogate(stored.summary)) {
                failures += "record() take(80) split a valid surrogate pair: summary length=${stored.summary.length}, " +
                    "lastUnit=0x${stored.summary.last().code.toString(16)}"
            }
            val reloaded = HabitLogStore(store, bus)
            val reloadedSummary = reloaded.state.value.entries.lastOrNull()?.summary
            if (reloadedSummary != stored.summary) {
                failures += "persistence roundtrip changed truncated summary: inMemory=${describe(stored.summary)}, " +
                    "reloaded=${describe(reloadedSummary ?: "<missing>")}"
            }

            val kinds = HabitKind.entries
            val summaryPool = listOf(
                "", "   ", "😀", "\uD83D", "a".repeat(79) + "😀",
                "第一行\n第二行", "a\r\nb", "触发规则:😀\n注入", "\u0000\u0001\u001F",
                "\u202Eabc", "../../etc/passwd", "x".repeat(5000), "　全角空格　"
            )

            repeat(400) { i ->
                val kind = kinds[rnd.nextInt(kinds.size)]
                val topic = if (rnd.nextInt(4) == 0) {
                    weirdStrings[rnd.nextInt(weirdStrings.size)].take(200)
                } else {
                    "topic.${rnd.nextInt(20)}"
                }
                val base = summaryPool[rnd.nextInt(summaryPool.size)]
                val summary = when (rnd.nextInt(5)) {
                    0 -> base
                    1 -> "  $base  "
                    2 -> "a".repeat(rnd.nextInt(0, 100)) + base
                    3 -> "触发规则:" + "a".repeat(rnd.nextInt(0, 85)) + "😀".repeat(rnd.nextInt(0, 5))
                    else -> buildString {
                        repeat(rnd.nextInt(0, 130)) {
                            append(if (rnd.nextBoolean()) "a" else "😀")
                        }
                    }
                }
                val inputHadUnpaired = hasUnpairedSurrogate(summary)
                val rec = runCatching {
                    habits.record(kind, topic, summary, rnd.nextBoolean())
                }
                if (rec.isFailure && failures.size < 120) {
                    failures += "record(kind=$kind, summary=${describe(summary)}) threw ${rec.exceptionOrNull()}"
                }
                val entries = habits.state.value.entries
                if (entries.size > 120) {
                    if (failures.size < 120) failures += "entries exceeded cap 120: ${entries.size} at round $i"
                }
                entries.lastOrNull()?.let { e ->
                    if (e.summary.isBlank() || e.summary != e.summary.trim() || e.summary.length > 80) {
                        if (failures.size < 120) failures += "entry summary invariant broken: $e"
                    }
                    if (!inputHadUnpaired && hasUnpairedSurrogate(e.summary)) {
                        if (failures.size < 120) failures +=
                            "record() split a valid surrogate pair (inputLen=${summary.length}, storedLen=${e.summary.length})"
                    }
                    if (e.hour !in 0..23) {
                        if (failures.size < 120) failures += "entry hour out of range: ${e.hour}"
                    }
                }

                val limit = when (rnd.nextInt(8)) {
                    0 -> -1
                    1 -> Int.MIN_VALUE
                    2 -> 0
                    3 -> 1
                    4 -> 35
                    5 -> 1000
                    6 -> Int.MAX_VALUE
                    else -> rnd.nextInt(-100, 120)
                }
                val formatted = runCatching { habits.formatForPrompt(limit) }
                val fmtExc = formatted.exceptionOrNull()
                if (fmtExc != null) {
                    if (failures.size < 120) failures +=
                        "formatForPrompt(limit=$limit) threw ${fmtExc::class.simpleName}: ${fmtExc.message}"
                } else if (limit >= 0) {
                    val filtered = entries.filterNot {
                        it.kind == HabitKind.NFC_SCAN || it.kind == HabitKind.WORLD_ACTION
                    }
                    val expectedCount = filtered.takeLast(limit).size
                    val out = formatted.getOrDefault("")
                    if (out.isNotEmpty() && out.lines().size != expectedCount) {
                        if (failures.size < 120) failures +=
                            "formatForPrompt(limit=$limit) produced ${out.lines().size} lines for $expectedCount entries " +
                                "(embedded newline/control injection in summary)"
                    }
                }

                val after = specialLongs[rnd.nextInt(specialLongs.size)]
                val freq = runCatching { habits.slotFrequencySummary(after) }
                if (freq.isFailure) {
                    if (failures.size < 120) failures += "slotFrequencySummary(after=$after) threw: ${freq.exceptionOrNull()}"
                } else {
                    val out = freq.getOrDefault("")
                    if (out.isNotEmpty() && out.lines().size > 8) {
                        if (failures.size < 120) failures +=
                            "slotFrequencySummary produced ${out.lines().size} lines for at most 8 groups (newline injection)"
                    }
                }

                val minOcc = when (rnd.nextInt(8)) {
                    0 -> -1
                    1 -> Int.MIN_VALUE
                    2 -> 0
                    3 -> 1
                    4 -> 2
                    5 -> 3
                    6 -> 10
                    else -> Int.MAX_VALUE
                }
                val routines = runCatching { habits.detectLocalRoutines(minOcc, after) }
                if (routines.isFailure) {
                    if (failures.size < 120) failures +=
                        "detectLocalRoutines(min=$minOcc, after=$after) threw: ${routines.exceptionOrNull()}"
                } else {
                    val list = routines.getOrDefault(emptyList())
                    if (list.size > 4) {
                        if (failures.size < 120) failures += "detectLocalRoutines returned ${list.size} routines (>4)"
                    }
                    list.forEach { r ->
                        if (!r.confidence.isFinite() || r.confidence < 0.55 || r.confidence > 0.92) {
                            if (failures.size < 120) failures += "routine confidence out of range: ${r.confidence}"
                        }
                        if (r.label.length > 28) {
                            if (failures.size < 120) failures += "routine label exceeds 28: ${r.label.length}"
                        }
                        if (hasUnpairedSurrogate(r.label)) {
                            if (failures.size < 120) failures +=
                                "detectLocalRoutines take(28) produced unpaired surrogate in label (len=${r.label.length})"
                        }
                    }
                }

                val synth = runCatching { habits.shouldAutoSynthesize(rnd.nextInt(-10, 100)) }
                if (synth.isFailure && failures.size < 120) {
                    failures += "shouldAutoSynthesize threw: ${synth.exceptionOrNull()}"
                }
                if (rnd.nextInt(25) == 0) {
                    val mark = runCatching { habits.markAutoSynthesized() }
                    if (mark.isFailure && failures.size < 120) {
                        failures += "markAutoSynthesized threw: ${mark.exceptionOrNull()}"
                    }
                }
            }
            assertNoFailures("HabitLogStore record/format fuzz", failures)
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 4. HabitLogStore signal pipeline fuzz (throttling / dedupe / bounds)
    // ---------------------------------------------------------------------
    @Test
    fun habitLogStore_signalProcessingFuzz_boundedAndThrottled() = runTest {
        val dir = Files.createTempDirectory("fuzz_t30_hab2").toFile()
        try {
            val store = JsonStore(dir)
            val bus = SignalBus()
            val habits = HabitLogStore(store, bus)
            val rnd = Random(30104)
            val failures = mutableListOf<String>()

            habits.start(backgroundScope)
            habits.start(backgroundScope) // idempotent start must not create duplicate collectors
            testScheduler.advanceUntilIdle()

            val topics = listOf(
                Topics.REFLEX_FIRED, Topics.EVO_OVERRIDE, Topics.WORLD_NFC_TAG,
                Topics.HW_AUDIO_ROUTE, Topics.HW_SENSOR, Topics.HW_BATTERY,
                "unknown.topic", "", "hw.sensor\u0000"
            )
            val tagKeys = listOf(
                "title", "ruleId", "target", "userAction", "btConnected",
                "wiredConnected", "kind", "faceDown", "charging"
            )
            val tagValues = listOf(
                "1", "0", "", "\u0000", "bt_audio", "wired_audio", "ui_dim_zero",
                "chat_comfort_off", "trigger_rule", "😀", "\uD83D", "x".repeat(1000), "../"
            )
            val valueKeys = listOf("lux", "level", "tempC", "connected")

            repeat(300) { i ->
                val tags = mutableMapOf<String, String>()
                repeat(rnd.nextInt(0, 6)) {
                    tags[tagKeys[rnd.nextInt(tagKeys.size)]] = tagValues[rnd.nextInt(tagValues.size)]
                }
                val values = mutableMapOf<String, Double>()
                repeat(rnd.nextInt(0, 5)) {
                    values[valueKeys[rnd.nextInt(valueKeys.size)]] = specialDoubles[rnd.nextInt(specialDoubles.size)]
                }
                val sig = Signal(
                    topic = topics[rnd.nextInt(topics.size)],
                    values = values,
                    tags = tags,
                    at = specialLongs[rnd.nextInt(specialLongs.size)]
                )
                val emitRes = runCatching { bus.emit(sig) }
                if (emitRes.isFailure && failures.size < 120) {
                    failures += "bus.emit threw at round $i: ${emitRes.exceptionOrNull()}"
                }
                testScheduler.advanceUntilIdle()
            }
            habits.stop()
            habits.stop()

            val entries = habits.state.value.entries
            if (entries.size > 120) failures += "signal pipeline entries exceeded cap 120: ${entries.size}"
            entries.forEach { e ->
                if (e.summary.isBlank() || e.summary != e.summary.trim() || e.summary.length > 80) {
                    if (failures.size < 120) failures += "signal entry summary invariant broken: $e"
                }
                if (e.hour !in 0..23) {
                    if (failures.size < 120) failures += "signal entry hour out of range: ${e.hour}"
                }
                if (hasUnpairedSurrogate(e.summary)) {
                    if (failures.size < 120) failures +=
                        "signal pipeline produced unpaired surrogate in summary (kind=${e.kind}, len=${e.summary.length})"
                }
            }
            val routineRes = runCatching { habits.detectLocalRoutines(2) }
            if (routineRes.isFailure) {
                failures += "detectLocalRoutines after signal fuzz threw: ${routineRes.exceptionOrNull()}"
            } else if (routineRes.getOrDefault(emptyList()).size > 4) {
                failures += "detectLocalRoutines after signal fuzz exceeded 4"
            }

            // Throttle overflow: Long arithmetic wraps to 1_800_001 ms for a backwards timestamp.
            val darkBackwardsAt = Long.MIN_VALUE + 1_800_000L
            val busDark = SignalBus()
            val habitsDark = HabitLogStore(JsonStore(File(dir, "throttle_dark").apply { mkdirs() }), busDark)
            val darkScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler) + SupervisorJob())
            habitsDark.start(darkScope)
            busDark.emit(Signal(Topics.HW_SENSOR, values = mapOf("lux" to 1.0), at = Long.MAX_VALUE))
            testScheduler.advanceUntilIdle()
            val dark1 = habitsDark.state.value.entries.count { it.summary == "处于暗光环境" }
            busDark.emit(Signal(Topics.HW_SENSOR, values = mapOf("lux" to 1.0), at = darkBackwardsAt))
            testScheduler.advanceUntilIdle()
            val dark2 = habitsDark.state.value.entries.count { it.summary == "处于暗光环境" }
            habitsDark.stop()
            darkScope.cancel()
            if (dark1 != 1 || dark2 > 1) {
                failures += "dark throttle overflow: signal at Long.MAX_VALUE then backwards " +
                    "Long.MIN_VALUE+1_800_000 was accepted (counts $dark1 -> $dark2)"
            }

            val busBattery = SignalBus()
            val habitsBattery = HabitLogStore(JsonStore(File(dir, "throttle_battery").apply { mkdirs() }), busBattery)
            val batteryScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler) + SupervisorJob())
            habitsBattery.start(batteryScope)
            val lowBattery = Signal(
                Topics.HW_BATTERY,
                values = mapOf("level" to 10.0, "tempC" to 30.0),
                tags = mapOf("charging" to "0"),
                at = Long.MAX_VALUE
            )
            busBattery.emit(lowBattery)
            testScheduler.advanceUntilIdle()
            val battery1 = habitsBattery.state.value.entries.count { it.summary == "未充电低电量" }
            busBattery.emit(lowBattery.copy(at = darkBackwardsAt))
            testScheduler.advanceUntilIdle()
            val battery2 = habitsBattery.state.value.entries.count { it.summary == "未充电低电量" }
            habitsBattery.stop()
            batteryScope.cancel()
            if (battery1 != 1 || battery2 > 1) {
                failures += "battery throttle overflow: signal at Long.MAX_VALUE then backwards " +
                    "Long.MIN_VALUE+1_800_000 was accepted (counts $battery1 -> $battery2)"
            }

            assertNoFailures("HabitLogStore signal pipeline fuzz", failures)
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 5. MemoryDreamer local regex / transcript fuzz
    // ---------------------------------------------------------------------
    @Test
    fun memoryDreamer_localRegexFuzz_preservesFactInvariants() = runTest {
        val dir = Files.createTempDirectory("fuzz_t30_md1").toFile()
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
                    emit(BrainChunk.Error("test should stay local"))
                }
            }
            val dreamer = MemoryDreamer(memory, sessions, habits, BrainRouter(cloud, MimicBrain()), bus) { access }
            val sessionId = sessions.ensureActiveSession(SessionScope.MAIN, "测试").id
            val rnd = Random(30105)
            val failures = mutableListOf<String>()

            repeat(200) { round ->
                val lines = List(rnd.nextInt(1, 7)) { idx ->
                    val text = when (rnd.nextInt(7)) {
                        0 -> weirdStrings[rnd.nextInt(weirdStrings.size)] + randomUtf8ish(rnd, 12)
                        1 -> listOf("我", "我现在", "我以后", "")[rnd.nextInt(4)] +
                            listOf("不再喜欢", "不喜欢", "更喜欢", "喜欢", "偏好", "习惯", "计划", "打算")[rnd.nextInt(8)] +
                            randomUtf8ish(rnd, 35)
                        2 -> "我" + listOf("不喜欢", "喜欢", "更喜欢")[rnd.nextInt(3)] +
                            "😀".repeat(rnd.nextInt(1, 25)) +
                            listOf("。", "吗", "？", "，仅限今天", "\uD83D", "")[rnd.nextInt(6)]
                        3 -> "我" + "a".repeat(rnd.nextInt(0, 65)) +
                            listOf("喜欢", "偏好")[rnd.nextInt(2)] + "咖啡" +
                            listOf("", "。", "，我现在更喜欢茶", "；我喜欢咖啡", "，这一次请改蓝色")[rnd.nextInt(5)]
                        4 -> "我".repeat(rnd.nextInt(1, 10)) + "喜欢" + randomUtf8ish(rnd, 30)
                        5 -> "“我喜欢" + randomUtf8ish(rnd, 20) + "”"
                        else -> "这一次我喜欢" + randomUtf8ish(rnd, 20)
                    }
                    ChatLine(
                        role = ChatRole.USER,
                        text = if (text.isBlank()) "我喜欢咖啡" else text,
                        createdAt = 1_000L + round * 100L + idx
                    )
                }
                if (!sessions.saveLines(sessionId, SessionScope.MAIN, lines)) {
                    if (failures.size < 120) failures += "saveLines failed at round $round"
                }
                val beforeIds = memory.profile.value.facts.map { it.id }.toSet()
                val result = try {
                    dreamer.dream("manual")
                } catch (t: Throwable) {
                    if (failures.size < 120) {
                        failures += "dream threw at round $round: ${t::class.simpleName}: ${t.message}"
                    }
                    null
                }
                if (result != null) {
                    if (result.isFailure) {
                        if (failures.size < 120) failures += "local dream failed at round $round: ${result.exceptionOrNull()}"
                    } else {
                        val record = result.getOrThrow()
                        if (record.mode != "LOCAL") {
                            if (failures.size < 120) failures += "cloudDream=false but dream mode=${record.mode}"
                        }
                        if (record.summary.isBlank()) {
                            if (failures.size < 120) failures += "dream record summary blank at round $round"
                        }
                    }
                }
                val profile = memory.profile.value
                if (profile.facts.size > 40) failures += "facts exceeded cap 40: ${profile.facts.size}"
                if (profile.routines.size > 16) failures += "routines exceeded cap 16: ${profile.routines.size}"
                if (profile.dreamLog.size > 10) failures += "dreamLog exceeded cap 10: ${profile.dreamLog.size}"
                val newFacts = profile.facts.filter { it.id !in beforeIds }
                newFacts.forEach { f ->
                    if (f.summary.isBlank() || f.summary.length > 120) {
                        if (failures.size < 120) failures += "local fact summary invalid: ${describe(f.summary)}"
                    }
                    if (!f.confidence.isFinite() || f.confidence !in 0.1..1.0) {
                        if (failures.size < 120) failures += "local fact confidence invalid: ${f.confidence}"
                    }
                    if (hasUnpairedSurrogate(f.summary)) {
                        if (failures.size < 120) failures +=
                            "local dream propagated unpaired surrogate into fact summary: " +
                                "len=${f.summary.length}, summary=${describe(f.summary)}"
                    }
                }
            }
            // Verify the regex never derives preferences from questions/one-off requests.
            val before = memory.profile.value.facts.map { it.id }.toSet()
            val sentinel = SessionScope.NOTEBOOK
            val nbId = sessions.ensureActiveSession(sentinel, "测试").id
            sessions.saveLines(nbId, sentinel, listOf(
                ChatLine(role = ChatRole.USER, text = "我喜欢什么吗？", createdAt = 500_000L),
                ChatLine(role = ChatRole.USER, text = "这一次请把标题改成蓝色。", createdAt = 500_001L),
                ChatLine(role = ChatRole.USER, text = "“我喜欢蓝色”", createdAt = 500_002L)
            ))
            val res = dreamer.dream("manual")
            if (res.isFailure) {
                failures += "sentinel local dream failed: ${res.exceptionOrNull()}"
            } else {
                val added = memory.profile.value.facts.filter { it.id !in before }
                if (added.isNotEmpty()) {
                    failures += "question/one-off/quoted statements produced facts: " +
                        added.joinToString { describe(it.summary) }
                }
            }
            assertNoFailures("MemoryDreamer local regex fuzz", failures)
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 6. MemoryDreamer cloud JSON / bounds fuzz
    // ---------------------------------------------------------------------
    private fun cloudPayload(rnd: Random, manualId: String): String {
        val emoji60 = "a".repeat(59) + "😀"
        val label36 = "b".repeat(35) + "😀"
        val hint24 = "c".repeat(23) + "😀"
        return when (rnd.nextInt(13)) {
            0 -> """{"summary":"ok","upsertFacts":[{"category":"preference","summary":"$emoji60","confidence":0.9}]}"""
            1 -> buildString {
                append("""{"summary":"extreme","upsertFacts":[""")
                val confs = listOf("1e999", "-1e999", "0", "-5", "2", "0.5")
                repeat(12) { idx ->
                    if (idx > 0) append(',')
                    append("""{"category":"preference","summary":"fact$idx","confidence":${confs[idx % confs.size]}}""")
                }
                append("]}")
            }
            2 -> """{"summary":"${"x".repeat(10_000)}"}"""
            3 -> """{"summary":"prune","pruneIds":["$manualId","../$manualId","","${"p".repeat(500)}"]}"""
            4 -> """{"summary":"routines","upsertRoutines":[{"label":"$label36","windowHint":"$hint24","confidence":0.8}]}"""
            5 -> """{"summary":"lone","upsertFacts":[{"summary":"x\ud83d","confidence":0.7}]}"""
            6 -> listOf(
                "", "   ", "not json", "{", "}", "{{{{{{", "[]", "\u0000{\"summary\":1}",
                "```json\n{\"summary\":\"fenced\"}\n```",
                "prefix {\"summary\":\"prose\"} suffix",
                "{\"summary\":\"unterminated", "{\"summary\":\"a\",\"upsertFacts\":[{\"summary\":\"f\"}",
                "{\"summary\":\"d\",\"unknown\":${"[".repeat(300)}${"]".repeat(300)}}"
            )[rnd.nextInt(13)]
            7 -> buildString {
                append("""{"summary":"many","upsertFacts":[""")
                repeat(80) { idx ->
                    if (idx > 0) append(',')
                    append("""{"category":"context","summary":"many-$idx","confidence":0.75}""")
                }
                append("]}")
            }
            8 -> """{"summary":"special","upsertFacts":[{"summary":"nan","confidence":"NaN"}],""" +
                """"upsertRoutines":[{"label":"r","windowHint":"w","confidence":"Infinity"}]}"""
            9 -> buildString {
                append("""{"summary":""").append(jsonQuote(rnd.nextInt(5).let { weirdStrings[rnd.nextInt(weirdStrings.size)] }))
                append(""","upsertFacts":[{"summary":""").append(jsonQuote(weirdStrings[rnd.nextInt(weirdStrings.size)]))
                append(""","confidence":0.6}]}""")
            }
            10 -> """{"summary":"dup","upsertFacts":[{"summary":"same","confidence":0.5},{"summary":"same","confidence":0.9}],""" +
                """"upsertRoutines":[{"label":"同一节律","windowHint":"晚间","confidence":0.6}]}"""
            11 -> {
                val base = """{"summary":"mutated","upsertFacts":[{"summary":"f","confidence":0.8}]}"""
                val cut = rnd.nextInt(0, base.length)
                if (rnd.nextBoolean()) base.substring(0, cut) else {
                    val pos = rnd.nextInt(0, base.length)
                    val junk = weirdStrings[rnd.nextInt(weirdStrings.size)].take(8)
                    base.substring(0, pos) + junk + base.substring(pos)
                }
            }
            else -> """{"summary":"ok2","pruneIds":["missing"],"upsertFacts":[{"summary":"偏好短句","confidence":0.78}]}"""
        }
    }

    @Test
    fun memoryDreamer_cloudJsonFuzz_boundedFallbackAndValidUnicode() = runTest {
        val dir = Files.createTempDirectory("fuzz_t30_md2").toFile()
        try {
            val access = AccessOptions(
                useMemory = true,
                sharedPages = setOf("MAIN", "WORLD", "NOTEBOOK", "GALLERY"),
                cloudDream = true
            )
            val store = JsonStore(dir)
            val sessions = SessionRepository(store)
            val memory = MemoryStore(store) { access }
            val bus = SignalBus()
            val habits = HabitLogStore(store, bus)
            var answer = ""
            val cloud = object : BrainProvider {
                override val mode = BrainMode.CLOUD
                override fun isReady() = true
                override fun stream(request: BrainRequest) = flow {
                    emit(BrainChunk.Token(answer))
                    emit(BrainChunk.Done)
                }
            }
            val dreamer = MemoryDreamer(memory, sessions, habits, BrainRouter(cloud, MimicBrain()), bus) { access }
            val sessionId = sessions.ensureActiveSession(SessionScope.MAIN, "测试").id
            sessions.saveLines(
                sessionId, SessionScope.MAIN,
                listOf(ChatLine(role = ChatRole.USER, text = "我喜欢红茶", createdAt = 1_000L))
            )
            assertTrue(memory.editFact(null, "人工记忆"))
            val manualId = memory.profile.value.facts.first().id
            val rnd = Random(30106)
            val failures = mutableListOf<String>()

            repeat(220) { round ->
                val payload = cloudPayload(rnd, manualId)
                answer = payload
                val res = try {
                    dreamer.dream("manual")
                } catch (t: Throwable) {
                    if (failures.size < 120) {
                        failures += "cloud dream threw at round $round for payload=${describe(payload, 70)}: " +
                            "${t::class.simpleName}: ${t.message}"
                    }
                    null
                }
                if (res != null) {
                    if (res.isFailure) {
                        if (failures.size < 120) failures +=
                            "cloud dream failed at round $round for payload=${describe(payload, 70)}: ${res.exceptionOrNull()}"
                    } else {
                        val record = res.getOrThrow()
                        if (record.mode !in setOf("CLOUD", "LOCAL")) {
                            if (failures.size < 120) failures += "unexpected dream mode ${record.mode}"
                        }
                        if (record.mode == "LOCAL" && !record.summary.contains("云端未完成")) {
                            if (failures.size < 120) failures +=
                                "cloud parse fallback LOCAL had unexpected summary: ${describe(record.summary)}"
                        }
                        if (record.summary.isBlank()) {
                            if (failures.size < 120) failures += "cloud dream record summary blank at round $round"
                        }
                        if (record.summary.length > 4096) {
                            if (failures.size < 120) failures +=
                                "unbounded DreamRecord.summary length=${record.summary.length} accepted from cloud payload"
                        }
                        if (hasUnpairedSurrogate(record.summary)) {
                            if (failures.size < 120) failures +=
                                "DreamRecord.summary contains unpaired surrogate (len=${record.summary.length})"
                        }
                    }
                }
                val profile = memory.profile.value
                if (profile.facts.size > 40) failures += "facts exceeded cap 40: ${profile.facts.size}"
                if (profile.routines.size > 16) failures += "routines exceeded cap 16: ${profile.routines.size}"
                if (profile.dreamLog.size > 10) failures += "dreamLog exceeded cap 10: ${profile.dreamLog.size}"
                if (profile.facts.none { it.id == manualId }) {
                    failures += "manual USER fact was pruned/replaced at round $round"
                }
                profile.facts.forEach { f ->
                    if (!f.confidence.isFinite() || f.confidence !in 0.1..1.0) {
                        if (failures.size < 120) failures += "fact confidence invalid: ${f.confidence} (${f.id})"
                    }
                    if (f.summary.isBlank()) {
                        if (failures.size < 120) failures += "fact summary blank (${f.id})"
                    }
                    if (hasUnpairedSurrogate(f.summary)) {
                        if (failures.size < 120) failures +=
                            "fact summary contains unpaired surrogate (source=${f.sourceScope}, len=${f.summary.length})"
                    }
                    if (f.sourceScope == "CROSS_SCOPE" && f.summary.length > 60) {
                        if (failures.size < 120) failures +=
                            "cloud fact summary exceeds take(60): len=${f.summary.length}"
                    }
                }
                profile.routines.forEach { r ->
                    if (!r.confidence.isFinite() || r.confidence !in 0.1..1.0) {
                        if (failures.size < 120) failures += "routine confidence invalid: ${r.confidence}"
                    }
                    if (r.label.length > 36 || r.windowHint.length > 24) {
                        if (failures.size < 120) failures +=
                            "cloud routine exceeds bounds: label=${r.label.length}, hint=${r.windowHint.length}"
                    }
                    if (hasUnpairedSurrogate(r.label) || hasUnpairedSurrogate(r.windowHint)) {
                        if (failures.size < 120) failures +=
                            "cloud routine contains unpaired surrogate: labelLen=${r.label.length}, hintLen=${r.windowHint.length}"
                    }
                }
            }
            assertNoFailures("MemoryDreamer cloud JSON fuzz", failures)
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------
    // 7. MemoryProfile.visibleTo / AccessOptions.sharesAllPages fuzz
    // ---------------------------------------------------------------------
    @Test
    fun memoryModels_visibleToFuzz_neverLeaksUnsharedScopes() {
        val rnd = Random(30107)
        val failures = mutableListOf<String>()
        val scopes = listOf(
            "USER", "CROSS_SCOPE", "MAIN", "WORLD", "NOTEBOOK", "GALLERY", "WHALE",
            "MAIN ", "main", "", "../MAIN", "UNKNOWN", "USER\u0000", "cross_scope"
        )
        val pagePool = listOf(
            "MAIN", "WORLD", "NOTEBOOK", "GALLERY", "WHALE", "", "main", "UNKNOWN", "MAIN\u0000"
        )
        val allScopeNames = SessionScope.entries.map { it.name }
        val nonWhaleScopes = SessionScope.entries.filter { it != SessionScope.WHALE }.map { it.name }.toSet()

        repeat(400) { round ->
            val pages = (0..rnd.nextInt(0, 6)).map { pagePool[rnd.nextInt(pagePool.size)] }.toSet()
            val useMemory = rnd.nextBoolean()
            val policy = AccessOptions(
                useMemory = useMemory,
                sharedPages = pages,
                cloudDream = rnd.nextBoolean()
            )
            val allShared = policy.sharesAllPages()
            val expectedAllShared = useMemory && pages.containsAll(nonWhaleScopes)
            if (allShared != expectedAllShared) {
                failures += "sharesAllPages mismatch: useMemory=$useMemory pages=$pages got=$allShared expected=$expectedAllShared"
            }
            allScopeNames.forEach { sc ->
                if (policy.shares("WHALE")) failures += "shares(WHALE) returned true"
            }
            pagePool.plus(allScopeNames).forEach { page ->
                val got = policy.shares(page)
                val expected = useMemory && page != "WHALE" && page in pages
                if (got != expected) {
                    failures += "shares('${describe(page)}') mismatch: useMemory=$useMemory pages=$pages got=$got"
                }
            }

            val facts = List(rnd.nextInt(0, 8)) { idx ->
                LongTermFact(
                    id = "f$idx",
                    category = weirdStrings[rnd.nextInt(weirdStrings.size)].take(20),
                    summary = weirdStrings[rnd.nextInt(weirdStrings.size)].take(40),
                    confidence = 0.1 + rnd.nextDouble() * 0.9,
                    sourceScope = scopes[rnd.nextInt(scopes.size)],
                    updatedAt = specialLongs[rnd.nextInt(specialLongs.size)]
                )
            }
            val routines = List(rnd.nextInt(0, 4)) { idx ->
                Routine(
                    label = weirdStrings[rnd.nextInt(weirdStrings.size)].take(20),
                    windowHint = weirdStrings[rnd.nextInt(weirdStrings.size)].take(10),
                    confidence = 0.1 + rnd.nextDouble() * 0.9,
                    updatedAt = specialLongs[rnd.nextInt(specialLongs.size)]
                )
            }
            val traits = (0..rnd.nextInt(0, 3)).associate { idx ->
                "k$idx" to Trait(
                    value = weirdStrings[rnd.nextInt(weirdStrings.size)].take(20),
                    confidence = 0.1 + rnd.nextDouble() * 0.9,
                    evidence = rnd.nextInt(-5, 100),
                    updatedAt = specialLongs[rnd.nextInt(specialLongs.size)]
                )
            }
            val episodes = List(rnd.nextInt(0, 3)) { idx ->
                Episode(
                    summary = "ep$idx ${weirdStrings[rnd.nextInt(weirdStrings.size)].take(20)}",
                    moodKey = weirdStrings[rnd.nextInt(weirdStrings.size)].take(10),
                    createdAt = specialLongs[rnd.nextInt(specialLongs.size)]
                )
            }
            val dreamLog = List(rnd.nextInt(0, 3)) { idx ->
                DreamRecord(
                    timestamp = specialLongs[rnd.nextInt(specialLongs.size)],
                    mode = if (rnd.nextBoolean()) "LOCAL" else "CLOUD",
                    summary = "log$idx",
                    addedCount = rnd.nextInt(-5, 20),
                    mergedCount = rnd.nextInt(-5, 20),
                    prunedCount = rnd.nextInt(-5, 20)
                )
            }
            val profile = MemoryProfile(
                traits = traits,
                routines = routines,
                episodes = episodes,
                facts = facts,
                forgetBefore = specialLongs[rnd.nextInt(specialLongs.size)],
                lastDreamAt = specialLongs[rnd.nextInt(specialLongs.size)],
                dreamLog = dreamLog,
                pendingTurnsCount = rnd.nextInt(-10, 50),
                version = listOf(Int.MIN_VALUE, -1, 0, 1, Int.MAX_VALUE)[rnd.nextInt(5)]
            )

            val visibleRes = runCatching { profile.visibleTo(policy) }
            val exc = visibleRes.exceptionOrNull()
            if (exc != null) {
                failures += "visibleTo threw at round $round: ${exc::class.simpleName}: ${exc.message}"
                return@repeat
            }
            val visible = visibleRes.getOrThrow()
            val allowed: (LongTermFact) -> Boolean = { f ->
                when (f.sourceScope) {
                    "USER" -> policy.useMemory
                    "CROSS_SCOPE" -> allShared
                    else -> policy.shares(f.sourceScope)
                }
            }
            val expectedFacts = facts.filter(allowed)
            if (visible.facts != expectedFacts) {
                failures += "visibleTo facts mismatch at round $round: expected=${expectedFacts.size} got=${visible.facts.size}"
            }
            val expectedRoutines = if (allShared) routines else emptyList()
            if (visible.routines != expectedRoutines) {
                failures += "visibleTo routines mismatch at round $round (allShared=$allShared)"
            }
            val expectedTraits = if (allShared) traits else emptyMap()
            if (visible.traits != expectedTraits) {
                failures += "visibleTo traits mismatch at round $round (allShared=$allShared)"
            }
            val expectedEpisodes = if (allShared) episodes else emptyList()
            if (visible.episodes != expectedEpisodes) {
                failures += "visibleTo episodes mismatch at round $round (allShared=$allShared)"
            }
            val expectedDreamLog = if (allShared) dreamLog else emptyList()
            if (visible.dreamLog != expectedDreamLog) {
                failures += "visibleTo dreamLog mismatch at round $round (allShared=$allShared)"
            }
            if (visible.forgetBefore != profile.forgetBefore || visible.lastDreamAt != profile.lastDreamAt ||
                visible.pendingTurnsCount != profile.pendingTurnsCount || visible.version != profile.version
            ) {
                failures += "visibleTo mutated metadata fields at round $round"
            }
            if (!policy.useMemory && (visible.facts.isNotEmpty() || visible.routines.isNotEmpty() ||
                    visible.traits.isNotEmpty() || visible.episodes.isNotEmpty() || visible.dreamLog.isNotEmpty())
            ) {
                failures += "useMemory=false leaked profile content at round $round"
            }
            visible.facts.forEach { f ->
                if (f.sourceScope == "WHALE") failures += "WHALE fact leaked at round $round"
                if (!allowed(f)) failures += "disallowed fact sourceScope=${describe(f.sourceScope)} leaked at round $round"
            }
        }
        assertNoFailures("MemoryProfile.visibleTo policy fuzz", failures)
    }

    // ---------------------------------------------------------------------
    // 8. DreamSyncWorker / DreamWorkScheduler (Android Framework heavy)
    // ---------------------------------------------------------------------
    @Test
    fun staticAuditMarker() {
        // DreamSyncWorker/DreamWorkScheduler require Android Context + WorkManager and cannot be
        // instantiated without Robolectric. Static audit findings are documented in
        // T30_CoreEvolution_1.md (retry policy, exception boundaries, interval clamping).
        assertTrue("static audit marker", true)
    }
}
