// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.AccessOptions
import io.sunaro.app.core.CoreSettings
import io.sunaro.app.core.DeferralPermission
import io.sunaro.app.core.agent.AgentRegistry
import io.sunaro.app.core.agent.AgentTask
import io.sunaro.app.core.agent.AgentTaskKind
import io.sunaro.app.core.agent.DshGoBridge
import io.sunaro.app.core.agent.ExternalAgentBridge
import io.sunaro.app.core.agent.HandoffClassifier
import io.sunaro.app.core.agent.HandoffResult
import io.sunaro.app.core.brain.BrainMode
import io.sunaro.app.core.brain.Mood
import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.desk.DeskSnapshot
import io.sunaro.app.core.desk.DeskStateHolder
import io.sunaro.app.core.desk.SurfacePublisher
import io.sunaro.app.core.device.DeviceState
import io.sunaro.app.core.device.MemorySchedule
import io.sunaro.app.core.device.ScheduleResult
import io.sunaro.app.core.device.requestsDeviceStatus
import io.sunaro.app.core.device.shouldDeferMemory
import io.sunaro.app.core.digest.Digest
import io.sunaro.app.core.evolution.DreamRecord
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.JsonStore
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
import io.sunaro.app.core.sync.OutboundMailTransport
import io.sunaro.app.core.sync.PersonalAccount
import io.sunaro.app.core.sync.PreviewResult
import io.sunaro.app.core.sync.PreviewState
import io.sunaro.app.core.sync.PrivacyViolation
import io.sunaro.app.core.sync.ProxyMailboxIdentity
import io.sunaro.app.core.sync.RouteRequest
import io.sunaro.app.core.sync.RouteResult
import io.sunaro.app.core.sync.RoutingRule
import io.sunaro.app.core.sync.SyncCipher
import io.sunaro.app.core.sync.SyncEnvelope
import io.sunaro.app.core.sync.SyncException
import io.sunaro.app.core.sync.SyncKind
import io.sunaro.app.core.sync.SyncPayload
import io.sunaro.app.core.sync.SyncPrivacyFilter
import io.sunaro.app.core.sync.SyncPullRequest
import io.sunaro.app.core.sync.SyncPullResponse
import io.sunaro.app.core.sync.SyncPushRequest
import io.sunaro.app.core.sync.SyncPushResponse
import io.sunaro.app.core.sync.SyncRecord
import io.sunaro.app.core.sync.SyncTransport
import io.sunaro.app.core.sync.TransportResult
import io.sunaro.app.core.sync.asMailIdentity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.Base64
import java.util.Locale
import kotlin.random.Random

private fun fuzzKey(): ByteArray = ByteArray(SyncCipher.KEY_BYTES) { i -> (i * 17 + 29).toByte() }

private fun <T> Random.pick(values: List<T>): T = values[nextInt(values.size)]

private fun assertNoViolations(violations: List<String>) {
    assertTrue(
        violations.joinToString(separator = "\n", prefix = "Fuzz invariants violated:\n"),
        violations.isEmpty()
    )
}

private class ScriptedTransport(
    var pushResponse: SyncPushResponse = SyncPushResponse(),
    var pullResponse: SyncPullResponse = SyncPullResponse(envelopes = emptyList())
) : SyncTransport {
    override suspend fun push(request: SyncPushRequest): SyncPushResponse = pushResponse
    override suspend fun pull(request: SyncPullRequest): SyncPullResponse = pullResponse
}

private class StubBridge(override val id: String) : ExternalAgentBridge {
    override val displayName: String = "stub-$id"
    override fun isInstalled(): Boolean = false
    override suspend fun handoff(task: AgentTask): HandoffResult = HandoffResult.NotInstalled(displayName)
}

class Fuzz_T03_CoreSyncAgentDevice_Test {

    @Test
    fun fuzzSyncCipherAadBindingAndEnvelopeValidation() {
        val rng = Random(0x5301)
        val key = fuzzKey()
        val cipher = SyncCipher(key)
        val failures = mutableListOf<String>()
        fun fail(message: String) {
            if (failures.size < 12) failures += message
        }

        val badKey = runCatching { SyncCipher(ByteArray(SyncCipher.KEY_BYTES - 1)) }
        if (badKey.isSuccess) fail("SyncCipher accepted a 31-byte AES key")

        val engine = DeviceSyncEngine("local-device", key, ScriptedTransport())
        engine.upsert(SyncKind.TASK_BOARD, "baseline-record", SyncPayload(summary = "baseline"), updatedAt = 1000L)
        val baselineRecords = engine.records()
        val baselineClock = engine.logicalClock

        val malformedJson = listOf(
            "[]",
            """{"recordId":"rec-0","kind":"TASK_BOARD","deleted":false,"lamport":1,"updatedAt":1,"deviceId":"dev-0","payload":null}""",
            """{"recordId":"rec-0","kind":"TASK_BOARD","deleted":false,"lamport":1,"updatedAt":1,"deviceId":"dev-0","payload":{"summary":"password=abcdef"}}"""
        )

        for (i in 0 until 250) {
            val plaintext = "sync-payload-$i-${rng.nextInt()}".toByteArray(Charsets.UTF_8)

            // An unpaired UTF-16 surrogate is replaced by UTF-8's lossy encoder. Distinct AAD
            // identifiers that collapse to the same bytes must never authenticate each other.
            val rawId = "id-$i-\uD800"
            val lossyId = String(rawId.toByteArray(Charsets.UTF_8), Charsets.UTF_8)
            if (rawId == lossyId) fail("JVM UTF-8 encoder unexpectedly preserved lone surrogate at round $i")
            val devA = if (i % 2 == 0) rawId else "dev-$i"
            val recA = if (i % 2 == 0) "rec-$i" else rawId
            val devB = if (i % 2 == 0) lossyId else "dev-$i"
            val recB = if (i % 2 == 0) "rec-$i" else lossyId

            val sealed = runCatching { cipher.seal(devA, recA, plaintext) }
            if (sealed.isFailure) {
                fail("valid AAD ids rejected in seal at round $i: ${sealed.exceptionOrNull()}")
            } else {
                val payload = sealed.getOrThrow()
                val aliased = runCatching { cipher.open(devB, recB, payload.iv, payload.ciphertext) }
                if (aliased.isSuccess && aliased.getOrThrow().contentEquals(plaintext)) {
                    fail("AAD UTF-8 collision at round $i: '$devA'/'$recA' authenticated as '$devB'/'$recB'")
                }
            }

            val envelope = if (i % 2 == 0) {
                SyncEnvelope(
                    envelopeId = "env-$i",
                    deviceId = "dev-$i",
                    recordId = "rec-$i",
                    iv = "%%%not-base64-$i",
                    ciphertext = "AAAA"
                )
            } else {
                val template = malformedJson[(i % malformedJson.size)].replace("rec-0", "rec-$i").replace("dev-0", "dev-$i")
                val sealedBad = cipher.seal("dev-$i", "rec-$i", template.toByteArray(Charsets.UTF_8))
                SyncEnvelope(
                    envelopeId = "env-$i",
                    deviceId = "dev-$i",
                    recordId = "rec-$i",
                    iv = Base64.getEncoder().encodeToString(sealedBad.iv),
                    ciphertext = Base64.getEncoder().encodeToString(sealedBad.ciphertext)
                )
            }

            // ktlint-disable max-line-length
            val imported = runCatching { engine.importEnvelopes(listOf(envelope)) }
            if (imported.isSuccess) {
                fail("malformed envelope accepted at round $i: $envelope")
            } else {
                val ex = imported.exceptionOrNull()
                if (ex !is SyncException) {
                    fail("raw non-SyncException leaked at round $i: ${ex?.javaClass?.name}: ${ex?.message}")
                }
            }
            if (engine.records() != baselineRecords || engine.logicalClock != baselineClock) {
                fail("failed atomic import mutated engine state at round $i")
            }
        }

        val invalidTokens = listOf("tok\u0000en", "tok\u0001en", "tok\u007fen")
        for ((index, token) in invalidTokens.withIndex()) {
            val built = runCatching {
                HttpsSelfHostedSyncTransport("https://sync.example.test", bearerToken = token)
            }
            if (built.isSuccess) {
                fail("HttpsSelfHostedSyncTransport accepted invalid header control token #$index: ${token.map { it.code }}")
            }
        }

        assertNoViolations(failures)
    }

