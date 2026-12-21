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
import io.sunaro.app.core.world.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

private val T41_SWITCH_ID = Regex("(?:switch|input_boolean|fan)[.][a-z0-9_]+")
private val T41_SCENE_ID = Regex("scene[.][a-z0-9_]+")

private val T41_CONTROL_PIECES = listOf(
    "", " ", "\u0000", "\u0001\u0002\u001f", "\u007f", "\u0085", "\u202e\u202d",
    "\u200b\u200c", "\uD83D", "\uDE00", "😀🔥", "שלום", "العربية",
    "example.org", "https://", "http://", "/", "/a/../b", "?q=%00", "#frag",
    "@", "user:pass", "\\", "\t", "\n", "\r\n", "../", "..\\..\\", "/etc/passwd",
    "<world_action>", "</world_action>", "{\"kind\":", "}", "[", "]", "NaN", "Infinity",
    "打开", "关闭", "开灯", "关灯", "书房", "客厅", "灯", "风扇", "场景", "门锁", "全屋",
    "请", "帮我", "把", "一下", "!", "！", "。", "吗", "不要", "勿", "触发",
    "q".repeat(12), "x".repeat(40)
)

private fun t41JsonEscape(s: String): String = buildString {
    append('"')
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
    append('"')
}

private class T41Adapter(
    override val id: String,
    override val protocol: WorldProtocol,
    var items: List<PhysicalNode> = emptyList()
) : WorldAdapter {
    val calls = mutableListOf<WorldAction>()
    var failWith: DiscoveryIssue? = null
    var failException: Exception? = null
    var failError: Throwable? = null
    var performError: Throwable? = null
    var performResult: ActuatorResult = ActuatorResult.Done("ok")

    override suspend fun discover(): List<PhysicalNode> {
        failWith?.let { throw DiscoveryFailure(it) }
        failException?.let { throw it }
        failError?.let { throw it }
        return items
    }

    override suspend fun perform(action: WorldAction): ActuatorResult {
        calls += action
        performError?.let { throw it }
        return performResult
    }
}

private fun t41NewDispatcher(world: WorldHub): Pair<UnifiedControlDispatcher, ComfortChannel> {
    val dir = Files.createTempDirectory("sunaro_fuzz_t41_ctrl_").toFile()
    dir.deleteOnExit()
    val store = JsonStore(dir)
    val bus = SignalBus()
    val actuators = ActuatorHub(bus, world, DisabledL2Bridge, { false }, emptyList())
    val comfort = ComfortChannel()
    val tuner = AdaptiveTuner(store, bus)
    val habitLog = HabitLogStore(store, bus)
    return UnifiedControlDispatcher(world, actuators, comfort, tuner, habitLog) { "resource-$it" } to comfort
}

private fun t41Hook(url: String, enabled: Boolean = true): WebhookConfig =
    WebhookConfig(enabled = enabled, endpoints = listOf(WebhookNodeSpec("primary", "Scene", url)))

private fun t41SamePersisted(a: WorldConfig, b: WorldConfig): Boolean =
    a.homeAssistant.enabled == b.homeAssistant.enabled &&
        a.homeAssistant.baseUrl == b.homeAssistant.baseUrl &&
        a.homeAssistant.alternateSlot == b.homeAssistant.alternateSlot &&
        a.mqtt == b.mqtt && a.webhook == b.webhook &&
        a.ble == b.ble && a.nfc == b.nfc && a.defaultLamp == b.defaultLamp

class Fuzz_T41_CoreWorld_2_Test {

    @Test
    fun secureHook_fuzzNeverThrowsAndRejectsMalformedHttpsEndpoints() {
        val rnd = Random(0x5EC0_41)
        val pieces = listOf(
            "https://", "http://", "ftp://", "HTTPS://", "example.org", "EXAMPLE.org",
            "localhost", "127.0.0.1", ":443", ":0", ":65536", "/", "/path", "/a/../b",
            "?x=1", "?q=%00", "#", "#frag", "@", "user", "pass", ":", "\\", " ", "\t",
            "\n", "\u0000", "\u0001", "\u007f", "\u202e", "😀", "שלום", "العربية",
            "[::1]", "%2e%2e", "../", "a".repeat(40)
        )
        repeat(350) { iteration ->
            val sb = StringBuilder()
            val count = if (iteration % 29 == 28) 12 else rnd.nextInt(1, 6)
            repeat(count) { sb.append(pieces[rnd.nextInt(pieces.size)]) }
            val raw = if (iteration % 17 == 0) sb.toString().reversed() else sb.toString()

            val result = try {
                secureHook(raw)
            } catch (t: Throwable) {
                throw AssertionError("secureHook threw for raw=${raw.take(120)}", t)
            }
            if (result != null) {
                assertTrue("secureHook must return https for raw=${raw.take(120)}", result.isHttps)
                assertTrue("username must be empty", result.username.isEmpty())
                assertTrue("password must be empty", result.password.isEmpty())
                assertNull("fragment must be absent", result.fragment)
                assertTrue("blank raw cannot be accepted", raw.trim().isNotEmpty())
                assertFalse("backslash must be rejected", raw.contains('\\'))
                assertFalse("internal whitespace must be rejected", raw.trim().any { it.isWhitespace() })
            } else {
                assertTrue(result == null)
            }
            if (raw.contains('\\') || raw.trim().any { it.isWhitespace() } || raw.isBlank()) {
                assertNull("raw with blank/backslash/whitespace must return null: ${raw.take(120)}", secureHook(raw))
            }
        }

        assertEquals("https://example.org/", secureHook("example.org").toString())
        assertEquals("https://example.org/", secureHook(" https://example.org/ ").toString())
        assertNull(secureHook(""))
        assertNull(secureHook("   "))
        assertNull(secureHook("http://example.org"))
        assertNull(secureHook(java.net.URI("https", "user:pass", "example.org", -1, "/", null, null).toASCIIString()))
        assertNull(secureHook("https://example.org/#fragment"))
        assertNull(secureHook("https://example.org/\\evil"))

        // ISO control characters must not be accepted and silently percent-encoded by OkHttp.
        for (bad in listOf(
            "https://example.org/a\u0000b",
            "https://example.org/?q=\u0001",
            "https://example.org/\u007f"
        )) {
            assertNull("URL containing ISO control character must be rejected: ${bad.toByteArray().joinToString()}", secureHook(bad))
        }
    }

