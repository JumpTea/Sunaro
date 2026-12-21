// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.connectors.remote.RemoteAction
import io.sunaro.app.core.connectors.remote.RemoteActionRequest
import io.sunaro.app.core.connectors.remote.RemoteApprovalToken
import io.sunaro.app.core.connectors.remote.RemoteAuditRecord
import io.sunaro.app.core.connectors.remote.RemoteCapability
import io.sunaro.app.core.connectors.remote.RemotePcBridge
import io.sunaro.app.core.connectors.remote.RemotePcCrypto
import io.sunaro.app.core.connectors.remote.RemotePcError
import io.sunaro.app.core.connectors.remote.RemotePcException
import io.sunaro.app.core.connectors.remote.RemotePcHost
import io.sunaro.app.core.connectors.remote.RemotePcOutputs
import io.sunaro.app.core.connectors.remote.RemotePcPairingInvite
import io.sunaro.app.core.connectors.remote.RemotePcPairingSummary
import io.sunaro.app.core.connectors.remote.RemotePcPolicy
import io.sunaro.app.core.connectors.remote.RemotePcProtocol
import io.sunaro.app.core.connectors.remote.RemotePcState
import io.sunaro.app.core.connectors.remote.RemoteSignedRequest
import io.sunaro.app.core.connectors.workflow.ConnectorWorkflowEngine
import io.sunaro.app.core.connectors.workflow.ConnectorWorkflowJson
import io.sunaro.app.core.connectors.workflow.StepApproval
import io.sunaro.app.core.connectors.workflow.WorkflowCheckpointBundle
import io.sunaro.app.core.connectors.workflow.WorkflowDefinition
import io.sunaro.app.core.connectors.workflow.WorkflowEvent
import io.sunaro.app.core.connectors.workflow.WorkflowEventType
import io.sunaro.app.core.connectors.workflow.WorkflowSnapshot
import io.sunaro.app.core.connectors.workflow.WorkflowState
import io.sunaro.app.core.connectors.workflow.WorkflowStep
import io.sunaro.app.core.connectors.workflow.WorkflowStepContext
import io.sunaro.app.core.connectors.workflow.WorkflowStepDefinition
import io.sunaro.app.core.connectors.workflow.WorkflowStepExecutor
import io.sunaro.app.core.connectors.workflow.WorkflowStepResult
import io.sunaro.app.core.connectors.workflow.WorkflowStepState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.security.SecureRandom
import java.util.Locale
import kotlin.random.Random

class Fuzz_T24_ConnectorsRemoteWorkflow_Test {

    private val nastyTokens = listOf(
        "", " ", "\t", "\n", "\r\n", "\u0000", "\u0001", "\u001F", "\u007F",
        "..", "../", "..\\", "a/../b", "a/.. /b", "a/.../b", "/etc/passwd",
        "C:\\Windows\\System32\\config", "\\\\server\\share",
        "😀\uD83D\uDE00", "\u202Egnp.exe", "\uD800", "\uDC00",
        "a".repeat(1025), "a".repeat(70000),
        "NaN", "Infinity", "-Infinity", "2147483648", "-1", "0",
        "9223372036854775808", "9223372036854775807", "-9223372036854775808",
        "true", "TRUE", "%2e%2e", "....//", "TOPSECRET_ARG_SENTINEL",
        "https://ok.example.com", "http://insecure.example.com"
    )

    private fun randomUnicode(rng: Random, maxLen: Int): String {
        val sb = StringBuilder()
        repeat(rng.nextInt(0, maxLen + 1)) {
            when (rng.nextInt(7)) {
                0 -> sb.append(('a' + rng.nextInt(26)))
                1 -> sb.append((0x21 + rng.nextInt(0x5E)).toChar())
                2 -> sb.appendCodePoint(0x1F600 + rng.nextInt(64))
                3 -> sb.append('\u202E')
                4 -> sb.append(if (rng.nextBoolean()) '\uD800' else '\uDC00')
                5 -> sb.append((0x00 + rng.nextInt(0x20)).toChar())
                else -> sb.append("中文")
            }
        }
        return sb.toString()
    }

    private fun randomNasty(rng: Random, maxSuffix: Int): String {
        val base = nastyTokens[rng.nextInt(nastyTokens.size)]
        return when (rng.nextInt(4)) {
            0 -> base
            1 -> base + randomUnicode(rng, maxSuffix)
            2 -> randomUnicode(rng, maxSuffix) + base
            else -> base.take(minOf(base.length, 16)) + randomUnicode(rng, maxSuffix)
        }
    }

    private fun validHost(): RemotePcHost = RemotePcHost(
        hostId = "pc-1",
        hostFingerprint = "a".repeat(64),
        displayName = "Sunaro PC",
        endpoint = "https://pc.example.com:443"
    )

    private fun validRequestFor(action: RemoteAction, rng: Random): RemoteActionRequest = when (action) {
        RemoteAction.STATUS, RemoteAction.READ_CLIPBOARD -> RemoteActionRequest(action)
        RemoteAction.LIST_DIRECTORY -> RemoteActionRequest(
            action,
            mapOf("path" to "docs/dir", "limit" to (1 + rng.nextInt(500)).toString())
        )
        RemoteAction.READ_FILE_SNIPPET -> RemoteActionRequest(
            action,
            mapOf(
                "path" to "docs/readme.md",
                "offset" to rng.nextInt(0, 1_000).toString(),
                "maxBytes" to (1 + rng.nextInt(1024)).toString()
            )
        )
        RemoteAction.OPEN_APP -> RemoteActionRequest(action, mapOf("app" to "com.example.app"))
        RemoteAction.RUN_RESTRICTED_COMMAND -> RemoteActionRequest(
            action,
            mapOf("command" to listOf("ls -la", "whoami", "date")[rng.nextInt(3)])
        )
        RemoteAction.WRITE_FILE -> RemoteActionRequest(
            action,
            mapOf(
                "path" to "notes/a.txt",
                "content" to "hello",
                "append" to if (rng.nextBoolean()) "true" else "false"
            )
        )
        RemoteAction.WRITE_CLIPBOARD -> RemoteActionRequest(action, mapOf("text" to "hello"))
    }

    private fun randomActionRequest(rng: Random): RemoteActionRequest {
        val action = RemoteAction.entries[rng.nextInt(RemoteAction.entries.size)]
        if (rng.nextInt(3) != 0) return validRequestFor(action, rng)
        val args = LinkedHashMap<String, String>()
        val keys = listOf(
            "path", "limit", "offset", "maxBytes", "app", "command", "content", "append", "text",
            "extra", "", "\u0000", randomUnicode(rng, 3)
        )
        repeat(rng.nextInt(0, 4)) {
            args[keys[rng.nextInt(keys.size)]] = randomNasty(rng, 8)
        }
        return RemoteActionRequest(action, args)
    }

