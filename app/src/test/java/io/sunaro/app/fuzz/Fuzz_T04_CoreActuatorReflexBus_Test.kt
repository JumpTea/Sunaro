// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.actuator.ActionCommand
import io.sunaro.app.core.actuator.Actuator
import io.sunaro.app.core.actuator.ActuatorHub
import io.sunaro.app.core.actuator.ActuatorResult
import io.sunaro.app.core.actuator.CapabilityTier
import io.sunaro.app.core.actuator.ComfortActuator
import io.sunaro.app.core.actuator.ComfortChannel
import io.sunaro.app.core.actuator.ComfortState
import io.sunaro.app.core.actuator.DisabledL2Bridge
import io.sunaro.app.core.actuator.L2Bridge
import io.sunaro.app.core.actuator.NoticeActuator
import io.sunaro.app.core.actuator.CalendarAlarmActuator
import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.evolution.AdaptiveTuner
import io.sunaro.app.core.evolution.RuleBook
import io.sunaro.app.core.plugin.PluginCategory
import io.sunaro.app.core.plugin.PluginContext
import io.sunaro.app.core.plugin.PluginDescriptor
import io.sunaro.app.core.plugin.PluginRegistry
import io.sunaro.app.core.plugin.SunaroPlugin
import io.sunaro.app.core.reflex.CompareOp
import io.sunaro.app.core.reflex.ReflexEngine
import io.sunaro.app.core.reflex.ReflexRule
import io.sunaro.app.core.reflex.RuleCondition
import io.sunaro.app.core.reflex.RuleOrigin
import io.sunaro.app.core.reflex.RuleState
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.world.PhysicalNode
import io.sunaro.app.core.world.WorldAction
import io.sunaro.app.core.world.WorldAdapter
import io.sunaro.app.core.world.WorldHub
import io.sunaro.app.core.world.WorldProtocol
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.fail
import org.junit.Test
import java.math.BigInteger
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.CancellationException
import kotlin.random.Random

private class Violations {
    private val samples = LinkedHashMap<String, MutableList<String>>()
    private val counts = LinkedHashMap<String, Int>()

    fun add(category: String, sample: String) {
        counts[category] = (counts[category] ?: 0) + 1
        val list = samples.getOrPut(category) { mutableListOf() }
        if (list.size < 3) list.add(sample)
    }

    fun assertEmpty() {
        if (samples.isNotEmpty()) {
            val message = buildString {
                append("Fuzz violations detected (${counts.values.sum()} total):")
                counts.forEach { (category, count) ->
                    append("\n[$category] count=$count samples=${samples[category]}")
                }
            }
            fail(message)
        }
    }
}

private val TOKENS = listOf(
    "a", "Z", "0", ".", "/", "..", "\\", " ", "\t", "\n", "\r",
    "\u0000", "\u0001", "\u0007", "\u001B", "\u001F", "\u007F", "\u0080",
    "\u200B", "\u202E", "\uD800", "\uDFFF", "\uFFFD",
    "中", "文", "😀", "עברית", "مرحبا", "\"", "'", "{}", "[]", "%s", "NaN", "Infinity"
)

private fun randomToken(rng: Random, min: Int = 0, max: Int = 8): String {
    val parts = rng.nextInt(min, max + 1)
    val sb = StringBuilder()
    repeat(parts) { sb.append(TOKENS[rng.nextInt(TOKENS.size)]) }
    return sb.toString()
}

private fun randomStringMap(rng: Random, maxEntries: Int = 4): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    repeat(rng.nextInt(0, maxEntries + 1)) {
        out[randomToken(rng, 0, 4)] = if (rng.nextInt(12) == 0) "x".repeat(512) else randomToken(rng, 0, 5)
    }
    return out
}

private fun randomFiniteDouble(rng: Random): Double {
    val pool = doubleArrayOf(
        -0.0, 0.0, Double.MIN_VALUE, -Double.MIN_VALUE,
        Double.MAX_VALUE, -Double.MAX_VALUE, 1e308, -1e308, 1e-308, 1.0, -1.0
    )
    return if (rng.nextInt(3) == 0) pool[rng.nextInt(pool.size)] else {
        val v = rng.nextDouble(-1e9, 1e9) * if (rng.nextBoolean()) 1.0 else 1.0
        if (v.isFinite()) v else 0.0
    }
}

private fun randomDoubleMap(rng: Random): Map<String, Double> {
    val out = LinkedHashMap<String, Double>()
    repeat(rng.nextInt(0, 4)) {
        out[randomToken(rng, 0, 4)] = randomFiniteDouble(rng)
    }
    return out
}

private fun randomFloat(rng: Random): Float = when (rng.nextInt(7)) {
    0 -> Float.NaN
    1 -> Float.POSITIVE_INFINITY
    2 -> Float.NEGATIVE_INFINITY
    3 -> -0.0f
    4 -> Float.fromBits(rng.nextInt())
    5 -> Float.MAX_VALUE
    else -> rng.nextFloat() * 4f - 2f
}

private fun mutateLevel(rng: Random): String = when (rng.nextInt(7)) {
    0 -> listOf(
        "NaN", "-NaN", "+NaN", "nan", "Infinity", "+Infinity", "-Infinity",
        "1e999", "-1e999", "0x1.0p2", "", " ", "0", "0.1", ".5", "1e-45",
        "-0", "1,5", "\u0000", "9".repeat(512)
    )[rng.nextInt(20)]
    1 -> {
        val chars = "NaInfinity0123456789.eE+-xXpP, _\u0000"
        val sb = StringBuilder()
        repeat(rng.nextInt(1, 32)) { sb.append(chars[rng.nextInt(chars.length)]) }
        sb.toString()
    }
    2 -> "NaN"
    3 -> "Infinity"
    4 -> rng.nextInt().toString() + "." + rng.nextInt(1000)
    5 -> "x".repeat(rng.nextInt(1, 128))
    else -> (rng.nextFloat() * 10f - 5f).toString()
}

private fun statusOf(result: ActuatorResult): String = when (result) {
    is ActuatorResult.Done -> "done"
    is ActuatorResult.NeedsPermission -> "needs_permission"
    is ActuatorResult.Unavailable -> "unavailable"
    is ActuatorResult.Failed -> "failed"
}

private fun detailOf(result: ActuatorResult): String = when (result) {
    is ActuatorResult.Done -> result.message
    is ActuatorResult.NeedsPermission -> result.settingsAction
    is ActuatorResult.Unavailable -> result.reason
    is ActuatorResult.Failed -> result.error
}

private fun hasVisibleNoticeText(text: String): Boolean {
    if (text.isEmpty()) return false
    var index = 0
    while (index < text.length) {
        val codePoint = text.codePointAt(index)
        index += Character.charCount(codePoint)
        val visible = !Character.isWhitespace(codePoint) && !Character.isSpaceChar(codePoint) &&
            !Character.isISOControl(codePoint) &&
            Character.getType(codePoint) !in setOf(
                Character.CONTROL.toInt(),
                Character.FORMAT.toInt(),
                Character.SURROGATE.toInt(),
                Character.UNASSIGNED.toInt()
            )
        if (visible) return true
    }
    return false
}

private fun allocatePluginContext(): PluginContext {
    val unsafeClass = Class.forName("sun.misc.Unsafe")
    val field = unsafeClass.getDeclaredField("theUnsafe")
    field.isAccessible = true
    val unsafe = field.get(null)
    val allocate = unsafeClass.getMethod("allocateInstance", Class::class.java)
    return allocate.invoke(unsafe, PluginContext::class.java) as PluginContext
}

