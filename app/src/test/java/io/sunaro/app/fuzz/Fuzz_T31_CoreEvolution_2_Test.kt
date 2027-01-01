// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.AccessOptions
import io.sunaro.app.core.actuator.ActionCommand
import io.sunaro.app.core.actuator.Actuator
import io.sunaro.app.core.actuator.ActuatorHub
import io.sunaro.app.core.actuator.ActuatorResult
import io.sunaro.app.core.actuator.CapabilityTier
import io.sunaro.app.core.actuator.DisabledL2Bridge
import io.sunaro.app.core.brain.BrainChunk
import io.sunaro.app.core.brain.BrainMode
import io.sunaro.app.core.brain.BrainProvider
import io.sunaro.app.core.brain.BrainRequest
import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.evolution.AdaptiveTuner
import io.sunaro.app.core.evolution.DreamRecord
import io.sunaro.app.core.evolution.HabitLogStore
import io.sunaro.app.core.evolution.LongTermFact
import io.sunaro.app.core.evolution.MemoryProfile
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.evolution.PatchOp
import io.sunaro.app.core.evolution.ProposalStatus
import io.sunaro.app.core.evolution.Routine
import io.sunaro.app.core.evolution.RuleBook
import io.sunaro.app.core.evolution.RuleBookState
import io.sunaro.app.core.evolution.RulePatch
import io.sunaro.app.core.evolution.RuleProposal
import io.sunaro.app.core.evolution.RuleSynthesizer
import io.sunaro.app.core.evolution.RuleSnapshot
import io.sunaro.app.core.evolution.Trait
import io.sunaro.app.core.reflex.CompareOp
import io.sunaro.app.core.reflex.ReflexRule
import io.sunaro.app.core.reflex.RuleCondition
import io.sunaro.app.core.reflex.RuleOrigin
import io.sunaro.app.core.reflex.RuleState
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.world.WorldHub
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

private val EXTREME_DOUBLES = listOf(
    0.0, -0.0, 1.0, -1.0, 0.1, 0.15, 0.995, 2.0, -3.5,
    Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
    Double.MIN_VALUE, -Double.MIN_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE,
    1e308, -1e308, 1e-308
)

private val FINITE_DOUBLES = listOf(
    0.0, 1.0, -1.0, 0.1, 25.0, 80.0, 1e12, 1e308, -1e308,
    Double.MIN_VALUE, -Double.MIN_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE
)

private val EXTREME_LONGS = listOf(
    Long.MIN_VALUE, Long.MAX_VALUE, -1L, 0L, 1L, 600_000L, -3_600_000L
)

private fun newTempDir(): File = Files.createTempDirectory("sunaro_fuzz_t31_").toFile()

private fun mutateString(rnd: Random, iteration: Int): String {
    val pieces = listOf(
        "", " ", "\u0000", "\u0001\u0002\u001f", "\uD83D", "\uDE00", "😀🔥",
        "\u202E\u202D", "שלום", "العربية", "../", "..\\..\\", "/etc/passwd",
        "{\"a\":", "{\"a\":1}", "}", "[", "]", "```json\n", "```", "<think>",
        "</think>", "<mood:calm>", "NaN", "Infinity", "null", "true",
        "喜欢摄影", "偏好", "安静", "暖", "读书", "暗", "累", "勿扰", "胶片",
        "色调", "构图", "\n\r\t", "q".repeat(1 + rnd.nextInt(24))
    )
    val sb = StringBuilder()
    val count = if (iteration % 37 == 36) 64 else rnd.nextInt(1, 9)
    repeat(count) { sb.append(pieces[rnd.nextInt(pieces.size)]) }
    if (iteration % 53 == 52) sb.append("x".repeat(2048 + rnd.nextInt(2048)))
    val base = sb.toString()
    return if (rnd.nextInt(7) == 0) base.reversed() else base
}

private fun roundTripString(rnd: Random, iteration: Int): String {
    val pieces = listOf(
        "", " ", "\u0000", "\u0001\u001f", "😀🔥", "\u202E\u202D", "שלום",
        "العربية", "../", "..\\..\\", "{\"a\":", "}", "```json", "<think>",
        "喜欢摄影", "偏好", "\n\r\t", "z".repeat(1 + rnd.nextInt(12))
    )
    val sb = StringBuilder()
    repeat(rnd.nextInt(1, 8)) { sb.append(pieces[rnd.nextInt(pieces.size)]) }
    return if (iteration % 11 == 0) sb.toString().reversed() else sb.toString()
}

private fun jsonEscape(s: String): String = buildString {
    for (c in s) {
        when (c) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
        }
    }
}

