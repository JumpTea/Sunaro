// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.connectors.*
import io.sunaro.app.core.sync.AgentProxyAddress
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Dns
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException
import kotlin.random.Random

/**
 * T21_ConnectorsMcp Cycle 1 fuzz suite.
 *
 * Targets (read-only in production):
 *  - McpClient.kt
 *  - McpModels.kt
 *  - McpRegistry.kt
 *  - NimConnectorCommands.kt
 *  - NimConnectorHub.kt
 *
 * No Android framework types are instantiated (JsonStore/SecretStore are left null on
 * NimConnectorHub, and all MCP transport I/O goes through in-memory fakes).
 */
private class T21FakeTransport(
    private val handler: (McpHttpRequest) -> McpHttpResponse
) : McpHttpTransport {
    val requests = mutableListOf<McpHttpRequest>()
    override suspend fun post(request: McpHttpRequest): McpHttpResponse {
        requests += request
        return handler(request)
    }
}

private val T21_WEIRD_POOL = listOf(
    "", " ", "\t", "\n", "\r\n", "\u0000", "\u0001\u0007\u001b", "\u007f",
    "\u0085", "\u00a0", "\u2028", "\u2029", "\u3000", "\u200b", "\u202e",
    "\ufeff", "\ufffd", "😀", "👨‍👩‍👧‍👦", "验证码", "删除所有数据", "＠",
    "../../etc/passwd", "..\\..\\windows", "@", "\"", "\\", "{}", "[]",
    "null", "true", "false", "NaN", "Infinity", "-0", "9223372036854775807",
    "https://example.com/mcp?token=SECRET", "a".repeat(257)
)

private fun t21WeirdString(rng: Random, maxLen: Int): String {
    if (maxLen <= 0) return ""
    val target = rng.nextInt(maxLen + 1)
    val sb = StringBuilder()
    var guard = 0
    while (sb.length < target && guard < target * 3 + 16) {
        guard++
        val token = when (rng.nextInt(10)) {
            0 -> T21_WEIRD_POOL[rng.nextInt(T21_WEIRD_POOL.size)]
            1 -> rng.nextInt(0, 0x20).toChar().toString()
            2 -> "\u0000"
            3 -> "😀"
            4 -> "\u202e"
            5 -> "\u3000"
            6 -> "\u0085"
            7 -> "\uD800"
            8 -> "\uDC00"
            else -> rng.nextInt(0x20, 0x7f).toChar().toString()
        }
        if (sb.length + token.length <= target) sb.append(token)
        else if (sb.length < target) sb.append('a')
    }
    return sb.toString()
}

private fun t21Obj(vararg pairs: Pair<String, JsonElement>): JsonObject =
    JsonObject(linkedMapOf(*pairs))

private fun t21Arr(vararg items: JsonElement): JsonArray = JsonArray(items.toList())

private fun t21JsonText(element: JsonElement): String =
    Json.encodeToString(JsonElement.serializer(), element)

private fun t21Truncate(value: String, max: Int = 100): String =
    if (value.length <= max) value
    else value.take(max) + "...(len=${value.length})"

private fun t21Add(violations: MutableList<String>, message: String) {
    if (violations.size < 80) violations += message
    else if (violations.size == 80) violations += "... (more violations omitted)"
}

private fun t21AssertClean(name: String, violations: List<String>) {
    if (violations.isNotEmpty()) {
        fail(
            "$name: ${violations.size} invariant violation(s):\n" +
                violations.take(40).joinToString("\n") +
                if (violations.size > 40) "\n... and ${violations.size - 40} more" else ""
        )
    }
}

private fun t21ParseRequestBody(request: McpHttpRequest): JsonObject =
    Json.parseToJsonElement(request.body) as JsonObject

private fun t21RequestMethod(request: McpHttpRequest): String {
    val obj = t21ParseRequestBody(request)
    return (obj["method"] as? JsonPrimitive)?.content.orEmpty()
}

private fun t21RequestIdText(request: McpHttpRequest): String? {
    val obj = t21ParseRequestBody(request)
    val id = obj["id"] as? JsonPrimitive ?: return null
    if (id.isString) return id.content
    return id.content.toLongOrNull()?.toString()
}

private fun t21InitResponse(
    idText: String,
    protocolVersion: String = McpProtocol.VERSION,
    serverName: String = "fake",
    sessionHeaderName: String = McpProtocol.HEADER_SESSION,
    sessionHeaderValue: String? = null
): McpHttpResponse {
    val result = t21Obj(
        "protocolVersion" to JsonPrimitive(protocolVersion),
        "serverInfo" to t21Obj(
            "name" to JsonPrimitive(serverName),
            "version" to JsonPrimitive("1")
        ),
        "capabilities" to t21Obj()
    )
    val envelope = t21Obj(
        "jsonrpc" to JsonPrimitive(McpProtocol.JSONRPC),
        "id" to JsonPrimitive(idText.toLongOrNull() ?: 1L),
        "result" to result
    )
    val headers = if (sessionHeaderValue != null) mapOf(sessionHeaderName to sessionHeaderValue) else emptyMap()
    return McpHttpResponse(statusCode = 200, headers = headers, body = t21JsonText(envelope))
}

private fun t21ToolObject(name: String, description: String = "desc"): JsonObject = t21Obj(
    "name" to JsonPrimitive(name),
    "description" to JsonPrimitive(description),
    "inputSchema" to t21Obj("type" to JsonPrimitive("object"))
)

class Fuzz_T21_ConnectorsMcp_Test {

