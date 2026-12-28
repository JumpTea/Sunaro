// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.sync

import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID

private const val MAX_SUBJECT_LENGTH = 998
private const val MAX_PREVIEW_BODY_LENGTH = 2_000_000

fun AgentProxyAddress.asMailIdentity(): MailIdentity = MailIdentity.Proxy(this)
fun PersonalAccount.asMailIdentity(): MailIdentity = MailIdentity.Personal(this)

/**
 * Coordinates identity routing, send previews, consent and dispatch state for one device.
 *
 * Safety properties:
 *  - replies/forwards default to the identity that received the inbound message;
 *  - new outbound mail must originate from a registered personal account (proxies only receive);
 *  - changing sender identity is never silent: it needs [IdentitySwitchConsent] bound to the
 *    preview id, digest and both identities;
 *  - every send requires an explicitly approved preview, and each preview can hand a message to
 *    the transport at most once. FAILED or UNCERTAIN previews stay terminal for that preview; a
 *    new attempt requires a new preview.
 */
class ProxyMailboxIdentity(
    proxies: Collection<AgentProxyAddress>,
    accounts: Collection<PersonalAccount>,
    routingRules: List<RoutingRule> = emptyList(),
    private val defaultOutbound: PersonalAccount? = accounts.singleOrNull(),
    // The mail directory may include addresses that cannot be constructed as PersonalAccount.
    private val personalEmails: () -> Collection<String> = { emptyList() },
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val registeredProxies: Set<AgentProxyAddress> = proxies.toSet()
    private val registeredAccounts: Set<PersonalAccount> = accounts.toSet()
    private val rules: List<RoutingRule> =
        routingRules.sortedWith(compareByDescending<RoutingRule> { it.priority }.thenBy { it.id })
    private val lock = Any()
    private val previews = LinkedHashMap<String, SendPreview>()

    constructor(
        proxies: Collection<AgentProxyAddress>,
        accounts: Collection<PersonalAccount>,
        routingRules: List<RoutingRule>,
        defaultOutbound: PersonalAccount?,
        clock: () -> Long
    ) : this(proxies, accounts, routingRules, defaultOutbound, { emptyList() }, clock)

    init {
        require(registeredProxies.isNotEmpty() || registeredAccounts.isNotEmpty()) {
            "At least one proxy or personal identity is required"
        }
        require(defaultOutbound == null || defaultOutbound in registeredAccounts) {
            "Default outbound account must be one of the registered personal accounts"
        }
    }

    private fun identityConflict(origin: MailIdentity?, sender: MailIdentity): String? {
        val proxies = listOfNotNull(origin, sender).filterIsInstance<MailIdentity.Proxy>().distinct()
        if (proxies.isEmpty()) return null
        val addresses = try {
            registeredAccounts.map { it.address } + personalEmails()
        } catch (cancelled: java.util.concurrent.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return "无法核对私人邮箱，请稍后重试。"
        }
        return proxies.firstNotNullOfOrNull { ProxyMailGuard.checkIdentityConflict(it.address, addresses) }
    }

    fun route(request: RouteRequest): RouteResult {
        val inbound = request.inbound
        if ((request.purpose == MailPurpose.REPLY || request.purpose == MailPurpose.FORWARD) && inbound == null) {
            return RouteResult.Denied(DenialCode.INBOUND_REQUIRED, "Reply or forward requires the inbound message")
        }
        if (request.purpose == MailPurpose.NEW_OUTBOUND && inbound != null) {
            return RouteResult.Denied(DenialCode.INVALID_MESSAGE, "请使用回复或转发，以便核对原始收信身份。")
        }
        val recipients = request.normalizedTo
        if (recipients == null) {
            return RouteResult.Denied(DenialCode.INVALID_MESSAGE, "Recipient address is invalid")
        }
        if (recipients.isEmpty()) {
            return RouteResult.Denied(DenialCode.INVALID_MESSAGE, "At least one recipient is required")
        }

        val origin: MailIdentity = when (request.purpose) {
            MailPurpose.REPLY, MailPurpose.FORWARD -> checkNotNull(inbound).deliveredTo
            MailPurpose.NEW_OUTBOUND -> request.requestedIdentity
                ?: defaultOutbound?.let { MailIdentity.Personal(it) }
                ?: return RouteResult.Denied(DenialCode.NO_SENDER, "No personal sending account is configured")
        }
        if (!isRegistered(origin)) {
            return RouteResult.Denied(DenialCode.UNKNOWN_IDENTITY, "The originating identity is not registered here")
        }
        if (request.purpose == MailPurpose.NEW_OUTBOUND && origin is MailIdentity.Proxy) {
            return RouteResult.Denied(
                DenialCode.PROXY_OUTBOUND_FORBIDDEN,
                "Agent proxy addresses can receive and relay forms, but cannot initiate new outbound mail"
            )
        }

        val matched = rules.firstOrNull { it.matches(request, inbound) }
        if (matched?.denyReason != null) {
            return RouteResult.Denied(DenialCode.RULE_DENIED, matched.denyReason)
        }
        val candidate: MailIdentity = matched?.preferredIdentity ?: request.requestedIdentity ?: origin
        if (request.purpose != MailPurpose.NEW_OUTBOUND && request.requestedIdentity != null &&
            candidate != request.requestedIdentity
        ) return RouteResult.Denied(DenialCode.RULE_DENIED, "指定的发信身份与路由规则冲突，请重新核对。")
        if (!isRegistered(candidate)) {
            return RouteResult.Denied(DenialCode.UNKNOWN_IDENTITY, "The routed identity is not registered here")
        }
        if (request.purpose == MailPurpose.NEW_OUTBOUND && candidate is MailIdentity.Proxy) {
            return RouteResult.Denied(
                DenialCode.PROXY_OUTBOUND_FORBIDDEN,
                "Agent proxy addresses cannot initiate new outbound mail"
            )
        }

        identityConflict(origin, candidate)?.let { return RouteResult.Denied(DenialCode.RULE_DENIED, it) }
        val switched = candidate != origin
        val reason = when {
            matched?.preferredIdentity != null && switched ->
                "Routing rule ${matched.id} proposes ${describeIdentity(candidate)} instead of " +
                    "${describeIdentity(origin)}; explicit confirmation is required"
            matched?.preferredIdentity != null ->
                "Routing rule ${matched.id} kept ${describeIdentity(candidate)}"
            switched -> "The requested sender differs from the receiving identity; explicit confirmation is required"
            request.purpose == MailPurpose.NEW_OUTBOUND ->
                "New outbound mail uses the configured personal sending account"
            inbound?.formRelay == true ->
                "Form-relay reply keeps the proxy identity that received the submission"
            request.purpose == MailPurpose.FORWARD ->
                "Forward keeps the identity that received the original message"
            else -> "Reply keeps the identity that received the original message"
        }
        return RouteResult.Routed(
            RouteDecision(
                purpose = request.purpose,
                origin = origin,
                identity = candidate,
                identitySwitched = switched,
                consentRequired = switched,
                proxyRelay = candidate is MailIdentity.Proxy,
                ruleId = matched?.takeIf { it.preferredIdentity != null }?.id,
                reason = reason
            )
        )
    }

    /** Build a send preview. Nothing is sent until [approve] and [dispatch] both succeed. */
    fun createPreview(request: RouteRequest, subject: String, body: String): PreviewResult {
        if (subject.length > MAX_SUBJECT_LENGTH || subject.any { it == '\r' || it == '\n' }) {
            return PreviewResult.Denied(DenialCode.INVALID_MESSAGE, "Subject is invalid")
        }
        if (body.isBlank()) {
            return PreviewResult.Denied(DenialCode.INVALID_MESSAGE, "Message body cannot be blank")
        }
        if (body.length > MAX_PREVIEW_BODY_LENGTH) {
            return PreviewResult.Denied(DenialCode.INVALID_MESSAGE, "Message body is too large")
        }
        // Use one frozen recipient list for routing rules, digest, approval and transport.
        val recipients = request.normalizedTo?.let { Collections.unmodifiableList(it) }
            ?: return PreviewResult.Denied(DenialCode.INVALID_MESSAGE, "Recipient address is invalid")
        val routed = when (val result = route(request.copy(to = recipients))) {
            is RouteResult.Denied -> return PreviewResult.Denied(result.code, result.message)
            is RouteResult.Routed -> result.decision
        }
        val inReplyTo = if (request.purpose == MailPurpose.REPLY) request.inbound?.messageId else null
        return synchronized(lock) {
            val now = clock()
            val id = UUID.randomUUID().toString()
            val digest = computePreviewDigest(
                purpose = routed.purpose,
                origin = routed.origin,
                identity = routed.identity,
                switched = routed.identitySwitched,
                to = recipients,
                subject = subject,
                body = body,
                inReplyTo = inReplyTo
            )
            val notice = if (routed.identitySwitched) {
                "Identity switch required: this message will be sent as ${describeIdentity(routed.identity)} " +
                    "instead of ${describeIdentity(checkNotNull(routed.origin))}. " +
                    "Explicit confirmation for this preview is required."
            } else null
            val preview = SendPreview(
                id = id,
                purpose = routed.purpose,
                origin = routed.origin,
                identity = routed.identity,
                identitySwitched = routed.identitySwitched,
                consentRequired = routed.identitySwitched,
                consentNotice = notice,
                proxyRelay = routed.proxyRelay,
                to = recipients,
                subject = subject,
                body = body,
                inReplyTo = inReplyTo,
                digest = digest,
                ruleId = routed.ruleId,
                routeReason = routed.reason,
                operationId = id,
                createdAt = now
            )
            previews[id] = preview
            PreviewResult.Ready(preview)
        }
    }

    fun preview(previewId: String): SendPreview? = synchronized(lock) { previews[previewId] }

    fun previews(): List<SendPreview> = synchronized(lock) { previews.values.toList() }

    fun previewForOperation(operationId: String): SendPreview? =
        synchronized(lock) { previews.values.firstOrNull { it.operationId == operationId } }

    /**
     * Approve the exact preview the user saw. [expectedDigest] guards against approving content
     * that changed after review; switched previews additionally require a matching [consent].
     */
    fun approve(previewId: String, expectedDigest: String, consent: IdentitySwitchConsent? = null): ApprovalResult =
        synchronized(lock) {
            val preview = previews[previewId]
                ?: return@synchronized ApprovalResult.Rejected(ApprovalDenial.UNKNOWN_PREVIEW, "Unknown send preview")
            if (preview.state != PreviewState.PREVIEW) {
                return@synchronized ApprovalResult.Rejected(
                    ApprovalDenial.NOT_AWAITING_APPROVAL,
                    "Preview is ${preview.state} and cannot be approved again"
                )
            }
            if (!MessageDigest.isEqual(preview.digest.toByteArray(Charsets.UTF_8), expectedDigest.toByteArray(Charsets.UTF_8))) {
                return@synchronized ApprovalResult.Rejected(
                    ApprovalDenial.DIGEST_MISMATCH,
                    "Approval digest does not match the reviewed preview"
                )
            }
            identityConflict(preview.origin, preview.identity)?.let {
                return@synchronized ApprovalResult.Rejected(ApprovalDenial.IDENTITY_CONFLICT, it)
            }
            val now = clock()
            ProxyMailGuard.checkSwitchConsent(preview, consent, now)?.let { return@synchronized it }
            if (previews[previewId] !== preview) {
                return@synchronized ApprovalResult.Rejected(ApprovalDenial.NOT_AWAITING_APPROVAL, "预览已变更，请重新核对。")
            }
            val token = UUID.randomUUID().toString()
            val approval = PreviewApproval(
                previewId = preview.id,
                digest = preview.digest,
                approvedAt = now,
                identitySwitch = preview.identitySwitched,
                consent = consent,
                permitToken = token
            )
            val approved = preview.copy(state = PreviewState.APPROVED, approval = approval, stateChangedAt = now)
            previews[preview.id] = approved
            ApprovalResult.Approved(
                permit = SendPermit(
                    previewId = approved.id,
                    digest = approved.digest,
                    operationId = approved.operationId,
                    identity = approved.identity,
                    approvalToken = token,
                    approvedAt = now
                ),
                preview = approved
            )
        }

    /** Cancel a preview that has not been handed to a transport yet. */
    fun cancel(previewId: String): Boolean = synchronized(lock) {
        val preview = previews[previewId] ?: return@synchronized false
        if (preview.state != PreviewState.PREVIEW && preview.state != PreviewState.APPROVED) {
            return@synchronized false
        }
        previews[previewId] = preview.copy(state = PreviewState.CANCELLED, stateChangedAt = clock())
        true
    }

    /**
     * Hand an approved preview to [transport] at most once. The preview is durably moved to
     * SENDING before the transport is invoked, so concurrent or repeated calls can never cause a
     * second transmission. An exception or UNCERTAIN transport result becomes terminal UNCERTAIN
     * because the server may already have accepted the message.
     */
    fun dispatch(permit: SendPermit, transport: OutboundMailTransport): DispatchResult {
        var reserved: SendPreview? = null
        synchronized(lock) {
            val preview = previews[permit.previewId]
            if (preview == null) {
                return DispatchResult.Denied(DispatchDenial.UNKNOWN_PREVIEW, "Unknown send preview")
            }
            val approval = preview.approval
            val validPermit = approval != null &&
                MessageDigest.isEqual(
                    approval.permitToken.toByteArray(Charsets.UTF_8),
                    permit.approvalToken.toByteArray(Charsets.UTF_8)
                ) &&
                approval.approvedAt == permit.approvedAt &&
                approval.digest == permit.digest &&
                preview.digest == permit.digest &&
                preview.operationId == permit.operationId &&
                preview.identity == permit.identity
            if (!validPermit) {
                return DispatchResult.Denied(
                    DispatchDenial.INVALID_PERMIT,
                    "Permit does not match this preview approval"
                )
            }
            if (preview.state != PreviewState.APPROVED) {
                return DispatchResult.Blocked(
                    previewId = preview.id,
                    state = preview.state,
                    receipt = preview.receipt,
                    message = "Preview is ${preview.state}; refusing to send again"
                )
            }
            val conflict = identityConflict(preview.origin, permit.identity)
            val switchFailure = ProxyMailGuard.checkSwitchConsent(preview, approval.consent, approval.approvedAt)
            val check = ProxyMailGuard.verifyBeforeDispatch(
                preview, permit.identity.address, preview.to, preview.subject, preview.body,
                switchConsentConfirmed = approval.consent != null && switchFailure == null
            )
            if (conflict != null || switchFailure != null || !check.verified) {
                return DispatchResult.Blocked(
                    preview.id, preview.state, null, conflict ?: switchFailure?.message ?: check.issues.joinToString("；")
                )
            }
            // A host-supplied directory or clock may have synchronously cancelled the preview.
            val sendingAt = clock()
            val current = previews.getValue(preview.id)
            if (current !== preview) {
                return DispatchResult.Blocked(preview.id, current.state, current.receipt, "预览已变更，已阻止重复发送。")
            }
            reserved = preview.copy(state = PreviewState.SENDING, stateChangedAt = sendingAt)
            previews[preview.id] = checkNotNull(reserved)
        }
        val inFlight = checkNotNull(reserved)

        fun uncertain(detail: String): Pair<DispatchReceipt, PreviewState> {
            val at = runCatching { clock() }.getOrDefault(inFlight.stateChangedAt)
            return DispatchReceipt(
                status = DispatchStatus.UNCERTAIN,
                providerMessageId = "",
                detail = detail,
                recordedAt = at
            ) to PreviewState.UNCERTAIN
        }
        var rethrow: Throwable? = null
        val outcome: Pair<DispatchReceipt, PreviewState> = try {
            val result = transport.send(inFlight)
            val check = ProxyMailGuard.verifyDispatchReceipt(inFlight, result)
            if (!check.verified) {
                // The transport may already have delivered it. Never retry or retain untrusted receipt fields.
                uncertain(check.issues.joinToString("；"))
            } else {
                val receipt = DispatchReceipt(
                    result.status, result.providerMessageId, OutboundPrivacyGateway.redact(result.detail).text.take(512), clock()
                )
                val state = when (result.status) {
                    DispatchStatus.ACCEPTED -> PreviewState.SENT
                    DispatchStatus.REJECTED -> PreviewState.FAILED
                    DispatchStatus.UNCERTAIN -> PreviewState.UNCERTAIN
                }
                receipt to state
            }
        } catch (e: java.util.concurrent.CancellationException) {
            rethrow = e
            uncertain("transport cancelled")
        } catch (e: Exception) {
            uncertain("transport exception: ${e.javaClass.simpleName}")
        } catch (e: Throwable) {
            // Fatal errors still leave the preview in a terminal state before propagating.
            rethrow = e
            uncertain("transport error: ${e.javaClass.simpleName}")
        }
        val receipt = outcome.first
        val finalState = outcome.second
        synchronized(lock) {
            val current = previews[inFlight.id] ?: inFlight
            previews[inFlight.id] = current.copy(
                state = finalState,
                receipt = receipt,
                stateChangedAt = receipt.recordedAt
            )
        }
        rethrow?.let { throw it }
        return when (finalState) {
            PreviewState.SENT -> DispatchResult.Sent(inFlight.id, inFlight.operationId, receipt)
            PreviewState.FAILED -> DispatchResult.Rejected(inFlight.id, inFlight.operationId, receipt)
            else -> DispatchResult.Uncertain(inFlight.id, inFlight.operationId, receipt)
        }
    }

    private fun isRegistered(identity: MailIdentity): Boolean = when (identity) {
        is MailIdentity.Proxy -> identity.proxy in registeredProxies
        is MailIdentity.Personal -> identity.account in registeredAccounts
    }
}