private fun rule(
    id: String,
    target: String = "l1.haptics",
    verb: String = "tick",
    threshold: Double = 30.0,
    cooldownMs: Long = 60_000L,
    state: RuleState = RuleState.ACTIVE,
    conditionKey: String = "fixture.level.level",
    topic: String = "fixture.level",
    title: String = "rule-$id"
): ReflexRule = ReflexRule(
    id = id,
    title = title,
    topic = topic,
    condition = RuleCondition(key = conditionKey, op = CompareOp.GT, threshold = threshold),
    actions = listOf(ActionCommand(target = target, verb = verb)),
    cooldownMs = cooldownMs,
    state = state
)

private fun validDraftJson(
    ruleId: String,
    title: String,
    rationale: String,
    target: String,
    verb: String,
    threshold: Double
): String = "{\"title\":\"${jsonEscape(title)}\",\"rationale\":\"${jsonEscape(rationale)}\"," +
    "\"patches\":[{\"op\":\"ADD\",\"ruleId\":\"${jsonEscape(ruleId)}\",\"rule\":{" +
    "\"id\":\"${jsonEscape(ruleId)}\",\"title\":\"t\",\"topic\":\"fixture.level\"," +
    "\"condition\":{\"key\":\"fixture.level.level\",\"op\":\"GT\",\"threshold\":$threshold}," +
    "\"actions\":[{\"target\":\"${jsonEscape(target)}\",\"verb\":\"${jsonEscape(verb)}\"}]}}]}"

class Fuzz_T31_CoreEvolution_2_Test {

    private class ScriptedProvider(
        var raw: String = "",
        override val mode: BrainMode = BrainMode.CLOUD,
        private val ready: Boolean = true
    ) : BrainProvider {
        var calls: Int = 0
            private set

        override fun isReady(): Boolean = ready

        override fun stream(request: BrainRequest): Flow<BrainChunk> {
            calls++
            return flowOf(BrainChunk.Token(raw), BrainChunk.Done)
        }
    }

    @Test
    fun fuzzMemoryStoreTextQueriesUnderMalformedInputs() {
        val dir = newTempDir()
        val store = JsonStore(dir)
        val seedProfile = MemoryProfile(
            traits = mapOf("preference.quiet" to Trait("偏好低打扰陪伴", 0.8, 3)),
            routines = listOf(Routine("夜间阅读", "晚间", 0.7)),
            episodes = listOf(io.sunaro.app.core.evolution.Episode("近期交流片段：6 轮对话", "calm")),
            facts = listOf(
                LongTermFact("f1", "preference", "喜欢摄影 偏暖 暗 安静 风格", 0.8, "USER"),
                LongTermFact("f2", "preference", "偏好柔和低亮视觉", 0.7, "USER"),
                LongTermFact("f3", "偏好", "喜欢胶片色调与构图", 0.6, "USER"),
                LongTermFact("f4", "other", "主页面事实", 0.5, "MAIN"),
                LongTermFact("f5", "other", "世界事实", 0.5, "WORLD"),
                LongTermFact("f6", "偏好", "被撤回页面的事实", 0.5, "NOTEBOOK")
            ),
            version = 3
        )
        assertTrue(store.write("memory_profile", MemoryProfile.serializer(), seedProfile))

        var policy = AccessOptions()
        val memory = MemoryStore(store) { policy }
        val rnd = Random(3101L)
        var liveHits = 0
        var galleryHits = 0
        var promptChars = 0L

        repeat(240) { i ->
            if (i == 120) policy = AccessOptions(useMemory = false)
            val q = mutateString(rnd, i)
            val live = memory.livePreferences(q)
            val gallery = memory.galleryPreferences(q)
            val scope = listOf("MAIN", "WORLD", "NOTEBOOK", "GALLERY", "WHALE", "", "../MAIN")[rnd.nextInt(7)]
            val ctx = memory.promptContext(scope, q)

            assertTrue("livePreferences must cap at 3 entries", live.size <= 3)
            assertTrue("livePreferences entries must be capped at 160 chars", live.all { it.length <= 160 })
            if (policy.useMemory) {
                assertNotNull("galleryPreferences should return a list when memory sharing is enabled", gallery)
                assertTrue("galleryPreferences must cap at 3 entries", gallery!!.size <= 3)
                assertTrue("galleryPreferences entries must be <=160 chars", gallery.all { it.length <= 160 })
                galleryHits += gallery.size
            } else {
                assertNull("galleryPreferences must be hidden after memory revocation", gallery)
                assertTrue("livePreferences must be empty after memory revocation", live.isEmpty())
                assertEquals("promptContext must be empty after memory revocation", "", ctx)
            }
            liveHits += live.size
            promptChars += ctx.length
        }
        assertTrue(liveHits >= 0 && galleryHits >= 0 && promptChars >= 0)

        policy = AccessOptions(useMemory = false)
        assertTrue(memory.livePreferences("喜欢摄影").isEmpty())
        assertNull(memory.galleryPreferences("摄影"))
        assertEquals("", memory.promptContext("MAIN", "喜欢摄影"))
    }