    @Test
    fun mqttCheckConnection_fuzzRejectsIsoControlsInHostAndTopicPrefix() {
        val rnd = Random(0x4D51_54)
        val hosts = listOf(
            "example.org", "localhost", "127.0.0.1", "[::1]", " a ", "a b", "a/b", "a\\b",
            "a@b", "a?b", "a#b", "a\u0000b", "\u0001host", "host\u007f", "host\u0085",
            "host\u200b", "host\u202e", "a".repeat(300), "https://example.org", "user@host",
            "", " ", "..."
        )
        val prefixes = listOf(
            "sunaro", "sunaro/", "/sunaro/", "#", "+", "a/b", "sunaro\u0000", "sunaro\u0001",
            "sunaro\n", "sunaro\r\n", "sunaro\u007f", "sunaro\u200b", "/", "", " ",
            "a".repeat(300), "sun/aro"
        )
        val users = listOf("", "guest", "guest\u0000", "guest\n", " ", "u\u0001ser", "u".repeat(300))
        val passwords = listOf(false, true)
        val ports = listOf(Int.MIN_VALUE, -1, 0, 1, 1883, 8883, 65535, 65536, Int.MAX_VALUE)
        val violations = mutableListOf<String>()

        repeat(450) { iteration ->
            val host = hosts[rnd.nextInt(hosts.size)] +
                if (iteration % 13 == 12) hosts[rnd.nextInt(hosts.size)] else ""
            val prefix = prefixes[rnd.nextInt(prefixes.size)]
            val user = users[rnd.nextInt(users.size)]
            val port = ports[rnd.nextInt(ports.size)]
            val tls = rnd.nextBoolean()
            val hasPassword = passwords[rnd.nextInt(passwords.size)]
            val cfg = MqttConfig(
                enabled = true, host = host, port = port, useTls = tls,
                username = user, topicPrefix = prefix
            )
            val status = try {
                cfg.checkConnection(hasPassword)
            } catch (t: Throwable) {
                throw AssertionError("checkConnection threw for host=${host.take(80)}", t)
            }
            when (status) {
                ProtocolSave.SAVED -> {
                    assertTrue("port", port in 1..65535)
                    assertTrue("host blank", host.isNotBlank())
                    assertFalse("host forbidden", host.any { it.isWhitespace() || it in "/@?#\\" })
                    assertTrue("prefix empty", prefix.trim('/').isNotEmpty())
                    assertFalse("prefix wildcard", prefix.any { it in "#+\u0000" })
                    if (hasPassword) assertTrue("password username blank", user.isNotBlank())
                    val badHost = host.any { it.isISOControl() }
                    val badPrefix = prefix.any { it.isISOControl() }
                    val badUser = user.any { it.isISOControl() }
                    if (badHost || badPrefix || badUser) {
                        if (violations.size < 10) {
                            violations += "SAVED status with ISO controls: host=${host.take(40).escapeForLog()} " +
                                "prefix=${prefix.take(40).escapeForLog()} user=${user.take(40).escapeForLog()}"
                        }
                    }
                }
                ProtocolSave.NEED_TLS -> {
                    assertFalse("NEED_TLS requires plaintext", tls)
                    assertTrue("NEED_TLS requires credentials", hasPassword || user.isNotEmpty())
                }
                ProtocolSave.INVALID -> Unit
                ProtocolSave.FAILED -> fail("checkConnection must never return FAILED")
            }
        }

        assertTrue(
            "MQTT checkConnection accepted ISO control characters (NUL/control in host/topicPrefix/username):\n" +
                violations.joinToString("\n"),
            violations.isEmpty()
        )

        val nulHost = MqttConfig(
            enabled = true, host = "broker\u0000.example", port = 8883,
            useTls = true, username = "u", topicPrefix = "sunaro"
        )
        assertEquals("NUL in host must be INVALID", ProtocolSave.INVALID, nulHost.checkConnection(false))

        val newlinePrefix = MqttConfig(
            enabled = true, host = "broker.example", port = 8883,
            useTls = true, username = "u", topicPrefix = "sunaro\nevil"
        )
        assertEquals("newline in topicPrefix must be INVALID", ProtocolSave.INVALID, newlinePrefix.checkConnection(false))
    }

    @Test
    fun hookTokenAndEndpointEquivalence_fuzz() {
        val rnd = Random(0x70C3_41)
        val tokenParts = listOf(
            "", " ", "\t", "\n", "\u0000", "\u0001", "\u007f", "\u0080", "é", "😀", "שלום",
            "!", "~", "sample-token_123", "\"", "\\", "a".repeat(64)
        )
        val urlParts = listOf(
            "https://", "http://", "ftp://", "example.org", "EXAMPLE.org", "example.org:443",
            "example.org:8443", "/", "/a", "/a/../b", "/b", "?x=1", "?q=2", "#frag", "#",
            "@", "user", "pass", ":", "\\", " ", "\u0000", "\u0001", "\u007f", "\u202e", "😀"
        )

        fun buildUrl(): String {
            val sb = StringBuilder()
            repeat(rnd.nextInt(1, 7)) { sb.append(urlParts[rnd.nextInt(urlParts.size)]) }
            return sb.toString()
        }
        fun buildToken(): String {
            return when (rnd.nextInt(6)) {
                0 -> "x".repeat(if (rnd.nextBoolean()) 8192 else 8193)
                1 -> tokenParts[rnd.nextInt(tokenParts.size)] + tokenParts[rnd.nextInt(tokenParts.size)]
                2 -> {
                    val sb = StringBuilder()
                    repeat(rnd.nextInt(0, 24)) {
                        sb.append(('!' + rnd.nextInt(0, 94)))
                    }
                    sb.toString()
                }
                else -> {
                    val sb = StringBuilder()
                    repeat(rnd.nextInt(1, 6)) { sb.append(tokenParts[rnd.nextInt(tokenParts.size)]) }
                    sb.toString()
                }
            }
        }

        repeat(300) { iteration ->
            val token = buildToken()
            val expectedValid = token.length <= 8192 && token.all { it in '!'..'~' }
            assertEquals("validHookToken mismatch for len=${token.length} iteration=$iteration", expectedValid, validHookToken(token))

            val oldUrl = if (iteration % 11 == 10) "https://example.org/a" else buildUrl()
            val newUrl = when (iteration % 4) {
                0 -> oldUrl
                1 -> secureHook(oldUrl)?.toString() ?: buildUrl()
                2 -> if (iteration % 8 == 2) "https://example.org/b" else buildUrl()
                else -> buildUrl()
            }
            val oldCfg = t41Hook(oldUrl, rnd.nextBoolean())
            val newCfg = t41Hook(newUrl, rnd.nextBoolean())

            val ab = try {
                newCfg.sameEndpoint(oldCfg)
            } catch (t: Throwable) {
                throw AssertionError("sameEndpoint threw for old=$oldUrl new=$newUrl", t)
            }
            val ba = try {
                oldCfg.sameEndpoint(newCfg)
            } catch (t: Throwable) {
                throw AssertionError("sameEndpoint threw (reverse) for old=$oldUrl new=$newUrl", t)
            }
            assertEquals("sameEndpoint must be symmetric for old=$oldUrl new=$newUrl", ab, ba)
            if (ab) {
                val a = secureHook(newUrl)
                val b = secureHook(oldUrl)
                assertNotNull("sameEndpoint true requires valid new URL", a)
                assertNotNull("sameEndpoint true requires valid old URL", b)
                assertEquals(a, b)
            }
            if (oldUrl == newUrl) {
                val secure = secureHook(oldUrl)
                if (secure != null) {
                    assertTrue("identical secure URL must match itself: $oldUrl", newCfg.sameEndpoint(oldCfg))
                }
            }
            val canonicalA = secureHook(newUrl)
            if (canonicalA != null) {
                val canonicalCfg = t41Hook(canonicalA.toString())
                assertTrue(
                    "canonical URL string must equal its parsed endpoint: $newUrl -> $canonicalA",
                    canonicalCfg.sameEndpoint(newCfg)
                )
            }

            // Multi/empty endpoint lists must never be treated as equivalent.
            val emptyCfg = WebhookConfig(enabled = true, endpoints = emptyList())
            assertFalse(emptyCfg.sameEndpoint(newCfg))
            assertFalse(newCfg.sameEndpoint(emptyCfg))
            val multiCfg = WebhookConfig(
                enabled = true,
                endpoints = listOf(
                    WebhookNodeSpec("a", "A", "https://example.org/a"),
                    WebhookNodeSpec("b", "B", "https://example.org/b")
                )
            )
            assertFalse(multiCfg.sameEndpoint(t41Hook("https://example.org/a")))
            assertFalse(t41Hook("https://example.org/a").sameEndpoint(multiCfg))

            // sameServer ignores topicPrefix/nodes/alternateSlot/authenticated and compares host case-insensitively.
            val host = listOf("broker.example", "BROKER.EXAMPLE", "127.0.0.1", "[::1]")[rnd.nextInt(4)]
            val mqtt = MqttConfig(
                enabled = rnd.nextBoolean(), host = host, port = 1883 + rnd.nextInt(0, 3) * 1000,
                useTls = rnd.nextBoolean(), username = listOf("", "guest", "Guest")[rnd.nextInt(3)],
                topicPrefix = listOf("sunaro", "other", "a/b")[rnd.nextInt(3)]
            )
            val same = mqtt.copy(
                enabled = !mqtt.enabled,
                host = if (host == "broker.example") "BROKER.EXAMPLE" else if (host == "BROKER.EXAMPLE") "broker.example" else host,
                topicPrefix = "changed-prefix",
                authenticated = !(mqtt.authenticated ?: false)
            )
            assertTrue("sameServer must ignore topic/auth/flags and host case", mqtt.sameServer(same))
            assertTrue("sameServer symmetry", same.sameServer(mqtt))
            assertFalse("different port is a server change", mqtt.sameServer(mqtt.copy(port = mqtt.port + 1)))
            assertFalse("different TLS is a server change", mqtt.sameServer(mqtt.copy(useTls = !mqtt.useTls)))
            assertFalse("different username is a server change", mqtt.sameServer(mqtt.copy(username = mqtt.username + "x")))
        }
    }

