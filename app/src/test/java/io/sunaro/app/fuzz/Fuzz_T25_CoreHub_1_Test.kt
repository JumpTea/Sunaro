// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.actuator.ComfortState
import io.sunaro.app.core.brain.BrainConfig
import io.sunaro.app.core.hub.Allowance
import io.sunaro.app.core.hub.AudioUndo
import io.sunaro.app.core.hub.BusySlot
import io.sunaro.app.core.hub.CalendarRead
import io.sunaro.app.core.hub.Decision
import io.sunaro.app.core.hub.DevicePort
import io.sunaro.app.core.hub.Hint
import io.sunaro.app.core.hub.HubActions
import io.sunaro.app.core.hub.HubCloudGrant
import io.sunaro.app.core.hub.HubConfig
import io.sunaro.app.core.hub.HubContext
import io.sunaro.app.core.hub.HubProtocol
import io.sunaro.app.core.hub.HubTarget
import io.sunaro.app.core.hub.HubUsage
import io.sunaro.app.core.hub.Label
import io.sunaro.app.core.hub.MediaRequest
import io.sunaro.app.core.hub.NoticePrivacy
import io.sunaro.app.core.hub.Outcome
import io.sunaro.app.core.hub.Passage
import io.sunaro.app.core.hub.Playback
import io.sunaro.app.core.hub.PlayerReview
import io.sunaro.app.core.hub.Policy
import io.sunaro.app.core.hub.Scene
import io.sunaro.app.core.hub.Search
import io.sunaro.app.core.hub.Speaker
import io.sunaro.app.core.hub.Study
import io.sunaro.app.core.hub.replayHubDemo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.time.Instant
import java.time.ZoneId
import kotlin.random.Random

/**
 * T25_CoreHub_1 fuzz suite: HubActions, HubCloud/HubProtocol/HubTarget/HubUsage,
 * HubConfig, HubContext, HubDemo, and pure helpers of AndroidContextPort (CalendarRead).
 *
 * Android Framework entry points (AndroidContextPort itself) are NOT instantiated.
 * All tests use fixed seeds and 300-400 mutated rounds.
 */
class Fuzz_T25_CoreHub_1_Test {

    private companion object {
        const val SEED_CONFIG = 0x25C001
        const val SEED_USAGE = 0x25C002
        const val SEED_TARGET = 0x25C003
        const val SEED_DECODE = 0x25C004
        const val SEED_AUDIO = 0x25C005
        const val SEED_ACTIONS = 0x25C006
        const val SEED_CONTEXT = 0x25C007

        val EXTREME_LONGS = longArrayOf(
            Long.MIN_VALUE, Long.MIN_VALUE + 1, Long.MIN_VALUE + 5,
            -86_400_001L, -86_400_000L, -1L, 0L, 1L,
            86_400_000L, 1_700_000_000_000L, Long.MAX_VALUE - 1, Long.MAX_VALUE
        )
        val EXTREME_INTS = intArrayOf(
            Int.MIN_VALUE, -1024, -1, 0, 1, 2, 7, 8, 15, 16,
            127, 128, 1023, 1024, 1025, Int.MAX_VALUE - 1, Int.MAX_VALUE
        )
        val NASTY_TOKENS = listOf(
            "", " ", "\t", "\n", "\r\n", "\u0000", "\u0001\u0007\u001b", "\u007f",
            "\u3000", "\u202E", "\u202A\u200F", "\uFEFF", "\uFFFD",
            "😀", "👨‍👩‍👧‍👦", "\uD83D", "\uDE00", "a\uD83D", "\uDE00b",
            "验证码", "密码", "口令", "密钥", "银行卡", "otp", "passcode", "token",
            "1234", "123456", "１２３４", "0", "-1", "NaN", "Infinity",
            "../../etc/passwd", "..\\..\\windows\\system32", "/:", "://",
            "http://[::1", "%%%", "https://evil.example/x", "www.example.com",
            "aaaaaaaabbbbbbbbccccccccdd", "MESSAGE", "CALL", "null", "[]", "{}",
            "今天 18:00", "请回复", "已取消", "改到周五", "😀😀😀"
        )
        val SAFE_CHUNKS = listOf(
            "hi", "ok", "tea", "note", "weekend", "请带伞", "周末见", "收到了", "今天开会"
        )
        val DEST_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-"
        val ENDPOINTS = listOf(
            "", " ", "https://api.example.com/v1", "http://api.example.com/v1",
            "HTTPS://API.EXAMPLE.COM/v1/", "https://api.example.com/v1/chat/completions",
            "https://api.example.com/v1/chat/completions/", java.net.URI("https", "user:pass", "api.example.com", -1, "/v1", null, null).toASCIIString(),
            "https://api.example.com/v1?x=1", "https://api.example.com/v1#frag",
            "https://api.example.com/v1#", "https://api.example.com/v1?x=",
            "https://", "https:///", "https://[::1]:443/v1",
            "https://api.example.com:bad/v1", "https://api.example.com/v1/../v2",
            "https://api.example.com/v1\u0000", "https://api.example.com/v1\n",
            " https://api.example.com/v1/ ", "https://api.example.com/v1////",
            "ftp://api.example.com/v1", "javascript:alert(1)",
            "https://api.example.com/v1\\@evil.example",
            "https://api.example.com/v1/%2e%2e/x"
        )
        val MODELS = listOf(
            "", " ", "model-x", "a".repeat(128), "a".repeat(129),
            "gpt\u0000", "model\nname", "模型😀", "\u202Emodel", "\uD83D", "\uDE00",
            "leading space", "1234", "CALL", "a".repeat(500)
        )
    }

    private fun <T> Random.pick(items: List<T>): T = items[nextInt(items.size)]
    private fun Random.pickLong(): Long = EXTREME_LONGS[nextInt(EXTREME_LONGS.size)]
    private fun Random.pickInt(): Int = EXTREME_INTS[nextInt(EXTREME_INTS.size)]
    private fun Random.extremeLong(): Long =
        if (nextInt(4) < 3) pickLong() else nextLong()

    private fun Random.extremeInt(): Int =
        if (nextInt(4) < 3) pickInt() else nextInt()

    private fun Random.randomString(maxLen: Int, nastyRatio: Int = 3): String {
        val target = if (maxLen <= 0) 0 else nextInt(maxLen + 1)
        val sb = StringBuilder()
        var guard = 0
        while (sb.length < target && guard < target + 8) {
            guard++
            if (nextInt(10) < nastyRatio) {
                sb.append(NASTY_TOKENS[nextInt(NASTY_TOKENS.size)])
            } else if (nextInt(5) == 0) {
                sb.append(SAFE_CHUNKS[nextInt(SAFE_CHUNKS.size)])
            } else {
                sb.append(nextInt(0x20, 0x7F).toChar())
            }
            if (sb.length > maxLen) return sb.substring(0, maxLen)
        }
        return sb.toString()
    }

    private fun Random.safeRandomString(maxLen: Int): String {
        val chunks = nextInt(0, 5)
        val sb = StringBuilder()
        repeat(chunks) {
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(SAFE_CHUNKS[nextInt(SAFE_CHUNKS.size)])
        }
        return if (sb.length > maxLen) sb.substring(0, maxLen) else sb.toString()
    }