    @Test
    fun fuzzMemoryStoreNumericalMutationInvariants() {
        val dir = newTempDir()
        val store = JsonStore(dir)
        val memory = MemoryStore(store)
        val rnd = Random(3102L)
        val violations = mutableListOf<String>()

        repeat(240) { i ->
            val key = when (i % 9) {
                0 -> ""
                1 -> "\u0000"
                2 -> mutateString(rnd, i).take(48)
                else -> "k_${i % 17}"
            }
            val value = mutateString(rnd, i + 1).take(200)
            val delta = EXTREME_DOUBLES[rnd.nextInt(EXTREME_DOUBLES.size)]
            memory.reinforce(key, value, delta)

            val afterReinforce = memory.profile.value
            for ((k, t) in afterReinforce.traits) {
                if (!t.confidence.isFinite() || t.confidence < 0.1 - 1e-12 || t.confidence > 1.0 + 1e-12) {
                    violations += "round=$i reinforce key='$k' delta=$delta -> confidence=${t.confidence}"
                }
            }

            val factor = EXTREME_DOUBLES[rnd.nextInt(EXTREME_DOUBLES.size)]
            val beforeDecay = memory.profile.value
            memory.decay(factor)
            val afterDecay = memory.profile.value
            if (afterDecay.traits != beforeDecay.traits && afterDecay.version == beforeDecay.version) {
                violations += "round=$i decay(factor=$factor) mutated traits without bumping version=${beforeDecay.version}"
            }
            for ((k, t) in afterDecay.traits) {
                if (!t.confidence.isFinite() || t.confidence < 0.1 - 1e-12 || t.confidence > 1.0 + 1e-12) {
                    violations += "round=$i decay factor=$factor key='$k' -> confidence=${t.confidence}"
                }
            }

            if (i % 20 == 0) {
                val persisted = store.read("memory_profile", MemoryProfile.serializer())
                if (persisted != afterDecay) {
                    violations += "round=$i in-memory profile diverged from persisted store"
                }
            }
        }

        assertTrue(
            "MemoryStore numerical invariant violations:\n" +
                violations.take(15).joinToString("\n"),
            violations.isEmpty()
        )
    }

