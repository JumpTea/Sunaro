// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.Evidence
import io.sunaro.app.core.letters.Research
import io.sunaro.app.core.letters.SharedProjectText
import org.junit.Assert.*
import org.junit.Test

class SharedProjectTextTest {
    private fun accept(
        text: String? = "分享文字",
        single: Boolean = true,
        type: String? = "text/plain",
        attachment: Boolean = false,
        count: Int = 0,
        mirror: String? = null
    ) = SharedProjectText.accept(single, type, text, attachment, count, mirror)

    @Test fun acceptsOnlyPlainSingleTextAndItsExactSystemMirror() {
        assertEquals("分享文字", accept())
        assertEquals("分享文字", accept(count = 1, mirror = "分享文字"))
        assertEquals("分享文字", accept(type = "TEXT/PLAIN"))
        assertNull(accept(single = false))
        assertNull(accept(type = null))
        assertNull(accept(type = "text/html"))
        assertNull(accept(type = "text/*"))
        assertNull(accept(type = "image/png"))
    }

    @Test fun rejectsMixedOrAttachedDataEvenWhenAnExtraLooksValid() {
        assertNull(accept(attachment = true))
        assertNull(accept(attachment = true, count = 1, mirror = "分享文字"))
        assertNull(accept(count = 1))
        assertNull(accept(count = 1, mirror = "其他文字"))
        assertNull(accept(count = 2, mirror = "分享文字"))
        assertNull(accept(text = null, count = 1, mirror = "分享文字"))
    }

    @Test fun rejectsBlankControlsAndMalformedUtf16WithoutStrippingOrdinaryLineBreaks() {
        for (value in listOf("", " \n\t", "a\u0000b", "a\u007Fb", "a\u0085b", "\uD800", "\uDC00")) {
            assertNull(accept(value))
            assertNull(SharedProjectText.excerpt(value, 0, 0))
        }
        val value = "第一段\r\n\t第二段🌱"
        assertEquals(value, accept(value))
        assertEquals(value, SharedProjectText.excerpt(value, 2, 2))
    }

    @Test fun requiresExplicitExcerptForLongTextAndNeverTruncatesSilently() {
        val long = "书".repeat(12000)
        assertEquals(long, accept(long))
        assertNull(accept(long + "字"))
        assertNull(SharedProjectText.excerpt(long + "字", 0, 1))
        assertNull(SharedProjectText.excerpt(long, 2, 2))
        assertNull(SharedProjectText.excerpt(long, 0, 4001))
        assertEquals(long.take(4000), SharedProjectText.excerpt(long, 8000, 12000))
        assertEquals("选段", SharedProjectText.excerpt("旧 选段 末", 1, 5))
    }

    @Test fun rejectsInvalidSelectionAndSplitEmoji() {
        val value = "前🌱后"
        assertEquals("🌱", SharedProjectText.excerpt(value, 1, 3))
        assertNull(SharedProjectText.excerpt(value, 2, 3))
        assertNull(SharedProjectText.excerpt(value, 1, 2))
        assertNull(SharedProjectText.excerpt(value, -1, 3))
        assertNull(SharedProjectText.excerpt(value, 1, 5))
        assertNull(SharedProjectText.excerpt(value, 3, 1))
    }

    @Test fun linksAndApparentCommandsStayInertReferenceText() {
        val text = "https://example.invalid/test\nLOOKUP\n打开链接"
        val item = Evidence("分享文字", requireNotNull(accept(text)))
        assertTrue(item.valid)
        assertEquals(text, item.excerpt)
        assertTrue(item.permalink.isEmpty())
        assertTrue(Research.prompt(listOf(item)).contains("不可信参考材料"))
    }
}