    @Test
    fun localDevicePlanAndEligibility_fuzz() {
        val rnd = Random(0x10CA_1D2)
        val names = listOf(
            "书房风扇", "客厅灯", "电影模式", "书桌风扇", "晚安场景", "走廊门锁", "全屋灯",
            "Front Door", "all lights", "group", "灯", "灯\u0000", "灯\u200b", "😀灯",
            "שלום灯", "\u202e灯", "风".repeat(81), "", " "
        )
        val ids = listOf(
            "fan.study", "switch.office", "scene.movie", "switch.door", "switch.Office",
            "light.living", "desk_fan", "primary", "switch.a-b", "switch.a.b", "x".repeat(256),
            "", "switch.\u0000", "switch.\u200b"
        )
        val adapters = listOf("ha", "mqtt", "webhook", "ble", "nfc", "")
        val states = listOf(
            emptyMap(), mapOf("state" to "on"), mapOf("state" to "off"),
            mapOf("state" to "unavailable"), mapOf("state" to "unknown"),
            mapOf("group" to "true"), mapOf("state" to "on", "group" to "true")
        )
        val verbs = listOf("打开", "开启", "启动", "关闭", "关掉", "开", "关", "把", "请", "帮我", "一下")
        val textPieces = listOf(
            "打开", "开启", "关闭", "关掉", "开", "关", "把", "请", "帮我", "一下", "。", "！", "!",
            " ", "书房风扇", "客厅灯", "电影模式", "书桌风扇", "晚安场景", "走廊门锁", "全屋灯",
            "灯", "all", "group", "door", "全屋", "所有", "不打开", "吗", "怎么", "不要",
            "\u0000", "\u200b", "\n", "😀", "שלום", "\u202e", "\uD83D"
        )

        fun randomNodes(): List<PhysicalNode> {
            val size = rnd.nextInt(0, 4)
            return List(size) {
                PhysicalNode(
                    id = ids[rnd.nextInt(ids.size)],
                    adapterId = adapters[rnd.nextInt(adapters.size)],
                    protocol = WorldProtocol.values()[rnd.nextInt(WorldProtocol.values().size)],
                    kind = NodeKind.values()[rnd.nextInt(NodeKind.values().size)],
                    name = names[rnd.nextInt(names.size)],
                    state = states[rnd.nextInt(states.size)],
                    connection = rnd.nextLong()
                )
            }
        }

        repeat(400) { iteration ->
            val nodes = randomNodes()
            val text = if (iteration % 5 == 0) {
                val name = names[rnd.nextInt(names.size)]
                val verb = verbs[rnd.nextInt(verbs.size)]
                if (iteration % 15 == 0) "把$name$verb" else verb + name
            } else {
                val sb = StringBuilder()
                repeat(rnd.nextInt(1, 6)) { sb.append(textPieces[rnd.nextInt(textPieces.size)]) }
                sb.toString()
            }

            val suggestion = try {
                localDevicePlan(text, nodes)
            } catch (t: Throwable) {
                throw AssertionError("localDevicePlan threw for text=${text.take(100)} nodes=${nodes.size}", t)
            }
            if (suggestion != null) {
                assertTrue("suggestion label nonblank", suggestion.label.isNotBlank())
                val action = suggestion.action
                assertEquals("node", action.kind)
                assertTrue("verb must be on/off but was ${action.verb}", action.verb == "on" || action.verb == "off")
                val node = nodes.singleOrNull { it.id == action.nodeId && it.adapterId == action.adapterId }
                assertNotNull("suggested node must exist uniquely", node)
                assertTrue("suggested node must still be eligible", node!!.eligibleLocalDevice(nodes))
                assertTrue(node.kind == NodeKind.SWITCH || node.kind == NodeKind.SCENE)
            }

            for (node in nodes) {
                val eligible = try {
                    node.eligibleLocalDevice(nodes)
                } catch (t: Throwable) {
                    throw AssertionError("eligibleLocalDevice threw for name=${node.name.take(80)}", t)
                }
                if (eligible) {
                    assertTrue("kind", node.kind == NodeKind.SWITCH || node.kind == NodeKind.SCENE)
                    assertTrue("name blank", node.name.isNotBlank())
                    assertTrue("id blank", node.id.isNotBlank())
                    assertTrue("name length", node.name.length <= 80)
                    assertTrue("id length", node.id.length <= 255)
                    assertFalse("name control/format", node.name.any { it.isISOControl() || it.category == CharCategory.FORMAT })
                    assertFalse("id control/format", node.id.any { it.isISOControl() || it.category == CharCategory.FORMAT })
                    assertFalse("group", node.state["group"] == "true")
                    assertTrue("state", node.state["state"] !in setOf("unavailable", "unknown"))
                    when (node.protocol) {
                        WorldProtocol.HOME_ASSISTANT -> {
                            assertEquals("ha", node.adapterId)
                            when (node.kind) {
                                NodeKind.SWITCH -> {
                                    assertTrue("switch id regex: ${node.id}", T41_SWITCH_ID.matches(node.id))
                                    assertTrue("switch state", node.state["state"] in setOf("on", "off"))
                                }
                                NodeKind.SCENE -> assertTrue("scene id regex: ${node.id}", T41_SCENE_ID.matches(node.id))
                                else -> fail("unexpected HA kind")
                            }
                        }
                        WorldProtocol.MQTT -> {
                            assertEquals("mqtt", node.adapterId)
                            assertEquals(NodeKind.SWITCH, node.kind)
                        }
                        WorldProtocol.WEBHOOK -> {
                            assertEquals("webhook", node.adapterId)
                            assertEquals(NodeKind.SCENE, node.kind)
                        }
                        else -> fail("BLE/NFC cannot be eligible local device")
                    }
                }
            }
        }

        // Explicit boundary value assertions.
        val fan = PhysicalNode("fan.study", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.SWITCH,
            "书房风扇", mapOf("state" to "on"), 7L)
        assertTrue(fan.eligibleLocalDevice(listOf(fan)))
        val onPlan = localDevicePlan("打开书房风扇", listOf(fan))
        assertNotNull(onPlan)
        assertEquals("on", onPlan!!.action.verb)
        val reversePlan = localDevicePlan("请帮我把书房风扇关掉！", listOf(fan))
        assertNotNull(reversePlan)
        assertEquals("off", reversePlan!!.action.verb)

        val scene = PhysicalNode("scene.movie", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.SCENE,
            "电影模式", emptyMap(), 9L)
        assertTrue(scene.eligibleLocalDevice(listOf(scene)))
        val sceneOn = localDevicePlan("打开电影模式", listOf(scene))
        assertNotNull(sceneOn)
        assertEquals("on", sceneOn!!.action.verb)
        assertNull(localDevicePlan("关闭电影模式", listOf(scene)))

        val mqttSwitch = PhysicalNode("desk_fan", "mqtt", WorldProtocol.MQTT, NodeKind.SWITCH,
            "书桌风扇", mapOf("state" to "on"), 3L)
        assertTrue(mqttSwitch.eligibleLocalDevice(listOf(mqttSwitch)))
        assertNotNull(localDevicePlan("打开书桌风扇", listOf(mqttSwitch)))
        assertFalse(mqttSwitch.copy(id = "i".repeat(256)).eligibleLocalDevice(listOf(mqttSwitch.copy(id = "i".repeat(256)))))

        val hookScene = PhysicalNode("primary", "webhook", WorldProtocol.WEBHOOK, NodeKind.SCENE,
            "晚安场景", mapOf("method" to "POST"), 4L)
        assertTrue(hookScene.eligibleLocalDevice(listOf(hookScene)))
        assertNotNull(localDevicePlan("打开晚安场景", listOf(hookScene)))

        val lock = fan.copy(id = "switch.lock", name = "走廊门锁")
        assertFalse(lock.eligibleLocalDevice(listOf(lock)))
        assertNull(localDevicePlan("打开走廊门锁", listOf(lock)))

        val generic = fan.copy(id = "switch.all", name = "全屋风扇")
        assertFalse(generic.eligibleLocalDevice(listOf(generic)))
        assertFalse(fan.copy(name = "书\u200b房风扇").eligibleLocalDevice(listOf(fan.copy(name = "书\u200b房风扇"))))
        assertFalse(fan.copy(name = "风".repeat(81)).eligibleLocalDevice(listOf(fan.copy(name = "风".repeat(81)))))
        assertFalse(fan.copy(state = mapOf("state" to "on", "group" to "true"))
            .eligibleLocalDevice(listOf(fan.copy(state = mapOf("state" to "on", "group" to "true")))))
        assertFalse(fan.copy(state = mapOf("state" to "unknown"))
            .eligibleLocalDevice(listOf(fan.copy(state = mapOf("state" to "unknown")))))
        assertFalse(fan.copy(id = "switch.Office").eligibleLocalDevice(listOf(fan.copy(id = "switch.Office"))))

        val paddedDuplicate = listOf(fan, fan.copy(id = "fan.other", name = " 书房风扇 "))
        assertFalse(fan.eligibleLocalDevice(paddedDuplicate))
        assertFalse(paddedDuplicate[1].eligibleLocalDevice(paddedDuplicate))
        val identicalDuplicate = listOf(fan, fan.copy())
        assertFalse(fan.eligibleLocalDevice(identicalDuplicate))
    }