    @Test
    fun fuzzMemoryStoreFactAndDreamStateMachine() {
        val dir = newTempDir()
        val store = JsonStore(dir)
        val memory = MemoryStore(store) { AccessOptions() }
        assertTrue(memory.editFact(null, "喜欢摄影与胶片色调"))
        val seedId = memory.profile.value.facts.single().id

        val rnd = Random(3103L)
        val violations = mutableListOf<String>()
        val scopes = listOf("MAIN", "WORLD", "GALLERY", "NOTEBOOK", "WHALE", "", "../MAIN")
        val dreamModes = listOf("offline", "cloud", "mimic", "", "\u0000", "../dream")

        repeat(220) { i ->
            val prevVersion = memory.profile.value.version
            when (rnd.nextInt(7)) {
                0 -> memory.observe(
                    userText = mutateString(rnd, i),
                    assistantText = mutateString(rnd, i + 1),
                    moodKey = if (rnd.nextBoolean()) listOf("calm", "warm", "", "\uD83D")[rnd.nextInt(4)]
                    else mutateString(rnd, i + 2).take(32),
                    scope = scopes[rnd.nextInt(scopes.size)],
                    inferHabits = rnd.nextBoolean()
                )
                1 -> {
                    val id = if (rnd.nextBoolean()) null else listOf(seedId, mutateString(rnd, i).take(20))[rnd.nextInt(2)]
                    val value = listOf("", "   ", mutateString(rnd, i), "喜欢摄影".repeat(80))[rnd.nextInt(4)]
                    memory.editFact(id, value)
                }
                2 -> memory.removeFact(listOf(seedId, mutateString(rnd, i).take(30))[rnd.nextInt(2)])
                3 -> memory.removeTrait(listOf("schedule.night_owl", "preference.quiet", mutateString(rnd, i).take(20))[rnd.nextInt(3)])
                4 -> memory.removeRoutine(listOf("夜间阅读", mutateString(rnd, i).take(20))[rnd.nextInt(2)])
                5 -> {
                    if (rnd.nextInt(10) == 0) memory.clearAllMemory()
                }
                else -> {
                    val incomingConfidence = listOf(0.75, 2.0, -1.0, Double.NaN, Double.MAX_VALUE, 0.5)[rnd.nextInt(6)]
                    val summary = listOf(mutateString(rnd, i), "长".repeat(400))[rnd.nextInt(2)]
                    val upserts = mutableListOf(
                        LongTermFact(
                            id = "id_$i",
                            category = listOf("preference", "偏好", "", mutateString(rnd, i).take(15))[rnd.nextInt(4)],
                            summary = summary,
                            confidence = incomingConfidence,
                            sourceScope = listOf("MAIN", "USER", "CROSS_SCOPE", "WHALE", "")[rnd.nextInt(5)]
                        )
                    )
                    if (rnd.nextBoolean()) {
                        upserts += LongTermFact("idb_$i", "preference", mutateString(rnd, i + 5), 0.8, "MAIN")
                    }
                    val pruneIds = setOf(seedId, "id_${i - 1}", mutateString(rnd, i).take(10))
                    val routines = if (rnd.nextBoolean()) {
                        listOf(
                            Routine(
                                label = mutateString(rnd, i).take(400),
                                windowHint = mutateString(rnd, i + 3).take(20),
                                confidence = listOf(0.8, 3.0, -2.0, Double.NaN)[rnd.nextInt(4)]
                            )
                        )
                    } else emptyList()
                    val expected = when (rnd.nextInt(6)) {
                        0 -> prevVersion
                        1 -> prevVersion + 7
                        else -> null
                    }
                    val result = memory.applyDreamResult(
                        upserts = upserts,
                        pruneIds = pruneIds,
                        record = DreamRecord(mode = dreamModes[rnd.nextInt(dreamModes.size)], summary = mutateString(rnd, i)),
                        upsertRoutines = routines,
                        expectedVersion = expected
                    )
                    if (result == null && expected == null) {
                        // write failure is possible for NaN-containing payload; state must stay unchanged in that case
                    }
                }
            }

            val p = memory.profile.value
            if (p.facts.size > 40) violations += "round=$i facts=${p.facts.size} > 40"
            if (p.routines.size > 16) violations += "round=$i routines=${p.routines.size} > 16"
            if (p.episodes.size > 30) violations += "round=$i episodes=${p.episodes.size} > 30"
            if (p.dreamLog.size > 10) violations += "round=$i dreamLog=${p.dreamLog.size} > 10"
            if (p.version < prevVersion && prevVersion != Int.MAX_VALUE) {
                violations += "round=$i version overflow $prevVersion -> ${p.version}"
            }
            for (f in p.facts) {
                if (!f.confidence.isFinite() || f.confidence < 0.0 || f.confidence > 1.0) {
                    violations += "round=$i fact=${f.id} confidence=${f.confidence} outside finite [0,1]"
                }
                if (f.summary.length > 160) {
                    violations += "round=$i fact=${f.id} summary length=${f.summary.length} > 160"
                }
            }
            for (r in p.routines) {
                if (!r.confidence.isFinite() || r.confidence < 0.0 || r.confidence > 1.0) {
                    violations += "round=$i routine='${r.label.take(16)}' confidence=${r.confidence} outside finite [0,1]"
                }
            }
        }

        val explicit = memory.applyDreamResult(
            upserts = listOf(LongTermFact("explicit_bad", "preference", "长".repeat(400), 2.0, "MAIN")),
            pruneIds = emptySet(),
            record = DreamRecord(mode = "offline", summary = "explicit")
        )
        if (explicit != null) {
            val f = memory.profile.value.facts.firstOrNull { it.id == "explicit_bad" }
            if (f == null) {
                violations += "explicit upsert unexpectedly disappeared"
            } else {
                if (f.confidence > 1.0) {
                    violations += "applyDreamResult persisted confidence=${f.confidence} > 1.0 (MemoryStore.kt:199)"
                }
                if (f.summary.length > 160) {
                    violations += "applyDreamResult persisted summary length=${f.summary.length} > 160 (MemoryStore.kt:199)"
                }
            }
        }

        assertTrue(
            "MemoryStore fact/dream invariant violations:\n" +
                violations.take(15).joinToString("\n"),
            violations.isEmpty()
        )
    }