    @Test
    fun fuzzSyncPrivacyFilterMalformedInputs() {
        val rng = Random(0x5302)
        val failures = mutableListOf<String>()
        fun fail(message: String) {
            if (failures.size < 12) failures += message
        }

        val baselines = listOf(
            "see ../etc/passwd",
            "open file:///tmp/secret"
        )
        for (sample in baselines) {
            val findings = SyncPrivacyFilter.inspect(SyncPayload(summary = sample))
            if (findings.none { it.violation == PrivacyViolation.UNREDACTED_PRIVATE_FILE }) {
                fail("baseline private reference was not detected: $sample")
            }
        }

        // A private path preceded by a common key/value separator is still a private path.
        val separatorBypasses = listOf(
            "href=file:///tmp/secret",
            "path=../etc/passwd"
        )
        for (sample in separatorBypasses) {
            val findings = SyncPrivacyFilter.inspect(SyncPayload(summary = sample))
            if (findings.none { it.violation == PrivacyViolation.UNREDACTED_PRIVATE_FILE }) {
                fail("SyncPrivacyFilter missed private reference after separator: $sample")
            }
        }

        val pieces = listOf(
            "", " ", "\u0000", "\n", "\r\n", "\t", "../", "..\\", "tmp/x", "file:///tmp/u",
            "file:///tmp/x", "data:image/png;base64,AAAA", "password=hunter2", "密码=hunter2",
            "PEM-MARKER-BLOCK", "<html><body>x</body></html>", "😀", "مرحبا", "\uD800",
            "\uDFFF", "\u202E", "x".repeat(400), "From: a@b.com\r\nTo: c@d.com\r\n\r\nbody",
            "authorization: header-sample-value"
        )
        val attachmentNames = listOf(
            "", "report.pdf", "../secret", "a/b", "a\\b", "bad\u0000name", "😀.png", "x".repeat(201)
        )
        val metadataKeys = listOf(
            "", "ok", "password", "api_key", "邮件正文", "localPath", "content", "bad\u0000key",
            "😀key", "\uD800key", "k".repeat(65), "normal-key"
        )

        for (i in 0 until 250) {
            fun text(): String = buildString {
                repeat(rng.nextInt(0, 5)) { append(rng.pick(pieces)) }
            }

            val title = if (i % 37 == 0) "t".repeat(SyncPrivacyFilter.MAX_TITLE + 1) else text()
            val summary = if (i % 53 == 0) "s".repeat(SyncPrivacyFilter.MAX_SUMMARY + 1) else text()
            val status = if (i % 41 == 0) "z".repeat(SyncPrivacyFilter.MAX_STATUS + 1) else text()

            val metadata = LinkedHashMap<String, String>()
            val fieldCount = if (i % 71 == 0) SyncPrivacyFilter.MAX_METADATA_FIELDS + 2 else rng.nextInt(0, 6)
            repeat(fieldCount) { idx ->
                val key = if (i % 71 == 0) "k$idx" else rng.pick(metadataKeys)
                metadata[key] = if (idx % 9 == 0) "v".repeat(SyncPrivacyFilter.MAX_METADATA_VALUE + 1) else text()
            }

            val attachmentCount = if (i % 89 == 0) SyncPrivacyFilter.MAX_ATTACHMENTS + 1 else rng.nextInt(0, 3)
            val attachments = List(attachmentCount) { idx ->
                val id = when {
                    idx % 11 == 0 -> ""
                    idx % 13 == 0 -> "i".repeat(201)
                    idx % 17 == 0 -> "bad\u0000id"
                    else -> "att-$i-$idx"
                }
                val digest = when {
                    idx % 7 == 0 -> "d".repeat(129)
                    idx % 8 == 0 -> "abc def"
                    else -> "deadbeef"
                }
                io.sunaro.app.core.sync.SyncAttachment(
                    id = id,
                    name = rng.pick(attachmentNames),
                    mediaType = if (idx % 5 == 0) "m".repeat(121) else "text/plain",
                    redacted = rng.nextInt(4) != 0,
                    digest = digest
                )
            }

            val payload = SyncPayload(
                title = title,
                summary = summary,
                status = status,
                metadata = metadata,
                attachments = attachments
            )
            val inspected = runCatching { SyncPrivacyFilter.inspect(payload) }
            if (inspected.isFailure) {
                val ex = inspected.exceptionOrNull()
                fail("inspect threw at round $i: ${ex?.javaClass?.name}: ${ex?.message}")
                continue
            }
            val findings = inspected.getOrThrow()
            val pairs = findings.map { it.violation to it.path }
            if (pairs.size != pairs.distinct().size) fail("duplicate findings at round $i: $pairs")

            fun has(violation: PrivacyViolation, path: String): Boolean =
                findings.any { it.violation == violation && it.path == path }

            if (title.length > SyncPrivacyFilter.MAX_TITLE && !has(PrivacyViolation.LIMIT_EXCEEDED, "payload.title")) {
                fail("missing title limit finding at round $i")
            }
            if (summary.length > SyncPrivacyFilter.MAX_SUMMARY && !has(PrivacyViolation.LIMIT_EXCEEDED, "payload.summary")) {
                fail("missing summary limit finding at round $i")
            }
            if (status.length > SyncPrivacyFilter.MAX_STATUS && !has(PrivacyViolation.LIMIT_EXCEEDED, "payload.status")) {
                fail("missing status limit finding at round $i")
            }
            if (metadata.size > SyncPrivacyFilter.MAX_METADATA_FIELDS &&
                !has(PrivacyViolation.LIMIT_EXCEEDED, "payload.metadata")
            ) {
                fail("missing metadata count limit finding at round $i")
            }
            if (attachments.size > SyncPrivacyFilter.MAX_ATTACHMENTS &&
                !has(PrivacyViolation.LIMIT_EXCEEDED, "payload.attachments")
            ) {
                fail("missing attachments count limit finding at round $i")
            }
            attachments.forEachIndexed { idx, attachment ->
                val base = "payload.attachments[$idx]"
                if (!attachment.redacted && !has(PrivacyViolation.UNREDACTED_PRIVATE_FILE, base)) {
                    fail("unredacted attachment not flagged at round $i attachment $idx")
                }
                if ((attachment.id.isBlank() || attachment.id.length > 200 || '\u0000' in attachment.id) &&
                    !has(PrivacyViolation.FORBIDDEN_FIELD, "$base.id")
                ) {
                    fail("invalid attachment id not flagged at round $i attachment $idx")
                }
                if ((attachment.name.any { it == '/' || it == '\\' || it == '\u0000' } || ".." in attachment.name) &&
                    !has(PrivacyViolation.UNREDACTED_PRIVATE_FILE, "$base.name")
                ) {
                    fail("path-like attachment name not flagged at round $i attachment $idx")
                }
                if ((attachment.digest.length > 128 || attachment.digest.any { it.isWhitespace() }) &&
                    !has(PrivacyViolation.LIMIT_EXCEEDED, "$base.digest")
                ) {
                    fail("invalid attachment digest not flagged at round $i attachment $idx")
                }
            }
            for ((key, _) in metadata) {
                if ((key.isBlank() || key.length > SyncPrivacyFilter.MAX_METADATA_KEY) &&
                    !has(PrivacyViolation.LIMIT_EXCEEDED, "payload.metadata[$key]")
                ) {
                    fail("invalid metadata key not flagged at round $i: $key")
                }
            }
            if (findings.isNotEmpty()) {
                val rejected = runCatching { SyncPrivacyFilter.requireClean(payload) }
                val ex = rejected.exceptionOrNull()
                if (ex !is io.sunaro.app.core.sync.SyncPayloadRejectedException) {
                    fail("requireClean did not throw SyncPayloadRejectedException at round $i: $ex")
                }
            }
        }

        assertNoViolations(failures)
    }

