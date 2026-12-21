// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.actuator.ActuatorResult
import io.sunaro.app.core.actuator.CapabilityTier
import io.sunaro.app.core.plugin.PluginCategory
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.world.HOME_CONNECTION
import io.sunaro.app.core.world.MqttConfig
import io.sunaro.app.core.world.MqttNodeSpec
import io.sunaro.app.core.world.NfcConfig
import io.sunaro.app.core.world.NfcTagBinding
import io.sunaro.app.core.world.NodeKind
import io.sunaro.app.core.world.ProtocolSave
import io.sunaro.app.core.world.WebhookConfig
import io.sunaro.app.core.world.WebhookNodeSpec
import io.sunaro.app.core.world.WorldAction
import io.sunaro.app.core.world.WorldConfig
import io.sunaro.app.core.world.WorldConfigRepository
import io.sunaro.app.core.world.WorldProtocol
import io.sunaro.app.core.world.checkConnection
import io.sunaro.app.core.world.secureHook
import io.sunaro.app.core.world.validHookToken
import io.sunaro.app.plugins.world.HomeAssistantAdapter
import io.sunaro.app.plugins.world.MqttAdapter
import io.sunaro.app.plugins.world.WebhookAdapter
import io.sunaro.app.plugins.world.WorldPlugin
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.file.Files
import java.util.Locale
import kotlin.random.Random

private val T42_TOKENS = listOf(
    "", "a", "Z", "0", ".", "..", "../", "../../etc/passwd", "/", "\\",
    " ", "\t", "\n", "\r", "\u0000", "\u0001", "\u0007", "\u001B", "\u001F",
    "\u007F", "\u0080", "\u009F", "\u200B", "\u202E", "\uD800", "\uDFFF", "\uFFFD",
    "中", "文", "😀", "עברית", "مرحبا",
    "\"", "'", "{", "}", "[", "]", ":", ",", ";", "=", "%", "@", "?", "#", "+", "$",
    "NaN", "Infinity", "-Infinity", "9223372036854775807", "-9223372036854775808",
    "4.9E-324", "1.7976931348623157E308",
    "{\"a\":{\"b\":[1,2,3]}}", "{\"a\":", "[[[[[[[[[[[[[[[[", "a,b;c=d",
    "http://example.com", "https://", "https://example.com/hook", "file:///etc/passwd",
    "javascript:alert(1)", "user@example.com", "text/plain; charset=utf-8",
    "#+/\r\n", "## heading\n- item", "2024-13-45T99:99:99Z", "\$SYS/broker",
    "topic/#", "topic/+", "a\u0000b"
)

private fun t42Esc(s: String, max: Int = 140): String {
    val sb = StringBuilder()
    for (c in s.take(max)) {
        when {
            c == '\u0000' -> sb.append("\\0")
            c == '\n' -> sb.append("\\n")
            c == '\r' -> sb.append("\\r")
            c == '\t' -> sb.append("\\t")
            c.code < 0x20 || c.code == 0x7F -> sb.append("\\u").append(c.code.toString(16).padStart(4, '0'))
            else -> sb.append(c)
        }
    }
    if (s.length > max) sb.append("...(+").append(s.length - max).append(")")
    return sb.toString()
}

private fun t42Token(rng: Random, maxParts: Int = 4): String {
    val parts = rng.nextInt(0, maxParts + 1)
    val sb = StringBuilder()
    repeat(parts) { sb.append(T42_TOKENS[rng.nextInt(T42_TOKENS.size)]) }
    return sb.toString()
}

private fun t42MaybeLong(rng: Random, normal: () -> String): String = when (rng.nextInt(120)) {
    0 -> "x".repeat(65535)
    1 -> "x".repeat(65536)
    2 -> "x".repeat(70000)
    3 -> "😀".repeat(16384)
    4 -> "a".repeat(40000) + t42Token(rng, 3)
    5 -> t42Token(rng, 80)
    else -> normal()
}

private fun t42RandomParams(rng: Random, maxEntries: Int = 4): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    repeat(rng.nextInt(0, maxEntries + 1)) {
        out[t42Token(rng, 3)] = if (rng.nextInt(50) == 0) "x".repeat(20000) else t42Token(rng, 4)
    }
    return out
}