    @Test
    fun fuzzRuleBookProposalValidationAndLifecycle() {
        val dir = newTempDir()
        val store = JsonStore(dir)
        val book = RuleBook(store)
        book.seedIfEmpty(listOf(rule("base_rule")))
        val rnd = Random(3104L)
        val violations = mutableListOf<String>()

        val weirdIds = listOf("", " ", "\u0000", "../x", "😀😀", "r".repeat(300), "base_rule")
        val targets = listOf(
            "l1.haptics", "l1.", "l1.dnd", "l2.bridge", "world:lamp", "../l1.x",
            "l1.haptics/../x", "", "l1.haptics\u0000"
        )
        val verbs = listOf("tick", "", " ", "\u0000", "v".repeat(200))

        repeat(220) { i ->
            val op = PatchOp.entries[rnd.nextInt(PatchOp.entries.size)]
            val id = weirdIds[rnd.nextInt(weirdIds.size)]
            val malformed = rnd.nextInt(4) == 0
            val threshold = if (malformed) EXTREME_DOUBLES[rnd.nextInt(EXTREME_DOUBLES.size)]
            else listOf(-10.0, 0.0, 25.0, 80.0, 1e12)[rnd.nextInt(5)]
            val cooldown = if (malformed) EXTREME_LONGS[rnd.nextInt(EXTREME_LONGS.size)]
            else listOf(0L, 1L, 60_000L)[rnd.nextInt(3)]
            val target = targets[rnd.nextInt(targets.size)]
            val verb = verbs[rnd.nextInt(verbs.size)]
            val state = if (rnd.nextBoolean()) RuleState.ACTIVE else RuleState.DORMANT
            val r = ReflexRule(
                id = if (rnd.nextInt(6) == 0) mutateString(rnd, i).take(40) else id,
                title = mutateString(rnd, i).take(50),
                topic = if (rnd.nextInt(8) == 0) " " else "fixture.level",
                condition = RuleCondition(
                    key = if (rnd.nextInt(6) == 0) "" else listOf("fixture.level.level", "lux")[rnd.nextInt(2)],
                    op = CompareOp.entries[rnd.nextInt(CompareOp.entries.size)],
                    threshold = threshold
                ),
                actions = if (rnd.nextInt(7) == 0) emptyList()
                else listOf(ActionCommand(target, verb)),
                cooldownMs = cooldown,
                state = state
            )
            val patchId = if (rnd.nextInt(6) == 0) r.id else id
            val ruleForPatch = if (op == PatchOp.ADD || op == PatchOp.MODIFY) r
            else if (rnd.nextBoolean()) r else null
            val patches = if (rnd.nextInt(15) == 0) emptyList()
            else listOf(RulePatch(op, patchId, ruleForPatch))
            val proposal = RuleProposal(
                id = if (rnd.nextInt(12) == 0) "" else "p_${i}_" + (if (rnd.nextInt(5) == 0) mutateString(rnd, i).take(12) else rnd.nextInt(1000)),
                title = mutateString(rnd, i).take(80),
                rationale = mutateString(rnd, i + 1).take(100),
                patches = patches,
                status = if (rnd.nextBoolean()) ProposalStatus.APPROVED else ProposalStatus.PENDING
            )

            val before = book.state.value
            val result = book.propose(proposal)
            if (result.isSuccess) {
                val accepted = result.getOrThrow()
                if (accepted.status != ProposalStatus.PENDING) {
                    violations += "round=$i propose did not force PENDING status"
                }
                for (patch in accepted.patches) {
                    val pr = patch.rule ?: continue
                    for (a in pr.actions) {
                        if (a.target == "l1." || a.target.contains("..") ||
                            a.target.contains('\u0000') || a.verb.isBlank()
                        ) {
                            violations += "round=$i accepted malformed action target='${a.target}' verb='${a.verb}'"
                        }
                    }
                    if (pr.condition.key.isBlank()) {
                        violations += "round=$i accepted blank condition.key for rule=${pr.id}"
                    }
                }
                if (rnd.nextInt(3) == 0) {
                    val ok = book.approve(accepted.id)
                    if (ok) {
                        val st = book.state.value
                        if (st.proposals.none { it.id == accepted.id && it.status == ProposalStatus.APPROVED }) {
                            violations += "round=$i approve did not mark proposal APPROVED"
                        }
                        if (st.version <= before.version) {
                            violations += "round=$i approve did not bump version above ${before.version}"
                        }
                    }
                } else if (rnd.nextInt(7) == 0) {
                    val ok = book.reject(accepted.id)
                    if (ok && book.state.value.proposals.none { it.id == accepted.id && it.status == ProposalStatus.REJECTED }) {
                        violations += "round=$i reject did not mark proposal REJECTED"
                    }
                }
            } else if (book.state.value != before) {
                violations += "round=$i failed propose mutated state for id='$id'"
            }

            if (i % 11 == 0) {
                val cur = book.state.value
                if (cur.rules.isNotEmpty()) {
                    val rid = cur.rules[rnd.nextInt(cur.rules.size)].id
                    val targetState = if (rnd.nextBoolean()) RuleState.ACTIVE else RuleState.DORMANT
                    val ok = book.setRuleState(rid, targetState)
                    if (ok && book.state.value.rules.none { it.id == rid && it.state == targetState }) {
                        violations += "round=$i setRuleState did not update rule=$rid"
                    }
                }
                if (cur.snapshots.isNotEmpty() && rnd.nextBoolean()) {
                    val snap = cur.snapshots[rnd.nextInt(cur.snapshots.size)]
                    val beforeRb = book.state.value
                    val ok = book.rollbackTo(snap.version)
                    if (ok) {
                        val afterRb = book.state.value
                        if (afterRb.rules != snap.rules) {
                            violations += "round=$i rollbackTo(${snap.version}) did not restore snapshot rules"
                        }
                        if (afterRb.version <= beforeRb.version) {
                            violations += "round=$i rollbackTo did not bump version"
                        }
                    }
                }
            }

            val st = book.state.value
            if (st.proposals.size > 30) violations += "round=$i proposals=${st.proposals.size} > 30"
            if (st.snapshots.size > 20) violations += "round=$i snapshots=${st.snapshots.size} > 20"
        }

        val badTargetRule = rule("bad_target", target = "l1.")
        val r1 = book.propose(
            RuleProposal("bad_target_prop", "t", "r", listOf(RulePatch(PatchOp.ADD, "bad_target", badTargetRule)))
        )
        if (r1.isSuccess) violations += "validChanges accepted action target 'l1.' (RuleBook.kt:160-162)"

        val blankKeyRule = rule("bad_key", conditionKey = "")
        val r2 = book.propose(
            RuleProposal("bad_key_prop", "t", "r", listOf(RulePatch(PatchOp.ADD, "bad_key", blankKeyRule)))
        )
        if (r2.isSuccess) violations += "validChanges accepted blank condition.key (RuleBook.kt:160-162)"

        val reloaded = RuleBook(store)
        if (reloaded.state.value != book.state.value) {
            violations += "RuleBook state diverged from persisted store after fuzz lifecycle"
        }

        assertTrue(
            "RuleBook invariant violations:\n" +
                violations.take(15).joinToString("\n"),
            violations.isEmpty()
        )
    }