    @Test
    fun fuzzSyncMergeConvergenceAndProtocolResponses() = runTest {
        val rng = Random(0x5303)
        val failures = mutableListOf<String>()
        fun fail(message: String) {
            if (failures.size < 14) failures += message
        }

        // Merge order must be commutative even when payload strings contain unpaired surrogates.
        for (i in 0 until 200) {
            val token = buildString {
                repeat(rng.nextInt(3, 10)) { append(('a'.code + rng.nextInt(26)).toChar()) }
            }
            val rawSummary = "fz-$i-$token-\uD800"
            val lossySummary = String(rawSummary.toByteArray(Charsets.UTF_8), Charsets.UTF_8)
            if (rawSummary == lossySummary) fail("lossy summary unexpectedly equal at round $i")
            val lamport = 1L + rng.nextInt(0, 1000)
            val updatedAt = rng.nextLong(0L, 10_000L)
            val recordRaw = SyncRecord(
                recordId = "rec-$i",
                kind = SyncKind.TASK_BOARD,
                payload = SyncPayload(summary = rawSummary),
                deleted = false,
                lamport = lamport,
                updatedAt = updatedAt,
                deviceId = "same-device"
            )
            val recordLossy = recordRaw.copy(payload = SyncPayload(summary = lossySummary))

            val engineA = DeviceSyncEngine(
                deviceId = "local",
                key = fuzzKey(),
                transport = ScriptedTransport(),
                initialRecords = listOf(recordRaw, recordLossy)
            )
            val engineB = DeviceSyncEngine(
                deviceId = "local",
                key = fuzzKey(),
                transport = ScriptedTransport(),
                initialRecords = listOf(recordLossy, recordRaw)
            )
            val mergedA = engineA.record("rec-$i")
            val mergedB = engineB.record("rec-$i")
            if (mergedA != mergedB) {
                fail("non-commutative merge at round $i: initial order selected different records (summary code points=$rawSummary vs $lossySummary)")
            }
        }

        for (i in 0 until 200) {
            val transport = ScriptedTransport()
            val engine = DeviceSyncEngine("local-device", fuzzKey(), transport)
            engine.upsert(SyncKind.TASK_BOARD, "proto-$i", SyncPayload(summary = "ok-$i"), updatedAt = 1000L + i)
            val envelopeId = engine.pendingEnvelopes().singleOrNull()?.envelopeId
            if (envelopeId == null) {
                fail("pending envelope missing at protocol round $i")
                continue
            }
            val accepted = mutableListOf<String>()
            val rejected = mutableListOf<String>()
            if (i == 0 || rng.nextBoolean()) accepted += envelopeId
            if (i == 0 || rng.nextBoolean()) rejected += envelopeId
            if (rng.nextInt(5) == 0) accepted += "ghost-a-${rng.nextInt(100)}"
            if (rng.nextInt(5) == 0) rejected += "ghost-r-${rng.nextInt(100)}"
            transport.pushResponse = SyncPushResponse(
                acceptedEnvelopeIds = accepted,
                rejectedEnvelopeIds = rejected
            )
            val nextCursor = if (rng.nextInt(4) == 0) "cursor-$i" else null
            transport.pullResponse = SyncPullResponse(
                envelopes = emptyList(),
                nextCursor = nextCursor,
                hasMore = false
            )

            val synced = runCatching { engine.sync() }
            val report = synced.getOrNull()
            if (report == null) {
                fail("sync threw at protocol round $i: ${synced.exceptionOrNull()}")
                continue
            }
            if (report.acknowledged + report.rejected > report.pushed) {
                fail("conflicting push response double-counted round $i: accepted=$accepted rejected=$rejected report=$report")
            }
            if (report.pending != report.pushed - report.acknowledged) {
                fail("pending count mismatch round $i: report=$report")
            }
            if (report.cursor != nextCursor) {
                fail("cursor not applied at protocol round $i: expected=$nextCursor actual=${report.cursor}")
            }
        }

        assertNoViolations(failures)
    }

