// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.sync

import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.UUID

/**
 * Hosted agent-proxy mailbox identity and private personal sending account are deliberately
 * different types.  An [AgentProxyAddress] can receive relayed mail and hosted-form submissions
 * (for example `nim+forms@proxy.example`), while a [PersonalAccount] is the person's own mailbox.
 * Neither type can be converted into the other, and routing never changes sender without an
 * explicit, preview-bound confirmation.
 */

private const val MAX_EMAIL_LENGTH = 254
private const val MAX_SUBJECT_LENGTH = 998
private const val MAX_PREVIEW_BODY_LENGTH = 2_000_000

private val EMAIL_PATTERN = Regex(
    "^[a-z0-9](?:[a-z0-9._%+-]{0,62}[a-z0-9])?@[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?" +
        "(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$"
)
private val DOMAIN_PATTERN = Regex(
    "^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$"
)
private val ALIAS_PATTERN = Regex("^[a-z0-9](?:[a-z0-9._-]{0,61}[a-z0-9])?$")

private fun canonicalEmail(raw: String): String? {
    val value = raw.trim().lowercase(Locale.ROOT)
    if (value.isEmpty() || value.length > MAX_EMAIL_LENGTH) return null
    if (value.any { it.code < 0x21 || it.code > 0x7e }) return null
    val at = value.indexOf('@')
    if (at <= 0 || at != value.lastIndexOf('@')) return null
    val local = value.substring(0, at)
    if (local.length > 64) return null
    return value.takeIf { EMAIL_PATTERN.matches(it) }
}

private fun canonicalDomain(raw: String): String =
    raw.trim().removePrefix("@").trim().lowercase(Locale.ROOT)

private fun isValidDomain(raw: String): Boolean {
    val value = canonicalDomain(raw)
    return value.length <= 253 && DOMAIN_PATTERN.matches(value)
}

/** Hosted receive/form-relay identity, always shaped as `nim+<alias>@<domain>`. */
class AgentProxyAddress private constructor(
    val address: String,
    val alias: String,
    val domain: String
) {
    override fun equals(other: Any?): Boolean = other is AgentProxyAddress && other.address == address
    override fun hashCode(): Int = address.hashCode()
    override fun toString(): String = "AgentProxyAddress($address)"

    companion object {
        const val PREFIX = "nim"
        private const val MARKER = "$PREFIX+"

        /** Parse and canonicalize a proxy address; returns null for anything that is not proxy-shaped. */
        fun parse(raw: String): AgentProxyAddress? {
            val value = raw.trim().lowercase(Locale.ROOT)
            if (value.length > MAX_EMAIL_LENGTH || !value.startsWith(MARKER)) return null
            val at = value.indexOf('@')
            if (at <= MARKER.length || at != value.lastIndexOf('@')) return null
            val alias = value.substring(MARKER.length, at)
            val domain = value.substring(at + 1)
            if (!ALIAS_PATTERN.matches(alias) || ".." in alias || domain != canonicalDomain(domain) ||
                !isValidDomain(domain)) return null
            return AgentProxyAddress(value, alias, domain)
        }

        /** Convenience constructor mirroring [PersonalAccount]; throws for invalid input. */
        operator fun invoke(raw: String): AgentProxyAddress =
            parse(raw) ?: throw IllegalArgumentException("Not a valid agent proxy address")

        fun of(alias: String, domain: String): AgentProxyAddress {
            val cleanAlias = alias.trim().lowercase(Locale.ROOT)
            val cleanDomain = domain.trim().lowercase(Locale.ROOT)
            require(ALIAS_PATTERN.matches(cleanAlias) && ".." !in cleanAlias) { "Invalid proxy alias" }
            require(cleanDomain == canonicalDomain(cleanDomain) && isValidDomain(cleanDomain)) { "Invalid proxy domain" }
            val canonical = "$MARKER$cleanAlias@$cleanDomain"
            require(canonical.length <= MAX_EMAIL_LENGTH) { "Proxy address is too long" }
            return AgentProxyAddress(canonical, cleanAlias, cleanDomain)
        }
    }
}

