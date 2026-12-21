// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors.remote

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale

/**
 * Android-side client for the Sunaro remote-PC bridge protocol.
 *
 * Security model:
 *  - Pairing uses a one-time, short-lived, rate-limited code and binds the session secret to both
 *    the PC host fingerprint and the Android device fingerprint. Only HTTPS endpoints are accepted.
 *  - Every outbound or inbound wire request is HMAC-SHA256 signed over method, path, session, host,
 *    device, timestamp, nonce, approval id and body hash. Stale/future requests outside ±60s and
 *    replayed nonces are rejected before any action is authorized.
 *  - [RemoteAction.STATUS], [RemoteAction.LIST_DIRECTORY] and [RemoteAction.READ_FILE_SNIPPET] are
 *    READ_ONLY. Every other action requires a live [RemoteApprovalToken] explicitly created by the
 *    user via [approve]; the token is bound to the target host fingerprint, session, device and
 *    exact action digest, is single-use, and expires quickly.
 *  - Changing the host identity on reconnect revokes the pairing immediately and destroys all
 *    approvals and nonce state. Revocation erases the session secret and blocks all operations
 *    until a fresh pairing completes.
 *  - The audit log is redacted: it records only timestamps, action classes, host ids, outcomes and
 *    fixed reason codes. Arguments, file contents, clipboard text, codes, tokens, signatures and
 *    secrets are never written to it.
 */