    @Test
    fun fuzzProxyMailboxParsingAndRouting() {
        val rng = Random(0x5304)
        val failures = mutableListOf<String>()
        fun fail(message: String) {
            if (failures.size < 14) failures += message
        }

        val proxy = AgentProxyAddress.of("agent", "proxy.example")
        val account = PersonalAccount("owner@example.com", id = "owner-1", displayName = "Owner")
        val fragments = listOf(
            "", " ", "\u0000", "\n", "\r", "\t", "@", "@@", ".", "..", "a", "Z", "😀",
            "مرحبا", "\uD800", "\uDFFF", "nim+", "proxy.example", "user@example.com",
            "a..b@example.com", "-bad@example.com", "bad-@example.com", "a@b", "@example.com",
            "a@.com", "a@example..com", "x".repeat(300)
        )
        val recipientCases = listOf(
            "dest@example.com", "DEST@Example.com", "bad@@x", "", "a@b.c",
            "\uD800@example.com", "user@sub.example.com", "a..b@example.com"
        )

        for (i in 0 until 300) {
            val raw = buildString {
                repeat(rng.nextInt(0, 4)) { append(rng.pick(fragments)) }
            }
            val candidate = when (i % 5) {
                0 -> raw
                1 -> "nim+$raw@example.com"
                2 -> "user$raw@Example.COM"
                3 -> rng.pick(fragments) + "@" + rng.pick(fragments)
                else -> raw.lowercase(Locale.ROOT) + "@example.com"
            }

            val parsedProxy = runCatching { AgentProxyAddress.parse(candidate) }
            if (parsedProxy.isFailure) {
                fail("AgentProxyAddress.parse threw at round $i: ${parsedProxy.exceptionOrNull()}")
            } else {
                val p = parsedProxy.getOrNull()
                if (p != null) {
                    if (!p.address.startsWith("nim+") || p.address != candidate.trim().lowercase(Locale.ROOT)) {
                        fail("non-canonical proxy accepted at round $i: raw=${candidate.take(80)} parsed=${p.address}")
                    }
                    if (p.alias.isEmpty() || p.domain.isEmpty() || ".." in p.alias) {
                        fail("invalid proxy parts accepted at round $i: alias=${p.alias} domain=${p.domain}")
                    }
                    val roundTrip = runCatching { AgentProxyAddress.of(p.alias, p.domain) }
                    if (roundTrip.getOrNull() != p) {
                        fail("proxy round-trip mismatch at round $i: $p -> ${roundTrip.exceptionOrNull() ?: roundTrip.getOrNull()}")
                    }
                }
            }

            val parsedPersonal = runCatching { PersonalAccount.parse(candidate) }
            if (parsedPersonal.isFailure) {
                fail("PersonalAccount.parse threw at round $i: ${parsedPersonal.exceptionOrNull()}")
            } else {
                val personal = parsedPersonal.getOrNull()
                if (personal != null) {
                    if (personal.address.substringBefore('@').startsWith("nim+")) {
                        fail("proxy-shaped address accepted as personal at round $i: ${personal.address}")
                    }
                    if (personal.id.isBlank() || personal.id.length > 128) {
                        fail("invalid personal id accepted at round $i: ${personal.id}")
                    }
                }
            }

            val proxyAsPersonal = runCatching { PersonalAccount("nim+$raw@example.com") }
            if (proxyAsPersonal.isSuccess &&
                proxyAsPersonal.getOrThrow().address.substringBefore('@').startsWith("nim+")
            ) {
                fail("PersonalAccount.invoke accepted nim+ local part at round $i")
            }

            val recipients = List(rng.nextInt(0, 4)) { rng.pick(recipientCases) }
            val purpose = MailPurpose.entries[rng.nextInt(MailPurpose.entries.size)]
            val inbound = if (purpose == MailPurpose.NEW_OUTBOUND) {
                null
            } else {
                InboundMail(
                    deliveredTo = if (rng.nextBoolean()) proxy.asMailIdentity() else account.asMailIdentity(),
                    from = "sender@example.com",
                    formRelay = rng.nextBoolean(),
                    messageId = if (rng.nextBoolean()) "msg-$i@example.com" else null
                )
            }
            val service = ProxyMailboxIdentity(listOf(proxy), listOf(account))
            val request = RouteRequest(
                purpose = purpose,
                to = recipients,
                inbound = inbound,
                requestedIdentity = if (rng.nextBoolean()) proxy.asMailIdentity() else null
            )
            val routed = runCatching { service.route(request) }
            if (routed.isFailure) {
                fail("route threw at round $i: ${routed.exceptionOrNull()}")
            } else {
                val result = routed.getOrThrow()
                if (result is RouteResult.Routed) {
                    if (purpose == MailPurpose.NEW_OUTBOUND && result.decision.identity is MailIdentity.Proxy) {
                        fail("new outbound routed from proxy at round $i: ${result.decision}")
                    }
                    if (result.decision.consentRequired != result.decision.identitySwitched) {
                        fail("consent/switch flags diverged at round $i: ${result.decision}")
                    }
                }
            }
        }

        val newReq = RouteRequest(
            purpose = MailPurpose.NEW_OUTBOUND,
            to = listOf("user@example.com"),
            requestedIdentity = account.asMailIdentity()
        )
        val proxyOutbound = ProxyMailboxIdentity(listOf(proxy), listOf(account)).route(
            newReq.copy(requestedIdentity = proxy.asMailIdentity())
        )
        if (proxyOutbound !is RouteResult.Denied ||
            proxyOutbound.code != io.sunaro.app.core.sync.DenialCode.PROXY_OUTBOUND_FORBIDDEN
        ) {
            fail("proxy was allowed to originate new outbound mail: $proxyOutbound")
        }

        val baselineRule = RoutingRule(id = "baseline", recipientDomain = "@Example.com", denyReason = "blocked")
        if (!baselineRule.matches(newReq, null)) fail("baseline recipientDomain rule did not match example.com")

        val whitespaceDomains = listOf(
            "example.com ", " example.com", "@Example.com ", "@ example.com", "example.com\t", "example.com\n"
        )
        for ((index, rawDomain) in whitespaceDomains.withIndex()) {
            val built = runCatching {
                RoutingRule(id = "ws-$index", recipientDomain = rawDomain, denyReason = "blocked")
            }
            val rule = built.getOrNull()
            if (rule == null) {
                fail("recipientDomain='$rawDomain' unexpectedly rejected: ${built.exceptionOrNull()}")
            } else if (!rule.matches(newReq, null)) {
                fail("RoutingRule accepted recipientDomain='$rawDomain' but matches() returned false for user@example.com")
            }
        }

        val denyService = ProxyMailboxIdentity(
            proxies = listOf(proxy),
            accounts = listOf(account),
            routingRules = listOf(RoutingRule(id = "deny-ws", recipientDomain = "@Example.com ", denyReason = "blocked"))
        )
        val denyResult = denyService.route(newReq)
        if (denyResult !is RouteResult.Denied ||
            denyResult.code != io.sunaro.app.core.sync.DenialCode.RULE_DENIED
        ) {
            fail("whitespace recipientDomain deny rule was silently ignored: $denyResult")
        }

        assertNoViolations(failures)
    }