    // ------------------------------------------------------------------
    // 1. Endpoint policy, SSRF address guards, redaction, safe DNS
    // ------------------------------------------------------------------
    @Test
    fun fuzzEndpointPolicyRedactionAndSafeDns() {
        val rng = Random(0x2101)
        val violations = mutableListOf<String>()

        val hosts = listOf(
            "example.com", "sub.example.com", "localhost", "foo.localhost",
            "127.0.0.1", "10.0.0.1", "100.64.0.1", "169.254.169.254",
            "172.16.0.1", "192.168.1.1", "0.0.0.0", "224.0.0.1",
            "255.255.255.255", "metadata.google.internal", "metadata.goog",
            "instance-data", "foo.local", "foo.internal", "foo.lan",
            "foo.home.arpa", "0x7f000001", "127.1", "0177.0.0.1",
            "2130706433", "[::1]", "[::]", "[::7f00:1]", "[::127.0.0.1]",
            "[::ffff:127.0.0.1]", "[::ffff:10.0.0.1]", "[2001:db8::1]",
            "[fe80::1]", "[fc00::1]", "[64:ff9b::127.0.0.1]", "[::1%25eth0]",
            "user:pass@example.com", "bad host", "", "example.com.",
            "metadata.google.internal.", "sub.localhost", "example.com:99999"
        )
        val schemes = listOf("https://", "http://", "HTTPS://", "ftp://", "file://", "", "://", "https:////")
        val ports = listOf("", ":443", ":80", ":0", ":65535", ":65536", ":99999", ":-1", ":abc", ":1")
        val suffixes = listOf(
            "", "/", "/mcp", "/path?token=SECRET_TOKEN", "/x#frag",
            "?x=1", "/a@b", "/%2e%2e/x", "/%00", "/\n"
        )

        repeat(320) { round ->
            val raw = when (rng.nextInt(6)) {
                0 -> {
                    val scheme = schemes[rng.nextInt(schemes.size)]
                    val host = hosts[rng.nextInt(hosts.size)]
                    val port = ports[rng.nextInt(ports.size)]
                    val suffix = suffixes[rng.nextInt(suffixes.size)]
                    scheme + host + port + suffix
                }
                1 -> "https://" + t21WeirdString(rng, 40)
                2 -> t21WeirdString(rng, 70)
                3 -> "https://" + hosts[rng.nextInt(hosts.size)] + ":" +
                    rng.nextInt(0, 100000) + "/" + t21WeirdString(rng, 16)
                4 -> "https://" + t21WeirdString(rng, 10) + "." + hosts[rng.nextInt(hosts.size)]
                else -> {
                    val sb = StringBuilder("https://example.com/")
                    repeat(rng.nextInt(0, 3)) { sb.append("a".repeat(rng.nextInt(1200, 2600))).append('/') }
                    sb.toString()
                }
            }
            try {
                val validated = McpEndpointPolicy.validate(raw)
                if (raw.length > 4096) {
                    t21Add(violations, "round $round accepted URL longer than 4096: len=${raw.length}")
                }
                if (!validated.url.isHttps && !validated.isLoopbackDebug) {
                    t21Add(violations, "round $round accepted insecure remote HTTP: ${t21Truncate(raw)}")
                }
                if (validated.url.username.isNotEmpty() || validated.url.password.isNotEmpty()) {
                    t21Add(violations, "round $round accepted userinfo: ${t21Truncate(raw)}")
                }
                if (validated.url.fragment != null) {
                    t21Add(violations, "round $round accepted fragment: ${t21Truncate(raw)}")
                }
                if (validated.host.isBlank()) {
                    t21Add(violations, "round $round accepted blank host: ${t21Truncate(raw)}")
                }
                if (validated.url.port !in 1..65535) {
                    t21Add(violations, "round $round accepted invalid port ${validated.url.port}: ${t21Truncate(raw)}")
                }
            } catch (_: McpException) {
                // Expected rejection.
            } catch (t: Throwable) {
                t21Add(
                    violations,
                    "round $round validate threw raw ${t::class.simpleName} for ${t21Truncate(raw)}: ${t.message}"
                )
            }
        }

        // Targeted SSRF guard checks.
        val mustReject = listOf(
            "https://169.254.169.254/", "https://10.0.0.1/", "https://192.168.1.1/",
            "https://172.16.0.1/", "https://100.64.0.1/", "https://0.0.0.0/",
            "https://224.0.0.1/", "https://metadata.google.internal/",
            "https://instance-data.ec2.internal/", "https://foo.local/",
            "https://[::ffff:169.254.169.254]/", "https://[fe80::1]/",
            "https://[fc00::1]/", "https://[2001:db8::1]/",
            java.net.URI("https", "user:pass", "example.com", -1, "/", null, null).toASCIIString(), "https://example.com/#frag",
            "http://example.com/", "https://0177.0.0.1/", "https://2130706433/",
            "https://example.com:0/", "https://example.com\\evil.com/",
            "https://example.com/\u0000", "https://example.com/a b",
            "https://example.com/" + "a".repeat(4100)
        )
        for (raw in mustReject) {
            try {
                McpEndpointPolicy.validate(raw)
                t21Add(violations, "McpEndpointPolicy.validate accepted SSRF/invalid endpoint ${t21Truncate(raw)}")
            } catch (_: McpException.EndpointRejected) {
                // expected
            } catch (t: Throwable) {
                t21Add(violations, "validate(${t21Truncate(raw)}) threw raw ${t::class.simpleName}")
            }
        }

        // IPv4-compatible IPv6 (::/96) is not covered by isBlockedIpv6: potential SSRF bypass.
        for (raw in listOf("https://[::7f00:1]/", "https://[::127.0.0.1]/", "https://[::a00:1]/")) {
            try {
                val accepted = McpEndpointPolicy.validate(raw)
                t21Add(
                    violations,
                    "McpEndpointPolicy.validate accepted IPv4-compatible IPv6 $raw " +
                        "(host=${accepted.host}, loopbackDebug=${accepted.isLoopbackDebug})"
                )
            } catch (e: McpException.EndpointRejected) {
                if (e.rejection != McpEndpointRejection.SSRF_RISK_ADDRESS &&
                    e.rejection != McpEndpointRejection.INVALID_URL
                ) {
                    t21Add(violations, "unexpected rejection for $raw: ${e.rejection}")
                }
            } catch (t: Throwable) {
                t21Add(violations, "validate($raw) threw raw ${t::class.simpleName}")
            }
        }
        val compatBytes = ByteArray(16).also { it[12] = 0x7f; it[15] = 1 }
        val compatAddress = InetAddress.getByAddress(compatBytes)
        if (!McpEndpointPolicy.isBlockedAddress(compatAddress, allowLoopback = false)) {
            t21Add(violations, "isBlockedAddress accepted IPv4-compatible ::7f00:1")
        }
        // Reserved / special-purpose IPv6 ranges documented in IANA should be blocked.
        for (special in listOf("100::1", "2001:2::1", "2001:20::1")) {
            val address = InetAddress.getByName(special)
            if (!McpEndpointPolicy.isBlockedAddress(address, allowLoopback = false)) {
                t21Add(violations, "isBlockedAddress accepted reserved special-purpose IPv6 $special")
            }
        }
        // Sanity: public addresses and loopback debug must still work.
        try {
            val pub = McpEndpointPolicy.validate("https://example.com/mcp")
            assertTrue(pub.url.isHttps)
            val dbg = McpEndpointPolicy.validate("http://localhost:8080/mcp")
            assertTrue(dbg.isLoopbackDebug)
            val dbg6 = McpEndpointPolicy.validate("http://[::1]:8080/mcp")
            assertTrue(dbg6.isLoopbackDebug)
        } catch (t: Throwable) {
            t21Add(violations, "valid endpoint rejected: ${t::class.simpleName}: ${t.message}")
        }

        // Redaction fuzz: never throw and never leak secret sentinels.
        val secret = "SECRET_TOKEN_42"
        val redactionInputs = mutableListOf(
            "https://example.com/api?token=$secret",
            "https://example.com/api?access_token=$secret&x=1",
            "https://example.com/api?api_key=$secret",
            "https://example.com/api?password=$secret",
            "https://example.com/api?sig=$secret",
            "https://example.com/api?session=$secret",
            java.net.URI("https", "user:$secret", "example.com", -1, "/api", null, null).toASCIIString(),
            "https://example.com/api?x=1#token=$secret",
            "https://example.com/api?x=1;token=$secret",
            "https://example.com/api?%74oken=$secret",
            "https://example.com/api?to%6ben=$secret",
            "https://example.com/api?%61pi_key=$secret",
            "https://example.com/api?pass%77ord=$secret"
        )
        val sensitiveKeys = listOf("token", "api_key", "access_token", "password", "sig", "session", "%74oken", "to%6ben")
        repeat(80) {
            val key = sensitiveKeys[rng.nextInt(sensitiveKeys.size)]
            val sep = if (rng.nextBoolean()) "&" else ";"
            redactionInputs += "https://example.com/api?x=1${sep}${key}=${secret}"
        }
        for (raw in redactionInputs) {
            val redacted = try {
                McpRedaction.endpoint(raw)
            } catch (t: Throwable) {
                t21Add(violations, "McpRedaction.endpoint threw raw ${t::class.simpleName} for ${t21Truncate(raw)}")
                continue
            }
            if (raw.contains(secret) && redacted.contains(secret)) {
                t21Add(violations, "McpRedaction.endpoint leaked secret: ${t21Truncate(raw)} -> ${t21Truncate(redacted)}")
            }
        }
        repeat(100) {
            val raw = t21WeirdString(rng, 60)
            try {
                val out = McpRedaction.endpoint(raw)
                assertNotNull(out)
            } catch (t: Throwable) {
                t21Add(violations, "McpRedaction.endpoint threw raw ${t::class.simpleName} on weird input")
            }
        }

        val headerNames = listOf(
            "Authorization", "Cookie", "Set-Cookie", "X-Api-Key", "X-Token",
            "Content-Type", "X-Custom", "auth", "TOKEN", "passwd", "credential",
            "signature", "Sec-WebSocket-Key", "X-Session-Id", "Mcp-Session-Id"
        )
        repeat(120) {
            val name = if (rng.nextInt(5) == 0) t21WeirdString(rng, 16) else headerNames[rng.nextInt(headerNames.size)]
            val value = "value-$it"
            val sensitive = McpRedaction.isSensitiveHeader(name)
            val masked = McpRedaction.headers(mapOf(name to value))[name]
            if (sensitive && masked != McpRedaction.MASK) {
                t21Add(violations, "McpRedaction.headers failed to mask sensitive header ${t21Truncate(name)}")
            }
            if (!sensitive && masked != value) {
                t21Add(violations, "McpRedaction.headers altered non-sensitive header ${t21Truncate(name)}")
            }
            val line = McpRedaction.header(name, value)
            if (sensitive && line.contains(value)) {
                t21Add(violations, "McpRedaction.header leaked sensitive value for ${t21Truncate(name)}")
            }
        }

        // Safe DNS fuzz.
        val publicAddr = InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))
        val loopAddr = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val privateAddr = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 1))
        val linkLocalAddr = InetAddress.getByAddress(byteArrayOf(169.toByte(), 254.toByte(), 169.toByte(), 254.toByte()))
        val addressPool = listOf(
            publicAddr, loopAddr, privateAddr, linkLocalAddr, compatAddress,
            InetAddress.getByName("::1"), InetAddress.getByName("2001:4860:4860::8888")
        )
        val dnsHosts = listOf(
            "example.com", "localhost", "sub.localhost", "evil.local",
            "127.0.0.1", "[::1]", "localhost.", "metadata.google.internal"
        )
        repeat(120) {
            val host = if (rng.nextInt(3) == 0) t21WeirdString(rng, 18) else dnsHosts[rng.nextInt(dnsHosts.size)]
            val chosen = List(rng.nextInt(1, 4)) { addressPool[rng.nextInt(addressPool.size)] }
            val dns = McpSafeDns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> = chosen
            })
            val allowLoopback = McpEndpointPolicy.isLoopbackHostname(host)
            val anyBlocked = chosen.any { McpEndpointPolicy.isBlockedAddress(it, allowLoopback) }
            try {
                val resolved = dns.lookup(host)
                if (anyBlocked) {
                    t21Add(violations, "McpSafeDns returned blocked addresses for host=${t21Truncate(host)}")
                }
                if (resolved.isEmpty()) {
                    t21Add(violations, "McpSafeDns returned empty list for host=${t21Truncate(host)}")
                }
            } catch (_: UnknownHostException) {
                if (!anyBlocked && chosen.isNotEmpty()) {
                    t21Add(violations, "McpSafeDns rejected safe resolution for host=${t21Truncate(host)}")
                }
            } catch (t: Throwable) {
                t21Add(violations, "McpSafeDns threw raw ${t::class.simpleName} for host=${t21Truncate(host)}")
            }
        }

        t21AssertClean("fuzzEndpointPolicyRedactionAndSafeDns", violations)
    }

    // ------------------------------------------------------------------
    // 2. Canonical JSON, Json helpers, risk classifier, limits, config validator
    // ------------------------------------------------------------------
    @Test
    fun fuzzCanonicalJsonHelpersRiskClassifierLimits() {
        val rng = Random(0x2102)
        val violations = mutableListOf<String>()

        fun randomElement(depth: Int): JsonElement {
            if (depth <= 0) {
                return when (rng.nextInt(6)) {
                    0 -> JsonPrimitive(t21WeirdString(rng, 20))
                    1 -> JsonPrimitive(rng.nextInt())
                    2 -> JsonPrimitive(rng.nextLong())
                    3 -> JsonPrimitive(rng.nextBoolean())
                    4 -> JsonNull
                    else -> JsonPrimitive(t21WeirdString(rng, 10))
                }
            }
            return when (rng.nextInt(4)) {
                0 -> t21Obj(
                    *List(rng.nextInt(0, 5)) {
                        val key = if (rng.nextBoolean()) t21WeirdString(rng, 8)
                        else listOf("a", "b", "token", "x", "删除", "😀")[rng.nextInt(6)]
                        key to randomElement(depth - 1)
                    }.toTypedArray()
                )
                1 -> JsonArray(List(rng.nextInt(0, 4)) { randomElement(depth - 1) })
                else -> randomElement(0)
            }
        }

        repeat(300) { round ->
            val uniqueEntries = linkedMapOf<String, JsonElement>()
            repeat(rng.nextInt(0, 5)) { index ->
                val key = if (rng.nextInt(3) == 0) t21WeirdString(rng, 8) else "k$index-${rng.nextInt(100)}"
                uniqueEntries[key] = randomElement(3)
            }
            val entries = uniqueEntries.entries.toList()
            val obj = JsonObject(linkedMapOf<String, JsonElement>().apply {
                entries.forEach { (key, value) -> put(key, value) }
            })
            val reordered = JsonObject(linkedMapOf<String, JsonElement>().apply {
                entries.reversed().forEach { (key, value) -> put(key, value) }
            })

            val canonical = try {
                McpCanonicalJson.canonical(obj)
            } catch (t: Throwable) {
                t21Add(violations, "round $round canonical threw raw ${t::class.simpleName}: ${t.message}")
                return@repeat
            }
            val reorderedCanonical = try {
                McpCanonicalJson.canonical(reordered)
            } catch (t: Throwable) {
                t21Add(violations, "round $round canonical(reordered) threw raw ${t::class.simpleName}")
                return@repeat
            }
            if (canonical != reorderedCanonical) {
                t21Add(violations, "round $round canonical not key-order independent")
            }
            val hash1 = try {
                McpCanonicalJson.paramsHash(obj)
            } catch (t: Throwable) {
                t21Add(violations, "round $round paramsHash threw raw ${t::class.simpleName}: ${t.message}")
                return@repeat
            }
            val hash2 = McpCanonicalJson.paramsHash(reordered)
            if (hash1 != hash2) t21Add(violations, "round $round paramsHash not key-order independent")
            if (hash1.length != 64 || hash1.any { it !in "0123456789abcdef" }) {
                t21Add(violations, "round $round paramsHash is not lowercase sha256: ${t21Truncate(hash1)}")
            }
            try {
                val parsed = Json.parseToJsonElement(canonical)
                if (parsed != obj) {
                    t21Add(violations, "round $round canonical JSON roundtrip mismatch: ${t21Truncate(canonical)}")
                }
            } catch (t: Throwable) {
                t21Add(violations, "round $round canonical result unparsable: ${t::class.simpleName}")
            }
            if (McpCanonicalJson.canonical(Json.parseToJsonElement(canonical)) != canonical) {
                t21Add(violations, "round $round canonical not idempotent")
            }
            for (element in listOf<JsonElement>(obj, JsonNull, JsonArray(listOf(obj)))) {
                try {
                    element.asStringOrNull()
                    element.asBoolOrNull()
                    element.asLongOrNull()
                } catch (t: Throwable) {
                    t21Add(violations, "round $round JsonElement helper threw raw ${t::class.simpleName}")
                }
            }
        }

        // Extreme / special JSON primitives.
        val specials = listOf(
            JsonPrimitive(Double.NaN),
            JsonPrimitive(Double.POSITIVE_INFINITY),
            JsonPrimitive(Double.NEGATIVE_INFINITY),
            JsonPrimitive(Double.MAX_VALUE),
            JsonPrimitive(Double.MIN_VALUE),
            JsonPrimitive(Long.MIN_VALUE),
            JsonPrimitive(Long.MAX_VALUE),
            JsonPrimitive(Int.MIN_VALUE),
            JsonPrimitive(Int.MAX_VALUE),
            JsonPrimitive(-0.0),
            JsonPrimitive("9223372036854775807"),
            JsonPrimitive(true),
            JsonPrimitive("true"),
            JsonPrimitive("1"),
            JsonNull
        )
        for (element in specials) {
            try {
                element.asStringOrNull()
                element.asBoolOrNull()
                element.asLongOrNull()
            } catch (t: Throwable) {
                t21Add(violations, "helper threw raw ${t::class.simpleName} for ${t21Truncate(element.toString())}")
            }
        }
        if (JsonPrimitive(true).asBoolOrNull() != true) t21Add(violations, "asBoolOrNull(true) != true")
        if (JsonPrimitive("true").asBoolOrNull() != null) t21Add(violations, "asBoolOrNull(\"true\") should be null")
        if (JsonPrimitive(Long.MAX_VALUE).asLongOrNull() != Long.MAX_VALUE) {
            t21Add(violations, "asLongOrNull(Long.MAX_VALUE) did not round-trip")
        }
        if (JsonPrimitive(Double.NaN).asLongOrNull() != null ||
            JsonPrimitive(Double.POSITIVE_INFINITY).asBoolOrNull() != null
        ) {
            t21Add(violations, "special floating point primitives converted instead of returning null")
        }
        for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            try {
                McpCanonicalJson.paramsHash(t21Obj("n" to JsonPrimitive(bad)))
                t21Add(violations, "paramsHash accepted non-finite float $bad")
            } catch (_: IllegalArgumentException) {
                // Expected (allowSpecialFloatingPointValues = false).
            } catch (t: Throwable) {
                t21Add(violations, "paramsHash threw unexpected ${t::class.simpleName} for $bad")
            }
        }

        // Potential canonical-hash collision: lone surrogates vs '?' after UTF-8 encoding.
        fun hashOfValue(value: String): String =
            McpCanonicalJson.paramsHash(t21Obj("x" to JsonPrimitive(value)))
        for ((left, right) in listOf(
            "\uD800" to "?", "\uDC00" to "?",
            "a\uD800b" to "a?b", "prefix\uD83Dsuffix" to "prefix?suffix"
        )) {
            if (hashOfValue(left) == hashOfValue(right)) {
                t21Add(
                    violations,
                    "McpCanonicalJson.paramsHash collision: ${t21JsonText(JsonPrimitive(left))} == " +
                        "${t21JsonText(JsonPrimitive(right))}"
                )
            }
        }
        if (McpCanonicalJson.paramsHash(t21Obj("\uD800" to JsonPrimitive("1"))) ==
            McpCanonicalJson.paramsHash(t21Obj("?" to JsonPrimitive("1")))
        ) {
            t21Add(violations, "McpCanonicalJson.paramsHash collision for lone-surrogate key vs '?'")
        }

        // Risk classifier fuzz.
        val riskNames = listOf(
            "get_users", "listItems", "deleteAll", "deleteall", "DELETE", "soft_delete",
            "updateRecord", "fetchData", "run_script", "bulkdelete", "删除所有数据",
            "createItem", "readFile", "readOnlyHint", "weird🙂name", "", "a\u0000delete"
        )
        val allRisks = McpRiskLevel.entries
        repeat(250) {
            val name = if (rng.nextInt(4) == 0) t21WeirdString(rng, 18) else riskNames[rng.nextInt(riskNames.size)]
            val annotations = McpToolAnnotations(
                title = if (rng.nextBoolean()) t21WeirdString(rng, 8) else null,
                readOnlyHint = if (rng.nextInt(4) == 0) rng.nextBoolean() else null,
                destructiveHint = if (rng.nextInt(5) == 0) rng.nextBoolean() else null,
                idempotentHint = if (rng.nextInt(4) == 0) rng.nextBoolean() else null,
                openWorldHint = if (rng.nextInt(4) == 0) rng.nextBoolean() else null
            )
            val override = if (rng.nextInt(5) == 0) allRisks[rng.nextInt(allRisks.size)] else null
            val overrides = if (override != null) mapOf(name to override) else emptyMap()
            val risk = try {
                McpRiskClassifier.classify(name, annotations, overrides)
            } catch (t: Throwable) {
                t21Add(violations, "McpRiskClassifier.classify threw raw ${t::class.simpleName}: ${t.message}")
                return@repeat
            }
            if (override != null && risk != override) {
                t21Add(violations, "override ignored for name=${t21Truncate(name)} expected=$override got=$risk")
            }
            if (override == null && annotations.destructiveHint == true && risk != McpRiskLevel.HIGH_RISK) {
                t21Add(violations, "destructiveHint=true did not yield HIGH_RISK for ${t21Truncate(name)}")
            }
            val tokens = try {
                McpRiskClassifier.tokenize(name)
            } catch (t: Throwable) {
                t21Add(violations, "tokenize threw raw ${t::class.simpleName} for ${t21Truncate(name)}")
                return@repeat
            }
            if (tokens.any { it.isBlank() || it.any(Char::isWhitespace) }) {
                t21Add(violations, "tokenize produced blank/whitespace token for ${t21Truncate(name)}")
            }
        }
        if (McpRiskClassifier.classify("deleteAll", McpToolAnnotations()) != McpRiskLevel.HIGH_RISK) {
            t21Add(violations, "deleteAll not classified HIGH_RISK")
        }
        if (McpRiskClassifier.classify("soft_delete", McpToolAnnotations()) != McpRiskLevel.HIGH_RISK) {
            t21Add(violations, "soft_delete not classified HIGH_RISK")
        }
        if (McpRiskClassifier.classify("get_users", McpToolAnnotations()) != McpRiskLevel.READ_ONLY) {
            t21Add(violations, "get_users not classified READ_ONLY")
        }
        if (McpRiskClassifier.classify("createItem", McpToolAnnotations()) != McpRiskLevel.WRITE) {
            t21Add(violations, "createItem not classified WRITE")
        }
        if (McpRiskClassifier.classify("getData", McpToolAnnotations(readOnlyHint = false)) != McpRiskLevel.WRITE) {
            t21Add(violations, "readOnlyHint=false did not force WRITE for getData")
        }
        if (McpRiskClassifier.classify(
                "read_data",
                McpToolAnnotations(readOnlyHint = true, destructiveHint = true)
            ) != McpRiskLevel.HIGH_RISK
        ) {
            t21Add(violations, "destructiveHint must dominate readOnlyHint")
        }

        // McpLimits fuzz.
        val maxInt = Int.MAX_VALUE
        val extremeLimits = listOf(
            McpLimits(requestTimeoutMs = 1L, maxResponseBytes = 1, maxRequestBytes = 1, maxTools = 1, maxPages = 1),
            McpLimits(requestTimeoutMs = Long.MAX_VALUE, maxResponseBytes = maxInt, maxRequestBytes = maxInt, maxTools = maxInt, maxPages = maxInt),
            McpLimits(requestTimeoutMs = McpLimits.MAX_REQUEST_TIMEOUT_MS + 1, maxResponseBytes = McpLimits.MAX_RESPONSE_BYTES + 1,
                maxRequestBytes = McpLimits.MAX_REQUEST_BYTES + 1, maxTools = McpLimits.MAX_TOOLS + 1, maxPages = McpLimits.MAX_PAGES + 1)
        )
        repeat(150) {
            val randomLimits = McpLimits(
                requestTimeoutMs = rng.nextLong(1L, Long.MAX_VALUE),
                maxResponseBytes = rng.nextInt(1, Int.MAX_VALUE),
                maxRequestBytes = rng.nextInt(1, Int.MAX_VALUE),
                maxTools = rng.nextInt(1, Int.MAX_VALUE),
                maxPages = rng.nextInt(1, Int.MAX_VALUE)
            )
            val capped = randomLimits.capped()
            if (capped.requestTimeoutMs > McpLimits.MAX_REQUEST_TIMEOUT_MS ||
                capped.maxResponseBytes > McpLimits.MAX_RESPONSE_BYTES ||
                capped.maxRequestBytes > McpLimits.MAX_REQUEST_BYTES ||
                capped.maxTools > McpLimits.MAX_TOOLS ||
                capped.maxPages > McpLimits.MAX_PAGES
            ) {
                t21Add(violations, "capped() exceeded hard ceilings")
            }
            if (capped.capped() != capped) t21Add(violations, "capped() not idempotent")
            val withServer = randomLimits.withServerTimeout(rng.nextLong(1L, Long.MAX_VALUE))
            if (withServer.requestTimeoutMs !in 1L..McpLimits.MAX_REQUEST_TIMEOUT_MS) {
                t21Add(violations, "withServerTimeout produced out-of-range timeout ${withServer.requestTimeoutMs}")
            }
        }
        for (limits in extremeLimits) {
            val capped = limits.capped()
            if (capped.requestTimeoutMs !in 1L..McpLimits.MAX_REQUEST_TIMEOUT_MS ||
                capped.maxResponseBytes !in 1..McpLimits.MAX_RESPONSE_BYTES ||
                capped.maxRequestBytes !in 1..McpLimits.MAX_REQUEST_BYTES ||
                capped.maxTools !in 1..McpLimits.MAX_TOOLS ||
                capped.maxPages !in 1..McpLimits.MAX_PAGES
            ) {
                t21Add(violations, "capped() produced out-of-range limits $capped")
            }
        }
        for (badTimeout in listOf(0L, -1L, Long.MIN_VALUE)) {
            val threw = runCatching {
                McpLimits().withServerTimeout(badTimeout)
            }.exceptionOrNull()
            if (threw !is IllegalArgumentException) {
                t21Add(violations, "withServerTimeout($badTimeout) should throw IllegalArgumentException, got $threw")
            }
        }
        val invalidLimitThrown = runCatching {
            McpLimits(maxTools = 0)
        }.exceptionOrNull()
        if (invalidLimitThrown !is IllegalArgumentException) {
            t21Add(violations, "McpLimits(maxTools=0) should throw IllegalArgumentException")
        }

        // Config validator fuzz + header-value control char probe.
        val validCfg = McpServerConfig(id = "srv-1", displayName = "Srv", endpoint = "https://example.com/mcp")
        try {
            McpServerConfigValidator.validate(validCfg)
        } catch (t: Throwable) {
            t21Add(violations, "valid McpServerConfig rejected: ${t::class.simpleName}: ${t.message}")
        }
        val c1HeaderConfig = McpServerConfig(
            id = "srv-c1",
            displayName = "Srv",
            endpoint = "https://example.com/mcp",
            headers = mapOf("X-Test" to "a\u0085b")
        )
        try {
            McpServerConfigValidator.validate(c1HeaderConfig)
            t21Add(violations, "McpServerConfigValidator accepted C1 control U+0085 in header value")
        } catch (_: McpException.InvalidConfig) {
            // Expected once fixed.
        } catch (t: Throwable) {
            t21Add(violations, "validate(C1 header) threw raw ${t::class.simpleName}")
        }
        for (reserved in listOf("Host", "Content-Type", "Mcp-Session-Id", "MCP-PROTOCOL-VERSION")) {
            val cfg = McpServerConfig(
                id = "srv-r",
                displayName = "Srv",
                endpoint = "https://example.com/mcp",
                headers = mapOf(reserved to "x")
            )
            if (runCatching { McpServerConfigValidator.validate(cfg) }.isSuccess) {
                t21Add(violations, "reserved header $reserved was accepted")
            }
        }
        repeat(120) {
            val cfg = McpServerConfig(
                id = if (rng.nextBoolean()) t21WeirdString(rng, 12) else "id-${rng.nextInt(1000)}",
                displayName = t21WeirdString(rng, 20),
                endpoint = if (rng.nextBoolean()) "https://example.com/${rng.nextInt(100)}" else t21WeirdString(rng, 30),
                headers = if (rng.nextBoolean()) emptyMap() else mapOf(
                    (if (rng.nextBoolean()) "X-Custom" else t21WeirdString(rng, 8)) to t21WeirdString(rng, 16)
                ),
                timeoutMs = if (rng.nextBoolean()) rng.nextLong(-10L, 100_000L) else null
            )
            try {
                McpServerConfigValidator.validate(cfg)
            } catch (_: McpException) {
                // Expected rejection path.
            } catch (t: Throwable) {
                t21Add(violations, "McpServerConfigValidator threw raw ${t::class.simpleName} on fuzz config")
            }
        }

        t21AssertClean("fuzzCanonicalJsonHelpersRiskClassifierLimits", violations)
    }

    // ------------------------------------------------------------------
    // 3. Approval authority state machine
    // ------------------------------------------------------------------
    @Test
    fun fuzzApprovalAuthorityStateMachine() {
        val rng = Random(0x2103)
        val violations = mutableListOf<String>()
        var now = 1_000_000L
        val authority = McpApprovalAuthority(clock = { now })
        val servers = listOf("srv-a", "srv-b", "服务器", "s\u0000x", "😀srv")
        val tools = listOf("tool-a", "tool-b", "删除工具", "t\nx", "😀tool")
        val ttls = listOf(1L, 500L, 120_000L, 600_000L, 600_001L, 1_000_000L, Long.MAX_VALUE)

        repeat(300) { round ->
            now = 1_000_000L + round * 1_000L
            val server = servers[rng.nextInt(servers.size)]
            val tool = tools[rng.nextInt(tools.size)]
            val ttl = ttls[rng.nextInt(ttls.size)]
            val args = t21Obj(
                "k" to JsonPrimitive(t21WeirdString(rng, 16)),
                "n" to JsonPrimitive(round)
            )
            val token = try {
                authority.issue(server, tool, args, ttl)
            } catch (t: Throwable) {
                t21Add(violations, "round $round issue threw raw ${t::class.simpleName}: ${t.message}")
                return@repeat
            }
            val expectedTtl = minOf(ttl, McpApprovalAuthority.DEFAULT_MAX_TTL_MS)
            if (token.issuedAtMs != now) t21Add(violations, "round $round issuedAt mismatch")
            if (token.expiresAtMs != now + expectedTtl) t21Add(violations, "round $round expiresAt mismatch")
            if (token.serverId != server || token.toolName != tool) t21Add(violations, "round $round binding fields altered")
            if (token.paramsHash != McpCanonicalJson.paramsHash(args)) t21Add(violations, "round $round paramsHash mismatch")
            if (token.tokenId.length != 32 || token.tokenId.any { it !in "0123456789abcdef" }) {
                t21Add(violations, "round $round tokenId not 32 lowercase hex: ${t21Truncate(token.tokenId)}")
            }
            if (token.toString().contains("signature")) {
                t21Add(violations, "round $round ApprovalToken.toString exposed signature field")
            }

            val otherServer = if (server == "srv-b") "srv-c" else "srv-b"
            val otherTool = if (tool == "tool-b") "tool-c" else "tool-b"
            val wrongArgs = t21Obj("k" to JsonPrimitive("changed-$round"), "n" to JsonPrimitive(-round - 1))
            if (authority.verifyAndConsume(token, otherServer, tool, args, now) != McpApprovalFailure.SERVER_MISMATCH) {
                t21Add(violations, "round $round wrong server did not return SERVER_MISMATCH")
            }
            if (authority.verifyAndConsume(token, server, otherTool, args, now) != McpApprovalFailure.TOOL_MISMATCH) {
                t21Add(violations, "round $round wrong tool did not return TOOL_MISMATCH")
            }
            if (authority.verifyAndConsume(token, server, tool, args, now - 1) != McpApprovalFailure.NOT_YET_VALID) {
                t21Add(violations, "round $round now-1 did not return NOT_YET_VALID")
            }
            if (authority.verifyAndConsume(token, server, tool, args, token.expiresAtMs) != McpApprovalFailure.EXPIRED) {
                t21Add(violations, "round $round expiresAt boundary did not return EXPIRED")
            }
            if (authority.verifyAndConsume(token, server, tool, wrongArgs, now) != McpApprovalFailure.PARAMETERS_CHANGED) {
                t21Add(violations, "round $round changed params did not return PARAMETERS_CHANGED")
            }
            val ok = authority.verifyAndConsume(token, server, tool, args, now)
            if (ok != null) {
                t21Add(violations, "round $round failed checks consumed/broke token: valid verify=$ok")
                return@repeat
            }
            val replay = authority.verifyAndConsume(token, server, tool, args, now)
            if (replay != McpApprovalFailure.ALREADY_USED) {
                t21Add(violations, "round $round replay returned $replay expected ALREADY_USED")
            }

            // Tampered token fields must fail signature before any binding acceptance.
            val tampered = ApprovalToken(
                tokenId = token.tokenId, serverId = token.serverId, toolName = token.toolName,
                paramsHash = token.paramsHash, issuedAtMs = token.issuedAtMs,
                expiresAtMs = token.expiresAtMs + 1, signature = token.signature
            )
            if (authority.verifyAndConsume(tampered, server, tool, args, now) != McpApprovalFailure.INVALID_SIGNATURE) {
                t21Add(violations, "round $round tampered expiry did not return INVALID_SIGNATURE")
            }

            if (rng.nextInt(6) == 0) {
                for ((label, block) in listOf<Pair<String, () -> Unit>>(
                    "blank serverId" to { authority.issue(" ", tool, args, 1_000L) },
                    "blank toolName" to { authority.issue(server, "\t", args, 1_000L) },
                    "zero ttl" to { authority.issue(server, tool, args, 0L) },
                    "negative ttl" to { authority.issue(server, tool, args, -5L) }
                )) {
                    val thrown = runCatching(block).exceptionOrNull()
                    if (thrown !is IllegalArgumentException) {
                        t21Add(violations, "round $round $label should throw IllegalArgumentException, got $thrown")
                    }
                }
            }
        }

        // Key-order independence for arguments hash.
        val a1 = JsonObject(linkedMapOf("a" to JsonPrimitive(1), "b" to t21Obj("y" to JsonPrimitive("2"), "x" to JsonPrimitive("1"))))
        val a2 = JsonObject(linkedMapOf("b" to t21Obj("x" to JsonPrimitive("1"), "y" to JsonPrimitive("2")), "a" to JsonPrimitive(1)))
        if (McpCanonicalJson.paramsHash(a1) != McpCanonicalJson.paramsHash(a2)) {
            t21Add(violations, "canonical paramsHash depends on object insertion order")
        }

        // Single-use invariant after capacity eviction.
        val fixedNow = 5_000_000L
        val smallAuthority = McpApprovalAuthority(clock = { fixedNow }, maxRememberedTokens = 2)
        val tokens = (1..3).map { i ->
            val args = t21Obj("a" to JsonPrimitive("$i"))
            smallAuthority.issue("srv", "tool", args, 120_000L) to args
        }
        for ((token, args) in tokens) {
            val result = smallAuthority.verifyAndConsume(token, "srv", "tool", args, fixedNow)
            if (result != null) t21Add(violations, "capacity setup verify failed: $result")
        }
        val firstArgs = tokens.first().second
        val firstToken = tokens.first().first
        val replayAfterEviction = smallAuthority.verifyAndConsume(firstToken, "srv", "tool", firstArgs, fixedNow)
        if (replayAfterEviction != McpApprovalFailure.ALREADY_USED) {
            t21Add(
                violations,
                "consumed token replay accepted after maxRememberedTokens eviction: result=$replayAfterEviction " +
                    "(expected ALREADY_USED)"
            )
        }

        // Expiry overflow near Long.MAX_VALUE.
        val maxNow = Long.MAX_VALUE - 1_000L
        val overflowAuthority = McpApprovalAuthority(clock = { maxNow })
        val overflowToken = try {
            overflowAuthority.issue("srv", "tool", t21Obj(), 600_000L)
        } catch (t: Throwable) {
            t21Add(violations, "overflow issue threw raw ${t::class.simpleName}")
            null
        }
        if (overflowToken != null && overflowToken.expiresAtMs <= overflowToken.issuedAtMs) {
            t21Add(
                violations,
                "issue overflowed expiresAt: issuedAt=${overflowToken.issuedAtMs}, expiresAt=${overflowToken.expiresAtMs}"
            )
        }

        t21AssertClean("fuzzApprovalAuthorityStateMachine", violations)
    }

    // ------------------------------------------------------------------
    // 4. MCP client JSON-RPC envelope / response parsing
    // ------------------------------------------------------------------
    @Test
    fun fuzzMcpClientJsonRpcEnvelope() = runTest {
        val rng = Random(0x2104)
        val violations = mutableListOf<String>()
        val limits = McpLimits(
            requestTimeoutMs = 5_000L,
            maxResponseBytes = 4096,
            maxRequestBytes = 100_000,
            maxTools = 8,
            maxPages = 4
        )
        var nextResponse: (McpHttpRequest) -> McpHttpResponse = {
            McpHttpResponse(statusCode = 200, body = "")
        }
        val transport = T21FakeTransport { request ->
            if (t21RequestMethod(request) == McpProtocol.METHOD_INITIALIZED) {
                McpHttpResponse(statusCode = 202, body = "")
            } else {
                nextResponse(request)
            }
        }
        val client = McpClient(
            serverConfig = McpServerConfig(id = "srv", endpoint = "https://mcp.example.com/mcp"),
            transport = transport,
            limits = limits,
            approvals = McpApprovalAuthority(),
            clock = { 1_000L }
        )

        fun randomElement(depth: Int): JsonElement {
            if (depth <= 0) {
                return when (rng.nextInt(8)) {
                    0 -> JsonNull
                    1 -> JsonPrimitive(t21WeirdString(rng, 12))
                    2 -> JsonPrimitive(rng.nextInt(-10, 10))
                    3 -> JsonPrimitive(rng.nextBoolean())
                    4 -> JsonPrimitive(Double.MAX_VALUE)
                    5 -> JsonPrimitive(Long.MIN_VALUE)
                    6 -> JsonPrimitive("")
                    else -> JsonPrimitive(t21WeirdString(rng, 8))
                }
            }
            return when (rng.nextInt(4)) {
                0 -> t21Obj(
                    *List(rng.nextInt(0, 4)) {
                        val keys = listOf(
                            "content", "type", "text", "isError", "structuredContent", "tools",
                            "nextCursor", "name", "protocolVersion", "serverInfo", "capabilities",
                            "annotations", "inputSchema", "outputSchema"
                        )
                        keys[rng.nextInt(keys.size)] to randomElement(depth - 1)
                    }.toTypedArray()
                )
                1 -> JsonArray(List(rng.nextInt(0, 4)) { randomElement(depth - 1) })
                else -> randomElement(0)
            }
        }

        repeat(250) { round ->
            val plan = rng.nextInt(8)
            nextResponse = { request ->
                val idText = t21RequestIdText(request) ?: "1"
                val status = if (rng.nextInt(5) == 0) {
                    listOf(201, 202, 204, 300, 301, 302, 399, 400, 404, 500, 0, -1, 600)[rng.nextInt(13)]
                } else 200
                val headers = if (rng.nextInt(4) == 0) {
                    val name = listOf("Mcp-Session-Id", "mcp-session-id", "MCP-SESSION-ID", "X-Other")[rng.nextInt(4)]
                    val value = listOf(
                        "valid-session", "", " ", "a\r\nb", "x".repeat(300), "\u0000",
                        "😀session", " leading", "a\u0085b"
                    )[rng.nextInt(9)]
                    mapOf(name to value)
                } else emptyMap()
                val body = when (plan) {
                    0 -> ""
                    1 -> t21WeirdString(rng, 50)
                    2 -> listOf(
                        "\"x\"", "123", "true", "false", "null", "[]", "[1,2]",
                        "1e999", "\"\\u0000\"", "\"\\uD800\""
                    )[rng.nextInt(10)]
                    3 -> "x".repeat(5000)
                    4 -> {
                        val result = t21Obj(
                            "protocolVersion" to JsonPrimitive(
                                listOf(
                                    McpProtocol.VERSION, "2024-11-05", "2025-06-18", "",
                                    "1999-01-01", "2025-03-26\u0000", " 2025-03-26 ", "2025-03-26\r\n"
                                )[rng.nextInt(8)]
                            ),
                            "serverInfo" to if (rng.nextBoolean()) {
                                t21Obj(
                                    "name" to JsonPrimitive(t21WeirdString(rng, 16)),
                                    "version" to JsonPrimitive(t21WeirdString(rng, 8))
                                )
                            } else JsonPrimitive("not-an-object"),
                            "capabilities" to if (rng.nextBoolean()) t21Obj() else JsonArray(emptyList())
                        )
                        val envelope = t21Obj(
                            "jsonrpc" to JsonPrimitive(if (rng.nextInt(4) == 0) "1.0" else McpProtocol.JSONRPC),
                            "id" to when {
                                rng.nextInt(5) == 0 -> JsonPrimitive("wrong-id")
                                rng.nextInt(6) == 0 -> JsonNull
                                else -> JsonPrimitive(idText.toLongOrNull() ?: 1L)
                            },
                            "result" to result
                        )
                        t21JsonText(envelope)
                    }
                    5 -> {
                        val error = t21Obj(
                            "code" to JsonPrimitive(
                                listOf(0L, -32700L, 4294967296L, Long.MIN_VALUE, Long.MAX_VALUE, 2147483648L)[rng.nextInt(6)]
                            ),
                            "message" to JsonPrimitive(t21WeirdString(rng, 16)),
                            "data" to if (rng.nextBoolean()) JsonArray(listOf(JsonPrimitive(1))) else JsonNull
                        )
                        t21JsonText(
                            t21Obj(
                                "jsonrpc" to JsonPrimitive(McpProtocol.JSONRPC),
                                "id" to JsonPrimitive(idText.toLongOrNull() ?: 1L),
                                "error" to error
                            )
                        )
                    }
                    6 -> t21JsonText(randomElement(3))
                    else -> t21JsonText(
                        t21Obj(
                            "jsonrpc" to JsonPrimitive(McpProtocol.JSONRPC),
                            "id" to JsonPrimitive(idText.toLongOrNull() ?: 1L),
                            "result" to randomElement(2)
                        )
                    )
                }
                McpHttpResponse(statusCode = status, headers = headers, body = body)
            }
            try {
                val result = client.initialize(force = true)
                if (result.protocolVersion !in McpProtocol.SUPPORTED_VERSIONS) {
                    t21Add(violations, "round $round accepted unsupported protocolVersion=${t21Truncate(result.protocolVersion)}")
                }
                if (result.serverInfo.name.isBlank()) {
                    t21Add(violations, "round $round initialize returned blank serverInfo.name")
                }
                result.sessionId?.let { sessionId ->
                    if (sessionId.isBlank() || sessionId.length > 256 ||
                        sessionId.any { it == '\r' || it == '\n' || it.code < 0x20 || it.code == 0x7f }
                    ) {
                        t21Add(violations, "round $round accepted invalid session id=${t21Truncate(sessionId)}")
                    }
                }
            } catch (_: McpException) {
                // Expected.
            } catch (t: Throwable) {
                t21Add(
                    violations,
                    "round $round raw ${t::class.simpleName} escaped initialize: ${t.message}"
                )
            }
        }

        // Targeted: C1 control / non-printable session header should be rejected.
        for (badSession in listOf("ok\u0085bad", "ok\u009bbad", "会话id", "ok\u2028bad")) {
            nextResponse = { request ->
                t21InitResponse(t21RequestIdText(request) ?: "1", sessionHeaderValue = badSession)
            }
            try {
                val result = client.initialize(force = true)
                val sid = result.sessionId
                if (sid != null && sid.any { Character.isISOControl(it) || it.code > 0x7e }) {
                    t21Add(
                        violations,
                        "validateSessionId accepted non-printable/non-ASCII session id ${t21Truncate(sid)}"
                    )
                }
            } catch (_: McpException) {
                // Expected rejection.
            } catch (t: Throwable) {
                t21Add(violations, "bad session header threw raw ${t::class.simpleName}")
            }
        }
        // Targeted: valid init and session works.
        nextResponse = { request ->
            t21InitResponse(t21RequestIdText(request) ?: "1", sessionHeaderValue = "valid-session")
        }
        try {
            val ok = client.initialize(force = true)
            assertEquals("valid-session", ok.sessionId)
        } catch (t: Throwable) {
            t21Add(violations, "valid initialize failed: ${t::class.simpleName}: ${t.message}")
        }

        // Targeted: response byte cap.
        nextResponse = { McpHttpResponse(statusCode = 200, body = "x".repeat(5000)) }
        try {
            client.initialize(force = true)
            t21Add(violations, "oversized response was accepted")
        } catch (e: McpException) {
            if (e.kind != McpErrorKind.RESPONSE_TOO_LARGE) {
                t21Add(violations, "oversized response gave ${e.kind} expected RESPONSE_TOO_LARGE")
            }
        } catch (t: Throwable) {
            t21Add(violations, "oversized response threw raw ${t::class.simpleName}")
        }

        // Targeted: redirect blocked.
        nextResponse = { McpHttpResponse(statusCode = 302, body = "", contentType = "text/html") }
        try {
            client.initialize(force = true)
            t21Add(violations, "HTTP 302 redirect was accepted")
        } catch (e: McpException) {
            if (e.kind != McpErrorKind.REDIRECT_BLOCKED) {
                t21Add(violations, "HTTP 302 gave ${e.kind} expected REDIRECT_BLOCKED")
            }
        } catch (t: Throwable) {
            t21Add(violations, "HTTP 302 threw raw ${t::class.simpleName}")
        }

        // Targeted: malformed JSON / mismatched id / HTTP 500.
        nextResponse = { McpHttpResponse(statusCode = 200, body = "{not-json") }
        try {
            client.initialize(force = true)
            t21Add(violations, "malformed JSON response accepted")
        } catch (e: McpException.ProtocolError) {
            if (e.rpcCode != McpProtocol.PARSE_ERROR) {
                t21Add(violations, "malformed JSON rpc code=${e.rpcCode} expected PARSE_ERROR")
            }
        } catch (t: Throwable) {
            t21Add(violations, "malformed JSON threw raw ${t::class.simpleName}")
        }
        nextResponse = { McpHttpResponse(statusCode = 200, body = """{"jsonrpc":"2.0","id":999,"result":{}}""") }
        try {
            client.initialize(force = true)
            t21Add(violations, "mismatched id response accepted")
        } catch (e: McpException) {
            if (e.kind != McpErrorKind.INVALID_RESPONSE) {
                t21Add(violations, "mismatched id gave ${e.kind} expected INVALID_RESPONSE")
            }
        } catch (t: Throwable) {
            t21Add(violations, "mismatched id threw raw ${t::class.simpleName}")
        }
        nextResponse = { McpHttpResponse(statusCode = 500, body = "") }
        try {
            client.initialize(force = true)
            t21Add(violations, "HTTP 500 accepted")
        } catch (e: McpException) {
            if (e.kind != McpErrorKind.HTTP_ERROR || e.httpStatus != 500) {
                t21Add(violations, "HTTP 500 gave kind=${e.kind} status=${e.httpStatus}")
            }
        } catch (t: Throwable) {
            t21Add(violations, "HTTP 500 threw raw ${t::class.simpleName}")
        }

        // Targeted: out-of-range JSON-RPC error code is silently truncated by toInt().
        nextResponse = { request ->
            val id = t21RequestIdText(request) ?: "1"
            McpHttpResponse(
                statusCode = 200,
                body = """{"jsonrpc":"2.0","id":$id,"error":{"code":4294967296,"message":"x"}}"""
            )
        }
        try {
            client.initialize(force = true)
            t21Add(violations, "JSON-RPC error response accepted as success")
        } catch (e: McpException.ProtocolError) {
            if (e.rpcCode == 0) {
                t21Add(violations, "JSON-RPC error code 4294967296 truncated to 0 by toInt()")
            }
        } catch (t: Throwable) {
            t21Add(violations, "error code response threw raw ${t::class.simpleName}")
        }

        // healthCheck normalizes every failure into McpHealth.
        repeat(20) { index ->
            val body = if (index % 2 == 0) "{" else t21WeirdString(rng, 30)
            nextResponse = { McpHttpResponse(statusCode = 200, body = body) }
            try {
                val health = client.healthCheck()
                if (health.serverId != "srv") t21Add(violations, "healthCheck serverId=${health.serverId}")
                if (health.healthy && health.error != null) t21Add(violations, "healthy healthCheck had error")
                if (!health.healthy && health.error == null) t21Add(violations, "unhealthy healthCheck missing error")
                if ((health.latencyMs ?: 0L) < 0L) t21Add(violations, "healthCheck negative latency")
            } catch (t: Throwable) {
                t21Add(violations, "healthCheck threw raw ${t::class.simpleName}: ${t.message}")
            }
        }

        t21AssertClean("fuzzMcpClientJsonRpcEnvelope", violations)
    }

    // ------------------------------------------------------------------
    // 5. MCP tools/list pagination, tools/call policy ordering and results
    // ------------------------------------------------------------------
    @Test
    fun fuzzMcpClientToolsAndCallPolicies() = runTest {
        val rng = Random(0x2105)
        val violations = mutableListOf<String>()
        val limits = McpLimits(
            requestTimeoutMs = 5_000L,
            maxResponseBytes = 200_000,
            maxRequestBytes = 200_000,
            maxTools = 8,
            maxPages = 4
        )
        var toolsBody = ""
        var callBody: (String) -> String = { id ->
            """{"jsonrpc":"2.0","id":$id,"result":{"content":[]}}"""
        }
        val transport = T21FakeTransport { request ->
            val method = try { t21RequestMethod(request) } catch (_: Throwable) { "" }
            val id = t21RequestIdText(request) ?: "1"
            when (method) {
                McpProtocol.METHOD_INITIALIZE -> t21InitResponse(id)
                McpProtocol.METHOD_INITIALIZED -> McpHttpResponse(statusCode = 202, body = "")
                McpProtocol.METHOD_TOOLS_LIST -> McpHttpResponse(
                    statusCode = 200,
                    body = toolsBody.replace("__ID__", id)
                )
                McpProtocol.METHOD_TOOLS_CALL -> McpHttpResponse(statusCode = 200, body = callBody(id))
                else -> McpHttpResponse(statusCode = 500, body = "")
            }
        }
        val approvals = McpApprovalAuthority()
        val client = McpClient(
            serverConfig = McpServerConfig(id = "srv", endpoint = "https://mcp.example.com/mcp"),
            transport = transport,
            limits = limits,
            approvals = approvals,
            clock = { 1_000L }
        )

        fun toolsTemplate(result: JsonElement): String =
            """{"jsonrpc":"2.0","id":__ID__,"result":${t21JsonText(result)}}"""

        toolsBody = toolsTemplate(t21Obj("tools" to t21Arr(t21ToolObject("echo"))))
        try {
            assertEquals(listOf("echo"), client.listTools(refresh = true).map { it.name })
        } catch (t: Throwable) {
            t21Add(violations, "baseline listTools failed: ${t::class.simpleName}: ${t.message}")
        }

        // tools/list fuzz.
        repeat(180) { round ->
            val resultElement: JsonElement? = when (rng.nextInt(6)) {
                0 -> {
                    toolsBody = t21WeirdString(rng, 40)
                    null
                }
                1 -> {
                    toolsBody = listOf("\"x\"", "123", "true", "null", "[]", "1e999")[rng.nextInt(6)]
                    null
                }
                2 -> t21Obj("tools" to JsonPrimitive("not-an-array"))
                3 -> {
                    val elements = List(rng.nextInt(0, 12)) {
                        when (rng.nextInt(7)) {
                            0 -> JsonPrimitive(t21WeirdString(rng, 10))
                            1 -> JsonNull
                            2 -> JsonArray(listOf(JsonPrimitive("x")))
                            3 -> t21Obj("name" to JsonPrimitive(""))
                            4 -> t21Obj("name" to JsonPrimitive("a".repeat(257)))
                            5 -> t21ToolObject(
                                listOf("echo", "get_data", "delete_all", "tool-$round", "工具", "a\u0000b", "x".repeat(256))[rng.nextInt(7)],
                                t21WeirdString(rng, 24)
                            )
                            else -> t21ToolObject(listOf("echo", "dup", "dup", "get_$round")[rng.nextInt(4)])
                        }
                    }
                    val map = linkedMapOf<String, JsonElement>("tools" to JsonArray(elements))
                    if (rng.nextBoolean()) {
                        map["nextCursor"] = when (rng.nextInt(5)) {
                            0 -> JsonPrimitive("loop-cursor")
                            1 -> JsonPrimitive("")
                            2 -> JsonPrimitive("   ")
                            3 -> JsonNull
                            else -> JsonPrimitive(t21WeirdString(rng, 12))
                        }
                    }
                    JsonObject(map)
                }
                4 -> t21Obj("tools" to JsonArray(List(rng.nextInt(0, 12)) {
                    t21ToolObject(listOf("t$it", "echo", "dup")[rng.nextInt(3)])
                }))
                else -> t21Obj(
                    "tools" to JsonArray(List(rng.nextInt(0, 4)) { t21ToolObject("ok$it") }),
                    "nextCursor" to JsonNull
                )
            }
            if (resultElement != null) toolsBody = toolsTemplate(resultElement)
            try {
                val tools = client.listTools(refresh = true)
                if (tools.size > limits.maxTools) t21Add(violations, "round $round tools exceeded maxTools: ${tools.size}")
                if (tools.map { it.name }.toSet().size != tools.size) {
                    t21Add(violations, "round $round tools/list returned duplicate names")
                }
                for (tool in tools) {
                    if (tool.name.isBlank() || tool.name.length > 256) {
                        t21Add(violations, "round $round accepted invalid tool name ${t21Truncate(tool.name)}")
                    }
                }
            } catch (_: McpException) {
                // Expected.
            } catch (t: Throwable) {
                t21Add(violations, "round $round tools/list threw raw ${t::class.simpleName}: ${t.message}")
            }
        }

        // Targeted: cursor loop, duplicate names, maxTools, maxPages, oversize tool name.
        toolsBody = toolsTemplate(t21Obj(
            "tools" to t21Arr(t21ToolObject("echo")),
            "nextCursor" to JsonPrimitive("loop")
        ))
        try {
            client.listTools(refresh = true)
            t21Add(violations, "tools/list cursor loop was accepted")
        } catch (e: McpException) {
            if (e.kind != McpErrorKind.INVALID_RESPONSE) t21Add(violations, "cursor loop gave ${e.kind}")
        } catch (t: Throwable) {
            t21Add(violations, "cursor loop threw raw ${t::class.simpleName}")
        }
        toolsBody = toolsTemplate(t21Obj("tools" to t21Arr(t21ToolObject("dup"), t21ToolObject("dup"))))
        try {
            client.listTools(refresh = true)
            t21Add(violations, "duplicate tool name was accepted")
        } catch (e: McpException) {
            if (e.kind != McpErrorKind.INVALID_RESPONSE) t21Add(violations, "duplicate tool gave ${e.kind}")
        } catch (t: Throwable) {
            t21Add(violations, "duplicate tool threw raw ${t::class.simpleName}")
        }
        toolsBody = toolsTemplate(t21Obj("tools" to JsonArray((0..8).map { t21ToolObject("t$it") })))
        try {
            client.listTools(refresh = true)
            t21Add(violations, "tools/list exceeding maxTools=8 was accepted")
        } catch (e: McpException) {
            if (e.kind != McpErrorKind.LIMIT_EXCEEDED) t21Add(violations, "maxTools gave ${e.kind}")
        } catch (t: Throwable) {
            t21Add(violations, "maxTools threw raw ${t::class.simpleName}")
        }
        toolsBody = toolsTemplate(t21Obj("tools" to t21Arr(t21ToolObject("a".repeat(257)))))
        try {
            client.listTools(refresh = true)
            t21Add(violations, "tool name longer than 256 accepted")
        } catch (e: McpException) {
            if (e.kind != McpErrorKind.INVALID_RESPONSE) t21Add(violations, "long name gave ${e.kind}")
        } catch (t: Throwable) {
            t21Add(violations, "long tool name threw raw ${t::class.simpleName}")
        }

        // Restore echo for callTool scenarios.
        toolsBody = toolsTemplate(t21Obj("tools" to t21Arr(t21ToolObject("echo"))))
        try {
            assertEquals(listOf("echo"), client.listTools(refresh = true).map { it.name })
        } catch (t: Throwable) {
            t21Add(violations, "restore listTools failed: ${t::class.simpleName}: ${t.message}")
        }

        // Missing approval rejected before network/tool resolution.
        try {
            client.callTool("echo", t21Obj(), null)
            t21Add(violations, "callTool without approval was accepted")
        } catch (e: McpException) {
            if (e.kind != McpErrorKind.APPROVAL_REQUIRED) {
                t21Add(violations, "missing approval gave ${e.kind}")
            }
        } catch (t: Throwable) {
            t21Add(violations, "missing approval threw raw ${t::class.simpleName}")
        }

        // Wrong args rejected without consuming token, then correct call succeeds.
        val args = t21Obj("text" to JsonPrimitive("hello"))
        val wrongArgs = t21Obj("text" to JsonPrimitive("tampered"))
        val token = approvals.issue("srv", "echo", args, 60_000L)
        callBody = { id -> """{"jsonrpc":"2.0","id":$id,"result":{"content":[]}}""" }
        try {
            client.callTool("echo", wrongArgs, token)
            t21Add(violations, "callTool with tampered arguments accepted")
        } catch (e: McpException.ApprovalInvalid) {
            if (e.failure != McpApprovalFailure.PARAMETERS_CHANGED) {
                t21Add(violations, "tampered args gave ${e.failure} expected PARAMETERS_CHANGED")
            }
        } catch (t: Throwable) {
            t21Add(violations, "tampered args threw raw ${t::class.simpleName}: ${t.message}")
        }
        try {
            val ok = client.callTool("echo", args, token)
            assertNotNull(ok)
        } catch (t: Throwable) {
            t21Add(violations, "token was burned by PARAMETERS_CHANGED rejection: ${t::class.simpleName}: ${t.message}")
        }

        // tools/call result parsing fuzz.
        repeat(140) { round ->
            val content: JsonElement? = when (rng.nextInt(7)) {
                0 -> null
                1 -> JsonNull
                2 -> JsonPrimitive("not-an-array")
                3 -> JsonArray(List(rng.nextInt(0, 4)) {
                    when (rng.nextInt(4)) {
                        0 -> JsonPrimitive(t21WeirdString(rng, 12))
                        1 -> JsonNull
                        2 -> JsonArray(listOf(JsonPrimitive("nested")))
                        else -> t21Obj(
                            "type" to JsonPrimitive(listOf("text", "", "image", "unknown")[rng.nextInt(4)]),
                            "text" to JsonPrimitive(t21WeirdString(rng, 16))
                        )
                    }
                })
                else -> JsonArray(listOf(t21Obj("type" to JsonPrimitive("text"), "text" to JsonPrimitive("ok-$round"))))
            }
            val structured: JsonElement? = when (rng.nextInt(4)) {
                0 -> null
                1 -> JsonNull
                2 -> JsonPrimitive("bad-structured")
                else -> t21Obj("value" to JsonPrimitive(round))
            }
            val isErrorValue: JsonElement? = when (rng.nextInt(5)) {
                0 -> JsonNull
                1 -> JsonPrimitive(rng.nextBoolean())
                2 -> JsonPrimitive("true")
                3 -> JsonPrimitive(1)
                else -> null
            }
            val resultMap = linkedMapOf<String, JsonElement>()
            if (content != null) resultMap["content"] = content
            if (structured != null) resultMap["structuredContent"] = structured
            if (isErrorValue != null) resultMap["isError"] = isErrorValue
            val resultElement = JsonObject(resultMap)
            callBody = { id -> """{"jsonrpc":"2.0","id":$id,"result":${t21JsonText(resultElement)}}""" }
            val callToken = approvals.issue("srv", "echo", args, 60_000L)
            try {
                val result = client.callTool("echo", args, callToken)
                // Non-boolean isError must not silently coerce to false (can mask tool errors).
                if (isErrorValue is JsonPrimitive && !isErrorValue.isString &&
                    isErrorValue.content != "true" && isErrorValue.content != "false"
                ) {
                    t21Add(violations, "round $round accepted non-boolean isError=${isErrorValue.content}")
                }
                if (isErrorValue is JsonPrimitive && isErrorValue.isString) {
                    t21Add(violations, "round $round accepted string isError and coerced to ${result.isError}")
                }
                if (structured is JsonPrimitive && result.structuredContent != null) {
                    t21Add(violations, "round $round primitive structuredContent coerced")
                }
            } catch (_: McpException) {
                // Expected rejection.
            } catch (t: Throwable) {
                t21Add(violations, "round $round callTool threw raw ${t::class.simpleName}: ${t.message}")
            }
        }

        // Policy ordering: denied / non-allowed tools must be rejected locally before remote discovery.
        val policyTransport = T21FakeTransport { request ->
            val method = try { t21RequestMethod(request) } catch (_: Throwable) { "" }
            val id = t21RequestIdText(request) ?: "1"
            when (method) {
                McpProtocol.METHOD_INITIALIZE -> t21InitResponse(id)
                McpProtocol.METHOD_INITIALIZED -> McpHttpResponse(statusCode = 202, body = "")
                McpProtocol.METHOD_TOOLS_LIST -> McpHttpResponse(
                    statusCode = 200,
                    body = t21JsonText(t21Obj(
                        "jsonrpc" to JsonPrimitive(McpProtocol.JSONRPC),
                        "id" to JsonPrimitive(id.toLongOrNull() ?: 1L),
                        "result" to t21Obj("tools" to t21Arr(t21ToolObject("echo")))
                    ))
                )
                else -> McpHttpResponse(statusCode = 500, body = "")
            }
        }
        val policyAuthority = McpApprovalAuthority()
        val policyClient = McpClient(
            serverConfig = McpServerConfig(
                id = "policy",
                endpoint = "https://mcp.example.com/mcp",
                deniedTools = setOf("danger_tool"),
                allowedTools = setOf("echo", "danger_tool")
            ),
            transport = policyTransport,
            limits = limits,
            approvals = policyAuthority,
            clock = { 1_000L }
        )
        val deniedToken = policyAuthority.issue("policy", "danger_tool", t21Obj(), 60_000L)
        val deniedOutcome = runCatching { policyClient.callTool("danger_tool", t21Obj(), deniedToken) }
        val deniedError = deniedOutcome.exceptionOrNull()
        if (deniedError !is McpException.ToolNotAllowed) {
            t21Add(
                violations,
                "denied/unlisted tool policy returned ${deniedError?.let { it::class.simpleName }} instead of " +
                    "ToolNotAllowed (resolveTool ran before denylist check; requests=${policyTransport.requests.size})"
            )
        }
        if (policyTransport.requests.isNotEmpty()) {
            t21Add(
                violations,
                "denied tool rejection issued ${policyTransport.requests.size} remote request(s) before local policy check"
            )
        }

        // maxPages limit via tools/list page loop on a tiny-page client.
        val tinyLimits = McpLimits(
            requestTimeoutMs = 5_000L, maxResponseBytes = 100_000, maxRequestBytes = 100_000,
            maxTools = 8, maxPages = 1
        )
        val pageTransport = T21FakeTransport { request ->
            val method = try { t21RequestMethod(request) } catch (_: Throwable) { "" }
            val id = t21RequestIdText(request) ?: "1"
            when (method) {
                McpProtocol.METHOD_INITIALIZE -> t21InitResponse(id)
                McpProtocol.METHOD_INITIALIZED -> McpHttpResponse(statusCode = 202, body = "")
                else -> McpHttpResponse(
                    statusCode = 200,
                    body = t21JsonText(t21Obj(
                        "jsonrpc" to JsonPrimitive(McpProtocol.JSONRPC),
                        "id" to JsonPrimitive(id.toLongOrNull() ?: 1L),
                        "result" to t21Obj(
                            "tools" to t21Arr(t21ToolObject("echo")),
                            "nextCursor" to JsonPrimitive("page-2")
                        )
                    ))
                )
            }
        }
        val pageClient = McpClient(
            serverConfig = McpServerConfig(id = "page", endpoint = "https://mcp.example.com/mcp"),
            transport = pageTransport,
            limits = tinyLimits,
            approvals = McpApprovalAuthority(),
            clock = { 1_000L }
        )
        try {
            pageClient.listTools(refresh = true)
            t21Add(violations, "listTools exceeding maxPages=1 was accepted")
        } catch (e: McpException) {
            if (e.kind != McpErrorKind.LIMIT_EXCEEDED) t21Add(violations, "maxPages gave ${e.kind}")
        } catch (t: Throwable) {
            t21Add(violations, "maxPages threw raw ${t::class.simpleName}")
        }

        t21AssertClean("fuzzMcpClientToolsAndCallPolicies", violations)
    }

    // ------------------------------------------------------------------
    // 6. MCP registry lifecycle, routing, health and redaction
    // ------------------------------------------------------------------
    @Test
    fun fuzzMcpRegistryLifecycleRoutingAndHealth() = runTest {
        val rng = Random(0x2106)
        val violations = mutableListOf<String>()
        var clockNow = 50_000L
        val registry = McpRegistry(
            transportFactory = { config ->
                T21FakeTransport { request ->
                    val method = try { t21RequestMethod(request) } catch (_: Throwable) { "" }
                    val id = t21RequestIdText(request) ?: "1"
                    when (method) {
                        McpProtocol.METHOD_INITIALIZE -> t21InitResponse(id, serverName = config.id)
                        McpProtocol.METHOD_INITIALIZED -> McpHttpResponse(statusCode = 202, body = "")
                        McpProtocol.METHOD_TOOLS_LIST -> McpHttpResponse(
                            statusCode = 200,
                            body = t21JsonText(t21Obj(
                                "jsonrpc" to JsonPrimitive(McpProtocol.JSONRPC),
                                "id" to JsonPrimitive(id.toLongOrNull() ?: 1L),
                                "result" to t21Obj("tools" to t21Arr(t21ToolObject("echo")))
                            ))
                        )
                        else -> McpHttpResponse(statusCode = 500, body = "")
                    }
                }
            },
            clock = { clockNow }
        )

        // Unknown server behaviour.
        try {
            registry.client("missing")
            t21Add(violations, "client(missing) did not throw")
        } catch (e: McpException.ServerNotFound) {
            // expected
        } catch (t: Throwable) {
            t21Add(violations, "client(missing) threw raw ${t::class.simpleName}")
        }
        val unknownHealth = registry.healthCheck("missing")
        if (unknownHealth.healthy || unknownHealth.error?.kind != McpErrorKind.SERVER_NOT_FOUND) {
            t21Add(violations, "healthCheck(missing) wrong result: $unknownHealth")
        }
        if (registry.lastHealth("missing") != null) {
            t21Add(violations, "healthCheck(missing) stored health for unknown server")
        }
        val unknownApproval = runCatching { registry.issueApproval("missing", "echo", t21Obj()) }.exceptionOrNull()
        if (unknownApproval !is McpException.ServerNotFound) {
            t21Add(violations, "issueApproval(missing) did not throw ServerNotFound: $unknownApproval")
        }

        val secret = "REG_SECRET_TOKEN"

        repeat(120) { round ->
            val id = "srv$round"
            val validEndpoint = "https://example.com/mcp/$round?token=$secret"
            val cfg = McpServerConfig(
                id = id,
                displayName = "Server $round",
                endpoint = if (rng.nextInt(5) == 0) t21WeirdString(rng, 20) else validEndpoint,
                headers = mapOf(
                    "Authorization" to "Bearer $secret",
                    "X-Custom" to "value"
                )
            )
            val registered = runCatching { registry.register(cfg) }
            val summary = registered.getOrNull()
            if (summary == null) {
                val err = registered.exceptionOrNull()
                if (err !is McpException.InvalidConfig && err !is McpException.EndpointRejected) {
                    t21Add(violations, "round $round register invalid config failed with raw ${err?.let { it::class.simpleName }}")
                }
                return@repeat
            }
            if (summary.endpoint.contains(secret) || summary.headers.values.any { it.contains(secret) }) {
                t21Add(violations, "round $round McpServerSummary leaked secret: $summary")
            }
            if (summary.headers["Authorization"] != McpRedaction.MASK) {
                t21Add(violations, "round $round summary did not mask Authorization header")
            }
            // Duplicate registration rejected.
            val duplicate = runCatching { registry.register(cfg) }.exceptionOrNull()
            if (duplicate !is McpException.InvalidConfig) {
                t21Add(violations, "round $round duplicate registration error=$duplicate")
            }
            // listServers order/redaction.
            val listed = registry.listServers()
            if (listed.any { it.endpoint.contains(secret) || it.headers.values.any { v -> v.contains(secret) } }) {
                t21Add(violations, "round $round listServers leaked secret")
            }
            // Approval binding is server-specific.
            val args = t21Obj("q" to JsonPrimitive(t21WeirdString(rng, 8)))
            val token = registry.issueApproval(id, "echo", args)
            if (registry.approvals.verifyAndConsume(token, "${id}-other", "echo", args, clockNow) !=
                McpApprovalFailure.SERVER_MISMATCH
            ) {
                t21Add(violations, "round $round approval server binding failed")
            }
            // Health check healthy -> disabled -> enabled -> remove.
            val health = registry.healthCheck(id)
            if (!health.healthy || health.toolCount != 1 || health.serverId != id) {
                t21Add(violations, "round $round healthCheck unexpected: $health")
            }
            if (registry.lastHealth(id)?.healthy != true) {
                t21Add(violations, "round $round lastHealth not recorded")
            }
            registry.setEnabled(id, false)
            if (registry.isEnabled(id)) t21Add(violations, "round $round setEnabled(false) failed")
            val disabledHealth = registry.healthCheck(id)
            if (disabledHealth.healthy || disabledHealth.error?.kind != McpErrorKind.SERVER_DISABLED) {
                t21Add(violations, "round $round disabled health wrong: $disabledHealth")
            }
            val disabledClient = runCatching { registry.client(id) }.exceptionOrNull()
            if (disabledClient !is McpException.ServerDisabled) {
                t21Add(violations, "round $round disabled client error=$disabledClient")
            }
            registry.setEnabled(id, true)
            val client = try { registry.client(id) } catch (t: Throwable) {
                t21Add(violations, "round $round re-enable client threw ${t::class.simpleName}")
                null
            }
            if (client != null) {
                val tools = runCatching { registry.findTool(id, "echo") }.getOrNull()
                if (tools?.name != "echo") t21Add(violations, "round $round findTool failed")
            }
            // remove is idempotent boolean.
            if (!registry.remove(id)) t21Add(violations, "round $round remove(existing) returned false")
            if (registry.remove(id)) t21Add(violations, "round $round remove(missing) returned true")
            if (registry.resolveToolListHasId(id)) {
                t21Add(violations, "round $round removed server still listed")
            }
        }

        // registerAll rolls back? It returns summaries; ensure duplicate failure surfaces.
        val c1 = McpServerConfig(id = "bulk1", displayName = "B1", endpoint = "https://example.com/1")
        val c2 = McpServerConfig(id = "bulk2", displayName = "B2", endpoint = "https://example.com/2")
        val bulk = registry.registerAll(listOf(c1, c2))
        if (bulk.map { it.id } != listOf("bulk1", "bulk2")) t21Add(violations, "registerAll order wrong")
        val allHealth = registry.healthCheckAll()
        if (allHealth.map { it.serverId }.sorted() != listOf("bulk1", "bulk2")) {
            t21Add(violations, "healthCheckAll ids wrong: ${allHealth.map { it.serverId }}")
        }
        clockNow += 1_000L
        if (registry.healthCheck("bulk1").checkedAtMs != clockNow) {
            t21Add(violations, "healthCheck clock not propagated")
        }

        t21AssertClean("fuzzMcpRegistryLifecycleRoutingAndHealth", violations)
    }

    // local helper extension to avoid reflecting internals.
    private fun McpRegistry.resolveToolListHasId(id: String): Boolean = serverIds().contains(id)

    // ------------------------------------------------------------------
    // 7. NimConnectorCommands.parse
    // ------------------------------------------------------------------
    @Test
    fun fuzzNimConnectorCommandsParse() {
        val rng = Random(0x2107)
        val violations = mutableListOf<String>()

        val mappings: List<Pair<String, NimConnectorCommands.ConnectorCommand>> = listOf(
            "连接器状态" to NimConnectorCommands.ConnectorCommand.Overview,
            "已连接应用" to NimConnectorCommands.ConnectorCommand.Overview,
            "查看连接器" to NimConnectorCommands.ConnectorCommand.Overview,
            "连接器总览" to NimConnectorCommands.ConnectorCommand.Overview,
            "查看mcp" to NimConnectorCommands.ConnectorCommand.McpList,
            "mcp工具" to NimConnectorCommands.ConnectorCommand.McpList,
            "自定义mcp" to NimConnectorCommands.ConnectorCommand.McpList,
            "飞书消息" to NimConnectorCommands.ConnectorCommand.WorkspaceRecent("feishu"),
            "飞书动态" to NimConnectorCommands.ConnectorCommand.WorkspaceRecent("feishu"),
            "slack消息" to NimConnectorCommands.ConnectorCommand.WorkspaceRecent("slack"),
            "slack" to NimConnectorCommands.ConnectorCommand.WorkspaceRecent("slack"),
            "notion笔记" to NimConnectorCommands.ConnectorCommand.WorkspaceRecent("notion"),
            "notion页面" to NimConnectorCommands.ConnectorCommand.WorkspaceRecent("notion"),
            "google日历" to NimConnectorCommands.ConnectorCommand.WorkspaceRecent("google-calendar"),
            "googlecalendar" to NimConnectorCommands.ConnectorCommand.WorkspaceRecent("google-calendar"),
            "googledrive" to NimConnectorCommands.ConnectorCommand.WorkspaceRecent("google-drive"),
            "drive" to NimConnectorCommands.ConnectorCommand.WorkspaceRecent("google-drive"),
            "微信" to NimConnectorCommands.ConnectorCommand.WorkspaceRecent("wecom"),
            "企业微信" to NimConnectorCommands.ConnectorCommand.WorkspaceRecent("wecom"),
            "微信消息" to NimConnectorCommands.ConnectorCommand.WorkspaceRecent("wecom"),
            "企业微信消息" to NimConnectorCommands.ConnectorCommand.WorkspaceRecent("wecom"),
            "github" to NimConnectorCommands.ConnectorCommand.WorkspaceRecent("github"),
            "github动态" to NimConnectorCommands.ConnectorCommand.WorkspaceRecent("github"),
            "linear" to NimConnectorCommands.ConnectorCommand.WorkspaceRecent("linear"),
            "linear动态" to NimConnectorCommands.ConnectorCommand.WorkspaceRecent("linear"),
            "远程电脑状态" to NimConnectorCommands.ConnectorCommand.RemotePcStatus,
            "远程控制" to NimConnectorCommands.ConnectorCommand.RemotePcStatus,
            "pc桥接" to NimConnectorCommands.ConnectorCommand.RemotePcStatus,
            "代理邮箱" to NimConnectorCommands.ConnectorCommand.ProxyMailStatus,
            "中转邮箱" to NimConnectorCommands.ConnectorCommand.ProxyMailStatus,
            "跨设备同步" to NimConnectorCommands.ConnectorCommand.DeviceSyncStatus,
            "同步状态" to NimConnectorCommands.ConnectorCommand.DeviceSyncStatus,
            "工作流状态" to NimConnectorCommands.ConnectorCommand.WorkflowStatus,
            "进行中的任务" to NimConnectorCommands.ConnectorCommand.WorkflowStatus,
            "并发任务" to NimConnectorCommands.ConnectorCommand.WorkflowStatus,
            "主动跟进" to NimConnectorCommands.ConnectorCommand.ProactiveCheck,
            "空档建议" to NimConnectorCommands.ConnectorCommand.ProactiveCheck,
            "有什么要跟进" to NimConnectorCommands.ConnectorCommand.ProactiveCheck,
            "有什么要跟进的" to NimConnectorCommands.ConnectorCommand.ProactiveCheck,
            "预览表单" to NimConnectorCommands.ConnectorCommand.ExtractForm,
            "提取表单" to NimConnectorCommands.ConnectorCommand.ExtractForm,
            "分析报名表" to NimConnectorCommands.ConnectorCommand.ExtractForm,
            "提取行程" to NimConnectorCommands.ConnectorCommand.ExtractTrip,
            "行程摘要" to NimConnectorCommands.ConnectorCommand.ExtractTrip,
            "查看行程单" to NimConnectorCommands.ConnectorCommand.ExtractTrip
        )
        val prefixes = listOf("", "请", "帮我", "给我", "查看", "请查看", "帮我查看", "请帮我查看", "请给我看看", "查询", "列出", "显示")
        val punctuation = listOf("", "。", ".", "?", "？", "!", "！", "。！？", "...")
        val whitespace = listOf(" ", "\t", "\n", "\u3000", "\u00a0", "  \n ")
        val basePhrases = mappings.map { it.first }
        val expectedCommands = mappings.map { it.second }

        repeat(400) { round ->
            val index = rng.nextInt(mappings.size)
            val base = basePhrases[index]
            val expected = expectedCommands[index]
            val prefix = prefixes[rng.nextInt(prefixes.size)]
            val suffix = punctuation[rng.nextInt(punctuation.size)]
            val upper = if (rng.nextBoolean()) base.uppercase() else base
            val raw = buildString {
                if (whitespace[rng.nextInt(whitespace.size)].isNotEmpty() && rng.nextInt(3) == 0) {
                    append(whitespace[rng.nextInt(whitespace.size)])
                }
                append(prefix)
                if (rng.nextInt(4) == 0) append(whitespace[rng.nextInt(whitespace.size)])
                append(upper)
                append(suffix)
                if (rng.nextInt(4) == 0) append(whitespace[rng.nextInt(whitespace.size)])
            }
            val parsed = try {
                NimConnectorCommands.parse(raw)
            } catch (t: Throwable) {
                t21Add(violations, "round $round parse threw raw ${t::class.simpleName} for ${t21Truncate(raw)}")
                return@repeat
            }
            if (parsed != expected) {
                t21Add(
                    violations,
                    "round $round parse(${t21Truncate(raw)}) = $parsed expected $expected"
                )
            }
        }

        // '@' / '＠' anywhere forces chat fallback.
        repeat(80) {
            val base = basePhrases[rng.nextInt(basePhrases.size)]
            val at = if (rng.nextBoolean()) "@" else "＠"
            val position = rng.nextInt(base.length + 1)
            val raw = base.substring(0, position) + at + base.substring(position)
            val parsed = try { NimConnectorCommands.parse(raw) } catch (t: Throwable) {
                t21Add(violations, "parse with @ threw raw ${t::class.simpleName}")
                return@repeat
            }
            if (parsed != null) t21Add(violations, "parse(${t21Truncate(raw)}) with @ did not return null: $parsed")
        }

        // Fuzz completely arbitrary strings: never throw; non-null only when known.
        val knownSet = mappings.map { it.second }.toSet()
        repeat(200) {
            val raw = t21WeirdString(rng, 40)
            val parsed = try {
                NimConnectorCommands.parse(raw)
            } catch (t: Throwable) {
                t21Add(violations, "parse arbitrary threw raw ${t::class.simpleName} for ${t21Truncate(raw)}")
                return@repeat
            }
            if (raw.contains('@') || raw.contains('＠')) {
                if (parsed != null) t21Add(violations, "parse arbitrary with @ returned $parsed")
            } else if (parsed != null && parsed !in knownSet) {
                t21Add(violations, "parse returned unknown command $parsed")
            }
        }

        for (blank in listOf("", " ", "\t\n", "。", "？", "\u3000")) {
            if (NimConnectorCommands.parse(blank) != null) {
                t21Add(violations, "parse(blank=${t21Truncate(blank)}) should return null")
            }
        }

        t21AssertClean("fuzzNimConnectorCommandsParse", violations)
    }

    // ------------------------------------------------------------------
    // 8. NimConnectorHub boundaries (no Android Framework)
    // ------------------------------------------------------------------
    @Test
    fun fuzzNimConnectorHubBoundariesWithoutAndroid() {
        val rng = Random(0x2108)
        val violations = mutableListOf<String>()
        var now = 100_000L
        val hub = NimConnectorHub(clock = { now })
        try {
            // registerMcpServer fuzz + secret redaction in overview/status.
            val secret = "HUB_SECRET_BEARER"
            repeat(80) { round ->
                val id = "hub$round"
                val endpoint = "https://example.com/mcp/$round?token=$secret"
                val bearer = if (rng.nextInt(4) == 0) null else "Bearer$secret"
                val result = hub.registerMcpServer(
                    id = id,
                    name = "Hub $round",
                    endpointUrl = if (rng.nextInt(5) == 0) t21WeirdString(rng, 20) else endpoint,
                    bearerToken = bearer
                )
                if (result.isSuccess) {
                    val summary = result.getOrThrow()
                    if (summary.endpoint.contains(secret) || summary.headers.values.any { it.contains(secret) }) {
                        t21Add(violations, "round $round hub summary leaked secret")
                    }
                    if (!bearer.isNullOrBlank()) {
                        if (summary.headers["Authorization"] != McpRedaction.MASK) {
                            t21Add(violations, "round $round hub summary did not mask Authorization")
                        }
                    } else if ("Authorization" in summary.headers) {
                        t21Add(violations, "round $round hub summary produced Authorization for blank bearer token")
                    }
                    val overview = hub.overview.value
                    if (overview.mcpServers.any { it.endpoint.contains(secret) }) {
                        t21Add(violations, "round $round hub overview leaked endpoint secret")
                    }
                    if (hub.statusSummaryText().contains(secret)) {
                        t21Add(violations, "round $round statusSummaryText leaked secret")
                    }
                    val toggled = hub.setMcpServerEnabled(id, false)
                    if (toggled.isFailure) t21Add(violations, "round $round disable failed: ${toggled.exceptionOrNull()}")
                    if (!hub.removeMcpServer(id)) t21Add(violations, "round $round removeMcpServer returned false")
                    if (hub.removeMcpServer(id)) t21Add(violations, "round $round removing missing server returned true")
                } else {
                    val err = result.exceptionOrNull()
                    if (err !is McpException.InvalidConfig && err !is McpException.EndpointRejected) {
                        t21Add(violations, "round $round registerMcpServer failure raw=${err?.let { it::class.simpleName }}")
                    }
                }
            }

            // Deterministic: CRLF bearer token must be rejected as invalid header value.
            val crlf = hub.registerMcpServer(
                id = "crlf",
                name = "CRLF",
                endpointUrl = "https://example.com/mcp",
                bearerToken = "abc\r\nX-Evil: 1"
            )
            if (crlf.isSuccess) t21Add(violations, "CRLF bearer token was accepted")
            // Blank token means no Authorization header; valid server registers and removes.
            val noToken = hub.registerMcpServer("notoken", "NoToken", "https://example.com/mcp", "   ")
            if (noToken.isSuccess) {
                if ("Authorization" in noToken.getOrThrow().headers) {
                    t21Add(violations, "blank bearer token produced an Authorization header")
                }
                hub.removeMcpServer("notoken")
            } else {
                t21Add(violations, "valid endpoint without token failed: ${noToken.exceptionOrNull()}")
            }

            // setProxyMailbox fuzz.
            val validProxies = listOf(
                "nim+forms@proxy.example",
                "NIM+Alias@Example.COM",
                " nim+abc.def_1@sub.example.co.uk "
            )
            val invalidProxies = listOf(
                "a@b.com", "nim+@example.com", "nim+a@example", "nim+a@b..com",
                "nim+a@b.com\r\n", "nim+a@b.com extra", "nim+a+b@example.com",
                "nim+a@-bad.com", "nim+a@bad-.com", "nim+a@localhost", "nim+a@b.com."
            )
            for (raw in validProxies) {
                val result = hub.setProxyMailbox(raw)
                val proxy = result.getOrNull()
                if (result.isFailure || proxy == null) {
                    t21Add(violations, "valid proxy mailbox rejected: $raw -> ${result.exceptionOrNull()}")
                } else if (proxy.address != raw.trim().lowercase() ||
                    proxy.address != AgentProxyAddress.parse(proxy.address)?.address
                ) {
                    t21Add(violations, "proxy mailbox not canonicalized: $raw -> ${proxy.address}")
                }
            }
            for (raw in invalidProxies) {
                val result = hub.setProxyMailbox(raw)
                if (result.isSuccess) {
                    t21Add(violations, "invalid proxy mailbox accepted: ${t21Truncate(raw)} -> ${result.getOrNull()}")
                } else if (result.exceptionOrNull() !is IllegalArgumentException) {
                    t21Add(violations, "invalid proxy mailbox error type raw: ${result.exceptionOrNull()?.let { it::class.simpleName }}")
                }
            }
            if (hub.setProxyMailbox("   ").getOrNull() != null) {
                t21Add(violations, "blank proxy mailbox did not clear configuration")
            }
            if (hub.overview.value.proxyMailboxAddress != null) {
                t21Add(violations, "overview still has proxyMailboxAddress after clearing")
            }
            repeat(120) {
                val raw = t21WeirdString(rng, 40)
                val result = hub.setProxyMailbox(raw)
                if (result.isSuccess) {
                    val proxy = result.getOrNull()
                    if (proxy != null) {
                        if (proxy.address.any { it.isWhitespace() } ||
                            !proxy.address.startsWith("nim+") ||
                            AgentProxyAddress.parse(proxy.address) == null
                        ) {
                            t21Add(violations, "fuzz accepted malformed proxy address ${t21Truncate(proxy.address)}")
                        }
                    }
                    if (hub.overview.value.proxyMailboxAddress != proxy?.address) {
                        t21Add(violations, "overview proxyMailboxAddress does not match result")
                    }
                } else if (result.exceptionOrNull() !is IllegalArgumentException) {
                    t21Add(violations, "fuzz proxy failure raw ${result.exceptionOrNull()?.let { it::class.simpleName }}")
                }
            }

            // configureOAuthClient redirect URI fuzz (github is in ConnectorCatalog).
            val validRedirects = listOf(
                "sunaro://oauth/callback",
                "https://example.com/callback",
                "https://example.com:8443/callback",
                "http://localhost:8080/callback",
                "http://127.0.0.1:8080/callback",
                "http://[::1]:8080/callback"
            )
            for (uri in validRedirects) {
                val outcome = runCatching { hub.configureOAuthClient("github", "client-id", uri) }
                if (outcome.isFailure) {
                    t21Add(violations, "valid redirect URI rejected: $uri -> ${outcome.exceptionOrNull()}")
                }
            }
            val invalidRedirects = listOf(
                "", "not a uri", "https://", "https:///callback",
                java.net.URI("https", "user:pass", "example.com", -1, "/callback", null, null).toASCIIString(),
                "https://example.com/callback?x=1",
                "https://example.com/callback#frag",
                "http://example.com/callback",
                "http://localhost/callback",
                "http://[::1]/callback",
                "https://example.com:0/callback",
                "https://example.com:65536/callback",
                "ftp://example.com/callback",
                "https://example.com/" + "a".repeat(2100),
                "https://[::1/callback"
            )
            for (uri in invalidRedirects) {
                val thrown = runCatching { hub.configureOAuthClient("github", "client-id", uri) }.exceptionOrNull()
                if (thrown == null) {
                    t21Add(violations, "invalid redirect URI accepted: ${t21Truncate(uri)}")
                } else if (thrown is java.net.URISyntaxException) {
                    t21Add(
                        violations,
                        "configureOAuthClient surfaced raw URISyntaxException instead of IllegalArgumentException " +
                            "for ${t21Truncate(uri)}: ${thrown.message}"
                    )
                } else if (thrown !is IllegalArgumentException) {
                    t21Add(violations, "invalid redirect URI threw ${thrown::class.simpleName}")
                }
            }
            val unknownConnector = runCatching { hub.configureOAuthClient("no-such-connector", "id", "https://example.com/cb") }.exceptionOrNull()
            if (unknownConnector !is IllegalArgumentException) {
                t21Add(violations, "unknown connector did not throw IllegalArgumentException: $unknownConnector")
            }

            // refresh count clamp.
            hub.refresh(-5)
            if (hub.overview.value.personalMailboxCount != 0) {
                t21Add(violations, "negative personalMailboxCount not clamped to 0")
            }
            hub.refresh(7)
            if (hub.overview.value.personalMailboxCount != 7) {
                t21Add(violations, "positive personalMailboxCount not reflected")
            }
            if (hub.overview.value.syncDeviceId.isBlank()) {
                t21Add(violations, "default syncDeviceId is blank")
            }
        } finally {
            hub.close()
        }

        t21AssertClean("fuzzNimConnectorHubBoundariesWithoutAndroid", violations)
    }
}
