// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.connectors.remote.RemoteAction
import io.sunaro.app.core.connectors.remote.RemoteActionRequest
import io.sunaro.app.core.connectors.remote.RemoteAuditKind
import io.sunaro.app.core.connectors.remote.RemoteAuditOutcome
import io.sunaro.app.core.connectors.remote.RemoteCapability
import io.sunaro.app.core.connectors.remote.RemotePcBridge
import io.sunaro.app.core.connectors.remote.RemotePcCrypto
import io.sunaro.app.core.connectors.remote.RemotePcError
import io.sunaro.app.core.connectors.remote.RemotePcException
import io.sunaro.app.core.connectors.remote.RemotePcHost
import io.sunaro.app.core.connectors.remote.RemotePcOutputs
import io.sunaro.app.core.connectors.remote.RemotePcProtocol
import io.sunaro.app.core.connectors.remote.RemotePcState
import io.sunaro.app.core.connectors.remote.RemoteSignedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

class RemotePcBridgeTest {
    private class TestClock(var now: Long = 1_700_000_000_000L) {
        fun advance(ms: Long) { now += ms }
    }

    private val deviceFp = "11".repeat(32)
    private val hostFp = "aa".repeat(32)
    private val otherHostFp = "bb".repeat(32)

    private fun host(
        id: String = "pc-study",
        fp: String = hostFp,
        endpoint: String = "https://pc.example.com:8443/bridge",
        name: String = "书房电脑"
    ) = RemotePcHost(id, fp, name, endpoint)

    private fun bridge(
        clock: TestClock,
        approvalTtlMs: Long = 60_000L,
        pairingTtlMs: Long = 120_000L
    ) = RemotePcBridge(
        clock = { clock.now },
        approvalTtlMs = approvalTtlMs,
        pairingTtlMs = pairingTtlMs
    )

    private fun pairBridge(
        bridge: RemotePcBridge,
        host: RemotePcHost,
        clock: TestClock,
        device: String = deviceFp
    ) = run {
        val invite = bridge.beginPairing(host, now = clock.now)
        bridge.pair(invite.code, invite.host.hostId, invite.host.hostFingerprint, device, now = clock.now)
    }

    private fun expectError(expected: RemotePcError, block: () -> Unit): RemotePcException {
        val failure = try {
            block()
            null
        } catch (e: RemotePcException) {
            e
        }
        assertNotNull("expected RemotePcException($expected) but nothing was thrown", failure)
        assertEquals("unexpected error code (${failure!!.message})", expected, failure.error)
        return failure
    }

    private fun differentLastChar(value: String): String =
        value.dropLast(1) + if (value.last() == 'A') 'B' else 'A'

    @Test
    fun pairingCodeIsOneTimeShortLivedAndAttemptLimited() {
        val clock = TestClock()
        val bridge = bridge(clock)
        val host = host()

        val invite = bridge.beginPairing(host, now = clock.now)
        assertTrue(invite.code.matches(Regex("[A-Z2-9]{4}-[A-Z2-9]{4}")))
        val summary = bridge.pair(
            " ${invite.code.lowercase().replace("-", " ")} ",
            host.hostId,
            host.hostFingerprint,
            deviceFp,
            now = clock.now
        )
        assertEquals(RemotePcState.CONNECTED, bridge.linkState)
        assertEquals(host.hostId, summary.host.hostId)
        assertEquals(host.hostFingerprint, summary.host.hostFingerprint)
        assertEquals(deviceFp, summary.deviceFingerprint)
        assertEquals(summary, bridge.pairingSummary())

        // A successful pairing consumes the code permanently.
        expectError(RemotePcError.PAIRING_UNAVAILABLE) {
            bridge.pair(invite.code, host.hostId, host.hostFingerprint, deviceFp, now = clock.now)
        }

        // Expired invites are rejected and discarded.
        val expiredBridge = bridge(clock)
        val expired = expiredBridge.beginPairing(host, now = clock.now)
        clock.advance(120_001)
        expectError(RemotePcError.PAIRING_EXPIRED) {
            expiredBridge.pair(expired.code, host.hostId, host.hostFingerprint, deviceFp, now = clock.now)
        }
        expectError(RemotePcError.PAIRING_UNAVAILABLE) {
            expiredBridge.pair(expired.code, host.hostId, host.hostFingerprint, deviceFp, now = clock.now)
        }

        // Brute force is capped at five attempts; the invite dies afterwards.
        val limitedBridge = bridge(clock)
        val limited = limitedBridge.beginPairing(host, now = clock.now)
        val wrong = if (limited.code == "AAAA-AAAA") "BBBB-BBBB" else "AAAA-AAAA"
        repeat(4) {
            expectError(RemotePcError.INVALID_PAIRING_CODE) {
                limitedBridge.pair(wrong, host.hostId, host.hostFingerprint, deviceFp, now = clock.now)
            }
        }
        expectError(RemotePcError.PAIRING_ATTEMPTS_EXCEEDED) {
            limitedBridge.pair(wrong, host.hostId, host.hostFingerprint, deviceFp, now = clock.now)
        }
        expectError(RemotePcError.PAIRING_UNAVAILABLE) {
            limitedBridge.pair(limited.code, host.hostId, host.hostFingerprint, deviceFp, now = clock.now)
        }
        assertEquals(RemotePcState.UNPAIRED, limitedBridge.linkState)
    }