private fun sampleRule(id: String): ReflexRule = ReflexRule(
    id = id,
    title = "rule-$id",
    topic = Topics.HW_BATTERY,
    condition = RuleCondition(key = "level", op = CompareOp.LT, threshold = 20.0),
    actions = listOf(ActionCommand(target = "l1.notice", verb = "say", args = mapOf("text" to "low")))
)

private data class PluginSpec(
    val defaultBehavior: Int,
    val startBehavior: Int,
    val stopBehavior: Int,
    val descriptor: PluginDescriptor
)

class Fuzz_T04_CoreActuatorReflexBus_Test {

    @Test
    fun fuzzSignalBus_ringAndRecentInvariants() = runTest {
        val rng = Random(0x54A20401)
        val violations = Violations()

        for (capacity in listOf(0, -1, -7, Int.MIN_VALUE)) {
            val bus = try {
                SignalBus(capacity)
            } catch (e: IllegalArgumentException) {
                null
            } catch (e: Throwable) {
                violations.add(
                    "SignalBus invalid capacity constructor threw unexpected exception",
                    "capacity=$capacity ${e.javaClass.simpleName}: ${e.message}"
                )
                null
            }
            if (bus != null) {
                try {
                    bus.tryEmit(Signal(topic = "cap.$capacity", at = 0L))
                    val recent = bus.recent()
                    if (recent.size > maxOf(0, capacity)) {
                        violations.add("SignalBus invalid capacity retained more than capacity", "capacity=$capacity recent=${recent.size}")
                    }
                } catch (e: Throwable) {
                    violations.add(
                        "SignalBus(ringCapacity=$capacity) constructed but record/emit threw uncaught exception",
                        "${e.javaClass.simpleName}: ${e.message}"
                    )
                }
            }
        }

        val validBus = SignalBus(4)
        repeat(3) { validBus.tryEmit(Signal(topic = "t$it", at = it.toLong())) }
        for (limit in listOf(-1, -5, Int.MIN_VALUE)) {
            try {
                val recent = validBus.recent(limit)
                if (recent.isNotEmpty()) {
                    violations.add("SignalBus.recent(negative) returned elements", "limit=$limit size=${recent.size}")
                }
            } catch (e: Throwable) {
                violations.add(
                    "SignalBus.recent(limit<0) threw uncaught exception",
                    "limit=$limit ${e.javaClass.simpleName}: ${e.message}"
                )
            }
        }
        try {
            if (validBus.recent(0).isNotEmpty()) violations.add("SignalBus.recent(0) returned elements", "size=${validBus.recent(0).size}")
        } catch (e: Throwable) {
            violations.add("SignalBus.recent(0) threw", "${e.javaClass.simpleName}: ${e.message}")
        }

        repeat(300) { round ->
            val capacity = 1 + rng.nextInt(64)
            val bus = SignalBus(capacity)
            val expected = ArrayDeque<Signal>()
            repeat(32) { i ->
                val topic = if (rng.nextInt(4) == 0) randomToken(rng, 1, 4) else listOf(
                    "", "hw.battery", "hw.sensor", "world.nfc", "主题/😀", "עברית", "\u0000", "x".repeat(1024)
                )[rng.nextInt(8)]
                val signal = Signal(
                    topic = topic,
                    values = randomDoubleMap(rng),
                    tags = randomStringMap(rng),
                    at = rng.nextLong()
                )
                if (rng.nextBoolean()) bus.tryEmit(signal) else bus.emit(signal)
                expected.addLast(signal)
                if (expected.size > capacity) expected.removeFirst()

                val actual = try {
                    bus.recent(capacity)
                } catch (e: Throwable) {
                    violations.add("SignalBus.recent(capacity) threw", "round=$round i=$i ${e.javaClass.simpleName}: ${e.message}")
                    emptyList()
                }
                if (actual != expected.toList()) {
                    violations.add(
                        "SignalBus ring FIFO/capacity invariant broken",
                        "round=$round i=$i capacity=$capacity actualSize=${actual.size} expectedSize=${expected.size}"
                    )
                }
                if (bus.latestFor(signal.topic) != signal) {
                    violations.add("SignalBus.latestFor did not return most recent topic signal", "round=$round i=$i topic=$topic")
                }
                if (i % 23 == 0) {
                    val limit = rng.nextInt(0, capacity + 3)
                    val sub = bus.recent(limit)
                    val expectedSub = expected.toList().takeLast(minOf(limit, expected.size))
                    if (sub != expectedSub) {
                        violations.add(
                            "SignalBus.recent(limit) prefix/tail mismatch",
                            "round=$round i=$i capacity=$capacity limit=$limit sub=${sub.size} expected=${expectedSub.size}"
                        )
                    }
                }
            }
        }
        violations.assertEmpty()
    }

    @Test
    fun fuzzSignalBus_streamPrefixRoutingBoundary() = runTest {
        val rng = Random(0x54A20402)
        val violations = Violations()

        val deterministic = listOf(
            "hw" to listOf("hw", "hw.sensor", "hw2", "hwx", "hw."),
            "a.b" to listOf("a.b", "a.b.c", "a.bc", "a.b.", "ab", "a.bx"),
            "reflex.notice" to listOf("reflex.notice", "reflex.notice.extra", "reflex.noticeX"),
            "" to listOf("", "x", "a.b")
        )
        for ((prefix, topics) in deterministic) {
            val bus = SignalBus(16)
            val received = mutableListOf<Signal>()
            val job = launch { bus.stream(prefix).collect { received.add(it) } }
            runCurrent()
            val emitted = topics.mapIndexed { idx, t -> Signal(topic = t, at = idx.toLong()) }
            emitted.forEach { bus.emit(it) }
            runCurrent()
            job.cancel()
            runCurrent()
            val expected = if (prefix.isEmpty()) emitted else emitted.filter {
                it.topic == prefix || it.topic.startsWith("$prefix.")
            }
            if (received != expected) {
                violations.add(
                    "SignalBus.stream(prefix) boundary over-match",
                    "prefix='$prefix' received=${received.map { it.topic }} expected=${expected.map { it.topic }}"
                )
            }
        }

        repeat(250) { round ->
            val prefix = randomToken(rng, 1, 3)
            val suffix = randomToken(rng, 1, 3)
            val topics = linkedSetOf(
                prefix,
                "$prefix.$suffix",
                "$prefix$suffix",
                "$prefix.${suffix}x",
                "$prefix$suffix.more",
                suffix,
                ""
            )
            val bus = SignalBus(32)
            val received = mutableListOf<Signal>()
            val job = launch { bus.stream(prefix).collect { received.add(it) } }
            runCurrent()
            val emitted = topics.mapIndexed { idx, t -> Signal(topic = t, at = idx.toLong()) }
            emitted.forEach { bus.emit(it) }
            runCurrent()
            job.cancel()
            runCurrent()
            val expected = emitted.filter { it.topic == prefix || it.topic.startsWith("$prefix.") }
            if (received != expected) {
                violations.add(
                    "SignalBus.stream(prefix) fuzz boundary mismatch",
                    "round=$round prefix='$prefix' received=${received.map { it.topic }} expected=${expected.map { it.topic }}"
                )
            }
        }
        violations.assertEmpty()
    }