    @Test
    fun fuzzProxyMailboxStateMachine() {
        val rng = Random(0x5305)
        val failures = mutableListOf<String>()
        fun fail(message: String) {
            if (failures.size < 14) failures += message
        }

        val proxy = AgentProxyAddress.of("agent", "proxy.example")
        val account = PersonalAccount("owner@example.com", id = "owner-1", displayName = "Owner")
        val subjects = listOf(
            "", "hello", "subj\u0000ect", "line1\nline2", "line1\rline2", "😀 RTL مرحبا",
            "\uD800", "x".repeat(999), "x".repeat(998)
        )
        val bodies = listOf("body", "  body \n", "😀", "\u0000body", "x".repeat(2000))
        var fakeClock = 10_000L

        for (i in 0 until 250) {
            val service = ProxyMailboxIdentity(
                proxies = listOf(proxy),
                accounts = listOf(account),
                routingRules = listOf(
                    RoutingRule(
                        id = "switch-${i % 5}",
                        priority = i % 5,
                        purpose = MailPurpose.REPLY,
                        preferredIdentity = account.asMailIdentity()
                    )
                ),
                clock = { fakeClock++ }
            )
            val purpose = MailPurpose.entries[rng.nextInt(MailPurpose.entries.size)]
            val inbound = if (purpose == MailPurpose.NEW_OUTBOUND) {
                null
            } else {
                InboundMail(
                    deliveredTo = proxy.asMailIdentity(),
                    from = "sender@example.com",
                    formRelay = rng.nextBoolean(),
                    messageId = "msg-$i@example.com"
                )
            }
            val request = RouteRequest(purpose, listOf("dest-$i@example.com"), inbound = inbound)
            val subject = rng.pick(subjects)
            val body = rng.pick(bodies)
            val previewOutcome = runCatching { service.createPreview(request, subject, body) }
            if (previewOutcome.isFailure) {
                fail("createPreview threw at round $i: ${previewOutcome.exceptionOrNull()}")
                continue
            }
            val previewResult = previewOutcome.getOrThrow()
            val invalidInput = subject.length > 998 || '\r' in subject || '\n' in subject ||
                body.isBlank() || body.length > 2_000_000
            if (invalidInput) {
                if (previewResult !is PreviewResult.Denied) {
                    fail("malformed subject/body accepted at round $i: subjectLen=${subject.length} bodyBlank=${body.isBlank()}")
                }
                continue
            }
            val ready = previewResult as? PreviewResult.Ready
            if (ready == null) {
                fail("valid preview request denied at round $i: $previewResult")
                continue
            }
            val preview = ready.preview
            if (preview.consentRequired != preview.identitySwitched) {
                fail("preview consent/switch mismatch at round $i")
            }
            if (preview.consentRequired != (purpose == MailPurpose.REPLY)) {
                fail("unexpected consent requirement at round $i purpose=$purpose consent=${preview.consentRequired}")
            }

            if (rng.nextBoolean()) {
                val wrong = service.approve(preview.id, "0".repeat(64))
                if (wrong !is ApprovalResult.Rejected || wrong.code != ApprovalDenial.DIGEST_MISMATCH) {
                    fail("wrong digest approval was not rejected at round $i: $wrong")
                }
            }

            val consent = if (preview.consentRequired) {
                val origin = preview.origin
                if (origin == null) {
                    fail("switched preview without origin at round $i")
                    continue
                }
                IdentitySwitchConsent(
                    previewId = preview.id,
                    previewDigest = preview.digest,
                    from = origin,
                    to = preview.identity,
                    confirmedAt = preview.createdAt,
                    explicitUserApproval = true
                )
            } else {
                null
            }

            if (preview.consentRequired && rng.nextBoolean()) {
                val missing = service.approve(preview.id, preview.digest, consent = null)
                if (missing !is ApprovalResult.Rejected || missing.code != ApprovalDenial.CONSENT_REQUIRED) {
                    fail("missing consent was not rejected at round $i: $missing")
                }
            }
            if (!preview.consentRequired && rng.nextBoolean()) {
                val unexpected = IdentitySwitchConsent(
                    previewId = preview.id,
                    previewDigest = preview.digest,
                    from = preview.origin ?: account.asMailIdentity(),
                    to = preview.identity,
                    confirmedAt = preview.createdAt
                )
                val result = service.approve(preview.id, preview.digest, consent = unexpected)
                if (result !is ApprovalResult.Rejected || result.code != ApprovalDenial.CONSENT_MISMATCH) {
                    fail("unexpected consent was not rejected at round $i: $result")
                }
            }

            if (rng.nextInt(5) == 0) {
                if (!service.cancel(preview.id)) fail("cancel of PREVIEW failed at round $i")
                val afterCancel = service.approve(preview.id, preview.digest, consent)
                if (afterCancel !is ApprovalResult.Rejected ||
                    afterCancel.code != ApprovalDenial.NOT_AWAITING_APPROVAL
                ) {
                    fail("cancelled preview approved at round $i: $afterCancel")
                }
                continue
            }

            val approvedOutcome = service.approve(preview.id, preview.digest, consent)
            val approved = approvedOutcome as? ApprovalResult.Approved
            if (approved == null) {
                fail("valid approval failed at round $i consentRequired=${preview.consentRequired}: $approvedOutcome")
                continue
            }
            val secondApprove = service.approve(preview.id, preview.digest, consent)
            if (secondApprove !is ApprovalResult.Rejected ||
                secondApprove.code != ApprovalDenial.NOT_AWAITING_APPROVAL
            ) {
                fail("double approve accepted at round $i: $secondApprove")
            }

            if (rng.nextInt(6) == 0) {
                if (!service.cancel(preview.id)) fail("cancel of APPROVED failed at round $i")
                var cancelledSends = 0
                val blocked = service.dispatch(approved.permit) { cancelledSends++; TransportResult(DispatchStatus.ACCEPTED) }
                if (blocked !is DispatchResult.Blocked || cancelledSends != 0) {
                    fail("cancelled preview dispatched at round $i: $blocked sends=$cancelledSends")
                }
                continue
            }

            val forged = approved.permit.copy(approvalToken = "forged-$i")
            var sends = 0
            val denied = service.dispatch(forged) { sends++; TransportResult(DispatchStatus.ACCEPTED) }
            if (denied !is DispatchResult.Denied || denied.code != DispatchDenial.INVALID_PERMIT || sends != 0) {
                fail("forged permit was not rejected at round $i: $denied sends=$sends")
            }

            val status = DispatchStatus.entries[rng.nextInt(DispatchStatus.entries.size)]
            val outcome = service.dispatch(approved.permit) {
                sends++
                TransportResult(status = status, providerMessageId = "pid-$i", detail = "detail")
            }
            if (sends != 1) fail("transport send count=$sends at round $i")
            val expectedState = when (status) {
                DispatchStatus.ACCEPTED -> PreviewState.SENT
                DispatchStatus.REJECTED -> PreviewState.FAILED
                DispatchStatus.UNCERTAIN -> PreviewState.UNCERTAIN
            }
            val finalState = service.preview(preview.id)?.state
            if (finalState != expectedState) {
                fail("dispatch final state=$finalState expected=$expectedState at round $i")
            }
            val outcomeMatches = when (status) {
                DispatchStatus.ACCEPTED -> outcome is DispatchResult.Sent
                DispatchStatus.REJECTED -> outcome is DispatchResult.Rejected
                DispatchStatus.UNCERTAIN -> outcome is DispatchResult.Uncertain
            }
            if (!outcomeMatches) fail("dispatch result mismatch at round $i: status=$status outcome=$outcome")

            val sendsBeforeRetry = sends
            val retried = service.dispatch(approved.permit) { sends++; TransportResult(DispatchStatus.ACCEPTED) }
            if (retried !is DispatchResult.Blocked || sends != sendsBeforeRetry) {
                fail("repeated dispatch transmitted again at round $i: $retried sends=$sends")
            }
        }

        val fresh = ProxyMailboxIdentity(listOf(proxy), listOf(account))
        val newRequest = RouteRequest(MailPurpose.NEW_OUTBOUND, listOf("dest@example.com"))
        val hugeBody = "x".repeat(2_000_001)
        val huge = fresh.createPreview(newRequest, "ok", hugeBody)
        if (huge !is PreviewResult.Denied) fail("body over MAX_PREVIEW_BODY_LENGTH was accepted")
        val blank = fresh.createPreview(newRequest, "ok", " \n\t ")
        if (blank !is PreviewResult.Denied) fail("blank body was accepted")
        val ready = fresh.createPreview(newRequest, "subject", "body-ok") as? PreviewResult.Ready
        if (ready == null) {
            fail("fresh valid preview was denied")
        } else {
            val approved = fresh.approve(ready.preview.id, ready.preview.digest) as? ApprovalResult.Approved
            if (approved == null) {
                fail("fresh valid approval failed: $approved")
            } else {
                val escaped = runCatching {
                    fresh.dispatch(approved.permit) { throw NotImplementedError("fuzz transport error") }
                }
                val state = fresh.preview(ready.preview.id)?.state
                if (state == PreviewState.SENDING) {
                    fail("transport threw NotImplementedError (Error) and left preview in non-terminal SENDING instead of UNCERTAIN")
                }
                if (escaped.isSuccess) fail("transport Error was reported as successful dispatch")
            }
        }

        assertNoViolations(failures)
    }

