// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.actuator.ActuatorHub
import io.sunaro.app.core.actuator.ActuatorResult
import io.sunaro.app.core.actuator.ComfortChannel
import io.sunaro.app.core.actuator.DisabledL2Bridge
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.evolution.AdaptiveTuner
import io.sunaro.app.core.evolution.HabitLogStore
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.world.HOME_CONNECTION
import io.sunaro.app.core.world.MqttConfig
import io.sunaro.app.core.world.NodeKind
import io.sunaro.app.core.world.PhysicalNode
import io.sunaro.app.core.world.ProtocolSave
import io.sunaro.app.core.world.UnifiedControlDispatcher
import io.sunaro.app.core.world.WebhookConfig
import io.sunaro.app.core.world.WebhookNodeSpec
import io.sunaro.app.core.world.WorldAction
import io.sunaro.app.core.world.WorldAdapter
import io.sunaro.app.core.world.WorldConfigRepository
import io.sunaro.app.core.world.WorldHub
import io.sunaro.app.core.world.WorldProtocol
import io.sunaro.app.core.world.checkConnection
import io.sunaro.app.core.world.eligibleLocalDevice
import io.sunaro.app.core.world.localDeviceCommand
import io.sunaro.app.core.world.localDevicePlan
import io.sunaro.app.core.world.reportedLightResult
import io.sunaro.app.core.world.sameEndpoint
import io.sunaro.app.core.world.secureHook
import io.sunaro.app.core.world.validHookToken
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.file.Files
import kotlin.random.Random

/**
 * Cycle 1 / C2Early_T41_CoreWorld_2_ReDoS_
 *
 * Focused adversarial fuzzing for:
 * - catastrophic/quadratic regex backtracking (ReDoS)
 * - extreme repeated strings
 * - Unicode surrogate pairs and lone surrogates
 * - RTL bidi controls, Unicode FORMAT and supplementary FORMAT code points
 * - NUL / C0 / C1 control boundaries and line/paragraph separators
 *
 * Only pure-JVM APIs from the six core/world target files are exercised.
 * Every loop is deterministic with Random(0x01D00 + idx), 300..450 rounds.
 */
class Fuzz_C2Early_T41_CoreWorld_2_ReDoS__Test {

    private class C2W41Adapter(
        override val id: String,
        override val protocol: WorldProtocol,
        var items: List<PhysicalNode> = emptyList()
    ) : WorldAdapter {
        val calls = mutableListOf<WorldAction>()
        override suspend fun discover(): List<PhysicalNode> = items
        override suspend fun perform(action: WorldAction): ActuatorResult {
            calls += action
            return ActuatorResult.Done("ok")
        }
    }

    private fun c2w41Dispatcher(world: WorldHub): UnifiedControlDispatcher {
        val dir = Files.createTempDirectory("sunaro_fuzz_c2w41_ctrl_").toFile()
        dir.deleteOnExit()
        val store = JsonStore(dir)
        val bus = SignalBus()
        val actuators = ActuatorHub(bus, world, DisabledL2Bridge, { false }, emptyList())
        return UnifiedControlDispatcher(
            world,
            actuators,
            ComfortChannel(),
            AdaptiveTuner(store, bus),
            HabitLogStore(store, bus)
        ) { "resource-$it" }
    }

    private fun c2w41Pick(rnd: Random, atoms: List<String>, maxAtoms: Int): String {
        val count = rnd.nextInt(0, maxAtoms + 1)
        return buildString {
            repeat(count) { append(atoms[rnd.nextInt(atoms.size)]) }
        }
    }

    /** Code-point aware check: catches lone surrogates and supplementary FORMAT (e.g. U+E0001). */
    private fun c2w41HasUnsafeUnicode(value: String): Boolean {
        var offset = 0
        while (offset < value.length) {
            val code = value.codePointAt(offset)
            val type = Character.getType(code)
            if (Character.isISOControl(code) ||
                type == Character.FORMAT.toInt() ||
                type == Character.SURROGATE.toInt()
            ) return true
            offset += Character.charCount(code)
        }
        return false
    }

    private fun c2w41HasLineSeparator(value: String): Boolean =
        value.any { it == '\u2028' || it == '\u2029' }