    private fun hasLoneSurrogate(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= text.length || !Character.isLowSurrogate(text[i + 1])) return true
                i += 2
            } else if (Character.isLowSurrogate(c)) {
                return true
            } else {
                i++
            }
        }
        return false
    }

    @Test
    fun fuzzRemotePcPolicyMalformedArguments_400Rounds() {
        val rng = Random(2401)
        val actions = RemoteAction.entries
        for (round in 0 until 400) {
            val action = actions[rng.nextInt(actions.size)]
            val args = LinkedHashMap<String, String>()
            val keys = listOf(
                "path", "limit", "offset", "maxBytes", "app", "command", "content", "append",
                "text", "extra", "", "\u0000", randomUnicode(rng, 4)
            )
            repeat(rng.nextInt(0, 5)) {
                args[keys[rng.nextInt(keys.size)]] = randomNasty(rng, 12)
            }
            if (action == RemoteAction.LIST_DIRECTORY ||
                action == RemoteAction.READ_FILE_SNIPPET ||
                action == RemoteAction.WRITE_FILE
            ) {
                if (rng.nextBoolean()) args["path"] = randomNasty(rng, 12)
            }
            if (action == RemoteAction.WRITE_FILE || action == RemoteAction.WRITE_CLIPBOARD) {
                if (rng.nextInt(3) == 0) {
                    val key = if (action == RemoteAction.WRITE_FILE) "content" else "text"
                    val length = if (rng.nextInt(20) == 0) rng.nextInt(1_000, 66_000) else rng.nextInt(0, 1_026)
                    args[key] = buildString {
                        repeat(length) { append(if (rng.nextInt(20) == 0) "😀" else "x") }
                    }
                }
            }
            val request = RemoteActionRequest(action, args)
            try {
                RemotePcPolicy.validate(request)
            } catch (_: RemotePcException) {
            } catch (t: Throwable) {
                fail("round=$round action=$action unexpected ${t::class.java.name}: ${t.message}")
            }
        }

        RemotePcPolicy.validate(RemoteActionRequest(RemoteAction.STATUS))
        RemotePcPolicy.validate(
            RemoteActionRequest(
                RemoteAction.READ_FILE_SNIPPET,
                mapOf("path" to "docs/readme.md", "offset" to "0", "maxBytes" to "1024")
            )
        )
        RemotePcPolicy.validate(
            RemoteActionRequest(
                RemoteAction.RUN_RESTRICTED_COMMAND,
                mapOf("command" to "ls -la")
            )
        )

        var acceptedTraversal = false
        try {
            RemotePcPolicy.validate(
                RemoteActionRequest(
                    RemoteAction.READ_FILE_SNIPPET,
                    mapOf("path" to "foo/.. /secret.txt")
                )
            )
            acceptedTraversal = true
        } catch (_: RemotePcException) {
        }
        assertFalse(
            "RemotePcPolicy.validatePath must reject Windows trailing-space traversal segment '.. '",
            acceptedTraversal
        )
    }

    @Test
    fun fuzzRemotePcOutputsBoundaries_450Rounds() {
        val rng = Random(2402)
        val limits = listOf(
            1, 2, 3, 4, 7, 16, 64, 256, 4_096, RemotePcProtocol.DEFAULT_OUTPUT_LIMIT_BYTES
        )
        for (round in 0 until 450) {
            val text = buildString {
                val n = if (rng.nextInt(15) == 0) rng.nextInt(1_000, 5_000) else rng.nextInt(0, 200)
                repeat(n) {
                    when (rng.nextInt(7)) {
                        0 -> append(('a' + rng.nextInt(26)))
                        1 -> append((rng.nextInt(0x20)).toChar())
                        2 -> appendCodePoint(0x1F600 + rng.nextInt(80))
                        3 -> append('\u202E')
                        4 -> append(if (rng.nextBoolean()) '\uD800' else '\uDC00')
                        5 -> append('\u007F')
                        else -> append("中文")
                    }
                }
            }
            val wellFormed = !hasLoneSurrogate(text)
            val maxBytes = limits[rng.nextInt(limits.size)]
            val out = RemotePcOutputs.truncate(text, maxBytes)
            assertTrue("round=$round returnedBytes out of range", out.returnedBytes in 0..maxBytes)
            if (wellFormed) {
                assertEquals(
                    "round=$round truncated UTF-8 length mismatch",
                    out.text.toByteArray(Charsets.UTF_8).size,
                    out.returnedBytes
                )
            }
            val again = RemotePcOutputs.truncate(out.text, maxBytes)
            assertFalse("round=$round re-truncate must not truncate", again.truncated)
            assertEquals("round=$round re-truncate text mismatch", out.text, again.text)

            val bytes = ByteArray(rng.nextInt(0, 300))
            rng.nextBytes(bytes)
            if (rng.nextInt(3) == 0 && bytes.isNotEmpty()) {
                bytes[bytes.size - 1] = rng.nextInt(0x80, 0x100).toByte()
            }
            val readMax = 1 + rng.nextInt(64)
            val bounded = RemotePcOutputs.readBounded(ByteArrayInputStream(bytes), readMax)
            assertTrue("round=$round readBounded returnedBytes out of range", bounded.returnedBytes in 0..readMax)
            assertEquals("round=$round readBounded truncation flag mismatch", bytes.size > readMax, bounded.truncated)
        }

        for (bad in listOf(0, -1, Int.MIN_VALUE, RemotePcProtocol.MAX_OUTPUT_LIMIT_BYTES + 1)) {
            try {
                RemotePcOutputs.truncate("x", bad)
                fail("truncate should reject limit=$bad")
            } catch (_: IllegalArgumentException) {
            }
            try {
                RemotePcOutputs.readBounded(ByteArrayInputStream(ByteArray(0)), bad)
                fail("readBounded should reject limit=$bad")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test
    fun fuzzRemotePcCryptoNormalizationAndCanonicalization_400Rounds() {
        val rng = Random(2403)
        val baseHost = validHost()
        val endpoints = listOf(
            "https://pc.example.com",
            "HTTPS://PC.EXAMPLE.COM:8443/path",
            "http://pc.example.com",
            "https://user@pc.example.com",
            "https://pc.example.com#frag",
            "https://pc.example.com:0",
            "https://pc.example.com:65536",
            "https://[::1]:443",
            "https://pc.example.com\\@evil.com",
            "https://%65vil.example.com",
            "https://pc.example.com/" + "a".repeat(700)
        )
        for (round in 0 until 400) {
            val host = baseHost.copy(
                hostId = randomNasty(rng, 8),
                hostFingerprint = randomNasty(rng, 8),
                displayName = randomNasty(rng, 12),
                endpoint = if (rng.nextInt(3) == 0) randomNasty(rng, 12) else endpoints[rng.nextInt(endpoints.size)]
            )
            try {
                val normalized = RemotePcCrypto.normalizeHost(host)
                assertTrue(
                    "round=$round hostId invalid: ${normalized.hostId}",
                    normalized.hostId.matches(Regex("[a-z0-9][a-z0-9._-]{0,63}"))
                )
                assertTrue(
                    "round=$round fingerprint invalid",
                    normalized.hostFingerprint.matches(Regex("[0-9a-f]{32,128}"))
                )
                assertTrue("round=$round endpoint not https", normalized.endpoint.startsWith("https://", ignoreCase = true))
                assertTrue(
                    "round=$round displayName invalid",
                    normalized.displayName.isNotEmpty() &&
                        normalized.displayName.length <= 80 &&
                        normalized.displayName.none { it.code < 0x20 || it.code == 0x7F }
                )
                assertEquals("round=$round normalizeHost must be idempotent", normalized, RemotePcCrypto.normalizeHost(normalized))
            } catch (_: RemotePcException) {
            } catch (t: Throwable) {
                fail("round=$round normalizeHost unexpected ${t::class.java.name}: ${t.message}")
            }

            val action = RemoteAction.entries[rng.nextInt(RemoteAction.entries.size)]
            val params = LinkedHashMap<String, String>()
            repeat(rng.nextInt(0, 5)) {
                params[randomNasty(rng, 4)] = randomNasty(rng, 8)
            }
            val reversed = params.entries.reversed().associate { it.key to it.value }
            val canonical = RemotePcCrypto.canonicalBody(action, params)
            assertEquals("round=$round canonical body order sensitivity", canonical, RemotePcCrypto.canonicalBody(action, reversed))
            val digest = RemotePcCrypto.actionDigest(action, params)
            assertEquals("round=$round action digest mismatch", digest, RemotePcCrypto.actionDigest(action, reversed))
            assertTrue("round=$round digest format", digest.matches(Regex("[0-9a-f]{64}")))

            val rawCode = randomNasty(rng, 8)
            val normalizedCode = RemotePcCrypto.normalizePairingCode(rawCode)
            assertEquals("round=$round pairing code must be uppercase", normalizedCode, normalizedCode.uppercase(Locale.ROOT))
            assertTrue("round=$round pairing code keeps dash/space", normalizedCode.none { it == '-' || it.isWhitespace() })

            val secret = ByteArray(1 + rng.nextInt(64)).also { rng.nextBytes(it) }
            val message = randomNasty(rng, 16)
            val mac = RemotePcCrypto.hmacSha256Base64Url(secret, message)
            assertTrue("round=$round hmac format", mac.matches(Regex("[A-Za-z0-9_-]+")))
            assertEquals("round=$round hmac deterministic", mac, RemotePcCrypto.hmacSha256Base64Url(secret, message))
            assertTrue("round=$round constantTimeEquals reflexive", RemotePcCrypto.constantTimeEquals(mac, mac))
            assertTrue("round=$round sha256 format", RemotePcCrypto.sha256Hex(message).matches(Regex("[0-9a-f]{64}")))
        }

        var rawIllegalArgument = false
        try {
            RemotePcCrypto.hmacSha256Base64Url(ByteArray(0), "message")
        } catch (_: RemotePcException) {
        } catch (_: IllegalArgumentException) {
            rawIllegalArgument = true
        } catch (t: Throwable) {
            throw AssertionError("unexpected exception for empty HMAC secret: ${t::class.java.name}", t)
        }
        assertFalse(
            "hmacSha256Base64Url(empty secret) must reject via RemotePcException instead of leaking raw IllegalArgumentException",
            rawIllegalArgument
        )
    }

    private fun assertBridgeInvariants(bridge: RemotePcBridge, round: Int) {
        val summary = bridge.pairingSummary()
        val host = bridge.currentHost
        assertEquals("round=$round summary/host presence must coincide", summary == null, host == null)
        val state = bridge.linkState
        if (state == RemotePcState.REVOKED || state == RemotePcState.UNPAIRED) {
            assertNull("round=$round state=$state must not expose host", host)
            assertNull("round=$round state=$state must not expose summary", summary)
        }
        if (host != null) {
            assertNotEquals("round=$round paired host cannot be UNPAIRED", RemotePcState.UNPAIRED, state)
        }
    }

    private fun advanceTime(now: Long, rng: Random): Long {
        val delta = listOf(0L, 1L, -1L, 59_999L, 60_000L, 60_001L, 120_000L)[rng.nextInt(7)]
        return now + delta
    }

    @Test
    fun fuzzRemotePcBridgeStateMachine_350Rounds() {
        val rng = Random(2404)
        val rngCrypto = SecureRandom()
        val host = validHost()
        for (round in 0 until 350) {
            var now = 0L
            val bridge = RemotePcBridge(clock = { now }, random = rngCrypto)
            var invite: RemotePcPairingInvite? = null
            var summary: RemotePcPairingSummary? = null
            val tokens = ArrayList<RemoteApprovalToken>()
            val tokenRequests = ArrayList<RemoteActionRequest>()

            repeat(rng.nextInt(4, 16)) { stepIndex ->
                val op = rng.nextInt(11)
                try {
                    when (op) {
                        0 -> {
                            val ttl = if (rng.nextInt(5) == 0) {
                                listOf(0L, -1L, Long.MAX_VALUE, 600_001L)[rng.nextInt(4)]
                            } else {
                                1L + rng.nextInt(600_000)
                            }
                            val mutatedHost = if (rng.nextInt(4) == 0) {
                                host.copy(hostId = randomNasty(rng, 4), endpoint = randomNasty(rng, 8))
                            } else host
                            invite = bridge.beginPairing(mutatedHost, ttlMs = ttl, now = now)
                        }
                        1 -> {
                            val inv = invite
                            val code = when {
                                inv == null -> randomNasty(rng, 4)
                                rng.nextInt(3) == 0 -> inv.code
                                rng.nextInt(2) == 0 -> inv.code.lowercase(Locale.ROOT)
                                else -> randomNasty(rng, 4)
                            }
                            val hostId = if (inv != null && rng.nextInt(3) != 0) inv.host.hostId else randomNasty(rng, 4)
                            val hostFp = if (inv != null && rng.nextInt(3) != 0) inv.host.hostFingerprint else randomNasty(rng, 8)
                            val devFp = if (rng.nextInt(10) == 0) randomNasty(rng, 8) else "b".repeat(64)
                            summary = bridge.pair(code, hostId, hostFp, devFp, now = now)
                        }
                        2 -> bridge.disconnect(now = now)
                        3 -> bridge.markOffline(now = now)
                        4 -> {
                            val hostId = if (rng.nextInt(3) == 0) randomNasty(rng, 4) else host.hostId
                            val hostFp = if (rng.nextInt(3) == 0) randomNasty(rng, 8) else host.hostFingerprint
                            bridge.reconnect(hostId, hostFp, now = now)
                        }
                        5 -> bridge.revoke(now = now)
                        6 -> {
                            val req = randomActionRequest(rng)
                            val token = bridge.approve(req, userConfirmed = rng.nextBoolean(), now = now)
                            tokens += token
                            tokenRequests += req
                        }
                        7 -> {
                            val idx = if (tokens.isNotEmpty() && rng.nextInt(2) == 0) tokens.lastIndex else -1
                            if (idx >= 0) {
                                val req = if (rng.nextBoolean()) tokenRequests[idx] else randomActionRequest(rng)
                                bridge.dispatch(req, tokens[idx], now = now)
                            } else {
                                bridge.dispatch(randomActionRequest(rng), approval = null, now = now)
                            }
                        }
                        8 -> {
                            val method = if (rng.nextBoolean()) "GET" else randomNasty(rng, 4)
                            val path = if (rng.nextBoolean()) "/v1/status" else randomNasty(rng, 8)
                            bridge.signRequest(
                                method,
                                path,
                                body = randomNasty(rng, 12),
                                approvalId = if (rng.nextBoolean()) null else randomNasty(rng, 4),
                                now = now
                            )
                        }
                        9 -> {
                            val signed = RemoteSignedRequest(
                                method = "POST",
                                path = RemotePcProtocol.ACTION_PATH,
                                sessionId = randomNasty(rng, 4),
                                hostId = host.hostId,
                                deviceFingerprint = "b".repeat(64),
                                timestamp = now,
                                nonce = randomNasty(rng, 8),
                                body = randomNasty(rng, 8)
                            )
                            bridge.verifyRequest(signed, now = now)
                        }
                        else -> now = advanceTime(now, rng)
                    }
                } catch (_: RemotePcException) {
                } catch (t: Throwable) {
                    fail("round=$round step=$stepIndex op=$op unexpected ${t::class.java.name}: ${t.message}")
                }

                assertBridgeInvariants(bridge, round)
                val log = bridge.auditLog()
                if (log.isNotEmpty()) {
                    assertTrue(
                        "round=$round audit sequence must strictly increase",
                        log.zipWithNext().all { it.first.sequence < it.second.sequence }
                    )
                    assertTrue(
                        "round=$round audit leaked argument sentinel",
                        log.none { record: RemoteAuditRecord ->
                            record.reason.contains("TOPSECRET_ARG_SENTINEL") ||
                                (record.hostId?.contains("TOPSECRET_ARG_SENTINEL") == true)
                        }
                    )
                }
                if (summary != null && bridge.linkState != RemotePcState.REVOKED) {
                    assertTrue("round=$round paired summary must belong to host", bridge.pairingSummary() != null)
                }
                if (bridge.linkState == RemotePcState.REVOKED) {
                    assertNull(bridge.currentHost)
                    assertNull(bridge.pairingSummary())
                }
            }
        }

        var now = 0L
        val bridge = RemotePcBridge(clock = { now }, random = rngCrypto)
        val invite = bridge.beginPairing(host, now = now)
        repeat(RemotePcProtocol.MAX_PAIRING_ATTEMPTS + 2) {
            try {
                bridge.pair(invite.code, invite.host.hostId, "NOT_A_FINGERPRINT", "b".repeat(64), now = ++now)
            } catch (_: RemotePcException) {
            }
        }
        var stillAccepted = false
        try {
            bridge.pair(
                invite.code,
                invite.host.hostId,
                invite.host.hostFingerprint,
                "b".repeat(64),
                now = ++now
            )
            stillAccepted = true
        } catch (_: RemotePcException) {
        }
        assertFalse(
            "Malformed fingerprint attempts must count toward MAX_PAIRING_ATTEMPTS and invalidate the invite",
            stillAccepted
        )
    }

    @Test
    fun fuzzRemotePcBridgeApprovalAndRequestIntegrity_400Rounds() {
        val rng = Random(2405)
        val rngCrypto = SecureRandom()
        val host = validHost()
        for (round in 0 until 400) {
            var now = 10_000L
            val bridge = RemotePcBridge(
                clock = { now },
                random = rngCrypto,
                pairingTtlMs = 120_000L,
                approvalTtlMs = 60_000L
            )
            val invite = bridge.beginPairing(host, now = now)
            bridge.pair(invite.code, invite.host.hostId, invite.host.hostFingerprint, "b".repeat(64), now = now)

            val method = if (rng.nextInt(3) == 0) "post" else randomNasty(rng, 4)
            val path = if (rng.nextInt(3) == 0) RemotePcProtocol.ACTION_PATH else randomNasty(rng, 8)
            val body = randomUnicode(rng, 12)
            val approvalArg = if (rng.nextBoolean()) null else if (rng.nextInt(2) == 0) bridge.newNonce() else randomNasty(rng, 4)
            val nonceArg = if (rng.nextBoolean()) bridge.newNonce() else randomNasty(rng, 6)
            val signedResult = try {
                bridge.signRequest(
                    method,
                    path,
                    body = body,
                    approvalId = approvalArg,
                    now = now,
                    timestamp = now,
                    nonce = nonceArg
                )
            } catch (_: RemotePcException) {
                null
            } catch (t: Throwable) {
                throw AssertionError("round=$round signRequest unexpected ${t::class.java.name}: ${t.message}", t)
            }
            if (signedResult != null) {
                assertEquals("round=$round method normalize", method.trim().uppercase(Locale.ROOT), signedResult.method)
                assertEquals("round=$round path preserved", path, signedResult.path)
                assertTrue("round=$round signature format", signedResult.signature.matches(Regex("[A-Za-z0-9_-]{43}")))
                val headers = signedResult.headers()
                assertEquals(signedResult.signature, headers["X-Sunaro-Signature"])
                assertEquals(signedResult.nonce, headers["X-Sunaro-Nonce"])
                assertEquals(now.toString(), headers["X-Sunaro-Timestamp"])
                if (approvalArg != null) assertEquals(approvalArg, headers["X-Sunaro-Approval"])
                try {
                    bridge.verifyRequest(
                        signedResult,
                        expectedMethod = method,
                        expectedPath = path,
                        expectedBody = body,
                        now = now
                    )
                } catch (t: Throwable) {
                    throw AssertionError("round=$round fresh signed request rejected: ${t::class.java.name}: ${t.message}", t)
                }
                var replayed = false
                try {
                    bridge.verifyRequest(
                        signedResult,
                        expectedMethod = method,
                        expectedPath = path,
                        expectedBody = body,
                        now = now
                    )
                    replayed = true
                } catch (e: RemotePcException) {
                    assertEquals("round=$round replay error", RemotePcError.REPLAYED_NONCE, e.error)
                }
                assertFalse("round=$round nonce replay must be rejected", replayed)

                val fresh = bridge.signRequest("GET", "/v1/status", body = "body", now = now, timestamp = now)
                val mutated = when (rng.nextInt(7)) {
                    0 -> fresh.copy(method = "POST")
                    1 -> fresh.copy(path = "/v1/other")
                    2 -> fresh.copy(body = "tampered")
                    3 -> fresh.copy(nonce = fresh.nonce + "X")
                    4 -> fresh.copy(timestamp = now + 1)
                    5 -> fresh.copy(signature = fresh.signature + "A")
                    else -> fresh.copy(deviceFingerprint = "c".repeat(64))
                }
                var mutationAccepted = false
                try {
                    bridge.verifyRequest(mutated, now = now)
                    mutationAccepted = true
                } catch (_: RemotePcException) {
                } catch (t: Throwable) {
                    throw AssertionError("round=$round mutated verify raw exception ${t::class.java.name}", t)
                }
                assertFalse("round=$round mutated signed request must be rejected", mutationAccepted)
            }

            val action = RemoteAction.entries[rng.nextInt(RemoteAction.entries.size)]
            val req = if (rng.nextInt(4) == 0) randomActionRequest(rng) else validRequestFor(action, rng)
            try {
                if (req.action.capability == RemoteCapability.READ_ONLY) {
                    val ticket = bridge.dispatch(req, approval = null, now = now)
                    assertEquals(RemoteCapability.READ_ONLY, ticket.capability)
                    assertNull(ticket.approvalTokenId)
                    assertNull(ticket.signedRequest.approvalId)
                    assertEquals("POST", ticket.signedRequest.method)
                    assertEquals(RemotePcProtocol.ACTION_PATH, ticket.signedRequest.path)
                } else {
                    val token = bridge.approve(req, userConfirmed = rng.nextBoolean(), now = now)
                    assertEquals(now + 60_000L, token.expiresAt)
                    assertEquals(RemotePcCrypto.actionDigest(req.action, req.arguments), token.actionDigest)
                    val ticket = bridge.dispatch(req, token, now = now)
                    assertEquals(token.tokenId, ticket.approvalTokenId)
                    assertEquals(token.tokenId, ticket.signedRequest.approvalId)
                    var reused = false
                    try {
                        bridge.dispatch(req, token, now = now)
                        reused = true
                    } catch (e: RemotePcException) {
                        assertEquals("round=$round reuse error", RemotePcError.APPROVAL_ALREADY_USED, e.error)
                    }
                    assertFalse("round=$round approval token must be single-use", reused)
                }
            } catch (_: RemotePcException) {
            } catch (t: Throwable) {
                fail("round=$round approval/dispatch unexpected ${t::class.java.name}: ${t.message}")
            }
        }

        var now = 50_000L
        val bridge = RemotePcBridge(
            clock = { now },
            random = rngCrypto,
            pairingTtlMs = 120_000L,
            approvalTtlMs = 60_000L
        )
        val invite = bridge.beginPairing(host, now = now)
        bridge.pair(invite.code, invite.host.hostId, invite.host.hostFingerprint, "b".repeat(64), now = now)
        val writeReq = RemoteActionRequest(
            RemoteAction.WRITE_FILE,
            mapOf("path" to "a.txt", "content" to "one")
        )
        val token = bridge.approve(writeReq, userConfirmed = true, now = now)
        assertEquals(now + 60_000L, token.expiresAt)

        var tamperedRejected = false
        try {
            bridge.dispatch(writeReq, token.copy(actionDigest = "0".repeat(64)), now = now)
        } catch (e: RemotePcException) {
            tamperedRejected = e.error == RemotePcError.APPROVAL_INVALID ||
                e.error == RemotePcError.APPROVAL_ACTION_MISMATCH
        }
        assertTrue("tampered approval digest must be rejected", tamperedRejected)

        val changedReq = writeReq.copy(arguments = mapOf("path" to "a.txt", "content" to "two"))
        var mismatch = false
        try {
            bridge.dispatch(changedReq, token, now = now)
        } catch (e: RemotePcException) {
            mismatch = e.error == RemotePcError.APPROVAL_ACTION_MISMATCH
        }
        assertTrue("approval bound to old payload must not authorize changed payload", mismatch)

        val ticket = bridge.dispatch(writeReq, token, now = now)
        assertEquals(token.tokenId, ticket.approvalTokenId)
        var reused = false
        try {
            bridge.dispatch(writeReq, token, now = now)
        } catch (e: RemotePcException) {
            reused = e.error == RemotePcError.APPROVAL_ALREADY_USED
        }
        assertTrue("approval token must be single-use", reused)

        val expiredToken = bridge.approve(
            writeReq.copy(arguments = mapOf("path" to "a.txt", "content" to "three")),
            userConfirmed = true,
            now = now
        )
        var expired = false
        try {
            bridge.dispatch(
                writeReq.copy(arguments = mapOf("path" to "a.txt", "content" to "three")),
                expiredToken,
                now = now + 60_000L
            )
        } catch (e: RemotePcException) {
            expired = e.error == RemotePcError.APPROVAL_EXPIRED
        }
        assertTrue("expired approval token must be rejected", expired)
    }

    @Test
    fun fuzzRemotePcBridgeExtremeClockBoundaries_250Rounds() {
        val rng = Random(2406)
        val rngCrypto = SecureRandom()
        val host = validHost()
        val extremes = listOf(
            Long.MIN_VALUE, Long.MIN_VALUE + 1, Long.MIN_VALUE + 60_000,
            -120_000L, -60_001L, -60_000L, -1L, 0L, 1L, 60_000L,
            Long.MAX_VALUE - 60_000, Long.MAX_VALUE - 1, Long.MAX_VALUE
        )
        val violations = ArrayList<String>()
        for (round in 0 until 250) {
            val extremeNow = if (rng.nextInt(4) == 0) rng.nextLong() else extremes[rng.nextInt(extremes.size)]
            val pairTtl = 1L + rng.nextInt(600_000)
            val approveTtl = 1L + rng.nextInt(300_000)
            var clockNow = 0L
            val bridge = RemotePcBridge(
                clock = { clockNow },
                random = rngCrypto,
                pairingTtlMs = pairTtl,
                approvalTtlMs = approveTtl
            )
            val invite = try {
                bridge.beginPairing(host, ttlMs = pairTtl, now = extremeNow)
            } catch (_: RemotePcException) {
                null
            } catch (t: Throwable) {
                throw AssertionError("round=$round beginPairing raw ${t::class.java.name}: ${t.message}", t)
            }
            if (invite != null) {
                if (invite.expiresAt <= invite.issuedAt) {
                    violations += "beginPairing expiry overflow round=$round now=$extremeNow ttl=$pairTtl issued=${invite.issuedAt} expires=${invite.expiresAt}"
                }
                if (invite.issuedAt != extremeNow) {
                    violations += "beginPairing issuedAt mismatch round=$round expected=$extremeNow got=${invite.issuedAt}"
                }
                try {
                    bridge.pair(invite.code, invite.host.hostId, invite.host.hostFingerprint, "b".repeat(64), now = extremeNow)
                } catch (_: RemotePcException) {
                } catch (t: Throwable) {
                    throw AssertionError("round=$round pair raw ${t::class.java.name}: ${t.message}", t)
                }
            }

            val b2 = RemotePcBridge(
                clock = { clockNow },
                random = rngCrypto,
                pairingTtlMs = 120_000L,
                approvalTtlMs = approveTtl
            )
            clockNow = 1_000L
            val inv2 = b2.beginPairing(host, now = clockNow)
            b2.pair(inv2.code, inv2.host.hostId, inv2.host.hostFingerprint, "b".repeat(64), now = clockNow)
            clockNow = extremeNow
            val req = RemoteActionRequest(RemoteAction.WRITE_CLIPBOARD, mapOf("text" to "hi"))
            val token = try {
                b2.approve(req, userConfirmed = true, now = extremeNow)
            } catch (_: RemotePcException) {
                null
            } catch (t: Throwable) {
                throw AssertionError("round=$round approve raw ${t::class.java.name}: ${t.message}", t)
            }
            if (token != null) {
                if (token.expiresAt <= token.issuedAt) {
                    violations += "approve expiry overflow round=$round now=$extremeNow ttl=$approveTtl issued=${token.issuedAt} expires=${token.expiresAt}"
                }
                if (token.issuedAt != extremeNow) {
                    violations += "approve issuedAt mismatch round=$round expected=$extremeNow got=${token.issuedAt}"
                }
            }
            val signed = try {
                b2.signRequest("GET", "/v1/status", now = extremeNow, timestamp = extremeNow)
            } catch (_: RemotePcException) {
                null
            } catch (t: Throwable) {
                throw AssertionError("round=$round signRequest raw ${t::class.java.name}: ${t.message}", t)
            }
            if (signed != null) {
                try {
                    b2.verifyRequest(signed, now = extremeNow)
                } catch (_: RemotePcException) {
                } catch (t: Throwable) {
                    throw AssertionError("round=$round verifyRequest raw ${t::class.java.name}: ${t.message}", t)
                }
            }
        }
        assertTrue(
            "Extreme clock expiry overflow violations:\n" + violations.take(6).joinToString("\n"),
            violations.isEmpty()
        )
    }

    private fun assertRestoredInvariants(snapshot: WorkflowSnapshot, round: Int) {
        assertTrue("round=$round restored events bounded", snapshot.events.size <= 256)
        assertTrue("round=$round restored steps empty", snapshot.steps.isNotEmpty())
        val ids = snapshot.steps.map { it.id }
        assertEquals("round=$round restored duplicate step ids", ids.toSet().size, ids.size)
        val known = ids.toSet()
        snapshot.steps.forEach { step ->
            assertNull("round=$round restored approval must be cleared", step.approval)
            assertTrue("round=$round restored connector blank", step.connector.isNotBlank())
            assertTrue("round=$round restored action blank", step.action.isNotBlank())
            assertTrue(
                "round=$round restored parameter key blank",
                step.parameters.keys.none { it.isBlank() }
            )
            assertTrue("round=$round restored unknown dependency", step.dependsOn.all { it in known })
            assertFalse(
                "round=$round restored WAITING_APPROVAL without requiresApproval",
                step.state == WorkflowStepState.WAITING_APPROVAL && !step.requiresApproval
            )
            assertFalse(
                "round=$round restored RUNNING approval-gated step must be UNKNOWN",
                step.state == WorkflowStepState.RUNNING && step.requiresApproval
            )
        }
        if (snapshot.steps.any { it.state == WorkflowStepState.UNKNOWN }) {
            assertTrue("round=$round UNKNOWN must make restored workflow terminal", snapshot.isTerminal)
        }
    }

    @Test
    fun fuzzWorkflowCheckpointMalformedJsonAndGraphs_400Rounds() {
        val rng = Random(2407)
        val baseSnapshot = WorkflowSnapshot(
            workflowId = "wf-base",
            title = "Base",
            state = WorkflowState.PENDING,
            revision = 2L,
            createdAt = 10L,
            updatedAt = 20L,
            steps = listOf(
                WorkflowStep(
                    id = "s1",
                    connector = "c",
                    action = "a",
                    title = "S1",
                    parameters = mapOf("k" to "v")
                ),
                WorkflowStep(
                    id = "s2",
                    connector = "c",
                    action = "b",
                    title = "S2",
                    dependsOn = setOf("s1"),
                    requiresApproval = true,
                    parameters = mapOf("x" to "y")
                )
            ),
            events = listOf(
                WorkflowEvent(1L, 10L, WorkflowEventType.WORKFLOW_CREATED, null, "Base")
            )
        )
        val baseJson = ConnectorWorkflowJson.encodeToString(WorkflowSnapshot.serializer(), baseSnapshot)
        val rawCases = listOf(
            "", " ", "\u0000", "null", "[]", "{}",
            "{\"workflowId\":\"\"}", "{\"workflowId\":\"wf\",\"steps\":[]}", "{",
            "[".repeat(80) + baseJson + "]".repeat(80),
            "{\"a\":".repeat(60) + "1" + "}".repeat(60),
            "{\"workflowId\":\"wf\",\"steps\":[{\"id\":\"s1\",\"connector\":\"c\",\"action\":\"a\",\"state\":\"BOGUS\"}]}",
            "{\"workflowId\":\"wf\",\"steps\":[{\"id\":\"s1\",\"connector\":\"c\",\"action\":\"a\",\"attempts\":9223372036854775807}],\"revision\":9223372036854775807}",
            "{\"version\":2,\"workflows\":[]}"
        )
        val engines = ArrayList<ConnectorWorkflowEngine>()
        try {
            for (round in 0 until 400) {
                val json = if (rng.nextInt(5) == 0) {
                    rawCases[rng.nextInt(rawCases.size)]
                } else if (rng.nextInt(2) == 0) {
                    val idx = rng.nextInt(baseJson.length + 1)
                    val token = randomNasty(rng, 6)
                    when (rng.nextInt(4)) {
                        0 -> baseJson.substring(0, idx) + token + baseJson.substring(idx)
                        1 -> baseJson.substring(0, idx) + token
                        2 -> {
                            val start = idx.coerceAtMost(baseJson.length - 1)
                            val end = (idx + rng.nextInt(1, 10)).coerceAtMost(baseJson.length)
                            baseJson.removeRange(start, end.coerceAtLeast(start))
                        }
                        else -> {
                            val start = idx.coerceAtMost(baseJson.length - 1)
                            val end = idx.coerceAtMost(baseJson.length)
                            baseJson.replaceRange(start, end, token.take(1))
                        }
                    }
                } else {
                    val workflowId = if (rng.nextInt(8) == 0) randomNasty(rng, 4) else "wf-$round"
                    val stepCount = if (rng.nextInt(20) == 0) 0 else rng.nextInt(1, 5)
                    val ids = (0 until stepCount).map { i ->
                        when {
                            rng.nextInt(10) == 0 -> ""
                            rng.nextInt(10) == 0 && i > 0 -> "s0"
                            else -> "s$i"
                        }
                    }
                    val steps = ids.mapIndexed { i, id ->
                        val deps = LinkedHashSet<String>()
                        if (i > 0 && rng.nextInt(2) == 0) deps += ids[rng.nextInt(i)]
                        if (rng.nextInt(10) == 0) deps += id
                        if (rng.nextInt(15) == 0) deps += randomNasty(rng, 2)
                        val params = LinkedHashMap<String, String>()
                        if (rng.nextInt(4) != 0) params["k$i"] = randomUnicode(rng, 6)
                        if (rng.nextInt(12) == 0) params[""] = "blank"
                        WorkflowStep(
                            id = id,
                            connector = if (rng.nextInt(20) == 0) " " else "c",
                            action = if (rng.nextInt(20) == 0) "" else "a",
                            title = randomUnicode(rng, 4),
                            dependsOn = deps,
                            requiresApproval = rng.nextBoolean(),
                            parameters = params,
                            state = WorkflowStepState.entries[rng.nextInt(WorkflowStepState.entries.size)],
                            attempts = listOf(-1, 0, 1, Int.MAX_VALUE)[rng.nextInt(4)],
                            startedAt = if (rng.nextBoolean()) null else rng.nextLong(),
                            finishedAt = if (rng.nextBoolean()) null else rng.nextLong(),
                            output = randomUnicode(rng, 6),
                            error = randomUnicode(rng, 6),
                            approval = if (rng.nextInt(3) == 0) {
                                StepApproval("wf-$round", id, "deadbeef", 1L)
                            } else null,
                            approvedHash = if (rng.nextBoolean()) "" else "hash"
                        )
                    }
                    val snapshot = WorkflowSnapshot(
                        workflowId = workflowId,
                        title = randomUnicode(rng, 4),
                        state = WorkflowState.entries[rng.nextInt(WorkflowState.entries.size)],
                        revision = rng.nextLong(),
                        createdAt = rng.nextLong(),
                        updatedAt = rng.nextLong(),
                        steps = steps,
                        events = List(rng.nextInt(0, 5)) { index ->
                            WorkflowEvent(
                                sequence = rng.nextLong(),
                                at = rng.nextLong(),
                                type = WorkflowEventType.entries[rng.nextInt(WorkflowEventType.entries.size)],
                                stepId = if (rng.nextBoolean()) null else "s0",
                                message = randomUnicode(rng, 4)
                            )
                        },
                        error = randomUnicode(rng, 4)
                    )
                    try {
                        ConnectorWorkflowJson.encodeToString(WorkflowSnapshot.serializer(), snapshot)
                    } catch (_: Throwable) {
                        baseJson
                    }
                }

                val engine = ConnectorWorkflowEngine(dispatcher = Dispatchers.Unconfined)
                engines += engine
                val restored = try {
                    engine.restoreCheckpoint(json)
                } catch (t: Throwable) {
                    throw AssertionError("round=$round restoreCheckpoint raw ${t::class.java.name}: ${t.message}", t)
                }
                if (restored != null) assertRestoredInvariants(restored, round)
                val all = try {
                    engine.restoreAllCheckpoints(json)
                } catch (t: Throwable) {
                    throw AssertionError("round=$round restoreAllCheckpoints raw ${t::class.java.name}: ${t.message}", t)
                }
                all.forEach { assertRestoredInvariants(it, round) }
                if (engines.size > 20) engines.removeAt(0).close()
            }
        } finally {
            engines.forEach { it.close() }
        }

        val bundleEngine = ConnectorWorkflowEngine(dispatcher = Dispatchers.Unconfined)
        try {
            assertTrue(
                "bundle with unsupported version must be ignored",
                bundleEngine.restoreAllCheckpoints("{\"version\":2,\"workflows\":[]}").isEmpty()
            )
            val emptyEngine = ConnectorWorkflowEngine(dispatcher = Dispatchers.Unconfined)
            try {
                val encodedBundle = emptyEngine.encodeAllCheckpoints()
                assertTrue(
                    "empty engine bundle must round-trip",
                    bundleEngine.restoreAllCheckpoints(encodedBundle).isEmpty()
                )
            } finally {
                emptyEngine.close()
            }
        } finally {
            bundleEngine.close()
        }

        val roundtripEngine = ConnectorWorkflowEngine(dispatcher = Dispatchers.Unconfined)
        val restoredEngine = ConnectorWorkflowEngine(dispatcher = Dispatchers.Unconfined)
        try {
            val definition = WorkflowDefinition(
                id = "wf-roundtrip",
                title = "Roundtrip",
                steps = listOf(WorkflowStepDefinition("s1", "c", "a"))
            )
            assertNotNull(roundtripEngine.registerWorkflow(definition))
            assertFalse(
                "updateStepParameters must reject blank parameter keys so checkpoints stay restorable",
                roundtripEngine.updateStepParameters("wf-roundtrip", "s1", mapOf(" " to "x"))
            )
            val checkpoint = roundtripEngine.encodeCheckpoint("wf-roundtrip")
            assertNotNull("checkpoint must encode", checkpoint)
            val restored = restoredEngine.restoreCheckpoint(checkpoint!!)
            assertNotNull(
                "Engine-produced checkpoint must round-trip; restore returned null",
                restored
            )
        } finally {
            restoredEngine.close()
            roundtripEngine.close()
        }
    }

    private fun randomStep(snapshot: WorkflowSnapshot?, rng: Random): WorkflowStep? {
        if (snapshot == null || snapshot.steps.isEmpty()) return null
        return snapshot.steps[rng.nextInt(snapshot.steps.size)]
    }

    @Test
    fun fuzzWorkflowEngineApprovalsAndUnknownState_350Rounds() {
        runTest {
            val rng = Random(2408)
            val allViolations = ArrayList<String>()
            for (round in 0 until 350) {
                val violations = ArrayList<String>()
                val execCounts = HashMap<String, Int>()
                val unknownSteps = HashSet<String>()
                val requiresApprovalById = HashMap<String, Boolean>()
                var clockValue = 1_000L

                val executor = WorkflowStepExecutor { ctx: WorkflowStepContext ->
                    val key = "${ctx.workflowId}/${ctx.stepId}"
                    val count = (execCounts[key] ?: 0) + 1
                    execCounts[key] = count
                    if (key in unknownSteps) {
                        violations += "round=$round UNKNOWN step re-executed key=$key count=$count"
                    }
                    if (ctx.payloadHash.length != 64 || ctx.payloadHash.any { it !in "0123456789abcdef" }) {
                        violations += "round=$round bad payloadHash=${ctx.payloadHash}"
                    }
                    if (ctx.attempt < 1) violations += "round=$round bad attempt=${ctx.attempt}"
                    val expectedApproval = requiresApprovalById[key]
                    if (expectedApproval != null && ctx.approved != expectedApproval) {
                        violations += "round=$round approval context mismatch key=$key expected=$expectedApproval got=${ctx.approved}"
                    }
                    when (ctx.parameters["mode"] ?: "ok") {
                        "fail" -> WorkflowStepResult.Failure("boom-${ctx.stepId}")
                        "unknown" -> {
                            unknownSteps += key
                            WorkflowStepResult.Unknown("uncertain-${ctx.stepId}")
                        }
                        "throw" -> throw IllegalStateException("boom-${ctx.stepId}")
                        else -> WorkflowStepResult.Success("out-${ctx.stepId}-${ctx.attempt}")
                    }
                }

                val workflowId = if (rng.nextInt(40) == 0) "" else "wf-$round"
                val stepCount = if (rng.nextInt(30) == 0) 0 else rng.nextInt(1, 5)
                val ids = (0 until stepCount).map { i ->
                    if (rng.nextInt(30) == 0 && i > 0) "s0" else "s$i"
                }
                val stepDefs = ids.mapIndexed { i, id ->
                    val deps = LinkedHashSet<String>()
                    if (i > 0 && rng.nextInt(2) == 0) deps += ids[rng.nextInt(i)]
                    if (rng.nextInt(25) == 0) deps += id
                    if (rng.nextInt(25) == 0) deps += "missing-$i"
                    val params = LinkedHashMap<String, String>()
                    params["mode"] = listOf("ok", "fail", "unknown", "throw")[rng.nextInt(4)]
                    if (rng.nextInt(5) == 0) params["draft"] = randomUnicode(rng, 4)
                    WorkflowStepDefinition(
                        id = id,
                        connector = if (rng.nextInt(35) == 0) " " else "c",
                        action = if (rng.nextInt(25) == 0) "missing" else listOf("a", "b")[rng.nextInt(2)],
                        title = randomUnicode(rng, 3),
                        dependsOn = deps,
                        requiresApproval = rng.nextBoolean(),
                        parameters = params
                    )
                }
                stepDefs.forEach { requiresApprovalById["$workflowId/${it.id}"] = it.requiresApproval }
                val definition = WorkflowDefinition(id = workflowId, title = "T-$round", steps = stepDefs)

                val engine = ConnectorWorkflowEngine(
                    executors = mapOf("c:a" to executor, "c:b" to executor),
                    dispatcher = Dispatchers.Unconfined,
                    clock = { clockValue }
                )
                try {
                    val accepted = if (rng.nextBoolean()) {
                        engine.registerWorkflow(definition)
                    } else {
                        engine.submit(definition)
                    }
                    if (accepted == null) {
                        assertNull("round=$round invalid definition must not install runtime", engine.snapshot(workflowId))
                        continue
                    }
                    assertTrue("round=$round initial events must be present", accepted.events.isNotEmpty())
                    if (rng.nextBoolean() && engine.snapshot(workflowId)?.state == WorkflowState.PENDING) {
                        engine.start(workflowId)
                    }

                    repeat(rng.nextInt(4, 16)) {
                        try {
                            when (rng.nextInt(11)) {
                                0 -> engine.start(workflowId)
                                1 -> engine.pause(workflowId)
                                2 -> engine.resume(workflowId)
                                3 -> engine.cancel(workflowId)
                                4 -> {
                                    val step = randomStep(engine.snapshot(workflowId), rng)
                                    if (step != null) {
                                        val hash = if (rng.nextBoolean()) step.payloadHash else randomNasty(rng, 6)
                                        engine.approve(workflowId, step.id, hash)
                                    }
                                }
                                5 -> {
                                    val step = randomStep(engine.snapshot(workflowId), rng)
                                    if (step != null) {
                                        engine.updateStepParameters(
                                            workflowId,
                                            step.id,
                                            mapOf("mode" to listOf("ok", "fail", "unknown", "throw")[rng.nextInt(4)])
                                        )
                                    }
                                }
                                6 -> {
                                    val step = randomStep(engine.snapshot(workflowId), rng)
                                    if (step != null) engine.updateStepDraft(workflowId, step.id, randomUnicode(rng, 6))
                                }
                                7 -> {
                                    val pending = engine.snapshot(workflowId)?.pendingApproval
                                    if (pending != null && rng.nextInt(3) != 0) {
                                        engine.approve(workflowId, pending.stepId, pending.payloadHash)
                                    }
                                }
                                8 -> assertNotNull("round=$round encodeCheckpoint", engine.encodeCheckpoint(workflowId))
                                9 -> {
                                    engine.observe(workflowId)
                                    engine.snapshot(workflowId)
                                }
                                else -> clockValue += listOf(0L, 1L, 1_000L)[rng.nextInt(3)]
                            }
                        } catch (t: Throwable) {
                            violations += "round=$round engine op raw ${t::class.java.name}: ${t.message}"
                        }

                        val snap = engine.snapshot(workflowId)
                        if (snap != null) {
                            if (snap.events.size > 256) violations += "round=$round events exceeded 256: ${snap.events.size}"
                            if (snap.events.zipWithNext().any { it.first.sequence >= it.second.sequence }) {
                                violations += "round=$round event sequences not strictly increasing"
                            }
                            if (snap.revision < 0) violations += "round=$round revision negative: ${snap.revision}"
                            val hasUnknown = snap.steps.any { it.state == WorkflowStepState.UNKNOWN }
                            if (hasUnknown && !snap.isTerminal) {
                                violations += "round=$round UNKNOWN step left workflow non-terminal state=${snap.state}"
                            }
                            if (snap.state == WorkflowState.BLOCKED && !hasUnknown) {
                                violations += "round=$round BLOCKED workflow without UNKNOWN step"
                            }
                        }
                    }

                    val finalSnap = engine.snapshot(workflowId)
                    if (finalSnap != null) {
                        val checkpoint = engine.encodeCheckpoint(workflowId)
                        assertNotNull("round=$round final checkpoint", checkpoint)
                        val restoreEngine = ConnectorWorkflowEngine(dispatcher = Dispatchers.Unconfined)
                        try {
                            val restored = restoreEngine.restoreCheckpoint(checkpoint!!)
                            if (restored != null && finalSnap.steps.any { it.state == WorkflowStepState.UNKNOWN }) {
                                assertTrue("round=$round restored UNKNOWN workflow must be terminal", restored.isTerminal)
                                assertTrue(
                                    "round=$round restored UNKNOWN workflow must not be RUNNING",
                                    restored.state != WorkflowState.RUNNING
                                )
                                assertTrue(
                                    "round=$round restored UNKNOWN step attempts must be preserved",
                                    restored.steps.filter { it.state == WorkflowStepState.UNKNOWN }
                                        .all { it.attempts == finalSnap.step(it.id)?.attempts }
                                )
                            }
                        } finally {
                            restoreEngine.close()
                        }
                    }
                } catch (t: Throwable) {
                    if (t is AssertionError) throw t
                    violations += "round=$round workflow unexpected ${t::class.java.name}: ${t.message}"
                } finally {
                    engine.close()
                }
                allViolations += violations.take(3)
            }

            val executionCount = intArrayOf(0)
            val unknownEngine = ConnectorWorkflowEngine(
                executors = mapOf(
                    "c:a" to WorkflowStepExecutor {
                        executionCount[0]++
                        WorkflowStepResult.Unknown("maybe")
                    }
                ),
                dispatcher = Dispatchers.Unconfined
            )
            try {
                val definition = WorkflowDefinition(
                    id = "wf-unknown",
                    title = "Unknown",
                    steps = listOf(
                        WorkflowStepDefinition(
                            id = "s1",
                            connector = "c",
                            action = "a",
                            requiresApproval = true,
                            parameters = mapOf("mode" to "unknown")
                        )
                    )
                )
                assertNotNull(unknownEngine.submit(definition))
                assertEquals(WorkflowState.WAITING_APPROVAL, unknownEngine.snapshot("wf-unknown")?.state)
                val pending = unknownEngine.snapshot("wf-unknown")!!.pendingApproval!!
                assertTrue(unknownEngine.approve("wf-unknown", "s1", pending.payloadHash))
                val after = unknownEngine.snapshot("wf-unknown")!!
                assertEquals(WorkflowState.BLOCKED, after.state)
                assertEquals(WorkflowStepState.UNKNOWN, after.step("s1")?.state)
                assertEquals(1, executionCount[0])
                assertFalse(unknownEngine.resume("wf-unknown"))
                assertFalse(unknownEngine.approve("wf-unknown", "s1", pending.payloadHash))
                assertFalse(unknownEngine.start("wf-unknown"))
                assertEquals(1, executionCount[0])

                val checkpoint = unknownEngine.encodeCheckpoint("wf-unknown")
                assertNotNull(checkpoint)
                val restoreEngine = ConnectorWorkflowEngine(
                    executors = mapOf(
                        "c:a" to WorkflowStepExecutor {
                            executionCount[0]++
                            WorkflowStepResult.Success("should-not-run")
                        }
                    ),
                    dispatcher = Dispatchers.Unconfined
                )
                try {
                    val restored = restoreEngine.restoreCheckpoint(checkpoint!!)
                    assertNotNull(restored)
                    assertEquals(WorkflowState.BLOCKED, restored?.state)
                    assertEquals(1, executionCount[0])
                    assertFalse(restoreEngine.resume("wf-unknown"))
                    assertFalse(restoreEngine.start("wf-unknown"))
                    assertEquals(1, executionCount[0])
                } finally {
                    restoreEngine.close()
                }
            } finally {
                unknownEngine.close()
            }

            assertTrue(
                "Workflow engine violations:\n" + allViolations.take(12).joinToString("\n"),
                allViolations.isEmpty()
            )
        }
    }
}