    @Test
    fun pairingBindsHostAndDeviceFingerprint() {
        val clock = TestClock()
        val bridge = bridge(clock)
        val host = host()
        val invite = bridge.beginPairing(host, now = clock.now)

        expectError(RemotePcError.INVALID_FINGERPRINT) {
            bridge.pair(invite.code, host.hostId, host.hostFingerprint, "not-a-fingerprint", now = clock.now)
        }
        // Host mismatch is counted as a failed guess and does not pair.
        expectError(RemotePcError.HOST_MISMATCH) {
            bridge.pair(invite.code, host.hostId, otherHostFp, deviceFp, now = clock.now)
        }
        assertEquals(RemotePcState.UNPAIRED, bridge.linkState)

        // Normalization accepts uppercase hex fingerprints and the original code remains valid.
        val summary = bridge.pair(
            invite.code.uppercase(),
            host.hostId.uppercase(),
            host.hostFingerprint.uppercase(),
            deviceFp.uppercase(),
            now = clock.now
        )
        assertEquals(host.hostId, summary.host.hostId)
        assertEquals(hostFp, summary.host.hostFingerprint)
        assertEquals(deviceFp, summary.deviceFingerprint)
    }

    @Test
    fun plaintextAndInsecureEndpointsAreRejected() {
        val clock = TestClock()
        val bridge = bridge(clock)

        val insecure = listOf(
            "http://192.168.1.20:8080/bridge",
            "http://localhost:8080",
            "http://pc.example.com",
            "ws://pc.example.com",
            "ftp://pc.example.com",
            "https://" + "user" + ":" + "pass@pc.example.com",
            "https://pc.example.com/#frag",
            "not a url"
        )
        for (endpoint in insecure) {
            expectError(RemotePcError.INSECURE_ENDPOINT) {
                bridge.beginPairing(host(endpoint = endpoint), now = clock.now)
            }
        }
        expectError(RemotePcError.INVALID_HOST) {
            bridge.beginPairing(host(id = "bad host id"), now = clock.now)
        }

        val invite = bridge.beginPairing(host(endpoint = "https://pc.example.com:8443/bridge"), now = clock.now)
        assertTrue(invite.host.endpoint.startsWith("https://"))
    }

    @Test
    fun signedRequestsBindEveryFieldAndRejectTampering() {
        val clock = TestClock()
        val bridge = bridge(clock)
        val host = host()
        pairBridge(bridge, host, clock)

        val ticket = bridge.dispatch(RemoteActionRequest(RemoteAction.STATUS), now = clock.now)
        val signed = ticket.signedRequest
        assertEquals("POST", signed.method)
        assertEquals(RemotePcProtocol.ACTION_PATH, signed.path)
        assertEquals(host.hostId, signed.hostId)
        assertEquals(deviceFp, signed.deviceFingerprint)
        assertEquals(clock.now, signed.timestamp)
        assertNull(signed.approvalId)
        assertTrue(signed.signature.isNotBlank())
        assertEquals(signed.signature, signed.headers()["X-Sunaro-Signature"])
        assertEquals(host.hostId, signed.headers()["X-Sunaro-Host"])
        assertEquals(deviceFp, signed.headers()["X-Sunaro-Device"])
        assertFalse(signed.headers().keys.any { it.contains("secret", ignoreCase = true) })

        bridge.verifyRequest(
            signed,
            expectedMethod = "POST",
            expectedPath = RemotePcProtocol.ACTION_PATH,
            expectedBody = ticket.request.canonicalBody(),
            now = clock.now
        )
        expectError(RemotePcError.REPLAYED_NONCE) { bridge.verifyRequest(signed, now = clock.now) }

        fun fresh(): RemoteSignedRequest =
            bridge.signRequest("POST", RemotePcProtocol.ACTION_PATH, "{\"a\":1}", now = clock.now)

        expectError(RemotePcError.INVALID_SIGNATURE) {
            bridge.verifyRequest(fresh().copy(body = "{\"a\":2}"), now = clock.now)
        }
        expectError(RemotePcError.INVALID_SIGNATURE) {
            bridge.verifyRequest(fresh().copy(path = "/v1/remote-pc/other"), now = clock.now)
        }
        expectError(RemotePcError.INVALID_SIGNATURE) {
            bridge.verifyRequest(fresh().copy(method = "GET"), now = clock.now)
        }
        expectError(RemotePcError.INVALID_SIGNATURE) {
            bridge.verifyRequest(fresh().copy(timestamp = clock.now + 1), now = clock.now)
        }
        expectError(RemotePcError.INVALID_SIGNATURE) {
            bridge.verifyRequest(fresh().copy(nonce = bridge.newNonce()), now = clock.now)
        }
        expectError(RemotePcError.INVALID_SIGNATURE) {
            bridge.verifyRequest(fresh().copy(approvalId = "forged-approval-id"), now = clock.now)
        }
        val good = fresh()
        expectError(RemotePcError.INVALID_SIGNATURE) {
            bridge.verifyRequest(good.copy(signature = differentLastChar(good.signature)), now = clock.now)
        }
        expectError(RemotePcError.HOST_MISMATCH) {
            bridge.verifyRequest(fresh().copy(hostId = "other-pc"), now = clock.now)
        }
        expectError(RemotePcError.HOST_MISMATCH) {
            bridge.verifyRequest(fresh().copy(deviceFingerprint = otherHostFp), now = clock.now)
        }
        expectError(RemotePcError.SESSION_MISMATCH) {
            bridge.verifyRequest(fresh().copy(sessionId = "other-session"), now = clock.now)
        }

        // Expected request binding mismatch fails before the nonce is recorded.
        val probe = fresh()
        expectError(RemotePcError.INVALID_REQUEST) {
            bridge.verifyRequest(probe, expectedBody = "different", now = clock.now)
        }
        bridge.verifyRequest(probe, expectedBody = "{\"a\":1}", now = clock.now)

        // A request signed with a different link secret is rejected.
        val other = bridge(clock)
        pairBridge(other, host, clock)
        val foreign = other.signRequest("POST", RemotePcProtocol.ACTION_PATH, "{}", now = clock.now)
        expectError(RemotePcError.SESSION_MISMATCH) { bridge.verifyRequest(foreign, now = clock.now) }
        val activeSessionId = bridge.pairingSummary()!!.sessionId
        expectError(RemotePcError.INVALID_SIGNATURE) {
            bridge.verifyRequest(foreign.copy(sessionId = activeSessionId), now = clock.now)
        }
    }