/** The person's own sending account. Never proxy-shaped and never derived from a proxy alias. */
class PersonalAccount private constructor(
    val address: String,
    val id: String,
    val displayName: String,
    @Suppress("UNUSED_PARAMETER") marker: Constructed
) {
    private object Constructed

    override fun equals(other: Any?): Boolean =
        other is PersonalAccount && other.address == address && other.id == id

    override fun hashCode(): Int = 31 * address.hashCode() + id.hashCode()
    override fun toString(): String = "PersonalAccount(id=$id, address=$address)"

    companion object {
        operator fun invoke(address: String, id: String? = null, displayName: String = ""): PersonalAccount {
            val canonical = canonicalEmail(address) ?: throw IllegalArgumentException("Invalid personal email address")
            require(!canonical.substringBefore('@').startsWith("${AgentProxyAddress.PREFIX}+")) {
                "A proxy address cannot be used as a personal sending account"
            }
            val cleanId = (id ?: canonical).trim()
            require(cleanId.isNotEmpty() && cleanId.length <= 128) { "Invalid personal account id" }
            val cleanName = displayName.trim()
            require(cleanName.length <= 120) { "Display name is too long" }
            return PersonalAccount(canonical, cleanId, cleanName, Constructed)
        }

        fun parse(raw: String): PersonalAccount? = try {
            invoke(raw)
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

/** Tagged sending identity. Proxy and personal identities can never compare equal. */
sealed interface MailIdentity {
    val address: String

    data class Proxy(val proxy: AgentProxyAddress) : MailIdentity {
        override val address: String get() = proxy.address
        override fun toString(): String = "MailIdentity.Proxy($address)"
    }

    data class Personal(val account: PersonalAccount) : MailIdentity {
        override val address: String get() = account.address
        override fun toString(): String = "MailIdentity.Personal(id=${account.id}, address=$address)"
    }
}

fun AgentProxyAddress.asMailIdentity(): MailIdentity = MailIdentity.Proxy(this)
fun PersonalAccount.asMailIdentity(): MailIdentity = MailIdentity.Personal(this)

enum class MailPurpose { REPLY, FORWARD, NEW_OUTBOUND }

/** The message that anchors reply/forward identity. */
data class InboundMail(
    val deliveredTo: MailIdentity,
    val from: String,
    val formRelay: Boolean = false,
    val messageId: String? = null
) {
    init {
        require(canonicalEmail(from) != null) { "Invalid inbound sender address" }
        if (messageId != null) {
            require(messageId.isNotBlank() && messageId.length <= 998) { "Invalid inbound message id" }
            require(messageId.none { it == '\r' || it == '\n' }) { "Invalid inbound message id" }
        }
    }

    val senderAddress: String get() = canonicalEmail(from) ?: error("sender was validated in init")
}

data class RouteRequest(
    val purpose: MailPurpose,
    val to: List<String>,
    val inbound: InboundMail? = null,
    val requestedIdentity: MailIdentity? = null
) {
    /** Canonical recipient addresses, or null when any address is invalid. */
    val normalizedTo: List<String>?
        get() = to.map { canonicalEmail(it) ?: return null }.distinct()
}

/**
 * Declarative routing rule. Rules are evaluated by descending [priority], then ascending [id].
 * A rule can deny a route or propose another identity; proposing another identity still requires
 * explicit preview-bound consent, so a rule can never silently switch sender identity.
 */
data class RoutingRule(
    val id: String,
    val priority: Int = 0,
    val purpose: MailPurpose? = null,
    val inboundAddress: String? = null,
    val formRelay: Boolean? = null,
    val recipientDomain: String? = null,
    val preferredIdentity: MailIdentity? = null,
    val denyReason: String? = null
) {
    init {
        require(id.isNotBlank()) { "Routing rule id is required" }
        require(id.length <= 128) { "Routing rule id is too long" }
        require(denyReason == null || preferredIdentity == null) {
            "A routing rule cannot both deny and propose an identity"
        }
        if (inboundAddress != null) require(canonicalEmail(inboundAddress) != null) {
            "Invalid inboundAddress in routing rule"
        }
        if (recipientDomain != null) require(isValidDomain(recipientDomain)) {
            "Invalid recipientDomain in routing rule"
        }
    }

    fun matches(request: RouteRequest, inbound: InboundMail?): Boolean {
        if (purpose != null && purpose != request.purpose) return false
        if (inboundAddress != null && inbound?.deliveredTo?.address != canonicalEmail(inboundAddress)) return false
        if (formRelay != null && (inbound == null || inbound.formRelay != formRelay)) return false
        if (recipientDomain != null) {
            val domain = canonicalDomain(recipientDomain)
            val recipients = request.normalizedTo ?: return false
            if (recipients.none { it.substringAfter('@', "") == domain }) return false
        }
        return true
    }
}

enum class DenialCode {
    INBOUND_REQUIRED, NO_SENDER, PROXY_OUTBOUND_FORBIDDEN, UNKNOWN_IDENTITY, RULE_DENIED, INVALID_MESSAGE
}

data class RouteDecision(
    val purpose: MailPurpose,
    val origin: MailIdentity?,
    val identity: MailIdentity,
    val identitySwitched: Boolean,
    val consentRequired: Boolean,
    val proxyRelay: Boolean,
    val ruleId: String?,
    val reason: String
)

sealed interface RouteResult {
    data class Routed(val decision: RouteDecision) : RouteResult
    data class Denied(val code: DenialCode, val message: String) : RouteResult
}

sealed interface PreviewResult {
    data class Ready(val preview: SendPreview) : PreviewResult
    data class Denied(val code: DenialCode, val message: String) : PreviewResult
}

sealed interface ApprovalResult {
    data class Approved(val permit: SendPermit, val preview: SendPreview) : ApprovalResult
    data class Rejected(val code: ApprovalDenial, val message: String) : ApprovalResult
}

enum class ApprovalDenial {
    UNKNOWN_PREVIEW, NOT_AWAITING_APPROVAL, DIGEST_MISMATCH, CONSENT_REQUIRED, CONSENT_MISMATCH, IDENTITY_CONFLICT
}

enum class PreviewState { PREVIEW, APPROVED, SENDING, SENT, FAILED, UNCERTAIN, CANCELLED }

/**
 * Explicit user confirmation for a sender-identity switch. It is only valid for the exact
 * preview, digest, source and destination identity it was issued for.
 */
data class IdentitySwitchConsent(
    val previewId: String,
    val previewDigest: String,
    val from: MailIdentity,
    val to: MailIdentity,
    val confirmedAt: Long,
    val explicitUserApproval: Boolean = true
) {
    init {
        require(previewId.isNotBlank()) { "previewId is required" }
        require(previewDigest.isNotBlank()) { "previewDigest is required" }
        require(explicitUserApproval) { "Identity switch requires explicit user approval" }
        require(confirmedAt >= 0) { "confirmedAt must be non-negative" }
    }
}

data class PreviewApproval(
    val previewId: String,
    val digest: String,
    val approvedAt: Long,
    val identitySwitch: Boolean,
    val consent: IdentitySwitchConsent?,
    val permitToken: String
) {
    override fun toString(): String =
        "PreviewApproval(previewId=$previewId, digest=${digest.take(12)}…, identitySwitch=$identitySwitch)"
}

/**
 * Immutable send preview. Every outbound operation must be materialized here, explicitly
 * approved against [digest], and dispatched through [ProxyMailboxIdentity.dispatch]. The ledger
 * retains previews after dispatch so the user can always audit and reconcile them.
 */
data class SendPreview(
    val id: String,
    val purpose: MailPurpose,
    val origin: MailIdentity?,
    val identity: MailIdentity,
    val identitySwitched: Boolean,
    val consentRequired: Boolean,
    val consentNotice: String?,
    val proxyRelay: Boolean,
    val to: List<String>,
    val subject: String,
    val body: String,
    val inReplyTo: String?,
    val digest: String,
    val ruleId: String?,
    val routeReason: String,
    val operationId: String,
    val createdAt: Long,
    val state: PreviewState = PreviewState.PREVIEW,
    val approval: PreviewApproval? = null,
    val receipt: DispatchReceipt? = null,
    val stateChangedAt: Long = createdAt
) {
    init {
        require(id.isNotBlank() && operationId.isNotBlank()) { "Preview id and operation id are required" }
        require(digest.length == 64 && digest.all { it in '0'..'9' || it in 'a'..'f' }) {
            "Preview digest must be a lowercase SHA-256 hex string"
        }
    }

    override fun toString(): String =
        "SendPreview(id=$id, identity=${identity.address}, purpose=$purpose, state=$state, digest=${digest.take(12)}…)"
}

enum class DispatchStatus { ACCEPTED, REJECTED, UNCERTAIN }

data class DispatchReceipt(
    val status: DispatchStatus,
    val providerMessageId: String,
    val detail: String,
    val recordedAt: Long
)

/** One-shot capability to dispatch an approved preview. Reusing it never sends a second time. */
data class SendPermit(
    val previewId: String,
    val digest: String,
    val operationId: String,
    val identity: MailIdentity,
    val approvalToken: String,
    val approvedAt: Long
) {
    override fun toString(): String =
        "SendPermit(previewId=$previewId, operationId=$operationId, identity=${identity.address})"
}

data class TransportResult(
    val status: DispatchStatus,
    val providerMessageId: String = "",
    val detail: String = "",
    val evidence: DispatchEvidence? = null
)

fun interface OutboundMailTransport {
    fun send(preview: SendPreview): TransportResult
}

enum class DispatchDenial { UNKNOWN_PREVIEW, INVALID_PERMIT }

sealed interface DispatchResult {
    data class Sent(val previewId: String, val operationId: String, val receipt: DispatchReceipt) : DispatchResult
    data class Rejected(val previewId: String, val operationId: String, val receipt: DispatchReceipt) : DispatchResult
    data class Uncertain(val previewId: String, val operationId: String, val receipt: DispatchReceipt) : DispatchResult
    data class Blocked(
        val previewId: String,
        val state: PreviewState,
        val receipt: DispatchReceipt?,
        val message: String
    ) : DispatchResult
    data class Denied(val code: DispatchDenial, val message: String) : DispatchResult
}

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