private fun describeIdentity(identity: MailIdentity): String = when (identity) {
    is MailIdentity.Proxy -> "agent proxy address ${identity.address}"
    is MailIdentity.Personal -> "personal account ${identity.address}"
}

private fun computePreviewDigest(
    purpose: MailPurpose,
    origin: MailIdentity?,
    identity: MailIdentity,
    switched: Boolean,
    to: List<String>,
    subject: String,
    body: String,
    inReplyTo: String?
): String {
    val digest = MessageDigest.getInstance("SHA-256")
    fun field(value: String?) {
        if (value == null) {
            digest.update(0)
            return
        }
        digest.update(1)
        val bytes = encodeWtf8(value)
        digest.update((bytes.size ushr 24).toByte())
        digest.update((bytes.size ushr 16).toByte())
        digest.update((bytes.size ushr 8).toByte())
        digest.update(bytes.size.toByte())
        digest.update(bytes)
    }
    field("sunaro.proxy-mail.preview.v1")
    field(purpose.name)
    field(origin?.identityKind())
    field(origin?.address)
    field(identity.identityKind())
    field(identity.address)
    field(switched.toString())
    field(to.size.toString())
    to.forEach(::field)
    field(subject)
    field(body)
    field(inReplyTo)
    return digest.digest().toHex()
}

