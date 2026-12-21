// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.actuator.ComfortState
import io.sunaro.app.core.brain.BrainConfig
import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSourceKind
import io.sunaro.app.core.hub.*
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.HistoryCipher
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.math.BigInteger
import java.nio.file.Files
import java.util.Base64
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random

/**
 * T27_CoreHub_3 fuzz suite: PolicyStudy, HubReflex, HubVault, MobileHub,
 * plus a static audit marker for the Android-dependent HubRuntime.
 *
 * Android Framework classes are never instantiated here. JsonStore and
 * HistoryCipher are exercised through their Android-free JVM constructors.
 */
class Fuzz_T27_CoreHub_3_Test {

    private companion object {
        const val SEED_POLICY = 0x27C001
        const val SEED_POLICY_SM = 0x27C002
        const val SEED_REFLEX = 0x27C003
        const val SEED_REFLEX_CLOCK = 0x27C004
        const val SEED_VAULT = 0x27C005
        const val SEED_HUB = 0x27C006
        const val SEED_HUB_FLOW = 0x27C007
        const val BASE_NOW = 1_800_000_000_000L

        val EXTREME_LONGS = longArrayOf(
            Long.MIN_VALUE, Long.MIN_VALUE + 1, Long.MIN_VALUE + 5, Long.MIN_VALUE + 7,
            -1L, 0L, 1L, 86_400_000L, Long.MAX_VALUE - 50_000L, Long.MAX_VALUE - 1, Long.MAX_VALUE
        )
        val EXTREME_INTS = intArrayOf(
            Int.MIN_VALUE, Int.MIN_VALUE + 1, -1024, -1, 0, 1, 2, 3, 6, 9, 12, 30,
            127, 1024, Int.MAX_VALUE - 1, Int.MAX_VALUE
        )
        val EXTREME_DOUBLES = doubleArrayOf(
            Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
            Double.MIN_VALUE, -Double.MAX_VALUE, Double.MAX_VALUE,
            -40.0, -1.0, 0.0, 1.0, 5.0, 10.0, 20.0, 42.0, 100.0, 101.0
        )
        val NASTY_TOKENS = listOf(
            "", " ", "\t", "\n", "\r\n", "\u0000", "\u0001\u0007\u001b", "\u007f",
            "\u3000", "\u202E", "\u202A\u200F", "\u200B", "\uFEFF", "\uFFFD",
            "😀", "👨‍👩‍👧‍👦", "\uD83D", "\uDE00", "a\uD83D", "\uDE00b",
            "验证码", "密码", "口令", "密钥", "银行卡", "otp", "token", "1234", "１２３４",
            "../../etc/passwd", "..\\..\\windows\\system32", "://", "http://[::1",
            "%%%", "https://evil.example/x", "www.example.com", "null", "[]", "{}",
            "今天 18:00", "请回复确认", "已取消", "改到明天 10:00", "😀😀😀"
        )
        val DEST_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-"
        val TOPICS_LIST = listOf(
            Topics.HW_BATTERY, Topics.HW_SENSOR, Topics.HW_AUDIO_ROUTE,
            Topics.INFO_NOTIFICATION, Topics.INFO_TRANSCRIPT, Topics.WORLD_NFC_TAG,
            "", " ", "hw.battery\u0000", "HW.SENSOR", "hw.sensor/../../x", "😀"
        )
        val VALUE_KEYS = listOf(
            "level", "tempC", "charging", "faceDown", "lux", "near", "connected",
            "unknown", "", "LUX", "face\u0000down"
        )
    }

    private fun note(findings: MutableList<String>, tag: String, detail: String) {
        if (findings.count { it.startsWith("[$tag]") } < 2) findings += "[$tag] $detail"
    }

    private fun <T> Random.pick(items: List<T>): T = items[nextInt(items.size)]
    private fun Random.pickLong(): Long = EXTREME_LONGS[nextInt(EXTREME_LONGS.size)]
    private fun Random.extremeLong(): Long = if (nextInt(4) < 3) pickLong() else nextLong()
    private fun Random.pickInt(): Int = EXTREME_INTS[nextInt(EXTREME_INTS.size)]
    private fun Random.extremeInt(): Int = if (nextInt(4) < 3) pickInt() else nextInt()
    private fun Random.pickDouble(): Double = EXTREME_DOUBLES[nextInt(EXTREME_DOUBLES.size)]
    private fun Random.pickScene(): Scene = Scene.entries[nextInt(Scene.entries.size)]
    private fun Random.pickDecision(): Decision = Decision.entries[nextInt(Decision.entries.size)]
    private fun Random.pickSearch(): Search = Search.entries[nextInt(Search.entries.size)]
    private fun Random.pickOutcome(): Outcome = Outcome.entries[nextInt(Outcome.entries.size)]

    private fun Random.randomString(maxLen: Int, nastyRatio: Int = 3): String {
        val target = if (maxLen <= 0) 0 else nextInt(maxLen + 1)
        val sb = StringBuilder()
        var guard = 0
        while (sb.length < target && guard < target + 8) {
            guard++
            if (nextInt(10) < nastyRatio) {
                sb.append(NASTY_TOKENS[nextInt(NASTY_TOKENS.size)])
            } else {
                sb.append(nextInt(0x20, 0x7F).toChar())
            }
            if (sb.length > maxLen) return sb.substring(0, maxLen)
        }
        return sb.toString()
    }

    private fun Random.destination(): String =
        buildString { repeat(43) { append(DEST_CHARS[nextInt(DEST_CHARS.length)]) } }

    private fun isFreshWindow(signalAt: Long, now: Long, ttl: Long): Boolean {
        if (signalAt <= 0L) return false
        val delta = BigInteger.valueOf(now).subtract(BigInteger.valueOf(signalAt))
        return delta >= BigInteger.ZERO && delta <= BigInteger.valueOf(ttl)
    }

    private fun Random.validPolicy(decision: Decision): Policy {
        val steps = (decision.range.last - decision.range.first) / decision.step + 1
        return Policy(decision.range.first + nextInt(steps) * decision.step, pickSearch())
    }

    private fun Random.validStudy(decision: Decision, maxRound: Boolean = false): Study = Study(
        decision = decision,
        current = validPolicy(decision),
        previous = if (nextBoolean()) validPolicy(decision) else null,
        round = if (maxRound) Long.MAX_VALUE - 1 else nextLong(1L, 1_000_000L),
        labels = List(nextInt(0, Study.TOTAL + 1)) {
            Label(nextInt(0, decision.featureMax + 1), nextBoolean())
        },
        lastFailed = nextBoolean()
    )

    private fun Random.validHubConfig(): HubConfig {
        val grants = mutableSetOf<Scene>()
        if (nextBoolean()) grants += Scene.INBOX
        if (Scene.INBOX in grants) {
            if (nextBoolean()) grants += Scene.CONTENT
            if (nextBoolean()) grants += Scene.PRIORITY
            if (Scene.CONTENT in grants && nextBoolean()) grants += Scene.FOLLOW
        }
        if (nextBoolean()) grants += Scene.MISSED
        for (scene in listOf(Scene.READING, Scene.AUDIO, Scene.LEARNING, Scene.CALENDAR, Scene.MEDIA)) {
            if (nextBoolean()) grants += scene
        }
        val since = if (Scene.INBOX in grants) nextLong(1L, 10_000L) else 0L
        val contentSince = if (Scene.CONTENT in grants) since else 0L
        val followSince = if (Scene.FOLLOW in grants) contentSince else 0L
        val missedSince = if (Scene.MISSED in grants) 1L else 0L
        val cloud = if (Scene.CONTENT in grants && nextBoolean()) {
            HubCloudGrant(destination(), contentSince + nextInt(0, 5), Allowance.entries[nextInt(Allowance.entries.size)])
        } else null
        return HubConfig(
            schema = 1,
            grants = grants,
            paused = nextBoolean(),
            since = since,
            contentSince = contentSince,
            followSince = followSince,
            missedSince = missedSince,
            cloud = cloud
        )
    }

    private fun Random.mutateText(base: String): String {
        var value = base
        repeat(nextInt(1, 5)) {
            value = when (nextInt(7)) {
                0 -> if (value.isEmpty()) value else value.substring(0, nextInt(value.length))
                1 -> if (value.isEmpty()) value else {
                    val a = nextInt(value.length)
                    val b = nextInt(a, value.length + 1)
                    value.removeRange(a, b)
                }
                2 -> {
                    val pos = nextInt(value.length + 1)
                    value.substring(0, pos) + NASTY_TOKENS[nextInt(NASTY_TOKENS.size)] + value.substring(pos)
                }
                3 -> {
                    val pos = nextInt(value.length + 1)
                    value.substring(0, pos) + nextInt(0, 0x20).toChar() + value.substring(pos)
                }
                4 -> value.replace("\"", "'")
                5 -> value + value.take(minOf(value.length, nextInt(0, 20)))
                else -> {
                    val pos = nextInt(value.length + 1)
                    value.substring(0, pos) + '"' + value.substring(pos)
                }
            }
        }
        return value
    }

    private fun sampleTarget(): HubTarget =
        HubTarget.from(BrainConfig(endpoint = "https://api.example.com/v1", model = "sample-model"))!!

    private fun fakeCipher(key: ByteArray = ByteArray(32) { (it * 7 + 3).toByte() }) =
        HistoryCipher { SecretKeySpec(key, "AES") }

    private fun vaultJson(tasks: List<SavedTask>): String =
        CoreJson.encodeToString(ListSerializer(SavedTask.serializer()), tasks)

    private fun vaultEnvelope(
        cipher: HistoryCipher,
        clearJson: String,
        format: Int = 1,
        rawPayload: String? = null
    ): String {
        val payload = rawPayload ?: Base64.getEncoder().encodeToString(
            cipher.seal(HubVault.FILE, clearJson.toByteArray(Charsets.UTF_8))
        )
        return """{"format":$format,"payload":"$payload"}"""
    }