    @Test
    fun replayWindowRejectsStaleFutureAndReusedNonces() {
        val clock = TestClock()
        val bridge = bridge(clock)
        val host = host()
        pairBridge(bridge, host, clock)
        val base = clock.now

        // Exactly 60s old is still inside the inclusive window.
        val edge = bridge.signRequest(
            "POST", RemotePcProtocol.ACTION_PATH, "{}",
            now = base, timestamp = base, nonce = "edge-0123456789abcdef"
        )
        clock.now = base + 60_000
        bridge.verifyRequest(edge, now = clock.now)

        // 60s + 1ms old is rejected.
        val stale = bridge.signRequest(
            "POST", RemotePcProtocol.ACTION_PATH, "{}",
            now = clock.now, timestamp = base, nonce = "stale-0123456789abcdef"
        )
        clock.now = base + 60_001
        expectError(RemotePcError.TIMESTAMP_OUTSIDE_WINDOW) { bridge.verifyRequest(stale, now = clock.now) }

        // Future timestamps beyond +60s are rejected; +60s exactly is accepted once.
        val future = bridge.signRequest(
            "POST", RemotePcProtocol.ACTION_PATH, "{}",
            now = clock.now, timestamp = clock.now + 60_001, nonce = "future-0123456789abcde"
        )
        expectError(RemotePcError.TIMESTAMP_OUTSIDE_WINDOW) { bridge.verifyRequest(future, now = clock.now) }
        val futureEdge = bridge.signRequest(
            "POST", RemotePcProtocol.ACTION_PATH, "{}",
            now = clock.now, timestamp = clock.now + 60_000, nonce = "futureedge-0123456789a"
        )
        bridge.verifyRequest(futureEdge, now = clock.now)
        expectError(RemotePcError.REPLAYED_NONCE) { bridge.verifyRequest(futureEdge, now = clock.now) }

        // Reusing a nonce with a new signature/body is still a replay.
        val replayNonce = "shared-0123456789abcdef"
        val first = bridge.signRequest("POST", RemotePcProtocol.ACTION_PATH, "one", now = clock.now, nonce = replayNonce)
        bridge.verifyRequest(first, now = clock.now)
        val second = bridge.signRequest("POST", RemotePcProtocol.ACTION_PATH, "two", now = clock.now, nonce = replayNonce)
        expectError(RemotePcError.REPLAYED_NONCE) { bridge.verifyRequest(second, now = clock.now) }

        // A well-signed request with an old timestamp is rejected even without being seen before.
        val old = bridge.signRequest(
            "POST", RemotePcProtocol.ACTION_PATH, "{}",
            now = clock.now, timestamp = clock.now - 61_000, nonce = "old-0123456789abcdefg"
        )
        expectError(RemotePcError.TIMESTAMP_OUTSIDE_WINDOW) { bridge.verifyRequest(old, now = clock.now) }
    }

