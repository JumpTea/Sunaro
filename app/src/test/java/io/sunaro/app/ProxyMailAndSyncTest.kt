// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.sync.AgentProxyAddress
import io.sunaro.app.core.sync.ApprovalDenial
import io.sunaro.app.core.sync.ApprovalResult
import io.sunaro.app.core.sync.DeviceSyncEngine
import io.sunaro.app.core.sync.DispatchDenial
import io.sunaro.app.core.sync.DispatchResult
import io.sunaro.app.core.sync.DispatchStatus
import io.sunaro.app.core.sync.HttpsSelfHostedSyncTransport
import io.sunaro.app.core.sync.IdentitySwitchConsent
import io.sunaro.app.core.sync.InboundMail
import io.sunaro.app.core.sync.MailIdentity
import io.sunaro.app.core.sync.MailPurpose
import io.sunaro.app.core.sync.PersonalAccount
import io.sunaro.app.core.sync.PreviewResult
import io.sunaro.app.core.sync.PreviewState
import io.sunaro.app.core.sync.PrivacyViolation
import io.sunaro.app.core.sync.ProxyMailboxIdentity
import io.sunaro.app.core.sync.RouteRequest
import io.sunaro.app.core.sync.RouteResult
import io.sunaro.app.core.sync.RoutingRule
import io.sunaro.app.core.sync.SendPermit
import io.sunaro.app.core.sync.SendPreview
import io.sunaro.app.core.sync.SyncAttachment
import io.sunaro.app.core.sync.SyncCipher
import io.sunaro.app.core.sync.SyncCryptoException
import io.sunaro.app.core.sync.SyncEnvelope
import io.sunaro.app.core.sync.SyncKind
import io.sunaro.app.core.sync.SyncPayload
import io.sunaro.app.core.sync.SyncPayloadRejectedException
import io.sunaro.app.core.sync.SyncPrivacyFilter
import io.sunaro.app.core.sync.SyncProtocolException
import io.sunaro.app.core.sync.SyncPullRequest
import io.sunaro.app.core.sync.SyncPullResponse
import io.sunaro.app.core.sync.SyncPushRequest
import io.sunaro.app.core.sync.SyncPushResponse
import io.sunaro.app.core.sync.SyncRecord
import io.sunaro.app.core.sync.SyncTransport
import io.sunaro.app.core.sync.SyncTransportException
import io.sunaro.app.core.sync.TransportResult
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class ProxyMailAndSyncTest {
    private val proxy = AgentProxyAddress("nim+forms@proxy.sunaro.test")
    private val personal = PersonalAccount("me@example.test", "me-account", "Me")
    private val work = PersonalAccount("work@example.test", "work-account", "Work")

    private fun gateway(
        rules: List<RoutingRule> = emptyList(),
        now: () -> Long = { 1_000L }
    ): ProxyMailboxIdentity = ProxyMailboxIdentity(
        proxies = listOf(proxy),
        accounts = listOf(personal, work),
        routingRules = rules,
        defaultOutbound = personal,
        clock = now
    )

    private fun routed(result: RouteResult): io.sunaro.app.core.sync.RouteDecision =
        (result as? RouteResult.Routed)?.decision
            ?: throw AssertionError("Expected routed result, got $result")

    private fun denied(result: RouteResult): RouteResult.Denied =
        result as? RouteResult.Denied ?: throw AssertionError("Expected denial, got $result")

    private fun ready(result: PreviewResult): SendPreview =
        (result as? PreviewResult.Ready)?.preview
            ?: throw AssertionError("Expected preview, got $result")

    private fun approved(result: ApprovalResult): ApprovalResult.Approved =
        result as? ApprovalResult.Approved ?: throw AssertionError("Expected approval, got $result")

    private fun rejectedApproval(result: ApprovalResult): ApprovalResult.Rejected =
        result as? ApprovalResult.Rejected ?: throw AssertionError("Expected approval rejection, got $result")

    // ---------------------------------------------------------------------
    // Proxy mailbox identity, routing, preview and anti-resend constraints
    // ---------------------------------------------------------------------

    @Test
    fun agentProxyAndPersonalAccountsAreStrictlySeparateTypes() {
        val parsed = requireNotNull(AgentProxyAddress.parse("  NIM+Forms-7@Proxy.Sunaro.Test  "))
        assertEquals("nim+forms-7@proxy.sunaro.test", parsed.address)
        assertEquals("forms-7", parsed.alias)
        assertEquals("proxy.sunaro.test", parsed.domain)
        assertEquals(parsed, AgentProxyAddress.of("forms-7", "PROXY.SUNARO.TEST"))

        assertNull(AgentProxyAddress.parse("me@example.test"))
        assertNull(AgentProxyAddress.parse("nim+@proxy.sunaro.test"))
        assertNull(AgentProxyAddress.parse("nim+bad alias@proxy.sunaro.test"))
        assertNull(AgentProxyAddress.parse("nim+alias@localhost"))
        assertNull(AgentProxyAddress.parse("nim+a..b@proxy.sunaro.test"))
        assertThrows(IllegalArgumentException::class.java) { AgentProxyAddress("me@example.test") }
        assertThrows(IllegalArgumentException::class.java) { AgentProxyAddress.of("bad alias", "proxy.sunaro.test") }

        val account = PersonalAccount("Me@Example.TEST", displayName = " Me ")
        assertEquals("me@example.test", account.address)
        assertEquals("me@example.test", account.id)
        assertEquals("Me", account.displayName)
        val explicitId = PersonalAccount("me@example.test", "acct-1")
        assertEquals("acct-1", explicitId.id)

        // A proxy address can never be silently treated as the person's sending account.
        assertNull(PersonalAccount.parse(proxy.address))
        assertThrows(IllegalArgumentException::class.java) { PersonalAccount(proxy.address) }
        assertNull(PersonalAccount.parse("not-an-email"))

        val proxyIdentity: MailIdentity = MailIdentity.Proxy(parsed)
        val personalIdentity: MailIdentity = MailIdentity.Personal(account)
        assertEquals(parsed.address, proxyIdentity.address)
        assertEquals(account.address, personalIdentity.address)
        assertNotEquals(proxyIdentity, personalIdentity)
        assertEquals(proxyIdentity, MailIdentity.Proxy(parsed))
    }

    @Test
    fun defaultRoutingKeepsProxyRepliesOnProxyAndRequiresPersonalForNewMail() {
        val box = gateway()
        val proxyInbound = InboundMail(MailIdentity.Proxy(proxy), "sender@example.test", formRelay = true)

        val formReply = routed(
            box.route(RouteRequest(MailPurpose.REPLY, listOf("Sender@Example.test"), proxyInbound))
        )
        assertEquals(MailIdentity.Proxy(proxy), formReply.identity)
        assertEquals(MailIdentity.Proxy(proxy), formReply.origin)
        assertFalse(formReply.identitySwitched)
        assertFalse(formReply.consentRequired)
        assertTrue(formReply.proxyRelay)
        assertNull(formReply.ruleId)

        val newOutbound = routed(
            box.route(RouteRequest(MailPurpose.NEW_OUTBOUND, listOf("client@example.test")))
        )
        assertEquals(MailIdentity.Personal(personal), newOutbound.identity)
        assertFalse(newOutbound.identitySwitched)
        assertFalse(newOutbound.proxyRelay)

        // A proxy is receive/form-relay only: it cannot originate cold outbound mail.
        val proxyOutbound = denied(
            box.route(
                RouteRequest(
                    MailPurpose.NEW_OUTBOUND,
                    listOf("client@example.test"),
                    requestedIdentity = MailIdentity.Proxy(proxy)
                )
            )
        )
        assertEquals(io.sunaro.app.core.sync.DenialCode.PROXY_OUTBOUND_FORBIDDEN, proxyOutbound.code)

        val personalInbound = InboundMail(MailIdentity.Personal(personal), "friend@example.test")
        val personalReply = routed(
            box.route(RouteRequest(MailPurpose.REPLY, listOf("friend@example.test"), personalInbound))
        )
        assertEquals(MailIdentity.Personal(personal), personalReply.identity)
        assertFalse(personalReply.proxyRelay)
        assertFalse(personalReply.identitySwitched)

        assertEquals(
            io.sunaro.app.core.sync.DenialCode.INBOUND_REQUIRED,
            denied(box.route(RouteRequest(MailPurpose.REPLY, listOf("friend@example.test")))).code
        )
        assertEquals(
            io.sunaro.app.core.sync.DenialCode.INVALID_MESSAGE,
            denied(box.route(RouteRequest(MailPurpose.NEW_OUTBOUND, listOf("not-an-email")))).code
        )
    }

    @Test
    fun routingRulesCanProposeOrDenyButNeverSwitchSilently() {
        val proxyToPersonal = RoutingRule(
            id = "proxy-inbound-via-personal",
            priority = 10,
            purpose = MailPurpose.REPLY,
            inboundAddress = proxy.address,
            preferredIdentity = MailIdentity.Personal(personal)
        )
        val proxyInbound = InboundMail(MailIdentity.Proxy(proxy), "sender@example.test", formRelay = true)
        val switch = routed(
            gateway(listOf(proxyToPersonal)).route(
                RouteRequest(MailPurpose.REPLY, listOf("sender@example.test"), proxyInbound)
            )
        )
        assertEquals(MailIdentity.Personal(personal), switch.identity)
        assertEquals(MailIdentity.Proxy(proxy), switch.origin)
        assertTrue(switch.identitySwitched)
        assertTrue(switch.consentRequired)
        assertFalse(switch.proxyRelay)
        assertEquals("proxy-inbound-via-personal", switch.ruleId)
        assertTrue(switch.reason.contains("explicit confirmation"))

        // The reverse direction is equally guarded: personal inbound cannot silently become proxy.
        val personalToProxy = RoutingRule(
            id = "personal-inbound-via-proxy",
            priority = 10,
            purpose = MailPurpose.REPLY,
            inboundAddress = personal.address,
            preferredIdentity = MailIdentity.Proxy(proxy)
        )
        val reverse = routed(
            gateway(listOf(personalToProxy)).route(
                RouteRequest(
                    MailPurpose.REPLY,
                    listOf("friend@example.test"),
                    InboundMail(MailIdentity.Personal(personal), "friend@example.test")
                )
            )
        )
        assertEquals(MailIdentity.Proxy(proxy), reverse.identity)
        assertTrue(reverse.identitySwitched)
        assertTrue(reverse.consentRequired)
        assertTrue(reverse.proxyRelay)

        val deny = RoutingRule(
            id = "deny-blocked-domain",
            priority = 100,
            purpose = MailPurpose.NEW_OUTBOUND,
            recipientDomain = "blocked.test",
            denyReason = "blocked domain"
        )
        val deniedRoute = denied(
            gateway(listOf(deny)).route(RouteRequest(MailPurpose.NEW_OUTBOUND, listOf("x@blocked.test")))
        )
        assertEquals(io.sunaro.app.core.sync.DenialCode.RULE_DENIED, deniedRoute.code)
        assertEquals("blocked domain", deniedRoute.message)

        val unknownRule = RoutingRule(
            id = "unknown-identity",
            priority = 10,
            purpose = MailPurpose.REPLY,
            inboundAddress = proxy.address,
            preferredIdentity = MailIdentity.Personal(PersonalAccount("stranger@elsewhere.test"))
        )
        assertEquals(
            io.sunaro.app.core.sync.DenialCode.UNKNOWN_IDENTITY,
            denied(
                gateway(listOf(unknownRule)).route(
                    RouteRequest(MailPurpose.REPLY, listOf("sender@example.test"), proxyInbound)
                )
            ).code
        )

        // Equal priority is resolved by ascending rule id, independent of declaration order.
        val tieRules = listOf(
            RoutingRule("b-rule", priority = 5, recipientDomain = "tie.test", preferredIdentity = MailIdentity.Personal(work)),
            RoutingRule("a-rule", priority = 5, recipientDomain = "tie.test", denyReason = "a wins")
        )
        val tie = denied(
            gateway(tieRules).route(RouteRequest(MailPurpose.NEW_OUTBOUND, listOf("x@tie.test")))
        )
        assertEquals(io.sunaro.app.core.sync.DenialCode.RULE_DENIED, tie.code)
        assertEquals("a wins", tie.message)
    }

    @Test
    fun switchedIdentityRequiresConsentBoundToExactPreview() {
        var now = 5_000L
        val rule = RoutingRule(
            id = "switch-to-personal",
            priority = 10,
            purpose = MailPurpose.REPLY,
            inboundAddress = proxy.address,
            preferredIdentity = MailIdentity.Personal(personal)
        )
        val box = gateway(listOf(rule)) { now }
        val inbound = InboundMail(MailIdentity.Proxy(proxy), "sender@example.test", formRelay = true)
        val request = RouteRequest(MailPurpose.REPLY, listOf("Sender@Example.test"), inbound)
        val preview = ready(box.createPreview(request, "Re: Invoice", "Approved, see you Monday."))

        assertTrue(preview.identitySwitched)
        assertTrue(preview.consentRequired)
        assertNotNull(preview.consentNotice)
        assertEquals(MailIdentity.Personal(personal), preview.identity)
        assertEquals(MailIdentity.Proxy(proxy), preview.origin)
        assertEquals(listOf("sender@example.test"), preview.to)
        assertEquals("sender@example.test", preview.to.single())
        assertEquals(PreviewState.PREVIEW, preview.state)
        assertEquals(64, preview.digest.length)

        var sends = 0
        val transport = io.sunaro.app.core.sync.OutboundMailTransport {
            sends++
            TransportResult(DispatchStatus.ACCEPTED, "relay-42")
        }

        assertEquals(
            ApprovalDenial.DIGEST_MISMATCH,
            rejectedApproval(box.approve(preview.id, "0".repeat(64), null)).code
        )
        assertEquals(
            ApprovalDenial.CONSENT_REQUIRED,
            rejectedApproval(box.approve(preview.id, preview.digest, null)).code
        )

        now = 6_000L
        val consent = IdentitySwitchConsent(
            previewId = preview.id,
            previewDigest = preview.digest,
            from = preview.origin!!,
            to = preview.identity,
            confirmedAt = now
        )
        assertEquals(
            ApprovalDenial.CONSENT_MISMATCH,
            rejectedApproval(box.approve(preview.id, preview.digest, consent.copy(previewId = "another-preview"))).code
        )
        assertEquals(
            ApprovalDenial.CONSENT_MISMATCH,
            rejectedApproval(box.approve(preview.id, preview.digest, consent.copy(previewDigest = "f".repeat(64)))).code
        )
        assertEquals(
            ApprovalDenial.CONSENT_MISMATCH,
            rejectedApproval(box.approve(preview.id, preview.digest, consent.copy(from = preview.identity))).code
        )
        assertEquals(
            ApprovalDenial.CONSENT_MISMATCH,
            rejectedApproval(box.approve(preview.id, preview.digest, consent.copy(to = MailIdentity.Personal(work)))).code
        )
        assertEquals(
            ApprovalDenial.CONSENT_MISMATCH,
            rejectedApproval(box.approve(preview.id, preview.digest, consent.copy(confirmedAt = 4_999L))).code
        )
        assertEquals(0, sends)
        assertEquals(PreviewState.PREVIEW, box.preview(preview.id)?.state)

        val ok = approved(box.approve(preview.id, preview.digest, consent))
        assertEquals(MailIdentity.Personal(personal), ok.permit.identity)
        assertEquals(PreviewState.APPROVED, ok.preview.state)
        assertEquals(consent, ok.preview.approval?.consent)

        val sent = box.dispatch(ok.permit, transport)
        assertTrue(sent is DispatchResult.Sent)
        assertEquals(1, sends)
        val receipt = (sent as DispatchResult.Sent).receipt
        assertEquals("relay-42", receipt.providerMessageId)
        assertEquals(PreviewState.SENT, box.preview(preview.id)?.state)

        val replay = box.dispatch(ok.permit, transport)
        assertTrue(replay is DispatchResult.Blocked)
        assertEquals(PreviewState.SENT, (replay as DispatchResult.Blocked).state)
        assertEquals(1, sends)
        assertEquals(
            ApprovalDenial.NOT_AWAITING_APPROVAL,
            rejectedApproval(box.approve(preview.id, preview.digest, consent)).code
        )
    }

    @Test
    fun previewDigestApprovalAndReplayProtection() {
        var now = 1_000L
        val box = gateway(now = { now })
        val inbound = InboundMail(MailIdentity.Proxy(proxy), "sender@example.test", formRelay = true)
        val request = RouteRequest(MailPurpose.REPLY, listOf("sender@example.test"), inbound)

        val first = ready(box.createPreview(request, "Re: Form", "Here is the confirmation."))
        val second = ready(box.createPreview(request, "Re: Form", "Here is a different body."))
        assertFalse(first.identitySwitched)
        assertFalse(first.consentRequired)
        assertNull(first.consentNotice)
        assertNotEquals(first.id, second.id)
        assertNotEquals(first.operationId, second.operationId)
        assertNotEquals(first.digest, second.digest)
        assertEquals(PreviewState.PREVIEW, first.state)

        assertEquals(
            ApprovalDenial.DIGEST_MISMATCH,
            rejectedApproval(box.approve(first.id, second.digest, null)).code
        )
        now = 1_500L
        val unnecessaryConsent = IdentitySwitchConsent(
            previewId = first.id,
            previewDigest = first.digest,
            from = first.identity,
            to = first.identity,
            confirmedAt = now
        )
        assertEquals(
            ApprovalDenial.CONSENT_MISMATCH,
            rejectedApproval(box.approve(first.id, first.digest, unnecessaryConsent)).code
        )

        val permit = approved(box.approve(first.id, first.digest, null)).permit
        var calls = 0
        val forged = permit.copy(approvalToken = "forged-token")
        val denied = box.dispatch(forged) {
            calls++
            TransportResult(DispatchStatus.ACCEPTED, "should-not-happen")
        }
        assertTrue(denied is DispatchResult.Denied)
        assertEquals(DispatchDenial.INVALID_PERMIT, (denied as DispatchResult.Denied).code)
        assertEquals(0, calls)

        assertTrue(box.cancel(second.id))
        assertFalse(box.cancel(second.id))
        assertEquals(
            ApprovalDenial.NOT_AWAITING_APPROVAL,
            rejectedApproval(box.approve(second.id, second.digest, null)).code
        )

        val sent = box.dispatch(permit) {
            calls++
            assertEquals(PreviewState.SENDING, it.state)
            assertEquals(first.operationId, it.operationId)
            TransportResult(DispatchStatus.ACCEPTED, "smtp-1")
        }
        assertTrue(sent is DispatchResult.Sent)
        assertEquals(1, calls)

        val replay = box.dispatch(permit) {
            calls++
            TransportResult(DispatchStatus.ACCEPTED, "smtp-2")
        }
        assertTrue(replay is DispatchResult.Blocked)
        assertEquals(PreviewState.SENT, (replay as DispatchResult.Blocked).state)
        assertEquals("smtp-1", box.preview(first.id)?.receipt?.providerMessageId)
        assertEquals(1, calls)

        assertNotNull(box.previewForOperation(first.operationId))
        assertEquals(2, box.previews().size) // previews are retained after dispatch
        assertEquals(PreviewState.CANCELLED, box.preview(second.id)?.state)
    }

    @Test
    fun transportFailuresAndRejectionsNeverAllowSilentResend() {
        var now = 1_000L
        val box = gateway(now = { now })
        val inbound = InboundMail(MailIdentity.Proxy(proxy), "sender@example.test", formRelay = true)
        val request = RouteRequest(MailPurpose.REPLY, listOf("sender@example.test"), inbound)

        fun readyToSend(body: String): Pair<SendPreview, SendPermit> {
            now += 100
            val preview = ready(box.createPreview(request, "Re: Status", body))
            val permit = approved(box.approve(preview.id, preview.digest, null)).permit
            return preview to permit
        }

        var calls = 0

        val (unknownPreview, unknownPermit) = readyToSend("First message")
        val uncertain = box.dispatch(unknownPermit) {
            calls++
            throw IllegalStateException("connection dropped after DATA")
        }
        assertTrue(uncertain is DispatchResult.Uncertain)
        assertEquals(PreviewState.UNCERTAIN, box.preview(unknownPreview.id)?.state)
        assertEquals(1, calls)
        val unknownRetry = box.dispatch(unknownPermit) {
            calls++
            TransportResult(DispatchStatus.ACCEPTED, "late-duplicate")
        }
        assertTrue(unknownRetry is DispatchResult.Blocked)
        assertEquals(PreviewState.UNCERTAIN, (unknownRetry as DispatchResult.Blocked).state)
        assertEquals(1, calls)

        val (failedPreview, failedPermit) = readyToSend("Second message")
        val failed = box.dispatch(failedPermit) {
            calls++
            TransportResult(DispatchStatus.REJECTED, "", "550 mailbox unavailable")
        }
        assertTrue(failed is DispatchResult.Rejected)
        assertEquals(PreviewState.FAILED, box.preview(failedPreview.id)?.state)
        assertEquals(2, calls)
        val failedRetry = box.dispatch(failedPermit) {
            calls++
            TransportResult(DispatchStatus.ACCEPTED, "must-not-send")
        }
        assertTrue(failedRetry is DispatchResult.Blocked)
        assertEquals(PreviewState.FAILED, (failedRetry as DispatchResult.Blocked).state)
        assertEquals(2, calls)

        val (timeoutPreview, timeoutPermit) = readyToSend("Third message")
        val timeout = box.dispatch(timeoutPermit) {
            calls++
            TransportResult(DispatchStatus.UNCERTAIN, "", "timeout")
        }
        assertTrue(timeout is DispatchResult.Uncertain)
        assertEquals(PreviewState.UNCERTAIN, box.preview(timeoutPreview.id)?.state)
        assertEquals(3, calls)

        // A fresh preview is required for a fresh attempt; old previews never send again.
        val (freshPreview, freshPermit) = readyToSend("Fourth message")
        assertNotEquals(failedPreview.id, freshPreview.id)
        assertTrue(
            box.dispatch(freshPermit) {
                calls++
                TransportResult(DispatchStatus.ACCEPTED, "smtp-4")
            } is DispatchResult.Sent
        )
        assertEquals(4, calls)
    }

    // ---------------------------------------------------------------------
    // AES-GCM end-to-end encryption and tamper resistance
    // ---------------------------------------------------------------------

    @Test
    fun aesGcmUsesRandomIvAndAuthenticatesDeviceRecordAndTag() {
        val key = SyncCipher.generateKey()
        assertEquals(32, key.size)
        assertThrows(IllegalArgumentException::class.java) { SyncCipher(ByteArray(16)) }
        assertThrows(IllegalArgumentException::class.java) { SyncCipher(ByteArray(31)) }

        val cipher = SyncCipher(key)
        val plaintext = "confidential briefing payload for device sync".toByteArray(Charsets.UTF_8)
        val first = cipher.seal("device-a", "brief:1", plaintext)
        val second = cipher.seal("device-a", "brief:1", plaintext)

        assertEquals(12, first.iv.size)
        assertEquals(plaintext.size + 16, first.ciphertext.size)
        assertArrayEquals(plaintext, cipher.open("device-a", "brief:1", first.iv, first.ciphertext))
        assertFalse(first.iv.contentEquals(second.iv))
        assertFalse(first.ciphertext.contentEquals(second.ciphertext))
        assertFalse(String(first.ciphertext, Charsets.ISO_8859_1).contains("confidential briefing payload"))

        val flippedCiphertext = first.ciphertext.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertThrows(SyncCryptoException::class.java) {
            cipher.open("device-a", "brief:1", first.iv, flippedCiphertext)
        }
        val flippedTag = first.ciphertext.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 1).toByte() }
        assertThrows(SyncCryptoException::class.java) {
            cipher.open("device-a", "brief:1", first.iv, flippedTag)
        }
        val flippedIv = first.iv.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertThrows(SyncCryptoException::class.java) {
            cipher.open("device-a", "brief:1", flippedIv, first.ciphertext)
        }

        // AAD binds both writer deviceId and recordId.
        assertThrows(SyncCryptoException::class.java) {
            cipher.open("device-b", "brief:1", first.iv, first.ciphertext)
        }
        assertThrows(SyncCryptoException::class.java) {
            cipher.open("device-a", "brief:2", first.iv, first.ciphertext)
        }
        assertThrows(SyncCryptoException::class.java) {
            SyncCipher(SyncCipher.generateKey()).open("device-a", "brief:1", first.iv, first.ciphertext)
        }
        assertThrows(SyncCryptoException::class.java) {
            cipher.open("device-a", "brief:1", ByteArray(8), first.ciphertext)
        }
        assertThrows(SyncCryptoException::class.java) {
            cipher.open("device-a", "brief:1", first.iv, ByteArray(4))
        }
    }

    @Test
    fun tamperedEnvelopesAreRejectedAtomicallyWithoutAdvancingState() {
        val key = SyncCipher.generateKey()
        val a = DeviceSyncEngine("device-a", key, NoopTransport, wallClock = { 1_000L })
        a.upsert(SyncKind.TASK_BOARD, "task:1", SyncPayload(title = "Plan", status = "open"))
        val envelope = a.pendingEnvelopes().single()
        val b = DeviceSyncEngine("device-b", key, NoopTransport)

        val recordSwap = envelope.copy(recordId = "task:2")
        assertThrows(SyncCryptoException::class.java) { b.importEnvelopes(listOf(recordSwap)) }
        val deviceSwap = envelope.copy(deviceId = "device-x")
        assertThrows(SyncCryptoException::class.java) { b.importEnvelopes(listOf(deviceSwap)) }
        assertThrows(SyncProtocolException::class.java) {
            b.importEnvelopes(listOf(envelope.copy(ciphertext = "%%% not base64 %%%")))
        }
        val corrupted = Base64.getDecoder().decode(envelope.ciphertext)
            .also { it[0] = (it[0].toInt() xor 0x01).toByte() }
        assertThrows(SyncCryptoException::class.java) {
            b.importEnvelopes(listOf(envelope.copy(ciphertext = Base64.getEncoder().encodeToString(corrupted))))
        }
        // Batch atomicity: one valid package plus one invalid package merges nothing.
        assertThrows(SyncCryptoException::class.java) { b.importEnvelopes(listOf(envelope, recordSwap)) }
        assertTrue(b.records().isEmpty())
        assertEquals(0L, b.logicalClock)
        assertNull(b.record("task:1"))

        // The untouched envelope still opens on the intended device.
        val report = b.importEnvelopes(listOf(envelope))
        assertEquals(1, report.applied)
        assertEquals("Plan", b.record("task:1")?.payload?.title)
        assertEquals(1L, b.logicalClock)
    }

    // ---------------------------------------------------------------------
    // Encrypted incremental cross-device sync, Lamport merge and tombstones
    // ---------------------------------------------------------------------

    @Test
    fun encryptedIncrementalSyncCarriesAllFourCollections() = runBlocking {
        val key = SyncCipher.generateKey()
        val server = InMemorySyncServer()
        val a = DeviceSyncEngine("device-a", key, server, wallClock = { 1_000L })
        val b = DeviceSyncEngine("device-b", key, server, wallClock = { 1_000L })

        val briefAttachment = SyncAttachment(
            id = "brief-doc-1",
            name = "daily-brief.pdf",
            mediaType = "application/pdf",
            redacted = true,
            digest = "a".repeat(64)
        )
        val fixtures = listOf(
            Triple(
                SyncKind.TASK_BOARD,
                "task:1",
                SyncPayload(
                    title = "Prepare quarterly-board-deck-42",
                    status = "open",
                    metadata = mapOf("dueAt" to "2026-12-21T09:00:00Z", "assignee" to "me")
                )
            ),
            Triple(
                SyncKind.FOLLOW_UP,
                "follow:1",
                SyncPayload(
                    title = "Supplier quote",
                    status = "waiting",
                    metadata = mapOf("nextCheckAt" to "1766300000000", "channel" to "mail")
                )
            ),
            Triple(
                SyncKind.CONNECTOR_META,
                "connector:mail",
                SyncPayload(
                    title = "Mail connector",
                    status = "connected",
                    metadata = mapOf(
                        "provider" to "imap",
                        "host" to "imap.example.test",
                        "capabilities" to "read,watch"
                    )
                )
            ),
            Triple(
                SyncKind.BRIEF_DIGEST,
                "brief:2026-12-20",
                SyncPayload(
                    title = "Daily brief",
                    summary = "Three tasks are open; two follow-ups await confirmation.",
                    status = "ready",
                    attachments = listOf(briefAttachment)
                )
            )
        )
        for ((kind, id, payload) in fixtures) {
            a.upsert(kind, id, payload, updatedAt = 1_000L)
        }
        assertEquals(4, a.pendingCount)
        assertEquals(4L, a.logicalClock)

        val reportA = a.sync()
        assertEquals(4, reportA.pushed)
        assertEquals(4, reportA.acknowledged)
        assertEquals(0, reportA.pending)
        assertEquals(0, a.pendingCount)
        assertTrue(b.records().isEmpty())

        val reportB = b.sync()
        assertEquals(0, reportB.pushed)
        assertEquals(4, reportB.pulled)
        assertEquals(4, reportB.applied)
        assertEquals(0, reportB.pending)
        assertEquals(4, b.records().size)
        assertEquals(SyncKind.entries.toSet(), b.records().map { it.kind }.toSet())
        for ((kind, id, payload) in fixtures) {
            val synced = requireNotNull(b.record(id))
            assertEquals(kind, synced.kind)
            assertEquals(payload, synced.payload)
            assertFalse(synced.deleted)
        }
        assertEquals(briefAttachment, b.record("brief:2026-12-20")?.payload?.attachments?.single())
        assertEquals(4L, b.logicalClock)

        // Incremental: nothing changed means nothing is uploaded or applied again.
        val idleA = a.sync()
        assertEquals(0, idleA.pushed)
        assertEquals(0, idleA.acknowledged)
        assertEquals(0, idleA.applied)
        val idleB = b.sync()
        assertEquals(0, idleB.pushed)
        assertEquals(0, idleB.applied)
        assertEquals(0, idleB.pulled)

        // The server only holds opaque AES-GCM ciphertext: no plaintext crosses the wire.
        val wire = server.stored()
        assertEquals(4, wire.size)
        for (envelope in wire) {
            val raw = String(Base64.getDecoder().decode(envelope.ciphertext), Charsets.ISO_8859_1)
            assertFalse(raw.contains("quarterly-board-deck-42"))
            assertFalse(raw.contains("imap.example.test"))
            assertFalse(raw.contains("Three tasks are open"))
            assertEquals(12, Base64.getDecoder().decode(envelope.iv).size)
        }
        assertTrue(server.pushCalls >= 1)
    }

    @Test
    fun wrongKeyCannotDecryptRemoteEnvelope() = runBlocking {
        val server = InMemorySyncServer()
        val a = DeviceSyncEngine("device-a", SyncCipher.generateKey(), server, wallClock = { 1_000L })
        a.upsert(SyncKind.BRIEF_DIGEST, "brief:1", SyncPayload(summary = "Daily summary"))
        a.sync()

        val intruder = DeviceSyncEngine("device-c", SyncCipher.generateKey(), server)
        val error = try {
            intruder.sync()
            throw AssertionError("Expected decryption failure")
        } catch (e: SyncCryptoException) {
            e
        }
        assertNotNull(error)
        assertTrue(intruder.records().isEmpty())
        assertNull(intruder.lastCursor)
        assertEquals(0L, intruder.logicalClock)
    }

    @Test
    fun concurrentEditsConvergeDeterministically() = runBlocking {
        val key = SyncCipher.generateKey()
        val server = InMemorySyncServer()
        val a = DeviceSyncEngine("device-a", key, server, wallClock = { 1_000L })
        val b = DeviceSyncEngine("device-b", key, server, wallClock = { 1_000L })

        val base = SyncPayload(title = "Draft reply", status = "open")
        a.upsert(SyncKind.TASK_BOARD, "task:shared", base, updatedAt = 1_000L)
        a.sync()
        b.sync()
        assertEquals(a.record("task:shared"), b.record("task:shared"))
        assertEquals(1L, a.logicalClock)
        assertEquals(1L, b.logicalClock)

        // Concurrent edits both start at Lamport 2 and have not seen each other.
        a.upsert(SyncKind.TASK_BOARD, "task:shared", base.copy(status = "done-by-a"), updatedAt = 2_000L)
        b.upsert(SyncKind.TASK_BOARD, "task:shared", base.copy(status = "review-by-b"), updatedAt = 3_000L)
        val aEnvelope = a.pendingEnvelopes().single()
        val bEnvelope = b.pendingEnvelopes().single()
        assertEquals(2L, a.record("task:shared")?.lamport)
        assertEquals(2L, b.record("task:shared")?.lamport)

        // Cross-import in opposite directions: higher wall time wins at equal Lamport.
        val ignoredOnB = b.importEnvelopes(listOf(aEnvelope))
        assertEquals(0, ignoredOnB.applied)
        assertEquals(1, ignoredOnB.ignored)
        val appliedOnA = a.importEnvelopes(listOf(bEnvelope))
        assertEquals(1, appliedOnA.applied)
        assertEquals(0, appliedOnA.ignored)

        assertEquals("review-by-b", a.record("task:shared")?.payload?.status)
        assertEquals("review-by-b", b.record("task:shared")?.payload?.status)
        assertEquals(a.record("task:shared"), b.record("task:shared"))
        assertEquals("device-b", a.record("task:shared")?.deviceId)
        assertEquals(3_000L, a.record("task:shared")?.updatedAt)

        // Syncing through the transport remains convergent and idempotent.
        a.sync()
        b.sync()
        a.sync()
        assertEquals(a.record("task:shared"), b.record("task:shared"))
        assertEquals("review-by-b", b.record("task:shared")?.payload?.status)
        assertEquals(0, a.pendingCount)
        assertEquals(0, b.pendingCount)
    }

    @Test
    fun equalClockTiesBreakDeterministicallyAndMergeIsIdempotent() {
        val key = SyncCipher.generateKey()
        fun envelope(device: String, summary: String): SyncEnvelope {
            val engine = DeviceSyncEngine(device, key, NoopTransport, wallClock = { 500L })
            engine.upsert(SyncKind.BRIEF_DIGEST, "brief:tie", SyncPayload(summary = summary), updatedAt = 500L)
            return engine.pendingEnvelopes().single()
        }

        val envelopeA = envelope("device-a", "summary from A")
        val envelopeB = envelope("device-b", "summary from B")
        val left = DeviceSyncEngine("reader-1", key, NoopTransport)
        val right = DeviceSyncEngine("reader-2", key, NoopTransport)

        left.importEnvelopes(listOf(envelopeA, envelopeB))
        right.importEnvelopes(listOf(envelopeB, envelopeA))

        // Same Lamport and wall time: lexicographically greater deviceId wins in any order.
        assertEquals("summary from B", left.record("brief:tie")?.payload?.summary)
        assertEquals("summary from B", right.record("brief:tie")?.payload?.summary)
        assertEquals(left.record("brief:tie"), right.record("brief:tie"))
        assertEquals("device-b", left.record("brief:tie")?.deviceId)
        assertEquals(1L, left.logicalClock)

        // Re-importing the same version is a no-op.
        val before = left.record("brief:tie")
        val report = left.importEnvelopes(listOf(envelopeB))
        assertEquals(0, report.applied)
        assertEquals(1, report.ignored)
        assertEquals(before, left.record("brief:tie"))
    }

    @Test
    fun lamportClockMakesCausalEditWinOverOlderWallClock() {
        val key = SyncCipher.generateKey()
        val a = DeviceSyncEngine("device-a", key, NoopTransport, wallClock = { 1_000L })
        val b = DeviceSyncEngine("device-b", key, NoopTransport, wallClock = { 1_000L })

        a.upsert(SyncKind.TASK_BOARD, "task:causal", SyncPayload(status = "open"), updatedAt = 1_000L)
        b.importEnvelopes(a.pendingEnvelopes())
        assertEquals(1L, b.logicalClock)

        a.upsert(SyncKind.TASK_BOARD, "task:causal", SyncPayload(status = "from-a"), updatedAt = 10_000L)
        b.importEnvelopes(a.pendingEnvelopes())
        assertEquals("from-a", b.record("task:causal")?.payload?.status)
        assertEquals(2L, b.logicalClock)

        // B has observed Lamport 2, so its next edit is causally later (Lamport 3) even with an
        // older wall-clock timestamp; it must win everywhere.
        b.upsert(SyncKind.TASK_BOARD, "task:causal", SyncPayload(status = "from-b-after-a"), updatedAt = 1L)
        assertEquals(3L, b.record("task:causal")?.lamport)

        a.importEnvelopes(b.pendingEnvelopes())
        assertEquals("from-b-after-a", a.record("task:causal")?.payload?.status)
        assertEquals(3L, a.record("task:causal")?.lamport)
        assertEquals(1L, a.record("task:causal")?.updatedAt)
        assertEquals(3L, a.logicalClock)
    }

    @Test
    fun tombstonesPropagateAndBlockStaleUpdates() = runBlocking {
        val key = SyncCipher.generateKey()
        val server = InMemorySyncServer()
        val a = DeviceSyncEngine("device-a", key, server, wallClock = { 1_000L })
        val b = DeviceSyncEngine("device-b", key, server, wallClock = { 1_000L })

        a.upsert(
            SyncKind.FOLLOW_UP,
            "follow:invoice",
            SyncPayload(title = "Invoice", status = "waiting"),
            updatedAt = 1_000L
        )
        a.sync()
        b.sync()
        assertFalse(requireNotNull(b.record("follow:invoice")).deleted)

        // Device C started from the same base record and made a stale concurrent update.
        val staleBase = requireNotNull(b.record("follow:invoice"))
        val c = DeviceSyncEngine(
            deviceId = "device-c",
            key = key,
            transport = server,
            initialClock = 1L,
            initialRecords = listOf(staleBase),
            wallClock = { 1_500L }
        )
        c.upsert(
            SyncKind.FOLLOW_UP,
            "follow:invoice",
            SyncPayload(title = "Invoice", status = "stale-update"),
            updatedAt = 1_500L
        )
        val staleEnvelope = c.pendingEnvelopes().single()

        val tombstone = a.delete("follow:invoice", updatedAt = 2_000L)
        assertTrue(tombstone.deleted)
        assertNull(tombstone.payload)
        assertEquals(2L, tombstone.lamport)
        assertEquals(SyncKind.FOLLOW_UP, tombstone.kind)
        val tombstoneEnvelope = a.pendingEnvelopes().single()

        // Both merge orders reject the older update in favor of the tombstone.
        b.importEnvelopes(listOf(staleEnvelope))
        assertEquals("stale-update", b.record("follow:invoice")?.payload?.status)
        b.importEnvelopes(listOf(tombstoneEnvelope))
        assertTrue(requireNotNull(b.record("follow:invoice")).deleted)
        assertNull(b.record("follow:invoice")?.payload)
        val lateStale = b.importEnvelopes(listOf(staleEnvelope))
        assertEquals(0, lateStale.applied)
        assertEquals(1, lateStale.ignored)
        assertTrue(requireNotNull(b.record("follow:invoice")).deleted)

        // A fresh replica pulling through the transport receives and applies the tombstone.
        a.sync()
        val d = DeviceSyncEngine("device-d", key, server, wallClock = { 5_000L })
        d.sync()
        assertTrue(requireNotNull(d.record("follow:invoice")).deleted)
        assertNull(d.record("follow:invoice")?.payload)
        assertEquals(2L, d.logicalClock)

        // A causally newer live write (Lamport 3 after observing the tombstone) may resurrect it.
        val revived = b.upsert(
            SyncKind.FOLLOW_UP,
            "follow:invoice",
            SyncPayload(title = "Invoice", status = "reopened"),
            updatedAt = 1_000L
        )
        assertEquals(3L, revived.lamport)
        d.importEnvelopes(b.pendingEnvelopes())
        assertFalse(requireNotNull(d.record("follow:invoice")).deleted)
        assertEquals("reopened", d.record("follow:invoice")?.payload?.status)
    }

    // ---------------------------------------------------------------------
    // Privacy filter: no plaintext mail bodies, credentials or private files
    // ---------------------------------------------------------------------

    private fun assertRejected(expected: PrivacyViolation, payload: SyncPayload) {
        val error = assertThrows(SyncPayloadRejectedException::class.java) {
            SyncPrivacyFilter.requireClean(payload)
        }
        assertTrue(
            "Expected $expected in ${error.findings}",
            error.findings.any { it.violation == expected }
        )
    }

    @Test
    fun privacyFilterBlocksEmailBodiesCredentialsAndUnredactedFiles() {
        // Plaintext email bodies and raw MIME / quoted headers.
        assertRejected(
            PrivacyViolation.EMAIL_BODY,
            SyncPayload(metadata = mapOf("body" to "Dear Alice, here is the full private message..."))
        )
        assertRejected(
            PrivacyViolation.EMAIL_BODY,
            SyncPayload(metadata = mapOf("rawMessage" to "arbitrary raw email"))
        )
        assertRejected(
            PrivacyViolation.EMAIL_BODY,
            SyncPayload(summary = "From: boss@example.test\nTo: me@example.test\nSubject: Confidential\n\nFull email text")
        )
        assertRejected(
            PrivacyViolation.EMAIL_BODY,
            SyncPayload(metadata = mapOf("note" to "MIME-Version: 1.0\r\nContent-Type: text/plain\r\n\r\nsecret"))
        )
        assertRejected(
            PrivacyViolation.FORBIDDEN_FIELD,
            SyncPayload(metadata = mapOf("content" to "free-form dump"))
        )

        // Private keys, passwords, authorization codes and tokens.
        assertRejected(
            PrivacyViolation.CREDENTIAL_OR_PRIVATE_KEY,
            SyncPayload(metadata = mapOf("imapPassword" to "hunter2"))
        )
        assertRejected(
            PrivacyViolation.CREDENTIAL_OR_PRIVATE_KEY,
            SyncPayload(metadata = mapOf("authorizationCode" to "ABCD-1234"))
        )
        val dashes = "-".repeat(5)
        val pemHeader = "${dashes}BEGIN " + "RSA PRIVATE KEY${dashes}"
        val pemFooter = "${dashes}END " + "RSA PRIVATE KEY${dashes}"
        assertRejected(
            PrivacyViolation.CREDENTIAL_OR_PRIVATE_KEY,
            SyncPayload(summary = "$pemHeader\nMIIEow...\n$pemFooter")
        )
        assertRejected(
            PrivacyViolation.CREDENTIAL_OR_PRIVATE_KEY,
            SyncPayload(metadata = mapOf("note" to "授权码：abcd1234"))
        )
        assertRejected(
            PrivacyViolation.CREDENTIAL_OR_PRIVATE_KEY,
            SyncPayload(metadata = mapOf("header" to ("Authorization: " + "Bearer " + "abcdefghijklmnop123456")))
        )
        assertRejected(
            PrivacyViolation.CREDENTIAL_OR_PRIVATE_KEY,
            SyncPayload(metadata = mapOf("apiKey" to ("sk-" + "proj-1234567890abcdefghijklmnop")))
        )

        // Unredacted private files, local paths and redacted attachments exposing paths.
        assertRejected(
            PrivacyViolation.UNREDACTED_PRIVATE_FILE,
            SyncPayload(attachments = listOf(SyncAttachment(id = "file-1", name = "passport.pdf", redacted = false)))
        )
        assertRejected(
            PrivacyViolation.UNREDACTED_PRIVATE_FILE,
            SyncPayload(metadata = mapOf("localPath" to ("/" + "Users" + "/me/Documents/passport.pdf")))
        )
        assertRejected(
            PrivacyViolation.UNREDACTED_PRIVATE_FILE,
            SyncPayload(metadata = mapOf("note" to ("C:\\" + "Us" + "ers\\me\\private\\tax.pdf")))
        )
        assertRejected(
            PrivacyViolation.UNREDACTED_PRIVATE_FILE,
            SyncPayload(metadata = mapOf("note" to "file:///storage/emulated/0/Download/secret.pdf"))
        )
        assertRejected(
            PrivacyViolation.UNREDACTED_PRIVATE_FILE,
            SyncPayload(attachments = listOf(SyncAttachment(id = "file-2", name = "../secret.pdf", redacted = true)))
        )

        // Normal task/follow-up/brief metadata and explicitly redacted attachments pass.
        val safe = SyncPayload(
            title = "Daily brief",
            summary = "Three tasks are open; two follow-ups await confirmation.",
            status = "ready",
            metadata = mapOf("provider" to "imap", "host" to "imap.example.test", "dueAt" to "2026-12-21"),
            attachments = listOf(
                SyncAttachment(id = "doc-1", name = "daily-brief.pdf", mediaType = "application/pdf", redacted = true, digest = "b".repeat(64))
            )
        )
        assertTrue(SyncPrivacyFilter.inspect(safe).isEmpty())
        SyncPrivacyFilter.requireClean(safe)
    }

    @Test
    fun rejectedPayloadsNeverEnterStateOutboxOrWire() {
        val server = InMemorySyncServer()
        val engine = DeviceSyncEngine("device-a", SyncCipher.generateKey(), server, wallClock = { 100L })

        val bodyError = assertThrows(SyncPayloadRejectedException::class.java) {
            engine.upsert(
                SyncKind.BRIEF_DIGEST,
                "brief:bad",
                SyncPayload(summary = "From: a@x.test\nTo: b@x.test\nSubject: leak\n\nfull private body")
            )
        }
        assertTrue(bodyError.findings.any { it.violation == PrivacyViolation.EMAIL_BODY })

        val credentialError = assertThrows(SyncPayloadRejectedException::class.java) {
            engine.upsert(
                SyncKind.CONNECTOR_META,
                "connector:bad",
                SyncPayload(metadata = mapOf("imapPassword" to "app-code-1234"))
            )
        }
        assertTrue(credentialError.findings.any { it.violation == PrivacyViolation.CREDENTIAL_OR_PRIVATE_KEY })

        val fileError = assertThrows(SyncPayloadRejectedException::class.java) {
            engine.upsert(
                SyncKind.BRIEF_DIGEST,
                "brief:file",
                SyncPayload(attachments = listOf(SyncAttachment(id = "f1", name = "private.pdf", redacted = false)))
            )
        }
        assertTrue(fileError.findings.any { it.violation == PrivacyViolation.UNREDACTED_PRIVATE_FILE })

        // Rejection happens before ticking the clock or touching the outbox or transport.
        assertEquals(0L, engine.logicalClock)
        assertEquals(0, engine.pendingCount)
        assertTrue(engine.records().isEmpty())
        assertEquals(0, server.pushCalls)

        val allowed = SyncPayload(
            title = "今日简报",
            summary = "两项待办已完成，一项等待用户确认。",
            status = "ready",
            attachments = listOf(
                SyncAttachment(id = "doc-ok", name = "summary.txt", mediaType = "text/plain", redacted = true)
            )
        )
        engine.upsert(SyncKind.BRIEF_DIGEST, "brief:ok", allowed, updatedAt = 100L)
        engine.upsert(
            SyncKind.CONNECTOR_META,
            "connector:mail",
            SyncPayload(
                title = "Mail",
                status = "connected",
                metadata = mapOf("provider" to "imap", "host" to "imap.example.test", "capabilities" to "read,watch")
            ),
            updatedAt = 100L
        )
        assertEquals(2L, engine.logicalClock)
        assertEquals(2, engine.pendingCount)

        runBlocking {
            val report = engine.sync()
            assertEquals(2, report.pushed)
            assertEquals(2, report.acknowledged)
            assertEquals(0, report.pending)
        }
        assertEquals(2, server.stored().size)
        assertFalse(engine.records().any { it.recordId == "brief:bad" || it.recordId == "connector:bad" })
    }

    @Test
    fun remoteForbiddenPayloadIsRejectedBeforeMerge() {
        val key = SyncCipher.generateKey()
        val cipher = SyncCipher(key)
        val json = Json { encodeDefaults = true }
        val malicious = SyncRecord(
            recordId = "brief:evil",
            kind = SyncKind.BRIEF_DIGEST,
            payload = SyncPayload(
                summary = "leaked",
                metadata = mapOf("body" to "plaintext email body", "password" to "hunter2")
            ),
            deleted = false,
            lamport = 9L,
            updatedAt = 100L,
            deviceId = "device-evil"
        )
        val sealed = cipher.seal(
            "device-evil",
            "brief:evil",
            json.encodeToString(malicious).toByteArray(Charsets.UTF_8)
        )
        val envelope = SyncEnvelope(
            envelopeId = "env-evil",
            deviceId = "device-evil",
            recordId = "brief:evil",
            iv = Base64.getEncoder().encodeToString(sealed.iv),
            ciphertext = Base64.getEncoder().encodeToString(sealed.ciphertext)
        )
        val engine = DeviceSyncEngine("device-a", key, NoopTransport)
        val error = assertThrows(SyncPayloadRejectedException::class.java) {
            engine.importEnvelopes(listOf(envelope))
        }
        assertTrue(error.findings.any { it.violation == PrivacyViolation.EMAIL_BODY })
        assertTrue(error.findings.any { it.violation == PrivacyViolation.CREDENTIAL_OR_PRIVATE_KEY })
        assertTrue(engine.records().isEmpty())
        assertNull(engine.record("brief:evil"))
        assertEquals(0L, engine.logicalClock)
    }

    // ---------------------------------------------------------------------
    // Pluggable self-hosted HTTPS transport
    // ---------------------------------------------------------------------

    @Test
    fun selfHostedTransportRequiresHttpsAndRejectsEmbeddedSecrets() {
        assertThrows(IllegalArgumentException::class.java) { HttpsSelfHostedSyncTransport("http://sync.example.test") }
        assertThrows(IllegalArgumentException::class.java) { HttpsSelfHostedSyncTransport("not a url") }
        assertThrows(IllegalArgumentException::class.java) { HttpsSelfHostedSyncTransport("https://" + "user" + ":" + "pass@sync.example.test") }
        assertThrows(IllegalArgumentException::class.java) { HttpsSelfHostedSyncTransport("https://sync.example.test/?token=abc") }

        val transport: SyncTransport = HttpsSelfHostedSyncTransport("https://sync.example.test/sunaro")
        assertNotNull(transport)
        assertTrue(NoopTransport is SyncTransport) // any custom transport satisfies the same pluggable contract
    }

    // ---------------------------------------------------------------------
    // Test doubles
    // ---------------------------------------------------------------------

    private object NoopTransport : SyncTransport {
        override suspend fun push(request: SyncPushRequest): SyncPushResponse =
            throw AssertionError("Unexpected push")

        override suspend fun pull(request: SyncPullRequest): SyncPullResponse =
            throw AssertionError("Unexpected pull")
    }

    private class InMemorySyncServer : SyncTransport {
        private val envelopes = LinkedHashMap<String, SyncEnvelope>()
        var pushCalls = 0
            private set

        override suspend fun push(request: SyncPushRequest): SyncPushResponse = synchronized(this) {
            pushCalls++
            if (request.schema != 1) throw SyncTransportException("Unsupported sync schema")
            val accepted = ArrayList<String>()
            for (envelope in request.envelopes) {
                envelopes.putIfAbsent(envelope.envelopeId, envelope)
                accepted += envelope.envelopeId
            }
            SyncPushResponse(acceptedEnvelopeIds = accepted)
        }

        override suspend fun pull(request: SyncPullRequest): SyncPullResponse = synchronized(this) {
            if (request.schema != 1) throw SyncTransportException("Unsupported sync schema")
            val all = envelopes.values.toList()
            val start = (request.cursor?.toIntOrNull() ?: 0).coerceIn(0, all.size)
            val page = all.drop(start).take(request.limit.coerceAtLeast(0))
            val next = start + page.size
            SyncPullResponse(envelopes = page, nextCursor = next.toString(), hasMore = next < all.size)
        }

        fun stored(): List<SyncEnvelope> = synchronized(this) { envelopes.values.toList() }
    }
}