    @Test
    fun staticAuditMarker() {
        assertTrue("DSH-GO repository must use HTTPS", DshGoBridge.GITHUB_URL.startsWith("https://github.com/"))
        assertTrue("GITHUB_URL must not contain whitespace", DshGoBridge.GITHUB_URL.none { it.isWhitespace() })
        assertTrue("ACTION_DSH_HANDOFF namespace", DshGoBridge.ACTION_DSH_HANDOFF == "io.dshgo.action.AGENT_HANDOFF")
        assertTrue("EXTRA_AGENT_TASK namespace", DshGoBridge.EXTRA_AGENT_TASK == "io.sunaro.extra.AGENT_TASK")
        assertTrue("EXTRA_TASK_KIND namespace", DshGoBridge.EXTRA_TASK_KIND == "io.sunaro.extra.TASK_KIND")
        assertTrue("EXTRA_SOURCE_PACKAGE namespace", DshGoBridge.EXTRA_SOURCE_PACKAGE == "io.sunaro.extra.SOURCE_PACKAGE")
        assertTrue("known packages must not be empty", DshGoBridge.KNOWN_PACKAGES.isNotEmpty())
        assertTrue(
            "known packages must be unique",
            DshGoBridge.KNOWN_PACKAGES.size == DshGoBridge.KNOWN_PACKAGES.distinct().size
        )
        assertTrue(
            "known packages must be valid non-blank literals",
            DshGoBridge.KNOWN_PACKAGES.all { pkg ->
                pkg.isNotBlank() && '\u0000' !in pkg && pkg.none { it.isWhitespace() }
            }
        )
    }

    @Test
    fun fuzzExternalAgentDeviceStateAndStatus() {
        val rng = Random(0x5307)
        val failures = mutableListOf<String>()
        fun fail(message: String) {
            if (failures.size < 14) failures += message
        }

        val fragments = listOf(
            "", " ", "\u0000", "\n", "\r\n", "\t", "ssh", "SSH", "bash", "adb", "docker",
            "Docker", "k8s", "python", "Python", "gradle", "代码", "终端", "服务器", "部署",
            "编译", "脚本", "服务器ssh", "😀", "مرحبا", "\uD800", "\uDFFF", "x".repeat(200)
        )
        val createdAtCases = listOf(0L, 1L, -1L, Long.MIN_VALUE, Long.MAX_VALUE, System.currentTimeMillis())
        val intCases = listOf<Int?>(null, Int.MIN_VALUE, -1, 0, 1, 2, 3, 6, 20, 21, 100, Int.MAX_VALUE)
        val boolCases = listOf<Boolean?>(null, true, false)
        val longCases = listOf<Long?>(
            null, Long.MIN_VALUE, -1L, 0L, 1L, 1024L * 1024 * 1024 - 1,
            1024L * 1024 * 1024, Long.MAX_VALUE
        )
        val registry = AgentRegistry()

        for (i in 0 until 400) {
            val input = buildString {
                repeat(rng.nextInt(0, 5)) { append(rng.pick(fragments)) }
            }
            val classified = runCatching { HandoffClassifier.classify(input) }
            if (classified.isFailure) {
                fail("HandoffClassifier threw at round $i: ${classified.exceptionOrNull()}")
            }
            if (i % 10 == 0 && HandoffClassifier.classify("ssh docker python") != AgentTaskKind.TERMINAL) {
                fail("HandoffClassifier priority did not prefer TERMINAL at round $i")
            }

            val task = AgentTask(
                kind = AgentTaskKind.entries[rng.nextInt(AgentTaskKind.entries.size)],
                prompt = input,
                createdAt = rng.pick(createdAtCases)
            )
            val encoded = runCatching { CoreJson.encodeToString(AgentTask.serializer(), task) }
            if (encoded.isFailure) {
                fail("AgentTask encode threw at round $i: ${encoded.exceptionOrNull()}")
            } else {
                val decoded = runCatching {
                    CoreJson.decodeFromString(AgentTask.serializer(), encoded.getOrThrow())
                }
                if (decoded.getOrNull() != task) {
                    fail("AgentTask round-trip mismatch at round $i: ${decoded.exceptionOrNull() ?: decoded.getOrNull()}")
                }
            }

            val bridgeId = if (i % 7 == 0) {
                ""
            } else {
                "bridge-${i % 13}-" + rng.pick(listOf("", "😀", "\uD800", " id"))
            }
            registry.register(StubBridge(bridgeId))
            if (registry.get(bridgeId) !is StubBridge) fail("AgentRegistry lost bridge '$bridgeId' at round $i")

            val state = DeviceState(
                percent = rng.pick(intCases),
                plugged = rng.pick(boolCases),
                saver = rng.pick(boolCases),
                thermal = rng.pick(intCases),
                memoryPressure = rng.pick(boolCases),
                availableMemory = rng.pick(longCases),
                storageFree = rng.pick(longCases)
            )
            val reasonsOutcome = runCatching { state.reasons }
            val adviceOutcome = runCatching { state.advice }
            if (reasonsOutcome.isFailure || adviceOutcome.isFailure) {
                fail("DeviceState reasons/advice threw at round $i: ${reasonsOutcome.exceptionOrNull() ?: adviceOutcome.exceptionOrNull()}")
            } else {
                val reasons = reasonsOutcome.getOrThrow()
                val advice = adviceOutcome.getOrThrow()
                val defaultAdvice = "已读取的指标中没有发现需要暂缓的情况。"
                if (reasons.isEmpty() && advice != defaultAdvice) {
                    fail("DeviceState empty reasons returned non-default advice at round $i: $advice")
                }
                if (reasons.isNotEmpty() && advice == defaultAdvice) {
                    fail("DeviceState non-empty reasons returned default advice at round $i: $reasons")
                }
                if (reasons.size != reasons.distinct().size) {
                    fail("DeviceState duplicate reasons at round $i: $reasons")
                }
            }

            var sampleCalls = 0
            val deniedPermission = if (rng.nextBoolean()) DeferralPermission.DECLINED else DeferralPermission.UNDECIDED
            val deniedResult = shouldDeferMemory(deniedPermission) { sampleCalls++; state }
            if (deniedResult || sampleCalls != 0) {
                fail("non-allowed deferral returned=$deniedResult sampleCalls=$sampleCalls at round $i")
            }
            sampleCalls = 0
            val allowedResult = shouldDeferMemory(DeferralPermission.ALLOWED) { sampleCalls++; state }
            val expectedDefer = state.reasons.isNotEmpty()
            if (allowedResult != expectedDefer || sampleCalls != 1) {
                fail("allowed deferral result=$allowedResult expected=$expectedDefer sampleCalls=$sampleCalls at round $i")
            }

            val statusInput = when (i % 4) {
                0 -> rng.pick(
                    listOf(
                        "手机状态", "请看看我的设备现在状态怎么样？", "帮我检查一下手机还剩多少电!!",
                        "设备发热吗", "查看本机存储空间", "我的手机内存。"
                    )
                )
                1 -> " " + rng.pick(listOf("设备状态", "手机电量?", "检查设备")) + " "
                2 -> input
                else -> "设备状态" + rng.pick(fragments)
            }
            val statusOutcome = runCatching { requestsDeviceStatus(statusInput) }
            if (statusOutcome.isFailure) {
                fail("requestsDeviceStatus threw at round $i for length=${statusInput.length}: ${statusOutcome.exceptionOrNull()}")
            }
        }

        val allIds = registry.all().map { it.id }
        if (allIds != allIds.sorted()) fail("AgentRegistry.all() is not sorted by id: $allIds")
        if (registry.primary() == null) fail("AgentRegistry.primary() returned null after registrations")

        if (!requestsDeviceStatus("手机状态")) fail("baseline status query '手机状态' was not recognized")
        if (requestsDeviceStatus("手机状态" + "x".repeat(10))) fail("junk suffix accepted as a status query")
        val longStatus = runCatching { requestsDeviceStatus("手".repeat(100_000) + "机") }
        if (longStatus.isFailure) fail("requestsDeviceStatus threw on long malformed input: ${longStatus.exceptionOrNull()}")

        // HandoffClassifier.classify uses default-locale lowercase(); under Turkish locale "I" folds to dotless "ı",
        // so ASCII keywords such as KOTLIN/LINUX must still be recognized identically across locales.
        val previousLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            if (HandoffClassifier.classify("KOTLIN") != AgentTaskKind.CODE) {
                fail("HandoffClassifier.classify is locale-dependent: KOTLIN under tr-TR was not classified as CODE")
            }
            if (HandoffClassifier.classify("LINUX") != AgentTaskKind.TERMINAL) {
                fail("HandoffClassifier.classify is locale-dependent: LINUX under tr-TR was not classified as TERMINAL")
            }
        } finally {
            Locale.setDefault(previousLocale)
        }