    @Test
    fun capabilityTiersAreStrictAndUnapprovedMutationIsBlocked() {
        val clock = TestClock()
        val bridge = bridge(clock)
        val host = host()
        pairBridge(bridge, host, clock)

        val readOnly = listOf(
            RemoteActionRequest(RemoteAction.STATUS),
            RemoteActionRequest(
                RemoteAction.LIST_DIRECTORY,
                mapOf("path" to "C:\\Work\\sample\\Docs", "limit" to "20")
            ),
            RemoteActionRequest(
                RemoteAction.READ_FILE_SNIPPET,
                mapOf("path" to "C:\\Work\\sample\\notes.txt", "offset" to "0", "maxBytes" to "1024")
            )
        )
        val approvalRequired = listOf(
            RemoteActionRequest(RemoteAction.OPEN_APP, mapOf("app" to "notepad.exe")),
            RemoteActionRequest(RemoteAction.RUN_RESTRICTED_COMMAND, mapOf("command" to "hostname")),
            RemoteActionRequest(RemoteAction.WRITE_FILE, mapOf("path" to "C:\\Work\\sample\\note.txt", "content" to "hello")),
            RemoteActionRequest(RemoteAction.WRITE_CLIPBOARD, mapOf("text" to "hello")),
            RemoteActionRequest(RemoteAction.READ_CLIPBOARD)
        )

        for (request in readOnly) {
            assertEquals(RemoteCapability.READ_ONLY, request.action.capability)
            val ticket = bridge.dispatch(request, now = clock.now)
            assertEquals(RemoteCapability.READ_ONLY, ticket.capability)
            assertNull(ticket.approvalTokenId)
            assertNull(ticket.signedRequest.approvalId)
            bridge.verifyRequest(ticket.signedRequest, now = clock.now)
        }
        for (request in approvalRequired) {
            assertEquals(RemoteCapability.APPROVAL_REQUIRED, request.action.capability)
            expectError(RemotePcError.APPROVAL_REQUIRED) { bridge.dispatch(request, now = clock.now) }
        }
        val snapshot = bridge.auditLog()
        val deniedDispatches = snapshot.filter {
            it.kind == RemoteAuditKind.DISPATCH && it.outcome == RemoteAuditOutcome.DENIED
        }
        assertEquals(approvalRequired.size, deniedDispatches.size)
        assertTrue(deniedDispatches.all {
            it.reason == "approval_required" && it.capability == RemoteCapability.APPROVAL_REQUIRED
        })

        // Approved mutation works once, with the approval id bound into the signed request.
        val write = approvalRequired[2]
        val writeToken = bridge.approve(write, userConfirmed = true, now = clock.now)
        val writeTicket = bridge.dispatch(write, writeToken, now = clock.now)
        assertEquals(RemoteCapability.APPROVAL_REQUIRED, writeTicket.capability)
        assertEquals(writeToken.tokenId, writeTicket.signedRequest.approvalId)
        assertEquals(writeToken.tokenId, writeTicket.approvalTokenId)

        // Policy rejections apply to both dispatch and approval.
        val invalidRequests = listOf(
            RemoteActionRequest(
                RemoteAction.WRITE_FILE,
                mapOf("path" to "C:\\Work\\..\\Windows\\system32\\x", "content" to "x")
            ),
            RemoteActionRequest(
                RemoteAction.WRITE_FILE,
                mapOf("path" to "C:\\note.txt", "content" to "x".repeat(RemotePcProtocol.MAX_WRITE_CONTENT_BYTES + 1))
            ),
            RemoteActionRequest(
                RemoteAction.WRITE_FILE,
                mapOf("path" to "C:\\note.txt", "content" to "x", "extra" to "1")
            ),
            RemoteActionRequest(RemoteAction.RUN_RESTRICTED_COMMAND, mapOf("command" to "rm -rf /")),
            RemoteActionRequest(RemoteAction.RUN_RESTRICTED_COMMAND, mapOf("command" to "whoami && del /q *")),
            RemoteActionRequest(RemoteAction.RUN_RESTRICTED_COMMAND, mapOf("command" to "hostname; shutdown /s")),
            RemoteActionRequest(RemoteAction.RUN_RESTRICTED_COMMAND, mapOf("command" to "powershell -c Get-Process")),
            RemoteActionRequest(
                RemoteAction.READ_FILE_SNIPPET,
                mapOf("path" to "C:\\note.txt", "maxBytes" to (RemotePcProtocol.MAX_SNIPPET_BYTES + 1).toString())
            ),
            RemoteActionRequest(RemoteAction.OPEN_APP, mapOf("app" to "cmd.exe /c calc")),
            RemoteActionRequest(
                RemoteAction.WRITE_CLIPBOARD,
                mapOf("text" to "x".repeat(RemotePcProtocol.MAX_CLIPBOARD_BYTES + 1))
            ),
            RemoteActionRequest(RemoteAction.STATUS, mapOf("path" to "/"))
        )
        for (bad in invalidRequests) {
            expectError(RemotePcError.INVALID_ARGUMENT) { bridge.dispatch(bad, now = clock.now) }
            expectError(RemotePcError.INVALID_ARGUMENT) { bridge.approve(bad, userConfirmed = true, now = clock.now) }
        }

        // Read-only actions cannot be "approved".
        expectError(RemotePcError.NOT_APPROVAL_REQUIRED) {
            bridge.approve(RemoteActionRequest(RemoteAction.STATUS), userConfirmed = true, now = clock.now)
        }

        // Allowed restricted command works once explicitly approved.
        val command = RemoteActionRequest(RemoteAction.RUN_RESTRICTED_COMMAND, mapOf("command" to "hostname"))
        val commandToken = bridge.approve(command, userConfirmed = true, now = clock.now)
        val commandTicket = bridge.dispatch(command, commandToken, now = clock.now)
        assertEquals(RemoteCapability.APPROVAL_REQUIRED, commandTicket.capability)
        assertEquals(commandToken.tokenId, commandTicket.signedRequest.approvalId)
    }