private fun t42HasUnpairedSurrogate(s: String): Boolean {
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

private fun t42ValidMqttString(s: String, allowNul: Boolean = false): Boolean {
    if (!allowNul && s.indexOf('\u0000') >= 0) return false
    if (t42HasUnpairedSurrogate(s)) return false
    return s.toByteArray(Charsets.UTF_8).size <= 65535
}

private fun t42ValidPublishCandidate(s: String): Boolean =
    s.isNotBlank() &&
        s.none { it == '+' || it == '#' || it == '\u0000' || it == '\r' || it == '\n' } &&
        !t42HasUnpairedSurrogate(s) &&
        s.toByteArray(Charsets.UTF_8).size <= 65535

private class T42Violations {
    private val counts = LinkedHashMap<String, Int>()
    private val samples = LinkedHashMap<String, MutableList<String>>()

    fun add(category: String, sample: String) {
        counts[category] = (counts[category] ?: 0) + 1
        val list = samples.getOrPut(category) { mutableListOf() }
        if (list.size < 3) list.add(t42Esc(sample, 180))
    }

    fun assertNone(context: String) {
        if (samples.isEmpty()) return
        val message = buildString {
            append(context).append(" fuzz violations (").append(counts.values.sum()).append(" total):")
            counts.forEach { (category, count) ->
                append("\n[").append(category).append("] count=").append(count)
                    .append(" samples=").append(samples[category])
            }
        }
        fail(message)
    }
}

private data class T42MqttStringInfo(
    val declaredLength: Int,
    val bytes: ByteArray,
    val nextOffset: Int,
    val complete: Boolean
)

private fun t42DecodeRemaining(packet: ByteArray, start: Int): Pair<Int, Int>? {
    var multiplier = 1
    var value = 0
    var index = start
    while (true) {
        if (index >= packet.size || index - start >= 4) return null
        val digit = packet[index].toInt() and 0xFF
        index++
        value += (digit and 0x7F) * multiplier
        if ((digit and 0x80) == 0) return value to index
        multiplier *= 128
    }
}

private fun t42ReadMqttString(body: ByteArray, offset: Int): T42MqttStringInfo? {
    if (offset + 2 > body.size) return null
    val len = ((body[offset].toInt() and 0xFF) shl 8) or (body[offset + 1].toInt() and 0xFF)
    val start = offset + 2
    val available = (body.size - start).coerceAtLeast(0)
    val take = minOf(len, available)
    val raw = if (take == 0) ByteArray(0) else body.copyOfRange(start, start + take)
    val complete = len <= available
    val next = if (complete) start + len else body.size
    return T42MqttStringInfo(len, raw, next, complete)
}

private fun t42Repo(name: String): WorldConfigRepository =
    WorldConfigRepository(JsonStore(Files.createTempDirectory(name).toFile()))

private fun t42RepoWithRawConfig(name: String, config: WorldConfig): WorldConfigRepository {
    val dir = Files.createTempDirectory(name).toFile()
    dir.mkdirs()
    val store = JsonStore(dir)
    store.fileFor("world_config").writeText(
        CoreJson.encodeToString(WorldConfig.serializer(), config),
        Charsets.UTF_8
    )
    return WorldConfigRepository(store)
}

private fun t42SaveMqtt(repo: WorldConfigRepository, input: MqttConfig, password: String = ""): ProtocolSave =
    repo.saveMqtt(repo.current().mqtt, input, password, { _, _ -> true }, { _ -> true })

private fun t42SaveHook(repo: WorldConfigRepository, input: WebhookConfig, token: String = ""): ProtocolSave =
    repo.saveHook(repo.current().webhook, input, token, { _, _ -> true }, { _ -> true })

class Fuzz_T42_PluginsWorld_Test {

    @Test
    fun fuzzMqttPacketEncodingAndRemainingLength() {
        val rng = Random(0x4201)
        val violations = T42Violations()
        val repo = t42Repo("t42-mqtt-codec")
        val adapter = MqttAdapter(repo) { null }
        val readLen = MqttAdapter::class.java
            .getDeclaredMethod("readRemainingLength", InputStream::class.java)
            .apply { isAccessible = true }

        repeat(350) { round ->
            val topic = t42MaybeLong(rng) { t42Token(rng, 5) }
            val payload = when (rng.nextInt(8)) {
                0 -> ByteArray(0)
                1 -> ByteArray(1024) { rng.nextInt(256).toByte() }
                else -> t42Token(rng, 5).toByteArray(Charsets.UTF_8)
            }
            val validTopic = t42ValidMqttString(topic)
            val pubRes = runCatching { MqttAdapter.encodePublishPacket(topic, payload) }
            pubRes.onFailure {
                if (validTopic) {
                    violations.add(
                        "publish-encode-throws",
                        "round=$round err=${it::class.java.name}:${it.message} topic=${t42Esc(topic)}"
                    )
                }
            }
            pubRes.onSuccess { packet ->
                if (!validTopic) {
                    violations.add(
                        "publish-accepted-invalid-topic",
                        "round=$round bytes=${topic.toByteArray(Charsets.UTF_8).size} topic=${t42Esc(topic)}"
                    )
                }
                if (packet.isEmpty()) {
                    violations.add("publish-empty-packet", "round=$round")
                } else {
                    val header = packet[0].toInt() and 0xFF
                    if (header != 0x30) {
                        violations.add("publish-fixed-header", "header=0x${header.toString(16)}")
                    }
                    val rem = t42DecodeRemaining(packet, 1)
                    if (rem == null) {
                        violations.add("publish-remaining-length-malformed", "round=$round")
                    } else {
                        val actualBody = packet.size - rem.second
                        if (rem.first != actualBody) {
                            violations.add(
                                "publish-remaining-length-mismatch",
                                "declared=${rem.first} actual=$actualBody"
                            )
                        }
                        val body = packet.copyOfRange(rem.second, packet.size)
                        val ts = t42ReadMqttString(body, 0)
                        if (ts == null) {
                            violations.add(
                                "publish-topic-header-missing",
                                "round=$round bodySize=${body.size}"
                            )
                        } else {
                            val expectedLen = topic.toByteArray(Charsets.UTF_8).size
                            if (ts.declaredLength != expectedLen) {
                                violations.add(
                                    "publish-topic-length-field",
                                    "expected=$expectedLen declared=${ts.declaredLength} topic=${t42Esc(topic)}"
                                )
                            } else if (!ts.complete) {
                                violations.add(
                                    "publish-topic-truncated",
                                    "expected=$expectedLen declared=${ts.declaredLength}"
                                )
                            } else {
                                val decodedTopic = ts.bytes.toString(Charsets.UTF_8)
                                if (decodedTopic != topic) {
                                    violations.add(
                                        "publish-topic-roundtrip",
                                        "expected=${t42Esc(topic)} actual=${t42Esc(decodedTopic)}"
                                    )
                                }
                                val actualPayload = body.copyOfRange(ts.nextOffset, body.size)
                                if (!actualPayload.contentEquals(payload)) {
                                    violations.add(
                                        "publish-payload-roundtrip",
                                        "payloadBytes=${payload.size} actual=${actualPayload.size}"
                                    )
                                }
                                if (topic.contains('\u0000')) {
                                    violations.add(
                                        "publish-topic-nul",
                                        "topic=${t42Esc(topic)} contains forbidden U+0000"
                                    )
                                }
                            }
                        }
                    }
                }
            }

            val clientId = if (rng.nextInt(20) == 0) {
                t42MaybeLong(rng) { t42Token(rng, 2) }
            } else {
                "sunaro-${rng.nextInt(100000)}"
            }
            val username = t42MaybeLong(rng) { t42Token(rng, 3) }
            val password = if (rng.nextBoolean()) "" else t42Token(rng, 3)
            val expectUser = username.isNotEmpty()
            val expectPass = expectUser && password.isNotEmpty()
            val validConnect = t42ValidMqttString(clientId) &&
                (!expectUser || t42ValidMqttString(username)) &&
                (!expectPass || t42ValidMqttString(password, allowNul = true))
            val conRes = runCatching { MqttAdapter.encodeConnectPacket(clientId, username, password) }
            conRes.onFailure {
                if (validConnect) {
                    violations.add(
                        "connect-encode-throws",
                        "round=$round err=${it::class.java.name}:${it.message} user=${t42Esc(username)}"
                    )
                }
            }
            conRes.onSuccess { packet ->
                if (!validConnect) {
                    violations.add(
                        "connect-accepted-invalid",
                        "round=$round client=${t42Esc(clientId)} user=${t42Esc(username)}"
                    )
                }
                if (packet.isEmpty()) {
                    violations.add("connect-empty-packet", "round=$round")
                } else {
                    val header = packet[0].toInt() and 0xFF
                    if (header != 0x10) {
                        violations.add("connect-fixed-header", "header=0x${header.toString(16)}")
                    }
                    val rem = t42DecodeRemaining(packet, 1)
                    if (rem == null) {
                        violations.add("connect-remaining-length-malformed", "round=$round")
                    } else {
                        val actualBody = packet.size - rem.second
                        if (rem.first != actualBody) {
                            violations.add(
                                "connect-remaining-length-mismatch",
                                "declared=${rem.first} actual=$actualBody"
                            )
                        }
                        val body = packet.copyOfRange(rem.second, packet.size)
                        val proto = t42ReadMqttString(body, 0)
                        if (proto == null || !proto.complete) {
                            violations.add("connect-protocol-invalid", "round=$round")
                        } else {
                            if (proto.bytes.toString(Charsets.UTF_8) != "MQTT") {
                                violations.add("connect-protocol-name", "actual=${t42Esc(proto.bytes.toString(Charsets.UTF_8))}")
                            }
                            var off = proto.nextOffset
                            if (off + 4 > body.size) {
                                violations.add("connect-variable-header-truncated", "round=$round")
                            } else {
                                val level = body[off].toInt() and 0xFF
                                val flags = body[off + 1].toInt() and 0xFF
                                if (level != 4) violations.add("connect-protocol-level", "level=$level")
                                if ((flags and 0x01) != 0) violations.add("connect-reserved-flag", "flags=0x${flags.toString(16)}")
                                if ((flags and 0x02) == 0) violations.add("connect-clean-session", "flags=0x${flags.toString(16)}")
                                if ((flags and 0x0C) != 0) violations.add("connect-will-flags", "flags=0x${flags.toString(16)}")
                                if (((flags and 0x80) != 0) != expectUser) {
                                    violations.add("connect-username-flag", "flags=0x${flags.toString(16)} userEmpty=${username.isEmpty()}")
                                }
                                if (((flags and 0x40) != 0) != expectPass) {
                                    violations.add("connect-password-flag", "flags=0x${flags.toString(16)} passEmpty=${password.isEmpty()}")
                                }
                                off += 4
                                val c = t42ReadMqttString(body, off)
                                if (c == null) {
                                    violations.add("connect-clientid-missing", "round=$round")
                                } else {
                                    val expectedClient = clientId.toByteArray(Charsets.UTF_8)
                                    var aligned = true
                                    if (c.declaredLength != expectedClient.size) {
                                        violations.add(
                                            "connect-clientid-length-field",
                                            "expected=${expectedClient.size} declared=${c.declaredLength} client=${t42Esc(clientId)}"
                                        )
                                        aligned = false
                                    }
                                    if (!c.complete) {
                                        violations.add("connect-clientid-truncated", "round=$round")
                                        aligned = false
                                    }
                                    if (aligned) {
                                        if (!c.bytes.contentEquals(expectedClient)) {
                                            violations.add(
                                                "connect-clientid-roundtrip",
                                                "expected=${t42Esc(clientId)} actual=${t42Esc(c.bytes.toString(Charsets.UTF_8))}"
                                            )
                                        }
                                        if (clientId.contains('\u0000')) {
                                            violations.add("connect-clientid-nul", "clientId=${t42Esc(clientId)}")
                                        }
                                        off = c.nextOffset
                                        if (expectUser) {
                                            val u = t42ReadMqttString(body, off)
                                            if (u == null) {
                                                violations.add("connect-username-missing", "round=$round")
                                            } else {
                                                val expectedUser = username.toByteArray(Charsets.UTF_8)
                                                if (u.declaredLength != expectedUser.size) {
                                                    violations.add(
                                                        "connect-username-length-field",
                                                        "expected=${expectedUser.size} declared=${u.declaredLength} user=${t42Esc(username)}"
                                                    )
                                                } else if (!u.complete) {
                                                    violations.add("connect-username-truncated", "round=$round")
                                                } else {
                                                    if (!u.bytes.contentEquals(expectedUser)) {
                                                        violations.add(
                                                            "connect-username-roundtrip",
                                                            "expected=${t42Esc(username)} actual=${t42Esc(u.bytes.toString(Charsets.UTF_8))}"
                                                        )
                                                    }
                                                    if (username.contains('\u0000')) {
                                                        violations.add("connect-username-nul", "username=${t42Esc(username)}")
                                                    }
                                                    off = u.nextOffset
                                                    if (expectPass) {
                                                        val p = t42ReadMqttString(body, off)
                                                        if (p == null) {
                                                            violations.add("connect-password-missing", "round=$round")
                                                        } else {
                                                            val expectedPass = password.toByteArray(Charsets.UTF_8)
                                                            if (p.declaredLength != expectedPass.size) {
                                                                violations.add(
                                                                    "connect-password-length-field",
                                                                    "expected=${expectedPass.size} declared=${p.declaredLength} pass=${t42Esc(password)}"
                                                                )
                                                            } else if (!p.complete) {
                                                                violations.add("connect-password-truncated", "round=$round")
                                                            } else if (!p.bytes.contentEquals(expectedPass)) {
                                                                violations.add("connect-password-roundtrip", "round=$round")
                                                            } else if (p.nextOffset != body.size) {
                                                                violations.add("connect-trailing-bytes", "extra=${body.size - p.nextOffset}")
                                                            }
                                                        }
                                                    } else if (off != body.size) {
                                                        violations.add("connect-trailing-bytes", "extra=${body.size - off}")
                                                    }
                                                }
                                            }
                                        } else if (off != body.size) {
                                            violations.add("connect-trailing-bytes", "extra=${body.size - off}")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val rawLen = rng.nextInt(0, 7)
            val rawBytes = ByteArray(rawLen) {
                val b = rng.nextInt(256)
                (if (rng.nextInt(3) == 0) (b or 0x80) and 0xFF else b).toByte()
            }
            val gotLen = runCatching { readLen.invoke(adapter, ByteArrayInputStream(rawBytes)) as Int }
            gotLen.onFailure {
                violations.add(
                    "remaining-length-throws",
                    "raw=${rawBytes.joinToString(",") { b -> (b.toInt() and 0xFF).toString(16) }} err=${it.cause ?: it}"
                )
            }
            gotLen.onSuccess { value ->
                if (value < -1 || value > 268435455) {
                    violations.add(
                        "remaining-length-range",
                        "raw=${rawBytes.joinToString(",") { b -> (b.toInt() and 0xFF).toString(16) }} value=$value"
                    )
                }
            }
        }
        violations.assertNone("MQTT packet codec/remaining-length")
    }

    @Test
    fun fuzzMqttTopicResolutionAndDiscoveryConsistency() = runTest {
        val rng = Random(0x4202)
        val violations = T42Violations()
        val repo = t42Repo("t42-mqtt-topic")
        val adapter = MqttAdapter(repo) { null }
        val kinds = NodeKind.values()

        repeat(350) { round ->
            val prefix = t42MaybeLong(rng) { t42Token(rng, 3) }
            val nodeId = t42MaybeLong(rng) { t42Token(rng, 4) }
            val explicit = if (rng.nextInt(4) == 0) "" else t42MaybeLong(rng) { t42Token(rng, 4) }
            val resolved = runCatching { MqttAdapter.resolvePublishTopic(prefix, nodeId, explicit) }
            resolved.onFailure {
                violations.add(
                    "resolve-topic-throws",
                    "round=$round err=${it::class.java.name}:${it.message} prefix=${t42Esc(prefix)} node=${t42Esc(nodeId)}"
                )
            }
            resolved.onSuccess { result ->
                if (result != null) {
                    if (result.isBlank()) violations.add("resolve-blank-topic", "result=${t42Esc(result)}")
                    if (result.any { it == '+' || it == '#' || it == '\u0000' || it == '\r' || it == '\n' }) {
                        violations.add("resolve-forbidden-topic-char", "result=${t42Esc(result)}")
                    }
                    val byteLen = result.toByteArray(Charsets.UTF_8).size
                    if (byteLen > 65535) {
                        violations.add(
                            "resolve-topic-too-long",
                            "bytes=$byteLen prefix=${t42Esc(prefix)} node=${t42Esc(nodeId)} explicit=${t42Esc(explicit)}"
                        )
                    }
                    if (t42HasUnpairedSurrogate(result)) {
                        violations.add(
                            "resolve-topic-unpaired-surrogate",
                            "result=${t42Esc(result)} prefix=${t42Esc(prefix)} node=${t42Esc(nodeId)} explicit=${t42Esc(explicit)}"
                        )
                    }
                }
                if (explicit.isBlank()) {
                    val safePrefix = prefix.trim('/').ifBlank { "sunaro" }
                    val safeNode = nodeId
                        .replace(Regex("[/+#\\u0000\\r\\n\\s]+"), "")
                        .ifBlank { "default" }
                    val candidate = "$safePrefix/$safeNode/set"
                    if (t42ValidPublishCandidate(candidate)) {
                        if (result == null) {
                            violations.add(
                                "resolve-null-for-valid-fallback",
                                "prefix=${t42Esc(prefix)} node=${t42Esc(nodeId)} candidate=${t42Esc(candidate)}"
                            )
                        } else if (result != candidate) {
                            violations.add(
                                "resolve-fallback-mismatch",
                                "expected=${t42Esc(candidate)} actual=${t42Esc(result)}"
                            )
                        }
                    }
                } else {
                    val trimmed = explicit.trim()
                    if (t42ValidPublishCandidate(trimmed)) {
                        if (result != trimmed) {
                            violations.add(
                                "resolve-explicit-mismatch",
                                "expected=${t42Esc(trimmed)} actual=${t42Esc(result ?: "null")}"
                            )
                        }
                    } else if (result != null) {
                        violations.add(
                            "resolve-accepts-forbidden-explicit",
                            "explicit=${t42Esc(explicit)} result=${t42Esc(result)}"
                        )
                    }
                }
            }

            var savePrefix = prefix
            val probe = MqttConfig(
                enabled = true,
                host = "127.0.0.1",
                port = 1883,
                useTls = false,
                username = "",
                topicPrefix = savePrefix
            )
            if (probe.checkConnection(false) != ProtocolSave.SAVED) savePrefix = "sunaro"
            val spec = MqttNodeSpec(
                id = nodeId,
                name = t42Token(rng, 2),
                kind = kinds[rng.nextInt(kinds.size)],
                commandTopic = explicit
            )
            val input = MqttConfig(
                enabled = true,
                host = "127.0.0.1",
                port = 1883,
                useTls = false,
                username = "",
                topicPrefix = savePrefix,
                nodes = listOf(spec),
                authenticated = false
            )
            val saved = runCatching { t42SaveMqtt(repo, input) }
            saved.onFailure {
                violations.add("save-mqtt-throws", "round=$round err=${it::class.java.name}:${it.message}")
            }
            saved.onSuccess { status ->
                if (status != ProtocolSave.SAVED) {
                    violations.add("save-mqtt-rejected-valid", "round=$round prefix=${t42Esc(savePrefix)} status=$status")
                } else {
                    val discovered = runCatching { adapter.discover() }
                    discovered.onFailure {
                        violations.add("discover-mqtt-throws", "round=$round err=${it::class.java.name}:${it.message}")
                    }
                    discovered.onSuccess { nodes ->
                        if (nodes.size != 1) {
                            violations.add("discover-mqtt-count", "round=$round size=${nodes.size}")
                        } else {
                            val only = nodes.single()
                            val advertised = only.state["topic"]
                            val expected = MqttAdapter.resolvePublishTopic(savePrefix, nodeId, explicit)
                            when {
                                expected == null -> {
                                    if (!advertised.isNullOrBlank()) {
                                        violations.add(
                                            "discover-advertises-unpublishable-topic",
                                            "advertised=${t42Esc(advertised)} prefix=${t42Esc(savePrefix)} node=${t42Esc(nodeId)} explicit=${t42Esc(explicit)}"
                                        )
                                    }
                                }
                                advertised != expected -> violations.add(
                                    "discover-topic-mismatch",
                                    "expected=${t42Esc(expected)} advertised=${t42Esc(advertised ?: "null")} node=${t42Esc(nodeId)} prefix=${t42Esc(savePrefix)} explicit=${t42Esc(explicit)}"
                                )
                            }
                            if (only.state["broker"] != "127.0.0.1:1883") {
                                violations.add("discover-broker-state", "broker=${only.state["broker"]}")
                            }
                        }
                    }
                }
            }
        }
        violations.assertNone("MQTT topic resolution/discovery")
    }

    @Test
    fun fuzzMqttAdapterPerformEarlyRejections() = runTest {
        val rng = Random(0x4203)
        val violations = T42Violations()
        val disabledRepo = t42Repo("t42-mqtt-disabled")
        val enabledRepo = t42Repo("t42-mqtt-enabled")
        val invalidTopicRepo = t42Repo("t42-mqtt-invalid-topic")
        val authRepo = t42Repo("t42-mqtt-auth")

        val enabledInput = MqttConfig(
            enabled = true,
            host = "127.0.0.1",
            port = 1883,
            useTls = false,
            username = "",
            topicPrefix = "sunaro",
            nodes = listOf(MqttNodeSpec("lamp", "Lamp")),
            authenticated = false
        )
        if (t42SaveMqtt(enabledRepo, enabledInput) != ProtocolSave.SAVED) fail("setup enabled MQTT config failed")
        val enabledCfg = enabledRepo.current().mqtt
        val disabledAdapter = MqttAdapter(disabledRepo) { null }
        val enabledAdapter = MqttAdapter(enabledRepo) { null }

        val invalidTopicInput = MqttConfig(
            enabled = true,
            host = "127.0.0.1",
            port = 1883,
            useTls = false,
            username = "",
            topicPrefix = "sunaro",
            nodes = listOf(MqttNodeSpec("lamp", "Lamp", NodeKind.SWITCH, "bad/#")),
            authenticated = false
        )
        if (t42SaveMqtt(invalidTopicRepo, invalidTopicInput) != ProtocolSave.SAVED) {
            fail("setup invalid-topic MQTT config failed")
        }
        val invalidTopicCfg = invalidTopicRepo.current().mqtt
        val invalidTopicAdapter = MqttAdapter(invalidTopicRepo) { null }

        val authInput = MqttConfig(
            enabled = true,
            host = "127.0.0.1",
            port = 8883,
            useTls = true,
            username = "user",
            topicPrefix = "sunaro",
            nodes = listOf(MqttNodeSpec("lamp", "Lamp")),
            authenticated = true
        )
        if (t42SaveMqtt(authRepo, authInput, password = "secret") != ProtocolSave.SAVED) {
            fail("setup authenticated MQTT config failed")
        }
        val authCfg = authRepo.current().mqtt
        if (authCfg.authenticated != true) fail("setup authenticated flag not stored")
        val authNullAdapter = MqttAdapter(authRepo) { null }
        val authEmptyAdapter = MqttAdapter(authRepo) { "" }

        fun paramsWith(connection: String?, rng: Random): Map<String, String> {
            val params = LinkedHashMap<String, String>()
            for ((k, v) in t42RandomParams(rng)) if (k != HOME_CONNECTION) params[k] = v
            if (connection != null) params[HOME_CONNECTION] = connection
            return params
        }

        repeat(300) { round ->
            val mode = rng.nextInt(6)
            val adapter: MqttAdapter
            val action: WorldAction
            val expectUnavailable: Boolean
            when (mode) {
                0 -> {
                    adapter = disabledAdapter
                    action = WorldAction(t42Token(rng, 3), t42Token(rng, 3), paramsWith(null, rng))
                    expectUnavailable = true
                }
                1 -> {
                    adapter = enabledAdapter
                    val badConn = listOf(
                        "", "abc", Long.MIN_VALUE.toString(), Long.MAX_VALUE.toString(),
                        (enabledCfg.connection + 1).toString(), " 1", "+1", "0x1"
                    )[rng.nextInt(8)]
                    action = WorldAction("lamp", t42Token(rng, 3), paramsWith(badConn, rng))
                    expectUnavailable = true
                }
                2 -> {
                    adapter = enabledAdapter
                    var nodeId = t42Token(rng, 3)
                    if (nodeId == "lamp") nodeId = "lamp-other"
                    action = WorldAction(
                        nodeId,
                        t42Token(rng, 3),
                        paramsWith(enabledCfg.connection.toString(), rng)
                    )
                    expectUnavailable = true
                }
                3 -> {
                    adapter = invalidTopicAdapter
                    action = WorldAction(
                        "lamp",
                        t42Token(rng, 3),
                        paramsWith(invalidTopicCfg.connection.toString(), rng)
                    )
                    expectUnavailable = false
                }
                4 -> {
                    adapter = if (rng.nextBoolean()) authNullAdapter else authEmptyAdapter
                    action = WorldAction(
                        "lamp",
                        t42Token(rng, 3),
                        paramsWith(authCfg.connection.toString(), rng)
                    )
                    expectUnavailable = true
                }
                else -> {
                    adapter = enabledAdapter
                    action = WorldAction(t42Token(rng, 3), t42Token(rng, 3), paramsWith(null, rng))
                    expectUnavailable = true
                }
            }
            val outcome = runCatching { adapter.perform(action) }
            outcome.onFailure {
                violations.add(
                    "mqtt-perform-throws",
                    "round=$round mode=$mode node=${t42Esc(action.nodeId)} verb=${t42Esc(action.verb)} err=${it::class.java.name}:${it.message}"
                )
            }
            outcome.onSuccess { res ->
                if (expectUnavailable && res !is ActuatorResult.Unavailable) {
                    violations.add(
                        "mqtt-perform-expected-unavailable",
                        "round=$round mode=$mode got=${res::class.java.simpleName} node=${t42Esc(action.nodeId)}"
                    )
                }
                if (!expectUnavailable && res !is ActuatorResult.Failed) {
                    violations.add(
                        "mqtt-perform-expected-failed",
                        "round=$round mode=$mode got=${res::class.java.simpleName} node=${t42Esc(action.nodeId)}"
                    )
                }
            }
        }
        violations.assertNone("MQTT perform early-rejection state machine")
    }

    @Test
    fun fuzzHomeAssistantServiceFor() {
        val rng = Random(0x4204)
        val violations = T42Violations()
        val allowedDomains = listOf("light", "switch", "input_boolean", "fan", "scene", "script")
        val verbs = listOf(
            "on", "off", "toggle", "turn_on", "turn_off", "ON", "OFF", "TOGGLE",
            "Turn_On", "TURN_OFF", " on", "on ", "", "restart", "all", "turn_on\n",
            "İ", "ı", "ſ", "on\u0000", "\uD800", "😀"
        )

        fun oracleValid(id: String): Boolean {
            val parts = id.split('.')
            if (parts.size != 2) return false
            fun segmentOk(s: String) = s.isNotEmpty() && s.all { it in 'a'..'z' || it in '0'..'9' || it == '_' }
            return segmentOk(parts[0]) && segmentOk(parts[1])
        }

        fun oracle(id: String, verb: String): String? {
            if (!oracleValid(id)) return null
            val service = when (verb.lowercase(Locale.ROOT)) {
                "on", "turn_on" -> "turn_on"
                "off", "turn_off" -> "turn_off"
                "toggle" -> "toggle"
                else -> return null
            }
            return when (id.substringBefore('.')) {
                "light", "switch", "input_boolean", "fan" -> service
                "scene", "script" -> service.takeIf { it == "turn_on" }
                else -> null
            }
        }

        for (domain in allowedDomains) {
            for (verb in listOf("on", "turn_on", "off", "turn_off", "toggle", "restart")) {
                val id = "$domain.sample_1"
                val actual = HomeAssistantAdapter.serviceFor(id, verb)
                val expected = oracle(id, verb)
                if (actual != expected) {
                    violations.add("homeassistant-service-oracle", "id=$id verb=$verb expected=$expected actual=$actual")
                }
            }
        }

        repeat(400) { round ->
            val id = when (rng.nextInt(4)) {
                0 -> {
                    val domain = allowedDomains[rng.nextInt(allowedDomains.size)]
                    val suffix = buildString {
                        repeat(rng.nextInt(1, 12)) {
                            append("abcxyz012_".random(rng))
                        }
                    }
                    "$domain.$suffix"
                }
                1 -> {
                    val domain = T42_TOKENS[rng.nextInt(T42_TOKENS.size)]
                    "$domain.${t42Token(rng, 2)}"
                }
                2 -> t42MaybeLong(rng) { t42Token(rng, 4) }
                else -> "light." + t42MaybeLong(rng) { t42Token(rng, 4) }
            }
            val verb = if (rng.nextInt(3) == 0) verbs[rng.nextInt(verbs.size)] else t42Token(rng, 3)
            val actual = runCatching { HomeAssistantAdapter.serviceFor(id, verb) }
            actual.onFailure {
                violations.add(
                    "homeassistant-service-throws",
                    "round=$round id=${t42Esc(id)} verb=${t42Esc(verb)} err=${it::class.java.name}:${it.message}"
                )
            }
            actual.onSuccess { result ->
                val expected = oracle(id, verb)
                if (result != expected) {
                    violations.add(
                        "homeassistant-service-oracle",
                        "round=$round id=${t42Esc(id)} verb=${t42Esc(verb)} expected=$expected actual=$result"
                    )
                }
                if (result != null && result !in setOf("turn_on", "turn_off", "toggle")) {
                    violations.add("homeassistant-service-unexpected", "result=$result")
                }
            }
        }
        violations.assertNone("HomeAssistant serviceFor")
    }

    @Test
    fun fuzzWebhookCredentialsAndTransportValidation() {
        val rng = Random(0x4205)
        val violations = T42Violations()
        val urlSeeds = listOf(
            "https://example.com/hook",
            "https://example.org/path?a=1",
            "http://example.com/hook",
            java.net.URI("https", "user:pass", "example.com", -1, "/hook", null, null).toASCIIString(),
            "https://example.com/hook#frag",
            "https://example.com:443/hook",
            "https://example.com:99999/hook",
            "https://127.0.0.1:8443/api?x=1",
            "https://[::1]:8443/hook",
            "https://example.com/a/../b",
            "https://example.com\\@evil.com/hook",
            "example.com/hook",
            " https://example.com/hook ",
            "file:///etc/passwd",
            "javascript:alert(1)",
            "//evil.example/hook",
            "https://",
            ""
        )
        val hosts = listOf(
            "example.org", "127.0.0.1", "::1", "[::1]", "broker.local",
            "https://x", "a\u0000b", "a\u0001b", "a\nb", "a/b", "a@b", "a b", "", "  "
        )

        repeat(400) { round ->
            val rawUrl = when (rng.nextInt(10)) {
                0 -> t42MaybeLong(rng) { "https://example.com/" + t42Token(rng, 10) }
                1 -> {
                    val seed = urlSeeds[rng.nextInt(urlSeeds.size)]
                    val pos = if (seed.isEmpty()) 0 else rng.nextInt(seed.length + 1)
                    seed.substring(0, pos) + T42_TOKENS[rng.nextInt(T42_TOKENS.size)] + seed.substring(pos)
                }
                2 -> listOf("http://", "https://", "HTTPS://", "//", "https:", "")[rng.nextInt(6)] + t42Token(rng, 4)
                else -> urlSeeds[rng.nextInt(urlSeeds.size)] + t42Token(rng, 3)
            }
            val hookRes = runCatching { secureHook(rawUrl) }
            hookRes.onFailure {
                violations.add(
                    "secureHook-throws",
                    "round=$round raw=${t42Esc(rawUrl)} err=${it::class.java.name}:${it.message}"
                )
            }
            hookRes.onSuccess { url ->
                if (url != null) {
                    if (!url.isHttps) violations.add("secureHook-not-https", "raw=${t42Esc(rawUrl)} url=$url")
                    if (url.username.isNotEmpty() || url.password.isNotEmpty()) {
                        violations.add("secureHook-userinfo", "raw=${t42Esc(rawUrl)} url=$url")
                    }
                    if (url.fragment != null) violations.add("secureHook-fragment", "raw=${t42Esc(rawUrl)} url=$url")
                    if (url.host.isEmpty()) violations.add("secureHook-empty-host", "raw=${t42Esc(rawUrl)} url=$url")
                    val trimmed = rawUrl.trim()
                    if (trimmed.any { it.isWhitespace() || it == '\\' }) {
                        violations.add("secureHook-accepted-whitespace-or-backslash", "raw=${t42Esc(rawUrl)} url=$url")
                    }
                }
            }

            val token = when (rng.nextInt(12)) {
                0 -> ""
                1 -> "x".repeat(8192)
                2 -> "x".repeat(8193)
                3 -> t42MaybeLong(rng) { t42Token(rng, 6) }
                4 -> "line\r\nbreak"
                5 -> buildString { repeat(rng.nextInt(1, 30)) { append(rng.nextInt(0, 128).toChar()) } }
                else -> t42Token(rng, 4)
            }
            val tokenRes = runCatching { validHookToken(token) }
            tokenRes.onFailure {
                violations.add(
                    "validHookToken-throws",
                    "round=$round token=${t42Esc(token)} err=${it::class.java.name}:${it.message}"
                )
            }
            tokenRes.onSuccess { actual ->
                val expected = token.length <= 8192 && token.all { it in '!'..'~' }
                if (actual != expected) {
                    violations.add(
                        "validHookToken-oracle",
                        "round=$round len=${token.length} expected=$expected actual=$actual token=${t42Esc(token)}"
                    )
                }
            }

            val host = if (rng.nextInt(5) == 0) {
                t42MaybeLong(rng) { t42Token(rng, 2) }
            } else {
                hosts[rng.nextInt(hosts.size)]
            }
            val port = when (rng.nextInt(8)) {
                0 -> 0
                1 -> -1
                2 -> 65536
                3 -> Int.MIN_VALUE
                4 -> Int.MAX_VALUE
                5 -> rng.nextInt(1, 65536)
                else -> 1883
            }
            val cfg = MqttConfig(
                enabled = rng.nextBoolean(),
                host = host,
                port = port,
                useTls = rng.nextBoolean(),
                username = if (rng.nextInt(3) == 0) "" else t42Token(rng, 2),
                topicPrefix = if (rng.nextInt(4) == 0) t42Token(rng, 3) else "sunaro",
                authenticated = rng.nextBoolean()
            )
            val hasPassword = rng.nextBoolean()
            val connRes = runCatching { cfg.checkConnection(hasPassword) }
            connRes.onFailure {
                violations.add(
                    "checkConnection-throws",
                    "round=$round host=${t42Esc(host)} err=${it::class.java.name}:${it.message}"
                )
            }
            connRes.onSuccess { status ->
                if (status == ProtocolSave.SAVED) {
                    if (!cfg.useTls && (hasPassword || cfg.username.isNotEmpty())) {
                        violations.add("checkConnection-plaintext-credentials", "host=${t42Esc(host)} user=${t42Esc(cfg.username)}")
                    }
                    if (cfg.port !in 1..65535) violations.add("checkConnection-port-range", "port=${cfg.port}")
                    if (cfg.host.isBlank() || cfg.host.any { it.isWhitespace() || it in "/@?#\\" }) {
                        violations.add("checkConnection-host-charset", "host=${t42Esc(cfg.host)}")
                    }
                    if (cfg.topicPrefix.trim('/').isEmpty() || cfg.topicPrefix.any { it in "#+\u0000" }) {
                        violations.add("checkConnection-topic-prefix", "prefix=${t42Esc(cfg.topicPrefix)}")
                    }
                    if (hasPassword && cfg.username.isBlank()) {
                        violations.add("checkConnection-password-without-username", "user=${t42Esc(cfg.username)}")
                    }
                    if (cfg.host.any { it.isISOControl() }) {
                        violations.add("checkConnection-host-control-char", "host=${t42Esc(cfg.host)}")
                    }
                    if (cfg.topicPrefix.any { it.isISOControl() }) {
                        violations.add("checkConnection-topicPrefix-control-char", "prefix=${t42Esc(cfg.topicPrefix)}")
                    }
                    val prefixShapeValid = cfg.topicPrefix.trim('/').isNotEmpty() &&
                        cfg.topicPrefix.none { it in "#+\u0000\r\n" } &&
                        !t42HasUnpairedSurrogate(cfg.topicPrefix) &&
                        cfg.topicPrefix.toByteArray(Charsets.UTF_8).size <= 65535
                    if (prefixShapeValid) {
                        val resolved = MqttAdapter.resolvePublishTopic(cfg.topicPrefix, "node_1", null)
                        if (resolved == null) {
                            violations.add(
                                "checkConnection-accepts-unresolvable-topicPrefix",
                                "prefix=${t42Esc(cfg.topicPrefix)}"
                            )
                        }
                    }
                }
            }
        }

        val nulHost = MqttConfig(
            enabled = true, host = "bad\u0000host", port = 1883, useTls = false,
            username = "", topicPrefix = "sunaro"
        )
        if (nulHost.checkConnection(false) == ProtocolSave.SAVED) {
            violations.add("checkConnection-host-control-char", "deterministic host=bad\\0host accepted SAVED")
        }
        val newlinePrefix = MqttConfig(
            enabled = true, host = "example.org", port = 1883, useTls = false,
            username = "", topicPrefix = "a\nb"
        )
        if (newlinePrefix.checkConnection(false) == ProtocolSave.SAVED &&
            MqttAdapter.resolvePublishTopic(newlinePrefix.topicPrefix, "node_1", null) == null
        ) {
            violations.add(
                "checkConnection-accepts-unresolvable-topicPrefix",
                "deterministic prefix=a\\nb accepted SAVED but resolvePublishTopic=null"
            )
        }
        violations.assertNone("Webhook/MQTT credential validation")
    }

    @Test
    fun fuzzWebhookAdapterPerformEarlyRejections() = runTest {
        val rng = Random(0x4206)
        val violations = T42Violations()

        val disabledRepo = t42Repo("t42-hook-disabled")
        val disabledAdapter = WebhookAdapter(disabledRepo) { null }

        val httpsConfig = WorldConfig(
            webhook = WebhookConfig(
                enabled = true,
                endpoints = listOf(WebhookNodeSpec("ep", "Endpoint", "https://example.com/hook")),
                authenticated = false
            )
        )
        val httpsRepo = t42RepoWithRawConfig("t42-hook-https", httpsConfig)
        val httpsCfg = httpsRepo.current().webhook
        val httpsAdapter = WebhookAdapter(httpsRepo) { null }

        val insecureConfig = WorldConfig(
            webhook = WebhookConfig(
                enabled = true,
                endpoints = listOf(WebhookNodeSpec("ep", "Endpoint", "http://example.com/hook")),
                authenticated = false
            )
        )
        val insecureRepo = t42RepoWithRawConfig("t42-hook-insecure", insecureConfig)
        val insecureCfg = insecureRepo.current().webhook
        val insecureAdapter = WebhookAdapter(insecureRepo) { null }

        val multiConfig = WorldConfig(
            webhook = WebhookConfig(
                enabled = true,
                endpoints = listOf(
                    WebhookNodeSpec("ep1", "Endpoint 1", "https://example.com/hook1"),
                    WebhookNodeSpec("ep2", "Endpoint 2", "https://example.com/hook2")
                ),
                authenticated = true
            )
        )
        val multiRepo = t42RepoWithRawConfig("t42-hook-multi", multiConfig)
        val multiCfg = multiRepo.current().webhook
        val multiAdapter = WebhookAdapter(multiRepo) { "ValidToken123" }

        val authConfig = WorldConfig(
            webhook = WebhookConfig(
                enabled = true,
                endpoints = listOf(WebhookNodeSpec("ep", "Endpoint", "https://example.com/hook")),
                authenticated = true
            )
        )
        val authRepo = t42RepoWithRawConfig("t42-hook-auth", authConfig)
        val authCfg = authRepo.current().webhook
        var secret: String = ""
        val authAdapter = WebhookAdapter(authRepo) { secret }

        val saveRepo = t42Repo("t42-hook-save")
        val plainInput = WebhookConfig(
            enabled = true,
            endpoints = listOf(WebhookNodeSpec("h", "H", "http://example.com/hook"))
        )
        if (t42SaveHook(saveRepo, plainInput, "") != ProtocolSave.NEED_TLS) {
            violations.add("saveHook-plaintext", "enabled http hook was not rejected with NEED_TLS")
        }
        val tokenInput = WebhookConfig(
            enabled = true,
            endpoints = listOf(WebhookNodeSpec("h", "H", "https://example.com/hook"))
        )
        if (t42SaveHook(saveRepo, tokenInput, "bad\ntoken") != ProtocolSave.INVALID) {
            violations.add("saveHook-token", "token with newline was not rejected with INVALID")
        }

        fun actionFor(connection: Long, nodeId: String, rng: Random): WorldAction {
            val params = LinkedHashMap<String, String>()
            for ((k, v) in t42RandomParams(rng)) if (k != HOME_CONNECTION) params[k] = v
            params[HOME_CONNECTION] = connection.toString()
            return WorldAction(nodeId, t42Token(rng, 3), params)
        }

        repeat(300) { round ->
            val mode = rng.nextInt(6)
            val adapter: WebhookAdapter
            val action: WorldAction
            val expectUnavailable: Boolean
            when (mode) {
                0 -> {
                    adapter = disabledAdapter
                    action = WorldAction(t42Token(rng, 3), t42Token(rng, 3), t42RandomParams(rng))
                    expectUnavailable = true
                }
                1 -> {
                    adapter = httpsAdapter
                    val badConn = listOf(
                        "", "abc", Long.MIN_VALUE.toString(), Long.MAX_VALUE.toString(),
                        (httpsCfg.connection + 1).toString(), " 1", "+1", "0x1"
                    )[rng.nextInt(8)]
                    action = WorldAction("ep", t42Token(rng, 3), mapOf(HOME_CONNECTION to badConn))
                    expectUnavailable = true
                }
                2 -> {
                    adapter = httpsAdapter
                    var nodeId = t42Token(rng, 3)
                    if (nodeId == "ep") nodeId = "ep-other"
                    action = actionFor(httpsCfg.connection, nodeId, rng)
                    expectUnavailable = true
                }
                3 -> {
                    adapter = insecureAdapter
                    action = actionFor(insecureCfg.connection, "ep", rng)
                    expectUnavailable = false
                }
                4 -> {
                    adapter = multiAdapter
                    action = actionFor(multiCfg.connection, "ep1", rng)
                    expectUnavailable = true
                }
                else -> {
                    adapter = authAdapter
                    secret = listOf(
                        "", "has space", "line\nbreak", "tab\there", "中文", "😀",
                        "x".repeat(8193), "del\u007F", "a\u0000b"
                    )[rng.nextInt(9)]
                    action = actionFor(authCfg.connection, "ep", rng)
                    expectUnavailable = true
                }
            }
            val outcome = runCatching { adapter.perform(action) }
            outcome.onFailure {
                violations.add(
                    "webhook-perform-throws",
                    "round=$round mode=$mode node=${t42Esc(action.nodeId)} err=${it::class.java.name}:${it.message}"
                )
            }
            outcome.onSuccess { res ->
                if (expectUnavailable && res !is ActuatorResult.Unavailable) {
                    violations.add(
                        "webhook-perform-expected-unavailable",
                        "round=$round mode=$mode got=${res::class.java.simpleName}"
                    )
                }
                if (!expectUnavailable && res !is ActuatorResult.Failed) {
                    violations.add(
                        "webhook-perform-expected-failed",
                        "round=$round mode=$mode got=${res::class.java.simpleName}"
                    )
                }
            }
        }
        violations.assertNone("Webhook perform early-rejection state machine")
    }

    @Test
    fun fuzzWorldActionParamsAndNfcConfigPersistence() {
        val rng = Random(0x4207)
        val violations = T42Violations()
        val dir = Files.createTempDirectory("t42-world").toFile()
        val repo = WorldConfigRepository(JsonStore(dir))
        val connectionTokens = listOf(
            "", "abc", "0", "-1", "+1", " 1", "1 ", "01", "9223372036854775807",
            "-9223372036854775808", "9223372036854775808", "NaN", "Infinity", "1.0"
        )

        repeat(300) { round ->
            val params = LinkedHashMap<String, String>()
            for ((k, v) in t42RandomParams(rng, 6)) params[k] = v
            if (rng.nextBoolean()) {
                params[HOME_CONNECTION] = if (rng.nextInt(2) == 0) {
                    connectionTokens[rng.nextInt(connectionTokens.size)]
                } else {
                    rng.nextLong().toString()
                }
            }
            val action = WorldAction(t42Token(rng, 3), t42Token(rng, 3), params)
            val publicRes = runCatching { action.publicParams() }
            publicRes.onFailure {
                violations.add("world-action-publicParams-throws", "round=$round err=${it::class.java.name}:${it.message}")
            }
            publicRes.onSuccess { pub ->
                if (pub.containsKey(HOME_CONNECTION)) {
                    violations.add("world-action-leaks-connection-key", "pub=$pub")
                }
                val expected = params.filterKeys { it != HOME_CONNECTION }
                if (pub != expected) {
                    violations.add("world-action-publicParams-mismatch", "expected=$expected actual=$pub")
                }
            }
            val current = when (rng.nextInt(6)) {
                0 -> Long.MIN_VALUE
                1 -> Long.MAX_VALUE
                2 -> 0L
                3 -> -1L
                4 -> rng.nextLong()
                else -> 1L
            }
            val matchedRes = runCatching { action.matchesConnection(current) }
            matchedRes.onFailure {
                violations.add("world-action-matchesConnection-throws", "round=$round err=${it::class.java.name}:${it.message}")
            }
            matchedRes.onSuccess { matched ->
                val expected = params[HOME_CONNECTION]?.toLongOrNull() == current
                if (matched != expected) {
                    violations.add(
                        "world-action-matchesConnection-oracle",
                        "param=${t42Esc(params[HOME_CONNECTION] ?: "null")} current=$current expected=$expected actual=$matched"
                    )
                }
            }
            val jsonRes = runCatching {
                val encoded = CoreJson.encodeToString(WorldAction.serializer(), action)
                CoreJson.decodeFromString(WorldAction.serializer(), encoded)
            }
            jsonRes.onFailure {
                violations.add("world-action-json-throws", "round=$round err=${it::class.java.name}:${it.message}")
            }
            jsonRes.onSuccess { decoded ->
                if (decoded != action) {
                    violations.add(
                        "world-action-json-roundtrip",
                        "expected=${t42Esc(action.nodeId)} actual=${t42Esc(decoded.nodeId)}"
                    )
                }
            }

            if (round % 3 == 0) {
                val tag = t42MaybeLong(rng) { t42Token(rng, 4) }
                val bindings = List(rng.nextInt(0, 3)) {
                    NfcTagBinding(
                        tagId = t42Token(rng, 3),
                        label = t42Token(rng, 2),
                        target = t42Token(rng, 2),
                        verb = t42Token(rng, 2)
                    )
                }
                val enabled = rng.nextBoolean()
                val payloadHasUnpaired = t42HasUnpairedSurrogate(tag) || bindings.any {
                    t42HasUnpairedSurrogate(it.tagId) ||
                        t42HasUnpairedSurrogate(it.label) ||
                        t42HasUnpairedSurrogate(it.target) ||
                        t42HasUnpairedSurrogate(it.verb)
                }
                val beforeNfc = repo.current().nfc
                val updateRes = runCatching {
                    repo.update { cur ->
                        cur.copy(nfc = NfcConfig(enabled = enabled, lastScannedTag = tag, bindings = bindings))
                    }
                }
                updateRes.onFailure {
                    violations.add(
                        "nfc-config-update-throws",
                        "round=$round tag=${t42Esc(tag)} err=${it::class.java.name}:${it.message}"
                    )
                }
                updateRes.onSuccess { written ->
                    if (!written) {
                        if (repo.current().nfc != beforeNfc) {
                            violations.add("nfc-config-update-false-mutated", "round=$round")
                        }
                        if (!payloadHasUnpaired) {
                            violations.add("nfc-config-update-write-false", "round=$round")
                        }
                    } else {
                        val mem = repo.current().nfc
                        if (mem.lastScannedTag != tag) {
                            violations.add(
                                "nfc-config-memory-tag",
                                "expected=${t42Esc(tag)} actual=${t42Esc(mem.lastScannedTag)}"
                            )
                        }
                        if (mem.enabled != enabled || mem.bindings != bindings) {
                            violations.add("nfc-config-memory-fields", "round=$round")
                        }
                        if (round % 15 == 0) {
                            val reloadRes = runCatching { WorldConfigRepository(JsonStore(dir)).current().nfc }
                            reloadRes.onFailure {
                                violations.add(
                                    "nfc-config-reload-throws",
                                    "round=$round err=${it::class.java.name}:${it.message}"
                                )
                            }
                            reloadRes.onSuccess { reloaded ->
                                if (reloaded != mem) {
                                    violations.add(
                                        "nfc-config-persistence-roundtrip",
                                        "round=$round expectedTag=${t42Esc(mem.lastScannedTag)} actualTag=${t42Esc(reloaded.lastScannedTag)}"
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        violations.assertNone("WorldAction / NFC config persistence")
    }

    /**
     * Static audit marker for Android-bound fragments that must not instantiate FrameWork objects
     * in local JVM tests: BleWorldAdapter (Context/BluetoothManager/GATT), NfcWorldAdapter
     * (Context/NfcAdapter), and WorldPlugin.start (PluginContext.app). Only pure metadata is asserted.
     */
    @Test
    fun staticAuditMarker() {
        val plugin = WorldPlugin()
        assertEquals("plugin.l1.world", plugin.descriptor.id)
        assertTrue(plugin.descriptor.title.isNotBlank())
        assertTrue(plugin.descriptor.summary.isNotBlank())
        assertEquals(CapabilityTier.L1_STANDARD, plugin.descriptor.tier)
        assertEquals(PluginCategory.WORLD, plugin.descriptor.category)
        plugin.stop()
        plugin.stop()

        val mqtt = MqttAdapter(t42Repo("t42-meta-mqtt")) { null }
        assertEquals("mqtt", mqtt.id)
        assertEquals(WorldProtocol.MQTT, mqtt.protocol)
        val hook = WebhookAdapter(t42Repo("t42-meta-hook")) { null }
        assertEquals("webhook", hook.id)
        assertEquals(WorldProtocol.WEBHOOK, hook.protocol)
        assertEquals(5, WorldProtocol.values().size)
    }
}
