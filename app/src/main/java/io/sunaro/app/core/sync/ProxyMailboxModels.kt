// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.sync

import java.util.Locale

/**
 * Hosted agent-proxy mailbox identity and private personal sending account are deliberately
 * different types.  An [AgentProxyAddress] can receive relayed mail and hosted-form submissions
 * (for example `nim+forms@proxy.example`), while a [PersonalAccount] is the person's own mailbox.
 * Neither type can be converted into the other, and routing never changes sender without an
 * explicit, preview-bound confirmation.
 */

private const val MAX_EMAIL_LENGTH = 254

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
