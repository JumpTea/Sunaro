// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.store.JsonExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class JsonExtractorTest {

    @Test
    fun extractsPlainAndFencedJson() {
        assertEquals("""{"a":1}""", JsonExtractor.extractFirstObject("""{"a":1}"""))
        val fenced = "Here is the result:\n```json\n{\"title\": \"Test\", \"items\": [1, 2]}\n```\nDone!"
        assertEquals("""{"title": "Test", "items": [1, 2]}""", JsonExtractor.extractFirstObject(fenced))
    }

    @Test
    fun handlesBracesInsideQuotedStringsAndTrailingProse() {
        val raw = """Note: {"msg": "hello } world", "nested": {"k": "v"}} and trailing {ignored}"""
        assertEquals("""{"msg": "hello } world", "nested": {"k": "v"}}""", JsonExtractor.extractFirstObject(raw))
    }

    @Test
    fun returnsNullForUnbalancedOrEmptyInput() {
        assertNull(JsonExtractor.extractFirstObject(""))
        assertNull(JsonExtractor.extractFirstObject("no json here"))
        assertNull(JsonExtractor.extractFirstObject("""{"unclosed": true"""))
    }

    @Test
    fun prefersJsonFenceOverEarlierCodeFence() {
        val raw = "Example:\n```kotlin\nfun f() { println(1) }\n```\nOutput:\n```json\n{\"ok\":true}\n```"
        assertEquals("{\"ok\":true}", JsonExtractor.extractFirstObject(raw))
    }
}