        assertNoViolations(failures)
    }

    @Test
    fun fuzzMemoryScheduleAndDeskState() {
        val rng = Random(0x5308)
        val failures = mutableListOf<String>()
        fun fail(message: String) {
            if (failures.size < 14) failures += message
        }

        val tempCases = listOf(
            0.0, -1.0, 25.5, 100.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
            Double.MAX_VALUE, -Double.MAX_VALUE, Double.MIN_VALUE
        )
        val levelCases = listOf(
            0.0, 1.0, 50.0, 100.0, -1.0, 101.0, 250.0, Double.NaN,
            Double.POSITIVE_INFINITY, Double.MAX_VALUE, -Double.MAX_VALUE
        )
        val chargingCases = listOf(0.0, 0.4, 0.5, 0.6, 1.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)
        val textPieces = listOf("", " ", "\u0000", "\n", "\r\n", "\t", "😀", "مرحبا", "\uD800", "x".repeat(300))
        val longCases = listOf<Long?>(
            null, Long.MIN_VALUE, -1L, 0L, 1024L * 1024 * 1024 - 1,
            1024L * 1024 * 1024, Long.MAX_VALUE
        )
        val tempDir = Files.createTempDirectory("sunaro-fuzz-t03-").toFile()

        try {
            val store = JsonStore(tempDir)
            val published = mutableListOf<DeskSnapshot>()
            val holder = DeskStateHolder(
                store,
                listOf(object : SurfacePublisher {
                    override suspend fun publish(snapshot: DeskSnapshot) {
                        published += snapshot
                    }
                })
            )

            runTest {
                for (i in 0 until 200) {
                    if (i % 2 == 0) {
                        val temp = rng.pick(tempCases)
                        val level = rng.pick(levelCases)
                        val charging = rng.pick(chargingCases)
                        val signals = if (i % 10 == 8) {
                            emptyMap()
                        } else {
                            mapOf(
                                Topics.HW_BATTERY to Signal(
                                    topic = Topics.HW_BATTERY,
                                    values = mapOf("level" to level, "tempC" to temp, "charging" to charging)
                                )
                            )
                        }
                        val digest = Digest(
                            headline = rng.pick(textPieces) + rng.pick(textPieces),
                            bullets = List(rng.nextInt(0, 6)) { rng.pick(textPieces) + rng.pick(textPieces) },
                            itemCount = rng.nextInt(),
                            generatedAt = rng.pick(listOf(Long.MIN_VALUE, -1L, 0L, Long.MAX_VALUE)),
                            mode = rng.pick(listOf("LOCAL", "CLOUD", "\u0000", "😀"))
                        )
                        val reflexCount = rng.pick(listOf(Int.MIN_VALUE, -1, 0, 1, Int.MAX_VALUE))
                        val mood = Mood.entries[rng.nextInt(Mood.entries.size)]
                        val brainMode = BrainMode.entries[rng.nextInt(BrainMode.entries.size)]
                        val outcome = runCatching {
                            holder.publishCurrent(signals, mood, brainMode, digest, reflexCount)
                        }
                        if (outcome.isFailure) {
                            fail("DeskStateHolder.publishCurrent threw at round $i: ${outcome.exceptionOrNull()}")
                            continue
                        }
                        val snapshot = holder.snapshot.value
                        if (!snapshot.tempC.isFinite()) {
                            fail("non-finite tempC=${snapshot.tempC} published at round $i (input temp=$temp)")
                        }
                        if (snapshot.batteryPct !in -1..100) {
                            fail("batteryPct=${snapshot.batteryPct} outside -1..100 at round $i (input level=$level)")
                        }
                        if (snapshot.digestHeadline != digest.headline) {
                            fail("digestHeadline mismatch at round $i")
                        }
                        val expectedBullets = digest.bullets.take(3)
                        if (snapshot.digestBullets != expectedBullets) {
                            fail("digestBullets mismatch at round $i")
                        }
                        val persistedOutcome = runCatching { store.read("desk_snapshot", DeskSnapshot.serializer()) }
                        if (persistedOutcome.isFailure) {
                            fail("store.read threw at round $i: ${persistedOutcome.exceptionOrNull()}")
                        } else {
                            val persisted = persistedOutcome.getOrNull()
                            if (persisted == null) {
                                fail("DeskSnapshot was not persisted for temp=$temp level=$level at round $i")
                            } else if (persisted != snapshot) {
                                fail("persisted DeskSnapshot diverged from memory at round $i (temp=$temp level=$level): storedTemp=${persisted.tempC} memTemp=${snapshot.tempC}")
                            }
                        }
                        if (published.isEmpty() || published.last() != snapshot) {
                            fail("SurfacePublisher did not receive the latest snapshot at round $i")
                        }
                    } else {
                        val dreaming = rng.nextInt(5) != 0
                        val useMemory = rng.nextBoolean()
                        val sharedPages = if (rng.nextBoolean()) setOf("MAIN") else emptySet()
                        val permission = DeferralPermission.entries[rng.nextInt(DeferralPermission.entries.size)]
                        val settings = CoreSettings(
                            dreamingEnabled = dreaming,
                            memoryDeferral = permission,
                            access = AccessOptions(useMemory = useMemory, sharedPages = sharedPages)
                        )
                        val state = DeviceState(
                            percent = rng.pick(listOf<Int?>(null, 5, 20, 21, 100)),
                            plugged = rng.pick(listOf<Boolean?>(null, true, false)),
                            saver = rng.pick(listOf<Boolean?>(null, true, false)),
                            thermal = rng.pick(listOf<Int?>(null, 0, 2, 3, 6, Int.MAX_VALUE)),
                            memoryPressure = rng.pick(listOf<Boolean?>(null, true, false)),
                            storageFree = rng.pick(longCases)
                        )
                        var sampleCalls = 0
                        var dreamCalls = 0
                        val failDream = rng.nextInt(4) == 0
                        val dreamMode = rng.pick(listOf("DEEP", "SKIPPED", "CLOUD", "LOCAL", "\u0000"))
                        val periodic = rng.nextBoolean()
                        val attempt = rng.pick(
                            listOf(0, 1, 2, 3, Int.MIN_VALUE, -1, Int.MAX_VALUE, rng.nextInt(-5, 10))
                        )
                        val schedule = MemorySchedule(
                            store = store,
                            settings = { settings },
                            sample = { sampleCalls++; state },
                            dream = { mode ->
                                dreamCalls++
                                if (failDream) {
                                    Result.failure(IllegalStateException("fuzz dream $mode"))
                                } else {
                                    Result.success(DreamRecord(mode = dreamMode, summary = "dream-$i"))
                                }
                            }
                        )
                        val historyBefore = schedule.entries.value
                        val runOutcome = runCatching { schedule.run(periodic, attempt) }
                        if (runOutcome.isFailure) {
                            fail("MemorySchedule.run threw at round $i: ${runOutcome.exceptionOrNull()}")
                            continue
                        }
                        val result = runOutcome.getOrThrow()
                        val enabled = dreaming && useMemory && sharedPages.isNotEmpty()
                        when {
                            !enabled -> {
                                if (result != ScheduleResult.DISABLED) {
                                    fail("disabled schedule returned $result at round $i")
                                }
                                if (sampleCalls != 0 || dreamCalls != 0) {
                                    fail("disabled schedule sampled=$sampleCalls dreamCalls=$dreamCalls at round $i")
                                }
                                if (schedule.entries.value != historyBefore) {
                                    fail("disabled schedule mutated history at round $i")
                                }
                            }
                            permission != DeferralPermission.ALLOWED -> {
                                if (sampleCalls != 0) {
                                    fail("non-allowed schedule sampled device state at round $i")
                                }
                                if (dreamCalls != 1) {
                                    fail("enabled schedule dreamCalls=$dreamCalls at round $i")
                                }
                                val expected = if (failDream) ScheduleResult.FAILED else ScheduleResult.COMPLETED
                                if (result != expected) {
                                    fail("schedule result=$result expected=$expected at round $i")
                                }
                                if (schedule.entries.value != historyBefore) {
                                    fail("non-allowed schedule recorded an audit entry at round $i")
                                }
                            }
                            else -> {
                                if (sampleCalls != 1) {
                                    fail("allowed schedule sampleCalls=$sampleCalls at round $i")
                                }
                                val reasons = state.reasons
                                if (reasons.isNotEmpty()) {
                                    if (result != ScheduleResult.DEFERRED) {
                                        fail("deferring state returned $result at round $i")
                                    }
                                    if (dreamCalls != 0) {
                                        fail("deferred schedule still ran dream at round $i")
                                    }
                                    val latest = schedule.entries.value.firstOrNull()
                                    if (latest == null || !latest.outcome.startsWith("暂缓 · ") ||
                                        latest.reason != reasons.joinToString("、")
                                    ) {
                                        fail("deferred audit entry malformed at round $i: $latest")
                                    }
                                } else {
                                    val expected = if (failDream) ScheduleResult.FAILED else ScheduleResult.COMPLETED
                                    if (result != expected) {
                                        fail("schedule result=$result expected=$expected at round $i")
                                    }
                                    if (dreamCalls != 1) {
                                        fail("schedule dreamCalls=$dreamCalls at round $i")
                                    }
                                    val latest = schedule.entries.value.firstOrNull()
                                    if (latest == null || latest.trigger.isBlank() || latest.outcome.isBlank()) {
                                        fail("completion audit entry missing at round $i")
                                    }
                                }
                                if (schedule.entries.value.size > 12) {
                                    fail("schedule history exceeded 12 entries at round $i")
                                }
                            }
                        }
                        if (i % 20 == 1) {
                            val cleared = schedule.clear()
                            if (!cleared || schedule.entries.value.isNotEmpty() || schedule.writeFailed.value) {
                                fail("MemorySchedule.clear failed at round $i: cleared=$cleared entries=${schedule.entries.value}")
                            }
                        }
                    }
                }

                // Explicit lone-surrogate persistence probe after the fuzz loop.
                val cleanSignal = mapOf(
                    Topics.HW_BATTERY to Signal(
                        topic = Topics.HW_BATTERY,
                        values = mapOf("level" to 50.0, "tempC" to 25.0, "charging" to 1.0)
                    )
                )
                val surrogateHeadline = "head\uD800line"
                holder.publishCurrent(
                    signals = cleanSignal,
                    mood = Mood.CALM,
                    brainMode = BrainMode.MIMIC,
                    digest = Digest(headline = surrogateHeadline, bullets = emptyList(), itemCount = 1),
                    reflexCount = 0
                )
                val storedSurrogate = store.read("desk_snapshot", DeskSnapshot.serializer())
                if (storedSurrogate?.digestHeadline != surrogateHeadline) {
                    fail("lone surrogate in digestHeadline was corrupted on persistence: stored='${storedSurrogate?.digestHeadline}'")
                }
            }
        } finally {
            tempDir.deleteRecursively()
        }

        assertNoViolations(failures)
    }
}