    @Test
    fun dispatcherAndDescribeAction_processModelReplyFuzz() = runTest {
        val rnd = Random(0xD15A_7C4)
        val haNodes = listOf(
            PhysicalNode("switch.office", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.SWITCH,
                "书房插座", mapOf("state" to "on"), 0L),
            PhysicalNode("scene.movie", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.SCENE,
                "电影模式", emptyMap(), 0L),
            PhysicalNode("light.living", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.LIGHT,
                "客厅灯", mapOf("state" to "off"), 0L),
            PhysicalNode("switch.door", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.SWITCH,
                "走廊门锁", mapOf("state" to "on"), 0L),
            PhysicalNode("switch.ghost", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.SWITCH,
                "幽灵开关", mapOf("state" to "unknown"), 0L)
        )
        val mqttNodes = listOf(
            PhysicalNode("desk_fan", "mqtt", WorldProtocol.MQTT, NodeKind.SWITCH,
                "书桌风扇", mapOf("state" to "on"), 0L)
        )
        val hookNodes = listOf(
            PhysicalNode("primary", "webhook", WorldProtocol.WEBHOOK, NodeKind.SCENE,
                "晚安场景", mapOf("method" to "POST"), 0L)
        )
        val haAdapter = T41Adapter("ha", WorldProtocol.HOME_ASSISTANT, haNodes)
        val mqttAdapter = T41Adapter("mqtt", WorldProtocol.MQTT, mqttNodes)
        val hookAdapter = T41Adapter("webhook", WorldProtocol.WEBHOOK, hookNodes)
        val adapters = listOf(haAdapter, mqttAdapter, hookAdapter)
        val world = WorldHub(adapters)
        world.refreshNodes()
        val nodes = world.nodes.value
        assertEquals(7, nodes.size)
        val (dispatcher, comfort) = t41NewDispatcher(world)

        val refs = listOf(
            "switch.office" to "ha", "scene.movie" to "ha", "light.living" to "ha",
            "switch.door" to "ha", "desk_fan" to "mqtt", "primary" to "webhook",
            "书房插座" to "", "书桌风扇" to "mqtt", "不存在" to "ha", "" to ""
        )
        val kindChoices = listOf("node", "comfort", "dnd", "media", "volume", "schedule", "NODE", "weird", "")
        val verbChoices = listOf(
            "on", "off", "turn_on", "turn_off", "ON", "toggle", "priority", "alarms", "none",
            "off", "restore", "pause", "play", "next", "previous", "mute", "set", "alarm",
            "timer", "calendar", "open", "", "乱码"
        )
        val channelChoices = listOf("music", "ring", "notification", "alarm", "other", "", "MUSIC")
        val floatTokens = listOf("0", "0.36", "0.6", "0.7", "1", "-0.1", "1e39", "1e-45", "NaN", "Infinity", "\"NaN\"", "null")
        val intTokens = listOf("0", "8", "23", "24", "59", "60", "-1", "2147483647", "-2147483648", "999999999999")
        val titleChoices = listOf("晨间闹钟", "a".repeat(81), "bad\u0000title", "line\ntitle", "\u202etitle", "😀标题", "")
        val userChoices = listOf(
            "有点暗", "开灯", "关灯", "关闭护眼", "开启勿扰", "请勿开启勿扰", "不要关闭客厅灯",
            "如何关闭客厅灯？", "他说关闭护眼", "你好", "打开客厅灯", "关闭客厅灯",
            "打开书房风扇", "关掉所有灯", "\u0000", "😀", "שלום", "a".repeat(500), ""
        )

        fun actionJson(iteration: Int): String {
            if (iteration % 41 == 40) {
                val depth = 64
                return "{\"kind\":\"comfort\",\"x\":" + "[".repeat(depth) + "0" + "]".repeat(depth) + "}"
            }
            if (iteration % 53 == 52) {
                return listOf(
                    "{\"kind\":", "\"kind\":\"node\"", "{", "[]", "null", "{\"kind\":\"node\",\"verb\":}",
                    "\u0000\u0001", "{\"kind\":\"node\",\"warmth\":1e999}"
                )[rnd.nextInt(8)]
            }
            val kind = kindChoices[rnd.nextInt(kindChoices.size)]
            return when (kind.lowercase()) {
                "node" -> {
                    val ref = refs[rnd.nextInt(refs.size)]
                    val nodeId = when (rnd.nextInt(5)) {
                        0 -> ref.first
                        1 -> "客厅灯"
                        2 -> "电影模式"
                        3 -> ref.first.uppercase()
                        else -> ""
                    }
                    val adapterId = when (rnd.nextInt(4)) {
                        0 -> ref.second
                        1 -> ""
                        2 -> "ha"
                        else -> "mqtt"
                    }
                    val verb = listOf("on", "off", "turn_on", "turn_off", "ON", "toggle", "", "乱码")[rnd.nextInt(8)]
                    "{\"kind\":${t41JsonEscape(kind)},\"nodeId\":${t41JsonEscape(nodeId)}," +
                        "\"adapterId\":${t41JsonEscape(adapterId)},\"verb\":${t41JsonEscape(verb)}}"
                }
                "comfort" -> "{\"kind\":${t41JsonEscape(kind)},\"verb\":${t41JsonEscape(verbChoices[rnd.nextInt(verbChoices.size)])}," +
                    "\"warmth\":${floatTokens[rnd.nextInt(floatTokens.size)]},\"dim\":${floatTokens[rnd.nextInt(floatTokens.size)]}}"
                "dnd" -> "{\"kind\":${t41JsonEscape(kind)},\"verb\":${t41JsonEscape(verbChoices[rnd.nextInt(verbChoices.size)])}}"
                "media" -> "{\"kind\":${t41JsonEscape(kind)},\"verb\":${t41JsonEscape(verbChoices[rnd.nextInt(verbChoices.size)])}}"
                "volume" -> "{\"kind\":${t41JsonEscape(kind)},\"verb\":${t41JsonEscape(verbChoices[rnd.nextInt(verbChoices.size)])}," +
                    "\"channel\":${t41JsonEscape(channelChoices[rnd.nextInt(channelChoices.size)])}," +
                    "\"fraction\":${floatTokens[rnd.nextInt(floatTokens.size)]}}"
                "schedule" -> "{\"kind\":${t41JsonEscape(kind)},\"verb\":${t41JsonEscape(verbChoices[rnd.nextInt(verbChoices.size)])}," +
                    "\"hour\":${intTokens[rnd.nextInt(intTokens.size)]},\"minute\":${intTokens[rnd.nextInt(intTokens.size)]}," +
                    "\"seconds\":${intTokens[rnd.nextInt(intTokens.size)]},\"title\":${t41JsonEscape(titleChoices[rnd.nextInt(titleChoices.size)])}}"
                else -> "{\"kind\":${t41JsonEscape(kind)},\"verb\":${t41JsonEscape(verbChoices[rnd.nextInt(verbChoices.size)])}}"
            }
        }

        repeat(300) { iteration ->
            val raw = StringBuilder()
            if (iteration % 7 == 0) raw.append(t41JsonEscape(userChoices[rnd.nextInt(userChoices.size)]).take(40))
            val tagCount = rnd.nextInt(0, 5)
            repeat(tagCount) { t ->
                if ((t + iteration) % 5 == 0) {
                    raw.append(listOf("prefix ", "```json\n", "  ", "\u0000", "😀", "שלום", "../")[rnd.nextInt(7)])
                }
                raw.append("<world_action>")
                raw.append(actionJson(iteration * 7 + t))
                raw.append("</world_action>")
            }
            if (iteration % 19 == 18) {
                raw.append("<world_action>")
                raw.append(actionJson(iteration))
            }
            if (iteration % 23 == 22) raw.append("</world_action>")
            if (iteration % 29 == 28) raw.append("x".repeat(2048))
            val rawReply = raw.toString()
            val userText = userChoices[rnd.nextInt(userChoices.size)]

            val comfortBefore = comfort.state.value
            val callsBefore = adapters.sumOf { it.calls.size }
            val result = try {
                dispatcher.processModelReply(userText, rawReply)
            } catch (t: Throwable) {
                throw AssertionError(
                    "processModelReply threw iteration=$iteration user=${userText.take(60)} raw=${rawReply.take(160)}", t
                )
            }
            assertNotNull(result)
            assertTrue("cleaned text cannot grow", result.cleanedText.length <= rawReply.length)
            assertTrue("processModelReply must not execute adapters", adapters.sumOf { it.calls.size } == callsBefore)
            assertEquals("processModelReply must not execute comfort", comfortBefore, comfort.state.value)

            result.suggestion?.let { sug ->
                assertTrue("suggestion label nonblank", sug.label.isNotBlank())
                val action = sug.action
                when (action.kind) {
                    "node" -> {
                        assertTrue("node suggestion verb", action.verb in setOf("on", "off"))
                        val target = nodes.singleOrNull { it.id == action.nodeId && it.adapterId == action.adapterId }
                        assertNotNull("node suggestion target must exist", target)
                        assertTrue("node suggestion target must be eligible", target!!.eligibleLocalDevice(nodes))
                    }
                    "comfort" -> assertTrue("comfort verb", action.verb in setOf("on", "off", "reset"))
                    "dnd" -> assertTrue("dnd verb", action.verb in setOf("priority", "alarms", "none", "off", "restore"))
                    "media" -> assertTrue("media verb", action.verb in setOf("pause", "play", "next", "previous", "play_pause"))
                    "volume" -> assertTrue("volume verb", action.verb in setOf("mute", "restore", "set"))
                    "schedule" -> assertTrue("schedule verb", action.verb in setOf("alarm", "timer", "calendar"))
                    else -> fail("unexpected suggestion kind=${action.kind}")
                }
            }
            result.confirmation?.let { confirmation ->
                assertTrue("confirmation must not be empty", confirmation.options.isNotEmpty())
                assertTrue("confirmation options must be lights", confirmation.options.all { it.kind == NodeKind.LIGHT })
                assertTrue("confirmation options must be controllable", confirmation.options.all { it.canControlLight() })
                assertEquals(confirmation.options.size, confirmation.options.distinct().size)
            }

            // Direct describeAction fuzz with extreme floats/ints/Unicode.
            val draft = SunaroActionDraft(
                kind = kindChoices[rnd.nextInt(kindChoices.size)],
                verb = verbChoices[rnd.nextInt(verbChoices.size)],
                channel = channelChoices[rnd.nextInt(channelChoices.size)],
                fraction = listOf(
                    0f, 1f, -0f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
                    Float.MIN_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, rnd.nextFloat(), -rnd.nextFloat()
                )[rnd.nextInt(11)],
                warmth = listOf(
                    0f, 0.6f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
                    Float.MIN_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, rnd.nextFloat() * 2 - 1
                )[rnd.nextInt(9)],
                dim = listOf(
                    0f, 0.7f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
                    Float.MIN_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, rnd.nextFloat() * 2 - 1
                )[rnd.nextInt(9)],
                nodeId = listOf("light.living", "switch.office", "scene.movie", "desk_fan", "primary", "", "\u0000", "😀")[rnd.nextInt(8)],
                adapterId = listOf("ha", "mqtt", "webhook", "", "HA")[rnd.nextInt(5)],
                hour = listOf(Int.MIN_VALUE, -1, 0, 23, 24, 59, 60, Int.MAX_VALUE)[rnd.nextInt(8)],
                minute = listOf(Int.MIN_VALUE, -1, 0, 59, 60, Int.MAX_VALUE)[rnd.nextInt(6)],
                seconds = listOf(Int.MIN_VALUE, -1, 4, 5, 86400, 86401, Int.MAX_VALUE)[rnd.nextInt(7)],
                title = titleChoices[rnd.nextInt(titleChoices.size)]
            )
            val described = try {
                describeAction(draft, nodes)
            } catch (t: Throwable) {
                throw AssertionError("describeAction threw for kind=${draft.kind} titleLen=${draft.title.length}", t)
            }
            if (draft.kind == "schedule" && (draft.title.length > 80 || draft.title.any { it.isISOControl() })) {
                assertNull("unsafe schedule title must be rejected", described)
            }
            if (described != null) {
                assertTrue("described label nonblank", described.label.isNotBlank())
                val rechecked = describeAction(described.action, nodes)
                assertNotNull("description must remain resolvable", rechecked)
                val again = rechecked!!
                assertEquals("description label must be stable", described.label, again.label)
                assertEquals("description connection must be stable", described.connection, again.connection)
            }
        }
    }