    @Test
    fun approvalsAreExplicitHostBoundActionBoundAndSingleUse() {
        val clock = TestClock()
        val bridge = bridge(clock)
        val host = host()
        pairBridge(bridge, host, clock)

        val request = RemoteActionRequest(
            RemoteAction.WRITE_FILE,
            mapOf("path" to "C:\\Work\\sample\\report.txt", "content" to "quarterly numbers")
        )
        expectError(RemotePcError.CONFIRMATION_REQUIRED) {
            bridge.approve(request, userConfirmed = false, now = clock.now)
        }
        expectError(RemotePcError.CONFIRMATION_REQUIRED) {
            bridge.approve(request, now = clock.now)
        }

        val token = bridge.approve(request, userConfirmed = true, now = clock.now)
        assertEquals(host.hostId, token.hostId)
        assertEquals(host.hostFingerprint, token.hostFingerprint)
        assertEquals(deviceFp, token.deviceFingerprint)
        assertEquals(RemotePcCrypto.actionDigest(request.action, request.arguments), token.actionDigest)
        assertEquals(clock.now + 60_000L, token.expiresAt)

        // The token is bound to the exact action digest.
        val changedContent = request.copy(arguments = request.arguments + ("content" to "tampered"))
        expectError(RemotePcError.APPROVAL_ACTION_MISMATCH) {
            bridge.dispatch(changedContent, token, now = clock.now)
        }
        val otherAction = RemoteActionRequest(RemoteAction.WRITE_CLIPBOARD, mapOf("text" to "quarterly numbers"))
        expectError(RemotePcError.APPROVAL_ACTION_MISMATCH) {
            bridge.dispatch(otherAction, token, now = clock.now)
        }

        // Failed mismatched attempts do not consume the token; the original action runs once.
        val ticket = bridge.dispatch(request, token, now = clock.now)
        assertEquals(token.tokenId, ticket.approvalTokenId)
        assertEquals(token.tokenId, ticket.signedRequest.approvalId)
        bridge.verifyRequest(ticket.signedRequest, expectedBody = request.canonicalBody(), now = clock.now)
        expectError(RemotePcError.APPROVAL_ALREADY_USED) {
            bridge.dispatch(request, token, now = clock.now)
        }

        // Tampered token fields and signatures are rejected.
        val second = bridge.approve(request, userConfirmed = true, now = clock.now)
        expectError(RemotePcError.APPROVAL_HOST_MISMATCH) {
            bridge.dispatch(request, second.copy(hostFingerprint = otherHostFp), now = clock.now)
        }
        expectError(RemotePcError.APPROVAL_HOST_MISMATCH) {
            bridge.dispatch(request, second.copy(hostId = "other-pc"), now = clock.now)
        }
        expectError(RemotePcError.APPROVAL_INVALID) {
            bridge.dispatch(request, second.copy(sessionId = "other-session"), now = clock.now)
        }
        expectError(RemotePcError.APPROVAL_INVALID) {
            bridge.dispatch(request, second.copy(deviceFingerprint = otherHostFp), now = clock.now)
        }
        expectError(RemotePcError.APPROVAL_INVALID) {
            bridge.dispatch(request, second.copy(expiresAt = second.expiresAt + 60_000), now = clock.now)
        }
        expectError(RemotePcError.APPROVAL_INVALID) {
            bridge.dispatch(request, second.copy(signature = differentLastChar(second.signature)), now = clock.now)
        }
        expectError(RemotePcError.APPROVAL_INVALID) {
            bridge.dispatch(request, second.copy(tokenId = "forged-token-id-1234"), now = clock.now)
        }
        // The untouched second token is still usable after those rejected attempts.
        assertNotNull(bridge.dispatch(request, second, now = clock.now))

        // A token issued by a different host/pairing cannot be used here.
        val otherBridge = bridge(clock)
        pairBridge(otherBridge, host(id = "pc-other", fp = otherHostFp), clock)
        val foreign = otherBridge.approve(request, userConfirmed = true, now = clock.now)
        expectError(RemotePcError.APPROVAL_HOST_MISMATCH) {
            bridge.dispatch(request, foreign, now = clock.now)
        }
    }

    @Test
    fun approvalsExpireAtTtlBoundary() {
        val clock = TestClock()
        val bridge = bridge(clock, approvalTtlMs = 30_000L)
        val host = host()
        pairBridge(bridge, host, clock)

        val request = RemoteActionRequest(RemoteAction.OPEN_APP, mapOf("app" to "notepad.exe"))
        val early = bridge.approve(request, userConfirmed = true, now = clock.now)
        val expiring = bridge.approve(request, userConfirmed = true, now = clock.now)
        val issuedAt = clock.now
        assertEquals(issuedAt + 30_000L, expiring.expiresAt)

        clock.now = issuedAt + 29_999
        assertNotNull(bridge.dispatch(request, early, now = clock.now))

        clock.now = issuedAt + 30_000
        expectError(RemotePcError.APPROVAL_EXPIRED) { bridge.dispatch(request, expiring, now = clock.now) }
        clock.advance(1)
        expectError(RemotePcError.APPROVAL_EXPIRED) { bridge.dispatch(request, expiring, now = clock.now) }
    }