    @Test
    fun fuzzActuatorHub_dispatchRoutingAndFaultIsolation() = runTest {
        val rng = Random(0x54A20403)
        val violations = Violations()

        var lastAction: WorldAction? = null
        val adapter = object : WorldAdapter {
            override val id: String = "adapter"
            override val protocol: WorldProtocol = WorldProtocol.WEBHOOK
            override suspend fun discover(): List<PhysicalNode> = emptyList()
            override suspend fun perform(action: WorldAction): ActuatorResult {
                lastAction = action
                return ActuatorResult.Done("world:${action.nodeId}:${action.verb}")
            }
        }
        val boomAdapter = object : WorldAdapter {
            override val id: String = "adapter-boom"
            override val protocol: WorldProtocol = WorldProtocol.WEBHOOK
            override suspend fun discover(): List<PhysicalNode> = emptyList()
            override suspend fun perform(action: WorldAction): ActuatorResult {
                throw IllegalStateException("adapter boom")
            }
        }
        val worldHub = WorldHub(listOf(adapter, boomAdapter))

        val echo = object : Actuator {
            override val id: String = "test.echo"
            override val tier: CapabilityTier = CapabilityTier.L1_STANDARD
            override val title: String = "echo"
            override fun available(): Boolean = true
            override suspend fun execute(command: ActionCommand): ActuatorResult =
                ActuatorResult.Done("echo:${command.verb}:${command.args.size}")
        }
        val boom = object : Actuator {
            override val id: String = "test.boom"
            override val tier: CapabilityTier = CapabilityTier.L1_STANDARD
            override val title: String = "boom"
            override fun available(): Boolean = true
            override suspend fun execute(command: ActionCommand): ActuatorResult {
                if (command.verb.startsWith("null-")) throw IllegalStateException()
                throw IllegalStateException("boom:${command.verb}")
            }
        }
        val cancelActuator = object : Actuator {
            override val id: String = "test.cancel"
            override val tier: CapabilityTier = CapabilityTier.L1_STANDARD
            override val title: String = "cancel"
            override fun available(): Boolean = true
            override suspend fun execute(command: ActionCommand): ActuatorResult {
                throw CancellationException("actuator-cancelled")
            }
        }
        var l2EnabledFlag = true
        val faultyL2 = object : L2Bridge {
            override val id: String = "l2.faulty"
            override val enabled: Boolean
                get() = throw IllegalStateException("l2 enabled getter boom")
            override fun probe(): Boolean = true
            override fun hasPermission(): Boolean = throw IllegalStateException("l2 permission boom")
            override suspend fun execute(command: ActionCommand): ActuatorResult = when (command.target) {
                "l2.throw" -> throw IllegalArgumentException("l2 execute boom")
                "l2.empty" -> throw IllegalStateException()
                "l2.cancel" -> throw CancellationException("l2-cancelled")
                else -> ActuatorResult.Done("l2:${command.verb}")
            }
        }
        val bus = SignalBus(256)
        val hub = ActuatorHub(bus, worldHub, faultyL2, { l2EnabledFlag }, listOf(echo, boom, cancelActuator))

        try {
            val infos = hub.list(includeL2 = true)
            val l2Info = infos.firstOrNull { it.id == faultyL2.id }
            if (l2Info != null && l2Info.available) {
                violations.add("ActuatorHub.list marked L2 bridge with throwing metadata as available", "l2Info=$l2Info")
            }
        } catch (e: Throwable) {
            violations.add(
                "ActuatorHub.list(includeL2=true) leaks uncaught L2 metadata exception",
                "${e.javaClass.simpleName}: ${e.message}"
            )
        }
        try {
            val l1 = hub.list(includeL2 = false)
            if (l1.any { it.id == "l2.faulty" }) violations.add("list(includeL2=false) exposed L2 bridge entry", "ids=${l1.map { it.id }}")
        } catch (e: Throwable) {
            violations.add("ActuatorHub.list(includeL2=false) threw", "${e.javaClass.simpleName}: ${e.message}")
        }

        val availBoom = object : Actuator {
            override val id: String = "test.avail-boom"
            override val tier: CapabilityTier = CapabilityTier.L1_STANDARD
            override val title: String = "avail-boom"
            override fun available(): Boolean = throw IllegalStateException("available boom")
            override suspend fun execute(command: ActionCommand): ActuatorResult = ActuatorResult.Done("ok")
        }
        val availHub = ActuatorHub(SignalBus(8), WorldHub(), DisabledL2Bridge, { false }, listOf(availBoom))
        try {
            availHub.list(includeL2 = false)
        } catch (e: Throwable) {
            violations.add(
                "ActuatorHub.list leaks uncaught actuator.available() exception",
                "${e.javaClass.simpleName}: ${e.message}"
            )
        }

        val dupHub = ActuatorHub(
            SignalBus(8), WorldHub(), DisabledL2Bridge, { false },
            listOf(object : Actuator {
                override val id: String = DisabledL2Bridge.id
                override val tier: CapabilityTier = CapabilityTier.L2_BRIDGE
                override val title: String = "duplicate l2"
                override fun available(): Boolean = true
                override suspend fun execute(command: ActionCommand): ActuatorResult = ActuatorResult.Done("dup")
            })
        )
        val dupInfos = dupHub.list(includeL2 = true)
        val dupIds = dupInfos.groupBy { it.id }.filterValues { it.size > 1 }.keys
        if (dupIds.isNotEmpty()) {
            violations.add(
                "ActuatorHub.list(includeL2=true) returns duplicate actuator ids",
                "duplicateIds=$dupIds ids=${dupInfos.map { it.id }}"
            )
        }

        val targets = listOf(
            "test.echo", "test.boom", "world:adapter", "world:adapter-boom", "world:", "world:missing",
            "l2.ok", "l2.throw", "l2.empty", "l2.cancel", "missing", "", "../world:x", "\u0000target", "目标😀", "t".repeat(512)
        )
        for (round in 0 until 300) {
            var target = targets[rng.nextInt(targets.size)]
            if (rng.nextInt(4) == 0) target += "#$round"
            val verb = if (rng.nextInt(3) == 0) listOf("", "SET", "say", "\u0000", "עברית", "😀", "v".repeat(256))[rng.nextInt(7)]
            else "v$round"
            val args = buildMap {
                if (rng.nextInt(3) != 0) put("nodeId", randomToken(rng, 0, 4))
                if (rng.nextInt(4) == 0) put("../path", randomToken(rng, 0, 4))
                if (rng.nextInt(4) == 0) put("\u0000key", randomToken(rng, 0, 4))
                if (rng.nextInt(5) == 0) put("fraction", "NaN")
            }
            if (target.startsWith("l2.")) l2EnabledFlag = rng.nextInt(5) != 0
            lastAction = null
            val command = ActionCommand(target = target, verb = verb, args = args)

            var result: ActuatorResult? = null
            var expectedCancel = false
            try {
                result = hub.dispatch(command)
            } catch (e: CancellationException) {
                if (target == "l2.cancel" && l2EnabledFlag) expectedCancel = true
                else violations.add("ActuatorHub.dispatch leaked CancellationException", "round=$round target=$target err=${e.message}")
            } catch (e: Throwable) {
                violations.add(
                    "ActuatorHub.dispatch leaked uncaught exception",
                    "round=$round target=${command.target.take(40)} verb=${command.verb.take(20)} ${e.javaClass.simpleName}: ${e.message}"
                )
            }

            if (expectedCancel) continue
            val res = result ?: continue

            when {
                command.target.startsWith("world:") -> {
                    val adapterId = command.target.removePrefix("world:")
                    val expectedClass = when (adapterId) {
                        "adapter" -> ActuatorResult.Done::class
                        "adapter-boom" -> ActuatorResult.Failed::class
                        else -> ActuatorResult.Unavailable::class
                    }
                    if (res::class != expectedClass) {
                        violations.add(
                            "ActuatorHub world routing returned wrong result type",
                            "round=$round target=${command.target} result=$res expected=$expectedClass"
                        )
                    }
                    if (adapterId == "adapter") {
                        val action = lastAction
                        if (action == null || action.nodeId != args["nodeId"].orEmpty() || action.verb != command.verb || action.params != args) {
                            violations.add(
                                "ActuatorHub world dispatch mapping mismatch",
                                "round=$round action=$action args=$args verb=${command.verb}"
                            )
                        }
                    }
                }
                command.target.startsWith("l2.") -> {
                    if (!l2EnabledFlag) {
                        if (res !is ActuatorResult.Unavailable) {
                            violations.add("ActuatorHub disabled L2 returned non-Unavailable", "round=$round target=$target result=$res")
                        }
                    } else {
                        val expected = when (command.target) {
                            "l2.throw" -> ActuatorResult.Failed("l2 execute boom")
                            "l2.empty" -> ActuatorResult.Failed("L2 扩展执行异常")
                            else -> ActuatorResult.Done("l2:${command.verb}")
                        }
                        if (res != expected) {
                            violations.add(
                                "ActuatorHub enabled L2 returned unexpected result",
                                "round=$round target=$target result=$res expected=$expected"
                            )
                        }
                    }
                }
                command.target == "test.echo" -> {
                    if (res !is ActuatorResult.Done || res.message != "echo:${command.verb}:${command.args.size}") {
                        violations.add("ActuatorHub echo actuator result mismatch", "round=$round result=$res")
                    }
                }
                command.target == "test.boom" -> {
                    if (res !is ActuatorResult.Failed) {
                        violations.add("ActuatorHub failing actuator did not map to Failed", "round=$round result=$res")
                    }
                }
                else -> {
                    if (res !is ActuatorResult.Unavailable) {
                        violations.add("ActuatorHub missing target did not map to Unavailable", "round=$round target=${command.target.take(40)} result=$res")
                    }
                }
            }

            val published = bus.latestFor(Topics.ACT_RESULT)
            if (published == null ||
                published.tags["target"] != command.target ||
                published.tags["verb"] != command.verb ||
                published.tags["status"] != statusOf(res) ||
                published.tags["detail"] != detailOf(res)
            ) {
                violations.add(
                    "ActuatorHub.dispatch did not publish matching ACT_RESULT",
                    "round=$round target=${command.target.take(40)} result=$res published=$published"
                )
            }
        }

        var propagated = false
        var swallowed: ActuatorResult? = null
        try {
            swallowed = hub.dispatch(ActionCommand("test.cancel", "go"))
        } catch (e: CancellationException) {
            propagated = true
        }
        if (!propagated) {
            violations.add(
                "ActuatorHub.dispatch swallows CancellationException from registered actuator",
                "returned=$swallowed"
            )
        }

        violations.assertEmpty()
    }