    private fun Random.validThreshold(decision: Decision): Int {
        val steps = (decision.range.last - decision.range.first) / decision.step + 1
        return decision.range.first + nextInt(steps) * decision.step
    }

    private fun Random.validStudy(decision: Decision, maxRound: Boolean = false): Study {
        val current = Policy(validThreshold(decision), pick(Search.entries))
        val previous = if (nextBoolean()) Policy(validThreshold(decision), pick(Search.entries)) else null
        val labels = List(nextInt(0, Study.TOTAL + 1)) {
            Label(nextInt(0, decision.featureMax + 1), nextBoolean())
        }
        val round = if (maxRound) Long.MAX_VALUE - 1 else nextLong(1, 1_000_000)
        return Study(decision, current, previous, round, labels, nextBoolean())
    }

    private fun Random.randomStudy(decision: Decision): Study = Study(
        decision = decision,
        current = Policy(pickInt(), pick(Search.entries)),
        previous = if (nextBoolean()) Policy(pickInt(), pick(Search.entries)) else null,
        round = extremeLong(),
        labels = List(nextInt(0, 24)) { Label(pickInt(), nextBoolean()) },
        lastFailed = nextBoolean()
    )

    private fun Random.nonNegativeLong(): Long = when (nextInt(4)) {
        0 -> 0L
        1 -> 1L
        2 -> Long.MAX_VALUE
        else -> nextLong(0L, Long.MAX_VALUE)
    }

    private fun Random.positiveLong(): Long = when (nextInt(4)) {
        0 -> 1L
        1 -> Long.MAX_VALUE
        else -> nextLong(1L, Long.MAX_VALUE)
    }

    private fun Random.atLeastLong(min: Long): Long {
        if (min >= Long.MAX_VALUE) return Long.MAX_VALUE
        return when (nextInt(3)) {
            0 -> Long.MAX_VALUE
            else -> nextLong(min, Long.MAX_VALUE)
        }
    }

    private fun Random.destination(): String =
        buildString { repeat(43) { append(DEST_CHARS[nextInt(DEST_CHARS.length)]) } }

    private fun Random.validHubConfig(): HubConfig {
        val grants = mutableSetOf<Scene>()
        if (nextBoolean()) grants += Scene.INBOX
        if (Scene.INBOX in grants) {
            if (nextBoolean()) grants += Scene.CONTENT
            if (nextBoolean()) grants += Scene.PRIORITY
            if (Scene.CONTENT in grants && nextBoolean()) grants += Scene.FOLLOW
        }
        if (nextBoolean()) grants += Scene.MISSED
        for (s in listOf(Scene.READING, Scene.AUDIO, Scene.LEARNING, Scene.CALENDAR, Scene.MEDIA)) {
            if (nextBoolean()) grants += s
        }
        val since = if (Scene.INBOX in grants) positiveLong() else nonNegativeLong()
        val contentSince = if (Scene.CONTENT in grants) atLeastLong(since) else nonNegativeLong()
        val followSince = if (Scene.FOLLOW in grants) atLeastLong(contentSince) else nonNegativeLong()
        val missedSince = if (Scene.MISSED in grants) positiveLong() else nonNegativeLong()
        val cloud = if (Scene.CONTENT in grants && nextBoolean()) {
            HubCloudGrant(destination(), atLeastLong(contentSince), pick(Allowance.entries))
        } else null
        val usage = HubUsage(
            day = when (nextInt(4)) {
                0 -> 0L
                1 -> Long.MAX_VALUE
                else -> nonNegativeLong()
            },
            attempts = when (nextInt(5)) {
                0 -> 0
                1 -> 7
                2 -> 8
                3 -> Int.MAX_VALUE - 1
                else -> nextInt(0, Int.MAX_VALUE - 1)
            }
        )
        val muted = if (nextBoolean()) {
            val max = nextInt(1, 1025)
            val level = nextInt(1, max + 1)
            val at = positiveLong()
            AudioUndo(level, max, at)
        } else null
        return HubConfig(
            schema = 1,
            grants = grants,
            paused = nextBoolean(),
            since = since,
            contentSince = contentSince,
            followSince = followSince,
            missedSince = missedSince,
            cloud = cloud,
            usage = usage,
            muted = muted,
            reading = validStudy(Decision.READING, maxRound = nextInt(4) == 0),
            priority = validStudy(Decision.PRIORITY, maxRound = nextInt(4) == 0)
        )
    }

    private fun Random.chaoticHubConfig(): HubConfig = HubConfig(
        schema = pick(listOf(Int.MIN_VALUE, -1, 0, 1, 2, Int.MAX_VALUE)),
        grants = Scene.entries.filter { nextBoolean() }.toSet(),
        paused = nextBoolean(),
        since = extremeLong(),
        contentSince = extremeLong(),
        followSince = extremeLong(),
        missedSince = extremeLong(),
        cloud = if (nextBoolean()) {
            HubCloudGrant(randomString(60), extremeLong(), pick(Allowance.entries))
        } else null,
        usage = HubUsage(extremeLong(), extremeInt()),
        muted = if (nextBoolean()) AudioUndo(extremeInt(), extremeInt(), extremeLong()) else null,
        reading = randomStudy(pick(Decision.entries)),
        priority = randomStudy(pick(Decision.entries))
    )

    private fun epochDay(ms: Long): Long =
        Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()

    private fun expectedFresh(undo: AudioUndo, now: Long): Boolean {
        if (!undo.valid()) return false
        val delta = BigInteger.valueOf(now).subtract(BigInteger.valueOf(undo.at))
        return delta >= BigInteger.ZERO && delta <= BigInteger.valueOf(AudioUndo.RESTORE_WINDOW)
    }

    private fun noteIf(list: MutableList<String>, tag: String, detail: String) {
        if (list.count { it.startsWith("[$tag]") } < 2) list += "[$tag] $detail"
    }

    private fun sampleTarget(): HubTarget =
        HubTarget.from(BrainConfig(endpoint = "https://api.example.com/v1", model = "sample-model"))!!