    @Test
    fun hostChangeInvalidatesApprovalsAndForcesRepair() {
        val clock = TestClock()
        val bridge = bridge(clock)
        val host = host(id = "pc-study", fp = hostFp)
        pairBridge(bridge, host, clock)

        val request = RemoteActionRequest(RemoteAction.WRITE_CLIPBOARD, mapOf("text" to "approved clipboard"))
        val token = bridge.approve(request, userConfirmed = true, now = clock.now)
        val signedBefore = bridge.dispatch(RemoteActionRequest(RemoteAction.STATUS), now = clock.now).signedRequest
        val oldSummary = bridge.pairingSummary()!!

        // Same host after a transient disconnect keeps the link recoverable.
        bridge.disconnect(now = clock.now)
        bridge.reconnect("pc-study", hostFp, now = clock.now)
        assertEquals(RemotePcState.CONNECTED, bridge.linkState)

        // A changed fingerprint on reconnect revokes immediately and kills the approval.
        expectError(RemotePcError.HOST_MISMATCH) {
            bridge.reconnect("pc-study", otherHostFp, now = clock.now)
        }
        assertEquals(RemotePcState.REVOKED, bridge.linkState)
        assertNull(bridge.currentHost)
        assertNull(bridge.pairingSummary())
        expectError(RemotePcError.PAIRING_REVOKED) { bridge.dispatch(request, token, now = clock.now) }
        expectError(RemotePcError.PAIRING_REVOKED) { bridge.verifyRequest(signedBefore, now = clock.now) }

        // A changed host id triggers the same revocation.
        val secondBridge = bridge(clock)
        pairBridge(secondBridge, host, clock)
        val secondToken = secondBridge.approve(request, userConfirmed = true, now = clock.now)
        expectError(RemotePcError.HOST_MISMATCH) {
            secondBridge.reconnect("pc-other", hostFp, now = clock.now)
        }
        assertEquals(RemotePcState.REVOKED, secondBridge.linkState)
        expectError(RemotePcError.PAIRING_REVOKED) {
            secondBridge.dispatch(request, secondToken, now = clock.now)
        }

        // Re-pair the same host id but a new machine fingerprint with a fresh invite.
        val newHost = host(id = "pc-study", fp = otherHostFp)
        val newInvite = bridge.beginPairing(newHost, now = clock.now)
        val newSummary = bridge.pair(
            newInvite.code, newHost.hostId, newHost.hostFingerprint, deviceFp, now = clock.now
        )
        assertEquals(RemotePcState.CONNECTED, bridge.linkState)
        assertNotEquals(oldSummary.sessionId, newSummary.sessionId)

        // Old approval and old signed request belong to the previous host/session.
        expectError(RemotePcError.APPROVAL_HOST_MISMATCH) { bridge.dispatch(request, token, now = clock.now) }
        expectError(RemotePcError.SESSION_MISMATCH) { bridge.verifyRequest(signedBefore, now = clock.now) }

        // A fresh approval on the new host works.
        val newToken = bridge.approve(request, userConfirmed = true, now = clock.now)
        val ticket = bridge.dispatch(request, newToken, now = clock.now)
        assertEquals(newToken.tokenId, ticket.approvalTokenId)
        assertEquals(otherHostFp, ticket.host.hostFingerprint)
    }

    @Test
    fun revocationWipesSecretsApprovalsAndAuditIsRedacted() {
        val clock = TestClock()
        val bridge = bridge(clock)
        val host = host()
        val invite = bridge.beginPairing(host, now = clock.now)
        val summary = bridge.pair(invite.code, host.hostId, host.hostFingerprint, deviceFp, now = clock.now)

        val sensitivePath = "C:\\Work\\sample\\secret-passwords.txt"
        val sensitiveContent = "TOPSECRET-FILE-CONTENT-424242"
        val clipboardText = "TOPSECRET-CLIPBOARD-999999"
        val write = RemoteActionRequest(
            RemoteAction.WRITE_FILE,
            mapOf("path" to sensitivePath, "content" to sensitiveContent)
        )
        val writeToken = bridge.approve(write, userConfirmed = true, now = clock.now)
        bridge.dispatch(write, writeToken, now = clock.now)

        val openApp = RemoteActionRequest(RemoteAction.OPEN_APP, mapOf("app" to "notepad.exe"))
        val pendingToken = bridge.approve(openApp, userConfirmed = true, now = clock.now)
        val clip = RemoteActionRequest(RemoteAction.WRITE_CLIPBOARD, mapOf("text" to clipboardText))
        val clipToken = bridge.approve(clip, userConfirmed = true, now = clock.now)
        val signed = bridge.signRequest(
            "POST", RemotePcProtocol.ACTION_PATH, "body-with-$sensitiveContent", now = clock.now
        )

        bridge.revoke(now = clock.now)
        assertEquals(RemotePcState.REVOKED, bridge.linkState)
        assertNull(bridge.currentHost)
        assertNull(bridge.pairingSummary())

        expectError(RemotePcError.PAIRING_REVOKED) { bridge.dispatch(clip, clipToken, now = clock.now) }
        expectError(RemotePcError.PAIRING_REVOKED) { bridge.dispatch(openApp, pendingToken, now = clock.now) }
        expectError(RemotePcError.PAIRING_REVOKED) { bridge.verifyRequest(signed, now = clock.now) }
        expectError(RemotePcError.PAIRING_REVOKED) {
            bridge.signRequest("POST", RemotePcProtocol.ACTION_PATH, "{}", now = clock.now)
        }
        expectError(RemotePcError.PAIRING_REVOKED) {
            bridge.approve(clip, userConfirmed = true, now = clock.now)
        }
        expectError(RemotePcError.PAIRING_REVOKED) {
            bridge.reconnect(host.hostId, host.hostFingerprint, now = clock.now)
        }
        expectError(RemotePcError.PAIRING_REVOKED) { bridge.markOffline(now = clock.now) }
        expectError(RemotePcError.PAIRING_REVOKED) { bridge.disconnect(now = clock.now) }
        expectError(RemotePcError.PAIRING_UNAVAILABLE) {
            bridge.pair(invite.code, host.hostId, host.hostFingerprint, deviceFp, now = clock.now)
        }

        // Audit is complete but strictly redacted.
        val records = bridge.auditLog()
        val auditText = records.joinToString("\n")
        assertFalse(auditText.contains(sensitiveContent))
        assertFalse(auditText.contains(clipboardText))
        assertFalse(auditText.contains(sensitivePath))
        assertFalse(auditText.contains(invite.code))
        assertFalse(auditText.contains(invite.code.replace("-", "")))
        assertFalse(auditText.contains(writeToken.signature))
        assertFalse(auditText.contains(writeToken.tokenId))
        assertFalse(auditText.contains(summary.sessionId))
        assertTrue(records.any { it.kind == RemoteAuditKind.PAIRING && it.outcome == RemoteAuditOutcome.ALLOWED })
        assertTrue(records.any { it.kind == RemoteAuditKind.APPROVAL && it.outcome == RemoteAuditOutcome.ALLOWED })
        assertTrue(records.any { it.kind == RemoteAuditKind.DISPATCH && it.outcome == RemoteAuditOutcome.ALLOWED })
        assertTrue(records.any { it.kind == RemoteAuditKind.REVOCATION && it.outcome == RemoteAuditOutcome.STATE_CHANGED })
        assertEquals(records.map { it.sequence }, records.indices.map { it + 1L })
        assertFalse(invite.toString().contains(invite.code))
        assertFalse(writeToken.toString().contains(writeToken.signature))

        // After revocation a brand new pairing works; every old artifact stays invalid.
        val newHost = host(id = "pc-new", fp = otherHostFp)
        val newInvite = bridge.beginPairing(newHost, now = clock.now)
        val newSummary = bridge.pair(
            newInvite.code, newHost.hostId, newHost.hostFingerprint, deviceFp, now = clock.now
        )
        assertEquals(RemotePcState.CONNECTED, bridge.linkState)
        assertNotEquals(summary.sessionId, newSummary.sessionId)
        expectError(RemotePcError.APPROVAL_HOST_MISMATCH) { bridge.dispatch(clip, clipToken, now = clock.now) }
        expectError(RemotePcError.SESSION_MISMATCH) { bridge.verifyRequest(signed, now = clock.now) }
    }