    @Test
    fun fuzzRulePatchJsonAndExtremeVersionOverflow() {
        val rnd = Random(3105L)
        val violations = mutableListOf<String>()

        val baseRule = rule("r1")
        val baseState = RuleBookState(
            version = 7,
            seeded = true,
            rules = listOf(baseRule),
            proposals = listOf(
                RuleProposal(
                    "p1", "title", "why",
                    listOf(RulePatch(PatchOp.ADD, "r1", baseRule), RulePatch(PatchOp.WAKE, "r2"))
                )
            ),
            snapshots = listOf(RuleSnapshot(7, listOf(baseRule), "s"))
        )
        val baseJson = CoreJson.encodeToString(RuleBookState.serializer(), baseState)

        repeat(240) { i ->
            val idx = if (baseJson.isEmpty()) 0 else rnd.nextInt(baseJson.length)
            val mutated = when (i % 8) {
                0 -> baseJson.substring(0, idx) + mutateString(rnd, i) + baseJson.substring(idx)
                1 -> baseJson.replaceFirst("{", "{".repeat(1 + rnd.nextInt(40)))
                2 -> baseJson.substring(0, idx)
                3 -> baseJson + "\u0000" + mutateString(rnd, i)
                4 -> "{\"version\":${EXTREME_LONGS[rnd.nextInt(EXTREME_LONGS.size)]}}"
                5 -> "{\"rules\":[null],\"proposals\":\"bad\",\"snapshots\":[{\"version\":\"x\"}]}"
                6 -> "{\"version\":${EXTREME_DOUBLES[rnd.nextInt(EXTREME_DOUBLES.size)]},\"seeded\":true}"
                else -> listOf(
                    "{}", "[]", "null", "{\"patches\":[{\"op\":\"BOGUS\"}]}",
                    "{\"version\":7,\"rules\":[{\"id\":\"r\",\"condition\":{\"threshold\":1e999}}]}",
                    "{\"version\":7,\"rules\":[{\"id\":\"r\",\"condition\":{\"threshold\":NaN}}]}",
                    "{\"version\":7,\"extra\":\"${jsonEscape(mutateString(rnd, i))}\"}"
                )[rnd.nextInt(7)]
            }
            val decoded = runCatching { CoreJson.decodeFromString(RuleBookState.serializer(), mutated) }
            decoded.onSuccess { st ->
                val enc = runCatching { CoreJson.encodeToString(RuleBookState.serializer(), st) }
                if (enc.isSuccess) {
                    val re = runCatching { CoreJson.decodeFromString(RuleBookState.serializer(), enc.getOrThrow()) }
                    if (re.getOrNull() != st) {
                        violations += "round=$i RuleBookState round-trip mismatch"
                    }
                }
            }
        }

        repeat(220) { i ->
            val ruleId = roundTripString(rnd, i).take(40)
            val proposal = RuleProposal(
                id = roundTripString(rnd, i).take(80),
                title = roundTripString(rnd, i + 1).take(120),
                rationale = roundTripString(rnd, i + 2).take(120),
                patches = listOf(
                    RulePatch(
                        PatchOp.ADD,
                        roundTripString(rnd, i + 3).take(40),
                        rule(
                            id = ruleId,
                            target = roundTripString(rnd, i + 4).take(20),
                            verb = roundTripString(rnd, i + 5).take(20),
                            threshold = FINITE_DOUBLES[rnd.nextInt(FINITE_DOUBLES.size)],
                            cooldownMs = EXTREME_LONGS[rnd.nextInt(EXTREME_LONGS.size)]
                        )
                    ),
                    RulePatch(PatchOp.WAKE, roundTripString(rnd, i + 6).take(40), null)
                ),
                origin = RuleOrigin.entries[rnd.nextInt(RuleOrigin.entries.size)],
                status = ProposalStatus.entries[rnd.nextInt(ProposalStatus.entries.size)],
                createdAt = EXTREME_LONGS[rnd.nextInt(EXTREME_LONGS.size)]
            )
            val encoded = runCatching { CoreJson.encodeToString(RuleProposal.serializer(), proposal) }
            if (encoded.isFailure) {
                violations += "round=$i finite RuleProposal failed to encode: ${encoded.exceptionOrNull()}"
            } else {
                val decoded = runCatching {
                    CoreJson.decodeFromString(RuleProposal.serializer(), encoded.getOrThrow())
                }
                if (decoded.getOrNull() != proposal) {
                    violations += "round=$i RuleProposal round-trip mismatch"
                }
            }
        }

        val dir = newTempDir()
        val store = JsonStore(dir)
        val seedRule = rule("base")
        for (v in listOf(Int.MAX_VALUE, Int.MAX_VALUE - 1, Int.MIN_VALUE, -1, 0)) {
            val initial = RuleBookState(
                version = v,
                seeded = true,
                rules = listOf(seedRule),
                snapshots = listOf(RuleSnapshot(v, listOf(seedRule), "factory"))
            )
            if (!store.write("rulebook", RuleBookState.serializer(), initial)) {
                violations += "failed to seed rulebook version=$v"
                continue
            }
            val book = RuleBook(store)
            val p = RuleProposal("pv_$v", "t", "r", listOf(RulePatch(PatchOp.DORMANT, "base")))
            val proposed = book.propose(p)
            if (proposed.isSuccess) {
                val beforeV = book.state.value.version
                val ok = book.approve(p.id)
                if (ok) {
                    val afterV = book.state.value.version
                    if (afterV <= beforeV) {
                        violations += "version overflow on approve: $beforeV -> $afterV (RuleBook.kt:83)"
                    }
                }
            }
        }

        assertTrue(
            "RulePatch/RuleBook serialization and extreme version violations:\n" +
                violations.take(15).joinToString("\n"),
            violations.isEmpty()
        )
    }

