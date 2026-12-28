// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.sync

import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import io.sunaro.app.core.privacy.SensitiveKind

data class ProxyReceiptCheck(
    val verified: Boolean,
    val issues: List<String>
)

/** Optional transport evidence. Never retained in the ledger or printed in transport logs. */
class DispatchEvidence(
    val operationId: String,
    val senderAddress: String,
    val recipients: List<String>,
    val subject: String,
    val body: String
)

/**
 * Defense-in-depth guards for [ProxyMailboxIdentity]:
 * - Blocks collisions between proxy identities and personal mailbox addresses.
 * - Verifies sender identity, explicit switch consent, recipients, subject, body, and outbound
 *   redaction cleanliness immediately before dispatch.
 */
object ProxyMailGuard {
    fun checkIdentityConflict(proxyRaw: String, personalEmails: Collection<String>): String? {
        val parsed = AgentProxyAddress.parse(proxyRaw)
            ?: return "代理地址格式无效，请使用 nim+<别名>@<域名>。"
        val normalizedProxy = parsed.address.trim().lowercase()
        val collision = personalEmails.any { it.trim().lowercase() == normalizedProxy }
        return if (collision) "代理地址与现有私人邮箱相同，为避免误发信已拒绝使用。" else null
    }

    internal fun checkSwitchConsent(
        preview: SendPreview,
        consent: IdentitySwitchConsent?,
        approvedAt: Long
    ): ApprovalResult.Rejected? {
        val switched = preview.origin != null && preview.origin != preview.identity
        if (switched && consent == null) {
            return ApprovalResult.Rejected(ApprovalDenial.CONSENT_REQUIRED, "切换发信身份前，请单独确认本次预览。")
        }
        val matches = if (switched && consent != null) {
            consent.explicitUserApproval && consent.previewId == preview.id &&
                consent.previewDigest == preview.digest && consent.from == preview.origin &&
                consent.to == preview.identity && consent.confirmedAt in preview.createdAt..approvedAt
        } else consent == null
        if (!matches || switched != preview.identitySwitched || switched != preview.consentRequired) {
            return ApprovalResult.Rejected(ApprovalDenial.CONSENT_MISMATCH, "切换授权与本次预览或发信身份不一致。")
        }
        return null
    }

    /** An accepted legacy transport must still identify the message. Check any supplied envelope in full. */
    fun verifyDispatchReceipt(preview: SendPreview, result: TransportResult): ProxyReceiptCheck {
        val issues = mutableListOf<String>()
        val approval = preview.approval
        if (preview.state != PreviewState.SENDING || approval == null ||
            approval.previewId != preview.id || approval.digest != preview.digest ||
            approval.identitySwitch != preview.identitySwitched ||
            checkSwitchConsent(preview, approval.consent, approval.approvedAt) != null
        ) issues += "回执缺少匹配的发送审批。"
        val id = result.providerMessageId
        if ((result.status == DispatchStatus.ACCEPTED && id.isBlank()) ||
            id.length > 998 || id.any(Char::isISOControl) || !OutboundPrivacyGateway.isSafe(id)
        ) issues += "回执缺少有效的服务端消息标识。"
        result.evidence?.let { actual ->
            if (actual.operationId != preview.operationId) issues += "回执与发送操作不一致。"
            issues += verifyBeforeDispatch(
                preview, actual.senderAddress, actual.recipients, actual.subject, actual.body,
                switchConsentConfirmed = approval?.consent != null
            ).issues
        }
        return ProxyReceiptCheck(issues.isEmpty(), issues)
    }

    fun verifyBeforeDispatch(
        preview: SendPreview,
        actualSenderAddress: String,
        actualRecipients: List<String>,
        actualSubject: String,
        actualBody: String,
        switchConsentConfirmed: Boolean
    ): ProxyReceiptCheck {
        val issues = mutableListOf<String>()
        val expectedSender = preview.identity.address.trim().lowercase()
        val givenSender = actualSenderAddress.trim().lowercase()
        if (givenSender != expectedSender) {
            issues += "实际发信身份与已核对预览不一致（已阻止静默切换）。"
        }
        val switched = preview.origin != null && preview.origin != preview.identity
        if (switched != preview.identitySwitched || switched != preview.consentRequired ||
            switched && !switchConsentConfirmed
        ) {
            issues += "检测到发信身份切换，但尚未确认本次切换授权。"
        }
        val expectedTo = preview.to.map { it.trim().lowercase() }.distinct()
        val givenTo = actualRecipients.map { it.trim().lowercase() }.distinct()
        if (givenTo != expectedTo) {
            issues += "收件人列表与已核对预览不一致。"
        }
        if (actualSubject != preview.subject) {
            issues += "邮件主题与已核对预览不一致。"
        }
        if (actualBody != preview.body) {
            issues += "邮件正文与已核对预览不一致。"
        }
        val leaked = (OutboundPrivacyGateway.inspect(actualSubject) + OutboundPrivacyGateway.inspect(actualBody))
            .filterNot { it == SensitiveKind.CONTROL_CHARS }
            .distinct()
        if (leaked.isNotEmpty()) {
            issues += "待发内容包含敏感信息（${leaked.joinToString("、") { it.label }}），请先脱敏。"
        }
        return ProxyReceiptCheck(verified = issues.isEmpty(), issues = issues)
    }
}