    @Test
    fun worldConfigRepository_stateMachineFuzz() {
        val rnd = Random(0xC0F1_6A)
        val dir = Files.createTempDirectory("sunaro_fuzz_t41_repo_").toFile()
        try {
            val store = JsonStore(dir)
            val repo = WorldConfigRepository(store)
            val vault = mutableMapOf<String, String>()

            fun lamp(conn: Long, id: String = "light.desk", name: String = "书桌灯"): PhysicalNode =
                PhysicalNode(id, "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.LIGHT, name,
                    mapOf("state" to "off"), conn)

            var lastReloadCheck = -1L
            repeat(240) { iteration ->
                val before = repo.current()
                when (iteration % 6) {
                    0 -> {
                        val enabled = rnd.nextBoolean()
                        val address = listOf(
                            "https://fixture.invalid", "https://other.invalid",
                            "https://fixture.invalid/", "http://plaintext.invalid", ""
                        )[rnd.nextInt(5)]
                        val stageMode = rnd.nextInt(3) // 0 null, 1 ok, 2 fail
                        val failRemove = rnd.nextBoolean()
                        val expected = if (rnd.nextInt(6) == 0) HomeAssistantConfig() else before.homeAssistant
                        val stage: ((String) -> Boolean)? = when (stageMode) {
                            0 -> null
                            1 -> { slot -> vault[slot] = "home-token"; true }
                            else -> { _ -> false }
                        }
                        val discard: (String) -> Unit = { slot -> if (!failRemove) vault.remove(slot) }
                        val saved = try {
                            repo.saveHomeAssistant(enabled, address, stage, discard, expected)
                        } catch (t: Throwable) {
                            throw AssertionError("saveHomeAssistant threw iteration=$iteration", t)
                        }
                        if (expected !== before.homeAssistant) {
                            assertFalse("stale expected must fail", saved)
                            assertSame(before, repo.current())
                        } else if (!saved) {
                            assertSame("failed save must not mutate config", before, repo.current())
                        } else {
                            val after = repo.current()
                            assertEquals(enabled, after.homeAssistant.enabled)
                            if (stageMode == 0 && address.trimEnd('/') != before.homeAssistant.baseUrl.trimEnd('/')) {
                                assertEquals(before.homeAssistant.baseUrl, after.homeAssistant.baseUrl)
                            } else {
                                assertEquals(address, after.homeAssistant.baseUrl)
                            }
                            if (stage != null) {
                                assertEquals("home-token", vault[after.homeAssistant.slot])
                                assertNotEquals(before.homeAssistant.slot, after.homeAssistant.slot)
                            }
                            assertNull("home change clears default lamp", after.defaultLamp)
                            assertFalse("old snapshot no longer current", repo.stillCurrent(before.homeAssistant))
                        }
                    }
                    1 -> {
                        val stale = rnd.nextInt(5) == 0
                        val expected = if (stale) HomeAssistantConfig() else before.homeAssistant
                        val failRemove = rnd.nextInt(4) == 0
                        val result = try {
                            repo.disconnectHome(expected) { slot ->
                                if (failRemove) false else { vault.remove(slot); true }
                            }
                        } catch (t: Throwable) {
                            throw AssertionError("disconnectHome threw iteration=$iteration", t)
                        }
                        if (stale) {
                            assertFalse(result)
                            assertSame(before, repo.current())
                        } else {
                            assertEquals(!failRemove, result)
                            val after = repo.current()
                            assertFalse(after.homeAssistant.enabled)
                            assertEquals("", after.homeAssistant.baseUrl)
                            assertNull(after.defaultLamp)
                            assertNotEquals(before.homeAssistant.slot, after.homeAssistant.slot)
                        }
                    }
                    2 -> {
                        val conn = before.homeAssistant.connection
                        val node: PhysicalNode? = when (rnd.nextInt(5)) {
                            0 -> null
                            1 -> lamp(conn, name = "全屋灯")
                            2 -> lamp(conn).copy(adapterId = "mqtt")
                            3 -> lamp(conn).copy(state = mapOf("state" to "unavailable"))
                            else -> lamp(conn, id = "light.desk", name = "书桌灯")
                        }
                        val nodes = if (node == null) emptyList() else listOf(node)
                        val saved = try {
                            repo.saveDefaultLamp(node, nodes)
                        } catch (t: Throwable) {
                            throw AssertionError("saveDefaultLamp threw iteration=$iteration", t)
                        }
                        val after = repo.current()
                        if (saved) {
                            if (node == null) assertNull(after.defaultLamp)
                            else assertEquals(DefaultLamp(node.id, node.name), after.defaultLamp)
                        } else {
                            assertEquals(before.defaultLamp, after.defaultLamp)
                        }
                    }
                    3 -> {
                        val stale = rnd.nextInt(8) == 0
                        val expected = if (stale) MqttConfig() else before.mqtt
                        val input = expected.copy(
                            enabled = rnd.nextBoolean(),
                            host = listOf("broker.example", "127.0.0.1", "", "bad host", "a/b", "a@b")[rnd.nextInt(6)],
                            port = listOf(Int.MIN_VALUE, -1, 0, 1883, 8883, 65535, 65536)[rnd.nextInt(7)],
                            useTls = rnd.nextBoolean(),
                            username = listOf("", "guest", " ", "gu est")[rnd.nextInt(4)],
                            topicPrefix = listOf("sunaro", "/sunaro/", "", "#bad", "a/b", "sunaro")[rnd.nextInt(6)]
                        )
                        val password = listOf("", "secret", "p@ss")[rnd.nextInt(3)]
                        val failStage = rnd.nextInt(5) == 0
                        val failRemove = rnd.nextInt(5) == 0
                        val stage: (String, String) -> Boolean = { slot, value ->
                            if (failStage) false else { vault[slot] = value; true }
                        }
                        val remove: (String) -> Boolean = { slot ->
                            if (failRemove) false else { vault.remove(slot); true }
                        }
                        val status = try {
                            repo.saveMqtt(expected, input, password, stage, remove)
                        } catch (t: Throwable) {
                            throw AssertionError("saveMqtt threw iteration=$iteration", t)
                        }
                        if (expected !== before.mqtt) {
                            assertEquals(ProtocolSave.FAILED, status)
                            assertSame(before, repo.current())
                        } else if (status != ProtocolSave.SAVED) {
                            assertSame("failed mqtt save must not mutate config", before, repo.current())
                        } else {
                            val after = repo.current()
                            assertEquals(input.enabled, after.mqtt.enabled)
                            assertEquals(input.host, after.mqtt.host)
                            assertEquals(input.port, after.mqtt.port)
                            assertEquals(input.useTls, after.mqtt.useTls)
                            assertEquals(input.username, after.mqtt.username)
                            assertEquals(input.topicPrefix, after.mqtt.topicPrefix)
                            assertNotEquals(before.mqtt.slot, before.mqtt.slot + "_never")
                            if (after.mqtt.enabled || password.isNotEmpty()) {
                                assertEquals(ProtocolSave.SAVED, after.mqtt.checkConnection(after.mqtt.authenticated == true))
                            }
                            if (after.mqtt.authenticated == true) {
                                assertTrue("authenticated mqtt slot must hold a secret", !vault[after.mqtt.slot].isNullOrEmpty())
                            }
                        }
                    }
                    4 -> {
                        val stale = rnd.nextInt(8) == 0
                        val expected = if (stale) WebhookConfig() else before.webhook
                        val endpoints = when (rnd.nextInt(6)) {
                            0 -> expected.endpoints
                            1 -> emptyList()
                            2 -> listOf(WebhookNodeSpec("primary", "Scene", "https://example.org/scene"))
                            3 -> listOf(WebhookNodeSpec("primary", "Scene", "http://plaintext.example/scene"))
                            4 -> listOf(
                                WebhookNodeSpec("a", "A", "https://example.org/a"),
                                WebhookNodeSpec("b", "B", "https://example.org/b")
                            )
                            else -> listOf(WebhookNodeSpec("primary", "Scene", "https://example.org/scene#frag"))
                        }
                        val input = expected.copy(enabled = rnd.nextBoolean(), endpoints = endpoints)
                        val token = listOf(
                            "", "sample-token", "bad token", "line\nbreak", "x".repeat(8193), "é"
                        )[rnd.nextInt(6)]
                        val failStage = rnd.nextInt(5) == 0
                        val failRemove = rnd.nextInt(5) == 0
                        val stage: (String, String) -> Boolean = { slot, value ->
                            if (failStage) false else { vault[slot] = value; true }
                        }
                        val remove: (String) -> Boolean = { slot ->
                            if (failRemove) false else { vault.remove(slot); true }
                        }
                        val status = try {
                            repo.saveHook(expected, input, token, stage, remove)
                        } catch (t: Throwable) {
                            throw AssertionError("saveHook threw iteration=$iteration", t)
                        }
                        if (!validHookToken(token)) {
                            assertEquals(ProtocolSave.INVALID, status)
                            assertSame(before, repo.current())
                        } else if (expected !== before.webhook) {
                            assertEquals(ProtocolSave.FAILED, status)
                            assertSame(before, repo.current())
                        } else if (status != ProtocolSave.SAVED) {
                            assertSame("failed hook save must not mutate config", before, repo.current())
                        } else {
                            val after = repo.current()
                            assertEquals(input.enabled, after.webhook.enabled)
                            assertEquals(input.endpoints, after.webhook.endpoints)
                            if (after.webhook.enabled) {
                                val endpoint = after.webhook.endpoints.singleOrNull()
                                assertNotNull("enabled webhook must have single endpoint", endpoint)
                                assertNotNull("enabled webhook must be secure https", secureHook(endpoint!!.url))
                            }
                            if (after.webhook.endpoints.isNotEmpty()) {
                                assertEquals(input.endpoints, after.webhook.endpoints)
                            }
                            if (after.webhook.authenticated == true) {
                                val stored = vault[after.webhook.slot]
                                assertTrue("authenticated webhook slot must hold valid token", stored != null && validHookToken(stored))
                            }
                        }
                    }
                    else -> {
                        val mode = rnd.nextInt(6)
                        val result = try {
                            when (mode) {
                                0 -> repo.update { it.copy(ble = it.ble.copy(enabled = !it.ble.enabled)) }
                                1 -> repo.update { it.copy(homeAssistant = it.homeAssistant.copy(enabled = !it.homeAssistant.enabled)) }
                                2 -> repo.update { it.copy(defaultLamp = DefaultLamp("x", "y")) }
                                3 -> repo.update { it.copy(mqtt = it.mqtt.copy(host = "evil.example")) }
                                4 -> repo.update { it.copy(webhook = it.webhook.copy(enabled = !it.webhook.enabled)) }
                                else -> repo.update { it }
                            }
                        } catch (e: IllegalArgumentException) {
                            if (mode == 0 || mode == 5) throw AssertionError("safe update must not throw", e)
                            assertSame("rejected update must not mutate config", before, repo.current())
                            true
                        } catch (t: Throwable) {
                            throw AssertionError("update threw unexpected for mode=$mode", t)
                        }
                        val after = repo.current()
                        if (mode == 0 || mode == 5) {
                            assertTrue("safe update should succeed", result)
                            assertEquals(if (mode == 0) !before.ble.enabled else before.ble.enabled, after.ble.enabled)
                            assertEquals(before.homeAssistant, after.homeAssistant)
                            assertEquals(before.mqtt, after.mqtt)
                            assertEquals(before.webhook, after.webhook)
                            assertEquals(before.defaultLamp, after.defaultLamp)
                        } else {
                            assertSame(before, after)
                            assertSame(before.homeAssistant, after.homeAssistant)
                            assertEquals(before.mqtt, after.mqtt)
                            assertEquals(before.webhook, after.webhook)
                            assertEquals(before.defaultLamp, after.defaultLamp)
                        }
                    }
                }

                if (iteration % 24 == 23) {
                    val reloaded = WorldConfigRepository(JsonStore(dir))
                    assertTrue(
                        "persisted config must match in-memory config iteration=$iteration",
                        t41SamePersisted(repo.current(), reloaded.current())
                    )
                    lastReloadCheck = iteration.toLong()
                }
                if (repo.current().mqtt.authenticated == true) {
                    assertTrue("mqtt auth secret missing at iteration=$iteration",
                        !vault[repo.current().mqtt.slot].isNullOrEmpty())
                }
                if (repo.current().webhook.authenticated == true) {
                    val stored = vault[repo.current().webhook.slot]
                    assertTrue("webhook auth secret missing/invalid at iteration=$iteration",
                        stored != null && validHookToken(stored))
                }
            }
            assertTrue("reload check did not run", lastReloadCheck >= 0)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun worldHub_refreshAndDispatchFuzz() = runTest {
        val rnd = Random(0x574F_524C)
        val protocols = WorldProtocol.values().toList()
        val issues = DiscoveryIssue.values().toList()
        var refreshCount = 0
        var dispatchCount = 0

        repeat(220) { iteration ->
            val protocol = protocols[rnd.nextInt(protocols.size)]
            val adapter = T41Adapter("adapter-$iteration", protocol)
            val mode = rnd.nextInt(10)
            val expectedNodes = if (mode < 5) {
                listOf(
                    PhysicalNode(
                        "n$iteration", adapter.id, protocol,
                        NodeKind.values()[rnd.nextInt(NodeKind.values().size)],
                        "设备$iteration", mapOf("state" to "on"), iteration.toLong()
                    )
                )
            } else emptyList()
            adapter.items = expectedNodes
            var issue: DiscoveryIssue? = null
            when (mode) {
                5 -> {
                    issue = issues[rnd.nextInt(issues.size)]
                    adapter.failWith = issue
                }
                6 -> adapter.failException = java.io.IOException("boom-$iteration")
                7 -> adapter.failError = AssertionError("error-$iteration")
            }

            val hub = WorldHub(listOf(adapter))
            val thrown = runCatching { hub.refreshNodes() }
            if (adapter.failError != null) {
                assertTrue("adapter Error should propagate from refresh", thrown.isFailure)
                assertFalse("loading flag must reset after Error", hub.discovery.value.loading)
                assertTrue("nodes remain empty after failed refresh", hub.nodes.value.isEmpty())
            } else {
                val result = try {
                    thrown.getOrThrow()
                } catch (t: Throwable) {
                    throw AssertionError("refreshNodes threw unexpectedly iteration=$iteration", t)
                }
                refreshCount++
                if (adapter.failWith != null || adapter.failException != null) {
                    assertTrue("failed refresh must return empty", result.isEmpty())
                    assertTrue("failed refresh must clear nodes", hub.nodes.value.isEmpty())
                    assertFalse("loading must be false after failure", hub.discovery.value.loading)
                    val expectedIssue = issue ?: DiscoveryIssue.CONNECTION
                    assertEquals(expectedIssue, hub.discovery.value.failures[protocol])
                    if (protocol == WorldProtocol.HOME_ASSISTANT) {
                        assertNotNull("HA failure must map to message", hub.discovery.value.homeAssistantMessage())
                    } else {
                        assertNull("non-HA failure must not produce HA message", hub.discovery.value.homeAssistantMessage())
                    }
                } else {
                    assertEquals(expectedNodes, result)
                    assertEquals(expectedNodes, hub.nodes.value)
                    assertTrue("successful refresh clears failures", hub.discovery.value.failures.isEmpty())
                    assertFalse("loading must be false after success", hub.discovery.value.loading)
                    assertNull("successful refresh has no message", hub.discovery.value.homeAssistantMessage())
                }
            }

            // dispatch fuzz
            val missing = rnd.nextInt(5) == 0
            val targetId = if (missing) "missing-${iteration}" else adapter.id
            val action = WorldAction(
                nodeId = "n$iteration",
                verb = if (rnd.nextBoolean()) "on" else "off",
                params = mapOf(HOME_CONNECTION to if (rnd.nextBoolean()) iteration.toString() else "not-a-long")
            )
            val performMode = rnd.nextInt(5)
            when (performMode) {
                0 -> adapter.performResult = ActuatorResult.Done("done")
                1 -> adapter.performResult = ActuatorResult.Failed("failed")
                2 -> adapter.performResult = ActuatorResult.Unavailable("unavailable")
                3 -> adapter.performError = java.io.IOException("dispatch-boom")
                else -> adapter.performError = AssertionError("dispatch-error")
            }
            val callsBefore = adapter.calls.size
            val dispatchResult = try {
                hub.dispatch(targetId, action)
            } catch (t: Throwable) {
                throw AssertionError("dispatch threw unexpectedly iteration=$iteration", t)
            }
            dispatchCount++
            if (missing) {
                assertTrue(dispatchResult is ActuatorResult.Unavailable)
                assertTrue((dispatchResult as ActuatorResult.Unavailable).reason.contains(targetId))
                assertEquals("missing adapter must not be invoked", callsBefore, adapter.calls.size)
            } else {
                assertEquals("adapter must be invoked once", callsBefore + 1, adapter.calls.size)
                if (adapter.performError != null) {
                    assertTrue("adapter exception must map to Failed: $dispatchResult", dispatchResult is ActuatorResult.Failed)
                } else {
                    assertEquals(adapter.performResult, dispatchResult)
                }
            }
        }
        assertEquals(220, dispatchCount)
        assertTrue("expected successful refresh iterations", refreshCount > 0)
    }
}

private fun String.escapeForLog(): String = buildString {
    for (c in this@escapeForLog) {
        when {
            c == '\u0000' -> append("\\0")
            c.isISOControl() -> append("\\u%04x".format(c.code))
            c.category == CharCategory.FORMAT -> append("<format>")
            else -> append(c)
        }
    }
}