    @Test
    fun fuzzRuleSynthesizerMalformedLlmResponses() = runTest {
        val dir = newTempDir()
        val store = JsonStore(dir)
        val bus = SignalBus()
        val habitLog = HabitLogStore(store, bus)
        val actuator = object : Actuator {
            override val id: String = "l1.haptics"
            override val tier: CapabilityTier = CapabilityTier.L1_STANDARD
            override val title: String = "Haptics"
            override fun available(): Boolean = true
            override suspend fun execute(command: ActionCommand): ActuatorResult = ActuatorResult.Done("ok")
        }
        val actuators = ActuatorHub(
            bus, WorldHub(), DisabledL2Bridge, { false }, listOf(actuator)
        )
        val tuner = AdaptiveTuner(store, bus)
        val ruleBook = RuleBook(store)
        ruleBook.seedIfEmpty(listOf(rule("base")))
        val provider = ScriptedProvider()
        val router = BrainRouter(provider, provider)
        var allow = true
        val synthesizer = RuleSynthesizer(bus, habitLog, actuators, tuner, ruleBook, router) { allow }
        val rnd = Random(3106L)
        val violations = mutableListOf<String>()

        repeat(220) { i ->
            if (i == 0) {
                allow = false
                provider.raw = validDraftJson("denied_rule", "t", "r", "l1.haptics", "tick", 30.0)
                val denied = runCatching { synthesizer.synthesize() }
                if (denied.getOrNull()?.isSuccess == true) {
                    violations += "allowCloud=false returned success"
                }
                allow = true
            }

            val raw = when (i % 8) {
                0 -> validDraftJson(
                    ruleId = "r_$i",
                    title = mutateString(rnd, i).take(60),
                    rationale = mutateString(rnd, i + 1).take(80),
                    target = "l1.haptics",
                    verb = "tick",
                    threshold = FINITE_DOUBLES[rnd.nextInt(FINITE_DOUBLES.size)]
                )
                1 -> "```json\n" + validDraftJson(
                    "r_$i", "t", "r", "l1.haptics", "tick", 25.0
                ) + "\n```" + mutateString(rnd, i).take(40)
                2 -> "<think>secret chain</think><mood:calm>" + validDraftJson(
                    "r_$i", "t", "r", "l1.haptics", "tick", 25.0
                )
                3 -> "not json " + mutateString(rnd, i).take(120)
                4 -> {
                    val target = listOf("l1.haptics", "l1.", "l2.bridge", "world:lamp", "l1.haptics/../x", "")[rnd.nextInt(6)]
                    "{\"title\":\"x\",\"patches\":[{\"op\":\"ADD\",\"ruleId\":\"r_$i\"," +
                        "\"rule\":{\"id\":\"r_$i\",\"title\":\"t\",\"topic\":\"fixture.level\"," +
                        "\"condition\":{\"key\":\"k\",\"op\":\"GT\",\"threshold\":1.0}," +
                        "\"actions\":[{\"target\":\"${jsonEscape(target)}\",\"verb\":\"tick\"}]}}]}"
                }
                5 -> {
                    val dormantId = listOf("", "base", "../x", "\u0000")[rnd.nextInt(4)]
                    "{\"title\":\"t\",\"rationale\":\"r\",\"patches\":[{\"op\":\"DORMANT\",\"ruleId\":\"${jsonEscape(dormantId)}\"}]}"
                }
                6 -> "{\"title\":\"deep\",\"patches\":" + "[".repeat(20 + rnd.nextInt(60)) +
                    "{\"op\":\"ADD\",\"ruleId\":\"r_$i\"}" + "]".repeat(20)
                else -> listOf(
                    "", "{}", "{\"patches\":[]}",
                    "{\"patches\":[{\"op\":\"MODIFY\",\"ruleId\":\"r_$i\"}]}",
                    "{\"title\":\"t\",\"patches\":[{\"op\":\"WAKE\",\"ruleId\":\"base\"}]}",
                    "{\"patches\":null}", "{\"title\":null,\"patches\":null}",
                    "{\"title\":\"${jsonEscape(mutateString(rnd, i).take(80))}\",\"rationale\":\"r\",\"patches\":[{\"op\":\"MODIFY\",\"ruleId\":\"r_$i\",\"rule\":{\"id\":\"r_$i\",\"title\":\"t\",\"topic\":\"fixture.level\",\"condition\":{\"key\":\"k\",\"op\":\"GT\",\"threshold\":NaN},\"actions\":[{\"target\":\"l1.haptics\",\"verb\":\"tick\"}]}}]}"
                )[rnd.nextInt(8)]
            }
            provider.raw = raw
            val beforeState = ruleBook.state.value
            val call = runCatching { synthesizer.synthesize() }
            if (call.isFailure) {
                violations += "round=$i synthesize threw uncaught ${call.exceptionOrNull()}"
                return@repeat
            }
            val result = call.getOrThrow()
            if (result.isSuccess) {
                val proposal = result.getOrThrow()
                if (proposal.status != ProposalStatus.PENDING) {
                    violations += "round=$i synthesized proposal status=${proposal.status}"
                }
                if (proposal.patches.isEmpty()) {
                    violations += "round=$i synthesized proposal has empty patches"
                }
                for (patch in proposal.patches) {
                    val r = patch.rule ?: continue
                    for (a in r.actions) {
                        if (a.target != "l1.haptics") {
                            violations += "round=$i accepted disallowed target '${a.target}'"
                        }
                        if (r.origin != RuleOrigin.EMERGED) {
                            violations += "round=$i accepted non-EMERGED origin=${r.origin}"
                        }
                    }
                }
                if (ruleBook.state.value.proposals.none { it.id == proposal.id }) {
                    violations += "round=$i proposal not persisted in RuleBook"
                }
                if (ruleBook.state.value.proposals.size > 30) {
                    violations += "round=$i RuleBook proposals=${ruleBook.state.value.proposals.size} > 30"
                }
            } else if (ruleBook.state.value != beforeState) {
                violations += "round=$i failed synthesize mutated RuleBook state"
            }
        }

        allow = false
        val callsBefore = provider.calls
        val denied = runCatching { synthesizer.synthesize() }
        if (denied.getOrNull()?.isSuccess == true) {
            violations += "allowCloud=false returned success at end"
        }
        if (provider.calls != callsBefore) {
            violations += "router called despite allowCloud=false"
        }
        allow = true
        val eligible = runCatching { synthesizer.synthesizeIfEligible() }
        if (eligible.isFailure) {
            violations += "synthesizeIfEligible threw uncaught ${eligible.exceptionOrNull()}"
        } else if (eligible.getOrNull() != null) {
            violations += "synthesizeIfEligible ignored zero-event habit log threshold"
        }

        assertTrue(
            "RuleSynthesizer fuzz violations:\n" +
                violations.take(15).joinToString("\n"),
            violations.isEmpty()
        )
    }

    @Test
    fun staticAuditMarker() {
        assertEquals(4, PatchOp.entries.size)
        assertEquals(3, ProposalStatus.entries.size)
        assertEquals(PatchOp.ADD, PatchOp.valueOf("ADD"))
        val proposal = RuleProposal("id", "title", "rationale", emptyList())
        assertEquals(ProposalStatus.PENDING, proposal.status)
        assertEquals(RuleOrigin.EMERGED, proposal.origin)
        assertTrue(proposal.createdAt > 0L)
        val patch = RulePatch(PatchOp.WAKE, "r1")
        assertNull(patch.rule)
        val snapshot = RuleSnapshot(1, emptyList(), "reason")
        assertEquals(1, snapshot.version)
        assertTrue(snapshot.createdAt > 0L)
        // Static audit marker: RuleSynthesizer path is exercised by runTest above without Android Framework.
    }
}