    @Test
    fun fuzzComfortActuatorAndChannel_nanBounds() = runTest {
        val rng = Random(0x54A20404)
        val violations = Violations()

        val verbs = listOf("dim", "warm", "reset", "DIM", "Warm", "", "\u0000", "dim ", "עברית", "😀")
        repeat(300) { round ->
            val channel = ComfortChannel()
            val verb = if (rng.nextInt(3) == 0) verbs[rng.nextInt(verbs.size)] else verbs[rng.nextInt(3)]
            val level = mutateLevel(rng)
            val args = if (rng.nextInt(10) == 0) emptyMap() else mapOf("level" to level)
            val actuator = ComfortActuator(channel)
            try {
                val result = actuator.execute(ActionCommand("l1.comfort", verb, args))
                val state = channel.state.value
                if (state.dim.isNaN() || state.dim < 0f || state.dim > 0.7f) {
                    violations.add(
                        "ComfortChannel dim invariant broken after execute",
                        "round=$round verb=$verb level=${level.take(40)} result=$result dim=${state.dim}"
                    )
                }
                if (state.warmth.isNaN() || state.warmth < 0f || state.warmth > 0.6f) {
                    violations.add(
                        "ComfortChannel warmth invariant broken after execute",
                        "round=$round verb=$verb level=${level.take(40)} result=$result warmth=${state.warmth}"
                    )
                }
                if (result is ActuatorResult.Done && result.message.contains("NaN")) {
                    violations.add("ComfortActuator Done message contains NaN", "round=$round level=${level.take(40)} result=$result")
                }
            } catch (e: Throwable) {
                violations.add(
                    "ComfortActuator.execute threw uncaught exception",
                    "round=$round verb=$verb level=${level.take(40)} ${e.javaClass.simpleName}: ${e.message}"
                )
                val state = channel.state.value
                if (state.dim.isNaN() || state.warmth.isNaN()) {
                    violations.add(
                        "ComfortActuator leaves channel state as NaN after throwing",
                        "round=$round verb=$verb level=${level.take(40)} state=$state"
                    )
                }
            }
        }

        val direct = ComfortChannel()
        repeat(300) { round ->
            val dim = randomFloat(rng)
            val warmth = randomFloat(rng)
            try {
                direct.setDim(dim)
                direct.setWarmth(warmth)
                val state = direct.state.value
                if (state.dim.isNaN() || state.dim < 0f || state.dim > 0.7f) {
                    violations.add(
                        "ComfortChannel.setDim accepts NaN/out-of-range value",
                        "round=$round input=$dim stored=${state.dim}"
                    )
                }
                if (state.warmth.isNaN() || state.warmth < 0f || state.warmth > 0.6f) {
                    violations.add(
                        "ComfortChannel.setWarmth accepts NaN/out-of-range value",
                        "round=$round input=$warmth stored=${state.warmth}"
                    )
                }
            } catch (e: Throwable) {
                violations.add("ComfortChannel.setDim/setWarmth threw", "round=$round dim=$dim warmth=$warmth ${e.javaClass.simpleName}: ${e.message}")
            }
        }

        try {
            val channel = ComfortChannel()
            channel.setDim(0.2f)
            channel.setWarmth(0.2f)
            val before = channel.state.value
            val method = ComfortChannel::class.java.declaredMethods.firstOrNull { candidate ->
                (candidate.name == "replaceIfUnchanged" || candidate.name.startsWith("replaceIfUnchanged$")) &&
                    candidate.parameterTypes.size == 2 &&
                    candidate.parameterTypes[0] == ComfortState::class.java &&
                    candidate.parameterTypes[1] == ComfortState::class.java
            } ?: error("ComfortChannel.replaceIfUnchanged not found")
            method.isAccessible = true
            val after = ComfortState(dim = 9f, warmth = -4f)
            val swapped = method.invoke(channel, before, after) as Boolean
            if (swapped) {
                val state = channel.state.value
                if (state.dim !in 0f..0.7f || state.warmth !in 0f..0.6f) {
                    violations.add(
                        "ComfortChannel.replaceIfUnchanged bypasses bounds clamping",
                        "installed=$state"
                    )
                }
            }
        } catch (e: Throwable) {
            violations.add("ComfortChannel.replaceIfUnchanged reflection failed", "${e.javaClass.simpleName}: ${e.message}")
        }
        violations.assertEmpty()
    }