class RemotePcBridge(
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
    private val pairingTtlMs: Long = RemotePcProtocol.DEFAULT_PAIRING_TTL_MS,
    private val approvalTtlMs: Long = RemotePcProtocol.DEFAULT_APPROVAL_TTL_MS
) {
    init {
        require(pairingTtlMs in 1..RemotePcProtocol.MAX_PAIRING_TTL_MS) {
            "pairingTtlMs must be in 1..${RemotePcProtocol.MAX_PAIRING_TTL_MS}"
        }
        require(approvalTtlMs in 1..RemotePcProtocol.MAX_APPROVAL_TTL_MS) {
            "approvalTtlMs must be in 1..${RemotePcProtocol.MAX_APPROVAL_TTL_MS}"
        }
    }

    private class Session(
        val sessionId: String,
        val host: RemotePcHost,
        val deviceFingerprint: String,
        val secret: ByteArray,
        val pairedAt: Long
    ) {
        override fun toString(): String =
            "Session(sessionId=$sessionId, host=$host, deviceFingerprint=$deviceFingerprint, secret=<redacted>, pairedAt=$pairedAt)"
    }

    private class PendingInvite(
        val code: String,
        val host: RemotePcHost,
        val issuedAt: Long,
        val expiresAt: Long,
        val maxAttempts: Int,
        var attempts: Int = 0
    )

    private class PendingApproval(
        val token: RemoteApprovalToken,
        val actionDigest: String,
        var consumed: Boolean = false
    )

    private var state: RemotePcState = RemotePcState.UNPAIRED
    private var session: Session? = null
    private var pendingInvite: PendingInvite? = null
    private val pendingApprovals = LinkedHashMap<String, PendingApproval>()
    private val nonceCache = LinkedHashMap<String, Long>()
    private val audit = ArrayList<RemoteAuditRecord>()
    private var auditSequence = 0L

    val linkState: RemotePcState
        get() = synchronized(this) { state }

    val currentHost: RemotePcHost?
        get() = synchronized(this) { session?.host }

    fun pairingSummary(): RemotePcPairingSummary? = synchronized(this) {
        session?.let { RemotePcPairingSummary(it.sessionId, it.host, it.deviceFingerprint, it.pairedAt) }
    }

    fun auditLog(): List<RemoteAuditRecord> = synchronized(this) { audit.toList() }

    // ---------------------------------------------------------------------------------------------
    // Pairing
    // ---------------------------------------------------------------------------------------------

    /**
     * Creates a fresh one-time pairing code for [host]. Any previous unused code is replaced.
     * The returned code is meant to be shown on the PC / entered by the user and is never audited.
     */
    @Synchronized
    fun beginPairing(
        host: RemotePcHost,
        ttlMs: Long = pairingTtlMs,
        now: Long = clock()
    ): RemotePcPairingInvite {
        if (ttlMs !in 1..RemotePcProtocol.MAX_PAIRING_TTL_MS) {
            denied(now, RemoteAuditKind.PAIRING, RemotePcError.INVALID_REQUEST)
        }
        val normalizedHost = try {
            RemotePcCrypto.normalizeHost(host)
        } catch (failure: RemotePcException) {
            denied(now, RemoteAuditKind.PAIRING, failure.error, hostId = null)
        }
        val raw = buildString(8) {
            repeat(8) { append(PAIRING_ALPHABET[random.nextInt(PAIRING_ALPHABET.length)]) }
        }
        val expiresAt = try {
            Math.addExact(now, ttlMs)
        } catch (_: ArithmeticException) {
            denied(now, RemoteAuditKind.PAIRING, RemotePcError.INVALID_REQUEST, hostId = normalizedHost.hostId)
        }
        pendingInvite = PendingInvite(
            code = raw,
            host = normalizedHost,
            issuedAt = now,
            expiresAt = expiresAt,
            maxAttempts = RemotePcProtocol.MAX_PAIRING_ATTEMPTS
        )
        record(
            now, RemoteAuditKind.PAIRING, RemoteAuditOutcome.ALLOWED, "invite_issued",
            hostId = normalizedHost.hostId
        )
        return RemotePcPairingInvite(
            code = raw.substring(0, 4) + "-" + raw.substring(4),
            host = normalizedHost,
            issuedAt = now,
            expiresAt = expiresAt,
            maxAttempts = RemotePcProtocol.MAX_PAIRING_ATTEMPTS
        )
    }

    /**
     * Consumes the pending one-time code, verifies host/device fingerprint binding, and establishes
     * a fresh session secret. A code is consumed on first success and invalidated after too many
     * failed attempts, expiry, or host mismatch.
     */
    @Synchronized
    fun pair(
        code: String,
        hostId: String,
        hostFingerprint: String,
        deviceFingerprint: String,
        now: Long = clock()
    ): RemotePcPairingSummary {
        val invite = pendingInvite
            ?: denied(now, RemoteAuditKind.PAIRING, RemotePcError.PAIRING_UNAVAILABLE, hostId = null)
        if (now >= invite.expiresAt) {
            pendingInvite = null
            denied(now, RemoteAuditKind.PAIRING, RemotePcError.PAIRING_EXPIRED, hostId = invite.host.hostId)
        }
        val targetHostId = try {
            RemotePcCrypto.normalizeHostId(hostId)
        } catch (failure: RemotePcException) {
            failedPairingAttempt(invite, now, failure.error)
        }
        val targetHostFingerprint = try {
            RemotePcCrypto.normalizeFingerprint(hostFingerprint)
        } catch (failure: RemotePcException) {
            failedPairingAttempt(invite, now, failure.error)
        }
        val targetDeviceFingerprint = try {
            RemotePcCrypto.normalizeFingerprint(deviceFingerprint)
        } catch (failure: RemotePcException) {
            failedPairingAttempt(invite, now, failure.error)
        }
        if (targetHostId != invite.host.hostId || targetHostFingerprint != invite.host.hostFingerprint) {
            failedPairingAttempt(invite, now, RemotePcError.HOST_MISMATCH)
        }
        val entered = RemotePcCrypto.normalizePairingCode(code)
        if (entered.length != invite.code.length ||
            !RemotePcCrypto.constantTimeEquals(entered, invite.code)
        ) {
            failedPairingAttempt(invite, now)
        }

        // Success: the invite is single-use and the previous session (if any) is replaced.
        pendingInvite = null
        session?.secret?.fill(0)
        pendingApprovals.clear()
        nonceCache.clear()
        val secret = ByteArray(32).also { random.nextBytes(it) }
        val created = Session(
            sessionId = randomToken(18),
            host = invite.host,
            deviceFingerprint = targetDeviceFingerprint,
            secret = secret,
            pairedAt = now
        )
        session = created
        state = RemotePcState.CONNECTED
        record(
            now, RemoteAuditKind.PAIRING, RemoteAuditOutcome.ALLOWED, "pairing_established",
            hostId = created.host.hostId
        )
        return RemotePcPairingSummary(created.sessionId, created.host, created.deviceFingerprint, created.pairedAt)
    }

    private fun failedPairingAttempt(
        invite: PendingInvite,
        now: Long,
        error: RemotePcError = RemotePcError.INVALID_PAIRING_CODE
    ): Nothing {
        invite.attempts++
        if (invite.attempts >= invite.maxAttempts) {
            pendingInvite = null
            denied(
                now, RemoteAuditKind.PAIRING, RemotePcError.PAIRING_ATTEMPTS_EXCEEDED,
                hostId = invite.host.hostId
            )
        }
        denied(now, RemoteAuditKind.PAIRING, error, hostId = invite.host.hostId)
    }

    // ---------------------------------------------------------------------------------------------
    // Link state machine: CONNECTED <-> DISCONNECTED <-> OFFLINE, any -> REVOKED -> (new pairing)
    // ---------------------------------------------------------------------------------------------

    @Synchronized
    fun disconnect(now: Long = clock()) {
        val active = session
        if (state == RemotePcState.REVOKED) {
            denied(now, RemoteAuditKind.LINK_STATE, RemotePcError.PAIRING_REVOKED, hostId = null)
        }
        if (active == null) {
            denied(now, RemoteAuditKind.LINK_STATE, RemotePcError.NOT_PAIRED, hostId = null)
        }
        state = RemotePcState.DISCONNECTED
        record(
            now, RemoteAuditKind.LINK_STATE, RemoteAuditOutcome.STATE_CHANGED, "disconnected",
            hostId = active.host.hostId
        )
    }

    @Synchronized
    fun markOffline(now: Long = clock()) {
        val active = session
        if (state == RemotePcState.REVOKED) {
            denied(now, RemoteAuditKind.LINK_STATE, RemotePcError.PAIRING_REVOKED, hostId = null)
        }
        if (active == null) {
            denied(now, RemoteAuditKind.LINK_STATE, RemotePcError.NOT_PAIRED, hostId = null)
        }
        state = RemotePcState.OFFLINE
        record(
            now, RemoteAuditKind.LINK_STATE, RemoteAuditOutcome.STATE_CHANGED, "offline",
            hostId = active.host.hostId
        )
    }

    /**
     * Reconnects after a transient disconnect/offline. The host must present the exact same id and
     * fingerprint that was paired. Any mismatch is treated as a different machine: the session is
     * immediately revoked, secrets/approvals/nonces are wiped, and re-pairing is required.
     */
    @Synchronized
    fun reconnect(hostId: String, hostFingerprint: String, now: Long = clock()) {
        if (state == RemotePcState.REVOKED) {
            denied(now, RemoteAuditKind.LINK_STATE, RemotePcError.PAIRING_REVOKED, hostId = null)
        }
        val active = session
            ?: denied(now, RemoteAuditKind.LINK_STATE, RemotePcError.NOT_PAIRED, hostId = null)
        val targetHostId = try {
            RemotePcCrypto.normalizeHostId(hostId)
        } catch (failure: RemotePcException) {
            denied(now, RemoteAuditKind.LINK_STATE, failure.error, hostId = active.host.hostId)
        }
        val targetFingerprint = try {
            RemotePcCrypto.normalizeFingerprint(hostFingerprint)
        } catch (failure: RemotePcException) {
            denied(now, RemoteAuditKind.LINK_STATE, failure.error, hostId = active.host.hostId)
        }
        if (targetHostId != active.host.hostId || targetFingerprint != active.host.hostFingerprint) {
            val oldHostId = active.host.hostId
            revokeInternal(now, "host_changed", oldHostId)
            record(
                now, RemoteAuditKind.LINK_STATE, RemoteAuditOutcome.DENIED,
                RemotePcError.HOST_MISMATCH.name.lowercase(Locale.ROOT), hostId = oldHostId
            )
            throw RemotePcException(RemotePcError.HOST_MISMATCH, "remote PC host identity changed")
        }
        state = RemotePcState.CONNECTED
        record(
            now, RemoteAuditKind.LINK_STATE, RemoteAuditOutcome.STATE_CHANGED, "reconnected",
            hostId = active.host.hostId
        )
    }

    /** Permanently revokes the current pairing and wipes every secret and pending approval. */
    @Synchronized
    fun revoke(now: Long = clock()) {
        if (state == RemotePcState.REVOKED) return
        revokeInternal(now, "user_revoked", session?.host?.hostId)
    }

    private fun revokeInternal(now: Long, reason: String, hostId: String?) {
        session?.secret?.fill(0)
        session = null
        pendingInvite = null
        pendingApprovals.clear()
        nonceCache.clear()
        state = RemotePcState.REVOKED
        record(now, RemoteAuditKind.REVOCATION, RemoteAuditOutcome.STATE_CHANGED, reason, hostId = hostId)
    }

    // ---------------------------------------------------------------------------------------------
    // Approval tokens
    // ---------------------------------------------------------------------------------------------

    /**
     * Explicit user approval entry point. [userConfirmed] must be true: the UI calls this only
     * after the user has seen the target host, action and arguments. The resulting token is bound
     * to the current host fingerprint, session, device and exact action digest, and expires after
     * the bridge's approval TTL.
     */
    @Synchronized
    fun approve(
        request: RemoteActionRequest,
        userConfirmed: Boolean = false,
        now: Long = clock()
    ): RemoteApprovalToken {
        val active = requireConnected(now, RemoteAuditKind.APPROVAL, request.action)
        try {
            RemotePcPolicy.validate(request)
        } catch (failure: RemotePcException) {
            denied(now, RemoteAuditKind.APPROVAL, failure.error, request.action)
        }
        if (request.action.capability != RemoteCapability.APPROVAL_REQUIRED) {
            denied(now, RemoteAuditKind.APPROVAL, RemotePcError.NOT_APPROVAL_REQUIRED, request.action)
        }
        if (!userConfirmed) {
            denied(now, RemoteAuditKind.APPROVAL, RemotePcError.CONFIRMATION_REQUIRED, request.action)
        }
        pruneApprovals(now)
        if (pendingApprovals.size >= RemotePcProtocol.MAX_PENDING_APPROVALS) {
            val iterator = pendingApprovals.entries.iterator()
            while (pendingApprovals.size >= RemotePcProtocol.MAX_PENDING_APPROVALS && iterator.hasNext()) {
                if (iterator.next().value.consumed) iterator.remove()
            }
            if (pendingApprovals.size >= RemotePcProtocol.MAX_PENDING_APPROVALS) {
                denied(now, RemoteAuditKind.APPROVAL, RemotePcError.APPROVAL_LIMIT_REACHED, request.action)
            }
        }
        val digest = RemotePcCrypto.actionDigest(request.action, request.arguments)
        val tokenId = randomToken(12)
        val approvalExpiresAt = try {
            Math.addExact(now, approvalTtlMs)
        } catch (_: ArithmeticException) {
            denied(
                now, RemoteAuditKind.APPROVAL, RemotePcError.INVALID_REQUEST,
                request.action, hostId = active.host.hostId
            )
        }
        val unsigned = RemoteApprovalToken(
            tokenId = tokenId,
            sessionId = active.sessionId,
            hostId = active.host.hostId,
            hostFingerprint = active.host.hostFingerprint,
            deviceFingerprint = active.deviceFingerprint,
            actionDigest = digest,
            issuedAt = now,
            expiresAt = approvalExpiresAt
        )
        val token = unsigned.copy(
            signature = RemotePcCrypto.hmacSha256Base64Url(
                active.secret,
                RemotePcCrypto.approvalCanonicalString(unsigned)
            )
        )
        pendingApprovals[tokenId] = PendingApproval(token, digest)
        record(
            now, RemoteAuditKind.APPROVAL, RemoteAuditOutcome.ALLOWED, "approval_issued",
            action = request.action, hostId = active.host.hostId
        )
        return token
    }

    private fun verifyAndConsumeApproval(
        active: Session,
        token: RemoteApprovalToken,
        request: RemoteActionRequest,
        now: Long
    ) {
        if (token.hostId != active.host.hostId || token.hostFingerprint != active.host.hostFingerprint) {
            denied(now, RemoteAuditKind.DISPATCH, RemotePcError.APPROVAL_HOST_MISMATCH, request.action)
        }
        if (token.sessionId != active.sessionId || token.deviceFingerprint != active.deviceFingerprint) {
            denied(now, RemoteAuditKind.DISPATCH, RemotePcError.APPROVAL_INVALID, request.action)
        }
        val expectedSignature = RemotePcCrypto.hmacSha256Base64Url(
            active.secret,
            RemotePcCrypto.approvalCanonicalString(token)
        )
        if (!RemotePcCrypto.constantTimeEquals(expectedSignature, token.signature)) {
            denied(now, RemoteAuditKind.DISPATCH, RemotePcError.APPROVAL_INVALID, request.action)
        }
        if (now >= token.expiresAt) {
            denied(now, RemoteAuditKind.DISPATCH, RemotePcError.APPROVAL_EXPIRED, request.action)
        }
        val pending = pendingApprovals[token.tokenId]?.takeIf { it.token == token }
            ?: denied(now, RemoteAuditKind.DISPATCH, RemotePcError.APPROVAL_INVALID, request.action)
        val digest = RemotePcCrypto.actionDigest(request.action, request.arguments)
        if (token.actionDigest != digest || pending.actionDigest != digest) {
            denied(now, RemoteAuditKind.DISPATCH, RemotePcError.APPROVAL_ACTION_MISMATCH, request.action)
        }
        if (pending.consumed) {
            denied(now, RemoteAuditKind.DISPATCH, RemotePcError.APPROVAL_ALREADY_USED, request.action)
        }
        pending.consumed = true
    }

    private fun pruneApprovals(now: Long) {
        val iterator = pendingApprovals.entries.iterator()
        while (iterator.hasNext()) {
            if (now >= iterator.next().value.token.expiresAt) iterator.remove()
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Action dispatch and request signing
    // ---------------------------------------------------------------------------------------------

    /**
     * Authorizes [request] and returns the exact signed request to transmit.
     * READ_ONLY actions need no approval. APPROVAL_REQUIRED actions without a valid, live,
     * host-bound, action-bound, unused token are rejected with no signed request produced.
     */
    @Synchronized
    fun dispatch(
        request: RemoteActionRequest,
        approval: RemoteApprovalToken? = null,
        now: Long = clock()
    ): RemoteActionTicket {
        val active = requireConnected(now, RemoteAuditKind.DISPATCH, request.action)
        try {
            RemotePcPolicy.validate(request)
        } catch (failure: RemotePcException) {
            denied(now, RemoteAuditKind.DISPATCH, failure.error, request.action)
        }
        val approvalId: String?
        when (request.action.capability) {
            RemoteCapability.READ_ONLY -> approvalId = null
            RemoteCapability.APPROVAL_REQUIRED -> {
                if (approval == null) {
                    denied(now, RemoteAuditKind.DISPATCH, RemotePcError.APPROVAL_REQUIRED, request.action)
                }
                verifyAndConsumeApproval(active, approval, request, now)
                approvalId = approval.tokenId
            }
        }
        val signed = buildSigned(
            active = active,
            method = "POST",
            path = RemotePcProtocol.ACTION_PATH,
            body = request.canonicalBody(),
            approvalId = approvalId,
            timestamp = now,
            nonce = randomToken(16)
        )
        record(
            now, RemoteAuditKind.DISPATCH, RemoteAuditOutcome.ALLOWED,
            if (approvalId == null) "read_only_dispatched" else "approved_action_dispatched",
            action = request.action, hostId = active.host.hostId
        )
        return RemoteActionTicket(
            request = request,
            capability = request.action.capability,
            signedRequest = signed,
            approvalTokenId = approvalId,
            host = active.host,
            issuedAt = now
        )
    }

    /** Low-level request signing helper, useful for status probes and transport tests. */
    @Synchronized
    fun signRequest(
        method: String,
        path: String,
        body: String = "",
        approvalId: String? = null,
        now: Long = clock(),
        timestamp: Long = now,
        nonce: String = newNonce()
    ): RemoteSignedRequest {
        val active = requireConnected(now, RemoteAuditKind.REQUEST_SIGN)
        val normalizedMethod = method.trim().uppercase(Locale.ROOT)
        try {
            validateRequestShape(normalizedMethod, path, nonce, approvalId)
        } catch (failure: RemotePcException) {
            denied(now, RemoteAuditKind.REQUEST_SIGN, failure.error, hostId = active.host.hostId)
        }
        val signed = buildSigned(active, normalizedMethod, path, body, approvalId, timestamp, nonce)
        record(
            now, RemoteAuditKind.REQUEST_SIGN, RemoteAuditOutcome.ALLOWED, "request_signed",
            hostId = active.host.hostId
        )
        return signed
    }

    private fun buildSigned(
        active: Session,
        method: String,
        path: String,
        body: String,
        approvalId: String?,
        timestamp: Long,
        nonce: String
    ): RemoteSignedRequest {
        validateRequestShape(method, path, nonce, approvalId)
        val unsigned = RemoteSignedRequest(
            method = method,
            path = path,
            sessionId = active.sessionId,
            hostId = active.host.hostId,
            deviceFingerprint = active.deviceFingerprint,
            timestamp = timestamp,
            nonce = nonce,
            body = body,
            approvalId = approvalId
        )
        val signature = RemotePcCrypto.hmacSha256Base64Url(
            active.secret,
            RemotePcCrypto.requestCanonicalString(unsigned)
        )
        return unsigned.copy(signature = signature)
    }

    private fun validateRequestShape(method: String, path: String, nonce: String, approvalId: String?) {
        if (!method.matches(Regex("[A-Z]{1,16}"))) {
            throw RemotePcException(RemotePcError.INVALID_REQUEST, "invalid request method")
        }
        if (!path.startsWith("/") || path.length > 2_048 ||
            path.any { it.code <= 0x20 || it.code == 0x7F }
        ) {
            throw RemotePcException(RemotePcError.INVALID_REQUEST, "invalid request path")
        }
        if (!nonce.matches(Regex("[A-Za-z0-9_-]{16,128}"))) {
            throw RemotePcException(RemotePcError.INVALID_REQUEST, "invalid request nonce")
        }
        if (approvalId != null && !approvalId.matches(Regex("[A-Za-z0-9_-]{8,128}"))) {
            throw RemotePcException(RemotePcError.INVALID_REQUEST, "invalid approval id")
        }
    }

    fun newNonce(): String = randomToken(16)

    /**
     * Verifies an inbound signed request: active connected session, session/host/device binding,
     * ±60s timestamp window, constant-time HMAC check, and single-use nonce within the window.
     */
    @Synchronized
    fun verifyRequest(
        request: RemoteSignedRequest,
        expectedMethod: String? = null,
        expectedPath: String? = null,
        expectedBody: String? = null,
        now: Long = clock()
    ) {
        val active = requireConnected(now, RemoteAuditKind.REQUEST_VERIFY)
        val hostId = active.host.hostId
        if (request.sessionId != active.sessionId) {
            denied(now, RemoteAuditKind.REQUEST_VERIFY, RemotePcError.SESSION_MISMATCH, hostId = hostId)
        }
        if (request.hostId != active.host.hostId || request.deviceFingerprint != active.deviceFingerprint) {
            denied(now, RemoteAuditKind.REQUEST_VERIFY, RemotePcError.HOST_MISMATCH, hostId = hostId)
        }
        val window = RemotePcProtocol.SIGNATURE_WINDOW_MS
        val delta = try {
            Math.subtractExact(request.timestamp, now)
        } catch (_: ArithmeticException) {
            denied(now, RemoteAuditKind.REQUEST_VERIFY, RemotePcError.TIMESTAMP_OUTSIDE_WINDOW, hostId = hostId)
        }
        if (delta < -window || delta > window) {
            denied(now, RemoteAuditKind.REQUEST_VERIFY, RemotePcError.TIMESTAMP_OUTSIDE_WINDOW, hostId = hostId)
        }
        if (expectedMethod != null && request.method != expectedMethod.trim().uppercase(Locale.ROOT)) {
            denied(now, RemoteAuditKind.REQUEST_VERIFY, RemotePcError.INVALID_REQUEST, hostId = hostId)
        }
        if (expectedPath != null && request.path != expectedPath) {
            denied(now, RemoteAuditKind.REQUEST_VERIFY, RemotePcError.INVALID_REQUEST, hostId = hostId)
        }
        if (expectedBody != null && request.body != expectedBody) {
            denied(now, RemoteAuditKind.REQUEST_VERIFY, RemotePcError.INVALID_REQUEST, hostId = hostId)
        }
        val expectedSignature = RemotePcCrypto.hmacSha256Base64Url(
            active.secret,
            RemotePcCrypto.requestCanonicalString(request)
        )
        if (!RemotePcCrypto.constantTimeEquals(expectedSignature, request.signature)) {
            denied(now, RemoteAuditKind.REQUEST_VERIFY, RemotePcError.INVALID_SIGNATURE, hostId = hostId)
        }
        pruneNonces(now)
        if (nonceCache.containsKey(request.nonce)) {
            denied(now, RemoteAuditKind.REQUEST_VERIFY, RemotePcError.REPLAYED_NONCE, hostId = hostId)
        }
        if (nonceCache.size >= RemotePcProtocol.MAX_NONCE_CACHE) {
            denied(now, RemoteAuditKind.REQUEST_VERIFY, RemotePcError.NONCE_CACHE_FULL, hostId = hostId)
        }
        nonceCache[request.nonce] = request.timestamp
        record(
            now, RemoteAuditKind.REQUEST_VERIFY, RemoteAuditOutcome.ALLOWED, "request_verified",
            hostId = hostId
        )
    }

    private fun pruneNonces(now: Long) {
        val window = RemotePcProtocol.SIGNATURE_WINDOW_MS
        if (now < Long.MIN_VALUE + window) return
        val cutoff = now - window
        val iterator = nonceCache.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value < cutoff) iterator.remove()
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Bounded output / internals
    // ---------------------------------------------------------------------------------------------

    /** Convenience wrapper around [RemotePcOutputs.readBounded] for host responses. */
    fun readResponse(
        input: java.io.InputStream,
        maxBytes: Int = RemotePcProtocol.DEFAULT_OUTPUT_LIMIT_BYTES
    ): RemotePcOutput = RemotePcOutputs.readBounded(input, maxBytes)

    /** Convenience wrapper around [RemotePcOutputs.truncate] for already-collected output. */
    fun limitOutput(
        text: CharSequence,
        maxBytes: Int = RemotePcProtocol.DEFAULT_OUTPUT_LIMIT_BYTES
    ): RemotePcOutput = RemotePcOutputs.truncate(text, maxBytes)

    private fun requireConnected(
        now: Long,
        kind: RemoteAuditKind,
        action: RemoteAction? = null
    ): Session {
        if (state == RemotePcState.REVOKED) {
            denied(now, kind, RemotePcError.PAIRING_REVOKED, action, hostId = null)
        }
        val active = session ?: denied(now, kind, RemotePcError.NOT_PAIRED, action, hostId = null)
        return when (state) {
            RemotePcState.CONNECTED -> active
            RemotePcState.DISCONNECTED -> denied(now, kind, RemotePcError.LINK_DISCONNECTED, action)
            RemotePcState.OFFLINE -> denied(now, kind, RemotePcError.LINK_OFFLINE, action)
            else -> denied(now, kind, RemotePcError.NOT_PAIRED, action)
        }
    }

    private fun randomToken(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun record(
        now: Long,
        kind: RemoteAuditKind,
        outcome: RemoteAuditOutcome,
        reason: String,
        action: RemoteAction? = null,
        hostId: String? = session?.host?.hostId
    ) {
        audit += RemoteAuditRecord(
            sequence = ++auditSequence,
            timestamp = now,
            kind = kind,
            outcome = outcome,
            action = action,
            capability = action?.capability,
            hostId = hostId,
            reason = reason
        )
        while (audit.size > MAX_AUDIT_RECORDS) {
            audit.removeAt(0)
        }
    }

    private fun denied(
        now: Long,
        kind: RemoteAuditKind,
        error: RemotePcError,
        action: RemoteAction? = null,
        hostId: String? = session?.host?.hostId
    ): Nothing {
        record(now, kind, RemoteAuditOutcome.DENIED, error.name.lowercase(Locale.ROOT), action, hostId)
        throw RemotePcException(error)
    }

    private companion object {
        const val PAIRING_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        const val MAX_AUDIT_RECORDS = 4_096
    }
}