    private fun c2w41Visible(value: String): String = buildString {
        for (ch in value) {
            when {
                ch == '\n' -> append("\\n")
                ch == '\r' -> append("\\r")
                ch == '\t' -> append("\\t")
                ch.code < 0x20 || ch.code in 0x7F..0x9F ||
                    ch.code in 0xD800..0xDFFF ||
                    Character.getType(ch.code) == Character.FORMAT.toInt() ||
                    ch == '\u2028' || ch == '\u2029' ->
                    append("\\u%04X".format(ch.code))
                else -> append(ch)
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 1) Extreme repetition & regex-backed gates in LocalDevicePlan / ProtocolCredentials / WorldModels
    // ---------------------------------------------------------------------------------------------
    @Test(timeout = 30_000L)
    fun fuzzRegexBacktrackingAndExtremeRepetition() {
        val rnd = Random(0x01D00)
        val tokens = listOf(
            "a", "Z", "0", "9", "_", ".", "-", " ", "灯", "台灯", "风扇", "开关", "门", "锁",
            "全屋", "所有", "door", "lock", "doorlock", "all", "group", "打开", "关闭", "请",
            "帮我", "把", "。", "！", "\u0000", "\u202E", "\uD800"
        )
        val seeds = listOf(
            "door".repeat(2048),
            "doorlock".repeat(2048),
            "a".repeat(4096),
            ".door".repeat(1024),
            "light." + "a".repeat(4096),
            "switch." + "a_".repeat(2048),
            "scene." + "a".repeat(4096),
            "所有".repeat(4096),
            "全屋".repeat(4096),
            "门".repeat(4096),
            "https://example.com/" + "a".repeat(4096),
            "broker" + ".".repeat(4096),
            "topic/" + "a".repeat(4096)
        )

        repeat(400) { i ->
            val seed = seeds[i % seeds.size]
            val tail = buildString {
                repeat(rnd.nextInt(0, 4)) {
                    append(if (rnd.nextBoolean()) tokens[rnd.nextInt(tokens.size)] else seed.take(24))
                }
            }
            val payload = seed + tail

            val nameLen = rnd.nextInt(1, 81)
            val nodeName = when (i % 5) {
                0 -> ("door".repeat(20) + "灯").take(nameLen)
                1 -> "全屋".repeat(40).take(nameLen)
                2 -> "a".repeat(nameLen - 1) + "灯"
                3 -> "台灯" + seed.take((nameLen - 2).coerceAtLeast(0))
                else -> payload.take(nameLen)
            }.take(80)
            val idText = when (i % 4) {
                0 -> "switch." + "a".repeat(rnd.nextInt(1, 240))
                1 -> "scene." + "a_".repeat(rnd.nextInt(1, 120))
                2 -> "fan." + "x".repeat(rnd.nextInt(1, 240))
                else -> ("switch." + payload).take(255)
            }.take(255)
            val protocol = when (i % 3) {
                0 -> WorldProtocol.HOME_ASSISTANT
                1 -> WorldProtocol.MQTT
                else -> WorldProtocol.WEBHOOK
            }
            val kind = when (protocol) {
                WorldProtocol.HOME_ASSISTANT -> if (i % 2 == 0) NodeKind.SWITCH else NodeKind.SCENE
                WorldProtocol.MQTT -> NodeKind.SWITCH
                else -> NodeKind.SCENE
            }
            val adapterId = when (protocol) {
                WorldProtocol.HOME_ASSISTANT -> "ha"
                WorldProtocol.MQTT -> "mqtt"
                else -> "webhook"
            }
            val node = PhysicalNode(
                id = idText,
                adapterId = adapterId,
                protocol = protocol,
                kind = kind,
                name = nodeName,
                state = mapOf("state" to if (i % 2 == 0) "on" else "off"),
                connection = 1L
            )
            val nodes = listOf(node)
            val command = when (i % 5) {
                0 -> "打开" + payload.take(300)
                1 -> "把" + payload.take(300) + "关闭"
                2 -> "打开" + "所有".repeat(rnd.nextInt(1, 200)) + "灯"
                3 -> "打开" + "客厅".repeat(rnd.nextInt(1, 200)) + "灯"
                else -> payload.take(400)
            }.take(1200)

            val planOutcome = runCatching { localDevicePlan(command, nodes) }
            assertTrue("localDevicePlan threw: ${planOutcome.exceptionOrNull()}", planOutcome.isSuccess)
            val eligibleOutcome = runCatching { node.eligibleLocalDevice(nodes) }
            assertTrue("eligibleLocalDevice threw: ${eligibleOutcome.exceptionOrNull()}", eligibleOutcome.isSuccess)
            if (eligibleOutcome.getOrThrow()) {
                assertTrue(node.name.isNotBlank() && node.name.length <= 80)
                assertTrue(node.id.isNotBlank() && node.id.length <= 255)
                assertTrue(node.kind == NodeKind.SWITCH || node.kind == NodeKind.SCENE)
            }

            // MQTT validation over long repeated host/topic/user inputs.
            val hostLen = rnd.nextInt(1, 512)
            val prefixLen = rnd.nextInt(1, 512)
            val host = when (i % 4) {
                0 -> "host" + ".".repeat(hostLen)
                1 -> "a".repeat(hostLen) + ".example"
                2 -> ("broker" + payload).take(hostLen)
                else -> payload.filter { it != ' ' && it != '\t' && it != '\n' }.take(hostLen).ifEmpty { "broker" }
            }
            val prefix = when (i % 4) {
                0 -> "/" + "sunaro/".repeat(rnd.nextInt(1, 100)) + "/"
                1 -> "topic" + "a".repeat(prefixLen)
                2 -> "sunaro" + payload.take(300)
                else -> ("/".repeat(rnd.nextInt(1, 50)) + "x").take(prefixLen).ifEmpty { "x" }
            }
            val cfg = MqttConfig(
                enabled = true,
                host = host,
                port = if (i % 17 == 0) 0 else 8883,
                useTls = i % 2 == 0,
                username = if (i % 3 == 0) "u" else "",
                topicPrefix = prefix
            )
            val hasPassword = i % 5 == 0
            val statusOutcome = runCatching { cfg.checkConnection(hasPassword) }
            assertTrue("checkConnection threw: ${statusOutcome.exceptionOrNull()}", statusOutcome.isSuccess)
            if (statusOutcome.getOrThrow() == ProtocolSave.SAVED) {
                assertTrue(cfg.port in 1..65535)
                assertTrue(cfg.host.isNotBlank())
                assertTrue(cfg.topicPrefix.trim('/').isNotEmpty())
                if (hasPassword) assertTrue(cfg.username.isNotBlank())
            }

            // Long HTTPS endpoint / path parsing.
            val rawUrl = when (i % 5) {
                0 -> "https://example.org/" + "a".repeat(rnd.nextInt(1, 1800))
                1 -> "https://" + "a".repeat(rnd.nextInt(1, 800)) + ".example/path"
                2 -> "  HTTPS://Example.ORG/" + payload.take(300) + "  "
                3 -> "https://example.org/?q=" + "a".repeat(rnd.nextInt(1, 1200))
                else -> payload.take(600)
            }
            val hookOutcome = runCatching { secureHook(rawUrl) }
            assertTrue("secureHook threw for len=${rawUrl.length}: ${hookOutcome.exceptionOrNull()}", hookOutcome.isSuccess)
            hookOutcome.getOrNull()?.let { url ->
                assertTrue(url.isHttps)
                assertTrue(url.username.isEmpty() && url.password.isEmpty())
                assertNull(url.fragment)
                assertEquals("secureHook must be idempotent", url, secureHook(url.toString()))
            }

            // Hook token length short-circuit boundary.
            val token = when (i % 6) {
                0 -> "t".repeat(8192)
                1 -> "t".repeat(8193)
                2 -> "t".repeat(rnd.nextInt(1, 200)) + tokens[rnd.nextInt(tokens.size)]
                3 -> "a".repeat(rnd.nextInt(12_000, 15_000))
                4 -> buildString {
                    repeat(rnd.nextInt(0, 200)) { append(('!' + rnd.nextInt(0, 94))) }
                }
                else -> payload.take(9000)
            }
            val expectedToken = token.length <= 8192 && token.all { it in '!'..'~' }
            assertEquals("validHookToken mismatch len=${token.length}", expectedToken, validHookToken(token))

            // WorldModels.localDeviceCommand over large / malformed text.
            val commandOutcome = runCatching { localDeviceCommand("打开" + node.name, nodes) }
            assertTrue("localDeviceCommand threw: ${commandOutcome.exceptionOrNull()}", commandOutcome.isSuccess)
            commandOutcome.getOrNull()?.let { (matched, verb) ->
                assertEquals(node, matched)
                assertTrue(verb in setOf("on", "off"))
            }
        }

        // Explicit extreme single-shot probes: all must terminate without super-linear stalls.
        assertNull(
            localDevicePlan(
                "打开" + "所有".repeat(20_000),
                listOf(PhysicalNode("switch.x", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.SWITCH, "台灯", mapOf("state" to "on"), 1L))
            )
        )
        assertNull(
            localDevicePlan(
                "打开" + "door".repeat(20_000),
                listOf(PhysicalNode("switch.x", "mqtt", WorldProtocol.MQTT, NodeKind.SWITCH, "台灯", mapOf("state" to "on"), 1L))
            )
        )
        val longId = PhysicalNode(
            "switch." + "a".repeat(20_000),
            "ha",
            WorldProtocol.HOME_ASSISTANT,
            NodeKind.SWITCH,
            "台灯",
            mapOf("state" to "on"),
            1L
        )
        assertFalse(longId.eligibleLocalDevice(listOf(longId)))
        val longHook = runCatching { secureHook("https://example.org/" + "a".repeat(50_000)) }
        assertTrue("long secureHook threw: ${longHook.exceptionOrNull()}", longHook.isSuccess)
        assertFalse(validHookToken("x".repeat(200_000)))
    }

    // ---------------------------------------------------------------------------------------------
    // 2) UnifiedControlDispatcher ACTION_REGEX quadratic backtracking on unclosed tags
    // ---------------------------------------------------------------------------------------------
    @Test(timeout = 40_000L)
    fun fuzzUnifiedControlDispatcherActionRegexQuadratic() = runTest {
        val rnd = Random(0x01D01)
        val haSwitch = PhysicalNode(
            "switch.office", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.SWITCH,
            "书房插座", mapOf("state" to "on"), 0L
        )
        val haLight = PhysicalNode(
            "light.living", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.LIGHT,
            "客厅灯", mapOf("state" to "off"), 0L
        )
        val adapter = C2W41Adapter("ha", WorldProtocol.HOME_ASSISTANT, listOf(haSwitch, haLight))
        val world = WorldHub(listOf(adapter))
        world.refreshNodes()
        val dispatcher = c2w41Dispatcher(world)

        val atoms = listOf(
            "<world_action>",
            "</world_action>",
            "{\"kind\":\"node\",\"verb\":\"on\",\"nodeId\":\"switch.office\",\"adapterId\":\"ha\"}",
            "{\"kind\":\"node\",\"verb\":\"off\",\"nodeId\":\"light.living\",\"adapterId\":\"ha\"}",
            "{\"kind\":\"schedule\",\"verb\":\"alarm\",\"hour\":8,\"minute\":0,\"title\":\"x\"}",
            "{", "}", "\"", "\\", "x".repeat(64), "a".repeat(256),
            "\u0000", "\u0001", "\u007F", "\u0085",
            "\u202E", "\uD800", "\uDC00", "\uDB40\uDC01", "🌙", "\n", "\r\n", "  ", "prefix", "你好"
        )
        val users = listOf(
            "你好", "开灯", "打开客厅灯", "请勿开启勿扰", "吗", "", "\u0000", "\u202E", "😀", "x".repeat(200)
        )

        repeat(340) { i ->
            val rawReply = when (i % 7) {
                0 -> "<world_action>".repeat(rnd.nextInt(5, 80))
                1 -> "<world_action>" + c2w41Pick(rnd, atoms, 4) + "</world_action>".repeat(rnd.nextInt(0, 5))
                2 -> c2w41Pick(rnd, atoms, rnd.nextInt(4, 20))
                3 -> buildString {
                    repeat(rnd.nextInt(1, 6)) {
                        append("<world_action>")
                        append(c2w41Pick(rnd, atoms, 3))
                        if (rnd.nextBoolean()) append("</world_action>")
                    }
                }
                4 -> "<world_action>" + "\"".repeat(rnd.nextInt(1, 80)) + "</world_action>"
                5 -> "x".repeat(rnd.nextInt(0, 800)) + "<world_action>" + "[".repeat(rnd.nextInt(0, 20)) + "]"
                else -> c2w41Pick(rnd, atoms, rnd.nextInt(1, 12))
            }
            val user = users[rnd.nextInt(users.size)]
            val callsBefore = adapter.calls.size
            val outcome = runCatching { dispatcher.processModelReply(user, rawReply) }
            assertTrue(
                "processModelReply threw i=$i rawLen=${rawReply.length}: ${outcome.exceptionOrNull()}",
                outcome.isSuccess
            )
            val result = outcome.getOrThrow()
            assertNotNull(result)
            assertTrue(result.cleanedText.length <= rawReply.length)
            assertEquals("processModelReply must not execute adapters", callsBefore, adapter.calls.size)
            result.suggestion?.let { suggestion -> assertTrue(suggestion.label.isNotBlank()) }
        }

        // Quadratic scaling probe: unclosed <world_action> markers re-scan to end of string for every start.
        suspend fun measure(n: Int): Long {
            val raw = "<world_action>".repeat(n)
            val t0 = System.nanoTime()
            val result = dispatcher.processModelReply("hello", raw)
            val elapsed = System.nanoTime() - t0
            assertEquals(raw, result.cleanedText)
            return elapsed
        }
        repeat(2) { measure(800) }
        suspend fun minOfThree(n: Int): Long {
            var best = Long.MAX_VALUE
            repeat(3) { best = minOf(best, measure(n)) }
            return best
        }
        val small = minOfThree(1800)
        val large = minOfThree(3600)
        val ratio = large.toDouble() / small.coerceAtLeast(1L).toDouble()
        assertTrue(
            "UnifiedControlDispatcher ACTION_REGEX exhibits super-linear backtracking on unclosed tags " +
                "(UnifiedControlDispatcher.kt:121-122,294): n=1800 ${small / 1_000_000.0}ms, " +
                "n=3600 ${large / 1_000_000.0}ms, ratio=${"%.2f".format(ratio)}",
            ratio < 2.9 || large < 50_000_000L
        )
    }

    // ---------------------------------------------------------------------------------------------
    // 3) Surrogate pairs / lone surrogates / supplementary FORMAT in LocalDevicePlan eligibility
    // ---------------------------------------------------------------------------------------------
    @Test(timeout = 30_000L)
    fun fuzzSurrogatePairsAndSupplementaryFormatInLocalDeviceEligibility() {
        val rnd = Random(0x01D02)
        val atoms = listOf(
            "a", "Z", "0", "_", ".", "台灯", "灯", "风扇", "开关", "场景", "门", "锁",
            "全屋", "所有", "door", "lock", "doorlock", "all", "group",
            "🌙", "\uD83C\uDF19", "\uD800", "\uDC00", "\uDBFF", "\uDFFF",
            "\u202A", "\u202B", "\u202D", "\u202E", "\u2066", "\u2067", "\u2068", "\u2069",
            "\u200E", "\u200F", "\u061C", "\u200B", "\uFEFF",
            "\uDB40\uDC01", "\uDB40\uDC20",
            "\u0000", "\u0001", "\u001F", "\u007F", "\u0085", "\u009F",
            "\u2028", "\u2029", " ", "\t", "\n"
        )
        val violations = mutableListOf<String>()

        repeat(380) { i ->
            val weird = c2w41Pick(rnd, atoms, rnd.nextInt(0, 8))
            val protocol = WorldProtocol.values()[rnd.nextInt(WorldProtocol.values().size)]
            val kind = NodeKind.values()[rnd.nextInt(NodeKind.values().size)]
            val adapterId = when (protocol) {
                WorldProtocol.HOME_ASSISTANT -> "ha"
                WorldProtocol.MQTT -> "mqtt"
                WorldProtocol.WEBHOOK -> "webhook"
                else -> listOf("ble", "nfc", weird.take(6))[rnd.nextInt(3)]
            }
            val id = when (rnd.nextInt(4)) {
                0 -> when (kind) {
                    NodeKind.SWITCH -> "switch.lamp$i"
                    NodeKind.SCENE -> "scene.mode$i"
                    else -> "node.$i"
                }
                1 -> ("switch." + weird.filter { it in 'a'..'z' || it in '0'..'9' || it == '_' })
                    .take(255).ifEmpty { "switch.x$i" }
                2 -> weird.take(20)
                else -> (if (rnd.nextBoolean()) "desk_" else "scene_") + weird.take(20)
            }
            val name = when (rnd.nextInt(6)) {
                0 -> "台灯$weird"
                1 -> weird.take(40)
                2 -> "🌙" + weird.take(10) + "灯"
                3 -> "所有$weird"
                4 -> "台灯\uD800".take(6)
                else -> "书房风扇$i"
            }.take(if (rnd.nextInt(10) == 0) 120 else 80)
            val state = when (rnd.nextInt(6)) {
                0 -> emptyMap()
                1 -> mapOf("state" to "on")
                2 -> mapOf("state" to "off")
                3 -> mapOf("state" to "unavailable")
                4 -> mapOf("group" to "true")
                else -> mapOf("state" to "on", "group" to "false")
            }
            val node = PhysicalNode(id, adapterId, protocol, kind, name, state, rnd.nextLong(0, 5))
            val nodes = if (rnd.nextInt(8) == 0) {
                listOf(node, node.copy(connection = node.connection + 1))
            } else {
                listOf(node)
            }

            val eligibleOutcome = runCatching { node.eligibleLocalDevice(nodes) }
            assertTrue("eligibleLocalDevice threw: ${eligibleOutcome.exceptionOrNull()}", eligibleOutcome.isSuccess)
            if (eligibleOutcome.getOrThrow()) {
                assertTrue(node.name.isNotBlank() && node.name.length <= 80)
                assertTrue(node.id.isNotBlank() && node.id.length <= 255)
                assertTrue(node.kind == NodeKind.SWITCH || node.kind == NodeKind.SCENE)
                if (c2w41HasUnsafeUnicode(node.name) || c2w41HasLineSeparator(node.name)) {
                    if (violations.size < 20) {
                        violations += "LocalDevicePlan.kt:30 eligible name=<${c2w41Visible(node.name)}> " +
                            "id=<${c2w41Visible(node.id)}> protocol=$protocol"
                    }
                }
                if (c2w41HasUnsafeUnicode(node.id) || c2w41HasLineSeparator(node.id)) {
                    if (violations.size < 20) {
                        violations += "LocalDevicePlan.kt:30 eligible id=<${c2w41Visible(node.id)}> " +
                            "name=<${c2w41Visible(node.name)}> protocol=$protocol"
                    }
                }
            }
            val planOutcome = runCatching { localDevicePlan("打开${node.name}", nodes) }
            assertTrue("localDevicePlan threw: ${planOutcome.exceptionOrNull()}", planOutcome.isSuccess)
            planOutcome.getOrNull()?.let { suggestion ->
                assertEquals("node", suggestion.action.kind)
                if (c2w41HasUnsafeUnicode(suggestion.label) || c2w41HasLineSeparator(suggestion.label)) {
                    if (violations.size < 20) {
                        violations += "LocalDevicePlan.kt:4-11 suggestion label=<${c2w41Visible(suggestion.label)}>"
                    }
                }
            }
        }

        // Baseline: BMP C0/C1 controls, FORMAT bidi/zero-width and line separators are already rejected.
        val baseline = listOf("\u0000", "\u0001", "\u007F", "\u0085", "\u202E", "\u200B", "\uFEFF")
        for (bad in baseline) {
            val node = PhysicalNode("desk_lamp", "mqtt", WorldProtocol.MQTT, NodeKind.SWITCH, "台灯$bad", mapOf("state" to "on"), 1L)
            assertFalse("BMP control/format must be rejected: ${c2w41Visible(bad)}", node.eligibleLocalDevice(listOf(node)))
        }

        // Explicit new-boundary probes: lone surrogates, supplementary FORMAT U+E0001, U+2028/U+2029.
        val payloads = listOf("\uD800", "\uDC00", "\uDB40\uDC01", "\u2028", "\u2029")
        for (p in payloads) {
            val nameNode = PhysicalNode("desk_lamp", "mqtt", WorldProtocol.MQTT, NodeKind.SWITCH, "台灯$p", mapOf("state" to "on"), 1L)
            if (nameNode.eligibleLocalDevice(listOf(nameNode))) {
                violations += "LocalDevicePlan.kt:30 accepts MQTT switch name=<${c2w41Visible("台灯$p")}>"
            }
            val idNode = PhysicalNode("desk_$p", "mqtt", WorldProtocol.MQTT, NodeKind.SWITCH, "台灯", mapOf("state" to "on"), 1L)
            if (idNode.eligibleLocalDevice(listOf(idNode))) {
                violations += "LocalDevicePlan.kt:30 accepts MQTT switch id=<${c2w41Visible("desk_$p")}>"
            }
            val hookNode = PhysicalNode(p, "webhook", WorldProtocol.WEBHOOK, NodeKind.SCENE, "场景", emptyMap(), 1L)
            if (hookNode.eligibleLocalDevice(listOf(hookNode))) {
                violations += "LocalDevicePlan.kt:30 accepts webhook scene id=<${c2w41Visible(p)}>"
            }
            val suggestion = localDevicePlan("打开台灯$p", listOf(nameNode))
            if (suggestion != null) {
                violations += "LocalDevicePlan.kt:4-11 returns suggestion with unsafe " +
                    "label=<${c2w41Visible(suggestion.label)}> for name=<${c2w41Visible("台灯$p")}>"
            }
        }
        assertTrue(
            "LocalDevicePlan surrogate/FORMAT/line-separator boundary violations:\n" +
                violations.distinct().joinToString("\n"),
            violations.isEmpty()
        )
    }

    // ---------------------------------------------------------------------------------------------
    // 4) MQTT checkConnection RTL bidi / FORMAT / surrogate / line separator boundaries
    // ---------------------------------------------------------------------------------------------
    @Test(timeout = 30_000L)
    fun fuzzBidiControlsAndSurrogatesInMqttCheckConnection() {
        val rnd = Random(0x01D03)
        val atoms = listOf(
            "a", "Z", "0", "9", "-", "_", ".", ":", "/", "@", "?", "#", "\\", " ", "\t", "\n", "\r",
            "broker", "example.org", "sunaro", "user",
            "\u0000", "\u0001", "\u001F", "\u007F", "\u0085", "\u009F",
            "\u202A", "\u202D", "\u202E", "\u2066", "\u2069", "\u200E", "\u200F", "\u061C", "\u200B", "\uFEFF",
            "\uDB40\uDC01", "\uD800", "\uDC00", "\uD83C\uDF19", "🌙", "\u2028", "\u2029"
        )
        val ports = listOf(Int.MIN_VALUE, -1, 0, 1, 1883, 8883, 65535, 65536, Int.MAX_VALUE)
        val violations = mutableListOf<String>()

        repeat(450) { i ->
            val host = when (i % 6) {
                0 -> "broker" + c2w41Pick(rnd, atoms, rnd.nextInt(1, 8))
                1 -> c2w41Pick(rnd, atoms, rnd.nextInt(0, 8)) + ".example"
                2 -> "a".repeat(rnd.nextInt(0, 400))
                3 -> "broker\u202E.example" + c2w41Pick(rnd, atoms, 2)
                4 -> "host" + ".".repeat(rnd.nextInt(0, 200))
                else -> c2w41Pick(rnd, atoms, rnd.nextInt(1, 5))
            }
            val prefix = when (i % 6) {
                0 -> "sunaro/" + c2w41Pick(rnd, atoms, rnd.nextInt(0, 6))
                1 -> "/".repeat(rnd.nextInt(0, 20)) + "sunaro"
                2 -> "a".repeat(rnd.nextInt(0, 400))
                3 -> "sunaro\u202E" + c2w41Pick(rnd, atoms, 2)
                4 -> "#" + c2w41Pick(rnd, atoms, 3)
                else -> c2w41Pick(rnd, atoms, rnd.nextInt(0, 5))
            }
            val user = when (i % 5) {
                0 -> "u" + c2w41Pick(rnd, atoms, rnd.nextInt(0, 4))
                1 -> "guest\u202E"
                2 -> ""
                3 -> "u".repeat(rnd.nextInt(1, 100))
                else -> c2w41Pick(rnd, atoms, rnd.nextInt(0, 4))
            }
            val port = ports[rnd.nextInt(ports.size)]
            val tls = rnd.nextBoolean()
            val hasPassword = rnd.nextBoolean()
            val cfg = MqttConfig(
                enabled = true,
                host = host,
                port = port,
                useTls = tls,
                username = user,
                topicPrefix = prefix
            )
            val outcome = runCatching { cfg.checkConnection(hasPassword) }
            assertTrue("checkConnection threw: ${outcome.exceptionOrNull()}", outcome.isSuccess)
            when (outcome.getOrThrow()) {
                ProtocolSave.SAVED -> {
                    assertTrue(port in 1..65535)
                    assertTrue(host.isNotBlank())
                    assertFalse(host.any { it.isWhitespace() || it.isISOControl() || it in "/@?#\\" })
                    assertTrue(prefix.trim('/').isNotEmpty())
                    assertFalse(prefix.any { it.isISOControl() || it in "#+\u0000" })
                    if (hasPassword) assertTrue(user.isNotBlank())
                    val unsafe = c2w41HasUnsafeUnicode(host) || c2w41HasLineSeparator(host) ||
                        c2w41HasUnsafeUnicode(prefix) || c2w41HasLineSeparator(prefix) ||
                        c2w41HasUnsafeUnicode(user) || c2w41HasLineSeparator(user)
                    if (unsafe && violations.size < 25) {
                        violations += "ProtocolCredentials.kt:33-35 SAVED host=<${c2w41Visible(host)}> " +
                            "prefix=<${c2w41Visible(prefix)}> user=<${c2w41Visible(user)}>"
                    }
                }
                ProtocolSave.NEED_TLS -> {
                    assertFalse(tls)
                    assertTrue(hasPassword || user.isNotEmpty())
                }
                ProtocolSave.INVALID -> Unit
                ProtocolSave.FAILED -> fail("checkConnection must never return FAILED")
            }
        }

        val probes = listOf(
            "host U+202E" to MqttConfig(
                enabled = true, host = "broker\u202E.example", port = 8883,
                useTls = true, username = "u", topicPrefix = "sunaro"
            ),
            "host lone high surrogate" to MqttConfig(
                enabled = true, host = "broker\uD800.example", port = 8883,
                useTls = true, username = "u", topicPrefix = "sunaro"
            ),
            "host supplementary FORMAT U+E0001" to MqttConfig(
                enabled = true, host = "broker\uDB40\uDC01.example", port = 8883,
                useTls = true, username = "u", topicPrefix = "sunaro"
            ),
            "username U+202E" to MqttConfig(
                enabled = true, host = "broker.example", port = 8883,
                useTls = true, username = "u\u202E", topicPrefix = "sunaro"
            ),
            "username lone low surrogate" to MqttConfig(
                enabled = true, host = "broker.example", port = 8883,
                useTls = true, username = "u\uDC00", topicPrefix = "sunaro"
            ),
            "topicPrefix U+202E" to MqttConfig(
                enabled = true, host = "broker.example", port = 8883,
                useTls = true, username = "u", topicPrefix = "sunaro\u202E"
            ),
            "topicPrefix supplementary FORMAT" to MqttConfig(
                enabled = true, host = "broker.example", port = 8883,
                useTls = true, username = "u", topicPrefix = "sunaro\uDB40\uDC01"
            ),
            "topicPrefix U+2028" to MqttConfig(
                enabled = true, host = "broker.example", port = 8883,
                useTls = true, username = "u", topicPrefix = "sunaro\u2028"
            )
        )
        for ((label, cfg) in probes) {
            if (cfg.checkConnection(false) == ProtocolSave.SAVED) {
                violations += "ProtocolCredentials.kt:33-35 probe[$label] returned SAVED for " +
                    "host=<${c2w41Visible(cfg.host)}> prefix=<${c2w41Visible(cfg.topicPrefix)}> " +
                    "user=<${c2w41Visible(cfg.username)}>"
            }
        }

        val dir = Files.createTempDirectory("sunaro_fuzz_c2w41_mqtt_").toFile()
        dir.deleteOnExit()
        val repo = WorldConfigRepository(JsonStore(dir))
        val before = repo.current()
        val hostile = before.mqtt.copy(
            enabled = true, host = "broker\u202E.example", port = 8883,
            useTls = true, username = "u", topicPrefix = "sunaro"
        )
        val vault = mutableMapOf<String, String>()
        val status = repo.saveMqtt(
            before.mqtt,
            hostile,
            "",
            { slot, value -> vault[slot] = value; true },
            { slot -> vault.remove(slot); true }
        )
        if (status == ProtocolSave.SAVED && repo.current().mqtt.host == "broker\u202E.example") {
            violations += "WorldConfig.kt:185 saveMqtt persisted RTL bidi U+202E host via ProtocolCredentials.kt:33"
        }
        assertTrue(
            "MQTT checkConnection RTL/FORMAT/surrogate boundary violations:\n" +
                violations.distinct().joinToString("\n"),
            violations.isEmpty()
        )
    }

    // ---------------------------------------------------------------------------------------------
    // 5) secureHook / sameEndpoint / validHookToken with bidi, FORMAT, surrogates, NUL & long strings
    // ---------------------------------------------------------------------------------------------
    @Test(timeout = 30_000L)
    fun fuzzSecureHookAndWebhookBoundariesWithBidiSurrogatesNul() {
        val rnd = Random(0x01D04)
        val atoms = listOf(
            "https://", "http://", "HTTPS://", "ftp://", "example.org", "EXAMPLE.org", "localhost",
            "127.0.0.1", ":443", ":0", ":65536", "/", "/path", "/a/../b", "?x=1", "?q=%00",
            "#", "#frag", "@", "user", "pass", ":", "\\", " ", "\t", "\n", "\r",
            "\u0000", "\u0001", "\u001F", "\u007F", "\u0085", "\u009F",
            "\u202A", "\u202D", "\u202E", "\u2066", "\u2069", "\u200E", "\u200F", "\u061C",
            "\u200B", "\uFEFF", "\uDB40\uDC01", "\uD800", "\uDC00", "🌙", "שלום", "العربية",
            "\u2028", "\u2029", "%2e%2e", "../", "a".repeat(40)
        )
        val violations = mutableListOf<String>()

        repeat(420) { i ->
            val raw = when (i % 7) {
                0 -> "https://example.org/" + c2w41Pick(rnd, atoms, rnd.nextInt(1, 12))
                1 -> "https://example.org/a" + c2w41Pick(rnd, atoms, rnd.nextInt(1, 6))
                2 -> c2w41Pick(rnd, atoms, rnd.nextInt(1, 8))
                3 -> "https://example.org/" + "a".repeat(rnd.nextInt(0, 1200)) + c2w41Pick(rnd, atoms, rnd.nextInt(0, 3))
                4 -> "  HTTPS://Example.ORG/" + c2w41Pick(rnd, atoms, rnd.nextInt(0, 8)) + "  "
                5 -> "https://" + c2w41Pick(rnd, atoms, rnd.nextInt(1, 5)) + ".example/path"
                else -> "https://example.org/?q=" + c2w41Pick(rnd, atoms, rnd.nextInt(1, 10))
            }
            val outcome = runCatching { secureHook(raw) }
            assertTrue("secureHook threw raw=<${c2w41Visible(raw.take(120))}>: ${outcome.exceptionOrNull()}", outcome.isSuccess)
            val url = outcome.getOrNull()
            val trimmed = raw.trim()
            if (url != null) {
                assertTrue("secureHook must return https for raw=<${c2w41Visible(trimmed)}>", url.isHttps)
                assertTrue(url.username.isEmpty() && url.password.isEmpty())
                assertNull(url.fragment)
                assertFalse(trimmed.any { it.isWhitespace() || it.isISOControl() || it == '\\' })
                assertEquals("secureHook must be idempotent", url, secureHook(url.toString()))
                if ((c2w41HasUnsafeUnicode(trimmed) || c2w41HasLineSeparator(trimmed)) && violations.size < 25) {
                    violations += "ProtocolCredentials.kt:11 accepted raw=<${c2w41Visible(trimmed.take(120))}> -> $url"
                }
            }

            val rawB = when (rnd.nextInt(4)) {
                0 -> raw
                1 -> secureHook(raw)?.toString() ?: raw
                2 -> "https://example.org/other"
                else -> "https://example.org/" + c2w41Pick(rnd, atoms, 3)
            }
            val cfgA = WebhookConfig(enabled = true, endpoints = listOf(WebhookNodeSpec("a", "A", raw)))
            val cfgB = WebhookConfig(enabled = true, endpoints = listOf(WebhookNodeSpec("b", "B", rawB)))
            val abOutcome = runCatching { cfgA.sameEndpoint(cfgB) }
            assertTrue("sameEndpoint threw: ${abOutcome.exceptionOrNull()}", abOutcome.isSuccess)
            val baOutcome = runCatching { cfgB.sameEndpoint(cfgA) }
            assertTrue("sameEndpoint reverse threw: ${baOutcome.exceptionOrNull()}", baOutcome.isSuccess)
            assertEquals(
                "sameEndpoint must be symmetric for rawA=<${c2w41Visible(raw.take(80))}> " +
                    "rawB=<${c2w41Visible(rawB.take(80))}>",
                abOutcome.getOrThrow(),
                baOutcome.getOrThrow()
            )

            val token = when (i % 6) {
                0 -> "t".repeat(8192)
                1 -> "t".repeat(8193)
                2 -> "t".repeat(rnd.nextInt(1, 100)) + atoms[rnd.nextInt(atoms.size)]
                3 -> "t".repeat(rnd.nextInt(8100, 8200))
                4 -> buildString {
                    repeat(rnd.nextInt(0, 120)) { append(('!' + rnd.nextInt(0, 94))) }
                }
                else -> "a".repeat(rnd.nextInt(0, 14_000))
            }
            val expected = token.length <= 8192 && token.all { it in '!'..'~' }
            assertEquals("validHookToken mismatch len=${token.length}", expected, validHookToken(token))
        }

        val probes = listOf(
            "https://example.org/a\u202Eb",
            "https://example.org/a\uD800b",
            "https://example.org/a\uDC00b",
            "https://example.org/a\uDB40\uDC01b",
            "https://example.org/?q=\u202E",
            "https://example.org/a\u2028b",
            "https://example.org/a\u2029b"
        )
        for (raw in probes) {
            val url = secureHook(raw)
            if (url != null) {
                violations += "ProtocolCredentials.kt:11 probe accepted raw=<${c2w41Visible(raw)}> -> $url"
            }
        }
        val surrogateEndpoint = WebhookConfig(
            enabled = true,
            endpoints = listOf(WebhookNodeSpec("a", "A", "https://example.org/a\uD800b"))
        )
        val encodedEndpoint = WebhookConfig(
            enabled = true,
            endpoints = listOf(WebhookNodeSpec("b", "B", "https://example.org/a%3Fb"))
        )
        if (surrogateEndpoint.sameEndpoint(encodedEndpoint)) {
            violations += "ProtocolCredentials.kt:11,42-43 lone surrogate endpoint collides with %3F endpoint (sameEndpoint=true)"
        }
        assertTrue(
            "secureHook / webhook endpoint RTL/FORMAT/surrogate boundary violations:\n" +
                violations.distinct().joinToString("\n"),
            violations.isEmpty()
        )
    }

    // ---------------------------------------------------------------------------------------------
    // 6) WorldHub / WorldModels / WorldConfig NUL, bidi, surrogate reflection and persistence boundaries
    // ---------------------------------------------------------------------------------------------
    @Test(timeout = 30_000L)
    fun fuzzWorldHubAndWorldModelsNulBidiSurrogateBoundaries() = runTest {
        val rnd = Random(0x01D05)
        val atoms = listOf(
            "a", "Z", "0", "9", "_", ".", "-", "/", " ", "\t", "\n", "\r",
            "台灯", "灯", "书房", "风扇", "开关", "场景", "你好",
            "\u0000", "\u0001", "\u001F", "\u007F", "\u0085", "\u009F",
            "\u202A", "\u202D", "\u202E", "\u2066", "\u2069", "\u200E", "\u200F", "\u061C",
            "\u200B", "\uFEFF", "\uDB40\uDC01", "\uD800", "\uDC00", "🌙", "\u2028", "\u2029"
        )
        val violations = mutableListOf<String>()
        val hub = WorldHub(emptyList())
        val baseLight = PhysicalNode(
            "light.desk", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.LIGHT,
            "台灯", mapOf("state" to "off"), 1L
        )

        repeat(360) { i ->
            val weird = c2w41Pick(rnd, atoms, rnd.nextInt(0, 10))
            val adapterId = when (i % 5) {
                0 -> "ha" + weird.take(6)
                1 -> weird.take(12)
                2 -> "\u202E" + weird.take(6)
                3 -> "mqtt\u0000" + weird.take(4)
                else -> "a".repeat(rnd.nextInt(0, 300)) + weird.take(4)
            }
            val connectionParam = when (i % 5) {
                0 -> "1"
                1 -> "99999999999999999999999999999999999999" + weird.take(3)
                2 -> "\u0000" + weird.take(3)
                3 -> rnd.nextLong().toString()
                else -> weird.take(40)
            }
            val action = WorldAction(
                nodeId = weird.take(80),
                verb = weird.take(20),
                params = mapOf(HOME_CONNECTION to connectionParam, "other" to weird.take(10))
            )
            val matchesOutcome = runCatching { action.matchesConnection(rnd.nextLong(-2, 2)) }
            assertTrue("matchesConnection threw: ${matchesOutcome.exceptionOrNull()}", matchesOutcome.isSuccess)
            val publicParams = action.publicParams()
            assertFalse(publicParams.containsKey(HOME_CONNECTION))
            assertTrue(publicParams.containsKey("other"))

            val dispatchOutcome = runCatching { hub.dispatch(adapterId, action) }
            assertTrue("WorldHub.dispatch threw: ${dispatchOutcome.exceptionOrNull()}", dispatchOutcome.isSuccess)
            val dispatchResult = dispatchOutcome.getOrThrow()
            assertTrue(dispatchResult is ActuatorResult.Unavailable)
            val reason = (dispatchResult as ActuatorResult.Unavailable).reason
            if ((c2w41HasUnsafeUnicode(reason) || c2w41HasLineSeparator(reason)) && violations.size < 20) {
                violations += "WorldHub.kt:130 dispatch reason reflects unsafe adapterId=<${c2w41Visible(adapterId.take(80))}>"
            }

            val light = baseLight.copy(name = ("台灯" + weird).take(80))
            val verb = listOf("on", "off", "toggle", "bad" + weird.take(3))[rnd.nextInt(4)]
            val discoveredState = when (rnd.nextInt(4)) {
                0 -> mapOf("state" to "on")
                1 -> mapOf("state" to "off")
                2 -> mapOf("state" to "unavailable")
                else -> mapOf("state" to weird.take(6))
            }
            val reportedOutcome = runCatching {
                light.reportedLightResult(verb, listOf(light.copy(state = discoveredState)))
            }
            assertTrue("reportedLightResult threw: ${reportedOutcome.exceptionOrNull()}", reportedOutcome.isSuccess)
            val reported = reportedOutcome.getOrThrow()
            if ((c2w41HasUnsafeUnicode(reported) || c2w41HasLineSeparator(reported)) && violations.size < 30) {
                violations += "WorldModels.kt:75-77 reportedLightResult reflects unsafe name=<${c2w41Visible(light.name)}>"
            }

            val command = when (i % 4) {
                0 -> "打开" + light.name
                1 -> "把" + light.name + "关闭"
                2 -> "打开" + weird.take(60)
                else -> weird.take(80)
            }
            val cmdOutcome = runCatching { localDeviceCommand(command, listOf(light)) }
            assertTrue("localDeviceCommand threw: ${cmdOutcome.exceptionOrNull()}", cmdOutcome.isSuccess)
        }

        for (bad in listOf("\u202Eevil", "ha\u0000", "ha\uD800", "ha\uDB40\uDC01", "ha\u2028")) {
            val result = hub.dispatch(bad, WorldAction("switch.x", "on"))
            if (result is ActuatorResult.Unavailable &&
                (c2w41HasUnsafeUnicode(result.reason) || c2w41HasLineSeparator(result.reason))
            ) {
                violations += "WorldHub.kt:130 reflects unsafe adapterId=<${c2w41Visible(bad)}> " +
                    "in reason=<${c2w41Visible(result.reason)}>"
            }
            val light = baseLight.copy(name = "台灯$bad")
            val confirmed = light.reportedLightResult("toggle", listOf(light.copy(state = mapOf("state" to "on"))))
            if (c2w41HasUnsafeUnicode(confirmed) || c2w41HasLineSeparator(confirmed)) {
                violations += "WorldModels.kt:75-77 reflects unsafe name=<${c2w41Visible(light.name)}> " +
                    "in result=<${c2w41Visible(confirmed)}>"
            }
            val unconfirmed = light.reportedLightResult("on", listOf(light.copy(state = mapOf("state" to "off"))))
            if (c2w41HasUnsafeUnicode(unconfirmed) || c2w41HasLineSeparator(unconfirmed)) {
                violations += "WorldModels.kt:75-77 reflects unsafe name=<${c2w41Visible(light.name)}> " +
                    "in result=<${c2w41Visible(unconfirmed)}>"
            }
        }

        val dir = Files.createTempDirectory("sunaro_fuzz_c2w41_cfg_").toFile()
        dir.deleteOnExit()
        val repo = WorldConfigRepository(JsonStore(dir))
        val vault = mutableMapOf<String, String>()
        repeat(12) { k ->
            val expected = repo.current().homeAssistant
            val address = when (k % 3) {
                0 -> "https://example.com/" + "a".repeat(500)
                1 -> "  https://example.com/\u202E\uD800  "
                else -> "https://example.com/" + c2w41Pick(rnd, atoms, 12)
            }
            val outcome = runCatching {
                repo.saveHomeAssistant(
                    enabled = true,
                    address = address,
                    stage = { slot -> vault[slot] = "token-$k"; true },
                    discard = { slot -> vault.remove(slot) },
                    expected = expected
                )
            }
            assertTrue("saveHomeAssistant threw: ${outcome.exceptionOrNull()}", outcome.isSuccess)
            assertTrue(outcome.getOrThrow())
            assertEquals(address, repo.current().homeAssistant.baseUrl)
            assertNull(repo.current().defaultLamp)
        }
        assertTrue(
            "WorldHub / WorldModels NUL/RTL/surrogate reflection violations:\n" +
                violations.distinct().joinToString("\n"),
            violations.isEmpty()
        )
    }
}