    private fun vaultFile(dir: File): File = File(dir, "${HubVault.FILE}.json")
    private fun configFile(dir: File): File = File(dir, "mobile_hub_v1.json")
    private fun deniedFile(dir: File): File = File(dir, "mobile_hub_revoked.json")

    // ---------------------------------------------------------------------
    // 1. PolicyStudy: validation, prediction, fitting and Errors arithmetic
    // ---------------------------------------------------------------------
    @Test
    fun fuzzPolicyStudyValidationAndArithmetic() {
        val rnd = Random(SEED_POLICY)
        val findings = mutableListOf<String>()

        repeat(400) { round ->
            val decision = rnd.pickDecision()
            val threshold = rnd.extremeInt()
            val policy = Policy(threshold, rnd.pickSearch())
            val expectedAccepts = threshold in decision.range &&
                (threshold - decision.range.first) % decision.step == 0
            val acceptsRes = runCatching { decision.accepts(policy) }
            acceptsRes.exceptionOrNull()?.let {
                note(findings, "accepts-threw", "round=$round decision=$decision policy=$policy ${it::class.java.name}:${it.message}")
            }
            if (acceptsRes.getOrNull() != expectedAccepts) {
                note(findings, "accepts-mismatch", "round=$round decision=$decision threshold=$threshold got=${acceptsRes.getOrNull()} expected=$expectedAccepts")
            }

            val value = rnd.extremeInt()
            val probeThreshold = rnd.extremeInt()
            val expectedPredict = when (decision) {
                Decision.READING -> value < probeThreshold
                Decision.PRIORITY -> value >= probeThreshold
            }
            if (runCatching { decision.predict(value, probeThreshold) }.getOrNull() != expectedPredict) {
                note(findings, "predict-mismatch", "round=$round decision=$decision value=$value threshold=$probeThreshold")
            }

            val cur = if (rnd.nextInt(3) == 0) Policy(rnd.extremeInt(), rnd.pickSearch()) else rnd.validPolicy(decision)
            val prev = when (rnd.nextInt(3)) {
                0 -> null
                1 -> Policy(rnd.extremeInt(), rnd.pickSearch())
                else -> rnd.validPolicy(decision)
            }
            val labelCount = if (rnd.nextInt(5) == 0) rnd.nextInt(0, 20) else rnd.nextInt(0, Study.TOTAL + 2)
            val labels = List(labelCount) {
                Label(
                    if (rnd.nextInt(5) == 0) rnd.extremeInt() else rnd.nextInt(-2, decision.featureMax + 3),
                    rnd.nextBoolean()
                )
            }
            val roundValue = if (rnd.nextInt(4) == 0) rnd.extremeLong() else longArrayOf(-1L, 0L, 1L, 2L, Long.MAX_VALUE - 1, Long.MAX_VALUE)[rnd.nextInt(6)]
            val study = Study(decision, cur, prev, roundValue, labels, rnd.nextBoolean())

            val expectedValid = roundValue in 1 until Long.MAX_VALUE &&
                decision.accepts(cur) && (prev == null || decision.accepts(prev)) &&
                labels.size <= Study.TOTAL && labels.all { it.value in 0..decision.featureMax }
            val validRes = runCatching { study.valid() }
            validRes.exceptionOrNull()?.let {
                note(findings, "study-valid-threw", "round=$round ${it::class.java.name}:${it.message}")
            }
            if (validRes.getOrNull() != expectedValid) {
                note(findings, "study-valid-mismatch", "round=$round expected=$expectedValid actual=${validRes.getOrNull()} rv=$roundValue labels=${labels.size}")
            }

            val candidatesRes = runCatching { study.candidates() }
            candidatesRes.exceptionOrNull()?.let {
                note(findings, "candidates-threw", "round=$round labels=${labels.size} cur=$cur ${it::class.java.name}:${it.message}")
            }
            if (candidatesRes.isSuccess) {
                val pair = candidatesRes.getOrNull()
                if (labels.size < Study.FIT + Study.SELECT && pair != null) {
                    note(findings, "candidates-nonnull-short", "round=$round labels=${labels.size} pair=$pair")
                }
                if (labels.size >= Study.FIT + Study.SELECT && pair == null) {
                    note(findings, "candidates-null-long", "round=$round labels=${labels.size}")
                }
                if (pair != null) {
                    for (p in listOf(pair.first, pair.second)) {
                        if (!decision.accepts(p)) {
                            note(findings, "candidates-invalid-policy", "round=$round decision=$decision policy=$p")
                        }
                    }
                }
            }

            val reviewRes = runCatching { study.review() }
            reviewRes.exceptionOrNull()?.let {
                note(findings, "review-threw", "round=$round ${it::class.java.name}:${it.message}")
            }
            val trial = reviewRes.getOrNull()
            if (expectedValid && labels.size == Study.TOTAL && trial == null) {
                note(findings, "review-null-when-required", "round=$round labels=${labels.size}")
            }
            if (trial != null) {
                if (!decision.accepts(trial.proposed)) {
                    note(findings, "review-invalid-proposal", "round=$round proposal=${trial.proposed}")
                }
                if (trial.before.extra < 0 || trial.before.missed < 0 ||
                    trial.after.extra < 0 || trial.after.missed < 0 ||
                    trial.incumbentProposal.extra < 0 || trial.incumbentProposal.missed < 0
                ) {
                    note(findings, "review-negative-errors", "round=$round trial=$trial")
                }
                if (trial.passed && !trial.after.beats(trial.before)) {
                    note(findings, "review-passed-without-improvement", "round=$round trial=$trial")
                }
            }
        }

        repeat(250) {
            val e1 = Errors(rnd.extremeInt(), rnd.extremeInt())
            val e2 = Errors(rnd.extremeInt(), rnd.extremeInt())
            if (e1.extra >= 0 && e1.missed >= 0) {
                val mathTotal = e1.extra.toLong() + e1.missed.toLong()
                val expectedTotal = mathTotal.coerceAtMost(Int.MAX_VALUE.toLong())
                if (e1.total.toLong() != expectedTotal) {
                    note(
                        findings, "errors-total-overflow",
                        "Errors(extra=${e1.extra}, missed=${e1.missed}).total=${e1.total} expected=$expectedTotal math=$mathTotal"
                    )
                }
            }
            if (e1.extra >= 0 && e1.missed >= 0 && e2.extra >= 0 && e2.missed >= 0) {
                val mathBeats = e1.extra <= e2.extra && e1.missed <= e2.missed &&
                    (e1.extra.toLong() + e1.missed.toLong()) < (e2.extra.toLong() + e2.missed.toLong())
                val actual = runCatching { e1.beats(e2) }
                actual.exceptionOrNull()?.let { note(findings, "errors-beats-threw", "${e1} vs ${e2} $it") }
                if (actual.isSuccess && actual.getOrThrow() != mathBeats) {
                    note(
                        findings, "errors-beats-mismatch",
                        "e1=$e1(total=${e1.total}) e2=$e2(total=${e2.total}) actual=${actual.getOrThrow()} math=$mathBeats"
                    )
                }
            }
        }

        assertTrue("PolicyStudy validation findings:\n" + findings.joinToString("\n"), findings.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 2. PolicyStudy: observe/review/decide/undo state machine + boundaries
    // ---------------------------------------------------------------------
    @Test
    fun fuzzPolicyStudyObserveReviewStateMachine() {
        val rnd = Random(SEED_POLICY_SM)
        val findings = mutableListOf<String>()

        repeat(300) { outer ->
            val decision = rnd.pickDecision()
            var current = rnd.validStudy(decision)
            repeat(30) { step ->
                when (rnd.nextInt(4)) {
                    0 -> {
                        val label = Label(
                            if (rnd.nextInt(5) == 0) rnd.extremeInt() else rnd.nextInt(-2, decision.featureMax + 3),
                            rnd.nextBoolean()
                        )
                        val before = current
                        val res = runCatching { current.observe(label) }
                        res.exceptionOrNull()?.let {
                            note(findings, "observe-threw", "outer=$outer step=$step ${it::class.java.name}:${it.message}")
                        }
                        val next = res.getOrNull()
                        if (next != null) {
                            if (!next.valid()) {
                                note(findings, "observe-invalid", "outer=$outer step=$step beforeRound=${before.round} nextRound=${next.round} label=$label")
                            }
                            if (label.value !in 0..decision.featureMax) {
                                note(findings, "observe-accepted-out-of-range", "outer=$outer step=$step label=$label")
                            }
                            if (next.round != before.round && next.round != before.round + 1) {
                                note(findings, "observe-round-jump", "outer=$outer step=$step before=${before.round} after=${next.round}")
                            }
                            if (next.round == before.round) {
                                val saturatedFresh = before.round >= Study.MAX_ROUND && next.labels.isEmpty()
                                if (!saturatedFresh && next.labels.size != before.labels.size + 1) {
                                    note(findings, "observe-label-growth", "outer=$outer step=$step before=${before.labels.size} after=${next.labels.size}")
                                }
                            } else if (next.labels.isNotEmpty()) {
                                note(findings, "observe-fresh-not-empty", "outer=$outer step=$step labels=${next.labels.size}")
                            }
                            if (next.labels.size > Study.TOTAL) {
                                note(findings, "observe-too-many-labels", "outer=$outer step=$step labels=${next.labels.size}")
                            }
                            current = next
                        }
                    }
                    1 -> {
                        val expectedRound = when (rnd.nextInt(5)) {
                            0 -> current.round
                            1 -> current.round + 1
                            2 -> current.round - 1
                            3 -> Long.MAX_VALUE
                            else -> rnd.extremeLong()
                        }
                        val approve = rnd.nextBoolean()
                        val before = current
                        val review = runCatching { before.review() }
                        review.exceptionOrNull()?.let {
                            note(findings, "sm-review-threw", "outer=$outer step=$step ${it::class.java.name}:${it.message}")
                        }
                        val res = runCatching { before.decide(expectedRound, approve) }
                        res.exceptionOrNull()?.let {
                            note(findings, "decide-threw", "outer=$outer step=$step ${it::class.java.name}:${it.message}")
                        }
                        val next = res.getOrNull()
                        if (next != null) {
                            if (!next.valid()) {
                                note(findings, "decide-invalid", "outer=$outer step=$step round=${next.round} approve=$approve")
                            }
                            val expectedNextRound = if (before.round >= Study.MAX_ROUND) before.round else before.round + 1
                            if (next.round != expectedNextRound || next.labels.isNotEmpty()) {
                                note(findings, "decide-shape", "outer=$outer step=$step before=${before.round} after=${next.round} labels=${next.labels.size}")
                            }
                            val trial = review.getOrNull()
                            if (trial == null || !trial.passed || expectedRound != before.round) {
                                note(findings, "decide-null-contract", "outer=$outer step=$step expected=$expectedRound trial=$trial")
                            } else if (approve) {
                                if (next.current != trial.proposed || next.previous != before.current) {
                                    note(findings, "decide-approve-state", "outer=$outer step=$step next=$next trial=$trial")
                                }
                            } else if (next.current != before.current) {
                                note(findings, "decide-reject-changed-current", "outer=$outer step=$step before=${before.current} after=${next.current}")
                            }
                        } else if (review.getOrNull()?.passed == true && expectedRound == before.round) {
                            note(findings, "decide-unexpected-null", "outer=$outer step=$step approve=$approve")
                        }
                        current = next ?: before
                    }
                    2 -> {
                        val expectedRound = when (rnd.nextInt(5)) {
                            0 -> current.round
                            1 -> current.round + 1
                            2 -> current.round - 1
                            3 -> 0L
                            else -> rnd.extremeLong()
                        }
                        val before = current
                        val res = runCatching { before.undo(expectedRound) }
                        res.exceptionOrNull()?.let {
                            note(findings, "undo-threw", "outer=$outer step=$step ${it::class.java.name}:${it.message}")
                        }
                        val next = res.getOrNull()
                        val shouldSucceed = expectedRound == before.round && before.previous != null
                        if (next != null) {
                            if (!next.valid()) {
                                note(findings, "undo-invalid", "outer=$outer step=$step round=${next.round} expected=$expectedRound")
                            }
                            if (!shouldSucceed) {
                                note(findings, "undo-unexpected-result", "outer=$outer step=$step expectedRound=$expectedRound round=${before.round} prev=${before.previous}")
                            } else if (next.current != before.previous || next.previous != null ||
                                next.round != (if (before.round >= Study.MAX_ROUND) before.round else before.round + 1) ||
                                next.labels.isNotEmpty()
                            ) {
                                note(findings, "undo-state", "outer=$outer step=$step before=$before next=$next")
                            }
                        } else if (shouldSucceed) {
                            note(findings, "undo-unexpected-null", "outer=$outer step=$step round=${before.round}")
                        }
                        if (next != null) current = next
                    }
                    else -> {
                        val fresh = runCatching { current.fresh() }
                        fresh.exceptionOrNull()?.let {
                            note(findings, "fresh-threw", "outer=$outer step=$step ${it::class.java.name}:${it.message}")
                        }
                        fresh.getOrNull()?.let { value ->
                            if (!value.valid()) {
                                note(findings, "fresh-invalid", "outer=$outer step=$step beforeRound=${current.round} afterRound=${value.round}")
                            }
                            if (value.labels.isNotEmpty() || value.lastFailed) {
                                note(findings, "fresh-not-reset", "outer=$outer step=$step value=$value")
                            }
                            current = value
                        }
                        if (rnd.nextInt(4) == 0) current = rnd.validStudy(decision, maxRound = rnd.nextInt(10) == 0)
                    }
                }
            }
        }

        // Explicit round overflow boundaries in PolicyStudy.
        val freshAtMax = Study(Decision.READING, round = Long.MAX_VALUE - 1)
        if (!freshAtMax.valid()) {
            findings += "[generator-invalid] Study(round=Long.MAX_VALUE-1).valid() == false"
        }
        val freshResult = freshAtMax.fresh()
        if (!freshResult.valid()) {
            findings += "REPRO Study.fresh() overflows round at Long.MAX_VALUE-1 -> round=${freshResult.round} valid=false"
        }

        val undoAtMax = Study(Decision.READING, Policy(12), Policy(10), Long.MAX_VALUE - 1)
        val undoResult = undoAtMax.undo(Long.MAX_VALUE - 1)
        if (undoResult == null || !undoResult.valid()) {
            findings += "REPRO Study.undo() at round=Long.MAX_VALUE-1 -> result=$undoResult round=${undoResult?.round}"
        }

        val observeAtMax = Study(
            Decision.READING, Policy(12), null, Long.MAX_VALUE - 1,
            List(Study.TOTAL - 1) { Label(5, true) }, false
        )
        val observeResult = observeAtMax.observe(Label(5, true))
        if (observeResult == null || !observeResult.valid()) {
            findings += "REPRO Study.observe() failed-review fresh overflows at round=Long.MAX_VALUE-1 -> round=${observeResult?.round} valid=${observeResult?.valid()}"
        }

        // Find a deterministic passing review to verify decide/undo invariants.
        var passing: Study? = null
        val finder = Random(0x2710AA)
        for (i in 0 until 10_000) {
            val candidate = Study(
                Decision.READING,
                labels = List(Study.TOTAL) { Label(finder.nextInt(0, Decision.READING.featureMax + 1), finder.nextBoolean()) }
            )
            if (candidate.review()?.passed == true) {
                passing = candidate
                break
            }
        }
        assertNotNull("deterministic passing Study must be found", passing)
        if (passing != null) {
            val trial = passing.review()!!
            val approved = passing.decide(passing.round, true)
            if (approved == null || !approved.valid() || approved.current != trial.proposed ||
                approved.previous != passing.current || approved.round != passing.round + 1
            ) {
                findings += "REPRO Study.decide(approve=true) invariant broken: study=$passing approved=$approved"
            }
            val rejected = passing.decide(passing.round, false)
            if (rejected == null || !rejected.valid() || rejected.current != passing.current ||
                rejected.round != passing.round + 1
            ) {
                findings += "REPRO Study.decide(approve=false) invariant broken: study=$passing rejected=$rejected"
            }
            val maxPassing = passing.copy(round = Long.MAX_VALUE - 1)
            val approvedAtMax = maxPassing.decide(maxPassing.round, true)
            if (approvedAtMax == null || !approvedAtMax.valid()) {
                findings += "REPRO Study.decide(approve=true) at round=Long.MAX_VALUE-1 -> round=${approvedAtMax?.round} valid=${approvedAtMax?.valid()}"
            }
            val undoPassing = Study(
                Decision.READING, passing.current, passing.previous ?: Policy(10), round = 5L
            )
            val undone = undoPassing.undo(5L)
            if (undone?.current != undoPassing.previous || undone?.previous != null) {
                findings += "REPRO Study.undo() failed normal rollback: before=$undoPassing after=$undone"
            }
        }

        assertTrue("PolicyStudy state-machine findings:\n" + findings.joinToString("\n"), findings.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 3. HubReflex: mutated hardware signals + invariants
    // ---------------------------------------------------------------------
    @Test
    fun fuzzHubReflexSignalsAndStateMachine() {
        val rnd = Random(SEED_REFLEX)
        val findings = mutableListOf<String>()
        val config = HubConfig(
            grants = setOf(Scene.INBOX, Scene.READING, Scene.LEARNING, Scene.AUDIO),
            since = 1L
        )

        repeat(450) { outer ->
            val reflex = HubReflex()
            reflex.primeAudio(rnd.nextBoolean())
            repeat(25) { step ->
                when (rnd.nextInt(10)) {
                    0 -> {
                        val topic = if (rnd.nextInt(4) < 3) TOPICS_LIST[rnd.nextInt(3)]
                        else rnd.pick(TOPICS_LIST)
                        val values = buildMap {
                            repeat(rnd.nextInt(0, 5)) {
                                put(VALUE_KEYS[rnd.nextInt(VALUE_KEYS.size)], rnd.pickDouble())
                            }
                        }
                        val tags = buildMap {
                            if (rnd.nextBoolean()) put("kind", if (rnd.nextBoolean()) "bt_audio" else rnd.pick(NASTY_TOKENS))
                            if (rnd.nextBoolean()) put("route", rnd.pick(NASTY_TOKENS))
                        }
                        val signalAt = when (rnd.nextInt(5)) {
                            0 -> rnd.extremeLong()
                            1 -> 0L
                            2 -> -1L
                            3 -> Long.MAX_VALUE
                            else -> rnd.nextLong()
                        }
                        val now = if (rnd.nextInt(3) == 0) rnd.extremeLong() else signalAt + rnd.nextLong(-6_000L, 6_001L)
                        val elapsed = rnd.extremeLong()
                        val res = runCatching {
                            reflex.accept(config, Signal(topic, values, tags, signalAt), now, elapsed)
                        }
                        res.exceptionOrNull()?.let {
                            note(
                                findings, "accept-threw",
                                "outer=$outer step=$step topic=$topic at=$signalAt now=$now ${it::class.java.name}:${it.message}"
                            )
                        }
                    }
                    1 -> {
                        val elapsed = rnd.extremeLong()
                        val res = runCatching { reflex.light(elapsed) }
                        res.exceptionOrNull()?.let {
                            note(findings, "light-threw", "outer=$outer step=$step elapsed=$elapsed ${it::class.java.name}:${it.message}")
                        }
                        res.getOrNull()?.let { sample ->
                            val delta = BigInteger.valueOf(elapsed).subtract(BigInteger.valueOf(sample.elapsed))
                            if (sample.id <= 0 || sample.value !in 0..Decision.READING.featureMax) {
                                note(findings, "light-shape", "outer=$outer step=$step sample=$sample")
                            }
                            if (delta < BigInteger.ZERO || delta > BigInteger.valueOf(HubReflex.POSE_TTL)) {
                                note(
                                    findings, "light-time-window",
                                    "outer=$outer step=$step elapsed=$elapsed sampleElapsed=${sample.elapsed} delta=$delta"
                                )
                            }
                        }
                    }
                    2 -> {
                        val elapsed = rnd.extremeLong()
                        runCatching { reflex.quiet(elapsed) }.exceptionOrNull()?.let {
                            note(findings, "quiet-threw", "outer=$outer step=$step elapsed=$elapsed ${it::class.java.name}:${it.message}")
                        }
                    }
                    3 -> {
                        val elapsed = rnd.extremeLong()
                        val res = runCatching { reflex.nextRefresh(elapsed) }
                        res.exceptionOrNull()?.let {
                            note(findings, "nextRefresh-threw", "outer=$outer step=$step elapsed=$elapsed ${it::class.java.name}:${it.message}")
                        }
                        val delay = res.getOrNull()
                        if (delay != null && delay <= 0L) {
                            note(
                                findings, "nextRefresh-nonpositive",
                                "outer=$outer step=$step elapsed=$elapsed delay=$delay"
                            )
                        }
                    }
                    4 -> reflex.reset(rnd.pickScene())
                    5 -> reflex.primeAudio(rnd.nextBoolean())
                    6 -> reflex.labelled(rnd.extremeLong())
                    7 -> {
                        val elapsed = rnd.extremeLong()
                        val res = runCatching { reflex.accept(config, Signal(Topics.HW_BATTERY, emptyMap(), emptyMap(), 0L), rnd.extremeLong(), elapsed) }
                        res.exceptionOrNull()?.let {
                            note(findings, "accept-battery-threw", "outer=$outer step=$step ${it::class.java.name}:${it.message}")
                        }
                    }
                    8 -> {
                        val elapsed = rnd.extremeLong()
                        val res = runCatching {
                            reflex.accept(
                                config,
                                Signal(Topics.HW_SENSOR, mapOf("faceDown" to 0.0, "near" to 0.0, "lux" to rnd.pickDouble()), emptyMap(), 123L),
                                123L, elapsed
                            )
                        }
                        res.exceptionOrNull()?.let {
                            note(findings, "accept-sensor-threw", "outer=$outer step=$step ${it::class.java.name}:${it.message}")
                        }
                    }
                    else -> {
                        val elapsed = rnd.extremeLong()
                        runCatching {
                            reflex.accept(
                                config,
                                Signal(Topics.HW_AUDIO_ROUTE, mapOf("connected" to rnd.pickDouble()), mapOf("kind" to "bt_audio"), 123L),
                                123L, elapsed
                            )
                        }.exceptionOrNull()?.let {
                            note(findings, "accept-audio-threw", "outer=$outer step=$step ${it::class.java.name}:${it.message}")
                        }
                    }
                }
            }
        }

        assertTrue("HubReflex signal fuzz findings:\n" + findings.joinToString("\n"), findings.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 4. HubReflex: extreme clock arithmetic + reset state boundary
    // ---------------------------------------------------------------------
    @Test
    fun fuzzHubReflexClockOverflowAndReset() {
        val rnd = Random(SEED_REFLEX_CLOCK)
        val findings = mutableListOf<String>()
        val inboxOnly = HubConfig(grants = setOf(Scene.INBOX), since = 1L)
        val readingConfig = HubConfig(grants = setOf(Scene.INBOX, Scene.READING, Scene.LEARNING), since = 1L)
        val audioConfig = HubConfig(grants = setOf(Scene.AUDIO), since = 1L)

        // 1. Future timestamp accepted because (now - at) wraps into 0..ttl.
        val futureReflex = HubReflex()
        futureReflex.accept(
            inboxOnly,
            Signal(Topics.HW_SENSOR, mapOf("faceDown" to 1.0), at = Long.MAX_VALUE),
            now = Long.MIN_VALUE + 5, elapsed = 0L
        )
        if (futureReflex.quiet(0L) == Quiet.FACE_DOWN) {
            findings += "REPRO HubReflex.accept accepted future signal: at=Long.MAX_VALUE now=Long.MIN_VALUE+5 (wrapped diff=6) -> quiet=FACE_DOWN"
        }

        // 2. quiet() overflow: future faceDownAt wraps to a small positive age.
        val quietReflex = HubReflex()
        quietReflex.accept(
            inboxOnly,
            Signal(Topics.HW_SENSOR, mapOf("faceDown" to 1.0), at = 1000L),
            now = 1000L, elapsed = Long.MAX_VALUE
        )
        val quietWrapped = quietReflex.quiet(Long.MIN_VALUE + 7)
        if (quietWrapped == Quiet.FACE_DOWN) {
            findings += "REPRO HubReflex.quiet overflow: faceDownAt=Long.MAX_VALUE elapsed=Long.MIN_VALUE+7 -> FACE_DOWN (wrapped delta=8)"
        }

        // 3. light() overflow: future sample wraps into 0..POSE_TTL.
        val lightReflex = HubReflex()
        lightReflex.accept(
            readingConfig,
            Signal(Topics.HW_SENSOR, mapOf("faceDown" to 0.0, "near" to 0.0, "lux" to 10.0), at = 1000L),
            now = 1000L, elapsed = Long.MAX_VALUE
        )
        val lightWrapped = lightReflex.light(Long.MIN_VALUE + 7)
        if (lightWrapped != null) {
            val delta = BigInteger.valueOf(Long.MIN_VALUE + 7).subtract(BigInteger.valueOf(Long.MAX_VALUE))
            findings += "REPRO HubReflex.light overflow: sampleElapsed=Long.MAX_VALUE elapsed=Long.MIN_VALUE+7 delta=$delta -> sample=$lightWrapped"
        }

        // 4. nextRefresh() subtraction overflow returns a negative delay.
        val refreshReflex = HubReflex()
        refreshReflex.accept(
            inboxOnly,
            Signal(Topics.HW_SENSOR, mapOf("faceDown" to 1.0), at = 1000L),
            now = 1000L, elapsed = Long.MAX_VALUE - 50_000L
        )
        val refreshDelay = refreshReflex.nextRefresh(Long.MIN_VALUE + 10_000L)
        if (refreshDelay != null && refreshDelay <= 0L) {
            findings += "REPRO HubReflex.nextRefresh overflow: faceDownAt=Long.MAX_VALUE-50000 elapsed=Long.MIN_VALUE+10000 -> delay=$refreshDelay"
        }

        // 5. reset(Scene.AUDIO) leaves lastDisconnect behind, suppressing the next protect.
        val audioReflex = HubReflex()
        audioReflex.primeAudio(true)
        val firstDisconnect = audioReflex.accept(
            audioConfig,
            Signal(Topics.HW_AUDIO_ROUTE, mapOf("connected" to 0.0), mapOf("kind" to "bt_audio"), at = 1000L),
            now = 1000L, elapsed = 1000L
        )
        audioReflex.reset(Scene.AUDIO)
        audioReflex.primeAudio(true)
        val secondDisconnect = audioReflex.accept(
            audioConfig,
            Signal(Topics.HW_AUDIO_ROUTE, mapOf("connected" to 0.0), mapOf("kind" to "bt_audio"), at = 2000L),
            now = 2000L, elapsed = 2000L
        )
        if (firstDisconnect == Demand.PROTECT_AUDIO && secondDisconnect == null) {
            findings += "REPRO HubReflex.reset(Scene.AUDIO) did not clear lastDisconnect; re-enable within 5s suppresses PROTECT_AUDIO"
        }

        // 6. nextRefresh omits labelledAt + FEEDBACK_GAP when a new sample is valid.
        val gapReflex = HubReflex()
        gapReflex.accept(
            readingConfig,
            Signal(Topics.HW_SENSOR, mapOf("faceDown" to 0.0, "near" to 0.0, "lux" to 10.0), at = 100L),
            now = 100L, elapsed = 0L
        )
        gapReflex.labelled(0L)
        gapReflex.accept(
            readingConfig,
            Signal(Topics.HW_SENSOR, mapOf("faceDown" to 0.0, "near" to 0.0, "lux" to 10.0), at = 30_100L),
            now = 30_100L, elapsed = 30_000L
        )
        val availableAtGapEnd = gapReflex.light(60_000L)
        var cursor = 30_000L
        var sawGapBoundary = false
        var guard = 0
        while (guard < 8) {
            guard++
            val delay = gapReflex.nextRefresh(cursor) ?: break
            cursor += delay
            if (cursor == 60_000L) sawGapBoundary = true
            if (cursor > 75_001L) break
        }
        if (availableAtGapEnd != null && !sawGapBoundary) {
            findings += "REPRO HubReflex.nextRefresh skipped labelledAt+FEEDBACK_GAP=60000; refresh chain from 30000 landed at cursor=$cursor"
        }

        // Randomized extreme-clock oracle loop.
        repeat(250) { round ->
            val at = rnd.extremeLong()
            val now = rnd.extremeLong()
            val reflex = HubReflex()
            val res = runCatching {
                reflex.accept(
                    inboxOnly,
                    Signal(Topics.HW_SENSOR, mapOf("faceDown" to 1.0), at = at),
                    now, 0L
                )
            }
            res.exceptionOrNull()?.let {
                note(findings, "clock-accept-threw", "round=$round at=$at now=$now ${it::class.java.name}:${it.message}")
            }
            val mathematicallyFresh = isFreshWindow(at, now, 5_000L)
            val faceDown = reflex.quiet(0L) == Quiet.FACE_DOWN
            if (!mathematicallyFresh && faceDown) {
                note(findings, "accept-time-overflow", "round=$round at=$at now=$now accepted stale signal")
            }
            if (mathematicallyFresh && !faceDown) {
                note(findings, "accept-rejected-fresh", "round=$round at=$at now=$now")
            }

            val faceElapsed = rnd.extremeLong()
            val probe = rnd.extremeLong()
            val qReflex = HubReflex()
            qReflex.accept(
                inboxOnly,
                Signal(Topics.HW_SENSOR, mapOf("faceDown" to 1.0), at = 1000L),
                now = 1000L, elapsed = faceElapsed
            )
            val quietProbe = runCatching { qReflex.quiet(probe) }
            quietProbe.exceptionOrNull()?.let {
                note(findings, "clock-quiet-threw", "round=$round elapsed=$faceElapsed probe=$probe ${it::class.java.name}:${it.message}")
            }
            if (quietProbe.getOrNull() == Quiet.FACE_DOWN) {
                val delta = BigInteger.valueOf(probe).subtract(BigInteger.valueOf(faceElapsed))
                if (delta < BigInteger.ZERO || delta > BigInteger.valueOf(HubReflex.POSE_TTL)) {
                    note(
                        findings, "quiet-time-overflow",
                        "round=$round faceDownAt=$faceElapsed probe=$probe delta=$delta -> FACE_DOWN"
                    )
                }
            }

            val sampleElapsed = rnd.extremeLong()
            val lightProbe = rnd.extremeLong()
            val lReflex = HubReflex()
            lReflex.accept(
                readingConfig,
                Signal(Topics.HW_SENSOR, mapOf("faceDown" to 0.0, "near" to 0.0, "lux" to 10.0), at = 1000L),
                now = 1000L, elapsed = sampleElapsed
            )
            val lightRes = runCatching { lReflex.light(lightProbe) }
            lightRes.exceptionOrNull()?.let {
                note(findings, "clock-light-threw", "round=$round sample=$sampleElapsed probe=$lightProbe ${it::class.java.name}:${it.message}")
            }
            lightRes.getOrNull()?.let { sample ->
                val delta = BigInteger.valueOf(lightProbe).subtract(BigInteger.valueOf(sample.elapsed))
                if (delta < BigInteger.ZERO || delta > BigInteger.valueOf(HubReflex.POSE_TTL)) {
                    note(
                        findings, "light-time-overflow",
                        "round=$round sampleElapsed=${sample.elapsed} probe=$lightProbe delta=$delta -> $sample"
                    )
                }
            }

            val refreshProbe = runCatching { qReflex.nextRefresh(probe) }
            refreshProbe.getOrNull()?.let { delay ->
                if (delay <= 0L) {
                    note(
                        findings, "nextRefresh-time-overflow",
                        "round=$round faceDownAt=$faceElapsed probe=$probe delay=$delay"
                    )
                }
            }
        }

        assertTrue("HubReflex clock/reset findings:\n" + findings.joinToString("\n"), findings.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 5. HubVault: malformed envelopes, remember validation, round-trip
    // ---------------------------------------------------------------------
    @Test
    fun fuzzHubVaultMalformedRoundTripAndRemember() {
        val rnd = Random(SEED_VAULT)
        val findings = mutableListOf<String>()
        val dir = Files.createTempDirectory("sunaro-fuzz-t27-vault").toFile()
        try {
            val cipher = fakeCipher()
            val safeChanges = listOf(Change(1_000L, UpdateKind.FIRST, null, null))
            fun task(
                ref: String = "A".repeat(43),
                title: String = "标题",
                excerpt: String = "内容",
                changes: List<Change> = safeChanges
            ) = SavedTask(ref, title, excerpt, changes)

            fun loadEnvelope(label: String, content: String): HubVault {
                vaultFile(dir).writeText(content)
                val vault = HubVault(JsonStore(dir), cipher)
                val res = runCatching { vault.load() }
                res.exceptionOrNull()?.let {
                    note(findings, "load-threw", "label=$label ${it::class.java.name}:${it.message}")
                }
                if (!vault.problem) {
                    note(findings, "malformed-accepted", "label=$label tasks=${vault.tasks.size}")
                }
                return vault
            }

            // Malformed envelope / cipher / JSON / schema / bounds.
            loadEnvelope("invalid-json", "{")
            loadEnvelope("format-2", vaultEnvelope(cipher, "[]", format = 2))
            loadEnvelope("bad-base64", vaultEnvelope(cipher, "[]", rawPayload = "!!!not-base64!!!"))
            loadEnvelope(
                "garbage-cipher",
                vaultEnvelope(cipher, "[]", rawPayload = Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3, 4)))
            )
            loadEnvelope("clear-not-json", vaultEnvelope(cipher, "not json"))
            loadEnvelope("clear-not-list", vaultEnvelope(cipher, "{}"))
            loadEnvelope(
                "too-many-tasks",
                vaultEnvelope(cipher, vaultJson(List(HubVault.LIMIT + 1) { task(ref = it.toString().padStart(43, '0')) }))
            )
            loadEnvelope("ref-42", vaultEnvelope(cipher, vaultJson(listOf(task(ref = "A".repeat(42))))))
            loadEnvelope("ref-44", vaultEnvelope(cipher, vaultJson(listOf(task(ref = "A".repeat(44))))))
            loadEnvelope("changes-0", vaultEnvelope(cipher, vaultJson(listOf(task(changes = emptyList())))))
            loadEnvelope(
                "changes-6",
                vaultEnvelope(cipher, vaultJson(listOf(task(changes = List(6) { Change(1_000L + it, UpdateKind.FIRST, null, null) }))))
            )
            loadEnvelope("title-161", vaultEnvelope(cipher, vaultJson(listOf(task(title = "好".repeat(161))))))
            loadEnvelope("excerpt-221", vaultEnvelope(cipher, vaultJson(listOf(task(excerpt = "好".repeat(221))))))

            // Validation gaps: reference charset and duplicate references.
            vaultFile(dir).writeText(
                vaultEnvelope(cipher, vaultJson(listOf(task(ref = "A".repeat(42) + "!"))))
            )
            val charsetVault = HubVault(JsonStore(dir), cipher)
            charsetVault.load()
            if (!charsetVault.problem && charsetVault.tasks.isNotEmpty()) {
                val ref = charsetVault.tasks.first().reference
                if (!Regex("[A-Za-z0-9_-]{43}").matches(ref)) {
                    findings += "REPRO HubVault.load accepted non-base64url reference '$ref' (length=${ref.length})"
                }
            }

            val duplicate = task(ref = "B".repeat(43))
            vaultFile(dir).writeText(vaultEnvelope(cipher, vaultJson(listOf(duplicate, duplicate))))
            val duplicateVault = HubVault(JsonStore(dir), cipher)
            duplicateVault.load()
            if (!duplicateVault.problem && duplicateVault.tasks.size == 2 &&
                duplicateVault.tasks.map { it.reference }.toSet().size == 1
            ) {
                findings += "REPRO HubVault.load accepted duplicate references (tasks=2 unique=1)"
            }

            // remember() must not persist malformed Follow chains that load() later rejects.
            fun safeItem(id: String, title: String = "会议提醒", body: String = "请回复确认") =
                InfoItem(id, InfoSourceKind.NOTIFICATION, "org.example", "Example", title, body, 1_000L)

            fun rowFor(follow: Follow?, safe: Boolean = true, item: InfoItem = safeItem("notif:fuzz:1")) =
                Entry(1L, item, null, safe, null, follow = follow, contentAt = 1_000L)

            vaultFile(dir).delete()
            val malformedRef = Follow("short", safeChanges)
            val vaultBadRef = HubVault(JsonStore(dir), cipher)
            val acceptedBadRef = runCatching { vaultBadRef.remember(rowFor(malformedRef)) }
            acceptedBadRef.exceptionOrNull()?.let {
                note(findings, "remember-threw", "bad-ref ${it::class.java.name}:${it.message}")
            }
            if (acceptedBadRef.getOrNull() == true) {
                findings += "REPRO HubVault.remember accepted Follow(reference='short') of length 4"
                val reload = HubVault(JsonStore(dir), cipher).also { it.load() }
                if (reload.problem || reload.tasks.isNotEmpty()) {
                    findings += "REPRO malformed reference snapshot written by remember became unreadable: problem=${reload.problem} tasks=${reload.tasks.size}"
                }
            }

            vaultFile(dir).delete()
            val malformedChanges = Follow("C".repeat(43), emptyList())
            val vaultBadChanges = HubVault(JsonStore(dir), cipher)
            val acceptedBadChanges = runCatching { vaultBadChanges.remember(rowFor(malformedChanges)) }
            acceptedBadChanges.exceptionOrNull()?.let {
                note(findings, "remember-threw", "empty-changes ${it::class.java.name}:${it.message}")
            }
            if (acceptedBadChanges.getOrNull() == true) {
                findings += "REPRO HubVault.remember accepted Follow(changes=emptyList())"
                val reload = HubVault(JsonStore(dir), cipher).also { it.load() }
                if (reload.problem || reload.tasks.isNotEmpty()) {
                    findings += "REPRO empty-changes snapshot written by remember became unreadable: problem=${reload.problem} tasks=${reload.tasks.size}"
                }
            }

            vaultFile(dir).delete()
            val sixChanges = Follow("D".repeat(43), List(6) { Change(1_000L + it, UpdateKind.FIRST, null, null) })
            val vaultSix = HubVault(JsonStore(dir), cipher)
            val acceptedSix = runCatching { vaultSix.remember(rowFor(sixChanges)) }
            if (acceptedSix.getOrNull() == true) {
                findings += "REPRO HubVault.remember accepted Follow with 6 changes (loader limit is 5)"
            }

            // Normal remember/round-trip/remove/clear with LIMIT behavior.
            vaultFile(dir).delete()
            val okRef = "E".repeat(43)
            val okFollow = Follow(okRef, safeChanges)
            val vault = HubVault(JsonStore(dir), cipher)
            val rememberOk = vault.remember(rowFor(okFollow))
            if (!rememberOk || vault.tasks.size != 1 || vault.problem) {
                findings += "REPRO HubVault.remember failed normal entry: ok=$rememberOk tasks=${vault.tasks.size} problem=${vault.problem}"
            } else {
                val saved = vault.tasks.first()
                if (saved.toString() != "[saved follow-up]" || saved.title != "会议提醒" ||
                    saved.excerpt != "请回复确认" || saved.changes != safeChanges
                ) {
                    findings += "REPRO SavedTask mismatch/toString leak: $saved"
                }
                val reloaded = HubVault(JsonStore(dir), cipher)
                reloaded.load()
                if (reloaded.problem || reloaded.tasks != vault.tasks) {
                    findings += "REPRO vault round-trip mismatch: problem=${reloaded.problem} tasks=${reloaded.tasks}"
                }
                if (reloaded.remove(SavedTask("F".repeat(43), "x", "y", safeChanges))) {
                    findings += "REPRO remove accepted absent task"
                }
                if (!reloaded.remove(saved) || reloaded.tasks.isNotEmpty()) {
                    findings += "REPRO remove failed present task"
                }
                if (!reloaded.remember(rowFor(okFollow)) || reloaded.tasks.size != 1) {
                    findings += "REPRO remember after remove failed"
                }
                if (!reloaded.clear() || reloaded.tasks.isNotEmpty() || reloaded.problem || vaultFile(dir).exists()) {
                    findings += "REPRO clear failed: tasks=${reloaded.tasks.size} problem=${reloaded.problem} exists=${vaultFile(dir).exists()}"
                }
            }

            // LIMIT=24 and replacement at capacity.
            vaultFile(dir).delete()
            val limitVault = HubVault(JsonStore(dir), cipher)
            for (i in 0 until HubVault.LIMIT) {
                val ref = ("R$i" + "x".repeat(41)).take(43)
                val ok = limitVault.remember(rowFor(Follow(ref, safeChanges), item = safeItem("notif:limit:$i")))
                if (!ok) {
                    note(findings, "remember-limit-early", "i=$i ref=${ref.length} tasks=${limitVault.tasks.size}")
                }
            }
            val extraRef = ("REXTRA" + "y".repeat(41)).take(43)
            if (limitVault.remember(rowFor(Follow(extraRef, safeChanges), item = safeItem("notif:limit:extra")))) {
                findings += "REPRO HubVault.remember exceeded LIMIT=${HubVault.LIMIT}"
            }
            val replaceRef = ("R0" + "x".repeat(41)).take(43)
            if (!limitVault.remember(rowFor(Follow(replaceRef, safeChanges), item = safeItem("notif:limit:replace", body = "更新内容")))) {
                findings += "REPRO HubVault.remember could not replace existing reference at capacity"
            } else if (limitVault.tasks.size != HubVault.LIMIT) {
                findings += "REPRO replacing reference changed task count to ${limitVault.tasks.size}"
            }

            // Fuzz random envelopes and task shapes; no throw allowed.
            repeat(300) { round ->
                val taskCount = if (rnd.nextInt(6) == 0) rnd.nextInt(0, 28) else rnd.nextInt(0, 5)
                val tasks = List(taskCount) {
                    val refLen = listOf(0, 1, 42, 43, 44, 60)[rnd.nextInt(6)]
                    val ref = if (rnd.nextInt(3) == 0) rnd.randomString(refLen, 3)
                    else buildString { repeat(refLen) { append(DEST_CHARS[rnd.nextInt(DEST_CHARS.length)]) } }
                    val changes = List(listOf(0, 1, 3, 5, 6)[rnd.nextInt(5)]) {
                        Change(rnd.extremeLong(), UpdateKind.entries[rnd.nextInt(UpdateKind.entries.size)],
                            if (rnd.nextBoolean()) null else rnd.extremeLong(),
                            if (rnd.nextBoolean()) null else rnd.extremeLong())
                    }
                    task(
                        ref = ref,
                        title = rnd.randomString(listOf(0, 1, 160, 161, 200)[rnd.nextInt(5)], 3),
                        excerpt = rnd.randomString(listOf(0, 1, 220, 221, 250)[rnd.nextInt(5)], 3),
                        changes = changes
                    )
                }
                val clear = runCatching { vaultJson(tasks) }
                clear.exceptionOrNull()?.let {
                    note(findings, "encode-threw", "round=$round ${it::class.java.name}:${it.message}")
                    return@repeat
                }
                val content = when (rnd.nextInt(5)) {
                    0 -> rnd.mutateText(vaultEnvelope(cipher, clear.getOrThrow()))
                    1 -> vaultEnvelope(cipher, clear.getOrThrow(), format = rnd.extremeInt())
                    2 -> vaultEnvelope(cipher, clear.getOrThrow(), rawPayload = Base64.getEncoder().encodeToString(
                        rnd.randomString(30, 4).toByteArray()
                    ))
                    else -> vaultEnvelope(cipher, clear.getOrThrow())
                }
                vaultFile(dir).writeText(content)
                val fuzzVault = HubVault(JsonStore(dir), cipher)
                val loadRes = runCatching { fuzzVault.load() }
                loadRes.exceptionOrNull()?.let {
                    note(findings, "fuzz-load-threw", "round=$round ${it::class.java.name}:${it.message}")
                }
                if (!fuzzVault.problem) {
                    if (fuzzVault.tasks.size > HubVault.LIMIT) {
                        note(findings, "load-size-invariant", "round=$round size=${fuzzVault.tasks.size}")
                    }
                    if (fuzzVault.tasks.any {
                            it.reference.length != 43 || it.changes.size !in 1..5 ||
                                it.title.length > 160 || it.excerpt.length > 220
                        }
                    ) {
                        note(findings, "load-shape-invariant", "round=$round tasks=${fuzzVault.tasks.size}")
                    }
                    if (fuzzVault.tasks.map { it.reference }.toSet().size != fuzzVault.tasks.size) {
                        note(findings, "load-duplicate-refs", "round=$round tasks=${fuzzVault.tasks.size}")
                    }
                    if (fuzzVault.tasks.any { !Regex("[A-Za-z0-9_-]{43}").matches(it.reference) }) {
                        note(findings, "load-bad-ref-charset", "round=$round tasks=${fuzzVault.tasks.size}")
                    }
                }
            }

            // Fuzz remember() with malformed rows; reject impossible chains.
            vaultFile(dir).delete()
            repeat(200) { round ->
                val refLen = listOf(0, 4, 42, 43, 44, 60)[rnd.nextInt(6)]
                val ref = if (rnd.nextInt(2) == 0) "Z".repeat(refLen)
                else buildString { repeat(refLen) { append(DEST_CHARS[rnd.nextInt(DEST_CHARS.length)]) } }
                val changeCount = listOf(0, 1, 3, 5, 6)[rnd.nextInt(5)]
                val changes = List(changeCount) { Change(1_000L + it, UpdateKind.FIRST, null, null) }
                val follow = if (rnd.nextInt(6) == 0) null else Follow(ref, changes)
                val safe = rnd.nextInt(5) != 0
                val title = if (rnd.nextInt(5) == 0) "好".repeat(161) else "会议提醒"
                val body = if (rnd.nextInt(5) == 0) "好".repeat(4097) else "请回复确认"
                val item = safeItem("notif:remember:$round", title, body)
                val row = rowFor(follow, safe, item)
                val rv = HubVault(JsonStore(dir), cipher)
                vaultFile(dir).delete()
                val accepted = runCatching { rv.remember(row) }
                accepted.exceptionOrNull()?.let {
                    note(findings, "remember-fuzz-threw", "round=$round ${it::class.java.name}:${it.message}")
                }
                val expectedReject = follow == null || !safe || title.length > 160 || body.length > 4096 ||
                    follow.reference.length != 43 || follow.changes.size !in 1..5
                if (expectedReject && accepted.getOrNull() == true) {
                    note(
                        findings, "remember-accepted-invalid",
                        "round=$round followRefLen=${follow?.reference?.length} changes=${follow?.changes?.size} safe=$safe titleLen=${title.length} bodyLen=${body.length}"
                    )
                }
            }
        } finally {
            dir.deleteRecursively()
        }

        assertTrue("HubVault findings:\n" + findings.joinToString("\n"), findings.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 6. MobileHub: persistence loading, invalid snapshots, DENIED, lifecycle
    // ---------------------------------------------------------------------
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun fuzzMobileHubPersistenceAndLifecycle() = runTest {
        val rnd = Random(SEED_HUB)
        val findings = mutableListOf<String>()
        val dir = Files.createTempDirectory("sunaro-fuzz-t27-hub").toFile()
        val scheduler = testScheduler
        val dispatcher = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as CoroutineDispatcher
        val scope = this
        val now = { BASE_NOW + scheduler.currentTime }
        val elapsed = { scheduler.currentTime }
        val target = sampleTarget()

        fun makeHub(
            storeDir: File,
            accessFlag: () -> Boolean = { true },
            targetProvider: () -> HubTarget? = { target },
            visibleProvider: () -> List<InfoItem> = { emptyList() },
            port: DevicePort = FakeDevicePort(),
            vault: HubVault? = null
        ) = MobileHub(
            scope = scope,
            store = JsonStore(storeDir),
            port = port,
            access = accessFlag,
            target = targetProvider,
            visible = visibleProvider,
            weights = { emptyMap() },
            model = NoticeModel { _, _, _ -> emptyList() },
            battery = { null },
            now = now,
            elapsed = elapsed,
            dispatcher = dispatcher,
            vault = vault
        )

        try {
            // Corrupted / invalid persisted HubConfig and DENIED revocation snapshots.
            repeat(180) { round ->
                val cfg = rnd.validHubConfig()
                val validJson = CoreJson.encodeToString(HubConfig.serializer(), cfg)
                val candidate = if (rnd.nextInt(4) == 0) validJson else rnd.mutateText(validJson)
                configFile(dir).writeText(candidate)
                val denied = rnd.nextInt(3) == 0
                if (denied) deniedFile(dir).writeText("") else deniedFile(dir).delete()

                val hub = makeHub(dir)
                val loadRes = runCatching { hub.load() }
                loadRes.exceptionOrNull()?.let {
                    note(findings, "hub-load-threw", "round=$round ${it::class.java.name}:${it.message}")
                    return@repeat
                }
                if (!hub.config.valid()) {
                    note(findings, "hub-config-invalid-after-load", "round=$round config=${hub.config}")
                }
                if (!hub.state.value.ready) {
                    note(findings, "hub-not-ready", "round=$round")
                }
                if (denied) {
                    if (hub.config.grants.isNotEmpty() || hub.state.value.writeFailed != true) {
                        note(
                            findings, "denied-revocation",
                            "round=$round grants=${hub.config.grants} writeFailed=${hub.state.value.writeFailed}"
                        )
                    }
                    val retry = runCatching { hub.retrySave() }
                    retry.exceptionOrNull()?.let {
                        note(findings, "hub-retry-threw", "round=$round ${it::class.java.name}:${it.message}")
                    }
                    if (retry.getOrNull() != true || deniedFile(dir).exists() || hub.state.value.writeFailed) {
                        note(
                            findings, "retry-save-denied",
                            "round=$round retry=${retry.getOrNull()} deniedExists=${deniedFile(dir).exists()} writeFailed=${hub.state.value.writeFailed}"
                        )
                    }
                } else {
                    if (hub.state.value.writeFailed && !configFile(dir).exists()) {
                        note(findings, "hub-failed-without-file", "round=$round")
                    }
                }
            }
            deniedFile(dir).delete()

            // Lifecycle state machine with valid config default.
            configFile(dir).delete()
            val access = booleanArrayOf(true)
            val targetRef = arrayOf(target)
            val visible = mutableListOf<InfoItem>()
            val port = FakeDevicePort()
            val hub = makeHub(
                dir,
                accessFlag = { access[0] },
                targetProvider = { targetRef[0] },
                visibleProvider = { visible.toList() },
                port = port
            )
            hub.load()
            if (!hub.config.valid()) findings += "REPRO default MobileHub config invalid"

            val otherTarget = HubTarget.from(BrainConfig("https://other.example/v1", "other-model"))!!

            repeat(250) { round ->
                val res = runCatching {
                    when (rnd.nextInt(10)) {
                        0, 1, 2, 3 -> {
                            val scene = rnd.pickScene()
                            val enabled = rnd.nextBoolean()
                            val ok = hub.configure(scene, enabled)
                            if (!ok && scene == Scene.INBOX && enabled && access[0]) {
                                note(findings, "configure-inbox-unexpected-false", "round=$round")
                            }
                        }
                        4 -> {
                            val stop = rnd.nextBoolean()
                            val ok = hub.pause(stop)
                            if (!ok && !stop) {
                                note(findings, "pause-resume-unexpected-false", "round=$round now=${now()}")
                            }
                        }
                        5 -> {
                            val destination = when (rnd.nextInt(3)) {
                                0 -> null
                                1 -> targetRef[0]
                                else -> otherTarget
                            }
                            val allowance = Allowance.entries[rnd.nextInt(Allowance.entries.size)]
                            val ok = hub.cloud(destination, allowance)
                            if (ok && destination != null && hub.config.cloud?.destination != destination.key) {
                                note(findings, "cloud-grant-mismatch", "round=$round dest=${destination.key} grant=${hub.config.cloud}")
                            }
                            if (destination != null && destination != targetRef[0] && ok) {
                                note(findings, "cloud-accepted-foreign-target", "round=$round dest=${destination.key}")
                            }
                            if (destination == null && ok && hub.config.cloud != null) {
                                note(findings, "cloud-clear-failed", "round=$round cloud=${hub.config.cloud}")
                            }
                        }
                        6 -> {
                            hub.log(if (rnd.nextInt(5) == 0) null else rnd.pickOutcome())
                        }
                        7 -> {
                            val bad = hub.config.copy(schema = if (hub.config.schema == 1) 2 else 0)
                            if (hub.save(bad)) {
                                note(findings, "save-accepted-invalid", "round=$round bad=$bad")
                            }
                        }
                        8 -> {
                            hub.refresh()
                        }
                        else -> {
                            access[0] = !access[0]
                            hub.refreshInbox()
                        }
                    }
                }
                res.exceptionOrNull()?.let {
                    note(findings, "lifecycle-op-threw", "round=$round ${it::class.java.name}:${it.message}")
                }
                if (!hub.config.valid()) {
                    note(findings, "lifecycle-invalid-config", "round=$round config=${hub.config}")
                }
            }

            // Log deduplication, cap at 12, and clearHistory.
            access[0] = true
            runCatching { hub.refresh() }
            hub.clearHistory()
            hub.log(null)
            hub.log(Outcome.MUTED)
            hub.log(Outcome.MUTED)
            runCatching { hub.refresh() }
            val dedupHistory = hub.state.value.history
            if (dedupHistory.size != 1 || dedupHistory.first().outcome != Outcome.MUTED) {
                findings += "REPRO MobileHub.log dedup/null invariant: history=$dedupHistory"
            }
            val cycle = Outcome.entries
            for (i in 0 until 30) hub.log(cycle[(i % (cycle.size - 1)) + 1])
            runCatching { hub.refresh() }
            val capped = hub.state.value.history
            if (capped.size > 12) findings += "REPRO MobileHub history size=${capped.size} > 12"
            if (capped.zipWithNext().any { (a, b) -> a.outcome == b.outcome }) {
                findings += "REPRO MobileHub history contains consecutive duplicate outcomes: $capped"
            }
            hub.clearHistory()
            runCatching { hub.refresh() }
            if (hub.state.value.history.isNotEmpty()) {
                findings += "REPRO clearHistory left ${hub.state.value.history.size} entries"
            }
            if (!hub.state.value.config.valid()) {
                findings += "REPRO published config invalid: ${hub.state.value.config}"
            }
            if (!hub.state.value.ready) findings += "REPRO view not ready at end"
        } finally {
            dir.deleteRecursively()
        }

        assertTrue("MobileHub persistence/lifecycle findings:\n" + findings.joinToString("\n"), findings.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 7. MobileHub: signal -> reflex -> actions, cloud revoke, posted -> vault
    // ---------------------------------------------------------------------
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun fuzzMobileHubSignalsPostedAndVaultFlow() = runTest {
        val rnd = Random(SEED_HUB_FLOW)
        val findings = mutableListOf<String>()
        val dir = Files.createTempDirectory("sunaro-fuzz-t27-flow").toFile()
        val vaultDir = Files.createTempDirectory("sunaro-fuzz-t27-vault-flow").toFile()
        val scheduler = testScheduler
        val dispatcher = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as CoroutineDispatcher
        val scope = this
        val now = { BASE_NOW + scheduler.currentTime }
        val elapsed = { scheduler.currentTime }
        val port = FakeDevicePort()
        val visible = mutableListOf<InfoItem>()
        val access = booleanArrayOf(true)
        val target1 = sampleTarget()
        val target2 = HubTarget.from(BrainConfig("https://other.example/v1", "other-model"))!!
        val targetRef = arrayOf(target1)
        val vault = HubVault(JsonStore(vaultDir), fakeCipher())
        val hub = MobileHub(
            scope = scope,
            store = JsonStore(dir),
            port = port,
            access = { access[0] },
            target = { targetRef[0] },
            visible = { visible.toList() },
            weights = { emptyMap() },
            model = NoticeModel { _, _, _ -> emptyList() },
            battery = { null },
            now = now,
            elapsed = elapsed,
            dispatcher = dispatcher,
            vault = vault
        )

        fun tick(ms: Long) {
            scheduler.advanceTimeBy(ms)
            scheduler.runCurrent()
        }

        fun runSignals() {
            scheduler.runCurrent()
        }

        try {
            hub.load()
            for (scene in listOf(
                Scene.INBOX, Scene.CONTENT, Scene.PRIORITY, Scene.FOLLOW,
                Scene.LEARNING, Scene.READING, Scene.AUDIO, Scene.MEDIA
            )) {
                val ok = runCatching { hub.configure(scene, true) }
                if (ok.getOrNull() != true) {
                    findings += "REPRO configure($scene,true) failed: ${ok.exceptionOrNull()} config=${hub.config}"
                }
            }
            if (!hub.config.valid()) findings += "REPRO config invalid after enabling scenes: ${hub.config}"

            // Battery 0 -> 1 recovery logs CHARGING.
            hub.clearHistory()
            tick(1_000)
            runCatching {
                hub.signal(Signal(Topics.HW_BATTERY, mapOf("level" to 50.0, "charging" to 0.0), at = now()))
                runSignals()
                tick(1_000)
                hub.signal(Signal(Topics.HW_BATTERY, mapOf("level" to 50.0, "charging" to 1.0), at = now()))
                runSignals()
            }.exceptionOrNull()?.let { note(findings, "signal-battery-threw", "${it::class.java.name}:${it.message}") }
            if (hub.state.value.history.none { it.outcome == Outcome.CHARGING }) {
                findings += "REPRO battery recovery did not log CHARGING: ${hub.state.value.history}"
            }

            // Dark -> bright sensor starts/stops reading through HubActions.
            hub.clearHistory()
            tick(1_000)
            hub.signal(Signal(Topics.HW_SENSOR, mapOf("faceDown" to 0.0, "near" to 0.0, "lux" to 5.0), at = now()))
            runSignals()
            tick(1_300)
            hub.signal(Signal(Topics.HW_SENSOR, mapOf("faceDown" to 0.0, "near" to 0.0, "lux" to 5.0), at = now()))
            runSignals()
            if (hub.state.value.history.none { it.outcome == Outcome.READING_ON }) {
                findings += "REPRO dark sensor did not start reading: ${hub.state.value.history} config=${hub.config}"
            }
            tick(1_000)
            hub.signal(Signal(Topics.HW_SENSOR, mapOf("faceDown" to 0.0, "near" to 0.0, "lux" to 20.0), at = now()))
            runSignals()
            if (hub.state.value.history.none { it.outcome == Outcome.READING_OFF }) {
                findings += "REPRO bright sensor did not stop reading: ${hub.state.value.history}"
            }

            // Bluetooth disconnect mutes and restore returns to the saved level.
            hub.clearHistory()
            port.speakerValue = Speaker(5, 15, true, true, true)
            tick(1_000)
            hub.signal(Signal(Topics.HW_AUDIO_ROUTE, mapOf("connected" to 0.0), mapOf("kind" to "bt_audio"), at = now()))
            runSignals()
            val undo = hub.config.muted
            if (undo == null) {
                findings += "REPRO bluetooth disconnect did not record AudioUndo; history=${hub.state.value.history}"
            } else {
                if (port.speakerValue?.level != 0 || hub.state.value.history.none { it.outcome == Outcome.MUTED }) {
                    findings += "REPRO mute did not change speaker/log: speaker=${port.speakerValue} history=${hub.state.value.history}"
                }
                tick(1_000)
                val restored = runCatching { hub.restore(undo) }
                restored.exceptionOrNull()?.let {
                    note(findings, "restore-threw", "${it::class.java.name}:${it.message}")
                }
                if (restored.getOrNull() != true || port.speakerValue?.level != 5 ||
                    hub.config.muted != null || hub.state.value.history.none { it.outcome == Outcome.RESTORED }
                ) {
                    findings += "REPRO restore failed: ok=${restored.getOrNull()} speaker=${port.speakerValue} muted=${hub.config.muted} history=${hub.state.value.history}"
                }
            }

            // Cloud grant + target change revokes with CHANGED.
            val cloudOk = runCatching { hub.cloud(target1, Allowance.STANDARD) }
            if (cloudOk.getOrNull() != true || hub.config.cloud?.destination != target1.key) {
                findings += "REPRO cloud(target1) failed: ok=${cloudOk.getOrNull()} exception=${cloudOk.exceptionOrNull()} cloud=${hub.config.cloud}"
            }
            targetRef[0] = target2
            runCatching { hub.refresh() }
            if (hub.config.cloud != null || hub.queue.phase != CloudPhase.CHANGED) {
                findings += "REPRO target change did not revoke cloud: cloud=${hub.config.cloud} phase=${hub.queue.phase}"
            }
            targetRef[0] = target1
            runCatching { hub.cloud(null) }

            // posted -> detail -> saveTask -> vault -> savedTasks/deleteTask/clearTasks.
            tick(1_000)
            val ts = now()
            val item = InfoItem(
                "notif:fuzz-flow:1", InfoSourceKind.NOTIFICATION, "org.example", "Example",
                "任务提醒", "请回复确认", ts
            )
            visible.add(item)
            hub.posted(item, null, item.body)
            scheduler.runCurrent()
            val row = hub.inbox.entry(1L)
            if (row == null) {
                findings += "REPRO posted did not add inbox row token=1"
            } else {
                val preview = runCatching { hub.detail(1L) }
                preview.exceptionOrNull()?.let { note(findings, "detail-threw", "${it::class.java.name}:${it.message}") }
                val detail = preview.getOrNull()
                if (detail == null) {
                    findings += "REPRO detail(1) returned null for visible fresh row"
                } else {
                    val saved = runCatching { hub.saveTask(detail) }
                    saved.exceptionOrNull()?.let { note(findings, "saveTask-threw", "${it::class.java.name}:${it.message}") }
                    if (saved.getOrNull() != true) {
                        findings += "REPRO saveTask failed: ok=${saved.getOrNull()} row.follow=${row.follow} muted=${hub.config.muted}"
                    } else {
                        val tasks = runCatching { hub.savedTasks() }
                        val list = tasks.getOrThrow()
                        if (list.size != 1 || list.first().toString() != "[saved follow-up]") {
                            findings += "REPRO savedTasks after saveTask: $list"
                        }
                        val deleted = runCatching { hub.deleteTask(list.first()) }
                        if (deleted.getOrNull() != true || hub.savedTasks().isNotEmpty()) {
                            findings += "REPRO deleteTask failed: ${deleted.getOrNull()} remaining=${hub.savedTasks()}"
                        }
                    }
                }
            }

            // Second entry for clearTasks.
            tick(500)
            val item2 = InfoItem(
                "notif:fuzz-clear:1", InfoSourceKind.NOTIFICATION, "org.example", "Example",
                "任务提醒", "请回复确认", now()
            )
            visible.add(item2)
            hub.posted(item2, null, item2.body)
            scheduler.runCurrent()
            val detail2 = runCatching { hub.detail(2L) }.getOrNull()
            if (detail2 != null && runCatching { hub.saveTask(detail2) }.getOrNull() == true) {
                val cleared = runCatching { hub.clearTasks() }
                if (cleared.getOrNull() != true || hub.savedTasks().isNotEmpty()) {
                    findings += "REPRO clearTasks failed: ${cleared.getOrNull()} remaining=${hub.savedTasks()}"
                }
            } else {
                note(findings, "flow-item2-not-saved", "detail2=$detail2")
            }

            // Mutated signals must never throw or corrupt config.
            repeat(220) { round ->
                val topic = TOPICS_LIST[rnd.nextInt(TOPICS_LIST.size)]
                val values = buildMap {
                    repeat(rnd.nextInt(0, 5)) {
                        put(VALUE_KEYS[rnd.nextInt(VALUE_KEYS.size)], rnd.pickDouble())
                    }
                }
                val tags = buildMap {
                    if (rnd.nextBoolean()) put("kind", if (rnd.nextBoolean()) "bt_audio" else rnd.pick(NASTY_TOKENS))
                }
                val at = when (rnd.nextInt(6)) {
                    0 -> 0L
                    1 -> -1L
                    2 -> Long.MAX_VALUE
                    3 -> Long.MIN_VALUE
                    4 -> rnd.nextLong()
                    else -> now()
                }
                val res = runCatching {
                    hub.signal(Signal(topic, values, tags, at))
                    scheduler.runCurrent()
                }
                res.exceptionOrNull()?.let {
                    note(
                        findings, "flow-signal-threw",
                        "round=$round topic=$topic at=$at ${it::class.java.name}:${it.message}"
                    )
                }
                if (!hub.config.valid()) {
                    note(findings, "flow-signal-invalid-config", "round=$round config=${hub.config}")
                }
                if (hub.state.value.history.size > 12) {
                    note(findings, "flow-signal-history-size", "round=$round size=${hub.state.value.history.size}")
                }

                if (round % 5 == 0) {
                    val stamp = when (rnd.nextInt(4)) {
                        0 -> now() + rnd.nextLong(1L, 10_000L)
                        1 -> now() - rnd.nextLong(0L, 3 * 86_400_000L)
                        else -> now() - rnd.nextLong(0L, 5_000L)
                    }
                    val weird = InfoItem(
                        "notif:weird:$round", InfoSourceKind.entries[rnd.nextInt(InfoSourceKind.entries.size)],
                        rnd.randomString(20, 4), "label",
                        rnd.randomString(60, 4), rnd.randomString(120, 4), stamp
                    )
                    visible.add(weird)
                    val postRes = runCatching {
                        val category = if (rnd.nextInt(5) == 0) null
                        else rnd.pick(listOf("", "event", "missed_call", "任务"))
                        hub.posted(weird, category, weird.body, stamp)
                        scheduler.runCurrent()
                    }
                    postRes.exceptionOrNull()?.let {
                        note(findings, "flow-posted-threw", "round=$round ${it::class.java.name}:${it.message}")
                    }
                }
            }
            if (!hub.config.valid()) findings += "REPRO config invalid after signal/posted fuzz: ${hub.config}"
        } finally {
            dir.deleteRecursively()
            vaultDir.deleteRecursively()
        }

        assertTrue("MobileHub signal/posted/vault findings:\n" + findings.joinToString("\n"), findings.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 8. HubRuntime is Android-framework dependent: static audit marker only
    // ---------------------------------------------------------------------
    @Test
    fun staticAuditMarker() {
        // HubRuntime.kt imports android.content.Context and android.os.SystemClock and
        // builds AndroidContextPort / SystemClock::elapsedRealtime. No Android object is
        // instantiated here; full static audit is recorded in T27_CoreHub_3.md.
        assertEquals(45_000L, HubReflex.POSE_TTL)
        assertEquals(1_800_000L, HubReflex.POWER_TTL)
        assertEquals(60_000L, HubReflex.FEEDBACK_GAP)
        assertEquals(3, HubReflex.hardware.size)
        assertEquals(24, HubVault.LIMIT)
        assertEquals("hub_task_snapshots", HubVault.FILE)
        assertEquals(14, Study.TOTAL)
        assertEquals(10, Scene.entries.size)
        assertEquals(2, Decision.entries.size)
        assertTrue("HubRuntime static audit marker", true)
    }

    // ---------------------------------------------------------------------
    // Fake DevicePort (no Android Framework)
    // ---------------------------------------------------------------------
    private class FakeDevicePort(
        var comfortState: ComfortState = ComfortState(),
        var speakerValue: Speaker? = Speaker(5, 15, true, true, true),
        val conflicts: MutableSet<String> = mutableSetOf(),
        val manuals: MutableSet<String> = mutableSetOf(),
        var swapResult: Boolean = true,
        var changeResult: Boolean = true,
        var bluetooth: Boolean = true,
        var playbackResult: Boolean = false
    ) : DevicePort {
        override val comfort: ComfortState get() = comfortState
        override fun swap(before: ComfortState, after: ComfortState): Boolean {
            if (!swapResult || comfortState != before) return false
            comfortState = after
            return true
        }
        override fun bluetoothPresent(): Boolean = bluetooth
        override fun speaker(): Speaker? = speakerValue
        override fun change(expected: Speaker, level: Int): Boolean {
            val current = speakerValue ?: return false
            if (!changeResult || current != expected) return false
            speakerValue = current.copy(level = level)
            return true
        }
        override fun manual(target: String): Boolean = target in manuals
        override fun conflict(target: String): Boolean = target in conflicts
        override suspend fun playback(action: Playback): Boolean = playbackResult
    }
}
