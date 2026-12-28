// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.sync

import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import io.sunaro.app.core.privacy.SensitiveKind

data class ProxyReceiptCheck(
    val verified: Boolean,
    val issues: List<String>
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
        if (preview.identitySwitched && !switchConsentConfirmed) {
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
            .filter { it in setOf(SensitiveKind.SECRET_KEY, SensitiveKind.OTP_CODE, SensitiveKind.PAYMENT_OR_ID, SensitiveKind.LOCAL_PATH) }
            .distinct()
        if (leaked.isNotEmpty()) {
            issues += "待发内容包含敏感信息（${leaked.joinToString("、") { it.label }}），请先脱敏。"
        }
        return ProxyReceiptCheck(verified = issues.isEmpty(), issues = issues)
    }
}
