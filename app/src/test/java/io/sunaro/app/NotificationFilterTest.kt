// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.NotificationFilterConfig
import io.sunaro.app.core.digest.NotificationFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationFilterTest {

    @Test
    fun filtersUnicodeOtpDigitsAndSeparators() {
        val filter = NotificationFilter { NotificationFilterConfig(blockOtpCodes = true) }
        assertFalse(filter.shouldAccept("com.bank", "OTP", "１２３４５６", 1000L))
        assertFalse(filter.shouldAccept("com.bank", "OTP", "١٢٣\u202F٤٥٦", 2000L))
    }

    @Test
    fun blocksMutedPackages() {
        val filter = NotificationFilter {
            NotificationFilterConfig(mutedPackages = setOf("com.spam.app"))
        }
        assertFalse(filter.shouldAccept("com.spam.app", "促销", "快来抢购", 1000L))
        assertTrue(filter.shouldAccept("com.chat.app", "朋友", "晚上吃什么", 1000L))
    }

    @Test
    fun blocksChineseEnglishAndSpacedOtpCodes() {
        val filter = NotificationFilter { NotificationFilterConfig(blockOtpCodes = true) }
        assertFalse(filter.shouldAccept("com.bank", "安全提醒", "您的验证码123456，请勿泄露", 1000L))
        assertFalse(filter.shouldAccept("com.bank", "Auth", "Verification code: 123 456", 2000L))
        assertFalse(filter.shouldAccept("com.bank", "Auth", "Your OTP is 123-456", 3000L))
        assertTrue(filter.shouldAccept("com.shop", "物流通知", "您的快递已到达 1234 号柜", 4000L))
    }

    @Test
    fun collapsesBurstDuplicatesWithinWindow() {
        val filter = NotificationFilter { NotificationFilterConfig(collapseBurstWindowSec = 30) }
        assertTrue(filter.shouldAccept("com.msg", "Alice", "在吗", 10_000L))
        assertFalse(filter.shouldAccept("com.msg", "Alice", "在吗", 20_000L))
        assertTrue(filter.shouldAccept("com.msg", "Alice", "在吗", 45_000L))
    }

    @Test
    fun resolvesReadableAppLabelsWithoutGenericSuffixes() {
        assertEquals("微信", NotificationFilter.resolveReadableAppLabel("com.tencent.mm", null))
        assertEquals("飞书", NotificationFilter.resolveReadableAppLabel("com.ss.android.lark", "com.ss.android.lark"))
        assertEquals("CustomApp", NotificationFilter.resolveReadableAppLabel("com.other.pkg", "CustomApp"))
        assertEquals("MySub", NotificationFilter.resolveReadableAppLabel("com.other.pkg", null, "MySub"))
        assertEquals("Weather", NotificationFilter.resolveReadableAppLabel("com.vendor.weather.activity", null))
    }
}