    @Test
    fun fuzzReflexRule_compareOpsAndCooldownArithmetic() = runTest {
        val rng = Random(0x54A20405)
        val violations = Violations()

        val doublePool = doubleArrayOf(
            Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
            Double.MAX_VALUE, -Double.MAX_VALUE, Double.MIN_VALUE, -0.0, 0.0, 1.0, -1.0, 1e-6, 1e-7
        )
        repeat(300) {
            val op = CompareOp.values()[rng.nextInt(CompareOp.values().size)]
            val a = if (rng.nextBoolean()) doublePool[rng.nextInt(doublePool.size)] else rng.nextDouble(-1000.0, 1000.0)
            val b = if (rng.nextBoolean()) doublePool[rng.nextInt(doublePool.size)] else rng.nextDouble(-1000.0, 1000.0)
            val actual = try {
                op.test(a, b)
            } catch (e: Throwable) {
                violations.add("CompareOp.test threw", "op=$op a=$a b=$b ${e.javaClass.simpleName}: ${e.message}")
                false
            }
            if (op == CompareOp.EQ && !a.isNaN() && a == b && !actual) {
                violations.add("CompareOp.EQ not reflexive for equal non-NaN values", "a=$a b=$b")
            }
            if (!a.isNaN() && !b.isNaN()) {
                if (CompareOp.GT.test(a, b) != CompareOp.LT.test(b, a)) {
                    violations.add("CompareOp GT/LT anti-symmetry broken", "a=$a b=$b")
                }
                if (CompareOp.GE.test(a, b) != CompareOp.LE.test(b, a)) {
                    violations.add("CompareOp GE/LE duality broken", "a=$a b=$b")
                }
                if (CompareOp.GT.test(a, b) && CompareOp.LT.test(a, b)) {
                    violations.add("CompareOp GT and LT both true", "a=$a b=$b")
                }
                if (CompareOp.GE.test(a, b) != !CompareOp.LT.test(a, b)) {
                    violations.add("CompareOp GE != !LT", "a=$a b=$b")
                }
            }
        }
        if (!CompareOp.EQ.test(Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY)) {
            violations.add("CompareOp.EQ +Infinity/+Infinity returned false", "abs(Inf-Inf) is NaN")
        }
        if (!CompareOp.EQ.test(Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            violations.add("CompareOp.EQ -Infinity/-Infinity returned false", "abs(-Inf - -Inf) is NaN")
        }

        val dir = Files.createTempDirectory("sunaro_fuzz_t04_reflex").toFile()
        var engine: ReflexEngine? = null
        try {
            val store = JsonStore(dir)
            val bus = SignalBus(128)
            val book = RuleBook(store)
            val rule = ReflexRule(
                id = "cooldown.rule",
                title = "cooldown",
                topic = Topics.HW_SENSOR,
                condition = RuleCondition(key = "v", op = CompareOp.GE, threshold = 0.0),
                actions = listOf(ActionCommand(target = "test.counter", verb = "hit")),
                cooldownMs = 1000L
            )
            book.seedIfEmpty(listOf(rule))
            var hits = 0
            val counter = object : Actuator {
                override val id: String = "test.counter"
                override val tier: CapabilityTier = CapabilityTier.L1_STANDARD
                override val title: String = "counter"
                override fun available(): Boolean = true
                override suspend fun execute(command: ActionCommand): ActuatorResult {
                    hits++
                    return ActuatorResult.Done("hit-$hits")
                }
            }
            val hub = ActuatorHub(bus, WorldHub(), DisabledL2Bridge, { false }, listOf(counter))
            val tuner = AdaptiveTuner(store, bus)
            val eng = ReflexEngine(bus, book, tuner, hub)
            engine = eng
            eng.start(this)
            runCurrent()

            var prevMatched = false
            var lastFire: Long? = null
            var expected = 0
            var at = 1_000L
            val valuePool = doubleArrayOf(
                Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
                -1.0, 0.0, 1.0, Double.MIN_VALUE, Double.MAX_VALUE, -0.0
            )
            for (round in 0 until 250) {
                val signal = if (rng.nextInt(10) == 0) {
                    Signal(topic = Topics.HW_SENSOR, values = emptyMap(), at = at)
                } else {
                    val value = if (rng.nextInt(2) == 0) valuePool[rng.nextInt(valuePool.size)]
                    else rng.nextDouble(-2.0, 3.0)
                    Signal(topic = Topics.HW_SENSOR, values = mapOf("v" to value), at = at)
                }
                val value = signal.values["v"]
                val matched = value != null && CompareOp.GE.test(value, 0.0)
                val wasMatched = prevMatched
                prevMatched = matched
                if (matched && !wasMatched) {
                    val cooldownOk = lastFire == null ||
                        BigInteger.valueOf(at).subtract(BigInteger.valueOf(lastFire!!)) >= BigInteger.valueOf(1000L)
                    if (cooldownOk) {
                        expected++
                        lastFire = at
                    }
                }
                bus.emit(signal)
                runCurrent()
                if (hits != expected || eng.fireCount.value != expected) {
                    violations.add(
                        "ReflexEngine edge/cooldown state machine mismatch",
                        "round=$round at=$at value=$value expected=$expected hits=$hits fireCount=${eng.fireCount.value}"
                    )
                    break
                }
                at += rng.nextLong(0L, 900L)
            }
            eng.stop()
            runCurrent()
            engine = null
        } finally {
            engine?.stop()
            dir.deleteRecursively()
        }

        val dir2 = Files.createTempDirectory("sunaro_fuzz_t04_reflex_overflow").toFile()
        var engine2: ReflexEngine? = null
        try {
            val store = JsonStore(dir2)
            val bus = SignalBus(64)
            val book = RuleBook(store)
            val rule = ReflexRule(
                id = "overflow.rule",
                title = "overflow",
                topic = Topics.HW_SENSOR,
                condition = RuleCondition(key = "v", op = CompareOp.GE, threshold = 0.0),
                actions = listOf(ActionCommand(target = "test.counter", verb = "hit")),
                cooldownMs = 1000L
            )
            book.seedIfEmpty(listOf(rule))
            var hits = 0
            val counter = object : Actuator {
                override val id: String = "test.counter"
                override val tier: CapabilityTier = CapabilityTier.L1_STANDARD
                override val title: String = "counter"
                override fun available(): Boolean = true
                override suspend fun execute(command: ActionCommand): ActuatorResult {
                    hits++
                    return ActuatorResult.Done("hit-$hits")
                }
            }
            val hub = ActuatorHub(bus, WorldHub(), DisabledL2Bridge, { false }, listOf(counter))
            val tuner = AdaptiveTuner(store, bus)
            val eng = ReflexEngine(bus, book, tuner, hub)
            engine2 = eng
            eng.start(this)
            runCurrent()
            val seq = listOf(
                Signal(topic = Topics.HW_SENSOR, values = mapOf("v" to 1.0), at = Long.MIN_VALUE),
                Signal(topic = Topics.HW_SENSOR, values = mapOf("v" to -1.0), at = Long.MIN_VALUE + 1L),
                Signal(topic = Topics.HW_SENSOR, values = mapOf("v" to 1.0), at = Long.MAX_VALUE)
            )
            var prevMatched = false
            var lastFire: Long? = null
            var expected = 0
            for ((idx, signal) in seq.withIndex()) {
                val matched = CompareOp.GE.test(signal.values["v"]!!, 0.0)
                val wasMatched = prevMatched
                prevMatched = matched
                if (matched && !wasMatched) {
                    val cooldownOk = lastFire == null ||
                        BigInteger.valueOf(signal.at).subtract(BigInteger.valueOf(lastFire!!)) >= BigInteger.valueOf(1000L)
                    if (cooldownOk) {
                        expected++
                        lastFire = signal.at
                    }
                }
                bus.emit(signal)
                runCurrent()
                if (hits != expected || eng.fireCount.value != expected) {
                    violations.add(
                        "ReflexEngine cooldown subtraction overflows on extreme timestamps",
                        "step=$idx at=${signal.at} expected=$expected hits=$hits fireCount=${eng.fireCount.value}"
                    )
                    break
                }
            }
            eng.stop()
            runCurrent()
            engine2 = null
        } finally {
            engine2?.stop()
            dir2.deleteRecursively()
        }
        violations.assertEmpty()
    }

    @Test
    fun fuzzReflexEngine_discreteTagsAndRuleIdentity() = runTest {
        val rng = Random(0x54A20406)
        val violations = Violations()

        val dir = Files.createTempDirectory("sunaro_fuzz_t04_nfc").toFile()
        var engine: ReflexEngine? = null
        try {
            val store = JsonStore(dir)
            val bus = SignalBus(128)
            val book = RuleBook(store)
            val ruleA = ReflexRule(
                id = "nfc.one",
                title = "one",
                topic = Topics.WORLD_NFC_TAG,
                condition = RuleCondition(
                    key = "", op = CompareOp.EQ, threshold = 1.0,
                    requireTag = mapOf("tagId" to "desk")
                ),
                actions = listOf(ActionCommand(target = "test.nfcA", verb = "hit")),
                cooldownMs = 0L
            )
            val ruleB = ReflexRule(
                id = "nfc.two",
                title = "two",
                topic = Topics.WORLD_NFC_TAG,
                condition = RuleCondition(
                    key = "", op = CompareOp.EQ, threshold = 1.0,
                    requireTag = mapOf("tagId" to "desk", "zone" to "office")
                ),
                actions = listOf(ActionCommand(target = "test.nfcB", verb = "hit")),
                cooldownMs = 0L
            )
            book.seedIfEmpty(listOf(ruleA, ruleB))
            var hitsA = 0
            var hitsB = 0
            val actA = object : Actuator {
                override val id: String = "test.nfcA"
                override val tier: CapabilityTier = CapabilityTier.L1_STANDARD
                override val title: String = "A"
                override fun available(): Boolean = true
                override suspend fun execute(command: ActionCommand): ActuatorResult {
                    hitsA++
                    return ActuatorResult.Done("A")
                }
            }
            val actB = object : Actuator {
                override val id: String = "test.nfcB"
                override val tier: CapabilityTier = CapabilityTier.L1_STANDARD
                override val title: String = "B"
                override fun available(): Boolean = true
                override suspend fun execute(command: ActionCommand): ActuatorResult {
                    hitsB++
                    return ActuatorResult.Done("B")
                }
            }
            val hub = ActuatorHub(bus, WorldHub(), DisabledL2Bridge, { false }, listOf(actA, actB))
            val tuner = AdaptiveTuner(store, bus)
            val eng = ReflexEngine(bus, book, tuner, hub)
            engine = eng
            eng.start(this)
            runCurrent()

            var expectedA = 0
            var expectedB = 0
            var clock = 0L
            val weirdValues = listOf("desk", "office", "Desk", "", " ", "\u0000", "桌面😀", "x".repeat(2048), "\uD800", "\u202Eabc")
            for (round in 0 until 250) {
                val topic = when (rng.nextInt(6)) {
                    0, 1, 2, 3 -> Topics.WORLD_NFC_TAG
                    4 -> "world.nfc2"
                    else -> ""
                }
                val tags = LinkedHashMap<String, String>()
                if (rng.nextInt(10) != 0) {
                    tags["tagId"] = if (rng.nextInt(3) == 0) "desk" else weirdValues[rng.nextInt(weirdValues.size)]
                }
                if (rng.nextInt(2) == 0) {
                    tags["zone"] = if (rng.nextInt(3) == 0) "office" else weirdValues[rng.nextInt(weirdValues.size)]
                }
                if (rng.nextInt(5) == 0) tags[randomToken(rng, 0, 3)] = randomToken(rng, 0, 3)
                clock += rng.nextLong(0L, 100L)
                val signal = Signal(topic = topic, tags = tags, at = clock)
                val matchA = topic == Topics.WORLD_NFC_TAG && tags["tagId"] == "desk"
                val matchB = topic == Topics.WORLD_NFC_TAG && tags["tagId"] == "desk" && tags["zone"] == "office"
                if (matchA) expectedA++
                if (matchB) expectedB++
                bus.emit(signal)
                runCurrent()
                if (hitsA != expectedA || hitsB != expectedB) {
                    violations.add(
                        "ReflexEngine discrete tag-only rule matching mismatch",
                        "round=$round topic='$topic' tags=$tags expected=($expectedA,$expectedB) hits=($hitsA,$hitsB)"
                    )
                    break
                }
            }
            eng.stop()
            runCurrent()
            engine = null
        } finally {
            engine?.stop()
            dir.deleteRecursively()
        }

        val dirDup = Files.createTempDirectory("sunaro_fuzz_t04_dup_rule").toFile()
        var engineDup: ReflexEngine? = null
        try {
            val store = JsonStore(dirDup)
            val bus = SignalBus(64)
            val book = RuleBook(store)
            val base = ReflexRule(
                id = "dup.id",
                title = "a",
                topic = Topics.HW_SENSOR,
                condition = RuleCondition(key = "v", op = CompareOp.GE, threshold = 0.0),
                actions = listOf(ActionCommand(target = "test.dupA", verb = "hit")),
                cooldownMs = 1000L
            )
            val second = base.copy(title = "b", actions = listOf(ActionCommand(target = "test.dupB", verb = "hit")))
            book.seedIfEmpty(listOf(base, second))
            val active = book.activeRules()
            if (active.size >= 2) {
                var dupA = 0
                var dupB = 0
                val actA = object : Actuator {
                    override val id: String = "test.dupA"
                    override val tier: CapabilityTier = CapabilityTier.L1_STANDARD
                    override val title: String = "A"
                    override fun available(): Boolean = true
                    override suspend fun execute(command: ActionCommand): ActuatorResult {
                        dupA++
                        return ActuatorResult.Done("A")
                    }
                }
                val actB = object : Actuator {
                    override val id: String = "test.dupB"
                    override val tier: CapabilityTier = CapabilityTier.L1_STANDARD
                    override val title: String = "B"
                    override fun available(): Boolean = true
                    override suspend fun execute(command: ActionCommand): ActuatorResult {
                        dupB++
                        return ActuatorResult.Done("B")
                    }
                }
                val hub = ActuatorHub(bus, WorldHub(), DisabledL2Bridge, { false }, listOf(actA, actB))
                val tuner = AdaptiveTuner(store, bus)
                val eng = ReflexEngine(bus, book, tuner, hub)
                engineDup = eng
                eng.start(this)
                runCurrent()
                bus.emit(Signal(topic = Topics.HW_SENSOR, values = mapOf("v" to 1.0), at = 1000L))
                runCurrent()
                if (dupA != 1 || dupB != 1) {
                    violations.add(
                        "ReflexEngine keys edge/cooldown state by rule.id only; duplicate ids cross-suppress rules",
                        "active=${active.size} dupA=$dupA dupB=$dupB"
                    )
                }
                eng.stop()
                runCurrent()
                engineDup = null
            }
        } finally {
            engineDup?.stop()
            dirDup.deleteRecursively()
        }
        violations.assertEmpty()
    }

    @Test
    fun fuzzPluginRegistry_lifecycleAndFaultIsolation() = runTest {
        val rng = Random(0x54A20407)
        val violations = Violations()
        val ctx = allocatePluginContext()

        repeat(250) { round ->
            val count = rng.nextInt(0, 6)
            val specs = List(count) { idx ->
                PluginSpec(
                    defaultBehavior = rng.nextInt(5),
                    startBehavior = rng.nextInt(5),
                    stopBehavior = rng.nextInt(3),
                    descriptor = PluginDescriptor(
                        id = "p.$round.$idx",
                        title = randomToken(rng, 0, 3),
                        summary = randomToken(rng, 0, 3),
                        tier = if (rng.nextBoolean()) CapabilityTier.L1_STANDARD else CapabilityTier.L2_BRIDGE,
                        category = PluginCategory.values()[rng.nextInt(PluginCategory.values().size)]
                    )
                )
            }
            val plugins = specs.map { spec ->
                object : SunaroPlugin {
                    override val descriptor: PluginDescriptor = spec.descriptor
                    override fun defaultRules(): List<ReflexRule> = when (spec.defaultBehavior) {
                        0 -> throw IllegalStateException("default rules boom")
                        1 -> throw AssertionError("default rules fatal")
                        2 -> emptyList()
                        else -> listOf(sampleRule("r.$round.${spec.descriptor.id}"))
                    }
                    override suspend fun start(ctx: PluginContext) {
                        when (spec.startBehavior) {
                            1 -> throw IllegalStateException("start failed")
                            2 -> throw IllegalStateException()
                            3 -> throw RuntimeException("boom-${spec.descriptor.id}")
                            else -> Unit
                        }
                    }
                    override fun stop() {
                        if (spec.stopBehavior == 1) throw IllegalStateException("stop failed")
                    }
                }
            }
            val registry = PluginRegistry(plugins)
            val initial = registry.statuses.value
            if (initial.size != plugins.size || initial.any { it.running || it.error != null } ||
                initial.map { it.descriptor } != plugins.map { it.descriptor }
            ) {
                violations.add("PluginRegistry initial status mismatch", "round=$round initial=$initial")
            }

            val collected = try {
                registry.collectDefaultRules()
            } catch (e: Throwable) {
                violations.add(
                    "PluginRegistry.collectDefaultRules leaked plugin exception",
                    "round=$round ${e.javaClass.simpleName}: ${e.message}"
                )
                emptyList()
            }
            val expectedRuleIds = specs.filter { it.defaultBehavior >= 3 }
                .map { "r.$round.${it.descriptor.id}" }
            if (collected.map { it.id } != expectedRuleIds) {
                violations.add(
                    "PluginRegistry.collectDefaultRules flatten/isolation mismatch",
                    "round=$round actual=${collected.map { it.id }} expected=$expectedRuleIds"
                )
            }

            registry.startAll(ctx)
            val afterStart = registry.statuses.value
            val expectedStart = specs.map { spec ->
                val ok = spec.startBehavior == 0 || spec.startBehavior == 4
                val error = when (spec.startBehavior) {
                    0, 4 -> null
                    2 -> "启动失败"
                    else -> if (spec.startBehavior == 1) "start failed" else "boom-${spec.descriptor.id}"
                }
                Triple(spec.descriptor, ok, error)
            }
            if (afterStart.size != expectedStart.size) {
                violations.add("PluginRegistry startAll status size mismatch", "round=$round size=${afterStart.size} expected=${expectedStart.size}")
            } else {
                afterStart.zip(expectedStart).forEachIndexed { idx, (status, expected) ->
                    if (status.descriptor != expected.first || status.running != expected.second || status.error != expected.third) {
                        violations.add(
                            "PluginRegistry startAll status mismatch",
                            "round=$round idx=$idx actual=$status expected=$expected"
                        )
                    }
                }
            }

            registry.stopAll()
            val afterStop = registry.statuses.value
            if (afterStop.size != plugins.size || afterStop.any { it.running || it.error != null } ||
                afterStop.map { it.descriptor } != plugins.map { it.descriptor }
            ) {
                violations.add("PluginRegistry stopAll status mismatch", "round=$round afterStop=$afterStop")
            }
        }

        val order = mutableListOf<String>()
        val healthy = object : SunaroPlugin {
            override val descriptor = PluginDescriptor("cancel.p1", "p1", "s", CapabilityTier.L1_STANDARD, PluginCategory.HARDWARE)
            override suspend fun start(ctx: PluginContext) { order.add("p1.start") }
            override fun stop() { order.add("p1.stop") }
        }
        val cancelling = object : SunaroPlugin {
            override val descriptor = PluginDescriptor("cancel.p2", "p2", "s", CapabilityTier.L1_STANDARD, PluginCategory.HARDWARE)
            override suspend fun start(ctx: PluginContext) {
                order.add("p2.start")
                throw CancellationException("cancelled")
            }
            override fun stop() { order.add("p2.stop") }
        }
        val later = object : SunaroPlugin {
            override val descriptor = PluginDescriptor("cancel.p3", "p3", "s", CapabilityTier.L1_STANDARD, PluginCategory.HARDWARE)
            override suspend fun start(ctx: PluginContext) { order.add("p3.start") }
            override fun stop() { order.add("p3.stop") }
        }
        val regCancel = PluginRegistry(listOf(healthy, cancelling, later))
        var propagated = false
        try {
            regCancel.startAll(ctx)
        } catch (e: CancellationException) {
            propagated = true
        } catch (e: Throwable) {
            violations.add("PluginRegistry.startAll cancellation produced wrong exception", "${e.javaClass.simpleName}: ${e.message}")
        }
        if (!propagated) {
            violations.add("PluginRegistry.startAll did not propagate CancellationException", "order=$order statuses=${regCancel.statuses.value}")
        }
        val p1Status = regCancel.statuses.value.firstOrNull()
        if (order.contains("p1.start") && p1Status?.running != true) {
            violations.add(
                "PluginRegistry.startAll cancellation leaves already-started plugins with stale running=false statuses",
                "order=$order statuses=${regCancel.statuses.value.map { it.descriptor.id to it.running }}"
            )
        }
        if (order.contains("p3.start")) {
            violations.add("PluginRegistry.startAll continued starting plugins after cancellation", "order=$order")
        }
        violations.assertEmpty()
    }

    @Test
    fun fuzzPureUtilitiesNoticeAndSerialization() = runTest {
        val rng = Random(0x54A20408)
        val violations = Violations()

        val bus = SignalBus(128)
        val notice = NoticeActuator(bus)
        val verbs = listOf("say", "SAY", "Say", "say ", "say\u0000", "", "shout", "说", "\u202E")
        val texts = listOf(
            "", " ", "\t\n", "\u200B", "\u0000", "\u0000\u0001", "hello", "你好😀",
            "مرحبا", "\u202Eabc", "\uD800", "😀".repeat(100), "x".repeat(4096)
        )
        repeat(250) { round ->
            val verb = if (rng.nextInt(2) == 0) verbs[rng.nextInt(verbs.size)] else randomToken(rng, 0, 4)
            val text = if (rng.nextInt(2) == 0) texts[rng.nextInt(texts.size)] else randomToken(rng, 0, 20)
            val args = LinkedHashMap<String, String>()
            if (rng.nextInt(5) != 0) args["text"] = text
            if (rng.nextBoolean()) args["ruleId"] = randomToken(rng, 0, 3)
            if (rng.nextBoolean()) args["param"] = randomToken(rng, 0, 3)
            if (rng.nextInt(4) == 0) {
                val key = randomToken(rng, 0, 2)
                if (key != "text" && key != "ruleId" && key != "param") args[key] = randomToken(rng, 0, 3)
            }
            val command = ActionCommand("l1.notice", verb, args)
            try {
                val result = notice.execute(command)
                val actualText = args["text"].orEmpty()
                val expectedDone = verb.lowercase() == "say" && hasVisibleNoticeText(actualText)
                if (expectedDone) {
                    if (result !is ActuatorResult.Done || result.message != actualText) {
                        violations.add("NoticeActuator Done/result mismatch", "round=$round verb=$verb result=$result")
                    } else {
                        val signal = bus.latestFor(Topics.REFLEX_NOTICE)
                        if (signal == null || signal.tags["text"] != actualText ||
                            signal.tags.containsKey("ruleId") != args.containsKey("ruleId") ||
                            signal.tags["ruleId"] != args["ruleId"] ||
                            signal.tags.containsKey("param") != args.containsKey("param") ||
                            signal.tags["param"] != args["param"]
                        ) {
                            violations.add("NoticeActuator emitted wrong REFLEX_NOTICE tags", "round=$round args=$args signal=$signal")
                        }
                    }
                } else if (result !is ActuatorResult.Failed) {
                    violations.add("NoticeActuator expected Failed but returned $result", "round=$round verb=$verb args=$args")
                }
            } catch (e: Throwable) {
                violations.add("NoticeActuator.execute threw", "round=$round ${e.javaClass.simpleName}: ${e.message}")
            }
        }
        try {
            val invisible = "\u0000\u200B\u202E"
            val res = notice.execute(ActionCommand("l1.notice", "say", mapOf("text" to invisible)))
            if (res is ActuatorResult.Done) {
                violations.add("NoticeActuator accepts NUL/zero-width-only text as valid notice", "result=$res")
            }
        } catch (e: Throwable) {
            violations.add("NoticeActuator invisible text threw", "${e.javaClass.simpleName}: ${e.message}")
        }

        repeat(300) {
            val seconds = when (rng.nextInt(3)) {
                0 -> rng.nextInt()
                1 -> rng.nextInt(-1000, 100000)
                else -> -rng.nextInt(1, 100000)
            }
            val expected = when {
                seconds < 60 -> "$seconds 秒"
                seconds % 60 == 0 -> "${seconds / 60} 分钟"
                else -> "${seconds / 60} 分 ${seconds % 60} 秒"
            }
            val actual = try {
                CalendarAlarmActuator.formatDurationZh(seconds)
            } catch (e: Throwable) {
                violations.add("formatDurationZh threw", "seconds=$seconds ${e.javaClass.simpleName}: ${e.message}")
                ""
            }
            if (actual != expected) {
                violations.add("formatDurationZh mismatch", "seconds=$seconds actual='$actual' expected='$expected'")
            }
        }
        repeat(300) {
            val hour = rng.nextInt()
            val minute = rng.nextInt()
            try {
                val msg = CalendarAlarmActuator.alarmDoneMessage(hour, minute)
                if (!msg.startsWith("已打开闹钟设置 ")) {
                    violations.add("alarmDoneMessage prefix mismatch", "hour=$hour minute=$minute msg=$msg")
                }
            } catch (e: Throwable) {
                violations.add("alarmDoneMessage threw", "hour=$hour minute=$minute ${e.javaClass.simpleName}: ${e.message}")
            }
        }
        repeat(250) {
            val title = randomToken(rng, 0, 20)
            val actual = try {
                CalendarAlarmActuator.calendarDoneMessage(title)
            } catch (e: Throwable) {
                violations.add("calendarDoneMessage threw", "title=$title ${e.javaClass.simpleName}: ${e.message}")
                ""
            }
            val expected = "已打开日历草稿，请在日历中核对并保存，尚未保存：$title"
            if (actual != expected) {
                violations.add("calendarDoneMessage mismatch", "title=$title actual='$actual'")
            }
        }
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG"))
            val localized = CalendarAlarmActuator.alarmDoneMessage(8, 5)
            if (!localized.contains("08:05")) {
                violations.add(
                    "alarmDoneMessage uses default Locale for %02d:%02d formatting (locale-dependent digits)",
                    "ar-EG -> $localized"
                )
            }
        } finally {
            Locale.setDefault(originalLocale)
        }

        if (DisabledL2Bridge.id != "l2.bridge" || DisabledL2Bridge.enabled || DisabledL2Bridge.probe() ||
            DisabledL2Bridge.hasPermission() || DisabledL2Bridge.requestPermission() ||
            DisabledL2Bridge.statusSummary() != "未启用"
        ) {
            violations.add("DisabledL2Bridge contract mismatch", "id=${DisabledL2Bridge.id} summary=${DisabledL2Bridge.statusSummary()}")
        }
        val disabledResult = DisabledL2Bridge.execute(ActionCommand("l2.bridge", "ping"))
        if (disabledResult !is ActuatorResult.Unavailable) {
            violations.add("DisabledL2Bridge.execute did not return Unavailable", "result=$disabledResult")
        }

        repeat(250) { round ->
            val signal = Signal(
                topic = randomToken(rng, 0, 5),
                values = randomDoubleMap(rng),
                tags = randomStringMap(rng),
                at = rng.nextLong()
            )
            try {
                val json = CoreJson.encodeToString(Signal.serializer(), signal)
                val back = CoreJson.decodeFromString(Signal.serializer(), json)
                if (back != signal) {
                    violations.add("Signal JSON roundtrip mismatch", "round=$round json=${json.take(200)}")
                }
            } catch (e: Throwable) {
                violations.add(
                    "Signal finite JSON roundtrip threw",
                    "round=$round topic=${signal.topic.take(40)} ${e.javaClass.simpleName}: ${e.message}"
                )
            }
            val command = ActionCommand(
                target = randomToken(rng, 0, 4),
                verb = randomToken(rng, 0, 4),
                args = randomStringMap(rng)
            )
            try {
                val json = CoreJson.encodeToString(ActionCommand.serializer(), command)
                val back = CoreJson.decodeFromString(ActionCommand.serializer(), json)
                if (back != command) violations.add("ActionCommand JSON roundtrip mismatch", "round=$round json=${json.take(200)}")
            } catch (e: Throwable) {
                violations.add(
                    "ActionCommand finite JSON roundtrip threw",
                    "round=$round ${e.javaClass.simpleName}: ${e.message}"
                )
            }
            if (round % 2 == 0) {
                val rule = ReflexRule(
                    id = randomToken(rng, 0, 4),
                    title = randomToken(rng, 0, 6),
                    topic = randomToken(rng, 0, 4),
                    condition = RuleCondition(
                        key = randomToken(rng, 0, 4),
                        op = CompareOp.values()[rng.nextInt(CompareOp.values().size)],
                        threshold = randomFiniteDouble(rng),
                        tunedParam = if (rng.nextBoolean()) randomToken(rng, 0, 3) else null,
                        requireTag = randomStringMap(rng)
                    ),
                    actions = listOf(command),
                    cooldownMs = rng.nextLong(0L, 1_000_000L),
                    state = RuleState.values()[rng.nextInt(RuleState.values().size)],
                    origin = RuleOrigin.values()[rng.nextInt(RuleOrigin.values().size)]
                )
                try {
                    val json = CoreJson.encodeToString(ReflexRule.serializer(), rule)
                    val back = CoreJson.decodeFromString(ReflexRule.serializer(), json)
                    if (back != rule) violations.add("ReflexRule JSON roundtrip mismatch", "round=$round json=${json.take(200)}")
                } catch (e: Throwable) {
                    violations.add(
                        "ReflexRule finite JSON roundtrip threw",
                        "round=$round ${e.javaClass.simpleName}: ${e.message}"
                    )
                }
            }
        }

        for (value in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            val signal = Signal(topic = "nonfinite", values = mapOf("v" to value))
            try {
                val json = CoreJson.encodeToString(Signal.serializer(), signal)
                val back = CoreJson.decodeFromString(Signal.serializer(), json)
                if (back.values["v"]?.isNaN() != value.isNaN()) {
                    violations.add("Signal non-finite JSON roundtrip mismatch", "value=$value json=$json")
                }
            } catch (e: Throwable) {
                violations.add(
                    "CoreJson cannot encode @Serializable Signal with non-finite Double value",
                    "value=$value ${e.javaClass.simpleName}: ${e.message}"
                )
            }
        }
        val infRule = sampleRule("inf").copy(
            condition = RuleCondition(key = "v", op = CompareOp.GT, threshold = Double.POSITIVE_INFINITY)
        )
        try {
            CoreJson.encodeToString(ReflexRule.serializer(), infRule)
        } catch (e: Throwable) {
            violations.add(
                "CoreJson cannot encode @Serializable ReflexRule with non-finite threshold",
                "threshold=Infinity ${e.javaClass.simpleName}: ${e.message}"
            )
        }

        violations.assertEmpty()
    }
}