    @Test
    fun disconnectAndOfflineStatesBlockTrafficAndRecover() {
        val clock = TestClock()
        val bridge = bridge(clock)
        val host = host()

        expectError(RemotePcError.NOT_PAIRED) {
            bridge.dispatch(RemoteActionRequest(RemoteAction.STATUS), now = clock.now)
        }
        expectError(RemotePcError.NOT_PAIRED) { bridge.disconnect(now = clock.now) }
        expectError(RemotePcError.NOT_PAIRED) { bridge.markOffline(now = clock.now) }
        expectError(RemotePcError.NOT_PAIRED) {
            bridge.reconnect(host.hostId, host.hostFingerprint, now = clock.now)
        }

        pairBridge(bridge, host, clock)
        val signed = bridge.signRequest("POST", RemotePcProtocol.ACTION_PATH, "{}", now = clock.now)
        val approvalRequest = RemoteActionRequest(RemoteAction.OPEN_APP, mapOf("app" to "notepad.exe"))
        val token = bridge.approve(approvalRequest, userConfirmed = true, now = clock.now)

        bridge.disconnect(now = clock.now)
        assertEquals(RemotePcState.DISCONNECTED, bridge.linkState)
        expectError(RemotePcError.LINK_DISCONNECTED) {
            bridge.dispatch(RemoteActionRequest(RemoteAction.STATUS), now = clock.now)
        }
        expectError(RemotePcError.LINK_DISCONNECTED) { bridge.verifyRequest(signed, now = clock.now) }
        expectError(RemotePcError.LINK_DISCONNECTED) {
            bridge.signRequest("POST", RemotePcProtocol.ACTION_PATH, "{}", now = clock.now)
        }
        expectError(RemotePcError.LINK_DISCONNECTED) {
            bridge.approve(approvalRequest, userConfirmed = true, now = clock.now)
        }
        expectError(RemotePcError.LINK_DISCONNECTED) {
            bridge.dispatch(approvalRequest, token, now = clock.now)
        }

        // Same-host reconnect resumes; a still-live approval remains valid within its TTL.
        bridge.reconnect(host.hostId, host.hostFingerprint, now = clock.now)
        assertEquals(RemotePcState.CONNECTED, bridge.linkState)
        val ticket = bridge.dispatch(approvalRequest, token, now = clock.now)
        assertEquals(token.tokenId, ticket.approvalTokenId)

        // Offline blocks all traffic.
        bridge.markOffline(now = clock.now)
        assertEquals(RemotePcState.OFFLINE, bridge.linkState)
        expectError(RemotePcError.LINK_OFFLINE) {
            bridge.dispatch(RemoteActionRequest(RemoteAction.STATUS), now = clock.now)
        }
        expectError(RemotePcError.LINK_OFFLINE) { bridge.verifyRequest(ticket.signedRequest, now = clock.now) }
        expectError(RemotePcError.LINK_OFFLINE) {
            bridge.signRequest("POST", RemotePcProtocol.ACTION_PATH, "{}", now = clock.now)
        }
        expectError(RemotePcError.LINK_OFFLINE) {
            bridge.approve(approvalRequest, userConfirmed = true, now = clock.now)
        }

        // Offline with a changed host identity revokes instead of silently reconnecting.
        expectError(RemotePcError.HOST_MISMATCH) {
            bridge.reconnect(host.hostId, otherHostFp, now = clock.now)
        }
        assertEquals(RemotePcState.REVOKED, bridge.linkState)
        expectError(RemotePcError.PAIRING_REVOKED) {
            bridge.reconnect(host.hostId, host.hostFingerprint, now = clock.now)
        }

        // Offline -> reconnect works with the same host on a fresh pairing.
        val recoverBridge = bridge(clock)
        pairBridge(recoverBridge, host, clock)
        recoverBridge.markOffline(now = clock.now)
        expectError(RemotePcError.LINK_OFFLINE) {
            recoverBridge.dispatch(RemoteActionRequest(RemoteAction.STATUS), now = clock.now)
        }
        recoverBridge.reconnect(host.hostId, host.hostFingerprint, now = clock.now)
        assertEquals(RemotePcState.CONNECTED, recoverBridge.linkState)
        assertNotNull(recoverBridge.dispatch(RemoteActionRequest(RemoteAction.STATUS), now = clock.now))
    }