/** WTF-8 encoding: UTF-8 bytes for valid text, lossless 3-byte sequences for lone surrogates. */
private fun encodeWtf8(value: String): ByteArray {
    val out = ByteArrayOutputStream(value.length * 3 + 4)
    var i = 0
    while (i < value.length) {
        val ch = value[i]
        val codePoint: Int
        if (ch.isHighSurrogate() && i + 1 < value.length && value[i + 1].isLowSurrogate()) {
            codePoint = 0x10000 + ((ch.code - 0xD800) shl 10) + (value[i + 1].code - 0xDC00)
            i += 2
        } else {
            codePoint = ch.code
            i += 1
        }
        when {
            codePoint < 0x80 -> out.write(codePoint)
            codePoint < 0x800 -> {
                out.write(0xC0 or (codePoint shr 6))
                out.write(0x80 or (codePoint and 0x3F))
            }
            codePoint < 0x10000 -> {
                out.write(0xE0 or (codePoint shr 12))
                out.write(0x80 or ((codePoint shr 6) and 0x3F))
                out.write(0x80 or (codePoint and 0x3F))
            }
            else -> {
                out.write(0xF0 or (codePoint shr 18))
                out.write(0x80 or ((codePoint shr 12) and 0x3F))
                out.write(0x80 or ((codePoint shr 6) and 0x3F))
                out.write(0x80 or (codePoint and 0x3F))
            }
        }
    }
    return out.toByteArray()
}

private fun MailIdentity.identityKind(): String = when (this) {
    is MailIdentity.Proxy -> "proxy"
    is MailIdentity.Personal -> "personal"
}

private fun ByteArray.toHex(): String {
    val chars = CharArray(size * 2)
    val digits = "0123456789abcdef"
    for (i in indices) {
        val value = this[i].toInt() and 0xff
        chars[i * 2] = digits[value ushr 4]
        chars[i * 2 + 1] = digits[value and 0x0f]
    }
    return String(chars)
}