    // ---------------------------------------------------------------------
    // 1. HubConfig validation + setScene/replace/study/eligible/resume
    // ---------------------------------------------------------------------
    @Test
    fun fuzzHubConfigValidationAndTransitions() {
        val rnd = Random(SEED_CONFIG)
        val findings = mutableListOf<String>()
        val allScenes = Scene.entries.toList()

        repeat(300) { round ->
            val valid = rnd.validHubConfig()
            if (!valid.valid()) {
                noteIf(findings, "generator-invalid", "round=$round cfg=$valid")
            }

            // valid() must imply basic relations; allows/running/study/eligible must be total
            if (valid.valid()) {
                if (valid.since < 0 || valid.contentSince < 0 || valid.followSince < 0 || valid.missedSince < 0) {
                    noteIf(findings, "valid-negative-since-any", "round=$round followSince=${valid.followSince} missedSince=${valid.missedSince}")
                }
            }
            if (valid.running != (valid.grants.isNotEmpty() && !valid.paused)) {
                noteIf(findings, "running-invariant", "round=$round grants=${valid.grants} paused=${valid.paused}")
            }
            for (scene in allScenes) {
                val expectedAllows = !valid.paused && scene in valid.grants
                if (valid.allows(scene) != expectedAllows) {
                    noteIf(findings, "allows-invariant", "round=$round scene=$scene")
                }
            }
            for (decision in Decision.entries) {
                val expectedStudy = if (decision == Decision.READING) valid.reading else valid.priority
                if (valid.study(decision) != expectedStudy) {
                    noteIf(findings, "study-mismatch", "round=$round decision=$decision")
                }
                val expectedEligible = valid.allows(Scene.LEARNING) && when (decision) {
                    Decision.READING -> valid.allows(Scene.READING)
                    Decision.PRIORITY -> valid.allows(Scene.PRIORITY) && valid.allows(Scene.CONTENT)
                }
                if (valid.eligible(decision) != expectedEligible) {
                    noteIf(findings, "eligible-mismatch", "round=$round decision=$decision")
                }
            }

            // replace() with a valid Study must keep the config valid
            val replacement = rnd.validStudy(rnd.pick(Decision.entries), maxRound = rnd.nextBoolean())
            val replaced = valid.replace(replacement)
            if (!replaced.valid()) {
                noteIf(findings, "replace-invalid", "round=$round study=$replacement")
            }

            // Disabling a granted scene must preserve validity for a valid input config.
            // This exposes Study.fresh() round overflow at Long.MAX_VALUE - 1.
            val disableCandidates = valid.grants.toList()
            if (disableCandidates.isNotEmpty()) {
                val scene = disableCandidates[rnd.nextInt(disableCandidates.size)]
                val result = runCatching { valid.setScene(scene, false, rnd.extremeLong()) }
                result.exceptionOrNull()?.let {
                    noteIf(findings, "setScene-disable-threw", "round=$round scene=$scene ${it::class.java.name}:${it.message}")
                }
                val disabled = result.getOrNull()
                if (disabled == null) {
                    noteIf(findings, "setScene-disable-null", "round=$round scene=$scene")
                } else if (!disabled.valid()) {
                    noteIf(
                        findings, "setScene-disable-invalid",
                        "round=$round scene=$scene readingRound=${disabled.reading.round} priorityRound=${disabled.priority.round}"
                    )
                } else if (scene in disabled.grants) {
                    noteIf(findings, "setScene-disable-still-granted", "round=$round scene=$scene")
                }
            }

            // Enabling a missing scene must return null or a valid config containing it.
            val enableCandidates = allScenes.filter { it !in valid.grants }
            if (enableCandidates.isNotEmpty()) {
                val scene = enableCandidates[rnd.nextInt(enableCandidates.size)]
                val now = rnd.extremeLong()
                val result = runCatching { valid.setScene(scene, true, now) }
                result.exceptionOrNull()?.let {
                    noteIf(findings, "setScene-enable-threw", "round=$round scene=$scene now=$now ${it::class.java.name}:${it.message}")
                }
                val enabled = result.getOrNull()
                if (enabled != null) {
                    if (!enabled.valid()) {
                        noteIf(findings, "setScene-enable-invalid", "round=$round scene=$scene now=$now")
                    }
                    if (scene !in enabled.grants) {
                        noteIf(findings, "setScene-enable-missing", "round=$round scene=$scene now=$now")
                    }
                }
            }

            // resume(now) should not turn a valid config into an invalid one.
            val now = rnd.extremeLong()
            val resumed = runCatching { valid.resume(now) }
            resumed.exceptionOrNull()?.let {
                noteIf(findings, "resume-threw", "round=$round now=$now ${it::class.java.name}:${it.message}")
            }
            resumed.getOrNull()?.let { r ->
                if (!r.valid()) {
                    noteIf(findings, "resume-invalid", "round=$round now=$now grants=${valid.grants} since=${r.since} missedSince=${r.missedSince}")
                }
                if (r.paused) noteIf(findings, "resume-still-paused", "round=$round now=$now")
            }

            // Chaotic configs must never throw from valid()/allows()/replace().
            val chaos = rnd.chaoticHubConfig()
            runCatching { chaos.valid() }.exceptionOrNull()?.let {
                noteIf(findings, "valid-threw-on-chaos", "round=$round ${it::class.java.name}:${it.message}")
            }
            runCatching { chaos.replace(rnd.randomStudy(rnd.pick(Decision.entries))) }.exceptionOrNull()?.let {
                noteIf(findings, "replace-threw-on-chaos", "round=$round ${it::class.java.name}:${it.message}")
            }
            for (s in allScenes) {
                runCatching { chaos.allows(s) }.exceptionOrNull()?.let {
                    noteIf(findings, "allows-threw-on-chaos", "round=$round scene=$s ${it::class.java.name}:${it.message}")
                }
            }
        }

        // Explicit boundary: negative stale timestamps should be rejected by valid().
        val negativeStale = HubConfig(grants = emptySet(), followSince = -1L, missedSince = -1L)
        if (negativeStale.valid()) {
            noteIf(findings, "valid-negative-stale-since", "HubConfig(grants=empty, followSince=-1, missedSince=-1).valid() == true")
        }

        // Explicit boundary: resume(0) on a valid INBOX config invalidates since/contentSince.
        val base = HubConfig(
            grants = setOf(Scene.INBOX, Scene.CONTENT, Scene.FOLLOW),
            since = 1L, contentSince = 1L, followSince = 1L,
            cloud = HubCloudGrant("A".repeat(43), 1L, Allowance.STANDARD)
        )
        if (base.valid()) {
            val resumedAtZero = base.resume(0L)
            if (!resumedAtZero.valid()) {
                noteIf(
                    findings, "resume-zero-invalid",
                    "resume(0) on valid INBOX config -> since=${resumedAtZero.since} contentSince=${resumedAtZero.contentSince} valid=false"
                )
            }
        }

        // Explicit boundary: setScene disable with Study.round == Long.MAX_VALUE - 1.
        val overflowStudy = HubConfig(
            grants = setOf(Scene.INBOX, Scene.PRIORITY),
            since = 1L,
            priority = Study(Decision.PRIORITY, round = Long.MAX_VALUE - 1)
        )
        if (overflowStudy.valid()) {
            val disabled = overflowStudy.setScene(Scene.PRIORITY, false, 1L)
            if (disabled?.valid() == false) {
                noteIf(findings, "setScene-fresh-round-overflow", "round=${disabled.priority.round} valid=false")
            }
        }

        assertTrue("HubConfig fuzz findings:\n" + findings.joinToString("\n"), findings.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 2. HubUsage date/used/reserve arithmetic
    // ---------------------------------------------------------------------
    @Test
    fun fuzzHubUsageAndAllowance() {
        val rnd = Random(SEED_USAGE)
        val findings = mutableListOf<String>()

        repeat(350) { round ->
            val now = when (rnd.nextInt(5)) {
                0 -> rnd.pickLong()
                1 -> 0L
                2 -> 86_400_000L * rnd.nextLong(-3, 3)
                else -> rnd.extremeLong()
            }
            val today = runCatching { epochDay(now) }.getOrElse {
                noteIf(findings, "epochday-threw", "round=$round now=$now ${it::class.java.name}:${it.message}")
                return@repeat
            }
            val dayChoices = longArrayOf(
                Long.MIN_VALUE, -1L, 0L, today - 1, today, today + 1,
                Long.MAX_VALUE, rnd.extremeLong()
            )
            val day = dayChoices[rnd.nextInt(dayChoices.size)]
            val attempts = when (rnd.nextInt(6)) {
                0 -> 0
                1 -> 1
                2 -> 7
                3 -> 8
                4 -> Int.MAX_VALUE - 1
                else -> rnd.pickInt()
            }
            val allowance = rnd.pick(Allowance.entries)
            val usage = HubUsage(day, attempts)

            val expectedValid = day >= 0L && attempts in 0 until Int.MAX_VALUE
            if (usage.valid() != expectedValid) {
                noteIf(findings, "usage-valid-mismatch", "round=$round day=$day attempts=$attempts")
            }

            val used = runCatching { usage.used(now) }
            used.exceptionOrNull()?.let {
                noteIf(findings, "usage-used-threw", "round=$round now=$now day=$day attempts=$attempts ${it::class.java.name}:${it.message}")
            }
            if (used.isSuccess) {
                val expectedUsed = if (today > day) 0 else attempts
                if (used.getOrThrow() != expectedUsed) {
                    noteIf(findings, "usage-used-mismatch", "round=$round now=$now today=$today day=$day attempts=$attempts got=${used.getOrThrow()}")
                }
            }

            val reserved = runCatching { usage.reserve(now, allowance) }
            reserved.exceptionOrNull()?.let {
                noteIf(findings, "usage-reserve-threw", "round=$round now=$now day=$day attempts=$attempts allowance=$allowance ${it::class.java.name}:${it.message}")
            }
            if (reserved.isSuccess && usage.valid()) {
                val prior = if (today > day) 0 else attempts
                val limit = allowance.limit ?: (Int.MAX_VALUE - 1)
                val expected = if (today < day || prior >= limit) null else HubUsage(today, prior + 1)
                val actual = reserved.getOrThrow()
                if (actual != expected) {
                    noteIf(findings, "usage-reserve-mismatch", "round=$round now=$now today=$today day=$day attempts=$attempts allowance=$allowance expected=$expected actual=$actual")
                }
                if (actual != null && !actual.valid()) {
                    noteIf(findings, "usage-reserve-returned-invalid", "round=$round actual=$actual")
                }
            }
        }

        // Explicit UNLIMITED cap boundary: must stop at Int.MAX_VALUE - 1 without overflow.
        val capNow = 86_400_000L
        val nearCap = HubUsage(day = epochDay(capNow), attempts = Int.MAX_VALUE - 2)
        val first = nearCap.reserve(capNow, Allowance.UNLIMITED)
        if (first == null || first.attempts != Int.MAX_VALUE - 1) {
            noteIf(findings, "usage-unlimited-cap", "expected max-1 got=$first")
        }
        val second = first?.reserve(capNow, Allowance.UNLIMITED)
        if (second != null) {
            noteIf(findings, "usage-unlimited-overflow", "expected null at cap got=$second")
        }

        assertTrue("HubUsage fuzz findings:\n" + findings.joinToString("\n"), findings.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 3. HubTarget.from URL/model validation + HubProtocol.request serialization/privacy
    // ---------------------------------------------------------------------
    @Test
    fun fuzzHubTargetAndProtocolRequest() {
        val rnd = Random(SEED_TARGET)
        val findings = mutableListOf<String>()
        val target = sampleTarget()

        repeat(350) { round ->
            val endpoint = when (rnd.nextInt(4)) {
                0 -> rnd.pick(ENDPOINTS)
                1 -> {
                    val base = rnd.pick(ENDPOINTS)
                    base.take(rnd.nextInt(0, base.length + 1)) + rnd.pick(NASTY_TOKENS)
                }
                else -> rnd.pick(ENDPOINTS) + rnd.randomString(30, nastyRatio = 6)
            }
            val model = when (rnd.nextInt(3)) {
                0 -> rnd.pick(MODELS)
                1 -> rnd.randomString(140, nastyRatio = 5)
                else -> rnd.randomString(8, nastyRatio = 0)
            }

            val parsed = runCatching { HubTarget.from(BrainConfig(endpoint, model)) }
            parsed.exceptionOrNull()?.let {
                noteIf(findings, "target-threw", "round=$round endpoint=$endpoint model=$model ${it::class.java.name}:${it.message}")
            }
            val ht = parsed.getOrNull()
            if (ht != null) {
                val urlOk = ht.endpoint.startsWith("https://", ignoreCase = true) &&
                    ht.endpoint.endsWith("/chat/completions") &&
                    '?' !in ht.endpoint && '#' !in ht.endpoint
                if (!urlOk) {
                    noteIf(findings, "target-url-shape", "round=$round input=$endpoint out=${ht.endpoint}")
                }
                if (ht.model != model || model.isBlank() || model.length > 128 ||
                    model.any(Char::isISOControl)
                ) {
                    noteIf(findings, "target-model-shape", "round=$round model=$model out=${ht.model}")
                }
                if (!Regex("[A-Za-z0-9_-]{43}").matches(ht.key)) {
                    noteIf(findings, "target-key-shape", "round=$round key=${ht.key}")
                }
                val again = HubTarget.from(BrainConfig(endpoint, model))
                if (again != ht) {
                    noteIf(findings, "target-nondeterministic", "round=$round endpoint=$endpoint model=$model")
                }
            }

            // Build passage batch with mixed safe/unsafe and malformed sizes.
            val size = when (rnd.nextInt(5)) {
                0 -> rnd.pickInt()
                1 -> 0
                2 -> 7
                else -> rnd.nextInt(1, 7)
            }
            val data = List(size.coerceIn(0, 9)) {
                if (rnd.nextInt(4) == 0) {
                    Passage(rnd.safeRandomString(40), rnd.safeRandomString(120))
                } else {
                    Passage(rnd.randomString(180, nastyRatio = 5), rnd.randomString(260, nastyRatio = 4))
                }
            }

            val expectedPrivacy = runCatching { data.all { NoticePrivacy.safe(it.title, it.body) } }
            expectedPrivacy.exceptionOrNull()?.let {
                noteIf(findings, "privacy-threw", "round=$round ${it::class.java.name}:${it.message}")
            }
            val expectedAllowed = data.size in 1..6 &&
                expectedPrivacy.getOrDefault(false) &&
                data.all { it.body.length <= 220 }

            val request = runCatching { HubProtocol.request(target, data) }
            request.exceptionOrNull()?.let { e ->
                when {
                    e !is IllegalArgumentException ->
                        noteIf(findings, "request-unexpected-exception", "round=$round size=${data.size} ${e::class.java.name}:${e.message}")
                    expectedAllowed ->
                        noteIf(findings, "request-rejected-allowed", "round=$round size=${data.size} data=$data err=${e.message}")
                }
            }
            val body = request.getOrNull()
            if (body != null) {
                if (!expectedAllowed) {
                    noteIf(findings, "request-accepted-disallowed", "round=$round size=${data.size} data=$data")
                }
                val parsedJson = runCatching {
                    val root = Json.parseToJsonElement(body).jsonObject
                    val modelOut = root.getValue("model").jsonPrimitive.content
                    val streamOut = root.getValue("stream").jsonPrimitive.content
                    val maxTokens = root.getValue("max_tokens").jsonPrimitive.content
                    val messages = root.getValue("messages").jsonArray
                    val system = messages[0].jsonObject
                    val user = messages[1].jsonObject
                    val userPayload = Json.parseToJsonElement(user.getValue("content").jsonPrimitive.content).jsonArray
                    if (modelOut != target.model || streamOut != "false" || maxTokens != "512" ||
                        messages.size != 2 ||
                        system.getValue("role").jsonPrimitive.content != "system" ||
                        user.getValue("role").jsonPrimitive.content != "user" ||
                        userPayload.size != data.size
                    ) {
                        error("envelope mismatch")
                    }
                    data.forEachIndexed { i, p ->
                        val obj = userPayload[i].jsonObject
                        if (obj.getValue("index").jsonPrimitive.content != i.toString() ||
                            obj.getValue("title").jsonPrimitive.content != p.title ||
                            obj.getValue("body").jsonPrimitive.content != p.body
                        ) {
                            error("payload mismatch at $i")
                        }
                    }
                }
                parsedJson.exceptionOrNull()?.let {
                    noteIf(findings, "request-roundtrip", "round=$round ${it::class.java.name}:${it.message}")
                }
            }
        }

        // Deterministic contract checks.
        assertNull(HubTarget.from(BrainConfig("http://api.example.com/v1", "m")))
        assertNull(HubTarget.from(BrainConfig(java.net.URI("https", "user:pass", "api.example.com", -1, "/v1", null, null).toASCIIString(), "m")))
        assertNull(HubTarget.from(BrainConfig("https://api.example.com/v1?x=1", "m")))
        assertNull(HubTarget.from(BrainConfig("https://api.example.com/v1#frag", "m")))
        assertNull(HubTarget.from(BrainConfig("https://api.example.com/v1", " ")))
        assertNull(HubTarget.from(BrainConfig("https://api.example.com/v1", "a".repeat(129))))
        assertNull(HubTarget.from(BrainConfig("https://api.example.com/v1", "a\u0000b")))
        assertTrue(HubTarget.from(BrainConfig("https://api.example.com/v1/", "m")) != null)

        val good = HubProtocol.request(target, listOf(Passage("hello", "weekend note")))
        assertTrue(good.contains("\"stream\":false"))

        assertTrue("HubTarget/Protocol request findings:\n" + findings.joinToString("\n"), findings.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 4. HubProtocol.decode malformed JSON / deep nesting / closed set validation
    // ---------------------------------------------------------------------
    @Test
    fun fuzzHubProtocolDecodeMalformed() {
        val rnd = Random(SEED_DECODE)
        val findings = mutableListOf<String>()
        val hints = Hint.entries.filter { it != Hint.CALL }

        fun expectReject(label: String, content: String, count: Int) {
            val result = runCatching { HubProtocol.decode(content, count) }
            val error = result.exceptionOrNull()
            if (result.isSuccess) {
                noteIf(findings, "decode-accepted-invalid", "$label content=${content.take(160)} count=$count -> ${result.getOrThrow()}")
            } else if (error != null && error !is IllegalArgumentException) {
                noteIf(
                    findings, "decode-unexpected-exception",
                    "$label ${error::class.java.name}:${error.message} content=${content.take(120)}"
                )
            }
        }

        fun expectAccept(label: String, content: String, count: Int, hintsExpected: List<Hint>, scoresExpected: List<Int>) {
            val result = runCatching { HubProtocol.decode(content, count) }
            val error = result.exceptionOrNull()
            if (error != null) {
                noteIf(findings, "decode-rejected-valid", "$label ${error::class.java.name}:${error.message} content=${content.take(160)}")
                return
            }
            val cues = result.getOrThrow()
            if (cues.size != count || cues.map { it.hint } != hintsExpected || cues.map { it.score } != scoresExpected) {
                noteIf(findings, "decode-accept-mismatch", "$label got=$cues expected=$hintsExpected/$scoresExpected")
            }
            if (cues.any { it.hint == Hint.CALL || it.score !in 0..10 }) {
                noteIf(findings, "decode-invariant", "$label got=$cues")
            }
        }

        repeat(400) { round ->
            val count = rnd.nextInt(1, 7)
            val indices = (0 until count).toMutableList()
            if (rnd.nextInt(4) == 0) indices.shuffle(rnd)
            val entries = indices.map { idx ->
                """{"index":$idx,"hint":"${hints[rnd.nextInt(hints.size)].name}","score":${rnd.nextInt(0, 11)}}"""
            }.joinToString(",")
            val validJson = "[$entries]"

            // Unmutated roundtrip must succeed and be ordered by index.
            val resultOriginal = runCatching { HubProtocol.decode(validJson, count) }
            resultOriginal.exceptionOrNull()?.let {
                noteIf(findings, "decode-valid-rejected", "round=$round json=$validJson ${it::class.java.name}:${it.message}")
            }
            resultOriginal.getOrNull()?.let { cues ->
                if (cues.size != count || cues.any { it.hint == Hint.CALL || it.score !in 0..10 }) {
                    noteIf(findings, "decode-valid-invariant", "round=$round json=$validJson cues=$cues")
                }
            }

            // Random mutations.
            var mutated = validJson
            repeat(rnd.nextInt(1, 5)) {
                mutated = when (rnd.nextInt(7)) {
                    0 -> if (mutated.isNotEmpty()) mutated.substring(0, rnd.nextInt(mutated.length)) else mutated
                    1 -> if (mutated.isNotEmpty()) {
                        val a = rnd.nextInt(mutated.length)
                        val b = rnd.nextInt(a, mutated.length + 1)
                        mutated.removeRange(a, b)
                    } else mutated
                    2 -> {
                        val pos = rnd.nextInt(0, mutated.length + 1)
                        mutated.substring(0, pos) + rnd.pick(NASTY_TOKENS) + mutated.substring(pos)
                    }
                    3 -> {
                        val pos = rnd.nextInt(0, mutated.length + 1)
                        mutated.substring(0, pos) + '"' + mutated.substring(pos)
                    }
                    4 -> mutated.replaceFirst("hint", rnd.pick(listOf("Hint", "hint ", "HintX", "extra")))
                    5 -> mutated.replaceFirst("score", rnd.pick(listOf("Score", "score", "scoreX", "index")))
                    else -> {
                        val pos = rnd.nextInt(0, mutated.length + 1)
                        mutated.substring(0, pos) + (rnd.nextInt(0, 0x20).toChar()) + mutated.substring(pos)
                    }
                }
            }
            val mutatedCount = if (rnd.nextInt(5) == 0) rnd.pickInt() else count
            val resMutated = runCatching { HubProtocol.decode(mutated, mutatedCount) }
            resMutated.exceptionOrNull()?.let { e ->
                if (e !is IllegalArgumentException) {
                    noteIf(findings, "decode-mutated-unexpected-exception", "round=$round ${e::class.java.name}:${e.message} content=${mutated.take(120)}")
                }
            }
            resMutated.getOrNull()?.let { cues ->
                if (mutatedCount !in 1..6 || cues.size != mutatedCount ||
                    cues.any { it.hint == Hint.CALL || it.score !in 0..10 || it.hint.name.contains("CALL") }
                ) {
                    noteIf(findings, "decode-mutated-invariant", "round=$round count=$mutatedCount cues=$cues content=${mutated.take(120)}")
                }
            }
        }

        expectAccept(
            "ordered",
            """[{"index":0,"hint":"MESSAGE","score":5}]""",
            1, listOf(Hint.MESSAGE), listOf(5)
        )
        expectAccept(
            "out-of-order-is-sorted",
            """[{"index":1,"hint":"TASK","score":7},{"index":0,"hint":"MESSAGE","score":2}]""",
            2, listOf(Hint.MESSAGE, Hint.TASK), listOf(2, 7)
        )
        expectReject("duplicate-index", """[{"index":0,"hint":"MESSAGE","score":1},{"index":0,"hint":"TASK","score":2}]""", 2)
        expectReject("extra-key", """[{"index":0,"hint":"MESSAGE","score":1,"extra":1}]""", 1)
        expectReject("call-hint", """[{"index":0,"hint":"CALL","score":1}]""", 1)
        expectReject("unknown-hint", """[{"index":0,"hint":"message","score":1}]""", 1)
        expectReject("score-11", """[{"index":0,"hint":"MESSAGE","score":11}]""", 1)
        expectReject("score--1", """[{"index":0,"hint":"MESSAGE","score":-1}]""", 1)
        expectReject("negative-index", """[{"index":-1,"hint":"MESSAGE","score":1}]""", 1)
        expectReject("count-mismatch", """[{"index":0,"hint":"MESSAGE","score":1}]""", 2)
        expectReject("empty-array", "[]", 1)
        expectReject("malformed", "[", 1)
        expectReject("trailing-comma", """[{"index":0,"hint":"MESSAGE","score":1},]""", 1)
        expectReject("top-level-object", """{"index":0,"hint":"MESSAGE","score":1}""", 1)
        expectReject("nan", """[{"index":0,"hint":"MESSAGE","score":NaN}]""", 1)
        expectReject("infinity", """[{"index":0,"hint":"MESSAGE","score":Infinity}]""", 1)
        expectReject("huge-number", """[{"index":0,"hint":"MESSAGE","score":1e999999}]""", 1)
        expectReject("too-long", " ".repeat(4097), 1)
        expectReject("deep-nesting", "[".repeat(2000) + "]".repeat(2000), 1)

        assertTrue("HubProtocol.decode findings:\n" + findings.joinToString("\n"), findings.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 5. AudioUndo/Speaker/PlayerReview clock arithmetic
    // ---------------------------------------------------------------------
    @Test
    fun fuzzAudioUndoAndPlayerReviewClocks() {
        val rnd = Random(SEED_AUDIO)
        val findings = mutableListOf<String>()

        repeat(300) { round ->
            val level = rnd.extremeInt()
            val max = rnd.extremeInt()
            val at = if (round % 2 == 0) {
                // Force a positive timestamp near Long.MAX to pair with negative "now".
                when (rnd.nextInt(3)) {
                    0 -> Long.MAX_VALUE
                    1 -> Long.MAX_VALUE - rnd.nextLong(0, 1000)
                    else -> rnd.extremeLong()
                }
            } else rnd.extremeLong()
            val now = if (round % 2 == 0) {
                when (rnd.nextInt(3)) {
                    0 -> Long.MIN_VALUE + rnd.nextLong(0, 30_000)
                    1 -> Long.MIN_VALUE + 5
                    else -> rnd.extremeLong()
                }
            } else rnd.extremeLong()

            val undo = AudioUndo(level, max, at)
            val expectedValid = at > 0 && max in 1..1024 && level >= 1 && level <= max
            if (undo.valid() != expectedValid) {
                noteIf(findings, "audit-undo-valid-mismatch", "round=$round undo=$undo")
            }
            val actualFresh = runCatching { undo.fresh(now) }
            actualFresh.exceptionOrNull()?.let {
                noteIf(findings, "audio-fresh-threw", "round=$round undo=$undo now=$now ${it::class.java.name}:${it.message}")
            }
            if (actualFresh.isSuccess) {
                val expected = expectedFresh(undo, now)
                if (actualFresh.getOrThrow() != expected) {
                    noteIf(findings, "audio-fresh-overflow-or-mismatch", "round=$round at=$at now=$now actual=${actualFresh.getOrThrow()} expected=$expected")
                }
            }

            // Speaker.canMute must be total and match its documented preconditions.
            val speaker = Speaker(
                level = rnd.extremeInt(),
                max = rnd.extremeInt(),
                builtInOnly = rnd.nextBoolean(),
                playing = rnd.nextBoolean(),
                changeable = rnd.nextBoolean()
            )
            val expectedCanMute = speaker.builtInOnly && speaker.playing && speaker.changeable &&
                speaker.level in 1..speaker.max && speaker.max in 1..1024
            if (speaker.canMute != expectedCanMute) {
                noteIf(findings, "speaker-canMute-mismatch", "round=$round speaker=$speaker")
            }

            // AudioUndo.fits
            val fitsActual = runCatching { undo.fits(speaker, now) }
            fitsActual.exceptionOrNull()?.let {
                noteIf(findings, "audio-fits-threw", "round=$round ${it::class.java.name}:${it.message}")
            }
            if (fitsActual.isSuccess) {
                val expectedFits = expectedFresh(undo, now) && speaker.builtInOnly && speaker.changeable &&
                    speaker.level == 0 && speaker.max == undo.max
                if (fitsActual.getOrThrow() != expectedFits) {
                    noteIf(findings, "audio-fits-mismatch", "round=$round undo=$undo speaker=$speaker now=$now")
                }
            }

            // PlayerReview claim freshness window.
            val review = PlayerReview()
            val action = if (rnd.nextBoolean()) Playback.PAUSE else Playback.RESUME
            val request = review.ask(action, at)
            val claimNow = now
            val claimed = runCatching { review.claim(request, claimNow) }
            claimed.exceptionOrNull()?.let {
                noteIf(findings, "player-claim-threw", "round=$round elapsed=$at now=$claimNow ${it::class.java.name}:${it.message}")
            }
            if (claimed.isSuccess) {
                val delta = BigInteger.valueOf(claimNow).subtract(BigInteger.valueOf(at))
                val expectedClaim = delta >= BigInteger.ZERO && delta <= BigInteger.valueOf(30_000)
                if (claimed.getOrThrow() != expectedClaim) {
                    noteIf(findings, "player-claim-overflow-or-mismatch", "round=$round elapsed=$at now=$claimNow actual=${claimed.getOrThrow()} expected=$expectedClaim")
                }
                if (review.claim(request, claimNow)) {
                    noteIf(findings, "player-claim-reusable", "round=$round second claim returned true")
                }
            }
        }

        // Explicit overflow triggers (positive at/elapsed near Long.MAX, now near Long.MIN).
        val explicitUndo = AudioUndo(1, 10, Long.MAX_VALUE)
        if (explicitUndo.fresh(Long.MIN_VALUE + 5)) {
            noteIf(findings, "audio-fresh-wrap-explicit", "at=Long.MAX_VALUE now=Long.MIN_VALUE+5 -> fresh=true")
        }
        val explicitReview = PlayerReview()
        val explicitReq = explicitReview.ask(Playback.PAUSE, Long.MAX_VALUE)
        if (explicitReview.claim(explicitReq, Long.MIN_VALUE + 5)) {
            noteIf(findings, "player-claim-wrap-explicit", "elapsed=Long.MAX_VALUE now=Long.MIN_VALUE+5 -> claim=true")
        }

        // Wrong request must not consume pending request; cancel must clear it.
        val wrongReview = PlayerReview()
        val pending = wrongReview.ask(Playback.RESUME, 100L)
        val wrong = MediaRequest(pending.id + 1, pending.action, pending.elapsed)
        if (wrongReview.claim(wrong, 100L)) {
            noteIf(findings, "player-wrong-request-claimed", "wrong request matched pending")
        }
        if (!wrongReview.claim(pending, 100L)) {
            noteIf(findings, "player-pending-lost-after-wrong", "valid request rejected after wrong claim")
        }
        val cancelReview = PlayerReview()
        val cancelled = cancelReview.ask(Playback.PAUSE, 200L)
        cancelReview.cancel()
        if (cancelReview.claim(cancelled, 200L)) {
            noteIf(findings, "player-cancel-still-claimable", "cancelled request accepted")
        }

        assertTrue("AudioUndo/PlayerReview fuzz findings:\n" + findings.joinToString("\n"), findings.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 6. HubActions state machine with fake DevicePort
    // ---------------------------------------------------------------------
    @Test
    fun fuzzHubActionsStateMachine() {
        val rnd = Random(SEED_ACTIONS)
        val findings = mutableListOf<String>()

        repeat(300) { round ->
            val port = FakeDevicePort(
                comfortState = if (rnd.nextInt(5) == 0) {
                    ComfortState(dim = if (rnd.nextBoolean()) 0f else 0.3f, warmth = 0f)
                } else ComfortState(),
                speakerValue = if (rnd.nextInt(6) == 0) null else Speaker(
                    level = rnd.extremeInt(),
                    max = rnd.extremeInt(),
                    builtInOnly = rnd.nextBoolean(),
                    playing = rnd.nextBoolean(),
                    changeable = rnd.nextBoolean()
                ),
                swapResult = rnd.nextInt(6) != 0,
                changeResult = rnd.nextInt(6) != 0
            )
            if (rnd.nextBoolean()) port.conflicts.add("l1.comfort")
            if (rnd.nextBoolean()) port.conflicts.add("l1.volume")
            if (rnd.nextBoolean()) port.manuals.add("l1.comfort")
            if (rnd.nextBoolean()) port.manuals.add("l1.volume")
            val actions = HubActions(port)

            repeat(30) { step ->
                when (rnd.nextInt(6)) {
                    0 -> {
                        val beforeActive = actions.readingActive
                        val res = runCatching { actions.startReading() }
                        res.exceptionOrNull()?.let {
                            noteIf(findings, "start-threw", "round=$round step=$step ${it::class.java.name}:${it.message}")
                        }
                        res.getOrNull()?.let { outcome ->
                            if (outcome == Outcome.READING_ON && !actions.readingActive) {
                                noteIf(findings, "start-on-not-active", "round=$round step=$step")
                            }
                            if (outcome != Outcome.READING_ON && beforeActive != actions.readingActive) {
                                noteIf(findings, "start-failed-mutated-reading", "round=$round step=$step outcome=$outcome")
                            }
                        }
                    }
                    1 -> {
                        val res = runCatching { actions.endReading() }
                        res.exceptionOrNull()?.let {
                            noteIf(findings, "end-threw", "round=$round step=$step ${it::class.java.name}:${it.message}")
                        }
                        res.getOrNull()?.let { outcome ->
                            // READING_OFF must deactivate; null is a no-op so nothing can be active.
                            // MANUAL may keep the tint when the device is still in the warmed state
                            // (transient swap failure) so a later endReading() can retry.
                            if (outcome == Outcome.READING_OFF && actions.readingActive) {
                                noteIf(findings, "end-off-still-active", "round=$round step=$step")
                            }
                            if (outcome == null && actions.readingActive) {
                                noteIf(findings, "end-null-still-active", "round=$round step=$step")
                            }
                        }
                    }
                    2 -> {
                        val at = rnd.extremeLong()
                        val saveOk = rnd.nextInt(4) != 0
                        val offered = mutableListOf<AudioUndo?>()
                        var saved: AudioUndo? = null
                        val res = runCatching {
                            actions.mute(at) { undo ->
                                offered += undo
                                if (undo != null && !undo.valid()) {
                                    noteIf(findings, "mute-offered-invalid-undo", "round=$round step=$step at=$at undo=$undo")
                                }
                                if (saveOk) {
                                    saved = undo
                                    true
                                } else false
                            }
                        }
                        res.exceptionOrNull()?.let {
                            noteIf(findings, "mute-threw", "round=$round step=$step at=$at ${it::class.java.name}:${it.message}")
                        }
                        res.getOrNull()?.let { outcome ->
                            if (outcome == Outcome.MUTED) {
                                val current = port.speaker()
                                if (current == null || current.level != 0) {
                                    noteIf(findings, "mute-muted-invariant", "round=$round step=$step outcome=$outcome current=$current")
                                }
                            }
                            if (outcome == Outcome.SKIPPED) {
                                val before = port.speaker()
                                if (before != null && before.canMute) {
                                    noteIf(findings, "mute-skipped-mutable", "round=$round step=$step before=$before")
                                }
                            }
                        }
                        if (saved == null && offered.none { it != null }) {
                            // no-op; saved may clear via record(null) on rollback
                        }
                    }
                    3 -> {
                        val undo = if (rnd.nextInt(3) == 0) {
                            val max = rnd.extremeInt()
                            AudioUndo(rnd.extremeInt(), max, rnd.extremeLong())
                        } else {
                            val max = rnd.nextInt(1, 1025)
                            AudioUndo(rnd.nextInt(1, max + 1), max, rnd.extremeLong())
                        }
                        val now = rnd.extremeLong()
                        val res = runCatching { actions.restore(undo, now) }
                        res.exceptionOrNull()?.let {
                            noteIf(findings, "restore-threw", "round=$round step=$step undo=$undo now=$now ${it::class.java.name}:${it.message}")
                        }
                        res.getOrNull()?.let { outcome ->
                            if (outcome == Outcome.RESTORED) {
                                val current = port.speaker()
                                if (current == null || current.level != undo.level || current.max != undo.max || !current.builtInOnly) {
                                    noteIf(findings, "restore-invariant", "round=$round step=$step undo=$undo current=$current")
                                }
                            }
                            if (outcome == Outcome.FAILED && port.speaker() != null) {
                                noteIf(findings, "restore-failed-with-speaker", "round=$round step=$step")
                            }
                        }
                    }
                    4 -> {
                        // External/out-of-order state mutation.
                        if (rnd.nextBoolean()) {
                            port.comfortState = ComfortState(
                                dim = if (rnd.nextBoolean()) 0f else 0.2f,
                                warmth = if (rnd.nextBoolean()) 0f else 0.24f
                            )
                        } else {
                            port.speakerValue = if (rnd.nextInt(5) == 0) null else Speaker(
                                rnd.extremeInt(), rnd.extremeInt(),
                                rnd.nextBoolean(), rnd.nextBoolean(), rnd.nextBoolean()
                            )
                        }
                    }
                    else -> {
                        val target = if (rnd.nextBoolean()) "l1.comfort" else "l1.volume"
                        val flag = if (rnd.nextBoolean()) {
                            val set = if (target == "l1.comfort") port.conflicts else port.manuals
                            set.add(target)
                            true
                        } else {
                            val set = if (target == "l1.comfort") port.manuals else port.conflicts
                            set.remove(target)
                            false
                        }
                        if (flag) {
                            if (rnd.nextBoolean()) {
                                (if (target == "l1.comfort") port.manuals else port.conflicts).add(target)
                            }
                        }
                    }
                }
            }
        }

        assertTrue("HubActions state-machine findings:\n" + findings.joinToString("\n"), findings.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 7. HubContext intervals + CalendarRead pure helpers
    // ---------------------------------------------------------------------
    @Test
    fun fuzzHubContextIntervalsAndCalendarRead() {
        val rnd = Random(SEED_CONTEXT)
        val findings = mutableListOf<String>()

        repeat(350) { round ->
            val size = rnd.nextInt(0, 18)
            val slots = List(size) {
                val start = if (rnd.nextInt(5) == 0) rnd.pickLong() else rnd.nextLong(-100_000L, 100_001L)
                val end = if (rnd.nextInt(5) == 0) rnd.pickLong() else rnd.nextLong(-100_000L, 100_001L)
                BusySlot(start, end)
            }
            val at = if (rnd.nextInt(2) == 0) rnd.pickLong() else rnd.nextLong(-120_000L, 120_001L)
            val start = rnd.extremeLong()
            val until = rnd.extremeLong()

            for (slot in slots) {
                val expectedContains = slot.start <= at && at < slot.end
                if (slot.contains(at) != expectedContains) {
                    noteIf(findings, "busy-slot-contains", "round=$round slot=$slot at=$at")
                }
                val expectedBusy = slot.start < until && slot.end > start
                val actualBusy = runCatching { CalendarRead.busy(listOf(slot), start, until) }
                actualBusy.exceptionOrNull()?.let {
                    noteIf(findings, "calendar-busy-threw", "round=$round ${it::class.java.name}:${it.message}")
                }
                if (actualBusy.isSuccess && actualBusy.getOrThrow() != expectedBusy) {
                    noteIf(findings, "calendar-busy-mismatch", "round=$round slot=$slot start=$start until=$until")
                }
            }

            val ctx = HubContext(slots = slots)
            val busyUntil = runCatching { ctx.busyUntil(at) }
            busyUntil.exceptionOrNull()?.let {
                noteIf(findings, "busyUntil-threw", "round=$round at=$at slots=$slots ${it::class.java.name}:${it.message}")
            }
            if (busyUntil.isSuccess) {
                val result = busyUntil.getOrThrow()
                val anyContains = slots.any { it.start <= at && at < it.end }
                if ((result != null) != anyContains) {
                    noteIf(findings, "busyUntil-nullity", "round=$round at=$at result=$result anyContains=$anyContains slots=$slots")
                }
                if (result != null && result <= at) {
                    noteIf(findings, "busyUntil-not-future", "round=$round at=$at result=$result")
                }
            }

            val nextBoundary = runCatching { ctx.nextBoundary(at) }
            nextBoundary.exceptionOrNull()?.let {
                noteIf(findings, "nextBoundary-threw", "round=$round at=$at ${it::class.java.name}:${it.message}")
            }
            if (nextBoundary.isSuccess) {
                val expected = slots.flatMap { listOf(it.start, it.end) }.filter { it > at }.minOrNull()
                if (nextBoundary.getOrThrow() != expected) {
                    noteIf(findings, "nextBoundary-mismatch", "round=$round at=$at expected=$expected got=${nextBoundary.getOrThrow()}")
                }
            }

            val validRange = runCatching { CalendarRead.validRange(start, until) }
            validRange.exceptionOrNull()?.let {
                noteIf(findings, "validRange-threw", "round=$round ${it::class.java.name}:${it.message}")
            }
            if (validRange.isSuccess && validRange.getOrThrow() != (until > start)) {
                noteIf(findings, "validRange-mismatch", "round=$round start=$start until=$until")
            }

            val permitted = rnd.nextBoolean()
            val visible = rnd.nextBoolean()
            val slotsNullable = if (rnd.nextInt(5) == 0) null else slots
            val complete = runCatching { CalendarRead.complete(slotsNullable, permitted, visible) }
            complete.exceptionOrNull()?.let {
                noteIf(findings, "complete-threw", "round=$round ${it::class.java.name}:${it.message}")
            }
            if (complete.isSuccess) {
                val expected = slotsNullable?.takeIf {
                    permitted && visible && it.size < CalendarRead.MAX_SLOTS
                }
                if (complete.getOrThrow() != expected) {
                    noteIf(findings, "complete-mismatch", "round=$round permitted=$permitted visible=$visible size=${slotsNullable?.size}")
                }
            }
        }

        // Explicit boundary behavior of CalendarRead.
        assertNull(CalendarRead.complete(null, true, true))
        assertNull(CalendarRead.complete(emptyList(), false, true))
        assertNull(CalendarRead.complete(emptyList(), true, false))
        val slots127 = List(127) { BusySlot(it.toLong(), it + 1L) }
        val slots128 = List(128) { BusySlot(it.toLong(), it + 1L) }
        assertEquals(slots127, CalendarRead.complete(slots127, true, true))
        assertNull(CalendarRead.complete(slots128, true, true))
        assertEquals(128, CalendarRead.MAX_SLOTS)
        assertEquals(512, CalendarRead.MAX_ROWS)
        assertTrue(CalendarRead.validRange(0L, 1L))
        assertFalse(CalendarRead.validRange(1L, 1L))

        assertTrue("HubContext/CalendarRead findings:\n" + findings.joinToString("\n"), findings.isEmpty())
    }

    // ---------------------------------------------------------------------
    // 8. Android-framework boundary marker + HubDemo determinism
    // ---------------------------------------------------------------------
    @Test
    fun staticAuditMarker() {
        // AndroidContextPort itself requires android.content.Context / ContentResolver and is
        // intentionally not instantiated in JVM unit tests. Pure CalendarRead was fuzzed above.
        assertEquals(128, CalendarRead.MAX_SLOTS)
        assertEquals(512, CalendarRead.MAX_ROWS)

        val first = replayHubDemo(faceDown = false, drift = false)
        val second = replayHubDemo(faceDown = false, drift = false)
        assertEquals(first, second)
        assertTrue(first.visible >= 0)
        assertTrue(first.folded >= 0)

        for (faceDown in listOf(false, true)) {
            for (drift in listOf(false, true)) {
                val outcome = runCatching { replayHubDemo(faceDown, drift) }
                assertTrue("replayHubDemo threw for faceDown=$faceDown drift=$drift: ${outcome.exceptionOrNull()}", outcome.isSuccess)
                val demo = outcome.getOrThrow()
                assertEquals(demo, replayHubDemo(faceDown, drift))
            }
        }
    }

    // ---------------------------------------------------------------------
    // Fake DevicePort (no Android framework)
    // ---------------------------------------------------------------------
    private class FakeDevicePort(
        var comfortState: ComfortState = ComfortState(),
        var speakerValue: Speaker? = Speaker(5, 15, true, true, true),
        val conflicts: MutableSet<String> = mutableSetOf(),
        val manuals: MutableSet<String> = mutableSetOf(),
        var swapResult: Boolean = true,
        var changeResult: Boolean = true,
        var playbackResult: Boolean = false
    ) : DevicePort {
        override val comfort: ComfortState get() = comfortState
        override fun swap(before: ComfortState, after: ComfortState): Boolean {
            if (!swapResult) return false
            if (comfortState != before) return false
            comfortState = after
            return true
        }
        override fun bluetoothPresent(): Boolean = true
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
