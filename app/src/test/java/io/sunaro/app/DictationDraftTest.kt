// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.DictationDraft
import org.junit.Assert.*
import org.junit.Test

class DictationDraftTest {
    @Test fun bundledRecognizerNeedsNoSystemServiceButStillRequiresForegroundPermission() {
        for (api in listOf(26, 30, 36)) for (allowed in listOf(false, true)) {
            assertEquals(allowed, DictationDraft("").start(api, true, allowed, true, bundled = true))
            assertFalse(DictationDraft("").start(api, false, allowed, true, bundled = true))
            assertFalse(DictationDraft("").start(api, true, allowed, false, bundled = true))
        }
    }

    @Test fun allFourChecksAreRequiredBeforeRecognition() {
        for (api in listOf(29, 30, 31, 35)) for (available in listOf(true, false))
            for (permission in listOf(true, false)) for (foreground in listOf(true, false)) {
                val session = DictationDraft("已有草稿")
                val permitted = api >= 31 && available && permission && foreground
                assertEquals(permitted, session.start(api, available, permission, foreground))
                if (!permitted) {
                    assertNull(session.review("迟到结果"))
                    assertNull(session.confirm("已有草稿", "未开启"))
                }
            }
    }

    @Test fun aFinalResultRequiresReviewAndExplicitConfirmationOnlyOnce() {
        val session = DictationDraft("第一句")
        assertTrue(session.start(31, true, true, true))
        assertFalse(session.start(31, true, true, true))
        assertNull(session.confirm("第一句", "半句话"))
        assertEquals("第二句", session.review(" 第二句 "))
        assertNull(session.review("重复回调"))
        assertEquals("第一句\n第二句", session.proposal("第一句", "第二句"))
        assertEquals("第一句\n校对后", session.confirm("第一句", "校对后"))
        assertNull(session.confirm("第一句", "重复确认"))
    }

    @Test fun cancellationBeforeOrAfterRecognitionInvalidatesCallbacksAndApproval() {
        for (reviewing in listOf(true, false)) {
            val session = DictationDraft("")
            assertTrue(session.start(31, true, true, true))
            if (reviewing) assertEquals("草稿", session.review("草稿"))
            session.cancel()
            assertNull(session.review("迟到结果"))
            assertNull(session.confirm("", "草稿"))
            assertFalse(session.start(31, true, true, true))
        }
    }

    @Test fun preserveChangedDraftAndEnforceTheComposerLimitWithoutTruncation() {
        val original = "a".repeat(597)
        val session = DictationDraft(original)
        assertTrue(session.start(31, true, true, true))
        assertEquals("内容过长", session.review("内容过长"))
        assertNull(session.confirm(original, "内容过长"))
        assertNull(session.confirm("已修改", "🌱"))
        assertNull(session.confirm(original, "\uD800"))
        assertNull(session.confirm(original, "\u0000"))
        assertEquals("$original\n🌱", session.confirm(original, "🌱"))
    }

    @Test fun invalidOrEmptyRecognitionNeverCreatesAReview() {
        for (result in listOf(null, "  ", "\u0000", "\uD800", "词".repeat(4001))) {
            val session = DictationDraft("")
            assertTrue(session.start(35, true, true, true))
            assertNull(session.review(result))
            assertNull(session.confirm("", "任意文字"))
        }
    }
}