    @Test
    fun largeOutputsAreTruncatedWithoutOomOrBrokenCharacters() {
        val huge = "x".repeat(2_000_000)
        val truncated = RemotePcOutputs.truncate(huge, 1024)
        assertTrue(truncated.truncated)
        assertEquals(1024, truncated.returnedBytes)
        assertEquals(1024, truncated.text.length)

        val small = RemotePcOutputs.truncate("hello", 1024)
        assertFalse(small.truncated)
        assertEquals("hello", small.text)
        assertEquals(5, small.returnedBytes)

        // Limits count UTF-8 bytes, not UTF-16 chars.
        val chinese = RemotePcOutputs.truncate("你好世界", 7)
        assertTrue(chinese.truncated)
        assertEquals("你好", chinese.text)
        assertEquals(6, chinese.returnedBytes)
        val exact = RemotePcOutputs.truncate("你好", 6)
        assertFalse(exact.truncated)
        assertEquals("你好", exact.text)

        // Surrogate pairs are never split.
        val emoji = RemotePcOutputs.truncate("a\uD83D\uDE00b", 4)
        assertTrue(emoji.truncated)
        assertEquals("a", emoji.text)
        assertFalse(emoji.text.contains('\uD83D'))
        val emojiFits = RemotePcOutputs.truncate("a\uD83D\uDE00b", 5)
        assertTrue(emojiFits.truncated)
        assertEquals("a\uD83D\uDE00", emojiFits.text)
        assertEquals(5, emojiFits.returnedBytes)

        // A huge hostile stream is read at most limit + 1 bytes.
        var produced = 0
        val stream = object : InputStream() {
            override fun read(): Int {
                if (produced >= 10_000_000) return -1
                produced++
                return 'a'.code
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (produced >= 10_000_000) return -1
                val n = minOf(len, 10_000_000 - produced)
                for (i in 0 until n) b[off + i] = 'a'.code.toByte()
                produced += n
                return n
            }
        }
        val bounded = RemotePcOutputs.readBounded(stream, 4096)
        assertTrue(bounded.truncated)
        assertEquals(4096, bounded.returnedBytes)
        assertEquals(4096, bounded.text.length)
        assertTrue("stream should stop at limit + 1 bytes, read=$produced", produced <= 4097)

        // Stream ending mid UTF-8 sequence drops the incomplete character.
        val bytes = "你好".toByteArray(Charsets.UTF_8)
        val cut = RemotePcOutputs.readBounded(ByteArrayInputStream(bytes.copyOf(4)), 4)
        assertFalse(cut.truncated)
        assertEquals("你", cut.text)
        assertEquals(3, cut.returnedBytes)

        val complete = RemotePcOutputs.readBounded(ByteArrayInputStream(bytes), 6)
        assertFalse(complete.truncated)
        assertEquals("你好", complete.text)
        assertEquals(6, complete.returnedBytes)

        val mid = RemotePcOutputs.readBounded(ByteArrayInputStream(bytes), 4)
        assertTrue(mid.truncated)
        assertEquals("你", mid.text)
        assertEquals(3, mid.returnedBytes)
        assertTrue(mid.text.toByteArray(Charsets.UTF_8).size <= 4)

        for (bad in listOf(0, -1, RemotePcProtocol.MAX_OUTPUT_LIMIT_BYTES + 1)) {
            try {
                RemotePcOutputs.truncate("x", bad)
                fail("expected limit rejection for $bad")
            } catch (_: IllegalArgumentException) {
                // expected
            }
            try {
                RemotePcOutputs.readBounded(ByteArrayInputStream(ByteArray(0)), bad)
                fail("expected limit rejection for $bad")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }

        // Bridge convenience wrappers share the same bounded behavior.
        val bridge = bridge(TestClock())
        assertTrue(bridge.limitOutput(huge, 128).truncated)
        assertEquals(
            64,
            bridge.readResponse(ByteArrayInputStream(ByteArray(1_000) { 'z'.code.toByte() }), 64).returnedBytes
        )
    }
}
