// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.plugins.world

import io.sunaro.app.core.actuator.ActuatorResult
import io.sunaro.app.core.store.SecretStore
import io.sunaro.app.core.world.PhysicalNode
import io.sunaro.app.core.world.WorldAction
import io.sunaro.app.core.world.WorldAdapter
import io.sunaro.app.core.world.WorldConfigRepository
import io.sunaro.app.core.world.WorldProtocol
import io.sunaro.app.core.world.ProtocolSave
import io.sunaro.app.core.world.checkConnection
import io.sunaro.app.core.world.slot
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Zero-dependency pure Kotlin MQTT 3.1.1 lightweight publish adapter over TCP/TLS.
 * Connects on demand, publishes QoS 0 JSON command payloads, and cleanly disconnects.
 */
class MqttAdapter internal constructor(
    private val configRepo: WorldConfigRepository,
    private val readSecret: (String) -> String?
) : WorldAdapter {
    constructor(config: WorldConfigRepository, secrets: SecretStore) : this(config, secrets::get)

    override val id: String = "mqtt"
    override val protocol: WorldProtocol = WorldProtocol.MQTT

    override suspend fun discover(): List<PhysicalNode> {
        val cfg = configRepo.current().mqtt
        if (!cfg.enabled || cfg.host.isBlank()) return emptyList()
        return cfg.nodes.map { spec ->
            val topic = resolvePublishTopic(cfg.topicPrefix, spec.id, spec.commandTopic).orEmpty()
            PhysicalNode(
                id = spec.id,
                adapterId = id,
                protocol = protocol,
                kind = spec.kind,
                name = spec.name,
                connection = cfg.connection,
                state = mapOf("topic" to topic, "broker" to "${cfg.host}:${cfg.port}")
            )
        }
    }

    override suspend fun perform(action: WorldAction): ActuatorResult = withContext(Dispatchers.IO) {
        val cfg = configRepo.current().mqtt
        if (!cfg.enabled || cfg.host.isBlank()) {
            return@withContext ActuatorResult.Unavailable("MQTT 适配器未启用或未配置 Broker 地址")
        }
        if (!action.matchesConnection(cfg.connection)) return@withContext ActuatorResult.Unavailable("连接已更改")
        val spec = cfg.nodes.singleOrNull { it.id == action.nodeId }
            ?: return@withContext ActuatorResult.Unavailable("请重新选择 MQTT 设备")
        val topic = resolvePublishTopic(cfg.topicPrefix, action.nodeId, spec.commandTopic)
            ?: return@withContext ActuatorResult.Failed("MQTT 主题格式无效")

        val payloadJson = buildJsonObject {
            put("verb", action.verb)
            put("nodeId", action.nodeId)
            for ((k, v) in action.publicParams()) {
                if (k != "nodeId" && k != "verb" && k != "ruleId" && k != "param") put(k, v)
            }
        }.toString()

        val password = if (cfg.authenticated == false) "" else readSecret(cfg.slot).orEmpty()
        if (configRepo.current().mqtt !== cfg || (cfg.authenticated == true && password.isEmpty()) ||
            cfg.checkConnection(password.isNotEmpty()) != ProtocolSave.SAVED) {
            return@withContext ActuatorResult.Unavailable("请检查账号和 TLS 连接")
        }

        runCatching {
            openSocket(cfg.host.trim(), cfg.port.coerceIn(1, 65535), cfg.useTls).use { socket ->
                val out = socket.getOutputStream()
                val input = socket.getInputStream()

                coroutineContext.ensureActive()
                if (configRepo.current().mqtt !== cfg) return@use ActuatorResult.Unavailable("连接已更改")
                // 1. MQTT 3.1.1 CONNECT
                out.write(encodeConnectPacket(clientId = "sunaro-${System.currentTimeMillis() % 100000}", username = cfg.username.trim(), password = password))
                out.flush()

                // 2. Verify CONNACK (0x20, remaining len 2, flags, returnCode == 0)
                val header = input.read()
                val remLen = readRemainingLength(input)
                if (header != 0x20 || remLen != 2) {
                    return@use ActuatorResult.Failed("MQTT Broker 握手响应异常")
                }
                val ackFlags = input.read()
                val rc = input.read()
                if (ackFlags != 0 || rc < 0) {
                    return@use ActuatorResult.Failed("MQTT Broker 握手响应异常")
                }
                if (rc != 0) {
                    return@use ActuatorResult.Failed("MQTT Broker 拒绝连接 (code=$rc)")
                }

                coroutineContext.ensureActive()
                if (configRepo.current().mqtt !== cfg) return@use ActuatorResult.Unavailable("连接已更改")
                // 3. MQTT PUBLISH QoS 0
                out.write(encodePublishPacket(topic = topic, payload = payloadJson.toByteArray(Charsets.UTF_8)))
                // 4. MQTT DISCONNECT
                out.write(byteArrayOf(0xE0.toByte(), 0x00))
                out.flush()
                ActuatorResult.Done("MQTT 已发布至 $topic (${action.verb})")
            }
        }.getOrElse { err ->
            if (err is kotlinx.coroutines.CancellationException) throw err
            ActuatorResult.Failed("没有收到回执，请先核实设备状态")
        }
    }

    private fun openSocket(host: String, port: Int, tls: Boolean): Socket {
        val raw = Socket()
        raw.soTimeout = TIMEOUT_MS
        try {
            raw.connect(InetSocketAddress(host, port), TIMEOUT_MS)
        } catch (t: Throwable) {
            runCatching { raw.close() }
            throw t
        }
        if (!tls) return raw
        val sslFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
        val ssl = try {
            (sslFactory.createSocket(raw, host, port, true) as SSLSocket).apply {
                soTimeout = TIMEOUT_MS
                startHandshake()
            }
        } catch (t: Throwable) {
            runCatching { raw.close() }
            throw t
        }
        if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.session)) {
            runCatching { ssl.close() }
            throw SSLPeerUnverifiedException("MQTT TLS 主机名校验失败: $host")
        }
        return ssl
    }

    private fun readRemainingLength(input: InputStream): Int {
        var multiplier = 1
        var value = 0
        for (index in 0 until 4) {
            val digit = input.read()
            if (digit < 0) return -1
            value += (digit and 0x7F) * multiplier
            if ((digit and 0x80) == 0) {
                // MQTT 3.1.1 requires the minimal number of continuation bytes.
                if (index > 0 && digit == 0) return -1
                return value
            }
            multiplier *= 128
        }
        return -1
    }

    companion object {
        private const val TIMEOUT_MS = 4500
        private const val MAX_UTF8_BYTES = 65535
        private const val MAX_REMAINING_LENGTH = 268_435_455

        internal fun resolvePublishTopic(prefix: String, nodeId: String, explicitTopic: String?): String? {
            if (!explicitTopic.isNullOrBlank()) {
                val candidate = explicitTopic.trim()
                return candidate.takeIf { isValidPublishTopic(it) }
            }
            val safePrefix = sanitizeTopicPart(prefix.trim('/')).ifBlank { "sunaro" }
            val safeNode = sanitizeTopicPart(
                nodeId.replace(Regex("[/+#\\u0000\\r\\n\\s]+"), "")
            ).ifBlank { "default" }
            val candidate = "$safePrefix/$safeNode/set"
            return candidate.takeIf { isValidPublishTopic(it) }
        }

        private fun isValidPublishTopic(candidate: String): Boolean {
            if (candidate.isBlank()) return false
            if (candidate.any { it == '+' || it == '#' || it == '\u0000' || it == '\r' || it == '\n' }) return false
            if (hasUnpairedSurrogate(candidate)) return false
            return candidate.toByteArray(Charsets.UTF_8).size in 1..MAX_UTF8_BYTES
        }

        private fun sanitizeTopicPart(value: String): String {
            val sb = StringBuilder(value.length)
            var i = 0
            while (i < value.length) {
                val c = value[i]
                when {
                    c.isHighSurrogate() -> {
                        if (i + 1 < value.length && value[i + 1].isLowSurrogate()) {
                            sb.append(c).append(value[i + 1])
                            i += 2
                            continue
                        }
                    }
                    c.isLowSurrogate() -> Unit
                    c == '\u0000' || c == '\r' || c == '\n' -> Unit
                    else -> sb.append(c)
                }
                i++
            }
            return sb.toString()
        }

        private fun hasUnpairedSurrogate(value: String): Boolean {
            var i = 0
            while (i < value.length) {
                val c = value[i]
                if (c.isHighSurrogate()) {
                    if (i + 1 >= value.length || !value[i + 1].isLowSurrogate()) return true
                    i += 2
                } else if (c.isLowSurrogate()) {
                    return true
                } else {
                    i++
                }
            }
            return false
        }

        private fun validateMqttString(text: String, label: String, allowNul: Boolean) {
            if (!allowNul && text.indexOf('\u0000') >= 0) {
                throw IllegalArgumentException("MQTT $label 不能包含空字符")
            }
            if (hasUnpairedSurrogate(text)) {
                throw IllegalArgumentException("MQTT $label 包含无效的 UTF-16 代理项")
            }
            if (text.toByteArray(Charsets.UTF_8).size > MAX_UTF8_BYTES) {
                throw IllegalArgumentException("MQTT $label 超过 65535 字节上限")
            }
        }

        internal fun encodeConnectPacket(clientId: String, username: String, password: String): ByteArray {
            validateMqttString(clientId, "clientId", allowNul = false)
            val hasUser = username.isNotEmpty()
            val hasPass = hasUser && password.isNotEmpty()
            if (hasUser) validateMqttString(username, "username", allowNul = false)
            if (hasPass) validateMqttString(password, "password", allowNul = true)
            val body = ByteArrayOutputStream()
            writeUtf8(body, "MQTT")
            body.write(4) // Protocol Level 4 (MQTT 3.1.1)
            var flags = 0x02 // Clean Session
            if (hasUser) flags = flags or 0x80
            if (hasPass) flags = flags or 0x40
            body.write(flags)
            body.write(0)
            body.write(30) // KeepAlive 30s
            writeUtf8(body, clientId)
            if (hasUser) writeUtf8(body, username)
            if (hasPass) writeUtf8(body, password)
            return wrapFixedHeader(packetType = 0x10, variableAndPayload = body.toByteArray())
        }

        internal fun encodePublishPacket(topic: String, payload: ByteArray): ByteArray {
            validateMqttString(topic, "topic", allowNul = false)
            val body = ByteArrayOutputStream()
            writeUtf8(body, topic)
            body.write(payload)
            return wrapFixedHeader(packetType = 0x30, variableAndPayload = body.toByteArray())
        }

        private fun writeUtf8(out: ByteArrayOutputStream, text: String) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            require(bytes.size <= MAX_UTF8_BYTES) { "MQTT UTF-8 字符串超过 65535 字节上限" }
            out.write((bytes.size shr 8) and 0xFF)
            out.write(bytes.size and 0xFF)
            out.write(bytes)
        }

        private fun wrapFixedHeader(packetType: Int, variableAndPayload: ByteArray): ByteArray {
            require(variableAndPayload.size <= MAX_REMAINING_LENGTH) { "MQTT 报文超过剩余长度上限" }
            val out = ByteArrayOutputStream()
            out.write(packetType)
            var x = variableAndPayload.size
            do {
                var encodedByte = x % 128
                x /= 128
                if (x > 0) encodedByte = encodedByte or 128
                out.write(encodedByte)
            } while (x > 0)
            out.write(variableAndPayload)
            return out.toByteArray()
        }
    }
}
