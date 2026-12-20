// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.mail

import io.sunaro.app.core.mail.MailService
import org.junit.Assert.*
import org.junit.Test

class MailCodeGuideTest {
    @Test fun noAutomaticMatchForEmptyUnsupportedOrLookalikeDomains() {
        for (address in listOf("", "a@qq.com.test", "a@163.com/", "a@gmail.com", "a@outlook.com")) {
            assertNull(MailService.resolve(address))
        }
    }

    @Test fun eachProviderOpensOnlyItsOwnPublicPage() {
        val urls = mutableListOf<String>()
        for (address in listOf("sample@qq.com", "sample@163.com")) {
            assertTrue(openMailCodePage(requireNotNull(MailService.resolve(address))) { urls.add(it) })
        }
        assertEquals(listOf(
            "https://wx.mail.qq.com/account#/?tab=safety",
            "https://help.mail.163.com/faqDetail.do?code=d7a5dc8471cd0c0e8b4b8f4f8e49998b374173cfe9171305fa1ce630d7f67ac2a5feb28b66796d3b"
        ), urls)
    }

    @Test fun qqLoginAndReturnBothTargetSecurityWithoutSessionParameters() {
        val urls = mutableListOf<String>()
        repeat(2) { assertTrue(openMailCodePage(MailService.QQ) { urls.add(it) }) }
        assertEquals(List(2) { "https://wx.mail.qq.com/account#/?tab=safety" }, urls)
    }

    @Test fun blockedLaunchNeverFallsBackToHome() {
        for (provider in MailService.entries) {
            var attempts = 0
            assertFalse(openMailCodePage(provider) { attempts++; throw SecurityException() })
            assertEquals(1, attempts)
        }
    }

    @Test fun recognizedAddressesSelectTheirOwnGuide() {
        assertEquals(MailService.QQ, MailService.resolve("sample@qq.com"))
        assertEquals(MailService.NETEASE, MailService.resolve("sample@163.com"))
    }
}
