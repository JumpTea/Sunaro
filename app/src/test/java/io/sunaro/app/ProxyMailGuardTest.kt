// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.sync.*
import org.junit.Assert.*
import org.junit.Test

class ProxyMailGuardTest {

    @Test fun rejectsInvalidAndCollidingProxyAddresses() {
        assertNotNull(ProxyMailGuard.checkIdentityConflict("bad-address", listOf("me@example.com")))
        assertNotNull(ProxyMailGuard.checkIdentityConflict("nim+work@example.com", listOf("NIM+work@example.com")))
        assertNull(ProxyMailGuard.checkIdentityConflict("nim+work@example.com", listOf("me@example.com")))
    }

    @Test fun verifiesSenderSwitchConsentTamperingAndSensitiveLeaks() {
        val personal = PersonalAccount("me@example.com", "acc-1")
        val proxy = AgentProxyAddress.parse("nim+forms@example.com")!!
        val identity = ProxyMailboxIdentity(
            proxies = listOf(proxy),
            accounts = listOf(personal),
            routingRules = listOf(
                RoutingRule(
                    id = "switch-rule",
                    priority = 10,
                    purpose = MailPurpose.REPLY,
                    preferredIdentity = MailIdentity.Personal(personal)
                )
            )
        )
        val inbound = InboundMail(
            messageId = "msg-1",
            deliveredTo = MailIdentity.Proxy(proxy),
            from = "sender@example.com",
            formRelay = true
        )
        val previewResult = identity.createPreview(
            RouteRequest(MailPurpose.REPLY, listOf("sender@example.com"), inbound = inbound),
            subject = "Re: 表单回执",
            body = "收到，谢谢。"
        )
        val preview = (previewResult as PreviewResult.Ready).preview
        assertTrue(preview.identitySwitched)

        // Missing switch consent blocked.
        val noConsent = ProxyMailGuard.verifyBeforeDispatch(
            preview, "me@example.com", listOf("sender@example.com"), "Re: 表单回执", "收到，谢谢。", switchConsentConfirmed = false
        )
        assertFalse(noConsent.verified)

        // Silent sender change blocked.
        val wrongSender = ProxyMailGuard.verifyBeforeDispatch(
            preview, "other@example.com", listOf("sender@example.com"), "Re: 表单回执", "收到，谢谢。", switchConsentConfirmed = true
        )
        assertFalse(wrongSender.verified)

        // Body tampering blocked.
        val tamperedBody = ProxyMailGuard.verifyBeforeDispatch(
            preview, "me@example.com", listOf("sender@example.com"), "Re: 表单回执", "已篡改正文", switchConsentConfirmed = true
        )
        assertFalse(tamperedBody.verified)

        // Exact match with explicit consent passes.
        val ok = ProxyMailGuard.verifyBeforeDispatch(
            preview, "me@example.com", listOf("sender@example.com"), "Re: 表单回执", "收到，谢谢。", switchConsentConfirmed = true
        )
        assertTrue(ok.verified)
        assertTrue(ok.issues.isEmpty())
    }
}
